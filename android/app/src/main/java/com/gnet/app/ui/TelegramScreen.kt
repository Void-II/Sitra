package com.gnet.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Send
import android.content.Intent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.data.UtilityAccounts
import com.gnet.app.telegram.TelegramCredentials
import com.gnet.app.telegram.TelegramManager
import com.gnet.app.telegram.TgAuth

@Composable
fun TelegramScreen(vm: GNetViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val auth by TelegramManager.auth.collectAsState()
    val error by TelegramManager.error.collectAsState()
    val status by TelegramManager.status.collectAsState()
    val chats by TelegramManager.chats.collectAsState()
    val messages by TelegramManager.messages.collectAsState()
    val openChatId by TelegramManager.openChatId.collectAsState()
    var creds by remember {
        mutableStateOf(TelegramCredentials.load(context))
    }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var firstName by remember { mutableStateOf("") }
    var lastName by remember { mutableStateOf("") }
    var sessionImport by remember { mutableStateOf("") }
    var useSession by remember { mutableStateOf(false) }
    var confirmExport by remember { mutableStateOf(false) }
    var exportedSession by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val hasSession = remember(auth) {
        TelegramManager.hasStoredSession(context)
    }

    if (confirmExport) {
        AlertDialog(
            onDismissRequest = { confirmExport = false },
            title = { Text("Export session?") },
            text = {
                Text(
                    "A Telethon session string gives full access " +
                        "to your Telegram account, with no login " +
                        "code needed. Anyone who gets it can read " +
                        "and send as you. Only export it to a " +
                        "place you control, and never share it.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmExport = false
                    exportedSession =
                        TelegramManager.exportSession(context)
                            .ifBlank { null }
                }) { Text("Export") }
            },
            dismissButton = {
                TextButton(onClick = { confirmExport = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    exportedSession?.let { session ->
        AlertDialog(
            onDismissRequest = { exportedSession = null },
            title = { Text("Session string") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Full account access. Keep it secret.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedTextField(
                        session, {},
                        readOnly = true,
                        visualTransformation =
                            PasswordVisualTransformation(),
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(session))
                }) { Text("Copy") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, session)
                        }
                        context.startActivity(
                            Intent.createChooser(
                                intent, "Export session",
                            ),
                        )
                    }) { Text("Share") }
                    TextButton(
                        onClick = { exportedSession = null },
                    ) { Text("Close") }
                }
            },
        )
    }

    DisposableEffect(Unit) {
        TelegramManager.setPolling(true)
        onDispose { TelegramManager.setPolling(false) }
    }

    val openChat = chats.firstOrNull { it.id == openChatId }
    if (auth == TgAuth.READY && openChat != null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 8.dp),
            ) {
                IconButton(onClick = { TelegramManager.closeChat() }) {
                    Icon(Icons.Outlined.ArrowBack, "Back to chats")
                }
                Text(
                    openChat.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            val listState = rememberLazyListState()
            LaunchedEffect(messages.size) {
                if (messages.isNotEmpty()) {
                    listState.animateScrollToItem(messages.lastIndex)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(messages, key = { it.id }) { message ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = if (message.outgoing) {
                            Arrangement.End
                        } else {
                            Arrangement.Start
                        },
                    ) {
                        RelayCard(
                            containerColor = if (message.outgoing) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                        ) {
                            Text(
                                message.text,
                                Modifier.padding(
                                    horizontal = 12.dp, vertical = 8.dp,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
            Row(
                Modifier.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    draft, { draft = it },
                    placeholder = { Text("Message") },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                )
                IconButton(onClick = {
                    TelegramManager.sendText(draft)
                    draft = ""
                }) {
                    Icon(Icons.Outlined.Send, "Send message")
                }
            }
        }
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader(
            "Telegram",
            if (settings.useGnetFor("telegram")) {
                "Chats through the G-net relay."
            } else {
                "Chats direct from the app (Use G-net off)."
            },
        )
        // Multi-account: switch/add/remove; each account keeps its
        // own session + api pair, encrypted.
        var tgAccounts by remember {
            mutableStateOf(TelegramCredentials.accounts(context))
        }
        var accountMenu by remember { mutableStateOf(false) }
        var showAddAccount by remember { mutableStateOf(false) }
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Account",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    Text(
                        tgAccounts.activeTg?.name
                            ?.ifBlank { "Account" } ?: "Account",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable {
                            accountMenu = true
                        },
                    )
                    DropdownMenu(
                        expanded = accountMenu,
                        onDismissRequest = { accountMenu = false },
                    ) {
                        tgAccounts.tgAccounts.forEach { account ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        account.name
                                            .ifBlank { "Account" },
                                        maxLines = 1,
                                    )
                                },
                                leadingIcon = {
                                    if (account.id ==
                                        tgAccounts.activeTg?.id
                                    ) {
                                        SelectedMark()
                                    } else {
                                        Spacer(Modifier.size(18.dp))
                                    }
                                },
                                onClick = {
                                    accountMenu = false
                                    TelegramManager.switchAccount(
                                        context, account.id, settings,
                                    )
                                    tgAccounts =
                                        UtilityAccounts.load(context)
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = { showAddAccount = true }) {
                    Text("Add")
                }
                if (tgAccounts.tgAccounts.size > 1) {
                    TextButton(onClick = {
                        tgAccounts.activeTg?.let {
                            TelegramManager.removeAccount(
                                context, it.id,
                            )
                        }
                        tgAccounts = UtilityAccounts.load(context)
                    }) { Text("Remove") }
                }
            }
        }
        if (showAddAccount) {
            var newName by remember { mutableStateOf("") }
            var newSession by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showAddAccount = false },
                title = { Text("Add Telegram account") },
                text = {
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            newName, { newName = it },
                            label = { Text("Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            newSession, { newSession = it },
                            label = {
                                Text(
                                    "Session string (optional; " +
                                        "blank = phone login)",
                                )
                            },
                            visualTransformation =
                                PasswordVisualTransformation(),
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showAddAccount = false
                            TelegramManager.addAccount(
                                context = context,
                                name = newName.trim(),
                                session = newSession,
                                apiId = creds.apiId,
                                apiHash = creds.apiHash,
                                phone = "",
                                settings = settings,
                            )
                            tgAccounts =
                                UtilityAccounts.load(context)
                        },
                        shape = PillShape,
                    ) { Text("Add") }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showAddAccount = false },
                    ) { Text("Cancel") }
                },
            )
        }
        SmallChip(status)
        if (auth == TgAuth.READY) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallChip("Logged in")
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = { TelegramManager.loadChats() },
                    shape = PillShape,
                ) { Text("Refresh") }
                OutlinedButton(
                    onClick = { TelegramManager.logOut() },
                    shape = PillShape,
                ) { Text("Log out") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Session",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "Export session",
                    "Exports the current Telethon session " +
                        "string so you can log in elsewhere " +
                        "without a code. It gives full access " +
                        "to your Telegram account: treat it " +
                        "like a password and never share it.",
                )
                OutlinedButton(
                    onClick = { confirmExport = true },
                    shape = PillShape,
                ) { Text("Export session") }
            }
            if (chats.isEmpty()) {
                Text(
                    "No chats loaded yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            chats.forEach { chat ->
                RelayCard {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { TelegramManager.openChat(chat.id) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                chat.title,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (chat.lastMessage.isNotEmpty()) {
                                Text(
                                    chat.lastMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (chat.unread > 0) SmallChip("${chat.unread}")
                    }
                }
            }
        } else {
            RelayCard {
                Column(
                    Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Telegram login",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        InfoButton(
                            "Telegram login",
                            "Create your own api_id and api_hash at " +
                                "my.telegram.org, API development " +
                                "tools. They are stored encrypted on " +
                                "this phone. Telegram traffic rides " +
                                "the Apps Script relay as MTProto " +
                                "HTTP transport, so configure a " +
                                "deployment and auth key first.",
                        )
                    }
                    OutlinedTextField(
                        creds.apiId,
                        { creds = creds.copy(apiId = it.filter { c -> c.isDigit() }) },
                        label = { Text("api_id") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        creds.apiHash,
                        { creds = creds.copy(apiHash = it.trim()) },
                        label = { Text("api_hash") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    when (auth) {
                        TgAuth.WAIT_PHONE -> {
                            OutlinedTextField(
                                creds.phone,
                                { creds = creds.copy(phone = it) },
                                label = { Text("Phone number") },
                                placeholder = { Text("+98...") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Phone,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = {
                                    TelegramCredentials.save(context, creds)
                                    TelegramManager.submitPhone(creds.phone)
                                },
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(48.dp),
                            ) { Text("Send code") }
                        }
                        TgAuth.WAIT_CODE -> {
                            OutlinedTextField(
                                code, { code = it },
                                label = { Text("Login code") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedButton(
                                onClick = { TelegramManager.resendCode() },
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(44.dp),
                            ) { Text("Resend code") }
                            Button(
                                onClick = { TelegramManager.submitCode(code) },
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(48.dp),
                            ) { Text("Verify code") }
                        }
                        TgAuth.WAIT_PASSWORD -> {
                            OutlinedTextField(
                                password, { password = it },
                                label = { Text("2FA password") },
                                singleLine = true,
                                visualTransformation =
                                    PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = {
                                    TelegramManager.submitPassword(password)
                                },
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(48.dp),
                            ) { Text("Verify password") }
                        }
                        TgAuth.SENDING_CODE -> {
                            Row(
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(10.dp),
                            ) {
                                androidx.compose.material3
                                    .CircularProgressIndicator(
                                        modifier = Modifier
                                            .size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                Text(status)
                            }
                            OutlinedButton(
                                onClick = {
                                    TelegramManager.resetSession()
                                },
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(44.dp),
                            ) { Text("Cancel and reset session") }
                        }
                        TgAuth.WAIT_REGISTRATION -> {
                            OutlinedTextField(
                                firstName, { firstName = it },
                                label = { Text("First name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                lastName, { lastName = it },
                                label = { Text("Last name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = {
                                    TelegramManager.registerUser(
                                        firstName, lastName, code,
                                    )
                                },
                                enabled = firstName.isNotBlank(),
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(48.dp),
                            ) { Text("Register") }
                        }
                        else -> {
                            Button(
                                onClick = {
                                    TelegramCredentials.save(context, creds)
                                    TelegramManager.start(
                                        context,
                                        creds.apiId.toIntOrNull() ?: 0,
                                        creds.apiHash,
                                        settings,
                                    )
                                },
                                enabled = creds.apiId.isNotBlank() &&
                                    creds.apiHash.isNotBlank() &&
                                    auth != TgAuth.STARTING,
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Text(
                                    if (auth == TgAuth.STARTING) {
                                        "Starting..."
                                    } else {
                                        "Start Telegram"
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = useSession,
                            onCheckedChange = { useSession = it },
                        )
                        Text(
                            "Login with session string",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                                .clickable { useSession = !useSession },
                        )
                        InfoButton(
                            "Login with session string",
                            "If Telegram will not send a login " +
                                "code to this app, generate a " +
                                "Telethon session string on your " +
                                "own computer with the same api_id " +
                                "and api_hash above, then paste it " +
                                "here. Generate it locally only and " +
                                "never share it: a session string " +
                                "gives full access to your Telegram " +
                                "account. It is stored encrypted on " +
                                "this phone, the same as a session " +
                                "from logging in here.",
                        )
                    }
                    if (useSession) {
                        OutlinedTextField(
                            sessionImport, { sessionImport = it },
                            label = { Text("Telethon session string") },
                            visualTransformation =
                                PasswordVisualTransformation(),
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            onClick = {
                                val pasted = sessionImport
                                sessionImport = ""
                                TelegramCredentials.save(context, creds)
                                TelegramManager.importSession(
                                    context,
                                    creds.apiId.toIntOrNull() ?: 0,
                                    creds.apiHash,
                                    settings,
                                    pasted,
                                )
                            },
                            enabled = sessionImport.isNotBlank() &&
                                creds.apiId.isNotBlank() &&
                                creds.apiHash.isNotBlank() &&
                                auth != TgAuth.STARTING,
                            shape = PillShape,
                            modifier = Modifier.fillMaxWidth()
                                .height(48.dp),
                        ) { Text("Import session") }
                    }
                    if (hasSession) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                        ) {
                            Text(
                                "Stored session",
                                style = MaterialTheme.typography
                                    .titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            InfoButton(
                                "Export session",
                                "Exports the stored Telethon " +
                                    "session string so you can " +
                                    "log in elsewhere without a " +
                                    "code. It gives full access " +
                                    "to your Telegram account: " +
                                    "treat it like a password " +
                                    "and never share it.",
                            )
                            OutlinedButton(
                                onClick = { confirmExport = true },
                                shape = PillShape,
                            ) { Text("Export session") }
                        }
                    }
                    if (auth != TgAuth.IDLE) {
                        OutlinedButton(
                            onClick = {
                                TelegramManager.resetSession()
                            },
                            shape = PillShape,
                            modifier = Modifier.fillMaxWidth()
                                .height(44.dp),
                        ) { Text("Reset session") }
                    }
                    if (error != null) {
                        Text(
                            error!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
