package app.ztransfer.ptp

import java.io.Closeable
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone

class DeviceInfo(
    val standardVersion: Int,
    val vendorExtensionId: Int,
    val vendorExtensionDesc: String,
    val operations: IntArray,
    val events: IntArray,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serialNumber: String,
) {
    companion object {
        fun parse(data: ByteArray): DeviceInfo {
            val r = LeReader(data)
            val std = r.u16()
            val vext = r.u32()
            r.u16() // vendor extension version
            val vdesc = r.ptpString()
            r.u16() // functional mode
            val ops = r.u16Array()
            val evs = r.u16Array()
            r.u16Array() // device properties
            r.u16Array() // capture formats
            r.u16Array() // image formats
            val manu = r.ptpString()
            val model = r.ptpString()
            val ver = r.ptpString()
            val serial = if (r.remaining > 0) r.ptpString() else ""
            return DeviceInfo(std, vext, vdesc, ops, evs, manu, model, ver, serial)
        }
    }
}

class ObjectInfo(
    val handle: Int,
    val storageId: Int,
    val format: Int,
    /** Size in bytes; 0xFFFFFFFF means "4 GiB or more, unknown". */
    val compressedSize: Long,
    val thumbSize: Long,
    val imageWidth: Int,
    val imageHeight: Int,
    val parent: Int,
    val associationType: Int,
    val filename: String,
    val captureDate: String,
    val modificationDate: String,
) {
    val isFolder: Boolean get() = format == Ptp.OFC_ASSOCIATION
    val sizeUnknown: Boolean get() = compressedSize == 0xFFFFFFFFL

    companion object {
        fun parse(handle: Int, data: ByteArray): ObjectInfo {
            val r = LeReader(data)
            val storage = r.u32()
            val format = r.u16()
            r.u16() // protection
            val size = r.u32L()
            r.u16() // thumb format
            val tsize = r.u32L()
            r.u32() // thumb w
            r.u32() // thumb h
            val iw = r.u32()
            val ih = r.u32()
            r.u32() // bit depth
            val parent = r.u32()
            val atype = r.u16()
            r.u32() // association desc
            r.u32() // sequence
            val name = r.ptpString()
            val cdate = if (r.remaining > 0) r.ptpString() else ""
            val mdate = if (r.remaining > 0) r.ptpString() else ""
            return ObjectInfo(handle, storage, format, size, tsize, iw, ih, parent, atype, name, cdate, mdate)
        }

        /** Parses "YYYYMMDDThhmmss[.s][Z|+hhmm]" as local camera time. Returns epoch millis or 0. */
        fun parsePtpDate(s: String, tz: TimeZone = TimeZone.getDefault()): Long {
            if (s.length < 15 || s[8] != 'T') return 0
            return try {
                val c = Calendar.getInstance(tz)
                c.clear()
                c.set(
                    s.substring(0, 4).toInt(), s.substring(4, 6).toInt() - 1, s.substring(6, 8).toInt(),
                    s.substring(9, 11).toInt(), s.substring(11, 13).toInt(), s.substring(13, 15).toInt()
                )
                c.timeInMillis
            } catch (e: Exception) {
                0
            }
        }
    }
}

/** High-level PTP operations on top of a connected [PtpIpTransport]. */
class PtpCamera(val transport: PtpIpTransport) : Closeable {

    enum class PartialMode { UNKNOWN, STANDARD, NIKON_EX, FULL_ONLY }

    @Volatile
    var partialMode = PartialMode.UNKNOWN
    var lastDeviceInfo: DeviceInfo? = null
        private set
    var sessionOpen = false
        private set

    val isConnected: Boolean get() = !transport.isClosed

    /** Stable key for remembering the pairing: the camera's PTP/IP GUID. */
    val cameraKey: String
        get() {
            val g = transport.cameraGuid
            return if (g.any { it.toInt() != 0 }) g.toHex() else "name:" + transport.cameraName
        }

    private fun check(r: PtpResponse, op: Int): PtpResponse {
        if (r.code != Ptp.RC_OK) throw PtpException(op, r.code)
        return r
    }

    /** Runs a transaction and repeats it while the camera answers "busy" (only if no data was received). */
    private fun busyRetry(op: Int, params: IntArray = IntArray(0)): PtpResponse {
        var tries = 0
        while (true) {
            val r = transport.transaction(op, params)
            if (r.code != Ptp.RC_DEVICE_BUSY || tries++ >= 15) return r
            try {
                Thread.sleep(200)
            } catch (e: InterruptedException) {
                throw CancelledException()
            }
        }
    }

    fun openSession(sessionId: Int = 1) {
        val r = transport.transaction(Ptp.OC_OPEN_SESSION, intArrayOf(sessionId), tidOverride = 0)
        if (r.code != Ptp.RC_OK && r.code != Ptp.RC_SESSION_ALREADY_OPEN) throw PtpException(Ptp.OC_OPEN_SESSION, r.code)
        transport.resetTransactionId(1)
        sessionOpen = true
    }

