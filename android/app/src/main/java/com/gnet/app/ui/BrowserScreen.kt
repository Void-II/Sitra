package com.gnet.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FindInPage
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.gnet.app.core.RelayClient
import com.gnet.app.core.RelayItem
import com.gnet.app.data.AiStore
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.service.ProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executor

/**
 * Utilities -> Browser: complete simple browser.
 *
 * Purpose: pages ride the app's local HTTP proxy (Use G-net on)
 * -> relay -> selected outbound, so browsing needs no CA
 * installation in other apps / system store. The WebView itself
 * terminates TLS normally; the local proxy only tunnels.
 * Use G-net off = direct from the app, proxy override cleared.
 * ProxyController is process-wide; this is the only WebView user
 * and the override is cleared on dispose.
 * Request builder + API tools use the relay envelope directly
 * (or direct HTTPS) per the same switch.
 */

/** Stop hook for the Utilities list Stop button. */
object BrowserControl {
    @Volatile var stop: (() -> Unit)? = null
}

private data class LinkItem(val title: String, val url: String, val at: Long = 0)

private object BrowserStore {
    private fun prefs(c: Context) =
        c.getSharedPreferences("gnet_browser", Context.MODE_PRIVATE)

    fun engine(c: Context) = prefs(c).getString("engine", "DuckDuckGo") ?: "DuckDuckGo"
    fun setEngine(c: Context, v: String) = prefs(c).edit().putString("engine", v).apply()
    fun desktop(c: Context) = prefs(c).getBoolean("desktop", false)
    fun setDesktop(c: Context, v: Boolean) = prefs(c).edit().putBoolean("desktop", v).apply()

    private fun links(c: Context, key: String): List<LinkItem> = runCatching {
        val arr = JSONArray(prefs(c).getString(key, "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            LinkItem(o.optString("t"), o.optString("u"), o.optLong("at"))
        }.filter { it.url.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun saveLinks(c: Context, key: String, items: List<LinkItem>) {
        val arr = JSONArray()
        items.take(300).forEach {
            arr.put(JSONObject().put("t", it.title).put("u", it.url).put("at", it.at))
        }
        prefs(c).edit().putString(key, arr.toString()).apply()
    }

    fun history(c: Context) = links(c, "history")
    fun addHistory(c: Context, title: String, url: String) {
        if (!url.startsWith("http")) return
        val rest = history(c).filter { it.url != url }
        saveLinks(c, "history",
            listOf(LinkItem(title.ifBlank { url }, url, System.currentTimeMillis())) + rest)
    }
    fun clearHistory(c: Context) = saveLinks(c, "history", emptyList())

    fun bookmarks(c: Context) = links(c, "bookmarks")
    fun toggleBookmark(c: Context, title: String, url: String): Boolean {
        val cur = bookmarks(c)
        return if (cur.any { it.url == url }) {
            saveLinks(c, "bookmarks", cur.filter { it.url != url }); false
        } else {
            saveLinks(c, "bookmarks",
                listOf(LinkItem(title.ifBlank { url }, url, System.currentTimeMillis())) + cur)
            true
        }
    }

    fun shortcuts(c: Context): List<LinkItem> {
        val saved = links(c, "shortcuts")
        if (saved.isNotEmpty() || prefs(c).contains("shortcuts")) return saved
        return listOf(
            LinkItem("Wikipedia", "https://en.wikipedia.org"),
            LinkItem("GitHub", "https://github.com"),
            LinkItem("Cloudflare", "https://dash.cloudflare.com"),
            LinkItem("Telegram Web", "https://web.telegram.org"),
            LinkItem("httpbin", "https://httpbin.org"),
        )
    }
    fun saveShortcuts(c: Context, items: List<LinkItem>) = saveLinks(c, "shortcuts", items)

    fun requests(c: Context): List<String> = runCatching {
        val arr = JSONArray(prefs(c).getString("requests", "[]"))
        List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())
    fun addRequest(c: Context, line: String) {
        val arr = JSONArray()
        (listOf(line) + requests(c)).take(50).forEach { arr.put(it) }
        prefs(c).edit().putString("requests", arr.toString()).apply()
    }
    fun clearRequests(c: Context) =
        prefs(c).edit().putString("requests", "[]").apply()
}

private val SEARCH_ENGINES = linkedMapOf(
    "Google" to "https://www.google.com/search?q=",
    "DuckDuckGo" to "https://duckduckgo.com/?q=",
    "Bing" to "https://www.bing.com/search?q=",
    "Perplexity" to "https://www.perplexity.ai/search?q=",
    "Brave" to "https://search.brave.com/search?q=",
)

private fun searchUrl(engine: String, query: String): String =
    (SEARCH_ENGINES[engine] ?: SEARCH_ENGINES.values.first()) +
        URLEncoder.encode(query, "UTF-8")

/** Bare host -> https URL; spaces / no dot -> engine search. */
internal fun normalizeBrowserUrl(raw: String, engine: String = "DuckDuckGo"): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.startsWith("http://") || text.startsWith("https://")) return text
    val hostLike = !text.contains(' ') && text.contains('.') &&
        !text.startsWith(".") && text.substringBefore('/').contains('.')
    return if (hostLike) "https://$text" else searchUrl(engine, text)
}

/** HTTP for request builder / tools / downloads, per Use-G-net. */
private class BrowserHttp(
    private val settings: GNetSettings,
    private val useGnet: Boolean,
) {
    data class Resp(val status: Int, val body: ByteArray,
                    val headers: Map<String, String>, val ms: Long) {
        val text get() = body.toString(Charsets.UTF_8)
    }

    suspend fun request(
        method: String, url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null, contentType: String? = null,
        followRedirects: Boolean = true,
    ): Resp {
        val started = System.currentTimeMillis()
        val h = headers + mapOf("Accept-Encoding" to "identity")
        val resp = if (useGnet) {
            val relay = RelayClient(settings.copy(parallelRelay = false))
            val r = relay.fetch(
                RelayItem(
                    url = url, method = method, headers = h, body = body,
                    contentType = contentType, followRedirects = followRedirects,
                    outbound = settings.selectedOutboundId.ifBlank { "direct" },
                    readTimeoutMs = 90_000, fetchTimeoutMs = 80_000,
                    immediate = true, singleAttempt = true, skipBlacklist = true,
                ), useCache = false,
            )
            Resp(r.status, r.body, r.headers, System.currentTimeMillis() - started)
        } else withContext(Dispatchers.IO) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = method
            c.connectTimeout = 20_000; c.readTimeout = 80_000
            c.instanceFollowRedirects = followRedirects
            h.forEach { (k, v) -> runCatching { c.setRequestProperty(k, v) } }
            if (body != null && contentType != null &&
                h.keys.none { it.equals("Content-Type", true) }) {
                c.setRequestProperty("Content-Type", contentType)
            }
            if (body != null && method !in listOf("GET", "HEAD")) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val st = c.responseCode
            val bytes = if (method == "HEAD") ByteArray(0) else
                (if (st in 200..299) c.inputStream else c.errorStream)
                    ?.use { it.readBytes() } ?: ByteArray(0)
            val hdrs = c.headerFields.entries.mapNotNull { (k, v) ->
                if (k == null) null else k.lowercase() to v.joinToString(", ")
            }.toMap()
            c.disconnect()
            Resp(st, bytes, hdrs, System.currentTimeMillis() - started)
        }
        LogStore.log("browser",
            "$method ${url.substringBefore('?')} -> HTTP ${resp.status} " +
                "(${resp.body.size}B, ${resp.ms}ms, ${if (useGnet) "relay" else "direct"})")
        return resp
    }
}

