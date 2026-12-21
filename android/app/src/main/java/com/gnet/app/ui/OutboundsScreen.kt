package com.gnet.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.gnet.app.core.OutboundApi
import com.gnet.app.data.DomainRule
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.Outbound
import com.gnet.app.data.RemoteOutbound
import org.json.JSONObject

/**
 * Outbound management: definitions live in Cloudflare KV, managed via the
 * Worker API (through Apps Script by default). Secrets return masked.
 * The "current outbound" selected here (and on Home) is the `o` id sent
 * in relay envelopes; per-domain rules override it.
 */
@Composable
fun OutboundsScreen(vm: GNetViewModel, settings: GNetSettings) {
    val remote by vm.remoteOutbounds.collectAsState()
    val syncState by vm.syncState.collectAsState()
    val busy by vm.busy.collectAsState()
    val tests by vm.outboundTests.collectAsState()

    var editing by remember { mutableStateOf<RemoteOutbound?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var showRule by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<RemoteOutbound?>(null) }

    LaunchedEffect(Unit) {
        if (remote == null && settings.adminKey.isNotBlank()) vm.refreshOutbounds()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── Current outbound ─────────────────────────────────────────────
        SectionTitle("Current outbound")
        Text(
            "Live traffic exits through this outbound (per-domain rules below override it).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        var selectorMenu by remember { mutableStateOf(false) }
        Box {
            Button(onClick = { selectorMenu = true }, Modifier.fillMaxWidth()) {
                val current = settings.outbounds
                    .firstOrNull { it.id == settings.selectedOutboundId }
                Text(current?.label ?: settings.selectedOutboundId)
            }
            DropdownMenu(selectorMenu, onDismissRequest = { selectorMenu = false }) {
                settings.outbounds.forEach { outbound ->
                    DropdownMenuItem(
                        text = { Text("${outbound.label}  (${outbound.id})") },
                        leadingIcon = {
                            Icon(
                                if (settings.selectedOutboundId == outbound.id)
                                    Icons.Filled.CheckCircle
                                else Icons.Filled.RadioButtonUnchecked,
                                null,
                            )
                        },
                        onClick = {
                            vm.update { it.copy(selectedOutboundId = outbound.id) }
                            selectorMenu = false
                        },
                    )
                }
            }
        }

        // ── KV sync ──────────────────────────────────────────────────────
        SectionTitle("Outbounds in Cloudflare KV")
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { vm.refreshOutbounds() },
                enabled = busy == null,
            ) {
                if (busy != null) {
                    CircularProgressIndicator(Modifier.size(16.dp))
                } else {
                    Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
                }
                Spacer(Modifier.size(6.dp))
                Text("Sync")
            }
            Text(
                when {
                    settings.adminKey.isBlank() ->
                        "Set the admin key in Settings to manage outbounds."
                    syncState != null -> syncState!!
                    remote == null -> "Not synced yet."
                    else -> "${remote!!.size} outbound(s)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            "Managed via ${if (settings.manageViaScript) "Apps Script relay" else "direct Worker API"}. " +
                "KV is eventually consistent — changes may take ~a minute to apply everywhere.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val remoteList = remote.orEmpty()
        if (remote != null && remoteList.isEmpty()) {
            EmptyState("No outbounds in KV yet — add your first proxy below.")
        }
        remoteList.forEach { outbound ->
            val isCurrent = settings.selectedOutboundId == outbound.id
            Card(
                Modifier.fillMaxWidth(),
                colors = if (isCurrent) CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ) else CardDefaults.cardColors(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            vm.update { it.copy(selectedOutboundId = outbound.id) }
                        }) {
                            Icon(
                                if (isCurrent) Icons.Filled.CheckCircle
                                else Icons.Filled.RadioButtonUnchecked,
                                contentDescription = "Use as current outbound",
                                tint = if (isCurrent) GNetOrange
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${outbound.id} · ${outbound.type}",
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                outbound.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontFamily = FontFamily.Monospace,
                            )
                            val masked = listOfNotNull(
                                outbound.passwordMasked?.let { "password $it" },
                                outbound.uuidMasked?.let { "uuid $it" },
                            ).joinToString(" · ")
                            if (masked.isNotEmpty()) {
                                Text(
                                    masked,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(onClick = { vm.testOutbound(outbound.id) }) {
                            Icon(Icons.Filled.PlayArrow, "Test outbound")
                        }
                        IconButton(onClick = { editing = outbound }) {
                            Icon(Icons.Filled.Edit, "Edit outbound")
                        }
                        IconButton(onClick = { confirmDelete = outbound }) {
                            Icon(Icons.Filled.Delete, "Delete outbound")
                        }
                    }
                    tests[outbound.id]?.let { result ->
                        Text(
                            if (result.ok) {
                                "✓ reachable" +
                                    (result.status?.let { " · HTTP $it" } ?: "") +
                                    (result.ms?.let { " · $it ms" } ?: "")
                            } else {
                                "✗ ${result.error ?: "test failed"}" +
                                    (result.ms?.let { " · $it ms" } ?: "")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (result.ok) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 48.dp),
                        )
                    }
                }
            }
        }

        Button(
            onClick = { showAdd = true },
            enabled = settings.adminKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Add, null); Spacer(Modifier.size(6.dp))
            Text("Add outbound")
        }

        // ── Local-only entries ───────────────────────────────────────────
        val localOnly = settings.outbounds.filter { local ->
            remoteList.none { it.id == local.id }
        }
        if (localOnly.isNotEmpty()) {
            SectionTitle("Local")
            localOnly.forEach { outbound ->
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            vm.update { it.copy(selectedOutboundId = outbound.id) }
                        }) {
                            Icon(
                                if (settings.selectedOutboundId == outbound.id)
                                    Icons.Filled.CheckCircle
                                else Icons.Filled.RadioButtonUnchecked,
                                contentDescription = "Use as current outbound",
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(outbound.label, fontWeight = FontWeight.SemiBold)
                            Text(
                                outbound.id +
                                    if (outbound.inlineJson != null) " · inline JSON" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        if (outbound.id != "direct") {
                            IconButton(onClick = {
                                vm.update {
                                    it.copy(
                                        outbounds = it.outbounds - outbound,
                                        selectedOutboundId =
                                            if (it.selectedOutboundId == outbound.id) "direct"
                                            else it.selectedOutboundId,
                                    )
                                }
                            }) { Icon(Icons.Filled.Delete, "Delete") }
                        }
                    }
                }
            }
            AddLocalOutbound(vm)
        }

        // ── Per-domain rules ─────────────────────────────────────────────
        SectionTitle("Per-domain rules")
        Text(
            "First matching rule wins over the current outbound.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (settings.domainRules.isEmpty()) {
            EmptyState("No rules — everything uses the current outbound.")
        }
        settings.domainRules.forEach { rule ->
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(rule.pattern, fontFamily = FontFamily.Monospace)
                        Text(
                            "→ ${rule.outboundId}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = {
                        vm.update { it.copy(domainRules = it.domainRules - rule) }
                    }) { Icon(Icons.Filled.Delete, "Delete rule") }
                }
            }
        }
        OutlinedButton(onClick = { showRule = true }, Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, null); Spacer(Modifier.size(6.dp))
            Text("Add domain rule")
        }
        Spacer(Modifier.size(24.dp))
    }

    if (showAdd || editing != null) {
        OutboundFormDialog(
            existing = editing,
            onDismiss = { showAdd = false; editing = null },
            onSave = { data ->
                vm.upsertOutbound(data) { ok ->
                    if (ok) { showAdd = false; editing = null }
                }
            },
        )
    }

    confirmDelete?.let { outbound ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete outbound?") },
            text = {
                Text(
                    "'${outbound.id}' will be removed from Cloudflare KV. " +
                        "This may take ~a minute to apply everywhere.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    vm.deleteOutbound(outbound.id)
                    confirmDelete = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("Cancel") }
            },
        )
    }

    if (showRule) {
        var pattern by remember { mutableStateOf("") }
        var outboundId by remember { mutableStateOf(settings.selectedOutboundId) }
        var menu by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showRule = false },
            title = { Text("Add domain rule") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        pattern, { pattern = it },
                        label = { Text("Domain (e.g. chatgpt.com)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Box {
                        OutlinedButton(onClick = { menu = true }) {
                            Text("Outbound: $outboundId")
                        }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            settings.outbounds.forEach { o ->
                                DropdownMenuItem(
                                    text = { Text("${o.label} (${o.id})") },
                                    onClick = { outboundId = o.id; menu = false },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = pattern.isNotBlank(),
                    onClick = {
                        vm.update {
                            it.copy(
                                domainRules = it.domainRules +
                                    DomainRule(pattern.trim(), outboundId),
                            )
                        }
                        showRule = false
                    },
                ) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { showRule = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun AddLocalOutbound(vm: GNetViewModel) {
    var show by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { show = true }, Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Add, null); Spacer(Modifier.size(6.dp))
        Text("Add local inline outbound (advanced)")
    }
    if (show) {
        var id by remember { mutableStateOf("") }
        var inline by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text("Local inline outbound") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        id, { id = it }, label = { Text("ID") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        inline, { inline = it },
                        label = { Text("Inline outbound JSON") },
                        supportingText = {
                            Text("Sent through Google — KV outbounds are preferred.")
                        },
                        modifier = Modifier.fillMaxWidth(), minLines = 2,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = id.isNotBlank() && inline.isNotBlank(),
                    onClick = {
                        vm.update {
                            it.copy(
                                outbounds = it.outbounds +
                                    Outbound(id.trim(), id.trim(), inline.trim()),
                            )
                        }
                        show = false
                    },
                ) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { show = false }) { Text("Cancel") }
            },
        )
    }
}

