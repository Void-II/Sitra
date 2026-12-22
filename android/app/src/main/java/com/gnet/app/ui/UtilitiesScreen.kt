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
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Utilities sub-pages. Browser/GitHub/Email are inactive
 *  placeholders for now (listed, not openable). */
enum class UtilityPage(val label: String) {
    LIST("Utilities"),
    DOWNLOADER("Downloader"),
    TELEGRAM("Telegram"),
    CLOUDFLARE("Cloudflare"),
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
        "browser", "Browser", Icons.Outlined.Language, null,
        "Coming soon. A built-in browser over the relay.",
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
            "when Use G-net is off. Multiple accounts supported.",
    ),
    UtilityEntry(
        "cloudflare", "Cloudflare", Icons.Outlined.Cloud,
        UtilityPage.CLOUDFLARE,
        "Manage Workers, KV, D1, bindings, secrets and domains " +
            "with saved API tokens. Multiple accounts supported.",
    ),
    UtilityEntry(
        "github", "GitHub", Icons.Outlined.Code, null,
        "Coming soon. Repository and Actions management.",
    ),
    UtilityEntry(
        "email", "Email", Icons.Outlined.Email, null,
        "Coming soon. Mail over the relay.",
    ),
)

/**
 * Utilities tab: section list, each opening its page. Every utility
 * has a persisted "Use G-net" switch: on routes its network calls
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
    when (page) {
        UtilityPage.LIST -> Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PageHeader(
                "Utilities",
                "Tools that can ride the G-net relay. Each has a " +
                    "Use G-net switch: on sends its traffic " +
                    "through the relay and selected outbound, " +
                    "off connects directly from the app.",
            )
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
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.label,
                                style = MaterialTheme.typography
                                    .titleMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (entry.page == null) {
                                Text(
                                    "Coming soon",
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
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
                                    vm.update {
                                        it.copy(
                                            utilityUseGnet =
                                                it.utilityUseGnet +
                                                    (entry.id to value),
                                        )
                                    }
                                },
                                enabled = entry.page != null,
                            )
                            Text(
                                "Use G-net",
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
        UtilityPage.DOWNLOADER -> UtilitySubPage(
            title = "Downloader",
            onBack = { onPage(UtilityPage.LIST) },
        ) { DownloaderScreen(settings) }
        UtilityPage.TELEGRAM -> UtilitySubPage(
            title = "Telegram",
            onBack = { onPage(UtilityPage.LIST) },
        ) { TelegramScreen(vm) }
        UtilityPage.CLOUDFLARE -> CloudflareScreen(vm) {
            onPage(UtilityPage.LIST)
        }
    }
}

/** Back header wrapper for utility pages that have their own
 *  internal header (Downloader/Telegram). */
@Composable
private fun UtilitySubPage(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Outlined.ArrowBack, "Back to Utilities")
            }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(Modifier.weight(1f)) { content() }
    }
}
