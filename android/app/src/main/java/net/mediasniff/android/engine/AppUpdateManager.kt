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
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub Releases for newer APK builds, downloads them with progress into cacheDir/updates,
 * and triggers Android's native PackageInstaller via FileProvider.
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
        try {
            val req = Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MediaSniff-Android/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext CheckResult.Error("GitHub check failed (HTTP ${resp.code})")
                }
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) {
                    return@withContext CheckResult.Error("Empty response from GitHub")
                }
                val json = JSONObject(body)
                if (json.optBoolean("draft", false)) {
                    return@withContext CheckResult.UpToDate(BuildConfig.VERSION_NAME)
                }
                val tag = json.optString("tag_name").trim()
                val remoteVer = tag.removePrefix("v").removePrefix("V").trim()
                if (remoteVer.isBlank() || !isNewerVersion(remoteVer, BuildConfig.VERSION_NAME)) {
                    return@withContext CheckResult.UpToDate(BuildConfig.VERSION_NAME)
                }

                val assets = json.optJSONArray("assets")
                var chosenUrl = ""
                var chosenName = ""
                var chosenSize = 0L
                if (assets != null) {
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
                }
                if (chosenUrl.isBlank()) {
                    return@withContext CheckResult.Error("Release $tag has no APK asset yet.")
                }

                val notes = json.optString("body").trim()
                    .ifBlank { "Bug fixes, performance improvements, and latest platform updates." }
                val title = json.optString("name").trim().ifBlank { "MediaSniff $tag" }
                CheckResult.UpdateAvailable(
                    AppReleaseInfo(
                        tagName = tag,
                        versionName = remoteVer,
                        title = title,
                        notes = notes,
                        apkUrl = chosenUrl,
                        apkName = chosenName,
                        sizeBytes = chosenSize
                    )
                )
            }
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: "Network error while checking updates")
        }
    }

    suspend fun downloadApk(
        release: AppReleaseInfo,
        onProgress: (percent: Float, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Remove stale update APKs so cache stays compact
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
        private const val RELEASES_API_URL =
            "https://api.github.com/repos/Bssr-cmd/mediasniff/releases/latest"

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
