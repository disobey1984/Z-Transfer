package app.ztransfer.ui

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.ztransfer.R
import kotlin.math.abs

/** Wraps its children into rows (used for filter chips). */
class FlowLayout(ctx: Context) : ViewGroup(ctx) {
    var hGap = ctx.dp(8f)
    var vGap = ctx.dp(8f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val total = MeasureSpec.getSize(widthMeasureSpec)
        val maxW = (total - paddingLeft - paddingRight).coerceAtLeast(0)
        var x = 0
        var y = 0
        var rowH = 0
        val childW = MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST)
        val childH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            c.measure(childW, childH)
            if (x > 0 && x + c.measuredWidth > maxW) {
                x = 0; y += rowH + vGap; rowH = 0
            }
            x += c.measuredWidth + hGap
            rowH = maxOf(rowH, c.measuredHeight)
        }
        setMeasuredDimension(total, y + rowH + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) {
                x = 0; y += rowH + vGap; rowH = 0
            }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + hGap
            rowH = maxOf(rowH, c.measuredHeight)
        }
    }
}

/**
 * Filter sidebar that slides in from the right over the content.
 * Close with ✕, a tap on the dimmed area, the back button or a swipe to the right.
 */
class SidePanel(private val a: Activity, private val pal: Palette) : FrameLayout(a) {
    private val scrim = View(a)
    private val panel = LinearLayout(a)
    private val title = a.label("", 19f, pal.text, bold = true)
    private val scroll = ScrollView(a)
    private val body = FrameLayout(a)
    private val applyBtn: TextView
    var onReset: (() -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    var isOpen = false
        private set
    private var focusBefore: View? = null
    private val closeBtn: TextView

    private val slop = ViewConfiguration.get(a).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    init {
        visibility = View.GONE
        scrim.setBackgroundColor(0x99000000.toInt())
        scrim.alpha = 0f
        scrim.setOnClickListener { close() }
        scrim.isFocusable = false
        addView(scrim, LayoutParams(MATCH, MATCH))

        panel.orientation = LinearLayout.VERTICAL
        panel.background = a.cardBg(pal, 0f)
        panel.elevation = a.dpf(16f)
        panel.isClickable = true
        panel.isFocusable = false

        val header = a.hbox()
        header.setPadding(a.dp(20f), a.dp(14f), a.dp(8f), a.dp(10f))
        header.addView(title, lp(0, WRAP, 1f))
        val reset = a.label(a.getString(R.string.reset), 14f, pal.text2, bold = true)
        reset.setPadding(a.dp(10f), a.dp(10f), a.dp(10f), a.dp(10f))
        reset.background = rippleBg(0x00000000, a.dpf(16f))
        reset.setOnClickListener { onReset?.invoke() }
        header.addView(reset, lp(WRAP, WRAP))
        val close = a.label("✕", 20f, pal.text)
        close.gravity = Gravity.CENTER
        close.background = rippleBg(0x00000000, a.dpf(20f))
        close.setOnClickListener { close() }
        closeBtn = close
        header.addView(close, lp(a.dp(44f), a.dp(44f)))
        panel.addView(header, lp(MATCH, WRAP))
        val line = View(a)
        line.setBackgroundColor(pal.line)
        panel.addView(line, lp(MATCH, maxOf(1, a.dp(1f))))

        scroll.addView(body, ViewGroup.LayoutParams(MATCH, WRAP))
        scroll.isVerticalScrollBarEnabled = true
        panel.addView(scroll, lp(MATCH, 0, 1f))

        val footer = a.vbox()
        footer.setPadding(a.dp(16f), a.dp(10f), a.dp(16f), a.dp(14f))
        applyBtn = a.pillButton(a.getString(R.string.show), pal, true) { close() }
        footer.addView(applyBtn, lp(MATCH, WRAP))
        panel.addView(footer, lp(MATCH, WRAP))

        addView(panel, LayoutParams(panelWidth(a.resources.displayMetrics.widthPixels), MATCH, Gravity.END))
    }

    private fun panelWidth(screenW: Int) = minOf(a.dp(400f), (screenW * 0.88f).toInt())

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val lpP = panel.layoutParams
        val want = panelWidth(w)
        if (lpP.width != want) {
            lpP.width = want
            panel.layoutParams = lpP
        }
    }

    fun open(titleText: String, content: View) {
        title.text = titleText
        body.removeAllViews()
        body.addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
        scroll.scrollTo(0, 0)
        if (isOpen) return
        isOpen = true
        visibility = View.VISIBLE
        val w = panel.layoutParams.width.toFloat()
        panel.translationX = w
        scrim.alpha = 0f
        panel.animate().translationX(0f).setDuration(220).start()
        scrim.animate().alpha(1f).setDuration(220).start()
        // remote control: move the focus into the panel
        if (!isInTouchMode) {
            focusBefore = a.currentFocus
            post { if (!body.requestFocus(View.FOCUS_DOWN)) closeBtn.requestFocus() }
        }
    }

    /** While open, D-pad focus stays inside the panel. */
    override fun focusSearch(focused: View?, direction: Int): View? {
        val next = super.focusSearch(focused, direction)
        if (isOpen && (next == null || !isInside(next))) return focused
        return next
    }

    private fun isInside(v: View): Boolean {
        var p: Any? = v
        while (p is View) {
            if (p === panel) return true
            p = p.parent
        }
        return false
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        hideKeyboard()
        focusBefore?.let { if (it.isShown) it.requestFocus() }
        focusBefore = null
        val w = panel.width.toFloat().takeIf { it > 0 } ?: panel.layoutParams.width.toFloat()
        scrim.animate().alpha(0f).setDuration(200).start()
        panel.animate().translationX(w).setDuration(200).withEndAction {
            if (!isOpen) {
                visibility = View.GONE
                body.removeAllViews()
            }
        }.start()
        onClosed?.invoke()
    }

    fun setResultText(s: String) {
        applyBtn.text = s
    }

    private fun hideKeyboard() {
        try {
            val imm = a.getSystemService(InputMethodManager::class.java)
            imm.hideSoftInputFromWindow(windowToken, 0)
        } catch (_: Exception) {
        }
    }

    // ---- swipe right to close ----

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!dragging && dx > slop * 2 && dx > abs(dy) * 1.5f && downX >= panel.left) {
                    dragging = true
                    return true
                }
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(ev)
        val w = panel.width.toFloat().coerceAtLeast(1f)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = (ev.x - downX).coerceAtLeast(0f)
                panel.translationX = dx
                scrim.alpha = 1f - (dx / w).coerceIn(0f, 1f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                if (panel.translationX > w / 3) close()
                else {
                    panel.animate().translationX(0f).setDuration(150).start()
                    scrim.animate().alpha(1f).setDuration(150).start()
                }
            }
        }
        return true
    }
}
