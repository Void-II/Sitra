package com.gnet.app.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.gnet.app.download.DownloadPrefs
import com.gnet.app.download.DownloadStore
import com.gnet.app.download.PipelineConfig
import com.gnet.app.telegram.TelegramCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Full password-encrypted backup / restore (`.sitra-backup`).
 *
 * Everything that makes this install *yours* is decrypted from its
 * AndroidKeyStore wrapping, gathered into one JSON document, gzipped,
 * and encrypted under a key derived from the user's backup password
 * (PBKDF2-HMAC-SHA256, 600k iterations, AES-256-GCM; see
 * [BackupCrypto] for the byte format). The file is therefore portable
 * across devices/installs, unlike the KeyStore blobs. On restore the
 * whole file is decrypted and fully parsed/validated *before* anything
 * is written, then each secret is re-encrypted with this device's
 * AndroidKeyStore keys by the owning store's normal save path.
 *
 * Included:
 *  - Settings (DataStore `gnet_settings`): deployments + labels,
 *    AUTH_KEY, admin key (decrypted), worker URL, outbounds +
 *    selection + inline outbounds, domain rules, fronting groups,
 *    SNI pool/pin, ports, theme/accent, per-utility "Use Sitra"
 *    switches, lifetime traffic totals.
 *  - Utility accounts (decrypted): Cloudflare tokens, Telegram
 *    accounts (session string + api_id/api_hash + phone) and the
 *    active selection, Email accounts (script URL + AUTH_KEY),
 *    GitHub tokens, Groq API keys + pinned index.
 *  - Telegram legacy slot: api pair/phone (decrypted), active
 *    session, ghost mode.
 *  - Plain SharedPreferences, typed and verbatim: `gnet_ai`
 *    (chat history, prefs, usage ledgers, model caches),
 *    `gnet_browser` (bookmarks, history, shortcuts, saved tabs/
 *    session, engine, desktop mode, request log), `gnet_email`
 *    (last label/query/thread + compose draft), `gnet_quota`,
 *    `gnet_site_stats`, `gnet_telegram` non-secret keys.
 *  - Downloader: prefs + pipeline config (PAT + passphrase,
 *    decrypted).
 *  - The per-user CA (`filesDir/ca/ca.crt` + `ca.key`) when both
 *    files exist, so the already-installed trust anchor keeps
 *    working after a restore. Validated as a matching cert/key
 *    pair before it is written.
 *
 * Excluded (regenerable caches / payloads, by design):
 *  - `filesDir/telegram_cache/` (dialogs, messages, media,
 *    avatars), `filesDir/email-cache/` (mail bodies),
 *    `gnet_github` repo/explore caches, `cacheDir/ai*` files,
 *    WebView cookies/storage, in-memory logs/stats.
 *  - Download jobs and their payload files (`.part`, parts, `.out`):
 *    a job without its bytes cannot resume honestly. Pipeline
 *    config is included, so jobs can be re-created.
 *  - AndroidKeyStore keys themselves (non-exportable by design);
 *    restored secrets are re-wrapped under fresh/device keys.
 *
 * Restore replaces: every section present in the backup overwrites
 * the current one wholesale (a prefs file present but empty clears
 * that file). Sections absent from an older backup are left alone;
 * a backup without a CA never deletes the current CA. Caches are
 * not deleted (they are keyed by the restored account ids).
 *
 * After a restore the caller should restart the app (or at least
 * stop the proxy/VPN and utilities): QuotaStore/SiteStats/
 * TelegramManager keep in-memory copies, the CA manager caches the
 * old cert/key, and TrafficTotalsStore may flush pending deltas
 * over the restored totals. [BackupResult.restartRecommended] is
 * always true after an import.
 *
 * Passwords are [CharArray] so callers can wipe them; this object
 * never retains or logs the password or any secret value. Counts
 * only are logged.
 */
object BackupManager {

    const val FILE_EXTENSION = "sitra-backup"
    const val MIME_TYPE = "application/octet-stream"
    const val MIN_PASSWORD_LENGTH = 8

    private const val PAYLOAD_FORMAT = "sitra-backup"
    private const val PAYLOAD_VERSION = 1
    private const val MAX_FILE_BYTES = 64L * 1024 * 1024
    private const val MAX_PAYLOAD_BYTES = 64 * 1024 * 1024
    private const val MAX_ACCOUNTS = 200
    private const val MAX_PREF_ENTRIES = 5_000
    private const val MAX_STRING_CHARS = 8 * 1024 * 1024

