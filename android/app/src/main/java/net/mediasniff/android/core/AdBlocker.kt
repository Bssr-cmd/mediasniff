package net.mediasniff.android.core

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * Brave-style lightweight network ad, tracker, analytics, and popup blocker for SnifferWebView.
 * Runs in O(host labels) inside shouldInterceptRequest without touching video/CDN media streams.
 */
object AdBlocker {
    private val AD_AND_TRACKER_DOMAINS = hashSetOf(
        // Google Ads / DoubleClick / TagManager / Analytics
        "doubleclick.net",
        "static.doubleclick.net",
        "2mdn.net",
        "imasdk.googleapis.com",
        "googlesyndication.com",
        "googleadservices.com",
        "googletagservices.com",
        "googletagmanager.com",
        "google-analytics.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "fundingchoicesmessages.google.com",
        // Social / Ad Pixels & Analytics
        "analytics.tiktok.com",
        "business-api.tiktok.com",
        "ads.tiktok.com",
        "connect.facebook.net",
        "an.facebook.com",
        "pixel.facebook.com",
        "ads-twitter.com",
        "analytics.twitter.com",
        "ads-api.twitter.com",
        "sc-static.net",
        "tr.snapchat.com",
        "ads.linkedin.com",
        "px.ads.linkedin.com",
        "bat.bing.com",
        "ads.yahoo.com",
        "gemini.yahoo.com",
        // Programmatic Ad Exchanges / Native Ads
        "adnxs.com",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "casalemedia.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "revcontent.com",
        "mgid.com",
        "adroll.com",
        "amazon-adsystem.com",
        "media.net",
        "bidswitch.net",
        "sharethrough.com",
        "smartadserver.com",
        "indexww.com",
        "3lift.com",
        "triplelift.com",
        "sovrn.com",
        "lijit.com",
        "teads.tv",
        "spotxchange.com",
        "spotx.tv",
        "yieldmo.com",
        "kargo.com",
        "undertone.com",
        "zemanta.com",
        // Popups / Streaming Ad Networks
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "propu.sh",
        "onclickads.net",
        "monetag.com",
        "exoclick.com",
        "exosrv.com",
        "realsrv.com",
        "trafficjunky.net",
        "trafficjunky.com",
        "juicyads.com",
        "adsterra.com",
        "highperformanceformat.com",
        "topcreativeformat.com",
        "effectivegatecpm.com",
        "hilltopads.net",
        "a-ads.com",
        "adcash.com",
        "acscdn.com",
        "clickadu.com",
        "richpush.co",
        "pushengage.com",
        "pushwoosh.com",
        "evadav.com",
        "galaksion.com",
        "trafficstars.com",
        "ero-advertising.com",
        "ad-maven.com",
        "admaven.com",
        // Mobile / Web Telemetry & Fingerprinting
        // Telemetry / Crash & Analytics trackers
        "app-measurement.com",
        "firebaselogging-pa.googleapis.com",
        "firebase-settings.crashlytics.com",
        "scorecardresearch.com",
        "quantserve.com",
        "quantcount.com",
        "hotjar.com",
        "hotjar.io",
        "fullstory.com",
        "mouseflow.com",
        "crazyegg.com",
        "clarity.ms",
        "mixpanel.com",
        "amplitude.com",
        "segment.io",
        "segment.com",
        "heapanalytics.com",
        "omtrdc.net",
        "demdex.net",
        "2o7.net",
        "chartbeat.com",
        "chartbeat.net",
        "newrelic.com",
        "nr-data.net",
        "sentry.io",
        "bugsnag.com",
        "branch.io",
        "app.link",
        "adjust.com",
        "appsflyer.com",
        "kochava.com",
        "onesignal.com",
        "braze.com",
        "appboy.com",
        "moengage.com",
        "clevertap.com",
        "comscore.com",
        "bluekai.com",
        "krxd.net",
        "exelator.com",
        "rlcdn.com",
        "tapad.com",
        "adform.net",
        "adsrvr.org",
        "mathtag.com",
        "mediamath.com",
        "turn.com",
        "mookie1.com",
        "serving-sys.com",
        "sizmek.com",
        "flashtalking.com",
        "moatads.com",
        "doubleverify.com",
        "adsafeprotected.com",
        "imrworldwide.com",
        "nielsen.com",
        // Mobile Ad SDKs
        "applovin.com",
        "unityads.unity3d.com",
        "ironsrc.com",
        "vungle.com",
        "inmobi.com",
        "mopub.com",
        "adcolony.com",
        "chartboost.com"
    )

