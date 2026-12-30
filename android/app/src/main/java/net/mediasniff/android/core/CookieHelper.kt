package net.mediasniff.android.core

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import java.io.File
import java.util.UUID

/**
 * Ephemeral Netscape cookie exporter matching coapp/coapp.py's security policy:
 * - Reads cookies strictly on demand from WebView CookieManager.
 * - Writes to app cacheDir with owner-only permissions.
 * - Never persists cookies to SharedPreferences, DataStore, or logs.
 * - Caller MUST delete the returned file inside a `finally` block.
 */
object CookieHelper {
    fun exportEphemeralCookieFile(context: Context, vararg urls: String?): File? {
        val cookieManager = CookieManager.getInstance()
        val lines = mutableListOf(
            "# Netscape HTTP Cookie File",
            "# Ephemeral MediaSniff session export — deleted immediately after task completion."
        )

        var addedCount = 0
        val seenKeys = mutableSetOf<String>()

        for (rawUrl in urls) {
            if (rawUrl.isNullOrBlank()) continue
            val host = try {
                Uri.parse(rawUrl).host?.takeIf { it.isNotBlank() } ?: continue
            } catch (_: Exception) {
                continue
            }

            val cookieHeader = try {
                cookieManager.getCookie(rawUrl)
            } catch (_: Exception) {
                null
            } ?: continue

            val lowerHost = host.lowercase(java.util.Locale.US)
            val cookieDomain = when {
                lowerHost.endsWith(".youtube.com") || lowerHost == "youtube.com" -> ".youtube.com"
                lowerHost.endsWith(".instagram.com") || lowerHost == "instagram.com" -> ".instagram.com"
                lowerHost.endsWith(".x.com") || lowerHost == "x.com" -> ".x.com"
                lowerHost.endsWith(".twitter.com") || lowerHost == "twitter.com" -> ".twitter.com"
                lowerHost.endsWith(".vimeo.com") || lowerHost == "vimeo.com" -> ".vimeo.com"
                else -> if (host.startsWith(".")) host else ".$host"
            }
            val isSecure = rawUrl.startsWith("https://", ignoreCase = true)
            val expiry = (System.currentTimeMillis() / 1000L) + 86400L * 30L

            for (part in cookieHeader.split(";")) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (name.isEmpty()) continue
                val dedupeKey = "$cookieDomain|$name"
                if (!seenKeys.add(dedupeKey)) continue
                lines += "$cookieDomain\tTRUE\t/\t${if (isSecure) "TRUE" else "FALSE"}\t$expiry\t$name\t$value"
                addedCount++
            }
        }

        if (addedCount == 0) return null

        val file = File(context.cacheDir, "ms_cookies_${UUID.randomUUID()}.txt")
        file.writeText(lines.joinToString("\n") + "\n")
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        return file
    }

    fun safeDelete(file: File?) {
        if (file == null) return
        try {
            if (file.exists()) {
                file.writeText("")
                file.delete()
            }
        } catch (_: Exception) {
            runCatching { file.delete() }
        }
    }
}
