package net.mediasniff.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.mediasniff.android.data.AppPreferences
import net.mediasniff.android.data.DownloadHistoryStore
import net.mediasniff.android.data.MediaRegistry
import net.mediasniff.android.engine.DirectDownloader
import net.mediasniff.android.engine.DownloadEngine

class MediaSniffApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var preferences: AppPreferences
        private set
    lateinit var registry: MediaRegistry
        private set
    lateinit var downloadEngine: DownloadEngine
        private set
    lateinit var directDownloader: DirectDownloader
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        registry = MediaRegistry(DownloadHistoryStore(this))
        downloadEngine = DownloadEngine(this)
        directDownloader = DirectDownloader()

        createNotificationChannel()

        // Initialize embedded Python/yt-dlp/FFmpeg off the main thread
        appScope.launch {
            try {
                YoutubeDL.getInstance().init(this@MediaSniffApp)
                FFmpeg.getInstance().init(this@MediaSniffApp)
                registry.markEngineReady(true)
                preferences.setYtDlpVersion(downloadEngine.currentVersion())
            } catch (e: Exception) {
                registry.markEngineReady(false, e.message ?: "Failed to initialize yt-dlp/ffmpeg")
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.download_channel_description)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "mediasniff_downloads"
    }
}
