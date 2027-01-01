package com.gnet.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.activity.compose.BackHandler
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Gif
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import androidx.core.content.FileProvider
import com.gnet.app.data.UtilityAccounts
import com.gnet.app.telegram.TelegramCredentials
import com.gnet.app.telegram.TelegramManager
import com.gnet.app.telegram.TgAuth
import com.gnet.app.telegram.TgChat
import com.gnet.app.telegram.TgEntity
import com.gnet.app.telegram.TgSearchHit
import com.gnet.app.telegram.TgMedia
import com.gnet.app.telegram.TgMessage
import com.gnet.app.telegram.outgoingRead
import com.gnet.app.telegram.tgEntitySpans
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.zip.GZIPInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Calendar

@Composable
fun TelegramScreen(vm: GNetViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val auth by TelegramManager.auth.collectAsState()
    val error by TelegramManager.error.collectAsState()
    val status by TelegramManager.status.collectAsState()
    val chats by TelegramManager.chats.collectAsState()
    val openChatId by TelegramManager.openChatId.collectAsState()
    val profileOpen by TelegramManager.profileOpen.collectAsState()
    val notice by TelegramManager.notice.collectAsState()
    val ghostMode by TelegramManager.ghostMode.collectAsState()
    val loadingChats by TelegramManager.loadingChats.collectAsState()
    val viewer by TelegramManager.viewer.collectAsState()
    val openUrl by TelegramManager.openUrl.collectAsState()
    // Last-session restore: reopen on the last page (dialogs,
    // chat or profile) from cache on the first frame, before
    // any connect/fetch. Once per account per process, so
    // leaving and re-entering the utility keeps live state
    // with no refetch; the LaunchedEffect below still
    // auto-starts a stopped client, whose READY refresh
    // updates the restored page in the background.
    remember(context) {
        TelegramManager.restoreLastSession(context)
        true
    }
    LaunchedEffect(notice) {
        notice?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            TelegramManager.clearNotice()
        }
    }
    LaunchedEffect(openUrl) {
        openUrl?.let {
            openExternalUrl(context, it)
            TelegramManager.clearOpenUrl()
        }
    }
    var creds by remember {
        mutableStateOf(TelegramCredentials.load(context))
    }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var firstName by remember { mutableStateOf("") }
    var lastName by remember { mutableStateOf("") }
    var sessionImport by remember { mutableStateOf("") }
    var useSession by remember { mutableStateOf(false) }
    var confirmExport by remember { mutableStateOf(false) }
    // Contacts / settings: one level above dialogs (or above
    // profile when opened from there); back steps here first.
    var extraPage by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    BackHandler(enabled = extraPage != null && viewer == null) {
        extraPage = null
    }
    var confirmLogout by remember { mutableStateOf(false) }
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
    if (confirmLogout) {
        var terminate by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Log out?") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "This removes the account from Sitra: " +
                            "the saved session and cached chats " +
                            "and media on this phone are deleted. " +
                            "The session itself stays valid, so " +
                            "it keeps working wherever else it " +
                            "is used.",
                    )
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = terminate,
                            onCheckedChange = { terminate = it },
                        )
                        Text(
                            "Terminate session",
                            modifier = Modifier.weight(1f)
                                .clickable {
                                    terminate = !terminate
                                },
                        )
                    }
                    Text(
                        "Also terminate the session on " +
                            "Telegram's servers. It will stop " +
                            "working everywhere and cannot be " +
                            "reused.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    TelegramManager.logOut(terminate)
                }) { Text("Log out") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmLogout = false },
                ) { Text("Cancel") }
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
        // Stop (Utilities) must also silence playback; leaving
        // the Telegram page entirely releases the player. The
        // player itself is file-level state, so it survives
        // dialogs <-> chat <-> profile navigation inside here.
        val stopPlayback = { TgAudioPlayer.stop() }
        TelegramManager.onStopPlayback = stopPlayback
        onDispose {
            TelegramManager.setPolling(false)
            if (TelegramManager.onStopPlayback === stopPlayback) {
                TelegramManager.onStopPlayback = null
            }
            TgAudioPlayer.stop()
        }
    }
    // Reopening the utility restarts a stopped client by itself
    // (Stop keeps the account/session; it is not log-out). Runs
    // once per entry into the page, only from IDLE with a stored
    // session, so reset/log-out inside the page do not loop.
    LaunchedEffect(Unit) {
        TelegramManager.loadGhostMode(context)
        if (TelegramManager.auth.value == TgAuth.IDLE &&
            TelegramManager.hasStoredSession(context)
        ) {
            val account =
                TelegramCredentials.accounts(context).activeTg
            val apiId = account?.apiId?.toIntOrNull()
                ?: creds.apiId.toIntOrNull() ?: 0
            val apiHash = account?.apiHash?.ifBlank { null }
                ?: creds.apiHash
            if (apiId != 0 && apiHash.isNotBlank()) {
                TelegramManager.start(
                    context, apiId, apiHash, settings,
                )
            }
        }
    }
    viewer?.let {
        MediaViewer(it)
        return
    }
    if (auth == TgAuth.READY || chats.isNotEmpty()) {
        when (extraPage) {
            "contacts" -> {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        TgContactsPage(
                            onBack = { extraPage = null },
                            onOpenChat = { contact ->
                                // Clear the contacts page first:
                                // it renders above the chat, so
                                // startChatWith alone left the
                                // user on Contacts.
                                extraPage = null
                                TelegramManager.startChatWith(
                                    contact.id, contact.name,
                                    contact.username, contact.kind,
                                )
                            },
                        )
                    }
                    TgMiniPlayerBar()
                }
                return
            }
            "settings" -> {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        TgSettingsPage { extraPage = null }
                    }
                    TgMiniPlayerBar()
                }
                return
            }
        }
    }

    val openChat = chats.firstOrNull { it.id == openChatId }
    if ((auth == TgAuth.READY || chats.isNotEmpty()) && profileOpen) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                TelegramProfileView {
                    extraPage = "settings"
                }
            }
            TgMiniPlayerBar()
        }
        return
    }
    if ((auth == TgAuth.READY || chats.isNotEmpty()) && openChat != null) {
        TelegramChatView(openChat)
        return
    }

    Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f)) {
    Column(
        Modifier.fillMaxSize().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.padding(horizontal = 20.dp)) {
        UtilityPageHeader(
            "Telegram",
            if (settings.useGnetFor("telegram")) {
                "Chats through the Sitra relay."
            } else {
                "Chats direct from the app (Use Sitra off)."
            },
        ) {
            // Refresh lives in the Telegram header row with
            // account/search/new/contacts/settings (below),
            // not alone on the title row.
            if (auth == TgAuth.READY || chats.isNotEmpty()) {
                LastFetchTag()
            }
        }
        }
        // Multi-account: switch/add/remove; each account keeps its
        // own session + api pair, encrypted.
        var tgAccounts by remember {
            mutableStateOf(TelegramCredentials.accounts(context))
        }
        var accountMenu by remember { mutableStateOf(false) }
        var showAddAccount by remember { mutableStateOf(false) }
        var editMenu by remember { mutableStateOf(false) }
        var showRename by remember { mutableStateOf(false) }
        val chatsReady = auth == TgAuth.READY || chats.isNotEmpty()
        var accountExpanded by rememberSaveable {
            mutableStateOf(false)
        }
        if (chatsReady) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        accountExpanded = !accountExpanded
                    },
                ) {
                    Text(
                        "Account" + if (ghostMode) {
                            " · ghost mode"
                        } else "",
                    )
                    Icon(
                        if (accountExpanded) {
                            Icons.Outlined.KeyboardArrowUp
                        } else {
                            Icons.Outlined.KeyboardArrowDown
                        },
                        if (accountExpanded) {
                            "Hide account"
                        } else "Show account",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (!chatsReady || accountExpanded) {
        Box(Modifier.padding(horizontal = 20.dp)) {
        RelayCard {
          Column(
            Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
            // Edit menu: rename / export session / log out.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    OutlinedButton(
                        onClick = { editMenu = true },
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            Icons.Outlined.Edit, null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("Edit", maxLines = 1)
                    }
                    DropdownMenu(
                        expanded = editMenu,
                        onDismissRequest = { editMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename account") },
                            onClick = {
                                editMenu = false
                                showRename = true
                            },
                        )
                        if (auth == TgAuth.READY || hasSession) {
                            DropdownMenuItem(
                                text = { Text("Export session") },
                                onClick = {
                                    editMenu = false
                                    confirmExport = true
                                },
                            )
                        }
                        if (auth == TgAuth.READY || hasSession) {
                            DropdownMenuItem(
                                text = { Text("Log out") },
                                onClick = {
                                    editMenu = false
                                    confirmLogout = true
                                },
                            )
                        }
                    }
                }
                InfoButton(
                    "Export session",
                    "Exports the current Telethon session " +
                        "string so you can log in elsewhere " +
                        "without a code. It gives full access " +
                        "to your Telegram account: treat it " +
                        "like a password and never share it. " +
                        "Log out also deletes this account's " +
                        "cached chats and media on this phone.",
                )
            }
            if (showRename) {
                var newName by remember {
                    mutableStateOf(
                        tgAccounts.activeTg?.name ?: "",
                    )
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
                                val activeId =
                                    tgAccounts.activeTg?.id
                                if (activeId != null) {
                                    tgAccounts =
                                        UtilityAccounts.update(
                                            context,
                                        ) { state ->
                                            state.copy(
                                                tgAccounts = state
                                                    .tgAccounts.map {
                                                        if (it.id ==
                                                            activeId
                                                        ) {
                                                            it.copy(
                                                                name =
                                                                    newName
                                                                        .trim(),
                                                            )
                                                        } else it
                                                    },
                                            )
                                        }
                                }
                                showRename = false
                            },
                            enabled = newName.isNotBlank(),
                            shape = PillShape,
                        ) { Text("Save") }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showRename = false },
                        ) { Text("Cancel") }
                    },
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Outlined.VisibilityOff, null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        "Ghost mode",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (ghostMode) {
                            "Chats are not marked read"
                        } else {
                            "Opening a chat marks it read"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                InfoButton(
                    "Ghost mode",
                    "While on, opening and reading chats sends " +
                        "no read mark, and unread counts stay " +
                        "exactly as Telegram reports them. " +
                        "Turn it off and opening a chat marks " +
                        "it read and clears its unread count.",
                )
                Switch(
                    checked = ghostMode,
                    onCheckedChange = {
                        TelegramManager.setGhostMode(context, it)
                    },
                )
            }
          }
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
        if (status.isNotBlank() && auth != TgAuth.READY) {
            Box(Modifier.padding(horizontal = 20.dp)) {
                SmallChip(status)
            }
        }
        if (chatsReady) {
            // Cached chats render instantly on reopen while the
            // client reconnects/refreshes in the background.
            TelegramChatList(
                chats, Modifier.weight(1f),
                onOpenContacts = { extraPage = "contacts" },
                onOpenSettings = { extraPage = "settings" },
                onRefresh = { TelegramManager.loadChats() },
                refreshing = loadingChats,
                onOpenOwnProfile = {
                    TelegramManager.openOwnProfile()
                },
                onToggleAccount = {
                    accountExpanded = !accountExpanded
                },
                accounts = tgAccounts.tgAccounts.map { account ->
                    TgAccountOption(
                        id = account.id,
                        name = account.name.ifBlank { "Account" },
                        active = account.id ==
                            tgAccounts.activeTg?.id,
                    )
                },
                onSwitchAccount = { accountId ->
                    TelegramManager.switchAccount(
                        context, accountId, settings,
                    )
                    tgAccounts = UtilityAccounts.load(context)
                },
            )
        } else {
            Column(
                Modifier.weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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
            Spacer(Modifier.height(16.dp))
            }
        }
    }
    }
    TgMiniPlayerBar()
    }
}

// ── Chat list (Telegram-style) ───────────────────────────────────
//
// Folder tabs, stories row, archived page, pinned/saved first,
// tap-hold options (no swipe), search over chats/messages.
// The list is a LazyColumn with stable keys/content types and
// all filtering/sorting is remembered off the composition path:
// the old layout composed every chat card eagerly inside a
// verticalScroll column, which was the main list jank.

private data class TgAccountOption(
    val id: String,
    val name: String,
    val active: Boolean,
)

private data class TgListTab(
    val key: String,
    val title: String,
    val unread: Int,
    /** True when every unread chat in the tab is muted. */
    val unreadMuted: Boolean = false,
)

