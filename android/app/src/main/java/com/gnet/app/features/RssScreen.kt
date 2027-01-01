package com.gnet.app.features

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Xml
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.gnet.app.core.UtilityCache
import com.gnet.app.core.UtilityNet
import com.gnet.app.core.UtilityStop
import com.gnet.app.core.utilityTimeLabel
import com.gnet.app.ui.GNetViewModel
import com.gnet.app.ui.RelayCard
import com.gnet.app.ui.SectionLabel
import com.gnet.app.ui.SmallChip
import com.gnet.app.ui.t
import com.gnet.app.ui.UtilityPageHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * RSS reader (Utilities -> RSS). Persian defaults, add/remove
 * feeds, article list + reader, disk cache, Use Sitra switch.
 *
 * Default feed URLs (fetched live 2027-01-02, all HTTP 200
 * RSS 2.0 with fresh items):
 *  - BBC Persian: https://feeds.bbci.co.uk/persian/rss.xml
 *  - Iran International: https://www.iranintl.com/feed
 *    (the /rss path serves HTML, not a feed).
 *  - VOA Persian (top stories, from ir.voanews.com/rssfeeds):
 *    https://ir.voanews.com/api/zbtpil-vomx-tpeqiyp
 * ISNA/Zoomit/Varzesh3 were the pre-1.0 defaults and are
 * migrated out of saved lists (see RssStore). No Euronews.
 * RSS 2.0 and Atom are both parsed.
 */

private const val RSS_ID = "rss"
private const val FEED_TTL_MS = 30 * 60_000L

private data class Feed(val name: String, val url: String)

private data class Article(
    val feedName: String,
    val title: String,
    val link: String,
    val publishedMs: Long,
    val summary: String,
    val body: String,
)

private val DEFAULT_FEEDS = listOf(
    Feed("BBC Persian", "https://feeds.bbci.co.uk/persian/rss.xml"),
    Feed("Iran International", "https://www.iranintl.com/feed"),
    Feed(
        "VOA Persian",
        "https://ir.voanews.com/api/zbtpil-vomx-tpeqiyp",
    ),
)

/** Pre-1.0 default URLs, removed from saved lists on migration.
 *  A user-added feed with one of these exact URLs is treated as
 *  the old default (it can be re-added after migration). */
private val LEGACY_DEFAULT_URLS = setOf(
    "https://www.isna.ir/rss",
    "https://www.zoomit.ir/feed/",
    "https://www.varzesh3.ir/rss/all",
    "https://www.varzesh3.com/rss/all",
)

private object RssStore {
    private const val PREFS = "sitra_rss"

    fun feeds(context: Context): List<Feed> {
        val prefs = context.getSharedPreferences(
            PREFS, Context.MODE_PRIVATE,
        )
        val raw = prefs.getString("feeds", null)
            ?: return DEFAULT_FEEDS
        val saved = runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Feed(o.optString("name"), o.optString("url"))
            }.filter { it.url.isNotBlank() }
        }.getOrDefault(DEFAULT_FEEDS)
        // v1.0 migration (once): drop the old ISNA/Zoomit/
        // Varzesh3 defaults and add any missing new defaults.
        // Custom feeds and their order are kept.
        if (prefs.getBoolean("defaultsV2", false)) return saved
        val kept = saved.filter { it.url !in LEGACY_DEFAULT_URLS }
        val migrated = kept + DEFAULT_FEEDS.filter { d ->
            kept.none { it.url == d.url }
        }
        save(context, migrated)
        prefs.edit().putBoolean("defaultsV2", true).apply()
        return migrated
    }

    fun save(context: Context, feeds: List<Feed>) {
        val arr = JSONArray()
        feeds.forEach { f ->
            arr.put(
                JSONObject().put("name", f.name)
                    .put("url", f.url),
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("feeds", arr.toString()).apply()
    }
}

private fun stripHtml(html: String): String {
    var text = html
        .replace(Regex("(?is)<br\\s*/?>"), "\n")
        .replace(Regex("(?is)</p>"), "\n\n")
        .replace(Regex("(?is)<[^>]+>"), " ")
    text = text
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace(Regex("&#(\\d+);")) { m ->
            m.groupValues[1].toIntOrNull()
                ?.let { it.toChar().toString() } ?: ""
        }
    return text.lines()
        .map { it.replace(Regex("[ \\t]+"), " ").trim() }
        .joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

private fun parseDateMs(raw: String): Long {
    val value = raw.trim()
    if (value.isBlank()) return 0L
    val patterns = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z",
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
    )
    for (pattern in patterns) {
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.US).parse(value)?.time
        }.getOrNull()
        if (parsed != null && parsed > 0) return parsed
    }
    return 0L
}

