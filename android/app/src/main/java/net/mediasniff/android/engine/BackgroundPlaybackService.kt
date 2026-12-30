package net.mediasniff.android.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import net.mediasniff.android.MainActivity
import net.mediasniff.android.data.MediaRegistry
import net.mediasniff.android.sniffer.SnifferWebViewFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Foreground mediaPlayback service with full MediaSessionCompat + MediaStyle notification
 * (matching native players like NewPipe with artwork, channel name, seek bar, prev/play/next),
 * while letting Chromium own AudioFocus and cleanly pausing/auto-resuming around external audio.
 */
class BackgroundPlaybackService : Service() {
    companion object {
        private const val CHANNEL_ID = "mediasniff_bg_play"
        private const val NOTIF_ID = 2002
        private const val ACTION_START = "net.mediasniff.android.action.BG_PLAY_START"
        private const val ACTION_STOP = "net.mediasniff.android.action.BG_PLAY_STOP"
        private const val ACTION_DETACH = "net.mediasniff.android.action.BG_PLAY_DETACH"
        private const val ACTION_TOGGLE_PLAY = "net.mediasniff.android.action.BG_PLAY_TOGGLE"
        private const val ACTION_PREV = "net.mediasniff.android.action.BG_PLAY_PREV"
        private const val ACTION_NEXT = "net.mediasniff.android.action.BG_PLAY_NEXT"
        private const val EXTRA_TITLE = "extra_title"

        @Volatile var onStopRequested: (() -> Unit)? = null
        @Volatile var onAudioFocusPauseRequested: (() -> Unit)? = null
        @Volatile var onAudioFocusResumeRequested: (() -> Unit)? = null
        @Volatile var onAudioFocusDuckChanged: ((Boolean) -> Unit)? = null
        @Volatile var onSeekRequested: ((Long) -> Unit)? = null
        @Volatile var onNextRequested: (() -> Unit)? = null
        @Volatile var onPrevRequested: (() -> Unit)? = null

        @Volatile private var latestMeta = MediaRegistry.PlaybackMetadata()
        @Volatile private var instanceRef: BackgroundPlaybackService? = null
        @Volatile private var isStartingOrRunning = false

        fun notifyMediaState(meta: MediaRegistry.PlaybackMetadata) {
            val prevPlaying = latestMeta.playing
            latestMeta = meta
            instanceRef?.onMetadataUpdated(prevPlaying, meta)
        }

        fun start(context: Context, title: String) {
            isStartingOrRunning = true
            val intent = Intent(context, BackgroundPlaybackService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title.ifBlank { latestMeta.title ?: "Background Playback" })
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            if (!isStartingOrRunning && instanceRef == null) return
            runCatching {
                val intent = Intent(context, BackgroundPlaybackService::class.java).apply { action = ACTION_DETACH }
                context.startService(intent)
            }.onFailure {
                runCatching { context.stopService(Intent(context, BackgroundPlaybackService::class.java)) }
            }
        }
    }

    private lateinit var notificationManager: NotificationManager
    private lateinit var audioManager: AudioManager
    private lateinit var mediaSession: MediaSessionCompat

    private val mainHandler = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor()
    private val artHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private var currentTitle: String = "Background Playback"
    private var currentArtist: String = "MediaSniff"
    private var cachedArtworkUrl: String? = null
    private var cachedArtworkBitmap: Bitmap? = null
    private var fallbackAppBitmap: Bitmap? = null

    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null

    @Volatile private var pausedByOtherApp = false
    @Volatile private var pausedByUser = false
    @Volatile private var sawOtherAudioActive = false
    @Volatile private var peakMediaCountWhilePaused = 0
    @Volatile private var ownStreamBaseline = 0
    @Volatile private var stableQuietSinceMs = 0L
    @Volatile private var trackSwitchUntilMs = 0L
    @Volatile private var isDestroyed = false

