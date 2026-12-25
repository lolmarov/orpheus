package com.music.spotui.data.offline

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.myspoti.MainActivity
import app.myspoti.engine.R

/**
 * Keeps track downloads alive when the app is minimized or the screen is locked.
 * Runs as a `dataSync` foreground service while `OfflineDownloader` has pending/running items
 * and stops itself cleanly as soon as the queue drains, is cancelled, or pauses offline.
 */
class OfflineDownloadService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        ensureChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            OfflineDownloader.stopAll()
            PodcastDownloader.stopAll()
            stopSelf()
            return START_NOT_STICKY
        }
        val summary = activeSummary()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(summary), fgsType)
        val online = runCatching { OfflineStore.isOnline(this) }.getOrDefault(false)
        if (!online || summary.remaining <= 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        releaseWakeLock()
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        startRequested = false
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            wakeLock = this
        }
        runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(summary: OfflineDownloader.ActiveSummary): Notification {
        val count = maxOf(1, summary.remaining)
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, OfflineDownloadService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.download_notif_title, count))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, getString(R.string.download_notif_stop), stopPendingIntent)
        val title = summary.currentTitle
        if (!title.isNullOrBlank()) {
            builder.setContentText(title)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "orpheus_downloads"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_STOP = "com.music.spotui.action.STOP_DOWNLOADS"
        private const val WAKE_LOCK_TAG = "Orpheus:OfflineDownload"
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L

        @Volatile
        private var running = false
        @Volatile
        private var startRequested = false

        private fun activeSummary(): OfflineDownloader.ActiveSummary {
            val music = if (OfflineDownloader.isPaused) OfflineDownloader.ActiveSummary(0, null)
                else OfflineDownloader.activeSummary()
            val podcast = PodcastDownloader.activeSummary()
            return OfflineDownloader.ActiveSummary(
                remaining = music.remaining + podcast.remaining,
                currentTitle = music.currentTitle ?: podcast.currentTitle,
            )
        }

        fun sync(context: Context) {
            val app = context.applicationContext
            val summary = activeSummary()
            val online = runCatching { OfflineStore.isOnline(app) }.getOrDefault(false)
            if (summary.remaining > 0 && online) {
                val intent = Intent(app, OfflineDownloadService::class.java)
                val ok = runCatching {
                    if (running) app.startService(intent)
                    else ContextCompat.startForegroundService(app, intent)
                }.isSuccess
                if (ok) startRequested = true
            } else if (running || startRequested) {
                startRequested = false
                runCatching {
                    app.stopService(Intent(app, OfflineDownloadService::class.java))
                }
            }
        }
    }
}
