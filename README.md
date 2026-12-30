<div align="center">
  <img src="icons/icon128.png" alt="MediaSniff Logo" width="128">
  <h1>MediaSniff</h1>
  <p><strong>Advanced Media Sniffer &amp; High-Resolution Stream Downloader for Chrome &amp; Chromium Browsers</strong></p>
  <p>Intercept, parse, mux, and download YouTube, Instagram, Vimeo, Twitter/X, HLS, DASH, and progressive streams with an in-browser ISO BMFF/TS muxer and an optional cross-platform native companion app on Windows, macOS, and Linux.</p>
</div>

<br />

## 📖 What is MediaSniff?

Modern streaming platforms (YouTube, Instagram, Twitter/X, Vimeo, and video portals) rarely serve high-resolution video as plain progressive `.mp4` files. Instead, video and audio are split into separate adaptive tracks, sliced into fragmented MP4 (`fMP4`/`CMAF`), MPEG-TS (`.ts`), or ADTS AAC chunks across `.m3u8` / `.mpd` manifests, or guarded by client signatures, header checks, and ranged byte-streaming limits.

**MediaSniff** solves this with a **dual-engine architecture** across **Windows**, **macOS**, and **Linux (Ubuntu, Debian, Fedora, Arch, Mint, Pop!_OS)**:

1. **In-Browser Muxing & Stream Engine (Zero Extra Setup — Works Everywhere):**
   Runs inside a Chrome Manifest V3 extension using `content/inject.js`, `background/service-worker.js`, an MV3 sandbox (`sandbox.html` / `sandbox.js`), and a background `background/offscreen.js` document. Downloads separate video/audio tracks, UMP/SABR streams, and HLS/DASH segments concurrently and remuxes them in-browser into validated standard `.mp4` (`WASMMuxer`, `FMP4ToMP4Converter`, `TSToMP4Converter`) or pure-JS Matroska `.mkv` (`MKVMuxer` for 4K VP9/AV1/H.264 + Opus/AAC + multi-audio + embedded subtitles).
2. **Cross-Platform Native Companion App (`coapp` — Optional Native `yt-dlp` Acceleration):**
   Connects over Chrome's Native Messaging API (`chrome.runtime.connectNative`) to `coapp/coapp.py`, wrapping `yt-dlp`, `ffmpeg`, and `ffprobe` on **Windows**, **macOS**, and **Ubuntu/Linux** for native `yt-dlp` downloads, multi-language audio/subtitle muxing, and integrity checks directly into your system `Downloads` folder, with automatic fallback back to the in-browser engine if `coapp` is unavailable or fails.

---

## 📱 Android App (MediaSniff Browser & Downloader APK)

Install MediaSniff natively on **Android 10+ (`arm64-v8a`)** phones—no PC, Chrome extension, or `yt-dlp` setup needed:

