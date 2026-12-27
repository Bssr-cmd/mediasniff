package net.mediasniff.android.sniffer

import android.webkit.JavascriptInterface
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.data.MediaRegistry
import org.json.JSONArray
import org.json.JSONObject

/**
 * Replaces content/content.js — receives MS_* payloads straight from assets/inject.js.
 */
class MediaSniffBridge(
    private val registry: MediaRegistry,
    private val currentPageUrl: () -> String?,
    private val currentPageTitle: () -> String?
) {
    @JavascriptInterface
    fun postMessage(rawJson: String) {
        try {
            val payload = JSONObject(rawJson)
            val pageUrl = currentPageUrl()
            val pageTitle = SmartName.cleanTitle(currentPageTitle()).ifBlank { "Untitled" }

            when (payload.optString("type")) {
                "MS_MANIFEST_DETECTED" -> handleManifest(payload, pageUrl, pageTitle)
                "MS_YT_RESPONSE" -> handleYouTube(payload, pageUrl, pageTitle)
                "MS_VIMEO_RESPONSE" -> handleVimeo(payload, pageUrl, pageTitle)
                "MS_INSTAGRAM_RESPONSE" -> handleInstagram(payload, pageUrl, pageTitle)
                "MS_GOOGLEVIDEO_URL" -> handleGoogleVideo(pageUrl, pageTitle)
            }
        } catch (_: Exception) {
            // Ignore malformed page payloads
        }
    }

    private fun handleManifest(payload: JSONObject, pageUrl: String?, pageTitle: String) {
        val manifestUrl = payload.optString("url").takeIf { it.isNotBlank() } ?: return
        val content = payload.optString("content").takeIf { it.isNotBlank() && it != "null" }
        val isDash = payload.optString("manifestType").equals("dash", ignoreCase = true) ||
            manifestUrl.contains(".mpd", ignoreCase = true)

        val isDrm = content?.let {
            it.contains("ContentProtection", ignoreCase = true) ||
                it.contains("SAMPLE-AES", ignoreCase = true) ||
                it.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", ignoreCase = true)
        } ?: false

        val type = if (isDash) StreamType.DASH else StreamType.HLS
        val headers = buildMap {
            if (!pageUrl.isNullOrBlank()) put("Referer", pageUrl)
        }

        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId(type.name.lowercase(), manifestUrl),
                url = manifestUrl,
                pageUrl = pageUrl,
                title = pageTitle,
                type = type,
                headers = headers,
                isDrm = isDrm,
                formats = defaultManifestFormats(isDash)
            )
        )
    }

    private fun handleYouTube(payload: JSONObject, pageUrl: String?, pageTitle: String) {
        val data = payload.optJSONObject("data") ?: return
        val videoDetails = data.optJSONObject("videoDetails")
        val videoId = videoDetails?.optString("videoId")?.takeIf { it.isNotBlank() } ?: return
        val title = SmartName.cleanTitle(videoDetails.optString("title")).ifBlank { pageTitle }
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val thumb = videoDetails.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?.let { arr -> if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url") else null }
        val durationSec = videoDetails.optString("lengthSeconds").toLongOrNull() ?: 0L
        val uploader = videoDetails.optString("author").takeIf { it.isNotBlank() }

        val formats = parseYouTubeHeights(data.optJSONObject("streamingData"))
        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId("youtube", watchUrl),
                url = watchUrl,
                pageUrl = pageUrl ?: watchUrl,
                title = title,
                type = StreamType.YOUTUBE,
                thumbnailUrl = thumb,
                durationSec = durationSec,
                uploader = uploader,
                formats = formats
            )
        )
    }

    private fun handleGoogleVideo(pageUrl: String?, pageTitle: String) {
        // Fallback: if a googlevideo chunk fires before YT player JSON, register the active watch page URL
        if (pageUrl.isNullOrBlank()) return
        if (!pageUrl.contains("youtube.com/watch") && !pageUrl.contains("youtube.com/shorts/")) return
        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId("youtube", pageUrl),
                url = pageUrl,
                pageUrl = pageUrl,
                title = pageTitle,
                type = StreamType.YOUTUBE,
                formats = defaultYouTubeFormats()
            )
        )
    }

    private fun handleVimeo(payload: JSONObject, pageUrl: String?, pageTitle: String) {
        val data = payload.optJSONObject("data") ?: return
        val video = data.optJSONObject("video")
        val title = SmartName.cleanTitle(video?.optString("title")).ifBlank { pageTitle }
        val videoId = video?.optString("id")?.takeIf { it.isNotBlank() }
        val canonicalUrl = pageUrl ?: videoId?.let { "https://vimeo.com/$it" } ?: return
        val thumb = video?.optJSONObject("thumbs")?.optString("base")?.takeIf { it.isNotBlank() }
        val durationSec = video?.optLong("duration", 0L) ?: 0L

        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId("vimeo", canonicalUrl),
                url = canonicalUrl,
                pageUrl = pageUrl ?: canonicalUrl,
                title = title,
                type = StreamType.VIMEO,
                thumbnailUrl = thumb,
                durationSec = durationSec,
                headers = pageUrl?.let { mapOf("Referer" to it) } ?: emptyMap(),
                formats = defaultManifestFormats(isDash = false)
            )
        )
    }

    private fun handleInstagram(payload: JSONObject, pageUrl: String?, pageTitle: String) {
        val items: JSONArray = payload.optJSONArray("data") ?: return
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val shortcode = item.optString("shortcode").takeIf { it.isNotBlank() }
            val versions = item.optJSONArray("video_versions")
            val firstProgressiveUrl = versions?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() }
            val targetUrl = shortcode?.let { "https://www.instagram.com/reel/$it/" }
                ?: firstProgressiveUrl
                ?: pageUrl
                ?: continue
            val caption = SmartName.cleanTitle(item.optString("caption")).ifBlank { pageTitle }
            val thumb = item.optString("thumbnail").takeIf { it.isNotBlank() }
            val uploader = item.optString("username").takeIf { it.isNotBlank() }

            registry.upsertStream(
                DetectedStream(
                    id = Protocol.generateMediaId("instagram", targetUrl),
                    url = targetUrl,
                    pageUrl = pageUrl ?: targetUrl,
                    title = caption.take(90),
                    type = StreamType.INSTAGRAM,
                    thumbnailUrl = thumb,
                    uploader = uploader,
                    headers = mapOf("Referer" to "https://www.instagram.com/"),
                    formats = listOf(
                        FormatOption("best", "Best Quality (1080p DASH/MP4)", "bestvideo+bestaudio/best", height = 1080, ext = "mp4"),
                        FormatOption("video_720", "720p (HD)", "bestvideo[height<=720]+bestaudio/best[height<=720]/best", height = 720, ext = "mp4"),
                        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true)
                    )
                )
            )
        }
    }

    private fun parseYouTubeHeights(streamingData: JSONObject?): List<FormatOption> {
        val heights = mutableSetOf<Int>()
        for (key in listOf("adaptiveFormats", "formats")) {
            val arr = streamingData?.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val h = arr.optJSONObject(i)?.optInt("height", 0) ?: 0
                if (h >= 144) heights.add(h)
            }
        }
        if (heights.isEmpty()) return defaultYouTubeFormats()
        return heights.sortedDescending().take(6).map { h ->
            FormatOption(
                id = "video_$h",
                label = when {
                    h >= 2160 -> "${h}p (4K)"
                    h >= 1440 -> "${h}p (2K)"
                    h >= 1080 -> "${h}p (Full HD)"
                    h >= 720 -> "${h}p (HD)"
                    else -> "${h}p"
                },
                selector = "bestvideo[height<=$h][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$h]+bestaudio/best[height<=$h]/best",
                height = h,
                ext = "mp4"
            )
        } + listOf(
            FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio[ext=m4a]/bestaudio/best", ext = "m4a", isAudioOnly = true),
            FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true)
        )
    }

    private fun defaultYouTubeFormats(): List<FormatOption> = listOf(
        FormatOption("video_2160", "2160p (4K)", "bestvideo[height<=2160]+bestaudio/best[height<=2160]/best", height = 2160),
        FormatOption("video_1080", "1080p (Full HD)", "bestvideo[height<=1080][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=1080]+bestaudio/best", height = 1080),
        FormatOption("video_720", "720p (HD)", "bestvideo[height<=720][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=720]+bestaudio/best", height = 720),
        FormatOption("video_480", "480p", "bestvideo[height<=480]+bestaudio/best", height = 480),
        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio[ext=m4a]/bestaudio/best", ext = "m4a", isAudioOnly = true),
        FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true)
    )

    private fun defaultManifestFormats(isDash: Boolean): List<FormatOption> = listOf(
        FormatOption("best", "Best Quality (${if (isDash) "DASH" else "HLS"} → MP4)", "bestvideo+bestaudio/best", ext = "mp4"),
        FormatOption("video_1080", "1080p (Full HD)", "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best", height = 1080, ext = "mp4"),
        FormatOption("video_720", "720p (HD)", "bestvideo[height<=720]+bestaudio/best[height<=720]/best", height = 720, ext = "mp4"),
        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true)
    )
}
