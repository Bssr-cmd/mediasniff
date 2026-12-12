<div align="center">
  <img src="icons/icon128.png" alt="MediaSniff Logo" width="128">
  <h1>MediaSniff</h1>
  <p><strong>Advanced Media Sniffer & High-Resolution Stream Downloader for Chrome & Chromium Browsers</strong></p>
  <p>Seamlessly intercept, parse, mux, and download HLS, DASH, fMP4, and 4K streaming media with in-browser WebAssembly and cross-platform native companion app acceleration on Windows, macOS, and Linux.</p>
</div>

<br />

## 📖 What is MediaSniff?

Most modern streaming platforms (YouTube, Twitter/X, Instagram, Vimeo, and video portals) no longer serve videos as plain `.mp4` links. Instead, video and audio are split into separate tracks, sliced into hundreds of fragmented or encrypted chunks (HLS `.m3u8`, DASH `.mpd`, or `.m4s`), and protected by anti-bot checks or CORS restrictions.

**MediaSniff** provides a dual-engine solution across **Windows**, **macOS**, and **Linux (Ubuntu, Debian, Fedora, Arch, Mint, Pop!_OS)**:

1. **In-Browser WebAssembly Engine (Works Everywhere, Zero Extra Setup):** Intercepts media traffic, downloads video and audio segments concurrently, and muxes them directly inside browser memory into standard ISO BMFF `.mp4` files. Works out of the box on every OS supporting Chromium browsers.
2. **Cross-Platform Native Companion App (`coapp`):** Routes high-resolution (1080p / 4K / 2160p) YouTube and authenticated streams to a local native messaging host (`coapp/coapp.py` wrapping `yt-dlp` + `ffmpeg`) via Chrome's Native Messaging API, eliminating HTTP 403 Forbidden errors and CORS restrictions and saving directly to your system `Downloads` folder.

---

## 💻 Platform & Browser Compatibility

| Operating System | Architectures | Supported Browsers | Native Companion Launcher |
| :--- | :--- | :--- | :--- |
| **Windows 10 / 11** | `x64`, `ARM64` | Chrome, Edge, Brave, Chromium, Vivaldi | `coapp\coapp.bat` (`HKCU` Registry) |
| **macOS** | Apple Silicon (`arm64`) & Intel (`x64`) | Chrome, Chrome Beta/Canary, Chromium, Edge, Brave, Vivaldi, Arc | `coapp/coapp.sh` (`~/Library/Application Support/...`) |
| **Ubuntu & Linux Distros** | `x86_64`, `aarch64` (`arm64`) | Chrome (`.deb`/`.rpm`), Chromium (`.deb`/Snap/Flatpak), Edge, Brave, Vivaldi | `coapp/coapp.sh` (`~/.config/...`, Snap, Flatpak) |

---

## 🌟 Key Features

* **Universal Protocol Support:** Automatically sniffs, reconstructs, and downloads:
  * **HLS (HTTP Live Streaming):** Master playlists, variant renditions, MPEG-TS, and fragmented MP4 (fMP4) chunks.
  * **DASH (Dynamic Adaptive Streaming over HTTP):** Video + audio adaptation sets.
  * **Direct MP4 / WebM / Progressive streams.**
* **Dual-Engine Architecture:**
  * **In-Browser WASM Muxer:** ISO BMFF box manipulation and MPEG-TS demuxing for Twitter/X, Instagram, Vimeo, and general web streams.
  * **Native Companion App (`yt-dlp` + `ffmpeg`):** Reliable 1080p and 4K (2160p) YouTube downloads with automatic fallback to the in-browser engine if the companion app is not installed.
