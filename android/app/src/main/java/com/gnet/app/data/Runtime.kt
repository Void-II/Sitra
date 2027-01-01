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

/**
 * [perf] timing hooks. Tab/telegram entry points live in App.kt /
 * TelegramScreen (not edited here); the nav onClick and the
 * Telegram utility entry call [tabSwitch] / [telegramOpen] so a
 * pasted log shows switch cadence, and [since] times a span the
 * caller started with [nowNs]. Logs go through [LogStore] (itself
 * publish-coalesced), never straight to the UI.
 */
object PerfLog {
    fun nowNs(): Long = System.nanoTime()

    fun since(label: String, startedNs: Long) {
        val ms = (System.nanoTime() - startedNs) / 1_000_000
        LogStore.log("perf", "[perf] $label ${ms}ms")
    }

    @Volatile private var lastTab: String? = null
    @Volatile private var lastTabAtNs: Long = 0L

    /** Call from the bottom-nav onClick with the destination tab. */
    fun tabSwitch(to: String) {
        val now = System.nanoTime()
        val from = lastTab
        val gapMs = if (lastTabAtNs == 0L) -1
            else (now - lastTabAtNs) / 1_000_000
        lastTab = to
        lastTabAtNs = now
        LogStore.log(
            "perf",
            "[perf] tab switch ${from ?: "start"}->$to" +
                if (gapMs >= 0) " (prev tab ${gapMs}ms)" else "",
        )
    }

    @Volatile private var telegramOpenedAtNs: Long = 0L

    /** Call when the Telegram utility page is entered. */
    fun telegramOpen() {
        telegramOpenedAtNs = System.nanoTime()
        LogStore.log("perf", "[perf] telegram open")
    }

