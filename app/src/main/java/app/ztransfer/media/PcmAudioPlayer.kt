package app.ztransfer.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaDataSource
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Plays the PCM audio track of a MOV file (e.g. Nikon's 24-bit LPCM) through AudioTrack.
 * The video itself is played by MediaPlayer; [PlayerActivity] keeps both in sync.
 */
class PcmAudioPlayer(private val pfd: ParcelFileDescriptor, private val audio: MovAudio) {
    private val channel: FileChannel = FileInputStream(pfd.fileDescriptor).channel
    private val outChannels = if (audio.channels == 1) 1 else 2

    @Volatile
    private var track: AudioTrack? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var startFrame = 0L

    @Volatile
    var startedAt = 0L
        private set

    @Synchronized
    fun start(positionMs: Long) {
        stopInternal()
        val rate = audio.sampleRate
        val mask = if (outChannels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_FLOAT)
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
                )
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(mask).build())
                .setBufferSizeInBytes(maxOf(min, rate * outChannels * 4 / 5))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            return
        }
        track = t
        startFrame = positionMs * rate / 1000
        running = true
        startedAt = System.currentTimeMillis()
        t.play()
        val from = startFrame
        val th = Thread({ loop(t, from) }, "pcm-audio")
        thread = th
        th.start()
    }

    private fun loop(t: AudioTrack, from: Long) {
        val frames = 2048
        val ch = audio.channels
        val buf = FloatArray(frames * ch)
        val out = if (ch > 2) FloatArray(frames * 2) else buf
        val scratch = ByteBuffer.allocate(frames * audio.bytesPerFrame)
        var f = from
        try {
            while (running) {
                val n = audio.readFrames(channel, f, frames, buf, scratch)
                if (n <= 0) break
                val samples: Int
                if (ch > 2) {
                    for (i in 0 until n) {
                        out[2 * i] = buf[i * ch]
                        out[2 * i + 1] = buf[i * ch + 1]
                    }
                    samples = n * 2
                } else samples = n * ch
                var off = 0
                while (off < samples && running) {
                    val w = t.write(out, off, samples - off, AudioTrack.WRITE_BLOCKING)
                    if (w <= 0) return
                    off += w
                }
                f += n
            }
        } catch (_: Exception) {
        }
    }

    /** Current audio position in ms (or -1 if not playing). */
    fun positionMs(): Long {
        val t = track ?: return -1
        val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        return (startFrame + head) * 1000 / audio.sampleRate
    }

    fun setVolume(v: Float) {
        try {
            track?.setVolume(v)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun stop() = stopInternal()

    private fun stopInternal() {
        running = false
        val t = track
        track = null
        if (t != null) {
            try {
                t.pause()
                t.flush()
            } catch (_: Exception) {
            }
        }
        try {
            thread?.join(400)
        } catch (_: InterruptedException) {
        }
        thread = null
        try {
            t?.release()
        } catch (_: Exception) {
        }
    }

    fun release() {
        stop()
        try {
            channel.close()
        } catch (_: Exception) {
        }
        try {
            pfd.close()
        } catch (_: Exception) {
        }
    }
}

/**
 * Presents a file to MediaPlayer with a few bytes replaced. Used to rename the PCM audio 'trak'
 * box to 'free', so the system player shows the video without touching the audio it can't decode.
 */
class PatchedDataSource(
    private val pfd: ParcelFileDescriptor,
    private val patchOffset: Long,
    private val patch: ByteArray,
) : MediaDataSource() {
    private val channel = FileInputStream(pfd.fileDescriptor).channel
    private val total = pfd.statSize

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= total) return -1
        if (size <= 0) return 0
        val want = minOf(size.toLong(), total - position).toInt()
        val bb = ByteBuffer.wrap(buffer, offset, want)
        var p = position
        while (bb.hasRemaining()) {
            val r = channel.read(bb, p)
            if (r <= 0) break
            p += r
        }
        val n = bb.position() - offset
        if (n <= 0) return -1
        val ps = patchOffset
        val pe = patchOffset + patch.size
        if (position < pe && position + n > ps) {
            val from = maxOf(ps, position)
            val to = minOf(pe, position + n)
            var q = from
            while (q < to) {
                buffer[offset + (q - position).toInt()] = patch[(q - ps).toInt()]
                q++
            }
        }
        return n
    }

    override fun getSize(): Long = total

    override fun close() {
        try {
            channel.close()
        } catch (_: Exception) {
        }
        try {
            pfd.close()
        } catch (_: Exception) {
        }
    }
}
