package com.gnet.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One Cloudflare API-token account (Utilities -> Cloudflare).
 *  [accountId] is the Cloudflare account id the token operates on;
 *  it is filled from /accounts when the token is verified, or typed
 *  by hand for account-scoped tokens that cannot list accounts. */
data class CfAccount(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val token: String = "",
    val accountId: String = "",
)

/** One Telegram account (Utilities -> Telegram): its own Telethon
 *  session + api pair. The legacy single session migrates in as
 *  account #1 (see TelegramCredentials). */
data class TgAccount(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val session: String = "",
    val apiId: String = "",
    val apiHash: String = "",
    val phone: String = "",
)

/** One Email account (Utilities -> Email): a Gmail account reached
 *  through its own Apps Script deployment (GmailApp bridge in
 *  Code.gs). [scriptUrl] is the Web App /exec URL (or bare deployment
 *  id); [authKey] is that script's AUTH_KEY. */
data class MailAccount(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val scriptUrl: String = "",
    val authKey: String = "",
)

/** One GitHub account (Utilities -> GitHub): a personal access
 *  token (fine-grained or classic). [username]/[avatarUrl] are
 *  filled from GET /user when the token is verified. */
data class GhAccount(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val token: String = "",
    val username: String = "",
    val avatarUrl: String = "",
)

/**
 * Multi-account store for Utilities (Cloudflare tokens, Telegram
 * sessions). The whole JSON document is AES-GCM encrypted with an
 * AndroidKeyStore key, same pattern as the admin key / Telegram
 * credentials. Tokens and sessions are never logged or exported.
 */
object UtilityAccounts {
    private const val PREFS = "gnet_utilities"
    private const val ALIAS = "gnet_utilities_key"
    private const val KEY = "accounts_enc"

    data class State(
        val cfAccounts: List<CfAccount> = emptyList(),
        val activeCfId: String = "",
        val tgAccounts: List<TgAccount> = emptyList(),
        val activeTgId: String = "",
        /** Groq API keys for the AI utility (encrypted with the rest). */
        val groqKeys: List<String> = emptyList(),
        /** Pinned Groq key index, -1 = auto rotate/failover. */
        val groqPinned: Int = -1,
        val mailAccounts: List<MailAccount> = emptyList(),
        val activeMailId: String = "",
        val ghAccounts: List<GhAccount> = emptyList(),
        val activeGhId: String = "",
    ) {
        val activeCf: CfAccount?
            get() = cfAccounts.firstOrNull { it.id == activeCfId }
                ?: cfAccounts.firstOrNull()
        val activeTg: TgAccount?
            get() = tgAccounts.firstOrNull { it.id == activeTgId }
                ?: tgAccounts.firstOrNull()
        val activeMail: MailAccount?
            get() = mailAccounts.firstOrNull { it.id == activeMailId }
                ?: mailAccounts.firstOrNull()
        val activeGh: GhAccount?
            get() = ghAccounts.firstOrNull { it.id == activeGhId }
                ?: ghAccounts.firstOrNull()
    }

