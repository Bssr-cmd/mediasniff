package net.mediasniff.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import net.mediasniff.android.core.AppSettings
import net.mediasniff.android.core.AppThemeMode

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "mediasniff_prefs")

class AppPreferences(private val context: Context) {
    private object Keys {
        val DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        val AUDIO_FORMAT = stringPreferencesKey("audio_format")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val USE_COOKIES = booleanPreferencesKey("use_webview_cookies")
        val PREFER_DIRECT_HTTP = booleanPreferencesKey("prefer_direct_http")
        val DESKTOP_USER_AGENT = booleanPreferencesKey("desktop_user_agent")
        val USE_YTDLP_FOR_INSTAGRAM = booleanPreferencesKey("use_ytdlp_for_instagram")
        val AD_BLOCK_ENABLED = booleanPreferencesKey("ad_block_enabled")
        val SNIFFER_ENABLED = booleanPreferencesKey("sniffer_enabled")
        val BACKGROUND_PLAY_ENABLED = booleanPreferencesKey("auto_background_play")
        val MAX_CONCURRENT_DOWNLOADS = intPreferencesKey("max_concurrent_downloads")
        val WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
        val CUSTOM_DOWNLOAD_TREE_URI = stringPreferencesKey("custom_download_tree_uri")
        val CUSTOM_DOWNLOAD_FOLDER_LABEL = stringPreferencesKey("custom_download_folder_label")
        val YTDLP_VERSION = stringPreferencesKey("ytdlp_version")
        val SKIPPED_UPDATE_TAG = stringPreferencesKey("skipped_update_tag")
        val LAST_UPDATE_CHECK_MS = longPreferencesKey("last_update_check_ms")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            defaultQuality = prefs[Keys.DEFAULT_QUALITY] ?: "1080",
            audioFormat = prefs[Keys.AUDIO_FORMAT] ?: "m4a",
            themeMode = prefs[Keys.THEME_MODE]?.let { raw ->
                AppThemeMode.entries.firstOrNull { it.name == raw }
            } ?: AppThemeMode.SYSTEM,
            useWebViewCookies = prefs[Keys.USE_COOKIES] ?: true,
            preferDirectHttp = prefs[Keys.PREFER_DIRECT_HTTP] ?: true,
            desktopUserAgent = prefs[Keys.DESKTOP_USER_AGENT] ?: false,
            useYtDlpForInstagram = prefs[Keys.USE_YTDLP_FOR_INSTAGRAM] ?: true,
            adBlockEnabled = prefs[Keys.AD_BLOCK_ENABLED] ?: true,
            snifferEnabled = prefs[Keys.SNIFFER_ENABLED] ?: true,
            backgroundPlayEnabled = prefs[Keys.BACKGROUND_PLAY_ENABLED] ?: false,
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: 2).coerceIn(1, 5),
            wifiOnlyDownloads = prefs[Keys.WIFI_ONLY_DOWNLOADS] ?: false,
            customDownloadTreeUri = prefs[Keys.CUSTOM_DOWNLOAD_TREE_URI]?.takeIf { it.isNotBlank() },
            customDownloadFolderLabel = prefs[Keys.CUSTOM_DOWNLOAD_FOLDER_LABEL]?.takeIf { it.isNotBlank() },
            ytDlpVersion = prefs[Keys.YTDLP_VERSION] ?: "bundled"
        )
    }

    suspend fun setDefaultQuality(quality: String) {
        context.dataStore.edit { it[Keys.DEFAULT_QUALITY] = quality }
    }

    suspend fun setAudioFormat(format: String) {
        context.dataStore.edit { it[Keys.AUDIO_FORMAT] = format }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setUseWebViewCookies(enabled: Boolean) {
        context.dataStore.edit { it[Keys.USE_COOKIES] = enabled }
    }

    suspend fun setPreferDirectHttp(enabled: Boolean) {
        context.dataStore.edit { it[Keys.PREFER_DIRECT_HTTP] = enabled }
    }

    suspend fun setDesktopUserAgent(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DESKTOP_USER_AGENT] = enabled }
    }

    suspend fun setUseYtDlpForInstagram(enabled: Boolean) {
        context.dataStore.edit { it[Keys.USE_YTDLP_FOR_INSTAGRAM] = enabled }
    }

    suspend fun setAdBlockEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AD_BLOCK_ENABLED] = enabled }
    }

    suspend fun setSnifferEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SNIFFER_ENABLED] = enabled }
    }

    suspend fun setBackgroundPlayEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.BACKGROUND_PLAY_ENABLED] = enabled }
    }

    suspend fun setMaxConcurrentDownloads(limit: Int) {
        context.dataStore.edit { it[Keys.MAX_CONCURRENT_DOWNLOADS] = limit.coerceIn(1, 5) }
    }

    suspend fun setWifiOnlyDownloads(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WIFI_ONLY_DOWNLOADS] = enabled }
    }

    suspend fun setCustomDownloadLocation(treeUri: String?, folderLabel: String?) {
        context.dataStore.edit {
            if (treeUri.isNullOrBlank()) {
                it.remove(Keys.CUSTOM_DOWNLOAD_TREE_URI)
                it.remove(Keys.CUSTOM_DOWNLOAD_FOLDER_LABEL)
            } else {
                it[Keys.CUSTOM_DOWNLOAD_TREE_URI] = treeUri
                it[Keys.CUSTOM_DOWNLOAD_FOLDER_LABEL] = folderLabel.orEmpty().ifBlank { "Custom Folder" }
            }
        }
    }

    suspend fun setYtDlpVersion(version: String) {
        context.dataStore.edit { it[Keys.YTDLP_VERSION] = version }
    }

    suspend fun getSkippedUpdateTag(): String =
        context.dataStore.data.map { it[Keys.SKIPPED_UPDATE_TAG] ?: "" }.first()

    suspend fun setSkippedUpdateTag(tag: String) {
        context.dataStore.edit { it[Keys.SKIPPED_UPDATE_TAG] = tag }
    }

    suspend fun getLastUpdateCheckMs(): Long =
        context.dataStore.data.map { it[Keys.LAST_UPDATE_CHECK_MS] ?: 0L }.first()

    suspend fun setLastUpdateCheckMs(ms: Long) {
        context.dataStore.edit { it[Keys.LAST_UPDATE_CHECK_MS] = ms }
    }
}
