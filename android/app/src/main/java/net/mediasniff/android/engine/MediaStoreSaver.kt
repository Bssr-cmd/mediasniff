package net.mediasniff.android.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

data class SavedFileResult(
    val uriString: String,
    val displayPath: String,
    val sizeBytes: Long
)

/**
 * Copies finished files from app cacheDir into the user's public Downloads/MediaSniff folder
 * using MediaStore (Android 10+ Scoped Storage) or legacy Downloads dir (API 24-28).
 */
object MediaStoreSaver {
    private const val SUBFOLDER = "MediaSniff"

    fun saveToDownloads(context: Context, sourceFile: File, desiredFilename: String): SavedFileResult {
        val ext = desiredFilename.substringAfterLast('.', sourceFile.extension.ifBlank { "mp4" })
            .lowercase(Locale.US)
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: when (ext) {
                "mp4" -> "video/mp4"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "m4a" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                "opus" -> "audio/ogg"
                else -> "application/octet-stream"
            }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, sourceFile, desiredFilename, mimeType)
        } else {
            saveLegacy(context, sourceFile, desiredFilename, mimeType)
        }
    }

    private fun saveViaMediaStore(
        context: Context,
        sourceFile: File,
        filename: String,
        mimeType: String
    ): SavedFileResult {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Unable to create entry in Downloads folder.")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: throw IllegalStateException("Failed to open output stream for $uri")

            val publish = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)

            return SavedFileResult(
                uriString = uri.toString(),
                displayPath = "Downloads/$SUBFOLDER/$filename",
                sizeBytes = sourceFile.length()
            )
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        context: Context,
        sourceFile: File,
        filename: String,
        mimeType: String
    ): SavedFileResult {
        val downloadsDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            SUBFOLDER
        ).apply { mkdirs() }

        var target = File(downloadsDir, filename)
        if (target.exists()) {
            val stem = filename.substringBeforeLast('.')
            val ext = filename.substringAfterLast('.', "mp4")
            target = File(downloadsDir, "${stem}_${System.currentTimeMillis() % 10000}.$ext")
        }

        FileInputStream(sourceFile).use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }

        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType), null)
        return SavedFileResult(
            uriString = Uri.fromFile(target).toString(),
            displayPath = "Downloads/$SUBFOLDER/${target.name}",
            sizeBytes = target.length()
        )
    }
}
