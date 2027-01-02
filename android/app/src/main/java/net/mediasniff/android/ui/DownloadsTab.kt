package net.mediasniff.android.ui

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.DownloadEngineMode
import net.mediasniff.android.core.DownloadStatus
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.engine.BrowserDownloadHelper

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadsTab(
    downloads: List<DownloadTask>,
    isFetching: Boolean,
    engineReady: Boolean,
    engineError: String?,
    saveLocationLabel: String = "Downloads/MediaSniff",
    onAnalyzeUrl: (String) -> Unit,
    onPauseDownload: (String) -> Unit = {},
    onResumeDownload: (DownloadTask) -> Unit = {},
    onCancelDownload: (String) -> Unit,
    onRetryTask: (DownloadTask) -> Unit = {},
    onRetryWithYtDlp: (DownloadTask) -> Unit,
    onRemoveDownload: (String) -> Unit,
    onOpenFile: (DownloadTask) -> Unit,
    onClearCompleted: () -> Unit
) {
    val context = LocalContext.current
    val sniffColors = MaterialTheme.sniffColors
    var urlInput by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf("All") }

    val filteredDownloads = remember(downloads, searchQuery, activeFilter) {
        val q = searchQuery.trim().lowercase()
        downloads.filter { task ->
            val matchesFilter = when (activeFilter) {
                "Video" -> !task.isAudioOnly
                "Audio" -> task.isAudioOnly
                "MKV" -> !task.isAudioOnly && (task.embedMkv || task.filename.endsWith(".mkv", ignoreCase = true))
                "Failed" -> task.status == DownloadStatus.FAILED || task.status == DownloadStatus.CANCELLED
                else -> true
            }
            val matchesQuery = q.isBlank() ||
                task.title.lowercase().contains(q) ||
                task.filename.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Compact Page Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                Text(
                    text = "Downloads",
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = saveLocationLabel,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Surface(
                shape = CircleShape,
                color = sniffColors.primarySoft,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { BrowserDownloadHelper.openSystemDownloads(context) }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Icon(
                        Icons.Default.FolderOpen,
                        contentDescription = "System Downloads",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Files",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Engine status banner if still initializing or errored
        if (!engineReady) {
            Surface(
                color = if (engineError != null) sniffColors.errorContainer else sniffColors.primarySoft,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    1.dp,
                    if (engineError != null) MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (engineError == null) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Initializing embedded yt-dlp & FFmpeg...",
                            style = MaterialTheme.typography.bodySmall,
                            color = sniffColors.onPrimarySoft
                        )
                    } else {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = sniffColors.onErrorContainer)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Engine error: $engineError",
                            style = MaterialTheme.typography.bodySmall,
                            color = sniffColors.onErrorContainer
                        )
                    }
                }
            }
        }

        // Glossy Paste Link & Fetch Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = sniffColors.surfaceCard.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = sniffColors.surfaceContainerLow,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 14.dp, end = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Link,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier.weight(1f)
                        ) {
                                    if (urlInput.isEmpty()) {
                                        Text(
                                            text = "Paste video or YouTube playlist link",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.outline,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                            BasicTextField(
                                value = urlInput,
                                onValueChange = { urlInput = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    if (urlInput.isNotBlank() && engineReady && !isFetching) {
                                        onAnalyzeUrl(urlInput)
                                    }
                                }),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (urlInput.isNotEmpty()) {
                            IconButton(
                                onClick = { urlInput = "" },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear link", modifier = Modifier.size(16.dp))
                            }
                        } else {
                            Surface(
                                shape = CircleShape,
                                color = sniffColors.primarySoft,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        val pasted = runCatching {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                        }.getOrDefault("").trim()
                                        if (pasted.isNotEmpty()) {
                                            urlInput = pasted
                                        }
                                    }
                            ) {
                                Text(
                                    text = "Paste",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = sniffColors.onPrimarySoft,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = { onAnalyzeUrl(urlInput) },
                    enabled = urlInput.isNotBlank() && !isFetching && engineReady,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                ) {
                    if (isFetching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isFetching) "Fetching Formats..." else "Fetch Video Formats",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Queue & Saved Header + Search & Filter Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Queue & Saved (${filteredDownloads.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (downloads.any { it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.FAILED || it.status == DownloadStatus.CANCELLED }) {
                Text(
                    text = "Clear Finished",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onClearCompleted)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        if (downloads.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = CircleShape,
                    color = sniffColors.surfaceContainerLow,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp)
                    ) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Search downloads...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(22.dp)) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear search", modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("All", "Video", "Audio", "MKV", "Failed").forEach { filter ->
                        StitchFilterPill(
                            label = filter,
                            selected = activeFilter == filter,
                            onClick = { activeFilter = filter }
                        )
                    }
                }
            }
        }

        if (filteredDownloads.isEmpty()) {
            Surface(
                color = sniffColors.surfaceCard.copy(alpha = 0.9f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.42f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (downloads.isEmpty()) {
                        "No downloads yet. Paste a video or playlist link above, share to MediaSniff, or browse in Sniffer."
                    } else {
                        "No downloads match \"$searchQuery\" ($activeFilter)."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(18.dp)
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filteredDownloads, key = { it.id }) { task ->
                    DownloadCard(
                        task = task,
                        onPause = { onPauseDownload(task.id) },
                        onResume = { onResumeDownload(task) },
                        onCancel = { onCancelDownload(task.id) },
                        onRetry = { onRetryTask(task) },
                        onRetryWithYtDlp = { onRetryWithYtDlp(task) },
                        onRemove = { onRemoveDownload(task.id) },
                        onOpen = { onOpenFile(task) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    task: DownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRetryWithYtDlp: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    val isActive = task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED
    val isPaused = task.status == DownloadStatus.PAUSED
    val isFailed = task.status == DownloadStatus.FAILED
    val cardColor = when {
        isActive -> sniffColors.primarySoft.copy(alpha = 0.85f)
        isPaused -> sniffColors.warningContainer.copy(alpha = 0.4f)
        isFailed -> sniffColors.errorContainer.copy(alpha = 0.35f)
        else -> sniffColors.surfaceCard.copy(alpha = 0.94f)
    }
    val cardBorder = when {
        isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
        isPaused -> sniffColors.warning.copy(alpha = 0.4f)
        isFailed -> MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
        else -> sniffColors.outlineVariant.copy(alpha = 0.45f)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cardColor,
        border = BorderStroke(1.dp, cardBorder),
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = task.status == DownloadStatus.COMPLETED, onClick = onOpen)
    ) {
        Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val context = LocalContext.current
                val mediaMeta by produceState<Pair<Bitmap?, Long>>(initialValue = null to task.durationSec, task.outputUri, task.thumbnailUrl, task.durationSec, task.status) {
                    val needThumb = task.thumbnailUrl.isNullOrBlank()
                    val needDur = task.durationSec <= 0L
                    if ((needThumb || needDur) && task.status == DownloadStatus.COMPLETED && !task.outputUri.isNullOrBlank()) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                val mmr = MediaMetadataRetriever()
                                mmr.setDataSource(context, Uri.parse(task.outputUri))
                                val bmp = if (needThumb) {
                                    if (task.isAudioOnly) {
                                        mmr.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                                    } else {
                                        mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                            ?: mmr.frameAtTime
                                    }
                                } else null
                                val dur = if (needDur) {
                                    (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000L
                                } else task.durationSec
                                mmr.release()
                                bmp to dur
                            }.getOrElse { null to task.durationSec }
                        }
                    }
                }
                val localFrame = mediaMeta.first
                val effectiveDurationSec = if (task.durationSec > 0L) task.durationSec else mediaMeta.second
                val resolvedThumb = remember(task.thumbnailUrl, task.url, task.cookieDomainUrl) {
                    resolveMediaThumbUrl(task.thumbnailUrl, task.url, task.cookieDomainUrl)
                }
                val thumbRequest = remember(resolvedThumb, task.cookieDomainUrl, task.headers) {
                    resolvedThumb?.let { buildMediaThumbRequest(context, it, task.cookieDomainUrl, task.headers) }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 82.dp, height = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF191B23))
                ) {
                    Icon(
                        imageVector = if (task.isAudioOnly) Icons.Default.AudioFile else Icons.Default.VideoFile,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(22.dp)
                    )
                    if (localFrame != null && thumbRequest == null) {
                        Image(
                            bitmap = localFrame.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (thumbRequest != null) {
                        AsyncImage(
                            model = thumbRequest,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (effectiveDurationSec > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(3.dp)
                                .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(5.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = formatDuration(effectiveDurationSec),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = Color.White
                            )
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val displayTitle = task.title.ifBlank { task.filename.substringBeforeLast('.') }
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    when (task.status) {
                        DownloadStatus.COMPLETED -> {
                            val size = if (task.fileSizeBytes > 0) " • ${formatFileSize(task.fileSizeBytes)}" else ""
                            val ext = task.filename.substringAfterLast('.', "").uppercase()
                            val extSuffix = if (ext.isNotBlank()) " • $ext" else ""
                            val folderSuffix = task.folderName?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = sniffColors.success,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Completed$size$extSuffix$folderSuffix",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = sniffColors.onSuccessContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        DownloadStatus.RUNNING, DownloadStatus.QUEUED -> {
                            Text(
                                text = task.statusLine.ifBlank {
                                    if (task.progress > 0f) "Downloading ${task.progress.toInt()}%" else "Starting..."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = sniffColors.onPrimarySoft,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        DownloadStatus.PAUSED -> {
                            Text(
                                text = task.statusLine.ifBlank { "Paused" },
                                style = MaterialTheme.typography.bodySmall,
                                color = sniffColors.onWarningContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        else -> {
                            Text(
                                text = task.statusLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.width(6.dp))
                when (task.status) {
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onPause, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Pause,
                                    contentDescription = "Pause",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Cancel,
                                    contentDescription = "Cancel",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onResume, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = "Resume",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Cancel,
                                    contentDescription = "Cancel",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                    DownloadStatus.COMPLETED -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = CircleShape,
                                color = sniffColors.surfaceCard,
                                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.55f)),
                                shadowElevation = 1.dp,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .clickable(onClick = onOpen)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.PlayArrow,
                                        contentDescription = "Open",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Remove",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                    DownloadStatus.FAILED, DownloadStatus.CANCELLED -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onRetry, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Retry",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            if (task.status == DownloadStatus.FAILED &&
                                task.actionMode != DownloadActionMode.YTDLP &&
                                task.engineMode != DownloadEngineMode.YTDLP
                            ) {
                                IconButton(onClick = onRetryWithYtDlp, modifier = Modifier.size(32.dp)) {
                                    Icon(
                                        Icons.Default.Build,
                                        contentDescription = "Try with yt-dlp",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Remove",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (isActive || isPaused) {
                if (task.progress > 0f) {
                    val animatedProgress by animateFloatAsState(
                        targetValue = (task.progress / 100f).coerceIn(0f, 1f),
                        animationSpec = tween(durationMillis = 220),
                        label = "dlProgress"
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(sniffColors.surfaceCard)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedProgress)
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(if (isPaused) sniffColors.warning else MaterialTheme.colorScheme.primary)
                        )
                    }
                } else if (isActive) {
                    LinearProgressIndicator(
                        trackColor = sniffColors.surfaceCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isPaused) "Paused • ${task.progress.toInt()}%" else "${task.progress.toInt()}%",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold,
                        color = if (isPaused) sniffColors.onWarningContainer else sniffColors.onPrimarySoft
                    )
                    if (!isPaused && task.etaSeconds > 0) {
                        Text(
                            text = "ETA ${task.etaSeconds}s",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
