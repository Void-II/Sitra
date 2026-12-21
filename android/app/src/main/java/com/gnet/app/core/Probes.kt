package com.gnet.app.core

import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream

data class ProbeResult(val target: String, val ok: Boolean, val latencyMs: Long, val detail: String)

/** Diagnostics: SNI pool test, Google frontend IP scan, relay test. */
object Probes {

    /** Known Google frontend IPs probed by scan-ips (latency-ranked). */
    val GOOGLE_IPS = listOf(
        "216.239.38.120", "216.239.36.120", "216.239.34.120", "216.239.32.120",
        "142.250.72.14", "142.250.72.46", "142.250.185.78", "142.251.40.14",
        "172.217.14.206", "172.217.16.206", "172.217.22.14", "216.58.212.14",
        "216.58.214.14", "74.125.24.101", "74.125.24.102", "74.125.24.113",
        "74.125.24.138", "173.194.123.101", "173.194.123.102", "173.194.123.113",
        "173.194.123.138", "64.233.165.101", "64.233.165.102", "64.233.165.113",
        "64.233.165.138", "108.177.14.101", "108.177.14.102", "108.177.14.113",
    )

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

    /** Probe every known Google frontend IP with the first SNI, rank by latency. */
    suspend fun scanGoogleIps(settings: GNetSettings): List<ProbeResult> =
        withContext(Dispatchers.IO) {
            val sni = settings.sniPool.firstOrNull() ?: "www.google.com"
            GOOGLE_IPS.map { ip -> async { probeSni(ip, sni).copy(target = ip) } }
                .awaitAll()
                .sortedWith(compareBy({ !it.ok }, { it.latencyMs }))
                .also { results ->
                    results.take(5).forEach {
                        LogStore.log("scan-ips", "${it.target}: ${it.latencyMs}ms ${it.detail}")
                    }
                }
        }

    /** End-to-end relay test through Apps Script -> Worker -> outbound. */
    suspend fun testRelay(settings: GNetSettings, relay: RelayClient): ProbeResult {
        val start = System.currentTimeMillis()
        return try {
            val outbound = settings.outboundFor("example.com")
            val result = relay.fetch(
                RelayItem(
                    url = "https://example.com/",
                    method = "GET",
                    headers = mapOf("User-Agent" to "G-net test"),
                    body = null,
                    contentType = null,
                    outbound = outbound.inlineJson ?: outbound.id,
                    outboundIsInline = outbound.inlineJson != null,
                ),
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
