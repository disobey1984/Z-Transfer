package app.ztransfer.ui

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import app.ztransfer.R
import app.ztransfer.camera.Kind
import app.ztransfer.media.ExifLite
import app.ztransfer.search.SearchItem
import app.ztransfer.search.SearchQuery
import app.ztransfer.search.SearchTexts
import java.util.Calendar

/** Search chip texts from the app's string resources (in the user's language). */
class AndroidSearchTexts(private val c: Context) : SearchTexts {
    override fun type(k: Kind): String = when (k) {
        Kind.JPEG -> "JPG"
        Kind.HEIF -> "HEIF"
        Kind.RAW -> "RAW"
        Kind.VIDEO -> c.getString(R.string.type_video)
        Kind.OTHER -> c.getString(R.string.type_other)
    }

    override fun datePreset(p: Int): String = c.getString(
        when (p) {
            1 -> R.string.today
            2 -> R.string.yesterday
            3 -> R.string.last_7_days
            4 -> R.string.last_30_days
            else -> R.string.this_year
        }
    )

    override fun resolution(i: Int): String = when (i) {
        0 -> "4K"
        1 -> "Full HD"
        else -> c.getString(R.string.res_smaller)
    }

    override val onlyNew: String get() = c.getString(R.string.only_new)
    override val alreadyTransferred: String get() = c.getString(R.string.already_transferred)
    override val landscape: String get() = c.getString(R.string.landscape)
    override val portrait: String get() = c.getString(R.string.portrait)
    override fun shootingDays(n: Int): String = c.resources.getQuantityString(R.plurals.shooting_days_count, n, n)
    override fun lenses(n: Int): String = c.resources.getQuantityString(R.plurals.lenses_count, n, n)
    override fun cameras(n: Int): String = c.resources.getQuantityString(R.plurals.cameras_count, n, n)
    override fun length(list: String): String = c.getString(R.string.chip_length, list)
    override fun from(date: String): String = c.getString(R.string.chip_from, date)
    override fun until(date: String): String = c.getString(R.string.chip_until, date)
}

