package com.gnet.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore(name = "gnet_settings")

/**
 * Settings persisted split in DataStore:
 *
 * - Hot/plain (`settings_json`): everything the UI and startup paths
 *   read constantly — mode, ports, SNI pool, outbound labels/rules,
 *   theme, toggles — with every secret field blanked out.
 * - Secrets (`secrets_enc`): one JSON blob {authKey, adminKey,
 *   upstreamSocks, inlineJson per outbound id}, encrypted with an
 *   AndroidKeyStore AES-GCM key. Decrypted lazily: only a full
 *   [settings] collect touches it, the plaintext result is cached
 *   process-wide keyed by the exact stored strings, so tab switches
 *   and new collectors (widget, tile, services) never re-parse or
 *   re-decrypt unchanged settings. Hot-only readers ([vpnMode],
 *   [pythonPreloadEnabled]) never decrypt at all.
 *
 * Migration: pre-split installs keep secrets inside `settings_json`
 * (and the admin key in its own `admin_key_enc`). Those are read
 * as-is, then rewritten split in one atomic DataStore edit (hot
 * stripped + secrets_enc written + legacy admin key removed); if
 * that write fails the legacy copy is still intact and migration
 * retries on a later collect. Config export still carries authKey
 * via [GNetSettings.toJson] — only the at-rest copy is split, and
 * adminKey stays out of export as before.
 */
class SettingsStore(private val context: Context) {

    private val key = stringPreferencesKey("settings_json")
    private val secretsKey = stringPreferencesKey("secrets_enc")
    // Legacy (pre-split) admin key location; read until migrated,
    // removed by the migration/save that writes secrets_enc.
    private val adminKeyKey = stringPreferencesKey("admin_key_enc")
    // Lifetime traffic totals live in their own keys, outside the
    // settings JSON: config export/import and settings saves must
    // never reset or clobber the cumulative counters.
    private val totalBytesUpKey = longPreferencesKey("total_bytes_up")
    private val totalBytesDownKey = longPreferencesKey("total_bytes_down")
    // Per-utility "Use Sitra" switches live in their own key, NOT in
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
    // re-parse JSON, re-decrypt secrets, or recompose the UI. The
    // process-wide cache additionally makes a *new* collector (tab
    // switch remount, widget/tile/service read) reuse the last
    // parsed+decrypted value instead of redoing that work.
    val settings: Flow<GNetSettings> = context.dataStore.data
        .map { prefs ->
            Stored(
                prefs[key], prefs[secretsKey], prefs[adminKeyKey],
                prefs[utilityUseGnetKey],
            )
        }
        .distinctUntilChanged()
        .map { stored -> resolve(stored) }
        .distinctUntilChanged()

    private data class Stored(
        val raw: String?,
        val secretsEnc: String?,
        val adminEnc: String?,
        val utilityRaw: String?,
    )

    private fun resolve(stored: Stored): GNetSettings {
        cached?.let { (cacheKey, value) ->
            if (cacheKey == stored) return value
        }
        val base = if (stored.raw.isNullOrBlank()) GNetSettings()
        else runCatching {
            GNetSettings.fromJson(JSONObject(stored.raw))
        }.getOrDefault(GNetSettings())
        val secrets = stored.secretsEnc?.let { enc ->
            decrypt(enc)?.let { plain ->
                runCatching { JSONObject(plain) }.getOrNull()
            }.also {
                if (it == null) {
                    // Key invalidated / corrupt blob: surface it,
                    // never silently pretend secrets are empty.
                    LogStore.log(
                        "settings",
                        "secrets decrypt failed; re-enter auth/admin keys",
                    )
                }
            }
        }
        val legacyAdmin = if (secrets == null) {
            stored.adminEnc?.let { decrypt(it) }
        } else {
            null
        }
        val inline = secrets?.optJSONObject("inlineJson")
        val merged = base.copy(
            // Encrypted blob wins; legacy plaintext in the hot JSON
            // (pre-migration) is the fallback, never the reverse.
            authKey = secrets?.optString("authKey")
                ?.takeIf { it.isNotEmpty() } ?: base.authKey,
            adminKey = secrets?.optString("adminKey")
                ?.takeIf { it.isNotEmpty() }
                ?: legacyAdmin ?: base.adminKey,
            upstreamSocks = secrets?.optString("upstreamSocks")
                ?.takeIf { it.isNotEmpty() } ?: base.upstreamSocks,
            outbounds = base.outbounds.map { o ->
                val secretInline = inline?.optString(o.id)
                    ?.takeIf { it.isNotEmpty() }
                if (secretInline != null) {
                    o.copy(inlineJson = secretInline)
                } else {
                    o
                }
            },
            // A switch toggled this session is authoritative over
            // every snapshot, including one generated before the
            // toggle but delivered after it; otherwise the stored
            // key wins over the legacy JSON copy.
            utilityUseGnet = lastUtilityUseGnet
                ?: parseUtilityUseGnet(stored.utilityRaw)
                ?: base.utilityUseGnet,
        )
        cached = stored to merged
        // Pre-split data on disk: rewrite it split, off this
        // collector's thread, exactly once per process attempt.
        val hasLegacySecrets = base.authKey.isNotEmpty() ||
            base.adminKey.isNotEmpty() ||
            base.upstreamSocks.isNotEmpty() ||
            base.outbounds.any { !it.inlineJson.isNullOrEmpty() } ||
            stored.adminEnc != null
        if (stored.secretsEnc == null && hasLegacySecrets) {
            scheduleMigration(merged)
        }
        return merged
    }

