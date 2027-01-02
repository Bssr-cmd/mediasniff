package net.mediasniff.android.engine

import android.net.Uri
import android.util.Base64
import net.mediasniff.android.core.RawYtFormat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * Pure-Kotlin YouTube UMP (`application/vnd.yt-ump`) reader & SABR downloader.
 * Faithful port of lib/yt-sabr.js streaming assembled segments directly to disk files
 * so 4K/multi-GB SABR streams never exceed Android memory limits.
 */
object YtSabrDownloader {
    private object UMPPartId {
        const val MEDIA_HEADER = 20
        const val MEDIA = 21
        const val MEDIA_END = 22
        const val NEXT_REQUEST_POLICY = 35
        const val FORMAT_INITIALIZATION_METADATA = 42
        const val SABR_REDIRECT = 43
        const val SABR_ERROR = 44
        const val SABR_SEEK = 45
        const val SABR_CONTEXT_UPDATE = 57
        const val STREAM_PROTECTION_STATUS = 58
        const val SABR_CONTEXT_SENDING_POLICY = 59
    }

    private const val TRACK_VIDEO_AND_AUDIO = 0
    private const val TRACK_AUDIO_ONLY = 1
    private const val TRACK_VIDEO_ONLY = 2
    private const val SEEK_SOURCE_SABR_SEEK_TO_HEAD = 10

    data class ClientInfo(
        val clientName: Int = 1,
        val clientVersion: String = "2.20260114.08.00",
        val hl: String = "en",
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null
    )

    private data class FormatId(val itag: Int, val lastModified: String, val xtags: String)
    private data class TimeRange(val startTicks: Long, val durationTicks: Long, val timescale: Long)
    private data class FormatInitMetadata(
        val videoId: String,
        val formatId: FormatId?,
        val endSegmentNum: Int,
        val endTimeMs: Long,
        val mimeType: String
    )
    private data class MediaHeader(
        val headerId: Int,
        val videoId: String,
        val itag: Int,
        val lmt: String,
        val xtags: String,
        val isInit: Boolean,
        val segmentNum: Int,
        val startMs: Long,
        val durationMs: Long,
        val formatId: FormatId?,
        val segmentLengthBytes: Long,
        val timeRange: TimeRange?
    )
    private data class BufferedSeg(val segmentNum: Int, val startMs: Long, val durationMs: Long)
    private data class PendingSeg(
        val mh: MediaHeader,
        val tr: TrackState,
        val segNum: Int,
        val buf: ByteArrayOutputStream = ByteArrayOutputStream(),
        var loaded: Long = 0L
    )
    private class TrackState(
        val formatId: FormatId,
        val segDir: File,
        var mimeType: String,
        val targetDurationSec: Int,
        val expectedBytes: Long
    ) {
        var endSegmentNum: Int = 0
        var endTimeMs: Long = 0L
        var initWritten: Boolean = false
        val initFile = File(segDir, "init.bin")
        val segFiles = TreeMap<Int, File>()
        val trackedSegments = HashMap<Int, BufferedSeg>()
        var totalBytes: Long = 0L

        fun bufferedRange(): Pair<Long, Long>? {
            if (trackedSegments.isEmpty()) return null
            var minSeg: BufferedSeg? = null
            var maxSeg: BufferedSeg? = null
            for (s in trackedSegments.values) {
                if (minSeg == null || s.segmentNum < minSeg.segmentNum) minSeg = s
                if (maxSeg == null || s.segmentNum > maxSeg.segmentNum) maxSeg = s
            }
            val first = minSeg ?: return null
            val last = maxSeg ?: return null
            return first.startMs to maxOf(0L, last.startMs + last.durationMs - first.startMs)
        }

        fun rangeBounds(): Pair<Int, Int>? {
            if (trackedSegments.isEmpty()) return null
            var minNum = Int.MAX_VALUE
            var maxNum = Int.MIN_VALUE
            for (k in trackedSegments.keys) {
                if (k < minNum) minNum = k
                if (k > maxNum) maxNum = k
            }
            return minNum to maxNum
        }
    }

    private class UmpBuffer {
        private var chunks = mutableListOf<ByteArray>()
        var totalLength = 0
            private set

        fun append(data: ByteArray) {
            if (data.isEmpty()) return
            chunks.add(data)
            totalLength += data.size
        }

        private fun flatten(): ByteArray {
            if (chunks.size == 1) return chunks[0]
            val out = ByteArray(totalLength)
            var off = 0
            for (c in chunks) {
                System.arraycopy(c, 0, out, off, c.size)
                off += c.size
            }
            chunks = if (out.isEmpty()) mutableListOf() else mutableListOf(out)
            return out
        }

