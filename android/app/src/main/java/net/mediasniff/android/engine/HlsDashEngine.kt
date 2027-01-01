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
import okhttp3.Dispatcher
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
        .dispatcher(Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 16
        })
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
        val segments: List<HlsSegment> = emptyList(),
        val totalDurationSec: Long = 0L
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
        val audioTracks: List<DashTrack> = emptyList(),
        val durationSec: Long = 0L
    )

    suspend fun parseManifestToStream(
        manifestUrl: String,
        headers: Map<String, String> = emptyMap(),
        pageUrl: String? = null,
        titleHint: String? = null,
        preloadedContent: String? = null
    ): DetectedStream? = withContext(Dispatchers.IO) {
        val cleanManifestUrl = manifestUrl.replace("\\u0026", "&").replace("\\/", "/")
        val text = preloadedContent?.takeIf { it.isNotBlank() }
            ?: runCatching { fetchText(cleanManifestUrl, headers) }.getOrNull()
            ?: return@withContext null

        val lowerUrl = cleanManifestUrl.lowercase(Locale.US)
        val trimmed = text.trimStart()
        val cleanTitle = SmartName.bestDisplayTitle(titleHint, cleanManifestUrl, pageUrl)

        when {
            lowerUrl.contains("master.json") || trimmed.startsWith("{") -> {
                parseVimeoMasterJson(cleanManifestUrl, text, headers, pageUrl, cleanTitle)
            }
            trimmed.startsWith("#EXTM3U") || lowerUrl.contains(".m3u8") -> {
                val parsed = parseHls(text, cleanManifestUrl)
                val firstSegLower = parsed.segments.firstOrNull()?.url?.lowercase(Locale.US).orEmpty()
                val looksAudioOnlyHls = !parsed.isMaster && parsed.variants.isEmpty() && (
                    Regex("""(\.|/|_|-)(aac|m4a|mp3|opus|audio)(/|_|\.|=|\?|#|$)""", RegexOption.IGNORE_CASE).containsMatchIn(lowerUrl) ||
                        Regex("""\.(aac|m4a|mp3|opus)(\?|#|$)""", RegexOption.IGNORE_CASE).containsMatchIn(firstSegLower)
                    )
                val defaultAudioUrl = parsed.audioRenditions.firstOrNull()?.url
                    ?: if (looksAudioOnlyHls) cleanManifestUrl else null
                val effectiveAudioRenditions = if (looksAudioOnlyHls && parsed.audioRenditions.isEmpty()) {
                    listOf(AudioOption("hls_aud_self", cleanTitle.ifBlank { "HLS Audio" }, cleanManifestUrl))
                } else {
                    parsed.audioRenditions
                }
                val uniqueVariants = parsed.variants
                    .sortedByDescending { it.height * 10_000_000L + it.bitrate }
                    .distinctBy { if (it.height > 0) "h_${it.height}" else "b_${it.bitrate}_${it.directUrl}" }
                    .map { v ->
                        val desiredGroup = v.directUrl?.let { parsed.variantAudioGroups[it] }
                        val matchedAudio = effectiveAudioRenditions.firstOrNull { aud ->
                            val meta = parsed.audioGroupByUrl[aud.url]
                            desiredGroup != null && meta?.first == desiredGroup && meta.second
                        }?.url ?: effectiveAudioRenditions.firstOrNull { aud ->
                            val meta = parsed.audioGroupByUrl[aud.url]
                            desiredGroup != null && meta?.first == desiredGroup
                        }?.url ?: defaultAudioUrl
                        v.copy(audioUrl = matchedAudio)
                    }
                var hlsDuration = parsed.totalDurationSec
                if (hlsDuration <= 0L && parsed.isMaster && uniqueVariants.isNotEmpty()) {
                    val sampleUrl = uniqueVariants.lastOrNull()?.directUrl
                    if (!sampleUrl.isNullOrBlank()) {
                        hlsDuration = runCatching {
                            parseHls(fetchText(sampleUrl, headers), sampleUrl).totalDurationSec
                        }.getOrDefault(0L)
                    }
                }
                val variantsWithSize = (if (uniqueVariants.isNotEmpty()) {
                    uniqueVariants
                } else if (looksAudioOnlyHls) {
                    emptyList()
                } else {
                    listOf(
                        FormatOption(
                            id = "hls_best",
                            label = if (parsed.isLive) "Live HLS → MP4" else "Best HLS → MP4",
                            selector = "bestvideo+bestaudio/best",
                            directUrl = cleanManifestUrl,
                            audioUrl = defaultAudioUrl,
                            ext = "mp4"
                        )
                    )
                }).map { v ->
                    val est = if (hlsDuration > 0L && v.bitrate > 0L && v.estimatedBytes <= 0L) {
                        ((v.bitrate + 128_000L) * hlsDuration / 8L)
                    } else v.estimatedBytes
                    v.copy(estimatedBytes = est)
                }
                val formats = variantsWithSize + listOf(
                    FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = defaultAudioUrl ?: cleanManifestUrl),
                    FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true, directUrl = defaultAudioUrl ?: cleanManifestUrl)
                )
                DetectedStream(
                    id = Protocol.generateMediaId("hls", cleanManifestUrl),
                    url = cleanManifestUrl,
                    pageUrl = pageUrl,
                    title = cleanTitle,
                    type = StreamType.HLS,
                    durationSec = hlsDuration,
                    headers = headers,
                    formats = formats,
                    audioRenditions = effectiveAudioRenditions,
                    subtitles = parsed.subtitles,
                    audioUrl = defaultAudioUrl,
                    cachedManifestContent = if (parsed.isMaster) text else null,
                    qualityLabel = variantsWithSize.firstOrNull()?.label ?: if (looksAudioOnlyHls) "HLS Audio" else "HLS",
                    isDrm = parsed.isDrm,
                    isLive = parsed.isLive,
                    parsed = true
                )
            }
            trimmed.contains("<MPD") || lowerUrl.contains(".mpd") -> {
                val dash = parseDash(text, cleanManifestUrl)
                val bestAudioTrack = dash.audioTracks.maxByOrNull { it.bitrate }
                val defaultAudio = bestAudioTrack?.url
                val audBw = bestAudioTrack?.bitrate ?: 128_000L
                val variants = dash.videoTracks
                    .sortedByDescending { it.height * 10_000_000L + it.bitrate }
                    .distinctBy { if (it.height > 0) "h_${it.height}" else "b_${it.bitrate}" }
                    .mapIndexed { idx, v ->
                        val est = if (dash.durationSec > 0L && v.bitrate > 0L) {
                            ((v.bitrate + audBw) * dash.durationSec / 8L)
                        } else 0L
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
                            audioUrl = defaultAudio,
                            estimatedBytes = est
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
                    FormatOption("dash_best", "Best DASH → MP4", "bestvideo+bestaudio/best", ext = "mp4", isDash = true, directUrl = cleanManifestUrl, audioUrl = defaultAudio)
                )) + listOf(
                    FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = defaultAudio ?: cleanManifestUrl)
                )
                DetectedStream(
                    id = Protocol.generateMediaId("dash", cleanManifestUrl),
                    url = cleanManifestUrl,
                    pageUrl = pageUrl,
                    title = cleanTitle,
                    type = StreamType.DASH,
                    durationSec = dash.durationSec,
                    headers = headers,
                    formats = allFormats,
                    audioRenditions = audioOptions,
                    audioUrl = defaultAudio,
                    cachedManifestContent = text,
                    qualityLabel = variants.firstOrNull()?.label ?: "DASH",
                    isDrm = dash.isDrm,
                    parsed = true
                )
            }
            else -> null
        }
    }

    suspend fun downloadSubtitleFiles(
        subtitles: List<SubtitleOption>,
        headers: Map<String, String>,
        subDir: File,
        cancelFlag: AtomicBoolean? = null
    ): List<OnDeviceMuxer.MuxSubtitleTrack> = withContext(Dispatchers.IO) {
        if (subtitles.isEmpty()) return@withContext emptyList()
        subDir.mkdirs()
        val out = mutableListOf<OnDeviceMuxer.MuxSubtitleTrack>()
        for ((idx, sub) in subtitles.withIndex()) {
            if (cancelFlag?.get() == true) break
            val url = sub.url
            if (url.isBlank()) continue
            runCatching {
                val rawText = if (url.contains(".m3u8", ignoreCase = true)) {
                    val m3u8Text = fetchText(url, headers)
                    val parsed = parseHls(m3u8Text, url)
                    val sb = StringBuilder("WEBVTT\n\n")
                    for (seg in parsed.segments) {
                        if (cancelFlag?.get() == true) break
                        val segTxt = fetchText(seg.url, headers)
                            .replace(Regex("""^WEBVTT.*[\r\n]*""", RegexOption.IGNORE_CASE), "")
                            .replace(Regex("""^X-TIMESTAMP-MAP.*[\r\n]*""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)), "")
                            .trim()
                        if (segTxt.isNotEmpty()) sb.append(segTxt).append("\n\n")
                    }
                    sb.toString()
                } else {
                    fetchText(url, headers)
                }
                if (rawText.isNotBlank()) {
                    val normalizedSrt = normalizeAndDeduplicateSubtitlesToSrt(rawText)
                    val ext = if (normalizedSrt != null) "srt" else if (rawText.trimStart().startsWith("WEBVTT", ignoreCase = true) || sub.ext.equals("vtt", ignoreCase = true)) "vtt" else "srt"
                    val f = File(subDir, "sub_$idx.$ext")
                    f.writeText(normalizedSrt ?: rawText, Charsets.UTF_8)
                    out += OnDeviceMuxer.MuxSubtitleTrack(
                        file = f,
                        language = sub.language ?: "und",
                        title = sub.label
                    )
                }
            }
        }
        out
    }

    private fun parseSubtitleTimeMs(raw: String): Long? {
        val clean = raw.trim().replace(',', '.')
        val parts = clean.split(':')
        return runCatching {
            when (parts.size) {
                3 -> ((parts[0].toLong() * 3600L) + (parts[1].toLong() * 60L)) * 1000L + kotlin.math.round(parts[2].toDouble() * 1000.0).toLong()
                2 -> (parts[0].toLong() * 60L) * 1000L + kotlin.math.round(parts[1].toDouble() * 1000.0).toLong()
                else -> kotlin.math.round(clean.toDouble() * 1000.0).toLong()
            }
        }.getOrNull()
    }

    private fun formatSrtTimestamp(ms: Long): String {
        val total = ms.coerceAtLeast(0L)
        val hours = total / 3_600_000L
        val mins = (total % 3_600_000L) / 60_000L
        val secs = (total % 60_000L) / 1_000L
        val millis = total % 1_000L
        return String.format(java.util.Locale.US, "%02d:%02d:%02d,%03d", hours, mins, secs, millis)
    }

    private fun normalizeAndDeduplicateSubtitlesToSrt(rawText: String): String? {
        val trimmed = rawText.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty() || trimmed.startsWith("<")) return null
        val blocks = trimmed.replace("\r\n", "\n").replace("\r", "\n").split(Regex("\n{2,}"))
        data class Cue(var startMs: Long, var endMs: Long, var text: String)

        val timingRe = Regex("""(\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3}\s*-->\s*(\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3}""")
        val inlineTimeRe = Regex("""<\d{1,2}:\d{2}(?::\d{2})?[.,]\d{1,3}>""")
        val htmlTagRe = Regex("""</?[a-z][^>]*>""", RegexOption.IGNORE_CASE)

        val parsed = mutableListOf<Cue>()
        for (block in blocks) {
            val lines = block.split('\n').map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            if (Regex("""^(WEBVTT|NOTE|STYLE|REGION)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lines[0])) continue
            val timingIdx = (0 until minOf(lines.size, 3)).firstOrNull { lines[it].contains("-->") } ?: continue
            val m = timingRe.find(lines[timingIdx]) ?: continue
            val sep = m.value.split("-->")
            if (sep.size != 2) continue
            val startMs = parseSubtitleTimeMs(sep[0]) ?: continue
            val endMs = parseSubtitleTimeMs(sep[1]) ?: continue
            if (endMs <= startMs) continue

            val cleanLines = lines.drop(timingIdx + 1)
                .joinToString("\n")
                .replace(inlineTimeRe, "")
                .replace(htmlTagRe, "")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            val dedupLines = mutableListOf<String>()
            for (line in cleanLines) {
                if (dedupLines.isEmpty() || dedupLines.last() != line) {
                    dedupLines += line
                }
            }
            if (dedupLines.isNotEmpty()) {
                parsed += Cue(startMs, endMs, dedupLines.joinToString("\n"))
            }
        }
        if (parsed.isEmpty()) return null
        parsed.sortWith(compareBy<Cue> { it.startMs }.thenBy { it.endMs })

        val cleaned = mutableListOf<Cue>()
        for (cur in parsed) {
            var mergedActive = false
            val scanFloor = maxOf(0, cleaned.size - 16)
            for (i in (cleaned.size - 1) downTo scanFloor) {
                val active = cleaned[i]
                if (active.endMs + 20L >= cur.startMs && active.text == cur.text) {
                    active.endMs = maxOf(active.endMs, cur.endMs)
                    mergedActive = true
                    break
                }
            }
            if (mergedActive) continue

            val prev = cleaned.lastOrNull()
            if (prev != null) {
                val prevLines = prev.text.split('\n')
                val curLines = cur.text.split('\n').toMutableList()
                val prevLast = prevLines.last()
                if ((cur.endMs - cur.startMs) <= 150L && curLines.size == 1 && curLines[0] == prevLast && cur.startMs <= prev.endMs + 50L) {
                    prev.endMs = maxOf(prev.endMs, cur.endMs)
                    continue
                }
                if (curLines.size > 1 && curLines[0] == prevLast && cur.startMs <= prev.endMs + 100L) {
                    curLines.removeAt(0)
                    cur.text = curLines.joinToString("\n").trim()
                    if (cur.text.isEmpty()) continue
                }
                if (cur.startMs < prev.endMs && (prev.endMs - cur.startMs) <= 150L) {
                    prev.endMs = cur.startMs
                }
            }
            if (cur.endMs > cur.startMs && cur.text.isNotBlank()) {
                cleaned += cur
            }
        }
        if (cleaned.isEmpty()) return null

        return buildString {
            cleaned.forEachIndexed { i, cue ->
                append(i + 1).append('\n')
                append(formatSrtTimestamp(cue.startMs)).append(" --> ").append(formatSrtTimestamp(cue.endMs)).append('\n')
                append(cue.text).append("\n\n")
            }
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
        masterPlaylistUrl: String? = null,
        preferredAudioId: String? = null,
        selectedAudios: List<AudioOption> = emptyList(),
        subtitleTracks: List<OnDeviceMuxer.MuxSubtitleTrack> = emptyList(),
        embedMkv: Boolean = false,
        onProgress: (Float, String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        if (playlistUrl.contains("master.json", ignoreCase = true) || preloadedText?.trimStart()?.startsWith("{") == true) {
            return@withContext downloadVimeoMasterJson(
                masterUrl = masterPlaylistUrl ?: playlistUrl,
                targetHeight = targetHeight,
                headers = headers,
                workDir = workDir,
                outputFile = outputFile,
                audioOnly = audioOnly,
                audioExt = audioExt,
                cancelFlag = cancelFlag,
                preloadedText = preloadedText,
                preferredAudioId = preferredAudioId,
                selectedAudios = selectedAudios,
                subtitleTracks = subtitleTracks,
                embedMkv = embedMkv,
                onProgress = onProgress
            )
        }

        onProgress(2f, "Parsing HLS playlist...")

        val preloadedIsMaster = preloadedText?.contains("#EXT-X-STREAM-INF", ignoreCase = true) == true
        var currentUrl = if (preloadedIsMaster && !masterPlaylistUrl.isNullOrBlank()) masterPlaylistUrl else playlistUrl
        val rootText = preloadedText?.takeIf {
            it.trimStart().startsWith("#EXTM3U", ignoreCase = true) &&
                (!preloadedIsMaster || masterPlaylistUrl.isNullOrBlank() || currentUrl == masterPlaylistUrl)
        } ?: fetchHlsTextValidated(currentUrl, headers)
        var currentParsed = parseHls(rootText, currentUrl)
        val muteAudio = selectedAudios.any { it.url == "__NONE__" }
        var pickedAudioUrl = if (muteAudio) null else audioPlaylistUrl
        var extraAudioList = if (muteAudio) emptyList() else selectedAudios.filter { it.url.isNotBlank() && it.url != "__NONE__" }
        var hops = 0

        while (currentParsed.isMaster && currentParsed.variants.isNotEmpty() && hops < 3) {
            if (currentParsed.isDrm) throw IllegalStateException("Media stream is encrypted or DRM-protected (SAMPLE-AES).")
            val sortedVariants = currentParsed.variants
                .filter { !it.isAudioOnly }
                .sortedByDescending { it.height * 10_000_000L + it.bitrate }
            val pickedVariant = sortedVariants.firstOrNull { it.directUrl == playlistUrl }
                ?: sortedVariants.firstOrNull { it.height in 1..targetHeight }
                ?: sortedVariants.first()
            val nextUrl = pickedVariant.directUrl ?: break

            if (!muteAudio && pickedAudioUrl == null && currentParsed.audioRenditions.isNotEmpty()) {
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
                val scaled = if (pickedAudioUrl != null || extraAudioList.isNotEmpty()) 5f + pct * 0.58f else 5f + pct * 0.85f
                onProgress(scaled, "Video segments $done/$total (${pct.toInt()}%)")
            }
            rawVideo
        } else null

        val wantMkv = !audioOnly && (embedMkv || extraAudioList.size > 1 || subtitleTracks.isNotEmpty() || outputFile.extension.equals("mkv", ignoreCase = true))

        if (!audioOnly && wantMkv) {
            val resolvedAudioTargets = if (extraAudioList.isNotEmpty()) {
                extraAudioList
            } else if (!pickedAudioUrl.isNullOrBlank()) {
                listOf(AudioOption("hls_aud_0", "Audio 1", pickedAudioUrl))
            } else {
                emptyList()
            }
            val downloadedAudios = mutableListOf<OnDeviceMuxer.MuxAudioTrack>()
            for ((aIdx, audOpt) in resolvedAudioTargets.withIndex()) {
                if (cancelFlag.get()) throw InterruptedException("Cancelled")
                onProgress(66f + (aIdx * 20f / resolvedAudioTargets.size.coerceAtLeast(1)), "Downloading audio (${audOpt.label})...")
                val aFile = fetchAudioPlaylistOrDirect(
                    targetUrl = audOpt.url,
                    headers = headers,
                    workDir = File(workDir, "aud_$aIdx"),
                    audioOnly = false,
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
                if (aFile != null && aFile.exists()) {
                    downloadedAudios += OnDeviceMuxer.MuxAudioTrack(
                        file = aFile,
                        language = audOpt.language ?: "und",
                        title = audOpt.label
                    )
                }
            }
            val mkvOut = if (outputFile.extension.equals("mkv", ignoreCase = true)) {
                outputFile
            } else {
                File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.mkv")
            }
            onProgress(94f, "Muxing MKV on-device...")
            return@withContext muxer.muxMkv(videoFile!!, downloadedAudios, subtitleTracks, mkvOut, cancelFlag)
        }

        val audioFile = if ((!muteAudio && pickedAudioUrl != null) || audioOnly) {
            val targetAudioUrl = extraAudioList.firstOrNull()?.url ?: pickedAudioUrl ?: currentUrl
            onProgress(if (audioOnly) 10f else 72f, "Downloading HLS audio...")
            fetchAudioPlaylistOrDirect(
                targetUrl = targetAudioUrl,
                headers = headers,
                workDir = workDir,
                audioOnly = audioOnly,
                cancelFlag = cancelFlag,
                onProgress = onProgress
            )
        } else null

        onProgress(94f, "Muxing on-device...")
        if (audioOnly) {
            val src = audioFile ?: videoFile ?: throw IllegalStateException("No audio stream found")
            muxer.muxVideoAndAudio(src, null, outputFile, audioOnly = true, audioExt = audioExt, cancelFlag = cancelFlag)
        } else {
            val v = videoFile ?: throw IllegalStateException("No video stream found")
            muxer.muxVideoAndAudio(v, audioFile, outputFile, cancelFlag = cancelFlag)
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
        audioTrackUrl: String? = null,
        selectedAudios: List<AudioOption> = emptyList(),
        subtitleTracks: List<OnDeviceMuxer.MuxSubtitleTrack> = emptyList(),
        embedMkv: Boolean = false,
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

        val muteAudio = selectedAudios.any { it.url == "__NONE__" }
        val activeSelAudios = if (muteAudio) emptyList() else selectedAudios.filter { it.url.isNotBlank() && it.url != "__NONE__" }
        val audioTrack = if (muteAudio) {
            null
        } else {
            val desiredUrl = activeSelAudios.firstOrNull()?.url ?: audioTrackUrl
            desiredUrl?.let { desired -> dash.audioTracks.firstOrNull { it.url == desired } }
                ?: dash.audioTracks.maxByOrNull { it.bitrate }
        }

        val videoFile = if (!audioOnly) {
            val dst = File(workDir, "dash_video.mp4")
            downloadDashTrack(videoTrack, headers, dst, cancelFlag) { pct, msg ->
                onProgress(5f + pct * 0.60f, "Video: $msg")
            }
            dst
        } else null

        val wantMkv = !audioOnly && (embedMkv || activeSelAudios.size > 1 || subtitleTracks.isNotEmpty() || outputFile.extension.equals("mkv", ignoreCase = true))
        if (!audioOnly && wantMkv) {
            val targets = if (activeSelAudios.isNotEmpty()) {
                activeSelAudios.mapNotNull { opt ->
                    val tr = dash.audioTracks.firstOrNull { it.url == opt.url } ?: audioTrack
                    tr?.let { opt to it }
                }
            } else if (audioTrack != null) {
                listOf(AudioOption("dash_aud_0", audioTrack.label, audioTrack.url) to audioTrack)
            } else emptyList()

            val downloadedAudios = mutableListOf<OnDeviceMuxer.MuxAudioTrack>()
            for ((idx, pair) in targets.withIndex()) {
                val (opt, tr) = pair
                val dst = File(workDir, "dash_audio_$idx.m4a")
                downloadDashTrack(tr, headers, dst, cancelFlag) { pct, msg ->
                    onProgress(68f + (idx * 22f / targets.size.coerceAtLeast(1)) + pct * 0.10f, "Audio: $msg")
                }
                downloadedAudios += OnDeviceMuxer.MuxAudioTrack(dst, opt.language ?: "und", opt.label)
            }
            val mkvOut = if (outputFile.extension.equals("mkv", ignoreCase = true)) outputFile else File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.mkv")
            onProgress(94f, "Muxing MKV on-device...")
            return@withContext muxer.muxMkv(videoFile!!, downloadedAudios, subtitleTracks, mkvOut, cancelFlag)
        }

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
            muxer.muxVideoAndAudio(src, null, outputFile, audioOnly = true, audioExt = audioExt, cancelFlag = cancelFlag)
        } else {
            muxer.muxVideoAndAudio(videoFile!!, audioFile, outputFile, cancelFlag = cancelFlag)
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
        var totalDurationSecAccum = 0.0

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
                        audioRenditions += AudioOption("hls_aud_${audioRenditions.size}", name, uri, lang, isDefault = isDef)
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
                    val segDur = line.substringAfter(":").substringBefore(",").trim().toDoubleOrNull() ?: 0.0
                    if (segDur > 0.0) totalDurationSecAccum += segDur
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
            segments = segments,
            totalDurationSec = kotlin.math.round(totalDurationSecAccum).toLong()
        )
    }

    fun parseDash(xmlText: String, baseUrl: String): ParsedDash {
        val videoTracks = mutableListOf<DashTrack>()
        val audioTracks = mutableListOf<DashTrack>()
        var parsedDurationSec = 0L
        var isDrm = xmlText.contains("cenc:", ignoreCase = true) ||
            xmlText.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", ignoreCase = true)

        try {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
            val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlText.toByteArray()))
            val mpdEl = doc.documentElement
            val totalDurSec = parseIsoDurationSeconds(mpdEl?.getAttribute("mediaPresentationDuration"))
            parsedDurationSec = kotlin.math.round(totalDurSec).toLong()

            val periodNodes = doc.getElementsByTagName("Period")
            val chosenPeriod: Element? = if (periodNodes.length > 1) {
                var bestP: Element? = null
                var bestScore = -1.0
                for (pi in 0 until periodNodes.length) {
                    val pEl = periodNodes.item(pi) as? Element ?: continue
                    val pDur = parseIsoDurationSeconds(pEl.getAttribute("duration"))
                    val repCount = pEl.getElementsByTagName("Representation").length
                    val score = if (repCount > 0) (pDur + repCount * 0.01) else -1.0
                    if (score > bestScore) {
                        bestScore = score
                        bestP = pEl
                    }
                }
                bestP
            } else {
                periodNodes.item(0) as? Element
            }
            if (parsedDurationSec <= 0L) {
                val pDur = parseIsoDurationSeconds(chosenPeriod?.getAttribute("duration"))
                if (pDur > 0.0) parsedDurationSec = kotlin.math.round(pDur).toLong()
            }

            val mpdBaseEl = (chosenPeriod?.let {
                (0 until it.childNodes.length).asSequence()
                    .mapNotNull { idx -> it.childNodes.item(idx) as? Element }
                    .firstOrNull { el -> el.tagName.equals("BaseURL", ignoreCase = true) }
            } ?: (0 until (mpdEl?.childNodes?.length ?: 0)).asSequence()
                .mapNotNull { idx -> mpdEl?.childNodes?.item(idx) as? Element }
                .firstOrNull { el -> el.tagName.equals("BaseURL", ignoreCase = true) })
            val periodBaseUrl = mpdBaseEl?.textContent?.trim()?.let { resolveUrl(baseUrl, it) } ?: baseUrl

            val adaptNodes = (chosenPeriod ?: doc.documentElement).getElementsByTagName("AdaptationSet")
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
                    val rawBase = baseEl?.textContent?.trim()?.let { resolveUrl(periodBaseUrl, it) } ?: periodBaseUrl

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
        return ParsedDash(isDrm, videoTracks, audioTracks, parsedDurationSec)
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
            val clipId = root.optString("clip_id").takeIf { it.isNotBlank() }
            val videos = root.optJSONArray("video") ?: return null
            val audios = root.optJSONArray("audio")

            val audioOptions = mutableListOf<AudioOption>()
            if (audios != null) {
                for (i in 0 until audios.length()) {
                    val a = audios.optJSONObject(i) ?: continue
                    val bw = a.optLong("avg_bitrate", a.optLong("bitrate", 0L))
                    val aid = a.optString("id").ifBlank { "audio_$i" }
                    audioOptions += AudioOption(
                        id = "vimeo_aud_$i",
                        label = "Audio (${bw / 1000} kbps)",
                        url = masterUrl,
                        language = aid,
                        bitrate = bw,
                        isDash = true
                    )
                }
            }
            val bestAudioBw = audioOptions.maxByOrNull { it.bitrate }?.bitrate ?: 0L
            val hasAudio = audioOptions.isNotEmpty()

            val vimeoDur = kotlin.math.round(
                root.optDouble("duration", 0.0).takeIf { !it.isNaN() && it > 0 }
                    ?: (0 until videos.length()).firstNotNullOfOrNull { idx ->
                        videos.optJSONObject(idx)?.optDouble("duration", 0.0)?.takeIf { !it.isNaN() && it > 0 }
                    }
                    ?: 0.0
            ).toLong()
            val formats = mutableListOf<FormatOption>()
            for (i in 0 until videos.length()) {
                val v = videos.optJSONObject(i) ?: continue
                val h = v.optInt("height", 0)
                val w = v.optInt("width", 0)
                val bw = v.optLong("avg_bitrate", v.optLong("bitrate", 0L))
                if (h > 0 || bw > 0) {
                    val hLabel = if (h > 0) "${h}p" else "${bw / 1000} kbps"
                    val est = if (vimeoDur > 0L && bw > 0L) ((bw + bestAudioBw) * vimeoDur / 8L) else 0L
                    formats += FormatOption(
                        id = "vimeo_${h}_$i",
                        label = if (hasAudio) "$hLabel (Vimeo Mux)" else "$hLabel (Vimeo)",
                        selector = "bestvideo[height<=${h.coerceAtLeast(1080)}]+bestaudio/best",
                        height = h,
                        width = w,
                        bitrate = bw,
                        ext = "mp4",
                        isDash = true,
                        directUrl = masterUrl,
                        audioUrl = if (hasAudio) masterUrl else null,
                        estimatedBytes = est
                    )
                }
            }
            val deduped = formats
                .sortedByDescending { it.height * 10_000_000L + it.bitrate }
                .distinctBy { if (it.height > 0) "h_${it.height}" else "b_${it.bitrate}" }
                .toMutableList()
            if (deduped.isEmpty()) {
                deduped += FormatOption("vimeo_best", "Best Vimeo → MP4", "bestvideo+bestaudio/best", isDash = true, directUrl = masterUrl, audioUrl = if (hasAudio) masterUrl else null)
            }
            if (hasAudio) {
                deduped += FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = masterUrl)
            }
            DetectedStream(
                id = Protocol.generateMediaId("vimeo", clipId ?: masterUrl),
                url = masterUrl,
                pageUrl = pageUrl,
                title = title,
                type = StreamType.VIMEO,
                durationSec = vimeoDur,
                headers = headers,
                formats = deduped,
                audioRenditions = audioOptions.sortedByDescending { it.bitrate },
                audioUrl = if (hasAudio || bestAudioBw > 0) masterUrl else null,
                cachedManifestContent = jsonText,
                vimeoId = clipId,
                qualityLabel = deduped.firstOrNull()?.label ?: "Vimeo",
                parsed = true
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadVimeoMasterJson(
        masterUrl: String,
        targetHeight: Int,
        headers: Map<String, String>,
        workDir: File,
        outputFile: File,
        audioOnly: Boolean,
        audioExt: String,
        cancelFlag: AtomicBoolean,
        preloadedText: String? = null,
        preferredAudioId: String? = null,
        selectedAudios: List<AudioOption> = emptyList(),
        subtitleTracks: List<OnDeviceMuxer.MuxSubtitleTrack> = emptyList(),
        embedMkv: Boolean = false,
        onProgress: (Float, String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        onProgress(3f, "Parsing Vimeo master.json...")
        val jsonText = preloadedText?.takeIf { it.trimStart().startsWith("{") } ?: fetchText(masterUrl, headers)
        val root = JSONObject(jsonText)
        val rootBase = root.optString("base_url").let {
            if (it.isNotBlank()) resolveUrl(masterUrl, it) else masterUrl
        }
        val videos = root.optJSONArray("video") ?: org.json.JSONArray()
        val audios = root.optJSONArray("audio") ?: org.json.JSONArray()

        var pickedVideo: JSONObject? = null
        val videoList = (0 until videos.length()).mapNotNull { videos.optJSONObject(it) }
            .sortedByDescending { it.optInt("height", 0) * 10_000_000L + it.optLong("avg_bitrate", it.optLong("bitrate", 0L)) }
        pickedVideo = videoList.firstOrNull { it.optInt("height", 0) in 1..targetHeight } ?: videoList.firstOrNull()

        val muteAudio = selectedAudios.any { it.url == "__NONE__" }
        val audioList = (0 until audios.length()).mapNotNull { audios.optJSONObject(it) }
            .sortedByDescending { it.optLong("avg_bitrate", it.optLong("bitrate", 0L)) }
        val pickedAudio = if (muteAudio) null else {
            val wantId = selectedAudios.firstOrNull()?.language?.takeIf { it.isNotBlank() } ?: preferredAudioId
            wantId?.takeIf { it.isNotBlank() }?.let { pid ->
                audioList.firstOrNull { it.optString("id") == pid }
            } ?: audioList.firstOrNull()
        }

        val videoFile = if (!audioOnly) {
            val vObj = pickedVideo ?: throw IllegalStateException("No video track in Vimeo master.json")
            val dst = File(workDir, "vimeo_video.mp4")
            downloadVimeoJsonTrack(vObj, rootBase, headers, dst, cancelFlag) { pct, msg ->
                val span = if (pickedAudio != null) 0.65f else 0.85f
                onProgress(5f + pct * span, "Video: $msg")
            }
            dst
        } else null

        val wantMkv = !audioOnly && (embedMkv || selectedAudios.size > 1 || subtitleTracks.isNotEmpty() || outputFile.extension.equals("mkv", ignoreCase = true))
        val audioFile = if (pickedAudio != null) {
            val dst = File(workDir, "vimeo_audio.m4a")
            downloadVimeoJsonTrack(pickedAudio, rootBase, headers, dst, cancelFlag) { pct, msg ->
                val base = if (audioOnly) 10f else 72f
                val span = if (audioOnly) 80f else 20f
                onProgress(base + pct * (span / 100f), "Audio: $msg")
            }
            dst
        } else null

        onProgress(94f, "Muxing on-device...")
        if (audioOnly) {
            val src = audioFile ?: videoFile ?: throw IllegalStateException("No audio track in Vimeo master.json")
            muxer.muxVideoAndAudio(src, null, outputFile, audioOnly = true, audioExt = audioExt, cancelFlag = cancelFlag)
        } else if (wantMkv) {
            val mkvOut = if (outputFile.extension.equals("mkv", ignoreCase = true)) outputFile else File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.mkv")
            val auds = if (audioFile != null) listOf(OnDeviceMuxer.MuxAudioTrack(audioFile, title = "Vimeo Audio")) else emptyList()
            muxer.muxMkv(videoFile!!, auds, subtitleTracks, mkvOut, cancelFlag)
        } else {
            val v = videoFile ?: throw IllegalStateException("No video track found")
            muxer.muxVideoAndAudio(v, audioFile, outputFile, cancelFlag = cancelFlag)
        }
    }

    private suspend fun downloadVimeoJsonTrack(
        track: JSONObject,
        rootBase: String,
        headers: Map<String, String>,
        destFile: File,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ) {
        val trackBase = track.optString("base_url").let {
            if (it.isNotBlank()) resolveUrl(rootBase, it) else rootBase
        }
        val segArray = track.optJSONArray("segments")
        if (segArray == null || segArray.length() == 0) {
            val singleUrl = track.optString("url").takeIf { it.isNotBlank() }?.let { resolveUrl(trackBase, it) }
                ?: trackBase
            downloadDirectToFile(singleUrl, headers, destFile, cancelFlag) { pct ->
                onProgress(pct, "${pct.toInt()}%")
            }
            return
        }

        val initSeg = track.optString("init_segment").takeIf { it.isNotBlank() && it != "null" }
        val initDataUri = initSeg?.let { raw ->
            if (raw.startsWith("data:", ignoreCase = true) || raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                raw
            } else if ("/" !in raw && ".mp4" !in raw && raw.length > 32) {
                "data:video/mp4;base64,$raw"
            } else {
                resolveUrl(trackBase, raw)
            }
        }

        val segs = mutableListOf<HlsSegment>()
        for (i in 0 until segArray.length()) {
            val s = segArray.opt(i)
            val relUrl = when (s) {
                is JSONObject -> s.optString("url")
                is String -> s
                else -> ""
            }
            if (relUrl.isNotBlank()) {
                segs += HlsSegment(url = resolveUrl(trackBase, relUrl), sequence = i)
            }
        }
        if (segs.isEmpty()) throw IllegalStateException("Vimeo track contained 0 segments")

        val playlistEquiv = ParsedHlsPlaylist(
            isMaster = false,
            isLive = false,
            isDrm = false,
            initUrl = initDataUri,
            segments = segs
        )
        downloadSegmentsConcurrent(playlistEquiv, headers, destFile, cancelFlag) { pct, done, total ->
            onProgress(pct, "$done/$total")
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
                    // Strip spoofed PNG/GIF/JPEG/header bytes prepended by hosts like Streamvin/Filemoon before TS/fMP4 sync
                    data = stripFakeMediaPrefix(data)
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

    /**
     * Handles both standard `.m3u8` and extensionless HLS audio playlists (like Streamvin `#EXT-X-MEDIA` URIs
     * without `.m3u8` in the URL) as well as direct audio binary files in one clean path.
     */
    private suspend fun fetchAudioPlaylistOrDirect(
        targetUrl: String,
        headers: Map<String, String>,
        workDir: File,
        audioOnly: Boolean,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ): File? {
        val builder = applyHeadersWithCookies(Request.Builder().url(targetUrl), targetUrl, headers)
        var detectedPlaylistText: String? = null
        val directOut = File(workDir, "hls_audio.m4a")

        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching audio")
            val body = resp.body ?: throw IllegalStateException("Empty audio response")
            val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
            val total = body.contentLength()
            val inp = body.byteStream().buffered()
            inp.mark(1024)
            val headBuf = ByteArray(256)
            val headLen = inp.read(headBuf)
            val headStr = if (headLen > 0) String(headBuf, 0, headLen, Charsets.UTF_8).trimStart() else ""

            if (ct.contains("mpegurl") || headStr.startsWith("#EXTM3U", ignoreCase = true)) {
                inp.reset()
                detectedPlaylistText = inp.readBytes().toString(Charsets.UTF_8)
            } else {
                // Direct binary audio file (already has first bytes read!)
                var received = 0L
                FileOutputStream(directOut).use { out ->
                    if (headLen > 0) {
                        out.write(headBuf, 0, headLen)
                        received += headLen
                    }
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelFlag.get()) throw InterruptedException("Cancelled")
                        val n = inp.read(buf)
                        if (n == -1) break
                        out.write(buf, 0, n)
                        received += n
                        if (total > 0) {
                            val base = if (audioOnly) 10f else 72f
                            val span = if (audioOnly) 80f else 20f
                            val pct = (received * 100f / total).coerceIn(0f, 100f)
                            onProgress(base + pct * (span / 100f), "Audio ${pct.toInt()}%")
                        }
                    }
                }
            }
        }

        val aText = detectedPlaylistText
        if (aText != null) {
            var aMedia = parseHls(aText, targetUrl)
            if (aMedia.isMaster && aMedia.variants.isNotEmpty()) {
                val nextAUrl = aMedia.variants.firstOrNull()?.directUrl
                if (nextAUrl != null) aMedia = parseHls(fetchText(nextAUrl, headers), nextAUrl)
            }
            if (aMedia.segments.isEmpty()) {
                throw IllegalStateException("Audio HLS playlist had 0 segments")
            }
            val tmpAudio = File(workDir, if (aMedia.initUrl != null) "hls_audio.m4a" else "hls_audio.aac")
            downloadSegmentsConcurrent(aMedia, headers, tmpAudio, cancelFlag) { pct, done, totalSegs ->
                val base = if (audioOnly) 10f else 72f
                val span = if (audioOnly) 80f else 20f
                onProgress(base + pct * (span / 100f), "Audio segments $done/$totalSegs")
            }
            return renameByMagicHeader(tmpAudio, workDir, "hls_audio")
        }

        return renameByMagicHeader(directOut, workDir, "hls_audio")
    }

    private fun renameByMagicHeader(file: File, workDir: File, stem: String): File {
        val ext = runCatching {
            file.inputStream().use { inp ->
                val buf = ByteArray(16)
                val n = inp.read(buf)
                if (n >= 4 && (buf[0].toInt() and 0xFF) == 0x47) "ts"
                else if (n >= 8 && String(buf, 4, 4, Charsets.US_ASCII) in setOf("ftyp", "styp", "moof", "sidx")) "m4a"
                else if (n >= 2 && (buf[0].toInt() and 0xFF) == 0xFF && (buf[1].toInt() and 0xF6) == 0xF0) "aac"
                else null
            }
        }.getOrNull() ?: return file
        if (file.extension.equals(ext, ignoreCase = true)) return file
        val renamed = File(workDir, "$stem.$ext")
        return if (file.renameTo(renamed)) renamed else file
    }

    /**
     * Removes fake image/binary headers (e.g. PNG/GIF/JPEG/HTML bytes) prepended to HLS segments
     * until valid MPEG-TS (0x47...0x47), fMP4 (ftyp/moof/styp/sidx), ID3, or ADTS sync bytes.
     */
    private fun stripFakeMediaPrefix(data: ByteArray): ByteArray {
        if (data.size < 16) return data
        val b0 = data[0].toInt() and 0xFF
        val b1 = data[1].toInt() and 0xFF
        if (b0 == 0x47) return data // already MPEG-TS
        if (b0 == 0xFF && (b1 and 0xF6) == 0xF0) return data // already ADTS AAC
        if (b0 == 0x49 && b1 == 0x44 && (data[2].toInt() and 0xFF) == 0x33) return data // ID3
        val box4 = String(data, 4, 4, Charsets.US_ASCII)
        if (box4 in setOf("ftyp", "styp", "moof", "sidx", "mdat")) return data

        val scanLimit = minOf(data.size - 190, 4096)
        for (i in 1..scanLimit) {
            if ((data[i].toInt() and 0xFF) == 0x47 &&
                (i + 188 < data.size && (data[i + 188].toInt() and 0xFF) == 0x47)
            ) {
                return data.copyOfRange(i, data.size)
            }
        }
        val boxLimit = minOf(data.size - 8, 2048)
        for (i in 5..boxLimit) {
            val tag = String(data, i, 4, Charsets.US_ASCII)
            if (tag == "ftyp" || tag == "styp" || tag == "moof") {
                return data.copyOfRange(i - 4, data.size)
            }
        }
        val audioScanLimit = minOf(data.size - 16, 4096)
        for (i in 1..audioScanLimit) {
            val x0 = data[i].toInt() and 0xFF
            val x1 = data[i + 1].toInt() and 0xFF
            // ID3 tag ahead of ADTS/MP3 audio
            if (x0 == 0x49 && x1 == 0x44 && (data[i + 2].toInt() and 0xFF) == 0x33 && (data[i + 3].toInt() and 0xFF) in 2..4) {
                return data.copyOfRange(i, data.size)
            }
            // Two back-to-back ADTS AAC frames
            if (x0 == 0xFF && (x1 and 0xF6) == 0xF0) {
                val frameLen = ((data[i + 3].toInt() and 0x03) shl 11) or
                    ((data[i + 4].toInt() and 0xFF) shl 3) or
                    ((data[i + 5].toInt() and 0xE0) ushr 5)
                if (frameLen in 7..4096 && i + frameLen + 1 < data.size &&
                    (data[i + frameLen].toInt() and 0xFF) == 0xFF &&
                    (data[i + frameLen + 1].toInt() and 0xF6) == 0xF0
                ) {
                    return data.copyOfRange(i, data.size)
                }
            }
        }
        return data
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
        var hasAccept = false
        headers.forEach { (k, v) ->
            if (!k.equals("cookie", ignoreCase = true) && v.isNotBlank()) {
                if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                if (k.equals("accept", ignoreCase = true)) hasAccept = true
                builder.header(k, v)
            }
        }
        if (!hasAccept) {
            builder.header("Accept", "*/*")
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
