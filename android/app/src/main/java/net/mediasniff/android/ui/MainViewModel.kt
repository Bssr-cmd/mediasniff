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
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadEngineMode
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamType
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
                val info = app.downloadEngine.fetchInfo(
                    url = url,
                    headers = headers,
                    useCookies = settings.value.useWebViewCookies
                )
                app.registry.upsertStream(info)
                _selectedStream.value = info
            } catch (e: Exception) {
                val classified = Protocol.classifyError(e.message, e)
                showToast("Could not inspect link: ${classified.message}")
            } finally {
                _isFetchingInfo.value = false
            }
        }
    }

    fun refreshStreamInfo(stream: DetectedStream) {
        analyzeUrl(stream.url, stream.headers)
    }

    fun startDownload(stream: DetectedStream, format: FormatOption, customTitle: String) {
        val currentSettings = settings.value
        val ext = if (format.isAudioOnly) format.ext.ifBlank { currentSettings.audioFormat } else format.ext.ifBlank { "mp4" }
        val sanitizedFilename = SmartName.sanitize(
            rawName = customTitle.ifBlank { stream.title },
            ext = ".$ext"
        )

        val useDirectHttp = currentSettings.preferDirectHttp &&
            stream.type == StreamType.DIRECT &&
            !format.isAudioOnly

        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            url = stream.url,
            title = customTitle.ifBlank { stream.title },
            filename = sanitizedFilename,
            streamType = stream.type,
            formatSelector = format.selector,
            isAudioOnly = format.isAudioOnly,
            engineMode = if (useDirectHttp) DownloadEngineMode.DIRECT_HTTP else DownloadEngineMode.YTDLP,
            headers = stream.headers,
            useCookies = currentSettings.useWebViewCookies,
            cookieDomainUrl = stream.pageUrl ?: stream.url,
            thumbnailUrl = stream.thumbnailUrl
        )

        DownloadService.enqueue(app, task)
        _selectedStream.value = null
        showToast("Download started: $sanitizedFilename")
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
}
