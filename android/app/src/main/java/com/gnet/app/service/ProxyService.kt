package com.gnet.app.service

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
import com.gnet.app.ca.CaManager
import com.gnet.app.core.ProxyCore
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.SettingsStore
import com.gnet.app.data.StatsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Foreground service owning the proxy core so it survives the UI.
 * The core instance is exposed via [core] for diagnostics (test relay).
 */
class ProxyService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCore()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startCore()
        }
        return START_STICKY
    }

    private fun startCore() {
        startForegroundCompat()
        scope.launch {
            val settings = SettingsStore(applicationContext).settings.first()
            val existing = core
            if (existing != null && existing.isRunning) {
                existing.updateSettings(settings)
                StatsStore.setRunning(true)
                return@launch
            }
            try {
                val ca = CaManager(applicationContext)
                ca.ensureCa()
                val newCore = ProxyCore(ca, settings) { changed ->
                    // Core-learned settings (MITM bypass hosts): merge
                    // into the latest stored settings so a concurrent
                    // UI edit isn't clobbered, then persist.
                    scope.launch {
                        runCatching {
                            val store = SettingsStore(applicationContext)
                            val latest = store.settings.first()
                            store.save(
                                latest.copy(
                                    mitmBypassHosts = changed.mitmBypassHosts,
                                ),
                            )
                        }.onFailure {
                            LogStore.log(
                                "service",
                                "saving learned bypass failed: ${it.message}",
                            )
                        }
                    }
                }
                newCore.start()
                newCore.relay.prewarm()
                core = newCore
                StatsStore.setRunning(true)
                if (settings.vpnMode) {
                    GNetVpnService.start(applicationContext)
                }
            } catch (e: Exception) {
                LogStore.log("service", "start failed: ${e.message}")
                StatsStore.onError("start failed: ${e.message}")
                StatsStore.setRunning(false)
                stopSelf()
            }
        }
    }

    private fun stopCore() {
        GNetVpnService.stop(applicationContext)
        core?.relay?.closeIdlePool()
        com.gnet.app.data.QuotaStore.flush()
        com.gnet.app.data.SiteStats.flush()
        core?.stop()
        core = null
        StatsStore.setRunning(false)
    }

    override fun onDestroy() {
        stopCore()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "G-net", NotificationManager.IMPORTANCE_LOW),
        )
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ProxyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("G-net is running")
            .setContentText("Proxy core active")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(null, "Stop", stopIntent).build(),
            )
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "gnet"
        private const val NOTIFICATION_ID = 1
        const val ACTION_START = "com.gnet.app.START"
        const val ACTION_STOP = "com.gnet.app.STOP"

        @Volatile var core: ProxyCore? = null
            private set

        fun start(context: Context) {
            context.startForegroundService(
                Intent(context, ProxyService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, ProxyService::class.java).setAction(ACTION_STOP),
            )
        }

        /** Push new settings into the running core (ports need a restart). */
        fun applySettings(settings: GNetSettings) {
            core?.updateSettings(settings)
        }
    }
}
