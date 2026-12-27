package net.mediasniff.android.engine

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.mediasniff.android.MainActivity
import net.mediasniff.android.MediaSniffApp
import net.mediasniff.android.R
import net.mediasniff.android.core.DownloadEngineMode
import net.mediasniff.android.core.DownloadStatus
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.ErrorType
import net.mediasniff.android.core.Protocol
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground Service (dataSync) executing yt-dlp and direct HTTP downloads reliably
 * even when the user switches apps or locks the screen.
 */
class DownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelledJobs = ConcurrentHashMap.newKeySet<String>()
    private val activeJobIds = ConcurrentHashMap.newKeySet<String>()

    private lateinit var app: MediaSniffApp
    private lateinit var notificationManager: NotificationManager
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        app = application as MediaSniffApp
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                val task = app.registry.consumePendingTask(jobId) ?: return START_NOT_STICKY
                promoteToForeground(task.title)
                startTask(task)
            }
            ACTION_CANCEL -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                cancelledJobs.add(jobId)
                app.downloadEngine.cancel(jobId)
                app.directDownloader.cancel(jobId)
                app.registry.updateTask(
                    jobId = jobId,
                    status = DownloadStatus.CANCELLED,
                    statusLine = "Cancelled",
                    errorType = ErrorType.CANCELLED
                )
            }
        }
        return START_NOT_STICKY
    }

    private fun startTask(task: DownloadTask) {
        activeJobIds.add(task.id)
        acquireWakeLock()

        val notifId = task.id.hashCode() and 0x7FFFFFFF
        app.registry.updateTask(task.id, status = DownloadStatus.RUNNING, statusLine = "Starting...")

        serviceScope.launch {
            val workDir = File(cacheDir, "dl_${task.id}").apply { mkdirs() }
            try {
                var lastNotifMs = 0L
                val onProgress: (Float, Long, String) -> Unit = { progress, eta, line ->
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.RUNNING,
                        progress = progress,
                        etaSeconds = eta,
                        statusLine = line.ifBlank { "${progress.toInt()}%" }
                    )
                    val now = System.currentTimeMillis()
                    if (now - lastNotifMs >= 600L) {
                        lastNotifMs = now
                        notificationManager.notify(
                            notifId,
                            buildProgressNotification(task.id, task.title, progress, line)
                        )
                    }
                }

                val downloadedFile = try {
                    if (task.engineMode == DownloadEngineMode.DIRECT_HTTP) {
                        app.directDownloader.download(task, workDir, onProgress)
                    } else {
                        app.downloadEngine.executeDownload(task, workDir, onProgress)
                    }
                } catch (directError: Exception) {
                    // Fallback: if direct HTTP fails and not cancelled, retry via yt-dlp automatically
                    if (task.engineMode == DownloadEngineMode.DIRECT_HTTP && task.id !in cancelledJobs) {
                        app.registry.updateTask(task.id, statusLine = "Retrying via yt-dlp...")
                        app.downloadEngine.executeDownload(task, workDir, onProgress)
                    } else {
                        throw directError
                    }
                }

                if (task.id in cancelledJobs) {
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.CANCELLED,
                        statusLine = "Cancelled",
                        errorType = ErrorType.CANCELLED
                    )
                    return@launch
                }

                app.registry.updateTask(task.id, progress = 100f, statusLine = "Saving to Downloads...")
                val finalName = if (downloadedFile.extension.isNotBlank() &&
                    !task.filename.endsWith(".${downloadedFile.extension}", ignoreCase = true)
                ) {
                    task.filename.substringBeforeLast('.') + ".${downloadedFile.extension}"
                } else {
                    task.filename
                }
                val saved = MediaStoreSaver.saveToDownloads(applicationContext, downloadedFile, finalName)

                app.registry.updateTask(
                    jobId = task.id,
                    status = DownloadStatus.COMPLETED,
                    progress = 100f,
                    etaSeconds = 0L,
                    statusLine = "Saved to ${saved.displayPath}",
                    outputUri = saved.uriString,
                    outputPathLabel = saved.displayPath,
                    fileSizeBytes = saved.sizeBytes
                )
                notificationManager.notify(notifId, buildFinishedNotification(task.title, "Saved to ${saved.displayPath}"))
            } catch (e: Exception) {
                if (task.id in cancelledJobs) {
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.CANCELLED,
                        statusLine = "Cancelled",
                        errorType = ErrorType.CANCELLED
                    )
                } else {
                    val classified = Protocol.classifyError(e.message, e)
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.FAILED,
                        statusLine = classified.message,
                        errorMessage = classified.message,
                        errorType = classified.type
                    )
                    notificationManager.notify(notifId, buildFinishedNotification(task.title, "Failed: ${classified.message}"))
                }
            } finally {
                cancelledJobs.remove(task.id)
                activeJobIds.remove(task.id)
                runCatching { workDir.deleteRecursively() }
                if (activeJobIds.isEmpty()) {
                    releaseWakeLock()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun promoteToForeground(title: String) {
        val notification = buildProgressNotification("service", title, 0f, "Preparing download...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(FOREGROUND_ID, notification)
        }
    }

    private fun buildProgressNotification(
        jobId: String,
        title: String,
        progress: Float,
        text: String
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, MediaSniffApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_stat)
            .setContentTitle(title.take(60))
            .setContentText(text.take(80))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setProgress(100, progress.toInt().coerceIn(0, 100), progress <= 0f)

        if (jobId != "service") {
            val cancelIntent = PendingIntent.getService(
                this,
                jobId.hashCode(),
                Intent(this, DownloadService::class.java).apply {
                    action = ACTION_CANCEL
                    putExtra(EXTRA_JOB_ID, jobId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Cancel", cancelIntent)
        }

        return builder.build()
    }

    private fun buildFinishedNotification(title: String, summary: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, MediaSniffApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_stat)
            .setContentTitle(title.take(60))
            .setContentText(summary.take(100))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MediaSniff::DownloadLock")
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(60 * 60 * 1000L) // 1 hour safety cap
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val FOREGROUND_ID = 1001
        const val ACTION_START = "net.mediasniff.android.ACTION_START_DOWNLOAD"
        const val ACTION_CANCEL = "net.mediasniff.android.ACTION_CANCEL_DOWNLOAD"
        const val EXTRA_JOB_ID = "extra_job_id"

        fun enqueue(context: Context, task: DownloadTask) {
            val app = context.applicationContext as MediaSniffApp
            app.registry.enqueueTask(task)
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_JOB_ID, task.id)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context, jobId: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_JOB_ID, jobId)
            }
            context.startService(intent)
        }
    }
}
