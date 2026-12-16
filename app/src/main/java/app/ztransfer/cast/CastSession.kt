package app.ztransfer.cast

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A Cast v2 session with Google's Default Media Receiver (pure Kotlin, tested against a simulated
 * receiver). Opens the TLS socket via [connect], launches the receiver app and sends media
 * commands. Status updates arrive on a background thread through [Listener].
 */
class CastSession(private val connect: () -> Socket, private val listener: Listener) : Closeable {
    interface Listener {
        /** [state]: PLAYING, PAUSED, BUFFERING or IDLE; [idleReason] e.g. FINISHED or ERROR. */
        fun onMediaStatus(state: String, idleReason: String?, positionSec: Double, durationSec: Double)

        /** The connection ended ([error] null: the receiver app was closed on the TV). */
        fun onClosed(error: Exception?)
    }

    class CastException(message: String) : IOException(message)

    companion object {
        const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
        const val NS_MEDIA = "urn:x-cast:com.google.cast.media"
        const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"
        const val SENDER = "sender-0"
        const val RECEIVER = "receiver-0"
    }

    private lateinit var socket: Socket
    private lateinit var out: OutputStream
    private val writeLock = Any()
    private val requestIds = AtomicInteger(1)
    private val replies = ConcurrentHashMap<Int, LinkedBlockingQueue<Map<String, Any?>>>()
    private val receiverStatus = LinkedBlockingQueue<Map<String, Any?>>()
    private val mediaStatus = LinkedBlockingQueue<Map<String, Any?>>()

    @Volatile
    private var closed = false

    @Volatile
    var transportId: String? = null
        private set

    @Volatile
    private var appSessionId: String? = null

    @Volatile
    var mediaSessionId: Int = 0
        private set

