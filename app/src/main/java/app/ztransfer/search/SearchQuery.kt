package app.ztransfer.search

import app.ztransfer.camera.Kind
import app.ztransfer.media.ExifData
import app.ztransfer.media.ExifLite
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** What the search needs to know about a file (camera file or downloaded file). */
interface SearchItem {
    val searchName: String
    val searchKind: Kind
    /** capture time, epoch ms (0 = unknown) */
    val searchDate: Long
    val searchSize: Long
    /** null = not applicable (gallery) */
    val searchDownloaded: Boolean?
    val searchDurationMs: Long
    /** stored pixel size (videos: frame size) */
    val searchWidth: Int
    val searchHeight: Int
    /** shooting data, null = unknown / not read yet */
    val searchMeta: ExifData?
}

/** Texts shown in the chips of active filters. The app passes localized ones; tests use [ENGLISH]. */
interface SearchTexts {
    fun type(k: Kind): String
    /** 1 today, 2 yesterday, 3 last 7 days, 4 last 30 days, 5 this year */
    fun datePreset(p: Int): String
    /** 0 = 4K and more, 1 = Full HD, 2 = smaller */
    fun resolution(i: Int): String
    val onlyNew: String
    val alreadyTransferred: String
    val landscape: String
    val portrait: String
    fun shootingDays(n: Int): String
    fun lenses(n: Int): String
    fun cameras(n: Int): String
    fun length(list: String): String
    fun from(date: String): String
    fun until(date: String): String

    companion object {
        val ENGLISH: SearchTexts = object : SearchTexts {
            override fun type(k: Kind) = when (k) {
                Kind.JPEG -> "JPG"
                Kind.HEIF -> "HEIF"
                Kind.RAW -> "RAW"
                Kind.VIDEO -> "Video"
                Kind.OTHER -> "Other"
            }

            override fun datePreset(p: Int) = when (p) {
                1 -> "Today"
                2 -> "Yesterday"
                3 -> "Last 7 days"
                4 -> "Last 30 days"
                else -> "This year"
            }

            override fun resolution(i: Int) = when (i) {
                0 -> "4K"
                1 -> "Full HD"
                else -> "smaller"
            }

            override val onlyNew = "Only new"
            override val alreadyTransferred = "Already transferred"
            override val landscape = "Landscape"
            override val portrait = "Portrait"
            override fun shootingDays(n: Int) = "$n shooting days"
            override fun lenses(n: Int) = "$n lenses"
            override fun cameras(n: Int) = "$n cameras"
            override fun length(list: String) = "Length $list"
            override fun from(date: String) = "from $date"
            override fun until(date: String) = "until $date"
        }
    }
}

/** All search criteria of one tab. Empty sets / zeros mean "no restriction". */
class SearchQuery {
    var text = ""
    val types = HashSet<Kind>()
    /** [dateFrom, dateTo) in epoch ms, 0 = open */
    var dateFrom = 0L
    var dateTo = 0L
    /** 0 = custom/none, otherwise 1..DATE_PRESET_COUNT (see [SearchTexts.datePreset]) */
    var datePreset = 0
    /** selected shooting days as yyyymmdd */
    val days = HashSet<Int>()
    /** camera: 0 all, 1 only new, 2 only already transferred */
    var status = 0
    /** 0 all, 1 landscape, 2 portrait */
    var orientation = 0
    var isoMin = 0
    var isoMax = 0
    var fMin = 0f
    var fMax = 0f
    /** shutter speed range in seconds: min = shortest */
    var expMin = 0.0
    var expMax = 0.0
    var focalMin = 0f
    var focalMax = 0f
    val lenses = HashSet<String>()
    val cameras = HashSet<String>()
    /** duration buckets, see DURATION_LABELS */
    val durations = HashSet<Int>()
    /** 0 = 4K and more, 1 = Full HD, 2 = smaller */
    val resolutions = HashSet<Int>()
    /** 0 newest, 1 oldest, 2 name, 3 size */
    var sort = 0

