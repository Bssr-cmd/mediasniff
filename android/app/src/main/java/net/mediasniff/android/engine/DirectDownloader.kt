package net.mediasniff.android.engine

import android.webkit.CookieManager
import net.mediasniff.android.core.DownloadTask
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Fast OkHttp streaming downloader for progressive direct MP4/WebM/MP3 files
 * without spinning up the embedded Python/yt-dlp process.
 */
class DirectDownloader {
    private val client = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        })
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val activeCalls = ConcurrentHashMap<String, Call>()

    fun download(
        task: DownloadTask,
        outputDir: File,
        onProgress: (progress: Float, etaSeconds: Long, line: String) -> Unit
    ): File {
        outputDir.mkdirs()
        val destFile = File(outputDir, task.filename)

        val builder = Request.Builder().url(task.url)
        task.headers.forEach { (k, v) ->
            if (!k.equals("cookie", ignoreCase = true) && v.isNotBlank()) {
                builder.header(k, v)
            }
        }
        if (task.useCookies) {
            val cookie = runCatching {
                CookieManager.getInstance().getCookie(task.cookieDomainUrl ?: task.url)
            }.getOrNull()
            if (!cookie.isNullOrBlank()) {
                builder.header("Cookie", cookie)
            }
        }

        val call = client.newCall(builder.build())
        activeCalls[task.id] = call

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("HTTP ${response.code} ${response.message}")
                }
                val body = response.body ?: throw IllegalStateException("Empty HTTP response body")
                val total = body.contentLength()
                var downloaded = 0L
                val startMs = System.currentTimeMillis()
                var lastReportMs = 0L

                body.byteStream().use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (call.isCanceled()) throw InterruptedException("Cancelled")
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 250L) {
                                lastReportMs = now
                                val elapsedSec = ((now - startMs) / 1000.0).coerceAtLeast(0.1)
                                val speedBps = downloaded / elapsedSec
                                val pct = if (total > 0) (downloaded * 100f / total).coerceIn(0f, 100f) else -1f
                                val eta = if (total > 0 && speedBps > 0) ((total - downloaded) / speedBps).toLong() else -1L
                                val line = "${formatBytes(downloaded)}${if (total > 0) " / ${formatBytes(total)}" else ""} • ${formatBytes(speedBps.toLong())}/s"
                                onProgress(pct.coerceAtLeast(0f), eta, line)
                            }
                        }
                        output.flush()
                    }
                }
                return destFile
            }
        } catch (e: Exception) {
            runCatching { destFile.delete() }
            throw e
        } finally {
            activeCalls.remove(task.id)
        }
    }

    fun cancel(jobId: String) {
        activeCalls[jobId]?.cancel()
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
