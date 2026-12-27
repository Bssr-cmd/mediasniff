package net.mediasniff.android.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import kotlin.math.roundToInt
import net.mediasniff.android.MediaSniffApp
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.data.BrowserStateStore
import net.mediasniff.android.data.RecentLinkItem
import net.mediasniff.android.data.SavedBrowserTab
import net.mediasniff.android.sniffer.SnifferWebViewFactory

private data class BrowserTabState(
    val id: String,
    val title: String,
    val url: String,
    val isStartPage: Boolean,
    val loadProgress: Int,
    val canGoBack: Boolean,
    val holder: SnifferWebViewFactory.Holder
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
    isSiteFullscreen: Boolean,
    blockedCount: Int,
    defaultQuality: String,
    inPipMode: Boolean,
    zoomToFill: Boolean,
    pauseMediaTrigger: Int,
    pendingNavigateUrl: String?,
    onConsumePendingNavigate: () -> Unit,
    onToggleDesktopMode: (Boolean) -> Unit,
    onToggleAdBlock: (Boolean) -> Unit,
    onToggleSniffer: (Boolean) -> Unit,
    onToggleBackgroundPlay: (Boolean) -> Unit,
    onToggleSiteFullscreen: (Boolean) -> Unit,
    onRequestPip: () -> Unit,
    onEnterFullscreen: (View, WebChromeClient.CustomViewCallback) -> Unit,
    onExitFullscreen: () -> Unit,
    onActiveTabChanged: (String) -> Unit,
    onCloseBrowserTab: (String) -> Unit,
    onSelectStream: (DetectedStream) -> Unit,
    onQuickDownload: (DetectedStream, FormatOption, DownloadActionMode) -> Unit,
    onCopyUrl: (String) -> Unit,
    onClearStreams: (String) -> Unit,
    onInspectCurrentUrl: (String) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as MediaSniffApp

    var addressText by remember { mutableStateOf("") }
    var startSearchText by remember { mutableStateOf("") }
    var isEditingAddress by remember { mutableStateOf(false) }
    var showDetectedDrawer by remember { mutableStateOf(false) }
    var showTabSwitcher by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var fabSize by remember { mutableStateOf(IntSize.Zero) }
    var fabOffsetX by remember { mutableFloatStateOf(-1f) }
    var fabOffsetY by remember { mutableFloatStateOf(-1f) }
    var exitFsOffsetX by remember { mutableFloatStateOf(-1f) }
    var exitFsOffsetY by remember { mutableFloatStateOf(-1f) }
    var exitFsSize by remember { mutableStateOf(IntSize.Zero) }

    val browserStore = remember { BrowserStateStore(context.applicationContext) }
    var recentLinks by remember { mutableStateOf(browserStore.loadRecentLinks()) }

    val tabs = remember { mutableStateListOf<BrowserTabState>() }
    val tabCounter = remember { intArrayOf(0) }
    var activeTabId by remember { mutableStateOf("") }

    fun persistBrowserTabs() {
        if (tabs.isEmpty()) return
        browserStore.saveTabs(
            tabs = tabs.map { SavedBrowserTab(it.id, it.title, it.url, it.isStartPage) },
            activeTabId = activeTabId
        )
    }

    val latestActiveTabId = rememberUpdatedState(activeTabId)
    val latestIsEditingAddress = rememberUpdatedState(isEditingAddress)
    val latestDesktopMode = rememberUpdatedState(desktopMode)
    val latestAdBlockEnabled = rememberUpdatedState(adBlockEnabled)
    val latestSnifferEnabled = rememberUpdatedState(snifferEnabled)
    val latestBackgroundPlay = rememberUpdatedState(backgroundPlayEnabled)
    val latestEnterFullscreen = rememberUpdatedState(onEnterFullscreen)
    val latestExitFullscreen = rememberUpdatedState(onExitFullscreen)

    fun buildTab(
        id: String,
        title: String = "New Tab",
        url: String = "",
        isStartPage: Boolean = true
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
                        if (navUrl.startsWith("http", ignoreCase = true)) {
                            recentLinks = browserStore.recordRecentLink(navUrl, cleanTitle)
                        }
                        persistBrowserTabs()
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
            onExitFullscreen = { latestExitFullscreen.value() }
        )
        return BrowserTabState(
            id = id,
            title = title,
            url = url,
            isStartPage = isStartPage,
            loadProgress = 0,
            canGoBack = false,
            holder = createdHolder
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

    LaunchedEffect(adBlockEnabled) {
        tabs.forEach { it.holder.setAdBlockEnabled(adBlockEnabled) }
    }

    LaunchedEffect(snifferEnabled) {
        tabs.forEach { it.holder.setSnifferEnabled(snifferEnabled) }
        if (!snifferEnabled) showDetectedDrawer = false
    }

    LaunchedEffect(backgroundPlayEnabled) {
        tabs.forEach { it.holder.setBackgroundPlayEnabled(backgroundPlayEnabled) }
    }

    LaunchedEffect(inPipMode, activeTabId) {
        activeTab.holder.setPipMode(inPipMode)
        if (inPipMode) {
            showDetectedDrawer = false
            showTabSwitcher = false
        }
    }

    LaunchedEffect(zoomToFill, activeTabId) {
        activeTab.holder.setZoomToFill(zoomToFill)
    }

    LaunchedEffect(pauseMediaTrigger) {
        if (pauseMediaTrigger > 0) {
            tabs.forEach { it.holder.pauseMedia() }
        }
    }

    fun updateActiveTab(transform: (BrowserTabState) -> BrowserTabState) {
        val idx = tabs.indexOfFirst { it.id == activeTab.id }
        if (idx >= 0) tabs[idx] = transform(tabs[idx])
    }

    fun resetTabToHome(tabId: String) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val tab = tabs[idx]
        tab.holder.webView.stopLoading()
        tab.holder.webView.loadUrl("about:blank")
        tabs[idx] = tab.copy(
            title = "New Tab",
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
        persistBrowserTabs()
    }

    fun createAndSwitchNewTab(): BrowserTabState {
        tabCounter[0] += 1
        val newId = "tab_${tabCounter[0]}"
        val newTab = buildTab(newId)
        tabs.add(newTab)
        activeTabId = newId
        addressText = ""
        isEditingAddress = false
        showTabSwitcher = false
        persistBrowserTabs()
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
        removed.holder.webView.destroy()
        persistBrowserTabs()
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
        } else {
            resetTabToHome(activeTab.id)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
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
            tabs[idx] = tabs[idx].copy(
                url = target,
                title = hostTitle,
                isStartPage = false,
                loadProgress = 5
            )
            recentLinks = browserStore.recordRecentLink(target, hostTitle)
            persistBrowserTabs()
        }
        startSearchText = ""
        addressText = target
        targetTab.holder.webView.loadUrl(target)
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
            // Hide browser chrome in PiP popup or Site Fullscreen mode
            if (!inPipMode && !isSiteFullscreen) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 2.dp
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    if (!activeTab.isStartPage && webView.canGoBack()) {
                                        webView.goBack()
                                        updateActiveTab { it.copy(canGoBack = webView.canGoBack()) }
                                    } else if (!activeTab.isStartPage) {
                                        resetTabToHome(activeTab.id)
                                    }
                                },
                                enabled = !activeTab.isStartPage,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(20.dp))
                            }

                            IconButton(
                                onClick = { resetTabToHome(activeTab.id) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Home,
                                    contentDescription = "Home",
                                    tint = if (activeTab.isStartPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            Spacer(Modifier.width(2.dp))

                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(start = 14.dp, end = 4.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.CenterStart,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        if (addressText.isEmpty()) {
                                            Text(
                                                text = "Search or enter URL",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Default.Clear, contentDescription = "Clear URL", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.width(2.dp))

                            IconButton(
                                onClick = {
                                    val next = !desktopMode
                                    onToggleDesktopMode(next)
                                    activeTab.holder.setDesktopMode(next)
                                    if (!activeTab.isStartPage) webView.reload()
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = if (desktopMode) Icons.Default.Computer else Icons.Default.PhoneAndroid,
                                    contentDescription = if (desktopMode) "Desktop UA active" else "Mobile UA active",
                                    tint = if (desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            IconButton(
                                onClick = { onToggleSiteFullscreen(true) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Fullscreen,
                                    contentDescription = "Full Screen (Hide Bars)",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(21.dp)
                                )
                            }

                            // Chrome-style tab counter [ N ]
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .padding(horizontal = 3.dp)
                                    .size(26.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(
                                        width = 1.8.dp,
                                        color = if (showTabSwitcher) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        shape = RoundedCornerShape(7.dp)
                                    )
                                    .clickable { showTabSwitcher = true }
                            ) {
                                Text(
                                    text = tabs.size.toString(),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (showTabSwitcher) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }

                            Box {
                                IconButton(
                                    onClick = { showOverflowMenu = true },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = "Browser menu",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showOverflowMenu,
                                    onDismissRequest = { showOverflowMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Full Screen (Hide Bars)") },
                                        leadingIcon = { Icon(Icons.Default.Fullscreen, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            onToggleSiteFullscreen(true)
                                        }
                                    )
                                    if (!activeTab.isStartPage) {
                                        DropdownMenuItem(
                                            text = { Text("Popup Player (PiP)") },
                                            leadingIcon = { Icon(Icons.Default.PictureInPictureAlt, contentDescription = null) },
                                            onClick = {
                                                showOverflowMenu = false
                                                scope.launch {
                                                    activeTab.holder.setPipMode(true)
                                                    delay(90L)
                                                    onRequestPip()
                                                }
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Reload & Rescan") },
                                            leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                                            onClick = {
                                                showOverflowMenu = false
                                                webView.reload()
                                                if (snifferEnabled) SnifferWebViewFactory.triggerRescan(webView)
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("New Tab") },
                                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            createAndSwitchNewTab()
                                        }
                                    )
                                }
                            }
                        }
                        if (!activeTab.isStartPage && activeTab.loadProgress in 1..99) {
                            LinearProgressIndicator(
                                progress = { activeTab.loadProgress / 100f },
                                modifier = Modifier.fillMaxWidth().height(2.dp)
                            )
                        } else {
                            HorizontalDivider()
                        }
                    }
                }
            }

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
                    SnifferStartPage(
                        searchQuery = startSearchText,
                        adBlockEnabled = adBlockEnabled,
                        snifferEnabled = snifferEnabled,
                        blockedCount = blockedCount,
                        recentLinks = recentLinks,
                        onClearRecentLinks = { recentLinks = browserStore.clearRecentLinks() },
                        onToggleAdBlock = { onToggleAdBlock(!adBlockEnabled) },
                        onToggleSniffer = { onToggleSniffer(!snifferEnabled) },
                        onSearchQueryChange = { startSearchText = it },
                        onNavigate = { navigateInTab(activeTab, it) }
                    )
                }
            }
        }

        // Freely draggable Sniff / N Found button (completely hidden when Sniffer mode is OFF or in PiP)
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
                ExtendedFloatingActionButton(
                    onClick = {
                        SnifferWebViewFactory.triggerRescan(webView)
                        showDetectedDrawer = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    BadgedBox(
                        badge = {
                            if (detectedStreams.isNotEmpty()) {
                                Badge { Text(detectedStreams.size.toString()) }
                            }
                        }
                    ) {
                        Icon(Icons.Default.Radar, contentDescription = "Detected Media")
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = if (detectedStreams.isEmpty()) "Sniff" else "${detectedStreams.size} Found",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        // Draggable translucent pill to exit Site Fullscreen cleanly
        if (isSiteFullscreen && !inPipMode) {
            val edgeMarginPx = with(density) { 12.dp.toPx() }
            val topMarginPx = with(density) { 28.dp.toPx() }
            val maxExitX = (containerSize.width - exitFsSize.width).coerceAtLeast(0).toFloat()
            val maxExitY = (containerSize.height - exitFsSize.height).coerceAtLeast(0).toFloat()
            if (exitFsOffsetX < 0f && containerSize.width > 0 && exitFsSize.width > 0) {
                exitFsOffsetX = (containerSize.width - exitFsSize.width - edgeMarginPx).coerceAtLeast(0f)
                exitFsOffsetY = topMarginPx.coerceIn(0f, maxExitY)
            }
            val exX = if (exitFsOffsetX >= 0f) exitFsOffsetX.coerceIn(0f, maxExitX).roundToInt() else 0
            val exY = if (exitFsOffsetY >= 0f) exitFsOffsetY.coerceIn(0f, maxExitY).roundToInt() else 0

            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.58f),
                contentColor = Color.White,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .offset { IntOffset(exX, exY) }
                    .onSizeChanged { exitFsSize = it }
                    .pointerInput(containerSize, exitFsSize) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val curX = if (exitFsOffsetX < 0f) maxExitX else exitFsOffsetX
                            val curY = if (exitFsOffsetY < 0f) 0f else exitFsOffsetY
                            exitFsOffsetX = (curX + dragAmount.x).coerceIn(0f, maxExitX)
                            exitFsOffsetY = (curY + dragAmount.y).coerceIn(0f, maxExitY)
                        }
                    }
                    .clip(CircleShape)
                    .clickable { onToggleSiteFullscreen(false) }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FullscreenExit,
                        contentDescription = "Exit Full Screen",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Exit",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }

    if (showTabSwitcher) {
        ModalBottomSheet(onDismissRequest = { showTabSwitcher = false }) {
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
                            TextButton(onClick = { closeAllTabs() }) {
                                Text("Close All")
                            }
                        }
                        FilledTonalButton(onClick = { createAndSwitchNewTab() }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New Tab")
                        }
                    }
                }

                // Quick Browser Mode & Shields Controls (Sniffer, Brave Shields, Background Play)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Radar,
                                contentDescription = null,
                                tint = if (snifferEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (snifferEnabled) "Stream Sniffer: ON" else "Normal Browser Mode",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (snifferEnabled) "Floating button active" else "Sniff button hidden",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = snifferEnabled,
                                onCheckedChange = onToggleSniffer
                            )
                        }
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = if (adBlockEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (adBlockEnabled) "Brave Shields: ON" else "Brave Shields: OFF",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "$blockedCount ads & trackers blocked",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = adBlockEnabled,
                                onCheckedChange = onToggleAdBlock
                            )
                        }
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Headphones,
                                contentDescription = null,
                                tint = if (backgroundPlayEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (backgroundPlayEnabled) "Background Play: ON" else "Background Play: OFF",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Keep YouTube playing when minimized",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = backgroundPlayEnabled,
                                onCheckedChange = onToggleBackgroundPlay
                            )
                        }
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (isSiteFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                contentDescription = null,
                                tint = if (isSiteFullscreen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Full Screen Page",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Hides top & bottom bars for full-bleed view",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = isSiteFullscreen,
                                onCheckedChange = {
                                    onToggleSiteFullscreen(it)
                                    showTabSwitcher = false
                                }
                            )
                        }
                    }
                }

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
                                val hostLabel = if (tab.isStartPage) {
                                    "Start Page"
                                } else {
                                    runCatching { android.net.Uri.parse(tab.url).host }.getOrNull() ?: tab.url
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isCurrent) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                    border = BorderStroke(
                                        width = if (isCurrent) 2.dp else 1.dp,
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            activeTabId = tab.id
                                            showTabSwitcher = false
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = if (tab.isStartPage) "New Tab" else tab.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(
                                                onClick = { closeTab(tab.id) },
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "Close tab",
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = hostLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (tabStreamsCount > 0) {
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = MaterialTheme.colorScheme.primary
                                                ) {
                                                    Text(
                                                        text = "$tabStreamsCount media",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onPrimary,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            } else {
                                                Text(
                                                    text = if (isCurrent) "Active" else "Idle",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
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

    if (showDetectedDrawer) {
        ModalBottomSheet(onDismissRequest = { showDetectedDrawer = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Detected Streams (${detectedStreams.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            onClearStreams(activeTab.id)
                            if (!activeTab.isStartPage) {
                                webView.reload()
                                SnifferWebViewFactory.triggerRescan(webView)
                            }
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Refetch")
                        }
                        if (activeTab.url.startsWith("http")) {
                            TextButton(onClick = {
                                showDetectedDrawer = false
                                onInspectCurrentUrl(activeTab.url)
                            }) {
                                Text("Grab")
                            }
                        }
                        if (detectedStreams.isNotEmpty()) {
                            TextButton(onClick = { onClearStreams(activeTab.id) }) {
                                Icon(Icons.Default.ClearAll, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear")
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                if (detectedStreams.isEmpty()) {
                    Text(
                        text = "Play the video for 1-2s to capture YouTube, Instagram, Vimeo, HLS, DASH, or MP4 streams — or tap Desktop Mode (computer icon) if a site hides playback on mobile web, or \"Grab Page\" to probe directly.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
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
}

@Composable
private fun DetectedStreamCard(
    stream: DetectedStream,
    defaultQuality: String,
    onOpenDetails: () -> Unit,
    onQuickAction: (FormatOption, DownloadActionMode) -> Unit,
    onCopy: () -> Unit
) {
    val targetH = defaultQuality.toIntOrNull() ?: 1080
    val defaultFormat = remember(stream.formats, targetH) {
        stream.formats.filterNot { it.isAudioOnly }
            .sortedBy { kotlin.math.abs(it.height - targetH) }
            .firstOrNull()
            ?: stream.formats.firstOrNull()
            ?: FormatOption("best", "Best Available", "bestvideo+bestaudio/best")
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetails)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 80.dp, height = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    if (!stream.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = stream.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    if (stream.durationSec > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(3.dp)
                                .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = formatDuration(stream.durationSec),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stream.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val durSuffix = if (stream.durationSec > 0) " • ${formatDuration(stream.durationSec)}" else ""
                    Text(
                        text = "${stream.type.label} • ${stream.qualityLabel ?: defaultFormat.label}$durSuffix",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Desktop-popup-style quick action bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilledTonalButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.SMART) },
                    enabled = !stream.isDrm,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1.25f)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Download", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.MUX) },
                    enabled = !stream.isDrm,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier.weight(0.85f)
                ) {
                    Icon(Icons.Default.Merge, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Mux", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.YTDLP) },
                    enabled = !stream.isDrm,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier.weight(0.9f)
                ) {
                    Text("yt-dlp", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = onCopy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy URL", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

private data class SiteShortcut(
    val name: String,
    val badge: String,
    val url: String,
    val color: Color,
    val subtitle: String
)

private val DEFAULT_SHORTCUTS = listOf(
    SiteShortcut("YouTube", "YT", "https://m.youtube.com", Color(0xFFFF0033), "Videos & Music"),
    SiteShortcut("Instagram", "IG", "https://www.instagram.com", Color(0xFFE1306C), "Reels & Posts"),
    SiteShortcut("Vimeo", "V", "https://vimeo.com", Color(0xFF1AB7EA), "HD & Adaptive"),
    SiteShortcut("X / Twitter", "X", "https://x.com", Color(0xFF14171A), "Clips & Media"),
    SiteShortcut("Facebook", "f", "https://m.facebook.com", Color(0xFF1877F2), "Watch & Reels"),
    SiteShortcut("Reddit", "R", "https://www.reddit.com", Color(0xFFFF4500), "DASH & GIFs"),
    SiteShortcut("Dailymotion", "D", "https://www.dailymotion.com", Color(0xFF0066DC), "Web Videos"),
    SiteShortcut("SoundCloud", "SC", "https://m.soundcloud.com", Color(0xFFFF5500), "Audio & Tracks")
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SnifferStartPage(
    searchQuery: String,
    adBlockEnabled: Boolean,
    snifferEnabled: Boolean,
    blockedCount: Int,
    recentLinks: List<RecentLinkItem>,
    onClearRecentLinks: () -> Unit,
    onToggleAdBlock: () -> Unit,
    onToggleSniffer: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onNavigate: (String) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "MediaSniff",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (adBlockEnabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { onToggleAdBlock() }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = "Ad Blocker",
                                tint = if (adBlockEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (adBlockEnabled) "Shields ON • $blockedCount" else "Shields OFF",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (adBlockEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (snifferEnabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { onToggleSniffer() }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Radar,
                                contentDescription = "Sniffer Mode",
                                tint = if (snifferEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (snifferEnabled) "Sniffer ON" else "Sniffer OFF",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (snifferEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Text(
                    text = if (snifferEnabled) {
                        "Search the web, paste any link, or open a platform to sniff and download streams on-device."
                    } else {
                        "Sniffer is OFF — browsing cleanly with Brave Shields and YouTube background/popup playback."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                placeholder = { Text("Search or paste video URL...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(
                    onGo = { onNavigate(searchQuery) }
                ),
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Quick Shortcuts",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DEFAULT_SHORTCUTS.chunked(2).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        rowItems.forEach { site ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 2.dp,
                                shadowElevation = 1.dp,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onNavigate(site.url) }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(site.color)
                                    ) {
                                        Text(
                                            text = site.badge,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = if (site.badge.length > 1) 14.sp else 17.sp
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = site.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = site.subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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

            if (recentLinks.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent Links",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = onClearRecentLinks) {
                        Text("Clear")
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    recentLinks.forEach { link ->
                        val hostLabel = runCatching { android.net.Uri.parse(link.url).host }.getOrNull().orEmpty().ifBlank { link.url }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onNavigate(link.url) }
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
                                        .background(MaterialTheme.colorScheme.primaryContainer)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.History,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = link.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = hostLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.Language,
                                    contentDescription = "Open",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Tip: Share a Reel or video directly to MediaSniff, or copy a link and open the app to grab it immediately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
    }
}
