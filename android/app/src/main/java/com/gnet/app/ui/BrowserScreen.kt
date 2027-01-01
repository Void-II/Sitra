package com.gnet.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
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
import androidx.compose.material.icons.outlined.KeyboardArrowDown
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import kotlinx.coroutines.delay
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
 * Purpose: pages ride the app's local HTTP proxy (Use Sitra on)
 * -> relay -> selected outbound, so browsing needs no CA
 * installation in other apps / system store. The WebView itself
 * terminates TLS normally; the local proxy only tunnels.
 * Use Sitra off = direct from the app, proxy override cleared.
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

/** Rectangular (near-square) shape for browser selectors/buttons. */
private val RectShape = RoundedCornerShape(4.dp)

private data class SavedTab(val title: String, val url: String, val isHome: Boolean)

private data class SavedSession(
    val tabs: List<SavedTab>, val activeIndex: Int, val homeQuery: String,
)

private object BrowserStore {
    private fun prefs(c: Context) =
        c.getSharedPreferences("gnet_browser", Context.MODE_PRIVATE)

    fun engine(c: Context) = prefs(c).getString("engine", "Google") ?: "Google"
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
        if (saved.isNotEmpty() || prefs(c).contains("shortcuts")) {
            // httpbin was a default once; drop it from saved lists too.
            val cleaned = saved.filterNot {
                it.title.equals("httpbin", ignoreCase = true) ||
                    it.url.contains("httpbin.org", ignoreCase = true)
            }
            if (cleaned.size != saved.size) saveLinks(c, "shortcuts", cleaned)
            return cleaned
        }
        return listOf(
            LinkItem("Wikipedia", "https://en.wikipedia.org"),
            LinkItem("GitHub", "https://github.com"),
            LinkItem("Cloudflare", "https://dash.cloudflare.com"),
            LinkItem("Telegram Web", "https://web.telegram.org"),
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

    /** Last session: tabs (title/url/home), active tab, homepage query.
     *  The search engine persists separately via [engine]/[setEngine]. */
    fun saveSession(c: Context, tabs: List<SavedTab>,
                    activeIndex: Int, homeQuery: String) {
        if (tabs.isEmpty()) return
        val arr = JSONArray()
        tabs.take(30).forEach {
            arr.put(JSONObject().put("t", it.title).put("u", it.url)
                .put("home", it.isHome))
        }
        val o = JSONObject().put("tabs", arr)
            .put("active", activeIndex.coerceIn(0, tabs.lastIndex))
            .put("homeQuery", homeQuery)
        prefs(c).edit().putString("session", o.toString()).apply()
    }

    fun session(c: Context): SavedSession? = runCatching {
        val raw = prefs(c).getString("session", null) ?: return null
        val o = JSONObject(raw)
        val arr = o.optJSONArray("tabs") ?: return null
        val tabs = List(arr.length()) { i ->
            val t = arr.getJSONObject(i)
            SavedTab(t.optString("t"), t.optString("u"),
                t.optBoolean("home", t.optString("u").isBlank()))
        }.filter { it.isHome || it.url.startsWith("http") }
        if (tabs.isEmpty()) null else SavedSession(
            tabs, o.optInt("active", 0).coerceIn(0, tabs.lastIndex),
            o.optString("homeQuery"))
    }.getOrNull()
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
internal fun normalizeBrowserUrl(raw: String, engine: String = "Google"): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.startsWith("http://") || text.startsWith("https://")) return text
    val hostLike = !text.contains(' ') && text.contains('.') &&
        !text.startsWith(".") && text.substringBefore('/').contains('.')
    return if (hostLike) "https://$text" else searchUrl(engine, text)
}

/** HTTP for request builder / tools / downloads, per Use-Sitra. */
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