    private val POPUP_AD_DOMAINS = hashSetOf(
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "propu.sh",
        "onclickads.net",
        "monetag.com",
        "exoclick.com",
        "exosrv.com",
        "realsrv.com",
        "trafficjunky.net",
        "trafficjunky.com",
        "juicyads.com",
        "adsterra.com",
        "highperformanceformat.com",
        "effectivegatecpm.com",
        "hilltopads.net",
        "adcash.com",
        "clickadu.com",
        "evadav.com",
        "galaksion.com",
        "trafficstars.com",
        "admaven.com",
        "ad-maven.com",
        "doubleclick.net",
        "googleadservices.com"
    )

    private val AD_PATH_HINTS = listOf(
        "/pagead/",
        "/adsid/",
        "/adsystem/",
        "/gampad/",
        "/api/stats/ads",
        "/api/manifest/ads",
        "/pagead/js/adsbygoogle",
        "/fbevents.js",
        "/gtag/js",
        "/gtm.js",
        "/collect?v="
    )

    private val MEDIA_PROTECT_EXT = Regex("""\.(m3u8|mpd|mp4|m4s|m4a|ts|webm|aac|mp3|vtt)(\?|#|$)""", RegexOption.IGNORE_CASE)

    fun isAdOrTrackerHost(host: String, domainSet: Set<String> = AD_AND_TRACKER_DOMAINS): Boolean {
        var cur = host.lowercase(Locale.US).trimEnd('.')
        if (cur.isBlank()) return false
        while (true) {
            if (cur in domainSet) return true
            val dot = cur.indexOf('.')
            if (dot < 0 || dot >= cur.length - 1) return false
            cur = cur.substring(dot + 1)
        }
    }

    fun isPopupAdUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        return isAdOrTrackerHost(host, POPUP_AD_DOMAINS)
    }

    fun shouldBlockRequest(url: String, pageHost: String?, isMainFrame: Boolean): Boolean {
        if (!url.startsWith("http", ignoreCase = true)) return false
        if (isMainFrame) return isPopupAdUrl(url)

        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase(Locale.US)
        if (host.isBlank()) return false

        // Block YouTube ad video chunks on googlevideo while preserving actual content streams
        if ("googlevideo.com" in host) {
            val lowerGv = url.lowercase(Locale.US)
            return "ctier=a" in lowerGv ||
                "adformat=" in lowerGv ||
                "ad_type=" in lowerGv ||
                "&oad=" in lowerGv ||
                "?oad=" in lowerGv ||
                "&ad_cpn=" in lowerGv ||
                "?ad_cpn=" in lowerGv ||
                "/api/manifest/ads" in lowerGv
        }

        // Never block primary social/video CDNs
        if ("cdninstagram.com" in host || "fbcdn.net" in host || "vimeocdn.com" in host) {
            return false
        }

        if (isAdOrTrackerHost(host)) {
            // Protect actual video/manifest files unless from obvious pure ad networks
            if (MEDIA_PROTECT_EXT.containsMatchIn(url) && !isAdOrTrackerHost(host, POPUP_AD_DOMAINS) && "doubleclick" !in host && "googlesyndication" !in host) {
                return false
            }
            return true
        }

        val lower = url.lowercase(Locale.US)
        if (AD_PATH_HINTS.any { it in lower } && !MEDIA_PROTECT_EXT.containsMatchIn(lower)) {
            return true
        }

        // Strict Brave-style YouTube ad blocking while preserving BotGuard/attestation (/api/stats/atr, /ptracking, log_event)
        // so Desktop YouTube playback never aborts mid-stream with "Something went wrong. Refresh or try again later."
        if ("youtube.com" in host || "youtube-nocookie.com" in host || "youtu.be" in host) {
            if ("/pagead/" in lower ||
                "/api/stats/ads" in lower ||
                "/player/ad_break" in lower ||
                "/ad_break" in lower ||
                "/get_midroll_info" in lower ||
                "/pcs/activeview" in lower ||
                "adformat=" in lower ||
                "ad_type=" in lower ||
                "ad_break" in lower ||
                "adsystem" in lower
            ) {
                return true
            }
        }

        // Keep same-origin first-party requests intact unless matching explicit ad paths above
        if (!pageHost.isNullOrBlank() && (host == pageHost || host.endsWith(".$pageHost"))) {
            return false
        }

        return false
    }

    fun emptyResponse(url: String = ""): WebResourceResponse {
        val lower = url.lowercase(Locale.US)
        return if ("/ad_break" in lower || "/get_midroll_info" in lower || "/youtubei/" in lower) {
            WebResourceResponse("application/json", "utf-8", ByteArrayInputStream("{}".toByteArray()))
        } else {
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
    }
}
