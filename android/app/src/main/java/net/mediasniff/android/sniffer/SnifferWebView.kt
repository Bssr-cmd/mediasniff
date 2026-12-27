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
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.data.MediaRegistry
import java.util.Locale

/**
 * Sniffer WebView matching desktop service-worker.js + content.js + inject.js:
 * - Resets cachedTitle on new page navigation so old page titles never leak
 * - Retroactively updates placeholder stream titles when WebChromeClient receives the real page title
 * - Never wipes Instagram/SPA items on history.replaceState
 * - Automatically upgrades vod-adaptive*.vimeocdn.com chunks to master.json / master.m3u8
 * - Supports Desktop vs Mobile User-Agent switching
 */
object SnifferWebViewFactory {
    private val DIRECT_MEDIA_REGEX = Regex("""\.(mp4|webm|mkv|mov|mp3|m4a|aac)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    class Holder(val webView: WebView, private val defaultMobileUa: String) {
        fun setDesktopMode(enabled: Boolean) {
            webView.settings.userAgentString = if (enabled) DESKTOP_UA else defaultMobileUa
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = true
            webView.settings.layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
            webView.settings.textZoom = 100
            webView.setInitialScale(0) // Fit wide desktop pages inside the screen width
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun create(
        context: Context,
        registry: MediaRegistry,
        initialDesktopMode: Boolean,
        onPageChanged: (url: String, title: String) -> Unit,
        onLoadingProgress: (Int) -> Unit
    ): Holder {
        val injectScript = runCatching {
            context.assets.open("inject.js").bufferedReader().use { it.readText() }
        }.getOrNull().orEmpty()

        // Main-thread updated volatile snapshots so IO-thread shouldInterceptRequest never throws CalledFromWrongThreadException
        var cachedUrl: String? = null
        var cachedTitle: String? = null
        var defaultMobileUa = ""
        var cachedUa = ""

        val webView = WebView(context).apply {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            defaultMobileUa = settings.userAgentString.replace("; wv", "")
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
                layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
                textZoom = 100
                userAgentString = if (initialDesktopMode) DESKTOP_UA else defaultMobileUa
                cachedUa = userAgentString
            }
            setInitialScale(0)

            val bridge = MediaSniffBridge(
                registry = registry,
                currentPageUrl = { cachedUrl },
                currentPageTitle = { cachedTitle }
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
                    if (!title.isNullOrBlank()) {
                        cachedTitle = title
                        registry.onPageTitleReceived(cachedUrl, title)
                    }
                    val u = view?.url ?: return
                    cachedUrl = u
                    onPageChanged(u, cachedTitle.orEmpty())
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (!url.isNullOrBlank()) {
                        cachedUrl = url
                        cachedTitle = null // Never leak previous site's title into the new page
                        registry.onPageNavigated(url, isFullPageLoad = true)
                        onPageChanged(url, "")
                    }
                    if (!hasDocStartScript && injectScript.isNotBlank()) {
                        view?.evaluateJavascript(injectScript, null)
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (!url.isNullOrBlank() && !isReload) {
                        cachedUrl = url
                        registry.onPageNavigated(url, isFullPageLoad = false)
                        val t = view?.title?.takeIf { it.isNotBlank() }
                        if (t != null) {
                            cachedTitle = t
                            registry.onPageTitleReceived(url, t)
                        }
                        onPageChanged(url, cachedTitle.orEmpty())
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) {
                        cachedUrl = url
                        val t = view?.title?.takeIf { it.isNotBlank() }
                        if (t != null) {
                            cachedTitle = t
                            registry.onPageTitleReceived(url, t)
                        }
                        onPageChanged(url, cachedTitle.orEmpty())
                    }
                    if (injectScript.isNotBlank()) {
                        view?.evaluateJavascript(injectScript, null)
                    }
                    if (view?.settings?.userAgentString == DESKTOP_UA) {
                        view.evaluateJavascript(
                            "if (window.__msFitDesktopViewport) { window.__msFitDesktopViewport(); }",
                            null
                        )
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    val reqUrl = req.url?.toString().orEmpty()
                    if (!StreamFilters.shouldIgnoreUrl(reqUrl)) {
                        inspectRequestUrl(
                            registry = registry,
                            requestUrl = reqUrl,
                            headers = req.requestHeaders.orEmpty(),
                            pageUrl = cachedUrl,
                            pageTitle = cachedTitle,
                            userAgent = cachedUa
                        )
                    }
                    return null
                }
            }
        }

        return Holder(webView, defaultMobileUa)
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
        pageTitle: String?,
        userAgent: String
    ) {
        val lower = requestUrl.lowercase(Locale.US)
        val cleanTitle = SmartName.bestDisplayTitle(pageTitle, requestUrl, pageUrl)
        val safeHeaders = headers.filterKeys { !it.equals("cookie", ignoreCase = true) }
        val pageOrigin = pageUrl?.let {
            runCatching {
                val u = android.net.Uri.parse(it)
                if (!u.scheme.isNullOrBlank() && !u.authority.isNullOrBlank()) "${u.scheme}://${u.authority}" else null
            }.getOrNull()
        }
        val enrichedBaseHeaders = buildMap {
            putAll(safeHeaders)
            if (!containsKey("Referer") && !pageUrl.isNullOrBlank()) put("Referer", pageUrl)
            if (!containsKey("Origin") && !pageOrigin.isNullOrBlank()) put("Origin", pageOrigin)
            if (!containsKey("User-Agent") && userAgent.isNotBlank()) put("User-Agent", userAgent)
        }

        // 1. Handle googlevideo.com runtime capture (leave YouTube pipeline untouched)
        if (StreamFilters.isGoogleVideo(requestUrl)) {
            if ("ctier=a" in lower || "adformat=" in lower || "ad_type=" in lower) return
            val videoId = Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/)([a-zA-Z0-9_-]{11})""")
                .find(pageUrl.orEmpty())?.groupValues?.getOrNull(1)
                ?: Regex("""[?&]docid=([a-zA-Z0-9_-]{11})""").find(requestUrl)?.groupValues?.getOrNull(1)
                ?: return

