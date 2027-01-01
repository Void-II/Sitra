package com.gnet.app.core

import android.content.Context
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared transport for the lightweight read-only utilities
 * (Prices, RSS, Mahsa Alert). Follows each utility's "Use Sitra"
 * switch exactly like GitHub/Email: on = one relay envelope
 * through the selected outbound, off = direct HTTPS from the app.
 * GET only; these utilities never send user data anywhere.
 */
object UtilityStop {
    private val flows = mutableMapOf<String, MutableStateFlow<Boolean>>()

    @Synchronized
    private fun flow(id: String): MutableStateFlow<Boolean> =
        flows.getOrPut(id) { MutableStateFlow(false) }

    fun stopped(id: String): StateFlow<Boolean> = flow(id)
    fun isStopped(id: String): Boolean = flow(id).value

    fun stop(id: String) {
        flow(id).value = true
        LogStore.log(id, "Stop requested from Utilities.")
    }

    fun resume(id: String) {
        flow(id).value = false
    }
}

object UtilityNet {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    /** Hard ceiling so a huge layer/feed cannot OOM the app or
     *  blow the relay envelope; callers surface this as an error. */
    const val MAX_BODY_BYTES = 12 * 1024 * 1024

    data class Result(val status: Int, val body: ByteArray) {
        val text: String get() = body.toString(Charsets.UTF_8)
        fun ok(): Result {
            if (status in 200..299) return this
            throw IOException("HTTP $status")
        }
    }

    suspend fun get(
        settings: GNetSettings,
        useGnet: Boolean,
        utilityId: String,
        url: String,
        accept: String = "application/json",
    ): Result {
        if (UtilityStop.isStopped(utilityId)) {
            throw IOException(
                "Stopped from Utilities. Tap refresh to resume.",
            )
        }
        val headers = mapOf(
            "Accept" to accept,
            "Accept-Encoding" to "identity",
            "User-Agent" to UA,
        )
        val result = if (useGnet) {
            val relay = RelayClient(
                settings.copy(parallelRelay = false),
            )
            val r = relay.fetch(
                RelayItem(
                    url = url, method = "GET", headers = headers,
                    body = null, contentType = null,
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
            Result(r.status, r.body)
        } else {
            withContext(Dispatchers.IO) { direct(url, headers) }
        }
        if (result.body.size > MAX_BODY_BYTES) {
            throw IOException(
                "Response too large " +
                    "(${result.body.size / 1024} KB).",
            )
        }
        LogStore.log(
            utilityId,
            "GET ${url.take(110)} -> HTTP ${result.status} " +
                "(${result.body.size}B, " +
                (if (useGnet) "via relay)" else "direct)"),
        )
        return result
    }

    private fun direct(
        url: String,
        headers: Map<String, String>,
        redirects: Int = 0,
    ): Result {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 20_000
        conn.readTimeout = 90_000
        conn.instanceFollowRedirects = false
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val status = conn.responseCode
        if (status in intArrayOf(301, 302, 303, 307, 308) &&
            redirects < 5
        ) {
            val loc = conn.getHeaderField("Location")
            conn.disconnect()
            if (!loc.isNullOrBlank()) {
                return direct(
                    URL(URL(url), loc).toString(), headers,
                    redirects + 1,
                )
            }
        }
        val stream = if (status in 200..399) conn.inputStream
            else conn.errorStream
        val bytes = stream?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BODY_BYTES) break
            }
            out.toByteArray()
        } ?: ByteArray(0)
        conn.disconnect()
        return Result(status, bytes)
    }
}

/**
 * Tiny on-disk cache for utility payloads (prices, feeds, layers).
 * Keyed by a caller string; the file mtime is the fetch time, so
 * stale data can still be shown (labelled) when a refresh fails —
 * important on a restricted network.
 */
object UtilityCache {
    data class Entry(val body: ByteArray, val fetchedAtMs: Long) {
        val text: String get() = body.toString(Charsets.UTF_8)
        fun ageMs(): Long =
            System.currentTimeMillis() - fetchedAtMs
        fun fresh(maxAgeMs: Long): Boolean = ageMs() <= maxAgeMs
    }

    private fun file(context: Context, key: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val dir = File(context.filesDir, "utility-cache")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$digest.bin")
    }

    fun read(context: Context, key: String): Entry? {
        val f = file(context, key)
        if (!f.isFile || f.length() == 0L) return null
        return runCatching {
            Entry(f.readBytes(), f.lastModified())
        }.getOrNull()
    }

    fun write(context: Context, key: String, body: ByteArray) {
        runCatching {
            val f = file(context, key)
            f.writeBytes(body)
            f.setLastModified(System.currentTimeMillis())
        }
    }
}

/** "12:04" today, "3 Jan 12:04" otherwise. */
fun utilityTimeLabel(ms: Long): String {
    if (ms <= 0) return ""
    val now = Date()
    val then = Date(ms)
    val sameDay = SimpleDateFormat("yyyyMMdd", Locale.US)
        .let { it.format(now) == it.format(then) }
    val pattern = if (sameDay) "HH:mm" else "d MMM HH:mm"
    return SimpleDateFormat(pattern, Locale.US).format(then)
}