private class BrowserTab(val id: Int, initialWebView: WebView) {
    // Var, not val: a dead renderer (onRenderProcessGone) or the
    // software-rendering retry replaces the WebView in place;
    // webViewGen keys the AndroidView so Compose re-attaches.
    var webView by mutableStateOf(initialWebView)
    var webViewGen by mutableIntStateOf(0)
    var softwareLayer by mutableStateOf(false)
    // Watchdog: loading far too long, or finished but painted
    // nothing. Either shows a recovery card instead of leaving
    // a blank (in dark/AMOLED: black) page area.
    var stalled by mutableStateOf(false)
    var blankPage by mutableStateOf(false)
    var loadAttempt by mutableIntStateOf(0)
    var title by mutableStateOf("Home")
    var url by mutableStateOf("")
    var isHome by mutableStateOf(true)
    var progress by mutableIntStateOf(0)
    // True from navigation start until finish/error/stop.
    // Progress alone is unreliable (0 -> 100 jumps, 100 before
    // finish, SPA route changes with no progress at all), so
    // the bar keys off this, not the percentage.
    var loading by mutableStateOf(false)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

private class BrowserActions {
    var recreate: (BrowserTab, Boolean) -> Unit = { _, _ -> }
    var newTab: () -> BrowserTab? = { null }
}

private enum class BrowserPanel { NONE, MENU, TABS, HISTORY, BOOKMARKS, REQUESTS, TOOLS, FIND }

/** Detach before destroy: destroying an attached WebView can
 *  leave a dead surface/black area and is documented unsafe. */
private fun destroyWebView(wv: WebView) {
    runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
    runCatching { wv.stopLoading() }
    runCatching { wv.webChromeClient = null }
    runCatching { wv.webViewClient = WebViewClient() }
    runCatching { wv.destroy() }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(vm: GNetViewModel, onExit: () -> Unit = {}) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val useGnet = settings.useGnetFor("browser")
    val proxyRunning = ProxyService.core != null
    val scope = rememberCoroutineScope()

    var engine by remember {
        mutableStateOf(BrowserStore.engine(context)
            .takeIf { it in SEARCH_ENGINES } ?: "Google")
    }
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
    // False until ProxyController confirms the override (it is
    // async): loads before that race it and can go direct on a
    // blocked network, hanging on a blank/black page.
    var proxyReady by remember { mutableStateOf(false) }
    // HTML5 fullscreen video view (no handler = black screen).
    var customView by remember { mutableStateOf<View?>(null) }
    var customViewCallback by remember {
        mutableStateOf<WebChromeClient.CustomViewCallback?>(null)
    }
    // WebView clients outlive the composition that created them;
    // read current values through these, not stale captures.
    val activeIdNow by rememberUpdatedState(activeId)
    val useGnetNow by rememberUpdatedState(useGnet)
    val proxyRunningNow by rememberUpdatedState(proxyRunning)
    val settingsNow by rememberUpdatedState(settings)
    val desktopNow by rememberUpdatedState(desktop)
    val themeBg = MaterialTheme.colorScheme.background.toArgb()
    // Indirection for client callbacks (render-process death,
    // window.open) into functions defined below. Plain holder,
    // not snapshot state: assigned during composition.
    val actions = remember { BrowserActions() }

    fun http() = BrowserHttp(settings, useGnet)
    fun activeTab(): BrowserTab? = tabs.firstOrNull { it.id == activeId } ?: tabs.firstOrNull()

    fun applyUa(tab: BrowserTab) {
        val wv = tab.webView
        val def = WebSettings.getDefaultUserAgent(context)
        wv.getSettings().userAgentString = if (desktopNow) {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0 Safari/537.36"
        } else def
        wv.getSettings().loadWithOverviewMode = desktopNow
        wv.getSettings().useWideViewPort = desktopNow
    }

    /**
     * Build a tab's WebView. [tabRef] because a new tab's client
     * must exist before the tab object does. Layer: NONE (the
     * default; Chromium composites its own surface — forcing
     * LAYER_TYPE_HARDWARE is a known black-screen cause), or
     * SOFTWARE only as the explicit retry after a blank/dead
     * render. Background matches the theme so an unpainted page
     * is the app background, not a transparent hole over the
     * near-black dark/AMOLED root.
     */
    fun buildWebView(tabRef: () -> BrowserTab, softwareLayer: Boolean): WebView {
        return WebView(context).apply {
            setBackgroundColor(themeBg)
            setLayerType(
                if (softwareLayer) View.LAYER_TYPE_SOFTWARE
                else View.LAYER_TYPE_NONE, null)
            getSettings().apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = true
                // window.open / target=_blank -> a real new tab
                // (onCreateWindow below) instead of a silent no-op.
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
                    val tab = tabRef()
                    tab.error = null
                    tab.stalled = false
                    tab.blankPage = false
                    tab.loadAttempt++
                    tab.loading = true
                    tab.progress = 0
                    if (u != null) {
                        tab.url = u; tab.isHome = false
                        if (tab.id == activeIdNow) address = u
                    }
                }
                override fun onPageFinished(view: WebView?, u: String?) {
                    val tab = tabRef()
                    tab.loading = false
                    tab.stalled = false
                    tab.progress = 100
                    if (u != null) {
                        tab.url = u
                        tab.title = view?.title?.takeIf { it.isNotBlank() } ?: u
                        BrowserStore.addHistory(context, tab.title, u)
                        history = BrowserStore.history(context)
                        if (tab.id == activeIdNow) address = u
                    }
                    tab.canBack = view?.canGoBack() == true
                    tab.canForward = view?.canGoForward() == true
                    // Finished but painted nothing (dead surface,
                    // empty body): the page area would just sit
                    // blank/black. Check once, shortly after
                    // finish; SPA content arriving later clears
                    // it via doUpdateVisitedHistory/dismiss.
                    val wv = view
                    if (wv != null && u != null && u.startsWith("http") &&
                        tab.error == null) {
                        val gen = tab.webViewGen
                        scope.launch {
                            delay(1500)
                            if (tab.webViewGen != gen || tab.loading ||
                                tab.error != null || tab.isHome ||
                                tab.url != u) return@launch
                            wv.evaluateJavascript(
                                "(function(){var b=document.body;" +
                                    "var t=b?b.innerText.trim().length:0;" +
                                    "var m=document.querySelectorAll(" +
                                    "'img,canvas,video,svg,iframe,input," +
                                    "button,a').length;" +
                                    "return t+'|'+m;})()"
                            ) { raw ->
                                val parts = raw?.trim('"')?.split("|")
                                val text = parts?.getOrNull(0)?.toIntOrNull()
                                val media = parts?.getOrNull(1)?.toIntOrNull()
                                if (text == 0 && media == 0 &&
                                    tab.webViewGen == gen && !tab.loading) {
                                    tab.blankPage = true
                                    LogStore.log("browser",
                                        "page finished but rendered " +
                                            "nothing: $u")
                                }
                            }
                        }
                    }
                }
                override fun doUpdateVisitedHistory(
                    view: WebView?, u: String?, isReload: Boolean,
                ) {
                    val tab = tabRef()
                    if (u != null) {
                        // SPA pushState / redirect history update:
                        // no onPageStarted or progress follows, so
                        // show the bar here; the fallback effect
                        // hides it if no real load is in flight.
                        if (u != tab.url) {
                            tab.loading = true
                            tab.blankPage = false
                            tab.stalled = false
                        }
                        tab.url = u
                        if (tab.id == activeIdNow) address = u
                    }
                    tab.canBack = view?.canGoBack() == true
                    tab.canForward = view?.canGoForward() == true
                }
                override fun onReceivedError(
                    view: WebView?, request: WebResourceRequest?,
                    err: WebResourceError?,
                ) {
                    val tab = tabRef()
                    if (request?.isForMainFrame == true) {
                        tab.loading = false
                        tab.stalled = false
                        tab.error = when (err?.errorCode) {
                            WebViewClient.ERROR_HOST_LOOKUP ->
                                "Host not found. Check the address, or the " +
                                    "relay/outbound could not resolve it."
                            WebViewClient.ERROR_CONNECT ->
                                "Connection failed. " + if (useGnetNow && !proxyRunningNow)
                                    "Use Sitra is on but the local proxy is not running."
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
                override fun onReceivedHttpError(
                    view: WebView?, request: WebResourceRequest?,
                    response: android.webkit.WebResourceResponse?,
                ) {
                    // Log only: a 403/502 body (e.g. a challenge
                    // page) is real content the user may need;
                    // an empty one trips the blank-page check.
                    if (request?.isForMainFrame == true) {
                        LogStore.log("browser",
                            "HTTP ${response?.statusCode} for ${request.url}")
                    }
                }
                override fun onReceivedSslError(
                    view: WebView?, handler: SslErrorHandler?,
                    err: SslError?,
                ) {
                    // Default cancel with no message left a blank
                    // page. Never proceed past a cert error.
                    val tab = tabRef()
                    handler?.cancel()
                    tab.loading = false
                    tab.stalled = false
                    tab.error = "TLS certificate error for this site " +
                        "(code ${err?.primaryError}). Load cancelled."
                    LogStore.log("browser",
                        "ssl error ${err?.primaryError} for ${err?.url}")
                }
                override fun onRenderProcessGone(
                    view: WebView?, detail: RenderProcessGoneDetail?,
                ): Boolean {
                    // Renderer died (crash/OOM): without this the
                    // WebView stays blank/black forever and every
                    // call on it is a no-op. Recreate + reload.
                    val tab = tabRef()
                    LogStore.log("browser",
                        "render process gone (crashed=" +
                            "${detail?.didCrash()}); recreating tab")
                    actions.recreate(tab, tab.softwareLayer)
                    return true
                }
                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: WebResourceRequest?,
                ): Boolean {
                    val tab = tabRef()
                    val u = request?.url?.toString() ?: return false
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        // Link tap: bar from the tap, not from the
                        // first progress callback.
                        tab.loading = true
                        tab.progress = 0
                        return false
                    }
                    // tel:, mailto:, intent: etc -> external app.
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                    }.onFailure { notice = "No app can open this link." }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    val tab = tabRef()
                    tab.progress = newProgress
                    // 100 does not hide the bar: onPageFinished (or
                    // the fallback effect) does, so redirects and
                    // slow subresources keep it visible.
                    if (newProgress in 1..99) tab.loading = true
                    tab.canBack = view?.canGoBack() == true
                    tab.canForward = view?.canGoForward() == true
                }
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) tabRef().title = title
                }
                override fun onCreateWindow(
                    view: WebView?, isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?,
                ): Boolean {
                    if (!isUserGesture) return false
                    val t = actions.newTab() ?: return false
                    val transport = resultMsg?.obj
                        as? WebView.WebViewTransport ?: return false
                    transport.webView = t.webView
                    resultMsg.sendToTarget()
                    return true
                }
                override fun onShowCustomView(
                    view: View?,
                    callback: CustomViewCallback?,
                ) {
                    if (view == null) {
                        callback?.onCustomViewHidden(); return
                    }
                    customViewCallback?.onCustomViewHidden()
                    customView = view
                    customViewCallback = callback
                }
                override fun onHideCustomView() {
                    customView = null
                    customViewCallback?.onCustomViewHidden()
                    customViewCallback = null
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
                        val resp = BrowserHttp(settingsNow, useGnetNow)
                            .request("GET", downloadUrl, headers)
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
    }