    val usesShootingData: Boolean
        get() = isoMin > 0 || isoMax > 0 || fMin > 0f || fMax > 0f || expMin > 0.0 || expMax > 0.0 ||
            focalMin > 0f || focalMax > 0f || lenses.isNotEmpty() || cameras.isNotEmpty()

    fun clearFilters() {
        types.clear(); days.clear(); lenses.clear(); cameras.clear(); durations.clear(); resolutions.clear()
        dateFrom = 0; dateTo = 0; datePreset = 0; status = 0; orientation = 0
        isoMin = 0; isoMax = 0; fMin = 0f; fMax = 0f; expMin = 0.0; expMax = 0.0; focalMin = 0f; focalMax = 0f
    }

    // ------------------------------------------------------------------ matching

    fun matches(it: SearchItem, cal: Calendar, now: Long = System.currentTimeMillis()): Boolean {
        if (types.isNotEmpty() && it.searchKind !in types) return false
        when (status) {
            1 -> if (it.searchDownloaded == true) return false
            2 -> if (it.searchDownloaded != true) return false
        }
        val d = it.searchDate
        if (dateFrom > 0 && (d <= 0 || d < dateFrom)) return false
        if (dateTo > 0 && (d <= 0 || d >= dateTo)) return false
        if (days.isNotEmpty() && (d <= 0 || dayKey(d, cal) !in days)) return false

        val meta = it.searchMeta
        val isVideo = it.searchKind == Kind.VIDEO
        if (text.isNotBlank()) {
            val hay = (it.searchName + " " + (meta?.lens ?: "") + " " + (meta?.model ?: "")).lowercase(Locale.ROOT)
            for (tok in text.lowercase(Locale.ROOT).split(' ', '\t')) {
                if (tok.isNotEmpty() && !hay.contains(tok)) return false
            }
        }
        if (orientation != 0) {
            val cls = if (isVideo || meta == null) {
                val w = it.searchWidth
                val h = it.searchHeight
                if (w <= 0 || h <= 0) 0 else if (w == h) 3 else if (w > h) 1 else 2
            } else meta.orientationClass(it.searchWidth, it.searchHeight)
            if (cls != orientation) return false
        }
        if (usesShootingData) {
            if (isVideo || meta == null) return false
            if (isoMin > 0 && (meta.iso <= 0 || meta.iso < isoMin)) return false
            if (isoMax > 0 && (meta.iso <= 0 || meta.iso > isoMax)) return false
            if (fMin > 0f && (meta.fNumber <= 0f || meta.fNumber < fMin - 0.05f)) return false
            if (fMax > 0f && (meta.fNumber <= 0f || meta.fNumber > fMax + 0.05f)) return false
            if (expMin > 0.0 && (meta.exposure <= 0.0 || meta.exposure < expMin * 0.97)) return false
            if (expMax > 0.0 && (meta.exposure <= 0.0 || meta.exposure > expMax * 1.03)) return false
            if (focalMin > 0f && (meta.focal <= 0f || meta.focal < focalMin - 0.5f)) return false
            if (focalMax > 0f && (meta.focal <= 0f || meta.focal > focalMax + 0.5f)) return false
            if (lenses.isNotEmpty() && meta.lens !in lenses) return false
            if (cameras.isNotEmpty() && meta.model !in cameras) return false
        }
        if (durations.isNotEmpty()) {
            if (!isVideo || durationBucket(it.searchDurationMs) !in durations) return false
        }
        if (resolutions.isNotEmpty()) {
            if (!isVideo || resolutionBucket(it.searchWidth, it.searchHeight) !in resolutions) return false
        }
        return true
    }

