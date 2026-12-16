package app.ztransfer.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import app.ztransfer.App
import app.ztransfer.R
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Numbers, sizes and dates in the user's language. */
object Fmt {
    private val loc: Locale get() = Locale.getDefault()

    fun bytes(b: Long): String = when {
        b < 0 -> "?"
        b < 1024 -> "$b B"
        b < 1024L * 1024 -> String.format(loc, "%.0f KB", b / 1024.0)
        b < 1024L * 1024 * 1024 -> String.format(loc, "%.1f MB", b / (1024.0 * 1024))
        else -> String.format(loc, "%.2f GB", b / (1024.0 * 1024 * 1024))
    }

    fun speed(bps: Double): String = String.format(loc, "%.1f MB/s", bps / (1024.0 * 1024))

    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(loc, "%d:%02d:%02d", h, m, sec) else String.format(loc, "%d:%02d", m, sec)
    }

    fun date(ms: Long): String =
        if (ms <= 0) "" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, loc).format(Date(ms))

    fun eta(ctx: Context, bytesLeft: Long, bps: Double): String {
        if (bps <= 1) return ""
        val s = (bytesLeft / bps).toLong()
        return if (s < 60) ctx.getString(R.string.eta_seconds, s.toInt()) else ctx.getString(R.string.eta_minutes, (s / 60).toInt())
    }
}

/**
 * Colors for light, dark and pure-black mode. In pure black (OLED) every surface is black and
 * cards, fields and buttons get a thin outline instead of a gray fill.
 */
class Palette(ctx: Context) {
    val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val black = night && App.instance.settings.trueBlack
    val bg = when {
        black -> 0xFF000000.toInt()
        night -> 0xFF111214.toInt()
        else -> 0xFFF3F3F6.toInt()
    }
    val card = when {
        black -> 0xFF000000.toInt()
        night -> 0xFF1D1E22.toInt()
        else -> 0xFFFFFFFF.toInt()
    }
    val text = if (night) 0xFFEDEDF0.toInt() else 0xFF17171B.toInt()
    val text2 = if (night) 0xFFA3A3AD.toInt() else 0xFF5D5D66.toInt()
    val chip = when {
        black -> 0xFF000000.toInt()
        night -> 0xFF2A2B30.toInt()
        else -> 0xFFE6E6EC.toInt()
    }
    /** Outline of cards and buttons in pure black mode (0 = none). */
    val border = if (black) 0xFF3A3A3F.toInt() else 0
    val accent = 0xFFFFC400.toInt()
    val onAccent = 0xFF17171B.toInt()
    val danger = 0xFFE5484D.toInt()
    val ok = 0xFF2FA36B.toInt()
    val line = if (black) 0xFF2C2C30.toInt() else if (night) 0x22FFFFFF else 0x18000000
}

/** Background for cards and bars (outlined in pure black mode). */
fun Context.cardBg(pal: Palette, radius: Float): GradientDrawable =
    rounded(pal.card, dpf(radius), if (pal.border != 0) maxOf(1, dp(1f)) else 0, pal.border)

/** Background for fields and segmented controls (outlined in pure black mode). */
fun Context.chipBg(pal: Palette, radius: Float): GradientDrawable =
    rounded(pal.chip, dpf(radius), if (pal.border != 0) maxOf(1, dp(1f)) else 0, pal.border)

fun Context.dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()
fun Context.dpf(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable {
    val d = GradientDrawable()
    d.setColor(color)
    d.cornerRadius = radius
    if (stroke > 0) d.setStroke(stroke, strokeColor)
    return d
}

fun rippleBg(color: Int, radius: Float, rippleColor: Int = 0x33808080, stroke: Int = 0, strokeColor: Int = 0): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), rounded(color, radius, stroke, strokeColor), rounded(0xFFFFFFFF.toInt(), radius))

/** Ripple background of a secondary (non-accent) button or chip. */
fun Context.chipRipple(pal: Palette, radius: Float): RippleDrawable =
    rippleBg(pal.chip, dpf(radius), stroke = if (pal.border != 0) maxOf(1, dp(1f)) else 0, strokeColor = pal.border)

fun Context.label(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView {
    val t = TextView(this)
    t.text = text
    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    t.setTextColor(color)
    if (bold) t.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    return t
}

fun Context.pillButton(text: String, pal: Palette, primary: Boolean, onClick: () -> Unit): TextView {
    val t = label(text, 15f, if (primary) pal.onAccent else pal.text, bold = true)
    t.gravity = Gravity.CENTER
    t.setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
    t.minHeight = dp(42f)
    t.background = if (primary) rippleBg(pal.accent, dpf(21f)) else chipRipple(pal, 21f)
    t.isClickable = true
    t.setOnClickListener { onClick() }
    return t
}

fun Context.chip(text: String, pal: Palette, onClick: () -> Unit): TextView {
    val t = label(text, 14f, pal.text)
    t.gravity = Gravity.CENTER
    t.setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
    t.isClickable = true
    t.setOnClickListener { onClick() }
    return t
}

fun TextView.setChipSelected(sel: Boolean, pal: Palette) {
    val ctx = context
    background = if (sel) rippleBg(pal.accent, ctx.dpf(16f)) else ctx.chipRipple(pal, 16f)
    setTextColor(if (sel) pal.onAccent else pal.text)
    typeface = Typeface.create(Typeface.DEFAULT, if (sel) Typeface.BOLD else Typeface.NORMAL)
}

fun Context.vbox(): LinearLayout {
    val l = LinearLayout(this)
    l.orientation = LinearLayout.VERTICAL
    return l
}

fun Context.hbox(): LinearLayout {
    val l = LinearLayout(this)
    l.orientation = LinearLayout.HORIZONTAL
    l.gravity = Gravity.CENTER_VERTICAL
    return l
}

fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight)

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun View.margins(l: Int, t: Int, r: Int, b: Int): View {
    val p = layoutParams
    if (p is ViewGroup.MarginLayoutParams) p.setMargins(l, t, r, b)
    return this
}