    fun newTab(url: String? = null): BrowserTab {
        val id = nextTabId++
        lateinit var tab: BrowserTab
        tab = BrowserTab(id, buildWebView({ tab }, softwareLayer = false))
        applyUa(tab)
        tabs.add(tab)
        activeId = id
        address = ""
        if (url != null) {
            tab.url = url
            tab.isHome = false
            tab.loading = true
            tab.progress = 0
            // Deferred until the proxy override confirms; the
            // proxy effect loads the active tab then.
            if (proxyReady) tab.webView.loadUrl(url)
        }
        return tab
    }
    actions.newTab = { newTab() }

    /** Replace a tab's WebView (dead renderer / software retry)
     *  and reload its page. History of the old view is lost. */
    fun recreateTab(tab: BrowserTab, softwareLayer: Boolean) {
        val old = tab.webView
        tab.softwareLayer = softwareLayer
        tab.webView = buildWebView({ tab }, softwareLayer)
        tab.webViewGen++
        applyUa(tab)
        tab.webView.getSettings().textZoom = zoomPct
        tab.error = null
        tab.stalled = false
        tab.blankPage = false
        tab.loadAttempt++
        destroyWebView(old)
        if (!tab.isHome && tab.url.isNotBlank()) {
            tab.loading = true
            tab.progress = 0
            if (proxyReady) tab.webView.loadUrl(tab.url)
        }
        LogStore.log("browser",
            "tab recreated (softwareLayer=$softwareLayer)")
    }
    actions.recreate = { t, sw -> recreateTab(t, sw) }

    fun saveSession() {
        if (tabs.isEmpty()) return
        BrowserStore.setEngine(context, engine)
        BrowserStore.saveSession(
            context,
            tabs.map { SavedTab(it.title, it.url, it.isHome) },
            tabs.indexOfFirst { it.id == activeId }.coerceAtLeast(0),
            homeQuery,
        )
    }
    val saveSessionState by rememberUpdatedState { saveSession() }

