package com.gnet.app.ui

import androidx.compose.animation.animateColorAsState
import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.Mode
import com.gnet.app.data.ScriptStatus
import com.gnet.app.data.Stats
import com.gnet.app.data.StatsStore
import com.gnet.app.data.TrafficTotalsStore
import com.gnet.app.features.AppLockGate
import com.gnet.app.features.AppLockSession
import com.gnet.app.features.AppLockStore
import com.gnet.app.features.VpnWidgetSync
import com.gnet.app.service.ProxyService
import com.gnet.app.telegram.TelegramManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class Tab(val label: String, val icon: ImageVector) {
    VPN("VPN", Icons.Outlined.Shield),
    SCRIPT("Script", Icons.Outlined.Code),
    UTILITIES("Utilities", Icons.Outlined.Apps),
    SETTINGS("Settings", Icons.Outlined.Settings),
    ABOUT("About", Icons.Outlined.Info),
}

@Composable
fun GNetRoot(vm: GNetViewModel) {
    var tab by remember { mutableStateOf(Tab.VPN) }
    // Root collects only the slices it renders/acts on. Collecting
    // the full settings/stats objects here recomposed the whole
    // Scaffold (top bar, nav, active tab) on every settings edit
    // and on every traffic chunk (StatsStore publishes per pipe
    // chunk while connected) — even on tabs showing neither. The
    // tab branches below collect full settings themselves, and the
    // VPN tab samples the live counters.
    val rootSettings by remember(vm) {
        vm.settings.map { it.autoConnect to it.vpnMode }
            .distinctUntilChanged()
    }.collectAsState(
        initial = vm.settings.value.autoConnect to
            vm.settings.value.vpnMode,
    )
    val (autoConnect, vpnMode) = rootSettings
    val running by remember {
        StatsStore.stats.map { it.running }.distinctUntilChanged()
    }.collectAsState(initial = StatsStore.stats.value.running)
    val context = LocalContext.current

    // App lock: locked on start when enabled; relocked after the
    // configured background timeout. Session state survives
    // recomposition/config change, not process death.
    var appLocked by remember {
        mutableStateOf(
            AppLockStore.config(context).enabled &&
                !AppLockSession.appUnlocked,
        )
    }
    DisposableEffect(context) {
        val activity = context as? androidx.activity.ComponentActivity
        val observer = androidx.lifecycle.LifecycleEventObserver {
                _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP ->
                    AppLockSession.backgroundedAtMs =
                        System.currentTimeMillis()
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    val cfg = AppLockStore.config(context)
                    val awayMs = System.currentTimeMillis() -
                        AppLockSession.backgroundedAtMs
                    if (cfg.enabled && cfg.timeoutSec >= 0 &&
                        AppLockSession.backgroundedAtMs > 0 &&
                        awayMs >= cfg.timeoutSec * 1000L
                    ) {
                        AppLockSession.relock()
                        appLocked = true
                    }
                }
                else -> Unit
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    // Widget/tile state sync (running + last ping).
    val pingMs by remember {
        vm.connectionPing.map { it.latencyMs }.distinctUntilChanged()
    }.collectAsState(initial = null)
    LaunchedEffect(running, pingMs) {
        VpnWidgetSync.publish(context, running, pingMs)
    }

    val vpnPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            ProxyService.start(context)
        }
    }
    // Auto-connect once per app start (settings load asynchronously, so
    // key on autoConnect flipping true; the flag prevents loops).
    var autoConnectTried by remember { mutableStateOf(false) }
    LaunchedEffect(autoConnect, running, appLocked) {
        if (autoConnect && !autoConnectTried && !running &&
            !appLocked
        ) {
            autoConnectTried = true
            if (vpnMode) {
                val intent = VpnService.prepare(context)
                if (intent != null) vpnPermission.launch(intent)
                else ProxyService.start(context)
            } else {
                ProxyService.start(context)
            }
        }
    }

    // Persistent lifetime traffic totals (hero card); init is
    // idempotent and merges any pre-init in-process deltas.
    LaunchedEffect(Unit) { TrafficTotalsStore.init(context) }

    // Incremented by the VPN tab's CA warning button: switches to
    // the Script tab with Setup -> CA Certificate expanded.
    var scriptCaSignal by remember { mutableIntStateOf(0) }
    val haptics = LocalHapticFeedback.current
    fun toggleConnection() {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        if (running) {
            ProxyService.stop(context)
        } else if (vpnMode) {
            val intent = VpnService.prepare(context)
            if (intent != null) vpnPermission.launch(intent)
            else ProxyService.start(context)
        } else {
            ProxyService.start(context)
        }
    }

    var showLogs by remember { mutableStateOf(false) }
    var utilityPage by remember {
        mutableStateOf(UtilityPage.LIST)
    }
    // Telegram chat is one level below the dialogs list; its open
    // state lives in TelegramManager, so the single stack handler
    // here can step chat -> dialogs before anything else. (A
    // BackHandler inside TelegramScreen would be registered later
    // and would wrongly win over the logs overlay.)
    // Only the three back-stack booleans, combined+distinct: the
    // raw chat-id/viewer objects changing must not recompose root.
    val tgBackState by remember {
        combine(
            TelegramManager.openChatId,
            TelegramManager.profileOpen,
            TelegramManager.viewer,
        ) { chatId, profile, viewer ->
            Triple(chatId != null, profile, viewer != null)
        }.distinctUntilChanged()
    }.collectAsState(initial = Triple(false, false, false))
    val (tgChatOpen, tgProfileOpen, tgViewerOpen) = tgBackState
    val viewerOpen = tab == Tab.UTILITIES &&
        utilityPage == UtilityPage.TELEGRAM && tgViewerOpen
    // No READY requirement: a chat restored from cache (app
    // restart, or after Stop) is on screen before the client
    // reconnects, and back must still step chat -> dialogs
    // instead of skipping to the utilities list.
    val chatOpen = tab == Tab.UTILITIES &&
        utilityPage == UtilityPage.TELEGRAM && tgChatOpen
    val profileOpen = tab == Tab.UTILITIES &&
        utilityPage == UtilityPage.TELEGRAM && tgProfileOpen
    // System back steps exactly one level up, never skips and
    // never exits from a sub-page:
    // logs overlay -> close; media viewer -> chat/profile;
    // Telegram profile -> chat/dialogs;
    // Telegram chat -> dialogs; utility
    // sub-page -> utilities list; any other tab -> VPN home;
    // VPN home -> handler disabled, system exits.
    // (Cloudflare's internal pages sit between its home and the
    // utilities list; its own BackHandler, composed inside this
    // one, takes precedence while such a page is open.)
    BackHandler(
        enabled = showLogs || viewerOpen || profileOpen ||
            chatOpen || tab != Tab.VPN,
    ) {
        when {
            showLogs -> showLogs = false
            viewerOpen -> TelegramManager.closeViewer()
            profileOpen -> TelegramManager.closeProfile()
            chatOpen -> TelegramManager.closeChat()
            tab == Tab.UTILITIES &&
                utilityPage != UtilityPage.LIST ->
                utilityPage = UtilityPage.LIST
            else -> tab = Tab.VPN
        }
    }
    if (appLocked) {
        AppLockGate {
            AppLockSession.appUnlocked = true
            appLocked = false
        }
        return
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (tab == Tab.VPN) {
                // Icon-only connect/disconnect FAB; the action name
                // lives in the icon's contentDescription.
                FloatingActionButton(
                    onClick = { toggleConnection() },
                    shape = PillShape,
                    containerColor =
                        MaterialTheme.colorScheme.onSurface,
                    contentColor =
                        MaterialTheme.colorScheme.surface,
                ) {
                    Icon(
                        Icons.Outlined.PowerSettingsNew,
                        contentDescription =
                            if (running) t("Disconnect")
                            else t("Connect"),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        },
        topBar = {
            GNetTopBar(
                tab = tab,
                vpnMode = vpnMode,
                onOpenLogs = { showLogs = true },
            )
        },
        bottomBar = {
            Column {
            androidx.compose.material3.HorizontalDivider()
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.background,
                tonalElevation = 0.dp,
            ) {
                Tab.values().forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { vm.onTabSelected(item.label); tab = item },
                        icon = { Icon(item.icon, null) },
                        label = { Text(t(item.label)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onSurface,
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            unselectedIconColor = MaterialTheme.colorScheme.outline,
                            unselectedTextColor = MaterialTheme.colorScheme.outline,
                            indicatorColor = Color.Transparent,
                        ),
                    )
                }
            }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            // Directional fade+slide between tabs (slide direction
            // follows the bottom-nav order).
            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val forward = targetState.ordinal > initialState.ordinal
                    val direction = if (forward) 1 else -1
                    (fadeIn(tween(durationMillis = 260)) +
                        slideInHorizontally(tween(durationMillis = 260)) {
                            direction * it / 6
                        }) togetherWith
                        (fadeOut(tween(durationMillis = 200)) +
                            slideOutHorizontally(tween(durationMillis = 200)) {
                                -direction * it / 6
                            })
                },
                label = "tabTransition",
            ) { current ->
                // Only the active tab composes (plus the outgoing
                // one during the 260ms transition); each branch
                // collects settings itself so edits recompose the
                // tab, not the root Scaffold.
                when (current) {
                    Tab.VPN -> {
                        val settings by vm.settings.collectAsState()
                        VpnScreen(vm, settings, running) {
                            scriptCaSignal++
                            tab = Tab.SCRIPT
                        }
                    }
                    Tab.SCRIPT -> {
                        val settings by vm.settings.collectAsState()
                        val scripts by remember {
                            StatsStore.stats.map { it.scripts }
                                .distinctUntilChanged()
                        }.collectAsState(
                            initial = StatsStore.stats.value.scripts,
                        )
                        ScriptScreen(
                            vm, settings, scripts, scriptCaSignal,
                        )
                    }
                    Tab.UTILITIES -> UtilitiesScreen(
                        vm, utilityPage,
                    ) { utilityPage = it }
                    Tab.SETTINGS -> {
                        val settings by vm.settings.collectAsState()
                        SettingsScreen(vm, settings)
                    }
                    Tab.ABOUT -> {
                        val settings by vm.settings.collectAsState()
                        AboutScreen(settings)
                    }
                }
            }
        }
    }
    if (showLogs) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        t("Logs"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.IconButton(
                        onClick = { showLogs = false },
                    ) {
                        Icon(Icons.Outlined.Close, t("Close logs"))
                    }
                }
                Box(Modifier.weight(1f)) { LogsScreen(showHeader = false) }
            }
        }
    }
}