        private fun readVarIntAt(flat: ByteArray, offset: Int): Pair<Int, Int> {
            if (offset >= flat.size) return -1 to offset
            val b0 = flat[offset].toInt() and 0xFF
            val len = when {
                b0 < 128 -> 1
                b0 < 192 -> 2
                b0 < 224 -> 3
                b0 < 240 -> 4
                else -> 5
            }
            if (offset + len > flat.size) return -1 to offset
            val valOut = when (len) {
                1 -> b0
                2 -> (b0 and 0x3F) or ((flat[offset + 1].toInt() and 0xFF) shl 6)
                3 -> (b0 and 0x1F) or ((flat[offset + 1].toInt() and 0xFF) shl 5) or ((flat[offset + 2].toInt() and 0xFF) shl 13)
                4 -> (b0 and 0x0F) or ((flat[offset + 1].toInt() and 0xFF) shl 4) or ((flat[offset + 2].toInt() and 0xFF) shl 12) or ((flat[offset + 3].toInt() and 0xFF) shl 20)
                else -> (flat[offset + 1].toInt() and 0xFF) or
                    ((flat[offset + 2].toInt() and 0xFF) shl 8) or
                    ((flat[offset + 3].toInt() and 0xFF) shl 16) or
                    ((flat[offset + 4].toInt() and 0xFF) shl 24)
            }
            return valOut to (offset + len)
        }

        fun drainParts(onPart: (partType: Int, data: ByteArray) -> Unit) {
            var flat = flatten()
            var pos = 0
            while (pos < flat.size) {
                val (partType, o1) = readVarIntAt(flat, pos)
                val (partSize, o2) = readVarIntAt(flat, o1)
                if (partType < 0 || partSize < 0 || o2 + partSize > flat.size) break
                val payload = flat.copyOfRange(o2, o2 + partSize)
                pos = o2 + partSize
                onPart(partType, payload)
            }
            if (pos > 0) {
                val rem = flat.copyOfRange(pos, flat.size)
                chunks = if (rem.isEmpty()) mutableListOf() else mutableListOf(rem)
                totalLength = rem.size
            }
        }
    }

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarInt(value: Long) {
            var v = value
            while ((v and 0x7FL.inv()) != 0L) {
                out.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
            out.write((v and 0x7FL).toInt())
        }

        fun writeTag(fieldNum: Int, wireType: Int) = writeVarInt(((fieldNum shl 3) or wireType).toLong())
        fun writeIntField(fieldNum: Int, value: Int) { writeTag(fieldNum, 0); writeVarInt(value.toLong()) }
        fun writeLongField(fieldNum: Int, value: Long) { writeTag(fieldNum, 0); writeVarInt(value) }
        fun writeBoolField(fieldNum: Int, value: Boolean) { writeTag(fieldNum, 0); out.write(if (value) 1 else 0) }
        fun writeBytesField(fieldNum: Int, data: ByteArray) {
            if (data.isEmpty()) return
            writeTag(fieldNum, 2)
            writeVarInt(data.size.toLong())
            out.write(data)
        }
        fun writeStringField(fieldNum: Int, str: String?) {
            if (str.isNullOrEmpty()) return
            writeBytesField(fieldNum, str.toByteArray(Charsets.UTF_8))
        }
        fun writeMessageField(fieldNum: Int, block: (ProtoWriter) -> Unit) {
            val child = ProtoWriter().apply(block).finish()
            if (child.isNotEmpty()) writeBytesField(fieldNum, child)
        }
        fun finish(): ByteArray = out.toByteArray()
    }

    private class ProtoReader(private val buf: ByteArray) {
        private var pos = 0

        fun readVarIntLong(): Long {
            var res = 0L
            var shift = 0
            while (pos < buf.size) {
                val b = buf[pos++].toInt() and 0xFF
                res = res or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return res
                shift += 7
                if (shift > 70) throw IllegalStateException("Malformed varint")
            }
            throw IllegalStateException("Truncated varint")
        }

        fun readBytes(): ByteArray {
            val len = readVarIntLong().toInt().coerceAtLeast(0)
            val end = min(buf.size, pos + len)
            val slice = buf.copyOfRange(pos, end)
            pos = end
            return slice
        }

        fun readString(): String = readBytes().toString(Charsets.UTF_8)

        fun skip(wire: Int) {
            when (wire) {
                0 -> readVarIntLong()
                1 -> pos = min(buf.size, pos + 8)
                2 -> { val l = readVarIntLong().toInt().coerceAtLeast(0); pos = min(buf.size, pos + l) }
                5 -> pos = min(buf.size, pos + 4)
                else -> pos = buf.size
            }
        }