    private val resumePollRunnable = object : Runnable {
        override fun run() {
            if (!pausedByOtherApp || pausedByUser) {
                stableQuietSinceMs = 0L
                return
            }
            val nowCount = currentActiveMediaCount()
            val musicActive = isMusicActiveSafe()
            val callActive = isCallOrVoiceActive()

            if (nowCount > peakMediaCountWhilePaused) {
                peakMediaCountWhilePaused = nowCount
                sawOtherAudioActive = true
            }
            if (musicActive || callActive || nowCount >= 2) {
                sawOtherAudioActive = true
            }

            // External app finished/paused if either:
            // 1) All media streams stopped & music inactive & not in call, OR
            // 2) Active media streams dropped below the peak observed while external audio was active (keeping Chromium's own idle stream = 1)
            val externalStopped = !callActive && (
                (nowCount == 0 && !musicActive) ||
                    (peakMediaCountWhilePaused >= 2 && nowCount < peakMediaCountWhilePaused) ||
                    (sawOtherAudioActive && nowCount == 0)
                )

            if (externalStopped) {
                val now = SystemClock.elapsedRealtime()
                if (stableQuietSinceMs == 0L) {
                    stableQuietSinceMs = now
                } else if (now - stableQuietSinceMs >= 700L) {
                    resumeFromExternalInterruption()
                    return
                }
            } else {
                stableQuietSinceMs = 0L
            }
            mainHandler.postDelayed(this, 450L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instanceRef = this
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Background Media Playback",
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(ch)
        }
        fallbackAppBitmap = runCatching {
            val d = packageManager.getApplicationIcon(packageName)
            val w = d.intrinsicWidth.coerceIn(96, 192)
            val h = d.intrinsicHeight.coerceIn(96, 192)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                d.setBounds(0, 0, w, h)
                d.draw(c)
            }
        }.getOrNull()

        val sessionOpenPending = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSessionCompat(this, "MediaSniffPlayback").apply {
            setSessionActivity(sessionOpenPending)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    handleUserResume()
                }

                override fun onPause() {
                    handleUserPause()
                }

                override fun onStop() {
                    stopPlaybackAndService()
                }

                override fun onSeekTo(pos: Long) {
                    val safePos = pos.coerceAtLeast(0L)
                    mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.seekMediaTo(safePos) }
                    onSeekRequested?.invoke(safePos)
                    syncMediaSession(latestMeta.copy(positionMs = safePos))
                }

