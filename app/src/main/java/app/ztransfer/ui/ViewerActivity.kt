package app.ztransfer.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.camera.Kind
import app.ztransfer.local.LocalItem
import java.util.concurrent.Executors

/** Full-screen viewer: swipe between files, pinch/double-tap zoom (up to 100 %+), videos open the player. */
class ViewerActivity : Activity() {
    companion object {
        /** Set by the gallery before starting (too big for an Intent). */
        var items: List<LocalItem> = emptyList()
        private const val REQ_DELETE = 7
        private const val REQ_DELETE_LEGACY = 8
    }

    private val app get() = App.instance
    private lateinit var list: MutableList<LocalItem>
    private var index = 0
    private lateinit var photo: PhotoView
    private lateinit var playBtn: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var subText: TextView
    private lateinit var noteText: TextView
    private var barsVisible = true
    private val exec = Executors.newSingleThreadExecutor()
    private var loadToken = 0
    private var pendingDelete: LocalItem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = ArrayList(items)
        if (list.isEmpty()) {
            finish(); return
        }
        index = (savedInstanceState?.getInt("index") ?: intent.getIntExtra("index", 0)).coerceIn(0, list.size - 1)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        photo = PhotoView(this)
        root.addView(photo, FrameLayout.LayoutParams(MATCH, MATCH))

