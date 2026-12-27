package net.mediasniff.android.data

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
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.engine.HlsDashEngine
import java.util.concurrent.ConcurrentHashMap

/**
 * Reactive registry mirroring service-worker.js's per-tab mediaRegistry:
 * - Scopes detected streams to the active page (clears on navigation)
 * - Filters out segment/CDN chunk noise
 * - Attaches runtime googlevideo video/audio URLs onto the active YouTube card
 * - Asynchronously parses HLS/DASH/Vimeo manifests in the background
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
    private val pendingYtVideo = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val pendingYtAudio = ConcurrentHashMap<String, MutableMap<String, String>>()

    @Volatile
    private var activePageKey: String? = null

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

    fun onPageNavigated(newUrl: String) {
        val normalized = newUrl.substringBefore('#')
        if (normalized == activePageKey) return
        activePageKey = normalized
        parsedManifestUrls.clear()
        pendingYtVideo.clear()
        pendingYtAudio.clear()
        _detectedStreams.value = emptyList()
    }

    fun upsertStream(stream: DetectedStream, preloadedManifest: String? = null) {
        if (StreamFilters.isSegmentOrCdnChunk(stream.url)) return

        val canonicalUrl = if (stream.type == StreamType.DIRECT) {
            StreamFilters.canonicalDirectUrl(stream.url)
        } else {
            stream.url
        }

        val normalizedStream = stream.copy(url = canonicalUrl)

        _detectedStreams.update { list ->
            // On YouTube, merge with existing YouTube card for same videoId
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
                        !normalizedStream.vimeoId.isNullOrBlank() &&
                        existing.vimeoId == normalizedStream.vimeoId)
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

                val merged = existing.copy(
                    url = if (normalizedStream.parsed || existing.url.isBlank()) normalizedStream.url else existing.url,
                    pageUrl = normalizedStream.pageUrl ?: existing.pageUrl,
                    title = if (normalizedStream.title.isNotBlank() && normalizedStream.title != "Untitled") normalizedStream.title else existing.title,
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
                    audioUrl = normalizedStream.audioUrl ?: pAudio["mp4"] ?: pAudio["default"]
                )
                // Drop generic DOM/Direct stubs when a richer YouTube/Instagram/Vimeo card arrives
                val cleaned = if (enriched.type == StreamType.INSTAGRAM) {
                    list.filterNot { it.type == StreamType.DIRECT && StreamFilters.isInstagramCdn(it.url) }
                } else {
                    list
                }
                (listOf(enriched) + cleaned).take(40)
            }
        }

        // Background manifest parsing for HLS / DASH / Vimeo master.json
        if (!normalizedStream.parsed &&
            (normalizedStream.type == StreamType.HLS ||
                normalizedStream.type == StreamType.DASH ||
                normalizedStream.url.contains("master.json", ignoreCase = true)) &&
            parsedManifestUrls.add(normalizedStream.url)
        ) {
            scope.launch {
                val parsed = hlsDashEngine.parseManifestToStream(
                    manifestUrl = normalizedStream.url,
                    headers = normalizedStream.headers,
                    pageUrl = normalizedStream.pageUrl,
                    titleHint = normalizedStream.title,
                    preloadedContent = preloadedManifest
                ) ?: return@launch
                upsertStream(parsed.copy(id = normalizedStream.id, type = normalizedStream.type))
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
                    id = net.mediasniff.android.core.Protocol.generateMediaId("youtube", watchUrl),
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
        errorType: ErrorType? = null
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
