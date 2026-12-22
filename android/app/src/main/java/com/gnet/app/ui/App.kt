package com.gnet.app.ui

import android.app.Activity
import android.net.Uri
import android.net.VpnService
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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.gnet.app.data.Mode
import com.gnet.app.data.SCRIPT_DIRECT_ID
import com.gnet.app.data.Stats
import com.gnet.app.data.StatsStore
import com.gnet.app.service.ProxyService
import kotlinx.coroutines.delay

enum class Tab(val label: String, val icon: ImageVector) {
    VPN("VPN", Icons.Outlined.Shield),
    DOWNLOADER("Downloader", Icons.Outlined.Download),
    TELEGRAM("Telegram", Icons.Outlined.Send),
    SETTINGS("Settings", Icons.Outlined.Settings),
    ABOUT("About", Icons.Outlined.Info),
}

@Composable
fun GNetRoot(vm: GNetViewModel) {
    var tab by remember { mutableStateOf(Tab.VPN) }
    val settings by vm.settings.collectAsState()
    val stats by StatsStore.stats.collectAsState()
    val context = LocalContext.current

    val autoVpnPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            ProxyService.start(context)
        }
    }
    // Auto-connect once per app start (settings load asynchronously, so
    // key on autoConnect flipping true; the flag prevents loops).
    var autoConnectTried by remember { mutableStateOf(false) }
    LaunchedEffect(settings.autoConnect, stats.running) {
        if (settings.autoConnect && !autoConnectTried && !stats.running) {
            autoConnectTried = true
            if (settings.vpnMode) {
                val intent = VpnService.prepare(context)
                if (intent != null) autoVpnPermission.launch(intent)
                else ProxyService.start(context)
            } else {
                ProxyService.start(context)
            }
        }
    }

    var showLogs by remember { mutableStateOf(false) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            GNetTopBar(
                vpnMode = settings.vpnMode,
                onOpenLogs = { showLogs = true },
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 0.dp,
            ) {
                Tab.values().forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { tab = item },
                        icon = { Icon(item.icon, null) },
                        label = { Text(item.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onSurface,
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    )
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
                when (current) {
                    Tab.VPN -> VpnScreen(vm, settings, stats) {
                        tab = Tab.SETTINGS
                    }
                    Tab.DOWNLOADER -> DownloaderScreen()
                    Tab.TELEGRAM -> TelegramScreen()
                    Tab.SETTINGS -> SettingsScreen(vm, settings)
                    Tab.ABOUT -> AboutScreen(settings)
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
                        "Logs",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.IconButton(
                        onClick = { showLogs = false },
                    ) {
                        Icon(Icons.Outlined.Close, "Close logs")
                    }
                }
                Box(Modifier.weight(1f)) { LogsScreen(showHeader = false) }
            }
        }
    }
}