/** Mark + bold "Sitra  \u25CF  <Tab>" + mode chip + logs icon. */
@Composable
private fun GNetTopBar(
    tab: Tab,
    vpnMode: Boolean,
    onOpenLogs: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.background) {
      Column {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Sitra  \u25CF  " + t(tab.label),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            Surface(
                shape = PillShape,
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Crossfade(
                    targetState = vpnMode,
                    animationSpec = tween(durationMillis = 250),
                    label = "modeChip",
                ) { vpn ->
                    Text(
                        if (vpn) t("VPN mode") else t("Proxy mode"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(
                            horizontal = 12.dp, vertical = 6.dp,
                        ),
                    )
                }
            }
            Spacer(Modifier.size(4.dp))
            androidx.compose.material3.IconButton(onClick = onOpenLogs) {
                Icon(
                    Icons.Outlined.Article,
                    contentDescription = t("Open logs"),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        androidx.compose.material3.HorizontalDivider()
      }
    }
}


/**
 * One-time setup card on the VPN tab. Dismissing it persists
 * [GNetSettings.setupCardDismissed] (hot settings), so it never
 * shows again; there is deliberately no way back in the UI.
 */
@Composable
private fun SetupInfoCard(
    settings: GNetSettings,
    onDismiss: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    RelayCard {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Info, null,
                    Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    t("First-time setup"),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text(t("Dismiss")) }
            }
            Text(
                "Deploy Code.gs (and the Worker, unless you only " +
                    "use Apps Script direct), add the deployment, " +
                    "install the CA, pick an outbound, connect.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (expanded) {
                Text(
                    "1. Worker (skip for Apps Script direct only): " +
                        "deploy worker.js from github.com/Void-II/" +
                        "Sitra to Cloudflare, set AUTH_KEY and " +
                        "ADMIN_KEY secrets (long random values), " +
                        "bind a KV namespace as OUTBOUNDS_KV, and " +
                        "note the Worker URL.\n" +
                        "2. Apps Script: create a project at " +
                        "script.google.com, paste Code.gs from the " +
                        "repo, set the same AUTH_KEY and your " +
                        "WORKER_URL (leave WORKER_URL empty for " +
                        "script-direct only). Run authorizeSitra() " +
                        "once and approve the permissions, then " +
                        "Deploy > Web app: execute as Me, access " +
                        "Anyone. Copy the deployment ID. After any " +
                        "Code.gs edit, deploy a NEW VERSION or the " +
                        "change does not go live.\n" +
                        "3. Add deployment: Script tab > Setup > " +
                        "Deployments — paste the deployment ID and " +
                        "the AUTH_KEY, then Save.\n" +
                        "4. CA certificate: Script tab > Setup > CA " +
                        "Certificate — save it and install it in " +
                        "Android Settings (Security > CA " +
                        "certificate). Without it, HTTPS sites " +
                        "will fail.\n" +
                        "5. Outbound: pick one in the Outbound " +
                        "selector below. Apps Script direct (the " +
                        "default) exits from Google and needs no " +
                        "Worker; other outbounds exit via the " +
                        "Worker.\n" +
                        "6. Connect: tap the power button and allow " +
                        "the Android VPN consent.\n\n" +
                        "Quotas: Apps Script allows about " +
                        "${settings.quotaPerDay} relay items/day " +
                        "per Google account and Cloudflare about " +
                        "${settings.cfQuotaPerDay} Worker " +
                        "requests/day. Add more deployments (other " +
                        "accounts) to spread the load; usage is " +
                        "shown on the Script tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) t("Hide steps") else t("Show steps"))
            }
        }
    }
}