/** Add/edit form per outbound type, with vless:// link import. */
@Composable
private fun OutboundFormDialog(
    existing: RemoteOutbound?,
    onDismiss: () -> Unit,
    onSave: (JSONObject) -> Unit,
) {
    var type by remember { mutableStateOf(existing?.type ?: "socks5") }
    var id by remember { mutableStateOf(existing?.id ?: "") }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf(existing?.port?.toString() ?: "") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var password by remember { mutableStateOf("") }
    var url by remember { mutableStateOf(existing?.url ?: "") }
    var uuid by remember { mutableStateOf("") }
    var vlessLink by remember { mutableStateOf("") }
    var linkError by remember { mutableStateOf<String?>(null) }

    val types = listOf("socks5", "http-proxy", "vless-ws", "direct")
    val valid = id.isNotBlank() && when (type) {
        "vless-ws" -> url.isNotBlank() && (uuid.isNotBlank() || existing != null)
        "direct" -> true
        else -> host.isNotBlank() && port.toIntOrNull() in 1..65535
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add outbound" else "Edit outbound") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    types.forEach { t ->
                        FilterChip(
                            selected = type == t,
                            onClick = { type = t },
                            label = { Text(t) },
                        )
                    }
                }
                OutlinedTextField(
                    id, { id = it },
                    label = { Text("ID") },
                    supportingText = { Text("Sent as `o` in relay envelopes.") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    enabled = existing == null,
                )

                when (type) {
                    "http-proxy", "socks5" -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                host, { host = it }, label = { Text("Host") },
                                singleLine = true, modifier = Modifier.weight(2f),
                            )
                            OutlinedTextField(
                                port, { port = it.filter(Char::isDigit) },
                                label = { Text("Port") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        OutlinedTextField(
                            username, { username = it },
                            label = { Text("Username (optional)") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            password, { password = it },
                            label = {
                                Text(
                                    if (existing?.passwordMasked != null)
                                        "Password (stored: ${existing.passwordMasked})"
                                    else "Password (optional)",
                                )
                            },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    "vless-ws" -> {
                        OutlinedTextField(
                            vlessLink, { vlessLink = it },
                            label = { Text("Paste vless:// link to import") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            onClick = {
                                val parsed = OutboundApi.parseVlessLink(vlessLink)
                                if (parsed == null) {
                                    linkError = "Could not parse that vless:// link."
                                } else {
                                    linkError = null
                                    url = parsed.first
                                    uuid = parsed.second
                                    if (id.isBlank()) {
                                        id = (parsed.third ?: "vless")
                                            .lowercase()
                                            .replace(Regex("[^a-z0-9-_]+"), "-")
                                            .trim('-')
                                            .ifBlank { "vless" }
                                    }
                                }
                            },
                            enabled = vlessLink.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Import link") }
                        linkError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(
                            url, { url = it },
                            label = { Text("WebSocket URL (https://host/path)") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            uuid, { uuid = it },
                            label = {
                                Text(
                                    if (existing?.uuidMasked != null)
                                        "UUID (stored: ${existing.uuidMasked})"
                                    else "UUID",
                                )
                            },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> Text(
                        "Direct: the Worker fetches the target itself.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (existing != null) {
                    Text(
                        "Secrets are masked by the Worker. Re-enter the " +
                            "password/UUID when editing, or leave blank to " +
                            "send an empty value.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = {
                    val data = JSONObject().apply {
                        put("id", id.trim())
                        put("type", type)
                        when (type) {
                            "http-proxy", "socks5" -> {
                                put("host", host.trim())
                                put("port", port.toIntOrNull() ?: 0)
                                if (username.isNotBlank()) put("username", username.trim())
                                if (password.isNotEmpty()) put("password", password)
                            }
                            "vless-ws" -> {
                                put("url", url.trim())
                                if (uuid.isNotBlank()) put("uuid", uuid.trim())
                            }
                        }
                    }
                    onSave(data)
                },
            ) { Text("Save to KV") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