/** RSS 2.0 (<item>) and Atom (<entry>) in one tolerant pass. */
private fun parseFeed(feedName: String, xml: String): List<Article> {
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
    parser.setInput(StringReader(xml))
    val articles = mutableListOf<Article>()
    var inItem = false
    var title = ""
    var link = ""
    var date = ""
    var description = ""
    var content = ""
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> {
                val name = parser.name.lowercase()
                if (name == "item" || name == "entry") {
                    inItem = true
                    title = ""; link = ""; date = ""
                    description = ""; content = ""
                } else if (inItem) {
                    when (name) {
                        "title" -> title =
                            parser.nextText().trim()
                        "link" -> {
                            val href = parser.getAttributeValue(
                                null, "href",
                            )
                            val rel = parser.getAttributeValue(
                                null, "rel",
                            )
                            if (!href.isNullOrBlank()) {
                                // Atom: prefer rel=alternate
                                // over rel=self.
                                if (rel == null ||
                                    rel == "alternate" ||
                                    link.isBlank()
                                ) {
                                    if (rel != "self" ||
                                        link.isBlank()
                                    ) link = href.trim()
                                }
                            } else {
                                link = parser.nextText().trim()
                            }
                        }
                        "pubdate", "published", "updated",
                        "dc:date" -> date =
                            parser.nextText().trim()
                        "description", "summary" -> description =
                            parser.nextText()
                        "content:encoded", "content" -> content =
                            parser.nextText()
                    }
                }
            }
            XmlPullParser.END_TAG -> {
                val name = parser.name.lowercase()
                if ((name == "item" || name == "entry") && inItem) {
                    inItem = false
                    if (title.isNotBlank()) {
                        val bodyText = stripHtml(
                            content.ifBlank { description },
                        )
                        articles.add(
                            Article(
                                feedName = feedName,
                                title = stripHtml(title),
                                link = link,
                                publishedMs = parseDateMs(date),
                                summary = stripHtml(description)
                                    .ifBlank { bodyText },
                                body = bodyText,
                            ),
                        )
                    }
                }
            }
        }
        event = parser.next()
    }
    return articles
}

private fun isRtlText(text: String): Boolean =
    text.any { it.code in 0x0590..0x08FF }

