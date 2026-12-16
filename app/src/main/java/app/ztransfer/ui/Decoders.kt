package app.ztransfer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import app.ztransfer.R
import app.ztransfer.camera.Kind
import app.ztransfer.local.LocalItem
import app.ztransfer.media.TiffPreview
import java.io.FileInputStream

/** Decodes a region of the full-resolution image for deep zoom (100 % view). */
class RegionSource(private val decoder: BitmapRegionDecoder, private val rotation: Int) {
    val rawW = decoder.width
    val rawH = decoder.height
    val orientedW: Int get() = if (rotation == 90 || rotation == 270) rawH else rawW
    val orientedH: Int get() = if (rotation == 90 || rotation == 270) rawW else rawH

    /** [r] is in oriented full-resolution coordinates. */
    fun decode(r: Rect, sample: Int): Bitmap? {
        val raw = when (rotation) {
            90 -> Rect(r.top, rawH - r.right, r.bottom, rawH - r.left)
            180 -> Rect(rawW - r.right, rawH - r.bottom, rawW - r.left, rawH - r.top)
            270 -> Rect(rawW - r.bottom, r.left, rawW - r.top, r.right)
            else -> Rect(r)
        }
        if (!raw.intersect(0, 0, rawW, rawH) || raw.isEmpty) return null
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        val bmp = try {
            synchronized(decoder) { if (decoder.isRecycled) null else decoder.decodeRegion(raw, opts) }
        } catch (e: Throwable) {
            null
        } ?: return null
        if (rotation == 0) return bmp
        val m = Matrix()
        m.postRotate(rotation.toFloat())
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (rotated !== bmp) bmp.recycle()
        return rotated
    }

    fun recycle() {
        synchronized(decoder) { decoder.recycle() }
    }
}

class FullImage(val bitmap: Bitmap, val fullW: Int, val fullH: Int, val region: RegionSource?, val note: String?)

object Decoders {
    /** Marker note: decoded fine, nothing to tell the user. */
    const val NOTE_HEIF_OK = "heif-ok"


    private fun sampleFor(w: Int, h: Int, maxEdge: Int): Int {
        var s = 1
        while (maxOf(w, h) / (s * 2) >= maxEdge) s *= 2
        return s
    }

    private fun rotate(b: Bitmap, deg: Int): Bitmap {
        if (deg == 0) return b
        val m = Matrix()
        m.postRotate(deg.toFloat())
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        if (r !== b) b.recycle()
        return r
    }

    class NefPreview(val bytes: ByteArray, val width: Int, val height: Int, val rotation: Int)

    fun nefPreview(ctx: Context, uri: Uri, minEdge: Int): NefPreview? {
        return try {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    val res = TiffPreview.scan(ch) ?: return null
                    val p = (if (minEdge > 0) res.forThumbnail(minEdge) else res.best) ?: return null
                    NefPreview(TiffPreview.readPreview(ch, p), p.width, p.height, TiffPreview.rotationFor(res.orientation))
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Grid thumbnail for a downloaded file. */
    fun localThumb(ctx: Context, item: LocalItem, size: Int): Bitmap? {
        if (item.kind == Kind.RAW) {
            val p = nefPreview(ctx, item.uri, size)
            if (p != null) {
                val o = BitmapFactory.Options()
                o.inSampleSize = sampleFor(p.width, p.height, size)
                val b = BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size, o)
                if (b != null) return rotate(b, p.rotation)
            }
        }
        try {
            return ctx.contentResolver.loadThumbnail(item.uri, Size(size, size), null)
        } catch (_: Exception) {
        }
        if (item.isVideo) return videoFrame(ctx, item.uri, size)
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, item.uri)) { dec, info, _ ->
                dec.setTargetSampleSize(sampleFor(info.size.width, info.size.height, size))
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: Throwable) {
            exifThumb(ctx, item.uri)
        }
    }

    private fun exifThumb(ctx: Context, uri: Uri): Bitmap? = try {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            ExifInterface(pfd.fileDescriptor).thumbnailBitmap
        }
    } catch (_: Throwable) {
        null
    }

    fun videoFrame(ctx: Context, uri: Uri, size: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            r.getScaledFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
                ?: r.getFrameAtTime(0)
        } catch (_: Throwable) {
            null
        } finally {
            try {
                r.release()
            } catch (_: Throwable) {
            }
        }
    }

    /** Image for the full-screen viewer: a screen-sized base bitmap plus a region decoder for detail. */
    fun full(ctx: Context, item: LocalItem, maxEdge: Int): FullImage? {
        if (item.isVideo) {
            val b = videoFrame(ctx, item.uri, maxEdge) ?: return null
            return FullImage(b, b.width, b.height, null, null)
        }
        if (item.kind == Kind.RAW) {
            val p = nefPreview(ctx, item.uri, 0)
            if (p != null) {
                val o = BitmapFactory.Options()
                o.inSampleSize = sampleFor(p.width, p.height, maxEdge)
                val b = BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size, o)
                if (b != null) {
                    val region = try {
                        @Suppress("DEPRECATION")
                        RegionSource(BitmapRegionDecoder.newInstance(p.bytes, 0, p.bytes.size, false)!!, p.rotation)
                    } catch (_: Throwable) {
                        null
                    }
                    val rot = p.rotation == 90 || p.rotation == 270
                    return FullImage(
                        rotate(b, p.rotation), if (rot) p.height else p.width, if (rot) p.width else p.height, region,
                        ctx.getString(R.string.raw_preview_note, p.width, p.height)
                    )
                }
            }
            // fall through: maybe Android can decode it itself
        }
        var fullW = 0
        var fullH = 0
        val bmp: Bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, item.uri)) { dec, info, _ ->
                fullW = info.size.width
                fullH = info.size.height
                dec.setTargetSampleSize(sampleFor(fullW, fullH, maxEdge))
            }
        } catch (e: Throwable) {
            val t = exifThumb(ctx, item.uri) ?: return null
            val note = ctx.getString(if (item.kind == Kind.HEIF) R.string.heif_not_supported else R.string.preview_only)
            return FullImage(t, t.width, t.height, null, note)
        }
        var region: RegionSource? = null
        try {
            ctx.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
                val rot = try {
                    TiffPreview.rotationFor(ExifInterface(pfd.fileDescriptor).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1))
                } catch (_: Throwable) {
                    0
                }
                @Suppress("DEPRECATION")
                val dec = BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false)
                if (dec != null) {
                    val rs = RegionSource(dec, rot)
                    // Only use it if its geometry matches what ImageDecoder produced
                    if (rs.orientedW == fullW && rs.orientedH == fullH) region = rs else rs.recycle()
                }
            }
        } catch (_: Throwable) {
        }
        if (fullW <= 0 || fullH <= 0) {
            fullW = bmp.width; fullH = bmp.height
        }
        val note = if (item.kind == Kind.HEIF) NOTE_HEIF_OK else null
        return FullImage(bmp, fullW, fullH, region, note)
    }
}