        inline fun forEach(cb: (field: Int, wire: Int, r: ProtoReader) -> Boolean) {
            while (pos < buf.size) {
                val tag = readVarIntLong().toInt()
                val field = tag ushr 3
                val wire = tag and 7
                if (!cb(field, wire, this)) skip(wire)
            }
        }
    }

    private fun base64UrlToBytes(b64: String?): ByteArray {
        if (b64.isNullOrBlank()) return ByteArray(0)
        return runCatching {
            val norm = b64.replace('-', '+').replace('_', '/')
            val padded = norm.padEnd(norm.length + (4 - (norm.length % 4)) % 4, '=')
            Base64.decode(padded, Base64.DEFAULT)
        }.getOrDefault(ByteArray(0))
    }

    private fun writeFormatId(w: ProtoWriter, f: FormatId) {
        w.writeIntField(1, f.itag)
        f.lastModified.toLongOrNull()?.takeIf { it > 0L }?.let { w.writeLongField(2, it) }
        if (f.xtags.isNotEmpty()) w.writeStringField(3, f.xtags)
    }

    private fun readFormatId(buf: ByteArray): FormatId {
        var itag = 0
        var lmt = "0"
        var xtags = ""
        ProtoReader(buf).forEach { f, w, r ->
            when {
                f == 1 && w == 0 -> { itag = r.readVarIntLong().toInt(); true }
                f == 2 && w == 0 -> { lmt = r.readVarIntLong().toString(); true }
                f == 3 && w == 2 -> { xtags = r.readString(); true }
                else -> false
            }
        }
        return FormatId(itag, lmt, xtags)
    }

    private fun readTimeRange(buf: ByteArray): TimeRange {
        var s = 0L; var d = 0L; var t = 1000L
        ProtoReader(buf).forEach { f, w, r ->
            when {
                f == 1 && w == 0 -> { s = r.readVarIntLong(); true }
                f == 2 && w == 0 -> { d = r.readVarIntLong(); true }
                f == 3 && w == 0 -> { t = r.readVarIntLong(); true }
                else -> false
            }
        }
        return TimeRange(s, d, t)
    }

    private fun formatKey(fid: FormatId?): String = "${fid?.itag ?: 0}:${fid?.xtags.orEmpty()}"

    private fun videoCodecNum(mime: String): Int {
        val m = mime.lowercase(Locale.US)
        return when {
            "av01" in m -> 8
            "vp9" in m || "vp09" in m -> 4
            else -> 2
        }
    }

    private fun audioCodecNum(mime: String): Int {
        val m = mime.lowercase(Locale.US)
        return when {
            "opus" in m || "webm" in m -> 3
            "ec-3" in m -> 5
            "ac-3" in m -> 7
            else -> 1
        }
    }

