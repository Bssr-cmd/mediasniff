package net.mediasniff.android.engine

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.mediasniff.android.core.DownloadTask
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Multi-part HTTP Range + resumable streaming downloader for direct MP4/WebM/MP3/ZIP/binary files:
 * - Splits Range-capable files >= 4 MB into 4-6 parallel HTTP byte-range parts.
 * - Preserves part files + .part_meta.json on Pause so downloads resume at exact byte offsets.
 */
class DirectDownloader {
    class DownloadPausedException : InterruptedException("Paused")

    private data class ProbeResult(
        val totalBytes: Long,
        val supportsRange: Boolean,
        val etag: String
    )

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

    private val activeCalls = ConcurrentHashMap<String, CopyOnWriteArrayList<Call>>()
    private val cancelledJobs = ConcurrentHashMap.newKeySet<String>()

    fun download(
        task: DownloadTask,
        outputDir: File,
        pauseFlag: AtomicBoolean? = null,
        onProgress: (progress: Float, etaSeconds: Long, line: String) -> Unit
    ): File {
        cancelledJobs.remove(task.id)
        outputDir.mkdirs()
        val destFile = File(outputDir, task.filename)
        if (destFile.exists() && destFile.length() > 1024L && !File(outputDir, ".part_meta.json").exists()) {
            return destFile
        }
        runCatching { destFile.delete() }

        val probe = probeServer(task)
        val totalBytes = probe.totalBytes
        val useMultiPart = probe.supportsRange && totalBytes >= MULTI_PART_MIN_BYTES
        val partCount = when {
            !useMultiPart -> 1
            totalBytes >= 24L * 1024L * 1024L -> 6
            else -> 4
        }

        val metaFile = File(outputDir, ".part_meta.json")
        val canResumeExisting = isMetaCompatible(metaFile, task.url, totalBytes, probe.etag, partCount)
        if (!canResumeExisting) {
            cleanupTempParts(outputDir)
            writeMeta(metaFile, task.url, totalBytes, probe.etag, partCount)
        }

        return try {
            if (partCount > 1) {
                try {
                    downloadMultiPart(task, outputDir, destFile, metaFile, totalBytes, probe.etag, partCount, pauseFlag, onProgress)
                } catch (p: DownloadPausedException) {
                    throw p
                } catch (i: InterruptedException) {
                    throw i
                } catch (e: Exception) {
                    if (pauseFlag?.get() == true) throw DownloadPausedException()
                    if (cancelledJobs.contains(task.id)) throw InterruptedException("Cancelled")
                    // Fallback to single stream if host throttles/rejects parallel range requests
                    cleanupTempParts(outputDir)
                    writeMeta(metaFile, task.url, totalBytes, probe.etag, 1)
                    downloadSingleStream(task, outputDir, destFile, metaFile, probe, pauseFlag, onProgress)
                }
            } else {
                downloadSingleStream(task, outputDir, destFile, metaFile, probe, pauseFlag, onProgress)
            }
        } catch (p: DownloadPausedException) {
            throw p
        } catch (i: InterruptedException) {
            if (pauseFlag?.get() == true) throw DownloadPausedException()
            cleanupTempParts(outputDir)
            runCatching { destFile.delete() }
            throw i
        } catch (e: Exception) {
            if (pauseFlag?.get() == true) throw DownloadPausedException()
            if (cancelledJobs.contains(task.id)) {
                cleanupTempParts(outputDir)
                runCatching { destFile.delete() }
                throw InterruptedException("Cancelled")
            }
            // Keep resumable parts intact if host supports Range so auto-retry/manual resume picks up
            if (!probe.supportsRange) {
                cleanupTempParts(outputDir)
            }
            runCatching { destFile.delete() }
            throw e
        } finally {
            activeCalls.remove(task.id)
        }
    }

    private fun buildBaseRequest(task: DownloadTask): Request.Builder {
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
        return builder
    }

    private fun registerCall(jobId: String, call: Call) {
        activeCalls.getOrPut(jobId) { CopyOnWriteArrayList() }.add(call)
    }

    private fun unregisterCall(jobId: String, call: Call) {
        activeCalls[jobId]?.remove(call)
    }

    private fun probeServer(task: DownloadTask): ProbeResult {
        runCatching {
            val call = client.newCall(buildBaseRequest(task).head().build())
            registerCall(task.id, call)
            try {
                call.execute().use { resp ->
                    if (resp.isSuccessful) {
                        val len = resp.header("Content-Length")?.toLongOrNull() ?: resp.body?.contentLength() ?: -1L
                        val acceptRanges = resp.header("Accept-Ranges").orEmpty()
                        val supports = acceptRanges.equals("bytes", ignoreCase = true) && len > 0L
                        val etag = (resp.header("ETag") ?: resp.header("Last-Modified")).orEmpty()
                        return ProbeResult(len, supports, etag)
                    }
                }
            } finally {
                unregisterCall(task.id, call)
            }
        }
        // Fallback 1-byte range probe when server rejects HEAD (405/501)
        runCatching {
            val call = client.newCall(buildBaseRequest(task).header("Range", "bytes=0-0").build())
            registerCall(task.id, call)
            try {
                call.execute().use { resp ->
                    if (resp.code == 206) {
                        val cr = resp.header("Content-Range").orEmpty()
                        val total = Regex("""/(\d+)$""").find(cr)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
                        val etag = (resp.header("ETag") ?: resp.header("Last-Modified")).orEmpty()
                        return ProbeResult(total, total > 0L, etag)
                    } else if (resp.isSuccessful) {
                        val len = resp.body?.contentLength() ?: resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        val etag = (resp.header("ETag") ?: resp.header("Last-Modified")).orEmpty()
                        return ProbeResult(len, false, etag)
                    }
                }
            } finally {
                unregisterCall(task.id, call)
            }
        }
        return ProbeResult(-1L, false, "")
    }

