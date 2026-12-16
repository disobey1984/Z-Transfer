package app.ztransfer.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Finds the JPEG previews embedded in a NEF (TIFF-based RAW). Nikon Z bodies store a full-size
 * JPEG in SubIFD0 and smaller ones in IFD/MakerNote. Android cannot develop NEF itself, so the
 * app shows these embedded JPEGs (the same picture the camera shows on its monitor).
 */
object TiffPreview {

    class Preview(val offset: Long, val length: Int, val width: Int, val height: Int)

    class Result(val previews: List<Preview>, val orientation: Int) {
        /** Largest preview (by pixels, then bytes). */
        val best: Preview? get() = previews.maxWithOrNull(PREVIEW_ORDER)

        /** Smallest preview that is at least [minEdge] pixels on its long edge (falls back to best). */
        fun forThumbnail(minEdge: Int): Preview? {
            val ok = previews.filter { maxOf(it.width, it.height) >= minEdge }
            return ok.minWithOrNull(PREVIEW_ORDER) ?: best
        }
    }

    private val PREVIEW_ORDER = object : Comparator<Preview> {
        override fun compare(a: Preview, b: Preview): Int {
            val pa = a.width.toLong() * a.height
            val pb = b.width.toLong() * b.height
            if (pa != pb) return if (pa < pb) -1 else 1
            return a.length.compareTo(b.length)
        }
    }

    private class Reader(val ch: FileChannel, val base: Long, val order: ByteOrder) {
        val size = ch.size()
        fun bytes(pos: Long, n: Int): ByteBuffer? {
            if (pos < 0 || n < 0 || pos + n > size) return null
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
    }