private fun prettyBody(text: String): String {
    val t = text.trim()
    return runCatching {
        when {
            t.startsWith("{") -> JSONObject(t).toString(2)
            t.startsWith("[") -> JSONArray(t).toString(2)
            else -> text
        }
    }.getOrDefault(text)
}

private fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private class BrowserTab(val id: Int, val webView: WebView) {
    var title by mutableStateOf("Home")
    var url by mutableStateOf("")
    var isHome by mutableStateOf(true)
    var progress by mutableIntStateOf(0)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

private enum class BrowserPanel { NONE, MENU, TABS, HISTORY, BOOKMARKS, REQUESTS, TOOLS, FIND }

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(vm: GNetViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val useGnet = settings.useGnetFor("browser")
    val proxyRunning = ProxyService.core != null
    val scope = rememberCoroutineScope()

    var engine by remember { mutableStateOf(BrowserStore.engine(context)) }
    var desktop by remember { mutableStateOf(BrowserStore.desktop(context)) }
    var panel by remember { mutableStateOf(BrowserPanel.NONE) }
    var notice by remember { mutableStateOf<String?>(null) }
    var address by remember { mutableStateOf("") }
    var homeQuery by remember { mutableStateOf("") }
    var shortcuts by remember { mutableStateOf(BrowserStore.shortcuts(context)) }
    var history by remember { mutableStateOf(BrowserStore.history(context)) }
    var bookmarks by remember { mutableStateOf(BrowserStore.bookmarks(context)) }
    var findQuery by remember { mutableStateOf("") }
    var zoomPct by remember { mutableIntStateOf(100) }
    val tabs = remember { mutableStateListOf<BrowserTab>() }
    var activeId by remember { mutableIntStateOf(0) }
    var nextTabId by remember { mutableIntStateOf(1) }
    var toolJob by remember { mutableStateOf<Job?>(null) }

    fun http() = BrowserHttp(settings, useGnet)
    fun activeTab(): BrowserTab? = tabs.firstOrNull { it.id == activeId } ?: tabs.firstOrNull()

    fun applyUa(tab: BrowserTab) {
        val wv = tab.webView
        val def = WebSettings.getDefaultUserAgent(context)
        wv.getSettings().userAgentString = if (desktop) {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0 Safari/537.36"
        } else def
        wv.getSettings().loadWithOverviewMode = desktop
        wv.getSettings().useWideViewPort = desktop
    }

    fun newTab(url: String? = null): BrowserTab {
        val id = nextTabId++
        lateinit var tab: BrowserTab
        val wv = WebView(context).apply {
            getSettings().apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = true
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
                    tab.error = null
                    if (u != null) {
                        tab.url = u; tab.isHome = false
                        if (tab.id == activeId) address = u
                    }
                }
                override fun onPageFinished(view: WebView?, u: String?) {
                    if (u != null) {
                        tab.url = u
                        tab.title = view?.title?.takeIf { it.isNotBlank() } ?: u
                        BrowserStore.addHistory(context, tab.title, u)
                        history = BrowserStore.history(context)
                        if (tab.id == activeId) address = u
                    }
                    tab.canBack = view?.canGoBack() == true
                    tab.canForward = view?.canGoForward() == true
                }
                override fun doUpdateVisitedHistory(
                    view: WebView?, u: String?, isReload: Boolean,
                ) {
                    if (u != null) {
                        tab.url = u
                        if (tab.id == activeId) address = u
                    }
                    tab.canBack = view?.canGoBack() == true
                    tab.canForward = view?.canGoForward() == true
                }
                override fun onReceivedError(
                    view: WebView?, request: WebResourceRequest?,
                    err: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        tab.error = when (err?.errorCode) {
                            WebViewClient.ERROR_HOST_LOOKUP ->
                                "Host not found. Check the address, or the " +
                                    "relay/outbound could not resolve it."
                            WebViewClient.ERROR_CONNECT ->
                                "Connection failed. " + if (useGnet && !proxyRunning)
                                    "Use G-net is on but the local proxy is not running."
                                    else "The site or outbound refused the connection."
                            WebViewClient.ERROR_TIMEOUT ->
                                "Timed out. The relay path is slow or the site is down."
                            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE ->
                                "TLS handshake failed for this site."
                            else -> err?.description?.toString() ?: "Page failed to load"
                        }
                        LogStore.log("browser",
                            "load error: ${tab.error} (${request.url})")
                    }
                }
                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: WebResourceRequest?,
                ): Boolean {
                    val u = request?.url?.toString() ?: return false
                    if (u.startsWith("http://") || u.startsWith("https://")) return false
                    // tel:, mailto:, intent: etc -> external app.
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                    }.onFailure { notice = "No app can open this link." }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    tab.progress = newProgress
                    tab.canBack = view?.canGoBack() == true
                    tab.canForward = view?.canGoForward() == true
                }
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) tab.title = title
                }
            }
            setDownloadListener { downloadUrl, userAgent, contentDisposition, mime, _ ->
                val name = URLUtil.guessFileName(downloadUrl, contentDisposition, mime)
                notice = "Downloading $name..."
                scope.launch {
                    runCatching {
                        val cookie = CookieManager.getInstance().getCookie(downloadUrl)
                        val headers = buildMap {
                            put("User-Agent", userAgent ?: "")
                            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                        }
                        val resp = http().request("GET", downloadUrl, headers)
                        if (resp.status !in 200..299) {
                            error("HTTP ${resp.status}")
                        }
                        AiStore.saveToDownloads(context, name, resp.body,
                            mime?.takeIf { it.isNotBlank() }
                                ?: "application/octet-stream")
                    }.onSuccess { notice = "Saved to $it" }
                        .onFailure {
                            notice = "Download failed: ${it.message}"
                            LogStore.log("browser", "download failed: ${it.message}")
                        }
                }
            }
        }
        tab = BrowserTab(id, wv)
        applyUa(tab)
        tabs.add(tab)
        activeId = id
        address = ""
        if (url != null) {
            tab.isHome = false
            wv.loadUrl(url)
        }
        return tab
    }

    // First tab.
    DisposableEffect(Unit) {
        if (tabs.isEmpty()) newTab()
        onDispose {
            tabs.forEach { it.webView.stopLoading(); it.webView.destroy() }
            tabs.clear()
            BrowserControl.stop = null
        }
    }
    DisposableEffect(useGnet, settings.httpPort) {
        applyBrowserProxy(useGnet, settings.httpPort)
        activeTab()?.takeIf { !it.isHome }?.webView?.reload()
        onDispose { applyBrowserProxy(false, settings.httpPort) }
    }
    DisposableEffect(tabs.size) {
        BrowserControl.stop = {
            tabs.forEach { it.webView.stopLoading() }
            toolJob?.cancel()
        }
        onDispose { }
    }

    val tab = activeTab()
    BackHandler(enabled = panel != BrowserPanel.NONE) { panel = BrowserPanel.NONE }
    BackHandler(enabled = panel == BrowserPanel.NONE && tab?.canBack == true) {
        tab?.webView?.goBack()
    }

    fun load(raw: String) {
        val target = normalizeBrowserUrl(raw, engine) ?: return
        val t = tab ?: newTab()
        t.error = null; t.isHome = false
        t.webView.loadUrl(target)
    }
    fun goHome() {
        tab?.let { it.isHome = true; it.title = "Home"; address = "" }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            UtilityPageHeader(
                "Browser",
                "Complete simple browser. With Use G-net on, pages go " +
                    "through the app's local HTTP proxy " +
                    "(127.0.0.1:${settings.httpPort}), then the relay " +
                    "and selected outbound — no CA installation needed. " +
                    "The VPN or local proxy must be running. Off = direct. " +
                    "Request builder and API tools follow the same switch.",
            ) {
                SmallChip(when {
                    !useGnet -> "direct"
                    proxyRunning -> "via G-net proxy"
                    else -> "proxy not running"
                })
            }
            // Address bar row.
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { tab?.webView?.goBack() },
                    enabled = tab?.canBack == true, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back",
                        modifier = Modifier.size(19.dp))
                }
                IconButton(onClick = { tab?.webView?.goForward() },
                    enabled = tab?.canForward == true, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, "Forward",
                        modifier = Modifier.size(19.dp))
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    placeholder = { Text("Address or search") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { load(address) }),
                    modifier = Modifier.weight(1f),
                )
                if ((tab?.progress ?: 0) in 1..99) {
                    IconButton(onClick = { tab?.webView?.stopLoading() },
                        modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Outlined.Close, "Stop loading",
                            modifier = Modifier.size(19.dp))
                    }
                } else {
                    IconButton(onClick = {
                        if (tab == null || tab.isHome) load(address)
                        else tab.webView.reload()
                    }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Outlined.Refresh, "Reload",
                            modifier = Modifier.size(19.dp))
                    }
                }
                IconButton(onClick = { panel = BrowserPanel.TABS },
                    modifier = Modifier.size(34.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Tab, "Tabs", modifier = Modifier.size(20.dp))
                        Text("${tabs.size}",
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
                IconButton(onClick = { panel = BrowserPanel.MENU },
                    modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Outlined.MoreVert, "Browser menu",
                        modifier = Modifier.size(20.dp))
                }
            }
            if ((tab?.progress ?: 0) in 1..99) {
                LinearProgressIndicator(
                    progress = { (tab?.progress ?: 0) / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            notice?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(it, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { notice = null },
                        modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Outlined.Close, "Dismiss",
                            modifier = Modifier.size(16.dp))
                    }
                }
            }
            tab?.error?.let {
                if (!tab.isHome) Text(it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall, maxLines = 3)
            }
            if (useGnet && !proxyRunning) {
                Text(
                    "Use G-net is on but the local proxy is not running. " +
                        "Connect the VPN (or start the local proxy), or " +
                        "turn Use G-net off for Browser in Utilities.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Box(Modifier.fillMaxSize()) {
            if (tab == null || tab.isHome) {
                BrowserHome(
                    engine = engine,
                    onEngine = { engine = it; BrowserStore.setEngine(context, it) },
                    query = homeQuery, onQuery = { homeQuery = it },
                    onSearch = { if (homeQuery.isNotBlank()) load(homeQuery) },
                    shortcuts = shortcuts,
                    onShortcut = { load(it.url) },
                    onAddShortcut = { title, url ->
                        shortcuts = shortcuts + LinkItem(title, url)
                        BrowserStore.saveShortcuts(context, shortcuts)
                    },
                    onRemoveShortcut = { item ->
                        shortcuts = shortcuts.filter { it != item }
                        BrowserStore.saveShortcuts(context, shortcuts)
                    },
                    onOpenPanel = { panel = it },
                )
            } else {
                key(tab.id) {
                    AndroidView(factory = { tab.webView },
                        modifier = Modifier.fillMaxSize())
                }
            }

            if (panel != BrowserPanel.NONE) {
                Surface(
                    if (panel == BrowserPanel.FIND) {
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    } else Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    when (panel) {
                        BrowserPanel.MENU -> BrowserMenu(
                            tab = tab, desktop = desktop, zoomPct = zoomPct,
                            bookmarked = tab != null &&
                                bookmarks.any { it.url == tab.url },
                            onClose = { panel = BrowserPanel.NONE },
                            onHome = { goHome(); panel = BrowserPanel.NONE },
                            onNewTab = { newTab(); panel = BrowserPanel.NONE },
                            onBookmark = {
                                tab?.let {
                                    val added = BrowserStore.toggleBookmark(
                                        context, it.title, it.url)
                                    bookmarks = BrowserStore.bookmarks(context)
                                    notice = if (added) "Bookmarked" else "Bookmark removed"
                                }
                                panel = BrowserPanel.NONE
                            },
                            onPanel = { panel = it },
                            onDesktop = { v ->
                                desktop = v; BrowserStore.setDesktop(context, v)
                                tabs.forEach { applyUa(it) }
                                tab?.takeIf { !it.isHome }?.webView?.reload()
                            },
                            onZoom = { delta ->
                                zoomPct = (zoomPct + delta).coerceIn(50, 300)
                                tab?.webView?.getSettings()?.textZoom = zoomPct
                            },
                            onCopyUrl = {
                                tab?.url?.takeIf { it.isNotBlank() }?.let {
                                    copyText(context, "url", it); notice = "URL copied"
                                }
                                panel = BrowserPanel.NONE
                            },
                            onShare = {
                                tab?.url?.takeIf { it.isNotBlank() }?.let { u ->
                                    runCatching {
                                        context.startActivity(Intent.createChooser(
                                            Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, u)
                                            }, "Share URL"))
                                    }
                                }
                                panel = BrowserPanel.NONE
                            },
                            onExternal = {
                                tab?.url?.takeIf { it.isNotBlank() }?.let { u ->
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                                    }.onFailure { notice = "No external browser found." }
                                }
                                panel = BrowserPanel.NONE
                            },
                        )
                        BrowserPanel.TABS -> BrowserTabsPanel(
                            tabs = tabs, activeId = activeId,
                            onClose = { panel = BrowserPanel.NONE },
                            onSelect = { t ->
                                activeId = t.id
                                address = if (t.isHome) "" else t.url
                                panel = BrowserPanel.NONE
                            },
                            onNew = { newTab(); panel = BrowserPanel.NONE },
                            onCloseTab = { t ->
                                t.webView.stopLoading(); t.webView.destroy()
                                tabs.remove(t)
                                if (tabs.isEmpty()) newTab()
                                else if (activeId == t.id) {
                                    activeId = tabs.last().id
                                    address = tabs.last().url
                                }
                            },
                        )
                        BrowserPanel.HISTORY -> LinkListPanel(
                            title = "History", items = history,
                            empty = "No history yet.",
                            onClose = { panel = BrowserPanel.NONE },
                            onOpen = { panel = BrowserPanel.NONE; load(it.url) },
                            onClear = {
                                BrowserStore.clearHistory(context); history = emptyList()
                            },
                        )
                        BrowserPanel.BOOKMARKS -> LinkListPanel(
                            title = "Bookmarks", items = bookmarks,
                            empty = "No bookmarks yet. Use the menu on a page.",
                            onClose = { panel = BrowserPanel.NONE },
                            onOpen = { panel = BrowserPanel.NONE; load(it.url) },
                            onClear = null,
                            onRemove = { item ->
                                BrowserStore.toggleBookmark(context, item.title, item.url)
                                bookmarks = BrowserStore.bookmarks(context)
                            },
                        )
                        BrowserPanel.FIND -> BrowserFindPanel(
                            query = findQuery, onQuery = { findQuery = it },
                            onClose = {
                                tab?.webView?.clearMatches()
                                panel = BrowserPanel.NONE
                            },
                            onFind = { tab?.webView?.findAllAsync(findQuery) },
                            onNext = { tab?.webView?.findNext(true) },
                            onPrev = { tab?.webView?.findNext(false) },
                        )
                        BrowserPanel.REQUESTS -> RequestBuilderPanel(
                            http = { http() }, scope = scope,
                            onClose = { panel = BrowserPanel.NONE },
                            onNotice = { notice = it },
                            registerJob = { toolJob = it },
                        )
                        BrowserPanel.TOOLS -> ApiToolsPanel(
                            http = { http() }, scope = scope,
                            onClose = { panel = BrowserPanel.NONE },
                            onNotice = { notice = it },
                            registerJob = { toolJob = it },
                        )
                        BrowserPanel.NONE -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelHeader(title: String, onClose: () -> Unit,
                        actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f))
        actions()
        IconButton(onClick = onClose) {
            Icon(Icons.Outlined.Close, "Close panel")
        }
    }
    HorizontalDivider()
}

