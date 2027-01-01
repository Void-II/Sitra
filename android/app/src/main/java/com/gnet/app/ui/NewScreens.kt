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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Certificate authority",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "Certificate authority",
                    "Your personal CA was generated randomly on this " +
                        "device and never leaves it. Android does " +
                        "not let apps install a CA directly, so save " +
                        "the certificate file first, then install it " +
                        "from system settings. Never install a CA " +
                        "from anyone else. Until the CA is " +
                        "installed, HTTPS fails in Chrome and only " +
                        "plain HTTP works." +
                        (fingerprint?.let { "\n\nSHA-256: $it" } ?: "") +
                        "\n\n1. Tap \"Save CA file\" and choose a " +
                        "location (e.g. Downloads).\n" +
                        "2. Tap \"Open CA settings\".\n" +
                        "3. Go to Encryption & credentials, then " +
                        "Install a certificate, then CA certificate, " +
                        "and pick the saved relay-ca.crt file.\n" +
                        "On Samsung: Biometrics and security, then " +
                        "Other security settings, then Install from " +
                        "device storage, then CA certificate.\n" +
                        "Tip: search 'CA certificate' in the " +
                        "Settings search bar to jump straight to the " +
                        "installer. A screen lock " +
                        "(PIN/pattern/password) is required — " +
                        "Android refuses CA installs without one.\n" +
                        "Important: choose \"CA certificate\" when " +
                        "installing — not Wi-Fi or VPN/app " +
                        "certificate. Chrome trusts user CAs, but " +
                        "most apps don't; Google domains pipe " +
                        "directly, so they work either way.",
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (caInstalled) {
                    true -> SmallChip("Installed")
                    false -> SmallChip("Not installed yet")
                    null -> SmallChip("Checking…")
                }
                TextButton(onClick = { vm.refreshCaInstalled(force = true) }) {
                    Text("Check again")
                }
            }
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
            LaunchedEffect(caSelfTest) {
                caSelfTest?.takeIf { it != "Testing…" }?.let {
                    LogStore.log("ca", "MITM self-test: $it")
                }
            }
            caSelfTest?.let { result ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (result == "Testing…") {
                        CircularProgressIndicator(Modifier.size(16.dp))
                    } else {
                        val ok = result.startsWith("Leaf chain OK")
                        Icon(
                            if (ok) Icons.Outlined.Check
                            else Icons.Outlined.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = if (ok) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                        SmallChip(
                            if (ok) "MITM passed" else "MITM failed",
                        )
                    }
                }
            }
        }
    }

    if (showCaSaved) {
        AlertDialog(
            onDismissRequest = { showCaSaved = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "CA certificate saved",
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Install the CA",
                        "Install it from system settings: " +
                            "Encryption & credentials, then Install " +
                            "a certificate, then CA certificate, " +
                            "then pick relay-ca.crt where you saved " +
                            "it. On Samsung: Biometrics and " +
                            "security, then Other security settings, " +
                            "then Install from device storage, then " +
                            "CA certificate.",
                    )
                }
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
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Regenerate CA?",
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Regenerate CA",
                        "A new random CA replaces the current one. " +
                            "You'll need to install the new " +
                            "certificate; the old one stops working.",
                    )
                }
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

