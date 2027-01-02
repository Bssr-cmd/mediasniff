package net.mediasniff.android.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.mediasniff.android.BuildConfig
import net.mediasniff.android.MediaSniffApp
import net.mediasniff.android.core.AppSettings
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.DetectedPlaylist
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.DownloadEngineMode
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.PlaylistVideoItem
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.core.SubtitleOption
import net.mediasniff.android.data.BrowserStateStore
import net.mediasniff.android.data.SavedBookmarkItem
import net.mediasniff.android.engine.AppUpdateManager
import net.mediasniff.android.engine.DownloadService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MediaSniffApp

    val detectedStreams: StateFlow<List<DetectedStream>> = app.registry.detectedStreams
    val detectedStreamsByTab: StateFlow<Map<String, List<DetectedStream>>> = app.registry.detectedStreamsByTab
    val blockedCount: StateFlow<Int> = app.registry.blockedCount
    val isMediaPlaying: StateFlow<Boolean> = app.registry.isMediaPlaying
    val playingTitle: StateFlow<String?> = app.registry.playingTitle
    val playbackMetadata: StateFlow<net.mediasniff.android.data.MediaRegistry.PlaybackMetadata> = app.registry.playbackMetadata
    val downloads: StateFlow<List<DownloadTask>> = app.registry.downloads

    private val _isFullscreenActive = MutableStateFlow(false)
    val isFullscreenActive: StateFlow<Boolean> = _isFullscreenActive.asStateFlow()

    private val _isSiteFullscreen = MutableStateFlow(false)
    val isSiteFullscreen: StateFlow<Boolean> = _isSiteFullscreen.asStateFlow()

    private val _zoomToFill = MutableStateFlow(false)
    val zoomToFill: StateFlow<Boolean> = _zoomToFill.asStateFlow()

    enum class MediaFocusCommand { STOP_ALL, PAUSE_FOR_FOCUS, RESUME_FROM_FOCUS, DUCK, UNDUCK, MARK_BG_TRANSITION, TRIM_MEMORY, SEEK_TO, SKIP_NEXT, SKIP_PREV }

    private val _mediaFocusEvent = MutableStateFlow<Pair<Int, MediaFocusCommand>?>(null)
    val mediaFocusEvent: StateFlow<Pair<Int, MediaFocusCommand>?> = _mediaFocusEvent.asStateFlow()

    private val _pendingSeekMs = MutableStateFlow(0L)
    val pendingSeekMs: StateFlow<Long> = _pendingSeekMs.asStateFlow()

    private val _manualBackgroundPlayActive = MutableStateFlow(false)
    val manualBackgroundPlayActive: StateFlow<Boolean> = _manualBackgroundPlayActive.asStateFlow()

    private val _currentBrowserUrl = MutableStateFlow<String?>(null)
    val currentBrowserUrl: StateFlow<String?> = _currentBrowserUrl.asStateFlow()

    private val _resumeSeq = MutableStateFlow(0)
    val resumeSeq: StateFlow<Int> = _resumeSeq.asStateFlow()

    private var activeBrowserTabId: String = "tab_1"
    private var manualBgPlayTabId: String? = null

    private var focusSeq = 0

    fun notifyActivityResumed() {
        _resumeSeq.value = _resumeSeq.value + 1
        viewModelScope.launch {
            val lastCheck = app.preferences.getLastUpdateCheckMs()
            if (System.currentTimeMillis() - lastCheck >= 15L * 60_000L) {
                checkForAppUpdate(manual = false)
            }
        }
    }

    fun updateCurrentBrowserUrl(url: String?) {
        _currentBrowserUrl.value = url?.takeIf { it.isNotBlank() }
    }

    fun isMusicActiveSession(): Boolean =
        StreamFilters.isMusicSiteUrl(playbackMetadata.value.pageUrl) ||
            StreamFilters.isMusicSiteUrl(_currentBrowserUrl.value)

    fun isBackgroundPlayAllowedNow(): Boolean =
        settings.value.backgroundPlayEnabled ||
            _manualBackgroundPlayActive.value ||
            isMusicActiveSession()

    fun startBackgroundPlayNow() {
        _manualBackgroundPlayActive.value = true
        manualBgPlayTabId = activeBrowserTabId
        net.mediasniff.android.sniffer.SnifferWebViewFactory.activeMediaHolder?.let { holder ->
            holder.setBackgroundPlayEnabled(true)
            holder.markBgTransition()
            holder.resumePlayback()
        }
        net.mediasniff.android.engine.BackgroundPlaybackService.start(
            app,
            playingTitle.value ?: "Background Playback"
        )
    }

    fun stopManualBackgroundPlay() {
        _manualBackgroundPlayActive.value = false
        manualBgPlayTabId = null
        net.mediasniff.android.sniffer.SnifferWebViewFactory.activeMediaHolder?.setBackgroundPlayEnabled(
            settings.value.backgroundPlayEnabled
        )
        net.mediasniff.android.engine.BackgroundPlaybackService.stop(app)
    }

    fun requestSeekMedia(positionMs: Long) {
        _pendingSeekMs.value = positionMs.coerceAtLeast(0L)
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.SEEK_TO
    }

    fun requestSkipNext() {
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.SKIP_NEXT
    }

    fun requestSkipPrev() {
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.SKIP_PREV
    }

    fun setFullscreenActive(active: Boolean) {
        _isFullscreenActive.value = active
        if (!active) _zoomToFill.value = false
    }

    fun setSiteFullscreen(enabled: Boolean) {
        _isSiteFullscreen.value = enabled
    }

    fun setZoomToFill(enabled: Boolean) {
        _zoomToFill.value = enabled
    }

    fun markBackgroundTransition() {
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.MARK_BG_TRANSITION
    }

    fun requestMemoryTrim() {
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.TRIM_MEMORY
    }

    fun requestPauseAllMedia() {
        _manualBackgroundPlayActive.value = false
        manualBgPlayTabId = null
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.STOP_ALL
        app.registry.updateMediaPlayState(false, null)
    }

    fun requestAudioFocusPause() {
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.PAUSE_FOR_FOCUS
    }

    fun requestAudioFocusResume() {
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to MediaFocusCommand.RESUME_FROM_FOCUS
    }

    fun requestAudioFocusDuck(ducked: Boolean) {
        focusSeq += 1
        _mediaFocusEvent.value = focusSeq to (if (ducked) MediaFocusCommand.DUCK else MediaFocusCommand.UNDUCK)
    }
    val engineReady: StateFlow<Boolean> = app.registry.engineReady
    val engineError: StateFlow<String?> = app.registry.engineError

    val settings: StateFlow<AppSettings> = app.preferences.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private val _selectedStream = MutableStateFlow<DetectedStream?>(null)
    val selectedStream: StateFlow<DetectedStream?> = _selectedStream.asStateFlow()

    private val _selectedPlaylist = MutableStateFlow<DetectedPlaylist?>(null)
    val selectedPlaylist: StateFlow<DetectedPlaylist?> = _selectedPlaylist.asStateFlow()

    private val browserStore by lazy { BrowserStateStore(app) }
    private val _bookmarks = MutableStateFlow<List<SavedBookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<SavedBookmarkItem>> = _bookmarks.asStateFlow()

    private val _cacheUsageBytes = MutableStateFlow(0L)
    val cacheUsageBytes: StateFlow<Long> = _cacheUsageBytes.asStateFlow()

    private val _isFetchingInfo = MutableStateFlow(false)
    val isFetchingInfo: StateFlow<Boolean> = _isFetchingInfo.asStateFlow()

    private val _isUpdatingYtDlp = MutableStateFlow(false)
    val isUpdatingYtDlp: StateFlow<Boolean> = _isUpdatingYtDlp.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    data class PendingYtDlpInspect(
        val url: String,
        val headers: Map<String, String>,
        val reason: String,
        val isInstagram: Boolean = false
    )

    private val _pendingYtDlpInspect = MutableStateFlow<PendingYtDlpInspect?>(null)
    val pendingYtDlpInspect: StateFlow<PendingYtDlpInspect?> = _pendingYtDlpInspect.asStateFlow()

    private val _pendingYtDlpRetryTask = MutableStateFlow<DownloadTask?>(null)
    val pendingYtDlpRetryTask: StateFlow<DownloadTask?> = _pendingYtDlpRetryTask.asStateFlow()

    private val _clipboardPromptUrl = MutableStateFlow<String?>(null)
    val clipboardPromptUrl: StateFlow<String?> = _clipboardPromptUrl.asStateFlow()

    private val _snifferNavigateUrl = MutableStateFlow<String?>(null)
    val snifferNavigateUrl: StateFlow<String?> = _snifferNavigateUrl.asStateFlow()

    private val _autoOpenStreamOnDetect = MutableStateFlow(false)
    val autoOpenStreamOnDetect: StateFlow<Boolean> = _autoOpenStreamOnDetect.asStateFlow()

    private val _availableUpdate = MutableStateFlow<AppUpdateManager.AppReleaseInfo?>(null)
    val availableUpdate: StateFlow<AppUpdateManager.AppReleaseInfo?> = _availableUpdate.asStateFlow()

    private val _isCheckingUpdates = MutableStateFlow(false)
    val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

    private val _updateDownloadProgress = MutableStateFlow<Float?>(null)
    val updateDownloadProgress: StateFlow<Float?> = _updateDownloadProgress.asStateFlow()

    private val _updateStatusText = MutableStateFlow<String?>(null)
    val updateStatusText: StateFlow<String?> = _updateStatusText.asStateFlow()

    private val _changelogText = MutableStateFlow<String?>(null)
    val changelogText: StateFlow<String?> = _changelogText.asStateFlow()

    private var pendingInstallApk: java.io.File? = null

    private var lastSeenClipboardUrl: String? = null
    private val promptedFailedTaskIds = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            playbackMetadata.collect { meta ->
                net.mediasniff.android.engine.BackgroundPlaybackService.notifyMediaState(meta)
            }
        }
        viewModelScope.launch {
            downloads.collect { list ->
                val newlyFailed = list.firstOrNull {
                    it.status == net.mediasniff.android.core.DownloadStatus.FAILED &&
                        it.canOfferYtDlpFallback &&
                        it.id !in promptedFailedTaskIds
                }
                if (newlyFailed != null) {
                    promptedFailedTaskIds.add(newlyFailed.id)
                    _pendingYtDlpRetryTask.value = newlyFailed
                }
            }
        }
        viewModelScope.launch {
            detectedStreams.collect { list ->
                val cur = _selectedStream.value ?: return@collect
                val updated = list.firstOrNull { it.id == cur.id } ?: return@collect
                if (updated != cur) {
                    _selectedStream.value = updated
                }
            }
        }
        viewModelScope.launch {
            kotlinx.coroutines.delay(1800L)
            checkForAppUpdate(manual = false)
        }
        viewModelScope.launch(Dispatchers.IO) {
            _bookmarks.value = browserStore.loadBookmarks()
            _cacheUsageBytes.value = computeCacheSizeBytes(app)
        }
    }

    fun dismissYtDlpInspectPrompt() {
        _pendingYtDlpInspect.value = null
    }

    fun dismissYtDlpRetryPrompt() {
        _pendingYtDlpRetryTask.value = null
    }

    fun onClipboardUrlDetected(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http", ignoreCase = true)) return
        if (clean == lastSeenClipboardUrl) return
        lastSeenClipboardUrl = clean
        _clipboardPromptUrl.value = clean
    }

    fun markUrlHandledFromShare(url: String) {
        lastSeenClipboardUrl = url.trim()
        _clipboardPromptUrl.value = null
    }

    fun dismissClipboardPrompt() {
        _clipboardPromptUrl.value = null
    }

    fun openUrlInSniffer(url: String, autoOpenOnDetect: Boolean = false) {
        _clipboardPromptUrl.value = null
        _pendingYtDlpInspect.value = null
        _selectedStream.value = null
        _autoOpenStreamOnDetect.value = autoOpenOnDetect
        _snifferNavigateUrl.value = url.trim()
    }

    fun confirmClipboardLink() {
        val url = _clipboardPromptUrl.value ?: return
        _clipboardPromptUrl.value = null
        analyzeUrl(url, autoOpenSnifferOnFail = true)
    }

    fun consumeAutoOpenStream() {
        _autoOpenStreamOnDetect.value = false
    }

    fun consumeSnifferNavigate() {
        _snifferNavigateUrl.value = null
    }

    fun confirmYtDlpInspect() {
        val pending = _pendingYtDlpInspect.value ?: return
        _pendingYtDlpInspect.value = null
        _isFetchingInfo.value = true
        viewModelScope.launch {
            try {
                val info = app.downloadEngine.fetchInfoWithYtDlp(
                    url = pending.url,
                    headers = pending.headers,
                    useCookies = settings.value.useWebViewCookies
                )
                app.registry.upsertStream(info)
                _selectedStream.value = info
            } catch (e: Exception) {
                val classified = Protocol.classifyError(e.message, e)
                showToast("yt-dlp could not inspect link: ${classified.message}")
            } finally {
                _isFetchingInfo.value = false
            }
        }
    }

    fun retryFailedTask(failedTask: DownloadTask) {
        val retried = failedTask.copy(
            id = UUID.randomUUID().toString(),
            status = net.mediasniff.android.core.DownloadStatus.QUEUED,
            progress = 0f,
            etaSeconds = -1L,
            statusLine = "Retrying...",
            errorMessage = null,
            errorType = null,
            createdAt = System.currentTimeMillis(),
            completedAt = null
        )
        app.registry.removeDownload(failedTask.id)
        DownloadService.enqueue(app, retried)
        showToast("Retrying: ${retried.filename}")
    }

    fun retryFailedWithYtDlp(failedTask: DownloadTask) {
        _pendingYtDlpRetryTask.value = null
        val ytdlpTask = failedTask.copy(
            id = UUID.randomUUID().toString(),
            actionMode = DownloadActionMode.YTDLP,
            engineMode = DownloadEngineMode.YTDLP,
            status = net.mediasniff.android.core.DownloadStatus.QUEUED,
            progress = 0f,
            etaSeconds = -1L,
            statusLine = "Queued (yt-dlp)...",
            errorMessage = null,
            errorType = null,
            canOfferYtDlpFallback = false,
            createdAt = System.currentTimeMillis(),
            completedAt = null
        )
        app.registry.removeDownload(failedTask.id)
        DownloadService.enqueue(app, ytdlpTask)
        showToast("Retrying with yt-dlp: ${ytdlpTask.filename}")
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    fun openStreamSheet(stream: DetectedStream) {
        _selectedStream.value = stream
    }

    fun closeStreamSheet() {
        _selectedStream.value = null
    }

    fun closePlaylistBatch() {
        _selectedPlaylist.value = null
    }

    fun openPlaylistBatch(playlistUrl: String) {
        if (_isFetchingInfo.value) return
        _selectedStream.value = null
        _isFetchingInfo.value = true
        viewModelScope.launch {
            try {
                val pl = app.youTubeEngine.fetchPlaylist(playlistUrl)
                    ?: app.downloadEngine.fetchPlaylistWithYtDlp(playlistUrl)
                if (pl != null && pl.videos.isNotEmpty()) {
                    _selectedPlaylist.value = pl
                } else {
                    showToast("Could not load playlist videos.")
                }
            } catch (e: Exception) {
                showToast("Playlist load failed: ${e.message ?: "unknown error"}")
            } finally {
                _isFetchingInfo.value = false
            }
        }
    }

    fun queuePlaylistBatch(
        playlist: DetectedPlaylist,
        selectedVideos: List<PlaylistVideoItem>,
        qualityHeight: Int,
        isAudioOnly: Boolean,
        audioExt: String,
        embedMkv: Boolean,
        useYtDlp: Boolean
    ) {
        if (selectedVideos.isEmpty()) return
        val currentSettings = settings.value
        val ext = when {
            isAudioOnly -> audioExt.ifBlank { "m4a" }
            embedMkv -> "mkv"
            else -> "mp4"
        }
        val baseSelector = if (isAudioOnly) {
            "bestaudio/best"
        } else {
            "bestvideo[height<=$qualityHeight][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$qualityHeight]+bestaudio/best[height<=$qualityHeight]/best"
        }
        val mode = if (useYtDlp) DownloadActionMode.YTDLP else if (isAudioOnly) DownloadActionMode.AUDIO else DownloadActionMode.SMART
        val engine = if (useYtDlp) DownloadEngineMode.YTDLP else DownloadEngineMode.ON_DEVICE_YOUTUBE

        val playlistFolder = SmartName.sanitizeFolderName(playlist.title)

        selectedVideos.forEach { video ->
            val rawName = if (video.channel != null && !video.title.startsWith(video.channel, ignoreCase = true)) {
                "${video.channel} - ${video.title}"
            } else {
                video.title
            }
            val cleanBase = if (isAudioOnly) SmartName.stripQualityTagForAudio(rawName) else rawName
            val sanitizedFilename = SmartName.sanitize(cleanBase, ext = ".$ext")
            val task = DownloadTask(
                id = UUID.randomUUID().toString(),
                url = video.url,
                title = cleanBase,
                filename = sanitizedFilename,
                streamType = StreamType.YOUTUBE,
                formatSelector = baseSelector,
                targetHeight = qualityHeight,
                isAudioOnly = isAudioOnly,
                actionMode = mode,
                engineMode = engine,
                embedMkv = !isAudioOnly && embedMkv,
                useCookies = currentSettings.useWebViewCookies,
                cookieDomainUrl = playlist.url,
                thumbnailUrl = video.thumbnailUrl,
                folderName = playlistFolder,
                durationSec = video.durationSec
            )
            DownloadService.enqueue(app, task)
        }
        _selectedPlaylist.value = null
        showToast("Queued ${selectedVideos.size} items from ${playlist.title}")
    }

    fun analyzeUrl(
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        autoOpenSnifferOnFail: Boolean = false
    ) {
        val url = Protocol.extractFirstUrl(rawUrl) ?: rawUrl.trim().takeIf { it.startsWith("http") }
        if (url == null) {
            showToast("Enter a valid http/https video URL.")
            return
        }

        if (StreamFilters.isPureYouTubePlaylistUrl(url)) {
            openPlaylistBatch(url)
            return
        }

        _isFetchingInfo.value = true
        viewModelScope.launch {
            try {
                val info = app.downloadEngine.fetchInfoOnDevice(
                    url = url,
                    headers = headers,
                    useCookies = settings.value.useWebViewCookies,
                    allowYtDlpForInstagram = settings.value.useYtDlpForInstagram
                )
                app.registry.upsertStream(info)
                _selectedStream.value = info
            } catch (e: net.mediasniff.android.engine.DownloadEngine.InstagramBlockedException) {
                if (autoOpenSnifferOnFail) {
                    showToast("Opening in Sniffer browser to capture stream...")
                    openUrlInSniffer(e.resolvedUrl, autoOpenOnDetect = true)
                } else {
                    _pendingYtDlpInspect.value = PendingYtDlpInspect(e.resolvedUrl, headers, e.message ?: "Instagram blocked link.", isInstagram = true)
                }
            } catch (e: Exception) {
                val reason = e.message?.takeIf { it.isNotBlank() } ?: "On-device extractor could not parse this link."
                val lowerUrl = url.lowercase()
                val isIg = "instagram.com" in lowerUrl || "instagr.am" in lowerUrl
                if (autoOpenSnifferOnFail) {
                    showToast("Opening in Sniffer browser to capture stream...")
                    openUrlInSniffer(url, autoOpenOnDetect = true)
                } else if (isIg) {
                    _pendingYtDlpInspect.value = PendingYtDlpInspect(url, headers, reason, isInstagram = true)
                } else {
                    val classified = Protocol.classifyError(reason, e)
                    showToast("Could not inspect link: ${classified.message}")
                }
            } finally {
                _isFetchingInfo.value = false
            }
        }
    }

    fun refreshStreamInfo(stream: DetectedStream) {
        analyzeUrl(stream.pageUrl ?: stream.url, stream.headers)
    }

    fun startDownload(
        stream: DetectedStream,
        format: FormatOption,
        customTitle: String,
        actionMode: DownloadActionMode = DownloadActionMode.SMART,
        selectedAudios: List<AudioOption> = emptyList(),
        selectedSubtitles: List<SubtitleOption> = emptyList(),
        embedMkv: Boolean = false
    ) {
        val currentSettings = settings.value
        val effectiveAudioOnly = actionMode == DownloadActionMode.AUDIO || format.isAudioOnly
        val activeAudios = if (effectiveAudioOnly && selectedAudios.any { it.url == "__NONE__" }) {
            emptyList()
        } else {
            selectedAudios
        }
        val primaryAudio = activeAudios.firstOrNull()
        val wantsMkv = !effectiveAudioOnly && (
            embedMkv ||
                activeAudios.size > 1 ||
                (embedMkv && selectedSubtitles.isNotEmpty()) ||
                format.ext.equals("mkv", ignoreCase = true)
            )
        val ext = when {
            effectiveAudioOnly -> if (format.isAudioOnly && format.ext.isNotBlank()) format.ext else currentSettings.audioFormat.ifBlank { "m4a" }
            wantsMkv -> "mkv"
            else -> format.ext.ifBlank { "mp4" }
        }
        val baseTitle = if (effectiveAudioOnly) {
            SmartName.stripQualityTagForAudio(customTitle.ifBlank { stream.title })
        } else {
            customTitle.ifBlank { stream.title }
        }
        val sanitizedFilename = SmartName.sanitize(
            rawName = baseTitle,
            ext = ".$ext"
        )
        val targetHeight = format.height.takeIf { it > 0 }
            ?: currentSettings.defaultQuality.toIntOrNull()
            ?: 1080

        val effectiveVideoUrl = format.directUrl ?: stream.url
        val lowerEffectiveVideo = effectiveVideoUrl.lowercase()
        val isAdaptiveOrManifest = format.isDash ||
            ".m3u8" in lowerEffectiveVideo ||
            ".mpd" in lowerEffectiveVideo ||
            "master.json" in lowerEffectiveVideo ||
            stream.type == StreamType.HLS ||
            stream.type == StreamType.DASH ||
            stream.type == StreamType.VIMEO
        val effectiveAudioUrl = if (primaryAudio?.url == "__NONE__") {
            null
        } else {
            primaryAudio?.url?.takeIf { it.isNotBlank() }
                ?: format.audioUrl
                ?: stream.audioUrl
                ?: if (isAdaptiveOrManifest && !format.isDirect) stream.audioRenditions.firstOrNull()?.url else null
        }
        val isWebPageOnlyUrl = ("instagram.com/" in lowerEffectiveVideo ||
            "instagr.am/" in lowerEffectiveVideo) && !effectiveVideoUrl.contains(".mp4")

        val engineMode = when (actionMode) {
            DownloadActionMode.YTDLP -> DownloadEngineMode.YTDLP
            DownloadActionMode.MUX, DownloadActionMode.AUDIO -> when {
                stream.type == StreamType.YOUTUBE || StreamFilters.isYouTubeUrl(stream.url) ->
                    DownloadEngineMode.ON_DEVICE_YOUTUBE
                isWebPageOnlyUrl ->
                    if (currentSettings.useYtDlpForInstagram) DownloadEngineMode.YTDLP else DownloadEngineMode.ON_DEVICE_MUX
                ".m3u8" in lowerEffectiveVideo || ".mpd" in lowerEffectiveVideo || "master.json" in lowerEffectiveVideo ||
                    stream.type == StreamType.HLS || stream.type == StreamType.DASH ->
                    DownloadEngineMode.ON_DEVICE_HLS_DASH
                else -> DownloadEngineMode.ON_DEVICE_MUX
            }
            DownloadActionMode.SMART -> when {
                stream.type == StreamType.YOUTUBE || StreamFilters.isYouTubeUrl(stream.url) ->
                    DownloadEngineMode.ON_DEVICE_YOUTUBE
                isWebPageOnlyUrl -> DownloadEngineMode.YTDLP
                ".m3u8" in lowerEffectiveVideo || ".mpd" in lowerEffectiveVideo || "master.json" in lowerEffectiveVideo ||
                    stream.type == StreamType.HLS || stream.type == StreamType.DASH ->
                    DownloadEngineMode.ON_DEVICE_HLS_DASH
                wantsMkv || format.isDash || (effectiveAudioUrl != null && effectiveAudioUrl != effectiveVideoUrl) ->
                    DownloadEngineMode.ON_DEVICE_MUX
                stream.type == StreamType.DIRECT || format.isDirect ->
                    DownloadEngineMode.DIRECT_HTTP
                stream.type == StreamType.INSTAGRAM && format.directUrl != null ->
                    DownloadEngineMode.DIRECT_HTTP
                stream.type == StreamType.VIMEO && format.directUrl != null ->
                    DownloadEngineMode.DIRECT_HTTP
                stream.type == StreamType.INSTAGRAM ->
                    DownloadEngineMode.YTDLP
                else -> DownloadEngineMode.DIRECT_HTTP
            }
        }

        // Keep Instagram/Vimeo direct CDN URL for SMART & MUX, and canonical page URL for YTDLP
        val taskUrl = if (engineMode == DownloadEngineMode.YTDLP && !stream.pageUrl.isNullOrBlank() &&
            (stream.type == StreamType.YOUTUBE || stream.type == StreamType.INSTAGRAM || stream.type == StreamType.VIMEO)
        ) {
            stream.pageUrl
        } else {
            stream.url
        }

        val fallbackAudioWithVimeo = if (stream.type == StreamType.VIMEO && primaryAudio?.language?.isNotBlank() == true) {
            stream.directAudioUrls + ("vimeo_aid" to primaryAudio.language)
        } else {
            stream.directAudioUrls
        }

        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            url = taskUrl,
            title = baseTitle,
            filename = sanitizedFilename,
            streamType = stream.type,
            formatSelector = if (effectiveAudioOnly) "bestaudio/best" else format.selector,
            targetHeight = targetHeight,
            isAudioOnly = effectiveAudioOnly,
            actionMode = actionMode,
            engineMode = engineMode,
            directVideoUrl = effectiveVideoUrl,
            directAudioUrl = effectiveAudioUrl,
            fallbackVideoUrls = stream.directVideoUrls,
            fallbackAudioUrls = fallbackAudioWithVimeo,
            visitorData = stream.visitorData,
            poToken = stream.poToken,
            jsUrl = stream.jsUrl,
            serverAbrStreamingUrl = stream.serverAbrStreamingUrl,
            videoPlaybackUstreamerConfig = stream.videoPlaybackUstreamerConfig,
            rawAdaptiveFormats = stream.rawAdaptiveFormats,
            rawFormats = stream.rawFormats,
            selectedAudios = activeAudios,
            selectedSubtitles = if (wantsMkv) selectedSubtitles else emptyList(),
            embedMkv = wantsMkv,
            cachedManifestContent = stream.cachedManifestContent,
            headers = stream.headers,
            useCookies = currentSettings.useWebViewCookies,
            cookieDomainUrl = stream.pageUrl ?: stream.url,
            thumbnailUrl = stream.thumbnailUrl,
            durationSec = stream.durationSec
        )

        DownloadService.enqueue(app, task)
        _selectedStream.value = null
        val modeTag = when (actionMode) {
            DownloadActionMode.SMART -> if (wantsMkv) "MKV Download" else "Download"
            DownloadActionMode.MUX -> if (wantsMkv) "MKV Mux" else "On-Device Mux"
            DownloadActionMode.AUDIO -> "Audio"
            DownloadActionMode.YTDLP -> "yt-dlp"
        }
        showToast("$modeTag started: $sanitizedFilename")
    }

    fun downloadSubtitle(stream: DetectedStream, subtitle: SubtitleOption, customTitle: String) {
        val filename = SmartName.sanitize(
            rawName = "${customTitle.ifBlank { stream.title }}_${subtitle.language ?: subtitle.label}",
            ext = ".${subtitle.ext.ifBlank { "vtt" }}"
        )
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            url = subtitle.url,
            title = "$customTitle (${subtitle.label})",
            filename = filename,
            streamType = StreamType.DIRECT,
            formatSelector = "best",
            actionMode = DownloadActionMode.SMART,
            engineMode = DownloadEngineMode.DIRECT_HTTP,
            directVideoUrl = subtitle.url,
            headers = stream.headers
        )
        DownloadService.enqueue(app, task)
        showToast("Downloading subtitle: $filename")
    }

    fun pauseDownload(jobId: String) {
        DownloadService.pause(app, jobId)
    }

    fun resumeDownload(task: DownloadTask) {
        val fullTask = app.registry.getPausedTask(task.id) ?: task
        DownloadService.resume(app, fullTask)
        showToast("Resuming: ${fullTask.filename}")
    }

    fun cancelDownload(jobId: String) {
        DownloadService.cancel(app, jobId)
    }

    fun removeDownload(jobId: String) {
        DownloadService.dismissNotification(app, jobId)
        app.registry.removeDownload(jobId)
    }

    fun clearCompleted() {
        app.registry.clearCompleted()
    }

    fun clearDetectedStreams(tabId: String? = null) {
        if (tabId != null) app.registry.clearDetectedStreams(tabId) else app.registry.clearDetectedStreams()
    }

    fun setActiveBrowserTab(tabId: String) {
        activeBrowserTabId = tabId
        if (_manualBackgroundPlayActive.value && manualBgPlayTabId != null && manualBgPlayTabId != tabId) {
            stopManualBackgroundPlay()
        }
        app.registry.setActiveTab(tabId)
    }

    fun removeBrowserTab(tabId: String) {
        app.registry.removeTab(tabId)
    }

    fun openDownloadedFile(context: Context, task: DownloadTask) {
        val uriStr = task.outputUri ?: return
        runCatching {
            val uri = Uri.parse(uriStr)
            val mime = if (task.isAudioOnly) "audio/*" else "video/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Open with"))
        }.onFailure {
            showToast("No app found to open ${task.filename}")
        }
    }

    fun copyUrl(context: Context, url: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("MediaSniff URL", url))
        showToast("URL copied to clipboard")
    }

    fun updateYtDlp() {
        if (_isUpdatingYtDlp.value) return
        _isUpdatingYtDlp.value = true
        viewModelScope.launch {
            try {
                val result = app.downloadEngine.updateYtDlp()
                app.preferences.setYtDlpVersion(app.downloadEngine.currentVersion())
                showToast("yt-dlp update: $result")
            } catch (e: Exception) {
                showToast("yt-dlp update failed: ${e.message ?: "unknown error"}")
            } finally {
                _isUpdatingYtDlp.value = false
            }
        }
    }

    fun setDefaultQuality(q: String) = viewModelScope.launch { app.preferences.setDefaultQuality(q) }
    fun setAudioFormat(fmt: String) = viewModelScope.launch { app.preferences.setAudioFormat(fmt) }
    fun setThemeMode(mode: net.mediasniff.android.core.AppThemeMode) = viewModelScope.launch { app.preferences.setThemeMode(mode) }
    fun setUseWebViewCookies(enabled: Boolean) = viewModelScope.launch { app.preferences.setUseWebViewCookies(enabled) }
    fun setPreferDirectHttp(enabled: Boolean) = viewModelScope.launch { app.preferences.setPreferDirectHttp(enabled) }
    fun setDesktopUserAgent(enabled: Boolean) = viewModelScope.launch { app.preferences.setDesktopUserAgent(enabled) }
    fun setUseYtDlpForInstagram(enabled: Boolean) = viewModelScope.launch { app.preferences.setUseYtDlpForInstagram(enabled) }
    fun setAdBlockEnabled(enabled: Boolean) = viewModelScope.launch { app.preferences.setAdBlockEnabled(enabled) }
    fun setSnifferEnabled(enabled: Boolean) = viewModelScope.launch { app.preferences.setSnifferEnabled(enabled) }
    fun setBackgroundPlayEnabled(enabled: Boolean) = viewModelScope.launch { app.preferences.setBackgroundPlayEnabled(enabled) }
    fun setMaxConcurrentDownloads(limit: Int) = viewModelScope.launch { app.preferences.setMaxConcurrentDownloads(limit) }
    fun setWifiOnlyDownloads(enabled: Boolean) = viewModelScope.launch { app.preferences.setWifiOnlyDownloads(enabled) }

    fun setCustomDownloadFolder(context: Context, treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            }
            val label = buildCustomFolderLabel(treeUri)
            app.preferences.setCustomDownloadLocation(treeUri.toString(), label)
            showToast("Download folder set to $label")
        }
    }

    fun resetCustomDownloadFolder() {
        viewModelScope.launch {
            app.preferences.setCustomDownloadLocation(null, null)
            showToast("Download folder reset to Downloads/MediaSniff")
        }
    }

    private fun buildCustomFolderLabel(treeUri: Uri): String {
        val lastSeg = treeUri.lastPathSegment.orEmpty()
        val rel = lastSeg.substringAfter(':', lastSeg).trim('/').ifBlank { "Custom Folder" }
        return if (rel.startsWith("Download/", ignoreCase = true) || rel.equals("Download", ignoreCase = true)) {
            "Downloads/${rel.removePrefix("Download").trim('/')}"
                .trimEnd('/')
        } else {
            rel
        }
    }

    fun clearSiteData(context: Context) {
        runCatching {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.CookieManager.getInstance().flush()
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
        clearAppCaches(context, customToast = "Cookies, site storage & cache cleared")
    }

    fun toggleBookmark(title: String, url: String) {
        val (updated, added) = browserStore.toggleBookmark(title, url)
        _bookmarks.value = updated
        showToast(if (added) "Saved to Bookmarks" else "Removed from Bookmarks")
    }

    fun removeBookmark(id: String) {
        _bookmarks.value = browserStore.removeBookmark(id)
    }

    fun refreshCacheUsage(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            _cacheUsageBytes.value = computeCacheSizeBytes(context)
        }
    }

    fun clearAppCaches(context: Context, customToast: String = "Cache cleared cleanly") {
        net.mediasniff.android.sniffer.SnifferWebViewFactory.clearAllWebCaches()
        viewModelScope.launch(Dispatchers.IO) {
            val activeIds = downloads.value
                .filter {
                    it.status == net.mediasniff.android.core.DownloadStatus.RUNNING ||
                        it.status == net.mediasniff.android.core.DownloadStatus.QUEUED ||
                        it.status == net.mediasniff.android.core.DownloadStatus.PAUSED
                }
                .mapTo(mutableSetOf()) { "dl_${it.id}" }

            fun cleanDirSafe(dir: File?, keepPrefixes: Set<String> = emptySet()) {
                dir?.listFiles()?.forEach { child ->
                    if (child.name in keepPrefixes) return@forEach
                    if (child.name.startsWith("dl_") && child.name in activeIds) return@forEach
                    runCatching { child.deleteRecursively() }
                }
            }
            cleanDirSafe(context.cacheDir, setOf("WebView", "HTTP"))
            // Also wipe Android WebView HTTP cache directories inside cacheDir/WebView safely
            File(context.cacheDir, "WebView/Default/HTTP Cache").let { runCatching { it.deleteRecursively() } }
            File(context.cacheDir, "image_cache").let { runCatching { it.deleteRecursively() } }

            val afterBytes = computeCacheSizeBytes(context)
            _cacheUsageBytes.value = afterBytes
            withContext(Dispatchers.Main) {
                showToast(customToast)
            }
        }
    }

    private fun computeCacheSizeBytes(context: Context): Long {
        fun dirSize(f: File?): Long {
            if (f == null || !f.exists()) return 0L
            if (f.isFile) return f.length()
            var total = 0L
            f.listFiles()?.forEach { total += dirSize(it) }
            return total
        }
        return dirSize(context.cacheDir)
    }

    fun checkForAppUpdate(manual: Boolean) {
        if (_isCheckingUpdates.value) return
        viewModelScope.launch {
            if (!manual) {
                val lastCheck = app.preferences.getLastUpdateCheckMs()
                if (System.currentTimeMillis() - lastCheck < 60_000L) return@launch
            }
            _isCheckingUpdates.value = true
            try {
                when (val res = app.appUpdateManager.checkLatestRelease()) {
                    is AppUpdateManager.CheckResult.UpdateAvailable -> {
                        app.preferences.setLastUpdateCheckMs(System.currentTimeMillis())
                        val skipped = app.preferences.getSkippedUpdateTag()
                        if (manual || res.release.tagName != skipped) {
                            _availableUpdate.value = res.release
                        }
                    }
                    is AppUpdateManager.CheckResult.UpToDate -> {
                        app.preferences.setLastUpdateCheckMs(System.currentTimeMillis())
                        if (manual) showToast("MediaSniff is up to date (v${BuildConfig.VERSION_NAME})")
                    }
                    is AppUpdateManager.CheckResult.Error -> {
                        if (manual) showToast(res.message)
                    }
                }
            } finally {
                _isCheckingUpdates.value = false
            }
        }
    }

    fun openChangelog() {
        viewModelScope.launch {
            _changelogText.value = app.appUpdateManager.fetchChangelogNotes()
        }
    }

    fun closeChangelog() {
        _changelogText.value = null
    }

    fun dismissUpdateDialog() {
        if (_updateDownloadProgress.value != null) return
        _availableUpdate.value = null
        _updateStatusText.value = null
    }

    fun skipAvailableUpdate() {
        val release = _availableUpdate.value ?: return
        viewModelScope.launch {
            app.preferences.setSkippedUpdateTag(release.tagName)
        }
        _availableUpdate.value = null
        _updateStatusText.value = null
    }

    fun downloadAndInstallUpdate(context: Context) {
        val release = _availableUpdate.value ?: return
        if (_updateDownloadProgress.value != null) return
        viewModelScope.launch {
            _updateDownloadProgress.value = 0f
            _updateStatusText.value = "Starting download..."
            try {
                val apkFile = app.appUpdateManager.downloadApk(release) { pct, dlBytes, totalBytes ->
                    _updateDownloadProgress.value = pct / 100f
                    val dlMb = dlBytes / (1024f * 1024f)
                    val totalMb = if (totalBytes > 0L) totalBytes / (1024f * 1024f) else 0f
                    _updateStatusText.value = if (totalMb > 0f) {
                        String.format(java.util.Locale.US, "Downloading %.1f / %.1f MB (%d%%)", dlMb, totalMb, pct.toInt())
                    } else {
                        String.format(java.util.Locale.US, "Downloading %.1f MB...", dlMb)
                    }
                }
                _updateDownloadProgress.value = null
                _updateStatusText.value = null
                when (app.appUpdateManager.launchInstaller(context, apkFile)) {
                    AppUpdateManager.InstallLaunchOutcome.LAUNCHED -> {
                        pendingInstallApk = null
                        _availableUpdate.value = null
                    }
                    AppUpdateManager.InstallLaunchOutcome.PERMISSION_REQUIRED -> {
                        pendingInstallApk = apkFile
                        showToast("Allow MediaSniff to install updates, then press Back")
                    }
                    AppUpdateManager.InstallLaunchOutcome.FAILED -> {
                        showToast("Could not open Android package installer")
                    }
                }
            } catch (e: Exception) {
                _updateDownloadProgress.value = null
                _updateStatusText.value = null
                showToast("Update download failed: ${e.message ?: "unknown error"}")
            }
        }
    }

    fun resumePendingInstallIfReady(context: Context) {
        val apk = pendingInstallApk ?: return
        if (app.appUpdateManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            when (app.appUpdateManager.launchInstaller(context, apk)) {
                AppUpdateManager.InstallLaunchOutcome.LAUNCHED -> _availableUpdate.value = null
                AppUpdateManager.InstallLaunchOutcome.FAILED -> showToast("Could not launch installer")
                AppUpdateManager.InstallLaunchOutcome.PERMISSION_REQUIRED -> Unit
            }
        }
    }
}
