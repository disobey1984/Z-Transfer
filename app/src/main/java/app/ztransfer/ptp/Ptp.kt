package app.ztransfer.ptp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset

/** PTP / PTP-IP constants (ISO 15740 / CIPA DC-005) plus the Nikon vendor codes we use. */
object Ptp {
    // PTP/IP packet types
    const val PKT_INIT_CMD_REQ = 1
    const val PKT_INIT_CMD_ACK = 2
    const val PKT_INIT_EVT_REQ = 3
    const val PKT_INIT_EVT_ACK = 4
    const val PKT_INIT_FAIL = 5
    const val PKT_OP_REQ = 6
    const val PKT_OP_RESP = 7
    const val PKT_EVENT = 8
    const val PKT_START_DATA = 9
    const val PKT_DATA = 10
    const val PKT_CANCEL = 11
    const val PKT_END_DATA = 12
    const val PKT_PROBE_REQ = 13
    const val PKT_PROBE_RESP = 14

    const val DEFAULT_PORT = 15740
    const val PROTOCOL_VERSION = 0x00010000

    // Operation codes
    const val OC_GET_DEVICE_INFO = 0x1001
    const val OC_OPEN_SESSION = 0x1002
    const val OC_CLOSE_SESSION = 0x1003
    const val OC_GET_STORAGE_IDS = 0x1004
    const val OC_GET_STORAGE_INFO = 0x1005
    const val OC_GET_OBJECT_HANDLES = 0x1007
    const val OC_GET_OBJECT_INFO = 0x1008
    const val OC_GET_OBJECT = 0x1009
    const val OC_GET_THUMB = 0x100A
    const val OC_GET_PARTIAL_OBJECT = 0x101B
    const val OC_NIKON_GET_PARTIAL_OBJECT_EX = 0x9431
    /** Nikon: returns the pairing (authentication) code that the camera also shows on its screen. */
    const val OC_NIKON_GET_PAIRING_CODE = 0x952B
    /** Nikon: confirms the pairing, param1 = 0x2001. */
    const val OC_NIKON_CONFIRM_PAIRING = 0x935A

    // Response codes
    const val RC_OK = 0x2001
    const val RC_GENERAL_ERROR = 0x2002
    const val RC_SESSION_NOT_OPEN = 0x2003
    const val RC_INVALID_TRANSACTION_ID = 0x2004
    const val RC_OPERATION_NOT_SUPPORTED = 0x2005
    const val RC_PARAMETER_NOT_SUPPORTED = 0x2006
    const val RC_INCOMPLETE_TRANSFER = 0x2007
    const val RC_INVALID_STORAGE_ID = 0x2008
    const val RC_INVALID_OBJECT_HANDLE = 0x2009
    const val RC_STORE_NOT_AVAILABLE = 0x2013
    const val RC_ACCESS_DENIED = 0x200F
    const val RC_NO_THUMBNAIL = 0x2010
    const val RC_DEVICE_BUSY = 0x2019
    const val RC_INVALID_PARAMETER = 0x201D
    const val RC_SESSION_ALREADY_OPEN = 0x201E
    const val RC_TRANSACTION_CANCELLED = 0x201F

    // Event codes
    const val EC_OBJECT_ADDED = 0x4002
    const val EC_OBJECT_REMOVED = 0x4003
    const val EC_STORE_ADDED = 0x4004
    const val EC_STORE_REMOVED = 0x4005
    const val EC_DEVICE_INFO_CHANGED = 0x4008
    const val EC_STORAGE_INFO_CHANGED = 0x400C
    const val EC_NIKON_OBJECT_ADDED_IN_SDRAM = 0xC101

    // Object formats
    const val OFC_ASSOCIATION = 0x3001

    fun responseName(code: Int): String = when (code) {
        RC_OK -> "OK"
        RC_GENERAL_ERROR -> "General Error"
        RC_SESSION_NOT_OPEN -> "Session Not Open"
        RC_INVALID_TRANSACTION_ID -> "Invalid TransactionID"
        RC_OPERATION_NOT_SUPPORTED -> "Operation Not Supported"
        RC_PARAMETER_NOT_SUPPORTED -> "Parameter Not Supported"
        RC_INCOMPLETE_TRANSFER -> "Incomplete Transfer"
        RC_INVALID_STORAGE_ID -> "Invalid StorageID"
        RC_INVALID_OBJECT_HANDLE -> "Invalid ObjectHandle"
        RC_STORE_NOT_AVAILABLE -> "Store Not Available"
        RC_ACCESS_DENIED -> "Access Denied"
        RC_NO_THUMBNAIL -> "No Thumbnail Present"
        RC_DEVICE_BUSY -> "Device Busy"
        RC_INVALID_PARAMETER -> "Invalid Parameter"
        RC_SESSION_ALREADY_OPEN -> "Session Already Open"
        RC_TRANSACTION_CANCELLED -> "Transaction Cancelled"
        else -> "Error"
    }
}

