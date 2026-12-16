package app.ztransfer.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Shooting data used by the search (all optional; 0 / "" = unknown). */
class ExifData {
    var make = ""
    var model = ""
    var lens = ""
    var iso = 0
    var fNumber = 0f
    /** seconds */
    var exposure = 0.0
    /** mm */
    var focal = 0f
    var orientation = 1
    /** Stored (unrotated) pixel size, if known. */
    var width = 0
    var height = 0

    val rot90: Boolean get() = orientation in 5..8

    /** 0 = unknown, 1 = landscape, 2 = portrait, 3 = square. Fallback size must also be unrotated. */
    fun orientationClass(fallbackW: Int, fallbackH: Int): Int {
        var w = width
        var h = height
        if (w <= 0 || h <= 0) {
            w = fallbackW; h = fallbackH
        }
        if (w <= 0 || h <= 0) return 0
        if (w == h) return 3
        return if ((w > h) != rot90) 1 else 2
    }

    val isEmpty: Boolean
        get() = iso == 0 && fNumber == 0f && exposure == 0.0 && focal == 0f && lens.isEmpty() && model.isEmpty() && width == 0
}

/**
 * Small, fast EXIF reader for the gallery search: JPEG (APP1), TIFF-based RAW (NEF) and HEIF (Exif item).
 * Reads only the handful of tags the search needs.
 */
object ExifLite {

    fun read(ch: FileChannel): ExifData? {
        val head = ByteBuffer.allocate(16)
        if (ch.read(head, 0) < 12) return null
        head.flip()
        val b0 = head.get(0).toInt() and 0xFF
        val b1 = head.get(1).toInt() and 0xFF
        val out = ExifData()
        return when {
            b0 == 0xFF && b1 == 0xD8 -> if (readJpeg(ch, out)) out else null
            (b0 == 'I'.code && b1 == 'I'.code) || (b0 == 'M'.code && b1 == 'M'.code) -> if (parseTiff(ch, 0, out)) out else null
            head.get(4) == 'f'.code.toByte() && head.get(5) == 't'.code.toByte() && head.get(6) == 'y'.code.toByte() && head.get(7) == 'p'.code.toByte() ->
                if (readHeif(ch, out)) out else null
            else -> null
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun buf(ch: FileChannel, pos: Long, n: Int, order: ByteOrder = ByteOrder.BIG_ENDIAN): ByteBuffer? {
        if (pos < 0 || n < 0 || pos + n > ch.size()) return null
        val b = ByteBuffer.allocate(n).order(order)
        var p = pos
        while (b.hasRemaining()) {
            val r = ch.read(b, p)
            if (r <= 0) return null
            p += r
        }
        b.flip()
        return b
    }

    // ---------------------------------------------------------------- JPEG

    private fun readJpeg(ch: FileChannel, out: ExifData): Boolean {
        var p = 2L
        var found = false
        var sofW = 0
        var sofH = 0
        val limit = minOf(ch.size(), 4L * 1024 * 1024)
        var guard = 0
        while (p + 4 <= limit && guard++ < 200) {
            val m = buf(ch, p, 4) ?: break
            if ((m.get(0).toInt() and 0xFF) != 0xFF) break
            val marker = m.get(1).toInt() and 0xFF
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
                p += 2; continue
            }
            if (marker == 0xFF) {
                p += 1; continue
            }
            if (marker == 0xDA || marker == 0xD9) break
            val len = m.getShort(2).toInt() and 0xFFFF
            if (len < 2) break
            if (marker == 0xE1 && !found && len > 8) {
                val sig = buf(ch, p + 4, 6)
                if (sig != null && sig.get(0) == 'E'.code.toByte() && sig.get(1) == 'x'.code.toByte() &&
                    sig.get(2) == 'i'.code.toByte() && sig.get(3) == 'f'.code.toByte()
                ) {
                    found = parseTiff(ch, p + 10, out)
                }
            } else if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                val sof = buf(ch, p + 4, 6)
                if (sof != null) {
                    sofH = sof.getShort(1).toInt() and 0xFFFF
                    sofW = sof.getShort(3).toInt() and 0xFFFF
                }
                break // SOF comes after the metadata segments
            }
            p += 2 + len
        }
        if (out.width <= 0 && sofW > 0) {
            out.width = sofW
            out.height = sofH
        }
        return found || sofW > 0
    }

    // ---------------------------------------------------------------- HEIF

    private class Box(val start: Long, val type: String, val header: Int, val end: Long) {
        val body: Long get() = start + header
    }

    private fun boxes(ch: FileChannel, start: Long, end: Long): List<Box> {
        val list = ArrayList<Box>()
        var p = start
        var guard = 0
        while (p + 8 <= end && guard++ < 4096) {
            val h = buf(ch, p, 8) ?: break
            var size = h.getInt(0).toLong() and 0xFFFFFFFFL
            val type = String(byteArrayOf(h.get(4), h.get(5), h.get(6), h.get(7)), Charsets.ISO_8859_1)
            var hs = 8
            if (size == 1L) {
                size = (buf(ch, p + 8, 8) ?: break).getLong(0)
                hs = 16
            } else if (size == 0L) size = end - p
            if (size < hs || p + size > end) break
            list.add(Box(p, type, hs, p + size))
            p += size
        }
        return list
    }

