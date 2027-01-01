package com.gnet.app.ui

import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.gnet.app.core.EmailApi
import com.gnet.app.core.EmailControl
import com.gnet.app.core.MailDraft
import com.gnet.app.core.MailLabel
import com.gnet.app.core.MailMessage
import com.gnet.app.core.MailOutgoingAttachment
import com.gnet.app.core.MailThread
import com.gnet.app.core.MailThreadSummary
import com.gnet.app.data.AiStore
import com.gnet.app.data.EmailStore
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.MailAccount
import com.gnet.app.data.UtilityAccounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Utilities -> Email: Gmail through the Apps Script GmailApp bridge
 * (Code.gs `mail` ops). One account = one script deployment running
 * as that Gmail account (name + script URL + AUTH_KEY, encrypted).
 * "Use same script" instead links an account to a relay deployment
 * (see [RELAY_LINK_PREFIX]): URL + AUTH_KEY resolve live from the
 * relay settings, so there is no second entry to type or keep in
 * sync, and renaming/removing the mail account never touches the
 * relay. Lists/threads cache on disk for instant open; the header
 * tag shows last-fetch age. Transport follows the Use Sitra switch
 * (relay envelope via the selected outbound, or direct HTTPS).
 */
private sealed interface EmailPage {
    data object Home : EmailPage
    data class Thread(val id: String, val subject: String) : EmailPage
    data object Compose : EmailPage
}

private enum class ComposeMode { NEW, REPLY, REPLY_ALL, FORWARD }

private const val EMAIL_SETUP_INFO =
    "Gmail through your own Apps Script (GmailApp bridge). Setup: " +
        "1) Open script.google.com signed in as the Gmail account, " +
        "create a project and paste the current Code.gs (About tab " +
        "has it embedded). 2) Set AUTH_KEY in Code.gs to a long " +
        "random secret (keep WORKER_URL too). 3) In the editor run " +
        "authorizeSitra and approve Gmail — until you do, Google " +
        "returns HTTP 403 for mail AND relay. 4) Deploy as Web " +
        "App New version: Execute as Me, access Anyone (not Anyone " +
        "with Google account). 5) Add the account here with /exec " +
        "URL (or deployment ID) and the same AUTH_KEY. One " +
        "deployment per Gmail account. Anyone with the URL + key " +
        "can read and send that mailbox, so keep the key private. " +
        "After updating Code.gs, deploy a NEW VERSION or mail ops " +
        "will not exist. Limits: attachment download 15 MB, send " +
        "attachments 7 MB total, GmailApp daily quotas apply " +
        "(consumer send quota about 100/day). HTML mail renders " +
        "with JavaScript and network loads off, so remote images " +
        "do not load. Shortcut: \"Use same script\" adds your " +
        "selected relay deployment (the first one under Setup, " +
        "Deployments) as the mail account in one tap and follows " +
        "its URL and AUTH_KEY automatically. That only works if " +
        "the relay script is the current Code.gs including the " +
        "Gmail section: run authorizeSitra, approve Gmail, and " +
        "deploy a new version. An older relay-only Code.gs has " +
        "no mail ops, and unapproved Gmail access makes Google " +
        "return 403 for mail AND relay. Renaming or removing " +
        "the mail account never changes the relay deployment."

/**
 * A "Use same script" account stores this prefix + the relay
 * deployment ID in [MailAccount.scriptUrl] and no auth key; the
 * effective URL/key resolve live from settings at use time (see
 * [resolveMailAccount]). Pinning the deployment ID (not "whatever
 * is selected now") means switching the selected relay account
 * never silently points mail — and its cache — at another mailbox.
 * The sentinel round-trips through UtilityAccounts/backup as a
 * plain string; only this file interprets it.
 */
private const val RELAY_LINK_PREFIX = "sitra-relay:"

/** Relay deployment ID this account is linked to, or null if manual. */
private fun MailAccount.relayDeploymentId(): String? =
    scriptUrl.removePrefix(RELAY_LINK_PREFIX)
        .takeIf { scriptUrl.startsWith(RELAY_LINK_PREFIX) && it.isNotBlank() }

/** Canonical /exec URL an account talks to (linked or manual). */
private fun MailAccount.mailScriptUrl(): String =
    EmailApi.normalizeScriptUrl(relayDeploymentId() ?: scriptUrl)

/**
 * Effective account for [EmailApi]: manual accounts pass through;
 * linked accounts get the deployment's /exec URL and the relay
 * AUTH_KEY. Null when the linked deployment was removed from the
 * relay (or the relay key cleared) — mail pauses, cache still shows.
 */
private fun resolveMailAccount(
    account: MailAccount,
    settings: GNetSettings,
): MailAccount? {
    val deploymentId = account.relayDeploymentId() ?: return account
    if (settings.scriptIds.none { it.trim() == deploymentId } ||
        settings.authKey.isBlank()
    ) {
        return null
    }
    return account.copy(
        scriptUrl = EmailApi.normalizeScriptUrl(deploymentId),
        authKey = settings.authKey,
    )
}

