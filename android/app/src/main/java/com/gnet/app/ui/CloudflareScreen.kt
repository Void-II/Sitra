package com.gnet.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.core.CloudflareApi
import com.gnet.app.data.CfAccount
import com.gnet.app.data.LogStore
import com.gnet.app.data.UtilityAccounts
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Utilities -> Cloudflare: manage Workers, KV, D1, bindings/secrets
 * and domains with a saved API token (multi-account, encrypted).
 * Calls follow the utility's Use G-net switch. Scope: single-file
 * module Workers; D1 explore is tables + SQL console; secret values
 * are write-only (names listed), matching the Cloudflare API.
 */
private sealed interface CfPage {
    data object Home : CfPage
    data class Worker(val name: String) : CfPage
    data class Editor(val name: String, val initial: String) : CfPage
    data class Kv(val id: String, val title: String) : CfPage
    data class D1(val id: String, val name: String) : CfPage
}

@Composable
fun CloudflareScreen(vm: GNetViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var accounts by remember {
        mutableStateOf(UtilityAccounts.load(context))
    }
    var page by remember { mutableStateOf<CfPage>(CfPage.Home) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showAddAccount by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }

    val account = accounts.activeCf
    val api = remember(account?.id, account?.token, settings) {
        account?.takeIf { it.token.isNotBlank() }?.let {
            CloudflareApi(
                settings, it.token,
                useGnet = settings.useGnetFor("cloudflare"),
            )
        }
    }

    // System back steps one internal level (Editor -> Worker ->
    // Home); on Home this handler is disabled and App's handler
    // returns to the Utilities list (the onBack destination).
    BackHandler(enabled = page !is CfPage.Home) {
        page = when (val p = page) {
            is CfPage.Editor -> CfPage.Worker(p.name)
            else -> CfPage.Home
        }
    }

    fun run(label: String, block: suspend () -> String?) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            runCatching { block() }
                .onSuccess { notice = it }
                .onFailure {
                    error = it.message ?: "Cloudflare request failed"
                    LogStore.log("cloudflare", "$label failed: ${it.message}")
                }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (val p = page) {
                    CfPage.Home -> "Cloudflare"
                    is CfPage.Worker -> p.name
                    is CfPage.Editor -> "Edit ${p.name}"
                    is CfPage.Kv -> p.title
                    is CfPage.D1 -> p.name
                },
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(18.dp), strokeWidth = 2.dp,
                )
            }
            InfoButton(
                "Cloudflare",
                "Manage Workers, KV, D1, bindings, secrets and " +
                    "domains with an API token. Tokens are stored " +
                    "encrypted on this device. Create a token at " +
                    "dash.cloudflare.com, My Profile, API Tokens, " +
                    "with Workers Scripts, Workers KV Storage, D1 " +
                    "and Zone read permissions. Calls follow the " +
                    "Use G-net switch for this utility.",
            )
        }
        error?.let {
            Text(
                it, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        notice?.let {
            Text(
                it, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        // Account selector (multi-account): first page only,
        // never on Worker/KV/D1/Editor subpages.
        if (page is CfPage.Home) RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                var menu by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Account",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        Text(
                            account?.name?.ifBlank { "Cloudflare account" }
                                ?: "No account yet",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { menu = true },
                        )
                        DropdownMenu(
                            expanded = menu,
                            onDismissRequest = { menu = false },
                        ) {
                            accounts.cfAccounts.forEach { a ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            a.name.ifBlank {
                                                "Cloudflare account"
                                            },
                                            maxLines = 1,
                                        )
                                    },
                                    leadingIcon = {
                                        if (a.id == account?.id) {
                                            SelectedMark()
                                        } else {
                                            Spacer(Modifier.size(18.dp))
                                        }
                                    },
                                    onClick = {
                                        accounts =
                                            UtilityAccounts.update(context) {
                                                it.copy(activeCfId = a.id)
                                            }
                                        page = CfPage.Home
                                        menu = false
                                    },
                                )
                            }
                        }
                    }
                    IconButton(onClick = { showAddAccount = true }) {
                        Icon(Icons.Outlined.Add, "Add account")
                    }
                    if (account != null) {
                        IconButton(
                            onClick = { showRename = true },
                        ) {
                            Icon(
                                Icons.Outlined.Edit,
                                "Rename account",
                            )
                        }
                    }
                    if (account != null) {
                        IconButton(onClick = {
                            accounts = UtilityAccounts.update(context) {
                                val rest = it.cfAccounts
                                    .filterNot { a -> a.id == account.id }
                                it.copy(
                                    cfAccounts = rest,
                                    activeCfId =
                                        rest.firstOrNull()?.id ?: "",
                                )
                            }
                            page = CfPage.Home
                        }) {
                            Icon(Icons.Outlined.Delete, "Remove account")
                        }
                    }
                }
                if (account != null && account.accountId.isBlank()) {
                    Text(
                        "Account ID not set yet. Verify the token " +
                            "to fill it, or edit the account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val a = account ?: return@OutlinedButton
                            val client = api ?: return@OutlinedButton
                            run("verify token") {
                                client.get("/user/tokens/verify")
                                    .resultObject()
                                val list = client.get("/accounts")
                                    .resultArray()
                                val first = list.optJSONObject(0)
                                val id = first?.optString("id").orEmpty()
                                if (id.isNotBlank()) {
                                    accounts =
                                        UtilityAccounts.update(context) {
                                            it.copy(
                                                cfAccounts =
                                                    it.cfAccounts.map { x ->
                                                        if (x.id == a.id) {
                                                            x.copy(
                                                                accountId = id,
                                                                name = x.name
                                                                    .ifBlank {
                                                                        first
                                                                            .optString("name")
                                                                    },
                                                            )
                                                        } else x
                                                    },
                                            )
                                        }
                                }
                                "Token verified" +
                                    if (id.isNotBlank()) {
                                        ", account ID saved."
                                    } else {
                                        ". Add the account ID manually."
                                    }
                            }
                        },
                        enabled = !busy && api != null,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Verify token", maxLines = 1) }
                    OutlinedButton(
                        onClick = { showAddAccount = true },
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Add account", maxLines = 1) }
                }
            }
        }

        if (account == null || api == null) {
            RelayCard {
                Row(
                    Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconCircle(Icons.Outlined.Cloud)
                    Spacer(Modifier.size(12.dp))
                    Text(
                        "Add a Cloudflare API token to manage " +
                            "Workers, KV and D1 here.",
                        Modifier.weight(1f),
                    )
                }
            }
        } else when (val p = page) {
            CfPage.Home -> CfHome(
                api = api,
                accountId = account.accountId,
                busy = busy,
                run = ::run,
                open = { page = it },
                notify = { notice = it },
            )
            is CfPage.Worker -> CfWorkerDetail(
                api = api,
                accountId = account.accountId,
                name = p.name,
                busy = busy,
                run = ::run,
                open = { page = it },
                notify = { notice = it },
            )
            is CfPage.Editor -> CfEditor(
                api = api,
                accountId = account.accountId,
                name = p.name,
                initial = p.initial,
                busy = busy,
                run = ::run,
                done = { page = CfPage.Worker(p.name) },
            )
            is CfPage.Kv -> CfKvDetail(
                api = api, accountId = account.accountId,
                namespaceId = p.id, busy = busy, run = ::run,
                notify = { notice = it },
            )
            is CfPage.D1 -> CfD1Detail(
                api = api, accountId = account.accountId,
                databaseId = p.id, busy = busy, run = ::run,
                notify = { notice = it },
            )
        }
        Spacer(Modifier.height(16.dp))
    }

    if (showRename && account != null) {
        var newName by remember(account.id) {
            mutableStateOf(account.name)
        }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename account") },
            text = {
                OutlinedTextField(
                    newName, { newName = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        accounts = UtilityAccounts.update(context) {
                            it.copy(
                                cfAccounts = it.cfAccounts.map { a ->
                                    if (a.id == account.id) {
                                        a.copy(
                                            name = newName.trim(),
                                        )
                                    } else a
                                },
                            )
                        }
                        showRename = false
                    },
                    enabled = newName.isNotBlank(),
                    shape = PillShape,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    if (showAddAccount) {
        var name by remember { mutableStateOf("") }
        var token by remember { mutableStateOf("") }
        var accountId by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddAccount = false },
            title = { Text("Add Cloudflare account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        name, { name = it },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        token, { token = it },
                        label = { Text("API token") },
                        singleLine = true,
                        visualTransformation =
                            PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        accountId, { accountId = it },
                        label = { Text("Account ID (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val added = CfAccount(
                            name = name.trim(),
                            token = token.trim(),
                            accountId = accountId.trim(),
                        )
                        accounts = UtilityAccounts.update(context) {
                            it.copy(
                                cfAccounts = it.cfAccounts + added,
                                activeCfId = added.id,
                            )
                        }
                        showAddAccount = false
                        page = CfPage.Home
                    },
                    enabled = token.isNotBlank(),
                    shape = PillShape,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddAccount = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

/** Copy-to-clipboard icon with brief confirmation via [notify]. */
@Composable
private fun CopyIconButton(
    label: String,
    value: String,
    notify: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    IconButton(onClick = {
        clipboard.setText(AnnotatedString(value))
        notify("Copied $label.")
    }) {
        Icon(
            Icons.Outlined.ContentCopy, "Copy $label",
            Modifier.size(18.dp),
        )
    }
}

@Composable
private fun CfHome(
    api: CloudflareApi,
    accountId: String,
    busy: Boolean,
    run: (String, suspend () -> String?) -> Unit,
    open: (CfPage) -> Unit,
    notify: (String) -> Unit,
) {
    var workers by remember { mutableStateOf<List<String>>(emptyList()) }
    var kvNamespaces by remember {
        mutableStateOf<List<Pair<String, String>>>(emptyList())
    }
    var d1Databases by remember {
        mutableStateOf<List<Pair<String, String>>>(emptyList())
    }
    var zones by remember { mutableStateOf<List<String>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var domain by remember { mutableStateOf("") }
    var domainResult by remember { mutableStateOf<String?>(null) }
    var createKind by remember { mutableStateOf<String?>(null) }
    var createName by remember { mutableStateOf("") }
    val context = LocalContext.current

    fun refresh() {
        if (accountId.isBlank()) return
        run("list resources") {
            workers = api.get("/accounts/$accountId/workers/scripts")
                .resultArray().let { arr ->
                    List(arr.length()) {
                        arr.optJSONObject(it)?.optString("id").orEmpty()
                    }.filter { it.isNotBlank() }
                }
            kvNamespaces = api
                .get("/accounts/$accountId/storage/kv/namespaces")
                .resultArray().let { arr ->
                    List(arr.length()) {
                        val o = arr.optJSONObject(it)
                        (o?.optString("id").orEmpty()) to
                            (o?.optString("title").orEmpty())
                    }.filter { it.first.isNotBlank() }
                }
            d1Databases = api.get("/accounts/$accountId/d1/database")
                .resultArray().let { arr ->
                    List(arr.length()) {
                        val o = arr.optJSONObject(it)
                        (o?.optString("uuid").orEmpty()) to
                            (o?.optString("name").orEmpty())
                    }.filter { it.first.isNotBlank() }
                }
            loaded = true
            null
        }
    }
    LaunchedEffect(accountId) { if (accountId.isNotBlank()) refresh() }

    val uploadLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val code = runCatching {
                context.contentResolver.openInputStream(uri)
                    ?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull().orEmpty()
            val base = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.substringBefore('.')
                ?.lowercase()
                ?.replace(Regex("[^a-z0-9-]"), "-")
                ?.trim('-')
                .orEmpty()
            open(
                CfPage.Editor(
                    name = base.ifBlank { "my-worker" },
                    initial = code,
                ),
            )
        }
    }

    if (accountId.isBlank()) {
        Text(
            "Verify the token above to load the account ID, " +
                "then resources will list here.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel("Workers", Modifier.weight(1f))
        IconButton(onClick = { refresh() }, enabled = !busy) {
            Icon(Icons.Outlined.Refresh, "Refresh")
        }
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (loaded && workers.isEmpty()) {
                Text(
                    "No Workers yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            workers.forEach { name ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { open(CfPage.Worker(name)) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        name, Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SmallChip("worker")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        open(
                            CfPage.Editor(
                                "my-worker",
                                "export default {\n" +
                                    "  async fetch(request) {\n" +
                                    "    return new Response" +
                                    "(\"Hello from G-net\");\n" +
                                    "  }\n};\n",
                            ),
                        )
                    },
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Create", maxLines = 1) }
                OutlinedButton(
                    onClick = {
                        uploadLauncher.launch(arrayOf("*/*"))
                    },
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Upload file", maxLines = 1) }
            }
        }
    }

    SectionLabel("KV namespaces")
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (loaded && kvNamespaces.isEmpty()) {
                Text(
                    "No KV namespaces yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            kvNamespaces.forEach { (id, title) ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { open(CfPage.Kv(id, title)) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            title.ifBlank { id },
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            id,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    CopyIconButton("namespace ID", id, notify)
                    SmallChip("kv")
                }
            }
            OutlinedButton(
                onClick = { createKind = "kv"; createName = "" },
                shape = PillShape,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Create namespace") }
        }
    }

    SectionLabel("D1 databases")
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (loaded && d1Databases.isEmpty()) {
                Text(
                    "No D1 databases yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            d1Databases.forEach { (id, name) ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { open(CfPage.D1(id, name)) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            name.ifBlank { id },
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            id,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    CopyIconButton("database ID", id, notify)
                    SmallChip("d1")
                }
            }
            OutlinedButton(
                onClick = { createKind = "d1"; createName = "" },
                shape = PillShape,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Create database") }
        }
    }

    SectionLabel("Domains")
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
                    domain, { domain = it.trim() },
                    label = { Text("Domain") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        run("check domain") {
                            val arr = api.get(
                                "/zones?name=" +
                                    CloudflareApi.enc(domain),
                            ).resultArray()
                            val zone = arr.optJSONObject(0)
                            domainResult = if (zone == null) {
                                "$domain is not a zone on this account."
                            } else {
                                val ns = zone.optJSONArray("name_servers")
                                buildString {
                                    append(zone.optString("name"))
                                    append(" · status ")
                                    append(zone.optString("status"))
                                    append(" · plan ")
                                    append(
                                        zone.optJSONObject("plan")
                                            ?.optString("name")
                                            ?: "unknown",
                                    )
                                    if (ns != null && ns.length() > 0) {
                                        append("\nNameservers: ")
                                        append(
                                            List(ns.length()) {
                                                ns.optString(it)
                                            }.joinToString(", "),
                                        )
                                    }
                                }
                            }
                            null
                        }
                    },
                    enabled = !busy && domain.isNotBlank(),
                    shape = PillShape,
                ) { Text("Check") }
            }
            domainResult?.let { Text(it) }
            OutlinedButton(
                onClick = {
                    run("list zones") {
                        zones = api.get("/zones?per_page=50")
                            .resultArray().let { arr ->
                                List(arr.length()) {
                                    val o = arr.optJSONObject(it)
                                    o?.optString("name").orEmpty() +
                                        " · " +
                                        o?.optString("status").orEmpty()
                                }.filter { it.isNotBlank() }
                            }
                        null
                    }
                },
                enabled = !busy,
                shape = PillShape,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("List zones on account") }
            zones.forEach { Text(it, maxLines = 1) }
        }
    }

    createKind?.let { kind ->
        AlertDialog(
            onDismissRequest = { createKind = null },
            title = {
                Text(
                    if (kind == "kv") "Create KV namespace"
                    else "Create D1 database",
                )
            },
            text = {
                OutlinedTextField(
                    createName, { createName = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val name = createName.trim()
                        createKind = null
                        run("create $kind") {
                            if (kind == "kv") {
                                api.postJson(
                                    "/accounts/$accountId/storage/" +
                                        "kv/namespaces",
                                    JSONObject().put("title", name),
                                ).resultObject()
                            } else {
                                api.postJson(
                                    "/accounts/$accountId/d1/database",
                                    JSONObject().put("name", name),
                                ).resultObject()
                            }
                            refresh()
                            "Created $name."
                        }
                    },
                    enabled = createName.isNotBlank(),
                    shape = PillShape,
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { createKind = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun CfEditor(
    api: CloudflareApi,
    accountId: String,
    name: String,
    initial: String,
    busy: Boolean,
    run: (String, suspend () -> String?) -> Unit,
    done: () -> Unit,
) {
    var workerName by remember { mutableStateOf(name) }
    var code by remember { mutableStateOf(initial) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val uploadLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)
                    ?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull()
            if (text == null) {
                uploadError = "Could not read the picked file."
            } else {
                uploadError = null
                code = text
            }
        }
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                workerName, { workerName = it.trim() },
                label = { Text("Worker name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                code, { code = it },
                label = { Text("worker.js") },
                textStyle = MaterialTheme.typography.bodySmall
                    .copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 320.dp),
            )
            uploadError?.let {
                Text(
                    it, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        uploadLauncher.launch(arrayOf("*/*"))
                    },
                    enabled = !busy,
                    shape = PillShape,
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text("Upload file", maxLines = 1) }
                Button(
                    onClick = {
                        run("deploy worker") {
                            api.putWorkerScript(
                                accountId, workerName, code,
                            ).resultObject()
                            done()
                            "Deployed $workerName."
                        }
                    },
                    enabled = !busy && workerName.isNotBlank() &&
                        code.isNotBlank(),
                    shape = PillShape,
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text("Deploy", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun CfWorkerDetail(
    api: CloudflareApi,
    accountId: String,
    name: String,
    busy: Boolean,
    run: (String, suspend () -> String?) -> Unit,
    open: (CfPage) -> Unit,
    notify: (String) -> Unit,
) {
    var bindings by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var secretNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var addKind by remember { mutableStateOf<String?>(null) }
    var fieldName by remember { mutableStateOf("") }
    var fieldValue by remember { mutableStateOf("") }
    var accountSubdomain by remember { mutableStateOf("") }
    var subdomainEnabled by remember { mutableStateOf<Boolean?>(null) }
    var customDomains by remember {
        mutableStateOf<List<String>>(emptyList())
    }

    fun settingsPath() =
        "/accounts/$accountId/workers/scripts/" +
            CloudflareApi.enc(name) + "/settings"

    fun refresh() {
        run("worker settings") {
            val settings = api.get(settingsPath()).resultObject()
            val arr = settings.optJSONArray("bindings") ?: JSONArray()
            bindings = List(arr.length()) { arr.optJSONObject(it) }
                .filterNotNull()
            secretNames = runCatching {
                api.get(
                    "/accounts/$accountId/workers/scripts/" +
                        CloudflareApi.enc(name) + "/secrets",
                ).resultArray().let { a ->
                    List(a.length()) {
                        a.optJSONObject(it)?.optString("name").orEmpty()
                    }.filter { it.isNotBlank() }
                }
            }.getOrDefault(emptyList())
            // Address info is best-effort: a token without the
            // subdomain/domain permissions must not break the page.
            accountSubdomain = runCatching {
                api.accountSubdomain(accountId)
            }.getOrDefault("")
            subdomainEnabled = runCatching {
                api.scriptSubdomainEnabled(accountId, name)
            }.getOrNull()
            customDomains = runCatching {
                api.scriptCustomDomains(accountId, name)
            }.getOrDefault(emptyList())
            loaded = true
            null
        }
    }
    LaunchedEffect(name) { refresh() }

    fun saveBindings(next: List<JSONObject>, notice: String) {
        run("save bindings") {
            api.patchJson(
                settingsPath(),
                JSONObject().put(
                    "bindings",
                    JSONArray().apply { next.forEach { put(it) } },
                ),
            ).resultObject()
            refresh()
            notice
        }
    }

    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        run("fetch worker code") {
                            val code = api.get(
                                "/accounts/$accountId/workers/" +
                                    "scripts/" +
                                    CloudflareApi.enc(name),
                            ).text
                            open(CfPage.Editor(name, code))
                            null
                        }
                    },
                    enabled = !busy,
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Edit code", maxLines = 1) }
                OutlinedButton(
                    onClick = { refresh() },
                    enabled = !busy,
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Refresh", maxLines = 1) }
            }
            OutlinedButton(
                onClick = { confirmDelete = true },
                enabled = !busy,
                shape = PillShape,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Delete worker",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    SectionLabel("Address")
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val address = accountSubdomain.takeIf { it.isNotBlank() }
                ?.let { "https://$name.$it.workers.dev" }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    address ?: "workers.dev address unavailable " +
                        "(account subdomain not readable)",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = if (address != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (address != null) {
                    CopyIconButton("worker address", address, notify)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "workers.dev domain",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        when (subdomainEnabled) {
                            true -> "Enabled"
                            false -> "Disabled"
                            null -> "State unknown"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                Switch(
                    checked = subdomainEnabled == true,
                    onCheckedChange = { enabled ->
                        run("workers.dev subdomain") {
                            subdomainEnabled = api.setScriptSubdomain(
                                accountId, name, enabled,
                            )
                            if (enabled) {
                                "workers.dev domain enabled."
                            } else {
                                "workers.dev domain disabled."
                            }
                        }
                    },
                    enabled = !busy,
                )
            }
            customDomains.forEach { host ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "https://$host", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    CopyIconButton(
                        "worker address", "https://$host", notify,
                    )
                    SmallChip("domain")
                }
            }
        }
    }

    SectionLabel("Variables and bindings")
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (loaded && bindings.isEmpty()) {
                Text(
                    "No variables or bindings.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            bindings.forEach { binding ->
                val bName = binding.optString("name")
                val bType = binding.optString("type")
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            bName,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            when (bType) {
                                "plain_text" ->
                                    binding.optString("text")
                                "kv_namespace" -> "KV " +
                                    binding.optString("namespace_id")
                                "d1" -> "D1 " +
                                    binding.optString("database_id")
                                else -> bType
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SmallChip(bType.ifBlank { "binding" })
                    IconButton(onClick = {
                        saveBindings(
                            bindings.filterNot {
                                it.optString("name") == bName
                            },
                            "Removed $bName.",
                        )
                    }) {
                        Icon(Icons.Outlined.Delete, "Remove binding")
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        addKind = "var"; fieldName = ""; fieldValue = ""
                    },
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Add variable", maxLines = 1) }
                OutlinedButton(
                    onClick = {
                        addKind = "binding"
                        fieldName = ""; fieldValue = ""
                    },
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text("Add KV/D1", maxLines = 1) }
            }
        }
    }

    SectionLabel("Secrets")
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (loaded && secretNames.isEmpty()) {
                Text(
                    "No secrets. Values are write-only.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            secretNames.forEach { secret ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        secret, Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SmallChip("secret")
                    IconButton(onClick = {
                        run("delete secret") {
                            api.delete(
                                "/accounts/$accountId/workers/" +
                                    "scripts/" +
                                    CloudflareApi.enc(name) +
                                    "/secrets/" +
                                    CloudflareApi.enc(secret),
                            ).resultObject()
                            refresh()
                            "Deleted secret $secret."
                        }
                    }) {
                        Icon(Icons.Outlined.Delete, "Delete secret")
                    }
                }
            }
            OutlinedButton(
                onClick = {
                    addKind = "secret"; fieldName = ""; fieldValue = ""
                },
                shape = PillShape,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Set secret") }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete $name?") },
            text = {
                Text(
                    "The Worker and its settings are removed " +
                        "from Cloudflare. This cannot be undone.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        run("delete worker") {
                            api.delete(
                                "/accounts/$accountId/workers/" +
                                    "scripts/" +
                                    CloudflareApi.enc(name),
                            ).resultObject()
                            open(CfPage.Home)
                            "Deleted $name."
                        }
                    },
                    shape = PillShape,
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    addKind?.let { kind ->
        AlertDialog(
            onDismissRequest = { addKind = null },
            title = {
                Text(
                    when (kind) {
                        "var" -> "Set variable"
                        "secret" -> "Set secret"
                        else -> "Add KV/D1 binding"
                    },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        fieldName, { fieldName = it.trim() },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        fieldValue, { fieldValue = it },
                        label = {
                            Text(
                                when (kind) {
                                    "var" -> "Value"
                                    "secret" -> "Secret value"
                                    else -> "kv:<namespace id> or " +
                                        "d1:<database id>"
                                },
                            )
                        },
                        singleLine = kind != "var",
                        visualTransformation = if (kind == "secret") {
                            PasswordVisualTransformation()
                        } else {
                            androidx.compose.ui.text.input
                                .VisualTransformation.None
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val n = fieldName
                        val v = fieldValue
                        addKind = null
                        when (kind) {
                            "var" -> saveBindings(
                                bindings.filterNot {
                                    it.optString("name") == n
                                } + JSONObject()
                                    .put("name", n)
                                    .put("type", "plain_text")
                                    .put("text", v),
                                "Saved variable $n.",
                            )
                            "secret" -> run("set secret") {
                                api.putJson(
                                    "/accounts/$accountId/workers/" +
                                        "scripts/" +
                                        CloudflareApi.enc(name) +
                                        "/secrets",
                                    JSONObject()
                                        .put("name", n)
                                        .put("text", v)
                                        .put("type", "secret_text"),
                                ).resultObject()
                                refresh()
                                "Saved secret $n."
                            }
                            else -> {
                                val isKv = v.startsWith("kv:")
                                val id = v.substringAfter(':').trim()
                                saveBindings(
                                    bindings.filterNot {
                                        it.optString("name") == n
                                    } + JSONObject()
                                        .put("name", n)
                                        .put(
                                            "type",
                                            if (isKv) "kv_namespace"
                                            else "d1",
                                        )
                                        .put(
                                            if (isKv) "namespace_id"
                                            else "database_id",
                                            id,
                                        ),
                                    "Saved binding $n.",
                                )
                            }
                        }
                    },
                    enabled = fieldName.isNotBlank() &&
                        fieldValue.isNotBlank(),
                    shape = PillShape,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { addKind = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun CfKvDetail(
    api: CloudflareApi,
    accountId: String,
    namespaceId: String,
    busy: Boolean,
    run: (String, suspend () -> String?) -> Unit,
    notify: (String) -> Unit,
) {
    var keys by remember { mutableStateOf<List<String>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var editKey by remember { mutableStateOf<String?>(null) }
    var editValue by remember { mutableStateOf("") }
    var newKey by remember { mutableStateOf("") }
    var newValue by remember { mutableStateOf("") }

    fun base() = "/accounts/$accountId/storage/kv/namespaces/" +
        "$namespaceId/values/"
    fun refresh() {
        run("list kv keys") {
            keys = api.get(
                "/accounts/$accountId/storage/kv/namespaces/" +
                    "$namespaceId/keys?limit=100",
            ).resultArray().let { arr ->
                List(arr.length()) {
                    arr.optJSONObject(it)?.optString("name").orEmpty()
                }.filter { it.isNotBlank() }
            }
            loaded = true
            null
        }
    }
    LaunchedEffect(namespaceId) { refresh() }

    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    namespaceId, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                CopyIconButton("namespace ID", namespaceId, notify)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Keys", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                IconButton(onClick = { refresh() }, enabled = !busy) {
                    Icon(Icons.Outlined.Refresh, "Refresh keys")
                }
            }
            if (loaded && keys.isEmpty()) {
                Text(
                    "No keys yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            keys.forEach { key ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            run("read kv value") {
                                editValue = api.get(
                                    base() + CloudflareApi.enc(key),
                                ).text
                                editKey = key
                                null
                            }
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        key, Modifier.weight(1f),
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = {
                        run("delete kv key") {
                            api.delete(
                                base() + CloudflareApi.enc(key),
                            ).resultObject()
                            refresh()
                            "Deleted $key."
                        }
                    }) {
                        Icon(Icons.Outlined.Delete, "Delete key")
                    }
                }
            }
        }
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Put key",
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedTextField(
                newKey, { newKey = it },
                label = { Text("Key") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                newValue, { newValue = it },
                label = { Text("Value") },
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 80.dp),
            )
            Button(
                onClick = {
                    run("put kv value") {
                        api.putKvValue(
                            accountId, namespaceId,
                            newKey.trim(), newValue,
                        ).resultObject()
                        refresh()
                        "Saved ${newKey.trim()}."
                    }
                },
                enabled = !busy && newKey.isNotBlank(),
                shape = PillShape,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }
        }
    }

    editKey?.let { key ->
        AlertDialog(
            onDismissRequest = { editKey = null },
            title = { Text(key, maxLines = 1) },
            text = {
                OutlinedTextField(
                    editValue, { editValue = it },
                    label = { Text("Value") },
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 120.dp),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val value = editValue
                        editKey = null
                        run("put kv value") {
                            api.putKvValue(
                                accountId, namespaceId, key, value,
                            ).resultObject()
                            "Saved $key."
                        }
                    },
                    shape = PillShape,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editKey = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun CfD1Detail(
    api: CloudflareApi,
    accountId: String,
    databaseId: String,
    busy: Boolean,
    run: (String, suspend () -> String?) -> Unit,
    notify: (String) -> Unit,
) {
    var tables by remember { mutableStateOf<List<String>>(emptyList()) }
    var sql by remember {
        mutableStateOf(
            "SELECT name FROM sqlite_master WHERE type='table';",
        )
    }
    var output by remember { mutableStateOf("") }

    fun query(statement: String, showTables: Boolean = false) {
        run("d1 query") {
            val result = api.postJson(
                "/accounts/$accountId/d1/database/$databaseId/query",
                JSONObject().put("sql", statement),
            ).resultArray()
            val first = result.optJSONObject(0)
            val rows = first?.optJSONArray("results") ?: JSONArray()
            if (showTables) {
                tables = List(rows.length()) {
                    rows.optJSONObject(it)?.optString("name").orEmpty()
                }.filter { it.isNotBlank() }
            }
            output = buildString {
                append(rows.length()).append(" row(s)\n")
                for (i in 0 until minOf(rows.length(), 50)) {
                    append(rows.optJSONObject(i)?.toString())
                    append('\n')
                }
            }
            null
        }
    }
    LaunchedEffect(databaseId) {
        query(
            "SELECT name FROM sqlite_master WHERE type='table' " +
                "ORDER BY name;",
            showTables = true,
        )
    }

    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    databaseId, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                CopyIconButton("database ID", databaseId, notify)
            }
            Text(
                "Tables",
                style = MaterialTheme.typography.titleMedium,
            )
            if (tables.isEmpty()) {
                Text(
                    "No tables loaded yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            tables.forEach { table ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            sql = "SELECT * FROM \"$table\" LIMIT 50;"
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        table, Modifier.weight(1f),
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SmallChip("table")
                }
            }
        }
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "SQL console",
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedTextField(
                sql, { sql = it },
                label = { Text("SQL") },
                textStyle = MaterialTheme.typography.bodySmall
                    .copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 100.dp),
            )
            Button(
                onClick = { query(sql) },
                enabled = !busy && sql.isNotBlank(),
                shape = PillShape,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Run query") }
            if (output.isNotBlank()) {
                Text(
                    output,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}
