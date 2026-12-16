package app.ztransfer.cast

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream

/** One message of the Cast v2 protocol (protobuf "CastMessage", text payloads only). */
class CastMessage(val source: String, val destination: String, val namespace: String, val payload: String)

/**
 * Wire format of Cast v2: a 4-byte big-endian length, then a protobuf CastMessage
 * (1 protocol_version, 2 source_id, 3 destination_id, 4 namespace, 5 payload_type, 6 payload_utf8).
 * Hand-written so the app needs no protobuf library.
 */
object CastProto {
    private const val MAX = 1 shl 20

    fun encode(m: CastMessage): ByteArray {
        val out = ByteArrayOutputStream(m.payload.length + 128)
        varintField(out, 1, 0) // CASTV2_1_0
        stringField(out, 2, m.source)
        stringField(out, 3, m.destination)
        stringField(out, 4, m.namespace)
        varintField(out, 5, 0) // STRING
        stringField(out, 6, m.payload)
        return out.toByteArray()
    }

    fun decode(b: ByteArray): CastMessage {
        var i = 0
        var src = ""
        var dst = ""
        var ns = ""
        var payload = ""
        fun varint(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                if (i >= b.size) throw IOException("truncated varint")
                val x = b[i++].toInt() and 0xFF
                r = r or ((x and 0x7F).toLong() shl shift)
                if (x and 0x80 == 0) return r
                shift += 7
                if (shift > 63) throw IOException("bad varint")
            }
        }
        while (i < b.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> varint()
                1 -> i += 8
                5 -> i += 4
                2 -> {
                    val len = varint().toInt()
                    if (len < 0 || i + len > b.size) throw IOException("bad length")
                    val s = String(b, i, len, Charsets.UTF_8)
                    when (field) {
                        2 -> src = s
                        3 -> dst = s
                        4 -> ns = s
                        6 -> payload = s
                    }
                    i += len
                }
                else -> throw IOException("unsupported wire type")
            }
        }
        return CastMessage(src, dst, ns, payload)
    }

    fun write(out: OutputStream, m: CastMessage) {
        val body = encode(m)
        val n = body.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        out.write(body)
        out.flush()
    }

    fun read(input: DataInputStream): CastMessage {
        val n = input.readInt()
        if (n < 0 || n > MAX) throw IOException("bad message length $n")
        val b = ByteArray(n)
        input.readFully(b)
        return decode(b)
    }

    private fun writeVarint(out: ByteArrayOutputStream, v: Long) {
        var x = v
        while (true) {
            if (x and 0x7FL.inv() == 0L) {
                out.write(x.toInt())
                return
            }
            out.write(((x and 0x7F) or 0x80).toInt())
            x = x ushr 7
        }
    }

    private fun varintField(out: ByteArrayOutputStream, field: Int, v: Long) {
        writeVarint(out, (field shl 3).toLong())
        writeVarint(out, v)
    }

    private fun stringField(out: ByteArrayOutputStream, field: Int, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, b.size.toLong())
        out.write(b)
    }
}