@Composable
private fun BrowserHome(
    engine: String, onEngine: (String) -> Unit,
    query: String, onQuery: (String) -> Unit, onSearch: () -> Unit,
    shortcuts: List<LinkItem>, onShortcut: (LinkItem) -> Unit,
    onAddShortcut: (String, String) -> Unit,
    onRemoveShortcut: (LinkItem) -> Unit,
    onOpenPanel: (BrowserPanel) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Outlined.Language, null, Modifier.size(44.dp),
            tint = MaterialTheme.colorScheme.primary)
        Text("G-net Browser", style = MaterialTheme.typography.headlineMedium)
        Text("Browsing through the relay needs no CA installation.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = query, onValueChange = onQuery,
            placeholder = { Text("Search with $engine") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SEARCH_ENGINES.keys.forEach { name ->
                FilterChip(
                    selected = engine == name,
                    onClick = { onEngine(name) },
                    label = { Text(name) },
                )
            }
        }
        Button(onClick = onSearch, modifier = Modifier.fillMaxWidth()) {
            Text("Search")
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Shortcuts", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { editing = !editing }) {
                Text(if (editing) "Done" else "Edit")
            }
        }
        if (shortcuts.isEmpty()) {
            Text("No shortcuts. Tap Edit to add one.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        shortcuts.chunked(4).forEach { rowItems ->
            Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { item ->
                    Column(
                        Modifier.weight(1f).clickable { onShortcut(item) }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(52.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(item.title.take(1).uppercase(),
                                    style = MaterialTheme.typography.titleLarge)
                            }
                        }
                        Text(item.title, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium)
                        if (editing) {
                            IconButton(onClick = { onRemoveShortcut(item) },
                                modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Outlined.Delete, "Remove shortcut",
                                    modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                repeat(4 - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (editing) {
            OutlinedTextField(newTitle, { newTitle = it },
                label = { Text("Shortcut name") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(newUrl, { newUrl = it },
                label = { Text("URL") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth())
            OutlinedButton(
                onClick = {
                    val u = normalizeBrowserUrl(newUrl) ?: return@OutlinedButton
                    onAddShortcut(newTitle.ifBlank { u }, u)
                    newTitle = ""; newUrl = ""
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Add shortcut") }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onOpenPanel(BrowserPanel.REQUESTS) },
                modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.Terminal, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp)); Text("Requests")
            }
            OutlinedButton(onClick = { onOpenPanel(BrowserPanel.TOOLS) },
                modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp)); Text("API tools")
            }
        }
        Row(Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onOpenPanel(BrowserPanel.HISTORY) },
                modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.History, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp)); Text("History")
            }
            OutlinedButton(onClick = { onOpenPanel(BrowserPanel.BOOKMARKS) },
                modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.Bookmark, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp)); Text("Bookmarks")
            }
        }
    }
}

