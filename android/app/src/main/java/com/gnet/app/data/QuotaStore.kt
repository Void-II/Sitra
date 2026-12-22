package com.gnet.app.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** One script's usage for one Pacific day. */
data class QuotaEntry(
    val scriptId: String,
    val items: Long,
    val calls: Long,
)

/**
 * Per-script Apps Script quota ledger (P4).
 *
 * Counts, per deployment ID and per Pacific calendar date
 * (America/Los_Angeles — Apps Script daily quotas reset at Pacific
 * midnight): [QuotaEntry.items] = batch items executed (script-direct
 * `d:1` and Worker-relay items alike; an admin op counts as 1 item) and
 * [QuotaEntry.calls] = envelopes POSTed (each executeOn / admin attempt,
 * so parallel-relay fan-out and retries each count). Usage is recorded
 * when the POST is sent, success or failure — the execution was consumed
 * either way.
 *
 * Persistence: one JSON document
 * `{"2026-12-22":{"<scriptId>":{"items":123,"calls":45}}, ...}` in a
 * private SharedPreferences file, pruned to the last [KEEP_DAYS] days.
 * SettingsStore uses DataStore, but that is async-only; counters are
 * written synchronously from the relay hot path and read synchronously
 * by the UI, so SharedPreferences (`apply()` = async disk write) is the
 * right tool here. Writes are throttled to at most one per second;
 * call [flush] to force (e.g. on service stop).
 *
 * Wiring: call [init] once with an application Context (GNetApp.onCreate
 * or ProxyService start). Until then the store works in-memory only;
 * counts recorded before [init] are merged into the persisted ledger on
 * init, so late wiring loses nothing.
 */
object QuotaStore {

    private const val PREFS_NAME = "gnet_quota"
    private const val PREFS_KEY = "quota_json"
    private const val CF_PREFS_KEY = "cloudflare_quota_json"
    private const val KEEP_DAYS = 7
    private const val PERSIST_THROTTLE_MS = 1_000L

    /** Apps Script quotas reset at midnight Pacific. */
    private val PACIFIC: ZoneId = ZoneId.of("America/Los_Angeles")

    private val lock = Any()

    // date (ISO, Pacific) -> scriptId -> [items, calls]; guarded by lock.
    private val days = mutableMapOf<String, MutableMap<String, LongArray>>()

    // "date|scriptId|threshold" already warned; in-memory only, so an app
    // restart re-warns once if still over a threshold (a useful reminder).
    private val warned = mutableSetOf<String>()

