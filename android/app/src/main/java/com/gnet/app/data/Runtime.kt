package com.gnet.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** In-memory log ring buffer shown in the Logs tab.
 *
 * Identical tag+message repeated within [DEDUPE_WINDOW_MS] is suppressed
 * and folded into the original line as a " (×N)" suffix (updated live),
 * so retry storms (CA rejections, pipe failures) don't flood the tab.
 * The rendered line format is unchanged, so the Logs parser, search and
 * share keep working. */
object LogStore {
    private const val MAX_LINES = 500
    private const val DEDUPE_WINDOW_MS = 10_000L
    private const val MAX_DEDUPE_KEYS = 64
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lock = Any()

    private class Recent(
        val base: String,
        var rendered: String,
        var lastAtMs: Long,
        var count: Int,
    )

    // Insertion-ordered, capped; guarded by [lock] (fmt is not
    // thread-safe either, so formatting happens under the lock too).
    private val recent = LinkedHashMap<String, Recent>()

    fun log(tag: String, message: String) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val key = "$tag\u0000$message"
            val seen = recent[key]
            if (seen != null && now - seen.lastAtMs <= DEDUPE_WINDOW_MS) {
                seen.lastAtMs = now
                seen.count++
                val updated = seen.base + " (×${seen.count})"
                val lines = _lines.value
                val idx = lines.lastIndexOf(seen.rendered)
                if (idx >= 0) {
                    _lines.value = lines.toMutableList()
                        .apply { this[idx] = updated }
                    seen.rendered = updated
                    return
                }
                // Original line scrolled out of the ring; fall through
                // and emit a fresh line.
                recent.remove(key)
            }
            val line = "${fmt.format(Date(now))} [$tag] $message"
            recent[key] = Recent(line, line, now, 1)
            while (recent.size > MAX_DEDUPE_KEYS) {
                recent.remove(recent.keys.first())
            }
            _lines.update { (it + line).takeLast(MAX_LINES) }
        }
    }

    fun clear() {
        synchronized(lock) {
            recent.clear()
            _lines.value = emptyList()
        }
    }
}

data class ScriptStatus(
    val id: String,
    val requests: Long = 0,
    val errors: Long = 0,
    val blacklistedUntilMs: Long = 0,
) {
    val blacklisted: Boolean get() = System.currentTimeMillis() < blacklistedUntilMs
    val maskedId: String
        get() = if (id.length > 14) id.take(8) + "…" + id.takeLast(6) else id
}

data class Stats(
    val running: Boolean = false,
    val vpnActive: Boolean = false,
    val requests: Long = 0,
    val errors: Long = 0,
    val bytesUp: Long = 0,
    val bytesDown: Long = 0,
    val cacheHits: Long = 0,
    val cacheMisses: Long = 0,
    val startedAtMs: Long = 0,
    val scripts: List<ScriptStatus> = emptyList(),
    val lastError: String? = null,
)

/** Live counters shared between proxy core, relay client and UI. */
object StatsStore {
    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    private val requests = AtomicLong()
    private val errors = AtomicLong()
    private val bytesUp = AtomicLong()
    private val bytesDown = AtomicLong()
    private val cacheHits = AtomicLong()
    private val cacheMisses = AtomicLong()

    fun setRunning(running: Boolean, vpnActive: Boolean = _stats.value.vpnActive) {
        _stats.update {
            it.copy(
                running = running,
                vpnActive = if (running) vpnActive else false,
                startedAtMs = if (running) System.currentTimeMillis() else it.startedAtMs,
            )
        }
    }

    fun setVpnActive(active: Boolean) = _stats.update { it.copy(vpnActive = active) }

    fun onRequest(up: Long = 0, down: Long = 0) {
        requests.incrementAndGet()
        bytesUp.addAndGet(up); bytesDown.addAndGet(down)
        TrafficTotalsStore.onDelta(up, down)
        publish()
    }

    fun onBytes(up: Long = 0, down: Long = 0) {
        bytesUp.addAndGet(up); bytesDown.addAndGet(down)
        TrafficTotalsStore.onDelta(up, down)
        publish()
    }

    fun onError(message: String) {
        errors.incrementAndGet()
        // Details belong in Logs, not in the UI (v0.7.1): every error
        // that used to surface as on-screen debug text is logged here,
        // at the single choke point, even when the caller didn't log.
        LogStore.log("error", message)
        _stats.update { it.copy(lastError = message) }
        publish()
    }