* **Automatic Platform Binary Management:** Automatically detects or downloads the right `yt-dlp` and static `ffmpeg` builds for your OS and CPU architecture (`win32-x64`, `darwin-arm64`, `darwin-x64`, `linux-x64`, `linux-arm64`).
* **Live Progress & Speed Metrics:** Real-time percentage updates, download speeds, and step-by-step pipeline status directly in the extension popup.
* **Auto-Subtitles & Metadata:** Automatically discovers multi-language subtitle tracks (`.vtt`), strips duplicate headers, and grabs video thumbnails.
* **Stream to Disk (File System API):** Write chunks directly to local storage to minimize memory usage on long videos.
* **Security & Privacy First:** Zero cloud dependency. Delegated cookies are written only to ephemeral temporary files (`0600` permissions on POSIX) for active `yt-dlp` jobs, deleted immediately in `finally` / exit cleanup blocks, and redacted in `coapp/coapp.log`.

---

## 🚀 Installation & Setup

### Step 1: Load the Browser Extension (All Systems)

1. **Download or clone the repository:**
   ```bash
   git clone https://github.com/Bssr-cmd/mediasniff.git
   cd mediasniff
   ```
   *(Or click **Code → Download ZIP** on GitHub and extract it—for Ubuntu Snap Chromium, extract into a non-hidden folder in your home directory such as `~/mediasniff` or `~/Downloads/mediasniff`.)*

2. Open your Chromium-based browser and go to:
   * Chrome / Chromium: `chrome://extensions/`
   * Microsoft Edge: `edge://extensions/`
   * Brave: `brave://extensions/`
   * Vivaldi: `vivaldi://extensions/`
3. Enable **Developer mode** (top-right toggle).
4. Click **Load unpacked** and select the `mediasniff` root folder (the folder containing `manifest.json`).
5. Pin **MediaSniff** to your browser toolbar.

> **Alternative:** If using pre-built release archives from `dist/`, load the extracted `mediasniff-chrome-extension.zip` folder in `chrome://extensions/`, then extract the companion archive for your OS (`mediasniff-companion-macos-linux.zip` or `mediasniff-companion-windows-x64.zip`).

---

### Step 2: Install the Native Companion App (For 1080p / 4K YouTube)

Run the one-time setup script for your operating system from inside the `mediasniff` folder.

#### 🍎 macOS (Apple Silicon M1–M4 & Intel)