    private fun downloadMultiPart(
        task: DownloadTask,
        outputDir: File,
        destFile: File,
        metaFile: File,
        totalBytes: Long,
        etag: String,
        partCount: Int,
        pauseFlag: AtomicBoolean?,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        val chunkSize = totalBytes / partCount
        val ranges = (0 until partCount).map { i ->
            val start = i * chunkSize
            val end = if (i == partCount - 1) totalBytes - 1L else ((i + 1) * chunkSize) - 1L
            start to end
        }
        val partFiles = ranges.indices.map { i -> File(outputDir, "part_$i.tmp") }
        val initialBytes = ranges.indices.sumOf { i ->
            val expectedLen = ranges[i].second - ranges[i].first + 1L
            partFiles[i].length().coerceIn(0L, expectedLen)
        }

        val totalDownloaded = AtomicLong(initialBytes)
        val startMs = System.currentTimeMillis()
        val lastReportMs = AtomicLong(0L)

        fun maybeReport(force: Boolean = false) {
            if (pauseFlag?.get() == true || cancelledJobs.contains(task.id)) return
            val now = System.currentTimeMillis()
            val prev = lastReportMs.get()
            if (!force && now - prev < 250L) return
            if (force || lastReportMs.compareAndSet(prev, now)) {
                val dl = totalDownloaded.get().coerceAtMost(totalBytes)
                val delta = (dl - initialBytes).coerceAtLeast(0L)
                val elapsedSec = ((now - startMs) / 1000.0).coerceAtLeast(0.15)
                val speedBps = delta / elapsedSec
                val pct = (dl * 100f / totalBytes).coerceIn(0f, 99.5f)
                val eta = if (speedBps > 0) ((totalBytes - dl) / speedBps).toLong() else -1L
                val line = "${formatBytes(dl)} / ${formatBytes(totalBytes)} • ${formatBytes(speedBps.toLong())}/s (${partCount}x)"
                onProgress(pct, eta, line)
            }
        }

        maybeReport(force = true)

        runBlocking(Dispatchers.IO) {
            ranges.mapIndexed { idx, (rangeStart, rangeEnd) ->
                async {
                    val expectedLen = rangeEnd - rangeStart + 1L
                    val partFile = partFiles[idx]
                    val already = if (partFile.exists()) partFile.length().coerceIn(0L, expectedLen) else 0L
                    if (already >= expectedLen) return@async

                    val reqStart = rangeStart + already
                    val req = buildBaseRequest(task)
                        .header("Range", "bytes=$reqStart-$rangeEnd")
                        .build()
                    val call = client.newCall(req)
                    registerCall(task.id, call)
                    try {
                        call.execute().use { resp ->
                            if (resp.code != 206) {
                                throw IllegalStateException("Range rejected (HTTP ${resp.code})")
                            }
                            val body = resp.body ?: throw IllegalStateException("Empty range body")
                            body.byteStream().use { input ->
                                FileOutputStream(partFile, already > 0L).use { out ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        if (pauseFlag?.get() == true) throw DownloadPausedException()
                                        if (cancelledJobs.contains(task.id) || call.isCanceled()) {
                                            throw InterruptedException("Cancelled")
                                        }
                                        val n = input.read(buf)
                                        if (n == -1) break
                                        out.write(buf, 0, n)
                                        totalDownloaded.addAndGet(n.toLong())
                                        maybeReport()
                                    }
                                    out.flush()
                                }
                            }
                        }
                    } finally {
                        unregisterCall(task.id, call)
                    }

                    if (partFile.length() != expectedLen) {
                        throw IllegalStateException("Part $idx incomplete (${partFile.length()}/$expectedLen)")
                    }
                }
            }.awaitAll()
        }

        if (pauseFlag?.get() == true) throw DownloadPausedException()
        if (cancelledJobs.contains(task.id)) throw InterruptedException("Cancelled")

        onProgress(99.6f, 0L, "Assembling $partCount parts...")
        FileOutputStream(destFile).use { out ->
            val buf = ByteArray(128 * 1024)
            partFiles.forEach { pf ->
                FileInputStream(pf).use { inp ->
                    while (true) {
                        if (pauseFlag?.get() == true) throw DownloadPausedException()
                        if (cancelledJobs.contains(task.id)) throw InterruptedException("Cancelled")
                        val n = inp.read(buf)
                        if (n == -1) break
                        out.write(buf, 0, n)
                    }
                }
            }
            out.flush()
        }

