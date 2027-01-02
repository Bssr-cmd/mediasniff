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

data class SavedBookmarkItem(
    val id: String,
    val title: String,
    val url: String,
    val isPlaylist: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class HistoryEntry(
    val id: String,
    val url: String,
    val title: String,
    val visitedAt: Long
)

data class UrlSuggestion(
    val title: String,
    val url: String,
    val source: String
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
        private const val KEY_BOOKMARKS_JSON = "saved_bookmarks_json"
        private const val KEY_HISTORY_JSON = "browser_history_json"
        private const val KEY_MIGRATED_YTMUSIC_PIN = "migrated_ytmusic_pin_v2"
        private const val MAX_RECENT_LINKS = 4
        private const val MAX_HISTORY_ITEMS = 200

        fun ytMusicShortcut(): SavedShortcutItem =
            SavedShortcutItem("ytmusic", "YT Music", "https://music.youtube.com", "Music & Albums", "ytmusic", 0xFFFF0033)

        fun defaultShortcuts(): List<SavedShortcutItem> = listOf(
            SavedShortcutItem("yt", "YouTube", "https://m.youtube.com", "Videos & Shows", "youtube", 0xFFDC2626),
            SavedShortcutItem("ig", "Instagram", "https://www.instagram.com", "Reels & Posts", "instagram", 0xFF712AE2),
            ytMusicShortcut(),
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

        val now = System.currentTimeMillis()
        val current = loadRecentLinks()
        val updated = (listOf(RecentLinkItem(cleanUrl, cleanTitle, now)) +
            current.filterNot { it.url == cleanUrl })
            .take(MAX_RECENT_LINKS)
        saveRecentLinks(updated)
        recordHistory(cleanUrl, cleanTitle, now)
        return updated
    }

    fun loadHistory(): List<HistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = obj.optString("url").takeIf { it.startsWith("http", ignoreCase = true) } ?: continue
                    val id = obj.optString("id").ifBlank { "${u.hashCode()}_$i" }
                    val t = obj.optString("title").ifBlank { u }
                    val at = obj.optLong("visitedAt", 0L)
                    add(HistoryEntry(id = id, url = u, title = t, visitedAt = at))
                }
            }
        }.getOrDefault(emptyList()).take(MAX_HISTORY_ITEMS)
    }

    fun recordHistory(url: String, title: String, visitedAt: Long = System.currentTimeMillis()): List<HistoryEntry> {
        val cleanUrl = url.trim()
        val lower = cleanUrl.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return loadHistory()
        if ("google.com/search?" in lower || cleanUrl.startsWith("about:", ignoreCase = true)) return loadHistory()
        val cleanTitle = title.trim().takeIf {
            it.isNotBlank() && !it.equals("Loading...", ignoreCase = true)
        } ?: cleanUrl
        val current = loadHistory()
        val updated = (listOf(HistoryEntry("h_${visitedAt}_${cleanUrl.hashCode()}", cleanUrl, cleanTitle, visitedAt)) +
            current.filterNot { it.url == cleanUrl })
            .take(MAX_HISTORY_ITEMS)
        saveHistory(updated)
        return updated
    }

    fun removeHistoryEntry(id: String): List<HistoryEntry> {
        val updated = loadHistory().filterNot { it.id == id }
        saveHistory(updated)
        return updated
    }

    fun clearHistory(): List<HistoryEntry> {
        prefs.edit().remove(KEY_HISTORY_JSON).apply()
        return emptyList()
    }

    fun searchSuggestions(
        query: String,
        shortcuts: List<SavedShortcutItem>,
        bookmarks: List<SavedBookmarkItem>,
        history: List<HistoryEntry>,
        limit: Int = 5
    ): List<UrlSuggestion> {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val results = mutableListOf<UrlSuggestion>()

        for (b in bookmarks) {
            if (b.title.lowercase(Locale.US).contains(q) || b.url.lowercase(Locale.US).contains(q)) {
                if (seen.add(b.url)) {
                    results += UrlSuggestion(b.title, b.url, "Bookmark")
                    if (results.size >= limit) return results
                }
            }
        }
        for (s in shortcuts) {
            if (s.name.lowercase(Locale.US).contains(q) || s.url.lowercase(Locale.US).contains(q)) {
                if (seen.add(s.url)) {
                    results += UrlSuggestion(s.name, s.url, "Shortcut")
                    if (results.size >= limit) return results
                }
            }
        }
        for (h in history) {
            if (h.title.lowercase(Locale.US).contains(q) || h.url.lowercase(Locale.US).contains(q)) {
                if (seen.add(h.url)) {
                    results += UrlSuggestion(h.title, h.url, "History")
                    if (results.size >= limit) return results
                }
            }
        }
        return results
    }

    private fun saveHistory(list: List<HistoryEntry>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("url", item.url)
                    put("title", item.title)
                    put("visitedAt", item.visitedAt)
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY_JSON, arr.toString()).apply()
    }

    fun clearRecentLinks(): List<RecentLinkItem> {
        prefs.edit().remove(KEY_RECENT_LINKS_JSON).apply()
        return emptyList()
    }

    fun loadShortcuts(): List<SavedShortcutItem> {
        if (!prefs.contains(KEY_SHORTCUTS_JSON)) {
            prefs.edit().putBoolean(KEY_MIGRATED_YTMUSIC_PIN, true).apply()
            return defaultShortcuts()
        }
        val raw = prefs.getString(KEY_SHORTCUTS_JSON, null).orEmpty()
        if (raw.isBlank()) return defaultShortcuts()
        val loaded = runCatching {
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

        if (!prefs.getBoolean(KEY_MIGRATED_YTMUSIC_PIN, false)) {
            val existingIdx = loaded.indexOfFirst {
                it.id == "ytmusic" || "music.youtube." in it.url.lowercase(Locale.US)
            }
            val pinItem = if (existingIdx >= 0) {
                loaded[existingIdx].copy(brandKey = "ytmusic", colorArgb = 0xFFFF0033)
            } else {
                ytMusicShortcut()
            }
            val withoutPin = loaded.filterIndexed { idx, _ -> idx != existingIdx }
            val igIdx = withoutPin.indexOfFirst { it.id == "ig" || "instagram." in it.url.lowercase(Locale.US) }
            val insertAt = if (igIdx >= 0) igIdx + 1 else minOf(2, withoutPin.size)
            val finalList = withoutPin.toMutableList().apply { add(insertAt, pinItem) }
            saveShortcuts(finalList)
            prefs.edit().putBoolean(KEY_MIGRATED_YTMUSIC_PIN, true).apply()
            return finalList
        }
        return loaded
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

    fun loadBookmarks(): List<SavedBookmarkItem> {
        val raw = prefs.getString(KEY_BOOKMARKS_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val url = obj.optString("url").takeIf { it.startsWith("http", ignoreCase = true) } ?: continue
                    val title = obj.optString("title").ifBlank { url }
                    val isPlaylist = obj.optBoolean("isPlaylist", "list=" in url.lowercase(Locale.US))
                    val createdAt = obj.optLong("createdAt", 0L)
                    add(SavedBookmarkItem(id, title, url, isPlaylist, createdAt))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun toggleBookmark(title: String, url: String): Pair<List<SavedBookmarkItem>, Boolean> {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http", ignoreCase = true)) return loadBookmarks() to false
        val current = loadBookmarks()
        val existing = current.firstOrNull { it.url == cleanUrl }
        return if (existing != null) {
            val updated = current.filterNot { it.url == cleanUrl }
            saveBookmarks(updated)
            updated to false
        } else {
            val isPlaylist = ("youtube.com" in cleanUrl.lowercase(Locale.US) || "youtu.be" in cleanUrl.lowercase(Locale.US)) &&
                "list=" in cleanUrl.lowercase(Locale.US)
            val cleanTitle = title.trim().ifBlank { cleanUrl }
            val newItem = SavedBookmarkItem(
                id = "bm_${System.currentTimeMillis()}_${current.size}",
                title = cleanTitle,
                url = cleanUrl,
                isPlaylist = isPlaylist,
                createdAt = System.currentTimeMillis()
            )
            val updated = listOf(newItem) + current
            saveBookmarks(updated)
            updated to true
        }
    }

    fun removeBookmark(id: String): List<SavedBookmarkItem> {
        val updated = loadBookmarks().filterNot { it.id == id }
        saveBookmarks(updated)
        return updated
    }

    private fun saveBookmarks(list: List<SavedBookmarkItem>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("url", item.url)
                    put("isPlaylist", item.isPlaylist)
                    put("createdAt", item.createdAt)
                }
            )
        }
        prefs.edit().putString(KEY_BOOKMARKS_JSON, arr.toString()).apply()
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
