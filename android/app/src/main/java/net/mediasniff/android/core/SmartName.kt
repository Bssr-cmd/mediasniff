package net.mediasniff.android.core

import android.net.Uri
import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale

/**
 * Port of lib/smartname.js + popup.js getSmartName() —
 * produces clean, Unicode-safe titles and valid Android filenames across all sites.
 */
object SmartName {
    private const val DEFAULT_MAX_LENGTH = 120
    private val INVALID_CHARS = Regex("""[<>:"/\\|?*\u0000-\u001f\u007f-\u009f]""")
    private val INVISIBLE_AND_BIDI = Regex("""[\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\uFFF0-\uFFFF]""")
    private val RESERVED_NAMES = Regex("""^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$""", RegexOption.IGNORE_CASE)
    private val SITE_SUFFIX = Regex(
        """\s*[-–—|•·]\s*(YouTube|Vimeo|Dailymotion|Twitch|Facebook|Twitter|X|TikTok|Instagram|Reddit|OpenAI|Streamable|Bilibili).*$""",
        RegexOption.IGNORE_CASE
    )
    private val WATCH_SUFFIX = Regex("""\s*[-–—|]\s*(Watch|Official).*$""", RegexOption.IGNORE_CASE)
    private val GENERIC_STREAM_STEM = Regex(
        """^(?:master|index|playlist|chunklist|manifest|video|audio|media|stream|prog|output|file|clip|segment|seg|videoplayback|v?\d+p|\d+k|\d+x\d+)(?:\.(?:m3u8|mpd|ts|mp4|webm|m4s|m4a|mkv|mp3|vtt|srt|aac|flv|mov))?$""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_TITLES = setOf(
        "", "untitled", "video", "audio", "hls", "dash", "direct",
        "hls video", "hls stream", "dash video", "dash stream",
        "instagram", "instagram reel", "reel", "reels", "live video stream",
        "media", "download", "youtube", "vimeo", "facebook", "tiktok",
        "watch", "shorts", "live", "embed", "clip", "player", "feed", "home",
        "create next app", "next.js app", "react app", "vite app", "vite + react",
        "vue app", "angular", "document", "loading", "loading..."
    )
    private val GENERIC_URL_SEGMENTS = setOf(
        "watch", "shorts", "live", "embed", "reel", "reels", "clip", "clips",
        "video", "videos", "player", "share", "feed", "home", "status", "posts",
        "index", "playlist", "master", "chunklist", "manifest", "videoplayback"
    )
    private val EXT_REGEX = Regex("""\.(mp4|webm|mkv|avi|mov|mp3|m4a|aac|ogg|flac)(\?|#|$)""", RegexOption.IGNORE_CASE)

    fun stripUnsafeUnicode(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])) {
                    sb.append(ch).append(raw[i + 1])
                    i += 2
                    continue
                }
                i++
                continue
            }
            if (Character.isLowSurrogate(ch)) {
                i++
                continue
            }
            sb.append(ch)
            i++
        }
        val clean = sb.toString().replace(INVISIBLE_AND_BIDI, "")
        return Normalizer.normalize(clean, Normalizer.Form.NFC)
    }

    fun isGenericTitle(title: String?): Boolean {
        val raw = title?.let { stripUnsafeUnicode(it) }?.trim().orEmpty()
        val stem = raw.replace(Regex("""\.(mp4|webm|mkv|ts|m4s|m4a|mp3|vtt|srt|m3u8|mpd|aac|flv|mov)$""", RegexOption.IGNORE_CASE), "").trim()
        val t = stem.lowercase(Locale.US)
        if (t in GENERIC_TITLES) return true
        if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("about:")) return true
        if (t.startsWith("youtube video ") || t.startsWith("instagram reel ")) return true
        if (Regex("""^\(\d+\)\s*(?:instagram|youtube|facebook|x|twitter)$""", RegexOption.IGNORE_CASE).matches(t)) return true
        if (GENERIC_STREAM_STEM.matches(t)) return true
        // Opaque hex / UUID / CDN hash identifiers with no whitespace
        if (Regex("""^[0-9a-f]{12,}$""", RegexOption.IGNORE_CASE).matches(t)) return true
        if (Regex("""^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$""", RegexOption.IGNORE_CASE).matches(t)) return true
        if (!stem.any { it.isWhitespace() } && stem.length >= 18 &&
            stem.any { it.isDigit() } && stem.any { it.isLetter() } &&
            Regex("""^[A-Za-z0-9_-]+$""").matches(stem)
        ) {
            return true
        }
        // Hostname-only titles like "openai.com" or "www.instagram.com/reel/..."
        if (Regex("""^(?:www\.|m\.)?[a-z0-9.-]+\.[a-z]{2,6}(?:/.*)?$""").matches(t)) return true
        // Placeholder "<host> Video"
        if (t.endsWith(" video") && "." in t.substringBefore(" video")) return true
        return false
    }

    fun cleanTitle(title: String?): String {
        if (title.isNullOrBlank()) return ""
        val raw = stripUnsafeUnicode(title).trim()
        // Reject raw URLs emitted by WebView before <title> parses
        if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true) ||
            raw.startsWith("about:", ignoreCase = true)
        ) {
            return ""
        }
        return raw
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(Regex("""^\(\d+\)\s*"""), "")
            .replace(SITE_SUFFIX, "")
            .replace(WATCH_SUFFIX, "")
            // Strip leading domain prefix like "web.classplusapp.com/"
            .replace(Regex("""^(?:https?://)?(?:[a-z0-9-]+\.)+[a-z]{2,6}(?:/|\s+|$)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[/\\_]+"""), " ")
            .replace("&", "and")
            .replace(INVALID_CHARS, "")
            .replace(Regex("""\.{2,}"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .let { takeByCodePoints(it, 120) }
    }

    fun stripQualityTagForAudio(rawName: String): String {
        return rawName
            .replace(Regex("""\s*\(\d{3,4}p(?:\s*[·•][^)]+)?\)\s*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\.(mp4|webm|mkv|ts|m4s|m4a|mp3|vtt|srt|m3u8|mpd)$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { "audio" }
    }

    private fun takeByCodePoints(s: String, maxCp: Int): String {
        if (s.codePointCount(0, s.length) <= maxCp) return s
        val endOffset = s.offsetByCodePoints(0, maxCp)
        return s.substring(0, endOffset).trim()
    }

    fun extractTitleFromUrl(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val uri = Uri.parse(url)
            val segments = uri.pathSegments.orEmpty()
            for (seg in segments.asReversed()) {
                val decoded = runCatching { URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                val stem = decoded.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim()
                if (stem.length in 3..80 &&
                    stem.lowercase(Locale.US) !in GENERIC_URL_SEGMENTS &&
                    !GENERIC_STREAM_STEM.matches(stem) &&
                    !Regex("""^[a-f0-9-]{16,}$""", RegexOption.IGNORE_CASE).matches(stem) &&
                    !Regex("""^\d+$""").matches(stem)
                ) {
                    return stem
                }
            }
            ""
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
        return if (host.isNotBlank()) "${host.replaceFirstChar { it.uppercase() }} Video" else "Video"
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
        var name = stripUnsafeUnicode(rawName)
            .replace("\r", " ")
            .replace("\n", " ")
            .replace("_", " ")
            .replace("&", "and")
            .replace(INVALID_CHARS, "")
            .replace(Regex("""\.{2,}"""), " ")
            .replace(Regex("""[.\s]+$"""), "")
            .replace(Regex("""^[.\s]+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val normalizedExt = when {
            ext.isBlank() -> ""
            ext.startsWith(".") -> ext.lowercase(Locale.US)
            else -> ".${ext.lowercase(Locale.US)}"
        }
        val withoutKnownExt = name.replace(
            Regex("""\.(mp4|webm|m4a|mkv|ts|m4s|mp3|vtt|srt|aac|flv|mov)$""", RegexOption.IGNORE_CASE),
            ""
        ).let { stem ->
            if (normalizedExt.isNotEmpty() && stem.lowercase(Locale.US).endsWith(normalizedExt)) {
                stem.dropLast(normalizedExt.length)
            } else {
                stem
            }
        }.trim()

        var cleanStem = if (RESERVED_NAMES.matches(withoutKnownExt)) {
            "${withoutKnownExt}_media"
        } else {
            withoutKnownExt
        }
        if (cleanStem.isBlank()) {
            cleanStem = "download"
        }

        val maxStemCp = (maxLength - normalizedExt.length).coerceAtLeast(16)
        val stem = takeByCodePoints(cleanStem, maxStemCp).replace(Regex("""^[.\s]+|[.\s]+$"""), "").ifBlank { "download" }
        return stem + normalizedExt
    }

    fun sanitizeFolderName(rawName: String, maxLength: Int = 80): String {
        val cleaned = stripUnsafeUnicode(rawName)
            .replace("\r", " ")
            .replace("\n", " ")
            .replace("/", " ")
            .replace("\\", " ")
            .replace(INVALID_CHARS, "")
            .replace(Regex("""\.{2,}"""), " ")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""^[.\s]+|[.\s]+$"""), "")
            .trim()
        val limited = takeByCodePoints(cleaned.ifBlank { "Playlist" }, maxLength)
            .replace(Regex("""^[.\s]+|[.\s]+$"""), "")
            .ifBlank { "Playlist" }
        return if (RESERVED_NAMES.matches(limited)) "${limited}_dir" else limited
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
