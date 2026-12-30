package net.mediasniff.android.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mediasniff.android.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub Releases (with zero-rate-limit web redirect + CHANGELOG.md fallback) for newer
 * APK builds, aggregates changelogs between versions, downloads APKs with progress into
 * cacheDir/updates, and triggers Android's native PackageInstaller via FileProvider.
 */
class AppUpdateManager(private val context: Context) {
    data class AppReleaseInfo(
        val tagName: String,
        val versionName: String,
        val title: String,
        val notes: String,
        val apkUrl: String,
        val apkName: String,
        val sizeBytes: Long
    )

    sealed class CheckResult {
        data class UpdateAvailable(val release: AppReleaseInfo) : CheckResult()
        data class UpToDate(val currentVersion: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    enum class InstallLaunchOutcome { LAUNCHED, PERMISSION_REQUIRED, FAILED }

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    suspend fun checkLatestRelease(): CheckResult = withContext(Dispatchers.IO) {
        val currentVer = BuildConfig.VERSION_NAME
        val apiResult = tryCheckViaApi(currentVer)
        if (apiResult != null) return@withContext apiResult
        tryCheckViaWebRedirect(currentVer)
    }

    private fun tryCheckViaApi(currentVer: String): CheckResult? {
        return try {
            val req = Request.Builder()
                .url(RELEASES_LIST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MediaSniff-Android/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty().trim()
                if (!body.startsWith("[")) return null
                val arr = JSONArray(body)
                if (arr.length() == 0) return null

                var latestApkRelease: JSONObject? = null
                var chosenUrl = ""
                var chosenName = ""
                var chosenSize = 0L
                val combinedNotes = mutableListOf<String>()

                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) continue
                    val tag = obj.optString("tag_name").trim()
                    val remoteVer = tag.removePrefix("v").removePrefix("V").trim()
                    if (remoteVer.isBlank() || !isNewerVersion(remoteVer, currentVer)) continue

                    if (latestApkRelease == null) {
                        val picked = pickApkAsset(obj)
                        if (picked != null) {
                            latestApkRelease = obj
                            chosenUrl = picked.first
                            chosenName = picked.second
                            chosenSize = picked.third
                        }
                    }

                    val relBody = obj.optString("body").trim()
                    if (relBody.isNotBlank()) {
                        combinedNotes += "$tag\n$relBody"
                    } else {
                        combinedNotes += tag
                    }
                }

                val targetObj = latestApkRelease ?: return CheckResult.UpToDate(currentVer)
                val topTag = targetObj.optString("tag_name").trim()
                val topVer = topTag.removePrefix("v").removePrefix("V").trim()
                val title = targetObj.optString("name").trim().ifBlank { "MediaSniff $topTag" }

                val changelogDiff = extractChangelogBetween(fetchChangelogMarkdown(), currentVer)
                val notes = when {
                    changelogDiff.isNotBlank() && combinedNotes.size > 1 -> changelogDiff
                    changelogDiff.isNotBlank() && (targetObj.optString("body").isBlank() || "## " in changelogDiff) -> changelogDiff
                    combinedNotes.isNotEmpty() -> combinedNotes.joinToString("\n\n---\n\n")
                    else -> "Bug fixes, performance improvements, and latest platform updates."
                }

                CheckResult.UpdateAvailable(
                    AppReleaseInfo(
                        tagName = topTag,
                        versionName = topVer,
                        title = title,
                        notes = notes,
                        apkUrl = chosenUrl,
                        apkName = chosenName,
                        sizeBytes = chosenSize
                    )
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Zero-rate-limit GitHub web fallback: follows github.com/.../releases/latest redirect to resolve
     * the latest tag, verifies the arm64 APK download endpoint via HEAD, and pulls diff notes from CHANGELOG.md.
     */
    private fun tryCheckViaWebRedirect(currentVer: String): CheckResult {
        return try {
            val req = Request.Builder()
                .url(WEB_LATEST_URL)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
                .build()
            val resolvedTag = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return CheckResult.Error("GitHub check failed (HTTP ${resp.code})")
                }
                val finalUrl = resp.request.url.toString()
                val tag = Regex("""/releases/tag/([^/?#]+)""").find(finalUrl)?.groupValues?.getOrNull(1)?.trim()
                tag.orEmpty()
            }
            if (resolvedTag.isBlank()) {
                return CheckResult.Error("Could not detect latest GitHub release tag")
            }
            val remoteVer = resolvedTag.removePrefix("v").removePrefix("V").trim()
            if (remoteVer.isBlank() || !isNewerVersion(remoteVer, currentVer)) {
                return CheckResult.UpToDate(currentVer)
            }

            val apkName = "MediaSniff-$resolvedTag-arm64-v8a.apk"
            val apkUrl = "https://github.com/Bssr-cmd/mediasniff/releases/download/$resolvedTag/$apkName"
            val headReq = Request.Builder()
                .url(apkUrl)
                .head()
                .header("User-Agent", "MediaSniff-Android/${BuildConfig.VERSION_NAME}")
                .build()
            var apkSize = 0L
            val apkExists = runCatching {
                client.newCall(headReq).execute().use { headResp ->
                    apkSize = headResp.header("Content-Length")?.toLongOrNull() ?: 0L
                    headResp.isSuccessful
                }
            }.getOrDefault(false)
            if (!apkExists) {
                return CheckResult.Error("Release $resolvedTag APK is still uploading on GitHub Actions.")
            }

            val notes = extractChangelogBetween(fetchChangelogMarkdown(), currentVer)
                .ifBlank { "Bug fixes, performance improvements, and latest platform updates." }

            CheckResult.UpdateAvailable(
                AppReleaseInfo(
                    tagName = resolvedTag,
                    versionName = remoteVer,
                    title = "MediaSniff $resolvedTag",
                    notes = notes,
                    apkUrl = apkUrl,
                    apkName = apkName,
                    sizeBytes = apkSize
                )
            )
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: "Network error while checking updates")
        }
    }

