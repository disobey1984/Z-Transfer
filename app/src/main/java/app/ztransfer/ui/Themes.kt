package app.ztransfer.ui

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.InsetDrawable
import app.ztransfer.Settings

/** Light/dark choice and the pure-black look for dialogs. */
object Themes {
    /**
     * Configuration override for the chosen light/dark mode, or null to follow the system.
     * Activities pass it to applyOverrideConfiguration() in attachBaseContext().
     */
    fun override(base: Context): Configuration? {
        val mode = base.getSharedPreferences(Settings.PREFS, Context.MODE_PRIVATE).getInt(Settings.KEY_THEME, 0)
        if (mode != 1 && mode != 2) return null
        val c = Configuration()
        c.uiMode = if (mode == 2) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        return c
    }

    /** Black, outlined dialog background in pure-black mode (call before show()). */
    fun style(d: Dialog, pal: Palette) {
        if (!pal.black) return
        val ctx = d.context
        val bg = rounded(pal.card, ctx.dpf(24f), maxOf(1, ctx.dp(1f)), pal.border)
        d.window?.setBackgroundDrawable(InsetDrawable(bg, ctx.dp(16f)))
    }
}