    /** Plain prefs files captured verbatim (typed). Encrypted blobs
     *  (`gnet_utilities`, telegram `*_enc`) are handled via their
     *  decrypted sections instead, and `gnet_github` is cache-only. */
    private val PREF_FILES = listOf(
        "gnet_ai", "gnet_browser", "gnet_email",
        "gnet_quota", "gnet_site_stats", "gnet_telegram",
    )
    private val PREF_EXCLUDED_KEYS = mapOf(
        "gnet_telegram" to setOf("api_hash_enc", "session_enc"),
    )

    class BackupException(
        message: String,
        val wrongPassword: Boolean = false,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    /** What a backup contains; shown before the user confirms a
     *  destructive restore. Contains no secret values. */
    data class BackupInfo(
        val createdAtMs: Long,
        val appVersion: String,
        val deployments: Int,
        val outbounds: Int,
        val cfAccounts: Int,
        val tgAccounts: Int,
        val mailAccounts: Int,
        val ghAccounts: Int,
        val groqKeys: Int,
        val aiHistoryMessages: Int,
        val browserBookmarks: Int,
        val browserHistory: Int,
        val hasCa: Boolean,
        val hasPipeline: Boolean,
        val sections: List<String>,
    ) {
        fun summary(): String = buildString {
            append("$deployments deployment(s), $outbounds outbound(s)\n")
            append(
                "$cfAccounts Cloudflare, $tgAccounts Telegram, " +
                    "$mailAccounts Email, $ghAccounts GitHub account(s), " +
                    "$groqKeys Groq key(s)\n",
            )
            append(
                "$aiHistoryMessages AI message(s), " +
                    "$browserBookmarks bookmark(s), " +
                    "$browserHistory history entr" +
                    (if (browserHistory == 1) "y" else "ies"),
            )
            if (hasCa) append("\nIncludes the CA certificate + key")
            if (hasPipeline) append("\nIncludes downloader pipeline config")
        }
    }

    data class BackupResult(
        val info: BackupInfo,
        val fileBytes: Long,
        val restartRecommended: Boolean = false,
        val warnings: List<String> = emptyList(),
    )

    // ── Public API (SAF Uri) ─────────────────────────────────────────

    /** Suggested file name for the CreateDocument launcher. */
    fun suggestedFileName(nowMs: Long = System.currentTimeMillis()): String {
        val fmt = java.text.SimpleDateFormat(
            "yyyyMMdd-HHmm", java.util.Locale.US,
        )
        return "sitra-backup-${fmt.format(java.util.Date(nowMs))}" +
            ".$FILE_EXTENSION"
    }

    suspend fun exportBackup(
        context: Context,
        uri: Uri,
        password: CharArray,
    ): BackupResult = withContext(Dispatchers.IO) {
        if (password.size < MIN_PASSWORD_LENGTH) {
            throw BackupException(
                "Password must be at least $MIN_PASSWORD_LENGTH characters",
            )
        }
        val (payload, warnings) = buildPayload(context.applicationContext)
        val plain = gzip(payload.toString().toByteArray(Charsets.UTF_8))
        val sealed = BackupCrypto.encrypt(plain, password)
        val out = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw BackupException("Cannot open the chosen file for writing")
        out.use { it.write(sealed) }
        val info = infoOf(parsePayload(payload))
        LogStore.log(
            "backup",
            "exported ${sealed.size} bytes " +
                "(${info.deployments} deployments, " +
                "${info.cfAccounts + info.tgAccounts + info.mailAccounts + info.ghAccounts} accounts)",
        )
        BackupResult(info, sealed.size.toLong(), warnings = warnings)
    }

    /** Decrypt + validate only; writes nothing. Use to show the
     *  confirm-replace dialog (and to fail early on a wrong
     *  password) before calling [importBackup]. */
    suspend fun inspectBackup(
        context: Context,
        uri: Uri,
        password: CharArray,
    ): BackupInfo = withContext(Dispatchers.IO) {
        infoOf(readAndParse(context, uri, password))
    }

    /**
     * Restore, replacing current data. The file is fully decrypted
     * and validated before the first write; a wrong password or a
     * corrupt/foreign file therefore changes nothing.
     */
    suspend fun importBackup(
        context: Context,
        uri: Uri,
        password: CharArray,
    ): BackupResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val parsed = readAndParse(app, uri, password)
        val warnings = applyParsed(app, parsed)
        val info = infoOf(parsed)
        LogStore.log(
            "backup",
            "restored backup from ${info.createdAtMs} " +
                "(${info.deployments} deployments, " +
                "${info.cfAccounts + info.tgAccounts + info.mailAccounts + info.ghAccounts} accounts, " +
                "ca=${info.hasCa})",
        )
        BackupResult(
            info = info,
            fileBytes = -1,
            restartRecommended = true,
            warnings = warnings,
        )
    }