    suspend fun fetchChangelogNotes(): String = withContext(Dispatchers.IO) {
        fetchChangelogMarkdown()
            ?.takeIf { it.isNotBlank() }
            ?: loadBundledChangelog()
            ?: "No changelog notes available yet."
    }

    private fun fetchChangelogMarkdown(): String? {
        return runCatching {
            val req = Request.Builder()
                .url(RAW_CHANGELOG_URL)
                .header("User-Agent", "MediaSniff-Android/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.trim()?.takeIf { it.isNotBlank() }
            }
        }.getOrNull() ?: loadBundledChangelog()
    }

    private fun loadBundledChangelog(): String? {
        return runCatching {
            context.assets.open("CHANGELOG.md").bufferedReader().use { it.readText().trim() }
                .takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun pickApkAsset(releaseJson: JSONObject): Triple<String, String, Long>? {
        val assets = releaseJson.optJSONArray("assets") ?: return null
        var chosenUrl = ""
        var chosenName = ""
        var chosenSize = 0L
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val dlUrl = a.optString("browser_download_url")
            if (dlUrl.isBlank()) continue
            if (chosenUrl.isBlank() || "arm64" in name.lowercase()) {
                chosenUrl = dlUrl
                chosenName = name
                chosenSize = a.optLong("size", 0L)
                if ("arm64" in name.lowercase()) break
            }
        }
        return if (chosenUrl.isNotBlank()) Triple(chosenUrl, chosenName, chosenSize) else null
    }

    suspend fun downloadApk(
        release: AppReleaseInfo,
        onProgress: (percent: Float, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { old ->
            if (old.isFile && old.name != release.apkName) {
                runCatching { old.delete() }
            }
        }
        val finalFile = File(updatesDir, release.apkName)
        if (finalFile.exists() && release.sizeBytes > 0L && finalFile.length() == release.sizeBytes) {
            onProgress(100f, release.sizeBytes, release.sizeBytes)
            return@withContext finalFile
        }

        val partFile = File(updatesDir, "${release.apkName}.part")
        runCatching { partFile.delete() }
        val req = Request.Builder()
            .url(release.apkUrl)
            .header("User-Agent", "MediaSniff-Android/${BuildConfig.VERSION_NAME}")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Download failed (HTTP ${resp.code})")
            }
            val respBody = resp.body ?: throw IllegalStateException("Empty APK response")
            val total = respBody.contentLength().takeIf { it > 0L } ?: release.sizeBytes
            var downloaded = 0L
            var lastReportMs = 0L

            respBody.byteStream().use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= 120L) {
                            lastReportMs = now
                            val pct = if (total > 0L) (downloaded * 100f / total).coerceIn(0f, 99.9f) else 0f
                            onProgress(pct, downloaded, total)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(100f, downloaded, if (total > 0L) total else downloaded)
        }

        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
        finalFile
    }

    fun canRequestPackageInstalls(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    fun launchInstaller(activityContext: Context, apkFile: File): InstallLaunchOutcome {
        if (!apkFile.exists() || apkFile.length() < 1024L) return InstallLaunchOutcome.FAILED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activityContext.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activityContext.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { activityContext.startActivity(permIntent) }
            return InstallLaunchOutcome.PERMISSION_REQUIRED
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                activityContext,
                "${activityContext.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(installIntent)
            InstallLaunchOutcome.LAUNCHED
        }.getOrElse {
            InstallLaunchOutcome.FAILED
        }
    }

    companion object {
        private const val RELEASES_LIST_URL =
            "https://api.github.com/repos/Bssr-cmd/mediasniff/releases?per_page=15"
        private const val WEB_LATEST_URL =
            "https://github.com/Bssr-cmd/mediasniff/releases/latest"
        private const val RAW_CHANGELOG_URL =
            "https://raw.githubusercontent.com/Bssr-cmd/mediasniff/main/CHANGELOG.md"

        fun extractChangelogBetween(markdown: String?, currentVersion: String): String {
            if (markdown.isNullOrBlank()) return ""
            val sectionRegex = Regex("""(?m)^##\s+\[?v?([0-9]+\.[0-9]+(?:\.[0-9]+)?)\]?[^\r\n]*""")
            val matches = sectionRegex.findAll(markdown).toList()
            if (matches.isEmpty()) return ""
            val chunks = mutableListOf<String>()
            for (idx in matches.indices) {
                val m = matches[idx]
                val ver = m.groupValues[1]
                if (!isNewerVersion(ver, currentVersion)) continue
                val start = m.range.first
                val end = if (idx + 1 < matches.size) matches[idx + 1].range.first else markdown.length
                val slice = markdown.substring(start, end).trim()
                if (slice.isNotBlank()) chunks += slice
            }
            return chunks.joinToString("\n\n")
        }

        fun isNewerVersion(remote: String, current: String): Boolean {
            val rParts = parseVersionParts(remote)
            val cParts = parseVersionParts(current)
            val maxLen = maxOf(rParts.size, cParts.size)
            for (i in 0 until maxLen) {
                val r = rParts.getOrElse(i) { 0 }
                val c = cParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }

        private fun parseVersionParts(version: String): List<Int> {
            return version.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
                .split('.')
                .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        }
    }
}
