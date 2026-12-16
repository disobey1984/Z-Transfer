package app.ztransfer.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.AbsListView
import java.util.WeakHashMap

/** Android TV and remote-control (D-pad) support. */
object Tv {
    /** True on TVs and other devices without a touchscreen. */
    fun isTv(ctx: Context): Boolean {
        val ui = ctx.getSystemService(UiModeManager::class.java)
        if (ui != null && ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        return !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    /** Yellow ring with a thin dark edge, readable on light and dark backgrounds. */
    private fun ring(ctx: Context, radius: Float): LayerDrawable {
        val outer = GradientDrawable().apply {
            setColor(0)
            cornerRadius = radius
            setStroke(ctx.dp(5f), 0xCC000000.toInt())
        }
        val inner = GradientDrawable().apply {
            setColor(0)
            cornerRadius = radius
            setStroke(ctx.dp(3f), 0xFFFFC400.toInt())
        }
        val l = LayerDrawable(arrayOf(outer, inner))
        val i = ctx.dp(1f)
        l.setLayerInset(1, i, i, i, i)
        return l
    }

    /** Grid selector: the ring around the selected thumbnail while the grid has focus. */
    fun gridSelector(ctx: Context): StateListDrawable {
        val s = StateListDrawable()
        s.addState(intArrayOf(android.R.attr.state_focused), ring(ctx, ctx.dpf(4f)))
        s.addState(intArrayOf(), GradientDrawable().apply { setColor(0) })
        return s
    }

    private val noRing = WeakHashMap<View, Boolean>()

    /** Views that show focus their own way (full-screen photo, root containers). */
    fun noRing(v: View) {
        noRing[v] = true
    }

    /**
     * Draws a focus ring around the focused view of [window] while the remote / a keyboard is used
     * (not in touch mode). Our buttons are plain TextViews without a focused state, so without this
     * you could not see where you are on a TV.
     */
    fun attachFocusRing(window: Window) {
        val decor = window.decorView
        val ctx = decor.context
        var radius = ctx.dpf(14f)
        var drawable = ring(ctx, radius)
        decor.overlay.add(drawable)
        drawable.setBounds(0, 0, 0, 0)
        var target: View? = null
        val loc = IntArray(2)
        val dl = IntArray(2)
        val pad = ctx.dp(3f)

        fun update() {
            val v = target
            if (v == null || decor.isInTouchMode || !v.isShown || !v.hasFocus()) {
                if (!drawable.bounds.isEmpty) {
                    drawable.setBounds(0, 0, 0, 0)
                    decor.invalidate()
                }
                return
            }
            v.getLocationInWindow(loc)
            decor.getLocationInWindow(dl)
            val l = loc[0] - dl[0] - pad
            val t = loc[1] - dl[1] - pad
            val r = loc[0] - dl[0] + (v.width * v.scaleX).toInt() + pad
            val b = loc[1] - dl[1] + (v.height * v.scaleY).toInt() + pad
            val want = minOf((b - t) / 2f, ctx.dpf(22f))
            if (want != radius) {
                radius = want
                decor.overlay.remove(drawable)
                drawable = ring(ctx, radius)
                decor.overlay.add(drawable)
                drawable.setBounds(0, 0, 0, 0)
            }
            val bd = drawable.bounds
            if (bd.left != l || bd.top != t || bd.right != r || bd.bottom != b) {
                drawable.setBounds(l, t, r, b)
                decor.invalidate()
            }
        }

        val vto = decor.viewTreeObserver
        vto.addOnGlobalFocusChangeListener { _, now ->
            target = when {
                now == null || noRing.containsKey(now) || now is AbsListView -> null
                // containers that happen to be focusable: no ring around half the screen
                now.width > decor.width * 0.7f && now.height > decor.height * 0.5f -> null
                else -> now
            }
            update()
        }
        vto.addOnTouchModeChangeListener { update() }
        vto.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                update()
                return true
            }
        })
    }
}
