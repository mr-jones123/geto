package io.github.mrjones123.geto.hub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import io.github.mrjones123.geto.MainActivity
import io.github.mrjones123.geto.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

sealed interface DownloadStatus {
    data object Idle : DownloadStatus
    data class Running(val path: String, val bytes: Long, val total: Long) : DownloadStatus
    data class Done(val file: File) : DownloadStatus
    data class Failed(val message: String) : DownloadStatus
}

/**
 * Foreground service that keeps Hugging Face GGUF downloads alive when the screen sleeps or
 * the user switches apps, with a live progress notification and a partial wake lock.
 */
class ModelDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var downloader: HfDownloader? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                downloader?.cancel()
                job?.cancel()
                _status.value = DownloadStatus.Failed("Download cancelled.")
                finishService()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val repo = intent.getStringExtra(EXTRA_REPO).orEmpty()
                val path = intent.getStringExtra(EXTRA_PATH).orEmpty()
                val sizeHint = intent.getLongExtra(EXTRA_SIZE, -1L)
                if (repo.isBlank() || path.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                ensureChannel()
                val fileName = path.substringAfterLast('/')
                startInForeground(buildNotification(fileName, 0L, sizeHint))
                acquireWakeLock()

                downloader?.cancel()
                job?.cancel()

                val http = OkHttpClient.Builder()
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(120, TimeUnit.SECONDS)
                    .build()
                val modelsDir = File(filesDir, "models")
                val dl = HfDownloader(http, modelsDir)
                downloader = dl
                _status.value = DownloadStatus.Running(path, 0L, sizeHint)

                val nm = getSystemService(NotificationManager::class.java)
                var lastNotifyMs = 0L

                job = scope.launch {
                    runCatching {
                        dl.download(repo, path) { bytes, total ->
                            val effTotal = if (total > 0) total else sizeHint
                            _status.value = DownloadStatus.Running(path, bytes, effTotal)
                            val now = System.currentTimeMillis()
                            if (now - lastNotifyMs >= 450L) {
                                lastNotifyMs = now
                                nm?.notify(NOTIFICATION_ID, buildNotification(fileName, bytes, effTotal))
                            }
                        }
                    }.onSuccess { target ->
                        _status.value = DownloadStatus.Done(target)
                        finishService()
                    }.onFailure { e ->
                        _status.value = DownloadStatus.Failed(e.message ?: "Download failed.")
                        finishService()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        downloader?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun finishService() {
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        releaseWakeLock()
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "geto:model_download").apply {
            setReferenceCounted(false)
            acquire(60 * 60 * 1000L) // 1 hour safety ceiling
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Model downloads",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps GGUF model downloads running in the background"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(fileName: String, bytes: Long, total: Long): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ModelDownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pct = if (total > 0) ((bytes * 100L) / total).toInt().coerceIn(0, 100) else -1
        val detail = if (total > 0) {
            "$pct% · ${formatMb(bytes)} / ${formatMb(total)}"
        } else if (bytes > 0) {
            formatMb(bytes)
        } else {
            "Connecting…"
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Downloading $fileName")
            .setContentText(detail)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .addAction(Notification.Action.Builder(null, "Cancel", cancelIntent).build())
            .build()
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format("%.2f GB", mb / 1024.0) else String.format("%.0f MB", mb)
    }

    companion object {
        private const val CHANNEL_ID = "geto_downloads"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_START = "io.github.mrjones123.geto.DOWNLOAD_START"
        private const val ACTION_CANCEL = "io.github.mrjones123.geto.DOWNLOAD_CANCEL"
        private const val EXTRA_REPO = "repo"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_SIZE = "size"

        private val _status = MutableStateFlow<DownloadStatus>(DownloadStatus.Idle)
        val status: StateFlow<DownloadStatus> = _status.asStateFlow()

        fun clearTerminalStatus() {
            if (_status.value is DownloadStatus.Done || _status.value is DownloadStatus.Failed) {
                _status.value = DownloadStatus.Idle
            }
        }

        fun start(context: Context, repo: String, path: String, sizeBytes: Long) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_REPO, repo)
                putExtra(EXTRA_PATH, path)
                putExtra(EXTRA_SIZE, sizeBytes)
            }
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, ModelDownloadService::class.java).setAction(ACTION_CANCEL)
            context.startService(intent)
        }
    }
}
