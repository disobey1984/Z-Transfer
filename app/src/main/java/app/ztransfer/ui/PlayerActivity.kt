package app.ztransfer.ui

import android.app.Activity
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.media.MovAudio
import app.ztransfer.media.PatchedDataSource
import app.ztransfer.media.PcmAudioPlayer
import java.io.FileInputStream
import kotlin.math.abs

/**
 * Video player. MP4/AAC goes straight to MediaPlayer. For MOV with PCM audio (Nikon: 24-bit LPCM)
 * the audio track is hidden from MediaPlayer and played by PcmAudioPlayer, kept in sync.
 */
class PlayerActivity : Activity(), SurfaceHolder.Callback {
    private var mp: MediaPlayer? = null
    private var pcm: PcmAudioPlayer? = null
    private lateinit var surface: SurfaceView
    private lateinit var container: FrameLayout
    private lateinit var controls: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var playPause: TextView
    private lateinit var seek: SeekBar
    private lateinit var timeText: TextView
    private lateinit var info: TextView
    private var prepared = false
    private var surfaceReady = false
    private var videoW = 0
    private var videoH = 0
    private var duration = 0
    private var userSeeking = false
    private var resumeAt = 0
    private var wasPlaying = true
    private var audioFocus: AudioFocusRequest? = null
    private var lastSyncCheck = 0L