// ── VPN tab ──────────────────────────────────────────────────────────────

@Composable
private fun VpnScreen(
    vm: GNetViewModel,
    settings: GNetSettings,
    running: Boolean,
    onOpenCaSettings: () -> Unit,
) {
    val busy by vm.busy.collectAsState()
    val probeResults by vm.probeResults.collectAsState()
    val connectionPing by vm.connectionPing.collectAsState()
    val caInstalled by vm.caInstalled.collectAsState()
    // Live counters sampled at 4 Hz instead of collected: the
    // stores publish on every traffic chunk, and collecting them
    // recomposed this whole screen per chunk while connected.
    // [running] still arrives instantly from the root's distinct
    // flow, so connect/disconnect state never lags the sample.
    var sampledStats by remember {
        mutableStateOf(StatsStore.stats.value)
    }
    var lifetime by remember {
        mutableStateOf(TrafficTotalsStore.totals.value)
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            val curStats = StatsStore.stats.value
            if (curStats != sampledStats) sampledStats = curStats
            val curLifetime = TrafficTotalsStore.totals.value
            if (curLifetime != lifetime) lifetime = curLifetime
        }
    }
    val stats = sampledStats.copy(running = running)
    LaunchedEffect(Unit) { vm.refreshCaInstalled() }
    // Probe details (HTTP status, byte counts, failure reason) go to
    // Logs; the hero only shows a status dot/check/cross + ms chip.
    LaunchedEffect(probeResults) {
        probeResults
            .filter { it.target == "relay" || it.target == "error" }
            .forEach {
                LogStore.log(
                    "test-relay",
                    if (it.ok) "OK ${it.latencyMs}ms (${it.detail})"
                    else "FAIL (${it.detail})",
                )
            }
    }

    // Session timer + live speed, sampled once a second while running.
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var downRate by remember { mutableStateOf(0L) }
    var upRate by remember { mutableStateOf(0L) }
    LaunchedEffect(stats.running) {
        if (!stats.running) {
            downRate = 0L
            upRate = 0L
            return@LaunchedEffect
        }
        var prev = StatsStore.stats.value
        var prevAt = System.currentTimeMillis()
        while (true) {
            delay(1000)
            nowMs = System.currentTimeMillis()
            val cur = StatsStore.stats.value
            val dt = (nowMs - prevAt).coerceAtLeast(1)
            downRate = ((cur.bytesDown - prev.bytesDown).coerceAtLeast(0) *
                1000 / dt)
            upRate = ((cur.bytesUp - prev.bytesUp).coerceAtLeast(0) *
                1000 / dt)
            prev = cur
            prevAt = nowMs
        }
    }
    val sessionText = if (stats.running && stats.startedAtMs > 0) {
        val secs = ((nowMs - stats.startedAtMs) / 1000).coerceAtLeast(0)
        if (secs >= 3600) {
            "%d:%02d:%02d".format(secs / 3600, (secs % 3600) / 60, secs % 60)
        } else {
            "%02d:%02d".format(secs / 60, secs % 60)
        }
    } else {
        null
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!settings.setupCardDismissed) {
            SetupInfoCard(settings) {
                vm.update { it.copy(setupCardDismissed = true) }
            }
        }
        // Connection card: shield + status are the focal point;
        // via line, summary chips, session/speeds, relay ping and
        // lifetime totals stay quiet around them. Connect itself
        // is the Scaffold FAB (see GNetRoot).
        // Dot follows the connection test, like the shield: green
        // only once a ping has succeeded, red on failure, neutral
        // while testing or disconnected.
        val dotColor by animateColorAsState(
            targetValue = when (connectionPing.health) {
                ConnectionHealth.OK -> SuccessGreen
                ConnectionHealth.FAILED ->
                    MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.outline
            },
            animationSpec = tween(durationMillis = 300),
            label = "statusDot",
        )
        Surface(
            shape = CardShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                1.dp, MaterialTheme.colorScheme.outlineVariant,
            ),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HeroShield(stats.running, connectionPing.health)
                    Spacer(Modifier.size(16.dp))
                    Column(Modifier.weight(1f)) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(10.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(
                                if (stats.running) "Connected"
                                else "Not connected",
                                style = MaterialTheme.typography
                                    .headlineMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            when {
                                stats.running -> "via " +
                                    settings.outboundLabel(
                                        settings.selectedOutboundId,
                                    ) + if (stats.vpnActive) {
                                        ", VPN active"
                                    } else {
                                        ""
                                    }
                                settings.mode == Mode.DIRECT ->
                                    "Direct fronting · via " +
                                        settings.outboundLabel(
                                            settings
                                                .selectedOutboundId,
                                        )
                                settings.scriptIds.isNotEmpty() ->
                                    settings.scriptLabel(
                                        settings.scriptIds.first(), 0,
                                    ) + " · via " +
                                        settings.outboundLabel(
                                            settings
                                                .selectedOutboundId,
                                        )
                                else -> "No deployment yet · via " +
                                    settings.outboundLabel(
                                        settings.selectedOutboundId,
                                    )
                            },
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SmallChip(
                        if (settings.vpnMode) "VPN mode"
                        else "Proxy mode",
                    )
                    SmallChip(
                        if (settings.scriptIds.isEmpty()) {
                            "No deployment"
                        } else {
                            settings.scriptLabel(
                                settings.scriptIds.first(), 0,
                            )
                        },
                    )
                    SmallChip(
                        settings.selectedSni.ifBlank { "SNI rotate" },
                    )
                }
                Text(
                    "${sessionText ?: "00:00"}  ·  " +
                        "↓ ${formatBytes(downRate)}/s  ·  " +
                        "↑ ${formatBytes(upRate)}/s" +
                        if (stats.running) {
                            "  ·  ${stats.requests} req"
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = GeistMono,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 14.dp),
                )
                Spacer(Modifier.height(8.dp))
                // Relay ping: quiet label/value row,
                // action on the right. Detail goes to Logs.
                // While connected the value is the automatic
                // connection test / 30s auto-ping; disconnected it
                // falls back to the last manual Ping result.
                val relay = probeResults.firstOrNull {
                    it.target == "relay" || it.target == "error"
                }
                val pingFailed = if (stats.running) {
                    connectionPing.health == ConnectionHealth.FAILED
                } else {
                    relay != null && !relay.ok
                }
                val (pingLabel, pingColor) = when {
                    stats.running -> when (connectionPing.health) {
                        ConnectionHealth.OK ->
                            "${connectionPing.latencyMs} ms" to
                                MaterialTheme.colorScheme.onSurface
                        ConnectionHealth.FAILED -> "Failed" to
                            MaterialTheme.colorScheme.error
                        ConnectionHealth.TESTING -> "Testing…" to
                            MaterialTheme.colorScheme
                                .onSurfaceVariant
                        ConnectionHealth.IDLE -> "—" to
                            MaterialTheme.colorScheme
                                .onSurfaceVariant
                    }
                    relay == null -> "—" to
                        MaterialTheme.colorScheme.onSurfaceVariant
                    relay.ok -> "${relay.latencyMs} ms" to
                        MaterialTheme.colorScheme.onSurface
                    else -> "Failed" to
                        MaterialTheme.colorScheme.error
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Timeline, null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        "Relay ping",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        pingLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = GeistMono,
                        color = pingColor,
                        maxLines = 1,
                    )
                    Spacer(Modifier.size(4.dp))
                    TextButton(
                        onClick = { vm.testRelay() },
                        enabled = busy == null &&
                            !connectionPing.pinging,
                    ) {
                        if (busy != null || connectionPing.pinging) {
                            CircularProgressIndicator(
                                Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.size(6.dp))
                        }
                        Text(if (pingFailed) "Retry" else "Ping")
                    }
                }
                Spacer(Modifier.height(8.dp))
                androidx.compose.material3.HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(
                    Modifier.padding(top = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeroTotalCell(
                        Icons.Outlined.Download, "Downloaded total",
                        formatBytes(lifetime.down), Modifier.weight(1f),
                    )
                    HeroTotalCell(
                        Icons.Outlined.Upload, "Uploaded total",
                        formatBytes(lifetime.up), Modifier.weight(1f),
                    )
                    androidx.compose.material3.IconButton(
                        onClick = { TrafficTotalsStore.reset() },
                    ) {
                        Icon(
                            Icons.Outlined.Refresh,
                            contentDescription =
                                "Reset traffic totals",
                            tint = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = settings.mode == Mode.APPS_SCRIPT &&
                (settings.scriptIds.isEmpty() || settings.authKey.isBlank()),
            enter = fadeIn(tween(durationMillis = 250)) +
                expandVertically(tween(durationMillis = 250)),
            exit = fadeOut(tween(durationMillis = 180)) +
                shrinkVertically(tween(durationMillis = 180)),
        ) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                border = BorderStroke(
                    1.dp, MaterialTheme.colorScheme.error,
                ),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Add a deployment and auth key before connecting.",
                        Modifier.weight(1f).padding(vertical = 16.dp),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    InfoButton(
                        "Deployment required",
                        "Add your Apps Script deployment ID and auth " +
                            "key on the Script tab, under Setup, then " +
                            "Deployments, before connecting.",
                    )
                }
            }
        }

        // CA trust warning: without it Chrome rejects every MITM cert
        // and only plain HTTP works.
        AnimatedVisibility(
            visible = caInstalled == false,
            enter = fadeIn(tween(durationMillis = 250)) +
                expandVertically(tween(durationMillis = 250)),
            exit = fadeOut(tween(durationMillis = 180)) +
                shrinkVertically(tween(durationMillis = 180)),
        ) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                border = BorderStroke(1.dp, WarningContent),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "CA certificate not installed.",
                            Modifier.weight(1f),
                            color = MaterialTheme.colorScheme
                                .onErrorContainer,
                        )
                        InfoButton(
                            "CA certificate",
                            "Without the CA certificate, HTTPS will " +
                                "fail in Chrome and only HTTP works. " +
                                "Save the CA file and install it from " +
                                "system settings.",
                        )
                    }
                    Button(
                        onClick = onOpenCaSettings,
                        shape = PillShape,
                    ) { Text("Open CA settings") }
                }
            }
        }

        // Dual quota (Google + Cloudflare).
        DualQuotaCard(settings)

        Spacer(Modifier.height(88.dp))
    }
}

