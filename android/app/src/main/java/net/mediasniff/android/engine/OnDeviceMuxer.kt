package net.mediasniff.android.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.yausername.ffmpeg.FFmpeg
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device lossless container muxer / transmuxer replacing desktop WASMMuxer.
 * Primary: runs bundled libffmpeg.so with proper AAC ADTS-to-ASC bitstream filter (-bsf:a aac_adtstoasc)
 * and generous timeout/buffering for large (>1 GB) HLS/DASH videos.
 * Fallback: uses Android MediaExtractor + MediaMuxer for ISO BMFF MP4 + M4A tracks.
 */
class OnDeviceMuxer(private val context: Context) {
    data class MuxAudioTrack(
        val file: File,
        val language: String = "und",
        val title: String = "Audio"
    )

    data class MuxSubtitleTrack(
        val file: File,
        val language: String = "und",
        val title: String = "Subtitle"
    )

    companion object {
        private val ISO_639_1_TO_2 = mapOf(
            "en" to "eng", "hi" to "hin", "ta" to "tam", "te" to "tel", "ml" to "mal",
            "kn" to "kan", "bn" to "ben", "mr" to "mar", "gu" to "guj", "pa" to "pan",
            "ur" to "urd", "es" to "spa", "fr" to "fre", "de" to "ger", "it" to "ita",
            "pt" to "por", "ru" to "rus", "ja" to "jpn", "ko" to "kor", "zh" to "chi",
            "ar" to "ara", "tr" to "tur", "vi" to "vie", "th" to "tha", "id" to "ind",
            "ms" to "may", "nl" to "dut", "pl" to "pol", "uk" to "ukr", "sv" to "swe",
            "no" to "nor", "da" to "dan", "fi" to "fin", "cs" to "ces", "el" to "ell",
            "he" to "heb", "ro" to "rum", "hu" to "hun", "bg" to "bul", "hr" to "hrv",
            "sr" to "srp", "sk" to "slo", "sl" to "slv", "lt" to "lit", "lv" to "lav",
            "et" to "est"
        )

        fun toMatroskaLang(lang: String?): String {
            if (lang.isNullOrBlank()) return "und"
            val base = lang.trim().lowercase(java.util.Locale.US).split('-', '_')[0]
            return ISO_639_1_TO_2[base]
                ?: if (base.length == 3 && base.all { it in 'a'..'z' }) base else "und"
        }
    }

    @Volatile
    private var lastFfmpegStderr: String = ""

