package net.mediasniff.android.engine

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mediasniff.android.core.CookieHelper
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import java.io.File
import java.util.Locale

/**
 * Coordinates metadata probing (On-Device Innertube / HLS / DASH first, yt-dlp fallback)
 * and yt-dlp execution via youtubedl-android.
 */
class DownloadEngine(
    private val context: Context,
    private val youTubeEngine: YouTubeInnertubeEngine,
    private val hlsDashEngine: HlsDashEngine
) {

    suspend fun fetchInfo(
        url: String,
        headers: Map<String, String> = emptyMap(),
        useCookies: Boolean = false
    ): DetectedStream = withContext(Dispatchers.IO) {
        val lower = url.lowercase(Locale.US)

        // 1. On-Device YouTube Innertube (instant, no bot-check 403)
        if (StreamFilters.isYouTubeUrl(url)) {
            runCatching { youTubeEngine.fetchMetadata(url) }.getOrNull()?.let { return@withContext it }
        }

        // 2. On-Device HLS / DASH / Vimeo master.json parser
        if (".m3u8" in lower || ".mpd" in lower || "master.json" in lower) {
            runCatching {
                hlsDashEngine.parseManifestToStream(url, headers, headers["Referer"])
            }.getOrNull()?.let { return@withContext it }
        }

        // 3. Fallback: yt-dlp --dump-json, then webpage HTML/og:video/m3u8 scraper fallback
        val isYt = StreamFilters.isYouTubeUrl(url)
        val cookieFile = if (useCookies && !isYt) {
            CookieHelper.exportEphemeralCookieFile(context, url)
        } else {
            null
        }
        try {
            val request = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                if (isYt) {
                    addOption("--extractor-args", "youtube:player_client=android_vr,ios,tv")
                }
                applyHeaders(headers)
                cookieFile?.let { addOption("--cookies", it.absolutePath) }
            }
            val info: VideoInfo = YoutubeDL.getInstance().getInfo(request)
            mapVideoInfoToStream(url, info, headers)
        } catch (ytdlpErr: Exception) {
            if (isYt) throw ytdlpErr
            scrapeWebpageFallback(url, headers, useCookies) ?: throw ytdlpErr
        } finally {
            CookieHelper.safeDelete(cookieFile)
        }
    }

    private suspend fun scrapeWebpageFallback(
        url: String,
        headers: Map<String, String>,
        useCookies: Boolean
    ): DetectedStream? {
        return try {
            val okClient = okhttp3.OkHttpClient.Builder().followRedirects(true).build()
            val reqBuilder = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            if (useCookies) {
                runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { reqBuilder.header("Cookie", it) }
            }
            val html = okClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string().orEmpty()
            }
            if (html.isBlank()) return null

            val pageTitle = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.trim()

            // Look for .m3u8, .mpd, og:video, or direct .mp4 inside page source
            val m3u8 = Regex("""https?://[^\s"'<>\\]+\.m3u8[^\s"'<>\\]*""", RegexOption.IGNORE_CASE).find(html)?.value?.replace("\\u0026", "&")
            if (m3u8 != null) {
                return hlsDashEngine.parseManifestToStream(m3u8, headers + mapOf("Referer" to url), url, pageTitle)
            }
            val mpd = Regex("""https?://[^\s"'<>\\]+\.mpd[^\s"'<>\\]*""", RegexOption.IGNORE_CASE).find(html)?.value?.replace("\\u0026", "&")
            if (mpd != null) {
                return hlsDashEngine.parseManifestToStream(mpd, headers + mapOf("Referer" to url), url, pageTitle)
            }
            val ogVideo = Regex("""<meta[^>]+property=["']og:video(?::secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.replace("&amp;", "&")
                ?: Regex("""<video[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.getOrNull(1)?.replace("&amp;", "&")
                ?: Regex("""https?://[^\s"'<>\\]+\.mp4[^\s"'<>\\]*""", RegexOption.IGNORE_CASE).find(html)?.value?.replace("\\u0026", "&")

            if (ogVideo != null && ogVideo.startsWith("http")) {
                val title = SmartName.bestDisplayTitle(pageTitle, ogVideo, url)
                val ext = SmartName.inferExtension(ogVideo, StreamType.DIRECT).removePrefix(".")
                return DetectedStream(
                    id = Protocol.generateMediaId("direct", ogVideo),
                    url = ogVideo,
                    pageUrl = url,
                    title = title,
                    type = if ("instagram.com" in url.lowercase(Locale.US)) StreamType.INSTAGRAM else StreamType.DIRECT,
                    headers = headers + mapOf("Referer" to url),
                    qualityLabel = ext.uppercase(Locale.US),
                    formats = listOf(
                        FormatOption("direct", "Direct ($ext)", "best", ext = ext, isDirect = true, directUrl = ogVideo)
                    ),
                    parsed = true
                )
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun executeDownload(
        task: DownloadTask,
        outputDir: File,
        onProgress: (progress: Float, etaSeconds: Long, line: String) -> Unit
    ): File {
        outputDir.mkdirs()
        val stem = task.filename.substringBeforeLast('.', missingDelimiterValue = task.filename)
        val isYt = task.streamType == StreamType.YOUTUBE || StreamFilters.isYouTubeUrl(task.url)
        val cookieFile = if (task.useCookies && !isYt) {
            CookieHelper.exportEphemeralCookieFile(context, task.cookieDomainUrl, task.url)
        } else {
            null
        }

        try {
            val request = YoutubeDLRequest(task.url).apply {
                addOption("--no-playlist")
                addOption("--no-mtime")
                addOption("--newline")
                addOption("--progress")
                addOption("--no-warnings")

                if (isYt) {
                    // Without Deno on Android, android_vr/ios/tv clients avoid JS n-challenge 403
                    addOption("--extractor-args", "youtube:player_client=android_vr,ios,tv")
                }

                if (task.isAudioOnly) {
                    addOption("-f", task.formatSelector.ifBlank { "bestaudio/best" })
                    addOption("-x")
                    val audioExt = task.filename.substringAfterLast('.', "m4a").lowercase(Locale.US)
                    addOption("--audio-format", if (audioExt in setOf("mp3", "m4a", "opus", "flac")) audioExt else "m4a")
                } else {
                    addOption("-f", task.formatSelector.ifBlank { "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best" })
                    addOption("--merge-output-format", "mp4")
                }

                addOption("-o", "${outputDir.absolutePath}/$stem.%(ext)s")
                applyHeaders(task.headers)
                cookieFile?.let { addOption("--cookies", it.absolutePath) }
            }

            YoutubeDL.getInstance().execute(request, task.id) { progress, etaInSeconds, line ->
                onProgress(progress.coerceIn(0f, 100f), etaInSeconds, line ?: "")
            }

            val resultFile = outputDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                ?.maxByOrNull { it.lastModified() }
                ?: throw IllegalStateException("Download finished but no output file was produced.")

            return resultFile
        } finally {
            CookieHelper.safeDelete(cookieFile)
        }
    }

    fun cancel(jobId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(jobId) }
    }

    suspend fun updateYtDlp(): String = withContext(Dispatchers.IO) {
        val status = YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
        val version = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull() ?: "updated"
        "${status?.name ?: "DONE"} ($version)"
    }

    fun currentVersion(): String =
        runCatching { YoutubeDL.getInstance().version(context) }.getOrNull() ?: "bundled"

    private fun YoutubeDLRequest.applyHeaders(headers: Map<String, String>) {
        headers.entries.forEach { (k, v) ->
            when (k.lowercase(Locale.US)) {
                "referer" -> addOption("--referer", v)
                "user-agent" -> addOption("--user-agent", v)
                "cookie" -> Unit
                else -> if (v.isNotBlank()) addOption("--add-header", "$k:$v")
            }
        }
    }

    private fun mapVideoInfoToStream(
        sourceUrl: String,
        info: VideoInfo,
        headers: Map<String, String>
    ): DetectedStream {
        val lower = sourceUrl.lowercase(Locale.US)
        val streamType = when {
            "youtube.com" in lower || "youtu.be" in lower -> StreamType.YOUTUBE
            "instagram.com" in lower -> StreamType.INSTAGRAM
            "vimeo.com" in lower -> StreamType.VIMEO
            ".m3u8" in lower -> StreamType.HLS
            ".mpd" in lower -> StreamType.DASH
            else -> StreamType.WEBPAGE
        }

        val formats = buildFormatOptions(info.formats.orEmpty())
        val isDrm = info.formats.orEmpty().any {
            it.formatNote?.contains("drm", ignoreCase = true) == true
        }

        return DetectedStream(
            id = Protocol.generateMediaId(streamType.name.lowercase(Locale.US), info.webpageUrl ?: sourceUrl),
            url = info.webpageUrl ?: sourceUrl,
            pageUrl = info.webpageUrl ?: sourceUrl,
            title = SmartName.cleanTitle(info.title).ifBlank { info.title ?: "Untitled" },
            type = streamType,
            thumbnailUrl = info.thumbnail,
            durationSec = (info.duration as? Number)?.toLong() ?: 0L,
            uploader = info.uploader,
            headers = headers,
            formats = formats,
            isDrm = isDrm,
            parsed = true
        )
    }

    private fun buildFormatOptions(rawFormats: List<VideoFormat>): List<FormatOption> {
        val heights = rawFormats
            .mapNotNull { fmt ->
                val vcodec = fmt.vcodec
                val h = (fmt.height as? Number)?.toInt() ?: 0
                if (vcodec != null && vcodec != "none" && h > 0) h else null
            }
            .distinct()
            .sortedDescending()

        val options = mutableListOf<FormatOption>()

        if (heights.isEmpty()) {
            options += FormatOption(
                id = "best",
                label = "Best Available (MP4)",
                selector = "bestvideo+bestaudio/best",
                ext = "mp4"
            )
        } else {
            heights.take(6).forEach { h ->
                val approxBytes = rawFormats
                    .filter { ((it.height as? Number)?.toInt() ?: 0) == h }
                    .maxOfOrNull { fmt ->
                        val exact = (fmt.fileSize as? Number)?.toLong() ?: 0L
                        if (exact > 0L) exact else ((fmt.fileSizeApproximate as? Number)?.toLong() ?: 0L)
                    } ?: 0L
                val tag = when {
                    h >= 2160 -> "${h}p (4K)"
                    h >= 1440 -> "${h}p (2K)"
                    h >= 1080 -> "${h}p (Full HD)"
                    h >= 720 -> "${h}p (HD)"
                    else -> "${h}p"
                }
                options += FormatOption(
                    id = "video_$h",
                    label = tag,
                    selector = "bestvideo[height<=$h][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$h]+bestaudio/best[height<=$h]/best",
                    height = h,
                    ext = "mp4",
                    estimatedBytes = approxBytes
                )
            }
        }

        options += FormatOption(
            id = "audio_m4a",
            label = "Audio Only (M4A)",
            selector = "bestaudio[ext=m4a]/bestaudio/best",
            ext = "m4a",
            isAudioOnly = true
        )
        options += FormatOption(
            id = "audio_mp3",
            label = "Audio Only (MP3)",
            selector = "bestaudio/best",
            ext = "mp3",
            isAudioOnly = true
        )

        return options
    }
}
