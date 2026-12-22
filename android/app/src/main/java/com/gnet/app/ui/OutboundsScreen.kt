package com.gnet.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.gnet.app.core.OutboundApi
import com.gnet.app.core.OutboundTestResult
import com.gnet.app.data.DomainRule
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.Outbound
import com.gnet.app.data.RemoteOutbound
import com.gnet.app.data.SCRIPT_DIRECT_ID
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

private val FieldShape = RoundedCornerShape(14.dp)

/**
 * Outbound management: definitions live in Cloudflare KV, managed via the
 * Worker API (through Apps Script by default). Secrets return masked.
 * The "current outbound" selected here (and on the VPN tab) is the `o` id
 * sent in relay envelopes; per-domain rules override it.
 */
@Composable
fun OutboundsScreen(
    vm: GNetViewModel,
    settings: GNetSettings,
    embedded: Boolean = false,
) {
    val remote by vm.remoteOutbounds.collectAsState()
    val syncState by vm.syncState.collectAsState()
    val busy by vm.busy.collectAsState()
    val tests by vm.outboundTests.collectAsState()

    var editing by remember { mutableStateOf<RemoteOutbound?>(null) }
    var duplicating by remember { mutableStateOf<RemoteOutbound?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var autoFastest by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    var showRule by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<RemoteOutbound?>(null) }

    LaunchedEffect(Unit) {
        if (remote == null && settings.adminKey.isNotBlank()) vm.refreshOutbounds()
    }

    Column(
        if (embedded) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
        },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!embedded) {
            PageHeader(
                "Outbounds",
                "Manage the routes available to G-net.",
            )
        }

        // Sync card.
        RelayCard(containerColor = MaterialTheme.colorScheme.secondaryContainer) {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(
                        Icons.Outlined.Sync,
                        containerColor = MaterialTheme.colorScheme.surface
                            .copy(alpha = 0.55f),
                    )
                    Column {
                        Text(
                            "Outbound sync",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            when {
                                settings.adminKey.isBlank() ->
                                    "Set the admin key in Settings to manage outbounds."
                                syncState != null -> syncState!!
                                remote == null -> "Not synced yet"
                                else -> "${remote!!.size} outbound(s) in Cloudflare KV"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { vm.refreshOutbounds() },
                        enabled = busy == null,
                        shape = PillShape,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        if (busy != null) {
                            CircularProgressIndicator(
                                Modifier.size(16.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(Icons.Outlined.Sync, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.size(8.dp))
                        Text("Sync", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = { showAdd = true },
                        enabled = settings.adminKey.isNotBlank(),
                        shape = PillShape,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Add outbound", fontWeight = FontWeight.SemiBold)
                    }
                }
                // Remote (KV) ids only: the built-in Apps Script direct
                // route is deliberately excluded from Test all and
                // Use fastest (it has no Worker route to compare).
                val remoteIds = remote.orEmpty().map { it.id }
                val fastestId = tests.entries
                    .filter { it.value.ok && it.key in remoteIds }
                    .minByOrNull { it.value.ms ?: Long.MAX_VALUE }?.key
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            vm.testAllOutbounds(remoteIds) {
                                if (autoFastest) {
                                    val best = vm.outboundTests.value.entries
                                        .filter {
                                            it.value.ok && it.key in remoteIds
                                        }
                                        .minByOrNull {
                                            it.value.ms ?: Long.MAX_VALUE
                                        }?.key
                                    if (best != null) {
                                        vm.update {
                                            it.copy(selectedOutboundId = best)
                                        }
                                    }
                                }
                            }
                        },
                        enabled = busy == null && remoteIds.isNotEmpty(),
                        shape = PillShape,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Icon(
                            Icons.Outlined.PlayArrow, null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text("Test all", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = {
                            if (fastestId != null) {
                                vm.update {
                                    it.copy(selectedOutboundId = fastestId)
                                }
                            }
                        },
                        enabled = fastestId != null,
                        shape = PillShape,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Text(
                            if (fastestId != null) {
                                "Use fastest ($fastestId)"
                            } else {
                                "Use fastest"
                            },
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Auto-select fastest after Test all",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = autoFastest,
                        onCheckedChange = { autoFastest = it },
                    )
                }
            }
        }
        Text(
            "Managed via ${if (settings.manageViaScript) "Apps Script relay" else "direct Worker API"}. " +
                "KV is eventually consistent — changes may take ~a minute " +
                "to apply everywhere.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Saved outbounds: built-in Apps Script direct pinned on top,
        // then the Cloudflare KV routes.
        SectionLabel("Saved outbounds")
        val remoteList = remote.orEmpty()
        RelayCard(containerColor = MaterialTheme.colorScheme.surface) {
            Column {
                if (remoteList.none { it.id == "direct" }) {
                    DirectRow(
                        vm = vm,
                        settings = settings,
                        test = tests["direct"],
                    )
                    HorizontalDivider(
                        Modifier.padding(start = 70.dp, end = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                ScriptDirectRow(
                    vm = vm,
                    settings = settings,
                    test = tests[SCRIPT_DIRECT_ID],
                )
                remoteList.forEachIndexed { index, outbound ->
                        val isCurrent =
                            settings.selectedOutboundId == outbound.id
                        HorizontalDivider(
                            Modifier.padding(start = 70.dp, end = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        AnimatedAppear(
                            delayMillis = (index * 40).coerceAtMost(240),
                        ) {
                        Column(
                            Modifier.clickable {
                                vm.update {
                                    it.copy(selectedOutboundId = outbound.id)
                                }
                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                IconCircle(Icons.Outlined.Public)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        outbound.id,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${outbound.type} · ${outbound.summary}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val masked = listOfNotNull(
                                        outbound.passwordMasked
                                            ?.let { "password $it" },
                                        outbound.uuidMasked?.let { "uuid $it" },
                                    ).joinToString(" · ")
                                    if (masked.isNotEmpty()) {
                                        Text(
                                            masked,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme
                                                .onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                tests[outbound.id]?.let { result ->
                                    LatencyChip(result.ok, result.ms)
                                }
                                if (isCurrent) {
                                    Row(
                                        verticalAlignment =
                                            Alignment.CenterVertically,
                                        horizontalArrangement =
                                            Arrangement.spacedBy(2.dp),
                                    ) {
                                        Icon(
                                            Icons.Outlined.Check, null,
                                            Modifier.size(14.dp),
                                            tint = MaterialTheme.colorScheme
                                                .primary,
                                        )
                                        SmallChip("Selected")
                                    }
                                }
                                var menu by remember(outbound.id) {
                                    mutableStateOf(false)
                                }
                                Box {
                                    IconButton(onClick = { menu = true }) {
                                        Icon(
                                            Icons.Outlined.MoreVert,
                                            "Outbound options",
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menu,
                                        onDismissRequest = { menu = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Use") },
                                            onClick = {
                                                vm.update {
                                                    it.copy(
                                                        selectedOutboundId =
                                                            outbound.id,
                                                    )
                                                }
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Test") },
                                            onClick = {
                                                vm.testOutbound(outbound.id)
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Edit") },
                                            onClick = {
                                                editing = outbound
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Copy ID") },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.ContentCopy,
                                                    null, Modifier.size(18.dp),
                                                )
                                            },
                                            onClick = {
                                                clipboard.setText(
                                                    AnnotatedString(outbound.id),
                                                )
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Duplicate") },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Edit,
                                                    null, Modifier.size(18.dp),
                                                )
                                            },
                                            onClick = {
                                                duplicating = outbound.copy(
                                                    id = outbound.id + "-copy",
                                                    passwordMasked = null,
                                                    uuidMasked = null,
                                                )
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete") },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Delete,
                                                    null, Modifier.size(18.dp),
                                                )
                                            },
                                            onClick = {
                                                confirmDelete = outbound
                                                menu = false
                                            },
                                        )
                                    }
                                }
                            }
                            tests[outbound.id]?.let { result ->
                                Text(
                                    if (result.ok) {
                                        "Reachable" +
                                            (result.status?.let { " · HTTP $it" }
                                                ?: "") +
                                            (result.ms?.let { " · $it ms" } ?: "")
                                    } else {
                                        "Failed: ${result.error ?: "test failed"}" +
                                            (result.ms?.let { " · $it ms" } ?: "")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (result.ok) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                    modifier = Modifier.padding(start = 54.dp),
                                )
                            }
                        }
                        }
                    }
            }
        }
        if (remote == null) {
            EmptyState("Not synced yet — tap Sync to load outbounds from KV.")
        } else if (remoteList.isEmpty()) {
            EmptyState("No outbounds in KV yet — add your first proxy above.")
        }
        InfoBanner(
            "Choose an outbound on the VPN tab. Apps Script direct " +
                "needs no Worker — Google fetches the target itself.",
        )

        // Local-only entries.
        // script-direct is pinned under Saved outbounds, never local.
        val localOnly = settings.outbounds.filter { local ->
            local.id != SCRIPT_DIRECT_ID && local.id != "direct" &&
                remoteList.none { it.id == local.id }
        }
        if (localOnly.isNotEmpty()) {
            SectionLabel("Local")
            RelayCard(containerColor = MaterialTheme.colorScheme.surface) {
                Column {
                    localOnly.forEachIndexed { index, outbound ->
                        AnimatedAppear(
                            delayMillis = (index * 40).coerceAtMost(240),
                        ) {
                        Row(
                            Modifier.clickable {
                                vm.update {
                                    it.copy(selectedOutboundId = outbound.id)
                                }
                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IconCircle(Icons.Outlined.Public)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    outbound.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    outbound.id +
                                        if (outbound.inlineJson != null) {
                                            " · inline JSON"
                                        } else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (settings.selectedOutboundId == outbound.id) {
                                SmallChip("Selected")
                            }
                            if (outbound.id != "direct") {
                                var menu by remember(outbound.id) {
                                    mutableStateOf(false)
                                }
                                Box {
                                    IconButton(onClick = { menu = true }) {
                                        Icon(
                                            Icons.Outlined.MoreVert,
                                            "Outbound options",
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menu,
                                        onDismissRequest = { menu = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Use") },
                                            onClick = {
                                                vm.update {
                                                    it.copy(
                                                        selectedOutboundId =
                                                            outbound.id,
                                                    )
                                                }
                                                menu = false
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete") },
                                            onClick = {
                                                vm.update {
                                                    it.copy(
                                                        outbounds =
                                                            it.outbounds - outbound,
                                                        selectedOutboundId =
                                                            if (it.selectedOutboundId ==
                                                                outbound.id
                                                            ) {
                                                                "direct"
                                                            } else {
                                                                it.selectedOutboundId
                                                            },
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
                        if (index != localOnly.lastIndex) {
                            HorizontalDivider(
                                Modifier.padding(start = 70.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                }
            }
            AddLocalOutbound(vm)
        }

        // Per-domain rules.
        SectionLabel("Per-domain rules")
        Text(
            "First matching rule wins over the current outbound.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (settings.domainRules.isEmpty()) {
            EmptyState("No rules — everything uses the current outbound.")
        } else {
            RelayCard(containerColor = MaterialTheme.colorScheme.surface) {
                Column {
                    settings.domainRules.forEachIndexed { index, rule ->
                        AnimatedAppear(
                            delayMillis = (index * 40).coerceAtMost(240),
                        ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IconCircle(Icons.Outlined.Public)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    rule.pattern,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "→ " +
                                        settings.outboundLabel(
                                            rule.outboundId,
                                        ) +
                                        if (rule.outboundId ==
                                            SCRIPT_DIRECT_ID
                                        ) {
                                            " · No Worker · Google egress"
                                        } else {
                                            " (${rule.outboundId})"
                                        },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            var menu by remember(rule.pattern) {
                                mutableStateOf(false)
                            }
                            Box {
                                IconButton(onClick = { menu = true }) {
                                    Icon(Icons.Outlined.MoreVert, "Rule options")
                                }
                                DropdownMenu(
                                    expanded = menu,
                                    onDismissRequest = { menu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Delete") },
                                        onClick = {
                                            vm.update {
                                                it.copy(
                                                    domainRules =
                                                        it.domainRules - rule,
                                                )
                                            }
                                            menu = false
                                        },
                                    )
                                }
                            }
                        }
                        }
                        if (index != settings.domainRules.lastIndex) {
                            HorizontalDivider(
                                Modifier.padding(start = 70.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                }
            }
        }
        OutlinedButton(
            onClick = { showRule = true },
            shape = PillShape,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text("Add domain rule", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(16.dp))
    }

    if (showAdd || editing != null || duplicating != null) {
        OutboundFormDialog(
            existing = editing ?: duplicating,
            isDuplicate = duplicating != null,
            onDismiss = {
                showAdd = false; editing = null; duplicating = null
            },
            onSave = { data ->
                vm.upsertOutbound(data) { ok ->
                    if (ok) {
                        showAdd = false; editing = null; duplicating = null
                    }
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
                Button(
                    shape = PillShape,
                    onClick = {
                        vm.deleteOutbound(outbound.id)
                        confirmDelete = null
                    },
                ) { Text("Delete") }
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
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Box {
                        OutlinedButton(
                            onClick = { menu = true },
                            shape = PillShape,
                        ) {
                            Text(
                                "Outbound: " +
                                    settings.outboundLabel(outboundId),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            settings.selectorOutbounds().forEach { o ->
                                val selected = o.id == outboundId
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                settings.outboundLabel(o.id),
                                                maxLines = 1,
                                                overflow =
                                                    TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (o.id ==
                                                    SCRIPT_DIRECT_ID
                                                ) {
                                                    "No Worker · " +
                                                        "Google egress"
                                                } else {
                                                    o.id
                                                },
                                                style = MaterialTheme
                                                    .typography.bodySmall,
                                                color = MaterialTheme
                                                    .colorScheme
                                                    .onSurfaceVariant,
                                                maxLines = 1,
                                                overflow =
                                                    TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.Check,
                                            contentDescription =
                                                if (selected) {
                                                    "Selected"
                                                } else {
                                                    null
                                                },
                                            modifier = Modifier.size(18.dp)
                                                .alpha(
                                                    if (selected) 1f else 0f,
                                                ),
                                            tint = MaterialTheme.colorScheme
                                                .primary,
                                        )
                                    },
                                    onClick = {
                                        outboundId = o.id
                                        menu = false
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    shape = PillShape,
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


/** Pinned built-in route: Worker fetch() direct. Always shown, even
 *  before/without KV sync (v0.6.x bug hid it after sync). */
@Composable
private fun DirectRow(
    vm: GNetViewModel,
    settings: GNetSettings,
    test: OutboundTestResult?,
) {
    val isCurrent = settings.selectedOutboundId == "direct"
    AnimatedAppear {
        Column(
            Modifier.clickable {
                vm.update { it.copy(selectedOutboundId = "direct") }
            }.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconCircle(Icons.Outlined.Public)
                Column(Modifier.weight(1f)) {
                    Text(
                        "direct",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "direct · Worker fetch · built-in",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                test?.let { result -> LatencyChip(result.ok, result.ms) }
                if (isCurrent) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Check, null,
                            Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        SmallChip("Selected")
                    }
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            "Direct outbound options",
                        )
                    }
                    DropdownMenu(
                        expanded = menu,
                        onDismissRequest = { menu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Use") },
                            onClick = {
                                vm.update {
                                    it.copy(selectedOutboundId = "direct")
                                }
                                menu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Test") },
                            onClick = {
                                vm.testOutbound("direct")
                                menu = false
                            },
                        )
                    }
                }
            }
            test?.let { result ->
                Text(
                    if (result.ok) {
                        "Reachable" +
                            (result.status?.let { " · HTTP $it" } ?: "") +
                            (result.ms?.let { " · $it ms" } ?: "")
                    } else {
                        "Failed: ${result.error ?: "test failed"}" +
                            (result.ms?.let { " · $it ms" } ?: "")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (result.ok) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 54.dp),
                )
            }
        }
    }
}

/** Pinned built-in route: Apps Script fetches the target itself
 *  (UrlFetchApp), bypassing the Worker. Selectable and testable, but
 *  not editable/deletable, and excluded from Test all / Use fastest. */
@Composable
private fun ScriptDirectRow(
    vm: GNetViewModel,
    settings: GNetSettings,
    test: OutboundTestResult?,
) {
    val isCurrent = settings.selectedOutboundId == SCRIPT_DIRECT_ID
    AnimatedAppear {
        Column(
            Modifier.clickable {
                vm.update { it.copy(selectedOutboundId = SCRIPT_DIRECT_ID) }
            }.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconCircle(Icons.Outlined.Public)
                Column(Modifier.weight(1f)) {
                    Text(
                        "Apps Script direct",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "No Worker · Google egress · built-in",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                test?.let { result -> LatencyChip(result.ok, result.ms) }
                if (isCurrent) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Check, null,
                            Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        SmallChip("Selected")
                    }
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            "Apps Script direct options",
                        )
                    }
                    DropdownMenu(
                        expanded = menu,
                        onDismissRequest = { menu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Use") },
                            onClick = {
                                vm.update {
                                    it.copy(
                                        selectedOutboundId =
                                            SCRIPT_DIRECT_ID,
                                    )
                                }
                                menu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Test") },
                            onClick = {
                                vm.testOutbound(SCRIPT_DIRECT_ID)
                                menu = false
                            },
                        )
                    }
                }
            }
            test?.let { result ->
                Text(
                    if (result.ok) {
                        "Reachable" +
                            (result.status?.let { " · HTTP $it" } ?: "") +
                            (result.ms?.let { " · $it ms" } ?: "")
                    } else {
                        "Failed: ${result.error ?: "test failed"}" +
                            (result.ms?.let { " · $it ms" } ?: "")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (result.ok) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 54.dp),
                )
            }
        }
    }
}

@Composable
private fun AddLocalOutbound(vm: GNetViewModel) {
    var show by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { show = true },
        shape = PillShape,
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text(
            "Add local inline outbound (advanced)",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
                        singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        inline, { inline = it },
                        label = { Text("Inline outbound JSON") },
                        supportingText = {
                            Text("Sent through Google — KV outbounds are preferred.")
                        },
                        shape = FieldShape,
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutboundFormDialog(
    existing: RemoteOutbound?,
    onDismiss: () -> Unit,
    onSave: (JSONObject) -> Unit,
    isDuplicate: Boolean = false,
) {
    var type by remember { mutableStateOf(existing?.type ?: "socks5") }
    var id by remember { mutableStateOf(existing?.id ?: "") }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf(existing?.port?.toString() ?: "") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var password by remember { mutableStateOf("") }
    var url by remember { mutableStateOf(existing?.url ?: "") }
    var address by remember { mutableStateOf(existing?.address ?: "") }
    var uuid by remember { mutableStateOf("") }
    var pasteLink by remember { mutableStateOf("") }
    var linkError by remember { mutableStateOf<String?>(null) }

    val types = listOf(
        "socks5" to "SOCKS5",
        "http-proxy" to "HTTP proxy",
        "vless-ws" to "VLESS WS",
        "direct" to "Direct",
    )
    val valid = id.isNotBlank() && when (type) {
        "vless-ws" -> url.isNotBlank() &&
            (uuid.isNotBlank() || (existing != null && !isDuplicate))
        "direct" -> true
        else -> host.isNotBlank() && port.toIntOrNull() in 1..65535
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when {
                    existing == null -> "Add outbound"
                    isDuplicate -> "Duplicate outbound"
                    else -> "Edit outbound"
                },
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // FlowRow: a plain Row squeezed "Direct" vertical.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    types.forEach { (t, label) ->
                        FilterChip(
                            selected = type == t,
                            onClick = { type = t },
                            label = { Text(label, maxLines = 1) },
                            shape = PillShape,
                        )
                    }
                }
                OutlinedTextField(
                    id, { id = it },
                    label = { Text("ID") },
                    supportingText = { Text("Sent as `o` in relay envelopes.") },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = existing == null || isDuplicate,
                )
                OutlinedTextField(
                    pasteLink, { pasteLink = it },
                    label = { Text("Paste link (vless://, socks5://, http://)") },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = {
                        val parsed = parseProxyLink(pasteLink)
                        if (parsed == null) {
                            linkError = "Could not parse that link. Supported: " +
                                "vless://, socks5://, http://, https://"
                        } else {
                            linkError = null
                            type = parsed.type
                            parsed.host?.let { host = it }
                            parsed.port?.let { port = it.toString() }
                            parsed.username?.let { username = it }
                            parsed.password?.let { password = it }
                            parsed.url?.let { url = it }
                            parsed.uuid?.let { uuid = it }
                            parsed.address?.let { address = it }
                            if (id.isBlank() || isDuplicate) {
                                parsed.name?.let { id = slugifyId(it) }
                            }
                        }
                    },
                    enabled = pasteLink.isNotBlank(),
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Import link") }
                linkError?.let {
                    Text(
                        it, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                when (type) {
                    "http-proxy", "socks5" -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                host, { host = it }, label = { Text("Host") },
                                singleLine = true, shape = FieldShape,
                                modifier = Modifier.weight(2f),
                            )
                            OutlinedTextField(
                                port, { port = it.filter(Char::isDigit) },
                                label = { Text("Port") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                ),
                                shape = FieldShape,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        OutlinedTextField(
                            username, { username = it },
                            label = { Text("Username (optional)") },
                            singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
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
                            url, { url = it },
                            label = { Text("WebSocket URL (wss://host/path)") },
                            singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            address, { address = it },
                            label = { Text("Link address (optional, display only)") },
                            singleLine = true, shape = FieldShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            host, { host = it },
                            label = { Text("Host header (optional, from link host/sni)") },
                            singleLine = true, shape = FieldShape,
                            modifier = Modifier.fillMaxWidth(),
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
                            singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> Text(
                        "Direct: the Worker fetches the target itself.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (existing != null && !isDuplicate) {
                    Text(
                        "Secrets are masked by the Worker. Leave the " +
                            "password/UUID blank when editing to keep the " +
                            "stored value, or type a new one to replace it.",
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
                                put(
                                    "url",
                                    url.trim()
                                        .replaceFirst("https://", "wss://")
                                        .replaceFirst("http://", "ws://"),
                                )
                                if (host.isNotBlank()) put("host", host.trim())
                                if (address.isNotBlank()) put("address", address.trim())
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


private data class ParsedProxyLink(
    val type: String,
    val host: String? = null,
    val port: Int? = null,
    val username: String? = null,
    val password: String? = null,
    val url: String? = null,
    val uuid: String? = null,
    val name: String? = null,
    val address: String? = null,
)

private fun slugifyId(name: String): String = name.lowercase()
    .replace(Regex("[^a-z0-9-_]+"), "-")
    .trim('-')
    .ifBlank { "outbound" }

/** Parse vless://, socks5://[user:pass@]host:port, http(s):// proxy links. */
private fun parseProxyLink(link: String): ParsedProxyLink? {
    val trimmed = link.trim()
    if (trimmed.startsWith("vless://", ignoreCase = true)) {
        val parsed = OutboundApi.parseVlessLink(trimmed) ?: return null
        return ParsedProxyLink(
            type = "vless-ws",
            host = parsed.host,
            url = parsed.url,
            uuid = parsed.uuid,
            name = parsed.name,
            address = parsed.address,
        )
    }
    return runCatching {
        val uri = URI(trimmed)
        val type = when (uri.scheme?.lowercase()) {
            "socks5", "socks" -> "socks5"
            "http", "https" -> "http-proxy"
            else -> return null
        }
        val host = uri.host ?: return null
        val port = if (uri.port > 0) {
            uri.port
        } else if (type == "socks5") {
            1080
        } else if (uri.scheme.equals("https", ignoreCase = true)) {
            443
        } else {
            8080
        }
        val userInfo = uri.rawUserInfo?.let {
            URLDecoder.decode(it, "UTF-8")
        }
        val username = userInfo?.substringBefore(':')?.ifBlank { null }
        val password = userInfo
            ?.substringAfter(':', "")
            ?.ifBlank { null }
        val name = uri.fragment?.let {
            runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull()
        }
        ParsedProxyLink(
            type = type,
            host = host,
            port = port,
            username = username,
            password = password,
            name = name,
        )
    }.getOrNull()
}
