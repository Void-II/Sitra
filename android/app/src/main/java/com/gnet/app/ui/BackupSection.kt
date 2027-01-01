package com.gnet.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.gnet.app.data.BackupManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BackupFieldShape = RoundedCornerShape(14.dp)

/**
 * Settings -> Backup: full password-encrypted export/import
 * (`.sitra-backup`, see BackupManager for inclusions/exclusions).
 *
 * Integration: drop `BackupSection()` into SettingsScreen's column
 * (e.g. after the Config section). [onRestored] fires after a
 * successful import so the host can prompt for / perform an app
 * restart — restored stores keep in-memory copies, so a restart is
 * required for everything to take effect.
 */
@Composable
fun BackupSection(
    modifier: Modifier = Modifier,
    onRestored: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }

    // Export: password dialog first, then the SAF create picker, so
    // a cancelled picker never leaves a half-written file and the
    // password is only held until the write finishes.
    var showExportPassword by remember { mutableStateOf(false) }
    var pendingExportPassword by remember { mutableStateOf<CharArray?>(null) }

    // Import: SAF open picker, then password, then inspect +
    // confirm-replace, then the actual restore.
    var importUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImport by remember {
        mutableStateOf<Pair<Uri, CharArray>?>(null)
    }
    var confirmInfo by remember {
        mutableStateOf<BackupManager.BackupInfo?>(null)
    }

    fun wipe(chars: CharArray?) {
        chars?.fill('\u0000')
    }

    fun fail(e: Throwable) {
        busy = false
        messageIsError = true
        message = (e as? BackupManager.BackupException)?.message
            ?: "Backup failed: ${e.message ?: e.javaClass.simpleName}"
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BackupManager.MIME_TYPE),
    ) { uri: Uri? ->
        val password = pendingExportPassword
        pendingExportPassword = null
        if (uri == null || password == null) {
            wipe(password)
            return@rememberLauncherForActivityResult
        }
        busy = true
        message = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    BackupManager.exportBackup(context, uri, password)
                }
                busy = false
                messageIsError = false
                message = "Backup saved (${result.fileBytes / 1024} KB). " +
                    "It contains your tokens, sessions and keys — " +
                    "keep the file and password safe." +
                    result.warnings.joinToString("") { "\n$it" }
            } catch (e: Exception) {
                fail(e)
            } finally {
                wipe(password)
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) importUri = uri
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Backup", Modifier.weight(1f))
            InfoButton(
                "Backup",
                "One password-encrypted file with everything: " +
                    "settings and deployments, outbounds, " +
                    "Cloudflare/GitHub/Groq tokens, Telegram " +
                    "sessions, Email accounts, AI history, browser " +
                    "bookmarks/history, downloader pipeline and " +
                    "the CA. Caches and download payloads are not " +
                    "included. Import replaces the current data " +
                    "and needs an app restart afterwards.",
            )
        }
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Full backup",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (busy) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
                Text(
                    "Encrypted with your password. Includes tokens, " +
                        "sessions and the CA key — anyone with the " +
                        "file and password owns the accounts in it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showExportPassword = true },
                        shape = PillShape,
                        enabled = !busy,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Upload, null,
                            Modifier.size(18.dp),
                        )
                        Text(
                            "  Export",
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            // .sitra-backup has no registered MIME
                            // type; accept anything and let the
                            // format check reject foreign files.
                            importLauncher.launch(arrayOf("*/*"))
                        },
                        shape = PillShape,
                        enabled = !busy,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Download, null,
                            Modifier.size(18.dp),
                        )
                        Text(
                            "  Import",
                            maxLines = 1,
                        )
                    }
                }
                message?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (messageIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }

    if (showExportPassword) {
        BackupPasswordDialog(
            title = "Export backup",
            confirmLabel = "Choose file",
            requireConfirm = true,
            onDismiss = { showExportPassword = false },
            onConfirm = { password ->
                showExportPassword = false
                pendingExportPassword = password
                exportLauncher.launch(BackupManager.suggestedFileName())
            },
        )
    }

    importUri?.let { uri ->
        BackupPasswordDialog(
            title = "Import backup",
            confirmLabel = "Check backup",
            requireConfirm = false,
            onDismiss = { importUri = null },
            onConfirm = { password ->
                importUri = null
                busy = true
                message = null
                scope.launch {
                    try {
                        val info = withContext(Dispatchers.IO) {
                            BackupManager.inspectBackup(
                                context, uri, password,
                            )
                        }
                        busy = false
                        pendingImport = uri to password
                        confirmInfo = info
                    } catch (e: Exception) {
                        wipe(password)
                        fail(e)
                    }
                }
            },
        )
    }

    confirmInfo?.let { info ->
        AlertDialog(
            onDismissRequest = {
                wipe(pendingImport?.second)
                pendingImport = null
                confirmInfo = null
            },
            title = { Text("Replace everything?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "This backup" +
                            (if (info.createdAtMs > 0) {
                                " from " + SimpleDateFormat(
                                    "yyyy-MM-dd HH:mm", Locale.US,
                                ).format(Date(info.createdAtMs))
                            } else {
                                ""
                            }) +
                            (if (info.appVersion.isNotBlank()) {
                                " (app ${info.appVersion})"
                            } else {
                                ""
                            }) + " contains:",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        info.summary(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Importing replaces your current settings, " +
                            "accounts, tokens and sessions with the " +
                            "ones in this file. This cannot be " +
                            "undone. Stop the proxy/VPN and " +
                            "utilities first, and restart the app " +
                            "afterwards.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                Button(
                    shape = PillShape,
                    enabled = !busy,
                    onClick = {
                        val pending = pendingImport
                        pendingImport = null
                        confirmInfo = null
                        if (pending == null) return@Button
                        busy = true
                        message = null
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    BackupManager.importBackup(
                                        context,
                                        pending.first,
                                        pending.second,
                                    )
                                }
                                busy = false
                                messageIsError = false
                                message = "Backup restored. Restart " +
                                    "Sitra now so every store picks " +
                                    "up the restored data." +
                                    result.warnings
                                        .joinToString("") { "\n$it" }
                                onRestored()
                            } catch (e: Exception) {
                                fail(e)
                            } finally {
                                wipe(pending.second)
                            }
                        }
                    },
                ) { Text("Replace and import") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        wipe(pendingImport?.second)
                        pendingImport = null
                        confirmInfo = null
                    },
                ) { Text("Cancel") }
            },
        )
    }
}

