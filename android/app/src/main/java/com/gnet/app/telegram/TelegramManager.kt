package com.gnet.app.telegram

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.net.Uri
import android.provider.OpenableColumns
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
import com.gnet.app.features.PythonPreload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
    /** user | bot | channel | group ("" from older cache). */
    val kind: String = "",
    val username: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val muted: Boolean = false,
    val verified: Boolean = false,
    val online: Boolean = false,
    /** Epoch seconds of the last message (0 = none/unknown). */
    val lastDate: Int = 0,
    val lastOutgoing: Boolean = false,
    /** Formatting for [lastMessage] when it is the raw text. */
    val lastEntities: List<TgEntity> = emptyList(),
    val mentionUnread: Int = 0,
    /** Unsent composer text: server draft, overridden locally
     *  by [TelegramManager.setLocalDraft] (cache-persisted). */
    val draft: String = "",
    /** Live typing label; local only, never from Python/cache
     *  dialogs payloads beyond "". */
    val typing: String = "",
    /** Saved Messages (own account). */
    val isSaved: Boolean = false,
    /** Folder (dialog filter) ids this chat belongs to. */
    val folderIds: List<Int> = emptyList(),
    /** Read marks (message ids): inbox = incoming I have read
     *  up to, outbox = my messages the peer has read up to,
     *  top = newest message in the chat. Outgoing tick state
     *  comes from these, never from [unread] (incoming). */
    val readInboxMaxId: Long = 0,
    val readOutboxMaxId: Long = 0,
    val topMessageId: Long = 0,
    /** Forum supergroup: opening shows the topics list. */
    val forum: Boolean = false,
)

// ── Read-mark logic (pure; fixture-tested) ──────────────────────
// region tg-read-logic
/** True when the newest message is mine and the peer has read
 *  up to it: double tick. False with an outgoing newest message
 *  = sent, not yet read: single tick. */
fun TgChat.outgoingRead(): Boolean =
    lastOutgoing && topMessageId > 0 &&
        readOutboxMaxId >= topMessageId

/** Merge a read-state update into a chat row. Read ids only
 *  move forward (a stale dialogs page / poll must not rewind
 *  ticks). [stillUnread] >= 0 is the server's remaining unread
 *  after an inbox ack; -1 = unknown, keep local. While the
 *  chat is open with ghost off the user is reading it, so the
 *  badge stays 0 even if a fetch raced the ack; with ghost on
 *  the server count stands exactly as reported. */
fun tgMergeReadState(
    chat: TgChat,
    readInboxMaxId: Long = 0,
    readOutboxMaxId: Long = 0,
    stillUnread: Int = -1,
    isOpen: Boolean = false,
    ghostMode: Boolean = false,
): TgChat {
    var out = chat.copy(
        readInboxMaxId = maxOf(chat.readInboxMaxId, readInboxMaxId),
        readOutboxMaxId =
            maxOf(chat.readOutboxMaxId, readOutboxMaxId),
    )
    if (stillUnread >= 0) {
        out = out.copy(
            unread = stillUnread,
            mentionUnread = if (stillUnread == 0) {
                0
            } else out.mentionUnread,
        )
    }
    if (isOpen && !ghostMode) {
        out = out.copy(unread = 0, mentionUnread = 0)
    }
    return out
}

/** Unread after a new message event. Incoming counts unless
 *  the chat is open and being read (ghost off). Outgoing (sent
 *  from any device) clears: that device had the chat open. */
fun tgUnreadAfterMessage(
    current: Int,
    outgoing: Boolean,
    isOpen: Boolean,
    ghostMode: Boolean,
): Int = when {
    outgoing -> 0
    isOpen && !ghostMode -> 0
    else -> current + 1
}
// endregion tg-read-logic

// ── Rich-text / topic logic (pure; fixture-tested) ─────────────
// region tg-rich-logic
/** Canonical entity type for the renderer. Python already sends
 *  canonical names; this also repairs raw TL class names
 *  ("MessageEntityTextUrl" -> "text_url", not "texturl") and
 *  older aliases, which rendered as plain text before. */
fun tgNormalizeEntityType(raw: String): String =
    when (val t = raw.trim().lowercase()
        .removePrefix("messageentity")
        .removePrefix("inputmessageentity")) {
        "texturl", "link" -> "text_url"
        "mentionname", "textmention" -> "text_mention"
        "botcommand" -> "bot_command"
        "customemoji" -> "custom_emoji"
        "strike" -> "strikethrough"
        "expandableblockquote", "expandable_blockquote",
        "quote" -> "blockquote"
        else -> t
    }

/** One clamped entity span over [text] (UTF-16 offsets). */
data class TgSpan(
    val type: String,
    val start: Int,
    val end: Int,
    val url: String = "",
    val userId: Long = 0,
)

/** Entities -> clamped, non-empty spans. Out-of-range spans
 *  (truncated preview, stale entities from a previous preview)
 *  are dropped/clamped, never crash or style the wrong text
 *  beyond the string. Shared by bubbles and previews. */
fun tgEntitySpans(
    text: String,
    entities: List<TgEntity>,
): List<TgSpan> = entities.mapNotNull { entity ->
    var start = entity.offset.coerceIn(0, text.length)
    var end = (entity.offset + entity.length)
        .coerceIn(start, text.length)
    // Never split a surrogate pair (emoji) at a boundary:
    // a span starting/ending mid-pair renders as replacement
    // glyphs and can blank the styled run.
    if (start in 1 until text.length &&
        text[start].isLowSurrogate() &&
        text[start - 1].isHighSurrogate()
    ) start -= 1
    if (end in 1 until text.length &&
        text[end].isLowSurrogate() &&
        text[end - 1].isHighSurrogate()
    ) end += 1
    if (end <= start) {
        null
    } else {
        TgSpan(
            tgNormalizeEntityType(entity.type), start, end,
            entity.url, entity.userId,
        )
    }
}

/** True when [message] belongs in the open forum topic.
 *  topicId 0 on the message = header did not carry the top id;
 *  a direct reply to the topic root still belongs. */
fun tgMessageInTopic(message: TgMessage, topicId: Long): Boolean =
    topicId == 0L || message.topicId == topicId ||
        (message.topicId == 0L && message.replyToId == topicId) ||
        message.id == topicId
// endregion tg-rich-logic

/** A real Telegram chat folder (dialog filter). Archive is
 *  not a folder here: it is [TgChat.archived]. */
data class TgFolder(
    val id: Int,
    val title: String,
)

/** One entry in the stories tray. */
data class TgStory(
    val chatId: Long,
    val title: String,
    val unread: Boolean,
)

/** One global-search message hit. */
data class TgSearchHit(
    val chatId: Long,
    val chatTitle: String,
    val messageId: Long,
    val text: String,
    val date: Int,
    val entities: List<TgEntity> = emptyList(),
)

data class TgMedia(
    /** photo|video|file|voice|audio|sticker|video_sticker|
     *  video_message|gif */
    val kind: String,
    val name: String = "",
    val mime: String = "",
    val size: Long = 0,
    val duration: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val emoji: String = "",
)

data class TgEntity(
    val type: String,
    val offset: Int,
    val length: Int,
    val url: String = "",
    val userId: Long = 0,
)

data class TgButton(
    val text: String,
    /** url | callback | text | switch */
    val type: String,
    val url: String = "",
    val dataB64: String = "",
)

data class TgReaction(
    val emoji: String,
    val count: Int,
    val chosen: Boolean,
)

data class TgBotCommand(
    val command: String,
    val description: String,
)

data class TgPollAnswer(
    val text: String,
    /** Exact option bytes, base64 (SendVote wants them back). */
    val optionB64: String,
    val voters: Int = 0,
    val percent: Int = 0,
    val chosen: Boolean = false,
    val correct: Boolean = false,
)

data class TgPoll(
    val question: String,
    val answers: List<TgPollAnswer> = emptyList(),
    val totalVoters: Int = 0,
    val closed: Boolean = false,
    val multipleChoice: Boolean = false,
    val quiz: Boolean = false,
    val publicVoters: Boolean = false,
    val voted: Boolean = false,
)

data class TgContact(
    val id: Long,
    val firstName: String = "",
    val lastName: String = "",
    val name: String = "",
    val username: String = "",
    val phone: String = "",
    val online: Boolean = false,
    val mutual: Boolean = false,
    val verified: Boolean = false,
    val kind: String = "user",
)

data class TgOwnProfile(
    val id: Long = 0,
    val firstName: String = "",
    val lastName: String = "",
    val name: String = "",
    val username: String = "",
    val phone: String = "",
    val bio: String = "",
    val hasPhoto: Boolean = false,
    /** Public (fallback) photo set. */
    val hasPublicPhoto: Boolean = false,
)

data class TgSessionInfo(
    /** Authorization hash as string (exact round-trip). */
    val hash: String,
    val device: String = "",
    val platform: String = "",
    val system: String = "",
    val appName: String = "",
    val appVersion: String = "",
    val created: Long = 0,
    val active: Long = 0,
    val ip: String = "",
    val country: String = "",
    val region: String = "",
    val current: Boolean = false,
    val official: Boolean = false,
)

data class TgBlockedUser(
    val id: Long,
    val name: String = "",
    val username: String = "",
    val kind: String = "user",
    val date: Long = 0,
)

data class TgMessage(
    val id: Long,
    val text: String,
    val outgoing: Boolean,
    val date: Int,
    val senderId: Long = 0,
    val senderName: String = "",
    val replyToId: Long = 0,
    /** Forum topic root id (0 = not in a topic / unknown). */
    val topicId: Long = 0,
    val replyToText: String = "",
    val replyToSender: String = "",
    val forwardFrom: String = "",
    val views: Int = 0,
    val entities: List<TgEntity> = emptyList(),
    val media: TgMedia? = null,
    val reactions: List<TgReaction> = emptyList(),
    val buttons: List<List<TgButton>> = emptyList(),
    val replyKeyboard: List<List<String>> = emptyList(),
    val poll: TgPoll? = null,
    /** Downloaded media file in the local cache, if any. */
    val localPath: String? = null,
)

/** One forum topic (GetForumTopics). [id] is the topic root
 *  message id; history/send thread on it. */
data class TgTopic(
    val id: Long,
    val title: String,
    val unread: Int = 0,
    val pinned: Boolean = false,
    val closed: Boolean = false,
    val lastDate: Int = 0,
    val lastMessage: String = "",
    val lastEntities: List<TgEntity> = emptyList(),
)

/** One profile photo (newest first; [current] = index 0).
 *  [hasVideo] = video profile photo (poster + MP4). */
data class TgProfilePhoto(
    val id: String,
    val date: Int = 0,
    val hasVideo: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val current: Boolean = false,
    /** Downloaded file (jpg, or mp4 when [localIsVideo]). */
    val localPath: String? = null,
    val localIsVideo: Boolean = false,
)

data class TgMusicItem(
    val title: String = "",
    val performer: String = "",
    val duration: Int = 0,
    val size: Long = 0,
    val fileName: String = "",
    /** Opaque Python handle for download_music(ref, path). */
    val ref: String = "",
    /** Downloaded file in the local cache, if any. */
    val localPath: String? = null,
)

data class TgProfile(
    val id: Long,
    val title: String,
    val kind: String = "",
    val username: String = "",
    val bio: String = "",
    val phone: String = "",
    val birthday: String = "",
    val members: Long = 0,
    val online: String = "",
    val verified: Boolean = false,
    val botCommands: List<TgBotCommand> = emptyList(),
    val commonChats: Int = 0,
    val hasAvatar: Boolean = false,
    val music: String = "",
    val musicItems: List<TgMusicItem> = emptyList(),
    val profileVideos: Int = 0,
    val blocked: Boolean = false,
    val isSelf: Boolean = false,
    val firstName: String = "",
    val lastName: String = "",
    val hasPublicPhoto: Boolean = false,
    /** Downloaded avatar file in the local cache, if any. */
    val avatarPath: String? = null,
)

/** Own account identity, persisted in the per-account cache
 *  meta (meta.json) and restored before connecting, so the UI
 *  can render account name/username instantly on reopen.
 *  Refreshed from Python's "me" on every ready auth result. */
data class TgMe(
    val id: Long = 0,
    val name: String = "",
    val username: String = "",
)

/** Live download progress for one message-media or profile-music
 *  download. [speedBps] is the average since the download
 *  started (bytes/sec), as reported by Python's .progress file. */
data class TgDownloadProgress(
    val bytes: Long = 0,
    val total: Long = 0,
    val speedBps: Long = 0,
)

// ── JSON (Python contract shape; also the on-disk cache shape,
//    plus local_path) ─────────────────────────────────────────────

private fun JSONObject.flexString(key: String): String {
    if (!has(key) || isNull(key)) return ""
    return when (val v = opt(key)) {
        is String -> v
        is Boolean -> if (v) "yes" else ""
        is Number -> v.toString()
        is JSONObject -> {
            // e.g. music {title, performer}, birthday {day, month,
            // year}: join the human parts that are present.
            val parts = listOf(
                "title", "performer", "name", "artist",
            ).map { v.optString(it) }.filter { it.isNotBlank() }
            if (parts.isNotEmpty()) parts.joinToString(" - ")
            else {
                val d = v.optInt("day")
                val m = v.optInt("month")
                val y = v.optInt("year")
                listOf(d, m, y).filter { it > 0 }
                    .joinToString(".") { it.toString() }
            }
        }
        else -> ""
    }
}

private fun JSONObject.flexInt(key: String): Int {
    if (!has(key) || isNull(key)) return 0
    return when (val v = opt(key)) {
        is Number -> v.toInt()
        is Boolean -> if (v) 1 else 0
        is JSONArray -> v.length()
        is String -> v.toIntOrNull() ?: 0
        else -> 0
    }
}

/** Entity list under [key] (message "entities", dialog
 *  "last_entities", search hit "entities": one shape). */
private fun JSONObject.toEntities(key: String): List<TgEntity> =
    optJSONArray(key)?.let { arr ->
        List(arr.length()) { i ->
            val e = arr.optJSONObject(i)
                ?: return@List TgEntity("", 0, 0)
            TgEntity(
                type = tgNormalizeEntityType(e.optString("type")),
                offset = e.optInt("offset"),
                length = e.optInt("length"),
                url = e.optString("url"),
                userId = e.optLong("user_id"),
            )
        }
    } ?: emptyList()

private fun List<TgEntity>.toJsonArray(): JSONArray =
    JSONArray().apply {
        forEach { e ->
            put(JSONObject().apply {
                put("type", e.type)
                put("offset", e.offset)
                put("length", e.length)
                put("url", e.url)
                put("user_id", e.userId)
            })
        }
    }

private fun JSONObject.toChat(): TgChat = TgChat(
    id = optLong("id"),
    title = optString("title", "Chat"),
    lastMessage = optString("last"),
    unread = optInt("unread"),
    kind = optString("kind"),
    username = optString("username"),
    pinned = optBoolean("pinned"),
    archived = optBoolean("archived"),
    muted = optBoolean("muted"),
    verified = optBoolean("verified"),
    online = optBoolean("online"),
    lastDate = optInt("last_date"),
    lastOutgoing = optBoolean("last_outgoing"),
    lastEntities = toEntities("last_entities"),
    mentionUnread = optInt("mention_unread"),
    draft = optString("draft"),
    typing = optString("typing"),
    isSaved = optBoolean("is_saved"),
    folderIds = optJSONArray("folder_ids")?.let { arr ->
        List(arr.length()) { arr.optInt(it) }
    } ?: emptyList(),
    readInboxMaxId = optLong("read_inbox_max_id"),
    readOutboxMaxId = optLong("read_outbox_max_id"),
    topMessageId = optLong("top_message_id"),
    forum = optBoolean("forum"),
)

