package com.gnet.app.core

import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Cloudflare API v4 client for Utilities -> Cloudflare.
 *
 * Transport follows the utility's "Use G-net" switch: on = one
 * relay-envelope item per API call through the selected outbound
 * (api.cloudflare.com may be unreachable directly on restricted
 * networks); off = direct HTTPS from the app. The API token rides
 * in the Authorization header either way and is never logged.
 *
 * Responses use Cloudflare's envelope {success, errors, result};
 * failures surface the first error message, detail goes to Logs.
 */
class CloudflareApi(
    private val settings: GNetSettings,
    private val token: String,
    private val useGnet: Boolean,
) {
    data class Response(val status: Int, val body: ByteArray) {
        val text: String get() = body.toString(Charsets.UTF_8)
        fun json(): JSONObject = JSONObject(text.ifBlank { "{}" })

        /** `result` of a successful envelope, or throw readable. */
        fun result(): Any? {
            val o = runCatching { json() }.getOrNull()
                ?: throw IOException("Cloudflare returned non-JSON " +
                    "(HTTP $status)")
            if (!o.optBoolean("success", status in 200..299)) {
                throw IOException(errorMessage(o, status))
            }
            return if (o.isNull("result")) null else o.opt("result")
        }

        fun resultObject(): JSONObject =
            result() as? JSONObject ?: JSONObject()

        fun resultArray(): JSONArray =
            result() as? JSONArray ?: JSONArray()
    }

    suspend fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String = "application/json",
    ): Response {
        val url = BASE + path
        val headers = buildMap {
            put("Authorization", "Bearer $token")
            if (body != null) put("Content-Type", contentType)
            put("Accept", "application/json")
            put("Accept-Encoding", "identity")
        }
        val response = if (useGnet) {
            val relay = RelayClient(settings.copy(parallelRelay = false))
            val item = RelayItem(
                url = url,
                method = method,
                headers = headers,
                body = body,
                contentType = contentType,
                followRedirects = false,
                outbound = settings.selectedOutboundId
                    .ifBlank { "direct" },
                readTimeoutMs = 90_000,
                fetchTimeoutMs = 55_000,
                immediate = true,
                singleAttempt = true,
                skipBlacklist = true,
            )
            val r = relay.fetch(item, useCache = false)
            Response(r.status, r.body)
        } else {
            withContext(Dispatchers.IO) { direct(method, url, headers, body) }
        }
        LogStore.log(
            "cloudflare",
            "$method $path -> HTTP ${response.status} " +
                "(${response.body.size}B, " +
                if (useGnet) "via relay)" else "direct)",
        )
        return response
    }

    private fun direct(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
    ): Response {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = false
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (body != null) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
        }
        val status = conn.responseCode
        val stream = if (status in 200..299) conn.inputStream
            else conn.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        conn.disconnect()
        return Response(status, bytes)
    }

    suspend fun get(path: String): Response = request("GET", path)

    suspend fun postJson(path: String, json: JSONObject): Response =
        request("POST", path, json.toString().toByteArray())

    suspend fun putJson(path: String, json: JSONObject): Response =
        request("PUT", path, json.toString().toByteArray())

    suspend fun patchJson(path: String, json: JSONObject): Response =
        request("PATCH", path, json.toString().toByteArray())

    suspend fun delete(path: String): Response = request("DELETE", path)

    /** Deploy a single-file module Worker (create or replace).
     *  Multipart: metadata part + worker.js part, per CF API. */
    suspend fun putWorkerScript(
        accountId: String,
        name: String,
        code: String,
        bindings: JSONArray? = null,
    ): Response {
        val boundary = "gnet-" + System.nanoTime().toString(16)
        val metadata = JSONObject().apply {
            put("main_module", "worker.js")
            put("compatibility_date", "2024-11-01")
            bindings?.let { put("bindings", it) }
        }
        val body = buildString {
            append("--$boundary\r\n")
            append("Content-Disposition: form-data; " +
                "name=\"metadata\"\r\n")
            append("Content-Type: application/json\r\n\r\n")
            append(metadata.toString()).append("\r\n")
            append("--$boundary\r\n")
            append("Content-Disposition: form-data; " +
                "name=\"worker.js\"; filename=\"worker.js\"\r\n")
            append("Content-Type: application/javascript+module\r\n\r\n")
            append(code).append("\r\n")
            append("--$boundary--\r\n")
        }.toByteArray(Charsets.UTF_8)
        return request(
            "PUT",
            "/accounts/$accountId/workers/scripts/" + enc(name),
            body,
            "multipart/form-data; boundary=$boundary",
        )
    }

    /**
     * Write one KV value: PUT .../values/{key_name} with the RAW
     * value as body. Cloudflare documents this endpoint for an
     * `application/octet-stream` body (or multipart value/metadata);
     * `text/plain` is not an accepted shape and the write errors.
     * No metadata is sent, so no multipart is needed. Key and
     * namespace are percent-encoded as single path segments.
     */
    suspend fun putKvValue(
        accountId: String,
        namespaceId: String,
        key: String,
        value: String,
    ): Response {
        val shape = kvValuePutShape(accountId, namespaceId, key, value)
        return request(
            shape.method, shape.path, shape.body, shape.contentType,
        )
    }

    /** Account workers.dev subdomain, e.g. "situla" (may be blank). */
    suspend fun accountSubdomain(accountId: String): String =
        get("/accounts/$accountId/workers/subdomain")
            .resultObject().optString("subdomain")

    /** Whether [name] is enabled on the workers.dev subdomain. */
    suspend fun scriptSubdomainEnabled(
        accountId: String,
        name: String,
    ): Boolean = get(
        "/accounts/$accountId/workers/scripts/" +
            enc(name) + "/subdomain",
    ).resultObject().optBoolean("enabled")

    /** Enable/disable [name] on workers.dev; returns new state. */
    suspend fun setScriptSubdomain(
        accountId: String,
        name: String,
        enabled: Boolean,
    ): Boolean = postJson(
        "/accounts/$accountId/workers/scripts/" +
            enc(name) + "/subdomain",
        JSONObject().put("enabled", enabled),
    ).resultObject().optBoolean("enabled", enabled)

    /** Custom-domain hostnames attached to Worker [name]. */
    suspend fun scriptCustomDomains(
        accountId: String,
        name: String,
    ): List<String> {
        val arr = get("/accounts/$accountId/workers/domains")
            .resultArray()
        return List(arr.length()) { arr.optJSONObject(it) }
            .filterNotNull()
            .filter { it.optString("service") == name }
            .map { it.optString("hostname") }
            .filter { it.isNotBlank() }
    }

    /** Pure request shape, so body/content-type can be checked
     *  without Android or network (unit-testable). */
    data class RequestShape(
        val method: String,
        val path: String,
        val contentType: String,
        val body: ByteArray,
    )

    companion object {
        const val BASE = "https://api.cloudflare.com/client/v4"

        fun enc(segment: String): String =
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

        /** Shape of a KV value write (see [putKvValue]). */
        fun kvValuePutShape(
            accountId: String,
            namespaceId: String,
            key: String,
            value: String,
        ): RequestShape = RequestShape(
            method = "PUT",
            path = "/accounts/$accountId/storage/kv/namespaces/" +
                enc(namespaceId) + "/values/" + enc(key),
            contentType = "application/octet-stream",
            body = value.toByteArray(Charsets.UTF_8),
        )

        fun errorMessage(envelope: JSONObject, status: Int): String {
            val errors = envelope.optJSONArray("errors")
            val first = errors?.optJSONObject(0)
            val message = first?.optString("message").orEmpty()
            val code = first?.optInt("code", 0) ?: 0
            return when {
                message.isNotBlank() && code != 0 ->
                    "Cloudflare: $message ($code)"
                message.isNotBlank() -> "Cloudflare: $message"
                else -> "Cloudflare request failed (HTTP $status)"
            }
        }
    }
}