    fun onCacheHit() { cacheHits.incrementAndGet(); publish() }
    fun onCacheMiss() { cacheMisses.incrementAndGet(); publish() }

    fun setScripts(scripts: List<ScriptStatus>) =
        _stats.update { it.copy(scripts = scripts) }

    private fun publish() {
        _stats.update {
            it.copy(
                requests = requests.get(), errors = errors.get(),
                bytesUp = bytesUp.get(), bytesDown = bytesDown.get(),
                cacheHits = cacheHits.get(), cacheMisses = cacheMisses.get(),
            )
        }
    }
}

/** Lifetime (persistent, cumulative) uploaded/downloaded bytes. */
data class LifetimeTraffic(
    val up: Long = 0,
    val down: Long = 0,
)

/**
 * Persistent cumulative traffic totals shown in the VPN hero card.
 *
 * Deltas are taken at the source — [StatsStore.onBytes] /
 * [StatsStore.onRequest], the same increments that feed the session
 * counters — instead of sampling session stats from the UI. That way
 * traffic is counted while another tab is open or the UI is in the
 * background, and there is no last-seen bookkeeping to get wrong when
 * the session counters reset on process/service restart: a restart
 * simply starts a fresh session counter while these totals keep
 * accumulating from the persisted base.
 *
 * Persistence: separate DataStore keys via [SettingsStore] (not the
 * settings JSON), so config export/import can never reset or clobber
 * them. Deltas are coalesced and flushed every [FLUSH_INTERVAL_MS];
 * at most that interval of traffic is lost if the process is killed
 * abruptly. [init] is called once from the UI root; until it runs
 * (e.g. the service restarted the process without the UI) deltas are
 * held in memory as pending and merged with the persisted base on
 * init, so nothing counted in-process is dropped.
 */
object TrafficTotalsStore {
    private const val FLUSH_INTERVAL_MS = 2_000L

    private val _totals = MutableStateFlow(LifetimeTraffic())
    val totals: StateFlow<LifetimeTraffic> = _totals.asStateFlow()

    private val pendingUp = AtomicLong()
    private val pendingDown = AtomicLong()
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var store: SettingsStore? = null

    /** Idempotent; safe to call on every UI-root composition. */
    fun init(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val settingsStore = SettingsStore(context.applicationContext)
        store = settingsStore
        scope.launch {
            // Merge the persisted base under whatever already
            // accumulated in this process before init ran. Flushing
            // only starts after this, so pre-init deltas are still
            // entirely in pending and cannot be double-counted.
            val persisted = runCatching {
                settingsStore.trafficTotals.first()
            }.getOrDefault(LifetimeTraffic())
            _totals.update {
                LifetimeTraffic(
                    up = persisted.up + it.up,
                    down = persisted.down + it.down,
                )
            }
            while (true) {
                delay(FLUSH_INTERVAL_MS)
                flush()
            }
        }
    }

    /** Record one traffic delta (same values as the session stats). */
    fun onDelta(up: Long, down: Long) {
        val safeUp = up.coerceAtLeast(0)
        val safeDown = down.coerceAtLeast(0)
        if (safeUp == 0L && safeDown == 0L) return
        pendingUp.addAndGet(safeUp)
        pendingDown.addAndGet(safeDown)
        _totals.update {
            it.copy(up = it.up + safeUp, down = it.down + safeDown)
        }
    }

    /** Reset lifetime totals to zero, persisted. Pending deltas are
     *  dropped so the next flush cannot resurrect them. */
    fun reset() {
        pendingUp.set(0)
        pendingDown.set(0)
        _totals.value = LifetimeTraffic()
        val settingsStore = store ?: return
        scope.launch {
            runCatching { settingsStore.resetTrafficTotals() }
        }
    }

    private suspend fun flush() {
        val settingsStore = store ?: return
        val up = pendingUp.getAndSet(0)
        val down = pendingDown.getAndSet(0)
        if (up == 0L && down == 0L) return
        runCatching { settingsStore.addTrafficTotals(up, down) }
            .onFailure {
                // Retry on the next tick; totals already include
                // these bytes, only persistence is behind.
                pendingUp.addAndGet(up)
                pendingDown.addAndGet(down)
            }
    }
}
