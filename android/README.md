<div align="center">
  <img src="../icons/icon128.png" alt="MediaSniff Logo" width="112">
  <h1>MediaSniff for Android</h1>
  <p><strong>Standalone Sniffer Browser, Multi-Protocol Video/Audio Downloader &amp; Background Media Player</strong></p>
  <p>Built with Kotlin, Jetpack Compose, Chromium WebView, On-Device ISO BMFF/TS Muxing, and Embedded <code>yt-dlp</code> + <code>FFmpeg</code> (Android 10+ • <code>arm64-v8a</code>).</p>
</div>

<br />

## 📱 Download & Install (APK)

1. Open the **[Latest GitHub Release](https://github.com/Bssr-cmd/mediasniff/releases/latest)** on your Android phone (Android 10 / API 29 or newer, `arm64-v8a`).
2. Under **Assets**, download the latest **`MediaSniff-v*-arm64-v8a.apk`** (for example, `MediaSniff-v1.0.1-arm64-v8a.apk`).
3. Open the `.apk` file, allow **"Install unknown apps"** once if prompted, and tap **Install**.
4. Downloaded videos and audio files are saved cleanly into **`Downloads/MediaSniff/`** via Android `MediaStore`.

---

## 🌟 Core Functions & Features

### 1. Sniffer Browser & Start Page (`SnifferTab`)
* **Clean Start Hub:** Search/URL bar with a one-tap clipboard **Paste** action, **Recent Links** history strip (with Clear option), and status chips showing blocked tracker count, **Sniffer ON/OFF**, and **Mobile / Desktop UA**.
* **Customizable Quick Shortcuts:** Built-in site logos for YouTube, Instagram, Vimeo, X / Twitter, Facebook, Reddit, Dailymotion, and SoundCloud — plus **Add** and **Edit** dialogs to add custom links or remove defaults.
* **Clipboard Link Prompt & Share Sheet (`ACTION_SEND`):**
  * Copying a media URL outside the app offers a centered confirmation dialog when opening MediaSniff normally.
  * Sharing a link directly from YouTube, Instagram, X/Twitter, or another browser via Android's **Share** menu opens straight into analysis/sniffer without the duplicate clipboard dialog.
* **Multi-Tab Persistent Browsing:** Open multiple tabs from the tab switcher (`BrowserStateStore` saves tabs across app restarts and restores background tabs lazily on demand).
* **Brave-Style Memory & Renderer Optimization:** Inactive tabs automatically pause (`webView.onPause()`) and drop to `RENDERER_PRIORITY_WAIVED`, the active tab runs at `RENDERER_PRIORITY_IMPORTANT`, and OS `onTrimMemory` events clear inactive WebView RAM caches (`clearCache(false)`).
* **Ad & Tracker Shields (`AdBlocker`):** Blocks known ad/tracker hosts, popup redirects, and YouTube ad scripts/overlays at both `shouldInterceptRequest` / `shouldOverrideUrlLoading` and DOM cosmetic levels (`inject.js`).
* **Toggleable Sniffer Mode:** Switch **Sniffer ON** to inspect live media traffic via the freely draggable floating pill (`Sniff` / `N Found`), or switch **Sniffer OFF** to hide the pill and browse cleanly like a standard browser.
* **Desktop View, Full Screen & OTT Playback:**
  * Desktop Mode sets Windows Chromium User-Agent metadata (`USER_AGENT_METADATA`) and dynamically scales the viewport to fit the phone width without horizontal overflow.
  * **Full Screen (Hide Bars)** switches to an immersive edge-to-edge browser layout with a dark status strip (`#0F0F0F`) and a draggable bottom-right **Exit** pill.
  * Native HTML5 `<video>` fullscreen supports 2-finger pinch **Zoom-to-Fill** (`object-fit: cover`).
  * Strips Android WebView's `X-Requested-With` header (`REQUESTED_WITH_HEADER_ALLOW_LIST`) and grants `RESOURCE_PROTECTED_MEDIA_ID` on HTTPS origins so Widevine-protected OTT players (such as JioHotstar) play in-browser.

### 2. Stream Detection, Quality & Audio Selection (`SnifferWebView`, `MediaSniffBridge`, `StreamSheet`)
* **Multi-Platform Stream Interception:** Captures streams from Chromium network requests (`shouldInterceptRequest`) and MAIN-world hooks (`assets/inject.js` intercepting `fetch`, `XMLHttpRequest`, `Hls.js`, `MediaSource`, `HTMLMediaElement`, `ytInitialPlayerResponse`, Vimeo `playerConfig`, and Instagram GraphQL / embed / MPD payloads).
* **Supported Protocols & Sites:**
  * **YouTube (`/watch`, `/shorts/`, `/live/`, `youtu.be`):** On-device Innertube extraction (`YouTubeInnertubeEngine`) + runtime `googlevideo.com` capture and SPA navigation tracking.
  * **Instagram (Reels & Posts):** Merges progressive `.mp4` `video_versions` with HD DASH `.mpd` (`video_dash_manifest`) tracks, plus CDN track fallback when playback uses `blob:` URLs.
  * **Vimeo, X/Twitter & Generic Web Sites:** Automatically upgrades `vimeocdn.com` adaptive chunks to `master.json` / HLS playlists, parses `.m3u8` / `.mpd` manifests with variant heights, and groups audio renditions cleanly without duplicates.
* **Rich Download Sheet (`StreamSheet`):**
  * Shows video thumbnail preview, total duration, protocol/quality tags, and an editable filename pre-cleaned by `SmartName`.
  * Lets you choose video resolution (`2160p 4K` down to `360p` or `Audio Only M4A/MP3`), pick a specific **Audio Track** (for multi-language HLS/DASH or split streams, or **No Audio (Mute)**), select **Subtitles (`.vtt`)**, click **Probe Exact** to re-inspect formats, or **Copy** the stream URL.

### 3. On-Device Downloader, Muxer & Optional `yt-dlp` Engine (`DownloadEngine`, `DownloadsTab`)
* **Dual-Engine Pipeline:**
  * **On-Device Engine (Primary):** Downloads YouTube Innertube tracks, ranged progressive HTTP files (`DirectDownloader`), and multi-segment HLS/DASH playlists (`HlsDashEngine`), then muxes separate video + audio tracks locally (`OnDeviceMuxer` / bundled FFmpeg) into valid `.mp4` files with audio intact.
  * **Embedded `yt-dlp` + `FFmpeg` (`youtubedl-android` 0.18.1):** Used when selected explicitly (`yt-dlp` action / Instagram `yt-dlp` preference) or after asking your permission when an on-device probe/download fails. Never silently falls back without confirmation.
* **Background Download Service (`DownloadService`):**
  * Runs as an Android `dataSync` foreground service with a partial wake lock, live notification progress bar, one-tap **Cancel**, and automatic notification cleanup when canceled or removed.
* **Downloads Manager (`DownloadsTab`):** Paste any URL directly to inspect/download, monitor active speed & percentage, play completed media in external players, retry failed jobs, or clear finished entries.

### 4. Background Playback & Native System Media Player (`BackgroundPlaybackService`)
* **Background Audio Continuation:** When **Background Media Playback** is enabled and media is playing, minimizing the app or locking the screen keeps WebView audio active under a `mediaPlayback` foreground service (`MediaSniffWebView` keeps Chromium visibility/focus hooks alive).
* **System Media Player Card (`MediaSessionCompat` + `MediaStyle`):** Displays video artwork, title, channel/site name, live seek bar (`position` + `duration`), **Previous (`-15s` / previous track)**, **Play / Pause**, and **Next (next video / `+15s`)** buttons directly in Android's Quick Settings media card, notification shade, and lockscreen.
* **Smart External-Audio Pause & Resume:** Lets Chromium manage AudioFocus cleanly while monitoring `AudioPlaybackCallback` and active call/voice state—automatically pausing MediaSniff when another audio app (such as Instagram Reels or a call) plays and resuming when the external audio stops (unless you paused manually).

### 5. Settings (`SettingsTab`)
* **Default Video Quality:** `2160p (4K)` / `1080p` / `720p` / `480p`
* **Preferred Audio Format:** `M4A (AAC)` / `MP3`
* **Use Browser Cookies:** Forwards WebView `CookieManager` cookies ephemerally (`CookieHelper`) to authenticated `yt-dlp` / HTTP downloads and deletes temporary cookie files immediately afterward.
* **Prefer Direct HTTP Downloads** & **Use yt-dlp for Instagram**
* **Shields (Ad & Tracker Blocker)**, **Stream Sniffer Mode**, and **Background Media Playback** toggles
* **Update `yt-dlp`:** One-tap in-app updater via `YoutubeDL.updateYoutubeDL(...)`

---

## 🗂️ Architecture & Module Map

| Package / Path | Files & Responsibility |
| :--- | :--- |
| **Root / App** | `MainActivity.kt` (lifecycle, share intent, clipboard check, fullscreen window bars, `onTrimMemory`, background service launch), `MediaSniffApp.kt` (initializes `YoutubeDL`, `FFmpeg`, `Preferences`, `Registry`). |
| **`core/`** | `AdBlocker.kt` (host/path/popup blocker), `CookieHelper.kt` (ephemeral cookie jar export & cleanup), `Models.kt` (`DetectedStream`, `FormatOption`, `AudioOption`, `DownloadTask`, `AppSettings`), `Protocol.kt` (URL extraction & ID hashing), `SmartName.kt` (title/extension sanitization), `StreamFilters.kt` (segment/noise filters & IG/Vimeo helpers). |
| **`data/`** | `AppPreferences.kt` (DataStore settings), `BrowserStateStore.kt` (persisted tabs, shortcuts, recent links), `DownloadHistoryStore.kt` (JSON task persistence), `MediaRegistry.kt` (per-tab `StateFlow` stream registry & `PlaybackMetadata`). |
| **`sniffer/`** | `SnifferWebView.kt` (`MediaSniffWebView`, renderer priority & tab suspension, `shouldInterceptRequest`, `USER_AGENT_METADATA`, direct playback control hooks), `MediaSniffBridge.kt` (`@JavascriptInterface` receiving `MS_*` events from `assets/inject.js`). |
| **`engine/`** | `DownloadEngine.kt` (routing & `yt-dlp` orchestration), `YouTubeInnertubeEngine.kt`, `HlsDashEngine.kt`, `DirectDownloader.kt`, `OnDeviceMuxer.kt`, `MediaStoreSaver.kt`, `DownloadService.kt` (`dataSync` FGS), `BackgroundPlaybackService.kt` (`mediaPlayback` FGS + `MediaSessionCompat`). |
| **`ui/`** | `MainScreen.kt` (floating bottom navigation deck, dialogs), `SnifferTab.kt` (start page, browser bar, tab switcher, draggable Sniff/Exit pills), `StreamSheet.kt` (quality/audio/subtitle sheet), `DownloadsTab.kt`, `SettingsTab.kt`, `MainViewModel.kt`, `Theme.kt`. |
| **`assets/`** | `assets/inject.js` (MAIN-world stream hooks, YouTube/IG/Vimeo extraction, cosmetic ad blocking, desktop viewport scaling, pinch fullscreen CSS, playback state & media button hooks). |

---

## 🛠️ Building from Source

* **Requirements:** JDK 17, Android SDK Platform 35, Build Tools `35.0.0`, Gradle `8.11.1`.
* **Targets:** `minSdk = 29` (Android 10+), `targetSdk = 35`, ABI split `arm64-v8a` only.

```powershell
cd android
.\gradlew.bat assembleRelease --no-daemon
```

Output APK: `android/app/build/outputs/apk/release/app-arm64-v8a-release.apk`

### CI / GitHub Releases & In-App Self-Updates
* MediaSniff includes an **In-App GitHub Updater** (`AppUpdateManager`) that checks `releases/latest` every 12 hours (plus manual **Settings → MediaSniff App Updates → Check**), shows release notes in a pop-up dialog, downloads the APK with live progress, and launches Android's installer via `FileProvider`.
* Pushing a version tag (`v*`) triggers [`.github/workflows/android-apk.yml`](../.github/workflows/android-apk.yml) to build `assembleRelease` (`arm64-v8a`) and publish `MediaSniff-<tag>-arm64-v8a.apk` to **GitHub Releases**.
* For seamless in-place updates without reinstalling, configure these GitHub Repository Secrets (`Settings → Secrets and variables → Actions`): `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD`.
