package net.mediasniff.android.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowOutward
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import android.webkit.WebSettings
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import net.mediasniff.android.MediaSniffApp
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.data.BrowserStateStore
import net.mediasniff.android.data.HistoryEntry
import net.mediasniff.android.data.RecentLinkItem
import net.mediasniff.android.data.SavedBookmarkItem
import net.mediasniff.android.data.SavedBrowserTab
import net.mediasniff.android.data.SavedShortcutItem
import net.mediasniff.android.data.UrlSuggestion
import net.mediasniff.android.engine.BrowserDownloadHelper
import net.mediasniff.android.sniffer.SnifferWebViewFactory

private data class BrowserTabState(
    val id: String,
    val title: String,
    val url: String,
    val isStartPage: Boolean,
    val loadProgress: Int,
    val canGoBack: Boolean,
    val holder: SnifferWebViewFactory.Holder,
    val isIncognito: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnifferTab(
    isActive: Boolean,
    detectedStreams: List<DetectedStream>,
    detectedStreamsByTab: Map<String, List<DetectedStream>>,
    desktopMode: Boolean,
    adBlockEnabled: Boolean,
    snifferEnabled: Boolean,
    backgroundPlayEnabled: Boolean,
    darkMode: Boolean = false,
    isSiteFullscreen: Boolean,
    isMediaPlaying: Boolean = false,
    blockedCount: Int,
    defaultQuality: String,
    inPipMode: Boolean,
    zoomToFill: Boolean,
    mediaFocusEvent: Pair<Int, MainViewModel.MediaFocusCommand>?,
    seekTargetMs: Long = 0L,
    browserMenuAction: Pair<Int, String>?,
    pendingNavigateUrl: String?,
    onConsumePendingNavigate: () -> Unit,
    onConsumeBrowserMenuAction: () -> Unit,
    onActiveTabIsStartPageChanged: (Boolean) -> Unit,
    onActiveUrlChanged: (String?) -> Unit = {},
    onToggleDesktopMode: (Boolean) -> Unit,
    onToggleAdBlock: (Boolean) -> Unit,
    onToggleSniffer: (Boolean) -> Unit,
    onToggleBackgroundPlay: (Boolean) -> Unit,
    onToggleSiteFullscreen: (Boolean) -> Unit,
    onStartBackgroundPlay: () -> Unit = {},
    onRequestPip: () -> Unit,
    onEnterFullscreen: (View, WebChromeClient.CustomViewCallback) -> Unit,
    onExitFullscreen: () -> Unit,
    onActiveTabChanged: (String) -> Unit,
    onCloseBrowserTab: (String) -> Unit,
    onSelectStream: (DetectedStream) -> Unit,
    onQuickDownload: (DetectedStream, FormatOption, DownloadActionMode) -> Unit,
    onCopyUrl: (String) -> Unit,
    onClearStreams: (String) -> Unit,
    onInspectCurrentUrl: (String) -> Unit,
    bookmarks: List<SavedBookmarkItem> = emptyList(),
    onToggleBookmark: (String, String) -> Unit = { _, _ -> },
    onRemoveBookmark: (String) -> Unit = {},
    onOpenPlaylistBatch: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as MediaSniffApp
    val sniffColors = MaterialTheme.sniffColors

    var addressText by remember { mutableStateOf("") }
    var startSearchText by remember { mutableStateOf("") }
    var isEditingAddress by remember { mutableStateOf(false) }
    var showDetectedDrawer by remember { mutableStateOf(false) }
    var showTabSwitcher by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var contextMenuTarget by remember { mutableStateOf<SnifferWebViewFactory.BrowserContextMenuTarget?>(null) }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var fabSize by remember { mutableStateOf(IntSize.Zero) }
    var fabOffsetX by remember { mutableFloatStateOf(-1f) }
    var fabOffsetY by remember { mutableFloatStateOf(-1f) }
    var exitFsOffsetX by remember { mutableFloatStateOf(-1f) }
    var exitFsOffsetY by remember { mutableFloatStateOf(-1f) }
    var exitFsSize by remember { mutableStateOf(IntSize.Zero) }

    val browserStore = remember { BrowserStateStore(context.applicationContext) }
    var recentLinks by remember { mutableStateOf(browserStore.loadRecentLinks()) }
    var historyEntries by remember { mutableStateOf(browserStore.loadHistory()) }
    var shortcuts by remember { mutableStateOf(browserStore.loadShortcuts()) }

    val tabs = remember { mutableStateListOf<BrowserTabState>() }
    val tabCounter = remember { intArrayOf(0) }
    var activeTabId by remember { mutableStateOf("") }

    fun persistBrowserTabs() {
        if (tabs.isEmpty()) return
        val persistable = tabs.filter { !it.isIncognito }
        val persistActiveId = if (persistable.any { it.id == activeTabId }) {
            activeTabId
        } else {
            persistable.firstOrNull()?.id.orEmpty()
        }
        browserStore.saveTabs(
            tabs = persistable.map { SavedBrowserTab(it.id, it.title, it.url, it.isStartPage) },
            activeTabId = persistActiveId
        )
    }

    val latestActiveTabId = rememberUpdatedState(activeTabId)
    val latestIsEditingAddress = rememberUpdatedState(isEditingAddress)
    val latestDesktopMode = rememberUpdatedState(desktopMode)
    val latestAdBlockEnabled = rememberUpdatedState(adBlockEnabled)
    val latestSnifferEnabled = rememberUpdatedState(snifferEnabled)
    val latestBackgroundPlay = rememberUpdatedState(backgroundPlayEnabled)
    val latestDarkMode = rememberUpdatedState(darkMode)
    val latestEnterFullscreen = rememberUpdatedState(onEnterFullscreen)
    val latestExitFullscreen = rememberUpdatedState(onExitFullscreen)

    fun buildTab(
        id: String,
        title: String = "New Tab",
        url: String = "",
        isStartPage: Boolean = true,
        isIncognito: Boolean = false
    ): BrowserTabState {
        lateinit var createdHolder: SnifferWebViewFactory.Holder
        createdHolder = SnifferWebViewFactory.create(
            context = context,
            registry = app.registry,
            tabId = id,
            initialDesktopMode = latestDesktopMode.value,
            initialAdBlockEnabled = latestAdBlockEnabled.value,
            initialSnifferEnabled = latestSnifferEnabled.value,
            initialBackgroundPlayEnabled = latestBackgroundPlay.value,
            initialDarkMode = latestDarkMode.value,
            onPageChanged = { navUrl, navTitle ->
                val idx = tabs.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    val existing = tabs[idx]
                    if (!existing.isStartPage && navUrl != "about:blank") {
                        val cleanTitle = navTitle.ifBlank { existing.title }.ifBlank { "Webpage" }
                        val back = runCatching { existing.holder.webView.canGoBack() }.getOrDefault(false)
                        tabs[idx] = existing.copy(url = navUrl, title = cleanTitle, canGoBack = back)
                        if (id == latestActiveTabId.value && !latestIsEditingAddress.value) {
                            addressText = navUrl
                        }
                        if (!existing.isIncognito) {
                            if (navUrl.startsWith("http", ignoreCase = true)) {
                                recentLinks = browserStore.recordRecentLink(navUrl, cleanTitle)
                                historyEntries = browserStore.recordHistory(navUrl, cleanTitle)
                            }
                            persistBrowserTabs()
                        }
                    }
                }
            },
            onLoadingProgress = { p ->
                val idx = tabs.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    val existing = tabs[idx]
                    if (!existing.isStartPage) {
                        tabs[idx] = existing.copy(loadProgress = p)
                    }
                }
            },
            onEnterFullscreen = { view, cb -> latestEnterFullscreen.value(view, cb) },
            onExitFullscreen = { latestExitFullscreen.value() },
            onContextMenu = { target -> contextMenuTarget = target }
        )
        if (isIncognito) {
            runCatching {
                createdHolder.webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                @Suppress("DEPRECATION")
                createdHolder.webView.settings.saveFormData = false
            }
        }
        return BrowserTabState(
            id = id,
            title = if (isStartPage && isIncognito) "Private Tab" else title,
            url = url,
            isStartPage = isStartPage,
            loadProgress = 0,
            canGoBack = false,
            holder = createdHolder,
            isIncognito = isIncognito
        )
    }

    remember {
        if (tabs.isEmpty()) {
            val (savedTabs, savedActiveId) = browserStore.loadTabs()
            if (savedTabs.isNotEmpty()) {
                var maxIdx = 0
                for (st in savedTabs) {
                    val num = st.id.removePrefix("tab_").toIntOrNull() ?: 0
                    if (num > maxIdx) maxIdx = num
                    tabs.add(buildTab(st.id, st.title, st.url, st.isStartPage))
                }
                tabCounter[0] = maxIdx
                activeTabId = if (tabs.any { it.id == savedActiveId }) savedActiveId else tabs.first().id
            } else {
                tabCounter[0] += 1
                val firstId = "tab_${tabCounter[0]}"
                tabs.add(buildTab(firstId))
                activeTabId = firstId
            }
        }
        true
    }

    val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()
    val webView = activeTab.holder.webView

    LaunchedEffect(activeTabId) {
        if (activeTabId.isNotBlank()) {
            onActiveTabChanged(activeTabId)
            val tab = tabs.firstOrNull { it.id == activeTabId }
            if (tab != null) {
                isEditingAddress = false
                addressText = if (tab.isStartPage) "" else tab.url
                tab.holder.setDesktopMode(desktopMode)
                tab.holder.setAdBlockEnabled(adBlockEnabled)
                tab.holder.setSnifferEnabled(snifferEnabled)
                tab.holder.setBackgroundPlayEnabled(backgroundPlayEnabled)
                if (!tab.isStartPage && tab.url.startsWith("http", ignoreCase = true) && tab.holder.webView.url == null) {
                    tab.holder.webView.loadUrl(tab.url)
                }
                persistBrowserTabs()
            }
        }
    }

    LaunchedEffect(desktopMode) {
        tabs.forEach { it.holder.setDesktopMode(desktopMode) }
    }

    var lastAppliedDarkMode by remember { mutableStateOf(darkMode) }
    LaunchedEffect(darkMode) {
        tabs.forEach { it.holder.setDarkMode(darkMode) }
        if (lastAppliedDarkMode != darkMode) {
            lastAppliedDarkMode = darkMode
            if (!activeTab.isStartPage) {
                webView.reload()
            }
        }
    }

    LaunchedEffect(adBlockEnabled) {
        tabs.forEach { it.holder.setAdBlockEnabled(adBlockEnabled) }
    }

    LaunchedEffect(snifferEnabled) {
        tabs.forEach { it.holder.setSnifferEnabled(snifferEnabled) }
        if (!snifferEnabled) showDetectedDrawer = false
    }

    LaunchedEffect(activeTab.url, activeTab.isStartPage) {
        onActiveUrlChanged(if (activeTab.isStartPage) null else activeTab.url)
    }

    LaunchedEffect(backgroundPlayEnabled, activeTab.url, activeTab.isStartPage) {
        tabs.forEach { tab ->
            val tabBg = backgroundPlayEnabled || (!tab.isStartPage && StreamFilters.isMusicSiteUrl(tab.url))
            tab.holder.setBackgroundPlayEnabled(tabBg)
        }
    }

    LaunchedEffect(zoomToFill, activeTabId) {
        activeTab.holder.setZoomToFill(zoomToFill)
    }

    LaunchedEffect(activeTabId, isActive, backgroundPlayEnabled, activeTab.url, activeTab.isStartPage, tabs.size) {
        SnifferWebViewFactory.activeMediaHolder = activeTab.holder
        tabs.forEach { tab ->
            val tabBg = backgroundPlayEnabled || (!tab.isStartPage && StreamFilters.isMusicSiteUrl(tab.url))
            val keepThisFg = (tab.id == activeTabId) && (isActive || tabBg)
            tab.holder.setTabForegroundState(
                isForegroundTab = keepThisFg,
                keepAliveInBg = tabBg
            )
        }
    }

    LaunchedEffect(mediaFocusEvent) {
        val evt = mediaFocusEvent ?: return@LaunchedEffect
        when (evt.second) {
            MainViewModel.MediaFocusCommand.STOP_ALL -> tabs.forEach { it.holder.pauseMedia() }
            MainViewModel.MediaFocusCommand.PAUSE_FOR_FOCUS -> activeTab.holder.pauseForAudioFocus()
            MainViewModel.MediaFocusCommand.RESUME_FROM_FOCUS -> activeTab.holder.resumeFromAudioFocus()
            MainViewModel.MediaFocusCommand.DUCK -> activeTab.holder.setAudioDuck(true)
            MainViewModel.MediaFocusCommand.UNDUCK -> activeTab.holder.setAudioDuck(false)
            MainViewModel.MediaFocusCommand.MARK_BG_TRANSITION -> activeTab.holder.markBgTransition()
            MainViewModel.MediaFocusCommand.SEEK_TO -> activeTab.holder.seekMediaTo(seekTargetMs)
            MainViewModel.MediaFocusCommand.SKIP_NEXT -> activeTab.holder.skipNextMedia()
            MainViewModel.MediaFocusCommand.SKIP_PREV -> activeTab.holder.skipPrevMedia()
            MainViewModel.MediaFocusCommand.TRIM_MEMORY -> {
                tabs.forEach { tab ->
                    if (tab.id != activeTabId) {
                        runCatching { tab.holder.webView.clearCache(false) }
                    }
                }
            }
        }
    }

    LaunchedEffect(activeTab.isStartPage) {
        onActiveTabIsStartPageChanged(activeTab.isStartPage)
    }

    fun updateActiveTab(transform: (BrowserTabState) -> BrowserTabState) {
        val idx = tabs.indexOfFirst { it.id == activeTab.id }
        if (idx >= 0) tabs[idx] = transform(tabs[idx])
    }

    fun cleanupIncognitoTab(tab: BrowserTabState) {
        if (!tab.isIncognito) return
        runCatching {
            tab.holder.webView.clearHistory()
            tab.holder.webView.clearFormData()
            tab.holder.webView.clearCache(true)
        }
    }

    fun resetTabToHome(tabId: String) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val tab = tabs[idx]
        tab.holder.webView.stopLoading()
        tab.holder.webView.loadUrl("about:blank")
        cleanupIncognitoTab(tab)
        tabs[idx] = tab.copy(
            title = if (tab.isIncognito) "Private Tab" else "New Tab",
            url = "",
            isStartPage = true,
            loadProgress = 0,
            canGoBack = false
        )
        if (tabId == activeTabId) {
            addressText = ""
            isEditingAddress = false
        }
        onClearStreams(tabId)
        if (!tab.isIncognito) persistBrowserTabs()
    }

    fun createAndSwitchNewTab(isIncognito: Boolean = false): BrowserTabState {
        tabCounter[0] += 1
        val newId = "tab_${tabCounter[0]}"
        val newTab = buildTab(newId, isIncognito = isIncognito)
        tabs.add(newTab)
        activeTabId = newId
        addressText = ""
        isEditingAddress = false
        showTabSwitcher = false
        if (!isIncognito) persistBrowserTabs()
        return newTab
    }

    fun closeTab(tabIdToClose: String) {
        val idx = tabs.indexOfFirst { it.id == tabIdToClose }
        if (idx < 0) return
        if (tabs.size <= 1) {
            resetTabToHome(tabIdToClose)
            showTabSwitcher = false
            return
        }
        val removed = tabs.removeAt(idx)
        if (activeTabId == tabIdToClose) {
            val next = tabs[idx.coerceAtMost(tabs.lastIndex)]
            activeTabId = next.id
            addressText = if (next.isStartPage) "" else next.url
            isEditingAddress = false
        }
        onCloseBrowserTab(removed.id)
        cleanupIncognitoTab(removed)
        removed.holder.webView.destroy()
        if (!removed.isIncognito) persistBrowserTabs()
    }

    fun closeAllTabs() {
        tabCounter[0] += 1
        val freshId = "tab_${tabCounter[0]}"
        val fresh = buildTab(freshId)
        val oldTabs = tabs.toList()
        tabs.clear()
        tabs.add(fresh)
        activeTabId = freshId
        addressText = ""
        isEditingAddress = false
        showTabSwitcher = false
        oldTabs.forEach {
            onCloseBrowserTab(it.id)
            cleanupIncognitoTab(it)
            it.holder.webView.destroy()
        }
        persistBrowserTabs()
    }

    BackHandler(enabled = isActive && (!activeTab.isStartPage || isSiteFullscreen)) {
        if (!activeTab.isStartPage && webView.canGoBack()) {
            webView.goBack()
            updateActiveTab { it.copy(canGoBack = webView.canGoBack()) }
        } else if (isSiteFullscreen) {
            onToggleSiteFullscreen(false)
        } else if (StreamFilters.isMusicSiteUrl(activeTab.url) && isMediaPlaying) {
            onStartBackgroundPlay()
        } else {
            resetTabToHome(activeTab.id)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            SnifferWebViewFactory.activeMediaHolder = null
            persistBrowserTabs()
            tabs.forEach { it.holder.webView.destroy() }
        }
    }

    fun navigateInTab(targetTab: BrowserTabState, raw: String) {
        isEditingAddress = false
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            "." in trimmed && " " !in trimmed -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${android.net.Uri.encode(trimmed)}"
        }
        val idx = tabs.indexOfFirst { it.id == targetTab.id }
        if (idx >= 0) {
            val hostTitle = runCatching { android.net.Uri.parse(target).host }.getOrNull().orEmpty().ifBlank { "Loading..." }
            val currentTab = tabs[idx]
            tabs[idx] = currentTab.copy(
                url = target,
                title = hostTitle,
                isStartPage = false,
                loadProgress = 5
            )
            if (!currentTab.isIncognito) {
                recentLinks = browserStore.recordRecentLink(target, hostTitle)
                historyEntries = browserStore.recordHistory(target, hostTitle)
                persistBrowserTabs()
            }
        }
        startSearchText = ""
        addressText = target
        targetTab.holder.webView.loadUrl(target)
    }

    fun pasteClipboardAndAct(intoStartSearch: Boolean) {
        val text = runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        }.getOrDefault("").trim()
        if (text.isEmpty()) return
        val extracted = Protocol.extractFirstUrl(text)
        if (extracted != null) {
            navigateInTab(activeTab, extracted)
        } else if (intoStartSearch) {
            startSearchText = text
        } else {
            isEditingAddress = true
            addressText = text
        }
    }

    LaunchedEffect(pendingNavigateUrl) {
        val target = pendingNavigateUrl?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val destTab = if (activeTab.isStartPage) activeTab else createAndSwitchNewTab()
        onActiveTabChanged(destTab.id)
        onClearStreams(destTab.id)
        navigateInTab(destTab, target)
        onConsumePendingNavigate()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact Glossy Top Browser Bar on Active Pages
            if (!activeTab.isStartPage && !inPipMode && !isSiteFullscreen) {
                Surface(
                    color = sniffColors.surfaceCard.copy(alpha = 0.92f),
                    border = BorderStroke(0.5.dp, sniffColors.outlineVariant.copy(alpha = 0.35f)),
                    shadowElevation = 2.dp
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    if (webView.canGoBack()) {
                                        webView.goBack()
                                        updateActiveTab { it.copy(canGoBack = webView.canGoBack()) }
                                    } else {
                                        resetTabToHome(activeTab.id)
                                    }
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }

                            IconButton(
                                onClick = { resetTabToHome(activeTab.id) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Home,
                                    contentDescription = "Home",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }

                            // Pill Address Capsule with leading Shield status + Clear button
                            Surface(
                                shape = CircleShape,
                                color = sniffColors.surfaceContainerLow,
                                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(start = 10.dp, end = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (activeTab.isIncognito) Icons.Default.VisibilityOff else Icons.Default.Shield,
                                        contentDescription = when {
                                            activeTab.isIncognito -> "Private Tab"
                                            adBlockEnabled -> "Shields ON"
                                            else -> "Shields OFF"
                                        },
                                        tint = when {
                                            activeTab.isIncognito -> Color(0xFFB388FF)
                                            adBlockEnabled -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.outline
                                        },
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clickable { onToggleAdBlock(!adBlockEnabled) }
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        contentAlignment = Alignment.CenterStart,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        if (addressText.isEmpty()) {
                                            Text(
                                                text = "Search or enter URL",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.outline,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        BasicTextField(
                                            value = addressText,
                                            onValueChange = {
                                                isEditingAddress = true
                                                addressText = it
                                            },
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                color = MaterialTheme.colorScheme.onSurface
                                            ),
                                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Uri,
                                                imeAction = ImeAction.Go
                                            ),
                                            keyboardActions = KeyboardActions(
                                                onGo = { navigateInTab(activeTab, addressText) }
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    if (addressText.isNotEmpty()) {
                                        IconButton(
                                            onClick = {
                                                isEditingAddress = true
                                                addressText = ""
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Clear,
                                                contentDescription = "Clear URL",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            TabCountButton(
                                count = tabs.size,
                                selected = showTabSwitcher,
                                onClick = { showTabSwitcher = true }
                            )

                            if (!activeTab.isStartPage && activeTab.url.startsWith("http")) {
                                val isBookmarked = bookmarks.any { it.url == activeTab.url }
                                IconButton(
                                    onClick = {
                                        onToggleBookmark(
                                            activeTab.title.ifBlank { activeTab.url },
                                            activeTab.url
                                        )
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                        contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark page",
                                        tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    webView.reload()
                                    if (snifferEnabled) SnifferWebViewFactory.triggerRescan(webView)
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = if (snifferEnabled) "Reload & Rescan" else "Reload",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        if (activeTab.loadProgress in 1..99) {
                            LinearProgressIndicator(
                                progress = { activeTab.loadProgress / 100f },
                                modifier = Modifier.fillMaxWidth().height(2.dp)
                            )
                        }
                    }
                }
            }

            // WebView Content / Start Page Spotlight Hub
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    },
                    update = { container ->
                        val target = activeTab.holder.webView
                        val currentChild = if (container.childCount > 0) container.getChildAt(0) else null
                        if (currentChild !== target) {
                            container.removeAllViews()
                            (target.parent as? ViewGroup)?.removeView(target)
                            container.addView(
                                target,
                                ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                if (activeTab.isStartPage && !inPipMode) {
                    val startSuggestions = remember(startSearchText, shortcuts, bookmarks, historyEntries) {
                        browserStore.searchSuggestions(
                            query = startSearchText,
                            shortcuts = shortcuts,
                            bookmarks = bookmarks,
                            history = historyEntries
                        )
                    }
                    SnifferStartPage(
                        searchQuery = startSearchText,
                        isIncognito = activeTab.isIncognito,
                        desktopMode = desktopMode,
                        adBlockEnabled = adBlockEnabled,
                        snifferEnabled = snifferEnabled,
                        blockedCount = blockedCount,
                        recentLinks = recentLinks,
                        shortcuts = shortcuts,
                        bookmarksCount = bookmarks.size,
                        historyCount = historyEntries.size,
                        suggestions = startSuggestions,
                        onOpenBookmarks = { showBookmarksSheet = true },
                        onOpenHistory = { showHistorySheet = true },
                        onClearRecentLinks = { recentLinks = browserStore.clearRecentLinks() },
                        onSaveShortcuts = {
                            shortcuts = it
                            browserStore.saveShortcuts(it)
                        },
                        onResetShortcuts = { shortcuts = browserStore.resetShortcuts() },
                        onToggleDesktopMode = { onToggleDesktopMode(!desktopMode) },
                        onToggleAdBlock = { onToggleAdBlock(!adBlockEnabled) },
                        onToggleSniffer = { onToggleSniffer(!snifferEnabled) },
                        onSearchQueryChange = { startSearchText = it },
                        onPasteClick = { pasteClipboardAndAct(intoStartSearch = true) },
                        onNavigate = { navigateInTab(activeTab, it) }
                    )
                }

                // Floating URL & History Suggestions Overlay when typing in Address Bar
                if (isEditingAddress && addressText.isNotBlank() && !inPipMode && !isSiteFullscreen) {
                    val barSuggestions = remember(addressText, shortcuts, bookmarks, historyEntries) {
                        browserStore.searchSuggestions(
                            query = addressText,
                            shortcuts = shortcuts,
                            bookmarks = bookmarks,
                            history = historyEntries
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(if (activeTab.isStartPage) Alignment.BottomCenter else Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        UrlSuggestionsCard(
                            suggestions = barSuggestions,
                            query = addressText,
                            onSelectUrl = { navigateInTab(activeTab, it) },
                            onSearchGoogle = { navigateInTab(activeTab, addressText) }
                        )
                    }
                }
            }

            // Ergonomic Bottom Browser Bar on Start Page (roomy address capsule above Floating Nav Deck)
            if (activeTab.isStartPage && !inPipMode && !isSiteFullscreen) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = sniffColors.surfaceCard.copy(alpha = 0.96f),
                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                        shadowElevation = 4.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(
                                onClick = {},
                                enabled = false,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                    modifier = Modifier.size(17.dp)
                                )
                            }

                            Surface(
                                shape = CircleShape,
                                color = sniffColors.surfaceContainerLow,
                                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 12.dp)
                                ) {
                                    Icon(
                                        imageVector = if (activeTab.isIncognito) Icons.Default.VisibilityOff else Icons.Default.Lock,
                                        contentDescription = if (activeTab.isIncognito) "Private Tab" else null,
                                        tint = if (activeTab.isIncognito) Color(0xFFB388FF) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(7.dp))
                                    Box(
                                        contentAlignment = Alignment.CenterStart,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        if (addressText.isEmpty()) {
                                            Text(
                                                text = "Search or enter URL",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                                color = MaterialTheme.colorScheme.outline,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        BasicTextField(
                                            value = addressText,
                                            onValueChange = {
                                                isEditingAddress = true
                                                addressText = it
                                            },
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                fontSize = 14.sp,
                                                color = MaterialTheme.colorScheme.onSurface
                                            ),
                                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Uri,
                                                imeAction = ImeAction.Go
                                            ),
                                            keyboardActions = KeyboardActions(
                                                onGo = { navigateInTab(activeTab, addressText) }
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    if (addressText.isNotEmpty()) {
                                        IconButton(
                                            onClick = { addressText = "" },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(Icons.Default.Clear, contentDescription = "Clear", modifier = Modifier.size(15.dp))
                                        }
                                    }
                                }
                            }

                            TabCountButton(
                                count = tabs.size,
                                selected = showTabSwitcher,
                                onClick = { showTabSwitcher = true }
                            )
                        }
                    }
                }
            }
        }

        // Freely draggable Violet Sniff Pill (hidden when Sniffer mode is OFF or in PiP)
        if (snifferEnabled && !activeTab.isStartPage && !inPipMode) {
            val marginPx = with(density) { 16.dp.toPx() }
            val maxX = (containerSize.width - fabSize.width).coerceAtLeast(0).toFloat()
            val maxY = (containerSize.height - fabSize.height).coerceAtLeast(0).toFloat()
            if (fabOffsetX < 0f && containerSize.width > 0 && fabSize.width > 0) {
                fabOffsetX = (containerSize.width - fabSize.width - marginPx).coerceAtLeast(0f)
                fabOffsetY = (containerSize.height - fabSize.height - marginPx).coerceAtLeast(0f)
            }
            val drawX = if (fabOffsetX >= 0f) fabOffsetX.coerceIn(0f, maxX).roundToInt() else 0
            val drawY = if (fabOffsetY >= 0f) fabOffsetY.coerceIn(0f, maxY).roundToInt() else 0

            Box(
                modifier = Modifier
                    .offset { IntOffset(drawX, drawY) }
                    .onSizeChanged { fabSize = it }
                    .pointerInput(containerSize, fabSize) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val curX = if (fabOffsetX < 0f) maxX else fabOffsetX
                            val curY = if (fabOffsetY < 0f) maxY else fabOffsetY
                            fabOffsetX = (curX + dragAmount.x).coerceIn(0f, maxX)
                            fabOffsetY = (curY + dragAmount.y).coerceIn(0f, maxY)
                        }
                    }
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            SnifferWebViewFactory.triggerRescan(webView)
                            showDetectedDrawer = true
                        }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp)
                    ) {
                        Icon(
                            Icons.Default.Radar,
                            contentDescription = "Detected Media",
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (detectedStreams.isEmpty()) "Sniff" else "${detectedStreams.size} Found",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Draggable [BG | Exit] capsule in Site Full Screen (default bottom-right)
        if (isSiteFullscreen) {
            val edgeMarginPx = with(density) { 12.dp.toPx() }
            val bottomMarginPx = with(density) { 18.dp.toPx() }
            val maxExitX = (containerSize.width - exitFsSize.width).coerceAtLeast(0).toFloat()
            val maxExitY = (containerSize.height - exitFsSize.height).coerceAtLeast(0).toFloat()
            if (exitFsOffsetX < 0f && containerSize.width > 0 && exitFsSize.width > 0) {
                exitFsOffsetX = (containerSize.width - exitFsSize.width - edgeMarginPx).coerceAtLeast(0f)
                exitFsOffsetY = (containerSize.height - exitFsSize.height - bottomMarginPx).coerceIn(0f, maxExitY)
            }
            val exX = if (exitFsOffsetX >= 0f) exitFsOffsetX.coerceIn(0f, maxExitX).roundToInt() else 0
            val exY = if (exitFsOffsetY >= 0f) exitFsOffsetY.coerceIn(0f, maxExitY).roundToInt() else 0

            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.68f),
                contentColor = Color.White,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .offset { IntOffset(exX, exY) }
                    .onSizeChanged { exitFsSize = it }
                    .pointerInput(containerSize, exitFsSize) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val curX = if (exitFsOffsetX < 0f) maxExitX else exitFsOffsetX
                            val curY = if (exitFsOffsetY < 0f) maxExitY else exitFsOffsetY
                            exitFsOffsetX = (curX + dragAmount.x).coerceIn(0f, maxExitX)
                            exitFsOffsetY = (curY + dragAmount.y).coerceIn(0f, maxExitY)
                        }
                    }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    if (!activeTab.isStartPage) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onStartBackgroundPlay() }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Headphones,
                                contentDescription = "Play in Background",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "BG",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(16.dp)
                                .background(Color.White.copy(alpha = 0.28f))
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { onToggleSiteFullscreen(false) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FullscreenExit,
                            contentDescription = "Exit Full Screen",
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Exit",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(browserMenuAction) {
        val action = browserMenuAction ?: return@LaunchedEffect
        when (action.second) {
            "toggle_desktop" -> {
                val next = !desktopMode
                onToggleDesktopMode(next)
                activeTab.holder.setDesktopMode(next)
                if (!activeTab.isStartPage) webView.reload()
            }
            "reload" -> if (!activeTab.isStartPage) {
                webView.reload()
                if (snifferEnabled) SnifferWebViewFactory.triggerRescan(webView)
            }
            "new_tab" -> createAndSwitchNewTab()
            "new_private_tab" -> createAndSwitchNewTab(isIncognito = true)
            "bookmarks" -> showBookmarksSheet = true
            "history" -> showHistorySheet = true
        }
        onConsumeBrowserMenuAction()
    }

    // Bookmarks & Playlist Batch Sheet
    if (showBookmarksSheet) {
        val bookmarkSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val currentIsPlaylist = !activeTab.isStartPage &&
            StreamFilters.extractYouTubePlaylistId(activeTab.url) != null
        val currentBookmarked = bookmarks.any { it.url == activeTab.url }
        ModalBottomSheet(
            onDismissRequest = { showBookmarksSheet = false },
            sheetState = bookmarkSheetState,
            containerColor = sniffColors.surfaceCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bookmark,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Bookmarks (${bookmarks.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (!activeTab.isStartPage && activeTab.url.startsWith("http")) {
                        OutlinedButton(
                            onClick = {
                                onToggleBookmark(
                                    activeTab.title.ifBlank { activeTab.url },
                                    activeTab.url
                                )
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                imageVector = if (currentBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (currentBookmarked) "Saved" else "Save Current",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (currentIsPlaylist) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = sniffColors.primarySoft,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VideoLibrary,
                                    contentDescription = null,
                                    tint = sniffColors.onPrimarySoft,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "YouTube playlist detected on this tab",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = sniffColors.onPrimarySoft,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    showBookmarksSheet = false
                                    onOpenPlaylistBatch(activeTab.url)
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text(
                                    text = "Batch Queue",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                if (bookmarks.isEmpty()) {
                    Text(
                        text = "No saved bookmarks yet. Tap the bookmark icon in the browser bar on any site or YouTube playlist to save it here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 18.dp)
                    )
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        bookmarks.forEach { item ->
                            val itemIsPlaylist = item.isPlaylist ||
                                StreamFilters.extractYouTubePlaylistId(item.url) != null
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = sniffColors.surfaceContainerLow,
                                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        showBookmarksSheet = false
                                        navigateInTab(activeTab, item.url)
                                    }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(if (itemIsPlaylist) sniffColors.primarySoft else sniffColors.surfaceContainer)
                                    ) {
                                        Icon(
                                            imageVector = if (itemIsPlaylist) Icons.Default.VideoLibrary else Icons.Default.Bookmark,
                                            contentDescription = null,
                                            tint = if (itemIsPlaylist) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = item.url,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (itemIsPlaylist) {
                                        Spacer(Modifier.width(6.dp))
                                        OutlinedButton(
                                            onClick = {
                                                showBookmarksSheet = false
                                                onOpenPlaylistBatch(item.url)
                                            },
                                            shape = CircleShape,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            modifier = Modifier.height(30.dp)
                                        ) {
                                            Text(
                                                text = "Batch",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { onRemoveBookmark(item.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Remove bookmark",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // History Sheet
    if (showHistorySheet) {
        val historySheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
            sheetState = historySheetState,
            containerColor = sniffColors.surfaceCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "History (${historyEntries.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (historyEntries.isNotEmpty()) {
                        TextButton(onClick = { historyEntries = browserStore.clearHistory() }) {
                            Text("Clear All")
                        }
                    }
                }
                if (historyEntries.isEmpty()) {
                    Text(
                        text = "No browsing history yet. Private tabs never save history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(historyEntries, key = { it.id }) { item ->
                            val timeLabel = remember(item.visitedAt) {
                                android.text.format.DateFormat.format("MMM d, HH:mm", item.visitedAt).toString()
                            }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = sniffColors.surfaceContainerLow,
                                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        showHistorySheet = false
                                        navigateInTab(activeTab, item.url)
                                    }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(sniffColors.primarySoft)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.History,
                                            contentDescription = null,
                                            tint = sniffColors.onPrimarySoft,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "$timeLabel • ${item.url}",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { historyEntries = browserStore.removeHistoryEntry(item.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Remove history item",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Tabs & Quick Controls Sheet
    if (showTabSwitcher) {
        val tabSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showTabSwitcher = false },
            sheetState = tabSheetState,
            containerColor = sniffColors.surfaceCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Tabs (${tabs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (tabs.size > 1) {
                            OutlinedButton(
                                onClick = { closeAllTabs() },
                                shape = CircleShape,
                                border = BorderStroke(1.dp, sniffColors.outlineVariant),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Icon(Icons.Default.ClearAll, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Close All", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        OutlinedButton(
                            onClick = { createAndSwitchNewTab(isIncognito = true) },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, sniffColors.outlineVariant),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Default.VisibilityOff, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Private", style = MaterialTheme.typography.labelMedium)
                        }
                        Button(
                            onClick = { createAndSwitchNewTab() },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New Tab", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                // Organized Quick Controls Card
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = sniffColors.surfaceContainerLow,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        QuickControlRow(
                            icon = Icons.Default.Radar,
                            iconBg = if (snifferEnabled) sniffColors.secondaryContainer else sniffColors.surfaceContainer,
                            iconTint = if (snifferEnabled) sniffColors.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            title = if (snifferEnabled) "Stream Sniffer: ON" else "Stream Sniffer: OFF",
                            subtitle = if (snifferEnabled) "Auto-detect video & audio" else "Browsing cleanly without Sniff pill",
                            checked = snifferEnabled,
                            onCheckedChange = onToggleSniffer
                        )
                        HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
                        QuickControlRow(
                            icon = Icons.Default.Shield,
                            iconBg = if (adBlockEnabled) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            iconTint = if (adBlockEnabled) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            title = if (adBlockEnabled) "Brave Shields: ON" else "Brave Shields: OFF",
                            subtitle = "$blockedCount ads & trackers blocked",
                            checked = adBlockEnabled,
                            onCheckedChange = onToggleAdBlock
                        )
                        HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
                        QuickControlRow(
                            icon = Icons.Default.Headphones,
                            iconBg = if (backgroundPlayEnabled) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            iconTint = if (backgroundPlayEnabled) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            title = if (backgroundPlayEnabled) "Background Play: ON" else "Background Play: OFF",
                            subtitle = "Keep audio playing when minimized",
                            checked = backgroundPlayEnabled,
                            onCheckedChange = onToggleBackgroundPlay
                        )
                        HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
                        QuickControlRow(
                            icon = if (isSiteFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                            iconBg = if (isSiteFullscreen) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            iconTint = if (isSiteFullscreen) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            title = "Full Screen Page",
                            subtitle = "Hide browser & system bars",
                            checked = isSiteFullscreen,
                            onCheckedChange = {
                                onToggleSiteFullscreen(it)
                                showTabSwitcher = false
                            }
                        )
                        HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
                        QuickControlRow(
                            icon = if (desktopMode) Icons.Default.Computer else Icons.Default.PhoneAndroid,
                            iconBg = if (desktopMode) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            iconTint = if (desktopMode) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            title = if (desktopMode) "Desktop Mode: ON" else "Mobile UA",
                            subtitle = "Fit full desktop layout to screen",
                            checked = desktopMode,
                            onCheckedChange = { next ->
                                onToggleDesktopMode(next)
                                activeTab.holder.setDesktopMode(next)
                                if (!activeTab.isStartPage) webView.reload()
                            }
                        )
                    }
                }

                // 2-Column Tab Grid
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    tabs.chunked(2).forEach { rowTabs ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowTabs.forEach { tab ->
                                val isCurrent = tab.id == activeTab.id
                                val tabStreamsCount = detectedStreamsByTab[tab.id]?.size ?: 0
                                val hostLabel = when {
                                    tab.isStartPage && tab.isIncognito -> "Private Start"
                                    tab.isStartPage -> "Start Page"
                                    else -> runCatching { android.net.Uri.parse(tab.url).host }.getOrNull() ?: tab.url
                                }
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isCurrent) sniffColors.surfaceCard else sniffColors.surfaceContainerLow,
                                    border = BorderStroke(
                                        width = if (isCurrent) 2.dp else 1.dp,
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.8f) else sniffColors.outlineVariant.copy(alpha = 0.45f)
                                    ),
                                    shadowElevation = if (isCurrent) 2.dp else 0.dp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable {
                                            activeTabId = tab.id
                                            showTabSwitcher = false
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(11.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.Top,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = when {
                                                        tab.isStartPage && tab.isIncognito -> "Private Tab"
                                                        tab.isStartPage -> "New Tab"
                                                        else -> tab.title
                                                    },
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = hostLabel,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            IconButton(
                                                onClick = { closeTab(tab.id) },
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "Close tab",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (tabStreamsCount > 0) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = sniffColors.secondaryContainer
                                                ) {
                                                    Text(
                                                        text = "$tabStreamsCount media",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = sniffColors.onSecondaryContainer,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                            } else if (tab.isIncognito) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = Color(0xFF4A148C).copy(alpha = 0.16f)
                                                ) {
                                                    Text(
                                                        text = "Private",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = Color(0xFF7B1FA2),
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                            } else {
                                                Spacer(Modifier.width(1.dp))
                                            }
                                            Surface(
                                                shape = CircleShape,
                                                color = if (isCurrent) sniffColors.primarySoft else sniffColors.surfaceContainer
                                            ) {
                                                Text(
                                                    text = if (isCurrent) "Active" else "Idle",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isCurrent) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (rowTabs.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    // Detected Streams Sheet
    if (showDetectedDrawer) {
        val detectedSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showDetectedDrawer = false },
            sheetState = detectedSheetState,
            containerColor = sniffColors.surfaceCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Radar,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Detected Streams (${detectedStreams.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (activeTab.url.startsWith("http") && StreamFilters.extractYouTubePlaylistId(activeTab.url) != null) {
                            OutlinedButton(
                                onClick = {
                                    showDetectedDrawer = false
                                    onOpenPlaylistBatch(activeTab.url)
                                },
                                shape = CircleShape,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Icon(Icons.Default.VideoLibrary, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Playlist", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (activeTab.url.startsWith("http")) {
                            OutlinedButton(
                                onClick = {
                                    showDetectedDrawer = false
                                    onInspectCurrentUrl(activeTab.url)
                                },
                                shape = CircleShape,
                                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.6f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Grab", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        IconButton(
                            onClick = {
                                onClearStreams(activeTab.id)
                                if (!activeTab.isStartPage) {
                                    webView.reload()
                                    SnifferWebViewFactory.triggerRescan(webView)
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Refetch streams",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                if (detectedStreams.isNotEmpty()) {
                                    onClearStreams(activeTab.id)
                                } else {
                                    showDetectedDrawer = false
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Clear detected streams",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (detectedStreams.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = sniffColors.surfaceContainerLow,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Play the video for 1-2s to capture YouTube, Instagram, Vimeo, HLS, DASH, or MP4 streams — or tap Grab to inspect the page directly.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(detectedStreams, key = { it.id }) { stream ->
                            DetectedStreamCard(
                                stream = stream,
                                defaultQuality = defaultQuality,
                                onOpenDetails = {
                                    showDetectedDrawer = false
                                    onSelectStream(stream)
                                },
                                onQuickAction = { fmt, mode ->
                                    showDetectedDrawer = false
                                    onQuickDownload(stream, fmt, mode)
                                },
                                onCopy = { onCopyUrl(stream.url) }
                            )
                        }
                    }
                }
            }
        }
    }

    // Long-press Chrome/Brave-style Context Menu Sheet for images & links
    contextMenuTarget?.let { target ->
        val ctxSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { contextMenuTarget = null },
            sheetState = ctxSheetState,
            containerColor = sniffColors.surfaceCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val previewUrl = target.linkUrl ?: target.imageUrl ?: ""
                val displayHeader = target.linkTitle?.takeIf { it.isNotBlank() }
                    ?: if (!target.imageUrl.isNullOrBlank() && target.linkUrl.isNullOrBlank()) "Image" else "Link"

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    if (!target.imageUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = target.imageUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(sniffColors.surfaceContainerLow)
                        )
                    } else {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(sniffColors.primarySoft)
                        ) {
                            Icon(
                                Icons.Default.ArrowOutward,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayHeader,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (previewUrl.isNotBlank()) {
                            Text(
                                text = previewUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))

                target.imageUrl?.takeIf { it.isNotBlank() }?.let { imgUrl ->
                    BrowserContextActionRow(
                        icon = Icons.Default.Download,
                        label = "Download image"
                    ) {
                        contextMenuTarget = null
                        if (imgUrl.startsWith("blob:", ignoreCase = true)) {
                            BrowserDownloadHelper.startBlobDownload(activeTab.holder.webView, imgUrl)
                        } else {
                            BrowserDownloadHelper.enqueueDownload(
                                context = context,
                                url = imgUrl,
                                userAgent = target.userAgent,
                                pageUrl = target.pageUrl
                            )
                        }
                    }
                    if (imgUrl.startsWith("http", ignoreCase = true)) {
                        BrowserContextActionRow(
                            icon = Icons.Default.Image,
                            label = "Open image in new tab"
                        ) {
                            contextMenuTarget = null
                            val next = createAndSwitchNewTab()
                            navigateInTab(next, imgUrl)
                        }
                    }
                    BrowserContextActionRow(
                        icon = Icons.Default.ContentCopy,
                        label = "Copy image address"
                    ) {
                        contextMenuTarget = null
                        onCopyUrl(imgUrl)
                    }
                }

                target.linkUrl?.takeIf { it.isNotBlank() }?.let { linkUrl ->
                    BrowserContextActionRow(
                        icon = Icons.Default.OpenInNew,
                        label = "Open in new tab"
                    ) {
                        contextMenuTarget = null
                        val next = createAndSwitchNewTab()
                        navigateInTab(next, linkUrl)
                    }
                    BrowserContextActionRow(
                        icon = Icons.Default.Download,
                        label = "Download link"
                    ) {
                        contextMenuTarget = null
                        if (linkUrl.startsWith("blob:", ignoreCase = true)) {
                            BrowserDownloadHelper.startBlobDownload(activeTab.holder.webView, linkUrl)
                        } else {
                            BrowserDownloadHelper.enqueueDownload(
                                context = context,
                                url = linkUrl,
                                userAgent = target.userAgent,
                                pageUrl = target.pageUrl
                            )
                        }
                    }
                    BrowserContextActionRow(
                        icon = Icons.Default.ContentCopy,
                        label = "Copy link address"
                    ) {
                        contextMenuTarget = null
                        onCopyUrl(linkUrl)
                    }
                }

                val shareUrl = (target.linkUrl ?: target.imageUrl)?.takeIf {
                    it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
                }
                if (shareUrl != null) {
                    BrowserContextActionRow(
                        icon = Icons.Default.Share,
                        label = "Share link"
                    ) {
                        contextMenuTarget = null
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareUrl)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(sendIntent, "Share link"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserContextActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.sniffColors.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun TabCountButton(
    count: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) sniffColors.primarySoft else sniffColors.surfaceCard)
            .border(
                width = 1.6.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            fontWeight = FontWeight.Bold,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun QuickControlRow(
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun DetectedStreamCard(
    stream: DetectedStream,
    defaultQuality: String,
    onOpenDetails: () -> Unit,
    onQuickAction: (FormatOption, DownloadActionMode) -> Unit,
    onCopy: () -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    val targetH = defaultQuality.toIntOrNull() ?: 1080
    val defaultFormat = remember(stream.formats, targetH) {
        stream.formats.filterNot { it.isAudioOnly }
            .sortedBy { kotlin.math.abs(it.height - targetH) }
            .firstOrNull()
            ?: stream.formats.firstOrNull()
            ?: FormatOption("best", "Best Available", "bestvideo+bestaudio/best")
    }
    val isAudioStream = remember(stream.formats) {
        stream.formats.isNotEmpty() && stream.formats.all { it.isAudioOnly }
    }

    if (isAudioStream) {
        val sizeStr = defaultFormat.estimatedBytes.takeIf { it > 0 }?.let { " • ${formatFileSize(it)}" }.orEmpty()
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = sniffColors.surfaceContainerLow,
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onOpenDetails)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(11.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(sniffColors.primarySoft)
                ) {
                    Icon(
                        imageVector = Icons.Default.AudioFile,
                        contentDescription = null,
                        tint = sniffColors.onPrimarySoft,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stream.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${stream.type.label} • ${defaultFormat.label}$sizeStr",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.SMART) },
                    enabled = !stream.isDrm,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(sniffColors.primarySoft)
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "Download audio stream",
                        tint = sniffColors.onPrimarySoft,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        return
    }

    val sizeText = defaultFormat.estimatedBytes.takeIf { it > 0 }?.let { formatFileSize(it) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = sniffColors.surfaceContainerLow,
        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenDetails)
    ) {
        Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val cardCtx = LocalContext.current
                val cardThumbUrl = remember(stream.thumbnailUrl, stream.url, stream.pageUrl) {
                    resolveMediaThumbUrl(stream.thumbnailUrl, stream.url, stream.pageUrl)
                }
                val cardThumbReq = remember(cardThumbUrl, stream.pageUrl, stream.headers) {
                    cardThumbUrl?.let { buildMediaThumbRequest(cardCtx, it, stream.pageUrl, stream.headers) }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 84.dp, height = 50.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF191B23))
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(24.dp)
                    )
                    if (cardThumbReq != null) {
                        AsyncImage(
                            model = cardThumbReq,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (stream.durationSec > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(5.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = formatDuration(stream.durationSec),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = Color.White
                            )
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = stream.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(shape = CircleShape, color = sniffColors.primarySoft) {
                            Text(
                                text = stream.type.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = sniffColors.onPrimarySoft,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        Surface(shape = CircleShape, color = sniffColors.secondaryContainer) {
                            Text(
                                text = stream.qualityLabel ?: defaultFormat.label,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.Medium,
                                color = sniffColors.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        if (sizeText != null) {
                            Text(
                                text = sizeText,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.SMART) },
                    enabled = !stream.isDrm,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1.45f).height(36.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Download", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.MUX) },
                    enabled = !stream.isDrm,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = sniffColors.surfaceCard,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    modifier = Modifier.weight(0.9f).height(36.dp)
                ) {
                    Icon(Icons.Default.Merge, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Mux", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.AUDIO) },
                    enabled = !stream.isDrm,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = sniffColors.surfaceCard,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    modifier = Modifier.weight(0.95f).height(36.dp)
                ) {
                    Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Audio", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = onCopy,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = sniffColors.surfaceCard,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

private fun inferShortcutBrand(url: String): Pair<String, Long> {
    val host = runCatching { android.net.Uri.parse(url).host }.getOrNull().orEmpty().lowercase()
    return when {
        "music.youtube." in host -> "ytmusic" to 0xFFFF0033
        "youtube." in host || "youtu.be" in host -> "youtube" to 0xFFDC2626
        "instagram." in host -> "instagram" to 0xFF712AE2
        "vimeo." in host -> "vimeo" to 0xFF1AB7EA
        "x.com" in host || "twitter." in host -> "x" to 0xFF14171A
        "facebook." in host || "fb." in host -> "facebook" to 0xFF1877F2
        "reddit." in host -> "reddit" to 0xFFFF4500
        "dailymotion." in host -> "dailymotion" to 0xFF0066DC
        "soundcloud." in host -> "soundcloud" to 0xFFFF5500
        else -> "" to 0xFF2563EB
    }
}

private fun normalizeShortcutUrl(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return ""
    return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun SnifferStartPage(
    searchQuery: String,
    isIncognito: Boolean = false,
    desktopMode: Boolean,
    adBlockEnabled: Boolean,
    snifferEnabled: Boolean,
    blockedCount: Int,
    recentLinks: List<RecentLinkItem>,
    shortcuts: List<SavedShortcutItem>,
    bookmarksCount: Int = 0,
    historyCount: Int = 0,
    suggestions: List<UrlSuggestion> = emptyList(),
    onOpenBookmarks: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onClearRecentLinks: () -> Unit,
    onSaveShortcuts: (List<SavedShortcutItem>) -> Unit,
    onResetShortcuts: () -> Unit,
    onToggleDesktopMode: () -> Unit,
    onToggleAdBlock: () -> Unit,
    onToggleSniffer: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onPasteClick: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    var isEditingShortcuts by remember { mutableStateOf(false) }
    var shortcutDialogTarget by remember { mutableStateOf<SavedShortcutItem?>(null) }
    var showAddShortcutDialog by remember { mutableStateOf(false) }
    var draggingShortcutId by remember { mutableStateOf<String?>(null) }

    fun moveShortcutStep(siteId: String, delta: Int) {
        val fromIdx = shortcuts.indexOfFirst { it.id == siteId }
        val toIdx = (fromIdx + delta).coerceIn(0, (shortcuts.size - 1).coerceAtLeast(0))
        if (fromIdx >= 0 && fromIdx != toIdx) {
            val mutable = shortcuts.toMutableList()
            val moved = mutable.removeAt(fromIdx)
            mutable.add(toIdx, moved)
            onSaveShortcuts(mutable)
        }
    }

    Surface(
        color = sniffColors.gradientStart,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            sniffColors.gradientStart,
                            sniffColors.surfaceCard,
                            sniffColors.gradientEnd
                        )
                    )
                )
                .verticalScroll(rememberScrollState(), enabled = draggingShortcutId == null)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(
                14.dp,
                if (recentLinks.isEmpty()) Alignment.CenterVertically else Alignment.Top
            )
        ) {
            // Top Minimal Utility Strip (Recent Links Shelf)
            if (recentLinks.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recent Links",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onClearRecentLinks)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        recentLinks.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                pair.forEach { link ->
                                    val hostLabel = runCatching { android.net.Uri.parse(link.url).host }.getOrNull().orEmpty().ifBlank { link.url }
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = sniffColors.surfaceCard.copy(alpha = 0.88f),
                                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.42f)),
                                        shadowElevation = 1.dp,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable { onNavigate(link.url) }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp)
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .size(28.dp)
                                                    .clip(CircleShape)
                                                    .background(sniffColors.primarySoft)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.History,
                                                    contentDescription = null,
                                                    tint = sniffColors.onPrimarySoft,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = link.title,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = hostLabel,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                                if (pair.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            // Enlarged Centered Spotlight Command Hub Card
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = sniffColors.surfaceCard.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(13.dp),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 18.dp)
                ) {
                    Text(
                        text = "MediaSniff",
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontSize = 28.sp,
                            lineHeight = 34.sp
                        ),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        StatusPillChip(
                            icon = Icons.Default.Shield,
                            label = if (adBlockEnabled) "$blockedCount" else "Shields OFF",
                            bgColor = if (adBlockEnabled) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            fgColor = if (adBlockEnabled) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            borderColor = if (adBlockEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent,
                            onClick = onToggleAdBlock
                        )
                        StatusPillChip(
                            icon = Icons.Default.Radar,
                            label = if (snifferEnabled) "Sniffer ON" else "Sniffer OFF",
                            bgColor = if (snifferEnabled) sniffColors.secondaryContainer else sniffColors.surfaceContainer,
                            fgColor = if (snifferEnabled) sniffColors.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            borderColor = if (snifferEnabled) MaterialTheme.colorScheme.secondary.copy(alpha = 0.22f) else Color.Transparent,
                            onClick = onToggleSniffer
                        )
                        StatusPillChip(
                            icon = if (desktopMode) Icons.Default.Computer else Icons.Default.PhoneAndroid,
                            label = if (desktopMode) "Desktop UA" else "Mobile UA",
                            bgColor = if (desktopMode) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            fgColor = if (desktopMode) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            borderColor = if (desktopMode) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent,
                            onClick = onToggleDesktopMode
                        )
                        StatusPillChip(
                            icon = Icons.Default.Bookmark,
                            label = if (bookmarksCount > 0) "Bookmarks ($bookmarksCount)" else "Bookmarks",
                            bgColor = if (bookmarksCount > 0) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            fgColor = if (bookmarksCount > 0) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            borderColor = if (bookmarksCount > 0) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent,
                            onClick = onOpenBookmarks
                        )
                        StatusPillChip(
                            icon = Icons.Default.History,
                            label = if (historyCount > 0) "History ($historyCount)" else "History",
                            bgColor = if (historyCount > 0) sniffColors.primarySoft else sniffColors.surfaceContainer,
                            fgColor = if (historyCount > 0) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                            borderColor = if (historyCount > 0) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent,
                            onClick = onOpenHistory
                        )
                        if (isIncognito) {
                            StatusPillChip(
                                icon = Icons.Default.VisibilityOff,
                                label = "Private Tab",
                                bgColor = Color(0xFF4A148C).copy(alpha = 0.14f),
                                fgColor = Color(0xFF7B1FA2),
                                borderColor = Color(0xFF7B1FA2).copy(alpha = 0.28f),
                                onClick = {}
                            )
                        }
                    }

                    // Spotlight Search / Paste Capsule
                    Surface(
                        shape = CircleShape,
                        color = sniffColors.surfaceContainerLow,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = 16.dp, end = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(Modifier.width(9.dp))
                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "Search or paste link...",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                                        color = MaterialTheme.colorScheme.outline,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = onSearchQueryChange,
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Go
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onGo = { onNavigate(searchQuery) }
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { onSearchQueryChange("") },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Clear,
                                        contentDescription = "Clear",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(4.dp))
                            Button(
                                onClick = {
                                    if (searchQuery.isBlank()) onPasteClick() else onNavigate(searchQuery)
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(40.dp)
                            ) {
                                Icon(
                                    imageVector = if (searchQuery.isBlank()) Icons.Default.ContentPaste else Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = if (searchQuery.isBlank()) "Paste" else "Go",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    if (searchQuery.isNotBlank()) {
                        UrlSuggestionsCard(
                            suggestions = suggestions,
                            query = searchQuery,
                            onSelectUrl = onNavigate,
                            onSearchGoogle = { onNavigate(searchQuery) }
                        )
                    }
                }
            }

            // Asymmetric Glossy Bento Launcher (Editable Quick Shortcuts with Logos)
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = sniffColors.surfaceCard.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.42f)),
                shadowElevation = 3.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Quick Shortcuts",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isEditingShortcuts) {
                                Surface(
                                    shape = CircleShape,
                                    color = sniffColors.surfaceContainer,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable {
                                            onResetShortcuts()
                                            isEditingShortcuts = false
                                        }
                                ) {
                                    Text(
                                        text = "Reset",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                    )
                                }
                            }
                            Surface(
                                shape = CircleShape,
                                color = sniffColors.primarySoft,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { showAddShortcutDialog = true }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Add,
                                        contentDescription = "Add shortcut",
                                        tint = sniffColors.onPrimarySoft,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Add",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = sniffColors.onPrimarySoft
                                    )
                                }
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (isEditingShortcuts) MaterialTheme.colorScheme.primary else sniffColors.surfaceContainer,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { isEditingShortcuts = !isEditingShortcuts }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isEditingShortcuts) Icons.Default.Check else Icons.Default.Edit,
                                        contentDescription = if (isEditingShortcuts) "Done editing" else "Edit shortcuts",
                                        tint = if (isEditingShortcuts) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = if (isEditingShortcuts) "Done" else "Edit",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isEditingShortcuts) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    if (isEditingShortcuts && shortcuts.isNotEmpty()) {
                        Text(
                            text = "Drag any shortcut tile or use \u2039 \u203A to reorder \u2022 Tap to edit",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    if (shortcuts.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = sniffColors.surfaceContainerLow,
                            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { showAddShortcutDialog = true }
                        ) {
                            Text(
                                text = "No shortcuts yet. Tap + Add to pin your favorite video sites or Reset to restore defaults.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        val shortcutsState by rememberUpdatedState(shortcuts)
                        val tileRects = remember { mutableStateMapOf<String, Rect>() }
                        var containerPosInRoot by remember { mutableStateOf(Offset.Zero) }
                        var dragFingerInContainer by remember { mutableStateOf(Offset.Zero) }
                        var dragFingerOffsetFromTile by remember { mutableStateOf(Offset.Zero) }
                        var dragTileWidthPx by remember { mutableStateOf(0) }

                        LaunchedEffect(isEditingShortcuts) {
                            if (!isEditingShortcuts) draggingShortcutId = null
                        }

                        // Single container gesture detector allows seamless dragging across Hero Row <-> Grid Rows
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coords ->
                                    containerPosInRoot = coords.positionInRoot()
                                }
                                .pointerInput(isEditingShortcuts) {
                                    if (!isEditingShortcuts) return@pointerInput
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val downRoot = containerPosInRoot + down.position
                                        val hit = tileRects.entries.firstOrNull { (_, r) -> r.contains(downRoot) }
                                            ?: return@awaitEachGesture
                                        val pointerId = down.id
                                        val startPos = down.position
                                        var dragStarted = false
                                        var lastSwapAt = 0L

                                        try {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                                if (!change.pressed) break
                                                val movedDist = (change.position - startPos).getDistance()
                                                if (!dragStarted && movedDist > viewConfiguration.touchSlop) {
                                                    dragStarted = true
                                                    draggingShortcutId = hit.key
                                                    dragTileWidthPx = hit.value.width.roundToInt().coerceAtLeast(80)
                                                    dragFingerOffsetFromTile = downRoot - hit.value.topLeft
                                                    dragFingerInContainer = change.position
                                                }
                                                if (dragStarted) {
                                                    change.consume()
                                                    dragFingerInContainer = change.position
                                                    val fingerRoot = containerPosInRoot + change.position
                                                    val now = System.currentTimeMillis()
                                                    if (now - lastSwapAt >= 110L) {
                                                        val target = tileRects.entries.firstOrNull { (id, r) ->
                                                            id != hit.key && r.contains(fingerRoot)
                                                        }
                                                        if (target != null) {
                                                            val list = shortcutsState
                                                            val fromIdx = list.indexOfFirst { it.id == hit.key }
                                                            val toIdx = list.indexOfFirst { it.id == target.key }
                                                            if (fromIdx >= 0 && toIdx >= 0 && fromIdx != toIdx) {
                                                                val mutable = list.toMutableList()
                                                                val moved = mutable.removeAt(fromIdx)
                                                                mutable.add(toIdx, moved)
                                                                onSaveShortcuts(mutable)
                                                                lastSwapAt = now
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } finally {
                                            if (dragStarted) draggingShortcutId = null
                                        }
                                    }
                                }
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Row 1: Hero Row with YouTube, Instagram & YouTube Music pinned on top
                                val heroPair = when {
                                    shortcuts.size >= 3 -> shortcuts.take(3)
                                    shortcuts.size >= 2 -> shortcuts.take(2)
                                    else -> emptyList()
                                }
                                val gridItems = if (heroPair.isNotEmpty()) shortcuts.drop(heroPair.size) else shortcuts

                                if (heroPair.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        heroPair.forEach { site ->
                                            val tintColor = if (site.colorArgb != 0L) Color(site.colorArgb) else MaterialTheme.colorScheme.primary
                                            val isDraggingThis = draggingShortcutId == site.id
                                            val idx = shortcuts.indexOfFirst { it.id == site.id }
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .alpha(if (isDraggingThis) 0.22f else 1f)
                                                    .onGloballyPositioned { coords ->
                                                        tileRects[site.id] = coords.boundsInRoot()
                                                    }
                                                    .clip(RoundedCornerShape(16.dp))
                                                    .background(
                                                        Brush.verticalGradient(
                                                            listOf(
                                                                tintColor.copy(alpha = 0.09f),
                                                                sniffColors.surfaceCard
                                                            )
                                                        )
                                                    )
                                                    .border(
                                                        width = if (isEditingShortcuts) 1.5.dp else 1.dp,
                                                        color = tintColor.copy(alpha = if (isEditingShortcuts) 0.45f else 0.25f),
                                                        shape = RoundedCornerShape(16.dp)
                                                    )
                                                    .combinedClickable(
                                                        onClick = {
                                                            if (isEditingShortcuts) {
                                                                shortcutDialogTarget = site
                                                            } else {
                                                                onNavigate(site.url)
                                                            }
                                                        },
                                                        onLongClick = {
                                                            if (!isEditingShortcuts) {
                                                                isEditingShortcuts = true
                                                            } else {
                                                                shortcutDialogTarget = site
                                                            }
                                                        }
                                                    )
                                                    .padding(10.dp)
                                            ) {
                                                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        ShortcutBrandLogo(shortcut = site, size = 32.dp)
                                                        if (isEditingShortcuts) {
                                                            Surface(
                                                                shape = CircleShape,
                                                                color = MaterialTheme.colorScheme.error,
                                                                modifier = Modifier
                                                                    .size(22.dp)
                                                                    .clip(CircleShape)
                                                                    .clickable {
                                                                        onSaveShortcuts(shortcuts.filterNot { it.id == site.id })
                                                                    }
                                                            ) {
                                                                Box(contentAlignment = Alignment.Center) {
                                                                    Icon(
                                                                        Icons.Default.Close,
                                                                        contentDescription = "Remove ${site.name}",
                                                                        tint = Color.White,
                                                                        modifier = Modifier.size(14.dp)
                                                                    )
                                                                }
                                                            }
                                                        } else {
                                                            Icon(
                                                                imageVector = Icons.Default.ArrowOutward,
                                                                contentDescription = null,
                                                                tint = tintColor,
                                                                modifier = Modifier.size(17.dp)
                                                            )
                                                        }
                                                    }
                                                    Column {
                                                        Text(
                                                            text = site.name,
                                                            style = MaterialTheme.typography.labelLarge,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Text(
                                                            text = site.subtitle.ifBlank {
                                                                runCatching { android.net.Uri.parse(site.url).host }.getOrNull().orEmpty()
                                                            },
                                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    if (isEditingShortcuts) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.SpaceBetween,
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Surface(
                                                                shape = CircleShape,
                                                                color = sniffColors.surfaceContainer,
                                                                modifier = Modifier
                                                                    .size(22.dp)
                                                                    .clip(CircleShape)
                                                                    .clickable(enabled = idx > 0) { moveShortcutStep(site.id, -1) }
                                                            ) {
                                                                Box(contentAlignment = Alignment.Center) {
                                                                    Icon(
                                                                        Icons.Default.ChevronLeft,
                                                                        contentDescription = "Move left",
                                                                        tint = if (idx > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                                                        modifier = Modifier.size(15.dp)
                                                                    )
                                                                }
                                                            }
                                                            Icon(
                                                                Icons.Default.DragIndicator,
                                                                contentDescription = "Drag to reorder",
                                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                                                modifier = Modifier.size(15.dp)
                                                            )
                                                            Surface(
                                                                shape = CircleShape,
                                                                color = sniffColors.surfaceContainer,
                                                                modifier = Modifier
                                                                    .size(22.dp)
                                                                    .clip(CircleShape)
                                                                    .clickable(enabled = idx in 0 until shortcuts.lastIndex) { moveShortcutStep(site.id, 1) }
                                                            ) {
                                                                Box(contentAlignment = Alignment.Center) {
                                                                    Icon(
                                                                        Icons.Default.ChevronRight,
                                                                        contentDescription = "Move right",
                                                                        tint = if (idx in 0 until shortcuts.lastIndex) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                                                        modifier = Modifier.size(15.dp)
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Remaining Shortcuts in 3-Column Bento Tiles
                                gridItems.chunked(3).forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        rowItems.forEach { site ->
                                            val isDraggingThis = draggingShortcutId == site.id
                                            val idx = shortcuts.indexOfFirst { it.id == site.id }
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .alpha(if (isDraggingThis) 0.22f else 1f)
                                                    .onGloballyPositioned { coords ->
                                                        tileRects[site.id] = coords.boundsInRoot()
                                                    }
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(16.dp),
                                                    color = sniffColors.surfaceContainerLow,
                                                    border = BorderStroke(
                                                        width = if (isEditingShortcuts) 1.4.dp else 1.dp,
                                                        color = if (isEditingShortcuts) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                                        else sniffColors.outlineVariant.copy(alpha = 0.42f)
                                                    ),
                                                    shadowElevation = 1.dp,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(16.dp))
                                                        .combinedClickable(
                                                            onClick = {
                                                                if (isEditingShortcuts) {
                                                                    shortcutDialogTarget = site
                                                                } else {
                                                                    onNavigate(site.url)
                                                                }
                                                            },
                                                            onLongClick = {
                                                                if (!isEditingShortcuts) {
                                                                    isEditingShortcuts = true
                                                                } else {
                                                                    shortcutDialogTarget = site
                                                                }
                                                            }
                                                        )
                                                ) {
                                                    Column(
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 11.dp)
                                                    ) {
                                                        ShortcutBrandLogo(shortcut = site, size = 34.dp)
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text(
                                                                text = site.name,
                                                                style = MaterialTheme.typography.labelMedium,
                                                                fontWeight = FontWeight.SemiBold,
                                                                textAlign = TextAlign.Center,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                            Text(
                                                                text = site.subtitle.ifBlank {
                                                                    runCatching { android.net.Uri.parse(site.url).host }.getOrNull().orEmpty()
                                                                },
                                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                textAlign = TextAlign.Center,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                        if (isEditingShortcuts) {
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                horizontalArrangement = Arrangement.SpaceEvenly,
                                                                verticalAlignment = Alignment.CenterVertically
                                                            ) {
                                                                Surface(
                                                                    shape = CircleShape,
                                                                    color = sniffColors.surfaceContainer,
                                                                    modifier = Modifier
                                                                        .size(22.dp)
                                                                        .clip(CircleShape)
                                                                        .clickable(enabled = idx > 0) { moveShortcutStep(site.id, -1) }
                                                                ) {
                                                                    Box(contentAlignment = Alignment.Center) {
                                                                        Icon(
                                                                            Icons.Default.ChevronLeft,
                                                                            contentDescription = "Move left",
                                                                            tint = if (idx > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                                                            modifier = Modifier.size(15.dp)
                                                                        )
                                                                    }
                                                                }
                                                                Icon(
                                                                    Icons.Default.DragIndicator,
                                                                    contentDescription = "Drag to reorder",
                                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                                                    modifier = Modifier.size(14.dp)
                                                                )
                                                                Surface(
                                                                    shape = CircleShape,
                                                                    color = sniffColors.surfaceContainer,
                                                                    modifier = Modifier
                                                                        .size(22.dp)
                                                                        .clip(CircleShape)
                                                                        .clickable(enabled = idx in 0 until shortcuts.lastIndex) { moveShortcutStep(site.id, 1) }
                                                                ) {
                                                                    Box(contentAlignment = Alignment.Center) {
                                                                        Icon(
                                                                            Icons.Default.ChevronRight,
                                                                            contentDescription = "Move right",
                                                                            tint = if (idx in 0 until shortcuts.lastIndex) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                                                            modifier = Modifier.size(15.dp)
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                                if (isEditingShortcuts) {
                                                    Surface(
                                                        shape = CircleShape,
                                                        color = MaterialTheme.colorScheme.error,
                                                        shadowElevation = 2.dp,
                                                        modifier = Modifier
                                                            .align(Alignment.TopEnd)
                                                            .padding(4.dp)
                                                            .size(20.dp)
                                                            .clip(CircleShape)
                                                            .clickable {
                                                                onSaveShortcuts(shortcuts.filterNot { it.id == site.id })
                                                            }
                                                    ) {
                                                        Box(contentAlignment = Alignment.Center) {
                                                            Icon(
                                                                Icons.Default.Close,
                                                                contentDescription = "Remove ${site.name}",
                                                                tint = Color.White,
                                                                modifier = Modifier.size(13.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        repeat(3 - rowItems.size) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }

                            // Floating Ghost Preview Overlay while dragging a shortcut tile
                            val draggingSite = draggingShortcutId?.let { id -> shortcuts.firstOrNull { it.id == id } }
                            if (draggingSite != null && dragTileWidthPx > 0) {
                                val density = androidx.compose.ui.platform.LocalDensity.current
                                val tileWidthDp = with(density) { dragTileWidthPx.toDp() }
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = sniffColors.surfaceCard,
                                    border = BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary),
                                    shadowElevation = 12.dp,
                                    modifier = Modifier
                                        .zIndex(20f)
                                        .offset {
                                            IntOffset(
                                                (dragFingerInContainer.x - dragFingerOffsetFromTile.x).roundToInt(),
                                                (dragFingerInContainer.y - dragFingerOffsetFromTile.y).roundToInt()
                                            )
                                        }
                                        .width(tileWidthDp)
                                        .graphicsLayer {
                                            scaleX = 1.07f
                                            scaleY = 1.07f
                                            alpha = 0.96f
                                        }
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.padding(12.dp)
                                    ) {
                                        ShortcutBrandLogo(shortcut = draggingSite, size = 36.dp)
                                        Text(
                                            text = draggingSite.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddShortcutDialog) {
        ShortcutEditorDialog(
            initial = null,
            onDismiss = { showAddShortcutDialog = false },
            onSave = { name, url, subtitle ->
                val normalized = normalizeShortcutUrl(url)
                val (brandKey, brandColor) = inferShortcutBrand(normalized)
                val newItem = SavedShortcutItem(
                    id = "custom_${System.currentTimeMillis()}",
                    name = name.trim(),
                    url = normalized,
                    subtitle = subtitle.trim(),
                    brandKey = brandKey,
                    colorArgb = brandColor
                )
                onSaveShortcuts(shortcuts + newItem)
                showAddShortcutDialog = false
            },
            onDelete = null
        )
    }

    shortcutDialogTarget?.let { target ->
        ShortcutEditorDialog(
            initial = target,
            onDismiss = { shortcutDialogTarget = null },
            onSave = { name, url, subtitle ->
                val normalized = normalizeShortcutUrl(url)
                val (brandKey, brandColor) = inferShortcutBrand(normalized)
                val updated = shortcuts.map { item ->
                    if (item.id == target.id) {
                        item.copy(
                            name = name.trim(),
                            url = normalized,
                            subtitle = subtitle.trim(),
                            brandKey = brandKey,
                            colorArgb = brandColor
                        )
                    } else item
                }
                onSaveShortcuts(updated)
                shortcutDialogTarget = null
            },
            onDelete = {
                onSaveShortcuts(shortcuts.filterNot { it.id == target.id })
                shortcutDialogTarget = null
            }
        )
    }
}

@Composable
private fun ShortcutBrandLogo(
    shortcut: SavedShortcutItem,
    size: Dp
) {
    val brandKey = shortcut.brandKey.ifBlank { inferShortcutBrand(shortcut.url).first }
    val bgColor = if (shortcut.colorArgb != 0L) Color(shortcut.colorArgb) else MaterialTheme.colorScheme.primary

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .then(
                if (brandKey == "instagram") {
                    Modifier.background(
                        Brush.linearGradient(
                            colors = listOf(
                                Color(0xFFF58529),
                                Color(0xFFDD2A7B),
                                Color(0xFF8134AF),
                                Color(0xFF515BD4)
                            )
                        )
                    )
                } else {
                    Modifier.background(bgColor)
                }
            )
    ) {
        when (brandKey) {
            "youtube" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    val rectW = w * 0.62f
                    val rectH = h * 0.43f
                    val left = (w - rectW) / 2f
                    val top = (h - rectH) / 2f
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(left, top),
                        size = Size(rectW, rectH),
                        cornerRadius = CornerRadius(h * 0.11f, h * 0.11f)
                    )
                    val playPath = Path().apply {
                        moveTo(w * 0.44f, h * 0.39f)
                        lineTo(w * 0.44f, h * 0.61f)
                        lineTo(w * 0.61f, h * 0.50f)
                        close()
                    }
                    drawPath(playPath, color = bgColor)
                }
            }
            "ytmusic" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    drawCircle(
                        color = Color.White,
                        radius = w * 0.275f,
                        center = Offset(w / 2f, h / 2f),
                        style = Stroke(width = w * 0.065f)
                    )
                    val playPath = Path().apply {
                        moveTo(w * 0.435f, h * 0.375f)
                        lineTo(w * 0.435f, h * 0.625f)
                        lineTo(w * 0.635f, h * 0.50f)
                        close()
                    }
                    drawPath(playPath, color = Color.White)
                }
            }
            "instagram" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    val boxSize = w * 0.54f
                    val off = (w - boxSize) / 2f
                    val strokeW = w * 0.075f
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(off, off),
                        size = Size(boxSize, boxSize),
                        cornerRadius = CornerRadius(w * 0.15f, w * 0.15f),
                        style = Stroke(width = strokeW)
                    )
                    drawCircle(
                        color = Color.White,
                        radius = w * 0.125f,
                        center = Offset(w / 2f, h / 2f),
                        style = Stroke(width = strokeW)
                    )
                    drawCircle(
                        color = Color.White,
                        radius = w * 0.036f,
                        center = Offset(w * 0.65f, h * 0.35f)
                    )
                }
            }
            "vimeo" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    val path = Path().apply {
                        moveTo(w * 0.27f, h * 0.40f)
                        cubicTo(w * 0.34f, h * 0.31f, w * 0.42f, h * 0.32f, w * 0.45f, h * 0.43f)
                        lineTo(w * 0.50f, h * 0.57f)
                        cubicTo(w * 0.52f, h * 0.62f, w * 0.55f, h * 0.59f, w * 0.58f, h * 0.52f)
                        cubicTo(w * 0.61f, h * 0.46f, w * 0.60f, h * 0.42f, w * 0.55f, h * 0.42f)
                        cubicTo(w * 0.59f, h * 0.31f, w * 0.72f, h * 0.29f, w * 0.73f, h * 0.42f)
                        cubicTo(w * 0.74f, h * 0.54f, w * 0.58f, h * 0.73f, w * 0.46f, h * 0.73f)
                        cubicTo(w * 0.39f, h * 0.73f, w * 0.35f, h * 0.61f, w * 0.31f, h * 0.48f)
                        cubicTo(w * 0.30f, h * 0.44f, w * 0.28f, h * 0.44f, w * 0.25f, h * 0.47f)
                        close()
                    }
                    drawPath(path, color = Color.White)
                }
            }
            "x" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    // Bottom-left to top-right thin diagonal
                    drawLine(
                        color = Color.White,
                        start = Offset(w * 0.28f, h * 0.72f),
                        end = Offset(w * 0.72f, h * 0.28f),
                        strokeWidth = w * 0.08f,
                        cap = StrokeCap.Round
                    )
                    // Top-left to bottom-right double parallel bars for crisp X mark
                    val p = Path().apply {
                        moveTo(w * 0.26f, h * 0.28f)
                        lineTo(w * 0.38f, h * 0.28f)
                        lineTo(w * 0.74f, h * 0.72f)
                        lineTo(w * 0.62f, h * 0.72f)
                        close()
                    }
                    drawPath(p, color = Color.White)
                }
            }
            "facebook" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    val p = Path().apply {
                        moveTo(w * 0.45f, h * 0.96f)
                        lineTo(w * 0.45f, h * 0.56f)
                        lineTo(w * 0.34f, h * 0.56f)
                        lineTo(w * 0.34f, h * 0.44f)
                        lineTo(w * 0.45f, h * 0.44f)
                        lineTo(w * 0.45f, h * 0.35f)
                        cubicTo(w * 0.45f, h * 0.22f, w * 0.53f, h * 0.16f, w * 0.64f, h * 0.16f)
                        lineTo(w * 0.71f, h * 0.16f)
                        lineTo(w * 0.71f, h * 0.27f)
                        lineTo(w * 0.65f, h * 0.27f)
                        cubicTo(w * 0.59f, h * 0.27f, w * 0.58f, h * 0.30f, w * 0.58f, h * 0.35f)
                        lineTo(w * 0.58f, h * 0.44f)
                        lineTo(w * 0.70f, h * 0.44f)
                        lineTo(w * 0.68f, h * 0.56f)
                        lineTo(w * 0.58f, h * 0.56f)
                        lineTo(w * 0.58f, h * 0.96f)
                        close()
                    }
                    drawPath(p, color = Color.White)
                }
            }
            "reddit" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    // Ears
                    drawCircle(Color.White, radius = w * 0.075f, center = Offset(w * 0.25f, h * 0.50f))
                    drawCircle(Color.White, radius = w * 0.075f, center = Offset(w * 0.75f, h * 0.50f))
                    // Face oval
                    drawOval(
                        color = Color.White,
                        topLeft = Offset(w * 0.23f, h * 0.39f),
                        size = Size(w * 0.54f, h * 0.37f)
                    )
                    // Bent antenna + pom-pom
                    val antenna = Path().apply {
                        moveTo(w * 0.50f, h * 0.39f)
                        lineTo(w * 0.54f, h * 0.24f)
                        lineTo(w * 0.66f, h * 0.27f)
                    }
                    drawPath(antenna, color = Color.White, style = Stroke(width = w * 0.055f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawCircle(Color.White, radius = w * 0.055f, center = Offset(w * 0.68f, h * 0.27f))
                    // Eyes
                    drawCircle(bgColor, radius = w * 0.048f, center = Offset(w * 0.40f, h * 0.55f))
                    drawCircle(bgColor, radius = w * 0.048f, center = Offset(w * 0.60f, h * 0.55f))
                }
            }
            "dailymotion" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    drawCircle(Color.White, radius = w * 0.20f, center = Offset(w * 0.45f, h * 0.57f))
                    drawRect(
                        color = Color.White,
                        topLeft = Offset(w * 0.55f, h * 0.22f),
                        size = Size(w * 0.12f, h * 0.53f)
                    )
                    drawCircle(bgColor, radius = w * 0.095f, center = Offset(w * 0.45f, h * 0.57f))
                }
            }
            "soundcloud" -> {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = this.size.width
                    val h = this.size.height
                    val bottom = h * 0.68f
                    // Equalizer bars on the left
                    val barW = w * 0.045f
                    drawRoundRect(Color.White, Offset(w * 0.20f, h * 0.52f), Size(barW, bottom - h * 0.52f), CornerRadius(barW, barW))
                    drawRoundRect(Color.White, Offset(w * 0.28f, h * 0.44f), Size(barW, bottom - h * 0.44f), CornerRadius(barW, barW))
                    drawRoundRect(Color.White, Offset(w * 0.36f, h * 0.48f), Size(barW, bottom - h * 0.48f), CornerRadius(barW, barW))
                    // Cloud body on the right
                    drawCircle(Color.White, radius = w * 0.16f, center = Offset(w * 0.56f, h * 0.52f))
                    drawCircle(Color.White, radius = w * 0.115f, center = Offset(w * 0.69f, h * 0.565f))
                    drawRect(Color.White, Offset(w * 0.44f, h * 0.52f), Size(w * 0.26f, bottom - h * 0.52f))
                }
            }
            else -> {
                val host = runCatching { android.net.Uri.parse(shortcut.url).host }.getOrNull().orEmpty()
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White)
                        .border(1.dp, bgColor.copy(alpha = 0.25f), CircleShape)
                ) {
                    Text(
                        text = shortcut.name.take(1).uppercase().ifBlank { "?" },
                        color = bgColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    if (host.isNotBlank()) {
                        AsyncImage(
                            model = "https://www.google.com/s2/favicons?domain=$host&sz=128",
                            contentDescription = shortcut.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(4.dp)
                                .clip(CircleShape)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutEditorDialog(
    initial: SavedShortcutItem?,
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, subtitle: String) -> Unit,
    onDelete: (() -> Unit)?
) {
    val sniffColors = MaterialTheme.sniffColors
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember(initial) { mutableStateOf(initial?.url.orEmpty()) }
    var subtitle by remember(initial) { mutableStateOf(initial?.subtitle.orEmpty()) }
    val isValid = name.isNotBlank() && url.isNotBlank()

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = sniffColors.surfaceCard,
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
            shadowElevation = 14.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (initial == null) "Add Quick Shortcut" else "Edit Shortcut",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (onDelete != null) {
                        IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete shortcut",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                ShortcutInputField(
                    label = "Name",
                    value = name,
                    placeholder = "e.g. Twitch, Bilibili",
                    onValueChange = { name = it }
                )
                ShortcutInputField(
                    label = "Website URL",
                    value = url,
                    placeholder = "https://...",
                    onValueChange = { url = it }
                )
                ShortcutInputField(
                    label = "Subtitle (optional)",
                    value = subtitle,
                    placeholder = "Live & Clips",
                    onValueChange = { subtitle = it }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = { onSave(name, url, subtitle) },
                        enabled = isValid,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text(if (initial == null) "Add" else "Save", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutInputField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = sniffColors.surfaceContainerLow,
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp)
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun UrlSuggestionsCard(
    suggestions: List<UrlSuggestion>,
    query: String,
    onSelectUrl: (String) -> Unit,
    onSearchGoogle: () -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = sniffColors.surfaceCard,
        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            suggestions.forEach { item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectUrl(item.url) }
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Icon(
                        imageVector = when (item.source) {
                            "Bookmark" -> Icons.Default.Bookmark
                            "History" -> Icons.Default.History
                            else -> Icons.Default.ArrowOutward
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${item.source} • ${item.url}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.25f))
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSearchGoogle)
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Search Google for \"${query.trim()}\"",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun StatusPillChip(
    icon: ImageVector,
    label: String,
    bgColor: Color,
    fgColor: Color,
    borderColor: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = bgColor,
        border = if (borderColor != Color.Transparent) BorderStroke(1.dp, borderColor) else null,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = fgColor,
                maxLines = 1
            )
        }
    }
}
