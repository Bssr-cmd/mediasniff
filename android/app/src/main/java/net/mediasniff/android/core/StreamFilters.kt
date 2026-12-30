package net.mediasniff.android.core

import android.net.Uri
import java.util.Locale

/**
 * Shared network/stream noise filters ported from background/service-worker.js.
 */
object StreamFilters {
    private val SEGMENT_EXTENSIONS = Regex("""\.(ts|m4s|m4f|cmfv|cmfa|cmft|m2ts)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val M3U8_PATH = Regex("""\.m3u8(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val MPD_PATH = Regex("""\.mpd(\?|#|$)""", RegexOption.IGNORE_CASE)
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
        if (M3U8_PATH.containsMatchIn(lower) || MPD_PATH.containsMatchIn(lower) || "master.json" in lower) return false
        if (SEGMENT_EXTENSIONS.containsMatchIn(lower)) return true
        if (SEGMENT_URL_PATTERNS.any { it.containsMatchIn(lower) }) return true
        if (VIMEO_ADAPTIVE_CHUNK.containsMatchIn(lower)) return true
        if (INSTAGRAM_CDN.containsMatchIn(lower)) return true
        if ("init.mp4" in lower || "init_" in lower) return true
        return false
    }

    fun isManifestPathUrl(url: String, kind: String): Boolean {
        if (isSegmentOrCdnChunk(url)) return false
        return if (kind.equals("m3u8", ignoreCase = true)) {
            M3U8_PATH.containsMatchIn(url)
        } else {
            MPD_PATH.containsMatchIn(url)
        }
    }

    fun isVimeoAdaptiveChunk(url: String): Boolean = VIMEO_ADAPTIVE_CHUNK.containsMatchIn(url)

    /**
     * Port of service-worker.js tryUpgradeSegmentToPlaylist Vimeo candidate builder:
     * converts vod-adaptive / parcel / avf chunk URLs into candidate master.m3u8 / playlist.m3u8 / master.json URLs.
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
                Regex("""/range/avf/.*$"""),
                Regex("""/avf/.*$"""),
                Regex("""/[^/]+/avf/.*$"""),
                Regex("""/(?:v2/)?playlist/av/.*$"""),
                Regex("""/parcel/(?:video|audio)/.*$"""),
                Regex("""/sep/(?:video|audio)/.*$"""),
                Regex("""/chop/.*$""")
            )
            for (pat in patterns) {
                if (pat.containsMatchIn(p)) {
                    val base = p.replace(pat, "")
                    out.add("$origin$base/playlist.m3u8$query")
                    out.add("$origin$base/master.m3u8$query")
                    out.add("$origin$base/master.json$query")
                }
            }
            out.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Extracts a canonical Vimeo CDN clip root so vod-adaptive-ak.vimeocdn.com, skyfire.vimeocdn.com,
     * video/audio chunks, master.json, and playlist.m3u8 for the same Vimeo video collapse into one stream card.
     */
    fun extractVimeoRootKey(url: String): String? {
        if (!url.contains("vimeocdn.com", ignoreCase = true)) return null
        return try {
            val uri = Uri.parse(url)
            val p = uri.path.orEmpty()
            val uuidMatch = Regex("""/([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})/""", RegexOption.IGNORE_CASE)
                .find(p)?.groupValues?.getOrNull(1)
            if (uuidMatch != null) return "vimeo_uuid:$uuidMatch"
            val host = uri.host.orEmpty().lowercase(Locale.US)
            val rootPath = p
                .replace(Regex("""/(?:v2/)?(?:range/)?avf/.*$"""), "")
                .replace(Regex("""/(?:v2/)?playlist/av/.*$"""), "")
                .replace(Regex("""/parcel/(?:video|audio)/.*$"""), "")
                .replace(Regex("""/sep/(?:video|audio)/.*$"""), "")
                .replace(Regex("""/chop/.*$"""), "")
                .replace(Regex("""/(?:master\.(?:json|m3u8)|playlist\.m3u8)$"""), "")
            "$host$rootPath"
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Port of service-worker.js tryUpgradeToMasterPlaylist:
     * generates relative parent master playlist candidates when a child media .m3u8 is captured first.
     */
    fun buildGenericMasterCandidates(playlistUrl: String): List<String> {
        return try {
            val base = java.net.URL(playlistUrl)
            val query = base.query?.let { "?$it" }.orEmpty()
            val templates = listOf(
                "master.m3u8",
                "playlist.m3u8",
                "index.m3u8",
                "../master.m3u8",
                "../playlist.m3u8",
                "../index.m3u8",
                "../../master.m3u8",
                "../../playlist.m3u8",
                "../../../master.m3u8",
                "../../../master.json"
            )
            val out = LinkedHashSet<String>()
            for (rel in templates) {
                val cand = java.net.URL(base, rel + query).toString()
                if (cand != playlistUrl) out.add(cand)
            }
            out.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Preserve auth/signing params (token, sig, hdnea, hdnts, expires, hmac, policy)
    // while stripping only truly ephemeral playback/tracking query params (getCanonicalMediaKey parity).
    private val VOLATILE_QUERY_PARAMS = setOf(
        "range", "bytestart", "byteend", "sq", "rn", "rbuf",
        "_", "ts", "t", "cb", "cachebust", "rnd", "igsh", "si", "pp"
    )

    /**
     * Strips ONLY volatile CDN tokens, expiry, range, and tracking query parameters while preserving
     * all identifying parameters (?url=, ?src=, ?media=, ?id=, etc.) so distinct videos never collide.
     */
    fun getBaseUrl(urlStr: String): String {
        return try {
            val uri = Uri.parse(urlStr)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return urlStr.substringBefore('#')
            val host = uri.host?.lowercase(Locale.US) ?: return urlStr.substringBefore('#')
            val port = if (uri.port > 0) ":${uri.port}" else ""
            val path = uri.path.orEmpty()
            val kept = uri.queryParameterNames
                .filterNot { it.lowercase(Locale.US) in VOLATILE_QUERY_PARAMS }
                .sorted()
                .mapNotNull { key ->
                    uri.getQueryParameter(key)?.let { v -> "$key=${Uri.encode(v)}" }
                }
            val query = if (kept.isNotEmpty()) "?${kept.joinToString("&")}" else ""
            "$scheme://$host$port$path$query"
        } catch (_: Exception) {
            urlStr.substringBefore('#')
        }
    }

    /**
     * Extracts Instagram CDN track info (video vs audio) from base64 `efg=` metadata or mime params,
     * stripping `bytestart`/`byteend` so the full progressive track can be downloaded & muxed.
     */
    fun parseInstagramCdnTrack(url: String): Pair<Boolean, String>? {
        if (!isInstagramCdn(url)) return null
        val lower = url.lowercase(Locale.US)
        if (".jpg" in lower || ".png" in lower || ".webp" in lower || ".jpeg" in lower ||
            "stp=dst-jpg" in lower || "stp=dst-png" in lower || "stp=dst-webp" in lower
        ) return null
        if (".mp4" !in lower && ".m4a" !in lower && "mime=video" !in lower && "mime=audio" !in lower && "efg=" !in lower) return null
        val decodedEfg = try {
            val uri = Uri.parse(url)
            val rawEfg = uri.getQueryParameter("efg").orEmpty()
            if (rawEfg.isNotBlank()) {
                val padded = rawEfg.replace('-', '+').replace('_', '/').let { s ->
                    val rem = s.length % 4
                    if (rem == 0) s else s + "=".repeat(4 - rem)
                }
                String(android.util.Base64.decode(padded, android.util.Base64.DEFAULT), Charsets.UTF_8)
                    .lowercase(Locale.US)
            } else ""
        } catch (_: Exception) {
            ""
        }
        if ("thumbnail" in decodedEfg || "photo" in decodedEfg || "image" in decodedEfg || "cover_frame" in decodedEfg) {
            return null
        }
        val cleanUrl = canonicalDirectUrl(url)
        val isAudio = "audio" in decodedEfg || "heaac" in decodedEfg || "aac" in decodedEfg || "mime=audio" in lower || ".m4a" in lower
        return isAudio to cleanUrl
    }

    fun isInstagramCdn(url: String): Boolean = INSTAGRAM_CDN.containsMatchIn(url)

    fun isGoogleVideo(url: String): Boolean = url.contains(".googlevideo.com/", ignoreCase = true)

    fun isYouTubeUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return "youtube.com/" in lower || "youtu.be/" in lower || "youtube-nocookie.com/" in lower
    }

    fun extractYouTubePlaylistId(url: String?): String? {
        if (url.isNullOrBlank() || !isYouTubeUrl(url)) return null
        return runCatching {
            Uri.parse(url).getQueryParameter("list")?.takeIf { it.isNotBlank() && it.length >= 4 }
        }.getOrNull() ?: Regex("""[?&]list=([a-zA-Z0-9_-]{4,})""").find(url)?.groupValues?.getOrNull(1)
    }

    fun isPureYouTubePlaylistUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val plId = extractYouTubePlaylistId(url) ?: return false
        val path = runCatching { Uri.parse(url).path.orEmpty().lowercase(Locale.US) }.getOrDefault("")
        return path.startsWith("/playlist") || ("/watch" !in path && "/shorts" !in path && "/live" !in path && plId.isNotBlank())
    }

    fun isMusicSiteUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty().lowercase(Locale.US)
        return host == "music.youtube.com" || host.endsWith(".music.youtube.com") ||
            host == "soundcloud.com" || host.endsWith(".soundcloud.com")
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