    private fun scheduleMigration(merged: GNetSettings) {
        if (!migrationStarted.compareAndSet(false, true)) return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                context.dataStore.edit { prefs ->
                    // Someone already split it (concurrent save):
                    // their newer write wins, do nothing.
                    if (prefs[secretsKey] != null) return@edit
                    val (hot, secretsEnc) = split(merged)
                    prefs[key] = hot
                    prefs[secretsKey] = secretsEnc
                    prefs.remove(adminKeyKey)
                }
                LogStore.log("settings", "secrets split migration done")
            }.onFailure {
                // Legacy copy untouched; allow a later collect to
                // retry instead of wedging on the guard forever.
                migrationStarted.set(false)
                LogStore.log(
                    "settings", "secrets migration failed: ${it.message}",
                )
            }
        }
    }

    /** Hot JSON (secrets blanked) + encrypted secrets blob. */
    private fun split(settings: GNetSettings): Pair<String, String> {
        val hot = settings.copy(
            authKey = "",
            adminKey = "",
            upstreamSocks = "",
            outbounds = settings.outbounds.map {
                it.copy(inlineJson = null)
            },
        ).toJson().toString()
        val secretsPlain = JSONObject().apply {
            put("authKey", settings.authKey)
            put("adminKey", settings.adminKey)
            put("upstreamSocks", settings.upstreamSocks)
            put("inlineJson", JSONObject().apply {
                settings.outbounds.forEach { o ->
                    o.inlineJson?.takeIf { it.isNotEmpty() }
                        ?.let { put(o.id, it) }
                }
            })
        }.toString()
        // Reuse the last ciphertext when secrets are unchanged:
        // debounced UI saves (theme, toggles) must not pay a
        // KeyStore encrypt each time.
        val enc = if (secretsPlain == lastSecretsPlain &&
            lastSecretsEnc != null
        ) {
            lastSecretsEnc!!
        } else {
            encrypt(secretsPlain).also {
                lastSecretsPlain = secretsPlain
                lastSecretsEnc = it
            }
        }
        return hot to enc
    }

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
     * Persist one utility's "Use Sitra" switch immediately and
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
        val (hot, secretsEnc) = split(settings)
        var utilityRaw: String? = null
        context.dataStore.edit { prefs ->
            prefs[key] = hot
            prefs[secretsKey] = secretsEnc
            prefs.remove(adminKeyKey)
            utilityRaw = prefs[utilityUseGnetKey]
        }
        // Seed the cache with exactly what was just written so the
        // resulting flow emission (and any tab switch after it)
        // reuses this value instead of re-parsing/re-decrypting.
        cached = Stored(hot, secretsEnc, null, utilityRaw) to
            settings.copy(
                utilityUseGnet = lastUtilityUseGnet
                    ?: parseUtilityUseGnet(utilityRaw)
                    ?: settings.utilityUseGnet,
            )
    }

    // ── Hot-only reads (no secrets decrypt) ──────────────────────────

    private suspend fun hotJson(): JSONObject? {
        val raw = context.dataStore.data.first()[key]
        if (raw.isNullOrBlank()) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    /** QS tile/widget: only the mode is needed to toggle. */
    suspend fun vpnMode(): Boolean =
        hotJson()?.optBoolean("vpnMode", true) ?: true

    /** App start: decide Python preload without touching secrets. */
    suspend fun pythonPreloadEnabled(): Boolean =
        hotJson()?.optBoolean("pythonPreload", true) ?: true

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
        // Same alias as the legacy admin-key encryption, so a
        // pre-split admin_key_enc stays decryptable during migration.
        private const val KEY_ALIAS = "gnet_admin_key"

        // Shared by every SettingsStore in this process (UI,
        // services): the switch map as last explicitly toggled or
        // imported this session; null until the first toggle, when
        // the stored key / legacy JSON is authoritative.
        @Volatile
        private var lastUtilityUseGnet: Map<String, Boolean>? = null
        private val utilityMutex = Mutex()

        // Last resolved settings, keyed by the exact stored strings
        // they came from. Any real change changes a string and
        // misses; tab switches / new collectors hit.
        @Volatile
        private var cached: Pair<Stored, GNetSettings>? = null

        // Last secrets plaintext/ciphertext pair, so a save whose
        // secrets did not change reuses the ciphertext verbatim.
        @Volatile private var lastSecretsPlain: String? = null
        @Volatile private var lastSecretsEnc: String? = null

        private val migrationStarted = AtomicBoolean(false)
    }
}
