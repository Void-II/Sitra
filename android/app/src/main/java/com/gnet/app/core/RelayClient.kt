package com.gnet.app.core

import android.util.Base64
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.QuotaStore
import com.gnet.app.data.SCRIPT_DIRECT_ID
import com.gnet.app.data.ScriptStatus
import com.gnet.app.data.SiteStats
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
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.zip.GZIPInputStream
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket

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
    /** Socket read timeout for this item's envelope (not serialized). */
    val readTimeoutMs: Int = 25_000,
    /** Bypass the batching queue (latency-sensitive single packets). */
    val immediate: Boolean = false,
    /** One envelope attempt only; caller owns retries. */
    val singleAttempt: Boolean = false,
    /** Timeouts on this item must not blacklist the script. */
    val skipBlacklist: Boolean = false,
    /** Worker direct-fetch ceiling (ms), serialized as `ft`.
     *  Null = Worker default (20s). Telegram long-poll packets are
     *  held by the DC, so they ask for 55s. */
    val fetchTimeoutMs: Int? = null,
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
        fetchTimeoutMs?.let { put("ft", it) }
        if (!outboundIsInline && outbound == SCRIPT_DIRECT_ID) {
            // Apps Script direct: script fetches itself, no Worker/outbound.
            put("d", 1)
        } else if (outboundIsInline) {
            put("o", runCatching { JSONObject(outbound) }.getOrElse { outbound })
        } else {
            put("o", outbound)
        }
    }

    /**
     * Cache/coalescing key. With [normalizeXGraphql], X/Twitter GraphQL
     * URLs have their volatile query params (variables, features,
     * fieldToggles — different on every call) stripped, keeping the
     * operation name in the path (.../graphql/<id>/<OperationName>), so
     * identical operations actually hit the cache/coalescer.
     */
    fun cacheKey(normalizeXGraphql: Boolean = false): String {
        val effectiveUrl =
            if (normalizeXGraphql) normalizeXGraphqlUrl(url) ?: url else url
        return "$method|$effectiveUrl|$outbound"
    }
}

private val X_GRAPHQL_HOSTS = setOf("x.com", "twitter.com", "api.twitter.com")
private val X_VOLATILE_PARAMS = setOf("variables", "features", "fieldtoggles")

