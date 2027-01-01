package com.gnet.app.features

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.core.UtilityCache
import com.gnet.app.core.UtilityNet
import com.gnet.app.core.UtilityStop
import com.gnet.app.core.utilityTimeLabel
import com.gnet.app.ui.GNetViewModel
import com.gnet.app.ui.GeistMono
import com.gnet.app.ui.RelayCard
import com.gnet.app.ui.SectionLabel
import com.gnet.app.ui.SmallChip
import com.gnet.app.ui.UtilityPageHeader
import com.gnet.app.ui.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.NumberFormat
import java.util.Locale

/**
 * Prices (Utilities -> Prices): crypto, currency and gold from
 * free no-key APIs, following the Use Sitra switch.
 *
 * Sources (verified live 2027-01-01):
 *  - CoinGecko public API: /coins/markets (top 100, 24h change),
 *    /search, /coins/markets?ids= for watchlist coins.
 *  - Binance public market data (data-api.binance.vision):
 *    /api/v3/ticker/24hr — fallback / alternate crypto source.
 *  - Frankfurter (ECB): /v1/latest — major currencies, no IRR/AED.
 *  - TGJU (tgju.org): /v1/market/indicator/summary-table-data/
 *    price_dollar_rl?length=1 — free-market USD in rial, the
 *    headline dollar price (verified live 2027-01-02:
 *    2,938,100 rial). Shown in toman (rial / 10) and rial.
 *  - ExchangeRate-API open endpoint: /v6/latest/USD — fills AED,
 *    AFN, IQD, PKR etc.; its IRR (2,038,031 on 2027-01-02) lags
 *    the free market badly, so it is only the dollar fallback
 *    when TGJU is unreachable, and is labelled as such.
 *  - gold-api.com: /price/XAU and /price/XAG (spot, per troy oz).
 * Everything is disk-cached; stale cache is shown (labelled) when
 * a refresh fails instead of an empty screen.
 */

private const val PRICES_ID = "prices"
private const val CRYPTO_TTL_MS = 5 * 60_000L
private const val CURRENCY_TTL_MS = 6 * 60 * 60_000L
private const val GOLD_TTL_MS = 15 * 60_000L
private const val DOLLAR_TTL_MS = 15 * 60_000L
private const val TROY_OZ_GRAMS = 31.1034768

private data class Coin(
    val id: String,
    val symbol: String,
    val name: String,
    val priceUsd: Double,
    val change24h: Double?,
    val rank: Int?,
)

private data class FxRate(
    val code: String,
    val perUsd: Double,
    val source: String,
)

/** Free-market dollar: [rial] per 1 USD; toman = rial / 10. */
private data class DollarQuote(
    val rial: Double,
    val changePct: Double?,
    val dateLabel: String,
    val source: String,
)

private data class GoldQuote(
    val symbol: String,
    val name: String,
    val priceUsdOz: Double,
)

private object PricesStore {
    private const val PREFS = "sitra_prices"