    fun <T : SearchItem> apply(list: List<T>, tz: TimeZone = TimeZone.getDefault()): List<T> {
        val cal = Calendar.getInstance(tz)
        val out = ArrayList<T>(list.size)
        for (x in list) if (matches(x, cal)) out.add(x)
        out.sortWith(comparatorFor(sort))
        return out
    }

    // ------------------------------------------------------------------ chips for active filters

    class Active(val label: String, val remove: () -> Unit)

    fun active(t: SearchTexts = SearchTexts.ENGLISH, locale: Locale = Locale.getDefault()): List<Active> {
        val l = ArrayList<Active>()
        if (types.isNotEmpty()) {
            val names = TYPE_ORDER.filter { it in types }.map { t.type(it) }
            l.add(Active(names.joinToString(", ")) { types.clear() })
        }
        if (status == 1) l.add(Active(t.onlyNew) { status = 0 })
        if (status == 2) l.add(Active(t.alreadyTransferred) { status = 0 })
        if (dateFrom > 0 || dateTo > 0) {
            val lab = if (datePreset in 1..DATE_PRESET_COUNT) t.datePreset(datePreset) else rangeLabel(dateFrom, dateTo, t, locale)
            l.add(Active(lab) { dateFrom = 0; dateTo = 0; datePreset = 0 })
        }
        if (days.isNotEmpty()) {
            val lab = if (days.size == 1) dayLabelShort(days.first(), locale) else t.shootingDays(days.size)
            l.add(Active(lab) { days.clear() })
        }
        if (orientation == 1) l.add(Active(t.landscape) { orientation = 0 })
        if (orientation == 2) l.add(Active(t.portrait) { orientation = 0 })
        if (isoMin > 0 || isoMax > 0) l.add(Active("ISO " + range(isoMin.takeIf { it > 0 }?.toString(), isoMax.takeIf { it > 0 }?.toString())) {
            isoMin = 0; isoMax = 0
        })
        if (fMin > 0f || fMax > 0f) l.add(Active(range(fMin.takeIf { it > 0f }?.let { ExifLite.fmtAperture(it) }, fMax.takeIf { it > 0f }?.let { ExifLite.fmtAperture(it) })) {
            fMin = 0f; fMax = 0f
        })
        if (expMin > 0.0 || expMax > 0.0) l.add(Active(range(expMin.takeIf { it > 0.0 }?.let { ExifLite.fmtExposure(it) }, expMax.takeIf { it > 0.0 }?.let { ExifLite.fmtExposure(it) }) + " s") {
            expMin = 0.0; expMax = 0.0
        })
        if (focalMin > 0f || focalMax > 0f) l.add(Active(range(focalMin.takeIf { it > 0f }?.let { fmtFocal(it) }, focalMax.takeIf { it > 0f }?.let { fmtFocal(it) }) + " mm") {
            focalMin = 0f; focalMax = 0f
        })
        if (lenses.isNotEmpty()) l.add(Active(if (lenses.size == 1) lenses.first() else t.lenses(lenses.size)) { lenses.clear() })
        if (cameras.isNotEmpty()) l.add(Active(if (cameras.size == 1) cameras.first() else t.cameras(cameras.size)) { cameras.clear() })
        if (durations.isNotEmpty()) l.add(Active(t.length(durations.sorted().joinToString(", ") { DURATION_LABELS[it] })) { durations.clear() })
        if (resolutions.isNotEmpty()) l.add(Active(resolutions.sorted().joinToString(", ") { t.resolution(it) }) { resolutions.clear() })
        return l
    }

