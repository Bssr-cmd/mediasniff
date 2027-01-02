# Changelog

All notable changes to **MediaSniff** across releases are documented here.

## [v1.0.10] - 2027-01-02
### Added & Improved (Android)
- **Multi-Part HTTP Chunking & True Pause / Resume**: Split range-capable direct downloads (>= 4 MB) into 4–6 parallel HTTP Range parts with byte-offset resume (`PAUSED` state), notification Pause actions, and automatic transient retry backoff.
- **Custom Save Folder (SAF) & Clear Site Data**: Added Android `OpenDocumentTree` folder picker and Reset in Settings, plus separate **Clear Cache** and **Clear Site Data** controls.
- **App & Website Theme (`System` / `Light` / `Dark`)**: Added in-app theme switching synchronized with WebView dark mode (`values-night` + `UiModeManager` + algorithmic darkening) so websites like YouTube and X respect dark mode properly.
- **Browser History, Private Tabs, URL Suggestions & Link Handling**: Added persistent browsing History, live Start Page & URL bar suggestions, Private/Incognito tabs, `ACTION_VIEW` (`http`/`https`) link opening, default-DPI UI scaling adjustments, and a GitHub repository link in Settings.

### Fixed (Android & Browser Extension)
- **YouTube Mid-Stream Fallback & SABR Completeness**: Fixed YouTube chunked downloads failing mid-transfer without mirror/redirect recovery, prioritized all direct/HLS Innertube clients (with `youtubei/v1/visitor_id` for reliable `VISIONOS` access) ahead of SABR, and ensured SABR throws on incomplete stalls instead of saving ~10%–20% partial clips.
- **>1080p MP4 by Default**: 2K (`1440p`) and 4K (`2160p`) downloads now save as `.mp4` whenever an MP4 stream exists, reserving `.mkv` for WebM/VP9-only resolutions or when captions, multiple audio tracks, or Mux as MKV are selected.
- **Extension GitHub Links & Update Notifier**: Added GitHub links and non-blocking `popup.github.update_notifier` release alerts inside the browser extension popup.

## [v1.0.9] - 2027-01-01
### Security & Privacy
- **Native Companion TLS Verification**: Restored full SSL certificate and hostname verification (`ssl.create_default_context()`) in `coapp.py` and `platform_bins.py` when downloading companion tools and media.
- **Same-Origin Authorization Scoping**: Restricted extension `Authorization` header forwarding in DNR rules strictly to the exact source origin so credentials are never leaked cross-origin to third-party CDNs.
- **Android Backup Hardening**: Set `android:allowBackup="false"` and excluded root, database, and shared preference domains in `backup_rules.xml`.

### Fixed & Improved
- **Instagram & Split-Audio Mux Routing**: Clicking the primary `Download` button on Instagram and split-audio streams now automatically routes through the muxing pipeline instead of saving video-only output.
- **Android YouTube Desktop Touch Fix**: Blocked YouTube desktop's long-press context menu (`.ytp-contextmenu`) and HTML5 drag ghost frame (`dragstart` / `-webkit-user-drag: none`) that froze touch controls, while keeping clean Play/Pause synchronization.
- **Documentation & Social Preview**: Reorganized Desktop and Android READMEs with demo GIFs, screenshots, standardized 4K MKV / 1080p MP4 capabilities, and complete privacy/permissions disclosures.

## [v1.0.8] - 2027-01-01
### Fixed & Improved (Android)
- **Fresh Install Startup Crash Fix**: Preserved Apache Commons Compress classes under R8 shrinking so embedded Python and FFmpeg extraction succeeds reliably on fresh installs.
- **Clean Subtitle & Caption Deduplication**: Added cue normalization and rolling-ASR deduplication for downloaded subtitle tracks before muxing into MKV.
- **Readable Update & Changelog Viewer**: Formatted version badges, section headers, and high-contrast bullet notes across both the Update popup and Settings Changelog viewer.