    suspend fun download(
        httpClient: OkHttpClient,
        serverAbrStreamingUrl: String,
        videoPlaybackUstreamerConfig: String,
        videoId: String,
        videoFormat: RawYtFormat?,
        audioFormat: RawYtFormat?,
        poToken: String?,
        clientInfo: ClientInfo,
        audioOnly: Boolean,
        headers: Map<String, String>,
        workDir: File,
        videoOutFile: File?,
        audioOutFile: File?,
        cancelFlag: AtomicBoolean,
        onMintPoToken: (suspend (spsStatus: Int) -> String?)? = null,
        onProgress: (pct: Float, sizeLabel: String) -> Unit
    ) {
        workDir.mkdirs()
        val enabledBitfield = when {
            audioOnly -> TRACK_AUDIO_ONLY
            videoFormat != null && audioFormat != null -> TRACK_VIDEO_AND_AUDIO
            audioFormat != null -> TRACK_AUDIO_ONLY
            else -> TRACK_VIDEO_ONLY
        }

        val tracks = HashMap<String, TrackState>()
        fun mkTrack(kind: String, fmt: RawYtFormat): TrackState {
            val fid = FormatId(fmt.itag, fmt.lastModified.ifBlank { "0" }, fmt.xtags)
            val sDir = File(workDir, "sabr_$kind").apply { mkdirs() }
            return TrackState(fid, sDir, fmt.mimeType, fmt.targetDurationSec, fmt.contentLength).also {
                tracks[formatKey(fid)] = it
            }
        }

        val videoTrack = if (!audioOnly && videoFormat != null) mkTrack("video", videoFormat) else null
        val audioTrack = if (audioFormat != null) mkTrack("audio", audioFormat) else null
        if (videoTrack == null && audioTrack == null) {
            throw IllegalStateException("No SABR formats selected")
        }

        var streamingUrl = serverAbrStreamingUrl
        var poTokenBytes = base64UrlToBytes(poToken)
        var playbackCookie: ByteArray? = null
        val sabrContexts = HashMap<Int, Pair<Int, ByteArray>>()
        val activeContexts = HashSet<Int>()
        var backoffTimeMs = 0L
        var requestNumber = 0
        var playerTimeMs = 0L
        var spsRejectCount = 0
        val startedAt = System.currentTimeMillis()
        var stalledIters = 0

        fun allDone(): Boolean {
            val vOk = videoTrack == null || (videoTrack.endSegmentNum > 0 && videoTrack.trackedSegments.containsKey(videoTrack.endSegmentNum))
            val aOk = audioTrack == null || (audioTrack.endSegmentNum > 0 && audioTrack.trackedSegments.containsKey(audioTrack.endSegmentNum))
            return vOk && aOk
        }

        val uCfgBytes = base64UrlToBytes(videoPlaybackUstreamerConfig)
        val expectedBytesTotal = (videoTrack?.expectedBytes ?: 0L) + (audioTrack?.expectedBytes ?: 0L)
        val maxRequests = maxOf(500, minOf(2500, (expectedBytesTotal / (256L * 1024L)).toInt() + 300))
        var transientRetries = 0
        var potRefreshedFor403 = false

        fun isTrackComplete(tr: TrackState?): Boolean {
            if (tr == null) return true
            if (tr.endSegmentNum > 0) return tr.trackedSegments.containsKey(tr.endSegmentNum)
            if (tr.endTimeMs > 0L) {
                val brEnd = tr.bufferedRange()?.let { it.first + it.second } ?: 0L
                return brEnd + 6000L >= tr.endTimeMs
            }
            if (tr.expectedBytes > 0L) return tr.totalBytes >= (tr.expectedBytes * 9L) / 10L
            return false
        }

        for (iter in 0 until maxRequests) {
            if (cancelFlag.get()) throw InterruptedException("Cancelled")
            if (allDone()) break
            if (backoffTimeMs > 0L) {
                Thread.sleep(min(backoffTimeMs, 5000L))
                backoffTimeMs = 0L
            }

            val elapsed = System.currentTimeMillis() - startedAt
            val reqBytes = ProtoWriter().apply {
                writeMessageField(1) { cw ->
                    videoFormat?.height?.takeIf { it > 0 }?.let { cw.writeIntField(21, it) }
                    cw.writeBoolField(22, false)
                    cw.writeLongField(23, 8L * 1024L * 1024L)
                    cw.writeLongField(28, playerTimeMs)
                    cw.writeLongField(29, elapsed)
                    cw.writeIntField(34, 2)
                    cw.writeLongField(36, elapsed)
                    cw.writeMessageField(38) { mw ->
                        videoFormat?.let { vf ->
                            mw.writeMessageField(1) { vw ->
                                vw.writeIntField(1, videoCodecNum(vf.mimeType))
                                vw.writeBoolField(2, true)
                                if (vf.height > 0) vw.writeIntField(3, vf.height)
                                if (vf.width > 0) vw.writeIntField(4, vf.width)
                                if (vf.fps > 0) vw.writeIntField(11, vf.fps)
                                if (vf.bitrate > 0) vw.writeLongField(12, vf.bitrate)
                            }
                        }
                        audioFormat?.let { af ->
                            mw.writeMessageField(2) { aw ->
                                aw.writeIntField(1, audioCodecNum(af.mimeType))
                                aw.writeIntField(2, af.audioChannels.coerceAtLeast(1))
                                aw.writeIntField(6, 0)
                            }
                        }
                        mw.writeIntField(5, 3)
                    }
                    cw.writeLongField(39, elapsed)
                    cw.writeIntField(40, enabledBitfield)
                    cw.writeBoolField(46, false)
                    audioFormat?.audioTrackId?.takeIf { it.isNotBlank() }?.let { cw.writeStringField(69, it) }
                    cw.writeBoolField(71, true)
                    cw.writeBoolField(85, false)
                }
                for (tr in listOfNotNull(videoTrack, audioTrack)) {
                    if (tr.initWritten) writeMessageField(2) { writeFormatId(it, tr.formatId) }
                    val brRange = tr.bufferedRange()
                    val bounds = tr.rangeBounds()
                    if (brRange != null && bounds != null) {
                        writeMessageField(3) { bw ->
                            bw.writeMessageField(1) { writeFormatId(it, tr.formatId) }
                            bw.writeLongField(2, brRange.first)
                            bw.writeLongField(3, brRange.second)
                            bw.writeIntField(4, bounds.first)
                            bw.writeIntField(5, bounds.second)
                            bw.writeMessageField(6) { tw ->
                                tw.writeLongField(1, brRange.first)
                                tw.writeLongField(2, brRange.second)
                                tw.writeIntField(3, 1000)
                            }
                        }
                    }
                }
                writeBytesField(5, uCfgBytes)
                audioTrack?.let { tr -> writeMessageField(16) { writeFormatId(it, tr.formatId) } }
                videoTrack?.let { tr -> writeMessageField(17) { writeFormatId(it, tr.formatId) } }
                writeMessageField(19) { sw ->
                    sw.writeMessageField(1) { cw ->
                        cw.writeStringField(1, clientInfo.hl)
                        clientInfo.deviceMake?.let { cw.writeStringField(12, it) }
                        clientInfo.deviceModel?.let { cw.writeStringField(13, it) }
                        cw.writeIntField(16, clientInfo.clientName)
                        cw.writeStringField(17, clientInfo.clientVersion)
                        clientInfo.osName?.let { cw.writeStringField(18, it) }
                        clientInfo.osVersion?.let { cw.writeStringField(19, it) }
                    }
                    if (poTokenBytes.isNotEmpty()) sw.writeBytesField(2, poTokenBytes)
                    playbackCookie?.takeIf { it.isNotEmpty() }?.let { sw.writeBytesField(3, it) }
                    for ((type, ctxPair) in sabrContexts) {
                        if (type in activeContexts) {
                            sw.writeMessageField(5) { scw ->
                                scw.writeIntField(1, type)
                                scw.writeBytesField(2, ctxPair.second)
                            }
                        } else {
                            sw.writeIntField(6, type)
                        }
                    }
                }
            }.finish()

            val postUrl = Uri.parse(streamingUrl).buildUpon()
                .clearQuery()
                .apply {
                    val parsed = Uri.parse(streamingUrl)
                    for (k in parsed.queryParameterNames) {
                        if (k != "rn") appendQueryParameter(k, parsed.getQueryParameter(k))
                    }
                    appendQueryParameter("rn", (requestNumber++).toString())
                }.build().toString()

            val reqBuilder = Request.Builder()
                .url(postUrl)
                .post(reqBytes.toRequestBody("application/x-protobuf".toMediaType()))
                .header("Accept", "application/vnd.yt-ump")
                .header("Accept-Encoding", "identity")
            headers.forEach { (k, v) -> if (v.isNotBlank()) reqBuilder.header(k, v) }

            var respBytes = ByteArray(0)
            var respContentType = ""
            val okHttpClient = httpClient.newBuilder().readTimeout(45, TimeUnit.SECONDS).build()
            var httpRetryNeeded = false
            var refreshPot403 = false
            var httpErrorToThrow: Exception? = null
            try {
                okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        if (code in setOf(403, 429, 500, 502, 503) && transientRetries < 2) {
                            transientRetries++
                            httpRetryNeeded = true
                            refreshPot403 = (code == 403 && !potRefreshedFor403)
                            respContentType = ""
                            respBytes = ByteArray(0)
                        } else {
                            throw IllegalStateException("SABR HTTP $code")
                        }
                    } else {
                        transientRetries = 0
                        respContentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                        respBytes = resp.body?.bytes() ?: ByteArray(0)
                    }
                }
            } catch (e: Exception) {
                if (cancelFlag.get()) throw InterruptedException("Cancelled")
                val fb = nextFallbackUrl(streamingUrl)
                if (fb != null) {
                    streamingUrl = fb
                    continue
                }
                if (transientRetries < 2) {
                    transientRetries++
                    Thread.sleep(500L * transientRetries)
                    continue
                }
                httpErrorToThrow = e
                respContentType = ""
                respBytes = ByteArray(0)
            }
            if (httpErrorToThrow != null) throw httpErrorToThrow
            if (httpRetryNeeded) {
                if (refreshPot403) {
                    potRefreshedFor403 = true
                    val freshPot = onMintPoToken?.invoke(3)
                    if (!freshPot.isNullOrBlank()) poTokenBytes = base64UrlToBytes(freshPot)
                }
                nextFallbackUrl(streamingUrl)?.let { streamingUrl = it }
                Thread.sleep(450L * transientRetries)
                continue
            }

