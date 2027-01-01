package com.gnet.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.gnet.app.data.DomainRule
import com.gnet.app.features.AppLockSection
import com.gnet.app.features.PythonPreload
import com.gnet.app.features.UpdateSection
import com.gnet.app.data.FrontingGroup
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.Stats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

// ── Shared bits ──────────────────────────────────────────────────────────

/** Section heading, kept for screens that use the old name. */
@Composable
fun SectionTitle(text: String) {
    SectionLabel(text)
}

@Composable
fun EmptyState(text: String) {
    RelayCard {
        Text(
            text, Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
fun SwitchRow(
    title: String, subtitle: String, checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (subtitle.isNotBlank()) InfoButton(title, subtitle)
        Spacer(Modifier.size(4.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Switch row inside its own rounded card. */
@Composable
private fun SwitchCard(
    title: String, subtitle: String, checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    RelayCard {
        Box(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            SwitchRow(title, subtitle, checked, onCheckedChange)
        }
    }
}

private val FieldShape = RoundedCornerShape(14.dp)

// ── Script ───────────────────────────────────────────────────────────────

@Composable
fun ScriptsScreen(
    vm: GNetViewModel,
    settings: GNetSettings,
    stats: Stats,
    embedded: Boolean = false,
) {
    var newId by remember { mutableStateOf("") }
    var authKey by remember(settings.authKey) { mutableStateOf(settings.authKey) }
    var authVisible by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val scriptTests by vm.scriptTests.collectAsState()
    val scriptTesting by vm.scriptTesting.collectAsState()
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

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
                "Deployments",
                "Manage deployment IDs and their auth keys.",
            )
        }

        // Add deployment card.
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(Icons.Outlined.Code)
                    Text(
                        "Add deployment",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Add deployment",
                        "Saved IDs appear in the VPN account selector. " +
                            "The auth key is the shared secret — same " +
                            "in Code.gs + worker.js. One deployment " +
                            "per Google account; multiple IDs " +
                            "round-robin and multiply your daily quota.",
                    )
                }
                OutlinedTextField(
                    newId, { newId = it },
                    label = { Text(t("Deployment ID")) },
                    placeholder = { Text(t("Paste a deployment ID")) },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    authKey, { authKey = it },
                    label = { Text(t("Auth key")) },
                    placeholder = { Text(t("Enter auth key")) },
                    singleLine = true, shape = FieldShape,
                    visualTransformation = if (authVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { authVisible = !authVisible }) {
                            Icon(
                                if (authVisible) Icons.Outlined.VisibilityOff
                                else Icons.Outlined.Visibility,
                                contentDescription = if (authVisible) {
                                    "Hide auth key"
                                } else {
                                    "Show auth key"
                                },
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    Button(
                        shape = PillShape,
                        onClick = {
                            vm.update {
                                it.copy(
                                    scriptIds = if (newId.isBlank()) {
                                        it.scriptIds
                                    } else {
                                        it.scriptIds + newId.trim()
                                    },
                                    authKey = if (authKey.isBlank()) {
                                        it.authKey
                                    } else {
                                        authKey.trim()
                                    },
                                )
                            }
                            newId = ""
                        },
                    ) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(t("Add"), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        SectionLabel(t("Saved deployments"))
        if (settings.scriptIds.isEmpty()) {
            EmptyState("No deployment IDs yet")
        }
        settings.scriptIds.forEachIndexed { index, id ->
            val status = stats.scripts.firstOrNull { it.id == id }
            AnimatedAppear(delayMillis = (index * 40).coerceAtMost(240)) {
            RelayCard(containerColor = MaterialTheme.colorScheme.surface) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(Icons.Outlined.VpnKey)
                    Column(Modifier.weight(1f)) {
                        Text(
                            settings.scriptLabel(id, index),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (id.length > 22) {
                                id.take(12) + "…" + id.takeLast(8)
                            } else id,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        when {
                            status?.blacklisted == true ->
                                SmallChip("Cooling down")
                            status != null -> Text(
                                "${status.requests} requests · " +
                                    "${status.errors} errors",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                            else -> Unit
                        }
                        if (id in scriptTesting) {
                            CircularProgressIndicator(
                                Modifier.size(16.dp)
                                    .padding(top = 4.dp),
                            )
                        }
                    }
                    var menu by remember(id) { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Outlined.MoreVert, "Deployment options")
                        }
                        DropdownMenu(
                            expanded = menu,
                            onDismissRequest = { menu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(t("Test")) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.PlayArrow, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    vm.testScript(id)
                                    menu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(t("Copy deployment ID")) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.ContentCopy, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    clipboard.setText(AnnotatedString(id))
                                    menu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(t("Rename")) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Edit, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    renamingId = id
                                    renameText = settings.scriptLabels[id] ?: ""
                                    menu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(t("Delete")) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Delete, null,
                                        Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    vm.update {
                                        it.copy(
                                            scriptIds = it.scriptIds - id,
                                            scriptLabels =
                                                it.scriptLabels - id,
                                        )
                                    }
                                    menu = false
                                },
                            )
                        }
                    }
                    scriptTests[id]?.let { result ->
                        LatencyChip(
                            result.ok, result.latencyMs,
                            greenMaxMs = 2000, amberMaxMs = 4000,
                        )
                    }
                }
            }
            }
        }

        if (!embedded) {
            SectionLabel(t("Daily quota"))
            QuotaCard(settings)
        }

        Spacer(Modifier.height(16.dp))
    }

    renamingId?.let { id ->
        AlertDialog(
            onDismissRequest = { renamingId = null },
            title = { Text(t("Rename account")) },
            text = {
                OutlinedTextField(
                    renameText, { renameText = it },
                    label = { Text(t("Name (blank = Account NN)")) },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    shape = PillShape,
                    onClick = {
                        vm.update {
                            it.copy(
                                scriptLabels = if (renameText.isBlank()) {
                                    it.scriptLabels - id
                                } else {
                                    it.scriptLabels +
                                        (id to renameText.trim())
                                },
                            )
                        }
                        renamingId = null
                    },
                ) { Text(t("Save")) }
            },
            dismissButton = {
                TextButton(onClick = { renamingId = null }) {
                    Text(t("Cancel"))
                }
            },
        )
    }
}

// ── Settings ─────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: GNetViewModel, settings: GNetSettings) {
    val context = LocalContext.current
    val relaySelfTest by vm.relaySelfTest.collectAsState()
    val relaySelfTesting by vm.relaySelfTesting.collectAsState()
    val clipboard = LocalClipboardManager.current

    var upstream by remember(settings.upstreamSocks) {
        mutableStateOf(settings.upstreamSocks)
    }
    var showImport by remember { mutableStateOf(false) }
    var showSniEditor by remember { mutableStateOf(false) }
    var showPassthrough by remember { mutableStateOf(false) }
    var showDomainRule by remember { mutableStateOf(false) }
    // -1 = new group, >=0 = index into frontingGroups, null = closed.
    var editingFronting by remember { mutableStateOf<Int?>(null) }
    val frontingTests by vm.frontingTests.collectAsState()
    val frontingTesting by vm.frontingTesting.collectAsState()
    val frontingMessage by vm.frontingMessage.collectAsState()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(vm.exportConfig().toByteArray())
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // No in-page header: the top bar already shows
        // "Sitra ● Settings".
        // Language: English / Persian (RTL). Applies instantly:
        // MainActivity re-provides direction + strings + font.
        SectionLabel(t("Language"))
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("en" to "English", "fa" to "Persian")
                        .forEachIndexed { index, (code, label) ->
                            SegmentedButton(
                                selected = settings.language == code,
                                onClick = {
                                    vm.update {
                                        it.copy(language = code)
                                    }
                                },
                                shape = SegmentedButtonDefaults
                                    .itemShape(index, 2),
                                icon = {
                                    if (settings.language == code) {
                                        Icon(
                                            Icons.Outlined.Check,
                                            null,
                                            Modifier.size(16.dp),
                                        )
                                    }
                                },
                            ) { Text(t(label), maxLines = 1) }
                        }
                }
            }
        }
        // Appearance: theme (incl. AMOLED), dynamic color, accent.
        SectionLabel(t("Appearance"))
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Theme",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Appearance",
                        "AMOLED is dark with pure-black surfaces. " +
                            "Dynamic color takes precedence over the " +
                            "accent color; with dynamic color off, " +
                            "the accent applies, and Mono is the " +
                            "default black-and-white scheme.",
                    )
                }
                val themeLabels = listOf(
                    "System", "Light", "Dark", "AMOLED",
                )
                val themeSelected = listOf(
                    settings.darkMode == null,
                    settings.darkMode == false,
                    settings.darkMode == true && !settings.amoled,
                    settings.darkMode == true && settings.amoled,
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    themeLabels.forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = themeSelected[index],
                            onClick = {
                                vm.update { s ->
                                    when (index) {
                                        0 -> s.copy(darkMode = null)
                                        1 -> s.copy(darkMode = false)
                                        2 -> s.copy(
                                            darkMode = true,
                                            amoled = false,
                                        )
                                        else -> s.copy(
                                            darkMode = true,
                                            amoled = true,
                                        )
                                    }
                                }
                            },
                            shape = SegmentedButtonDefaults
                                .itemShape(index, themeLabels.size),
                            icon = {
                                if (themeSelected[index]) {
                                    Icon(
                                        Icons.Outlined.Check, null,
                                        Modifier.size(16.dp),
                                    )
                                }
                            },
                        ) { Text(label, maxLines = 1) }
                    }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("Dynamic color (Material You)"),
                    "Use colors from your wallpaper (Android 12+). " +
                        "Takes precedence over the accent color " +
                        "below.",
                    settings.dynamicColor,
                ) { v -> vm.update { it.copy(dynamicColor = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Accent",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Accent",
                        "Applies when dynamic color is off. Mono " +
                            "is the default black-and-white scheme. " +
                            "Custom accepts a hex color such as " +
                            "#0060D1.",
                    )
                }
                AccentPresets.chunked(4).forEach { rowPresets ->
                    Row(Modifier.fillMaxWidth()) {
                        rowPresets.forEach { preset ->
                            val selected = preset.hex.equals(
                                settings.accentSeed, ignoreCase = true,
                            )
                            Column(
                                Modifier.weight(1f)
                                    .clickable {
                                        vm.update {
                                            it.copy(
                                                accentSeed = preset.hex,
                                            )
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                horizontalAlignment =
                                    Alignment.CenterHorizontally,
                                verticalArrangement =
                                    Arrangement.spacedBy(4.dp),
                            ) {
                                androidx.compose.material3.Surface(
                                    shape = androidx.compose.foundation
                                        .shape.CircleShape,
                                    color = parseAccentSeed(preset.hex)
                                        ?: MaterialTheme.colorScheme
                                            .onSurface,
                                    border = androidx.compose.foundation
                                        .BorderStroke(
                                            if (selected) 2.dp else 1.dp,
                                            if (selected) {
                                                MaterialTheme.colorScheme
                                                    .primary
                                            } else {
                                                MaterialTheme.colorScheme
                                                    .outlineVariant
                                            },
                                        ),
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(
                                        Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (selected) {
                                            Icon(
                                                Icons.Outlined.Check,
                                                "Selected",
                                                Modifier.size(18.dp),
                                                tint = if (
                                                    preset.hex.isEmpty()
                                                ) {
                                                    MaterialTheme.colorScheme
                                                        .surface
                                                } else {
                                                    androidx.compose.ui
                                                        .graphics.Color.White
                                                },
                                            )
                                        }
                                    }
                                }
                                Text(
                                    preset.name,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    fontWeight = if (selected) {
                                        FontWeight.SemiBold
                                    } else {
                                        FontWeight.Normal
                                    },
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                    },
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                var customAccent by remember(settings.accentSeed) {
                    mutableStateOf(
                        if (AccentPresets.any {
                                it.hex.equals(
                                    settings.accentSeed,
                                    ignoreCase = true,
                                )
                            }
                        ) {
                            ""
                        } else {
                            settings.accentSeed
                        },
                    )
                }
                val customColor = parseAccentSeed(customAccent)
                val customValid = customAccent.isNotBlank() &&
                    customColor != null
                val customDigits = customAccent.trim().removePrefix("#")
                val normalizedCustom = if (!customValid) {
                    ""
                } else {
                    "#" + when (customDigits.length) {
                        3 -> customDigits.map { "$it$it" }
                            .joinToString("")
                        8 -> customDigits.substring(2)
                        else -> customDigits
                    }.uppercase()
                }
                val customApplied = customValid &&
                    normalizedCustom.equals(
                        settings.accentSeed, ignoreCase = true,
                    )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    androidx.compose.material3.Surface(
                        shape = androidx.compose.foundation.shape.CircleShape,
                        color = customColor
                            ?: MaterialTheme.colorScheme.surfaceVariant,
                        border = androidx.compose.foundation.BorderStroke(
                            if (customApplied) 2.dp else 1.dp,
                            if (customApplied) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
                        modifier = Modifier.size(28.dp),
                    ) {
                        Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (customApplied) {
                                Icon(
                                    Icons.Outlined.Check, "Selected",
                                    Modifier.size(14.dp),
                                    tint = androidx.compose.ui.graphics
                                        .Color.White,
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        customAccent,
                        { input ->
                            val digits = input.filter { c ->
                                c in '0'..'9' || c in 'a'..'f' ||
                                    c in 'A'..'F'
                            }
                            customAccent = if (
                                input.trimStart().startsWith("#")
                            ) {
                                "#" + digits.take(8)
                            } else {
                                digits.take(8)
                            }
                        },
                        label = { Text(t("Custom hex")) },
                        placeholder = { Text("#RRGGBB") },
                        singleLine = true, shape = FieldShape,
                        isError = customAccent.isNotBlank() && !customValid,
                        supportingText = if (
                            customAccent.isNotBlank() && !customValid
                        ) {
                            {
                                Text(
                                    "Enter a hex color like #0060D1",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        shape = PillShape,
                        enabled = customValid && !customApplied,
                        onClick = {
                            vm.update {
                                it.copy(accentSeed = normalizedCustom)
                            }
                        },
                    ) { Text(t("Apply"), fontWeight = FontWeight.SemiBold) }
                }
            }
        }

        // App lock (PIN/biometric/per-utility) and updates.
        AppLockSection(vm, settings)
        UpdateSection(settings)

        // Connection.
        SectionLabel(t("Connection"))
        // Connection mode.
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Mode",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Connection mode",
                        "VPN mode routes device traffic through the " +
                            "tunnel. Proxy mode uses the local ports " +
                            "below. If DNS is slow, set Android " +
                            "Private DNS to Automatic/Off — Sitra " +
                            "handles DNS in VPN mode.",
                    )
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !settings.vpnMode,
                        onClick = { vm.update { it.copy(vpnMode = false) } },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        icon = {
                            if (!settings.vpnMode) {
                                Icon(
                                    Icons.Outlined.Check, null,
                                    Modifier.size(16.dp),
                                )
                            }
                        },
                    ) { Text(t("Proxy")) }
                    SegmentedButton(
                        selected = settings.vpnMode,
                        onClick = { vm.update { it.copy(vpnMode = true) } },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        icon = {
                            if (settings.vpnMode) {
                                Icon(
                                    Icons.Outlined.Check, null,
                                    Modifier.size(16.dp),
                                )
                            }
                        },
                    ) { Text("VPN") }
                }
            }
        }

        SwitchCard(
            "Auto-connect on app start",
            "Start the VPN/proxy as soon as Sitra opens.",
            settings.autoConnect,
        ) { v -> vm.update { it.copy(autoConnect = v) } }
        SwitchCard(
            "Preload Python",
            "Warm up the embedded Python/Telethon once, idle " +
                "after launch, so Telegram opens faster. Uses " +
                "some memory even if Telegram is never opened. " +
                "Turning it off applies on next app start.",
            settings.pythonPreload,
        ) { v ->
            vm.update { it.copy(pythonPreload = v) }
            if (v) PythonPreload.schedule(context, immediate = true)
        }
        // Local proxy ports.
        SectionLabel(t("Local proxy ports"))
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                var httpPort by remember(settings.httpPort) {
                    mutableStateOf(settings.httpPort.toString())
                }
                var socksPort by remember(settings.socksPort) {
                    mutableStateOf(settings.socksPort.toString())
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        httpPort, { httpPort = it.filter(Char::isDigit) },
                        label = { Text("HTTP") }, singleLine = true,
                        shape = FieldShape,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        socksPort, { socksPort = it.filter(Char::isDigit) },
                        label = { Text("SOCKS5") }, singleLine = true,
                        shape = FieldShape,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Local proxy ports",
                        "HTTP and SOCKS5 local proxy ports. Changes " +
                            "apply on next connect.",
                    )
                    Button(
                        shape = PillShape,
                        onClick = {
                            vm.update {
                                it.copy(
                                    httpPort = httpPort.toIntOrNull() ?: it.httpPort,
                                    socksPort = socksPort.toIntOrNull()
                                        ?: it.socksPort,
                                )
                            }
                        },
                    ) { Text(t("Save"), fontWeight = FontWeight.SemiBold) }
                }
            }
        }

        // Hotspot sharing.
        SectionLabel(t("Sharing"))
        // Network-interface enumeration can block; keep it off the
        // main thread (it ran inline during Settings composition).
        val lanIp by produceState<String?>(initialValue = null) {
            value = withContext(Dispatchers.IO) { localLanIp() }
        }
        SwitchCard(
            "Hotspot sharing",
            "Listen on 0.0.0.0 so hotspot/LAN devices can use the " +
                "proxy. On the other device set HTTP proxy " +
                "${lanIp ?: "<this phone IP>"}:${settings.httpPort} " +
                "or SOCKS5 ${lanIp ?: "<this phone IP>"}:" +
                "${settings.socksPort}. Restart Sitra after toggling.",
            settings.listenAll,
        ) { v -> vm.update { it.copy(listenAll = v) } }

        // Upstream SOCKS5.
        SectionLabel(t("Upstream SOCKS5 (raw TCP)"))
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        upstream, { upstream = it },
                        label = {
                            Text("host:port — e.g. local Xray 127.0.0.1:10808")
                        },
                        singleLine = true, shape = FieldShape,
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Upstream SOCKS5",
                        "Telegram / non-HTTP traffic chains here. " +
                            "Empty = direct.",
                    )
                }
                OutlinedButton(
                    onClick = { vm.update { it.copy(upstreamSocks = upstream.trim()) } },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(t("Save upstream")) }
            }
        }

        // Relay options.
        SectionLabel(t("Relay options"))
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SwitchRow(
                    t("Parallel relay"),
                    "Fan each request out to all scripts, first " +
                        "answer wins (uses more quota).",
                    settings.parallelRelay,
                ) { v -> vm.update { it.copy(parallelRelay = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("Fallback to Apps Script direct"),
                    "If the Worker outbound fails or times out, " +
                        "retry GET/HEAD once with Apps Script " +
                        "fetching directly (no Worker).",
                    settings.relayFallbackScriptDirect,
                ) { v -> vm.update { it.copy(relayFallbackScriptDirect = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                var webTimeoutText by remember(settings.webTimeoutSec) {
                    mutableStateOf(settings.webTimeoutSec.toString())
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        webTimeoutText,
                        {
                            webTimeoutText = it.filter(Char::isDigit)
                                .take(3)
                        },
                        label = {
                            Text(t("Web request timeout (seconds)"))
                        },
                        singleLine = true, shape = FieldShape,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Web request timeout",
                        "How long to wait for a website to " +
                            "respond through the relay " +
                            "(5-120 seconds, default 20). Raise " +
                            "it for slow sites, lower it to fail " +
                            "faster. Web requests only — " +
                            "Telegram and downloads keep their " +
                            "own timeouts.",
                    )
                    Button(
                        shape = PillShape,
                        enabled = (webTimeoutText.toIntOrNull() ?: 0) > 0,
                        onClick = {
                            webTimeoutText.toIntOrNull()
                                ?.takeIf { it > 0 }?.let { sec ->
                                    vm.update {
                                        it.copy(
                                            webTimeoutSec = sec
                                                .coerceIn(5, 120),
                                        )
                                    }
                                }
                        },
                    ) { Text(t("Save")) }
                }
            }
        }

        // Traffic shaping.
        SectionLabel(t("Traffic shaping"))
        SwitchCard(
            t("Google domains: direct pipe (no MITM)"),
            "Android apps don't trust user CAs, so intercepting Google " +
                "domains only breaks them. Their SNI passes directly, " +
                "so pipe them untouched to the pinned Google IP.",
            settings.googlePipe,
        ) { v -> vm.update { it.copy(googlePipe = v) } }
        RelayCard {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SwitchRow(
                    t("Block DNS-over-HTTPS (DoH)"),
                    "Reject known DoH hosts so browsers use Sitra's " +
                        "DNS instead of leaking queries around it.",
                    settings.blockDoh,
                ) { v -> vm.update { it.copy(blockDoh = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("Block QUIC (UDP/443)"),
                    "Drop QUIC in VPN mode; apps fall back to " +
                        "TCP/443, which Sitra can route.",
                    settings.blockQuic,
                ) { v -> vm.update { it.copy(blockQuic = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("Block STUN/TURN (WebRTC UDP)"),
                    "Drop STUN/TURN UDP ports; WebRTC falls back " +
                        "to TCP TURN instead of leaking your IP.",
                    settings.blockStun,
                ) { v -> vm.update { it.copy(blockStun = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("YouTube via relay"),
                    "Route YouTube through MITM + relay instead of " +
                        "the direct Google pipe (helps restricted " +
                        "mode). Quota-heavy: video burns Apps Script " +
                        "items fast — leave off unless you need it.",
                    settings.youtubeViaRelay,
                ) { v -> vm.update { it.copy(youtubeViaRelay = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("Answer CORS preflights locally"),
                    "Reply 204 to OPTIONS preflights on-device " +
                        "instead of spending a relay call on each.",
                    settings.corsPreflightLocal,
                ) { v -> vm.update { it.copy(corsPreflightLocal = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("Envelope padding"),
                    "Add a random padding field to relay envelopes " +
                        "so request lengths don't fingerprint them. " +
                        "Costs extra bandwidth on every call.",
                    settings.envelopePadding,
                ) { v -> vm.update { it.copy(envelopePadding = v) } }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                SwitchRow(
                    t("Normalize X/Twitter GraphQL URLs"),
                    "Canonicalize GraphQL query URLs so the response " +
                        "cache hits instead of re-relaying.",
                    settings.normalizeXGraphql,
                ) { v -> vm.update { it.copy(normalizeXGraphql = v) } }
            }
        }

        // Routing rules.
        SectionLabel(t("Routing rules"))
        // Per-domain rules (single home: Settings).
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(t("Per-domain rules"), Modifier.weight(1f))
            InfoButton(
                "Per-domain rules",
                "First matching rule wins over the current outbound.",
            )
        }
        if (settings.domainRules.isEmpty()) {
            EmptyState("No rules")
        } else {
            RelayCard(containerColor = MaterialTheme.colorScheme.surface) {
                Column {
                    settings.domainRules.forEachIndexed { index, rule ->
                        AnimatedAppear(
                            delayMillis = (index * 40).coerceAtMost(240),
                        ) {
                            Row(
                                Modifier.padding(
                                    horizontal = 16.dp, vertical = 12.dp,
                                ),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(12.dp),
                            ) {
                                IconCircle(Icons.Outlined.Shield)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        rule.pattern,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        settings.outboundLabel(
                                            rule.outboundId,
                                        ) + " (${rule.outboundId})",
                                        style = MaterialTheme.typography
                                            .bodySmall,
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
                                        Icon(
                                            Icons.Outlined.MoreVert,
                                            "Rule options",
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menu,
                                        onDismissRequest = { menu = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(t("Delete")) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Delete,
                                                    null,
                                                    Modifier.size(18.dp),
                                                )
                                            },
                                            onClick = {
                                                vm.update {
                                                    it.copy(
                                                        domainRules =
                                                            it.domainRules -
                                                                rule,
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
                                color = MaterialTheme.colorScheme
                                    .outlineVariant,
                            )
                        }
                    }
                }
            }
        }
        OutlinedButton(
            onClick = { showDomainRule = true },
            shape = PillShape,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(t("Add domain rule"), fontWeight = FontWeight.SemiBold)
        }

        // Passthrough hosts.
        SectionLabel(t("Passthrough hosts"))
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Never intercept these hosts",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (settings.passthroughHosts.isNotEmpty()) {
                        Text(
                            "${settings.passthroughHosts.size} host(s): " +
                                settings.passthroughHosts
                                    .take(3).joinToString(", ") +
                                (if (settings.passthroughHosts.size > 3) {
                                    "…"
                                } else {
                                    ""
                                }),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
                InfoButton(
                    "Passthrough hosts",
                    "Listed hosts (exact or *.suffix) raw-pipe " +
                        "untouched — no MITM, no relay.",
                )
                Button(
                    onClick = { showPassthrough = true },
                    shape = PillShape,
                ) { Text(t("Edit"), fontWeight = FontWeight.SemiBold) }
            }
        }

        // Fronting groups (P3).
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(t("Fronting groups"), Modifier.weight(1f))
            InfoButton(
                "Fronting groups",
                "Direct-mode domain fronting: member domains connect " +
                    "to the front IP with SNI = front SNI; the real " +
                    "host travels inside TLS. Cross-tenant warning: " +
                    "this only works while the member domains are " +
                    "really served by that CDN edge — a wrong edge " +
                    "sees (and may log or reject) another tenant's " +
                    "Host header. Test a group before enabling it.",
            )
        }
        LaunchedEffect(frontingMessage) {
            frontingMessage?.let { LogStore.log("fronting", it) }
        }
        if (frontingMessage != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val failed = frontingMessage?.contains("could not") == true
                Icon(
                    if (failed) Icons.Outlined.Close
                    else Icons.Outlined.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = if (failed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    },
                )
                SmallChip(if (failed) "Resolve failed" else "Pinned")
            }
        }
        if (settings.frontingGroups.isEmpty()) {
            EmptyState("No fronting groups")
        }
        settings.frontingGroups.forEachIndexed { index, group ->
            AnimatedAppear(delayMillis = (index * 40).coerceAtMost(240)) {
                RelayCard(
                    containerColor = MaterialTheme.colorScheme.surface,
                ) {
                    Column(
                        Modifier.padding(
                            horizontal = 18.dp, vertical = 14.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { editingFronting = index },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    group.name,
                                    style = MaterialTheme.typography
                                        .bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "SNI ${group.frontSni} · IP " +
                                        (group.frontIp
                                            ?: "auto-resolve") +
                                        " · ${group.domains.size} " +
                                        "domain(s)",
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Switch(
                                checked = group.enabled,
                                onCheckedChange = { v ->
                                    vm.update { s ->
                                        s.copy(
                                            frontingGroups =
                                                s.frontingGroups
                                                    .mapIndexed { i, g ->
                                                        if (i == index) {
                                                            g.copy(
                                                                enabled = v,
                                                            )
                                                        } else {
                                                            g
                                                        }
                                                    },
                                        )
                                    }
                                },
                            )
                        }
                        val test = frontingTests[group.name]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            if (group.name in frontingTesting) {
                                CircularProgressIndicator(
                                    Modifier.size(16.dp),
                                )
                                Spacer(Modifier.weight(1f))
                            } else if (test != null) {
                                LatencyChip(test.ok, test.latencyMs)
                                Spacer(Modifier.weight(1f))
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            TextButton(
                                onClick = { vm.testFrontingGroup(group) },
                                enabled = group.name !in frontingTesting,
                            ) { Text(t("Test")) }
                            TextButton(
                                onClick = {
                                    vm.reResolveFrontingGroup(group)
                                },
                                enabled = group.name !in frontingTesting,
                            ) { Text(t("Re-resolve")) }
                            TextButton(
                                onClick = { editingFronting = index },
                            ) { Text(t("Edit")) }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { editingFronting = -1 },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text(t("Add group"), fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = {
                    vm.update { s ->
                        val have = s.frontingGroups
                            .map { it.name.lowercase() }.toSet()
                        s.copy(
                            frontingGroups = s.frontingGroups +
                                GNetSettings.DEFAULT_FRONTING_GROUPS
                                    .filter {
                                        it.name.lowercase() !in have
                                    },
                        )
                    }
                },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) { Text(t("Add catalog groups")) }
        }

        // Diagnostics (cache, SNI, self-test, tunnel).
        // Diagnostics and cache.
        SectionLabel(t("Diagnostics and cache"))
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "SNI list",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${settings.sniPool.size} domains",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                InfoButton(
                    "SNI list",
                    "Edit and test the SNI list rotated per connection.",
                )
                Button(
                    onClick = { showSniEditor = true },
                    shape = PillShape,
                ) { Text(t("Edit list"), fontWeight = FontWeight.SemiBold) }
            }
        }
        RelayCard {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Relay self-test",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                InfoButton(
                    "Relay self-test",
                    "Fetch example.com over https + http via the " +
                        "current outbound and via Apps Script direct. " +
                        "Isolates script vs Worker vs target. " +
                        "Details go to Logs.",
                )
                Button(
                    onClick = { vm.testRelayPaths() },
                    enabled = !relaySelfTesting,
                    shape = PillShape,
                ) {
                    if (relaySelfTesting) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(t("Test relay"), fontWeight = FontWeight.SemiBold)
                }
            }
        }
        SwitchCard(
            "Response cache",
            "Reuse eligible responses (LRU, up to 50 MB) to save quota.",
            settings.cacheEnabled,
        ) { v -> vm.update { it.copy(cacheEnabled = v) } }

        // Tunnel (experimental).
        SectionLabel(t("Tunnel (experimental)"))
        SwitchCard(
            "Full tunnel via Worker Durable Objects",
            "Experimental: tunnel raw TCP through the Worker's " +
                "Durable Object instead of MITM + relay (no CA " +
                "needed for tunneled apps). Warning: needs the " +
                "Worker deployed with its Durable Object binding " +
                "(wrangler deploy — the dashboard paste deploy " +
                "can't create it), is quota-heavy (long-lived " +
                "connections burn Apps Script/Worker allowance), " +
                "and is off by default. Enable only if your " +
                "Worker is set up for it.",
            settings.tunnelEnabled,
        ) { v -> vm.update { it.copy(tunnelEnabled = v) } }

        // Quota (P4).
        SectionLabel(t("Quota"))
        QuotaCard(settings)
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                var quotaText by remember(settings.quotaPerDay) {
                    mutableStateOf(settings.quotaPerDay.toString())
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        quotaText,
                        { quotaText = it.filter(Char::isDigit) },
                        label = { Text(t("Quota items / day / account")) },
                        singleLine = true, shape = FieldShape,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Quota items / day / account",
                        "Apps Script daily allowance per account " +
                            "(default 20,000). Resets midnight Pacific.",
                    )
                    Button(
                        shape = PillShape,
                        enabled = (quotaText.toIntOrNull() ?: 0) > 0,
                        onClick = {
                            quotaText.toIntOrNull()
                                ?.takeIf { it > 0 }?.let { q ->
                                    vm.update {
                                        it.copy(quotaPerDay = q)
                                    }
                                }
                        },
                    ) { Text(t("Save")) }
                }
            }
        }

        // Config.
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(t("Config"), Modifier.weight(1f))
            InfoButton(
                "Config",
                "Download saves the config JSON to a file " +
                    "(export). Upload loads a config JSON you paste " +
                    "(import). Copy puts the config JSON on the " +
                    "clipboard.",
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { exportLauncher.launch("gnet-config.json") },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    "Download JSON", maxLines = 1,
                    textAlign = androidx.compose.ui.text.style
                        .TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedButton(
                onClick = { showImport = true },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    "Upload JSON", maxLines = 1,
                    textAlign = androidx.compose.ui.text.style
                        .TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedButton(
                onClick = { clipboard.setText(AnnotatedString(vm.exportConfig())) },
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    "Copy JSON", maxLines = 1,
                    textAlign = androidx.compose.ui.text.style
                        .TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        BackupSection()

        SectionLabel(t("Reset"))
        // Reset (About moved to its own tab in v0.7).
        var confirmReset by remember { mutableStateOf(false) }
        OutlinedButton(
            onClick = { confirmReset = true },
            shape = PillShape,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            ),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text(t("Reset settings (keeps accounts & keys)")) }
        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Reset settings?",
                            modifier = Modifier.weight(1f),
                        )
                        InfoButton(
                            "Reset settings",
                            "Ports, SNI list, theme, mode and other " +
                                "options return to defaults. Accounts, " +
                                "auth/admin keys and outbounds are kept.",
                        )
                    }
                },
                confirmButton = {
                    Button(
                        shape = PillShape,
                        onClick = {
                            vm.update { old ->
                                GNetSettings(
                                    scriptIds = old.scriptIds,
                                    scriptLabels = old.scriptLabels,
                                    authKey = old.authKey,
                                    adminKey = old.adminKey,
                                    workerUrl = old.workerUrl,
                                    outbounds = old.outbounds,
                                    selectedOutboundId =
                                        old.selectedOutboundId,
                                    domainRules = old.domainRules,
                                )
                            }
                            confirmReset = false
                        },
                    ) { Text(t("Reset")) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmReset = false }) {
                        Text(t("Cancel"))
                    }
                },
            )
        }
        Spacer(Modifier.height(16.dp))
    }

    relaySelfTest?.let { results ->
        LaunchedEffect(results) {
            results.forEach { r ->
                LogStore.log(
                    "relay-self-test",
                    "${r.target}: " +
                        if (r.ok) "OK ${r.latencyMs}ms"
                        else "FAIL (${r.detail})",
                )
            }
        }
        AlertDialog(
            onDismissRequest = { vm.dismissRelaySelfTest() },
            title = { Text(t("Relay self-test")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    results.forEach { r ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                r.target,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            LatencyChip(r.ok, r.latencyMs)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.dismissRelaySelfTest() }) {
                    Text(t("Close"))
                }
            },
        )
    }
    if (showSniEditor) {
        SniEditorDialog(
            vm = vm,
            initial = settings.sniPool,
            onDismiss = { showSniEditor = false },
            onSave = { cleaned ->
                vm.update { it.copy(sniPool = cleaned) }
                showSniEditor = false
            },
        )
    }

    if (showPassthrough) {
        HostListEditorDialog(
            title = "Passthrough hosts",
            description = "These hosts raw-pipe untouched — no MITM, " +
                "no relay. Exact host or *.suffix (e.g. " +
                "*.example.com). Paste a list into any row to " +
                "split it.",
            initial = settings.passthroughHosts,
            placeholder = "*.example.com",
            onDismiss = { showPassthrough = false },
            onSave = { cleaned ->
                vm.update { it.copy(passthroughHosts = cleaned) }
                showPassthrough = false
            },
        )
    }

    editingFronting?.let { editIndex ->
        val existing = settings.frontingGroups.getOrNull(editIndex)
        FrontingGroupEditorDialog(
            existing = existing,
            onDismiss = { editingFronting = null },
            onSave = { group ->
                vm.update { s ->
                    s.copy(
                        frontingGroups = if (existing == null) {
                            s.frontingGroups + group
                        } else {
                            s.frontingGroups.mapIndexed { i, g ->
                                if (i == editIndex) group else g
                            }
                        },
                    )
                }
                editingFronting = null
            },
            onDelete = if (existing == null) {
                null
            } else {
                {
                    vm.update { s ->
                        s.copy(
                            frontingGroups = s.frontingGroups
                                .filterIndexed { i, _ -> i != editIndex },
                        )
                    }
                    editingFronting = null
                }
            },
        )
    }

    if (showImport) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text(t("Upload config JSON")) },
            text = {
                OutlinedTextField(
                    text, { text = it },
                    label = { Text(t("Paste config JSON")) },
                    shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(), minLines = 5,
                )
            },
            confirmButton = {
                Button(
                    shape = PillShape,
                    enabled = text.isNotBlank(),
                    onClick = { vm.importConfig(text); showImport = false },
                ) { Text(t("Upload")) }
            },
            dismissButton = {
                TextButton(onClick = { showImport = false }) { Text(t("Cancel")) }
            },
        )
    }

    if (showDomainRule) {
        var pattern by remember { mutableStateOf("") }
        var outboundId by remember {
            mutableStateOf(settings.selectedOutboundId)
        }
        var menu by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showDomainRule = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Add domain rule",
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Add domain rule",
                        "First matching rule wins over the current " +
                            "outbound.",
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        pattern, { pattern = it },
                        label = { Text(t("Domain (e.g. chatgpt.com)")) },
                        singleLine = true, shape = FieldShape,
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
                        DropdownMenu(
                            menu,
                            onDismissRequest = { menu = false },
                        ) {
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
                                                o.id,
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
                                        if (selected) {
                                            SelectedMark()
                                        } else {
                                            Spacer(Modifier.size(18.dp))
                                        }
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
                        showDomainRule = false
                    },
                ) { Text(t("Add")) }
            },
            dismissButton = {
                TextButton(onClick = { showDomainRule = false }) {
                    Text(t("Cancel"))
                }
            },
        )
    }
}

