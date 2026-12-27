package net.mediasniff.android

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import net.mediasniff.android.core.Protocol
import net.mediasniff.android.engine.BackgroundPlaybackService
import net.mediasniff.android.ui.MainScreen
import net.mediasniff.android.ui.MainViewModel
import net.mediasniff.android.ui.MediaSniffTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private var suppressClipboardUntilStop = false
    private var inPipMode by mutableStateOf(false)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Downloads still proceed even if notifications are denied */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        BackgroundPlaybackService.onStopRequested = {
            viewModel.requestPauseAllMedia()
        }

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
                    inPipMode = inPipMode,
                    onRequestPip = { enterPipMode() },
                    onFullscreenChanged = { videoFs, siteFs, zoomFill -> applyFullscreenWindowState(videoFs, siteFs, zoomFill) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        BackgroundPlaybackService.stop(this)
    }

    override fun onStart() {
        super.onStart()
        BackgroundPlaybackService.stop(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !suppressClipboardUntilStop) {
            checkClipboardForLink()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (viewModel.isFullscreenActive.value && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode = isInPictureInPictureMode
    }

    override fun onPause() {
        super.onPause()
        val nowInPip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) isInPictureInPictureMode else false
        if (!isChangingConfigurations && !inPipMode && !nowInPip &&
            viewModel.settings.value.backgroundPlayEnabled &&
            viewModel.isMediaPlaying.value
        ) {
            BackgroundPlaybackService.start(
                this,
                viewModel.playingTitle.value ?: "YouTube / Media Playback"
            )
        }
    }

    override fun onStop() {
        super.onStop()
        suppressClipboardUntilStop = false
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }.onFailure {
                viewModel.showToast("Could not enter Popup mode")
            }
        } else {
            viewModel.showToast("Popup (PiP) requires Android 8.0 or newer")
        }
    }

    private fun applyFullscreenWindowState(videoFullscreen: Boolean, siteFullscreen: Boolean, zoomToFill: Boolean) {
        viewModel.setFullscreenActive(videoFullscreen)
        requestedOrientation = if (videoFullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = when {
                    videoFullscreen && zoomToFill -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    else -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                }
            }
        }
        val hideSystemBars = videoFullscreen || siteFullscreen
        WindowCompat.setDecorFitsSystemWindows(window, !hideSystemBars)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (hideSystemBars) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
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
