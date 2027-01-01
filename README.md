<div align="center">
  <img src="icons/icon128.png" alt="MediaSniff Logo" width="108">
  <h1>MediaSniff</h1>
  <p><strong>Open-Source Media Sniffer &amp; Download Engine for Desktop Browsers and Android</strong></p>
  <p>One repository, two standalone apps — a Chromium MV3 Extension (with an optional <code>yt-dlp</code> + <code>FFmpeg</code> companion) and a Kotlin Jetpack Compose Android Sniffer Browser, both powered by an in-app YouTube pipeline.</p>

  <p>
    <a href="https://github.com/Bssr-cmd/mediasniff/releases/latest">
      <img src="https://img.shields.io/github/v/release/Bssr-cmd/mediasniff?style=flat-square&label=Latest%20Release" alt="Latest Release">
    </a>
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square" alt="MIT License">
    </a>
    <img src="https://img.shields.io/badge/Chrome%20%7C%20Edge%20%7C%20Brave-Manifest%20V3-4285F4?style=flat-square&logo=googlechrome&logoColor=white" alt="Chrome MV3">
    <img src="https://img.shields.io/badge/Android-10%2B%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+">
    <img src="https://img.shields.io/badge/Desktop-Windows%20%7C%20macOS%20%7C%20Linux-555555?style=flat-square" alt="Desktop Platforms">
  </p>

  <p>
    <a href="https://github.com/Bssr-cmd/mediasniff/releases/latest"><strong>⬇️ Download Latest Release</strong></a> •
    <a href="#-two-apps-one-engine">Desktop vs Android</a> •
    <a href="#-browser-extension-desktop">Browser Extension</a> •
    <a href="#-android-app-mobile">Android App</a> •
    <a href="#-youtube-engine-spotlight">YouTube Engine</a> •
    <a href="#-privacy-permissions--security">Privacy &amp; Security</a>
  </p>
</div>

<p align="center">
  <img src="assets/extension/demo.gif" alt="MediaSniff Browser Extension Demo" width="760">
</p>

---

## 📦 Download & Choose Your App

