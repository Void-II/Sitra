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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    val otherDeviceLink by TelegramManager.otherDeviceLink.collectAsState()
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
        PageHeader("Telegram", "Chats through the G-net proxy.")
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
                                "this phone. With the proxy toggle on, " +
                                "TDLib connects through the local " +
                                "G-net SOCKS5 proxy before login, so " +
                                "start the VPN or proxy first.",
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Via G-net proxy",
                            Modifier.weight(1f),
                        )
                        Switch(
                            checked = creds.useProxy,
                            onCheckedChange = {
                                creds = creds.copy(useProxy = it)
                            },
                        )
                    }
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
                                        Modifier.height(20.dp),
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
                                        firstName, lastName,
                                    )
                                },
                                enabled = firstName.isNotBlank(),
                                shape = PillShape,
                                modifier = Modifier.fillMaxWidth()
                                    .height(48.dp),
                            ) { Text("Register") }
                        }
                        TgAuth.WAIT_OTHER_DEVICE -> {
                            Text(
                                "Open this link on a device where " +
                                    "you are already logged in, or " +
                                    "scan it as a QR code:",
                                style = MaterialTheme.typography
                                    .bodyMedium,
                            )
                            Text(
                                otherDeviceLink ?: "",
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .primary,
                            )
                        }
                        else -> {
                            Button(
                                onClick = {
                                    TelegramCredentials.save(context, creds)
                                    TelegramManager.start(
                                        context,
                                        creds.apiId.toIntOrNull() ?: 0,
                                        creds.apiHash,
                                        creds.useProxy,
                                        settings.socksPort,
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
