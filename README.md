<div align="center">
  <img src="icons/icon128.png" alt="MediaSniff Logo" width="112">
  <h1>MediaSniff</h1>
  <p><strong>Zero-Setup Browser Media Sniffer, In-Browser 4K Muxer &amp; Standalone Android Sniffer Browser</strong></p>
  <p>Sniff, parse, mux, and download YouTube, Instagram, Vimeo, Twitter/X, HLS (<code>.m3u8</code>), DASH (<code>.mpd</code>), and progressive video/audio streams—directly in your browser with no desktop app required, or paired with an optional native <code>yt-dlp</code> companion &amp; Android app.</p>

  <p>
    <a href="https://github.com/Bssr-cmd/mediasniff/releases/latest">
      <img src="https://img.shields.io/github/v/release/Bssr-cmd/mediasniff?style=flat-square&label=Latest%20Release" alt="Latest Release">
    </a>
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square" alt="MIT License">
    </a>
    <img src="https://img.shields.io/badge/Chrome-Manifest%20V3-4285F4?style=flat-square&logo=googlechrome&logoColor=white" alt="Chrome MV3">
    <img src="https://img.shields.io/badge/Android-10%2B%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+">
    <img src="https://img.shields.io/badge/Desktop-Windows%20%7C%20macOS%20%7C%20Linux-555555?style=flat-square" alt="Desktop Platforms">
  </p>

  <p>
    <a href="https://github.com/Bssr-cmd/mediasniff/releases/latest"><strong>⬇️ Download Latest Release</strong></a> •
    <a href="#-quick-start">Quick Start</a> •
    <a href="#-android-app">Android App</a> •
    <a href="#-how-it-works-architecture">Architecture</a> •
    <a href="#-troubleshooting">Troubleshooting</a>
  </p>
</div>

---

## 📦 Download & Choose Your Package