    fun muxMkv(
        videoFile: File,
        audioTracks: List<MuxAudioTrack>,
        subtitleTracks: List<MuxSubtitleTrack>,
        outputFile: File,
        cancelFlag: AtomicBoolean? = null
    ): File {
        fun buildArgs(audioCodecArgs: List<String>, subCodec: String?, includeSubs: Boolean): List<String> {
            val subs = if (includeSubs) subtitleTracks.filter { it.file.exists() && it.file.length() > 8L } else emptyList()
            return buildList {
                addAll(
                    listOf(
                        "-y",
                        "-probesize", "50M",
                        "-analyzeduration", "50M",
                        "-fflags", "+genpts+discardcorrupt",
                        "-err_detect", "ignore_err",
                        "-ignore_unknown",
                        "-i", videoFile.absolutePath
                    )
                )
                audioTracks.forEach { aud ->
                    addAll(listOf("-i", aud.file.absolutePath))
                }
                subs.forEach { sub ->
                    addAll(listOf("-i", sub.file.absolutePath))
                }

                addAll(listOf("-map", "0:v:0"))
                audioTracks.forEachIndexed { idx, _ ->
                    addAll(listOf("-map", "${idx + 1}:a:0?"))
                }
                subs.forEachIndexed { idx, _ ->
                    addAll(listOf("-map", "${1 + audioTracks.size + idx}:s:0?"))
                }

                addAll(listOf("-c:v", "copy"))
                addAll(audioCodecArgs)
                if (subs.isNotEmpty() && subCodec != null) {
                    addAll(listOf("-c:s", subCodec))
                }

                audioTracks.forEachIndexed { idx, aud ->
                    val iso = toMatroskaLang(aud.language)
                    addAll(listOf("-metadata:s:a:$idx", "language=$iso"))
                    if (aud.title.isNotBlank()) {
                        addAll(listOf("-metadata:s:a:$idx", "title=${aud.title}"))
                    }
                    addAll(listOf("-disposition:a:$idx", if (idx == 0) "default" else "0"))
                }
                subs.forEachIndexed { idx, sub ->
                    val iso = toMatroskaLang(sub.language)
                    addAll(listOf("-metadata:s:s:$idx", "language=$iso"))
                    if (sub.title.isNotBlank()) {
                        addAll(listOf("-metadata:s:s:$idx", "title=${sub.title}"))
                    }
                    addAll(listOf("-disposition:s:$idx", "0"))
                }

                addAll(listOf("-max_muxing_queue_size", "4096", "-avoid_negative_ts", "make_zero"))
                addAll(listOf("-f", "matroska", outputFile.absolutePath))
            }
        }

        val attempts = buildList {
            if (subtitleTracks.isNotEmpty()) {
                add(buildArgs(listOf("-c:a", "copy"), "srt", includeSubs = true))
                add(buildArgs(listOf("-c:a", "copy"), "copy", includeSubs = true))
                add(buildArgs(listOf("-c:a", "aac", "-b:a", "192k"), "srt", includeSubs = true))
            }
            add(buildArgs(listOf("-c:a", "copy"), null, includeSubs = false))
            add(buildArgs(listOf("-c:a", "aac", "-b:a", "192k"), null, includeSubs = false))
        }

        for (args in attempts) {
            runCatching { outputFile.delete() }
            if (runFfmpeg(args, cancelFlag) && outputFile.exists() && outputFile.length() > 1024L) {
                cleanupTempInputs(videoFile, null, outputFile)
                audioTracks.forEach { if (it.file.absolutePath != outputFile.absolutePath) runCatching { it.file.delete() } }
                subtitleTracks.forEach { if (it.file.absolutePath != outputFile.absolutePath) runCatching { it.file.delete() } }
                return outputFile
            }
        }

        val errNote = lastFfmpegStderr.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        throw IllegalStateException("On-device MKV muxer failed$errNote")
    }

    fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File?,
        outputFile: File,
        audioOnly: Boolean = false,
        audioExt: String = "m4a",
        cancelFlag: AtomicBoolean? = null
    ): File {
        if (audioOnly) {
            val targetAudio = audioFile ?: videoFile
            return extractAudio(targetAudio, outputFile, audioExt, cancelFlag).also {
                cleanupTempInputs(videoFile, audioFile, it)
            }
        }

        if (outputFile.extension.equals("mkv", ignoreCase = true)) {
            val auds = if (audioFile != null) listOf(MuxAudioTrack(audioFile)) else emptyList()
            return muxMkv(videoFile, auds, emptyList(), outputFile, cancelFlag)
        }

        val totalInputBytes = videoFile.length() + (audioFile?.length() ?: 0L)
        val isMp4Out = !outputFile.extension.equals("webm", ignoreCase = true)
        val fastStartFlags = if (isMp4Out && totalInputBytes <= 150L * 1024L * 1024L) {
            listOf("-movflags", "+faststart")
        } else {
            emptyList()
        }

        if (audioFile == null) {
            return remuxSingleInput(videoFile, outputFile, fastStartFlags, cancelFlag).also {
                cleanupTempInputs(videoFile, null, it)
            }
        }

        // 1a. Primary: FFmpeg lossless mux (with aac_adtstoasc ONLY when audio is genuinely ADTS/MPEG-TS, never fMP4)
        val audioHeaderKind = detectContainerHeader(audioFile)
        val audioNeedsAdts = audioHeaderKind == ContainerKind.ADTS ||
            audioHeaderKind == ContainerKind.MPEG_TS ||
            (audioHeaderKind == ContainerKind.UNKNOWN &&
                (audioFile.extension.equals("aac", ignoreCase = true) ||
                    audioFile.extension.equals("ts", ignoreCase = true)))

        val baseInputArgs = listOf(
            "-y",
            "-probesize", "50M",
            "-analyzeduration", "50M",
            "-fflags", "+genpts+discardcorrupt",
            "-err_detect", "ignore_err",
            "-ignore_unknown",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-map", "0:v:0",
            "-map", "1:a:0"
        )
        val tailMuxArgs = listOf("-max_muxing_queue_size", "4096", "-avoid_negative_ts", "make_zero") +
            fastStartFlags + listOf(outputFile.absolutePath)

        val ffmpegArgs = buildList {
            addAll(baseInputArgs)
            addAll(listOf("-c:v", "copy", "-c:a", "copy"))
            if (audioNeedsAdts) {
                addAll(listOf("-bsf:a", "aac_adtstoasc"))
            }
            addAll(tailMuxArgs)
        }
        runCatching { outputFile.delete() }
        if (runFfmpeg(ffmpegArgs, cancelFlag) && outputFile.exists() && outputFile.length() > 1024L) {
            cleanupTempInputs(videoFile, audioFile, outputFile)
            return outputFile
        }

        // 1b. Retry lossless copy without ADTS BSF
        if (audioNeedsAdts) {
            runCatching { outputFile.delete() }
            val noBsfArgs = baseInputArgs + listOf("-c:v", "copy", "-c:a", "copy") + tailMuxArgs
            if (runFfmpeg(noBsfArgs, cancelFlag) && outputFile.exists() && outputFile.length() > 1024L) {
                cleanupTempInputs(videoFile, audioFile, outputFile)
                return outputFile
            }
        }

        // 2. Fallback: FFmpeg re-encode audio to AAC (handling optional stream indexes via 0:v:0? / 1:a:0?)
        runCatching { outputFile.delete() }
        val fallbackFfmpegArgs = baseInputArgs + listOf("-c:v", "copy", "-c:a", "aac", "-b:a", "192k") + tailMuxArgs
        if (runFfmpeg(fallbackFfmpegArgs, cancelFlag) && outputFile.exists() && outputFile.length() > 1024L) {
            cleanupTempInputs(videoFile, audioFile, outputFile)
            return outputFile
        }

        // 2b. Fallback: Flexible stream mapping + error resilience for unusual/mixed audio codecs
        runCatching { outputFile.delete() }
        val flexMapArgs = listOf(
            "-y",
            "-probesize", "50M",
            "-analyzeduration", "50M",
            "-fflags", "+genpts+discardcorrupt",
            "-err_detect", "ignore_err",
            "-ignore_unknown",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-map", "0:v",
            "-map", "1:a",
            "-c:v", "copy",
            "-c:a", "aac",
            "-b:a", "192k",
            "-shortest"
        ) + tailMuxArgs
        if (runFfmpeg(flexMapArgs, cancelFlag) && outputFile.exists() && outputFile.length() > 1024L) {
            cleanupTempInputs(videoFile, audioFile, outputFile)
            return outputFile
        }

        // 3. Fallback: Native Android MediaExtractor + MediaMuxer
        runCatching { outputFile.delete() }
        if (muxWithAndroidMediaMuxer(videoFile, audioFile, outputFile)) {
            cleanupTempInputs(videoFile, audioFile, outputFile)
            return outputFile
        }

        // 4. Fallback: Only remux videoFile alone if videoFile ITSELF already contains an embedded audio track
        if (hasEmbeddedAudioTrack(videoFile)) {
            runCatching {
                remuxSingleInput(videoFile, outputFile, fastStartFlags, cancelFlag)
            }.getOrNull()?.let { res ->
                cleanupTempInputs(videoFile, audioFile, res)
                return res
            }
        }

        val errNote = lastFfmpegStderr.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        throw IllegalStateException("On-device muxer failed to combine video and audio streams$errNote")
    }

    private enum class ContainerKind { MPEG_TS, ISOBMFF, ADTS, UNKNOWN }

    private fun detectContainerHeader(file: File): ContainerKind {
        return runCatching {
            file.inputStream().use { inp ->
                val buf = ByteArray(16)
                val n = inp.read(buf)
                if (n < 4) return ContainerKind.UNKNOWN
                if ((buf[0].toInt() and 0xFF) == 0x47) return ContainerKind.MPEG_TS
                if (n >= 8) {
                    val box = String(buf, 4, 4, Charsets.US_ASCII)
                    if (box == "ftyp" || box == "styp" || box == "moof" || box == "sidx") {
                        return ContainerKind.ISOBMFF
                    }
                }
                if ((buf[0].toInt() and 0xFF) == 0xFF && (buf[1].toInt() and 0xF6) == 0xF0) {
                    return ContainerKind.ADTS
                }
                ContainerKind.UNKNOWN
            }
        }.getOrDefault(ContainerKind.UNKNOWN)
    }

    private fun hasEmbeddedAudioTrack(file: File): Boolean {
        val ext = MediaExtractor()
        return try {
            ext.setDataSource(file.absolutePath)
            (0 until ext.trackCount).any { idx ->
                ext.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
        } catch (_: Exception) {
            false
        } finally {
            runCatching { ext.release() }
        }
    }

    private fun remuxSingleInput(
        videoFile: File,
        outputFile: File,
        fastStartFlags: List<String>,
        cancelFlag: AtomicBoolean?
    ): File {
        val isTsOrAac = videoFile.extension.equals("ts", ignoreCase = true) ||
            videoFile.extension.equals("aac", ignoreCase = true)
        val preFlags = listOf(
            "-y", "-probesize", "50M", "-analyzeduration", "50M",
            "-fflags", "+genpts+discardcorrupt", "-err_detect", "ignore_err", "-ignore_unknown",
            "-i", videoFile.absolutePath
        )
        val postFlags = listOf("-max_muxing_queue_size", "4096", "-avoid_negative_ts", "make_zero") +
            fastStartFlags + listOf(outputFile.absolutePath)

        if (isTsOrAac) {
            runCatching { outputFile.delete() }
            if (runFfmpeg(preFlags + listOf("-c", "copy", "-bsf:a", "aac_adtstoasc") + postFlags, cancelFlag) &&
                outputFile.exists() && outputFile.length() > 1024L
            ) {
                return outputFile
            }
            runCatching { outputFile.delete() }
            if (runFfmpeg(preFlags + listOf("-c:v", "copy", "-c:a", "aac", "-b:a", "192k") + postFlags, cancelFlag) &&
                outputFile.exists() && outputFile.length() > 1024L
            ) {
                return outputFile
            }
        }

        runCatching { outputFile.delete() }
        if (runFfmpeg(preFlags + listOf("-c", "copy") + postFlags, cancelFlag) &&
            outputFile.exists() && outputFile.length() > 1024L
        ) {
            return outputFile
        }
        if (videoFile.extension.equals("mp4", ignoreCase = true)) {
            videoFile.copyTo(outputFile, overwrite = true)
            return outputFile
        }
        val errNote = lastFfmpegStderr.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        throw IllegalStateException("Failed to convert ${videoFile.extension} stream to MP4$errNote")
    }

    private fun cleanupTempInputs(videoFile: File, audioFile: File?, outputFile: File) {
        if (videoFile.absolutePath != outputFile.absolutePath) {
            runCatching { videoFile.delete() }
        }
        if (audioFile != null && audioFile.absolutePath != outputFile.absolutePath) {
            runCatching { audioFile.delete() }
        }
    }

    private fun extractAudio(
        source: File,
        outputFile: File,
        audioExt: String,
        cancelFlag: AtomicBoolean? = null
    ): File {
        val ext = audioExt.lowercase()
        val args = when (ext) {
            "mp3" -> listOf("-y", "-i", source.absolutePath, "-vn", "-c:a", "libmp3lame", "-q:a", "2", outputFile.absolutePath)
            "opus" -> listOf("-y", "-i", source.absolutePath, "-vn", "-c:a", "libopus", "-b:a", "160k", outputFile.absolutePath)
            else -> buildList {
                addAll(listOf("-y", "-i", source.absolutePath, "-vn", "-c:a", "copy"))
                if (source.extension.equals("ts", ignoreCase = true) || source.extension.equals("aac", ignoreCase = true)) {
                    addAll(listOf("-bsf:a", "aac_adtstoasc"))
                }
                add(outputFile.absolutePath)
            }
        }
        runCatching { outputFile.delete() }
        if (runFfmpeg(args, cancelFlag) && outputFile.exists() && outputFile.length() > 512L) {
            return outputFile
        }
        runCatching { outputFile.delete() }
        val aacReencode = listOf("-y", "-i", source.absolutePath, "-vn", "-c:a", "aac", "-b:a", "192k", outputFile.absolutePath)
        if (runFfmpeg(aacReencode, cancelFlag) && outputFile.exists() && outputFile.length() > 512L) {
            return outputFile
        }
        source.copyTo(outputFile, overwrite = true)
        return outputFile
    }

    /**
     * Embeds album cover artwork (converted to JPEG if WebP/PNG) into M4A/MP4/MP3/AAC audio files.
     * Falls back cleanly to the original audio file if container artwork attachment is unsupported.
     */
    fun embedAudioArtwork(
        audioFile: File,
        artworkFile: File,
        workDir: File,
        title: String? = null,
        cancelFlag: AtomicBoolean? = null
    ): File {
        if (!audioFile.exists() || !artworkFile.exists() || artworkFile.length() < 512L) {
            return audioFile
        }
        val ext = audioFile.extension.lowercase(java.util.Locale.US)
        if (ext !in setOf("mp3", "m4a", "mp4", "aac")) {
            return audioFile
        }

        // Convert cover image cleanly to baseline JPEG so Android players & MP4/ID3 muxers accept WebP/PNG thumbs
        val jpegCover = File(workDir, "cover_norm.jpg")
        runCatching { jpegCover.delete() }
        val imgSource = if (runFfmpeg(
                listOf("-y", "-i", artworkFile.absolutePath, "-vf", "scale='min(720,iw)':-2", "-frames:v", "1", "-q:v", "3", jpegCover.absolutePath),
                cancelFlag
            ) && jpegCover.exists() && jpegCover.length() > 512L
        ) {
            jpegCover
        } else {
            artworkFile
        }

        val outExt = if (ext == "aac") "m4a" else ext
        val outFile = File(workDir, "art_embedded.$outExt")
        val cleanTitle = title?.trim()?.takeIf { it.isNotBlank() }

        val attempts: List<List<String>> = when (outExt) {
            "mp3" -> listOf(
                buildList {
                    addAll(listOf("-y", "-i", audioFile.absolutePath, "-i", imgSource.absolutePath))
                    addAll(listOf("-map", "0:a:0", "-map", "1:v:0", "-c:a", "copy", "-c:v", "copy"))
                    addAll(listOf("-id3v2_version", "3", "-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)"))
                    if (cleanTitle != null) addAll(listOf("-metadata", "title=$cleanTitle"))
                    add(outFile.absolutePath)
                },
                buildList {
                    addAll(listOf("-y", "-i", audioFile.absolutePath, "-i", imgSource.absolutePath))
                    addAll(listOf("-map", "0:a:0", "-map", "1:v:0", "-c:a", "copy", "-c:v", "mjpeg"))
                    addAll(listOf("-id3v2_version", "3", outFile.absolutePath))
                }
            )
            else -> listOf(
                buildList {
                    addAll(listOf("-y", "-i", audioFile.absolutePath, "-i", imgSource.absolutePath))
                    addAll(listOf("-map", "0:a:0", "-map", "1:v:0", "-c:a", "copy", "-c:v", "copy", "-disposition:v:0", "attached_pic"))
                    if (cleanTitle != null) addAll(listOf("-metadata", "title=$cleanTitle"))
                    addAll(listOf("-f", "ipod", outFile.absolutePath))
                },
                buildList {
                    addAll(listOf("-y", "-i", audioFile.absolutePath, "-i", imgSource.absolutePath))
                    addAll(listOf("-map", "0:a:0", "-map", "1:v:0", "-c:a", "copy", "-c:v", "mjpeg", "-disposition:v:0", "attached_pic"))
                    if (cleanTitle != null) addAll(listOf("-metadata", "title=$cleanTitle"))
                    addAll(listOf("-f", "mp4", outFile.absolutePath))
                },
                buildList {
                    addAll(listOf("-y", "-i", audioFile.absolutePath, "-i", imgSource.absolutePath))
                    addAll(listOf("-map", "0:a:0", "-map", "1:v:0", "-c:a", "aac", "-b:a", "192k", "-c:v", "mjpeg", "-disposition:v:0", "attached_pic"))
                    if (cleanTitle != null) addAll(listOf("-metadata", "title=$cleanTitle"))
                    addAll(listOf("-f", "mp4", outFile.absolutePath))
                }
            )
        }

        for (args in attempts) {
            runCatching { outFile.delete() }
            if (runFfmpeg(args, cancelFlag) && outFile.exists() && outFile.length() > 1024L) {
                runCatching { jpegCover.delete() }
                if (audioFile.absolutePath != outFile.absolutePath) {
                    runCatching { audioFile.delete() }
                }
                return outFile
            }
        }
        runCatching { jpegCover.delete() }
        runCatching { outFile.delete() }
        return audioFile
    }

    private fun runFfmpeg(args: List<String>, cancelFlag: AtomicBoolean? = null): Boolean {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val ffmpegBin = File(nativeLibDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            lastFfmpegStderr = "libffmpeg.so missing"
            return false
        }

        val noBackupBase = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val ffmpegLibDir = File(noBackupBase, "ffmpeg/usr/lib")
        val requiredSo = File(ffmpegLibDir, "libavdevice.so.61")
        if (!requiredSo.exists()) {
            // Ensure FFmpeg shared libraries from libffmpeg.zip.so are unpacked before executing libffmpeg.so
            synchronized(OnDeviceMuxer::class.java) {
                if (!requiredSo.exists()) {
                    runCatching { FFmpeg.getInstance().init(context) }
                }
            }
        }
        val libPaths = listOf(
            ffmpegLibDir.absolutePath,
            nativeLibDir,
            File(noBackupBase, "python/usr/lib").absolutePath
        ).filter { File(it).exists() }.joinToString(":")

        val tailLines = ArrayDeque<String>(6)
        try {
            val pb = ProcessBuilder(listOf(ffmpegBin.absolutePath) + args)
            pb.redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = libPaths
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            val proc = pb.start()
            val drainThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            if (line.isNotBlank()) {
                                synchronized(tailLines) {
                                    if (tailLines.size >= 5) tailLines.removeFirst()
                                    tailLines.addLast(line.trim())
                                }
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            val deadlineMs = System.currentTimeMillis() + 20 * 60 * 1000L
            while (true) {
                if (cancelFlag?.get() == true) {
                    proc.destroyForcibly()
                    return false
                }
                if (proc.waitFor(250, TimeUnit.MILLISECONDS)) {
                    drainThread.join(1000)
                    val ok = proc.exitValue() == 0
                    if (!ok) {
                        synchronized(tailLines) {
                            lastFfmpegStderr = tailLines.joinToString(" | ").take(200)
                        }
                    }
                    return ok
                }
                if (System.currentTimeMillis() > deadlineMs) {
                    proc.destroyForcibly()
                    lastFfmpegStderr = "ffmpeg timeout after 20m"
                    return false
                }
            }
        } catch (e: Exception) {
            lastFfmpegStderr = e.message?.take(120) ?: "exec error"
            return false
        }
    }

    private fun muxWithAndroidMediaMuxer(videoFile: File, audioFile: File, outputFile: File): Boolean {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val vTrackIndex = findTrack(videoExtractor, "video/") ?: return false
            val aTrackIndex = findTrack(audioExtractor, "audio/") ?: return false

            videoExtractor.selectTrack(vTrackIndex)
            audioExtractor.selectTrack(aTrackIndex)

            val vFormat: MediaFormat = videoExtractor.getTrackFormat(vTrackIndex)
            val aFormat: MediaFormat = audioExtractor.getTrackFormat(aTrackIndex)

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVideoTrack = muxer.addTrack(vFormat)
            val outAudioTrack = muxer.addTrack(aFormat)
            muxer.start()

            copySamples(videoExtractor, muxer, outVideoTrack)
            copySamples(audioExtractor, muxer, outAudioTrack)
            true
        } catch (_: Exception) {
            runCatching { outputFile.delete() }
            false
        } finally {
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) return i
        }
        return null
    }

    private fun copySamples(extractor: MediaExtractor, muxer: MediaMuxer, outTrack: Int) {
        val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(outTrack, buffer, info)
            extractor.advance()
        }
    }
}
