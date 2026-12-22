package com.gnet.app.telegram

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.gnet.app.core.RelayClient
import com.gnet.app.core.RelayItem
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class TgAuth {
    IDLE, STARTING, WAIT_PHONE, SENDING_CODE, WAIT_CODE,
    WAIT_PASSWORD, WAIT_REGISTRATION, READY, ERROR,
}

data class TgChat(
    val id: Long,
    val title: String,
    val lastMessage: String,
    val unread: Int,
)

data class TgMessage(
    val id: Long,
    val text: String,
    val outgoing: Boolean,
    val date: Int,
)

/**
 * Synchronous bridge called from Python (gnet_telegram.RelayConnection)
 * on a Python executor thread: one MTProto packet = one relay-envelope
 * POST to http://<dc-ip>/api, response body = next packet. Binary is
 * base64 inside the envelope both ways (RelayItem/RelayResult).
 *
 * Parallel relay fan-out is forced off: duplicating an MTProto packet
 * to several scripts would send it twice.
 */
class RelayBridge(private val settings: GNetSettings) {
    // Always a dedicated client with parallel fan-out off: duplicating
    // an MTProto packet to several scripts would send it twice, and
    // the shared proxy relay may have fan-out enabled.
    private val relay: RelayClient =
        RelayClient(settings.copy(parallelRelay = false))

    fun post(url: String, body: ByteArray): ByteArray {
        // Telegram DCs are bare IPs: Apps Script UrlFetchApp cannot
        // fetch them ("address does not exist"), so script-direct and
        // its fallback are forbidden here. Force the Worker 'direct'
        // outbound (Cloudflare fetch to the DC IP) regardless of the
        // selected outbound. Apps Script execution is slow/variable
        // (2-10s+ observed), hence the 60s read timeout, immediate
        // (unbatched) envelope, no script blacklisting from Telegram
        // timeouts, and bridge-level retries with backoff.
        val dc = url.substringAfter("://").substringBefore('/')
        var lastError: Exception? = null
        repeat(3) { attempt ->
            val startedNs = System.nanoTime()
            try {
                val item = RelayItem(
                    url = url,
                    method = "POST",
                    headers = mapOf(
                        "Content-Type" to
                            "application/x-www-form-urlencoded",
                    ),
                    body = body,
                    contentType = "application/x-www-form-urlencoded",
                    followRedirects = false,
                    outbound = "direct",
                    readTimeoutMs = 60_000,
                    immediate = true,
                    singleAttempt = true,
                    skipBlacklist = true,
                )
                val result = runBlocking {
                    relay.fetch(item, useCache = false)
                }
                val ms = (System.nanoTime() - startedNs) / 1_000_000
                LogStore.log(
                    "telegram",
                    "packet dc=$dc up=${body.size}B " +
                        "down=${result.body.size}B status=${result.status} " +
                        "${ms}ms attempt=${attempt + 1}",
                )
                if (result.status in 200..299) return result.body
                if (result.status < 500) {
                    throw IllegalStateException(
                        "Telegram DC relay HTTP ${result.status}",
                    )
                }
                lastError = IllegalStateException(
                    "Telegram DC relay HTTP ${result.status}",
                )
            } catch (e: IllegalStateException) {
                // Non-5xx HTTP errors above are not retryable; relay
                // errors (timeout/script) arrive as other types or
                // with a relay message — retry those.
                val msg = e.message.orEmpty()
                if (msg.startsWith("Telegram DC relay HTTP 4")) throw e
                lastError = e
                val ms = (System.nanoTime() - startedNs) / 1_000_000
                LogStore.log(
                    "telegram",
                    "packet dc=$dc up=${body.size}B failed ${ms}ms " +
                        "attempt=${attempt + 1}: ${e.message}",
                )
            } catch (e: Exception) {
                lastError = e
                val ms = (System.nanoTime() - startedNs) / 1_000_000
                LogStore.log(
                    "telegram",
                    "packet dc=$dc up=${body.size}B failed ${ms}ms " +
                        "attempt=${attempt + 1}: ${e.message}",
                )
            }
            if (attempt < 2) Thread.sleep(1_000L * (attempt + 1) * 2)
        }
        throw lastError ?: IllegalStateException("Telegram relay failed")
    }

    fun on_event(json: String) = TelegramManager.onPythonEvent(json)
}

/**
 * Telethon (embedded CPython via Chaquopy) over the G-net relay.
 * Python starts lazily on first Telegram-tab use, never at app
 * startup. Session string is stored KeyStore-encrypted.
 */
object TelegramManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var module: PyObject? = null
    private var appContext: Context? = null
    private var startedWith: String = ""

    private val _auth = MutableStateFlow(TgAuth.IDLE)
    val auth: StateFlow<TgAuth> = _auth
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _status = MutableStateFlow("Not started")
    val status: StateFlow<String> = _status
    private val _chats = MutableStateFlow<List<TgChat>>(emptyList())
    val chats: StateFlow<List<TgChat>> = _chats
    private val _messages = MutableStateFlow<List<TgMessage>>(emptyList())
    val messages: StateFlow<List<TgMessage>> = _messages
    private val _openChatId = MutableStateFlow<Long?>(null)
    val openChatId: StateFlow<Long?> = _openChatId

    private fun ensurePython(context: Context): PyObject {
        module?.let { return it }
        val startedNs = System.nanoTime()
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(context.applicationContext))
        }
        val mod = Python.getInstance().getModule("gnet_telegram")
        module = mod
        val ms = (System.nanoTime() - startedNs) / 1_000_000
        LogStore.log("telegram", "Python+Telethon init ${ms}ms")
        return mod
    }

    fun start(
        context: Context,
        apiId: Int,
        apiHash: String,
        settings: GNetSettings,
    ) {
        appContext = context.applicationContext
        val fingerprint =
            "$apiId|${apiHash.hashCode()}|" +
                settings.scriptIds.joinToString(",")
        if (module != null && fingerprint == startedWith &&
            _auth.value != TgAuth.IDLE && _auth.value != TgAuth.ERROR
        ) return
        startedWith = fingerprint
        _auth.value = TgAuth.STARTING
        _status.value = "Starting Telegram over relay..."
        _error.value = null
        scope.launch {
            runCatching {
                val mod = ensurePython(context)
                mod.callAttr("set_bridge", RelayBridge(settings))
                val session = TelegramCredentials.loadSession(context)
                val result = JSONObject(
                    mod.callAttr(
                        "start", apiId, apiHash, session,
                    ).toString(),
                )
                applyResult(context, result)
                if (_auth.value == TgAuth.READY) loadChats()
            }.onFailure { fail(it) }
        }
    }

    /** Pause/resume update polling with tab visibility (quota). */
    fun setPolling(active: Boolean) {
        val mod = module ?: return
        scope.launch {
            runCatching { mod.callAttr("set_polling", active) }
        }
    }

    fun submitPhone(phone: String) {
        val normalized = phone.trim().let {
            if (it.startsWith("+")) it else "+$it"
        }
        _auth.value = TgAuth.SENDING_CODE
        _status.value = "Sending code to $normalized..."
        _error.value = null
        call("send_code", normalized)
    }

    fun resendCode() {
        val phone = appContext?.let {
            TelegramCredentials.load(it).phone
        }.orEmpty()
        if (phone.isNotBlank()) submitPhone(phone)
    }

    fun submitCode(code: String) = call("sign_in_code", code.trim())

    fun submitPassword(password: String) =
        call("sign_in_password", password)

    fun registerUser(firstName: String, lastName: String, code: String) =
        call("sign_up", code.trim(), firstName.trim(), lastName.trim())

    fun logOut() = call("log_out")

    fun resetSession() {
        val context = appContext
        scope.launch {
            runCatching { module?.callAttr("stop") }
            context?.let { TelegramCredentials.clearSession(it) }
            startedWith = ""
            _chats.value = emptyList()
            _messages.value = emptyList()
            _openChatId.value = null
            _auth.value = TgAuth.IDLE
            _status.value = "Session reset"
            _error.value = null
        }
    }

    fun loadChats() {
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("dialogs", 100).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                val arr = result.optJSONArray("dialogs")
                _chats.value = buildList {
                    if (arr != null) for (i in 0 until arr.length()) {
                        val d = arr.getJSONObject(i)
                        add(
                            TgChat(
                                id = d.optLong("id"),
                                title = d.optString("title", "Chat"),
                                lastMessage = d.optString("last"),
                                unread = d.optInt("unread"),
                            ),
                        )
                    }
                }
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    fun openChat(chatId: Long) {
        _openChatId.value = chatId
        _messages.value = emptyList()
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("history", chatId, 50).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                val arr = result.optJSONArray("messages")
                _messages.value = buildList {
                    if (arr != null) for (i in 0 until arr.length()) {
                        add(arr.getJSONObject(i).toMessage())
                    }
                }
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    fun closeChat() {
        _openChatId.value = null
        _messages.value = emptyList()
    }

    fun sendText(text: String) {
        val chatId = _openChatId.value ?: return
        if (text.isBlank()) return
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(
                        "send_message", chatId, text.trim(),
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                result.optJSONObject("message")?.let {
                    _messages.value = _messages.value + it.toMessage()
                }
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    fun onPythonEvent(json: String) {
        runCatching {
            val obj = JSONObject(json)
            val chatId = obj.optLong("chat_id")
            val message = obj.optJSONObject("message")?.toMessage()
            if (message != null && chatId == _openChatId.value &&
                _messages.value.none { it.id == message.id }
            ) {
                _messages.value = _messages.value + message
            }
            loadChats()
        }
    }

    private fun call(name: String, vararg args: Any) {
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(name, *args).toString(),
                )
                applyResult(context, result)
                if (_auth.value == TgAuth.READY) loadChats()
            }.onFailure { fail(it) }
        }
    }

    private fun applyResult(context: Context, result: JSONObject) {
        saveSession(context, result)
        resultError(result)?.let {
            _error.value = it
            LogStore.log("telegram", it)
            _auth.value = when (_auth.value) {
                TgAuth.SENDING_CODE -> TgAuth.WAIT_PHONE
                TgAuth.STARTING -> TgAuth.ERROR
                else -> _auth.value
            }
            _status.value = "Telegram error"
            return
        }
        _error.value = null
        when (result.optString("auth")) {
            "ready" -> {
                _auth.value = TgAuth.READY
                _status.value = "Connected over relay"
            }
            "wait_phone" -> {
                _auth.value = TgAuth.WAIT_PHONE
                _status.value = "Waiting for phone number"
            }
            "wait_code" -> {
                _auth.value = TgAuth.WAIT_CODE
                val kind = result.optString("code_type")
                _status.value =
                    if (kind.isNotBlank()) "Code sent via $kind"
                    else "Code sent"
            }
            "wait_password" -> {
                _auth.value = TgAuth.WAIT_PASSWORD
                _status.value = "Two-step verification"
            }
            "wait_registration" -> {
                _auth.value = TgAuth.WAIT_REGISTRATION
                _status.value = "Register this number"
            }
        }
        LogStore.log("telegram", "auth ${_auth.value}")
    }

    private fun resultError(result: JSONObject): String? =
        result.optString("error").takeIf { it.isNotBlank() }

    private fun saveSession(context: Context, result: JSONObject) {
        if (result.has("session")) {
            TelegramCredentials.saveSession(
                context, result.optString("session"),
            )
        }
    }

    private fun fail(e: Throwable, keepAuth: Boolean = false) {
        _error.value = e.message ?: "Telegram failed"
        LogStore.log("telegram", "failed: ${e.message}")
        if (!keepAuth) {
            _auth.value = when (_auth.value) {
                TgAuth.SENDING_CODE -> TgAuth.WAIT_PHONE
                else -> TgAuth.ERROR
            }
            _status.value = "Telegram error"
        }
    }

    private fun JSONObject.toMessage(): TgMessage = TgMessage(
        id = optLong("id"),
        text = optString("text"),
        outgoing = optBoolean("outgoing"),
        date = optInt("date"),
    )
}

