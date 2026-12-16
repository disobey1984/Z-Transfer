package app.ztransfer.local

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import app.ztransfer.App
import app.ztransfer.camera.CamFile
import java.io.File

/**
 * Remembers which camera files were downloaded (key = name|size|capture date) and where
 * unfinished downloads live, so they can be resumed.
 */
class LocalIndex(ctx: Context) {
    private val file = File(ctx.filesDir, "index.tsv")
    private val done = HashMap<String, String>()
    private val pending = HashMap<String, String>()

    init {
        try {
            if (file.exists()) {
                for (line in file.readLines()) {
                    val p = line.split('\t')
                    if (p.size < 3) continue
                    if (p[2] == "done") done[p[0]] = p[1] else pending[p[0]] = p[1]
                }
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun isDownloaded(key: String) = done.containsKey(key)

    @Synchronized
    fun pendingUri(key: String): Uri? = pending[key]?.let { Uri.parse(it) }

    @Synchronized
    fun setPending(key: String, uri: Uri) {
        pending[key] = uri.toString()
        save()
    }

    @Synchronized
    fun setDone(key: String, uri: Uri) {
        pending.remove(key)
        done[key] = uri.toString()
        save()
    }

    @Synchronized
    fun clearPending(key: String) {
        if (pending.remove(key) != null) save()
    }

    @Synchronized
    fun forgetUri(uri: Uri) {
        val s = uri.toString()
        val it = done.entries.iterator()
        var changed = false
        while (it.hasNext()) if (it.next().value == s) {
            it.remove(); changed = true
        }
        if (changed) save()
    }

    private fun save() {
        try {
            val sb = StringBuilder()
            for ((k, v) in done) sb.append(k).append('\t').append(v).append("\tdone\n")
            for ((k, v) in pending) sb.append(k).append('\t').append(v).append("\tpending\n")
            val tmp = File(file.parentFile, "index.tmp")
            tmp.writeText(sb.toString())
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }

    /** Marks camera files whose name and size already exist in our camera folders (e.g. after reinstall). */
    fun markExistingInMediaStore(files: List<CamFile>, folders: Set<String>) {
        val existing = HashSet<String>()
        try {
            val cr = App.instance.contentResolver
            val proj = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE)
            val (sel, args) = LocalMedia.folderSelection(folders)
            cr.query(MediaStore.Files.getContentUri("external"), proj, sel, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    existing.add(name.uppercase() + "|" + c.getLong(1))
                }
            }
        } catch (_: Exception) {
        }
        for (f in files) {
            if (f.downloaded) continue
            val n = f.name.uppercase()
            val alt = if (n.endsWith(".HIF")) n.dropLast(4) + ".HEIF" else n
            if (existing.contains(n + "|" + f.size) || existing.contains(alt + "|" + f.size)) f.downloaded = true
        }
    }
}
