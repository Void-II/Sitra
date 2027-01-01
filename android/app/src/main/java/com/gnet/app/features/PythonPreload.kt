package com.gnet.app.features

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.gnet.app.data.LogStore
import com.gnet.app.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional Python/Telethon preload (default ON, Settings toggle).
 *
 * Interpreter start + `gnet_telegram` import (Telethon and friends,
 * .py sources compiled in memory — pyc is off in the build) is the
 * slow part of first Telegram open. Doing it once, idle after
 * launch, moves that cost off the tap without touching startup:
 * scheduling waits out a settle delay, then a main-looper idle
 * slot, then runs on IO. No client is created and no network is
 * touched — TelegramManager still owns session/connect.
 *
 * [lock] is shared with TelegramManager.ensurePython so a preload
 * racing a real Telegram open can never double-start the
 * interpreter: whoever loses the race finds Python started and the
 * module already imported.
 */
object PythonPreload {

    /** Serializes Python.start + module import process-wide. */
    val lock = Any()

    private val scheduled = AtomicBoolean(false)
    private val done = AtomicBoolean(false)

    /** True once the interpreter+module are warm (or were already). */
    fun isWarm(): Boolean = done.get() || Python.isStarted()

    /**
     * Schedule the one idle preload for this process. Safe to call
     * repeatedly (app start, toggle turned on mid-session): only
     * the first call that finds the toggle on does anything.
     * [immediate] skips the settle delay for the toggle-on case,
     * where the user just asked for it.
     */
    fun schedule(context: Context, immediate: Boolean = false) {
        if (done.get() || Python.isStarted()) return
        if (!scheduled.compareAndSet(false, true)) return
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            // Hot/plain read only: deciding preload must not pay a
            // secrets decrypt at startup.
            val enabled = runCatching {
                SettingsStore(app).pythonPreloadEnabled()
            }.getOrDefault(true)
            if (!enabled) {
                // Allow a later toggle-on to schedule again.
                scheduled.set(false)
                return@launch
            }
            if (!immediate) delay(SETTLE_MS)
            // Wait for a main-thread idle slot so preload never
            // competes with first-frame/tab work, with a bounded
            // wait so a busy looper cannot starve it forever.
            val idle = AtomicBoolean(false)
            val handler = Handler(Looper.getMainLooper())
            handler.post {
                Looper.myQueue().addIdleHandler {
                    idle.set(true)
                    false // one-shot
                }
            }
            var waitedMs = 0L
            while (!idle.get() && waitedMs < IDLE_WAIT_MAX_MS) {
                delay(IDLE_POLL_MS)
                waitedMs += IDLE_POLL_MS
            }
            preloadNow(app)
        }
    }

    private fun preloadNow(context: Context) {
        if (done.get()) return
        val startedNs = System.nanoTime()
        val ok = runCatching {
            synchronized(lock) {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(context))
                }
                // Import only: module top level defines classes;
                // client/session start stays in TelegramManager.
                Python.getInstance().getModule("gnet_telegram")
            }
        }.onFailure {
            LogStore.log(
                "telegram", "Python preload failed: ${it.message}",
            )
        }.isSuccess
        if (ok) {
            done.set(true)
            val ms = (System.nanoTime() - startedNs) / 1_000_000
            LogStore.log("telegram", "Python preload ${ms}ms (idle)")
        } else {
            // Telegram open will retry via ensurePython; allow a
            // later schedule() to try again too.
            scheduled.set(false)
        }
    }

    private const val SETTLE_MS = 4_000L
    private const val IDLE_POLL_MS = 250L
    private const val IDLE_WAIT_MAX_MS = 10_000L
}
