package com.gnet.app.core

import com.gnet.app.data.GNetSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Sends ONE tunnel envelope item (`{"t":{...}}`) to Apps Script inside the
 * normal `{k, q:[item]}` envelope and returns that item's result object
 * (`{"ok":true}`, `{"data":...,"closed":...}`, or `{"e":"..."}`).
 *
 * Contract for whoever wires this (coordinator, in RelayClient):
 *  - Must be safe to call concurrently from several threads: a connection's
 *    long-poll `read` (wait=15 s) runs in parallel with its `write`s, and
 *    many connections share one [TunnelClient]. Never hold a lock across
 *    the actual POST, or writes stall behind every read poll.
 *  - Must NOT batch, cache, coalesce, or fan out tunnel items the way
 *    [RelayClient.fetch] does for HTTP relay items, and must NOT retry an
 *    item after an ambiguous failure (request possibly delivered, response
 *    lost): retrying a `write` duplicates bytes in the stream, retrying a
 *    `read` can silently drop bytes the DO already drained. Retrying on a
 *    different script is only safe when the failure provably happened
 *    before any request bytes were sent (connect/TLS failure).
 *  - Throw on transport failure; return the result object (including an
 *    `{"e":...}` result) otherwise. [TunnelClient] interprets `e` itself.
 *  - Count quota/stats here if desired: every call is exactly 1 Apps
 *    Script item (see quota note on [TunnelClient]).
 */
typealias TunnelSender = suspend (item: JSONObject) -> JSONObject

/**
 * Full-tunnel TCP client over the Apps Script -> Worker Durable Object
 * relay (v0.6.0 P10, experimental; gated by `settings.tunnelEnabled` at the
 * call site, not here).
 *
 * Protocol (one envelope item per op, item rides `{k, q:[item]}`):
 * ```
 * {t:{op:"open",  sid, host, port}}        -> {ok:true} | {e}
 * {t:{op:"write", sid, data:b64}}          -> {ok:true} | {e}
 * {t:{op:"read",  sid, wait:ms}}           -> {data:b64, closed:bool} | {e}
 * {t:{op:"close", sid}}                    -> {ok:true} | {e}
 * ```
 * `sid` is a random UUID per connection. Write chunks are capped at
 * [MAX_WRITE_CHUNK_BYTES] raw bytes so the base64 payload stays within
 * 256 KB.
 *
 * QUOTA: every op — each `open`, each coalesced `write` chunk, each
 * long-poll `read`, each `close` — is one Apps Script item against the
 * daily quota (`settings.quotaPerDay` per account). An idle open tunnel
 * costs ~4 read items/minute (15 s long-poll); a busy one costs roughly
 * one item per 32 KB written plus one per read chunk returned. This is
 * far more quota-hungry than the HTTP relay; keep `tunnelEnabled` opt-in
 * and prefer it only where MITM/raw-pipe cannot work.
 *
 * Primary construction takes a [TunnelSender] lambda so the coordinator
 * can route items through [RelayClient] (script round-robin/blacklist,
 * SNI rotation, stats). RelayClient.postToAppsScript is private, so the
 * coordinator needs to add a small public method there, e.g.:
 * ```
 * // in RelayClient: one raw envelope item, no batch/cache/retry-after-send
 * suspend fun sendEnvelopeItem(item: JSONObject): JSONObject { ... }
 * // in ProxyCore:
 * val tunnel = TunnelClient(send = { item -> relay.sendEnvelopeItem(item) },
 *                           logger = { LogStore.log("tunnel", it) })
 * ```
 * The fallback constructors/factory below ([TunnelClient] secondary
 * constructor and [fromSettings]) carry their own miniature Apps Script
 * POST (pinned Google IP + SNI rotation via [TlsUtil.connectPinned],
 * googleusercontent redirect follow) for use before that wiring exists.
 * The fallback has no script blacklist and no stats/quota accounting;
 * prefer the sender-lambda path in production.
 *
 * Threading: [open] blocks the calling thread (ProxyCore worker threads);
 * [openAsync] is the suspending form. Never call [open] from the main
 * thread or from a coroutine dispatcher the [send] lambda depends on.
 * Pure JVM: no Android APIs (java.util.Base64 needs API 26 = minSdk).
 */
