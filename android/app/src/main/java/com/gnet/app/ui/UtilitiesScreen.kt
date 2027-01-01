package com.gnet.app.ui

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
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CrisisAlert
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.core.EmailControl
import com.gnet.app.core.UtilityStop
import com.gnet.app.core.GitHubControl
import com.gnet.app.data.LogStore
import com.gnet.app.data.SettingsStore
import com.gnet.app.download.DownloadManager
import com.gnet.app.features.AppLockStore
import com.gnet.app.features.MahsaScreen
import com.gnet.app.features.PricesScreen
import com.gnet.app.features.RssScreen
import com.gnet.app.features.QrShareScreen
import com.gnet.app.features.SpeedTestScreen
import com.gnet.app.features.UtilityLockGate
import com.gnet.app.telegram.TelegramManager
import kotlinx.coroutines.launch

/** Utilities sub-pages. */
enum class UtilityPage(val label: String) {
    LIST("Utilities"),
    BROWSER("Browser"),
    DOWNLOADER("Downloader"),
    TELEGRAM("Telegram"),
    CLOUDFLARE("Cloudflare"),
    AI("AI"),
    EMAIL("Email"),
    GITHUB("GitHub"),
    SPEEDTEST("Speed test"),
    QR("QR share"),
    PRICES("Prices"),
    RSS("RSS"),
    MAHSA("Mahsa Alert"),
}

private data class UtilityEntry(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val page: UtilityPage?,
    val info: String,
)

private val UTILITIES = listOf(
    UtilityEntry(
        "browser", "Browser", Icons.Outlined.Language,
        UtilityPage.BROWSER,
        "Complete simple browser: tabs, homepage search, " +
            "request builder and API tools. Use Sitra on routes " +
            "it through the local proxy and relay (no CA needed); " +
            "off is direct.",
    ),
    UtilityEntry(
        "downloader", "Downloader", Icons.Outlined.Download,
        UtilityPage.DOWNLOADER,
        "Range-relay downloads and the GitHub Actions + Drive " +
            "pipeline.",
    ),
    UtilityEntry(
        "telegram", "Telegram", Icons.Outlined.Send,
        UtilityPage.TELEGRAM,
        "Telegram client (Telethon) over the relay, or direct " +
            "when Use Sitra is off. Multiple accounts supported.",
    ),
    UtilityEntry(
        "cloudflare", "Cloudflare", Icons.Outlined.Cloud,
        UtilityPage.CLOUDFLARE,
        "Manage Workers, KV, D1, bindings, secrets and domains " +
            "with saved API tokens. Multiple accounts supported.",
    ),
    UtilityEntry(
        "ai", "AI", Icons.Outlined.AutoAwesome,
        UtilityPage.AI,
        "Chat with Cloudflare Workers AI models using the active " +
            "Cloudflare account. Follows its own Use Sitra switch.",
    ),
    UtilityEntry(
        "github", "GitHub", Icons.Outlined.Code,
        UtilityPage.GITHUB,
        "Full GitHub control: repos, files, issues, pull " +
            "requests, Actions, variables, secrets, explorer, " +
            "gists and notifications with a personal access " +
            "token. Multiple accounts supported.",
    ),
    UtilityEntry(
        "email", "Email", Icons.Outlined.Email,
        UtilityPage.EMAIL,
        "Gmail through your own Apps Script (GmailApp bridge in " +
            "Code.gs), one deployment per account. Use Sitra on " +
            "routes it through the relay and selected outbound; " +
            "off is direct HTTPS.",
    ),
    UtilityEntry(
        "speedtest", "Speed test", Icons.Outlined.Speed,
        UtilityPage.SPEEDTEST,
        "Relay throughput: ping, download and upload timed " +
            "through the Apps Script envelope, with history.",
    ),
    UtilityEntry(
        "prices", "Prices", Icons.Outlined.ShowChart,
        UtilityPage.PRICES,
        "Crypto, currency and gold from free no-key APIs " +
            "(CoinGecko/Binance, Frankfurter, gold-api). " +
            "Watchlist, search and on-device cache.",
    ),
    UtilityEntry(
        "rss", "RSS", Icons.Outlined.RssFeed,
        UtilityPage.RSS,
        "Persian feeds by default (BBC Persian, Iran " +
            "International, VOA Persian); add or remove any " +
            "RSS/Atom feed. Articles cached on device.",
    ),
    UtilityEntry(
        "mahsa", "Mahsa Alert", Icons.Outlined.CrisisAlert,
        UtilityPage.MAHSA,
        "Mahsa Alert open GeoJSON layers (CC BY 4.0): " +
            "browse, search and filter places by layer, " +
            "cached on device.",
    ),
    UtilityEntry(
        "qr", "QR share", Icons.Outlined.QrCode,
        UtilityPage.QR,
        "Share or scan an Apps Script deployment (name, URL, " +
            "auth key) as a QR code.",
    ),
)

/**
 * Utilities tab: section list, each opening its page. Every utility
 * has a persisted "Use Sitra" switch: on routes its network calls
 * through the relay envelope, off connects directly from the app
 * (applied by Cloudflare and Telegram; stored for the rest).
 */