        playBtn = TextView(this)
        playBtn.text = "▶"
        playBtn.textSize = 34f
        playBtn.setTextColor(Color.WHITE)
        playBtn.gravity = Gravity.CENTER
        playBtn.setPadding(dp(6f), 0, 0, dp(2f))
        playBtn.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()); setStroke(dp(2f), Color.WHITE) }
        playBtn.setOnClickListener { playCurrent() }
        root.addView(playBtn, FrameLayout.LayoutParams(dp(84f), dp(84f), Gravity.CENTER))

        // top bar
        topBar = hbox()
        topBar.setBackgroundColor(0x99000000.toInt())
        topBar.setPadding(dp(4f), dp(6f), dp(12f), dp(8f))
        val back = iconButton(android.R.drawable.ic_menu_revert) { finish() }
        topBar.addView(back, lp(dp(48f), dp(48f)))
        val titles = vbox()
        titleText = label("", 16f, Color.WHITE, bold = true)
        subText = label("", 12.5f, 0xFFCCCCCC.toInt())
        titles.addView(titleText)
        titles.addView(subText)
        topBar.addView(titles, lp(0, WRAP, 1f))
        root.addView(topBar, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        // bottom bar
        bottomBar = vbox()
        bottomBar.setBackgroundColor(0x99000000.toInt())
        noteText = label("", 12.5f, 0xFFFFD27A.toInt())
        noteText.setPadding(dp(16f), dp(8f), dp(16f), 0)
        bottomBar.addView(noteText)
        val actions = hbox()
        actions.setPadding(0, dp(4f), 0, dp(10f))
        actions.addView(action(getString(R.string.info), android.R.drawable.ic_menu_info_details) { showInfo() }, lp(0, WRAP, 1f))
        actions.addView(action(getString(R.string.share), android.R.drawable.ic_menu_share) { share() }, lp(0, WRAP, 1f))
        actions.addView(action(getString(R.string.open_with), android.R.drawable.ic_menu_view) { openWith() }, lp(0, WRAP, 1f))
        actions.addView(action(getString(R.string.delete), android.R.drawable.ic_menu_delete) { delete() }, lp(0, WRAP, 1f))
        bottomBar.addView(actions)
        root.addView(bottomBar, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))

        root.setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val top = insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            val bottom = insets.systemWindowInsetBottom
            topBar.setPadding(dp(4f), dp(6f) + top, dp(12f), dp(8f))
            bottomBar.setPadding(0, 0, 0, bottom)
            insets
        }
        @Suppress("DEPRECATION")
        root.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        setContentView(root)

        photo.onTap = { toggleBars() }
        photo.onSwipe = { dir -> go(dir) }
        // remote control: the photo holds the focus, arrows switch pictures
        photo.isFocusable = true
        Tv.noRing(photo)
        Tv.attachFocusRing(window)
        photo.requestFocus()
        show(0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("index", index)
    }

    private fun iconButton(res: Int, onClick: () -> Unit): ImageView {
        val iv = ImageView(this)
        iv.setImageResource(res)
        iv.setColorFilter(Color.WHITE)
        iv.scaleType = ImageView.ScaleType.CENTER
        iv.background = rippleBg(0x00000000, dpf(24f), 0x44FFFFFF)
        iv.setOnClickListener { onClick() }
        return iv
    }

    private fun action(text: String, res: Int, onClick: () -> Unit): View {
        val box = vbox()
        box.gravity = Gravity.CENTER
        val iv = ImageView(this)
        iv.setImageResource(res)
        iv.setColorFilter(Color.WHITE)
        box.addView(iv, lp(dp(28f), dp(28f)))
        box.addView(label(text, 12f, Color.WHITE).apply { gravity = Gravity.CENTER })
        box.setPadding(0, dp(6f), 0, dp(4f))
        box.background = rippleBg(0x00000000, dpf(12f), 0x44FFFFFF)
        box.setOnClickListener { onClick() }
        return box
    }

    private val current: LocalItem get() = list[index]

    /**
     * Remote control. On the picture: left/right = previous/next (or move around when zoomed),
     * OK = zoom (videos: play), up/down = buttons. On the buttons the arrows move between them;
     * leaving the bars returns to the picture. Back = zoom out, then close.
     */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e)
        val focus = currentFocus
        val onPhoto = focus == null || focus === photo
        val k = e.keyCode
        when (k) {
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_PAGE_DOWN -> {
                go(1); return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_PAGE_UP -> {
                go(-1); return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (current.isVideo && e.repeatCount == 0) playCurrent()
                return true
            }
        }
        if (onPhoto) {
            when (k) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val dir = if (k == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                    if (photo.isZoomed) photo.panStep(dir.toFloat(), 0f)
                    else if (e.repeatCount % 3 == 0) go(dir)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val dir = if (k == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                    if (photo.isZoomed) {
                        photo.panStep(0f, dir.toFloat()); return true
                    }
                    if (!barsVisible) toggleBars()
                    val target: View? = if (dir > 0) bottomBar.findFocus() ?: firstFocusable(bottomBar) else firstFocusable(topBar)
                    target?.requestFocus()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (e.repeatCount == 0) {
                        if (current.isVideo) playCurrent() else photo.toggleZoomCenter()
                    }
                    return true
                }
            }
        } else if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
            // leaving the top or bottom bar goes back to the picture
            val dir = if (k == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN
            val next = focus?.focusSearch(dir)
            val jumps = (isIn(focus, bottomBar) && isIn(next, topBar)) || (isIn(focus, topBar) && isIn(next, bottomBar))
            if (next == null || next === playBtn || jumps) {
                photo.requestFocus()
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun isIn(v: View?, parent: View): Boolean {
        var p: Any? = v
        while (p is View) {
            if (p === parent) return true
            p = p.parent
        }
        return false
    }

    private fun firstFocusable(group: View): View? {
        val l = ArrayList<View>()
        group.addFocusables(l, View.FOCUS_DOWN)
        return l.firstOrNull()
    }

    @Deprecated("still the simplest way for a framework Activity")
    override fun onBackPressed() {
        if (::photo.isInitialized && photo.isZoomed) photo.resetZoom()
        else super.onBackPressed()
    }

    private fun go(dir: Int) {
        val ni = index + dir
        if (ni < 0 || ni >= list.size) {
            photo.animateDragBack()
            return
        }
        index = ni
        val w = photo.width.toFloat()
        // slide out, swap, slide in
        photo.animate().translationX(-dir * w * 0.35f).alpha(0f).setDuration(120).withEndAction {
            photo.resetDrag()
            show(dir)
            photo.translationX = dir * w * 0.35f
            photo.animate().translationX(0f).alpha(1f).setDuration(160).start()
        }.start()
    }

    private fun show(@Suppress("UNUSED_PARAMETER") dir: Int) {
        val item = current
        val token = ++loadToken
        titleText.text = item.name
        subText.text = "${index + 1} / ${list.size} · " + Fmt.date(item.dateTaken) + " · " + Fmt.bytes(item.size)
        noteText.text = ""
        noteText.visibility = View.GONE
        playBtn.visibility = if (item.isVideo) View.VISIBLE else View.GONE
        photo.zoomEnabled = !item.isVideo
        // placeholder: grid thumbnail
        val thumb = app.images.cached(app.images.localKey(item))
        if (thumb != null) {
            val (w, h) = guessSize(item, thumb.width, thumb.height)
            photo.setImage(thumb, w, h, null)
        } else photo.clear()
        val maxEdge = minOf(4096, maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 2)
        exec.execute {
            if (token != loadToken) return@execute
            val full = try {
                Decoders.full(this, item, maxEdge)
            } catch (e: Throwable) {
                null
            }
            App.main.post {
                if (token != loadToken || isFinishing) return@post
                if (full == null) {
                    noteText.text = getString(R.string.cannot_display)
                    noteText.visibility = View.VISIBLE
                    return@post
                }
                photo.setImage(full.bitmap, full.fullW, full.fullH, full.region, keepTransform = false)
                val note = when {
                    item.isVideo -> getString(R.string.video_tap_play, Fmt.duration(item.durationMs))
                    full.note == Decoders.NOTE_HEIF_OK -> null
                    else -> full.note
                }
                if (!note.isNullOrEmpty()) {
                    noteText.text = note
                    noteText.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun guessSize(item: LocalItem, tw: Int, th: Int): Pair<Int, Int> {
        // Keep the thumbnail's aspect ratio (MediaStore width/height ignore EXIF rotation).
        return Pair(tw, th)
    }

    private fun toggleBars() {
        barsVisible = !barsVisible
        val v = if (barsVisible) View.VISIBLE else View.GONE
        topBar.visibility = v
        bottomBar.visibility = v
        if (!barsVisible) photo.requestFocus()
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController
            if (c != null) {
                if (barsVisible) c.show(WindowInsets.Type.systemBars()) else {
                    c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    c.hide(WindowInsets.Type.systemBars())
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (barsVisible)
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            else View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    private fun playCurrent() {
        val item = current
        startActivity(Intent(this, PlayerActivity::class.java).setData(item.uri).putExtra("name", item.name))
    }

    private fun share() {
        val item = current
        val i = Intent(Intent.ACTION_SEND)
        i.type = item.mime.ifEmpty { "*/*" }
        i.putExtra(Intent.EXTRA_STREAM, item.uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, getString(R.string.share)))
    }

    private fun openWith() {
        val item = current
        val i = Intent(Intent.ACTION_VIEW)
        i.setDataAndType(item.uri, item.mime.ifEmpty { "*/*" })
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(i, getString(R.string.open_with)))
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.no_app), Toast.LENGTH_SHORT).show()
        }
    }

    private fun delete() {
        val item = current
        if (Build.VERSION.SDK_INT >= 30) {
            pendingDelete = item
            try {
                val pi = MediaStore.createDeleteRequest(contentResolver, listOf(item.uri))
                startIntentSenderForResult(pi.intentSender, REQ_DELETE, null, 0, 0, 0)
            } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.delete_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
            }
        } else {
            Dialogs.confirm(this, getString(R.string.delete_confirm, item.name), getString(R.string.delete)) { deleteLegacy(item) }
        }
    }

    private fun deleteLegacy(item: LocalItem) {
        try {
            contentResolver.delete(item.uri, null, null)
            removed(item)
        } catch (e: RecoverableSecurityException) {
            pendingDelete = item
            startIntentSenderForResult(e.userAction.actionIntent.intentSender, REQ_DELETE_LEGACY, null, 0, 0, 0)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.delete_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val item = pendingDelete ?: return
        pendingDelete = null
        if (resultCode != RESULT_OK) return
        if (requestCode == REQ_DELETE) removed(item)
        else if (requestCode == REQ_DELETE_LEGACY) deleteLegacy(item)
    }

    private fun removed(item: LocalItem) {
        app.index.forgetUri(item.uri)
        val pos = list.indexOf(item)
        if (pos >= 0) list.removeAt(pos)
        items = list
        if (list.isEmpty()) {
            finish(); return
        }
        index = index.coerceAtMost(list.size - 1)
        show(0)
        Toast.makeText(this, getString(R.string.deleted), Toast.LENGTH_SHORT).show()
    }

    private fun showInfo() {
        val item = current
        exec.execute {
            val rows = ArrayList<Pair<String, String>>()
            val loc = java.util.Locale.getDefault()
            rows.add(Pair(getString(R.string.info_file), item.name))
            rows.add(Pair(getString(R.string.info_size), Fmt.bytes(item.size)))
            rows.add(Pair(getString(R.string.info_taken), Fmt.date(item.dateTaken)))
            rows.add(Pair(getString(R.string.info_type), item.mime))
            if (item.isVideo) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(this, item.uri)
                    val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                    val br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0
                    val fps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    rows.add(Pair(getString(R.string.resolution), "$w × $h"))
                    rows.add(Pair(getString(R.string.info_duration), Fmt.duration(dur)))
                    if (br > 0) rows.add(Pair(getString(R.string.info_bitrate), "${br / 1_000_000} Mbit/s"))
                    if (!fps.isNullOrEmpty()) rows.add(Pair(getString(R.string.info_frame_rate), fps))
                } catch (_: Exception) {
                } finally {
                    try {
                        r.release()
                    } catch (_: Exception) {
                    }
                }
            } else {
                try {
                    contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
                        val e = ExifInterface(pfd.fileDescriptor)
                        fun t(tag: String) = e.getAttribute(tag) ?: ""
                        val model = t(ExifInterface.TAG_MODEL)
                        rows.add(Pair(getString(R.string.camera), model))
                        rows.add(Pair(getString(R.string.lens), t("LensModel")))
                        val fl = e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
                        if (fl > 0) rows.add(Pair(getString(R.string.focal_length), String.format(loc, "%.0f mm", fl)))
                        val fn = e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
                        if (fn > 0) rows.add(Pair(getString(R.string.aperture), String.format(loc, "f/%.1f", fn)))
                        val et = e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                        if (et > 0) rows.add(Pair(getString(R.string.info_exposure), if (et >= 1) String.format(loc, "%.1f s", et) else "1/${Math.round(1 / et)} s"))
                        val iso = t(ExifInterface.TAG_ISO_SPEED_RATINGS)
                        if (iso.isNotEmpty()) rows.add(Pair("ISO", iso))
                        val w = e.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                        val h = e.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                        if (w > 0 && h > 0 && item.kind != Kind.RAW) rows.add(Pair(getString(R.string.info_pixels), "$w × $h"))
                    }
                } catch (_: Exception) {
                }
            }
            App.main.post { if (!isFinishing) Dialogs.info(this, getString(R.string.details), rows) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        loadToken++
        if (::photo.isInitialized) photo.release()
        exec.shutdown()
    }
}