    // ── Gather ───────────────────────────────────────────────────────

    private suspend fun buildPayload(
        context: Context,
    ): Pair<JSONObject, List<String>> {
        val warnings = mutableListOf<String>()
        val store = SettingsStore(context)
        val settings = store.settings.first()
        val totals = store.trafficTotals.first()
        val accounts = UtilityAccounts.load(context)
        val tgCreds = TelegramCredentials.load(context)
        val downloads = DownloadStore(context)

        val settingsJson = settings.toJson().apply {
            // toJson() deliberately omits the admin key; the backup
            // is password-encrypted as a whole, so it belongs here.
            put("adminKey", settings.adminKey)
        }

        val prefsJson = JSONObject()
        for (name in PREF_FILES) {
            prefsJson.put(name, prefsToJson(context, name))
        }

        val caJson = readCa(context, warnings)

        val payload = JSONObject().apply {
            put("format", PAYLOAD_FORMAT)
            put("version", PAYLOAD_VERSION)
            put("createdAtMs", System.currentTimeMillis())
            put("appVersion", appVersion(context))
            put("settings", settingsJson)
            put(
                "trafficTotals", JSONObject()
                    .put("up", totals.up).put("down", totals.down),
            )
            put("utilityAccounts", accountsToJson(accounts))
            put(
                "telegramLegacy", JSONObject()
                    .put("apiId", tgCreds.apiId)
                    .put("apiHash", tgCreds.apiHash)
                    .put("phone", tgCreds.phone)
                    .put("session", accounts.activeTg?.session ?: ""),
            )
            put("prefs", prefsJson)
            put(
                "downloads", JSONObject()
                    .put("prefs", downloads.loadPrefs().toJson())
                    .put("pipeline", downloads.loadPipeline().toJson()),
            )
            caJson?.let { put("ca", it) }
        }
        return payload to warnings
    }