// ── Script tab ───────────────────────────────────────────────────────────

/**
 * Apps Script relay setup: Routing, Google IP scan, and the Setup
 * accordion (CA / Deployments / Outbounds), moved off the VPN tab.
 * [expandCaSignal] increments when the VPN tab's CA warning button
 * sends the user here; Setup -> CA Certificate opens expanded.
 */
@Composable
private fun ScriptScreen(
    vm: GNetViewModel,
    settings: GNetSettings,
    scripts: List<ScriptStatus>,
    expandCaSignal: Int,
) {
    val sniResults by vm.sniResults.collectAsState()
    // Accordion state (in-session).
    var routingExpanded by remember { mutableStateOf(false) }
    var setupExpanded by remember { mutableStateOf(false) }
    var caExpanded by remember { mutableStateOf(false) }
    var deploymentsExpanded by remember { mutableStateOf(false) }
    var outboundsExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(expandCaSignal) {
        if (expandCaSignal > 0) {
            setupExpanded = true
            caExpanded = true
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        // Routing accordion. Explanations live behind InfoButton
        // on the right side of the control they describe; menus show
        // a SelectedMark check instead of any "Selected" text.
        Accordion(
            title = "Routing",
            expanded = routingExpanded,
            onToggle = { routingExpanded = !routingExpanded },
        ) {
        // Relay mode chips.
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = settings.mode == Mode.APPS_SCRIPT,
                onClick = { vm.update { it.copy(mode = Mode.APPS_SCRIPT) } },
                label = {
                    Text(
                        "Apps Script relay", maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        if (settings.mode == Mode.APPS_SCRIPT) {
                            Icons.Outlined.Check
                        } else {
                            Icons.Outlined.Cloud
                        },
                        null, Modifier.size(18.dp),
                    )
                },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            )
            FilterChip(
                selected = settings.mode == Mode.DIRECT,
                onClick = { vm.update { it.copy(mode = Mode.DIRECT) } },
                label = {
                    Text(
                        "Direct fronting", maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = if (settings.mode == Mode.DIRECT) {
                    { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) }
                } else {
                    null
                },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            )
            InfoButton(
                "Relay mode",
                "Apps Script relay routes traffic through your " +
                    "deployment. Direct fronting connects directly " +
                    "using a front SNI.",
            )
        }

        // Routing selectors.
        var outboundMenu by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SelectorField(
                icon = Icons.Outlined.SwapHoriz,
                label = "Outbound",
                value = settings.outboundLabel(settings.selectedOutboundId),
                onClick = { outboundMenu = true },
            )
            DropdownMenu(
                expanded = outboundMenu,
                onDismissRequest = { outboundMenu = false },
            ) {
                // selectorOutbounds() pins the built-in Apps Script
                // direct route right after "direct".
                settings.selectorOutbounds().forEach { outbound ->
                    val selected =
                        outbound.id == settings.selectedOutboundId
                    DropdownMenuItem(
                        text = {
                            Text(
                                settings.outboundLabel(outbound.id),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            if (selected) SelectedMark()
                            else Spacer(Modifier.size(18.dp))
                        },
                        onClick = {
                            vm.update {
                                it.copy(selectedOutboundId = outbound.id)
                            }
                            outboundMenu = false
                        },
                    )
                }
            }
        }
        InfoButton(
            "Outbound",
            "Where relayed traffic exits. Apps Script direct skips " +
                "the Worker and exits from Google; other outbounds " +
                "exit via the Worker.",
        )
        }
        var accountMenu by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SelectorField(
                icon = Icons.Outlined.Person,
                label = "Account",
                value = if (settings.scriptIds.isEmpty()) "No account yet"
                else settings.scriptLabel(settings.scriptIds.first(), 0),
                onClick = { accountMenu = true },
            )
            DropdownMenu(
                expanded = accountMenu,
                onDismissRequest = { accountMenu = false },
            ) {
                if (settings.scriptIds.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text("Add one under Setup, then Deployments") },
                        onClick = { accountMenu = false },
                    )
                }
                settings.scriptIds.forEachIndexed { index, id ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                settings.scriptLabel(id, index),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            if (index == 0) SelectedMark()
                            else Spacer(Modifier.size(18.dp))
                        },
                        onClick = {
                            // Move the chosen account to the front; the
                            // round-robin pool order follows from there.
                            vm.update {
                                it.copy(
                                    scriptIds = listOf(id) +
                                        (it.scriptIds - id),
                                )
                            }
                            accountMenu = false
                        },
                    )
                }
            }
        }
        InfoButton(
            "Account",
            "The Apps Script deployment used first. Choosing one " +
                "moves it to the front of the rotation pool.",
        )
        }

        var sniMenu by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SelectorField(
                icon = Icons.Outlined.Timeline,
                label = "SNI",
                value = settings.selectedSni.ifBlank { "Rotate all (auto)" },
                onClick = { sniMenu = true },
            )
            DropdownMenu(
                expanded = sniMenu,
                onDismissRequest = { sniMenu = false },
            ) {
                DropdownMenuItem(
                    text = { Text("Rotate all (auto)", maxLines = 1) },
                    leadingIcon = {
                        if (settings.selectedSni.isBlank()) SelectedMark()
                        else Spacer(Modifier.size(18.dp))
                    },
                    onClick = {
                        vm.update { it.copy(selectedSni = "") }
                        sniMenu = false
                    },
                )
                settings.sniPool.forEach { domain ->
                    val result = sniResults[cleanSniDomain(domain)]
                    DropdownMenuItem(
                        text = {
                            Text(
                                domain +
                                    if (result?.ok == true) {
                                        "  ·  ${result.latencyMs} ms"
                                    } else "",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            if (settings.selectedSni == domain) {
                                SelectedMark()
                            } else {
                                Spacer(Modifier.size(18.dp))
                            }
                        },
                        onClick = {
                            vm.update { it.copy(selectedSni = domain) }
                            sniMenu = false
                        },
                    )
                }
            }
        }
        InfoButton(
            "SNI",
            "Domain presented in the TLS handshake to the Google " +
                "IP. Rotate all cycles the whole pool; pin one " +
                "domain if it tests fastest or most reliable.",
        )
        }

        }

        // Google IP scan, under Routing.
        GoogleIpScanCard(vm)

        // Setup accordion: CA / Deployments / Outbounds.
        Accordion(
            title = "Setup",
            expanded = setupExpanded,
            onToggle = { setupExpanded = !setupExpanded },
        ) {
            Accordion(
                title = "CA Certificate",
                expanded = caExpanded,
                onToggle = { caExpanded = !caExpanded },
            ) {
                CaSection(vm, settings)
            }
            Accordion(
                title = "Deployments",
                expanded = deploymentsExpanded,
                onToggle = {
                    deploymentsExpanded = !deploymentsExpanded
                },
            ) {
                ScriptsScreen(
                    vm, settings,
                    remember(scripts) { Stats(scripts = scripts) },
                    embedded = true,
                )
            }
            Accordion(
                title = "Outbounds",
                expanded = outboundsExpanded,
                onToggle = { outboundsExpanded = !outboundsExpanded },
            ) {
                OutboundsScreen(vm, settings, embedded = true)
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

/** Shield badge on the connection card. Color follows the
 *  connection test: green once a ping succeeds, red on failure,
 *  neutral (with a spinner ring) while the first test runs and
 *  when disconnected. Springs larger on connect; while healthy,
 *  two rings expand and fade out from it. The infinite transition
 *  only exists while healthy, so idle/disconnected costs no
 *  animation frames. */
@Composable
private fun HeroShield(running: Boolean, health: ConnectionHealth) {
    val badgeScale by animateFloatAsState(
        targetValue = if (running) 1.08f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow,
        ),
        label = "heroShieldScale",
    )
    val shieldColor by animateColorAsState(
        targetValue = when (health) {
            ConnectionHealth.OK -> SuccessGreen
            ConnectionHealth.FAILED -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = 300),
        label = "heroShieldColor",
    )
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        if (health == ConnectionHealth.OK) {
            val rings = rememberInfiniteTransition(label = "heroRings")
            val progress by rings.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1800),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "heroRingProgress",
            )
            listOf(progress, (progress + 0.5f) % 1f).forEach { phase ->
                Box(
                    Modifier.size(52.dp)
                        .scale(1f + phase * 0.42f)
                        .border(
                            width = 1.dp,
                            color = shieldColor.copy(
                                alpha = (1f - phase) * 0.35f,
                            ),
                            shape = CircleShape,
                        ),
                )
            }
        }
        if (health == ConnectionHealth.TESTING) {
            CircularProgressIndicator(
                Modifier.size(58.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                strokeWidth = 2.dp,
            )
        }
        Box(
            Modifier.size(52.dp)
                .scale(badgeScale)
                .clip(CircleShape)
                .background(
                    shieldColor.copy(
                        alpha = when (health) {
                            ConnectionHealth.OK,
                            ConnectionHealth.FAILED -> 0.10f
                            else -> 0.06f
                        },
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Shield,
                contentDescription = when (health) {
                    ConnectionHealth.OK -> "Connected"
                    ConnectionHealth.FAILED ->
                        "Connection test failed"
                    ConnectionHealth.TESTING -> "Testing connection"
                    ConnectionHealth.IDLE -> "Not connected"
                },
                modifier = Modifier.size(28.dp),
                tint = shieldColor,
            )
        }
    }
}

/** Lifetime uploaded/downloaded total (connection card footer). */
@Composable
private fun HeroTotalCell(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                icon, null, Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            value,
            style = MaterialTheme.typography.titleLarge,
            fontFamily = GeistMono,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}
