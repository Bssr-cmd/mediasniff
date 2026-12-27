package net.mediasniff.android.engine

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.core.SubtitleOption
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory

/**
 * On-device HLS (.m3u8), DASH (.mpd), and Vimeo master.json parser + concurrent segment downloader.
 * Fixes cookie/header forwarding, nested master HLS playlists, AUDIO group matching,
 * pre/post-#EXTINF byte-ranges, and DASH <SegmentTemplate> support.
 */
class HlsDashEngine(
    private val context: Context,
    private val muxer: OnDeviceMuxer
) {
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    data class HlsSegment(
        val url: String,
        val byteRange: String? = null,
        val keyMethod: String? = null,
        val keyUri: String? = null,
        val keyIv: ByteArray? = null,
        val sequence: Int = 0
    )

    data class ParsedHlsPlaylist(
        val isMaster: Boolean,
        val isLive: Boolean,
        val isDrm: Boolean,
        val initUrl: String? = null,
        val initByteRange: String? = null,
        val variants: List<FormatOption> = emptyList(),
        val variantAudioGroups: Map<String, String> = emptyMap(), // variantUrl -> audioGroupId
        val audioRenditions: List<AudioOption> = emptyList(),
        val audioGroupByUrl: Map<String, Pair<String, Boolean>> = emptyMap(), // url -> (groupId, isDefault)
        val subtitles: List<SubtitleOption> = emptyList(),
        val segments: List<HlsSegment> = emptyList()
    )

    data class DashTrack(
        val url: String,
        val initUrl: String? = null,
        val segmentUrls: List<String> = emptyList(),
        val width: Int = 0,
        val height: Int = 0,
        val bitrate: Long = 0L,
        val mime: String = "",
        val label: String = ""
    )

    data class ParsedDash(
        val isDrm: Boolean,
        val videoTracks: List<DashTrack> = emptyList(),
        val audioTracks: List<DashTrack> = emptyList()
    )

    suspend fun parseManifestToStream(
        manifestUrl: String,
        headers: Map<String, String> = emptyMap(),
        pageUrl: String? = null,
        titleHint: String? = null,
        preloadedContent: String? = null
    ): DetectedStream? = withContext(Dispatchers.IO) {
        val text = preloadedContent?.takeIf { it.isNotBlank() }
            ?: runCatching { fetchText(manifestUrl, headers) }.getOrNull()
            ?: return@withContext null

        val lowerUrl = manifestUrl.lowercase(Locale.US)
        val trimmed = text.trimStart()
        val cleanTitle = SmartName.bestDisplayTitle(titleHint, manifestUrl, pageUrl)

        when {
            lowerUrl.contains("master.json") || trimmed.startsWith("{") -> {
                parseVimeoMasterJson(manifestUrl, text, headers, pageUrl, cleanTitle)
            }
            trimmed.startsWith("#EXTM3U") || lowerUrl.contains(".m3u8") -> {
                val parsed = parseHls(text, manifestUrl)
                val variants = if (parsed.variants.isNotEmpty()) {
                    parsed.variants
                } else {
                    listOf(
                        FormatOption(
                            id = "hls_best",
                            label = if (parsed.isLive) "Live HLS → MP4" else "Best HLS → MP4",
                            selector = "bestvideo+bestaudio/best",
                            directUrl = manifestUrl,
                            ext = "mp4"
                        )
                    )
                }
                val formats = variants + listOf(
                    FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = parsed.audioRenditions.firstOrNull()?.url ?: manifestUrl),
                    FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true, directUrl = parsed.audioRenditions.firstOrNull()?.url ?: manifestUrl)
                )
                DetectedStream(
                    id = Protocol.generateMediaId("hls", manifestUrl),
                    url = manifestUrl,
                    pageUrl = pageUrl,
                    title = cleanTitle,
                    type = StreamType.HLS,
                    headers = headers,
                    formats = formats,
                    audioRenditions = parsed.audioRenditions,
                    subtitles = parsed.subtitles,
                    qualityLabel = variants.firstOrNull()?.label ?: "HLS",
                    isDrm = parsed.isDrm,
                    isLive = parsed.isLive,
                    parsed = true
                )
            }
            trimmed.contains("<MPD") || lowerUrl.contains(".mpd") -> {
                val dash = parseDash(text, manifestUrl)
                val defaultAudio = dash.audioTracks.maxByOrNull { it.bitrate }?.url
                val variants = dash.videoTracks
                    .sortedByDescending { it.height * 10_000_000L + it.bitrate }
                    .mapIndexed { idx, v ->
                        FormatOption(
                            id = "dash_${v.height}_$idx",
                            label = v.label.ifBlank { if (v.height > 0) "${v.height}p (DASH)" else "DASH Stream" },
                            selector = "bestvideo[height<=${v.height.coerceAtLeast(1080)}]+bestaudio/best",
                            height = v.height,
                            width = v.width,
                            bitrate = v.bitrate,
                            ext = "mp4",
                            isDash = true,
                            directUrl = v.url,
                            audioUrl = defaultAudio
                        )
                    }
                val audioOptions = dash.audioTracks.mapIndexed { idx, a ->
                    AudioOption(
                        id = "dash_audio_$idx",
                        label = a.label.ifBlank { "Audio ${idx + 1}" },
                        url = a.url,
                        bitrate = a.bitrate,
                        isDash = true
                    )
                }
                val allFormats = (if (variants.isNotEmpty()) variants else listOf(
                    FormatOption("dash_best", "Best DASH → MP4", "bestvideo+bestaudio/best", ext = "mp4", isDash = true, directUrl = manifestUrl)
                )) + listOf(
                    FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = defaultAudio ?: manifestUrl)
                )
                DetectedStream(
                    id = Protocol.generateMediaId("dash", manifestUrl),
                    url = manifestUrl,
                    pageUrl = pageUrl,
                    title = cleanTitle,
                    type = StreamType.DASH,
                    headers = headers,
                    formats = allFormats,
                    audioRenditions = audioOptions,
                    audioUrl = defaultAudio,
                    qualityLabel = variants.firstOrNull()?.label ?: "DASH",
                    isDrm = dash.isDrm,
                    parsed = true
                )
            }
            else -> null
        }
    }

    suspend fun downloadHlsStream(
        playlistUrl: String,
        audioPlaylistUrl: String?,
        targetHeight: Int,
        headers: Map<String, String>,
        workDir: File,
        outputFile: File,
        audioOnly: Boolean,
        audioExt: String,
        cancelFlag: AtomicBoolean,
        preloadedText: String? = null,
        onProgress: (Float, String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        onProgress(2f, "Parsing HLS playlist...")

        // Use WebView-captured manifest text if available (bypasses CDN/Cloudflare TLS checks on re-fetch)
        var currentUrl = playlistUrl
        val rootText = preloadedText?.takeIf { it.trimStart().startsWith("#EXTM3U", ignoreCase = true) }
            ?: fetchHlsTextValidated(currentUrl, headers)
        var currentParsed = parseHls(rootText, currentUrl)
        var pickedAudioUrl = audioPlaylistUrl
        var hops = 0

        while (currentParsed.isMaster && currentParsed.variants.isNotEmpty() && hops < 3) {
            if (currentParsed.isDrm) throw IllegalStateException("Media stream is encrypted or DRM-protected (SAMPLE-AES).")
            val pickedVariant = currentParsed.variants
                .filter { !it.isAudioOnly }
                .sortedByDescending { it.height * 10_000_000L + it.bitrate }
                .let { list -> list.firstOrNull { it.height in 1..targetHeight } ?: list.first() }
            val nextUrl = pickedVariant.directUrl ?: break

            if (pickedAudioUrl == null && currentParsed.audioRenditions.isNotEmpty()) {
                val desiredGroup = currentParsed.variantAudioGroups[nextUrl]
                pickedAudioUrl = currentParsed.audioRenditions.firstOrNull { aud ->
                    val meta = currentParsed.audioGroupByUrl[aud.url]
                    desiredGroup != null && meta?.first == desiredGroup && meta.second
                }?.url ?: currentParsed.audioRenditions.firstOrNull { aud ->
                    val meta = currentParsed.audioGroupByUrl[aud.url]
                    desiredGroup != null && meta?.first == desiredGroup
                }?.url ?: currentParsed.audioRenditions.firstOrNull()?.url
            }

            currentUrl = nextUrl
            currentParsed = parseHls(fetchHlsTextValidated(currentUrl, headers), currentUrl)
            hops++
        }

        if (currentParsed.isDrm) throw IllegalStateException("Media stream is encrypted or DRM-protected (SAMPLE-AES).")

        val videoFile = if (!audioOnly) {
            if (currentParsed.segments.isEmpty()) {
                throw IllegalStateException("No segments found in HLS playlist.")
            }
            onProgress(5f, "Downloading HLS video segments...")
            val rawVideo = File(workDir, if (currentParsed.initUrl != null) "hls_video.mp4" else "hls_video.ts")
            downloadSegmentsConcurrent(currentParsed, headers, rawVideo, cancelFlag) { pct, done, total ->
                val scaled = if (pickedAudioUrl != null) 5f + pct * 0.65f else 5f + pct * 0.85f
                onProgress(scaled, "Video segments $done/$total (${pct.toInt()}%)")
            }
            rawVideo
        } else null

        val audioFile = if (pickedAudioUrl != null || audioOnly) {
            val targetAudioUrl = pickedAudioUrl ?: currentUrl
            onProgress(if (audioOnly) 10f else 72f, "Downloading HLS audio...")
            var aMedia = parseHls(fetchText(targetAudioUrl, headers), targetAudioUrl)
            if (aMedia.isMaster && aMedia.variants.isNotEmpty()) {
                val nextAUrl = aMedia.variants.firstOrNull()?.directUrl
                if (nextAUrl != null) aMedia = parseHls(fetchText(nextAUrl, headers), nextAUrl)
            }
            if (aMedia.segments.isNotEmpty()) {
                val rawAudio = File(workDir, if (aMedia.initUrl != null) "hls_audio.m4a" else "hls_audio.aac")
                downloadSegmentsConcurrent(aMedia, headers, rawAudio, cancelFlag) { pct, done, total ->
                    val base = if (audioOnly) 10f else 72f
                    val span = if (audioOnly) 80f else 20f
                    onProgress(base + pct * (span / 100f), "Audio segments $done/$total")
                }
                rawAudio
            } else if (pickedAudioUrl != null) {
                throw IllegalStateException("Audio HLS playlist had 0 segments")
            } else null
        } else null

        onProgress(94f, "Muxing on-device...")
        if (audioOnly) {
            val src = audioFile ?: videoFile ?: throw IllegalStateException("No audio stream found")
            muxer.muxVideoAndAudio(src, null, outputFile, audioOnly = true, audioExt = audioExt)
        } else {
            val v = videoFile ?: throw IllegalStateException("No video stream found")
            muxer.muxVideoAndAudio(v, audioFile, outputFile)
        }
    }

    suspend fun downloadDashStream(
        mpdUrl: String,
        targetHeight: Int,
        headers: Map<String, String>,
        workDir: File,
        outputFile: File,
        audioOnly: Boolean,
        audioExt: String,
        cancelFlag: AtomicBoolean,
        preloadedText: String? = null,
        onProgress: (Float, String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        onProgress(3f, "Parsing DASH manifest...")
        val mpdText = preloadedText?.takeIf { "<MPD" in it } ?: fetchText(mpdUrl, headers)
        val dash = parseDash(mpdText, mpdUrl)
        if (dash.isDrm) throw IllegalStateException("Media stream is encrypted or DRM-protected.")

        val videoTrack = dash.videoTracks
            .sortedByDescending { it.height * 10_000_000L + it.bitrate }
            .let { list -> list.firstOrNull { it.height in 1..targetHeight } ?: list.firstOrNull() }
            ?: throw IllegalStateException("No video tracks found in DASH manifest.")

        val audioTrack = dash.audioTracks.maxByOrNull { it.bitrate }

        val videoFile = if (!audioOnly) {
            val dst = File(workDir, "dash_video.mp4")
            downloadDashTrack(videoTrack, headers, dst, cancelFlag) { pct, msg ->
                onProgress(5f + pct * 0.65f, "Video: $msg")
            }
            dst
        } else null

        val audioFile = if (audioTrack != null) {
            val dst = File(workDir, "dash_audio.m4a")
            downloadDashTrack(audioTrack, headers, dst, cancelFlag) { pct, msg ->
                val base = if (audioOnly) 10f else 72f
                val span = if (audioOnly) 80f else 20f
                onProgress(base + pct * (span / 100f), "Audio: $msg")
            }
            dst
        } else null

        onProgress(94f, "Muxing on-device...")
        if (audioOnly) {
            val src = audioFile ?: videoFile ?: throw IllegalStateException("No DASH audio track found")
            muxer.muxVideoAndAudio(src, null, outputFile, audioOnly = true, audioExt = audioExt)
        } else {
            muxer.muxVideoAndAudio(videoFile!!, audioFile, outputFile)
        }
    }

    private suspend fun downloadDashTrack(
        track: DashTrack,
        headers: Map<String, String>,
        destFile: File,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ) {
        if (track.segmentUrls.isEmpty()) {
            downloadDirectToFile(track.url, headers, destFile, cancelFlag) { pct ->
                onProgress(pct, "${pct.toInt()}%")
            }
            return
        }
        val hlsEquiv = ParsedHlsPlaylist(
            isMaster = false,
            isLive = false,
            isDrm = false,
            initUrl = track.initUrl,
            segments = track.segmentUrls.mapIndexed { idx, sUrl -> HlsSegment(url = sUrl, sequence = idx) }
        )
        downloadSegmentsConcurrent(hlsEquiv, headers, destFile, cancelFlag) { pct, done, total ->
            onProgress(pct, "$done/$total")
        }
    }

    fun parseHls(text: String, baseUrl: String): ParsedHlsPlaylist {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) }
        val isLive = !isMaster && !lines.any { it.startsWith("#EXT-X-ENDLIST", ignoreCase = true) }

        var isDrm = false
        val variants = mutableListOf<FormatOption>()
        val variantAudioGroups = mutableMapOf<String, String>()
        val audioRenditions = mutableListOf<AudioOption>()
        val audioGroupByUrl = mutableMapOf<String, Pair<String, Boolean>>()
        val subtitles = mutableListOf<SubtitleOption>()
        val segments = mutableListOf<HlsSegment>()

        var initUrl: String? = null
        var initByteRange: String? = null
        var keyMethod: String? = null
        var keyUri: String? = null
        var keyIv: ByteArray? = null
        var pendingByteRange: String? = null
        var mediaSeq = 0

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    mediaSeq = line.substringAfter(":").toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) -> {
                    val attrs = parseAttrs(line.substringAfter(":"))
                    val type = attrs["TYPE"]?.uppercase(Locale.US)
                    val uri = attrs["URI"]?.let { resolveUrl(baseUrl, it) }
                    val name = attrs["NAME"] ?: attrs["LANGUAGE"] ?: "Track"
                    val lang = attrs["LANGUAGE"]
                    val groupId = attrs["GROUP-ID"].orEmpty()
                    val isDef = attrs["DEFAULT"].equals("YES", ignoreCase = true)
                    if (type == "AUDIO" && uri != null) {
                        audioRenditions += AudioOption("hls_aud_${audioRenditions.size}", name, uri, lang)
                        audioGroupByUrl[uri] = groupId to isDef
                    } else if (type == "SUBTITLES" && uri != null) {
                        subtitles += SubtitleOption("hls_sub_${subtitles.size}", name, uri, lang)
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true) -> {
                    val attrs = parseAttrs(line.substringAfter(":"))
                    val nextUrl = lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                    if (nextUrl != null) {
                        val abs = resolveUrl(baseUrl, nextUrl)
                        attrs["AUDIO"]?.takeIf { it.isNotBlank() }?.let { variantAudioGroups[abs] = it }
                        val res = attrs["RESOLUTION"] ?: ""
                        val parts = res.split("x", "X")
                        val w = parts.getOrNull(0)?.toIntOrNull() ?: 0
                        val h = parts.getOrNull(1)?.toIntOrNull() ?: 0
                        val bw = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                        val label = when {
                            h >= 2160 -> "${h}p (4K)"
                            h >= 1080 -> "${h}p (Full HD)"
                            h > 0 -> "${h}p"
                            bw > 0 -> "${bw / 1000} kbps"
                            else -> "HLS Variant"
                        }
                        variants += FormatOption(
                            id = "hls_${h}_${variants.size}",
                            label = label,
                            selector = "bestvideo[height<=${h.coerceAtLeast(1080)}]+bestaudio/best",
                            height = h,
                            width = w,
                            bitrate = bw,
                            ext = "mp4",
                            directUrl = abs
                        )
                    }
                }
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val attrs = parseAttrs(line.substringAfter(":"))
                    attrs["URI"]?.let { initUrl = resolveUrl(baseUrl, it) }
                    initByteRange = attrs["BYTERANGE"]
                }
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val attrs = parseAttrs(line.substringAfter(":"))
                    keyMethod = attrs["METHOD"]?.uppercase(Locale.US)
                    if (keyMethod == "SAMPLE-AES" || keyMethod == "SAMPLE-AES-CTR") {
                        isDrm = true
                    }
                    keyUri = attrs["URI"]?.let { resolveUrl(baseUrl, it) }
                    keyIv = attrs["IV"]?.let { parseHexIv(it) }
                }
                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                    pendingByteRange = line.substringAfter(":")
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    var byteRange = pendingByteRange
                    pendingByteRange = null
                    var j = i + 1
                    while (j < lines.size && lines[j].startsWith("#")) {
                        if (lines[j].startsWith("#EXT-X-BYTERANGE:", ignoreCase = true)) {
                            byteRange = lines[j].substringAfter(":")
                        }
                        j++
                    }
                    val segLine = lines.getOrNull(j)
                    if (segLine != null && !segLine.startsWith("#")) {
                        segments += HlsSegment(
                            url = resolveUrl(baseUrl, segLine),
                            byteRange = byteRange,
                            keyMethod = keyMethod,
                            keyUri = keyUri,
                            keyIv = keyIv,
                            sequence = mediaSeq + segments.size
                        )
                        i = j
                    }
                }
            }
            i++
        }

        val sortedVariants = variants.sortedByDescending { it.height * 10_000_000L + it.bitrate }
        return ParsedHlsPlaylist(
            isMaster = isMaster,
            isLive = isLive,
            isDrm = isDrm,
            initUrl = initUrl,
            initByteRange = initByteRange,
            variants = sortedVariants,
            variantAudioGroups = variantAudioGroups,
            audioRenditions = audioRenditions,
            audioGroupByUrl = audioGroupByUrl,
            subtitles = subtitles,
            segments = segments
        )
    }

    fun parseDash(xmlText: String, baseUrl: String): ParsedDash {
        val videoTracks = mutableListOf<DashTrack>()
        val audioTracks = mutableListOf<DashTrack>()
        var isDrm = xmlText.contains("cenc:", ignoreCase = true) ||
            xmlText.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", ignoreCase = true)

        try {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
            val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlText.toByteArray()))
            val mpdEl = doc.documentElement
            val totalDurSec = parseIsoDurationSeconds(mpdEl?.getAttribute("mediaPresentationDuration"))

            val adaptNodes = doc.getElementsByTagName("AdaptationSet")
            for (i in 0 until adaptNodes.length) {
                val asEl = adaptNodes.item(i) as? Element ?: continue
                if (asEl.getElementsByTagName("ContentProtection").length > 0) {
                    val cp = asEl.getElementsByTagName("ContentProtection").item(0) as? Element
                    val scheme = cp?.getAttribute("schemeIdUri").orEmpty().lowercase(Locale.US)
                    if ("mp4protection" in scheme || "widevine" in scheme || "playready" in scheme) {
                        isDrm = true
                    }
                }

                val asMime = asEl.getAttribute("mimeType")
                val contentType = asEl.getAttribute("contentType")
                val repNodes = asEl.getElementsByTagName("Representation")
                for (r in 0 until repNodes.length) {
                    val rep = repNodes.item(r) as? Element ?: continue
                    val mime = rep.getAttribute("mimeType").ifBlank { asMime }
                    val isVideo = contentType == "video" || mime.startsWith("video/") || rep.hasAttribute("height")
                    val isAudio = contentType == "audio" || mime.startsWith("audio/")
                    if (!isVideo && !isAudio) continue

                    val width = rep.getAttribute("width").toIntOrNull() ?: 0
                    val height = rep.getAttribute("height").toIntOrNull() ?: 0
                    val bw = rep.getAttribute("bandwidth").toLongOrNull() ?: 0L
                    val repId = rep.getAttribute("id")

                    val baseEl = rep.getElementsByTagName("BaseURL").item(0) as? Element
                        ?: asEl.getElementsByTagName("BaseURL").item(0) as? Element
                    val rawBase = baseEl?.textContent?.trim()?.let { resolveUrl(baseUrl, it) } ?: baseUrl

                    var initSegUrl: String? = null
                    val segUrls = mutableListOf<String>()

                    // 1. Check <SegmentList>
                    val segList = (rep.getElementsByTagName("SegmentList").item(0)
                        ?: asEl.getElementsByTagName("SegmentList").item(0)) as? Element
                    if (segList != null) {
                        val initEl = segList.getElementsByTagName("Initialization").item(0) as? Element
                        initSegUrl = initEl?.getAttribute("sourceURL")?.let { resolveUrl(rawBase, it) }
                        val segUrlNodes = segList.getElementsByTagName("SegmentURL")
                        for (s in 0 until segUrlNodes.length) {
                            val mediaAttr = (segUrlNodes.item(s) as? Element)?.getAttribute("media")
                            if (!mediaAttr.isNullOrBlank()) {
                                segUrls += resolveUrl(rawBase, mediaAttr)
                            }
                        }
                    }

                    // 2. Check <SegmentTemplate> ($Number$ / $Time$ / <SegmentTimeline>)
                    if (segUrls.isEmpty()) {
                        val segTpl = (rep.getElementsByTagName("SegmentTemplate").item(0)
                            ?: asEl.getElementsByTagName("SegmentTemplate").item(0)) as? Element
                        if (segTpl != null) {
                            val initTpl = segTpl.getAttribute("initialization")
                            val mediaTpl = segTpl.getAttribute("media")
                            if (initTpl.isNotBlank()) {
                                initSegUrl = resolveUrl(rawBase, applyDashTemplate(initTpl, repId, bw, 0, 0L))
                            }
                            if (mediaTpl.isNotBlank()) {
                                val startNum = segTpl.getAttribute("startNumber").toIntOrNull() ?: 1
                                val timeline = segTpl.getElementsByTagName("SegmentTimeline").item(0) as? Element
                                if (timeline != null) {
                                    val sNodes = timeline.getElementsByTagName("S")
                                    var curTime = 0L
                                    var curNum = startNum
                                    for (si in 0 until sNodes.length) {
                                        val sEl = sNodes.item(si) as? Element ?: continue
                                        if (sEl.hasAttribute("t")) curTime = sEl.getAttribute("t").toLongOrNull() ?: curTime
                                        val d = sEl.getAttribute("d").toLongOrNull() ?: 0L
                                        val repeat = sEl.getAttribute("r").toIntOrNull() ?: 0
                                        for (rk in 0..repeat.coerceAtMost(5000)) {
                                            segUrls += resolveUrl(rawBase, applyDashTemplate(mediaTpl, repId, bw, curNum, curTime))
                                            curTime += d
                                            curNum++
                                        }
                                    }
                                } else {
                                    val timescale = segTpl.getAttribute("timescale").toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0
                                    val dur = segTpl.getAttribute("duration").toDoubleOrNull()?.takeIf { it > 0 }
                                    if (dur != null && totalDurSec > 0) {
                                        val segSec = dur / timescale
                                        val count = kotlin.math.ceil(totalDurSec / segSec).toInt().coerceIn(1, 5000)
                                        for (idx in 0 until count) {
                                            segUrls += resolveUrl(rawBase, applyDashTemplate(mediaTpl, repId, bw, startNum + idx, 0L))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val label = if (isVideo) {
                        if (height > 0) "${height}p (DASH)" else "DASH ${bw / 1000} kbps"
                    } else {
                        val lang = asEl.getAttribute("lang").takeIf { it.isNotBlank() } ?: "Default"
                        "Audio ($lang • ${bw / 1000} kbps)"
                    }

                    val track = DashTrack(
                        url = rawBase,
                        initUrl = initSegUrl,
                        segmentUrls = segUrls,
                        width = width,
                        height = height,
                        bitrate = bw,
                        mime = mime,
                        label = label
                    )
                    if (isVideo) videoTracks += track else audioTracks += track
                }
            }
        } catch (_: Exception) {
            val repRegex = Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)
            for (m in repRegex.findAll(xmlText)) {
                val attrs = m.groupValues[1]
                val body = m.groupValues[2]
                val base = Regex("""<BaseURL>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE)
                    .find(body)?.groupValues?.get(1)?.trim()?.replace("&amp;", "&") ?: continue
                val abs = resolveUrl(baseUrl, base)
                val h = Regex("height=\"(\\d+)\"").find(attrs)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val w = Regex("width=\"(\\d+)\"").find(attrs)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val bw = Regex("bandwidth=\"(\\d+)\"").find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val mime = Regex("mimeType=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1).orEmpty()
                if ("video" in mime || h > 0) {
                    videoTracks += DashTrack(abs, width = w, height = h, bitrate = bw, mime = mime, label = if (h > 0) "${h}p (DASH)" else "DASH")
                } else if ("audio" in mime) {
                    audioTracks += DashTrack(abs, bitrate = bw, mime = mime, label = "Audio (${bw / 1000} kbps)")
                }
            }
        }
        return ParsedDash(isDrm, videoTracks, audioTracks)
    }

    private fun applyDashTemplate(tpl: String, repId: String, bw: Long, num: Int, time: Long): String {
        return tpl
            .replace("\$RepresentationID\$", repId)
            .replace("\$Bandwidth\$", bw.toString())
            .replace("\$Number\$", num.toString())
            .replace("\$Time\$", time.toString())
            .replace(Regex("\\\$Number%0(\\d+)d\\\$")) { m ->
                val pad = m.groupValues[1].toIntOrNull() ?: 1
                num.toString().padStart(pad, '0')
            }
    }

    private fun parseIsoDurationSeconds(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val m = Regex("""PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?""", RegexOption.IGNORE_CASE).find(raw)
            ?: return 0.0
        val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val s = m.groupValues[3].toDoubleOrNull() ?: 0.0
        return h * 3600.0 + min * 60.0 + s
    }

    private fun parseVimeoMasterJson(
        masterUrl: String,
        jsonText: String,
        headers: Map<String, String>,
        pageUrl: String?,
        title: String
    ): DetectedStream? {
        return try {
            val root = JSONObject(jsonText)
            val baseResolved = root.optString("base_url").let {
                if (it.isNotBlank()) resolveUrl(masterUrl, it) else masterUrl
            }
            val videos = root.optJSONArray("video") ?: return null
            val audios = root.optJSONArray("audio")

            var bestAudioUrl: String? = null
            var bestAudioBw = 0L
            if (audios != null) {
                for (i in 0 until audios.length()) {
                    val a = audios.optJSONObject(i) ?: continue
                    val bw = a.optLong("bitrate", 0L)
                    if (bw >= bestAudioBw) {
                        bestAudioBw = bw
                        val segs = a.optJSONArray("segments")
                        if (segs == null || segs.length() == 0) {
                            a.optString("base_url").takeIf { it.isNotBlank() }?.let {
                                bestAudioUrl = resolveUrl(baseResolved, it)
                            }
                        }
                    }
                }
            }

            val hlsGuess = masterUrl.replace("master.json", "playlist.m3u8")
            val formats = mutableListOf<FormatOption>()
            for (i in 0 until videos.length()) {
                val v = videos.optJSONObject(i) ?: continue
                val h = v.optInt("height", 0)
                val w = v.optInt("width", 0)
                val bw = v.optLong("bitrate", 0L)
                if (h > 0) {
                    formats += FormatOption(
                        id = "vimeo_${h}_$i",
                        label = "${h}p (Vimeo)",
                        selector = "bestvideo[height<=$h]+bestaudio/best[height<=$h]/best",
                        height = h,
                        width = w,
                        bitrate = bw,
                        ext = "mp4",
                        directUrl = hlsGuess
                    )
                }
            }
            val deduped = formats.distinctBy { it.height }.sortedByDescending { it.height }
            DetectedStream(
                id = Protocol.generateMediaId("vimeo", hlsGuess),
                url = hlsGuess,
                pageUrl = pageUrl,
                title = title,
                type = StreamType.VIMEO,
                headers = headers,
                formats = deduped.ifEmpty {
                    listOf(FormatOption("vimeo_best", "Best Vimeo → MP4", "bestvideo+bestaudio/best", directUrl = hlsGuess))
                },
                audioUrl = bestAudioUrl,
                qualityLabel = deduped.firstOrNull()?.label ?: "Vimeo",
                parsed = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun downloadSegmentsConcurrent(
        playlist: ParsedHlsPlaylist,
        headers: Map<String, String>,
        destFile: File,
        cancelFlag: AtomicBoolean,
        onProgress: (pct: Float, done: Int, total: Int) -> Unit
    ) = coroutineScope {
        val total = playlist.segments.size
        val segDir = File(destFile.parentFile, "${destFile.nameWithoutExtension}_segs").apply { mkdirs() }
        val initFile = playlist.initUrl?.let { initU ->
            val f = File(segDir, "init.bin")
            val bytes = fetchBytes(initU, headers, playlist.initByteRange)
            f.writeBytes(bytes)
            f
        }

        val keyCache = HashMap<String, ByteArray>()
        val completed = AtomicInteger(0)
        val semaphore = Semaphore(8)

        val segFiles = playlist.segments.mapIndexed { idx, seg ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    if (cancelFlag.get()) throw InterruptedException("Cancelled")
                    val out = File(segDir, "seg_%06d.bin".format(idx))
                    var data = fetchBytesWithRetry(seg.url, headers, seg.byteRange, cancelFlag)
                    if (seg.keyMethod == "AES-128" && seg.keyUri != null) {
                        val key = synchronized(keyCache) {
                            keyCache[seg.keyUri]
                        } ?: fetchBytes(seg.keyUri, headers, null).also { fetched ->
                            synchronized(keyCache) { keyCache[seg.keyUri] = fetched }
                        }
                        val iv = seg.keyIv ?: sequenceToIv(seg.sequence)
                        data = decryptAes128(data, key, iv)
                    }
                    out.writeBytes(data)
                    val done = completed.incrementAndGet()
                    val pct = (done * 100f / total.coerceAtLeast(1)).coerceIn(0f, 100f)
                    onProgress(pct, done, total)
                    out
                }
            }
        }.awaitAll()

        FileOutputStream(destFile).use { out ->
            initFile?.let { f -> f.inputStream().use { it.copyTo(out) } }
            for (sf in segFiles) {
                sf.inputStream().use { it.copyTo(out) }
            }
        }
        runCatching { segDir.deleteRecursively() }
    }

    fun downloadDirectToFile(
        url: String,
        headers: Map<String, String>,
        destFile: File,
        cancelFlag: AtomicBoolean,
        onProgress: ((Float) -> Unit)? = null
    ): File {
        val builder = applyHeadersWithCookies(Request.Builder().url(url), url, headers)
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("Empty body")
            val total = body.contentLength()
            var received = 0L
            body.byteStream().use { input ->
                FileOutputStream(destFile).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelFlag.get()) throw InterruptedException("Cancelled")
                        val read = input.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        received += read
                        if (total > 0 && onProgress != null) {
                            onProgress((received * 100f / total).coerceIn(0f, 100f))
                        }
                    }
                }
            }
        }
        return destFile
    }

    private fun fetchHlsTextValidated(url: String, headers: Map<String, String>): String {
        val text = fetchText(url, headers)
        val trimmed = text.trimStart()
        if (!trimmed.startsWith("#EXTM3U", ignoreCase = true)) {
            val preview = trimmed.replace(Regex("""\s+"""), " ").take(60)
            throw IllegalStateException("Site blocked HLS playlist (non-M3U8 response: $preview)")
        }
        return text
    }

    private fun fetchText(url: String, headers: Map<String, String>): String {
        val builder = applyHeadersWithCookies(Request.Builder().url(url), url, headers)
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching manifest")
            return resp.body?.string() ?: throw IllegalStateException("Empty manifest response")
        }
    }

    private fun fetchBytesWithRetry(
        url: String,
        headers: Map<String, String>,
        byteRange: String?,
        cancelFlag: AtomicBoolean
    ): ByteArray {
        var lastErr: Exception? = null
        for (attempt in 0 until 3) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            try {
                return fetchBytes(url, headers, byteRange)
            } catch (e: Exception) {
                lastErr = e
                Thread.sleep(250L * (attempt + 1))
            }
        }
        throw lastErr ?: IllegalStateException("Segment download failed")
    }

    private fun fetchBytes(url: String, headers: Map<String, String>, byteRange: String?): ByteArray {
        if (url.startsWith("data:", ignoreCase = true)) {
            val comma = url.indexOf(',')
            if (comma > 0) {
                val b64 = url.substring(comma + 1)
                return android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            }
        }
        val builder = applyHeadersWithCookies(Request.Builder().url(url), url, headers)
        parseHlsByteRangeHeader(byteRange)?.let { builder.header("Range", it) }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} on segment")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun applyHeadersWithCookies(
        builder: Request.Builder,
        url: String,
        headers: Map<String, String>
    ): Request.Builder {
        var hasUa = false
        headers.forEach { (k, v) ->
            if (!k.equals("cookie", ignoreCase = true) && v.isNotBlank()) {
                if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                builder.header(k, v)
            }
        }
        if (!hasUa) {
            builder.header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        }
        // Attach WebView session cookies on demand for protected manifests/segments (never persisted)
        if ("googlevideo.com" !in url.lowercase(Locale.US)) {
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            if (!cookie.isNullOrBlank()) {
                builder.header("Cookie", cookie)
            } else {
                val ref = headers["Referer"] ?: headers["referer"]
                if (!ref.isNullOrBlank()) {
                    val refCookie = runCatching { CookieManager.getInstance().getCookie(ref) }.getOrNull()
                    if (!refCookie.isNullOrBlank()) builder.header("Cookie", refCookie)
                }
            }
        }
        return builder
    }

    private fun parseHlsByteRangeHeader(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split("@")
        val len = parts[0].toLongOrNull() ?: return null
        val offset = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        return "bytes=$offset-${offset + len - 1}"
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun sequenceToIv(seq: Int): ByteArray {
        val iv = ByteArray(16)
        iv[12] = ((seq ushr 24) and 0xFF).toByte()
        iv[13] = ((seq ushr 16) and 0xFF).toByte()
        iv[14] = ((seq ushr 8) and 0xFF).toByte()
        iv[15] = (seq and 0xFF).toByte()
        return iv
    }

    private fun parseHexIv(raw: String): ByteArray {
        val clean = raw.removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32)
        return ByteArray(16) { idx -> clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte() }
    }

    private fun parseAttrs(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val regex = Regex("""([A-Z0-9-]+)=("([^"]*)"|[^,]*)""")
        for (m in regex.findAll(raw)) {
            val k = m.groupValues[1]
            val v = if (m.groupValues[3].isNotEmpty() || m.groupValues[2].startsWith("\"")) m.groupValues[3] else m.groupValues[2]
            map[k] = v
        }
        return map
    }

    private fun resolveUrl(base: String, ref: String): String {
        if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true) || ref.startsWith("data:", ignoreCase = true)) {
            return ref
        }
        return try {
            URL(URL(base), ref).toString()
        } catch (_: Exception) {
            Uri.parse(base).buildUpon().path(ref).build().toString()
        }
    }
}
