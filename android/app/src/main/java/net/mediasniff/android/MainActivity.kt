package net.mediasniff.android

import android.Manifest
import android.app.UiModeManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.view.WindowManager
import kotlin.system.exitProcess
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import net.mediasniff.android.core.AppThemeMode
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.engine.AppTaskGuardService
import net.mediasniff.android.engine.BackgroundPlaybackService
import net.mediasniff.android.engine.DownloadService
import net.mediasniff.android.sniffer.SnifferWebViewFactory
import net.mediasniff.android.ui.MainScreen
import net.mediasniff.android.ui.MainViewModel
import net.mediasniff.android.ui.MediaSniffTheme

class MainActivity : ComponentActivity() {
    companion object {
        @Volatile
        private var liveActivityCount = 0
    }

    private val viewModel: MainViewModel by viewModels()
    private var suppressClipboardUntilStop = false
    private var taskGuardBound = false
    private var resumeMediaOnForeground = false

    private val taskGuardConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Downloads still proceed even if notifications are denied */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        liveActivityCount++
        requestNotificationPermissionIfNeeded()
        BackgroundPlaybackService.onStopRequested = {
            viewModel.requestPauseAllMedia()
        }
        taskGuardBound = runCatching {
            bindService(Intent(this, AppTaskGuardService::class.java), taskGuardConnection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)

        val sharedUrl = extractSharedUrl(intent)
        val viewUrl = if (sharedUrl == null) extractViewUrl(intent) else null
        if (sharedUrl != null) {
            suppressClipboardUntilStop = true
            viewModel.markUrlHandledFromShare(sharedUrl)
            viewModel.analyzeUrl(sharedUrl, autoOpenSnifferOnFail = true)
        } else if (viewUrl != null) {
            suppressClipboardUntilStop = true
            viewModel.markUrlHandledFromShare(viewUrl)
            viewModel.openUrlInSniffer(viewUrl, autoOpenOnDetect = false)
        }

        setContent {
            val settings by viewModel.settings.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDark = when (settings.themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> systemDark
            }
            LaunchedEffect(settings.themeMode) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        val uiModeMgr = getSystemService(UiModeManager::class.java)
                        uiModeMgr?.setApplicationNightMode(
                            when (settings.themeMode) {
                                AppThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                                AppThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                                AppThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                            }
                        )
                    }
                }
            }
            SideEffect {
                if (!viewModel.isFullscreenActive.value && !viewModel.isSiteFullscreen.value) {
                    @Suppress("DEPRECATION")
                    runCatching {
                        val controller = WindowInsetsControllerCompat(window, window.decorView)
                        window.statusBarColor = android.graphics.Color.parseColor(if (isDark) "#11131B" else "#FAF8FF")
                        window.navigationBarColor = android.graphics.Color.parseColor(if (isDark) "#11131B" else "#FAF8FF")
                        controller.isAppearanceLightStatusBars = !isDark
                        controller.isAppearanceLightNavigationBars = !isDark
                    }
                }
            }
            MediaSniffTheme(darkTheme = isDark) {
                MainScreen(
                    viewModel = viewModel,
                    initialTab = if (sharedUrl != null) 1 else 0,
                    onMoveToBackground = { moveToBackgroundSmoothly() },
                    onFullscreenChanged = { videoFs, siteFs, zoomFill -> applyFullscreenWindowState(videoFs, siteFs, zoomFill) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        BackgroundPlaybackService.stop(this)
        viewModel.notifyActivityResumed()
        viewModel.resumePendingInstallIfReady(this)
        if (resumeMediaOnForeground) {
            resumeMediaOnForeground = false
            Handler(Looper.getMainLooper()).postDelayed({
                SnifferWebViewFactory.activeMediaHolder?.resumeFromAppBackground(forceResume = true)
            }, 150L)
        }
    }

    private fun moveToBackgroundSmoothly() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_CLOSE,
                R.anim.smooth_to_bg_enter,
                R.anim.smooth_to_bg_exit
            )
            moveTaskToBack(true)
        } else {
            moveTaskToBack(true)
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.smooth_to_bg_enter, R.anim.smooth_to_bg_exit)
        }
    }

    override fun onStart() {
        super.onStart()
        BackgroundPlaybackService.stop(this)
        SnifferWebViewFactory.onAppForegroundChanged(
            inForeground = true,
            keepMediaAlive = viewModel.isBackgroundPlayAllowedNow()
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !suppressClipboardUntilStop) {
            checkClipboardForLink()
        }
    }

    override fun onPause() {
        super.onPause()
        if (!isChangingConfigurations) {
            if (viewModel.isBackgroundPlayAllowedNow() &&
                (viewModel.isMediaPlaying.value || viewModel.manualBackgroundPlayActive.value)
            ) {
                resumeMediaOnForeground = false
                viewModel.markBackgroundTransition()
                BackgroundPlaybackService.start(
                    this,
                    viewModel.playingTitle.value ?: "YouTube / Media Playback"
                )
            } else if (!viewModel.isBackgroundPlayAllowedNow() && viewModel.isMediaPlaying.value) {
                resumeMediaOnForeground = true
                SnifferWebViewFactory.activeMediaHolder?.pauseForAppBackground()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        suppressClipboardUntilStop = false
        val keepPlaying = viewModel.isBackgroundPlayAllowedNow() &&
            (viewModel.isMediaPlaying.value || viewModel.manualBackgroundPlayActive.value)
        if (!isChangingConfigurations && !keepPlaying && viewModel.isMediaPlaying.value) {
            resumeMediaOnForeground = true
        }
        SnifferWebViewFactory.onAppForegroundChanged(
            inForeground = false,
            keepMediaAlive = keepPlaying
        )
    }

    override fun onDestroy() {
        liveActivityCount = (liveActivityCount - 1).coerceAtLeast(0)
        if (taskGuardBound) {
            runCatching { unbindService(taskGuardConnection) }
            taskGuardBound = false
        }
        val isUserClosing = !isChangingConfigurations && isFinishing
        if (isUserClosing) {
            BackgroundPlaybackService.stop(this)
            SnifferWebViewFactory.destroyAll()
        }
        super.onDestroy()
        if (isUserClosing && !DownloadService.isDownloadingActive && liveActivityCount == 0) {
            Handler(Looper.getMainLooper()).post {
                if (liveActivityCount == 0 && !DownloadService.isDownloadingActive) {
                    Process.killProcess(Process.myPid())
                    exitProcess(0)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == TRIM_MEMORY_RUNNING_LOW ||
            level == TRIM_MEMORY_RUNNING_CRITICAL ||
            level == TRIM_MEMORY_MODERATE ||
            level == TRIM_MEMORY_COMPLETE ||
            level == TRIM_MEMORY_BACKGROUND
        ) {
            viewModel.requestMemoryTrim()
        }
    }

    private fun applyFullscreenWindowState(videoFullscreen: Boolean, siteFullscreen: Boolean, zoomToFill: Boolean) {
        viewModel.setFullscreenActive(videoFullscreen)
        requestedOrientation = if (videoFullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val sysNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val isNight = when (viewModel.settings.value.themeMode) {
            AppThemeMode.DARK -> true
            AppThemeMode.LIGHT -> false
            AppThemeMode.SYSTEM -> sysNight
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val edgeToEdge = videoFullscreen || siteFullscreen
        WindowCompat.setDecorFitsSystemWindows(window, !edgeToEdge)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        @Suppress("DEPRECATION")
        when {
            videoFullscreen -> {
                window.statusBarColor = android.graphics.Color.BLACK
                window.navigationBarColor = android.graphics.Color.BLACK
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
            siteFullscreen -> {
                // Keep top status bar visible (time, Wi-Fi/5G, battery) styled like official YouTube dark top strip
                window.statusBarColor = android.graphics.Color.parseColor("#0F0F0F")
                window.navigationBarColor = android.graphics.Color.BLACK
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.show(WindowInsetsCompat.Type.statusBars())
                controller.hide(WindowInsetsCompat.Type.navigationBars())
            }
            else -> {
                window.statusBarColor = android.graphics.Color.parseColor(if (isNight) "#11131B" else "#FAF8FF")
                window.navigationBarColor = android.graphics.Color.parseColor(if (isNight) "#11131B" else "#FAF8FF")
                controller.isAppearanceLightStatusBars = !isNight
                controller.isAppearanceLightNavigationBars = !isNight
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sharedUrl = extractSharedUrl(intent)
        val viewUrl = if (sharedUrl == null) extractViewUrl(intent) else null
        if (sharedUrl != null) {
            suppressClipboardUntilStop = true
            viewModel.markUrlHandledFromShare(sharedUrl)
            viewModel.analyzeUrl(sharedUrl, autoOpenSnifferOnFail = true)
        } else if (viewUrl != null) {
            suppressClipboardUntilStop = true
            viewModel.markUrlHandledFromShare(viewUrl)
            viewModel.openUrlInSniffer(viewUrl, autoOpenOnDetect = false)
        }
    }

    private fun extractViewUrl(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val url = intent.dataString?.trim() ?: return null
        return if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) url else null
    }

    private fun checkClipboardForLink() {
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            val clip = cm.primaryClip ?: return
            if (clip.itemCount <= 0) return
            val text = clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val url = Protocol.extractFirstUrl(text) ?: return
            viewModel.onClipboardUrlDetected(url)
        }
    }

    private fun extractSharedUrl(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val rawText = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        return Protocol.extractFirstUrl(rawText)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
