package net.mediasniff.android.core

import android.net.Uri
import java.net.URLDecoder
import java.util.Locale

/**
 * Port of lib/smartname.js + service-worker.js extractFilename() —
 * produces clean, human-readable titles and valid Android filenames across all sites.
 */
object SmartName {
    private const val DEFAULT_MAX_LENGTH = 120
    private val INVALID_CHARS = Regex("""[<>:"/\\|?*\u0000-\u001f]""")
    private val RESERVED_NAMES = Regex("""^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$""", RegexOption.IGNORE_CASE)
    private val SITE_SUFFIX = Regex(
        """\s*[-–—|•·]\s*(YouTube|Vimeo|Dailymotion|Twitch|Facebook|Twitter|X|TikTok|Instagram|Reddit|OpenAI|Streamable|Bilibili).*$""",
        RegexOption.IGNORE_CASE
    )
    private val WATCH_SUFFIX = Regex("""\s*[-–—|]\s*(Watch|Official).*$""", RegexOption.IGNORE_CASE)
    private val GENERIC_TITLES = setOf("", "untitled", "video", "audio", "hls", "dash", "direct", "instagram", "reel", "reels")
    private val EXT_REGEX = Regex("""\.(mp4|webm|mkv|avi|mov|mp3|m4a|aac|ogg|flac)(\?|#|$)""", RegexOption.IGNORE_CASE)

    fun isGenericTitle(title: String?): Boolean {
        val t = title?.trim()?.lowercase(Locale.US).orEmpty()
        if (t in GENERIC_TITLES) return true
        // Hostname-only titles like "openai.com" or "instagram.com"
        if (Regex("""^[a-z0-9.-]+\.[a-z]{2,6}$""").matches(t)) return true
        return false
    }

    fun cleanTitle(title: String?): String {
        if (title.isNullOrBlank()) return ""
        return title
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""^\(\d+\)\s*"""), "") // Strip notification counts like "(2) Video Title"
            .replace(SITE_SUFFIX, "")
            .replace(WATCH_SUFFIX, "")
            .trim()
            .take(120)
    }

    fun extractTitleFromUrl(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val uri = Uri.parse(url)
            val lastSeg = uri.lastPathSegment.orEmpty()
            val decoded = runCatching { URLDecoder.decode(lastSeg, "UTF-8") }.getOrDefault(lastSeg)
            val stem = decoded.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim()
            // Ignore opaque hashes/UUIDs/playlist names
            if (stem.length in 3..80 &&
                !stem.equals("playlist", ignoreCase = true) &&
                !stem.equals("master", ignoreCase = true) &&
                !stem.equals("index", ignoreCase = true) &&
                !stem.equals("manifest", ignoreCase = true) &&
                !stem.equals("videoplayback", ignoreCase = true) &&
                !Regex("""^[a-f0-9-]{20,}$""", RegexOption.IGNORE_CASE).matches(stem)
            ) {
                stem
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun bestDisplayTitle(rawTitle: String?, mediaUrl: String?, pageUrl: String?): String {
        val cleaned = cleanTitle(rawTitle)
        if (!isGenericTitle(cleaned)) return cleaned
        val urlTitle = extractTitleFromUrl(mediaUrl)
        if (urlTitle.isNotBlank()) return urlTitle
        val pagePathTitle = extractTitleFromUrl(pageUrl)
        if (pagePathTitle.isNotBlank()) return pagePathTitle
        val host = hostname(pageUrl ?: mediaUrl)
        return if (host.isNotBlank()) "$host Video" else "Video"
    }

    fun inferExtension(url: String, streamType: StreamType, mimeType: String? = null, audioOnly: Boolean = false): String {
        if (audioOnly) return ".m4a"
        mimeType?.lowercase(Locale.US)?.let { mime ->
            if ("webm" in mime) return ".webm"
            if ("mpeg" in mime || "mp3" in mime) return ".mp3"
            if ("aac" in mime || "m4a" in mime) return ".m4a"
        }
        if (streamType == StreamType.HLS || streamType == StreamType.DASH) return ".mp4"
        EXT_REGEX.find(url)?.groupValues?.getOrNull(1)?.let { return ".${it.lowercase(Locale.US)}" }
        return ".mp4"
    }

    fun sanitize(rawName: String, maxLength: Int = DEFAULT_MAX_LENGTH, ext: String = ".mp4"): String {
        var name = rawName
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(INVALID_CHARS, "")
            .replace(Regex("""[.\s]+$"""), "")
            .replace(Regex("""^\.+"""), "")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""_{2,}"""), "_")
            .trim()

        if (RESERVED_NAMES.matches(name)) {
            name = "_$name"
        }
        if (name.isBlank()) {
            name = "download"
        }

        val normalizedExt = when {
            ext.isBlank() -> ""
            ext.startsWith(".") -> ext
            else -> ".$ext"
        }
        val withoutDupExt = if (normalizedExt.isNotEmpty() && name.lowercase(Locale.US).endsWith(normalizedExt.lowercase(Locale.US))) {
            name.dropLast(normalizedExt.length)
        } else {
            name
        }

        val maxStem = (maxLength - normalizedExt.length).coerceAtLeast(16)
        val stem = if (withoutDupExt.length > maxStem) {
            withoutDupExt.substring(0, maxStem).trim()
        } else {
            withoutDupExt
        }
        return stem + normalizedExt
    }

    fun hostname(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            Uri.parse(url).host.orEmpty().removePrefix("www.").removePrefix("m.")
        } catch (_: Exception) {
            ""
        }
    }
}
