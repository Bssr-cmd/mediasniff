package net.mediasniff.android.core

import android.net.Uri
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
        if (".m3u8" in lower || ".mpd" in lower || "master.json" in lower) return false
        if (SEGMENT_EXTENSIONS.containsMatchIn(lower)) return true
        if (SEGMENT_URL_PATTERNS.any { it.containsMatchIn(lower) }) return true
        if (VIMEO_ADAPTIVE_CHUNK.containsMatchIn(lower)) return true
        if (INSTAGRAM_CDN.containsMatchIn(lower)) return true
        if ("init.mp4" in lower || "init_" in lower) return true
        return false
    }

    fun isVimeoAdaptiveChunk(url: String): Boolean = VIMEO_ADAPTIVE_CHUNK.containsMatchIn(url)

    /**
     * Port of service-worker.js tryUpgradeSegmentToPlaylist Vimeo candidate builder:
     * converts vod-adaptive / parcel / avf chunk URLs into candidate master.json / master.m3u8 / playlist.m3u8 URLs.
     */
    fun buildVimeoMasterCandidates(chunkUrl: String): List<String> {
        if (!chunkUrl.contains("vimeocdn.com", ignoreCase = true)) return emptyList()
        return try {
            val uri = Uri.parse(chunkUrl)
            val origin = "${uri.scheme}://${uri.authority}"
            val p = uri.path.orEmpty()
            val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
            val out = LinkedHashSet<String>()
            val patterns = listOf(
                Regex("""/avf/.*$"""),
                Regex("""/[^/]+/avf/.*$"""),
                Regex("""/(?:v2/)?playlist/av/.*$"""),
                Regex("""/parcel/(?:video|audio)/.*$"""),
                Regex("""/sep/(?:video|audio)/.*$""")
            )
            for (pat in patterns) {
                if (pat.containsMatchIn(p)) {
                    val base = p.replace(pat, "")
                    out.add("$origin$base/master.json$query")
                    out.add("$origin$base/master.m3u8$query")
                    out.add("$origin$base/playlist.m3u8$query")
                }
            }
            out.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Extracts Instagram CDN track info (video vs audio) from base64 `efg=` metadata or mime params,
     * stripping `bytestart`/`byteend` so the full progressive track can be downloaded & muxed.
     */
    fun parseInstagramCdnTrack(url: String): Pair<Boolean, String>? {
        if (!isInstagramCdn(url)) return null
        val lower = url.lowercase(Locale.US)
        if (".jpg" in lower || ".png" in lower || ".webp" in lower) return null
        if (".mp4" !in lower && "mime=video" !in lower && "mime=audio" !in lower && "efg=" !in lower) return null
        val cleanUrl = canonicalDirectUrl(url)
        val isAudio = try {
            val uri = Uri.parse(url)
            val efgB64 = uri.getQueryParameter("efg").orEmpty()
            val decoded = if (efgB64.isNotBlank()) {
                String(android.util.Base64.decode(efgB64, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP), Charsets.UTF_8)
                    .lowercase(Locale.US)
            } else ""
            "audio" in decoded || "heaac" in decoded || "aac" in decoded || "mime=audio" in lower
        } catch (_: Exception) {
            "mime=audio" in lower
        }
        return isAudio to cleanUrl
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
