package net.mediasniff.android.sniffer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.mediasniff.android.core.AdBlocker
import net.mediasniff.android.core.DetectedStream
import net.mediasniff.android.core.FormatOption
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.core.SmartName
import net.mediasniff.android.core.StreamFilters
import net.mediasniff.android.core.StreamType
import net.mediasniff.android.data.MediaRegistry
import net.mediasniff.android.engine.BrowserDownloadHelper
import org.json.JSONObject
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
    data class BrowserContextMenuTarget(
        val imageUrl: String?,
        val linkUrl: String?,
        val linkTitle: String?,
        val pageUrl: String?,
        val userAgent: String
    )

    private val DIRECT_MEDIA_REGEX = Regex("""\.(mp4|webm|mkv|mov|mp3|m4a|aac)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @Volatile
    var activeMediaHolder: Holder? = null

    private val trackedHolders = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Holder, Boolean>())
    )

    fun onAppForegroundChanged(inForeground: Boolean, keepMediaAlive: Boolean) {
        val snapshot = synchronized(trackedHolders) { trackedHolders.toList() }
        if (inForeground) {
            activeMediaHolder?.webView?.resumeTimers()
            snapshot.forEach { holder ->
                val isActive = holder === activeMediaHolder
                holder.setTabForegroundState(isForegroundTab = isActive, keepAliveInBg = keepMediaAlive)
            }
            activeMediaHolder?.resumeFromAppBackground(forceResume = false)
        } else if (!keepMediaAlive) {
            snapshot.forEach { holder ->
                holder.pauseForAppBackground()
                holder.setTabForegroundState(isForegroundTab = false, keepAliveInBg = false)
            }
            activeMediaHolder?.webView?.pauseTimers()
        } else {
            activeMediaHolder?.webView?.resumeTimers()
        }
    }

    fun destroyAll() {
        val snapshot = synchronized(trackedHolders) {
            val copy = trackedHolders.toList()
            trackedHolders.clear()
            copy
        }
        activeMediaHolder = null
        snapshot.forEach { holder ->
            runCatching {
                holder.webView.stopLoading()
                holder.webView.onPause()
                holder.webView.pauseTimers()
                holder.webView.destroy()
            }
        }
    }

    fun clearAllWebCaches() {
        val snapshot = synchronized(trackedHolders) { trackedHolders.toList() }
        Handler(Looper.getMainLooper()).post {
            snapshot.forEach { holder ->
                runCatching { holder.webView.clearCache(true) }
            }
            activeMediaHolder?.let { runCatching { it.webView.clearCache(true) } }
        }
    }

    class Holder(
        val webView: WebView,
        private val defaultMobileUa: String,
        initialDesktopMode: Boolean,
        initialAdBlockEnabled: Boolean,
        initialSnifferEnabled: Boolean,
        initialBackgroundPlayEnabled: Boolean,
        initialDarkMode: Boolean
    ) {
        @Volatile var isDesktopMode: Boolean = initialDesktopMode
            private set
        @Volatile var isAdBlockEnabled: Boolean = initialAdBlockEnabled
            private set
        @Volatile var isSnifferEnabled: Boolean = initialSnifferEnabled
            private set
        @Volatile var isBackgroundPlayEnabled: Boolean = initialBackgroundPlayEnabled
            private set
        @Volatile var isDarkMode: Boolean = initialDarkMode
            private set

        fun setDarkMode(enabled: Boolean) {
            isDarkMode = enabled
            applyWebViewDarkMode(webView, enabled)
        }

        fun setDesktopMode(enabled: Boolean) {
            isDesktopMode = enabled
            val desktopUa = buildDesktopUa(defaultMobileUa)
            webView.settings.userAgentString = if (enabled) desktopUa else defaultMobileUa
            applyUserAgentMetadata(webView.settings, defaultMobileUa, enabled)
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = true
            webView.settings.layoutAlgorithm = if (enabled) {
                WebSettings.LayoutAlgorithm.NORMAL
            } else {
                WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
            }
            webView.settings.textZoom = 100
            webView.setInitialScale(0)
            val screenDp = calcScreenDp(webView)
            webView.evaluateJavascript(
                "window.__msScreenDp=$screenDp;window.__msDesktopMode=$enabled;if(window.__msFitDesktopViewport){window.__msFitDesktopViewport($enabled);}",
                null
            )
        }

        fun setAdBlockEnabled(enabled: Boolean) {
            isAdBlockEnabled = enabled
            webView.evaluateJavascript(
                "window.__msAdBlockEnabled = $enabled; if (window.__msApplyCosmeticAdBlock) { window.__msApplyCosmeticAdBlock(); }",
                null
            )
        }

        fun setSnifferEnabled(enabled: Boolean) {
            isSnifferEnabled = enabled
            webView.evaluateJavascript("window.__msSnifferEnabled = $enabled;", null)
        }

        fun setBackgroundPlayEnabled(enabled: Boolean) {
            isBackgroundPlayEnabled = enabled
            webView.evaluateJavascript("window.__msBackgroundPlayEnabled = $enabled;", null)
        }

        fun setZoomToFill(enabled: Boolean) {
            webView.evaluateJavascript(
                "if (window.__msSetZoomToFill) { window.__msSetZoomToFill($enabled); }",
                null
            )
        }

        fun pauseMedia() {
            webView.evaluateJavascript(
                "if(window.__msPauseByUser){window.__msPauseByUser();}else{window.__msPausedByFocus=false;document.querySelectorAll('video,audio').forEach(m=>{try{m.pause()}catch(_){}});}",
                null
            )
        }

        fun pauseForAppBackground() {
            webView.evaluateJavascript(
                "if(window.__msPauseForAppBackground){window.__msPauseForAppBackground();}else{document.querySelectorAll('video,audio').forEach(m=>{try{m.pause()}catch(_){}});}",
                null
            )
        }

        fun resumeFromAppBackground(forceResume: Boolean = false) {
            webView.evaluateJavascript(
                "if(window.__msResumeFromAppBackground){window.__msResumeFromAppBackground($forceResume);}",
                null
            )
        }

        fun resumePlayback() {
            webView.evaluateJavascript(
                "if(window.__msResumePlayback){window.__msResumePlayback();}",
                null
            )
        }

        fun pauseForAudioFocus() {
            webView.evaluateJavascript(
                "if(window.__msPauseForAudioFocus){window.__msPauseForAudioFocus();}",
                null
            )
        }

        fun resumeFromAudioFocus() {
            webView.evaluateJavascript(
                "if(window.__msResumeFromAudioFocus){window.__msResumeFromAudioFocus();}",
                null
            )
        }

        fun setAudioDuck(ducked: Boolean) {
            webView.evaluateJavascript(
                "if(window.__msSetAudioDuck){window.__msSetAudioDuck($ducked);}",
                null
            )
        }

        fun markBgTransition() {
            webView.evaluateJavascript(
                "if(window.__msMarkBgTransition){window.__msMarkBgTransition();}",
                null
            )
        }

        fun markFullscreenTransition() {
            webView.evaluateJavascript(
                "if(window.__msMarkFullscreenTransition){window.__msMarkFullscreenTransition();}",
                null
            )
        }

        fun seekMediaTo(positionMs: Long) {
            webView.evaluateJavascript(
                "if(window.__msSeekMediaTo){window.__msSeekMediaTo($positionMs);}",
                null
            )
        }

        fun skipNextMedia() {
            webView.evaluateJavascript(
                "if(window.__msNextMedia){window.__msNextMedia();}",
                null
            )
        }

        fun skipPrevMedia() {
            webView.evaluateJavascript(
                "if(window.__msPrevMedia){window.__msPrevMedia();}",
                null
            )
        }

        fun setTabForegroundState(isForegroundTab: Boolean, keepAliveInBg: Boolean) {
            if (isForegroundTab) {
                webView.onResume()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching {
                        webView.setRendererPriorityPolicy(
                            WebView.RENDERER_PRIORITY_IMPORTANT,
                            !keepAliveInBg
                        )
                    }
                }
            } else {
                webView.onPause()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching {
                        webView.setRendererPriorityPolicy(
                            WebView.RENDERER_PRIORITY_WAIVED,
                            true
                        )
                    }
                }
            }
        }
    }

    private class MediaSniffWebView(
        context: Context,
        private val keepPlayingInBackground: () -> Boolean,
        private val isDesktopModeNow: () -> Boolean
    ) : WebView(context) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 100 && w != oldw) {
                val dp = kotlin.math.max(320, (w / resources.displayMetrics.density).toInt())
                post {
                    val desk = isDesktopModeNow()
                    evaluateJavascript(
                        "window.__msScreenDp=$dp;window.__msDesktopMode=$desk;if(window.__msFitDesktopViewport){window.__msFitDesktopViewport($desk);}",
                        null
                    )
                }
            }
        }
        override fun onWindowVisibilityChanged(visibility: Int) {
            // Keep Chromium's C++ media renderer alive when minimized or entering PiP
            if (keepPlayingInBackground() && visibility != View.VISIBLE) {
                super.onWindowVisibilityChanged(View.VISIBLE)
            } else {
                super.onWindowVisibilityChanged(visibility)
            }
        }

        override fun onVisibilityAggregated(isVisible: Boolean) {
            if (keepPlayingInBackground() && !isVisible) {
                super.onVisibilityAggregated(true)
            } else {
                super.onVisibilityAggregated(isVisible)
            }
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            if (keepPlayingInBackground() && !hasWindowFocus) {
                super.onWindowFocusChanged(true)
            } else {
                super.onWindowFocusChanged(hasWindowFocus)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun create(
        context: Context,
        registry: MediaRegistry,
        tabId: String = "tab_1",
        initialDesktopMode: Boolean,
        initialAdBlockEnabled: Boolean = true,
        initialSnifferEnabled: Boolean = true,
        initialBackgroundPlayEnabled: Boolean = true,
        initialDarkMode: Boolean = false,
        onPageChanged: (url: String, title: String) -> Unit,
        onLoadingProgress: (Int) -> Unit,
        onEnterFullscreen: (View, WebChromeClient.CustomViewCallback) -> Unit = { _, _ -> },
        onExitFullscreen: () -> Unit = {},
        onContextMenu: (BrowserContextMenuTarget) -> Unit = {}
    ): Holder {
        val rawInjectScript = runCatching {
            context.assets.open("inject.js").bufferedReader().use { it.readText() }
        }.getOrNull().orEmpty()
        val dm0 = context.resources.displayMetrics
        val initScreenDp = kotlin.math.max(320, (dm0.widthPixels / dm0.density).toInt())
        val injectScript = if (rawInjectScript.isNotBlank()) {
            "window.__msScreenDp=$initScreenDp;window.__msAdBlockEnabled=$initialAdBlockEnabled;window.__msSnifferEnabled=$initialSnifferEnabled;window.__msBackgroundPlayEnabled=$initialBackgroundPlayEnabled;window.__msDesktopMode=$initialDesktopMode;\n$rawInjectScript"
        } else {
            ""
        }

        // Main-thread updated volatile snapshots so IO-thread shouldInterceptRequest never throws CalledFromWrongThreadException
        var cachedUrl: String? = null
        var cachedTitle: String? = null
        var defaultMobileUa = ""
        var cachedUa = ""
        var holderRef: Holder? = null

        val webView = MediaSniffWebView(
            context = context,
            keepPlayingInBackground = {
                (holderRef?.isBackgroundPlayEnabled ?: initialBackgroundPlayEnabled) ||
                    StreamFilters.isMusicSiteUrl(cachedUrl)
            },
            isDesktopModeNow = { holderRef?.isDesktopMode ?: initialDesktopMode }
        ).apply {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            defaultMobileUa = settings.userAgentString.replace("; wv", "")
            val desktopUa = buildDesktopUa(defaultMobileUa)
            // Use direct hardware Surface compositing (LAYER_TYPE_NONE) instead of an extra offscreen FBO layer
            setLayerType(View.LAYER_TYPE_NONE, null)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                loadWithOverviewMode = true
                useWideViewPort = true
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
                layoutAlgorithm = if (initialDesktopMode) {
                    WebSettings.LayoutAlgorithm.NORMAL
                } else {
                    WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
                }
                textZoom = 100
                userAgentString = if (initialDesktopMode) desktopUa else defaultMobileUa
                cachedUa = userAgentString
                // Hide Android WebView X-Requested-With header so OTT players (e.g. JioHotstar) accept browser playback
                if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                    runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(this, emptySet()) }
                }
                applyUserAgentMetadata(this, defaultMobileUa, initialDesktopMode)
            }
            applyWebViewDarkMode(this, initialDarkMode)
            setInitialScale(0)

            val bridge = MediaSniffBridge(
                appContext = context.applicationContext,
                registry = registry,
                tabId = tabId,
                currentPageUrl = { cachedUrl },
                currentPageTitle = { cachedTitle }
            )
            addJavascriptInterface(bridge, "MediaSniffBridge")

            // Standard Chrome/Brave DownloadListener for PDFs, ZIPs, APKs, docs, images, <a download>, blob: & data:
            setDownloadListener { dlUrl, ua, contentDisposition, mimeType, _ ->
                if (dlUrl.isNullOrBlank()) return@setDownloadListener
                val effectiveUa = ua?.takeIf { it.isNotBlank() } ?: cachedUa
                if (dlUrl.startsWith("blob:", ignoreCase = true)) {
                    BrowserDownloadHelper.startBlobDownload(
                        webView = this,
                        blobUrl = dlUrl,
                        suggestedFilename = null,
                        mimeType = mimeType
                    )
                } else {
                    val quotedUrl = JSONObject.quote(dlUrl)
                    evaluateJavascript(
                        "(function(){return window.__msConsumeDownloadFilename?window.__msConsumeDownloadFilename($quotedUrl):'';})()"
                    ) { jsResult ->
                        val hintName = jsResult
                            ?.trim()
                            ?.removeSurrounding("\"")
                            ?.takeIf { it.isNotBlank() && it != "null" && it != "undefined" }
                        BrowserDownloadHelper.enqueueDownload(
                            context = context,
                            url = dlUrl,
                            userAgent = effectiveUa,
                            contentDisposition = contentDisposition,
                            mimeType = mimeType,
                            pageUrl = cachedUrl,
                            suggestedFilename = hintName
                        )
                    }
                }
            }

            // Long-press Chrome/Brave context menu for images & links (keeps text selection and 2x video hold untouched)
            setOnLongClickListener { view ->
                val wv = (view as? WebView) ?: return@setOnLongClickListener false
                val hit = wv.hitTestResult
                when (hit.type) {
                    WebView.HitTestResult.IMAGE_TYPE -> {
                        val imgUrl = hit.extra?.takeIf { it.isNotBlank() } ?: return@setOnLongClickListener false
                        onContextMenu(
                            BrowserContextMenuTarget(
                                imageUrl = imgUrl,
                                linkUrl = null,
                                linkTitle = null,
                                pageUrl = cachedUrl,
                                userAgent = cachedUa
                            )
                        )
                        true
                    }
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        val expectedType = hit.type
                        val fallbackExtra = hit.extra
                        val msgHandler = Handler(Looper.getMainLooper()) { msg ->
                            val data = msg.data
                            val linkUrl = data?.getString("url")?.takeIf { it.isNotBlank() }
                                ?: if (expectedType == WebView.HitTestResult.SRC_ANCHOR_TYPE) fallbackExtra else null
                            val imgUrl = data?.getString("src")?.takeIf { it.isNotBlank() }
                                ?: if (expectedType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) fallbackExtra else null
                            val linkTitle = data?.getString("title")?.takeIf { it.isNotBlank() }
                            if (!linkUrl.isNullOrBlank() || !imgUrl.isNullOrBlank()) {
                                onContextMenu(
                                    BrowserContextMenuTarget(
                                        imageUrl = imgUrl,
                                        linkUrl = linkUrl,
                                        linkTitle = linkTitle,
                                        pageUrl = cachedUrl,
                                        userAgent = cachedUa
                                    )
                                )
                            }
                            true
                        }
                        wv.requestFocusNodeHref(Message.obtain(msgHandler))
                        true
                    }
                    else -> false
                }
            }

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
                        registry.onPageTitleReceived(cachedUrl, title, tabId = tabId)
                    }
                    val u = view?.url ?: return
                    cachedUrl = u
                    onPageChanged(u, cachedTitle.orEmpty())
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    val v = view ?: return
                    val cb = callback ?: return
                    v.keepScreenOn = true
                    holderRef?.markFullscreenTransition()
                    onEnterFullscreen(v, cb)
                }

                override fun onHideCustomView() {
                    holderRef?.markFullscreenTransition()
                    onExitFullscreen()
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    val req = request ?: return
                    val origin = req.origin?.toString().orEmpty()
                    val resources = req.resources ?: emptyArray()
                    // Grant Widevine EME / Protected Media ID on HTTPS origins so JioHotstar & OTT players work
                    if (origin.startsWith("https://", ignoreCase = true) &&
                        PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in resources
                    ) {
                        req.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
                    } else {
                        req.deny()
                    }
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val reqUri = request?.url ?: return false
                    val urlStr = reqUri.toString()
                    val scheme = reqUri.scheme?.lowercase(Locale.US).orEmpty()
                    if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "javascript") {
                        if ((scheme == "http" || scheme == "https") && (holderRef?.isAdBlockEnabled ?: initialAdBlockEnabled)) {
                            val host = reqUri.host.orEmpty()
                            if (AdBlocker.isPopupAdUrl(urlStr) || AdBlocker.isAdOrTrackerHost(host)) {
                                registry.incrementBlockedCount()
                                return true
                            }
                        }
                        return false
                    }
                    if (scheme == "intent") {
                        val fallbackUrl = runCatching {
                            val parsedIntent = android.content.Intent.parseUri(urlStr, android.content.Intent.URI_INTENT_SCHEME)
                            parsedIntent.getStringExtra("browser_fallback_url")
                        }.getOrNull()
                        val curPath = runCatching { android.net.Uri.parse(cachedUrl.orEmpty()).path.orEmpty() }.getOrNull().orEmpty()
                        val fbPath = fallbackUrl?.let { runCatching { android.net.Uri.parse(it).path.orEmpty() }.getOrNull().orEmpty() }.orEmpty()
                        if (!fallbackUrl.isNullOrBlank() &&
                            fallbackUrl.startsWith("http", ignoreCase = true) &&
                            (cachedUrl.isNullOrBlank() || (fbPath.isNotBlank() && fbPath != curPath))
                        ) {
                            view?.loadUrl(fallbackUrl)
                        }
                        return true
                    }
                    // Block custom app schemes (instagram://, fb://, vnd.youtube://, market://, etc.)
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (!url.isNullOrBlank()) {
                        cachedUrl = url
                        cachedTitle = null // Never leak previous site's title into the new page
                        registry.onPageNavigated(url, isFullPageLoad = true, tabId = tabId)
                        onPageChanged(url, "")
                    }
                    val adEnabledNow = holderRef?.isAdBlockEnabled ?: initialAdBlockEnabled
                    val sniffEnabledNow = holderRef?.isSnifferEnabled ?: initialSnifferEnabled
                    val bgEnabledNow = (holderRef?.isBackgroundPlayEnabled ?: initialBackgroundPlayEnabled) ||
                        StreamFilters.isMusicSiteUrl(url)
                    val deskEnabledNow = holderRef?.isDesktopMode ?: initialDesktopMode
                    val screenDpNow = view?.let { calcScreenDp(it) } ?: initScreenDp
                    val runtimeFlags = "window.__msScreenDp=$screenDpNow;window.__msAdBlockEnabled=$adEnabledNow;window.__msSnifferEnabled=$sniffEnabledNow;window.__msBackgroundPlayEnabled=$bgEnabledNow;window.__msDesktopMode=$deskEnabledNow;"
                    if (!hasDocStartScript && injectScript.isNotBlank()) {
                        view?.evaluateJavascript(runtimeFlags + injectScript, null)
                    } else {
                        view?.evaluateJavascript(runtimeFlags, null)
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (!url.isNullOrBlank() && !isReload) {
                        cachedUrl = url
                        registry.onPageNavigated(url, isFullPageLoad = false, tabId = tabId)
                        val t = view?.title?.takeIf { it.isNotBlank() }
                        if (t != null) {
                            cachedTitle = t
                            registry.onPageTitleReceived(url, t, tabId = tabId)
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
                            registry.onPageTitleReceived(url, t, tabId = tabId)
                        }
                        onPageChanged(url, cachedTitle.orEmpty())
                    }
                    val adEnabled = holderRef?.isAdBlockEnabled ?: initialAdBlockEnabled
                    val sniffEnabled = holderRef?.isSnifferEnabled ?: initialSnifferEnabled
                    val bgEnabled = (holderRef?.isBackgroundPlayEnabled ?: initialBackgroundPlayEnabled) ||
                        StreamFilters.isMusicSiteUrl(url)
                    val deskEnabled = (view?.settings?.userAgentString?.contains("X11; Linux") == true ||
                        view?.settings?.userAgentString?.contains("Windows NT") == true) ||
                        (holderRef?.isDesktopMode ?: initialDesktopMode)
                    val screenDpNow = view?.let { calcScreenDp(it) } ?: initScreenDp
                    val flagScript = buildString {
                        append("window.__msScreenDp=").append(screenDpNow)
                        append(";window.__msAdBlockEnabled=").append(adEnabled)
                        append(";window.__msSnifferEnabled=").append(sniffEnabled)
                        append(";window.__msBackgroundPlayEnabled=").append(bgEnabled)
                        append(";window.__msDesktopMode=").append(deskEnabled).append(';')
                        if (deskEnabled) {
                            append("if(window.__msFitDesktopViewport){window.__msFitDesktopViewport(true);}")
                        }
                        if (adEnabled) {
                            append("if(window.__msApplyCosmeticAdBlock){window.__msApplyCosmeticAdBlock();}")
                        }
                    }
                    if (!hasDocStartScript && injectScript.isNotBlank()) {
                        view?.evaluateJavascript(flagScript + "\n" + injectScript, null)
                    } else {
                        view?.evaluateJavascript(flagScript, null)
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    val reqUrl = req.url?.toString().orEmpty()
                    if (holderRef?.isAdBlockEnabled ?: initialAdBlockEnabled) {
                        val pageHost = cachedUrl?.let {
                            runCatching { android.net.Uri.parse(it).host }.getOrNull()
                        }
                        if (AdBlocker.shouldBlockRequest(reqUrl, pageHost, req.isForMainFrame)) {
                            registry.incrementBlockedCount()
                            return AdBlocker.emptyResponse(reqUrl)
                        }
                    }
                    if ((holderRef?.isSnifferEnabled ?: initialSnifferEnabled)) {
                        val qIdx = reqUrl.indexOf('?')
                        val pathLower = (if (qIdx >= 0) reqUrl.substring(0, qIdx) else reqUrl).lowercase(Locale.US)
                        val isPureStaticAsset = (
                            pathLower.endsWith(".jpg") || pathLower.endsWith(".jpeg") ||
                                pathLower.endsWith(".png") || pathLower.endsWith(".webp") ||
                                pathLower.endsWith(".gif") || pathLower.endsWith(".svg") ||
                                pathLower.endsWith(".ico") || pathLower.endsWith(".woff2") ||
                                pathLower.endsWith(".woff") || pathLower.endsWith(".ttf") ||
                                pathLower.endsWith(".css")
                            ) && "googlevideo.com" !in pathLower && "vimeocdn.com" !in pathLower && "cdninstagram.com" !in pathLower
                        if (!isPureStaticAsset && !StreamFilters.shouldIgnoreUrl(reqUrl)) {
                            inspectRequestUrl(
                                registry = registry,
                                tabId = tabId,
                                requestUrl = reqUrl,
                                headers = req.requestHeaders.orEmpty(),
                                pageUrl = cachedUrl,
                                pageTitle = cachedTitle,
                                userAgent = cachedUa
                            )
                        }
                    }
                    return null
                }
            }
        }

        val created = Holder(
            webView = webView,
            defaultMobileUa = defaultMobileUa,
            initialDesktopMode = initialDesktopMode,
            initialAdBlockEnabled = initialAdBlockEnabled,
            initialSnifferEnabled = initialSnifferEnabled,
            initialBackgroundPlayEnabled = initialBackgroundPlayEnabled,
            initialDarkMode = initialDarkMode
        )
        holderRef = created
        trackedHolders.add(created)
        return created
    }

    fun triggerRescan(webView: WebView?) {
        webView?.evaluateJavascript(
            "if (window.__msTriggerScan) { window.__msTriggerScan(); }",
            null
        )
    }

    private fun calcScreenDp(webView: WebView): Int {
        val dm = webView.resources.displayMetrics
        val px = if (webView.width > 100) webView.width else dm.widthPixels
        return kotlin.math.max(320, (px / dm.density).toInt())
    }

    private fun buildDesktopUa(mobileUa: String): String {
        val chromeMatch = Regex("""Chrome/(\S+)""").find(mobileUa)?.value ?: "Chrome/131.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chromeMatch Safari/537.36"
    }

    @Suppress("DEPRECATION")
    private fun applyWebViewDarkMode(webView: WebView, isDark: Boolean) {
        runCatching {
            webView.setBackgroundColor(if (isDark) 0xFF11131B.toInt() else android.graphics.Color.WHITE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
            ) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, isDark)
            } else {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                    WebSettingsCompat.setForceDark(
                        webView.settings,
                        if (isDark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF
                    )
                }
                if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                    WebSettingsCompat.setForceDarkStrategy(
                        webView.settings,
                        WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
                    )
                }
            }
        }
    }

    private fun applyUserAgentMetadata(settings: WebSettings, mobileUa: String, desktopMode: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        runCatching {
            val major = Regex("""Chrome/(\d+)""").find(mobileUa)?.groupValues?.getOrNull(1) ?: "131"
            val fullVer = Regex("""Chrome/([\d.]+)""").find(mobileUa)?.groupValues?.getOrNull(1) ?: "$major.0.0.0"
            val brands = listOf(
                UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(major).setFullVersion(fullVer).build(),
                UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion(major).setFullVersion(fullVer).build(),
                UserAgentMetadata.BrandVersion.Builder().setBrand("Not/A)Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build()
            )
            val meta = UserAgentMetadata.Builder()
                .setBrandVersionList(brands)
                .setFullVersion(fullVer)
                .setPlatform(if (desktopMode) "Linux" else "Android")
                .setPlatformVersion(if (desktopMode) "6.0.0" else "14.0.0")
                .setArchitecture("")
                .setBitness(if (desktopMode) 64 else 0)
                .setMobile(!desktopMode)
                .build()
            WebSettingsCompat.setUserAgentMetadata(settings, meta)
        }
    }

    private fun inspectRequestUrl(
        registry: MediaRegistry,
        tabId: String,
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

            Regex("""[?&]pot=([^&#]+)""").find(requestUrl)?.groupValues?.getOrNull(1)
                ?.takeIf { it.length >= 20 }
                ?.let { pot -> registry.attachYouTubePoToken(videoId, android.net.Uri.decode(pot), tabId) }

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
                titleHint = cleanTitle,
                tabId = tabId
            )
            return
        }

        // 2. Upgrade Vimeo adaptive chunks (vod-adaptive*.vimeocdn.com) to master.json / master.m3u8
        if (StreamFilters.isVimeoAdaptiveChunk(requestUrl)) {
            registry.tryUpgradeVimeoChunk(requestUrl, enrichedBaseHeaders, pageUrl, pageTitle, tabId = tabId)
            return
        }

        // 2b. Fallback Instagram CDN track capture (when IG plays MSE blob: video)
        StreamFilters.parseInstagramCdnTrack(requestUrl)?.let { (isAudio, cleanIgUrl) ->
            registry.attachInstagramCdnTrack(
                isAudio = isAudio,
                cleanUrl = cleanIgUrl,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                tabId = tabId
            )
            return
        }

        // 3. Drop noisy segments & CDN chunk requests
        if (StreamFilters.isSegmentOrCdnChunk(requestUrl)) return

        // 4. Classify manifests & progressive files
        val type = when {
            StreamFilters.isManifestPathUrl(requestUrl, "m3u8") -> StreamType.HLS
            StreamFilters.isManifestPathUrl(requestUrl, "mpd") -> StreamType.DASH
            "master.json" in lower && "vimeocdn.com" in lower -> StreamType.VIMEO
            DIRECT_MEDIA_REGEX.containsMatchIn(lower) -> StreamType.DIRECT
            else -> return
        }

        val finalUrl = if (type == StreamType.DIRECT) StreamFilters.canonicalDirectUrl(requestUrl) else requestUrl
        val ext = SmartName.inferExtension(finalUrl, type).removePrefix(".")
        val looksDirectAudio = type == StreamType.DIRECT && (
            ext.lowercase(Locale.US) in setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac") ||
                "mime=audio" in lower ||
                "type=audio" in lower ||
                Regex("""(/|_|-)(audio|aud)(/|_|-|\.|=|\?)""", RegexOption.IGNORE_CASE).containsMatchIn(lower)
            )

        registry.upsertStream(
            DetectedStream(
                id = Protocol.generateMediaId(type.name.lowercase(Locale.US), finalUrl),
                url = finalUrl,
                pageUrl = pageUrl,
                title = cleanTitle,
                type = type,
                headers = enrichedBaseHeaders,
                qualityLabel = when {
                    looksDirectAudio -> "Audio (${ext.uppercase(Locale.US)})"
                    type == StreamType.HLS -> "HLS"
                    type == StreamType.DASH -> "DASH"
                    type == StreamType.VIMEO -> "Vimeo"
                    else -> ext.uppercase(Locale.US)
                },
                formats = when {
                    looksDirectAudio -> listOf(
                        FormatOption("audio_$ext", "Audio Only (${ext.uppercase(Locale.US)})", "bestaudio/best", ext = ext, isAudioOnly = true, directUrl = finalUrl)
                    )
                    type == StreamType.DIRECT -> listOf(
                        FormatOption("direct", "Direct File ($ext)", "best", ext = ext, isDirect = true, directUrl = finalUrl)
                    )
                    else -> listOf(
                        FormatOption("best", "Best Quality (${type.label} → MP4)", "bestvideo+bestaudio/best", ext = "mp4"),
                        FormatOption("video_1080", "1080p (Full HD)", "bestvideo[height<=1080]+bestaudio/best", height = 1080, ext = "mp4"),
                        FormatOption("video_720", "720p (HD)", "bestvideo[height<=720]+bestaudio/best", height = 720, ext = "mp4"),
                        FormatOption("audio_m4a", "Audio Only (M4A)", "bestaudio/best", ext = "m4a", isAudioOnly = true)
                    )
                },
                audioRenditions = if (looksDirectAudio) listOf(net.mediasniff.android.core.AudioOption("net_aud", cleanTitle, finalUrl)) else emptyList(),
                audioUrl = if (looksDirectAudio) finalUrl else null,
                parsed = (type == StreamType.DIRECT)
            ),
            tabId = tabId
        )
    }
}
