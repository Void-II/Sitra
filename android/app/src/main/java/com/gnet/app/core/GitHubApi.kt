package com.gnet.app.core

import android.util.Base64
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom

/** Stop switch for Utilities -> GitHub (Utilities list Stop button). */
object GitHubControl {
    private val _stopped = MutableStateFlow(false)
    val stopped: StateFlow<Boolean> = _stopped
    fun stop() {
        _stopped.value = true
        LogStore.log("github", "Stop requested; activity halted.")
    }
    fun resume() { _stopped.value = false }
}

/**
 * GitHub REST API client (Utilities -> GitHub).
 * Transport follows Use Sitra: on = relay envelope through the
 * selected outbound, off = direct HTTPS. Token in Authorization
 * header, never logged. Redirects followed (zipball/logs/assets);
 * direct mode drops Authorization on cross-host redirects.
 */
class GitHubApi(
    private val settings: GNetSettings,
    private val token: String,
    private val useGnet: Boolean,
) {
    data class Response(
        val status: Int,
        val body: ByteArray,
        val headers: Map<String, String> = emptyMap(),
    ) {
        val text: String get() = body.toString(Charsets.UTF_8)
        fun json(): JSONObject =
            runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        fun array(): JSONArray =
            runCatching { JSONArray(text) }.getOrDefault(JSONArray())
        /** Throw readable error unless 2xx. Returns this. */
        fun ok(): Response {
            if (status in 200..299) return this
            throw IOException(errorMessage(status, text))
        }
        fun obj(): JSONObject = ok().json()
        fun arr(): JSONArray = ok().array()
    }

    @Volatile var rateRemaining: String = ""
        private set
    @Volatile var rateLimit: String = ""
        private set

    suspend fun request(
        method: String,
        pathOrUrl: String,
        json: JSONObject? = null,
        accept: String = "application/vnd.github+json",
        rawBody: ByteArray? = null,
        contentType: String = "application/json",
    ): Response {
        if (GitHubControl.stopped.value) {
            throw IOException("GitHub stopped from Utilities. " +
                "Tap refresh to resume.")
        }
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl
            else BASE + pathOrUrl
        val body = rawBody ?: json?.toString()?.toByteArray()
        val headers = buildMap {
            if (token.isNotBlank()) put("Authorization", "Bearer $token")
            put("Accept", accept)
            put("X-GitHub-Api-Version", "2022-11-28")
            put("Accept-Encoding", "identity")
            if (body != null) put("Content-Type", contentType)
        }
        val response = if (useGnet) {
            val relay = RelayClient(settings.copy(parallelRelay = false))
            val r = relay.fetch(
                RelayItem(
                    url = url, method = method, headers = headers,
                    body = body, contentType = contentType,
                    followRedirects = true,
                    outbound = settings.selectedOutboundId
                        .ifBlank { "direct" },
                    readTimeoutMs = 120_000,
                    fetchTimeoutMs = 110_000,
                    immediate = true, singleAttempt = true,
                    skipBlacklist = true,
                ),
                useCache = false,
            )
            Response(r.status, r.body, r.headers)
        } else {
            withContext(Dispatchers.IO) {
                direct(method, url, headers, body)
            }
        }
        rateRemaining = header(response, "x-ratelimit-remaining")
        rateLimit = header(response, "x-ratelimit-limit")
        LogStore.log(
            "github",
            "$method ${url.removePrefix(BASE)} -> HTTP " +
                "${response.status} (${response.body.size}B, " +
                (if (useGnet) "via relay)" else "direct)"),
        )
        return response
    }

    private fun header(r: Response, name: String): String =
        r.headers.entries.firstOrNull {
            it.key.equals(name, ignoreCase = true)
        }?.value ?: ""

    private fun direct(
        method: String, url: String,
        headers: Map<String, String>, body: ByteArray?,
        redirects: Int = 0,
    ): Response {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20_000
        conn.readTimeout = 90_000
        conn.instanceFollowRedirects = false
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (body != null) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
        }
        val status = conn.responseCode
        if (status in intArrayOf(301, 302, 303, 307, 308) &&
            redirects < 5
        ) {
            val loc = conn.getHeaderField("Location")
            conn.disconnect()
            if (!loc.isNullOrBlank()) {
                val next = URL(URL(url), loc).toString()
                val nextHeaders = if (URL(next).host == URL(url).host) {
                    headers
                } else headers - "Authorization"
                val nextMethod =
                    if (status == 303) "GET" else method
                return direct(
                    nextMethod, next, nextHeaders,
                    if (nextMethod == "GET") null else body,
                    redirects + 1,
                )
            }
        }
        val stream = if (status in 200..399) conn.inputStream
            else conn.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        val respHeaders = conn.headerFields.entries
            .filter { it.key != null }
            .associate { it.key to it.value.joinToString(",") }
        conn.disconnect()
        return Response(status, bytes, respHeaders)
    }

    suspend fun get(path: String): Response = request("GET", path)
    suspend fun post(path: String, json: JSONObject = JSONObject()) =
        request("POST", path, json)
    suspend fun put(path: String, json: JSONObject = JSONObject()) =
        request("PUT", path, json)
    suspend fun patch(path: String, json: JSONObject) =
        request("PATCH", path, json)
    suspend fun delete(path: String, json: JSONObject? = null) =
        request("DELETE", path, json)

    companion object {
        const val BASE = "https://api.github.com"

        fun enc(segment: String): String =
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

        /** Encode a repo file path, keeping slashes. */
        fun encPath(path: String): String =
            path.split('/').joinToString("/") { enc(it) }

        fun errorMessage(status: Int, text: String): String {
            val o = runCatching { JSONObject(text) }.getOrNull()
            val message = o?.optString("message").orEmpty()
            val errors = o?.optJSONArray("errors")
            val detail = (0 until (errors?.length() ?: 0))
                .mapNotNull { errors?.optJSONObject(it) }
                .map {
                    it.optString("message").ifBlank {
                        listOf(it.optString("resource"),
                            it.optString("field"),
                            it.optString("code"))
                            .filter { s -> s.isNotBlank() }
                            .joinToString(" ")
                    }
                }.filter { it.isNotBlank() }
                .joinToString("; ")
            return when {
                status == 401 ->
                    "GitHub: token rejected (401). Check the token " +
                        "and its expiry."
                status == 403 && message.contains("rate limit", true) ->
                    "GitHub: rate limit hit. Wait or use a token."
                message.isNotBlank() && detail.isNotBlank() ->
                    "GitHub: $message — $detail (HTTP $status)"
                message.isNotBlank() ->
                    "GitHub: $message (HTTP $status)"
                else -> "GitHub request failed (HTTP $status)"
            }
        }
    }
}

