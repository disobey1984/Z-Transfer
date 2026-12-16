import app.ztransfer.media.MovAudio
import app.ztransfer.media.TiffPreview
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun main(args: Array<String>) {
    val dir = File(args[0])
    // ---- NEF ----
    RandomAccessFile(File(dir, "TEST.NEF"), "r").use { f ->
        val res = TiffPreview.scan(f.channel) ?: error("no previews")
        for (p in res.previews) println("NEF preview at ${p.offset} len ${p.length} ${p.width}x${p.height}")
        println("orientation=${res.orientation} rotation=${TiffPreview.rotationFor(res.orientation)}")
        val best = res.best!!
        check(best.width == 2400 && best.height == 1600) { "best preview wrong" }
        check(res.orientation == 6)
        val bytes = TiffPreview.readPreview(f.channel, best)
        check(bytes.contentEquals(File(dir, "TEST_full.jpg").readBytes())) { "preview bytes differ" }
        val th = res.forThumbnail(320)!!
        check(th.width == 640) { "thumbnail choice wrong: ${th.width}" }
        println("NEF OK (${res.previews.size} previews, thumb ${th.width}x${th.height})")
    }
    // ---- MOV audio ----
    for (name in listOf("a_s24le.mov", "a_s24be.mov", "a_s16le.mov", "a_s16be.mov", "a_s32le.mov", "a_f32le.mov", "a_lpcm24.mov", "a_aac.mp4")) {
        RandomAccessFile(File(dir, name), "r").use { f ->
            val a = MovAudio.parse(f.channel)
            if (a == null) { println("$name: no audio parsed"); return@use }
            print("$name: ${a.fourcc} ch=${a.channels} rate=${a.sampleRate} bits=${a.bitsPerSample} float=${a.isFloat} be=${a.bigEndian} bpf=${a.bytesPerFrame} pcm=${a.isPcm} soft=${a.needsSoftwarePcm}")
            if (!a.isPcm) { println(" (native)"); return@use }
            print(" frames=${a.totalFrames} dur=${a.durationMs}ms")
            // check trak patch offset points at 'trak'
            val tb = ByteBuffer.allocate(4); f.channel.read(tb, a.trakTypeOffset)
            check(String(tb.array()) == "trak") { "trak offset wrong" }
            // read all frames in odd-sized pieces, compare with ffmpeg decode
            val ref = File(dir, "$name.f32").readBytes()
            val refBuf = ByteBuffer.wrap(ref).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val out = FloatArray(4096 * a.channels)
            val scratch = ByteBuffer.allocate(64 * 1024)
            var frame = 0L
            var maxErr = 0f
            var piece = 1000
            while (true) {
                val n = a.readFrames(f.channel, frame, piece, out, scratch)
                if (n == 0) break
                for (i in 0 until n * a.channels) {
                    val r = refBuf.get((frame * a.channels + i).toInt())
                    maxErr = maxOf(maxErr, Math.abs(r - out[i]))
                }
                frame += n
                piece = if (piece == 1000) 4096 else 777
            }
            // random seek check
            val seekFrame = a.totalFrames / 3
            val n2 = a.readFrames(f.channel, seekFrame, 10, out, scratch)
            for (i in 0 until n2 * a.channels) maxErr = maxOf(maxErr, Math.abs(refBuf.get((seekFrame * a.channels + i).toInt()) - out[i]))
            println(" read=$frame maxErr=$maxErr")
            check(frame == a.totalFrames && frame.toInt() == ref.size / 4 / a.channels) { "frame count mismatch ${ref.size / 4 / a.channels}" }
            check(maxErr < 1e-4) { "sample mismatch" }
        }
    }
    println("MEDIA TESTS PASSED")
}
