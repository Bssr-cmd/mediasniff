package net.mediasniff.android.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.DownloadStatus
import net.mediasniff.android.core.DownloadTask
import net.mediasniff.android.core.ErrorType
import net.mediasniff.android.core.StreamType
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory reactive registry replacing service-worker.js's mediaRegistry + session storage.
 */
class MediaRegistry(private val historyStore: DownloadHistoryStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _detectedStreams = MutableStateFlow<List<DetectedStream>>(emptyList())
    val detectedStreams: StateFlow<List<DetectedStream>> = _detectedStreams.asStateFlow()

    private val _downloads = MutableStateFlow<List<DownloadTask>>(emptyList())
    val downloads: StateFlow<List<DownloadTask>> = _downloads.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    private val _engineError = MutableStateFlow<String?>(null)
    val engineError: StateFlow<String?> = _engineError.asStateFlow()

    private val pendingTaskSpecs = ConcurrentHashMap<String, DownloadTask>()

    init {
        scope.launch {
            val saved = historyStore.load()
            if (saved.isNotEmpty()) {
                _downloads.update { current ->
                    val existingIds = current.mapTo(mutableSetOf()) { it.id }
                    current + saved.filterNot { it.id in existingIds }
                }
            }
        }
    }

    fun markEngineReady(ready: Boolean, error: String? = null) {
        _engineReady.value = ready
        _engineError.value = error
    }

    fun upsertStream(stream: DetectedStream) {
        // Skip noisy segment chunks (.ts / .m4s / tiny init segments)
        val lower = stream.url.lowercase()
        if (stream.type == StreamType.DIRECT && (
                lower.contains(".ts?") || lower.endsWith(".ts") ||
                    lower.contains(".m4s") || lower.contains("init.mp4") ||
                    lower.contains("range=") && lower.contains("googlevideo.com")
                )
        ) {
            return
        }

        _detectedStreams.update { list ->
            val existingIdx = list.indexOfFirst { it.id == stream.id || it.url == stream.url }
            if (existingIdx >= 0) {
                val existing = list[existingIdx]
                val merged = existing.copy(
                    title = if (stream.title.isNotBlank() && stream.title != "Untitled") stream.title else existing.title,
                    thumbnailUrl = stream.thumbnailUrl ?: existing.thumbnailUrl,
                    durationSec = if (stream.durationSec > 0) stream.durationSec else existing.durationSec,
                    uploader = stream.uploader ?: existing.uploader,
                    headers = existing.headers + stream.headers,
                    formats = if (stream.formats.isNotEmpty()) stream.formats else existing.formats,
                    isDrm = existing.isDrm || stream.isDrm,
                    detectedAt = System.currentTimeMillis()
                )
                list.toMutableList().apply { set(existingIdx, merged) }
            } else {
                (listOf(stream) + list).take(60)
            }
        }
    }

    fun clearDetectedStreams() {
        _detectedStreams.value = emptyList()
    }

    fun enqueueTask(task: DownloadTask) {
        pendingTaskSpecs[task.id] = task
        _downloads.update { list -> listOf(task) + list.filterNot { it.id == task.id } }
    }

    fun consumePendingTask(jobId: String): DownloadTask? = pendingTaskSpecs.remove(jobId)

    fun updateTask(
        jobId: String,
        status: DownloadStatus? = null,
        progress: Float? = null,
        etaSeconds: Long? = null,
        statusLine: String? = null,
        outputUri: String? = null,
        outputPathLabel: String? = null,
        fileSizeBytes: Long? = null,
        errorMessage: String? = null,
        errorType: ErrorType? = null
    ) {
        var shouldPersist = false
        _downloads.update { list ->
            list.map { item ->
                if (item.id != jobId) return@map item
                val nextStatus = status ?: item.status
                val isTerminal = nextStatus in setOf(
                    DownloadStatus.COMPLETED,
                    DownloadStatus.FAILED,
                    DownloadStatus.CANCELLED
                )
                if (isTerminal) shouldPersist = true
                item.copy(
                    status = nextStatus,
                    progress = progress ?: item.progress,
                    etaSeconds = etaSeconds ?: item.etaSeconds,
                    statusLine = statusLine ?: item.statusLine,
                    outputUri = outputUri ?: item.outputUri,
                    outputPathLabel = outputPathLabel ?: item.outputPathLabel,
                    fileSizeBytes = fileSizeBytes ?: item.fileSizeBytes,
                    errorMessage = errorMessage ?: item.errorMessage,
                    errorType = errorType ?: item.errorType,
                    completedAt = if (isTerminal) System.currentTimeMillis() else item.completedAt
                )
            }
        }
        if (shouldPersist) persistHistory()
    }

    fun removeDownload(jobId: String) {
        pendingTaskSpecs.remove(jobId)
        _downloads.update { it.filterNot { item -> item.id == jobId } }
        persistHistory()
    }

    fun clearCompleted() {
        _downloads.update { it.filter { item -> item.status == DownloadStatus.RUNNING || item.status == DownloadStatus.QUEUED } }
        persistHistory()
    }

    private fun persistHistory() {
        val snapshot = _downloads.value
        scope.launch { historyStore.save(snapshot) }
    }
}
