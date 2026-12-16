package app.ztransfer.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.LocaleManager
import android.content.DialogInterface
import android.os.Build
import android.os.LocaleList
import android.text.Html
import android.text.InputType
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.camera.PairingRequest
import app.ztransfer.camera.RoutePolicy
import java.util.Locale

object Dialogs {

    /** App languages: language tag ("" = system) and the language's own name. */
    val LANGUAGES = listOf(
        "en" to "English", "de" to "Deutsch", "fr" to "Français", "es" to "Español", "it" to "Italiano",
        "pt" to "Português", "nl" to "Nederlands", "pl" to "Polski", "ja" to "日本語", "zh-CN" to "简体中文", "ko" to "한국어",
    )

    private fun show(d: AlertDialog, pal: Palette): AlertDialog {
        Themes.style(d, pal)
        d.show()
        d.window?.let { Tv.attachFocusRing(it) }
        return d
    }

    fun pairing(a: Activity, req: PairingRequest) {
        if (req.answered) return
        val pal = Palette(a)
        val box = a.vbox()
        box.setPadding(a.dp(24f), a.dp(8f), a.dp(24f), 0)
        box.addView(a.label(a.getString(R.string.pair_message), 15f, pal.text))
        val input = EditText(a)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.textSize = 28f
        input.gravity = Gravity.CENTER
        input.letterSpacing = 0.3f
        input.setTextColor(pal.text)
        input.hint = "• ".repeat(req.code.length).trim()
        box.addView(input, lp(MATCH, WRAP).apply { topMargin = a.dp(12f) })
        val err = a.label("", 13f, pal.danger)
        box.addView(err)
        val hint = a.label(a.getString(R.string.pair_then_ok), 13f, pal.text2)
        hint.setPadding(0, a.dp(8f), 0, 0)
        box.addView(hint)
        val d = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.pair_title))
            .setView(box)
            .setCancelable(false)
            .setPositiveButton(a.getString(R.string.pair), null)
            .setNegativeButton(a.getString(R.string.cancel)) { _, _ -> req.answer(false) }
            .create()
        d.setOnShowListener {
            d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val entered = input.text.toString().trim()
                if (entered == req.code) {
                    req.answer(true)
                    d.dismiss()
                } else {
                    err.text = a.getString(R.string.pair_wrong_code)
                    input.selectAll()
                }
            }
            input.requestFocus()
        }
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        show(d, pal)
    }

    /** [onSaved] gets true when the look changed and the screen must be rebuilt. */
    fun settings(a: Activity, onSaved: (Boolean) -> Unit) {
        val app = App.instance
        val s = app.settings
        val pal = Palette(a)
        val box = a.vbox()
        box.setPadding(a.dp(24f), a.dp(8f), a.dp(24f), a.dp(8f))

        fun heading(text: String) {
            box.addView(a.label(text, 16f, pal.text, bold = true).apply { setPadding(0, a.dp(18f), 0, a.dp(2f)) })
        }

        fun field(title: String, value: String, hint: String, type: Int): EditText {
            box.addView(a.label(title, 13f, pal.text2).apply { setPadding(0, a.dp(12f), 0, 0) })
            val e = EditText(a)
            e.setText(value)
            e.hint = hint
            e.inputType = type
            e.setSingleLine(true)
            e.setTextColor(pal.text)
            e.setHintTextColor(pal.text2)
            box.addView(e, lp(MATCH, WRAP))
            return e
        }

        // ---- connection ----
        heading(a.getString(R.string.section_connection))
        box.addView(a.label(a.getString(R.string.settings_intro), 13f, pal.text2))
        val ssid = field(a.getString(R.string.ssid_label), s.ssid, a.getString(R.string.ssid_hint), InputType.TYPE_CLASS_TEXT)
        val pass = field(a.getString(R.string.wifi_password), s.password, a.getString(R.string.password_hint), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val host = field(a.getString(R.string.camera_ip), s.host, "192.168.1.1", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val searchRow = a.hbox()
        val found = a.label("", 13f, pal.text2)
        val search = a.pillButton(a.getString(R.string.search_wifi), pal, false) {}
        search.setOnClickListener {
            found.text = a.getString(R.string.searching)
            Thread {
                val net = app.wifi.current
                val list = try {
                    app.wifi.discover(net, 3500)
                } catch (_: Exception) {
                    emptyList()
                }
                App.ui {
                    if (list.isEmpty()) found.text = a.getString(R.string.no_camera_found)
                    else {
                        val f = list[0]
                        host.setText(f.host)
                        found.text = a.getString(if (f.apps == "PAIR") R.string.camera_found_unpaired else R.string.camera_found, f.name, f.host)
                    }
                }
            }.start()
        }
        searchRow.addView(search, lp(WRAP, WRAP))
        searchRow.addView(found, lp(0, WRAP, 1f).apply { leftMargin = a.dp(12f) })
        box.addView(searchRow, lp(MATCH, WRAP).apply { topMargin = a.dp(8f) })
        box.addView(a.label(a.getString(R.string.phone_name, s.friendlyName), 13f, pal.text2).apply { setPadding(0, a.dp(16f), 0, 0) })
        val reset = a.pillButton(a.getString(R.string.forget_pairings), pal, false) {
            s.clearPairings()
            Toast.makeText(a, a.getString(R.string.forget_pairings_done), Toast.LENGTH_LONG).show()
        }
        box.addView(reset, lp(WRAP, WRAP).apply { topMargin = a.dp(12f) })
        box.addView(a.label(a.getString(R.string.download_folder, app.camera.cameraFolder), 13f, pal.text2).apply { setPadding(0, a.dp(16f), 0, 0) })
        box.addView(a.label(a.getString(R.string.download_folder_info), 13f, pal.text2).apply { setPadding(0, a.dp(2f), 0, 0) })

        // ---- appearance ----
        heading(a.getString(R.string.appearance))
        var theme = s.themeMode
        val themeRow = FlowLayout(a)
        val themeChips = ArrayList<TextView>()
        val themeLabels = listOf(a.getString(R.string.theme_system), a.getString(R.string.theme_light), a.getString(R.string.theme_dark))
        for ((i, label) in themeLabels.withIndex()) {
            val c = a.chip(label, pal) {}
            c.setOnClickListener {
                theme = i
                for ((j, x) in themeChips.withIndex()) x.setChipSelected(j == theme, pal)
            }
            themeChips.add(c)
            themeRow.addView(c)
        }
        for ((j, x) in themeChips.withIndex()) x.setChipSelected(j == theme, pal)
        box.addView(themeRow, lp(MATCH, WRAP).apply { topMargin = a.dp(8f) })
        val black = Switch(a)
        black.text = a.getString(R.string.true_black)
        black.textSize = 15f
        black.setTextColor(pal.text)
        black.isChecked = s.trueBlack
        box.addView(black, lp(MATCH, WRAP).apply { topMargin = a.dp(10f) })
        box.addView(a.label(a.getString(R.string.true_black_hint), 13f, pal.text2))

        // ---- language ----
        heading(a.getString(R.string.language))
        var pickedLanguage = -1
        var currentLanguage = 0
        if (Build.VERSION.SDK_INT >= 33) {
            val lm = a.getSystemService(LocaleManager::class.java)
            val cur = lm.applicationLocales
            if (!cur.isEmpty) {
                val l = cur.get(0)
                val idx = LANGUAGES.indexOfFirst { Locale.forLanguageTag(it.first).language == l.language }
                currentLanguage = if (idx >= 0) idx + 1 else 0
            }
            val names = listOf(a.getString(R.string.language_system)) + LANGUAGES.map { it.second }
            val sp = Spinner(a)
            val ad = ArrayAdapter(a, android.R.layout.simple_spinner_item, names)
            ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            sp.adapter = ad
            sp.setSelection(currentLanguage, false)
            pickedLanguage = currentLanguage
            sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    pickedLanguage = position
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
            box.addView(sp, lp(MATCH, WRAP).apply { topMargin = a.dp(6f) })
        } else {
            box.addView(a.label(a.getString(R.string.language_follows_system), 13f, pal.text2))
        }

        val scroll = ScrollView(a)
        scroll.addView(box)
        val d = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.settings))
            .setView(scroll)
            .setPositiveButton(a.getString(R.string.save)) { _, _ ->
                s.ssid = ssid.text.toString()
                s.password = pass.text.toString()
                val h = host.text.toString().trim().ifBlank { "192.168.1.1" }
                if (RoutePolicy.parseIpv4(h) != null) s.host = h
                else Toast.makeText(a, a.getString(R.string.bad_ip, h), Toast.LENGTH_LONG).show()
                val restyle = theme != s.themeMode || black.isChecked != s.trueBlack
                s.themeMode = theme
                s.trueBlack = black.isChecked
                if (Build.VERSION.SDK_INT >= 33 && pickedLanguage >= 0 && pickedLanguage != currentLanguage) {
                    val tag = if (pickedLanguage == 0) "" else LANGUAGES[pickedLanguage - 1].first
                    // Android recreates the screens in the new language by itself.
                    a.getSystemService(LocaleManager::class.java).applicationLocales =
                        if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
                }
                onSaved(restyle)
            }
            .setNegativeButton(a.getString(R.string.cancel), null)
            .create()
        show(d, pal)
    }

    fun help(a: Activity) {
        val pal = Palette(a)
        val tv = TextView(a)
        tv.text = Html.fromHtml(a.getString(R.string.help_html), Html.FROM_HTML_MODE_LEGACY)
        tv.textSize = 15f
        tv.setTextColor(pal.text)
        tv.setLineSpacing(0f, 1.15f)
        tv.movementMethod = LinkMovementMethod.getInstance()
        tv.setPadding(a.dp(24f), a.dp(12f), a.dp(24f), a.dp(12f))
        val sv = ScrollView(a)
        sv.addView(tv)
        val d = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.help_title))
            .setView(sv)
            .setPositiveButton(a.getString(R.string.help_ok), null)
            .create()
        show(d, pal)
        App.instance.settings.helpShown = true
    }

    fun info(a: Activity, title: String, rows: List<Pair<String, String>>) {
        val pal = Palette(a)
        val box = a.vbox()
        box.setPadding(a.dp(24f), a.dp(8f), a.dp(24f), a.dp(8f))
        for ((k, v) in rows) {
            if (v.isBlank()) continue
            val row = LinearLayout(a)
            row.orientation = LinearLayout.HORIZONTAL
            row.addView(a.label(k, 14f, pal.text2), lp(0, WRAP, 0.42f))
            row.addView(a.label(v, 14f, pal.text).apply { setTextIsSelectable(true) }, lp(0, WRAP, 0.58f))
            row.setPadding(0, a.dp(5f), 0, a.dp(5f))
            box.addView(row)
        }
        val sv = ScrollView(a)
        sv.addView(box)
        show(AlertDialog.Builder(a).setTitle(title).setView(sv).setPositiveButton(android.R.string.ok, null).create(), pal)
    }

    /** Simple yes/no question in the app's look. */
    fun confirm(a: Activity, message: String, yes: String, onYes: () -> Unit) {
        val pal = Palette(a)
        val d = AlertDialog.Builder(a)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton(a.getString(R.string.cancel), null)
            .create()
        show(d, pal)
    }
}