    /** Sets the date range to preset 1..DATE_PRESET_COUNT (see [SearchTexts.datePreset]); 0 clears it. */
    fun setDatePreset(p: Int, now: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()) {
        datePreset = p
        if (p == 0) {
            dateFrom = 0; dateTo = 0; return
        }
        val c = Calendar.getInstance(tz)
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        val todayStart = c.timeInMillis
        c.add(Calendar.DAY_OF_MONTH, 1)
        val tomorrow = c.timeInMillis
        c.timeInMillis = todayStart
        when (p) {
            1 -> { dateFrom = todayStart; dateTo = tomorrow }
            2 -> { c.add(Calendar.DAY_OF_MONTH, -1); dateFrom = c.timeInMillis; dateTo = todayStart }
            3 -> { c.add(Calendar.DAY_OF_MONTH, -6); dateFrom = c.timeInMillis; dateTo = tomorrow }
            4 -> { c.add(Calendar.DAY_OF_MONTH, -29); dateFrom = c.timeInMillis; dateTo = tomorrow }
            5 -> { c.set(Calendar.DAY_OF_YEAR, 1); dateFrom = c.timeInMillis; dateTo = tomorrow }
        }
    }

    companion object {
        val TYPE_ORDER = listOf(Kind.JPEG, Kind.HEIF, Kind.RAW, Kind.VIDEO)
        const val DATE_PRESET_COUNT = 5
        const val SORT_COUNT = 4
        const val RESOLUTION_COUNT = 3
        val DURATION_LABELS = listOf("< 30 s", "30 s – 2 min", "2–10 min", "> 10 min")
        val ISO_STEPS = intArrayOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200, 102400, 204800)
        val F_STEPS = floatArrayOf(1.4f, 1.8f, 2f, 2.8f, 4f, 5.6f, 8f, 11f, 16f, 22f)
        val EXP_STEPS = doubleArrayOf(
            1 / 8000.0, 1 / 4000.0, 1 / 2000.0, 1 / 1000.0, 1 / 500.0, 1 / 250.0, 1 / 125.0, 1 / 60.0,
            1 / 30.0, 1 / 15.0, 1 / 8.0, 1 / 4.0, 1 / 2.0, 1.0, 2.0, 4.0, 8.0, 15.0, 30.0
        )
        val FOCAL_STEPS = floatArrayOf(10f, 12f, 16f, 18f, 24f, 28f, 35f, 50f, 70f, 85f, 100f, 135f, 150f, 200f, 250f, 300f, 400f, 600f)

        fun fmtFocal(f: Float): String = if (Math.abs(f - Math.rint(f.toDouble())) < 0.05) Math.round(f).toString() else String.format(Locale.getDefault(), "%.1f", f)

        fun durationBucket(ms: Long): Int = when {
            ms < 30_000 -> 0
            ms < 120_000 -> 1
            ms < 600_000 -> 2
            else -> 3
        }

        fun resolutionBucket(w: Int, h: Int): Int {
            val m = maxOf(w, h)
            return when {
                m >= 3800 -> 0
                m >= 1900 -> 1
                else -> 2
            }
        }

        fun dayKey(ms: Long, cal: Calendar): Int {
            cal.timeInMillis = ms
            return cal.get(Calendar.YEAR) * 10000 + (cal.get(Calendar.MONTH) + 1) * 100 + cal.get(Calendar.DAY_OF_MONTH)
        }

        private fun dayCalendar(key: Int, tz: TimeZone, locale: Locale): Calendar {
            val c = Calendar.getInstance(tz, locale)
            c.clear()
            c.set(key / 10000, (key / 100) % 100 - 1, key % 100)
            return c
        }