/** api_id/api_hash + phone + Telethon session, AES-GCM/KeyStore. */
object TelegramCredentials {
    private const val PREFS = "gnet_telegram"
    private const val ALIAS = "gnet_telegram_key"

    const val DEFAULT_API_ID = "17349"
    const val DEFAULT_API_HASH =
        "344583e45741c457fe1862106095a5eb"

    data class Creds(
        val apiId: String = DEFAULT_API_ID,
        val apiHash: String = DEFAULT_API_HASH,
        val phone: String = "",
    )

    fun load(context: Context): Creds {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Creds(
            apiId = p.getString("api_id", null)
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_API_ID,
            apiHash = p.getString("api_hash_enc", null)
                ?.let { decrypt(it) }
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_API_HASH,
            phone = p.getString("phone", "") ?: "",
        )
    }

    fun save(context: Context, creds: Creds) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("api_id", creds.apiId)
            .putString(
                "api_hash_enc",
                if (creds.apiHash.isBlank()) null else encrypt(creds.apiHash),
            )
            .putString("phone", creds.phone)
            .apply()
    }

    fun loadSession(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("session_enc", null)
            ?.let { decrypt(it) } ?: ""

    fun saveSession(context: Context, session: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(
                "session_enc",
                if (session.isBlank()) null else encrypt(session),
            )
            .apply()
    }

    fun clearSession(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("session_enc")
            .apply()
    }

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