> **Important:** Download only the asset you need from **[Latest GitHub Releases](https://github.com/Bssr-cmd/mediasniff/releases/latest)** below.  
> Do **not** use GitHub's green **Code → Download ZIP** button to install—that downloads the entire source repository (including the Android codebase).

| What You Want | Download Asset (from Latest Release) | Size | Setup Needed |
| :--- | :--- | :--- | :--- |
| **Chrome / Edge / Brave / Vivaldi Extension** | **`mediasniff-chrome-extension.zip`** | ~230 KB | Load unpacked in `chrome://extensions/` (**works standalone**) |
| **Android App (Phone / Tablet)** | **`MediaSniff-v*-arm64-v8a.apk`** | ~97 MB | Install APK on Android 10+ (`arm64-v8a`) |
| **Windows Companion *(Optional)*** | **`mediasniff-companion-windows-x64.zip`** | ~22 KB | Run `install.bat` (auto-fetches Python, `yt-dlp`, `ffmpeg`, `deno`) |
| **macOS / Linux Companion *(Optional)*** | **`mediasniff-companion-macos-linux.zip`** | ~20 KB | Run `bash install.sh` (auto-fetches `yt-dlp`, `ffmpeg`, `deno`) |

---

## ✨ Why MediaSniff?

Modern video platforms split video and audio into adaptive chunks (`fMP4`/`CMAF`, `MPEG-TS`, `SABR`/`UMP`) behind `.m3u8` / `.mpd` manifests or client challenges. Instead of forcing every user to install a heavy desktop download manager first, **MediaSniff** puts a complete stream engine inside the browser:

* **Works Out of the Box (Zero Companion Required):** Sniffs streams live and remuxes video + audio + subtitles in pure JavaScript inside Chrome (`WASMMuxer`, `MKVMuxer`, `FMP4ToMP4Converter`, `TSToMP4Converter`) up to 4K `.mkv` / 1080p `.mp4`.
* **Stream Straight to Disk (`> 2 GB` 4K Support):** Uses the File System Access API (`downloader.html`) to write multi-hour 4K `.mkv` / `.mp4` streams directly to disk without filling RAM.
* **Optional Native Companion (`coapp`):** Lightweight native messaging bridge (~20–22 KB script bundle) that connects to `yt-dlp`, `ffmpeg`, and `deno` for native acceleration, authenticated streams, and automatic fallback back to the in-browser engine if unavailable.
* **Multi-Track Audio & Subtitle Controls:** Pick specific dubbed audio tracks, download **Audio Only**, or embed checked `.vtt`/`.srt` captions into a single `.mkv`.
* **Standalone Android Sniffer Browser:** Full Android 10+ app with multi-tab WebView, ad/tracker shields, on-device muxer + embedded `yt-dlp`, and lockscreen background playback. See [android/README.md](android/README.md).
* **Privacy-First & DRM-Respecting:** Zero cloud backend, zero analytics/tracking, ephemeral cookie handling for authenticated downloads, and explicit blocking of DRM-encrypted streams (`MediaEligibilityDetector`).

---

## 🚀 Quick Start

### Step 1: Install the Browser Extension (Required)

1. Open **[Latest GitHub Releases](https://github.com/Bssr-cmd/mediasniff/releases/latest)** and download **`mediasniff-chrome-extension.zip`**.
2. Extract it to a permanent folder on your computer (containing `manifest.json`).
   * *Ubuntu Snap Chromium users:* Extract into a non-hidden folder inside `$HOME` (e.g., `~/mediasniff` or `~/Downloads/mediasniff`). Snap confinement blocks loading unpacked extensions from dotfiles or outside `$HOME`.
3. Open your browser's extensions page:
   * Chrome / Chromium: `chrome://extensions/` • Edge: `edge://extensions/` • Brave: `brave://extensions/` • Vivaldi: `vivaldi://extensions/`
4. Turn on **Developer mode** (top-right toggle).
5. Click **Load unpacked** and select the extracted folder.
   * *(Tip: If you ever run Python inside the extension folder, always use `python3 -B` so `__pycache__` is never created.)*
6. Click the toolbar puzzle icon and **Pin** **MediaSniff**.

> You're ready to download right away! YouTube (up to 4K MKV / 1080p MP4), Instagram Reels, Vimeo, Twitter/X, and HLS/DASH streams all work without installing anything else.

---

### Step 2: Install the Optional Native Companion (`coapp`)

Install `coapp` only if you also want native **`yt-dlp` + `ffmpeg`** downloads straight to your OS `Downloads` folder.

> **Order matters:** Load the MediaSniff extension in your browser **first** (Step 1), then run the companion installer so it automatically detects your Extension ID from your browser profile. You can extract the companion ZIP into **any folder**—it does not need to be inside the extension folder.

#### 🪟 Windows (10 / 11)
1. Download **`mediasniff-companion-windows-x64.zip`** from **[Latest Releases](https://github.com/Bssr-cmd/mediasniff/releases/latest)** and extract it anywhere (e.g. `Downloads\mediasniff-companion`).
2. Double-click **`install.bat`** (or run `powershell -ExecutionPolicy Bypass -File install_coapp.ps1`).
   * Automatically locates Python (or downloads portable Python 3.12), detects your loaded MediaSniff Extension ID, registers Native Messaging in `HKCU`, and fetches `yt-dlp.exe`, `ffmpeg.exe`, and the `deno` JS runtime.
3. Click **Reload** on MediaSniff in `chrome://extensions/`.
4. **Uninstall:** Double-click `uninstall.bat`.

#### 🍎 macOS (Apple Silicon & Intel)
1. Ensure Python 3.7+ is installed (Homebrew recommended to avoid macOS Xcode CLT prompts):
   ```bash
   brew install python3
   ```
2. Download and extract **`mediasniff-companion-macos-linux.zip`**, then run inside the extracted folder:
   ```bash
   bash install.sh
   ```
   * Registers `net.mediasniff.coapp.json` for Chrome, Chrome Beta/Canary, Chromium, Edge, Brave, Vivaldi, and Arc, and fetches `yt-dlp_macos`, static `ffmpeg`, and `deno`.
3. Click **Reload** on MediaSniff in `chrome://extensions/`.
4. **Uninstall:** `bash uninstall.sh`

#### 🐧 Ubuntu & Linux (Debian, Mint, Pop!_OS, Fedora, Arch)
1. Ensure Python 3.7+ is installed:
   ```bash
   sudo apt update && sudo apt install -y python3
   ```
2. Download and extract **`mediasniff-companion-macos-linux.zip`**, then run inside the extracted folder:
   ```bash
   bash install.sh
   ```
   * Registers `net.mediasniff.coapp.json` across standard `~/.config/...` browsers plus **Snap** (`~/snap/chromium/...`, `~/snap/brave/...`) and **Flatpak** (`~/.var/app/...`) paths, and fetches `yt-dlp`, static `ffmpeg`, and `deno` (required by `yt-dlp` for YouTube JS challenges).
3. Click **Reload** on MediaSniff in `chrome://extensions/`.
4. **Uninstall:** `bash uninstall.sh`

<details>
<summary><strong>Developer / Git Clone Companion Options</strong></summary>

If you cloned the full repository (`git clone https://github.com/Bssr-cmd/mediasniff.git`), run `coapp\install.bat` (Windows) or `bash coapp/install.sh` (macOS/Linux) from the repo root.  
Both `install.sh` and `install_coapp.py` also support:
- `--extension-id <32_CHAR_ID>` — register a custom unpacked Extension ID explicitly
- `--skip-deps` — skip pre-downloading `yt-dlp` / `ffmpeg` / `deno`
- `--uninstall` — remove all Native Messaging host registrations

</details>

---

### Step 3: How to Use MediaSniff

1. **Play the video for 1–2 seconds** on YouTube, Instagram, Vimeo, Twitter/X, or any site with embedded video so streams and playlists appear.
2. **Click the MediaSniff toolbar icon** (use **Rescan** if a site loads streams lazily).
3. **Customize your download:**
   * Click the **pencil icon** beside the title to rename the file.
   * Choose a **Quality** (`2160p 4K`, `1440p`, `1080p`, `720p`, etc.).
   * Pick **Audio Tracks** and **Captions** using the pill selectors (**All / None**), and optionally check **Embed checked captions into single `.mkv`**.
4. **Pick an action:**
   * **Download:** Smart default (in-browser `.mp4` / `.mkv` muxing or `coapp` when appropriate).
   * **Mux:** Forces pure in-browser remuxing (`WASMMuxer` / `MKVMuxer`) without `coapp`.
   * **Audio:** Extracts and saves only the selected audio track in-browser.
   * **Stream to Disk:** Streams large (`> 2 GB`) 4K/HLS/DASH downloads directly to a chosen local file via `showSaveFilePicker`.
   * **yt-dlp:** Forces native acquisition via `coapp` (`yt-dlp` + `ffmpeg`).
   * **Copy URL:** Copies the selected stream URL to clipboard.

---

## 📱 Android App

Install MediaSniff natively on **Android 10+ (`arm64-v8a`)**—no PC, extension, or separate Termux setup required:

1. Open **[Latest GitHub Releases](https://github.com/Bssr-cmd/mediasniff/releases/latest)** on your phone.
2. Download **`MediaSniff-v*-arm64-v8a.apk`** and tap to install (allow **Install unknown apps** once if prompted).
3. Built-in **In-App Updater** checks GitHub Releases automatically from **Settings → MediaSniff App Updates**.

**Highlights:** Multi-tab Chromium WebView sniffer browser • Ad & tracker shields • On-device ISO BMFF/TS muxer + embedded `yt-dlp` & `FFmpeg` • Share Sheet (`ACTION_SEND`) & clipboard link detection • Background playback with lockscreen/Quick Settings media controls.  
👉 Full Android documentation & build instructions: **[android/README.md](android/README.md)**

---

## 💻 Platform & Browser Compatibility

| Platform | Architectures | Supported Browsers / Runtime | Companion Launcher |
| :--- | :--- | :--- | :--- |
| **Windows 10 / 11** | `x64`, `ARM64` | Chrome, Edge, Brave, Chromium, Vivaldi | `coapp.bat` (`HKCU` Registry) |
| **macOS** | Apple Silicon (`arm64`) & Intel (`x64`) | Chrome, Chrome Beta/Canary, Chromium, Edge, Brave, Vivaldi, Arc | `coapp.sh` (`~/Library/Application Support/...`) |
| **Linux** | `x86_64`, `aarch64` (`arm64`) | Chrome (`.deb`/`.rpm`), Chromium (`.deb`/Snap/Flatpak), Edge, Brave, Vivaldi | `coapp.sh` (`~/.config/...`, Snap, Flatpak) |
| **Android** | `arm64-v8a` | Standalone Kotlin + Compose + WebView App (Android 10+) | Embedded on-device engine + `youtubedl-android` |

---

## ⚙️ How It Works (Architecture)

MediaSniff coordinates four isolated execution contexts inside Chrome Manifest V3 plus the optional native host:

```mermaid
flowchart TB
    subgraph Page["Tab Context"]
        INJ["content/inject.js (MAIN World)<br/>Hooks fetch, XHR, Hls.js, HTMLMediaElement,<br/>PerformanceObserver, YT/Vimeo/IG Globals"]
        CNT["content/content.js (ISOLATED World)<br/>SPA listeners, DOM bridge,<br/>In-Tab Fetch Proxy (YT_FETCH_CHUNK)"]
        INJ -->|window.postMessage| CNT
    end

    subgraph SW["Background Service Worker (background/service-worker.js)"]
        WR["chrome.webRequest Listener<br/>HLS / DASH / Direct Media / googlevideo Sniffer"]
        REG["mediaRegistry (Tab Map + session storage)"]
        DNR["declarativeNetRequest Session Rules<br/>Referer, Origin & User-Agent Overrides"]
        RTR["Routing Orchestrator & fallbackTracker<br/>START_DOWNLOAD -> Native vs Offscreen"]
        WR --> REG
        CNT -->|YOUTUBE_DATA / VIMEO_DATA /<br/>INSTAGRAM_DATA / MANIFEST_DETECTED| REG
    end

    subgraph Off["Offscreen Engine & MV3 Sandbox (background/offscreen.js + sandbox.js)"]
        TASK["DownloadTask Controller<br/>YouTube / Stream / Mux / Audio-Only"]
        YTDL["YouTubeDownloader<br/>Innertube, WebPO Minting, SABR/UMP,<br/>V8 Sandbox Solver, Ranged Chunks"]
        SEGD["SegmentDownloader<br/>8-way Concurrent Fetch + Retries"]
        MUX["WASMMuxer / MKVMuxer / FMP4ToMP4Converter / TSToMP4Converter"]
        TASK --> YTDL
        TASK --> SEGD
        YTDL --> MUX
        SEGD --> MUX
        MUX -->|URL.createObjectURL + TRIGGER_DOWNLOAD_SAVE| SAVE1["chrome.downloads -> Browser Downloads"]
    end

    subgraph Nat["Optional Native Companion Host (coapp/coapp.py)"]
        SH["coapp.sh (macOS/Linux) / coapp.bat (Windows)"]
        PY["Stdio 4-byte Length-Prefixed JSON Loop<br/>+ Ephemeral 0600 Netscape Cookies"]
        YTDLP["yt-dlp + ffmpeg Remuxing"]
        SH --> PY --> YTDLP --> SAVE2["OS Downloads Directory"]
    end

    POP["popup/popup.js & downloader.html"] <-->|GET_MEDIA / START_DOWNLOAD / Progress| RTR
    RTR -->|In-Browser Pipeline| TASK
    RTR <-->|chrome.runtime.connectNative| SH
    RTR -.->|Mid-stream Native Error Fallback| TASK
    TASK <-->|SET_YT_CLIENT_HEADERS / YT_FETCH_CHUNK_SW| DNR
```

See [ROUTING.md](ROUTING.md) for the routing decision matrix, duplicate-fallback lock, error classification codes (`ERROR_TYPE`), and cookie isolation policy.

<details>
<summary><strong>Detailed Pipelines &amp; Module Map (YouTube, Instagram, Vimeo, HLS/DASH, Muxers)</strong></summary>

### 1. YouTube Pipeline
```mermaid
flowchart LR
    A["YouTube Page / SPA<br/>(watch / shorts / live)"] -->|MAIN world + _ytPlayerCache| B["inject.js<br/>movie_player + get_watch + Waa/GenerateIT + ?pot="]
    A -->|Tab URL + Watch Hydrate| C["GET_MEDIA Self-Healing Hydration<br/>(no page reload required)"]
    B --> D["service-worker.js<br/>mediaRegistry + SPA preservation"]
    C --> D
    D --> E{"Routing Decision"}
    E -->|Explicit yt-dlp button & coapp connected| F["coapp.py -> yt-dlp + ffmpeg + ffprobe"]
    E -->|In-Browser Download / Mux / Audio / Fallback| G["offscreen.js DownloadTask.downloadYouTube"]

    subgraph YTPipe["In-Browser YouTube Resolution, SABR & WebPO Recovery"]
        G --> H["1. YouTubeDownloader.getDownloadUrl<br/>VISIONOS / IOS / ANDROID_VR / ANDROID / TVHTML5 / WEB (SAPISIDHASH)<br/>+ MV3 V8 Sandbox n-sig Solver + Attestation WebPO Minting"]
        H -->|"Primary Adaptive (MP4/WebM/Opus/Dubs)"| I["_downloadChunkedDirect<br/>4 MB Range chunks, 3x Retry + YT_FETCH_CHUNK_SW"]
        H -->|"SABR-Only Formats"| S["SabrDownloader (lib/yt-sabr.js)<br/>UMPReader + ProtoWriter/Reader"]
        H -->|"Fallback hlsManifestUrl"| J["_downloadYouTubeHlsCandidate<br/>HLSParser + SegmentDownloader"]
        I --> L["WASMMuxer -> .mp4 | MKVMuxer -> .mkv"]
        S --> L
        J --> L
    end
```

* **Zero-Reload SPA Detection:** `content/inject.js` caches per-video player payloads (`_ytPlayerCache`), harvests live `poToken`s (`serviceIntegrityDimensions.poToken`, `Waa/GenerateIT`, `?pot=`), and refreshes `/youtubei/v1/get_watch` on `yt-navigate-*` / `history.pushState`. `GET_MEDIA` also runs `hydrateYouTubeTabFromWatchPage()` if an SPA transition outran the content script.
* **Challenge & Stream Recovery (`lib/youtube-downloader.js`, `lib/yt-player-solver.js`, `lib/yt-sabr.js`, `sandbox.js`):** Rotates Innertube clients, solves `base.js` `n`-challenge and signature ciphers inside Chrome's MV3 V8 sandbox (`sandbox.html`), mints BotGuard WebPO tokens, downloads via 4 MB `Range` chunks or `SabrDownloader`, and falls back to `innertube_hls` if needed.

### 2. Instagram, Vimeo, Twitter/X, HLS & DASH
* **Instagram (`findInstagramMediaNodes` + `mergeInstagramFormats`):** Recursively scans GraphQL/fetch JSON and hydration `<script>` blocks for progressive `video_versions` and XML `video_dash_manifest`, automatically routing HD DASH variants through `downloadMux()` (`WASMMuxer` + `FMP4ToMP4Converter`).
* **Vimeo & Wistia:** Captures `playerConfig` / `window.vimeo.config` progressive MP4s and `vimeocdn.com` `master.json` HLS manifests while filtering mid-path `.m3u8/seg-*.ts` noise on multi-lecture pages.
* **HLS & DASH (`lib/hls-parser.js`, `lib/dash-parser.js`, `lib/segment-downloader.js`):** Supports multivariant `.m3u8`, `#EXT-X-MEDIA` audio/subtitle renditions, `#EXT-X-MAP`, `#EXT-X-BYTERANGE`, `AES-128`, ID3v2-prefixed ADTS AAC audio, and `<MPD>` `SegmentTemplate`/`SegmentList` with 8-way concurrent fetching and `DRM_PROTECTED` detection.

### 3. In-Browser Container Muxers
```mermaid
flowchart TD
    IN["videoBuffer + audioBuffer (optional)"] --> DET["WASMMuxer.detectFormat<br/>(ftyp/styp/moov/moof -> mp4 | 0x47/ID3 -> ts | 1A45DFA3 -> webm)"]
    DET -->|WebM detected on YouTube| NAT["Escalate to TRIGGER_NATIVE_MUX<br/>(coapp ffmpeg if installed)"]
    DET -->|MP4 + MP4, unfragmented| STD["WASMMuxer.muxStandardMP4<br/>Merge traks & rebase stco/co64 offsets"]
    DET -->|fMP4 Video/Audio fragments| FMP4["FMP4ToMP4Converter.convert<br/>Parse moof/traf/trun -> flatten stsz/stts/stco/ctts<br/>Fallback: WASMMuxer.muxFMP4"]
    DET -->|MPEG-TS + MPEG-TS or ID3/ADTS AAC| TS["TSToMP4Converter.convertMux<br/>demuxTS PAT/PMT/PES (0x47 aligned)<br/>+ parseRawAdtsAudio (ID3v2 skip + ADTS frames)<br/>-> buildMP4Blob (AVCC + esds AAC)"]
    DET -->|Cross-format MP4 + TS or TS + MP4| CROSS["Convert TS track -> MP4 via TSToMP4Converter<br/>then combine with MP4/fMP4 muxer"]
    STD --> VAL["WASMMuxer.validateMP4<br/>Verify ftyp, moov, mdat, video & audio traks"]
    FMP4 --> VAL
    TS --> VAL
    CROSS --> VAL
    VAL --> BLOB["Final Playable video/mp4 Blob"]
```

* **`MKVMuxer` (`lib/mkv-muxer.js`):** Pure-JS Matroska muxer supporting 4K VP9/AV1/H.264 + Opus/AAC + multiple dubbed audio tracks + embedded UTF-8 WebVTT/SRT/XML subtitles (`muxToArrayBuffer` or `muxToWritable` direct to disk).
* **`FMP4ToMP4Converter` (`lib/fmp4-converter.js`) & `TSToMP4Converter` (`lib/ts-converter.js`):** Rebuilds flat progressive `isom` `.mp4` sample tables (`stts`, `stsz`, `stco`/`co64`, `ctts`, `stss`) and demuxes MPEG-TS PAT/PMT/PES or ID3v2+ADTS AAC streams into `AVCC` + `esds` MP4s.

### 4. Module Map

| Component | File Path | Responsibility |
| :--- | :--- | :--- |
| **Manifest** | `manifest.json` | MV3 permissions (`webRequest`, `declarativeNetRequest`, `offscreen`, `cookies`, `nativeMessaging`), `sandbox.html`, `MAIN` + `ISOLATED` scripts. |
| **MV3 V8 Sandbox** | `sandbox.html`, `sandbox.js`, `lib/yt-player-solver.js` | Evaluates YouTube `base.js` `n`-challenge / signature ciphers & BotGuard WebPO attestation scripts. |
| **Main-World Sniffer** | `content/inject.js` | Hooks `fetch`, `XHR`, `Hls.js`, `PerformanceObserver`, WebPO/`?pot=`, and YouTube/Vimeo/IG objects. |
| **Content Bridge** | `content/content.js` | Relays streams, handles SPA reset events, and proxies `YT_FETCH_CHUNK` / `MS_TRIGGER_INJECT_SCAN`. |
| **Service Worker** | `background/service-worker.js` | `mediaRegistry`, `webRequest` sniffer, DNR session header rules, Native vs. Offscreen routing, `fallbackTracker`. |
| **Offscreen Worker** | `background/offscreen.js` | Executes `DownloadTask` (`youtube`, `stream`, `mux`), orchestrates `SegmentDownloader`, `WASMMuxer`, and `MKVMuxer`. |
| **YouTube Engine** | `lib/youtube-downloader.js`, `lib/yt-sabr.js` | Multi-client Innertube, WebPO minting, pure-JS UMP/SABR streaming, 4 MB ranged chunk recovery. |
| **Muxers & Parsers** | `lib/muxer.js`, `mkv-muxer.js`, `fmp4-converter.js`, `ts-converter.js`, `transmuxer.js`, `hls-parser.js`, `dash-parser.js`, `segment-downloader.js`, `smartname.js`, `media-eligibility.js` | Pure-JS `.mkv`/`.mp4` muxing, TS/ID3-ADTS conversion, HLS/DASH parsing, 8-way segment downloading, DRM eligibility checks, Unicode filename sanitization. |
| **Popup & Streaming UI** | `popup/popup.js`, `popup/popup.html`, `downloader.js`, `downloader.html`, `shared/protocol.js` | Quality/track controls, inline renaming, progress & cancellation, File System Access API disk streaming, native protocol schemas. |
| **Companion Host** | `coapp/coapp.py`, `coapp/platform_bins.py` | Cross-platform Native Messaging host wrapping `yt-dlp` and `ffmpeg` with ephemeral `0600` cookies and process-group cancellation. |
| **Installers & Packager** | `coapp/install_coapp.py`, `coapp/install.sh`, `coapp/install.bat`, `coapp/install_coapp.ps1`, `package_release.py` | Browser registration, binary setup (`yt-dlp`, `ffmpeg`, `deno`), and clean release ZIP packaging. |

</details>

---

## 📦 Building Release Packages Locally

*(Always invoke Python with `-B` so `__pycache__` directories are never created inside the extension root.)*

```bash
python3 -B package_release.py
```

Generates three clean, separate archives in `dist/`:
1. `dist/mediasniff-chrome-extension.zip` — Chrome/Chromium extension only (~230 KB)
2. `dist/mediasniff-companion-windows-x64.zip` — Windows companion installer & host scripts (~22 KB; pass `--bundle-binaries` if you want to embed local `.exe`/Python binaries)
3. `dist/mediasniff-companion-macos-linux.zip` — macOS & Linux companion installer & host scripts (~20 KB, LF line endings, `0755` permissions)

GitHub Actions ([.github/workflows/android-apk.yml](.github/workflows/android-apk.yml)) automatically builds these three ZIPs plus `MediaSniff-<tag>-arm64-v8a.apk` on every `v*` tag release.

---

## 🛠️ Troubleshooting

* **Chrome refuses to load unpacked extension (`Cannot load extension with file or directory name __pycache__`):**
  * Delete any `__pycache__` folder inside the extension folder and run local scripts with `python3 -B`.
* **`yt-dlp` fails with `n challenge solving failed` or `Requested format is not available` (`JS runtimes: none`):**
  * `yt-dlp` needs **Deno** as an external JS runtime for YouTube challenges. Re-run `install.bat` (Windows) or `bash install.sh` (macOS/Linux), or install Deno manually:
    * **Windows:** `irm https://deno.land/install.ps1 | iex`
    * **macOS:** `brew install deno` (or `curl -fsSL https://deno.land/install.sh | sh`)
    * **Linux:** `curl -fsSL https://deno.land/install.sh | sh`
* **Companion App Not Found (`NATIVE_UNAVAILABLE`):**
  * Ensure the extension was loaded in Chrome **before** running the companion installer, then click **Reload** in `chrome://extensions/`.
  * **macOS:** Check `~/Library/Application Support/Google/Chrome/NativeMessagingHosts/net.mediasniff.coapp.json` and check `coapp.log`.
  * **Linux:** Check `~/.config/google-chrome/NativeMessagingHosts/net.mediasniff.coapp.json` (or `~/snap/chromium/common/chromium/NativeMessagingHosts/` for Snap Chromium).
  * **Windows:** Check `HKCU:\Software\Google\Chrome\NativeMessagingHosts\net.mediasniff.coapp`.
  * **Custom Extension ID:** Run `bash install.sh --extension-id <YOUR_ID>` or `python install_coapp.py --extension-id <YOUR_ID>`.
* **YouTube / Twitter / Vimeo stream not appearing immediately:**
  * Play the video for 1–2 seconds or click **Rescan** in the MediaSniff popup.

---

## 🤝 Contributing & Policy

Contributions, bug reports, and site-extractor fixes are welcome via [GitHub Issues](https://github.com/Bssr-cmd/mediasniff/issues) and Pull Requests.  
MediaSniff is intended strictly for downloading media you have permission to save and intentionally blocks DRM-protected streams (`Widevine`, `PlayReady`, `FairPlay`, `SAMPLE-AES`).

## 📄 License

Distributed under the MIT License. See [LICENSE](LICENSE) for full terms.
