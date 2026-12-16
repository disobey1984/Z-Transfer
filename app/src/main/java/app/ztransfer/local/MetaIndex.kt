package app.ztransfer.local

import android.content.Context
import android.media.ExifInterface
import android.os.Process
import app.ztransfer.App
import app.ztransfer.media.ExifData
import app.ztransfer.media.ExifLite
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Shooting data (ISO, aperture, shutter, focal length, lens, ...) of the downloaded photos,
 * read once in the background and cached in a small file.
 */
class MetaIndex(private val ctx: Context) {
    private val file = File(ctx.filesDir, "meta.tsv")
    private val map = HashMap<String, ExifData>()
    private val exec = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArrayList<Runnable>()

    @Volatile
    var scanning = false
        private set

    @Volatile
    var scanDone = 0
        private set

    @Volatile
    var scanTotal = 0
        private set

    init {
        exec.execute { load() }
    }

    fun addListener(r: Runnable) = listeners.add(r)
    fun removeListener(r: Runnable) = listeners.remove(r)
    private fun fire() = App.ui { for (l in listeners) l.run() }

    private fun key(it: LocalItem) = "${it.id}:${it.size}"

    @Synchronized
    fun get(item: LocalItem): ExifData? = map[key(item)]

    /** Reads the shooting data of all photos that are not in the cache yet. */
    fun ensure(items: List<LocalItem>) {
        val missing = synchronized(this) { items.filter { !it.isVideo && !map.containsKey(key(it)) } }
        if (missing.isEmpty()) return
        exec.execute { scan(missing) }
    }

    private fun scan(list: List<LocalItem>) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        } catch (_: Exception) {
        }
        val todo = synchronized(this) { list.filter { !map.containsKey(key(it)) } }
        if (todo.isEmpty()) return
        scanning = true
        scanTotal = todo.size
        scanDone = 0
        fire()
        val pending = StringBuilder()
        for ((i, item) in todo.withIndex()) {
            val d = read(item) ?: ExifData()
            synchronized(this) { map[key(item)] = d }
            pending.append(line(key(item), d))
            scanDone = i + 1
            if ((i + 1) % 40 == 0) {
                flush(pending)
                fire()
            }
        }
        flush(pending)
        scanning = false
        fire()
    }

    private fun read(item: LocalItem): ExifData? {
        try {
            ctx.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
                val fast = try {
                    FileInputStream(pfd.fileDescriptor).channel.use { ExifLite.read(it) }
                } catch (_: Exception) {
                    null
                }
                if (fast != null && !fast.isEmpty) return fast
                // Fallback: Android's own EXIF reader (covers unusual HEIF layouts)
                val e = ExifInterface(pfd.fileDescriptor)
                val d = ExifData()
                d.iso = e.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0).let { if (it == 65535) 0 else it }
                d.fNumber = e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).toFloat()
                d.exposure = e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                d.focal = e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).toFloat()
                d.model = e.getAttribute(ExifInterface.TAG_MODEL)?.trim() ?: ""
                d.make = e.getAttribute(ExifInterface.TAG_MAKE)?.trim() ?: ""
                d.lens = e.getAttribute("LensModel")?.trim() ?: ""
                d.orientation = e.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1).let { if (it in 1..8) it else 1 }
                d.width = e.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                d.height = e.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                return d
            }
        } catch (_: Throwable) {
        }
        return null
    }

    // ---------------- persistence ----------------

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    private fun line(k: String, d: ExifData): String =
        "$k\t${d.iso}\t${d.fNumber}\t${d.exposure}\t${d.focal}\t${d.orientation}\t${d.width}\t${d.height}\t${clean(d.lens)}\t${clean(d.model)}\n"

    private fun flush(sb: StringBuilder) {
        if (sb.isEmpty()) return
        try {
            file.appendText(sb.toString())
        } catch (_: Exception) {
        }
        sb.setLength(0)
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val loaded = HashMap<String, ExifData>()
            file.forEachLine { l ->
                val p = l.split('\t')
                if (p.size >= 10) {
                    val d = ExifData()
                    d.iso = p[1].toIntOrNull() ?: 0
                    d.fNumber = p[2].toFloatOrNull() ?: 0f
                    d.exposure = p[3].toDoubleOrNull() ?: 0.0
                    d.focal = p[4].toFloatOrNull() ?: 0f
                    d.orientation = p[5].toIntOrNull() ?: 1
                    d.width = p[6].toIntOrNull() ?: 0
                    d.height = p[7].toIntOrNull() ?: 0
                    d.lens = p[8]
                    d.model = p[9]
                    loaded[p[0]] = d
                }
            }
            synchronized(this) { map.putAll(loaded) }
            fire()
        } catch (_: Exception) {
        }
    }
}
