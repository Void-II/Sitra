package com.gnet.app.core

import android.util.Base64
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.MailAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Stop switch for Utilities -> Email, driven by the Stop button on
 * the Utilities list. Stopping cancels the screen's in-flight sync
 * (it observes [stopped]) and blocks auto-refresh until the user
 * refreshes manually or reopens the page. Accounts/cache are kept.
 */
object EmailControl {
    private val _stopped = MutableStateFlow(false)
    val stopped: StateFlow<Boolean> = _stopped

    fun stop() {
        _stopped.value = true
        LogStore.log("email", "Stop requested from Utilities; sync halted.")
    }

    fun resume() {
        _stopped.value = false
    }
}

data class MailLabel(
    val name: String,
    val system: Boolean,
    val unread: Int,
)

data class MailThreadSummary(
    val id: String,
    val subject: String,
    val from: String,
    val dateMs: Long,
    val snippet: String,
    val unread: Boolean,
    val messageCount: Int,
    val starred: Boolean,
    val labels: List<String>,
)

data class MailAttachmentMeta(
    val index: Int,
    val name: String,
    val mime: String,
    val size: Long,
)

data class MailMessage(
    val id: String,
    val from: String,
    val to: String,
    val cc: String,
    val dateMs: Long,
    val subject: String,
    val plain: String,
    val html: String,
    val plainTruncated: Boolean,
    val htmlTruncated: Boolean,
    val unread: Boolean,
    val starred: Boolean,
    val attachments: List<MailAttachmentMeta>,
)

data class MailThread(
    val id: String,
    val subject: String,
    val unread: Boolean,
    val starred: Boolean,
    val labels: List<String>,
    val messages: List<MailMessage>,
)

data class MailDraft(
    val id: String,
    val messageId: String,
    val to: String,
    val subject: String,
    val dateMs: Long,
    val snippet: String,
)

/** One file picked in compose, ready to base64 into the envelope. */
data class MailOutgoingAttachment(
    val name: String,
    val mime: String,
    val bytes: ByteArray,
)

/**
 * Gmail client for Utilities -> Email, via the Apps Script GmailApp
 * bridge (Code.gs `mail` ops). One [MailAccount] = one script
 * deployment running as that Gmail account.
 *
 * Transport follows the utility's "Use Sitra" switch: on = the mail
 * envelope {k, mail, ...} is POSTed to the script URL as one relay
 * item through the selected outbound (the Worker / script-direct
 * fetch follows the Apps Script 302 to googleusercontent as a GET,
 * which is where the JSON answer lives); off = direct HTTPS POST
 * from the app with the same redirect followed manually
 * (301/302/303 -> GET, 307/308 -> re-POST).
 *
 * The auth key rides inside the JSON body either way and is never
 * logged. A decoy/HTML answer means wrong key or a deployment that
 * is not "Anyone" — surfaced as a readable error.
 */
