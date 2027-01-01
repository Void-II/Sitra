package com.gnet.app.features

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backspace
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.gnet.app.data.GNetSettings
import com.gnet.app.ui.GNetViewModel
import com.gnet.app.ui.InfoButton
import com.gnet.app.ui.RelayCard
import com.gnet.app.ui.SectionLabel
import com.gnet.app.ui.SwitchRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * App lock (feature 5). The PIN itself is never stored: a PBKDF2-
 * HMAC-SHA256 hash (random salt) is encrypted with an AndroidKeyStore
 * AES-GCM key and kept in a dedicated SharedPreferences file, outside
 * the settings JSON, so config export never carries it.
 *
 * Biometrics: androidx.biometric's [BiometricManager] answers
 * availability, but its BiometricPrompt needs a FragmentActivity and
 * MainActivity is a ComponentActivity, so the prompt itself is the
 * platform [BiometricPrompt] (API 28+; PIN-only below that).
 */
data class AppLockConfig(
    val enabled: Boolean = false,
    val hasPin: Boolean = false,
    val biometric: Boolean = false,
    /** Relock after this many seconds in background; -1 = only on start. */
    val timeoutSec: Int = 60,
    val lockedUtilities: Set<String> = emptySet(),
)

object AppLockStore {
    private const val PREFS = "sitra_app_lock"
    private const val KEY_ALIAS = "sitra_app_lock_pin"
    private const val ITERATIONS = 120_000

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun config(context: Context): AppLockConfig {
        val p = prefs(context)
        return AppLockConfig(
            enabled = p.getBoolean("enabled", false) &&
                p.getString("pin_record", null) != null,
            hasPin = p.getString("pin_record", null) != null,
            biometric = p.getBoolean("biometric", false),
            timeoutSec = p.getInt("timeout_sec", 60),
            lockedUtilities =
                p.getStringSet("locked_utilities", emptySet()) ?: emptySet(),
        )
    }

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("enabled", value).apply()
    }

    fun setBiometric(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("biometric", value).apply()
    }

    fun setTimeoutSec(context: Context, value: Int) {
        prefs(context).edit().putInt("timeout_sec", value).apply()
    }

    fun setUtilityLocked(context: Context, id: String, locked: Boolean) {
        val next = config(context).lockedUtilities.toMutableSet()
        if (locked) next.add(id) else next.remove(id)
        prefs(context).edit()
            .putStringSet("locked_utilities", next).apply()
    }

    /** Blocking (PBKDF2); call off the main thread. */
    fun setPin(context: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2(pin, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(hash)
        val record = listOf(salt, cipher.iv, ct).joinToString(":") {
            Base64.encodeToString(it, Base64.NO_WRAP)
        }
        prefs(context).edit()
            .putString("pin_record", record)
            .putBoolean("enabled", true)
            .putInt("failed", 0)
            .putLong("lockout_until", 0L)
            .apply()
    }

    fun clearPin(context: Context) {
        prefs(context).edit()
            .remove("pin_record")
            .putBoolean("enabled", false)
            .putBoolean("biometric", false)
            .apply()
        AppLockSession.unlockAll()
    }

    fun lockoutRemainingMs(context: Context): Long =
        (prefs(context).getLong("lockout_until", 0L) -
            System.currentTimeMillis()).coerceAtLeast(0L)

    /** Blocking (PBKDF2); call off the main thread. */
    fun verifyPin(context: Context, pin: String): Boolean {
        if (lockoutRemainingMs(context) > 0) return false
        val record = prefs(context).getString("pin_record", null)
            ?: return false
        val ok = runCatching {
            val parts = record.split(":")
            val salt = Base64.decode(parts[0], Base64.NO_WRAP)
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, secretKey(),
                GCMParameterSpec(128, iv),
            )
            val expected = cipher.doFinal(ct)
            MessageDigest.isEqual(expected, pbkdf2(pin, salt))
        }.getOrDefault(false)
        val p = prefs(context)
        if (ok) {
            p.edit().putInt("failed", 0).apply()
        } else {
            val failed = p.getInt("failed", 0) + 1
            val edit = p.edit().putInt("failed", failed)
            if (failed >= 5) {
                // 30s lockout, doubling per further block of 5.
                val blocks = failed / 5
                val waitMs = 30_000L shl (blocks - 1).coerceAtMost(4)
                edit.putLong(
                    "lockout_until",
                    System.currentTimeMillis() + waitMs,
                )
            }
            edit.apply()
        }
        return ok
    }

    private fun pbkdf2(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
            .apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                    KeyProperties.ENCRYPTION_PADDING_NONE,
                )
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    fun biometricAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        return BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK,
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }
}

