package app.ztransfer.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import app.ztransfer.App
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Zoomable image view. Coordinates are in "image space" = the full-resolution, correctly oriented
 * picture. A screen-sized base bitmap is always drawn; when zooming in further, the visible part
 * is decoded again at full resolution (RegionSource) and drawn on top.
 */
class PhotoView(ctx: Context) : View(ctx) {
    var onSwipe: ((Int) -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var zoomEnabled = true

    private var base: Bitmap? = null
    private var fullW = 1
    private var fullH = 1
    private var region: RegionSource? = null
    private var tile: Bitmap? = null
    private val tileRect = RectF()
    private var tileKey = ""

    private var scale = 1f
    private var tx = 0f
    private var ty = 0f
    private var fitScale = 1f
    private var dragX = 0f
    private var animator: ValueAnimator? = null
    private var imageToken = 0

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()
    private val tileExec = Executors.newSingleThreadExecutor()

    val isZoomed: Boolean get() = scale > fitScale * 1.02f

    @Volatile
    private var released = false

    fun setImage(bmp: Bitmap?, w: Int, h: Int, reg: RegionSource?, keepTransform: Boolean = false) {
        if (released) {
            reg?.recycle()
            return
        }
        val sameGeometry = keepTransform && w == fullW && h == fullH
        region?.let { old -> if (old !== reg) tileExec.execute { old.recycle() } }
        region = reg
        tile = null
        tileKey = ""
        base = bmp
        imageToken++
        fullW = maxOf(1, w)
        fullH = maxOf(1, h)
        if (!sameGeometry) resetToFit()
        invalidate()
        scheduleTile()
    }

    fun clear() {
        setImage(null, 1, 1, null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetToFit()
        scheduleTile()
    }

    private fun computeFit() {
        if (width == 0 || height == 0) return
        fitScale = minOf(width.toFloat() / fullW, height.toFloat() / fullH)
    }

    private fun resetToFit() {
        animator?.cancel()
        computeFit()
        scale = fitScale
        dragX = 0f
        clamp()
    }

    private val maxScale: Float get() = maxOf(fitScale * 4f, 2.5f)

    private fun clamp() {
        val iw = fullW * scale
        val ih = fullH * scale
        tx = if (iw <= width) (width - iw) / 2f else tx.coerceIn(width - iw, 0f)
        ty = if (ih <= height) (height - ih) / 2f else ty.coerceIn(height - ih, 0f)
    }

    override fun onDraw(c: Canvas) {
        val b = base ?: return
        if (b.isRecycled) return
        c.save()
        c.translate(tx + dragX, ty)
        c.scale(scale, scale)
        dst.set(0f, 0f, fullW.toFloat(), fullH.toFloat())
        c.drawBitmap(b, null, dst, paint)
        val t = tile
        if (t != null && !t.isRecycled) c.drawBitmap(t, null, tileRect, paint)
        c.restore()
    }

    // ---------------- gestures ----------------

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (!zoomEnabled || base == null) return false
            zoomAround(scale * d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            animator?.cancel()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!zoomEnabled || base == null) return false
            if (isZoomed) animateTo(fitScale, e.x, e.y)
            else animateTo(maxOf(fitScale * 2.5f, minOf(1f, maxScale)), e.x, e.y)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaleDetector.isInProgress) return false
            if (isZoomed) {
                tx -= dx
                ty -= dy
                clamp()
            } else {
                dragX -= dx
            }
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (!isZoomed && abs(vx) > 1200 && abs(vx) > abs(vy) * 1.3f) {
                swipe(if (vx < 0) 1 else -1)
                return true
            }
            return false
        }
    })

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestures.onTouchEvent(ev)
        val act = ev.actionMasked
        if (act == MotionEvent.ACTION_DOWN) swipedThisGesture = false
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            // A fling has already switched the picture for this gesture: do not switch a second time
            // because the finger also travelled far (that skipped a picture on fast swipes).
            if (dragX != 0f && !swipedThisGesture) {
                if (abs(dragX) > width * 0.22f) swipe(if (dragX < 0) 1 else -1) else animateDragBack()
            }
            scheduleTile()
        }
        return true
    }

    /** True once this touch gesture has switched the picture (exactly one switch per swipe). */
    private var swipedThisGesture = false

    private fun swipe(dir: Int) {
        if (swipedThisGesture) return
        swipedThisGesture = true
        val cb = onSwipe
        if (cb == null) {
            animateDragBack(); return
        }
        cb(dir)
    }

    // ---------------- remote control ----------------

    /** OK on the remote: zoom into the middle / back to fit. */
    fun toggleZoomCenter() {
        if (!zoomEnabled || base == null || width == 0) return
        if (isZoomed) animateTo(fitScale, width / 2f, height / 2f)
        else animateTo(maxOf(fitScale * 2.5f, minOf(1f, maxScale)), width / 2f, height / 2f)
    }

    fun resetZoom() {
        if (isZoomed) animateTo(fitScale, width / 2f, height / 2f)
    }

    /** Arrow keys while zoomed: move the visible part by a fraction of the screen (-1..1). */
    fun panStep(fx: Float, fy: Float) {
        if (!isZoomed) return
        animator?.cancel()
        tx -= fx * width * 0.2f
        ty -= fy * height * 0.2f
        clamp()
        invalidate()
        scheduleTile()
    }

    /** Called by the activity when there is no next/previous item. */
    fun animateDragBack() {
        val start = dragX
        if (start == 0f) return
        val va = ValueAnimator.ofFloat(1f, 0f)
        va.duration = 180
        va.addUpdateListener {
            dragX = start * (it.animatedValue as Float)
            invalidate()
        }
        va.start()
    }

    fun resetDrag() {
        dragX = 0f
        invalidate()
    }

    private fun zoomAround(newScaleRaw: Float, fx: Float, fy: Float) {
        val ns = newScaleRaw.coerceIn(fitScale, maxScale)
        val f = ns / scale
        tx = fx - (fx - tx) * f
        ty = fy - (fy - ty) * f
        scale = ns
        dragX = 0f
        clamp()
        invalidate()
    }

    private fun animateTo(target: Float, fx: Float, fy: Float) {
        animator?.cancel()
        val s0 = scale
        val va = ValueAnimator.ofFloat(0f, 1f)
        va.duration = 220
        va.interpolator = DecelerateInterpolator()
        // keep the image point under the finger fixed
        val ix = (fx - tx) / scale
        val iy = (fy - ty) / scale
        va.addUpdateListener {
            val t = it.animatedValue as Float
            val s = s0 + (target - s0) * t
            scale = s
            tx = fx - ix * s
            ty = fy - iy * s
            clamp()
            invalidate()
        }
        va.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                scheduleTile()
            }
        })
        animator = va
        va.start()
    }

    // ---------------- full-resolution tiles ----------------

    private val tileRunnable = Runnable { requestTile() }

    private fun scheduleTile() {
        removeCallbacks(tileRunnable)
        postDelayed(tileRunnable, 160)
    }

    private fun requestTile() {
        if (released) return
        val reg = region ?: return
        val b = base ?: return
        if (width == 0 || height == 0) return
        val baseDensity = b.width.toFloat() / fullW
        if (scale <= baseDensity * 1.15f) {
            if (tile != null) {
                tile = null; tileKey = ""; invalidate()
            }
            return
        }
        val left = ((-tx) / scale).toInt().coerceAtLeast(0)
        val top = ((-ty) / scale).toInt().coerceAtLeast(0)
        val right = ((width - tx) / scale).toInt().coerceAtMost(fullW)
        val bottom = ((height - ty) / scale).toInt().coerceAtMost(fullH)
        if (right <= left || bottom <= top) return
        var sample = 1
        while (sample * 2 <= 1f / scale) sample *= 2
        val key = "$left,$top,$right,$bottom@$sample"
        if (key == tileKey) return
        tileKey = key
        val token = imageToken
        val r = Rect(left, top, right, bottom)
        tileExec.execute {
            if (token != imageToken || key != tileKey) return@execute
            val bmp = reg.decode(r, sample)
            App.main.post {
                if (token == imageToken && key == tileKey && bmp != null) {
                    tile = bmp
                    tileRect.set(r)
                    invalidate()
                }
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        removeCallbacks(tileRunnable)
        region?.let { r -> tileExec.execute { r.recycle() } }
        region = null
        tileExec.shutdown()
    }
}