/** Normalized URL, or null if [url] is not an X GraphQL URL. */
private fun normalizeXGraphqlUrl(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (host !in X_GRAPHQL_HOSTS) return null
    val path = uri.rawPath ?: return null
    if ("/graphql/" !in path) return null
    val kept = uri.rawQuery.orEmpty().split('&')
        .filter { it.isNotBlank() }
        .filter { param ->
            param.substringBefore('=').lowercase() !in X_VOLATILE_PARAMS
        }
    return buildString {
        append(uri.scheme ?: "https").append("://").append(host)
        if (uri.port > 0) append(':').append(uri.port)
        append(path)
        if (kept.isNotEmpty()) append('?').append(kept.joinToString("&"))
    }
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
 * Features: request batching (RTT-adaptive 30/80/150 ms window, max 40),
 * identical-GET coalescing, LRU response cache, multi-script round-robin
 * with 10-minute blacklist on 429/quota, optional parallel relay fan-out,
 * keep-alive TLS connection pool keyed by SNI (+ [prewarm]), per-script
 * quota ledger ([QuotaStore]) and per-host stats ([SiteStats]).
 *
 * Note: this class has no Context (constructor takes settings only), so
 * QuotaStore/SiteStats persistence must be wired by the coordinator via
 * `QuotaStore.init(context)` / `SiteStats.init(context)` (e.g. in
 * GNetApp.onCreate). Until then both stores count in-memory and merge
 * into the persisted ledger on init.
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
        val consecutiveTimeouts = AtomicInteger(0)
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

    // ── RTT-adaptive batch window ────────────────────────────────────────
    // EMA of executeOn round-trips (POST + redirect follow). Fast relay:
    // flush quickly; slow relay: wait longer to build bigger batches and
    // amortize the per-envelope cost.
    private val rttLock = Any()
    private var rttEmaMs = -1.0 // guarded by rttLock; -1 = no sample yet

    /** Smoothed relay round-trip in ms, 0 until the first sample. */
    val relayRttEmaMs: Long
        get() = synchronized(rttLock) {
            if (rttEmaMs < 0) 0 else rttEmaMs.toLong()
        }

    /** Current batching window: 30 ms if EMA <800, 80 ms if <2000, else 150. */
    fun currentBatchWindowMs(): Long = synchronized(rttLock) {
        when {
            rttEmaMs < 0 || rttEmaMs < 800 -> 30L
            rttEmaMs < 2000 -> 80L
            else -> 150L
        }
    }

    private fun onRttSample(sampleMs: Long) {
        synchronized(rttLock) {
            rttEmaMs = if (rttEmaMs < 0) sampleMs.toDouble()
            else rttEmaMs * 0.8 + sampleMs * 0.2
        }
    }

    suspend fun fetch(item: RelayItem, useCache: Boolean = true): RelayResult {
        val host = hostOf(item.url)
        if (item.immediate) {
            return try {
                val result = execute(listOf(item)).first()
                SiteStats.record(host, result.body.size.toLong(), cacheHit = null)
                result
            } catch (e: Exception) {
                SiteStats.record(host, 0, cacheHit = null)
                throw e
            }
        }
        if (useCache && settings.cacheEnabled && item.method == "GET") {
            val key = item.cacheKey(settings.normalizeXGraphql)
            synchronized(cache) {
                val hit = cache[key]
                if (hit != null && System.currentTimeMillis() < hit.expiresAtMs) {
                    StatsStore.onCacheHit()
                    SiteStats.record(host, hit.result.body.size.toLong(), cacheHit = true)
                    return hit.result
                }
            }
            StatsStore.onCacheMiss()
            // Coalesce concurrent identical GETs onto one upstream fetch.
            val mine = CompletableDeferred<RelayResult>()
            val existing = inFlight.putIfAbsent(key, mine)
            if (existing != null) {
                // Follower: a request served, but the cache was neither
                // hit nor missed by us — cacheHit = null.
                return try {
                    val result = existing.await()
                    SiteStats.record(host, result.body.size.toLong(), cacheHit = null)
                    result
                } catch (e: Exception) {
                    SiteStats.record(host, 0, cacheHit = null)
                    throw e
                }
            }
            try {
                val result = enqueue(item)
                mine.complete(result)
                storeInCache(item, result, key)
                SiteStats.record(host, result.body.size.toLong(), cacheHit = false)
                return result
            } catch (e: Exception) {
                mine.completeExceptionally(e)
                SiteStats.record(host, 0, cacheHit = false)
                throw e
            } finally {
                inFlight.remove(key, mine)
            }
        }
        return try {
            val result = enqueue(item)
            SiteStats.record(host, result.body.size.toLong(), cacheHit = null)
            result
        } catch (e: Exception) {
            SiteStats.record(host, 0, cacheHit = null)
            throw e
        }
    }

    private fun storeInCache(item: RelayItem, result: RelayResult, key: String) {
        if (!settings.cacheEnabled || item.method != "GET" || result.status != 200) return
        val cc = HttpUtil.headerOf(result.headers, "cache-control")?.lowercase().orEmpty()
        if ("no-store" in cc || "private" in cc) return
        val maxAge = Regex("""max-age=(\d+)""").find(cc)?.groupValues?.get(1)?.toLongOrNull()
        val ttlMs = (maxAge?.coerceIn(0, 3600) ?: 60) * 1000
        if (ttlMs <= 0) return
        synchronized(cache) {
            val old = cache.put(
                key,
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
                    delay(currentBatchWindowMs())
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
            // Fan out to every script, first success wins. Each executeOn
            // records its own quota usage, so fan-out counts per script.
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
        // Fail over across scripts; with a single script, retry once
        // on a forced-fresh connection (timeout/stale are retryable).
        val attempts = when {
            items.any { it.singleAttempt } -> 1
            ids.size == 1 -> 2
            else -> minOf(ids.size, 3)
        }
        repeat(attempts) { attempt ->
            val id = nextScript(ids)
            try {
                return executeOn(id, items, forceFresh = attempt > 0)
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

    /**
     * Record quota for one envelope about to be POSTed to [scriptId]
     * ([items] batch items; admin ops pass 1) and log 80%/95% threshold
     * crossings once per script per Pacific day.
     */
    private fun recordQuota(
        scriptId: String,
        items: Int,
        cloudflare: Boolean = false,
    ) {
        QuotaStore.record(scriptId, items, calls = 1)
        // One Worker fetch per envelope POST that reaches the Worker
        // (batch included); script-direct-only batches never touch it.
        if (cloudflare) QuotaStore.recordCloudflare(1)
        for (threshold in QuotaStore.newlyCrossedThresholds(
            scriptId, settings.quotaPerDay,
        )) {
            val entry = QuotaStore.entry(scriptId)
            LogStore.log(
                "quota",
                "script ${mask(scriptId)} at $threshold% of daily quota " +
                    "(${entry.items}/${settings.quotaPerDay} items, " +
                    "resets in ${QuotaStore.resetCountdownMs() / 60_000}m Pacific)",
            )
        }
    }

    /** Add a random `_pad` field when envelope padding is enabled. The
     *  backend picks known fields only, so `_pad` is ignored there; it
     *  randomizes envelope length against DPI fingerprinting. */
    private fun JSONObject.withPadding(): JSONObject {
        if (settings.envelopePadding) put("_pad", randomPad())
        return this
    }

    private fun randomPad(): String {
        val alphabet =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val len = secureRandom.nextInt(MAX_PAD_CHARS + 1) // 0..512
        return buildString(len) {
            repeat(len) { append(alphabet[secureRandom.nextInt(alphabet.length)]) }
        }
    }

    private suspend fun executeOn(
        scriptId: String,
        items: List<RelayItem>,
        forceFresh: Boolean = false,
    ): List<RelayResult> =
        withContext(Dispatchers.IO) {
            val state = scriptStates.getOrPut(scriptId) { ScriptState(scriptId) }
            state.requests.incrementAndGet()
            publishScriptStats()
            try {
                val envelope = (if (items.size == 1) {
                    items[0].toJson().apply { put("k", settings.authKey) }
                } else {
                    JSONObject().apply {
                        put("k", settings.authKey)
                        put("q", JSONArray().apply { items.forEach { put(it.toJson()) } })
                    }
                }).withPadding()
                val payload = envelope.toString().toByteArray(Charsets.UTF_8)
                StatsStore.onBytes(up = payload.size.toLong())

                // Quota is consumed by the execution attempt: record as
                // the POST goes out, whatever the outcome.
                recordQuota(
                    scriptId, items.size,
                    cloudflare = items.any {
                        it.outboundIsInline ||
                            it.outbound != SCRIPT_DIRECT_ID
                    },
                )
                val startedNs = System.nanoTime()
                val trace = RelayTrace()
                val responseBody = try {
                    postToAppsScript(
                        scriptId, payload, trace, forceFresh,
                        readTimeoutMs = items.maxOf { it.readTimeoutMs },
                    )
                } catch (e: Exception) {
                    LogStore.log(
                        "relay",
                        "trace script ${mask(scriptId)} " +
                            "sni=${trace.sni} ip=${settings.googleIp} " +
                            "payload=${payload.size}B ${trace.summary()} " +
                            "FAILED: ${e.message}",
                    )
                    throw e
                }
                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000
                if (elapsedMs > SLOW_RELAY_LOG_MS) {
                    LogStore.log(
                        "relay",
                        "trace script ${mask(scriptId)} " +
                            "sni=${trace.sni} ip=${settings.googleIp} " +
                            "payload=${payload.size}B " +
                            "resp=${responseBody.size}B ${trace.summary()}",
                    )
                }
                state.consecutiveTimeouts.set(0)
                onRttSample(elapsedMs)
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
                if (!items.any { it.skipBlacklist } &&
                    (e is SocketTimeoutException || "timeout" in msg ||
                        "timed out" in msg)
                ) {
                    // Repeated timeouts: brief blacklist so failover
                    // prefers other scripts (2 min, not quota's 10).
                    if (state.consecutiveTimeouts.incrementAndGet() >= 2) {
                        state.blacklistedUntilMs =
                            System.currentTimeMillis() + 2 * 60 * 1000
                        state.consecutiveTimeouts.set(0)
                        LogStore.log(
                            "relay",
                            "script ${mask(scriptId)} blacklisted 2m " +
                                "(repeated relay timeouts)",
                        )
                    }
                }
                if (!items.any { it.skipBlacklist } &&
                    ("429" in msg || "quota" in msg || "too many" in msg)
                ) {
                    blacklist(state, msg.take(60))
                }
                publishScriptStats()
                throw e
            }
        }

    private fun blacklist(state: ScriptState, why: String) {
        state.blacklistedUntilMs = System.currentTimeMillis() + 10 * 60 * 1000
        LogStore.log("relay", "script ${mask(state.id)} blacklisted 10m ($why)")
        publishScriptStats(force = true)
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

    // ── keep-alive connection pool ───────────────────────────────────────
    // Raw SSLSocket per call before; now connections whose response had
    // explicit framing (Content-Length or chunked) and no
    // "Connection: close" are returned to a small pool keyed by
    // (host, SNI). A connection that served Host: script.google.com
    // must NEVER be reused for the script.googleusercontent.com
    // redirect (or vice versa): the Google frontend closes / does not
    // answer cross-host reuse on a fronted-SNI connection, which
    // surfaced as "no response from GET target". The BufferedInputStream
    // is kept with the socket so any buffered bytes are preserved.
    // Close-delimited responses are never pooled. Idle TTL 45 s, max 4.

    private class PooledConn(
        val socket: SSLSocket,
        val input: BufferedInputStream,
        val sni: String,
        val ip: String,
        /** Real HTTP host this connection served (pool key part). */
        val hostKey: String,
        @Volatile var idleSinceMs: Long,
    )

    // Pool state lives in the companion (shared by every
    // RelayClient in the process): Telegram's bridge, the proxy
    // core and the utility APIs each build their own client, and a
    // per-instance pool meant Telegram's first packets always paid
    // cold TCP+TLS for both hosts even when the core had prewarmed
    // connections parked. A pooled connection carries no account
    // state (fronted SNI to the pinned Google IP; real Host and
    // auth key travel inside each request), so sharing is safe;
    // borrow/prune still key on (host, SNI, IP) with the borrowing
    // client's settings.

    /**
     * Pre-open [count] TLS connections to the pinned Google IP with
     * rotating SNI (handshake only, no HTTP request) and park them in
     * the keep-alive pool, so the first relay POSTs skip TCP+TLS setup.
     * Non-blocking; call when the proxy/VPN starts or the app comes to
     * the foreground. No-op for connections already pooled; concurrent
     * calls collapse into one.
     */
    fun prewarm(count: Int = 3) {
        if (count <= 0) return
        if (!prewarmInFlight.compareAndSet(false, true)) return
        scope.launch {
            try {
                val ip = settings.googleIp
                // Warm the redirect host too: every envelope is
                // POST script.google.com -> 302 -> GET
                // script.googleusercontent.com, and pooling only
                // the POST host left the first packet paying a
                // second cold TLS handshake for the redirect.
                val targets = listOf(SCRIPT_HOST to count, REDIRECT_HOST to 1)
                for ((hostKey, want) in targets) {
                    val need = synchronized(poolLock) {
                        prunePoolLocked()
                        want - idlePool.count {
                            it.ip == ip && it.hostKey == hostKey
                        }
                    }
                    repeat(need.coerceAtLeast(0)) {
                        val sni = nextSni()
                        runCatching {
                            val socket = TlsUtil.connectPinned(ip, 443, sni)
                            socket.soTimeout = RELAY_READ_TIMEOUT_MS
                            offerIdle(
                                PooledConn(
                                    socket,
                                    BufferedInputStream(socket.inputStream),
                                    sni, ip, hostKey,
                                    System.currentTimeMillis(),
                                ),
                            )
                        }.onFailure {
                            LogStore.log(
                                "relay",
                                "prewarm $hostKey $sni failed: ${it.message}",
                            )
                        }
                    }
                }
            } finally {
                prewarmInFlight.set(false)
            }
        }
    }

    /** Idle pooled connections right now (diagnostics/UI). */
    fun idlePoolSize(): Int = synchronized(poolLock) {
        prunePoolLocked()
        idlePool.size
    }

    /** Close all idle pooled connections (proxy stop / settings
     *  change). Pool is process-shared, so this also drops idle
     *  connections other clients parked; they reconnect on next
     *  borrow. In-use connections are never touched. */
    fun closeIdlePool() {
        synchronized(poolLock) {
            idlePool.forEach { runCatching { it.socket.close() } }
            idlePool.clear()
        }
    }

    /** Drop expired / wrong-IP / closed idle connections. Holds poolLock. */
    private fun prunePoolLocked() {
        val now = System.currentTimeMillis()
        val ip = settings.googleIp
        val pinned = settings.selectedSni.trim().lowercase()
        val it = idlePool.iterator()
        while (it.hasNext()) {
            val conn = it.next()
            if (now - conn.idleSinceMs > POOL_TTL_MS ||
                conn.ip != ip || conn.socket.isClosed ||
                (pinned.isNotBlank() && conn.sni != pinned)
            ) {
                runCatching { conn.socket.close() }
                it.remove()
            }
        }
    }

    /**
     * Borrow a pooled connection for ([hostKey], [sni]), or open a
     * fresh one. [forceFresh] skips the pool entirely — used on the
     * stale-connection retry, where borrowing another pooled (possibly
     * equally stale, e.g. prewarmed) connection burned the one retry
     * and still failed with "no response".
     * Returns the connection and whether it came from the pool.
     */
    private fun borrow(
        sni: String,
        hostKey: String,
        forceFresh: Boolean = false,
        readTimeoutMs: Int = RELAY_READ_TIMEOUT_MS,
    ): Pair<PooledConn, Boolean> {
        if (!forceFresh) {
            synchronized(poolLock) {
                prunePoolLocked()
                val idx = idlePool.indexOfFirst {
                    it.sni == sni && it.hostKey == hostKey
                }
                if (idx >= 0) {
                    val conn = idlePool.removeAt(idx)
                    runCatching { conn.socket.soTimeout = readTimeoutMs }
                    return conn to true
                }
            }
        }
        val ip = settings.googleIp
        val socket = TlsUtil.connectPinned(ip, 443, sni)
        socket.soTimeout = readTimeoutMs
        return PooledConn(
            socket, BufferedInputStream(socket.inputStream),
            sni, ip, hostKey, System.currentTimeMillis(),
        ) to false
    }

    /** Return [conn] to the pool if the response allows reuse, else close. */
    private fun release(conn: PooledConn, resp: HttpResponse) {
        if (!isReusable(resp)) {
            runCatching { conn.socket.close() }
            return
        }
        conn.idleSinceMs = System.currentTimeMillis()
        offerIdle(conn)
    }

    private fun offerIdle(conn: PooledConn) {
        synchronized(poolLock) {
            prunePoolLocked()
            if (idlePool.size >= MAX_IDLE_CONNS || conn.ip != settings.googleIp) {
                runCatching { conn.socket.close() }
            } else {
                idlePool.addLast(conn)
            }
        }
    }

    /** Reuse is only safe with explicit response framing and no
     *  server-requested close; a close-delimited body means the socket
     *  is already at EOF. */
    private fun isReusable(resp: HttpResponse): Boolean {
        val connection = HttpUtil.headerOf(resp.headers, "connection")
            ?.lowercase().orEmpty()
        if ("close" in connection) return false
        val chunked = HttpUtil.headerOf(resp.headers, "transfer-encoding")
            ?.lowercase()?.contains("chunked") == true
        val hasLength = HttpUtil.headerOf(resp.headers, "content-length") != null
        return chunked || hasLength
    }

    /**
     * One HTTP request/response exchange over a (possibly pooled)
     * connection. If a pooled connection turns out stale (server closed
     * it while idle: write fails, or EOF before any response byte), the
     * request is retried once on a fresh connection — the envelope never
     * reached the server in that case, and the relay is at-least-once
     * anyway (execute() retries on other scripts). Failures after
     * response bytes started are NOT retried here.
     */
    private fun exchange(
        sni: String,
        hostKey: String,
        method: String,
        head: String,
        payload: ByteArray?,
        trace: RelayTrace? = null,
        forceFreshFirst: Boolean = false,
        readTimeoutMs: Int = RELAY_READ_TIMEOUT_MS,
    ): HttpResponse {
        var retried = false
        var forceFresh = forceFreshFirst
        val stageLabel = if (method == "POST") "POST response"
            else "redirect GET response"
        while (true) {
            val borrowStart = System.nanoTime()
            val (conn, wasPooled) = borrow(sni, hostKey, forceFresh, readTimeoutMs)
            trace?.mark(
                if (wasPooled) "borrow-pooled" else "connect/TLS",
                borrowStart,
            )
            val exchangeStart = System.nanoTime()
            try {
                val out = conn.socket.outputStream
                out.write(head.toByteArray(Charsets.ISO_8859_1))
                if (payload != null) out.write(payload)
                out.flush()
                trace?.mark("$method sent", exchangeStart)
                val resp = HttpUtil.readResponse(conn.input, method)
                if (resp == null) {
                    // EOF before any response byte: classic stale
                    // pooled connection (server closed it while idle).
                    runCatching { conn.socket.close() }
                    if (wasPooled && !retried) {
                        retried = true
                        forceFresh = true
                        continue
                    }
                    throw IllegalStateException(
                        "no response from $method $hostKey" +
                            if (wasPooled) " (pooled conn)" else " (fresh conn)",
                    )
                }
                trace?.mark(
                    "$stageLabel HTTP ${resp.status} ${resp.body.size}B",
                    exchangeStart,
                )
                release(conn, resp)
                return resp
            } catch (e: SocketTimeoutException) {
                runCatching { conn.socket.close() }
                val waitedMs = (System.nanoTime() - exchangeStart) / 1_000_000
                trace?.mark("$stageLabel TIMEOUT", exchangeStart)
                // Do not retry here: the request reached the server
                // (script/worker still working). execute() fails over
                // to the next script / fresh retry, ProxyCore may
                // fall back to script-direct.
                throw SocketTimeoutException(
                    "relay timeout at $stageLabel " +
                        "(script execution/worker fetch slow) " +
                        "after ${waitedMs}ms sni=$sni " +
                        "ip=${settings.googleIp} host=$hostKey",
                )
            } catch (e: IOException) {
                runCatching { conn.socket.close() }
                // Stale pooled conns also fail as reset/SSL errors on
                // read, not just clean EOF. Retry once, fresh. The
                // relay is at-least-once anyway (execute() retries on
                // other scripts); a stale conn means the request
                // almost certainly never reached the server.
                if (wasPooled && !retried) {
                    retried = true
                    forceFresh = true
                    continue
                }
                throw e
            }
        }
    }

    /**
     * POST the envelope to Apps Script over the SNI-fronted tunnel and
     * follow the googleusercontent redirect. Returns the final body.
     */
    private fun postToAppsScript(
        scriptId: String,
        payload: ByteArray,
        trace: RelayTrace? = null,
        forceFresh: Boolean = false,
        readTimeoutMs: Int = RELAY_READ_TIMEOUT_MS,
    ): ByteArray {
        // Pinned SNI (e.g. www.google.com) is used for BOTH the POST
        // and the redirect GET: nextSni() returns the pin, and the
        // same value is threaded through followRedirect below.
        val sni = nextSni()
        trace?.sni = sni
        val head = buildString {
            append("POST /macros/s/").append(scriptId).append("/exec HTTP/1.1\r\n")
            append("Host: script.google.com\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: ").append(payload.size).append("\r\n")
            append("Accept: application/json\r\n")
            append("Connection: keep-alive\r\n\r\n")
        }
        val resp = exchange(
            sni, SCRIPT_HOST, "POST", head, payload, trace, forceFresh,
            readTimeoutMs,
        )
        if (resp.status in 301..308) {
            val location = HttpUtil.headerOf(resp.headers, "location")
                ?: throw IllegalStateException("redirect without Location")
            // Same fronted SNI, but a DIFFERENT pool host key: the
            // POST connection is never reused cross-host.
            trace?.mark("redirect HTTP ${resp.status}", System.nanoTime())
            return followRedirect(location, sni, trace, readTimeoutMs)
        }
        if (resp.status !in 200..299) {
            throw IllegalStateException(
                "Apps Script HTTP ${resp.status}" +
                    if (resp.status == 403) {
                        " — script not authorized (run authorizeSitra " +
                            "in the editor, approve, redeploy New " +
                            "version, access Anyone)"
                    } else "",
            )
        }
        return maybeGunzip(resp)
    }

    private fun followRedirect(
        location: String,
        sni: String,
        trace: RelayTrace? = null,
        readTimeoutMs: Int = RELAY_READ_TIMEOUT_MS,
    ): ByteArray {
        var current = location
        // Apps Script occasionally chains a second 302 on the
        // googleusercontent target; follow up to 3 redirects total.
        repeat(3) {
            val uri = URI(current)
            val host = uri.host ?: throw IllegalStateException("bad redirect host")
            val port = if (uri.port > 0) uri.port else 443
            val path = (uri.rawPath.ifBlank { "/" }) +
                (uri.rawQuery?.let { "?$it" } ?: "")
            // The redirect target is a Google host: reach it through
            // the same pinned-IP + fronted-SNI tunnel, real host inside.
            val head = buildString {
                append("GET ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host)
                if (port != 443) append(':').append(port)
                append("\r\nAccept: application/json\r\nConnection: keep-alive\r\n\r\n")
            }
            val resp = try {
                exchange(
                    sni, host, "GET", head, payload = null, trace = trace,
                    readTimeoutMs = readTimeoutMs,
                )
            } catch (e: Exception) {
                LogStore.log("relay", "redirect GET $host failed: ${e.message}")
                throw e
            }
            if (resp.status in 301..308) {
                val next = HttpUtil.headerOf(resp.headers, "location")
                    ?: throw IllegalStateException("redirect without Location")
                trace?.mark("redirect HTTP ${resp.status}", System.nanoTime())
                current = next
                return@repeat
            }
            if (resp.status !in 200..299) {
                LogStore.log("relay", "redirect GET $host -> HTTP ${resp.status}")
                throw IllegalStateException("redirect target HTTP ${resp.status}")
            }
            return maybeGunzip(resp)
        }
        throw IllegalStateException("too many Apps Script redirects")
    }

    /** Apps Script/Google may gzip the envelope JSON even though we
     *  send no Accept-Encoding; decompress before JSON parsing. */
    private fun maybeGunzip(resp: HttpResponse): ByteArray {
        val enc = HttpUtil.headerOf(resp.headers, "content-encoding")
            ?.lowercase().orEmpty()
        val gzipped = "gzip" in enc ||
            (resp.body.size >= 2 &&
                resp.body[0] == 0x1f.toByte() &&
                resp.body[1] == 0x8b.toByte())
        if (!gzipped) return resp.body
        return runCatching {
            GZIPInputStream(resp.body.inputStream()).readBytes()
        }.getOrDefault(resp.body)
    }

    /**
     * Outbound-management op through the Apps Script relay envelope:
     * {k:authKey, op, admin:adminKey, data} -> worker JSON response.
     * Preferred management path (workers.dev may be filtered).
     * Counts as 1 quota call + 1 item per attempt.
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
        }.withPadding()
        val payload = envelope.toString().toByteArray(Charsets.UTF_8)
        var lastError: Exception? = null
        repeat(minOf(ids.size, 3)) {
            val id = nextScript(ids)
            try {
                recordQuota(id, items = 1, cloudflare = true)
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

    /**
     * Send ONE raw envelope item (tunnel op) and return its raw result
     * object, WITHOUT throwing on a per-item `e` (caller interprets).
     * Single attempt, no batch/cache/retry: retrying a tunnel write
     * duplicates bytes, retrying a read can drop drained bytes.
     * Counts 1 quota item + 1 call.
     */
    suspend fun sendEnvelopeItem(item: JSONObject): JSONObject {
        val ids = settings.scriptIds.filter { it.isNotBlank() }
        require(ids.isNotEmpty()) { "No Apps Script deployment ID configured" }
        require(settings.authKey.isNotBlank()) { "Auth key not configured" }
        val envelope = JSONObject().apply {
            put("k", settings.authKey)
            put("q", org.json.JSONArray().put(item))
        }.withPadding()
        val id = nextScript(ids)
        recordQuota(id, items = 1, cloudflare = true)
        val body = withContext(Dispatchers.IO) {
            postToAppsScript(id, envelope.toString().toByteArray(Charsets.UTF_8))
        }
        StatsStore.onBytes(up = 0, down = body.size.toLong())
        val json = JSONObject(String(body, Charsets.UTF_8))
        val q = json.optJSONArray("q")
        if (q != null && q.length() > 0) return q.getJSONObject(0)
        json.optString("e").takeIf { it.isNotBlank() }?.let {
            return JSONObject().put("e", it)
        }
        return JSONObject().put("e", "unexpected tunnel envelope response")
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

    // Throttled: executeOn published per envelope (every Telegram
    // packet), allocating the status list each time. Counts are
    // exact in ScriptState; the Script tab snapshot refreshes at
    // most 2/s and on the next envelope after a quiet spell.
    // Blacklist changes force an immediate publish.
    private val lastScriptPublishAtMs = AtomicLong(0)

    private fun publishScriptStats(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastScriptPublishAtMs.get() < 500) return
        lastScriptPublishAtMs.set(now)
        StatsStore.setScripts(scriptStatuses())
    }

    private fun mask(id: String): String =
        if (id.length > 14) id.take(8) + "…" + id.takeLast(6) else id

    companion object {
        // Process-shared idle pool (see pool comment above).
        private val poolLock = Any()
        private val idlePool = ArrayDeque<PooledConn>() // guarded by poolLock
        private val prewarmInFlight = AtomicBoolean(false)

        private const val MAX_BATCH = 40
        private const val MAX_PAD_CHARS = 512
        private const val MAX_IDLE_CONNS = 6
        private const val POOL_TTL_MS = 45_000L
        private const val SCRIPT_HOST = "script.google.com"
        private const val REDIRECT_HOST = "script.googleusercontent.com"
        /** Read timeout on relay sockets only (raw pipe unaffected). */
        const val RELAY_READ_TIMEOUT_MS = 25_000
        private const val SLOW_RELAY_LOG_MS = 5_000L
        private val secureRandom = SecureRandom()
    }
}

/** Per-attempt stage timings for relay diagnostics. */
class RelayTrace {
    @Volatile var sni: String = ""
    private val startNs = System.nanoTime()
    private val stages = mutableListOf<String>()

    @Synchronized
    fun mark(stage: String, sinceNs: Long) {
        val stageMs = (System.nanoTime() - sinceNs) / 1_000_000
        val totalMs = (System.nanoTime() - startNs) / 1_000_000
        stages += "$stage ${stageMs}ms (+${totalMs}ms)"
    }

    @Synchronized
    fun summary(): String =
        "stages[" + stages.joinToString(" -> ") + "]"
}

/** Host of [url] lowercased, "" if unparseable (SiteStats ignores ""). */
private fun hostOf(url: String): String {
    runCatching { URI(url).host }.getOrNull()
        ?.takeIf { it.isNotBlank() }?.let { return it.lowercase() }
    // URI.host is null for hosts it rejects (e.g. underscores); parse
    // the authority manually as a fallback.
    return url.substringAfter("://", "")
        .substringBefore('/').substringBefore('?').substringBefore('#')
        .substringAfter('@').substringBefore(':')
        .trim().lowercase()
}
