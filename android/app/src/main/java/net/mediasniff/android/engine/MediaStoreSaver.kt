package net.mediasniff.android.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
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
 * Copies finished files from app cacheDir into either a user-selected SAF folder (if configured &
 * still granted) or the default public Downloads/MediaSniff/<Playlist> folder.
 */
object MediaStoreSaver {
    private const val SUBFOLDER = "MediaSniff"

    fun saveToDownloads(
        context: Context,
        sourceFile: File,
        desiredFilename: String,
        subfolder: String? = null,
        customTreeUri: String? = null,
        customFolderLabel: String? = null
    ): SavedFileResult {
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

        val cleanSub = subfolder?.trim()?.takeIf { it.isNotBlank() }?.let {
            net.mediasniff.android.core.SmartName.sanitizeFolderName(it)
        }

        if (!customTreeUri.isNullOrBlank()) {
            saveViaSafTree(
                context = context,
                treeUriStr = customTreeUri,
                folderLabel = customFolderLabel.orEmpty().ifBlank { "Custom Folder" },
                sourceFile = sourceFile,
                filename = desiredFilename,
                mimeType = mimeType,
                subfolder = cleanSub
            )?.let { return it }
        }

        val relSubfolder = if (cleanSub != null) "$SUBFOLDER/$cleanSub" else SUBFOLDER
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, sourceFile, desiredFilename, mimeType, relSubfolder)
        } else {
            saveLegacy(context, sourceFile, desiredFilename, mimeType, relSubfolder)
        }
    }

    private fun saveViaSafTree(
        context: Context,
        treeUriStr: String,
        folderLabel: String,
        sourceFile: File,
        filename: String,
        mimeType: String,
        subfolder: String?
    ): SavedFileResult? {
        return runCatching {
            val resolver = context.contentResolver
            val treeUri = Uri.parse(treeUriStr)
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            var targetParentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)

            if (!subfolder.isNullOrBlank()) {
                val existingSub = findChildDocument(context, treeUri, rootDocId, subfolder)
                targetParentUri = existingSub ?: DocumentsContract.createDocument(
                    resolver,
                    targetParentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    subfolder
                ) ?: return null
            }

            val createdDocUri = DocumentsContract.createDocument(resolver, targetParentUri, mimeType, filename)
                ?: return null
            try {
                resolver.openOutputStream(createdDocUri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Failed to open SAF output stream")
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, createdDocUri) }
                throw e
            }

            val label = if (!subfolder.isNullOrBlank()) "$folderLabel/$subfolder/$filename" else "$folderLabel/$filename"
            SavedFileResult(
                uriString = createdDocUri.toString(),
                displayPath = label,
                sizeBytes = sourceFile.length()
            )
        }.getOrNull()
    }

    private fun findChildDocument(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        displayName: String
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1)
                    val mime = c.getString(2)
                    if (name == displayName && mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun saveViaMediaStore(
        context: Context,
        sourceFile: File,
        filename: String,
        mimeType: String,
        relSubfolder: String
    ): SavedFileResult {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$relSubfolder")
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
                displayPath = "Downloads/$relSubfolder/$filename",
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
        mimeType: String,
        relSubfolder: String
    ): SavedFileResult {
        val downloadsDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            relSubfolder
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
            displayPath = "Downloads/$relSubfolder/${target.name}",
            sizeBytes = target.length()
        )
    }
}
