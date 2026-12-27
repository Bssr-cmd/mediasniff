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
import net.mediasniff.android.MediaSniffApp
import net.mediasniff.android.core.AppSettings
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.DownloadEngineMode
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.core.SubtitleOption
import net.mediasniff.android.engine.DownloadService
import java.util.UUID

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MediaSniffApp

    val detectedStreams: StateFlow<List<DetectedStream>> = app.registry.detectedStreams
    val downloads: StateFlow<List<DownloadTask>> = app.registry.downloads
    val engineReady: StateFlow<Boolean> = app.registry.engineReady
    val engineError: StateFlow<String?> = app.registry.engineError

    val settings: StateFlow<AppSettings> = app.preferences.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private val _selectedStream = MutableStateFlow<DetectedStream?>(null)
    val selectedStream: StateFlow<DetectedStream?> = _selectedStream.asStateFlow()

    private val _isFetchingInfo = MutableStateFlow(false)
    val isFetchingInfo: StateFlow<Boolean> = _isFetchingInfo.asStateFlow()

    private val _isUpdatingYtDlp = MutableStateFlow(false)
    val isUpdatingYtDlp: StateFlow<Boolean> = _isUpdatingYtDlp.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    data class PendingYtDlpInspect(
        val url: String,
        val headers: Map<String, String>,
        val reason: String
    )

    private val _pendingYtDlpInspect = MutableStateFlow<PendingYtDlpInspect?>(null)
    val pendingYtDlpInspect: StateFlow<PendingYtDlpInspect?> = _pendingYtDlpInspect.asStateFlow()

    private val _pendingYtDlpRetryTask = MutableStateFlow<DownloadTask?>(null)
    val pendingYtDlpRetryTask: StateFlow<DownloadTask?> = _pendingYtDlpRetryTask.asStateFlow()

    private val promptedFailedTaskIds = mutableSetOf<String>()

    init {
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
    }

    fun dismissYtDlpInspectPrompt() {
        _pendingYtDlpInspect.value = null
    }

    fun dismissYtDlpRetryPrompt() {
        _pendingYtDlpRetryTask.value = null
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

    fun analyzeUrl(rawUrl: String, headers: Map<String, String> = emptyMap()) {
        val url = Protocol.extractFirstUrl(rawUrl) ?: rawUrl.trim().takeIf { it.startsWith("http") }
        if (url == null) {
            showToast("Enter a valid http/https video URL.")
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
            } catch (e: Exception) {
                val reason = e.message?.takeIf { it.isNotBlank() } ?: "On-device extractor could not parse this link."
                if (!StreamFilters.isYouTubeUrl(url)) {
                    _pendingYtDlpInspect.value = PendingYtDlpInspect(url, headers, reason)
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
        selectedAudio: AudioOption? = null
    ) {
        val currentSettings = settings.value
        val ext = if (format.isAudioOnly) {
            format.ext.ifBlank { currentSettings.audioFormat }
        } else {
            format.ext.ifBlank { "mp4" }
        }
        val sanitizedFilename = SmartName.sanitize(
            rawName = customTitle.ifBlank { stream.title },
            ext = ".$ext"
        )
        val targetHeight = format.height.takeIf { it > 0 }
            ?: currentSettings.defaultQuality.toIntOrNull()
            ?: 1080

        val effectiveVideoUrl = format.directUrl ?: stream.url
        val effectiveAudioUrl = selectedAudio?.url ?: format.audioUrl ?: stream.audioUrl
        val isWebPageOnlyUrl = ("instagram.com/" in effectiveVideoUrl.lowercase() ||
            "instagr.am/" in effectiveVideoUrl.lowercase()) && !effectiveVideoUrl.contains(".mp4")

        val engineMode = when (actionMode) {
            DownloadActionMode.YTDLP -> DownloadEngineMode.YTDLP
            DownloadActionMode.MUX -> when {
                stream.type == StreamType.YOUTUBE || StreamFilters.isYouTubeUrl(stream.url) ->
                    DownloadEngineMode.ON_DEVICE_YOUTUBE
                isWebPageOnlyUrl ->
                    if (currentSettings.useYtDlpForInstagram) DownloadEngineMode.YTDLP else DownloadEngineMode.ON_DEVICE_MUX
                ".m3u8" in effectiveVideoUrl.lowercase() || ".mpd" in effectiveVideoUrl.lowercase() ||
                    stream.type == StreamType.HLS || stream.type == StreamType.DASH ->
                    DownloadEngineMode.ON_DEVICE_HLS_DASH
                else -> DownloadEngineMode.ON_DEVICE_MUX
            }
            DownloadActionMode.SMART -> when {
                stream.type == StreamType.YOUTUBE || StreamFilters.isYouTubeUrl(stream.url) ->
                    DownloadEngineMode.ON_DEVICE_YOUTUBE
                isWebPageOnlyUrl -> DownloadEngineMode.YTDLP
                ".m3u8" in effectiveVideoUrl.lowercase() || ".mpd" in effectiveVideoUrl.lowercase() ||
                    stream.type == StreamType.HLS || stream.type == StreamType.DASH ->
                    DownloadEngineMode.ON_DEVICE_HLS_DASH
                format.isDash || (effectiveAudioUrl != null && effectiveAudioUrl != effectiveVideoUrl) ->
                    DownloadEngineMode.ON_DEVICE_MUX
                stream.type == StreamType.DIRECT || format.isDirect ->
                    if (currentSettings.preferDirectHttp && !format.isAudioOnly) DownloadEngineMode.DIRECT_HTTP else DownloadEngineMode.YTDLP
                stream.type == StreamType.INSTAGRAM && format.directUrl != null ->
                    DownloadEngineMode.DIRECT_HTTP
                stream.type == StreamType.VIMEO && format.directUrl != null ->
                    DownloadEngineMode.DIRECT_HTTP
                else -> DownloadEngineMode.YTDLP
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

        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            url = taskUrl,
            title = customTitle.ifBlank { stream.title },
            filename = sanitizedFilename,
            streamType = stream.type,
            formatSelector = format.selector,
            targetHeight = targetHeight,
            isAudioOnly = format.isAudioOnly,
            actionMode = actionMode,
            engineMode = engineMode,
            directVideoUrl = effectiveVideoUrl,
            directAudioUrl = effectiveAudioUrl,
            fallbackVideoUrls = stream.directVideoUrls,
            fallbackAudioUrls = stream.directAudioUrls,
            visitorData = stream.visitorData,
            cachedManifestContent = stream.cachedManifestContent,
            headers = stream.headers,
            useCookies = currentSettings.useWebViewCookies,
            cookieDomainUrl = stream.pageUrl ?: stream.url,
            thumbnailUrl = stream.thumbnailUrl
        )

        DownloadService.enqueue(app, task)
        _selectedStream.value = null
        val modeTag = when (actionMode) {
            DownloadActionMode.SMART -> "Download"
            DownloadActionMode.MUX -> "On-Device Mux"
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

    fun cancelDownload(jobId: String) {
        DownloadService.cancel(app, jobId)
    }

    fun removeDownload(jobId: String) {
        app.registry.removeDownload(jobId)
    }

    fun clearCompleted() {
        app.registry.clearCompleted()
    }

    fun clearDetectedStreams() {
        app.registry.clearDetectedStreams()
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
    fun setUseWebViewCookies(enabled: Boolean) = viewModelScope.launch { app.preferences.setUseWebViewCookies(enabled) }
    fun setPreferDirectHttp(enabled: Boolean) = viewModelScope.launch { app.preferences.setPreferDirectHttp(enabled) }
    fun setDesktopUserAgent(enabled: Boolean) = viewModelScope.launch { app.preferences.setDesktopUserAgent(enabled) }
    fun setUseYtDlpForInstagram(enabled: Boolean) = viewModelScope.launch { app.preferences.setUseYtDlpForInstagram(enabled) }
}
