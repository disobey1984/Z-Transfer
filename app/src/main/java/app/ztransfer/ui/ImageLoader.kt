package app.ztransfer.ui

import android.graphics.Bitmap
import android.util.LruCache
import app.ztransfer.App
import app.ztransfer.camera.CamFile
import app.ztransfer.local.LocalItem
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Newest request first, so the cells currently on screen load before ones scrolled past. */
private class LifoQueue : LinkedBlockingDeque<Runnable>() {
    override fun offer(e: Runnable): Boolean = offerFirst(e)
    override fun add(e: Runnable): Boolean {
        addFirst(e); return true
    }
}

class ImageLoader(private val app: App) {
    private val cache = object : LruCache<String, Bitmap>(((Runtime.getRuntime().maxMemory() / 1024) / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount / 1024
    }
    private val localPool = ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, LifoQueue())
    private val camPool = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LifoQueue())

    init {
        localPool.allowCoreThreadTimeOut(true)
        camPool.allowCoreThreadTimeOut(true)
    }

    fun cached(key: String): Bitmap? = cache.get(key)

    fun put(key: String, b: Bitmap) {
        cache.put(key, b)
    }

    fun clearCamera() {
        for (k in cache.snapshot().keys) if (k.startsWith("cam:")) cache.remove(k)
    }

    fun bindLocal(cell: ThumbCell, item: LocalItem) {
        val key = localKey(item)
        bind(cell, key, localPool) { Decoders.localThumb(app, item, THUMB) }
    }

    fun bindCamera(cell: ThumbCell, f: CamFile) {
        val key = "cam:" + f.key
        bind(cell, key, camPool) { app.camera.loadThumb(f) }
    }

    fun localKey(item: LocalItem) = "loc:" + item.id + ":" + item.size

    private fun bind(cell: ThumbCell, key: String, pool: ThreadPoolExecutor, loader: () -> Bitmap?) {
        if (cell.boundKey == key && cell.bitmap != null) return
        cell.boundKey = key
        val hit = cache.get(key)
        if (hit != null) {
            cell.bitmap = hit
            return
        }
        cell.bitmap = null
        pool.execute {
            if (cell.boundKey != key) return@execute
            var b = cache.get(key)
            if (b == null) {
                b = try {
                    loader()
                } catch (_: Throwable) {
                    null
                }
                if (b != null) cache.put(key, b)
            }
            val result = b
            App.main.post {
                if (cell.boundKey == key) cell.bitmap = result
            }
        }
    }

    companion object {
        const val THUMB = 360
    }
}