@Composable
private fun TelegramChatList(
    chats: List<TgChat>,
    modifier: Modifier = Modifier,
    onOpenContacts: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onRefresh: () -> Unit = {},
    refreshing: Boolean = false,
    onOpenOwnProfile: () -> Unit = {},
    onToggleAccount: () -> Unit = {},
    accounts: List<TgAccountOption> = emptyList(),
    onSwitchAccount: (String) -> Unit = {},
) {
    val folders by TelegramManager.folders.collectAsState()
    val stories by TelegramManager.stories.collectAsState()
    val searchHits by TelegramManager.searchHits.collectAsState()
    val searching by TelegramManager.searching.collectAsState()

    var selectedTab by rememberSaveable { mutableStateOf("all") }
    var archivedOpen by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var accountMenu by remember { mutableStateOf(false) }
    var menuChatId by remember { mutableStateOf<Long?>(null) }
    // (chatId, "clear" | "delete") awaiting confirmation.
    var confirm by remember {
        mutableStateOf<Pair<Long, String>?>(null)
    }
    var showJoin by remember { mutableStateOf(false) }

    // Back steps one level: search/archived -> chat list. (This
    // handler is innermost while open, so it wins over App.kt's
    // stack handler; it is disabled the moment neither is open.)
    BackHandler(enabled = archivedOpen || searchOpen) {
        if (searchOpen) {
            searchOpen = false
            query = ""
            TelegramManager.clearSearch()
        } else {
            archivedOpen = false
        }
    }

    LaunchedEffect(searchOpen, query) {
        if (!searchOpen) return@LaunchedEffect
        if (query.isBlank()) {
            TelegramManager.clearSearch()
            return@LaunchedEffect
        }
        delay(350)
        TelegramManager.searchAll(query.trim())
    }

    val tabs = remember(chats, folders) {
        val active = chats.filter { !it.archived }
        fun unreadOf(list: List<TgChat>) = list.sumOf { it.unread }
        fun mutedOnly(list: List<TgChat>) =
            list.any { it.unread > 0 } &&
                list.none { it.unread > 0 && !it.muted }
        val result = mutableListOf(
            TgListTab(
                "all", "All", unreadOf(active), mutedOnly(active),
            ),
        )
        if (folders.isNotEmpty()) {
            folders.forEach { folder ->
                val inFolder = active.filter {
                    folder.id in it.folderIds
                }
                result += TgListTab(
                    "folder:${folder.id}", folder.title,
                    unreadOf(inFolder), mutedOnly(inFolder),
                )
            }
        } else {
            val auto = listOf(
                Triple("personal", "Personal") { c: TgChat ->
                    c.kind == "user" || c.isSaved
                },
                Triple("groups", "Groups") { c: TgChat ->
                    c.kind == "group"
                },
                Triple("channels", "Channels") { c: TgChat ->
                    c.kind == "channel"
                },
                Triple("bots", "Bots") { c: TgChat ->
                    c.kind == "bot"
                },
                Triple("unread", "Unread") { c: TgChat ->
                    c.unread > 0 || c.mentionUnread > 0
                },
            )
            auto.forEach { (key, title, match) ->
                val inTab = active.filter(match)
                if (inTab.isNotEmpty()) {
                    result += TgListTab(
                        key, title, unreadOf(inTab),
                        mutedOnly(inTab),
                    )
                }
            }
        }
        result
    }
    val effectiveTab = if (tabs.any { it.key == selectedTab }) {
        selectedTab
    } else {
        "all"
    }
    val archivedCount = remember(chats) {
        chats.count { it.archived }
    }
    val archivedUnread = remember(chats) {
        chats.filter { it.archived }.sumOf { it.unread }
    }
    val archivedUnreadMuted = remember(chats) {
        val archived = chats.filter { it.archived }
        archived.any { it.unread > 0 } &&
            archived.none { it.unread > 0 && !it.muted }
    }
    val chatsById = remember(chats) { chats.associateBy { it.id } }

    // Filter + order once per input change, never per frame:
    // Saved Messages first, then pinned in the manager's pinned
    // order, then the rest newest-first (stable, so a manager
    // order with no dates is preserved).
    val visible = remember(
        chats, effectiveTab, archivedOpen, searchOpen, query,
    ) {
        var list = chats.filter { it.archived == archivedOpen }
        if (!archivedOpen) {
            list = when {
                effectiveTab == "all" -> list
                effectiveTab.startsWith("folder:") -> {
                    val folderId = effectiveTab
                        .removePrefix("folder:").toIntOrNull()
                    list.filter { folderId in it.folderIds }
                }
                effectiveTab == "personal" -> list.filter {
                    it.kind == "user" || it.isSaved
                }
                effectiveTab == "groups" ->
                    list.filter { it.kind == "group" }
                effectiveTab == "channels" ->
                    list.filter { it.kind == "channel" }
                effectiveTab == "bots" ->
                    list.filter { it.kind == "bot" }
                effectiveTab == "unread" -> list.filter {
                    it.unread > 0 || it.mentionUnread > 0
                }
                else -> list
            }
        }
        if (searchOpen && query.isNotBlank()) {
            val q = query.trim()
            list = list.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.username.contains(q, ignoreCase = true) ||
                    it.lastMessage.contains(q, ignoreCase = true)
            }
        }
        val saved = list.filter { it.isSaved }
        val pinned = list.filter { !it.isSaved && it.pinned }
        val rest = list.filter { !it.isSaved && !it.pinned }
            .sortedByDescending { it.lastDate }
        saved + pinned + rest
    }

    val onOpenChat = remember<(Long) -> Unit> {
        { id -> TelegramManager.openChat(id) }
    }
    val onLongPressChat = remember<(Long) -> Unit> {
        { id -> menuChatId = id }
    }

    if (showJoin) {
        var target by remember { mutableStateOf("") }
        var param by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showJoin = false },
            title = { Text("New chat") },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        target, { target = it },
                        label = { Text("Link, @username or id") },
                        placeholder = { Text("t.me/... or @name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        param, { param = it },
                        label = {
                            Text(
                                "Bot start parameter (optional)",
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = {
                            showJoin = false
                            TelegramManager.join(target)
                        },
                        enabled = target.isNotBlank(),
                    ) { Text("Join") }
                    TextButton(
                        onClick = {
                            showJoin = false
                            TelegramManager.startBot(target, param)
                        },
                        enabled = target.isNotBlank(),
                    ) { Text("Start bot") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showJoin = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    menuChatId?.let { id ->
        chatsById[id]?.let { chat ->
            AlertDialog(
                onDismissRequest = { menuChatId = null },
                title = {
                    Text(
                        chat.title, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                text = {
                    Column {
                        MenuRow(
                            if (chat.pinned) {
                                "Unpin"
                            } else "Pin",
                            Icons.Outlined.PushPin,
                        ) {
                            menuChatId = null
                            TelegramManager.pinChat(
                                id, !chat.pinned,
                            )
                        }
                        MenuRow(
                            if (chat.archived) {
                                "Unarchive"
                            } else "Archive",
                            if (chat.archived) {
                                Icons.Outlined.Unarchive
                            } else Icons.Outlined.Archive,
                        ) {
                            menuChatId = null
                            TelegramManager.archiveChat(
                                id, !chat.archived,
                            )
                        }
                        MenuRow(
                            if (chat.muted) {
                                "Unmute"
                            } else "Mute",
                            if (chat.muted) {
                                Icons.Outlined.Notifications
                            } else {
                                Icons.Outlined.NotificationsOff
                            },
                        ) {
                            menuChatId = null
                            TelegramManager.muteChat(
                                id, !chat.muted,
                            )
                        }
                        if (chat.unread > 0 ||
                            chat.mentionUnread > 0
                        ) {
                            MenuRow(
                                "Mark as read",
                                Icons.Outlined.MarkChatRead,
                            ) {
                                menuChatId = null
                                TelegramManager.markChatRead(id)
                            }
                        }
                        MenuRow(
                            "Clear history",
                            Icons.Outlined.History,
                        ) {
                            menuChatId = null
                            confirm = id to "clear"
                        }
                        MenuRow(
                            "Delete chat",
                            Icons.Outlined.Delete,
                            destructive = true,
                        ) {
                            menuChatId = null
                            confirm = id to "delete"
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { menuChatId = null },
                    ) { Text("Close") }
                },
            )
        }
    }
    confirm?.let { (id, action) ->
        val title = chatsById[id]?.title ?: "this chat"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = {
                Text(
                    if (action == "delete") {
                        "Delete chat?"
                    } else "Clear history?",
                )
            },
            text = {
                Text(
                    if (action == "delete") {
                        "Delete \"$title\" and its history?"
                    } else {
                        "Clear all messages in \"$title\"?"
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (action == "delete") {
                        TelegramManager.deleteChat(id)
                    } else {
                        TelegramManager.clearHistory(id)
                    }
                }) {
                    Text(
                        if (action == "delete") {
                            "Delete"
                        } else "Clear",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    Column(modifier) {
        // Toolbar: search field toggles in place of the icons.
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                archivedOpen -> {
                    IconButton(
                        onClick = { archivedOpen = false },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined
                                .ArrowBack,
                            "Back to chats",
                        )
                    }
                    Text(
                        "Archived chats",
                        style = MaterialTheme.typography
                            .titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onRefresh,
                        enabled = !refreshing,
                    ) {
                        Icon(
                            Icons.Outlined.Refresh,
                            "Refresh chats",
                        )
                    }
                }
                searchOpen -> {
                    IconButton(onClick = {
                        searchOpen = false
                        query = ""
                        TelegramManager.clearSearch()
                    }) {
                        Icon(
                            Icons.AutoMirrored.Outlined
                                .ArrowBack,
                            "Close search",
                        )
                    }
                    OutlinedTextField(
                        query, { query = it },
                        placeholder = { Text("Search") },
                        singleLine = true,
                        trailingIcon = if (query.isNotEmpty()) {
                            {
                                IconButton(
                                    onClick = { query = "" },
                                ) {
                                    Icon(
                                        Icons.Outlined.Close,
                                        "Clear search",
                                    )
                                }
                            }
                        } else null,
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> {
                    // Header icons, in order: account switch,
                    // search, new chat, contacts, settings.
                    Spacer(Modifier.weight(1f))
                    Box {
                        IconButton(
                            onClick = { accountMenu = true },
                        ) {
                            Icon(
                                Icons.Outlined.SwapHoriz,
                                "Switch account",
                            )
                        }
                        DropdownMenu(
                            expanded = accountMenu,
                            onDismissRequest = {
                                accountMenu = false
                            },
                        ) {
                            DropdownMenuItem(
                                text = { Text("My profile") },
                                onClick = {
                                    accountMenu = false
                                    onOpenOwnProfile()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Account panel") },
                                onClick = {
                                    accountMenu = false
                                    onToggleAccount()
                                },
                            )
                            if (accounts.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Account") },
                                    onClick = {
                                        accountMenu = false
                                    },
                                )
                            }
                            accounts.forEach { account ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            account.name,
                                            maxLines = 1,
                                        )
                                    },
                                    leadingIcon = {
                                        if (account.active) {
                                            SelectedMark()
                                        } else {
                                            Spacer(
                                                Modifier.size(18.dp),
                                            )
                                        }
                                    },
                                    onClick = {
                                        accountMenu = false
                                        if (!account.active) {
                                            onSwitchAccount(
                                                account.id,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = { searchOpen = true },
                    ) {
                        Icon(Icons.Outlined.Search, "Search")
                    }
                    IconButton(onClick = { showJoin = true }) {
                        Icon(Icons.Outlined.Edit, "New chat")
                    }
                    IconButton(onClick = onOpenContacts) {
                        Icon(Icons.Outlined.People, "Contacts")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Outlined.Settings,
                            "Telegram settings",
                        )
                    }
                    IconButton(
                        onClick = onRefresh,
                        enabled = !refreshing,
                    ) {
                        if (refreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                Icons.Outlined.Refresh,
                                "Refresh chats",
                            )
                        }
                    }
                }
            }
        }

        if (!archivedOpen && !searchOpen &&
            stories.isNotEmpty()
        ) {
            LazyRow(
                contentPadding = PaddingValues(
                    horizontal = 16.dp, vertical = 6.dp,
                ),
                horizontalArrangement =
                    Arrangement.spacedBy(14.dp),
            ) {
                items(
                    stories,
                    key = { it.chatId },
                    contentType = { "story" },
                ) { story ->
                    val chat = chatsById[story.chatId]
                    Column(
                        Modifier.width(64.dp).clickable {
                            onOpenChat(story.chatId)
                        },
                        horizontalAlignment =
                            Alignment.CenterHorizontally,
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            Modifier.clip(CircleShape)
                                .border(
                                    width = 2.dp,
                                    color = if (story.unread) {
                                        MaterialTheme.colorScheme
                                            .primary
                                    } else {
                                        MaterialTheme.colorScheme
                                            .outlineVariant
                                    },
                                    shape = CircleShape,
                                )
                                .padding(3.dp),
                        ) {
                            ChatAvatar(
                                chat?.title ?: story.title,
                                chat?.kind ?: "user",
                                size = 52.dp,
                                saved = chat?.isSaved == true,
                            )
                        }
                        Text(
                            story.title,
                            style = MaterialTheme.typography
                                .labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        if (!archivedOpen && !searchOpen && tabs.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(
                    horizontal = 16.dp, vertical = 4.dp,
                ),
                horizontalArrangement =
                    Arrangement.spacedBy(8.dp),
            ) {
                items(
                    tabs,
                    key = { it.key },
                    contentType = { "folder" },
                ) { tab ->
                    val selected = tab.key == effectiveTab
                    Surface(
                        shape = PillShape,
                        color = if (selected) {
                            MaterialTheme.colorScheme
                                .primaryContainer
                        } else {
                            MaterialTheme.colorScheme
                                .surfaceVariant.copy(alpha = 0.6f)
                        },
                        modifier = Modifier.clickable {
                            selectedTab = tab.key
                        },
                    ) {
                        Row(
                            Modifier.padding(
                                horizontal = 12.dp,
                                vertical = 6.dp,
                            ),
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                tab.title,
                                style = MaterialTheme.typography
                                    .labelLarge,
                                fontWeight = if (selected) {
                                    FontWeight.SemiBold
                                } else FontWeight.Normal,
                                maxLines = 1,
                            )
                            if (tab.unread > 0) {
                                CountBadge(
                                    tab.unread,
                                    muted = tab.unreadMuted,
                                )
                            }
                        }
                    }
                }
            }
        }

        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (!archivedOpen && !searchOpen &&
                effectiveTab == "all" && archivedCount > 0
            ) {
                item(key = "archived", contentType = "archived") {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { archivedOpen = true }
                            .padding(
                                horizontal = 16.dp,
                                vertical = 10.dp,
                            ),
                        verticalAlignment =
                            Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier.size(52.dp)
                                .clip(CircleShape)
                                .background(
                                    MaterialTheme.colorScheme
                                        .surfaceVariant,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Archive,
                                null,
                                modifier = Modifier.size(26.dp),
                                tint = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Archived chats",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            Text(
                                "$archivedCount chats",
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        if (archivedUnread > 0) {
                            CountBadge(
                                archivedUnread,
                                muted = archivedUnreadMuted,
                            )
                        }
                    }
                    HorizontalDivider(
                        Modifier.padding(start = 80.dp),
                        color = MaterialTheme.colorScheme
                            .outlineVariant.copy(alpha = 0.5f),
                    )
                }
            }
            if (searchOpen && query.isNotBlank()) {
                item(key = "hdr-chats", contentType = "header") {
                    SectionLabel(
                        "Chats",
                        Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
            items(
                visible,
                key = { it.id },
                contentType = { "chat" },
            ) { chat ->
                // No swipe actions: tap opens, tap-hold opens
                // the options menu (pin/archive/mute/read/
                // clear/delete).
                Column {
                    ChatListRow(chat, onOpenChat, onLongPressChat)
                    HorizontalDivider(
                        Modifier.padding(start = 80.dp),
                        color = MaterialTheme.colorScheme
                            .outlineVariant.copy(alpha = 0.5f),
                    )
                }
            }
            if (visible.isEmpty() &&
                !(searchOpen && query.isNotBlank())
            ) {
                item(key = "empty", contentType = "empty") {
                    Text(
                        if (archivedOpen) {
                            "No archived chats."
                        } else "No chats here.",
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
            if (searchOpen && query.isNotBlank()) {
                item(key = "hdr-msgs", contentType = "header") {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        SectionLabel(
                            "Messages",
                            Modifier.weight(1f),
                        )
                        if (searching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                }
                if (!searching && searchHits.isEmpty() &&
                    visible.isEmpty()
                ) {
                    item(key = "no-results", contentType = "empty") {
                        Text(
                            "No results for \"$query\".",
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
                items(
                    searchHits,
                    key = { "${it.chatId}:${it.messageId}" },
                    contentType = { "hit" },
                ) { hit ->
                    SearchHitRow(
                        hit = hit,
                        kind = chatsById[hit.chatId]?.kind
                            ?: "user",
                        onClick = onOpenChat,
                    )
                }
            }
        }
    }
}

@Composable
private fun MenuRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            icon, null,
            modifier = Modifier.size(20.dp),
            tint = if (destructive) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (destructive) {
                MaterialTheme.colorScheme.error
            } else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun CountBadge(count: Int, muted: Boolean) {
    Surface(
        shape = PillShape,
        // Muted unread counter is gray, never accent-colored.
        color = if (muted) {
            Color(0xFF757A80)
        } else MaterialTheme.colorScheme.primary,
    ) {
        Text(
            if (count > 999) "999+" else "$count",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (muted) {
                Color.White
            } else MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.padding(
                horizontal = 6.dp, vertical = 1.dp,
            ),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatListRow(
    chat: TgChat,
    onClick: (Long) -> Unit,
    onLongClick: (Long) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // Preview: typing > draft > rich last message. Built once
    // per (text, entities, draft, typing) change, not per frame.
    val preview = remember(
        chat.lastMessage, chat.lastEntities, chat.draft,
        chat.typing, scheme.primary, scheme.error,
    ) {
        when {
            chat.typing.isNotBlank() -> buildAnnotatedString {
                pushStyle(
                    SpanStyle(
                        color = scheme.primary,
                        fontStyle = FontStyle.Italic,
                    ),
                )
                append(chat.typing)
                pop()
            }
            chat.draft.isNotBlank() -> buildAnnotatedString {
                pushStyle(SpanStyle(color = scheme.error))
                append("Draft: ")
                pop()
                append(chat.draft)
            }
            else -> tgAnnotated(
                chat.lastMessage, chat.lastEntities,
                linkColor = scheme.primary,
                quoteBackground = scheme.surfaceVariant,
                spoilerBackground = scheme.onSurfaceVariant,
                spoilerRevealed = false,
                annotate = false,
            )
        }
    }
    val timeText = remember(chat.lastDate) {
        formatChatListTime(chat.lastDate)
    }
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(
                onClick = { onClick(chat.id) },
                onLongClick = { onLongClick(chat.id) },
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ChatAvatar(
            chat.title, chat.kind, size = 52.dp,
            saved = chat.isSaved, online = chat.online,
            showTypeDot = true,
        )
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    if (chat.isSaved) {
                        "Saved Messages"
                    } else chat.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (chat.verified) {
                    Icon(
                        Icons.Outlined.Verified, "Verified",
                        modifier = Modifier.size(16.dp),
                        tint = scheme.primary,
                    )
                }
                if (chat.muted) {
                    Icon(
                        Icons.Outlined.NotificationsOff,
                        "Muted",
                        modifier = Modifier.size(15.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                }
                if (chat.kind == "bot" && !chat.isSaved) {
                    SmallChip("bot")
                }
                if (chat.lastOutgoing &&
                    chat.draft.isBlank() &&
                    chat.typing.isBlank()
                ) {
                    // Tick from read_outbox_max_id vs the top
                    // message, never from incoming unread (the
                    // old tint did exactly that).
                    val read = chat.outgoingRead()
                    Icon(
                        if (read) {
                            Icons.Outlined.DoneAll
                        } else Icons.Outlined.Done,
                        if (read) "Read" else "Sent",
                        modifier = Modifier.size(15.dp),
                        tint = if (read) {
                            scheme.primary
                        } else scheme.onSurfaceVariant,
                    )
                }
                if (timeText.isNotEmpty()) {
                    Text(
                        timeText,
                        style = MaterialTheme.typography
                            .labelSmall,
                        color = if (chat.unread > 0 &&
                            !chat.muted
                        ) {
                            scheme.primary
                        } else scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (chat.mentionUnread > 0) {
                    Surface(
                        shape = CircleShape,
                        color = if (chat.muted) {
                            Color(0xFF757A80)
                        } else scheme.primary,
                    ) {
                        Text(
                            "@",
                            style = MaterialTheme.typography
                                .labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onPrimary,
                            modifier = Modifier.padding(
                                horizontal = 5.dp, vertical = 1.dp,
                            ),
                        )
                    }
                }
                if (chat.unread > 0) {
                    CountBadge(chat.unread, muted = chat.muted)
                }
                if (chat.pinned) {
                    Icon(
                        Icons.Outlined.PushPin, "Pinned",
                        modifier = Modifier.size(14.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchHitRow(
    hit: TgSearchHit,
    kind: String,
    onClick: (Long) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val text = remember(
        hit.text, hit.entities, scheme.primary,
    ) {
        tgAnnotated(
            hit.text, hit.entities,
            linkColor = scheme.primary,
            quoteBackground = scheme.surfaceVariant,
            spoilerBackground = scheme.onSurfaceVariant,
            spoilerRevealed = false,
            annotate = false,
        )
    }
    val timeText = remember(hit.date) {
        formatChatListTime(hit.date)
    }
    Column {
        Row(
            Modifier.fillMaxWidth()
                .clickable { onClick(hit.chatId) }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ChatAvatar(hit.chatTitle, kind, size = 44.dp)
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment =
                        Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        hit.chatTitle,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (timeText.isNotEmpty()) {
                        Text(
                            timeText,
                            style = MaterialTheme.typography
                                .labelSmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider(
            Modifier.padding(start = 72.dp),
            color = scheme.outlineVariant.copy(alpha = 0.5f),
        )
    }
}

/** Telegram list time: today HH:mm, this week the weekday,
 *  older dd.MM.yy. */
private fun formatChatListTime(epochSec: Int): String {
    if (epochSec <= 0) return ""
    val then = Calendar.getInstance().apply {
        timeInMillis = epochSec.toLong() * 1000L
    }
    val now = Calendar.getInstance()
    val sameDay = then.get(Calendar.YEAR) ==
        now.get(Calendar.YEAR) &&
        then.get(Calendar.DAY_OF_YEAR) ==
            now.get(Calendar.DAY_OF_YEAR)
    val pattern = when {
        sameDay -> "HH:mm"
        now.timeInMillis - then.timeInMillis <
            7L * 24 * 60 * 60 * 1000 -> "EEE"
        then.get(Calendar.YEAR) == now.get(Calendar.YEAR) ->
            "dd.MM"
        else -> "dd.MM.yy"
    }
    return SimpleDateFormat(pattern, Locale.US).format(then.time)
}

// ── Chat view ────────────────────────────────────────────────────

/**
 * Telegram's full standard reaction set (the 73 emoji of
 * ReactionTypeEmoji, in Telegram's order). Display forms carry
 * U+FE0F where the bare codepoint would render as text; the
 * canonical form sent to Telegram strips it (see
 * [canonicalReaction]). Chats may restrict reactions further —
 * the server then rejects, same as before.
 */
private val TelegramReactions = listOf(
    "❤️", "👍", "👎", "🔥", "🥰", "👏", "😁", "🤔",
    "🤯", "😱", "🤬", "😢", "🎉", "🤩", "🤮", "💩",
    "🙏", "👌", "🕊️", "🤡", "🥱", "🥴", "😍", "🐳",
    "❤️‍🔥", "🌚", "🌭", "💯", "🤣", "⚡️", "🍌", "🏆",
    "💔", "🤨", "😐", "🍓", "🍾", "💋", "🖕", "😈",
    "😴", "😭", "🤓", "👻", "👨‍💻", "👀", "🎃", "🙈",
    "😇", "😨", "🤝", "✍️", "🤗", "🫡", "🎅", "🎄",
    "☃️", "💅", "🤪", "🗿", "🆒", "💘", "🙉", "🦄",
    "😘", "💊", "🙊", "😎", "👾", "🤷‍♂️", "🤷", "🤷‍♀️",
    "😡",
)

/** Canonical reaction string: no variation selectors. */
private fun canonicalReaction(emoji: String): String =
    emoji.replace("\uFE0F", "")

@Composable
private fun TelegramChatView(chat: TgChat) {
    val context = LocalContext.current
    val messages by TelegramManager.messages.collectAsState()
    val hasMore by TelegramManager.hasMore.collectAsState()
    val loadingOlder by TelegramManager.loadingOlder.collectAsState()
    val loadingHistory by TelegramManager.loadingHistory
        .collectAsState()
    val botCommands by TelegramManager.botCommands.collectAsState()
    val uploading by TelegramManager.uploading.collectAsState()
    val topics by TelegramManager.topics.collectAsState()
    val topicsLoading by TelegramManager.topicsLoading
        .collectAsState()
    val openTopic by TelegramManager.openTopic.collectAsState()
    val callbackAnswer by TelegramManager.callbackAnswer
        .collectAsState()
    // Bot callback with alert=True: modal answer.
    callbackAnswer?.let { answer ->
        AlertDialog(
            onDismissRequest = {
                TelegramManager.clearCallbackAnswer()
            },
            text = { Text(answer) },
            confirmButton = {
                TextButton(onClick = {
                    TelegramManager.clearCallbackAnswer()
                }) { Text("OK") }
            },
        )
    }
    var draft by remember(chat.id) {
        mutableStateOf(chat.draft)
    }
    var lastSavedDraft by remember(chat.id) {
        mutableStateOf(chat.draft)
    }
    LaunchedEffect(chat.id, draft) {
        if (draft == lastSavedDraft) return@LaunchedEffect
        delay(300)
        lastSavedDraft = draft
        TelegramManager.setLocalDraft(chat.id, draft)
    }
    var replyTo by remember(chat.id) {
        mutableStateOf<TgMessage?>(null)
    }
    var quote by remember(chat.id) { mutableStateOf("") }
    var showCommands by remember { mutableStateOf(false) }

    LaunchedEffect(chat.id) {
        if (chat.kind == "bot" || chat.kind.isBlank()) {
            TelegramManager.loadBotCommands(chat.id)
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            TelegramManager.uploadFile(uri, draft)
            draft = ""
        }
    }

    // ── Schedule / reminder / poll / voice / video note ─────────
    var showComposerMenu by remember(chat.id) {
        mutableStateOf(false)
    }
    var showSchedule by remember(chat.id) { mutableStateOf(false) }
    var showScheduled by remember(chat.id) { mutableStateOf(false) }
    var showPollCreate by remember(chat.id) {
        mutableStateOf(false)
    }
    val videoNotePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) TelegramManager.sendVideoNote(uri)
    }
    if (showComposerMenu) {
        AlertDialog(
            onDismissRequest = { showComposerMenu = false },
            title = { Text("More") },
            text = {
                Column {
                    MenuRow(
                        "Schedule message",
                        Icons.Outlined.Schedule,
                    ) {
                        showComposerMenu = false
                        showSchedule = true
                    }
                    MenuRow(
                        "Scheduled messages",
                        Icons.Outlined.History,
                    ) {
                        showComposerMenu = false
                        TelegramManager.loadScheduled()
                        showScheduled = true
                    }
                    MenuRow("Create poll", Icons.Outlined.Poll) {
                        showComposerMenu = false
                        showPollCreate = true
                    }
                    MenuRow(
                        "Send video note",
                        Icons.Outlined.Videocam,
                    ) {
                        showComposerMenu = false
                        videoNotePicker.launch(arrayOf("video/*"))
                    }
                    MenuRow(
                        "Send video", Icons.Outlined.Movie,
                    ) {
                        showComposerMenu = false
                        picker.launch(arrayOf("video/*"))
                    }
                    Text(
                        "Video notes are pick-and-send: " +
                            "recording one in-app needs the " +
                            "camera permission, which Sitra " +
                            "does not declare. Square MP4 " +
                            "works best as a round note.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showComposerMenu = false },
                ) { Text("Close") }
            },
        )
    }
    if (showSchedule) {
        var text by remember(chat.id) { mutableStateOf(draft) }
        AlertDialog(
            onDismissRequest = { showSchedule = false },
            title = { Text("Schedule / reminder") },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        text, { text = it },
                        label = { Text("Message") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Schedule sends to this chat at the " +
                            "chosen time. Reminder sends to " +
                            "Saved Messages instead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = {
                            showSchedule = false
                            pickDateTime(context) { epoch ->
                                TelegramManager.setReminder(
                                    text, epoch,
                                )
                            }
                        },
                        enabled = text.isNotBlank(),
                    ) { Text("Reminder") }
                    Button(
                        onClick = {
                            showSchedule = false
                            pickDateTime(context) { epoch ->
                                TelegramManager.scheduleText(
                                    text, epoch,
                                    replyToId =
                                        replyTo?.id ?: 0L,
                                )
                                draft = ""
                                lastSavedDraft = ""
                                TelegramManager.setLocalDraft(
                                    chat.id, "",
                                )
                                replyTo = null
                                quote = ""
                            }
                        },
                        enabled = text.isNotBlank(),
                        shape = PillShape,
                    ) { Text("Schedule") }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSchedule = false },
                ) { Text("Cancel") }
            },
        )
    }
    if (showScheduled) {
        val scheduled by TelegramManager.scheduled
            .collectAsState()
        val scheduledLoading by TelegramManager
            .scheduledLoading.collectAsState()
        AlertDialog(
            onDismissRequest = { showScheduled = false },
            title = { Text("Scheduled messages") },
            text = {
                Column {
                    if (scheduledLoading) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Text("Loading...")
                        }
                    } else if (scheduled.isEmpty()) {
                        Text(
                            "No scheduled messages in this chat.",
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    LazyColumn(
                        Modifier.heightIn(max = 360.dp),
                    ) {
                        items(
                            scheduled,
                            key = { it.id },
                            contentType = { "scheduled" },
                        ) { msg ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(6.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        msg.text.ifBlank {
                                            msg.media?.kind
                                                ?: "Message"
                                        },
                                        maxLines = 2,
                                        overflow =
                                            TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        formatDateTime(
                                            msg.date.toLong(),
                                        ),
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        TelegramManager
                                            .sendScheduledNow(
                                                listOf(msg.id),
                                            )
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored
                                            .Outlined.Send,
                                        "Send now",
                                        modifier =
                                            Modifier.size(18.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        TelegramManager
                                            .deleteScheduled(
                                                listOf(msg.id),
                                            )
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        "Delete scheduled",
                                        modifier =
                                            Modifier.size(18.dp),
                                        tint = MaterialTheme
                                            .colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    TelegramManager.loadScheduled()
                }) { Text("Refresh") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showScheduled = false },
                ) { Text("Close") }
            },
        )
    }
    if (showPollCreate) {
        var question by remember(chat.id) { mutableStateOf("") }
        var options by remember(chat.id) {
            mutableStateOf("Yes\nNo")
        }
        var multiple by remember(chat.id) { mutableStateOf(false) }
        var anonymous by remember(chat.id) {
            mutableStateOf(true)
        }
        var quiz by remember(chat.id) { mutableStateOf(false) }
        var correct by remember(chat.id) { mutableStateOf("1") }
        AlertDialog(
            onDismissRequest = { showPollCreate = false },
            title = { Text("Create poll") },
            text = {
                Column(
                    Modifier.verticalScroll(
                        rememberScrollState(),
                    ),
                    verticalArrangement =
                        Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        question, { question = it },
                        label = { Text("Question") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        options, { options = it },
                        label = {
                            Text("Options, one per line")
                        },
                        minLines = 2,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = multiple && !quiz,
                            onCheckedChange = { multiple = it },
                            enabled = !quiz,
                        )
                        Text(
                            "Multiple choice",
                            modifier = Modifier.weight(1f)
                                .clickable(enabled = !quiz) {
                                    multiple = !multiple
                                },
                        )
                    }
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = anonymous,
                            onCheckedChange = { anonymous = it },
                        )
                        Text(
                            "Anonymous voting",
                            modifier = Modifier.weight(1f)
                                .clickable {
                                    anonymous = !anonymous
                                },
                        )
                    }
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = quiz,
                            onCheckedChange = { quiz = it },
                        )
                        Text(
                            "Quiz mode",
                            modifier = Modifier.weight(1f)
                                .clickable { quiz = !quiz },
                        )
                    }
                    if (quiz) {
                        OutlinedTextField(
                            correct,
                            {
                                correct = it.filter { c ->
                                    c.isDigit()
                                }
                            },
                            label = {
                                Text(
                                    "Correct option number",
                                )
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPollCreate = false
                        TelegramManager.createPoll(
                            question = question,
                            options = options.lines(),
                            multiple = multiple,
                            anonymous = anonymous,
                            quiz = quiz,
                            correctIndex =
                                (correct.toIntOrNull() ?: 1) - 1,
                        )
                    },
                    enabled = question.isNotBlank() &&
                        options.lines()
                            .count { it.isNotBlank() } >= 2,
                    shape = PillShape,
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPollCreate = false },
                ) { Text("Cancel") }
            },
        )
    }
    // Voice recording (MediaRecorder; OGG/Opus on API 29+,
    // which is what Telegram voice notes are).
    var recording by remember(chat.id) { mutableStateOf(false) }
    var recordSeconds by remember(chat.id) {
        mutableStateOf(0)
    }
    var recorder by remember(chat.id) {
        mutableStateOf<android.media.MediaRecorder?>(null)
    }
    var recordFile by remember(chat.id) {
        mutableStateOf<File?>(null)
    }
    fun stopRecording(send: Boolean) {
        val rec = recorder
        val file = recordFile
        recorder = null
        recordFile = null
        recording = false
        val seconds = recordSeconds
        recordSeconds = 0
        runCatching { rec?.stop() }
        runCatching { rec?.release() }
        if (send && file != null && file.isFile &&
            file.length() > 0
        ) {
            TelegramManager.sendVoiceFile(
                file.absolutePath, seconds.coerceAtLeast(1),
            )
        } else {
            runCatching { file?.delete() }
        }
    }
    fun startRecording() {
        val ogg = Build.VERSION.SDK_INT >= 29
        val file = File(
            context.cacheDir,
            "voice_${System.currentTimeMillis()}" +
                if (ogg) ".ogg" else ".m4a",
        )
        val rec = if (Build.VERSION.SDK_INT >= 31) {
            android.media.MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            android.media.MediaRecorder()
        }
        runCatching {
            rec.setAudioSource(
                android.media.MediaRecorder.AudioSource.MIC,
            )
            if (ogg) {
                rec.setOutputFormat(
                    android.media.MediaRecorder
                        .OutputFormat.OGG,
                )
                rec.setAudioEncoder(
                    android.media.MediaRecorder
                        .AudioEncoder.OPUS,
                )
                rec.setAudioSamplingRate(48000)
            } else {
                rec.setOutputFormat(
                    android.media.MediaRecorder
                        .OutputFormat.MPEG_4,
                )
                rec.setAudioEncoder(
                    android.media.MediaRecorder
                        .AudioEncoder.AAC,
                )
                rec.setAudioSamplingRate(44100)
            }
            rec.setAudioEncodingBitRate(32000)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
        }.onSuccess {
            recorder = rec
            recordFile = file
            recordSeconds = 0
            recording = true
        }.onFailure {
            runCatching { rec.release() }
            Toast.makeText(
                context,
                "Cannot record: ${it.message}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startRecording()
        } else {
            Toast.makeText(
                context,
                "Microphone permission denied",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    LaunchedEffect(recording) {
        while (recording) {
            delay(1000)
            if (recording) recordSeconds += 1
        }
    }
    DisposableEffect(chat.id) {
        onDispose {
            if (recording) stopRecording(send = false)
        }
    }

    if (showCommands) {
        AlertDialog(
            onDismissRequest = { showCommands = false },
            title = { Text("Bot commands") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (botCommands.isEmpty()) {
                        Text(
                            "No commands listed for this bot.",
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    botCommands.forEach { cmd ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    showCommands = false
                                    TelegramManager.sendText(
                                        "/" + cmd.command
                                            .removePrefix("/"),
                                    )
                                }
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                "/" + cmd.command.removePrefix("/"),
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (cmd.description.isNotBlank()) {
                                Text(
                                    cmd.description,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCommands = false }) {
                    Text("Close")
                }
            },
        )
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        // No in-page back button: system back returns to the
        // dialogs list (stack handler in App.kt). Tapping the
        // title/avatar opens the profile.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            if (openTopic != null) {
                IconButton(
                    onClick = { TelegramManager.closeTopic() },
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        "Back to topics",
                    )
                }
            }
            ChatAvatar(
                chat.title, chat.kind,
                onClick = {
                    TelegramManager.openProfile(chat.id)
                },
                saved = chat.isSaved, online = chat.online,
                showTypeDot = true,
            )
            Column(
                Modifier.weight(1f).clickable {
                    TelegramManager.openProfile(chat.id)
                },
            ) {
                Text(
                    openTopic?.title ?: chat.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                val typing = chat.typing
                val sub = when {
                    openTopic != null -> chat.title
                    chat.forum -> "Topics"
                    typing.isNotBlank() -> typing
                    chat.online -> "online"
                    chat.username.isNotBlank() ->
                        "@" + chat.username.removePrefix("@")
                    chat.kind.isNotBlank() -> chat.kind
                    else -> ""
                }
                if (sub.isNotBlank()) {
                    Text(
                        sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (typing.isNotBlank() ||
                            chat.online
                        ) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme
                                .onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }
            }
            if (chat.kind == "bot" || botCommands.isNotEmpty()) {
                IconButton(onClick = { showCommands = true }) {
                    Icon(
                        Icons.Outlined.Terminal,
                        "Bot commands",
                    )
                }
            }
        }

        if (chat.forum && openTopic == null) {
            // Forum: topics list (tap opens the topic thread;
            // sending happens inside a topic).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                Text(
                    "Topics",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (topicsLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
                IconButton(
                    onClick = {
                        TelegramManager.loadTopics(chat.id)
                    },
                ) {
                    Icon(Icons.Outlined.Refresh, "Refresh topics")
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                items(
                    topics,
                    key = { it.id },
                    contentType = { "topic" },
                ) { topic ->
                    val scheme = MaterialTheme.colorScheme
                    val preview = remember(
                        topic.lastMessage, topic.lastEntities,
                        scheme.primary,
                    ) {
                        tgAnnotated(
                            topic.lastMessage,
                            topic.lastEntities,
                            linkColor = scheme.primary,
                            quoteBackground =
                                scheme.surfaceVariant,
                            spoilerBackground =
                                scheme.onSurfaceVariant,
                            spoilerRevealed = false,
                            annotate = false,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable {
                                TelegramManager.openTopic(topic)
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment =
                            Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier.size(44.dp)
                                .clip(CircleShape)
                                .background(
                                    scheme.surfaceVariant,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Group, null,
                                modifier = Modifier.size(22.dp),
                                tint = scheme.onSurfaceVariant,
                            )
                        }
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement =
                                Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    topic.title,
                                    fontWeight =
                                        FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                    modifier =
                                        Modifier.weight(1f),
                                )
                                if (topic.closed) {
                                    SmallChip("closed")
                                }
                                if (topic.pinned) {
                                    Icon(
                                        Icons.Outlined.PushPin,
                                        "Pinned topic",
                                        modifier =
                                            Modifier.size(14.dp),
                                        tint =
                                            scheme.onSurfaceVariant,
                                    )
                                }
                                val timeText =
                                    formatChatListTime(
                                        topic.lastDate,
                                    )
                                if (timeText.isNotEmpty()) {
                                    Text(
                                        timeText,
                                        style = MaterialTheme
                                            .typography.labelSmall,
                                        color =
                                            scheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Row(
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    preview,
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color =
                                        scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                    modifier =
                                        Modifier.weight(1f),
                                )
                                if (topic.unread > 0) {
                                    CountBadge(
                                        topic.unread,
                                        muted = chat.muted,
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(
                        Modifier.padding(start = 56.dp),
                        color = scheme.outlineVariant
                            .copy(alpha = 0.5f),
                    )
                }
                if (topics.isEmpty() && !topicsLoading) {
                    item(key = "no-topics") {
                        Text(
                            "No topics loaded.",
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            }
            TgMiniPlayerBar(
                modifier = Modifier.padding(vertical = 8.dp),
                horizontalPadding = 0.dp,
            )
            return@Column
        }

        // Keyed by chat+topic: a fresh list state starts at
        // index 0, which reverseLayout puts at the bottom
        // (newest). Unkeyed, the previous chat's scroll offset
        // carried over and the chat opened mid-history.
        val listState = remember(chat.id, openTopic?.id) {
            androidx.compose.foundation.lazy.LazyListState()
        }
        // reverseLayout: index 0 is the newest message at the
        // bottom; scrolling to the top reaches the end of the
        // reversed list, which triggers loadOlder().
        LaunchedEffect(listState, hasMore) {
            snapshotFlow {
                listState.layoutInfo.visibleItemsInfo
                    .lastOrNull()?.index ?: 0
            }.collect { lastVisible ->
                val total = listState.layoutInfo.totalItemsCount
                if (total > 0 && lastVisible >= total - 3) {
                    TelegramManager.loadOlder()
                }
            }
        }
        val reversedMessages = remember(messages) {
            messages.asReversed()
        }
        // Open at the bottom once history first lands (cache may
        // render first, then the fetch replaces it), and follow
        // new messages only while already at the bottom or when
        // the new one is mine (command/reply-keyboard send).
        var openedAtBottom by remember(
            chat.id, openTopic?.id,
        ) { mutableStateOf(false) }
        var lastNewestId by remember(
            chat.id, openTopic?.id,
        ) { mutableStateOf(0L) }
        LaunchedEffect(messages, loadingHistory) {
            val newest = messages.lastOrNull()
                ?: return@LaunchedEffect
            val atBottom = listState.firstVisibleItemIndex <= 1
            if (!openedAtBottom) {
                lastNewestId = newest.id
                listState.scrollToItem(0)
                // Cache renders first, fetch replaces it: only
                // latch once history landed, and re-scroll
                // after layout (tall last item / media).
                if (!loadingHistory) {
                    delay(60)
                    listState.scrollToItem(0)
                    openedAtBottom = true
                }
            } else if (newest.id != lastNewestId) {
                val wasMine = newest.outgoing
                lastNewestId = newest.id
                if (atBottom || wasMine) {
                    listState.animateScrollToItem(0)
                }
            }
        }
        // Stable lambdas: fresh closures here made every
        // visible bubble recompose on any ChatView recomposition
        // (each composer keystroke, each poll emission).
        val onReplyMessage = remember(chat.id) {
            { msg: TgMessage, quoteText: String ->
                replyTo = msg
                quote = quoteText
            }
        }
        val onDraftText = remember(chat.id) {
            { text: String -> draft = text }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                items(
                    reversedMessages,
                    key = { it.id },
                    contentType = {
                        it.media?.kind ?: "text"
                    },
                ) { message ->
                    MessageBubble(
                        message = message,
                        onReply = onReplyMessage,
                        onDraft = onDraftText,
                        readOutboxMaxId = chat.readOutboxMaxId,
                    )
                }
                if (loadingOlder || loadingHistory) {
                    item(key = "loading") {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement =
                                Arrangement.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                }
            }
            if (messages.isEmpty() && !loadingHistory) {
                Text(
                    "No messages yet.",
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }

        // Reply keyboard from the newest message that carries one.
        val replyKeyboard = remember(messages) {
            messages.asReversed().firstOrNull {
                it.replyKeyboard.isNotEmpty()
            }?.replyKeyboard ?: emptyList()
        }
        if (replyKeyboard.isNotEmpty()) {
            Column(
                Modifier.padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                replyKeyboard.forEach { row ->
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp),
                    ) {
                        row.forEach { label ->
                            OutlinedButton(
                                onClick = {
                                    TelegramManager.sendText(label)
                                },
                                shape = PillShape,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(
                                    horizontal = 6.dp, vertical = 4.dp,
                                ),
                            ) {
                                Text(
                                    label, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }

        replyTo?.let { target ->
            RelayCard(
                modifier = Modifier.padding(top = 8.dp),
                containerColor = MaterialTheme.colorScheme
                    .surfaceVariant,
            ) {
                Row(
                    Modifier.padding(
                        horizontal = 12.dp, vertical = 6.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.Reply,
                        null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (quote.isNotBlank()) {
                                "Quote reply"
                            } else "Reply",
                            style = MaterialTheme.typography
                                .labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            quote.ifBlank {
                                target.text.ifBlank {
                                    target.media?.kind ?: "Message"
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            replyTo = null
                            quote = ""
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Close, "Cancel reply",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        TgMiniPlayerBar(
            modifier = Modifier.padding(top = 8.dp),
            horizontalPadding = 0.dp,
        )
        if (recording) {
            RelayCard(
                modifier = Modifier.padding(top = 8.dp),
                containerColor = MaterialTheme.colorScheme
                    .errorContainer,
            ) {
                Row(
                    Modifier.padding(
                        horizontal = 12.dp, vertical = 6.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier.size(10.dp).clip(CircleShape)
                            .background(
                                MaterialTheme.colorScheme.error,
                            ),
                    )
                    Text(
                        "Recording " +
                            formatDuration(recordSeconds),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(
                        onClick = { stopRecording(send = false) },
                    ) { Text("Cancel") }
                    Button(
                        onClick = { stopRecording(send = true) },
                        shape = PillShape,
                    ) { Text("Send voice") }
                }
            }
        }
        Text(
            "*bold*  _italic_  __underline__  ~strike~  " +
                "`code`  ||spoiler||  [link](url)",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Row(
            Modifier.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(onClick = { showComposerMenu = true }) {
                Icon(
                    Icons.Outlined.Schedule,
                    "Schedule, poll, video note",
                )
            }
            IconButton(
                onClick = { picker.launch(arrayOf("*/*")) },
                enabled = !uploading,
            ) {
                if (uploading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(Icons.Outlined.AttachFile, "Attach file")
                }
            }
            OutlinedTextField(
                draft, { draft = it },
                placeholder = { Text("Message") },
                modifier = Modifier.weight(1f),
                maxLines = 4,
            )
            if (draft.isBlank() && !recording) {
                IconButton(onClick = {
                    val granted = androidx.core.content
                        .ContextCompat.checkSelfPermission(
                            context,
                            android.Manifest.permission
                                .RECORD_AUDIO,
                        ) == android.content.pm.PackageManager
                        .PERMISSION_GRANTED
                    if (granted) {
                        startRecording()
                    } else {
                        micPermission.launch(
                            android.Manifest.permission
                                .RECORD_AUDIO,
                        )
                    }
                }) {
                    Icon(
                        Icons.Outlined.Mic,
                        "Record voice message",
                    )
                }
            } else if (recording) {
                IconButton(
                    onClick = { stopRecording(send = true) },
                ) {
                    Icon(Icons.Outlined.Stop, "Stop and send")
                }
            } else {
                IconButton(onClick = {
                    TelegramManager.sendText(
                        draft,
                        replyToId = replyTo?.id ?: 0L,
                        quoteText = quote,
                    )
                    draft = ""
                    lastSavedDraft = ""
                    TelegramManager.setLocalDraft(chat.id, "")
                    replyTo = null
                    quote = ""
                }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.Send,
                        "Send message",
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatAvatar(
    title: String,
    kind: String,
    size: androidx.compose.ui.unit.Dp = 40.dp,
    onClick: (() -> Unit)? = null,
    saved: Boolean = false,
    online: Boolean = false,
    showTypeDot: Boolean = false,
) {
    val icon = when {
        saved -> Icons.Outlined.Bookmark
        kind == "bot" -> Icons.Outlined.SmartToy
        kind == "channel" -> Icons.Outlined.Campaign
        kind == "group" -> Icons.Outlined.Group
        else -> null
    }
    Box(Modifier.size(size)) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape)
                .background(
                    if (saved) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                )
                .then(
                    if (onClick != null) {
                        Modifier.clickable { onClick() }
                    } else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                Icon(
                    icon, null,
                    modifier = Modifier.size(size * 0.52f),
                    tint = if (saved) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme
                            .onSurfaceVariant
                    },
                )
            } else {
                Text(
                    title.trim().firstOrNull()?.uppercase()
                        ?: "?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
        }
        if (showTypeDot && !saved) {
            // Kind dot, bottom-end: blue user, green group,
            // orange channel, purple bot.
            val dotColor = when (kind) {
                "group" -> Color(0xFF2EAB66)
                "channel" -> Color(0xFFE8912D)
                "bot" -> Color(0xFF8E5BD6)
                else -> Color(0xFF3E8BDE)
            }
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .size(size * 0.30f)
                    .clip(CircleShape)
                    .background(
                        MaterialTheme.colorScheme.background,
                    )
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        if (online && !saved) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .size(size * 0.30f)
                    .clip(CircleShape)
                    .background(
                        MaterialTheme.colorScheme.background,
                    )
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2EAB66)),
            )
        }
    }
}

// --- Bitmap decode cache ---------------------------------------
// Photos/avatars used to BitmapFactory.decodeFile at full size
// on the main thread inside remember{}: a multi-MP photo froze
// the frame it scrolled into view and held the full bitmap.
// Now: bounds-first downsample to the display size, decode on
// IO, keep a small LRU so scrolling back is free.
private val tgBitmapCache =
    LruCache<String, ImageBitmap>(48)

@Composable
private fun rememberDownsampledBitmap(
    path: String?,
    maxPx: Int,
): ImageBitmap? {
    val cached = path?.let { tgBitmapCache.get("$it@$maxPx") }
    val state by produceState(cached, path, maxPx) {
        if (path == null) {
            value = null
            return@produceState
        }
        val key = "$path@$maxPx"
        tgBitmapCache.get(key)?.let {
            value = it
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                while (
                    bounds.outWidth / (sample * 2) >= maxPx &&
                    bounds.outHeight / (sample * 2) >= maxPx
                ) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    path,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                    },
                )?.asImageBitmap()?.also {
                    tgBitmapCache.put(key, it)
                }
            }.getOrNull()
        }
    }
    return state
}

/**
 * Bubble colors with guaranteed-readable text. The outgoing bubble
 * sits on primaryContainer but used to draw text/time/links in
 * onSurface/onSurfaceVariant/primary — none of them the container's
 * on-color — so with a white (or yellow/green) accent own messages
 * washed out (time as low as 1.6:1, links 1.3:1 in the worst hue).
 * Every foreground here is [readableOn]-adjusted against the exact
 * background it sits on, so text, muted/time, links, quote and
 * reaction labels all reach WCAG AA 4.5:1 for any accent in
 * light/dark/AMOLED (verified by sweeping all hues in a script).
 */
private data class BubblePalette(
    val background: Color,
    val text: Color,
    val muted: Color,
    val link: Color,
    val quoteBackground: Color,
    val quoteText: Color,
    val quoteSender: Color,
    val reactionBackground: Color,
    val reactionText: Color,
    val chosenReactionBackground: Color,
    val chosenReactionText: Color,
)

@Composable
private fun rememberBubblePalette(outgoing: Boolean): BubblePalette {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme, outgoing) {
        val background = if (outgoing) {
            scheme.primaryContainer
        } else {
            scheme.surface
        }
        val text = readableOn(
            background,
            if (outgoing) {
                scheme.onPrimaryContainer
            } else {
                scheme.onSurface
            },
        )
        val muted = readableOn(
            background,
            lerp(
                if (outgoing) {
                    scheme.onPrimaryContainer
                } else {
                    scheme.onSurfaceVariant
                },
                background,
                0.15f,
            ),
        )
        val link = readableOn(background, scheme.primary)
        val quoteBackground = lerp(background, text, 0.08f)
        val reactionBackground = lerp(background, text, 0.10f)
        BubblePalette(
            background = background,
            text = text,
            muted = muted,
            link = link,
            quoteBackground = quoteBackground,
            quoteText = readableOn(quoteBackground, muted),
            quoteSender = readableOn(quoteBackground, link),
            reactionBackground = reactionBackground,
            reactionText = readableOn(
                reactionBackground, scheme.onSurfaceVariant,
            ),
            chosenReactionBackground = scheme.primary,
            chosenReactionText = readableOn(
                scheme.primary, scheme.onPrimary,
            ),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: TgMessage,
    onReply: (TgMessage, String) -> Unit,
    onDraft: (String) -> Unit,
    readOutboxMaxId: Long = 0,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    // Only this message's downloading flag: collecting the whole
    // set recomposed every visible bubble on any download change.
    val downloading by remember(message.id) {
        TelegramManager.downloading
            .map { message.id in it }
            .distinctUntilChanged()
    }.collectAsState(
        initial = message.id in TelegramManager.downloading.value,
    )
    var showActions by remember(message.id) { mutableStateOf(false) }
    var showQuote by remember(message.id) { mutableStateOf(false) }
    var showForward by remember(message.id) { mutableStateOf(false) }
    var showEdit by remember(message.id) { mutableStateOf(false) }
    var showTranslate by remember(message.id) {
        mutableStateOf(false)
    }
    val translation by remember(message.id) {
        TelegramManager.translations
            .map { it[message.id] }
            .distinctUntilChanged()
    }.collectAsState(
        initial = TelegramManager.translations.value[message.id],
    )

    if (showActions) {
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text("Message") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // Full standard reaction set, scrollable grid.
                    // Tapping my current reaction removes it
                    // (toggle, same as the reaction chips on the
                    // bubble); tapping another switches to it.
                    val chosenReaction = message.reactions
                        .firstOrNull { it.chosen }?.emoji
                        ?.let(::canonicalReaction)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(8),
                        modifier = Modifier.fillMaxWidth()
                            .height(200.dp),
                        horizontalArrangement =
                            Arrangement.spacedBy(2.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(2.dp),
                    ) {
                        gridItems(
                            TelegramReactions,
                            key = { it },
                            contentType = { "reaction" },
                        ) { emoji ->
                            val chosen = chosenReaction ==
                                canonicalReaction(emoji)
                            Box(
                                Modifier.clip(CircleShape)
                                    .background(
                                        if (chosen) {
                                            MaterialTheme.colorScheme
                                                .primaryContainer
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .clickable {
                                        showActions = false
                                        TelegramManager.react(
                                            message.id,
                                            if (chosen) {
                                                ""
                                            } else {
                                                canonicalReaction(
                                                    emoji,
                                                )
                                            },
                                        )
                                    }
                                    .padding(vertical = 6.dp),
                                contentAlignment =
                                    Alignment.Center,
                            ) {
                                Text(
                                    emoji,
                                    fontSize = 22.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (message.reactions.any { it.chosen }) {
                        ActionRow("Remove reaction") {
                            showActions = false
                            TelegramManager.react(message.id, "")
                        }
                    }
                    ActionRow("Reply") {
                        showActions = false
                        onReply(message, "")
                    }
                    ActionRow("Quote reply") {
                        showActions = false
                        showQuote = true
                    }
                    if (message.text.isNotBlank()) {
                        ActionRow("Copy") {
                            showActions = false
                            clipboard.setText(
                                AnnotatedString(message.text),
                            )
                        }
                    }
                    if (message.outgoing &&
                        message.text.isNotBlank()
                    ) {
                        ActionRow("Edit") {
                            showActions = false
                            showEdit = true
                        }
                    }
                    if (message.text.isNotBlank()) {
                        ActionRow("Translate") {
                            showActions = false
                            showTranslate = true
                        }
                    }
                    if (message.poll != null) {
                        ActionRow("Refresh poll results") {
                            showActions = false
                            TelegramManager.refreshPoll(message.id)
                        }
                    }
                    ActionRow("Forward") {
                        showActions = false
                        showForward = true
                    }
                    ActionRow("Delete for me") {
                        showActions = false
                        TelegramManager.deleteMessages(
                            listOf(message.id), revoke = false,
                        )
                    }
                    ActionRow("Delete for everyone") {
                        showActions = false
                        TelegramManager.deleteMessages(
                            listOf(message.id), revoke = true,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showActions = false }) {
                    Text("Close")
                }
            },
        )
    }
    if (showTranslate) {
        AlertDialog(
            onDismissRequest = { showTranslate = false },
            title = { Text("Translate to") },
            text = {
                Column {
                    listOf(
                        "en" to "English",
                        "fa" to "Persian",
                        "ar" to "Arabic",
                        "ru" to "Russian",
                        "tr" to "Turkish",
                        "de" to "German",
                        "es" to "Spanish",
                        "fr" to "French",
                    ).forEach { (code, label) ->
                        ActionRow(label) {
                            showTranslate = false
                            TelegramManager.translateMessage(
                                message.id, code,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showTranslate = false },
                ) { Text("Cancel") }
            },
        )
    }
    if (showQuote) {
        var quoteText by remember(message.id) {
            mutableStateOf(message.text.take(100))
        }
        AlertDialog(
            onDismissRequest = { showQuote = false },
            title = { Text("Quote reply") },
            text = {
                OutlinedTextField(
                    quoteText, { quoteText = it },
                    label = { Text("Quoted text") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showQuote = false
                    onReply(message, quoteText.trim())
                }) { Text("Quote") }
            },
            dismissButton = {
                TextButton(onClick = { showQuote = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    if (showEdit) {
        var editText by remember(message.id) {
            mutableStateOf(message.text)
        }
        AlertDialog(
            onDismissRequest = { showEdit = false },
            title = { Text("Edit message") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        editText, { editText = it },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 6,
                    )
                    Text(
                        "Formatting markers work here too: " +
                            "*bold* _italic_ `code`",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEdit = false
                        TelegramManager.editMessage(
                            message.id, editText,
                        )
                    },
                    enabled = editText.isNotBlank() &&
                        editText.trim() != message.text,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEdit = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    if (showForward) {
        // Collected only while the dialog is open, so chat-list
        // poll emissions never recompose bubbles.
        val chats by TelegramManager.chats.collectAsState()
        val fromChatId = TelegramManager.openChatId.value ?: 0L
        var hideSender by remember(message.id) {
            mutableStateOf(false)
        }
        var noCaption by remember(message.id) {
            mutableStateOf(false)
        }
        AlertDialog(
            onDismissRequest = { showForward = false },
            title = { Text("Forward to") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = hideSender,
                            onCheckedChange = { hideSender = it },
                        )
                        Text(
                            "Hide sender name",
                            modifier = Modifier.weight(1f)
                                .clickable {
                                    hideSender = !hideSender
                                },
                        )
                    }
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = noCaption,
                            onCheckedChange = { noCaption = it },
                        )
                        Text(
                            "Without caption",
                            modifier = Modifier.weight(1f)
                                .clickable {
                                    noCaption = !noCaption
                                },
                        )
                    }
                    if (chats.isEmpty()) {
                        Text(
                            "No chats loaded.",
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    LazyColumn(
                        Modifier.heightIn(max = 320.dp),
                    ) {
                        items(
                            chats,
                            key = { it.id },
                            contentType = { "forward" },
                        ) { target ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        showForward = false
                                        TelegramManager
                                            .forwardMessages(
                                                fromChatId,
                                                target.id,
                                                listOf(message.id),
                                                hideSender =
                                                    hideSender,
                                                noCaption =
                                                    noCaption,
                                            )
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(10.dp),
                            ) {
                                ChatAvatar(
                                    target.title, target.kind,
                                    size = 32.dp,
                                    saved = target.isSaved,
                                )
                                Text(
                                    target.title,
                                    maxLines = 1,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showForward = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.outgoing) {
            Arrangement.End
        } else {
            Arrangement.Start
        },
    ) {
        val palette = rememberBubblePalette(message.outgoing)
        RelayCard(
            modifier = Modifier.fillMaxWidth(0.88f)
                .combinedClickable(
                    onClick = {},
                    onLongClick = { showActions = true },
                ),
            containerColor = palette.background,
        ) {
          CompositionLocalProvider(
            LocalContentColor provides palette.text,
          ) {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!message.outgoing &&
                    message.senderName.isNotBlank()
                ) {
                    Text(
                        message.senderName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.link,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                            .clickable {
                            if (message.senderId != 0L) {
                                TelegramManager.openProfile(
                                    message.senderId,
                                )
                            }
                        },
                    )
                }
                if (message.forwardFrom.isNotBlank()) {
                    Text(
                        "Forwarded from ${message.forwardFrom}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (message.replyToId != 0L) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(CardShape)
                            .background(palette.quoteBackground)
                            .padding(
                                horizontal = 8.dp, vertical = 6.dp,
                            ),
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier.width(3.dp).height(34.dp)
                                .clip(PillShape)
                                .background(palette.quoteSender),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                message.replyToSender
                                    .ifBlank { "Reply" },
                                style = MaterialTheme.typography
                                    .labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.quoteSender,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                message.replyToText.ifBlank {
                                    "Message"
                                },
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = palette.quoteText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                message.media?.let { media ->
                    MediaContent(
                        message = message,
                        media = media,
                        downloading = downloading,
                        palette = palette,
                    )
                }
                if (message.text.isNotBlank()) {
                    FormattedText(message, palette) {
                        showActions = true
                    }
                }
                translation?.let { translated ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(CardShape)
                            .background(palette.quoteBackground)
                            .padding(
                                horizontal = 8.dp, vertical = 6.dp,
                            ),
                        verticalArrangement =
                            Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Outlined.Translate, null,
                                modifier = Modifier.size(14.dp),
                                tint = palette.muted,
                            )
                            Spacer(Modifier.size(4.dp))
                            Text(
                                "Translation",
                                style = MaterialTheme.typography
                                    .labelSmall,
                                color = palette.muted,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "Hide",
                                style = MaterialTheme.typography
                                    .labelSmall,
                                color = palette.link,
                                modifier = Modifier.clickable {
                                    TelegramManager
                                        .clearTranslation(
                                            message.id,
                                        )
                                },
                            )
                        }
                        Text(
                            translated,
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = palette.quoteText,
                        )
                    }
                }
                message.poll?.let { poll ->
                    PollContent(message, poll, palette)
                }
                if (message.reactions.isNotEmpty()) {
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp),
                    ) {
                        message.reactions.forEach { reaction ->
                            Surface(
                                shape = PillShape,
                                color = if (reaction.chosen) {
                                    palette.chosenReactionBackground
                                } else {
                                    palette.reactionBackground
                                },
                                border = BorderStroke(
                                    1.dp,
                                    palette.muted.copy(alpha = 0.4f),
                                ),
                                modifier = Modifier.clickable {
                                    TelegramManager.react(
                                        message.id,
                                        if (reaction.chosen) {
                                            ""
                                        } else reaction.emoji,
                                    )
                                },
                            ) {
                                Text(
                                    "${reaction.emoji} " +
                                        "${reaction.count}",
                                    style = MaterialTheme.typography
                                        .labelMedium,
                                    color = if (reaction.chosen) {
                                        palette.chosenReactionText
                                    } else {
                                        palette.reactionText
                                    },
                                    modifier = Modifier.padding(
                                        horizontal = 8.dp,
                                        vertical = 3.dp,
                                    ),
                                )
                            }
                        }
                    }
                }
                // Bot inline buttons: glass (translucent fill +
                // hairline border over the bubble), with a
                // spinner while a callback is in flight so the
                // tap visibly registers before the answer lands.
                var pendingButton by remember(message.id) {
                    mutableStateOf<String?>(null)
                }
                message.buttons.forEach { row ->
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp),
                    ) {
                        row.forEach { button ->
                            val pending = pendingButton ==
                                button.text + button.dataB64
                            Surface(
                                shape = PillShape,
                                color = palette.text
                                    .copy(alpha = 0.08f),
                                border = BorderStroke(
                                    1.dp,
                                    palette.text
                                        .copy(alpha = 0.22f),
                                ),
                                modifier = Modifier.weight(1f)
                                    .clickable(
                                        enabled = pendingButton ==
                                            null,
                                    ) {
                                        when (button.type) {
                                            "url" ->
                                                openExternalUrl(
                                                    context,
                                                    button.url,
                                                )
                                            "callback" -> {
                                                pendingButton =
                                                    button.text +
                                                        button.dataB64
                                                TelegramManager
                                                    .callback(
                                                        message.id,
                                                        button.dataB64,
                                                    )
                                            }
                                            "switch" ->
                                                onDraft(button.text)
                                            else -> TelegramManager
                                                .sendText(
                                                    button.text,
                                                )
                                        }
                                    },
                            ) {
                                Row(
                                    Modifier.padding(
                                        horizontal = 8.dp,
                                        vertical = 7.dp,
                                    ),
                                    horizontalArrangement =
                                        Arrangement.Center,
                                    verticalAlignment =
                                        Alignment.CenterVertically,
                                ) {
                                    if (pending) {
                                        CircularProgressIndicator(
                                            modifier =
                                                Modifier.size(13.dp),
                                            strokeWidth = 2.dp,
                                            color = palette.link,
                                        )
                                        Spacer(Modifier.size(6.dp))
                                    }
                                    Text(
                                        button.text, maxLines = 2,
                                        overflow =
                                            TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        fontWeight =
                                            FontWeight.Medium,
                                        color = palette.link,
                                    )
                                }
                            }
                        }
                    }
                }
                // Clear the spinner when the bot answers/edits:
                // a changed button set or a callback answer.
                val callbackAnswer by TelegramManager
                    .callbackAnswer.collectAsState()
                val callbackTick by TelegramManager
                    .callbackTick.collectAsState()
                LaunchedEffect(
                    message.buttons, callbackAnswer, callbackTick,
                ) {
                    if (callbackAnswer != null ||
                        callbackTick > 0
                    ) {
                        pendingButton = null
                    }
                }
                LaunchedEffect(pendingButton) {
                    if (pendingButton != null) {
                        delay(15000)
                        pendingButton = null
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (message.views > 0) {
                        Icon(
                            Icons.Outlined.Visibility, "Views",
                            modifier = Modifier.size(13.dp),
                            tint = palette.muted,
                        )
                        Text(
                            "${message.views}",
                            style = MaterialTheme.typography
                                .labelSmall,
                            color = palette.muted,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        formatTime(message.date),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.muted,
                    )
                    if (message.outgoing) {
                        val read = readOutboxMaxId > 0 &&
                            message.id <= readOutboxMaxId
                        Icon(
                            if (read) {
                                Icons.Outlined.DoneAll
                            } else Icons.Outlined.Done,
                            if (read) "Read" else "Sent",
                            modifier = Modifier.size(14.dp),
                            tint = if (read) {
                                palette.link
                            } else palette.muted,
                        )
                    }
                }
            }
          }
        }
    }
}

@Composable
private fun PollContent(
    message: TgMessage,
    poll: com.gnet.app.telegram.TgPoll,
    palette: BubblePalette,
) {
    var selected by remember(message.id, poll.voted) {
        mutableStateOf(
            poll.answers.filter { it.chosen }
                .map { it.optionB64 }.toSet(),
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            poll.question,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
        )
        Text(
            listOf(
                if (poll.quiz) "Quiz" else "Poll",
                if (poll.anonymousLabel()) {
                    "anonymous"
                } else "public voters",
                if (poll.multipleChoice) {
                    "multiple choice"
                } else "",
                if (poll.closed) "closed" else "",
            ).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = palette.muted,
        )
        poll.answers.forEach { answer ->
            val chosen = answer.optionB64 in selected
            Column(
                Modifier.fillMaxWidth()
                    .clip(CardShape)
                    .background(palette.quoteBackground)
                    .clickable(enabled = !poll.closed &&
                        !(poll.quiz && poll.voted)) {
                        if (poll.multipleChoice) {
                            selected = if (chosen) {
                                selected - answer.optionB64
                            } else selected + answer.optionB64
                        } else {
                            selected = setOf(answer.optionB64)
                            TelegramManager.votePoll(
                                message,
                                listOf(answer.optionB64),
                            )
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        answer.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.quoteText,
                        modifier = Modifier.weight(1f),
                    )
                    if (answer.correct) {
                        Text(
                            "correct",
                            style = MaterialTheme.typography
                                .labelSmall,
                            color = palette.link,
                        )
                    }
                    if (chosen) {
                        Icon(
                            Icons.Outlined.Done, "Your vote",
                            modifier = Modifier.size(16.dp),
                            tint = palette.link,
                        )
                    }
                    if (poll.voted || poll.closed) {
                        Text(
                            "${answer.percent}%",
                            style = MaterialTheme.typography
                                .labelMedium,
                            color = palette.muted,
                        )
                    }
                }
                if (poll.voted || poll.closed) {
                    Box(
                        Modifier.fillMaxWidth().height(4.dp)
                            .clip(PillShape)
                            .background(
                                palette.muted.copy(alpha = 0.25f),
                            ),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(
                                    (answer.percent / 100f)
                                        .coerceIn(0f, 1f),
                                )
                                .height(4.dp)
                                .clip(PillShape)
                                .background(palette.link),
                        )
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "${poll.totalVoters} votes",
                style = MaterialTheme.typography.labelSmall,
                color = palette.muted,
                modifier = Modifier.weight(1f),
            )
            if (poll.multipleChoice && !poll.closed) {
                TextButton(
                    onClick = {
                        TelegramManager.votePoll(
                            message, selected.toList(),
                        )
                    },
                    enabled = selected.isNotEmpty(),
                ) { Text("Vote") }
            }
            if (poll.voted && !poll.quiz && !poll.closed) {
                TextButton(onClick = {
                    selected = emptySet()
                    TelegramManager.votePoll(
                        message, emptyList(),
                    )
                }) { Text("Retract") }
            }
            TextButton(onClick = {
                TelegramManager.refreshPoll(message.id)
            }) { Text("Results") }
        }
    }
}

private fun com.gnet.app.telegram.TgPoll.anonymousLabel():
    Boolean = !publicVoters

@Composable
private fun ActionRow(label: String, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 10.dp),
    )
}

@Composable
private fun MediaContent(
    message: TgMessage,
    media: TgMedia,
    downloading: Boolean,
    palette: BubblePalette,
) {
    val context = LocalContext.current
    // Only this message's progress entry: collecting the whole map
    // recomposed every media bubble on each progress tick.
    val progressState by remember(message.id) {
        TelegramManager.downloadProgress
            .map { it[message.id] }
            .distinctUntilChanged()
    }.collectAsState(
        initial = TelegramManager.downloadProgress.value[message.id],
    )
    val progress = progressState
    val localPath = message.localPath
    val isTgs = media.kind == "sticker_tgs" ||
        localPath?.endsWith(".tgs", true) == true
    val isGifImage = media.mime == "image/gif" ||
        localPath?.endsWith(".gif", true) == true
    // Telegram GIFs are MP4 documents (DocumentAttributeAnimated,
    // mime video/mp4), not image/gif: kind "gif" with a video
    // mime/path previews as a muted looping video. Video
    // stickers (webm) get the same treatment. Still no preview
    // before download: this only runs with a local file.
    val isGifVideo = !isGifImage &&
        (media.kind == "gif" ||
            media.kind == "video_sticker") &&
        (media.mime.startsWith("video/") ||
            localPath?.endsWith(".mp4", true) == true ||
            localPath?.endsWith(".webm", true) == true ||
            localPath?.endsWith(".mov", true) == true)
    val isImage = media.kind == "photo" ||
        media.kind == "sticker" || isGifImage
    val previewable = isImage || isTgs || isGifVideo
    val displayName = media.name.ifBlank {
        localPath?.substringAfterLast('/') ?: media.kind
    }

    if (localPath != null && previewable) {
        // Downloaded image / GIF / animated sticker: inline
        // preview (aspect preserved, never cropped), tap opens
        // the full-screen viewer.
        Box(
            Modifier.fillMaxWidth().clip(CardShape)
                .clickable {
                    TelegramManager.openViewer(
                        TelegramManager.Viewer(
                            path = localPath,
                            kind = media.kind,
                            mime = media.mime,
                            name = displayName,
                        ),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                isTgs -> TgsAnimation(
                    localPath,
                    Modifier.size(180.dp),
                )
                isGifVideo -> LoopingVideo(
                    path = localPath,
                    modifier = if (
                        media.kind == "video_sticker"
                    ) {
                        Modifier.size(180.dp)
                    } else {
                        Modifier.fillMaxWidth()
                            .heightIn(max = 320.dp)
                    },
                    knownRatio = if (
                        media.width > 0 && media.height > 0
                    ) {
                        media.width.toFloat() /
                            media.height.toFloat()
                    } else null,
                    onClick = {
                        TelegramManager.openViewer(
                            TelegramManager.Viewer(
                                path = localPath,
                                kind = media.kind,
                                mime = media.mime,
                                name = displayName,
                            ),
                        )
                    },
                )
                isGifImage -> AnimatedGif(
                    localPath,
                    Modifier.fillMaxWidth()
                        .heightIn(max = 320.dp),
                )
                else -> {
                    val bitmap = rememberDownsampledBitmap(
                        localPath, maxPx = 1080,
                    )
                    if (bitmap != null) {
                        val ratio = if (bitmap.height > 0) {
                            bitmap.width.toFloat() /
                                bitmap.height.toFloat()
                        } else 1f
                        Image(
                            bitmap = bitmap,
                            contentDescription = media.kind,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(
                                    ratio.coerceIn(0.45f, 2.2f),
                                )
                                .heightIn(max = 360.dp),
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        // Decoding (IO, downsampled): hold the
                        // media's aspect so the bubble does not
                        // jump when the bitmap lands.
                        val ratio = if (
                            media.width > 0 && media.height > 0
                        ) {
                            media.width.toFloat() /
                                media.height.toFloat()
                        } else 1.33f
                        Box(
                            Modifier.fillMaxWidth()
                                .aspectRatio(
                                    ratio.coerceIn(0.45f, 2.2f),
                                )
                                .heightIn(max = 360.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                displayName,
                style = MaterialTheme.typography.bodySmall,
                color = palette.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    TelegramManager.saveToDownloads(
                        localPath, displayName, media.mime,
                    )
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    Icons.Outlined.SaveAlt,
                    "Save to Downloads",
                    modifier = Modifier.size(18.dp),
                )
            }
            OutlinedButton(
                onClick = {
                    openLocalFile(context, localPath, media.mime)
                },
                shape = PillShape,
            ) {
                Icon(
                    Icons.Outlined.OpenInNew, null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text("Open")
            }
        }
        return
    }

    val isAudio = media.kind == "voice" ||
        media.kind == "audio" || media.mime.startsWith("audio/")
    val icon = when (media.kind) {
        "photo" -> Icons.Outlined.Photo
        "video", "video_message" -> Icons.Outlined.Videocam
        "video_sticker" -> Icons.Outlined.Movie
        "voice" -> Icons.Outlined.Mic
        "audio" -> Icons.Outlined.MusicNote
        "gif" -> Icons.Outlined.Gif
        "sticker", "sticker_tgs" -> Icons.Outlined.EmojiEmotions
        else -> Icons.Outlined.Description
    }
    val kindLabel = when (media.kind) {
        "video_message" -> "Video message"
        "video_sticker" -> "Video sticker"
        "sticker_tgs" -> "Animated sticker"
        "voice" -> "Voice message"
        else -> media.kind.replaceFirstChar { it.uppercase() }
    }
    val details = buildList {
        if (media.size > 0) add(formatBytes(media.size))
        if (media.duration > 0) add(formatDuration(media.duration))
        if (media.width > 0 && media.height > 0) {
            add("${media.width}x${media.height}")
        }
        if (media.emoji.isNotBlank()) add(media.emoji)
    }.joinToString(" · ")
    val playingThis = localPath != null &&
        TgAudioPlayer.current?.path == localPath &&
        TgAudioPlayer.isPlaying
    fun toggleAudio() {
        val path = localPath ?: return
        TgAudioPlayer.playOrToggle(
            TgNowPlaying(
                path = path,
                title = media.name.ifBlank { kindLabel },
                subtitle = details,
                isVoice = media.kind == "voice",
                seed = message.id,
            ),
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = if (isAudio && localPath != null) {
                Modifier.fillMaxWidth().clip(CardShape)
                    .clickable { toggleAudio() }
            } else {
                Modifier.fillMaxWidth()
            },
        ) {
            IconCircle(icon, kindLabel, size = 40.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    media.name.ifBlank { kindLabel },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (details.isNotBlank()) {
                    Text(
                        details,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.muted,
                        maxLines = 1,
                    )
                }
            }
            when {
                downloading -> {
                    val total = progress?.total?.toLong() ?: 0L
                    val bytes = progress?.bytes?.toLong() ?: 0L
                    if (progress != null && total > 0) {
                        Text(
                            "${(bytes * 100 / total)
                                .coerceIn(0, 100)}%",
                            style = MaterialTheme.typography
                                .labelMedium.copy(
                                    fontFamily = GeistMono,
                                ),
                            color = palette.muted,
                        )
                    } else {
                        // No progress entry yet: indeterminate.
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
                localPath != null -> {
                    IconButton(
                        onClick = {
                            TelegramManager.saveToDownloads(
                                localPath, displayName, media.mime,
                            )
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.SaveAlt,
                            "Save to Downloads",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (isAudio) {
                        OutlinedButton(
                            onClick = { toggleAudio() },
                            shape = PillShape,
                        ) {
                            Icon(
                                if (playingThis) {
                                    Icons.Outlined.Pause
                                } else {
                                    Icons.Outlined.PlayArrow
                                },
                                null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(
                                if (playingThis) "Pause"
                                else "Play",
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                openLocalFile(
                                    context, localPath, media.mime,
                                )
                            },
                            shape = PillShape,
                        ) { Text("Open") }
                    }
                }
                else -> OutlinedButton(
                    onClick = {
                        TelegramManager.downloadMedia(message)
                    },
                    shape = PillShape,
                ) {
                    Icon(
                        Icons.Outlined.Download, null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text("Download")
                }
            }
        }
        if (downloading && progress != null) {
            val bytes = progress.bytes.toLong()
            val total = progress.total.toLong()
            val speed = progress.speedBps.toLong()
            if (total > 0) {
                LinearProgressIndicator(
                    progress = {
                        (bytes.toFloat() / total.toFloat())
                            .coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth()
                        .height(4.dp).clip(PillShape),
                    color = palette.link,
                    trackColor = palette.quoteBackground,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth()
                        .height(4.dp).clip(PillShape),
                    color = palette.link,
                    trackColor = palette.quoteBackground,
                )
            }
            Text(
                buildString {
                    if (total > 0) {
                        append(
                            "${(bytes * 100 / total)
                                .coerceIn(0, 100)}% · ",
                        )
                        append(
                            "${formatBytes(bytes)} / " +
                                formatBytes(total),
                        )
                    } else {
                        append(formatBytes(bytes))
                    }
                    if (speed > 0) {
                        append(" · " + formatSpeed(speed))
                    }
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = GeistMono,
                ),
                color = palette.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Animated GIF via the platform decoder (API 28+); older
 *  devices get the static first frame. No image library. */
@Composable
private fun AnimatedGif(path: String, modifier: Modifier) {
    if (Build.VERSION.SDK_INT >= 28) {
        AndroidView(
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = true
                }
            },
            update = { view ->
                if (view.tag != path) {
                    view.tag = path
                    runCatching {
                        val drawable = ImageDecoder.decodeDrawable(
                            ImageDecoder.createSource(File(path)),
                        )
                        view.setImageDrawable(drawable)
                        (drawable as? AnimatedImageDrawable)
                            ?.start()
                    }.onFailure {
                        view.setImageBitmap(
                            BitmapFactory.decodeFile(path),
                        )
                    }
                }
            },
            modifier = modifier,
        )
    } else {
        val bitmap = remember(path) {
            runCatching {
                BitmapFactory.decodeFile(path)?.asImageBitmap()
            }.getOrNull()
        }
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "GIF",
                modifier = modifier,
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/** Muted looping video for GIF-as-MP4 and video stickers:
 *  platform MediaPlayer on a SurfaceView, no new dependency.
 *  The surface is sized to the video aspect inside the given
 *  bounds (letterboxed, never stretched or cropped), the player
 *  is released on dispose, and a decode error falls back to a
 *  plain message instead of a black box. */
@Composable
private fun LoopingVideo(
    path: String,
    modifier: Modifier = Modifier,
    knownRatio: Float? = null,
    onClick: (() -> Unit)? = null,
) {
    var failed by remember(path) { mutableStateOf(false) }
    var ratio by remember(path, knownRatio) {
        mutableStateOf(knownRatio?.takeIf { it > 0f })
    }
    val player = remember(path) { MediaPlayer() }
    DisposableEffect(path) {
        onDispose {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }
    if (failed) {
        Text(
            "Preview unavailable",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(16.dp),
        )
        return
    }
    BoxWithConstraints(
        modifier.then(
            if (onClick != null) {
                Modifier.clickable { onClick() }
            } else Modifier,
        ),
        contentAlignment = Alignment.Center,
    ) {
        val r = (ratio ?: 1f).coerceIn(0.25f, 4f)
        val maxH = if (maxHeight == Dp.Infinity) {
            maxWidth / r
        } else maxHeight
        val w = minOf(maxWidth, maxH * r)
        val h = w / r
        // key(path): a new file gets a fresh surface + callback
        // bound to its own player, never the previous file's.
        androidx.compose.runtime.key(path) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        // Taps belong to the parent (open viewer /
                        // pinch zoom), not the surface.
                        isClickable = false
                        isFocusable = false
                        holder.addCallback(
                            object : SurfaceHolder.Callback {
                                override fun surfaceCreated(
                                    holder: SurfaceHolder,
                                ) {
                                    runCatching {
                                        player.reset()
                                        player.setDataSource(path)
                                        player.setSurface(
                                            holder.surface,
                                        )
                                        player.isLooping = true
                                        player.setVolume(0f, 0f)
                                        player
                                            .setOnPreparedListener {
                                                mp ->
                                                if (mp.videoWidth > 0 &&
                                                    mp.videoHeight > 0
                                                ) {
                                                    ratio =
                                                        mp.videoWidth
                                                            .toFloat() /
                                                            mp.videoHeight
                                                                .toFloat()
                                                }
                                                mp.start()
                                            }
                                        player
                                            .setOnErrorListener {
                                                _, _, _ ->
                                                failed = true
                                                true
                                            }
                                        player.prepareAsync()
                                    }.onFailure { failed = true }
                                }

                                override fun surfaceChanged(
                                    holder: SurfaceHolder,
                                    format: Int,
                                    width: Int,
                                    height: Int,
                                ) = Unit

                                override fun surfaceDestroyed(
                                    holder: SurfaceHolder,
                                ) {
                                    runCatching {
                                        player.setSurface(null)
                                    }
                                }
                            },
                        )
                    }
                },
                modifier = Modifier.size(w, h),
            )
        }
    }
}

/** Animated .tgs sticker: gunzip to Lottie JSON and play it
 *  with lottie-compose (pinned in build.gradle.kts). */
@Composable
private fun TgsAnimation(path: String, modifier: Modifier) {
    val json = remember(path) {
        runCatching {
            GZIPInputStream(File(path).inputStream())
                .bufferedReader().use { it.readText() }
        }.getOrNull()
    }
    if (json == null) {
        Text(
            "Animated sticker",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(16.dp),
        )
        return
    }
    val composition by rememberLottieComposition(
        LottieCompositionSpec.JsonString(json),
    )
    val progress by animateLottieCompositionAsState(
        composition,
        iterations = LottieConstants.IterateForever,
    )
    LottieAnimation(
        composition = composition,
        progress = { progress },
        modifier = modifier,
        contentScale = ContentScale.Fit,
    )
}

/** Full-screen media viewer: fit scaling, pinch zoom + pan,
 *  double-tap toggles zoom. Back closes just the viewer (stack
 *  handler in App.kt). Save/Open stay one tap away. */
@Composable
private fun MediaViewer(viewer: TelegramManager.Viewer) {
    val context = LocalContext.current
    var scale by remember(viewer.path) { mutableFloatStateOf(1f) }
    var offset by remember(viewer.path) {
        mutableStateOf(Offset.Zero)
    }
    val transformState = rememberTransformableState {
            zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 6f)
        offset = if (scale > 1f) offset + panChange
            else Offset.Zero
    }
    Column(
        Modifier.fillMaxSize().background(Color.Black),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { TelegramManager.closeViewer() },
            ) {
                Icon(
                    Icons.Outlined.Close, "Close viewer",
                    tint = Color.White,
                )
            }
            Text(
                viewer.name.ifBlank { viewer.kind },
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    TelegramManager.saveToDownloads(
                        viewer.path, viewer.name, viewer.mime,
                    )
                },
            ) {
                Icon(
                    Icons.Outlined.SaveAlt, "Save to Downloads",
                    tint = Color.White,
                )
            }
            IconButton(
                onClick = {
                    openLocalFile(
                        context, viewer.path, viewer.mime,
                    )
                },
            ) {
                Icon(
                    Icons.Outlined.OpenInNew, "Open externally",
                    tint = Color.White,
                )
            }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .pointerInput(viewer.path) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                    )
                }
                .transformable(transformState),
            contentAlignment = Alignment.Center,
        ) {
            val zoomed = Modifier.fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                )
            val isTgs = viewer.kind == "sticker_tgs" ||
                viewer.path.endsWith(".tgs", true)
            val isGif = viewer.mime == "image/gif" ||
                viewer.path.endsWith(".gif", true)
            val isGifVideo = !isGif &&
                (viewer.kind == "gif" ||
                    viewer.kind == "video" ||
                    viewer.kind == "video_sticker") &&
                (viewer.mime.startsWith("video/") ||
                    viewer.path.endsWith(".mp4", true) ||
                    viewer.path.endsWith(".webm", true) ||
                    viewer.path.endsWith(".mov", true))
            when {
                isTgs -> TgsAnimation(viewer.path, zoomed)
                isGifVideo -> LoopingVideo(viewer.path, zoomed)
                isGif -> AnimatedGif(viewer.path, zoomed)
                else -> {
                    val bitmap = rememberDownsampledBitmap(
                        viewer.path, maxPx = 2048,
                    )
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = viewer.kind,
                            modifier = zoomed,
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        Text(
                            "Preview unavailable. Use Open " +
                                "externally.",
                            color = Color.White,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The one rich-text builder, shared by message bubbles (text or
 * media caption — same field), chat-list previews and search
 * hits. Entity offsets are UTF-16 code units, matching Kotlin
 * string indices; out-of-range spans (e.g. a truncated list
 * preview) are coerced, never crash. [annotate] adds the tap
 * annotations (url/mention/code/spoiler) bubbles resolve;
 * previews render styles only. Spoilers stay hidden unless
 * [spoilerRevealed].
 */
private fun tgAnnotated(
    text: String,
    entities: List<TgEntity>,
    linkColor: Color,
    quoteBackground: Color,
    spoilerBackground: Color,
    spoilerRevealed: Boolean,
    annotate: Boolean,
): AnnotatedString = buildAnnotatedString {
    append(text)
    tgEntitySpans(text, entities).forEach { entity ->
        val start = entity.start
        val end = entity.end
        when (entity.type) {
            "bold" -> addStyle(
                SpanStyle(fontWeight = FontWeight.Bold),
                start, end,
            )
            "italic" -> addStyle(
                SpanStyle(fontStyle = FontStyle.Italic),
                start, end,
            )
            "underline" -> addStyle(
                SpanStyle(
                    textDecoration = TextDecoration.Underline,
                ),
                start, end,
            )
            "strikethrough", "strike" -> addStyle(
                SpanStyle(
                    textDecoration = TextDecoration.LineThrough,
                ),
                start, end,
            )
            "code", "pre" -> {
                addStyle(
                    SpanStyle(fontFamily = FontFamily.Monospace),
                    start, end,
                )
                if (annotate) {
                    addStringAnnotation(
                        "code", text.substring(start, end),
                        start, end,
                    )
                }
            }
            "blockquote", "quote", "expandable_blockquote" ->
                addStyle(
                    SpanStyle(background = quoteBackground),
                    start, end,
                )
            "spoiler" -> {
                if (!spoilerRevealed) {
                    addStyle(
                        SpanStyle(
                            background = spoilerBackground,
                            color = spoilerBackground,
                        ),
                        start, end,
                    )
                }
                if (annotate) {
                    addStringAnnotation(
                        "spoiler", "", start, end,
                    )
                }
            }
            "text_url", "url", "email", "phone" -> {
                addStyle(
                    SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                    ),
                    start, end,
                )
                if (annotate) {
                    addStringAnnotation(
                        "url",
                        entity.url.ifBlank {
                            text.substring(start, end)
                        },
                        start, end,
                    )
                }
            }
            "mention", "mention_name", "text_mention" -> {
                addStyle(
                    SpanStyle(color = linkColor), start, end,
                )
                if (annotate) {
                    addStringAnnotation(
                        "mention",
                        if (entity.userId != 0L) {
                            entity.userId.toString()
                        } else {
                            text.substring(start, end)
                        },
                        start, end,
                    )
                }
            }
            "hashtag", "cashtag", "bot_command" -> addStyle(
                SpanStyle(color = linkColor), start, end,
            )
            // custom_emoji / bank_card / unknown: plain text.
            else -> Unit
        }
    }
}

/** Message text with Telegram entities rendered: bold, italic,
 *  underline, strike, mono, quote background, clickable links and
 *  mentions, tap-to-reveal spoilers. Entity offsets are UTF-16
 *  code units, matching Kotlin string indices.
 *
 *  Taps resolve by annotation at the tapped offset, in order:
 *  spoiler (reveal) > link (menu: open / copy / open in
 *  Telegram) > mention > mono/pre (copy the span). Paragraph
 *  direction follows the first strong character, so an RTL
 *  message stays RTL-aligned even with LTR words inside (and
 *  vice versa); only this text flips, never the bubble row. */
@Composable
private fun FormattedText(
    message: TgMessage,
    palette: BubblePalette,
    onLongPress: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var spoilerRevealed by remember(message.id) {
        mutableStateOf(false)
    }
    var linkMenu by remember(message.id) {
        mutableStateOf<String?>(null)
    }
    val linkColor = palette.link
    val quoteBg = palette.quoteBackground
    val spoilerBg = palette.muted
    val annotated = remember(
        message.id, message.text, message.entities,
        spoilerRevealed, linkColor, quoteBg, spoilerBg,
    ) {
        val built = if (message.entities.isNotEmpty()) {
            tgAnnotated(
                message.text, message.entities,
                linkColor = linkColor,
                quoteBackground = quoteBg,
                spoilerBackground = spoilerBg,
                spoilerRevealed = spoilerRevealed,
                annotate = true,
            )
        } else {
            // No entities arrived (e.g. an echo of our own
            // formatted send): render composer markers instead
            // of showing them raw.
            parseMarkdownMarkers(message.text, linkColor)
                ?: AnnotatedString(message.text)
        }
        // NEVER empty when the message text is not: any
        // entity/annotation failure falls back to plain text.
        if (built.text.isEmpty() && message.text.isNotEmpty()) {
            AnnotatedString(message.text)
        } else built
    }
    val direction = remember(message.text) {
        firstStrongDirection(message.text)
    }
    val style = MaterialTheme.typography.bodyMedium.copy(
        color = palette.text,
        textAlign = TextAlign.Start,
    )
    var layoutResult by remember(message.id) {
        mutableStateOf<TextLayoutResult?>(null)
    }
    // Tap resolves annotations at the tapped offset (order in
    // the doc comment); long-press opens the message actions,
    // same as the rest of the bubble. One gesture detector for
    // both, so neither steals the other.
    fun handleTap(offset: Int) {
        annotated.getStringAnnotations(
            "spoiler", offset, offset,
        ).firstOrNull()?.let {
            spoilerRevealed = !spoilerRevealed
            return
        }
        annotated.getStringAnnotations(
            "url", offset, offset,
        ).firstOrNull()?.let {
            linkMenu = it.item
            return
        }
        annotated.getStringAnnotations(
            "mention", offset, offset,
        ).firstOrNull()?.let {
            val userId = it.item.toLongOrNull()
            if (userId != null && userId != 0L) {
                TelegramManager.openProfile(userId)
            } else {
                // @username gets the link menu; "Open in
                // Telegram" joins/opens it.
                linkMenu = "https://t.me/" +
                    it.item.trim().removePrefix("@")
            }
            return
        }
        annotated.getStringAnnotations(
            "code", offset, offset,
        ).firstOrNull()?.let {
            clipboard.setText(AnnotatedString(it.item))
            Toast.makeText(
                context, "Copied", Toast.LENGTH_SHORT,
            ).show()
        }
    }
    Box(Modifier.fillMaxWidth()) {
        CompositionLocalProvider(
            LocalLayoutDirection provides direction,
        ) {
            Text(
                annotated,
                style = style,
                onTextLayout = { layoutResult = it },
                modifier = Modifier.fillMaxWidth()
                    .pointerInput(message.id, annotated) {
                        detectTapGestures(
                            onTap = { pos ->
                                layoutResult
                                    ?.getOffsetForPosition(pos)
                                    ?.let { handleTap(it) }
                            },
                            onLongPress = { onLongPress() },
                        )
                    },
            )
        }
        linkMenu?.let { target ->
            DropdownMenu(
                expanded = true,
                onDismissRequest = { linkMenu = null },
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            target,
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {},
                    enabled = false,
                )
                DropdownMenuItem(
                    text = { Text("Open link") },
                    onClick = {
                        linkMenu = null
                        openExternalUrl(context, target)
                    },
                )
                DropdownMenuItem(
                    text = { Text("Copy link") },
                    onClick = {
                        linkMenu = null
                        clipboard.setText(AnnotatedString(target))
                        Toast.makeText(
                            context, "Link copied",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                )
                // Only for links that resolve to a chat/bot/
                // invite in-app; anything else (web, email,
                // phone, t.me/c/... private links) hides it.
                parseTelegramLink(target)?.let { tg ->
                    DropdownMenuItem(
                        text = { Text("Open in Telegram") },
                        onClick = {
                            linkMenu = null
                            val param = tg.startParam
                            if (param != null) {
                                TelegramManager.startBot(
                                    tg.target, param,
                                )
                            } else {
                                TelegramManager.join(tg.target)
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * Fallback renderer for composer markers when a message carries
 * no entities: **bold** / *bold*, _italic_, __underline__,
 * ~strike~ / ~~strike~~, `code`, ||spoiler||, [text](url).
 * Returns null when the text has no markers (render plain).
 * Deliberately small: first closing marker wins, no nesting
 * beyond one level, unmatched markers stay literal.
 */
private fun parseMarkdownMarkers(
    text: String,
    linkColor: Color,
): AnnotatedString? {
    val markers = listOf(
        "**" to "bold", "__" to "underline", "~~" to "strike",
        "||" to "spoiler", "*" to "bold", "_" to "italic",
        "~" to "strike", "`" to "code",
    )
    if (markers.none { text.contains(it.first) } &&
        !text.contains("](")
    ) {
        return null
    }
    var found = false
    val result = buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            // [label](url)
            if (text[i] == '[') {
                val close = text.indexOf("](", i)
                val endParen = if (close > i) {
                    text.indexOf(')', close + 2)
                } else -1
                if (close > i && endParen > close) {
                    val label = text.substring(i + 1, close)
                    val url = text.substring(close + 2, endParen)
                    val start = length
                    append(label)
                    addStyle(
                        SpanStyle(
                            color = linkColor,
                            textDecoration =
                                TextDecoration.Underline,
                        ),
                        start, length,
                    )
                    addStringAnnotation(
                        "url", url, start, length,
                    )
                    found = true
                    i = endParen + 1
                    continue
                }
            }
            val marker = markers.firstOrNull { (token, _) ->
                text.startsWith(token, i)
            }
            if (marker != null) {
                val (token, kind) = marker
                val close = text.indexOf(token, i + token.length)
                if (close > i + token.length) {
                    val inner = text.substring(
                        i + token.length, close,
                    )
                    if (!inner.contains('\n')) {
                        val start = length
                        append(inner)
                        val style = when (kind) {
                            "bold" -> SpanStyle(
                                fontWeight = FontWeight.Bold,
                            )
                            "italic" -> SpanStyle(
                                fontStyle = FontStyle.Italic,
                            )
                            "underline" -> SpanStyle(
                                textDecoration =
                                    TextDecoration.Underline,
                            )
                            "strike" -> SpanStyle(
                                textDecoration =
                                    TextDecoration.LineThrough,
                            )
                            "code" -> SpanStyle(
                                fontFamily = FontFamily.Monospace,
                            )
                            else -> SpanStyle(
                                background =
                                    androidx.compose.ui.graphics
                                        .Color.Gray,
                                color =
                                    androidx.compose.ui.graphics
                                        .Color.Gray,
                            )
                        }
                        addStyle(style, start, length)
                        if (kind == "code") {
                            addStringAnnotation(
                                "code", inner, start, length,
                            )
                        }
                        found = true
                        i = close + token.length
                        continue
                    }
                }
            }
            append(text[i])
            i++
        }
    }
    return if (found) result else null
}

// ── Profile view ─────────────────────────────────────────────────

@Composable
private fun TelegramProfileView(
    onOpenSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val profile by TelegramManager.profile.collectAsState()
    val loading by TelegramManager.profileLoading.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader("Profile", "")
        val current = profile
        if (current == null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(
                    if (loading) "Loading profile..."
                    else "Profile unavailable.",
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            return@Column
        }
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val avatarPath = current.avatarPath
                    val bitmap = rememberDownsampledBitmap(
                        avatarPath, maxPx = 256,
                    )
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "Avatar",
                            modifier = Modifier.size(72.dp)
                                .clip(CircleShape)
                                .clickable {
                                    // Current profile photo,
                                    // as video when it is one
                                    // (avatar file is a poster).
                                    TelegramManager
                                        .showCurrentProfilePhoto()
                                },
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        ChatAvatar(
                            current.title, current.kind, size = 72.dp,
                        )
                    }
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                current.title,
                                style = MaterialTheme.typography
                                    .titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (current.verified) {
                                Icon(
                                    Icons.Outlined.Verified,
                                    "Verified",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme
                                        .primary,
                                )
                            }
                        }
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                        ) {
                            if (current.kind.isNotBlank()) {
                                SmallChip(current.kind)
                            }
                            if (current.verified) {
                                SmallChip("verified")
                            }
                        }
                    }
                }
                if (current.avatarPath == null && current.hasAvatar) {
                    OutlinedButton(
                        onClick = {
                            TelegramManager.downloadAvatar()
                        },
                        enabled = !loading,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                            .height(44.dp),
                    ) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.size(8.dp))
                        }
                        Text("Download avatar")
                    }
                }
                Button(
                    onClick = { TelegramManager.openChat(current.id) },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Open chat") }
                // Profile photos: browse all of them, or jump
                // straight to the current one. Video profile
                // photos download as MP4 and play in the viewer.
                val profilePhotos by TelegramManager
                    .profilePhotos.collectAsState()
                val profilePhotosLoading by TelegramManager
                    .profilePhotosLoading.collectAsState()
                var photoIndex by remember(current.id) {
                    mutableStateOf(0)
                }
                // Browse without extra taps: load the list on
                // open and download each selected photo/video
                // for inline preview (no viewer forced).
                LaunchedEffect(current.id) {
                    TelegramManager.loadProfilePhotos()
                }
                LaunchedEffect(
                    profilePhotos.getOrNull(photoIndex)?.id,
                ) {
                    val selected =
                        profilePhotos.getOrNull(photoIndex)
                    if (selected != null &&
                        selected.localPath == null
                    ) {
                        TelegramManager.downloadProfilePhoto(
                            selected, openViewer = false,
                        )
                    }
                }
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            photoIndex = 0
                            TelegramManager.loadProfilePhotos()
                        },
                        enabled = !profilePhotosLoading,
                        shape = PillShape,
                        modifier = Modifier.weight(1f)
                            .height(44.dp),
                    ) {
                        if (profilePhotosLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.size(8.dp))
                        }
                        Text("All profile photos", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            TelegramManager
                                .showCurrentProfilePhoto()
                        },
                        enabled = !profilePhotosLoading,
                        shape = PillShape,
                        modifier = Modifier.weight(1f)
                            .height(44.dp),
                    ) {
                        Text(
                            "Show current profile photo",
                            maxLines = 1,
                        )
                    }
                }
                if (profilePhotos.isNotEmpty()) {
                    val index = photoIndex.coerceIn(
                        0, profilePhotos.lastIndex,
                    )
                    val photo = profilePhotos[index]
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            onClick = {
                                photoIndex =
                                    (index - 1).coerceAtLeast(0)
                            },
                            enabled = index > 0,
                        ) {
                            Icon(
                                Icons.Outlined
                                    .KeyboardArrowLeft,
                                "Previous profile photo",
                            )
                        }
                        Column(
                            Modifier.weight(1f),
                            horizontalAlignment =
                                Alignment.CenterHorizontally,
                        ) {
                            Text(
                                "${index + 1} / " +
                                    "${profilePhotos.size}" +
                                    if (photo.current) {
                                        " · current"
                                    } else "",
                                style = MaterialTheme.typography
                                    .labelMedium,
                            )
                            Text(
                                listOf(
                                    if (photo.hasVideo) {
                                        "Video profile photo"
                                    } else "Photo",
                                    if (photo.date > 0) {
                                        formatDateTime(
                                            photo.date.toLong(),
                                        )
                                    } else "",
                                ).filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        IconButton(
                            onClick = {
                                photoIndex = (index + 1)
                                    .coerceAtMost(
                                        profilePhotos.lastIndex,
                                    )
                            },
                            enabled =
                                index < profilePhotos.lastIndex,
                        ) {
                            Icon(
                                Icons.Outlined
                                    .KeyboardArrowRight,
                                "Next profile photo",
                            )
                        }
                    }
                    // Downloaded stills preview inline; video
                    // photos play inline once downloaded.
                    val local = photo.localPath
                    if (local != null && photo.localIsVideo) {
                        LoopingVideo(
                            local,
                            Modifier.fillMaxWidth()
                                .height(240.dp)
                                .clip(CardShape),
                        )
                    } else if (local != null) {
                        val bmp = rememberDownsampledBitmap(
                            local, maxPx = 512,
                        )
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription =
                                    "Profile photo",
                                modifier = Modifier.fillMaxWidth()
                                    .height(240.dp)
                                    .clip(CardShape),
                                contentScale =
                                    ContentScale.Crop,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            TelegramManager
                                .downloadProfilePhoto(photo)
                        },
                        enabled = !profilePhotosLoading,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Icon(
                            if (photo.hasVideo) {
                                Icons.Outlined.PlayArrow
                            } else Icons.Outlined.Photo,
                            null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            when {
                                photo.localPath != null &&
                                    photo.hasVideo ->
                                    "Play profile video"
                                photo.localPath != null ->
                                    "View profile photo"
                                photo.hasVideo ->
                                    "Download and play video"
                                else -> "Download profile photo"
                            },
                        )
                    }
                }
                val me by TelegramManager.me.collectAsState()
                if (current.isSelf || current.id == me?.id) {
                    OutlinedButton(
                        onClick = onOpenSettings,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Edit, null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("Edit my profile")
                    }
                } else if (current.kind == "user" ||
                    current.kind == "bot"
                ) {
                    var confirmBlock by remember(current.id) {
                        mutableStateOf(false)
                    }
                    if (confirmBlock) {
                        AlertDialog(
                            onDismissRequest = {
                                confirmBlock = false
                            },
                            title = { Text("Block user?") },
                            text = {
                                Text(
                                    "Block ${current.title}? " +
                                        "They will not be able " +
                                        "to message you.",
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmBlock = false
                                    TelegramManager.setBlocked(
                                        current.id, true,
                                        current.title,
                                        current.username,
                                    )
                                }) {
                                    Text(
                                        "Block",
                                        color = MaterialTheme
                                            .colorScheme.error,
                                    )
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = {
                                        confirmBlock = false
                                    },
                                ) { Text("Cancel") }
                            },
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (current.blocked) {
                                TelegramManager.setBlocked(
                                    current.id, false,
                                )
                            } else confirmBlock = true
                        },
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Block, null,
                            modifier = Modifier.size(18.dp),
                            tint = if (current.blocked) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            if (current.blocked) {
                                "Unblock"
                            } else "Block",
                        )
                    }
                }
            }
        }
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (current.username.isNotBlank()) {
                    ProfileRow(
                        "Username",
                        "@" + current.username.removePrefix("@"),
                    )
                }
                if (current.bio.isNotBlank()) {
                    ProfileRow("Bio", current.bio)
                }
                if (current.phone.isNotBlank()) {
                    ProfileRow("Phone", current.phone)
                }
                if (current.birthday.isNotBlank()) {
                    ProfileRow("Birthday", current.birthday)
                }
                if (current.online.isNotBlank()) {
                    ProfileRow("Status", current.online)
                }
                if (current.members > 0) {
                    ProfileRow("Members", "${current.members}")
                }
                if (current.commonChats > 0) {
                    ProfileRow(
                        "Common chats", "${current.commonChats}",
                    )
                }
                if (current.music.isNotBlank()) {
                    ProfileRow("Music", current.music)
                }
                if (current.profileVideos > 0) {
                    ProfileRow(
                        "Profile videos", "${current.profileVideos}",
                    )
                }
                ProfileRow("ID", "${current.id}")
            }
        }
        // Music is always shown for user profiles (empty state
        // included), and whenever items exist for other kinds.
        if (current.kind == "user" ||
            current.musicItems.isNotEmpty()
        ) {
            val musicDownloading by TelegramManager
                .musicDownloading.collectAsState()
            val downloadProgress by TelegramManager
                .downloadProgress.collectAsState()
            SectionLabel("Music")
            RelayCard {
                Column(
                    Modifier.padding(
                        horizontal = 18.dp, vertical = 6.dp,
                    ),
                ) {
                    if (current.musicItems.isEmpty()) {
                        Text(
                            "No music",
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier
                                .padding(vertical = 10.dp),
                        )
                    }
                    current.musicItems.forEach { item ->
                        Row(
                            Modifier.fillMaxWidth()
                                .then(
                                    if (item.localPath != null) {
                                        Modifier.clickable {
                                            TgAudioPlayer
                                                .playOrToggle(
                                                    TgNowPlaying(
                                                        path = item
                                                            .localPath!!,
                                                        title = item
                                                            .title
                                                            .ifBlank {
                                                                item
                                                                    .fileName
                                                                    .ifBlank {
                                                                        "Track"
                                                                    }
                                                            },
                                                        subtitle =
                                                            item.performer,
                                                        isVoice = false,
                                                        seed = item.ref
                                                            .hashCode()
                                                            .toLong(),
                                                    ),
                                                )
                                        }
                                    } else Modifier,
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(10.dp),
                        ) {
                            IconCircle(
                                Icons.Outlined.MusicNote,
                                "Music", size = 40.dp,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.title.ifBlank {
                                        item.fileName
                                            .ifBlank { "Track" }
                                    },
                                    style = MaterialTheme
                                        .typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                )
                                val sub = buildList {
                                    if (item.performer
                                            .isNotBlank()
                                    ) {
                                        add(item.performer)
                                    }
                                    if (item.duration > 0) {
                                        add(
                                            formatDuration(
                                                item.duration,
                                            ),
                                        )
                                    }
                                    if (item.size > 0) {
                                        add(formatBytes(item.size))
                                    }
                                }.joinToString(" · ")
                                if (sub.isNotBlank()) {
                                    Text(
                                        sub,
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
                            }
                            val local = item.localPath
                            when {
                                item.ref in musicDownloading -> {
                                    val mp = downloadProgress[
                                        TelegramManager
                                            .musicProgressKey(
                                                item.ref,
                                            ),
                                    ]
                                    if (mp != null &&
                                        mp.total > 0
                                    ) {
                                        Text(
                                            "${(mp.bytes * 100 /
                                                mp.total)
                                                .coerceIn(0, 100)}%",
                                            style = MaterialTheme
                                                .typography
                                                .labelMedium.copy(
                                                    fontFamily =
                                                        GeistMono,
                                                ),
                                            color = MaterialTheme
                                                .colorScheme
                                                .onSurfaceVariant,
                                        )
                                    } else {
                                        CircularProgressIndicator(
                                            modifier =
                                                Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                }
                                local != null -> {
                                    IconButton(
                                        onClick = {
                                            TelegramManager
                                                .saveToDownloads(
                                                    local,
                                                    item.fileName
                                                        .ifBlank {
                                                            item.title +
                                                                ".mp3"
                                                        },
                                                    "audio/mpeg",
                                                )
                                        },
                                        modifier =
                                            Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.Outlined
                                                .SaveAlt,
                                            "Save to Downloads",
                                            modifier =
                                                Modifier.size(18.dp),
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            TgAudioPlayer
                                                .playOrToggle(
                                                    TgNowPlaying(
                                                        path = local,
                                                        title = item
                                                            .title
                                                            .ifBlank {
                                                                item
                                                                    .fileName
                                                                    .ifBlank {
                                                                        "Track"
                                                                    }
                                                            },
                                                        subtitle =
                                                            item.performer,
                                                        isVoice = false,
                                                        seed = item.ref
                                                            .hashCode()
                                                            .toLong(),
                                                    ),
                                                )
                                        },
                                        shape = PillShape,
                                    ) {
                                        Text(
                                            if (
                                                TgAudioPlayer.current
                                                    ?.path == local &&
                                                TgAudioPlayer.isPlaying
                                            ) {
                                                "Pause"
                                            } else {
                                                "Play"
                                            },
                                        )
                                    }
                                }
                                else -> OutlinedButton(
                                    onClick = {
                                        TelegramManager
                                            .downloadMusic(item)
                                    },
                                    shape = PillShape,
                                ) {
                                    Icon(
                                        Icons.Outlined.Download,
                                        null,
                                        modifier =
                                            Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.size(6.dp))
                                    Text("Download")
                                }
                            }
                        }
                    }
                }
            }
        }
        if (current.botCommands.isNotEmpty()) {
            SectionLabel("Bot commands")
            RelayCard {
                Column(
                    Modifier.padding(
                        horizontal = 18.dp, vertical = 6.dp,
                    ),
                ) {
                    current.botCommands.forEach { cmd ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    TelegramManager
                                        .openChat(current.id)
                                    TelegramManager.sendText(
                                        "/" + cmd.command
                                            .removePrefix("/"),
                                    )
                                }
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                "/" + cmd.command.removePrefix("/"),
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (cmd.description.isNotBlank()) {
                                Text(
                                    cmd.description,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ProfileRow(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.6f),
        )
    }
}


// ── Internal audio / voice / music player ────────────────────────
// File-level state (not remember): playback and the mini-player
// survive dialogs <-> chat <-> profile navigation inside the
// Telegram page. TelegramScreen's root DisposableEffect stops and
// releases it when the page itself leaves composition, and
// TelegramManager.onStopPlayback does the same on Utilities Stop.

private data class TgNowPlaying(
    val path: String,
    val title: String,
    val subtitle: String,
    val isVoice: Boolean,
    /** Deterministic waveform seed (message id / music ref). */
    val seed: Long,
)

private object TgAudioPlayer {
    var current by mutableStateOf<TgNowPlaying?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private var player: MediaPlayer? = null
    private var prepared = false

    fun playOrToggle(item: TgNowPlaying) {
        if (current?.path == item.path) toggle() else start(item)
    }

    fun toggle() {
        val mp = player ?: return
        if (!prepared) return
        runCatching {
            if (mp.isPlaying) {
                mp.pause()
                isPlaying = false
                positionMs = mp.currentPosition.toLong()
            } else {
                // Restart from the top after completion.
                if (durationMs > 0 &&
                    positionMs >= durationMs - 250
                ) {
                    mp.seekTo(0)
                    positionMs = 0L
                }
                mp.start()
                applySpeed(mp)
                isPlaying = true
            }
        }.onFailure {
            error = "Cannot play this file"
            isPlaying = false
        }
    }

    fun seekTo(ms: Long) {
        val mp = player ?: return
        if (!prepared) return
        val target = ms.coerceIn(0L, durationMs.coerceAtLeast(0L))
        runCatching {
            mp.seekTo(target.toInt())
            positionMs = target
        }
    }

    fun cycleSpeed() {
        speed = when (speed) {
            1f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }
        // Applying playback params while paused can resume
        // playback on some devices; store it and apply on the
        // next start instead.
        val mp = player
        if (mp != null && prepared && isPlaying) {
            runCatching { applySpeed(mp) }
        }
    }

    fun stop() {
        releasePlayer()
        current = null
        isPlaying = false
        positionMs = 0L
        durationMs = 0L
        error = null
        speed = 1f
    }

    /** Polled by the mini-player while it is on screen. */
    fun refresh() {
        val mp = player ?: return
        if (!prepared) return
        runCatching {
            positionMs = mp.currentPosition.toLong()
            if (mp.duration > 0) {
                durationMs = mp.duration.toLong()
            }
            isPlaying = mp.isPlaying
        }
    }

    private fun applySpeed(mp: MediaPlayer) {
        mp.playbackParams = PlaybackParams()
            .setSpeed(speed).setPitch(1f)
    }

    private fun releasePlayer() {
        player?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        player = null
        prepared = false
    }

    private fun start(item: TgNowPlaying) {
        releasePlayer()
        current = item
        isPlaying = false
        positionMs = 0L
        durationMs = 0L
        error = null
        if (!File(item.path).exists()) {
            error = "File not found"
            return
        }
        val mp = MediaPlayer()
        player = mp
        runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(
                        if (item.isVoice) {
                            AudioAttributes.CONTENT_TYPE_SPEECH
                        } else {
                            AudioAttributes.CONTENT_TYPE_MUSIC
                        },
                    )
                    .build(),
            )
            mp.setOnPreparedListener { ready ->
                prepared = true
                if (ready.duration > 0) {
                    durationMs = ready.duration.toLong()
                }
                runCatching {
                    ready.start()
                    applySpeed(ready)
                    isPlaying = true
                }.onFailure {
                    error = "Cannot play this file"
                    isPlaying = false
                }
            }
            mp.setOnCompletionListener {
                isPlaying = false
                if (durationMs > 0) positionMs = durationMs
            }
            mp.setOnErrorListener { _, _, _ ->
                error = "Cannot play this file"
                isPlaying = false
                true
            }
            mp.setDataSource(item.path)
            mp.prepareAsync()
        }.onFailure {
            error = "Cannot play this file"
            isPlaying = false
            releasePlayer()
        }
    }
}

/**
 * Mini-player pinned above the composer in chat and at the
 * bottom of the dialogs / profile pages. Renders nothing when
 * no track is loaded.
 */
@Composable
private fun TgMiniPlayerBar(
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 20.dp,
) {
    val current = TgAudioPlayer.current ?: return
    LaunchedEffect(current.path) {
        while (true) {
            TgAudioPlayer.refresh()
            delay(250)
        }
    }
    var scrub by remember(current.path) {
        mutableStateOf<Float?>(null)
    }
    val duration = TgAudioPlayer.durationMs
    val fraction = scrub ?: if (duration > 0) {
        (TgAudioPlayer.positionMs.toFloat() / duration.toFloat())
            .coerceIn(0f, 1f)
    } else {
        0f
    }
    val shownPosition = if (scrub != null && duration > 0) {
        (fraction * duration).toLong()
    } else {
        TgAudioPlayer.positionMs
    }
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = modifier.fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                IconCircle(
                    if (current.isVoice) {
                        Icons.Outlined.Mic
                    } else {
                        Icons.Outlined.MusicNote
                    },
                    null,
                    size = 36.dp,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        current.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val sub = TgAudioPlayer.error
                        ?: current.subtitle
                    if (sub.isNotBlank()) {
                        Text(
                            sub,
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = if (
                                TgAudioPlayer.error != null
                            ) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme
                                    .onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                TextButton(
                    onClick = { TgAudioPlayer.cycleSpeed() },
                    contentPadding = PaddingValues(
                        horizontal = 8.dp, vertical = 4.dp,
                    ),
                ) {
                    Text(
                        when (TgAudioPlayer.speed) {
                            1.5f -> "1.5x"
                            2f -> "2x"
                            else -> "1x"
                        },
                        style = MaterialTheme.typography
                            .labelMedium.copy(
                                fontFamily = GeistMono,
                            ),
                    )
                }
                IconButton(
                    onClick = { TgAudioPlayer.toggle() },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        if (TgAudioPlayer.isPlaying) {
                            Icons.Outlined.Pause
                        } else {
                            Icons.Outlined.PlayArrow
                        },
                        if (TgAudioPlayer.isPlaying) {
                            "Pause"
                        } else {
                            "Play"
                        },
                    )
                }
                IconButton(
                    onClick = { TgAudioPlayer.stop() },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Outlined.Close, "Close player",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (current.isVoice) {
                VoiceWaveform(current.seed, fraction) { target ->
                    if (duration > 0) {
                        TgAudioPlayer.seekTo(
                            (target * duration).toLong(),
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    formatClockMs(shownPosition),
                    style = MaterialTheme.typography
                        .labelSmall.copy(fontFamily = GeistMono),
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                Slider(
                    value = fraction,
                    onValueChange = { scrub = it },
                    onValueChangeFinished = {
                        scrub?.let { target ->
                            if (duration > 0) {
                                TgAudioPlayer.seekTo(
                                    (target * duration).toLong(),
                                )
                            }
                        }
                        scrub = null
                    },
                    enabled = duration > 0,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    formatClockMs(duration),
                    style = MaterialTheme.typography
                        .labelSmall.copy(fontFamily = GeistMono),
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
        }
    }
}

/** Placeholder voice waveform: deterministic bar heights from
 *  [seed], filled up to [fraction]; tap seeks. */
@Composable
private fun VoiceWaveform(
    seed: Long,
    fraction: Float,
    onSeek: (Float) -> Unit,
) {
    val heights = remember(seed) {
        val random = Random(seed)
        List(36) { 0.3f + random.nextFloat() * 0.7f }
    }
    Row(
        Modifier.fillMaxWidth().height(28.dp)
            .pointerInput(seed) {
                detectTapGestures { pos ->
                    if (size.width > 0) {
                        onSeek(
                            (pos.x / size.width.toFloat())
                                .coerceIn(0f, 1f),
                        )
                    }
                }
            },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        heights.forEachIndexed { index, height ->
            Box(
                Modifier.weight(1f)
                    .height((28f * height).dp)
                    .clip(PillShape)
                    .background(
                        if (
                            (index + 1).toFloat() /
                                heights.size <= fraction
                        ) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme
                                .outlineVariant
                        },
                    ),
            )
        }
    }
}

// ── Last-fetch tag ───────────────────────────────────────────────
// Same fixed status-dot colors as the tags in Components.kt, so
// green/amber/red stay semantic under dynamic/accent themes.
private val TgTagGreen = Color(0xFF12B76A)
private val TgTagAmber = Color(0xFFF79009)
private val TgTagRed = Color(0xFFF04438)

/**
 * Vercel-like pill in the dialogs header: how long ago chats
 * were last fetched. Green under 5 min, amber 5-60 min, red
 * over 60 min, grey "never" before the first fetch. Re-ticks
 * every 25 s so the label/color age live.
 */
@Composable
private fun LastFetchTag() {
    val lastFetchAt by TelegramManager.lastFetchAt.collectAsState()
    val pollingActive by TelegramManager.pollingActive
        .collectAsState()
    var now by remember {
        mutableLongStateOf(System.currentTimeMillis())
    }
    // Re-tick the age label, and snap "now" forward the moment
    // a fetch/poll lands so the tag flips to "just now" on the
    // same recomposition (collectAsState on both flows).
    LaunchedEffect(lastFetchAt) {
        now = System.currentTimeMillis()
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
        ageMs < 5 * 60_000 -> TgTagGreen
        ageMs <= 60 * 60_000 -> TgTagAmber
        else -> TgTagRed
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
            if (pollingActive) {
                CircularProgressIndicator(
                    modifier = Modifier.size(10.dp),
                    strokeWidth = 1.5.dp,
                    color = dotColor,
                )
            } else {
                Box(
                    Modifier.size(6.dp).clip(CircleShape)
                        .background(dotColor),
                )
            }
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

private fun formatClockMs(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val sec = totalSec % 60
    return if (h > 0) {
        "%d:%02d:%02d".format(h, m, sec)
    } else {
        "%d:%02d".format(m, sec)
    }
}

private fun formatSpeed(bytesPerSec: Long): String = when {
    bytesPerSec < 1024 -> "$bytesPerSec B/s"
    bytesPerSec < 1024 * 1024 ->
        "%.0f KB/s".format(bytesPerSec / 1024.0)
    else -> "%.1f MB/s".format(bytesPerSec / (1024.0 * 1024))
}

// ── Small helpers ────────────────────────────────────────────────

/** Paragraph direction from the first strong character
 *  (Unicode bidi classes L vs R/AL). Digits, punctuation and
 *  emoji are weak/neutral and skipped, so "123 سلام" is RTL
 *  and "123 hello" is LTR; text with no strong character
 *  defaults to LTR. */
private fun firstStrongDirection(text: String): LayoutDirection {
    var i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT ->
                return LayoutDirection.Ltr
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC ->
                return LayoutDirection.Rtl
        }
        i += Character.charCount(cp)
    }
    return LayoutDirection.Ltr
}

/** A Telegram link that can be opened in-app: [target] is a
 *  canonical t.me link for TelegramManager.join (which parses
 *  username / +invite / joinchat), [startParam] switches the
 *  action to TelegramManager.startBot. */
private data class TgLinkTarget(
    val target: String,
    val startParam: String? = null,
)

private val TgUsernameRegex =
    Regex("[A-Za-z][A-Za-z0-9_]{2,31}")
private val TgInviteRegex = Regex("[A-Za-z0-9_-]+")
private val TgReservedPaths = setOf(
    "c", "s", "share", "addstickers", "addemoji", "proxy",
    "socks", "setlanguage", "iv", "bg", "login", "joinchat",
    "a", "k", "z",
)

/** Parses t.me / telegram.me / telegram.dog links (username,
 *  username/message-id, +invite, joinchat/invite, s/username,
 *  ?start= bot parameter), tg://resolve?domain= and
 *  tg://join?invite=, and bare @username. Returns null for
 *  anything that does not resolve to a chat in-app (web links,
 *  email/phone, private t.me/c/... links, sticker/proxy
 *  links), so the caller can hide "Open in Telegram". A
 *  message-id link opens the chat; there is no scroll-to-
 *  message API in TelegramManager. */
private fun parseTelegramLink(raw: String): TgLinkTarget? {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return null
    if (trimmed.startsWith("@")) {
        val name = trimmed.removePrefix("@")
        return if (TgUsernameRegex.matches(name)) {
            TgLinkTarget("https://t.me/$name")
        } else null
    }
    val lower = trimmed.lowercase()
    if (lower.startsWith("tg://")) {
        val uri = runCatching { Uri.parse(trimmed) }
            .getOrNull() ?: return null
        return when (uri.host?.lowercase()) {
            "resolve" -> {
                val domain = uri.getQueryParameter("domain")
                    ?.removePrefix("@") ?: return null
                if (!TgUsernameRegex.matches(domain) ||
                    domain.lowercase() in TgReservedPaths
                ) {
                    null
                } else {
                    TgLinkTarget(
                        "https://t.me/$domain",
                        uri.getQueryParameter("start")
                            ?.takeIf { it.isNotBlank() },
                    )
                }
            }
            "join" -> {
                val invite = uri.getQueryParameter("invite")
                    ?: return null
                if (TgInviteRegex.matches(invite)) {
                    TgLinkTarget("https://t.me/+$invite")
                } else null
            }
            else -> null
        }
    }
    val withScheme = if (lower.contains("://")) {
        trimmed
    } else "https://$trimmed"
    val uri = runCatching { Uri.parse(withScheme) }
        .getOrNull() ?: return null
    val host = uri.host?.lowercase()?.removePrefix("www.")
        ?: return null
    if (host != "t.me" && host != "telegram.me" &&
        host != "telegram.dog"
    ) {
        return null
    }
    val segments = uri.pathSegments.filter { it.isNotBlank() }
    if (segments.isEmpty()) return null
    val first = segments[0]
    val start = uri.getQueryParameter("start")
        ?.takeIf { it.isNotBlank() }
    return when {
        first.startsWith("+") -> {
            val invite = first.drop(1)
            if (TgInviteRegex.matches(invite)) {
                TgLinkTarget("https://t.me/+$invite")
            } else null
        }
        first == "joinchat" && segments.size >= 2 ->
            if (TgInviteRegex.matches(segments[1])) {
                TgLinkTarget("https://t.me/+${segments[1]}")
            } else null
        first == "s" && segments.size >= 2 -> {
            val name = segments[1]
            if (TgUsernameRegex.matches(name) &&
                name.lowercase() !in TgReservedPaths
            ) {
                TgLinkTarget("https://t.me/$name", start)
            } else null
        }
        first.lowercase() in TgReservedPaths -> null
        TgUsernameRegex.matches(first) ->
            TgLinkTarget("https://t.me/$first", start)
        else -> null
    }
}

private fun openExternalUrl(
    context: android.content.Context,
    raw: String,
) {
    val lower = raw.lowercase()
    val url = when {
        lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("tg://") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("tel:") -> raw
        raw.contains("@") && !raw.contains("/") -> "mailto:$raw"
        raw.startsWith("+") -> "tel:$raw"
        else -> "https://$raw"
    }
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)),
        )
    }.onFailure {
        Toast.makeText(
            context, "Cannot open link", Toast.LENGTH_SHORT,
        ).show()
    }
}

private fun openLocalFile(
    context: android.content.Context,
    path: String,
    mime: String,
) {
    runCatching {
        val file = File(path)
        val uri = FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }.onFailure {
        Toast.makeText(
            context, "No app can open this file",
            Toast.LENGTH_SHORT,
        ).show()
    }
}

private fun formatTime(epochSec: Int): String {
    if (epochSec <= 0) return ""
    return SimpleDateFormat("HH:mm", Locale.US)
        .format(Date(epochSec.toLong() * 1000L))
}

private fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "%d:%02d".format(m, s)
}

// ── Contacts / Settings (own profile, privacy, sessions,
//    blocked) ────────────────────────────────────────────────────
// One back level above the dialogs list (root BackHandler in
// TelegramScreen). Geist/SnowUI surfaces only: RelayCard,
// PillShape, SectionLabel, MenuRow.

private fun formatDateTime(epochSec: Long): String =
    if (epochSec <= 0) "" else SimpleDateFormat(
        "dd.MM.yyyy HH:mm", Locale.getDefault(),
    ).format(Date(epochSec * 1000))

/** Native date+time pickers -> epoch seconds. */
private fun pickDateTime(
    context: android.content.Context,
    onPick: (Long) -> Unit,
) {
    val cal = Calendar.getInstance()
    cal.add(Calendar.HOUR_OF_DAY, 1)
    android.app.DatePickerDialog(
        context,
        { _, year, month, day ->
            android.app.TimePickerDialog(
                context,
                { _, hour, minute ->
                    val picked = Calendar.getInstance().apply {
                        set(year, month, day, hour, minute, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    onPick(picked.timeInMillis / 1000)
                },
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE),
                true,
            ).show()
        },
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH),
        cal.get(Calendar.DAY_OF_MONTH),
    ).show()
}

@Composable
private fun TgContactsPage(
    onBack: () -> Unit,
    onOpenChat: (com.gnet.app.telegram.TgContact) -> Unit,
) {
    val contacts by TelegramManager.contacts.collectAsState()
    val loading by TelegramManager.contactsLoading.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember {
        mutableStateOf<com.gnet.app.telegram.TgContact?>(null)
    }
    var deleting by remember {
        mutableStateOf<com.gnet.app.telegram.TgContact?>(null)
    }
    LaunchedEffect(Unit) { TelegramManager.loadContacts() }
    // Local filter is instant; server search (debounced) also
    // finds people not in the loaded contact list.
    LaunchedEffect(query) {
        if (query.isBlank()) return@LaunchedEffect
        delay(500)
        TelegramManager.searchContacts(query.trim())
    }
    val visible = remember(contacts, query) {
        val q = query.trim()
        if (q.isBlank()) contacts else contacts.filter {
            it.name.contains(q, ignoreCase = true) ||
                it.username.contains(q, ignoreCase = true) ||
                it.phone.contains(q)
        }
    }
    if (showAdd) {
        var phone by remember { mutableStateOf("") }
        var first by remember { mutableStateOf("") }
        var last by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Add contact") },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        phone, { phone = it },
                        label = { Text("Phone number") },
                        placeholder = { Text("+98...") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Phone,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        first, { first = it },
                        label = { Text("First name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        last, { last = it },
                        label = { Text("Last name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAdd = false
                        TelegramManager.addContact(
                            phone, first, last,
                        )
                    },
                    enabled = phone.isNotBlank() &&
                        first.isNotBlank(),
                    shape = PillShape,
                ) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    editing?.let { contact ->
        var first by remember(contact.id) {
            mutableStateOf(contact.firstName)
        }
        var last by remember(contact.id) {
            mutableStateOf(contact.lastName)
        }
        var phone by remember(contact.id) {
            mutableStateOf(contact.phone)
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit contact") },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        first, { first = it },
                        label = { Text("First name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        last, { last = it },
                        label = { Text("Last name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        phone, { phone = it },
                        label = { Text("Phone number") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Phone,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        editing = null
                        TelegramManager.editContact(
                            contact, first, last, phone,
                        )
                    },
                    enabled = first.isNotBlank(),
                    shape = PillShape,
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) {
                    Text("Cancel")
                }
            },
        )
    }
    deleting?.let { contact ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete contact?") },
            text = {
                Text(
                    "Remove ${contact.name} from your " +
                        "Telegram contacts? The chat stays.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    TelegramManager.deleteContact(contact)
                }) {
                    Text(
                        "Delete",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text("Cancel")
                }
            },
        )
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    "Back to chats",
                )
            }
            Text(
                "Contacts",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
            IconButton(onClick = { showAdd = true }) {
                Icon(Icons.Outlined.PersonAdd, "Add contact")
            }
            IconButton(
                onClick = { TelegramManager.loadContacts() },
            ) {
                Icon(Icons.Outlined.Refresh, "Refresh contacts")
            }
        }
        OutlinedTextField(
            query, { query = it },
            placeholder = { Text("Search contacts") },
            singleLine = true,
            leadingIcon = {
                Icon(Icons.Outlined.Search, null)
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = {
                        query = ""
                        TelegramManager.loadContacts()
                    }) {
                        Icon(Icons.Outlined.Close, "Clear search")
                    }
                }
            } else null,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            items(
                visible,
                key = { it.id },
                contentType = { "contact" },
            ) { contact ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { onOpenChat(contact) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(12.dp),
                ) {
                    ChatAvatar(
                        contact.name, contact.kind, size = 48.dp,
                        online = contact.online,
                        showTypeDot = true,
                    )
                    Column(Modifier.weight(1f)) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                contact.name.ifBlank { "Contact" },
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (contact.verified) {
                                Icon(
                                    Icons.Outlined.Verified, null,
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme
                                        .colorScheme.primary,
                                )
                            }
                        }
                        val sub = listOf(
                            if (contact.online) "online" else "",
                            if (contact.username.isNotBlank()) {
                                "@" + contact.username
                            } else "",
                            contact.phone,
                            if (contact.mutual) "mutual" else "",
                        ).filter { it.isNotBlank() }
                            .joinToString(" · ")
                        if (sub.isNotBlank()) {
                            Text(
                                sub,
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(
                        onClick = { editing = contact },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Edit, "Edit contact",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { deleting = contact },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.PersonRemove,
                            "Delete contact",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                HorizontalDivider(
                    Modifier.padding(start = 60.dp),
                    color = MaterialTheme.colorScheme
                        .outlineVariant.copy(alpha = 0.5f),
                )
            }
            if (visible.isEmpty() && !loading) {
                item(key = "empty", contentType = "empty") {
                    Text(
                        if (query.isBlank()) {
                            "No contacts yet. Add one by phone " +
                                "number."
                        } else "No contacts match \"$query\".",
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PrivacyRow(
    label: String,
    value: String,
    onPick: (String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    val labels = mapOf(
        "everyone" to "Everyone",
        "contacts" to "My contacts",
        "nobody" to "Nobody",
        "custom" to "Custom",
        "unknown" to "Unknown",
    )
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Box {
            OutlinedButton(
                onClick = { menu = true },
                shape = PillShape,
            ) {
                Text(labels[value] ?: value, maxLines = 1)
                Icon(
                    Icons.Outlined.KeyboardArrowDown, null,
                    modifier = Modifier.size(16.dp),
                )
            }
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
            ) {
                listOf("everyone", "contacts", "nobody")
                    .forEach { option ->
                        DropdownMenuItem(
                            text = { Text(labels[option]!!) },
                            leadingIcon = {
                                if (option == value) {
                                    SelectedMark()
                                } else Spacer(Modifier.size(18.dp))
                            },
                            onClick = {
                                menu = false
                                // Confirm before changing
                                // privacy (it replaces the whole
                                // rule list server-side).
                                if (option != value) {
                                    pending = option
                                }
                            },
                        )
                    }
            }
        }
    }
    pending?.let { option ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Change privacy?") },
            text = {
                Text(
                    "$label: ${labels[value] ?: value} -> " +
                        "${labels[option] ?: option}. " +
                        "This replaces the current rule, " +
                        "including any per-user exceptions " +
                        "set in other Telegram apps.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    onPick(option)
                }) { Text("Change") }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

/** Dropdown section header (privacy/sessions/blocked). */
@Composable
private fun TgDropdownSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Icon(
            if (expanded) {
                Icons.Outlined.KeyboardArrowUp
            } else Icons.Outlined.KeyboardArrowDown,
            if (expanded) "Collapse $title" else "Expand $title",
        )
    }
}

@Composable
private fun TgSettingsPage(onBack: () -> Unit) {
    val own by TelegramManager.ownProfile.collectAsState()
    val privacy by TelegramManager.privacy.collectAsState()
    val sessions by TelegramManager.sessions.collectAsState()
    val blocked by TelegramManager.blocked.collectAsState()
    val busy by TelegramManager.tgBusy.collectAsState()
    var confirmTerminateOthers by remember { mutableStateOf(false) }
    var confirmTerminate by remember {
        mutableStateOf<com.gnet.app.telegram.TgSessionInfo?>(null)
    }
    var photoPublic by remember { mutableStateOf(false) }
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            TelegramManager.setProfilePhoto(uri, photoPublic)
        }
    }
    // Privacy / sessions / blocked live under dropdown
    // sections and load lazily on first expand (was: three
    // relay RPCs + three expanded cards on every open).
    var expandedSection by remember {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(Unit) {
        TelegramManager.loadOwnProfile()
    }
    LaunchedEffect(expandedSection) {
        when (expandedSection) {
            "privacy" -> TelegramManager.loadPrivacy()
            "sessions" -> TelegramManager.loadSessions()
            "blocked" -> TelegramManager.loadBlocked()
        }
    }
    if (confirmTerminateOthers) {
        AlertDialog(
            onDismissRequest = {
                confirmTerminateOthers = false
            },
            title = { Text("Terminate other sessions?") },
            text = {
                Text(
                    "Every other logged-in device will be " +
                        "signed out. This device stays logged in.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmTerminateOthers = false
                    TelegramManager.terminateOtherSessions()
                }) {
                    Text(
                        "Terminate",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmTerminateOthers = false },
                ) { Text("Cancel") }
            },
        )
    }
    confirmTerminate?.let { session ->
        AlertDialog(
            onDismissRequest = { confirmTerminate = null },
            title = { Text("Terminate session?") },
            text = {
                Text(
                    "Sign out " +
                        listOf(
                            session.device, session.appName,
                            session.country,
                        ).filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { "this session" } +
                        "? That device will need to log in " +
                        "again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmTerminate = null
                    TelegramManager.terminateSession(session)
                }) {
                    Text(
                        "Terminate",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmTerminate = null },
                ) { Text("Cancel") }
            },
        )
    }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    "Back to chats",
                )
            }
            Text(
                "Telegram settings",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
        SectionLabel("My profile")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val current = own
                if (current == null) {
                    Text(
                        "Loading profile...",
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                } else {
                    var first by remember(current.id) {
                        mutableStateOf(current.firstName)
                    }
                    var last by remember(current.id) {
                        mutableStateOf(current.lastName)
                    }
                    var bio by remember(current.id) {
                        mutableStateOf(current.bio)
                    }
                    var username by remember(current.id) {
                        mutableStateOf(current.username)
                    }
                    // Refresh fields when the server copy lands
                    // and the user has not diverged from it is
                    // unknowable; only seed once per account.
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        ChatAvatar(
                            current.name.ifBlank { "Me" }, "user",
                            size = 56.dp,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                current.name.ifBlank { "Me" },
                                style = MaterialTheme.typography
                                    .titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOf(
                                    if (current.username
                                            .isNotBlank()
                                    ) {
                                        "@" + current.username
                                    } else "",
                                    current.phone,
                                ).filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    OutlinedTextField(
                        first, { first = it },
                        label = { Text("First name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        last, { last = it },
                        label = { Text("Last name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        bio, { bio = it },
                        label = { Text("Bio") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        username, { username = it },
                        label = { Text("Username") },
                        placeholder = { Text("username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            TelegramManager.updateOwnProfile(
                                first, last, bio, username,
                            )
                        },
                        enabled = first.isNotBlank() && !busy,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                            .height(48.dp),
                    ) { Text("Save profile") }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme
                            .outlineVariant.copy(alpha = 0.5f),
                    )
                    Text(
                        "Profile photo" + if (current.hasPhoto) {
                            " · set"
                        } else " · none",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                photoPublic = false
                                photoPicker.launch(
                                    arrayOf("image/*"),
                                )
                            },
                            shape = PillShape,
                            modifier = Modifier.weight(1f),
                        ) { Text("Set photo") }
                        OutlinedButton(
                            onClick = {
                                TelegramManager
                                    .deleteProfilePhoto(false)
                            },
                            enabled = current.hasPhoto && !busy,
                            shape = PillShape,
                            modifier = Modifier.weight(1f),
                        ) { Text("Delete photo") }
                    }
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Public photo" +
                                    if (current.hasPublicPhoto) {
                                        " · set"
                                    } else " · none",
                                style = MaterialTheme.typography
                                    .bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "Shown to people who cannot see " +
                                    "your main photo.",
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        InfoButton(
                            "Public photo",
                            "Telegram's fallback photo: when " +
                                "your profile-photo privacy " +
                                "hides the main photo from " +
                                "someone, they see this one " +
                                "instead of initials.",
                        )
                    }
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                photoPublic = true
                                photoPicker.launch(
                                    arrayOf("image/*"),
                                )
                            },
                            shape = PillShape,
                            modifier = Modifier.weight(1f),
                        ) { Text("Set public photo") }
                        OutlinedButton(
                            onClick = {
                                TelegramManager
                                    .deleteProfilePhoto(true)
                            },
                            enabled = current.hasPublicPhoto &&
                                !busy,
                            shape = PillShape,
                            modifier = Modifier.weight(1f),
                        ) { Text("Delete public") }
                    }
                }
            }
        }
        TgDropdownSection(
            "Privacy", expandedSection == "privacy",
        ) {
            expandedSection =
                if (expandedSection == "privacy") null else "privacy"
        }
        if (expandedSection == "privacy") RelayCard {
            Column(
                Modifier.padding(
                    horizontal = 18.dp, vertical = 8.dp,
                ),
            ) {
                PrivacyRow(
                    "Last seen & online",
                    privacy["last_seen"] ?: "unknown",
                ) { TelegramManager.setPrivacy("last_seen", it) }
                PrivacyRow(
                    "Profile photo",
                    privacy["photo"] ?: "unknown",
                ) { TelegramManager.setPrivacy("photo", it) }
                PrivacyRow(
                    "Calls",
                    privacy["calls"] ?: "unknown",
                ) { TelegramManager.setPrivacy("calls", it) }
                PrivacyRow(
                    "Forwarded messages",
                    privacy["forwards"] ?: "unknown",
                ) { TelegramManager.setPrivacy("forwards", it) }
                Text(
                    "Picking a value replaces per-user " +
                        "exceptions set in other clients.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
        }
        TgDropdownSection(
            "Active sessions", expandedSection == "sessions",
        ) {
            expandedSection =
                if (expandedSection == "sessions") null else "sessions"
        }
        if (expandedSection == "sessions") RelayCard {
            Column(
                Modifier.padding(
                    horizontal = 18.dp, vertical = 8.dp,
                ),
            ) {
                if (sessions.isEmpty()) {
                    Text(
                        "Loading sessions...",
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                sessions.forEach { session ->
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(10.dp),
                    ) {
                        IconCircle(
                            Icons.Outlined.Smartphone,
                            "Session", size = 40.dp,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                listOf(
                                    session.device,
                                    session.appName,
                                ).filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                    .ifBlank { "Session" } +
                                    if (session.current) {
                                        " · this device"
                                    } else "",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOf(
                                    session.platform,
                                    session.system,
                                    session.appVersion,
                                    listOf(
                                        session.country,
                                        session.region,
                                    ).filter { it.isNotBlank() }
                                        .joinToString(", "),
                                    session.ip,
                                    if (session.active > 0) {
                                        "active " + formatDateTime(
                                            session.active,
                                        )
                                    } else "",
                                ).filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!session.current) {
                            OutlinedButton(
                                onClick = {
                                    confirmTerminate = session
                                },
                                shape = PillShape,
                            ) { Text("Terminate") }
                        }
                    }
                }
                if (sessions.any { !it.current }) {
                    OutlinedButton(
                        onClick = {
                            confirmTerminateOthers = true
                        },
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                            .padding(vertical = 8.dp),
                    ) { Text("Terminate all other sessions") }
                }
            }
        }
        TgDropdownSection(
            "Blocked users", expandedSection == "blocked",
        ) {
            expandedSection =
                if (expandedSection == "blocked") null else "blocked"
        }
        if (expandedSection == "blocked") RelayCard {
            Column(
                Modifier.padding(
                    horizontal = 18.dp, vertical = 8.dp,
                ),
            ) {
                if (blocked.isEmpty()) {
                    Text(
                        "No blocked users.",
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                blocked.forEach { user ->
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(10.dp),
                    ) {
                        ChatAvatar(
                            user.name.ifBlank { "?" }, user.kind,
                            size = 40.dp,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                user.name.ifBlank { "User" },
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (user.username.isNotBlank()) {
                                Text(
                                    "@" + user.username,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                TelegramManager.setBlocked(
                                    user.id, false,
                                )
                            },
                            shape = PillShape,
                        ) { Text("Unblock") }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
