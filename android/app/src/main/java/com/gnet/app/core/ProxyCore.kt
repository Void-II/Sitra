package com.gnet.app.core

import android.os.Build
import com.gnet.app.ca.CaManager
import com.gnet.app.data.FrontingGroup
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.Mode
import com.gnet.app.data.SCRIPT_DIRECT_ID
import com.gnet.app.data.StatsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import javax.net.ssl.SSLSocket

/**
 * Local proxy core: HTTP proxy (default 8085) + SOCKS5 (default 8086).
 *
 * HTTPS handling: the client TLS session is terminated locally with a
 * per-domain leaf cert from the per-user CA (MITM), the plaintext HTTP
 * request is then dispatched by mode:
 *  - APPS_SCRIPT: JSON envelope via [RelayClient] (outbound = `o` field)
 *  - DIRECT / fronting group: SNI-rewrite tunnel to the front IP
 * Raw TCP (non-HTTP/TLS, e.g. Telegram MTProto) goes to the upstream
 * SOCKS5 if configured, else direct.
 */
class ProxyCore(
    private val caManager: CaManager,
    @Volatile var settings: GNetSettings,
) {
    val relay = RelayClient(settings)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = false
    private var httpServer: ServerSocket? = null
    private var socksServer: ServerSocket? = null

    fun updateSettings(new: GNetSettings) {
        settings = new
        relay.settings = new
    }

    // Learned-bypass session state (log-once guards, CA-trust cache).
    // Passthrough log-once guard (per host, per session).
    private val passthroughLogged =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    // IP-literal pipe log-once guard (per host, per session).
    private val ipPipeLogged =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    // DoH-block log throttle: host -> last log time (<=1/min/host).
    private val dohLogAtMs =
        java.util.concurrent.ConcurrentHashMap<String, Long>()
    // Resolved front IPs for non-Google fronting groups:
    // frontSni -> (resolvedAtMs, ip), 10-minute TTL.
    private val frontIpCache =
        java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

    private fun logDohBlocked(host: String, where: String) {
        val now = System.currentTimeMillis()
        val last = dohLogAtMs[host.lowercase()] ?: 0L
        if (now - last < 60_000) return
        dohLogAtMs[host.lowercase()] = now
        LogStore.log(
            "doh",
            "blocked DoH $host ($where); DNS falls back to TUN resolver",
        )
    }
    @Synchronized
    fun start() {
        if (running) return
        val bind = if (settings.listenAll) "0.0.0.0" else "127.0.0.1"
        httpServer = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName(bind), settings.httpPort))
        }
        socksServer = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName(bind), settings.socksPort))
        }
        running = true
        LogStore.log(
            "proxy",
            "HTTP $bind:${settings.httpPort}  SOCKS5 $bind:${settings.socksPort}" +
                if (settings.listenAll) " (hotspot sharing ON)" else "",
        )
        acceptLoop(httpServer!!, "http") { handleHttpProxy(it) }
        acceptLoop(socksServer!!, "socks") { handleSocks(it) }
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { httpServer?.close() }
        runCatching { socksServer?.close() }
        httpServer = null; socksServer = null
        LogStore.log("proxy", "stopped")
    }

    val isRunning: Boolean get() = running

    private fun acceptLoop(server: ServerSocket, name: String, handler: (Socket) -> Unit) {
        scope.launch {
            while (running) {
                val client = try {
                    server.accept()
                } catch (e: Exception) {
                    if (running) LogStore.log(name, "accept failed: ${e.message}")
                    break
                }
                launch {
                    runCatching { handler(client) }
                        .onFailure { LogStore.log(name, "conn error: ${it.message}") }
                    runCatching { client.close() }
                }
            }
        }
    }

    // ── HTTP proxy ───────────────────────────────────────────────────────

    private fun handleHttpProxy(client: Socket) {
        client.tcpNoDelay = true
        val input = BufferedInputStream(client.inputStream)
        val out = client.outputStream
        val request = HttpUtil.readRequest(input) ?: return

        if (request.method == "CONNECT") {
            val hostPort = request.target
            val host = hostPort.substringBefore(':')
            val port = hostPort.substringAfter(':', "443").toIntOrNull() ?: 443
            // Dispatch order: passthrough first (raw-piped inside
            // handleTlsStream), then DoH block — refused before the
            // 200 so the client falls back to system DNS immediately.
            if (!settings.isPassthrough(host) &&
                settings.blockDoh && isDohHost(host)
            ) {
                logDohBlocked(host, "CONNECT")
                HttpUtil.writeSimple(out, 403, "G-net: DoH blocked")
                return
            }
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()
            handleTlsStream(client, input, host, port)
            return
        }

        // Plain HTTP, absolute-form target.
        val uri = runCatching { URI(request.target) }.getOrNull()
        if (uri == null || uri.host == null) {
            HttpUtil.writeSimple(out, 400, "G-net: expected absolute-form URL or CONNECT")
            return
        }
        if (!settings.isPassthrough(uri.host) &&
            settings.blockDoh && isDohHost(uri.host)
        ) {
            logDohBlocked(uri.host, "plain HTTP")
            HttpUtil.writeSimple(out, 403, "G-net: DoH blocked")
            return
        }
        val response = dispatchHttp(
            method = request.method,
            url = request.target,
            host = uri.host,
            headers = HttpUtil.scrub(request.headers),
            body = request.body,
        )
        HttpUtil.writeResponse(out, response, keepAlive = false, requestMethod = request.method)
    }

    // ── SOCKS5 ───────────────────────────────────────────────────────────

    private fun handleSocks(client: Socket) {
        client.tcpNoDelay = true
        val input = BufferedInputStream(client.inputStream)
        val out = client.outputStream

        val version = input.read()
        if (version != 5) return
        val nMethods = input.read()
        if (nMethods < 0) return
        repeat(nMethods) { input.read() }
        out.write(byteArrayOf(5, 0)); out.flush() // no-auth

        val header = ByteArray(4)
        if (!readFully(input, header)) return
        val cmd = header[1].toInt()
        val atyp = header[3].toInt()
        val host: String = when (atyp) {
            1 -> {
                val b = ByteArray(4); if (!readFully(input, b)) return
                InetAddress.getByAddress(b).hostAddress
            }
            3 -> {
                val len = input.read(); if (len < 0) return
                val b = ByteArray(len); if (!readFully(input, b)) return
                String(b, Charsets.UTF_8)
            }
            4 -> {
                val b = ByteArray(16); if (!readFully(input, b)) return
                InetAddress.getByAddress(b).hostAddress
            }
            else -> return
        }
        val portBytes = ByteArray(2)
        if (!readFully(input, portBytes)) return
        val port = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

        if (cmd != 1) { // only CONNECT (UDP ASSOCIATE: see README TODO)
            out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
            return
        }
        // Passthrough first, then DoH block — only matchable here when
        // the SOCKS target is a domain; IP targets (TUN) are matched
        // by SNI inside handleTlsStream instead.
        val passthrough = settings.isPassthrough(host)
        if (!passthrough && settings.blockDoh && isDohHost(host)) {
            logDohBlocked(host, "SOCKS")
            // Reply 2 = connection not allowed by ruleset.
            out.write(byteArrayOf(5, 2, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
            return
        }
        out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); out.flush()
        if (passthrough) {
            // Never sniff/MITM/relay: raw-pipe whatever protocol this
            // is (TLS, HTTP, other) to the resolved host:port.
            pipeRawTls(client, input, host, port, passthrough = true)
            return
        }

        // Sniff the first bytes: TLS ClientHello -> MITM path (SNI gives the
        // real domain even when SOCKS target was an IP, e.g. from TUN);
        // HTTP -> parse; anything else -> raw TCP.
        input.mark(8192)
        val first = input.read()
        input.reset()
        when {
            first == 0x16 -> {
                val sni = peekClientHelloSni(input)
                handleTlsStream(client, input, sni ?: host, port)
            }
            first in 'A'.code..'Z'.code -> handlePlainHttpStream(client, input, host, port)
            else -> handleRawTcp(client, input, host, port)
        }
    }

    private fun handlePlainHttpStream(
        client: Socket, input: BufferedInputStream, host: String, port: Int,
    ) {
        val out = client.outputStream
        while (true) {
            val request = HttpUtil.readRequest(input) ?: return
            val path = if (request.target.startsWith("http")) request.target
            else "http://$host${if (port == 80) "" else ":$port"}${request.target}"
            val response = dispatchHttp(
                request.method, path, host,
                HttpUtil.scrub(request.headers), request.body,
            )
            val keepAlive = request.header("connection")
                ?.equals("close", true) != true
            HttpUtil.writeResponse(out, response, keepAlive, requestMethod = request.method)
            if (!keepAlive) return
        }
    }

    // ── TLS / MITM ───────────────────────────────────────────────────────

    /**
     * Terminate client TLS with a leaf cert for [host], then serve HTTP
     * requests inside. If MITM fails (pinned app, no CA trust), fall back
     * to raw piping via upstream/direct so the app still works unproxied
     * at the HTTP layer.
     */
    private fun handleTlsStream(
        client: Socket, input: BufferedInputStream, host: String, port: Int,
    ) {
        // 1) Passthrough first: user-listed hosts are never MITM'd or
        // relayed — raw-pipe the client's own TLS to the resolved
        // host:port (upstream SOCKS still takes precedence).
        if (settings.isPassthrough(host)) {
            pipeRawTls(client, input, host, port, passthrough = true)
            return
        }
        // 2) DoH block: refuse fast so browsers/apps fall back to the
        // TUN/system resolver instead of resolving around the relay.
        // (Before googlePipe: dns.google is a Google host.)
        if (settings.blockDoh && isDohHost(host)) {
            logDohBlocked(host, "TLS")
            return // close: client falls back to system DNS
        }
        // 3) Non-HTTP TLS must never be MITM'd: Google push (mtalk, port
        // 5228) is a long-lived binary protocol — terminating it with a
        // leaf cert and parsing HTTP breaks it. Same for any TLS on a
        // non-443 port. Raw-pipe the client's own TLS instead.
        // Google-owned hosts also bypass MITM (googlePipe setting):
        // Android apps don't trust user CAs, so terminating Google
        // domains only produces CERTIFICATE_UNKNOWN alerts — and their
        // SNI passes DPI directly, so piping to the pinned Google IP
        // just works.
        // youtubeViaRelay: YouTube hosts skip googlePipe and take the
        // MITM path (restricted-mode / relayed playback); other
        // Google hosts keep piping.
        val youtubeRelayed = settings.youtubeViaRelay && isYoutubeHost(host)
        if (port != 443 || isGooglePushHost(host) ||
            (settings.googlePipe && isGoogleHost(host) && !youtubeRelayed)
        ) {
            pipeRawTls(client, input, host, port)
            return
        }
        // 4) IP-literal target with no SNI hostname (SOCKS/TUN gave an
        // IP and the ClientHello carried no server_name, or CONNECT to
        // an IP): a leaf cert for a bare IP is useless to apps and
        // MITM only produces DECODE_ERROR/alerts. Raw-pipe to the IP.
        if (isIpLiteral(host)) {
            if (ipPipeLogged.add(host.lowercase())) {
                LogStore.log(
                    "raw",
                    "TLS pipe (IP literal, no SNI) $host:$port",
                )
            }
            pipeRawTls(client, input, host, port)
            return
        }
        val ssl: SSLSocket = try {
            val factory = caManager.serverSocketFactoryFor(host)
            // Android's SSLSocketFactory has no (Socket, InputStream, Boolean)
            // overload; feed any bytes already buffered by [input] (e.g. the
            // start of the ClientHello read past CONNECT headers) through a
            // delegating socket whose input stream replays them first.
            val buffered = ByteArray(input.available())
            if (buffered.isNotEmpty()) {
                var off = 0
                while (off < buffered.size) {
                    val n = input.read(buffered, off, buffered.size - off)
                    if (n < 0) break
                    off += n
                }
            }
            val wrapped = if (buffered.isEmpty()) client
            else LeftoverSocket(client, buffered)
            (factory.createSocket(wrapped, host, port, true) as SSLSocket).apply {
                useClientMode = false
                // ALPN: Chrome offers h2 first. If Conscrypt negotiates
                // h2, HttpUtil would try to parse HTTP/2 frames as
                // HTTP/1.1 and every HTTPS page breaks (plain HTTP still
                // works — the exact symptom reported). Pin http/1.1.
                if (Build.VERSION.SDK_INT >= 29) {
                    // Android SSLSocket has no setApplicationProtocols;
                    // ALPN is set through SSLParameters (API 29+).
                    sslParameters = sslParameters.apply {
                        applicationProtocols = arrayOf("http/1.1")
                    }
                }
                enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2")
                    .filter { it in supportedProtocols }
                    .toTypedArray()
                startHandshake()
            }
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            if ("CERTIFICATE_UNKNOWN" in msg || "certificate_unknown" in msg) {
                LogStore.log(
                    "mitm",
                    "client rejected CA for $host (CA not trusted by " +
                        "this app/browser — check Settings CA status)",
                )
            } else {
                val short = msg.replace(Regex("\\s+"), " ").take(160)
                LogStore.log("mitm", "TLS terminate failed for $host: $short")
            }
            // Bytes may already be consumed by the failed handshake; a clean
            // fallback isn't possible on this connection. Close it — apps
            // that pin certs should bypass G-net or use upstream raw mode
            // via SOCKS with a non-TLS first byte. (Documented limitation.)
            StatsStore.onError("MITM failed for $host")
            return
        }

        val sslIn = BufferedInputStream(ssl.inputStream)
        val sslOut = ssl.outputStream
        while (true) {
            val request = try {
                HttpUtil.readRequest(sslIn)
            } catch (e: Exception) {
                return
            } ?: return

            if (request.header("upgrade")?.equals("websocket", true) == true) {
                // WebSockets can't ride the request/response relay.
                if (settings.mode == Mode.DIRECT || settings.frontingGroupFor(host) != null) {
                    pipeWebSocketUpgrade(ssl, request, host, port)
                } else {
                    HttpUtil.writeSimple(
                        sslOut, 501,
                        "G-net: WebSocket not supported in Apps Script relay mode",
                    )
                }
                return
            }

            val path = if (request.target.startsWith("http")) request.target
            else "https://$host${if (port == 443) "" else ":$port"}${request.target}"
            val response = dispatchHttp(
                request.method, path, host,
                HttpUtil.scrub(request.headers), request.body,
            )
            val keepAlive = request.header("connection")
                ?.equals("close", true) != true
            HttpUtil.writeResponse(sslOut, response, keepAlive, requestMethod = request.method)
            if (!keepAlive) return
        }
    }

    /** Google push hosts (FCM/GCM): mtalk.google.com and variants. */
    private fun isGooglePushHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "mtalk.google.com" || h.endsWith(".mtalk.google.com") ||
            h.endsWith("-mtalk.google.com") ||
            h == "talk.google.com" || h.endsWith(".talk.google.com")
    }

    /** Suffix match on a dot boundary against [suffixes]. */
    private fun hostMatchesAny(host: String, suffixes: List<String>): Boolean {
        val h = host.lowercase()
        return suffixes.any { h == it || h.endsWith(".$it") }
    }

    /** Google-owned host (suffix match on a dot boundary). */
    private fun isGoogleHost(host: String): Boolean =
        hostMatchesAny(host, GOOGLE_SUFFIXES)

    /** Known DNS-over-HTTPS endpoint host. */
    private fun isDohHost(host: String): Boolean =
        hostMatchesAny(host, DOH_SUFFIXES)

    /** YouTube host (for youtubeViaRelay). */
    private fun isYoutubeHost(host: String): Boolean =
        hostMatchesAny(host, YOUTUBE_SUFFIXES)

    /** IPv4 or IPv6 literal (no hostname / SNI). */
    private fun isIpLiteral(host: String): Boolean {
        val h = host.trim().removeSurrounding("[", "]")
        if (h.contains(':')) return true // IPv6 literal
        val parts = h.split('.')
        return parts.size == 4 &&
            parts.all { (it.toIntOrNull() ?: -1) in 0..255 }
    }

    /** RFC1918 / link-local IPv4 literal (e.g. TUN gateway 10.8.0.1). */
    private fun isPrivateIp(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val o = parts.map { it.toIntOrNull() ?: return false }
        if (o.any { it !in 0..255 }) return false
        return o[0] == 10 ||
            (o[0] == 172 && o[1] in 16..31) ||
            (o[0] == 192 && o[1] == 168) ||
            (o[0] == 169 && o[1] == 254)
    }

    /**
     * Raw-pipe a TLS stream we must not terminate (Google hosts, mtalk,
     * non-443). The ClientHello SNI is already the real host (a Google
     * domain DPI usually passes), so no SNI rewrite is possible or
     * needed: connect to the pinned Google IP for Google hosts (DNS may
     * be poisoned), else resolve the host; upstream SOCKS if set.
     *
     * Connect candidates are tried in order, 6s each when there is more
     * than one, first success wins:
     *  - push (mtalk): googleIp:5228, googleIp:443 (many networks block
     *    5228 but Google also serves push on 443), resolved host:5228.
     *    If all fail, push needs an upstream SOCKS5/VLESS tunnel
     *    (phase 2) — logged as such.
     *  - DoT (port 853) to a private IP (TUN gateway leak): redirect to
     *    googleIp:853, then 8.8.8.8:853.
     *  - Google hosts: googleIp:port, then resolved host:port.
     *  - other private-IP targets: fail fast instead of hanging.
     */
    // DoT (853) fast-fail cache: many ISPs block 853 outright; after
    // one full candidate failure, refuse instantly for 5 minutes so
    // Android Private DNS falls back to UDP DNS without ~12s stalls.
    @Volatile private var dotFailedAtMs = 0L
    @Volatile private var dotLogAtMs = 0L

    private fun pipeRawTls(
        client: Socket, input: BufferedInputStream, host: String, port: Int,
        passthrough: Boolean = false,
    ) {
        if (!passthrough && port == 853 && settings.upstreamSocks.isBlank()) {
            val sinceFail = System.currentTimeMillis() - dotFailedAtMs
            if (dotFailedAtMs != 0L && sinceFail < DOT_FAIL_CACHE_MS) {
                if (System.currentTimeMillis() - dotLogAtMs > 60_000) {
                    dotLogAtMs = System.currentTimeMillis()
                    LogStore.log(
                        "raw",
                        "DoT blocked on this network — failing fast, " +
                            "DNS falls back (retry in " +
                            "${(DOT_FAIL_CACHE_MS - sinceFail) / 1000}s)",
                    )
                }
                return // close client: Private DNS falls back fast
            }
        }
        // Private-IP targets are almost always TUN-gateway leaks; there
        // is nothing reachable there. Fail fast (DoT is redirected).
        // Passthrough is exempt: the user listed the host explicitly
        // (e.g. a LAN device), so pipe to it as asked.
        if (!passthrough && isPrivateIp(host) && port != 853) {
            LogStore.log(
                "raw",
                "TLS pipe $host:$port refused: private IP target " +
                    "(TUN gateway leak?)",
            )
            StatsStore.onError("TLS pipe $host:$port: private IP")
            return
        }
        val upstreamSpec = settings.upstreamSocks.trim()
        var via = ""
        val remote: Socket? = if (upstreamSpec.isNotEmpty()) {
            val (uh, up) = parseHostPort(upstreamSpec, 1080)
            via = "upstream $upstreamSpec"
            runCatching { socks5Connect(uh, up, host, port) }
                .onFailure {
                    LogStore.log(
                        "raw", "TLS pipe $host:$port via $via failed: ${it.message}",
                    )
                }
                .getOrNull()
        } else {
            val candidates: List<Pair<String, Int>> = when {
                // Passthrough: resolved host:port only — no pinned
                // Google IP, no push/DoT candidate rewriting.
                passthrough -> listOf(host to port)
                isGooglePushHost(host) -> listOf(
                    settings.googleIp to 5228,
                    settings.googleIp to 443,
                    host to 5228,
                )
                port == 853 && isPrivateIp(host) -> listOf(
                    settings.googleIp to 853,
                    "8.8.8.8" to 853,
                )
                isGoogleHost(host) -> listOf(
                    settings.googleIp to port,
                    host to port,
                )
                else -> listOf(host to port)
            }.distinct()
            val timeoutMs = when {
                port == 853 -> 3_000
                candidates.size > 1 -> 6_000
                else -> 15_000
            }
            var connected: Socket? = null
            for ((dest, destPort) in candidates) {
                try {
                    connected = Socket().apply {
                        connect(InetSocketAddress(dest, destPort), timeoutMs)
                        tcpNoDelay = true
                    }
                    via = "$dest:$destPort"
                    break
                } catch (e: Exception) {
                    LogStore.log(
                        "raw",
                        "TLS pipe $host:$port: connect $dest:$destPort " +
                            "failed (${e.message})",
                    )
                }
            }
            connected
        }
        if (remote == null) {
            if (!passthrough && port == 853 && settings.upstreamSocks.isBlank()) {
                dotFailedAtMs = System.currentTimeMillis()
            }
            val hint = if (isGooglePushHost(host)) {
                " — push unreachable directly; it needs an upstream " +
                    "SOCKS5/VLESS tunnel (phase 2)"
            } else ""
            LogStore.log("raw", "TLS pipe $host:$port failed: all candidates$hint")
            StatsStore.onError("TLS pipe $host:$port failed")
            return
        }
        if (port == 853) dotFailedAtMs = 0L
        if (passthrough) {
            // Once per host per session; retries stay silent.
            if (passthroughLogged.add(host.lowercase())) {
                LogStore.log("raw", "pipe (passthrough) $host:$port via $via")
            }
        } else {
            LogStore.log("raw", "TLS pipe (no MITM) $host:$port via $via")
        }
        pipeBothWays(client, remote, clientInput = input)
    }

    private fun pipeWebSocketUpgrade(
        ssl: SSLSocket, request: HttpRequest, host: String, port: Int,
    ) {
        val group = settings.frontingGroupFor(host)
        val upstream: Socket = if (group != null) {
            TlsUtil.connectPinned(
                resolveFrontIp(group), 443, group.frontSni,
            )
        } else {
            TlsUtil.connectHost(host, port)
        }
        val head = buildString {
            append(request.method).append(' ').append(request.target).append(" HTTP/1.1\r\n")
            request.headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("\r\n")
        }
        upstream.outputStream.write(head.toByteArray(Charsets.ISO_8859_1))
        upstream.outputStream.flush()
        pipeBothWays(ssl, upstream)
    }

    // ── Dispatch ─────────────────────────────────────────────────────────

    /**
     * Answer a CORS preflight locally (204, echoed allow headers)
     * instead of spending a relay round-trip on it. Returns null when
     * this is not a preflight or the setting is off. Note: no
     * Access-Control-Allow-Credentials — credentialed preflights will
     * still fail in the browser; uncredentialed ones (the common
     * relay case) pass.
     */
    private fun corsPreflightResponse(
        method: String,
        headers: Map<String, String>,
    ): HttpResponse? {
        if (!settings.corsPreflightLocal) return null
        if (!method.equals("OPTIONS", ignoreCase = true)) return null
        val origin = HttpUtil.headerOf(headers, "origin") ?: return null
        val requestMethod =
            HttpUtil.headerOf(headers, "access-control-request-method")
                ?: return null
        val responseHeaders = linkedMapOf(
            "Access-Control-Allow-Origin" to origin,
            "Access-Control-Allow-Methods" to requestMethod.ifBlank { "*" },
            "Access-Control-Max-Age" to "86400",
            "Vary" to "Origin, Access-Control-Request-Method, " +
                "Access-Control-Request-Headers",
            // writeResponse re-derives Content-Length from the empty
            // body; kept explicit for shape clarity.
            "Content-Length" to "0",
        )
        HttpUtil.headerOf(headers, "access-control-request-headers")
            ?.takeIf { it.isNotBlank() }
            ?.let { responseHeaders["Access-Control-Allow-Headers"] = it }
        return HttpResponse(204, "No Content", responseHeaders, ByteArray(0))
    }

    /** Route one plaintext HTTP request by mode / fronting group. */
    private fun dispatchHttp(
        method: String,
        url: String,
        host: String,
        headers: LinkedHashMap<String, String>,
        body: ByteArray,
    ): HttpResponse {
        corsPreflightResponse(method, headers)?.let { return it }
        // Dispatch precedence: googlePipe owns Google hosts (TLS was
        // already raw-piped in handleTlsStream; plain HTTP here must
        // not be hijacked by a fronting group either).
        // youtubeViaRelay must be literal: skip fronting so YouTube
        // really goes through MITM+relay.
        val group = if (isGoogleHost(host) &&
            (settings.googlePipe ||
                (settings.youtubeViaRelay && isYoutubeHost(host)))
        ) null else settings.frontingGroupFor(host)
        // Normalize Accept-Encoding to gzip only: Chrome offers
        // br/zstd, but the relay legs (Worker fetch / UrlFetchApp)
        // may decompress while keeping the Content-Encoding header,
        // which renders as a blank page. gzip is verifiable by magic
        // bytes in writeResponse.
        val fwdHeaders = LinkedHashMap(headers).apply {
            keys.removeAll { it.equals("accept-encoding", true) }
            put("Accept-Encoding", "gzip")
        }
        return try {
            when {
                group != null -> frontedFetch(method, url, host, fwdHeaders, body, group)
                settings.mode == Mode.DIRECT -> directFetch(method, url, host, fwdHeaders, body)
                else -> relayFetch(method, url, host, fwdHeaders, body)
            }.also {
                StatsStore.onRequest(body.size.toLong(), it.body.size.toLong())
            }
        } catch (e: Exception) {
            StatsStore.onError("$method $host: ${e.message}")
            LogStore.log("proxy", "$method $url failed: ${e.message}")
            // Rendered HTML error page (never blank/hang): Chrome
            // shows exactly which stage failed.
            val msg = (e.message ?: e.javaClass.simpleName)
                .replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;")
            HttpResponse(
                502, "Bad Gateway",
                linkedMapOf(
                    "Content-Type" to "text/html; charset=utf-8",
                    "Cache-Control" to "no-store",
                ),
                ("<!doctype html><html><head><meta charset=utf-8>" +
                    "<title>Relay error</title></head><body " +
                    "style='font-family:sans-serif;padding:24px'>" +
                    "<h2>Relay could not load this page</h2>" +
                    "<p>$method $host</p><pre style='white-space:" +
                    "pre-wrap'>$msg</pre><p>Check Relay &rarr; Logs " +
                    "for the relay trace line, or run Settings " +
                    "&rarr; Diagnostics &rarr; Test relay.</p>" +
                    "</body></html>").toByteArray(Charsets.UTF_8),
            )
        }
    }

    private fun relayFetch(
        method: String, url: String, host: String,
        headers: Map<String, String>, body: ByteArray,
    ): HttpResponse {
        val outbound = settings.outboundFor(host)
        // Web-request timeout setting: `ft` caps the Worker's fetch;
        // the app read deadline adds Apps Script overhead on top so
        // the setting is actually reachable (a flat 25s read would
        // cut off any ft above ~20s). The script-direct fallback
        // copy below inherits both, bounding it app-side too
        // (UrlFetchApp itself has no timeout option).
        val webTimeoutMs = settings.webTimeoutSec.coerceIn(5, 120) * 1000
        val item = RelayItem(
            url = url,
            method = method,
            headers = headers,
            body = body.takeIf { it.isNotEmpty() },
            contentType = HttpUtil.headerOf(headers, "content-type"),
            followRedirects = true,
            outbound = outbound.inlineJson ?: outbound.id,
            outboundIsInline = outbound.inlineJson != null,
            readTimeoutMs = webTimeoutMs + RELAY_OVERHEAD_MS,
            fetchTimeoutMs = webTimeoutMs,
        )
        // Overall item deadline: dispatch never blocks indefinitely.
        // Scales with the web timeout so one full attempt plus the
        // script-direct fallback can both run; floor keeps the old
        // 45s behavior for small timeouts. Caps failover + fallback
        // so Chrome gets a rendered 502 instead of hanging.
        // Cancellation abandons the await; the batch may still
        // complete in the background (at-least-once).
        val deadlineMs = maxOf(
            ITEM_DEADLINE_MS,
            2L * (webTimeoutMs + RELAY_OVERHEAD_MS),
        )
        val result = runBlocking {
            withTimeout(deadlineMs) {
                try {
                    relay.fetch(item)
                } catch (e: Exception) {
                    val canFallback = settings.relayFallbackScriptDirect &&
                        (method == "GET" || method == "HEAD") &&
                        outbound.id != SCRIPT_DIRECT_ID
                    if (!canFallback) throw e
                    LogStore.log(
                        "relay",
                        "fallback to Apps Script direct for $host " +
                            "(outbound '${outbound.id}' failed: " +
                            "${e.message})",
                    )
                    relay.fetch(
                        item.copy(
                            outbound = SCRIPT_DIRECT_ID,
                            outboundIsInline = false,
                        ),
                    )
                }
            }
        }
        // Diagnostic: did a body actually arrive from script/worker?
        // (LogStore dedupes repeats.) Blank page + body>0 here means
        // local framing/encoding; body=0 means upstream/script.
        LogStore.log(
            "relay",
            "$method $host -> ${result.status}, ${result.body.size}B, " +
                (HttpUtil.headerOf(result.headers, "content-type")
                    ?: "no content-type") +
                (HttpUtil.headerOf(result.headers, "content-encoding")
                    ?.let { ", enc=$it" } ?: ""),
        )
        return HttpResponse(
            result.status, HttpUtil.reasonFor(result.status),
            result.headers, result.body,
        )
    }

    /**
     * IP to dial for a fronting [group]: the pinned frontIp if set;
     * else the configured Google IP for the Google group (its front
     * SNI is a Google host, and DNS may be poisoned); else resolve
     * the front SNI (cached 10 min) — dialing the Google IP for a
     * Fastly/Vercel/CloudFront front would land on the wrong edge.
     */
    private fun resolveFrontIp(group: FrontingGroup): String {
        group.frontIp?.takeIf { it.isNotBlank() }?.let { return it }
        if (isGoogleHost(group.frontSni)) return settings.googleIp
        val now = System.currentTimeMillis()
        frontIpCache[group.frontSni.lowercase()]?.let { (at, ip) ->
            if (now - at < FRONT_IP_CACHE_MS) return ip
        }
        val addresses = runCatching {
            InetAddress.getAllByName(group.frontSni).toList()
        }.getOrElse {
            throw IllegalStateException(
                "fronting ${group.name}: cannot resolve front SNI " +
                    "${group.frontSni}: ${it.message}",
            )
        }
        // Prefer IPv4 (TUN/relay paths are v4-oriented).
        val chosen = addresses.firstOrNull { it.address.size == 4 }
            ?: addresses.firstOrNull()
            ?: throw IllegalStateException(
                "fronting ${group.name}: no addresses for ${group.frontSni}",
            )
        val ip = chosen.hostAddress
            ?: throw IllegalStateException(
                "fronting ${group.name}: no IP for ${group.frontSni}",
            )
        frontIpCache[group.frontSni.lowercase()] = now to ip
        LogStore.log(
            "front", "${group.name}: front ${group.frontSni} -> $ip",
        )
        return ip
    }

    /** SNI-rewrite tunnel: TLS to front IP with front SNI, real Host inside. */
    private fun frontedFetch(
        method: String, url: String, host: String,
        headers: Map<String, String>, body: ByteArray,
        group: FrontingGroup,
    ): HttpResponse {
        val uri = URI(url)
        val path = (uri.rawPath.ifBlank { "/" }) + (uri.rawQuery?.let { "?$it" } ?: "")
        TlsUtil.connectPinned(resolveFrontIp(group), 443, group.frontSni).use { socket ->
            return httpOverSocket(socket, method, path, host, headers, body)
        }
    }

    private fun directFetch(
        method: String, url: String, host: String,
        headers: Map<String, String>, body: ByteArray,
    ): HttpResponse {
        val uri = URI(url)
        val isTls = uri.scheme.equals("https", true)
        val port = if (uri.port > 0) uri.port else if (isTls) 443 else 80
        val path = (uri.rawPath.ifBlank { "/" }) + (uri.rawQuery?.let { "?$it" } ?: "")
        val socket: Socket = if (isTls) TlsUtil.connectHost(host, port)
        else Socket().apply {
            connect(InetSocketAddress(host, port), 15_000); soTimeout = 60_000
        }
        socket.use { return httpOverSocket(it, method, path, host, headers, body) }
    }

    private fun httpOverSocket(
        socket: Socket, method: String, path: String, host: String,
        headers: Map<String, String>, body: ByteArray,
    ): HttpResponse {
        val out = socket.outputStream
        val head = buildString {
            append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append("\r\n")
            for ((k, v) in HttpUtil.scrub(headers, dropHost = true)) {
                append(k).append(": ").append(v).append("\r\n")
            }
            if (body.isNotEmpty() || method in setOf("POST", "PUT", "PATCH")) {
                append("Content-Length: ").append(body.size).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
        return HttpUtil.readResponse(BufferedInputStream(socket.inputStream), method)
            ?: throw IllegalStateException("empty response from $host")
    }

    // ── Raw TCP ──────────────────────────────────────────────────────────

    private val tunnelClient by lazy {
        TunnelClient(
            send = { item -> relay.sendEnvelopeItem(item) },
            logger = { LogStore.log("tunnel", it) },
        )
    }

    /** Pipe via DO tunnel; false = tunnel failed, caller falls back. */
    private fun tunnelPipe(
        client: Socket, input: BufferedInputStream, host: String, port: Int,
    ): Boolean = try {
        val conn = tunnelClient.open(host, port)
        LogStore.log("tunnel", "TCP $host:$port via DO tunnel")
        pipeBothWays(client, conn.asSocket(), clientInput = input)
        true
    } catch (e: Exception) {
        LogStore.log("tunnel", "tunnel to $host:$port failed (${e.message}); falling back")
        false
    }

    private fun handleRawTcp(
        client: Socket, input: BufferedInputStream, host: String, port: Int,
    ) {
        if (settings.tunnelEnabled && tunnelPipe(client, input, host, port)) return
        val upstreamSpec = settings.upstreamSocks.trim()
        val remote: Socket = if (upstreamSpec.isNotEmpty()) {
            val (uh, up) = parseHostPort(upstreamSpec, 1080)
            socks5Connect(uh, up, host, port)
        } else {
            Socket().apply {
                connect(InetSocketAddress(host, port), 15_000)
                tcpNoDelay = true
            }
        }
        LogStore.log(
            "raw", "TCP $host:$port via " +
                if (upstreamSpec.isNotEmpty()) "upstream $upstreamSpec" else "direct",
        )
        pipeBothWays(client, remote, clientInput = input)
    }

    /** Minimal SOCKS5 client for upstream chaining. */
    fun socks5Connect(
        proxyHost: String, proxyPort: Int, host: String, port: Int,
    ): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(proxyHost, proxyPort), 15_000)
        socket.tcpNoDelay = true
        val out = socket.outputStream
        val input = BufferedInputStream(socket.inputStream)
        out.write(byteArrayOf(5, 1, 0)); out.flush()
        val hello = ByteArray(2)
        check(readFully(input, hello) && hello[1].toInt() == 0) {
            "upstream SOCKS5 auth not supported"
        }
        val hostBytes = host.toByteArray(Charsets.UTF_8)
        val req = ByteArrayOutputStream().apply {
            write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
            write(hostBytes)
            write((port shr 8) and 0xFF); write(port and 0xFF)
        }
        out.write(req.toByteArray()); out.flush()
        val reply = ByteArray(4)
        check(readFully(input, reply) && reply[1].toInt() == 0) {
            "upstream SOCKS5 connect failed (${reply.getOrNull(1)})"
        }
        when (reply[3].toInt()) {
            1 -> readFully(input, ByteArray(4))
            3 -> { val len = input.read(); readFully(input, ByteArray(len)) }
            4 -> readFully(input, ByteArray(16))
        }
        readFully(input, ByteArray(2))
        return socket
    }

    private fun pipeBothWays(
        a: Socket, b: Socket, clientInput: InputStream? = null,
    ) {
        val t = Thread {
            runCatching { pump(b.inputStream, a.outputStream, down = true) }
            runCatching { a.close() }
        }
        t.isDaemon = true; t.start()
        runCatching { pump(clientInput ?: a.inputStream, b.outputStream, down = false) }
        runCatching { b.close() }
        t.join(2_000)
    }

    private fun pump(input: InputStream, out: OutputStream, down: Boolean) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n); out.flush()
            StatsStore.onBytes(up = if (down) 0 else n.toLong(), down = if (down) n.toLong() else 0)
        }
    }

    // ── ClientHello SNI peek ─────────────────────────────────────────────

    /** Parse SNI from a TLS ClientHello without consuming the stream. */
    private fun peekClientHelloSni(input: BufferedInputStream): String? {
        input.mark(8192)
        return try {
            val record = ByteArray(5)
            if (!readFully(input, record)) return null
            val recordLen = ((record[3].toInt() and 0xFF) shl 8) or (record[4].toInt() and 0xFF)
            val body = ByteArray(minOf(recordLen, 8192 - 5))
            if (!readFully(input, body)) return null
            parseSni(body)
        } catch (e: Exception) {
            null
        } finally {
            input.reset()
        }
    }

    private fun parseSni(body: ByteArray): String? {
        // Handshake: type(1) len(3) version(2) random(32) sessionIdLen(1)+id
        // cipherSuitesLen(2)+suites compressionLen(1)+methods extensionsLen(2)...
        var i = 0
        fun u8(): Int = body[i++].toInt() and 0xFF
        fun u16(): Int { val v = ((body[i].toInt() and 0xFF) shl 8) or (body[i + 1].toInt() and 0xFF); i += 2; return v }
        if (body.size < 44 || u8() != 1) return null
        i += 3 + 2 + 32
        val sessionLen = u8(); i += sessionLen
        val cipherLen = u16(); i += cipherLen
        val compressionLen = u8(); i += compressionLen
        if (i + 2 > body.size) return null
        val extTotal = u16()
        val extEnd = minOf(body.size, i + extTotal)
        while (i + 4 <= extEnd) {
            val type = u16(); val len = u16()
            if (type == 0) { // server_name
                var j = i + 2 // list length
                if (j + 3 > body.size) return null
                val nameType = body[j].toInt() and 0xFF; j++
                val nameLen = ((body[j].toInt() and 0xFF) shl 8) or (body[j + 1].toInt() and 0xFF); j += 2
                if (nameType != 0 || j + nameLen > body.size) return null
                return String(body, j, nameLen, Charsets.UTF_8)
            }
            i += len
        }
        return null
    }

    companion object {
        private const val DOT_FAIL_CACHE_MS = 5 * 60_000L
        /** Overall relay item deadline floor incl. failover + fallback. */
        private const val ITEM_DEADLINE_MS = 45_000L
        /** Apps Script leg overhead added over the web timeout for
         *  the app-side socket read deadline. */
        private const val RELAY_OVERHEAD_MS = 15_000
        private const val FRONT_IP_CACHE_MS = 10 * 60_000L

        /** Known DoH endpoint suffixes blocked when blockDoh is on. */
        private val DOH_SUFFIXES = listOf(
            "dns.google", "dns.google.com", "cloudflare-dns.com",
            "mozilla.cloudflare-dns.com", "chrome.cloudflare-dns.com",
            "dns.quad9.net", "dns.adguard-dns.com", "doh.opendns.com",
            "dns.nextdns.io", "doh.dns.sb", "dns.alidns.com", "doh.pub",
            "dns.twnic.tw", "family.cloudflare-dns.com",
            "security.cloudflare-dns.com", "one.one.one.one",
        )

        /** YouTube suffixes rerouted to MITM when youtubeViaRelay. */
        private val YOUTUBE_SUFFIXES = listOf(
            "youtube.com", "youtu.be", "ytimg.com",
            "googlevideo.com", "youtube-nocookie.com",
        )

        /** Google-owned suffixes piped without MITM (googlePipe). */
        private val GOOGLE_SUFFIXES = listOf(
            "google.com", "googleapis.com", "gstatic.com",
            "googleusercontent.com", "youtube.com", "ytimg.com",
            "googlevideo.com", "ggpht.com", "google.dev",
            "withgoogle.com", "android.com",
        )

        fun readFully(input: InputStream, buf: ByteArray): Boolean {
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) return false
                off += n
            }
            return true
        }

        fun parseHostPort(spec: String, defaultPort: Int): Pair<String, Int> {
            val idx = spec.lastIndexOf(':')
            return if (idx > 0) {
                spec.substring(0, idx) to (spec.substring(idx + 1).toIntOrNull() ?: defaultPort)
            } else spec to defaultPort
        }
    }
}

/** Socket delegating to [delegate], replaying [leftover] bytes first. */
private class LeftoverSocket(
    private val delegate: Socket,
    leftover: ByteArray,
) : Socket() {
    private val input: InputStream = java.io.SequenceInputStream(
        java.io.ByteArrayInputStream(leftover),
        delegate.inputStream,
    )

    override fun getInputStream(): InputStream = input
    override fun getOutputStream(): OutputStream = delegate.outputStream
    override fun close() = delegate.close()
    override fun shutdownInput() = delegate.shutdownInput()
    override fun shutdownOutput() = delegate.shutdownOutput()
    override fun getInetAddress(): InetAddress? = delegate.inetAddress
    override fun getLocalAddress(): InetAddress? = delegate.localAddress
    override fun getPort(): Int = delegate.port
    override fun getLocalPort(): Int = delegate.localPort
    override fun isConnected(): Boolean = delegate.isConnected
    override fun isClosed(): Boolean = delegate.isClosed
    override fun setSoTimeout(timeout: Int) { delegate.soTimeout = timeout }
    override fun getSoTimeout(): Int = delegate.soTimeout
    override fun setTcpNoDelay(on: Boolean) { delegate.tcpNoDelay = on }
    override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay
}
