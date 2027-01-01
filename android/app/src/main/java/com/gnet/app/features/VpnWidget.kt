package com.gnet.app.features

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import com.gnet.app.MainActivity
import com.gnet.app.R
import com.gnet.app.data.LogStore
import com.gnet.app.data.SettingsStore
import com.gnet.app.data.StatsStore
import com.gnet.app.service.ProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Home-screen widget + Quick Settings tile (feature 12). Both toggle
 * the same path the app uses: [ProxyService.start]/[ProxyService.stop]
 * (which starts/stops the VPN service itself when vpnMode is on).
 * VPN consent cannot be granted from a widget/tile, so when
 * [VpnService.prepare] returns an intent we open the app instead.
 *
 * State sync: the app process publishes running/ping into a small
 * SharedPreferences file ([VpnWidgetSync.publish]) and asks the
 * widget to redraw; the widget/tile also read [StatsStore] directly
 * when they run in the app process.
 */
object VpnWidgetSync {
    private const val PREFS = "sitra_widget"

    fun publish(context: Context, running: Boolean, pingMs: Long?) {
        val p = context.getSharedPreferences(
            PREFS, Context.MODE_PRIVATE,
        )
        val edit = p.edit().putBoolean("running", running)
        if (pingMs != null) edit.putLong("ping_ms", pingMs)
        if (!running) edit.remove("ping_ms")
        edit.apply()
        requestUpdate(context)
    }

    fun storedRunning(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("running", false)

    fun storedPing(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("ping_ms", -1L).takeIf { it >= 0 }

    fun storePing(context: Context, pingMs: Long?) {
        val edit = context.getSharedPreferences(
            PREFS, Context.MODE_PRIVATE,
        ).edit()
        if (pingMs == null) edit.remove("ping_ms")
        else edit.putLong("ping_ms", pingMs)
        edit.apply()
        requestUpdate(context)
    }

    fun requestUpdate(context: Context) {
        runCatching {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, VpnWidgetProvider::class.java),
            )
            if (ids.isNotEmpty()) {
                val intent = Intent(
                    context, VpnWidgetProvider::class.java,
                ).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                context.sendBroadcast(intent)
            }
            if (Build.VERSION.SDK_INT >= 24) {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, VpnTileService::class.java),
                )
            }
        }
    }

    fun isRunning(context: Context): Boolean =
        StatsStore.stats.value.running || storedRunning(context)

    /**
     * Toggle from widget/tile. Returns true when the toggle was
     * issued, false when the app must be opened (VPN consent).
     * Blocking settings read; call off the main thread where the
     * caller allows it (widget goAsync / tile coroutine).
     */
    fun toggle(context: Context): Boolean {
        if (isRunning(context)) {
            ProxyService.stop(context)
            publish(context, running = false, pingMs = null)
            return true
        }
        val settings = runBlocking {
            withTimeoutOrNull(3_000) {
                SettingsStore(context).settings.first()
            }
        }
        if (settings?.vpnMode != false &&
            VpnService.prepare(context) != null
        ) {
            return false
        }
        ProxyService.start(context)
        publish(
            context, running = true, pingMs = storedPing(context),
        )
        return true
    }

    fun openApp(context: Context) {
        context.startActivity(
            Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            },
        )
    }
}

class VpnWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray,
    ) {
        ids.forEach { id ->
            manager.updateAppWidget(id, buildViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE -> {
                val pending = goAsync()
                CoroutineScope(
                    SupervisorJob() + Dispatchers.IO,
                ).launch {
                    try {
                        if (!VpnWidgetSync.toggle(context)) {
                            VpnWidgetSync.openApp(context)
                        }
                    } catch (e: Exception) {
                        LogStore.log(
                            "widget", "toggle failed: ${e.message}",
                        )
                    } finally {
                        VpnWidgetSync.requestUpdate(context)
                        pending.finish()
                    }
                }
            }
            ACTION_PING -> {
                val pending = goAsync()
                CoroutineScope(
                    SupervisorJob() + Dispatchers.IO,
                ).launch {
                    try {
                        val settings = withTimeoutOrNull(3_000) {
                            SettingsStore(context).settings.first()
                        }
                        if (settings != null &&
                            settings.scriptIds.isNotEmpty()
                        ) {
                            val ms = relayPingMs(settings)
                            VpnWidgetSync.storePing(context, ms)
                        }
                    } catch (e: Exception) {
                        LogStore.log(
                            "widget", "ping failed: ${e.message}",
                        )
                        VpnWidgetSync.storePing(context, null)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    private fun buildViews(context: Context): RemoteViews {
        val running = VpnWidgetSync.isRunning(context)
        val ping = VpnWidgetSync.storedPing(context)
        return RemoteViews(
            context.packageName, R.layout.widget_vpn,
        ).apply {
            setTextViewText(
                R.id.widget_status,
                if (running) "Sitra connected" else "Sitra off",
            )
            setTextViewText(
                R.id.widget_ping,
                when {
                    !running -> "Tap to connect"
                    ping != null -> "Ping $ping ms"
                    else -> "Connected"
                },
            )
            setTextViewText(
                R.id.widget_toggle,
                if (running) "Disconnect" else "Connect",
            )
            setOnClickPendingIntent(
                R.id.widget_toggle,
                broadcast(context, ACTION_TOGGLE, 1),
            )
            setOnClickPendingIntent(
                R.id.widget_ping,
                broadcast(context, ACTION_PING, 2),
            )
            setOnClickPendingIntent(
                R.id.widget_status,
                PendingIntent.getActivity(
                    context, 3,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or
                        PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
    }

    private fun broadcast(
        context: Context,
        action: String,
        requestCode: Int,
    ): PendingIntent = PendingIntent.getBroadcast(
        context, requestCode,
        Intent(context, VpnWidgetProvider::class.java)
            .setAction(action),
        PendingIntent.FLAG_IMMUTABLE or
            PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val ACTION_TOGGLE = "com.gnet.app.WIDGET_TOGGLE"
        const val ACTION_PING = "com.gnet.app.WIDGET_PING"
    }
}

class VpnTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val toggled = runCatching {
                VpnWidgetSync.toggle(applicationContext)
            }.getOrDefault(false)
            if (!toggled) {
                // VPN consent needs the app UI.
                val intent = Intent(
                    applicationContext, MainActivity::class.java,
                ).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    )
                }
                if (Build.VERSION.SDK_INT >= 34) {
                    startActivityAndCollapse(
                        PendingIntent.getActivity(
                            applicationContext, 0, intent,
                            PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(intent)
                }
            }
            refreshTile()
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val running = VpnWidgetSync.isRunning(applicationContext)
        val ping = VpnWidgetSync.storedPing(applicationContext)
        tile.state = if (running) {
            Tile.STATE_ACTIVE
        } else {
            Tile.STATE_INACTIVE
        }
        tile.label = "Sitra VPN"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !running -> "Off"
                ping != null -> "Ping $ping ms"
                else -> "Connected"
            }
        }
        tile.updateTile()
    }
}
