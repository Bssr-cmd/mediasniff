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

enum class DownloadActionMode {
    SMART,  // Default "Download": On-device Innertube/HLS/DASH/Direct + auto-fallback to yt-dlp
    MUX,    // "Mux": Forces on-device stream download + FFmpeg/MediaMuxer muxing
    YTDLP   // "yt-dlp": Forces youtubedl-android (yt-dlp + ffmpeg)
}

enum class DownloadEngineMode {
    ON_DEVICE_YOUTUBE,
    ON_DEVICE_HLS_DASH,
    ON_DEVICE_MUX,
    DIRECT_HTTP,
    YTDLP
}

data class FormatOption(
    val id: String,
    val label: String,
    val selector: String,
    val height: Int = 0,
    val width: Int = 0,
    val bitrate: Long = 0L,
    val ext: String = "mp4",
    val isAudioOnly: Boolean = false,
    val isDash: Boolean = false,
    val isDirect: Boolean = false,
    val directUrl: String? = null,
    val audioUrl: String? = null,
    val estimatedBytes: Long = 0L,
    val isDrm: Boolean = false
)

data class AudioOption(
    val id: String,
    val label: String,
    val url: String,
    val language: String? = null,
    val bitrate: Long = 0L,
    val isDash: Boolean = false
)

data class SubtitleOption(
    val id: String,
    val label: String,
    val url: String,
    val language: String? = null,
    val ext: String = "vtt"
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
    val audioRenditions: List<AudioOption> = emptyList(),
    val subtitles: List<SubtitleOption> = emptyList(),
    val directVideoUrls: Map<String, String> = emptyMap(),
    val directAudioUrls: Map<String, String> = emptyMap(),
    val audioUrl: String? = null,
    val visitorData: String? = null,
    val cachedManifestContent: String? = null,
    val youtubeId: String? = null,
    val vimeoId: String? = null,
    val shortcode: String? = null,
    val qualityLabel: String? = null,
    val isDrm: Boolean = false,
    val isLive: Boolean = false,
    val parsed: Boolean = false,
    val detectedAt: Long = System.currentTimeMillis()
)

data class DownloadTask(
    val id: String,
    val url: String,
    val title: String,
    val filename: String,
    val streamType: StreamType,
    val formatSelector: String,
    val targetHeight: Int = 1080,
    val isAudioOnly: Boolean = false,
    val actionMode: DownloadActionMode = DownloadActionMode.SMART,
    val engineMode: DownloadEngineMode = DownloadEngineMode.ON_DEVICE_YOUTUBE,
    val directVideoUrl: String? = null,
    val directAudioUrl: String? = null,
    val fallbackVideoUrls: Map<String, String> = emptyMap(),
    val fallbackAudioUrls: Map<String, String> = emptyMap(),
    val visitorData: String? = null,
    val cachedManifestContent: String? = null,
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
    val canOfferYtDlpFallback: Boolean = false,
    val thumbnailUrl: String? = null,
    val durationSec: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

data class AppSettings(
    val defaultQuality: String = "1080",
    val audioFormat: String = "m4a",
    val useWebViewCookies: Boolean = true,
    val preferDirectHttp: Boolean = true,
    val desktopUserAgent: Boolean = false,
    val useYtDlpForInstagram: Boolean = true,
    val adBlockEnabled: Boolean = true,
    val snifferEnabled: Boolean = true,
    val backgroundPlayEnabled: Boolean = false,
    val ytDlpVersion: String = "bundled"
)
