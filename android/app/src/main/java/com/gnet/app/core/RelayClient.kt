package com.gnet.app.core

import android.util.Base64
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.ScriptStatus
import com.gnet.app.data.StatsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import com.gnet.app.data.SCRIPT_DIRECT_ID
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class RelayItem(
    val url: String,
    val method: String,
    val headers: Map<String, String>,
    val body: ByteArray?,
    val contentType: String?,
    val followRedirects: Boolean = true,
    /** Outbound id, or inline outbound JSON object string. */
    val outbound: String = "direct",
    val outboundIsInline: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("u", url)
        put("m", method)
        put("h", JSONObject(headers))
        if (body != null && body.isNotEmpty()) {
            put("b", Base64.encodeToString(body, Base64.NO_WRAP))
            contentType?.let { put("ct", it) }
        }
        put("r", followRedirects)
        if (!outboundIsInline && outbound == SCRIPT_DIRECT_ID) {
            // Apps Script direct: script fetches itself, no Worker/outbound.
            put("d", 1)
        } else if (outboundIsInline) {
            put("o", runCatching { JSONObject(outbound) }.getOrElse { outbound })
        } else {
            put("o", outbound)
        }
    }

    fun cacheKey(): String = "$method|$url|$outbound"
}

data class RelayResult(
    val status: Int,
    val headers: LinkedHashMap<String, String>,
    val body: ByteArray,
)

/**
 * Apps Script relay client.
 *
 * Wire: TLS to the pinned Google frontend IP with SNI from the SNI pool
 * (DPI sees e.g. www.google.com), HTTP Host: script.google.com,
 * POST /macros/s/<deploymentId>/exec with the JSON envelope
 * {k,u,m,h,b,ct,r,o} / batch {k,q:[...]}. Apps Script answers with a
 * redirect to script.googleusercontent.com which we follow.
 *
 * Features: request batching (30 ms window, max 40), identical-GET
 * coalescing, LRU response cache, multi-script round-robin with
 * 10-minute blacklist on 429/quota, optional parallel relay fan-out.
 */