    private val tick = object : Runnable {
        override fun run() {
            updateTime()
            syncAudio()
            App.main.postDelayed(this, 250)
        }
    }
    private val hideControls = Runnable { setControlsVisible(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        container = FrameLayout(this)
        container.setBackgroundColor(Color.BLACK)
        surface = SurfaceView(this)
        surface.holder.addCallback(this)
        surface.keepScreenOn = true
        container.addView(surface, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
        container.setOnClickListener { setControlsVisible(controls.visibility != View.VISIBLE) }

        topBar = hbox()
        topBar.setBackgroundColor(0x88000000.toInt())
        topBar.setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        val title = label(intent.getStringExtra("name") ?: getString(R.string.type_video), 15f, Color.WHITE, bold = true)
        topBar.addView(title, lp(0, WRAP, 1f))
        info = label("", 12f, 0xFFCCCCCC.toInt())
        topBar.addView(info, lp(WRAP, WRAP))
        container.addView(topBar, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        controls = hbox()
        controls.setBackgroundColor(0x88000000.toInt())
        controls.setPadding(dp(8f), dp(6f), dp(16f), dp(10f))
        playPause = label("❚❚", 20f, Color.WHITE, bold = true)
        playPause.gravity = Gravity.CENTER
        playPause.background = rippleBg(0x00000000, dpf(24f), 0x44FFFFFF)
        playPause.setOnClickListener { togglePlay() }
        controls.addView(playPause, lp(dp(52f), dp(52f)))
        seek = SeekBar(this)
        seek.max = 1000
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) timeText.text = Fmt.duration(p.toLong() * duration / 1000) + " / " + Fmt.duration(duration.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                userSeeking = true
                App.main.removeCallbacks(hideControls)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                userSeeking = false
                seekTo((seek.progress.toLong() * duration / 1000).toInt())
                scheduleHide()
            }
        })
        controls.addView(seek, lp(0, WRAP, 1f))
        timeText = label("0:00 / 0:00", 13f, Color.WHITE)
        controls.addView(timeText, lp(WRAP, WRAP))
        container.addView(controls, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        container.setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            topBar.setPadding(dp(16f), dp(12f) + insets.systemWindowInsetTop, dp(16f), dp(12f))
            @Suppress("DEPRECATION")
            controls.setPadding(dp(8f), dp(6f), dp(16f), dp(10f) + insets.systemWindowInsetBottom)
            insets
        }
        @Suppress("DEPRECATION")
        container.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        setContentView(container)
        resumeAt = savedInstanceState?.getInt("pos", 0) ?: 0
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pos", mp?.currentPosition ?: resumeAt)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        val p = mp
        if (p == null) openPlayer() else p.setDisplay(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        try {
            mp?.setDisplay(null)
        } catch (_: Exception) {
        }
    }

    private fun openPlayer() {
        val uri: Uri = intent.data ?: run { finish(); return }
        val p = MediaPlayer()
        mp = p
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        var softwareAudio: MovAudio? = null
        try {
            val name = intent.getStringExtra("name") ?: ""
            if (name.endsWith(".MOV", true) || name.endsWith(".MP4", true) || name.endsWith(".M4V", true)) {
                contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).channel.use { ch -> softwareAudio = MovAudio.parse(ch) }
                }
            }
        } catch (_: Exception) {
            softwareAudio = null
        }
        val sa = softwareAudio
        try {
            if (sa != null && sa.needsSoftwarePcm) {
                val pfdVideo = contentResolver.openFileDescriptor(uri, "r")!!
                p.setDataSource(PatchedDataSource(pfdVideo, sa.trakTypeOffset, "free".toByteArray(Charsets.US_ASCII)))
                pcm = PcmAudioPlayer(contentResolver.openFileDescriptor(uri, "r")!!, sa)
                info.text = getString(R.string.audio_pcm, sa.bitsPerSample)
            } else {
                p.setDataSource(this, uri)
            }
        } catch (e: Exception) {
            showError(getString(R.string.video_open_failed, e.message ?: ""))
            return
        }
        p.setDisplay(surface.holder)
        p.setScreenOnWhilePlaying(true)
        p.setOnVideoSizeChangedListener { _, w, h ->
            videoW = w; videoH = h
            layoutSurface()
        }
        p.setOnPreparedListener {
            prepared = true
            duration = it.duration
            if (resumeAt > 0) it.seekTo(resumeAt.toLong(), MediaPlayer.SEEK_CLOSEST)
            if (wasPlaying) play() else updateTime()
            scheduleHide()
        }
        p.setOnCompletionListener {
            pcm?.stop()
            playPause.text = "▶"
            setControlsVisible(true)
        }
        p.setOnSeekCompleteListener {
            if (it.isPlaying) pcm?.start(it.currentPosition.toLong())
        }
        p.setOnErrorListener { _, what, extra ->
            showError(getString(R.string.video_unsupported, what, extra))
            true
        }
        try {
            p.prepareAsync()
        } catch (e: Exception) {
            showError(getString(R.string.video_open_failed, e.message ?: ""))
        }
    }

    private fun showError(msg: String) {
        info.text = ""
        val t = label(msg, 15f, Color.WHITE)
        t.gravity = Gravity.CENTER
        t.setPadding(dp(32f), dp(32f), dp(32f), dp(32f))
        container.addView(t, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
        setControlsVisible(true)
    }

    private fun layoutSurface() {
        if (videoW <= 0 || videoH <= 0) return
        val cw = container.width
        val ch = container.height
        if (cw == 0 || ch == 0) {
            container.post { layoutSurface() }
            return
        }
        val s = minOf(cw.toFloat() / videoW, ch.toFloat() / videoH)
        val lpS = FrameLayout.LayoutParams((videoW * s).toInt(), (videoH * s).toInt(), Gravity.CENTER)
        surface.layoutParams = lpS
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        container.post { layoutSurface() }
    }

    private fun play() {
        val p = mp ?: return
        if (!prepared) {
            wasPlaying = true; return
        }
        requestFocus()
        p.start()
        pcm?.start(p.currentPosition.toLong())
        lastSyncCheck = System.currentTimeMillis()
        playPause.text = "❚❚"
        App.main.removeCallbacks(tick)
        App.main.post(tick)
    }

    private fun pause() {
        val p = mp ?: return
        if (prepared && p.isPlaying) p.pause()
        pcm?.stop()
        playPause.text = "▶"
        updateTime()
    }

    private fun togglePlay() {
        val p = mp ?: return
        if (prepared && p.isPlaying) {
            pause(); wasPlaying = false
        } else {
            wasPlaying = true; play()
        }
        scheduleHide()
    }

    private var seekTarget = -1
    private var seekTargetAt = 0L

    /** Jump by [deltaMs]; repeated presses add up even while the previous seek is still running. */
    private fun seekBy(deltaMs: Int) {
        val p = mp ?: return
        if (!prepared || duration <= 0) return
        val now = System.currentTimeMillis()
        val from = if (seekTarget >= 0 && now - seekTargetAt < 1500) seekTarget else p.currentPosition
        val to = (from + deltaMs).coerceIn(0, maxOf(0, duration - 500))
        seekTarget = to
        seekTargetAt = now
        seekTo(to)
        seek.progress = (to.toLong() * 1000 / duration).toInt()
        timeText.text = Fmt.duration(to.toLong()) + " / " + Fmt.duration(duration.toLong())
    }

    /**
     * Remote control: OK / play-pause = play or pause, left/right = 10 s back/forward,
     * rewind/fast-forward = 30 s, up/down = show the controls, Back = close.
     */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (down && e.repeatCount == 0) {
                    togglePlay(); setControlsVisible(true)
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (down && e.repeatCount == 0 && mp?.isPlaying != true) togglePlay()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down && e.repeatCount == 0 && mp?.isPlaying == true) {
                    togglePlay(); setControlsVisible(true)
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                if (down) finish()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down && e.repeatCount % 4 == 0) {
                    val step = when (e.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> -10_000
                        KeyEvent.KEYCODE_DPAD_RIGHT -> 10_000
                        KeyEvent.KEYCODE_MEDIA_REWIND -> -30_000
                        else -> 30_000
                    }
                    seekBy(step)
                    setControlsVisible(true)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) setControlsVisible(true)
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun seekTo(ms: Int) {
        val p = mp ?: return
        if (!prepared) return
        pcm?.stop()
        p.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    /** Restart the PCM stream if it drifted away from the picture. */
    private fun syncAudio() {
        val a = pcm ?: return
        val p = mp ?: return
        if (!prepared || !p.isPlaying) return
        val now = System.currentTimeMillis()
        if (now - a.startedAt < 1500 || now - lastSyncCheck < 1000) return
        lastSyncCheck = now
        val ap = a.positionMs()
        val vp = p.currentPosition.toLong()
        if (ap >= 0 && abs(ap - vp) > 180) a.start(vp)
    }

    private fun updateTime() {
        val p = mp ?: return
        if (!prepared || userSeeking) return
        val pos = p.currentPosition
        if (duration > 0) seek.progress = (pos.toLong() * 1000 / duration).toInt()
        timeText.text = Fmt.duration(pos.toLong()) + " / " + Fmt.duration(duration.toLong())
    }

    private fun setControlsVisible(v: Boolean) {
        val vis = if (v) View.VISIBLE else View.GONE
        controls.visibility = vis
        topBar.visibility = vis
        @Suppress("DEPRECATION")
        container.systemUiVisibility = if (v)
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        else View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        if (v) scheduleHide()
    }

    private fun scheduleHide() {
        App.main.removeCallbacks(hideControls)
        if (mp?.isPlaying == true) App.main.postDelayed(hideControls, 3000)
    }

    private fun requestFocus() {
        val am = getSystemService(AudioManager::class.java)
        if (audioFocus == null) {
            audioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) App.ui { pause() }
                }
                .build()
        }
        audioFocus?.let { am.requestAudioFocus(it) }
    }

    override fun onPause() {
        super.onPause()
        val p = mp
        if (p != null && prepared) {
            wasPlaying = p.isPlaying
            resumeAt = p.currentPosition
        }
        pause()
        App.main.removeCallbacks(tick)
    }

    override fun onResume() {
        super.onResume()
        if (prepared && wasPlaying) play()
    }

    override fun onDestroy() {
        super.onDestroy()
        App.main.removeCallbacks(tick)
        App.main.removeCallbacks(hideControls)
        try {
            pcm?.release()
        } catch (_: Exception) {
        }
        pcm = null
        try {
            mp?.release()
        } catch (_: Exception) {
        }
        mp = null
        audioFocus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
    }
}
