package net.mediasniff.android.engine

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import net.mediasniff.android.sniffer.SnifferWebViewFactory
import kotlin.system.exitProcess

/**
 * Lightweight bound service receiving reliable onTaskRemoved() when the user swipes
 * MediaSniff off Recents or taps "Close all":
 * - Always halts background playback & cleans WebViews.
 * - If a download is actively running in DownloadService, keeps the process alive to finish it.
 * - Otherwise terminates the app and sandboxed WebView processes cleanly.
 */
class AppTaskGuardService : Service() {
    private val binder = Binder()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTaskRemoved(rootIntent: Intent?) {
        BackgroundPlaybackService.stop(this)
        if (!DownloadService.isDownloadingActive) {
            Handler(Looper.getMainLooper()).post {
                SnifferWebViewFactory.destroyAll()
                stopSelf()
                Process.killProcess(Process.myPid())
                exitProcess(0)
            }
        } else {
            // Downloading in progress: destroy UI WebViews to free RAM while keeping DownloadService alive
            Handler(Looper.getMainLooper()).post {
                SnifferWebViewFactory.destroyAll()
            }
        }
        super.onTaskRemoved(rootIntent)
    }
}