class TunnelClient(
    private val send: TunnelSender,
    private val logger: (String) -> Unit = {},
) {
    /**
     * Fallback: own miniature Apps Script POST using a settings SNAPSHOT.
     * Later settings changes (script ids, SNI, googleIp) are NOT picked
     * up; use [fromSettings] with a provider for live settings.
     */
    constructor(settings: GNetSettings, logger: (String) -> Unit = {}) :
        this(AppsScriptTunnelSender { settings }::send, logger)

    /** Blocking open for ProxyCore threads. Throws [IOException] on failure. */
    fun open(host: String, port: Int): TunnelConnection =
        runBlocking { openAsync(host, port) }

    /** Suspending open; the returned connection's I/O is thread-based. */
    suspend fun openAsync(host: String, port: Int): TunnelConnection {
        require(host.isNotBlank()) { "tunnel host is blank" }
        require(port in 1..65535) { "tunnel port out of range: $port" }
        val sid = UUID.randomUUID().toString()
        val item = item(JSONObject().apply {
            put("op", "open"); put("sid", sid); put("host", host); put("port", port)
        })
        val result = try {
            send(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("tunnel open $host:$port failed: ${e.message}", e)
        }
        resultError(result)?.let {
            throw IOException("tunnel open $host:$port failed: $it")
        }
        logger("open $host:$port sid=${sid.take(8)}")
        return TunnelConnection(sid, host, port, ::sendBlocking, logger).also { it.start() }
    }

    /** Bridge for the connection's reader/flusher threads. */
    private fun sendBlocking(item: JSONObject): JSONObject = try {
        runBlocking { send(item) }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("tunnel send interrupted", e)
    } catch (e: CancellationException) {
        throw IOException("tunnel send cancelled", e)
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("tunnel send failed: ${e.message}", e)
    }

    companion object {
        /** Raw bytes per write op; base64 of this is exactly 256 KB. */
        const val MAX_WRITE_CHUNK_BYTES = 192 * 1024
        /** Coalesce writes until this many bytes are buffered... */
        const val COALESCE_BYTES = 32 * 1024
        /** ...or this long after the first buffered byte. */
        const val COALESCE_MS = 50L
        /** Long-poll wait sent with each read op. */
        const val READ_WAIT_MS = 15_000

        /**
         * Fallback client with its own miniature Apps Script POST, reading
         * live settings from [settingsProvider] on every op (so script/SNI
         * changes apply). No blacklist/stats; see class KDoc.
         */
        fun fromSettings(
            settingsProvider: () -> GNetSettings,
            logger: (String) -> Unit = {},
        ): TunnelClient =
            TunnelClient(AppsScriptTunnelSender(settingsProvider)::send, logger)

        internal fun item(t: JSONObject): JSONObject = JSONObject().put("t", t)

        /** `e` string of a result, or a synthetic one for ok:false. */
        internal fun resultError(result: JSONObject): String? {
            result.optString("e").takeIf { it.isNotBlank() }?.let { return it }
            if (result.has("ok") && !result.optBoolean("ok", true)) {
                return "not ok (no error message)"
            }
            return null
        }
    }
}

/**
 * One tunneled TCP connection, shaped like a socket for ProxyCore's
 * pipeBothWays: use [inputStream]/[outputStream]/[close]/[isClosed]
 * directly, or [asSocket] to pass where a [Socket] is expected.
 *
 * Internals: a daemon reader thread long-polls `read` (wait=
 * [TunnelClient.READ_WAIT_MS]) into a bounded chunk queue (backpressure:
 * when the queue is full the reader stops polling and the DO buffers); a
 * daemon flusher thread coalesces writes (flush at
 * [TunnelClient.COALESCE_BYTES] or [TunnelClient.COALESCE_MS]) and sends
 * them strictly in order, one op at a time. All public methods are
 * thread-safe; concurrent writers are serialized (byte order = lock
 * acquisition order), concurrent readers share the one stream.
 *
 * Semantics worth knowing:
 *  - [OutputStream.flush] does NOT force an immediate write op (that
 *    would defeat coalescing under ProxyCore.pump, which flushes every
 *    16 KB); buffered bytes go out within [TunnelClient.COALESCE_MS].
 *    Use [flushNow]/[flushAndWait] to force. Write errors therefore
 *    surface asynchronously: on the next write/flush, via [errorOrNull],
 *    and as EOF on the input side.
 *  - [close] is idempotent and non-blocking: it rejects new writes,
 *    drains already-buffered bytes, then sends the `close` op
 *    best-effort from the flusher thread. Already-queued inbound bytes
 *    remain readable, then EOF. [closeAndWait] waits for the close op.
 *  - The protocol has no half-close: [shutdownOutput] only flushes, the
 *    peer sees no EOF until [close]. [shutdownInput] stops polling and
 *    EOFs the input after queued bytes; writes may continue.
 *  - A read op error or `closed:true` ends the input with EOF after any
 *    queued bytes. Read ops are never retried (see [TunnelSender]).
 */
class TunnelConnection internal constructor(
    val sid: String,
    val host: String,
    val port: Int,
    private val sendBlocking: (JSONObject) -> JSONObject,
    private val logger: (String) -> Unit,
) {
    // ── shared state ─────────────────────────────────────────────────────
    @Volatile private var localClosed = false
    @Volatile private var remoteClosed = false
    @Volatile private var inputShutdown = false
    @Volatile private var failure: IOException? = null
    @Volatile private var readTimeoutMs = 0
    private val closeOpClaimed = AtomicBoolean(false)
    @Volatile private var closeOpDone = false

    /** True once [close] has been initiated locally (socket semantics). */
    val isClosed: Boolean get() = localClosed

    /** True once the peer/DO reported `closed:true` on a read. */
    val isRemoteClosed: Boolean get() = remoteClosed

    /** First fatal error (read/write op failure), if any. */
    fun errorOrNull(): IOException? = failure

    // ── inbound ──────────────────────────────────────────────────────────
    // Bounded: reader blocks on put() when full = backpressure to the DO.
    // Worst-case buffered inbound ≈ READ_QUEUE_CHUNKS × chunk size.
    private val readQueue = ArrayBlockingQueue<ByteArray>(READ_QUEUE_CHUNKS)
    private val eofQueued = AtomicBoolean(false)

    val inputStream: InputStream = TunnelInputStream()

    // ── outbound ─────────────────────────────────────────────────────────
    private val writeLock = ReentrantLock()
    private val writeState = writeLock.newCondition() // data / drain / close
    private val writeSpace = writeLock.newCondition() // pending shrank
    private val pending = ByteArrayOutputStream()
    private var firstByteAtMs = 0L
    private var drainRequested = false
    private var writeInFlight = false

    val outputStream: OutputStream = TunnelOutputStream()

    private lateinit var readerThread: Thread
    private lateinit var flusherThread: Thread

    internal fun start() {
        val tag = sid.take(8)
        readerThread = Thread({ readLoop() }, "gnet-tunnel-read-$tag")
            .apply { isDaemon = true; start() }
        flusherThread = Thread({ flushLoop() }, "gnet-tunnel-write-$tag")
            .apply { isDaemon = true; start() }
    }

    // ── public control ───────────────────────────────────────────────────

    /** Force buffered writes out now (async; errors via [errorOrNull]). */
    fun flushNow() {
        writeLock.withLock {
            drainRequested = true
            writeState.signalAll()
        }
    }

    /**
     * Force buffered writes out and wait until they are acked (or
     * [timeoutMs] elapses; 0 = wait forever). Throws the write error if
     * the connection failed. Returns false on timeout.
     */
    fun flushAndWait(timeoutMs: Long = 10_000): Boolean {
        val deadline = if (timeoutMs > 0) System.nanoTime() + timeoutMs * 1_000_000 else 0L
        writeLock.withLock {
            drainRequested = true
            writeState.signalAll()
            while (pending.size() > 0 || writeInFlight) {
                failure?.let { throw it }
                if (timeoutMs > 0) {
                    val leftMs = (deadline - System.nanoTime()) / 1_000_000
                    if (leftMs <= 0) return false
                    writeState.await(leftMs, TimeUnit.MILLISECONDS)
                } else {
                    writeState.await()
                }
            }
            failure?.let { throw it }
            return true
        }
    }

    /** Read timeout for [inputStream] reads waiting on a new chunk; 0 = ∞. */
    fun setReadTimeout(timeoutMs: Int) {
        require(timeoutMs >= 0) { "read timeout < 0" }
        readTimeoutMs = timeoutMs
    }

    fun getReadTimeout(): Int = readTimeoutMs

    /**
     * No protocol half-close exists: this only flushes pending writes
     * (waiting up to 10 s for the ack). The peer sees EOF only on [close].
     */
    fun shutdownOutput() {
        runCatching { flushAndWait() }
    }

    /** Stop polling reads; input EOFs after already-queued bytes. */
    fun shutdownInput() {
        inputShutdown = true
        if (::readerThread.isInitialized) readerThread.interrupt()
        queueEof()
    }

    /**
     * Idempotent, non-blocking close: reject new writes, drain buffered
     * bytes, then send `close` best-effort. Queued inbound stays readable
     * until EOF. A read long-poll may still be outstanding when the close
     * op reaches the DO; the backend must tolerate close-during-read
     * (ideally waking that read with closed:true).
     */
    fun close() {
        val first = writeLock.withLock {
            if (localClosed) false else {
                localClosed = true
                drainRequested = true
                writeState.signalAll()
                writeSpace.signalAll()
                true
            }
        }
        if (!first) return
        logger("close $host:$port sid=${sid.take(8)}")
        queueEof()
        if (::readerThread.isInitialized) readerThread.interrupt()
        // Flusher normally sends the close op after draining; if it died
        // first (write failure) it never will. A joiner thread covers both
        // without racing the flusher's exit; sendCloseOpOnce claims once.
        Thread({
            if (::flusherThread.isInitialized) {
                runCatching { flusherThread.join() }
            }
            sendCloseOpOnce()
        }, "gnet-tunnel-close-${sid.take(8)}")
            .apply { isDaemon = true; start() }
    }

    /**
     * [close] plus wait (bounded) for the close op to be sent/acked.
     * Do not call from a thread the connection itself needs to drain
     * (it is meant for ProxyCore/test threads).
     */
    fun closeAndWait(timeoutMs: Long = 10_000): Boolean {
        close()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        writeLock.withLock {
            while (!closeOpDone) {
                val leftMs = (deadline - System.nanoTime()) / 1_000_000
                if (leftMs <= 0) return false
                writeState.await(leftMs, TimeUnit.MILLISECONDS)
            }
            return true
        }
    }

    /**
     * [Socket] facade so ProxyCore.pipeBothWays(client, conn.asSocket())
     * works unchanged. The socket is not a real TCP socket: no local
     * address, [Socket.getInetAddress] is null (host is never resolved
     * locally), tcpNoDelay/keepAlive are no-ops, soTimeout maps to
     * [setReadTimeout]. Each call returns a new facade over this
     * connection; closing any of them closes the connection.
     */
    fun asSocket(): Socket = TunnelSocket(this)

    // ── reader thread ────────────────────────────────────────────────────

    private fun readLoop() {
        try {
            while (!localClosed && !inputShutdown) {
                val startedMs = System.currentTimeMillis()
                val result = sendBlocking(TunnelClient.item(JSONObject().apply {
                    put("op", "read"); put("sid", sid)
                    put("wait", TunnelClient.READ_WAIT_MS)
                }))
                TunnelClient.resultError(result)?.let {
                    throw IOException("tunnel read $host:$port failed: $it")
                }
                val data = result.optString("data")
                if (data.isNotBlank()) {
                    // MIME decoder: tolerates wrapped/whitespace b64.
                    val bytes = Base64.getMimeDecoder().decode(data)
                    if (bytes.isNotEmpty()) readQueue.put(bytes)
                }
                if (result.optBoolean("closed", false)) {
                    remoteClosed = true
                    logger("remote closed $host:$port sid=${sid.take(8)}")
                    break
                }
                if (data.isBlank()) {
                    // Empty poll: the DO should have waited READ_WAIT_MS.
                    // If it answered instantly anyway, floor the poll rate
                    // so a misbehaving backend can't burn quota in a spin.
                    val elapsed = System.currentTimeMillis() - startedMs
                    if (elapsed < MIN_EMPTY_POLL_MS) {
                        Thread.sleep(MIN_EMPTY_POLL_MS - elapsed)
                    }
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            // Local close / shutdownInput: normal exit, EOF queued by caller.
        } catch (e: Exception) {
            if (!localClosed && !inputShutdown) {
                fail(e as? IOException ?: IOException("tunnel read failed: ${e.message}", e))
            }
        } finally {
            queueEof()
        }
    }

    private fun queueEof() {
        if (eofQueued.compareAndSet(false, true)) {
            // Sentinel: empty chunk. Never blocks meaningfully: if the
            // queue is full of unread data, drop the sentinel offer loop
            // onto a helper so close() stays non-blocking; the consumer
            // draining the queue makes room. EOF must land AFTER data.
            if (!readQueue.offer(EOF)) {
                Thread({
                    runCatching { readQueue.put(EOF) }
                }, "gnet-tunnel-eof-${sid.take(8)}")
                    .apply { isDaemon = true; start() }
            }
        }
    }

    // ── flusher thread ───────────────────────────────────────────────────

    private fun flushLoop() {
        try {
            while (true) {
                val chunk: ByteArray
                writeLock.withLock {
                    while (true) {
                        if (pending.size() == 0) {
                            drainRequested = false
                            writeState.signalAll() // wake flushAndWait
                            if (localClosed) return // finally: close op
                            writeState.await()
                            continue
                        }
                        val coalesceLeftMs = if (
                            !localClosed && !drainRequested &&
                            pending.size() < TunnelClient.COALESCE_BYTES
                        ) {
                            firstByteAtMs + TunnelClient.COALESCE_MS -
                                System.currentTimeMillis()
                        } else 0L
                        if (coalesceLeftMs > 0) {
                            writeState.await(coalesceLeftMs, TimeUnit.MILLISECONDS)
                            continue
                        }
                        break
                    }
                    val all = pending.toByteArray()
                    val n = minOf(all.size, TunnelClient.MAX_WRITE_CHUNK_BYTES)
                    chunk = all.copyOf(n)
                    pending.reset()
                    if (n < all.size) {
                        pending.write(all, n, all.size - n)
                        firstByteAtMs = System.currentTimeMillis()
                    }
                    writeInFlight = true
                    writeSpace.signalAll()
                }
                try {
                    val result = sendBlocking(TunnelClient.item(JSONObject().apply {
                        put("op", "write"); put("sid", sid)
                        put("data", Base64.getEncoder().encodeToString(chunk))
                    }))
                    TunnelClient.resultError(result)?.let {
                        throw IOException("tunnel write $host:$port failed: $it")
                    }
                } finally {
                    writeLock.withLock {
                        writeInFlight = false
                        writeState.signalAll()
                        writeSpace.signalAll()
                    }
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            fail(e as? IOException ?: IOException("tunnel write failed: ${e.message}", e))
        } finally {
            writeLock.withLock {
                writeInFlight = false
                writeState.signalAll()
                writeSpace.signalAll()
            }
            if (localClosed) sendCloseOpOnce()
        }
    }

    private fun sendCloseOpOnce() {
        if (!closeOpClaimed.compareAndSet(false, true)) return
        try {
            sendBlocking(TunnelClient.item(JSONObject().apply {
                put("op", "close"); put("sid", sid)
            }))
        } catch (e: Exception) {
            // Best-effort: DO idle timeout reaps the session.
            logger("close op $host:$port sid=${sid.take(8)} failed: ${e.message}")
        } finally {
            writeLock.withLock {
                closeOpDone = true
                writeState.signalAll()
            }
        }
    }

    private fun fail(e: IOException) {
        if (failure == null) {
            failure = e
            logger("failed $host:$port sid=${sid.take(8)}: ${e.message}")
        }
        queueEof()
        writeLock.withLock {
            writeState.signalAll()
            writeSpace.signalAll()
        }
    }

    // ── stream adapters ──────────────────────────────────────────────────

    private inner class TunnelInputStream : InputStream() {
        private var current: ByteArray? = null
        private var pos = 0
        private var eof = false

        /** Ensure [current] has unread bytes; false at EOF. */
        private fun ensureChunk(): Boolean {
            while (current == null || pos >= current!!.size) {
                if (eof) return false
                val timeout = readTimeoutMs
                val chunk = if (timeout > 0) {
                    readQueue.poll(timeout.toLong(), TimeUnit.MILLISECONDS)
                        ?: throw SocketTimeoutException(
                            "tunnel read $host:$port timed out after ${timeout}ms",
                        )
                } else {
                    readQueue.take()
                }
                if (chunk.isEmpty()) { // EOF sentinel
                    eof = true
                    current = null
                    return false
                }
                current = chunk
                pos = 0
            }
            return true
        }

        override fun read(): Int {
            if (!ensureChunk()) return -1
            return current!![pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            require(off >= 0 && len >= 0 && off + len <= b.size) {
                "read bounds off=$off len=$len size=${b.size}"
            }
            if (len == 0) return 0
            if (!ensureChunk()) return -1
            val n = minOf(len, current!!.size - pos)
            System.arraycopy(current!!, pos, b, off, n)
            pos += n
            return n
        }

        override fun available(): Int {
            var n = current?.let { it.size - pos } ?: 0
            for (chunk in readQueue) n += chunk.size
            return n
        }

        override fun skip(n: Long): Long {
            var left = n
            while (left > 0 && ensureChunk()) {
                val take = minOf(left, (current!!.size - pos).toLong())
                pos += take.toInt()
                left -= take
            }
            return n - left
        }

        /** Socket-like: closing the input closes the whole connection. */
        override fun close() = this@TunnelConnection.close()
    }

    private inner class TunnelOutputStream : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            require(off >= 0 && len >= 0 && off + len <= b.size) {
                "write bounds off=$off len=$len size=${b.size}"
            }
            var offset = off
            var left = len
            while (left > 0) {
                writeLock.withLock {
                    // Backpressure: block while too much is unacked.
                    while (pending.size() >= MAX_PENDING_BYTES &&
                        !localClosed && failure == null
                    ) {
                        writeSpace.await()
                    }
                    failure?.let { throw it }
                    if (localClosed) {
                        throw IOException("tunnel $host:$port is closed")
                    }
                    if (pending.size() == 0) {
                        firstByteAtMs = System.currentTimeMillis()
                    }
                    val n = minOf(left, MAX_PENDING_BYTES - pending.size())
                        .coerceAtLeast(1)
                    pending.write(b, offset, n)
                    offset += n
                    left -= n
                    if (pending.size() >= TunnelClient.COALESCE_BYTES ||
                        pending.size() == n // first bytes: wake coalesce timer
                    ) {
                        writeState.signalAll()
                    }
                }
            }
        }

        /**
         * Deliberately does not force a write op; see [TunnelConnection]
         * KDoc. Buffered bytes flush within [TunnelClient.COALESCE_MS].
         * Surfaces an already-known write failure.
         */
        override fun flush() {
            failure?.let { throw it }
        }

        /** Socket-like: closing the output closes the whole connection. */
        override fun close() = this@TunnelConnection.close()
    }

    private companion object {
        val EOF = ByteArray(0)
        const val READ_QUEUE_CHUNKS = 32
        const val MAX_PENDING_BYTES = 1024 * 1024
        const val MIN_EMPTY_POLL_MS = 250L
    }
}

/** [Socket] facade over a [TunnelConnection]; see [TunnelConnection.asSocket]. */
private class TunnelSocket(private val conn: TunnelConnection) : Socket() {
    override fun getInputStream(): InputStream = conn.inputStream
    override fun getOutputStream(): OutputStream = conn.outputStream
    override fun close() = conn.close()
    override fun shutdownInput() = conn.shutdownInput()
    override fun shutdownOutput() = conn.shutdownOutput()
    override fun isClosed(): Boolean = conn.isClosed
    override fun isConnected(): Boolean = !conn.isClosed && conn.errorOrNull() == null
    override fun isBound(): Boolean = true
    override fun isInputShutdown(): Boolean = conn.isRemoteClosed
    override fun isOutputShutdown(): Boolean = conn.isClosed
    override fun getPort(): Int = conn.port
    override fun getLocalPort(): Int = 0
    override fun getInetAddress(): InetAddress? = null // never resolved locally
    override fun getLocalAddress(): InetAddress? = null
    override fun getRemoteSocketAddress(): SocketAddress =
        InetSocketAddress.createUnresolved(conn.host, conn.port)
    override fun getLocalSocketAddress(): SocketAddress =
        InetSocketAddress.createUnresolved("0.0.0.0", 0)
    override fun setSoTimeout(timeout: Int) = conn.setReadTimeout(timeout)
    override fun getSoTimeout(): Int = conn.getReadTimeout()
    override fun setTcpNoDelay(on: Boolean) { /* no TCP socket underneath */ }
    override fun getTcpNoDelay(): Boolean = true
}

/**
 * Miniature Apps Script POST for the fallback constructors: same wire as
 * [RelayClient] (TLS to pinned Google IP, SNI from pool/selectedSni,
 * Host: script.google.com, follow googleusercontent redirect) but no
 * batching/cache/blacklist/stats. Script choice is plain round-robin.
 * Retries on the next script ONLY when the failure happened before any
 * request bytes were sent; after that the op may have reached the DO and
 * a retry could duplicate/drop stream bytes (see [TunnelSender]).
 */
private class AppsScriptTunnelSender(
    private val settingsProvider: () -> GNetSettings,
) {
    private val scriptCursor = AtomicInteger(0)
    private val sniCursor = AtomicInteger(0)

    suspend fun send(item: JSONObject): JSONObject =
        withContext(Dispatchers.IO) { sendBlocking(item) }

    private fun sendBlocking(item: JSONObject): JSONObject {
        val settings = settingsProvider()
        val ids = settings.scriptIds.filter { it.isNotBlank() }
        if (ids.isEmpty()) throw IOException("No Apps Script deployment ID configured")
        if (settings.authKey.isBlank()) throw IOException("Auth key not configured")
        val envelope = JSONObject().apply {
            put("k", settings.authKey)
            put("q", JSONArray().put(item))
        }
        val payload = envelope.toString().toByteArray(Charsets.UTF_8)
        var lastError: IOException? = null
        repeat(minOf(ids.size, 3)) {
            val id = ids[Math.floorMod(scriptCursor.getAndIncrement(), ids.size)]
            try {
                val body = postToAppsScript(settings, id, payload)
                val json = JSONObject(String(body, Charsets.UTF_8))
                val arr = json.optJSONArray("q")
                // Batch form: result is q[0]. Tolerate a bare result too.
                // An {"e":...} result is returned, not thrown: TunnelClient
                // interprets it per-op.
                return arr?.optJSONObject(0) ?: json
            } catch (e: PreSendException) {
                lastError = e // provably unsent: safe to try next script
            }
        }
        throw lastError ?: IOException("tunnel send failed")
    }

    private fun nextSni(settings: GNetSettings): String {
        val pinned = settings.selectedSni.trim().lowercase()
        if (pinned.isNotBlank()) return pinned
        val pool = settings.sniPool.ifEmpty { listOf("www.google.com") }
        return pool[Math.floorMod(sniCursor.getAndIncrement(), pool.size)]
    }

    private fun postToAppsScript(
        settings: GNetSettings, scriptId: String, payload: ByteArray,
    ): ByteArray {
        val socket = try {
            TlsUtil.connectPinned(settings.googleIp, 443, nextSni(settings))
        } catch (e: Exception) {
            throw PreSendException("connect to Apps Script failed: ${e.message}", e)
        }
        socket.use {
            val out = it.outputStream
            val head = buildString {
                append("POST /macros/s/").append(scriptId).append("/exec HTTP/1.1\r\n")
                append("Host: script.google.com\r\n")
                append("Content-Type: application/json\r\n")
                append("Content-Length: ").append(payload.size).append("\r\n")
                append("Accept: application/json\r\n")
                append("Connection: close\r\n\r\n")
            }
            // From here on the op may reach the DO: failures are ambiguous
            // and must not be retried on another script.
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            out.flush()
            val resp = HttpUtil.readResponse(BufferedInputStream(it.inputStream), "POST")
                ?: throw IOException("no response from Apps Script")
            if (resp.status in 301..308) {
                val location = HttpUtil.headerOf(resp.headers, "location")
                    ?: throw IOException("redirect without Location")
                return followRedirect(settings, location)
            }
            if (resp.status !in 200..299) {
                throw IOException("Apps Script HTTP ${resp.status}")
            }
            return resp.body
        }
    }

    private fun followRedirect(settings: GNetSettings, location: String): ByteArray {
        val uri = URI(location)
        val host = uri.host ?: throw IOException("bad redirect host")
        val port = if (uri.port > 0) uri.port else 443
        val path = (uri.rawPath.ifBlank { "/" }) + (uri.rawQuery?.let { "?$it" } ?: "")
        TlsUtil.connectPinned(settings.googleIp, 443, nextSni(settings)).use { socket ->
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
                ?: throw IOException("no response from redirect target")
            if (resp.status !in 200..299) {
                throw IOException("redirect target HTTP ${resp.status}")
            }
            return resp.body
        }
    }

    /** Failure before any request byte was sent: safe to retry elsewhere. */
    private class PreSendException(message: String, cause: Throwable) :
        IOException(message, cause)
}