    private fun readHeif(ch: FileChannel, out: ExifData): Boolean {
        val meta = boxes(ch, 0, ch.size()).firstOrNull { it.type == "meta" } ?: return false
        val kids = boxes(ch, meta.body + 4, meta.end) // meta is a FullBox
        val iinf = kids.firstOrNull { it.type == "iinf" } ?: return false
        val iloc = kids.firstOrNull { it.type == "iloc" } ?: return false
        val idat = kids.firstOrNull { it.type == "idat" }

        // find the item id of the Exif item
        val ih = buf(ch, iinf.body, 8) ?: return false
        val iinfVersion = ih.get(0).toInt() and 0xFF
        val entriesStart = iinf.body + 4 + (if (iinfVersion == 0) 2 else 4)
        var exifId = -1L
        for (infe in boxes(ch, entriesStart, iinf.end)) {
            if (infe.type != "infe") continue
            val e = buf(ch, infe.body, minOf(16L, infe.end - infe.body).toInt()) ?: continue
            val v = e.get(0).toInt() and 0xFF
            if (v < 2) continue
            val id: Long
            val typeOff: Int
            if (v == 2) {
                id = (e.getShort(4).toInt() and 0xFFFF).toLong(); typeOff = 8
            } else {
                id = e.getInt(4).toLong() and 0xFFFFFFFFL; typeOff = 10
            }
            if (typeOff + 4 > e.limit()) continue
            val t = String(byteArrayOf(e.get(typeOff), e.get(typeOff + 1), e.get(typeOff + 2), e.get(typeOff + 3)), Charsets.ISO_8859_1)
            if (t == "Exif") {
                exifId = id; break
            }
        }
        if (exifId < 0) return false

        // locate it via iloc
        val lb = buf(ch, iloc.body, minOf(iloc.end - iloc.body, 1L shl 20).toInt()) ?: return false
        val ver = lb.get(0).toInt() and 0xFF
        var q = 4
        val sizes1 = lb.get(q).toInt() and 0xFF
        val sizes2 = lb.get(q + 1).toInt() and 0xFF
        q += 2
        val offSize = sizes1 ushr 4
        val lenSize = sizes1 and 0xF
        val baseSize = sizes2 ushr 4
        val idxSize = if (ver == 1 || ver == 2) sizes2 and 0xF else 0
        fun readN(n: Int): Long {
            var v = 0L
            for (i in 0 until n) v = (v shl 8) or (lb.get(q + i).toLong() and 0xFF)
            q += n
            return v
        }
        val count = if (ver < 2) readN(2) else readN(4)
        for (i in 0 until count) {
            val id = if (ver < 2) readN(2) else readN(4)
            var method = 0
            if (ver == 1 || ver == 2) method = (readN(2) and 0xF).toInt()
            readN(2) // data reference index
            val base = readN(baseSize)
            val extents = readN(2).toInt()
            var firstOffset = -1L
            for (k in 0 until extents) {
                if (idxSize > 0) readN(idxSize)
                val off = readN(offSize)
                readN(lenSize)
                if (k == 0) firstOffset = off
            }
            if (id != exifId || firstOffset < 0) continue
            var pos = base + firstOffset
            if (method == 1) pos += (idat?.body ?: return false) else if (method != 0) return false
            val hdr = buf(ch, pos, 4) ?: return false
            val skip = hdr.getInt(0).toLong() and 0xFFFFFFFFL
            var tiff = pos + 4 + skip
            // some writers keep the "Exif\0\0" prefix
            val sig = buf(ch, tiff, 6)
            if (sig != null && sig.get(0) == 'E'.code.toByte() && sig.get(1) == 'x'.code.toByte()) tiff += 6
            return parseTiff(ch, tiff, out)
        }
        return false
    }

    // ---------------------------------------------------------------- TIFF / EXIF IFDs

    private class Tiff(val ch: FileChannel, val base: Long, val order: ByteOrder) {
        fun b(pos: Long, n: Int): ByteBuffer? = buf(ch, pos, n, order)
    }

