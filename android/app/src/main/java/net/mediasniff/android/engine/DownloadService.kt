package net.mediasniff.android.engine

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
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
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val activeJobIds = ConcurrentHashMap.newKeySet<String>()
    private val scheduleLock = Any()

    @Volatile private var maxConcurrentDownloads: Int = 2
    @Volatile private var wifiOnlyDownloads: Boolean = false
    @Volatile private var customDownloadTreeUri: String? = null
    @Volatile private var customDownloadFolderLabel: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private lateinit var app: MediaSniffApp
    private lateinit var notificationManager: NotificationManager
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        app = application as MediaSniffApp
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val initialSettings = runCatching { runBlocking { app.preferences.settings.first() } }.getOrNull()
        if (initialSettings != null) {
            maxConcurrentDownloads = initialSettings.maxConcurrentDownloads.coerceIn(1, 5)
            wifiOnlyDownloads = initialSettings.wifiOnlyDownloads
            customDownloadTreeUri = initialSettings.customDownloadTreeUri
            customDownloadFolderLabel = initialSettings.customDownloadFolderLabel
        }
        serviceScope.launch {
            app.preferences.settings.collect { s ->
                maxConcurrentDownloads = s.maxConcurrentDownloads.coerceIn(1, 5)
                wifiOnlyDownloads = s.wifiOnlyDownloads
                customDownloadTreeUri = s.customDownloadTreeUri
                customDownloadFolderLabel = s.customDownloadFolderLabel
                scheduleQueuedTasks()
            }
        }
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = scheduleQueuedTasks()
                override fun onLost(network: Network) = scheduleQueuedTasks()
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    scheduleQueuedTasks()
                }
            }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground()
        when (intent?.action) {
            ACTION_START -> scheduleQueuedTasks()
            ACTION_PAUSE -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID)
                if (jobId != null) {
                    val pendingTask = app.registry.consumePendingTask(jobId)
                    if (pendingTask != null) {
                        app.registry.storePausedTask(pendingTask)
                    } else {
                        app.registry.downloads.value.firstOrNull { it.id == jobId }?.let {
                            app.registry.storePausedTask(it)
                        }
                    }
                    pauseFlags.getOrPut(jobId) { AtomicBoolean(false) }.set(true)
                    app.downloadEngine.cancel(jobId)
                    app.directDownloader.pause(jobId)
                    notificationManager.cancel(notifIdForJob(jobId))
                    activeJobIds.remove(jobId)
                    val curProg = app.registry.downloads.value.firstOrNull { it.id == jobId }?.progress ?: 0f
                    app.registry.updateTask(
                        jobId = jobId,
                        status = DownloadStatus.PAUSED,
                        statusLine = if (curProg > 0f) "Paused (${curProg.toInt()}%)" else "Paused"
                    )
                }
                scheduleQueuedTasks()
            }
            ACTION_CANCEL -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID)
                if (jobId != null) {
                    app.registry.consumePendingTask(jobId)
                    pauseFlags[jobId]?.set(false)
                    cancelFlags.getOrPut(jobId) { AtomicBoolean(false) }.set(true)
                    app.downloadEngine.cancel(jobId)
                    app.directDownloader.cancel(jobId)
                    notificationManager.cancel(notifIdForJob(jobId))
                    activeJobIds.remove(jobId)
                    runCatching { File(cacheDir, "dl_$jobId").deleteRecursively() }
                    app.registry.updateTask(
                        jobId = jobId,
                        status = DownloadStatus.CANCELLED,
                        statusLine = "Cancelled",
                        errorType = ErrorType.CANCELLED
                    )
                }
                scheduleQueuedTasks()
            }
            else -> scheduleQueuedTasks()
        }
        return START_NOT_STICKY
    }

    private fun isUnmeteredWifiConnected(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun scheduleQueuedTasks() {
        synchronized(scheduleLock) {
            val queuedIds = app.registry.queuedPendingIds()
            val wifiBlocked = wifiOnlyDownloads && !isUnmeteredWifiConnected()
            if (wifiBlocked) {
                queuedIds.forEach { qid ->
                    app.registry.updateTask(qid, status = DownloadStatus.QUEUED, statusLine = "Waiting for Wi-Fi...")
                }
            } else {
                val limit = maxConcurrentDownloads.coerceIn(1, 5)
                while (activeJobIds.size < limit) {
                    val nextTask = app.registry.pollNextPendingTask() ?: break
                    activeJobIds.add(nextTask.id)
                    startTask(nextTask)
                }
                app.registry.queuedPendingIds().forEach { qid ->
                    app.registry.updateTask(qid, status = DownloadStatus.QUEUED, statusLine = "Queued (waiting for slot)...")
                }
            }
            refreshForegroundOrStop()
        }
    }

    private fun notifIdForJob(jobId: String): Int {
        val raw = jobId.hashCode() and 0x7FFFFFFF
        return if (raw <= FOREGROUND_ID) raw + 2000 else raw
    }

    private fun refreshForegroundOrStop() {
        val queuedCount = app.registry.queuedPendingIds().size
        val activeCount = activeJobIds.size
        isDownloadingActive = activeCount > 0 || queuedCount > 0
        if (activeCount == 0 && queuedCount == 0) {
            releaseWakeLock()
            notificationManager.cancel(FOREGROUND_ID)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            val waitingWifi = wifiOnlyDownloads && !isUnmeteredWifiConnected() && queuedCount > 0
            notificationManager.notify(FOREGROUND_ID, buildSummaryNotification(activeCount, queuedCount, waitingWifi))
        }
    }

    private fun startTask(task: DownloadTask) {
        val cancelFlag = AtomicBoolean(false)
        val pauseFlag = AtomicBoolean(false)
        cancelFlags[task.id] = cancelFlag
        pauseFlags[task.id] = pauseFlag
        app.registry.storePausedTask(task)
        activeJobIds.add(task.id)
        isDownloadingActive = true
        acquireWakeLock()

        val notifId = notifIdForJob(task.id)
        app.registry.updateTask(task.id, status = DownloadStatus.RUNNING, statusLine = "Starting...")

        serviceScope.launch {
            val workDir = File(cacheDir, "dl_${task.id}").apply { mkdirs() }
            var keepWorkDirOnExit = false
            try {
                var lastNotifMs = 0L
                val onProgress: (Float, Long, String) -> Unit = { progress, eta, line ->
                    if (!cancelFlag.get() && !pauseFlag.get()) {
                        app.registry.updateTask(
                            jobId = task.id,
                            status = DownloadStatus.RUNNING,
                            progress = progress,
                            etaSeconds = eta,
                            statusLine = line.ifBlank { "${progress.toInt()}%" }
                        )
                        val now = System.currentTimeMillis()
                        if (now - lastNotifMs >= 500L && !cancelFlag.get() && !pauseFlag.get()) {
                            lastNotifMs = now
                            notificationManager.notify(
                                notifId,
                                buildProgressNotification(task.id, task.title, progress, line)
                            )
                        }
                    }
                }

                val retryDelaysMs = longArrayOf(2000L, 5000L)
                var attempt = 0
                val downloadedFile = run {
                    while (true) {
                        try {
                            return@run runPipelineWithFallback(task, workDir, cancelFlag, pauseFlag, onProgress)
                        } catch (p: DirectDownloader.DownloadPausedException) {
                            throw p
                        } catch (e: Exception) {
                            if (pauseFlag.get() || cancelFlag.get()) throw e
                            val shouldRetry = attempt < retryDelaysMs.size && isTransientNetworkFailure(e)
                            if (!shouldRetry) throw e
                            val waitMs = retryDelaysMs[attempt]
                            attempt++
                            val waitSec = (waitMs / 1000L).coerceAtLeast(1L)
                            app.registry.updateTask(
                                jobId = task.id,
                                status = DownloadStatus.RUNNING,
                                statusLine = "Network dropped — retrying in ${waitSec}s ($attempt/${retryDelaysMs.size})..."
                            )
                            var slept = 0L
                            while (slept < waitMs) {
                                if (pauseFlag.get()) throw DirectDownloader.DownloadPausedException()
                                if (cancelFlag.get()) throw InterruptedException("Cancelled")
                                kotlinx.coroutines.delay(100L)
                                slept += 100L
                            }
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    throw IllegalStateException("Unreachable")
                }

                if (pauseFlag.get()) {
                    keepWorkDirOnExit = true
                    notificationManager.cancel(notifId)
                    val curProg = app.registry.downloads.value.firstOrNull { it.id == task.id }?.progress ?: 0f
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.PAUSED,
                        statusLine = if (curProg > 0f) "Paused (${curProg.toInt()}%)" else "Paused"
                    )
                    return@launch
                }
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

                val finalMediaFile = if (task.isAudioOnly && !task.thumbnailUrl.isNullOrBlank()) {
                    app.registry.updateTask(task.id, progress = 98f, statusLine = "Embedding song thumbnail...")
                    val coverFile = downloadArtworkTemp(task.thumbnailUrl, task.headers, workDir)
                    if (coverFile != null) {
                        app.onDeviceMuxer.embedAudioArtwork(
                            audioFile = downloadedFile,
                            artworkFile = coverFile,
                            workDir = workDir,
                            title = task.title,
                            cancelFlag = cancelFlag
                        )
                    } else {
                        downloadedFile
                    }
                } else {
                    downloadedFile
                }

                app.registry.updateTask(task.id, progress = 100f, statusLine = "Saving to Downloads...")
                val finalName = if (finalMediaFile.extension.isNotBlank() &&
                    !task.filename.endsWith(".${finalMediaFile.extension}", ignoreCase = true)
                ) {
                    task.filename.substringBeforeLast('.') + ".${finalMediaFile.extension}"
                } else {
                    task.filename
                }
                val saved = MediaStoreSaver.saveToDownloads(
                    context = applicationContext,
                    sourceFile = finalMediaFile,
                    desiredFilename = finalName,
                    subfolder = task.folderName,
                    customTreeUri = customDownloadTreeUri,
                    customFolderLabel = customDownloadFolderLabel
                )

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
                if (pauseFlag.get() || e is DirectDownloader.DownloadPausedException) {
                    keepWorkDirOnExit = true
                    notificationManager.cancel(notifId)
                    val curProg = app.registry.downloads.value.firstOrNull { it.id == task.id }?.progress ?: 0f
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.PAUSED,
                        statusLine = if (curProg > 0f) "Paused (${curProg.toInt()}%)" else "Paused"
                    )
                } else if (cancelFlag.get() || e is InterruptedException) {
                    notificationManager.cancel(notifId)
                    app.registry.updateTask(
                        jobId = task.id,
                        status = DownloadStatus.CANCELLED,
                        statusLine = "Cancelled",
                        errorType = ErrorType.CANCELLED
                    )
                } else {
                    android.util.Log.e("DownloadService", "Download failed [${task.engineMode}] ${task.url}: ${e.message}", e)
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
                pauseFlags.remove(task.id)
                activeJobIds.remove(task.id)
                if (!keepWorkDirOnExit) {
                    runCatching { workDir.deleteRecursively() }
                }
                scheduleQueuedTasks()
            }
        }
    }

    private fun isTransientNetworkFailure(e: Throwable): Boolean {
        if (e is java.net.SocketTimeoutException ||
            e is java.net.UnknownHostException ||
            e is java.net.ConnectException ||
            e is javax.net.ssl.SSLException ||
            e is java.io.EOFException
        ) {
            return true
        }
        val msg = e.message.orEmpty().lowercase()
        if ("drm" in msg || "403" in msg || "401" in msg || "404" in msg || "410" in msg || "login" in msg) {
            return false
        }
        return "timed out" in msg ||
            "timeout" in msg ||
            "connection reset" in msg ||
            "broken pipe" in msg ||
            "failed to connect" in msg ||
            "unable to resolve host" in msg ||
            "http 500" in msg ||
            "http 502" in msg ||
            "http 503" in msg ||
            "http 504" in msg ||
            "http 429" in msg
    }

    private suspend fun runPipelineWithFallback(
        task: DownloadTask,
        workDir: File,
        cancelFlag: AtomicBoolean,
        pauseFlag: AtomicBoolean,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        val subtitleTracks = if (!task.isAudioOnly && task.selectedSubtitles.isNotEmpty() &&
            task.actionMode != DownloadActionMode.YTDLP && task.engineMode != DownloadEngineMode.YTDLP
        ) {
            onProgress(1f, -1L, "Downloading captions...")
            app.hlsDashEngine.downloadSubtitleFiles(
                subtitles = task.selectedSubtitles,
                headers = task.headers,
                subDir = File(workDir, "subs"),
                cancelFlag = cancelFlag
            )
        } else {
            emptyList()
        }

        val wantsMkv = !task.isAudioOnly && (
            task.embedMkv ||
                task.selectedAudios.size > 1 ||
                subtitleTracks.isNotEmpty() ||
                task.filename.endsWith(".mkv", ignoreCase = true)
            )
        val outExt = when {
            task.isAudioOnly -> task.filename.substringAfterLast('.', "m4a")
            wantsMkv -> "mkv"
            else -> "mp4"
        }
        val muxOutFile = File(workDir, "final_output.$outExt")

        // Explicit yt-dlp mode ONLY (never auto-run yt-dlp without user permission)
        if (task.actionMode == DownloadActionMode.YTDLP || task.engineMode == DownloadEngineMode.YTDLP) {
            return app.downloadEngine.executeDownload(task, File(workDir, "ytdlp"), onProgress)
        }

        // On-device execution ONLY; if it fails, surface error & ask user permission before retrying with yt-dlp
        return when (task.engineMode) {
            DownloadEngineMode.ON_DEVICE_YOUTUBE -> {
                app.youTubeEngine.download(task, workDir, muxOutFile, subtitleTracks, cancelFlag, onProgress)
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
                        audioTrackUrl = task.directAudioUrl,
                        selectedAudios = task.selectedAudios,
                        subtitleTracks = subtitleTracks,
                        embedMkv = wantsMkv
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
                        preferredAudioId = task.fallbackAudioUrls["vimeo_aid"],
                        selectedAudios = task.selectedAudios,
                        subtitleTracks = subtitleTracks,
                        embedMkv = wantsMkv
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
                        preloadedText = task.cachedManifestContent,
                        selectedAudios = task.selectedAudios,
                        subtitleTracks = subtitleTracks,
                        embedMkv = wantsMkv
                    ) { pct, msg -> onProgress(pct, -1L, msg) }
                } else {
                    onProgress(5f, -1L, "Downloading video track...")
                    val vFile = File(workDir, "mux_video.mp4")
                    app.hlsDashEngine.downloadDirectToFile(vUrl, task.headers, vFile, cancelFlag) { pct ->
                        val scale = if (aUrl != null || task.selectedAudios.isNotEmpty()) 0.65f else 0.90f
                        onProgress(5f + pct * scale, -1L, "Video ${pct.toInt()}%")
                    }
                    val audioTargets = if (task.selectedAudios.isNotEmpty() && task.selectedAudios.none { it.url == "__NONE__" }) {
                        task.selectedAudios.filter { it.url.isNotBlank() && it.url != "__NONE__" }
                    } else if (!aUrl.isNullOrBlank()) {
                        listOf(net.mediasniff.android.core.AudioOption("mux_aud_0", "Audio 1", aUrl))
                    } else {
                        emptyList()
                    }
                    val audioFiles = mutableListOf<OnDeviceMuxer.MuxAudioTrack>()
                    for ((idx, audOpt) in audioTargets.withIndex()) {
                        val audioU = audOpt.url
                        onProgress(72f + (idx * 18f / audioTargets.size.coerceAtLeast(1)), -1L, "Audio (${audOpt.label})...")
                        val f = File(workDir, "mux_audio_$idx.m4a")
                        val lowA = audioU.lowercase()
                        val dlFile = when {
                            ".m3u8" in lowA -> app.hlsDashEngine.downloadHlsStream(
                                playlistUrl = audioU,
                                audioPlaylistUrl = null,
                                targetHeight = task.targetHeight,
                                headers = task.headers,
                                workDir = File(workDir, "audio_hls_$idx"),
                                outputFile = f,
                                audioOnly = true,
                                audioExt = "m4a",
                                cancelFlag = cancelFlag
                            ) { _, _ -> }
                            ".mpd" in lowA -> app.hlsDashEngine.downloadDashStream(
                                mpdUrl = audioU,
                                targetHeight = task.targetHeight,
                                headers = task.headers,
                                workDir = File(workDir, "audio_dash_$idx"),
                                outputFile = f,
                                audioOnly = true,
                                audioExt = "m4a",
                                cancelFlag = cancelFlag
                            ) { _, _ -> }
                            else -> {
                                app.hlsDashEngine.downloadDirectToFile(audioU, task.headers, f, cancelFlag) { _ -> }
                                f
                            }
                        }
                        audioFiles += OnDeviceMuxer.MuxAudioTrack(dlFile, audOpt.language ?: "und", audOpt.label)
                    }
                    onProgress(93f, -1L, if (wantsMkv) "Muxing MKV on-device..." else "Muxing on-device...")
                    if (wantsMkv) {
                        app.onDeviceMuxer.muxMkv(vFile, audioFiles, subtitleTracks, muxOutFile, cancelFlag)
                    } else {
                        app.onDeviceMuxer.muxVideoAndAudio(
                            videoFile = vFile,
                            audioFile = audioFiles.firstOrNull()?.file,
                            outputFile = muxOutFile,
                            audioOnly = task.isAudioOnly,
                            audioExt = outExt,
                            cancelFlag = cancelFlag
                        )
                    }
                }
            }
            DownloadEngineMode.DIRECT_HTTP -> {
                val directTarget = task.copy(url = task.directVideoUrl ?: task.url)
                val dl = app.directDownloader.download(directTarget, File(workDir, "direct"), pauseFlag, onProgress)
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

    private fun downloadArtworkTemp(url: String, headers: Map<String, String>, workDir: File): File? {
        return runCatching {
            val artClient = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url(url).apply {
                headers["User-Agent"]?.let { header("User-Agent", it) }
                headers["Referer"]?.let { header("Referer", it) }
            }.build()
            artClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.size < 512) return@use null
                File(workDir, "cover_raw.img").apply {
                    FileOutputStream(this).use { it.write(bytes) }
                }
            }
        }.getOrNull()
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

    private fun buildSummaryNotification(activeCount: Int, queuedCount: Int = 0, waitingWifi: Boolean = false): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val summaryText = when {
            waitingWifi && activeCount == 0 -> "Waiting for Wi-Fi ($queuedCount queued)"
            queuedCount > 0 -> "$activeCount active • $queuedCount queued"
            activeCount == 1 -> "1 download active"
            else -> "$activeCount downloads active"
        }
        return NotificationCompat.Builder(this, MediaSniffApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_stat)
            .setContentTitle("MediaSniff Downloader")
            .setContentText(summaryText)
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
            val pauseIntent = PendingIntent.getService(
                this,
                jobId.hashCode() xor 0x3F3F,
                Intent(this, DownloadService::class.java).apply {
                    action = ACTION_PAUSE
                    putExtra(EXTRA_JOB_ID, jobId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Pause", pauseIntent)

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
        networkCallback?.let { cb ->
            runCatching {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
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
        const val ACTION_PAUSE = "net.mediasniff.android.ACTION_PAUSE_DOWNLOAD"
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

        fun pause(context: Context, jobId: String) {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.let { nm ->
                val raw = jobId.hashCode() and 0x7FFFFFFF
                nm.cancel(if (raw <= FOREGROUND_ID) raw + 2000 else raw)
            }
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_PAUSE
                putExtra(EXTRA_JOB_ID, jobId)
            }
            context.startService(intent)
        }

        fun resume(context: Context, task: DownloadTask) {
            val resumed = task.copy(
                status = DownloadStatus.QUEUED,
                statusLine = "Resuming...",
                errorMessage = null,
                errorType = null
            )
            enqueue(context, resumed)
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
