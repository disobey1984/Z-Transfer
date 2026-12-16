package app.ztransfer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/** Square grid cell: center-cropped thumbnail plus badges, selection and progress overlays. */
class ThumbCell(ctx: Context, private val pal: Palette) : View(ctx) {
    @Volatile
    var boundKey: String? = null

    var bitmap: Bitmap? = null
        set(v) {
            field = v; invalidate()
        }
    var badge: String? = null
    var badgeColor = 0xCC000000.toInt()
    var bottomText: String? = null
    var selectedState = false
    var downloaded = false
    var queued = false
    var progress = -1f
    var errorMark = false

    private val bgPaint = Paint().apply { color = if (pal.night) 0xFF26272B.toInt() else 0xFFDADADF.toInt() }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = ctx.dpf(10.5f); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint().apply { color = 0x66000000 }
    private val selBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dpf(3f); color = pal.accent }
    private val circleFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val circleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dpf(1.6f); color = 0xFFFFFFFF.toInt() }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dpf(2.2f); color = 0xFFFFFFFF.toInt(); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val progBg = Paint().apply { color = 0x99000000.toInt() }
    private val progFg = Paint().apply { color = pal.accent }
    private val src = Rect()
    private val dst = RectF()
    private val tmp = RectF()
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, bgPaint)
        val b = bitmap
        if (b != null && !b.isRecycled) {
            val bw = b.width
            val bh = b.height
            val scale = maxOf(w / bw, h / bh)
            val sw = (w / scale).toInt()
            val sh = (h / scale).toInt()
            val sx = (bw - sw) / 2
            val sy = (bh - sh) / 2
            src.set(sx, sy, sx + sw, sy + sh)
            dst.set(0f, 0f, w, h)
            c.drawBitmap(b, src, dst, bmpPaint)
        }
        val pad = context.dpf(5f)
        // type badge (top-left)
        badge?.let { t ->
            val tw = badgeText.measureText(t)
            tmp.set(pad, pad, pad + tw + context.dpf(10f), pad + context.dpf(18f))
            badgeBg.color = badgeColor
            c.drawRoundRect(tmp, context.dpf(5f), context.dpf(5f), badgeBg)
            c.drawText(t, tmp.left + context.dpf(5f), tmp.bottom - context.dpf(5f), badgeText)
        }
        // bottom-right text (video duration / size)
        bottomText?.let { t ->
            val tw = badgeText.measureText(t)
            tmp.set(w - pad - tw - context.dpf(10f), h - pad - context.dpf(18f), w - pad, h - pad)
            badgeBg.color = 0xAA000000.toInt()
            c.drawRoundRect(tmp, context.dpf(5f), context.dpf(5f), badgeBg)
            c.drawText(t, tmp.left + context.dpf(5f), tmp.bottom - context.dpf(5f), badgeText)
        }
        val r = context.dpf(10f)
        val cx = w - pad - r
        val cy = pad + r
        if (selectedState) {
            c.drawRect(0f, 0f, w, h, shade)
            c.drawRect(selBorder.strokeWidth / 2, selBorder.strokeWidth / 2, w - selBorder.strokeWidth / 2, h - selBorder.strokeWidth / 2, selBorder)
            circleFill.color = pal.accent
            c.drawCircle(cx, cy, r, circleFill)
            drawCheck(c, cx, cy, r, 0xFF17171B.toInt())
        } else if (downloaded) {
            circleFill.color = pal.ok
            c.drawCircle(cx, cy, r, circleFill)
            drawCheck(c, cx, cy, r, 0xFFFFFFFF.toInt())
        } else if (errorMark) {
            circleFill.color = pal.danger
            c.drawCircle(cx, cy, r, circleFill)
            checkPaint.color = 0xFFFFFFFF.toInt()
            c.drawLine(cx, cy - r * 0.5f, cx, cy + r * 0.15f, checkPaint)
            c.drawPoint(cx, cy + r * 0.5f, checkPaint)
        } else if (queued) {
            circleFill.color = 0x99000000.toInt()
            c.drawCircle(cx, cy, r, circleFill)
            c.drawCircle(cx, cy, r, circleStroke)
        }
        if (progress >= 0f) {
            val ph = context.dpf(4f)
            c.drawRect(0f, h - ph, w, h, progBg)
            c.drawRect(0f, h - ph, w * progress.coerceIn(0f, 1f), h, progFg)
        }
    }

    private fun drawCheck(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        checkPaint.color = color
        path.reset()
        path.moveTo(cx - r * 0.45f, cy + r * 0.02f)
        path.lineTo(cx - r * 0.1f, cy + r * 0.38f)
        path.lineTo(cx + r * 0.48f, cy - r * 0.35f)
        c.drawPath(path, checkPaint)
    }
}
