package com.gnet.app.ui

import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.Mode
import com.gnet.app.data.Stats
import com.gnet.app.data.StatsStore
import com.gnet.app.service.ProxyService

enum class Tab(val label: String) {
    HOME("Home"), OUTBOUNDS("Outbounds"), SCRIPTS("Scripts"),
    SETTINGS("Settings"), LOGS("Logs"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GNetRoot(vm: GNetViewModel) {
    var tab by remember { mutableStateOf(Tab.HOME) }
    val settings by vm.settings.collectAsState()
    val stats by StatsStore.stats.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CloudLogo(Modifier.size(28.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("G-net", fontWeight = FontWeight.Bold)
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == Tab.HOME,
                    onClick = { tab = Tab.HOME },
                    icon = { Icon(Icons.Filled.Home, null) },
                    label = { Text("Home") },
                )
                NavigationBarItem(
                    selected = tab == Tab.OUTBOUNDS,
                    onClick = { tab = Tab.OUTBOUNDS },
                    icon = { Icon(Icons.Filled.SwapHoriz, null) },
                    label = { Text("Outbounds") },
                )
                NavigationBarItem(
                    selected = tab == Tab.SCRIPTS,
                    onClick = { tab = Tab.SCRIPTS },
                    icon = { Icon(Icons.Filled.Description, null) },
                    label = { Text("Scripts") },
                )
                NavigationBarItem(
                    selected = tab == Tab.SETTINGS,
                    onClick = { tab = Tab.SETTINGS },
                    icon = { Icon(Icons.Filled.Settings, null) },
                    label = { Text("Settings") },
                )
                NavigationBarItem(
                    selected = tab == Tab.LOGS,
                    onClick = { tab = Tab.LOGS },
                    icon = { Icon(Icons.Filled.List, null) },
                    label = { Text("Logs") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                Tab.HOME -> HomeScreen(vm, settings, stats)
                Tab.OUTBOUNDS -> OutboundsScreen(vm, settings)
                Tab.SCRIPTS -> ScriptsScreen(vm, settings, stats)
                Tab.SETTINGS -> SettingsScreen(vm, settings)
                Tab.LOGS -> LogsScreen()
            }
        }
    }
}

/** Orange cloud + G arc, drawn to match the launcher icon / logo.svg. */
@Composable
fun CloudLogo(modifier: Modifier = Modifier) {
    val orange = GNetOrange
    val dark = MaterialTheme.colorScheme.background
    Canvas(modifier) {
        val w = size.width; val h = size.height
        // Cloud: three overlapping circles + base bar.
        drawCircle(orange, radius = w * 0.26f, center = Offset(w * 0.36f, h * 0.62f))
        drawCircle(orange, radius = w * 0.32f, center = Offset(w * 0.58f, h * 0.46f))
        drawCircle(orange, radius = w * 0.24f, center = Offset(w * 0.76f, h * 0.64f))
        drawRect(
            orange,
            topLeft = Offset(w * 0.14f, h * 0.60f),
            size = androidx.compose.ui.geometry.Size(w * 0.82f, h * 0.28f),
        )
        // G arc.
        drawArc(
            color = dark,
            startAngle = -50f, sweepAngle = 300f, useCenter = false,
            topLeft = Offset(w * 0.36f, h * 0.40f),
            size = androidx.compose.ui.geometry.Size(w * 0.36f, h * 0.36f),
            style = Stroke(width = w * 0.09f, cap = StrokeCap.Round),
        )
        drawLine(
            dark,
            start = Offset(w * 0.54f, h * 0.58f),
            end = Offset(w * 0.72f, h * 0.58f),
            strokeWidth = w * 0.09f, cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun HomeScreen(vm: GNetViewModel, settings: GNetSettings, stats: Stats) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsState()
    val probeResults by vm.probeResults.collectAsState()

    val vpnPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            ProxyService.start(context)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))

        // Big connect button.
        Button(
            onClick = {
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
            shape = CircleShape,
            modifier = Modifier.size(148.dp),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                containerColor = if (stats.running) MaterialTheme.colorScheme.tertiary
                else GNetOrange,
            ),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Filled.PowerSettingsNew, null,
                    Modifier.size(44.dp), tint = Color.White,
                )
                Text(
                    if (stats.running) "Connected" else "Connect",
                    color = Color.White, fontWeight = FontWeight.Bold,
                )
            }
        }

        Text(
            when {
                stats.running && stats.vpnActive -> "VPN active · all apps routed"
                stats.running -> "Proxy only · HTTP ${settings.httpPort} / SOCKS5 ${settings.socksPort}"
                else -> "Disconnected"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        stats.lastError?.let {
            Text(
                it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        // Mode selector.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = settings.mode == Mode.APPS_SCRIPT,
                onClick = { vm.update { it.copy(mode = Mode.APPS_SCRIPT) } },
                label = { Text("Apps Script relay") },
                leadingIcon = { Icon(Icons.Filled.Cloud, null, Modifier.size(18.dp)) },
            )
            FilterChip(
                selected = settings.mode == Mode.DIRECT,
                onClick = { vm.update { it.copy(mode = Mode.DIRECT) } },
                label = { Text("Direct fronting") },
            )
        }

        // Outbound selector.
        var outboundMenu by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { outboundMenu = true }) {
                Icon(Icons.Filled.SwapHoriz, null, Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                val current = settings.outbounds
                    .firstOrNull { it.id == settings.selectedOutboundId }
                Text("Current outbound: ${current?.label ?: settings.selectedOutboundId}")
            }
            DropdownMenu(
                expanded = outboundMenu,
                onDismissRequest = { outboundMenu = false },
            ) {
                settings.outbounds.forEach { outbound ->
                    DropdownMenuItem(
                        text = { Text("${outbound.label}  (${outbound.id})") },
                        onClick = {
                            vm.update { it.copy(selectedOutboundId = outbound.id) }
                            outboundMenu = false
                        },
                    )
                }
            }
        }

        if (settings.mode == Mode.APPS_SCRIPT &&
            (settings.scriptIds.isEmpty() || settings.authKey.isBlank())
        ) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Add your Apps Script deployment ID and auth key in the " +
                        "Scripts tab before connecting.",
                    Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        // Stats cards.
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatCard("Requests", stats.requests.toString(), Modifier.weight(1f))
            StatCard("Errors", stats.errors.toString(), Modifier.weight(1f))
            StatCard(
                "Cache",
                "${stats.cacheHits}/${stats.cacheHits + stats.cacheMisses}",
                Modifier.weight(1f),
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatCard("Uploaded", formatBytes(stats.bytesUp), Modifier.weight(1f))
            StatCard("Downloaded", formatBytes(stats.bytesDown), Modifier.weight(1f))
        }

        OutlinedButton(
            onClick = { vm.testRelay() },
            enabled = busy == null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy != null) {
                CircularProgressIndicator(Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
            }
            Text(busy ?: "Test connection")
        }

        probeResults.forEach { result ->
            Text(
                "${if (result.ok) "✓" else "✗"} ${result.target} — " +
                    "${result.latencyMs} ms · ${result.detail}",
                style = MaterialTheme.typography.bodySmall,
                color = if (result.ok) MaterialTheme.colorScheme.tertiary
                else MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(
                value, style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                label, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}
