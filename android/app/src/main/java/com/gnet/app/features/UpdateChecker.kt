package com.gnet.app.features

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.gnet.app.core.RelayClient
import com.gnet.app.core.RelayItem
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.service.ProxyService
import com.gnet.app.ui.InfoButton
import com.gnet.app.ui.RelayCard
import com.gnet.app.ui.SectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Update checker (feature 7): latest GitHub release of Void-II/Sitra.
 * The release metadata is fetched through the relay envelope when a
 * deployment is configured (api.github.com may be unreachable
 * directly on a restricted network), falling back to direct HTTPS.
 * The APK itself downloads directly: relaying tens of MB through the
 * Apps Script envelope would burn quota and hit response limits.
 */
data class ReleaseInfo(
    val tag: String,
    val name: String,
    val notes: String,
    val htmlUrl: String,
    val apkName: String?,
    val apkUrl: String?,
    val apkSize: Long,
    val publishedAt: String,
)

object UpdateChecker {
    const val REPO_URL = "https://github.com/Void-II/Sitra"
    private const val LATEST_URL =
        "https://api.github.com/repos/Void-II/Sitra/releases/latest"
    const val ACTIONS_URL =
        "https://github.com/Void-II/Sitra/actions"
    const val RELEASES_URL =
        "https://github.com/Void-II/Sitra/releases"

    fun currentVersion(context: Context): String = runCatching {
        context.packageManager
            .getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "0"

    /** Numeric dotted compare; "v0.21.0" > "0.20.1". */
    fun isNewer(remote: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v")
            .removePrefix("V")
            .split(".", "-", "+")
            .map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val r = parts(remote)
        val c = parts(current)
        for (i in 0 until maxOf(r.size, c.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = c.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    suspend fun fetchLatest(settings: GNetSettings): ReleaseInfo {
        val body = fetchMetadata(settings)
        val json = JSONObject(body)
        var apkName: String? = null
        var apkUrl: String? = null
        var apkSize = 0L
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkName = name
                    apkUrl = asset.optString("browser_download_url")
                    apkSize = asset.optLong("size")
                    break
                }
            }
        }
        return ReleaseInfo(
            tag = json.optString("tag_name"),
            name = json.optString("name"),
            notes = json.optString("body"),
            htmlUrl = json.optString("html_url", RELEASES_URL),
            apkName = apkName,
            apkUrl = apkUrl?.takeIf { it.isNotBlank() },
            apkSize = apkSize,
            publishedAt = json.optString("published_at"),
        )
    }

    private suspend fun fetchMetadata(
        settings: GNetSettings,
    ): String {
        if (settings.scriptIds.isNotEmpty() &&
            settings.authKey.isNotBlank()
        ) {
            val relay = ProxyService.core?.relay
                ?: RelayClient(settings)
            val outbound = settings.outboundFor("api.github.com")
            val viaRelay = runCatching {
                val result = relay.fetch(
                    RelayItem(
                        url = LATEST_URL,
                        method = "GET",
                        headers = mapOf(
                            "Accept" to "application/vnd.github+json",
                            "User-Agent" to "Sitra update check",
                        ),
                        body = null,
                        contentType = null,
                        outbound = outbound.inlineJson ?: outbound.id,
                        outboundIsInline = outbound.inlineJson != null,
                        immediate = true,
                        singleAttempt = true,
                    ),
                    useCache = false,
                )
                check(result.status in 200..299) {
                    "relay HTTP ${result.status}"
                }
                String(result.body, Charsets.UTF_8)
            }
            viaRelay.getOrNull()?.let { return it }
            LogStore.log(
                "update",
                "relay metadata failed, trying direct: " +
                    viaRelay.exceptionOrNull()?.message,
            )
        }
        return withContext(Dispatchers.IO) {
            val conn = openFollowingRedirects(LATEST_URL)
            try {
                check(conn.responseCode in 200..299) {
                    "GitHub HTTP ${conn.responseCode}"
                }
                conn.inputStream.bufferedReader().readText()
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun openFollowingRedirects(url: String): HttpURLConnection {
        var current = url
        repeat(6) {
            val conn = URL(current).openConnection()
                as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Sitra update check")
            conn.setRequestProperty(
                "Accept", "application/vnd.github+json",
            )
            val code = conn.responseCode
            if (code in 301..308) {
                val next = conn.getHeaderField("Location")
                conn.disconnect()
                if (!next.isNullOrBlank()) {
                    current = next
                    return@repeat
                }
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    /**
     * Download [release]'s APK into Downloads/Sitra and return a Uri
     * the installer can read. Blocking; call on IO. [onProgress]
     * receives 0..1 (or -1 when the size is unknown).
     */
    fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Float) -> Unit,
    ): Uri {
        val url = requireNotNull(release.apkUrl) { "No APK asset" }
        val name = (release.apkName ?: "sitra-${release.tag}.apk")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val conn = openFollowingRedirects(url)
        try {
            check(conn.responseCode in 200..299) {
                "Download HTTP ${conn.responseCode}"
            }
            val total = conn.contentLengthLong
                .takeIf { it > 0 } ?: release.apkSize
            val (out, uri, finish) = openDownloadsSink(context, name)
            var done = 0L
            out.use { sink ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        done += read
                        onProgress(
                            if (total > 0) {
                                done.toFloat() / total
                            } else {
                                -1f
                            },
                        )
                    }
                }
            }
            finish()
            check(done > 0) { "Downloaded file is empty" }
            return uri
        } finally {
            conn.disconnect()
        }
    }

    private fun openDownloadsSink(
        context: Context,
        name: String,
    ): Triple<OutputStream, Uri, () -> Unit> {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(
                    MediaStore.Downloads.MIME_TYPE,
                    "application/vnd.android.package-archive",
                )
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/Sitra",
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values,
            ) ?: throw IllegalStateException(
                "Could not create Downloads/Sitra/$name",
            )
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open $name")
            return Triple(out, uri) {
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
            }
        }
        // API 26-28: public Downloads folder (WRITE_EXTERNAL_STORAGE
        // is declared maxSdkVersion=28 for this path).
        @Suppress("DEPRECATION")
        val dir = File(
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS,
            ),
            "Sitra",
        )
        dir.mkdirs()
        val file = File(dir, name)
        val uri = FileProvider.getUriForFile(
            context,
            context.packageName + ".fileprovider",
            file,
        )
        return Triple(FileOutputStream(file), uri) {}
    }

