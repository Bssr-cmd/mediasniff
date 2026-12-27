package net.mediasniff.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.mediasniff.android.core.AppSettings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTab(
    settings: AppSettings,
    blockedCount: Int,
    isUpdatingYtDlp: Boolean,
    onQualityChange: (String) -> Unit,
    onAudioFormatChange: (String) -> Unit,
    onCookiesToggle: (Boolean) -> Unit,
    onDirectHttpToggle: (Boolean) -> Unit,
    onInstagramYtDlpToggle: (Boolean) -> Unit,
    onAdBlockToggle: (Boolean) -> Unit,
    onSnifferToggle: (Boolean) -> Unit,
    onBackgroundPlayToggle: (Boolean) -> Unit,
    onUpdateYtDlp: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        // Default video quality
        SettingsCard(title = "Default Video Quality") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("2160" to "4K", "1080" to "1080p", "720" to "720p", "480" to "480p").forEach { (value, label) ->
                    FilterChip(
                        selected = settings.defaultQuality == value,
                        onClick = { onQualityChange(value) },
                        label = { Text(label) }
                    )
                }
            }
        }

        // Default audio format
        SettingsCard(title = "Default Audio Format") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("m4a", "mp3", "opus").forEach { fmt ->
                    FilterChip(
                        selected = settings.audioFormat == fmt,
                        onClick = { onAudioFormatChange(fmt) },
                        label = { Text(fmt.uppercase()) }
                    )
                }
            }
        }

        // Cookie & engine toggles
        SettingsCard(title = "Privacy & Download Engine") {
            ToggleRow(
                title = "Use WebView Session Cookies",
                subtitle = "Passes ephemeral cookies to yt-dlp for signed-in streams. Deleted immediately after each download.",
                checked = settings.useWebViewCookies,
                onCheckedChange = onCookiesToggle
            )
            ToggleRow(
                title = "Fast Direct HTTP Downloads",
                subtitle = "Uses OkHttp for plain MP4/MP3 links instead of spawning yt-dlp.",
                checked = settings.preferDirectHttp,
                onCheckedChange = onDirectHttpToggle
            )
            ToggleRow(
                title = "Use yt-dlp for Instagram",
                subtitle = "Allows yt-dlp extraction & muxing for Instagram links when on-device extraction is login-blocked.",
                checked = settings.useYtDlpForInstagram,
                onCheckedChange = onInstagramYtDlpToggle
            )
            ToggleRow(
                title = "Ad & Tracker Blocker (Brave Shields)",
                subtitle = "Blocks ad networks, YouTube ads, trackers, popups, and banners ($blockedCount blocked this session).",
                checked = settings.adBlockEnabled,
                onCheckedChange = onAdBlockToggle
            )
            ToggleRow(
                title = "Stream Sniffer Mode",
                subtitle = "Detects downloadable video/audio streams and shows the movable Sniff button. Turn off to browse as a normal browser.",
                checked = settings.snifferEnabled,
                onCheckedChange = onSnifferToggle
            )
            ToggleRow(
                title = "Background Media Playback",
                subtitle = "Keeps YouTube & web audio playing when switching apps or locking your screen.",
                checked = settings.backgroundPlayEnabled,
                onCheckedChange = onBackgroundPlayToggle
            )
        }

        // yt-dlp updater
        SettingsCard(title = "Embedded yt-dlp Engine") {
            Text(
                text = "Current version: ${settings.ytDlpVersion}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onUpdateYtDlp,
                enabled = !isUpdatingYtDlp,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isUpdatingYtDlp) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.Default.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(if (isUpdatingYtDlp) "Updating yt-dlp..." else "Update yt-dlp (Stable)")
            }
        }

        SettingsCard(title = "Save Location") {
            Text(
                text = "Downloads/MediaSniff",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Files are saved directly via Android MediaStore so they appear in your Files app and Gallery.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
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
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
