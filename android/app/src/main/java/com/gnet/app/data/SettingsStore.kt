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
import kotlinx.coroutines.flow.map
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

    // distinct on the raw stored strings: unrelated DataStore writes
    // (traffic totals flush every ~2s while connected) must not
    // re-parse JSON, re-decrypt the admin key, or recompose the UI.
    val settings: Flow<GNetSettings> = context.dataStore.data
        .map { prefs -> prefs[key] to prefs[adminKeyKey] }
        .distinctUntilChanged()
        .map { (raw, adminEnc) ->
            val base = if (raw.isNullOrBlank()) GNetSettings()
            else runCatching { GNetSettings.fromJson(JSONObject(raw)) }
                .getOrDefault(GNetSettings())
            val admin = adminEnc?.let { decrypt(it) } ?: base.adminKey
            base.copy(adminKey = admin)
        }
        .distinctUntilChanged()

    suspend fun save(settings: GNetSettings) {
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
    }
}