    private fun typeSize(t: Int) = when (t) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11 -> 4
        5, 10, 12 -> 8
        13 -> 4
        else -> 1
    }

    private fun parseTiff(ch: FileChannel, base: Long, out: ExifData): Boolean {
        val h = buf(ch, base, 8) ?: return false
        val order = when {
            h.get(0) == 'I'.code.toByte() && h.get(1) == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            h.get(0) == 'M'.code.toByte() && h.get(1) == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return false
        }
        h.order(order)
        if ((h.getShort(2).toInt() and 0xFFFF) != 42) return false
        val t = Tiff(ch, base, order)
        val dims = ArrayList<Pair<Int, Int>>()
        var exifW = 0
        var exifH = 0
        val seen = HashSet<Long>()

        fun walk(ifdOff: Long, kind: Int, depth: Int) { // kind 0 = IFD0, 1 = Exif, 2 = SubIFD
            if (ifdOff <= 0 || depth > 3 || !seen.add(ifdOff)) return
            val cb = t.b(base + ifdOff, 2) ?: return
            val n = cb.getShort(0).toInt() and 0xFFFF
            if (n == 0 || n > 1000) return
            val e = t.b(base + ifdOff + 2, n * 12) ?: return
            var w = 0
            var hh = 0
            val subs = ArrayList<Long>()
            for (i in 0 until n) {
                val o = i * 12
                val tag = e.getShort(o).toInt() and 0xFFFF
                val type = e.getShort(o + 2).toInt() and 0xFFFF
                val count = e.getInt(o + 4).toLong() and 0xFFFFFFFFL
                val total = typeSize(type) * count
                val entryPos = base + ifdOff + 2 + o
                val valuePos = if (total <= 4) entryPos + 8 else base + (e.getInt(o + 8).toLong() and 0xFFFFFFFFL)
                fun intVal(): Long = when (type) {
                    3 -> (e.getShort(o + 8).toInt() and 0xFFFF).toLong()
                    4, 13 -> e.getInt(o + 8).toLong() and 0xFFFFFFFFL
                    else -> 0
                }
                fun rational(): Double {
                    val r = t.b(valuePos, 8) ?: return 0.0
                    val num = r.getInt(0).toLong() and 0xFFFFFFFFL
                    val den = r.getInt(4).toLong() and 0xFFFFFFFFL
                    return if (den == 0L) 0.0 else num.toDouble() / den
                }
                fun ascii(): String {
                    if (type != 2 || count <= 0 || count > 256) return ""
                    val r = t.b(valuePos, count.toInt()) ?: return ""
                    val bytes = ByteArray(count.toInt()) { r.get(it) }
                    var end = bytes.indexOf(0.toByte())
                    if (end < 0) end = bytes.size
                    return String(bytes, 0, end, Charsets.UTF_8).trim()
                }
                when (kind) {
                    0, 2 -> when (tag) {
                        0x010F -> if (kind == 0) out.make = ascii()
                        0x0110 -> if (kind == 0) out.model = ascii()
                        0x0112 -> if (kind == 0) out.orientation = intVal().toInt().takeIf { it in 1..8 } ?: 1
                        0x0100 -> w = intVal().toInt()
                        0x0101 -> hh = intVal().toInt()
                        0x8769 -> if (kind == 0) walk(intVal(), 1, depth + 1)
                        0x014A -> {
                            if (count == 1L) subs.add(intVal())
                            else if (count in 2..16) {
                                val arr = t.b(valuePos, (count * 4).toInt())
                                if (arr != null) for (k in 0 until count.toInt()) subs.add(arr.getInt(k * 4).toLong() and 0xFFFFFFFFL)
                            }
                        }
                    }
                    1 -> when (tag) {
                        0x829A -> out.exposure = rational()
                        0x829D -> out.fNumber = rational().toFloat()
                        0x8827 -> if (out.iso == 0) out.iso = intVal().toInt()
                        0x8832 -> {
                            val rei = intVal().toInt()
                            if (rei > 0) out.iso = rei // exact value, also above 65535
                        }
                        0x920A -> out.focal = rational().toFloat()
                        0xA434 -> out.lens = ascii()
                        0xA002 -> exifW = intVal().toInt()
                        0xA003 -> exifH = intVal().toInt()
                    }
                }
            }
            if (w > 0 && hh > 0) dims.add(Pair(w, hh))
            for (s in subs) walk(s, 2, depth + 1)
            if (kind == 0 && depth == 0) {
                // IFD1 (thumbnail) is not interesting; stop here
            }
        }

        val first = h.getInt(4).toLong() and 0xFFFFFFFFL
        walk(first, 0, 0)
        if (exifW > 0 && exifH > 0) {
            out.width = exifW; out.height = exifH
        } else {
            val best = dims.maxByOrNull { it.first.toLong() * it.second }
            if (best != null) {
                out.width = best.first; out.height = best.second
            }
        }
        if (out.iso == 65535) out.iso = 0 // "too high to say" without RecommendedExposureIndex
        return true
    }

    // ---------------------------------------------------------------- formatting

    fun fmtExposure(s: Double): String = when {
        s <= 0 -> "?"
        s >= 1 -> if (Math.abs(s - Math.rint(s)) < 0.05) "${Math.round(s)}\"" else String.format(java.util.Locale.getDefault(), "%.1f\"", s)
        else -> "1/${Math.round(1 / s)}"
    }

    fun fmtAperture(f: Float): String {
        val r = Math.round(f * 10) / 10f
        return if (r == Math.rint(r.toDouble()).toFloat()) "f/${r.toInt()}" else "f/" + String.format(java.util.Locale.getDefault(), "%.1f", r)
    }
}
