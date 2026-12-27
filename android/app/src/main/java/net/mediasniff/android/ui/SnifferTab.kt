package net.mediasniff.android.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import net.mediasniff.android.MediaSniffApp
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.sniffer.SnifferWebViewFactory

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnifferTab(
    isActive: Boolean,
    detectedStreams: List<DetectedStream>,
    desktopMode: Boolean,
    defaultQuality: String,
    onToggleDesktopMode: (Boolean) -> Unit,
    onSelectStream: (DetectedStream) -> Unit,
    onQuickDownload: (DetectedStream, FormatOption, DownloadActionMode) -> Unit,
    onCopyUrl: (String) -> Unit,
    onClearStreams: () -> Unit,
    onInspectCurrentUrl: (String) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as MediaSniffApp

    var addressText by remember { mutableStateOf("https://m.youtube.com") }
    var isEditingAddress by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf("https://m.youtube.com") }
    var loadProgress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var showDetectedDrawer by remember { mutableStateOf(false) }

    val holder = remember {
        SnifferWebViewFactory.create(
            context = context,
            registry = app.registry,
            initialDesktopMode = desktopMode,
            onPageChanged = { url, _ ->
                currentUrl = url
                if (!isEditingAddress) addressText = url
            },
            onLoadingProgress = { p -> loadProgress = p }
        ).apply {
            webView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            webView.loadUrl(currentUrl)
        }
    }
    val webView = holder.webView

    LaunchedEffect(desktopMode) {
        holder.setDesktopMode(desktopMode)
    }

    LaunchedEffect(currentUrl, loadProgress) {
        canGoBack = webView.canGoBack()
    }

    BackHandler(enabled = isActive && canGoBack) {
        webView.goBack()
        canGoBack = webView.canGoBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            webView.destroy()
        }
    }

    fun navigate(raw: String) {
        isEditingAddress = false
        val trimmed = raw.trim()
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            "." in trimmed && " " !in trimmed -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${android.net.Uri.encode(trimmed)}"
        }
        addressText = target
        webView.loadUrl(target)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Browser address bar + Desktop/Mobile UA toggle + Reload/Rescan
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
                                if (webView.canGoBack()) {
                                    webView.goBack()
                                    canGoBack = webView.canGoBack()
                                }
                            },
                            enabled = canGoBack
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }

                        OutlinedTextField(
                            value = addressText,
                            onValueChange = {
                                isEditingAddress = true
                                addressText = it
                            },
                            singleLine = true,
                            placeholder = { Text("Enter URL or search") },
                            trailingIcon = {
                                if (addressText.isNotEmpty()) {
                                    IconButton(onClick = {
                                        isEditingAddress = true
                                        addressText = ""
                                    }) {
                                        Icon(Icons.Default.Clear, contentDescription = "Clear URL", modifier = Modifier.size(18.dp))
                                    }
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = { navigate(addressText) }
                            ),
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.weight(1f)
                        )

                        IconButton(onClick = {
                            val next = !desktopMode
                            onToggleDesktopMode(next)
                            holder.setDesktopMode(next)
                            webView.reload()
                        }) {
                            Icon(
                                imageVector = if (desktopMode) Icons.Default.Computer else Icons.Default.PhoneAndroid,
                                contentDescription = if (desktopMode) "Desktop UA active" else "Mobile UA active",
                                tint = if (desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        IconButton(onClick = {
                            webView.reload()
                            SnifferWebViewFactory.triggerRescan(webView)
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload and Rescan")
                        }
                    }
                    if (loadProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { loadProgress / 100f },
                            modifier = Modifier.fillMaxWidth().height(2.dp)
                        )
                    } else {
                        HorizontalDivider()
                    }
                }
            }

            AndroidView(
                factory = { webView },
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        }

        // Floating detected-stream pill
        ExtendedFloatingActionButton(
            onClick = {
                SnifferWebViewFactory.triggerRescan(webView)
                showDetectedDrawer = true
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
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
                    Row {
                        TextButton(onClick = {
                            showDetectedDrawer = false
                            onInspectCurrentUrl(currentUrl)
                        }) {
                            Text("Grab Page")
                        }
                        if (detectedStreams.isNotEmpty()) {
                            IconButton(onClick = onClearStreams) {
                                Icon(Icons.Default.ClearAll, contentDescription = "Clear detected")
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
                if (!stream.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = stream.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 64.dp, height = 42.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stream.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${stream.type.label} • ${stream.qualityLabel ?: defaultFormat.label}",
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
                    modifier = Modifier.weight(1.3f)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Download", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.MUX) },
                    enabled = !stream.isDrm,
                    modifier = Modifier.weight(0.95f)
                ) {
                    Icon(Icons.Default.Merge, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Mux", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onQuickAction(defaultFormat, DownloadActionMode.YTDLP) },
                    enabled = !stream.isDrm,
                    modifier = Modifier.weight(0.95f)
                ) {
                    Text("yt-dlp", maxLines = 1)
                }
                IconButton(onClick = onCopy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy URL", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}