    /** Call when Telegram first shows content / reaches READY. */
    fun telegramReady(stage: String) {
        val started = telegramOpenedAtNs
        if (started == 0L) return
        telegramOpenedAtNs = 0L
        since("telegram open->$stage", started)
    }
}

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
    // Publish at most ~10 snapshots/s: log() is called per relay
    // envelope / Telegram packet, and copying the 500-line list +
    // waking the Logs collector on every call put allocation and
    // main-thread work on the traffic hot path (tab-switch jank
    // while connected, even with Logs closed). Lines accumulate in
    // [buffer] exactly; only the StateFlow snapshot is coalesced,
    // with a trailing publish so the last line always lands.
    private const val PUBLISH_INTERVAL_MS = 100L
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lock = Any()
    private val buffer = ArrayList<String>(MAX_LINES) // guarded by lock
    private val publishScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val publishScheduled = AtomicBoolean(false)
    @Volatile private var lastPublishAtMs = 0L
    @Volatile private var generation = 0L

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
        // Redact at the sink, before dedupe/storage, so no caller
        // (Kotlin or Python via the bridge) can leak a token, key,
        // session, password, keyed URL, UUID or phone number into
        // the Logs tab / shared log text, and the raw secret never
        // sits in the dedupe map either. See LogRedactor.
        val tag = LogRedactor.redact(tag)
        val message = LogRedactor.redact(message)
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val key = "$tag\u0000$message"
            val seen = recent[key]
            if (seen != null && now - seen.lastAtMs <= DEDUPE_WINDOW_MS) {
                seen.lastAtMs = now
                seen.count++
                val updated = seen.base + " (×${seen.count})"
                val idx = buffer.lastIndexOf(seen.rendered)
                if (idx >= 0) {
                    buffer[idx] = updated
                    seen.rendered = updated
                    schedulePublishLocked()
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
            buffer.add(line)
            while (buffer.size > MAX_LINES) buffer.removeAt(0)
            schedulePublishLocked()
        }
    }

    /** Holds [lock]. Immediate if the interval elapsed, else one
     *  trailing publish (further calls in the window are free). */
    private fun schedulePublishLocked() {
        val now = System.currentTimeMillis()
        if (now - lastPublishAtMs >= PUBLISH_INTERVAL_MS) {
            lastPublishAtMs = now
            _lines.value = ArrayList(buffer)
            return
        }
        if (!publishScheduled.compareAndSet(false, true)) return
        val gen = generation
        publishScope.launch {
            delay(PUBLISH_INTERVAL_MS)
            synchronized(lock) {
                publishScheduled.set(false)
                if (gen == generation) {
                    lastPublishAtMs = System.currentTimeMillis()
                    _lines.value = ArrayList(buffer)
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            generation++
            recent.clear()
            buffer.clear()
            lastPublishAtMs = System.currentTimeMillis()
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

/**
 * Live counters shared between proxy core, relay client and UI.
 *
 * Counters are exact atomics; only the [stats] snapshot publish is
 * coalesced to ~4/s. onBytes fires per pipe chunk and onBytes/
 * setScripts per relay envelope (every Telegram packet), and each
 * publish woke every collector — root running-map, Script scripts-
 * map, ViewModel — on the main thread, so tab switches competed
 * with traffic. The VPN tab already samples at 250ms and speed at
 * 1s, so 250ms coalescing is invisible; running/vpn/error changes
 * publish immediately, and a trailing publish lands the final
 * counters after traffic stops.
 */
object StatsStore {
    private const val PUBLISH_INTERVAL_MS = 250L
    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    private val requests = AtomicLong()
    private val errors = AtomicLong()
    private val bytesUp = AtomicLong()
    private val bytesDown = AtomicLong()
    private val cacheHits = AtomicLong()
    private val cacheMisses = AtomicLong()

    @Volatile private var latestScripts: List<ScriptStatus>? = null
    @Volatile private var latestError: String? = null
    @Volatile private var lastPublishAtMs = 0L
    private val publishScheduled = AtomicBoolean(false)
    private val publishScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun setRunning(running: Boolean, vpnActive: Boolean = _stats.value.vpnActive) {
        _stats.update {
            it.copy(
                running = running,
                vpnActive = if (running) vpnActive else false,
                startedAtMs = if (running) System.currentTimeMillis() else it.startedAtMs,
            )
        }
        publishNow()
    }

    fun setVpnActive(active: Boolean) {
        _stats.update { it.copy(vpnActive = active) }
        publishNow()
    }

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
        // Redacted once here too: latestError is UI-visible state,
        // not just a log line (LogStore re-redacts, which is a no-op).
        val safe = LogRedactor.redact(message)
        LogStore.log("error", safe)
        latestError = safe
        publishNow()
    }

    fun onCacheHit() { cacheHits.incrementAndGet(); publish() }
    fun onCacheMiss() { cacheMisses.incrementAndGet(); publish() }

    fun setScripts(scripts: List<ScriptStatus>) {
        if (scripts == latestScripts) return
        latestScripts = scripts
        publish()
    }

    private fun publish() {
        val now = System.currentTimeMillis()
        if (now - lastPublishAtMs >= PUBLISH_INTERVAL_MS) {
            publishNow()
            return
        }
        if (!publishScheduled.compareAndSet(false, true)) return
        publishScope.launch {
            delay(PUBLISH_INTERVAL_MS)
            publishScheduled.set(false)
            publishNow()
        }
    }

    private fun publishNow() {
        lastPublishAtMs = System.currentTimeMillis()
        _stats.update {
            it.copy(
                requests = requests.get(), errors = errors.get(),
                bytesUp = bytesUp.get(), bytesDown = bytesDown.get(),
                cacheHits = cacheHits.get(), cacheMisses = cacheMisses.get(),
                scripts = latestScripts ?: it.scripts,
                lastError = latestError ?: it.lastError,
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
    // Display-only coalescing (see StatsStore): onDelta fires per
    // pipe chunk; updating [totals] each time woke collectors per
    // chunk. Persistence pending above stays exact and separate.
    private val displayUp = AtomicLong()
    private val displayDown = AtomicLong()
    private val displayScheduled = AtomicBoolean(false)
    @Volatile private var displayGeneration = 0L
    @Volatile private var lastDisplayAtMs = 0L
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
        displayUp.addAndGet(safeUp)
        displayDown.addAndGet(safeDown)
        val now = System.currentTimeMillis()
        if (now - lastDisplayAtMs >= 250L) {
            flushDisplay()
        } else if (displayScheduled.compareAndSet(false, true)) {
            val gen = displayGeneration
            scope.launch {
                delay(250L)
                displayScheduled.set(false)
                if (gen == displayGeneration) flushDisplay()
            }
        }
    }

    private fun flushDisplay() {
        lastDisplayAtMs = System.currentTimeMillis()
        val up = displayUp.getAndSet(0)
        val down = displayDown.getAndSet(0)
        if (up == 0L && down == 0L) return
        _totals.update { it.copy(up = it.up + up, down = it.down + down) }
    }

    /** Reset lifetime totals to zero, persisted. Pending deltas are
     *  dropped so the next flush cannot resurrect them. */
    fun reset() {
        pendingUp.set(0)
        pendingDown.set(0)
        displayUp.set(0)
        displayDown.set(0)
        displayGeneration++
        lastDisplayAtMs = System.currentTimeMillis()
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