    /** Connects and launches the Default Media Receiver. Blocking. */
    fun open(timeoutMs: Long) {
        socket = connect()
        out = BufferedOutputStream(socket.getOutputStream())
        val input = DataInputStream(socket.getInputStream().buffered())
        daemon("cast-reader") { readLoop(input) }
        send(RECEIVER, NS_CONNECTION, """{"type":"CONNECT"}""")
        daemon("cast-heartbeat") {
            while (!closed) {
                try {
                    Thread.sleep(5000)
                    if (!closed) send(RECEIVER, NS_HEARTBEAT, """{"type":"PING"}""")
                } catch (_: Exception) {
                    break
                }
            }
        }
        val id = requestIds.getAndIncrement()
        send(RECEIVER, NS_RECEIVER, """{"type":"LAUNCH","appId":"$DEFAULT_MEDIA_RECEIVER","requestId":$id}""")
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0 || closed) throw CastException("receiver app did not start")
            val st = receiverStatus.poll(left, TimeUnit.MILLISECONDS) ?: continue
            if (st["type"] == "LAUNCH_ERROR") throw CastException("launch refused: ${st["reason"] ?: "?"}")
            val app = findApp(st) ?: continue
            val tid = app["transportId"] as? String ?: continue
            transportId = tid
            appSessionId = app["sessionId"] as? String
            break
        }
        send(transportId!!, NS_CONNECTION, """{"type":"CONNECT","origin":{}}""")
    }

    private fun findApp(st: Map<String, Any?>): Map<String, Any?>? {
        val apps = Json.arr(Json.obj(st["status"])?.get("applications")) ?: return null
        for (a in apps) {
            val m = Json.obj(a) ?: continue
            if (m["appId"] == DEFAULT_MEDIA_RECEIVER) return m
        }
        return null
    }

    /**
     * Loads [url] on the TV. [streamType]: BUFFERED for pictures and videos.
     * Throws [CastException] when the receiver refuses the request.
     */
    fun load(url: String, contentType: String, streamType: String, metadataType: Int, title: String, timeoutMs: Long = 20000) {
        val tid = transportId ?: throw CastException("not connected")
        mediaStatus.clear()
        val media = """{"contentId":${Json.quote(url)},"contentType":${Json.quote(contentType)},""" +
            """"streamType":"$streamType","metadata":{"metadataType":$metadataType,"title":${Json.quote(title)}}}"""
        val reply = request(tid, NS_MEDIA, """"type":"LOAD","sessionId":${Json.quote(appSessionId ?: "")},"media":$media,"autoplay":true,"currentTime":0""", timeoutMs)
        val type = reply["type"] as? String
        if (type != "MEDIA_STATUS") throw CastException(type ?: "no answer")
        updateMediaSession(reply)
    }

    /**
     * Waits until a loaded video really plays. True: playing (or still buffering when the time is up),
     * false: the receiver reported an error, e.g. a format it cannot decode.
     */
    fun awaitPlayback(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return true
            if (closed) return false
            val st = mediaStatus.poll(left, TimeUnit.MILLISECONDS) ?: return true
            when (st["type"]) {
                "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> return false
            }
            val s = Json.obj(Json.arr(st["status"])?.firstOrNull()) ?: continue
            when (s["playerState"]) {
                "PLAYING", "PAUSED" -> return true
                "IDLE" -> if (s["idleReason"] == "ERROR") return false
            }
        }
    }

    /**
     * Video with a fallback: loads [primary]; if the TV cannot play it, loads [fallback]
     * (e.g. the same video without its PCM sound track). Returns true when the fallback was used.
     * Throws [CastException] if neither plays.
     */
    fun loadVideo(primary: String, fallback: String?, contentType: String, title: String, waitMs: Long = 12000): Boolean {
        val ok = try {
            load(primary, contentType, "BUFFERED", 0, title)
            awaitPlayback(waitMs)
        } catch (e: CastException) {
            false
        }
        if (ok) return false
        if (fallback == null) throw CastException("unsupported")
        load(fallback, contentType, "BUFFERED", 0, title)
        if (!awaitPlayback(waitMs)) throw CastException("unsupported")
        return true
    }

    fun play() = mediaCommand("PLAY", "")
    fun pause() = mediaCommand("PAUSE", "")
    fun seek(seconds: Double) = mediaCommand("SEEK", ""","currentTime":$seconds""")

    private fun mediaCommand(type: String, extra: String) {
        val tid = transportId ?: return
        val msi = mediaSessionId
        if (msi == 0) return
        val id = requestIds.getAndIncrement()
        send(tid, NS_MEDIA, """{"type":"$type","mediaSessionId":$msi,"requestId":$id$extra}""")
    }

    /** Ends the receiver app on the TV and closes the connection. */
    fun stop() {
        try {
            val sid = appSessionId
            if (sid != null && !closed) {
                val id = requestIds.getAndIncrement()
                send(RECEIVER, NS_RECEIVER, """{"type":"STOP","sessionId":${Json.quote(sid)},"requestId":$id}""")
            }
        } catch (_: Exception) {
        }
        close()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    private fun request(dest: String, ns: String, body: String, timeoutMs: Long): Map<String, Any?> {
        val id = requestIds.getAndIncrement()
        val q = LinkedBlockingQueue<Map<String, Any?>>()
        replies[id] = q
        try {
            send(dest, ns, "{$body,\"requestId\":$id}")
            return q.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: throw CastException("no answer from the TV")
        } finally {
            replies.remove(id)
        }
    }

    private fun send(dest: String, ns: String, payload: String) {
        if (closed) throw CastException("closed")
        synchronized(writeLock) {
            CastProto.write(out, CastMessage(SENDER, dest, ns, payload))
        }
    }

    private fun updateMediaSession(st: Map<String, Any?>) {
        val s = Json.obj(Json.arr(st["status"])?.firstOrNull()) ?: return
        (s["mediaSessionId"] as? Double)?.let { mediaSessionId = it.toInt() }
    }

    private fun readLoop(input: DataInputStream) {
        var error: Exception? = null
        try {
            while (!closed) {
                val m = CastProto.read(input)
                val json = try {
                    Json.obj(Json.parse(m.payload))
                } catch (_: Exception) {
                    null
                } ?: continue
                val type = json["type"] as? String
                (json["requestId"] as? Double)?.toInt()?.let { id -> if (id > 0) replies[id]?.offer(json) }
                when (m.namespace) {
                    NS_HEARTBEAT -> if (type == "PING") send(m.source, NS_HEARTBEAT, """{"type":"PONG"}""")
                    NS_CONNECTION -> if (type == "CLOSE" && (m.source == transportId || m.source == RECEIVER)) break
                    NS_RECEIVER -> {
                        receiverStatus.offer(json)
                        // our app was closed on the TV (or replaced by another app)
                        if (type == "RECEIVER_STATUS" && transportId != null && findApp(json) == null) break
                    }
                    NS_MEDIA -> {
                        mediaStatus.offer(json)
                        if (type == "MEDIA_STATUS") {
                            updateMediaSession(json)
                            val s = Json.obj(Json.arr(json["status"])?.firstOrNull())
                            if (s != null) {
                                val dur = (Json.obj(s["media"])?.get("duration") as? Double) ?: 0.0
                                listener.onMediaStatus(
                                    s["playerState"] as? String ?: "IDLE", s["idleReason"] as? String,
                                    (s["currentTime"] as? Double) ?: 0.0, dur,
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (!closed) error = e
        }
        val wasOpen = !closed
        close()
        if (wasOpen) listener.onClosed(error)
    }

    private fun daemon(name: String, body: () -> Unit) {
        val t = Thread({ body() }, name)
        t.isDaemon = true
        t.start()
    }
}
