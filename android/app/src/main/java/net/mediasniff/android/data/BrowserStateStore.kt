package net.mediasniff.android.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class SavedBrowserTab(
    val id: String,
    val title: String,
    val url: String,
    val isStartPage: Boolean
)

data class RecentLinkItem(
    val url: String,
    val title: String,
    val visitedAt: Long
)

data class SavedShortcutItem(
    val id: String,
    val name: String,
    val url: String,
    val subtitle: String,
    val brandKey: String = "",
    val colorArgb: Long = 0L
)

/**
 * Synchronous SharedPreferences store for browser session persistence:
 * - Preserves open tabs + active tab ID across app restarts (zero startup flicker)
 * - Stores last 4 visited URLs for display on the Start Page
 * - Persists user-editable Quick Shortcuts
 */
class BrowserStateStore(context: Context) {
    private val prefs = context.getSharedPreferences("mediasniff_browser_state", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_TABS_JSON = "saved_tabs_json"
        private const val KEY_ACTIVE_TAB_ID = "active_tab_id"
        private const val KEY_RECENT_LINKS_JSON = "recent_links_json"
        private const val KEY_SHORTCUTS_JSON = "quick_shortcuts_json"
        private const val MAX_RECENT_LINKS = 4

        fun defaultShortcuts(): List<SavedShortcutItem> = listOf(
            SavedShortcutItem("yt", "YouTube", "https://m.youtube.com", "Videos & Music", "youtube", 0xFFDC2626),
            SavedShortcutItem("ig", "Instagram", "https://www.instagram.com", "Reels & Posts", "instagram", 0xFF712AE2),
            SavedShortcutItem("vimeo", "Vimeo", "https://vimeo.com", "HD & Adaptive", "vimeo", 0xFF1AB7EA),
            SavedShortcutItem("x", "X / Twitter", "https://x.com", "Clips & Media", "x", 0xFF14171A),
            SavedShortcutItem("fb", "Facebook", "https://m.facebook.com", "Watch & Reels", "facebook", 0xFF1877F2),
            SavedShortcutItem("reddit", "Reddit", "https://www.reddit.com", "DASH & GIFs", "reddit", 0xFFFF4500),
            SavedShortcutItem("dm", "Dailymotion", "https://www.dailymotion.com", "Web Videos", "dailymotion", 0xFF0066DC),
            SavedShortcutItem("sc", "SoundCloud", "https://m.soundcloud.com", "Audio & Tracks", "soundcloud", 0xFFFF5500)
        )
    }

    fun loadTabs(): Pair<List<SavedBrowserTab>, String> {
        val raw = prefs.getString(KEY_TABS_JSON, null).orEmpty()
        val activeId = prefs.getString(KEY_ACTIVE_TAB_ID, "").orEmpty()
        if (raw.isBlank()) return emptyList<SavedBrowserTab>() to activeId
        val list = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val url = obj.optString("url")
                    val isStart = obj.optBoolean("isStartPage", url.isBlank())
                    val title = obj.optString("title").ifBlank { if (isStart) "New Tab" else url }
                    add(SavedBrowserTab(id = id, title = title, url = url, isStartPage = isStart))
                }
            }
        }.getOrDefault(emptyList())
        return list to activeId
    }

    fun saveTabs(tabs: List<SavedBrowserTab>, activeTabId: String) {
        val arr = JSONArray()
        for (t in tabs) {
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("url", t.url)
                    put("isStartPage", t.isStartPage)
                }
            )
        }
        prefs.edit()
            .putString(KEY_TABS_JSON, arr.toString())
            .putString(KEY_ACTIVE_TAB_ID, activeTabId)
            .apply()
    }

    fun loadRecentLinks(): List<RecentLinkItem> {
        val raw = prefs.getString(KEY_RECENT_LINKS_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = obj.optString("url").takeIf { it.startsWith("http", ignoreCase = true) } ?: continue
                    val t = obj.optString("title").ifBlank { u }
                    val at = obj.optLong("visitedAt", 0L)
                    add(RecentLinkItem(url = u, title = t, visitedAt = at))
                }
            }
        }.getOrDefault(emptyList()).take(MAX_RECENT_LINKS)
    }

    fun recordRecentLink(url: String, title: String): List<RecentLinkItem> {
        val cleanUrl = url.trim()
        val lower = cleanUrl.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return loadRecentLinks()
        }
        if ("google.com/search?" in lower || cleanUrl.startsWith("about:", ignoreCase = true)) {
            return loadRecentLinks()
        }
        val cleanTitle = title.trim().takeIf {
            it.isNotBlank() && !it.equals("Loading...", ignoreCase = true) && !it.startsWith("http", ignoreCase = true)
        } ?: cleanUrl

        val current = loadRecentLinks()
        val updated = (listOf(RecentLinkItem(cleanUrl, cleanTitle, System.currentTimeMillis())) +
            current.filterNot { it.url == cleanUrl })
            .take(MAX_RECENT_LINKS)
        saveRecentLinks(updated)
        return updated
    }

    fun clearRecentLinks(): List<RecentLinkItem> {
        prefs.edit().remove(KEY_RECENT_LINKS_JSON).apply()
        return emptyList()
    }

    fun loadShortcuts(): List<SavedShortcutItem> {
        if (!prefs.contains(KEY_SHORTCUTS_JSON)) {
            return defaultShortcuts()
        }
        val raw = prefs.getString(KEY_SHORTCUTS_JSON, null).orEmpty()
        if (raw.isBlank()) return defaultShortcuts()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val name = obj.optString("name").takeIf { it.isNotBlank() } ?: continue
                    val url = obj.optString("url").takeIf { it.isNotBlank() } ?: continue
                    val sub = obj.optString("subtitle")
                    val brandKey = obj.optString("brandKey")
                    val colorArgb = obj.optLong("colorArgb", 0L)
                    add(SavedShortcutItem(id, name, url, sub, brandKey, colorArgb))
                }
            }
        }.getOrElse { defaultShortcuts() }
    }

    fun saveShortcuts(list: List<SavedShortcutItem>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("url", item.url)
                    put("subtitle", item.subtitle)
                    put("brandKey", item.brandKey)
                    put("colorArgb", item.colorArgb)
                }
            )
        }
        prefs.edit().putString(KEY_SHORTCUTS_JSON, arr.toString()).apply()
    }

    fun resetShortcuts(): List<SavedShortcutItem> {
        val defaults = defaultShortcuts()
        saveShortcuts(defaults)
        return defaults
    }

    private fun saveRecentLinks(list: List<RecentLinkItem>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("url", item.url)
                    put("title", item.title)
                    put("visitedAt", item.visitedAt)
                }
            )
        }
        prefs.edit().putString(KEY_RECENT_LINKS_JSON, arr.toString()).apply()
    }
}
