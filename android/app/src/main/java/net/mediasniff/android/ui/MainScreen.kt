package net.mediasniff.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.mediasniff.android.core.DownloadStatus

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    initialTab: Int = 0
) {
    val context = LocalContext.current
    val detectedStreams by viewModel.detectedStreams.collectAsStateWithLifecycle()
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

    var activeTab by remember(initialTab) { mutableIntStateOf(initialTab) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeToast()
    }

    val activeDownloadCount = downloads.count {
        it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    icon = { Icon(Icons.Default.Language, contentDescription = "Sniffer") },
                    label = { Text("Sniffer") }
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
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Keep SnifferTab (and its WebView) permanently mounted so switching to Downloads/Settings never resets your page
            SnifferTab(
                isActive = activeTab == 0,
                detectedStreams = detectedStreams,
                desktopMode = settings.desktopUserAgent,
                defaultQuality = settings.defaultQuality,
                onToggleDesktopMode = { viewModel.setDesktopUserAgent(it) },
                onSelectStream = { viewModel.openStreamSheet(it) },
                onQuickDownload = { stream, fmt, mode ->
                    viewModel.startDownload(stream, fmt, stream.title, mode)
                    activeTab = 1
                },
                onCopyUrl = { viewModel.copyUrl(context, it) },
                onClearStreams = { viewModel.clearDetectedStreams() },
                onInspectCurrentUrl = { viewModel.analyzeUrl(it) }
            )

            if (activeTab != 0) {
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
                            isUpdatingYtDlp = isUpdatingYtDlp,
                            onQualityChange = { viewModel.setDefaultQuality(it) },
                            onAudioFormatChange = { viewModel.setAudioFormat(it) },
                            onCookiesToggle = { viewModel.setUseWebViewCookies(it) },
                            onDirectHttpToggle = { viewModel.setPreferDirectHttp(it) },
                            onInstagramYtDlpToggle = { viewModel.setUseYtDlpForInstagram(it) },
                            onUpdateYtDlp = { viewModel.updateYtDlp() }
                        )
                    }
                }
            }
        }
    }

    selectedStream?.let { stream ->
        StreamSheet(
            stream = stream,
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
                TextButton(onClick = { viewModel.confirmYtDlpInspect() }) {
                    Text("Allow yt-dlp")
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
