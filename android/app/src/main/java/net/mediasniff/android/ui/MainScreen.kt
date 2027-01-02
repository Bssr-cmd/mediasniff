package net.mediasniff.android.ui

import android.content.Context
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentPasteGo
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.mediasniff.android.core.DownloadStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    initialTab: Int = 0,
    inPipMode: Boolean = false,
    onRequestPip: () -> Unit = {},
    onMoveToBackground: () -> Unit = {},
    onFullscreenChanged: (videoFullscreen: Boolean, siteFullscreen: Boolean, zoomToFill: Boolean) -> Unit = { _, _, _ -> }
) {
    val context = LocalContext.current
    val detectedStreams by viewModel.detectedStreams.collectAsStateWithLifecycle()
    val detectedStreamsByTab by viewModel.detectedStreamsByTab.collectAsStateWithLifecycle()
    val blockedCount by viewModel.blockedCount.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val selectedStream by viewModel.selectedStream.collectAsStateWithLifecycle()
    val selectedPlaylist by viewModel.selectedPlaylist.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val cacheUsageBytes by viewModel.cacheUsageBytes.collectAsStateWithLifecycle()
    val currentBrowserUrl by viewModel.currentBrowserUrl.collectAsStateWithLifecycle()
    val isFetching by viewModel.isFetchingInfo.collectAsStateWithLifecycle()
    val isUpdatingYtDlp by viewModel.isUpdatingYtDlp.collectAsStateWithLifecycle()
    val engineReady by viewModel.engineReady.collectAsStateWithLifecycle()
    val engineError by viewModel.engineError.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
    val pendingYtDlpInspect by viewModel.pendingYtDlpInspect.collectAsStateWithLifecycle()
    val pendingYtDlpRetryTask by viewModel.pendingYtDlpRetryTask.collectAsStateWithLifecycle()
    val clipboardPromptUrl by viewModel.clipboardPromptUrl.collectAsStateWithLifecycle()
    val snifferNavigateUrl by viewModel.snifferNavigateUrl.collectAsStateWithLifecycle()
    val autoOpenStreamOnDetect by viewModel.autoOpenStreamOnDetect.collectAsStateWithLifecycle()
    val mediaFocusEvent by viewModel.mediaFocusEvent.collectAsStateWithLifecycle()
    val zoomToFill by viewModel.zoomToFill.collectAsStateWithLifecycle()
    val isSiteFullscreen by viewModel.isSiteFullscreen.collectAsStateWithLifecycle()
    val pendingSeekMs by viewModel.pendingSeekMs.collectAsStateWithLifecycle()
    val availableUpdate by viewModel.availableUpdate.collectAsStateWithLifecycle()
    val isCheckingUpdates by viewModel.isCheckingUpdates.collectAsStateWithLifecycle()
    val updateDownloadProgress by viewModel.updateDownloadProgress.collectAsStateWithLifecycle()
    val updateStatusText by viewModel.updateStatusText.collectAsStateWithLifecycle()
    val changelogText by viewModel.changelogText.collectAsStateWithLifecycle()
    val manualBackgroundPlayActive by viewModel.manualBackgroundPlayActive.collectAsStateWithLifecycle()
    val isMediaPlaying by viewModel.isMediaPlaying.collectAsStateWithLifecycle()
    val resumeSeq by viewModel.resumeSeq.collectAsStateWithLifecycle()

    var activeTab by remember(initialTab) { mutableIntStateOf(initialTab) }
    var browserTabIsStartPage by remember { mutableStateOf(true) }
    var browserMenuSeq by remember { mutableIntStateOf(0) }
    var browserMenuAction by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var fullscreenEntry by remember { mutableStateOf<Pair<View, WebChromeClient.CustomViewCallback>?>(null) }
    var zoomBannerText by remember { mutableStateOf<String?>(null) }
    var isMinimizingToBg by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val imeVisible = WindowInsets.isImeVisible

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.setCustomDownloadFolder(context, uri)
        }
    }

    val bgAnimScale by animateFloatAsState(
        targetValue = if (isMinimizingToBg) 0.91f else 1f,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "bgMinimizeScale"
    )
    val bgAnimAlpha by animateFloatAsState(
        targetValue = if (isMinimizingToBg) 0.82f else 1f,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "bgMinimizeAlpha"
    )

    LaunchedEffect(resumeSeq) {
        isMinimizingToBg = false
    }

    LaunchedEffect(isMinimizingToBg) {
        if (isMinimizingToBg) {
            kotlinx.coroutines.delay(145L)
            onMoveToBackground()
        }
    }

    LaunchedEffect(fullscreenEntry, isSiteFullscreen, activeTab, zoomToFill) {
        onFullscreenChanged(fullscreenEntry != null, activeTab == 0 && isSiteFullscreen, zoomToFill)
        if (fullscreenEntry == null) {
            zoomBannerText = null
        }
    }

    LaunchedEffect(zoomBannerText) {
        if (zoomBannerText != null) {
            kotlinx.coroutines.delay(1600L)
            zoomBannerText = null
        }
    }

    BackHandler(enabled = fullscreenEntry != null) {
        fullscreenEntry?.second?.onCustomViewHidden()
        fullscreenEntry = null
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeToast()
    }

    LaunchedEffect(snifferNavigateUrl) {
        if (!snifferNavigateUrl.isNullOrBlank()) {
            activeTab = 0
        }
    }

    LaunchedEffect(activeTab) {
        if (activeTab == 2) {
            viewModel.refreshCacheUsage(context)
        }
    }

    LaunchedEffect(detectedStreams, autoOpenStreamOnDetect) {
        if (autoOpenStreamOnDetect && detectedStreams.isNotEmpty() && selectedStream == null) {
            val preferred = detectedStreams.firstOrNull {
                it.type == net.mediasniff.android.core.StreamType.INSTAGRAM
            } ?: detectedStreams.first()
            viewModel.consumeAutoOpenStream()
            viewModel.openStreamSheet(preferred)
        }
    }

    val activeDownloadCount = downloads.count {
        it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
    }

    val hideChromeForBrowser = inPipMode || fullscreenEntry != null || (activeTab == 0 && isSiteFullscreen)
    val showBottomDock = !hideChromeForBrowser && !imeVisible
    val sniffColors = MaterialTheme.sniffColors

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = bgAnimScale
                scaleY = bgAnimScale
                alpha = bgAnimAlpha
            }
            .then(
                if (inPipMode || fullscreenEntry != null) {
                    Modifier.background(Color.Black)
                } else {
                    Modifier
                        .background(sniffColors.gradientStart)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    sniffColors.gradientStart,
                                    sniffColors.surfaceCard,
                                    sniffColors.gradientEnd
                                )
                            )
                        )
                }
            )
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = {
                if (!hideChromeForBrowser) {
                    SnackbarHost(snackbarHostState)
                }
            },
            bottomBar = {
                if (showBottomDock) {
                    FloatingNavDeck(
                        activeTab = activeTab,
                        snifferEnabled = settings.snifferEnabled,
                        desktopMode = settings.desktopUserAgent,
                        isStartPage = browserTabIsStartPage,
                        isPlaylistUrl = net.mediasniff.android.core.StreamFilters.extractYouTubePlaylistId(currentBrowserUrl) != null,
                        bookmarksCount = bookmarks.size,
                        manualBackgroundPlayActive = manualBackgroundPlayActive,
                        activeDownloadCount = activeDownloadCount,
                        onSelectTab = { activeTab = it },
                        onToggleDesktopMode = {
                            activeTab = 0
                            browserMenuAction = ++browserMenuSeq to "toggle_desktop"
                        },
                        onEnterFullscreen = {
                            activeTab = 0
                            viewModel.setSiteFullscreen(true)
                        },
                        onOpenBookmarks = {
                            activeTab = 0
                            browserMenuAction = ++browserMenuSeq to "bookmarks"
                        },
                        onOpenHistory = {
                            activeTab = 0
                            browserMenuAction = ++browserMenuSeq to "history"
                        },
                        onOpenBatchPlaylist = {
                            currentBrowserUrl?.let { viewModel.openPlaylistBatch(it) }
                        },
                        onToggleBackgroundPlayAction = {
                            activeTab = 0
                            if (manualBackgroundPlayActive) {
                                viewModel.stopManualBackgroundPlay()
                            } else {
                                viewModel.startBackgroundPlayNow()
                                isMinimizingToBg = true
                            }
                        },
                        onReloadRescan = {
                            activeTab = 0
                            browserMenuAction = ++browserMenuSeq to "reload"
                        },
                        onNewTab = {
                            activeTab = 0
                            browserMenuAction = ++browserMenuSeq to "new_tab"
                        },
                        onNewPrivateTab = {
                            activeTab = 0
                            browserMenuAction = ++browserMenuSeq to "new_private_tab"
                        }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        when {
                            inPipMode || fullscreenEntry != null -> Modifier
                            activeTab == 0 && isSiteFullscreen ->
                                Modifier
                                    .background(Color(0xFF0F0F0F))
                                    .padding(top = innerPadding.calculateTopPadding())
                            else -> Modifier.padding(innerPadding).imePadding()
                        }
                    )
            ) {
                // Keep SnifferTab (and its multi-tab WebViews) permanently mounted so switching tabs never resets pages
                SnifferTab(
                    isActive = activeTab == 0,
                    detectedStreams = detectedStreams,
                    detectedStreamsByTab = detectedStreamsByTab,
                    desktopMode = settings.desktopUserAgent,
                    adBlockEnabled = settings.adBlockEnabled,
                    snifferEnabled = settings.snifferEnabled,
                    backgroundPlayEnabled = settings.backgroundPlayEnabled || manualBackgroundPlayActive,
                    darkMode = when (settings.themeMode) {
                        net.mediasniff.android.core.AppThemeMode.DARK -> true
                        net.mediasniff.android.core.AppThemeMode.LIGHT -> false
                        net.mediasniff.android.core.AppThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                    },
                    isSiteFullscreen = isSiteFullscreen,
                    isMediaPlaying = isMediaPlaying,
                    blockedCount = blockedCount,
                    defaultQuality = settings.defaultQuality,
                    inPipMode = inPipMode,
                    zoomToFill = zoomToFill,
                    mediaFocusEvent = mediaFocusEvent,
                    seekTargetMs = pendingSeekMs,
                    browserMenuAction = browserMenuAction,
                    pendingNavigateUrl = snifferNavigateUrl,
                    onConsumePendingNavigate = { viewModel.consumeSnifferNavigate() },
                    onConsumeBrowserMenuAction = { browserMenuAction = null },
                    onActiveTabIsStartPageChanged = { isStart ->
                        browserTabIsStartPage = isStart
                        if (isStart && manualBackgroundPlayActive) {
                            viewModel.stopManualBackgroundPlay()
                        }
                    },
                    onActiveUrlChanged = { viewModel.updateCurrentBrowserUrl(it) },
                    onToggleDesktopMode = { viewModel.setDesktopUserAgent(it) },
                    onToggleAdBlock = { viewModel.setAdBlockEnabled(it) },
                    onToggleSniffer = { viewModel.setSnifferEnabled(it) },
                    onToggleBackgroundPlay = { viewModel.setBackgroundPlayEnabled(it) },
                    onToggleSiteFullscreen = { viewModel.setSiteFullscreen(it) },
                    onStartBackgroundPlay = {
                        viewModel.startBackgroundPlayNow()
                        isMinimizingToBg = true
                    },
                    onRequestPip = onRequestPip,
                    onEnterFullscreen = { v, cb -> fullscreenEntry = v to cb },
                    onExitFullscreen = { fullscreenEntry = null },
                    onActiveTabChanged = { viewModel.setActiveBrowserTab(it) },
                    onCloseBrowserTab = { viewModel.removeBrowserTab(it) },
                    onSelectStream = { viewModel.openStreamSheet(it) },
                    onQuickDownload = { stream, fmt, mode ->
                        viewModel.startDownload(stream, fmt, stream.title, mode)
                        activeTab = 1
                    },
                    onCopyUrl = { viewModel.copyUrl(context, it) },
                    onClearStreams = { viewModel.clearDetectedStreams(it) },
                    onInspectCurrentUrl = { viewModel.analyzeUrl(it) },
                    bookmarks = bookmarks,
                    onToggleBookmark = { title, url -> viewModel.toggleBookmark(title, url) },
                    onRemoveBookmark = { viewModel.removeBookmark(it) },
                    onOpenPlaylistBatch = { viewModel.openPlaylistBatch(it) }
                )

                if (activeTab != 0 && !inPipMode && fullscreenEntry == null) {
                    Surface(
                        color = sniffColors.gradientStart,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Box(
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
                        ) {
                        when (activeTab) {
                            1 -> DownloadsTab(
                                downloads = downloads,
                                isFetching = isFetching,
                                engineReady = engineReady,
                                engineError = engineError,
                                saveLocationLabel = settings.customDownloadFolderLabel ?: "Downloads/MediaSniff",
                                onAnalyzeUrl = { viewModel.analyzeUrl(it) },
                                onPauseDownload = { viewModel.pauseDownload(it) },
                                onResumeDownload = { viewModel.resumeDownload(it) },
                                onCancelDownload = { viewModel.cancelDownload(it) },
                                onRetryTask = { viewModel.retryFailedTask(it) },
                                onRetryWithYtDlp = { viewModel.retryFailedWithYtDlp(it) },
                                onRemoveDownload = { viewModel.removeDownload(it) },
                                onOpenFile = { viewModel.openDownloadedFile(context, it) },
                                onClearCompleted = { viewModel.clearCompleted() }
                            )
                            2 -> SettingsTab(
                                settings = settings,
                                blockedCount = blockedCount,
                                cacheUsageBytes = cacheUsageBytes,
                                isUpdatingYtDlp = isUpdatingYtDlp,
                                isCheckingAppUpdate = isCheckingUpdates,
                                onQualityChange = { viewModel.setDefaultQuality(it) },
                                onAudioFormatChange = { viewModel.setAudioFormat(it) },
                                onThemeModeChange = { viewModel.setThemeMode(it) },
                                onCookiesToggle = { viewModel.setUseWebViewCookies(it) },
                                onDirectHttpToggle = { viewModel.setPreferDirectHttp(it) },
                                onInstagramYtDlpToggle = { viewModel.setUseYtDlpForInstagram(it) },
                                onAdBlockToggle = { viewModel.setAdBlockEnabled(it) },
                                onSnifferToggle = { viewModel.setSnifferEnabled(it) },
                                onBackgroundPlayToggle = { viewModel.setBackgroundPlayEnabled(it) },
                                onMaxConcurrentChange = { viewModel.setMaxConcurrentDownloads(it) },
                                onWifiOnlyToggle = { viewModel.setWifiOnlyDownloads(it) },
                                onClearCache = { viewModel.clearAppCaches(context) },
                                onClearSiteData = { viewModel.clearSiteData(context) },
                                onChooseDownloadFolder = { folderPickerLauncher.launch(null) },
                                onResetDownloadFolder = { viewModel.resetCustomDownloadFolder() },
                                onUpdateYtDlp = { viewModel.updateYtDlp() },
                                onCheckAppUpdate = { viewModel.checkForAppUpdate(manual = true) },
                                onOpenChangelog = { viewModel.openChangelog() }
                            )
                        }
                    }
                    }
                }
            }
        }

        // True edge-to-edge HTML5 / YouTube fullscreen overlay + 2-finger pinch Zoom-to-Fill
        fullscreenEntry?.let { (customView, _) ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        PinchInterceptFrameLayout(ctx) { fill ->
                            viewModel.setZoomToFill(fill)
                            zoomBannerText = if (fill) "Zoomed to fill" else "Original"
                        }.apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    },
                    update = { container ->
                        val cur = if (container.childCount > 0) container.getChildAt(0) else null
                        if (cur !== customView) {
                            container.removeAllViews()
                            (customView.parent as? ViewGroup)?.removeView(customView)
                            container.addView(
                                customView,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                zoomBannerText?.let { banner ->
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 20.dp)
                    ) {
                        Text(
                            text = banner,
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }

    clipboardPromptUrl?.let { clipUrl ->
        Dialog(onDismissRequest = { viewModel.dismissClipboardPrompt() }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = sniffColors.surfaceCard,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
                tonalElevation = 6.dp,
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 22.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(sniffColors.primarySoft)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPasteGo,
                            contentDescription = null,
                            tint = sniffColors.onPrimarySoft,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Link from clipboard",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = sniffColors.surfaceContainerLow,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = clipUrl,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { viewModel.dismissClipboardPrompt() },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = sniffColors.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.weight(1f).height(44.dp)
                        ) {
                            Text("Cancel", fontWeight = FontWeight.Medium)
                        }
                        Button(
                            onClick = { viewModel.confirmClipboardLink() },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.weight(1f).height(44.dp)
                        ) {
                            Text("Open Link", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    selectedStream?.let { stream ->
        StreamSheet(
            stream = stream,
            tabStreams = detectedStreams,
            defaultQuality = settings.defaultQuality,
            isFetching = isFetching,
            onDismiss = { viewModel.closeStreamSheet() },
            onDownload = { format, customTitle, actionMode, audios, subs, embedMkv ->
                viewModel.startDownload(stream, format, customTitle, actionMode, audios, subs, embedMkv)
                activeTab = 1
            },
            onDownloadSubtitle = { sub, customTitle ->
                viewModel.downloadSubtitle(stream, sub, customTitle)
                activeTab = 1
            },
            onRefreshFormats = { viewModel.refreshStreamInfo(stream) },
            onCopyUrl = { viewModel.copyUrl(context, stream.url) },
            onOpenPlaylist = { playlistUrl -> viewModel.openPlaylistBatch(playlistUrl) }
        )
    }

    selectedPlaylist?.let { playlist ->
        PlaylistBatchSheet(
            playlist = playlist,
            defaultQuality = settings.defaultQuality,
            defaultAudioFormat = settings.audioFormat,
            onDismiss = { viewModel.closePlaylistBatch() },
            onQueueBatch = { videos, qualityH, audioOnly, audioExt, embedMkv, useYtDlp ->
                viewModel.queuePlaylistBatch(playlist, videos, qualityH, audioOnly, audioExt, embedMkv, useYtDlp)
                activeTab = 1
            }
        )
    }

    pendingYtDlpInspect?.let { pending ->
        Dialog(onDismissRequest = { viewModel.dismissYtDlpInspectPrompt() }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = sniffColors.surfaceCard,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(sniffColors.primarySoft)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Build,
                                contentDescription = null,
                                tint = sniffColors.onPrimarySoft,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text("Use yt-dlp?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = "${pending.reason}\n\nDo you want permission to probe this link using yt-dlp?",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (pending.isInstagram) {
                        OutlinedButton(
                            onClick = {
                                activeTab = 0
                                viewModel.openUrlInSniffer(pending.url)
                            },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth().height(42.dp)
                        ) {
                            Text("Open in Sniffer Instead")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { viewModel.dismissYtDlpInspectPrompt() },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = sniffColors.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.weight(1f).height(44.dp)
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = { viewModel.confirmYtDlpInspect() },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.weight(1f).height(44.dp)
                        ) {
                            Text("Allow yt-dlp", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    availableUpdate?.let { release ->
        val downloading = updateDownloadProgress != null
        val sizeMbText = if (release.sizeBytes > 0L) {
            String.format(java.util.Locale.US, " • %.1f MB", release.sizeBytes / (1024f * 1024f))
        } else {
            ""
        }
        Dialog(
            onDismissRequest = { if (!downloading) viewModel.dismissUpdateDialog() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = sniffColors.surfaceCard,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
                tonalElevation = 6.dp,
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth(0.92f)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(sniffColors.primarySoft)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SystemUpdateAlt,
                                contentDescription = null,
                                tint = sniffColors.onPrimarySoft,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Update Available (${release.tagName})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "v${net.mediasniff.android.BuildConfig.VERSION_NAME} → ${release.tagName}$sizeMbText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = sniffColors.surfaceContainerLow,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 300.dp)
                    ) {
                        ChangelogFormattedContent(
                            markdown = release.notes,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp)
                        )
                    }

                    if (downloading) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                progress = { (updateDownloadProgress ?: 0f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape)
                            )
                            Text(
                                text = updateStatusText ?: "Downloading APK...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { viewModel.skipAvailableUpdate() },
                                modifier = Modifier.height(42.dp)
                            ) {
                                Text("Skip")
                            }
                            FilledTonalButton(
                                onClick = { viewModel.dismissUpdateDialog() },
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = sniffColors.surfaceContainer,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                ),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Text("Later")
                            }
                            Button(
                                onClick = { viewModel.downloadAndInstallUpdate(context) },
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.weight(1.15f).height(42.dp)
                            ) {
                                Text("Update", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }

    changelogText?.let { notes ->
        Dialog(
            onDismissRequest = { viewModel.closeChangelog() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = sniffColors.surfaceCard,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
                tonalElevation = 6.dp,
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth(0.92f)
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
                            text = "Release Notes",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Surface(
                            shape = CircleShape,
                            color = sniffColors.primarySoft
                        ) {
                            Text(
                                text = "v${net.mediasniff.android.BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.SemiBold,
                                color = sniffColors.onPrimarySoft,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = sniffColors.surfaceContainerLow,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 200.dp, max = 440.dp)
                    ) {
                        ChangelogFormattedContent(
                            markdown = notes,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp)
                        )
                    }
                    Button(
                        onClick = { viewModel.closeChangelog() },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) {
                        Text("Close", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    pendingYtDlpRetryTask?.let { failedTask ->
        Dialog(onDismissRequest = { viewModel.dismissYtDlpRetryPrompt() }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = sniffColors.surfaceCard,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "On-device download failed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "\"${failedTask.title}\" failed: ${failedTask.errorMessage ?: "Unknown error"}.\n\nDo you want to fall back to yt-dlp for this download?",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { viewModel.dismissYtDlpRetryPrompt() },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = sniffColors.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.weight(1f).height(44.dp)
                        ) {
                            Text("Keep Failed")
                        }
                        Button(
                            onClick = { viewModel.retryFailedWithYtDlp(failedTask) },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.weight(1f).height(44.dp)
                        ) {
                            Text("Allow yt-dlp", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingNavDeck(
    activeTab: Int,
    snifferEnabled: Boolean,
    desktopMode: Boolean,
    isStartPage: Boolean,
    isPlaylistUrl: Boolean = false,
    bookmarksCount: Int = 0,
    manualBackgroundPlayActive: Boolean,
    activeDownloadCount: Int,
    onSelectTab: (Int) -> Unit,
    onToggleDesktopMode: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onOpenBookmarks: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onOpenBatchPlaylist: () -> Unit = {},
    onToggleBackgroundPlayAction: () -> Unit,
    onReloadRescan: () -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit = {}
) {
    val sniffColors = MaterialTheme.sniffColors
    var showBottomMenu by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = sniffColors.surfaceCard.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 10.dp,
            tonalElevation = 2.dp,
            modifier = Modifier.weight(1f)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                val tabCount = 3
                val slotWidth = maxWidth / tabCount
                val clampedIndex = activeTab.coerceIn(0, tabCount - 1)
                val indicatorOffset by animateDpAsState(
                    targetValue = slotWidth * clampedIndex,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "navPillSlide"
                )

                // Smooth sliding capsule indicator
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(slotWidth)
                        .height(38.dp)
                        .clip(CircleShape)
                        .background(sniffColors.primarySoft)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FloatingNavPill(
                        selected = activeTab == 0,
                        icon = Icons.Default.Language,
                        label = if (snifferEnabled) "Sniffer" else "Browser",
                        badgeCount = 0,
                        onClick = { onSelectTab(0) },
                        modifier = Modifier.weight(1f)
                    )
                    FloatingNavPill(
                        selected = activeTab == 1,
                        icon = Icons.Default.Download,
                        label = "Downloads",
                        badgeCount = activeDownloadCount,
                        onClick = { onSelectTab(1) },
                        modifier = Modifier.weight(1f)
                    )
                    FloatingNavPill(
                        selected = activeTab == 2,
                        icon = Icons.Default.Settings,
                        label = "Settings",
                        badgeCount = 0,
                        onClick = { onSelectTab(2) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Separate 3-dot Options Button beside the pill bar with a crisp gap
        Spacer(Modifier.width(6.dp))

        Box {
            Surface(
                shape = CircleShape,
                color = sniffColors.surfaceCard.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                shadowElevation = 10.dp,
                tonalElevation = 2.dp,
                modifier = Modifier.size(44.dp)
            ) {
                IconButton(
                    onClick = { showBottomMenu = true },
                    modifier = Modifier.fillMaxSize()
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Browser Options",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = showBottomMenu,
                onDismissRequest = { showBottomMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text(if (desktopMode) "Mobile Site (UA)" else "Desktop Site (UA)") },
                    leadingIcon = {
                        Icon(
                            imageVector = if (desktopMode) Icons.Default.PhoneAndroid else Icons.Default.Computer,
                            contentDescription = null
                        )
                    },
                    onClick = {
                        showBottomMenu = false
                        onToggleDesktopMode()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Full Screen (Hide Bars)") },
                    leadingIcon = { Icon(Icons.Default.Fullscreen, contentDescription = null) },
                    onClick = {
                        showBottomMenu = false
                        onEnterFullscreen()
                    }
                )
                if (!isStartPage) {
                    DropdownMenuItem(
                        text = {
                            Text(if (manualBackgroundPlayActive) "Stop Background Play" else "Play in Background")
                        },
                        leadingIcon = { Icon(Icons.Default.Headphones, contentDescription = null) },
                        onClick = {
                            showBottomMenu = false
                            onToggleBackgroundPlayAction()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (snifferEnabled) "Reload & Rescan" else "Reload Page") },
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        onClick = {
                            showBottomMenu = false
                            onReloadRescan()
                        }
                    )
                }
                if (!isStartPage && isPlaylistUrl) {
                    DropdownMenuItem(
                        text = { Text("Batch Queue Playlist") },
                        leadingIcon = { Icon(Icons.Default.PlaylistAddCheck, contentDescription = null) },
                        onClick = {
                            showBottomMenu = false
                            onOpenBatchPlaylist()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text(if (bookmarksCount > 0) "Bookmarks ($bookmarksCount)" else "Bookmarks") },
                    leadingIcon = { Icon(Icons.Default.Bookmarks, contentDescription = null) },
                    onClick = {
                        showBottomMenu = false
                        onOpenBookmarks()
                    }
                )
                DropdownMenuItem(
                    text = { Text("History") },
                    leadingIcon = { Icon(Icons.Default.History, contentDescription = null) },
                    onClick = {
                        showBottomMenu = false
                        onOpenHistory()
                    }
                )
                DropdownMenuItem(
                    text = { Text("New Tab") },
                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                    onClick = {
                        showBottomMenu = false
                        onNewTab()
                    }
                )
                DropdownMenuItem(
                    text = { Text("New Private Tab") },
                    leadingIcon = { Icon(Icons.Default.Security, contentDescription = null) },
                    onClick = {
                        showBottomMenu = false
                        onNewPrivateTab()
                    }
                )
            }
        }
    }
}

@Composable
private fun FloatingNavPill(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sniffColors = MaterialTheme.sniffColors
    val contentColor by animateColorAsState(
        targetValue = if (selected) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "navPillFg"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(38.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(17.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (badgeCount > 0) {
            Spacer(Modifier.width(4.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(17.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            ) {
                Text(
                    text = badgeCount.toString(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

private fun cleanChangelogText(raw: String): String {
    return raw
        .replace("\\r\\n", "\n")
        .replace("\\n", "\n")
        .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
        .replace("`", "")
        .replace("\\*", "*")
        .replace("\\_", "_")
        .replace("\\&", "&")
        .replace(Regex("""\\(?=[A-Za-z0-9\[\](){}.-])"""), "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .trim()
}

private fun formatChangelogAnnotatedLine(
    raw: String,
    strongColor: Color
): AnnotatedString {
    val cleaned = cleanChangelogText(raw)
    return buildAnnotatedString {
        var idx = 0
        while (idx < cleaned.length) {
            val start = cleaned.indexOf("**", idx)
            if (start == -1) {
                append(cleaned.substring(idx))
                break
            }
            val end = cleaned.indexOf("**", start + 2)
            if (end == -1) {
                append(cleaned.substring(idx))
                break
            }
            if (start > idx) {
                append(cleaned.substring(idx, start))
            }
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = strongColor)) {
                append(cleaned.substring(start + 2, end))
            }
            idx = end + 2
        }
    }
}

@Composable
private fun ChangelogFormattedContent(
    markdown: String,
    modifier: Modifier = Modifier
) {
    val sniffColors = MaterialTheme.sniffColors
    val primaryColor = MaterialTheme.colorScheme.onSurface
    val secondaryColor = MaterialTheme.colorScheme.onSurfaceVariant
    val lines = markdown
        .replace("\\r\\n", "\n")
        .replace("\\n", "\n")
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .split('\n')

    var renderedVersionCount = 0
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        lines.forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line == "---" || line == "***") return@forEach
            if (line.startsWith("# ")) return@forEach
            if (line.startsWith("All notable changes", ignoreCase = true)) return@forEach
            if (line.contains("**Full Changelog**", ignoreCase = true)) return@forEach

            when {
                line.startsWith("## ") -> {
                    if (renderedVersionCount > 0) {
                        HorizontalDivider(
                            color = sniffColors.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                    renderedVersionCount++
                    val headerText = cleanChangelogText(line.removePrefix("## ").trim())
                    val verMatch = Regex("""\[?([vV]?[0-9]+(?:\.[0-9]+)+)\]?(?:\s*[-–—]\s*(.+))?""").find(headerText)
                    if (verMatch != null) {
                        val verTag = verMatch.groupValues[1].let {
                            if (it.startsWith("v", ignoreCase = true)) it else "v$it"
                        }
                        val datePart = verMatch.groupValues[2].trim()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = if (renderedVersionCount == 1) 0.dp else 2.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = sniffColors.primarySoft
                            ) {
                                Text(
                                    text = verTag,
                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                                    fontWeight = FontWeight.Bold,
                                    color = sniffColors.onPrimarySoft,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                                )
                            }
                            if (datePart.isNotEmpty()) {
                                Text(
                                    text = datePart,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = secondaryColor
                                )
                            }
                        }
                    } else {
                        Text(
                            text = headerText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = primaryColor,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
                line.startsWith("### ") -> {
                    Text(
                        text = cleanChangelogText(line.removePrefix("### ").trim()),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> {
                    val body = line.drop(2).trim()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                        Text(
                            text = formatChangelogAnnotatedLine(body, primaryColor),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                lineHeight = 20.sp
                            ),
                            color = secondaryColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                else -> {
                    Text(
                        text = formatChangelogAnnotatedLine(line, primaryColor),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            lineHeight = 20.sp
                        ),
                        color = primaryColor
                    )
                }
            }
        }
    }
}

private class PinchInterceptFrameLayout(
    context: Context,
    private val onZoomToggle: (Boolean) -> Unit
) : FrameLayout(context) {
    private var accumScale = 1f
    private val detector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                accumScale = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                accumScale *= detector.scaleFactor
                if (accumScale >= 1.12f) {
                    onZoomToggle(true)
                    accumScale = 1f
                } else if (accumScale <= 0.88f) {
                    onZoomToggle(false)
                    accumScale = 1f
                }
                return true
            }
        }
    )

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        return if (ev.pointerCount >= 2) {
            detector.onTouchEvent(ev)
            true
        } else {
            false
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        return true
    }
}
