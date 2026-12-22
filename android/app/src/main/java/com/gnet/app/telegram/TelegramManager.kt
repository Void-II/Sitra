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
import com.gnet.app.data.TgAccount
import com.gnet.app.data.UtilityAccounts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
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
 * POST to https://<dc-name>.web.telegram.org/apiw1, response body =
 * next packet. Binary is base64 inside the envelope both ways
 * (RelayItem/RelayResult).
 *
 * Proxy/SOCKS/VLESS outbounds reach it through the Worker's JS TLS
 * client, which negotiates TLS 1.3 or falls back to TLS 1.2
 * (some web-DC edges are 1.2-only).
 *
 * The bare-IP endpoint (http://<dc-ip>/api) is unusable through the
 * relay: Cloudflare Workers fetch() refuses IP-literal URLs (HTTP 403,
 * 17-byte body "error code: 1003" -- observed live 2026-12-22), and
 * Apps Script UrlFetchApp cannot fetch bare IPs. The web-DC domain is
 * the same MTProto HTTP transport Telegram Web uses.
 *
 * Parallel relay fan-out is forced off: duplicating an MTProto packet
 * to several scripts would send it twice.
 */
class RelayBridge(
    private val settings: GNetSettings,
    /** Utilities "Use G-net" switch: false = direct HTTPS POST to
     *  the web DC from the app, no relay envelope. */
    private val useGnet: Boolean = true,
) {
    // Always a dedicated client with parallel fan-out off: duplicating
    // an MTProto packet to several scripts would send it twice, and
    // the shared proxy relay may have fan-out enabled.
    private val relay: RelayClient =
        RelayClient(settings.copy(parallelRelay = false))

    // Per-session outbound failure memory: if the selected outbound
    // fails twice with the same tls-js server alert (e.g. a TLS
    // version the target edge rejects), skip it for subsequent
    // packets instead of paying ~4s of doomed attempts per packet.
    // A new bridge is built on Telegram restart / outbound change
    // (start fingerprint), which resets this state.
    private var selectedTlsAlertFailures = 0
    private var selectedSkipped = false

    fun post(url: String, body: ByteArray): ByteArray {
        if (!useGnet) return postDirect(url, body)
        // Telegram obeys the SELECTED outbound, like web traffic:
        // forcing Worker 'direct' egressed from a Cloudflare edge IP
        // and Telegram flood-limited sendCode from it (live
        // 2026-12-22; the same login via the user's HTTP proxy
        // worked). Fallback chain: selected (2 attempts; 1 if it is
        // the slow script-direct) -> direct -> script-direct,
        // deduped, so total attempts stay bounded. Script-direct is
        // possible now that the endpoint is a domain UrlFetchApp can
        // fetch. Apps Script execution is slow/variable (2-10s+
        // observed) and the DC may hold packets, hence the 90s read
        // timeout + 55s Worker fetch ceiling (ft), immediate
        // (unbatched) envelope, and no script blacklisting from
        // Telegram timeouts.
        val dc = url.substringAfter("://").substringBefore('/')
        val selected = settings.selectedOutboundId.ifBlank { "direct" }
        val skipSelected = synchronized(this) { selectedSkipped }
        val outbounds = buildList {
            if (!skipSelected) {
                add(selected)
                if (selected != "script-direct") add(selected)
            }
            if (selected != "direct") add("direct")
            if (selected != "script-direct") add("script-direct")
            if (isEmpty()) add(selected)
        }
        var lastError: Exception? = null
        for ((attempt, outbound) in outbounds.withIndex()) {
            val startedNs = System.nanoTime()
            try {
                val item = RelayItem(
                    url = url,
                    method = "POST",
                    headers = mapOf(
                        "Content-Type" to
                            "application/x-www-form-urlencoded",
                        // MTProto packet bytes must arrive raw: the
                        // Worker socket paths otherwise offer gzip
                        // and a gzipped reply would corrupt the
                        // packet stream.
                        "Accept-Encoding" to "identity",
                    ),
                    body = body,
                    contentType = "application/x-www-form-urlencoded",
                    followRedirects = false,
                    outbound = outbound,
                    readTimeoutMs = 90_000,
                    fetchTimeoutMs = 55_000,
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
                    "packet dc=$dc endpoint=$url outbound=$outbound " +
                        "up=${body.size}B down=${result.body.size}B " +
                        "status=${result.status} ${ms}ms " +
                        "attempt=${attempt + 1}/${outbounds.size}",
                )
                if (result.status in 200..299) {
                    if (outbound == selected) synchronized(this) {
                        selectedTlsAlertFailures = 0
                    }
                    return result.body
                }
                // Include the DC/egress response body: a bare status
                // hid the root cause last time (403 + 17B was
                // Cloudflare "error code: 1003", IP-literal fetch).
                lastError = IllegalStateException(
                    "Telegram DC relay HTTP ${result.status} " +
                        "endpoint=$url outbound=$outbound " +
                        "body=${bodyPreview(result.body)}",
                )
            } catch (e: Exception) {
                lastError = e
                if (outbound == selected &&
                    e.message?.contains("tls-js: server alert") == true
                ) {
                    val skipNow = synchronized(this) {
                        selectedTlsAlertFailures += 1
                        if (selectedTlsAlertFailures >= 2 &&
                            !selectedSkipped
                        ) {
                            selectedSkipped = true
                            true
                        } else false
                    }
                    if (skipNow) {
                        LogStore.log(
                            "telegram",
                            "outbound $selected failed twice with " +
                                "tls-js server alert; skipping it for " +
                                "this session (fallback only)",
                        )
                    }
                }
                val ms = (System.nanoTime() - startedNs) / 1_000_000
                LogStore.log(
                    "telegram",
                    "packet dc=$dc endpoint=$url outbound=$outbound " +
                        "up=${body.size}B failed ${ms}ms " +
                        "attempt=${attempt + 1}/${outbounds.size}: " +
                        "${e.javaClass.simpleName}: ${e.message}",
                )
            }
            if (attempt < outbounds.lastIndex) {
                Thread.sleep(1_000L * (attempt + 1) * 2)
            }
        }
        val failure = lastError
            ?: IllegalStateException("Telegram relay failed endpoint=$url")
        // Self-contained failure record: full stack in Logs so a pasted
        // log needs no follow-up questions.
        LogStore.log(
            "telegram",
            "packet FAILED endpoint=$url up=${body.size}B " +
                "after ${outbounds.size} attempts\n" +
                failure.stackTraceToString(),
        )
        throw failure
    }

    /** Direct apiw1 POST (Use G-net off). Same packet bytes; the
     *  DC sees the phone's own IP. */
    private fun postDirect(url: String, body: ByteArray): ByteArray {
        val dc = url.substringAfter("://").substringBefore('/')
        val startedNs = System.nanoTime()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty(
            "Content-Type", "application/x-www-form-urlencoded",
        )
        conn.setRequestProperty("Accept-Encoding", "identity")
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(body.size)
        conn.outputStream.use { it.write(body) }
        val status = conn.responseCode
        val stream = if (status in 200..299) conn.inputStream
            else conn.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        conn.disconnect()
        val ms = (System.nanoTime() - startedNs) / 1_000_000
        LogStore.log(
            "telegram",
            "packet dc=$dc endpoint=$url outbound=direct-app " +
                "up=${body.size}B down=${bytes.size}B " +
                "status=$status ${ms}ms",
        )
        if (status !in 200..299) {
            throw IllegalStateException(
                "Telegram DC direct HTTP $status endpoint=$url " +
                    "body=${bodyPreview(bytes)}",
            )
        }
        return bytes
    }

    /** Printable preview of an error body, for logs/UI. */
    private fun bodyPreview(bytes: ByteArray): String {
        if (bytes.isEmpty()) return "<empty>"
        val text = bytes.take(200).toByteArray()
            .toString(Charsets.UTF_8)
            .map { if (it.code in 32..126) it else '.' }
            .joinToString("")
            .trim()
        return "\"$text\" (${bytes.size}B)"
    }

    fun on_event(json: String) = TelegramManager.onPythonEvent(json)

    /** Python/Telethon diagnostic lines -> Logs (not UI). */
    fun log(message: String) = LogStore.log("telegram", message)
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
                settings.selectedOutboundId + "|" +
                settings.scriptIds.joinToString(",") + "|" +
                settings.useGnetFor("telegram") + "|" +
                TelegramCredentials.activeAccountId(context)
        if (module != null && fingerprint == startedWith &&
            _auth.value != TgAuth.IDLE && _auth.value != TgAuth.ERROR
        ) return
        startedWith = fingerprint
        _auth.value = TgAuth.STARTING
        _status.value = if (settings.useGnetFor("telegram")) {
            "Starting Telegram over relay..."
        } else {
            "Starting Telegram directly..."
        }
        _error.value = null
        scope.launch {
            runCatching {
                val mod = ensurePython(context)
                mod.callAttr(
                    "set_bridge",
                    RelayBridge(
                        settings,
                        useGnet = settings.useGnetFor("telegram"),
                    ),
                )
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

    /**
     * Import a Telethon StringSession generated outside the app
     * (locally, with the same api pair). An already-authorized
     * session skips sendCode, which Telegram may refuse for the
     * api pair in use. The candidate is validated in Python first
     * (parse only, no network) and the stored session is replaced
     * only if it parses, so a bad paste cannot wipe a working
     * login. The session string itself is never logged.
     */
    fun importSession(
        context: Context,
        apiId: Int,
        apiHash: String,
        settings: GNetSettings,
        rawSession: String,
    ) {
        appContext = context.applicationContext
        // Pasted strings often arrive wrapped across lines.
        val candidate = rawSession.filterNot { it.isWhitespace() }
        if (candidate.isEmpty()) {
            _error.value = "Paste a Telethon session string first."
            _status.value = "Session import"
            return
        }
        _auth.value = TgAuth.STARTING
        _status.value = "Checking session string..."
        _error.value = null
        scope.launch {
            runCatching {
                val mod = ensurePython(context)
                val check = JSONObject(
                    mod.callAttr("validate_session", candidate)
                        .toString(),
                )
                if (!check.optBoolean("ok")) {
                    _error.value = check.optString("error").ifBlank {
                        "That is not a valid Telethon session string."
                    }
                    _status.value = "Session import failed"
                    _auth.value = TgAuth.ERROR
                    LogStore.log(
                        "telegram",
                        "session import rejected " +
                            "(len=${candidate.length})",
                    )
                    return@launch
                }
                LogStore.log(
                    "telegram",
                    "session import accepted " +
                        "dc=${check.optInt("dc_id")} " +
                        "len=${candidate.length}",
                )
                runCatching { mod.callAttr("stop") }
                TelegramCredentials.saveSession(context, candidate)
                _chats.value = emptyList()
                _messages.value = emptyList()
                _openChatId.value = null
                // Force start() past its already-running guard so
                // the imported session is the one that connects.
                startedWith = ""
                _auth.value = TgAuth.IDLE
                start(context, apiId, apiHash, settings)
            }.onFailure { fail(it) }
        }
    }

    /**
     * Current Telethon session string for export, or "" if none.
     * Prefers the live client's session (it rotates DC/auth state);
     * falls back to the stored one. Caller must treat the result
     * as a full-access credential: never log it.
     */
    fun exportSession(context: Context): String {
        val live = runCatching {
            module?.let {
                JSONObject(it.callAttr("export_session").toString())
                    .optString("session")
            }
        }.getOrNull().orEmpty()
        if (live.isNotBlank()) {
            TelegramCredentials.saveSession(context, live)
            return live
        }
        return TelegramCredentials.loadSession(context)
    }

    fun hasStoredSession(context: Context): Boolean =
        TelegramCredentials.loadSession(context).isNotBlank()

    /** Switch the active Telegram account and reconnect with its
     *  session/api pair. Stops the live client first. */
    fun switchAccount(
        context: Context,
        accountId: String,
        settings: GNetSettings,
    ) {
        appContext = context.applicationContext
        scope.launch {
            runCatching { module?.callAttr("stop") }
            val state = UtilityAccounts.update(context) {
                it.copy(activeTgId = accountId)
            }
            val account = state.activeTg ?: return@launch
            startedWith = ""
            _chats.value = emptyList()
            _messages.value = emptyList()
            _openChatId.value = null
            _auth.value = TgAuth.IDLE
            val apiId = account.apiId.toIntOrNull()
                ?: TelegramCredentials.load(context).apiId
                    .toIntOrNull() ?: 0
            val apiHash = account.apiHash.ifBlank {
                TelegramCredentials.load(context).apiHash
            }
            start(context, apiId, apiHash, settings)
        }
    }

    /** Add an account (session may be blank for phone login) and
     *  make it active. */
    fun addAccount(
        context: Context,
        name: String,
        session: String,
        apiId: String,
        apiHash: String,
        phone: String,
        settings: GNetSettings,
    ) {
        val account = TgAccount(
            name = name.ifBlank { "Account" },
            session = session.filterNot { it.isWhitespace() },
            apiId = apiId, apiHash = apiHash, phone = phone,
        )
        UtilityAccounts.update(context) {
            it.copy(
                tgAccounts = it.tgAccounts + account,
                activeTgId = account.id,
            )
        }
        switchAccount(context, account.id, settings)
    }

    fun removeAccount(context: Context, accountId: String) {
        scope.launch {
            runCatching { module?.callAttr("stop") }
            UtilityAccounts.update(context) { state ->
                val rest = state.tgAccounts
                    .filterNot { it.id == accountId }
                state.copy(
                    tgAccounts = rest,
                    activeTgId = if (state.activeTgId == accountId) {
                        rest.firstOrNull()?.id ?: ""
                    } else state.activeTgId,
                )
            }
            startedWith = ""
            _chats.value = emptyList()
            _messages.value = emptyList()
            _openChatId.value = null
            _auth.value = TgAuth.IDLE
            _status.value = "Account removed"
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

    fun activeAccountId(context: Context): String =
        ensureMigrated(context).activeTg?.id ?: ""

    /** Legacy single session/api pair becomes account #1 once. */
    private fun ensureMigrated(
        context: Context,
    ): UtilityAccounts.State {
        var state = UtilityAccounts.load(context)
        if (state.tgAccounts.isNotEmpty()) return state
        val legacy = context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("session_enc", null)
            ?.let { decrypt(it) } ?: ""
        val creds = load(context)
        val account = TgAccount(
            name = creds.phone.ifBlank { "Account 1" },
            session = legacy,
            apiId = creds.apiId,
            apiHash = creds.apiHash,
            phone = creds.phone,
        )
        state = state.copy(
            tgAccounts = listOf(account),
            activeTgId = account.id,
        )
        UtilityAccounts.save(context, state)
        return state
    }

    fun accounts(context: Context): UtilityAccounts.State =
        ensureMigrated(context)

    fun loadSession(context: Context): String =
        ensureMigrated(context).activeTg?.session ?: ""

    fun saveSession(context: Context, session: String) {
        val state = ensureMigrated(context)
        val active = state.activeTg ?: return
        UtilityAccounts.save(
            context,
            state.copy(
                tgAccounts = state.tgAccounts.map {
                    if (it.id == active.id) it.copy(session = session)
                    else it
                },
            ),
        )
        // Keep the legacy slot in sync for downgrade safety.
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(
                "session_enc",
                if (session.isBlank()) null else encrypt(session),
            )
            .apply()
    }

    fun clearSession(context: Context) = saveSession(context, "")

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