/**
 * Google IP scan card (extracted from Settings for the VPN tab):
 * pinned Google frontend IP, scan/auto-detect/test-SNI actions, and
 * clean inline results: IP rows (tap/Use applies), then SNI pool rows
 * (tap pins the domain). Each section has its own Clear. Details go
 * to Logs.
 */
@Composable
fun GoogleIpScanCard(vm: GNetViewModel) {
    val settings by vm.settings.collectAsState()
    val busy by vm.busy.collectAsState()
    val ipScanResults by vm.ipScanResults.collectAsState()
    val ipScanProgress by vm.ipScanProgress.collectAsState()
    val googleIpMessage by vm.googleIpMessage.collectAsState()
    val sniResults by vm.sniResults.collectAsState()
    val sniTesting by vm.sniTesting.collectAsState()
    var googleIp by remember(settings.googleIp) {
        mutableStateOf(settings.googleIp)
    }
    // Clear hides a results section until its test/scan runs again
    // (results can also land from the SNI editor, hence the flag
    // rather than relying on the result list being empty).
    var ipResultsHidden by remember { mutableStateOf(false) }
    var sniResultsHidden by remember { mutableStateOf(false) }
    LaunchedEffect(googleIpMessage) {
        googleIpMessage?.let { LogStore.log("scan-ips", it) }
    }
    LaunchedEffect(ipScanResults) {
        ipScanResults.forEach { r ->
            LogStore.log(
                "scan-ips",
                "${r.target}: " +
                    if (r.ok) "OK ${r.latencyMs}ms"
                    else "FAIL (${r.detail})",
            )
        }
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Google IP scan",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "Google IP scan",
                    "Pinned Google frontend IP used for the SNI leg. " +
                        "Scan known frontends and tap a fast, " +
                        "working result to apply it; fastest working " +
                        "IP first. Auto-detect resolves " +
                        "www.google.com via system DNS — on a " +
                        "poisoned/filtered resolver that address can " +
                        "be wrong, so verify with Scan IPs. " +
                        "Test SNI pool handshakes each pool domain " +
                        "against this IP; tap a domain to pin it " +
                        "as the SNI.",
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    googleIp, { googleIp = it },
                    label = { Text(t("Current Google IP")) },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    shape = PillShape,
                    onClick = {
                        vm.update { it.copy(googleIp = googleIp.trim()) }
                    },
                ) { Text(t("Save")) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        ipResultsHidden = false
                        vm.scanGoogleIps()
                    },
                    enabled = ipScanProgress == null && busy == null,
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) {
                    if (ipScanProgress != null) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(t("Scan IPs"), fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { vm.autoDetectGoogleIp() },
                    enabled = ipScanProgress == null && busy == null,
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) { Text(t("Auto-detect")) }
                OutlinedButton(
                    onClick = {
                        sniResultsHidden = false
                        vm.testSniPool()
                    },
                    enabled = busy == null && !sniTesting,
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) {
                    if (sniTesting) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(t("Test SNI pool"))
                }
            }
            if (googleIpMessage != null &&
                !googleIpMessage!!.startsWith("Resolving")
            ) {
                val failed = googleIpMessage!!.startsWith("Could not")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        if (failed) Icons.Outlined.Close
                        else Icons.Outlined.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = if (failed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                    )
                    SmallChip(
                        if (failed) "Auto-detect failed"
                        else "Auto-detected",
                    )
                }
            }
            ipScanProgress?.let { (done, total) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        SmallChip("$done/$total")
                    }
                    LinearProgressIndicator(
                        progress = {
                            if (total > 0) {
                                done.toFloat() / total.toFloat()
                            } else {
                                0f
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (busy != null && ipScanProgress == null) {
                CircularProgressIndicator(Modifier.size(18.dp))
            }
            if (ipScanResults.isNotEmpty() && !ipResultsHidden) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "IP scan results",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            ipResultsHidden = true
                            vm.clearIpScanResults()
                        },
                    ) { Text(t("Clear")) }
                }
            }
            if (!ipResultsHidden) ipScanResults.forEachIndexed { index, r ->
                AnimatedAppear(
                    delayMillis = (index * 30).coerceAtMost(240),
                ) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = r.ok) {
                                googleIp = r.target
                                vm.update { it.copy(googleIp = r.target) }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            r.target,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = GeistMono,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (r.target == settings.googleIp) SelectedMark()
                        if (r.ok && r.target != settings.googleIp) {
                            TextButton(onClick = {
                                googleIp = r.target
                                vm.update { it.copy(googleIp = r.target) }
                            }) { Text(t("Use")) }
                        }
                        LatencyChip(r.ok, r.latencyMs)
                    }
                }
            }
            if (!sniResultsHidden &&
                (sniTesting || sniResults.isNotEmpty())
            ) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "SNI pool results",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            sniResultsHidden = true
                            vm.clearSniResults()
                        },
                    ) { Text(t("Clear")) }
                }
                val fastest = sniResults.values.filter { it.ok }
                    .minByOrNull { it.latencyMs }
                settings.sniPool.forEachIndexed { index, domain ->
                    val result = sniResults[cleanSniDomain(domain)]
                    AnimatedAppear(
                        delayMillis = (index * 25).coerceAtMost(200),
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    vm.update {
                                        it.copy(selectedSni = domain)
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                domain,
                                style = MaterialTheme
                                    .typography.bodyMedium,
                                fontFamily = GeistMono,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            // Selected mark sits left of the other tags.
                            if (settings.selectedSni == domain) {
                                SelectedMark()
                            }
                            if (fastest != null &&
                                result?.target == fastest.target
                            ) {
                                SmallChip("Fastest")
                            }
                            if (result != null) {
                                LatencyChip(result.ok, result.latencyMs)
                            } else if (sniTesting) {
                                CircularProgressIndicator(
                                    Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * SNI list editor: one row per domain with delete, + Add, paste-splitting,
 * validation, test-all with per-row latency chips, sort/remove-failed/reset.
 */
@Composable
private fun SniEditorDialog(
    vm: GNetViewModel,
    initial: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var rows by remember { mutableStateOf(initial.toList()) }
    val sniResults by vm.sniResults.collectAsState()
    val sniTesting by vm.sniTesting.collectAsState()

    fun cleanedRows(): List<String> = rows.map(::cleanSniDomain)
        .filter { it.isNotEmpty() && isValidSniDomain(it) }
        .distinct()
    val invalidCount = rows.count {
        it.isNotBlank() && !isValidSniDomain(it)
    }
    val hasResults = rows.any { sniResults[cleanSniDomain(it)] != null }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("SNI list"), modifier = Modifier.weight(1f))
                InfoButton(
                    "SNI list",
                    "Domains rotated per connection. Paste a whole " +
                        "list into any row to split it. Test results " +
                        "show ms only; details go to Logs.",
                )
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SmallChip("${cleanedRows().size} domains")
                rows.forEachIndexed { index, row ->
                    val cleaned = cleanSniDomain(row)
                    val valid = row.isBlank() || isValidSniDomain(row)
                    val result = sniResults[cleaned]
                    AnimatedAppear(
                        delayMillis = (index * 20).coerceAtMost(200),
                    ) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            OutlinedTextField(
                                value = row,
                                onValueChange = { text ->
                                    val parts = text
                                        .split(Regex("[\\s,;]+"))
                                        .filter { it.isNotBlank() }
                                    rows = if (parts.size > 1) {
                                        rows.toMutableList().also { list ->
                                            list.removeAt(index)
                                            list.addAll(index, parts)
                                        }
                                    } else {
                                        rows.toMutableList()
                                            .also { it[index] = text }
                                    }
                                },
                                placeholder = { Text("www.example.com") },
                                singleLine = true,
                                isError = !valid,
                                shape = FieldShape,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = {
                                rows = rows.toMutableList()
                                    .also { it.removeAt(index) }
                            }) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = "Remove SNI",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                        ) {
                            if (!valid) {
                                Text(
                                    "Invalid domain — excluded on save",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            } else if (result != null) {
                                LatencyChip(result.ok, result.latencyMs)
                            } else if (sniTesting && row.isNotBlank()) {
                                CircularProgressIndicator(
                                    Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                    }
                }
                OutlinedButton(
                    onClick = { rows = rows + "" },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(t("Add SNI"), fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { vm.testSniList(cleanedRows()) },
                    enabled = !sniTesting && cleanedRows().isNotEmpty(),
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    if (sniTesting) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.size(8.dp))
                    } else {
                        Icon(
                            Icons.Outlined.PlayArrow, null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(t("Test all"), fontWeight = FontWeight.SemiBold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            rows = rows.sortedWith(
                                compareBy(
                                    {
                                        val r = sniResults[cleanSniDomain(it)]
                                        when {
                                            r == null -> 2
                                            r.ok -> 0
                                            else -> 1
                                        }
                                    },
                                    {
                                        sniResults[cleanSniDomain(it)]
                                            ?.latencyMs ?: Long.MAX_VALUE
                                    },
                                ),
                            )
                        },
                        enabled = hasResults,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text(t("Sort by latency")) }
                    OutlinedButton(
                        onClick = {
                            rows = rows.filter {
                                sniResults[cleanSniDomain(it)]?.ok != false
                            }
                        },
                        enabled = hasResults,
                        shape = PillShape,
                        modifier = Modifier.weight(1f),
                    ) { Text(t("Remove failed")) }
                }
                OutlinedButton(
                    onClick = {
                        val have = rows.map(::cleanSniDomain).toSet()
                        rows = rows.filter { it.isNotBlank() } +
                            GNetSettings.DEFAULT_SNI_POOL
                                .filter { it !in have }
                    },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(t("Add Google defaults")) }
                TextButton(
                    onClick = { rows = GNetSettings.DEFAULT_SNI_POOL },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(t("Reset defaults")) }
                AnimatedVisibility(
                    visible = invalidCount > 0,
                    enter = fadeIn(tween(durationMillis = 250)) +
                        expandVertically(tween(durationMillis = 250)),
                    exit = fadeOut(tween(durationMillis = 180)) +
                        shrinkVertically(tween(durationMillis = 180)),
                ) {
                    Text(
                        "$invalidCount invalid row(s) will be dropped.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                shape = PillShape,
                onClick = {
                    onSave(
                        cleanedRows()
                            .ifEmpty { GNetSettings.DEFAULT_SNI_POOL },
                    )
                },
            ) { Text(t("Save")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("Cancel")) }
        },
    )
}

private fun localLanIp(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { !it.isLoopbackAddress }
        ?.hostAddress
}.getOrNull()

// ── Logs ─────────────────────────────────────────────────────────────────

private enum class LogFilter(val label: String) {
    ALL("All"), INFO("Info"), WARNINGS("Warnings"),
}

private val WarningWords = listOf(
    "error", "fail", "blacklist", "timeout", "timed out", "warn",
)

private fun isWarning(line: String): Boolean {
    val lower = line.lowercase()
    return WarningWords.any { it in lower }
}

/**
 * LogStore lines look like "HH:mm:ss [tag] message". DOT_MATCHES_ALL so
 * multi-line messages (e.g. TLS errors) still parse — otherwise the raw
 * line, timestamp prefix included, was shown as the message.
 */
private val LogLineRegex =
    Regex("""^(\d{2}:\d{2}:\d{2}) \[([^\]]*)] (.*)$""", RegexOption.DOT_MATCHES_ALL)

/** Leading "HH:mm:ss [tag] " prefix, stripped from displayed messages. */
private val LogPrefixRegex = Regex("""^\d{2}:\d{2}:\d{2} \[[^\]]*] """)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LogsScreen(showHeader: Boolean = true) {
    val lines by LogStore.lines.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var query by remember { mutableStateOf("") }

    // Filtered once per lines/filter/query change, not on every
    // recomposition (the ring holds up to 500 lines and LogStore
    // publishes on each new entry while the overlay is open).
    val visible = remember(lines, filter, query) {
        lines.asReversed().filter { line ->
            val matchesFilter = when (filter) {
                LogFilter.ALL -> true
                LogFilter.WARNINGS -> isWarning(line)
                LogFilter.INFO -> !isWarning(line)
            }
            matchesFilter &&
                (query.isBlank() ||
                    line.contains(query.trim(), ignoreCase = true))
        }
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showHeader) {
            PageHeader(
                "Logs",
                "Review connection activity and test results.",
            )
        }

        TopSitesCard()

        OutlinedTextField(
            query, { query = it },
            label = { Text(t("Search logs")) },
            placeholder = { Text("relay, error, outbound…") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            singleLine = true, shape = FieldShape,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LogFilter.values().forEach { item ->
                FilterChip(
                    selected = filter == item,
                    onClick = { filter = item },
                    label = { Text(item.label, maxLines = 1) },
                    leadingIcon = if (filter == item) {
                        { Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) }
                    } else {
                        null
                    },
                    shape = PillShape,
                )
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel("Today · ${visible.size} of ${lines.size}")
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Sitra logs")
                    putExtra(Intent.EXTRA_TEXT, lines.joinToString("\n"))
                }
                runCatching {
                    context.startActivity(
                        Intent.createChooser(send, "Share logs"),
                    )
                }
            }) { Icon(Icons.Outlined.Share, "Share logs") }
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(lines.joinToString("\n")))
            }) { Text(t("Copy")) }
            TextButton(onClick = { LogStore.clear() }) { Text(t("Clear")) }
        }

        if (visible.isEmpty()) {
            EmptyState(
                if (lines.isEmpty()) {
                    "No logs yet"
                } else {
                    "No ${filter.label.lowercase()} entries"
                },
            )
        } else {
            RelayCard(
                modifier = Modifier.weight(1f, fill = false),
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                LazyColumn {
                    itemsIndexed(
                        visible,
                        key = { index, line -> "$index-$line" },
                    ) { index, line ->
                        Column(Modifier.animateItem()) {
                            LogRow(line)
                            if (index != visible.lastIndex) {
                                HorizontalDivider(
                                    Modifier.padding(
                                        start = 70.dp, end = 16.dp,
                                    ),
                                    color = MaterialTheme.colorScheme
                                        .outlineVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun LogRow(line: String) {
    val match = LogLineRegex.matchEntire(line)
    val time = match?.groupValues?.get(1)
    val tag = match?.groupValues?.get(2)
    val message = (match?.groupValues?.get(3) ?: line)
        .replace(LogPrefixRegex, "")
    val lower = line.lowercase()
    val warning = isWarning(line)

    val (icon, container, tint) = when {
        warning -> Triple(
            Icons.Outlined.WarningAmber,
            WarningContainer,
            WarningContent,
        )
        "sync" in lower -> Triple(
            Icons.Outlined.Sync,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.primary,
        )
        "vpn" in lower || "connect" in lower || "shield" in lower -> Triple(
            Icons.Outlined.Shield,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.primary,
        )
        "ok" in lower || "pass" in lower || "success" in lower ||
            "imported" in lower -> Triple(
            Icons.Outlined.Check,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.tertiary,
        )
        else -> Triple(
            Icons.Outlined.Info,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.primary,
        )
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconCircle(icon, containerColor = container, tint = tint)
        Column(Modifier.weight(1f)) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!tag.isNullOrBlank()) {
                Text(
                    tag,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (time != null) {
            Text(
                time,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
            )
        }
    }
}

// ── Host list + fronting editors (v0.6.0) ────────────────────────────────

/** Clean a host pattern: keep a leading "*.", strip scheme/path/port. */
private fun cleanHostPattern(raw: String): String {
    val trimmed = raw.trim().lowercase()
    return if (trimmed.startsWith("*.")) {
        "*." + cleanSniDomain(trimmed.removePrefix("*."))
    } else {
        cleanSniDomain(trimmed)
    }
}

private fun isValidHostPattern(raw: String): Boolean {
    val cleaned = cleanHostPattern(raw)
    return cleaned == "*" ||
        isValidSniDomain(cleaned.removePrefix("*."))
}

/**
 * Row-per-host editor shared by passthrough hosts and fronting
 * domains: add/delete rows, paste-splitting, validation marking —
 * same pattern as the SNI editor.
 */
@Composable
private fun HostRowsEditor(
    rows: List<String>,
    onRowsChange: (List<String>) -> Unit,
    placeholder: String,
    addLabel: String,
) {
    rows.forEachIndexed { index, row ->
        val valid = row.isBlank() || isValidHostPattern(row)
        AnimatedAppear(delayMillis = (index * 20).coerceAtMost(200)) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedTextField(
                        value = row,
                        onValueChange = { text ->
                            val parts = text
                                .split(Regex("[\\s,;]+"))
                                .filter { it.isNotBlank() }
                            onRowsChange(
                                if (parts.size > 1) {
                                    rows.toMutableList().also { list ->
                                        list.removeAt(index)
                                        list.addAll(index, parts)
                                    }
                                } else {
                                    rows.toMutableList()
                                        .also { it[index] = text }
                                },
                            )
                        },
                        placeholder = { Text(placeholder) },
                        singleLine = true,
                        isError = !valid,
                        shape = FieldShape,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        onRowsChange(
                            rows.toMutableList()
                                .also { it.removeAt(index) },
                        )
                    }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "Remove host",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (!valid) {
                    Text(
                        "Invalid host — excluded on save",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                    )
                }
            }
        }
    }
    OutlinedButton(
        onClick = { onRowsChange(rows + "") },
        shape = PillShape,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text(addLabel, fontWeight = FontWeight.SemiBold)
    }
}

private fun cleanedHostRows(rows: List<String>): List<String> =
    rows.map(::cleanHostPattern)
        .filter { it.isNotEmpty() && isValidHostPattern(it) }
        .distinct()

@Composable
private fun HostListEditorDialog(
    title: String,
    description: String,
    initial: List<String>,
    placeholder: String,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var rows by remember { mutableStateOf(initial.ifEmpty { listOf("") }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f))
                if (description.isNotBlank()) InfoButton(title, description)
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HostRowsEditor(
                    rows = rows,
                    onRowsChange = { rows = it },
                    placeholder = placeholder,
                    addLabel = "Add host",
                )
                SmallChip("${cleanedHostRows(rows).size} host(s)")
            }
        },
        confirmButton = {
            Button(
                shape = PillShape,
                onClick = { onSave(cleanedHostRows(rows)) },
            ) { Text(t("Save")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("Cancel")) }
        },
    )
}

private val Ipv4Regex =
    Regex("""^(\d{1,3}\.){3}\d{1,3}$""")

private fun isValidIpv4(raw: String): Boolean =
    Ipv4Regex.matches(raw.trim()) &&
        raw.trim().split('.').all { (it.toIntOrNull() ?: 999) in 0..255 }

/** Add/edit one fronting group: name, front SNI/IP, member domains. */
@Composable
private fun FrontingGroupEditorDialog(
    existing: FrontingGroup?,
    onDismiss: () -> Unit,
    onSave: (FrontingGroup) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var frontSni by remember { mutableStateOf(existing?.frontSni ?: "") }
    var frontIp by remember { mutableStateOf(existing?.frontIp ?: "") }
    var enabled by remember { mutableStateOf(existing?.enabled ?: false) }
    var rows by remember {
        mutableStateOf(
            existing?.domains?.ifEmpty { listOf("") } ?: listOf(""),
        )
    }
    val sniValid = isValidSniDomain(frontSni)
    val ipValid = frontIp.isBlank() || isValidIpv4(frontIp)
    val canSave = name.isNotBlank() && sniValid && ipValid &&
        cleanedHostRows(rows).isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (existing == null) {
                        "Add fronting group"
                    } else {
                        "Edit fronting group"
                    },
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "Fronting group",
                    "Member domains connect to the front IP with " +
                        "SNI = front SNI (the SNI presented to DPI / " +
                        "the edge). Pin an edge IP, or leave Front " +
                        "IP blank and use Re-resolve in the list. " +
                        "Cross-tenant warning: only works while " +
                        "member domains are really served by that " +
                        "edge — a wrong edge sees another tenant's " +
                        "Host header. Test before enabling.",
                )
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    name, { name = it },
                    label = { Text(t("Name")) },
                    placeholder = { Text("e.g. Fastly") },
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    frontSni, { frontSni = it },
                    label = { Text(t("Front SNI")) },
                    placeholder = { Text("www.google.com") },
                    supportingText = if (
                        frontSni.isNotBlank() && !sniValid
                    ) {
                        { Text(t("Invalid domain")) }
                    } else {
                        null
                    },
                    isError = frontSni.isNotBlank() && !sniValid,
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    frontIp, { frontIp = it },
                    label = { Text(t("Front IP (optional)")) },
                    placeholder = { Text("Blank = auto-resolve front SNI") },
                    supportingText = if (!ipValid) {
                        { Text(t("Invalid IPv4 address")) }
                    } else {
                        null
                    },
                    isError = !ipValid,
                    singleLine = true, shape = FieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                SwitchRow(
                    "Enabled",
                    "Route member domains through this group " +
                        "(direct mode).",
                    enabled,
                ) { enabled = it }
                Text(
                    "Member domains",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                HostRowsEditor(
                    rows = rows,
                    onRowsChange = { rows = it },
                    placeholder = "example.com",
                    addLabel = "Add domain",
                )
                if (onDelete != null) {
                    OutlinedButton(
                        onClick = onDelete,
                        shape = PillShape,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            Icons.Outlined.Delete, null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(t("Delete group"))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                shape = PillShape,
                enabled = canSave,
                onClick = {
                    onSave(
                        FrontingGroup(
                            name = name.trim(),
                            domains = cleanedHostRows(rows),
                            frontSni = cleanSniDomain(frontSni),
                            frontIp = frontIp.trim().ifBlank { null },
                            enabled = enabled,
                        ),
                    )
                },
            ) { Text(t("Save")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("Cancel")) }
        },
    )
}