class EmailApi(
    private val settings: GNetSettings,
    private val account: MailAccount,
    private val useGnet: Boolean,
) {
    val scriptUrl: String = normalizeScriptUrl(account.scriptUrl)

    suspend fun labels(): Pair<List<MailLabel>, JSONObject> {
        val result = call("labels")
        val arr = result.optJSONArray("labels") ?: JSONArray()
        val labels = List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            MailLabel(
                name = o.optString("name"),
                system = o.optBoolean("system"),
                unread = o.optInt("unread", -1),
            )
        }.filter { it.name.isNotBlank() }
        return labels to result
    }

    suspend fun list(
        label: String,
        query: String,
        start: Int = 0,
        max: Int = 25,
    ): List<MailThreadSummary> =
        parseThreadSummaries(listRaw(label, query, start, max))

    /** Raw `list` result, for the on-disk cache (EmailStore). */
    suspend fun listRaw(
        label: String,
        query: String,
        start: Int = 0,
        max: Int = 25,
    ): JSONObject = call(
        "list",
        JSONObject()
            .put("label", label)
            .put("query", query)
            .put("start", start)
            .put("max", max),
    )

    suspend fun thread(id: String): MailThread = parseThread(threadRaw(id))

    /** Raw `thread` result, for the on-disk cache (EmailStore). */
    suspend fun threadRaw(id: String): JSONObject =
        call("thread", JSONObject().put("id", id))

    suspend fun send(
        to: String,
        cc: String,
        bcc: String,
        subject: String,
        text: String,
        attachments: List<MailOutgoingAttachment>,
    ): JSONObject = call(
        "send",
        composeParams(to, cc, bcc, subject, text, attachments),
    )

    suspend fun reply(
        messageId: String,
        threadId: String,
        cc: String,
        bcc: String,
        text: String,
        attachments: List<MailOutgoingAttachment>,
        replyAll: Boolean = false,
    ): JSONObject = call(
        "reply",
        composeParams("", cc, bcc, "", text, attachments)
            .put("messageId", messageId)
            .put("threadId", threadId)
            .put("replyAll", replyAll),
    )

    suspend fun forward(
        messageId: String,
        to: String,
        cc: String,
        bcc: String,
        subject: String,
        text: String,
        attachments: List<MailOutgoingAttachment>,
        includeAttachments: Boolean,
    ): JSONObject = call(
        "forward",
        composeParams(to, cc, bcc, subject, text, attachments)
            .put("messageId", messageId)
            .put("includeAttachments", includeAttachments),
    )

    /** markRead / markUnread / archive / trash / star / unstar. */
    suspend fun threadAction(op: String, threadId: String) {
        call(op, JSONObject().put("threadId", threadId))
    }

    /** Download one attachment (server caps at 15 MB decoded). */
    suspend fun attachment(
        messageId: String,
        meta: MailAttachmentMeta,
    ): ByteArray {
        val result = call(
            "attachment",
            JSONObject()
                .put("messageId", messageId)
                .put("index", meta.index)
                .put("name", meta.name),
        )
        val b64 = result.optString("b64")
        if (b64.isBlank()) throw IOException("Attachment download was empty")
        return Base64.decode(b64, Base64.DEFAULT)
    }

    suspend fun drafts(): List<MailDraft> {
        val result = call("drafts", JSONObject().put("max", 25))
        val arr = result.optJSONArray("drafts") ?: JSONArray()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            MailDraft(
                id = o.optString("id"),
                messageId = o.optString("messageId"),
                to = o.optString("to"),
                subject = o.optString("subject"),
                dateMs = o.optLong("date"),
                snippet = o.optString("snippet"),
            )
        }
    }

    suspend fun draftCreate(
        to: String,
        cc: String,
        bcc: String,
        subject: String,
        text: String,
        attachments: List<MailOutgoingAttachment>,
    ): String = call(
        "draftCreate",
        composeParams(to, cc, bcc, subject, text, attachments),
    ).optString("id")

    suspend fun draftSend(id: String) {
        call("draftSend", JSONObject().put("id", id))
    }

    suspend fun draftDelete(id: String) {
        call("draftDelete", JSONObject().put("id", id))
    }

    private fun composeParams(
        to: String,
        cc: String,
        bcc: String,
        subject: String,
        text: String,
        attachments: List<MailOutgoingAttachment>,
    ): JSONObject {
        val total = attachments.sumOf { it.bytes.size.toLong() }
        require(total <= MAX_SEND_ATTACH_BYTES) {
            "Attachments are ${total / 1048576} MB, over the " +
                "${MAX_SEND_ATTACH_BYTES / 1048576} MB send cap"
        }
        return JSONObject().apply {
            put("to", to.trim())
            put("cc", cc.trim())
            put("bcc", bcc.trim())
            put("subject", subject)
            put("text", text)
            if (attachments.isNotEmpty()) {
                put("attachments", JSONArray().apply {
                    attachments.forEach { a ->
                        put(JSONObject().apply {
                            put("name", a.name)
                            put("mime", a.mime)
                            put(
                                "b64",
                                Base64.encodeToString(
                                    a.bytes, Base64.NO_WRAP,
                                ),
                            )
                        })
                    }
                })
            }
        }
    }

    /** One mail op; returns the `result` object or throws readable. */
    suspend fun call(op: String, params: JSONObject = JSONObject()): JSONObject {
        require(scriptUrl.isNotBlank()) {
            "Script URL is not a valid Apps Script deployment URL"
        }
        require(account.authKey.isNotBlank()) { "Auth key is empty" }
        val envelope = JSONObject(params.toString()).apply {
            put("k", account.authKey)
            put("mail", op)
        }
        val body = envelope.toString().toByteArray(Charsets.UTF_8)
        val started = System.currentTimeMillis()
        val responseText = if (useGnet) {
            val relay = RelayClient(settings.copy(parallelRelay = false))
            val item = RelayItem(
                url = scriptUrl,
                method = "POST",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                    "Accept-Encoding" to "identity",
                ),
                body = body,
                contentType = "application/json",
                // Apps Script answers POST with a 302 to
                // script.googleusercontent.com; the fetch must
                // follow it (as GET) to reach the JSON result.
                followRedirects = true,
                outbound = settings.selectedOutboundId.ifBlank { "direct" },
                readTimeoutMs = 90_000,
                fetchTimeoutMs = 55_000,
                immediate = true,
                singleAttempt = true,
                skipBlacklist = true,
            )
            val r = relay.fetch(item, useCache = false)
            if (r.status !in 200..299) {
                throw IOException(
                    "Mail script HTTP ${r.status} via relay " +
                        "(outbound ${item.outbound})" +
                        if (r.status == 403) {
                            " — Apps Script not authorized: run " +
                                "authorizeSitra in the editor, approve " +
                                "Gmail, redeploy New version, access Anyone"
                        } else "",
                )
            }
            r.body.toString(Charsets.UTF_8)
        } else {
            withContext(Dispatchers.IO) { directPost(scriptUrl, body) }
        }
        val json = runCatching { JSONObject(responseText) }.getOrNull()
            ?: throw IOException(
                if (responseText.contains("<html", ignoreCase = true)) {
                    "Mail script returned a web page, not mail data — " +
                        "check the auth key and that the deployment " +
                        "is Execute as Me / access Anyone, new version"
                } else {
                    "Mail script returned non-JSON " +
                        "(${responseText.length} chars)"
                },
            )
        json.optString("e").takeIf { it.isNotBlank() }?.let {
            throw IOException(it)
        }
        val result = json.optJSONObject("result") ?: JSONObject()
        LogStore.log(
            "email",
            "$op -> ok (${responseText.length}B, " +
                "${System.currentTimeMillis() - started}ms, " +
                if (useGnet) {
                    "via relay/${settings.selectedOutboundId})"
                } else {
                    "direct)"
                },
        )
        return result
    }

    /**
     * Direct HTTPS POST with manual Apps Script redirect handling:
     * 301/302/303 become a GET of the Location (googleusercontent),
     * 307/308 re-POST the same body. Up to 5 hops.
     */
    private fun directPost(url: String, body: ByteArray): String {
        var currentUrl = url
        var currentBody: ByteArray? = body
        repeat(6) {
            val conn = URL(currentUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 90_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (currentBody != null) {
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(currentBody.size)
                conn.outputStream.use { it.write(currentBody) }
            } else {
                conn.requestMethod = "GET"
            }
            val status = conn.responseCode
            if (status in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Mail script redirect without Location")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                if (status != 307 && status != 308) currentBody = null
                return@repeat
            }
            val stream = if (status in 200..299) conn.inputStream
                else conn.errorStream
            val bytes = stream?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_RESPONSE_BYTES) {
                        throw IOException("Mail response too large")
                    }
                }
                out.toByteArray()
            } ?: ByteArray(0)
            conn.disconnect()
            if (status !in 200..299) {
                throw IOException(
                    "Mail script HTTP $status (direct)" +
                        if (status == 403) {
                            " — Apps Script not authorized: run " +
                                "authorizeSitra in the editor, approve " +
                                "Gmail, redeploy New version, access Anyone"
                        } else "",
                )
            }
            return bytes.toString(Charsets.UTF_8)
        }
        throw IOException("Too many mail script redirects")
    }

    companion object {
        const val MAX_SEND_ATTACH_BYTES = 7L * 1024 * 1024
        private const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024

        /**
         * Accept a full /exec URL, a /dev URL, or a bare deployment
         * id; return the canonical https /exec URL or "" if invalid.
         */
        fun normalizeScriptUrl(raw: String): String {
            val s = raw.trim()
            if (s.isBlank()) return ""
            if (!s.contains("://") && !s.contains("/")) {
                // Bare deployment id.
                return "https://script.google.com/macros/s/$s/exec"
            }
            val url = if (s.startsWith("http://")) {
                "https://" + s.removePrefix("http://")
            } else {
                s
            }
            if (!url.startsWith("https://") || "/macros/" !in url) return ""
            return when {
                url.endsWith("/exec") -> url
                url.endsWith("/dev") -> url.removeSuffix("/dev") + "/exec"
                url.endsWith("/") -> url + "exec"
                else -> "$url/exec"
            }
        }

        fun parseThreadSummaries(result: JSONObject): List<MailThreadSummary> {
            val arr = result.optJSONArray("threads") ?: JSONArray()
            return List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                MailThreadSummary(
                    id = o.optString("id"),
                    subject = o.optString("subject"),
                    from = o.optString("from"),
                    dateMs = o.optLong("date"),
                    snippet = o.optString("snippet"),
                    unread = o.optBoolean("unread"),
                    messageCount = o.optInt("messageCount", 1),
                    starred = o.optBoolean("starred"),
                    labels = o.optJSONArray("labels")?.let { l ->
                        List(l.length()) { l.optString(it) }
                    } ?: emptyList(),
                )
            }.filter { it.id.isNotBlank() }
        }

        fun parseThread(o: JSONObject): MailThread {
            val arr = o.optJSONArray("messages") ?: JSONArray()
            return MailThread(
                id = o.optString("id"),
                subject = o.optString("subject"),
                unread = o.optBoolean("unread"),
                starred = o.optBoolean("starred"),
                labels = o.optJSONArray("labels")?.let { l ->
                    List(l.length()) { l.optString(it) }
                } ?: emptyList(),
                messages = List(arr.length()) { i ->
                    val m = arr.getJSONObject(i)
                    val atts = m.optJSONArray("attachments") ?: JSONArray()
                    MailMessage(
                        id = m.optString("id"),
                        from = m.optString("from"),
                        to = m.optString("to"),
                        cc = m.optString("cc"),
                        dateMs = m.optLong("date"),
                        subject = m.optString("subject"),
                        plain = m.optString("plain"),
                        html = m.optString("html"),
                        plainTruncated = m.optBoolean("plainTruncated"),
                        htmlTruncated = m.optBoolean("htmlTruncated"),
                        unread = m.optBoolean("unread"),
                        starred = m.optBoolean("starred"),
                        attachments = List(atts.length()) { j ->
                            val a = atts.getJSONObject(j)
                            MailAttachmentMeta(
                                index = a.optInt("index", j),
                                name = a.optString("name"),
                                mime = a.optString("mime"),
                                size = a.optLong("size"),
                            )
                        },
                    )
                },
            )
        }
    }
}