/** In-process unlock state; cleared when the background timeout hits. */
object AppLockSession {
    @Volatile var appUnlocked: Boolean = false
    @Volatile var backgroundedAtMs: Long = 0L
    private val unlockedUtilities = mutableSetOf<String>()

    fun utilityUnlocked(id: String): Boolean =
        synchronized(unlockedUtilities) { id in unlockedUtilities }

    fun markUtilityUnlocked(id: String) {
        synchronized(unlockedUtilities) { unlockedUtilities.add(id) }
    }

    fun relock() {
        appUnlocked = false
        synchronized(unlockedUtilities) { unlockedUtilities.clear() }
    }

    fun unlockAll() {
        appUnlocked = true
        synchronized(unlockedUtilities) { unlockedUtilities.clear() }
    }
}

/** Show the platform biometric prompt; [onResult] on the main thread. */
fun promptBiometric(
    context: Context,
    title: String,
    onResult: (Boolean) -> Unit,
) {
    if (Build.VERSION.SDK_INT < 28) {
        onResult(false)
        return
    }
    val activity = context as? Activity
    if (activity == null) {
        onResult(false)
        return
    }
    val prompt = BiometricPrompt.Builder(context)
        .setTitle(title)
        .setSubtitle("Sitra")
        .setNegativeButton(
            "Use PIN", context.mainExecutor,
        ) { _, _ -> onResult(false) }
        .build()
    prompt.authenticate(
        CancellationSignal(),
        context.mainExecutor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(
                result: BiometricPrompt.AuthenticationResult?,
            ) = onResult(true)

            override fun onAuthenticationError(
                errorCode: Int, errString: CharSequence?,
            ) = onResult(false)
            // onAuthenticationFailed (one bad read) keeps the
            // prompt open for another try; no callback needed.
        },
    )
}

/**
 * PIN pad. [onPin] receives the entered PIN once it reaches
 * [autoSubmitAt] digits, or when the user taps the minimal confirm
 * key right of 0 (backspace sits left of 0). Every glyph carries an
 * explicit onBackground tint: the gate/dialog draw on a plain
 * background Box with no Surface, so LocalContentColor stayed its
 * default black and the numbers were invisible on the dark theme.
 */
