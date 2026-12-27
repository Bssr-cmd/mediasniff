# MediaSniff for Android

Native **Kotlin + Jetpack Compose** Android APK port of MediaSniff with:

- **In-process `yt-dlp` + `FFmpeg`** via [`youtubedl-android`](https://github.com/junkfood02/youtubedl-android) (`0.18.1`, 16 KB page-size support) — no companion app needed.
- **Built-in Sniffer WebView** combining `WebViewClient.shouldInterceptRequest()` with the adapted [`assets/inject.js`](app/src/main/assets/inject.js) (same YouTube, Instagram, Vimeo, HLS `.m3u8`, and DASH `.mpd` hooks as the Chrome extension, bridged via `MediaSniffBridge`).
- **Share Sheet Support (`ACTION_SEND`)** — share any link directly from YouTube, Instagram, X, or Chrome into MediaSniff.
- **Foreground Service (`dataSync`)** with live notification progress, wake lock, and instant cancellation.
- **Direct OkHttp Downloader** for progressive MP4/MP3 links with automatic fallback to `yt-dlp`.
- **MediaStore Output** saving cleanly into `Downloads/MediaSniff/` on Android 10+ (and legacy `Downloads/MediaSniff/` on Android 7–9).
- **Ephemeral Cookie Handling** matching desktop `coapp/coapp.py`: reads cookies on demand from `CookieManager`, writes to `cacheDir` with owner-only permissions, and wipes/deletes in `finally`.
- **In-app `yt-dlp` Updater** (`Settings → Update yt-dlp`).

## Building the APK

### Option 1: Android Studio (Recommended)
1. Open the `android/` folder in **Android Studio** (Ladybug or newer with JDK 17).
2. Let Gradle sync (downloads `youtubedl-android`, Compose, OkHttp, etc.).
3. Click **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. APKs are written to `app/build/outputs/apk/debug/` (split by ABI: `arm64-v8a` for modern phones, `armeabi-v7a` for older 32-bit devices).

### Option 2: Command Line (Windows)
Install JDK 17 and Android Studio (or Android command-line tools), then inside `android/`:
```powershell
# Generate Gradle wrapper if not already present (or run via Android Studio once)
gradle wrapper --gradle-version 8.11.1
.\gradlew.bat assembleDebug
```

### Option 3: GitHub Actions (No Local Android SDK Required)
Push this repo to GitHub and run the **Build Android APK** workflow (`.github/workflows/android-apk.yml`), then download the `arm64-v8a` APK artifact directly onto your phone.

## Project Structure

- `app/src/main/java/net/mediasniff/android/MediaSniffApp.kt` — initializes `YoutubeDL`, `FFmpeg`, and notification channels off the main thread.
- `app/src/main/java/net/mediasniff/android/core/` — `Protocol.kt` (ported from `shared/protocol.js`), `SmartName.kt` (ported from `lib/smartname.js`), `CookieHelper.kt`, `Models.kt`.
- `app/src/main/java/net/mediasniff/android/data/` — `AppPreferences.kt` (DataStore), `DownloadHistoryStore.kt` (JSON), `MediaRegistry.kt` (reactive `StateFlow` state).
- `app/src/main/java/net/mediasniff/android/engine/` — `DownloadEngine.kt`, `DirectDownloader.kt`, `MediaStoreSaver.kt`, `DownloadService.kt`.
- `app/src/main/java/net/mediasniff/android/sniffer/` — `MediaSniffBridge.kt` (`@JavascriptInterface`) and `SnifferWebView.kt`.
- `app/src/main/java/net/mediasniff/android/ui/` — Material 3 Compose UI (`SnifferTab`, `DownloadsTab`, `SettingsTab`, `StreamSheet`, `MainScreen`, `MainViewModel`).
- `app/src/main/assets/inject.js` — adapted copy of `../content/inject.js` forwarding `MS_*` events directly to `window.MediaSniffBridge.postMessage(...)`.

## Notes

- **First launch:** `youtubedl-android` unpacks embedded Python & FFmpeg binaries on a background thread (takes a few seconds once).
- **Android 13+ notifications:** Grant notification permission when prompted so live progress and the Cancel button appear in the shade.
- **Sideloading:** Install the `arm64-v8a` APK directly on your Android device (enable "Install unknown apps" for your file manager/browser).
