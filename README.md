<div align="center">
  <img src="icons/icon128.png" alt="MediaSniff Logo" width="128">
  <h1>MediaSniff</h1>
  <p><strong>Advanced Media Sniffer & High-Resolution Stream Downloader for Chrome & Chromium Browsers</strong></p>
  <p>Seamlessly intercept, parse, mux, and download HLS, DASH, fMP4, and 4K streaming media with in-browser WebAssembly and native companion app acceleration.</p>
</div>

<br />

## 📖 What is MediaSniff?

Most modern streaming platforms (YouTube, Twitter/X, Instagram, Vimeo, and video portals) no longer serve videos as plain `.mp4` links. Instead, video and audio are split into separate tracks, sliced into hundreds of encrypted or fragmented chunks (HLS `.m3u8`, DASH `.mpd`, or `.m4s`), and protected by anti-bot checks or CORS restrictions.

**MediaSniff** provides a comprehensive, dual-engine solution:
1. **In-Browser WebAssembly Engine:** Intercepts media traffic, downloads video and audio segments concurrently with an asynchronous worker pool, and muxes them directly inside your browser memory into standard ISO BMFF `.mp4` files.
2. **Native Companion App Engine (`coapp`):** Automatically routes high-resolution (1080p / 4K / 2160p) YouTube streams to a bundled, lightweight native host (`yt-dlp` + `ffmpeg`) via Chrome's Native Messaging API, completely eliminating HTTP 403 Forbidden errors and CORS limitations.

---

## 🌟 Key Features

* **Universal Protocol Support:** Automatically sniffs, reconstructs, and downloads:
  - **HLS (HTTP Live Streaming):** Master playlists, variant renditions, MPEG-TS, and fragmented MP4 (fMP4) chunks.
  - **DASH (Dynamic Adaptive Streaming over HTTP):** Video + audio adaptation sets.
  - **Direct MP4 / WebM / Progressive streams.**
* **Dual-Engine Architecture:**
  - **In-Browser WASM Muxer:** Uses ISO BMFF box manipulation and TS demuxing for Twitter/X, Instagram, Vimeo, and web streams.
  - **Native Companion App (`yt-dlp` + `ffmpeg`):** Provides 100% reliable 1080p and 4K (2160p) downloads on platforms with strict anti-bot protections (like YouTube).
* **Live Progress & Speed Metrics:** Real-time percentage updates, download speeds, and step-by-step pipeline status directly in the extension popup.
* **Auto-Subtitles & Metadata:** Automatically discovers and downloads multi-language subtitle tracks (`.vtt`), strips duplicate headers, and grabs high-resolution video thumbnails.
* **Stream to Disk (File System API):** Write chunks directly to local storage to minimize memory consumption during long video downloads.
* **Zero Cloud Dependency:** Runs entirely on your local machine—no remote tracking servers, third-party proxies, or external cloud processing.

---

## 🎮 How to Use

1. **Pin the Extension:** Pin the MediaSniff icon to your browser toolbar.
2. **Navigate & Play:** Visit any website with media (e.g. YouTube, Twitter/X, Instagram, Vimeo). Start playing the video to trigger network requests.
3. **Open MediaSniff:** Click the MediaSniff icon in your toolbar.
4. **Choose Quality & Track:**
   - Select your target video quality (e.g. `2160p (4K)`, `1080p`, `720p`).
   - Select your desired audio track (AAC or Opus).
5. **Download:**
   - Click **Download** to start downloading. YouTube items automatically utilize the companion app and save directly to your **Downloads** folder (`~/Downloads` on macOS/Linux, `C:\Users\<user>\Downloads` on Windows).
   - Click **Mux** to combine separate video and audio tracks in-browser using WebAssembly.
   - Click **Stream to Disk** for memory-efficient streaming directly to your hard drive.

---

## 🚀 Installation & Setup

### 1. Load the Browser Extension
1. Clone or download this repository:
   ```bash
   git clone https://github.com/your-username/mediasniff.git
   ```
2. In Google Chrome, Microsoft Edge, Brave, or Chromium, open:
   `chrome://extensions/`
3. Toggle **Developer mode** on (top-right corner).
4. Click **Load unpacked** and select the `mediasniff` root folder.
5. Note your extension ID (or let the installer auto-detect it).

### 2. Register the Native Companion App (One-Time Setup)
For 1080p & 4K YouTube downloads, run the automated installer script for your OS:

**On macOS & Ubuntu / Linux:**
```bash
bash coapp/install.sh
```
*(To uninstall later: `bash coapp/uninstall.sh`)*

**On Windows (PowerShell or Double-Click `coapp\install.bat`):**
```powershell
powershell -ExecutionPolicy Bypass -File coapp\install_coapp.ps1
```
*(Or cross-platform directly via Python: `python3 coapp/install_coapp.py`)*