    fun installIntent(uri: Uri): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                uri, "application/vnd.android.package-archive",
            )
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK,
            )
        }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 ||
            context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Settings section: check, release notes, download + install. */
@Composable
fun UpdateSection(settings: GNetSettings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var release by remember { mutableStateOf<ReleaseInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var downloading by remember { mutableStateOf(false) }
    var downloaded by remember { mutableStateOf<Uri?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    val current = remember { UpdateChecker.currentVersion(context) }

    SectionLabel("Updates")
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row {
                Text(
                    "Sitra $current",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "Updates",
                    "Checks the latest Void-II/Sitra GitHub " +
                        "release. Metadata goes through the " +
                        "relay when a deployment is configured; " +
                        "the APK downloads directly into " +
                        "Downloads/Sitra. Builds that only exist " +
                        "as GitHub Actions artifacts cannot be " +
                        "downloaded by the app (GitHub requires " +
                        "sign-in for artifacts) - use the Actions " +
                        "page in a browser for those.",
                )
            }
            Button(
                onClick = {
                    checking = true
                    error = null
                    scope.launch {
                        runCatching {
                            UpdateChecker.fetchLatest(settings)
                        }.onSuccess { release = it }
                            .onFailure {
                                error = "Check failed: ${it.message}"
                            }
                        checking = false
                    }
                },
                enabled = !checking,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (checking) "Checking..." else "Check for updates")
            }
            error?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            release?.let { rel ->
                val newer = UpdateChecker.isNewer(rel.tag, current)
                Text(
                    when {
                        rel.tag.isBlank() -> "No release found."
                        newer -> "Update available: ${rel.tag}" +
                            if (rel.name.isNotBlank() &&
                                rel.name != rel.tag
                            ) {
                                " - ${rel.name}"
                            } else {
                                ""
                            }
                        else -> "Up to date (latest ${rel.tag})."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (newer) {
                        FontWeight.SemiBold
                    } else {
                        FontWeight.Normal
                    },
                )
                if (rel.notes.isNotBlank()) {
                    Text(
                        rel.notes.take(4000),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
                if (rel.apkUrl == null) {
                    Text(
                        "This release has no APK asset. If the " +
                            "build is only a GitHub Actions " +
                            "artifact, download it from the " +
                            "Actions page (GitHub sign-in needed).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                } else {
                    Text(
                        "${rel.apkName} - " +
                            "${rel.apkSize / 1024 / 1024} MB, " +
                            "saved to Downloads/Sitra",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    if (downloading) {
                        if (progress >= 0f) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        if (downloaded == null) {
                            Button(
                                onClick = {
                                    downloading = true
                                    error = null
                                    progress = -1f
                                    downloadJob = scope.launch {
                                        runCatching {
                                            withContext(
                                                Dispatchers.IO,
                                            ) {
                                                UpdateChecker
                                                    .downloadApk(
                                                        context, rel,
                                                    ) { p ->
                                                        progress = p
                                                    }
                                            }
                                        }.onSuccess {
                                            downloaded = it
                                        }.onFailure {
                                            if (it !is
                                                kotlinx.coroutines
                                                    .CancellationException
                                            ) {
                                                error = "Download " +
                                                    "failed: " +
                                                    it.message
                                            }
                                        }
                                        downloading = false
                                    }
                                },
                                enabled = !downloading,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    if (downloading) {
                                        "Downloading..."
                                    } else {
                                        "Download APK"
                                    },
                                )
                            }
                            if (downloading) {
                                OutlinedButton(
                                    onClick = {
                                        downloadJob?.cancel()
                                    },
                                ) { Text("Cancel") }
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (UpdateChecker
                                            .canInstall(context)
                                    ) {
                                        context.startActivity(
                                            UpdateChecker
                                                .installIntent(
                                                    downloaded!!,
                                                ),
                                        )
                                    } else {
                                        error = "Allow Sitra to " +
                                            "install apps, then " +
                                            "tap Install again."
                                        context.startActivity(
                                            UpdateChecker
                                                .installPermissionIntent(
                                                    context,
                                                ),
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("Install") }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(
                                    UpdateChecker.RELEASES_URL,
                                ),
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Releases") }
                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(UpdateChecker.ACTIONS_URL),
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Actions builds") }
            }
            Text(
                "Actions artifacts need a GitHub sign-in in the " +
                    "browser; the app can only install release APKs.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