    /** Watchlist as "id|symbol|name" entries. */
    fun watchlist(context: Context): List<Triple<String, String, String>> {
        val raw = context.getSharedPreferences(
            PREFS, Context.MODE_PRIVATE,
        ).getString("watchlist", null) ?: return DEFAULT_WATCH
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Triple(
                    o.optString("id"), o.optString("symbol"),
                    o.optString("name"),
                )
            }.filter { it.first.isNotBlank() }
        }.getOrDefault(DEFAULT_WATCH)
    }

    fun saveWatchlist(
        context: Context,
        list: List<Triple<String, String, String>>,
    ) {
        val arr = JSONArray()
        list.forEach { (id, symbol, name) ->
            arr.put(
                JSONObject().put("id", id)
                    .put("symbol", symbol).put("name", name),
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("watchlist", arr.toString()).apply()
    }

    private val DEFAULT_WATCH = listOf(
        Triple("bitcoin", "btc", "Bitcoin"),
        Triple("ethereum", "eth", "Ethereum"),
        Triple("tether", "usdt", "Tether"),
        Triple("solana", "sol", "Solana"),
        Triple("toncoin", "ton", "Toncoin"),
    )
}

/** Major currencies shown first; the rest follow alphabetically. */
private val FX_PRIORITY = listOf(
    "IRR", "EUR", "GBP", "AED", "TRY", "CHF", "CNY", "JPY",
    "RUB", "INR", "AFN", "IQD", "PKR", "CAD", "AUD", "SAR",
    "QAR", "KWD",
)

private val FX_NAMES = mapOf(
    "IRR" to "Iranian rial", "EUR" to "Euro",
    "GBP" to "British pound", "AED" to "UAE dirham",
    "TRY" to "Turkish lira", "CHF" to "Swiss franc",
    "CNY" to "Chinese yuan", "JPY" to "Japanese yen",
    "RUB" to "Russian ruble", "INR" to "Indian rupee",
    "AFN" to "Afghan afghani", "IQD" to "Iraqi dinar",
    "PKR" to "Pakistani rupee", "CAD" to "Canadian dollar",
    "AUD" to "Australian dollar", "SAR" to "Saudi riyal",
    "QAR" to "Qatari riyal", "KWD" to "Kuwaiti dinar",
    "USD" to "US dollar",
)

private fun fmtPrice(v: Double): String = when {
    v >= 1000 -> NumberFormat.getNumberInstance(Locale.US)
        .apply { maximumFractionDigits = 0 }.format(v)
    v >= 1 -> "%,.2f".format(Locale.US, v)
    v >= 0.01 -> "%.4f".format(Locale.US, v)
    else -> "%.6f".format(Locale.US, v)
}

private fun fmtRate(v: Double): String = when {
    v >= 10000 -> NumberFormat.getNumberInstance(Locale.US)
        .apply { maximumFractionDigits = 0 }.format(v)
    v >= 100 -> "%,.1f".format(Locale.US, v)
    v >= 1 -> "%.4f".format(Locale.US, v)
    else -> "%.6f".format(Locale.US, v)
}

private val UpColor = Color(0xFF12B76A)
private val DownColor = Color(0xFFF04438)

@Composable
fun PricesScreen(vm: GNetViewModel) {
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val useGnet = settings.useGnetFor(PRICES_ID)

    var tab by remember { mutableStateOf("crypto") }
    var query by remember { mutableStateOf("") }
    var watchOnly by remember { mutableStateOf(false) }
    var cryptoSource by remember { mutableStateOf("coingecko") }
    var coins by remember { mutableStateOf<List<Coin>>(emptyList()) }
    var fx by remember { mutableStateOf<List<FxRate>>(emptyList()) }
    var dollar by remember { mutableStateOf<DollarQuote?>(null) }
    var gold by remember { mutableStateOf<List<GoldQuote>>(emptyList()) }
    var watch by remember {
        mutableStateOf(PricesStore.watchlist(context))
    }
    var searchHits by remember {
        mutableStateOf<List<Triple<String, String, String>>>(
            emptyList(),
        )
    }
    var amountText by remember { mutableStateOf("100") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun irrPerUsd(): Double? = dollar?.rial
        ?: fx.firstOrNull { it.code == "IRR" }?.perUsd

    fun parseMarkets(text: String): List<Coin> {
        val arr = JSONArray(text)
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Coin(
                id = o.optString("id"),
                symbol = o.optString("symbol").uppercase(),
                name = o.optString("name"),
                priceUsd = o.optDouble("current_price", 0.0),
                change24h = if (o.isNull(
                        "price_change_percentage_24h",
                    )
                ) null else o.optDouble(
                    "price_change_percentage_24h",
                ),
                rank = if (o.isNull("market_cap_rank")) null
                    else o.optInt("market_cap_rank"),
            )
        }.filter { it.id.isNotBlank() && it.priceUsd > 0 }
    }

    suspend fun fetchCached(
        key: String,
        ttlMs: Long,
        url: String,
        force: Boolean,
    ): Pair<String, Long> {
        val cached = UtilityCache.read(context, key)
        if (!force && cached != null && cached.fresh(ttlMs)) {
            return cached.text to cached.fetchedAtMs
        }
        return try {
            val r = UtilityNet.get(
                settings, useGnet, PRICES_ID, url,
            ).ok()
            UtilityCache.write(context, key, r.body)
            r.text to System.currentTimeMillis()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (cached != null) {
                status = "Refresh failed (${e.message}); " +
                    "showing cache from " +
                    utilityTimeLabel(cached.fetchedAtMs) + "."
                cached.text to cached.fetchedAtMs
            } else throw e
        }
    }

    suspend fun loadCrypto(force: Boolean) {
        if (cryptoSource == "binance") {
            val symbols = (watch.map { it.second.uppercase() } +
                listOf(
                    "BTC", "ETH", "USDT", "BNB", "SOL", "XRP",
                    "DOGE", "ADA", "TRX", "TON", "LINK", "LTC",
                )).distinct()
                .filter { it != "USDT" }
                .joinToString(",") { "\"${it}USDT\"" }
            val url = "https://data-api.binance.vision" +
                "/api/v3/ticker/24hr?symbols=" +
                URLEncoder.encode("[$symbols]", "UTF-8")
            val (text, at) = fetchCached(
                "prices-binance-$symbols", CRYPTO_TTL_MS, url, force,
            )
            val arr = JSONArray(text)
            coins = List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val sym = o.optString("symbol")
                    .removeSuffix("USDT")
                Coin(
                    id = watch.firstOrNull {
                        it.second.equals(sym, true)
                    }?.first ?: sym.lowercase(),
                    symbol = sym,
                    name = watch.firstOrNull {
                        it.second.equals(sym, true)
                    }?.third ?: sym,
                    priceUsd = o.optString("lastPrice")
                        .toDoubleOrNull() ?: 0.0,
                    change24h = o.optString("priceChangePercent")
                        .toDoubleOrNull(),
                    rank = null,
                )
            }.filter { it.priceUsd > 0 }
                .sortedByDescending { it.priceUsd }
            status = "Binance · " + utilityTimeLabel(at)
            return
        }
        val marketsUrl = "https://api.coingecko.com/api/v3" +
            "/coins/markets?vs_currency=usd" +
            "&order=market_cap_desc&per_page=100&page=1" +
            "&price_change_percentage=24h"
        val (text, at) = fetchCached(
            "prices-coingecko-markets", CRYPTO_TTL_MS,
            marketsUrl, force,
        )
        var list = parseMarkets(text)
        // Watchlist coins outside the top 100 need their own call.
        val missing = watch.map { it.first }
            .filter { id -> list.none { it.id == id } }
        if (missing.isNotEmpty()) {
            runCatching {
                val ids = missing.joinToString(",")
                val (extra, _) = fetchCached(
                    "prices-coingecko-$ids", CRYPTO_TTL_MS,
                    "https://api.coingecko.com/api/v3" +
                        "/coins/markets?vs_currency=usd&ids=$ids" +
                        "&price_change_percentage=24h",
                    force,
                )
                list = list + parseMarkets(extra)
            }
        }
        coins = list
        status = "CoinGecko · " + utilityTimeLabel(at)
    }

    suspend fun loadFx(force: Boolean) {
        val merged = linkedMapOf<String, FxRate>()
        var at = 0L
        // Frankfurter (ECB) first for the majors it covers.
        runCatching {
            val (text, t) = fetchCached(
                "prices-frankfurter", CURRENCY_TTL_MS,
                "https://api.frankfurter.dev/v1/latest?base=USD",
                force,
            )
            at = maxOf(at, t)
            val rates = JSONObject(text).optJSONObject("rates")
            rates?.keys()?.forEach { code ->
                merged[code] = FxRate(
                    code, rates.optDouble(code), "Frankfurter",
                )
            }
        }
        // Open ER-API fills IRR/AED/... Frankfurter lacks.
        val (text, t) = fetchCached(
            "prices-erapi", CURRENCY_TTL_MS,
            "https://open.er-api.com/v6/latest/USD", force,
        )
        at = maxOf(at, t)
        val rates = JSONObject(text).optJSONObject("rates")
        rates?.keys()?.forEach { code ->
            if (code !in merged && code != "USD") {
                merged[code] = FxRate(
                    code, rates.optDouble(code), "ExchangeRate-API",
                )
            }
        }
        // Free-market TGJU dollar beats er-api's stale IRR.
        dollar?.let {
            merged["IRR"] = FxRate("IRR", it.rial, "TGJU")
        }
        fx = merged.values.filter { it.perUsd > 0 }.sortedWith(
            compareBy(
                { r ->
                    FX_PRIORITY.indexOf(r.code)
                        .let { if (it < 0) 999 else it }
                },
                { it.code },
            ),
        )
        status = "Currency · " + utilityTimeLabel(at)
    }

    suspend fun loadDollar(force: Boolean) {
        // TGJU free-market dollar (rial). Row shape:
        // [price, low, high, open, change, "pct%", date, jalali]
        // with HTML spans around change/pct.
        val (text, _) = fetchCached(
            "prices-tgju-dollar", DOLLAR_TTL_MS,
            "https://api.tgju.org/v1/market/indicator/" +
                "summary-table-data/price_dollar_rl?length=1",
            force,
        )
        val row = JSONObject(text).optJSONArray("data")
            ?.optJSONArray(0)
            ?: throw IllegalStateException("TGJU: no data row")
        val rial = row.optString(0).replace(",", "")
            .toDoubleOrNull()
            ?: throw IllegalStateException("TGJU: bad price")
        val pct = row.optString(5)
            .replace(Regex("<[^>]+>"), "").replace("%", "")
            .trim().toDoubleOrNull()
        // Sign lives in the span class ("high"/"low") when the
        // number itself is unsigned.
        val signedPct = when {
            pct == null -> null
            row.optString(5).contains("low") && pct > 0 -> -pct
            else -> pct
        }
        dollar = DollarQuote(
            rial = rial,
            changePct = signedPct,
            dateLabel = row.optString(6),
            source = "TGJU (tgju.org)",
        )
    }

    suspend fun loadGold(force: Boolean) {
        val out = mutableListOf<GoldQuote>()
        var at = 0L
        for ((sym, name) in listOf(
            "XAU" to "Gold", "XAG" to "Silver",
        )) {
            val (text, t) = fetchCached(
                "prices-gold-$sym", GOLD_TTL_MS,
                "https://api.gold-api.com/price/$sym", force,
            )
            at = maxOf(at, t)
            val price = JSONObject(text).optDouble("price", 0.0)
            if (price > 0) out.add(GoldQuote(sym, name, price))
        }
        // Tokenised gold cross-check via CoinGecko.
        runCatching {
            val (text, _) = fetchCached(
                "prices-gold-tokens", GOLD_TTL_MS,
                "https://api.coingecko.com/api/v3/coins/markets" +
                    "?vs_currency=usd&ids=tether-gold,pax-gold",
                force,
            )
            parseMarkets(text).forEach { c ->
                out.add(
                    GoldQuote(
                        c.symbol, c.name + " (token)",
                        c.priceUsd,
                    ),
                )
            }
        }
        gold = out
        status = "Gold · " + utilityTimeLabel(at)
    }

    fun load(force: Boolean) {
        UtilityStop.resume(PRICES_ID)
        job?.cancel()
        busy = true
        job = scope.launch {
            try {
                // Dollar hero + IRR override on every tab; a TGJU
                // failure falls back to er-api IRR in loadFx.
                runCatching { loadDollar(force) }
                when (tab) {
                    "currency" -> loadFx(force)
                    "gold" -> {
                        if (fx.isEmpty()) {
                            runCatching { loadFx(force) }
                        }
                        loadGold(force)
                    }
                    else -> loadCrypto(force)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(tab, cryptoSource, useGnet) { load(false) }

    fun toggleWatch(coin: Coin) {
        val exists = watch.any { it.first == coin.id }
        watch = if (exists) {
            watch.filter { it.first != coin.id }
        } else {
            watch + Triple(
                coin.id, coin.symbol.lowercase(), coin.name,
            )
        }
        PricesStore.saveWatchlist(context, watch)
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader(
            title = t("Prices"),
            info = "Dollar: TGJU free-market price in toman " +
                "and rial (1 toman = 10 rial); ExchangeRate-API " +
                "IRR is only a labelled fallback. Crypto " +
                "(CoinGecko, or Binance public data), currency " +
                "(Frankfurter/ECB plus ExchangeRate-API) and " +
                "gold/silver spot (gold-api.com). Free, no API " +
                "key. Use Sitra on routes requests through the " +
                "relay and selected outbound; off is direct. " +
                "Results are cached on the device and stale " +
                "cache is shown if a refresh fails.",
        ) {
            IconButton(
                onClick = { load(true) },
                enabled = !busy,
            ) {
                Icon(
                    Icons.Outlined.Refresh,
                    contentDescription = "Refresh prices",
                )
            }
        }
        // Dollar hero: always visible, whatever the tab.
        RelayCard {
            Column(
                Modifier.fillMaxWidth().padding(
                    horizontal = 16.dp, vertical = 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        t("US dollar (free market)"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    SmallChip("USD/IRR")
                }
                val d = dollar
                val fallbackIrr = fx.firstOrNull {
                    it.code == "IRR"
                }?.perUsd
                when {
                    d != null -> {
                        Text(
                            fmtRate(d.rial / 10) + " " +
                                t("toman"),
                            style = MaterialTheme.typography
                                .headlineSmall.copy(
                                    fontFamily = GeistMono,
                                ),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "1 USD = " + fmtRate(d.rial) + " " +
                                t("rial") + " (IRR)" +
                                (d.changePct?.let { pct ->
                                    " · " +
                                        (if (pct >= 0) "+" else "") +
                                        "%.2f%%".format(
                                            Locale.US, pct,
                                        )
                                } ?: ""),
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        Text(
                            t("Source") + ": " + d.source +
                                if (d.dateLabel.isNotBlank()) {
                                    " · " + d.dateLabel
                                } else "",
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    fallbackIrr != null -> {
                        Text(
                            fmtRate(fallbackIrr / 10) + " " +
                                t("toman"),
                            style = MaterialTheme.typography
                                .headlineSmall.copy(
                                    fontFamily = GeistMono,
                                ),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "1 USD = " + fmtRate(fallbackIrr) +
                                " " + t("rial") + " (IRR) · " +
                                t("Source") +
                                ": ExchangeRate-API " +
                                "(TGJU unreachable; may lag " +
                                "the free market)",
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    else -> Text(
                        if (busy) "…" else "—",
                        style = MaterialTheme.typography
                            .headlineSmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "crypto" to "Crypto",
                "currency" to "Currency",
                "gold" to "Gold",
            ).forEach { (id, label) ->
                FilterChip(
                    selected = tab == id,
                    onClick = { tab = id },
                    label = { Text(t(label)) },
                )
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(t("Search")) },
            leadingIcon = {
                Icon(Icons.Outlined.Search, contentDescription = null)
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        status?.let {
            Text(
                it + if (busy) " · loading…" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        when (tab) {
            "crypto" -> {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = watchOnly,
                        onClick = { watchOnly = !watchOnly },
                        label = { Text(t("Watchlist")) },
                    )
                    FilterChip(
                        selected = cryptoSource == "coingecko",
                        onClick = { cryptoSource = "coingecko" },
                        label = { Text("CoinGecko") },
                    )
                    FilterChip(
                        selected = cryptoSource == "binance",
                        onClick = { cryptoSource = "binance" },
                        label = { Text("Binance") },
                    )
                }
                val q = query.trim().lowercase()
                val shown = coins.filter { coin ->
                    (!watchOnly ||
                        watch.any { it.first == coin.id }) &&
                        (q.isBlank() ||
                            coin.name.lowercase().contains(q) ||
                            coin.symbol.lowercase().contains(q))
                }.sortedWith(
                    compareByDescending<Coin> { coin ->
                        watch.any { it.first == coin.id }
                    }.thenBy { it.rank ?: Int.MAX_VALUE },
                )
                if (shown.isEmpty() && !busy) {
                    Text(
                        "No coins to show. Refresh, or search " +
                            "online below to add one.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                shown.forEach { coin ->
                    val starred = watch.any { it.first == coin.id }
                    RelayCard {
                        Row(
                            Modifier.fillMaxWidth().padding(
                                horizontal = 16.dp, vertical = 10.dp,
                            ),
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    coin.name,
                                    style = MaterialTheme.typography
                                        .titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    coin.symbol +
                                        (coin.rank?.let {
                                            " · #$it"
                                        } ?: ""),
                                    style = MaterialTheme.typography
                                        .bodySmall.copy(
                                            fontFamily = GeistMono,
                                        ),
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                            Column(
                                horizontalAlignment =
                                    Alignment.End,
                            ) {
                                Text(
                                    "$" + fmtPrice(coin.priceUsd),
                                    style = MaterialTheme.typography
                                        .titleSmall.copy(
                                            fontFamily = GeistMono,
                                        ),
                                )
                                coin.change24h?.let { ch ->
                                    Text(
                                        (if (ch >= 0) "+" else "") +
                                            "%.2f%%".format(
                                                Locale.US, ch,
                                            ) + " 24h",
                                        style = MaterialTheme
                                            .typography.bodySmall
                                            .copy(
                                                fontFamily =
                                                    GeistMono,
                                            ),
                                        color = if (ch >= 0) {
                                            UpColor
                                        } else DownColor,
                                    )
                                }
                                irrPerUsd()?.let { irr ->
                                    Text(
                                        fmtRate(
                                            coin.priceUsd * irr / 10,
                                        ) + " toman",
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { toggleWatch(coin) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    if (starred) {
                                        Icons.Outlined.Star
                                    } else {
                                        Icons.Outlined.StarBorder
                                    },
                                    contentDescription = if (starred) {
                                        "Remove ${coin.name} " +
                                            "from watchlist"
                                    } else {
                                        "Add ${coin.name} " +
                                            "to watchlist"
                                    },
                                    tint = if (starred) {
                                        MaterialTheme.colorScheme
                                            .primary
                                    } else {
                                        MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                }
                if (query.isNotBlank()) {
                    Button(
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    val url =
                                        "https://api.coingecko.com" +
                                            "/api/v3/search?query=" +
                                            URLEncoder.encode(
                                                query.trim(), "UTF-8",
                                            )
                                    val r = UtilityNet.get(
                                        settings, useGnet,
                                        PRICES_ID, url,
                                    ).ok()
                                    val arr = JSONObject(r.text)
                                        .optJSONArray("coins")
                                        ?: JSONArray()
                                    searchHits = List(
                                        minOf(arr.length(), 15),
                                    ) { i ->
                                        val o = arr.getJSONObject(i)
                                        Triple(
                                            o.optString("id"),
                                            o.optString("symbol")
                                                .lowercase(),
                                            o.optString("name"),
                                        )
                                    }
                                    if (searchHits.isEmpty()) {
                                        status =
                                            "No online matches."
                                    }
                                } catch (e: Exception) {
                                    if (e is CancellationException) {
                                        throw e
                                    }
                                    status = "Search failed: " +
                                        e.message
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Search CoinGecko for \"$query\"")
                    }
                    searchHits.forEach { hit ->
                        val starred =
                            watch.any { it.first == hit.first }
                        RelayCard {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        watch = if (starred) {
                                            watch.filter {
                                                it.first != hit.first
                                            }
                                        } else watch + hit
                                        PricesStore.saveWatchlist(
                                            context, watch,
                                        )
                                        if (!starred) load(true)
                                    }
                                    .padding(
                                        horizontal = 16.dp,
                                        vertical = 12.dp,
                                    ),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        hit.third,
                                        style = MaterialTheme
                                            .typography.titleSmall,
                                    )
                                    Text(
                                        hit.second.uppercase(),
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                                SmallChip(
                                    if (starred) {
                                        "Watching"
                                    } else "Add",
                                )
                            }
                        }
                    }
                }
            }
            "currency" -> {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text(t("Amount in USD")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val amount = amountText.toDoubleOrNull() ?: 1.0
                val q = query.trim().lowercase()
                val shown = fx.filter { r ->
                    q.isBlank() ||
                        r.code.lowercase().contains(q) ||
                        (FX_NAMES[r.code] ?: "")
                            .lowercase().contains(q)
                }
                if (shown.isEmpty() && !busy) {
                    Text(
                        "No rates loaded yet. Tap refresh.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                shown.forEach { rate ->
                    RelayCard {
                        Row(
                            Modifier.fillMaxWidth().padding(
                                horizontal = 16.dp, vertical = 10.dp,
                            ),
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    rate.code,
                                    style = MaterialTheme.typography
                                        .titleSmall.copy(
                                            fontFamily = GeistMono,
                                        ),
                                )
                                Text(
                                    (FX_NAMES[rate.code]
                                        ?: rate.source) +
                                        if (rate.code == "IRR") {
                                            " · " + rate.source
                                        } else "",
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Column(
                                horizontalAlignment =
                                    Alignment.End,
                            ) {
                                Text(
                                    fmtRate(amount * rate.perUsd) +
                                        " " + rate.code,
                                    style = MaterialTheme.typography
                                        .titleSmall.copy(
                                            fontFamily = GeistMono,
                                        ),
                                )
                                Text(
                                    "1 USD = " +
                                        fmtRate(rate.perUsd) +
                                        if (rate.code == "IRR") {
                                            " (" + fmtRate(
                                                rate.perUsd / 10,
                                            ) + " toman)"
                                        } else "",
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            else -> {
                val irr = irrPerUsd()
                if (gold.isEmpty() && !busy) {
                    Text(
                        "No gold quote loaded yet. Tap refresh.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                gold.forEach { quote ->
                    val gramUsd = quote.priceUsdOz / TROY_OZ_GRAMS
                    RelayCard {
                        Column(
                            Modifier.fillMaxWidth().padding(
                                horizontal = 16.dp, vertical = 12.dp,
                            ),
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment =
                                    Alignment.CenterVertically,
                            ) {
                                Text(
                                    quote.name,
                                    style = MaterialTheme.typography
                                        .titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                SmallChip(quote.symbol)
                            }
                            Text(
                                "$" + fmtPrice(quote.priceUsdOz) +
                                    " / troy oz",
                                style = MaterialTheme.typography
                                    .titleSmall.copy(
                                        fontFamily = GeistMono,
                                    ),
                            )
                            Text(
                                "$" + fmtPrice(gramUsd) +
                                    " / gram (24k)" +
                                    if (quote.symbol == "XAU") {
                                        " · $" + fmtPrice(
                                            gramUsd * 18.0 / 24.0,
                                        ) + " / gram (18k)"
                                    } else "",
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                            if (irr != null) {
                                Text(
                                    fmtRate(
                                        gramUsd * irr / 10,
                                    ) + " toman / gram (24k)" +
                                        if (quote.symbol == "XAU") {
                                            " · " + fmtRate(
                                                gramUsd * 18.0 / 24.0 *
                                                    irr / 10,
                                            ) + " toman / gram (18k)"
                                        } else "",
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                SectionLabel(t("Sources"))
                Text(
                    "Spot: gold-api.com. Tokenised gold " +
                        "(XAUT/PAXG) via CoinGecko as a " +
                        "cross-check. Toman figures use the " +
                        "free-market USD/IRR rate from the " +
                        "Currency tab" +
                        if (irr == null) {
                            " (not loaded yet)."
                        } else ".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