@Composable
fun PinPad(
    title: String,
    subtitle: String,
    error: String?,
    autoSubmitAt: Int = 0,
    showBiometric: Boolean = false,
    onBiometric: () -> Unit = {},
    onPin: (String) -> Unit,
) {
    var pin by remember(title) { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Outlined.Lock, null,
            Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(maxOf(4, pin.length)) { i ->
                Box(
                    Modifier.size(12.dp).clip(CircleShape)
                        .background(
                            if (i < pin.length) {
                                MaterialTheme.colorScheme.onBackground
                            } else {
                                MaterialTheme.colorScheme
                                    .surfaceVariant
                            },
                        )
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant,
                            CircleShape,
                        ),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            error ?: " ",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(16.dp))
        val canConfirm = pin.length in 4..8
        fun submit() {
            if (!canConfirm) return
            val entered = pin
            pin = ""
            onPin(entered)
        }
        // Bottom row: backspace left of 0, minimal confirm right
        // of 0 (no full-width Continue button).
        val keys = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("del", "0", "ok"),
        )
        keys.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                row.forEach { key ->
                    Box(
                        Modifier.size(64.dp).clip(CircleShape)
                            .clickable(
                                enabled = key != "ok" || canConfirm,
                            ) {
                                when (key) {
                                    "del" -> pin = pin.dropLast(1)
                                    "ok" -> submit()
                                    else -> if (pin.length < 8) {
                                        pin += key
                                        if (autoSubmitAt > 0 &&
                                            pin.length >= autoSubmitAt
                                        ) {
                                            val entered = pin
                                            pin = ""
                                            onPin(entered)
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        when (key) {
                            "del" -> Icon(
                                Icons.Outlined.Backspace,
                                "Delete",
                                tint = MaterialTheme.colorScheme
                                    .onBackground,
                            )
                            "ok" -> Icon(
                                Icons.Outlined.Check,
                                "Confirm PIN",
                                tint = if (canConfirm) {
                                    MaterialTheme.colorScheme
                                        .onBackground
                                } else {
                                    MaterialTheme.colorScheme
                                        .onSurfaceVariant
                                        .copy(alpha = 0.35f)
                                },
                            )
                            else -> Text(
                                key,
                                style = MaterialTheme.typography
                                    .headlineSmall,
                                color = MaterialTheme.colorScheme
                                    .onBackground,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (showBiometric) {
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .clickable { onBiometric() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Fingerprint,
                    "Biometric unlock",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Full-screen unlock gate. PIN length is unknown (4-8), so submit is
 * the confirm key right of 0; a correct PIN unlocks, a wrong one
 * shows an error and counts toward the lockout.
 */
@Composable
fun AppLockGate(
    utilityId: String? = null,
    onUnlocked: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val cfg = remember { AppLockStore.config(context) }
    val useBio = cfg.biometric && AppLockStore.biometricAvailable(context)

    fun tryBiometric() {
        promptBiometric(context, "Unlock Sitra") { ok ->
            if (ok) onUnlocked()
        }
    }
    LaunchedEffect(Unit) { if (useBio) tryBiometric() }

    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        PinPad(
            title = if (utilityId == null) {
                "Sitra is locked"
            } else {
                "Utility locked"
            },
            subtitle = "Enter your PIN",
            error = error,
            showBiometric = useBio,
            onBiometric = { tryBiometric() },
        ) { pin ->
            if (checking) return@PinPad
            checking = true
            scope.launch {
                val waitMs = AppLockStore.lockoutRemainingMs(context)
                if (waitMs > 0) {
                    error = "Too many attempts. Wait " +
                        "${(waitMs + 999) / 1000}s."
                    checking = false
                    return@launch
                }
                val ok = withContext(Dispatchers.Default) {
                    AppLockStore.verifyPin(context, pin)
                }
                checking = false
                if (ok) {
                    error = null
                    onUnlocked()
                } else {
                    error = "Wrong PIN"
                }
            }
        }
    }
}

/** Gate one utility page when its per-utility lock is on. */
@Composable
fun UtilityLockGate(
    utilityId: String,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var unlocked by remember(utilityId) {
        mutableStateOf(AppLockSession.utilityUnlocked(utilityId))
    }
    val cfg = remember(utilityId) { AppLockStore.config(context) }
    if (!cfg.enabled || utilityId !in cfg.lockedUtilities || unlocked) {
        content()
    } else {
        AppLockGate(utilityId = utilityId) {
            AppLockSession.markUtilityUnlocked(utilityId)
            unlocked = true
        }
    }
}

private val LOCK_TIMEOUTS = listOf(
    0 to "Immediately",
    30 to "After 30 seconds",
    60 to "After 1 minute",
    300 to "After 5 minutes",
    -1 to "Only on app start",
)

private val LOCKABLE_UTILITIES = listOf(
    "browser" to "Browser",
    "downloader" to "Downloader",
    "telegram" to "Telegram",
    "cloudflare" to "Cloudflare",
    "ai" to "AI",
    "github" to "GitHub",
    "email" to "Email",
    "speedtest" to "Speed test",
    "qr" to "QR share",
)

/** Settings section: PIN setup/change, biometric, timeout, utilities. */
@Composable
fun AppLockSection(vm: GNetViewModel, settings: GNetSettings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cfg by remember { mutableStateOf(AppLockStore.config(context)) }
    fun refresh() { cfg = AppLockStore.config(context) }
    // setup stage: 0 closed, 1 enter new, 2 confirm, 3 verify current
    // (before change/disable), 4 enter replacement after verify.
    var stage by remember { mutableIntStateOf(0) }
    var firstPin by remember { mutableStateOf("") }
    var pendingDisable by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    SectionLabel("App lock")
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "PIN lock",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "App lock",
                    "Locks Sitra on start and after the chosen " +
                        "time in background. The PIN is stored as " +
                        "a salted PBKDF2 hash encrypted with an " +
                        "Android KeyStore key; it is never in " +
                        "config export. There is no recovery: " +
                        "forgetting the PIN means clearing app " +
                        "data. The VPN keeps running while locked.",
                )
            }
            if (!cfg.hasPin) {
                Text(
                    "No PIN set.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = { stage = 1; error = null },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Set PIN") }
            } else {
                SwitchRow(
                    "Lock on start / background",
                    "Require the PIN (or biometric) to open Sitra.",
                    cfg.enabled,
                ) { v ->
                    AppLockStore.setEnabled(context, v)
                    if (!v) AppLockSession.unlockAll()
                    refresh()
                }
                val bioAvailable =
                    AppLockStore.biometricAvailable(context)
                SwitchRow(
                    "Biometric unlock",
                    if (bioAvailable) {
                        "Fingerprint or face instead of the PIN."
                    } else {
                        "Not available on this device."
                    },
                    cfg.biometric && bioAvailable,
                ) { v ->
                    if (v && bioAvailable) {
                        promptBiometric(
                            context, "Confirm biometric",
                        ) { ok ->
                            if (ok) {
                                AppLockStore.setBiometric(
                                    context, true,
                                )
                                refresh()
                            } else {
                                notice =
                                    "Biometric not confirmed."
                            }
                        }
                    } else {
                        AppLockStore.setBiometric(context, false)
                        refresh()
                    }
                }
                Text(
                    "Relock",
                    style = MaterialTheme.typography.bodyLarge,
                )
                LOCK_TIMEOUTS.forEach { (sec, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            AppLockStore.setTimeoutSec(context, sec)
                            refresh()
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        if (cfg.timeoutSec == sec) {
                            Text(
                                "Selected",
                                style = MaterialTheme.typography
                                    .labelSmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                    }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Text(
                    "Lock these utilities",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    "Ask again when opening, even while Sitra " +
                        "itself is unlocked. Needs the PIN lock on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LOCKABLE_UTILITIES.forEach { (id, label) ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = id in cfg.lockedUtilities,
                            onCheckedChange = { v ->
                                AppLockStore.setUtilityLocked(
                                    context, id, v,
                                )
                                refresh()
                            },
                        )
                    }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            pendingDisable = false
                            stage = 3
                            error = null
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Change PIN") }
                    OutlinedButton(
                        onClick = {
                            pendingDisable = true
                            stage = 3
                            error = null
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Remove PIN") }
                }
            }
            notice?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (stage != 0) {
        // Full-screen dialog over Settings for PIN entry (a
        // fillMaxSize box inside the scrolling Settings column
        // would be measured with infinite height).
        Dialog(
            onDismissRequest = { stage = 0; error = null },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
            ),
        ) {
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { stage = 0; error = null }) {
                        Text("Cancel")
                    }
                }
                val title = when (stage) {
                    1, 4 -> "Enter a new PIN"
                    2 -> "Confirm the PIN"
                    else -> "Enter current PIN"
                }
                PinPad(
                    title = title,
                    subtitle = "4 to 8 digits",
                    error = error,
                ) { pin ->
                    when (stage) {
                        1, 4 -> {
                            firstPin = pin
                            error = null
                            stage = 2
                        }
                        2 -> {
                            if (pin != firstPin) {
                                error = "PINs do not match"
                                stage = 1
                            } else {
                                scope.launch {
                                    withContext(Dispatchers.Default) {
                                        AppLockStore.setPin(
                                            context, pin,
                                        )
                                    }
                                    AppLockSession.unlockAll()
                                    notice = "PIN set."
                                    stage = 0
                                    refresh()
                                }
                            }
                        }
                        3 -> scope.launch {
                            val ok = withContext(Dispatchers.Default) {
                                AppLockStore.verifyPin(context, pin)
                            }
                            if (!ok) {
                                error = "Wrong PIN"
                            } else if (pendingDisable) {
                                AppLockStore.clearPin(context)
                                notice = "PIN removed."
                                stage = 0
                                refresh()
                            } else {
                                error = null
                                stage = 4
                            }
                        }
                    }
                }
            }
        }
        }
    }
    // Referenced so the section recomposes with settings changes
    // (theme etc.) like the rest of Settings.
    LaunchedEffect(settings.darkMode) { refresh() }
    LaunchedEffect(stage) {
        if (stage != 0) delay(1) // no-op: keeps overlay state local
    }
}