/** Search field + filter button + chips of the active filters (top of each tab). */
class SearchHeader(
    private val a: Activity,
    private val pal: Palette,
    hint: String,
    private val onText: (String) -> Unit,
    private val onFilter: () -> Unit,
) : LinearLayout(a) {
    val field = EditText(a)
    private val clear = a.label("✕", 16f, pal.text2)
    private val filterBtn: TextView
    private val chipsRow = a.hbox()
    private val chipsScroll = HorizontalScrollView(a)
    private val count = a.label("", 13f, pal.text2)
    private val handler = Handler(Looper.getMainLooper())
    private val fire = Runnable { onText(field.text.toString().trim()) }

    init {
        orientation = VERTICAL
        setPadding(a.dp(12f), a.dp(4f), a.dp(12f), a.dp(4f))
        val row = a.hbox()
        val box = a.hbox()
        box.background = a.chipBg(pal, 22f)
        box.setPadding(a.dp(12f), 0, a.dp(4f), 0)
        val icon = ImageView(a)
        icon.setImageResource(android.R.drawable.ic_menu_search)
        icon.setColorFilter(pal.text2, PorterDuff.Mode.SRC_IN)
        box.addView(icon, lp(a.dp(22f), a.dp(22f)))
        field.hint = hint
        field.setHintTextColor(pal.text2)
        field.setTextColor(pal.text)
        field.textSize = 15f
        field.background = null
        field.setSingleLine(true)
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        field.imeOptions = EditorInfo.IME_ACTION_SEARCH
        field.setPadding(a.dp(8f), a.dp(10f), a.dp(4f), a.dp(10f))
        field.setOnEditorActionListener { _, _, _ ->
            hideKeyboard()
            true
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                handler.removeCallbacks(fire)
                handler.postDelayed(fire, 220)
            }
        })
        box.addView(field, lp(0, WRAP, 1f))
        clear.gravity = Gravity.CENTER
        clear.visibility = View.GONE
        clear.background = rippleBg(0x00000000, a.dpf(18f))
        clear.setOnClickListener {
            field.setText("")
            handler.removeCallbacks(fire)
            onText("")
        }
        box.addView(clear, lp(a.dp(40f), a.dp(40f)))
        row.addView(box, lp(0, a.dp(46f), 1f))
        filterBtn = a.pillButton(a.getString(R.string.filter), pal, false) { hideKeyboard(); onFilter() }
        filterBtn.minHeight = a.dp(46f)
        row.addView(filterBtn, lp(WRAP, a.dp(46f)).apply { leftMargin = a.dp(8f) })
        addView(row, lp(MATCH, WRAP))

        val row2 = a.hbox()
        chipsScroll.isHorizontalScrollBarEnabled = false
        chipsScroll.addView(chipsRow)
        row2.addView(chipsScroll, lp(0, WRAP, 1f))
        count.setPadding(a.dp(8f), 0, 0, 0)
        row2.addView(count, lp(WRAP, WRAP))
        row2.setPadding(0, a.dp(6f), 0, a.dp(2f))
        addView(row2, lp(MATCH, WRAP))
    }

    fun hideKeyboard() {
        try {
            a.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
        } catch (_: Exception) {
        }
        field.clearFocus()
    }

    /** Shows the active filters as removable chips plus the result count. */
    fun update(active: List<SearchQuery.Active>, countText: String, onRemoved: () -> Unit) {
        chipsRow.removeAllViews()
        for (f in active) {
            val c = a.label(f.label + "  ✕", 13f, pal.onAccent, bold = true)
            c.setPadding(a.dp(12f), a.dp(6f), a.dp(12f), a.dp(6f))
            c.background = rippleBg(pal.accent, a.dpf(15f))
            c.setOnClickListener {
                f.remove()
                onRemoved()
            }
            chipsRow.addView(c, lp(WRAP, WRAP).apply { rightMargin = a.dp(6f) })
        }
        chipsScroll.visibility = if (active.isEmpty()) View.GONE else View.VISIBLE
        count.text = countText
        filterBtn.text = if (active.isEmpty()) a.getString(R.string.filter) else a.getString(R.string.filter_n, active.size)
        filterBtn.setChipSelected(active.isNotEmpty(), pal)
        filterBtn.setPadding(a.dp(16f), a.dp(10f), a.dp(16f), a.dp(10f))
    }
}

/**
 * Content of the filter sidebar. [gallery] = downloaded files (shooting data available),
 * otherwise files on the camera.
 */
