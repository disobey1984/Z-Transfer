package app.ztransfer.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import app.ztransfer.camera.Kind
import app.ztransfer.local.LocalItem
import app.ztransfer.media.MovAudio
import app.ztransfer.ui.Decoders
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.cert.X509Certificate
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Streams pictures and videos from the gallery to a Chromecast / Google TV in the same Wi-Fi.
 * Everything – the search, the connection to the TV and the little web server the TV fetches
 * from – is bound to the Wi-Fi network, so nothing can go out over mobile data.
 * Blocking methods: call them on a worker thread.
 */
class CastController(private val ctx: Context, private val listener: CastSession.Listener) {
    companion object {
        /** Long edge of pictures sent to the TV (4K). */
        const val CAST_EDGE = 3840
    }

    class Device(val name: String, val host: Inet4Address, val port: Int)

    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private var session: CastSession? = null
    private var server: MediaServer? = null

    @Volatile
    var device: Device? = null
        private set

    val isActive: Boolean get() = session != null

    /** The Wi-Fi to stream in (a Wi-Fi with Internet – the home network – is preferred). */
    @Suppress("DEPRECATION")
    fun wifiNetwork(): Network? {
        var any: Network? = null
        try {
            for (n in cm.allNetworks) {
                val c = cm.getNetworkCapabilities(n) ?: continue
                if (!c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return n
                if (any == null) any = n
            }
        } catch (_: Exception) {
        }
        return any
    }

    /** Looks for Cast devices (_googlecast._tcp) in [net]. */
    @Suppress("DEPRECATION")
    fun discover(net: Network, timeoutMs: Long): List<Device> {
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val found = ArrayList<NsdServiceInfo>()
        val lock = Object()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo?) {
                if (info != null) synchronized(lock) { found.add(info) }
            }

            override fun onServiceLost(info: NsdServiceInfo?) {}
        }
        var started = false
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, net, Executor { it.run() }, listener)
                started = true
            } catch (_: Throwable) {
            }
        }
        if (!started) nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            Thread.sleep(timeoutMs)
        } catch (_: InterruptedException) {
        }
        try {
            nsd.stopServiceDiscovery(listener)
        } catch (_: Exception) {
        }
        val out = ArrayList<Device>()
        for (s in synchronized(lock) { ArrayList(found) }) {
            val r = resolve(nsd, s) ?: continue
            val host = ipv4(r) ?: continue
            if (out.any { it.host == host }) continue
            val fn = try {
                r.attributes["fn"]?.let { String(it, Charsets.UTF_8) }
            } catch (_: Exception) {
                null
            }
            out.add(Device(fn?.takeIf { it.isNotBlank() } ?: r.serviceName ?: host.hostAddress ?: "TV", host, if (r.port > 0) r.port else 8009))
        }
        out.sortBy { it.name.lowercase() }
        return out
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

    @Suppress("DEPRECATION")
    private fun ipv4(r: NsdServiceInfo): Inet4Address? {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                for (a in r.hostAddresses) if (a is Inet4Address) return a
            } catch (_: Throwable) {
            }
        }
        return r.host as? Inet4Address
    }

    /** Connects to [dev] and starts Google's media player on it. */
    fun start(dev: Device, net: Network) {
        stop()
        val local = localAddress(net) ?: throw IOException("no Wi-Fi address")
        val srv = MediaServer(local)
        val s = CastSession({ tls(net, dev) }, listener)
        try {
            s.open(20000)
        } catch (e: Exception) {
            s.close()
            srv.close()
            throw e
        }
        server = srv
        session = s
        device = dev
    }

    private fun localAddress(net: Network): Inet4Address? = try {
        cm.getLinkProperties(net)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address } as? Inet4Address
    } catch (_: Exception) {
        null
    }

    /** TLS to the TV through the Wi-Fi. Cast devices use their own certificates, so any is accepted. */
    private fun tls(net: Network, dev: Device): Socket {
        val plain = net.socketFactory.createSocket()
        plain.connect(InetSocketAddress(dev.host, dev.port), 8000)
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val sc = SSLContext.getInstance("TLS")
        sc.init(null, tm, null)
        val ssl = sc.socketFactory.createSocket(plain, dev.host.hostAddress, dev.port, true) as SSLSocket
        ssl.startHandshake()
        return ssl
    }

    /**
     * Shows a picture on the TV (RAW and HEIF are converted to JPEG, at most 4K; for a video its
     * first frame). Pictures go out strictly one after another: this returns only when the TV has
     * fetched the whole picture, so a slow picture can never overtake a newer one or be cut off.
     * [wanted] is asked once more after the slow decoding: false (the user swiped on) skips sending.
     * Returns true when the picture was sent.
     */
    fun showImage(item: LocalItem, wanted: () -> Boolean = { true }): Boolean {
        val s = session ?: return false
        val srv = server ?: return false
        val bmp = castBitmap(item) ?: throw IOException("cannot decode")
        val bos = ByteArrayOutputStream(1 shl 20)
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, bos)
        bmp.recycle()
        if (!wanted()) return false
        val url = srv.publish(MediaServer.ByteSource(bos.toByteArray(), "image/jpeg"), item.name.substringBeforeLast('.') + ".jpg")
        s.load(url, "image/jpeg", "BUFFERED", 4, item.name)
        srv.awaitServed(url, 15000)
        srv.clearExcept(url)
        return true
    }

    /**
     * The picture for the TV, at most [CAST_EDGE] pixels on the long side. Decoded straight to that
     * size: the full 20+ MP picture (the NEF preview is full resolution) as a heap bitmap ran out
     * of memory and the RAW picture was silently skipped on the TV.
     */
    private fun castBitmap(item: LocalItem): Bitmap? {
        if (item.isVideo) return Decoders.videoFrame(ctx, item.uri, CAST_EDGE)
        if (item.kind == Kind.RAW) {
            val p = Decoders.nefPreview(ctx, item.uri, 0)
            if (p != null) {
                val b = scaled(ImageDecoder.createSource(ByteBuffer.wrap(p.bytes)))
                if (b != null) return rotated(b, p.rotation)
            }
        }
        scaled(ImageDecoder.createSource(ctx.contentResolver, item.uri))?.let { return it }
        // last resort (e.g. HEIF without a system decoder): whatever the viewer can show
        return Decoders.full(ctx, item, CAST_EDGE)?.let { f ->
            try {
                f.region?.recycle()
            } catch (_: Throwable) {
            }
            f.bitmap
        }
    }

    private fun scaled(src: ImageDecoder.Source): Bitmap? = try {
        ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val f = minOf(1.0, CAST_EDGE.toDouble() / maxOf(w, h, 1))
            dec.setTargetSize(maxOf(1, (w * f).toInt()), maxOf(1, (h * f).toInt()))
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: Throwable) {
        null
    }

    private fun rotated(b: Bitmap, deg: Int): Bitmap {
        if (deg == 0) return b
        val m = Matrix()
        m.postRotate(deg.toFloat())
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        if (r !== b) b.recycle()
        return r
    }

    /**
     * Plays a video on the TV. Nikon MOV files carry PCM sound, which the TV's player cannot
     * decode; if the original does not play, the same video is sent without its sound track.
     * Returns true in that case. Throws [CastSession.CastException] if the TV cannot play it at all.
     */
    fun playVideo(item: LocalItem): Boolean {
        val s = session ?: return false
        val srv = server ?: return false
        srv.clear()
        var fallback: String? = null
        val ext = item.name.substringAfterLast('.', "").uppercase()
        if (ext == "MOV" || ext == "MP4" || ext == "M4V") {
            val audio = try {
                ctx.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).channel.use { MovAudio.parse(it) }
                }
            } catch (_: Exception) {
                null
            }
            if (audio != null && audio.needsSoftwarePcm) {
                fallback = srv.publish(UriSource(ctx, item.uri, audio.trakTypeOffset, "free".toByteArray(Charsets.US_ASCII)), item.name)
            }
        }
        val primary = srv.publish(UriSource(ctx, item.uri, -1, null), item.name)
        return s.loadVideo(primary, fallback, "video/mp4", item.name)
    }

    fun play() = session?.play()
    fun pause() = session?.pause()

    /** Ends streaming: closes the player on the TV and stops the web server. */
    fun stop() {
        try {
            session?.stop()
        } catch (_: Exception) {
        }
        try {
            server?.close()
        } catch (_: Exception) {
        }
        session = null
        server = null
        device = null
    }

    /** Connection lost on the TV side: forget the session without sending anything. */
    fun dropped() {
        try {
            session?.close()
        } catch (_: Exception) {
        }
        try {
            server?.close()
        } catch (_: Exception) {
        }
        session = null
        server = null
        device = null
    }
}

/** A file from the gallery, optionally with a few bytes replaced (to hide the PCM sound track). */
private class UriSource(ctx: Context, uri: Uri, private val patchAt: Long, private val patch: ByteArray?) : MediaServer.Source {
    private val pfd: ParcelFileDescriptor = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("cannot open")
    private val channel = FileInputStream(pfd.fileDescriptor).channel
    override val length: Long = pfd.statSize
    override val contentType: String get() = "video/mp4"

    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (pos >= length) return -1
        val n = channel.read(ByteBuffer.wrap(buf, off, minOf(len.toLong(), length - pos).toInt()), pos)
        if (n <= 0) return -1
        val p = patch
        if (p != null && pos < patchAt + p.size && pos + n > patchAt) {
            var q = maxOf(patchAt, pos)
            val end = minOf(patchAt + p.size, pos + n)
            while (q < end) {
                buf[off + (q - pos).toInt()] = p[(q - patchAt).toInt()]
                q++
            }
        }
        return n
    }

    override fun close() {
        try {
            channel.close()
        } catch (_: Exception) {
        }
        try {
            pfd.close()
        } catch (_: Exception) {
        }
    }
}
