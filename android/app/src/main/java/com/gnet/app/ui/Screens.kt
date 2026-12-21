package com.gnet.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.security.KeyChain
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.gnet.app.data.DomainRule
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.Outbound
import com.gnet.app.data.Stats
import java.net.Inet4Address
import java.net.NetworkInterface

// ── Shared bits ──────────────────────────────────────────────────────────

@Composable
fun SectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

@Composable
fun EmptyState(text: String) {
    Card(Modifier.fillMaxWidth()) {
        Text(
            text, Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun SwitchRow(
    title: String, subtitle: String, checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// ── Scripts ──────────────────────────────────────────────────────────────

@Composable
fun ScriptsScreen(vm: GNetViewModel, settings: GNetSettings, stats: Stats) {
    var newId by remember { mutableStateOf("") }
    var authKey by remember(settings.authKey) { mutableStateOf(settings.authKey) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionTitle("Apps Script deployments")
        Text(
            "One deployment per Google account. Multiple IDs round-robin " +
                "and multiply your daily quota.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (settings.scriptIds.isEmpty()) {
            EmptyState("No deployment IDs yet — deploy Code.gs, then paste the ID here.")
        }
        settings.scriptIds.forEach { id ->
            val status = stats.scripts.firstOrNull { it.id == id }
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (id.length > 22) id.take(12) + "…" + id.takeLast(8) else id,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            when {
                                status == null -> "not used yet"
                                status.blacklisted -> "blacklisted (quota/429) — cooling down"
                                else -> "${status.requests} requests · ${status.errors} errors"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (status?.blacklisted == true)
                                MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = {
                        vm.update { it.copy(scriptIds = it.scriptIds - id) }
                    }) { Icon(Icons.Filled.Delete, "Remove") }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                newId, { newId = it },
                label = { Text("Deployment ID") },
                singleLine = true, modifier = Modifier.weight(1f),
            )
            Button(
                enabled = newId.isNotBlank(),
                onClick = {
                    vm.update { it.copy(scriptIds = it.scriptIds + newId.trim()) }
                    newId = ""
                },
            ) { Text("Add") }
        }

        SectionTitle("Auth key")
        OutlinedTextField(
            authKey, { authKey = it },
            label = { Text("Shared secret (same in Code.gs + worker.js)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { vm.update { it.copy(authKey = authKey.trim()) } },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save auth key") }

        SwitchRow(
            "Parallel relay",
            "Fan each request out to all scripts, first answer wins (uses more quota)",
            settings.parallelRelay,
        ) { v -> vm.update { it.copy(parallelRelay = v) } }
    }
}

// ── Settings ─────────────────────────────────────────────────────────────

@Composable
fun SettingsScreen(vm: GNetViewModel, settings: GNetSettings) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsState()
    val probeResults by vm.probeResults.collectAsState()
    val fingerprint by vm.caFingerprint.collectAsState()
    val clipboard = LocalClipboardManager.current

    var googleIp by remember(settings.googleIp) { mutableStateOf(settings.googleIp) }
    var sniText by remember(settings.sniPool) {
        mutableStateOf(settings.sniPool.joinToString("\n"))
    }
    var upstream by remember(settings.upstreamSocks) {
        mutableStateOf(settings.upstreamSocks)
    }
    var confirmRegen by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }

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
    val caExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-x509-ca-cert"),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(vm.caManager.caCertPem().toByteArray())
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionTitle("Connection")
        SwitchRow(
            "VPN mode (TUN)",
            "Route all apps through G-net. Off = local proxy only " +
                "(HTTP ${settings.httpPort} / SOCKS5 ${settings.socksPort})",
            settings.vpnMode,
        ) { v -> vm.update { it.copy(vpnMode = v) } }
        SwitchRow(
            "Hotspot sharing",
            "Listen on 0.0.0.0 so hotspot/LAN devices can use the proxy",
            settings.listenAll,
        ) { v -> vm.update { it.copy(listenAll = v) } }
        if (settings.listenAll) {
            val lanIp = remember { localLanIp() }
            Card(Modifier.fillMaxWidth()) {
                Text(
                    "On the other device set HTTP proxy ${lanIp ?: "<this phone IP>"}:" +
                        "${settings.httpPort} or SOCKS5 ${lanIp ?: "<this phone IP>"}:" +
                        "${settings.socksPort}. Restart G-net after toggling.",
                    Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        SwitchRow(
            "Response cache",
            "Cache GET responses (LRU, up to 50 MB) to save quota",
            settings.cacheEnabled,
        ) { v -> vm.update { it.copy(cacheEnabled = v) } }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            var httpPort by remember(settings.httpPort) {
                mutableStateOf(settings.httpPort.toString())
            }
            var socksPort by remember(settings.socksPort) {
                mutableStateOf(settings.socksPort.toString())
            }
            OutlinedTextField(
                httpPort, { httpPort = it.filter(Char::isDigit) },
                label = { Text("HTTP port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                socksPort, { socksPort = it.filter(Char::isDigit) },
                label = { Text("SOCKS5 port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Button(onClick = {
                vm.update {
                    it.copy(
                        httpPort = httpPort.toIntOrNull() ?: it.httpPort,
                        socksPort = socksPort.toIntOrNull() ?: it.socksPort,
                    )
                }
            }) { Text("Save") }
        }
        Text(
            "Port changes apply on next connect.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionTitle("Upstream SOCKS5 (raw TCP)")
        OutlinedTextField(
            upstream, { upstream = it },
            label = { Text("host:port — e.g. local Xray 127.0.0.1:10808") },
            supportingText = { Text("Telegram / non-HTTP traffic chains here. Empty = direct.") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = { vm.update { it.copy(upstreamSocks = upstream.trim()) } },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save upstream") }

        SectionTitle("Google frontend")
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                googleIp, { googleIp = it },
                label = { Text("Google IP") }, singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { vm.update { it.copy(googleIp = googleIp.trim()) } }) {
                Text("Save")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { vm.scanGoogleIps() }, enabled = busy == null,
                modifier = Modifier.weight(1f),
            ) { Text("Scan IPs") }
            OutlinedButton(
                onClick = { vm.testSniPool() }, enabled = busy == null,
                modifier = Modifier.weight(1f),
            ) { Text("Test SNI pool") }
        }
        if (busy != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp)); Text(busy!!)
            }
        }
        probeResults.take(10).forEach { r ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${if (r.ok) "✓" else "✗"} ${r.target} · ${r.latencyMs} ms · ${r.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (r.ok) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                if (r.ok && r.target.matches(Regex("""\d+\.\d+\.\d+\.\d+"""))) {
                    TextButton(onClick = {
                        googleIp = r.target
                        vm.update { it.copy(googleIp = r.target) }
                    }) { Text("Use") }
                }
            }
        }

        SectionTitle("SNI pool")
        OutlinedTextField(
            sniText, { sniText = it },
            label = { Text("One SNI per line (rotated per connection)") },
            modifier = Modifier.fillMaxWidth(), minLines = 3,
        )
        OutlinedButton(
            onClick = {
                vm.update {
                    it.copy(
                        sniPool = sniText.lines().map(String::trim)
                            .filter(String::isNotEmpty)
                            .ifEmpty { GNetSettings.DEFAULT_SNI_POOL },
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save SNI pool") }

        SectionTitle("Outbound management (Cloudflare KV)")
        SwitchRow(
            "Manage via Apps Script",
            "Preferred: admin ops ride the relay envelope (workers.dev " +
                "may be filtered). Off = direct HTTPS to the Worker URL.",
            settings.manageViaScript,
        ) { v -> vm.update { it.copy(manageViaScript = v) } }
        var workerUrl by remember(settings.workerUrl) {
            mutableStateOf(settings.workerUrl)
        }
        var adminKey by remember(settings.adminKey) {
            mutableStateOf(settings.adminKey)
        }
        OutlinedTextField(
            workerUrl, { workerUrl = it },
            label = { Text("Worker URL (direct path)") },
            placeholder = { Text("https://gnet.example.workers.dev") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            adminKey, { adminKey = it },
            label = { Text("Admin key") },
            supportingText = {
                Text("Separate from the relay auth key. Stored encrypted on-device.")
            },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                vm.update {
                    it.copy(
                        workerUrl = workerUrl.trim(),
                        adminKey = adminKey.trim(),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save management settings") }

        SectionTitle("Certificate authority")
        Text(
            "Your personal CA was generated randomly on this device and " +
                "never leaves it. Install it as a trusted root so browsers " +
                "accept G-net's per-site certificates. Never install a CA " +
                "from anyone else.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        fingerprint?.let {
            Text(
                "SHA-256: $it",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    runCatching {
                        val intent = KeyChain.createInstallIntent()
                        intent.putExtra(KeyChain.EXTRA_CERTIFICATE, vm.caManager.ensureCa().encoded)
                        intent.putExtra(KeyChain.EXTRA_NAME, "G-net CA")
                        context.startActivity(intent)
                    }.onFailure { e ->
                        LogStore.log("ca", "CA install failed: ${e.message}")
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                        }
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("Install CA") }
            OutlinedButton(
                onClick = { caExportLauncher.launch("gnet-ca.crt") },
                modifier = Modifier.weight(1f),
            ) { Text("Export .crt") }
        }
        OutlinedButton(
            onClick = { confirmRegen = true },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Regenerate CA") }

        SectionTitle("Config")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { exportLauncher.launch("gnet-config.json") },
                modifier = Modifier.weight(1f),
            ) { Text("Export JSON") }
            OutlinedButton(
                onClick = { showImport = true },
                modifier = Modifier.weight(1f),
            ) { Text("Import JSON") }
            OutlinedButton(
                onClick = { clipboard.setText(AnnotatedString(vm.exportConfig())) },
                modifier = Modifier.weight(1f),
            ) { Text("Copy") }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmRegen) {
        AlertDialog(
            onDismissRequest = { confirmRegen = false },
            title = { Text("Regenerate CA?") },
            text = {
                Text(
                    "A new random CA replaces the current one. You'll need " +
                        "to install the new certificate; the old one stops working.",
                )
            },
            confirmButton = {
                Button(onClick = { vm.regenerateCa(); confirmRegen = false }) {
                    Text("Regenerate")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRegen = false }) { Text("Cancel") }
            },
        )
    }

    if (showImport) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text("Import config JSON") },
            text = {
                OutlinedTextField(
                    text, { text = it },
                    label = { Text("Paste config JSON") },
                    modifier = Modifier.fillMaxWidth(), minLines = 5,
                )
            },
            confirmButton = {
                Button(
                    enabled = text.isNotBlank(),
                    onClick = { vm.importConfig(text); showImport = false },
                ) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { showImport = false }) { Text("Cancel") }
            },
        )
    }
}

private fun localLanIp(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { !it.isLoopbackAddress }
        ?.hostAddress
}.getOrNull()

// ── Logs ─────────────────────────────────────────────────────────────────

@Composable
fun LogsScreen() {
    val lines by LogStore.lines.collectAsState()
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle("Logs")
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(lines.joinToString("\n")))
            }) { Text("Copy") }
            TextButton(onClick = { LogStore.clear() }) { Text("Clear") }
        }
        HorizontalDivider()
        if (lines.isEmpty()) {
            EmptyState("Nothing yet — connect or run a test.")
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(lines.asReversed()) { line ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}
