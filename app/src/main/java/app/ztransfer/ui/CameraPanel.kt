package app.ztransfer.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.camera.CamFile
import app.ztransfer.camera.CameraController
import app.ztransfer.camera.Kind
import app.ztransfer.download.DownloadManager
import app.ztransfer.search.SearchQuery

/** Camera tab: connection status, files on the card, selection and download progress. */
class CameraPanel(private val a: Activity, private val pal: Palette, private val side: SidePanel) : LinearLayout(a) {
    private val app = App.instance
    private val title = a.label("", 18f, pal.text, bold = true)
    private val detail = a.label("", 14f, pal.text2)
    private val errorText = a.label("", 14f, pal.danger)
    private val connectBtn: TextView
    private val secondBtn: TextView
    private val busy = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal)
    private val query = SearchQuery()
    private var form: FilterForm? = null
    private val header: SearchHeader
    private val grid = GridView(a)
    private val empty = a.label("", 15f, pal.text2)
    private val selBar = a.hbox()
    private val selText = a.label("", 14f, pal.text)
    private val dlBar = a.vbox()
    private val dlTitle = a.label("", 14f, pal.text, bold = true)
    private val dlDetail = a.label("", 13f, pal.text2)
    private val dlProgress = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal)
    private val dlCancel: TextView

    private var shown: List<CamFile> = emptyList()
    private val selected = LinkedHashSet<String>()
    private val adapter = Adapter()
    private val texts = AndroidSearchTexts(a)

    init {
        orientation = VERTICAL
        setBackgroundColor(pal.bg)

        // ---- status card ----
        val card = a.vbox()
        card.background = a.cardBg(pal, 18f)
        card.setPadding(a.dp(18f), a.dp(16f), a.dp(18f), a.dp(16f))
        card.addView(title)
        detail.setPadding(0, a.dp(4f), 0, 0)
        card.addView(detail)
        errorText.setPadding(0, a.dp(6f), 0, 0)
        card.addView(errorText)
        busy.isIndeterminate = true
        card.addView(busy, lp(MATCH, a.dp(6f)).apply { topMargin = a.dp(10f) })
        val btnRow = a.hbox()
        connectBtn = a.pillButton(a.getString(R.string.connect), pal, true) { onConnectClicked() }
        secondBtn = a.pillButton(a.getString(R.string.guide), pal, false) { onSecondClicked() }
        btnRow.addView(connectBtn, lp(0, WRAP, 1f))
        btnRow.addView(secondBtn, lp(0, WRAP, 1f).apply { leftMargin = a.dp(10f) })
        card.addView(btnRow, lp(MATCH, WRAP).apply { topMargin = a.dp(12f) })
        addView(card, lp(MATCH, WRAP).apply { setMargins(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(6f)) })

        // ---- search + filters ----
        header = SearchHeader(a, pal, a.getString(R.string.search_hint_camera), { t ->
            query.text = t
            applyFilter()
        }) { openFilters() }
        addView(header, lp(MATCH, WRAP))

        // ---- grid ----
        val gridBox = FrameLayout(a)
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
        grid.setOnItemClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { toggle(it) } }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            val f = shown.getOrNull(pos) ?: return@setOnItemLongClickListener true
            Toast.makeText(a, "${f.name}\n${Fmt.bytes(f.size)} · ${Fmt.date(f.date)}" + if (f.downloaded) "\n" + a.getString(R.string.already_on_phone) else "", Toast.LENGTH_LONG).show()
            true
        }
        gridBox.addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
        empty.gravity = Gravity.CENTER
        empty.setPadding(a.dp(32f), a.dp(32f), a.dp(32f), a.dp(32f))
        gridBox.addView(empty, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(gridBox, lp(MATCH, 0, 1f))

        // ---- selection bar ----
        selBar.background = a.cardBg(pal, 0f)
        selBar.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
        selBar.addView(selText, lp(0, WRAP, 1f))
        selBar.addView(smallBtn(a.getString(R.string.select_all)) { selectAll(false) })
        selBar.addView(smallBtn(a.getString(R.string.select_new)) { selectAll(true) })
        selBar.addView(smallBtn(a.getString(R.string.select_none)) { selected.clear(); refreshSelection() })
        val load = a.pillButton(a.getString(R.string.download), pal, true) { startDownload() }
        selBar.addView(load, lp(WRAP, WRAP).apply { leftMargin = a.dp(6f) })
        addView(selBar, lp(MATCH, WRAP))

        // ---- download bar ----
        dlBar.background = a.cardBg(pal, 0f)
        dlBar.setPadding(a.dp(16f), a.dp(10f), a.dp(16f), a.dp(10f))
        val dlRow = a.hbox()
        val dlTexts = a.vbox()
        dlTexts.addView(dlTitle)
        dlTexts.addView(dlDetail)
        dlRow.addView(dlTexts, lp(0, WRAP, 1f))
        dlCancel = a.pillButton(a.getString(R.string.cancel), pal, false) { app.downloads.cancelAll(keepPartial = false) }
        dlRow.addView(dlCancel, lp(WRAP, WRAP))
        dlBar.addView(dlRow)
        dlProgress.max = 1000
        dlBar.addView(dlProgress, lp(MATCH, a.dp(8f)).apply { topMargin = a.dp(6f) })
        addView(dlBar, lp(MATCH, WRAP))
        // thin separator line above bars
        selBar.elevation = a.dpf(6f)
        dlBar.elevation = a.dpf(6f)

        updateState()
        applyFilter()
        updateDownload()
    }

    private fun smallBtn(text: String, onClick: () -> Unit): TextView {
        val t = a.label(text, 14f, pal.text, bold = true)
        t.setPadding(a.dp(10f), a.dp(10f), a.dp(10f), a.dp(10f))
        t.background = rippleBg(0x00000000, a.dpf(18f))
        t.setOnClickListener { onClick() }
        return t
    }

    private fun onConnectClicked() {
        val cam = app.camera
        when (cam.state) {
            CameraController.State.DISCONNECTED -> cam.connect()
            CameraController.State.CONNECTING -> cam.cancelOrDisconnect()
            CameraController.State.CONNECTED -> cam.refresh()
        }
    }

    private fun onSecondClicked() {
        if (app.camera.state == CameraController.State.DISCONNECTED) Dialogs.help(a)
        else app.camera.cancelOrDisconnect()
    }

    fun updateState() {
        val cam = app.camera
        when (cam.state) {
            CameraController.State.DISCONNECTED -> {
                title.text = a.getString(R.string.not_connected_title)
                detail.text = cam.status.ifEmpty { a.getString(R.string.not_connected_hint) }
                connectBtn.text = a.getString(R.string.connect)
                secondBtn.text = a.getString(R.string.guide)
                busy.visibility = View.GONE
            }
            CameraController.State.CONNECTING -> {
                title.text = a.getString(if (cam.reconnecting) R.string.reconnecting_title else R.string.connecting_title)
                detail.text = cam.status
                connectBtn.text = a.getString(R.string.cancel)
                secondBtn.text = a.getString(R.string.disconnect)
                busy.visibility = View.VISIBLE
            }
            CameraController.State.CONNECTED -> {
                title.text = a.getString(R.string.connected_title, cam.cameraName.ifEmpty { a.getString(R.string.camera) })
                detail.text = cam.status
                connectBtn.text = a.getString(R.string.refresh)
                secondBtn.text = a.getString(R.string.disconnect)
                busy.visibility = if (cam.listing) View.VISIBLE else View.GONE
            }
        }
        val err = cam.error
        errorText.text = err ?: ""
        errorText.visibility = if (err.isNullOrEmpty()) View.GONE else View.VISIBLE
        refreshSelection()
        updateEmpty()
    }

    fun updateFiles() {
        applyFilter()
    }

    private fun applyFilter() {
        val files = app.camera.files
        shown = query.apply(files)
        // drop selections that vanished from the card
        val all = HashSet<String>()
        for (x in files) all.add(x.key)
        selected.retainAll(all)
        header.update(query.active(texts), countText(shown.size, files.size)) {
            applyFilter()
            form?.build()
        }
        adapter.notifyDataSetChanged()
        refreshSelection()
        updateEmpty()
        if (form != null) side.setResultText(resultText())
    }

    private fun countText(n: Int, total: Int) = when {
        total == 0 -> ""
        n == total -> a.resources.getQuantityString(R.plurals.files_count, total, total)
        else -> a.getString(R.string.count_of, n, total)
    }

    private fun resultText() =
        if (shown.isEmpty()) a.getString(R.string.no_results) else a.resources.getQuantityString(R.plurals.show_results, shown.size, shown.size)

    private fun openFilters() {
        val f = FilterForm(a, pal, false, query, { app.camera.files }) { applyFilter() }
        form = f
        side.onReset = {
            query.clearFilters()
            query.sort = 0
            f.build()
            applyFilter()
        }
        side.onClosed = { if (form === f) form = null }
        side.open(a.getString(R.string.filter_camera_title), f)
        side.setResultText(resultText())
    }

    private fun updateEmpty() {
        val cam = app.camera
        empty.text = when {
            cam.state != CameraController.State.CONNECTED -> ""
            cam.listing && shown.isEmpty() -> a.getString(R.string.reading_card)
            cam.files.isEmpty() -> a.getString(R.string.card_empty)
            shown.isEmpty() -> a.getString(R.string.no_matches)
            else -> ""
        }
        empty.visibility = if (empty.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun toggle(f: CamFile) {
        if (app.camera.state != CameraController.State.CONNECTED) return
        if (!selected.remove(f.key)) selected.add(f.key)
        refreshSelection()
        adapter.notifyDataSetChanged()
    }

    private fun selectAll(onlyNew: Boolean) {
        for (f in shown) if (!onlyNew || !f.downloaded) selected.add(f.key)
        refreshSelection()
        adapter.notifyDataSetChanged()
        if (onlyNew && selected.isEmpty()) Toast.makeText(a, a.getString(R.string.all_transferred), Toast.LENGTH_SHORT).show()
    }

    private fun refreshSelection() {
        val connected = app.camera.state == CameraController.State.CONNECTED
        selBar.visibility = if (connected && app.camera.files.isNotEmpty()) View.VISIBLE else View.GONE
        var bytes = 0L
        var n = 0
        for (f in app.camera.files) if (selected.contains(f.key)) {
            n++; if (f.size != 0xFFFFFFFFL) bytes += f.size
        }
        selText.text = if (n == 0) a.getString(R.string.tap_to_select)
        else a.resources.getQuantityString(R.plurals.selected_count, n, n, Fmt.bytes(bytes))
    }

    private fun startDownload() {
        val files = app.camera.files.filter { selected.contains(it.key) }
        if (files.isEmpty()) {
            Toast.makeText(a, a.getString(R.string.select_first), Toast.LENGTH_SHORT).show()
            return
        }
        // oldest first, so the gallery fills in shooting order
        val ordered = files.reversed()
        app.downloads.enqueue(ordered)
        selected.clear()
        refreshSelection()
        adapter.notifyDataSetChanged()
    }

    fun updateDownload() {
        val dm = app.downloads
        val cur = dm.current
        if (dm.active || dm.queuedCount > 0) {
            dlBar.visibility = View.VISIBLE
            dlCancel.visibility = View.VISIBLE
            val idx = minOf(dm.sessionDone + dm.sessionFailed + 1, dm.sessionTotal)
            dlTitle.text = a.getString(R.string.transferring_n_of, idx, dm.sessionTotal) + (if (cur != null) " · ${cur.file.name}" else "")
            val left = dm.sessionBytesTotal - dm.sessionBytesDone
            dlDetail.text = dm.waiting ?: (a.getString(R.string.bytes_of, Fmt.bytes(dm.sessionBytesDone), Fmt.bytes(dm.sessionBytesTotal)) +
                (if (dm.speed > 0) " · " + Fmt.speed(dm.speed) + " · " + Fmt.eta(a, left, dm.speed) else ""))
            dlProgress.visibility = View.VISIBLE
            dlProgress.progress = if (dm.sessionBytesTotal > 0) ((dm.sessionBytesDone * 1000) / dm.sessionBytesTotal).toInt() else 0
        } else if (dm.sessionTotal > 0) {
            dlBar.visibility = View.VISIBLE
            dlCancel.visibility = View.GONE
            dlProgress.visibility = View.GONE
            dlTitle.text = a.getString(R.string.done_n_of, dm.sessionDone, dm.sessionTotal)
            dlDetail.text = dm.lastError?.let { a.getString(R.string.error_x, it) } ?: a.getString(R.string.find_in_gallery)
        } else {
            dlBar.visibility = View.GONE
        }
        // progress overlay on visible cells
        for (i in 0 until grid.childCount) {
            val v = grid.getChildAt(i)
            if (v is ThumbCell) {
                val pos = grid.firstVisiblePosition + i
                if (pos in shown.indices) bindOverlay(v, shown[pos])
                v.invalidate()
            }
        }
    }

    fun hideDownloadSummary() {
        if (!app.downloads.active) dlBar.visibility = View.GONE
    }

    private fun bindOverlay(cell: ThumbCell, f: CamFile) {
        val cur = app.downloads.current
        cell.downloaded = f.downloaded
        cell.selectedState = selected.contains(f.key)
        cell.queued = app.downloads.isQueued(f.key)
        cell.progress = if (cur != null && cur.file.key == f.key && f.size > 0) (cur.bytes.toFloat() / f.size) else -1f
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int) = shown[position].handle.toLong()
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val cell = (convertView as? ThumbCell) ?: ThumbCell(a, pal)
            val f = shown[position]
            cell.badge = when (f.kind) {
                Kind.RAW -> "RAW"
                Kind.HEIF -> "HEIF"
                Kind.VIDEO -> f.ext
                Kind.JPEG -> null
                Kind.OTHER -> f.ext.ifEmpty { "?" }
            }
            cell.badgeColor = when (f.kind) {
                Kind.RAW -> 0xE0C2410C.toInt()
                Kind.HEIF -> 0xE07C3AED.toInt()
                Kind.VIDEO -> 0xE00F766E.toInt()
                else -> 0xCC000000.toInt()
            }
            cell.bottomText = if (f.kind == Kind.VIDEO) Fmt.bytes(f.size) else null
            bindOverlay(cell, f)
            app.images.bindCamera(cell, f)
            cell.invalidate()
            return cell
        }
    }
}