                override fun onSkipToNext() {
                    pausedByUser = false
                    pausedByOtherApp = false
                    trackSwitchUntilMs = System.currentTimeMillis() + 8000L
                    stopResumePolling()
                    updateNotification(paused = false, statusHint = "Loading next...")
                    mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.skipNextMedia() }
                    onNextRequested?.invoke()
                }

                override fun onSkipToPrevious() {
                    pausedByUser = false
                    pausedByOtherApp = false
                    trackSwitchUntilMs = System.currentTimeMillis() + 8000L
                    stopResumePolling()
                    updateNotification(paused = false, statusHint = "Loading previous...")
                    mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.skipPrevMedia() }
                    onPrevRequested?.invoke()
                }
            })
            isActive = true
        }
        registerPlaybackObserver()
    }

    private fun handleUserResume() {
        pausedByUser = false
        pausedByOtherApp = false
        sawOtherAudioActive = false
        stopResumePolling()
        mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.resumePlayback() }
        onAudioFocusResumeRequested?.invoke()
        latestMeta = latestMeta.copy(playing = true, byUser = false)
        syncMediaSession(latestMeta)
        updateNotification(paused = false, statusHint = null)
    }

    private fun handleUserPause() {
        pausedByUser = true
        pausedByOtherApp = false
        stopResumePolling()
        mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.pauseMedia() }
        onAudioFocusPauseRequested?.invoke()
        latestMeta = latestMeta.copy(playing = false, byUser = true)
        syncMediaSession(latestMeta)
        updateNotification(paused = true, statusHint = "Paused")
    }

    private fun promoteToForeground(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Satisfy targetSdk 35 startForegroundService() contract unconditionally before any branch/early return
        val bootTitle = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
        if (bootTitle != null) currentTitle = bootTitle
        promoteToForeground(buildNotification(paused = pausedByOtherApp || pausedByUser || !latestMeta.playing, statusHint = null))

        when (intent?.action) {
            ACTION_DETACH -> {
                isStartingOrRunning = false
                stopResumePolling()
                runCatching { mediaSession.isActive = false }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopPlaybackAndService()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PLAY -> {
                if (pausedByOtherApp || pausedByUser || !latestMeta.playing) {
                    handleUserResume()
                } else {
                    handleUserPause()
                }
                return START_NOT_STICKY
            }
            ACTION_PREV -> {
                pausedByUser = false
                pausedByOtherApp = false
                trackSwitchUntilMs = System.currentTimeMillis() + 8000L
                stopResumePolling()
                updateNotification(paused = false, statusHint = "Loading previous...")
                mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.skipPrevMedia() }
                onPrevRequested?.invoke()
                return START_NOT_STICKY
            }
            ACTION_NEXT -> {
                pausedByUser = false
                pausedByOtherApp = false
                trackSwitchUntilMs = System.currentTimeMillis() + 8000L
                stopResumePolling()
                updateNotification(paused = false, statusHint = "Loading next...")
                mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.skipNextMedia() }
                onNextRequested?.invoke()
                return START_NOT_STICKY
            }
        }

        val meta = latestMeta
        currentTitle = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: meta.title?.takeIf { it.isNotBlank() }
            ?: "Background Playback"
        currentArtist = meta.artist?.takeIf { it.isNotBlank() } ?: "MediaSniff"
        pausedByUser = false
        pausedByOtherApp = false
        sawOtherAudioActive = false
        peakMediaCountWhilePaused = 0
        ownStreamBaseline = currentActiveMediaCount().coerceIn(0, 1)
        stopResumePolling()

        syncMediaSession(meta)
        maybeFetchArtwork(meta.artworkUrl)
        updateNotification(paused = !meta.playing && pausedByOtherApp, statusHint = null)
        return START_NOT_STICKY
    }

    private fun stopPlaybackAndService() {
        isStartingOrRunning = false
        pausedByUser = true
        pausedByOtherApp = false
        sawOtherAudioActive = false
        stopResumePolling()
        mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.pauseMedia() }
        onStopRequested?.invoke()
        runCatching { mediaSession.isActive = false }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onMetadataUpdated(prevPlaying: Boolean, meta: MediaRegistry.PlaybackMetadata) {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed || !isStartingOrRunning) return@post
            meta.title?.takeIf { it.isNotBlank() }?.let { currentTitle = it }
            meta.artist?.takeIf { it.isNotBlank() }?.let { currentArtist = it }
            maybeFetchArtwork(meta.artworkUrl)

            if (meta.playing) {
                trackSwitchUntilMs = 0L
                pausedByOtherApp = false
                pausedByUser = false
                sawOtherAudioActive = false
                peakMediaCountWhilePaused = 0
                ownStreamBaseline = currentActiveMediaCount().coerceAtLeast(1).coerceAtMost(1)
                stopResumePolling()
                syncMediaSession(meta)
                updateNotification(paused = false, statusHint = null)
            } else if (meta.ended) {
                pausedByOtherApp = false
                pausedByUser = false
                sawOtherAudioActive = false
                stopResumePolling()
                syncMediaSession(meta)
                updateNotification(paused = true, statusHint = "Playback ended")
            } else if (meta.byUser) {
                trackSwitchUntilMs = 0L
                pausedByUser = true
                pausedByOtherApp = false
                stopResumePolling()
                syncMediaSession(meta)
                updateNotification(paused = true, statusHint = "Paused")
            } else if (System.currentTimeMillis() < trackSwitchUntilMs) {
                // Intentional Next/Prev track transition in progress; do not pause incoming video for AudioFocus
                syncMediaSession(meta)
                updateNotification(paused = false, statusHint = "Loading...")
            } else if (prevPlaying && !pausedByUser) {
                // Media stopped without user tap and without ending -> external AudioFocus or call interrupted Chromium!
                val nowCount = currentActiveMediaCount()
                val externalNow = nowCount >= 1 && (nowCount >= 2 || isMusicActiveSafe() || isCallOrVoiceActive())
                pausedByOtherApp = true
                sawOtherAudioActive = externalNow
                peakMediaCountWhilePaused = nowCount.coerceAtLeast(1)
                stableQuietSinceMs = 0L
                syncMediaSession(meta)
                updateNotification(paused = true, statusHint = "Paused for other audio")
                mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.pauseForAudioFocus() }
                onAudioFocusPauseRequested?.invoke()
                startResumePolling()
            } else {
                syncMediaSession(meta)
                updateNotification(paused = true, statusHint = if (pausedByOtherApp) "Paused for other audio" else "Paused")
            }
        }
    }

    private fun startResumePolling() {
        mainHandler.removeCallbacks(resumePollRunnable)
        mainHandler.postDelayed(resumePollRunnable, 500L)
    }

    private fun stopResumePolling() {
        stableQuietSinceMs = 0L
        mainHandler.removeCallbacks(resumePollRunnable)
    }

    private fun resumeFromExternalInterruption() {
        stopResumePolling()
        pausedByOtherApp = false
        sawOtherAudioActive = false
        peakMediaCountWhilePaused = 0
        mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.resumeFromAudioFocus() }
        latestMeta = latestMeta.copy(playing = true)
        syncMediaSession(latestMeta)
        updateNotification(paused = false, statusHint = null)
        onAudioFocusResumeRequested?.invoke()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopPlaybackAndService()
        if (!DownloadService.isDownloadingActive) {
            mainHandler.post {
                SnifferWebViewFactory.destroyAll()
                if (!DownloadService.isDownloadingActive) {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(0)
                }
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isDestroyed = true
        isStartingOrRunning = false
        if (instanceRef === this) instanceRef = null
        stopResumePolling()
        mainHandler.removeCallbacksAndMessages(null)
        unregisterPlaybackObserver()
        runCatching {
            mediaSession.isActive = false
            mediaSession.release()
        }
        runCatching { artExecutor.shutdownNow() }
        super.onDestroy()
    }

    private fun registerPlaybackObserver() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val cb = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                if (pausedByUser) return
                val list = configs.orEmpty()
                val mediaCount = list.count { cfg ->
                    val u = cfg.audioAttributes.usage
                    u == AudioAttributes.USAGE_MEDIA ||
                        u == AudioAttributes.USAGE_GAME ||
                        u == AudioAttributes.USAGE_ASSISTANT
                }
                val callActive = isCallOrVoiceActive(list)

                if ((mediaCount >= 2 || callActive) && latestMeta.playing) {
                    pausedByOtherApp = true
                    sawOtherAudioActive = true
                    peakMediaCountWhilePaused = maxOf(peakMediaCountWhilePaused, mediaCount.coerceAtLeast(1))
                    stableQuietSinceMs = 0L
                    latestMeta = latestMeta.copy(playing = false)
                    syncMediaSession(latestMeta)
                    updateNotification(paused = true, statusHint = "Paused for other audio")
                    mainHandler.post { SnifferWebViewFactory.activeMediaHolder?.pauseForAudioFocus() }
                    onAudioFocusPauseRequested?.invoke()
                    startResumePolling()
                } else if (pausedByOtherApp) {
                    if (mediaCount > peakMediaCountWhilePaused) {
                        peakMediaCountWhilePaused = mediaCount
                        sawOtherAudioActive = true
                        stableQuietSinceMs = 0L
                    } else if (!callActive && (mediaCount == 0 || (peakMediaCountWhilePaused >= 2 && mediaCount < peakMediaCountWhilePaused))) {
                        startResumePolling()
                    }
                }
            }
        }
        playbackCallback = cb
        audioManager.registerAudioPlaybackCallback(cb, mainHandler)
    }

    private fun unregisterPlaybackObserver() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        playbackCallback?.let { runCatching { audioManager.unregisterAudioPlaybackCallback(it) } }
        playbackCallback = null
    }

    private fun currentActiveMediaCount(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return if (isMusicActiveSafe()) 1 else 0
        return runCatching {
            audioManager.activePlaybackConfigurations.count { cfg ->
                val u = cfg.audioAttributes.usage
                u == AudioAttributes.USAGE_MEDIA ||
                    u == AudioAttributes.USAGE_GAME ||
                    u == AudioAttributes.USAGE_ASSISTANT
            }
        }.getOrDefault(0)
    }

    private fun isCallOrVoiceActive(configs: List<AudioPlaybackConfiguration>? = null): Boolean {
        val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val list = configs ?: runCatching { audioManager.activePlaybackConfigurations }.getOrDefault(emptyList())
        return list.any { it.audioAttributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION }
    }

    @Suppress("DEPRECATION")
    private fun isMusicActiveSafe(): Boolean =
        runCatching { audioManager.isMusicActive }.getOrDefault(false)

    private fun maybeFetchArtwork(url: String?) {
        if (isDestroyed || url.isNullOrBlank() || url == cachedArtworkUrl) return
        if (artExecutor.isShutdown || artExecutor.isTerminated) return
        cachedArtworkBitmap = null
        try {
            artExecutor.execute {
                if (isDestroyed) return@execute
                fun fetchBmp(targetUrl: String): Bitmap? = runCatching {
                    val req = Request.Builder()
                        .url(targetUrl)
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                        )
                        .build()
                    artHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val bytes = resp.body?.bytes() ?: return@use null
                        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use null
                        scaleBitmap(raw, 360)
                    }
                }.getOrNull()

                var bmp = fetchBmp(url)
                if (bmp == null && "i.ytimg.com/vi/" in url && !url.endsWith("/hqdefault.jpg")) {
                    val ytId = Regex("""/vi/([a-zA-Z0-9_-]{11})/""").find(url)?.groupValues?.getOrNull(1)
                    if (ytId != null) {
                        bmp = fetchBmp("https://i.ytimg.com/vi/$ytId/hqdefault.jpg")
                    }
                }
                if (bmp != null && !isDestroyed) {
                    cachedArtworkUrl = url
                    mainHandler.post {
                        if (isDestroyed || !isStartingOrRunning) return@post
                        cachedArtworkBitmap = bmp
                        syncMediaSession(latestMeta)
                        updateNotification(
                            paused = pausedByOtherApp || pausedByUser || !latestMeta.playing,
                            statusHint = if (pausedByOtherApp) "Paused for other audio" else null
                        )
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Service is tearing down; ignore late artwork fetch requests safely
        }
    }

    private fun scaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    private fun syncMediaSession(meta: MediaRegistry.PlaybackMetadata) {
        if (!::mediaSession.isInitialized) return
        val art = cachedArtworkBitmap ?: fallbackAppBitmap
        val metaBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
        if (meta.durationMs > 0L) {
            metaBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, meta.durationMs)
        }
        if (art != null) {
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art)
        }
        mediaSession.setMetadata(metaBuilder.build())

        val stateCode = if (meta.playing && !pausedByOtherApp && !pausedByUser) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }
        val speed = if (stateCode == PlaybackStateCompat.STATE_PLAYING) meta.playbackSpeed.coerceAtLeast(0.25f) else 0f
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_STOP

        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(stateCode, meta.positionMs.coerceAtLeast(0L), speed, SystemClock.elapsedRealtime())
                .build()
        )
    }

    private fun updateNotification(paused: Boolean, statusHint: String?) {
        runCatching {
            notificationManager.notify(NOTIF_ID, buildNotification(paused, statusHint))
        }
    }

    private fun buildNotification(paused: Boolean, statusHint: String?): Notification {
        val openPending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val prevPending = PendingIntent.getService(
            this,
            3,
            Intent(this, BackgroundPlaybackService::class.java).apply { action = ACTION_PREV },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePending = PendingIntent.getService(
            this,
            2,
            Intent(this, BackgroundPlaybackService::class.java).apply { action = ACTION_TOGGLE_PLAY },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nextPending = PendingIntent.getService(
            this,
            4,
            Intent(this, BackgroundPlaybackService::class.java).apply { action = ACTION_NEXT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this,
            1,
            Intent(this, BackgroundPlaybackService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val mediaStyle = MediaStyle()
            .setMediaSession(mediaSession.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)
            .setShowCancelButton(true)
            .setCancelButtonIntent(stopPending)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(if (paused) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .apply { if (!statusHint.isNullOrBlank()) setSubText(statusHint) }
            .setLargeIcon(cachedArtworkBitmap ?: fallbackAppBitmap)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(!paused)
            .setSilent(true)
            .setContentIntent(openPending)
            .setDeleteIntent(stopPending)
            .addAction(android.R.drawable.ic_media_previous, "Previous", prevPending)
            .addAction(
                if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                if (paused) "Play" else "Pause",
                togglePending
            )
            .addAction(android.R.drawable.ic_media_next, "Next", nextPending)
            .setStyle(mediaStyle)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