/**
 * libsodium crypto_box_seal (sealed box) for Actions secrets:
 * ephemeral X25519 keypair, nonce = Blake2b-24(eph_pk || repo_pk),
 * shared = HSalsa20(X25519(eph_sk, repo_pk), zero16), then
 * XSalsa20-Poly1305 secretbox. Output eph_pk || tag || ciphertext,
 * base64 — exactly what GitHub's secrets API expects.
 * Primitives from BouncyCastle (already bundled for the CA).
 */
object SealedBox {
    fun sealBase64(publicKeyBase64: String, plain: String): String {
        val recipientPk = Base64.decode(publicKeyBase64, Base64.DEFAULT)
        require(recipientPk.size == 32) { "Bad repo public key" }
        val gen = X25519KeyPairGenerator()
        gen.init(X25519KeyGenerationParameters(SecureRandom()))
        val pair = gen.generateKeyPair()
        val ephSk = pair.private as X25519PrivateKeyParameters
        val ephPk = (pair.public as X25519PublicKeyParameters).encoded
        val agreement = X25519Agreement()
        agreement.init(ephSk)
        val sharedRaw = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(
            X25519PublicKeyParameters(recipientPk, 0), sharedRaw, 0,
        )
        val shared = hsalsa20(sharedRaw, ByteArray(16))
        val nonce = ByteArray(24)
        Blake2bDigest(192).apply {
            update(ephPk, 0, ephPk.size)
            update(recipientPk, 0, recipientPk.size)
            doFinal(nonce, 0)
        }
        val sealed = secretBox(shared, nonce,
            plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(ephPk + sealed, Base64.NO_WRAP)
    }

    /** XSalsa20-Poly1305 secretbox (crypto_secretbox_easy). */
    internal fun secretBox(
        key: ByteArray, nonce: ByteArray, plain: ByteArray,
    ): ByteArray {
        val engine = XSalsa20Engine()
        engine.init(true, ParametersWithIV(KeyParameter(key), nonce))
        val keystream = ByteArray(32 + plain.size)
        engine.processBytes(ByteArray(keystream.size), 0,
            keystream.size, keystream, 0)
        val cipher = ByteArray(plain.size) { i ->
            (plain[i].toInt() xor keystream[32 + i].toInt()).toByte()
        }
        val poly = Poly1305()
        poly.init(KeyParameter(keystream.copyOfRange(0, 32)))
        poly.update(cipher, 0, cipher.size)
        val tag = ByteArray(poly.macSize)
        poly.doFinal(tag, 0)
        return tag + cipher
    }

    /** HSalsa20 core: 32-byte key + 16-byte nonce -> 32-byte subkey. */
    internal fun hsalsa20(key: ByteArray, nonce: ByteArray): ByteArray {
        fun le(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xff) or
                ((b[off + 1].toInt() and 0xff) shl 8) or
                ((b[off + 2].toInt() and 0xff) shl 16) or
                ((b[off + 3].toInt() and 0xff) shl 24)
        val x = IntArray(16)
        val sigma = "expand 32-byte k".toByteArray(Charsets.US_ASCII)
        x[0] = le(sigma, 0); x[5] = le(sigma, 4)
        x[10] = le(sigma, 8); x[15] = le(sigma, 12)
        for (i in 0..3) {
            x[1 + i] = le(key, i * 4)
            x[11 + i] = le(key, 16 + i * 4)
            x[6 + i] = le(nonce, i * 4)
        }
        fun rot(v: Int, n: Int) = (v shl n) or (v ushr (32 - n))
        fun qr(a: Int, b: Int, c: Int, d: Int) {
            x[b] = x[b] xor rot(x[a] + x[d], 7)
            x[c] = x[c] xor rot(x[b] + x[a], 9)
            x[d] = x[d] xor rot(x[c] + x[b], 13)
            x[a] = x[a] xor rot(x[d] + x[c], 18)
        }
        repeat(10) {
            qr(0, 4, 8, 12); qr(5, 9, 13, 1)
            qr(10, 14, 2, 6); qr(15, 3, 7, 11)
            qr(0, 1, 2, 3); qr(5, 6, 7, 4)
            qr(10, 11, 8, 9); qr(15, 12, 13, 14)
        }
        val out = ByteArray(32)
        val idx = intArrayOf(0, 5, 10, 15, 6, 7, 8, 9)
        idx.forEachIndexed { i, j ->
            val v = x[j]
            out[i * 4] = v.toByte()
            out[i * 4 + 1] = (v ushr 8).toByte()
            out[i * 4 + 2] = (v ushr 16).toByte()
            out[i * 4 + 3] = (v ushr 24).toByte()
        }
        return out
    }
}
