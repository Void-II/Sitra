package com.gnet.app.core

import com.gnet.app.data.FrontingGroup
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.SCRIPT_DIRECT_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

data class ProbeResult(val target: String, val ok: Boolean, val latencyMs: Long, val detail: String)

/** Diagnostics: SNI pool test, Google frontend IP scan, relay test. */
object Probes {

    /**
     * Known Google frontend IPs probed by scan-ips (latency-ranked).
     * These are long-lived anycast/unicast frontend addresses that
     * answer TLS for Google SNIs; any of them can serve as the pinned
     * [GNetSettings.googleIp]. The list is a starting set, not a
     * guarantee — scan results decide what works on this network.
     */
    val GOOGLE_FRONTEND_IPS = listOf(
        "216.239.32.120", "216.239.34.120", "216.239.36.120",
        "216.239.38.120",
        "142.250.72.14", "142.250.78.14", "142.250.80.14",
        "142.250.184.14", "142.250.185.14", "142.250.186.14",
        "142.250.187.14", "142.250.188.14", "142.250.189.14",
        "142.250.190.14", "142.250.191.14",
        "172.217.14.206", "172.217.16.206", "172.217.22.206",
        "64.233.165.100", "64.233.165.113", "64.233.165.138",
        "74.125.24.100", "74.125.130.100",
        "173.194.219.100", "209.85.233.100",
        "216.58.212.14", "216.58.214.14", "142.251.40.14",
    )

    /** Back-compat alias for [GOOGLE_FRONTEND_IPS]. */
    val GOOGLE_IPS: List<String> get() = GOOGLE_FRONTEND_IPS