    fun closeSession() {
        if (!sessionOpen || transport.isClosed) return
        try {
            transport.transaction(Ptp.OC_CLOSE_SESSION)
        } catch (_: Exception) {
        }
        sessionOpen = false
    }

    fun getDeviceInfo(): DeviceInfo {
        val r = check(transport.transaction(Ptp.OC_GET_DEVICE_INFO), Ptp.OC_GET_DEVICE_INFO)
        val info = DeviceInfo.parse(r.data ?: ByteArray(0))
        lastDeviceInfo = info
        return info
    }

    fun getStorageIds(): IntArray {
        val r = check(busyRetry(Ptp.OC_GET_STORAGE_IDS), Ptp.OC_GET_STORAGE_IDS)
        val ids = LeReader(r.data ?: ByteArray(4)).u32Array()
        // Lower 16 bits == 0 means "no medium in this slot"
        return ids.filter { (it and 0xFFFF) != 0 }.toIntArray()
    }

    fun getObjectHandles(storageId: Int, format: Int = 0, parent: Int = 0): IntArray {
        val r = check(
            busyRetry(Ptp.OC_GET_OBJECT_HANDLES, intArrayOf(storageId, format, parent)),
            Ptp.OC_GET_OBJECT_HANDLES
        )
        return LeReader(r.data ?: ByteArray(4)).u32Array()
    }

    fun getObjectInfo(handle: Int): ObjectInfo {
        val r = check(busyRetry(Ptp.OC_GET_OBJECT_INFO, intArrayOf(handle)), Ptp.OC_GET_OBJECT_INFO)
        return ObjectInfo.parse(handle, r.data ?: ByteArray(0))
    }

    fun getThumb(handle: Int): ByteArray {
        val r = check(busyRetry(Ptp.OC_GET_THUMB, intArrayOf(handle)), Ptp.OC_GET_THUMB)
        return r.data ?: ByteArray(0)
    }

    /** MTP GetObjectPropValue(ObjectSize) — gives the real 64-bit size for files of 4 GiB and more. */
    fun getObjectSize64(handle: Int): Long {
        val r = transport.transaction(0x9803, intArrayOf(handle, 0xDC04))
        if (r.code != Ptp.RC_OK) throw PtpException(0x9803, r.code)
        val d = r.data ?: throw PtpProtocolException("No size returned")
        return if (d.size >= 8) LeReader(d).u64() else LeReader(d).u32L()
    }

    // ---------- Nikon pairing ("Verbinden mit dem Computer") ----------

    /** Returns the code the camera also shows (digits as string). Must be the first operation after OpenSession. */
    fun nikonGetPairingCode(): String {
        val r = check(transport.transaction(Ptp.OC_NIKON_GET_PAIRING_CODE), Ptp.OC_NIKON_GET_PAIRING_CODE)
        val d = r.data ?: throw PtpProtocolException("No pairing code received")
        val lr = LeReader(d)
        val n = lr.u32()
        if (n < 1 || n > 8) throw PtpProtocolException("Invalid pairing code")
        val sb = StringBuilder()
        for (i in 0 until n) {
            val digit = lr.u8()
            if (digit > 9) throw PtpProtocolException("Invalid pairing code")
            sb.append(('0'.code + digit).toChar())
        }
        return sb.toString()
    }

    fun nikonConfirmPairing() {
        check(transport.transaction(Ptp.OC_NIKON_CONFIRM_PAIRING, intArrayOf(0x2001)), Ptp.OC_NIKON_CONFIRM_PAIRING)
    }

    // ---------- Downloads ----------

    private class CountingSink(val inner: DataSink) : DataSink() {
        var count = 0L
        var announced = -1L
        override fun begin(totalLength: Long) {
            announced = totalLength
        }

        override fun write(buf: ByteArray, off: Int, len: Int) {
            inner.write(buf, off, len)
            count += len
        }
    }

    interface DownloadTarget {
        /** Appends data at the current end of the target file. */
        fun write(buf: ByteArray, off: Int, len: Int)

        /** Discards everything written so far (only used when the camera cannot resume). */
        fun truncate()
    }

