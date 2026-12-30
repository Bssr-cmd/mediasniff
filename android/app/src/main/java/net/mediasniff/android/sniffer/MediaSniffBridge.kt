package net.mediasniff.android.sniffer

import android.content.Context
import android.webkit.JavascriptInterface
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.RawYtFormat
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.core.SubtitleOption
import net.mediasniff.android.data.MediaRegistry
import net.mediasniff.android.engine.BrowserDownloadHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Native bridge replacing content/content.js + service-worker.js message handlers.
 * Receives MS_* payloads from assets/inject.js on any page/iframe.
 */
class MediaSniffBridge(
    private val appContext: Context,
    private val registry: MediaRegistry,
    private val tabId: String = "tab_1",
    private val currentPageUrl: () -> String?,
    private val currentPageTitle: () -> String?
) {
    @JavascriptInterface
    fun saveBrowserBlobDownload(dataUrl: String, suggestedFilename: String?, mimeType: String?) {
        if (!dataUrl.startsWith("data:", ignoreCase = true)) return
        BrowserDownloadHelper.saveDataUrl(
            context = appContext,
            dataUrl = dataUrl,
            suggestedFilename = suggestedFilename?.takeIf { it.isNotBlank() },
            fallbackMimeType = mimeType?.takeIf { it.isNotBlank() }
        )
    }
    @JavascriptInterface
    fun postMessage(rawJson: String) {
        try {
            val payload = JSONObject(rawJson)
            val pageUrl = payload.optString("pageUrl").takeIf { it.isNotBlank() } ?: currentPageUrl()
            val rawTitle = payload.optString("pageTitle").takeIf { it.isNotBlank() } ?: currentPageTitle()
            val pageThumb = payload.optString("pageThumbnail").takeIf { it.startsWith("http", ignoreCase = true) }
            if (pageThumb != null) registry.onPageThumbnailReceived(pageThumb, tabId = tabId)
            val pageTitle = SmartName.bestDisplayTitle(rawTitle, null, pageUrl)

            when (payload.optString("type")) {
                "MS_SPA_NAVIGATED" -> {
                    val navUrl = payload.optString("url").takeIf { it.isNotBlank() } ?: return
                    registry.onPageNavigated(navUrl, isFullPageLoad = false, tabId = tabId)
                }
                "MS_PAGE_THUMBNAIL" -> Unit
                "MS_BLOCKED_AD" -> registry.incrementBlockedCount()
                "MS_MEDIA_PLAY_STATE" -> {
                    val mediaTitle = payload.optString("title").takeIf { it.isNotBlank() }
                        ?: rawTitle?.takeIf { it.isNotBlank() }
                        ?: pageTitle
                    val ytId = extractActiveYouTubeId(pageUrl)
                    val fallbackArt = ytId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" } ?: pageThumb
                    registry.updateMediaPlayState(
                        playing = payload.optBoolean("playing", false),
                        title = mediaTitle,
                        ended = payload.optBoolean("ended", false),
                        byUser = payload.optBoolean("byUser", false),
                        artist = payload.optString("artist").takeIf { it.isNotBlank() },
                        artworkUrl = payload.optString("artworkUrl").takeIf { it.startsWith("http", ignoreCase = true) } ?: fallbackArt,
                        durationMs = payload.optLong("durationMs", -1L),
                        positionMs = payload.optLong("positionMs", -1L),
                        playbackSpeed = payload.optDouble("playbackSpeed", 1.0).toFloat().coerceAtLeast(0.25f),
                        pageUrl = pageUrl
                    )
                }
                "MS_MANIFEST_DETECTED" -> handleManifest(payload, pageUrl, pageTitle, pageThumb)
                "MS_YT_RESPONSE" -> handleYouTube(payload, pageUrl, pageTitle)
                "MS_YT_POTOKEN" -> {
                    val pot = payload.optString("poToken").takeIf { it.length >= 20 && it != "null" } ?: return
                    val vid = payload.optString("videoId").takeIf { it.isNotBlank() && it != "null" }
                    registry.attachYouTubePoToken(vid, pot, tabId = tabId)
                }
                "MS_VIMEO_RESPONSE" -> handleVimeo(payload, pageUrl, pageTitle)
                "MS_INSTAGRAM_RESPONSE" -> handleInstagram(payload, pageUrl, pageTitle)
                "MS_DOM_MEDIA" -> handleDomMedia(payload, pageUrl, pageTitle, pageThumb)
                "MS_DOM_EMBED" -> handleDomEmbed(payload, pageUrl)
                "MS_GOOGLEVIDEO_URL" -> handleGoogleVideoUrl(payload.optString("url"), pageUrl, pageTitle)
            }
        } catch (_: Exception) {
            // Ignore malformed page payloads
        }
    }

    private fun handleManifest(payload: JSONObject, pageUrl: String?, pageTitle: String, pageThumb: String?) {
        val rawUrl = payload.optString("url").takeIf { it.isNotBlank() } ?: return
        val manifestUrl = rawUrl.replace("\\u0026", "&").replace("\\/", "/")
        val content = payload.optString("content").takeIf { it.isNotBlank() && it != "null" }
        val isDash = payload.optString("manifestType").equals("dash", ignoreCase = true) ||
            manifestUrl.contains(".mpd", ignoreCase = true)

        val isDrm = content?.let {
            it.contains("ContentProtection", ignoreCase = true) ||
                it.contains("SAMPLE-AES", ignoreCase = true) ||
                it.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", ignoreCase = true)
        } ?: false

        val type = if (isDash) StreamType.DASH else StreamType.HLS
        val pageOrigin = pageUrl?.let {
            runCatching {
                val u = android.net.Uri.parse(it)
                if (!u.scheme.isNullOrBlank() && !u.authority.isNullOrBlank()) "${u.scheme}://${u.authority}" else null
            }.getOrNull()
        }
        val headers = buildMap {
            if (!pageUrl.isNullOrBlank()) put("Referer", pageUrl)
            if (!pageOrigin.isNullOrBlank()) put("Origin", pageOrigin)
            put("User-Agent", payload.optString("userAgent").ifBlank {
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            })
        }

        registry.upsertStream(
            stream = DetectedStream(
                id = Protocol.generateMediaId(type.name.lowercase(Locale.US), manifestUrl),
                url = manifestUrl,
                pageUrl = pageUrl,
                title = SmartName.bestDisplayTitle(pageTitle, manifestUrl, pageUrl),
                type = type,
                thumbnailUrl = pageThumb,
                headers = headers,
                isDrm = isDrm,
                formats = defaultManifestFormats(isDash)
            ),
            preloadedManifest = content,
            tabId = tabId
        )
    }

    private fun handleYouTube(payload: JSONObject, pageUrl: String?, pageTitle: String) {
        val data = payload.optJSONObject("data") ?: return
        val videoDetails = data.optJSONObject("videoDetails")
        val videoId = videoDetails?.optString("videoId")?.takeIf { it.isNotBlank() } ?: return
        val rawTitle = SmartName.cleanTitle(videoDetails.optString("title")).ifBlank { pageTitle }
        val author = videoDetails.optString("author").takeIf { it.isNotBlank() }
        val fullTitle = if (author != null && !rawTitle.startsWith(author, ignoreCase = true)) {
            "$author - $rawTitle"
        } else {
            rawTitle
        }
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val thumb = videoDetails.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?.let { arr ->
                var chosen: String? = null
                for (i in arr.length() - 1 downTo 0) {
                    val item = arr.optJSONObject(i) ?: continue
                    val u = item.optString("url").takeIf { it.startsWith("http", ignoreCase = true) } ?: continue
                    val w = item.optInt("width", 0)
                    if (w in 320..640 && "maxres" !in u) {
                        chosen = u
                        break
                    }
                    if (chosen == null && "maxres" !in u) chosen = u
                }
                chosen
            }
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        val durationSec = videoDetails.optString("lengthSeconds").toLongOrNull() ?: 0L
        val visitorData = payload.optString("visitorData").takeIf { it.isNotBlank() && it != "null" }
        val poToken = payload.optString("poToken").takeIf { it.length >= 20 && it != "null" }
        val jsUrl = payload.optString("jsUrl").takeIf { it.isNotBlank() && it != "null" }

        val streamingData = data.optJSONObject("streamingData")
        val rawAdaptive = parseRawYtFormatArray(streamingData?.optJSONArray("adaptiveFormats"))
        val rawCombined = parseRawYtFormatArray(streamingData?.optJSONArray("formats"))
        val sabrUrl = streamingData?.optString("serverAbrStreamingUrl")?.takeIf { it.isNotBlank() }
        val sabrConfig = data.optJSONObject("playerConfig")
            ?.optJSONObject("mediaCommonConfig")
            ?.optJSONObject("mediaUstreamerRequestConfig")
            ?.optString("videoPlaybackUstreamerConfig")
            ?.takeIf { it.isNotBlank() }

        val formats = parseYouTubeFormats(rawAdaptive, rawCombined)
        val audioRenditions = parseYouTubeAudioRenditions(rawAdaptive)
        val subtitles = parseYouTubeCaptions(data)

        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId("youtube", watchUrl),
                url = watchUrl,
                pageUrl = pageUrl ?: watchUrl,
                title = fullTitle,
                type = StreamType.YOUTUBE,
                thumbnailUrl = thumb,
                durationSec = durationSec,
                uploader = author,
                visitorData = visitorData,
                poToken = poToken,
                jsUrl = jsUrl,
                serverAbrStreamingUrl = sabrUrl,
                videoPlaybackUstreamerConfig = sabrConfig,
                rawAdaptiveFormats = rawAdaptive,
                rawFormats = rawCombined,
                audioRenditions = audioRenditions,
                subtitles = subtitles,
                youtubeId = videoId,
                qualityLabel = formats.firstOrNull { !it.isAudioOnly }?.label ?: "YouTube",
                formats = formats,
                isLive = videoDetails.optBoolean("isLive", false),
                parsed = true
            ),
            tabId = tabId
        )
    }

    private fun parseRawYtFormatArray(arr: JSONArray?): List<RawYtFormat> {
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

    private fun parseYouTubeAudioRenditions(adaptive: List<RawYtFormat>): List<AudioOption> {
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

    private fun parseYouTubeCaptions(data: JSONObject): List<SubtitleOption> {
        val tracks = data.optJSONObject("captions")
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

    private fun handleGoogleVideoUrl(gvUrl: String, pageUrl: String?, pageTitle: String) {
        if (gvUrl.isBlank()) return
        if ("ctier=A" in gvUrl || "adformat=" in gvUrl || "ad_type=" in gvUrl) return
        val videoId = extractActiveYouTubeId(pageUrl) ?: return
        val cleanUrl = StreamFilters.canonicalDirectUrl(gvUrl)
        val isAudio = "mime=audio" in gvUrl || "itag=140" in gvUrl || "itag=251" in gvUrl || "itag=139" in gvUrl
        val key = if (isAudio) {
            if ("itag=251" in gvUrl || "audio/webm" in gvUrl) "webm" else "mp4"
        } else {
            "default"
        }
        registry.attachYouTubeRuntimeStream(
            videoId = videoId,
            isAudio = isAudio,
            key = key,
            cleanUrl = cleanUrl,
            pageUrl = pageUrl,
            titleHint = pageTitle,
            tabId = tabId
        )
    }

    private fun handleVimeo(payload: JSONObject, pageUrl: String?, pageTitle: String) {
        val data = payload.optJSONObject("data") ?: return
        val video = data.optJSONObject("video")
        val videoId = video?.optString("id")?.takeIf { it.isNotBlank() }
        val title = SmartName.cleanTitle(video?.optString("title")).ifBlank { pageTitle }
        val thumb = video?.optJSONObject("thumbs")?.let { t ->
            t.optString("1280").ifBlank { t.optString("960").ifBlank { t.optString("640").ifBlank { t.optString("base") } } }
        }?.takeIf { it.isNotBlank() }
        val durationSec = video?.optLong("duration", 0L) ?: 0L

        val files = data.optJSONObject("request")?.optJSONObject("files") ?: data.optJSONObject("files")
        var masterHlsUrl: String? = null
        val hlsObj = files?.optJSONObject("hls")
        if (hlsObj != null) {
            val defaultCdn = hlsObj.optString("default_cdn")
            val cdns = hlsObj.optJSONObject("cdns")
            masterHlsUrl = (cdns?.optJSONObject(defaultCdn)?.optString("url")
                ?.takeIf { it.isNotBlank() }
                ?: cdns?.keys()?.asSequence()?.firstNotNullOfOrNull { k ->
                    cdns.optJSONObject(k)?.optString("url")?.takeIf { it.isNotBlank() }
                })?.replace("\\u0026", "&")?.replace("\\/", "/")
        }

        val progArray = files?.optJSONArray("progressive")
        val progFormats = mutableListOf<FormatOption>()
        if (progArray != null) {
            for (i in 0 until progArray.length()) {
                val p = progArray.optJSONObject(i) ?: continue
                val u = p.optString("url").takeIf { it.isNotBlank() }?.replace("\\u0026", "&")?.replace("\\/", "/") ?: continue
                val h = p.optInt("height", 0)
                val w = p.optInt("width", 0)
                val label = p.optString("quality").ifBlank { if (h > 0) "${h}p" else "MP4" }
                progFormats += FormatOption(
                    id = "vimeo_prog_${h}_$i",
                    label = "$label (MP4)",
                    selector = "bestvideo[height<=${h.coerceAtLeast(1080)}]+bestaudio/best",
                    height = h,
                    width = w,
                    ext = "mp4",
                    isDirect = true,
                    directUrl = u
                )
            }
        }
        progFormats.sortByDescending { it.height }

        val targetUrl = masterHlsUrl ?: progFormats.firstOrNull()?.directUrl ?: pageUrl ?: return
        val canonicalId = Protocol.generateMediaId("vimeo", videoId ?: targetUrl)
        val headers = buildMap {
            put("Referer", if (pageUrl?.contains("vimeo.com") == true) pageUrl else "https://player.vimeo.com/")
            put("Origin", "https://player.vimeo.com")
        }

        val formats = if (progFormats.isNotEmpty()) {
            progFormats + listOf(
                FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true, directUrl = targetUrl)
            )
        } else {
            defaultManifestFormats(isDash = false)
        }

        registry.upsertStream(
            DetectedStream(
                id = canonicalId,
                url = targetUrl,
                pageUrl = pageUrl ?: targetUrl,
                title = title,
                type = StreamType.VIMEO,
                thumbnailUrl = thumb,
                durationSec = durationSec,
                headers = headers,
                vimeoId = videoId,
                qualityLabel = formats.firstOrNull()?.label ?: "Vimeo",
                formats = formats,
                parsed = masterHlsUrl == null && progFormats.isNotEmpty()
            ),
            tabId = tabId
        )
    }

    private fun handleInstagram(payload: JSONObject, pageUrl: String?, pageTitle: String) {
        val items: JSONArray = payload.optJSONArray("data") ?: return
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val shortcode = item.optString("shortcode").takeIf { it.isNotBlank() }
            val username = item.optString("username").takeIf { it.isNotBlank() }
            val rawCaption = item.optString("caption").replace("\r", " ").replace("\n", " ").trim()
            val cleanedCaption = SmartName.cleanTitle(rawCaption)
            val caption = if (cleanedCaption.length > 60) cleanedCaption.take(57) + "..." else cleanedCaption
            val title = when {
                username != null && caption.isNotBlank() && !SmartName.isGenericTitle(caption) -> "@$username - $caption"
                username != null -> "Instagram Reel by @$username"
                caption.isNotBlank() && !SmartName.isGenericTitle(caption) -> caption
                shortcode != null -> "Instagram Reel $shortcode"
                else -> pageTitle
            }
            val thumb = item.optString("thumbnail").takeIf { it.isNotBlank() && it != "null" }
            val durationSec = item.optDouble("duration", 0.0).toLong()

            // Merge progressive videoVersions + DASH dashVariants + dashAudio (exact desktop mergeInstagramFormats parity)
            val progList = parseIgFormatArray(item.optJSONArray("videoVersions"), isDash = false)
            val dashList = parseIgFormatArray(item.optJSONArray("dashVariants"), isDash = true)
            val audioList = parseIgAudioArray(item.optJSONArray("dashAudio"))
            val defaultAudioUrl = audioList.firstOrNull()?.url

            val maxProgH = progList.maxOfOrNull { it.height } ?: 0
            val maxDashH = dashList.maxOfOrNull { it.height } ?: 0
            val topIsDash = maxDashH > maxProgH && defaultAudioUrl != null

            val mergedByHeight = LinkedHashMap<Int, FormatOption>()
            val combinedCandidates = if (topIsDash) dashList + progList else progList + dashList
            for (cand in combinedCandidates.sortedByDescending { it.height * 10_000_000L + it.bitrate }) {
                val hKey = cand.height
                val existing = mergedByHeight[hKey]
                if (existing == null || (cand.isDirect && !cand.isDash && cand.height >= maxDashH)) {
                    val label = if (cand.isDash) "${cand.height}p (HD Mux)" else "${cand.height}p (MP4)"
                    mergedByHeight[hKey] = cand.copy(
                        label = if (cand.height > 0) label else cand.label,
                        audioUrl = if (cand.isDash) defaultAudioUrl else null
                    )
                }
            }

            val finalFormats = mergedByHeight.values.toMutableList()
            if (defaultAudioUrl != null || finalFormats.isNotEmpty()) {
                finalFormats += FormatOption(
                    id = "ig_audio_m4a",
                    label = "Audio Only (M4A)",
                    selector = "bestaudio/best",
                    ext = "m4a",
                    isAudioOnly = true,
                    directUrl = defaultAudioUrl ?: finalFormats.firstOrNull()?.directUrl
                )
            }

            val bestFmt = finalFormats.firstOrNull()
            val reelUrl = item.optString("pageUrl").takeIf { it.isNotBlank() }
                ?: shortcode?.let { "https://www.instagram.com/reel/$it/" }
                ?: pageUrl
                ?: continue

            registry.upsertStream(
                DetectedStream(
                    id = Protocol.generateMediaId("instagram", shortcode ?: reelUrl),
                    url = bestFmt?.directUrl ?: reelUrl,
                    pageUrl = reelUrl,
                    title = title,
                    type = StreamType.INSTAGRAM,
                    thumbnailUrl = thumb,
                    durationSec = durationSec,
                    uploader = username,
                    headers = mapOf("Referer" to "https://www.instagram.com/"),
                    formats = finalFormats.ifEmpty {
                        listOf(FormatOption("best", "Best Quality", "bestvideo+bestaudio/best"))
                    },
                    audioRenditions = audioList,
                    audioUrl = defaultAudioUrl,
                    shortcode = shortcode,
                    qualityLabel = bestFmt?.label ?: "HD",
                    parsed = finalFormats.isNotEmpty()
                ),
                tabId = tabId
            )
        }
    }

    private fun handleDomMedia(payload: JSONObject, pageUrl: String?, pageTitle: String, pageThumb: String?) {
        val mediaUrl = payload.optString("url").takeIf { it.isNotBlank() } ?: return
        if (StreamFilters.isSegmentOrCdnChunk(mediaUrl)) return
        val canonical = StreamFilters.canonicalDirectUrl(mediaUrl)
        val title = SmartName.bestDisplayTitle(payload.optString("title").ifBlank { pageTitle }, canonical, pageUrl)
        val ext = SmartName.inferExtension(canonical, StreamType.DIRECT).removePrefix(".")
        val thumb = payload.optString("poster").takeIf { it.startsWith("http", ignoreCase = true) } ?: pageThumb
        val durationSec = payload.optLong("duration", 0L).coerceAtLeast(0L)

        val variantArr = payload.optJSONArray("variants")
        val domFormats = mutableListOf<FormatOption>()
        if (variantArr != null && variantArr.length() > 0) {
            for (i in 0 until variantArr.length()) {
                val v = variantArr.optJSONObject(i) ?: continue
                val vu = v.optString("url").takeIf { it.startsWith("http", ignoreCase = true) } ?: continue
                if (StreamFilters.isSegmentOrCdnChunk(vu)) continue
                val cleanVu = StreamFilters.canonicalDirectUrl(vu)
                val vExt = SmartName.inferExtension(cleanVu, StreamType.DIRECT).removePrefix(".")
                val vh = v.optInt("height", 0)
                val vLabel = v.optString("label").takeIf { it.isNotBlank() }
                    ?: if (vh > 0) "${vh}p ($vExt)" else "Direct ($vExt)"
                domFormats += FormatOption(
                    id = "dom_${vh}_$i",
                    label = vLabel,
                    selector = "best",
                    height = vh,
                    ext = vExt,
                    isDirect = true,
                    directUrl = cleanVu
                )
            }
        }
        val isAudioPayload = payload.optBoolean("isAudio", false) ||
            mediaUrl.contains("mime=audio", ignoreCase = true) ||
            mediaUrl.contains("type=audio", ignoreCase = true) ||
            Regex("""\.(m4a|mp3|aac|opus|ogg|wav|flac)(\?|#|$)""", RegexOption.IGNORE_CASE).containsMatchIn(mediaUrl) ||
            Regex("""(/|_|-)(audio|aud)(/|_|-|\.|=|\?)""", RegexOption.IGNORE_CASE).containsMatchIn(mediaUrl)

        val finalFormats = if (isAudioPayload) {
            val aExt = if (ext in listOf("m4a", "mp3", "aac", "opus", "ogg", "wav", "flac")) ext else "m4a"
            listOf(FormatOption("audio_$aExt", "Audio Only (${aExt.uppercase()})", "bestaudio/best", ext = aExt, isAudioOnly = true, directUrl = canonical))
        } else {
            domFormats
                .distinctBy { StreamFilters.getBaseUrl(it.directUrl.orEmpty()) }
                .sortedByDescending { it.height }
                .ifEmpty {
                    listOf(FormatOption("direct", "Direct File ($ext)", "best", ext = ext, isDirect = true, directUrl = canonical))
                }
        }

        val targetUrl = finalFormats.first().directUrl ?: canonical
        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId("direct", targetUrl),
                url = targetUrl,
                pageUrl = pageUrl,
                title = title,
                type = StreamType.DIRECT,
                thumbnailUrl = thumb,
                durationSec = durationSec,
                headers = pageUrl?.let { mapOf("Referer" to it) } ?: emptyMap(),
                qualityLabel = if (isAudioPayload) "Audio" else finalFormats.first().label,
                formats = finalFormats,
                audioRenditions = if (isAudioPayload) listOf(AudioOption("dom_aud", title, targetUrl)) else emptyList(),
                audioUrl = if (isAudioPayload) targetUrl else null,
                parsed = true
            ),
            tabId = tabId
        )
    }

    private fun handleDomEmbed(payload: JSONObject, pageUrl: String?) {
        if (payload.optString("embedType") != "youtube") return
        val videoId = payload.optString("id").takeIf { it.isNotBlank() } ?: return
        val watchUrl = payload.optString("url").ifBlank { "https://www.youtube.com/watch?v=$videoId" }
        val title = SmartName.cleanTitle(payload.optString("title")).ifBlank { "Embedded YouTube Video" }
        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId("youtube", watchUrl),
                url = watchUrl,
                pageUrl = pageUrl ?: watchUrl,
                title = title,
                type = StreamType.YOUTUBE,
                thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                youtubeId = videoId,
                formats = defaultYouTubeFormats()
            ),
            tabId = tabId
        )
    }

    private fun parseIgFormatArray(arr: JSONArray?, isDash: Boolean): List<FormatOption> {
        if (arr == null) return emptyList()
        val list = mutableListOf<FormatOption>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val u = obj.optString("url").takeIf { it.isNotBlank() } ?: continue
            val h = obj.optInt("height", 0)
            val w = obj.optInt("width", 0)
            val bw = obj.optLong("bandwidth", 0L)
            list += FormatOption(
                id = "ig_${if (isDash) "dash" else "prog"}_${h}_$i",
                label = if (h > 0) "${h}p" else "HD",
                selector = "bestvideo+bestaudio/best",
                height = h,
                width = w,
                bitrate = bw,
                ext = "mp4",
                isDash = isDash,
                isDirect = !isDash,
                directUrl = u
            )
        }
        return list
    }

    private fun parseIgAudioArray(arr: JSONArray?): List<AudioOption> {
        if (arr == null) return emptyList()
        val list = mutableListOf<AudioOption>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val u = obj.optString("url").takeIf { it.isNotBlank() } ?: continue
            val bw = obj.optLong("bandwidth", 0L)
            list += AudioOption(
                id = "ig_aud_$i",
                label = obj.optString("label").ifBlank { "Default Audio" },
                url = u,
                bitrate = bw,
                isDash = true
            )
        }
        return list.sortedByDescending { it.bitrate }
    }

    private fun parseYouTubeFormats(adaptive: List<RawYtFormat>, combined: List<RawYtFormat>): List<FormatOption> {
        val byHeight = HashMap<Int, Triple<Long, Boolean, Boolean>>() // maxBytes, hasMp4, hasWebm
        for (f in adaptive + combined) {
            if (!f.mimeType.startsWith("video/") || f.height < 144) continue
            val cur = byHeight[f.height] ?: Triple(0L, false, false)
            val isMp4 = "video/mp4" in f.mimeType.lowercase(Locale.US)
            val isWebm = "video/webm" in f.mimeType.lowercase(Locale.US)
            byHeight[f.height] = Triple(maxOf(cur.first, f.contentLength), cur.second || isMp4, cur.third || isWebm)
        }
        if (byHeight.isEmpty()) return defaultYouTubeFormats()
        return byHeight.entries.sortedByDescending { it.key }.take(7).map { (h, meta) ->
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
                ext = if (webmOnly || h >= 1440) "mkv" else "mp4",
                estimatedBytes = meta.first
            )
        } + listOf(
            FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio[ext=m4a]/bestaudio/best", ext = "m4a", isAudioOnly = true),
            FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true)
        )
    }

    private fun extractActiveYouTubeId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/)([a-zA-Z0-9_-]{11})""")
            .find(url)?.groupValues?.getOrNull(1)
    }

    private fun defaultYouTubeFormats(): List<FormatOption> = listOf(
        FormatOption("yt_2160", "2160p (4K)", "bestvideo[height<=2160]+bestaudio/best[height<=2160]/best", height = 2160),
        FormatOption("yt_1080", "1080p (Full HD)", "bestvideo[height<=1080][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=1080]+bestaudio/best", height = 1080),
        FormatOption("yt_720", "720p (HD)", "bestvideo[height<=720][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=720]+bestaudio/best", height = 720),
        FormatOption("yt_480", "480p", "bestvideo[height<=480]+bestaudio/best", height = 480),
        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio[ext=m4a]/bestaudio/best", ext = "m4a", isAudioOnly = true),
        FormatOption("audio_mp3", "Audio Only (MP3)", "bestaudio/best", ext = "mp3", isAudioOnly = true)
    )

    private fun defaultManifestFormats(isDash: Boolean): List<FormatOption> = listOf(
        FormatOption("best", "Best Quality (${if (isDash) "DASH" else "HLS"} → MP4)", "bestvideo+bestaudio/best", ext = "mp4"),
        FormatOption("video_1080", "1080p (Full HD)", "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best", height = 1080, ext = "mp4"),
        FormatOption("video_720", "720p (HD)", "bestvideo[height<=720]+bestaudio/best[height<=720]/best", height = 720, ext = "mp4"),
        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true)
    )
}
