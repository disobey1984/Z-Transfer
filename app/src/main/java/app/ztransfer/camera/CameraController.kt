package app.ztransfer.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Network
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.Settings
import app.ztransfer.media.ExifData
import app.ztransfer.search.SearchItem
import app.ztransfer.ptp.CameraLink
import app.ztransfer.ptp.CancelledException
import app.ztransfer.ptp.ObjectInfo
import app.ztransfer.ptp.Ptp
import app.ztransfer.ptp.PtpCamera
import app.ztransfer.ptp.PtpEvent
import app.ztransfer.ptp.PtpException
import app.ztransfer.ptp.PairingReconnectException
import app.ztransfer.ptp.PtpInitFailException
import app.ztransfer.ptp.PtpIpTransport
import app.ztransfer.ptp.Reconnect
import app.ztransfer.ptp.StorageWriteException
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A file on the camera's memory card. */
class CamFile(
    val handle: Int,
    val name: String,
    val size: Long,
    val dateStr: String,
    val date: Long,
    val storageId: Int,
) : SearchItem {
    val kind = kindForName(name)
    val ext: String get() = name.substringAfterLast('.', "").uppercase()
    val key: String get() = "$name|$size|$dateStr"

    @Volatile
    var downloaded = false

    override val searchName: String get() = name
    override val searchKind: Kind get() = kind
    override val searchDate: Long get() = date
    override val searchSize: Long get() = size
    override val searchDownloaded: Boolean? get() = downloaded
    override val searchDurationMs: Long get() = 0
    override val searchWidth: Int get() = 0
    override val searchHeight: Int get() = 0
    override val searchMeta: ExifData? get() = null
}

/** The camera no longer has the expected file under the remembered handle. */
class FileChangedException(val fileName: String) :
    RuntimeException("$fileName is no longer found under the same handle on the camera")

class PairingRequest(val code: String) {
    private val latch = CountDownLatch(1)

    @Volatile
    private var result = false

    @Volatile
    var answered = false
        private set

    fun answer(ok: Boolean) {
        if (answered) return
        answered = true
        result = ok
        latch.countDown()
    }

    fun await(cancelled: () -> Boolean): Boolean {
        while (!latch.await(200, TimeUnit.MILLISECONDS)) {
            if (cancelled()) return false
        }
        return result
    }
}

/**
 * Owns the connection to the camera and the list of files on the card.
 * Listeners are always called on the main thread.
 */
class CameraController(private val app: App) {
    enum class State { DISCONNECTED, CONNECTING, CONNECTED }

    interface Listener {
        fun onCameraState() {}
        fun onCameraFiles() {}
        fun onPairingRequest(req: PairingRequest) {}
    }

    @Volatile
    var state = State.DISCONNECTED
        private set

    @Volatile
    var status = ""
        private set

    @Volatile
    var error: String? = null
        private set

    @Volatile
    var cameraName = ""
        private set

    /** DCIM sub-folder for files from the connected camera, e.g. "Nikon Z50II". */
    @Volatile
    var cameraFolder = CameraNames.LEGACY_FOLDER
        private set

    @Volatile
    var listing = false
        private set

    @Volatile
    var listTotal = 0
        private set

    @Volatile
    var camera: PtpCamera? = null
        private set

    private val filesLock = Any()
    private val fileList = ArrayList<CamFile>()

    /** Snapshot of the files, newest first. */
    val files: List<CamFile> get() = synchronized(filesLock) { ArrayList(fileList) }

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var cancel = false

    /** Set when Android refused binding to the Wi-Fi network (typically an always-on VPN). */
    @Volatile
    var vpnBlocked = false