    /** TLS-handshake probe: does [sni] pass DPI to [ip]? */
    fun probeSni(ip: String, sni: String): ProbeResult {
        val start = System.currentTimeMillis()
        return try {
            TlsUtil.connectPinned(ip, 443, sni, timeoutMs = 8_000).use { socket ->
                val out = socket.outputStream
                out.write(
                    ("HEAD / HTTP/1.1\r\nHost: $sni\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.ISO_8859_1),
                )
                out.flush()
                val resp = HttpUtil.readResponse(BufferedInputStream(socket.inputStream), "HEAD")
                val ms = System.currentTimeMillis() - start
                if (resp != null) ProbeResult(sni, true, ms, "HTTP ${resp.status}")
                else ProbeResult(sni, false, ms, "no response")
            }
        } catch (e: Exception) {
            ProbeResult(sni, false, System.currentTimeMillis() - start, e.message ?: "failed")
        }
    }

    /**
     * TLS-handshake-only probe of [ip]:443 presenting SNI [sni]
     * (certificate verified against [sni]). Faster than [probeSni] —
     * no HTTP request — and exactly what a fronting group needs:
     * does this edge accept this SNI? Target is [ip].
     */
    fun probeIp(ip: String, sni: String): ProbeResult {
        val start = System.currentTimeMillis()
        return try {
            TlsUtil.connectPinned(ip, 443, sni, timeoutMs = 8_000).use {
                ProbeResult(
                    ip, true, System.currentTimeMillis() - start,
                    "TLS ok · SNI $sni",
                )
            }
        } catch (e: Exception) {
            ProbeResult(
                ip, false, System.currentTimeMillis() - start,
                e.message ?: "failed",
            )
        }
    }

    /** Resolve [host] via the system resolver, preferring IPv4.
     *  Blocking — call on Dispatchers.IO. Null on failure. Note: on a
     *  poisoned resolver this can return a wrong/filtered address. */
    fun resolveHost(host: String): String? = runCatching {
        val all = InetAddress.getAllByName(host.trim())
        (all.firstOrNull { it is Inet4Address } ?: all.firstOrNull())
            ?.hostAddress
    }.getOrNull()

    /** Auto-detect a Google frontend IP from www.google.com DNS. */
    fun autoDetectGoogleIp(): String? = resolveHost("www.google.com")

    /**
     * Test a fronting group: TLS handshake to its pinned front IP
     * (or a fresh DNS resolution of the front SNI when unpinned)
     * presenting SNI = frontSni. Target is the group name; detail
     * carries the IP actually probed.
     */
    fun testFrontingGroup(group: FrontingGroup): ProbeResult {
        val ip = group.frontIp?.takeIf { it.isNotBlank() }
            ?: resolveHost(group.frontSni)
            ?: return ProbeResult(
                group.name, false, 0,
                "could not resolve ${group.frontSni}",
            )
        val r = probeIp(ip, group.frontSni)
        return r.copy(
            target = group.name,
            detail = "$ip · ${r.detail}",
        )
    }

    suspend fun testSniPool(settings: GNetSettings): List<ProbeResult> =
        withContext(Dispatchers.IO) {
            settings.sniPool.map { sni -> async { probeSni(settings.googleIp, sni) } }
                .awaitAll()
                .also { results ->
                    results.forEach {
                        LogStore.log(
                            "test-sni",
                            "${it.target}: ${if (it.ok) "OK ${it.latencyMs}ms" else "FAIL"} (${it.detail})",
                        )
                    }
                }
        }

    /**
     * Probe every known Google frontend IP with [sni] in parallel
     * (TLS handshake only), ranked ok-first by latency.
     * [onProgress] is called from IO threads as probes finish.
     */
    suspend fun scanGoogleIps(
        sni: String,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): List<ProbeResult> = withContext(Dispatchers.IO) {
        val done = AtomicInteger(0)
        GOOGLE_FRONTEND_IPS.map { ip ->
            async {
                probeIp(ip, sni).also {
                    onProgress?.invoke(
                        done.incrementAndGet(), GOOGLE_FRONTEND_IPS.size,
                    )
                }
            }
        }.awaitAll()
            .sortedWith(compareBy({ !it.ok }, { it.latencyMs }))
            .also { results ->
                results.take(5).forEach {
                    LogStore.log(
                        "scan-ips",
                        "${it.target}: " +
                            if (it.ok) "${it.latencyMs}ms ${it.detail}"
                            else "FAIL (${it.detail})",
                    )
                }
            }
    }

    /** Scan using the first SNI from the configured pool. */
    suspend fun scanGoogleIps(
        settings: GNetSettings,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): List<ProbeResult> = scanGoogleIps(
        settings.selectedSni.ifBlank {
            settings.sniPool.firstOrNull() ?: "www.google.com"
        },
        onProgress,
    )

    /**
     * Relay self-test isolating script vs worker vs target: fetches
     * example.com over https AND http, via (a) the current outbound
     * and (b) Apps Script direct, bypassing MITM and the response
     * cache. Each path reports status/bytes/ms or the stage error.
     * Sequential so timings are comparable and quota cost is 4 items.
     */
    suspend fun testRelayPaths(
        settings: GNetSettings,
        relay: RelayClient,
    ): List<ProbeResult> {
        val outbound = settings.outboundFor("example.com")
        val sni = settings.selectedSni.ifBlank { "(rotate pool)" }
        LogStore.log(
            "self-test",
            "relay self-test start sni=$sni ip=${settings.googleIp} " +
                "outbound=${outbound.id}",
        )
        val paths = listOf(
            Triple("https via ${outbound.id}", "https://example.com/",
                outbound.inlineJson ?: outbound.id),
            Triple("http via ${outbound.id}", "http://example.com/",
                outbound.inlineJson ?: outbound.id),
            Triple("https via script-direct", "https://example.com/",
                SCRIPT_DIRECT_ID),
            Triple("http via script-direct", "http://example.com/",
                SCRIPT_DIRECT_ID),
        )
        return paths.map { (label, url, ob) ->
            val start = System.currentTimeMillis()
            val r = try {
                val result = relay.fetch(
                    RelayItem(
                        url = url, method = "GET",
                        headers = mapOf("User-Agent" to "Sitra self-test"),
                        body = null, contentType = null,
                        outbound = ob,
                        outboundIsInline = ob != SCRIPT_DIRECT_ID &&
                            outbound.inlineJson != null,
                    ),
                    useCache = false,
                )
                ProbeResult(
                    label, result.status in 200..399,
                    System.currentTimeMillis() - start,
                    "HTTP ${result.status}, ${result.body.size}B, " +
                        "sni=$sni ip=${settings.googleIp}",
                )
            } catch (e: Exception) {
                ProbeResult(
                    label, false, System.currentTimeMillis() - start,
                    "${e.message} (sni=$sni ip=${settings.googleIp})",
                )
            }
            LogStore.log(
                "self-test",
                "${r.target}: ${if (r.ok) "OK" else "FAIL"} " +
                    "${r.latencyMs}ms ${r.detail}",
            )
            r
        }
    }

    /**
     * End-to-end relay test through Apps Script -> Worker -> outbound.
     * One lightweight request; cache bypassed so the latency is a real
     * round trip and a dead relay cannot hide behind a cached
     * example.com response. Used for the manual Ping button and the
     * automatic connection test / periodic ping while connected.
     */
    suspend fun testRelay(settings: GNetSettings, relay: RelayClient): ProbeResult {
        val start = System.currentTimeMillis()
        return try {
            val outbound = settings.outboundFor("example.com")
            val result = relay.fetch(
                RelayItem(
                    url = "https://example.com/",
                    method = "GET",
                    headers = mapOf("User-Agent" to "Sitra test"),
                    body = null,
                    contentType = null,
                    outbound = outbound.inlineJson ?: outbound.id,
                    outboundIsInline = outbound.inlineJson != null,
                ),
                useCache = false,
            )
            val ms = System.currentTimeMillis() - start
            ProbeResult(
                "relay", result.status in 200..399, ms,
                "HTTP ${result.status}, ${result.body.size} bytes via outbound '${outbound.id}'",
            )
        } catch (e: Exception) {
            ProbeResult("relay", false, System.currentTimeMillis() - start, e.message ?: "failed")
        }
    }
}
