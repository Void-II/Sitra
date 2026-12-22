package com.gnet.app.download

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
import com.gnet.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service (dataSync) that keeps the process alive while
 * downloads run and shows aggregate progress. The engine itself lives
 * in [DownloadManager]; this service only mirrors its state into a
 * notification and stops itself when nothing is active.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        ensureChannel()
        val notification = buildNotification(DownloadManager.jobs.value)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (collectJob == null) {
            collectJob = scope.launch {
                DownloadManager.jobs.collect { jobs ->
                    val active = jobs.filter { it.isActive }
                    if (active.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        val manager = getSystemService(
                            NotificationManager::class.java,
                        )
                        manager?.notify(
                            NOTIFICATION_ID, buildNotification(jobs),
                        )
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        collectJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(jobs: List<DownloadJob>): Notification {
        val active = jobs.filter { it.isActive }
        val first = active.firstOrNull()
        val title = when {
            first == null -> "Downloads"
            active.size == 1 -> first.filename.ifBlank { "Downloading" }
            else -> "${active.size} downloads"
        }
        val percent = if (first != null && first.progressTotal > 0) {
            (first.progress * 100).toInt()
        } else -1
        val text = when (first?.status) {
            DownloadStatus.WAITING_PIPELINE -> "Waiting for GitHub Actions"
            DownloadStatus.ASSEMBLING -> "Assembling file"
            DownloadStatus.PROBING -> "Checking file"
            else -> if (percent >= 0) "$percent%" else "Downloading"
        }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or
                PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (percent >= 0) {
            builder.setProgress(100, percent, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
            ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "Downloads",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 4207

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(
                    Intent(context, DownloadService::class.java),
                )
            }
        }
    }
}
