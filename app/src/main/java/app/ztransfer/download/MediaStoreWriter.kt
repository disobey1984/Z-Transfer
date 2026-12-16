package app.ztransfer.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.camera.CamFile
import app.ztransfer.camera.Kind
import app.ztransfer.ptp.PtpCamera
import app.ztransfer.ptp.StorageWriteException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Writes a download directly into a pending MediaStore entry (DCIM/Nikon Z50II), so no extra copy
 * is needed and an interrupted transfer can continue where it stopped.
 */
class MediaStoreWriter private constructor(
    private val ctx: Context,
    val uri: Uri,
    private val pfd: ParcelFileDescriptor,
    private val channel: FileChannel,
    val resumeOffset: Long,
) : PtpCamera.DownloadTarget {

    override fun write(buf: ByteArray, off: Int, len: Int) {
        try {
            val bb = ByteBuffer.wrap(buf, off, len)
            while (bb.hasRemaining()) channel.write(bb)
        } catch (e: IOException) {
            throw StorageWriteException(e)
        }
    }

    override fun truncate() {
        try {
            channel.truncate(0)
            channel.position(0)
        } catch (e: IOException) {
            throw StorageWriteException(e)
        }
    }

    /** Bytes written so far = offset to resume from. */
    val position: Long
        get() = try {
            channel.position()
        } catch (_: Exception) {
            -1L
        }

    fun finish(dateTaken: Long) {
        try {
            channel.force(false)
        } catch (_: Exception) {
        }
        closeQuietly()
        val v = ContentValues()
        v.put(MediaStore.MediaColumns.IS_PENDING, 0)
        if (dateTaken > 0) v.put(MediaStore.MediaColumns.DATE_TAKEN, dateTaken)
        ctx.contentResolver.update(uri, v, null, null)
    }

    fun closeQuietly() {
        try {
            channel.close()
        } catch (_: Exception) {
        }
        try {
            pfd.close()
        } catch (_: Exception) {
        }
    }

    fun delete() {
        closeQuietly()
        try {
            ctx.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }

    companion object {
        private val KNOWN_MIME = mapOf(
            "JPG" to "image/jpeg", "JPEG" to "image/jpeg",
            "NEF" to "image/x-nikon-nef", "NRW" to "image/x-nikon-nrw", "DNG" to "image/x-adobe-dng",
            "HIF" to "image/heif", "HEIF" to "image/heif", "HEIC" to "image/heic",
            "MOV" to "video/quicktime", "MP4" to "video/mp4", "M4V" to "video/mp4",
        )

        /** Picks name + MIME type so that MediaStore keeps the original file name where possible. */
        fun nameAndMime(original: String): Pair<String, String> {
            val ext = original.substringAfterLast('.', "")
            val extU = ext.uppercase()
            val mime = KNOWN_MIME[extU]
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
                ?: "application/octet-stream"
            val systemMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
            if (systemMime == null && extU == "HIF") {
                // Android doesn't know ".HIF" (Nikon's HEIF extension) and would append ".heif" anyway.
                return Pair(original.dropLast(3) + "HEIF", "image/heif")
            }
            return Pair(original, mime)
        }

        fun collectionFor(kind: Kind, mime: String): Uri = when {
            kind == Kind.VIDEO || mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }

        /**
         * Opens the pending entry for [f] (resuming if one exists) or creates a new one in
         * DCIM/[folder] (Download/[folder] for files that are neither photo nor video).
         */
        fun open(ctx: Context, f: CamFile, folder: String): MediaStoreWriter {
            val cr = ctx.contentResolver
            val index = App.instance.index
            index.pendingUri(f.key)?.let { old ->
                try {
                    val pfd = cr.openFileDescriptor(old, "rw")
                    if (pfd != null) {
                        val size = pfd.statSize
                        val ch = FileOutputStream(pfd.fileDescriptor).channel
                        if (size > 0 && (size <= f.size || f.size == 0xFFFFFFFFL)) {
                            ch.position(size)
                            return MediaStoreWriter(ctx, old, pfd, ch, size)
                        }
                        ch.truncate(0)
                        ch.position(0)
                        return MediaStoreWriter(ctx, old, pfd, ch, 0)
                    }
                } catch (_: Exception) {
                }
                index.clearPending(f.key)
            }
            val (name, mime) = nameAndMime(f.name)
            val v = ContentValues()
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime)
            val coll = collectionFor(f.kind, mime)
            val base = if (coll == MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)) "Download" else "DCIM"
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "$base/$folder")
            v.put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (f.date > 0) v.put(MediaStore.MediaColumns.DATE_TAKEN, f.date)
            val uri = cr.insert(coll, v) ?: throw StorageWriteException(IOException(ctx.getString(R.string.err_create_file)))
            val pfd = cr.openFileDescriptor(uri, "rw") ?: throw StorageWriteException(IOException(ctx.getString(R.string.err_create_file)))
            index.setPending(f.key, uri)
            val ch = FileOutputStream(pfd.fileDescriptor).channel
            ch.truncate(0)
            ch.position(0)
            return MediaStoreWriter(ctx, uri, pfd, ch, 0)
        }
    }
}