/** Logo + "G-net" + mode chip + logs icon, shown on every tab. */
@Composable
private fun GNetTopBar(vpnMode: Boolean, onOpenLogs: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GNetLogo(Modifier.size(36.dp))
            Spacer(Modifier.size(10.dp))
            Text(
                "G-net",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            Surface(
                shape = PillShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Crossfade(
                    targetState = vpnMode,
                    animationSpec = tween(durationMillis = 250),
                    label = "modeChip",
                ) { vpn ->
                    Text(
                        if (vpn) "VPN mode" else "Proxy mode",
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
                    contentDescription = "Open logs",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ── VPN tab ──────────────────────────────────────────────────────────────

@Composable
private fun VpnScreen(
    vm: GNetViewModel,
    settings: GNetSettings,
    stats: Stats,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val busy by vm.busy.collectAsState()
    val probeResults by vm.probeResults.collectAsState()
    val sniResults by vm.sniResults.collectAsState()
    val sniTesting by vm.sniTesting.collectAsState()
    val caInstalled by vm.caInstalled.collectAsState()
    var showSniTest by remember { mutableStateOf(false) }
    // Accordion state (in-session).
    var routingExpanded by remember { mutableStateOf(false) }
    var setupExpanded by remember { mutableStateOf(false) }
    var caExpanded by remember { mutableStateOf(false) }
    var deploymentsExpanded by remember { mutableStateOf(false) }
    var outboundsExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshCaInstalled() }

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

    val vpnPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            ProxyService.start(context)
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(vm.exportConfig().toByteArray())
                }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use {
                    vm.importConfig(it.readBytes().decodeToString())
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader("VPN", "Manage and test your connection.")

        // Navy hero card.
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.linearGradient(
                        heroGradient(MaterialTheme.colorScheme.primary),
                    ),
                ),
        ) {
            // Decorative concentric rings, top-right.
            Canvas(Modifier.fillMaxWidth().height(210.dp)) {
                val center = Offset(size.width - 52.dp.toPx(), 52.dp.toPx())
                listOf(44.dp, 72.dp, 100.dp).forEach { radius ->
                    drawCircle(
                        color = Color.White.copy(alpha = 0.14f),
                        radius = radius.toPx(),
                        center = center,
                        style = Stroke(width = 1.2.dp.toPx()),
                    )
                }
            }
            Column(Modifier.padding(20.dp)) {
                val relayLatencyTop = probeResults
                    .firstOrNull { it.target == "relay" && it.ok }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Spacer(Modifier.weight(1f))
                    if (relayLatencyTop != null) {
                        Surface(
                            shape = PillShape,
                            color = Color.Black.copy(alpha = 0.35f),
                        ) {
                            Row(
                                Modifier.padding(
                                    horizontal = 10.dp, vertical = 4.dp,
                                ),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier.size(8.dp)
                                        .clip(CircleShape)
                                        .background(SuccessOnHero),
                                )
                                Text(
                                    "${relayLatencyTop.latencyMs} ms",
                                    color = Color.White,
                                    style = MaterialTheme.typography
                                        .labelMedium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Crossfade(
                    targetState = stats.running,
                    animationSpec = tween(durationMillis = 300),
                    label = "heroStatus",
                ) { running ->
                    Text(
                        if (running) "Connected" else "Not connected",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Crossfade(
                    targetState = when {
                        stats.running ->
                            "via " + settings.outboundLabel(
                                settings.selectedOutboundId,
                            ) + if (stats.vpnActive) {
                                " · VPN active"
                            } else {
                                " · proxy HTTP ${settings.httpPort} / " +
                                    "SOCKS5 ${settings.socksPort}"
                            }
                        settings.vpnMode ->
                            "Connect to start your VPN session."
                        else -> "Connect to start the local proxy."
                    },
                    animationSpec = tween(durationMillis = 300),
                    label = "heroSubtitle",
                ) { subtitle ->
                    Text(
                        subtitle,
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val relayLatency = probeResults
                    .firstOrNull { it.target == "relay" && it.ok }
                AnimatedVisibility(
                    visible = sessionText != null || relayLatency != null,
                    enter = fadeIn(tween(durationMillis = 250)) +
                        expandVertically(tween(durationMillis = 250)),
                    exit = fadeOut(tween(durationMillis = 180)) +
                        shrinkVertically(tween(durationMillis = 180)),
                ) {
                    Column {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (sessionText != null) {
                            Surface(
                                shape = PillShape,
                                color = Color.White.copy(alpha = 0.16f),
                            ) {
                                Text(
                                    "$sessionText · Down " +
                                        "${formatBytes(downRate)}/s · Up " +
                                        "${formatBytes(upRate)}/s",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    modifier = Modifier.padding(
                                        horizontal = 10.dp, vertical = 4.dp,
                                    ),
                                )
                            }
                        }
                        if (relayLatency != null) {
                            Surface(
                                shape = PillShape,
                                color = Color.White.copy(alpha = 0.16f),
                            ) {
                                Text(
                                    "Relay ${relayLatency.latencyMs} ms",
                                    color = HeroButtonContainer,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    modifier = Modifier.padding(
                                        horizontal = 10.dp, vertical = 4.dp,
                                    ),
                                )
                            }
                        }
                    }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val (connectSource, connectScale) = rememberPressScale()
                    Button(
                        interactionSource = connectSource,
                        onClick = {
                            haptics.performHapticFeedback(
                                HapticFeedbackType.LongPress,
                            )
                            if (stats.running) {
                                ProxyService.stop(context)
                            } else if (settings.vpnMode) {
                                val intent = VpnService.prepare(context)
                                if (intent != null) vpnPermission.launch(intent)
                                else ProxyService.start(context)
                            } else {
                                ProxyService.start(context)
                            }
                        },
                        shape = PillShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HeroButtonContainer,
                            contentColor = HeroButtonContent,
                        ),
                        modifier = Modifier.weight(1f).height(48.dp).then(connectScale),
                    ) {
                        Icon(
                            Icons.Outlined.PowerSettingsNew, null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            if (stats.running) "Disconnect" else "Connect",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    val (testSource, testScale) = rememberPressScale()
                    OutlinedButton(
                        interactionSource = testSource,
                        onClick = { vm.testRelay() },
                        enabled = busy == null,
                        shape = PillShape,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.weight(1f).height(48.dp)
                            .then(testScale),
                    ) {
                        if (busy != null) {
                            CircularProgressIndicator(
                                Modifier.size(16.dp), color = Color.White,
                            )
                        } else {
                            Icon(
                                Icons.Outlined.Timeline, null,
                                Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.size(8.dp))
                        Text("Ping", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = stats.lastError != null,
            enter = fadeIn(tween(durationMillis = 250)) +
                expandVertically(tween(durationMillis = 250)),
            exit = fadeOut(tween(durationMillis = 180)) +
                shrinkVertically(tween(durationMillis = 180)),
        ) {
            Text(
                stats.lastError ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        AnimatedVisibility(
            visible = busy != null,
            enter = fadeIn(tween(durationMillis = 250)) +
                expandVertically(tween(durationMillis = 250)),
            exit = fadeOut(tween(durationMillis = 180)) +
                shrinkVertically(tween(durationMillis = 180)),
        ) {
            Text(
                busy ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Add your Apps Script deployment ID and auth key under " +
                        "Setup, then Deployments, before connecting.",
                    Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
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
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
                shape = CardShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "CA certificate not installed — HTTPS will fail " +
                            "in Chrome (only HTTP works). Save the CA file " +
                            "and install it from system settings.",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Button(
                        onClick = {
                            setupExpanded = true
                            caExpanded = true
                        },
                        shape = PillShape,
                    ) { Text("Open CA settings") }
                }
            }
        }

        // Dual quota (Google + Cloudflare).
        DualQuotaCard(settings)

        // Routing accordion.
        Accordion(
            title = "Routing",
            expanded = routingExpanded,
            onToggle = { routingExpanded = !routingExpanded },
        ) {
        // Relay mode chips.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = settings.mode == Mode.APPS_SCRIPT,
                onClick = { vm.update { it.copy(mode = Mode.APPS_SCRIPT) } },
                label = { Text("Apps Script relay", maxLines = 1) },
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
            )
            FilterChip(
                selected = settings.mode == Mode.DIRECT,
                onClick = { vm.update { it.copy(mode = Mode.DIRECT) } },
                label = { Text("Direct fronting", maxLines = 1) },
                leadingIcon = if (settings.mode == Mode.DIRECT) {
                    { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) }
                } else {
                    null
                },
                shape = PillShape,
            )
        }

        // Routing selectors.
        var outboundMenu by remember { mutableStateOf(false) }
        Box {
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
                            Column {
                                Text(
                                    settings.outboundLabel(outbound.id),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (outbound.id == SCRIPT_DIRECT_ID) {
                                        "No Worker · Google egress"
                                    } else {
                                        outbound.id
                                    },
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Check,
                                contentDescription = if (selected) {
                                    "Selected"
                                } else {
                                    null
                                },
                                modifier = Modifier.size(18.dp)
                                    .alpha(if (selected) 1f else 0f),
                                tint = MaterialTheme.colorScheme.primary,
                            )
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
        var accountMenu by remember { mutableStateOf(false) }
        Box {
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
                                settings.scriptLabel(id, index) + "  ·  " +
                                    if (id.length > 18) {
                                        id.take(10) + "…" + id.takeLast(6)
                                    } else id,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Check,
                                contentDescription = if (index == 0) {
                                    "Selected"
                                } else {
                                    null
                                },
                                modifier = Modifier.size(18.dp)
                                    .alpha(if (index == 0) 1f else 0f),
                                tint = MaterialTheme.colorScheme.primary,
                            )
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

        var sniMenu by remember { mutableStateOf(false) }
        Box {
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
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription =
                                if (settings.selectedSni.isBlank()) {
                                    "Selected"
                                } else {
                                    null
                                },
                            modifier = Modifier.size(18.dp).alpha(
                                if (settings.selectedSni.isBlank()) 1f else 0f,
                            ),
                            tint = MaterialTheme.colorScheme.primary,
                        )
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
                                    if (result != null) {
                                        if (result.ok) {
                                            "  ·  ${result.latencyMs} ms"
                                        } else "  ·  failed"
                                    } else "",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Check,
                                contentDescription =
                                    if (settings.selectedSni == domain) {
                                        "Selected"
                                    } else {
                                        null
                                    },
                                modifier = Modifier.size(18.dp).alpha(
                                    if (settings.selectedSni == domain) {
                                        1f
                                    } else {
                                        0f
                                    },
                                ),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                        onClick = {
                            vm.update { it.copy(selectedSni = domain) }
                            sniMenu = false
                        },
                    )
                }
            }
        }

        }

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
                ScriptsScreen(vm, settings, stats, embedded = true)
            }
            Accordion(
                title = "Outbounds",
                expanded = outboundsExpanded,
                onToggle = { outboundsExpanded = !outboundsExpanded },
            ) {
                OutboundsScreen(vm, settings, embedded = true)
            }
        }

        // SNI test + config upload/download.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val (sniSource, sniScale) = rememberPressScale()
            FilledTonalButton(
                interactionSource = sniSource,
                onClick = { showSniTest = true },
                shape = PillShape,
                modifier = Modifier.weight(1f).height(48.dp)
                    .then(sniScale),
            ) {
                Text("SNI test", fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = {
                    importLauncher.launch(
                        arrayOf("application/json", "*/*"),
                    )
                },
                shape = PillShape,
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Icon(Icons.Outlined.Upload, null, Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Upload", fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = { exportLauncher.launch("gnet-config.json") },
                shape = PillShape,
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Download", fontWeight = FontWeight.SemiBold)
            }
        }

        // Stats.
        SectionLabel("Session")
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth()) {
                    StatCell("Requests", stats.requests.toString(), Modifier.weight(1f))
                    StatCell("Errors", stats.errors.toString(), Modifier.weight(1f))
                    StatCell(
                        "Cache",
                        "${stats.cacheHits}/${stats.cacheHits + stats.cacheMisses}",
                        Modifier.weight(1f),
                    )
                }
                Row(Modifier.fillMaxWidth()) {
                    StatCell("Uploaded", formatBytes(stats.bytesUp), Modifier.weight(1f))
                    StatCell("Downloaded", formatBytes(stats.bytesDown), Modifier.weight(1f))
                    Spacer(Modifier.weight(1f))
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    if (showSniTest) {
        val fastest = sniResults.values.filter { it.ok }
            .minByOrNull { it.latencyMs }
        AlertDialog(
            onDismissRequest = { showSniTest = false },
            title = { Text("SNI test") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "TLS handshake to ${settings.googleIp} per domain. " +
                            "Tap a domain to pin it as the SNI.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    settings.sniPool.forEachIndexed { index, domain ->
                        val result = sniResults[cleanSniDomain(domain)]
                        AnimatedAppear(
                            delayMillis = (index * 25).coerceAtMost(200),
                        ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    vm.update {
                                        it.copy(selectedSni = domain)
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (settings.selectedSni == domain) {
                                Icon(
                                    Icons.Outlined.Check, "Selected SNI",
                                    Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    domain,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (result != null) {
                                    Text(
                                        result.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (fastest != null &&
                                result?.target == fastest.target
                            ) {
                                SmallChip("Fastest")
                            }
                            if (result != null) {
                                LatencyChip(result.ok, result.latencyMs)
                            } else if (sniTesting) {
                                CircularProgressIndicator(
                                    Modifier.size(16.dp),
                                )
                            }
                        }
                        }
                    }
                    Button(
                        onClick = { vm.testSniList(settings.sniPool) },
                        enabled = !sniTesting,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        if (sniTesting) {
                            CircularProgressIndicator(
                                Modifier.size(16.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.size(8.dp))
                        }
                        Text(
                            if (sniTesting) "Testing…" else "Test all",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSniTest = false }) {
                    Text("Close")
                }
            },
        )
    }
}

/** Shield badge on the navy hero. Springs larger on connect; while
 *  connected, two rings expand and fade out from it. The infinite
 *  transition only exists while running, so idle/disconnected costs
 *  no animation frames. */
@Composable
private fun HeroShield(running: Boolean) {
    val badgeScale by animateFloatAsState(
        targetValue = if (running) 1.08f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow,
        ),
        label = "heroShieldScale",
    )
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        if (running) {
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
                            color = Color.White.copy(
                                alpha = (1f - phase) * 0.35f,
                            ),
                            shape = CircleShape,
                        ),
                )
            }
        }
        Box(
            Modifier.size(52.dp)
                .scale(badgeScale)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Shield,
                contentDescription = if (running) {
                    "Connected"
                } else {
                    "Not connected"
                },
                modifier = Modifier.size(28.dp),
                tint = HeroButtonContainer,
            )
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            value, style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}