    private fun appVersion(context: Context): String = runCatching {
        context.packageManager
            .getPackageInfo(context.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun accountsToJson(s: UtilityAccounts.State): JSONObject =
        JSONObject().apply {
            put("activeCf", s.activeCfId)
            put("activeTg", s.activeTgId)
            put("activeMail", s.activeMailId)
            put("activeGh", s.activeGhId)
            put("groqPinned", s.groqPinned)
            put("groq", JSONArray(s.groqKeys))
            put("cf", JSONArray().apply {
                s.cfAccounts.forEach { a ->
                    put(JSONObject()
                        .put("id", a.id).put("name", a.name)
                        .put("token", a.token)
                        .put("accountId", a.accountId))
                }
            })
            put("tg", JSONArray().apply {
                s.tgAccounts.forEach { a ->
                    put(JSONObject()
                        .put("id", a.id).put("name", a.name)
                        .put("session", a.session)
                        .put("apiId", a.apiId)
                        .put("apiHash", a.apiHash)
                        .put("phone", a.phone))
                }
            })
            put("mail", JSONArray().apply {
                s.mailAccounts.forEach { a ->
                    put(JSONObject()
                        .put("id", a.id).put("name", a.name)
                        .put("scriptUrl", a.scriptUrl)
                        .put("authKey", a.authKey))
                }
            })
            put("gh", JSONArray().apply {
                s.ghAccounts.forEach { a ->
                    put(JSONObject()
                        .put("id", a.id).put("name", a.name)
                        .put("token", a.token)
                        .put("username", a.username)
                        .put("avatarUrl", a.avatarUrl))
                }
            })
        }

    /** Typed SharedPreferences capture: {key: {"t": type, "v": value}}
     *  with t in s/i/l/f/b/ss. Floats are stored as their raw int
     *  bits so they round-trip exactly. */
    private fun prefsToJson(context: Context, name: String): JSONObject {
        val excluded = PREF_EXCLUDED_KEYS[name] ?: emptySet()
        val all = context
            .getSharedPreferences(name, Context.MODE_PRIVATE).all
        val out = JSONObject()
        for ((key, value) in all) {
            if (key in excluded || value == null) continue
            val entry = when (value) {
                is String -> JSONObject().put("t", "s").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Float -> JSONObject().put("t", "f")
                    .put("v", value.toRawBits())
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                is Set<*> -> JSONObject().put("t", "ss").put(
                    "v",
                    JSONArray(value.filterIsInstance<String>().sorted()),
                )
                else -> continue
            }
            out.put(key, entry)
        }
        return out
    }

    private fun readCa(
        context: Context,
        warnings: MutableList<String>,
    ): JSONObject? {
        val dir = File(context.filesDir, "ca")
        val cert = File(dir, "ca.crt")
        val key = File(dir, "ca.key")
        if (!cert.exists() && !key.exists()) return null
        if (!cert.exists() || !key.exists()) {
            warnings += "CA files incomplete on this device; " +
                "CA was not included in the backup"
            return null
        }
        return runCatching {
            val certPem = cert.readText()
            val keyBytes = key.readBytes()
            validateCa(certPem, keyBytes) // fail export over a bad CA
            JSONObject()
                .put("certPem", certPem)
                .put(
                    "keyPkcs8B64",
                    Base64.encodeToString(keyBytes, Base64.NO_WRAP),
                )
        }.getOrElse {
            warnings += "CA could not be read (${it.message}); " +
                "CA was not included in the backup"
            null
        }
    }

    /** Parse cert + EC private key and prove they are a pair by
     *  signing a challenge and verifying with the cert's key. */
    private fun validateCa(certPem: String, keyPkcs8: ByteArray) {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(
                ByteArrayInputStream(certPem.toByteArray(Charsets.UTF_8)),
            ) as? X509Certificate
            ?: throw BackupException("CA certificate is not X.509")
        val priv = KeyFactory.getInstance("EC")
            .generatePrivate(PKCS8EncodedKeySpec(keyPkcs8))
        val challenge = "sitra-backup-ca-check".toByteArray(Charsets.UTF_8)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(priv); signer.update(challenge)
        val sig = signer.sign()
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(cert.publicKey); verifier.update(challenge)
        if (!verifier.verify(sig)) {
            throw BackupException("CA key does not match CA certificate")
        }
    }

    // ── Parse / validate (no writes) ─────────────────────────────────

    private class Parsed(
        val createdAtMs: Long,
        val appVersion: String,
        val settings: GNetSettings?,
        val trafficUp: Long?,
        val trafficDown: Long?,
        val accounts: UtilityAccounts.State?,
        val tgLegacy: TelegramCredentials.Creds?,
        val tgLegacySession: String,
        /** prefs file name -> validated entries; only allowlisted
         *  files, only files present in the backup. */
        val prefs: Map<String, Map<String, Any>>,
        val downloadPrefs: DownloadPrefs?,
        val pipeline: PipelineConfig?,
        val caCertPem: String?,
        val caKeyPkcs8: ByteArray?,
        val sections: List<String>,
    )

    private fun readAndParse(
        context: Context,
        uri: Uri,
        password: CharArray,
    ): Parsed {
        if (password.isEmpty()) {
            throw BackupException("Enter the backup password")
        }
        val input = context.contentResolver.openInputStream(uri)
            ?: throw BackupException("Cannot open the chosen file")
        val sealed = input.use { readLimited(it, MAX_FILE_BYTES) }
        val plain = try {
            BackupCrypto.decrypt(sealed, password)
        } catch (e: BackupCrypto.WrongPasswordOrCorrupt) {
            throw BackupException(
                "Wrong password, or this file is not a Sitra backup",
                wrongPassword = true, cause = e,
            )
        } catch (e: BackupCrypto.FormatException) {
            throw BackupException(e.message ?: "Not a Sitra backup", cause = e)
        }
        val jsonText = try {
            String(gunzip(plain), Charsets.UTF_8)
        } catch (e: Exception) {
            throw BackupException("Backup contents are corrupt", cause = e)
        }
        val root = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            throw BackupException("Backup contents are corrupt", cause = e)
        }
        return parsePayload(root)
    }

    private fun parsePayload(root: JSONObject): Parsed {
        if (root.optString("format") != PAYLOAD_FORMAT) {
            throw BackupException("Not a Sitra backup file")
        }
        val version = root.optInt("version", -1)
        if (version < 1 || version > PAYLOAD_VERSION) {
            throw BackupException(
                "Backup version $version is not supported by this app version",
            )
        }
        val sections = mutableListOf<String>()

        val settings = root.optJSONObject("settings")?.let {
            sections += "settings"
            runCatching { GNetSettings.fromJson(it) }.getOrElse { e ->
                throw BackupException("Settings in backup are invalid", cause = e)
            }
        }
        var trafficUp: Long? = null
        var trafficDown: Long? = null
        root.optJSONObject("trafficTotals")?.let {
            trafficUp = it.optLong("up", -1)
            trafficDown = it.optLong("down", -1)
            if (trafficUp!! < 0 || trafficDown!! < 0) {
                throw BackupException("Traffic totals in backup are invalid")
            }
            sections += "trafficTotals"
        }
        val accounts = root.optJSONObject("utilityAccounts")?.let {
            sections += "utilityAccounts"
            parseAccounts(it)
        }
        var tgLegacy: TelegramCredentials.Creds? = null
        var tgLegacySession = ""
        root.optJSONObject("telegramLegacy")?.let {
            sections += "telegramLegacy"
            tgLegacy = TelegramCredentials.Creds(
                apiId = checkedString(it, "apiId"),
                apiHash = checkedString(it, "apiHash"),
                phone = checkedString(it, "phone"),
            )
            tgLegacySession = checkedString(it, "session")
        }
        val prefs = mutableMapOf<String, Map<String, Any>>()
        root.optJSONObject("prefs")?.let { prefsRoot ->
            for (name in PREF_FILES) {
                val fileJson = prefsRoot.optJSONObject(name) ?: continue
                prefs[name] = parsePrefsFile(name, fileJson)
                sections += "prefs:$name"
            }
            // Unknown prefs files are ignored (forward compat),
            // never written to an arbitrary SharedPreferences name.
        }
        var downloadPrefs: DownloadPrefs? = null
        var pipeline: PipelineConfig? = null
        root.optJSONObject("downloads")?.let { d ->
            d.optJSONObject("prefs")?.let {
                downloadPrefs = DownloadPrefs.fromJson(it)
            }
            d.optJSONObject("pipeline")?.let {
                pipeline = PipelineConfig(
                    repo = checkedString(it, "repo"),
                    pat = checkedString(it, "pat"),
                    driveFolderId = checkedString(it, "driveFolderId"),
                    passphrase = checkedString(it, "passphrase"),
                )
            }
            if (downloadPrefs != null || pipeline != null) {
                sections += "downloads"
            }
        }
        var caCertPem: String? = null
        var caKey: ByteArray? = null
        root.optJSONObject("ca")?.let { ca ->
            val pem = checkedString(ca, "certPem")
            val keyB64 = checkedString(ca, "keyPkcs8B64")
            if (pem.isBlank() || keyB64.isBlank()) {
                throw BackupException("CA section in backup is incomplete")
            }
            caKey = try {
                Base64.decode(keyB64, Base64.NO_WRAP)
            } catch (e: Exception) {
                throw BackupException("CA key in backup is corrupt", cause = e)
            }
            try {
                validateCa(pem, caKey!!)
            } catch (e: BackupException) {
                throw e
            } catch (e: Exception) {
                throw BackupException("CA in backup is invalid", cause = e)
            }
            caCertPem = pem
            sections += "ca"
        }
        if (sections.isEmpty()) {
            throw BackupException("Backup contains no restorable sections")
        }
        return Parsed(
            createdAtMs = root.optLong("createdAtMs", 0),
            appVersion = root.optString("appVersion"),
            settings = settings,
            trafficUp = trafficUp,
            trafficDown = trafficDown,
            accounts = accounts,
            tgLegacy = tgLegacy,
            tgLegacySession = tgLegacySession,
            prefs = prefs,
            downloadPrefs = downloadPrefs,
            pipeline = pipeline,
            caCertPem = caCertPem,
            caKeyPkcs8 = caKey,
            sections = sections,
        )
    }

    private fun checkedString(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        val v = o.opt(key)
        if (v !is String) {
            throw BackupException("Backup field '$key' has the wrong type")
        }
        if (v.length > MAX_STRING_CHARS) {
            throw BackupException("Backup field '$key' is too large")
        }
        return v
    }

    private fun accountArray(
        o: JSONObject,
        key: String,
    ): List<JSONObject> {
        val arr = o.optJSONArray(key) ?: return emptyList()
        if (arr.length() > MAX_ACCOUNTS) {
            throw BackupException("Too many '$key' accounts in backup")
        }
        return List(arr.length()) { i ->
            arr.optJSONObject(i)
                ?: throw BackupException("Backup '$key' entry is invalid")
        }
    }

    private fun parseAccounts(o: JSONObject): UtilityAccounts.State {
        val groqArr = o.optJSONArray("groq")
        if (groqArr != null && groqArr.length() > MAX_ACCOUNTS) {
            throw BackupException("Too many Groq keys in backup")
        }
        return UtilityAccounts.State(
            cfAccounts = accountArray(o, "cf").map { a ->
                CfAccount(
                    id = checkedString(a, "id")
                        .ifBlank { java.util.UUID.randomUUID().toString() },
                    name = checkedString(a, "name"),
                    token = checkedString(a, "token"),
                    accountId = checkedString(a, "accountId"),
                )
            },
            activeCfId = checkedString(o, "activeCf"),
            tgAccounts = accountArray(o, "tg").map { a ->
                TgAccount(
                    id = checkedString(a, "id")
                        .ifBlank { java.util.UUID.randomUUID().toString() },
                    name = checkedString(a, "name"),
                    session = checkedString(a, "session"),
                    apiId = checkedString(a, "apiId"),
                    apiHash = checkedString(a, "apiHash"),
                    phone = checkedString(a, "phone"),
                )
            },
            activeTgId = checkedString(o, "activeTg"),
            groqKeys = if (groqArr == null) emptyList() else
                List(groqArr.length()) { i ->
                    val v = groqArr.opt(i)
                    if (v !is String || v.length > MAX_STRING_CHARS) {
                        throw BackupException("Groq key in backup is invalid")
                    }
                    v
                }.filter { it.isNotBlank() },
            groqPinned = o.optInt("groqPinned", -1),
            mailAccounts = accountArray(o, "mail").map { a ->
                MailAccount(
                    id = checkedString(a, "id")
                        .ifBlank { java.util.UUID.randomUUID().toString() },
                    name = checkedString(a, "name"),
                    scriptUrl = checkedString(a, "scriptUrl"),
                    authKey = checkedString(a, "authKey"),
                )
            },
            activeMailId = checkedString(o, "activeMail"),
            ghAccounts = accountArray(o, "gh").map { a ->
                GhAccount(
                    id = checkedString(a, "id")
                        .ifBlank { java.util.UUID.randomUUID().toString() },
                    name = checkedString(a, "name"),
                    token = checkedString(a, "token"),
                    username = checkedString(a, "username"),
                    avatarUrl = checkedString(a, "avatarUrl"),
                )
            },
            activeGhId = checkedString(o, "activeGh"),
        )
    }

    private fun parsePrefsFile(
        name: String,
        fileJson: JSONObject,
    ): Map<String, Any> {
        if (fileJson.length() > MAX_PREF_ENTRIES) {
            throw BackupException("Too many '$name' entries in backup")
        }
        val excluded = PREF_EXCLUDED_KEYS[name] ?: emptySet()
        val out = LinkedHashMap<String, Any>()
        for (key in fileJson.keys()) {
            if (key in excluded) continue
            val entry = fileJson.optJSONObject(key)
                ?: throw BackupException("Backup prefs entry '$key' is invalid")
            val value: Any = when (entry.optString("t")) {
                "s" -> checkedString(entry, "v")
                "i" -> entry.optInt("v")
                "l" -> entry.optLong("v")
                "f" -> Float.fromBits(entry.optInt("v"))
                "b" -> entry.optBoolean("v")
                "ss" -> {
                    val arr = entry.optJSONArray("v")
                        ?: throw BackupException(
                            "Backup prefs entry '$key' is invalid",
                        )
                    if (arr.length() > MAX_PREF_ENTRIES) {
                        throw BackupException(
                            "Backup prefs entry '$key' is too large",
                        )
                    }
                    List(arr.length()) { i ->
                        arr.optString(i).also {
                            if (it.length > MAX_STRING_CHARS) {
                                throw BackupException(
                                    "Backup prefs entry '$key' is too large",
                                )
                            }
                        }
                    }.toSet()
                }
                else -> throw BackupException(
                    "Backup prefs entry '$key' has an unknown type",
                )
            }
            out[key] = value
        }
        return out
    }

    // ── Apply (only after full validation) ───────────────────────────

    private suspend fun applyParsed(
        context: Context,
        p: Parsed,
    ): List<String> {
        val warnings = mutableListOf<String>()

        // Accounts first: TelegramCredentials.saveSession() below
        // migrates from UtilityAccounts, so the restored accounts
        // must already be in place (and re-encrypted by save()).
        p.accounts?.let { state ->
            var toSave = state
            if (toSave.tgAccounts.isEmpty() &&
                p.tgLegacySession.isNotBlank()
            ) {
                // Backup from a build with only the legacy slot.
                val account = TgAccount(
                    name = p.tgLegacy?.phone?.ifBlank { "Account 1" }
                        ?: "Account 1",
                    session = p.tgLegacySession,
                    apiId = p.tgLegacy?.apiId ?: "",
                    apiHash = p.tgLegacy?.apiHash ?: "",
                    phone = p.tgLegacy?.phone ?: "",
                )
                toSave = toSave.copy(
                    tgAccounts = listOf(account),
                    activeTgId = account.id,
                )
            }
            UtilityAccounts.save(context, toSave)
        }
        p.tgLegacy?.let { creds ->
            // save() re-encrypts apiHash with this device's key.
            // Note: a backup made before the user set their own pair
            // carries the built-in defaults, saved explicitly here;
            // behaviour is identical.
            TelegramCredentials.save(context, creds)
            val session = p.accounts?.activeTg?.session
                ?: p.tgLegacySession
            // Syncs the legacy session_enc slot (re-encrypted).
            // Only when accounts were restored or a session exists,
            // so a partial backup cannot blank a live session.
            if (p.accounts != null || session.isNotBlank()) {
                TelegramCredentials.saveSession(context, session)
            }
        }

        // Plain prefs: replace each file present in the backup.
        for ((name, entries) in p.prefs) {
            val editor = context
                .getSharedPreferences(name, Context.MODE_PRIVATE)
                .edit().clear()
            for ((key, value) in entries) {
                when (value) {
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Set<*> -> editor.putStringSet(
                        key,
                        value.filterIsInstance<String>().toSet(),
                    )
                }
            }
            if (!editor.commit()) {
                warnings += "Could not write '$name' preferences"
            }
        }
        // Telegram legacy secrets were written above into
        // gnet_telegram; the generic replace just cleared that file
        // (its *_enc keys are excluded from the backup). Re-apply
        // them so the encrypted slots survive the replace.
        if (p.prefs.containsKey("gnet_telegram") && p.tgLegacy != null) {
            TelegramCredentials.save(context, p.tgLegacy)
            val session = p.accounts?.activeTg?.session
                ?: p.tgLegacySession
            if (p.accounts != null || session.isNotBlank()) {
                TelegramCredentials.saveSession(context, session)
            }
        }

        if (p.downloadPrefs != null || p.pipeline != null) {
            val downloads = DownloadStore(context)
            p.downloadPrefs?.let { downloads.savePrefs(it) }
            // savePipeline re-encrypts PAT/passphrase (and deletes
            // the file for an empty config, matching "replace").
            p.pipeline?.let { downloads.savePipeline(it) }
        }

        if (p.caCertPem != null && p.caKeyPkcs8 != null) {
            writeCa(context, p.caCertPem, p.caKeyPkcs8)
            warnings += "CA restored. If Android still trusts the " +
                "previous CA, the restored one is the same identity " +
                "only when this backup came from that install; " +
                "otherwise install the CA again from Settings."
        }

        p.settings?.let { settings ->
            // importJson = save() (admin key re-encrypted) + the
            // authoritative utility-switch key.
            val json = settings.toJson()
                .put("adminKey", settings.adminKey)
            SettingsStore(context).importJson(json.toString())
        }
        if (p.trafficUp != null && p.trafficDown != null) {
            val store = SettingsStore(context)
            store.resetTrafficTotals()
            store.addTrafficTotals(p.trafficUp, p.trafficDown)
        }
        return warnings
    }

    private fun writeCa(context: Context, certPem: String, key: ByteArray) {
        val dir = File(context.filesDir, "ca").apply { mkdirs() }
        writeAtomic(File(dir, "ca.crt"), certPem.toByteArray(Charsets.UTF_8))
        writeAtomic(File(dir, "ca.key"), key)
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
    }

    // ── Info / compression helpers ───────────────────────────────────

    private fun infoOf(p: Parsed): BackupInfo {
        fun jsonArrayLen(prefsFile: String, key: String): Int {
            val raw = p.prefs[prefsFile]?.get(key) as? String ?: return 0
            return runCatching { JSONArray(raw).length() }.getOrDefault(0)
        }
        return BackupInfo(
            createdAtMs = p.createdAtMs,
            appVersion = p.appVersion,
            deployments = p.settings?.scriptIds?.size ?: 0,
            outbounds = p.settings?.outbounds?.size ?: 0,
            cfAccounts = p.accounts?.cfAccounts?.size ?: 0,
            tgAccounts = p.accounts?.tgAccounts?.size ?: 0,
            mailAccounts = p.accounts?.mailAccounts?.size ?: 0,
            ghAccounts = p.accounts?.ghAccounts?.size ?: 0,
            groqKeys = p.accounts?.groqKeys?.size ?: 0,
            aiHistoryMessages = jsonArrayLen("gnet_ai", "history"),
            browserBookmarks = jsonArrayLen("gnet_browser", "bookmarks"),
            browserHistory = jsonArrayLen("gnet_browser", "history"),
            hasCa = p.caCertPem != null,
            hasPipeline = p.pipeline?.let { it != PipelineConfig() } ?: false,
            sections = p.sections,
        )
    }

    private fun readLimited(input: InputStream, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) {
                throw BackupException("Backup file is too large")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun gunzip(bytes: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(bytes)).use {
            readLimited(it, MAX_PAYLOAD_BYTES.toLong())
        }
}

// === BackupCrypto (pure JVM, no Android imports) ===
/**
 * Password encryption for the backup file. Byte format v1:
 *
 *   magic "SITRABK1" (8) | version 0x01 (1) |
 *   PBKDF2 iterations, big-endian u32 (4) |
 *   salt length (1) | salt (16) | IV length (1) | IV (12) |
 *   AES-256-GCM ciphertext+tag (rest)
 *
 * Key: PBKDF2WithHmacSHA256, [ITERATIONS] rounds, 256-bit.
 * The whole header is the GCM AAD, so tampering with the iteration
 * count/salt/IV fails authentication. A wrong password and a
 * tampered ciphertext are indistinguishable (both fail the tag),
 * reported as [WrongPasswordOrCorrupt].
 */
object BackupCrypto {
    private val MAGIC = "SITRABK1".toByteArray(Charsets.US_ASCII)
    private const val VERSION: Byte = 1
    const val ITERATIONS = 600_000
    private const val MIN_ITERATIONS = 100_000
    private const val MAX_ITERATIONS = 5_000_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    class FormatException(message: String) : Exception(message)
    class WrongPasswordOrCorrupt : Exception("wrong password or corrupt")

    fun encrypt(plain: ByteArray, password: CharArray): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val header = ByteArrayOutputStream().apply {
            write(MAGIC)
            write(VERSION.toInt())
            write(
                byteArrayOf(
                    (ITERATIONS ushr 24).toByte(),
                    (ITERATIONS ushr 16).toByte(),
                    (ITERATIONS ushr 8).toByte(),
                    ITERATIONS.toByte(),
                ),
            )
            write(salt.size); write(salt)
            write(iv.size); write(iv)
        }.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(password, salt, ITERATIONS),
            GCMParameterSpec(TAG_BITS, iv),
        )
        cipher.updateAAD(header)
        return header + cipher.doFinal(plain)
    }