    /**
     * Downloads an object starting at [startOffset] (resume). Uses GetPartialObject in chunks
     * (so downloads can be resumed), falling back to Nikon's 64-bit variant and finally GetObject.
     * Returns the final number of bytes in the target.
     */
    fun download(
        handle: Int,
        knownSize: Long,
        startOffset: Long,
        target: DownloadTarget,
        progress: (Long) -> Unit,
        cancelled: () -> Boolean,
        chunkSize: Int = 16 * 1024 * 1024,
    ): Long {
        var size = knownSize
        if (size == 0xFFFFFFFFL || size < 0) {
            size = try {
                getObjectSize64(handle)
            } catch (e: PtpException) {
                -1L
            }
        }
        var offset = startOffset
        if (size in 1..offset) return offset

        // Chunked transfers are only cancelled between chunks, so the connection stays usable.
        // A whole-file GetObject can only be stopped by dropping the connection.
        var abortInsideTransfer = false
        var lastReport = offset
        val sink = object : DataSink() {
            override fun write(buf: ByteArray, off: Int, len: Int) {
                if (abortInsideTransfer && cancelled()) throw CancelledException()
                target.write(buf, off, len)
                offset += len
                if (offset - lastReport >= 1024 * 1024) {
                    lastReport = offset
                    progress(offset)
                }
            }
        }

        var busy = 0
        fun sleepOrCancel(ms: Long) {
            try {
                Thread.sleep(ms)
            } catch (e: InterruptedException) {
                throw CancelledException()
            }
            if (cancelled()) throw CancelledException()
        }
        while (true) {
            if (cancelled()) throw CancelledException()
            if (size in 1..offset) return offset
            val mode = partialMode
            val needsEx = offset + chunkSize > 0xFFFFFFFFL
            val use = when {
                mode == PartialMode.FULL_ONLY -> PartialMode.FULL_ONLY
                mode == PartialMode.NIKON_EX -> PartialMode.NIKON_EX
                needsEx -> PartialMode.NIKON_EX
                else -> PartialMode.STANDARD
            }
            if (use == PartialMode.FULL_ONLY) {
                if (offset > 0) {
                    target.truncate()
                    offset = 0
                }
                abortInsideTransfer = true
                val cs = CountingSink(sink)
                val r = transport.transaction(Ptp.OC_GET_OBJECT, intArrayOf(handle), sink = cs)
                if (r.code == Ptp.RC_DEVICE_BUSY && cs.count == 0L && busy++ < 30) {
                    sleepOrCancel(300)
                    continue
                }
                if (r.code != Ptp.RC_OK) throw PtpException(Ptp.OC_GET_OBJECT, r.code)
                progress(offset)
                return offset
            }
            val before = offset
            val cs = CountingSink(sink)
            val r = if (use == PartialMode.STANDARD) {
                transport.transaction(Ptp.OC_GET_PARTIAL_OBJECT, intArrayOf(handle, offset.toInt(), chunkSize), sink = cs)
            } else {
                transport.transaction(
                    Ptp.OC_NIKON_GET_PARTIAL_OBJECT_EX,
                    intArrayOf(handle, (offset and 0xFFFFFFFFL).toInt(), (offset ushr 32).toInt(), chunkSize, 0),
                    sink = cs
                )
            }
            if (r.code != Ptp.RC_OK) {
                val op = if (use == PartialMode.STANDARD) Ptp.OC_GET_PARTIAL_OBJECT else Ptp.OC_NIKON_GET_PARTIAL_OBJECT_EX
                if (cs.count > 0) throw PtpException(op, r.code)
                if (size < 0 && offset > 0 && (r.code == Ptp.RC_INVALID_PARAMETER || r.code == Ptp.RC_PARAMETER_NOT_SUPPORTED)) {
                    return offset // unknown size, read past the end
                }
                if (r.code == Ptp.RC_DEVICE_BUSY && busy++ < 30) {
                    sleepOrCancel(300)
                    continue
                }
                if (r.code !in STEP_DOWN_CODES) throw PtpException(op, r.code)
                // This variant is not available: step down to the next one.
                partialMode = when (use) {
                    PartialMode.STANDARD -> PartialMode.NIKON_EX
                    else -> PartialMode.FULL_ONLY
                }
                continue
            }
            busy = 0
            if (partialMode == PartialMode.UNKNOWN) partialMode = use
            progress(offset)
            val got = offset - before
            if (got == 0L) {
                if (size < 0 || offset >= size) return offset
                throw IOException("Camera sends no more data (at $offset of $size bytes)")
            }
            if (size < 0 && got < chunkSize) {
                // Unknown size: a short read is the end only if a follow-up read returns nothing.
                continue
            }
        }
    }

    override fun close() {
        closeSession()
        transport.close()
    }

    companion object {
        /** Answers that mean "this transfer variant is not available here" (not "this file is broken"). */
        private val STEP_DOWN_CODES = setOf(
            Ptp.RC_OPERATION_NOT_SUPPORTED, Ptp.RC_ACCESS_DENIED, Ptp.RC_PARAMETER_NOT_SUPPORTED,
            Ptp.RC_INVALID_PARAMETER, Ptp.RC_GENERAL_ERROR,
        )
    }

    /** Closes the sockets without CloseSession (needed after pairing: the camera resets the link). */
    fun abort() {
        transport.close()
    }
}