    fun load(context: Context): State {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)?.let { decrypt(it) } ?: return State()
        return runCatching {
            val o = JSONObject(raw)
            State(
                cfAccounts = o.optJSONArray("cf")?.let { arr ->
                    List(arr.length()) { i ->
                        val a = arr.getJSONObject(i)
                        CfAccount(
                            id = a.optString("id")
                                .ifBlank { UUID.randomUUID().toString() },
                            name = a.optString("name"),
                            token = a.optString("token"),
                            accountId = a.optString("accountId"),
                        )
                    }
                } ?: emptyList(),
                activeCfId = o.optString("activeCf"),
                tgAccounts = o.optJSONArray("tg")?.let { arr ->
                    List(arr.length()) { i ->
                        val a = arr.getJSONObject(i)
                        TgAccount(
                            id = a.optString("id")
                                .ifBlank { UUID.randomUUID().toString() },
                            name = a.optString("name"),
                            session = a.optString("session"),
                            apiId = a.optString("apiId"),
                            apiHash = a.optString("apiHash"),
                            phone = a.optString("phone"),
                        )
                    }
                } ?: emptyList(),
                activeTgId = o.optString("activeTg"),
                groqKeys = o.optJSONArray("groq")?.let { arr ->
                    List(arr.length()) { arr.optString(it) }
                        .filter { it.isNotBlank() }
                } ?: emptyList(),
                groqPinned = o.optInt("groqPinned", -1),
                mailAccounts = o.optJSONArray("mail")?.let { arr ->
                    List(arr.length()) { i ->
                        val a = arr.getJSONObject(i)
                        MailAccount(
                            id = a.optString("id")
                                .ifBlank { UUID.randomUUID().toString() },
                            name = a.optString("name"),
                            scriptUrl = a.optString("scriptUrl"),
                            authKey = a.optString("authKey"),
                        )
                    }
                } ?: emptyList(),
                activeMailId = o.optString("activeMail"),
                ghAccounts = o.optJSONArray("gh")?.let { arr ->
                    List(arr.length()) { i ->
                        val a = arr.getJSONObject(i)
                        GhAccount(
                            id = a.optString("id")
                                .ifBlank { UUID.randomUUID().toString() },
                            name = a.optString("name"),
                            token = a.optString("token"),
                            username = a.optString("username"),
                            avatarUrl = a.optString("avatarUrl"),
                        )
                    }
                } ?: emptyList(),
                activeGhId = o.optString("activeGh"),
            )
        }.getOrDefault(State())
    }

    fun save(context: Context, state: State) {
        val o = JSONObject().apply {
            put("activeCf", state.activeCfId)
            put("activeMail", state.activeMailId)
            put("activeGh", state.activeGhId)
            put("activeTg", state.activeTgId)
            put("groqPinned", state.groqPinned)
            put("groq", JSONArray(state.groqKeys))
            put("cf", JSONArray().apply {
                state.cfAccounts.forEach { a ->
                    put(JSONObject().apply {
                        put("id", a.id); put("name", a.name)
                        put("token", a.token)
                        put("accountId", a.accountId)
                    })
                }
            })
            put("mail", JSONArray().apply {
                state.mailAccounts.forEach { a ->
                    put(JSONObject().apply {
                        put("id", a.id); put("name", a.name)
                        put("scriptUrl", a.scriptUrl)
                        put("authKey", a.authKey)
                    })
                }
            })
            put("gh", JSONArray().apply {
                state.ghAccounts.forEach { a ->
                    put(JSONObject().apply {
                        put("id", a.id); put("name", a.name)
                        put("token", a.token)
                        put("username", a.username)
                        put("avatarUrl", a.avatarUrl)
                    })
                }
            })
            put("tg", JSONArray().apply {
                state.tgAccounts.forEach { a ->
                    put(JSONObject().apply {
                        put("id", a.id); put("name", a.name)
                        put("session", a.session)
                        put("apiId", a.apiId); put("apiHash", a.apiHash)
                        put("phone", a.phone)
                    })
                }
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, encrypt(o.toString()))
            .apply()
    }

    fun update(context: Context, transform: (State) -> State): State {
        val next = transform(load(context))
        save(context, next)
        return next
    }

    // ── AndroidKeyStore AES-GCM ──────────────────────────────────────

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT,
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
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(
                cipher.doFinal(plain.toByteArray(Charsets.UTF_8)),
                Base64.NO_WRAP,
            )
    }

    private fun decrypt(stored: String): String? = runCatching {
        val (iv, ct) = stored.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, secretKey(),
            GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)),
        )
        String(
            cipher.doFinal(Base64.decode(ct, Base64.NO_WRAP)),
            Charsets.UTF_8,
        )
    }.getOrNull()
}