    @Volatile
    var pendingPairing: PairingRequest? = null
        private set

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)

    private fun fireState() = App.ui { for (l in listeners) l.onCameraState() }
    private fun fireFiles() = App.ui { for (l in listeners) l.onCameraFiles() }

    private fun setStatus(s: String) {
        status = s
        fireState()
    }

    fun connect() {
        if (state != State.DISCONNECTED) return
        cancel = false
        vpnBlocked = false
        lostDuringQueue = false
        error = null
        state = State.CONNECTING
        status = app.getString(R.string.status_starting)
        synchronized(filesLock) { fileList.clear() }
        fireFiles()
        fireState()
        worker.execute { runConnect() }
    }

    fun cancelOrDisconnect() {
        cancel = true
        lostDuringQueue = false
        pendingPairing?.answer(false)
        val cam = camera
        worker.execute {
            try {
                cam?.close()
            } catch (_: Exception) {
            }
            if (camera === cam) camera = null
            listing = false
            app.wifi.release()
            if (state != State.DISCONNECTED) {
                state = State.DISCONNECTED
                status = ""
                fireState()
            }
        }
        app.downloads.cancelAll(keepPartial = true)
    }

    private val linkCallbacks = object : CameraLink.Callbacks {
        override fun status(step: CameraLink.Step, attempt: Int) = setStatus(
            when (step) {
                CameraLink.Step.CONNECTING -> app.getString(R.string.step_connecting)
                CameraLink.Step.PREPARING_PAIRING -> app.getString(R.string.step_preparing_pairing)
                CameraLink.Step.CONFIRM_ON_CAMERA -> app.getString(R.string.step_confirm_on_camera)
                CameraLink.Step.PAIRED_RESTARTING -> app.getString(R.string.step_paired_restart)
                CameraLink.Step.RECONNECTING -> app.getString(R.string.step_reconnecting, attempt)
            }
        )

        override fun endpoint(): CameraLink.Endpoint {
            val w = app.wifi
            var net: Network? = null
            if (!w.unbound) {
                net = w.awaitNetwork(15000) { cancel }
                if (net == null) {
                    // Wi-Fi did not come back by itself (e.g. after the camera restarted it): ask again.
                    net = w.acquire(app.settings.ssid, app.settings.password, 60000, { cancel }) { setStatus(it) }
                }
            }
            return route(w, net, app.settings.host.trim())
        }

        override fun isPaired(cameraKey: String) = app.settings.isPaired(cameraKey)
        override fun setPaired(cameraKey: String, paired: Boolean) = app.settings.setPaired(cameraKey, paired)
        override fun confirmPairingCode(expected: String): Boolean {
            val req = PairingRequest(expected)
            pendingPairing = req
            setStatus(app.getString(R.string.status_pairing_code))
            App.ui { for (l in listeners) l.onPairingRequest(req) }
            val ok = req.await { cancel }
            pendingPairing = null
            return ok
        }

        override fun isCancelled() = cancel
    }

    /**
     * Chooses how to reach the camera. Only two kinds of route are allowed, both of which can never
     * use mobile data: a socket bound to the Wi-Fi network, or the local hotspot interface whose
     * subnet contains the camera. Anything else fails with [NoCameraRouteException].
     */
    private fun route(w: WifiLink, net: Network?, host: String): CameraLink.Endpoint {
        val literal = RoutePolicy.parseIpv4(host)
        // With the default address the camera may be in its own Wi-Fi (direct connection) or in the
        // same home network as this device (camera joined the router, e.g. for a TV stick). In the
        // home network it is found via mDNS.
        val auto = host.isBlank() || host == Settings.DEFAULT_HOST
        if (net != null) {
            if (auto && (literal == null || !w.isOnLink(net, literal) || w.hasInternet(net))) {
                findCamera(w, net)?.let { found ->
                    if (w.isOnLink(net, found)) return boundEndpoint(net, found.hostAddress ?: host)
                }
            }
            val addr: InetAddress = literal ?: try {
                // Name lookups go through the Wi-Fi only, never through the mobile network.
                net.getAllByName(host).firstOrNull { it is Inet4Address }
            } catch (_: Exception) {
                null
            } ?: throw NoCameraRouteException(NoCameraRouteException.BAD_HOST)
            if (addr is Inet4Address && !w.isOnLink(net, addr)) {
                // The camera may hang off the phone's hotspot while the phone is also in another Wi-Fi.
                w.localRoute(addr, w.interfaceOf(net))?.let { return localEndpoint(w, it, addr) }
                // Default address, but no camera answered in this network: say so instead of
                // sending 192.168.1.1 to the router.
                if (auto) throw LocalizedIOException(app.getString(R.string.err_not_found_network))
            }
            return boundEndpoint(net, addr.hostAddress ?: host)
        }
        // No Wi-Fi client connection: the camera is in the phone's own hotspot, or the device (e.g. a
        // TV on a network cable) and the camera are in the same home network.
        val target = literal ?: throw NoCameraRouteException(NoCameraRouteException.BAD_HOST)
        if (!auto || !w.hasLan()) {
            val local = w.localRoute(target) ?: throw NoCameraRouteException(NoCameraRouteException.NO_WIFI)
            return localEndpoint(w, local, target)
        }
        // Search first: in a home network 192.168.1.1 may well be the router, not the camera.
        findCamera(w, null)?.let { found -> w.localRoute(found)?.let { return localEndpoint(w, it, found) } }
        w.localRoute(target)?.let { return localEndpoint(w, it, target) }
        throw LocalizedIOException(app.getString(R.string.err_not_found_network))
    }

    /** Socket bound to the Wi-Fi network – the only kind of route that may go through a router. */
    private fun boundEndpoint(net: Network, hostText: String): CameraLink.Endpoint {
        val bound = net.socketFactory
        try {
            bound.createSocket().close()
        } catch (e: Exception) {
            // An always-on VPN without bypass forbids binding to the Wi-Fi (EPERM). Normal routing
            // would hand the traffic to the VPN, which may send it out over mobile data: refuse.
            vpnBlocked = true
            throw NoCameraRouteException(NoCameraRouteException.VPN)
        }
        return CameraLink.Endpoint(bound, hostText, Ptp.DEFAULT_PORT)
    }

    /** Looks for a camera via mDNS in [net] (null = local network without Wi-Fi, e.g. Ethernet). */
    private fun findCamera(w: WifiLink, net: Network?): Inet4Address? {
        setStatus(app.getString(R.string.status_searching_camera))
        val list = try {
            w.discover(net, 4000, firstOnly = true) { cancel }
        } catch (_: Exception) {
            emptyList()
        }
        if (cancel) throw CancelledException()
        for (f in list) RoutePolicy.parseIpv4(f.host)?.let { return it }
        return null
    }

    private fun localEndpoint(w: WifiLink, c: RoutePolicy.Candidate, target: Inet4Address): CameraLink.Endpoint {
        if (w.appTrafficInVpn()) {
            vpnBlocked = true
            throw NoCameraRouteException(NoCameraRouteException.VPN)
        }
        return CameraLink.Endpoint(LocalBoundSocketFactory(c.address), target.hostAddress ?: "", Ptp.DEFAULT_PORT)
    }

    private fun attach(c: PtpCamera) {
        c.transport.listener = object : PtpIpTransport.Listener {
            override fun onEvent(event: PtpEvent) = onCameraEvent(c, event)
            override fun onDisconnected(cause: Exception?) = onLinkLost(c, cause)
        }
        camera = c
    }

    private fun runConnect() {
        var cam: PtpCamera? = null
        try {
            app.wifi.acquire(app.settings.ssid, app.settings.password, 60000, { cancel }) { setStatus(it) }
            val link = CameraLink(app.settings.guid, app.settings.friendlyName, linkCallbacks)
            cam = link.open(false)
            var storages: IntArray
            try {
                storages = cam.getStorageIds()
            } catch (e: PtpException) {
                if (e.code != Ptp.RC_ACCESS_DENIED) throw e
                // We believed to be paired but the camera says no (profile re-created?): pair again.
                app.settings.setPaired(cam.cameraKey, false)
                cam.abort()
                setStatus(app.getString(R.string.status_pairing_again))
                cam = link.open(true)
                storages = cam.getStorageIds()
            }
            val c = cam
            val di = try {
                c.getDeviceInfo()
            } catch (e: Exception) {
                null
            }
            // Unknown details: this app only pairs with Nikon cameras.
            val maker = di?.manufacturer?.takeIf { it.isNotBlank() } ?: "Nikon"
            val model = di?.model?.takeIf { it.isNotBlank() } ?: c.transport.cameraName
            cameraName = CameraNames.display(maker, model).ifEmpty { app.getString(R.string.camera) }
            cameraFolder = CameraNames.folder(maker, model)
            app.settings.addFolder(cameraFolder)
            attach(c)
            state = State.CONNECTED
            listing = true
            setStatus(app.getString(R.string.status_connected_reading))
            loadFileList(c, storages)
        } catch (e: CancelledException) {
            cam?.abort()
            finishDisconnected(app.getString(R.string.status_cancelled), null)
        } catch (e: Exception) {
            cam?.abort()
            finishDisconnected(app.getString(R.string.status_not_connected), explain(e))
        }
    }

    private fun loadFileList(c: PtpCamera, storages: IntArray) {
        val handles = ArrayList<Int>()
        for (s in storages) {
            for (h in c.getObjectHandles(s)) handles.add(h)
        }
        // Handles grow with each new file: start with the newest
        handles.sortWith(object : Comparator<Int> {
            override fun compare(a: Int, b: Int): Int = Integer.compareUnsigned(b, a)
        })
        listTotal = handles.size
        var denied = 0
        var lastPublish = System.currentTimeMillis()
        val batch = ArrayList<CamFile>()
        for ((i, h) in handles.withIndex()) {
            if (cancel || camera !== c) {
                listing = false
                return
            }
            val info: ObjectInfo = try {
                c.getObjectInfo(h)
            } catch (e: PtpException) {
                if (e.code == Ptp.RC_ACCESS_DENIED) denied++
                continue
            }
            if (info.isFolder || info.filename.isEmpty()) continue
            var size = info.compressedSize
            if (info.sizeUnknown) {
                // 4 GiB or larger (long 4K videos): ask for the real 64-bit size
                size = try {
                    c.getObjectSize64(h)
                } catch (e: Exception) {
                    info.compressedSize
                }
            }
            val f = CamFile(h, info.filename, size, info.captureDate, ObjectInfo.parsePtpDate(info.captureDate), info.storageId)
            f.downloaded = app.index.isDownloaded(f.key)
            batch.add(f)
            val now = System.currentTimeMillis()
            if (now - lastPublish > 400 || i == handles.size - 1) {
                publish(batch)
                batch.clear()
                lastPublish = now
                setStatus(app.getString(R.string.status_reading_list, i + 1, handles.size))
            }
        }
        publish(batch)
        listing = false
        app.index.markExistingInMediaStore(files, app.settings.folders)
        fireFiles()
        val n = files.size
        if (n == 0 && denied > 0) {
            error = app.getString(R.string.err_files_denied)
            setStatus(app.getString(R.string.status_no_files_readable))
        } else {
            setStatus(if (n == 0) app.getString(R.string.status_no_media) else app.resources.getQuantityString(R.plurals.files_on_card, n, n))
        }
    }

    private fun publish(batch: List<CamFile>) {
        if (batch.isEmpty()) return
        synchronized(filesLock) {
            fileList.addAll(batch)
            fileList.sortWith(NEWEST_FIRST)
        }
        fireFiles()
    }

    private fun onCameraEvent(c: PtpCamera, ev: PtpEvent) {
        if (ev.code == Ptp.EC_OBJECT_ADDED && ev.params.isNotEmpty() && !listing) {
            val h = ev.params[0]
            worker.execute {
                if (camera !== c) return@execute
                try {
                    val info = c.getObjectInfo(h)
                    if (!info.isFolder && info.filename.isNotEmpty()) {
                        val f = CamFile(h, info.filename, info.compressedSize, info.captureDate, ObjectInfo.parsePtpDate(info.captureDate), info.storageId)
                        synchronized(filesLock) {
                            if (fileList.none { it.handle == h }) {
                                fileList.add(f)
                                fileList.sortWith(NEWEST_FIRST)
                            }
                        }
                        fireFiles()
                    }
                } catch (_: Exception) {
                }
            }
        } else if (ev.code == Ptp.EC_OBJECT_REMOVED && ev.params.isNotEmpty()) {
            val h = ev.params[0]
            synchronized(filesLock) { fileList.removeAll { it.handle == h } }
            fireFiles()
        }
    }

    private fun onLinkLost(c: PtpCamera, @Suppress("UNUSED_PARAMETER") cause: Exception?) {
        if (camera !== c) return
        camera = null
        if (cancel) return
        if (app.downloads.active) {
            // Keep the file list: the download queue reconnects by itself and continues.
            lostDuringQueue = true
            state = State.CONNECTING
            setStatus(app.getString(R.string.reconnecting_title))
            if (!app.downloads.active) queueEnded(null) // the queue finished in the meantime
            return
        }
        finishDisconnected(app.getString(R.string.connection_interrupted), app.getString(R.string.err_link_lost))
    }

    /** True while the download queue tries to get a dropped link back. */
    @Volatile
    private var lostDuringQueue = false

    val reconnecting: Boolean get() = lostDuringQueue

    /**
     * One reconnect attempt for the download queue (runs on the download thread). Returns true
     * when the camera is back; throws an IOException when this attempt failed.
     */
    fun reconnectForQueue(attempt: Int, total: Int): Boolean {
        if (cancel) throw CancelledException()
        camera?.let { if (it.isConnected) return true }
        lostDuringQueue = true
        state = State.CONNECTING
        setStatus(app.getString(R.string.reconnect_attempt, attempt, total))
        // The Wi-Fi may have gone away with the camera (or the phone switched networks): look again.
        app.wifi.acquire(app.settings.ssid, app.settings.password, 30000, { cancel }) { setStatus(it) }
        val link = CameraLink(app.settings.guid, app.settings.friendlyName, linkCallbacks)
        val c = link.reopen()
        if (cancel) {
            c.abort()
            throw CancelledException()
        }
        attach(c)
        lostDuringQueue = false
        state = State.CONNECTED
        setStatus(app.getString(R.string.status_reconnected))
        return true
    }

    /**
     * After a reconnect the camera must still know the file under the same handle; otherwise
     * the transfer must not continue (it would mix two files).
     */
    fun verifySameFile(c: PtpCamera, f: CamFile) {
        val info = try {
            c.getObjectInfo(f.handle)
        } catch (e: PtpException) {
            if (e.code == Ptp.RC_ACCESS_DENIED) throw e
            throw FileChangedException(f.name)
        }
        if (info.filename != f.name || info.captureDate != f.dateStr) throw FileChangedException(f.name)
    }

    /** Called by the download queue when it stops; ends a pending reconnect state. */
    fun queueEnded(reason: String?) {
        if (!lostDuringQueue) return
        lostDuringQueue = false
        if (camera?.isConnected == true || cancel) return
        finishDisconnected(app.getString(R.string.connection_interrupted), reason ?: app.getString(R.string.err_link_not_back))
    }

    private fun finishDisconnected(s: String, err: String?) {
        camera = null
        listing = false
        state = State.DISCONNECTED
        status = s
        error = err
        if (err != null || cancel) app.wifi.release()
        fireState()
        fireFiles()
    }

    /** Loads the camera's small JPEG thumbnail (runs on the calling thread). */
    fun loadThumb(f: CamFile): Bitmap? {
        val c = camera ?: return null
        return try {
            val bytes = c.getThumb(f.handle)
            if (bytes.isEmpty()) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            null
        }
    }

    fun refresh() {
        val c = camera ?: return
        if (listing) return
        listing = true
        synchronized(filesLock) { fileList.clear() }
        fireFiles()
        worker.execute {
            try {
                loadFileList(c, c.getStorageIds())
            } catch (e: Exception) {
                listing = false
                error = explain(e)
                fireState()
            }
        }
    }

    companion object {
        val NEWEST_FIRST = object : Comparator<CamFile> {
            override fun compare(a: CamFile, b: CamFile): Int {
                if (a.date != b.date) return if (a.date > b.date) -1 else 1
                if (a.name != b.name) return b.name.compareTo(a.name)
                return Integer.compareUnsigned(b.handle, a.handle)
            }
        }

        /** A message for the user, in their language. */
        fun explain(e: Throwable): String {
            val app = App.instance
            val base = explainBase(app, e)
            val vpnError = e is NoCameraRouteException && e.reason == NoCameraRouteException.VPN
            return if (app.camera.vpnBlocked && !vpnError) base + "\n\n" + app.getString(R.string.err_vpn_hint) else base
        }

        private fun explainBase(app: App, e: Throwable): String = when (e) {
            is NoCameraRouteException -> when (e.reason) {
                NoCameraRouteException.VPN -> app.getString(R.string.err_vpn)
                NoCameraRouteException.BAD_HOST -> app.getString(R.string.err_bad_host, app.settings.host)
                else -> app.getString(R.string.err_no_wifi)
            }
            is Reconnect.GaveUpException -> app.resources.getQuantityString(R.plurals.err_gave_up, e.attempts, e.attempts)
            is StorageWriteException -> {
                val m = e.cause?.message ?: ""
                if (m.contains("ENOSPC") || m.contains("No space")) app.getString(R.string.err_storage_full)
                else app.getString(R.string.err_storage, m.ifEmpty { e.cause?.javaClass?.simpleName ?: "?" })
            }
            is FileChangedException -> app.getString(R.string.err_file_changed, e.fileName)
            is PairingReconnectException -> app.getString(R.string.err_not_back_after_pairing)
            is LocalizedIOException -> e.message ?: ""
            is PtpInitFailException -> if (e.reason == 1) app.getString(R.string.err_paired_elsewhere)
            else app.getString(R.string.err_refused, e.reason)
            is PtpException -> if (e.code == Ptp.RC_ACCESS_DENIED) app.getString(R.string.err_access_denied)
            else app.getString(R.string.err_camera_says, e.message ?: "")
            is ConnectException, is NoRouteToHostException -> app.getString(R.string.err_no_answer, app.settings.host)
            is SocketTimeoutException -> app.getString(R.string.err_timeout)
            is EOFException, is SocketException -> app.getString(R.string.err_closed)
            else -> app.getString(R.string.error_x, e.message ?: e.javaClass.simpleName)
        }
    }
}
