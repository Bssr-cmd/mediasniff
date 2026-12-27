package net.mediasniff.android.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/**
 * On-device lossless container muxer / transmuxer replacing desktop WASMMuxer.
 * Primary: runs bundled libffmpeg.so with proper AAC ADTS-to-ASC bitstream filter (-bsf:a aac_adtstoasc)
 * so MPEG-TS / ADTS HLS streams never lose audio when remuxed to MP4.
 * Fallback: uses Android MediaExtractor + MediaMuxer for ISO BMFF MP4 + M4A tracks.
 */
class OnDeviceMuxer(private val context: Context) {

    fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File?,
        outputFile: File,
        audioOnly: Boolean = false,
        audioExt: String = "m4a"
    ): File {
        if (audioOnly) {
            val targetAudio = audioFile ?: videoFile
            return extractAudio(targetAudio, outputFile, audioExt)
        }

        if (audioFile == null) {
            val isTsOrAac = videoFile.extension.equals("ts", ignoreCase = true) ||
                videoFile.extension.equals("aac", ignoreCase = true)

            if (isTsOrAac) {
                // 1a. MPEG-TS with ADTS AAC -> MP4 needs aac_adtstoasc so audio isn't dropped
                if (runFfmpeg(
                        listOf(
                            "-y", "-i", videoFile.absolutePath,
                            "-c", "copy", "-bsf:a", "aac_adtstoasc",
                            "-movflags", "+faststart", outputFile.absolutePath
                        )
                    ) && outputFile.exists() && outputFile.length() > 1024L
                ) {
                    return outputFile
                }
                // 1b. Re-encode audio to AAC if TS audio was MP3/AC3/unexpected
                if (runFfmpeg(
                        listOf(
                            "-y", "-i", videoFile.absolutePath,
                            "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
                            "-movflags", "+faststart", outputFile.absolutePath
                        )
                    ) && outputFile.exists() && outputFile.length() > 1024L
                ) {
                    return outputFile
                }
            }

            // Standard MP4 / single-stream remux
            if (runFfmpeg(
                    listOf(
                        "-y", "-i", videoFile.absolutePath,
                        "-c", "copy", "-movflags", "+faststart", outputFile.absolutePath
                    )
                ) && outputFile.exists() && outputFile.length() > 1024L
            ) {
                return outputFile
            }
            if (videoFile.extension.equals("mp4", ignoreCase = true)) {
                videoFile.copyTo(outputFile, overwrite = true)
                return outputFile
            }
            throw IllegalStateException("Failed to convert ${videoFile.extension} stream to MP4")
        }

        // 1. Primary: FFmpeg lossless mux (with aac_adtstoasc if audio is TS/ADTS)
        val audioNeedsAdts = audioFile.extension.equals("aac", ignoreCase = true) ||
            audioFile.extension.equals("ts", ignoreCase = true)
        val ffmpegArgs = buildList {
            addAll(listOf("-y", "-i", videoFile.absolutePath, "-i", audioFile.absolutePath))
            addAll(listOf("-map", "0:v:0", "-map", "1:a:0", "-c:v", "copy", "-c:a", "copy"))
            if (audioNeedsAdts) {
                addAll(listOf("-bsf:a", "aac_adtstoasc"))
            }
            addAll(listOf("-shortest", "-movflags", "+faststart", outputFile.absolutePath))
        }
        if (runFfmpeg(ffmpegArgs) && outputFile.exists() && outputFile.length() > 1024L) {
            return outputFile
        }

        // 2. Fallback: FFmpeg re-encode audio to AAC if codec/container mismatch
        val fallbackFfmpegArgs = listOf(
            "-y",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-map", "0:v:0",
            "-map", "1:a:0",
            "-c:v", "copy",
            "-c:a", "aac",
            "-b:a", "192k",
            "-shortest",
            "-movflags", "+faststart",
            outputFile.absolutePath
        )
        if (runFfmpeg(fallbackFfmpegArgs) && outputFile.exists() && outputFile.length() > 1024L) {
            return outputFile
        }

        // 3. Fallback: Native Android MediaExtractor + MediaMuxer
        if (muxWithAndroidMediaMuxer(videoFile, audioFile, outputFile)) {
            return outputFile
        }

        throw IllegalStateException("On-device muxer failed to combine video and audio streams")
    }

    private fun extractAudio(source: File, outputFile: File, audioExt: String): File {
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
        if (runFfmpeg(args) && outputFile.exists() && outputFile.length() > 512L) {
            return outputFile
        }
        val aacReencode = listOf("-y", "-i", source.absolutePath, "-vn", "-c:a", "aac", "-b:a", "192k", outputFile.absolutePath)
        if (runFfmpeg(aacReencode) && outputFile.exists() && outputFile.length() > 512L) {
            return outputFile
        }
        source.copyTo(outputFile, overwrite = true)
        return outputFile
    }

    private fun runFfmpeg(args: List<String>): Boolean {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val ffmpegBin = File(nativeLibDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) return false

        val noBackupBase = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val libPaths = listOf(
            nativeLibDir,
            File(noBackupBase, "ffmpeg/usr/lib").absolutePath,
            File(noBackupBase, "python/usr/lib").absolutePath
        ).filter { File(it).exists() }.joinToString(":")

        return try {
            val pb = ProcessBuilder(listOf(ffmpegBin.absolutePath) + args)
            pb.redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = libPaths
            val proc = pb.start()
            proc.inputStream.bufferedReader().use { it.readText() }
            val finished = proc.waitFor(120, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else {
                proc.exitValue() == 0
            }
        } catch (_: Exception) {
            false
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
