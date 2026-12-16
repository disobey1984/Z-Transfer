package app.ztransfer.download

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.os.PowerManager
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.ui.MainActivity
import app.ztransfer.ui.Fmt

/** Foreground service that keeps the transfer running with the screen off. */
class DownloadService : Service() {
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            App.instance.downloads.cancelAll(keepPartial = false)
            return START_NOT_STICKY
        }
        startForeground(NOTIF_ID, build(getString(R.string.notif_starting), "", -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (worker == null) {
            val pm = getSystemService(PowerManager::class.java)
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ztransfer:download")
            wl.setReferenceCounted(false)
            wl.acquire(6 * 60 * 60 * 1000L)
            wakeLock = wl
            val t = Thread({
                val dm = App.instance.downloads
                try {
                    dm.runQueue { updateProgress(false) }
                } finally {
                    App.ui { finishService() }
                }
            }, "downloads")
            worker = t
            t.start()
        }
        return START_NOT_STICKY
    }

    private fun updateProgress(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 1000) return
        lastNotify = now
        val dm = App.instance.downloads
        val cur = dm.current
        val title = getString(R.string.notif_file_n_of, minOf(dm.sessionDone + dm.sessionFailed + 1, dm.sessionTotal), dm.sessionTotal) +
            (if (cur != null) " · ${cur.file.name}" else "")
        val text = dm.waiting ?: (getString(R.string.bytes_of, Fmt.bytes(dm.sessionBytesDone), Fmt.bytes(dm.sessionBytesTotal)) +
            (if (dm.speed > 0) " · " + Fmt.speed(dm.speed) else ""))
        val pct = if (dm.sessionBytesTotal > 0) ((dm.sessionBytesDone * 1000) / dm.sessionBytesTotal).toInt() else -1
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(title, text, pct))
    }

    private fun finishService() {
        val dm = App.instance.downloads
        stopForeground(STOP_FOREGROUND_REMOVE)
        val nm = getSystemService(NotificationManager::class.java)
        if (dm.sessionTotal > 0) {
            val text = when {
                dm.sessionFailed > 0 -> getString(R.string.notif_done_failed, dm.sessionDone, dm.sessionFailed)
                else -> resources.getQuantityString(R.plurals.notif_done, dm.sessionDone, dm.sessionDone)
            }
            val n = Notification.Builder(this, App.CHANNEL_DOWNLOADS)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(getString(R.string.notif_finished))
                .setContentText(text)
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIF_DONE_ID, n)
        }
        try {
            wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        worker = null
        if (dm.queuedCount > 0) {
            // New files were queued while the last run was ending: start a new run.
            startForegroundService(Intent(this, DownloadService::class.java))
            return
        }
        stopSelf()
    }

    private fun openApp(): PendingIntent {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun build(title: String, text: String, permille: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = Notification.Builder(this, App.CHANNEL_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), getString(R.string.cancel), cancel
                ).build()
            )
        if (permille < 0) b.setProgress(0, 0, true) else b.setProgress(1000, permille, false)
        return b.build()
    }

    override fun onDestroy() {
        try {
            wakeLock?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "app.ztransfer.CANCEL"
        const val NOTIF_ID = 42
        const val NOTIF_DONE_ID = 43
    }
}