### Added & Changed (Browser Extension & Companion)
- **Side Panel Mode & Toolbar Toggle**: Added a Chrome MV3 Side Panel toggle with live active-tab tracking and exclusive switching between Popup and Side Panel modes.
- **Persistent Downloads Queue & History**: Saved playlist batch queues and download history across popup close and service-worker restarts, with retry and folder reveal actions.
- **Parallel Downloads & Auto-Save**: Added configurable parallel download workers (1 to 4 at once), saved folder handle reuse, and playlist subfolder routing.
- **Audio Cover Art & Metadata Tagging**: Added thumbnail cover art and title/artist metadata tagging across M4A, MP3, Ogg/Opus, WebM, and Companion downloads.
- **UI & Privacy Hardening**: Added conditional Playlist tab visibility, Light/Dark/System themes, collapsible advanced options, and strict request header sanitization so cookies are never persisted.

## [v1.0.7] - 2026-12-31
### Added & Fixed
- **Audio Cover Art Embedding**: Audio downloads (M4A and MP3) now automatically embed the song thumbnail image into file metadata and show embedded cover art in Downloads.
- **Playlist Subfolders in Downloads**: Batch playlist downloads save cleanly inside a dedicated folder named after the playlist under Downloads/MediaSniff.
- **YouTube Music Background Title Sync**: Fixed background player notifications showing the playlist name instead of the active song title when tracks change.

## [v1.0.6] - 2026-12-31
### Added
- **Full On-Device Muxing Engine**: Added on-device MP4 and MKV muxing, 2K/4K VP9 + Opus support, audio track selection, V8 signature solver, BotGuard WebPO, SABR/UMP streaming, and Invidious/Cobalt fallbacks.
- **YouTube Playlist Batch Queue**: Paste, share, or open any YouTube or YouTube Music playlist or Mix to search, multi-select videos, pick quality or audio format, and queue everything at once.
- **Persistent Bookmarks**: Save sites and playlists from the browser bar and launch saved playlists directly into Batch Queue from the Start Page or Bookmarks sheet.
- **Downloads Search, Filter Chips & Queue Control**: Search downloads, filter by All, Video, Audio, MKV, or Failed, set Simultaneous Downloads (1 to 4), toggle Wi-Fi Only Downloads, and clear WebView cache in Settings.
- **YouTube Music & Reorderable Shortcuts**: Pinned YT Music shortcut by default, drag-to-reorder Start Page shortcuts, smooth minimize transition, and previous/next controls.
- **In-App Changelog & Fallback Updater**: Added multi-version changelog notes and GitHub web fallback checks when API rate limits apply.

### Changed & Fixed
- **42% Smaller APK (~56 MB)**: Enabled R8 code and resource shrinking while keeping both bundled FFmpeg and yt-dlp intact.
- **Auto-Resume on Return**: Leaving a playing YouTube video to background cleanly pauses playback and resumes automatically when you return to the app.

## [v1.0.5] - 2026-12-30
### Changed & Fixed
- Removed bundled ffmpeg.exe from git tracking and switched companion archives to lightweight script packages.
- Polished project documentation and release packaging scripts.

## [v1.0.4] - 2026-12-29
### Added & Changed
- Added MIT License, separated extension and companion archives, and unified app branding.
- Added pure-JS MKV muxing, SABR/WebPO YouTube engine, V8 sandbox solver, SPA hydration, Wistia filtering, HLS AES-128 decryption, and concurrent chunking in the extension.

## [v1.0.3] - 2026-12-29
### Fixed
- Improved YouTube SPA loading speed and Desktop UI scaling on phones and tablets.
- Fixed accidental tap-to-pause behavior in Desktop mode and mid-playback session cutoffs.
- Reduced auto-update cooldown to 10 minutes and persisted timestamps only on successful checks.

## [v1.0.2] - 2026-12-28
### Added & Fixed
- Added standard browser downloads and long-press image/link context menu.
- Fixed swipe-to-close cleanup, early YouTube title/format probing, manual background play toggle, and background service teardown stability.
- Hardened CI release signing and Gradle build diagnostics.

## [v1.0.1] - 2026-12-28
### Added & Fixed
- Added in-app GitHub Releases updater with live progress and native PackageInstaller launch.
- Fixed Android 15 foreground service startup timing, FFmpeg native library extraction, and idle background WebView CPU drain.
- Expanded Android documentation and cleaned up temporary scratch scripts.

## [v1.0.0] - 2026-12-27
### Added
- Initial public MediaSniff Android release featuring Ad & Tracker Shield, movable Stream Sniffer pill, On-Device HLS/DASH and yt-dlp fallback engine, Background Playback, and Picture-in-Picture mode.