        /** "Tue, Dec 15, 2026" in the user's language. */
        fun dayLabel(key: Int, tz: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String {
            val c = dayCalendar(key, tz, locale)
            val wd = SimpleDateFormat("EEE", locale)
            wd.timeZone = tz
            val df = DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
            df.timeZone = tz
            return wd.format(c.time) + ", " + df.format(c.time)
        }

        /** Short date ("15.12.26", "12/15/26", …) in the user's language. */
        fun dayLabelShort(key: Int, locale: Locale = Locale.getDefault(), tz: TimeZone = TimeZone.getDefault()): String {
            val df = DateFormat.getDateInstance(DateFormat.SHORT, locale)
            df.timeZone = tz
            return df.format(dayCalendar(key, tz, locale).time)
        }

        fun dateLabel(ms: Long, locale: Locale = Locale.getDefault(), tz: TimeZone = TimeZone.getDefault()): String {
            val c = Calendar.getInstance(tz)
            return dayLabelShort(dayKey(ms, c), locale, tz)
        }

        private fun rangeLabel(from: Long, to: Long, t: SearchTexts, locale: Locale): String {
            val f = if (from > 0) dateLabel(from, locale) else null
            val e = if (to > 0) dateLabel(to - 1, locale) else null
            return when {
                f != null && e != null -> if (f == e) f else "$f – $e"
                f != null -> t.from(f)
                e != null -> t.until(e)
                else -> ""
            }
        }

        private fun range(a: String?, b: String?): String = when {
            a != null && b != null -> if (a == b) a else "$a – $b"
            a != null -> "≥ $a"
            b != null -> "≤ $b"
            else -> ""
        }

        /** Counts per shooting day, newest first. */
        fun dayCounts(items: List<SearchItem>, tz: TimeZone = TimeZone.getDefault()): List<Pair<Int, Int>> {
            val cal = Calendar.getInstance(tz)
            val m = HashMap<Int, Int>()
            for (x in items) {
                if (x.searchDate <= 0) continue
                val k = dayKey(x.searchDate, cal)
                m[k] = (m[k] ?: 0) + 1
            }
            val l = ArrayList<Pair<Int, Int>>(m.size)
            for ((k, v) in m) l.add(Pair(k, v))
            l.sortWith(object : Comparator<Pair<Int, Int>> {
                override fun compare(a: Pair<Int, Int>, b: Pair<Int, Int>) = b.first.compareTo(a.first)
            })
            return l
        }

        /** Distinct values (lens or camera model) with counts, most frequent first. */
        fun valueCounts(items: List<SearchItem>, lens: Boolean): List<Pair<String, Int>> {
            val m = HashMap<String, Int>()
            for (x in items) {
                val meta = x.searchMeta ?: continue
                val v = if (lens) meta.lens else meta.model
                if (v.isEmpty()) continue
                m[v] = (m[v] ?: 0) + 1
            }
            val l = ArrayList<Pair<String, Int>>(m.size)
            for ((k, v) in m) l.add(Pair(k, v))
            l.sortWith(object : Comparator<Pair<String, Int>> {
                override fun compare(a: Pair<String, Int>, b: Pair<String, Int>): Int =
                    if (a.second != b.second) b.second.compareTo(a.second) else a.first.compareTo(b.first)
            })
            return l
        }

        fun comparatorFor(sort: Int): Comparator<SearchItem> = when (sort) {
            1 -> object : Comparator<SearchItem> {
                override fun compare(a: SearchItem, b: SearchItem): Int {
                    if (a.searchDate != b.searchDate) return a.searchDate.compareTo(b.searchDate)
                    return a.searchName.compareTo(b.searchName)
                }
            }
            2 -> object : Comparator<SearchItem> {
                override fun compare(a: SearchItem, b: SearchItem): Int {
                    val c = a.searchName.compareTo(b.searchName, ignoreCase = true)
                    return if (c != 0) c else a.searchDate.compareTo(b.searchDate)
                }
            }
            3 -> object : Comparator<SearchItem> {
                override fun compare(a: SearchItem, b: SearchItem): Int {
                    if (a.searchSize != b.searchSize) return b.searchSize.compareTo(a.searchSize)
                    return b.searchDate.compareTo(a.searchDate)
                }
            }
            else -> object : Comparator<SearchItem> {
                override fun compare(a: SearchItem, b: SearchItem): Int {
                    if (a.searchDate != b.searchDate) return b.searchDate.compareTo(a.searchDate)
                    return b.searchName.compareTo(a.searchName)
                }
            }
        }
    }
}
