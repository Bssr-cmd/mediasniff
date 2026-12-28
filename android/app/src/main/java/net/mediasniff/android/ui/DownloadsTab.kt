package net.mediasniff.android.ui

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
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
import androidx.compose.material.icons.filled.PlayArrow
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
import net.mediasniff.android.core.DownloadStatus
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.engine.BrowserDownloadHelper

@Composable
fun DownloadsTab(
    downloads: List<DownloadTask>,
    isFetching: Boolean,
    engineReady: Boolean,
    engineError: String?,
    onAnalyzeUrl: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRetryWithYtDlp: (DownloadTask) -> Unit,
    onRemoveDownload: (String) -> Unit,
    onOpenFile: (DownloadTask) -> Unit,
    onClearCompleted: () -> Unit
) {
    val context = LocalContext.current
    val sniffColors = MaterialTheme.sniffColors
    var urlInput by remember { mutableStateOf("") }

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
            Text(
                text = "Downloads",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Icon(
                            Icons.Default.FolderOpen,
                            contentDescription = "System Downloads",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Files",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = sniffColors.surfaceCard.copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                    shadowElevation = 1.dp
                ) {
                    Text(
                        text = "Downloads/MediaSniff",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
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
                                    text = "Paste video link (YouTube, IG, Vimeo, HLS)",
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

        // Queue & Saved Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Queue & Saved (${downloads.size})",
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

        if (downloads.isEmpty()) {
            Surface(
                color = sniffColors.surfaceCard.copy(alpha = 0.9f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.42f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "No downloads yet. Paste a link above, share a video to MediaSniff from another app, or browse in the Sniffer tab.",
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
                items(downloads, key = { it.id }) { task ->
                    DownloadCard(
                        task = task,
                        onCancel = { onCancelDownload(task.id) },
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
    onCancel: () -> Unit,
    onRetryWithYtDlp: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    val isActive = task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED
    val isFailed = task.status == DownloadStatus.FAILED
    val cardColor = when {
        isActive -> sniffColors.primarySoft.copy(alpha = 0.85f)
        isFailed -> sniffColors.errorContainer.copy(alpha = 0.35f)
        else -> sniffColors.surfaceCard.copy(alpha = 0.94f)
    }
    val cardBorder = when {
        isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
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
                    val needThumb = task.thumbnailUrl.isNullOrBlank() && !task.isAudioOnly
                    val needDur = task.durationSec <= 0L
                    if ((needThumb || needDur) && task.status == DownloadStatus.COMPLETED && !task.outputUri.isNullOrBlank()) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                val mmr = MediaMetadataRetriever()
                                mmr.setDataSource(context, Uri.parse(task.outputUri))
                                val bmp = if (needThumb) {
                                    mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                        ?: mmr.frameAtTime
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
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 82.dp, height = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF191B23))
                ) {
                    if (!task.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = task.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (localFrame != null) {
                        Image(
                            bitmap = localFrame.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = if (task.isAudioOnly) Icons.Default.AudioFile else Icons.Default.VideoFile,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(22.dp)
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
                                    text = "Completed$size$extSuffix",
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
                        IconButton(onClick = onCancel, modifier = Modifier.size(34.dp)) {
                            Icon(
                                Icons.Default.Cancel,
                                contentDescription = "Cancel",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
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
                            if (task.status == DownloadStatus.FAILED && task.canOfferYtDlpFallback) {
                                IconButton(onClick = onRetryWithYtDlp, modifier = Modifier.size(32.dp)) {
                                    Icon(
                                        Icons.Default.Build,
                                        contentDescription = "Retry with yt-dlp",
                                        tint = MaterialTheme.colorScheme.primary,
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
                }
            }

            if (isActive) {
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
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                } else {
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
                        text = "${task.progress.toInt()}%",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold,
                        color = sniffColors.onPrimarySoft
                    )
                    if (task.etaSeconds > 0) {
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