1. **Prerequisite — Python 3.7+:**
   macOS systems with Homebrew or Xcode Command Line Tools already have Python 3. If not installed yet, install it via Homebrew:
   ```bash
   brew install python3
   ```
   *(Or `xcode-select --install`, or download from [python.org](https://www.python.org/downloads/macos/).)*

2. **Run the installer:**
   ```bash
   bash coapp/install.sh
   ```
   **What this does on macOS:**
   * Detects your Python 3 interpreter (checking Homebrew `/opt/homebrew/bin/python3`, `/usr/local/bin/python3`, python.org frameworks, and Xcode CLT).
   * Generates an executable POSIX wrapper at `coapp/coapp.sh` with `PATH` configured for Homebrew and local tools (since macOS GUI apps do not inherit shell `PATH`).
   * Scans your browser profiles and computes unpacked Extension IDs to populate `allowed_origins`.
   * Installs `net.mediasniff.coapp.json` into:
     * `~/Library/Application Support/Google/Chrome/NativeMessagingHosts/`
     * `~/Library/Application Support/Chromium/NativeMessagingHosts/`
     * `~/Library/Application Support/Microsoft Edge/NativeMessagingHosts/`
     * `~/Library/Application Support/BraveSoftware/Brave-Browser/NativeMessagingHosts/`
     * `~/Library/Application Support/Vivaldi/NativeMessagingHosts/`
     * *(Plus Chrome Beta, Chrome Canary, and Arc if installed)*
   * Locates existing `yt-dlp` and `ffmpeg` (or automatically downloads `yt-dlp_macos` and static `ffmpeg` for `darwin-arm64` / `darwin-x64` into `coapp/`).

3. **Reload the extension** in `chrome://extensions/` (click the refresh icon on MediaSniff).

4. **To uninstall on macOS:**
   ```bash
   bash coapp/uninstall.sh
   ```

---

#### 🐧 Ubuntu & Linux Distros (Debian, Pop!_OS, Mint, Fedora, Arch)

1. **Prerequisite — Python 3.7+:**
   Ubuntu and most Linux desktops include `python3` out of the box. If missing on minimal setups:
   ```bash
   sudo apt update && sudo apt install -y python3
   ```

2. **Run the installer:**
   ```bash
   bash coapp/install.sh
   ```
   **What this does on Linux:**
   * Generates an executable launcher `coapp/coapp.sh` with `chmod +x` and LF line endings.
   * Scans browser profiles for your loaded MediaSniff Extension ID and computes deterministic unpacked IDs.
   * Installs `net.mediasniff.coapp.json` into standard XDG browser directories:
     * `~/.config/google-chrome/NativeMessagingHosts/`
     * `~/.config/chromium/NativeMessagingHosts/`
     * `~/.config/microsoft-edge/NativeMessagingHosts/`
     * `~/.config/BraveSoftware/Brave-Browser/NativeMessagingHosts/`
     * `~/.config/vivaldi/NativeMessagingHosts/`
   * **Ubuntu Snap & Flatpak support:** Automatically registers manifests inside `~/snap/chromium/common/chromium/NativeMessagingHosts/`, `~/snap/chromium/current/.config/chromium/NativeMessagingHosts/`, `~/snap/brave/current/...`, and `~/.var/app/...` (Flatpak Chrome, Chromium, Brave, Edge) when those directories exist.
   * Locates `yt-dlp` and `ffmpeg` on your system or automatically downloads `yt-dlp_linux` / `yt-dlp_linux_aarch64` and static `ffmpeg` (`linux-x64` / `linux-arm64`) into `coapp/`.
   * Resolves your localized Downloads directory via `xdg-user-dir DOWNLOAD` / `~/.config/user-dirs.dirs` (defaulting to `~/Downloads`).

3. **Reload the extension** in `chrome://extensions/`.

4. **Ubuntu Snap Chromium Confinement Note:**
   If you use the default Ubuntu **Snap** version of Chromium (`snap install chromium`), Snap's strict confinement blocks access to hidden dotfiles/directories and paths outside `$HOME`. Keep the `mediasniff` folder in a normal non-hidden location inside your home directory (e.g., `~/mediasniff` or `~/Downloads/mediasniff`).

5. **To uninstall on Linux:**
   ```bash
   bash coapp/uninstall.sh
   ```

---

#### 🪟 Windows (10 / 11)

1. **Option A — 1-Click Batch Installer:**
   Double-click `coapp\install.bat` (or run it from Command Prompt).
2. **Option B — PowerShell:**
   ```powershell
   powershell -ExecutionPolicy Bypass -File coapp\install_coapp.ps1
   ```
3. **Option C — Cross-Platform Python Installer:**
   ```powershell
   python coapp\install_coapp.py
   ```
   **What this does on Windows:**
   * Uses bundled portable Python (`coapp\python\python.exe`), system Python, or auto-downloads portable Python 3.12 if needed.
   * Generates `coapp\coapp.bat`.
   * Registers `HKCU:\Software\...\NativeMessagingHosts\net.mediasniff.coapp` for Chrome, Edge, Brave, Chromium, and Vivaldi.
   * Verifies/downloads `yt-dlp.exe` and `ffmpeg.exe`.
4. **Reload the extension** in `chrome://extensions/`.
5. **To uninstall on Windows:** Double-click `coapp\uninstall.bat` or run `powershell -ExecutionPolicy Bypass -File coapp\uninstall_coapp.ps1`.

---

### Installer CLI Options (`coapp/install_coapp.py`)

If you extracted the companion app separately from the extension folder, or want custom control:

```bash
# Register an explicit Extension ID (shown on chrome://extensions/)
python3 coapp/install_coapp.py --extension-id <YOUR_32_CHAR_EXTENSION_ID>

# Skip pre-downloading yt-dlp and ffmpeg during installation
python3 coapp/install_coapp.py --skip-deps

# Uninstall native messaging host registrations
python3 coapp/install_coapp.py --uninstall
```

*(Note: Using `bash coapp/install.sh --extension-id <ID>` passes flags straight through to `install_coapp.py`.)*

---

## 🎮 How to Use

1. **Navigate & Play:** Visit any website with media (YouTube, Twitter/X, Instagram, Vimeo, etc.) and start playing the video.
2. **Open MediaSniff:** Click the MediaSniff icon in your browser toolbar.
3. **Choose Quality & Track:**
   * Select your target video quality (e.g., `2160p (4K)`, `1080p`, `720p`).
   * Select your desired audio track (AAC or Opus).
4. **Download:**
   * **Download:** Downloads the video. YouTube and authenticated streams automatically route through the native companion app (saving directly to your `Downloads` folder: `~/Downloads` on macOS/Linux, `C:\Users\<user>\Downloads` on Windows) and seamlessly fall back to the in-browser engine if the companion app is absent.
   * **Mux:** Combines separate video and audio tracks in-browser using WebAssembly.
   * **Stream to Disk:** Uses the File System Access API to write large streams directly to disk with minimal RAM usage.
   * **yt-dlp:** Forces acquisition directly through the native companion app.

---

## 🏗️ Technical Architecture

```mermaid
flowchart TD
    subgraph Browser["Chromium Browser (Windows / macOS / Linux)"]
        A["Webpage / Network Traffic"] -->|"Intercept Requests"| B["content/inject.js & content.js"]
        B -->|"Sniffed URLs & Manifests"| C["background/service-worker.js"]
        C -->|"Open UI"| D["popup/popup.js (User Interface)"]
        C -->|"In-Browser WASM Muxing"| E["background/offscreen.js"]
        E --> F["lib/muxer.js & lib/fmp4-converter.js & lib/ts-converter.js"]
    end

    subgraph Native["Local System (Native Companion Host)"]
        C -->|"chrome.runtime.connectNative"| G["coapp/coapp.sh (macOS/Linux) or coapp/coapp.bat (Windows)"]
        G --> H["coapp/coapp.py + platform_bins.py"]
        H --> I["yt-dlp (Stream Acquisition)"]
        I --> J["ffmpeg (Lossless Remuxing)"]
        J --> K["Saved to System Downloads Folder"]
        H -.->|"Progress Updates via Stdio"| C
    end
```

### Module Overview

| Component | File Path | Functionality |
| :--- | :--- | :--- |
| **Service Worker** | `background/service-worker.js` | Media registry, network request interception, route orchestration (Native vs. WASM) with duplicate fallback protection. |
| **Offscreen Engine** | `background/offscreen.js` | Sandboxed context executing segment assembly and WebAssembly muxing. |
| **FMP4 Converter** | `lib/fmp4-converter.js` | Parses ISO BMFF atoms (`moov`, `moof`, `traf`, `trun`, `mdat`) and reconstructs clean non-fragmented MP4 files. |
| **MPEG-TS Converter** | `lib/ts-converter.js` | Demuxes MPEG-TS transport packets, synchronizes PES video/audio streams, and generates standard MP4 containers. |
| **WASM Muxer** | `lib/muxer.js` | WebAssembly remuxer supporting multi-track interleaving and container validation. |
| **Companion Host** | `coapp/coapp.py` | Cross-platform Native Messaging host wrapping `yt-dlp` and `ffmpeg` with ephemeral cookie delegation, process-group cancellation, and progress streaming. |
| **Platform Binary Helper** | `coapp/platform_bins.py` | OS/architecture detection, `Downloads` resolution (including Linux XDG), tool discovery, and automatic `yt-dlp`/`ffmpeg` downloads. |
| **Cross-Platform Installer** | `coapp/install_coapp.py` | Detects Extension IDs, writes `coapp.sh`/`coapp.bat`, registers Native Messaging manifests across Windows, macOS, and Linux browsers. |
| **POSIX Wrappers** | `coapp/install.sh`, `coapp/uninstall.sh` | One-command terminal installer/uninstaller for macOS and Linux. |
| **In-Tab Fetch Proxy** | `content/content.js` | Tab-delegated `googlevideo.com` fetch bridge routing CDN stream requests with official `Origin: https://www.youtube.com` headers. |

---

## 📦 Packaging & Running Tests

### Build Release ZIP Archives
```bash
python3 package_release.py
```
This outputs three archives in `dist/`:
1. `dist/mediasniff-companion-windows-x64.zip` — Windows companion bundle (with portable Python, `yt-dlp.exe`, `ffmpeg.exe`, `install.bat`, `install_coapp.ps1`).
2. `dist/mediasniff-companion-macos-linux.zip` — macOS & Linux companion bundle (`install.sh`, `uninstall.sh`, `install_coapp.py`, `coapp.py`, `platform_bins.py`, with LF line endings and `0755` executable bits preserved).
3. `dist/mediasniff-chrome-extension.zip` — Cross-platform Chrome/Chromium extension bundle.

### Run Automated Tests
```bash
# Cross-platform binary URLs, POSIX paths, shell LF endings, and zip permissions
python3 tests/test_crossplatform.py

# Routing classification, synthetic HLS muxing, native host stdio correlation, and cookie cleanup
python3 tests/test_phase_c.py

# Full E2E verification suite (manifest/registration, ping/pong, downloads, cancellation, uninstall)
python3 tests/test_installer_and_downloads_e2e.py
```

---

## 🛠️ Troubleshooting

* **Companion App Not Found / `NATIVE_UNAVAILABLE`:**
  * **macOS:**
    * Check that `~/Library/Application Support/Google/Chrome/NativeMessagingHosts/net.mediasniff.coapp.json` (or the folder for Brave/Edge/Chromium) exists and its `"path"` points to `coapp/coapp.sh`.
    * Ensure `coapp/coapp.sh` and `coapp/coapp.py` are executable (`chmod +x coapp/coapp.sh coapp/coapp.py`).
    * Check `coapp/coapp.log` for startup or binary errors.
  * **Ubuntu / Linux:**
    * Check `~/.config/google-chrome/NativeMessagingHosts/net.mediasniff.coapp.json` (or `~/.config/chromium/NativeMessagingHosts/...`).
    * If using **Ubuntu Snap Chromium**, verify `~/snap/chromium/common/chromium/NativeMessagingHosts/net.mediasniff.coapp.json` exists and that your `mediasniff` directory is NOT inside a hidden folder (e.g., do not put it in `~/.local/...` or `/tmp`).
    * Re-run `bash coapp/install.sh` after loading the extension so your exact Extension ID is included in `allowed_origins`.
  * **Windows:**
    * Verify `HKCU:\Software\Google\Chrome\NativeMessagingHosts\net.mediasniff.coapp` exists in the Windows Registry and points to `coapp\net.mediasniff.coapp.json`.
  * **All OSes:** Reload the extension in `chrome://extensions/` after running the installer, or pass your Extension ID manually:
    ```bash
    bash coapp/install.sh --extension-id <YOUR_EXTENSION_ID>
    ```
* **YouTube shows HTTP 403 or Video Stream Error:**
  * MediaSniff includes an **In-Tab Fetch Delegation** engine that bypasses 403 blocks directly from the browser tab.
  * For 1080p/4K via Native Companion mode, verify `yt-dlp` and `ffmpeg` are working (`coapp/yt-dlp --version` and `coapp/ffmpeg -version` on macOS/Linux, or `coapp\yt-dlp.exe --version` on Windows) and reload the extension.
* **macOS "python3" Xcode Command Line Tools Popup:**
  * Run `bash coapp/install.sh` (rather than calling `/usr/bin/python3` directly)—it checks Homebrew (`/opt/homebrew/bin/python3`, `/usr/local/bin/python3`) and python.org frameworks first, and checks `xcode-select -p` before touching `/usr/bin/python3`.
* **Twitter/X Video Fails to Mux:**
  * Let the video play for 1–2 seconds on the page before clicking Download so all initial HLS variant playlists are sniffed.

---

## 📄 License

Distributed under the MIT License. See `LICENSE` for more information.
