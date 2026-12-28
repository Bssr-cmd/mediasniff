package net.mediasniff.android

import android.Manifest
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
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
        if (sharedUrl != null) {
            suppressClipboardUntilStop = true
            viewModel.markUrlHandledFromShare(sharedUrl)
            viewModel.analyzeUrl(sharedUrl, autoOpenSnifferOnFail = true)
        }

        setContent {
            MediaSniffTheme {
                MainScreen(
                    viewModel = viewModel,
                    initialTab = if (sharedUrl != null) 1 else 0,
                    onMoveToBackground = { moveTaskToBack(true) },
                    onFullscreenChanged = { videoFs, siteFs, zoomFill -> applyFullscreenWindowState(videoFs, siteFs, zoomFill) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        BackgroundPlaybackService.stop(this)
        viewModel.resumePendingInstallIfReady(this)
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
        if (!isChangingConfigurations &&
            viewModel.isBackgroundPlayAllowedNow() &&
            (viewModel.isMediaPlaying.value || viewModel.manualBackgroundPlayActive.value)
        ) {
            viewModel.markBackgroundTransition()
            BackgroundPlaybackService.start(
                this,
                viewModel.playingTitle.value ?: "YouTube / Media Playback"
            )
        }
    }

    override fun onStop() {
        super.onStop()
        suppressClipboardUntilStop = false
        val keepPlaying = viewModel.isBackgroundPlayAllowedNow() &&
            (viewModel.isMediaPlaying.value || viewModel.manualBackgroundPlayActive.value)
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
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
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
        extractSharedUrl(intent)?.let { url ->
            suppressClipboardUntilStop = true
            viewModel.markUrlHandledFromShare(url)
            viewModel.analyzeUrl(url, autoOpenSnifferOnFail = true)
        }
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
