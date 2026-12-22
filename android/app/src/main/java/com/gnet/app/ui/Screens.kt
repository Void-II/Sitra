package com.gnet.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.Stats
import java.net.Inet4Address
import java.net.NetworkInterface

// ── Shared bits ──────────────────────────────────────────────────────────

/** Section heading, kept for screens that use the old name. */
@Composable
fun SectionTitle(text: String) {
    SectionLabel(text)
}

@Composable
fun EmptyState(text: String) {
    RelayCard {
        Text(
            text, Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
fun SwitchRow(
    title: String, subtitle: String, checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.size(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Switch row inside its own rounded card. */
@Composable
private fun SwitchCard(
    title: String, subtitle: String, checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    RelayCard {
        Box(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            SwitchRow(title, subtitle, checked, onCheckedChange)
        }
    }
}

private val FieldShape = RoundedCornerShape(14.dp)

// ── Script ───────────────────────────────────────────────────────────────

@Composable
fun ScriptsScreen(vm: GNetViewModel, settings: GNetSettings, stats: Stats) {
    var newId by remember { mutableStateOf("") }
    var authKey by remember(settings.authKey) { mutableStateOf(settings.authKey) }
    var authVisible by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val scriptTests by vm.scriptTests.collectAsState()
    val scriptTesting by vm.scriptTesting.collectAsState()
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader("Script", "Manage deployment IDs and their auth keys.")

        // Add deployment card.
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(Icons.Outlined.Code)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Add deployment",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Saved IDs appear in the VPN account selector.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                OutlinedTextField(
                    newId, { newId = it },
                    label = { Text("Deployment ID") },
                    placeholder = { Text("Paste a deployment ID") },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    authKey, { authKey = it },
                    label = { Text("Auth key") },
                    placeholder = { Text("Enter auth key") },
                    supportingText = {
                        Text("Shared secret — same in Code.gs + worker.js.")
                    },
                    singleLine = true, shape = FieldShape,
                    visualTransformation = if (authVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { authVisible = !authVisible }) {
                            Icon(
                                if (authVisible) Icons.Outlined.VisibilityOff
                                else Icons.Outlined.Visibility,
                                contentDescription = if (authVisible) {
                                    "Hide auth key"
                                } else {
                                    "Show auth key"
                                },
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    Button(
                        shape = PillShape,
                        onClick = {
                            vm.update {
                                it.copy(
                                    scriptIds = if (newId.isBlank()) {
                                        it.scriptIds
                                    } else {
                                        it.scriptIds + newId.trim()
                                    },
                                    authKey = if (authKey.isBlank()) {
                                        it.authKey
                                    } else {
                                        authKey.trim()
                                    },
                                )
                            }
                            newId = ""
                        },
                    ) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Add", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Text(
            "One deployment per Google account. Multiple IDs round-robin " +
                "and multiply your daily quota.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionLabel("Saved deployments")
        if (settings.scriptIds.isEmpty()) {
            EmptyState("No deployment IDs yet — deploy Code.gs, then paste the ID above.")
        }
        settings.scriptIds.forEachIndexed { index, id ->
            val status = stats.scripts.firstOrNull { it.id == id }
            AnimatedAppear(delayMillis = (index * 40).coerceAtMost(240)) {
            RelayCard(containerColor = MaterialTheme.colorScheme.surface) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(Icons.Outlined.VpnKey)
                    Column(Modifier.weight(1f)) {
                        Text(
                            settings.scriptLabel(id, index),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (id.length > 22) {
                                id.take(12) + "…" + id.takeLast(8)
                            } else id,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            when {
                                status == null -> "not used yet"
                                status.blacklisted ->
                                    "blacklisted (quota/429) — cooling down"
                                else -> "${status.requests} requests · " +
                                    "${status.errors} errors"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (status?.blacklisted == true) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        scriptTests[id]?.let { result ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 4.dp),
                            ) {
                                LatencyChip(result.ok, result.latencyMs)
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
                        if (id in scriptTesting) {
                            Text(
                                "Testing…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    var menu by remember(id) { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Outlined.MoreVert, "Deployment options")
                        }
                        DropdownMenu(
                            expanded = menu,
                            onDismissRequest = { menu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Test") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.PlayArrow, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    vm.testScript(id)
                                    menu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Copy deployment ID") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.ContentCopy, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    clipboard.setText(AnnotatedString(id))
                                    menu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Edit, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    renamingId = id
                                    renameText = settings.scriptLabels[id] ?: ""
                                    menu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Delete, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    vm.update {
                                        it.copy(
                                            scriptIds = it.scriptIds - id,
                                            scriptLabels =
                                                it.scriptLabels - id,
                                        )
                                    }
                                    menu = false
                                },
                            )
                        }
                    }
                }
            }
            }
        }

        SectionLabel("Relay")
        SwitchCard(
            "Parallel relay",
            "Fan each request out to all scripts, first answer wins " +
                "(uses more quota).",
            settings.parallelRelay,
        ) { v -> vm.update { it.copy(parallelRelay = v) } }
        Spacer(Modifier.height(16.dp))
    }

    renamingId?.let { id ->
        AlertDialog(
            onDismissRequest = { renamingId = null },
            title = { Text("Rename account") },
            text = {
                OutlinedTextField(
                    renameText, { renameText = it },
                    label = { Text("Name (blank = Account NN)") },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    shape = PillShape,
                    onClick = {
                        vm.update {
                            it.copy(
                                scriptLabels = if (renameText.isBlank()) {
                                    it.scriptLabels - id
                                } else {
                                    it.scriptLabels +
                                        (id to renameText.trim())
                                },
                            )
                        }
                        renamingId = null
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renamingId = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

// ── Settings ─────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: GNetViewModel, settings: GNetSettings) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsState()
    val probeResults by vm.probeResults.collectAsState()
    val fingerprint by vm.caFingerprint.collectAsState()
    val caInstalled by vm.caInstalled.collectAsState()
    LaunchedEffect(Unit) { vm.refreshCaInstalled() }
    val clipboard = LocalClipboardManager.current

    var googleIp by remember(settings.googleIp) { mutableStateOf(settings.googleIp) }
    var upstream by remember(settings.upstreamSocks) {
        mutableStateOf(settings.upstreamSocks)
    }
    var confirmRegen by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var showSniEditor by remember { mutableStateOf(false) }
    var showCaSaved by remember { mutableStateOf(false) }
    var caSaveError by remember { mutableStateOf<String?>(null) }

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
    // Android forbids apps installing a CA directly, so the flow is:
    // save the .crt wherever the user chooses, then send them to the
    // system CA settings to install it from that file.
    val caExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-x509-ca-cert"),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: error("could not open the chosen location")
                stream.use { it.write(vm.caManager.caCertPem().toByteArray()) }
            }.onSuccess {
                caSaveError = null
                LogStore.log("ca", "CA certificate saved to $uri")
                showCaSaved = true
            }.onFailure { e ->
                caSaveError = "Saving the CA failed: ${e.message}"
                LogStore.log("ca", "CA save failed: ${e.message}")
            }
        }
    }
    val openCaSettings = {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        Unit
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader(
            "Settings",
            "Manage connection, appearance, and diagnostics.",
        )

        // Appearance.
        SectionLabel("Appearance")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Theme",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val options = listOf<Boolean?>(null, false, true)
                    val labels = listOf("System", "Light", "Dark")
                    options.forEachIndexed { index, value ->
                        SegmentedButton(
                            selected = settings.darkMode == value,
                            onClick = {
                                vm.update { it.copy(darkMode = value) }
                            },
                            shape = SegmentedButtonDefaults
                                .itemShape(index, options.size),
                            icon = {
                                if (settings.darkMode == value) {
                                    Icon(
                                        Icons.Outlined.Check, null,
                                        Modifier.size(16.dp),
                                    )
                                }
                            },
                        ) { Text(labels[index]) }
                    }
                }
            }
        }
        SwitchCard(
            "Auto-connect on app start",
            "Start the VPN/proxy as soon as Relay opens.",
            settings.autoConnect,
        ) { v -> vm.update { it.copy(autoConnect = v) } }
        SwitchCard(
            "Google domains: direct pipe (no MITM)",
            "Android apps don't trust user CAs, so intercepting Google " +
                "domains only breaks them. Their SNI passes directly, " +
                "so pipe them untouched to the pinned Google IP.",
            settings.googlePipe,
        ) { v -> vm.update { it.copy(googlePipe = v) } }

        // Diagnostics and cache.
        SectionLabel("Diagnostics and cache")
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "SNI list",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${settings.sniPool.size} domains · edit and test " +
                            "the SNI list.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = { showSniEditor = true },
                    shape = PillShape,
                ) { Text("Edit list", fontWeight = FontWeight.SemiBold) }
            }
        }
        SwitchCard(
            "Response cache",
            "Reuse eligible responses (LRU, up to 50 MB) to save quota.",
            settings.cacheEnabled,
        ) { v -> vm.update { it.copy(cacheEnabled = v) } }

        // Connection mode.
        SectionLabel("Connection mode")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !settings.vpnMode,
                        onClick = { vm.update { it.copy(vpnMode = false) } },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        icon = {
                            if (!settings.vpnMode) {
                                Icon(
                                    Icons.Outlined.Check, null,
                                    Modifier.size(16.dp),
                                )
                            }
                        },
                    ) { Text("Proxy") }
                    SegmentedButton(
                        selected = settings.vpnMode,
                        onClick = { vm.update { it.copy(vpnMode = true) } },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        icon = {
                            if (settings.vpnMode) {
                                Icon(
                                    Icons.Outlined.Check, null,
                                    Modifier.size(16.dp),
                                )
                            }
                        },
                    ) { Text("VPN") }
                }
                Text(
                    "VPN mode routes device traffic through the tunnel. " +
                        "Proxy mode uses the local ports below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Local proxy ports.
        SectionLabel("Local proxy ports")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                var httpPort by remember(settings.httpPort) {
                    mutableStateOf(settings.httpPort.toString())
                }
                var socksPort by remember(settings.socksPort) {
                    mutableStateOf(settings.socksPort.toString())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        httpPort, { httpPort = it.filter(Char::isDigit) },
                        label = { Text("HTTP port") }, singleLine = true,
                        shape = FieldShape,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        socksPort, { socksPort = it.filter(Char::isDigit) },
                        label = { Text("SOCKS5 port") }, singleLine = true,
                        shape = FieldShape,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Port changes apply on next connect.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        shape = PillShape,
                        onClick = {
                            vm.update {
                                it.copy(
                                    httpPort = httpPort.toIntOrNull() ?: it.httpPort,
                                    socksPort = socksPort.toIntOrNull()
                                        ?: it.socksPort,
                                )
                            }
                        },
                    ) { Text("Save", fontWeight = FontWeight.SemiBold) }
                }
            }
        }

        // Hotspot sharing.
        SectionLabel("Sharing")
        SwitchCard(
            "Hotspot sharing",
            "Listen on 0.0.0.0 so hotspot/LAN devices can use the proxy.",
            settings.listenAll,
        ) { v -> vm.update { it.copy(listenAll = v) } }
        AnimatedVisibility(
            visible = settings.listenAll,
            enter = fadeIn(tween(durationMillis = 250)) +
                expandVertically(tween(durationMillis = 250)),
            exit = fadeOut(tween(durationMillis = 180)) +
                shrinkVertically(tween(durationMillis = 180)),
        ) {
            val lanIp = remember { localLanIp() }
            InfoBanner(
                "On the other device set HTTP proxy " +
                    "${lanIp ?: "<this phone IP>"}:${settings.httpPort} or " +
                    "SOCKS5 ${lanIp ?: "<this phone IP>"}:${settings.socksPort}. " +
                    "Restart Relay after toggling.",
            )
        }

        // Upstream SOCKS5.
        SectionLabel("Upstream SOCKS5 (raw TCP)")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    upstream, { upstream = it },
                    label = { Text("host:port — e.g. local Xray 127.0.0.1:10808") },
                    supportingText = {
                        Text("Telegram / non-HTTP traffic chains here. Empty = direct.")
                    },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { vm.update { it.copy(upstreamSocks = upstream.trim()) } },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Save upstream") }
            }
        }

        // Google frontend.
        SectionLabel("Google frontend")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        googleIp, { googleIp = it },
                        label = { Text("Google IP") }, singleLine = true,
                        shape = FieldShape,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        shape = PillShape,
                        onClick = {
                            vm.update { it.copy(googleIp = googleIp.trim()) }
                        },
                    ) { Text("Save") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.scanGoogleIps() }, enabled = busy == null,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Scan IPs") }
                    OutlinedButton(
                        onClick = { vm.testSniPool() }, enabled = busy == null,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Test SNI pool") }
                }
                AnimatedVisibility(
                    visible = busy != null,
                    enter = fadeIn(tween(durationMillis = 250)) +
                        expandVertically(tween(durationMillis = 250)),
                    exit = fadeOut(tween(durationMillis = 180)) +
                        shrinkVertically(tween(durationMillis = 180)),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(
                            busy ?: "",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                probeResults.take(10).forEachIndexed { index, r ->
                    AnimatedAppear(
                        delayMillis = (index * 40).coerceAtMost(240),
                    ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${if (r.ok) "✓" else "✗"} ${r.target} · " +
                                "${r.latencyMs} ms · ${r.detail}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (r.ok) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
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
                }
            }
        }

        // Outbound management.
        SectionLabel("Outbound management (Cloudflare KV)")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SwitchRow(
                    "Manage via Apps Script",
                    "Preferred: admin ops ride the relay envelope " +
                        "(workers.dev may be filtered). Off = direct HTTPS " +
                        "to the Worker URL.",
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
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    adminKey, { adminKey = it },
                    label = { Text("Admin key") },
                    supportingText = {
                        Text(
                            "Separate from the relay auth key. " +
                                "Stored encrypted on-device.",
                        )
                    },
                    singleLine = true, shape = FieldShape,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    shape = PillShape,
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
                Text(
                    "No Worker? Leave WORKER_URL empty in Code.gs — Apps " +
                        "Script then fetches directly (Google egress, no " +
                        "outbounds/proxy/VLESS). The built-in Apps Script " +
                        "direct outbound (VPN Routing / Outbounds tab) " +
                        "does the same per route even with a Worker " +
                        "configured: no Worker hop, Google egress. " +
                        "Outbound management still needs the Worker. " +
                        "Direct fronting mode (VPN tab) also works " +
                        "without a Worker for Google domains.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Certificate authority.
        SectionLabel("Certificate authority")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Your personal CA was generated randomly on this device " +
                        "and never leaves it. Android does not let apps " +
                        "install a CA directly, so save the certificate file " +
                        "first, then install it from system settings. Never " +
                        "install a CA from anyone else.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (caInstalled) {
                        true -> SmallChip("Installed ✓")
                        false -> SmallChip("Not installed yet")
                        null -> SmallChip("Checking…")
                    }
                    TextButton(onClick = { vm.refreshCaInstalled() }) {
                        Text("Check again")
                    }
                }
                AnimatedVisibility(
                    visible = caInstalled == false,
                    enter = fadeIn(tween(durationMillis = 250)) +
                        expandVertically(tween(durationMillis = 250)),
                    exit = fadeOut(tween(durationMillis = 180)) +
                        shrinkVertically(tween(durationMillis = 180)),
                ) {
                    Text(
                        "Until the CA is installed, HTTPS fails in Chrome " +
                            "and only plain HTTP works.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                fingerprint?.let {
                    Text(
                        "SHA-256: $it",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "1. Tap \"Save CA file\" and choose a location " +
                        "(e.g. Downloads).\n" +
                        "2. Tap \"Open CA settings\".\n" +
                        "3. Go to Encryption & credentials → Install a " +
                        "certificate → CA certificate, and pick the saved " +
                        "relay-ca.crt file.\n" +
                        "On Samsung: Biometrics and security → Other " +
                        "security settings → Install from device storage → " +
                        "CA certificate.\n" +
                        "Important: choose \"CA certificate\" when " +
                        "installing — not Wi-Fi or VPN/app certificate. " +
                        "Chrome trusts user CAs, but most apps don't; " +
                        "Google domains now pipe directly, so they work " +
                        "either way.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AnimatedVisibility(
                    visible = caSaveError != null,
                    enter = fadeIn(tween(durationMillis = 250)) +
                        expandVertically(tween(durationMillis = 250)),
                    exit = fadeOut(tween(durationMillis = 180)) +
                        shrinkVertically(tween(durationMillis = 180)),
                ) {
                    Text(
                        caSaveError ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        shape = PillShape,
                        onClick = { caExportLauncher.launch("relay-ca.crt") },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save CA file") }
                    OutlinedButton(
                        onClick = openCaSettings,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Open CA settings") }
                }
                OutlinedButton(
                    onClick = { confirmRegen = true },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Regenerate CA") }
            }
        }

        // Config.
        SectionLabel("Config")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { exportLauncher.launch("gnet-config.json") },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) { Text("Export JSON") }
            OutlinedButton(
                onClick = { showImport = true },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) { Text("Import JSON") }
            OutlinedButton(
                onClick = { clipboard.setText(AnnotatedString(vm.exportConfig())) },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) { Text("Copy") }
        }

        // About + reset.
        SectionLabel("About")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "Relay 0.5.0",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "${settings.scriptIds.size} account(s) · " +
                        "${settings.outbounds.size} outbound(s) · " +
                        "${settings.sniPool.size} SNI domains",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "App → Apps Script → Cloudflare Worker → outbound.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        var confirmReset by remember { mutableStateOf(false) }
        OutlinedButton(
            onClick = { confirmReset = true },
            shape = PillShape,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            ),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Reset settings (keeps accounts & keys)") }
        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text("Reset settings?") },
                text = {
                    Text(
                        "Ports, SNI list, theme, mode and other options " +
                            "return to defaults. Accounts, auth/admin keys " +
                            "and outbounds are kept.",
                    )
                },
                confirmButton = {
                    Button(
                        shape = PillShape,
                        onClick = {
                            vm.update { old ->
                                GNetSettings(
                                    scriptIds = old.scriptIds,
                                    scriptLabels = old.scriptLabels,
                                    authKey = old.authKey,
                                    adminKey = old.adminKey,
                                    workerUrl = old.workerUrl,
                                    outbounds = old.outbounds,
                                    selectedOutboundId =
                                        old.selectedOutboundId,
                                    domainRules = old.domainRules,
                                )
                            }
                            confirmReset = false
                        },
                    ) { Text("Reset") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmReset = false }) {
                        Text("Cancel")
                    }
                },
            )
        }
        Spacer(Modifier.height(16.dp))
    }

    if (showSniEditor) {
        SniEditorDialog(
            vm = vm,
            initial = settings.sniPool,
            onDismiss = { showSniEditor = false },
            onSave = { cleaned ->
                vm.update { it.copy(sniPool = cleaned) }
                showSniEditor = false
            },
        )
    }

    if (showCaSaved) {
        AlertDialog(
            onDismissRequest = { showCaSaved = false },
            title = { Text("CA certificate saved") },
            text = {
                Text(
                    "Now install it from system settings:\n\n" +
                        "Encryption & credentials → Install a certificate " +
                        "→ CA certificate → pick relay-ca.crt where you " +
                        "saved it.\n\n" +
                        "On Samsung: Biometrics and security → Other " +
                        "security settings → Install from device storage " +
                        "→ CA certificate.",
                )
            },
            confirmButton = {
                Button(
                    shape = PillShape,
                    onClick = { showCaSaved = false; openCaSettings() },
                ) { Text("Open CA settings") }
            },
            dismissButton = {
                TextButton(onClick = { showCaSaved = false }) { Text("Later") }
            },
        )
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
                Button(
                    shape = PillShape,
                    onClick = { vm.regenerateCa(); confirmRegen = false },
                ) { Text("Regenerate") }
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
                    shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(), minLines = 5,
                )
            },
            confirmButton = {
                Button(
                    shape = PillShape,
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

/**
 * SNI list editor: one row per domain with delete, + Add, paste-splitting,
 * validation, test-all with per-row latency chips, sort/remove-failed/reset.
 */
@Composable
private fun SniEditorDialog(
    vm: GNetViewModel,
    initial: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var rows by remember { mutableStateOf(initial.toList()) }
    val sniResults by vm.sniResults.collectAsState()
    val sniTesting by vm.sniTesting.collectAsState()

    fun cleanedRows(): List<String> = rows.map(::cleanSniDomain)
        .filter { it.isNotEmpty() && isValidSniDomain(it) }
        .distinct()
    val invalidCount = rows.count {
        it.isNotBlank() && !isValidSniDomain(it)
    }
    val hasResults = rows.any { sniResults[cleanSniDomain(it)] != null }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("SNI list") },
        text = {
            Column(
                Modifier.heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${cleanedRows().size} domains · rotated per connection. " +
                        "Paste a whole list into any row to split it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rows.forEachIndexed { index, row ->
                    val cleaned = cleanSniDomain(row)
                    val valid = row.isBlank() || isValidSniDomain(row)
                    val result = sniResults[cleaned]
                    AnimatedAppear(
                        delayMillis = (index * 20).coerceAtMost(200),
                    ) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            OutlinedTextField(
                                value = row,
                                onValueChange = { text ->
                                    val parts = text
                                        .split(Regex("[\\s,;]+"))
                                        .filter { it.isNotBlank() }
                                    rows = if (parts.size > 1) {
                                        rows.toMutableList().also { list ->
                                            list.removeAt(index)
                                            list.addAll(index, parts)
                                        }
                                    } else {
                                        rows.toMutableList()
                                            .also { it[index] = text }
                                    }
                                },
                                placeholder = { Text("www.example.com") },
                                singleLine = true,
                                isError = !valid,
                                shape = FieldShape,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = {
                                rows = rows.toMutableList()
                                    .also { it.removeAt(index) }
                            }) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = "Remove SNI",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                        ) {
                            if (!valid) {
                                Text(
                                    "Invalid domain — excluded on save",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            } else if (result != null) {
                                LatencyChip(result.ok, result.latencyMs)
                                Text(
                                    result.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else if (sniTesting && row.isNotBlank()) {
                                CircularProgressIndicator(
                                    Modifier.size(14.dp),
                                )
                                Text(
                                    "Testing…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                    }
                }
                OutlinedButton(
                    onClick = { rows = rows + "" },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Add SNI", fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { vm.testSniList(cleanedRows()) },
                    enabled = !sniTesting && cleanedRows().isNotEmpty(),
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    if (sniTesting) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.size(8.dp))
                    } else {
                        Icon(
                            Icons.Outlined.PlayArrow, null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(
                        if (sniTesting) "Testing…" else "Test all",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            rows = rows.sortedWith(
                                compareBy(
                                    {
                                        val r = sniResults[cleanSniDomain(it)]
                                        when {
                                            r == null -> 2
                                            r.ok -> 0
                                            else -> 1
                                        }
                                    },
                                    {
                                        sniResults[cleanSniDomain(it)]
                                            ?.latencyMs ?: Long.MAX_VALUE
                                    },
                                ),
                            )
                        },
                        enabled = hasResults,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Sort by latency") }
                    OutlinedButton(
                        onClick = {
                            rows = rows.filter {
                                sniResults[cleanSniDomain(it)]?.ok != false
                            }
                        },
                        enabled = hasResults,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Remove failed") }
                }
                OutlinedButton(
                    onClick = {
                        val have = rows.map(::cleanSniDomain).toSet()
                        rows = rows.filter { it.isNotBlank() } +
                            GNetSettings.DEFAULT_SNI_POOL
                                .filter { it !in have }
                    },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Add Google defaults") }
                TextButton(
                    onClick = { rows = GNetSettings.DEFAULT_SNI_POOL },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Reset defaults") }
                AnimatedVisibility(
                    visible = invalidCount > 0,
                    enter = fadeIn(tween(durationMillis = 250)) +
                        expandVertically(tween(durationMillis = 250)),
                    exit = fadeOut(tween(durationMillis = 180)) +
                        shrinkVertically(tween(durationMillis = 180)),
                ) {
                    Text(
                        "$invalidCount invalid row(s) will be dropped.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                shape = PillShape,
                onClick = {
                    onSave(
                        cleanedRows()
                            .ifEmpty { GNetSettings.DEFAULT_SNI_POOL },
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun localLanIp(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { !it.isLoopbackAddress }
        ?.hostAddress
}.getOrNull()

// ── Logs ─────────────────────────────────────────────────────────────────

private enum class LogFilter(val label: String) {
    ALL("All"), INFO("Info"), WARNINGS("Warnings"),
}

private val WarningWords = listOf(
    "error", "fail", "blacklist", "timeout", "timed out", "warn",
)

private fun isWarning(line: String): Boolean {
    val lower = line.lowercase()
    return WarningWords.any { it in lower }
}

/**
 * LogStore lines look like "HH:mm:ss [tag] message". DOT_MATCHES_ALL so
 * multi-line messages (e.g. TLS errors) still parse — otherwise the raw
 * line, timestamp prefix included, was shown as the message.
 */
private val LogLineRegex =
    Regex("""^(\d{2}:\d{2}:\d{2}) \[([^\]]*)] (.*)$""", RegexOption.DOT_MATCHES_ALL)

/** Leading "HH:mm:ss [tag] " prefix, stripped from displayed messages. */
private val LogPrefixRegex = Regex("""^\d{2}:\d{2}:\d{2} \[[^\]]*] """)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LogsScreen() {
    val lines by LogStore.lines.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var query by remember { mutableStateOf("") }

    val visible = lines.asReversed().filter { line ->
        val matchesFilter = when (filter) {
            LogFilter.ALL -> true
            LogFilter.WARNINGS -> isWarning(line)
            LogFilter.INFO -> !isWarning(line)
        }
        matchesFilter &&
            (query.isBlank() || line.contains(query.trim(), ignoreCase = true))
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader("Logs", "Review connection activity and test results.")

        OutlinedTextField(
            query, { query = it },
            label = { Text("Search logs") },
            placeholder = { Text("relay, error, outbound…") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            singleLine = true, shape = FieldShape,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LogFilter.values().forEach { item ->
                FilterChip(
                    selected = filter == item,
                    onClick = { filter = item },
                    label = { Text(item.label, maxLines = 1) },
                    leadingIcon = if (filter == item) {
                        { Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) }
                    } else {
                        null
                    },
                    shape = PillShape,
                )
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel("Today · ${visible.size} of ${lines.size}")
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Relay logs")
                    putExtra(Intent.EXTRA_TEXT, lines.joinToString("\n"))
                }
                runCatching {
                    context.startActivity(
                        Intent.createChooser(send, "Share logs"),
                    )
                }
            }) { Icon(Icons.Outlined.Share, "Share logs") }
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(lines.joinToString("\n")))
            }) { Text("Copy") }
            TextButton(onClick = { LogStore.clear() }) { Text("Clear") }
        }

        if (visible.isEmpty()) {
            EmptyState(
                if (lines.isEmpty()) {
                    "Nothing yet — connect or run a test."
                } else {
                    "No ${filter.label.lowercase()} entries."
                },
            )
        } else {
            RelayCard(
                modifier = Modifier.weight(1f, fill = false),
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                LazyColumn {
                    itemsIndexed(
                        visible,
                        key = { index, line -> "$index-$line" },
                    ) { index, line ->
                        Column(Modifier.animateItem()) {
                            LogRow(line)
                            if (index != visible.lastIndex) {
                                HorizontalDivider(
                                    Modifier.padding(
                                        start = 70.dp, end = 16.dp,
                                    ),
                                    color = MaterialTheme.colorScheme
                                        .outlineVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                Icons.Outlined.Schedule, null, Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Most recent events first",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun LogRow(line: String) {
    val match = LogLineRegex.matchEntire(line)
    val time = match?.groupValues?.get(1)
    val tag = match?.groupValues?.get(2)
    val message = (match?.groupValues?.get(3) ?: line)
        .replace(LogPrefixRegex, "")
    val lower = line.lowercase()
    val warning = isWarning(line)

    val (icon, container, tint) = when {
        warning -> Triple(
            Icons.Outlined.WarningAmber,
            WarningContainer,
            WarningContent,
        )
        "sync" in lower -> Triple(
            Icons.Outlined.Sync,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.primary,
        )
        "vpn" in lower || "connect" in lower || "shield" in lower -> Triple(
            Icons.Outlined.Shield,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.primary,
        )
        "ok" in lower || "pass" in lower || "success" in lower ||
            "imported" in lower -> Triple(
            Icons.Outlined.Check,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.tertiary,
        )
        else -> Triple(
            Icons.Outlined.Info,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.primary,
        )
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconCircle(icon, containerColor = container, tint = tint)
        Column(Modifier.weight(1f)) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!tag.isNullOrBlank()) {
                Text(
                    tag,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (time != null) {
            Text(
                time,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
            )
        }
    }
}
