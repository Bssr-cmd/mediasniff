package net.mediasniff.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import net.mediasniff.android.core.DetectedPlaylist
import net.mediasniff.android.core.PlaylistVideoItem

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlaylistBatchSheet(
    playlist: DetectedPlaylist,
    defaultQuality: String,
    defaultAudioFormat: String,
    onDismiss: () -> Unit,
    onQueueBatch: (
        selectedVideos: List<PlaylistVideoItem>,
        qualityHeight: Int,
        isAudioOnly: Boolean,
        audioExt: String,
        embedMkv: Boolean,
        useYtDlp: Boolean
    ) -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val selectedIds = remember(playlist.playlistId) {
        mutableStateListOf<String>().apply {
            addAll(playlist.videos.map { it.videoId })
        }
    }
    var filterQuery by remember(playlist.playlistId) { mutableStateOf("") }
    var isAudioOnly by remember(playlist.playlistId) { mutableStateOf(false) }
    var selectedQualityHeight by remember(playlist.playlistId) {
        mutableIntStateOf(defaultQuality.toIntOrNull()?.coerceIn(360, 2160) ?: 1080)
    }
    var selectedAudioExt by remember(playlist.playlistId) {
        mutableStateOf(if (defaultAudioFormat in setOf("m4a", "mp3", "opus")) defaultAudioFormat else "m4a")
    }
    var embedMkv by remember(playlist.playlistId) { mutableStateOf(false) }
    var useYtDlp by remember(playlist.playlistId) { mutableStateOf(false) }

    val filteredVideos = remember(playlist.videos, filterQuery) {
        val q = filterQuery.trim().lowercase()
        if (q.isBlank()) playlist.videos
        else playlist.videos.filter {
            it.title.lowercase().contains(q) || (it.channel?.lowercase()?.contains(q) == true)
        }
    }
    val selectedVideos = remember(playlist.videos, selectedIds.toList()) {
        val set = selectedIds.toSet()
        playlist.videos.filter { it.videoId in set }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sniffColors.surfaceCard
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(sniffColors.primarySoft)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlaylistAddCheck,
                        contentDescription = null,
                        tint = sniffColors.onPrimarySoft,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = playlist.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            if (!playlist.author.isNullOrBlank()) append("${playlist.author} • ")
                            append("${selectedIds.size} of ${playlist.videos.size} selected")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }

            // Filter + Quick Selection Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = sniffColors.surfaceContainerLow,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .weight(1f)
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
                            if (filterQuery.isEmpty()) {
                                Text(
                                    text = "Filter playlist videos...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                            BasicTextField(
                                value = filterQuery,
                                onValueChange = { filterQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (filterQuery.isNotEmpty()) {
                            IconButton(onClick = { filterQuery = "" }, modifier = Modifier.size(22.dp)) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear", modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
                Text(
                    text = "All",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val toAdd = filteredVideos.map { it.videoId }.filterNot { it in selectedIds }
                            selectedIds.addAll(toAdd)
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
                Text(
                    text = "None",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val toRemove = filteredVideos.map { it.videoId }.toSet()
                            selectedIds.removeAll { it in toRemove }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }

            // Video List
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = sniffColors.surfaceContainerLow,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 4.dp)
                ) {
                    items(filteredVideos, key = { it.videoId }) { item ->
                        val checked = item.videoId in selectedIds
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (checked) selectedIds.remove(item.videoId) else selectedIds.add(item.videoId)
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { nowChecked ->
                                    if (nowChecked) {
                                        if (item.videoId !in selectedIds) selectedIds.add(item.videoId)
                                    } else {
                                        selectedIds.remove(item.videoId)
                                    }
                                },
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .size(width = 76.dp, height = 44.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF191B23))
                            ) {
                                if (!item.thumbnailUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = item.thumbnailUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                if (item.durationSec > 0L) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(2.dp)
                                            .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = formatDuration(item.durationSec),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "${item.index}. ${item.title}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!item.channel.isNullOrBlank()) {
                                    Text(
                                        text = item.channel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.25f))
                    }
                }
            }

            // Batch Format & Engine Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = sniffColors.surfaceContainerLow,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Batch Format",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(2160 to "4K", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p").forEach { (h, label) ->
                            val sel = !isAudioOnly && selectedQualityHeight == h
                            StitchFilterPill(
                                label = label,
                                selected = sel,
                                icon = if (sel) Icons.Default.Check else null,
                                onClick = {
                                    isAudioOnly = false
                                    selectedQualityHeight = h
                                }
                            )
                        }
                        listOf("m4a" to "Audio (M4A)", "mp3" to "Audio (MP3)").forEach { (ext, label) ->
                            val sel = isAudioOnly && selectedAudioExt == ext
                            StitchFilterPill(
                                label = label,
                                selected = sel,
                                icon = if (sel) Icons.Default.Check else null,
                                onClick = {
                                    isAudioOnly = true
                                    selectedAudioExt = ext
                                }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!isAudioOnly) {
                                Text(
                                    text = "MKV",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Switch(checked = embedMkv, onCheckedChange = { embedMkv = it })
                                Spacer(Modifier.width(6.dp))
                            }
                            StitchFilterPill(
                                label = if (useYtDlp) "Engine: yt-dlp" else "Engine: On-Device",
                                selected = useYtDlp,
                                icon = Icons.Default.Build,
                                onClick = { useYtDlp = !useYtDlp }
                            )
                        }
                    }
                }
            }

            Button(
                onClick = {
                    onQueueBatch(
                        selectedVideos,
                        selectedQualityHeight,
                        isAudioOnly,
                        selectedAudioExt,
                        embedMkv && !isAudioOnly,
                        useYtDlp
                    )
                },
                enabled = selectedVideos.isNotEmpty(),
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isAudioOnly) {
                        "Queue ${selectedVideos.size} Audio (${selectedAudioExt.uppercase()})"
                    } else {
                        "Queue ${selectedVideos.size} Videos (${selectedQualityHeight}p${if (embedMkv) " MKV" else ""})"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
