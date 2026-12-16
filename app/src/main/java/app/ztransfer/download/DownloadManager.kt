package app.ztransfer.download

import android.content.Intent
import app.ztransfer.App
import app.ztransfer.R
import app.ztransfer.camera.CamFile
import app.ztransfer.camera.CameraController
import app.ztransfer.ptp.CancelledException
import app.ztransfer.ptp.PtpCamera
import app.ztransfer.ptp.Reconnect
import app.ztransfer.ptp.StorageWriteException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class DownloadManager(private val app: App) {
    enum class JobState { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

    /** [folder]: DCIM sub-folder of the camera the file comes from. */
    class Job(val file: CamFile, val folder: String) {
        @Volatile
        var state = JobState.QUEUED

        @Volatile
        var bytes = 0L

        @Volatile
        var error: String? = null
    }

    interface Listener {
        fun onDownloadProgress() {}
        fun onDownloadFinished(job: Job) {}
        fun onQueueDone() {}
    }

    private val jobs = ArrayList<Job>()
    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile
    var active = false
        private set

    @Volatile
    var current: Job? = null
        private set

    /** Smoothed transfer rate in bytes/s. */
    @Volatile
    var speed = 0.0
        private set

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var keepPartial = true

    @Volatile
    var sessionTotal = 0
        private set

    @Volatile
    var sessionDone = 0
        private set

    @Volatile
    var sessionFailed = 0
        private set

    @Volatile
    var sessionBytesTotal = 0L
        private set

    @Volatile
    private var sessionBytesFinished = 0L

    @Volatile
    var lastError: String? = null
        private set

    /** Set while the queue waits for the camera to come back after a dropped link. */
    @Volatile
    var waiting: String? = null
        private set

    val sessionBytesDone: Long get() = sessionBytesFinished + (current?.bytes ?: 0L)

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)

    private var lastFire = 0L
    private fun fireProgress(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastFire < 250) return
        lastFire = now
        App.ui { for (l in listeners) l.onDownloadProgress() }
    }

    @Synchronized
    fun isQueued(key: String): Boolean = jobs.any { it.file.key == key && (it.state == JobState.QUEUED || it.state == JobState.RUNNING) }

    fun enqueue(files: List<CamFile>) {
        val folder = app.camera.cameraFolder
        synchronized(this) {
            if (!active) {
                jobs.removeAll { it.state != JobState.QUEUED }
                sessionTotal = 0; sessionDone = 0; sessionFailed = 0
                sessionBytesTotal = 0; sessionBytesFinished = 0
                lastError = null
            }
            for (f in files) {
                if (jobs.any { it.file.key == f.key && (it.state == JobState.QUEUED || it.state == JobState.RUNNING) }) continue
                jobs.add(Job(f, folder))
                sessionTotal++
                if (f.size != 0xFFFFFFFFL) sessionBytesTotal += f.size
            }
        }
        cancelRequested = false
        keepPartial = true
        app.startForegroundService(Intent(app, DownloadService::class.java))
        fireProgress(true)
    }

    fun cancelAll(keepPartial: Boolean) {
        synchronized(this) {
            if (!active && jobs.none { it.state == JobState.QUEUED }) return
            this.keepPartial = keepPartial
            cancelRequested = true
            for (j in jobs) if (j.state == JobState.QUEUED) j.state = JobState.CANCELLED
        }
        fireProgress(true)
    }

    /** Runs on the download service thread until the queue is empty. */
    fun runQueue(onProgress: () -> Unit) {
        active = true
        var endReason: String? = null
        try {
            while (true) {
                if (cancelRequested) break
                val job = synchronized(this) { jobs.firstOrNull { it.state == JobState.QUEUED } } ?: break
                current = job
                job.state = JobState.RUNNING
                speed = 0.0
                fireProgress(true)
                var writer: MediaStoreWriter? = null
                try {
                    val w = MediaStoreWriter.open(app, job.file, job.folder)
                    writer = w
                    job.bytes = w.resumeOffset
                    download(job, w, onProgress)
                    w.finish(job.file.date)
                    app.index.setDone(job.file.key, w.uri)
                    job.file.downloaded = true
                    job.state = JobState.DONE
                    sessionDone++
                    sessionBytesFinished += job.bytes
                } catch (e: CancelledException) {
                    job.state = JobState.CANCELLED
                    if (keepPartial) writer?.closeQuietly() else {
                        writer?.delete()
                        app.index.clearPending(job.file.key)
                    }
                } catch (e: Exception) {
                    writer?.closeQuietly()
                    job.state = JobState.FAILED
                    job.error = CameraController.explain(e)
                    lastError = "${job.file.name}: ${job.error}"
                    sessionFailed++
                    if (e is Reconnect.GaveUpException || e is StorageWriteException || app.camera.camera?.isConnected != true) {
                        // Without a camera (or without storage) the other files would fail the same way.
                        endReason = job.error
                        failRemaining(app.getString(if (e is StorageWriteException) R.string.not_transferred_storage else R.string.connection_interrupted))
                    }
                } finally {
                    waiting = null
                }
                current = null
                App.ui { for (l in listeners) l.onDownloadFinished(job) }
                fireProgress(true)
                onProgress()
            }
        } finally {
            active = false
            current = null
            speed = 0.0
            waiting = null
            app.camera.queueEnded(endReason)
            fireProgress(true)
            App.ui { for (l in listeners) l.onQueueDone() }
        }
    }

    /**
     * Transfers one file. If the Wi-Fi link breaks, it reconnects (see [Reconnect]) and continues
     * at the last byte written, so even a 4 GB video survives short drop-outs.
     */
    private fun download(job: Job, w: MediaStoreWriter, onProgress: () -> Unit) {
        var usedCamera: PtpCamera? = null
        val hooks = object : Reconnect.Hooks {
            override fun isLinkDown(): Boolean {
                val down = app.camera.camera?.isConnected != true
                if (down) {
                    waiting = app.getString(R.string.waiting_for_camera)
                    speed = 0.0
                    fireProgress(true)
                    onProgress()
                }
                return down
            }

            override fun reconnect(attempt: Int, total: Int): Boolean {
                waiting = app.getString(R.string.reconnect_attempt, attempt, total)
                speed = 0.0
                fireProgress(true)
                onProgress()
                return app.camera.reconnectForQueue(attempt, total)
            }

            override fun cancelled() = cancelRequested

            override fun progressMark() = w.position
        }
        Reconnect.run(hooks) {
            val cam = app.camera.camera?.takeIf { it.isConnected } ?: throw IOException("No connection to the camera")
            if (usedCamera != null && usedCamera !== cam) app.camera.verifySameFile(cam, job.file)
            usedCamera = cam
            waiting = null
            val from = w.position
            if (from < 0) throw StorageWriteException(IOException("Unknown file position"))
            job.bytes = from
            var lastB = from
            var lastT = System.currentTimeMillis()
            cam.download(job.file.handle, job.file.size, from, w, { b ->
                job.bytes = b
                val now = System.currentTimeMillis()
                val dt = now - lastT
                if (dt >= 400) {
                    val inst = (b - lastB) * 1000.0 / dt
                    speed = if (speed <= 0.0) inst else speed * 0.6 + inst * 0.4
                    lastT = now
                    lastB = b
                }
                fireProgress(false)
                onProgress()
            }, { cancelRequested })
        }
    }

    private fun failRemaining(msg: String) {
        synchronized(this) {
            for (j in jobs) if (j.state == JobState.QUEUED) {
                j.state = JobState.FAILED
                j.error = msg
                sessionFailed++
            }
        }
        lastError = msg
    }

    val queuedCount: Int @Synchronized get() = jobs.count { it.state == JobState.QUEUED }
}
