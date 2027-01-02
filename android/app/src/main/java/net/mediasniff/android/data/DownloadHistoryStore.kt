package net.mediasniff.android.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mediasniff.android.core.DownloadActionMode
import net.mediasniff.android.core.DownloadEngineMode
import net.mediasniff.android.core.DownloadStatus
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.ErrorType
import net.mediasniff.android.core.StreamType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lightweight persistent download history stored in filesDir as JSON (no KSP/kapt needed).
 */
class DownloadHistoryStore(context: Context) {
    private val file = File(context.filesDir, "download_history.json")

    suspend fun load(): List<DownloadTask> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext emptyList()
        try {
            val array = JSONArray(file.readText())
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    add(obj.toTask())
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun save(tasks: List<DownloadTask>) = withContext(Dispatchers.IO) {
        try {
            val array = JSONArray()
            tasks.take(150).forEach { array.put(it.toJson()) }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(array.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(array.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
            // Non-fatal history persistence failure
        }
    }

    private fun DownloadTask.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("title", title)
        put("filename", filename)
        put("streamType", streamType.name)
        put("formatSelector", formatSelector)
        put("targetHeight", targetHeight)
        put("isAudioOnly", isAudioOnly)
        put("actionMode", actionMode.name)
        put("engineMode", engineMode.name)
        put("directVideoUrl", directVideoUrl ?: JSONObject.NULL)
        put("directAudioUrl", directAudioUrl ?: JSONObject.NULL)
        put("embedMkv", embedMkv)
        put("useCookies", useCookies)
        put("cookieDomainUrl", cookieDomainUrl ?: JSONObject.NULL)
        put("folderName", folderName ?: JSONObject.NULL)
        put("status", if (status == DownloadStatus.RUNNING || status == DownloadStatus.QUEUED) DownloadStatus.PAUSED.name else status.name)
        put("progress", progress.toDouble())
        put("statusLine", statusLine)
        put("outputUri", outputUri ?: JSONObject.NULL)
        put("outputPathLabel", outputPathLabel ?: JSONObject.NULL)
        put("errorMessage", errorMessage ?: JSONObject.NULL)
        put("errorType", errorType?.name ?: JSONObject.NULL)
        put("canOfferYtDlpFallback", canOfferYtDlpFallback)
        put("thumbnailUrl", thumbnailUrl ?: JSONObject.NULL)
        put("durationSec", durationSec)
        put("fileSizeBytes", fileSizeBytes)
        put("createdAt", createdAt)
        put("completedAt", completedAt ?: JSONObject.NULL)
    }

    private fun JSONObject.toTask(): DownloadTask {
        val statusName = optString("status", DownloadStatus.COMPLETED.name)
        val typeName = optString("streamType", StreamType.DIRECT.name)
        val actionName = optString("actionMode", DownloadActionMode.SMART.name)
        val engineName = optString("engineMode", DownloadEngineMode.YTDLP.name)
        val errTypeName = optString("errorType").takeIf { it.isNotBlank() && it != "null" }

        return DownloadTask(
            id = optString("id"),
            url = optString("url"),
            title = optString("title"),
            filename = optString("filename"),
            streamType = runCatching { StreamType.valueOf(typeName) }.getOrDefault(StreamType.DIRECT),
            formatSelector = optString("formatSelector"),
            targetHeight = optInt("targetHeight", 1080),
            isAudioOnly = optBoolean("isAudioOnly", false),
            actionMode = runCatching { DownloadActionMode.valueOf(actionName) }.getOrDefault(DownloadActionMode.SMART),
            engineMode = runCatching { DownloadEngineMode.valueOf(engineName) }.getOrDefault(DownloadEngineMode.YTDLP),
            directVideoUrl = optString("directVideoUrl").takeIf { it.isNotBlank() && it != "null" },
            directAudioUrl = optString("directAudioUrl").takeIf { it.isNotBlank() && it != "null" },
            embedMkv = optBoolean("embedMkv", false),
            useCookies = optBoolean("useCookies", false),
            cookieDomainUrl = optString("cookieDomainUrl").takeIf { it.isNotBlank() && it != "null" },
            folderName = optString("folderName").takeIf { it.isNotBlank() && it != "null" },
            status = runCatching { DownloadStatus.valueOf(statusName) }.getOrDefault(DownloadStatus.FAILED),
            progress = optDouble("progress", 0.0).toFloat(),
            statusLine = optString("statusLine"),
            outputUri = optString("outputUri").takeIf { it.isNotBlank() && it != "null" },
            outputPathLabel = optString("outputPathLabel").takeIf { it.isNotBlank() && it != "null" },
            errorMessage = optString("errorMessage").takeIf { it.isNotBlank() && it != "null" },
            errorType = errTypeName?.let { runCatching { ErrorType.valueOf(it) }.getOrNull() },
            canOfferYtDlpFallback = optBoolean("canOfferYtDlpFallback", false),
            thumbnailUrl = optString("thumbnailUrl").takeIf { it.isNotBlank() && it != "null" },
            durationSec = optLong("durationSec", 0L),
            fileSizeBytes = optLong("fileSizeBytes", 0L),
            createdAt = optLong("createdAt", 0L),
            completedAt = if (isNull("completedAt")) null else optLong("completedAt")
        )
    }
}