            val isAudio = "mime=audio" in lower || "itag=140" in lower || "itag=251" in lower || "itag=139" in lower
            val isVideo = !isAudio && ("mime=video" in lower || "itag=" in lower)
            if (!isAudio && !isVideo) return

            val cleanGvUrl = StreamFilters.canonicalDirectUrl(requestUrl)
            val key = if (isAudio) {
                if ("itag=251" in lower || "audio/webm" in lower) "webm" else "mp4"
            } else {
                "default"
            }
            registry.attachYouTubeRuntimeStream(
                videoId = videoId,
                isAudio = isAudio,
                key = key,
                cleanUrl = cleanGvUrl,
                pageUrl = pageUrl,
                titleHint = cleanTitle
            )
            return
        }

        // 2. Upgrade Vimeo adaptive chunks (vod-adaptive*.vimeocdn.com) to master.json / master.m3u8
        if (StreamFilters.isVimeoAdaptiveChunk(requestUrl)) {
            registry.tryUpgradeVimeoChunk(requestUrl, enrichedBaseHeaders, pageUrl, pageTitle)
            return
        }

        // 2b. Fallback Instagram CDN track capture (when IG plays MSE blob: video)
        StreamFilters.parseInstagramCdnTrack(requestUrl)?.let { (isAudio, cleanIgUrl) ->
            registry.attachInstagramCdnTrack(
                isAudio = isAudio,
                cleanUrl = cleanIgUrl,
                pageUrl = pageUrl,
                pageTitle = pageTitle
            )
            return
        }

        // 3. Drop noisy segments & CDN chunk requests
        if (StreamFilters.isSegmentOrCdnChunk(requestUrl)) return

        // 4. Classify manifests & progressive files
        val type = when {
            ".m3u8" in lower -> StreamType.HLS
            ".mpd" in lower -> StreamType.DASH
            "master.json" in lower && "vimeocdn.com" in lower -> StreamType.VIMEO
            DIRECT_MEDIA_REGEX.containsMatchIn(lower) -> StreamType.DIRECT
            else -> return
        }

        val finalUrl = if (type == StreamType.DIRECT) StreamFilters.canonicalDirectUrl(requestUrl) else requestUrl
        val ext = SmartName.inferExtension(finalUrl, type).removePrefix(".")

        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId(type.name.lowercase(Locale.US), finalUrl),
                url = finalUrl,
                pageUrl = pageUrl,
                title = cleanTitle,
                type = type,
                headers = enrichedBaseHeaders,
                qualityLabel = when (type) {
                    StreamType.HLS -> "HLS"
                    StreamType.DASH -> "DASH"
                    StreamType.VIMEO -> "Vimeo"
                    else -> ext.uppercase(Locale.US)
                },
                formats = when (type) {
                    StreamType.DIRECT -> listOf(
                        FormatOption("direct", "Direct File ($ext)", "best", ext = ext, isDirect = true, directUrl = finalUrl)
                    )
                    else -> listOf(
                        FormatOption("best", "Best Quality (${type.label} → MP4)", "bestvideo+bestaudio/best", ext = "mp4"),
                        FormatOption("video_1080", "1080p (Full HD)", "bestvideo[height<=1080]+bestaudio/best", height = 1080, ext = "mp4"),
                        FormatOption("video_720", "720p (HD)", "bestvideo[height<=720]+bestaudio/best", height = 720, ext = "mp4"),
                        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true)
                    )
                },
                parsed = (type == StreamType.DIRECT)
            )
        )
    }
}