        partFiles.forEach { runCatching { it.delete() } }
        runCatching { metaFile.delete() }
        onProgress(100f, 0L, "Complete (${formatBytes(totalBytes)})")
        return destFile
    }

    private fun downloadSingleStream(
        task: DownloadTask,
        outputDir: File,
        destFile: File,
        metaFile: File,
        probe: ProbeResult,
        pauseFlag: AtomicBoolean?,
        onProgress: (Float, Long, String) -> Unit
    ): File {
        val partFile = File(outputDir, "single.part")
        val existingBytes = if (probe.supportsRange && partFile.exists() && partFile.length() > 0L) {
            partFile.length()
        } else {
            0L
        }

        val builder = buildBaseRequest(task)
        if (existingBytes > 0L) {
            builder.header("Range", "bytes=$existingBytes-")
            if (probe.etag.isNotBlank()) builder.header("If-Range", probe.etag)
        }

        val call = client.newCall(builder.build())
        registerCall(task.id, call)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful && response.code != 416) {
                    throw IllegalStateException("HTTP ${response.code} ${response.message}")
                }
                if (response.code == 416 && probe.totalBytes > 0L && existingBytes >= probe.totalBytes) {
                    if (!partFile.renameTo(destFile)) {
                        partFile.copyTo(destFile, overwrite = true)
                        partFile.delete()
                    }
                    runCatching { metaFile.delete() }
                    return destFile
                }

                val isResumed206 = response.code == 206 && existingBytes > 0L
                val append = isResumed206
                val baseOffset = if (isResumed206) existingBytes else 0L
                val body = response.body ?: throw IllegalStateException("Empty HTTP response body")
                val bodyLen = body.contentLength()
                val total = when {
                    isResumed206 && bodyLen > 0L -> baseOffset + bodyLen
                    !isResumed206 && bodyLen > 0L -> bodyLen
                    probe.totalBytes > 0L -> probe.totalBytes
                    else -> -1L
                }

                var downloaded = baseOffset
                var newlyTransferred = 0L
                val startMs = System.currentTimeMillis()
                var lastReportMs = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (pauseFlag?.get() == true) throw DownloadPausedException()
                            if (cancelledJobs.contains(task.id) || call.isCanceled()) {
                                throw InterruptedException("Cancelled")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            newlyTransferred += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 250L) {
                                lastReportMs = now
                                val elapsedSec = ((now - startMs) / 1000.0).coerceAtLeast(0.1)
                                val speedBps = newlyTransferred / elapsedSec
                                val pct = if (total > 0L) (downloaded * 100f / total).coerceIn(0f, 100f) else -1f
                                val eta = if (total > 0L && speedBps > 0) ((total - downloaded) / speedBps).toLong() else -1L
                                val line = "${formatBytes(downloaded)}${if (total > 0L) " / ${formatBytes(total)}" else ""} • ${formatBytes(speedBps.toLong())}/s"
                                onProgress(pct.coerceAtLeast(0f), eta, line)
                            }
                        }
                        output.flush()
                    }
                }
            }
        } finally {
            unregisterCall(task.id, call)
        }

        if (!partFile.renameTo(destFile)) {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
        }
        runCatching { metaFile.delete() }
        return destFile
    }

    fun pause(jobId: String) {
        activeCalls[jobId]?.forEach { runCatching { it.cancel() } }
    }

    fun cancel(jobId: String) {
        cancelledJobs.add(jobId)
        activeCalls[jobId]?.forEach { runCatching { it.cancel() } }
    }

    private fun isMetaCompatible(
        metaFile: File,
        url: String,
        totalBytes: Long,
        etag: String,
        partCount: Int
    ): Boolean {
        if (!metaFile.exists()) return false
        return runCatching {
            val obj = JSONObject(metaFile.readText())
            obj.optString("url") == url &&
                obj.optLong("totalBytes", -2L) == totalBytes &&
                obj.optString("etag") == etag &&
                obj.optInt("partCount", -1) == partCount
        }.getOrDefault(false)
    }

    private fun writeMeta(metaFile: File, url: String, totalBytes: Long, etag: String, partCount: Int) {
        runCatching {
            metaFile.writeText(
                JSONObject()
                    .put("url", url)
                    .put("totalBytes", totalBytes)
                    .put("etag", etag)
                    .put("partCount", partCount)
                    .toString()
            )
        }
    }

    private fun cleanupTempParts(dir: File) {
        dir.listFiles()?.forEach { f ->
            if (f.name == ".part_meta.json" ||
                f.name == "single.part" ||
                (f.name.startsWith("part_") && f.name.endsWith(".tmp"))
            ) {
                runCatching { f.delete() }
            }
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    companion object {
        private const val MULTI_PART_MIN_BYTES = 4L * 1024L * 1024L
    }
}