class RelayClient(
    @Volatile var settings: GNetSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scriptCursor = AtomicInteger(0)
    private val sniCursor = AtomicInteger(0)

    private class ScriptState(val id: String) {
        val requests = AtomicLong()
        val errors = AtomicLong()
        @Volatile var blacklistedUntilMs: Long = 0
    }

    private val scriptStates = ConcurrentHashMap<String, ScriptState>()

    // ── cache ────────────────────────────────────────────────────────────
    private data class CacheEntry(val result: RelayResult, val expiresAtMs: Long, val size: Int)
    private val cache = object : LinkedHashMap<String, CacheEntry>(128, 0.75f, true) {}
    private var cacheBytes = 0L
    private val cacheCapBytes = 50L * 1024 * 1024

    // ── coalescing + batching ────────────────────────────────────────────
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<RelayResult>>()
    private data class Pending(val item: RelayItem, val deferred: CompletableDeferred<RelayResult>)
    private val pending = ArrayDeque<Pending>()
    private val pendingLock = Any()
    @Volatile private var flushScheduled = false

    suspend fun fetch(item: RelayItem): RelayResult {
        if (settings.cacheEnabled && item.method == "GET") {
            synchronized(cache) {
                val hit = cache[item.cacheKey()]
                if (hit != null && System.currentTimeMillis() < hit.expiresAtMs) {
                    StatsStore.onCacheHit()
                    return hit.result
                }
            }
            StatsStore.onCacheMiss()
            // Coalesce concurrent identical GETs onto one upstream fetch.
            val mine = CompletableDeferred<RelayResult>()
            val existing = inFlight.putIfAbsent(item.cacheKey(), mine)
            if (existing != null) return existing.await()
            try {
                val result = enqueue(item)
                mine.complete(result)
                storeInCache(item, result)
                return result
            } catch (e: Exception) {
                mine.completeExceptionally(e)
                throw e
            } finally {
                inFlight.remove(item.cacheKey(), mine)
            }
        }
        return enqueue(item)
    }

    private fun storeInCache(item: RelayItem, result: RelayResult) {
        if (!settings.cacheEnabled || item.method != "GET" || result.status != 200) return
        val cc = HttpUtil.headerOf(result.headers, "cache-control")?.lowercase().orEmpty()
        if ("no-store" in cc || "private" in cc) return
        val maxAge = Regex("""max-age=(\d+)""").find(cc)?.groupValues?.get(1)?.toLongOrNull()
        val ttlMs = (maxAge?.coerceIn(0, 3600) ?: 60) * 1000
        if (ttlMs <= 0) return
        synchronized(cache) {
            val old = cache.put(
                item.cacheKey(),
                CacheEntry(result, System.currentTimeMillis() + ttlMs, result.body.size),
            )
            cacheBytes += result.body.size - (old?.size ?: 0)
            val it = cache.entries.iterator()
            while (cacheBytes > cacheCapBytes && it.hasNext()) {
                val e = it.next(); cacheBytes -= e.value.size; it.remove()
            }
        }
    }

    private suspend fun enqueue(item: RelayItem): RelayResult {
        val deferred = CompletableDeferred<RelayResult>()
        synchronized(pendingLock) {
            pending.addLast(Pending(item, deferred))
            if (pending.size >= MAX_BATCH) {
                flushLocked()
            } else if (!flushScheduled) {
                flushScheduled = true
                scope.launch {
                    delay(BATCH_WINDOW_MS)
                    synchronized(pendingLock) {
                        flushScheduled = false
                        flushLocked()
                    }
                }
            }
        }
        return deferred.await()
    }

    private fun flushLocked() {
        if (pending.isEmpty()) return
        val batch = pending.toList()
        pending.clear()
        scope.launch { runBatch(batch) }
    }

    private suspend fun runBatch(batch: List<Pending>) {
        try {
            val results = execute(batch.map { it.item })
            batch.forEachIndexed { i, p ->
                val r = results.getOrNull(i)
                if (r != null) p.deferred.complete(r)
                else p.deferred.completeExceptionally(IllegalStateException("missing relay result"))
            }
        } catch (e: Exception) {
            // Batch failed as a whole: retry items individually once.
            if (batch.size > 1) {
                batch.forEach { p ->
                    scope.launch {
                        runCatching { execute(listOf(p.item)).first() }
                            .onSuccess { p.deferred.complete(it) }
                            .onFailure { p.deferred.completeExceptionally(it) }
                    }
                }
            } else {
                batch.first().deferred.completeExceptionally(e)
            }
        }
    }

    /** Execute items against one deployment (or fan out if parallelRelay). */
    private suspend fun execute(items: List<RelayItem>): List<RelayResult> {
        val ids = settings.scriptIds.filter { it.isNotBlank() }
        require(ids.isNotEmpty()) { "No Apps Script deployment ID configured" }
        require(settings.authKey.isNotBlank()) { "Auth key not configured" }

        if (settings.parallelRelay && ids.size > 1 && items.size == 1) {
            // Fan out to every script, first success wins.
            return withContext(Dispatchers.IO) {
                val jobs = ids.map { id ->
                    async { runCatching { executeOn(id, items) } }
                }
                var lastError: Throwable? = null
                for (job in jobs) {
                    val r = job.await()
                    if (r.isSuccess) return@withContext r.getOrThrow()
                    lastError = r.exceptionOrNull()
                }
                throw lastError ?: IllegalStateException("parallel relay failed")
            }
        }

        var lastError: Exception? = null
        repeat(minOf(ids.size, 3)) {
            val id = nextScript(ids)
            try {
                return executeOn(id, items)
            } catch (e: Exception) {
                lastError = e
                LogStore.log("relay", "script ${mask(id)} failed: ${e.message}")
            }
        }
        throw lastError ?: IllegalStateException("relay failed")
    }

    private fun nextScript(ids: List<String>): String {
        val now = System.currentTimeMillis()
        repeat(ids.size) {
            val id = ids[Math.floorMod(scriptCursor.getAndIncrement(), ids.size)]
            val state = scriptStates.getOrPut(id) { ScriptState(id) }
            if (state.blacklistedUntilMs <= now) return id
        }
        // All blacklisted: use the one whose blacklist expires first.
        return ids.minByOrNull { scriptStates[it]?.blacklistedUntilMs ?: 0 } ?: ids.first()
    }

    private fun nextSni(): String {
        // Pinned SNI (VPN tab selector) wins over pool rotation.
        val pinned = settings.selectedSni.trim().lowercase()
        if (pinned.isNotBlank()) return pinned
        val pool = settings.sniPool.ifEmpty { listOf("www.google.com") }
        return pool[Math.floorMod(sniCursor.getAndIncrement(), pool.size)]
    }

    private suspend fun executeOn(scriptId: String, items: List<RelayItem>): List<RelayResult> =
        withContext(Dispatchers.IO) {
            val state = scriptStates.getOrPut(scriptId) { ScriptState(scriptId) }
            state.requests.incrementAndGet()
            publishScriptStats()
            try {
                val envelope = if (items.size == 1) {
                    items[0].toJson().apply { put("k", settings.authKey) }
                } else {
                    JSONObject().apply {
                        put("k", settings.authKey)
                        put("q", JSONArray().apply { items.forEach { put(it.toJson()) } })
                    }
                }
                val payload = envelope.toString().toByteArray(Charsets.UTF_8)
                StatsStore.onBytes(up = payload.size.toLong())

                val responseBody = postToAppsScript(scriptId, payload)
                StatsStore.onBytes(down = responseBody.size.toLong())

                val json = JSONObject(String(responseBody, Charsets.UTF_8))
                val results = if (json.has("q")) {
                    val arr = json.getJSONArray("q")
                    List(items.size) { i -> parseResult(arr.optJSONObject(i)) }
                } else {
                    listOf(parseResult(json))
                }
                // Quota / rate-limit signals blacklist this script for 10 min.
                if (results.any { it.status == 429 }) blacklist(state, "429")
                results
            } catch (e: Exception) {
                state.errors.incrementAndGet()
                val msg = e.message.orEmpty().lowercase()
                if ("429" in msg || "quota" in msg || "too many" in msg) {
                    blacklist(state, msg.take(60))
                }
                publishScriptStats()
                throw e
            }
        }

    private fun blacklist(state: ScriptState, why: String) {
        state.blacklistedUntilMs = System.currentTimeMillis() + 10 * 60 * 1000
        LogStore.log("relay", "script ${mask(state.id)} blacklisted 10m ($why)")
        publishScriptStats()
    }

    private fun parseResult(json: JSONObject?): RelayResult {
        if (json == null) throw IllegalStateException("empty relay result")
        json.optString("e").takeIf { it.isNotBlank() }?.let {
            throw IllegalStateException("relay error: $it")
        }
        val headers = LinkedHashMap<String, String>()
        json.optJSONObject("h")?.let { h ->
            h.keys().forEach { k -> headers[k] = h.optString(k) }
        }
        val body = json.optString("b").let {
            if (it.isBlank()) ByteArray(0) else Base64.decode(it, Base64.DEFAULT)
        }
        return RelayResult(json.optInt("s", 200), headers, body)
    }

    /**
     * POST the envelope to Apps Script over the SNI-fronted tunnel and
     * follow the googleusercontent redirect. Returns the final body.
     */
    private fun postToAppsScript(scriptId: String, payload: ByteArray): ByteArray {
        val sni = nextSni()
        TlsUtil.connectPinned(settings.googleIp, 443, sni).use { socket ->
            val out = socket.outputStream
            val head = buildString {
                append("POST /macros/s/").append(scriptId).append("/exec HTTP/1.1\r\n")
                append("Host: script.google.com\r\n")
                append("Content-Type: application/json\r\n")
                append("Content-Length: ").append(payload.size).append("\r\n")
                append("Accept: application/json\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            out.flush()
            val input = BufferedInputStream(socket.inputStream)
            val resp = HttpUtil.readResponse(input, "POST")
                ?: throw IllegalStateException("no response from Apps Script")
            if (resp.status in 301..308) {
                val location = HttpUtil.headerOf(resp.headers, "location")
                    ?: throw IllegalStateException("redirect without Location")
                return followRedirect(location)
            }
            if (resp.status !in 200..299) {
                throw IllegalStateException("Apps Script HTTP ${resp.status}")
            }
            return resp.body
        }
    }

    private fun followRedirect(location: String): ByteArray {
        val uri = URI(location)
        val host = uri.host ?: throw IllegalStateException("bad redirect host")
        val port = if (uri.port > 0) uri.port else 443
        val path = (uri.rawPath.ifBlank { "/" }) +
            (uri.rawQuery?.let { "?$it" } ?: "")
        // The redirect target is a Google host: reach it through the same
        // pinned-IP + fronted-SNI tunnel, real host inside.
        TlsUtil.connectPinned(settings.googleIp, 443, nextSni()).use { socket ->
            val out = socket.outputStream
            val head = buildString {
                append("GET ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host)
                if (port != 443) append(':').append(port)
                append("\r\nAccept: application/json\r\nConnection: close\r\n\r\n")
            }
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            val resp = HttpUtil.readResponse(BufferedInputStream(socket.inputStream), "GET")
                ?: throw IllegalStateException("no response from redirect target")
            if (resp.status !in 200..299) {
                throw IllegalStateException("redirect target HTTP ${resp.status}")
            }
            return resp.body
        }
    }

    /**
     * Outbound-management op through the Apps Script relay envelope:
     * {k:authKey, op, admin:adminKey, data} -> worker JSON response.
     * Preferred management path (workers.dev may be filtered).
     */
    suspend fun adminOp(op: String, data: JSONObject): JSONObject {
        val ids = settings.scriptIds.filter { it.isNotBlank() }
        require(ids.isNotEmpty()) { "No Apps Script deployment ID configured" }
        require(settings.authKey.isNotBlank()) { "Auth key not configured" }
        require(settings.adminKey.isNotBlank()) { "Admin key not configured (Settings)" }
        val envelope = JSONObject().apply {
            put("k", settings.authKey)
            put("op", op)
            put("admin", settings.adminKey)
            put("data", data)
        }
        val payload = envelope.toString().toByteArray(Charsets.UTF_8)
        var lastError: Exception? = null
        repeat(minOf(ids.size, 3)) {
            val id = nextScript(ids)
            try {
                val body = withContext(Dispatchers.IO) { postToAppsScript(id, payload) }
                val json = JSONObject(String(body, Charsets.UTF_8))
                json.optString("e").takeIf { it.isNotBlank() }?.let {
                    throw IllegalStateException(it)
                }
                json.optString("error").takeIf { it.isNotBlank() }?.let {
                    throw IllegalStateException(it)
                }
                return json
            } catch (e: Exception) {
                lastError = e
                LogStore.log("admin", "$op via script ${mask(id)} failed: ${e.message}")
            }
        }
        throw lastError ?: IllegalStateException("admin op failed")
    }

    fun scriptStatuses(): List<ScriptStatus> =
        settings.scriptIds.map { id ->
            val s = scriptStates[id]
            ScriptStatus(
                id = id,
                requests = s?.requests?.get() ?: 0,
                errors = s?.errors?.get() ?: 0,
                blacklistedUntilMs = s?.blacklistedUntilMs ?: 0,
            )
        }

    private fun publishScriptStats() = StatsStore.setScripts(scriptStatuses())

    private fun mask(id: String): String =
        if (id.length > 14) id.take(8) + "…" + id.takeLast(6) else id

    companion object {
        private const val MAX_BATCH = 40
        private const val BATCH_WINDOW_MS = 30L
    }
}