    // Pacific date -> Cloudflare Worker requests counted that day.
    // A relay batch POST that reaches the Worker counts 1 (Code.gs
    // forwards the whole batch in one Worker fetch); all-script-direct
    // batches count 0; admin ops and tunnel envelope items count 1.
    private val cfDays = mutableMapOf<String, Long>()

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
            // Merge: persisted ledger is the base, anything counted
            // in-memory before init is added on top.
            val persisted = parse(p.getString(PREFS_KEY, null))
            for ((date, scripts) in days) {
                val into = persisted.getOrPut(date) { mutableMapOf() }
                for ((scriptId, counts) in scripts) {
                    val cur = into.getOrPut(scriptId) { LongArray(2) }
                    cur[0] += counts[0]; cur[1] += counts[1]
                }
            }
            days.clear(); days.putAll(persisted)
            // Cloudflare ledger: persisted base + in-memory pre-init.
            val cfPersisted = parseCf(p.getString(CF_PREFS_KEY, null))
            for ((date, n) in cfDays) {
                cfPersisted[date] = (cfPersisted[date] ?: 0L) + n
            }
            cfDays.clear(); cfDays.putAll(cfPersisted)
            pruneLocked()
            persistLocked(force = true)
        }
    }

    /**
     * Record one envelope POST to [scriptId] carrying [items] items
     * ([calls] is normally 1; tunnel ops later use the same API).
     */
    fun record(scriptId: String, items: Int, calls: Int) {
        if (scriptId.isBlank() || (items <= 0 && calls <= 0)) return
        synchronized(lock) {
            val today = todayPacific()
            val counts = days.getOrPut(today) { mutableMapOf() }
                .getOrPut(scriptId) { LongArray(2) }
            counts[0] += items.coerceAtLeast(0)
            counts[1] += calls.coerceAtLeast(0)
            pruneLocked()
            dirty = true
            persistLocked(force = false)
        }
    }

    /** Record [requests] Cloudflare Worker requests for today (Pacific). */
    fun recordCloudflare(requests: Int = 1) {
        if (requests <= 0) return
        synchronized(lock) {
            val today = todayPacific()
            cfDays[today] = (cfDays[today] ?: 0L) + requests
            pruneLocked()
            dirty = true
            persistLocked(force = false)
        }
    }

    /** Cloudflare Worker requests counted today (Pacific). */
    fun cloudflareToday(): Long = synchronized(lock) {
        pruneLocked()
        cfDays[todayPacific()] ?: 0L
    }

    /** Today's (Pacific) usage per script, most items first. */
    fun snapshot(): List<QuotaEntry> = snapshot(todayPacific())

    /** Usage for one Pacific date ("yyyy-MM-dd"), most items first. */
    fun snapshot(date: String): List<QuotaEntry> = synchronized(lock) {
        pruneLocked()
        days[date].orEmpty().map { (id, c) -> QuotaEntry(id, c[0], c[1]) }
            .sortedByDescending { it.items }
    }

    /** All retained days, newest date first. */
    fun history(): Map<String, List<QuotaEntry>> = synchronized(lock) {
        pruneLocked()
        days.keys.sortedDescending().associateWith { date ->
            days[date].orEmpty().map { (id, c) -> QuotaEntry(id, c[0], c[1]) }
                .sortedByDescending { it.items }
        }
    }

    /** Today's usage for one script (zeros if none). */
    fun entry(scriptId: String): QuotaEntry = synchronized(lock) {
        val c = days[todayPacific()]?.get(scriptId)
        QuotaEntry(scriptId, c?.get(0) ?: 0, c?.get(1) ?: 0)
    }

    /** Current date in America/Los_Angeles, ISO "yyyy-MM-dd". */
    fun todayPacific(): String = LocalDate.now(PACIFIC).toString()

    /**
     * Milliseconds until the next Pacific midnight (quota reset).
     * DST-correct: computed from zoned date-times, so 23/25-hour days
     * around transitions are handled by java.time.
     */
    fun resetCountdownMs(): Long {
        val now = ZonedDateTime.now(PACIFIC)
        val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(PACIFIC)
        return Duration.between(now, nextMidnight).toMillis().coerceAtLeast(0)
    }

    /**
     * Thresholds (80, 95) of [quotaPerDay] items that [scriptId] has
     * crossed today and that have not been reported yet today. Marks
     * them reported, so each threshold surfaces once per script per day;
     * the caller (RelayClient) logs them. Returns e.g. [80] or [80, 95]
     * if a single batch jumped past both.
     */
    fun newlyCrossedThresholds(scriptId: String, quotaPerDay: Int): List<Int> {
        if (quotaPerDay <= 0) return emptyList()
        synchronized(lock) {
            val today = todayPacific()
            val items = days[today]?.get(scriptId)?.get(0) ?: 0
            return listOf(80, 95).filter { threshold ->
                items * 100 >= quotaPerDay.toLong() * threshold &&
                    warned.add("$today|$scriptId|$threshold")
            }
        }
    }

    /** Force any throttled write to disk (async via apply()). */
    fun flush() = synchronized(lock) { persistLocked(force = true) }

    /** Forget all counts and warnings (UI reset). */
    fun clear() = synchronized(lock) {
        days.clear(); warned.clear(); cfDays.clear()
        dirty = true
        persistLocked(force = true)
    }

    // ── internals ────────────────────────────────────────────────────────

    private fun pruneLocked() {
        val cutoff = LocalDate.now(PACIFIC).minusDays(KEEP_DAYS.toLong())
        val it = days.keys.iterator()
        while (it.hasNext()) {
            val date = runCatching { LocalDate.parse(it.next()) }.getOrNull()
            if (date == null || date.isBefore(cutoff)) it.remove()
        }
        val today = todayPacific()
        warned.removeAll { !it.startsWith("$today|") }
        val cfIt = cfDays.keys.iterator()
        while (cfIt.hasNext()) {
            val date = runCatching { LocalDate.parse(cfIt.next()) }.getOrNull()
            if (date == null || date.isBefore(cutoff)) cfIt.remove()
        }
    }

    private fun persistLocked(force: Boolean) {
        val p = prefs ?: return
        if (!dirty && !force) return
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistMs < PERSIST_THROTTLE_MS) return
        lastPersistMs = now
        dirty = false
        val json = JSONObject()
        for ((date, scripts) in days) {
            val dayJson = JSONObject()
            for ((scriptId, c) in scripts) {
                dayJson.put(scriptId, JSONObject().apply {
                    put("items", c[0]); put("calls", c[1])
                })
            }
            json.put(date, dayJson)
        }
        val cfJson = JSONObject()
        for ((date, n) in cfDays) cfJson.put(date, n)
        p.edit()
            .putString(PREFS_KEY, json.toString())
            .putString(CF_PREFS_KEY, cfJson.toString())
            .apply()
    }

    private fun parseCf(raw: String?): MutableMap<String, Long> {
        val out = mutableMapOf<String, Long>()
        if (raw.isNullOrBlank()) return out
        runCatching {
            val root = JSONObject(raw)
            for (date in root.keys()) out[date] = root.optLong(date)
        }
        return out
    }

    private fun parse(raw: String?): MutableMap<String, MutableMap<String, LongArray>> {
        val out = mutableMapOf<String, MutableMap<String, LongArray>>()
        if (raw.isNullOrBlank()) return out
        runCatching {
            val root = JSONObject(raw)
            for (date in root.keys()) {
                val dayJson = root.optJSONObject(date) ?: continue
                val scripts = mutableMapOf<String, LongArray>()
                for (scriptId in dayJson.keys()) {
                    val o = dayJson.optJSONObject(scriptId) ?: continue
                    scripts[scriptId] = longArrayOf(
                        o.optLong("items"), o.optLong("calls"),
                    )
                }
                if (scripts.isNotEmpty()) out[date] = scripts
            }
        }
        return out
    }
}