@Composable
fun UtilitiesScreen(
    vm: GNetViewModel,
    page: UtilityPage,
    onPage: (UtilityPage) -> Unit,
) {
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { SettingsStore(context) }
    // Stop signals: AI generation is cancelled through this token
    // (AiScreen observes it); the other utilities stop directly.
    var aiStopToken by remember { mutableIntStateOf(0) }
    var stopNotice by remember { mutableStateOf<String?>(null) }
    fun stopUtility(entry: UtilityEntry) {
        stopNotice = when (entry.id) {
            "telegram" -> {
                TelegramManager.stopClient()
                "Telegram stop requested."
            }
            "downloader" -> {
                val active = DownloadManager.jobs.value
                    .filter { it.isActive }
                active.forEach { DownloadManager.pause(it.id) }
                if (active.isEmpty()) {
                    "Downloader: no active jobs."
                } else {
                    "Downloader: paused ${active.size} job(s)."
                }
            }
            "cloudflare" -> {
                // No cancellable job handle: in-flight API calls
                // finish on their own; nothing new is started.
                LogStore.log(
                    "cloudflare",
                    "Stop requested from Utilities; in-flight " +
                        "requests are not cancelled.",
                )
                "Cloudflare: in-flight requests finish on " +
                    "their own."
            }
            "browser" -> { BrowserControl.stop?.invoke(); "Browser loading stopped." }
            "ai" -> {
                aiStopToken++
                "AI generation stop requested."
            }
            "email" -> {
                EmailControl.stop()
                "Email sync stopped."
            }
            "github" -> {
                GitHubControl.stop()
                "GitHub activity stopped."
            }
            "prices", "rss", "mahsa" -> {
                UtilityStop.stop(entry.id)
                "${entry.label} stopped. Refresh resumes."
            }
            else -> null
        }
    }
    when (page) {
        UtilityPage.LIST -> Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // No in-page header: the top bar already shows
            // "Sitra \u25CF Utilities".
            Spacer(Modifier.height(4.dp))
            stopNotice?.let { notice ->
                RelayCard {
                    Text(
                        notice,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.padding(
                            horizontal = 18.dp, vertical = 12.dp,
                        ),
                    )
                }
            }
            UTILITIES.forEach { entry ->
                RelayCard {
                    Row(
                        Modifier.fillMaxWidth()
                            .then(
                                if (entry.page != null) {
                                    Modifier.clickable {
                                        onPage(entry.page)
                                    }
                                } else Modifier,
                            )
                            .padding(
                                horizontal = 18.dp, vertical = 14.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        IconCircle(entry.icon)
                        if (entry.id in AppLockStore
                                .config(context).lockedUtilities
                        ) {
                            Icon(
                                Icons.Outlined.Lock,
                                contentDescription =
                                    "${entry.label} is locked",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                t(entry.label),
                                style = MaterialTheme.typography
                                    .titleMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (entry.page == null) {
                                Text(
                                    t("Coming soon"),
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = { stopUtility(entry) },
                            enabled = entry.page != null,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Filled.Stop,
                                contentDescription =
                                    "Stop ${entry.label}",
                                modifier = Modifier.size(18.dp),
                                tint = if (entry.page != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme
                                        .outlineVariant
                                },
                            )
                        }
                        InfoButton(entry.label, entry.info)
                        Column(
                            horizontalAlignment =
                                Alignment.CenterHorizontally,
                        ) {
                            Switch(
                                checked = settings
                                    .useGnetFor(entry.id),
                                onCheckedChange = { value ->
                                    // Optimistic UI state, plus an
                                    // immediate atomic write of just
                                    // this switch: the debounced
                                    // whole-settings save alone let
                                    // stale snapshots flip it back
                                    // on (see SettingsStore).
                                    vm.update {
                                        it.copy(
                                            utilityUseGnet =
                                                it.utilityUseGnet +
                                                    (entry.id to value),
                                        )
                                    }
                                    scope.launch {
                                        runCatching {
                                            store.setUtilityUseGnet(
                                                entry.id, value,
                                            )
                                        }
                                    }
                                },
                                enabled = entry.page != null,
                            )
                            Text(
                                t("Use Sitra"),
                                style = MaterialTheme.typography
                                    .labelSmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        // No wrapper header/back button here: each utility page
        // renders one Cloudflare-style header itself, and system
        // back steps one level up via App.kt's stack handler.
        UtilityPage.BROWSER -> UtilityLockGate("browser") {
            BrowserScreen(vm) { onPage(UtilityPage.LIST) }
        }
        UtilityPage.DOWNLOADER -> UtilityLockGate("downloader") {
            DownloaderScreen(settings)
        }
        UtilityPage.TELEGRAM -> UtilityLockGate("telegram") {
            // Chat UI does its own bidi; keep it LTR in fa mode.
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                TelegramScreen(vm)
            }
        }
        UtilityPage.CLOUDFLARE -> UtilityLockGate("cloudflare") {
            CloudflareScreen(vm) { onPage(UtilityPage.LIST) }
        }
        UtilityPage.AI -> UtilityLockGate("ai") {
            AiScreen(
                vm = vm,
                stopToken = aiStopToken,
                onOpenCloudflare = {
                    onPage(UtilityPage.CLOUDFLARE)
                },
            )
        }
        UtilityPage.EMAIL -> UtilityLockGate("email") {
            EmailScreen(vm)
        }
        UtilityPage.GITHUB -> UtilityLockGate("github") {
            GitHubScreen(vm)
        }
        UtilityPage.SPEEDTEST -> UtilityLockGate("speedtest") {
            SpeedTestScreen(vm) { onPage(UtilityPage.LIST) }
        }
        UtilityPage.QR -> UtilityLockGate("qr") {
            QrShareScreen(vm)
        }
        UtilityPage.PRICES -> UtilityLockGate("prices") {
            PricesScreen(vm)
        }
        UtilityPage.RSS -> UtilityLockGate("rss") {
            RssScreen(vm)
        }
        UtilityPage.MAHSA -> UtilityLockGate("mahsa") {
            MahsaScreen(vm)
        }
    }
}
