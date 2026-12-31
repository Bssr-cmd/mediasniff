# Changelog

All notable changes to **MediaSniff** across releases are documented here.

## [v1.0.7] - 2026-12-31
### Added & Fixed
- **Audio Cover Art / Thumbnail Embedding**: Audio downloads (`.m4a`, `.mp3`) now automatically embed the song's thumbnail image directly into the audio file metadata (`attached_pic` / ID3v2 APIC cover art) via FFmpeg and display embedded cover art in Downloads.
- **Playlist Subfolders in Downloads**: Batch playlist downloads save directly into `Downloads/MediaSniff/<Playlist Name>/` (preserving each track's clean title inside its playlist folder) instead of scattering individual files into the root folder.
- **YouTube Music Background Title Sync**: Fixed background player metadata on YouTube Music showing the playlist name while the artwork updated; now resolves the active track directly from `movie_player.getVideoData()`, scoped player-bar elements, and staggered metadata re-checks on song changes.

## [v1.0.6] - 2026-12-31
### Added
- **Full On-Device Muxing & Extension-Parity Engine**: Pure-Kotlin MP4/MKV muxer with 2K/4K VP9+Opus MKV embedding, direct audio track download & track selector, V8 JS signature solver (`YtJsSandbox`), BotGuard WebPO, SABR/UMP streaming (`YtSabrDownloader`), and Invidious/Cobalt fallbacks.
- **YouTube Playlist Batch Queue**: Paste, share, or open any YouTube / YouTube Music playlist or Mix (`PL...`, `OLAK...`, `RD...`) to search, multi-select videos, choose quality (`4K`–`360p` / `M4A` / `MP3`), toggle MKV/yt-dlp, and batch queue at once.
- **Persistent Bookmarks**: Save pages & playlists from the browser bar and launch saved playlists directly into Batch Queue from the Start Page or Bookmarks sheet.
- **Downloads Search, Filter Chips & Queue Control**: Search saved/queued items by title/URL, filter by `All`, `Video`, `Audio`, `MKV`, or `Failed`, configure **Simultaneous Downloads** (`1`–`4`), toggle **Wi-Fi Only Downloads** (auto-pauses on cellular and resumes on Wi-Fi), and inspect/clear **WebView & Temp Cache** in Settings.
- **YouTube Music Enhancements & Reorderable Shortcuts**: Pinned YT Music Quick Shortcut by default, drag-to-reorder Start Page shortcuts, smooth minimize-to-background transition, and previous/next track navigation.
- **In-App Version Changelog & Web Fallback Updater**: Multi-version changelog aggregation between your installed version and the latest release, zero-rate-limit GitHub web fallback, and a dedicated **Changelog** viewer in Settings.

### Changed & Fixed
- **42% Smaller APK (`~56 MB`)**: Enabled R8 code and resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`) while keeping both bundled FFmpeg and yt-dlp intact.
- **Auto-Resume on Return**: Leaving a playing YouTube video to background (with Auto Background Playback OFF) cleanly pauses in the background and automatically resumes when returning to the app.

## [v1.0.5] - 2026-12-30
### Changed & Fixed
- Untracked bundled `coapp/ffmpeg.exe` from repository and made companion archives lightweight script-only packages.
- Polished project READMEs and extension/companion release packaging.

## [v1.0.4] - 2026-12-29
### Added & Changed
- Added MIT `LICENSE`, separated extension and companion release zips, and unified branding across extension & Android releases.
- Added pure-JS MKV muxing, SABR/WebPO YouTube engine, MV3 V8 sandbox solver, SPA hydration, Wistia segment filtering, HLS AES-128 decryption, audio-only downloads, and concurrent range chunking in the browser extension.

## [v1.0.3] - 2026-12-29
### Fixed
- Optimized YouTube SPA speed and desktop viewport scaling on mobile & tablet screens.
- Fixed YouTube desktop touch pause/play annoyance and mid-playback session timeouts.
- Shortened auto-update check cooldown from 12 hours to 10 minutes and persisted last-checked timestamps only on successful checks.

## [v1.0.2] - 2026-12-28
### Added & Fixed
- Added standard Chrome-style browser downloads (`DownloadListener`) and long-press image/link context menu.
- Fixed task removal cleanup, pre-probing YouTube titles/formats, manual background play toggle, and `RejectedExecutionException` teardown guard in `BackgroundPlaybackService`.
- Hardened CI keystore decoding and Gradle failure reporting.

## [v1.0.1] - 2026-12-28
### Added & Fixed
- Added in-app GitHub Releases self-updater (`AppUpdateManager`) with live download progress and native `PackageInstaller` flow.
- Fixed `ForegroundServiceDidNotStartInTimeException` on Android 15 (`targetSdk 35`), FFmpeg native library initialization (`libffmpeg.zip.so`), and background idle WebView CPU drain.
- Expanded Android documentation and removed temporary reverse-engineering scratch files.

## [v1.0.0] - 2026-12-27
### Added
- Initial public MediaSniff Android release with Brave-style Ad & Tracker Shield, movable Stream Sniffer pill, On-Device HLS/DASH & `yt-dlp` fallback downloader, Background Playback service, and PiP support.
