package net.mediasniff.android.ui

import android.content.Context
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.mediasniff.android.core.DownloadStatus

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    initialTab: Int = 0,
    inPipMode: Boolean = false,
    onRequestPip: () -> Unit = {},
    onFullscreenChanged: (videoFullscreen: Boolean, siteFullscreen: Boolean, zoomToFill: Boolean) -> Unit = { _, _, _ -> }
) {
    val context = LocalContext.current
    val detectedStreams by viewModel.detectedStreams.collectAsStateWithLifecycle()
    val detectedStreamsByTab by viewModel.detectedStreamsByTab.collectAsStateWithLifecycle()
    val blockedCount by viewModel.blockedCount.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val selectedStream by viewModel.selectedStream.collectAsStateWithLifecycle()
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
    val pauseMediaTrigger by viewModel.pauseMediaTrigger.collectAsStateWithLifecycle()
    val zoomToFill by viewModel.zoomToFill.collectAsStateWithLifecycle()
    val isSiteFullscreen by viewModel.isSiteFullscreen.collectAsStateWithLifecycle()

    var activeTab by remember(initialTab) { mutableIntStateOf(initialTab) }
    var fullscreenEntry by remember { mutableStateOf<Pair<View, WebChromeClient.CustomViewCallback>?>(null) }
    var zoomBannerText by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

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

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = {
                if (!hideChromeForBrowser) {
                    SnackbarHost(snackbarHostState)
                }
            },
            bottomBar = {
                if (!hideChromeForBrowser) {
                    NavigationBar {
                        NavigationBarItem(
                            selected = activeTab == 0,
                            onClick = { activeTab = 0 },
                            icon = { Icon(Icons.Default.Language, contentDescription = if (settings.snifferEnabled) "Sniffer" else "Browser") },
                            label = { Text(if (settings.snifferEnabled) "Sniffer" else "Browser") }
                        )
                        NavigationBarItem(
                            selected = activeTab == 1,
                            onClick = { activeTab = 1 },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (activeDownloadCount > 0) {
                                            Badge { Text(activeDownloadCount.toString()) }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = "Downloads")
                                }
                            },
                            label = { Text("Downloads") }
                        )
                        NavigationBarItem(
                            selected = activeTab == 2,
                            onClick = { activeTab = 2 },
                            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                            label = { Text("Settings") }
                        )
                    }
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
                                Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Top))
                            else -> Modifier.padding(innerPadding).padding(top = 4.dp)
                        }
                    )
            ) {
                // Keep SnifferTab (and its multi-tab WebViews) permanently mounted so switching to Downloads/Settings never resets your page
                SnifferTab(
                    isActive = activeTab == 0,
                    detectedStreams = detectedStreams,
                    detectedStreamsByTab = detectedStreamsByTab,
                    desktopMode = settings.desktopUserAgent,
                    adBlockEnabled = settings.adBlockEnabled,
                    snifferEnabled = settings.snifferEnabled,
                    backgroundPlayEnabled = settings.backgroundPlayEnabled,
                    isSiteFullscreen = isSiteFullscreen,
                    blockedCount = blockedCount,
                    defaultQuality = settings.defaultQuality,
                    inPipMode = inPipMode,
                    zoomToFill = zoomToFill,
                    pauseMediaTrigger = pauseMediaTrigger,
                    pendingNavigateUrl = snifferNavigateUrl,
                    onConsumePendingNavigate = { viewModel.consumeSnifferNavigate() },
                    onToggleDesktopMode = { viewModel.setDesktopUserAgent(it) },
                    onToggleAdBlock = { viewModel.setAdBlockEnabled(it) },
                    onToggleSniffer = { viewModel.setSnifferEnabled(it) },
                    onToggleBackgroundPlay = { viewModel.setBackgroundPlayEnabled(it) },
                    onToggleSiteFullscreen = { viewModel.setSiteFullscreen(it) },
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
                    onInspectCurrentUrl = { viewModel.analyzeUrl(it) }
                )

                if (activeTab != 0 && !inPipMode && fullscreenEntry == null) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        when (activeTab) {
                            1 -> DownloadsTab(
                                downloads = downloads,
                                isFetching = isFetching,
                                engineReady = engineReady,
                                engineError = engineError,
                                onAnalyzeUrl = { viewModel.analyzeUrl(it) },
                                onCancelDownload = { viewModel.cancelDownload(it) },
                                onRetryWithYtDlp = { viewModel.retryFailedWithYtDlp(it) },
                                onRemoveDownload = { viewModel.removeDownload(it) },
                                onOpenFile = { viewModel.openDownloadedFile(context, it) },
                                onClearCompleted = { viewModel.clearCompleted() }
                            )
                            2 -> SettingsTab(
                                settings = settings,
                                blockedCount = blockedCount,
                                isUpdatingYtDlp = isUpdatingYtDlp,
                                onQualityChange = { viewModel.setDefaultQuality(it) },
                                onAudioFormatChange = { viewModel.setAudioFormat(it) },
                                onCookiesToggle = { viewModel.setUseWebViewCookies(it) },
                                onDirectHttpToggle = { viewModel.setPreferDirectHttp(it) },
                                onInstagramYtDlpToggle = { viewModel.setUseYtDlpForInstagram(it) },
                                onAdBlockToggle = { viewModel.setAdBlockEnabled(it) },
                                onSnifferToggle = { viewModel.setSnifferEnabled(it) },
                                onBackgroundPlayToggle = { viewModel.setBackgroundPlayEnabled(it) },
                                onUpdateYtDlp = { viewModel.updateYtDlp() }
                            )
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
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                shadowElevation = 12.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 22.dp)
                ) {
                    Text(
                        text = "Would you like to open this link?",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = clipUrl,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { viewModel.dismissClipboardPrompt() },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.weight(1f).height(46.dp)
                        ) {
                            Text("Cancel", fontWeight = FontWeight.Medium)
                        }
                        Button(
                            onClick = { viewModel.confirmClipboardLink() },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.weight(1f).height(46.dp)
                        ) {
                            Text("Confirm", fontWeight = FontWeight.SemiBold)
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
            onDownload = { format, customTitle, actionMode, audio ->
                viewModel.startDownload(stream, format, customTitle, actionMode, audio)
                activeTab = 1
            },
            onDownloadSubtitle = { sub, customTitle ->
                viewModel.downloadSubtitle(stream, sub, customTitle)
                activeTab = 1
            },
            onRefreshFormats = { viewModel.refreshStreamInfo(stream) },
            onCopyUrl = { viewModel.copyUrl(context, stream.url) }
        )
    }

    pendingYtDlpInspect?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissYtDlpInspectPrompt() },
            title = { Text("Use yt-dlp?") },
            text = {
                Text("${pending.reason}\n\nDo you want permission to probe this link using yt-dlp?")
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (pending.isInstagram) {
                        TextButton(onClick = {
                            activeTab = 0
                            viewModel.openUrlInSniffer(pending.url)
                        }) {
                            Text("Open Sniffer")
                        }
                    }
                    TextButton(onClick = { viewModel.confirmYtDlpInspect() }) {
                        Text("Allow yt-dlp")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissYtDlpInspectPrompt() }) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingYtDlpRetryTask?.let { failedTask ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissYtDlpRetryPrompt() },
            title = { Text("On-device download failed") },
            text = {
                Text("\"${failedTask.title}\" failed: ${failedTask.errorMessage ?: "Unknown error"}.\n\nDo you want to fall back to yt-dlp for this download?")
            },
            confirmButton = {
                TextButton(onClick = { viewModel.retryFailedWithYtDlp(failedTask) }) {
                    Text("Allow yt-dlp")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissYtDlpRetryPrompt() }) {
                    Text("Keep Failed")
                }
            }
        )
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