/** Password entry (optionally twice, for export). Hands the caller
 *  a fresh [CharArray] to wipe after use; the text state is
 *  cleared on confirm/dismiss. */
@Composable
private fun BackupPasswordDialog(
    title: String,
    confirmLabel: String,
    requireConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (CharArray) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val tooShort = password.length < BackupManager.MIN_PASSWORD_LENGTH
    val mismatch = requireConfirm && password != confirmation
    val valid = if (requireConfirm) {
        !tooShort && !mismatch
    } else {
        password.isNotEmpty()
    }

    AlertDialog(
        onDismissRequest = {
            password = ""
            confirmation = ""
            onDismiss()
        },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (requireConfirm) {
                        "Set the password that encrypts this backup. " +
                            "There is no recovery if you lose it."
                    } else {
                        "Enter the password this backup was " +
                            "exported with."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    password,
                    { password = it },
                    label = { Text("Backup password") },
                    singleLine = true,
                    shape = BackupFieldShape,
                    visualTransformation = if (visible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(
                                if (visible) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = if (visible) {
                                    "Hide password"
                                } else {
                                    "Show password"
                                },
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (requireConfirm) {
                    OutlinedTextField(
                        confirmation,
                        { confirmation = it },
                        label = { Text("Repeat password") },
                        singleLine = true,
                        shape = BackupFieldShape,
                        visualTransformation = if (visible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    when {
                        password.isNotEmpty() && tooShort -> Text(
                            "At least " +
                                "${BackupManager.MIN_PASSWORD_LENGTH} " +
                                "characters",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        confirmation.isNotEmpty() && mismatch -> Text(
                            "Passwords do not match",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                shape = PillShape,
                enabled = valid,
                onClick = {
                    val chars = password.toCharArray()
                    password = ""
                    confirmation = ""
                    onConfirm(chars)
                },
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    password = ""
                    confirmation = ""
                    onDismiss()
                },
            ) { Text("Cancel") }
        },
    )
}
