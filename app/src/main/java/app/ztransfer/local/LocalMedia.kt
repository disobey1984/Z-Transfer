package app.ztransfer.local

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import app.ztransfer.App
import app.ztransfer.camera.Kind
import app.ztransfer.camera.kindForName
import app.ztransfer.media.ExifData
import app.ztransfer.search.SearchItem

/** A downloaded file in the phone's media store (DCIM/<camera model>). */
class LocalItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val mime: String,
    val size: Long,
    val dateTaken: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val isVideo: Boolean,
) : SearchItem {
    /** Shooting data from MetaIndex (null until read). */
    @Volatile
    var meta: ExifData? = null

    override val searchName: String get() = name
    override val searchKind: Kind get() = kind
    override val searchDate: Long get() = dateTaken
    override val searchSize: Long get() = size
    override val searchDownloaded: Boolean? get() = null
    override val searchDurationMs: Long get() = durationMs
    override val searchWidth: Int get() = width
    override val searchHeight: Int get() = height
    override val searchMeta: ExifData? get() = meta

    val kind: Kind
        get() {
            val k = kindForName(name)
            if (k != Kind.OTHER) return k
            return when {
                isVideo -> Kind.VIDEO
                mime == "image/heif" || mime == "image/heic" -> Kind.HEIF
                mime == "image/jpeg" -> Kind.JPEG
                mime.contains("nikon") || mime.contains("raw") -> Kind.RAW
                else -> Kind.OTHER
            }
        }
    val ext: String get() = name.substringAfterLast('.', "").uppercase()
}

object LocalMedia {
    /** "(RELATIVE_PATH LIKE ? OR …)" for all camera folders, in DCIM and in Download. */
    fun folderSelection(folders: Set<String>): Pair<String, Array<String>> {
        val args = ArrayList<String>()
        for (f in folders.sorted()) {
            args.add("DCIM/$f/%")
            args.add("Download/$f/%")
        }
        val sel = args.joinToString(" OR ", "(", ")") { MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?" }
        return Pair(sel, args.toTypedArray())
    }

    fun query(ctx: Context): List<LocalItem> {
        val out = ArrayList<LocalItem>()
        val proj = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            "duration",
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        val (folderSel, args) = folderSelection(App.instance.settings.folders)
        val sel = folderSel + " AND " +
            MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (" +
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE + "," + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")"
        try {
            ctx.contentResolver.query(
                MediaStore.Files.getContentUri("external"), proj, sel, args,
                MediaStore.MediaColumns.DATE_TAKEN + " DESC, " + MediaStore.MediaColumns.DISPLAY_NAME + " DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val isVideo = c.getInt(9) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val base = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    var taken = c.getLong(4)
                    if (taken <= 0) taken = c.getLong(5) * 1000
                    out.add(
                        LocalItem(
                            id, ContentUris.withAppendedId(base, id), c.getString(1) ?: "?", c.getString(2) ?: "",
                            c.getLong(3), taken, c.getLong(6), c.getInt(7), c.getInt(8), isVideo
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        // Stable order: newest first, RAW right after its JPEG/HEIF twin
        out.sortWith(object : Comparator<LocalItem> {
            override fun compare(a: LocalItem, b: LocalItem): Int {
                if (a.dateTaken != b.dateTaken) return if (a.dateTaken > b.dateTaken) -1 else 1
                return b.name.compareTo(a.name)
            }
        })
        return out
    }
}