class FilterForm(
    private val a: Activity,
    private val pal: Palette,
    private val gallery: Boolean,
    private val q: SearchQuery,
    private val items: () -> List<SearchItem>,
    private val onChange: () -> Unit,
) : LinearLayout(a) {
    private var metaStatus: TextView? = null
    private var lensBox: FlowLayout? = null
    private var cameraBox: LinearLayout? = null
    private var showAllDays = false
    private val t = AndroidSearchTexts(a)
    private fun s(id: Int) = a.getString(id)

    init {
        orientation = VERTICAL
        build()
    }

    fun build() {
        removeAllViews()
        setPadding(a.dp(20f), a.dp(4f), a.dp(20f), a.dp(24f))
        val all = items()

        // ---- sort ----
        val sortLabels = listOf(s(R.string.sort_newest), s(R.string.sort_oldest), s(R.string.sort_name), s(R.string.sort_size))
        singleChips(section(s(R.string.sort)), sortLabels, { q.sort }) { q.sort = it }

        // ---- type ----
        val typeBox = section(s(R.string.file_type))
        val types = SearchQuery.TYPE_ORDER
        multiChips(typeBox, types.map { t.type(it) + countSuffix(all.count { x -> x.searchKind == it }) }, { types[it] in q.types }) {
            val k = types[it]
            if (!q.types.remove(k)) q.types.add(k)
        }

        // ---- status (camera only) ----
        if (!gallery) {
            singleChips(section(s(R.string.status)), listOf(s(R.string.filter_all), t.onlyNew, t.alreadyTransferred), { q.status }) { q.status = it }
        }

        // ---- date ----
        val dateBox = section(s(R.string.date_range))
        val presets = (1..SearchQuery.DATE_PRESET_COUNT).map { t.datePreset(it) }
        singleChips(dateBox, presets, { q.datePreset - 1 }, allowNone = true) { idx ->
            if (idx < 0) q.setDatePreset(0) else q.setDatePreset(idx + 1)
        }
        val fromTo = a.hbox()
        fromTo.setPadding(0, a.dp(10f), 0, 0)
        val fromBtn = a.pillButton(a.getString(R.string.date_from, if (q.dateFrom > 0) SearchQuery.dateLabel(q.dateFrom) else "–"), pal, false) {}
        val toBtn = a.pillButton(a.getString(R.string.date_to, if (q.dateTo > 0) SearchQuery.dateLabel(q.dateTo - 1) else "–"), pal, false) {}
        fromBtn.textSize = 14f
        toBtn.textSize = 14f
        fromBtn.setOnClickListener { pickDate(q.dateFrom) { day -> q.dateFrom = day; q.datePreset = 0; changed(); build() } }
        toBtn.setOnClickListener { pickDate(if (q.dateTo > 0) q.dateTo - 1 else 0) { day -> q.dateTo = nextDay(day); q.datePreset = 0; changed(); build() } }
        fromTo.addView(fromBtn, lp(0, WRAP, 1f))
        fromTo.addView(toBtn, lp(0, WRAP, 1f).apply { leftMargin = a.dp(8f) })
        dateBox.addView(fromTo, lp(MATCH, WRAP))

        // ---- shooting days ----
        val days = SearchQuery.dayCounts(all)
        if (days.isNotEmpty()) {
            val dayBox = section(s(R.string.shooting_days), a.resources.getQuantityString(R.plurals.days_count, days.size, days.size))
            val max = if (showAllDays) days.size else minOf(days.size, 14)
            for (i in 0 until max) {
                val (key, n) = days[i]
                val cb = CheckBox(a)
                cb.text = SearchQuery.dayLabel(key) + "   ($n)"
                cb.setTextColor(pal.text)
                cb.textSize = 15f
                cb.isChecked = key in q.days
                cb.setOnCheckedChangeListener { _, on ->
                    if (on) q.days.add(key) else q.days.remove(key)
                    changed()
                }
                dayBox.addView(cb, lp(MATCH, WRAP))
            }
            if (days.size > max) {
                val more = a.label(a.resources.getQuantityString(R.plurals.show_all_days, days.size, days.size), 14f, pal.text, bold = true)
                more.setPadding(0, a.dp(8f), 0, a.dp(4f))
                more.setOnClickListener { showAllDays = true; build() }
                dayBox.addView(more)
            }
        }

        if (gallery) {
            // ---- orientation ----
            singleChips(section(s(R.string.orientation)), listOf(s(R.string.filter_all), t.landscape, t.portrait), { q.orientation }) { q.orientation = it }

            // ---- shooting data ----
            val sd = section(s(R.string.shooting_data))
            val st = a.label("", 13f, pal.text2)
            metaStatus = st
            sd.addView(st)
            rangeRow(sd, "ISO", SearchQuery.ISO_STEPS.map { it.toString() },
                { SearchQuery.ISO_STEPS.indexOf(q.isoMin) }, { SearchQuery.ISO_STEPS.indexOf(q.isoMax) },
                { q.isoMin = if (it < 0) 0 else SearchQuery.ISO_STEPS[it] }, { q.isoMax = if (it < 0) 0 else SearchQuery.ISO_STEPS[it] })
            rangeRow(sd, s(R.string.aperture), SearchQuery.F_STEPS.map { ExifLite.fmtAperture(it) },
                { SearchQuery.F_STEPS.indexOfFirst { it == q.fMin } }, { SearchQuery.F_STEPS.indexOfFirst { it == q.fMax } },
                { q.fMin = if (it < 0) 0f else SearchQuery.F_STEPS[it] }, { q.fMax = if (it < 0) 0f else SearchQuery.F_STEPS[it] })
            rangeRow(sd, s(R.string.shutter_speed), SearchQuery.EXP_STEPS.map { ExifLite.fmtExposure(it) + " s" },
                { SearchQuery.EXP_STEPS.indexOfFirst { it == q.expMin } }, { SearchQuery.EXP_STEPS.indexOfFirst { it == q.expMax } },
                { q.expMin = if (it < 0) 0.0 else SearchQuery.EXP_STEPS[it] }, { q.expMax = if (it < 0) 0.0 else SearchQuery.EXP_STEPS[it] })
            rangeRow(sd, s(R.string.focal_length), SearchQuery.FOCAL_STEPS.map { SearchQuery.fmtFocal(it) + " mm" },
                { SearchQuery.FOCAL_STEPS.indexOfFirst { it == q.focalMin } }, { SearchQuery.FOCAL_STEPS.indexOfFirst { it == q.focalMax } },
                { q.focalMin = if (it < 0) 0f else SearchQuery.FOCAL_STEPS[it] }, { q.focalMax = if (it < 0) 0f else SearchQuery.FOCAL_STEPS[it] })

            // ---- lens / camera ----
            val lb = section(s(R.string.lens))
            val flow = FlowLayout(a)
            lensBox = flow
            lb.addView(flow, lp(MATCH, WRAP))
            val cb = a.vbox()
            cameraBox = cb
            addView(cb, lp(MATCH, WRAP))
            fillLensAndCamera()

            // ---- video ----
            val vb = section(s(R.string.type_video))
            vb.addView(a.label(s(R.string.length), 13f, pal.text2))
            multiChips(vb, SearchQuery.DURATION_LABELS, { it in q.durations }) { if (!q.durations.remove(it)) q.durations.add(it) }
            vb.addView(a.label(s(R.string.resolution), 13f, pal.text2).apply { setPadding(0, a.dp(10f), 0, 0) })
            val resLabels = (0 until SearchQuery.RESOLUTION_COUNT).map { t.resolution(it) }
            multiChips(vb, resLabels, { it in q.resolutions }) { if (!q.resolutions.remove(it)) q.resolutions.add(it) }
        } else {
            val hint = a.label(s(R.string.camera_meta_hint), 13f, pal.text2)
            hint.setPadding(0, a.dp(18f), 0, 0)
            addView(hint)
        }
    }

    /** Called while the shooting data is being read in the background. */
    fun refreshMeta(scanning: Boolean, done: Int, total: Int) {
        val st = metaStatus ?: return
        st.text = if (scanning) a.getString(R.string.meta_reading, done, total) else ""
        st.visibility = if (scanning) View.VISIBLE else View.GONE
        if (!scanning) fillLensAndCamera()
    }

    private fun fillLensAndCamera() {
        val all = items()
        lensBox?.let { box ->
            box.removeAllViews()
            val lenses = SearchQuery.valueCounts(all, true)
            if (lenses.isEmpty()) {
                box.addView(a.label(s(R.string.no_lens_data), 13f, pal.text2))
            } else for ((name, n) in lenses) {
                box.addView(toggleChip("$name ($n)", { name in q.lenses }) { if (!q.lenses.remove(name)) q.lenses.add(name) })
            }
        }
        cameraBox?.let { box ->
            box.removeAllViews()
            val cams = SearchQuery.valueCounts(all, false)
            if (cams.size > 1 || q.cameras.isNotEmpty()) {
                val sec = a.vbox()
                sec.addView(a.label(s(R.string.camera), 15f, pal.text, bold = true).apply { setPadding(0, a.dp(22f), 0, a.dp(10f)) })
                val flow = FlowLayout(a)
                for ((name, n) in cams) flow.addView(toggleChip("$name ($n)", { name in q.cameras }) { if (!q.cameras.remove(name)) q.cameras.add(name) })
                sec.addView(flow, lp(MATCH, WRAP))
                box.addView(sec)
            }
        }
    }

    // ---------------- building blocks ----------------

    private fun changed() = onChange()

    private fun countSuffix(n: Int) = if (n > 0) " ($n)" else ""

    private fun section(title: String, note: String? = null): LinearLayout {
        val head = a.hbox()
        head.setPadding(0, a.dp(22f), 0, a.dp(10f))
        head.addView(a.label(title, 15f, pal.text, bold = true), lp(0, WRAP, 1f))
        if (note != null) head.addView(a.label(note, 13f, pal.text2))
        addView(head, lp(MATCH, WRAP))
        val box = a.vbox()
        addView(box, lp(MATCH, WRAP))
        return box
    }

    private fun toggleChip(text: String, isOn: () -> Boolean, toggle: () -> Unit): TextView {
        val c = a.chip(text, pal) {}
        c.setChipSelected(isOn(), pal)
        c.setOnClickListener {
            toggle()
            c.setChipSelected(isOn(), pal)
            changed()
        }
        return c
    }

    private fun multiChips(box: LinearLayout, labels: List<String>, isOn: (Int) -> Boolean, toggle: (Int) -> Unit) {
        val flow = FlowLayout(a)
        for ((i, t) in labels.withIndex()) flow.addView(toggleChip(t, { isOn(i) }) { toggle(i) })
        box.addView(flow, lp(MATCH, WRAP))
    }

    /** Single choice. With [allowNone] a second tap on the selected chip deselects it (index -1). */
    private fun singleChips(box: LinearLayout, labels: List<String>, selected: () -> Int, allowNone: Boolean = false, set: (Int) -> Unit) {
        val flow = FlowLayout(a)
        val chips = ArrayList<TextView>()
        fun restyle() {
            val s = selected()
            for ((i, c) in chips.withIndex()) c.setChipSelected(i == s, pal)
        }
        for ((i, t) in labels.withIndex()) {
            val c = a.chip(t, pal) {}
            c.setOnClickListener {
                if (allowNone && selected() == i) set(-1) else set(i)
                restyle()
                changed()
                if (allowNone) build() // date preset also changes the Von/Bis buttons
            }
            chips.add(c)
            flow.addView(c)
        }
        restyle()
        box.addView(flow, lp(MATCH, WRAP))
    }

    private fun rangeRow(
        box: LinearLayout, title: String, labels: List<String>,
        minIdx: () -> Int, maxIdx: () -> Int, setMin: (Int) -> Unit, setMax: (Int) -> Unit,
    ) {
        box.addView(a.label(title, 13f, pal.text2).apply { setPadding(0, a.dp(10f), 0, a.dp(2f)) })
        val row = a.hbox()
        val fromLabels = listOf(s(R.string.range_from_none)) + labels
        val toLabels = listOf(s(R.string.range_to_none)) + labels
        row.addView(spinner(fromLabels, minIdx() + 1) { setMin(it - 1) }, lp(0, WRAP, 1f))
        row.addView(a.label("–", 15f, pal.text2).apply { setPadding(a.dp(6f), 0, a.dp(6f), 0) })
        row.addView(spinner(toLabels, maxIdx() + 1) { setMax(it - 1) }, lp(0, WRAP, 1f))
        box.addView(row, lp(MATCH, WRAP))
    }

    private fun spinner(labels: List<String>, selected: Int, onPick: (Int) -> Unit): Spinner {
        val sp = Spinner(a)
        val ad = ArrayAdapter(a, android.R.layout.simple_spinner_item, labels)
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        sp.adapter = ad
        var current = selected.coerceIn(0, labels.size - 1)
        sp.setSelection(current, false)
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == current) return
                current = position
                onPick(position)
                changed()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        return sp
    }

    private fun pickDate(initial: Long, done: (Long) -> Unit) {
        val c = Calendar.getInstance()
        if (initial > 0) c.timeInMillis = initial
        DatePickerDialog(a, { _, y, m, d ->
            val r = Calendar.getInstance()
            r.clear()
            r.set(y, m, d, 0, 0, 0)
            done(r.timeInMillis)
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun nextDay(dayStart: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = dayStart
        c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }
}
