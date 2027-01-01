package com.gnet.app.features

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gnet.app.core.RelayClient
import com.gnet.app.core.RelayItem
import com.gnet.app.data.GNetSettings
import com.gnet.app.service.ProxyService
import com.gnet.app.ui.GNetViewModel
import com.gnet.app.ui.InfoButton
import com.gnet.app.ui.RelayCard
import com.gnet.app.ui.UtilityPageHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Relay speed test (feature 8). Every phase is one timed relay
 * envelope (cache bypassed, immediate, single attempt) so the number
 * is the real Apps Script -> Worker -> outbound path, including
 * envelope base64 overhead. Payloads stay small by default: each
 * test spends deployment quota and Apps Script caps response size.
 */
data class SpeedResult(
    val atMs: Long,
    val pingMs: Long?,
    val downMbps: Double?,
    val upMbps: Double?,
    val outbound: String,
)

object SpeedTestStore {
    private const val PREFS = "sitra_speedtest"
    private const val MAX_HISTORY = 20

    fun history(context: Context): List<SpeedResult> {
        val raw = context.getSharedPreferences(
            PREFS, Context.MODE_PRIVATE,
        ).getString("history", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                SpeedResult(
                    atMs = o.optLong("at"),
                    pingMs = o.optLong("ping", -1)
                        .takeIf { it >= 0 },
                    downMbps = o.optDouble("down", -1.0)
                        .takeIf { it >= 0 },
                    upMbps = o.optDouble("up", -1.0)
                        .takeIf { it >= 0 },
                    outbound = o.optString("outbound"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun add(context: Context, result: SpeedResult) {
        val next = (listOf(result) + history(context))
            .take(MAX_HISTORY)
        val arr = JSONArray()
        next.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("at", r.atMs)
                    put("ping", r.pingMs ?: -1L)
                    put("down", r.downMbps ?: -1.0)
                    put("up", r.upMbps ?: -1.0)
                    put("outbound", r.outbound)
                },
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("history", arr.toString()).apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove("history").apply()
    }
}

private fun mbps(bytes: Long, elapsedMs: Long): Double =
    if (elapsedMs <= 0) 0.0
    else bytes * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0

@Composable
fun SpeedTestScreen(vm: GNetViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var latest by remember { mutableStateOf<SpeedResult?>(null) }
    var history by remember {
        mutableStateOf(SpeedTestStore.history(context))
    }
    var sizeMb by remember { mutableIntStateOf(2) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun relayFor(s: GNetSettings): RelayClient =
        ProxyService.core?.relay ?: RelayClient(s)

    suspend fun timedFetch(
        s: GNetSettings,
        item: RelayItem,
    ): Pair<Long, Int> {
        val start = System.nanoTime()
        val result = relayFor(s).fetch(item, useCache = false)
        val ms = (System.nanoTime() - start) / 1_000_000
        check(result.status in 200..399) {
            "HTTP ${result.status} for ${item.url}"
        }
        return ms to result.body.size
    }

    fun item(
        s: GNetSettings,
        url: String,
        method: String = "GET",
        body: ByteArray? = null,
    ): RelayItem {
        val host = runCatching {
            java.net.URI(url).host ?: ""
        }.getOrDefault("")
        val outbound = s.outboundFor(host)
        return RelayItem(
            url = url,
            method = method,
            headers = mapOf("User-Agent" to "Sitra speed test"),
            body = body,
            contentType = if (body != null) {
                "application/octet-stream"
            } else {
                null
            },
            outbound = outbound.inlineJson ?: outbound.id,
            outboundIsInline = outbound.inlineJson != null,
            readTimeoutMs = 90_000,
            immediate = true,
            singleAttempt = true,
            skipBlacklist = true,
            fetchTimeoutMs = 60_000,
        )
    }

    fun run() {
        if (running) return
        val s = settings
        if (s.scriptIds.isEmpty() || s.authKey.isBlank()) {
            error = "Add a deployment and auth key first " +
                "(Script tab)."
            return
        }
        running = true
        error = null
        job = scope.launch {
            try {
                // Ping: median of 3 tiny envelopes.
                phase = "Ping (3 envelopes)..."
                val pings = mutableListOf<Long>()
                repeat(3) { i ->
                    val (ms, _) = timedFetch(
                        s,
                        item(
                            s,
                            "https://example.com/?sitra_ping=" +
                                "${System.nanoTime()}_$i",
                        ),
                    )
                    pings.add(ms)
                }
                val ping = pings.sorted()[pings.size / 2]

                // Download: Cloudflare speed endpoint, cache-busted.
                val downBytes = sizeMb * 1_000_000
                phase = "Download $sizeMb MB via relay..."
                val (downMs, downGot) = timedFetch(
                    s,
                    item(
                        s,
                        "https://speed.cloudflare.com/__down" +
                            "?bytes=$downBytes&sitra=" +
                            System.nanoTime(),
                    ),
                )
                val down = mbps(downGot.toLong(), downMs)

                // Upload: random body (incompressible, so gzip in
                // the envelope path cannot inflate the number).
                val upBytes = (sizeMb * 500_000).coerceAtMost(2_000_000)
                phase = "Upload ${upBytes / 1000} KB via relay..."
                val payload = ByteArray(upBytes).also {
                    SecureRandom().nextBytes(it)
                }
                val (upMs, _) = timedFetch(
                    s,
                    item(
                        s,
                        "https://speed.cloudflare.com/__up",
                        method = "POST",
                        body = payload,
                    ),
                )
                val up = mbps(upBytes.toLong(), upMs)

                val result = SpeedResult(
                    atMs = System.currentTimeMillis(),
                    pingMs = ping,
                    downMbps = down,
                    upMbps = up,
                    outbound = s.outboundFor(
                        "speed.cloudflare.com",
                    ).id,
                )
                latest = result
                SpeedTestStore.add(context, result)
                history = SpeedTestStore.history(context)
                phase = null
            } catch (e: CancellationException) {
                phase = null
                error = "Cancelled. An envelope already sent may " +
                    "still finish on the relay."
                throw e
            } catch (e: Exception) {
                phase = null
                error = "Failed: ${e.message}"
            } finally {
                running = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader(
            "Speed test",
            "Relay throughput via Apps Script envelope. " +
                "System back returns to Utilities.",
        )
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row {
                    Text(
                        "Through the relay",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    InfoButton(
                        "Speed test",
                        "Ping is the median of 3 tiny envelopes " +
                            "to example.com. Download and upload " +
                            "use speed.cloudflare.com through the " +
                            "selected outbound, one envelope each, " +
                            "so numbers include Apps Script and " +
                            "base64 envelope overhead and spend " +
                            "deployment quota (about 5 requests " +
                            "per run). Larger sizes are steadier " +
                            "but slower and closer to Apps Script " +
                            "response limits.",
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(1, 2, 5).forEach { mb ->
                        FilterChip(
                            selected = sizeMb == mb,
                            onClick = { sizeMb = mb },
                            label = { Text("$mb MB") },
                            enabled = !running,
                        )
                    }
                }
                if (running) {
                    OutlinedButton(
                        onClick = { job?.cancel() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Cancel") }
                } else {
                    Button(
                        onClick = { run() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Run speed test") }
                }
                phase?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                error?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                latest?.let { r ->
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Metric(
                            "Ping",
                            r.pingMs?.let { "$it ms" } ?: "-",
                            Modifier.weight(1f),
                        )
                        Metric(
                            "Download",
                            r.downMbps?.let {
                                "%.2f Mbps".format(it)
                            } ?: "-",
                            Modifier.weight(1f),
                        )
                        Metric(
                            "Upload",
                            r.upMbps?.let {
                                "%.2f Mbps".format(it)
                            } ?: "-",
                            Modifier.weight(1f),
                        )
                    }
                    Text(
                        "Outbound: ${r.outbound}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
        }
        if (history.isNotEmpty()) {
            RelayCard {
                Column(
                    Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row {
                        Text(
                            "History",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                SpeedTestStore.clear(context)
                                history = emptyList()
                            },
                        ) { Text("Clear") }
                    }
                    val fmt = remember {
                        SimpleDateFormat(
                            "MM-dd HH:mm", Locale.US,
                        )
                    }
                    history.forEach { r ->
                        Text(
                            "${fmt.format(Date(r.atMs))}  " +
                                "ping ${r.pingMs ?: "-"} ms  " +
                                "down " + (r.downMbps?.let {
                                    "%.2f".format(it)
                                } ?: "-") + "  up " +
                                (r.upMbps?.let {
                                    "%.2f".format(it)
                                } ?: "-") + " Mbps  ${r.outbound}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// Kept for the widget ping path: one envelope, milliseconds.
suspend fun relayPingMs(settings: GNetSettings): Long {
    val relay = ProxyService.core?.relay ?: RelayClient(settings)
    val outbound = settings.outboundFor("example.com")
    val start = System.nanoTime()
    val result = relay.fetch(
        RelayItem(
            url = "https://example.com/?sitra_widget=" +
                System.nanoTime(),
            method = "GET",
            headers = mapOf("User-Agent" to "Sitra ping"),
            body = null,
            contentType = null,
            outbound = outbound.inlineJson ?: outbound.id,
            outboundIsInline = outbound.inlineJson != null,
            immediate = true,
            singleAttempt = true,
            skipBlacklist = true,
        ),
        useCache = false,
    )
    check(result.status in 200..399) { "HTTP ${result.status}" }
    return ((System.nanoTime() - start) / 1_000_000.0).roundToLong()
}