@Composable
fun EmailScreen(vm: GNetViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val stopped by EmailControl.stopped.collectAsState()

    var accounts by remember {
        mutableStateOf(UtilityAccounts.load(context))
    }
    val account = accounts.activeMail
    // Linked ("Use same script") accounts resolve URL/key live from
    // the relay settings; null = deployment removed / key cleared.
    val effectiveAccount = account?.let { resolveMailAccount(it, settings) }
    val relayLinked = account?.relayDeploymentId() != null
    val relayMissing = relayLinked && effectiveAccount == null
    // Selected relay deployment = first entry (choosing one in the
    // Account selector moves it to the front of the pool).
    val relayDeploymentId = settings.scriptIds
        .firstOrNull { it.isNotBlank() }?.trim()
    val relayLabel = relayDeploymentId?.let { id ->
        settings.scriptLabel(
            id,
            settings.scriptIds.indexOfFirst { it.trim() == id },
        )
    } ?: ""
    val api = remember(
        effectiveAccount?.id, effectiveAccount?.scriptUrl,
        effectiveAccount?.authKey, settings,
    ) {
        effectiveAccount?.takeIf {
            it.scriptUrl.isNotBlank() && it.authKey.isNotBlank()
        }?.let {
            EmailApi(settings, it, useGnet = settings.useGnetFor("email"))
        }
    }

    // Session restore: last label/query/open thread/compose draft.
    val session = remember { EmailStore.loadSession(context) }
    var page by remember {
        mutableStateOf<EmailPage>(
            if (session.threadId.isNotBlank() && account != null) {
                EmailPage.Thread(session.threadId, session.threadSubject)
            } else {
                EmailPage.Home
            },
        )
    }
    var label by remember { mutableStateOf(session.label) }
    var query by remember { mutableStateOf(session.query) }
    var searchText by remember { mutableStateOf(session.query) }

    var labels by remember { mutableStateOf<List<MailLabel>>(emptyList()) }
    var me by remember { mutableStateOf("") }
    var sendQuota by remember { mutableStateOf(-1) }
    var threads by remember {
        mutableStateOf<List<MailThreadSummary>>(emptyList())
    }
    var drafts by remember { mutableStateOf<List<MailDraft>>(emptyList()) }
    var thread by remember { mutableStateOf<MailThread?>(null) }
    var lastFetchAt by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var showAccountDialog by remember { mutableStateOf(false) }
    var editingAccount by remember { mutableStateOf<MailAccount?>(null) }

    // Compose state (persisted as a text draft on every change).
    var composeMode by remember { mutableStateOf(ComposeMode.NEW) }
    var composeMessageId by remember { mutableStateOf("") }
    var composeThreadId by remember { mutableStateOf("") }
    var composeTo by remember { mutableStateOf("") }
    var composeCc by remember { mutableStateOf("") }
    var composeBcc by remember { mutableStateOf("") }
    var composeSubject by remember { mutableStateOf("") }
    var composeBody by remember { mutableStateOf("") }
    var composeAttachments by remember {
        mutableStateOf<List<MailOutgoingAttachment>>(emptyList())
    }
    var composeIncludeOriginal by remember { mutableStateOf(true) }
    var composeReturnTo by remember {
        mutableStateOf<EmailPage>(EmailPage.Home)
    }
    var draftRestored by remember { mutableStateOf(false) }

    fun persistSession() {
        EmailStore.saveSession(
            context,
            EmailStore.Session(
                label = label,
                query = query,
                threadId = (page as? EmailPage.Thread)?.id ?: "",
                threadSubject =
                    (page as? EmailPage.Thread)?.subject ?: "",
                composeDraft = EmailStore.loadSession(context).composeDraft,
            ),
        )
    }

    fun persistDraft() {
        val draft = JSONObject()
            .put("mode", composeMode.name)
            .put("messageId", composeMessageId)
            .put("threadId", composeThreadId)
            .put("to", composeTo)
            .put("cc", composeCc)
            .put("bcc", composeBcc)
            .put("subject", composeSubject)
            .put("body", composeBody)
            .toString()
        val current = EmailStore.loadSession(context)
        EmailStore.saveSession(context, current.copy(composeDraft = draft))
    }

    fun clearDraft() {
        val current = EmailStore.loadSession(context)
        EmailStore.saveSession(context, current.copy(composeDraft = ""))
        draftRestored = false
    }

    fun run(labelText: String, block: suspend () -> String?) {
        job?.cancel()
        busy = true
        error = null
        job = scope.launch {
            runCatching { block() }
                .onSuccess { if (it != null) notice = it }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) {
                        throw it
                    }
                    error = it.message ?: "Email request failed"
                    LogStore.log("email", "$labelText failed: ${it.message}")
                }
            busy = false
        }
    }

    fun loadCacheFor(acct: MailAccount) {
        EmailStore.cachedLabels(context, acct.id)?.let { raw ->
            labels = parseCachedLabels(raw)
            me = raw.optString("me")
            sendQuota = raw.optInt("sendQuotaRemaining", -1)
        }
        EmailStore.cachedList(context, acct.id, label, query)?.let { raw ->
            threads = EmailApi.parseThreadSummaries(raw)
        }
        (page as? EmailPage.Thread)?.let { p ->
            EmailStore.cachedThread(context, acct.id, p.id)?.let { raw ->
                thread = EmailApi.parseThread(raw)
            }
        }
        lastFetchAt = EmailStore.lastFetchAt(context, acct.id)
    }

    suspend fun refreshList() {
        val a = api ?: return
        val acct = account ?: return
        if (label == "Drafts" && query.isBlank()) {
            drafts = a.drafts()
            threads = emptyList()
        } else {
            val raw = a.listRaw(label, query)
            threads = EmailApi.parseThreadSummaries(raw)
            drafts = emptyList()
            EmailStore.saveList(context, acct.id, label, query, raw)
        }
        lastFetchAt = System.currentTimeMillis()
    }

    suspend fun refreshLabels() {
        val a = api ?: return
        val acct = account ?: return
        val (fresh, raw) = a.labels()
        labels = fresh
        me = raw.optString("me")
        sendQuota = raw.optInt("sendQuotaRemaining", -1)
        EmailStore.saveLabels(context, acct.id, raw)
        lastFetchAt = System.currentTimeMillis()
    }

    suspend fun refreshThread(id: String) {
        val a = api ?: return
        val acct = account ?: return
        val raw = a.threadRaw(id)
        val fresh = EmailApi.parseThread(raw)
        thread = fresh
        EmailStore.saveThread(context, acct.id, raw)
        lastFetchAt = System.currentTimeMillis()
        if (fresh.unread) {
            // Opening marks read, like Gmail; keep the list row and
            // label counts in sync locally without a full refetch.
            runCatching { a.threadAction("markRead", id) }
            threads = threads.map {
                if (it.id == id) it.copy(unread = false) else it
            }
            thread = fresh.copy(unread = false)
        }
    }

    fun refreshAll(manual: Boolean) {
        if (api == null) return
        if (manual) EmailControl.resume()
        run("refresh") {
            refreshLabels()
            refreshList()
            (page as? EmailPage.Thread)?.let { refreshThread(it.id) }
            null
        }
    }

    /**
     * One tap: link Email to the selected relay deployment. No URL
     * or key is copied — the account resolves both live from the
     * relay settings, so rotating AUTH_KEY or renaming/removing
     * this mail account never breaks (or is broken by) the relay.
     */
    fun useSameScript() {
        val deploymentId = relayDeploymentId
        if (deploymentId == null) {
            error = "No relay deployment yet. Add one under Setup, " +
                "then Deployments — or add a mail account manually."
            return
        }
        if (settings.authKey.isBlank()) {
            error = "The relay AUTH_KEY is empty. Set it under " +
                "Setup, then Deployments, and try again."
            return
        }
        val relayUrl = EmailApi.normalizeScriptUrl(deploymentId)
        val existing = accounts.mailAccounts.firstOrNull {
            it.mailScriptUrl() == relayUrl
        }
        if (existing != null) {
            accounts = UtilityAccounts.update(context) {
                it.copy(activeMailId = existing.id)
            }
            showAccountDialog = false
            page = EmailPage.Home
            error = null
            notice = "That script is already added as \"" +
                existing.name.ifBlank { "Gmail account" } +
                "\". Switched to it."
            return
        }
        val created = MailAccount(
            name = relayLabel,
            scriptUrl = RELAY_LINK_PREFIX + deploymentId,
            authKey = "",
        )
        accounts = UtilityAccounts.update(context) {
            it.copy(
                mailAccounts = it.mailAccounts + created,
                activeMailId = created.id,
            )
        }
        showAccountDialog = false
        page = EmailPage.Home
        error = null
        notice = "Email now uses your relay script ($relayLabel). " +
            "Its Code.gs must include the Gmail section: run " +
            "authorizeSitra, approve Gmail, deploy a new version " +
            "— until then Google returns 403 for mail and relay."
    }

    // Account switch / first open: cached data instantly, then a
    // background refresh unless Stop halted sync.
    LaunchedEffect(
        account?.id, effectiveAccount?.scriptUrl,
        effectiveAccount?.authKey,
    ) {
        val acct = account ?: return@LaunchedEffect
        threads = emptyList()
        drafts = emptyList()
        thread = null
        loadCacheFor(acct)
        if (!EmailControl.stopped.value) refreshAll(manual = false)
    }

    // Stop from the Utilities list cancels in-flight sync at once.
    LaunchedEffect(stopped) {
        if (stopped) {
            job?.cancel()
            busy = false
            notice = "Email sync stopped. Refresh to resume."
        }
    }

    fun openThread(summary: MailThreadSummary) {
        page = EmailPage.Thread(summary.id, summary.subject)
        thread = account?.let { acct ->
            EmailStore.cachedThread(context, acct.id, summary.id)
                ?.let { EmailApi.parseThread(it) }
        }
        persistSession()
        if (!stopped) {
            run("thread") {
                refreshThread(summary.id)
                null
            }
        }
    }

    fun startCompose(
        mode: ComposeMode,
        message: MailMessage?,
        threadId: String,
    ) {
        composeMode = mode
        composeMessageId = message?.id ?: ""
        composeThreadId = threadId
        composeAttachments = emptyList()
        composeIncludeOriginal = true
        when (mode) {
            ComposeMode.NEW -> {
                // Restore an unsent text draft if one was left.
                val saved = sessionDraft(context)
                if (saved != null && saved.optString("mode") == "NEW") {
                    composeTo = saved.optString("to")
                    composeCc = saved.optString("cc")
                    composeBcc = saved.optString("bcc")
                    composeSubject = saved.optString("subject")
                    composeBody = saved.optString("body")
                    draftRestored = true
                } else {
                    composeTo = ""; composeCc = ""; composeBcc = ""
                    composeSubject = ""; composeBody = ""
                    draftRestored = false
                }
            }
            ComposeMode.REPLY, ComposeMode.REPLY_ALL -> {
                composeTo = message?.let { extractEmail(it.from) } ?: ""
                composeCc = if (mode == ComposeMode.REPLY_ALL) {
                    message?.cc ?: ""
                } else {
                    ""
                }
                composeBcc = ""
                composeSubject = replySubject(message?.subject ?: "")
                composeBody = "\n\n" + quotePlain(message)
                draftRestored = false
            }
            ComposeMode.FORWARD -> {
                composeTo = ""; composeCc = ""; composeBcc = ""
                composeSubject = forwardSubject(message?.subject ?: "")
                // Note only: the script adds the forwarded header,
                // quoted body and (optionally) original attachments.
                composeBody = ""
                draftRestored = false
            }
        }
        composeReturnTo = page
        page = EmailPage.Compose
        persistDraft()
    }

    // System back steps one internal level; on Home this handler is
    // disabled and App's handler returns to the Utilities list.
    BackHandler(enabled = page !is EmailPage.Home) {
        page = when (page) {
            is EmailPage.Compose -> composeReturnTo
            else -> EmailPage.Home
        }
        persistSession()
    }

    val attachLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val name = context.contentResolver
                    .query(uri, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(
                            OpenableColumns.DISPLAY_NAME,
                        )
                        if (c.moveToFirst() && i >= 0) {
                            c.getString(i)
                        } else {
                            null
                        }
                    } ?: "attachment"
                val mime = context.contentResolver.getType(uri)
                    ?: "application/octet-stream"
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)
                        ?.use { it.readBytes() }
                        ?: error("Cannot read file")
                }
                val total = composeAttachments.sumOf {
                    it.bytes.size.toLong()
                } + bytes.size
                require(total <= EmailApi.MAX_SEND_ATTACH_BYTES) {
                    "Attachments over the " +
                        "${EmailApi.MAX_SEND_ATTACH_BYTES / 1048576} " +
                        "MB send cap"
                }
                composeAttachments = composeAttachments +
                    MailOutgoingAttachment(name, mime, bytes)
            }.onFailure { error = it.message }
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
                    EmailPage.Home -> "Email"
                    is EmailPage.Thread -> p.subject.ifBlank { "Thread" }
                    EmailPage.Compose -> when (composeMode) {
                        ComposeMode.NEW -> "Compose"
                        ComposeMode.REPLY -> "Reply"
                        ComposeMode.REPLY_ALL -> "Reply all"
                        ComposeMode.FORWARD -> "Forward"
                    }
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
            if (account != null) EmailLastFetchTag(lastFetchAt)
            if (page is EmailPage.Home && account != null) {
                IconButton(onClick = { refreshAll(manual = true) }) {
                    Icon(Icons.Outlined.Refresh, "Refresh mail")
                }
                IconButton(onClick = {
                    startCompose(ComposeMode.NEW, null, "")
                }) {
                    Icon(Icons.Outlined.Edit, "Compose")
                }
            }
            InfoButton("Email", EMAIL_SETUP_INFO)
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

        if (account == null) {
            RelayCard {
                Column(
                    Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IconCircle(Icons.Outlined.Email)
                        Text(
                            "No mail account yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Text(
                        when {
                            relayDeploymentId == null ->
                                "Gmail runs through your own Apps " +
                                    "Script. No relay deployment is " +
                                    "set up yet, so either add one " +
                                    "under Setup, then Deployments " +
                                    "and reuse it here, or add a " +
                                    "mail account manually. Full " +
                                    "steps behind the info button " +
                                    "above."
                            settings.authKey.isBlank() ->
                                "Your relay deployment " +
                                    "($relayLabel) has no AUTH_KEY " +
                                    "set, so it cannot be reused " +
                                    "yet. Set the key under Setup, " +
                                    "then Deployments, or add a " +
                                    "mail account manually."
                            else ->
                                "Reuse your relay script " +
                                    "($relayLabel) as the mail " +
                                    "account — no URL or key to " +
                                    "enter again. Its Code.gs must " +
                                    "include the Gmail section: run " +
                                    "authorizeSitra, approve Gmail, " +
                                    "deploy a new version, or " +
                                    "Google returns 403 for mail " +
                                    "and relay. Or add a separate " +
                                    "deployment manually."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { useSameScript() },
                        enabled = relayDeploymentId != null &&
                            settings.authKey.isNotBlank(),
                    ) {
                        Icon(Icons.Outlined.Link, null, Modifier.size(18.dp))
                        Text(" Use same script")
                    }
                    OutlinedButton(onClick = {
                        editingAccount = null
                        showAccountDialog = true
                    }) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                        Text(" Add account manually")
                    }
                }
            }
        } else {
            when (val p = page) {
                EmailPage.Home -> EmailHome(
                    account = account,
                    accounts = accounts.mailAccounts,
                    relayLinked = relayLinked,
                    relayMissing = relayMissing,
                    me = me,
                    sendQuota = sendQuota,
                    labels = labels,
                    label = label,
                    query = query,
                    searchText = searchText,
                    threads = threads,
                    drafts = drafts,
                    busy = busy,
                    onSearchText = { searchText = it },
                    onSearch = {
                        EmailControl.resume()
                        query = searchText.trim()
                        persistSession()
                        run("search") { refreshList(); null }
                    },
                    onClearSearch = {
                        EmailControl.resume()
                        query = ""
                        searchText = ""
                        persistSession()
                        run("list") { refreshList(); null }
                    },
                    onLabel = { picked ->
                        EmailControl.resume()
                        label = picked
                        query = ""
                        searchText = ""
                        account.let { acct ->
                            threads = EmailStore
                                .cachedList(context, acct.id, picked, "")
                                ?.let { EmailApi.parseThreadSummaries(it) }
                                ?: emptyList()
                        }
                        persistSession()
                        run("list") { refreshList(); null }
                    },
                    onOpenThread = { openThread(it) },
                    onLoadMore = {
                        EmailControl.resume()
                        run("list more") {
                            val a = api ?: return@run null
                            val raw = a.listRaw(
                                label, query, start = threads.size,
                            )
                            val more = EmailApi.parseThreadSummaries(raw)
                            threads = (threads + more)
                                .distinctBy { it.id }
                            if (more.isEmpty()) "No more threads" else null
                        }
                    },
                    onSwitchAccount = { picked ->
                        accounts = UtilityAccounts.update(context) {
                            it.copy(activeMailId = picked.id)
                        }
                        page = EmailPage.Home
                    },
                    onAddAccount = {
                        editingAccount = null
                        showAccountDialog = true
                    },
                    onEditAccount = {
                        editingAccount = account
                        showAccountDialog = true
                    },
                    onRemoveAccount = {
                        val removed = account
                        accounts = UtilityAccounts.update(context) {
                            val rest = it.mailAccounts
                                .filterNot { a -> a.id == removed.id }
                            it.copy(
                                mailAccounts = rest,
                                activeMailId =
                                    rest.firstOrNull()?.id ?: "",
                            )
                        }
                        EmailStore.clearAccount(context, removed.id)
                        page = EmailPage.Home
                        notice = if (removed.relayDeploymentId() != null) {
                            "Account removed. The relay deployment " +
                                "is untouched."
                        } else {
                            "Account removed."
                        }
                    },
                    onDraftSend = { draft ->
                        run("draft send") {
                            api?.draftSend(draft.id)
                            refreshList()
                            "Draft sent."
                        }
                    },
                    onDraftDelete = { draft ->
                        run("draft delete") {
                            api?.draftDelete(draft.id)
                            refreshList()
                            "Draft deleted."
                        }
                    },
                )
                is EmailPage.Thread -> EmailThreadPage(
                    thread = thread,
                    busy = busy,
                    onReply = { msg, all ->
                        startCompose(
                            if (all) ComposeMode.REPLY_ALL
                            else ComposeMode.REPLY,
                            msg, p.id,
                        )
                    },
                    onForward = { msg ->
                        startCompose(ComposeMode.FORWARD, msg, p.id)
                    },
                    onAction = { op ->
                        run(op) {
                            api?.threadAction(op, p.id)
                            when (op) {
                                "archive", "trash" -> {
                                    threads = threads
                                        .filterNot { it.id == p.id }
                                    page = EmailPage.Home
                                    persistSession()
                                    refreshList()
                                    if (op == "archive") {
                                        "Thread archived."
                                    } else {
                                        "Thread moved to Trash."
                                    }
                                }
                                "markUnread" -> {
                                    threads = threads.map {
                                        if (it.id == p.id) {
                                            it.copy(unread = true)
                                        } else {
                                            it
                                        }
                                    }
                                    page = EmailPage.Home
                                    persistSession()
                                    "Marked unread."
                                }
                                "star", "unstar" -> {
                                    thread = thread?.copy(
                                        starred = op == "star",
                                    )
                                    threads = threads.map {
                                        if (it.id == p.id) {
                                            it.copy(starred = op == "star")
                                        } else {
                                            it
                                        }
                                    }
                                    null
                                }
                                else -> null
                            }
                        }
                    },
                    onDownload = { msg, meta ->
                        run("attachment") {
                            val a = api ?: return@run null
                            val bytes = a.attachment(msg.id, meta)
                            val path = withContext(Dispatchers.IO) {
                                AiStore.saveToDownloads(
                                    context, meta.name, bytes, meta.mime,
                                )
                            }
                            "Saved to $path"
                        }
                    },
                )
                EmailPage.Compose -> EmailComposePage(
                    mode = composeMode,
                    to = composeTo,
                    cc = composeCc,
                    bcc = composeBcc,
                    subject = composeSubject,
                    body = composeBody,
                    attachments = composeAttachments,
                    includeOriginal = composeIncludeOriginal,
                    draftRestored = draftRestored,
                    busy = busy,
                    onTo = { composeTo = it; persistDraft() },
                    onCc = { composeCc = it; persistDraft() },
                    onBcc = { composeBcc = it; persistDraft() },
                    onSubject = { composeSubject = it; persistDraft() },
                    onBody = { composeBody = it; persistDraft() },
                    onIncludeOriginal = { composeIncludeOriginal = it },
                    onAttach = {
                        attachLauncher.launch(arrayOf("*/*"))
                    },
                    onRemoveAttachment = { index ->
                        composeAttachments = composeAttachments
                            .filterIndexed { i, _ -> i != index }
                    },
                    onDiscard = {
                        clearDraft()
                        composeTo = ""; composeCc = ""; composeBcc = ""
                        composeSubject = ""; composeBody = ""
                        composeAttachments = emptyList()
                        page = composeReturnTo
                        notice = "Draft discarded."
                    },
                    onSaveDraft = {
                        run("draft create") {
                            val a = api ?: return@run null
                            a.draftCreate(
                                composeTo, composeCc, composeBcc,
                                composeSubject, composeBody,
                                composeAttachments,
                            )
                            clearDraft()
                            page = composeReturnTo
                            "Saved to Gmail Drafts."
                        }
                    },
                    onSend = {
                        run("send") {
                            val a = api ?: return@run null
                            val result = when (composeMode) {
                                ComposeMode.NEW -> a.send(
                                    composeTo, composeCc, composeBcc,
                                    composeSubject, composeBody,
                                    composeAttachments,
                                )
                                ComposeMode.REPLY,
                                ComposeMode.REPLY_ALL -> a.reply(
                                    composeMessageId, composeThreadId,
                                    composeCc, composeBcc, composeBody,
                                    composeAttachments,
                                    replyAll = composeMode ==
                                        ComposeMode.REPLY_ALL,
                                )
                                ComposeMode.FORWARD -> a.forward(
                                    composeMessageId, composeTo,
                                    composeCc, composeBcc,
                                    composeSubject, composeBody,
                                    composeAttachments,
                                    includeAttachments =
                                        composeIncludeOriginal,
                                )
                            }
                            val quota = result
                                .optInt("sendQuotaRemaining", -1)
                            if (quota >= 0) sendQuota = quota
                            clearDraft()
                            composeAttachments = emptyList()
                            page = composeReturnTo
                            if (page is EmailPage.Home) refreshList()
                            if (quota >= 0) {
                                "Sent. Daily send quota left: $quota"
                            } else {
                                "Sent."
                            }
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    if (showAccountDialog) {
        EmailAccountDialog(
            existing = editingAccount,
            relayLabel = relayLabel,
            relayAvailable = relayDeploymentId != null &&
                settings.authKey.isNotBlank(),
            relayHint = when {
                relayDeploymentId == null ->
                    "No relay deployment yet — add one under " +
                        "Setup, then Deployments, to reuse it here."
                settings.authKey.isBlank() ->
                    "Relay deployment $relayLabel has no AUTH_KEY " +
                        "set under Setup, then Deployments."
                else -> ""
            },
            onUseSameScript = { useSameScript() },
            onDismiss = { showAccountDialog = false },
            onSave = { name, scriptUrl, authKey ->
                val editing = editingAccount
                val normalized = EmailApi.normalizeScriptUrl(scriptUrl)
                val duplicate = accounts.mailAccounts.firstOrNull {
                    it.id != editing?.id &&
                        normalized.isNotBlank() &&
                        it.mailScriptUrl() == normalized
                }
                if (editing?.relayDeploymentId() != null) {
                    // Linked account: rename only. The sentinel link
                    // (and the relay deployment itself) is untouched.
                    accounts = UtilityAccounts.update(context) { state ->
                        state.copy(
                            mailAccounts = state.mailAccounts.map {
                                if (it.id == editing.id) {
                                    it.copy(name = name)
                                } else {
                                    it
                                }
                            },
                            activeMailId = editing.id,
                        )
                    }
                    showAccountDialog = false
                    error = null
                    notice = "Account renamed. Relay unchanged."
                } else if (normalized.isBlank()) {
                    error = "Script URL must be an Apps Script " +
                        "/exec URL or deployment ID"
                } else if (authKey.isBlank()) {
                    error = "Auth key is empty"
                } else if (duplicate != null) {
                    error = "That script is already added as \"" +
                        duplicate.name.ifBlank { "Gmail account" } +
                        "\". Switch to it instead of adding it twice."
                } else {
                    val saved = editingAccount?.copy(
                        name = name, scriptUrl = normalized,
                        authKey = authKey,
                    ) ?: MailAccount(
                        name = name, scriptUrl = normalized,
                        authKey = authKey,
                    )
                    accounts = UtilityAccounts.update(context) { state ->
                        val list = if (editingAccount == null) {
                            state.mailAccounts + saved
                        } else {
                            state.mailAccounts.map {
                                if (it.id == saved.id) saved else it
                            }
                        }
                        state.copy(
                            mailAccounts = list,
                            activeMailId = saved.id,
                        )
                    }
                    showAccountDialog = false
                    page = EmailPage.Home
                    notice = "Account saved. Syncing mail."
                }
            },
        )
    }
}

private fun sessionDraft(context: android.content.Context): JSONObject? {
    val raw = EmailStore.loadSession(context).composeDraft
    if (raw.isBlank()) return null
    return runCatching { JSONObject(raw) }.getOrNull()
}

private fun parseCachedLabels(raw: JSONObject): List<MailLabel> {
    val arr = raw.optJSONArray("labels") ?: return emptyList()
    return List(arr.length()) { i ->
        val o = arr.getJSONObject(i)
        MailLabel(
            name = o.optString("name"),
            system = o.optBoolean("system"),
            unread = o.optInt("unread", -1),
        )
    }.filter { it.name.isNotBlank() }
}

// ── Home: account, search, labels, thread list ───────────────────────

@Composable
private fun EmailHome(
    account: MailAccount,
    accounts: List<MailAccount>,
    relayLinked: Boolean,
    relayMissing: Boolean,
    me: String,
    sendQuota: Int,
    labels: List<MailLabel>,
    label: String,
    query: String,
    searchText: String,
    threads: List<MailThreadSummary>,
    drafts: List<MailDraft>,
    busy: Boolean,
    onSearchText: (String) -> Unit,
    onSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onLabel: (String) -> Unit,
    onOpenThread: (MailThreadSummary) -> Unit,
    onLoadMore: () -> Unit,
    onSwitchAccount: (MailAccount) -> Unit,
    onAddAccount: () -> Unit,
    onEditAccount: () -> Unit,
    onRemoveAccount: () -> Unit,
    onDraftSend: (MailDraft) -> Unit,
    onDraftDelete: (MailDraft) -> Unit,
) {
    // Account selector (multi-account): Home only, like Cloudflare.
    RelayCard {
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        account.name.ifBlank { me.ifBlank { "Gmail account" } },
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
                        accounts.forEach { a ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        a.name.ifBlank { "Gmail account" } +
                                            if (a.relayDeploymentId() != null) {
                                                " · same script"
                                            } else {
                                                ""
                                            },
                                        maxLines = 1,
                                    )
                                },
                                leadingIcon = {
                                    if (a.id == account.id) {
                                        SelectedMark()
                                    } else {
                                        Spacer(Modifier.size(18.dp))
                                    }
                                },
                                onClick = {
                                    menu = false
                                    onSwitchAccount(a)
                                },
                            )
                        }
                    }
                }
                IconButton(onClick = onAddAccount) {
                    Icon(Icons.Outlined.Add, "Add account")
                }
                IconButton(onClick = onEditAccount) {
                    Icon(Icons.Outlined.Edit, "Edit account")
                }
                IconButton(onClick = onRemoveAccount) {
                    Icon(Icons.Outlined.Delete, "Remove account")
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (relayLinked) SmallChip("same script")
                if (me.isNotBlank()) SmallChip(me)
                if (sendQuota >= 0) SmallChip("send quota $sendQuota")
            }
            if (relayMissing) {
                Text(
                    "This account is linked to a relay deployment " +
                        "that is no longer set up (removed under " +
                        "Setup, then Deployments, or its AUTH_KEY " +
                        "cleared), so mail is paused and only " +
                        "cached mail shows. Re-add that deployment " +
                        "to resume, or remove this account — " +
                        "removing it does not touch the relay.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    OutlinedTextField(
        value = searchText,
        onValueChange = onSearchText,
        label = { Text("Search mail (Gmail syntax)") },
        singleLine = true,
        trailingIcon = {
            Row {
                if (query.isNotBlank()) {
                    IconButton(onClick = onClearSearch) {
                        Icon(Icons.Outlined.Close, "Clear search")
                    }
                }
                IconButton(onClick = onSearch) {
                    Icon(Icons.Outlined.Search, "Search")
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )

    val shownLabels = labels.ifEmpty {
        listOf(
            "Inbox", "Starred", "Important", "Sent", "Drafts",
            "Spam", "Trash", "All Mail",
        ).map { MailLabel(it, system = true, unread = -1) }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        shownLabels.forEach { entry ->
            val selected = entry.name == label && query.isBlank()
            Surface(
                shape = PillShape,
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                border = BorderStroke(
                    1.dp, MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier.clickable { onLabel(entry.name) },
            ) {
                Text(
                    if (entry.unread > 0) {
                        "${entry.name} ${entry.unread}"
                    } else {
                        entry.name
                    },
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = GeistMono,
                    ),
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    modifier = Modifier.padding(
                        horizontal = 10.dp, vertical = 5.dp,
                    ),
                )
            }
        }
    }

    if (label == "Drafts" && query.isBlank()) {
        if (drafts.isEmpty() && !busy) {
            Text(
                "No drafts.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        drafts.forEach { draft ->
            RelayCard {
                Row(
                    Modifier.fillMaxWidth().padding(
                        horizontal = 18.dp, vertical = 12.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            draft.to.ifBlank { "(no recipient)" },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            draft.subject,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (draft.snippet.isNotBlank()) {
                            Text(
                                draft.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    SmallChip(formatMailDate(draft.dateMs))
                    IconButton(
                        onClick = { onDraftSend(draft) },
                        enabled = !busy,
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Send, "Send draft")
                    }
                    IconButton(
                        onClick = { onDraftDelete(draft) },
                        enabled = !busy,
                    ) {
                        Icon(Icons.Outlined.Delete, "Delete draft")
                    }
                }
            }
        }
    } else {
        if (threads.isEmpty() && !busy) {
            Text(
                if (query.isNotBlank()) {
                    "No threads match this search."
                } else {
                    "No threads in $label."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        threads.forEach { summary ->
            RelayCard {
                Column(
                    Modifier.fillMaxWidth()
                        .clickable { onOpenThread(summary) }
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (summary.unread) {
                            Box(
                                Modifier.size(8.dp).clip(CircleShape)
                                    .background(
                                        MaterialTheme.colorScheme.primary,
                                    ),
                            )
                        }
                        Text(
                            displayName(summary.from),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (summary.unread) {
                                FontWeight.Bold
                            } else {
                                FontWeight.Normal
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (summary.starred) {
                            Icon(
                                Icons.Outlined.Star,
                                contentDescription = "Starred",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        if (summary.messageCount > 1) {
                            SmallChip("${summary.messageCount}")
                        }
                        Text(
                            formatMailDate(summary.dateMs),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Text(
                        summary.subject,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (summary.unread) {
                            FontWeight.Bold
                        } else {
                            FontWeight.Medium
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (summary.snippet.isNotBlank()) {
                        Text(
                            summary.snippet,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val shownTags = summary.labels
                        .filterNot { it.equals(label, ignoreCase = true) }
                        .take(3)
                    if (shownTags.isNotEmpty()) {
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                        ) {
                            shownTags.forEach { SmallChip(it) }
                        }
                    }
                }
            }
        }
        if (threads.isNotEmpty()) {
            OutlinedButton(
                onClick = onLoadMore,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Load more")
            }
        }
    }
}

// ── Thread page ──────────────────────────────────────────────────────

@Composable
private fun EmailThreadPage(
    thread: MailThread?,
    busy: Boolean,
    onReply: (MailMessage, Boolean) -> Unit,
    onForward: (MailMessage) -> Unit,
    onAction: (String) -> Unit,
    onDownload: (MailMessage, com.gnet.app.core.MailAttachmentMeta) -> Unit,
) {
    if (thread == null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(18.dp), strokeWidth = 2.dp,
                )
            }
            Text(
                if (busy) "Loading thread" else "Thread not loaded yet.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    val last = thread.messages.lastOrNull()
    RelayCard {
        Row(
            Modifier.fillMaxWidth().padding(
                horizontal = 8.dp, vertical = 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { last?.let { onReply(it, false) } },
                enabled = last != null,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Reply, "Reply")
            }
            IconButton(
                onClick = { last?.let { onReply(it, true) } },
                enabled = last != null,
            ) {
                Icon(Icons.AutoMirrored.Outlined.ReplyAll, "Reply all")
            }
            IconButton(
                onClick = { last?.let { onForward(it) } },
                enabled = last != null,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Forward, "Forward")
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = {
                    onAction(if (thread.starred) "unstar" else "star")
                },
                enabled = !busy,
            ) {
                Icon(
                    if (thread.starred) {
                        Icons.Outlined.Star
                    } else {
                        Icons.Outlined.StarBorder
                    },
                    if (thread.starred) "Unstar" else "Star",
                )
            }
            IconButton(
                onClick = { onAction("markUnread") },
                enabled = !busy,
            ) {
                Icon(Icons.Outlined.MarkEmailUnread, "Mark unread")
            }
            IconButton(
                onClick = { onAction("archive") },
                enabled = !busy,
            ) {
                Icon(Icons.Outlined.Archive, "Archive")
            }
            IconButton(
                onClick = { onAction("trash") },
                enabled = !busy,
            ) {
                Icon(Icons.Outlined.Delete, "Move to Trash")
            }
        }
    }
    if (thread.labels.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            thread.labels.take(4).forEach { SmallChip(it) }
        }
    }
    thread.messages.forEach { message ->
        EmailMessageCard(
            message = message,
            busy = busy,
            onDownload = { meta -> onDownload(message, meta) },
        )
    }
}

@Composable
private fun EmailMessageCard(
    message: MailMessage,
    busy: Boolean,
    onDownload: (com.gnet.app.core.MailAttachmentMeta) -> Unit,
) {
    var showHtml by remember(message.id) {
        mutableStateOf(message.html.isNotBlank())
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        message.from,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "To ${message.to}" +
                            if (message.cc.isNotBlank()) {
                                "  Cc ${message.cc}"
                            } else {
                                ""
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                SmallChip(formatMailDateTime(message.dateMs))
            }
            if (message.html.isNotBlank() && message.plain.isNotBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EmailToggleChip("HTML", showHtml) { showHtml = true }
                    EmailToggleChip("Plain", !showHtml) { showHtml = false }
                }
            }
            if (showHtml && message.html.isNotBlank()) {
                EmailHtmlView(message.html)
                if (message.htmlTruncated) {
                    Text(
                        "HTML body truncated by the bridge cap.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SelectionContainer {
                    Text(
                        message.plain.ifBlank { "(empty message)" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (message.plainTruncated) {
                    Text(
                        "Plain body truncated by the bridge cap.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            message.attachments.forEach { meta ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !busy) { onDownload(meta) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconCircle(Icons.Outlined.AttachFile, size = 36.dp)
                    Column(Modifier.weight(1f)) {
                        Text(
                            meta.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${meta.mime}  ${formatMailBytes(meta.size)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        Icons.Outlined.Download,
                        contentDescription = "Download ${meta.name}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmailToggleChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = PillShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.clickable { onClick() },
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = GeistMono,
            ),
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

/**
 * HTML mail in a locked-down WebView: JavaScript off, DOM storage
 * off, network loads blocked (remote images/trackers never fetch),
 * active tags stripped before load. Height is capped; the view
 * scrolls internally for long messages.
 */
@Composable
private fun EmailHtmlView(html: String) {
    val scheme = MaterialTheme.colorScheme
    val wrapped = remember(html, scheme) {
        wrapMailHtml(
            sanitizeMailHtml(html),
            bg = scheme.surface, fg = scheme.onSurface,
            link = scheme.primary,
        )
    }
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = false
                settings.domStorageEnabled = false
                settings.blockNetworkLoads = true
                settings.loadsImagesAutomatically = false
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
        update = { view ->
            if (view.tag != wrapped) {
                view.tag = wrapped
                view.loadDataWithBaseURL(
                    null, wrapped, "text/html", "utf-8", null,
                )
            }
        },
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = 60.dp, max = 480.dp),
    )
}

private fun sanitizeMailHtml(html: String): String {
    var out = html
    out = out.replace(
        Regex(
            "<(script|iframe|object|embed|form|base|meta|link)" +
                "\\b[^>]*>.*?</\\1\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ),
        "",
    )
    out = out.replace(
        Regex(
            "<(script|iframe|object|embed|form|base|meta|link)\\b[^>]*/?>",
            RegexOption.IGNORE_CASE,
        ),
        "",
    )
    out = out.replace(
        Regex("\\son\\w+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)",
            RegexOption.IGNORE_CASE),
        "",
    )
    out = out.replace(
        Regex(
            "(href|src)\\s*=\\s*([\"'])\\s*javascript:[^\"']*\\2",
            RegexOption.IGNORE_CASE,
        ),
        "$1=$2#$2",
    )
    return out
}

private fun wrapMailHtml(
    body: String,
    bg: Color,
    fg: Color,
    link: Color,
): String {
    fun hex(c: Color): String =
        "#%06x".format(c.toArgb() and 0xFFFFFF)
    return "<!DOCTYPE html><html><head>" +
        "<meta name=\"viewport\" content=\"width=device-width, " +
        "initial-scale=1\">" +
        "<style>body{font-family:sans-serif;font-size:15px;" +
        "line-height:1.45;margin:0;padding:2px;word-wrap:break-word;" +
        "background:" + hex(bg) + ";color:" + hex(fg) + "}" +
        "a{color:" + hex(link) + "}" +
        "img{max-width:100%;height:auto}table{max-width:100%}" +
        "pre{white-space:pre-wrap}</style></head><body>" +
        body + "</body></html>"
}

// ── Compose ──────────────────────────────────────────────────────────

@Composable
private fun EmailComposePage(
    mode: ComposeMode,
    to: String,
    cc: String,
    bcc: String,
    subject: String,
    body: String,
    attachments: List<MailOutgoingAttachment>,
    includeOriginal: Boolean,
    draftRestored: Boolean,
    busy: Boolean,
    onTo: (String) -> Unit,
    onCc: (String) -> Unit,
    onBcc: (String) -> Unit,
    onSubject: (String) -> Unit,
    onBody: (String) -> Unit,
    onIncludeOriginal: (Boolean) -> Unit,
    onAttach: () -> Unit,
    onRemoveAttachment: (Int) -> Unit,
    onDiscard: () -> Unit,
    onSaveDraft: () -> Unit,
    onSend: () -> Unit,
) {
    var showCcBcc by remember {
        mutableStateOf(cc.isNotBlank() || bcc.isNotBlank())
    }
    if (draftRestored) {
        Text(
            "Unsent draft restored.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (mode != ComposeMode.REPLY && mode != ComposeMode.REPLY_ALL) {
        OutlinedTextField(
            value = to,
            onValueChange = onTo,
            label = { Text("To") },
            singleLine = false,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        Text(
            "Replying to $to",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (showCcBcc) {
        OutlinedTextField(
            value = cc,
            onValueChange = onCc,
            label = { Text("Cc") },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = bcc,
            onValueChange = onBcc,
            label = { Text("Bcc") },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        TextButton(onClick = { showCcBcc = true }) {
            Text("Add Cc / Bcc")
        }
    }
    if (mode != ComposeMode.REPLY && mode != ComposeMode.REPLY_ALL) {
        OutlinedTextField(
            value = subject,
            onValueChange = onSubject,
            label = { Text("Subject") },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (mode == ComposeMode.FORWARD) {
        Text(
            "Your note goes above the forwarded message.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    OutlinedTextField(
        value = body,
        onValueChange = onBody,
        label = { Text("Message") },
        minLines = 8,
        modifier = Modifier.fillMaxWidth(),
    )
    if (mode == ComposeMode.FORWARD) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Include original attachments",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Re-attached by the script, within the send cap.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = includeOriginal,
                onCheckedChange = onIncludeOriginal,
            )
        }
    }
    attachments.forEachIndexed { index, attachment ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Outlined.AttachFile,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "${attachment.name}  " +
                    formatMailBytes(attachment.bytes.size.toLong()),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { onRemoveAttachment(index) }) {
                Icon(Icons.Outlined.Close, "Remove attachment")
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onAttach, enabled = !busy) {
            Icon(Icons.Outlined.AttachFile, null, Modifier.size(18.dp))
            Text(" Attach")
        }
        OutlinedButton(onClick = onSaveDraft, enabled = !busy) {
            Text("Save draft")
        }
        OutlinedButton(onClick = onDiscard, enabled = !busy) {
            Text("Discard")
        }
    }
    Button(
        onClick = onSend,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(18.dp))
        Text(" Send")
    }
}

// ── Account dialog ───────────────────────────────────────────────────

@Composable
private fun EmailAccountDialog(
    existing: MailAccount?,
    relayLabel: String,
    relayAvailable: Boolean,
    relayHint: String,
    onUseSameScript: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var scriptUrl by remember { mutableStateOf(existing?.scriptUrl ?: "") }
    var authKey by remember { mutableStateOf(existing?.authKey ?: "") }
    val linked = existing?.relayDeploymentId() != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (existing == null) "Add mail account" else "Edit account")
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (existing == null) {
                    // One tap, no separate entry: link to the
                    // selected relay deployment.
                    Text(
                        "Use same script",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (relayAvailable) {
                            "Reuse your selected relay deployment " +
                                "($relayLabel) as the mail account. " +
                                "URL and AUTH_KEY follow the relay " +
                                "automatically — nothing to type. " +
                                "Its Code.gs must include the Gmail " +
                                "section: run authorizeSitra, " +
                                "approve Gmail, deploy a new " +
                                "version, or Google returns 403 " +
                                "for mail and relay."
                        } else {
                            relayHint
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onUseSameScript,
                        enabled = relayAvailable,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Link, null, Modifier.size(18.dp))
                        Text(" Use same script")
                    }
                    Text(
                        "Or add a separate deployment manually:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (linked) {
                    Text(
                        "Linked to your relay deployment. Its URL " +
                            "and AUTH_KEY follow Setup, then " +
                            "Deployments, automatically — there is " +
                            "no separate entry to edit. Renaming " +
                            "or removing this account does not " +
                            "change the relay. To use a different " +
                            "script, remove this account and add " +
                            "one manually.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "One Apps Script deployment per Gmail " +
                            "account. Deploy Code.gs as Web App " +
                            "(Execute as Me, access Anyone), " +
                            "approve Gmail access, then paste the " +
                            "/exec URL and its AUTH_KEY. Stored " +
                            "encrypted on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!linked) {
                    OutlinedTextField(
                        value = scriptUrl,
                        onValueChange = { scriptUrl = it },
                        label = {
                            Text("Script /exec URL or deployment ID")
                        },
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = authKey,
                        onValueChange = { authKey = it },
                        label = { Text("AUTH_KEY") },
                        singleLine = true,
                        visualTransformation =
                            PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name.trim(), scriptUrl, authKey.trim()) },
            ) {
                Text(if (linked) "Rename" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

// ── Last-fetch tag (same thresholds/colors as Telegram) ─────────────

private val MailTagGreen = Color(0xFF12B76A)
private val MailTagAmber = Color(0xFFF79009)
private val MailTagRed = Color(0xFFF04438)

@Composable
private fun EmailLastFetchTag(lastFetchAt: Long) {
    var now by remember {
        mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(25_000)
            now = System.currentTimeMillis()
        }
    }
    val ageMs = if (lastFetchAt > 0) {
        (now - lastFetchAt).coerceAtLeast(0L)
    } else {
        -1L
    }
    val label = when {
        ageMs < 0 -> "never"
        ageMs < 60_000 -> "just now"
        ageMs < 3_600_000 -> "${ageMs / 60_000}m ago"
        ageMs < 86_400_000 -> "${ageMs / 3_600_000}h ago"
        else -> "${ageMs / 86_400_000}d ago"
    }
    val dotColor = when {
        ageMs < 0 -> MaterialTheme.colorScheme.onSurfaceVariant
        ageMs < 5 * 60_000 -> MailTagGreen
        ageMs <= 60 * 60_000 -> MailTagAmber
        else -> MailTagRed
    }
    Surface(
        shape = PillShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier.size(6.dp).clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = GeistMono,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

// ── Small helpers ────────────────────────────────────────────────────

private fun displayName(from: String): String {
    val name = from.substringBefore("<").trim().trim('"')
    return name.ifBlank { extractEmail(from).ifBlank { from } }
}

private fun extractEmail(from: String): String {
    val match = Regex("<([^>]+)>").find(from)
    return (match?.groupValues?.get(1) ?: from).trim()
}

private fun replySubject(subject: String): String =
    if (subject.startsWith("Re:", ignoreCase = true)) {
        subject
    } else {
        "Re: $subject"
    }

private fun forwardSubject(subject: String): String =
    if (subject.startsWith("Fwd:", ignoreCase = true)) {
        subject
    } else {
        "Fwd: $subject"
    }

private fun quotePlain(message: MailMessage?): String {
    if (message == null) return ""
    val quoted = message.plain.lines()
        .joinToString("\n") { "> $it" }
    return "On ${formatMailDateTime(message.dateMs)}, " +
        "${message.from} wrote:\n$quoted"
}

private fun formatMailDate(ms: Long): String {
    if (ms <= 0) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    val pattern = when {
        now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) ==
            then.get(Calendar.DAY_OF_YEAR) -> "HH:mm"
        now.get(Calendar.YEAR) == then.get(Calendar.YEAR) -> "MMM d"
        else -> "yyyy-MM-dd"
    }
    return SimpleDateFormat(pattern, Locale.US).format(Date(ms))
}

private fun formatMailDateTime(ms: Long): String {
    if (ms <= 0) return ""
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))
}

private fun formatMailBytes(size: Long): String = when {
    size < 1024 -> "$size B"
    size < 1024 * 1024 -> "%.0f KB".format(size / 1024.0)
    else -> "%.1f MB".format(size / (1024.0 * 1024))
}