/** A PTP operation completed with a response code other than OK. The connection is still usable. */
class PtpException(val op: Int, val code: Int) :
    IOException(String.format("PTP 0x%04X: %s (0x%04X)", op, Ptp.responseName(code), code))

/** The camera rejected the PTP/IP handshake (Init_Fail). Reason 1 on Nikon = profile paired with another device. */
class PtpInitFailException(val reason: Int) :
    IOException("Camera refused the connection (Init_Fail $reason)")

class PtpProtocolException(msg: String) : IOException(msg)

class CancelledException : IOException("Cancelled")

/** Little-endian reader for PTP datasets. */
class LeReader(private val buf: ByteArray, var pos: Int = 0, private val end: Int = buf.size) {
    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (pos + n > end) throw PtpProtocolException("Dataset too short")
    }

    fun u8(): Int {
        need(1); return buf[pos++].toInt() and 0xFF
    }

    fun u16(): Int {
        need(2)
        val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }

    fun u32(): Int {
        need(4)
        val v = (buf[pos].toInt() and 0xFF) or
            ((buf[pos + 1].toInt() and 0xFF) shl 8) or
            ((buf[pos + 2].toInt() and 0xFF) shl 16) or
            ((buf[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun u32L(): Long = u32().toLong() and 0xFFFFFFFFL

    fun u64(): Long {
        val lo = u32L()
        val hi = u32L()
        return lo or (hi shl 32)
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        val out = buf.copyOfRange(pos, pos + n)
        pos += n
        return out
    }

    fun skip(n: Int) {
        need(n); pos += n
    }

    /** PTP string: u8 char count (incl. terminating NUL), then UTF-16LE code units. */
    fun ptpString(): String {
        val n = u8()
        if (n == 0) return ""
        need(n * 2)
        val sb = StringBuilder(n)
        for (i in 0 until n) {
            val c = u16()
            if (c == 0) {
                // skip rest (should be none)
                pos += (n - 1 - i) * 2
                break
            }
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    /** NUL-terminated UTF-16LE string (PTP/IP friendly name). */
    fun utf16z(): String {
        val sb = StringBuilder()
        while (remaining >= 2) {
            val c = u16()
            if (c == 0) break
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    fun u16Array(): IntArray {
        val n = u32()
        if (n < 0 || n > remaining / 2) throw PtpProtocolException("Array too long")
        return IntArray(n) { u16() }
    }

    fun u32Array(): IntArray {
        val n = u32()
        if (n < 0 || n > remaining / 4) throw PtpProtocolException("Array too long")
        return IntArray(n) { u32() }
    }
}

/** Little-endian writer for PTP/IP packets. */
class LeWriter {
    private val out = ByteArrayOutputStream(64)

    fun u16(v: Int): LeWriter {
        out.write(v and 0xFF); out.write((v ushr 8) and 0xFF); return this
    }

    fun u32(v: Int): LeWriter {
        out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF)
        return this
    }

    fun u64(v: Long): LeWriter {
        u32((v and 0xFFFFFFFFL).toInt()); u32((v ushr 32).toInt()); return this
    }

    fun bytes(b: ByteArray): LeWriter {
        out.write(b, 0, b.size); return this
    }

    fun utf16z(s: String): LeWriter {
        val b = s.toByteArray(Charset.forName("UTF-16LE"))
        out.write(b, 0, b.size)
        out.write(0); out.write(0)
        return this
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

fun ByteArray.toHex(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        sb.append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 0xF])
    }
    return sb.toString()
}

fun hexToBytes(s: String): ByteArray {
    val clean = s.trim()
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        out[i] = ((Character.digit(clean[2 * i], 16) shl 4) or Character.digit(clean[2 * i + 1], 16)).toByte()
    }
    return out
}

/**
 * Saving the received data on the phone failed (e.g. storage full). Not an IOException on purpose:
 * reconnecting to the camera would not help.
 */
class StorageWriteException(cause: Throwable) :
    RuntimeException("Saving on the phone failed: ${cause.message ?: cause.javaClass.simpleName}", cause)
