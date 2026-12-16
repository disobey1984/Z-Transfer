package app.ztransfer.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.camera.CameraController
import app.ztransfer.camera.PairingRequest
import app.ztransfer.download.DownloadManager

class MainActivity : Activity(), CameraController.Listener, DownloadManager.Listener {
    private val app get() = App.instance
    private lateinit var pal: Palette
    private lateinit var cameraPanel: CameraPanel
    private lateinit var galleryPanel: GalleryPanel
    private lateinit var tabCamera: TextView
    private lateinit var tabGallery: TextView
    private lateinit var side: SidePanel
    private var tab = 0
    private var shownPairing: PairingRequest? = null
    private var isTv = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        Themes.override(newBase)?.let { applyOverrideConfiguration(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = Palette(this)
        actionBar?.title = getString(R.string.app_name)
        actionBar?.setBackgroundDrawable(ColorDrawable(pal.bg))
        actionBar?.elevation = 0f
        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.bg
        if (!pal.night) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }

        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val frame = FrameLayout(this)
        val root = vbox()
        root.setBackgroundColor(pal.bg)
        val tv = Tv.isTv(this)
        isTv = tv
        if (!tv) {
            // take the initial focus so the search fields don't grab it
            root.isFocusable = true
            root.isFocusableInTouchMode = true
        }
        Tv.noRing(root)
        side = SidePanel(this, pal)
        val tabs = hbox()
        tabs.setPadding(dp(12f), dp(2f), dp(12f), dp(4f))
        val seg = hbox()
        seg.background = chipBg(pal, 22f)
        seg.setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        tabCamera = segButton(getString(R.string.camera)) { selectTab(0) }
        tabGallery = segButton(getString(R.string.gallery)) { selectTab(1) }
        seg.addView(tabCamera, lp(0, dp(38f), 1f))
        seg.addView(tabGallery, lp(0, dp(38f), 1f))
        if (tv) {
            // TV remotes usually have no menu key and the action bar overflow is hard to reach
            tabs.addView(seg, lp(0, WRAP, 1f))
            // TV: settings and guide as plain buttons – no menu that might not open
            val settingsBtn = pillButton(getString(R.string.settings), pal, false) { openSettings() }
            tabs.addView(settingsBtn, lp(WRAP, dp(46f)).apply { leftMargin = dp(10f) })
            val helpBtn = pillButton(getString(R.string.guide), pal, false) { Dialogs.help(this) }
            tabs.addView(helpBtn, lp(WRAP, dp(46f)).apply { leftMargin = dp(8f) })
        } else tabs.addView(seg, lp(MATCH, WRAP))
        root.addView(tabs, lp(MATCH, WRAP))

        val content = FrameLayout(this)
        cameraPanel = CameraPanel(this, pal, side)
        galleryPanel = GalleryPanel(this, pal, side)
        content.addView(cameraPanel, FrameLayout.LayoutParams(MATCH, MATCH))
        content.addView(galleryPanel, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(content, lp(MATCH, 0, 1f))
        frame.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(side, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(frame)
        Tv.attachFocusRing(window)
        if (tv) tabCamera.requestFocus() else root.requestFocus()

        tab = savedInstanceState?.getInt("tab", 0) ?: 0
        selectTab(tab)
        askPermissions()
        if (!app.settings.helpShown) Dialogs.help(this)
    }

    private fun segButton(text: String, onClick: () -> Unit): TextView {
        val t = label(text, 15f, pal.text, bold = true)
        t.gravity = android.view.Gravity.CENTER
        t.setOnClickListener { onClick() }
        return t
    }

    private fun selectTab(i: Int) {
        if (::side.isInitialized && side.isOpen) side.close()
        tab = i
        cameraPanel.visibility = if (i == 0) View.VISIBLE else View.GONE
        galleryPanel.visibility = if (i == 1) View.VISIBLE else View.GONE
        for ((idx, t) in listOf(tabCamera, tabGallery).withIndex()) {
            val sel = idx == i
            t.background = when {
                !sel -> null
                pal.black -> rounded(pal.card, dpf(19f), maxOf(1, dp(1f)), pal.accent)
                else -> rounded(pal.card, dpf(19f))
            }
            t.elevation = if (sel) dpf(2f) else 0f
            t.setTextColor(if (sel) pal.text else pal.text2)
        }
        if (i == 1) {
            galleryPanel.reload()
            cameraPanel.hideDownloadSummary()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onResume() {
        super.onResume()
        app.camera.addListener(this)
        app.downloads.addListener(this)
        galleryPanel.attach()
        cameraPanel.updateState()
        cameraPanel.updateFiles()
        cameraPanel.updateDownload()
        if (tab == 1) galleryPanel.reload()
        app.camera.pendingPairing?.let { onPairingRequest(it) }
    }

    override fun onPause() {
        super.onPause()
        app.camera.removeListener(this)
        app.downloads.removeListener(this)
        galleryPanel.detach()
    }

    @Deprecated("still the simplest way for a framework Activity")
    override fun onBackPressed() {
        if (side.isOpen) side.close() else super.onBackPressed()
    }

    private fun askPermissions() {
        if (app.settings.permissionsAsked) return
        val wanted = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
            wanted.add(Manifest.permission.READ_MEDIA_IMAGES)
            wanted.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            wanted.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        app.settings.permissionsAsked = true
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        galleryPanel.reload()
    }

    /**
     * TV: the ⋮ button opens its own list. openOptionsMenu() does nothing on many Android TV
     * devices because their theme has no action bar.
     */
    private fun showTvMenu() {
        val d = android.app.AlertDialog.Builder(this)
            .setItems(arrayOf(getString(R.string.settings), getString(R.string.guide))) { _, which ->
                if (which == 0) openSettings() else Dialogs.help(this)
            }
            .create()
        Themes.style(d, pal)
        d.show()
        d.window?.let { Tv.attachFocusRing(it) }
    }

    private fun openSettings() {
        Dialogs.settings(this) { restyle -> if (restyle) recreate() else cameraPanel.updateState() }
    }

    /** TV remotes with a menu key open the same list as the ⋮ button. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (isTv && event.keyCode == android.view.KeyEvent.KEYCODE_MENU) {
            if (event.action == android.view.KeyEvent.ACTION_UP) showTvMenu()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // TV: no action-bar overflow (it cannot be opened on many TVs) – the ⋮ button replaces it
        if (isTv) return false
        menu.add(0, 1, 0, getString(R.string.guide))
        menu.add(0, 2, 1, getString(R.string.settings))
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> Dialogs.help(this)
            2 -> openSettings()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // ---- camera ----
    override fun onCameraState() = cameraPanel.updateState()

    override fun onCameraFiles() {
        cameraPanel.updateFiles()
        cameraPanel.updateState()
    }

    override fun onPairingRequest(req: PairingRequest) {
        if (shownPairing === req || req.answered) return
        shownPairing = req
        if (tab != 0) selectTab(0)
        Dialogs.pairing(this, req)
    }

    // ---- downloads ----
    override fun onDownloadProgress() = cameraPanel.updateDownload()

    override fun onDownloadFinished(job: DownloadManager.Job) {
        cameraPanel.updateDownload()
        if (tab == 1) galleryPanel.reload()
    }

    override fun onQueueDone() {
        cameraPanel.updateDownload()
        cameraPanel.updateFiles()
        galleryPanel.reload()
    }
}
