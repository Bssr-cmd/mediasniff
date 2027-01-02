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
import net.mediasniff.android.core.AudioOption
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

    private val _detectedStreamsByTab = MutableStateFlow<Map<String, List<DetectedStream>>>(emptyMap())
    val detectedStreamsByTab: StateFlow<Map<String, List<DetectedStream>>> = _detectedStreamsByTab.asStateFlow()

    private val _detectedStreams = MutableStateFlow<List<DetectedStream>>(emptyList())
    val detectedStreams: StateFlow<List<DetectedStream>> = _detectedStreams.asStateFlow()

    private val _blockedCount = MutableStateFlow(0)
    val blockedCount: StateFlow<Int> = _blockedCount.asStateFlow()

    data class PlaybackMetadata(
        val playing: Boolean = false,
        val ended: Boolean = false,
        val byUser: Boolean = false,
        val title: String? = null,
        val artist: String? = null,
        val artworkUrl: String? = null,
        val durationMs: Long = 0L,
        val positionMs: Long = 0L,
        val playbackSpeed: Float = 1f,
        val pageUrl: String? = null
    )

    private val _isMediaPlaying = MutableStateFlow(false)
    val isMediaPlaying: StateFlow<Boolean> = _isMediaPlaying.asStateFlow()

    private val _playingTitle = MutableStateFlow<String?>(null)
    val playingTitle: StateFlow<String?> = _playingTitle.asStateFlow()

    private val _playbackMetadata = MutableStateFlow(PlaybackMetadata())
    val playbackMetadata: StateFlow<PlaybackMetadata> = _playbackMetadata.asStateFlow()

    fun updateMediaPlayState(
        playing: Boolean,
        title: String?,
        ended: Boolean = false,
        byUser: Boolean = false,
        artist: String? = null,
        artworkUrl: String? = null,
        durationMs: Long = -1L,
        positionMs: Long = -1L,
        playbackSpeed: Float = 1f,
        pageUrl: String? = null
    ) {
        _isMediaPlaying.value = playing
        val cleanTitle = title?.takeIf { it.isNotBlank() }
        if (cleanTitle != null) {
            _playingTitle.value = cleanTitle
        }
        _playbackMetadata.update { cur ->
            cur.copy(
                playing = playing,
                ended = ended,
                byUser = byUser,
                title = cleanTitle ?: cur.title,
                artist = artist?.takeIf { it.isNotBlank() } ?: cur.artist,
                artworkUrl = artworkUrl?.takeIf { it.startsWith("http", ignoreCase = true) } ?: cur.artworkUrl,
                durationMs = if (durationMs >= 0L) durationMs else cur.durationMs,
                positionMs = if (positionMs >= 0L) positionMs else cur.positionMs,
                playbackSpeed = if (playbackSpeed > 0f) playbackSpeed else 1f,
                pageUrl = pageUrl?.takeIf { it.isNotBlank() } ?: cur.pageUrl
            )
        }
    }

    private val _downloads = MutableStateFlow<List<DownloadTask>>(emptyList())
    val downloads: StateFlow<List<DownloadTask>> = _downloads.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    private val _engineError = MutableStateFlow<String?>(null)
    val engineError: StateFlow<String?> = _engineError.asStateFlow()

    private class TabSnifferState {
        val parsedManifestUrls = ConcurrentHashMap.newKeySet<String>()
        val probedVimeoChunks = ConcurrentHashMap.newKeySet<String>()
        val probedMasterPlaylists = ConcurrentHashMap.newKeySet<String>()
        val pendingYtVideo = ConcurrentHashMap<String, MutableMap<String, String>>()
        val pendingYtAudio = ConcurrentHashMap<String, MutableMap<String, String>>()
        val pendingIgCdnVideo = ConcurrentHashMap<String, String>()
        val pendingIgCdnAudio = ConcurrentHashMap<String, String>()
        @Volatile var pendingYtPoToken: Pair<String?, String>? = null
        @Volatile var activePageHostAndPath: String? = null
        @Volatile var activeYouTubeVideoId: String? = null
        @Volatile var activePageThumbnail: String? = null

        fun reset() {
            parsedManifestUrls.clear()
            probedVimeoChunks.clear()
            probedMasterPlaylists.clear()
            pendingYtVideo.clear()
            pendingYtAudio.clear()
            pendingIgCdnVideo.clear()
            pendingIgCdnAudio.clear()
            pendingYtPoToken = null
            activePageThumbnail = null
        }
    }

    private val pendingTaskSpecs = ConcurrentHashMap<String, DownloadTask>()
    private val pendingQueueOrder = ArrayDeque<String>()
    private val queueLock = Any()
    private val tabStates = ConcurrentHashMap<String, TabSnifferState>()
    private val tabLock = Any()

    @Volatile
    private var activeBrowserTabId: String = "tab_1"

    private fun stateFor(tabId: String): TabSnifferState =
        tabStates.getOrPut(tabId) { TabSnifferState() }

    private fun getTabStreams(tabId: String): List<DetectedStream> =
        _detectedStreamsByTab.value[tabId].orEmpty()

    private fun updateTabStreams(tabId: String, transform: (List<DetectedStream>) -> List<DetectedStream>) {
        synchronized(tabLock) {
            val currentMap = _detectedStreamsByTab.value
            val updatedList = transform(currentMap[tabId].orEmpty())
            val nextMap = currentMap.toMutableMap().apply { put(tabId, updatedList) }
            _detectedStreamsByTab.value = nextMap
            if (tabId == activeBrowserTabId) {
                _detectedStreams.value = updatedList
            }
        }
    }

    fun setActiveTab(tabId: String) {
        activeBrowserTabId = tabId
        synchronized(tabLock) {
            _detectedStreams.value = _detectedStreamsByTab.value[tabId].orEmpty()
        }
    }

    fun removeTab(tabId: String) {
        tabStates.remove(tabId)
        synchronized(tabLock) {
            val nextMap = _detectedStreamsByTab.value - tabId
            _detectedStreamsByTab.value = nextMap
            if (activeBrowserTabId == tabId) {
                _detectedStreams.value = emptyList()
            }
        }
    }

    fun incrementBlockedCount() {
        _blockedCount.update { it + 1 }
    }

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
    fun onPageNavigated(newUrl: String, isFullPageLoad: Boolean = false, tabId: String = activeBrowserTabId) {
        val st = stateFor(tabId)
        val parsed = runCatching { Uri.parse(newUrl) }.getOrNull()
        val host = parsed?.host.orEmpty().lowercase(Locale.US)
        val path = parsed?.path.orEmpty()
        val hostAndPath = "$host$path"

        if (StreamFilters.isYouTubeUrl(newUrl)) {
            val ytId = Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/)([a-zA-Z0-9_-]{11})""")
                .find(newUrl)?.groupValues?.getOrNull(1)
            if (ytId != null && ytId == st.activeYouTubeVideoId) return
            if (ytId == null && !isFullPageLoad && host == st.activePageHostAndPath?.substringBefore('/')) return
            st.activeYouTubeVideoId = ytId
            st.activePageHostAndPath = hostAndPath
            resetPageDetectedState(tabId)
            _playbackMetadata.update { cur ->
                cur.copy(
                    artworkUrl = ytId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" },
                    pageUrl = newUrl
                )
            }
            return
        }

        // On Instagram: keep detected reels when navigating inside /reels/ feed or query-param updates;
        // only clear when navigating to a completely different host or explicitly switching to another shortcode
        if ("instagram.com" in host) {
            val newSc = Regex("""/(?:reel|reels|p)/([a-zA-Z0-9_-]+)""").find(path)?.groupValues?.getOrNull(1)
            val prevHost = st.activePageHostAndPath?.substringBefore('/')
            if (prevHost != null && "instagram.com" !in prevHost) {
                st.activePageHostAndPath = hostAndPath
                st.activeYouTubeVideoId = null
                resetPageDetectedState(tabId)
            } else {
                st.activePageHostAndPath = hostAndPath
                if (newSc != null) {
                    // Move matching shortcode to top if already captured; don't wipe!
                    updateTabStreams(tabId) { list ->
                        val match = list.firstOrNull { it.shortcode == newSc }
                        if (match != null) listOf(match) + list.filterNot { it.id == match.id } else list
                    }
                }
            }
            return
        }

        if (!isFullPageLoad && hostAndPath == st.activePageHostAndPath) return
        st.activeYouTubeVideoId = null
        st.activePageHostAndPath = hostAndPath
        resetPageDetectedState(tabId)
        _playbackMetadata.update { cur ->
            if (cur.pageUrl != newUrl) cur.copy(artworkUrl = null, pageUrl = newUrl) else cur
        }
    }

    private fun resetPageDetectedState(tabId: String) {
        stateFor(tabId).reset()
        updateTabStreams(tabId) { emptyList() }
    }

    fun onPageThumbnailReceived(thumbUrl: String?, tabId: String = activeBrowserTabId) {
        val clean = thumbUrl?.takeIf { it.startsWith("http", ignoreCase = true) } ?: return
        stateFor(tabId).activePageThumbnail = clean
        updateTabStreams(tabId) { list ->
            list.map { item ->
                if (item.thumbnailUrl.isNullOrBlank()) item.copy(thumbnailUrl = clean) else item
            }
        }
        val activeUrls = getTabStreams(tabId).flatMap { listOfNotNull(it.url, it.pageUrl) }.toSet()
        _downloads.update { list ->
            list.map { task ->
                if (task.thumbnailUrl.isNullOrBlank() &&
                    (task.url in activeUrls || task.cookieDomainUrl in activeUrls)
                ) {
                    task.copy(thumbnailUrl = clean)
                } else {
                    task
                }
            }
        }
    }

    /**
     * Fallback Instagram CDN stream assembler when IG plays MSE `blob:` video in WebView:
     * pairs intercepted cdninstagram video + audio tracks (stripped of bytestart/byteend) into one Mux-ready IG card.
     */
    fun attachInstagramCdnTrack(
        isAudio: Boolean,
        cleanUrl: String,
        pageUrl: String?,
        pageTitle: String?,
        tabId: String = activeBrowserTabId
    ) {
        val st = stateFor(tabId)
        val sc = Regex("""/(?:reel|reels|p)/([a-zA-Z0-9_-]+)""").find(pageUrl.orEmpty())?.groupValues?.getOrNull(1)
            ?: "active_ig"
        if (isAudio) {
            st.pendingIgCdnAudio[sc] = cleanUrl
        } else {
            st.pendingIgCdnVideo[sc] = cleanUrl
        }

        val existing = getTabStreams(tabId).firstOrNull {
            it.type == StreamType.INSTAGRAM && (it.shortcode == sc || sc == "active_ig")
        }
        // Never overwrite rich GraphQL/SSR formats if already extracted with real resolutions
        if (existing != null && existing.parsed && existing.formats.any { !it.isAudioOnly && it.height > 0 }) {
            return
        }

        val vUrl = st.pendingIgCdnVideo[sc] ?: existing?.url?.takeIf { !it.contains("instagram.com/") }
        val aUrl = st.pendingIgCdnAudio[sc] ?: existing?.audioUrl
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
                headers = mapOf("Referer" to "https://www.instagram.com/", "Origin" to "https://www.instagram.com"),
                formats = formats,
                audioUrl = aUrl,
                shortcode = sc.takeIf { it != "active_ig" },
                qualityLabel = if (aUrl != null) "HD Mux" else "MP4",
                parsed = false
            ),
            tabId = tabId
        )
    }

    /**
     * Retroactively updates generic/placeholder stream titles when WebChromeClient receives the real page title.
     */
    fun onPageTitleReceived(pageUrl: String?, rawTitle: String?, tabId: String = activeBrowserTabId) {
        val cleaned = SmartName.cleanTitle(rawTitle)
        if (SmartName.isGenericTitle(cleaned)) return
        updateTabStreams(tabId) { list ->
            list.map { item ->
                if (SmartName.isGenericTitle(item.title) || item.title.endsWith(" Video") || item.title.startsWith("Instagram Reel ")) {
                    item.copy(title = cleaned)
                } else {
                    item
                }
            }
        }
    }

    fun tryUpgradeVimeoChunk(
        chunkUrl: String,
        headers: Map<String, String>,
        pageUrl: String?,
        pageTitle: String?,
        tabId: String = activeBrowserTabId
    ) {
        val st = stateFor(tabId)
        val rootKey = StreamFilters.extractVimeoRootKey(chunkUrl)
            ?: chunkUrl.substringBefore("?").substringBeforeLast('/')
        if (!st.probedVimeoChunks.add(rootKey)) return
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
                    val hasVimeoAudio = parsed.audioRenditions.isNotEmpty() || !parsed.audioUrl.isNullOrBlank()
                    if (cand.contains(".m3u8") && !hasVimeoAudio && candidates.any { it.contains("master.json") }) {
                        // Prefer master.json or full master if playlist.m3u8 had no separate/master variants
                        if (parsed.cachedManifestContent.isNullOrBlank()) continue
                    }
                    upsertStream(parsed.copy(type = StreamType.VIMEO), tabId = tabId)
                    return@launch
                }
            }
        }
    }

    private fun tryUpgradeToMasterPlaylist(childStream: DetectedStream, tabId: String) {
        val st = stateFor(tabId)
        val baseKey = StreamFilters.getBaseUrl(childStream.url)
        if (!st.probedMasterPlaylists.add(baseKey)) return
        val candidates = StreamFilters.buildGenericMasterCandidates(childStream.url)
        if (candidates.isEmpty()) return

        scope.launch {
            for (cand in candidates) {
                val parsed = runCatching {
                    hlsDashEngine.parseManifestToStream(
                        manifestUrl = cand,
                        headers = childStream.headers,
                        pageUrl = childStream.pageUrl,
                        titleHint = childStream.title
                    )
                }.getOrNull() ?: continue

                val isRicherMaster = !parsed.cachedManifestContent.isNullOrBlank() ||
                    parsed.audioRenditions.isNotEmpty() ||
                    parsed.formats.count { !it.isAudioOnly } > 1
                val childFile = childStream.url.substringBefore("?").substringAfterLast('/')
                val childBase = StreamFilters.getBaseUrl(childStream.url)
                val referencesChild = parsed.formats.any { f ->
                    val fu = f.directUrl ?: return@any false
                    fu == childStream.url || StreamFilters.getBaseUrl(fu) == childBase
                } || (childFile.isNotBlank() && parsed.cachedManifestContent?.contains(childFile) == true)
                if (isRicherMaster && referencesChild) {
                    upsertStream(
                        parsed.copy(
                            id = childStream.id,
                            thumbnailUrl = parsed.thumbnailUrl ?: childStream.thumbnailUrl,
                            durationSec = if (parsed.durationSec > 0L) parsed.durationSec else childStream.durationSec
                        ),
                        tabId = tabId
                    )
                    return@launch
                }
            }
        }
    }

    fun upsertStream(stream: DetectedStream, preloadedManifest: String? = null, tabId: String = activeBrowserTabId) {
        val st = stateFor(tabId)
        if (stream.type != StreamType.INSTAGRAM && StreamFilters.isSegmentOrCdnChunk(stream.url)) return

        val canonicalUrl = if (stream.type == StreamType.DIRECT) {
            StreamFilters.canonicalDirectUrl(stream.url)
        } else {
            stream.url
        }
        val incomingBase = StreamFilters.getBaseUrl(canonicalUrl)
        val incomingVimeoRoot = StreamFilters.extractVimeoRootKey(canonicalUrl)

        val resolvedTitle = if (stream.type == StreamType.YOUTUBE || stream.type == StreamType.INSTAGRAM) {
            stream.title.ifBlank { SmartName.bestDisplayTitle(null, canonicalUrl, stream.pageUrl) }
        } else {
            SmartName.bestDisplayTitle(stream.title, canonicalUrl, stream.pageUrl)
        }
        val resolvedThumb = stream.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: if (stream.type == StreamType.YOUTUBE && !stream.youtubeId.isNullOrBlank()) {
                "https://i.ytimg.com/vi/${stream.youtubeId}/hqdefault.jpg"
            } else {
                st.activePageThumbnail
            }

        val normalizedStream = stream.copy(url = canonicalUrl, title = resolvedTitle, thumbnailUrl = resolvedThumb)

        // Do not spawn standalone cards for child variant/audio playlists that already belong to an existing master stream
        if (!normalizedStream.parsed && normalizedStream.type != StreamType.YOUTUBE && normalizedStream.type != StreamType.INSTAGRAM) {
            val isAlreadyChild = getTabStreams(tabId).any { existing ->
                existing.id != normalizedStream.id &&
                    existing.url != canonicalUrl &&
                    StreamFilters.getBaseUrl(existing.url) != incomingBase &&
                    (existing.formats.any { f ->
                        val fu = f.directUrl ?: return@any false
                        fu == canonicalUrl || StreamFilters.getBaseUrl(fu) == incomingBase
                    } || existing.audioRenditions.any { a ->
                        a.url == canonicalUrl || StreamFilters.getBaseUrl(a.url) == incomingBase
                    })
            }
            if (isAlreadyChild) return
        }

        updateTabStreams(tabId) { list ->
            val existingIdx = list.indexOfFirst { existing ->
                existing.id == normalizedStream.id ||
                    existing.url == normalizedStream.url ||
                    (normalizedStream.type != StreamType.YOUTUBE &&
                        existing.type != StreamType.YOUTUBE &&
                        StreamFilters.getBaseUrl(existing.url) == incomingBase) ||
                    (normalizedStream.type == StreamType.YOUTUBE &&
                        existing.type == StreamType.YOUTUBE &&
                        (existing.youtubeId == normalizedStream.youtubeId || existing.youtubeId == null)) ||
                    (normalizedStream.type == StreamType.INSTAGRAM &&
                        existing.type == StreamType.INSTAGRAM &&
                        !normalizedStream.shortcode.isNullOrBlank() &&
                        existing.shortcode == normalizedStream.shortcode) ||
                    ((normalizedStream.type == StreamType.VIMEO || incomingVimeoRoot != null) &&
                        (existing.type == StreamType.VIMEO || StreamFilters.extractVimeoRootKey(existing.url) != null) &&
                        ((!normalizedStream.vimeoId.isNullOrBlank() && existing.vimeoId == normalizedStream.vimeoId) ||
                            (incomingVimeoRoot != null && StreamFilters.extractVimeoRootKey(existing.url) == incomingVimeoRoot)))
            }

            if (existingIdx >= 0) {
                val existing = list[existingIdx]
                val pAudio = normalizedStream.youtubeId?.let { st.pendingYtAudio[it] }.orEmpty()
                val pVideo = normalizedStream.youtubeId?.let { st.pendingYtVideo[it] }.orEmpty()
                val mergedVideoMap = existing.directVideoUrls + pVideo + normalizedStream.directVideoUrls
                val mergedAudioMap = existing.directAudioUrls + pAudio + normalizedStream.directAudioUrls
                val mergedFormats = when {
                    normalizedStream.parsed && normalizedStream.formats.isNotEmpty() -> normalizedStream.formats
                    existing.parsed && existing.formats.isNotEmpty() -> existing.formats
                    normalizedStream.formats.size > existing.formats.size -> normalizedStream.formats
                    else -> existing.formats
                }
                val mergedAudios = (existing.audioRenditions + normalizedStream.audioRenditions)
                    .distinctBy { StreamFilters.getBaseUrl(it.url) }
                val nextTitle = when {
                    !SmartName.isGenericTitle(normalizedStream.title) && !normalizedStream.title.endsWith(" Video") -> normalizedStream.title
                    !SmartName.isGenericTitle(existing.title) -> existing.title
                    else -> normalizedStream.title
                }
                val nextType = if (existing.type == StreamType.VIMEO || normalizedStream.type == StreamType.VIMEO) {
                    StreamType.VIMEO
                } else {
                    existing.type
                }
                val merged = existing.copy(
                    url = if (normalizedStream.parsed || existing.url.isBlank()) normalizedStream.url else existing.url,
                    pageUrl = normalizedStream.pageUrl ?: existing.pageUrl,
                    title = nextTitle,
                    type = nextType,
                    thumbnailUrl = normalizedStream.thumbnailUrl ?: existing.thumbnailUrl,
                    durationSec = if (normalizedStream.durationSec > 0) normalizedStream.durationSec else existing.durationSec,
                    uploader = normalizedStream.uploader ?: existing.uploader,
                    headers = existing.headers + normalizedStream.headers,
                    formats = mergedFormats,
                    audioRenditions = mergedAudios,
                    subtitles = if (normalizedStream.subtitles.isNotEmpty()) normalizedStream.subtitles else existing.subtitles,
                    directVideoUrls = mergedVideoMap,
                    directAudioUrls = mergedAudioMap,
                    audioUrl = normalizedStream.audioUrl ?: existing.audioUrl ?: mergedAudioMap["mp4"] ?: mergedAudioMap["default"] ?: mergedAudios.firstOrNull()?.url,
                    visitorData = normalizedStream.visitorData ?: existing.visitorData,
                    poToken = normalizedStream.poToken ?: existing.poToken ?: st.pendingYtPoToken?.second,
                    jsUrl = normalizedStream.jsUrl ?: existing.jsUrl,
                    serverAbrStreamingUrl = normalizedStream.serverAbrStreamingUrl ?: existing.serverAbrStreamingUrl,
                    videoPlaybackUstreamerConfig = normalizedStream.videoPlaybackUstreamerConfig ?: existing.videoPlaybackUstreamerConfig,
                    rawAdaptiveFormats = if (normalizedStream.rawAdaptiveFormats.isNotEmpty()) normalizedStream.rawAdaptiveFormats else existing.rawAdaptiveFormats,
                    rawFormats = if (normalizedStream.rawFormats.isNotEmpty()) normalizedStream.rawFormats else existing.rawFormats,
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
                val updated = list.toMutableList().apply { set(existingIdx, merged) }
                pairTabAudioWithVideos(pruneChildStreams(updated, merged))
            } else {
                val pAudio = normalizedStream.youtubeId?.let { st.pendingYtAudio[it] }.orEmpty()
                val pVideo = normalizedStream.youtubeId?.let { st.pendingYtVideo[it] }.orEmpty()
                val enriched = normalizedStream.copy(
                    directVideoUrls = pVideo + normalizedStream.directVideoUrls,
                    directAudioUrls = pAudio + normalizedStream.directAudioUrls,
                    audioUrl = normalizedStream.audioUrl ?: pAudio["mp4"] ?: pAudio["default"],
                    poToken = normalizedStream.poToken ?: st.pendingYtPoToken?.let { (pVid, tok) ->
                        if (pVid == null || pVid == normalizedStream.youtubeId) tok else null
                    },
                    cachedManifestContent = preloadedManifest ?: normalizedStream.cachedManifestContent
                )
                val cleaned = if (enriched.type == StreamType.INSTAGRAM) {
                    list.filterNot {
                        (it.type == StreamType.DIRECT && StreamFilters.isInstagramCdn(it.url)) ||
                            (it.type == StreamType.INSTAGRAM && it.shortcode == null && !enriched.shortcode.isNullOrBlank())
                    }
                } else {
                    list
                }
                pairTabAudioWithVideos(pruneChildStreams(listOf(enriched) + cleaned, enriched).take(40))
            }
        }

        if (!normalizedStream.thumbnailUrl.isNullOrBlank()) {
            _downloads.update { list ->
                list.map { task ->
                    if (task.thumbnailUrl.isNullOrBlank() &&
                        (task.url == normalizedStream.url ||
                            (normalizedStream.pageUrl != null &&
                                (task.cookieDomainUrl == normalizedStream.pageUrl || task.url == normalizedStream.pageUrl)))
                    ) {
                        task.copy(thumbnailUrl = normalizedStream.thumbnailUrl)
                    } else {
                        task
                    }
                }
            }
        }

        val parseKey = incomingBase
        val shouldParseNow = (!normalizedStream.parsed && st.parsedManifestUrls.add(parseKey)) ||
            (!preloadedManifest.isNullOrBlank() && st.parsedManifestUrls.add("$parseKey#preloaded"))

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
                )
                if (parsed == null) {
                    st.parsedManifestUrls.remove(parseKey)
                    return@launch
                }
                val keepType = if (normalizedStream.type == StreamType.VIMEO) StreamType.VIMEO else parsed.type
                val finalParsed = parsed.copy(
                    id = normalizedStream.id,
                    type = keepType,
                    vimeoId = parsed.vimeoId ?: normalizedStream.vimeoId,
                    thumbnailUrl = parsed.thumbnailUrl ?: normalizedStream.thumbnailUrl,
                    cachedManifestContent = parsed.cachedManifestContent ?: preloadedManifest
                )
                upsertStream(finalParsed, tabId = tabId)
                if (finalParsed.type == StreamType.HLS &&
                    finalParsed.cachedManifestContent.isNullOrBlank() &&
                    finalParsed.audioRenditions.isEmpty() &&
                    finalParsed.formats.count { !it.isAudioOnly } <= 1
                ) {
                    tryUpgradeToMasterPlaylist(finalParsed, tabId)
                }
            }
        }
    }

    private fun isAudioOnlyStream(stream: DetectedStream): Boolean {
        val low = stream.url.lowercase(Locale.US)
        if (Regex("""\.(m4a|mp3|aac|opus|ogg|wav|flac)(\?|#|$)""", RegexOption.IGNORE_CASE).containsMatchIn(low)) {
            return true
        }
        val nonAudioFmts = stream.formats.filterNot { it.isAudioOnly }
        if (nonAudioFmts.isEmpty() && stream.formats.isNotEmpty()) return true
        if (stream.type != StreamType.YOUTUBE && stream.type != StreamType.INSTAGRAM &&
            nonAudioFmts.none { it.height > 0 } &&
            (Regex("""(?:mime=audio|type=audio|audio_only|audioonly|heaac|mp4a|(/|_|-|\.|=|\b)(?:audio|aud)(/|_|-|\.|=|\?|$))""", RegexOption.IGNORE_CASE).containsMatchIn(low) ||
                stream.qualityLabel.orEmpty().contains("audio", ignoreCase = true))
        ) {
            return true
        }
        return false
    }

    /**
     * Links page-level audio-only streams (e.g., separate .m4a / audio.m3u8) onto video streams
     * on the same tab so downloading the video automatically muxes audio and exposes audio selection.
     */
    private fun pairTabAudioWithVideos(list: List<DetectedStream>): List<DetectedStream> {
        val audioStreams = list.filter { it.type != StreamType.YOUTUBE && it.type != StreamType.INSTAGRAM && isAudioOnlyStream(it) }
        if (audioStreams.isEmpty()) return list
        val extraAudioOptions = audioStreams.map { a ->
            val ext = SmartName.inferExtension(a.url, a.type).removePrefix(".").uppercase(Locale.US)
            val baseLabel = SmartName.cleanTitle(a.title).takeIf { !SmartName.isGenericTitle(it) } ?: "Page Audio"
            AudioOption(
                id = "tab_aud_${a.id}",
                label = "$baseLabel ($ext)",
                url = a.url,
                bitrate = a.formats.firstOrNull()?.bitrate ?: 0L,
                isDash = ".m3u8" in a.url.lowercase(Locale.US) || ".mpd" in a.url.lowercase(Locale.US)
            )
        }
        return list.map { item ->
            if (item.type == StreamType.YOUTUBE || item.type == StreamType.INSTAGRAM || isAudioOnlyStream(item)) {
                return@map item
            }
            val itemBase = StreamFilters.getBaseUrl(item.url)
            val newOptions = (item.audioRenditions + extraAudioOptions.filter { StreamFilters.getBaseUrl(it.url) != itemBase })
                .distinctBy { StreamFilters.getBaseUrl(it.url) }
            if (newOptions == item.audioRenditions && item.audioUrl != null) return@map item
            val fallbackAudioUrl = item.audioUrl ?: newOptions.firstOrNull()?.url
            val updatedFormats = item.formats.map { fmt ->
                if (!fmt.isAudioOnly && fmt.audioUrl == null && fallbackAudioUrl != null && fmt.directUrl != fallbackAudioUrl) {
                    fmt.copy(audioUrl = fallbackAudioUrl)
                } else {
                    fmt
                }
            }
            item.copy(
                audioRenditions = newOptions,
                audioUrl = fallbackAudioUrl,
                formats = updatedFormats
            )
        }
    }

    private fun pruneChildStreams(list: List<DetectedStream>, master: DetectedStream): List<DetectedStream> {
        val childUrls = (master.formats.mapNotNull { it.directUrl } + master.audioRenditions.map { it.url })
            .filter { it != master.url && StreamFilters.getBaseUrl(it) != StreamFilters.getBaseUrl(master.url) }
        if (childUrls.isEmpty()) return list
        val childBaseSet = childUrls.flatMap { listOf(it, StreamFilters.getBaseUrl(it)) }.toHashSet()
        return list.filter { item ->
            item.id == master.id || (item.url !in childBaseSet && StreamFilters.getBaseUrl(item.url) !in childBaseSet)
        }
    }

    fun attachYouTubePoToken(videoId: String?, poToken: String, tabId: String = activeBrowserTabId) {
        val clean = poToken.trim()
        if (clean.length < 20) return
        val st = stateFor(tabId)
        st.pendingYtPoToken = videoId to clean
        updateTabStreams(tabId) { list ->
            list.map { item ->
                if (item.type == StreamType.YOUTUBE && (videoId == null || item.youtubeId == null || item.youtubeId == videoId)) {
                    item.copy(poToken = clean)
                } else {
                    item
                }
            }
        }
    }

    fun attachYouTubeRuntimeStream(
        videoId: String,
        isAudio: Boolean,
        key: String,
        cleanUrl: String,
        pageUrl: String?,
        titleHint: String?,
        tabId: String = activeBrowserTabId
    ) {
        val st = stateFor(tabId)
        if (isAudio) {
            val map = st.pendingYtAudio.getOrPut(videoId) { ConcurrentHashMap() }
            map[key] = cleanUrl
            if (key == "mp4" || !map.containsKey("default")) map["default"] = cleanUrl
        } else {
            val map = st.pendingYtVideo.getOrPut(videoId) { ConcurrentHashMap() }
            map[key] = cleanUrl
            map["default"] = cleanUrl
        }

        val existingYt = getTabStreams(tabId).firstOrNull {
            it.type == StreamType.YOUTUBE && (it.youtubeId == videoId || it.youtubeId == null)
        }
        if (existingYt != null) {
            upsertStream(
                existingYt.copy(
                    youtubeId = videoId,
                    directVideoUrls = if (!isAudio) mapOf(key to cleanUrl, "default" to cleanUrl) else emptyMap(),
                    directAudioUrls = if (isAudio) mapOf(key to cleanUrl, "default" to cleanUrl) else emptyMap(),
                    audioUrl = if (isAudio) cleanUrl else existingYt.audioUrl
                ),
                tabId = tabId
            )
        } else if (!isAudio) {
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"
            upsertStream(
                DetectedStream(
                    id = Protocol.generateMediaId("youtube", watchUrl),
                    url = watchUrl,
                    pageUrl = pageUrl ?: watchUrl,
                    title = titleHint?.takeIf { !SmartName.isGenericTitle(it) } ?: "YouTube Video $videoId",
                    type = StreamType.YOUTUBE,
                    thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    youtubeId = videoId,
                    directVideoUrls = mapOf(key to cleanUrl, "default" to cleanUrl),
                    directAudioUrls = st.pendingYtAudio[videoId].orEmpty(),
                    audioUrl = st.pendingYtAudio[videoId]?.get("mp4") ?: st.pendingYtAudio[videoId]?.get("default")
                ),
                tabId = tabId
            )
        }
    }

    fun clearDetectedStreams(tabId: String = activeBrowserTabId) {
        val st = stateFor(tabId)
        st.parsedManifestUrls.clear()
        st.probedVimeoChunks.clear()
        st.probedMasterPlaylists.clear()
        updateTabStreams(tabId) { emptyList() }
    }

    private val pausedTaskSpecs = ConcurrentHashMap<String, DownloadTask>()

    fun storePausedTask(task: DownloadTask) {
        pausedTaskSpecs[task.id] = task
    }

    fun getPausedTask(jobId: String): DownloadTask? {
        return pausedTaskSpecs[jobId] ?: _downloads.value.firstOrNull { it.id == jobId }
    }

    fun enqueueTask(task: DownloadTask) {
        pausedTaskSpecs.remove(task.id)
        synchronized(queueLock) {
            pendingTaskSpecs[task.id] = task
            if (task.id !in pendingQueueOrder) {
                pendingQueueOrder.addLast(task.id)
            }
        }
        _downloads.update { list -> listOf(task) + list.filterNot { it.id == task.id } }
    }

    fun pollNextPendingTask(): DownloadTask? {
        synchronized(queueLock) {
            while (pendingQueueOrder.isNotEmpty()) {
                val id = pendingQueueOrder.removeFirst()
                val task = pendingTaskSpecs.remove(id)
                if (task != null) return task
            }
            return null
        }
    }

    fun queuedPendingIds(): List<String> = synchronized(queueLock) {
        pendingQueueOrder.filter { pendingTaskSpecs.containsKey(it) }
    }

    fun consumePendingTask(jobId: String): DownloadTask? {
        synchronized(queueLock) {
            pendingQueueOrder.remove(jobId)
            return pendingTaskSpecs.remove(jobId)
        }
    }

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
                if (isTerminal || nextStatus == DownloadStatus.PAUSED) shouldPersist = true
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
        pausedTaskSpecs.remove(jobId)
        synchronized(queueLock) {
            pendingQueueOrder.remove(jobId)
            pendingTaskSpecs.remove(jobId)
        }
        _downloads.update { it.filterNot { item -> item.id == jobId } }
        persistHistory()
    }

    fun clearCompleted() {
        _downloads.update {
            it.filter { item ->
                item.status == DownloadStatus.RUNNING ||
                    item.status == DownloadStatus.QUEUED ||
                    item.status == DownloadStatus.PAUSED
            }
        }
        persistHistory()
    }

    private fun persistHistory() {
        val snapshot = _downloads.value
        scope.launch { historyStore.save(snapshot) }
    }
}
