<div align="center">
  <img src="../icons/icon128.png" alt="MediaSniff Logo" width="112">
  <h1>MediaSniff for Android</h1>
  <p><strong>Standalone Sniffer Browser, On-Device 4K MKV/MP4 Downloader, Playlist Batch Engine &amp; Background Media Player</strong></p>
  <p>Built with Kotlin, Jetpack Compose, Chromium WebView, On-Device ISO BMFF / TS / MKV Muxing, SABR/WebPO Engine, and Embedded <code>yt-dlp</code> + <code>FFmpeg</code> (Android 10+ • <code>arm64-v8a</code>).</p>

  <p>
    <a href="https://github.com/Bssr-cmd/mediasniff/releases/latest">
      <img src="https://img.shields.io/github/v/release/Bssr-cmd/mediasniff?style=flat-square&label=Latest%20Release" alt="Latest Release">
    </a>
    <img src="https://img.shields.io/badge/Android-10%2B%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+">
    <img src="https://img.shields.io/badge/APK%20Size-~56%20MB-555555?style=flat-square" alt="APK Size ~56 MB">
    <a href="../README.md"><strong>⬅️ Back to Main README</strong></a>
  </p>
</div>

<!-- ANDROID SHOWCASE PLACEHOLDER: Place Android screenshots or demo GIF inside assets/android/ (or paste an uploaded GitHub MP4 video link) and uncomment below:
<div align="center">
  <img src="../assets/android/browser-sniffer.png" alt="Android Sniffer Browser" width="240" />
  <img src="../assets/android/playlist-queue.png" alt="Playlist Batch Queue" width="240" />
  <img src="../assets/android/downloads-player.png" alt="Downloads & Background Player" width="240" />
</div>
-->

---

## 📱 Download & Install (APK)

