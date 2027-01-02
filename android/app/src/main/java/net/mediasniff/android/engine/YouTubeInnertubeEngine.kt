package net.mediasniff.android.engine

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.DetectedPlaylist
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.PlaylistVideoItem
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.RawYtFormat
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.core.SubtitleOption
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device YouTube Innertube + V8 Sandbox Solver + BotGuard WebPO + SABR/UMP + 4 MB Range +
 * Invidious/Cobalt fallback engine matching lib/youtube-downloader.js + offscreen.js downloadYouTube.
 */
class YouTubeInnertubeEngine(
    private val context: Context,
    private val hlsDashEngine: HlsDashEngine,
    private val muxer: OnDeviceMuxer
) {
    private val jsSandbox = YtJsSandbox(context.applicationContext)

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private data class InnertubeClientConfig(
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val androidSdkVersion: Int? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val origin: String? = null,
        val referer: String? = null,
        val requiresVisitorData: Boolean = false,
        val useCookies: Boolean = false
    )

    private data class YtAuthHeaders(
        val hasCookies: Boolean,
        val cookieHeader: String?,
        val authorization: String?
    )

    private data class InnertubeResult(
        val client: InnertubeClientConfig,
        val playerResponse: JSONObject,
        val adaptiveFormats: List<RawYtFormat>,
        val formats: List<RawYtFormat>,
        val rawAdaptiveFormats: List<RawYtFormat>,
        val jsUrl: String?,
        val poToken: String?,
        val serverAbrStreamingUrl: String?,
        val videoPlaybackUstreamerConfig: String?,
        val isSabrOnly: Boolean = false
    )

    private data class ResolvedStreams(
        val source: String,
        val videoUrl: String?,
        val audioUrl: String?,
        val isCombined: Boolean,
        val hlsManifestUrl: String?,
        val userAgent: String,
        val origin: String?,
        val referer: String?,
        val isWebm: Boolean = false,
        val audioIsWebm: Boolean = false,
        val isSabr: Boolean = false,
        val sabrVideoFormat: RawYtFormat? = null,
        val sabrAudioFormat: RawYtFormat? = null,
        val sabrUrl: String? = null,
        val sabrConfig: String? = null,
        val poToken: String? = null,
        val clientIdInt: Int = 1,
        val clientVersion: String = "2.20260114.08.00",
        val audioTracks: List<AudioOption> = emptyList(),
        val captions: List<SubtitleOption> = emptyList()
    )

    @Volatile private var cachedVisitorData: String? = null
    @Volatile private var visitorDataFetchedAt: Long = 0L
    @Volatile private var cachedPoToken: String? = null
    @Volatile private var poTokenFetchedAt: Long = 0L
    @Volatile private var poTokenBinding: String? = null
    @Volatile private var cachedJsUrl: String? = null
    @Volatile private var jsUrlFetchedAt: Long = 0L

    @Volatile private var bgMinterSessionId: String? = null
    @Volatile private var bgIntegrityToken: String? = null
    @Volatile private var bgExpiresAt: Long = 0L
    private val poMintMutex = Mutex()

    private val tvClient = InnertubeClientConfig(
        clientName = "TVHTML5",
        clientVersion = "7.20260114.12.00",
        clientId = "7",
        userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)",
        origin = "https://www.youtube.com",
        referer = "https://www.youtube.com/tv",
        useCookies = true
    )

    private val webClient = InnertubeClientConfig(
        clientName = "WEB",
        clientVersion = "2.20260114.08.00",
        clientId = "1",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        origin = "https://www.youtube.com",
        referer = "https://www.youtube.com/",
        useCookies = true
    )

    private val baseMobileClients = listOf(
        InnertubeClientConfig(
            clientName = "VISIONOS",
            clientVersion = "1.02",
            clientId = "101",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1",
            osName = "visionOS",
            osVersion = "26.5.23O471",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            requiresVisitorData = true
        ),
        InnertubeClientConfig(
            clientName = "IOS",
            clientVersion = "21.02.3",
            clientId = "5",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
            userAgent = "com.google.ios.youtube/21.02.3 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        ),
        InnertubeClientConfig(
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            clientId = "28",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32,
            osName = "Android",
            osVersion = "12L",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        ),
        InnertubeClientConfig(
            clientName = "ANDROID",
            clientVersion = "21.02.35",
            clientId = "3",
            androidSdkVersion = 30,
            osName = "Android",
            osVersion = "11",
            userAgent = "com.google.android.youtube/21.02.35 (Linux; U; Android 11) gzip"
        )
    )

    private fun orderedClients(hasPoToken: Boolean): List<InnertubeClientConfig> =
        if (hasPoToken) baseMobileClients + listOf(webClient, tvClient)
        else baseMobileClients + listOf(tvClient, webClient)

    private val invidiousFallbacks = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yewtu.be",
        "https://invidious.jing.rocks",
        "https://invidious.privacyredirect.com"
    )

    private val cobaltFallbacks = listOf(
        "https://api.cobalt.tools",
        "https://cobalt-api.kwiatekmiki.com"
    )

    fun extractVideoId(url: String): String? {
        try {
            val uri = Uri.parse(url)
            val host = uri.host.orEmpty().lowercase(Locale.US)
            val path = uri.path.orEmpty()
            if ("youtu.be" in host) {
                return path.trimStart('/').substringBefore('/').takeIf { it.isNotBlank() }
            }
            if ("youtube.com" in host || "youtube-nocookie.com" in host) {
                if (path.startsWith("/shorts/")) return path.removePrefix("/shorts/").substringBefore('/').takeIf { it.isNotBlank() }
                if (path.startsWith("/live/")) return path.removePrefix("/live/").substringBefore('/').takeIf { it.isNotBlank() }
                if (path.startsWith("/embed/")) return path.removePrefix("/embed/").substringBefore('/').takeIf { it.isNotBlank() }
                uri.getQueryParameter("v")?.takeIf { it.isNotBlank() }?.let { return it }
            }
        } catch (_: Exception) { }
        return Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/)([a-zA-Z0-9_-]{11})""")
            .find(url)?.groupValues?.getOrNull(1)
    }

    suspend fun fetchPlaylist(playlistUrl: String): DetectedPlaylist? = withContext(Dispatchers.IO) {
        val listId = StreamFilters.extractYouTubePlaylistId(playlistUrl) ?: return@withContext null
        val watchVid = extractVideoId(playlistUrl)
        val canonicalUrl = "https://www.youtube.com/playlist?list=$listId"
        val items = mutableListOf<PlaylistVideoItem>()
        val seenIds = HashSet<String>()
        var playlistTitle: String? = null
        var playlistAuthor: String? = null
        val auth = getYtAuthHeaders()

        fun postBrowseOrNext(endpoint: String, payload: JSONObject): JSONObject? {
            return runCatching {
                val reqBuilder = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", webClient.userAgent)
                    .header("Origin", "https://www.youtube.com")
                    .header("Referer", canonicalUrl)
                    .header("X-YouTube-Client-Name", "1")
                    .header("X-YouTube-Client-Version", "2.20260401.00.00")
                if (auth.hasCookies && auth.cookieHeader != null) {
                    reqBuilder.header("Cookie", auth.cookieHeader)
                    auth.authorization?.let {
                        reqBuilder.header("Authorization", it)
                        reqBuilder.header("X-Goog-AuthUser", "0")
                        reqBuilder.header("X-Origin", "https://www.youtube.com")
                    }
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    JSONObject(resp.body?.string().orEmpty())
                }
            }.getOrNull()
        }

        fun ytText(obj: JSONObject?): String {
            if (obj == null) return ""
            obj.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
            obj.optString("content").takeIf { it.isNotBlank() }?.let { return it }
            val runs = obj.optJSONArray("runs") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until runs.length()) {
                sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
            }
            return sb.toString().trim()
        }

        fun parseDurationLabel(raw: String): Long {
            val parts = raw.trim().split(":").mapNotNull { it.toLongOrNull() }
            return when (parts.size) {
                3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
                2 -> parts[0] * 60L + parts[1]
                1 -> parts[0]
                else -> 0L
            }
        }

        fun addItem(vid: String, rawTitle: String, rawChannel: String?, durSec: Long) {
            if (vid.isBlank() || !seenIds.add(vid)) return
            val cleanTitle = SmartName.cleanTitle(rawTitle).ifBlank { "YouTube Video $vid" }
            val cleanChan = rawChannel?.trim()?.takeIf { it.isNotBlank() && it != "•" }
            items += PlaylistVideoItem(
                videoId = vid,
                url = "https://www.youtube.com/watch?v=$vid",
                title = cleanTitle,
                channel = cleanChan,
                durationSec = durSec,
                thumbnailUrl = "https://i.ytimg.com/vi/$vid/hqdefault.jpg",
                index = items.size + 1
            )
        }

        fun walkJson(node: Any?, continuations: MutableList<String>) {
            when (node) {
                is JSONObject -> {
                    if (playlistTitle == null) {
                        node.optJSONObject("playlistHeaderRenderer")?.let { hdr ->
                            playlistTitle = ytText(hdr.optJSONObject("title")).ifBlank { null }
                            playlistAuthor = ytText(hdr.optJSONObject("ownerText")).ifBlank { null }
                        }
                    }
                    if (playlistTitle == null) {
                        node.optJSONObject("playlistMetadataRenderer")?.let { meta ->
                            playlistTitle = meta.optString("title").takeIf { it.isNotBlank() }
                        }
                    }
                    if (playlistTitle == null) {
                        node.optJSONObject("pageHeaderViewModel")?.let { ph ->
                            val t = ph.optJSONObject("title")?.optJSONObject("dynamicTextViewModel")
                                ?.optJSONObject("text")?.optString("content").orEmpty()
                            if (t.isNotBlank()) playlistTitle = t
                        }
                    }

                    node.optJSONObject("playlistVideoRenderer")?.let { pvr ->
                        val vid = pvr.optString("videoId")
                        val title = ytText(pvr.optJSONObject("title"))
                        val chan = ytText(pvr.optJSONObject("shortBylineText"))
                        val dur = pvr.optString("lengthSeconds").toLongOrNull()
                            ?: parseDurationLabel(ytText(pvr.optJSONObject("lengthText")))
                        if (vid.length == 11 && title.isNotBlank()) {
                            addItem(vid, title, chan, dur)
                        }
                    }

                    node.optJSONObject("playlistPanelVideoRenderer")?.let { ppr ->
                        val vid = ppr.optString("videoId")
                        val title = ytText(ppr.optJSONObject("title"))
                        val chan = ytText(ppr.optJSONObject("longBylineText"))
                            .ifBlank { ytText(ppr.optJSONObject("shortBylineText")) }
                        val dur = parseDurationLabel(ytText(ppr.optJSONObject("lengthText")))
                        if (vid.length == 11 && title.isNotBlank()) {
                            addItem(vid, title, chan, dur)
                        }
                    }

                    node.optJSONObject("musicResponsiveListItemRenderer")?.let { mr ->
                        val vid = mr.optJSONObject("overlay")
                            ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                            ?.optJSONObject("content")
                            ?.optJSONObject("musicPlayButtonRenderer")
                            ?.optJSONObject("playNavigationEndpoint")
                            ?.optJSONObject("watchEndpoint")
                            ?.optString("videoId").orEmpty()
                        if (vid.length == 11) {
                            val cols = mr.optJSONArray("flexColumns")
                            val t = ytText(cols?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
                            val ch = ytText(cols?.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
                            addItem(vid, t, ch.substringBefore("•").trim(), 0L)
                        }
                    }

                    node.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }?.let { tok ->
                        if (tok !in continuations) continuations += tok
                    }

                    val keys = node.keys()
                    while (keys.hasNext()) {
                        walkJson(node.opt(keys.next()), continuations)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walkJson(node.opt(i), continuations)
                    }
                }
            }
        }

        val webCtx = JSONObject().put(
            "client",
            JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", "2.20260401.00.00")
                .put("hl", "en")
                .put("gl", "US")
        )

        val browseId = if (listId.startsWith("VL")) listId else "VL$listId"
        val continuations = mutableListOf<String>()
        postBrowseOrNext("browse", JSONObject().put("browseId", browseId).put("context", webCtx))?.let { root ->
            walkJson(root, continuations)
        }
        var page = 0
        while (continuations.isNotEmpty() && items.size < 200 && page < 2) {
            val tok = continuations.removeAt(0)
            page++
            postBrowseOrNext("browse", JSONObject().put("continuation", tok).put("context", webCtx))?.let { root ->
                walkJson(root, continuations)
            }
        }

        if (items.isEmpty()) {
            val nextPayload = JSONObject().put("playlistId", listId).put("context", webCtx)
            if (!watchVid.isNullOrBlank()) nextPayload.put("videoId", watchVid)
            postBrowseOrNext("next", nextPayload)?.let { root ->
                walkJson(root, mutableListOf())
            }
        }

        if (items.isEmpty()) {
            runCatching {
                val reqBuilder = Request.Builder()
                    .url(canonicalUrl)
                    .header("User-Agent", webClient.userAgent)
                    .header("Accept-Language", "en-US,en;q=0.9")
                if (auth.hasCookies && auth.cookieHeader != null) {
                    reqBuilder.header("Cookie", auth.cookieHeader)
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val html = resp.body?.string().orEmpty()
                    val m = Regex("""(?:var\s+ytInitialData|window\["ytInitialData"\])\s*=\s*(\{.*?\});\s*(?:</script>|var\s)""", RegexOption.DOT_MATCHES_ALL)
                        .find(html)?.groupValues?.getOrNull(1)
                    if (!m.isNullOrBlank()) {
                        walkJson(JSONObject(m), mutableListOf())
                    }
                }
            }
        }

        if (items.isEmpty()) return@withContext null

        DetectedPlaylist(
            playlistId = listId,
            url = canonicalUrl,
            title = SmartName.cleanTitle(playlistTitle).ifBlank { "YouTube Playlist ($listId)" },
            author = playlistAuthor,
            videos = items
        )
    }

    suspend fun fetchMetadata(
        videoUrl: String,
        hintVisitorData: String? = null,
        hintPoToken: String? = null,
        hintJsUrl: String? = null
    ): DetectedStream? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(videoUrl) ?: return@withContext null
        val itRes = getInnertubeStreams(
            videoId = videoId,
            hintVisitorData = hintVisitorData,
            hintPoToken = hintPoToken,
            hintJsUrl = hintJsUrl
        ) ?: return@withContext null

        val pr = itRes.playerResponse
        val details = pr.optJSONObject("videoDetails") ?: return@withContext null
        val title = SmartName.cleanTitle(details.optString("title")).ifBlank { "YouTube Video $videoId" }
        val author = details.optString("author").takeIf { it.isNotBlank() }
        val duration = details.optString("lengthSeconds").toLongOrNull() ?: 0L
        val thumb = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { arr ->
            var picked: String? = null
            for (i in arr.length() - 1 downTo 0) {
                val u = arr.optJSONObject(i)?.optString("url")?.takeIf { it.startsWith("http", ignoreCase = true) } ?: continue
                if ("maxres" !in u) { picked = u; break }
            }
            picked
        } ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        val allAdaptive = itRes.rawAdaptiveFormats.ifEmpty { itRes.adaptiveFormats }
        val parsedFormats = parseFormatsFromRaw(allAdaptive, itRes.formats)
        if (parsedFormats.isEmpty()) return@withContext null

        val audioOptions = buildYouTubeAudioRenditions(allAdaptive)
        val subtitles = extractCaptionsList(pr)

        DetectedStream(
            id = Protocol.generateMediaId("youtube", "https://www.youtube.com/watch?v=$videoId"),
            url = "https://www.youtube.com/watch?v=$videoId",
            pageUrl = videoUrl,
            title = if (author != null) "$author - $title" else title,
            type = StreamType.YOUTUBE,
            thumbnailUrl = thumb,
            durationSec = duration,
            uploader = author,
            formats = parsedFormats,
            audioRenditions = audioOptions,
            subtitles = subtitles,
            visitorData = cachedVisitorData ?: hintVisitorData,
            poToken = itRes.poToken ?: hintPoToken,
            jsUrl = itRes.jsUrl ?: hintJsUrl,
            serverAbrStreamingUrl = itRes.serverAbrStreamingUrl,
            videoPlaybackUstreamerConfig = itRes.videoPlaybackUstreamerConfig,
            rawAdaptiveFormats = allAdaptive,
            rawFormats = itRes.formats,
            youtubeId = videoId,
            qualityLabel = parsedFormats.firstOrNull { !it.isAudioOnly }?.label ?: "YouTube",
            isLive = details.optBoolean("isLive", false),
            parsed = true
        )
    }

    suspend fun download(
        task: DownloadTask,
        workDir: File,
        outputFile: File,
        subtitleTracks: List<OnDeviceMuxer.MuxSubtitleTrack>,
        cancelFlag: AtomicBoolean,
        onProgress: (progress: Float, etaSeconds: Long, line: String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        val videoId = extractVideoId(task.url)
            ?: throw IllegalArgumentException("Invalid YouTube URL: ${task.url}")
        val targetHeight = task.targetHeight.coerceAtLeast(360)
        val audioExt = task.filename.substringAfterLast('.', "m4a").lowercase(Locale.US)

        val primaryAudioOpt = task.selectedAudios.firstOrNull()
        val isContainerOnlyChoice = primaryAudioOpt == null || (
            primaryAudioOpt.isContainerChoice ||
                (isGenericAudioLabel(primaryAudioOpt.label) && primaryAudioOpt.language.isNullOrBlank())
            )
        val targetAudioLang = primaryAudioOpt?.language?.takeIf { it.isNotBlank() && it != "und" }
        val targetAudioId = primaryAudioOpt?.id?.takeIf { !it.startsWith("yt_aud_") && !it.startsWith("direct_aud_") }
        val targetAudioName = primaryAudioOpt?.label
        val wantsSpecificAudio = !isContainerOnlyChoice && (targetAudioLang != null || targetAudioId != null)
        val preferOpusAudio = primaryAudioOpt?.id?.contains("webm") == true ||
            primaryAudioOpt?.label?.contains("Opus", ignoreCase = true) == true

        onProgress(3f, -1L, "Resolving YouTube streams...")

        val candidates = mutableListOf<ResolvedStreams>()
        val deferredSabrCandidates = mutableListOf<ResolvedStreams>()
        val seenKeys = HashSet<String>()
        fun addCandidate(cand: ResolvedStreams?) {
            if (cand == null) return
            if (!cand.isSabr && cand.hlsManifestUrl == null) {
                if (cand.videoUrl.isNullOrBlank()) return
                if (!cand.isCombined && !task.isAudioOnly && cand.audioUrl.isNullOrBlank() &&
                    !task.selectedAudios.any { it.url == "__NONE__" }
                ) return
            }
            val key = when {
                cand.isSabr -> "sabr:${cand.sabrVideoFormat?.itag ?: 0}:${cand.sabrAudioFormat?.itag ?: 0}:${cand.sabrUrl?.take(48)}"
                cand.hlsManifestUrl != null -> "hls:${cand.hlsManifestUrl}"
                else -> "${cand.videoUrl}||${cand.audioUrl.orEmpty()}"
            }
            if (!seenKeys.add(key)) return
            // Always try direct HTTPS and HLS candidates before falling back to SABR
            if (cand.isSabr) {
                deferredSabrCandidates += cand
            } else {
                candidates += cand
            }
        }

        val triedClients = HashSet<String>()
        var hlsFallbackCand: ResolvedStreams? = null

        suspend fun queryNextInnertube(strictAudio: Boolean) {
            val res = getInnertubeStreams(
                videoId = videoId,
                skipClients = triedClients,
                hintVisitorData = task.visitorData,
                hintPoToken = task.poToken,
                hintJsUrl = task.jsUrl,
                targetAudioLang = targetAudioLang,
                targetAudioId = targetAudioId,
                targetAudioName = targetAudioName
            ) ?: return
            triedClients += res.client.clientName

            val hlsManifest = res.playerResponse.optJSONObject("streamingData")?.optString("hlsManifestUrl")
                ?.takeIf { it.isNotBlank() }
            if (hlsManifest != null && hlsFallbackCand == null) {
                hlsFallbackCand = ResolvedStreams(
                    source = "innertube_hls:${res.client.clientName}",
                    videoUrl = null,
                    audioUrl = null,
                    isCombined = true,
                    hlsManifestUrl = hlsManifest,
                    userAgent = res.client.userAgent,
                    origin = res.client.origin,
                    referer = res.client.referer,
                    captions = extractCaptionsList(res.playerResponse)
                )
            }

            pickBestFromFormats(
                source = "innertube:${res.client.clientName}",
                adaptiveFormats = res.adaptiveFormats,
                combinedFormats = res.formats,
                rawAdaptive = res.rawAdaptiveFormats,
                targetHeight = targetHeight,
                audioOnly = task.isAudioOnly,
                preferOpusAudio = preferOpusAudio,
                targetAudioLang = targetAudioLang,
                targetAudioId = targetAudioId,
                targetAudioName = targetAudioName,
                strictAudio = strictAudio,
                cfg = res.client,
                sabrUrl = res.serverAbrStreamingUrl,
                sabrConfig = res.videoPlaybackUstreamerConfig,
                poToken = res.poToken,
                captions = extractCaptionsList(res.playerResponse)
            ).forEach(::addCandidate)
        }

        // 1. Primary Innertube client resolution (VISIONOS first, plus HLS if provided)
        queryNextInnertube(strictAudio = wantsSpecificAudio)
        if (!wantsSpecificAudio && hlsFallbackCand != null) {
            addCandidate(hlsFallbackCand)
            hlsFallbackCand = null
        }

        // 2. Lazy rawAdaptiveFormats + V8 solver + SABR resolution if primary empty or fails
        var rawResolved = false
        suspend fun resolveRawAdaptiveCandidates() {
            if (rawResolved) return
            rawResolved = true
            if (task.rawAdaptiveFormats.isNotEmpty()) {
                val jsUrl = getWatchJsUrl(videoId, task.jsUrl)
                val pot = ensurePoToken(videoId, task.visitorData, task.poToken)
                val solvedAdaptive = resolveFormatsWithSolver(task.rawAdaptiveFormats, jsUrl, pot)
                pickBestFromFormats(
                    source = "raw_adaptive",
                    adaptiveFormats = solvedAdaptive,
                    combinedFormats = task.rawFormats,
                    rawAdaptive = task.rawAdaptiveFormats,
                    targetHeight = targetHeight,
                    audioOnly = task.isAudioOnly,
                    preferOpusAudio = preferOpusAudio,
                    targetAudioLang = targetAudioLang,
                    targetAudioId = targetAudioId,
                    targetAudioName = targetAudioName,
                    strictAudio = wantsSpecificAudio,
                    cfg = webClient,
                    sabrUrl = task.serverAbrStreamingUrl,
                    sabrConfig = task.videoPlaybackUstreamerConfig,
                    poToken = pot,
                    captions = emptyList()
                ).forEach(::addCandidate)
            }

            // Runtime-captured googlevideo fallback
            val capV = task.fallbackVideoUrls[targetHeight.toString()] ?: task.fallbackVideoUrls["default"] ?: task.fallbackVideoUrls.values.firstOrNull()
            val capA = task.fallbackAudioUrls["mp4"] ?: task.fallbackAudioUrls["default"] ?: task.fallbackAudioUrls.values.firstOrNull()
            if (!wantsSpecificAudio && (!capV.isNullOrBlank() || (task.isAudioOnly && !capA.isNullOrBlank()))) {
                addCandidate(
                    ResolvedStreams(
                        source = "captured",
                        videoUrl = if (task.isAudioOnly) (capA ?: capV) else capV,
                        audioUrl = if (task.isAudioOnly) (capA ?: capV) else capA,
                        isCombined = capA.isNullOrBlank() || task.isAudioOnly,
                        hlsManifestUrl = null,
                        userAgent = webClient.userAgent,
                        origin = "https://www.youtube.com",
                        referer = "https://www.youtube.com/"
                    )
                )
            }
        }

        if (candidates.isEmpty() && wantsSpecificAudio) {
            queryNextInnertube(strictAudio = false)
            if (hlsFallbackCand != null) {
                addCandidate(hlsFallbackCand)
                hlsFallbackCand = null
            }
        }

        var lastError: Exception? = null
        var idx = 0
        var sabrEnqueued = false
        while (idx < candidates.size) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            val cand = candidates[idx++]
            try {
                if (cand.hlsManifestUrl != null && cand.videoUrl == null && !cand.isSabr) {
                    onProgress(8f, -1L, "Downloading via ${cand.source} HLS...")
                    val hlsHeaders = mapOf("User-Agent" to cand.userAgent)
                    return@withContext hlsDashEngine.downloadHlsStream(
                        playlistUrl = cand.hlsManifestUrl,
                        audioPlaylistUrl = null,
                        targetHeight = targetHeight,
                        headers = hlsHeaders,
                        workDir = File(workDir, "hls_yt"),
                        outputFile = outputFile,
                        audioOnly = task.isAudioOnly,
                        audioExt = audioExt,
                        subtitleTracks = subtitleTracks,
                        embedMkv = task.embedMkv,
                        cancelFlag = cancelFlag
                    ) { pct, line -> onProgress(pct, -1L, line) }
                }
                return@withContext executeCandidate(
                    cand = cand,
                    task = task,
                    videoId = videoId,
                    audioExt = audioExt,
                    subtitleTracks = subtitleTracks,
                    workDir = File(workDir, "cand_$idx"),
                    outputFile = outputFile,
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
            } catch (e: Exception) {
                if (e is InterruptedException || cancelFlag.get()) throw e
                lastError = e
                // Query ALL remaining Innertube clients' direct/HLS candidates BEFORE falling back to raw_adaptive or SABR
                if (idx >= candidates.size) {
                    val before = candidates.size
                    queryNextInnertube(strictAudio = false)
                    if (!wantsSpecificAudio && hlsFallbackCand != null) {
                        addCandidate(hlsFallbackCand)
                        hlsFallbackCand = null
                    }
                    if (candidates.size == before && !rawResolved) {
                        resolveRawAdaptiveCandidates()
                    }
                    if (candidates.size == before && !sabrEnqueued && deferredSabrCandidates.isNotEmpty()) {
                        sabrEnqueued = true
                        // Prefer VISIONOS / WEB / TVHTML5 SABR over ANDROID_VR / IOS (which cut off at ~60s)
                        val rankedSabr = deferredSabrCandidates.sortedBy { sc ->
                            when {
                                "VISIONOS" in sc.source -> 0
                                "WEB" in sc.source -> 1
                                "TVHTML5" in sc.source -> 2
                                "raw_adaptive" in sc.source -> 3
                                else -> 4
                            }
                        }
                        candidates += rankedSabr
                    }
                }
            }
        }

        // 3. Fallback: Invidious public instances
        val invInstances = (fetchActiveInvidiousInstances() + invidiousFallbacks).distinct()
        for (instance in invInstances.take(6)) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            try {
                val invCand = queryInvidious(instance, videoId, targetHeight, task.isAudioOnly) ?: continue
                onProgress(10f, -1L, "Downloading via Invidious mirror...")
                return@withContext executeCandidate(
                    cand = invCand,
                    task = task,
                    videoId = videoId,
                    audioExt = audioExt,
                    subtitleTracks = subtitleTracks,
                    workDir = File(workDir, "inv"),
                    outputFile = outputFile,
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
            } catch (e: Exception) {
                if (e is InterruptedException || cancelFlag.get()) throw e
                lastError = e
            }
        }

        // 4. Fallback: Cobalt API
        for (cobalt in cobaltFallbacks) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            try {
                val cobaltUrl = queryCobalt(cobalt, task.url, targetHeight.toString(), task.isAudioOnly) ?: continue
                onProgress(10f, -1L, "Downloading via Cobalt fallback...")
                val rawFile = File(workDir, "cobalt_out.${if (task.isAudioOnly) "m4a" else "mp4"}")
                hlsDashEngine.downloadDirectToFile(cobaltUrl, emptyMap(), rawFile, cancelFlag) { pct ->
                    onProgress(10f + pct * 0.85f, -1L, "Downloading ${pct.toInt()}%")
                }
                return@withContext muxer.muxVideoAndAudio(
                    videoFile = rawFile,
                    audioFile = null,
                    outputFile = outputFile,
                    audioOnly = task.isAudioOnly,
                    audioExt = audioExt,
                    cancelFlag = cancelFlag
                )
            } catch (e: Exception) {
                if (e is InterruptedException || cancelFlag.get()) throw e
                lastError = e
            }
        }

        throw lastError ?: IllegalStateException("All YouTube on-device resolvers failed for $videoId")
    }

    private fun inferSabrClientInfo(sabrUrl: String, fallbackId: Int, fallbackVer: String): YtSabrDownloader.ClientInfo {
        val cParam = runCatching { Uri.parse(sabrUrl).getQueryParameter("c") }.getOrNull()?.uppercase(Locale.US)
        return when (cParam) {
            "MWEB" -> YtSabrDownloader.ClientInfo(2, "2.20260114.08.00")
            "WEB" -> YtSabrDownloader.ClientInfo(1, "2.20260114.08.00")
            "TVHTML5" -> YtSabrDownloader.ClientInfo(7, "7.20260114.12.00")
            "VISIONOS" -> YtSabrDownloader.ClientInfo(101, "1.02")
            "IOS" -> YtSabrDownloader.ClientInfo(5, "21.02.3")
            "ANDROID_VR" -> YtSabrDownloader.ClientInfo(28, "1.65.10")
            "ANDROID" -> YtSabrDownloader.ClientInfo(3, "21.02.35")
            else -> YtSabrDownloader.ClientInfo(fallbackId, fallbackVer)
        }
    }

    private fun nextGoogleVideoMirrorUrl(urlStr: String): String? = runCatching {
        val uri = Uri.parse(urlStr)
        val fbHost = uri.getQueryParameter("fallback_host")?.takeIf { it.isNotBlank() && it != uri.host }
        if (fbHost != null) {
            return@runCatching uri.buildUpon()
                .authority(fbHost)
                .clearQuery()
                .apply {
                    for (k in uri.queryParameterNames) {
                        if (k != "fallback_host") appendQueryParameter(k, uri.getQueryParameter(k))
                    }
                }.build().toString()
        }
        val fvip = uri.getQueryParameter("fvip") ?: return null
        val mn = uri.getQueryParameter("mn")?.split(",") ?: return null
        val fbCount = uri.getQueryParameter("fallback_count")?.toIntOrNull() ?: 0
        val nextIdx = fbCount + 1
        val nextMn = mn.getOrNull(nextIdx)?.takeIf { it.isNotBlank() } ?: return null
        val host = uri.host.orEmpty()
        val suffix = host.replace(Regex("^[^.]*"), "")
        val prefix = if (host.startsWith("rr")) "rr" else "r"
        uri.buildUpon()
            .authority("$prefix$fvip---$nextMn$suffix")
            .clearQuery()
            .apply {
                for (k in uri.queryParameterNames) {
                    if (k != "fallback_count") appendQueryParameter(k, uri.getQueryParameter(k))
                }
                appendQueryParameter("fallback_count", nextIdx.toString())
            }.build().toString()
    }.getOrNull()

    private suspend fun executeCandidate(
        cand: ResolvedStreams,
        task: DownloadTask,
        videoId: String,
        audioExt: String,
        subtitleTracks: List<OnDeviceMuxer.MuxSubtitleTrack>,
        workDir: File,
        outputFile: File,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        workDir.mkdirs()
        val headers = buildMap {
            put("User-Agent", cand.userAgent)
            cand.origin?.let { put("Origin", it) }
            cand.referer?.let { put("Referer", it) }
        }
        val muteAudio = task.selectedAudios.any { it.url == "__NONE__" }

        if (task.isAudioOnly) {
            val rawAudio = File(workDir, if (cand.audioIsWebm) "yt_audio_raw.webm" else "yt_audio_raw.m4a")
            if (cand.isSabr) {
                val sabrUrl = cand.sabrUrl ?: throw IllegalStateException("Missing SABR URL")
                val sabrCfg = cand.sabrConfig ?: throw IllegalStateException("Missing SABR config")
                val pot = cand.poToken ?: ensurePoToken(videoId, task.visitorData, task.poToken) ?: jsSandbox.createColdStartToken(videoId)
                onProgress(10f, -1L, "Downloading audio via SABR/UMP...")
                YtSabrDownloader.download(
                    httpClient = client,
                    serverAbrStreamingUrl = sabrUrl,
                    videoPlaybackUstreamerConfig = sabrCfg,
                    videoId = videoId,
                    videoFormat = null,
                    audioFormat = cand.sabrAudioFormat ?: cand.sabrVideoFormat,
                    poToken = pot,
                    clientInfo = inferSabrClientInfo(sabrUrl, cand.clientIdInt, cand.clientVersion),
                    audioOnly = true,
                    headers = headers,
                    workDir = File(workDir, "sabr"),
                    videoOutFile = null,
                    audioOutFile = rawAudio,
                    cancelFlag = cancelFlag,
                    onMintPoToken = { sps ->
                        ensurePoToken(videoId, task.visitorData, null, forceFresh = (sps == 3))
                            ?: if (sps == 2) jsSandbox.createColdStartToken(videoId) else null
                    },
                    onProgress = { pct, sz -> onProgress(10f + pct * 0.80f, -1L, "Audio SABR: $sz") }
                )
            } else {
                val aTarget = cand.audioUrl ?: cand.videoUrl ?: throw IllegalStateException("No YouTube audio URL")
                downloadChunkedDirect(aTarget, headers, rawAudio, cancelFlag) { pct, eta, line ->
                    onProgress(10f + pct * 0.80f, eta, "Audio: $line")
                }
            }
            onProgress(93f, 0L, "Converting audio...")
            val finalAudioOut = if (cand.audioIsWebm && audioExt == "webm") {
                File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.webm")
            } else {
                outputFile
            }
            return muxer.muxVideoAndAudio(rawAudio, null, finalAudioOut, audioOnly = true, audioExt = audioExt, cancelFlag = cancelFlag)
        }

        val rawVideo = File(workDir, if (cand.isWebm) "yt_video.webm" else "yt_video.mp4")
        val rawPrimaryAudio = if (!cand.isCombined && !muteAudio && (cand.audioUrl != null || cand.isSabr)) {
            File(workDir, if (cand.audioIsWebm) "yt_audio_0.webm" else "yt_audio_0.m4a")
        } else null

        if (cand.isSabr) {
            val sabrUrl = cand.sabrUrl ?: throw IllegalStateException("Missing SABR URL")
            val sabrCfg = cand.sabrConfig ?: throw IllegalStateException("Missing SABR config")
            val pot = cand.poToken ?: ensurePoToken(videoId, task.visitorData, task.poToken) ?: jsSandbox.createColdStartToken(videoId)
            onProgress(10f, -1L, "Downloading via SABR/UMP...")
            YtSabrDownloader.download(
                httpClient = client,
                serverAbrStreamingUrl = sabrUrl,
                videoPlaybackUstreamerConfig = sabrCfg,
                videoId = videoId,
                videoFormat = cand.sabrVideoFormat,
                audioFormat = if (muteAudio) null else cand.sabrAudioFormat,
                poToken = pot,
                clientInfo = YtSabrDownloader.ClientInfo(cand.clientIdInt, cand.clientVersion),
                audioOnly = false,
                headers = headers,
                workDir = File(workDir, "sabr"),
                videoOutFile = rawVideo,
                audioOutFile = rawPrimaryAudio,
                cancelFlag = cancelFlag,
                onMintPoToken = { sps ->
                    ensurePoToken(videoId, task.visitorData, null, forceFresh = (sps == 3))
                        ?: if (sps == 2) jsSandbox.createColdStartToken(videoId) else null
                },
                onProgress = { pct, sz -> onProgress(10f + pct * 0.72f, -1L, "SABR: $sz") }
            )
        } else {
            val vUrl = cand.videoUrl ?: throw IllegalStateException("Missing YouTube video URL")
            downloadChunkedDirect(vUrl, headers, rawVideo, cancelFlag) { pct, eta, line ->
                val span = if (rawPrimaryAudio != null) 0.58f else 0.85f
                onProgress(8f + pct * span, eta, "Video: $line")
            }
            if (rawPrimaryAudio != null && !cand.audioUrl.isNullOrBlank()) {
                downloadChunkedDirect(cand.audioUrl, headers, rawPrimaryAudio, cancelFlag) { pct, eta, line ->
                    onProgress(68f + pct * 0.20f, eta, "Audio: $line")
                }
            }
        }

        // Download any extra dubbed audio tracks requested for MKV multi-audio muxing
        val allAudioTracks = mutableListOf<OnDeviceMuxer.MuxAudioTrack>()
        if (rawPrimaryAudio != null && rawPrimaryAudio.exists()) {
            val primaryOpt = task.selectedAudios.firstOrNull()
            allAudioTracks += OnDeviceMuxer.MuxAudioTrack(
                file = rawPrimaryAudio,
                language = primaryOpt?.language ?: "und",
                title = primaryOpt?.label ?: "Audio 1"
            )
        }
        val extraAudioOpts = if (task.selectedAudios.size > 1 && cand.audioTracks.size > 1 && !muteAudio) {
            task.selectedAudios.drop(1)
        } else emptyList()

        for ((extraIdx, opt) in extraAudioOpts.withIndex()) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            val match = cand.audioTracks.firstOrNull { tr ->
                (!opt.id.startsWith("yt_aud_") && tr.id == opt.id) ||
                    (!opt.language.isNullOrBlank() && tr.language?.substringBefore('-') == opt.language.substringBefore('-')) ||
                    tr.label.equals(opt.label, ignoreCase = true)
            } ?: continue
            if (match.url.isBlank() || match.url == cand.audioUrl) continue
            val extraFile = File(workDir, "yt_audio_${extraIdx + 1}.m4a")
            runCatching {
                onProgress(86f, -1L, "Audio (${opt.label})...")
                downloadChunkedDirect(match.url, headers, extraFile, cancelFlag) { _, _, _ -> }
                if (extraFile.exists() && extraFile.length() > 512L) {
                    allAudioTracks += OnDeviceMuxer.MuxAudioTrack(
                        file = extraFile,
                        language = opt.language ?: match.language ?: "und",
                        title = opt.label
                    )
                }
            }
        }

        val needsMkv = task.embedMkv ||
            allAudioTracks.size > 1 ||
            subtitleTracks.isNotEmpty() ||
            cand.isWebm ||
            cand.audioIsWebm ||
            outputFile.extension.equals("mkv", ignoreCase = true)

        if (needsMkv) {
            val mkvOut = if (outputFile.extension.equals("mkv", ignoreCase = true)) {
                outputFile
            } else {
                File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.mkv")
            }
            onProgress(93f, 0L, "Muxing MKV on-device...")
            return muxer.muxMkv(rawVideo, allAudioTracks, subtitleTracks, mkvOut, cancelFlag)
        }

        onProgress(94f, 0L, "Muxing MP4 on-device...")
        return muxer.muxVideoAndAudio(rawVideo, rawPrimaryAudio, outputFile, cancelFlag = cancelFlag)
    }

    private fun pickBestFromFormats(
        source: String,
        adaptiveFormats: List<RawYtFormat>,
        combinedFormats: List<RawYtFormat>,
        rawAdaptive: List<RawYtFormat>,
        targetHeight: Int,
        audioOnly: Boolean,
        preferOpusAudio: Boolean,
        targetAudioLang: String?,
        targetAudioId: String?,
        targetAudioName: String?,
        strictAudio: Boolean,
        cfg: InnertubeClientConfig,
        sabrUrl: String?,
        sabrConfig: String?,
        poToken: String?,
        captions: List<SubtitleOption>
    ): List<ResolvedStreams> {
        val out = mutableListOf<ResolvedStreams>()
        val directVideos = adaptiveFormats.filter { it.url.isNotBlank() && it.mimeType.startsWith("video/") && ("mp4" in it.mimeType || "webm" in it.mimeType) }
        val directAudios = adaptiveFormats.filter { it.url.isNotBlank() && it.mimeType.startsWith("audio/") }
        val audioTrackOptions = buildYouTubeAudioRenditions(adaptiveFormats)

        val mp4AudPool = directAudios.filter { "mp4" in it.mimeType.lowercase(Locale.US) || "aac" in it.mimeType.lowercase(Locale.US) }
            .sortedByDescending { it.bitrate }
        val webmAudPool = directAudios.filter { "webm" in it.mimeType.lowercase(Locale.US) || "opus" in it.mimeType.lowercase(Locale.US) }
            .sortedByDescending { it.bitrate }
        val mp4Aud = selectAudioFormat(mp4AudPool, targetAudioLang, targetAudioId, targetAudioName, strictAudio)
        val webmAud = selectAudioFormat(webmAudPool, targetAudioLang, targetAudioId, targetAudioName, strictAudio)
        val anyAud = if (preferOpusAudio) (webmAud ?: mp4Aud) else (mp4Aud ?: webmAud)

        if (audioOnly) {
            if (anyAud != null) {
                val isWebmA = "webm" in anyAud.mimeType.lowercase(Locale.US) || "opus" in anyAud.mimeType.lowercase(Locale.US)
                out += ResolvedStreams(
                    source = source,
                    videoUrl = anyAud.url,
                    audioUrl = anyAud.url,
                    isCombined = true,
                    hlsManifestUrl = null,
                    userAgent = cfg.userAgent,
                    origin = cfg.origin,
                    referer = cfg.referer,
                    audioIsWebm = isWebmA,
                    audioTracks = audioTrackOptions,
                    captions = captions
                )
            }
            if (sabrUrl != null && sabrConfig != null && rawAdaptive.isNotEmpty()) {
                val rawAudPool = rawAdaptive.filter { it.mimeType.startsWith("audio/") }.sortedByDescending { it.bitrate }
                val sabrA = selectAudioFormat(rawAudPool, targetAudioLang, targetAudioId, targetAudioName, false)
                if (sabrA != null) {
                    out += ResolvedStreams(
                        source = "sabr:$source",
                        videoUrl = null,
                        audioUrl = null,
                        isCombined = false,
                        hlsManifestUrl = null,
                        userAgent = cfg.userAgent,
                        origin = cfg.origin,
                        referer = cfg.referer,
                        audioIsWebm = "webm" in sabrA.mimeType.lowercase(Locale.US),
                        isSabr = true,
                        sabrAudioFormat = sabrA,
                        sabrUrl = sabrUrl,
                        sabrConfig = sabrConfig,
                        poToken = poToken,
                        clientIdInt = cfg.clientId.toIntOrNull() ?: 1,
                        clientVersion = cfg.clientVersion,
                        captions = captions
                    )
                }
            }
            return out
        }

        val sortedVideos = directVideos.sortedWith(
            compareByDescending<RawYtFormat> { it.height }
                .thenByDescending { (if ("video/mp4" in it.mimeType) 2000 else 0) + (if ("avc1" in it.mimeType) 500 else 0) }
                .thenByDescending { it.bitrate }
        )
        val mp4Videos = sortedVideos.filter { "video/mp4" in it.mimeType.lowercase(Locale.US) }
        val webmVideos = sortedVideos.filter { "video/webm" in it.mimeType.lowercase(Locale.US) }

        val bestMp4 = mp4Videos.firstOrNull { it.height in 1..targetHeight } ?: mp4Videos.firstOrNull()
        val bestWebm = webmVideos.firstOrNull { it.height in 1..targetHeight } ?: webmVideos.firstOrNull()

        val webmUnlocksHigherHd = targetHeight >= 1440 && bestWebm != null && (webmAud ?: mp4Aud) != null &&
            (bestMp4 == null || (bestWebm.height > bestMp4.height && bestWebm.height <= targetHeight))

        if (webmUnlocksHigherHd && bestWebm != null) {
            val pickedA = (if (preferOpusAudio) webmAud else null) ?: webmAud ?: mp4Aud
            if (pickedA != null) {
                out += ResolvedStreams(
                    source = "$source:webm",
                    videoUrl = bestWebm.url,
                    audioUrl = pickedA.url,
                    isCombined = false,
                    hlsManifestUrl = null,
                    userAgent = cfg.userAgent,
                    origin = cfg.origin,
                    referer = cfg.referer,
                    isWebm = true,
                    audioIsWebm = "webm" in pickedA.mimeType.lowercase(Locale.US),
                    audioTracks = audioTrackOptions,
                    captions = captions
                )
            }
        }

        if (bestMp4 != null && anyAud != null) {
            out += ResolvedStreams(
                source = source,
                videoUrl = bestMp4.url,
                audioUrl = anyAud.url,
                isCombined = false,
                hlsManifestUrl = null,
                userAgent = cfg.userAgent,
                origin = cfg.origin,
                referer = cfg.referer,
                isWebm = false,
                audioIsWebm = "webm" in anyAud.mimeType.lowercase(Locale.US),
                audioTracks = audioTrackOptions,
                captions = captions
            )
        }

        if (!webmUnlocksHigherHd && bestWebm != null && (webmAud ?: mp4Aud) != null) {
            val pickedA = webmAud ?: mp4Aud!!
            out += ResolvedStreams(
                source = "$source:webm",
                videoUrl = bestWebm.url,
                audioUrl = pickedA.url,
                isCombined = false,
                hlsManifestUrl = null,
                userAgent = cfg.userAgent,
                origin = cfg.origin,
                referer = cfg.referer,
                isWebm = true,
                audioIsWebm = "webm" in pickedA.mimeType.lowercase(Locale.US),
                audioTracks = audioTrackOptions,
                captions = captions
            )
        }

        if (combinedFormats.isNotEmpty() && !strictAudio) {
            val prog = combinedFormats.filter { it.url.isNotBlank() && it.mimeType.startsWith("video/") }
            val bestComb = prog.sortedByDescending { it.height }.firstOrNull { it.height in 1..targetHeight } ?: prog.firstOrNull()
            if (bestComb != null) {
                out += ResolvedStreams(
                    source = "$source:combined",
                    videoUrl = bestComb.url,
                    audioUrl = null,
                    isCombined = true,
                    hlsManifestUrl = null,
                    userAgent = cfg.userAgent,
                    origin = cfg.origin,
                    referer = cfg.referer,
                    audioTracks = audioTrackOptions,
                    captions = captions
                )
            }
        }

        if (sabrUrl != null && sabrConfig != null && rawAdaptive.isNotEmpty()) {
            val rawV = rawAdaptive.filter { it.mimeType.startsWith("video/") && ("mp4" in it.mimeType || "webm" in it.mimeType) }
                .sortedWith(compareByDescending<RawYtFormat> { it.height }.thenByDescending { if ("video/mp4" in it.mimeType) 1 else 0 }.thenByDescending { it.bitrate })
            val rawA = rawAdaptive.filter { it.mimeType.startsWith("audio/") }.sortedByDescending { it.bitrate }
            val sv = rawV.firstOrNull { it.height in 1..targetHeight } ?: rawV.firstOrNull()
            val sa = selectAudioFormat(rawA, targetAudioLang, targetAudioId, targetAudioName, false)
            if (sv != null && sa != null) {
                out += ResolvedStreams(
                    source = "sabr:$source",
                    videoUrl = null,
                    audioUrl = null,
                    isCombined = false,
                    hlsManifestUrl = null,
                    userAgent = cfg.userAgent,
                    origin = cfg.origin,
                    referer = cfg.referer,
                    isWebm = "webm" in sv.mimeType.lowercase(Locale.US),
                    audioIsWebm = "webm" in sa.mimeType.lowercase(Locale.US),
                    isSabr = true,
                    sabrVideoFormat = sv,
                    sabrAudioFormat = sa,
                    sabrUrl = sabrUrl,
                    sabrConfig = sabrConfig,
                    poToken = poToken,
                    clientIdInt = cfg.clientId.toIntOrNull() ?: 1,
                    clientVersion = cfg.clientVersion,
                    captions = captions
                )
            }
        }
        return out
    }

    private fun downloadChunkedDirect(
        downloadUrl: String,
        headers: Map<String, String>,
        destFile: File,
        cancelFlag: AtomicBoolean,
        onProgress: (pct: Float, etaSec: Long, line: String) -> Unit
    ) {
        val chunkSize = 4L * 1024L * 1024L
        var currentUrl = downloadUrl
        var offset = 0L
        var totalBytes = 0L
        var redirectHops = 0
        val startMs = System.currentTimeMillis()

        FileOutputStream(destFile).use { out ->
            while (true) {
                if (cancelFlag.get()) throw InterruptedException("Cancelled")
                val end = if (totalBytes > 0L) minOf(offset + chunkSize - 1L, totalBytes - 1L) else (offset + chunkSize - 1L)
                val rangeHeader = "bytes=$offset-$end"
                var chunkBytes: ByteArray? = null
                var status = 206
                var contentRange = ""
                var lastErr: Exception? = null
                var redirectedUrl: String? = null
                var rotatedMirror = false

                for (attempt in 0 until 4) {
                    if (cancelFlag.get()) throw InterruptedException("Cancelled")
                    try {
                        val reqBuilder = Request.Builder().url(currentUrl).header("Range", rangeHeader)
                        headers.forEach { (k, v) -> if (v.isNotBlank()) reqBuilder.header(k, v) }
                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            if (!resp.isSuccessful) throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                            status = resp.code
                            val cType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                            contentRange = resp.header("Content-Range").orEmpty()
                            if ("application/vnd.yt-ump" in cType) throw IllegalStateException("Received UMP stream")
                            val cLen = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                            val bytes = resp.body?.bytes() ?: ByteArray(0)
                            if (cLen in 1..4095 && ("text/" in cType || "alr=yes" in currentUrl)) {
                                val txt = bytes.toString(Charsets.UTF_8).trim()
                                if (txt.startsWith("https://") && "googlevideo.com/" in txt) {
                                    redirectedUrl = txt
                                    return@use
                                }
                            }
                            chunkBytes = bytes
                        }
                        if (redirectedUrl != null) break
                        lastErr = null
                        break
                    } catch (e: HttpStatusException) {
                        lastErr = e
                        if (offset == 0L && e.code == 403 && !rotatedMirror) {
                            rotatedMirror = true
                            val mirror = nextGoogleVideoMirrorUrl(currentUrl)
                            if (mirror != null) {
                                currentUrl = mirror
                                continue
                            }
                            break
                        }
                        if (offset > 0L && (e.code == 403 || e.code == 503)) {
                            nextGoogleVideoMirrorUrl(currentUrl)?.let { currentUrl = it }
                        }
                        if (e.code == 403 && rotatedMirror && offset == 0L) break
                        Thread.sleep(if (e.code == 403 || e.code == 429) 450L * (attempt + 1) else 250L * (attempt + 1))
                    } catch (e: Exception) {
                        lastErr = e
                        if ("UMP" in (e.message ?: "")) throw e
                        nextGoogleVideoMirrorUrl(currentUrl)?.let { currentUrl = it }
                        Thread.sleep(250L * (attempt + 1))
                    }
                }

                if (redirectedUrl != null && redirectHops < 6) {
                    redirectHops++
                    currentUrl = redirectedUrl!!
                    continue
                }

                val buf = chunkBytes ?: throw (lastErr ?: IllegalStateException("Empty chunk"))
                if (buf.isEmpty()) break
                out.write(buf)
                offset += buf.size

                val crMatch = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE).find(contentRange)
                if (crMatch != null) totalBytes = crMatch.groupValues[1].toLongOrNull() ?: totalBytes
                else if (status == 200) totalBytes = buf.size.toLong()

                val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.1)
                val speed = offset / elapsedSec
                val pct = if (totalBytes > 0) (offset * 100f / totalBytes).coerceIn(0f, 100f) else 0f
                val eta = if (totalBytes > 0 && speed > 0) ((totalBytes - offset) / speed).toLong() else -1L
                val speedLabel = String.format(Locale.US, "%.1f MB/s", speed / (1024.0 * 1024.0))
                val sizeLabel = String.format(Locale.US, "%.1f MB", offset / (1024.0 * 1024.0))
                onProgress(pct, eta, "$sizeLabel • $speedLabel")

                if (status == 200 || (totalBytes > 0L && offset >= totalBytes) || (totalBytes <= 0L && buf.size < chunkSize)) break
            }
            if (totalBytes > 0L && offset < totalBytes) {
                throw IllegalStateException("Incomplete YouTube transfer ($offset / $totalBytes bytes)")
            }
            out.flush()
        }
    }

    private suspend fun getInnertubeStreams(
        videoId: String,
        skipClients: Set<String> = emptySet(),
        hintVisitorData: String? = null,
        hintPoToken: String? = null,
        hintJsUrl: String? = null,
        targetAudioLang: String? = null,
        targetAudioId: String? = null,
        targetAudioName: String? = null
    ): InnertubeResult? {
        val visitorData = getVisitorData(videoId, hintVisitorData)
        val now = System.currentTimeMillis()
        var activePoToken = hintPoToken?.takeIf { it.length >= 24 }?.also {
            cachedPoToken = it; poTokenFetchedAt = now; poTokenBinding = videoId
        } ?: cachedPoToken?.takeIf {
            (now - poTokenFetchedAt) < 15 * 60 * 1000L && (poTokenBinding == null || poTokenBinding == videoId)
        }
        val effectiveAudioName = if (isGenericAudioLabel(targetAudioName)) null else targetAudioName
        val wantsSpecificAudio = targetAudioLang != null || targetAudioId != null || effectiveAudioName != null

        var bestEffort: InnertubeResult? = null
        var bestSabr: InnertubeResult? = null
        var resolvedJsUrl: String? = hintJsUrl

        for (cfg in orderedClients(activePoToken != null)) {
            if (cfg.clientName in skipClients) continue
            if (cfg.requiresVisitorData && visitorData.isNullOrBlank()) continue

            if (cfg.clientName == "WEB" && activePoToken == null) {
                activePoToken = ensurePoToken(videoId, visitorData, hintPoToken)
            }
            var sts: Int? = null
            if (cfg.useCookies) {
                resolvedJsUrl = resolvedJsUrl ?: getWatchJsUrl(videoId, hintJsUrl)
                if (resolvedJsUrl != null && jsSandbox.getCachedSts(resolvedJsUrl) == null) {
                    runCatching { ensurePlayerLoaded(resolvedJsUrl!!) }
                }
                sts = resolvedJsUrl?.let { jsSandbox.getCachedSts(it) }
            }

            val json = queryInnertubePlayer(videoId, cfg, visitorData, activePoToken, sts) ?: continue
            val streamingData = json.optJSONObject("streamingData") ?: continue
            val rawAdaptive = parseRawFormatList(streamingData.optJSONArray("adaptiveFormats"))
            var adaptive = rawAdaptive
            var combined = parseRawFormatList(streamingData.optJSONArray("formats"))
            val allRaw = rawAdaptive + combined
            if (allRaw.isEmpty() && streamingData.optString("hlsManifestUrl").isBlank()) continue

            val hasCipher = allRaw.any { it.signatureCipher.isNotBlank() }
            val needsNSolve = allRaw.any { it.url.isNotBlank() && "[?&]n=".toRegex().containsMatchIn(it.url) && (cfg.clientName == "WEB" || cfg.clientName == "TVHTML5") }
            if (hasCipher || needsNSolve) {
                resolvedJsUrl = resolvedJsUrl ?: getWatchJsUrl(videoId, hintJsUrl)
                adaptive = resolveFormatsWithSolver(adaptive, resolvedJsUrl, activePoToken)
                combined = resolveFormatsWithSolver(combined, resolvedJsUrl, activePoToken)
            }

            val sabrUrl = streamingData.optString("serverAbrStreamingUrl").takeIf { it.isNotBlank() }
            val sabrConfig = json.optJSONObject("playerConfig")
                ?.optJSONObject("mediaCommonConfig")
                ?.optJSONObject("mediaUstreamerRequestConfig")
                ?.optString("videoPlaybackUstreamerConfig")
                ?.takeIf { it.isNotBlank() }

            val usableCount = (adaptive + combined).count { it.url.isNotBlank() }
            val res = InnertubeResult(
                client = cfg,
                playerResponse = json,
                adaptiveFormats = adaptive,
                formats = combined,
                rawAdaptiveFormats = rawAdaptive,
                jsUrl = resolvedJsUrl,
                poToken = activePoToken,
                serverAbrStreamingUrl = sabrUrl,
                videoPlaybackUstreamerConfig = sabrConfig,
                isSabrOnly = usableCount == 0 && sabrUrl != null && sabrConfig != null
            )

            if (usableCount == 0 && streamingData.optString("hlsManifestUrl").isBlank()) {
                if (res.isSabrOnly && bestSabr == null) bestSabr = res
                continue
            }

            if (wantsSpecificAudio) {
                val hasReq = adaptive.any { it.mimeType.startsWith("audio/") && it.url.isNotBlank() && matchesAudioTrack(it, targetAudioLang, targetAudioId, effectiveAudioName) }
                if (!hasReq) {
                    if (bestEffort == null) bestEffort = res
                    continue
                }
            }
            return res
        }
        return bestEffort ?: bestSabr
    }

    private suspend fun ensurePoToken(
        videoId: String,
        hintVisitorData: String? = null,
        hintPoToken: String? = null,
        forceFresh: Boolean = false
    ): String? {
        val now = System.currentTimeMillis()
        if (!forceFresh && !hintPoToken.isNullOrBlank() && hintPoToken.length >= 24) {
            cachedPoToken = hintPoToken; poTokenFetchedAt = now; poTokenBinding = videoId
            return hintPoToken
        }
        if (!forceFresh && !cachedPoToken.isNullOrBlank() && (now - poTokenFetchedAt) < 15 * 60 * 1000L &&
            (poTokenBinding == null || poTokenBinding == videoId)
        ) {
            return cachedPoToken
        }
        return mintPoToken(videoId, hintVisitorData, forceFresh)
    }

    private suspend fun mintPoToken(
        videoId: String,
        hintVisitorData: String? = null,
        forceFresh: Boolean = false
    ): String? = poMintMutex.withLock {
        val now = System.currentTimeMillis()
        if (!forceFresh && !cachedPoToken.isNullOrBlank() && (now - poTokenFetchedAt) < 15 * 60 * 1000L &&
            (poTokenBinding == null || poTokenBinding == videoId)
        ) {
            return@withLock cachedPoToken
        }
        if (!forceFresh && bgMinterSessionId != null && bgIntegrityToken != null && now < bgExpiresAt) {
            val fast = jsSandbox.runBotguardMinter(bgMinterSessionId!!, bgIntegrityToken!!, videoId)
            if (!fast.isNullOrBlank()) {
                cachedPoToken = fast; poTokenFetchedAt = System.currentTimeMillis(); poTokenBinding = videoId
                return@withLock fast
            }
        }
        return@withLock runCatching {
            val visitorData = getVisitorData(videoId, hintVisitorData)
            val auth = getYtAuthHeaders()
            val attBody = JSONObject().apply {
                put("context", JSONObject().put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20260114.08.00")
                    put("hl", "en")
                    put("gl", "US")
                    visitorData?.let { put("visitorData", it) }
                }))
                put("engagementType", "ENGAGEMENT_TYPE_UNBOUND")
            }
            val attReq = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/att/get?prettyPrint=false")
                .post(attBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Content-Type", "application/json")
                .header("X-Origin", "https://www.youtube.com")
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .apply {
                    visitorData?.let { header("X-Goog-Visitor-Id", it) }
                    if (auth.hasCookies && auth.cookieHeader != null) header("Cookie", auth.cookieHeader)
                    auth.authorization?.let { header("Authorization", it); header("X-Goog-AuthUser", "0") }
                }
                .build()
            val attJson = client.newCall(attReq).execute().use { r ->
                if (!r.isSuccessful) return@withLock null
                JSONObject(r.body?.string().orEmpty())
            }
            val ch = attJson.optJSONObject("bgChallenge") ?: return@withLock null
            val program = ch.optString("program").takeIf { it.isNotBlank() } ?: return@withLock null
            val globalName = ch.optString("globalName").takeIf { it.isNotBlank() } ?: return@withLock null
            var bgCode = ch.optJSONObject("interpreterJavascript")
                ?.optString("privateDoNotAccessOrElseSafeScriptWrappedValue")
                ?.takeIf { it.isNotBlank() }
            if (bgCode == null) {
                val rawUrl = ch.optJSONObject("interpreterUrl")
                    ?.optString("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue")
                    ?.takeIf { it.isNotBlank() }
                    ?: ch.optString("interpreterUrl").takeIf { it.isNotBlank() }
                    ?: return@withLock null
                val fullUrl = when {
                    rawUrl.startsWith("//") -> "https:$rawUrl"
                    rawUrl.startsWith("/") -> "https://www.youtube.com$rawUrl"
                    else -> rawUrl
                }
                bgCode = client.newCall(Request.Builder().url(fullUrl).build()).execute().use { r ->
                    if (!r.isSuccessful) null else r.body?.string()
                }
            }
            if (bgCode.isNullOrBlank()) return@withLock null
            val snap = jsSandbox.mintBotguardPot(bgCode, program, globalName)
            if (!snap.ok || snap.bgResponse.isNullOrBlank()) return@withLock null

            val requestKey = ch.optString("requestKey").ifBlank { "O43z0dpjhgX20SCx4KAo" }
            val apiKey = ch.optString("bgApiKey").ifBlank { "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw" }
            val rpcBody = JSONArray().put(requestKey).put(snap.bgResponse).toString()
            val rpcReq = Request.Builder()
                .url("https://jnn-pa.googleapis.com/\$rpc/google.internal.waa.v1.Waa/GenerateIT")
                .post(rpcBody.toRequestBody("application/json+protobuf".toMediaType()))
                .header("Content-Type", "application/json+protobuf")
                .header("X-Goog-Api-Key", apiKey)
                .header("X-User-Agent", "grpc-web-javascript/0.1")
                .build()
            val genText = client.newCall(rpcReq).execute().use { r ->
                if (!r.isSuccessful) return@withLock null
                r.body?.string().orEmpty().replace(Regex("""^\)\]\}'\s*"""), "").trim()
            }
            val arr = JSONArray(genText)
            val s0 = arr.optString(0).takeIf { it.isNotBlank() && it != "null" }
            val ttl = arr.optLong(1, 43200L)
            val refresh = arr.opt(2) != null && !arr.isNull(2)
            val s3 = arr.optString(3).takeIf { it.isNotBlank() && it != "null" }

            var poToken: String? = null
            if (s3 != null && s3.length >= 24) {
                poToken = s3
            } else if (s0 != null && s0.length >= 24 && !refresh) {
                poToken = s0.replace('+', '-').replace('/', '_').trimEnd('=')
            } else if (s0 != null && snap.mintSessionId != null) {
                bgMinterSessionId = snap.mintSessionId
                bgIntegrityToken = s0
                bgExpiresAt = System.currentTimeMillis() + maxOf(60_000L, (ttl - 60L) * 1000L)
                poToken = jsSandbox.runBotguardMinter(snap.mintSessionId, s0, videoId.ifBlank { visitorData.orEmpty() })
            }
            if (!poToken.isNullOrBlank()) {
                cachedPoToken = poToken; poTokenFetchedAt = System.currentTimeMillis(); poTokenBinding = videoId
            }
            poToken
        }.getOrNull()
    }

    private suspend fun getWatchJsUrl(videoId: String, hintJsUrl: String?): String? {
        if (!hintJsUrl.isNullOrBlank()) {
            val norm = normalizeYtAssetUrl(hintJsUrl)
            cachedJsUrl = norm; jsUrlFetchedAt = System.currentTimeMillis()
            return norm
        }
        val now = System.currentTimeMillis()
        cachedJsUrl?.let { if (now - jsUrlFetchedAt < 15 * 60 * 1000L) return it }
        for (u in listOf("https://www.youtube.com/watch?v=$videoId", "https://www.youtube.com/embed/$videoId")) {
            runCatching {
                val req = Request.Builder().url(u).header("User-Agent", webClient.userAgent).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val html = resp.body?.string().orEmpty()
                    val m = Regex(""""jsUrl"\s*:\s*"([^"]+)"""").find(html)
                        ?: Regex(""""PLAYER_JS_URL"\s*:\s*"([^"]+)"""").find(html)
                    val found = m?.groupValues?.getOrNull(1)
                    if (!found.isNullOrBlank()) {
                        val norm = normalizeYtAssetUrl(found)
                        cachedJsUrl = norm; jsUrlFetchedAt = System.currentTimeMillis()
                        return norm
                    }
                }
            }
        }
        return null
    }

    private suspend fun ensurePlayerLoaded(jsUrl: String): Boolean {
        val norm = normalizeYtAssetUrl(jsUrl)
        val jsCode = runCatching {
            client.newCall(Request.Builder().url(norm).build()).execute().use { r ->
                if (r.isSuccessful) r.body?.string() else null
            }
        }.getOrNull() ?: return false
        return jsSandbox.loadPlayer(norm, jsCode).ok
    }

    private suspend fun resolveFormatsWithSolver(
        formats: List<RawYtFormat>,
        jsUrl: String?,
        poToken: String?
    ): List<RawYtFormat> {
        if (formats.isEmpty()) return emptyList()
        data class ParsedEntry(val f: RawYtFormat, val idx: Int, val baseUrl: String?, val s: String?, val sp: String)
        val entries = formats.mapIndexed { idx, f ->
            if (f.url.isNotBlank() && f.signatureCipher.isBlank()) {
                ParsedEntry(f, idx, f.url, null, "sig")
            } else if (f.signatureCipher.isNotBlank()) {
                val p = parseCipher(f.signatureCipher)
                ParsedEntry(f, idx, p.first, p.second, p.third)
            } else {
                ParsedEntry(f, idx, null, null, "sig")
            }
        }

        val batchItems = ArrayList<YtJsSandbox.CipherItem>()
        for (e in entries) {
            val bUrl = e.baseUrl ?: continue
            val nVal = runCatching { Uri.parse(bUrl).getQueryParameter("n") }.getOrNull()
            if (!e.s.isNullOrBlank() || !nVal.isNullOrBlank()) {
                batchItems += YtJsSandbox.CipherItem(e.idx, e.s, nVal)
            }
        }

        val solved = if (batchItems.isNotEmpty() && !jsUrl.isNullOrBlank()) {
            val norm = normalizeYtAssetUrl(jsUrl)
            if (ensurePlayerLoaded(norm)) jsSandbox.decipherBatch(norm, batchItems) else emptyMap()
        } else emptyMap()

        return entries.map { e ->
            val bUrl = e.baseUrl ?: return@map e.f.copy(url = "")
            val res = solved[e.idx]
            if (!e.s.isNullOrBlank() && res?.sig.isNullOrBlank()) {
                return@map e.f.copy(url = "")
            }
            val updatedUrl = runCatching {
                val u = Uri.parse(bUrl)
                val replacedN = res?.n
                val replacedSig = res?.sig
                val b = u.buildUpon().clearQuery()
                val seenParams = HashSet<String>()
                for (name in u.queryParameterNames) {
                    when {
                        name == "n" && replacedN != null -> { b.appendQueryParameter("n", replacedN); seenParams.add("n") }
                        name == e.sp && replacedSig != null -> { b.appendQueryParameter(e.sp, replacedSig); seenParams.add(e.sp) }
                        else -> { b.appendQueryParameter(name, u.getQueryParameter(name)); seenParams.add(name) }
                    }
                }
                if (replacedSig != null && e.sp !in seenParams) b.appendQueryParameter(e.sp, replacedSig)
                if (replacedSig != null && "ratebypass" !in seenParams) b.appendQueryParameter("ratebypass", "yes")
                val cClient = u.getQueryParameter("c")
                if (!poToken.isNullOrBlank() && (cClient == null || cClient == "WEB" || cClient == "MWEB") && "pot" !in seenParams) {
                    b.appendQueryParameter("pot", poToken)
                }
                b.build().toString()
            }.getOrDefault(if (e.s.isNullOrBlank()) bUrl else "")
            e.f.copy(url = updatedUrl, signatureCipher = "")
        }
    }

    private fun parseCipher(cipherStr: String): Triple<String?, String?, String> {
        var url: String? = null
        var s: String? = null
        var sp = "sig"
        for (part in cipherStr.split('&')) {
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = runCatching { URLDecoder.decode(part.substring(0, eq), "UTF-8") }.getOrDefault(part.substring(0, eq))
                val v = runCatching { URLDecoder.decode(part.substring(eq + 1), "UTF-8") }.getOrDefault(part.substring(eq + 1))
                when (k) {
                    "url" -> url = v
                    "s" -> s = v
                    "sp" -> if (v.isNotBlank()) sp = v
                }
            }
        }
        return Triple(url, s, sp)
    }

    private fun normalizeYtAssetUrl(raw: String): String = when {
        raw.startsWith("//") -> "https:$raw"
        raw.startsWith("/") -> "https://www.youtube.com$raw"
        else -> raw
    }

    private fun getYtAuthHeaders(): YtAuthHeaders {
        val cookies = runCatching { CookieManager.getInstance().getCookie("https://www.youtube.com") }.getOrNull().orEmpty()
        if (cookies.isBlank()) return YtAuthHeaders(false, null, null)
        val sapisid = Regex("""(?:^|;\s*)(?:__Secure-3PAPISID|SAPISID)=([^;]+)""").find(cookies)?.groupValues?.getOrNull(1)
        val auth = if (!sapisid.isNullOrBlank()) {
            val ts = System.currentTimeMillis() / 1000L
            val input = "$ts $sapisid https://www.youtube.com"
            val sha1 = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            "SAPISIDHASH ${ts}_$sha1"
        } else null
        return YtAuthHeaders(true, cookies, auth)
    }

    private fun getVisitorData(videoId: String, hint: String?): String? {
        val now = System.currentTimeMillis()
        cachedVisitorData?.let { if (now - visitorDataFetchedAt < 15 * 60 * 1000L) return it }
        if (!hint.isNullOrBlank()) {
            cachedVisitorData = hint; visitorDataFetchedAt = now; return hint
        }
        // Fast Innertube visitor_id endpoint (~150ms, immune to HTML consent pages) so VISIONOS is never skipped
        runCatching {
            val payload = JSONObject().put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", webClient.clientVersion)
                        .put("hl", "en")
                        .put("gl", "US")
                )
            )
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Content-Type", "application/json")
                .header("User-Agent", webClient.userAgent)
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val vData = JSONObject(resp.body?.string().orEmpty())
                        .optJSONObject("responseContext")
                        ?.optString("visitorData")
                        ?.takeIf { it.isNotBlank() }
                    if (vData != null) {
                        cachedVisitorData = vData; visitorDataFetchedAt = now; return vData
                    }
                }
            }
        }
        for (u in listOf("https://www.youtube.com/watch?v=$videoId", "https://www.youtube.com/embed/$videoId")) {
            runCatching {
                val req = Request.Builder().url(u).header("User-Agent", baseMobileClients[0].userAgent).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val html = resp.body?.string().orEmpty()
                    val vData = Regex(""""visitorData"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
                    if (!vData.isNullOrBlank()) {
                        cachedVisitorData = vData; visitorDataFetchedAt = now; return vData
                    }
                }
            }
        }
        return null
    }

    private fun queryInnertubePlayer(
        videoId: String,
        cfg: InnertubeClientConfig,
        visitorData: String?,
        poToken: String?,
        sts: Int?
    ): JSONObject? {
        return try {
            val clientObj = JSONObject().apply {
                put("clientName", cfg.clientName)
                put("clientVersion", cfg.clientVersion)
                put("hl", "en")
                put("gl", "US")
                cfg.deviceMake?.let { put("deviceMake", it) }
                cfg.deviceModel?.let { put("deviceModel", it) }
                cfg.androidSdkVersion?.let { put("androidSdkVersion", it) }
                cfg.osName?.let { put("osName", it) }
                cfg.osVersion?.let { put("osVersion", it) }
                put("userAgent", cfg.userAgent)
                visitorData?.let { put("visitorData", it) }
            }
            val bodyJson = JSONObject().apply {
                put("videoId", videoId)
                put("context", JSONObject().put("client", clientObj))
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                if (cfg.clientName == "WEB" && !poToken.isNullOrBlank()) {
                    put("serviceIntegrityDimensions", JSONObject().put("poToken", poToken))
                }
                if (sts != null && cfg.useCookies) {
                    put(
                        "playbackContext",
                        JSONObject().put(
                            "contentPlaybackContext",
                            JSONObject().put("html5Preference", "HTML5_PREF_WANTS").put("signatureTimestamp", sts)
                        )
                    )
                }
            }
            val auth = if (cfg.useCookies) getYtAuthHeaders() else YtAuthHeaders(false, null, null)
            val reqBuilder = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Content-Type", "application/json")
                .header("User-Agent", cfg.userAgent)
                .header("X-YouTube-Client-Name", cfg.clientId)
                .header("X-YouTube-Client-Version", cfg.clientVersion)
            visitorData?.let { reqBuilder.header("X-Goog-Visitor-Id", it) }
            cfg.origin?.let { reqBuilder.header("Origin", it) }
            cfg.referer?.let { reqBuilder.header("Referer", it) }
            if (auth.hasCookies && auth.cookieHeader != null) {
                reqBuilder.header("Cookie", auth.cookieHeader)
                auth.authorization?.let { reqBuilder.header("Authorization", it); reqBuilder.header("X-Goog-AuthUser", "0"); reqBuilder.header("X-Origin", "https://www.youtube.com") }
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                if (json.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null
                val sd = json.optJSONObject("streamingData") ?: return null
                val hasAny = (sd.optJSONArray("adaptiveFormats")?.length() ?: 0) > 0 ||
                    (sd.optJSONArray("formats")?.length() ?: 0) > 0 ||
                    sd.optString("hlsManifestUrl").isNotBlank()
                if (hasAny) json else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseRawFormatList(arr: JSONArray?): List<RawYtFormat> {
        if (arr == null) return emptyList()
        val list = ArrayList<RawYtFormat>(arr.length())
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            val at = f.optJSONObject("audioTrack")
            list += RawYtFormat(
                itag = f.optInt("itag", 0),
                mimeType = f.optString("mimeType"),
                qualityLabel = f.optString("qualityLabel"),
                bitrate = f.optLong("bitrate", 0L),
                width = f.optInt("width", 0),
                height = f.optInt("height", 0),
                fps = f.optInt("fps", 0),
                audioChannels = f.optInt("audioChannels", 2),
                lastModified = f.optString("lastModified", "0"),
                xtags = f.optString("xtags"),
                targetDurationSec = f.optInt("targetDurationSec", 0),
                contentLength = f.optString("contentLength").toLongOrNull() ?: 0L,
                url = f.optString("url"),
                signatureCipher = f.optString("signatureCipher").ifBlank { f.optString("cipher") },
                audioTrackId = at?.optString("id")?.takeIf { it.isNotBlank() },
                audioTrackName = at?.optString("displayName")?.takeIf { it.isNotBlank() },
                audioIsDefault = at?.optBoolean("audioIsDefault", false) == true
            )
        }
        return list
    }

    private fun parseFormatsFromRaw(adaptive: List<RawYtFormat>, combined: List<RawYtFormat>): List<FormatOption> {
        val byHeight = HashMap<Int, Triple<Long, Boolean, Boolean>>() // maxBytes, hasMp4, hasWebm
        for (f in adaptive + combined) {
            if (!f.mimeType.startsWith("video/") || f.height < 144) continue
            val cur = byHeight[f.height] ?: Triple(0L, false, false)
            val isMp4 = "video/mp4" in f.mimeType.lowercase(Locale.US)
            val isWebm = "video/webm" in f.mimeType.lowercase(Locale.US)
            byHeight[f.height] = Triple(maxOf(cur.first, f.contentLength), cur.second || isMp4, cur.third || isWebm)
        }
        val videoOpts = byHeight.entries.sortedByDescending { it.key }.take(7).map { (h, meta) ->
            val webmOnly = !meta.second && meta.third
            FormatOption(
                id = "yt_$h",
                label = when {
                    h >= 2160 -> "${h}p (4K)"
                    h >= 1440 -> "${h}p (2K)"
                    h >= 1080 -> "${h}p (Full HD)"
                    h >= 720 -> "${h}p (HD)"
                    else -> "${h}p"
                },
                selector = "bestvideo[height<=$h][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$h]+bestaudio/best[height<=$h]/best",
                height = h,
                ext = if (webmOnly) "mkv" else "mp4",
                estimatedBytes = meta.first
            )
        }
        return videoOpts + listOf(
            FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio[ext=m4a]/bestaudio/best", ext = "m4a", isAudioOnly = true),
            FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true)
        )
    }

    private fun isGenericAudioLabel(name: String?): Boolean {
        val norm = name?.trim()?.lowercase(Locale.US) ?: return false
        return norm in setOf("original audio", "webm audio", "default audio", "audio track 1", "original audio (aac 128k)")
    }

    private fun matchesAudioTrack(fmt: RawYtFormat, lang: String?, id: String?, name: String?): Boolean {
        val hasLang = !lang.isNullOrBlank() && lang != "und"
        val hasId = !id.isNullOrBlank()
        val hasName = !name.isNullOrBlank()
        if (!hasLang && !hasId && !hasName) return true
        val tid = fmt.audioTrackId?.trim().orEmpty()
        val disp = fmt.audioTrackName?.trim().orEmpty()
        if (tid.isBlank() && disp.isBlank()) return false
        if (hasId && tid == id!!.trim()) return true
        if (hasLang) {
            val lFull = lang!!.lowercase(Locale.US).trim()
            val lBase = lFull.split('-', '_')[0]
            val tLow = tid.lowercase(Locale.US)
            val dLow = disp.lowercase(Locale.US)
            if (tLow == lFull || tLow.startsWith("$lFull.") || tLow.startsWith("$lFull-") || tLow.startsWith("${lFull}_")) return true
            if (tLow == lBase || tLow.startsWith("$lBase.") || tLow.startsWith("$lBase-") || tLow.startsWith("${lBase}_")) return true
            if (dLow.isNotBlank() && (dLow == lFull || dLow.startsWith("$lBase ") || "($lBase)" in dLow)) return true
        }
        if (hasName && disp.isNotBlank()) {
            val nb = name!!.lowercase(Locale.US).replace(Regex("""\s*\(.*?\)\s*"""), "").trim()
            val db = disp.lowercase(Locale.US).replace(Regex("""\s*\(.*?\)\s*"""), "").trim()
            if (nb.isNotBlank() && db.isNotBlank() && (db == nb || nb in db || db in nb)) return true
        }
        return false
    }

    private fun selectAudioFormat(
        pool: List<RawYtFormat>,
        lang: String?,
        id: String?,
        name: String?,
        strict: Boolean
    ): RawYtFormat? {
        if (pool.isEmpty()) return null
        val effName = if (isGenericAudioLabel(name)) null else name
        val wantsSpecific = (!lang.isNullOrBlank() && lang != "und") || !id.isNullOrBlank() || !effName.isNullOrBlank()
        if (wantsSpecific) {
            if (!id.isNullOrBlank()) {
                pool.firstOrNull { it.audioTrackId == id }?.let { return it }
            }
            pool.firstOrNull { matchesAudioTrack(it, lang, id, effName) }?.let { return it }
            if (strict) return null
        }
        return pool.firstOrNull { it.audioIsDefault } ?: pool.firstOrNull()
    }

    private fun buildYouTubeAudioRenditions(adaptive: List<RawYtFormat>): List<AudioOption> {
        val audioFmts = adaptive.filter { it.mimeType.startsWith("audio/") }.sortedByDescending { it.bitrate }
        if (audioFmts.isEmpty()) return emptyList()
        val hasAnyDubDefault = audioFmts.any { it.audioIsDefault }
        val byKey = LinkedHashMap<String, AudioOption>()
        for (fmt in audioFmts) {
            val tId = fmt.audioTrackId.orEmpty()
            val disp = fmt.audioTrackName.orEmpty()
            val isMp4 = "mp4" in fmt.mimeType.lowercase(Locale.US) || "aac" in fmt.mimeType.lowercase(Locale.US)
            val hasDubs = tId.isNotBlank() || disp.isNotBlank()
            val key = if (hasDubs) "track:${tId.ifBlank { disp }}:${if (isMp4) "mp4" else "webm"}"
            else "codec:${if (isMp4) "mp4" else "webm"}"
            if (byKey.containsKey(key)) continue
            val langM = Regex("""^([a-zA-Z]{2,3}(?:-[a-zA-Z0-9]+)?)""").find(tId)?.groupValues?.getOrNull(1)
            val lang = langM ?: if (disp.isNotBlank()) disp.lowercase(Locale.US).take(3) else "und"
            val kbps = if (fmt.bitrate > 0L) " (${fmt.bitrate / 1000} kbps)" else ""
            val label = if (disp.isNotBlank()) "$disp$kbps" else if (isMp4) "Original Audio (AAC$kbps)" else "WebM Audio (Opus$kbps)"
            val isDef = if (hasDubs) (fmt.audioIsDefault || (!hasAnyDubDefault && isMp4)) else isMp4
            byKey[key] = AudioOption(
                id = tId.ifBlank { if (isMp4) "yt_aud_mp4_${fmt.itag}" else "yt_aud_webm_${fmt.itag}" },
                label = label,
                url = fmt.url,
                language = lang,
                bitrate = fmt.bitrate,
                isDefault = isDef,
                isContainerChoice = !hasDubs
            )
        }
        val rends = byKey.values.toList()
        val uniqueNames = rends.mapTo(HashSet()) { it.id.takeIf { id -> !id.startsWith("yt_aud_") } ?: it.label }
        val filtered = if (uniqueNames.size > 1) {
            val bestPerDub = LinkedHashMap<String, AudioOption>()
            for (r in rends) {
                val k = r.id.takeIf { !it.startsWith("yt_aud_") } ?: r.label
                val prev = bestPerDub[k]
                if (prev == null || ("WebM" in prev.label && "WebM" !in r.label)) bestPerDub[k] = r
            }
            bestPerDub.values.toList()
        } else rends
        return filtered.sortedByDescending { if (it.isDefault) 1 else 0 }
    }

    private fun extractCaptionsList(playerResponse: JSONObject): List<SubtitleOption> {
        val tracks = playerResponse.optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks") ?: return emptyList()
        val list = mutableListOf<Pair<Boolean, SubtitleOption>>()
        for (i in 0 until tracks.length()) {
            val c = tracks.optJSONObject(i) ?: continue
            val baseUrl = c.optString("baseUrl").takeIf { it.isNotBlank() } ?: continue
            val lang = c.optString("languageCode").ifBlank { "und" }
            val nameObj = c.optJSONObject("name")
            val nameText = nameObj?.optString("simpleText")?.takeIf { it.isNotBlank() }
                ?: nameObj?.optJSONArray("runs")?.let { arr ->
                    (0 until arr.length()).joinToString("") { arr.optJSONObject(it)?.optString("text").orEmpty() }
                }?.takeIf { it.isNotBlank() }
                ?: lang
            val isAuto = c.optString("kind") == "asr"
            val vttUrl = if ("fmt=" in baseUrl) baseUrl else "$baseUrl&fmt=vtt"
            val label = if (isAuto && !nameText.contains("auto", ignoreCase = true)) "$nameText (auto)" else nameText
            list += isAuto to SubtitleOption(
                id = "yt_sub_${i}_$lang",
                label = label,
                url = vttUrl,
                language = lang,
                ext = "vtt"
            )
        }
        return list.sortedBy { if (it.first) 1 else 0 }.map { it.second }
    }

    private fun fetchActiveInvidiousInstances(): List<String> {
        return try {
            val req = Request.Builder().url("https://api.invidious.io/instances.json?sort_by=type,api,users").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONArray(resp.body?.string().orEmpty())
                val out = mutableListOf<Pair<String, Double>>()
                for (i in 0 until arr.length()) {
                    val entry = arr.optJSONArray(i) ?: continue
                    val domain = entry.optString(0)
                    val info = entry.optJSONObject(1) ?: continue
                    val mon = info.optJSONObject("monitor")
                    if (info.optString("type") == "https" && mon != null && !mon.optBoolean("down", true)) {
                        val uri = info.optString("uri").ifBlank { "https://$domain" }
                        out += uri to mon.optDouble("uptime", 0.0)
                    }
                }
                out.sortedByDescending { it.second }.map { it.first }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun queryInvidious(instance: String, videoId: String, targetHeight: Int, audioOnly: Boolean): ResolvedStreams? {
        val req = Request.Builder().url("$instance/api/v1/videos/$videoId?local=true").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val data = JSONObject(resp.body?.string().orEmpty())
            val adaptive = data.optJSONArray("adaptiveFormats")
            val combined = data.optJSONArray("formatStreams")

            val videos = mutableListOf<Pair<Int, String>>()
            val audios = mutableListOf<Pair<Long, String>>()
            if (adaptive != null) {
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val type = f.optString("type")
                    val u = f.optString("url").takeIf { it.isNotBlank() }?.let {
                        if (it.startsWith("/")) "$instance$it" else it
                    } ?: continue
                    if (type.startsWith("video/") && ("mp4" in type || "webm" in type)) {
                        val h = f.optString("resolution").replace("p", "").toIntOrNull()
                            ?: Regex("""(\d+)p""").find(f.optString("qualityLabel"))?.groupValues?.get(1)?.toIntOrNull()
                            ?: 0
                        videos += h to u
                    } else if (type.startsWith("audio/")) {
                        audios += f.optLong("bitrate", 0L) to u
                    }
                }
            }

            val bestAudio = audios.maxByOrNull { it.first }?.second
            if (audioOnly && bestAudio != null) {
                return ResolvedStreams("invidious", bestAudio, bestAudio, true, null, "Mozilla/5.0", null, null)
            }
            val pickedVideo = videos.sortedByDescending { it.first }.firstOrNull { it.first in 1..targetHeight } ?: videos.maxByOrNull { it.first }
            if (pickedVideo != null && bestAudio != null) {
                return ResolvedStreams("invidious", pickedVideo.second, bestAudio, false, null, "Mozilla/5.0", null, null)
            }
            if (combined != null && combined.length() > 0) {
                val u = combined.optJSONObject(0)?.optString("url")?.let {
                    if (it.startsWith("/")) "$instance$it" else it
                }
                if (!u.isNullOrBlank()) return ResolvedStreams("invidious", u, null, true, null, "Mozilla/5.0", null, null)
            }
            return null
        }
    }

    private fun queryCobalt(instance: String, videoUrl: String, quality: String, audioOnly: Boolean): String? {
        val body = JSONObject().apply {
            put("url", videoUrl)
            put("videoQuality", quality)
            put("filenameStyle", "pretty")
            put("downloadMode", if (audioOnly) "audio" else "auto")
        }
        val req = Request.Builder()
            .url(instance)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string().orEmpty())
            json.optString("url").takeIf { it.isNotBlank() }?.let { return it }
            val picker = json.optJSONArray("picker")
            if (picker != null && picker.length() > 0) {
                return picker.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() }
            }
            return null
        }
    }

    private class HttpStatusException(val code: Int, message: String) : Exception(message)
}
