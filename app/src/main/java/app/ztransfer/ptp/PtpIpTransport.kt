package app.ztransfer.ptp

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.SocketFactory

/** Receives the data phase of a PTP transaction. */
abstract class DataSink {
    /** Called once with the total announced length (Start_Data packet). May be called with -1 if unknown. */
    open fun begin(totalLength: Long) {}
    abstract fun write(buf: ByteArray, off: Int, len: Int)
}

class ByteSink : DataSink() {
    private val out = ByteArrayOutputStream()
    override fun write(buf: ByteArray, off: Int, len: Int) = out.write(buf, off, len)
    fun toByteArray(): ByteArray = out.toByteArray()
}

class PtpResponse(val code: Int, val params: IntArray, val data: ByteArray?)

class PtpEvent(val code: Int, val params: IntArray) {
    companion object {
        /** Marker put into the event queue when the connection breaks. */
        val DISCONNECTED = PtpEvent(-1, IntArray(0))
    }
}

/**
 * PTP/IP initiator: one command/data TCP connection plus one event connection.
 * All transactions are serialized through a fair lock, so several threads (downloads,
 * thumbnail loader, listing) may share one connection; their transactions interleave.
 */
class PtpIpTransport(
    private val socketFactory: SocketFactory,
    val host: String,
    val port: Int,
    private val guid: ByteArray,
    private val friendlyName: String,
) : Closeable {

    interface Listener {
        fun onEvent(event: PtpEvent)
        fun onDisconnected(cause: Exception?)
    }

    var connectTimeoutMs = 6000
    var readTimeoutMs = 30000

    private var cmdSocket: Socket? = null
    private var evtSocket: Socket? = null
    private lateinit var cmdIn: InputStream
    private lateinit var cmdOut: OutputStream
    private lateinit var evtIn: InputStream
    private lateinit var evtOut: OutputStream

    var connectionNumber = 0
        private set
    var cameraGuid: ByteArray = ByteArray(16)
        private set
    var cameraName: String = ""
        private set

    private val closedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
    val isClosed: Boolean get() = closedFlag.get()

    @Volatile
    var listener: Listener? = null

    /** Recent events for synchronous waiting (pairing). */
    val eventQueue = LinkedBlockingQueue<PtpEvent>(256)

    private val lock = ReentrantLock(true)
    private var nextTid = 1
    private val copyBuf = ByteArray(256 * 1024)

    fun connect() {
        try {
            val c = socketFactory.createSocket()
            cmdSocket = c
            setupSocket(c)
            c.connect(InetSocketAddress(host, port), connectTimeoutMs)
            c.soTimeout = connectTimeoutMs * 2
            cmdIn = BufferedInputStream(c.getInputStream(), 256 * 1024)
            cmdOut = BufferedOutputStream(c.getOutputStream(), 8 * 1024)

            val req = LeWriter().bytes(guid).utf16z(friendlyName).u32(Ptp.PROTOCOL_VERSION).toByteArray()
            writePacket(cmdOut, Ptp.PKT_INIT_CMD_REQ, req)
            val ack = readControlPacket(cmdIn)
            when (ack.first) {
                Ptp.PKT_INIT_CMD_ACK -> {
                    val r = LeReader(ack.second)
                    connectionNumber = r.u32()
                    if (r.remaining >= 16) cameraGuid = r.bytes(16)
                    cameraName = r.utf16z()
                }
                Ptp.PKT_INIT_FAIL -> {
                    val reason = if (ack.second.size >= 4) LeReader(ack.second).u32() else 0
                    throw PtpInitFailException(reason)
                }
                else -> throw PtpProtocolException("Unexpected packet ${ack.first} during handshake")
            }

            val e = socketFactory.createSocket()
            evtSocket = e
            setupSocket(e)
            e.connect(InetSocketAddress(host, port), connectTimeoutMs)
            e.soTimeout = connectTimeoutMs * 2
            evtIn = BufferedInputStream(e.getInputStream(), 16 * 1024)
            evtOut = BufferedOutputStream(e.getOutputStream(), 1024)
            writePacket(evtOut, Ptp.PKT_INIT_EVT_REQ, LeWriter().u32(connectionNumber).toByteArray())
            val evtAck = readControlPacket(evtIn)
            when (evtAck.first) {
                Ptp.PKT_INIT_EVT_ACK -> {}
                Ptp.PKT_INIT_FAIL -> {
                    val reason = if (evtAck.second.size >= 4) LeReader(evtAck.second).u32() else 0
                    throw PtpInitFailException(reason)
                }
                else -> throw PtpProtocolException("Unexpected packet ${evtAck.first} on the event channel")
            }
            e.soTimeout = 0
            c.soTimeout = readTimeoutMs
            val t = Thread({ eventLoop() }, "ptpip-events")
            t.isDaemon = true
            t.start()
        } catch (ex: Exception) {
            closedFlag.set(true)
            closeSockets()
            throw ex
        }
    }

    private fun setupSocket(s: Socket) {
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            s.receiveBufferSize = 2 * 1024 * 1024
        } catch (_: Exception) {
        }
    }

    fun resetTransactionId(next: Int) {
        lock.lock()
        try {
            nextTid = next
        } finally {
            lock.unlock()
        }
    }

    /**
     * Runs one PTP transaction. Response codes are NOT checked here (see [PtpResponse.code]).
     * If [sink] is null, any data phase is collected into [PtpResponse.data].
     * Any I/O problem closes the connection, because the stream position is then unknown.
     */
    fun transaction(
        op: Int,
        params: IntArray = IntArray(0),
        sink: DataSink? = null,
        dataOut: ByteArray? = null,
        tidOverride: Int = -1,
    ): PtpResponse {
        lock.lock()
        try {
            if (isClosed) throw IOException("Connection to the camera is closed")
            val tid = if (tidOverride >= 0) tidOverride else nextTid++
            try {
                val w = LeWriter().u32(if (dataOut != null) 2 else 1).u16(op).u32(tid)
                for (p in params) w.u32(p)
                writePacket(cmdOut, Ptp.PKT_OP_REQ, w.toByteArray())
                if (dataOut != null) {
                    writePacket(cmdOut, Ptp.PKT_START_DATA, LeWriter().u32(tid).u64(dataOut.size.toLong()).toByteArray())
                    writePacket(cmdOut, Ptp.PKT_END_DATA, LeWriter().u32(tid).bytes(dataOut).toByteArray())
                }
                val mem = if (sink == null) ByteSink() else null
                val target: DataSink = sink ?: mem!!
                var gotData = false
                while (true) {
                    val len = readU32(cmdIn).toLong() and 0xFFFFFFFFL
                    val type = readU32(cmdIn)
                    if (len < 8) throw PtpProtocolException("Invalid packet length $len")
                    val payload = len - 8
                    when (type) {
                        Ptp.PKT_START_DATA -> {
                            if (payload < 12) throw PtpProtocolException("Start_Data too short")
                            readU32(cmdIn)
                            val total = readU64(cmdIn)
                            skipFully(cmdIn, payload - 12)
                            gotData = true
                            target.begin(total)
                        }
                        Ptp.PKT_DATA, Ptp.PKT_END_DATA -> {
                            if (payload < 4) throw PtpProtocolException("Data packet too short")
                            readU32(cmdIn)
                            if (!gotData) {
                                gotData = true
                                target.begin(-1)
                            }
                            copyTo(cmdIn, payload - 4, target)
                        }
                        Ptp.PKT_OP_RESP -> {
                            if (payload < 6 || payload > 64) throw PtpProtocolException("Invalid response packet")
                            val body = readFully(cmdIn, payload.toInt())
                            val r = LeReader(body)
                            val code = r.u16()
                            r.u32()
                            val n = r.remaining / 4
                            val ps = IntArray(n) { r.u32() }
                            return PtpResponse(code, ps, mem?.toByteArray())
                        }
                        Ptp.PKT_PROBE_REQ -> {
                            skipFully(cmdIn, payload)
                            writePacket(cmdOut, Ptp.PKT_PROBE_RESP, ByteArray(0))
                        }
                        Ptp.PKT_EVENT -> {
                            if (payload > 1024) throw PtpProtocolException("Event packet too large")
                            dispatchEvent(readFully(cmdIn, payload.toInt()))
                        }
                        else -> skipFully(cmdIn, payload)
                    }
                }
            } catch (e: IOException) {
                fail(e)
                throw e
            } catch (e: RuntimeException) {
                fail(e)
                throw e
            }
        } finally {
            lock.unlock()
        }
    }

    private fun copyTo(input: InputStream, length: Long, sink: DataSink) {
        var left = length
        val buf = copyBuf
        while (left > 0) {
            val want = if (left > buf.size) buf.size else left.toInt()
            val n = input.read(buf, 0, want)
            if (n < 0) throw EOFException("Connection closed during the transfer")
            sink.write(buf, 0, n)
            left -= n
        }
    }

    private fun eventLoop() {
        try {
            while (!isClosed) {
                val len = readU32(evtIn).toLong() and 0xFFFFFFFFL
                val type = readU32(evtIn)
                if (len < 8 || len > 65536) throw PtpProtocolException("Invalid event packet")
                val payload = readFully(evtIn, (len - 8).toInt())
                when (type) {
                    Ptp.PKT_EVENT -> dispatchEvent(payload)
                    Ptp.PKT_PROBE_REQ -> synchronized(evtOut) {
                        writePacket(evtOut, Ptp.PKT_PROBE_RESP, ByteArray(0))
                    }
                    else -> {}
                }
            }
        } catch (e: Exception) {
            if (!isClosed) fail(e)
        }
    }

    private fun dispatchEvent(payload: ByteArray) {
        if (payload.size < 6) return
        val r = LeReader(payload)
        val code = r.u16()
        r.u32()
        val n = r.remaining / 4
        val params = IntArray(n) { r.u32() }
        val ev = PtpEvent(code, params)
        if (!eventQueue.offer(ev)) {
            eventQueue.poll()
            eventQueue.offer(ev)
        }
        try {
            listener?.onEvent(ev)
        } catch (_: Exception) {
        }
    }

    /** Waits for an event with the given code; returns it, or [PtpEvent.DISCONNECTED], or null on timeout. */
    fun waitForEvent(code: Int, timeoutMs: Long, cancelled: () -> Boolean): PtpEvent? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (cancelled()) throw CancelledException()
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return null
            val ev = eventQueue.poll(if (left > 500) 500 else left, TimeUnit.MILLISECONDS) ?: continue
            if (ev === PtpEvent.DISCONNECTED || ev.code == code) return ev
        }
    }

    private fun fail(e: Exception) {
        if (closedFlag.compareAndSet(false, true)) {
            closeSockets()
            eventQueue.offer(PtpEvent.DISCONNECTED)
            try {
                listener?.onDisconnected(e)
            } catch (_: Exception) {
            }
        }
    }

    override fun close() {
        if (closedFlag.compareAndSet(false, true)) {
            closeSockets()
            eventQueue.offer(PtpEvent.DISCONNECTED)
        }
    }

    private fun closeSockets() {
        try {
            cmdSocket?.close()
        } catch (_: Exception) {
        }
        try {
            evtSocket?.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        fun writePacket(out: OutputStream, type: Int, payload: ByteArray) {
            val header = LeWriter().u32(payload.size + 8).u32(type).toByteArray()
            out.write(header)
            if (payload.isNotEmpty()) out.write(payload)
            out.flush()
        }

        /** Reads a small control packet (handshake). */
        fun readControlPacket(input: InputStream): Pair<Int, ByteArray> {
            val len = readU32(input).toLong() and 0xFFFFFFFFL
            val type = readU32(input)
            if (len < 8 || len > 65536) throw PtpProtocolException("Invalid packet (length $len)")
            return Pair(type, readFully(input, (len - 8).toInt()))
        }

        fun readFully(input: InputStream, n: Int): ByteArray {
            val b = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = input.read(b, off, n - off)
                if (r < 0) throw EOFException("Connection closed by the camera")
                off += r
            }
            return b
        }

        fun skipFully(input: InputStream, n: Long) {
            var left = n
            val tmp = ByteArray(8192)
            while (left > 0) {
                val r = input.read(tmp, 0, if (left > tmp.size) tmp.size else left.toInt())
                if (r < 0) throw EOFException("Connection closed by the camera")
                left -= r
            }
        }

        fun readU32(input: InputStream): Int {
            val b0 = input.read()
            val b1 = input.read()
            val b2 = input.read()
            val b3 = input.read()
            if ((b0 or b1 or b2 or b3) < 0) throw EOFException("Connection closed by the camera")
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun readU64(input: InputStream): Long {
            val lo = readU32(input).toLong() and 0xFFFFFFFFL
            val hi = readU32(input).toLong() and 0xFFFFFFFFL
            return lo or (hi shl 32)
        }
    }
}
