package net.mediasniff.android.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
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
    onDownload: (
        FormatOption,
        String,
        DownloadActionMode,
        List<AudioOption>,
        List<SubtitleOption>,
        Boolean
    ) -> Unit,
    onDownloadSubtitle: (SubtitleOption, String) -> Unit,
    onRefreshFormats: () -> Unit,
    onCopyUrl: () -> Unit,
    onOpenPlaylist: ((String) -> Unit)? = null
) {
    val sniffColors = MaterialTheme.sniffColors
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
    var selectedAudioIds by remember(stream.id, audioChoices) {
        val def = audioChoices.firstOrNull { it.isDefault } ?: audioChoices.firstOrNull()
        mutableStateOf(if (def != null) setOf(def.id) else emptySet())
    }
    var muteSelected by remember(stream.id) { mutableStateOf(false) }
    var selectedSubIds by remember(stream.id, stream.subtitles) {
        mutableStateOf(emptySet<String>())
    }
    var embedMkvChecked by remember(stream.id) { mutableStateOf(false) }

    val selectedAudios = remember(muteSelected, selectedAudioIds, audioChoices) {
        when {
            muteSelected -> listOf(AudioOption("no_audio", "No Audio", "__NONE__"))
            else -> audioChoices.filter { it.id in selectedAudioIds }.ifEmpty {
                listOfNotNull(audioChoices.firstOrNull { it.isDefault } ?: audioChoices.firstOrNull())
            }
        }
    }
    val selectedSubs = remember(selectedSubIds, stream.subtitles) {
        stream.subtitles.filter { it.id in selectedSubIds }
    }
    val willProduceMkv = !selectedFormat.isAudioOnly && (
        embedMkvChecked ||
            selectedAudios.size > 1 ||
            selectedFormat.ext.equals("mkv", ignoreCase = true)
        )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sniffColors.surfaceCard
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header with thumbnail + title + badges + dismiss button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                val sheetCtx = LocalContext.current
                val sheetThumbUrl = remember(stream.thumbnailUrl, stream.url, stream.pageUrl) {
                    resolveMediaThumbUrl(stream.thumbnailUrl, stream.url, stream.pageUrl)
                }
                val sheetThumbReq = remember(sheetThumbUrl, stream.pageUrl, stream.headers) {
                    sheetThumbUrl?.let { buildMediaThumbRequest(sheetCtx, it, stream.pageUrl, stream.headers) }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 104.dp, height = 62.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF191B23))
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(28.dp)
                    )
                    if (sheetThumbReq != null) {
                        AsyncImage(
                            model = sheetThumbReq,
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
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stream.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Close",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    Text(
                        text = stream.uploader ?: stream.pageUrl ?: stream.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(shape = CircleShape, color = sniffColors.primarySoft) {
                            Text(
                                text = stream.type.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = sniffColors.onPrimarySoft,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        stream.qualityLabel?.takeIf { it.isNotBlank() }?.let { q ->
                            Surface(shape = CircleShape, color = sniffColors.secondaryContainer) {
                                Text(
                                    text = q,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = sniffColors.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                        val playlistSourceUrl = stream.pageUrl ?: stream.url
                        if (onOpenPlaylist != null && StreamFilters.extractYouTubePlaylistId(playlistSourceUrl) != null) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { onOpenPlaylist(playlistSourceUrl) }
                            ) {
                                Text(
                                    text = "Batch Playlist",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (stream.isDrm) {
                Surface(
                    color = sniffColors.errorContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = sniffColors.onErrorContainer, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "This stream appears to be DRM-protected and cannot be downloaded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = sniffColors.onErrorContainer
                        )
                    }
                }
            }

            // Sleek Filename Editor
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Filename",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp)
                    ) {
                        BasicTextField(
                            value = editableTitle,
                            onValueChange = { editableTitle = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.weight(1f)
                        )
                        if (editableTitle.isNotEmpty()) {
                            IconButton(
                                onClick = { editableTitle = "" },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear", modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
            }

            // Quality / Format Selection Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = sniffColors.surfaceContainerLow,
                border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(12.dp)
                ) {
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
                            enabled = !isFetching,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.6f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = sniffColors.surfaceCard,
                                contentColor = MaterialTheme.colorScheme.primary
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            if (isFetching) {
                                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(if (isFetching) "Probing..." else "Probe Exact", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        availableFormats.forEach { fmt ->
                            val sizeLabel = if (fmt.estimatedBytes > 0) " • ${formatFileSize(fmt.estimatedBytes)}" else ""
                            StitchFilterPill(
                                label = "${fmt.label}$sizeLabel",
                                selected = selectedFormat.id == fmt.id,
                                icon = if (selectedFormat.id == fmt.id) Icons.Default.Check else null,
                                onClick = { selectedFormat = fmt }
                            )
                        }
                    }
                }
            }

            // Audio Track Multi-Select Card (with All / None toggles like extension)
            if (audioChoices.isNotEmpty() && !selectedFormat.isAudioOnly) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = sniffColors.surfaceContainerLow,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (selectedAudios.size > 1) {
                                    "Audio Tracks (${selectedAudios.size} → .mkv)"
                                } else {
                                    "Audio Tracks (${audioChoices.size})"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (audioChoices.size > 1) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = {
                                            muteSelected = false
                                            selectedAudioIds = audioChoices.mapTo(mutableSetOf()) { it.id }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(26.dp)
                                    ) {
                                        Text("All", style = MaterialTheme.typography.labelSmall)
                                    }
                                    TextButton(
                                        onClick = {
                                            muteSelected = false
                                            val fallback = audioChoices.firstOrNull { it.isDefault } ?: audioChoices.firstOrNull()
                                            selectedAudioIds = if (fallback != null) setOf(fallback.id) else emptySet()
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(26.dp)
                                    ) {
                                        Text("Reset", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            audioChoices.forEach { audio ->
                                val isSel = !muteSelected && audio.id in selectedAudioIds
                                StitchFilterPill(
                                    label = audio.label,
                                    selected = isSel,
                                    icon = if (isSel) Icons.Default.Check else Icons.Default.AudioFile,
                                    onClick = {
                                        muteSelected = false
                                        selectedAudioIds = if (isSel && selectedAudioIds.size > 1) {
                                            selectedAudioIds - audio.id
                                        } else if (isSel) {
                                            selectedAudioIds
                                        } else {
                                            selectedAudioIds + audio.id
                                        }
                                    }
                                )
                            }
                            StitchFilterPill(
                                label = "No Audio (Mute)",
                                selected = muteSelected,
                                icon = if (muteSelected) Icons.Default.Check else null,
                                onClick = { muteSelected = !muteSelected }
                            )
                        }
                    }
                }
            }

            // Captions / Subtitles Multi-Select + MKV Embedding Card
            if (stream.subtitles.isNotEmpty() && !selectedFormat.isAudioOnly) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = sniffColors.surfaceContainerLow,
                    border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Captions (${stream.subtitles.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = {
                                        selectedSubIds = stream.subtitles.mapTo(mutableSetOf()) { it.id }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(26.dp)
                                ) {
                                    Text("All", style = MaterialTheme.typography.labelSmall)
                                }
                                TextButton(
                                    onClick = { selectedSubIds = emptySet() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(26.dp)
                                ) {
                                    Text("None", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            stream.subtitles.forEach { sub ->
                                val isSel = sub.id in selectedSubIds
                                StitchFilterPill(
                                    label = "${sub.label} (.${sub.ext})",
                                    selected = isSel,
                                    icon = if (isSel) Icons.Default.Check else Icons.Default.Subtitles,
                                    onClick = {
                                        selectedSubIds = if (isSel) selectedSubIds - sub.id else selectedSubIds + sub.id
                                    }
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        embedMkvChecked = !embedMkvChecked
                                        if (embedMkvChecked && selectedSubIds.isEmpty()) {
                                            stream.subtitles.firstOrNull()?.let { selectedSubIds = setOf(it.id) }
                                        }
                                    }
                            ) {
                                Checkbox(
                                    checked = embedMkvChecked,
                                    onCheckedChange = { checked ->
                                        embedMkvChecked = checked
                                        if (checked && selectedSubIds.isEmpty()) {
                                            stream.subtitles.firstOrNull()?.let { selectedSubIds = setOf(it.id) }
                                        }
                                    }
                                )
                                Text(
                                    text = "Embed checked captions into single .mkv",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (selectedSubs.isNotEmpty() && !embedMkvChecked) {
                                OutlinedButton(
                                    onClick = {
                                        selectedSubs.forEach { sub -> onDownloadSubtitle(sub, editableTitle) }
                                    },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("Save .${selectedSubs.first().ext}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            } else if (!selectedFormat.isAudioOnly) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(sniffColors.surfaceContainerLow)
                        .clickable { embedMkvChecked = !embedMkvChecked }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Checkbox(
                        checked = willProduceMkv,
                        onCheckedChange = { embedMkvChecked = it }
                    )
                    Text(
                        text = if (selectedAudios.size > 1) {
                            "Matroska (.mkv) required for ${selectedAudios.size} audio tracks"
                        } else if (selectedFormat.ext.equals("mkv", ignoreCase = true)) {
                            "Mux to Matroska (.mkv) for 2K/4K VP9/AV1 compatibility"
                        } else {
                            "Mux as Matroska (.mkv) container"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Primary Download Pill + Secondary Action Row (Download / Mux / Audio / yt-dlp / Copy)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onDownload(
                            selectedFormat,
                            editableTitle,
                            DownloadActionMode.SMART,
                            selectedAudios,
                            if (embedMkvChecked) selectedSubs else emptyList(),
                            willProduceMkv
                        )
                    },
                    enabled = !stream.isDrm,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            selectedFormat.isAudioOnly -> "Download Audio"
                            willProduceMkv -> "Download ${selectedFormat.label} (.mkv)"
                            else -> "Download ${selectedFormat.label}"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onDownload(
                                selectedFormat,
                                editableTitle,
                                DownloadActionMode.MUX,
                                selectedAudios,
                                if (embedMkvChecked) selectedSubs else emptyList(),
                                willProduceMkv
                            )
                        },
                        enabled = !stream.isDrm,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = sniffColors.surfaceCard,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).height(40.dp)
                    ) {
                        Icon(Icons.Default.Merge, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Mux", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = {
                            onDownload(
                                selectedFormat,
                                editableTitle,
                                DownloadActionMode.AUDIO,
                                selectedAudios,
                                emptyList(),
                                false
                            )
                        },
                        enabled = !stream.isDrm,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = sniffColors.surfaceCard,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).height(40.dp)
                    ) {
                        Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Audio", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = {
                            onDownload(
                                selectedFormat,
                                editableTitle,
                                DownloadActionMode.YTDLP,
                                selectedAudios,
                                selectedSubs,
                                willProduceMkv
                            )
                        },
                        enabled = !stream.isDrm,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = sniffColors.surfaceCard,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).height(40.dp)
                    ) {
                        Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("yt-dlp", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onCopyUrl,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = sniffColors.surfaceCard,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(15.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun StitchFilterPill(
    label: String,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    Surface(
        shape = CircleShape,
        color = if (selected) sniffColors.primarySoft else sniffColors.surfaceCard,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else sniffColors.outlineVariant
        ),
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) sniffColors.onPrimarySoft else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(java.util.Locale.US, "%.2f GB", gb)
}

internal fun formatDuration(seconds: Long): String {
    if (seconds <= 0L) return "0:00"
    val hrs = seconds / 3600L
    val mins = (seconds % 3600L) / 60L
    val secs = seconds % 60L
    return if (hrs > 0L) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(java.util.Locale.US, "%d:%02d", mins, secs)
    }
}
