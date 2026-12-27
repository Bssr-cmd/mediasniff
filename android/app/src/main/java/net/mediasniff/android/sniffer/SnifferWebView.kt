package net.mediasniff.android.sniffer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.data.MediaRegistry
import java.util.Locale

/**
 * Configures an Android WebView for media sniffing:
 * - Intercepts .m3u8 / .mpd / direct .mp4 / googlevideo requests via shouldInterceptRequest
 * - Injects adapted assets/inject.js at document start (with fallback on onPageStarted)
 * - Routes detected payloads to MediaRegistry via MediaSniffBridge
 */
object SnifferWebViewFactory {
    private val DIRECT_MEDIA_REGEX = Regex("""\.(mp4|webm|mkv|mov|mp3|m4a|aac)(\?|#|$)""", RegexOption.IGNORE_CASE)

    @SuppressLint("SetJavaScriptEnabled")
    fun create(
        context: Context,
        registry: MediaRegistry,
        onPageChanged: (url: String, title: String) -> Unit,
        onLoadingProgress: (Int) -> Unit
    ): WebView {
        val injectScript = runCatching {
            context.assets.open("inject.js").bufferedReader().use { it.readText() }
        }.getOrNull().orEmpty()

        return WebView(context).apply {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                loadWithOverviewMode = true
                useWideViewPort = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
                // Mobile Chrome UA improves YouTube/Instagram compatibility
                userAgentString = userAgentString.replace("; wv", "")
            }

            val bridge = MediaSniffBridge(
                registry = registry,
                currentPageUrl = { url },
                currentPageTitle = { title }
            )
            addJavascriptInterface(bridge, "MediaSniffBridge")

            val hasDocStartScript = injectScript.isNotBlank() &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            if (hasDocStartScript) {
                WebViewCompat.addDocumentStartJavaScript(this, injectScript, setOf("*"))
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    onLoadingProgress(newProgress)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val u = view?.url ?: return
                    onPageChanged(u, title.orEmpty())
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (!url.isNullOrBlank()) {
                        onPageChanged(url, view?.title.orEmpty())
                    }
                    if (!hasDocStartScript && injectScript.isNotBlank()) {
                        view?.evaluateJavascript(injectScript, null)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) {
                        onPageChanged(url, view?.title.orEmpty())
                    }
                    if (injectScript.isNotBlank()) {
                        view?.evaluateJavascript(injectScript, null)
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    val reqUrl = req.url?.toString().orEmpty()
                    if (reqUrl.startsWith("http")) {
                        inspectRequestUrl(
                            registry = registry,
                            requestUrl = reqUrl,
                            headers = req.requestHeaders.orEmpty(),
                            pageUrl = runCatching { view?.url }.getOrNull(),
                            pageTitle = runCatching { view?.title }.getOrNull()
                        )
                    }
                    return null
                }
            }
        }
    }

    fun triggerRescan(webView: WebView?) {
        webView?.evaluateJavascript(
            "if (window.__msTriggerScan) { window.__msTriggerScan(); }",
            null
        )
    }

    private fun inspectRequestUrl(
        registry: MediaRegistry,
        requestUrl: String,
        headers: Map<String, String>,
        pageUrl: String?,
        pageTitle: String?
    ) {
        val lower = requestUrl.lowercase(Locale.US)
        val cleanTitle = SmartName.cleanTitle(pageTitle).ifBlank { SmartName.hostname(pageUrl).ifBlank { "Untitled" } }

        val type = when {
            ".m3u8" in lower -> StreamType.HLS
            ".mpd" in lower -> StreamType.DASH
            "googlevideo.com/videoplayback" in lower -> {
                if (!pageUrl.isNullOrBlank() && ("youtube.com/watch" in pageUrl || "youtube.com/shorts/" in pageUrl)) {
                    registry.upsertStream(
                        DetectedStream(
                            id = Protocol.generateMediaId("youtube", pageUrl),
                            url = pageUrl,
                            pageUrl = pageUrl,
                            title = cleanTitle,
                            type = StreamType.YOUTUBE,
                            headers = headers.filterKeys { !it.equals("cookie", ignoreCase = true) },
                            formats = listOf(
                                FormatOption("video_1080", "1080p (Full HD)", "bestvideo[height<=1080]+bestaudio/best", height = 1080),
                                FormatOption("video_720", "720p (HD)", "bestvideo[height<=720]+bestaudio/best", height = 720),
                                FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true)
                            )
                        )
                    )
                }
                return
            }
            DIRECT_MEDIA_REGEX.containsMatchIn(lower) && "init" !in lower -> StreamType.DIRECT
            else -> return
        }

        val safeHeaders = headers.filterKeys { !it.equals("cookie", ignoreCase = true) }
        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId(type.name.lowercase(Locale.US), requestUrl),
                url = requestUrl,
                pageUrl = pageUrl,
                title = cleanTitle,
                type = type,
                headers = safeHeaders,
                formats = when (type) {
                    StreamType.DIRECT -> listOf(
                        FormatOption("direct", "Direct File", "best", ext = SmartName.inferExtension(requestUrl, type).removePrefix("."))
                    )
                    else -> listOf(
                        FormatOption("best", "Best Quality (${type.label} → MP4)", "bestvideo+bestaudio/best", ext = "mp4"),
                        FormatOption("video_1080", "1080p (Full HD)", "bestvideo[height<=1080]+bestaudio/best", height = 1080, ext = "mp4"),
                        FormatOption("video_720", "720p (HD)", "bestvideo[height<=720]+bestaudio/best", height = 720, ext = "mp4"),
                        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true)
                    )
                }
            )
        )
    }
}
