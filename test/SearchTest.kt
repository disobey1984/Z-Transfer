import app.ztransfer.camera.Kind
import app.ztransfer.media.ExifData
import app.ztransfer.media.ExifLite
import app.ztransfer.search.SearchItem
import app.ztransfer.search.SearchQuery
import java.io.File
import java.io.RandomAccessFile
import java.util.Calendar
import java.util.TimeZone

class Item(
    override val searchName: String, override val searchKind: Kind, override val searchDate: Long,
    override val searchSize: Long = 1000, override val searchDownloaded: Boolean? = null,
    override val searchDurationMs: Long = 0, override val searchWidth: Int = 0, override val searchHeight: Int = 0,
    override val searchMeta: ExifData? = null,
) : SearchItem

fun meta(iso: Int, f: Float, exp: Double, focal: Float, lens: String, orient: Int = 1, w: Int = 6000, h: Int = 4000) =
    ExifData().also { it.iso = iso; it.fNumber = f; it.exposure = exp; it.focal = focal; it.lens = lens; it.model = "NIKON Z50_2"; it.orientation = orient; it.width = w; it.height = h }

fun main(args: Array<String>) {
    val dir = File(args[0])
    fun exif(name: String): ExifData = RandomAccessFile(File(dir, name), "r").use { ExifLite.read(it.channel) } ?: error("no exif in $name")

    // ---------------- ExifLite ----------------
    val p = exif("portrait.jpg")
    println("portrait.jpg: iso=${p.iso} f=${p.fNumber} exp=${p.exposure} focal=${p.focal} lens='${p.lens}' model='${p.model}' orient=${p.orientation} ${p.width}x${p.height} class=${p.orientationClass(0, 0)}")
    check(p.iso == 3200 && Math.abs(p.fNumber - 5.6f) < 0.01 && Math.abs(p.exposure - 1 / 250.0) < 1e-6 && p.focal == 35f)
    check(p.lens.startsWith("NIKKOR Z DX") && p.model == "NIKON Z50_2" && p.orientation == 6 && p.orientationClass(0, 0) == 2)
    val hi = exif("highiso.jpg")
    println("highiso.jpg: iso=${hi.iso} lens='${hi.lens}' class=${hi.orientationClass(0, 0)}")
    check(hi.iso == 102400 && hi.lens.startsWith("SIGMA") && hi.orientationClass(0, 0) == 1)
    val he = exif("test.heif")
    println("test.heif: iso=${he.iso} f=${he.fNumber} exp=${he.exposure} focal=${he.focal} lens='${he.lens}' ${he.width}x${he.height}")
    check(he.iso == 800 && he.fNumber == 4f && Math.abs(he.exposure - 0.001) < 1e-9 && he.focal == 50f && he.lens.startsWith("NIKKOR"))
    val ne = exif("test.nef")
    println("test.nef: iso=${ne.iso} f=${ne.fNumber} exp=${ne.exposure} focal=${ne.focal} lens='${ne.lens}' orient=${ne.orientation} ${ne.width}x${ne.height} class=${ne.orientationClass(0, 0)}")
    check(ne.iso == 1600 && Math.abs(ne.fNumber - 6.3f) < 0.01 && ne.focal == 50f && ne.width == 6048 && ne.orientationClass(0, 0) == 2)
    // non-image files must not crash
    for (f in dir.listFiles()!!) RandomAccessFile(f, "r").use { ExifLite.read(it.channel) }
    println("fmt: ${ExifLite.fmtExposure(1 / 250.0)} ${ExifLite.fmtExposure(2.0)} ${ExifLite.fmtAperture(5.6f)} ${ExifLite.fmtAperture(8f)}")

    // ---------------- SearchQuery ----------------
    val tz = TimeZone.getTimeZone("Europe/Berlin")
    val cal = Calendar.getInstance(tz)
    fun at(y: Int, m: Int, d: Int, h: Int): Long { cal.clear(); cal.set(y, m - 1, d, h, 0, 0); return cal.timeInMillis }
    val items = listOf(
        Item("DSC_0001.JPG", Kind.JPEG, at(2026, 8, 14, 20), searchDownloaded = true, searchMeta = meta(3200, 2.8f, 1 / 250.0, 35f, "NIKKOR Z DX 16-50mm")),
        Item("DSC_0001.NEF", Kind.RAW, at(2026, 8, 14, 20), searchSize = 25_000_000, searchMeta = meta(3200, 2.8f, 1 / 250.0, 35f, "NIKKOR Z DX 16-50mm")),
        Item("DSC_0002.JPG", Kind.JPEG, at(2026, 8, 15, 21), searchMeta = meta(12800, 1.4f, 1 / 1000.0, 23f, "SIGMA 23mm F1.4", orient = 6)),
        Item("DSC_0003.HIF", Kind.HEIF, at(2026, 12, 15, 10), searchMeta = meta(100, 8f, 1 / 125.0, 50f, "NIKKOR Z DX 16-50mm")),
        Item("DSC_0004.MOV", Kind.VIDEO, at(2026, 8, 15, 22), searchSize = 2_000_000_000, searchDurationMs = 95_000, searchWidth = 3840, searchHeight = 2160),
        Item("DSC_0005.MP4", Kind.VIDEO, at(2026, 8, 16, 1), searchDurationMs = 12_000, searchWidth = 1920, searchHeight = 1080),
    )
    fun names(q: SearchQuery) = q.apply(items, tz).map { it.searchName }
    val q = SearchQuery()
    check(names(q).first() == "DSC_0003.HIF") // newest first
    q.types.add(Kind.RAW); check(names(q) == listOf("DSC_0001.NEF")); q.clearFilters()
    q.text = "sigma"; check(names(q) == listOf("DSC_0002.JPG")); q.text = ""
    q.text = "dsc_000 jpg"; check(names(q).toSet() == setOf("DSC_0001.JPG", "DSC_0002.JPG")); q.text = ""
    q.isoMin = 3200; check(names(q).toSet() == setOf("DSC_0001.JPG", "DSC_0001.NEF", "DSC_0002.JPG")); q.isoMax = 6400; check(names(q).size == 2); q.clearFilters()
    q.fMax = 2.8f; check(names(q).toSet() == setOf("DSC_0001.JPG", "DSC_0001.NEF", "DSC_0002.JPG")); q.clearFilters()
    q.expMin = 1 / 500.0; q.expMax = 1 / 125.0; check(names(q).toSet() == setOf("DSC_0001.JPG", "DSC_0001.NEF", "DSC_0003.HIF")); q.clearFilters()
    q.focalMin = 24f; q.focalMax = 50f; check(names(q).size == 3); q.clearFilters()
    q.lenses.add("SIGMA 23mm F1.4"); check(names(q) == listOf("DSC_0002.JPG")); q.clearFilters()
    q.orientation = 2; check(names(q) == listOf("DSC_0002.JPG")); q.orientation = 1; check(names(q).size == 5); q.clearFilters()
    q.days.add(20260815); check(names(q).toSet() == setOf("DSC_0002.JPG", "DSC_0004.MOV")); q.clearFilters()
    q.durations.add(1); check(names(q) == listOf("DSC_0004.MOV")); q.clearFilters()
    q.resolutions.add(1); check(names(q) == listOf("DSC_0005.MP4")); q.clearFilters()
    q.status = 1; check(!names(q).contains("DSC_0001.JPG")); q.status = 2; check(names(q) == listOf("DSC_0001.JPG")); q.clearFilters()
    q.setDatePreset(3, now = at(2026, 12, 15, 12), tz = tz); check(names(q) == listOf("DSC_0003.HIF")); q.clearFilters()
    q.dateFrom = at(2026, 8, 15, 0); q.dateTo = at(2026, 8, 16, 0); check(names(q).toSet() == setOf("DSC_0002.JPG", "DSC_0004.MOV")); q.clearFilters()
    q.sort = 3; check(names(q).first() == "DSC_0004.MOV"); q.sort = 2; check(names(q).first() == "DSC_0001.JPG"); q.sort = 1; check(names(q).first() == "DSC_0001.JPG" || names(q).first() == "DSC_0001.NEF"); q.sort = 0
    // chips
    q.types.add(Kind.RAW); q.isoMin = 800; q.fMin = 2.8f; q.fMax = 5.6f; q.expMin = 1 / 1000.0; q.focalMax = 50f; q.days.add(20260814); q.setDatePreset(2)
    val act = q.active()
    println("chips: " + act.joinToString(" | ") { it.label })
    check(act.size == 7)
    act[0].remove(); check(q.types.isEmpty())
    println("days: " + SearchQuery.dayCounts(items, tz).joinToString { SearchQuery.dayLabel(it.first, tz) + " (" + it.second + ")" })
    println("lenses: " + SearchQuery.valueCounts(items, true))
    println("SEARCH TESTS PASSED")
}