    fun scan(ch: FileChannel): Result? {
        val head = ByteBuffer.allocate(8)
        if (ch.read(head, 0) < 8) return null
        head.flip()
        val order = when {
            head.get(0) == 'I'.code.toByte() && head.get(1) == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            head.get(0) == 'M'.code.toByte() && head.get(1) == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        head.order(order)
        if ((head.getShort(2).toInt() and 0xFFFF) != 42) return null
        val ifd0 = head.getInt(4).toLong() and 0xFFFFFFFFL
        val rd = Reader(ch, 0, order)
        val found = ArrayList<Preview>()
        var orientation = 1
        val visited = HashSet<Long>()

        fun walk(r: Reader, ifdOffset: Long, depth: Int, isIfd0: Boolean, followNext: Boolean) {
            var off = ifdOffset
            var chain = 0
            while (off > 0 && chain < 8 && depth < 4) {
                if (!visited.add(r.base + off)) return
                val cntBuf = r.bytes(r.base + off, 2) ?: return
                val count = cntBuf.getShort(0).toInt() and 0xFFFF
                if (count == 0 || count > 1000) return
                val entries = r.bytes(r.base + off + 2, count * 12 + 4) ?: return
                var jpegOff = -1L
                var jpegLen = -1L
                var compression = -1
                var stripOff = -1L
                var stripLen = -1L
                val subIfds = ArrayList<Long>()
                var exifIfd = -1L
                var makerNote = -1L
                var makerNoteLen = 0L
                var previewIfd = -1L
                for (i in 0 until count) {
                    val e = i * 12
                    val tag = entries.getShort(e).toInt() and 0xFFFF
                    val type = entries.getShort(e + 2).toInt() and 0xFFFF
                    val n = entries.getInt(e + 4).toLong() and 0xFFFFFFFFL
                    val v32 = entries.getInt(e + 8).toLong() and 0xFFFFFFFFL
                    val v16 = entries.getShort(e + 8).toInt() and 0xFFFF
                    val single = if (type == 3) v16.toLong() else v32
                    when (tag) {
                        0x0112 -> if (isIfd0 && chain == 0) orientation = v16
                        0x0103 -> compression = single.toInt()
                        0x0201 -> jpegOff = v32
                        0x0202 -> jpegLen = v32
                        0x0111 -> if (n == 1L) stripOff = single
                        0x0117 -> if (n == 1L) stripLen = single
                        0x014A -> {
                            if (n == 1L) subIfds.add(v32)
                            else if (n in 2..16) {
                                val arr = r.bytes(r.base + v32, (n * 4).toInt())
                                if (arr != null) for (k in 0 until n.toInt()) subIfds.add(arr.getInt(k * 4).toLong() and 0xFFFFFFFFL)
                            }
                        }
                        0x8769 -> exifIfd = v32
                        0x927C -> {
                            makerNote = v32; makerNoteLen = n
                        }
                        0x0011 -> if (depth >= 1 && r.base != 0L) previewIfd = v32 // Nikon MakerNote PreviewIFD
                    }
                }
                if (jpegOff > 0 && jpegLen > 0) addCandidate(r, r.base + jpegOff, jpegLen, found)
                if (stripOff > 0 && stripLen > 0 && (compression == 6 || compression == 7)) {
                    addCandidate(r, r.base + stripOff, stripLen, found)
                }
                for (s in subIfds) walk(r, s, depth + 1, false, false)
                if (exifIfd > 0) walk(r, exifIfd, depth + 1, false, false)
                if (previewIfd > 0) walk(r, previewIfd, depth + 1, false, false)
                if (makerNote > 0 && makerNoteLen > 18) walkNikonMakerNote(r, makerNote, depth) { rr, o, d ->
                    walk(rr, o, d, false, false)
                }
                if (!followNext) return
                off = entries.getInt(count * 12).toLong() and 0xFFFFFFFFL
                chain++
            }
        }

        walk(rd, ifd0, 0, true, true)
        // Deduplicate by offset
        val unique = found.distinctBy { it.offset }
        if (unique.isEmpty()) return null
        return Result(unique, if (orientation in 1..8) orientation else 1)
    }

    /** Nikon type-3 MakerNote: "Nikon\0" + version + an embedded TIFF header; offsets are relative to it. */
    private fun walkNikonMakerNote(
        r: Reader, mnOffset: Long, depth: Int,
        walker: (Reader, Long, Int) -> Unit,
    ) {
        val hdr = r.bytes(mnOffset, 18) ?: return
        val sig = ByteArray(5) { hdr.get(it) }
        if (String(sig, Charsets.US_ASCII) != "Nikon") return
        val tiffBase = mnOffset + 10
        val bo = when {
            hdr.get(10) == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            hdr.get(10) == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return
        }
        val inner = Reader(r.ch, tiffBase, bo)
        val h = inner.bytes(tiffBase, 8) ?: return
        val first = h.getInt(4).toLong() and 0xFFFFFFFFL
        walker(inner, first, depth + 1)
    }

    private fun addCandidate(r: Reader, pos: Long, len: Long, out: MutableList<Preview>) {
        if (len < 512 || len > Int.MAX_VALUE || pos + len > r.size) return
        val head = r.bytes(pos, minOf(len, 65536L).toInt()) ?: return
        if ((head.get(0).toInt() and 0xFF) != 0xFF || (head.get(1).toInt() and 0xFF) != 0xD8) return
        val dims = jpegDimensions(head) ?: return
        out.add(Preview(pos, len.toInt(), dims.first, dims.second))
    }

    /** Reads width/height from the SOF marker of a JPEG (buffer must start at SOI). */
    fun jpegDimensions(b: ByteBuffer): Pair<Int, Int>? {
        var p = 2
        val lim = b.limit()
        while (p + 4 <= lim) {
            if ((b.get(p).toInt() and 0xFF) != 0xFF) {
                p++; continue
            }
            val marker = b.get(p + 1).toInt() and 0xFF
            if (marker == 0xFF) {
                p++; continue
            }
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
                p += 2; continue
            }
            if (marker == 0xD9 || marker == 0xDA) return null
            val segLen = ((b.get(p + 2).toInt() and 0xFF) shl 8) or (b.get(p + 3).toInt() and 0xFF)
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof && p + 9 <= lim) {
                val h = ((b.get(p + 5).toInt() and 0xFF) shl 8) or (b.get(p + 6).toInt() and 0xFF)
                val w = ((b.get(p + 7).toInt() and 0xFF) shl 8) or (b.get(p + 8).toInt() and 0xFF)
                return Pair(w, h)
            }
            p += 2 + segLen
        }
        return null
    }

    /** Reads a preview's bytes. */
    fun readPreview(ch: FileChannel, p: Preview): ByteArray {
        val b = ByteBuffer.allocate(p.length)
        var pos = p.offset
        while (b.hasRemaining()) {
            val r = ch.read(b, pos)
            if (r <= 0) break
            pos += r
        }
        return b.array()
    }

    /** EXIF orientation -> clockwise rotation in degrees (mirrored variants mapped to their rotation). */
    fun rotationFor(orientation: Int): Int = when (orientation) {
        3, 4 -> 180
        5, 6 -> 90
        7, 8 -> 270
        else -> 0
    }
}
