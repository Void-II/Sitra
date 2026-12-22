package com.gnet.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore(name = "gnet_settings")

/**
 * Settings persisted as one JSON document in DataStore — makes
 * import/export trivial and schema evolution painless.
 *
 * The admin key is the exception: it is stored separately, encrypted with
 * an AndroidKeyStore AES-GCM key (app-private, hardware-backed where
 * available), and never included in config export.
 */
class SettingsStore(private val context: Context) {

    private val key = stringPreferencesKey("settings_json")
    private val adminKeyKey = stringPreferencesKey("admin_key_enc")
    // Lifetime traffic totals live in their own keys, outside the
    // settings JSON: config export/import and settings saves must
    // never reset or clobber the cumulative counters.
    private val totalBytesUpKey = longPreferencesKey("total_bytes_up")
    private val totalBytesDownKey = longPreferencesKey("total_bytes_down")
    // Per-utility "Use G-net" switches live in their own key, NOT in
    // the settings JSON: whole-settings saves are debounced snapshots
    // taken from UI state, so a stale snapshot (or a stale flow
    // emission landing after the UI's edit-guard window) could
    // silently flip a switch back on. save() never writes this key;
    // only setUtilityUseGnet() does, atomically. The copy inside the
    // settings JSON is legacy/export only and is ignored once this
    // key exists.
    private val utilityUseGnetKey =
        stringPreferencesKey("utility_use_gnet_json")

    // distinct on the raw stored strings: unrelated DataStore writes
    // (traffic totals flush every ~2s while connected) must not
    // re-parse JSON, re-decrypt the admin key, or recompose the UI.
    val settings: Flow<GNetSettings> = context.dataStore.data
        .map { prefs ->
            Triple(prefs[key], prefs[adminKeyKey], prefs[utilityUseGnetKey])
        }
        .distinctUntilChanged()
        .map { (raw, adminEnc, utilityRaw) ->
            val base = if (raw.isNullOrBlank()) GNetSettings()
            else runCatching { GNetSettings.fromJson(JSONObject(raw)) }
                .getOrDefault(GNetSettings())
            val admin = adminEnc?.let { decrypt(it) } ?: base.adminKey
            // A switch toggled this session is authoritative over
            // every snapshot, including one generated before the
            // toggle but delivered after it; otherwise the stored
            // key wins over the legacy JSON copy.
            val utility = lastUtilityUseGnet
                ?: parseUtilityUseGnet(utilityRaw)
                ?: base.utilityUseGnet
            base.copy(adminKey = admin, utilityUseGnet = utility)
        }
        .distinctUntilChanged()

    private fun parseUtilityUseGnet(
        raw: String?,
    ): Map<String, Boolean>? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence()
                .map { it to obj.optBoolean(it, true) }
                .toMap()
        }.getOrNull()
    }

    /**
     * Persist one utility's "Use G-net" switch immediately and
     * atomically (read-modify-write of just its own key), instead of
     * waiting for the debounced whole-settings save. The in-process
     * copy is updated first so no in-flight settings snapshot can
     * flip the switch back before the write lands.
     */
    suspend fun setUtilityUseGnet(utility: String, value: Boolean) {
        utilityMutex.withLock {
            val current = lastUtilityUseGnet ?: run {
                val prefs = context.dataStore.data.first()
                parseUtilityUseGnet(prefs[utilityUseGnetKey])
                    ?: prefs[key]?.takeIf { it.isNotBlank() }
                        ?.let {
                            runCatching {
                                GNetSettings.fromJson(JSONObject(it))
                                    .utilityUseGnet
                            }.getOrNull()
                        }
                    ?: emptyMap()
            }
            val updated = current + (utility to value)
            lastUtilityUseGnet = updated
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[utilityUseGnetKey] =
                        JSONObject(updated).toString()
                }
            }.onFailure {
                lastUtilityUseGnet = current
                throw it
            }
        }
    }

    suspend fun save(settings: GNetSettings) {
        // Deliberately does not touch utilityUseGnetKey: a debounced
        // snapshot must never revert a switch (see above).
        context.dataStore.edit { prefs ->
            prefs[key] = settings.toJson().toString()
            if (settings.adminKey.isBlank()) prefs.remove(adminKeyKey)
            else prefs[adminKeyKey] = encrypt(settings.adminKey)
        }
    }

    /** Persisted lifetime traffic totals (see TrafficTotalsStore). */
    val trafficTotals: Flow<LifetimeTraffic> =
        context.dataStore.data.map { prefs ->
            LifetimeTraffic(
                up = prefs[totalBytesUpKey] ?: 0L,
                down = prefs[totalBytesDownKey] ?: 0L,
            )
        }.distinctUntilChanged()

    /**
     * Atomically add traffic deltas to the persisted lifetime totals
     * and return the new totals. DataStore [edit] is serialized, so
     * concurrent flushes cannot lose an increment.
     */
    suspend fun addTrafficTotals(
        upDelta: Long,
        downDelta: Long,
    ): LifetimeTraffic {
        var result = LifetimeTraffic()
        context.dataStore.edit { prefs ->
            val up = (prefs[totalBytesUpKey] ?: 0L) +
                upDelta.coerceAtLeast(0)
            val down = (prefs[totalBytesDownKey] ?: 0L) +
                downDelta.coerceAtLeast(0)
            prefs[totalBytesUpKey] = up
            prefs[totalBytesDownKey] = down
            result = LifetimeTraffic(up = up, down = down)
        }
        return result
    }

    /** Zero the persisted lifetime traffic totals (VPN card reset). */
    suspend fun resetTrafficTotals() {
        context.dataStore.edit { prefs ->
            prefs[totalBytesUpKey] = 0L
            prefs[totalBytesDownKey] = 0L
        }
    }

    suspend fun importJson(raw: String): GNetSettings {
        val parsed = GNetSettings.fromJson(JSONObject(raw))
        save(parsed)
        // An explicit import is the one whole-settings write that
        // also replaces the switches.
        utilityMutex.withLock {
            lastUtilityUseGnet = parsed.utilityUseGnet
            context.dataStore.edit { prefs ->
                prefs[utilityUseGnetKey] =
                    JSONObject(parsed.utilityUseGnet).toString()
            }
        }
        return parsed
    }

    // ── AndroidKeyStore AES-GCM ──────────────────────────────────────────

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = runCatching {
        val (ivB64, ctB64) = stored.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, secretKey(),
            GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)),
        )
        String(
            cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP)),
            Charsets.UTF_8,
        )
    }.getOrNull()

    companion object {
        private const val KEY_ALIAS = "gnet_admin_key"

        // Shared by every SettingsStore in this process (UI,
        // services): the switch map as last explicitly toggled or
        // imported this session; null until the first toggle, when
        // the stored key / legacy JSON is authoritative.
        @Volatile
        private var lastUtilityUseGnet: Map<String, Boolean>? = null
        private val utilityMutex = Mutex()
    }
}
