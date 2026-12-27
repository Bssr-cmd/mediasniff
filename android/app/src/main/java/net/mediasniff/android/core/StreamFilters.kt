package net.mediasniff.android.core

import java.util.Locale

/**
 * Shared network/stream noise filters ported from background/service-worker.js.
 */
object StreamFilters {
    private val SEGMENT_EXTENSIONS = Regex("""\.(ts|m4s|m4f|cmfv|cmfa|cmft)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val SEGMENT_URL_PATTERNS = listOf(
        Regex("""/seg-\d+""", RegexOption.IGNORE_CASE),
        Regex("""/segment\d+""", RegexOption.IGNORE_CASE),
        Regex("""/chunk-""", RegexOption.IGNORE_CASE),
        Regex("""/frag\(""", RegexOption.IGNORE_CASE),
        Regex("""/range/\d+""", RegexOption.IGNORE_CASE),
        Regex("""[?&]sq=\d+""", RegexOption.IGNORE_CASE),
        Regex("""[?&]range=""", RegexOption.IGNORE_CASE),
        Regex("""[?&]bytestart=\d+""", RegexOption.IGNORE_CASE),
        Regex("""[?&]byteend=\d+""", RegexOption.IGNORE_CASE),
        Regex("""\.ts\?""", RegexOption.IGNORE_CASE)
    )

    private val IGNORE_PATTERNS = listOf(
        Regex("""google\.com/recaptcha""", RegexOption.IGNORE_CASE),
        Regex("""googletagmanager\.com""", RegexOption.IGNORE_CASE),
        Regex("""doubleclick\.net""", RegexOption.IGNORE_CASE),
        Regex("""googlesyndication\.com""", RegexOption.IGNORE_CASE)
    )

    private val INSTAGRAM_CDN = Regex("""(?:cdninstagram\.com|fbcdn\.net)""", RegexOption.IGNORE_CASE)
    private val VIMEO_ADAPTIVE_CHUNK = Regex(
        """(?:vod-adaptive[^/]*\.vimeocdn\.com|skyfire\.vimeocdn\.com|vimeocdn\.com/.*/(?:parcel|sep|chop)/)""",
        RegexOption.IGNORE_CASE
    )

    fun shouldIgnoreUrl(url: String): Boolean {
        if (!url.startsWith("http", ignoreCase = true)) return true
        if (IGNORE_PATTERNS.any { it.containsMatchIn(url) }) return true
        return false
    }

    fun isSegmentOrCdnChunk(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        // Always allow playlist/manifest URLs
        if (".m3u8" in lower || ".mpd" in lower || "master.json" in lower) return false
        if (SEGMENT_EXTENSIONS.containsMatchIn(lower)) return true
        if (SEGMENT_URL_PATTERNS.any { it.containsMatchIn(lower) }) return true
        if (VIMEO_ADAPTIVE_CHUNK.containsMatchIn(lower)) return true
        if (INSTAGRAM_CDN.containsMatchIn(lower)) return true
        if ("init.mp4" in lower || "init_" in lower) return true
        return false
    }

    fun isInstagramCdn(url: String): Boolean = INSTAGRAM_CDN.containsMatchIn(url)

    fun isGoogleVideo(url: String): Boolean = url.contains(".googlevideo.com/", ignoreCase = true)

    fun isYouTubeUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return "youtube.com/" in lower || "youtu.be/" in lower || "youtube-nocookie.com/" in lower
    }

    fun canonicalDirectUrl(url: String): String {
        return url
            .replace(Regex("""([?&])(?:range|bytestart|byteend|sq|rn|rbuf)=[^&#]*""", RegexOption.IGNORE_CASE)) { m ->
                if (m.groupValues[1] == "?") "?" else ""
            }
            .replace("?&", "?")
            .replace(Regex("""\?(?=#|$)"""), "")
    }
}
