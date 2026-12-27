package net.mediasniff.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import net.mediasniff.android.core.AudioOption
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.core.SubtitleOption

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StreamSheet(
    stream: DetectedStream,
    tabStreams: List<DetectedStream> = emptyList(),
    defaultQuality: String,
    isFetching: Boolean,
    onDismiss: () -> Unit,
    onDownload: (FormatOption, String, DownloadActionMode, AudioOption?) -> Unit,
    onDownloadSubtitle: (SubtitleOption, String) -> Unit,
    onRefreshFormats: () -> Unit,
    onCopyUrl: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editableTitle by remember(stream.id, stream.title) { mutableStateOf(stream.title) }

    val availableFormats = remember(stream.formats) {
        stream.formats.ifEmpty {
            listOf(FormatOption("best", "Best Available (MP4)", "bestvideo+bestaudio/best"))
        }
    }

    val initialFormat = remember(stream.id, availableFormats, defaultQuality) {
        val targetH = defaultQuality.toIntOrNull() ?: 1080
        availableFormats
            .filterNot { it.isAudioOnly }
            .sortedBy { kotlin.math.abs(it.height - targetH) }
            .firstOrNull()
            ?: availableFormats.first()
    }
    val audioChoices = remember(stream.id, stream.audioRenditions, stream.directAudioUrls, stream.audioUrl, tabStreams) {
        buildList {
            addAll(stream.audioRenditions)
            if (isEmpty() && stream.directAudioUrls.isNotEmpty()) {
                stream.directAudioUrls.forEach { (k, u) ->
                    val label = when {
                        k.equals("mp4", ignoreCase = true) -> "AAC / M4A Audio"
                        k.equals("webm", ignoreCase = true) -> "Opus / WebM Audio"
                        else -> "Audio ($k)"
                    }
                    add(AudioOption("direct_aud_$k", label, u))
                }
            }
            if (isEmpty() && !stream.audioUrl.isNullOrBlank() && stream.audioUrl != stream.url) {
                add(AudioOption("default_aud", "Detected Audio Track", stream.audioUrl))
            }
            // Include any separate audio / companion streams detected on the same page
            val selfBase = StreamFilters.getBaseUrl(stream.url)
            tabStreams.forEach { other ->
                if (other.id == stream.id || other.type == StreamType.YOUTUBE || other.type == StreamType.INSTAGRAM || other.isDrm) return@forEach
                val candUrl = other.audioUrl ?: other.url
                if (StreamFilters.getBaseUrl(candUrl) == selfBase) return@forEach
                val isOtherAudio = other.formats.all { it.isAudioOnly } ||
                    other.audioUrl != null ||
                    Regex("""\.(m4a|mp3|aac|opus|ogg|wav|flac)(\?|#|$)|mime=audio|/audio|_audio""", RegexOption.IGNORE_CASE).containsMatchIn(candUrl)
                if (isOtherAudio) {
                    add(
                        AudioOption(
                            id = "page_aud_${other.id}",
                            label = "Page Audio: ${other.title}".take(38),
                            url = candUrl,
                            isDash = ".m3u8" in candUrl.lowercase() || ".mpd" in candUrl.lowercase()
                        )
                    )
                }
            }
        }.distinctBy { "${it.id}|${it.url}|${it.language.orEmpty()}" }
    }

    var selectedFormat by remember(stream.id, availableFormats) { mutableStateOf(initialFormat) }
    var selectedAudio by remember(stream.id, audioChoices) {
        mutableStateOf(audioChoices.firstOrNull())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header with thumbnail + type badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 104.dp, height = 60.dp)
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
                            imageVector = Icons.Default.VideoFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = stream.type.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        stream.qualityLabel?.takeIf { it.isNotBlank() }?.let { q ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = q,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stream.uploader ?: stream.pageUrl ?: stream.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (stream.durationSec > 0) {
                        Text(
                            text = formatDuration(stream.durationSec),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (stream.isDrm) {
                Surface(
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "This stream appears to be DRM-protected and cannot be downloaded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            // Inline filename editor
            OutlinedTextField(
                value = editableTitle,
                onValueChange = { editableTitle = it },
                label = { Text("Filename") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Format picker
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Quality / Format",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedButton(
                    onClick = onRefreshFormats,
                    enabled = !isFetching
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isFetching) "Fetching..." else "Probe Exact")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                availableFormats.forEach { fmt ->
                    val sizeLabel = if (fmt.estimatedBytes > 0) " • ${formatFileSize(fmt.estimatedBytes)}" else ""
                    FilterChip(
                        selected = selectedFormat.id == fmt.id,
                        onClick = { selectedFormat = fmt },
                        label = {
                            Text(
                                text = "${fmt.label}$sizeLabel",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (fmt.isAudioOnly) Icons.Default.AudioFile else Icons.Default.VideoFile,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
            }

            // Audio track picker whenever any external/selectable audio stream is present
            if (audioChoices.isNotEmpty() && !selectedFormat.isAudioOnly) {
                Text(
                    text = "Audio Track",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    audioChoices.forEach { audio ->
                        FilterChip(
                            selected = selectedAudio?.id == audio.id,
                            onClick = { selectedAudio = audio },
                            label = { Text(audio.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = {
                                Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    FilterChip(
                        selected = selectedAudio?.url == "__NONE__",
                        onClick = { selectedAudio = AudioOption("no_audio", "No Audio", "__NONE__") },
                        label = { Text("No Audio (Mute)") }
                    )
                }
            }

            // Subtitles if present
            if (stream.subtitles.isNotEmpty()) {
                Text(
                    text = "Subtitles",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    stream.subtitles.forEach { sub ->
                        OutlinedButton(onClick = { onDownloadSubtitle(sub, editableTitle) }) {
                            Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("${sub.label} (.${sub.ext})")
                        }
                    }
                }
            }

            // Primary action: Download (On-Device primary + yt-dlp fallback)
            Button(
                onClick = { onDownload(selectedFormat, editableTitle, DownloadActionMode.SMART, selectedAudio) },
                enabled = !stream.isDrm,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (selectedFormat.isAudioOnly) "Download Audio" else "Download (On-Device + Fallback)")
            }

            // Desktop-parity secondary actions: Mux (On-Device), yt-dlp, Copy URL
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onDownload(selectedFormat, editableTitle, DownloadActionMode.MUX, selectedAudio) },
                    enabled = !stream.isDrm,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Merge, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Mux", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onDownload(selectedFormat, editableTitle, DownloadActionMode.YTDLP, selectedAudio) },
                    enabled = !stream.isDrm,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("yt-dlp", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onCopyUrl,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy", maxLines = 1)
                }
            }
        }
    }
}

fun formatDuration(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
