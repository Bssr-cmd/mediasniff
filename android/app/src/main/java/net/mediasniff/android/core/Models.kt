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
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class DownloadActionMode {
    SMART,  // Default "Download": On-device Innertube/HLS/DASH/Direct (+ MKV when subtitles/multi-audio)
    MUX,    // "Mux": Forces on-device stream download + FFmpeg/MKV/MP4 muxing
    AUDIO,  // "Audio": Extracts and saves selected audio track only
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
    val isDash: Boolean = false,
    val isDefault: Boolean = false,
    val isContainerChoice: Boolean = false
)

data class RawYtFormat(
    val itag: Int = 0,
    val mimeType: String = "",
    val qualityLabel: String = "",
    val bitrate: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val audioChannels: Int = 2,
    val lastModified: String = "0",
    val xtags: String = "",
    val targetDurationSec: Int = 0,
    val contentLength: Long = 0L,
    val url: String = "",
    val signatureCipher: String = "",
    val audioTrackId: String? = null,
    val audioTrackName: String? = null,
    val audioIsDefault: Boolean = false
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
    val folderName: String? = null,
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
    val poToken: String? = null,
    val jsUrl: String? = null,
    val serverAbrStreamingUrl: String? = null,
    val videoPlaybackUstreamerConfig: String? = null,
    val rawAdaptiveFormats: List<RawYtFormat> = emptyList(),
    val rawFormats: List<RawYtFormat> = emptyList(),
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
    val poToken: String? = null,
    val jsUrl: String? = null,
    val serverAbrStreamingUrl: String? = null,
    val videoPlaybackUstreamerConfig: String? = null,
    val rawAdaptiveFormats: List<RawYtFormat> = emptyList(),
    val rawFormats: List<RawYtFormat> = emptyList(),
    val selectedAudios: List<AudioOption> = emptyList(),
    val selectedSubtitles: List<SubtitleOption> = emptyList(),
    val embedMkv: Boolean = false,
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
    val folderName: String? = null,
    val durationSec: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

data class PlaylistVideoItem(
    val videoId: String,
    val url: String,
    val title: String,
    val channel: String? = null,
    val durationSec: Long = 0L,
    val thumbnailUrl: String? = null,
    val index: Int = 0
)

data class DetectedPlaylist(
    val playlistId: String,
    val url: String,
    val title: String,
    val author: String? = null,
    val videos: List<PlaylistVideoItem>
)

enum class AppThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

data class AppSettings(
    val defaultQuality: String = "1080",
    val audioFormat: String = "m4a",
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val useWebViewCookies: Boolean = true,
    val preferDirectHttp: Boolean = true,
    val desktopUserAgent: Boolean = false,
    val useYtDlpForInstagram: Boolean = true,
    val adBlockEnabled: Boolean = true,
    val snifferEnabled: Boolean = true,
    val backgroundPlayEnabled: Boolean = false,
    val maxConcurrentDownloads: Int = 2,
    val wifiOnlyDownloads: Boolean = false,
    val customDownloadTreeUri: String? = null,
    val customDownloadFolderLabel: String? = null,
    val ytDlpVersion: String = "bundled"
)
