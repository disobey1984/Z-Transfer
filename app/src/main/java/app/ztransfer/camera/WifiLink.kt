package app.ztransfer.camera

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import app.ztransfer.R
import app.ztransfer.ptp.CancelledException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

/**
 * Provides the Wi-Fi network that leads to the camera. The camera's access point has no internet,
 * so Android would route our traffic over mobile data; we therefore bind every socket explicitly
 * to the Wi-Fi network (Network.socketFactory) or, for the phone's own hotspot, to the local
 * hotspot interface. Without either the app does not connect (see [RoutePolicy]).
 */
class WifiLink(private val ctx: Context) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)

    @Volatile
    private var network: Network? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var requestedSsid: String? = null

    val current: Network? get() = network

    /**
     * True when no Wi-Fi client connection exists (e.g. the camera is connected to the phone's
     * own hotspot): then sockets use normal routing instead of being bound to a Wi-Fi network.
     */
    @Volatile
    var unbound = false
        private set

    /**
     * Blocking. With an SSID the app asks Android to join the camera network (system dialog);
     * without one it uses whatever Wi-Fi the phone is connected to.
     */
    @Synchronized
    fun acquire(ssid: String, password: String, timeoutMs: Long, cancelled: () -> Boolean, status: (String) -> Unit): Network? {
        val wanted = ssid.trim()
        if (callback != null && requestedSsid == wanted) {
            network?.let { if (cm.getNetworkCapabilities(it) != null) return it }
        }
        releaseInternal()
        unbound = false
        requestedSsid = wanted
        val result = AtomicReference<Network?>()
        val failed = AtomicReference<String?>()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                network = n
                result.set(n)
            }

            override fun onLost(n: Network) {
                if (network == n) network = null
            }

            override fun onUnavailable() {
                failed.set("unavailable")
            }
        }
        callback = cb
        if (wanted.isNotEmpty()) {
            status(ctx.getString(R.string.wifi_joining, wanted))
            val b = WifiNetworkSpecifier.Builder().setSsid(wanted)
            if (password.isNotEmpty()) b.setWpa2Passphrase(password)
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(b.build())
                .build()
            try {
                cm.requestNetwork(req, cb, timeoutMs.toInt())
            } catch (e: SecurityException) {
                callback = null
                throw LocalizedIOException(ctx.getString(R.string.err_wifi_not_allowed))
            }
        } else {
            status(ctx.getString(R.string.wifi_searching))
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, cb)
        }
        val deadline = System.currentTimeMillis() + (if (wanted.isNotEmpty()) timeoutMs else 4000L)
        while (true) {
            result.get()?.let {
                acquireLock()
                return it
            }
            if (cancelled()) {
                releaseInternal()
                throw CancelledException()
            }
            if (failed.get() != null || System.currentTimeMillis() > deadline) {
                releaseInternal()
                if (wanted.isEmpty()) {
                    // No Wi-Fi client connection: maybe the camera uses the phone's hotspot. Try normal routing.
                    unbound = true
                    return null
                }
                throw LocalizedIOException(ctx.getString(R.string.err_wifi_join_failed, wanted))
            }
            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                throw CancelledException()
            }
        }
    }

    /** Waits until the network is back (e.g. after the camera restarted its Wi-Fi). */
    fun awaitNetwork(timeoutMs: Long, cancelled: () -> Boolean): Network? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            network?.let { return it }
            if (cancelled()) throw CancelledException()
            try {
                Thread.sleep(150)
            } catch (e: InterruptedException) {
                throw CancelledException()
            }
        }
        return network
    }

    @Suppress("DEPRECATION")
    private fun acquireLock() {
        if (wifiLock?.isHeld == true) return
        try {
            val mode = if (Build.VERSION.SDK_INT >= 34) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            val l = wm.createWifiLock(mode, "ztransfer")
            l.setReferenceCounted(false)
            l.acquire()
            wifiLock = l
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun release() = releaseInternal()

    private fun releaseInternal() {
        unbound = false
        callback?.let {
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        callback = null
        network = null
        requestedSsid = null
        try {
            wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    /** Mobile-data and VPN interface names as Android reports them right now. */
    @Suppress("DEPRECATION")
    private fun excludedInterfaces(): HashSet<String> {
        val out = HashSet<String>()
        try {
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                ) continue
                cm.getLinkProperties(n)?.interfaceName?.let { out.add(it) }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** True when Android would send this app's normal traffic into a VPN. */
    fun appTrafficInVpn(): Boolean = try {
        val n = cm.activeNetwork
        n != null && cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    } catch (_: Exception) {
        false
    }

    /**
     * The local interface (e.g. the phone's hotspot) whose own subnet contains [target].
     * Mobile-data and VPN interfaces never qualify.
     */
    fun localRoute(target: Inet4Address, skipInterface: String? = null): RoutePolicy.Candidate? {
        val list = candidates() ?: return null
        val excluded = excludedInterfaces()
        if (skipInterface != null) excluded.add(skipInterface)
        return RoutePolicy.pickLocal(list, target, excluded)
    }

    /**
     * True when a local network other than mobile data/VPN is up without a Wi-Fi client connection,
     * typically Ethernet on a TV (or the phone's hotspot).
     */
    fun hasLan(): Boolean {
        val list = candidates() ?: return false
        val excluded = excludedInterfaces()
        for (c in list) {
            if (!c.up || c.loopback || c.name in excluded || RoutePolicy.isExcludedName(c.name)) continue
            if (c.prefixLength in 8..30) return true
        }
        return false
    }

    private fun candidates(): List<RoutePolicy.Candidate>? {
        val list = ArrayList<RoutePolicy.Candidate>()
        try {
            val all = NetworkInterface.getNetworkInterfaces() ?: return null
            while (all.hasMoreElements()) {
                val ni = all.nextElement()
                val up = try {
                    ni.isUp
                } catch (_: Exception) {
                    true
                }
                val loop = try {
                    ni.isLoopback
                } catch (_: Exception) {
                    false
                }
                for (ia in ni.interfaceAddresses) {
                    val a = ia.address as? Inet4Address ?: continue
                    list.add(RoutePolicy.Candidate(ni.name, a, ia.networkPrefixLength.toInt(), up, loop))
                }
            }
        } catch (_: Exception) {
            return null
        }
        return list
    }

    /** True when [target] lies inside one of the subnets of the given Wi-Fi network. */
    fun isOnLink(net: Network, target: Inet4Address): Boolean {
        val lp = try {
            cm.getLinkProperties(net)
        } catch (_: Exception) {
            null
        } ?: return false
        for (la in lp.linkAddresses) {
            val a = la.address as? Inet4Address ?: continue
            if (RoutePolicy.inSubnet(target, a, la.prefixLength)) return true
        }
        return false
    }

    fun interfaceOf(net: Network): String? = try {
        cm.getLinkProperties(net)?.interfaceName
    } catch (_: Exception) {
        null
    }

    class Found(val name: String, val host: String, val port: Int, val apps: String?)

    /**
     * Looks for cameras announcing PTP/IP via mDNS (_ptp._tcp) on the given network (null = the
     * device's local network, e.g. Ethernet on a TV). Blocking. With [firstOnly] it returns as soon
     * as one camera answers. Only IPv4 addresses are returned.
     */
    fun discover(net: Network?, timeoutMs: Long, firstOnly: Boolean = false, cancelled: () -> Boolean = { false }): List<Found> {
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val services = ArrayList<NsdServiceInfo>()
        val lock = Object()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo?) {
                if (info != null) synchronized(lock) { services.add(info) }
            }

            override fun onServiceLost(info: NsdServiceInfo?) {}
        }
        val direct = Executor { it.run() }
        var started = false
        if (net != null && Build.VERSION.SDK_INT >= 33) {
            try {
                nsd.discoverServices("_ptp._tcp", NsdManager.PROTOCOL_DNS_SD, net, direct, listener)
                started = true
            } catch (_: Throwable) {
            }
        }
        if (!started) nsd.discoverServices("_ptp._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end && !cancelled()) {
            if (firstOnly && synchronized(lock) { services.isNotEmpty() }) {
                // give a second camera announced at the same moment a short chance, then stop
                try {
                    Thread.sleep(150)
                } catch (_: InterruptedException) {
                }
                break
            }
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                break
            }
        }
        try {
            nsd.stopServiceDiscovery(listener)
        } catch (_: Exception) {
        }
        val found = ArrayList<Found>()
        val copy = synchronized(lock) { ArrayList(services) }
        for (s in copy) {
            if (cancelled()) break
            val r = resolve(nsd, s) ?: continue
            val addr = ipv4Of(r) ?: continue
            val apps = try {
                r.attributes["apps"]?.let { String(it, Charsets.UTF_8) }
            } catch (_: Exception) {
                null
            }
            found.add(Found(r.serviceName ?: addr, addr, r.port, apps))
            if (firstOnly) break
        }
        return found
    }

    /** The IPv4 address of a resolved service (cameras may also announce IPv6 link-local ones). */
    @Suppress("DEPRECATION")
    private fun ipv4Of(r: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                for (a in r.hostAddresses) if (a is Inet4Address) return a.hostAddress
            } catch (_: Throwable) {
            }
        }
        val h = r.host
        return if (h is Inet4Address) h.hostAddress else null
    }

    /** True when Android has verified Internet access on [net] – a camera's own Wi-Fi never has. */
    fun hasInternet(net: Network): Boolean = try {
        cm.getNetworkCapabilities(net)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    } catch (_: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    private fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
        val res = AtomicReference<NsdServiceInfo?>()
        val done = java.util.concurrent.CountDownLatch(1)
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    done.countDown()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                    res.set(serviceInfo)
                    done.countDown()
                }
            })
            done.await(4, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: Exception) {
        }
        return res.get()
    }
}

/** Creates sockets whose source address is fixed to one local interface (e.g. the hotspot). */
class LocalBoundSocketFactory(private val local: InetAddress) : SocketFactory() {
    private fun bound(): Socket {
        val s = Socket()
        try {
            s.bind(InetSocketAddress(local, 0))
        } catch (e: IOException) {
            try {
                s.close()
            } catch (_: Exception) {
            }
            throw e
        }
        return s
    }

    override fun createSocket(): Socket = bound()

    override fun createSocket(host: String, port: Int): Socket {
        val addr = RoutePolicy.parseIpv4(host) ?: throw IOException("Only IP addresses are allowed")
        return createSocket(addr, port)
    }

    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket = createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int): Socket {
        val s = bound()
        s.connect(InetSocketAddress(host, port))
        return s
    }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket = createSocket(address, port)
}
