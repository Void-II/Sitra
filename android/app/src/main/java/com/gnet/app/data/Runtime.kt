package com.gnet.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
        publish()
    }

    fun onBytes(up: Long = 0, down: Long = 0) {
        bytesUp.addAndGet(up); bytesDown.addAndGet(down); publish()
    }

    fun onError(message: String) {
        errors.incrementAndGet()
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