    // Restore the last session (tabs/URLs/titles, active tab,
    // homepage query; engine was restored from the store above),
    // or start with one homepage tab. Save on leaving the browser
    // (dispose) — the LaunchedEffect below also persists every
    // change, so an app kill/backgrounding keeps the session too.
    DisposableEffect(Unit) {
        if (tabs.isEmpty()) {
            val saved = BrowserStore.session(context)
            if (saved == null) {
                newTab()
            } else {
                homeQuery = saved.homeQuery
                saved.tabs.forEach { st ->
                    // Only the active tab loads now; the rest load
                    // on first selection (relay bandwidth).
                    val t = newTab()
                    t.title = st.title.ifBlank { if (st.isHome) "Home" else st.url }
                    t.url = st.url
                    t.isHome = st.isHome
                }
                val active = tabs[saved.activeIndex.coerceIn(0, tabs.lastIndex)]
                activeId = active.id
                address = if (active.isHome) "" else active.url
                if (!active.isHome && active.url.isNotBlank()) {
                    // Not loaded here: the proxy override is
                    // async and this load used to race it (first
                    // load direct on a blocked network = blank/
                    // black hang). The proxy effect below loads
                    // the active tab once the override confirms.
                    active.loading = true
                    active.progress = 0
                }
            }
        }
        onDispose {
            saveSessionState()
            tabs.forEach { destroyWebView(it.webView) }
            tabs.clear()
            BrowserControl.stop = null
        }
    }
    val activeForSave = activeTab()
    LaunchedEffect(tabs.size, activeId, homeQuery, engine,
        activeForSave?.url, activeForSave?.isHome, activeForSave?.title) {
        saveSession()
    }
    DisposableEffect(useGnet, settings.httpPort) {
        var cancelled = false
        applyBrowserProxy(useGnet, settings.httpPort) {
            // Override actually applied now (async): only then
            // load/reload, never racing it. First entry loads
            // the restored active tab; a toggle/port change
            // reloads the current page on the new route.
            if (!cancelled) {
                proxyReady = true
                activeTab()?.takeIf { !it.isHome && it.url.isNotBlank() }
                    ?.let {
                        it.error = null; it.stalled = false
                        it.blankPage = false
                        it.loading = true; it.progress = 0
                        if (it.webView.url.isNullOrBlank()) {
                            it.webView.loadUrl(it.url)
                        } else it.webView.reload()
                    }
            }
        }
        onDispose {
            cancelled = true
            applyBrowserProxy(false, settings.httpPort) {}
        }
    }
    // Pause/resume with the activity: returning from background
    // with a lost Chromium surface otherwise leaves the page
    // black until a scroll/reload forces a repaint.
    DisposableEffect(Unit) {
        val activity = context as? ComponentActivity
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE ->
                    tabs.forEach { runCatching { it.webView.onPause() } }
                Lifecycle.Event.ON_RESUME -> tabs.forEach {
                    runCatching {
                        it.webView.onResume()
                        it.webView.invalidate()
                    }
                }
                else -> Unit
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    DisposableEffect(tabs.size) {
        BrowserControl.stop = {
            tabs.forEach { it.webView.stopLoading(); it.loading = false }
            toolJob?.cancel()
        }
        onDispose { }
    }

    val tab = activeTab()
    // SPA route changes (and loads whose finish callback never
    // arrives) leave loading=true at progress=100; hide the bar
    // after a short grace period instead of sticking forever.
    // A redirect resets progress to 0, which restarts this effect.
    LaunchedEffect(tab?.id, tab?.loading, tab?.progress) {
        val t = tab ?: return@LaunchedEffect
        if (t.loading && t.progress >= 100) {
            delay(1500)
            if (t.loading && t.progress >= 100) t.loading = false
        }
    }
    // Stall watchdog: a load that never finishes (dead proxy
    // path, hung renderer) must surface a recovery card, not
    // sit blank/black behind a progress bar forever.
    LaunchedEffect(tab?.id, tab?.webViewGen, tab?.loading,
        tab?.loadAttempt) {
        val t = tab ?: return@LaunchedEffect
        if (t.loading && !t.isHome) {
            delay(20_000)
            if (t.loading && !t.isHome) {
                t.stalled = true
                LogStore.log("browser",
                    "load stalled >20s: ${t.url}")
            }
        }
    }
    // Tab switch / recreate re-attaches the WebView; force a
    // resume+repaint so a stale surface does not stay black.
    LaunchedEffect(tab?.id, tab?.webViewGen) {
        tab?.webView?.let {
            runCatching { it.onResume(); it.invalidate() }
        }
    }
    // Always enabled while the browser is open, and composed inside
    // App.kt's stack handler, so back steps exactly one level here
    // and never falls through to the app-level exit/list jump:
    // open panel -> close it; page with history -> one page back;
    // page without history -> homepage; homepage -> utilities list.
    BackHandler {
        when {
            customView != null -> {
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
            }
            panel != BrowserPanel.NONE -> {
                if (panel == BrowserPanel.FIND) tab?.webView?.clearMatches()
                panel = BrowserPanel.NONE
            }
            tab != null && !tab.isHome && tab.canBack -> tab.webView.goBack()
            tab != null && !tab.isHome -> {
                tab.webView.stopLoading()
                tab.loading = false; tab.progress = 0
                tab.isHome = true; tab.title = "Home"; address = ""
                saveSession()
            }
            else -> { saveSession(); onExit() }
        }
    }

    fun load(raw: String) {
        val target = normalizeBrowserUrl(raw, engine) ?: return
        val t = tab ?: newTab()
        t.error = null; t.stalled = false; t.blankPage = false
        t.url = target; t.isHome = false
        t.loading = true; t.progress = 0
        // Before the proxy override confirms, defer: the proxy
        // effect loads the active tab on confirmation.
        if (proxyReady) t.webView.loadUrl(target)
    }
    fun goHome() {
        tab?.let {
            it.webView.stopLoading()
            it.loading = false; it.progress = 0
            it.error = null; it.stalled = false; it.blankPage = false
            it.isHome = true; it.title = "Home"; address = ""
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Header only while browsing / on the homepage: hidden
        // whenever a panel (menu, tabs, history, bookmarks, web
        // requests, API tools, find) is open. No title, route tag
        // or info button here — those live in the browser menu.
        if (panel == BrowserPanel.NONE) {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    // One address/search box everywhere, always in
                    // this header row beside the tab-count/menu
                    // icons — on the homepage too (bound to the
                    // homepage query), not centered on the page.
                    if (tab == null || tab.isHome) {
                        AddressSearchBox(
                            engine = engine,
                            onEngine = {
                                engine = it
                                BrowserStore.setEngine(context, it)
                            },
                            value = homeQuery,
                            onValueChange = { homeQuery = it },
                            onSubmit = {
                                if (homeQuery.isNotBlank()) load(homeQuery)
                            },
                            placeholder = "Search or address",
                            height = 44.dp,
                            imeAction = ImeAction.Search,
                            keyboardType = KeyboardType.Text,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        AddressSearchBox(
                            engine = engine,
                            onEngine = {
                                engine = it
                                BrowserStore.setEngine(context, it)
                            },
                            value = address,
                            onValueChange = { address = it },
                            onSubmit = { load(address) },
                            placeholder = "Address or search",
                            height = 44.dp,
                            imeAction = ImeAction.Go,
                            keyboardType = KeyboardType.Uri,
                            modifier = Modifier.weight(1f),
                        )
                        if (tab.loading) {
                            IconButton(onClick = {
                                tab.webView.stopLoading()
                                tab.loading = false
                            }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Outlined.Close, "Stop loading",
                                    modifier = Modifier.size(19.dp))
                            }
                        } else {
                            IconButton(onClick = {
                                tab.loading = true; tab.progress = 0
                                tab.webView.reload()
                            }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Outlined.Refresh, "Reload",
                                    modifier = Modifier.size(19.dp))
                            }
                        }
                    }
                    IconButton(onClick = { panel = BrowserPanel.TABS },
                        modifier = Modifier.size(36.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Tab, "Tabs",
                                modifier = Modifier.size(20.dp))
                            Text("${tabs.size}",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    IconButton(onClick = { panel = BrowserPanel.MENU },
                        modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.MoreVert, "Browser menu",
                            modifier = Modifier.size(20.dp))
                    }
                }
                if (tab?.loading == true && !tab.isHome) {
                    // Always present while loading: determinate in
                    // 1..99, indeterminate at 0/100 (start, redirect
                    // gaps, SPA changes) instead of disappearing.
                    val pct = tab.progress
                    if (pct in 1..99) {
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth())
                    }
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
                        "Use Sitra is on but the local proxy is not running. " +
                            "Connect the VPN (or start the local proxy), or " +
                            "turn Use Sitra off for Browser in Utilities.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Box(Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)) {
            if (tab == null || tab.isHome) {
                BrowserHome(
                    engine = engine,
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
                key(tab.id, tab.webViewGen) {
                    AndroidView(
                        factory = {
                            (tab.webView.parent as? ViewGroup)
                                ?.removeView(tab.webView)
                            tab.webView
                        },
                        update = { wv ->
                            if (wv.tag != themeBg) {
                                wv.tag = themeBg
                                wv.setBackgroundColor(themeBg)
                            }
                        },
                        modifier = Modifier.fillMaxSize())
                }
                // Recovery card over a failed/stalled/blank page:
                // visible error + retry paths instead of a black
                // rectangle. Dismissible — an error body or a
                // slow SPA may still be usable underneath.
                if (panel == BrowserPanel.NONE &&
                    (tab.error != null || tab.stalled || tab.blankPage)) {
                    Box(Modifier.fillMaxSize().padding(20.dp),
                        contentAlignment = Alignment.Center) {
                        Surface(
                            shape = RectShape,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp,
                                MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(
                                Modifier.padding(16.dp),
                                verticalArrangement =
                                    Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    when {
                                        tab.error != null -> "Page failed to load"
                                        tab.stalled -> "Page is taking too long"
                                        else -> "Page rendered nothing"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    tab.error ?: if (tab.stalled)
                                        "No finish after 20 seconds. " +
                                            "The proxy/relay path may be " +
                                            "down, or the page hung."
                                    else "The page finished loading but " +
                                        "painted no content. A software-" +
                                        "rendering retry often fixes a " +
                                        "blank/black page.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                                Row(
                                    horizontalArrangement =
                                        Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(onClick = {
                                        tab.error = null
                                        tab.stalled = false
                                        tab.blankPage = false
                                        tab.loadAttempt++
                                        tab.loading = true
                                        tab.progress = 0
                                        if (tab.webView.url.isNullOrBlank()) {
                                            tab.webView.loadUrl(tab.url)
                                        } else tab.webView.reload()
                                    }, shape = RectShape) { Text("Reload") }
                                    OutlinedButton(onClick = {
                                        recreateTab(tab,
                                            softwareLayer = true)
                                    }, shape = RectShape) {
                                        Text(if (tab.softwareLayer)
                                            "Recreate page"
                                        else "Software rendering")
                                    }
                                }
                                Row(
                                    horizontalArrangement =
                                        Arrangement.spacedBy(8.dp),
                                ) {
                                    TextButton(onClick = { goHome() }) {
                                        Text("Home")
                                    }
                                    TextButton(onClick = {
                                        tab.error = null
                                        tab.stalled = false
                                        tab.blankPage = false
                                    }) { Text("Dismiss") }
                                }
                            }
                        }
                    }
                }
            }

            // HTML5 fullscreen (video): without hosting this
            // view the player area is simply black.
            customView?.let { cv ->
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    key(cv) {
                        AndroidView(
                            factory = {
                                (cv.parent as? ViewGroup)?.removeView(cv)
                                cv
                            },
                            modifier = Modifier.fillMaxSize())
                    }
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
                            routeTag = when {
                                !useGnet -> "direct"
                                proxyRunning -> "via Sitra proxy"
                                else -> "proxy not running"
                            },
                            routeInfo = "Complete simple browser. With " +
                                "Use Sitra on, pages go through the app's " +
                                "local HTTP proxy (127.0.0.1:" +
                                "${settings.httpPort}), then the relay " +
                                "and selected outbound — no CA " +
                                "installation needed. The VPN or local " +
                                "proxy must be running. Off = direct. " +
                                "Request builder and API tools follow " +
                                "the same switch.",
                            onBack = {
                                tab?.webView?.goBack()
                                panel = BrowserPanel.NONE
                            },
                            onForward = {
                                tab?.webView?.goForward()
                                panel = BrowserPanel.NONE
                            },
                            onExit = { saveSession(); onExit() },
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
                                tab?.takeIf { !it.isHome }?.let {
                                    it.loading = true; it.progress = 0
                                    it.webView.reload()
                                }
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
                                if (!t.isHome && t.url.isNotBlank() &&
                                    t.webView.url.isNullOrBlank()) {
                                    t.loading = true; t.progress = 0
                                    if (proxyReady) t.webView.loadUrl(t.url)
                                }
                                panel = BrowserPanel.NONE
                            },
                            onNew = { newTab(); panel = BrowserPanel.NONE },
                            onCloseTab = { t ->
                                destroyWebView(t.webView)
                                tabs.remove(t)
                                if (tabs.isEmpty()) newTab()
                                else if (activeId == t.id) {
                                    val last = tabs.last()
                                    activeId = last.id
                                    address = if (last.isHome) "" else last.url
                                    if (!last.isHome && last.url.isNotBlank() &&
                                        last.webView.url.isNullOrBlank()) {
                                        last.loading = true; last.progress = 0
                                        if (proxyReady) {
                                            last.webView.loadUrl(last.url)
                                        }
                                    }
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
                            routeLabel = if (useGnet)
                                "via Sitra relay/outbound" else "direct",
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
    engine: String,
    shortcuts: List<LinkItem>, onShortcut: (LinkItem) -> Unit,
    onAddShortcut: (String, String) -> Unit,
    onRemoveShortcut: (LinkItem) -> Unit,
    onOpenPanel: (BrowserPanel) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    // No search box here: it lives in the header row above.
    // Shortcuts sit in the middle (scrolling on their own if
    // there are many); the Requests/API/History/Bookmarks rows
    // are a fixed bar at the very bottom, just above the app's
    // bottom navigation.
    Column(
        Modifier.fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(top = 8.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Weighted box takes all space above the bottom bar and
        // centers the shortcuts in it (the inner column scrolls
        // when they overflow, e.g. while editing). Weighted
        // spacers around a fill=false column would leave the
        // column's unused share as a gap below the bottom bar.
        Box(Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically) {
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
                                    Icon(Icons.Outlined.Delete,
                                        "Remove shortcut",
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
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth())
                OutlinedButton(
                    onClick = {
                        val u = normalizeBrowserUrl(newUrl, engine)
                            ?: return@OutlinedButton
                        onAddShortcut(newTitle.ifBlank { u }, u)
                        newTitle = ""; newUrl = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Add shortcut") }
            }
        }
        }
        // Fixed bottom bar: pinned to the very bottom of the
        // homepage, just above the app's bottom navigation.
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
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
        Spacer(Modifier.height(8.dp))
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

/**
 * The one address/search box: compact rectangular engine dropdown
 * on the left inside the box, square magnifier button on the
 * right inside it. Used in the header row, browsing and on the
 * homepage alike.
 */
@Composable
private fun AddressSearchBox(
    engine: String, onEngine: (String) -> Unit,
    value: String, onValueChange: (String) -> Unit,
    onSubmit: () -> Unit, placeholder: String,
    height: Dp, imeAction: ImeAction, keyboardType: KeyboardType,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RectShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp,
            MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(height),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            var engineMenu by remember { mutableStateOf(false) }
            Box {
                Row(
                    Modifier.height(height)
                        .clickable { engineMenu = true }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(engine, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.width(60.dp))
                    Icon(Icons.Outlined.KeyboardArrowDown,
                        "Search engine", Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = engineMenu,
                    onDismissRequest = { engineMenu = false }) {
                    SEARCH_ENGINES.keys.forEach { name ->
                        DropdownMenuItem(text = { Text(name) },
                            onClick = {
                                onEngine(name); engineMenu = false
                            })
                    }
                }
            }
            Box(Modifier.width(1.dp).height(height)
                .background(MaterialTheme.colorScheme.outlineVariant))
            Box(Modifier.weight(1f).padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BasicTextField(
                    value = value, onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium
                        .copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(
                        MaterialTheme.colorScheme.onSurface),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = keyboardType, imeAction = imeAction),
                    keyboardActions = KeyboardActions(
                        onGo = { onSubmit() },
                        onSearch = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                Modifier.size(height)
                    .background(MaterialTheme.colorScheme.onSurface)
                    .clickable { onSubmit() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Search, "Search",
                    Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.surface)
            }
        }
    }
}

@Composable
private fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector,
                    label: String, enabled: Boolean = true,
                    onClick: () -> Unit) {
    val tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.outlineVariant
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = tint)
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun BrowserMenu(
    tab: BrowserTab?, desktop: Boolean, zoomPct: Int, bookmarked: Boolean,
    routeTag: String, routeInfo: String,
    onBack: () -> Unit, onForward: () -> Unit, onExit: () -> Unit,
    onClose: () -> Unit, onHome: () -> Unit, onNewTab: () -> Unit,
    onBookmark: () -> Unit, onPanel: (BrowserPanel) -> Unit,
    onDesktop: (Boolean) -> Unit, onZoom: (Int) -> Unit,
    onCopyUrl: () -> Unit, onShare: () -> Unit, onExternal: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        PanelHeader("Browser menu", onClose)
        Column(Modifier.verticalScroll(rememberScrollState())) {
            // Route tag + info, moved here from the header.
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallChip(routeTag)
                Spacer(Modifier.weight(1f))
                InfoButton("Browser", routeInfo)
            }
            MenuRow(Icons.AutoMirrored.Outlined.ArrowBack, "Back",
                enabled = tab != null && !tab.isHome && tab.canBack,
                onClick = onBack)
            MenuRow(Icons.AutoMirrored.Outlined.ArrowForward, "Forward",
                enabled = tab != null && !tab.isHome && tab.canForward,
                onClick = onForward)
            MenuRow(Icons.Outlined.Home, "Home", onClick = onHome)
            MenuRow(Icons.Outlined.Add, "New tab", onClick = onNewTab)
            MenuRow(Icons.Outlined.Tab, "Tabs") { onPanel(BrowserPanel.TABS) }
            if (tab != null && !tab.isHome) {
                MenuRow(
                    if (bookmarked) Icons.Outlined.Bookmark
                    else Icons.Outlined.BookmarkBorder,
                    if (bookmarked) "Remove bookmark" else "Bookmark this page",
                    onClick = onBookmark,
                )
                MenuRow(Icons.Outlined.FindInPage, "Find in page") {
                    onPanel(BrowserPanel.FIND)
                }
                MenuRow(Icons.Outlined.ContentCopy, "Copy URL", onClick = onCopyUrl)
                MenuRow(Icons.Outlined.Share, "Share URL", onClick = onShare)
                MenuRow(Icons.Outlined.OpenInNew, "Open in external browser",
                    onClick = onExternal)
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
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            MenuRow(Icons.AutoMirrored.Outlined.ExitToApp,
                "Exit browser", onClick = onExit)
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
                    // Rectangular method dropdown selector.
                    OutlinedButton(onClick = { methodMenu = true },
                        shape = RectShape,
                        modifier = Modifier.requiredHeight(56.dp),
                        contentPadding = PaddingValues(
                            horizontal = 12.dp, vertical = 0.dp)) {
                        Text(method)
                        Icon(Icons.Outlined.KeyboardArrowDown, "Method",
                            Modifier.size(18.dp))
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
                    shape = RectShape,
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
                        if (bodyType == t) {
                            Button(onClick = { bodyType = t },
                                shape = RectShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme
                                        .colorScheme.onSurface,
                                    contentColor = MaterialTheme
                                        .colorScheme.surface)) { Text(t) }
                        } else {
                            OutlinedButton(onClick = { bodyType = t },
                                shape = RectShape) { Text(t) }
                        }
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
                shape = RectShape,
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
    routeLabel: String,
    onClose: () -> Unit, onNotice: (String) -> Unit,
    registerJob: (Job?) -> Unit,
) {
    val context = LocalContext.current
    // Id of the one running tool; only its button spins, the rest
    // are disabled while it runs.
    var busyId by remember { mutableStateOf<String?>(null) }
    // Which input section is open: "dns", "url", or none.
    var openTool by remember { mutableStateOf<String?>(null) }
    var cards by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var dnsName by remember { mutableStateOf("example.com") }
    var dnsType by remember { mutableStateOf("A") }
    var dnsTypeMenu by remember { mutableStateOf(false) }
    var checkUrl by remember { mutableStateOf("https://example.com") }

    fun run(id: String, label: String, block: suspend () -> Pair<String, String>) {
        if (busyId != null) return
        busyId = id
        val job = scope.launch {
            runCatching { block() }
                .onSuccess { cards = listOf(it) + cards }
                .onFailure {
                    cards = listOf(label to "Failed: ${it.message}") + cards
                }
            busyId = null
        }
        registerJob(job)
    }
    suspend fun getJson(url: String,
                        accept: String = "application/json"): JSONObject {
        val resp = http().request("GET", url, mapOf("Accept" to accept))
        if (resp.status !in 200..299) error("HTTP ${resp.status}: ${resp.text.take(200)}")
        return JSONObject(resp.text)
    }

    Column(Modifier.fillMaxSize()) {
        PanelHeader("API tools", onClose) {
            InfoButton("Resolver check",
                "Resolver asks ip-api's EDNS echo for a fresh random " +
                    "hostname, so the answer names the DNS resolver " +
                    "that looked it up on this route (" + routeLabel +
                    ", per the Use Sitra switch) — the relay/outbound's " +
                    "resolver with Sitra on, this network's resolver " +
                    "with it off. It also shows the HTTPS egress IP " +
                    "and Google's DoH resolver egress as a cross-check. " +
                    "It does not prove which resolver the WebView or " +
                    "other apps use for every site, and a resolver " +
                    "pool may answer from a different address each run.")
        }
        // One 16dp horizontal padding and one 8dp spacing (both
        // directions) for the tool row, the DNS/URL input rows
        // and the result cards, so every row lines up exactly.
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // One row of rectangular tool buttons (scrolls sideways
            // if needed). DNS / URL check open their input below.
            Row(
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ToolButton("IP", "ip", busyId) {
                    run("ip", "IP") {
                        val origin = runCatching {
                            getJson("https://httpbin.org/ip").optString("origin")
                        }.getOrDefault("")
                        val d = getJson(
                            "http://ip-api.com/json/?fields=status,message,country," +
                                "regionName,city,zip,lat,lon,timezone,isp,org,as," +
                                "mobile,proxy,hosting,query")
                        "IP" to listOf(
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
                ToolButton("Fraud", "fraud", busyId) {
                    run("fraud", "Fraud") {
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
                        "Fraud" to (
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
                ToolButton("Delay", "delay", busyId) {
                    run("delay", "Delay") {
                        val started = System.currentTimeMillis()
                        http().request("GET", "https://httpbin.org/delay/2")
                        "Delay" to "2s delay round-trip: " +
                            "${System.currentTimeMillis() - started} ms"
                    }
                }
                ToolButton("Headers", "headers", busyId) {
                    run("headers", "Headers") {
                        val d = getJson("https://httpbin.org/headers")
                        "Headers" to prettyBody(d.toString())
                    }
                }
                ToolButton("UUID", "uuid", busyId) {
                    run("uuid", "UUID") {
                        val u = getJson("https://httpbin.org/uuid")
                        "UUID" to "UUID: ${u.optString("uuid")}"
                    }
                }
                ToolButton("DNS", "dns", busyId,
                    selected = openTool == "dns") {
                    openTool = if (openTool == "dns") null else "dns"
                }
                ToolButton("Resolver", "resolver", busyId) {
                    run("resolver", "Resolver") {
                        val lines = mutableListOf("Route: " + routeLabel)
                        var ok = 0
                        // Fresh random name: no cache can hide which
                        // resolver actually looked it up on this route.
                        val rand = (1..32).map {
                            "abcdefghijklmnopqrstuvwxyz0123456789".random()
                        }.joinToString("")
                        runCatching {
                            getJson("http://" + rand +
                                ".edns.ip-api.com/json")
                        }.onSuccess { d ->
                            val dns = d.optJSONObject("dns")
                            if (dns != null &&
                                dns.optString("ip").isNotBlank()) {
                                ok++
                                lines += "Resolver: " + dns.optString("ip")
                                dns.optString("geo").takeIf {
                                    it.isNotBlank()
                                }?.let { lines += "Resolver network: " + it }
                            } else {
                                lines += "Resolver: not reported by " +
                                    "edns.ip-api.com"
                            }
                            d.optJSONObject("edns")?.optString("ip")
                                ?.takeIf { it.isNotBlank() }?.let {
                                    lines += "EDNS client subnet: " + it
                                }
                        }.onFailure {
                            lines += "Resolver: unavailable (" +
                                it.message + ")"
                        }
                        runCatching {
                            getJson("http://ip-api.com/json/?fields=" +
                                "status,query,country,isp,org,as")
                        }.onSuccess { d ->
                            if (d.optString("query").isNotBlank()) {
                                ok++
                                lines += "HTTPS egress: " +
                                    d.optString("query") + " (" +
                                    d.optString("country") + ")"
                                lines += "Egress ISP: " +
                                    d.optString("isp") + " · " +
                                    d.optString("as")
                            }
                        }.onFailure {
                            lines += "HTTPS egress: unavailable (" +
                                it.message + ")"
                        }
                        // Cross-check only: querying dns.google makes
                        // Google the resolver, so this is Google's
                        // DoH egress, not this route's resolver.
                        runCatching {
                            getJson("https://dns.google/resolve?name=" +
                                "o-o.myaddr.l.google.com&type=TXT")
                        }.onSuccess { d ->
                            val a = d.optJSONArray("Answer")
                            val data = if (a != null && a.length() > 0)
                                a.getJSONObject(0).optString("data")
                                    .trim('"') else ""
                            if (data.isNotBlank()) {
                                ok++
                                lines += "Google DoH resolver egress: " +
                                    data + " (cross-check only)"
                            }
                        }.onFailure {
                            lines += "Google DoH check: unavailable (" +
                                it.message + ")"
                        }
                        if (ok == 0) error(
                            "All resolver checks failed on this route")
                        lines += "Note: best effort. This shows the " +
                            "resolver for this check on the route " +
                            "above; it does not prove which resolver " +
                            "the WebView or other apps use per site."
                        "Resolver" to lines.joinToString("\n")
                    }
                }
                ToolButton("URL check", "url", busyId,
                    selected = openTool == "url") {
                    openTool = if (openTool == "url") null else "url"
                }
            }
            if (openTool == "dns") {
                // Same full width and 8dp spacing as the tool
                // buttons row above (both inside the column's
                // 16dp horizontal padding).
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    // Domain box takes all the width; the record
                    // type selector shrinks to its content (no
                    // empty space beside "A"); Resolve is content
                    // width too. All three are 56dp on one
                    // baseline.
                    OutlinedTextField(dnsName, { dnsName = it },
                        label = { Text("Domain") }, singleLine = true,
                        shape = RectShape,
                        modifier = Modifier.weight(1f).requiredHeight(56.dp))
                    Box {
                        OutlinedButton(onClick = { dnsTypeMenu = true },
                            shape = RectShape,
                            modifier = Modifier.requiredHeight(56.dp),
                            contentPadding = PaddingValues(
                                horizontal = 12.dp, vertical = 0.dp)) {
                            Text(dnsType, maxLines = 1)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Outlined.KeyboardArrowDown,
                                "Record type", Modifier.size(18.dp))
                        }
                        DropdownMenu(expanded = dnsTypeMenu,
                            onDismissRequest = { dnsTypeMenu = false }) {
                            listOf("A", "AAAA", "CNAME", "MX", "TXT", "NS")
                                .forEach { t ->
                                    DropdownMenuItem(text = { Text(t) },
                                        onClick = {
                                            dnsType = t; dnsTypeMenu = false
                                        })
                                }
                        }
                    }
                    ToolButton("Resolve", "dns-resolve", busyId,
                        height = 56.dp) {
                        run("dns-resolve", "DNS $dnsName $dnsType") {
                            val d = getJson("https://dns.google/resolve?name=" +
                                URLEncoder.encode(dnsName.trim(), "UTF-8") +
                                "&type=$dnsType")
                            val answers = d.optJSONArray("Answer")
                            val lines = if (answers == null ||
                                answers.length() == 0) {
                                listOf("No $dnsType records " +
                                    "(status ${d.optInt("Status")}).")
                            } else List(answers.length()) { i ->
                                val a = answers.getJSONObject(i)
                                "${a.optString("data")}  (TTL ${a.optInt("TTL")})"
                            }
                            "DNS $dnsName $dnsType" to lines.joinToString("\n")
                        }
                    }
                }
            }
            if (openTool == "url") {
                // Same alignment as the DNS row: URL box takes
                // the width, Check is content width, both 56dp
                // on one baseline, 8dp spacing, full width.
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(checkUrl, { checkUrl = it },
                        label = { Text("URL") }, singleLine = true,
                        shape = RectShape,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri),
                        modifier = Modifier.weight(1f).requiredHeight(56.dp))
                    ToolButton("Check", "url-check", busyId,
                        height = 56.dp) {
                        run("url-check", "URL check") {
                            val target = normalizeBrowserUrl(checkUrl)
                                ?: error("Enter a URL")
                            val resp = http().request("GET", target,
                                followRedirects = false)
                            "URL check" to "HTTP ${resp.status} · " +
                                "${resp.body.size} B · ${resp.ms} ms\n" +
                                resp.headers.entries.joinToString("\n") {
                                    "${it.key}: ${it.value}"
                                }
                        }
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

/**
 * Rectangular API-tool button. Spinner only on the tapped/running
 * button ([id] == [busyId]); every button is disabled while any
 * tool runs.
 */
@Composable
private fun ToolButton(label: String, id: String, busyId: String?,
                       selected: Boolean = false, height: Dp = 44.dp,
                       onClick: () -> Unit) {
    val content: @Composable () -> Unit = {
        if (busyId == id) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, maxLines = 1)
    }
    if (selected) {
        Button(onClick = onClick, enabled = busyId == null,
            shape = RectShape, modifier = Modifier.requiredHeight(height),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.onSurface,
                contentColor = MaterialTheme.colorScheme.surface),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
        ) { content() }
    } else {
        OutlinedButton(onClick = onClick, enabled = busyId == null,
            shape = RectShape, modifier = Modifier.requiredHeight(height),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
        ) { content() }
    }
}

/** Point the (only) WebView at the local HTTP proxy, or clear.
 *  [onApplied] runs on the main thread only once the override
 *  is actually in effect — loads must wait for it, the call
 *  itself is async. Unsupported/failure still calls back (page
 *  then goes direct, as before) so the browser never wedges. */
private fun applyBrowserProxy(
    useGnet: Boolean, httpPort: Int, onApplied: () -> Unit,
) {
    val main = Handler(Looper.getMainLooper())
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
        LogStore.log("browser", "WebView proxy override unsupported on this device")
        main.post(onApplied)
        return
    }
    val executor = Executor { main.post(it) }
    runCatching {
        if (useGnet) {
            val config = ProxyConfig.Builder()
                .addProxyRule("127.0.0.1:$httpPort")
                .build()
            ProxyController.getInstance()
                .setProxyOverride(config, executor) { onApplied() }
            LogStore.log("browser", "proxy override 127.0.0.1:$httpPort")
        } else {
            ProxyController.getInstance()
                .clearProxyOverride(executor) { onApplied() }
            LogStore.log("browser", "proxy override cleared")
        }
    }.onFailure {
        LogStore.log("browser", "proxy override: ${it.message}")
        main.post(onApplied)
    }
}