@Composable
private fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector,
                    label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(21.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun BrowserMenu(
    tab: BrowserTab?, desktop: Boolean, zoomPct: Int, bookmarked: Boolean,
    onClose: () -> Unit, onHome: () -> Unit, onNewTab: () -> Unit,
    onBookmark: () -> Unit, onPanel: (BrowserPanel) -> Unit,
    onDesktop: (Boolean) -> Unit, onZoom: (Int) -> Unit,
    onCopyUrl: () -> Unit, onShare: () -> Unit, onExternal: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        PanelHeader("Browser menu", onClose)
        Column(Modifier.verticalScroll(rememberScrollState())) {
            MenuRow(Icons.Outlined.Home, "Home", onHome)
            MenuRow(Icons.Outlined.Add, "New tab", onNewTab)
            MenuRow(Icons.Outlined.Tab, "Tabs") { onPanel(BrowserPanel.TABS) }
            if (tab != null && !tab.isHome) {
                MenuRow(
                    if (bookmarked) Icons.Outlined.Bookmark
                    else Icons.Outlined.BookmarkBorder,
                    if (bookmarked) "Remove bookmark" else "Bookmark this page",
                    onBookmark,
                )
                MenuRow(Icons.Outlined.FindInPage, "Find in page") {
                    onPanel(BrowserPanel.FIND)
                }
                MenuRow(Icons.Outlined.ContentCopy, "Copy URL", onCopyUrl)
                MenuRow(Icons.Outlined.Share, "Share URL", onShare)
                MenuRow(Icons.Outlined.OpenInNew, "Open in external browser",
                    onExternal)
            }
            MenuRow(Icons.Outlined.History, "History") {
                onPanel(BrowserPanel.HISTORY)
            }
            MenuRow(Icons.Outlined.Bookmark, "Bookmarks") {
                onPanel(BrowserPanel.BOOKMARKS)
            }
            MenuRow(Icons.Outlined.Terminal, "Web requests (GET, POST...)") {
                onPanel(BrowserPanel.REQUESTS)
            }
            MenuRow(Icons.Outlined.Tune, "API tools (IP, risk, DNS)") {
                onPanel(BrowserPanel.TOOLS)
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (desktop) Icons.Outlined.DesktopWindows
                    else Icons.Outlined.Smartphone,
                    null, Modifier.size(21.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(14.dp))
                Text("Desktop site", style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f))
                Switch(checked = desktop, onCheckedChange = onDesktop)
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Text zoom", style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f))
                IconButton(onClick = { onZoom(-10) }) {
                    Icon(Icons.Outlined.ZoomOut, "Zoom out")
                }
                Text("$zoomPct%", style = MaterialTheme.typography.bodyMedium)
                IconButton(onClick = { onZoom(10) }) {
                    Icon(Icons.Outlined.ZoomIn, "Zoom in")
                }
            }
        }
    }
}

