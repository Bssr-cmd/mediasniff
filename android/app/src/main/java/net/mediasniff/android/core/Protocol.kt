package net.mediasniff.android.core

import android.net.Uri
import java.security.MessageDigest

/**
 * Port of shared/protocol.js — standardized error classification and deterministic media IDs.
 */
enum class ErrorType(val userMessage: String) {
    NATIVE_UNAVAILABLE("Download engine is not initialized."),
    PERMISSION_DENIED("Storage or notification permission not granted."),
    AUTH_FAILURE("Authentication failed or stream requires login."),
    DRM_PROTECTED("Media stream is encrypted or DRM-protected."),
    NETWORK_ERROR("Network connection error or request timed out."),
    CANCELLED("Download was cancelled by user."),
    UNKNOWN("Download failed.")
}

data class ClassifiedError(
    val type: ErrorType,
    val message: String,
    val rawDetail: String? = null
)

object Protocol {
    private val ESSENTIAL_PARAMS = setOf("v", "id", "list", "h", "itag")

    fun classifyError(errorMsg: String?, rawError: Throwable? = null): ClassifiedError {
        val text = "${errorMsg.orEmpty()} ${rawError?.message.orEmpty()}".lowercase()

        return when {
            "permission" in text || "not granted" in text ->
                ClassifiedError(ErrorType.PERMISSION_DENIED, ErrorType.PERMISSION_DENIED.userMessage, errorMsg)

            "not initialized" in text || "failed to initialize" in text ->
                ClassifiedError(ErrorType.NATIVE_UNAVAILABLE, ErrorType.NATIVE_UNAVAILABLE.userMessage, errorMsg)

            "401" in text || "unauthorized" in text || "sign in to confirm" in text ||
                "login" in text || "sign in" in text ||
                ("cookies" in text && "required" in text) ->
                ClassifiedError(ErrorType.AUTH_FAILURE, ErrorType.AUTH_FAILURE.userMessage, errorMsg)

            "403" in text || "forbidden" in text ->
                ClassifiedError(ErrorType.AUTH_FAILURE, "Stream blocked (HTTP 403) — tap Retry or yt-dlp.", errorMsg)

            "drm" in text || "sample-aes" in text || "widevine" in text || "playready" in text ||
                "fairplay" in text || "protected content" in text ->
                ClassifiedError(ErrorType.DRM_PROTECTED, ErrorType.DRM_PROTECTED.userMessage, errorMsg)

            "cancel" in text || "abort" in text || "interrupted" in text ->
                ClassifiedError(ErrorType.CANCELLED, ErrorType.CANCELLED.userMessage, errorMsg)

            "timeout" in text || "timed out" in text || "unable to resolve host" in text ||
                "econnrefused" in text || "network" in text || "socket" in text ||
                "ssl" in text && "handshake" in text ->
                ClassifiedError(ErrorType.NETWORK_ERROR, ErrorType.NETWORK_ERROR.userMessage, errorMsg)

            else ->
                ClassifiedError(ErrorType.UNKNOWN, errorMsg?.takeIf { it.isNotBlank() } ?: ErrorType.UNKNOWN.userMessage, errorMsg)
        }
    }

    fun generateMediaId(source: String, url: String): String {
        val canonical = try {
            val uri = Uri.parse(url)
            val kept = ESSENTIAL_PARAMS.mapNotNull { key ->
                uri.getQueryParameter(key)?.let { "$key=$it" }
            }.sorted().joinToString("&")
            val base = "${uri.scheme.orEmpty()}://${uri.host.orEmpty()}${uri.path.orEmpty()}"
            if (kept.isNotEmpty()) "$source|$base?$kept" else "$source|$base"
        } catch (_: Exception) {
            "$source|$url"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray())
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    fun extractFirstUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val regex = Regex("""https?://[^\s<>"'()]+""", RegexOption.IGNORE_CASE)
        return regex.find(text)?.value?.trimEnd('.', ',', ';', ')', ']')
    }
}