/** About tab: version, setup summary, all related codes with copy. */
@Composable
fun AboutScreen(settings: GNetSettings) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RelayCard {
            Column(
                Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Sitra 0.21.0",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Text(
                    "${settings.scriptIds.size} account(s) · " +
                        "${settings.outbounds.size} outbound(s) · " +
                        "${settings.sniPool.size} SNI domains",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style
                        .TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Setup summary", Modifier.weight(1f))
            InfoButton(
                "Setup summary",
                "App, then Apps Script, then Cloudflare Worker, " +
                    "then outbound.\n\n" +
                    "1. Worker: deploy worker.js, set AUTH_KEY and " +
                    "ADMIN_KEY secrets, bind KV namespace as " +
                    "OUTBOUNDS_KV.\n" +
                    "2. Apps Script: paste Code.gs, set the same " +
                    "AUTH_KEY and your WORKER_URL (or leave it " +
                    "empty for script-direct only), deploy as Web " +
                    "App (execute as you, access: Anyone). Saving " +
                    "does not update a deployment — create a new " +
                    "version after edits.\n" +
                    "3. App: add the deployment ID and auth key " +
                    "under VPN, then Setup, then Deployments. Save " +
                    "and install the CA under Setup, then CA " +
                    "Certificate.\n\n" +
                    "Codes below are as of this app version (0.21.0).",
            )
        }
        SectionLabel("Related codes")
        SectionLabel("Backend")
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
        SectionLabel("Downloader pipeline")
        CodeAssetCard(
            title = ".github/workflows/gnet-download.yml",
            assetName = "code/gnet-download.yml",
        )
        CodeAssetCard(
            title = "scripts/download-split-encrypt.sh",
            assetName = "code/download-split-encrypt.sh",
        )
        CodeAssetCard(
            title = "scripts/gnet_download.py",
            assetName = "code/gnet_download.py",
        )
        SectionLabel("App build")
        CodeAssetCard(
            title = ".github/workflows/build-android.yml",
            assetName = "code/build-android.yml",
        )
        CodeAssetCard(
            title = "logo.svg",
            assetName = "code/logo.svg",
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Credits", Modifier.weight(1f))
            InfoButton(
                "Credits",
                "Inspired by MasterHttpRelayVPN / mhrv-rs " +
                    "(therealaleph, MIT license): Apps Script relay, " +
                    "SNI fronting, quota tracking ideas. Built with " +
                    "Kotlin, Jetpack Compose and Material 3.",
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * Process-wide cache for the About tab's embedded code assets.
 * Nothing is read until the user taps View/Copy/Save on a card:
 * eagerly reading all eight files (188 KB, worker.js alone 122 KB)
 * on About entry — and re-deriving line/byte counts from the full
 * text on every recomposition — made the tab jank for content most
 * visits never open. A loaded file stays cached for the process, so
 * repeat taps and tab revisits are instant.
 */
private object CodeAssetCache {
    private val cache = ConcurrentHashMap<String, String>()

    fun peek(assetName: String): String? = cache[assetName]

    suspend fun load(
        assets: android.content.res.AssetManager,
        assetName: String,
    ): String? {
        cache[assetName]?.let { return it }
        val text = withContext(Dispatchers.IO) {
            runCatching {
                assets.open(assetName).bufferedReader()
                    .use { it.readText() }
            }.getOrNull()
        }
        if (text != null) cache[assetName] = text
        return text
    }
}

@Composable
private fun CodeAssetCard(title: String, assetName: String) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    // Null until first View/Copy/Save tap (or a cache hit from an
    // earlier visit); composing the card reads nothing.
    var code by remember(assetName) {
        mutableStateOf(CodeAssetCache.peek(assetName))
    }
    var loading by remember(assetName) { mutableStateOf(false) }
    var loadFailed by remember(assetName) { mutableStateOf(false) }
    val fileName = assetName.substringAfterLast('/')
    val mimeType = when {
        fileName.endsWith(".yml") || fileName.endsWith(".yaml") ->
            "application/x-yaml"
        fileName.endsWith(".toml") -> "application/toml"
        fileName.endsWith(".svg") -> "image/svg+xml"
        fileName.endsWith(".py") -> "text/x-python"
        fileName.endsWith(".sh") -> "application/x-sh"
        fileName.endsWith(".js") || fileName.endsWith(".gs") ->
            "text/javascript"
        else -> "text/plain"
    }
    // Load on demand (IO + cache), then run the tap's action with
    // the text. A failed load leaves the buttons enabled to retry.
    fun withCode(action: (String) -> Unit) {
        code?.let { action(it); return }
        if (loading) return
        loading = true
        loadFailed = false
        scope.launch {
            val loaded = CodeAssetCache.load(context.assets, assetName)
            loading = false
            if (loaded == null) {
                loadFailed = true
            } else {
                code = loaded
                action(loaded)
            }
        }
    }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mimeType),
    ) { uri ->
        if (uri != null) {
            val text = code
            if (text != null) {
                scope.launch {
                    saved = withContext(Dispatchers.IO) {
                        runCatching {
                            context.contentResolver
                                .openOutputStream(uri)?.use {
                                    it.write(text.toByteArray())
                                } != null
                        }.getOrDefault(false)
                    }
                }
            }
        }
    }
    // Line/byte counts and preview lines derived once per loaded
    // text, not from the full string on every recomposition.
    val meta = remember(code) {
        code?.let { "${it.count { ch -> ch == '\n' } + 1} lines · " +
            "${it.toByteArray().size / 1024} KB" }
    }
    val previewLines = remember(code, expanded) {
        if (expanded) code?.lines() ?: emptyList() else emptyList()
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
            when {
                loading -> CircularProgressIndicator(
                    Modifier.size(16.dp),
                )
                loadFailed -> SmallChip("Could not load — tap to retry")
                meta != null -> SmallChip(meta)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    shape = PillShape,
                    enabled = !loading,
                    onClick = {
                        withCode {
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
                    enabled = !loading,
                    onClick = {
                        if (expanded) {
                            expanded = false
                        } else {
                            withCode { expanded = true }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(if (expanded) "Hide" else "View") }
            }
            OutlinedButton(
                shape = PillShape,
                enabled = !loading,
                onClick = {
                    withCode { saveLauncher.launch(fileName) }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                androidx.compose.material3.Icon(
                    Icons.Outlined.Download, null,
                    Modifier.size(16.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text(if (saved) "Saved" else "Save file")
            }
            AnimatedVisibility(
                visible = expanded && code != null,
                enter = fadeIn(tween(durationMillis = 250)) +
                    expandVertically(tween(durationMillis = 250)),
                exit = fadeOut(tween(durationMillis = 180)) +
                    shrinkVertically(tween(durationMillis = 180)),
            ) {
                // Lazy lines: a single Text of the whole file
                // (worker.js is ~3k lines) lays out every line up
                // front; only visible lines compose here.
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp),
                ) {
                    items(previewLines) { line ->
                        Text(
                            line.ifEmpty { " " },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}
