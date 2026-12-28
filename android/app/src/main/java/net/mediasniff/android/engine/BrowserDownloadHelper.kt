package net.mediasniff.android.engine

import android.app.DownloadManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.mediasniff.android.MediaSniffApp
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Handles standard browser downloads (PDFs, images, ZIPs, APKs, documents, direct files,
 * <a download> links, and long-press Save image/link) identically to Chrome/Brave:
 * - Saves directly into the system Downloads/ root folder (not Downloads/MediaSniff).
 * - Uses Android DownloadManager for http(s) URLs with WebView Cookie + User-Agent + Referer.
 * - Handles data: and blob: URLs via MediaStore.Downloads / File API + completion notification.
 */
object BrowserDownloadHelper {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val notifSeq = AtomicInteger(9200)

    fun enqueueDownload(
        context: Context,
        url: String,
        userAgent: String? = null,
        contentDisposition: String? = null,
        mimeType: String? = null,
        pageUrl: String? = null,
        suggestedFilename: String? = null
    ) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return
        val appCtx = context.applicationContext

        if (trimmed.startsWith("data:", ignoreCase = true)) {
            val resolvedName = resolveFilename(
                url = trimmed,
                contentDisposition = contentDisposition,
                mimeType = mimeType ?: extractDataMime(trimmed),
                suggestedFilename = suggestedFilename
            )
            saveDataUrl(appCtx, trimmed, resolvedName, mimeType)
            return
        }

        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            showToast(appCtx, "Unsupported download link")
            return
        }

        val resolvedMime = normalizeMime(mimeType, trimmed)
        val filename = resolveFilename(trimmed, contentDisposition, resolvedMime, suggestedFilename)
        val cookies = runCatching { CookieManager.getInstance().getCookie(trimmed) }.getOrNull()

        val queuedViaSystem = runCatching {
            val dm = appCtx.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: throw IllegalStateException("DownloadManager unavailable")
            val req = DownloadManager.Request(Uri.parse(trimmed)).apply {
                setTitle(filename)
                setDescription("Downloading to Downloads/$filename")
                if (!resolvedMime.isNullOrBlank()) {
                    setMimeType(resolvedMime)
                }
                if (!userAgent.isNullOrBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                if (!cookies.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookies)
                }
                if (!pageUrl.isNullOrBlank() && pageUrl.startsWith("http", ignoreCase = true)) {
                    addRequestHeader("Referer", pageUrl)
                }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                @Suppress("DEPRECATION")
                allowScanningByMediaScanner()
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
            }
            dm.enqueue(req)
            true
        }.getOrDefault(false)

        if (queuedViaSystem) {
            showToast(appCtx, "Downloading $filename to Downloads")
        } else {
            fallbackDirectHttpDownload(appCtx, trimmed, filename, resolvedMime, userAgent, cookies, pageUrl)
        }
    }

    fun startBlobDownload(
        webView: WebView?,
        blobUrl: String,
        suggestedFilename: String? = null,
        mimeType: String? = null
    ) {
        val view = webView ?: return
        val ctx = view.context.applicationContext
        val escapedUrl = org.json.JSONObject.quote(blobUrl)
        val escapedName = org.json.JSONObject.quote(suggestedFilename.orEmpty())
        val escapedMime = org.json.JSONObject.quote(mimeType.orEmpty())

        val script = """
            (function() {
              try {
                var u = $escapedUrl;
                var hintName = $escapedName || (window.__msConsumeDownloadFilename ? window.__msConsumeDownloadFilename(u) : "");
                var hintMime = $escapedMime;
                fetch(u).then(function(res) {
                  if (!res.ok) throw new Error("HTTP " + res.status);
                  return res.blob();
                }).then(function(blob) {
                  if (blob.size > 40 * 1024 * 1024) {
                    throw new Error("Blob file too large (" + Math.round(blob.size / 1048576) + " MB)");
                  }
                  var finalMime = (blob.type && blob.type !== "application/octet-stream") ? blob.type : hintMime;
                  var reader = new FileReader();
                  reader.onloadend = function() {
                    if (typeof reader.result === "string" && window.MediaSniffBridge && window.MediaSniffBridge.saveBrowserBlobDownload) {
                      window.MediaSniffBridge.saveBrowserBlobDownload(reader.result, hintName || "", finalMime || "");
                    }
                  };
                  reader.readAsDataURL(blob);
                }).catch(function(err) {
                  console.warn("MediaSniff blob download failed:", err);
                });
              } catch (e) {}
            })();
        """.trimIndent()

        mainHandler.post {
            view.evaluateJavascript(script, null)
        }
        showToast(ctx, "Saving file to Downloads...")
    }

    fun saveDataUrl(
        context: Context,
        dataUrl: String,
        suggestedFilename: String? = null,
        fallbackMimeType: String? = null
    ) {
        val appCtx = context.applicationContext
        ioScope.launch {
            try {
                val commaIdx = dataUrl.indexOf(',')
                if (commaIdx < 0) throw IllegalArgumentException("Malformed data URL")
                val header = dataUrl.substring(5, commaIdx) // after "data:"
                val payload = dataUrl.substring(commaIdx + 1)
                val headerParts = header.split(';')
                val rawMime = headerParts.firstOrNull()?.trim()?.takeIf { it.contains('/') }
                    ?: fallbackMimeType?.takeIf { it.contains('/') }
                    ?: "application/octet-stream"
                val isBase64 = headerParts.any { it.equals("base64", ignoreCase = true) }

                val bytes = if (isBase64) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                }

                val filename = resolveFilename(
                    url = dataUrl,
                    contentDisposition = null,
                    mimeType = rawMime,
                    suggestedFilename = suggestedFilename
                )

                val savedUri = writeBytesToPublicDownloads(appCtx, filename, rawMime) { out ->
                    out.write(bytes)
                }
                showToast(appCtx, "Saved $filename to Downloads")
                postCompletedNotification(appCtx, filename, savedUri, rawMime)
            } catch (e: Exception) {
                showToast(appCtx, "Download failed: ${e.message ?: "Unable to save file"}")
            }
        }
    }

    fun openSystemDownloads(context: Context) {
        val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            showToast(context.applicationContext, "Files are saved in Downloads/")
        }
    }

    private fun fallbackDirectHttpDownload(
        context: Context,
        url: String,
        initialFilename: String,
        initialMime: String?,
        userAgent: String?,
        cookies: String?,
        pageUrl: String?
    ) {
        showToast(context, "Downloading $initialFilename to Downloads...")
        ioScope.launch {
            var conn: HttpURLConnection? = null
            try {
                var currentUrl = url
                var redirects = 0
                while (redirects < 6) {
                    val opened = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 20_000
                        readTimeout = 60_000
                        if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
                        if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
                        if (!pageUrl.isNullOrBlank() && pageUrl.startsWith("http", ignoreCase = true)) {
                            setRequestProperty("Referer", pageUrl)
                        }
                    }
                    val code = opened.responseCode
                    if (code in 300..399) {
                        val loc = opened.getHeaderField("Location")
                        opened.disconnect()
                        if (loc.isNullOrBlank()) break
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        redirects++
                        continue
                    }
                    conn = opened
                    break
                }
                val activeConn = conn ?: throw IllegalStateException("Too many redirects")
                val code = activeConn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }

                val serverMime = activeConn.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
                    ?: initialMime
                    ?: "application/octet-stream"
                val serverDisp = activeConn.getHeaderField("Content-Disposition")
                val finalName = if (!serverDisp.isNullOrBlank()) {
                    resolveFilename(currentUrl, serverDisp, serverMime, initialFilename)
                } else {
                    initialFilename
                }

                val savedUri = writeBytesToPublicDownloads(context, finalName, serverMime) { out ->
                    activeConn.inputStream.use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                }
                showToast(context, "Downloaded $finalName to Downloads")
                postCompletedNotification(context, finalName, savedUri, serverMime)
            } catch (e: Exception) {
                showToast(context, "Download failed: ${e.message ?: "Network error"}")
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }

    private fun writeBytesToPublicDownloads(
        context: Context,
        filename: String,
        mimeType: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri {
        val safeMime = mimeType.ifBlank { "application/octet-stream" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, safeMime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create Downloads entry")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    writer(out)
                } ?: throw IllegalStateException("Unable to write to Downloads")
                val publish = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, publish, null, null)
                uri
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                .apply { mkdirs() }
            var target = File(dir, filename)
            if (target.exists()) {
                val stem = filename.substringBeforeLast('.')
                val ext = filename.substringAfterLast('.', "")
                target = if (ext.isNotBlank() && ext != filename) {
                    File(dir, "${stem}_${System.currentTimeMillis() % 10000}.$ext")
                } else {
                    File(dir, "${filename}_${System.currentTimeMillis() % 10000}")
                }
            }
            FileOutputStream(target).use { out -> writer(out) }
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(safeMime), null)
            androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                target
            )
        }
    }

    private fun postCompletedNotification(
        context: Context,
        filename: String,
        uri: Uri,
        mimeType: String
    ) {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val pi = PendingIntent.getActivity(
            context,
            notifSeq.incrementAndGet(),
            viewIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, MediaSniffApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(filename)
            .setContentText("Downloaded to Downloads")
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(notifSeq.incrementAndGet(), notif)
    }

    fun resolveFilename(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        suggestedFilename: String? = null
    ): String {
        val cleanHint = sanitizeFilename(suggestedFilename)
        if (!cleanHint.isNullOrBlank()) {
            return ensureExtension(cleanHint, mimeType)
        }
        val guessed = if (url.startsWith("http", ignoreCase = true)) {
            runCatching { URLUtil.guessFileName(url, contentDisposition, mimeType) }.getOrNull()
        } else {
            null
        }
        val base = sanitizeFilename(guessed)
            ?: "download_${System.currentTimeMillis() % 100000}"
        return ensureExtension(base, mimeType)
    }

    private fun sanitizeFilename(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val noPath = trimmed.substringAfterLast('/').substringAfterLast('\\')
        val clean = noPath.replace(Regex("""[<>:"/\\|?*\u0000-\u001F]"""), "_").trim('.', ' ')
        return clean.takeIf { it.isNotBlank() }?.take(140)
    }

    private fun ensureExtension(name: String, mimeType: String?): String {
        val extFromMime = extensionForMime(mimeType)
        val lower = name.lowercase(Locale.US)
        if ((lower == "downloadfile.bin" || lower.endsWith(".bin")) && !extFromMime.isNullOrBlank()) {
            val stem = name.substringBeforeLast('.').ifBlank { "download" }
            return "$stem.$extFromMime"
        }
        val hasExt = '.' in name && name.substringAfterLast('.').length in 1..6
        if (!hasExt && !extFromMime.isNullOrBlank()) {
            return "$name.$extFromMime"
        }
        return name
    }

    private fun normalizeMime(mimeType: String?, url: String): String? {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        if (!clean.isNullOrBlank() && clean != "application/octet-stream" && clean != "binary/octet-stream") {
            return clean
        }
        val ext = MimeTypeMap.getFileExtensionFromUrl(url)?.lowercase(Locale.US).orEmpty()
        if (ext.isNotBlank()) {
            val mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            if (!mapped.isNullOrBlank()) return mapped
        }
        return clean?.takeIf { it.isNotBlank() }
    }

    private fun extractDataMime(dataUrl: String): String? {
        val commaIdx = dataUrl.indexOf(',')
        if (commaIdx <= 5) return null
        val header = dataUrl.substring(5, commaIdx)
        return header.substringBefore(';').trim().takeIf { it.contains('/') }
    }

    private fun extensionForMime(mimeType: String?): String? {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US) ?: return null
        return when (clean) {
            "application/pdf" -> "pdf"
            "application/vnd.android.package-archive" -> "apk"
            "application/zip" -> "zip"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/svg+xml" -> "svg"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "audio/mpeg" -> "mp3"
            "audio/mp4" -> "m4a"
            "text/plain" -> "txt"
            "text/csv" -> "csv"
            "application/json" -> "json"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(clean)
        }
    }

    private fun showToast(context: Context, message: String) {
        mainHandler.post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}