private fun TgChat.toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("title", title)
    put("last", lastMessage)
    put("unread", unread)
    put("kind", kind)
    put("username", username)
    put("pinned", pinned)
    put("archived", archived)
    put("muted", muted)
    put("verified", verified)
    put("online", online)
    put("last_date", lastDate)
    put("last_outgoing", lastOutgoing)
    put("last_entities", lastEntities.toJsonArray())
    put("mention_unread", mentionUnread)
    put("draft", draft)
    put("typing", typing)
    put("is_saved", isSaved)
    put("folder_ids", JSONArray().apply {
        folderIds.forEach { put(it) }
    })
    put("read_inbox_max_id", readInboxMaxId)
    put("read_outbox_max_id", readOutboxMaxId)
    put("top_message_id", topMessageId)
    put("forum", forum)
}

private fun JSONObject.toPoll(): TgPoll? {
    if (isNull("poll")) return null
    val p = optJSONObject("poll") ?: return null
    return TgPoll(
        question = p.optString("question"),
        answers = p.optJSONArray("answers")?.let { arr ->
            List(arr.length()) { i ->
                val a = arr.getJSONObject(i)
                TgPollAnswer(
                    text = a.optString("text"),
                    optionB64 = a.optString("option_b64"),
                    voters = a.optInt("voters"),
                    percent = a.optInt("percent"),
                    chosen = a.optBoolean("chosen"),
                    correct = a.optBoolean("correct"),
                )
            }
        } ?: emptyList(),
        totalVoters = p.optInt("total_voters"),
        closed = p.optBoolean("closed"),
        multipleChoice = p.optBoolean("multiple_choice"),
        quiz = p.optBoolean("quiz"),
        publicVoters = p.optBoolean("public_voters"),
        voted = p.optBoolean("voted"),
    )
}

private fun TgPoll.toJson(): JSONObject = JSONObject().apply {
    put("question", question)
    put("answers", JSONArray().apply {
        answers.forEach { a ->
            put(JSONObject().apply {
                put("text", a.text)
                put("option_b64", a.optionB64)
                put("voters", a.voters)
                put("percent", a.percent)
                put("chosen", a.chosen)
                put("correct", a.correct)
            })
        }
    })
    put("total_voters", totalVoters)
    put("closed", closed)
    put("multiple_choice", multipleChoice)
    put("quiz", quiz)
    put("public_voters", publicVoters)
    put("voted", voted)
}

private fun JSONObject.toContact(): TgContact = TgContact(
    id = optLong("id"),
    firstName = optString("first_name"),
    lastName = optString("last_name"),
    name = optString("name"),
    username = optString("username"),
    phone = optString("phone"),
    online = optBoolean("online"),
    mutual = optBoolean("mutual"),
    verified = optBoolean("verified"),
    kind = optString("kind", "user"),
)

private fun JSONObject.toOwnProfile(): TgOwnProfile = TgOwnProfile(
    id = optLong("id"),
    firstName = optString("first_name"),
    lastName = optString("last_name"),
    name = optString("name"),
    username = optString("username"),
    phone = optString("phone"),
    bio = optString("bio"),
    hasPhoto = optBoolean("has_photo"),
    hasPublicPhoto = optBoolean("has_public_photo"),
)

private fun JSONObject.toMessage(): TgMessage {
    val mediaObj = optJSONObject("media")
    return TgMessage(
        id = optLong("id"),
        // Fallback keys: a contract drift here rendered a
        // long formatted message as an empty bubble.
        text = optString("text").ifBlank {
            optString("message").ifBlank {
                optString("raw_text").ifBlank {
                    optString("caption")
                }
            }
        },
        outgoing = optBoolean("outgoing"),
        date = optInt("date"),
        senderId = optLong("sender_id"),
        senderName = optString("sender_name"),
        replyToId = optLong("reply_to_id"),
        topicId = optLong("topic_id"),
        replyToText = optString("reply_to_text"),
        replyToSender = optString("reply_to_sender"),
        forwardFrom = optString("forward_from"),
        views = optInt("views"),
        entities = toEntities("entities"),
        media = mediaObj?.let { m ->
            TgMedia(
                kind = m.optString("kind", "file"),
                name = m.optString("name")
                    .ifBlank { m.optString("file_name") },
                mime = m.optString("mime")
                    .ifBlank { m.optString("mime_type") },
                size = m.optLong("size"),
                duration = m.optInt("duration"),
                width = m.optInt("width"),
                height = m.optInt("height"),
                emoji = m.optString("emoji"),
            )
        },
        reactions = optJSONArray("reactions")?.let { arr ->
            List(arr.length()) { i ->
                val r = arr.getJSONObject(i)
                TgReaction(
                    emoji = r.optString("emoji"),
                    count = r.optInt("count"),
                    chosen = r.optBoolean("chosen"),
                )
            }
        } ?: emptyList(),
        buttons = optJSONArray("buttons")?.let { rows ->
            List(rows.length()) { i ->
                val row = rows.optJSONArray(i)
                if (row == null) emptyList() else List(row.length()) { j ->
                    val b = row.getJSONObject(j)
                    TgButton(
                        text = b.optString("text"),
                        type = b.optString("type", "text"),
                        url = b.optString("url"),
                        dataB64 = b.optString("data_b64"),
                    )
                }
            }
        } ?: emptyList(),
        replyKeyboard = optJSONArray("reply_keyboard")?.let { rows ->
            List(rows.length()) { i ->
                val row = rows.optJSONArray(i)
                if (row == null) emptyList() else List(row.length()) { j ->
                    row.optJSONObject(j)?.optString("text")
                        ?: row.optString(j)
                }
            }
        } ?: emptyList(),
        poll = toPoll(),
        localPath = optString("local_path")
            .takeIf { it.isNotBlank() },
    )
}

private fun TgMessage.toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("text", text)
    put("outgoing", outgoing)
    put("date", date)
    put("sender_id", senderId)
    put("sender_name", senderName)
    put("reply_to_id", replyToId)
    put("topic_id", topicId)
    put("reply_to_text", replyToText)
    put("reply_to_sender", replyToSender)
    put("forward_from", forwardFrom)
    put("views", views)
    put("entities", entities.toJsonArray())
    media?.let { m ->
        put("media", JSONObject().apply {
            put("kind", m.kind)
            put("name", m.name)
            put("mime", m.mime)
            put("size", m.size)
            put("duration", m.duration)
            put("width", m.width)
            put("height", m.height)
            put("emoji", m.emoji)
        })
    }
    put("reactions", JSONArray().apply {
        reactions.forEach { r ->
            put(JSONObject().apply {
                put("emoji", r.emoji)
                put("count", r.count)
                put("chosen", r.chosen)
            })
        }
    })
    put("buttons", JSONArray().apply {
        buttons.forEach { row ->
            put(JSONArray().apply {
                row.forEach { b ->
                    put(JSONObject().apply {
                        put("text", b.text)
                        put("type", b.type)
                        put("url", b.url)
                        put("data_b64", b.dataB64)
                    })
                }
            })
        }
    })
    put("reply_keyboard", JSONArray().apply {
        replyKeyboard.forEach { row ->
            put(JSONArray().apply {
                row.forEach { put(JSONObject().put("text", it)) }
            })
        }
    })
    poll?.let { put("poll", it.toJson()) }
    localPath?.let { put("local_path", it) }
}

