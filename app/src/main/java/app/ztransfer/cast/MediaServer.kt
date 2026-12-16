package app.ztransfer.cast

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tiny HTTP server that hands pictures and videos to the TV (pure Kotlin, JVM-tested).
 * It listens only on [bind] – the phone's Wi-Fi address – and serves nothing but the files that
 * were published, under a random path. Supports Range requests, which video players need to seek.
 */
class MediaServer(bind: InetAddress) : Closeable {
    interface Source {
        val length: Long
        val contentType: String

        /** Reads up to [len] bytes at [pos]; returns the count, or -1 at the end. */
        fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int
        fun close() {}
    }

    class ByteSource(private val bytes: ByteArray, override val contentType: String) : Source {
        override val length: Long get() = bytes.size.toLong()
        override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (pos >= bytes.size) return -1
            val n = minOf(len.toLong(), bytes.size - pos).toInt()
            System.arraycopy(bytes, pos.toInt(), buf, off, n)
            return n
        }
    }

    private val server = ServerSocket(0, 16, bind)
    private val host = bind.hostAddress
    private val token: String
    private val sources = ConcurrentHashMap<String, Source>()
    private val ids = AtomicInteger(1)
    private val served = ConcurrentHashMap<String, CountDownLatch>()

    @Volatile
    private var closed = false

    val port: Int get() = server.localPort

    init {
        val r = ByteArray(12)
        SecureRandom().nextBytes(r)
        token = r.joinToString("") { String.format("%02x", it.toInt() and 0xFF) }
        val t = Thread({ acceptLoop() }, "media-server")
        t.isDaemon = true
        t.start()
    }

    /** Makes [src] available and returns its URL. */
    fun publish(src: Source, fileName: String = "media"): String {
        val id = ids.getAndIncrement().toString()
        served[id] = CountDownLatch(1)
        sources[id] = src
        val safe = fileName.filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }.ifEmpty { "media" }
        return "http://$host:$port/$token/$id/$safe"
    }

    private fun idOf(url: String): String? = url.substringAfter("/$token/", "").substringBefore('/').ifEmpty { null }

    /**
     * Waits until the TV has fetched [url] completely (last byte sent). True when it did within
     * [timeoutMs]. Used to send pictures strictly one after another, so none overtakes another.
     */
    fun awaitServed(url: String, timeoutMs: Long): Boolean {
        val latch = idOf(url)?.let { served[it] } ?: return false
        return try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
    }

    /** Withdraws everything published so far. */
    fun clear() = clearExcept(null)

    /** Withdraws all but the [keep] most recently published files (the TV may fetch a picture again). */
    fun trim(keep: Int) {
        val ids = sources.keys.mapNotNull { it.toIntOrNull() }.sortedDescending()
        for (id in ids.drop(keep)) {
            val s = sources.remove(id.toString()) ?: continue
            served.remove(id.toString())
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }

    /** Withdraws everything published so far except [keepUrl]. */
    fun clearExcept(keepUrl: String?) {
        val keep = keepUrl?.let { idOf(it) }
        for (id in ArrayList(sources.keys)) {
            if (id == keep) continue
            val s = sources.remove(id) ?: continue
            served.remove(id)
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }

    override fun close() {
        closed = true
        try {
            server.close()
        } catch (_: Exception) {
        }
        clear()
    }

    private fun acceptLoop() {
        while (!closed) {
            val s = try {
                server.accept()
            } catch (_: Exception) {
                break
            }
            val t = Thread({ handle(s) }, "media-conn")
            t.isDaemon = true
            t.start()
        }
    }

    private fun handle(sock: Socket) {
        try {
            sock.use { s ->
                s.soTimeout = 30000
                val input = s.getInputStream()
                val out = BufferedOutputStream(s.getOutputStream(), 65536)
                val head = readHead(input) ?: return
                val lines = head.split("\r\n")
                val parts = lines[0].split(' ')
                if (parts.size < 2) return status(out, 400, "Bad Request")
                val method = parts[0]
                if (method != "GET" && method != "HEAD") return status(out, 405, "Method Not Allowed")
                val seg = parts[1].trimStart('/').split('/')
                val src = if (seg.size >= 2 && seg[0] == token) sources[seg[1]] else null
                if (src == null) return status(out, 404, "Not Found")
                var range: String? = null
                for (l in lines.drop(1)) {
                    val c = l.indexOf(':')
                    if (c > 0 && l.substring(0, c).trim().equals("Range", true)) range = l.substring(c + 1).trim()
                }
                if (serve(out, src, range, method == "HEAD")) served[seg[1]]?.countDown()
            }
        } catch (_: Exception) {
            // the TV closes connections early when it has enough data – normal
        }
    }

    /** Sends the (partial) content; true when the file's last byte went out. */
    private fun serve(out: OutputStream, src: Source, range: String?, headOnly: Boolean): Boolean {
        val total = src.length
        var start = 0L
        var end = total - 1
        var partial = false
        if (range != null && range.startsWith("bytes=") && !range.contains(',')) {
            val r = range.substring(6).trim()
            val dash = r.indexOf('-')
            if (dash >= 0) {
                val a = r.substring(0, dash).trim()
                val b = r.substring(dash + 1).trim()
                if (a.isEmpty()) {
                    val n = b.toLongOrNull() ?: 0
                    start = maxOf(0, total - n)
                } else {
                    start = a.toLongOrNull() ?: 0
                    if (b.isNotEmpty()) end = minOf(end, b.toLongOrNull() ?: end)
                }
                partial = true
            }
        }
        if (partial && (start >= total || start > end)) {
            write(out, "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            out.flush()
            return false
        }
        val len = if (total == 0L) 0 else end - start + 1
        val sb = StringBuilder()
        sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: ").append(src.contentType).append("\r\n")
        sb.append("Content-Length: ").append(len).append("\r\n")
        if (partial) sb.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
        write(out, sb.toString())
        if (headOnly) {
            out.flush()
            return false
        }
        val buf = ByteArray(65536)
        var pos = start
        var left = len
        while (left > 0) {
            val n = src.read(pos, buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            pos += n
            left -= n
        }
        out.flush()
        return left == 0L && end == total - 1
    }

    private fun status(out: OutputStream, code: Int, text: String) {
        write(out, "HTTP/1.1 $code $text\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
        out.flush()
    }

    private fun write(out: OutputStream, s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))

    /** Reads the request line and headers (up to 16 KB). */
    private fun readHead(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 16384) {
            val c = input.read()
            if (c < 0) return null
            sb.append(c.toChar())
            if (sb.endsWith("\r\n\r\n")) return sb.substring(0, sb.length - 4)
        }
        return null
    }
}
