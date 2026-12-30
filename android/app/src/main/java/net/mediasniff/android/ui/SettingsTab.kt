package net.mediasniff.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.mediasniff.android.BuildConfig
import net.mediasniff.android.core.AppSettings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTab(
    settings: AppSettings,
    blockedCount: Int,
    cacheUsageBytes: Long = 0L,
    isUpdatingYtDlp: Boolean,
    isCheckingAppUpdate: Boolean,
    onQualityChange: (String) -> Unit,
    onAudioFormatChange: (String) -> Unit,
    onCookiesToggle: (Boolean) -> Unit,
    onDirectHttpToggle: (Boolean) -> Unit,
    onInstagramYtDlpToggle: (Boolean) -> Unit,
    onAdBlockToggle: (Boolean) -> Unit,
    onSnifferToggle: (Boolean) -> Unit,
    onBackgroundPlayToggle: (Boolean) -> Unit,
    onMaxConcurrentChange: (Int) -> Unit = {},
    onWifiOnlyToggle: (Boolean) -> Unit = {},
    onClearCache: () -> Unit = {},
    onUpdateYtDlp: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onOpenChangelog: () -> Unit = {}
) {
    val sniffColors = MaterialTheme.sniffColors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold
        )

        // Default video quality
        SettingsCard(title = "Default Video Quality") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("2160" to "4K", "1080" to "1080p", "720" to "720p", "480" to "480p").forEach { (value, label) ->
                    val isSel = settings.defaultQuality == value
                    StitchFilterPill(
                        label = label,
                        selected = isSel,
                        icon = if (isSel) Icons.Default.Check else null,
                        onClick = { onQualityChange(value) }
                    )
                }
            }
        }

        // Default audio format
        SettingsCard(title = "Default Audio Format") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("m4a", "mp3", "opus").forEach { fmt ->
                    val isSel = settings.audioFormat == fmt
                    StitchFilterPill(
                        label = fmt.uppercase(),
                        selected = isSel,
                        icon = if (isSel) Icons.Default.Check else null,
                        onClick = { onAudioFormatChange(fmt) }
                    )
                }
            }
        }

        // Privacy & Download Engine toggles
        SettingsCard(title = "Privacy & Download Engine") {
            ToggleRow(
                title = "Use WebView Session Cookies",
                subtitle = "Passes ephemeral cookies for signed-in streams, then deletes them.",
                checked = settings.useWebViewCookies,
                onCheckedChange = onCookiesToggle
            )
            HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
            ToggleRow(
                title = "Fast Direct HTTP Downloads",
                subtitle = "Uses OkHttp for plain MP4/MP3 links instead of spawning yt-dlp.",
                checked = settings.preferDirectHttp,
                onCheckedChange = onDirectHttpToggle
            )
            HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
            ToggleRow(
                title = "Use yt-dlp for Instagram",
                subtitle = "Fallback extraction & muxing when on-device mode is login-blocked.",
                checked = settings.useYtDlpForInstagram,
                onCheckedChange = onInstagramYtDlpToggle
            )
            HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
            ToggleRow(
                title = "Ad & Tracker Blocker (Brave Shields)",
                subtitle = "Blocks ad networks, popups, and trackers ($blockedCount blocked).",
                checked = settings.adBlockEnabled,
                onCheckedChange = onAdBlockToggle
            )
            HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
            ToggleRow(
                title = "Stream Sniffer Mode",
                subtitle = "Detects media streams and shows the movable Sniff pill.",
                checked = settings.snifferEnabled,
                onCheckedChange = onSnifferToggle
            )
            HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
            ToggleRow(
                title = "Auto Background Playback",
                subtitle = "Off by default: use \u22ee \u2192 Play in Background per video instead of auto-playing every site.",
                checked = settings.backgroundPlayEnabled,
                onCheckedChange = onBackgroundPlayToggle
            )
            HorizontalDivider(color = sniffColors.outlineVariant.copy(alpha = 0.35f))
            ToggleRow(
                title = "Wi-Fi Only Downloads",
                subtitle = "Pauses new/queued downloads on mobile data and resumes automatically on Wi-Fi.",
                checked = settings.wifiOnlyDownloads,
                onCheckedChange = onWifiOnlyToggle
            )
        }

        // Concurrent Download Limit
        SettingsCard(title = "Simultaneous Downloads") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(1, 2, 3, 4).forEach { limit ->
                    val isSel = settings.maxConcurrentDownloads == limit
                    StitchFilterPill(
                        label = "$limit at once",
                        selected = isSel,
                        icon = if (isSel) Icons.Default.Check else null,
                        onClick = { onMaxConcurrentChange(limit) }
                    )
                }
            }
        }

        // Storage & Cache Cleanup Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = sniffColors.surfaceCard.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "WebView & Temp Cache",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${formatFileSize(cacheUsageBytes)} used (keeps saved files)",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(10.dp))
                FilledTonalButton(
                    onClick = onClearCache,
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = sniffColors.primarySoft,
                        contentColor = sniffColors.onPrimarySoft
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Clear",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Embedded yt-dlp Engine (Compact horizontal card)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = sniffColors.surfaceCard.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Embedded yt-dlp Engine",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Version: ${settings.ytDlpVersion}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(10.dp))
                FilledTonalButton(
                    onClick = onUpdateYtDlp,
                    enabled = !isUpdatingYtDlp,
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = sniffColors.primarySoft,
                        contentColor = sniffColors.onPrimarySoft
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    if (isUpdatingYtDlp) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = sniffColors.onPrimarySoft
                        )
                    } else {
                        Icon(Icons.Default.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (isUpdatingYtDlp) "Updating..." else "Update",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // App Version & GitHub Self-Updater Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = sniffColors.surfaceCard.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "MediaSniff App Updates",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Installed: v${BuildConfig.VERSION_NAME} • GitHub Releases",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onOpenChangelog,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Text(
                            text = "Notes",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    FilledTonalButton(
                        onClick = onCheckAppUpdate,
                        enabled = !isCheckingAppUpdate,
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = sniffColors.primarySoft,
                            contentColor = sniffColors.onPrimarySoft
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        if (isCheckingAppUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = sniffColors.onPrimarySoft
                            )
                        } else {
                            Icon(Icons.Default.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (isCheckingAppUpdate) "Checking..." else "Check",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Save Location Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = sniffColors.surfaceCard.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(sniffColors.primarySoft)
                ) {
                    Icon(
                        imageVector = Icons.Default.Folder,
                        contentDescription = null,
                        tint = sniffColors.onPrimarySoft,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Save Location",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Downloads/MediaSniff",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    val sniffColors = MaterialTheme.sniffColors
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = sniffColors.surfaceCard.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, sniffColors.outlineVariant.copy(alpha = 0.45f)),
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