@Composable
private fun BrowserTabsPanel(
    tabs: List<BrowserTab>, activeId: Int, onClose: () -> Unit,
    onSelect: (BrowserTab) -> Unit, onNew: () -> Unit,
    onCloseTab: (BrowserTab) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        PanelHeader("Tabs (${tabs.size})", onClose) {
            IconButton(onClick = onNew) { Icon(Icons.Outlined.Add, "New tab") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(tabs, key = { it.id }) { t ->
                Row(
                    Modifier.fillMaxWidth().clickable { onSelect(t) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            (if (t.id == activeId) "● " else "") + t.title,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(if (t.isHome) "Homepage" else t.url,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { onCloseTab(t) }) {
                        Icon(Icons.Outlined.Close, "Close tab")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun LinkListPanel(
    title: String, items: List<LinkItem>, empty: String,
    onClose: () -> Unit, onOpen: (LinkItem) -> Unit,
    onClear: (() -> Unit)?, onRemove: ((LinkItem) -> Unit)? = null,
) {
    Column(Modifier.fillMaxSize()) {
        PanelHeader(title, onClose) {
            if (onClear != null && items.isNotEmpty()) {
                TextButton(onClick = onClear) { Text("Clear") }
            }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(empty, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(items, key = { it.url + it.at }) { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(item) }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge)
                            Text(item.url, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (onRemove != null) {
                            IconButton(onClick = { onRemove(item) }) {
                                Icon(Icons.Outlined.Delete, "Remove")
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun BrowserFindPanel(
    query: String, onQuery: (String) -> Unit, onClose: () -> Unit,
    onFind: () -> Unit, onNext: () -> Unit, onPrev: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        PanelHeader("Find in page", onClose)
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = query, onValueChange = onQuery,
                placeholder = { Text("Text to find") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onFind() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onFind, modifier = Modifier.weight(1f)) {
                    Text("Find")
                }
                OutlinedButton(onClick = onPrev, modifier = Modifier.weight(1f)) {
                    Text("Previous")
                }
                OutlinedButton(onClick = onNext, modifier = Modifier.weight(1f)) {
                    Text("Next")
                }
            }
            Text("Matches are highlighted on the page behind this panel. " +
                "Close the panel to view them; Previous/Next still work " +
                "after reopening.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RequestBuilderPanel(
    http: () -> BrowserHttp,
    scope: kotlinx.coroutines.CoroutineScope,
    onClose: () -> Unit, onNotice: (String) -> Unit,
    registerJob: (Job?) -> Unit,
) {
    val context = LocalContext.current
    val methods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
    var method by remember { mutableStateOf("GET") }
    var methodMenu by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("https://httpbin.org/get") }
    var headersText by remember {
        mutableStateOf("Accept: application/json")
    }
    var bodyType by remember { mutableStateOf("JSON") }
    var bodyText by remember { mutableStateOf("") }
    var follow by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var resultBody by remember { mutableStateOf("") }
    var reqHistory by remember { mutableStateOf(BrowserStore.requests(context)) }

    fun send() {
        val target = normalizeBrowserUrl(url) ?: run {
            onNotice("Enter a URL first."); return
        }
        busy = true; result = null
        val job = scope.launch {
            runCatching {
                val headers = headersText.lines().mapNotNull { line ->
                    val i = line.indexOf(':')
                    if (i <= 0) null else
                        line.substring(0, i).trim() to line.substring(i + 1).trim()
                }.toMap()
                val hasBody = method !in listOf("GET", "HEAD") &&
                    bodyText.isNotBlank()
                val (bytes, ct) = if (!hasBody) null to null else when (bodyType) {
                    "Form" -> bodyText.toByteArray() to
                        "application/x-www-form-urlencoded"
                    "Raw" -> bodyText.toByteArray() to "text/plain"
                    else -> bodyText.toByteArray() to "application/json"
                }
                http().request(method, target, headers, bytes, ct, follow)
            }.onSuccess { resp ->
                resultBody = prettyBody(resp.text)
                result = "HTTP ${resp.status} · ${resp.body.size} B · ${resp.ms} ms\n\n" +
                    resp.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" } +
                    "\n\n" + resultBody.take(60_000)
                BrowserStore.addRequest(context, "$method $target")
                reqHistory = BrowserStore.requests(context)
            }.onFailure {
                result = "Request failed: ${it.message}"
                LogStore.log("browser", "request builder failed: ${it.message}")
            }
            busy = false
        }
        registerJob(job)
    }

    Column(Modifier.fillMaxSize()) {
        PanelHeader("Web requests", onClose)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    OutlinedButton(onClick = { methodMenu = true }) {
                        Text(method)
                    }
                    DropdownMenu(expanded = methodMenu,
                        onDismissRequest = { methodMenu = false }) {
                        methods.forEach { m ->
                            DropdownMenuItem(text = { Text(m) }, onClick = {
                                method = m; methodMenu = false
                            })
                        }
                    }
                }
                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    placeholder = { Text("https://example.com/api") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                )
            }
            OutlinedTextField(
                value = headersText, onValueChange = { headersText = it },
                label = { Text("Headers (one per line, Name: value)") },
                modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
            )
            if (method !in listOf("GET", "HEAD")) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("JSON", "Form", "Raw").forEach { t ->
                        FilterChip(selected = bodyType == t,
                            onClick = { bodyType = t }, label = { Text(t) })
                    }
                }
                OutlinedTextField(
                    value = bodyText, onValueChange = { bodyText = it },
                    label = {
                        Text(when (bodyType) {
                            "Form" -> "Body (key=value&key2=value2)"
                            "Raw" -> "Body (raw text)"
                            else -> "Body (JSON)"
                        })
                    },
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Follow redirects", modifier = Modifier.weight(1f))
                Switch(checked = follow, onCheckedChange = { follow = it })
            }
            Button(onClick = { send() }, enabled = !busy,
                modifier = Modifier.fillMaxWidth()) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (busy) "Sending..." else "Send request")
            }
            result?.let { r ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        copyText(context, "response", r); onNotice("Response copied")
                    }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp)); Text("Copy")
                    }
                    OutlinedButton(onClick = {
                        scope.launch {
                            runCatching {
                                AiStore.saveToDownloads(context, "response.txt",
                                    r.toByteArray(), "text/plain")
                            }.onSuccess { onNotice("Saved to $it") }
                                .onFailure { onNotice("Save failed: ${it.message}") }
                        }
                    }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp)); Text("Save")
                    }
                }
                RelayCard {
                    Text(r, fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp))
                }
            }
            if (reqHistory.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent requests",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        BrowserStore.clearRequests(context); reqHistory = emptyList()
                    }) { Text("Clear") }
                }
                reqHistory.forEach { line ->
                    Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().clickable {
                            val parts = line.split(" ", limit = 2)
                            if (parts.size == 2) { method = parts[0]; url = parts[1] }
                        }.padding(vertical = 5.dp))
                }
            }
        }
    }
}

