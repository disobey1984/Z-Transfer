package app.ztransfer.ui

import android.app.Activity
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.camera.Kind
import app.ztransfer.local.LocalItem
import app.ztransfer.local.LocalMedia
import app.ztransfer.search.SearchQuery
import java.util.concurrent.Executors

/** Gallery tab: everything already on the phone (DCIM/<camera model>). */
class GalleryPanel(private val a: Activity, private val pal: Palette, private val side: SidePanel) : LinearLayout(a) {
    private val app = App.instance
    private val grid = GridView(a)
    private val empty = a.label("", 15f, pal.text2)
    private val query = SearchQuery()
    private var form: FilterForm? = null
    private val header: SearchHeader
    private val metaListener = Runnable { onMeta() }
    private var all: List<LocalItem> = emptyList()
    private var shown: List<LocalItem> = emptyList()
    private val adapter = Adapter()
    private val exec = Executors.newSingleThreadExecutor()
    private var loading = false
    private var dirty = false
    private val texts = AndroidSearchTexts(a)

    init {
        orientation = VERTICAL
        setBackgroundColor(pal.bg)
        header = SearchHeader(a, pal, a.getString(R.string.search_hint_gallery), { t ->
            query.text = t
            applyFilter()
        }) { openFilters() }
        addView(header, lp(MATCH, WRAP))

        val box = FrameLayout(a)
        grid.numColumns = GridView.AUTO_FIT
        grid.columnWidth = a.dp(112f)
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.horizontalSpacing = a.dp(3f)
        grid.verticalSpacing = a.dp(3f)
        grid.setPadding(a.dp(3f), 0, a.dp(3f), a.dp(3f))
        grid.clipToPadding = false
        grid.selector = Tv.gridSelector(a)
        grid.setDrawSelectorOnTop(true)
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ -> open(pos) }
        box.addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
        empty.gravity = Gravity.CENTER
        empty.setPadding(a.dp(32f), a.dp(32f), a.dp(32f), a.dp(32f))
        box.addView(empty, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(box, lp(MATCH, 0, 1f))
        applyFilter()
    }

    fun reload() {
        if (loading) {
            dirty = true
            return
        }
        loading = true
        exec.execute {
            val list = LocalMedia.query(a)
            App.ui {
                loading = false
                all = list
                app.meta.ensure(list)
                applyFilter()
                if (dirty) {
                    dirty = false
                    reload()
                }
            }
        }
    }

    private fun applyFilter() {
        for (x in all) x.meta = app.meta.get(x)
        shown = query.apply(all)
        header.update(query.active(texts), when {
            all.isEmpty() -> ""
            shown.size == all.size -> a.resources.getQuantityString(R.plurals.files_count, all.size, all.size)
            else -> a.getString(R.string.count_of, shown.size, all.size)
        }) {
            applyFilter()
            form?.build()
        }
        empty.text = when {
            all.isEmpty() -> a.getString(R.string.gallery_empty)
            shown.isEmpty() -> a.getString(R.string.no_matches) +
                if (app.meta.scanning && (query.usesShootingData || query.orientation != 0)) "\n\n" + a.getString(R.string.meta_still_reading) else ""
            else -> ""
        }
        empty.visibility = if (empty.text.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
        if (form != null) side.setResultText(resultText())
    }

    private fun resultText() =
        if (shown.isEmpty()) a.getString(R.string.no_results) else a.resources.getQuantityString(R.plurals.show_results, shown.size, shown.size)

    private fun openFilters() {
        val f = FilterForm(a, pal, true, query, { all }) { applyFilter() }
        form = f
        side.onReset = {
            query.clearFilters()
            query.sort = 0
            f.build()
            applyFilter()
        }
        side.onClosed = { if (form === f) form = null }
        side.open(a.getString(R.string.filter_gallery_title), f)
        side.setResultText(resultText())
        val m = app.meta
        f.refreshMeta(m.scanning, m.scanDone, m.scanTotal)
    }

    private fun onMeta() {
        val m = app.meta
        form?.refreshMeta(m.scanning, m.scanDone, m.scanTotal)
        applyFilter()
    }

    fun attach() = app.meta.addListener(metaListener)
    fun detach() = app.meta.removeListener(metaListener)

    private fun open(pos: Int) {
        if (pos !in shown.indices) return
        ViewerActivity.items = shown
        a.startActivity(Intent(a, ViewerActivity::class.java).putExtra("index", pos))
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int) = shown[position].id
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val cell = (convertView as? ThumbCell) ?: ThumbCell(a, pal)
            val it = shown[position]
            cell.badge = when (it.kind) {
                Kind.RAW -> "RAW"
                Kind.HEIF -> "HEIF"
                Kind.VIDEO -> it.ext.ifEmpty { "VIDEO" }
                else -> null
            }
            cell.badgeColor = when (it.kind) {
                Kind.RAW -> 0xE0C2410C.toInt()
                Kind.HEIF -> 0xE07C3AED.toInt()
                Kind.VIDEO -> 0xE00F766E.toInt()
                else -> 0xCC000000.toInt()
            }
            cell.bottomText = if (it.isVideo && it.durationMs > 0) "▶ " + Fmt.duration(it.durationMs) else null
            cell.selectedState = false
            cell.downloaded = false
            cell.queued = false
            cell.progress = -1f
            app.images.bindLocal(cell, it)
            cell.invalidate()
            return cell
        }
    }
}
