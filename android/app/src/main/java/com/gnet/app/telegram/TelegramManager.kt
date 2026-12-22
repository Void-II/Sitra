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

enum class TgAuth { IDLE, STARTING, WAIT_PHONE, WAIT_CODE, WAIT_PASSWORD, READY, CLOSED, ERROR }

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
        if (client != null && _auth.value != TgAuth.CLOSED &&
            _auth.value != TgAuth.ERROR
        ) return
        appContext = context.applicationContext
        this.apiId = apiId
        this.apiHash = apiHash
        this.useProxy = useProxy
        this.proxyPort = proxyPort
        _error.value = null
        _auth.value = TgAuth.STARTING
        runCatching {
            Client.execute(TdApi.SetLogVerbosityLevel(1))
            client = Client.create(
                Client.ResultHandler { obj -> onUpdate(obj) },
                null, null,
            )
        }.onFailure {
            _auth.value = TgAuth.ERROR
            _error.value = it.message ?: "TDLib failed to start"
            LogStore.log("telegram", "start failed: ${it.message}")
        }
    }

    private fun send(
        function: TdApi.Function<*>,
        handler: (TdApi.Object) -> Unit = {},
    ) {
        val c = client ?: return
        c.send(function, Client.ResultHandler { obj ->
            if (obj is TdApi.Error) {
                _error.value = obj.message
                LogStore.log("telegram", "error ${obj.code}: ${obj.message}")
            } else {
                handler(obj)
            }
        }, null)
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
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                val ctx = appContext ?: return
                send(
                    TdApi.SetTdlibParameters(
                        false,
                        File(ctx.filesDir, "tdlib").absolutePath,
                        File(ctx.filesDir, "tdlib-files").absolutePath,
                        ByteArray(0),
                        true, true, true, false,
                        apiId, apiHash,
                        "en",
                        Build.MODEL ?: "Android",
                        Build.VERSION.RELEASE ?: "",
                        "0.10.0",
                    ),
                ) {
                    // Proxy before phone: enable local SOCKS5 first.
                    if (useProxy) {
                        send(
                            TdApi.AddProxy(
                                TdApi.Proxy(
                                    "127.0.0.1", proxyPort,
                                    TdApi.ProxyTypeSocks5("", ""),
                                ),
                                true, "g-net",
                            ),
                        )
                    }
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber ->
                _auth.value = TgAuth.WAIT_PHONE
            is TdApi.AuthorizationStateWaitCode ->
                _auth.value = TgAuth.WAIT_CODE
            is TdApi.AuthorizationStateWaitPassword ->
                _auth.value = TgAuth.WAIT_PASSWORD
            is TdApi.AuthorizationStateReady -> {
                _auth.value = TgAuth.READY
                loadChats()
            }
            is TdApi.AuthorizationStateClosed -> {
                _auth.value = TgAuth.CLOSED
                client = null
            }
            else -> LogStore.log(
                "telegram",
                "auth state ${state.javaClass.simpleName}",
            )
        }
    }

    fun submitPhone(phone: String) =
        send(TdApi.SetAuthenticationPhoneNumber(phone.trim(), null))

    fun submitCode(code: String) =
        send(TdApi.CheckAuthenticationCode(code.trim()))

    fun submitPassword(password: String) =
        send(TdApi.CheckAuthenticationPassword(password))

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

    data class Creds(
        val apiId: String = "",
        val apiHash: String = "",
        val phone: String = "",
        val useProxy: Boolean = true,
    )

    fun load(context: Context): Creds {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Creds(
            apiId = p.getString("api_id", "") ?: "",
            apiHash = p.getString("api_hash_enc", null)
                ?.let { decrypt(it) } ?: "",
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