@Composable
private fun ApiToolsPanel(
    http: () -> BrowserHttp,
    scope: kotlinx.coroutines.CoroutineScope,
    onClose: () -> Unit, onNotice: (String) -> Unit,
    registerJob: (Job?) -> Unit,
) {
    val context = LocalContext.current
    var busy by remember { mutableStateOf<String?>(null) }
    var cards by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var dnsName by remember { mutableStateOf("example.com") }
    var dnsType by remember { mutableStateOf("A") }
    var checkUrl by remember { mutableStateOf("https://example.com") }

    fun run(label: String, block: suspend () -> Pair<String, String>) {
        busy = label
        val job = scope.launch {
            runCatching { block() }
                .onSuccess { cards = listOf(it) + cards }
                .onFailure {
                    cards = listOf(label to "Failed: ${it.message}") + cards
                }
            busy = null
        }
        registerJob(job)
    }
    suspend fun getJson(url: String): JSONObject {
        val resp = http().request("GET", url,
            mapOf("Accept" to "application/json"))
        if (resp.status !in 200..299) error("HTTP ${resp.status}: ${resp.text.take(200)}")
        return JSONObject(resp.text)
    }

    Column(Modifier.fillMaxSize()) {
        PanelHeader("API tools", onClose)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Free no-key checks. They follow the Browser Use G-net " +
                "switch, so with it on they report the relay/outbound " +
                "egress identity, not your phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ToolButton("My IP + location/ISP (httpbin + ip-api)", busy) {
                run("My IP") {
                    val origin = runCatching {
                        getJson("https://httpbin.org/ip").optString("origin")
                    }.getOrDefault("")
                    val d = getJson(
                        "http://ip-api.com/json/?fields=status,message,country," +
                            "regionName,city,zip,lat,lon,timezone,isp,org,as," +
                            "mobile,proxy,hosting,query")
                    "My IP" to listOf(
                        "IP: ${d.optString("query").ifBlank { origin }}",
                        "httpbin origin: $origin",
                        "Location: ${d.optString("city")}, " +
                            "${d.optString("regionName")}, ${d.optString("country")}",
                        "ISP: ${d.optString("isp")}",
                        "Org: ${d.optString("org")}",
                        "ASN: ${d.optString("as")}",
                        "Timezone: ${d.optString("timezone")}",
                        "Mobile: ${d.optBoolean("mobile")} · " +
                            "Proxy/VPN: ${d.optBoolean("proxy")} · " +
                            "Hosting/DC: ${d.optBoolean("hosting")}",
                    ).joinToString("\n")
                }
            }
            ToolButton("Fraud / risk flags (ip-api + ipwho.is)", busy) {
                run("Fraud / risk") {
                    val a = getJson(
                        "http://ip-api.com/json/?fields=query,country,isp,org,as," +
                            "mobile,proxy,hosting")
                    val w = getJson("https://ipwho.is/")
                    val sec = w.optJSONObject("security") ?: JSONObject()
                    val conn = w.optJSONObject("connection") ?: JSONObject()
                    var score = 0
                    val flags = mutableListOf<String>()
                    fun flag(name: String, on: Boolean, points: Int) {
                        flags += "$name: ${if (on) "YES" else "no"}"
                        if (on) score += points
                    }
                    flag("Proxy/VPN (ip-api)", a.optBoolean("proxy"), 35)
                    flag("Hosting/datacenter (ip-api)", a.optBoolean("hosting"), 25)
                    flag("Proxy (ipwho.is)", sec.optBoolean("proxy"), 20)
                    flag("VPN (ipwho.is)", sec.optBoolean("vpn"), 20)
                    flag("Tor (ipwho.is)", sec.optBoolean("tor"), 40)
                    flag("Hosting (ipwho.is)", sec.optBoolean("hosting"), 15)
                    val level = when {
                        score >= 60 -> "HIGH"
                        score >= 30 -> "MEDIUM"
                        score > 0 -> "LOW"
                        else -> "CLEAN"
                    }
                    "Fraud / risk" to (
                        "IP: ${a.optString("query")} (${a.optString("country")})\n" +
                        "ISP: ${a.optString("isp")} · ${conn.optString("org")}\n" +
                        "ASN: ${a.optString("as")}\n" +
                        flags.joinToString("\n") +
                        "\nRisk score: ${score.coerceAtMost(100)}/100 ($level)\n" +
                        "Note: free flags only; a clean score is not proof " +
                        "a service will accept this egress."
                    )
                }
            }
            ToolButton("Request headers seen by server (httpbin)", busy) {
                run("Headers") {
                    val d = getJson("https://httpbin.org/headers")
                    "Headers" to prettyBody(d.toString())
                }
            }
            ToolButton("UUID + delay test (httpbin)", busy) {
                run("UUID / delay") {
                    val u = getJson("https://httpbin.org/uuid")
                    val started = System.currentTimeMillis()
                    http().request("GET", "https://httpbin.org/delay/2")
                    "UUID / delay" to "UUID: ${u.optString("uuid")}\n" +
                        "2s delay round-trip: ${System.currentTimeMillis() - started} ms"
                }
            }
            HorizontalDivider()
            Text("DNS lookup (dns.google)",
                style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(dnsName, { dnsName = it },
                    label = { Text("Domain") }, singleLine = true,
                    modifier = Modifier.weight(1f))
                listOf("A", "AAAA", "CNAME", "MX", "TXT", "NS").forEach { t ->
                    FilterChip(selected = dnsType == t,
                        onClick = { dnsType = t }, label = { Text(t) })
                }
            }
            ToolButton("Resolve DNS", busy) {
                run("DNS $dnsName $dnsType") {
                    val d = getJson("https://dns.google/resolve?name=" +
                        URLEncoder.encode(dnsName.trim(), "UTF-8") +
                        "&type=$dnsType")
                    val answers = d.optJSONArray("Answer")
                    val lines = if (answers == null || answers.length() == 0) {
                        listOf("No $dnsType records (status ${d.optInt("Status")}).")
                    } else List(answers.length()) { i ->
                        val a = answers.getJSONObject(i)
                        "${a.optString("data")}  (TTL ${a.optInt("TTL")})"
                    }
                    "DNS $dnsName $dnsType" to lines.joinToString("\n")
                }
            }
            HorizontalDivider()
            Text("URL status / headers checker",
                style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(checkUrl, { checkUrl = it },
                label = { Text("URL") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth())
            ToolButton("Check URL (no redirect follow)", busy) {
                run("URL check") {
                    val target = normalizeBrowserUrl(checkUrl)
                        ?: error("Enter a URL")
                    val resp = http().request("GET", target,
                        followRedirects = false)
                    "URL check" to "HTTP ${resp.status} · ${resp.body.size} B · " +
                        "${resp.ms} ms\n" +
                        resp.headers.entries.joinToString("\n") {
                            "${it.key}: ${it.value}"
                        }
                }
            }
            cards.forEach { (title, body) ->
                RelayCard {
                    Column(Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                copyText(context, title, body)
                                onNotice("$title copied")
                            }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.ContentCopy, "Copy result",
                                    modifier = Modifier.size(17.dp))
                            }
                        }
                        Text(body, fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolButton(label: String, busy: String?, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = busy == null,
        modifier = Modifier.fillMaxWidth()) {
        if (busy != null) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, modifier = Modifier.weight(1f))
    }
}

/** Point the (only) WebView at the local HTTP proxy, or clear. */
private fun applyBrowserProxy(useGnet: Boolean, httpPort: Int) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
        LogStore.log("browser", "WebView proxy override unsupported on this device")
        return
    }
    val executor = Executor { it.run() }
    runCatching {
        if (useGnet) {
            val config = ProxyConfig.Builder()
                .addProxyRule("127.0.0.1:$httpPort")
                .build()
            ProxyController.getInstance().setProxyOverride(config, executor) {}
            LogStore.log("browser", "proxy override 127.0.0.1:$httpPort")
        } else {
            ProxyController.getInstance().clearProxyOverride(executor) {}
            LogStore.log("browser", "proxy override cleared")
        }
    }.onFailure {
        LogStore.log("browser", "proxy override: ${it.message}")
    }
}
