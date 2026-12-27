package net.mediasniff.android.data

import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadStatus
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.ErrorType
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.engine.HlsDashEngine
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Reactive registry mirroring service-worker.js's per-tab mediaRegistry:
 * - Clears detected streams only on real page navigation (never wipes IG/SPA items during history.replaceState)
 * - Retroactively upgrades placeholder/generic titles when WebChromeClient receives the real page <title>
 * - Upgrades Vimeo adaptive chunks (vod-adaptive*.vimeocdn.com) to master.json / playlist.m3u8
 * - Keeps YouTube runtime googlevideo capture intact
 */
class MediaRegistry(
    private val historyStore: DownloadHistoryStore,
    private val hlsDashEngine: HlsDashEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _detectedStreams = MutableStateFlow<List<DetectedStream>>(emptyList())
    val detectedStreams: StateFlow<List<DetectedStream>> = _detectedStreams.asStateFlow()

    private val _downloads = MutableStateFlow<List<DownloadTask>>(emptyList())
    val downloads: StateFlow<List<DownloadTask>> = _downloads.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    private val _engineError = MutableStateFlow<String?>(null)
    val engineError: StateFlow<String?> = _engineError.asStateFlow()

    private val pendingTaskSpecs = ConcurrentHashMap<String, DownloadTask>()
    private val parsedManifestUrls = ConcurrentHashMap.newKeySet<String>()
    private val probedVimeoChunks = ConcurrentHashMap.newKeySet<String>()
    private val pendingYtVideo = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val pendingYtAudio = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val pendingIgCdnVideo = ConcurrentHashMap<String, String>()
    private val pendingIgCdnAudio = ConcurrentHashMap<String, String>()

    @Volatile
    private var activePageHostAndPath: String? = null
    @Volatile
    private var activeYouTubeVideoId: String? = null

    init {
        scope.launch {
            val saved = historyStore.load()
            if (saved.isNotEmpty()) {
                _downloads.update { current ->
                    val existingIds = current.mapTo(mutableSetOf()) { it.id }
                    current + saved.filterNot { it.id in existingIds }
                }
            }
        }
    }

    fun markEngineReady(ready: Boolean, error: String? = null) {
        _engineReady.value = ready
        _engineError.value = error
    }

    /**
     * Clears detected streams on full page loads or host/video changes,
     * WITHOUT wiping Instagram / generic SPA items on query-param or replaceState updates.
     */
    fun onPageNavigated(newUrl: String, isFullPageLoad: Boolean = false) {
        val parsed = runCatching { Uri.parse(newUrl) }.getOrNull()
        val host = parsed?.host.orEmpty().lowercase(Locale.US)
        val path = parsed?.path.orEmpty()
        val hostAndPath = "$host$path"

        if (StreamFilters.isYouTubeUrl(newUrl)) {
            val ytId = Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/)([a-zA-Z0-9_-]{11})""")
                .find(newUrl)?.groupValues?.getOrNull(1)
            if (ytId != null && ytId == activeYouTubeVideoId) return
            if (ytId == null && !isFullPageLoad && host == activePageHostAndPath?.substringBefore('/')) return
            activeYouTubeVideoId = ytId
            activePageHostAndPath = hostAndPath
            resetPageDetectedState()
            return
        }

        // On Instagram: keep detected reels when navigating inside /reels/ feed or query-param updates;
        // only clear when navigating to a completely different host or explicitly switching to another shortcode
        if ("instagram.com" in host) {
            val newSc = Regex("""/(?:reel|reels|p)/([a-zA-Z0-9_-]+)""").find(path)?.groupValues?.getOrNull(1)
            val prevHost = activePageHostAndPath?.substringBefore('/')
            if (prevHost != null && "instagram.com" !in prevHost) {
                activePageHostAndPath = hostAndPath
                activeYouTubeVideoId = null
                resetPageDetectedState()
            } else {
                activePageHostAndPath = hostAndPath
                if (newSc != null) {
                    // Move matching shortcode to top if already captured; don't wipe!
                    _detectedStreams.update { list ->
                        val match = list.firstOrNull { it.shortcode == newSc }
                        if (match != null) listOf(match) + list.filterNot { it.id == match.id } else list
                    }
                }
            }
            return
        }

        if (!isFullPageLoad && hostAndPath == activePageHostAndPath) return
        activeYouTubeVideoId = null
        activePageHostAndPath = hostAndPath
        resetPageDetectedState()
    }

    private fun resetPageDetectedState() {
        parsedManifestUrls.clear()
        probedVimeoChunks.clear()
        pendingYtVideo.clear()
        pendingYtAudio.clear()
        pendingIgCdnVideo.clear()
        pendingIgCdnAudio.clear()
        _detectedStreams.value = emptyList()
    }

    /**
     * Fallback Instagram CDN stream assembler when IG plays MSE `blob:` video in WebView:
     * pairs intercepted cdninstagram video + audio tracks (stripped of bytestart/byteend) into one Mux-ready IG card.
     */
    fun attachInstagramCdnTrack(
        isAudio: Boolean,
        cleanUrl: String,
        pageUrl: String?,
        pageTitle: String?
    ) {
        val sc = Regex("""/(?:reel|reels|p)/([a-zA-Z0-9_-]+)""").find(pageUrl.orEmpty())?.groupValues?.getOrNull(1)
            ?: "active_ig"
        if (isAudio) {
            pendingIgCdnAudio[sc] = cleanUrl
        } else {
            pendingIgCdnVideo[sc] = cleanUrl
        }

        val existing = _detectedStreams.value.firstOrNull {
            it.type == StreamType.INSTAGRAM && (it.shortcode == sc || sc == "active_ig")
        }
        // Never overwrite rich GraphQL/SSR formats if already extracted with real resolutions
        if (existing != null && existing.parsed && existing.formats.any { !it.isAudioOnly && it.height > 0 }) {
            return
        }

        val vUrl = pendingIgCdnVideo[sc] ?: existing?.url?.takeIf { !it.contains("instagram.com/") }
        val aUrl = pendingIgCdnAudio[sc] ?: existing?.audioUrl
        if (vUrl.isNullOrBlank()) return

        val reelPageUrl = if (sc != "active_ig") "https://www.instagram.com/reel/$sc/" else (pageUrl ?: vUrl)
        val title = SmartName.bestDisplayTitle(pageTitle, vUrl, reelPageUrl)
        val formats = buildList {
            add(
                net.mediasniff.android.core.FormatOption(
                    id = "ig_cdn_best",
                    label = if (aUrl != null) "HD Mux (Video + Audio)" else "MP4 Video",
                    selector = "bestvideo+bestaudio/best",
                    height = 1080,
                    ext = "mp4",
                    isDash = aUrl != null,
                    isDirect = aUrl == null,
                    directUrl = vUrl,
                    audioUrl = aUrl
                )
            )
            if (aUrl != null) {
                add(
                    net.mediasniff.android.core.FormatOption(
                        id = "ig_cdn_audio",
                        label = "Audio Only (M4A)",
                        selector = "bestaudio/best",
                        ext = "m4a",
                        isAudioOnly = true,
                        directUrl = aUrl
                    )
                )
            }
        }

        upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId("instagram", if (sc != "active_ig") sc else reelPageUrl),
                url = vUrl,
                pageUrl = reelPageUrl,
                title = title,
                type = StreamType.INSTAGRAM,
                headers = mapOf("Referer" to "https://www.instagram.com/"),
                formats = formats,
                audioUrl = aUrl,
                shortcode = sc.takeIf { it != "active_ig" },
                qualityLabel = if (aUrl != null) "HD Mux" else "MP4",
                parsed = false
            )
        )
    }

    /**
     * Retroactively updates generic/placeholder stream titles when WebChromeClient receives the real page title.
     */
    fun onPageTitleReceived(pageUrl: String?, rawTitle: String?) {
        val cleaned = SmartName.cleanTitle(rawTitle)
        if (SmartName.isGenericTitle(cleaned)) return
        _detectedStreams.update { list ->
            list.map { item ->
                if (item.type == StreamType.YOUTUBE || item.type == StreamType.INSTAGRAM) return@map item
                if (SmartName.isGenericTitle(item.title) || item.title.endsWith(" Video")) {
                    item.copy(title = cleaned)
                } else {
                    item
                }
            }
        }
    }

    fun tryUpgradeVimeoChunk(chunkUrl: String, headers: Map<String, String>, pageUrl: String?, pageTitle: String?) {
        val dirKey = chunkUrl.substringBefore("?").substringBeforeLast('/')
        if (!probedVimeoChunks.add(dirKey)) return
        val candidates = StreamFilters.buildVimeoMasterCandidates(chunkUrl)
        if (candidates.isEmpty()) return

        scope.launch {
            for (cand in candidates) {
                val parsed = runCatching {
                    hlsDashEngine.parseManifestToStream(
                        manifestUrl = cand,
                        headers = headers,
                        pageUrl = pageUrl,
                        titleHint = SmartName.bestDisplayTitle(pageTitle, cand, pageUrl)
                    )
                }.getOrNull()
                if (parsed != null && parsed.formats.isNotEmpty()) {
                    upsertStream(parsed.copy(type = StreamType.VIMEO))
                    return@launch
                }
            }
        }
    }

    fun upsertStream(stream: DetectedStream, preloadedManifest: String? = null) {
        if (StreamFilters.isSegmentOrCdnChunk(stream.url)) return

        val canonicalUrl = if (stream.type == StreamType.DIRECT) {
            StreamFilters.canonicalDirectUrl(stream.url)
        } else {
            stream.url
        }

        val resolvedTitle = if (stream.type == StreamType.YOUTUBE || stream.type == StreamType.INSTAGRAM) {
            stream.title.ifBlank { SmartName.bestDisplayTitle(null, canonicalUrl, stream.pageUrl) }
        } else {
            SmartName.bestDisplayTitle(stream.title, canonicalUrl, stream.pageUrl)
        }

        val normalizedStream = stream.copy(url = canonicalUrl, title = resolvedTitle)

        _detectedStreams.update { list ->
            val existingIdx = list.indexOfFirst { existing ->
                existing.id == normalizedStream.id ||
                    existing.url == normalizedStream.url ||
                    (normalizedStream.type == StreamType.YOUTUBE &&
                        existing.type == StreamType.YOUTUBE &&
                        (existing.youtubeId == normalizedStream.youtubeId || existing.youtubeId == null)) ||
                    (normalizedStream.type == StreamType.INSTAGRAM &&
                        existing.type == StreamType.INSTAGRAM &&
                        !normalizedStream.shortcode.isNullOrBlank() &&
                        existing.shortcode == normalizedStream.shortcode) ||
                    (normalizedStream.type == StreamType.VIMEO &&
                        existing.type == StreamType.VIMEO &&
                        ((!normalizedStream.vimeoId.isNullOrBlank() && existing.vimeoId == normalizedStream.vimeoId) ||
                            existing.url.substringBefore("?") == normalizedStream.url.substringBefore("?")))
            }

            if (existingIdx >= 0) {
                val existing = list[existingIdx]
                val pAudio = normalizedStream.youtubeId?.let { pendingYtAudio[it] }.orEmpty()
                val pVideo = normalizedStream.youtubeId?.let { pendingYtVideo[it] }.orEmpty()
                val mergedVideoMap = existing.directVideoUrls + pVideo + normalizedStream.directVideoUrls
                val mergedAudioMap = existing.directAudioUrls + pAudio + normalizedStream.directAudioUrls
                val mergedFormats = when {
                    normalizedStream.parsed && normalizedStream.formats.isNotEmpty() -> normalizedStream.formats
                    existing.parsed && existing.formats.isNotEmpty() -> existing.formats
                    normalizedStream.formats.size > existing.formats.size -> normalizedStream.formats
                    else -> existing.formats
                }
                val nextTitle = when {
                    !SmartName.isGenericTitle(normalizedStream.title) && !normalizedStream.title.endsWith(" Video") -> normalizedStream.title
                    !SmartName.isGenericTitle(existing.title) -> existing.title
                    else -> normalizedStream.title
                }

                val merged = existing.copy(
                    url = if (normalizedStream.parsed || existing.url.isBlank()) normalizedStream.url else existing.url,
                    pageUrl = normalizedStream.pageUrl ?: existing.pageUrl,
                    title = nextTitle,
                    thumbnailUrl = normalizedStream.thumbnailUrl ?: existing.thumbnailUrl,
                    durationSec = if (normalizedStream.durationSec > 0) normalizedStream.durationSec else existing.durationSec,
                    uploader = normalizedStream.uploader ?: existing.uploader,
                    headers = existing.headers + normalizedStream.headers,
                    formats = mergedFormats,
                    audioRenditions = if (normalizedStream.audioRenditions.isNotEmpty()) normalizedStream.audioRenditions else existing.audioRenditions,
                    subtitles = if (normalizedStream.subtitles.isNotEmpty()) normalizedStream.subtitles else existing.subtitles,
                    directVideoUrls = mergedVideoMap,
                    directAudioUrls = mergedAudioMap,
                    audioUrl = normalizedStream.audioUrl ?: existing.audioUrl ?: mergedAudioMap["mp4"] ?: mergedAudioMap["default"],
                    visitorData = normalizedStream.visitorData ?: existing.visitorData,
                    cachedManifestContent = preloadedManifest ?: normalizedStream.cachedManifestContent ?: existing.cachedManifestContent,
                    youtubeId = normalizedStream.youtubeId ?: existing.youtubeId,
                    vimeoId = normalizedStream.vimeoId ?: existing.vimeoId,
                    shortcode = normalizedStream.shortcode ?: existing.shortcode,
                    qualityLabel = normalizedStream.qualityLabel ?: existing.qualityLabel,
                    isDrm = existing.isDrm || normalizedStream.isDrm,
                    isLive = existing.isLive || normalizedStream.isLive,
                    parsed = existing.parsed || normalizedStream.parsed,
                    detectedAt = System.currentTimeMillis()
                )
                list.toMutableList().apply { set(existingIdx, merged) }
            } else {
                val pAudio = normalizedStream.youtubeId?.let { pendingYtAudio[it] }.orEmpty()
                val pVideo = normalizedStream.youtubeId?.let { pendingYtVideo[it] }.orEmpty()
                val enriched = normalizedStream.copy(
                    directVideoUrls = pVideo + normalizedStream.directVideoUrls,
                    directAudioUrls = pAudio + normalizedStream.directAudioUrls,
                    audioUrl = normalizedStream.audioUrl ?: pAudio["mp4"] ?: pAudio["default"],
                    cachedManifestContent = preloadedManifest ?: normalizedStream.cachedManifestContent
                )
                val cleaned = if (enriched.type == StreamType.INSTAGRAM) {
                    list.filterNot { it.type == StreamType.DIRECT && StreamFilters.isInstagramCdn(it.url) }
                } else {
                    list
                }
                (listOf(enriched) + cleaned).take(40)
            }
        }

        val shouldParseNow = (!normalizedStream.parsed && parsedManifestUrls.add(normalizedStream.url)) ||
            (!preloadedManifest.isNullOrBlank() && parsedManifestUrls.add("${normalizedStream.url}#preloaded"))

        if (shouldParseNow &&
            (normalizedStream.type == StreamType.HLS ||
                normalizedStream.type == StreamType.DASH ||
                normalizedStream.type == StreamType.VIMEO ||
                normalizedStream.url.contains("master.json", ignoreCase = true))
        ) {
            scope.launch {
                val parsed = hlsDashEngine.parseManifestToStream(
                    manifestUrl = normalizedStream.url,
                    headers = normalizedStream.headers,
                    pageUrl = normalizedStream.pageUrl,
                    titleHint = normalizedStream.title,
                    preloadedContent = preloadedManifest
                ) ?: return@launch
                upsertStream(parsed.copy(id = normalizedStream.id, type = normalizedStream.type, cachedManifestContent = preloadedManifest))
            }
        }
    }

    fun attachYouTubeRuntimeStream(
        videoId: String,
        isAudio: Boolean,
        key: String,
        cleanUrl: String,
        pageUrl: String?,
        titleHint: String?
    ) {
        if (isAudio) {
            val map = pendingYtAudio.getOrPut(videoId) { ConcurrentHashMap() }
            map[key] = cleanUrl
            if (key == "mp4" || !map.containsKey("default")) map["default"] = cleanUrl
        } else {
            val map = pendingYtVideo.getOrPut(videoId) { ConcurrentHashMap() }
            map[key] = cleanUrl
            map["default"] = cleanUrl
        }

        val existingYt = _detectedStreams.value.firstOrNull {
            it.type == StreamType.YOUTUBE && (it.youtubeId == videoId || it.youtubeId == null)
        }
        if (existingYt != null) {
            upsertStream(
                existingYt.copy(
                    youtubeId = videoId,
                    directVideoUrls = if (!isAudio) mapOf(key to cleanUrl, "default" to cleanUrl) else emptyMap(),
                    directAudioUrls = if (isAudio) mapOf(key to cleanUrl, "default" to cleanUrl) else emptyMap(),
                    audioUrl = if (isAudio) cleanUrl else existingYt.audioUrl
                )
            )
        } else if (!isAudio) {
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"
            upsertStream(
                DetectedStream(
                    id = Protocol.generateMediaId("youtube", watchUrl),
                    url = watchUrl,
                    pageUrl = pageUrl ?: watchUrl,
                    title = titleHint?.takeIf { it.isNotBlank() && it != "YouTube" } ?: "YouTube Video $videoId",
                    type = StreamType.YOUTUBE,
                    thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    youtubeId = videoId,
                    directVideoUrls = mapOf(key to cleanUrl, "default" to cleanUrl),
                    directAudioUrls = pendingYtAudio[videoId].orEmpty(),
                    audioUrl = pendingYtAudio[videoId]?.get("mp4") ?: pendingYtAudio[videoId]?.get("default")
                )
            )
        }
    }

    fun clearDetectedStreams() {
        parsedManifestUrls.clear()
        probedVimeoChunks.clear()
        _detectedStreams.value = emptyList()
    }

    fun enqueueTask(task: DownloadTask) {
        pendingTaskSpecs[task.id] = task
        _downloads.update { list -> listOf(task) + list.filterNot { it.id == task.id } }
    }

    fun consumePendingTask(jobId: String): DownloadTask? = pendingTaskSpecs.remove(jobId)

    fun updateTask(
        jobId: String,
        status: DownloadStatus? = null,
        progress: Float? = null,
        etaSeconds: Long? = null,
        statusLine: String? = null,
        outputUri: String? = null,
        outputPathLabel: String? = null,
        fileSizeBytes: Long? = null,
        errorMessage: String? = null,
        errorType: ErrorType? = null,
        canOfferYtDlpFallback: Boolean? = null
    ) {
        var shouldPersist = false
        _downloads.update { list ->
            list.map { item ->
                if (item.id != jobId) return@map item
                val nextStatus = status ?: item.status
                val isTerminal = nextStatus in setOf(
                    DownloadStatus.COMPLETED,
                    DownloadStatus.FAILED,
                    DownloadStatus.CANCELLED
                )
                if (isTerminal) shouldPersist = true
                item.copy(
                    status = nextStatus,
                    progress = progress ?: item.progress,
                    etaSeconds = etaSeconds ?: item.etaSeconds,
                    statusLine = statusLine ?: item.statusLine,
                    outputUri = outputUri ?: item.outputUri,
                    outputPathLabel = outputPathLabel ?: item.outputPathLabel,
                    fileSizeBytes = fileSizeBytes ?: item.fileSizeBytes,
                    errorMessage = errorMessage ?: item.errorMessage,
                    errorType = errorType ?: item.errorType,
                    canOfferYtDlpFallback = canOfferYtDlpFallback ?: item.canOfferYtDlpFallback,
                    completedAt = if (isTerminal) System.currentTimeMillis() else item.completedAt
                )
            }
        }
        if (shouldPersist) persistHistory()
    }

    fun removeDownload(jobId: String) {
        pendingTaskSpecs.remove(jobId)
        _downloads.update { it.filterNot { item -> item.id == jobId } }
        persistHistory()
    }

    fun clearCompleted() {
        _downloads.update { it.filter { item -> item.status == DownloadStatus.RUNNING || item.status == DownloadStatus.QUEUED } }
        persistHistory()
    }

    private fun persistHistory() {
        val snapshot = _downloads.value
        scope.launch { historyStore.save(snapshot) }
    }
}