    fun decrypt(sealed: ByteArray, password: CharArray): ByteArray {
        val minSize = MAGIC.size + 1 + 4 + 1 + 1 + TAG_BITS / 8
        if (sealed.size < minSize) {
            throw FormatException("Not a Sitra backup file")
        }
        var pos = 0
        val magic = sealed.copyOfRange(pos, pos + MAGIC.size)
        pos += MAGIC.size
        if (!MessageDigest.isEqual(magic, MAGIC)) {
            throw FormatException("Not a Sitra backup file")
        }
        val version = sealed[pos++]
        if (version != VERSION) {
            throw FormatException(
                "Backup format version $version is not supported",
            )
        }
        val iterations = ((sealed[pos].toInt() and 0xFF) shl 24) or
            ((sealed[pos + 1].toInt() and 0xFF) shl 16) or
            ((sealed[pos + 2].toInt() and 0xFF) shl 8) or
            (sealed[pos + 3].toInt() and 0xFF)
        pos += 4
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw FormatException("Backup KDF parameters are invalid")
        }
        val saltLen = sealed[pos++].toInt() and 0xFF
        if (saltLen !in 8..64 || pos + saltLen >= sealed.size) {
            throw FormatException("Not a Sitra backup file")
        }
        val salt = sealed.copyOfRange(pos, pos + saltLen); pos += saltLen
        val ivLen = sealed[pos++].toInt() and 0xFF
        if (ivLen !in 8..32 || pos + ivLen >= sealed.size) {
            throw FormatException("Not a Sitra backup file")
        }
        val iv = sealed.copyOfRange(pos, pos + ivLen); pos += ivLen
        val header = sealed.copyOfRange(0, pos)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            deriveKey(password, salt, iterations),
            GCMParameterSpec(TAG_BITS, iv),
        )
        cipher.updateAAD(header)
        return try {
            cipher.doFinal(sealed, pos, sealed.size - pos)
        } catch (e: AEADBadTagException) {
            throw WrongPasswordOrCorrupt()
        }
    }

    private fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            val key = SecretKeyFactory
                .getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            return SecretKeySpec(key, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
// === end BackupCrypto ===