private fun JSONObject.toProfile(): TgProfile = TgProfile(
    id = optLong("id"),
    title = optString("title", "Profile"),
    kind = optString("kind"),
    username = optString("username"),
    bio = optString("bio"),
    phone = optString("phone"),
    birthday = flexString("birthday"),
    members = optLong("members"),
    online = flexString("online"),
    verified = optBoolean("verified"),
    botCommands = optJSONArray("bot_commands")?.let { arr ->
        List(arr.length()) { i ->
            val c = arr.getJSONObject(i)
            TgBotCommand(
                command = c.optString("command"),
                description = c.optString("description"),
            )
        }
    } ?: emptyList(),
    commonChats = flexInt("common_chats"),
    hasAvatar = optBoolean("has_avatar"),
    music = flexString("music"),
    musicItems = optJSONArray("music_items")?.let { arr ->
        List(arr.length()) { i ->
            val m = arr.getJSONObject(i)
            TgMusicItem(
                title = m.optString("title"),
                performer = m.optString("performer"),
                duration = m.optInt("duration"),
                size = m.optLong("size"),
                fileName = m.optString("file_name"),
                ref = m.optString("ref"),
            )
        }
    } ?: emptyList(),
    profileVideos = flexInt("profile_videos"),
    blocked = optBoolean("blocked"),
    isSelf = optBoolean("is_self"),
    firstName = optString("first_name"),
    lastName = optString("last_name"),
    hasPublicPhoto = optBoolean("has_public_photo"),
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
    /** Utilities "Use Sitra" switch: false = direct HTTPS POST to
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
        // Default Telegram outbound is script-direct (not
        // Worker direct) when none is selected.
        val selected = settings.selectedOutboundId
            .ifBlank { "script-direct" }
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

    /** Direct apiw1 POST (Use Sitra off). Same packet bytes; the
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
 * Telethon (embedded CPython via Chaquopy) over the Sitra relay.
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
    /** Real chat folders from the last dialogs fetch (cached
     *  in dialogs.json beside the chats). */
    private val _folders =
        MutableStateFlow<List<TgFolder>>(emptyList())
    val folders: StateFlow<List<TgFolder>> = _folders
    /** Stories tray from the last dialogs fetch (cached). */
    private val _stories =
        MutableStateFlow<List<TgStory>>(emptyList())
    val stories: StateFlow<List<TgStory>> = _stories
    /** Global search results; see [searchAll]/[clearSearch]. */
    private val _searchHits =
        MutableStateFlow<List<TgSearchHit>>(emptyList())
    val searchHits: StateFlow<List<TgSearchHit>> = _searchHits
    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching
    // Bumped per search/clear so a slow earlier query cannot
    // overwrite a newer one's hits (or a clear).
    private var searchGeneration = 0
    private val _messages = MutableStateFlow<List<TgMessage>>(emptyList())
    val messages: StateFlow<List<TgMessage>> = _messages
    private val _openChatId = MutableStateFlow<Long?>(null)
    val openChatId: StateFlow<Long?> = _openChatId
    /** Forum topics of the open chat + open topic (null = topic
     *  list for a forum chat, or not a forum chat). */
    private val _topics =
        MutableStateFlow<List<TgTopic>>(emptyList())
    val topics: StateFlow<List<TgTopic>> = _topics
    private val _topicsLoading = MutableStateFlow(false)
    val topicsLoading: StateFlow<Boolean> = _topicsLoading
    private val _openTopic = MutableStateFlow<TgTopic?>(null)
    val openTopic: StateFlow<TgTopic?> = _openTopic
    /** All profile photos of the open profile (newest first). */
    private val _profilePhotos =
        MutableStateFlow<List<TgProfilePhoto>>(emptyList())
    val profilePhotos: StateFlow<List<TgProfilePhoto>> =
        _profilePhotos
    private val _profilePhotosLoading = MutableStateFlow(false)
    val profilePhotosLoading: StateFlow<Boolean> =
        _profilePhotosLoading
    /** Bot callback answer with alert=True: modal text. */
    private val _callbackAnswer =
        MutableStateFlow<String?>(null)
    val callbackAnswer: StateFlow<String?> = _callbackAnswer
    fun clearCallbackAnswer() { _callbackAnswer.value = null }
    /** Bumped when a callback finishes (any outcome), so the
     *  button spinner clears even on a blank answer. */
    private val _callbackTick = MutableStateFlow(0)
    val callbackTick: StateFlow<Int> = _callbackTick

    /** Profile page sits one level above chat/dialogs; App.kt's
     *  back stack steps profile -> chat/dialogs via [closeProfile],
     *  same contract as [openChatId]/[closeChat]. */
    private val _profileOpen = MutableStateFlow(false)
    val profileOpen: StateFlow<Boolean> = _profileOpen
    private val _profile = MutableStateFlow<TgProfile?>(null)
    val profile: StateFlow<TgProfile?> = _profile
    private val _profileLoading = MutableStateFlow(false)
    val profileLoading: StateFlow<Boolean> = _profileLoading
    private var profileChatId: Long? = null

    // Last open page (dialogs | chat | profile), persisted
    // per-account in cache meta.json on every navigation, so
    // leaving the utility or restarting the app reopens where
    // the user was. Title/kind/username ride along so a chat
    // or profile outside the cached dialogs still renders its
    // header instantly. [restoredForAccount] makes restore
    // once-per-account-per-process: re-entering the utility
    // with live state never refetches or re-marks read.
    private var lastPage = "dialogs"
    private var lastChatId = 0L
    private var lastChatTitle = ""
    private var lastChatKind = ""
    private var lastChatUsername = ""
    private var lastProfileId = 0L
    private var lastProfileTitle = ""
    private var lastProfileKind = ""
    private var lastProfileUsername = ""
    private var restoredForAccount: String? = null

    private val _loadingChats = MutableStateFlow(false)
    val loadingChats: StateFlow<Boolean> = _loadingChats
    private val _loadingHistory = MutableStateFlow(false)
    val loadingHistory: StateFlow<Boolean> = _loadingHistory
    private val _loadingOlder = MutableStateFlow(false)
    val loadingOlder: StateFlow<Boolean> = _loadingOlder
    private val _hasMore = MutableStateFlow(false)
    val hasMore: StateFlow<Boolean> = _hasMore
    /** Message ids with a media download in flight. */
    private val _downloading = MutableStateFlow<Set<Long>>(emptySet())
    val downloading: StateFlow<Set<Long>> = _downloading
    private val _uploading = MutableStateFlow(false)
    val uploading: StateFlow<Boolean> = _uploading
    private val _botCommands =
        MutableStateFlow<List<TgBotCommand>>(emptyList())
    val botCommands: StateFlow<List<TgBotCommand>> = _botCommands
    /** One-shot toast text (callback answers, action results). */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice
    /** One-shot URL the screen should open (callback url). */
    private val _openUrl = MutableStateFlow<String?>(null)
    val openUrl: StateFlow<String?> = _openUrl

    fun clearNotice() { _notice.value = null }

    /** Epoch ms of the last successful dialogs or history fetch
     *  for the active account (0 = never). Persisted per-account
     *  in cache meta.json; loaded on start/account switch before
     *  connecting, so "updated x ago" is right on reopen. */
    private val _lastFetchAt = MutableStateFlow(0L)
    val lastFetchAt: StateFlow<Long> = _lastFetchAt
    /** True while a poll tick (updates.GetState) is in flight;
     *  the last-fetch tag shows a spinner instead of its dot. */
    private val _pollingActive = MutableStateFlow(false)
    val pollingActive: StateFlow<Boolean> = _pollingActive

    /** Own account identity (see [TgMe]); null until known. */
    private val _me = MutableStateFlow<TgMe?>(null)
    val me: StateFlow<TgMe?> = _me

    /** In-flight download progress keyed by message id for
     *  message media. Profile music has no message id: its key
     *  is [musicProgressKey] (a stable negative hash of the
     *  music ref), so both share this one map and UI code can
     *  look music up as downloadProgress[musicProgressKey(ref)].
     *  Entries are seeded at download start (0/total) and removed
     *  when the download finishes or fails. */
    private val _downloadProgress =
        MutableStateFlow<Map<Long, TgDownloadProgress>>(emptyMap())
    val downloadProgress:
        StateFlow<Map<Long, TgDownloadProgress>> = _downloadProgress

    /** Stable negative [downloadProgress] key for a music ref. */
    fun musicProgressKey(ref: String): Long {
        val h = ref.hashCode().toLong()
        return -(if (h < 0) -h else h) - 1L
    }

    /** UI media-player stop hook: set by the screen while a
     *  player exists; invoked synchronously by [stopClient] so
     *  playback stops with the utility Stop button. */
    var onStopPlayback: (() -> Unit)? = null

    /** Ghost mode: read marks are never sent while on, so unread
     *  counts stay exactly as the server reports them. Persisted
     *  in the telegram prefs; pushed to Python on start/toggle. */
    private val _ghostMode = MutableStateFlow(false)
    val ghostMode: StateFlow<Boolean> = _ghostMode
    private var ghostLoaded = false

    fun loadGhostMode(context: Context): Boolean {
        if (!ghostLoaded) {
            ghostLoaded = true
            _ghostMode.value = context.getSharedPreferences(
                "gnet_telegram", Context.MODE_PRIVATE,
            ).getBoolean("ghost_mode", false)
        }
        return _ghostMode.value
    }

    fun setGhostMode(context: Context, enabled: Boolean) {
        appContext = context.applicationContext
        ghostLoaded = true
        _ghostMode.value = enabled
        context.getSharedPreferences(
            "gnet_telegram", Context.MODE_PRIVATE,
        ).edit().putBoolean("ghost_mode", enabled).apply()
        pushGhostMode()
        if (!enabled) {
            // Turning ghost off while a chat is open reads it now.
            _openChatId.value?.let { markRead(it) }
        }
        LogStore.log("telegram", "ghost mode $enabled")
    }

    private fun pushGhostMode() {
        val mod = module ?: return
        val enabled = _ghostMode.value
        scope.launch {
            runCatching { mod.callAttr("set_ghost_mode", enabled) }
                .onFailure {
                    LogStore.log(
                        "telegram", "set_ghost_mode: ${it.message}",
                    )
                }
        }
    }

    /** Full-screen media viewer (one back level above chat). */
    data class Viewer(
        val path: String,
        val kind: String,
        val mime: String = "",
        val name: String = "",
    )
    private val _viewer = MutableStateFlow<Viewer?>(null)
    val viewer: StateFlow<Viewer?> = _viewer
    fun openViewer(viewer: Viewer) { _viewer.value = viewer }
    fun closeViewer() { _viewer.value = null }

    /** Profile-music downloads in flight, by ref. */
    private val _musicDownloading =
        MutableStateFlow<Set<String>>(emptySet())
    val musicDownloading: StateFlow<Set<String>> = _musicDownloading
    fun clearOpenUrl() { _openUrl.value = null }

    // Polling desired state (screen visibility) vs last state sent
    // to Python; duplicates are dropped, and the desired state is
    // (re)applied once the client reaches READY.
    private var desiredPolling = false
    private var sentPolling: Boolean? = null

    private fun ensurePython(context: Context): PyObject {
        module?.let { return it }
        val startedNs = System.nanoTime()
        // Shared lock with the idle PythonPreload: a preload racing
        // this first open must not double-start the interpreter.
        // When preload won, start/import below are already done and
        // this returns in ~0ms.
        val mod = synchronized(PythonPreload.lock) {
            module?.let { return it }
            if (!Python.isStarted()) {
                Python.start(
                    AndroidPlatform(context.applicationContext),
                )
            }
            Python.getInstance().getModule("gnet_telegram")
                .also { module = it }
        }
        val ms = (System.nanoTime() - startedNs) / 1_000_000
        LogStore.log("telegram", "Python+Telethon init ${ms}ms")
        return mod
    }

    // ── Local cache ──────────────────────────────────────────────
    // filesDir/telegram_cache/<accountId>/dialogs.json,
    // messages_<chatId>.json, media/ (downloads + avatars).
    // Cache JSON uses the same shape as the Python contract (plus
    // local_path), so one parser serves both.

    private fun cacheDir(context: Context): File {
        val accountId = TelegramCredentials.activeAccountId(context)
            .ifBlank { "default" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(
            File(context.filesDir, "telegram_cache"), accountId,
        ).apply { mkdirs() }
    }

    private fun mediaDir(context: Context): File =
        File(cacheDir(context), "media").apply { mkdirs() }

    // Per-account cache meta (meta.json beside dialogs.json):
    // last successful fetch time, own account identity and the
    // last open page. Loaded synchronously on start/account
    // switch, before connecting, so reopening renders account,
    // freshness and the last chat/profile instantly from cache
    // while the refresh runs in the background.
    private fun loadMeta(context: Context) {
        runCatching {
            val file = File(cacheDir(context), "meta.json")
            if (!file.isFile) {
                _lastFetchAt.value = 0L
                _me.value = null
                clearLastPage()
                return
            }
            val obj = JSONObject(file.readText())
            _lastFetchAt.value = obj.optLong("last_fetch_at")
            val meId = obj.optLong("me_id")
            val meName = obj.optString("me_name")
            val meUsername = obj.optString("me_username")
            _me.value = if (meId != 0L || meName.isNotBlank() ||
                meUsername.isNotBlank()
            ) {
                TgMe(meId, meName, meUsername)
            } else null
            lastPage = obj.optString("last_page", "dialogs")
            lastChatId = obj.optLong("last_chat_id")
            lastChatTitle = obj.optString("last_chat_title")
            lastChatKind = obj.optString("last_chat_kind")
            lastChatUsername =
                obj.optString("last_chat_username")
            lastProfileId = obj.optLong("last_profile_id")
            lastProfileTitle =
                obj.optString("last_profile_title")
            lastProfileKind = obj.optString("last_profile_kind")
            lastProfileUsername =
                obj.optString("last_profile_username")
        }.onFailure {
            LogStore.log("telegram", "meta cache read: ${it.message}")
        }
    }

    private fun saveMeta(context: Context) {
        runCatching {
            val obj = JSONObject()
                .put("last_fetch_at", _lastFetchAt.value)
                .put("me_id", _me.value?.id ?: 0L)
                .put("me_name", _me.value?.name ?: "")
                .put("me_username", _me.value?.username ?: "")
                .put("last_page", lastPage)
                .put("last_chat_id", lastChatId)
                .put("last_chat_title", lastChatTitle)
                .put("last_chat_kind", lastChatKind)
                .put("last_chat_username", lastChatUsername)
                .put("last_profile_id", lastProfileId)
                .put("last_profile_title", lastProfileTitle)
                .put("last_profile_kind", lastProfileKind)
                .put(
                    "last_profile_username",
                    lastProfileUsername,
                )
            File(cacheDir(context), "meta.json")
                .writeText(obj.toString())
        }.onFailure {
            LogStore.log("telegram", "meta cache write: ${it.message}")
        }
    }

    private fun clearLastPage() {
        lastPage = "dialogs"
        lastChatId = 0L
        lastChatTitle = ""
        lastChatKind = ""
        lastChatUsername = ""
        lastProfileId = 0L
        lastProfileTitle = ""
        lastProfileKind = ""
        lastProfileUsername = ""
    }

    /** Remember the current navigation as the last page.
     *  The chat/profile header fields come from the dialogs
     *  list when present, else the open profile, else the
     *  previously saved header for the same id. */
    private fun persistLastPage(page: String) {
        lastPage = page
        val chatId = _openChatId.value ?: 0L
        if (chatId != 0L) {
            val chat = _chats.value.firstOrNull {
                it.id == chatId
            }
            val profile = _profile.value
                ?.takeIf { it.id == chatId }
            if (lastChatId != chatId) {
                lastChatTitle = ""
                lastChatKind = ""
                lastChatUsername = ""
            }
            lastChatId = chatId
            lastChatTitle = chat?.title
                ?: profile?.title
                ?: lastChatTitle
            lastChatKind = chat?.kind
                ?: profile?.kind ?: lastChatKind
            lastChatUsername = chat?.username
                ?: profile?.username ?: lastChatUsername
        } else {
            lastChatId = 0L
            lastChatTitle = ""
            lastChatKind = ""
            lastChatUsername = ""
        }
        val profileId = profileChatId ?: 0L
        if (page == "profile" && profileId != 0L) {
            val chat = _chats.value.firstOrNull {
                it.id == profileId
            }
            val profile = _profile.value
                ?.takeIf { it.id == profileId }
            if (lastProfileId != profileId) {
                lastProfileTitle = ""
                lastProfileKind = ""
                lastProfileUsername = ""
            }
            lastProfileId = profileId
            lastProfileTitle = profile?.title
                ?: chat?.title ?: lastProfileTitle
            lastProfileKind = profile?.kind
                ?: chat?.kind ?: lastProfileKind
            lastProfileUsername = profile?.username
                ?: chat?.username ?: lastProfileUsername
        } else {
            lastProfileId = 0L
            lastProfileTitle = ""
            lastProfileKind = ""
            lastProfileUsername = ""
        }
        appContext?.let { saveMeta(it) }
    }

    /**
     * Restore the last open page for the active account from
     * cache only: no network, no mark-read. Safe to call on
     * every entry into the Telegram utility; it applies once
     * per account per process (live state already holds the
     * page after that) and again after an account switch.
     * The background refresh runs when the client next
     * reaches READY (see [refreshOpenPage]); reopening still
     * auto-starts a stopped client via the screen, as before.
     */
    fun restoreLastSession(context: Context) {
        appContext = context.applicationContext
        loadGhostMode(context)
        val accountId =
            TelegramCredentials.activeAccountId(context)
        if (restoredForAccount == accountId) return
        restoredForAccount = accountId
        loadMeta(context)
        if (_chats.value.isEmpty()) loadCachedDialogs(context)
        when {
            lastPage == "profile" && lastProfileId != 0L -> {
                if (lastChatId != 0L) {
                    restoreOpenChat(context, lastChatId)
                }
                profileChatId = lastProfileId
                val avatar = avatarFile(context, lastProfileId)
                _profile.value = TgProfile(
                    id = lastProfileId,
                    title = lastProfileTitle
                        .ifBlank { "Profile" },
                    kind = lastProfileKind,
                    username = lastProfileUsername,
                    avatarPath = if (avatar.isFile) {
                        avatar.absolutePath
                    } else null,
                )
                _profileOpen.value = true
            }
            lastPage == "chat" && lastChatId != 0L ->
                restoreOpenChat(context, lastChatId)
            else -> return
        }
        LogStore.log(
            "telegram",
            "restored last page $lastPage " +
                "chat=$lastChatId profile=$lastProfileId",
        )
    }

    /** Open [chatId] from cache without fetching or marking
     *  read; a header stub joins the dialogs list when the
     *  chat is not in it, so the chat view can render. */
    private fun restoreOpenChat(context: Context, chatId: Long) {
        if (_chats.value.none { it.id == chatId }) {
            _chats.value = listOf(
                TgChat(
                    id = chatId,
                    title = lastChatTitle.ifBlank { "Chat" },
                    lastMessage = "",
                    unread = 0,
                    kind = lastChatKind,
                    username = lastChatUsername,
                ),
            ) + _chats.value
        }
        _openChatId.value = chatId
        _messages.value = loadCachedMessages(context, chatId)
        _hasMore.value = true
    }

    /** Background refresh of the restored/open page once the
     *  client is READY: history (+ mark-read unless ghost
     *  mode is on) and/or the profile, keeping the cached
     *  render on screen meanwhile. */
    private fun refreshOpenPage() {
        if (module == null) return
        profileChatId?.takeIf { _profileOpen.value }
            ?.let { fetchProfile(it) }
        _openChatId.value?.let { chatId ->
            val forumNoTopic = _openTopic.value == null &&
                _chats.value.firstOrNull { it.id == chatId }
                    ?.forum == true
            if (forumNoTopic) {
                loadTopics(chatId)
            } else {
                if (!_ghostMode.value) markRead(chatId)
                fetchHistory(chatId, offsetId = 0L, older = false)
            }
        }
    }

    /** Record a successful dialogs/history fetch (persisted). */
    private fun markFetched(context: Context) {
        _lastFetchAt.value = System.currentTimeMillis()
        saveMeta(context)
    }

    /** Apply Python's "me" {id,name,username} (persisted). */
    private fun applyMe(context: Context, result: JSONObject) {
        val obj = result.optJSONObject("me") ?: return
        val me = TgMe(
            id = obj.optLong("id"),
            name = obj.optString("name"),
            username = obj.optString("username"),
        )
        if (me.id == 0L && me.name.isBlank() &&
            me.username.isBlank()
        ) return
        _me.value = me
        saveMeta(context)
    }

    // ── Download progress polling ────────────────────────────────
    // Python writes <target>.progress JSON {bytes,total,
    // speed_bps} ~every 500ms and deletes it on finish; poll it
    // at 300ms while the (blocking Chaquopy) download call runs
    // on another IO thread.

    private fun setProgress(key: Long, progress: TgDownloadProgress) {
        synchronized(this) {
            _downloadProgress.value =
                _downloadProgress.value + (key to progress)
        }
    }

    private fun removeProgress(key: Long) {
        synchronized(this) {
            _downloadProgress.value = _downloadProgress.value - key
        }
    }

    private fun pollDownloadProgress(key: Long, target: File): Job =
        scope.launch {
            val progressFile = File(target.absolutePath + ".progress")
            while (true) {
                runCatching {
                    if (progressFile.isFile) {
                        val obj = JSONObject(progressFile.readText())
                        val progress = TgDownloadProgress(
                            bytes = obj.optLong("bytes"),
                            total = obj.optLong("total"),
                            speedBps = obj.optLong("speed_bps"),
                        )
                        // Only update a live entry: a racing poll
                        // after finish must not resurrect it.
                        synchronized(this@TelegramManager) {
                            if (key in _downloadProgress.value) {
                                _downloadProgress.value =
                                    _downloadProgress.value +
                                        (key to progress)
                            }
                        }
                    }
                }
                delay(300)
            }
        }

    private fun loadCachedDialogs(context: Context) {
        runCatching {
            val file = File(cacheDir(context), "dialogs.json")
            if (!file.isFile) return
            val root = JSONObject(file.readText())
            val arr = root.optJSONArray("dialogs") ?: return
            _chats.value = List(arr.length()) {
                arr.getJSONObject(it).toChat()
            }
            // Folders/stories ride in the same cache file;
            // absent in older caches -> empty, refetched live.
            root.optJSONArray("folders")?.let { folders ->
                _folders.value = List(folders.length()) { i ->
                    val f = folders.getJSONObject(i)
                    TgFolder(f.optInt("id"), f.optString("title"))
                }
            }
            root.optJSONArray("stories")?.let { stories ->
                _stories.value = List(stories.length()) { i ->
                    val s = stories.getJSONObject(i)
                    TgStory(
                        chatId = s.optLong("chat_id"),
                        title = s.optString("title"),
                        unread = s.optBoolean("unread"),
                    )
                }
            }
        }.onFailure {
            LogStore.log("telegram", "dialogs cache read: ${it.message}")
        }
    }

    private fun saveDialogsCache() {
        val context = appContext ?: return
        runCatching {
            val arr = JSONArray()
            _chats.value.forEach { arr.put(it.toJson()) }
            val folders = JSONArray()
            _folders.value.forEach { f ->
                folders.put(JSONObject().apply {
                    put("id", f.id)
                    put("title", f.title)
                })
            }
            val stories = JSONArray()
            _stories.value.forEach { s ->
                stories.put(JSONObject().apply {
                    put("chat_id", s.chatId)
                    put("title", s.title)
                    put("unread", s.unread)
                })
            }
            File(cacheDir(context), "dialogs.json").writeText(
                JSONObject()
                    .put("dialogs", arr)
                    .put("folders", folders)
                    .put("stories", stories)
                    .toString(),
            )
        }.onFailure {
            LogStore.log("telegram", "dialogs cache write: ${it.message}")
        }
    }

    private fun loadCachedMessages(
        context: Context,
        chatId: Long,
    ): List<TgMessage> = runCatching {
        val file = messagesCacheFile(context, chatId)
        if (!file.isFile) return emptyList()
        val arr = JSONObject(file.readText())
            .optJSONArray("messages") ?: return emptyList()
        List(arr.length()) { arr.getJSONObject(it).toMessage() }
            .sortedBy { it.id }
    }.getOrElse {
        LogStore.log("telegram", "messages cache read: ${it.message}")
        emptyList()
    }

    private fun messagesCacheFile(
        context: Context, chatId: Long,
    ): File {
        val topicId = _openTopic.value?.id ?: 0L
        val name = if (topicId != 0L) {
            "messages_${chatId}_topic_$topicId.json"
        } else {
            "messages_$chatId.json"
        }
        return File(cacheDir(context), name)
    }

    private fun saveMessagesCache(chatId: Long) {
        if (chatId != _openChatId.value) return
        val context = appContext ?: return
        runCatching {
            val arr = JSONArray()
            _messages.value.forEach { arr.put(it.toJson()) }
            messagesCacheFile(context, chatId)
                .writeText(
                    JSONObject().put("messages", arr).toString(),
                )
        }.onFailure {
            LogStore.log("telegram", "messages cache write: ${it.message}")
        }
    }

    /** Merge [incoming] into the open chat by id (incoming wins,
     *  but a known localPath survives a refresh that lacks it). */
    private fun mergeMessages(incoming: List<TgMessage>) {
        val byId = LinkedHashMap<Long, TgMessage>()
        _messages.value.forEach { byId[it.id] = it }
        incoming.forEach { msg ->
            val old = byId[msg.id]
            var merged = msg
            if (old != null) {
                if (merged.localPath == null) {
                    merged = merged.copy(localPath = old.localPath)
                }
                if (merged.replyToText.isBlank()) {
                    merged = merged.copy(
                        replyToText = old.replyToText,
                        replyToSender = old.replyToSender,
                    )
                }
                // A refresh/edit echo without entities must not
                // strip formatting we already rendered.
                if (merged.entities.isEmpty() &&
                    merged.text == old.text
                ) {
                    merged = merged.copy(entities = old.entities)
                }
            }
            byId[msg.id] = merged
        }
        // Negative ids are optimistic sends: keep them last,
        // not sorted to the top of history.
        _messages.value = byId.values.sortedWith(
            compareBy({ it.id < 0 }, { it.id }),
        )
    }

    private fun clearChatState() {
        _chats.value = emptyList()
        _folders.value = emptyList()
        _stories.value = emptyList()
        _searchHits.value = emptyList()
        _searching.value = false
        searchGeneration += 1
        _messages.value = emptyList()
        _openChatId.value = null
        _topics.value = emptyList()
        _openTopic.value = null
        _profilePhotos.value = emptyList()
        _profileOpen.value = false
        _profile.value = null
        profileChatId = null
        _botCommands.value = emptyList()
        _contacts.value = emptyList()
        _ownProfile.value = null
        _privacy.value = emptyMap()
        _sessions.value = emptyList()
        _blocked.value = emptyList()
        _scheduled.value = emptyList()
        _translations.value = emptyMap()
        _hasMore.value = false
        _downloadProgress.value = emptyMap()
        // In-memory last page goes too; the next restore
        // reloads it from the (possibly new) account's meta.
        clearLastPage()
        restoredForAccount = null
    }

    fun start(
        context: Context,
        apiId: Int,
        apiHash: String,
        settings: GNetSettings,
    ) {
        appContext = context.applicationContext
        loadGhostMode(context)
        val fingerprint =
            "$apiId|${apiHash.hashCode()}|" +
                settings.selectedOutboundId + "|" +
                settings.scriptIds.joinToString(",") + "|" +
                settings.useGnetFor("telegram") + "|" +
                TelegramCredentials.activeAccountId(context)
        // Instant render from cache, before any connect: meta
        // (lastFetchAt + me + last page), dialogs and the last
        // chat/profile load synchronously; the refresh below
        // runs in the background and never blocks reopening
        // on a fetch.
        restoreLastSession(context)
        if (module != null && fingerprint == startedWith &&
            _auth.value != TgAuth.IDLE && _auth.value != TgAuth.ERROR
        ) return
        startedWith = fingerprint
        _auth.value = TgAuth.STARTING
        _status.value = "Starting Telegram..."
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
                runCatching {
                    mod.callAttr("set_ghost_mode", _ghostMode.value)
                }
                val session = TelegramCredentials.loadSession(context)
                val result = JSONObject(
                    mod.callAttr(
                        "start", apiId, apiHash, session,
                    ).toString(),
                )
                applyResult(context, result)
                if (_auth.value == TgAuth.READY) {
                    applyPolling()
                    loadChats()
                    refreshOpenPage()
                }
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
                sentPolling = null
                TelegramCredentials.saveSession(context, candidate)
                clearChatState()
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
            sentPolling = null
            val state = UtilityAccounts.update(context) {
                it.copy(activeTgId = accountId)
            }
            val account = state.activeTg ?: return@launch
            startedWith = ""
            clearChatState()
            // New account's meta + dialogs instantly; start()
            // reconnects and refreshes in the background.
            loadMeta(context)
            loadCachedDialogs(context)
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
            runCatching {
                File(
                    File(context.filesDir, "telegram_cache"),
                    accountId.replace(
                        Regex("[^A-Za-z0-9._-]"), "_",
                    ),
                ).deleteRecursively()
            }
            runCatching { module?.callAttr("stop") }
            sentPolling = null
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
            clearChatState()
            _lastFetchAt.value = 0L
            _me.value = null
            _auth.value = TgAuth.IDLE
            _status.value = "Account removed"
        }
    }

    /** Pause/resume update polling with tab visibility (quota).
     *  Duplicate calls are dropped; the desired state is applied
     *  when the client next reaches READY. */
    fun setPolling(active: Boolean) {
        desiredPolling = active
        if (!active) _pollingActive.value = false
        applyPolling()
    }

    private fun applyPolling() {
        val mod = module ?: return
        if (sentPolling == desiredPolling) return
        val target = desiredPolling
        sentPolling = target
        scope.launch {
            runCatching { mod.callAttr("set_polling", target) }
                .onFailure {
                    if (sentPolling == target) sentPolling = null
                    LogStore.log(
                        "telegram", "set_polling: ${it.message}",
                    )
                }
        }
    }

    /** Utilities stop button: stop the Python client + polling
     *  until the utility is opened again (TelegramScreen then
     *  auto-starts). Account, session, cached dialogs/messages
     *  and the open chat are all kept: Stop is not log-out and
     *  never removes the account. */
    fun stopClient() {
        // Stop UI playback immediately, before the async client
        // teardown below.
        runCatching { onStopPlayback?.invoke() }
            .onFailure {
                LogStore.log(
                    "telegram", "onStopPlayback: ${it.message}",
                )
            }
        desiredPolling = false
        scope.launch {
            runCatching { module?.callAttr("stop") }
            sentPolling = null
            startedWith = ""
            _viewer.value = null
            _auth.value = TgAuth.IDLE
            _status.value = "Stopped"
            _error.value = null
            LogStore.log(
                "telegram",
                "client stopped (account/session kept)",
            )
        }
    }

    /** Mark a chat read on the server and clear its unread
     *  badge. No-op in ghost mode (badge stays as the server
     *  reports it). Optimistic clear, reverted if the ack
     *  fails -- previously a failed ack left the badge cleared
     *  locally until the next dialogs fetch resurrected it. */
    fun markRead(chatId: Long) {
        if (_ghostMode.value) return
        val previous = _chats.value.firstOrNull { it.id == chatId }
        if (previous != null &&
            (previous.unread > 0 || previous.mentionUnread > 0)
        ) {
            updateChat(chatId) {
                tgMergeReadState(
                    it, readInboxMaxId = it.topMessageId,
                    stillUnread = 0,
                )
            }
        }
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("mark_read", chatId, 0L).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
            }.onFailure {
                if (previous != null) {
                    updateChat(chatId) { current ->
                        // Only restore if nothing newer landed.
                        if (current.unread == 0 &&
                            current.mentionUnread == 0
                        ) {
                            current.copy(
                                unread = previous.unread,
                                mentionUnread =
                                    previous.mentionUnread,
                            )
                        } else current
                    }
                }
                LogStore.log("telegram", "mark_read: ${it.message}")
            }
        }
    }

    // ── Chat actions ─────────────────────────────────────────────
    // pin/archive/mute/delete/clear/mark-read: optimistic local
    // update + dialogs-cache persist immediately, Python call in
    // the background, field-level revert + log + notice on
    // failure (including "client not started": nothing is kept
    // that the server never confirmed, except local drafts).

    private fun updateChat(id: Long, transform: (TgChat) -> TgChat) {
        _chats.value = _chats.value.map {
            if (it.id == id) transform(it) else it
        }
        saveDialogsCache()
    }

    private fun chatAction(
        id: Long,
        label: String,
        apply: (TgChat) -> TgChat,
        revert: (TgChat) -> TgChat,
        pyName: String,
        vararg pyArgs: Any,
    ) {
        if (_chats.value.none { it.id == id }) return
        updateChat(id, apply)
        val mod = module
        val context = appContext
        if (mod == null || context == null) {
            updateChat(id, revert)
            LogStore.log(
                "telegram", "$label chat=$id: client not started",
            )
            _notice.value = "Telegram is not connected"
            return
        }
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(pyName, *pyArgs).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
            }.onFailure {
                updateChat(id, revert)
                LogStore.log(
                    "telegram", "$label chat=$id: ${it.message}",
                )
                _notice.value = "$label failed: ${it.message}"
            }
        }
    }

    fun pinChat(id: Long, pinned: Boolean) {
        val previous = _chats.value
            .firstOrNull { it.id == id }?.pinned ?: return
        chatAction(
            id, "Pin",
            apply = { it.copy(pinned = pinned) },
            revert = { it.copy(pinned = previous) },
            pyName = "pin_chat", id, pinned,
        )
    }

    fun archiveChat(id: Long, archived: Boolean) {
        val previous = _chats.value
            .firstOrNull { it.id == id }?.archived ?: return
        chatAction(
            id, "Archive",
            apply = { it.copy(archived = archived) },
            revert = { it.copy(archived = previous) },
            pyName = "archive_chat", id, archived,
        )
    }

    fun muteChat(id: Long, muted: Boolean) {
        val previous = _chats.value
            .firstOrNull { it.id == id }?.muted ?: return
        chatAction(
            id, "Mute",
            apply = { it.copy(muted = muted) },
            revert = { it.copy(muted = previous) },
            pyName = "mute_chat", id, muted,
        )
    }

    /** Explicit user "mark as read": clears unread + mentions
     *  locally and acks on the server even in ghost mode (the
     *  tap is consent for this chat; automatic marking in
     *  [markRead] still respects ghost mode). */
    fun markChatRead(id: Long) {
        val previous = _chats.value
            .firstOrNull { it.id == id } ?: return
        chatAction(
            id, "Mark read",
            apply = {
                tgMergeReadState(
                    it, readInboxMaxId = it.topMessageId,
                    stillUnread = 0,
                )
            },
            revert = {
                it.copy(
                    unread = previous.unread,
                    mentionUnread = previous.mentionUnread,
                )
            },
            pyName = "mark_read", id, 0L, true,
        )
    }

    /** Delete the chat for me / leave the group (never for
     *  everyone). Optimistically removes the row (and closes
     *  it if open); restores it at its old index on failure. */
    fun deleteChat(id: Long) {
        val index = _chats.value.indexOfFirst { it.id == id }
        if (index < 0) return
        val previous = _chats.value[index]
        val wasOpen = _openChatId.value == id
        val previousMessages = _messages.value
        _chats.value = _chats.value.filterNot { it.id == id }
        if (wasOpen) {
            _openChatId.value = null
            _profileOpen.value = false
            profileChatId = null
            _messages.value = emptyList()
            _hasMore.value = false
            persistLastPage("dialogs")
        }
        saveDialogsCache()
        fun revert() {
            if (_chats.value.none { it.id == id }) {
                val restored = _chats.value.toMutableList()
                restored.add(
                    index.coerceAtMost(restored.size), previous,
                )
                _chats.value = restored
            }
            if (wasOpen && _openChatId.value == null) {
                _openChatId.value = id
                _messages.value = previousMessages
                persistLastPage("chat")
            }
            saveDialogsCache()
        }
        val mod = module
        val context = appContext
        if (mod == null || context == null) {
            revert()
            LogStore.log(
                "telegram", "delete chat=$id: client not started",
            )
            _notice.value = "Telegram is not connected"
            return
        }
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("delete_chat", id).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
                // Confirmed: drop the cached history too.
                runCatching {
                    File(cacheDir(context), "messages_$id.json")
                        .delete()
                }
            }.onFailure {
                revert()
                LogStore.log(
                    "telegram", "delete chat=$id: ${it.message}",
                )
                _notice.value = "Delete failed: ${it.message}"
            }
        }
    }

    /** Empty the history, keep the chat. Optimistically clears
     *  the preview/unread (and the open message list); restores
     *  them on failure. */
    fun clearHistory(id: Long) {
        val previous = _chats.value
            .firstOrNull { it.id == id } ?: return
        val wasOpen = _openChatId.value == id
        val previousMessages = _messages.value
        updateChat(id) {
            it.copy(
                lastMessage = "",
                lastEntities = emptyList(),
                lastDate = 0,
                lastOutgoing = false,
                unread = 0,
                mentionUnread = 0,
            )
        }
        if (wasOpen) {
            _messages.value = emptyList()
            saveMessagesCache(id)
        }
        fun revert() {
            updateChat(id) {
                it.copy(
                    lastMessage = previous.lastMessage,
                    lastEntities = previous.lastEntities,
                    lastDate = previous.lastDate,
                    lastOutgoing = previous.lastOutgoing,
                    unread = previous.unread,
                    mentionUnread = previous.mentionUnread,
                )
            }
            if (wasOpen && _openChatId.value == id &&
                _messages.value.isEmpty()
            ) {
                _messages.value = previousMessages
                saveMessagesCache(id)
            }
        }
        val mod = module
        val context = appContext
        if (mod == null || context == null) {
            revert()
            LogStore.log(
                "telegram",
                "clear history chat=$id: client not started",
            )
            _notice.value = "Telegram is not connected"
            return
        }
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("clear_history", id).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
            }.onFailure {
                revert()
                LogStore.log(
                    "telegram",
                    "clear history chat=$id: ${it.message}",
                )
                _notice.value =
                    "Clear history failed: ${it.message}"
            }
        }
    }

    /** Global message search. Blank query clears. A newer
     *  search/clear supersedes an in-flight one. */
    fun searchAll(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            clearSearch()
            return
        }
        val generation = ++searchGeneration
        _searching.value = true
        val mod = module
        val context = appContext
        if (mod == null || context == null) {
            _searching.value = false
            _searchHits.value = emptyList()
            LogStore.log("telegram", "search: client not started")
            _notice.value = "Telegram is not connected"
            return
        }
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("search_all", trimmed).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
                markFetched(context)
                val arr = result.optJSONArray("hits")
                val hits = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val h = arr.getJSONObject(i)
                            add(
                                TgSearchHit(
                                    chatId = h.optLong("chat_id"),
                                    chatTitle =
                                        h.optString("chat_title"),
                                    messageId =
                                        h.optLong("message_id"),
                                    text = h.optString("text"),
                                    date = h.optInt("date"),
                                    entities =
                                        h.toEntities("entities"),
                                ),
                            )
                        }
                    }
                }
                if (generation == searchGeneration) {
                    _searchHits.value = hits
                }
            }.onFailure {
                if (generation == searchGeneration) {
                    _searchHits.value = emptyList()
                }
                LogStore.log("telegram", "search: ${it.message}")
                _notice.value = "Search failed: ${it.message}"
            }
            if (generation == searchGeneration) {
                _searching.value = false
            }
        }
    }

    fun clearSearch() {
        searchGeneration += 1
        _searchHits.value = emptyList()
        _searching.value = false
    }

    private var draftSaveJob: Job? = null

    /** Local-only draft: updates the chat row immediately and
     *  persists it in the dialogs cache (debounced, so typing
     *  is not a file write per keystroke). No network; a later
     *  dialogs refresh keeps it while the server draft is
     *  blank (see loadChats). */
    fun setLocalDraft(id: Long, text: String) {
        if (_chats.value.none { it.id == id }) return
        _chats.value = _chats.value.map {
            if (it.id == id) it.copy(draft = text) else it
        }
        draftSaveJob?.cancel()
        draftSaveJob = scope.launch {
            delay(300)
            saveDialogsCache()
        }
    }

    fun editMessage(messageId: Long, text: String) {
        val chatId = _openChatId.value ?: return
        if (text.isBlank()) return
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(
                        "edit_message", chatId, messageId,
                        text.trim(),
                    ).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
                // Contract: returns the edited message JSON,
                // either wrapped in "message" or bare.
                val updated = result.optJSONObject("message")
                    ?: result.takeIf { it.has("text") }
                if (updated != null) {
                    mergeMessages(listOf(updated.toMessage()))
                } else {
                    _messages.value = _messages.value.map {
                        if (it.id == messageId) {
                            it.copy(text = text.trim())
                        } else it
                    }
                }
                saveMessagesCache(chatId)
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    /** Copy a cached file into Downloads/Sitra (all file types).
     *  API 29+ via MediaStore RELATIVE_PATH Download/g-net;
     *  older APIs write the public Downloads folder directly
     *  (needs the legacy storage permission, so it can fail
     *  there and reports so instead of pretending). */
    fun saveToDownloads(path: String, name: String, mime: String) {
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val source = File(path)
                require(source.isFile) { "File not downloaded yet" }
                val displayName = name.substringAfterLast('/')
                    .ifBlank { source.name }
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(
                            MediaStore.Downloads.DISPLAY_NAME,
                            displayName,
                        )
                        put(
                            MediaStore.Downloads.MIME_TYPE,
                            mime.ifBlank {
                                "application/octet-stream"
                            },
                        )
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS +
                                "/Sitra",
                        )
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        values,
                    ) ?: throw IllegalStateException(
                        "MediaStore insert failed",
                    )
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            source.inputStream().use {
                                it.copyTo(out)
                            }
                        } ?: throw IllegalStateException(
                            "Cannot open Downloads entry",
                        )
                        values.clear()
                        values.put(
                            MediaStore.Downloads.IS_PENDING, 0,
                        )
                        resolver.update(uri, values, null, null)
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment
                            .getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOWNLOADS,
                            ),
                        "Sitra",
                    ).apply { mkdirs() }
                    source.copyTo(
                        File(dir, displayName), overwrite = true,
                    )
                }
                _notice.value = "Saved to Downloads/Sitra"
                LogStore.log(
                    "telegram", "saved $displayName to Downloads",
                )
            }.onFailure {
                _notice.value = "Save failed: ${it.message}"
                LogStore.log(
                    "telegram", "save to downloads: ${it.message}",
                )
            }
        }
    }

    /** Download one profile-music item into the cache.
     *  Progress: [downloadProgress] at [musicProgressKey]. */
    fun downloadMusic(item: TgMusicItem) {
        val mod = module ?: return
        val context = appContext ?: return
        if (item.ref in _musicDownloading.value) return
        _musicDownloading.value = _musicDownloading.value + item.ref
        val rawName = item.fileName
            .substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank {
                (item.title.ifBlank { "music" })
                    .replace(Regex("[^A-Za-z0-9._-]"), "_") +
                    ".mp3"
            }
        val target = File(
            mediaDir(context),
            "music_${item.ref.hashCode()}_$rawName",
        )
        val progressKey = musicProgressKey(item.ref)
        setProgress(
            progressKey,
            TgDownloadProgress(bytes = 0, total = item.size),
        )
        val poller = pollDownloadProgress(progressKey, target)
        scope.launch {
            try {
                runCatching {
                    val result = JSONObject(
                        mod.callAttr(
                            "download_music", item.ref,
                            target.absolutePath,
                        ).toString(),
                    )
                    resultError(result)?.let {
                        throw IllegalStateException(it)
                    }
                    saveSession(context, result)
                    val path = result.optString("path")
                        .ifBlank { target.absolutePath }
                    _profile.value = _profile.value?.let { profile ->
                        profile.copy(
                            musicItems = profile.musicItems.map {
                                if (it.ref == item.ref) {
                                    it.copy(localPath = path)
                                } else it
                            },
                        )
                    }
                }.onFailure { fail(it, keepAuth = true) }
            } finally {
                poller.cancel()
                removeProgress(progressKey)
                _musicDownloading.value =
                    _musicDownloading.value - item.ref
            }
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

    /**
     * Log out the active account from Sitra. By default this
     * is LOCAL ONLY: the session stays valid server-side (it
     * can be re-imported / used elsewhere); only the local
     * copy + cached chats/messages/media/meta are removed.
     * Server-side termination (auth.LogOut) happens only when
     * [terminate] is true (the confirm dialog's checkbox).
     * Either way the client is stopped first so it cannot
     * re-save the session, state is cleared, and auth goes to
     * WAIT_PHONE so the screen shows the login page. The
     * account slot (name/api pair) is kept for re-login.
     */
    fun logOut(terminate: Boolean = false) {
        val context = appContext ?: return
        runCatching { onStopPlayback?.invoke() }
        scope.launch {
            if (terminate) {
                runCatching {
                    module?.let {
                        val result = JSONObject(
                            it.callAttr("log_out").toString(),
                        )
                        resultError(result)?.let { err ->
                            LogStore.log(
                                "telegram", "log_out: $err",
                            )
                        }
                    }
                }.onFailure {
                    LogStore.log(
                        "telegram",
                        "log_out failed: ${it.message}",
                    )
                }
            }
            // Stop the client either way: after termination it
            // is unauthorized, and for local-only removal it
            // must not keep polling or re-save the session.
            runCatching { module?.callAttr("stop") }
            sentPolling = null
            startedWith = ""
            // Wipe this account's cache dir (dialogs, messages,
            // media, meta) before clearing the session, while
            // cacheDir still resolves to this account.
            runCatching { cacheDir(context).deleteRecursively() }
                .onFailure {
                    LogStore.log(
                        "telegram",
                        "cache wipe: ${it.message}",
                    )
                }
            TelegramCredentials.clearSession(context)
            clearChatState()
            _viewer.value = null
            _lastFetchAt.value = 0L
            _me.value = null
            _loadingChats.value = false
            _error.value = null
            _auth.value = TgAuth.WAIT_PHONE
            _status.value = "Waiting for phone number"
            LogStore.log(
                "telegram",
                "logged out (terminate=$terminate), " +
                    "cache cleared",
            )
        }
    }

    fun resetSession() {
        val context = appContext
        scope.launch {
            runCatching { module?.callAttr("stop") }
            sentPolling = null
            context?.let {
                TelegramCredentials.clearSession(it)
                _me.value = null
                // Back to the login page: no last page to
                // restore until the next login navigates.
                clearLastPage()
                saveMeta(it)
            }
            startedWith = ""
            clearChatState()
            _auth.value = TgAuth.IDLE
            _status.value = "Session reset"
            _error.value = null
        }
    }

    fun loadChats() {
        val mod = module ?: return
        val context = appContext ?: return
        if (_loadingChats.value) return
        _loadingChats.value = true
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("dialogs", 100).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                val arr = result.optJSONArray("dialogs")
                // Local-only state the server payload must not
                // wipe: an unsynced local draft (setLocalDraft
                // never hits the network) and live typing.
                // A non-blank server draft wins (another device
                // may have newer text).
                val localById = _chats.value.associateBy { it.id }
                val fetched = buildList {
                    if (arr != null) for (i in 0 until arr.length()) {
                        var chat = arr.getJSONObject(i).toChat()
                        val local = localById[chat.id]
                        if (local != null) {
                            if (chat.draft.isBlank() &&
                                local.draft.isNotBlank()
                            ) {
                                chat = chat.copy(draft = local.draft)
                            }
                            if (local.typing.isNotBlank()) {
                                chat = chat.copy(
                                    typing = local.typing,
                                )
                            }
                            // Read ids are monotonic: a dialogs
                            // page fetched before a read update
                            // landed must not rewind ticks, and
                            // the open chat (ghost off) is being
                            // read, so its badge must not
                            // resurrect while the ack is in
                            // flight. Ghost on: server count
                            // stands.
                            chat = tgMergeReadState(
                                chat,
                                readInboxMaxId =
                                    local.readInboxMaxId,
                                readOutboxMaxId =
                                    local.readOutboxMaxId,
                                isOpen =
                                    chat.id == _openChatId.value,
                                ghostMode = _ghostMode.value,
                            )
                        }
                        add(chat)
                    }
                }
                result.optJSONArray("folders")?.let { folders ->
                    _folders.value = List(folders.length()) { i ->
                        val f = folders.getJSONObject(i)
                        TgFolder(
                            f.optInt("id"), f.optString("title"),
                        )
                    }
                }
                result.optJSONArray("stories")?.let { stories ->
                    _stories.value = List(stories.length()) { i ->
                        val s = stories.getJSONObject(i)
                        TgStory(
                            chatId = s.optLong("chat_id"),
                            title = s.optString("title"),
                            unread = s.optBoolean("unread"),
                        )
                    }
                }
                // Keep the open chat listed even when the
                // dialogs page lacks it (restored stub, or a
                // chat opened from a profile): dropping it
                // would dump the user back to the list.
                val openId = _openChatId.value
                val openStub = openId?.let { id ->
                    _chats.value.firstOrNull { it.id == id }
                }
                _chats.value = if (openStub != null &&
                    fetched.none { it.id == openId }
                ) {
                    listOf(openStub) + fetched
                } else fetched
                saveDialogsCache()
                markFetched(context)
            }.onFailure { fail(it, keepAuth = true) }
            _loadingChats.value = false
        }
    }

    fun openChat(chatId: Long) {
        if (_openChatId.value != chatId) {
            _translations.value = emptyMap()
            _scheduled.value = emptyList()
        }
        _openChatId.value = chatId
        _profileOpen.value = false
        profileChatId = null
        _botCommands.value = emptyList()
        val context = appContext
        // A chat opened from a profile may not be in the
        // dialogs list; stub it in so the chat view renders
        // (header from the profile) instead of falling back
        // to the list.
        if (_chats.value.none { it.id == chatId }) {
            val profile = _profile.value
                ?.takeIf { it.id == chatId }
            _chats.value = listOf(
                TgChat(
                    id = chatId,
                    title = profile?.title ?: "Chat",
                    lastMessage = "",
                    unread = 0,
                    kind = profile?.kind ?: "",
                    username = profile?.username ?: "",
                ),
            ) + _chats.value
        }
        persistLastPage("chat")
        _openTopic.value = null
        _topics.value = emptyList()
        val isForum = _chats.value
            .firstOrNull { it.id == chatId }?.forum == true
        if (isForum) {
            // Forum: topics list first; history loads per topic.
            _messages.value = emptyList()
            _hasMore.value = false
            loadTopics(chatId)
            return
        }
        // Instant history from cache, refreshed in background.
        _messages.value = if (context != null) {
            loadCachedMessages(context, chatId)
        } else emptyList()
        _hasMore.value = true
        // Ghost off: opening reads the chat (server mark + badge
        // cleared). Ghost on: unread stays as the server has it.
        if (!_ghostMode.value) markRead(chatId)
        fetchHistory(chatId, offsetId = 0L, older = false)
    }

    fun loadTopics(chatId: Long) {
        val mod = module ?: return
        val context = appContext ?: return
        _topicsLoading.value = true
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("topics", chatId).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
                markFetched(context)
                if (chatId != _openChatId.value) {
                    return@runCatching
                }
                val arr = result.optJSONArray("topics")
                _topics.value = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val t = arr.getJSONObject(i)
                            add(
                                TgTopic(
                                    id = t.optLong("id"),
                                    title = t.optString(
                                        "title", "Topic",
                                    ),
                                    unread = t.optInt("unread"),
                                    pinned =
                                        t.optBoolean("pinned"),
                                    closed =
                                        t.optBoolean("closed"),
                                    lastDate =
                                        t.optInt("last_date"),
                                    lastMessage =
                                        t.optString("last"),
                                    lastEntities =
                                        t.toEntities(
                                            "last_entities",
                                        ),
                                ),
                            )
                        }
                    }
                }
                LogStore.log(
                    "telegram",
                    "topics chat=$chatId count=${_topics.value.size}",
                )
            }.onFailure { fail(it, keepAuth = true) }
            _topicsLoading.value = false
        }
    }

    /** Open one forum topic: its thread, composer sends into it. */
    fun openTopic(topic: TgTopic) {
        val chatId = _openChatId.value ?: return
        _openTopic.value = topic
        _translations.value = emptyMap()
        val context = appContext
        _messages.value = if (context != null) {
            loadCachedMessages(context, chatId)
        } else emptyList()
        _hasMore.value = true
        if (!_ghostMode.value) markRead(chatId)
        fetchHistory(chatId, offsetId = 0L, older = false)
    }

    /** Back from a topic to the topics list. */
    fun closeTopic() {
        val chatId = _openChatId.value ?: return
        _openTopic.value = null
        _messages.value = emptyList()
        _hasMore.value = false
        loadTopics(chatId)
    }

    fun closeChat() {
        _openChatId.value = null
        _topics.value = emptyList()
        _openTopic.value = null
        _profileOpen.value = false
        _profile.value = null
        profileChatId = null
        _messages.value = emptyList()
        _hasMore.value = false
        persistLastPage("dialogs")
    }

    /** Fetch the next 20 messages older than the oldest loaded. */
    fun loadOlder() {
        val chatId = _openChatId.value ?: return
        if (!_hasMore.value || _loadingOlder.value ||
            _loadingHistory.value
        ) return
        val oldest = _messages.value
            .filter { it.id > 0 }.minOfOrNull { it.id } ?: return
        fetchHistory(chatId, offsetId = oldest, older = true)
    }

    private fun fetchHistory(
        chatId: Long,
        offsetId: Long,
        older: Boolean,
    ) {
        val mod = module ?: return
        val context = appContext ?: return
        if (older) _loadingOlder.value = true
        else _loadingHistory.value = true
        scope.launch {
            runCatching {
                val topicId = _openTopic.value?.id ?: 0L
                val result = JSONObject(
                    mod.callAttr(
                        "history", chatId, 20, offsetId, topicId,
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                markFetched(context)
                if (result.has("read_outbox_max_id") ||
                    result.has("read_inbox_max_id")
                ) {
                    updateChat(chatId) {
                        tgMergeReadState(
                            it,
                            readInboxMaxId =
                                result.optLong("read_inbox_max_id"),
                            readOutboxMaxId =
                                result.optLong("read_outbox_max_id"),
                            stillUnread = if (result.has("unread")) {
                                result.optInt("unread")
                            } else -1,
                            isOpen = chatId == _openChatId.value,
                            ghostMode = _ghostMode.value,
                        )
                    }
                }
                if (chatId != _openChatId.value ||
                    topicId != (_openTopic.value?.id ?: 0L)
                ) return@runCatching
                val arr = result.optJSONArray("messages")
                val fetched = buildList {
                    if (arr != null) for (i in 0 until arr.length()) {
                        add(arr.getJSONObject(i).toMessage())
                    }
                }
                fetched.filter { it.text.length > 500 }
                    .forEach { msg ->
                        LogStore.log(
                            "telegram",
                            "rich msg id=${msg.id} " +
                                "textLen=${msg.text.length} " +
                                "entities=${msg.entities.size} " +
                                "types=" + msg.entities
                                .map { it.type }.distinct(),
                        )
                    }
                mergeMessages(fetched)
                _hasMore.value = if (result.has("has_more")) {
                    result.optBoolean("has_more")
                } else fetched.size >= 20
                saveMessagesCache(chatId)
            }.onFailure { fail(it, keepAuth = true) }
            if (older) _loadingOlder.value = false
            else _loadingHistory.value = false
        }
    }

    fun sendText(
        text: String,
        replyToId: Long = 0L,
        quoteText: String = "",
    ) {
        val chatId = _openChatId.value ?: return
        if (text.isBlank()) return
        val mod = module ?: return
        val context = appContext ?: return
        val topicId = _openTopic.value?.id ?: 0L
        // Optimistic bubble: a bot command / reply-keyboard tap
        // must show in the chat at once, not only when the slow
        // relay round trip lands. Negative temp id, removed when
        // the real message merges (or on failure).
        val optimisticId = -System.currentTimeMillis()
        _messages.value = _messages.value + TgMessage(
            id = optimisticId,
            text = text.trim(),
            outgoing = true,
            date = (System.currentTimeMillis() / 1000).toInt(),
            replyToId = replyToId,
            topicId = topicId,
        )
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(
                        "send_message", chatId, text.trim(),
                        replyToId, quoteText, topicId,
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                _messages.value = _messages.value
                    .filterNot { it.id == optimisticId }
                result.optJSONObject("message")?.let {
                    val sent = it.toMessage()
                    mergeMessages(listOf(sent))
                    saveMessagesCache(chatId)
                    // Row tick: newest is mine, not yet read
                    // (readOutbox stays behind topMessageId
                    // until a read_outbox update / fetch).
                    updateChat(chatId) { chat ->
                        chat.copy(
                            lastMessage = previewOf(sent),
                            // Entities must move with the preview
                            // text; leaving the previous message's
                            // spans styled the new text wrongly
                            // (rich preview broken after sending).
                            lastEntities = if (
                                sent.text.isNotBlank()
                            ) {
                                sent.entities
                            } else emptyList(),
                            lastDate = sent.date,
                            lastOutgoing = true,
                            topMessageId =
                                maxOf(chat.topMessageId, sent.id),
                            unread = 0,
                            mentionUnread = 0,
                            draft = "",
                        )
                    }
                }
            }.onFailure {
                _messages.value = _messages.value
                    .filterNot { msg -> msg.id == optimisticId }
                fail(it, keepAuth = true)
            }
        }
    }

    /** [emoji] blank removes my reaction. */
    fun react(messageId: Long, emoji: String) {
        val chatId = _openChatId.value ?: return
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(
                        "react", chatId, messageId, emoji,
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                val updated = result.optJSONObject("message")
                if (updated != null) {
                    mergeMessages(listOf(updated.toMessage()))
                } else {
                    // Local toggle: drop my old choice, add new.
                    _messages.value = _messages.value.map { msg ->
                        if (msg.id != messageId) msg else {
                            val kept = msg.reactions.mapNotNull { r ->
                                when {
                                    r.chosen && r.count <= 1 -> null
                                    r.chosen -> r.copy(
                                        count = r.count - 1,
                                        chosen = false,
                                    )
                                    else -> r
                                }
                            }.toMutableList()
                            if (emoji.isNotBlank()) {
                                val i = kept.indexOfFirst {
                                    it.emoji == emoji
                                }
                                if (i >= 0) {
                                    kept[i] = kept[i].copy(
                                        count = kept[i].count + 1,
                                        chosen = true,
                                    )
                                } else {
                                    kept.add(TgReaction(emoji, 1, true))
                                }
                            }
                            msg.copy(reactions = kept)
                        }
                    }
                }
                saveMessagesCache(chatId)
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    fun deleteMessages(ids: List<Long>, revoke: Boolean) {
        val chatId = _openChatId.value ?: return
        if (ids.isEmpty()) return
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(
                        "delete_messages", chatId,
                        ids.joinToString(","), revoke,
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                _messages.value = _messages.value
                    .filterNot { it.id in ids }
                saveMessagesCache(chatId)
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    fun forwardMessages(
        fromChatId: Long,
        toChatId: Long,
        ids: List<Long>,
        hideSender: Boolean = false,
        noCaption: Boolean = false,
    ) {
        if (ids.isEmpty()) return
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(
                        "forward_messages", fromChatId, toChatId,
                        ids.joinToString(","), hideSender,
                        noCaption,
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                _notice.value = "Forwarded"
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    /** Download a message's media into the cache; marks
     *  [TgMessage.localPath] and persists it. Progress:
     *  [downloadProgress] keyed by message id. */
    fun downloadMedia(message: TgMessage) {
        val chatId = _openChatId.value ?: return
        val mod = module ?: return
        val context = appContext ?: return
        if (message.id in _downloading.value) return
        _downloading.value = _downloading.value + message.id
        val media = message.media
        val rawName = media?.name.orEmpty()
            .substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val mime = media?.mime.orEmpty()
        val ext = when {
            rawName.contains('.') -> ""
            media?.kind == "sticker_tgs" ||
                mime == "application/x-tgsticker" -> ".tgs"
            mime == "image/gif" -> ".gif"
            mime == "image/webp" -> ".webp"
            mime == "image/png" -> ".png"
            mime.startsWith("image/") -> ".jpg"
            mime == "audio/ogg" -> ".ogg"
            mime.startsWith("audio/") -> ".mp3"
            mime.startsWith("video/") -> ".mp4"
            media?.kind == "photo" -> ".jpg"
            media?.kind == "sticker" -> ".webp"
            media?.kind == "voice" -> ".ogg"
            media?.kind == "audio" -> ".mp3"
            media?.kind == "gif" ||
                media?.kind?.contains("video") == true ->
                ".mp4"
            else -> ".bin"
        }
        val fileName = "msg_${chatId}_${message.id}_" +
            rawName.ifBlank { media?.kind ?: "file" } + ext
        val target = File(mediaDir(context), fileName)
        setProgress(
            message.id,
            TgDownloadProgress(bytes = 0, total = media?.size ?: 0),
        )
        val poller = pollDownloadProgress(message.id, target)
        scope.launch {
            try {
                runCatching {
                    val result = JSONObject(
                        mod.callAttr(
                            "download_media", chatId, message.id,
                            target.absolutePath,
                        ).toString(),
                    )
                    resultError(result)?.let {
                        throw IllegalStateException(it)
                    }
                    saveSession(context, result)
                    val path = result.optString("path")
                        .ifBlank { target.absolutePath }
                    _messages.value = _messages.value.map { msg ->
                        if (msg.id != message.id) msg else msg.copy(
                            localPath = path,
                            media = msg.media?.copy(
                                name = result.optString("name")
                                    .ifBlank { msg.media.name },
                                mime = result.optString("mime")
                                    .ifBlank { msg.media.mime },
                                size = result.optLong("size")
                                    .takeIf { it > 0 }
                                    ?: msg.media.size,
                            ),
                        )
                    }
                    saveMessagesCache(chatId)
                }.onFailure { fail(it, keepAuth = true) }
            } finally {
                poller.cancel()
                removeProgress(message.id)
                _downloading.value = _downloading.value - message.id
            }
        }
    }

    /** Copy [uri] into the cache, then upload it to the open
     *  chat with [caption] (the composer draft). */
    fun uploadFile(uri: Uri, caption: String) {
        val chatId = _openChatId.value ?: return
        val mod = module ?: return
        val context = appContext ?: return
        if (_uploading.value) return
        _uploading.value = true
        scope.launch {
            runCatching {
                var name = "file"
                context.contentResolver.query(
                    uri, null, null, null, null,
                )?.use { cursor ->
                    val idx = cursor.getColumnIndex(
                        OpenableColumns.DISPLAY_NAME,
                    )
                    if (idx >= 0 && cursor.moveToFirst()) {
                        name = cursor.getString(idx)
                            ?.substringAfterLast('/')
                            ?.replace(
                                Regex("[^A-Za-z0-9._-]"), "_",
                            )?.ifBlank { "file" } ?: "file"
                    }
                }
                val target = File(
                    mediaDir(context),
                    "up_${System.currentTimeMillis()}_$name",
                )
                val input = context.contentResolver
                    .openInputStream(uri)
                    ?: throw IllegalStateException(
                        "Cannot read the picked file",
                    )
                input.use { stream ->
                    target.outputStream().use { stream.copyTo(it) }
                }
                val result = JSONObject(
                    mod.callAttr(
                        "upload_file", chatId,
                        target.absolutePath, caption.trim(),
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                result.optJSONObject("message")?.let {
                    mergeMessages(listOf(it.toMessage()))
                    saveMessagesCache(chatId)
                }
            }.onFailure { fail(it, keepAuth = true) }
            _uploading.value = false
        }
    }

    // ── Profile ──────────────────────────────────────────────────

    fun openProfile(chatId: Long) {
        profileChatId = chatId
        _profileOpen.value = true
        _profile.value = null
        _profilePhotos.value = emptyList()
        persistLastPage("profile")
        fetchProfile(chatId)
    }

    /** Fetch/refresh the open profile in the background.
     *  A restored stub stays on screen until this lands. */
    private fun fetchProfile(chatId: Long) {
        val mod = module ?: return
        val context = appContext ?: return
        _profileLoading.value = true
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("profile", chatId).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                if (profileChatId != chatId) return@runCatching
                val avatar = avatarFile(context, chatId)
                _profile.value = result.toProfile().copy(
                    avatarPath = if (avatar.isFile) {
                        avatar.absolutePath
                    } else null,
                )
                if (_profile.value?.botCommands
                        ?.isNotEmpty() == true
                ) {
                    _botCommands.value =
                        _profile.value!!.botCommands
                }
                // Header is known now; keep the saved last
                // page's stub accurate for the next restore.
                if (_profileOpen.value) {
                    persistLastPage("profile")
                }
            }.onFailure { fail(it, keepAuth = true) }
            _profileLoading.value = false
        }
    }

    fun closeProfile() {
        _profileOpen.value = false
        _profile.value = null
        profileChatId = null
        // Back lands on the chat under the profile, or the
        // dialogs list; that becomes the last page.
        persistLastPage(
            if (_openChatId.value != null) "chat" else "dialogs",
        )
    }

    private fun avatarFile(context: Context, chatId: Long): File =
        File(mediaDir(context), "avatar_$chatId.jpg")

    fun downloadAvatar() {
        val chatId = profileChatId ?: return
        val mod = module ?: return
        val context = appContext ?: return
        _profileLoading.value = true
        scope.launch {
            runCatching {
                val target = avatarFile(context, chatId)
                val result = JSONObject(
                    mod.callAttr(
                        "download_avatar", chatId,
                        target.absolutePath,
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                val path = result.optString("path")
                    .ifBlank { target.absolutePath }
                _profile.value = _profile.value?.copy(
                    avatarPath = path,
                )
            }.onFailure { fail(it, keepAuth = true) }
            _profileLoading.value = false
        }
    }

    /** Load every profile photo (newest first) for browsing. */
    fun loadProfilePhotos() {
        val chatId = profileChatId ?: return
        val mod = module ?: return
        val context = appContext ?: return
        _profilePhotosLoading.value = true
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("profile_photos", chatId)
                        .toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
                if (profileChatId != chatId) return@runCatching
                val arr = result.optJSONArray("photos")
                _profilePhotos.value = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val ph = arr.getJSONObject(i)
                            val id = ph.optString("id")
                            val hasVideo =
                                ph.optBoolean("has_video")
                            val file = profilePhotoFile(
                                context, chatId, id, hasVideo,
                            )
                            add(
                                TgProfilePhoto(
                                    id = id,
                                    date = ph.optInt("date"),
                                    hasVideo = hasVideo,
                                    width = ph.optInt("width"),
                                    height = ph.optInt("height"),
                                    current =
                                        ph.optBoolean("current"),
                                    localPath = if (file.isFile) {
                                        file.absolutePath
                                    } else null,
                                    localIsVideo = hasVideo &&
                                        file.isFile,
                                ),
                            )
                        }
                    }
                }
                LogStore.log(
                    "telegram",
                    "profile photos chat=$chatId count=" +
                        "${_profilePhotos.value.size} video=" +
                        _profilePhotos.value.count { it.hasVideo },
                )
            }.onFailure { fail(it, keepAuth = true) }
            _profilePhotosLoading.value = false
        }
    }

    private fun profilePhotoFile(
        context: Context, chatId: Long, photoId: String,
        video: Boolean,
    ): File = File(
        mediaDir(context),
        "profile_${chatId}_$photoId" +
            if (video) ".mp4" else ".jpg",
    )

    /** Download one profile photo (video photos as MP4) and
     *  open it in the viewer, which plays video. */
    fun downloadProfilePhoto(
        photo: TgProfilePhoto,
        openViewer: Boolean = true,
    ) {
        val chatId = profileChatId ?: return
        val mod = module ?: return
        val context = appContext ?: return
        val existing = photo.localPath
        if (existing != null && File(existing).isFile) {
            if (!openViewer) return
            openViewer(
                Viewer(
                    path = existing,
                    kind = if (photo.localIsVideo) {
                        "video"
                    } else "photo",
                    mime = if (photo.localIsVideo) {
                        "video/mp4"
                    } else "image/jpeg",
                    name = _profile.value?.title ?: "Profile photo",
                ),
            )
            return
        }
        _profilePhotosLoading.value = true
        scope.launch {
            runCatching {
                val target = profilePhotoFile(
                    context, chatId, photo.id, photo.hasVideo,
                )
                val result = JSONObject(
                    mod.callAttr(
                        "download_profile_photo", chatId,
                        photo.id, target.absolutePath,
                    ).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
                val path = result.optString("path")
                    .ifBlank { target.absolutePath }
                val isVideo = result.optBoolean("is_video")
                _profilePhotos.value = _profilePhotos.value.map {
                    if (it.id == photo.id) {
                        it.copy(
                            localPath = path,
                            localIsVideo = isVideo,
                        )
                    } else it
                }
                LogStore.log(
                    "telegram",
                    "profile photo chat=$chatId id=${photo.id} " +
                        "video=$isVideo bytes=" +
                        File(path).length(),
                )
                if (openViewer) openViewer(
                    Viewer(
                        path = path,
                        kind = if (isVideo) "video" else "photo",
                        mime = result.optString("mime")
                            .ifBlank {
                                if (isVideo) {
                                    "video/mp4"
                                } else "image/jpeg"
                            },
                        name = _profile.value?.title
                            ?: "Profile photo",
                    ),
                )
            }.onFailure { fail(it, keepAuth = true) }
            _profilePhotosLoading.value = false
        }
    }

    /** Own profile view (header account menu). */
    fun openOwnProfile() {
        val id = _me.value?.id ?: _ownProfile.value?.id ?: 0L
        if (id != 0L) {
            openProfile(id)
        } else {
            loadOwnProfile()
            _notice.value = "Loading your profile..."
            scope.launch {
                repeat(40) {
                    val loaded = _ownProfile.value?.id ?: 0L
                    if (loaded != 0L) {
                        openProfile(loaded)
                        return@launch
                    }
                    delay(500)
                }
            }
        }
    }

    /** Show the current profile photo (downloading it, as video
     *  when it is a video profile photo). */
    fun showCurrentProfilePhoto() {
        val current = _profilePhotos.value
            .firstOrNull { it.current }
            ?: _profilePhotos.value.firstOrNull()
        if (current != null) {
            downloadProfilePhoto(current)
            return
        }
        // List not loaded yet: load it, then show the current.
        loadProfilePhotos()
        scope.launch {
            // Wait briefly for the list; downloadProfilePhoto
            // opens the viewer itself.
            repeat(60) {
                val loaded = _profilePhotos.value.firstOrNull()
                if (loaded != null) {
                    downloadProfilePhoto(loaded)
                    return@launch
                }
                if (!_profilePhotosLoading.value) return@launch
                delay(500)
            }
        }
    }

    /** Bot command list for the open chat (via profile, without
     *  opening the profile page). */
    fun loadBotCommands(chatId: Long) {
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr("profile", chatId).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                if (chatId == _openChatId.value) {
                    _botCommands.value =
                        result.toProfile().botCommands
                }
            }.onFailure {
                LogStore.log(
                    "telegram", "bot commands: ${it.message}",
                )
            }
        }
    }

    // ── Join / start bot / callback ──────────────────────────────

    fun join(target: String) = joinOrStart("join", target, "")

    fun startBot(target: String, param: String) =
        joinOrStart("start_bot", target, param)

    private fun joinOrStart(
        func: String,
        target: String,
        param: String,
    ) {
        if (target.isBlank()) return
        val mod = module ?: return
        val context = appContext ?: return
        scope.launch {
            runCatching {
                val result = if (func == "join") {
                    JSONObject(
                        mod.callAttr(func, target.trim()).toString(),
                    )
                } else {
                    JSONObject(
                        mod.callAttr(
                            func, target.trim(), param.trim(),
                        ).toString(),
                    )
                }
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                val chat = result.optJSONObject("chat")?.toChat()
                if (chat != null) {
                    _chats.value = listOf(chat) +
                        _chats.value.filterNot { it.id == chat.id }
                    saveDialogsCache()
                    openChat(chat.id)
                } else {
                    loadChats()
                }
            }.onFailure { fail(it, keepAuth = true) }
        }
    }

    fun callback(messageId: Long, dataB64: String) {
        val chatId = _openChatId.value ?: return
        val mod = module ?: return
        val context = appContext ?: return
        LogStore.log(
            "telegram",
            "callback tap chat=$chatId msg=$messageId",
        )
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(
                        "callback", chatId, messageId, dataB64,
                    ).toString(),
                )
                resultError(result)?.let { throw IllegalStateException(it) }
                saveSession(context, result)
                result.optString("answer").takeIf {
                    it.isNotBlank()
                }?.let { answer ->
                    if (result.optBoolean("alert")) {
                        _callbackAnswer.value = answer
                    } else {
                        _notice.value = answer
                    }
                }
                val url = result.optString("url")
                if (url.isNotBlank()) _openUrl.value = url
                if (result.optString("answer").isBlank() &&
                    url.isBlank()
                ) {
                    // Blank answer is still feedback: the bot
                    // usually edits the message instead.
                    _notice.value = "Done"
                }
                LogStore.log(
                    "telegram",
                    "callback ok chat=$chatId msg=$messageId " +
                        "answerLen=" +
                        result.optString("answer").length,
                )
                // Pick up the bot's message edit promptly.
                if (chatId == _openChatId.value) {
                    fetchHistory(chatId, offsetId = 0L,
                        older = false)
                }
            }.onFailure {
                LogStore.log(
                    "telegram",
                    "callback failed chat=$chatId " +
                        "msg=$messageId: ${it.message}",
                )
                fail(it, keepAuth = true)
            }
            _callbackTick.value += 1
        }
    }


    // ── Contacts / own profile / privacy / sessions / blocked ────
    // One generic Python call: session persist, error -> notice,
    // success -> caller. Optimistic callers pass onFail to revert.

    private val _contacts =
        MutableStateFlow<List<TgContact>>(emptyList())
    val contacts: StateFlow<List<TgContact>> = _contacts
    private val _contactsLoading = MutableStateFlow(false)
    val contactsLoading: StateFlow<Boolean> = _contactsLoading
    private val _ownProfile = MutableStateFlow<TgOwnProfile?>(null)
    val ownProfile: StateFlow<TgOwnProfile?> = _ownProfile
    /** key (last_seen|photo|calls|forwards) -> everyone|contacts|
     *  nobody|custom|unknown */
    private val _privacy =
        MutableStateFlow<Map<String, String>>(emptyMap())
    val privacy: StateFlow<Map<String, String>> = _privacy
    private val _sessions =
        MutableStateFlow<List<TgSessionInfo>>(emptyList())
    val sessions: StateFlow<List<TgSessionInfo>> = _sessions
    private val _blocked =
        MutableStateFlow<List<TgBlockedUser>>(emptyList())
    val blocked: StateFlow<List<TgBlockedUser>> = _blocked
    private val _scheduled =
        MutableStateFlow<List<TgMessage>>(emptyList())
    val scheduled: StateFlow<List<TgMessage>> = _scheduled
    private val _scheduledLoading = MutableStateFlow(false)
    val scheduledLoading: StateFlow<Boolean> = _scheduledLoading
    /** message id -> translated text (open chat only). */
    private val _translations =
        MutableStateFlow<Map<Long, String>>(emptyMap())
    val translations: StateFlow<Map<Long, String>> = _translations
    private val _tgBusy = MutableStateFlow(false)
    val tgBusy: StateFlow<Boolean> = _tgBusy

    private fun pyCall(
        label: String,
        name: String,
        vararg args: Any,
        onFail: (() -> Unit)? = null,
        onOk: (JSONObject) -> Unit = {},
    ) {
        val mod = module
        val context = appContext
        if (mod == null || context == null) {
            onFail?.invoke()
            _notice.value = "Telegram is not connected"
            return
        }
        _tgBusy.value = true
        scope.launch {
            runCatching {
                val result = JSONObject(
                    mod.callAttr(name, *args).toString(),
                )
                resultError(result)?.let {
                    throw IllegalStateException(it)
                }
                saveSession(context, result)
                onOk(result)
            }.onFailure {
                onFail?.invoke()
                LogStore.log("telegram", "$label: ${it.message}")
                _notice.value = "$label failed: ${it.message}"
            }
            _tgBusy.value = false
        }
    }

    fun loadContacts() {
        _contactsLoading.value = true
        pyCall(
            "Contacts", "contacts_list",
            onFail = { _contactsLoading.value = false },
        ) { result ->
            _contacts.value = result.optJSONArray("contacts")
                ?.let { arr ->
                    List(arr.length()) {
                        arr.getJSONObject(it).toContact()
                    }
                } ?: emptyList()
            _contactsLoading.value = false
        }
    }

    /** Server search; blank reloads the full list. Results
     *  replace [contacts] (the screen also filters locally, so
     *  typing narrows instantly before this lands). */
    fun searchContacts(query: String) {
        if (query.isBlank()) {
            loadContacts()
            return
        }
        _contactsLoading.value = true
        pyCall(
            "Contact search", "contacts_search", query.trim(),
            onFail = { _contactsLoading.value = false },
        ) { result ->
            // A stale slower search must not win: only apply
            // while the screen still wants this query is the
            // caller's debounce job; results are idempotent.
            _contacts.value = result.optJSONArray("contacts")
                ?.let { arr ->
                    List(arr.length()) {
                        arr.getJSONObject(it).toContact()
                    }
                } ?: emptyList()
            _contactsLoading.value = false
        }
    }

    fun addContact(phone: String, firstName: String,
                   lastName: String) {
        pyCall(
            "Add contact", "contact_add",
            phone.trim(), firstName.trim(), lastName.trim(),
        ) { result ->
            result.optJSONObject("contact")?.toContact()?.let { c ->
                _contacts.value = (listOf(c) +
                    _contacts.value.filterNot { it.id == c.id })
                    .sortedBy { it.name.lowercase() }
                _notice.value = "Contact added"
            }
        }
    }

    fun editContact(contact: TgContact, firstName: String,
                    lastName: String, phone: String) {
        val previous = _contacts.value
        _contacts.value = _contacts.value.map {
            if (it.id == contact.id) it.copy(
                firstName = firstName.trim(),
                lastName = lastName.trim(),
                name = (firstName.trim() + " " +
                    lastName.trim()).trim().ifBlank { it.name },
                phone = phone.trim().ifBlank { it.phone },
            ) else it
        }.sortedBy { it.name.lowercase() }
        pyCall(
            "Edit contact", "contact_edit",
            contact.id, firstName.trim(), lastName.trim(),
            phone.trim(),
            onFail = { _contacts.value = previous },
        ) { _notice.value = "Contact saved" }
    }

    fun deleteContact(contact: TgContact) {
        val previous = _contacts.value
        _contacts.value =
            _contacts.value.filterNot { it.id == contact.id }
        pyCall(
            "Delete contact", "contact_delete", contact.id,
            onFail = { _contacts.value = previous },
        ) { _notice.value = "Contact deleted" }
    }

    /** Open (or stub in) a chat with a contact / blocked user. */
    fun startChatWith(id: Long, title: String,
                      username: String = "", kind: String = "user") {
        if (_chats.value.none { it.id == id }) {
            _chats.value = listOf(
                TgChat(
                    id = id, title = title.ifBlank { "Chat" },
                    lastMessage = "", unread = 0, kind = kind,
                    username = username,
                ),
            ) + _chats.value
            saveDialogsCache()
        }
        openChat(id)
    }

    fun loadOwnProfile() {
        pyCall("Profile", "own_profile") { result ->
            _ownProfile.value = result.toOwnProfile()
        }
    }

    fun updateOwnProfile(firstName: String, lastName: String,
                         bio: String, username: String) {
        val previous = _ownProfile.value
        _ownProfile.value = previous?.copy(
            firstName = firstName.trim(),
            lastName = lastName.trim(),
            name = (firstName.trim() + " " + lastName.trim())
                .trim(),
            bio = bio.trim(),
            username = username.trim().removePrefix("@"),
        )
        pyCall(
            "Save profile", "update_own_profile",
            firstName.trim(), lastName.trim(), bio.trim(),
            username.trim().removePrefix("@"),
            onFail = { _ownProfile.value = previous },
        ) { result ->
            _ownProfile.value = result.toOwnProfile()
            _notice.value = "Profile saved"
        }
    }

    private fun copyUriToCache(uri: Uri, prefix: String): File {
        val context = appContext
            ?: throw IllegalStateException("No context")
        var name = "file"
        context.contentResolver.query(uri, null, null, null, null)
            ?.use { cursor ->
                val idx = cursor.getColumnIndex(
                    OpenableColumns.DISPLAY_NAME,
                )
                if (idx >= 0 && cursor.moveToFirst()) {
                    name = cursor.getString(idx)
                        ?.substringAfterLast('/')
                        ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                        ?.ifBlank { "file" } ?: "file"
                }
            }
        val target = File(
            mediaDir(context),
            "${prefix}_${System.currentTimeMillis()}_$name",
        )
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException(
                "Cannot read the picked file",
            )
        input.use { stream ->
            target.outputStream().use { stream.copyTo(it) }
        }
        return target
    }

    /** [public] = fallback/public photo (seen when the main
     *  photo is hidden by privacy), else the main photo. */
    fun setProfilePhoto(uri: Uri, public: Boolean) {
        val context = appContext ?: return
        _tgBusy.value = true
        scope.launch {
            val file = runCatching {
                copyUriToCache(uri, "profile")
            }.getOrElse {
                _tgBusy.value = false
                _notice.value = "Photo failed: ${it.message}"
                return@launch
            }
            _tgBusy.value = false
            pyCall(
                if (public) "Public photo" else "Profile photo",
                "set_profile_photo", file.absolutePath, public,
            ) { result ->
                _ownProfile.value = result.toOwnProfile()
                // Drop the cached avatar so it re-downloads.
                _me.value?.id?.takeIf { it != 0L }?.let { id ->
                    runCatching {
                        avatarFile(context, id).delete()
                    }
                }
                _notice.value = if (public) {
                    "Public photo set"
                } else "Profile photo set"
            }
        }
    }

    fun deleteProfilePhoto(public: Boolean) {
        pyCall(
            if (public) "Delete public photo"
            else "Delete profile photo",
            "delete_profile_photo", public,
        ) { result ->
            _ownProfile.value = result.toOwnProfile()
            _notice.value = "Photo deleted"
        }
    }

    // ── Scheduled / reminders / polls / translate / voice ───────

    fun scheduleText(text: String, epochSec: Long,
                     replyToId: Long = 0L) {
        val chatId = _openChatId.value ?: return
        if (text.isBlank()) return
        pyCall(
            "Schedule", "schedule_message",
            chatId, text.trim(), epochSec, replyToId,
        ) {
            _notice.value = "Scheduled"
            loadScheduled()
        }
    }

    /** Reminder = scheduled message to Saved Messages. */
    fun setReminder(text: String, epochSec: Long) {
        if (text.isBlank()) return
        pyCall(
            "Reminder", "reminder", text.trim(), epochSec,
        ) { _notice.value = "Reminder set" }
    }

    fun loadScheduled() {
        val chatId = _openChatId.value ?: return
        _scheduledLoading.value = true
        pyCall(
            "Scheduled", "scheduled_list", chatId,
            onFail = { _scheduledLoading.value = false },
        ) { result ->
            if (chatId == _openChatId.value) {
                _scheduled.value =
                    result.optJSONArray("messages")?.let { arr ->
                        List(arr.length()) {
                            arr.getJSONObject(it).toMessage()
                        }
                    } ?: emptyList()
            }
            _scheduledLoading.value = false
        }
    }

    fun deleteScheduled(ids: List<Long>) {
        val chatId = _openChatId.value ?: return
        val previous = _scheduled.value
        _scheduled.value =
            _scheduled.value.filterNot { it.id in ids }
        pyCall(
            "Delete scheduled", "scheduled_delete",
            chatId, ids.joinToString(","),
            onFail = { _scheduled.value = previous },
        ) { _notice.value = "Scheduled message deleted" }
    }

    fun sendScheduledNow(ids: List<Long>) {
        val chatId = _openChatId.value ?: return
        val previous = _scheduled.value
        _scheduled.value =
            _scheduled.value.filterNot { it.id in ids }
        pyCall(
            "Send now", "scheduled_send_now",
            chatId, ids.joinToString(","),
            onFail = { _scheduled.value = previous },
        ) {
            _notice.value = "Sent"
            fetchHistory(chatId, offsetId = 0L, older = false)
        }
    }

    fun createPoll(question: String, options: List<String>,
                   multiple: Boolean, anonymous: Boolean,
                   quiz: Boolean, correctIndex: Int) {
        val chatId = _openChatId.value ?: return
        pyCall(
            "Poll", "create_poll",
            chatId, question.trim(),
            options.map { it.trim() }.filter { it.isNotEmpty() }
                .joinToString("\n"),
            multiple, anonymous, quiz, correctIndex,
        ) { result ->
            result.optJSONObject("message")?.let {
                mergeMessages(listOf(it.toMessage()))
                saveMessagesCache(chatId)
            }
        }
    }

    /** Vote (empty [optionB64s] retracts). Optimistic local
     *  chosen/count update; the server message replaces it. */
    fun votePoll(message: TgMessage, optionB64s: List<String>) {
        val chatId = _openChatId.value ?: return
        val poll = message.poll ?: return
        if (poll.closed) return
        val previous = _messages.value
        val optimistic = poll.copy(
            answers = poll.answers.map { a ->
                val nowChosen = a.optionB64 in optionB64s
                a.copy(
                    chosen = nowChosen,
                    voters = (a.voters +
                        (if (nowChosen && !a.chosen) 1 else 0) -
                        (if (!nowChosen && a.chosen) 1 else 0))
                        .coerceAtLeast(0),
                )
            },
            voted = optionB64s.isNotEmpty(),
        )
        val total = optimistic.answers.sumOf { it.voters }
        val withPct = optimistic.copy(
            totalVoters = total,
            answers = optimistic.answers.map { a ->
                a.copy(
                    percent = if (total > 0) {
                        (a.voters * 100 + total / 2) / total
                    } else 0,
                )
            },
        )
        _messages.value = _messages.value.map {
            if (it.id == message.id) it.copy(poll = withPct)
            else it
        }
        pyCall(
            "Vote", "vote_poll",
            chatId, message.id, optionB64s.joinToString(","),
            onFail = { _messages.value = previous },
        ) { result ->
            result.optJSONObject("message")?.let {
                mergeMessages(listOf(it.toMessage()))
                saveMessagesCache(chatId)
            }
        }
    }

    fun refreshPoll(messageId: Long) {
        val chatId = _openChatId.value ?: return
        pyCall("Poll results", "poll_results", chatId, messageId) {
            result ->
            result.optJSONObject("message")?.let {
                mergeMessages(listOf(it.toMessage()))
                saveMessagesCache(chatId)
            } ?: result.optJSONObject("poll")?.let { p ->
                _messages.value = _messages.value.map {
                    if (it.id == messageId) {
                        it.copy(poll = p.toPoll())
                    } else it
                }
            }
        }
    }

    fun translateMessage(messageId: Long, toLang: String) {
        val chatId = _openChatId.value ?: return
        pyCall(
            "Translate", "translate_message",
            chatId, messageId, toLang,
        ) { result ->
            val text = result.optString("text")
            if (text.isNotBlank()) {
                _translations.value =
                    _translations.value + (messageId to text)
            }
        }
    }

    fun clearTranslation(messageId: Long) {
        _translations.value = _translations.value - messageId
    }

    fun sendVoiceFile(path: String, durationSec: Int) {
        val chatId = _openChatId.value ?: return
        _uploading.value = true
        pyCall(
            "Voice message", "send_voice",
            chatId, path, durationSec,
            onFail = { _uploading.value = false },
        ) { result ->
            _uploading.value = false
            result.optJSONObject("message")?.let {
                mergeMessages(listOf(it.toMessage()))
                saveMessagesCache(chatId)
            }
        }
    }

    /** Send a picked video as a round video note. Recording
     *  one in-app needs the CAMERA permission, which the
     *  manifest does not declare (outside this batch), so
     *  this is pick-and-send; regular video goes through
     *  [uploadFile]. */
    fun sendVideoNote(uri: Uri) {
        val chatId = _openChatId.value ?: return
        _uploading.value = true
        scope.launch {
            val file = runCatching {
                copyUriToCache(uri, "videonote")
            }.getOrElse {
                _uploading.value = false
                _notice.value = "Video note failed: ${it.message}"
                return@launch
            }
            pyCall(
                "Video note", "send_video_note",
                chatId, file.absolutePath,
                onFail = { _uploading.value = false },
            ) { result ->
                _uploading.value = false
                result.optJSONObject("message")?.let {
                    mergeMessages(listOf(it.toMessage()))
                    saveMessagesCache(chatId)
                }
            }
        }
    }

    // ── Privacy / sessions / blocked ─────────────────────────────

    fun loadPrivacy() {
        pyCall("Privacy", "privacy_get") { result ->
            val obj = result.optJSONObject("privacy")
            if (obj != null) {
                _privacy.value = listOf(
                    "last_seen", "photo", "calls", "forwards",
                ).associateWith { obj.optString(it, "unknown") }
            }
        }
    }

    fun setPrivacy(key: String, value: String) {
        val previous = _privacy.value
        _privacy.value = _privacy.value + (key to value)
        pyCall(
            "Privacy", "privacy_set", key, value,
            onFail = { _privacy.value = previous },
        ) { _notice.value = "Privacy updated" }
    }

    fun loadSessions() {
        pyCall("Sessions", "sessions_list") { result ->
            _sessions.value =
                result.optJSONArray("sessions")?.let { arr ->
                    List(arr.length()) { i ->
                        val s = arr.getJSONObject(i)
                        TgSessionInfo(
                            hash = s.optString("hash"),
                            device = s.optString("device"),
                            platform = s.optString("platform"),
                            system = s.optString("system"),
                            appName = s.optString("app_name"),
                            appVersion =
                                s.optString("app_version"),
                            created = s.optLong("created"),
                            active = s.optLong("active"),
                            ip = s.optString("ip"),
                            country = s.optString("country"),
                            region = s.optString("region"),
                            current = s.optBoolean("current"),
                            official = s.optBoolean("official"),
                        )
                    }
                } ?: emptyList()
        }
    }

    fun terminateSession(session: TgSessionInfo) {
        if (session.current) return
        val previous = _sessions.value
        _sessions.value =
            _sessions.value.filterNot { it.hash == session.hash }
        pyCall(
            "Terminate session", "session_terminate",
            session.hash,
            onFail = { _sessions.value = previous },
        ) { _notice.value = "Session terminated" }
    }

    fun terminateOtherSessions() {
        val previous = _sessions.value
        _sessions.value = _sessions.value.filter { it.current }
        pyCall(
            "Terminate sessions", "sessions_terminate_others",
            onFail = { _sessions.value = previous },
        ) { result ->
            _notice.value = "Terminated " +
                result.optInt("terminated") + " other session(s)"
            loadSessions()
        }
    }

    fun loadBlocked() {
        pyCall("Blocked users", "blocked_list") { result ->
            _blocked.value =
                result.optJSONArray("blocked")?.let { arr ->
                    List(arr.length()) { i ->
                        val b = arr.getJSONObject(i)
                        TgBlockedUser(
                            id = b.optLong("id"),
                            name = b.optString("name"),
                            username = b.optString("username"),
                            kind = b.optString("kind", "user"),
                            date = b.optLong("date"),
                        )
                    }
                } ?: emptyList()
        }
    }

    fun setBlocked(chatId: Long, blocked: Boolean,
                   title: String = "", username: String = "") {
        val previousBlocked = _blocked.value
        val previousProfile = _profile.value
        if (blocked) {
            if (_blocked.value.none { it.id == chatId }) {
                _blocked.value = _blocked.value + TgBlockedUser(
                    id = chatId, name = title, username = username,
                )
            }
        } else {
            _blocked.value =
                _blocked.value.filterNot { it.id == chatId }
        }
        if (_profile.value?.id == chatId) {
            _profile.value = _profile.value?.copy(blocked = blocked)
        }
        pyCall(
            if (blocked) "Block" else "Unblock",
            "block_user", chatId, blocked,
            onFail = {
                _blocked.value = previousBlocked
                _profile.value = previousProfile
            },
        ) {
            _notice.value = if (blocked) "Blocked" else "Unblocked"
        }
    }

    // ── Python events ────────────────────────────────────────────
    // {type:new|edit|delete, chat_id, message|ids}. Updates local
    // state + cache only: no dialogs refetch per event (that was
    // a relay request per incoming message).

    fun onPythonEvent(json: String) {
        runCatching {
            val obj = JSONObject(json)
            val chatId = obj.optLong("chat_id")
            when (obj.optString("type")) {
                "poll" -> {
                    // Poll tick lifecycle from Python: spinner
                    // while in flight, tag timestamp + log on
                    // success, log on failure. This is what
                    // keeps the last-fetch tag honest between
                    // manual refreshes.
                    when (obj.optString("state")) {
                        "start" -> _pollingActive.value = true
                        "ok" -> {
                            _pollingActive.value = false
                            // Off the bridge thread: markFetched
                            // persists meta.json.
                            appContext?.let { ctx ->
                                scope.launch { markFetched(ctx) }
                            }
                            LogStore.log(
                                "telegram", "poll ok",
                            )
                        }
                        "error" -> {
                            _pollingActive.value = false
                            LogStore.log(
                                "telegram",
                                "poll failed " +
                                    "(${obj.optInt("errors")}): " +
                                    obj.optString("error"),
                            )
                        }
                        else -> _pollingActive.value = false
                    }
                }
                "read_inbox", "read_outbox" -> {
                    // Peer read mine (outbox -> ticks) or I /
                    // another device read incoming (inbox ->
                    // badge). Previously these updates were
                    // fetched by the poll and discarded.
                    val maxId = obj.optLong("max_id")
                    val inbox =
                        obj.optString("type") == "read_inbox"
                    if (_chats.value.any { it.id == chatId }) {
                        updateChat(chatId) {
                            tgMergeReadState(
                                it,
                                readInboxMaxId =
                                    if (inbox) maxId else 0,
                                readOutboxMaxId =
                                    if (inbox) 0 else maxId,
                                stillUnread = if (inbox) {
                                    obj.optInt("still_unread", -1)
                                } else -1,
                                isOpen =
                                    chatId == _openChatId.value,
                                ghostMode = _ghostMode.value,
                            )
                        }
                    }
                }
                "delete" -> {
                    val ids = obj.optJSONArray("ids")?.let { arr ->
                        List(arr.length()) { arr.optLong(it) }
                    } ?: emptyList()
                    if (chatId == _openChatId.value &&
                        ids.isNotEmpty()
                    ) {
                        _messages.value = _messages.value
                            .filterNot { it.id in ids }
                        saveMessagesCache(chatId)
                    }
                }
                "edit" -> {
                    val message = obj.optJSONObject("message")
                        ?.toMessage() ?: return
                    if (chatId == _openChatId.value) {
                        mergeMessages(listOf(message))
                        saveMessagesCache(chatId)
                    }
                }
                else -> { // "new" (and legacy untyped events)
                    val message = obj.optJSONObject("message")
                        ?.toMessage() ?: return
                    val isOpen = chatId == _openChatId.value
                    val openTopicId = _openTopic.value?.id ?: 0L
                    val inOpenView = isOpen && when {
                        openTopicId != 0L ->
                            tgMessageInTopic(message, openTopicId)
                        // Forum topic list open: no thread view
                        // to merge into.
                        _chats.value.firstOrNull {
                            it.id == chatId
                        }?.forum == true -> false
                        else -> true
                    }
                    if (inOpenView) {
                        mergeMessages(listOf(message))
                        saveMessagesCache(chatId)
                        if (!message.outgoing &&
                            !_ghostMode.value
                        ) {
                            markRead(chatId)
                        }
                    }
                    // Update the dialog row locally: preview,
                    // unread, move to top.
                    val existing = _chats.value
                        .firstOrNull { it.id == chatId }
                    if (existing != null) {
                        val mentionsMe = !message.outgoing &&
                            message.entities.any { entity ->
                                (entity.type == "text_mention" &&
                                    entity.userId != 0L &&
                                    entity.userId == _me.value?.id) ||
                                    (entity.type == "mention" &&
                                        _me.value?.username
                                            ?.isNotBlank() == true &&
                                        message.text.contains(
                                            "@" + _me.value?.username,
                                            ignoreCase = true,
                                        ))
                            }
                        val updated = existing.copy(
                            lastMessage = previewOf(message),
                            // Entities only index into the raw
                            // text; a media-label preview has
                            // none.
                            lastEntities = if (
                                message.text.isNotBlank()
                            ) {
                                message.entities
                            } else emptyList(),
                            lastDate = message.date,
                            lastOutgoing = message.outgoing,
                            mentionUnread = when {
                                message.outgoing -> 0
                                mentionsMe &&
                                    (!isOpen ||
                                        _ghostMode.value) ->
                                    existing.mentionUnread + 1
                                isOpen && !_ghostMode.value -> 0
                                else -> existing.mentionUnread
                            },
                            topMessageId = maxOf(
                                existing.topMessageId, message.id,
                            ),
                            readInboxMaxId = if (
                                message.outgoing ||
                                (isOpen && !_ghostMode.value)
                            ) {
                                maxOf(
                                    existing.readInboxMaxId,
                                    message.id,
                                )
                            } else existing.readInboxMaxId,
                            // A message sent from anywhere
                            // consumes the draft; any message
                            // ends a typing indicator.
                            draft = if (message.outgoing) {
                                ""
                            } else existing.draft,
                            typing = "",
                            // Increment unless the chat is open
                            // and being read (ghost off). In
                            // ghost mode even the open chat's
                            // unread keeps counting.
                            unread = tgUnreadAfterMessage(
                                existing.unread,
                                message.outgoing,
                                isOpen,
                                _ghostMode.value,
                            ),
                        )
                        _chats.value = listOf(updated) +
                            _chats.value.filterNot {
                                it.id == chatId
                            }
                        saveDialogsCache()
                    }
                }
            }
        }.onFailure {
            LogStore.log("telegram", "event parse: ${it.message}")
        }
    }

    private fun previewOf(message: TgMessage): String =
        message.text.ifBlank {
            when (message.media?.kind) {
                "photo" -> "Photo"
                "video", "video_message" -> "Video"
                "voice" -> "Voice message"
                "audio" -> "Audio"
                "sticker", "video_sticker", "sticker_tgs" ->
                    "Sticker"
                "gif" -> "GIF"
                null -> ""
                else -> "File"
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
                if (_auth.value == TgAuth.READY) {
                    applyPolling()
                    loadChats()
                    refreshOpenPage()
                }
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
        applyMe(context, result)
        when (result.optString("auth")) {
            "ready" -> {
                _auth.value = TgAuth.READY
                _status.value = ""
                pushGhostMode()
            }
            "wait_phone" -> {
                // Logged out / no session: cached identity is
                // stale for this account slot.
                if (_me.value != null) {
                    _me.value = null
                    saveMeta(context)
                }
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
        if (keepAuth) _notice.value = _error.value
        LogStore.log("telegram", "failed: ${e.message}")
        if (!keepAuth) {
            _auth.value = when (_auth.value) {
                TgAuth.SENDING_CODE -> TgAuth.WAIT_PHONE
                else -> TgAuth.ERROR
            }
            _status.value = "Telegram error"
        }
    }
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
