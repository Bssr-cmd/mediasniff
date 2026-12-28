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
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.DownloadEngineMode
import net.mediasniff.android.core.DownloadStatus
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.ErrorType
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.StreamType
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground Service (dataSync) running MediaSniff's dual-engine download & muxing pipelines:
 * - On-Device YouTube Innertube + Ranged Chunks + FFmpeg/MediaMuxer
 * - On-Device HLS / DASH concurrent segment downloader + FFmpeg muxer
 * - On-Device Direct HTTP / Video+Audio Muxer (Instagram DASH, Vimeo, etc.)
 * - yt-dlp (youtubedl-android) with automatic fallback when SMART mode is selected
 */
class DownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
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
        promoteToForeground()
        when (intent?.action) {
            ACTION_START -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID)
                val task = if (jobId != null) app.registry.consumePendingTask(jobId) else null
                if (jobId != null && task != null) {
                    activeJobIds.add(jobId)
                    notificationManager.notify(FOREGROUND_ID, buildSummaryNotification(activeJobIds.size))
                    startTask(task)
                } else {
                    refreshForegroundOrStop()
                }
            }
            ACTION_CANCEL -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID)
                if (jobId != null) {
                    cancelFlags[jobId]?.set(true)
                    app.downloadEngine.cancel(jobId)
                    app.directDownloader.cancel(jobId)
                    notificationManager.cancel(notifIdForJob(jobId))
                    activeJobIds.remove(jobId)
                    app.registry.updateTask(
                        jobId = jobId,
                        status = DownloadStatus.CANCELLED,
                        statusLine = "Cancelled",
                        errorType = ErrorType.CANCELLED
                    )
                }
                refreshForegroundOrStop()
            }
            else -> refreshForegroundOrStop()
        }
        return START_NOT_STICKY
    }

    private fun notifIdForJob(jobId: String): Int {
        val raw = jobId.hashCode() and 0x7FFFFFFF
        return if (raw <= FOREGROUND_ID) raw + 2000 else raw
    }

    private fun refreshForegroundOrStop() {
        isDownloadingActive = activeJobIds.isNotEmpty()
        if (activeJobIds.isEmpty()) {
            releaseWakeLock()
            notificationManager.cancel(FOREGROUND_ID)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            notificationManager.notify(FOREGROUND_ID, buildSummaryNotification(activeJobIds.size))
        }
    }

    private fun startTask(task: DownloadTask) {
        val cancelFlag = AtomicBoolean(false)
        cancelFlags[task.id] = cancelFlag
        activeJobIds.add(task.id)
        isDownloadingActive = true
        acquireWakeLock()

        val notifId = notifIdForJob(task.id)
        app.registry.updateTask(task.id, status = DownloadStatus.RUNNING, statusLine = "Starting...")

        serviceScope.launch {
            val workDir = File(cacheDir, "dl_${task.id}").apply { mkdirs() }
            try {
                var lastNotifMs = 0L
                val onProgress: (Float, Long, String) -> Unit = { progress, eta, line ->
                    if (!cancelFlag.get()) {
                        app.registry.updateTask(
                            jobId = task.id,
                            status = DownloadStatus.RUNNING,
                            progress = progress,
                            etaSeconds = eta,
                            statusLine = line.ifBlank { "${progress.toInt()}%" }
                        )
                        val now = System.currentTimeMillis()
                        if (now - lastNotifMs >= 500L && !cancelFlag.get()) {
                            lastNotifMs = now
                            notificationManager.notify(
                                notifId,
                                buildProgressNotification(task.id, task.title, progress, line)
                            )
                        }
                    }
                }

                val downloadedFile = runPipelineWithFallback(task, workDir, cancelFlag, onProgress)
                if (cancelFlag.get()) {
                    notificationManager.cancel(notifId)
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.CANCELLED,
                        statusLine = "Cancelled",
                        errorType = ErrorType.CANCELLED
                    )
                    return@launch
                }
                validateOutputMediaFile(downloadedFile, task.isAudioOnly)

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
                if (cancelFlag.get() || e is InterruptedException) {
                    notificationManager.cancel(notifId)
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.CANCELLED,
                        statusLine = "Cancelled",
                        errorType = ErrorType.CANCELLED
                    )
                } else {
                    val classified = Protocol.classifyError(e.message, e)
                    val offerYtDlp = task.streamType == StreamType.INSTAGRAM &&
                        task.actionMode != DownloadActionMode.YTDLP &&
                        classified.type != ErrorType.DRM_PROTECTED &&
                        classified.type != ErrorType.CANCELLED
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.FAILED,
                        statusLine = classified.message,
                        errorMessage = classified.message,
                        errorType = classified.type,
                        canOfferYtDlpFallback = offerYtDlp
                    )
                    notificationManager.notify(notifId, buildFinishedNotification(task.title, "Failed: ${classified.message}"))
                }
            } finally {
                cancelFlags.remove(task.id)
                activeJobIds.remove(task.id)
                runCatching { workDir.deleteRecursively() }
                refreshForegroundOrStop()
            }
        }
    }

    private suspend fun runPipelineWithFallback(
        task: DownloadTask,
        workDir: File,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        val outExt = if (task.isAudioOnly) task.filename.substringAfterLast('.', "m4a") else "mp4"
        val muxOutFile = File(workDir, "final_output.$outExt")

        // Explicit yt-dlp mode ONLY (never auto-run yt-dlp without user permission)
        if (task.actionMode == DownloadActionMode.YTDLP || task.engineMode == DownloadEngineMode.YTDLP) {
            return app.downloadEngine.executeDownload(task, File(workDir, "ytdlp"), onProgress)
        }

        // On-device execution ONLY; if it fails, surface error & ask user permission before retrying with yt-dlp
        return when (task.engineMode) {
            DownloadEngineMode.ON_DEVICE_YOUTUBE -> {
                app.youTubeEngine.download(task, workDir, muxOutFile, cancelFlag, onProgress)
            }
            DownloadEngineMode.ON_DEVICE_HLS_DASH -> {
                val isDash = task.streamType == StreamType.DASH ||
                    task.url.contains(".mpd", ignoreCase = true)
                if (isDash) {
                    app.hlsDashEngine.downloadDashStream(
                        mpdUrl = task.url,
                        targetHeight = task.targetHeight,
                        headers = task.headers,
                        workDir = workDir,
                        outputFile = muxOutFile,
                        audioOnly = task.isAudioOnly,
                        audioExt = outExt,
                        cancelFlag = cancelFlag,
                        preloadedText = task.cachedManifestContent,
                        audioTrackUrl = task.directAudioUrl
                    ) { pct, msg -> onProgress(pct, -1L, msg) }
                } else {
                    app.hlsDashEngine.downloadHlsStream(
                        playlistUrl = task.directVideoUrl ?: task.url,
                        audioPlaylistUrl = task.directAudioUrl,
                        targetHeight = task.targetHeight,
                        headers = task.headers,
                        workDir = workDir,
                        outputFile = muxOutFile,
                        audioOnly = task.isAudioOnly,
                        audioExt = outExt,
                        cancelFlag = cancelFlag,
                        preloadedText = task.cachedManifestContent,
                        masterPlaylistUrl = task.url,
                        preferredAudioId = task.fallbackAudioUrls["vimeo_aid"]
                    ) { pct, msg -> onProgress(pct, -1L, msg) }
                }
            }
            DownloadEngineMode.ON_DEVICE_MUX -> {
                val vUrl = task.directVideoUrl ?: task.url
                val aUrl = task.directAudioUrl
                if (".m3u8" in vUrl.lowercase()) {
                    app.hlsDashEngine.downloadHlsStream(
                        playlistUrl = vUrl,
                        audioPlaylistUrl = aUrl,
                        targetHeight = task.targetHeight,
                        headers = task.headers,
                        workDir = workDir,
                        outputFile = muxOutFile,
                        audioOnly = task.isAudioOnly,
                        audioExt = outExt,
                        cancelFlag = cancelFlag,
                        preloadedText = task.cachedManifestContent
                    ) { pct, msg -> onProgress(pct, -1L, msg) }
                } else {
                    onProgress(5f, -1L, "Downloading video track...")
                    val vFile = File(workDir, "mux_video.mp4")
                    app.hlsDashEngine.downloadDirectToFile(vUrl, task.headers, vFile, cancelFlag) { pct ->
                        val scale = if (aUrl != null) 0.70f else 0.90f
                        onProgress(5f + pct * scale, -1L, "Video ${pct.toInt()}%")
                    }
                    val aFile = aUrl?.let { audioU ->
                        onProgress(76f, -1L, "Downloading audio track...")
                        val f = File(workDir, "mux_audio.m4a")
                        val lowA = audioU.lowercase()
                        when {
                            ".m3u8" in lowA -> app.hlsDashEngine.downloadHlsStream(
                                playlistUrl = audioU,
                                audioPlaylistUrl = null,
                                targetHeight = task.targetHeight,
                                headers = task.headers,
                                workDir = File(workDir, "audio_hls"),
                                outputFile = f,
                                audioOnly = true,
                                audioExt = "m4a",
                                cancelFlag = cancelFlag
                            ) { pct, _ ->
                                onProgress(76f + pct * 0.16f, -1L, "Audio ${pct.toInt()}%")
                            }
                            ".mpd" in lowA -> app.hlsDashEngine.downloadDashStream(
                                mpdUrl = audioU,
                                targetHeight = task.targetHeight,
                                headers = task.headers,
                                workDir = File(workDir, "audio_dash"),
                                outputFile = f,
                                audioOnly = true,
                                audioExt = "m4a",
                                cancelFlag = cancelFlag
                            ) { pct, _ ->
                                onProgress(76f + pct * 0.16f, -1L, "Audio ${pct.toInt()}%")
                            }
                            else -> {
                                app.hlsDashEngine.downloadDirectToFile(audioU, task.headers, f, cancelFlag) { pct ->
                                    onProgress(76f + pct * 0.16f, -1L, "Audio ${pct.toInt()}%")
                                }
                                f
                            }
                        }
                    }
                    onProgress(93f, -1L, "Muxing on-device...")
                    app.onDeviceMuxer.muxVideoAndAudio(
                        videoFile = vFile,
                        audioFile = aFile,
                        outputFile = muxOutFile,
                        audioOnly = task.isAudioOnly,
                        audioExt = outExt,
                        cancelFlag = cancelFlag
                    )
                }
            }
            DownloadEngineMode.DIRECT_HTTP -> {
                val directTarget = task.copy(url = task.directVideoUrl ?: task.url)
                val dl = app.directDownloader.download(directTarget, File(workDir, "direct"), onProgress)
                if (task.isAudioOnly) {
                    app.onDeviceMuxer.muxVideoAndAudio(dl, null, muxOutFile, audioOnly = true, audioExt = outExt, cancelFlag = cancelFlag)
                } else {
                    dl
                }
            }
            DownloadEngineMode.YTDLP -> {
                app.downloadEngine.executeDownload(task, File(workDir, "ytdlp"), onProgress)
            }
        }
    }

    /**
     * Prevents saving 14-byte errors, .unknown_video placeholders, or HTML pages as Completed media.
     */
    private fun validateOutputMediaFile(file: File, isAudioOnly: Boolean) {
        if (!file.exists()) throw IllegalStateException("Output file missing.")
        val size = file.length()
        if (file.extension.equals("unknown_video", ignoreCase = true)) {
            throw IllegalStateException("Site returned non-media data (${size} B) instead of video.")
        }
        val minBytes = if (isAudioOnly) 4 * 1024L else 16 * 1024L
        if (size < minBytes) {
            throw IllegalStateException("Downloaded file too small (${size} B) — likely blocked or expired link.")
        }
        val head = runCatching {
            file.inputStream().use { inp ->
                val buf = ByteArray(256)
                val n = inp.read(buf)
                if (n > 0) String(buf, 0, n, Charsets.UTF_8).trimStart().lowercase() else ""
            }
        }.getOrDefault("")
        if (head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("<head") ||
            head.startsWith("{\"error") || head.startsWith("#extm3u")
        ) {
            throw IllegalStateException("Server returned text/HTML/playlist instead of media (${size} B).")
        }
    }

    private fun promoteToForeground() {
        val notification = buildSummaryNotification(activeJobIds.size.coerceAtLeast(1))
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

    private fun buildSummaryNotification(activeCount: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, MediaSniffApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_stat)
            .setContentTitle("MediaSniff Downloader")
            .setContentText(if (activeCount == 1) "1 download active" else "$activeCount downloads active")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .build()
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
            .setOngoing(false)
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
            wakeLock?.acquire(60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    override fun onDestroy() {
        isDownloadingActive = false
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile
        var isDownloadingActive: Boolean = false
            private set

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
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.let { nm ->
                val raw = jobId.hashCode() and 0x7FFFFFFF
                nm.cancel(if (raw <= FOREGROUND_ID) raw + 2000 else raw)
            }
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_JOB_ID, jobId)
            }
            context.startService(intent)
        }

        fun dismissNotification(context: Context, jobId: String) {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.let { nm ->
                val raw = jobId.hashCode() and 0x7FFFFFFF
                nm.cancel(if (raw <= FOREGROUND_ID) raw + 2000 else raw)
            }
        }
    }
}