The installer automatically:
- Detects your installed Chrome / Edge / Brave / Chromium / Vivaldi profiles and active MediaSniff extension ID.
- Generates the native launcher wrapper (`coapp/coapp.sh` on macOS/Linux, `coapp/coapp.bat` on Windows).
- Registers `net.mediasniff.coapp` in your browser's Native Messaging Hosts directory (macOS `~/Library/Application Support/.../NativeMessagingHosts/`, Linux `~/.config/.../NativeMessagingHosts/` + Snap/Flatpak Chromium, or Windows Registry `HKCU:\Software\...\NativeMessagingHosts`).
- Downloads the matching `yt-dlp` and `ffmpeg` binaries for your OS & CPU architecture (x64 or Apple Silicon / ARM64) if not already installed.

> **Ubuntu Snap Chromium Note:** If you installed Chromium via Ubuntu Snap, keep the `mediasniff` folder in a non-hidden directory under your home folder (such as `~/mediasniff` or `~/Downloads/mediasniff`) so Snap confinement permits Chromium to execute `coapp/coapp.sh`.

---

## 🏗️ Technical Architecture

```mermaid
flowchart TD
    subgraph Browser["Chromium Browser (Extension Runtime)"]
        A["Webpage / Network Traffic"] -->|"Intercept Requests"| B["content/inject.js & content.js"]
        B -->|"Sniffed URLs & Manifests"| C["background/service-worker.js"]
        C -->|"Open UI"| D["popup/popup.js (User Interface)"]
        C -->|"In-Browser WASM Muxing"| E["background/offscreen.js"]
        E --> F["lib/muxer.js & lib/fmp4-converter.js & lib/ts-converter.js"]
    end

    subgraph Native["Local System (Native Companion Host)"]
        C -->|"chrome.runtime.connectNative"| G["coapp/coapp.sh or coapp.bat & coapp.py"]
        G --> H["yt-dlp (Stream Acquisition)"]
        H --> I["ffmpeg (Remuxing Engine)"]
        I --> J["Saved to Downloads Folder"]
        G -.->|"Progress Updates via Stdio"| C
    end
```

### Module Overview

| Component | File Path | Functionality |
| :--- | :--- | :--- |
| **Service Worker** | `background/service-worker.js` | Media registry, network request interception, route orchestration (Native vs. WASM). |
| **Offscreen Engine** | `background/offscreen.js` | Sandboxed environment executing CPU-intensive audio/video segment assembly and WASM muxing. |
| **FMP4 Converter** | `lib/fmp4-converter.js` | Parses ISO BMFF atoms (`moov`, `moof`, `traf`, `trun`, `mdat`) and reconstructs clean non-fragmented MP4 files. |
| **MPEG-TS Converter**| `lib/ts-converter.js` | Demuxes MPEG-TS transport packets, synchronizes PES video/audio streams, and generates standard MP4 containers. |
| **WASM Muxer** | `lib/muxer.js` | High-performance WebAssembly remuxer supporting multi-track interleaving and container validation. |
| **Companion App** | `coapp/coapp.py` | Native messaging host wrapping `yt-dlp` and `ffmpeg` with cookie jar delegation and real-time progress callbacks. |
| **In-Tab Fetch Proxy** | `content/content.js` | Tab-delegated `googlevideo.com` fetch bridge routing CDN stream requests with official `Origin: https://www.youtube.com` headers to bypass 403 blocks in-browser. |

---

## 🛠️ Troubleshooting

* **YouTube shows HTTP 403 or Video Stream Error:**
  - MediaSniff includes an **In-Tab Fetch Delegation** engine that bypasses 403 blocks directly from the browser tab!
  - If using the Native Companion mode, ensure the companion app is installed by running `bash coapp/install.sh` (macOS/Linux) or `coapp\install_coapp.ps1` (Windows).
  - Reload the extension in `chrome://extensions/`.
* **Twitter/X Video Fails to Mux:**
  - Twitter/X uses fragmented HLS streams. The in-browser WASM multiplexer includes sample verification fallbacks across chunk tables (`stsz`, `stts`, `stco`, `co64`).
  - Make sure the video has played for at least 1-2 seconds on the page before clicking Download so all initial variant playlists are sniffed.
* **Companion App Not Found:**
  - **macOS:** Verify `~/Library/Application Support/Google/Chrome/NativeMessagingHosts/net.mediasniff.coapp.json` exists and points to `coapp/coapp.sh` with executable permissions (`chmod +x coapp/coapp.sh`).
  - **Linux / Ubuntu:** Verify `~/.config/google-chrome/NativeMessagingHosts/net.mediasniff.coapp.json` (or `~/.config/chromium/NativeMessagingHosts/...` / `~/snap/chromium/common/chromium/NativeMessagingHosts/...`) exists and points to `coapp/coapp.sh`.
  - **Windows:** Verify that `HKCU:\Software\Google\Chrome\NativeMessagingHosts\net.mediasniff.coapp` exists in the Windows Registry pointing to `coapp\net.mediasniff.coapp.json`.

---

## 📄 License

Distributed under the MIT License. See `LICENSE` for more information.
