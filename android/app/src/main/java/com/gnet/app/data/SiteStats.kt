package com.gnet.app.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.time.LocalDate

/** One host's relay traffic for today. */
data class SiteStatEntry(
    val host: String,
    val requests: Long,
    /** Body bytes returned to callers (cache hits included). */
    val bytes: Long,
    val cacheHits: Long,
    val cacheMisses: Long,
)

/**
 * Per-host relay traffic stats for today only (P9), local date.
 *
 * Capped at [MAX_HOSTS] hosts: when a new host arrives at the cap, the
 * host with the fewest requests (then fewest bytes) is evicted. The
 * ledger resets automatically when the local date rolls over.
 *
 * Persistence: one JSON document
 * `{"date":"2026-12-22","hosts":{"example.com":{"r":9,"b":12345,"h":2,"m":7}}}`
 * in a private SharedPreferences file (r=requests, b=bytes, h=cache
 * hits, m=cache misses). SettingsStore uses DataStore, but that is
 * async-only; stats are recorded synchronously from the relay hot path
 * and read synchronously by the UI, so SharedPreferences (`apply()` =
 * async disk write) is the right tool here. Writes are throttled to at
 * most one per second; call [flush] to force (e.g. on service stop).
 *
 * Wiring: call [init] once with an application Context (GNetApp.onCreate
 * or ProxyService start). Until then the store works in-memory only;
 * counts recorded before [init] are merged into the persisted ledger on
 * init (if it is for the same day), so late wiring loses nothing.
 */
object SiteStats {

    private const val PREFS_NAME = "gnet_site_stats"
    private const val PREFS_KEY = "site_stats_json"
    private const val MAX_HOSTS = 100
    private const val PERSIST_THROTTLE_MS = 1_000L

    private val lock = Any()

    // host -> [requests, bytes, cacheHits, cacheMisses]; guarded by lock.
    private val hosts = mutableMapOf<String, LongArray>()
    private var date: String = today()

    private var prefs: SharedPreferences? = null
    private var dirty = false
    private var lastPersistMs = 0L

    /**
     * Attach persistence. Idempotent: only the first call loads/merges;
     * later calls are no-ops. Safe from any thread.
     */
    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            val (persistedDate, persisted) = parse(p.getString(PREFS_KEY, null))
            rolloverLocked()
            if (persistedDate == date) {
                // Same day: persisted ledger is the base, anything
                // counted in-memory before init is added on top.
                for ((host, counts) in hosts) {
                    val cur = persisted.getOrPut(host) { LongArray(4) }
                    for (i in 0..3) cur[i] += counts[i]
                }
                hosts.clear(); hosts.putAll(persisted)
                evictLocked(protect = null)
            }
            // Persisted ledger from another day is discarded (today-only).
            persistLocked(force = true)
        }
    }

    /**
     * Record one relayed request to [host] returning [bytesDown] body
     * bytes. [cacheHit] true/false when the response cache was consulted,
     * null when it was not (non-GET, cache disabled, coalesced follower).
     * Blank hosts are ignored.
     */
    fun record(host: String, bytesDown: Long, cacheHit: Boolean?) {
        val h = host.trim().lowercase()
        if (h.isBlank()) return
        synchronized(lock) {
            rolloverLocked()
            if (h !in hosts && hosts.size >= MAX_HOSTS) evictLocked(protect = h)
            val c = hosts.getOrPut(h) { LongArray(4) }
            c[0] += 1
            c[1] += bytesDown.coerceAtLeast(0)
            when (cacheHit) {
                true -> c[2] += 1
                false -> c[3] += 1
                null -> Unit
            }
            dirty = true
            persistLocked(force = false)
        }
    }

    /** Today's hosts, most requests first (ties: most bytes first). */
    fun snapshot(): List<SiteStatEntry> = synchronized(lock) {
        rolloverLocked()
        hosts.map { (host, c) -> SiteStatEntry(host, c[0], c[1], c[2], c[3]) }
            .sortedWith(
                compareByDescending<SiteStatEntry> { it.requests }
                    .thenByDescending { it.bytes },
            )
    }

    /** Local date the current ledger belongs to, ISO "yyyy-MM-dd". */
    fun today(): String = LocalDate.now().toString()

    /** Force any throttled write to disk (async via apply()). */
    fun flush() = synchronized(lock) { persistLocked(force = true) }

    /** Forget today's stats (UI reset). */
    fun clear() = synchronized(lock) {
        hosts.clear()
        date = today()
        dirty = true
        persistLocked(force = true)
    }

    // ── internals ────────────────────────────────────────────────────────

    private fun rolloverLocked() {
        val now = today()
        if (now != date) {
            date = now
            hosts.clear()
            dirty = true
        }
    }

    /** Evict smallest hosts (fewest requests, then bytes) down to the cap. */
    private fun evictLocked(protect: String?) {
        while (hosts.size > MAX_HOSTS ||
            (protect != null && protect !in hosts && hosts.size >= MAX_HOSTS)
        ) {
            val victim = hosts.entries
                .filter { it.key != protect }
                .minWithOrNull(
                    compareBy<Map.Entry<String, LongArray>> { it.value[0] }
                        .thenBy { it.value[1] },
                ) ?: return
            hosts.remove(victim.key)
        }
    }

    private fun persistLocked(force: Boolean) {
        val p = prefs ?: return
        if (!dirty && !force) return
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistMs < PERSIST_THROTTLE_MS) return
        lastPersistMs = now
        dirty = false
        val hostsJson = JSONObject()
        for ((host, c) in hosts) {
            hostsJson.put(host, JSONObject().apply {
                put("r", c[0]); put("b", c[1]); put("h", c[2]); put("m", c[3])
            })
        }
        val json = JSONObject().apply {
            put("date", date)
            put("hosts", hostsJson)
        }
        p.edit().putString(PREFS_KEY, json.toString()).apply()
    }

    private fun parse(raw: String?): Pair<String?, MutableMap<String, LongArray>> {
        val out = mutableMapOf<String, LongArray>()
        if (raw.isNullOrBlank()) return null to out
        var parsedDate: String? = null
        runCatching {
            val root = JSONObject(raw)
            parsedDate = root.optString("date").ifBlank { null }
            val hostsJson = root.optJSONObject("hosts") ?: return@runCatching
            for (host in hostsJson.keys()) {
                val o = hostsJson.optJSONObject(host) ?: continue
                out[host] = longArrayOf(
                    o.optLong("r"), o.optLong("b"),
                    o.optLong("h"), o.optLong("m"),
                )
            }
        }
        return parsedDate to out
    }
}
