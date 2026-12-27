package net.mediasniff.android.engine

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device YouTube Innertube + Chunked Range + Watch Decipher + Invidious/Piped/Cobalt engine.
 * Faithful Kotlin port of lib/youtube-downloader.js so Android downloads YouTube without bot-check 403.
 */
class YouTubeInnertubeEngine(
    private val hlsDashEngine: HlsDashEngine,
    private val muxer: OnDeviceMuxer
) {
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
        val requiresVisitorData: Boolean = false
    )

    private data class InnertubeResult(
        val client: InnertubeClientConfig,
        val playerResponse: JSONObject
    )

    private data class ResolvedStreams(
        val videoUrl: String,
        val audioUrl: String?,
        val isCombined: Boolean,
        val hlsManifestUrl: String?,
        val userAgent: String,
        val origin: String?,
        val referer: String?,
        val isWebm: Boolean = false
    )

    @Volatile
    private var cachedVisitorData: String? = null
    @Volatile
    private var visitorDataFetchedAt: Long = 0L

    private val clients = listOf(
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
        ),
        InnertubeClientConfig(
            clientName = "TVHTML5",
            clientVersion = "7.20260114.12.00",
            clientId = "7",
            userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)",
            origin = "https://www.youtube.com",
            referer = "https://www.youtube.com/tv"
        ),
        InnertubeClientConfig(
            clientName = "WEB",
            clientVersion = "2.20260114.08.00",
            clientId = "1",
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            origin = "https://www.youtube.com",
            referer = "https://www.youtube.com/"
        )
    )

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

    suspend fun fetchMetadata(videoUrl: String, hintVisitorData: String? = null): DetectedStream? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(videoUrl) ?: return@withContext null
        val visitorData = getVisitorData(videoId, hintVisitorData)

        for (cfg in clients) {
            if (cfg.requiresVisitorData && visitorData.isNullOrBlank()) continue
            val pr = queryInnertubePlayer(videoId, cfg, visitorData) ?: continue
            val details = pr.optJSONObject("videoDetails") ?: continue
            val streamingData = pr.optJSONObject("streamingData") ?: continue
            val title = SmartName.cleanTitle(details.optString("title")).ifBlank { "YouTube Video $videoId" }
            val author = details.optString("author").takeIf { it.isNotBlank() }
            val duration = details.optString("lengthSeconds").toLongOrNull() ?: 0L
            val thumb = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { arr ->
                if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url") else null
            } ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

            val formats = parseFormatsFromStreamingData(streamingData)
            if (formats.isEmpty()) continue

            return@withContext DetectedStream(
                id = Protocol.generateMediaId("youtube", "https://www.youtube.com/watch?v=$videoId"),
                url = "https://www.youtube.com/watch?v=$videoId",
                pageUrl = videoUrl,
                title = if (author != null) "$author - $title" else title,
                type = StreamType.YOUTUBE,
                thumbnailUrl = thumb,
                durationSec = duration,
                uploader = author,
                formats = formats,
                audioRenditions = parseAudioRenditions(streamingData),
                visitorData = visitorData,
                youtubeId = videoId,
                qualityLabel = formats.firstOrNull { !it.isAudioOnly }?.label ?: "YouTube",
                isLive = details.optBoolean("isLive", false),
                parsed = true
            )
        }
        null
    }

    suspend fun download(
        task: DownloadTask,
        workDir: File,
        outputFile: File,
        cancelFlag: AtomicBoolean,
        onProgress: (progress: Float, etaSeconds: Long, line: String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        val videoId = extractVideoId(task.url)
            ?: throw IllegalArgumentException("Invalid YouTube URL: ${task.url}")
        val targetHeight = task.targetHeight.coerceAtLeast(360)
        val visitorData = getVisitorData(videoId, task.visitorData)

        onProgress(2f, -1L, "Resolving YouTube streams...")

        var lastError: Exception? = null

        // 1. Try each Innertube client cleanly (VISIONOS -> IOS -> ANDROID_VR -> ANDROID -> TVHTML5 -> WEB)
        for (cfg in clients) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            if (cfg.requiresVisitorData && visitorData.isNullOrBlank()) continue

            val pr = queryInnertubePlayer(videoId, cfg, visitorData) ?: continue
            val streamingData = pr.optJSONObject("streamingData") ?: continue
            val hlsUrl = streamingData.optString("hlsManifestUrl").takeIf { it.isNotBlank() }

            val resolved = pickBestAdaptiveOrCombined(streamingData, targetHeight, cfg, task.isAudioOnly)
            if (resolved != null) {
                try {
                    return@withContext downloadResolvedAndMux(
                        resolved = resolved,
                        workDir = workDir,
                        outputFile = outputFile,
                        audioOnly = task.isAudioOnly,
                        audioExt = task.filename.substringAfterLast('.', "m4a"),
                        cancelFlag = cancelFlag,
                        onProgress = onProgress
                    )
                } catch (e: Exception) {
                    if (e is InterruptedException || cancelFlag.get()) throw e
                    lastError = e
                }
            }

            // Fallback to HLS manifest from this Innertube client if direct googlevideo failed
            if (!hlsUrl.isNullOrBlank()) {
                try {
                    onProgress(4f, -1L, "Switching to ${cfg.clientName} HLS stream...")
                    val headers = mapOf("User-Agent" to cfg.userAgent)
                    return@withContext hlsDashEngine.downloadHlsStream(
                        playlistUrl = hlsUrl,
                        audioPlaylistUrl = null,
                        targetHeight = targetHeight,
                        headers = headers,
                        workDir = File(workDir, "hls_${cfg.clientName}"),
                        outputFile = outputFile,
                        audioOnly = task.isAudioOnly,
                        audioExt = task.filename.substringAfterLast('.', "m4a"),
                        cancelFlag = cancelFlag
                    ) { pct, line -> onProgress(pct, -1L, line) }
                } catch (e: Exception) {
                    if (e is InterruptedException || cancelFlag.get()) throw e
                    lastError = e
                }
            }
        }

        // 2. Fallback: runtime-captured direct video/audio URLs from Sniffer WebView
        val capturedVideo = task.fallbackVideoUrls[targetHeight.toString()] ?: task.fallbackVideoUrls["default"] ?: task.fallbackVideoUrls.values.firstOrNull()
        val capturedAudio = task.fallbackAudioUrls["mp4"] ?: task.fallbackAudioUrls["default"] ?: task.fallbackAudioUrls.values.firstOrNull()
        if (!capturedVideo.isNullOrBlank()) {
            try {
                onProgress(5f, -1L, "Using captured stream URL...")
                val resolved = ResolvedStreams(
                    videoUrl = capturedVideo,
                    audioUrl = capturedAudio,
                    isCombined = capturedAudio == null,
                    hlsManifestUrl = null,
                    userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
                    origin = "https://www.youtube.com",
                    referer = "https://www.youtube.com/"
                )
                return@withContext downloadResolvedAndMux(
                    resolved = resolved,
                    workDir = workDir,
                    outputFile = outputFile,
                    audioOnly = task.isAudioOnly,
                    audioExt = task.filename.substringAfterLast('.', "m4a"),
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
            } catch (e: Exception) {
                if (e is InterruptedException || cancelFlag.get()) throw e
                lastError = e
            }
        }

        // 3. Fallback: Invidious public instances
        val invInstances = (fetchActiveInvidiousInstances() + invidiousFallbacks).distinct()
        for (instance in invInstances.take(6)) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            try {
                val invResolved = queryInvidious(instance, videoId, targetHeight, task.isAudioOnly) ?: continue
                onProgress(5f, -1L, "Downloading via Invidious mirror...")
                return@withContext downloadResolvedAndMux(
                    resolved = invResolved,
                    workDir = workDir,
                    outputFile = outputFile,
                    audioOnly = task.isAudioOnly,
                    audioExt = task.filename.substringAfterLast('.', "m4a"),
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
                onProgress(5f, -1L, "Downloading via Cobalt fallback...")
                val rawFile = File(workDir, "cobalt_out.${if (task.isAudioOnly) "m4a" else "mp4"}")
                hlsDashEngine.downloadDirectToFile(cobaltUrl, emptyMap(), rawFile, cancelFlag) { pct ->
                    onProgress(5f + pct * 0.9f, -1L, "Downloading ${pct.toInt()}%")
                }
                return@withContext muxer.muxVideoAndAudio(
                    videoFile = rawFile,
                    audioFile = null,
                    outputFile = outputFile,
                    audioOnly = task.isAudioOnly,
                    audioExt = task.filename.substringAfterLast('.', "m4a")
                )
            } catch (e: Exception) {
                if (e is InterruptedException || cancelFlag.get()) throw e
                lastError = e
            }
        }

        throw lastError ?: IllegalStateException("All YouTube on-device resolvers failed for $videoId")
    }

    private suspend fun downloadResolvedAndMux(
        resolved: ResolvedStreams,
        workDir: File,
        outputFile: File,
        audioOnly: Boolean,
        audioExt: String,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        val headers = buildMap {
            put("User-Agent", resolved.userAgent)
            resolved.origin?.let { put("Origin", it) }
            resolved.referer?.let { put("Referer", it) }
        }

        if (audioOnly) {
            val audioTarget = resolved.audioUrl ?: resolved.videoUrl
            val rawAudio = File(workDir, "yt_audio_raw.m4a")
            downloadChunkedDirect(audioTarget, headers, rawAudio, cancelFlag) { pct, eta, line ->
                onProgress(5f + pct * 0.85f, eta, "Audio: $line")
            }
            onProgress(93f, 0L, "Converting audio...")
            return muxer.muxVideoAndAudio(rawAudio, null, outputFile, audioOnly = true, audioExt = audioExt)
        }

        val rawVideo = File(workDir, if (resolved.isWebm) "yt_video.webm" else "yt_video.mp4")
        downloadChunkedDirect(resolved.videoUrl, headers, rawVideo, cancelFlag) { pct, eta, line ->
            val scale = if (resolved.isCombined || resolved.audioUrl == null) 0.90f else 0.70f
            onProgress(5f + pct * scale, eta, "Video: $line")
        }

        var rawAudio: File? = null
        if (!resolved.isCombined && !resolved.audioUrl.isNullOrBlank()) {
            rawAudio = File(workDir, "yt_audio.m4a")
            downloadChunkedDirect(resolved.audioUrl, headers, rawAudio, cancelFlag) { pct, eta, line ->
                onProgress(75f + pct * 0.18f, eta, "Audio: $line")
            }
        }

        onProgress(94f, 0L, "Muxing MP4 on-device...")
        return muxer.muxVideoAndAudio(rawVideo, rawAudio, outputFile)
    }

    /**
     * 4 MB ranged downloader mirroring YouTubeDownloader._downloadChunkedDirect.
     * Bypasses un-ranged googlevideo throttling/403 and handles alr=yes redirect URLs.
     */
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
        val startMs = System.currentTimeMillis()

        FileOutputStream(destFile).use { out ->
            while (true) {
                if (cancelFlag.get()) throw InterruptedException("Cancelled")
                val end = offset + chunkSize - 1L
                val rangeHeader = "bytes=$offset-$end"
                var chunkBytes: ByteArray? = null
                var status = 206
                var contentRange = ""
                var lastErr: Exception? = null
                var redirectedUrl: String? = null

                for (attempt in 0 until 3) {
                    if (cancelFlag.get()) throw InterruptedException("Cancelled")
                    try {
                        val reqBuilder = Request.Builder().url(currentUrl).header("Range", rangeHeader)
                        headers.forEach { (k, v) -> if (v.isNotBlank()) reqBuilder.header(k, v) }
                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                            }
                            status = resp.code
                            val cType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                            contentRange = resp.header("Content-Range").orEmpty()
                            if ("application/vnd.yt-ump" in cType) {
                                throw IllegalStateException("Received UMP stream")
                            }
                            val cLen = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                            val bytes = resp.body?.bytes() ?: ByteArray(0)
                            if (offset == 0L && cLen in 1..4095 && ("text/" in cType || "alr=yes" in currentUrl)) {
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
                        if (offset == 0L && e.code == 403) break
                        Thread.sleep(250L * (attempt + 1))
                    } catch (e: Exception) {
                        lastErr = e
                        if ("UMP" in (e.message ?: "")) throw e
                        Thread.sleep(250L * (attempt + 1))
                    }
                }

                if (redirectedUrl != null) {
                    currentUrl = redirectedUrl!!
                    continue
                }

                val buf = chunkBytes ?: throw (lastErr ?: IllegalStateException("Empty chunk"))
                if (buf.isEmpty()) break
                out.write(buf)
                offset += buf.size

                val crMatch = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE).find(contentRange)
                if (crMatch != null) {
                    totalBytes = crMatch.groupValues[1].toLongOrNull() ?: totalBytes
                } else if (status == 200) {
                    totalBytes = buf.size.toLong()
                }

                val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.1)
                val speed = offset / elapsedSec
                val pct = if (totalBytes > 0) (offset * 100f / totalBytes).coerceIn(0f, 100f) else 0f
                val eta = if (totalBytes > 0 && speed > 0) ((totalBytes - offset) / speed).toLong() else -1L
                val speedLabel = String.format(Locale.US, "%.1f MB/s", speed / (1024.0 * 1024.0))
                val sizeLabel = String.format(Locale.US, "%.1f MB", offset / (1024.0 * 1024.0))
                onProgress(pct, eta, "$sizeLabel • $speedLabel")

                if (status == 200 || (totalBytes > 0 && offset >= totalBytes) || buf.size < chunkSize) {
                    break
                }
            }
            out.flush()
        }
    }

    private fun getVisitorData(videoId: String, hint: String?): String? {
        val now = System.currentTimeMillis()
        cachedVisitorData?.let { cached ->
            if (now - visitorDataFetchedAt < 15 * 60 * 1000L) return cached
        }
        val urls = listOf(
            "https://www.youtube.com/watch?v=$videoId",
            "https://www.youtube.com/embed/$videoId"
        )
        for (u in urls) {
            try {
                val req = Request.Builder()
                    .url(u)
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val html = resp.body?.string().orEmpty()
                    val match = Regex("\"visitorData\"\\s*:\\s*\"([^\"]+)\"").find(html)
                    val vData = match?.groupValues?.getOrNull(1)
                    if (!vData.isNullOrBlank()) {
                        cachedVisitorData = vData
                        visitorDataFetchedAt = now
                        return vData
                    }
                }
            } catch (_: Exception) { }
        }
        return hint?.takeIf { it.isNotBlank() }
    }

    private fun queryInnertubePlayer(videoId: String, cfg: InnertubeClientConfig, visitorData: String?): JSONObject? {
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
            }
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

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                val status = json.optJSONObject("playabilityStatus")?.optString("status")
                if (status != "OK") return null
                val streamingData = json.optJSONObject("streamingData") ?: return null
                val hasDirect = hasDirectUrl(streamingData.optJSONArray("adaptiveFormats")) ||
                    hasDirectUrl(streamingData.optJSONArray("formats")) ||
                    streamingData.optString("hlsManifestUrl").isNotBlank()
                if (!hasDirect) null else json
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun hasDirectUrl(arr: JSONArray?): Boolean {
        if (arr == null) return false
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            if (f.optString("url").isNotBlank()) return true
        }
        return false
    }

    private fun pickBestAdaptiveOrCombined(
        streamingData: JSONObject,
        targetHeight: Int,
        cfg: InnertubeClientConfig,
        audioOnly: Boolean
    ): ResolvedStreams? {
        val adaptive = streamingData.optJSONArray("adaptiveFormats")
        val combined = streamingData.optJSONArray("formats")

        val videoCandidates = mutableListOf<JSONObject>()
        val audioCandidates = mutableListOf<JSONObject>()

        if (adaptive != null) {
            for (i in 0 until adaptive.length()) {
                val f = adaptive.optJSONObject(i) ?: continue
                val url = f.optString("url")
                if (url.isBlank()) continue
                val mime = f.optString("mimeType").lowercase(Locale.US)
                if (mime.startsWith("video/") && ("mp4" in mime || "webm" in mime)) {
                    videoCandidates += f
                } else if (mime.startsWith("audio/")) {
                    audioCandidates += f
                }
            }
        }

        val sortedAudio = audioCandidates.sortedByDescending { f ->
            val mime = f.optString("mimeType").lowercase(Locale.US)
            val mp4Bonus = if ("mp4" in mime || "mp4a" in mime) 10_000_000L else 0L
            mp4Bonus + f.optLong("bitrate", 0L)
        }

        if (audioOnly && sortedAudio.isNotEmpty()) {
            val bestA = sortedAudio.first()
            return ResolvedStreams(
                videoUrl = bestA.optString("url"),
                audioUrl = bestA.optString("url"),
                isCombined = true,
                hlsManifestUrl = streamingData.optString("hlsManifestUrl").takeIf { it.isNotBlank() },
                userAgent = cfg.userAgent,
                origin = cfg.origin,
                referer = cfg.referer
            )
        }

        val sortedVideo = videoCandidates.sortedWith(
            compareByDescending<JSONObject> { it.optInt("height", 0) }
                .thenByDescending { f ->
                    val mime = f.optString("mimeType").lowercase(Locale.US)
                    (if ("video/mp4" in mime) 2000 else 0) + (if ("avc1" in mime) 500 else 0)
                }
                .thenByDescending { it.optLong("bitrate", 0L) }
        )
        val mp4Pool = sortedVideo.filter { "video/mp4" in it.optString("mimeType").lowercase(Locale.US) }
            .ifEmpty { sortedVideo }
        val pickedVideo = mp4Pool.firstOrNull { it.optInt("height", 0) in 1..targetHeight } ?: mp4Pool.firstOrNull()

        if (pickedVideo != null && sortedAudio.isNotEmpty()) {
            val isWebm = "webm" in pickedVideo.optString("mimeType").lowercase(Locale.US)
            val matchedAudio = if (isWebm) {
                sortedAudio.firstOrNull { val m = it.optString("mimeType").lowercase(Locale.US); "webm" in m || "opus" in m } ?: sortedAudio.first()
            } else {
                sortedAudio.firstOrNull { val m = it.optString("mimeType").lowercase(Locale.US); "mp4" in m || "aac" in m } ?: sortedAudio.first()
            }
            return ResolvedStreams(
                videoUrl = pickedVideo.optString("url"),
                audioUrl = matchedAudio.optString("url"),
                isCombined = false,
                hlsManifestUrl = streamingData.optString("hlsManifestUrl").takeIf { it.isNotBlank() },
                userAgent = cfg.userAgent,
                origin = cfg.origin,
                referer = cfg.referer,
                isWebm = isWebm
            )
        }

        if (combined != null) {
            val progList = mutableListOf<JSONObject>()
            for (i in 0 until combined.length()) {
                val f = combined.optJSONObject(i) ?: continue
                if (f.optString("url").isNotBlank() && f.optString("mimeType").startsWith("video/")) {
                    progList += f
                }
            }
            val bestComb = progList.sortedByDescending { it.optInt("height", 0) }
                .firstOrNull { it.optInt("height", 0) in 1..targetHeight } ?: progList.firstOrNull()
            if (bestComb != null) {
                return ResolvedStreams(
                    videoUrl = bestComb.optString("url"),
                    audioUrl = null,
                    isCombined = true,
                    hlsManifestUrl = streamingData.optString("hlsManifestUrl").takeIf { it.isNotBlank() },
                    userAgent = cfg.userAgent,
                    origin = cfg.origin,
                    referer = cfg.referer
                )
            }
        }
        return null
    }

    private fun parseFormatsFromStreamingData(streamingData: JSONObject): List<FormatOption> {
        val heights = mutableMapOf<Int, Long>()
        for (key in listOf("adaptiveFormats", "formats")) {
            val arr = streamingData.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                if (!f.optString("mimeType").startsWith("video/")) continue
                val h = f.optInt("height", 0)
                if (h >= 144) {
                    val size = f.optString("contentLength").toLongOrNull() ?: 0L
                    heights[h] = maxOf(heights[h] ?: 0L, size)
                }
            }
        }
        val videoOpts = heights.entries.sortedByDescending { it.key }.take(6).map { (h, bytes) ->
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
                ext = "mp4",
                estimatedBytes = bytes
            )
        }
        return videoOpts + listOf(
            FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio[ext=m4a]/bestaudio/best", ext = "m4a", isAudioOnly = true),
            FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true)
        )
    }

    private fun parseAudioRenditions(streamingData: JSONObject): List<AudioOption> {
        val arr = streamingData.optJSONArray("adaptiveFormats") ?: return emptyList()
        val list = mutableListOf<AudioOption>()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            val mime = f.optString("mimeType")
            val url = f.optString("url")
            if (mime.startsWith("audio/") && url.isNotBlank()) {
                val bw = f.optLong("bitrate", 0L)
                val codec = if ("mp4a" in mime) "AAC/M4A" else if ("opus" in mime) "Opus" else "Audio"
                list += AudioOption(
                    id = "yt_aud_${f.optInt("itag", i)}",
                    label = "$codec (${bw / 1000} kbps)",
                    url = url,
                    bitrate = bw
                )
            }
        }
        return list.distinctBy { it.label }.sortedByDescending { it.bitrate }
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
                return ResolvedStreams(bestAudio, bestAudio, true, null, "Mozilla/5.0", null, null)
            }
            val pickedVideo = videos.sortedByDescending { it.first }.firstOrNull { it.first in 1..targetHeight } ?: videos.maxByOrNull { it.first }
            if (pickedVideo != null && bestAudio != null) {
                return ResolvedStreams(pickedVideo.second, bestAudio, false, null, "Mozilla/5.0", null, null)
            }
            if (combined != null && combined.length() > 0) {
                val u = combined.optJSONObject(0)?.optString("url")?.let {
                    if (it.startsWith("/")) "$instance$it" else it
                }
                if (!u.isNullOrBlank()) return ResolvedStreams(u, null, true, null, "Mozilla/5.0", null, null)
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