1. Open **[Latest GitHub Releases](https://github.com/Bssr-cmd/mediasniff/releases/latest)** on your Android phone (Android 10 / API 29+, `arm64-v8a`).
2. Under **Assets**, download **`MediaSniff-v*-arm64-v8a.apk`** (for example, `MediaSniff-v1.0.8-arm64-v8a.apk` — ~56 MB with R8 shrinking enabled).
3. Open the `.apk` file, allow **"Install unknown apps"** once if prompted, and tap **Install**.
4. Saved files go cleanly into **`Downloads/MediaSniff/`** (and **`Downloads/MediaSniff/<Playlist Name>/`** for playlists) via Android `MediaStore`.

---

## 🌟 Core Functions & Features

### 1. Sniffer Browser, Start Page & Bookmarks (`SnifferTab`, `BrowserStateStore`)
* **Clean Start Hub:** Search/URL bar with one-tap clipboard **Paste**, **Recent Links** history strip, **Persistent Bookmarks** (including direct one-tap playlist launches), and drag-to-reorder **Quick Shortcuts** (YouTube & YouTube Music pinned by default alongside Instagram, Vimeo, X / Twitter, Facebook, Reddit, Dailymotion, and SoundCloud).
* **Clipboard Link Prompt & Android Share Sheet (`ACTION_SEND`):**
  * Copying a media URL offers a quick confirmation dialog when opening MediaSniff normally.
  * Sharing directly from YouTube, YouTube Music, Instagram, X, or another browser opens straight into stream analysis/sniffer without extra prompts.
* **Multi-Tab Persistent Browsing & Memory Optimization:**
  * Saves open tabs across restarts and restores background tabs lazily on demand.
  * Brave-style lifecycle tuning: pauses inactive tabs (`webView.onPause()` / `RENDERER_PRIORITY_WAIVED`), runs active tabs at `RENDERER_PRIORITY_IMPORTANT`, and releases idle caches on `onTrimMemory`.
* **Ad & Tracker Shields (`AdBlocker`) & Sniffer Pill:**
  * Blocks ad/tracker hosts, popup redirects, and YouTube ads at both request (`shouldInterceptRequest` / `shouldOverrideUrlLoading`) and DOM (`inject.js`) levels.
  * Toggle **Sniffer ON/OFF** anytime from the status bar to show or hide the freely draggable floating `Sniff` / `N Found` pill.
* **Desktop View, Full Screen, Pinch-Zoom & Long-Press Menu:**
  * Desktop Mode sets `USER_AGENT_METADATA` and cleanly scales desktop viewports to mobile width; Full Screen hides system bars with a draggable **Exit** pill; `<video>` fullscreen supports 2-finger pinch **Zoom-to-Fill** (`object-fit: cover`).
  * Supports standard browser file downloads (`BrowserDownloadHelper`), long-press image/link menus, and Widevine OTT playback support (`RESOURCE_PROTECTED_MEDIA_ID` on HTTPS origins).

### 2. Extension-Parity Stream Detection & On-Device YouTube Engine (`YouTubeInnertubeEngine`, `YtJsSandbox`, `YtSabrDownloader`)
* **Multi-Protocol Capture:** Intercepts Chromium network requests and MAIN-world hooks (`fetch`, `XHR`, `Hls.js`, `MediaSource`, `HTMLMediaElement`, `ytInitialPlayerResponse`, Vimeo `playerConfig`, Instagram GraphQL/DASH MPD).
* **In-App YouTube Pipeline:**
  * **On-Device JS Solver (`YtJsSandbox`):** Evaluates obfuscated YouTube signature/n challenges locally without weakening CSP.
  * **BotGuard WebPO & SABR/UMP (`YtSabrDownloader`):** Mints WebPO tokens and streams Server-ABR UMP segments when direct URLs are throttled or unavailable, with automatic Invidious/Cobalt fallbacks.
  * **YouTube Music Live Metadata Sync:** Resolves the active song title and artwork accurately on YouTube Music track changes even when playing inside a mix or playlist.
* **Instagram, Vimeo, X & Generic HLS/DASH:** Merges progressive/DASH Instagram video & audio, upgrades `vimeocdn.com` adaptive chunks to `master.json`/HLS, and deduplicates manifests cleanly.
* **Rich Format Sheet (`StreamSheet`):** Displays thumbnail, duration, editable clean filename (`SmartName`), resolution picker (**4K `2160p` down to `360p`** or **Audio Only `M4A`/`MP3`/`OPUS`**), multi-language **Audio Track** selector, **Subtitles (`.vtt`)**, **Probe Exact**, and **Copy URL**.

### 3. On-Device 4K MKV/MP4 Muxer, Playlist Batch Queue & Embedded `yt-dlp` (`DownloadEngine`, `PlaylistBatchSheet`, `DownloadsTab`)
* **Pure-Kotlin Muxing + FFmpeg (`OnDeviceMuxer`):**
  * Combines separate HD/adaptive video and audio streams on-device into valid `.mp4` (up to `1080p`) or `.mkv` (supporting **2K/4K VP9 + Opus** embedding, multi-audio tracks, and subtitles).
* **YouTube Playlist & Mix Batch Queue (`PlaylistBatchSheet`):**
  * Paste, share, or open any YouTube / YouTube Music playlist or Mix (`PL...`, `OLAK...`, `RD...`), search/filter tracks, multi-select videos, choose quality (`4K`–`360p`, `M4A`, `MP3`, `OPUS`) or toggle MKV/`yt-dlp`, and queue them together into **`Downloads/MediaSniff/<Playlist Name>/`**.
* **Audio Cover Art & Metadata Embedding:** Audio downloads automatically embed cover artwork and track tags via bundled FFmpeg and show album art in the Downloads tab.
* **Embedded `yt-dlp` + `FFmpeg` (`youtubedl-android`):** Used when explicitly requested (`yt-dlp` option / Instagram preference) or after user confirmation if on-device resolution fails.
* **Powerful Queue Manager (`DownloadsTab`):**
  * Paste any link directly, search saved/queued downloads by title/URL, filter by **`All`**, **`Video`**, **`Audio`**, **`MKV`**, or **`Failed`**, pause/retry/cancel jobs, or open files in external players.
  * Runs via `DownloadService` (`dataSync` foreground service) with a live notification progress bar and task guard cleanup (`AppTaskGuardService`).

### 4. Background Playback & System Media Card (`BackgroundPlaybackService`)
* Continues audio playback smoothly when minimized or screen-locked (with smooth background-pause/auto-resume behavior when Background Playback is turned off).
* System lockscreen & notification **`MediaSessionCompat`** controls: artwork, song/video title, channel name, live seek bar, **Previous / `-15s`**, **Play/Pause**, and **Next / `+15s`**.
* Automatically pauses when another app (or phone call) takes audio focus and resumes when external playback stops unless manually paused.

### 5. Settings & Self-Updates (`SettingsTab`, `AppUpdateManager`)
* **Quality & Formats:** Default video quality (`4K` / `1080p` / `720p` / `480p`), default audio format (`M4A` / `MP3` / `OPUS`).
* **Queue & Network Controls:** **Simultaneous Downloads (`1`–`4`)**, **Wi-Fi Only Downloads** (auto-pauses on cellular and resumes cleanly on Wi-Fi), **WebView & Temp Cache** usage inspector & clear button.
* **Privacy & Engine Toggles:** **Use Browser Cookies** (ephemeral cookie forwarding via `CookieHelper`, deleted right after use), **Prefer Direct HTTP**, **Use `yt-dlp` for Instagram**, **Shields**, **Stream Sniffer Mode**, and **Background Media Playback**.
* **In-App Updates & Multi-Version Changelog:** Checks GitHub Releases every 12h (or manually in **Settings → MediaSniff App Updates**), uses a zero-rate-limit GitHub web fallback, aggregates version notes into an interactive **Changelog** viewer, downloads the APK with live progress, and launches Android's installer.

---

## 🗂️ Architecture & Module Map

| Package / Path | Files & Responsibility |
| :--- | :--- |
| **Root / App** | `MainActivity.kt` (lifecycle, share intent, clipboard check, fullscreen bars, `onTrimMemory`, service launch), `MediaSniffApp.kt` (`YoutubeDL`, `FFmpeg`, `Preferences`, `Registry` init). |
| **`core/`** | `AdBlocker.kt`, `CookieHelper.kt`, `Models.kt`, `Protocol.kt`, `SmartName.kt`, `StreamFilters.kt`. |
| **`data/`** | `AppPreferences.kt` (DataStore settings), `BrowserStateStore.kt` (tabs, shortcuts, bookmarks, recent links), `DownloadHistoryStore.kt`, `MediaRegistry.kt`. |
| **`sniffer/`** | `SnifferWebView.kt` (`MediaSniffWebView`, renderer priority, `shouldInterceptRequest`, UA metadata), `MediaSniffBridge.kt` (`@JavascriptInterface`). |
| **`engine/`** | `DownloadEngine.kt`, `YouTubeInnertubeEngine.kt`, `YtJsSandbox.kt`, `YtSabrDownloader.kt`, `HlsDashEngine.kt`, `DirectDownloader.kt`, `OnDeviceMuxer.kt`, `MediaStoreSaver.kt`, `DownloadService.kt`, `BackgroundPlaybackService.kt`, `BrowserDownloadHelper.kt`, `AppTaskGuardService.kt`, `AppUpdateManager.kt`. |
| **`ui/`** | `MainScreen.kt`, `SnifferTab.kt`, `StreamSheet.kt`, `PlaylistBatchSheet.kt`, `DownloadsTab.kt`, `SettingsTab.kt`, `MainViewModel.kt`, `Theme.kt`. |
| **`assets/`** | `assets/inject.js` (MAIN-world hooks, YT/YT Music/IG/Vimeo extraction, cosmetic ad blocking, desktop scaling, pinch fullscreen, playback state). |

---

## 🛠️ Building from Source

* **Requirements:** JDK 17, Android SDK Platform 35, Build Tools `35.0.0`, Gradle `8.11.1`.
* **Targets:** `minSdk = 29` (Android 10+), `targetSdk = 35`, ABI split `arm64-v8a` only (with R8 minification & resource shrinking + `org.apache.commons.**` ProGuard keep rules).

```powershell
cd android
.\gradlew.bat assembleRelease --no-daemon
```

Output APK: `android/app/build/outputs/apk/release/app-arm64-v8a-release.apk`

### CI / GitHub Releases & In-App Self-Updates
* Pushing a version tag (`v*`) triggers [`.github/workflows/android-apk.yml`](../.github/workflows/android-apk.yml) to build the signed `MediaSniff-<tag>-arm64-v8a.apk` plus extension/companion ZIPs and publish them to **GitHub Releases**.
* For seamless in-place updates without reinstalling, configure these GitHub Repository Secrets (`Settings → Secrets and variables → Actions`): `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD`.