> **Important:** Download only the release archive/APK you want from **[Latest GitHub Releases](https://github.com/Bssr-cmd/mediasniff/releases/latest)** below.  
> Do **not** use GitHub's green **Code → Download ZIP** button to install — that downloads the full multi-platform source repo (Extension + Companion + Android Studio project).

| Platform | Asset to Download | Approx. Size | Notes |
| :--- | :--- | :--- | :--- |
| **Desktop Extension** (`Chrome` / `Edge` / `Brave` / `Vivaldi`) | **`mediasniff-chrome-extension.zip`** | ~278 KB | Load unpacked in `chrome://extensions/` — **works standalone** |
| **Desktop Companion** *(Optional, Windows)* | **`mediasniff-companion-windows-x64.zip`** | ~24 KB | Run `install.bat` — only needed if you explicitly choose native `yt-dlp` |
| **Desktop Companion** *(Optional, macOS / Linux)* | **`mediasniff-companion-macos-linux.zip`** | ~21 KB | Run `bash install.sh` — only needed if you explicitly choose native `yt-dlp` |
| **Android App** (`Android 10+`, `arm64-v8a`) | **`MediaSniff-v*-arm64-v8a.apk`** | ~56 MB | Install directly on phone/tablet — full browser + downloader (`android/`) |

---

## 🔀 Two Apps, One Engine

| Capability | 🌐 Browser Extension (`root`) | 📱 Android App ([`android/`](android/README.md)) |
| :--- | :--- | :--- |
| **Form Factor** | Chrome / Edge / Brave / Vivaldi Extension (Popup & native **Side Panel**) | Standalone Sniffer Browser (Kotlin + Jetpack Compose + Chromium WebView) |
| **In-App YouTube Engine** | Innertube, V8 Sandbox cipher/PO solver, SABR/UMP, Invidious/Piped/Cobalt | `YouTubeInnertubeEngine`, `YtJsSandbox`, `YtSabrDownloader`, Invidious/Cobalt |
| **Container Muxing** | Pure-JS **4K `.mkv`** (`MKVMuxer`) & **1080p `.mp4`** (`WASMMuxer`), multi-audio, `.vtt`/`.srt` | On-device **4K `.mkv`** & **1080p `.mp4`** (`OnDeviceMuxer` + bundled FFmpeg), multi-audio, `.vtt` |
| **Large Streams & Playlists** | Dynamic **Playlist** tab (`1×–4×` parallel), **Stream to Disk** (`> 2 GB` via File System Access), `Downloads/<Playlist>/` | **Playlist Batch Queue** (`PlaylistBatchSheet`), `1–4` parallel, **Wi-Fi Only** toggle, `Downloads/MediaSniff/<Playlist>/` |
| **Audio Tagging** | Cover art + tags in `.m4a`, `.mp3` (`ID3v2.3`), `.ogg`/`.opus`, `.webm` | Cover art + metadata embedded into `.m4a`, `.mp3`, `.opus` via bundled FFmpeg |
| **Optional `yt-dlp`** | Local Native Messaging companion (`coapp`) when selected | Embedded `youtubedl-android` + `FFmpeg` (with in-app `yt-dlp` updater) |
| **Extras** | Light/Dark theme, persistent queue & history | Ad/Tracker Shields, Background Audio Player + Lockscreen card, Bookmarks, Self-Updater |

---

## 🎯 YouTube Engine Spotlight

Both platforms share the same core philosophy: **resolve and mux media directly inside your device** instead of relying on third-party web converters:

* **Multi-Client Innertube Resolution:** Rotates YouTube client profiles (`VISIONOS`, `IOS`, `ANDROID_VR`, `ANDROID`, `TVHTML5`, `WEB`) and computes `SAPISIDHASH` auth headers when signed in.
* **Sandboxed Signature & BotGuard WebPO Solving:** Solves `base.js` `signatureCipher` / `n`-challenges inside Chrome's isolated MV3 V8 `sandbox.html` (and `YtJsSandbox` on Android) and mints Proof-of-Origin tokens.
* **SABR / UMP Streaming (`SabrDownloader` / `YtSabrDownloader`):** Parses `application/vnd.yt-ump` chunks cleanly with automated transient retries and fallback host rotation.
* **4 MB Concurrent Range Chunking + Tab Proxy Fallback:** Fetches streams in 4 MB concurrent `Range` chunks with CDN `fallback_host` recovery and optional Invidious/Piped/Cobalt fallbacks if all direct paths fail.
* **Playlists & Mixes:** Automatically detects `PL...`, `OLAK...`, and `RD...` playlists/mixes, lets you cherry-pick items and quality (`4K`–`360p`, `M4A`, `MP3`), and saves cleanly into playlist subfolders.

---

## 🌐 Browser Extension (Desktop)

* **Popup & Chrome Side Panel Toggle:** Click the top-right Sidebar button to dock MediaSniff into Chrome's **Side Panel** (the toolbar icon then switches exclusively to toggling the Sidebar; click the icon inside the Sidebar to switch back to Popup mode).
* **Persistent Downloads Tab & History:** Track active progress, reveal completed files in Explorer/Finder (`📁`), click **Retry Failed**, and keep download queues across popup closes or browser restarts.
* **Stream to Disk (`> 2 GB` Support):** Streams multi-GB videos and playlists directly to disk using the File System Access API (`downloader.html`), with **`1×`–`4×` Parallel downloads** configurable in Preferences.
* **Multi-Audio, Subtitles & Audio Cover Art:** Choose dubbed audio tracks, download **Audio Only** with cover art + metadata across `.m4a`, `.mp3`, `.ogg`/`.opus`, and `.webm`, or mux multi-audio + captions into `.mkv`.
* **Light & Dark Mode:** Follows system theme or toggles manually (`System` / `Light` / `Dark`).

| Tracks, Multi-Audio & Captions | Downloads Queue & History | Preferences & Parallelism |
| :---: | :---: | :---: |
| <img src="assets/extension/tracks-advanced.png" alt="Tracks, Multi-Audio and Captions" width="260" /> | <img src="assets/extension/downloads-history.png" alt="Downloads Queue and History" width="260" /> | <img src="assets/extension/preferences.png" alt="Preferences and Parallel Downloads" width="260" /> |

### Install the Extension

1. Download **`mediasniff-chrome-extension.zip`** from **[Latest GitHub Releases](https://github.com/Bssr-cmd/mediasniff/releases/latest)** and extract it to a permanent folder.
   * *Ubuntu Snap Chromium note:* Extract into a non-hidden directory inside `$HOME` (e.g. `~/mediasniff`).
2. Open `chrome://extensions/` (`edge://extensions/`, `brave://extensions/`, or `vivaldi://extensions/`).
3. Enable **Developer mode** → click **Load unpacked** → select the extracted folder.
   * *(If running Python inside the folder, always pass `-B` so `__pycache__` is not created.)*
4. Pin **MediaSniff** to your toolbar.

<details>
<summary><strong>Optional Desktop Companion Setup (<code>coapp</code> — Only If You Want Native <code>yt-dlp</code> + <code>FFmpeg</code>)</strong></summary>

Load the extension **first**, then extract the companion archive for your OS and run its installer so it auto-detects your Extension ID:

* **Windows (10/11):** Extract `mediasniff-companion-windows-x64.zip` and run **`install.bat`** (uninstall with `uninstall.bat`).
* **macOS:** Ensure `brew install python3`, extract `mediasniff-companion-macos-linux.zip`, and run **`bash install.sh`**.
* **Linux:** Ensure `python3`, extract `mediasniff-companion-macos-linux.zip`, and run **`bash install.sh`** (supports Snap and Flatpak Chromium paths).

Click **Reload (`↻`)** in `chrome://extensions/` after installing. Advanced flags: `--extension-id <ID>`, `--skip-deps`, `--uninstall`.

</details>

---

## 📱 Android App (Mobile)

MediaSniff for Android is a complete, standalone mobile sniffer browser and downloader housed under [`android/`](android/) — **no PC or extension needed**.

* **Ad-Free Sniffer Browser:** Built-in Ad & Tracker shields, movable Sniffer pill, multi-tab saving, bookmarks, quick shortcuts, desktop viewport scaling, pinch-zoom fullscreen, and Android **Share** intent capture.
* **Full On-Device Engine + Embedded `yt-dlp`:** Downloads YouTube (`2160p 4K` MKV / `1080p` MP4 / SABR / WebPO), playlists into `Downloads/MediaSniff/<Playlist>/`, Instagram, Vimeo, X, HLS, and DASH, with **Audio Cover Art** embedding.
* **Background Playback & Queue Controls:** Lockscreen `MediaSessionCompat` player card, **1–4 simultaneous downloads**, **Wi-Fi Only** auto-pause/resume, search/filter chips, cache cleaner, changelog viewer, and in-app APK updater.

👉 **[Read the full Android guide & build documentation → `android/README.md`](android/README.md)**

| Live Demo (`1×`) | Sniffer Browser | Downloads & Formats | Quality & Engine Settings |
| :---: | :---: | :---: | :---: |
| <img src="assets/android/demo.gif" alt="MediaSniff Android Live Demo" width="195" /> | <img src="assets/android/home-browser.jpg" alt="Android Sniffer Start Page" width="195" /> | <img src="assets/android/downloads.jpg" alt="Android Downloads Tab" width="195" /> | <img src="assets/android/settings.jpg" alt="Android Settings" width="195" /> |

---

## 🔒 Privacy, Permissions & Security

MediaSniff runs locally on your device with transparent network behavior:

* **No MediaSniff-Owned Cloud Backend:** Media sniffing, manifest parsing, standard AES-128 HLS decryption, cipher solving, and muxing run locally in your browser/app (or optional local `coapp`).
* **Zero First-Party Analytics or Telemetry:** No analytics SDK, tracking pixel, crash reporter, or ad network exists anywhere in the repo.
* **Third-Party Fallback Disclosure:** Only if all direct YouTube resolution paths fail, fallback resolution queries public `Invidious`, `Piped`, or `Cobalt` instances, which receive your IP and requested YouTube video ID or URL.
* **Android Update Checks:** The Android app checks `github.com/Bssr-cmd/mediasniff/releases/latest` (periodically via `AppUpdateManager`, plus manual **Update `yt-dlp`**) solely to fetch release updates—no telemetry or user data is sent.
* **Header Sanitization & Scoped Cookie Handling:**
  * In the browser extension, `webRequest.onSendHeaders` only caches `Referer`, `Origin`, and `Authorization` inside a bounded (500-entry, 10-minute TTL) in-memory map (`requestHeadersCache`) for extension-initiated (`initiatorDomains`) CDN rules; `Authorization` is only sent to the exact origin that supplied it and is never forwarded cross-origin to third-party CDN hosts.
  * `Cookie` headers are excluded by `storeRequestHeaders()` and `buildDnrModifyHeaders()`, and `stripSensitiveMediaFields()` strips captured `requestHeaders` before writing to `chrome.storage` or sending items to popup/sidepanel UI scripts.
  * Delegated cookies for optional `coapp` / Android `yt-dlp` downloads are written to OS-restricted temporary files (`0600` on POSIX, user/app-private temp on Windows and Android) and deleted immediately on completion; Android's WebView maintains ordinary browser session cookies inside its app sandbox (with cloud backup disabled via `allowBackup="false"`).
* **DRM Policy:** DRM-encrypted streams (`Widevine`, `PlayReady`, `FairPlay`, `SAMPLE-AES`) are detected (`MediaEligibilityDetector`) and refused rather than circumvented.

See [ROUTING.md](ROUTING.md) for the complete routing matrix, error codes, and header isolation rules.

<details>
<summary><strong>Extension Permissions Explained (<code>manifest.json</code> v1.0.9)</strong></summary>

| Permission | Scope | Why MediaSniff Needs It |
| :--- | :--- | :--- |
| `webRequest` + `<all_urls>` | Required | Detects video/audio streams and `.m3u8`/`.mpd` manifests in network traffic and reads non-cookie `Referer`/`Origin`/`Authorization` headers needed by CDNs. |
| `declarativeNetRequest` | Required | Temporarily applies `Referer`, `Origin`, and same-origin `Authorization` / `User-Agent` rules scoped strictly to extension-initiated fetches (`initiatorDomains` / `tabIds: [-1]`) so CDN requests succeed. |
| `cookies` | Required | Computes YouTube `SAPISIDHASH` auth headers in-browser and passes ephemeral session cookies on demand when running authenticated native `yt-dlp` jobs. |
| `offscreen` | Required | Keeps MV3 downloads, segment fetching, and JS/WASM muxing alive after closing the popup. |
| `downloads` | Required | Saves finished streams into `Downloads/<Playlist>/`, reveals files in Explorer/Finder, and reconciles queue state via `chrome.downloads.onChanged`. |
| `storage` | Required | Saves preferences, temporary Stream-to-Disk batch config, and local queue/history state. |
| `scripting` + `activeTab` | Required | Injects page media listeners on demand when rescanning open tabs. |
| `sidePanel` | Required | Powers the Chrome Side Panel toggle and responsive sidebar view. |
| `nativeMessaging` | Required | Declared upfront so optional local `coapp` detection works without a runtime prompt when the user chooses native `yt-dlp` mode. |
| `tabs` | **Optional** (`optional_permissions`) | Optional extra tab inspection controlled by the Preferences toggle. |

</details>

---

## 📂 Repository Structure & Building Releases

```text
mediasniff/
├── manifest.json, background/, popup/, content/, lib/, shared/   # Browser Extension (MV3)
├── coapp/                                                        # Optional Native Companion (Python / yt-dlp / FFmpeg)
├── android/                                                      # Standalone Android App (Kotlin + Compose) -> android/README.md
├── assets/                                                       # README screenshots, GIFs & demo clips (excluded from extension ZIP)
│   ├── extension/
│   └── android/
├── package_release.py                                            # Builds Extension + Companion ZIPs in dist/
├── CHANGELOG.md                                                  # Unified release history (Extension + Android)
└── ROUTING.md                                                    # Routing matrix & header/cookie isolation spec
```

```bash
# Rebuild extension & companion release ZIPs locally into dist/
python3 -B package_release.py
```

On every `v*` tag push, [`.github/workflows/android-apk.yml`](.github/workflows/android-apk.yml) builds all three release archives plus `MediaSniff-<tag>-arm64-v8a.apk`.

---

## 🛠️ Troubleshooting

* **Chrome refuses to load unpacked extension (`__pycache__`):** Delete any `__pycache__` folder inside the extension directory and run Python with `-B`.
* **Very long 1440p/4K videos (`> 1.9 GB`) fail browser Blob save:** Chrome limits single-Blob `downloads.download` saves in `offscreen.js` to ~1.9 GB; use **Stream to Disk** (under **Tracks & Advanced ▾**) or **yt-dlp** mode.
* **`yt-dlp` JS runtime warning:** Re-run `install.bat` / `bash install.sh` to fetch **Deno**.
* **Companion App Not Found (`NATIVE_UNAVAILABLE`):** Load the extension **before** running the companion installer, then click **Reload (`↻`)** in `chrome://extensions/`.
* **Stream-to-Disk folder picker says `"contains system files"`:** Chrome blocks `showDirectoryPicker` directly on the Windows root `Downloads` folder — use standard **Download** / **Save to Downloads/`<Playlist>`/** or select a subfolder inside `Downloads`.

---

## 🤝 Contributing & License

Issues and pull requests are welcome via **[GitHub Issues](https://github.com/Bssr-cmd/mediasniff/issues)**.  
Released under the [MIT License](LICENSE) for media you have permission to download.
