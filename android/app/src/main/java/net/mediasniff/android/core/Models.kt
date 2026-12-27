package net.mediasniff.android.core

enum class StreamType(val label: String) {
    YOUTUBE("YouTube"),
    INSTAGRAM("Instagram"),
    VIMEO("Vimeo"),
    HLS("HLS"),
    DASH("DASH"),
    DIRECT("Direct"),
    WEBPAGE("Page")
}

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class DownloadEngineMode {
    YTDLP,
    DIRECT_HTTP
}

data class FormatOption(
    val id: String,
    val label: String,
    val selector: String,
    val height: Int = 0,
    val ext: String = "mp4",
    val isAudioOnly: Boolean = false,
    val estimatedBytes: Long = 0L,
    val isDrm: Boolean = false
)

data class DetectedStream(
    val id: String,
    val url: String,
    val pageUrl: String? = null,
    val title: String,
    val type: StreamType,
    val thumbnailUrl: String? = null,
    val durationSec: Long = 0L,
    val uploader: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val formats: List<FormatOption> = emptyList(),
    val isDrm: Boolean = false,
    val detectedAt: Long = System.currentTimeMillis()
)

data class DownloadTask(
    val id: String,
    val url: String,
    val title: String,
    val filename: String,
    val streamType: StreamType,
    val formatSelector: String,
    val isAudioOnly: Boolean = false,
    val engineMode: DownloadEngineMode = DownloadEngineMode.YTDLP,
    val headers: Map<String, String> = emptyMap(),
    val useCookies: Boolean = false,
    val cookieDomainUrl: String? = null,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Float = 0f,
    val etaSeconds: Long = -1L,
    val statusLine: String = "Queued",
    val outputUri: String? = null,
    val outputPathLabel: String? = null,
    val errorMessage: String? = null,
    val errorType: ErrorType? = null,
    val thumbnailUrl: String? = null,
    val fileSizeBytes: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

data class AppSettings(
    val defaultQuality: String = "1080",
    val audioFormat: String = "m4a",
    val useWebViewCookies: Boolean = true,
    val preferDirectHttp: Boolean = true,
    val ytDlpVersion: String = "bundled"
)