            if ("vnd.yt-ump" !in respContentType && "octet-stream" !in respContentType && respContentType.isNotEmpty()) {
                throw IllegalStateException("Unexpected SABR content-type: $respContentType")
            }

            var gotNewSeg = false
            var serverSeeked = false
            var fatalErr: Exception? = null
            var needMintSps: Int? = null
            val pendingSegs = HashMap<Int, PendingSeg>()
            val ump = UmpBuffer()
            ump.append(respBytes)
            ump.drainParts { type, data ->
                if (fatalErr != null) return@drainParts
                when (type) {
                    UMPPartId.SABR_ERROR -> {
                        var errType = ""; var errCode = 0
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 1 && w == 2 -> { errType = r.readString(); true }
                                f == 2 && w == 0 -> { errCode = r.readVarIntLong().toInt(); true }
                                else -> false
                            }
                        }
                        fatalErr = IllegalStateException("SABR Error: ${errType.ifBlank { "UNKNOWN" }} ($errCode)")
                    }
                    UMPPartId.FORMAT_INITIALIZATION_METADATA -> {
                        var vid = ""; var fid: FormatId? = null; var endSeg = 0; var endMs = 0L; var mime = ""
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 1 && w == 2 -> { vid = r.readString(); true }
                                f == 2 && w == 2 -> { fid = readFormatId(r.readBytes()); true }
                                f == 3 && w == 0 -> { endMs = r.readVarIntLong(); true }
                                f == 4 && w == 0 -> { endSeg = r.readVarIntLong().toInt(); true }
                                f == 5 && w == 2 -> { mime = r.readString(); true }
                                else -> false
                            }
                        }
                        if (videoId.isBlank() || vid.isBlank() || vid == videoId) {
                            tracks[formatKey(fid)]?.let { tr ->
                                if (endSeg > 0) tr.endSegmentNum = endSeg
                                if (endMs > 0L) tr.endTimeMs = endMs
                                if (mime.isNotBlank() && tr.mimeType.isBlank()) tr.mimeType = mime
                            }
                        }
                    }
                    UMPPartId.MEDIA_HEADER -> {
                        var hid = 0; var vid = ""; var itag = 0; var lmt = "0"; var xtags = ""
                        var isInit = false; var segNum = 0; var stMs = 0L; var dMs = 0L
                        var fid: FormatId? = null; var segLen = 0L; var trange: TimeRange? = null
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 1 && w == 0 -> { hid = r.readVarIntLong().toInt(); true }
                                f == 2 && w == 2 -> { vid = r.readString(); true }
                                f == 3 && w == 0 -> { itag = r.readVarIntLong().toInt(); true }
                                f == 4 && w == 0 -> { lmt = r.readVarIntLong().toString(); true }
                                f == 5 && w == 2 -> { xtags = r.readString(); true }
                                f == 8 && w == 0 -> { isInit = r.readVarIntLong() != 0L; true }
                                f == 9 && w == 0 -> { segNum = r.readVarIntLong().toInt(); true }
                                f == 11 && w == 0 -> { stMs = r.readVarIntLong(); true }
                                f == 12 && w == 0 -> { dMs = r.readVarIntLong(); true }
                                f == 13 && w == 2 -> { fid = readFormatId(r.readBytes()); true }
                                f == 14 && w == 0 -> { segLen = r.readVarIntLong(); true }
                                f == 15 && w == 2 -> { trange = readTimeRange(r.readBytes()); true }
                                else -> false
                            }
                        }
                        if (videoId.isBlank() || vid.isBlank() || vid == videoId) {
                            val effectiveFid = fid ?: FormatId(itag, lmt, xtags)
                            val tr = tracks[formatKey(effectiveFid)]
                            if (tr != null && (isInit || !tr.trackedSegments.containsKey(segNum))) {
                                pendingSegs[hid] = PendingSeg(
                                    mh = MediaHeader(hid, vid, itag, lmt, xtags, isInit, segNum, stMs, dMs, fid, segLen, trange),
                                    tr = tr,
                                    segNum = if (isInit) 0 else segNum
                                )
                            }
                        }
                    }
                    UMPPartId.MEDIA -> {
                        if (data.isNotEmpty()) {
                            val hid = data[0].toInt() and 0xFF
                            pendingSegs[hid]?.let { seg ->
                                seg.buf.write(data, 1, data.size - 1)
                                seg.loaded += (data.size - 1).toLong()
                            }
                        }
                    }
                    UMPPartId.MEDIA_END -> {
                        if (data.isNotEmpty()) {
                            val hid = data[0].toInt() and 0xFF
                            val seg = pendingSegs.remove(hid)
                            if (seg != null && (seg.mh.segmentLengthBytes <= 0L || seg.loaded == seg.mh.segmentLengthBytes)) {
                                val bytes = seg.buf.toByteArray()
                                if (seg.mh.isInit) {
                                    if (!seg.tr.initWritten) {
                                        seg.tr.initFile.writeBytes(bytes)
                                        seg.tr.initWritten = true
                                        seg.tr.totalBytes += bytes.size
                                    }
                                } else {
                                    var durMs = seg.mh.durationMs
                                    if (durMs <= 0L && (seg.mh.timeRange?.durationTicks ?: 0L) > 0L && (seg.mh.timeRange?.timescale ?: 0L) > 0L) {
                                        durMs = ceil((seg.mh.timeRange!!.durationTicks.toDouble() / seg.mh.timeRange.timescale) * 1000.0).toLong()
                                    }
                                    if (durMs <= 0L) durMs = (seg.tr.targetDurationSec.takeIf { it > 0 } ?: 5) * 1000L
                                    var stMs = seg.mh.startMs
                                    if (stMs <= 0L && (seg.mh.timeRange?.startTicks ?: 0L) > 0L && (seg.mh.timeRange?.timescale ?: 0L) > 0L) {
                                        stMs = floor((seg.mh.timeRange!!.startTicks.toDouble() / seg.mh.timeRange.timescale) * 1000.0).toLong()
                                    }
                                    val segFile = File(seg.tr.segDir, "seg_%06d.bin".format(seg.segNum))
                                    segFile.writeBytes(bytes)
                                    seg.tr.segFiles[seg.segNum] = segFile
                                    seg.tr.totalBytes += bytes.size
                                    seg.tr.trackedSegments[seg.segNum] = BufferedSeg(seg.segNum, stMs, durMs)
                                    gotNewSeg = true
                                }
                            }
                        }
                    }
                    UMPPartId.NEXT_REQUEST_POLICY -> {
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 4 && w == 0 -> { backoffTimeMs = r.readVarIntLong(); true }
                                f == 7 && w == 2 -> { playbackCookie = r.readBytes(); true }
                                else -> false
                            }
                        }
                    }
                    UMPPartId.SABR_REDIRECT -> {
                        ProtoReader(data).forEach { f, w, r ->
                            if (f == 1 && w == 2) {
                                val u = r.readString()
                                if (u.isNotBlank()) streamingUrl = u
                                true
                            } else false
                        }
                    }
                    UMPPartId.SABR_SEEK -> {
                        var t = 0L; var ts = 1000L; var src = 0
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 1 && w == 0 -> { t = r.readVarIntLong(); true }
                                f == 2 && w == 0 -> { ts = r.readVarIntLong(); true }
                                f == 3 && w == 0 -> { src = r.readVarIntLong().toInt(); true }
                                else -> false
                            }
                        }
                        if (src == SEEK_SOURCE_SABR_SEEK_TO_HEAD && ts > 0L) {
                            playerTimeMs = floor((t.toDouble() / ts) * 1000.0).toLong()
                            serverSeeked = true
                        }
                    }
                    UMPPartId.SABR_CONTEXT_UPDATE -> {
                        var ct: Int? = null; var cval = ByteArray(0); var sendDef = false; var wp = 0
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 1 && w == 0 -> { ct = r.readVarIntLong().toInt(); true }
                                f == 3 && w == 2 -> { cval = r.readBytes(); true }
                                f == 4 && w == 0 -> { sendDef = r.readVarIntLong() != 0L; true }
                                f == 5 && w == 0 -> { wp = r.readVarIntLong().toInt(); true }
                                else -> false
                            }
                        }
                        if (ct != null && cval.isNotEmpty() && !(wp == 2 && sabrContexts.containsKey(ct))) {
                            sabrContexts[ct!!] = ct!! to cval
                            if (sendDef) activeContexts.add(ct!!)
                        }
                    }
                    UMPPartId.SABR_CONTEXT_SENDING_POLICY -> {
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 1 && w == 0 -> { activeContexts.add(r.readVarIntLong().toInt()); true }
                                f == 2 && w == 0 -> { activeContexts.remove(r.readVarIntLong().toInt()); true }
                                f == 3 && w == 0 -> { sabrContexts.remove(r.readVarIntLong().toInt()); true }
                                else -> false
                            }
                        }
                    }
                    UMPPartId.STREAM_PROTECTION_STATUS -> {
                        var status = 0; var maxRet = 5
                        ProtoReader(data).forEach { f, w, r ->
                            when {
                                f == 1 && w == 0 -> { status = r.readVarIntLong().toInt(); true }
                                f == 2 && w == 0 -> { maxRet = r.readVarIntLong().toInt(); true }
                                else -> false
                            }
                        }
                        if (status == 3 || status == 2) {
                            if (status == 3) {
                                spsRejectCount++
                                if (spsRejectCount > maxRet.coerceAtLeast(1)) {
                                    fatalErr = IllegalStateException("SABR StreamProtectionStatus rejected ($spsRejectCount)")
                                    return@drainParts
                                }
                            }
                            needMintSps = status
                        }
                    }
                }
            }

            fatalErr?.let { throw it }

            needMintSps?.let { sps ->
                val minted = onMintPoToken?.invoke(sps)
                if (!minted.isNullOrBlank()) {
                    poTokenBytes = base64UrlToBytes(minted)
                }
            }

            if (!serverSeeked) {
                var minBuf = Long.MAX_VALUE
                for (tr in listOfNotNull(videoTrack, audioTrack)) {
                    val br = tr.bufferedRange()
                    if (br == null) { minBuf = 0L; break }
                    minBuf = min(minBuf, br.first + br.second)
                }
                if (minBuf != Long.MAX_VALUE && minBuf > playerTimeMs) {
                    playerTimeMs = minBuf
                }
            }

            val gotBytes = (videoTrack?.totalBytes ?: 0L) + (audioTrack?.totalBytes ?: 0L)
            val estBytes = (videoTrack?.expectedBytes ?: 0L) + (audioTrack?.expectedBytes ?: 0L)
            val pct = if (estBytes > 0L) ((gotBytes * 100f) / estBytes).coerceIn(0f, 99f) else 0f
            onProgress(pct, String.format(Locale.US, "%.1f MB", gotBytes / (1024.0 * 1024.0)))

            if (gotNewSeg) {
                stalledIters = 0
            } else {
                stalledIters++
                if (stalledIters >= 6) {
                    val vDone = isTrackComplete(videoTrack)
                    val aDone = isTrackComplete(audioTrack)
                    if (allDone() || (vDone && aDone)) break
                    val vDesc = videoTrack?.let { "${it.trackedSegments.size}/${it.endSegmentNum}" } ?: "ok"
                    val aDesc = audioTrack?.let { "${it.trackedSegments.size}/${it.endSegmentNum}" } ?: "ok"
                    throw IllegalStateException("SABR stream stopped incomplete (v=$vDesc, a=$aDesc)")
                }
            }
        }

        if (!allDone() && (!isTrackComplete(videoTrack) || !isTrackComplete(audioTrack))) {
            val vDesc = videoTrack?.let { "${it.trackedSegments.size}/${it.endSegmentNum}" } ?: "ok"
            val aDesc = audioTrack?.let { "${it.trackedSegments.size}/${it.endSegmentNum}" } ?: "ok"
            throw IllegalStateException("SABR stream incomplete after $maxRequests requests (v=$vDesc, a=$aDesc)")
        }

        fun assembleToFile(tr: TrackState?, outFile: File?) {
            if (tr == null || outFile == null) return
            if (tr.segFiles.isEmpty()) throw IllegalStateException("SABR returned empty track")
            FileOutputStream(outFile).use { out ->
                if (tr.initWritten && tr.initFile.exists()) {
                    tr.initFile.inputStream().use { it.copyTo(out) }
                }
                for (sf in tr.segFiles.values) {
                    sf.inputStream().use { it.copyTo(out) }
                }
                out.flush()
            }
            runCatching { tr.segDir.deleteRecursively() }
        }

        assembleToFile(videoTrack, videoOutFile)
        assembleToFile(audioTrack, audioOutFile)
    }

    private fun nextFallbackUrl(urlStr: String): String? {
        return runCatching {
            val uri = Uri.parse(urlStr)
            val fbHost = uri.getQueryParameter("fallback_host")?.takeIf { it.isNotBlank() && it != uri.host }
            if (fbHost != null) {
                return@runCatching uri.buildUpon()
                    .authority(fbHost)
                    .clearQuery()
                    .apply {
                        for (k in uri.queryParameterNames) {
                            if (k != "fallback_host") appendQueryParameter(k, uri.getQueryParameter(k))
                        }
                    }.build().toString()
            }
            val fvip = uri.getQueryParameter("fvip") ?: return null
            val mn = uri.getQueryParameter("mn")?.split(",") ?: return null
            val fbCount = uri.getQueryParameter("fallback_count")?.toIntOrNull() ?: 0
            val nextIdx = fbCount + 1
            val nextMn = mn.getOrNull(nextIdx)?.takeIf { it.isNotBlank() } ?: return null
            val host = uri.host.orEmpty()
            val suffix = host.replace(Regex("^[^.]*"), "")
            val prefix = if (host.startsWith("rr")) "rr" else "r"
            uri.buildUpon()
                .authority("$prefix$fvip---$nextMn$suffix")
                .clearQuery()
                .apply {
                    for (k in uri.queryParameterNames) {
                        if (k != "fallback_count") appendQueryParameter(k, uri.getQueryParameter(k))
                    }
                    appendQueryParameter("fallback_count", nextIdx.toString())
                }.build().toString()
        }.getOrNull()
    }
}
