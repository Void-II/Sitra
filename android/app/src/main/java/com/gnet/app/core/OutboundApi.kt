package com.gnet.app.core

import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.QuotaStore
import com.gnet.app.data.RemoteOutbound
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

data class OutboundTestResult(
    val ok: Boolean,
    val status: Int?,
    val ms: Long?,
    val error: String?,
)

/**
 * Outbound management API client. Outbounds live in Cloudflare KV,
 * managed through the Worker; secrets come back masked.
 *
 * Preferred path: Apps Script relay envelope {k, op, admin, data}
 * (workers.dev may be filtered). Fallback: direct HTTPS to the Worker
 * URL with `x-admin-key` header.
 *
 * KV is eventually consistent: changes may take ~a minute to apply
 * everywhere.
 */
class OutboundApi(
    @Volatile var settings: GNetSettings,
    private val relayProvider: () -> RelayClient,
) {

    suspend fun list(): List<RemoteOutbound> {
        val json = if (settings.manageViaScript) {
            relay().adminOp("outbounds.list", JSONObject())
        } else {
            direct("GET", "/api/outbounds", null)
        }
        // Current workers return an array [{id, ...def}]; older deployed
        // workers return an object map {id: def}. Accept both so sync
        // works before Mahdi redeploys the Worker.
        val arr = json.optJSONArray("outbounds")
        if (arr != null) {
            return List(arr.length()) {
                RemoteOutbound.fromJson(arr.getJSONObject(it))
            }.filter { it.id.isNotBlank() }
        }
        val map = json.optJSONObject("outbounds")
        if (map != null) {
            return map.keys().asSequence().map { id ->
                val def = map.optJSONObject(id) ?: JSONObject()
                RemoteOutbound.fromJson(
                    JSONObject(def.toString()).put("id", id),
                )
            }.filter { it.id.isNotBlank() }.toList()
        }
        throw IllegalStateException(serverError(json, "unexpected sync response"))
    }

    suspend fun upsert(data: JSONObject) {
        val json = if (settings.manageViaScript) {
            relay().adminOp("outbounds.upsert", data)
        } else {
            direct("POST", "/api/outbounds", data)
        }
        checkOk(json, "upsert")
        LogStore.log("admin", "outbound '${data.optString("id")}' saved to KV")
    }

    suspend fun delete(id: String) {
        val json = if (settings.manageViaScript) {
            relay().adminOp("outbounds.delete", JSONObject().put("id", id))
        } else {
            direct(
                "DELETE",
                "/api/outbounds/" + URLEncoder.encode(id, "UTF-8"),
                null,
            )
        }
        checkOk(json, "delete")
        LogStore.log("admin", "outbound '$id' deleted from KV")
    }

    suspend fun test(id: String): OutboundTestResult {
        val json = if (settings.manageViaScript) {
            relay().adminOp("outbounds.test", JSONObject().put("id", id))
        } else {
            direct("POST", "/api/outbounds/test", JSONObject().put("id", id))
        }
        return OutboundTestResult(
            ok = json.optBoolean("ok", false),
            status = if (json.has("status") && !json.isNull("status"))
                json.optInt("status") else null,
            ms = if (json.has("ms") && !json.isNull("ms"))
                json.optLong("ms") else null,
            error = json.optString("error").ifBlank { null }
                ?: json.optString("e").ifBlank { null },
        )
    }

    private fun relay(): RelayClient = relayProvider().also { it.settings = settings }

    private fun checkOk(json: JSONObject, what: String) {
        if (!json.optBoolean("ok", false)) {
            throw IllegalStateException(serverError(json, "$what failed"))
        }
    }

    /** The server's own error message, never a raw JSON dump. */
    private fun serverError(json: JSONObject, fallback: String): String =
        json.optString("error").ifBlank { null }
            ?: json.optString("e").ifBlank { null }
            ?: fallback

    private suspend fun direct(
        method: String, path: String, body: JSONObject?,
    ): JSONObject = withContext(Dispatchers.IO) {
        val base = settings.workerUrl.trim().trimEnd('/')
        require(base.isNotBlank()) { "Worker URL not configured (Settings)" }
        require(settings.adminKey.isNotBlank()) { "Admin key not configured (Settings)" }
        // Direct Worker API call: counts against Cloudflare quota.
        QuotaStore.recordCloudflare(1)
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("x-admin-key", settings.adminKey)
        conn.setRequestProperty("Accept", "application/json")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        val json = runCatching { JSONObject(text) }.getOrElse {
            throw IllegalStateException("Worker HTTP $code: ${text.take(200)}")
        }
        if (code !in 200..299) {
            throw IllegalStateException(
                serverError(json, "Worker HTTP $code"),
            )
        }
        json
    }

    companion object {
        /**
         * Parse a vless:// link into upsert fields.
         * vless://uuid@host:port?security=tls&type=ws&host=cdn.example&path=/ws#name
         * -> {url: "wss://cdn.example:port/ws", uuid, suggestedId: name}
         */
        data class VlessLink(
            val url: String,
            val uuid: String,
            val name: String?,
            /** WS Host header override (host/sni param), if any. */
            val host: String?,
            /** Link address (often a CDN anycast IP), kept for display. */
            val address: String? = null,
        )

        fun parseVlessLink(link: String): VlessLink? {
            return try {
                val uri = URI(link.trim())
                if (!uri.scheme.equals("vless", true)) return null
                val uuid = uri.userInfo ?: return null
                val query = (uri.rawQuery ?: "").split('&')
                    .mapNotNull {
                        val i = it.indexOf('=')
                        if (i < 0) null
                        else it.substring(0, i) to
                            java.net.URLDecoder.decode(it.substring(i + 1), "UTF-8")
                    }.toMap()
                // Worker fetch() cannot set TLS SNI separately from
                // the URL host. Xray dials the link address (often a
                // CDN anycast IP) with SNI/Host = host param, but a
                // Worker fetching wss://<IP>/... sends SNI=<IP> and
                // the edge (e.g. Vercel) cannot route it. So when a
                // host/sni domain is present the stored URL dials
                // that domain; the link address is kept separately
                // for display/fallback only.
                val address = uri.host ?: return null
                val wsHost = query["host"]?.ifBlank { null }
                    ?: query["sni"]?.ifBlank { null }
                val dialHost = wsHost ?: address
                val port = if (uri.port > 0) uri.port else 443
                val rawPath = query["path"]?.ifBlank { null } ?: "/"
                val path = if (rawPath.startsWith("/")) rawPath
                    else "/$rawPath"
                val scheme = if (query["security"] == "none" && port == 80) "ws" else "wss"
                val url = "$scheme://$dialHost" +
                    (if (port == 443 && scheme == "wss") "" else ":$port") +
                    path.replace(" ", "%20")
                val name = uri.fragment?.let {
                    java.net.URLDecoder.decode(it, "UTF-8")
                }?.ifBlank { null }
                VlessLink(url, uuid, name, wsHost, address)
            } catch (e: Exception) {
                null
            }
        }
    }
}
