package app.ztransfer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.ztransfer.camera.CameraController
import app.ztransfer.camera.WifiLink
import app.ztransfer.download.DownloadManager
import app.ztransfer.local.LocalIndex
import app.ztransfer.local.MetaIndex
import app.ztransfer.ui.ImageLoader

class App : Application() {
    lateinit var settings: Settings
        private set
    lateinit var wifi: WifiLink
        private set
    lateinit var camera: CameraController
        private set
    lateinit var downloads: DownloadManager
        private set
    lateinit var index: LocalIndex
        private set
    lateinit var images: ImageLoader
        private set
    lateinit var meta: MetaIndex
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        index = LocalIndex(this)
        wifi = WifiLink(this)
        camera = CameraController(this)
        downloads = DownloadManager(this)
        images = ImageLoader(this)
        meta = MetaIndex(this)
        createChannel()
    }

    /** (Re)creates the notification channel; its name follows the app language. */
    fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL_DOWNLOADS, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        ch.description = getString(R.string.notif_channel_desc)
        nm.createNotificationChannel(ch)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        createChannel()
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"

        lateinit var instance: App
            private set

        val main = Handler(Looper.getMainLooper())

        fun ui(r: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) r() else main.post { r() }
        }

        val isAtLeast33: Boolean get() = Build.VERSION.SDK_INT >= 33
    }
}
