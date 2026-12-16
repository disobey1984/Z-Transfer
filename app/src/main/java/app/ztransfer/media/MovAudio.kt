package app.ztransfer.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Minimal QuickTime/MP4 parser for the audio track. Nikon writes MOV audio as 24-bit linear PCM,
 * which Android's built-in extractor does not understand. For such files the app plays the video
 * with the system player and feeds the PCM audio itself (see PcmAudioPlayer).
 */
class MovAudio private constructor(
    /** File offset of the 4-byte type field of the audio 'trak' box (patched to 'free' for the system player). */
    val trakTypeOffset: Long,
    val fourcc: String,
    val channels: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val isFloat: Boolean,
    val bigEndian: Boolean,
    /** 8-bit samples: unsigned ('raw ') or signed ('twos'). */
    val unsigned8: Boolean,
    val bytesPerFrame: Int,
    private val chunkOffsets: LongArray,
    /** frame index at which each chunk starts; last element = total frames */
    private val chunkStartFrame: LongArray,
) {
    val isPcm: Boolean get() = bytesPerFrame > 0
    val totalFrames: Long get() = chunkStartFrame[chunkStartFrame.size - 1]
    val durationMs: Long get() = if (sampleRate > 0) totalFrames * 1000 / sampleRate else 0

    /** True when Android's own player can't be trusted with this audio track. */
    val needsSoftwarePcm: Boolean
        get() = isPcm && !(fourcc == "sowt" && bitsPerSample == 16) && !(fourcc == "twos" && bitsPerSample == 16)

    /**
     * Reads up to [maxFrames] frames starting at [frame] and converts them to interleaved float.
     * Returns the number of frames read (0 at the end).
     */
    fun readFrames(ch: FileChannel, frame: Long, maxFrames: Int, out: FloatArray, scratch: ByteBuffer): Int {
        if (frame >= totalFrames || maxFrames <= 0) return 0
        var ci = findChunk(frame)
        var f = frame
        var done = 0
        while (done < maxFrames && ci < chunkOffsets.size) {
            val chunkFrames = chunkStartFrame[ci + 1] - chunkStartFrame[ci]
            val inChunk = f - chunkStartFrame[ci]
            val avail = chunkFrames - inChunk
            if (avail <= 0) {
                ci++; continue
            }
            var n = minOf(avail, (maxFrames - done).toLong()).toInt()
            n = minOf(n, scratch.capacity() / bytesPerFrame)
            if (n <= 0) break
            scratch.clear()
            scratch.limit(n * bytesPerFrame)
            var pos = chunkOffsets[ci] + inChunk * bytesPerFrame
            while (scratch.hasRemaining()) {
                val r = ch.read(scratch, pos)
                if (r <= 0) break
                pos += r
            }
            val gotFrames = scratch.position() / bytesPerFrame
            if (gotFrames <= 0) break
            convert(scratch.array(), gotFrames, out, done * channels)
            done += gotFrames
            f += gotFrames
            if (gotFrames < n) break
        }
        return done
    }

    private fun findChunk(frame: Long): Int {
        var lo = 0
        var hi = chunkOffsets.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (chunkStartFrame[mid] <= frame) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun convert(src: ByteArray, frames: Int, out: FloatArray, outOff: Int) {
        val samples = frames * channels
        val bps = bitsPerSample / 8
        val step = bytesPerFrame / channels // container bytes per sample (may exceed bps)
        var o = outOff
        var p = 0
        for (s in 0 until samples) {
            out[o++] = sample(src, p, bps)
            p += step
        }
    }

    private fun sample(b: ByteArray, p: Int, bps: Int): Float {
        if (isFloat) {
            return if (bps == 4) {
                val bits = if (bigEndian) be32(b, p) else le32(b, p)
                java.lang.Float.intBitsToFloat(bits)
            } else {
                val lo: Long
                val hi: Long
                if (bigEndian) {
                    hi = be32(b, p).toLong() and 0xFFFFFFFFL; lo = be32(b, p + 4).toLong() and 0xFFFFFFFFL
                } else {
                    lo = le32(b, p).toLong() and 0xFFFFFFFFL; hi = le32(b, p + 4).toLong() and 0xFFFFFFFFL
                }
                java.lang.Double.longBitsToDouble((hi shl 32) or lo).toFloat()
            }
        }
        return when (bps) {
            1 -> if (unsigned8) ((b[p].toInt() and 0xFF) - 128) / 128f else b[p] / 128f
            2 -> {
                val v = if (bigEndian) ((b[p].toInt() shl 8) or (b[p + 1].toInt() and 0xFF))
                else ((b[p + 1].toInt() shl 8) or (b[p].toInt() and 0xFF))
                v.toShort() / 32768f
            }
            3 -> {
                val v = if (bigEndian) ((b[p].toInt() shl 16) or ((b[p + 1].toInt() and 0xFF) shl 8) or (b[p + 2].toInt() and 0xFF))
                else ((b[p + 2].toInt() shl 16) or ((b[p + 1].toInt() and 0xFF) shl 8) or (b[p].toInt() and 0xFF))
                v / 8388608f
            }
            4 -> (if (bigEndian) be32(b, p) else le32(b, p)) / 2147483648f
            else -> 0f
        }
    }

    private fun le32(b: ByteArray, p: Int) =
        (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16) or (b[p + 3].toInt() shl 24)

    private fun be32(b: ByteArray, p: Int) =
        (b[p + 3].toInt() and 0xFF) or ((b[p + 2].toInt() and 0xFF) shl 8) or ((b[p + 1].toInt() and 0xFF) shl 16) or (b[p].toInt() shl 24)

    companion object {
        private class Box(val start: Long, val type: String, val headerSize: Int, val end: Long) {
            val bodyStart: Long get() = start + headerSize
        }

        private class Ctx(val ch: FileChannel) {
            val size = ch.size()
            fun buf(pos: Long, n: Int): ByteBuffer? {
                if (pos < 0 || n < 0 || pos + n > size) return null
                val b = ByteBuffer.allocate(n).order(ByteOrder.BIG_ENDIAN)
                var p = pos
                while (b.hasRemaining()) {
                    val r = ch.read(b, p)
                    if (r <= 0) return null
                    p += r
                }
                b.flip()
                return b
            }

            fun children(start: Long, end: Long): List<Box> {
                val out = ArrayList<Box>()
                var p = start
                var guard = 0
                while (p + 8 <= end && guard++ < 10000) {
                    val h = buf(p, 8) ?: break
                    var sz = h.getInt(0).toLong() and 0xFFFFFFFFL
                    val type = String(byteArrayOf(h.get(4), h.get(5), h.get(6), h.get(7)), Charsets.ISO_8859_1)
                    var hs = 8
                    if (sz == 1L) {
                        val h2 = buf(p + 8, 8) ?: break
                        sz = h2.getLong(0)
                        hs = 16
                    } else if (sz == 0L) {
                        sz = end - p
                    }
                    if (sz < hs || p + sz > end) break
                    out.add(Box(p, type, hs, p + sz))
                    p += sz
                }
                return out
            }
        }

        /** Returns the first audio track of a MOV/MP4 file, or null if there is none / it can't be parsed. */
        fun parse(ch: FileChannel): MovAudio? {
            val c = Ctx(ch)
            val moov = c.children(0, c.size).firstOrNull { it.type == "moov" } ?: return null
            for (trak in c.children(moov.bodyStart, moov.end).filter { it.type == "trak" }) {
                val mdia = c.children(trak.bodyStart, trak.end).firstOrNull { it.type == "mdia" } ?: continue
                val mdiaKids = c.children(mdia.bodyStart, mdia.end)
                val hdlr = mdiaKids.firstOrNull { it.type == "hdlr" } ?: continue
                val hb = c.buf(hdlr.bodyStart, 12) ?: continue
                val handler = String(byteArrayOf(hb.get(8), hb.get(9), hb.get(10), hb.get(11)), Charsets.ISO_8859_1)
                if (handler != "soun") continue
                val minf = mdiaKids.firstOrNull { it.type == "minf" } ?: continue
                val stbl = c.children(minf.bodyStart, minf.end).firstOrNull { it.type == "stbl" } ?: continue
                return parseStbl(c, trak, stbl)
            }
            return null
        }

        private fun parseStbl(c: Ctx, trak: Box, stbl: Box): MovAudio? {
            val kids = c.children(stbl.bodyStart, stbl.end)
            val stsd = kids.firstOrNull { it.type == "stsd" } ?: return null
            // ---- sample description ----
            val entries = c.children(stsd.bodyStart + 8, stsd.end)
            val entry = entries.firstOrNull() ?: return null
            val fourcc = entry.type
            val e = c.buf(entry.bodyStart, minOf(64L, entry.end - entry.bodyStart).toInt()) ?: return null
            if (e.limit() < 28) return null
            val version = e.getShort(8).toInt() and 0xFFFF
            var channels = e.getShort(16).toInt() and 0xFFFF
            var bits = e.getShort(18).toInt() and 0xFFFF
            var rate = (e.getInt(24).toLong() and 0xFFFFFFFFL ushr 16).toInt()
            var extStart = entry.bodyStart + 28
            var flags = 0
            var bytesPerFrame = 0
            var lpcmFramesPerPacket = 1
            if (version == 1 && e.limit() >= 44) {
                val bytesPerPacket = e.getInt(32)
                val bpf = e.getInt(36)
                val bytesPerSample = e.getInt(40)
                if (bytesPerSample in 1..8 && fourcc != "lpcm") bits = bytesPerSample * 8
                if (bpf > 0) bytesPerFrame = bpf
                if (bytesPerPacket <= 0) { /* ignore */ }
                extStart = entry.bodyStart + 44
            } else if (version == 2 && e.limit() >= 64) {
                val rateD = java.lang.Double.longBitsToDouble(e.getLong(32))
                rate = rateD.toInt()
                channels = e.getInt(40)
                bits = e.getInt(48)
                flags = e.getInt(52)
                bytesPerFrame = e.getInt(56)
                lpcmFramesPerPacket = e.getInt(60)
                extStart = entry.bodyStart + 64
            }
            // ---- extension boxes ('wave' > 'enda', 'pcmC') ----
            var littleEndianFlag: Boolean? = null
            var pcmCBits = 0
            fun scanExt(start: Long, end: Long, depth: Int) {
                for (b in c.children(start, end)) {
                    when (b.type) {
                        "wave" -> if (depth < 3) scanExt(b.bodyStart, b.end, depth + 1)
                        "enda" -> c.buf(b.bodyStart, 2)?.let { littleEndianFlag = (it.getShort(0).toInt() and 0xFF) != 0 }
                        "pcmC" -> c.buf(b.bodyStart, 6)?.let {
                            littleEndianFlag = (it.get(4).toInt() and 1) != 0
                            pcmCBits = it.get(5).toInt() and 0xFF
                        }
                    }
                }
            }
            if (extStart < entry.end) scanExt(extStart, entry.end, 0)

            var isFloat = false
            var bigEndian = true
            var unsigned8 = false
            var pcm = true
            when (fourcc) {
                "sowt" -> bigEndian = false
                "twos" -> bigEndian = true
                "raw " -> {
                    unsigned8 = true; bits = 8
                }
                "in24" -> {
                    bits = 24; bigEndian = littleEndianFlag != true
                }
                "in32" -> {
                    bits = 32; bigEndian = littleEndianFlag != true
                }
                "fl32" -> {
                    bits = 32; isFloat = true; bigEndian = littleEndianFlag != true
                }
                "fl64" -> {
                    bits = 64; isFloat = true; bigEndian = littleEndianFlag != true
                }
                "lpcm" -> {
                    isFloat = (flags and 1) != 0
                    bigEndian = (flags and 2) != 0
                    if (!isFloat && (flags and 4) == 0 && bits == 8) unsigned8 = true
                }
                "ipcm", "fpcm" -> {
                    isFloat = fourcc == "fpcm"
                    bigEndian = littleEndianFlag != true
                    if (pcmCBits > 0) bits = pcmCBits
                }
                else -> pcm = false
            }
            if (fourcc == "lpcm" && lpcmFramesPerPacket != 1) pcm = false
            if (pcm && (bits % 8 != 0 || bits !in 8..64 || channels !in 1..8 || rate <= 0)) pcm = false
            if (pcm && bytesPerFrame <= 0) bytesPerFrame = channels * bits / 8
            if (pcm && bytesPerFrame < channels * bits / 8) bytesPerFrame = channels * bits / 8

            if (!pcm) {
                return MovAudio(trak.start + 4, fourcc, channels, rate, bits, false, true, false, 0, LongArray(0), LongArray(1))
            }

            // ---- chunk table ----
            val stco = kids.firstOrNull { it.type == "stco" || it.type == "co64" } ?: return null
            val stsc = kids.firstOrNull { it.type == "stsc" } ?: return null
            val stsz = kids.firstOrNull { it.type == "stsz" }
            val coHead = c.buf(stco.bodyStart, 8) ?: return null
            val nChunks = coHead.getInt(4)
            if (nChunks <= 0 || nChunks > 10_000_000) return null
            val is64 = stco.type == "co64"
            val coData = c.buf(stco.bodyStart + 8, nChunks * (if (is64) 8 else 4)) ?: return null
            val offsets = LongArray(nChunks) { if (is64) coData.getLong(it * 8) else coData.getInt(it * 4).toLong() and 0xFFFFFFFFL }

            val scHead = c.buf(stsc.bodyStart, 8) ?: return null
            val nSc = scHead.getInt(4)
            if (nSc <= 0 || nSc > 10_000_000) return null
            val scData = c.buf(stsc.bodyStart + 8, nSc * 12) ?: return null
            val samplesPerChunk = IntArray(nChunks)
            for (i in 0 until nSc) {
                val first = scData.getInt(i * 12) - 1
                val spc = scData.getInt(i * 12 + 4)
                val next = if (i + 1 < nSc) scData.getInt((i + 1) * 12) - 1 else nChunks
                for (k in maxOf(0, first) until minOf(next, nChunks)) samplesPerChunk[k] = spc
            }

            var fixedSize = 1
            var perSample: ByteBuffer? = null
            if (stsz != null) {
                val zh = c.buf(stsz.bodyStart, 12)
                if (zh != null) {
                    fixedSize = zh.getInt(4)
                    val count = zh.getInt(8)
                    if (fixedSize == 0 && count in 1..50_000_000) perSample = c.buf(stsz.bodyStart + 12, count * 4)
                }
            }
            val starts = LongArray(nChunks + 1)
            var frames = 0L
            var sampleIndex = 0
            for (i in 0 until nChunks) {
                starts[i] = frames
                val n = samplesPerChunk[i]
                val chunkFrames: Long = when {
                    fixedSize > 1 -> n.toLong() * fixedSize / bytesPerFrame
                    fixedSize == 1 -> n.toLong()
                    perSample != null -> {
                        var bytes = 0L
                        for (k in 0 until n) {
                            val idx = sampleIndex + k
                            if (idx * 4 + 4 <= perSample.limit()) bytes += perSample.getInt(idx * 4).toLong() and 0xFFFFFFFFL
                        }
                        bytes / bytesPerFrame
                    }
                    else -> n.toLong()
                }
                sampleIndex += n
                frames += chunkFrames
            }
            starts[nChunks] = frames
            return MovAudio(trak.start + 4, fourcc, channels, rate, bits, isFloat, bigEndian, unsigned8, bytesPerFrame, offsets, starts)
        }
    }
}
