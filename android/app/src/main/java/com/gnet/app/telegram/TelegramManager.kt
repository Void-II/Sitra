package com.gnet.app.telegram

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.gnet.app.data.LogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class TgAuth {
    IDLE, STARTING, WAIT_PHONE, SENDING_CODE, WAIT_CODE,
    WAIT_PASSWORD, WAIT_REGISTRATION, WAIT_OTHER_DEVICE,
    READY, CLOSED, ERROR,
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
 * Thin TDLib wrapper. The SOCKS5 proxy (local G-net proxy) is added
 * and enabled immediately after TdlibParameters, before any phone
 * number is accepted, so MTProto never goes direct.
 */
object TelegramManager {
    private var client: Client? = null
    private var apiId: Int = 0
    private var apiHash: String = ""
    private var useProxy: Boolean = true
    private var proxyPort: Int = 8086
    private var appContext: Context? = null

    private val _auth = MutableStateFlow(TgAuth.IDLE)
    val auth: StateFlow<TgAuth> = _auth
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _status = MutableStateFlow("Not started")
    val status: StateFlow<String> = _status
    private val _otherDeviceLink = MutableStateFlow<String?>(null)
    val otherDeviceLink: StateFlow<String?> = _otherDeviceLink
    private var startedConfig: String? = null
    private val _chats = MutableStateFlow<List<TgChat>>(emptyList())
    val chats: StateFlow<List<TgChat>> = _chats
    private val _messages = MutableStateFlow<List<TgMessage>>(emptyList())
    val messages: StateFlow<List<TgMessage>> = _messages
    private val _openChatId = MutableStateFlow<Long?>(null)
    val openChatId: StateFlow<Long?> = _openChatId

    private val chatCache = mutableMapOf<Long, TdApi.Chat>()

    fun start(
        context: Context,
        apiId: Int,
        apiHash: String,
        useProxy: Boolean,
        proxyPort: Int,
    ) {
        val config = "$apiId|$apiHash|$useProxy|$proxyPort"
        if (client != null && _auth.value != TgAuth.CLOSED &&
            _auth.value != TgAuth.ERROR
        ) {
            if (startedConfig == config) return
            // Credentials or proxy settings changed after first start:
            // the old client would ignore them forever. Close it and
            // start fresh with the new configuration.
            LogStore.log("telegram", "config changed, restarting client")
            runCatching { client?.send(TdApi.Close(), null, null) }
            client = null
        }
        appContext = context.applicationContext
        this.apiId = apiId
        this.apiHash = apiHash
        this.useProxy = useProxy
        this.proxyPort = proxyPort
        startedConfig = config
        _error.value = null
        _auth.value = TgAuth.STARTING
        _status.value = "Starting TDLib..."
        runCatching {
            Client.execute(TdApi.SetLogVerbosityLevel(2))
            client = Client.create(
                Client.ResultHandler { obj -> onUpdate(obj) },
                Client.ExceptionHandler { e ->
                    LogStore.log("telegram", "update handler: ${e.message}")
                },
                Client.ExceptionHandler { e ->
                    LogStore.log("telegram", "default handler: ${e.message}")
                    _error.value = e.message
                },
            )
        }.onFailure {
            _auth.value = TgAuth.ERROR
            _error.value = it.message ?: "TDLib failed to start"
            _status.value = "Failed to start"
            LogStore.log("telegram", "start failed: ${it.message}")
        }
    }

    /** Close the client and wipe the local TDLib database. */
    fun resetSession() {
        val c = client
        client = null
        startedConfig = null
        chatCache.clear()
        _chats.value = emptyList()
        _messages.value = emptyList()
        _openChatId.value = null
        _error.value = null
        _auth.value = TgAuth.IDLE
        _status.value = "Session reset"
        if (c != null) {
            // Destroy deletes the database (incl. any stale enabled
            // proxy) so the next start is completely clean.
            runCatching { c.send(TdApi.Destroy(), null, null) }
        } else {
            appContext?.let { ctx ->
                File(ctx.filesDir, "tdlib").deleteRecursively()
                File(ctx.filesDir, "tdlib-files").deleteRecursively()
            }
        }
        LogStore.log("telegram", "session reset")
    }

    private fun send(
        function: TdApi.Function<*>,
        onError: ((TdApi.Error) -> Unit)? = null,
        handler: (TdApi.Object) -> Unit = {},
    ) {
        val c = client ?: run {
            LogStore.log(
                "telegram",
                "send ${function.javaClass.simpleName} with no client",
            )
            return
        }
        c.send(function, Client.ResultHandler { obj ->
            if (obj is TdApi.Error) {
                _error.value = obj.message
                LogStore.log(
                    "telegram",
                    "${function.javaClass.simpleName} " +
                        "error ${obj.code}: ${obj.message}",
                )
                onError?.invoke(obj)
            } else {
                handler(obj)
            }
        }, Client.ExceptionHandler { e ->
            LogStore.log(
                "telegram",
                "${function.javaClass.simpleName} exception: ${e.message}",
            )
            _error.value = e.message
        })
    }

    private fun onUpdate(obj: TdApi.Object) {
        when (obj) {
            is TdApi.UpdateAuthorizationState -> onAuth(obj.authorizationState)
            is TdApi.UpdateNewChat -> {
                chatCache[obj.chat.id] = obj.chat
                publishChats()
            }
            is TdApi.UpdateChatLastMessage -> refreshChat(obj.chatId)
            is TdApi.UpdateNewMessage -> {
                if (obj.message.chatId == _openChatId.value) {
                    _messages.value = _messages.value + obj.message.toUi()
                }
                refreshChat(obj.message.chatId)
            }
        }
    }

    private fun onAuth(state: TdApi.AuthorizationState) {
        LogStore.log("telegram", "auth ${state.javaClass.simpleName}")
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                val ctx = appContext ?: return
                val dbDir = File(ctx.filesDir, "tdlib").apply { mkdirs() }
                val filesDir =
                    File(ctx.filesDir, "tdlib-files").apply { mkdirs() }
                _status.value = "Setting parameters..."
                send(
                    TdApi.SetTdlibParameters(
                        false,
                        dbDir.absolutePath,
                        filesDir.absolutePath,
                        ByteArray(0),
                        true, true, true, false,
                        apiId, apiHash,
                        "en",
                        Build.MODEL ?: "Android",
                        Build.VERSION.RELEASE ?: "",
                        "0.10.1",
                    ),
                    onError = {
                        _auth.value = TgAuth.ERROR
                        _status.value = "Parameter error: ${it.message}"
                    },
                ) {
                    reconcileProxies()
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                _auth.value = TgAuth.WAIT_PHONE
                _status.value = "Waiting for phone number"
            }
            is TdApi.AuthorizationStateWaitCode -> {
                _auth.value = TgAuth.WAIT_CODE
                val info = state.codeInfo
                val type = info?.type?.javaClass?.simpleName
                    ?.removePrefix("AuthenticationCodeType") ?: "code"
                _status.value = "Code sent via $type" +
                    (info?.timeout?.takeIf { it > 0 }
                        ?.let { " (resend in ${it}s)" } ?: "")
            }
            is TdApi.AuthorizationStateWaitPassword -> {
                _auth.value = TgAuth.WAIT_PASSWORD
                _status.value = "Waiting for 2FA password" +
                    (state.passwordHint?.takeIf { it.isNotBlank() }
                        ?.let { " (hint: $it)" } ?: "")
            }
            is TdApi.AuthorizationStateWaitRegistration -> {
                _auth.value = TgAuth.WAIT_REGISTRATION
                _status.value = "New account: enter your name"
            }
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> {
                _auth.value = TgAuth.WAIT_OTHER_DEVICE
                _otherDeviceLink.value = state.link
                _status.value = "Confirm login on another device"
            }
            is TdApi.AuthorizationStateReady -> {
                _auth.value = TgAuth.READY
                _status.value = "Logged in"
                _error.value = null
                loadChats()
            }
            is TdApi.AuthorizationStateClosed -> {
                _auth.value = TgAuth.CLOSED
                _status.value = "Closed"
                client = null
                startedConfig = null
            }
            else -> _status.value =
                "Auth: ${state.javaClass.simpleName}"
        }
    }

    /**
     * Remove every proxy stored in the TDLib database, then add the
     * local G-net SOCKS5 proxy if requested. Without this, a proxy
     * enabled in a previous session stays enabled forever — including
     * "direct" runs where nothing listens on the local port, which
     * silently stalls authentication before any code is sent.
     */
    private fun reconcileProxies() {
        send(TdApi.GetProxies()) { obj ->
            val existing = (obj as? TdApi.AddedProxies)?.proxies
                ?: emptyArray()
            existing.forEach { added ->
                LogStore.log(
                    "telegram",
                    "removing stored proxy id=${added.id} " +
                        "enabled=${added.isEnabled}",
                )
                send(TdApi.RemoveProxy(added.id))
            }
            if (useProxy) {
                _status.value =
                    "Enabling G-net proxy 127.0.0.1:$proxyPort..."
                send(
                    TdApi.AddProxy(
                        TdApi.Proxy(
                            "127.0.0.1", proxyPort,
                            TdApi.ProxyTypeSocks5("", ""),
                        ),
                        true, "g-net",
                    ),
                    onError = {
                        _status.value =
                            "Proxy error: ${it.message}"
                    },
                ) {
                    _status.value =
                        "Proxy on 127.0.0.1:$proxyPort"
                    LogStore.log(
                        "telegram",
                        "proxy enabled 127.0.0.1:$proxyPort",
                    )
                }
            } else {
                send(TdApi.DisableProxy())
                _status.value = "Direct connection (no proxy)"
                LogStore.log("telegram", "proxy disabled (direct)")
            }
        }
    }

    fun submitPhone(phone: String) {
        val normalized = phone.trim()
            .replace(Regex("[\\s\\-()]"), "")
            .let { if (it.startsWith("+")) it else "+$it" }
        _error.value = null
        _auth.value = TgAuth.SENDING_CODE
        _status.value = "Sending code to $normalized..."
        LogStore.log("telegram", "submitPhone $normalized")
        send(
            TdApi.SetAuthenticationPhoneNumber(
                normalized,
                TdApi.PhoneNumberAuthenticationSettings(
                    false, false, false, false, false,
                    null, emptyArray(),
                ),
            ),
            onError = {
                _auth.value = TgAuth.WAIT_PHONE
                _status.value = "Send failed: ${it.message}"
            },
        ) {
            _status.value = "Code requested, waiting..."
        }
    }

    fun resendCode() {
        _error.value = null
        _status.value = "Resending code..."
        send(
            TdApi.ResendAuthenticationCode(
                TdApi.ResendCodeReasonUserRequest(),
            ),
            onError = {
                _status.value = "Resend failed: ${it.message}"
            },
        )
    }

    fun submitCode(code: String) {
        _error.value = null
        _status.value = "Checking code..."
        send(
            TdApi.CheckAuthenticationCode(code.trim()),
            onError = {
                _status.value = "Code rejected: ${it.message}"
            },
        )
    }

    fun submitPassword(password: String) {
        _error.value = null
        _status.value = "Checking password..."
        send(
            TdApi.CheckAuthenticationPassword(password),
            onError = {
                _status.value = "Password rejected: ${it.message}"
            },
        )
    }

    fun registerUser(firstName: String, lastName: String) {
        _error.value = null
        _status.value = "Registering..."
        send(
            TdApi.RegisterUser(
                firstName.trim(), lastName.trim(), false,
            ),
            onError = {
                _status.value = "Registration failed: ${it.message}"
            },
        )
    }

    fun logOut() = send(TdApi.LogOut())

    fun loadChats() {
        send(TdApi.LoadChats(TdApi.ChatListMain(), 100)) {
            send(TdApi.GetChats(TdApi.ChatListMain(), 100)) { obj ->
                if (obj is TdApi.Chats) {
                    obj.chatIds.forEach { id -> refreshChat(id) }
                }
            }
        }
    }

    private fun refreshChat(chatId: Long) {
        send(TdApi.GetChat(chatId)) { obj ->
            if (obj is TdApi.Chat) {
                chatCache[obj.id] = obj
                publishChats()
            }
        }
    }

    private fun publishChats() {
        _chats.value = chatCache.values
            .sortedByDescending { it.lastMessage?.date ?: 0 }
            .map { chat ->
                TgChat(
                    id = chat.id,
                    title = chat.title ?: "Chat",
                    lastMessage = chat.lastMessage?.content?.preview() ?: "",
                    unread = chat.unreadCount,
                )
            }
    }

    fun openChat(chatId: Long) {
        _openChatId.value = chatId
        _messages.value = emptyList()
        send(TdApi.GetChatHistory(chatId, 0, 0, 50, false)) { obj ->
            if (obj is TdApi.Messages) {
                _messages.value = obj.messages
                    .map { it.toUi() }.reversed()
            }
        }
    }

    fun closeChat() {
        _openChatId.value = null
        _messages.value = emptyList()
    }

    fun sendText(text: String) {
        val chatId = _openChatId.value ?: return
        if (text.isBlank()) return
        send(
            TdApi.SendMessage(
                chatId, null, null, null, null,
                TdApi.InputMessageText(
                    TdApi.FormattedText(text.trim(), emptyArray()),
                    null, false,
                ),
            ),
        )
    }

    private fun TdApi.Message.toUi(): TgMessage = TgMessage(
        id = id,
        text = content?.preview() ?: "",
        outgoing = isOutgoing,
        date = date,
    )

    private fun TdApi.MessageContent.preview(): String = when (this) {
        is TdApi.MessageText -> text?.text ?: ""
        else -> javaClass.simpleName.removePrefix("Message")
    }
}

/** api_id/api_hash + phone, AES-GCM encrypted with AndroidKeyStore. */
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
        val useProxy: Boolean = true,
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
            useProxy = p.getBoolean("use_proxy", true),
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
            .putBoolean("use_proxy", creds.useProxy)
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