1. Open the **[Latest GitHub Release](https://github.com/Bssr-cmd/mediasniff/releases/latest)** on your phone.
2. Under **Assets**, tap **`MediaSniff-v1.0.1-arm64-v8a.apk`** (or the latest release APK) to download.
3. Open the downloaded `.apk` file (tap **Allow from this source** once if Android asks) and tap **Install**.

### What the Android App Includes
* **Sniffer Browser with Multi-Tab Persistence & Ad/Tracker Shields:** Browse YouTube, Instagram, Vimeo, X/Twitter, or embedded video sites cleanly with automatic stream sniffing (or turn Sniffer OFF to browse normally).
* **On-Device Downloader & ISO BMFF/MPEG-TS Muxer + Optional `yt-dlp`:** Download & mux adaptive HLS/DASH/MP4 video + selectable audio tracks locally on device, with smart naming, duration/thumbnail preview, and Share Sheet / Paste Link support.
* **Background Playback & System Media Controls:** Continue audio playback when minimizing or locking your screen, with lockscreen/notification artwork, seekbar, Previous/Play/Pause/Next controls, and auto-pause/resume around other audio apps.
* **Full Screen Mode & Custom Shortcuts:** Edge-to-edge site fullscreen with draggable Exit capsule, customizable Start Page quick shortcuts, and Recent Links.

See [android/README.md](android/README.md) for full Android architecture, detailed feature documentation, build instructions, and troubleshooting.

---

## 💻 Platform & Browser Compatibility (Desktop Extension)

| Operating System | Architectures | Supported Browsers | Native Companion Launcher |
| :--- | :--- | :--- | :--- |
| **Windows 10 / 11** | `x64`, `ARM64` | Chrome, Edge, Brave, Chromium, Vivaldi | `coapp\coapp.bat` (`HKCU` Registry) |
| **macOS** | Apple Silicon (`arm64`) & Intel (`x64`) | Chrome, Chrome Beta/Canary, Chromium, Edge, Brave, Vivaldi, Arc | `coapp/coapp.sh` (`~/Library/Application Support/...`) |
| **Ubuntu & Linux Distros** | `x86_64`, `aarch64` (`arm64`) | Chrome (`.deb`/`.rpm`), Chromium (`.deb`/Snap/Flatpak), Edge, Brave, Vivaldi | `coapp/coapp.sh` (`~/.config/...`, Snap, Flatpak) |

---

## 🌟 Key Features

* **Site-Specific & Universal Protocol Support:**
  * **YouTube (`/watch`, `/shorts/`, `/live/`, `youtu.be`):** Innertube multi-client pipeline (`VISIONOS`, `IOS`, `ANDROID_VR`, `ANDROID`, `TVHTML5`, `WEB` with `SAPISIDHASH` support), passive/minted WebPO token support (`att/get` + `Waa/GenerateIT` + `?pot=`), pure-JS UMP/SABR streaming (`lib/yt-sabr.js`), MV3 V8 sandbox `n`-challenge & signature cipher solver (`sandbox.html` / `lib/yt-player-solver.js`), instant SPA transition hydration without page reloads, Cobalt/Invidious/Piped fallbacks, 4 MB ranged chunking, and optional native `yt-dlp`.
  * **Instagram (Reels & Video Posts):** Deep JSON/GraphQL scanning for progressive `video_versions` alongside `<MPD>` `video_dash_manifest` parsing, merging both to pick the highest true resolution (up to 1080p DASH muxed cleanly in-browser) with `@username` / caption smart naming.
  * **Vimeo, Wistia & Course Portals:** Direct extraction of `playerConfig` / `window.vimeo.config` progressive `.mp4` streams and `vimeocdn.com` `master.json` HLS manifests, plus mid-path segment filtering (e.g., Wistia `.m3u8/seg-*.ts`) so multi-lecture course pages list clean video cards without segment floods.
  * **Twitter/X & Generic HLS / DASH:** Full `.m3u8` (MPEG-TS, fMP4/CMAF, `#EXT-X-MAP`, AES-128, `#EXT-X-BYTERANGE`, ID3v2-prefixed ADTS AAC audio) and `.mpd` (`SegmentTemplate`, `SegmentList`, `ContentProtection` DRM detection) with `MediaEligibilityDetector` badges (`CLEAR` / `DRM_PROTECTED` / `UNKNOWN`).
* **In-Browser Container Converters & Muxers (`lib/`):**
  * **Pure-JS Matroska Muxer (`MKVMuxer` — `lib/mkv-muxer.js`):** Muxes 4K VP9/AV1 or H.264 (including decode-ordered High Profile B-frames) + Opus/AAC + multiple dubbed audio languages + UTF-8 WebVTT/SRT/XML subtitles directly into `.mkv` (in memory via `muxToArrayBuffer` or straight to disk via `muxToWritable`) with subtitle PTS/duration clamping.
  * **ISO BMFF fMP4 → Standard MP4 (`FMP4ToMP4Converter`):** Rebuilds flat `moov`/`mdat` sample tables (`isom` brand with `stts`, `stsz`, `stco`/`co64`, `ctts`, `stss`, `nb_frames`) from fragmented `moof`/`traf`/`trun` streams for smooth seeking across editors and players.
  * **MPEG-TS & ADTS AAC → MP4 (`TSToMP4Converter`):** Demuxes PAT/PMT/PES packets (`H.264` Annex-B → AVCC + `SPS`/`PPS` + AAC ADTS frames, including raw `ID3v2`+ADTS HLS audio segments) into ISO BMFF `.mp4`.
  * **Unified Mux Coordinator & Validator (`WASMMuxer`):** Routes `mp4+mp4`, `mp4+ts`, `ts+mp4`, `ts+ts`, `fmp4`, and `webm` tracks and runs structural validation (`validateMP4`) before saving.
* **Stream to Disk (`downloader.html` / `downloader.js`):** Writes multi-hour / >2 GB YouTube 4K, HLS, and DASH streams directly to local storage via the File System Access API (`MKVMuxer.muxToWritable` / `convertToWritable`) without holding the entire file in RAM.
* **Audio Tracks, Captions, Smart Filenames & Recovery:** Compact side-by-side Audio Track & Caption pills with **All / None** toggles, unchecked defaults, optional **Embed checked captions into single `.mkv`**, standalone in-browser **Audio** extraction, cold-start offscreen readiness handshakes, and NFC Unicode / bidi / surrogate sanitization with automatic `Invalid filename` recovery.
* **Privacy & Credential Hygiene:** Zero cloud backend. Delegated browser cookies (`chrome.cookies.getAll`) are never persisted to `chrome.storage` or content scripts; for native `yt-dlp` jobs they are written strictly to ephemeral temporary files (`0600` on POSIX), removed inside `finally` / cleanup hooks, and masked in `coapp/coapp.log`.

---

## 🚀 Step-by-Step Downloading & Usage Guide

### Step 1: Download & Install the Browser Extension (Required on All Systems)

1. **Get the Extension (without downloading the Android source):**
   * **Download Extension ZIP (recommended):** Open **[Latest GitHub Release](https://github.com/Bssr-cmd/mediasniff/releases/latest)** and download **`mediasniff-chrome-extension.zip`** under **Assets**, then extract it to a folder of your choice.
     * *Ubuntu Snap Chromium users:* Extract into a non-hidden folder inside your home directory (such as `~/mediasniff` or `~/Downloads/mediasniff`). Snap confinement blocks Chrome from loading unpacked extensions inside dotfiles or outside `$HOME`.
   * **Or clone with Git (for developers / `coapp` setup):**
     ```bash
     git clone https://github.com/Bssr-cmd/mediasniff.git
     cd mediasniff
     ```
2. **Open your Chromium extensions page:**
   * Chrome / Chromium: `chrome://extensions/`
   * Microsoft Edge: `edge://extensions/`
   * Brave: `brave://extensions/`
   * Vivaldi: `vivaldi://extensions/`
3. Enable **Developer mode** using the toggle in the top-right corner.
4. Click **Load unpacked** and select the extracted folder containing `manifest.json` (do **not** run bare Python without `-B` inside the extension root, so Chrome never sees a `__pycache__` directory).
5. Click the browser puzzle-piece icon and **Pin** **MediaSniff** to your toolbar.

---

### Step 2: Install the Native Companion App `coapp` (Optional — For 4K / `yt-dlp`)

The extension downloads YouTube (up to 1080p MP4), Instagram, Vimeo, Twitter/X, and HLS/DASH streams **out of the box** without `coapp`. Install `coapp` if you also want native `yt-dlp` + `ffmpeg` acceleration, 4K (2160p) WebM/VP9/AV1 tracks, or authenticated manifest downloads saved straight to your OS `Downloads` directory.

#### 🍎 macOS (Apple Silicon M1–M4 & Intel)

1. Ensure Python 3.7+ is installed (Homebrew recommended so macOS does not trigger an Xcode Command Line Tools prompt):
   ```bash
   brew install python3
   ```
2. Run the macOS installer from the repository root:
   ```bash
   bash coapp/install.sh
   ```
   This detects Python 3, writes an executable `coapp/coapp.sh` launcher with Homebrew, `$HOME/.deno/bin`, and `coapp/` in `PATH`, discovers your unpacked Extension ID, installs `net.mediasniff.coapp.json` into Chrome/Chromium/Edge/Brave/Vivaldi/Arc `NativeMessagingHosts`, and locates or downloads `yt-dlp_macos`, static `ffmpeg` (`darwin-arm64` / `darwin-x64`), and the `deno` JS runtime (for `yt-dlp` YouTube challenge solving).
   * Manual Deno option on macOS if preferred: `brew install deno` (or `curl -fsSL https://deno.land/install.sh | sh`).
3. Click the **Refresh / Reload** button on MediaSniff in `chrome://extensions/`.
4. **Uninstall later:**
   ```bash
   bash coapp/uninstall.sh
   ```

#### 🐧 Ubuntu & Linux Distros (Debian, Pop!_OS, Mint, Fedora, Arch)

1. Ensure Python 3.7+ is installed:
   ```bash
   sudo apt update && sudo apt install -y python3
   ```
2. Run the Linux installer from the repository root:
   ```bash
   bash coapp/install.sh
   ```
   This generates executable `coapp/coapp.sh` (with `$HOME/.deno/bin`, `/snap/bin`, and `coapp/` included in `PATH`), registers `net.mediasniff.coapp.json` across standard `~/.config/.../NativeMessagingHosts/` paths as well as Ubuntu **Snap** (`~/snap/chromium/...`, `~/snap/brave/...`) and **Flatpak** (`~/.var/app/...`) directories when present, resolves your XDG `Downloads` folder (`xdg-user-dir DOWNLOAD`), locates or downloads `yt-dlp_linux` / `yt-dlp_linux_aarch64` plus static `ffmpeg`, and **checks for the `deno` JavaScript runtime** (offering to install `deno` into `coapp/` if missing).
   * **Why Deno is needed on Linux:** `yt-dlp` requires a supported external JS runtime (`deno` recommended) to solve YouTube's JavaScript challenges when extracting authenticated formats (`yt_dlp_ejs`). Without `deno`, YouTube native downloads can fail with `n challenge solving failed` / `Requested format is not available` and fall back to the browser downloader.
   * If you prefer installing Deno system-wide instead of using the installer prompt:
     ```bash
     curl -fsSL https://deno.land/install.sh | sh
     ```
3. Click **Refresh / Reload** on MediaSniff in `chrome://extensions/`.
4. **Uninstall later:**
   ```bash
   bash coapp/uninstall.sh
   ```

#### 🪟 Windows (10 / 11)

1. Run **any one** of these from inside the `mediasniff` folder:
   * Double-click `coapp\install.bat`
   * PowerShell:
     ```powershell
     powershell -ExecutionPolicy Bypass -File coapp\install_coapp.ps1
     ```
   * Python:
     ```powershell
     .\coapp\python\python.exe -B coapp\install_coapp.py
     ```
2. This creates `coapp\coapp.bat`, registers `HKCU:\Software\...\NativeMessagingHosts\net.mediasniff.coapp` for Chrome, Edge, Brave, Chromium, and Vivaldi, verifies/downloads `yt-dlp.exe`, `ffmpeg.exe`, and checks/offers installing the `deno.exe` JS runtime into `coapp\` (or uses `%USERPROFILE%\.deno\bin` if already installed).
   * Manual Deno option on Windows PowerShell if needed: `irm https://deno.land/install.ps1 | iex`.
3. Click **Refresh / Reload** on MediaSniff in `chrome://extensions/`.
4. **Uninstall later:** Double-click `coapp\uninstall.bat` or run `powershell -ExecutionPolicy Bypass -File coapp\uninstall_coapp.ps1`.

> **Custom / Standalone Companion Install Flags:**  
> Pass `--extension-id <32_CHAR_ID>` if your unpacked folder moved or your ID differs from auto-detection, `--skip-deps` to skip pre-downloading `yt-dlp`/`ffmpeg`, or `--uninstall` to remove all host registrations. Both `install.sh` and `install_coapp.py` accept these flags.

---

### Step 3: How to Use MediaSniff (Step-by-Step Workflow)

1. **Open the page and start playback:** Visit YouTube, Instagram, Vimeo, Twitter/X, or any site with embedded video and play the video for 1–2 seconds so player configs and initial `.m3u8`/`.mpd` playlists are emitted.
2. **Open the MediaSniff Popup:** Click the pinned MediaSniff icon in the browser toolbar.
   * On YouTube watch, Shorts, or live tabs, even if the page player was paused or mid-ad during an SPA navigation, MediaSniff immediately recognizes the active video ID.
   * If a site loads streams lazily, click the **Rescan** button inside the popup header.
3. **Configure your download card:**
   * **Rename (optional):** Click the pencil icon beside the title to edit the output filename inline.
   * **Select Quality:** Pick a target resolution (including pure in-browser `2160p (4K)` / `1440p` VP9/AV1, `1080p`, `720p`, `480p`) from the dropdown.
   * **Select Audio Tracks & Captions (when present):** Use the compact pills with **All / None** buttons to select specific audio tracks/dubbed languages (`Original Audio`, `WebM Audio`, or multi-language tracks) and caption tracks (unchecked by default). Optionally check **Embed checked captions into single `.mkv`** (or leave unchecked to download separate `.vtt`/`.srt` files).
4. **Choose a download action:**
   * **Download:** Default smart action — muxes in-browser (`4K/1080p` `.mp4` or `.mkv` via `WASMMuxer` / `MKVMuxer`) or delegates via `coapp` when selected/needed, muxes 1080p DASH Instagram Reels in-browser, muxes split HLS/DASH playlists cleanly, or saves direct progressive MP4s.
   * **Mux:** Forces in-browser dual/multi-track download and remuxing (`video + audio [+ subtitles]` → `.mp4` or `.mkv`) via `offscreen.js` (`WASMMuxer` / `MKVMuxer`) entirely in-browser without calling `coapp`.
   * **Audio:** Extracts and downloads strictly the selected audio track in-browser (`audioOnly`, e.g., `.m4a` / `.webm`) without triggering `yt-dlp`.
   * **Stream to Disk:** Opens `downloader.html` and writes incoming chunks (including large YouTube 4K `.mkv` / `.mp4` streams) directly to a local file via the File System Access API (`showSaveFilePicker`) to keep RAM usage minimal.
   * **yt-dlp:** Forces acquisition directly through the native companion app (`coapp/coapp.py` running `yt-dlp` + `ffmpeg`), honoring the selected quality, audio languages, and checked captions.
   * **Copy URL:** Copies the currently selected stream/variant URL to your clipboard.
5. **Monitor or Cancel:** Live percentage, downloaded size, speed, and active stage labels appear on the card. Click `✕` on the progress bar at any time to abort in-flight browser fetches or terminate the native `yt-dlp` process group.

---

## ⚙️ How This Extension & System Works

At runtime, MediaSniff coordinates four isolated execution contexts connected through Chrome message passing:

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

### Step-by-Step System Lifecycle

1. **Interception & Page Sniffing (`content/inject.js` + `service-worker.js`):**
   * `inject.js` executes at `document_start` in Chrome's `MAIN` world so page CSP does not block hooking `window.fetch`, `XMLHttpRequest`, `Hls.js`, `HTMLMediaElement`, and `PerformanceObserver`.
   * Simultaneously, `service-worker.js` observes network responses via `chrome.webRequest` (`m3u8`, `mpd`, direct media MIME types, `googlevideo.com/videoplayback`), filtering out noise, ads, and extension-initiated offscreen requests (`chrome-extension://`).
   * All detected items normalize into per-tab `mediaRegistry` entries (persisted in `chrome.storage.session` across Manifest V3 service worker suspends).
2. **Routing Decision (`background/service-worker.js`):**
   * `START_DOWNLOAD` inspects `downloadType`, native availability (`nativeBridge.ping()`), `forceMux`, `needsAuth`, and `useNative` (see [`ROUTING.md`](ROUTING.md)).
   * `fallbackTracker` locks each active `itemId` so if a native job fails mid-stream, `triggerBrowserFallback()` hands it to the offscreen engine once cleanly without spawning duplicates.
3. **Header & Credential Management (`declarativeNetRequest`):**
   * Chrome extensions cannot set forbidden headers (`Origin`, `Referer`, `User-Agent`) directly on `fetch()` inside extension pages.
   * Before fetching protected manifests or `googlevideo.com` chunks, `service-worker.js` installs temporary session DNR rules scoped by `tabIds: [-1]` and `initiatorDomains` (e.g., rules `3001`–`3004` for YouTube Innertube/CDN requests), and tears them down when the download finishes.
4. **Validation & Output (`WASMMuxer` + `chrome.downloads`):**
   * Reconstructed MP4 containers undergo box-level validation (`validateMP4`: checking `ftyp`, `moov`, non-empty `mdat`, video `traks`, and required audio `traks`) before passing an object URL to `chrome.downloads.download()`.

---

## 🧩 Detailed Pipeline & Muxer Architectures

### 1. YouTube Architecture

YouTube presents four distinct hurdles for browser extensions: **SPA URL transitions** where globals lag or pre-roll ads overwrite `movie_player`, **PO token / session-cookie `HTTP 403` blocks**, **SABR-only (`UMP`) formats** with no plain progressive HTTPS URLs, and **split high-res VP9/AV1/H.264 + Opus/AAC dubbed tracks & captions**.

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

* **Zero-Reload SPA Detection & Self-Healing Hydration:**
  * `content/inject.js` caches per-video player payloads (`_ytPlayerCache`), harvests live `poToken`s (`serviceIntegrityDimensions.poToken`, `Waa/GenerateIT`, `?pot=`, SABR requests), and immediately fetches `/youtubei/v1/get_watch` or the watch page on SPA navigation (`yt-navigate-start`, `yt-navigate-finish`, `history.pushState`/`replaceState`) so dubbed audio tracks and captions populate without reloading the page.
  * On popup open (`GET_MEDIA`), `background/service-worker.js` purges stale entries from previous video IDs and runs `hydrateYouTubeTabFromWatchPage()` if any SPA transition outran the content script.
* **Resolving Unthrottled Streams, Solving Challenges & Bypassing HTTP 403 (`lib/youtube-downloader.js`, `lib/yt-player-solver.js`, `lib/yt-sabr.js`, `sandbox.js`):**
  * Rotates un-gated and signed-in Innertube clients (`VISIONOS`, `IOS`, `ANDROID_VR`, `ANDROID`, `TVHTML5`, `WEB` with `SAPISIDHASH`), mints BotGuard WebPO tokens via `att/get` + `sandbox.html` + `Waa/GenerateIT` (or cold-start tokens), and solves `base.js` `n`-challenge and signature ciphers inside the MV3 V8 sandbox (`sandbox.html` / `sandbox.js`).
  * Downloads direct adaptive tracks via 4 MB `Range` slices (`_downloadChunkedDirect`) with lazy `raw_adaptive` / `raw_combined` fallback, switches seamlessly to `SabrDownloader` (`UmpReader` + protobuf `VideoPlaybackAbrRequest`) for SABR-only clients, or falls back to `innertube_hls` (`HLSParser` + `parseRawAdtsAudio`).
  * Routes standard H.264+AAC downloads into `isom` `.mp4` (`WASMMuxer`) and 4K VP9/AV1, multi-language audio, or embedded-caption downloads into Matroska `.mkv` (`MKVMuxer`).

---

### 2. Instagram Architecture

Instagram embeds video metadata inside SSR HTML `<script>` blocks and dynamic GraphQL/API JSON responses as both **progressive `.mp4` `video_versions`** (often capped at 720p) and **high-resolution DASH `.mpd` manifests (`video_dash_manifest`)** (up to 1080p split tracks).

```mermaid
flowchart LR
    A["Instagram GraphQL / Fetch / XHR / Inline Script"] --> B["inject.js<br/>findInstagramMediaNodes + parseInstagramDash"]
    B -->|INSTAGRAM_DATA| C["service-worker.js<br/>mergeInstagramFormats"]
    C --> D{"Highest-Res Track Selection"}
    D -->|"Progressive == Max Height"| E["DOWNLOAD_DIRECT (.mp4)"]
    D -->|"DASH > Progressive Height"| F["offscreen.js downloadMux<br/>Fetch Video + Audio Tracks<br/>(#EXTM3U sniff guard)"]
    F --> G["WASMMuxer.mux -> FMP4ToMP4Converter"]
    G --> H["validateMP4 -> .mp4"]
```

* **Deep Node Discovery (`content/inject.js`):** Every XHR, Fetch JSON payload, and hydration `<script>` is scanned recursively by `findInstagramMediaNodes()` to match `shortcode`/`pk`, captions, usernames, thumbnails, `video_versions[]`, and raw XML `video_dash_manifest`.
* **Quality Merging (`background/service-worker.js`):** `mergeInstagramFormats()` ranks progressive candidates and DASH representations side-by-side by vertical resolution (`height`). When a DASH representation exceeds every progressive MP4 on that Reel, the top variant is tagged `isDash: true` (`HD Mux`).
* **Smart Download Path (`popup/popup.js` & `offscreen.js`):** Clicking **Download** automatically routes progressive variants through `DOWNLOAD_DIRECT` and HD DASH variants through `downloadMux()` (`WASMMuxer` + `FMP4ToMP4Converter`), sniffing leading `#EXTM3U` bytes in case Instagram serves an HLS playlist behind a track URL.

---

### 3. Vimeo, Twitter/X, HLS & DASH Architectures

* **Vimeo Pipeline (`content/inject.js` → `VIMEO_DATA` → `service-worker.js`):**
  * Captures player config objects (`window.playerConfig`, `window.vimeo.config`, inline config scripts) and `vimeocdn.com` `master.json` URLs.
  * `service-worker.js` registers both direct progressive MP4 fallback URLs and master HLS playlist variants/audio renditions via `fetchManifest` + `parseHLSManifest`, routing split-audio variants automatically through `downloadMux()`.
* **Generic HLS & Twitter/X Pipeline (`lib/hls-parser.js` → `SegmentDownloader` → `Transmuxer` / `WASMMuxer`):**
  * Supports master multivariant playlists, `#EXT-X-MEDIA` `TYPE=AUDIO` and `TYPE=SUBTITLES` rendition groups, `#EXT-X-MAP` initialization segments, `#EXT-X-BYTERANGE`, `#EXT-X-KEY` (`AES-128`), and VOD/DVR media playlists.
  * `SegmentDownloader` runs 8 parallel workers (`concurrency: 8`) with exponential backoff retries (`maxRetries: 3`), preserving initialization data (`data:` URIs or fetched init segments) separately from ordered media chunks.
  * After download, `downloadStream()` inspects segment magic bytes (`Transmuxer.detectFormat`) and chooses either `TSToMP4Converter.convert()` (single muxed TS) or `WASMMuxer.mux()` (fMP4 init+segments or split video+audio `downloadMux()`).
* **Generic DASH Pipeline (`lib/dash-parser.js`):**
  * Parses `<MPD>` XML inside the offscreen DOM (`DOMParser`), extracting `<Period>`, video & audio `<AdaptationSet>` / `<Representation>` pairs, `<SegmentTemplate>`, `<SegmentList>`, and `<ContentProtection>` / `cenc:` encryption flags (disabling download on DRM-protected streams and surfacing `DRM_PROTECTED`).

---

### 4. In-Browser Muxer Architecture (`lib/muxer.js`, `mkv-muxer.js`, `fmp4-converter.js`, `ts-converter.js`, `transmuxer.js`)

Depending on what container and tracks are selected, `WASMMuxer.mux(videoBuffer, audioBuffer)` produces a standard `isom` `.mp4`, or `MKVMuxer` (`lib/mkv-muxer.js`) writes a Matroska `.mkv` with multiple audio languages and embedded UTF-8 subtitles:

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

* **`FMP4ToMP4Converter` (`lib/fmp4-converter.js`):** Identifies `vide` and `soun` tracks via `mdia/hdlr`, reads `mvex/trex` default sample durations/sizes/flags, iterates every `moof`/`traf`/`trun` run across fragments, extracts raw frame payloads, and constructs a non-fragmented progressive MP4 (`ftyp` + two-pass `moov` + contiguous `mdat`).
* **`TSToMP4Converter` (`lib/ts-converter.js`):** Aligns onto `0x47` 188-byte transport packets across leading ID3 metadata, parses PAT/PMT tables to discover H.264/AAC PIDs, converts Annex-B NAL units (`SPS`/`PPS`) into MP4 AVCC boxes with 64-bit arithmetic PTS/DTS handling (preventing 32-bit JS bitshift overflow on long videos), and via `parseRawAdtsAudio()` handles standalone ID3v2-tagged ADTS AAC streams such as YouTube HLS audio.
* **`WASMMuxer.validateMP4` (`lib/muxer.js`):** Verifies box structure and confirms that required video and audio tracks are intact before saving to disk.

---

## 🗂️ Module Overview

| Component | File Path | Responsibility |
| :--- | :--- | :--- |
| **Manifest** | `manifest.json` | MV3 extension manifest declaring permissions (`webRequest`, `declarativeNetRequest`, `offscreen`, `cookies`, `nativeMessaging`, etc.), `sandbox.html`, and `MAIN` + `ISOLATED` content scripts. |
| **MV3 V8 Sandbox** | `sandbox.html`, `sandbox.js`, `lib/yt-player-solver.js` | Sandboxed V8 iframe for evaluating YouTube `base.js` `n`-challenge / signature cipher functions and BotGuard WebPO attestation scripts without Deno. |
| **Main-World Sniffer** | `content/inject.js` | Hooks `fetch`, `XHR`, `Hls.js`, `PerformanceObserver`, WebPO/`?pot=` harvesting, and YouTube/Vimeo/Instagram page objects. |
| **Content Bridge & Tab Proxy** | `content/content.js` | Relays detected streams, handles SPA reset events, and executes `YT_FETCH_CHUNK` / `MS_TRIGGER_INJECT_SCAN`. |
| **Service Worker Orchestrator** | `background/service-worker.js` | Per-tab `mediaRegistry`, `webRequest` interception, Wistia/segment gating, DNR session header rules, Native vs. Offscreen routing, `fallbackTracker`, and error classification (`ERROR_TYPE`). |
| **Offscreen Worker** | `background/offscreen.js` | Executes `DownloadTask` (`youtube`, `stream`, `mux`), manages `SegmentDownloader` + `WASMMuxer` + `MKVMuxer` + HLS/SABR fallback, and triggers `chrome.downloads` saves. |
| **YouTube Engine** | `lib/youtube-downloader.js`, `lib/yt-sabr.js` | Multi-client Innertube (`VISIONOS`–`WEB` + `SAPISIDHASH`), passive/minted WebPO tokens, pure-JS UMP/SABR streaming (`SabrDownloader`, `UmpReader`), and 4 MB ranged chunk recovery. |
| **Muxers & Parsers** | `lib/muxer.js`, `lib/mkv-muxer.js`, `lib/fmp4-converter.js`, `lib/ts-converter.js`, `lib/transmuxer.js`, `lib/hls-parser.js`, `lib/dash-parser.js`, `lib/segment-downloader.js`, `lib/smartname.js`, `lib/media-eligibility.js` | Pure-JS Matroska `.mkv` & standard `isom` `.mp4` muxers, MPEG-TS/ID3-ADTS converters, HLS/DASH parsers, 8-way segment downloader, protection eligibility classifier, and NFC/bidi-safe filename sanitization. |
| **Popup & Streaming UI** | `popup/popup.js`, `popup/popup.html`, `downloader.js`, `downloader.html`, `shared/protocol.js` | Quality/track controls, inline renaming, progress updates, cancellation, File System Access API streaming, and shared Native Messaging error/protocol schemas. |
| **Companion Host** | `coapp/coapp.py`, `coapp/platform_bins.py` | Cross-platform Native Messaging host wrapping `yt-dlp` and `ffmpeg` with XDG/OS Downloads detection, ephemeral `0600` cookies, and process-group cancellation. |
| **Installers & Packager** | `coapp/install_coapp.py`, `coapp/install.sh`, `coapp/uninstall.sh`, `coapp/install.bat`, `coapp/install_coapp.ps1`, `package_release.py` | Automated browser registration and release ZIP builder for Windows, macOS, and Linux. |

---

## 📦 Packaging & Distribution

### Build Release ZIP Archives
*(Always invoke Python with `-B` so `__pycache__` directories are never created inside the extension folder.)*
```bash
python3 -B package_release.py
```
Outputs three archives in `dist/`:
1. `dist/mediasniff-companion-windows-x64.zip` — Windows companion bundle (`coapp.py`, `platform_bins.py`, portable Python, `yt-dlp.exe`, `ffmpeg.exe`, `install.bat`, `install_coapp.ps1`).
2. `dist/mediasniff-companion-macos-linux.zip` — macOS & Linux companion bundle (`install.sh`, `uninstall.sh`, `install_coapp.py`, `coapp.py`, `platform_bins.py` with LF line endings and `0755` permissions).
3. `dist/mediasniff-chrome-extension.zip` — Cross-platform Chrome/Chromium extension bundle.

---

## 🛠️ Troubleshooting

* **Chrome refuses to load unpacked extension (`Cannot load extension with file or directory name __pycache__`):**
  * Delete any `__pycache__` folder in the extension root (outside `coapp/yt-dlp-repo` if ignored) and always run local scripts using `python3 -B` (e.g., `python3 -B package_release.py`).
* **`yt-dlp` fails with `n challenge solving failed` or `Requested format is not available` (`JS runtimes: none`):**
  * `yt-dlp` needs **Deno** as an external JavaScript runtime to solve YouTube's JS challenges (especially with extracted Chrome cookies) on Windows, macOS, and Linux.
  * Re-run your OS installer (`coapp\install.bat` on Windows or `bash coapp/install.sh` on macOS/Linux) so it checks and installs `deno`, or install Deno manually and reload the extension:
    * **Windows (PowerShell):** `irm https://deno.land/install.ps1 | iex`
    * **macOS:** `brew install deno` (or `curl -fsSL https://deno.land/install.sh | sh`)
    * **Ubuntu / Linux:** `curl -fsSL https://deno.land/install.sh | sh`
  * Verify `coapp/coapp.log` confirms `Found deno JS runtime` (`coapp/` and `~/.deno/bin` / `%USERPROFILE%\.deno\bin` are automatically included in the companion `PATH`).
* **YouTube fails mid-download or does not detect after navigating between videos:**
  * Wait 1–2 seconds for playback initialization or click **Rescan** in the popup header. If running an older unpacked copy, click **Reload** on MediaSniff in `chrome://extensions/`.
* **Companion App Not Found / `NATIVE_UNAVAILABLE`:**
  * **macOS:** Verify `~/Library/Application Support/Google/Chrome/NativeMessagingHosts/net.mediasniff.coapp.json` (or your browser's folder) points to `coapp/coapp.sh`, ensure executable bits (`chmod +x coapp/coapp.sh coapp/coapp.py`), and inspect `coapp/coapp.log`.
  * **Ubuntu / Linux:** Verify `~/.config/google-chrome/NativeMessagingHosts/net.mediasniff.coapp.json` (or `~/.config/chromium/...`). For **Ubuntu Snap Chromium**, verify `~/snap/chromium/common/chromium/NativeMessagingHosts/net.mediasniff.coapp.json` exists and keep `mediasniff` out of hidden folders.
  * **Windows:** Verify `HKCU:\Software\Google\Chrome\NativeMessagingHosts\net.mediasniff.coapp` exists and points to `coapp\net.mediasniff.coapp.json`.
  * **All OSes:** Reload the extension in `chrome://extensions/` after installing, or pass your Extension ID explicitly:
    ```bash
    bash coapp/install.sh --extension-id <YOUR_EXTENSION_ID>
    ```
* **macOS `python3` triggers Xcode Command Line Tools prompt:**
  * Install Homebrew Python (`brew install python3`) and run `bash coapp/install.sh` (it searches Homebrew and python.org frameworks first).
* **Twitter/X or Vimeo Video Fails to Mux:**
  * Let the player run for 1–2 seconds before clicking Download/Mux so all master variant and audio playlists are captured.

---

## 📄 License

Distributed under the MIT License. See `LICENSE` for more information.