@Composable
fun RssScreen(vm: GNetViewModel) {
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val useGnet = settings.useGnetFor(RSS_ID)

    var feeds by remember { mutableStateOf(RssStore.feeds(context)) }
    var selected by remember { mutableStateOf<String?>(null) }
    var articles by remember {
        mutableStateOf<List<Article>>(emptyList())
    }
    var open by remember { mutableStateOf<Article?>(null) }
    var managing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    // Back steps one level: reader/manage -> list -> utilities.
    BackHandler(enabled = open != null || managing) {
        if (open != null) open = null else managing = false
    }

    suspend fun fetchFeed(
        feed: Feed,
        force: Boolean,
    ): List<Article> {
        val key = "rss-" + feed.url
        val cached = UtilityCache.read(context, key)
        if (!force && cached != null &&
            cached.fresh(FEED_TTL_MS)
        ) {
            return parseFeed(feed.name, cached.text)
        }
        return try {
            val r = UtilityNet.get(
                settings, useGnet, RSS_ID, feed.url,
                accept = "application/rss+xml, " +
                    "application/atom+xml, application/xml, " +
                    "text/xml, */*",
            ).ok()
            val parsed = parseFeed(feed.name, r.text)
            if (parsed.isEmpty()) {
                throw IllegalStateException(
                    "No articles in feed (not RSS/Atom?)",
                )
            }
            UtilityCache.write(context, key, r.body)
            parsed
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (cached != null) {
                status = "${feed.name}: refresh failed " +
                    "(${e.message}); cache from " +
                    utilityTimeLabel(cached.fetchedAtMs) + "."
                parseFeed(feed.name, cached.text)
            } else throw e
        }
    }

    fun load(force: Boolean) {
        UtilityStop.resume(RSS_ID)
        job?.cancel()
        busy = true
        job = scope.launch {
            val targets = if (selected == null) feeds
                else feeds.filter { it.url == selected }
            val all = mutableListOf<Article>()
            val errors = mutableListOf<String>()
            for (feed in targets) {
                try {
                    all += fetchFeed(feed, force)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors += "${feed.name}: ${e.message}"
                }
            }
            articles = all.sortedByDescending { it.publishedMs }
            status = when {
                errors.isNotEmpty() && all.isEmpty() ->
                    "Failed — " + errors.joinToString("; ")
                errors.isNotEmpty() ->
                    "Some feeds failed — " +
                        errors.joinToString("; ")
                else -> "${articles.size} articles · " +
                    utilityTimeLabel(System.currentTimeMillis())
            }
            busy = false
        }
    }

    LaunchedEffect(selected, feeds, useGnet) { load(false) }

    val article = open
    if (article != null) {
        val rtl = isRtlText(article.title)
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            UtilityPageHeader(
                title = article.feedName,
                info = "Article text comes from the feed itself " +
                    "(summary or full content when the feed " +
                    "provides it). Open original loads the " +
                    "publisher page in your browser.",
            ) {
                IconButton(onClick = { open = null }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back to articles",
                    )
                }
            }
            CompositionLocalProvider(
                LocalLayoutDirection provides
                    if (rtl) LayoutDirection.Rtl
                    else LayoutDirection.Ltr,
            ) {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(10.dp),
                ) {
                    SelectionContainer {
                        Text(
                            article.title,
                            style = MaterialTheme.typography
                                .headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        SmallChip(article.feedName)
                        if (article.publishedMs > 0) {
                            Text(
                                utilityTimeLabel(
                                    article.publishedMs,
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                    }
                    SelectionContainer {
                        Text(
                            article.body.ifBlank {
                                article.summary
                            }.ifBlank {
                                "The feed carries no article " +
                                    "text. Open the original."
                            },
                            style = MaterialTheme.typography
                                .bodyLarge,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (article.link.isNotBlank()) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(article.link),
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text("Open original")
                    }
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(
                                AnnotatedString(article.link),
                            )
                            status = "Link copied."
                        },
                    ) {
                        Icon(
                            Icons.Outlined.ContentCopy,
                            contentDescription = "Copy link",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            status?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
        return
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader(
            title = "RSS",
            info = "Persian feeds by default: BBC Persian, " +
                "Iran International and VOA Persian. Add any " +
                "RSS 2.0 " +
                "or Atom feed URL. Use Sitra on routes " +
                "requests through the relay and selected " +
                "outbound; off is direct. Feeds are cached " +
                "for 30 minutes and stale cache is shown if " +
                "a refresh fails.",
        ) {
            IconButton(onClick = { managing = !managing }) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = "Manage feeds",
                )
            }
            IconButton(
                onClick = { load(true) },
                enabled = !busy,
            ) {
                Icon(
                    Icons.Outlined.Refresh,
                    contentDescription = "Refresh feeds",
                )
            }
        }

        if (managing) {
            SectionLabel(t("Feeds"))
            feeds.forEach { feed ->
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
                                feed.name,
                                style = MaterialTheme.typography
                                    .titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                feed.url,
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = {
                                feeds = feeds - feed
                                if (selected == feed.url) {
                                    selected = null
                                }
                                RssStore.save(context, feeds)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription =
                                    "Remove ${feed.name}",
                                tint = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text(t("Feed name")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = newUrl,
                onValueChange = { newUrl = it },
                label = { Text("Feed URL (https://…)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val url = newUrl.trim()
                        when {
                            !url.startsWith("http://") &&
                                !url.startsWith("https://") ->
                                status = "Feed URL must start " +
                                    "with http:// or https://."
                            feeds.any { it.url == url } ->
                                status = "That feed is already " +
                                    "in the list."
                            else -> {
                                val name = newName.trim()
                                    .ifBlank {
                                        runCatching {
                                            Uri.parse(url).host
                                        }.getOrNull() ?: "Feed"
                                    }
                                feeds = feeds + Feed(name, url)
                                RssStore.save(context, feeds)
                                newName = ""; newUrl = ""
                                status = "Added $name."
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(t("Add feed"))
                }
                OutlinedButton(
                    onClick = {
                        feeds = DEFAULT_FEEDS
                        selected = null
                        RssStore.save(context, feeds)
                        status = "Default feeds restored."
                    },
                ) {
                    Text(t("Reset defaults"))
                }
            }
        }

        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selected == null,
                onClick = { selected = null },
                label = { Text(t("All")) },
            )
            feeds.forEach { feed ->
                FilterChip(
                    selected = selected == feed.url,
                    onClick = { selected = feed.url },
                    label = { Text(feed.name) },
                )
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(t("Search articles")) },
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
        val q = query.trim().lowercase()
        val shown = articles.filter { a ->
            q.isBlank() ||
                a.title.lowercase().contains(q) ||
                a.summary.lowercase().contains(q)
        }
        if (shown.isEmpty() && !busy) {
            Text(
                if (feeds.isEmpty()) {
                    "No feeds. Tap + to add one or reset defaults."
                } else {
                    "No articles. Tap refresh."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        shown.forEach { a ->
            val rtl = isRtlText(a.title)
            RelayCard {
                CompositionLocalProvider(
                    LocalLayoutDirection provides
                        if (rtl) LayoutDirection.Rtl
                        else LayoutDirection.Ltr,
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable { open = a }
                            .padding(
                                horizontal = 16.dp, vertical = 12.dp,
                            ),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            a.title,
                            style = MaterialTheme.typography
                                .titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (a.summary.isNotBlank() &&
                            a.summary != a.title
                        ) {
                            Text(
                                a.summary,
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalAlignment =
                                Alignment.CenterVertically,
                        ) {
                            SmallChip(a.feedName)
                            if (a.publishedMs > 0) {
                                Text(
                                    utilityTimeLabel(
                                        a.publishedMs,
                                    ),
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
