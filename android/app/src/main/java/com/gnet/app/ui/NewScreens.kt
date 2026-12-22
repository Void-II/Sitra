package com.gnet.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.unit.dp
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val NewFieldShape = RoundedCornerShape(14.dp)

/** CA Certificate section (Setup accordion on the VPN tab). */
@Composable
fun CaSection(vm: GNetViewModel, settings: GNetSettings) {
    val context = LocalContext.current
    val fingerprint by vm.caFingerprint.collectAsState()
    val caInstalled by vm.caInstalled.collectAsState()
    val caSelfTest by vm.caSelfTest.collectAsState()
    var showCaSaved by remember { mutableStateOf(false) }
    var caSaveError by remember { mutableStateOf<String?>(null) }
    var confirmRegen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshCaInstalled() }

    val caExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-x509-ca-cert"),
    ) { uri ->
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

    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Certificate authority",
                style = MaterialTheme.typography.titleMedium,
            )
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
                    true -> SmallChip("Installed")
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
                    "3. Go to Encryption & credentials, then Install a " +
                    "certificate, then CA certificate, and pick the " +
                    "saved relay-ca.crt file.\n" +
                    "On Samsung: Biometrics and security, then Other " +
                    "security settings, then Install from device " +
                    "storage, then CA certificate.\n" +
                    "Tip: search 'CA certificate' in the Settings " +
                    "search bar to jump straight to the installer. " +
                    "A screen lock (PIN/pattern/password) is " +
                    "required — Android refuses CA installs " +
                    "without one.\n" +
                    "Important: choose \"CA certificate\" when " +
                    "installing — not Wi-Fi or VPN/app certificate. " +
                    "Chrome trusts user CAs, but most apps don't; " +
                    "Google domains pipe directly, so they work " +
                    "either way.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            caSaveError?.let {
                Text(
                    it,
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
                    onClick = { vm.testMitm() },
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Test MITM") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = openCaSettings,
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Open CA settings") }
                OutlinedButton(
                    onClick = { confirmRegen = true },
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Regenerate CA") }
            }
            caSelfTest?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.startsWith("Leaf chain OK")) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
        }
    }

    if (showCaSaved) {
        AlertDialog(
            onDismissRequest = { showCaSaved = false },
            title = { Text("CA certificate saved") },
            text = {
                Text(
                    "Now install it from system settings:\n\n" +
                        "Encryption & credentials, then Install a " +
                        "certificate, then CA certificate, then pick " +
                        "relay-ca.crt where you saved it.\n\n" +
                        "On Samsung: Biometrics and security, then " +
                        "Other security settings, then Install from " +
                        "device storage, then CA certificate.",
                )
            },
            confirmButton = {
                Button(
                    shape = PillShape,
                    onClick = { showCaSaved = false; openCaSettings() },
                ) { Text("Open CA settings") }
            },
            dismissButton = {
                TextButton(onClick = { showCaSaved = false }) {
                    Text("Later")
                }
            },
        )
    }
    if (confirmRegen) {
        AlertDialog(
            onDismissRequest = { confirmRegen = false },
            title = { Text("Regenerate CA?") },
            text = {
                Text(
                    "A new random CA replaces the current one. You'll " +
                        "need to install the new certificate; the old " +
                        "one stops working.",
                )
            },
            confirmButton = {
                Button(
                    shape = PillShape,
                    onClick = { vm.regenerateCa(); confirmRegen = false },
                ) { Text("Regenerate") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRegen = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

/** Downloader tab shell (feature lands in v0.8). */
@Composable
fun DownloaderScreen() {
    var url by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader(
            "Downloader",
            "Download large files the relay cannot carry in one response.",
        )
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(Icons.Outlined.Download)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "New download",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "Coming in v0.8",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                OutlinedTextField(
                    url, { url = it },
                    label = { Text("File URL") },
                    placeholder = { Text("https://example.com/file.zip") },
                    singleLine = true,
                    shape = NewFieldShape,
                    enabled = false,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {},
                    enabled = false,
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Download (v0.8)", fontWeight = FontWeight.SemiBold) }
            }
        }
        SectionLabel("How it will work")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "1. Chunked range downloads through the relay: the " +
                        "app requests byte ranges, so huge files arrive " +
                        "in pieces the relay can carry, with resume.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "2. GitHub Actions + Drive pipeline for sources " +
                        "that block the relay or lack Range support: an " +
                        "Action downloads the file, encrypts and splits " +
                        "it, uploads the parts to Drive, and G-net acts " +
                        "as the download manager that fetches, verifies, " +
                        "decrypts and reassembles them.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        EmptyState("No downloads yet.")
        Spacer(Modifier.height(16.dp))
    }
}

/** Telegram tab shell (TDLib client lands after v0.8). */
@Composable
fun TelegramScreen() {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader(
            "Telegram",
            "A built-in Telegram client that rides the G-net relay.",
        )
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(Icons.Outlined.Send)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Telegram client",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "Coming after v0.8",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Text(
                    "MTProto cannot ride the HTTP relay directly, so " +
                        "G-net will embed Telegram's official TDLib " +
                        "library and point it at the local G-net proxy. " +
                        "Login with your phone number, code and 2FA " +
                        "password, then chats and media flow through " +
                        "the relay like everything else.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "You will need your own api_id and api_hash from " +
                        "my.telegram.org (API development tools). Keep " +
                        "them private; they identify your app, not " +
                        "your account.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {},
                    enabled = false,
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Log in (coming soon)", fontWeight = FontWeight.SemiBold) }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** About tab: version, setup summary, all related codes with copy. */
@Composable
fun AboutScreen(settings: GNetSettings) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader("About", "Version, setup and all related codes.")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GNetLogo(Modifier.size(72.dp))
                Text(
                    "G-net 0.7.0",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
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
                    "App, then Apps Script, then Cloudflare Worker, " +
                        "then outbound.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SectionLabel("Setup summary")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "1. Worker: deploy worker.js, set AUTH_KEY and " +
                        "ADMIN_KEY secrets, bind KV namespace as " +
                        "OUTBOUNDS_KV.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "2. Apps Script: paste Code.gs, set the same " +
                        "AUTH_KEY and your WORKER_URL (or leave it " +
                        "empty for script-direct only), deploy as Web " +
                        "App (execute as you, access: Anyone). Saving " +
                        "does not update a deployment — create a new " +
                        "version after edits.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "3. App: add the deployment ID and auth key under " +
                        "VPN, then Setup, then Deployments. Save and " +
                        "install the CA under Setup, then CA " +
                        "Certificate.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Codes below are as of this app version (0.7.0).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SectionLabel("Related codes")
        CodeAssetCard(
            title = "Code.gs (Apps Script)",
            assetName = "code/Code.gs",
        )
        CodeAssetCard(
            title = "worker.js (Cloudflare Worker)",
            assetName = "code/worker.js",
        )
        CodeAssetCard(
            title = "wrangler.toml (Worker config)",
            assetName = "code/wrangler.toml",
        )
        SectionLabel("Credits")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "Inspired by MasterHttpRelayVPN / mhrv-rs " +
                        "(therealaleph, MIT license): Apps Script relay, " +
                        "SNI fronting, quota tracking ideas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Built with Kotlin, Jetpack Compose and Material 3.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun CodeAssetCard(title: String, assetName: String) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var expanded by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val code by produceState<String?>(initialValue = null, assetName) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(assetName).bufferedReader()
                    .use { it.readText() }
            }.getOrNull()
        }
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when (val c = code) {
                    null -> "Loading…"
                    else -> "${c.lines().size} lines · " +
                        "${c.toByteArray().size / 1024} KB"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    shape = PillShape,
                    enabled = code != null,
                    onClick = {
                        code?.let {
                            clipboard.setText(AnnotatedString(it))
                            copied = true
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    androidx.compose.material3.Icon(
                        Icons.Outlined.ContentCopy, null,
                        Modifier.size(16.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(if (copied) "Copied" else "Copy code")
                }
                OutlinedButton(
                    shape = PillShape,
                    enabled = code != null,
                    onClick = { expanded = !expanded },
                    modifier = Modifier.weight(1f),
                ) { Text(if (expanded) "Hide" else "View") }
            }
            AnimatedVisibility(
                visible = expanded && code != null,
                enter = fadeIn(tween(durationMillis = 250)) +
                    expandVertically(tween(durationMillis = 250)),
                exit = fadeOut(tween(durationMillis = 180)) +
                    shrinkVertically(tween(durationMillis = 180)),
            ) {
                Text(
                    code ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}
