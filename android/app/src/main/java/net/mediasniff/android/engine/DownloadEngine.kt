package net.mediasniff.android.engine

import android.content.Context
import android.webkit.CookieManager
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.CookieHelper
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Coordinates metadata probing and yt-dlp execution:
 * - On-device probing (YouTube Innertube, HLS/DASH/Vimeo, Instagram Embed/GraphQL/SSR, Webpage fallback)
 * - Explicit yt-dlp probing/execution ONLY when the user selects yt-dlp or grants permission
 */
class DownloadEngine(
    private val context: Context,
    private val youTubeEngine: YouTubeInnertubeEngine,
    private val hlsDashEngine: HlsDashEngine
) {
    private val httpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    class OnDeviceInspectException(message: String) : Exception(message)
    class InstagramBlockedException(val resolvedUrl: String, message: String) : Exception(message)

    suspend fun fetchInfoOnDevice(
        url: String,
        headers: Map<String, String> = emptyMap(),
        useCookies: Boolean = false,
        allowYtDlpForInstagram: Boolean = true
    ): DetectedStream = withContext(Dispatchers.IO) {
        val lower = url.lowercase(Locale.US)

        // 1. On-Device YouTube Innertube (do not disturb)
        if (StreamFilters.isYouTubeUrl(url)) {
            return@withContext youTubeEngine.fetchMetadata(url)
                ?: throw OnDeviceInspectException("Could not resolve YouTube streams on-device.")
        }

        // 2. On-Device HLS / DASH / Vimeo master.json parser
        if (".m3u8" in lower || ".mpd" in lower || "master.json" in lower) {
            hlsDashEngine.parseManifestToStream(url, headers, headers["Referer"])?.let {
                return@withContext it
            }
        }

        // 3. Direct media file URL
        if (Regex("""\.(mp4|webm|mkv|mov|mp3|m4a|aac)(\?|#|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            val ext = SmartName.inferExtension(url, StreamType.DIRECT).removePrefix(".")
            return@withContext DetectedStream(
                id = Protocol.generateMediaId("direct", url),
                url = url,
                pageUrl = headers["Referer"],
                title = SmartName.bestDisplayTitle(null, url, headers["Referer"]),
                type = StreamType.DIRECT,
                headers = headers,
                qualityLabel = ext.uppercase(Locale.US),
                formats = listOf(FormatOption("direct", "Direct ($ext)", "best", ext = ext, isDirect = true, directUrl = url)),
                parsed = true
            )
        }

        // 4. Instagram: resolve /share/... links first, try on-device (ruling->csrf->graphql + i.instagram.com + embed);
        // if login-blocked and user enabled yt-dlp for Instagram, invoke yt-dlp on the canonical URL.
        if ("instagram.com" in lower || "instagr.am" in lower) {
            val (stream, resolvedCanonicalUrl) = extractInstagramOnDeviceWithResolved(url, useCookies)
            if (stream != null) return@withContext stream
            val probeTarget = resolvedCanonicalUrl ?: url
            if (allowYtDlpForInstagram) {
                runCatching { fetchInfoWithYtDlp(probeTarget, headers, useCookies) }.getOrNull()?.let {
                    return@withContext it
                }
            }
            throw InstagramBlockedException(
                resolvedUrl = probeTarget,
                message = "Instagram blocked unauthenticated extraction for this link. Open it in the Sniffer tab (or allow yt-dlp)."
            )
        }

        // 5. Generic Webpage HTML / Vimeo / HLS / DASH / og:video extractor
        scrapeWebpageFallback(url, headers, useCookies)?.let { return@withContext it }

        throw OnDeviceInspectException("Could not extract a playable stream on-device from this link.")
    }

    suspend fun fetchInfoWithYtDlp(
        url: String,
        headers: Map<String, String> = emptyMap(),
        useCookies: Boolean = false
    ): DetectedStream = withContext(Dispatchers.IO) {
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
        } finally {
            CookieHelper.safeDelete(cookieFile)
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

    /**
     * Multi-strategy on-device Instagram Reel/Post extractor for Share/Paste links:
     * 1. Resolves /share/reel/... redirects to canonical shortcode
     * 2. Public /reel/<shortcode>/embed/captioned/ (works without login for public posts)
     * 3. GraphQL doc_id=8845758582119845 with X-IG-App-ID + optional WebView cookies
     * 4. ?__a=1&__d=dis + SSR HTML fallback
     */
    private fun extractInstagramOnDeviceWithResolved(rawUrl: String, useCookies: Boolean): Pair<DetectedStream?, String?> {
        val desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val cookies = if (useCookies) runCatching { CookieManager.getInstance().getCookie("https://www.instagram.com/") }.getOrNull() else null

        var resolvedUrl = rawUrl
        var shortcode = Regex("""/(?:reel|reels|p|tv)/([a-zA-Z0-9_-]+)""").find(rawUrl)?.groupValues?.getOrNull(1)
        if (shortcode == null) {
            // Follow /share/... and /share/reel/... redirects & canonical tags
            runCatching {
                val req = Request.Builder().url(rawUrl)
                    .header("User-Agent", desktopUa)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .apply { if (!cookies.isNullOrBlank()) header("Cookie", cookies) }
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    resolvedUrl = resp.request.url.toString()
                    if ("/accounts/login" in resolvedUrl) {
                        val nextUrl = android.net.Uri.parse(resolvedUrl).getQueryParameter("next")
                        if (!nextUrl.isNullOrBlank()) {
                            resolvedUrl = if (nextUrl.startsWith("/")) "https://www.instagram.com$nextUrl" else nextUrl
                        }
                    }
                    val html = resp.body?.string().orEmpty()
                    val scRegex = Regex("""/(?:reel|reels|p|tv)/([a-zA-Z0-9_-]+)""")
                    shortcode = scRegex.find(resolvedUrl)?.groupValues?.getOrNull(1)
                        ?: Regex("""<link[^>]+rel=["']canonical["'][^>]+href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                            .find(html)?.groupValues?.getOrNull(1)?.let { scRegex.find(it)?.groupValues?.getOrNull(1) }
                        ?: Regex("""<meta[^>]+property=["']og:url["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                            .find(html)?.groupValues?.getOrNull(1)?.let { scRegex.find(it)?.groupValues?.getOrNull(1) }
                        ?: scRegex.find(html.replace("\\/", "/"))?.groupValues?.getOrNull(1)
                        ?: Regex(""""shortcode"\s*:\s*"([a-zA-Z0-9_-]+)"""").find(html)?.groupValues?.getOrNull(1)
                    if (shortcode != null) {
                        resolvedUrl = "https://www.instagram.com/reel/$shortcode/"
                    }
                    parseInstagramFromHtmlOrJson(html, shortcode, resolvedUrl)?.let { return it to resolvedUrl }
                }
            }
        }

        val sc = shortcode ?: return null to resolvedUrl
        val canonicalPage = "https://www.instagram.com/reel/$sc/"
        val mediaPk = shortcodeToInstagramPk(sc)
        val result = extractInstagramFromStrategies(sc, canonicalPage, mediaPk, desktopUa, cookies)
        return result to canonicalPage
    }

    private fun extractInstagramFromStrategies(
        sc: String,
        canonicalPage: String,
        mediaPk: String?,
        desktopUa: String,
        cookies: String?
    ): DetectedStream? {
        // Strategy A: yt-dlp's exact session bootstrap (get_ruling_for_content -> csrf -> GraphQL) + API info
        var csrfToken = cookies?.let { Regex("""csrftoken=([^;]+)""").find(it)?.groupValues?.getOrNull(1) }
        var combinedCookies = cookies.orEmpty()

        if (mediaPk != null) {
            runCatching {
                val rulingReq = Request.Builder()
                    .url("https://i.instagram.com/api/v1/web/get_ruling_for_content/?content_type=MEDIA&target_id=$mediaPk")
                    .header("User-Agent", desktopUa)
                    .header("X-IG-App-ID", "936619743392459")
                    .apply { if (combinedCookies.isNotBlank()) header("Cookie", combinedCookies) }
                    .build()
                httpClient.newCall(rulingReq).execute().use { resp ->
                    val setCookies = resp.headers("Set-Cookie")
                    for (scHdr in setCookies) {
                        val nv = scHdr.substringBefore(";")
                        if (nv.startsWith("csrftoken=")) csrfToken = nv.substringAfter("=")
                        if (nv.isNotBlank()) {
                            combinedCookies = if (combinedCookies.isBlank()) nv else "$combinedCookies; $nv"
                        }
                    }
                }
            }

            if ("sessionid=" in combinedCookies) {
                runCatching {
                    val apiReq = Request.Builder()
                        .url("https://i.instagram.com/api/v1/media/$mediaPk/info/")
                        .header("User-Agent", desktopUa)
                        .header("X-IG-App-ID", "936619743392459")
                        .header("Cookie", combinedCookies)
                        .build()
                    httpClient.newCall(apiReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            parseInstagramFromHtmlOrJson(resp.body?.string().orEmpty(), sc, canonicalPage)?.let { return it }
                        }
                    }
                }
            }
        }

        // Strategy B: GraphQL endpoint with X-CSRFToken + X-IG-App-ID
        runCatching {
            val vars = URLEncoder.encode("""{"shortcode":"$sc","child_comment_count":3,"fetch_comment_count":40,"parent_comment_count":24,"has_threaded_comments":true}""", "UTF-8")
            val gqlUrl = "https://www.instagram.com/graphql/query/?doc_id=8845758582119845&variables=$vars"
            val req = Request.Builder().url(gqlUrl)
                .header("User-Agent", desktopUa)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("X-IG-App-ID", "936619743392459")
                .header("Referer", canonicalPage)
                .apply {
                    csrfToken?.let { header("X-CSRFToken", it) }
                    if (combinedCookies.isNotBlank()) header("Cookie", combinedCookies)
                }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    parseInstagramFromHtmlOrJson(body, sc, canonicalPage)?.let { return it }
                }
            }
        }

        // Strategy C: Public /embed/ & /embed/captioned/ endpoints
        for (embedPath in listOf(
            "https://www.instagram.com/reel/$sc/embed/",
            "https://www.instagram.com/reel/$sc/embed/captioned/",
            "https://www.instagram.com/p/$sc/embed/"
        )) {
            runCatching {
                val req = Request.Builder().url(embedPath)
                    .header("User-Agent", desktopUa)
                    .apply { if (combinedCookies.isNotBlank()) header("Cookie", combinedCookies) }
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val html = resp.body?.string().orEmpty()
                        parseInstagramFromHtmlOrJson(html, sc, canonicalPage)?.let { return it }
                    }
                }
            }
        }

        // Strategy D: ?__a=1&__d=dis + full page HTML
        for (candUrl in listOf("https://www.instagram.com/p/$sc/?__a=1&__d=dis", canonicalPage)) {
            runCatching {
                val req = Request.Builder().url(candUrl)
                    .header("User-Agent", desktopUa)
                    .header("X-IG-App-ID", "936619743392459")
                    .apply { if (combinedCookies.isNotBlank()) header("Cookie", combinedCookies) }
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        parseInstagramFromHtmlOrJson(body, sc, canonicalPage)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun shortcodeToInstagramPk(shortcode: String): String? {
        if (shortcode.length > 28) return null
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        return try {
            var id = java.math.BigInteger.ZERO
            val base = java.math.BigInteger.valueOf(64L)
            for (ch in shortcode) {
                val idx = alphabet.indexOf(ch)
                if (idx < 0) return null
                id = id.multiply(base).add(java.math.BigInteger.valueOf(idx.toLong()))
            }
            id.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun parseInstagramFromHtmlOrJson(raw: String, shortcode: String?, pageUrl: String): DetectedStream? {
        if (raw.isBlank()) return null

        // 1. Try JSON tree traversal if raw is JSON
        if (raw.trimStart().startsWith("{")) {
            runCatching {
                val root = JSONObject(raw)
                findIgMediaNode(root)?.let { node ->
                    return buildInstagramStreamFromJson(node, shortcode, pageUrl)
                }
            }
        }

        // 2. Look for video_versions JSON array inside HTML/script
        val vvIdx = raw.indexOf("\"video_versions\"")
        if (vvIdx >= 0) {
            val arrStart = raw.indexOf('[', vvIdx)
            if (arrStart > vvIdx && arrStart - vvIdx < 30) {
                extractBalanced(raw, arrStart, '[', ']')?.let { arrStr ->
                    runCatching {
                        val arr = JSONArray(arrStr)
                        if (arr.length() > 0) {
                            val pseudo = JSONObject().put("video_versions", arr)
                            return buildInstagramStreamFromJson(pseudo, shortcode, pageUrl)
                        }
                    }
                }
            }
        }

        // 3. Look for escaped or direct video_url / playable_url / og:video inside embed HTML
        val videoUrlMatch = Regex("\"video_url\"\\s*:\\s*\"([^\"]+)\"").find(raw)
            ?: Regex("\"playable_url_quality_hd\"\\s*:\\s*\"([^\"]+)\"").find(raw)
            ?: Regex("\"playable_url\"\\s*:\\s*\"([^\"]+)\"").find(raw)
            ?: Regex("<meta[^>]+property=[\"']og:video(?::secure_url)?[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(raw)

        val foundUrl = videoUrlMatch?.groupValues?.getOrNull(1)
            ?.replace("\\u0026", "&")
            ?.replace("\\/", "/")
            ?.replace("&amp;", "&")
            ?.takeIf { it.startsWith("http") }
            ?: return null

        val username = Regex("\"username\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.getOrNull(1)
        val thumb = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.getOrNull(1)?.replace("&amp;", "&")
        val title = if (!username.isNullOrBlank()) {
            "Instagram Reel by @$username"
        } else if (!shortcode.isNullOrBlank()) {
            "Instagram Reel $shortcode"
        } else {
            "Instagram Video"
        }

        return DetectedStream(
            id = Protocol.generateMediaId("instagram", shortcode ?: foundUrl),
            url = foundUrl,
            pageUrl = pageUrl,
            title = title,
            type = StreamType.INSTAGRAM,
            thumbnailUrl = thumb,
            uploader = username,
            headers = mapOf("Referer" to "https://www.instagram.com/"),
            formats = listOf(
                FormatOption("ig_mp4", "MP4 Video", "best", ext = "mp4", isDirect = true, directUrl = foundUrl),
                FormatOption("ig_audio", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = foundUrl)
            ),
            shortcode = shortcode,
            qualityLabel = "MP4",
            parsed = true
        )
    }

    private fun findIgMediaNode(obj: Any?): JSONObject? {
        when (obj) {
            is JSONObject -> {
                if ((obj.has("video_versions") && (obj.optJSONArray("video_versions")?.length() ?: 0) > 0) ||
                    obj.optString("video_dash_manifest").contains("<MPD") ||
                    obj.optString("video_url").startsWith("http")
                ) {
                    return obj
                }
                for (k in obj.keys()) {
                    findIgMediaNode(obj.opt(k))?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) {
                    findIgMediaNode(obj.opt(i))?.let { return it }
                }
            }
        }
        return null
    }

    private fun buildInstagramStreamFromJson(node: JSONObject, shortcodeHint: String?, pageUrl: String): DetectedStream? {
        val sc = node.optString("code").ifBlank { node.optString("shortcode") }.ifBlank { shortcodeHint.orEmpty() }.takeIf { it.isNotBlank() }
        val user = node.optJSONObject("user") ?: node.optJSONObject("owner")
        val username = user?.optString("username")?.takeIf { it.isNotBlank() }
        val caption = SmartName.cleanTitle(
            node.optJSONObject("caption")?.optString("text")
                ?: node.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")?.optJSONObject(0)?.optJSONObject("node")?.optString("text")
        )
        val title = when {
            username != null && caption.isNotBlank() && !SmartName.isGenericTitle(caption) -> "@$username - $caption"
            username != null -> "Instagram Reel by @$username"
            caption.isNotBlank() && !SmartName.isGenericTitle(caption) -> caption
            sc != null -> "Instagram Reel $sc"
            else -> "Instagram Video"
        }

        val formats = mutableListOf<FormatOption>()
        var audioUrl: String? = null

        val dashXml = node.optString("video_dash_manifest")
        if (dashXml.contains("<MPD")) {
            val dash = hlsDashEngine.parseDash(dashXml, pageUrl)
            audioUrl = dash.audioTracks.maxByOrNull { it.bitrate }?.url
            dash.videoTracks.sortedByDescending { it.height }.forEachIndexed { idx, v ->
                formats += FormatOption(
                    id = "ig_dash_${v.height}_$idx",
                    label = if (v.height > 0) "${v.height}p (HD Mux)" else "HD Mux",
                    selector = "bestvideo+bestaudio/best",
                    height = v.height,
                    width = v.width,
                    bitrate = v.bitrate,
                    ext = "mp4",
                    isDash = true,
                    directUrl = v.url,
                    audioUrl = audioUrl
                )
            }
        }

        val vv = node.optJSONArray("video_versions")
        if (vv != null) {
            for (i in 0 until vv.length()) {
                val v = vv.optJSONObject(i) ?: continue
                val u = v.optString("url").takeIf { it.startsWith("http") } ?: continue
                val h = v.optInt("height", 0)
                val w = v.optInt("width", 0)
                formats += FormatOption(
                    id = "ig_prog_${h}_$i",
                    label = if (h > 0) "${h}p (MP4)" else "MP4 Video",
                    selector = "best",
                    height = h,
                    width = w,
                    ext = "mp4",
                    isDirect = true,
                    directUrl = u
                )
            }
        } else {
            val vu = node.optString("video_url").takeIf { it.startsWith("http") }
            if (vu != null) {
                formats += FormatOption("ig_mp4", "MP4 Video", "best", height = 720, ext = "mp4", isDirect = true, directUrl = vu)
            }
        }

        val sorted = formats.distinctBy { "${it.height}_${it.isDash}" }.sortedByDescending { it.height * 10 + if (it.isDash) 1 else 0 }.toMutableList()
        if (sorted.isEmpty()) return null
        sorted += FormatOption("ig_audio", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = audioUrl ?: sorted.first().directUrl)

        val thumb = node.optJSONObject("image_versions2")?.optJSONArray("candidates")?.optJSONObject(0)?.optString("url")
            ?: node.optString("display_url").takeIf { it.startsWith("http") }

        return DetectedStream(
            id = Protocol.generateMediaId("instagram", sc ?: pageUrl),
            url = sorted.first().directUrl ?: pageUrl,
            pageUrl = pageUrl,
            title = title,
            type = StreamType.INSTAGRAM,
            thumbnailUrl = thumb,
            uploader = username,
            headers = mapOf("Referer" to "https://www.instagram.com/"),
            formats = sorted,
            audioRenditions = audioUrl?.let { listOf(AudioOption("ig_aud", "Default Audio", it, isDash = true)) } ?: emptyList(),
            audioUrl = audioUrl,
            shortcode = sc,
            qualityLabel = sorted.first().label,
            parsed = true
        )
    }

    private fun extractBalanced(text: String, startIndex: Int, openCh: Char, closeCh: Char): String? {
        var depth = 0
        var inStr = false
        var esc = false
        for (i in startIndex until text.length) {
            val c = text[i]
            if (esc) { esc = false; continue }
            if (c == '\\' && inStr) { esc = true; continue }
            if (c == '"') { inStr = !inStr; continue }
            if (!inStr) {
                if (c == openCh) depth++
                else if (c == closeCh) {
                    depth--
                    if (depth == 0) return text.substring(startIndex, i + 1)
                }
            }
        }
        return null
    }

    private suspend fun scrapeWebpageFallback(
        url: String,
        headers: Map<String, String>,
        useCookies: Boolean
    ): DetectedStream? {
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            if (useCookies) {
                runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { reqBuilder.header("Cookie", it) }
            }
            val html = httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string().orEmpty()
            }
            if (html.isBlank()) return null

            val pageTitle = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.trim()
            val pageThumb = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.replace("&amp;", "&")
                ?: Regex("""<meta[^>]+name=["']twitter:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.getOrNull(1)?.replace("&amp;", "&")
                ?: Regex("""<video[^>]+poster=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.getOrNull(1)?.replace("&amp;", "&")

            // Look for Vimeo embed
            Regex("""player\.vimeo\.com/video/(\d+)""").find(html)?.groupValues?.getOrNull(1)?.let { vimeoId ->
                runCatching {
                    val cfgReq = Request.Builder().url("https://player.vimeo.com/video/$vimeoId/config")
                        .header("Referer", url).build()
                    httpClient.newCall(cfgReq).execute().use { r ->
                        if (r.isSuccessful) {
                            val cfg = JSONObject(r.body?.string().orEmpty())
                            val prog = cfg.optJSONObject("request")?.optJSONObject("files")?.optJSONArray("progressive")
                            val firstUrl = prog?.optJSONObject(0)?.optString("url")
                            if (!firstUrl.isNullOrBlank()) {
                                return DetectedStream(
                                    id = Protocol.generateMediaId("vimeo", vimeoId),
                                    url = firstUrl,
                                    pageUrl = url,
                                    title = SmartName.bestDisplayTitle(pageTitle, firstUrl, url),
                                    type = StreamType.VIMEO,
                                    headers = mapOf("Referer" to url),
                                    vimeoId = vimeoId,
                                    formats = listOf(FormatOption("vimeo_mp4", "MP4 Video", "best", ext = "mp4", isDirect = true, directUrl = firstUrl)),
                                    parsed = true
                                )
                            }
                        }
                    }
                }
            }

            val m3u8 = Regex("""https?://[^\s"'<>\\]+\.m3u8[^\s"'<>\\]*""", RegexOption.IGNORE_CASE).find(html)?.value?.replace("\\u0026", "&")
            if (m3u8 != null) {
                return hlsDashEngine.parseManifestToStream(m3u8, headers + mapOf("Referer" to url), url, pageTitle)?.let {
                    if (it.thumbnailUrl.isNullOrBlank() && !pageThumb.isNullOrBlank()) it.copy(thumbnailUrl = pageThumb) else it
                }
            }
            val mpd = Regex("""https?://[^\s"'<>\\]+\.mpd[^\s"'<>\\]*""", RegexOption.IGNORE_CASE).find(html)?.value?.replace("\\u0026", "&")
            if (mpd != null) {
                return hlsDashEngine.parseManifestToStream(mpd, headers + mapOf("Referer" to url), url, pageTitle)?.let {
                    if (it.thumbnailUrl.isNullOrBlank() && !pageThumb.isNullOrBlank()) it.copy(thumbnailUrl = pageThumb) else it
                }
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
                    type = StreamType.DIRECT,
                    thumbnailUrl = pageThumb,
                    headers = headers + mapOf("Referer" to url),
                    qualityLabel = ext.uppercase(Locale.US),
                    formats = listOf(FormatOption("direct", "Direct ($ext)", "best", ext = ext, isDirect = true, directUrl = ogVideo)),
                    parsed = true
                )
            }
            null
        } catch (_: Exception) {
            null
        }
    }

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

        val baseUrl = info.webpageUrl ?: sourceUrl
        val resolvedHeaders = if (headers.isEmpty() && streamType == StreamType.INSTAGRAM) {
            mapOf(
                "Referer" to "https://www.instagram.com/",
                "Origin" to "https://www.instagram.com",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
        } else {
            headers
        }

        return DetectedStream(
            id = Protocol.generateMediaId(streamType.name.lowercase(Locale.US), baseUrl),
            url = baseUrl,
            pageUrl = baseUrl,
            title = SmartName.cleanTitle(info.title).ifBlank { info.title ?: "Untitled" },
            type = streamType,
            thumbnailUrl = info.thumbnail,
            durationSec = (info.duration as? Number)?.toLong() ?: 0L,
            uploader = info.uploader,
            headers = resolvedHeaders,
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

        val bestCombinedAudioUrl = rawFormats
            .filter { it.acodec != null && it.acodec != "none" && (it.vcodec == null || it.vcodec == "none") }
            .maxByOrNull { (it.tbr as? Number)?.toDouble() ?: 0.0 }
            ?.url

        if (heights.isEmpty()) {
            val singleMuxedUrl = rawFormats.firstOrNull { !it.url.isNullOrBlank() }?.url
            options += FormatOption(
                id = "best",
                label = "Best Available (MP4)",
                selector = "bestvideo+bestaudio/best",
                ext = "mp4",
                directUrl = singleMuxedUrl
            )
        } else {
            heights.take(6).forEach { h ->
                val matching = rawFormats.filter { ((it.height as? Number)?.toInt() ?: 0) == h }
                val approxBytes = matching.maxOfOrNull { fmt ->
                    val exact = (fmt.fileSize as? Number)?.toLong() ?: 0L
                    if (exact > 0L) exact else ((fmt.fileSizeApproximate as? Number)?.toLong() ?: 0L)
                } ?: 0L
                val muxedFmt = matching.firstOrNull { it.acodec != null && it.acodec != "none" && !it.url.isNullOrBlank() }
                val videoOnlyFmt = matching.firstOrNull { !it.url.isNullOrBlank() }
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
                    // Flexible selector avoids missing audio when IG/sites use non-m4a audio or muxed mp4
                    selector = "bestvideo[height<=$h]+bestaudio/best[height<=$h]/best",
                    height = h,
                    ext = "mp4",
                    isDirect = muxedFmt != null,
                    isDash = muxedFmt == null && videoOnlyFmt != null && bestCombinedAudioUrl != null,
                    directUrl = muxedFmt?.url ?: videoOnlyFmt?.url,
                    audioUrl = if (muxedFmt == null) bestCombinedAudioUrl else null,
                    estimatedBytes = approxBytes
                )
            }
        }

        options += FormatOption(
            id = "audio_m4a",
            label = "Audio Only (M4A)",
            selector = "bestaudio/best",
            ext = "m4a",
            isAudioOnly = true,
            directUrl = bestCombinedAudioUrl
        )
        options += FormatOption(
            id = "audio_mp3",
            label = "Audio Only (MP3)",
            selector = "bestaudio/best",
            ext = "mp3",
            isAudioOnly = true,
            directUrl = bestCombinedAudioUrl
        )

        return options
    }
}
