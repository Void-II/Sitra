package com.gnet.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.gnet.app.data.LogStore
import com.gnet.app.service.ProxyService
import java.util.concurrent.Executor

/**
 * Utilities -> Browser: a simple single-tab WebView browser.
 *
 * Routing follows the utility's Use G-net switch:
 * - On: the WebView is pointed at the app's local HTTP proxy
 *   (127.0.0.1:<httpPort>, via androidx.webkit ProxyController),
 *   so pages ride the same relay/outbound path as proxied apps.
 *   That needs the proxy core running (VPN connected or local
 *   proxy started); if it is not running, loads will fail and
 *   the header tag says so instead of silently going direct.
 * - Off: any proxy override is cleared and the WebView connects
 *   directly from the app.
 * ProxyController is process-wide; this browser is the only
 * WebView in the app, and the override is cleared on dispose.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(vm: GNetViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val useGnet = settings.useGnetFor("browser")
    val proxyRunning = ProxyService.core != null

    var address by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val webView = remember {
        WebView(context).apply {
            // getSettings(), not `settings`: the VM settings
            // val in scope would shadow WebView.settings.
            getSettings().apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(
                    view: WebView?, url: String?, favicon: Bitmap?,
                ) {
                    error = null
                    url?.let { address = it }
                }

                override fun onPageFinished(
                    view: WebView?, url: String?,
                ) {
                    url?.let { address = it }
                    canBack = view?.canGoBack() == true
                    canForward = view?.canGoForward() == true
                }

                override fun doUpdateVisitedHistory(
                    view: WebView?, url: String?, isReload: Boolean,
                ) {
                    url?.let { address = it }
                    canBack = view?.canGoBack() == true
                    canForward = view?.canGoForward() == true
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    err: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        error = err?.description?.toString()
                            ?: "Page failed to load"
                        LogStore.log(
                            "browser",
                            "load error: $error " +
                                "(${request.url})",
                        )
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(
                    view: WebView?, newProgress: Int,
                ) {
                    progress = newProgress
                    canBack = view?.canGoBack() == true
                    canForward = view?.canGoForward() == true
                }
            }
        }
    }

    // Apply/clear the local-proxy override with the switch.
    DisposableEffect(useGnet, settings.httpPort) {
        applyBrowserProxy(useGnet, settings.httpPort)
        if (webView.url != null) webView.reload()
        onDispose { applyBrowserProxy(false, settings.httpPort) }
    }
    DisposableEffect(Unit) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }
    // Phone back steps through page history first, then App's
    // handler returns to the Utilities list (one level).
    BackHandler(enabled = canBack) { webView.goBack() }

    fun load(raw: String) {
        val target = normalizeBrowserUrl(raw) ?: return
        error = null
        webView.loadUrl(target)
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UtilityPageHeader(
                "Browser",
                "Simple built-in browser. With Use G-net on, " +
                    "pages go through the app's local HTTP proxy " +
                    "(127.0.0.1:${settings.httpPort}) and so " +
                    "through the relay and selected outbound; " +
                    "the VPN or local proxy must be running. " +
                    "With it off, pages connect directly.",
            ) {
                SmallChip(
                    when {
                        !useGnet -> "direct"
                        proxyRunning -> "via G-net proxy"
                        else -> "proxy not running"
                    },
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = { webView.goBack() },
                    enabled = canBack,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        "Back",
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = { webView.goForward() },
                    enabled = canForward,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowForward,
                        "Forward",
                        modifier = Modifier.size(20.dp),
                    )
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    placeholder = { Text("Address or search") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(
                        onGo = { load(address) },
                    ),
                    modifier = Modifier.weight(1f),
                )
                if (progress in 1..99) {
                    IconButton(
                        onClick = { webView.stopLoading() },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Close, "Stop loading",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    IconButton(
                        onClick = {
                            if (webView.url == null) {
                                load(address)
                            } else {
                                webView.reload()
                            }
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Refresh, "Reload",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            if (progress in 1..99) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (useGnet && !proxyRunning) {
                Text(
                    "Use G-net is on but the local proxy is not " +
                        "running. Connect the VPN (or start the " +
                        "local proxy) first, or turn Use G-net " +
                        "off for Browser in Utilities.",
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** Point the (only) WebView at the local HTTP proxy, or clear. */
private fun applyBrowserProxy(useGnet: Boolean, httpPort: Int) {
    if (!WebViewFeature.isFeatureSupported(
            WebViewFeature.PROXY_OVERRIDE,
        )
    ) {
        LogStore.log(
            "browser",
            "WebView proxy override unsupported on this device",
        )
        return
    }
    val executor = Executor { it.run() }
    runCatching {
        if (useGnet) {
            val config = ProxyConfig.Builder()
                .addProxyRule("127.0.0.1:$httpPort")
                .build()
            ProxyController.getInstance()
                .setProxyOverride(config, executor) {}
            LogStore.log(
                "browser", "proxy override 127.0.0.1:$httpPort",
            )
        } else {
            ProxyController.getInstance()
                .clearProxyOverride(executor) {}
            LogStore.log("browser", "proxy override cleared")
        }
    }.onFailure {
        LogStore.log("browser", "proxy override: ${it.message}")
    }
}

/** Bare host -> https URL; anything with spaces -> search. */
internal fun normalizeBrowserUrl(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.contains(' ') || !text.contains('.')) {
        return "https://duckduckgo.com/?q=" +
            java.net.URLEncoder.encode(text, "UTF-8")
    }
    return if (text.startsWith("http://") ||
        text.startsWith("https://")
    ) {
        text
    } else {
        "https://$text"
    }
}
