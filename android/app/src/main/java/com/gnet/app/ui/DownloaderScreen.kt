package com.gnet.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.data.GNetSettings
import com.gnet.app.download.DownloadJob
import com.gnet.app.download.DownloadKind
import com.gnet.app.download.DownloadManager
import com.gnet.app.download.DownloadStatus
import com.gnet.app.download.PipelineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DlFieldShape = RoundedCornerShape(16.dp)

/**
 * Downloader tab (v0.8): range-relay downloads and the GitHub Actions
 * + Drive pipeline. Notes live behind info buttons; rows show clean
 * state only (progress, size, speed), details go to Logs.
 */
@Composable
fun DownloaderScreen(settings: GNetSettings) {
    val jobs by DownloadManager.jobs.collectAsState()
    val prefs by DownloadManager.prefs.collectAsState()
    val pipeline by DownloadManager.pipeline.collectAsState()
    var url by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    var showPipelineSettings by remember { mutableStateOf(false) }
    val urlValid = url.trim().let {
        it.startsWith("http://") || it.startsWith("https://")
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader(
            "Downloader",
            "Two ways to fetch large files.\n\n" +
                "Relay ranges: the app requests the file in byte " +
                "ranges through the relay, so files far larger than " +
                "one relay response arrive in pieces, with resume. " +
                "Each chunk costs one Apps Script item and about one " +
                "Cloudflare request against the daily quotas.\n\n" +
                "GitHub + Drive: a GitHub Action downloads the file, " +
                "optionally encrypts and splits it, and uploads the " +
                "parts to Google Drive; the app then fetches, " +
                "verifies, decrypts and reassembles them. Use this " +
                "when the source blocks the relay or has no Range " +
                "support. Setup steps are in the README.",
        )

        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconCircle(Icons.Outlined.Download)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "New download",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "via " + settings.outboundLabel(
                                settings.selectedOutboundId,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    InfoButton(
                        "New download",
                        "Relay ranges use the currently selected " +
                            "outbound. A Worker outbound is " +
                            "recommended: Apps Script direct may drop " +
                            "the Range header, which the probe detects. " +
                            "Chunk size and parallelism are set below.",
                    )
                }
                OutlinedTextField(
                    url, { url = it },
                    label = { Text("File URL") },
                    placeholder = { Text("https://example.com/file.zip") },
                    singleLine = true,
                    shape = DlFieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    sha, { sha = it },
                    label = { Text("SHA-256 (optional)") },
                    singleLine = true,
                    shape = DlFieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = {
                            DownloadManager.addRangeJob(url, sha)
                            url = ""; sha = ""
                        },
                        enabled = urlValid,
                        shape = PillShape,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Text(
                            "Relay ranges",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (pipeline.isConfigured) {
                                DownloadManager.addPipelineJob(url)
                                url = ""; sha = ""
                            } else {
                                showPipelineSettings = true
                            }
                        },
                        enabled = urlValid,
                        shape = PillShape,
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Text(
                            "GitHub + Drive",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        if (jobs.isEmpty()) {
            EmptyState("No downloads yet")
        } else {
            SectionLabel("Downloads")
            jobs.forEach { job -> DownloadJobCard(job) }
        }

        SectionLabel("Options")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                NumberRow(
                    label = "Chunk size (MB)",
                    value = prefs.chunkMb,
                    info = "Bytes per relay request. Larger chunks " +
                        "mean fewer quota items but a failed chunk " +
                        "re-downloads more. 4 MB is a good default; " +
                        "the relay caps one response well below " +
                        "32 MB.",
                ) {
                    DownloadManager.savePrefs(
                        prefs.copy(chunkMb = it.coerceIn(1, 16)),
                    )
                }
                NumberRow(
                    label = "Parallel chunks",
                    value = prefs.parallelChunks,
                    info = "Chunk requests in flight at once. More " +
                        "parallelism is faster until the relay or " +
                        "quota becomes the bottleneck.",
                ) {
                    DownloadManager.savePrefs(
                        prefs.copy(parallelChunks = it.coerceIn(1, 4)),
                    )
                }
                NumberRow(
                    label = "Pipeline split size (MB)",
                    value = prefs.splitMb,
                    info = "Part size for the GitHub + Drive " +
                        "pipeline. Smaller parts resume better; " +
                        "larger parts mean fewer Drive files.",
                ) {
                    DownloadManager.savePrefs(
                        prefs.copy(splitMb = it.coerceIn(10, 500)),
                    )
                }
                SwitchInfoRow(
                    label = "Encrypt pipeline parts",
                    checked = prefs.encryptParts,
                    info = "AES-256-GCM with a key derived from " +
                        "your passphrase. The same passphrase must " +
                        "be the GNET_DOWNLOAD_PASSPHRASE secret in " +
                        "the download repo; it is never sent by " +
                        "the app.",
                ) {
                    DownloadManager.savePrefs(
                        prefs.copy(encryptParts = it),
                    )
                }
                SwitchInfoRow(
                    label = "Fetch parts via relay",
                    checked = prefs.partsViaRelay,
                    info = "Download Drive parts through the relay " +
                        "in range chunks instead of directly. " +
                        "Slower and quota-heavy; only needed if " +
                        "Drive is unreachable directly.",
                ) {
                    DownloadManager.savePrefs(
                        prefs.copy(partsViaRelay = it),
                    )
                }
                SwitchInfoRow(
                    label = "Delete parts after assembly",
                    checked = prefs.deletePartsAfter,
                    info = "Remove downloaded part files from the " +
                        "phone once the file is assembled. Parts " +
                        "on Drive are not deleted.",
                ) {
                    DownloadManager.savePrefs(
                        prefs.copy(deletePartsAfter = it),
                    )
                }
            }
        }

        SectionLabel("GitHub + Drive pipeline")
        RelayCard {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (pipeline.isConfigured) {
                                pipeline.repo
                            } else {
                                "Not configured"
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            if (pipeline.isConfigured) {
                                "Ready"
                            } else {
                                "Repo, token and Drive folder needed"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    InfoButton(
                        "Pipeline setup",
                        "1. Create a private GitHub repo and copy " +
                            ".github/workflows/gnet-download.yml and " +
                            "scripts/ from this package into it.\n" +
                            "2. Add repo secrets GDRIVE_SA_JSON " +
                            "(service account key) and " +
                            "GNET_DOWNLOAD_PASSPHRASE.\n" +
                            "3. Share a Drive folder with the " +
                            "service account email and paste its " +
                            "folder id here.\n" +
                            "4. Create a fine-grained personal " +
                            "access token for that repo only, with " +
                            "Actions read/write, and paste it here. " +
                            "It is stored encrypted on the phone " +
                            "and never exported.",
                    )
                }
                OutlinedButton(
                    onClick = {
                        showPipelineSettings = !showPipelineSettings
                    },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(
                        if (showPipelineSettings) {
                            "Hide pipeline settings"
                        } else {
                            "Pipeline settings"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (showPipelineSettings) {
                    PipelineSettingsForm(pipeline)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PipelineSettingsForm(current: PipelineConfig) {
    var repo by remember(current.repo) { mutableStateOf(current.repo) }
    var pat by remember(current.pat) { mutableStateOf(current.pat) }
    var folder by remember(current.driveFolderId) {
        mutableStateOf(current.driveFolderId)
    }
    var passphrase by remember(current.passphrase) {
        mutableStateOf(current.passphrase)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            repo, { repo = it },
            label = { Text("Repository (owner/repo)") },
            singleLine = true, shape = DlFieldShape,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            pat, { pat = it },
            label = { Text("GitHub token") },
            singleLine = true, shape = DlFieldShape,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            folder, { folder = it },
            label = { Text("Drive folder ID") },
            singleLine = true, shape = DlFieldShape,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            passphrase, { passphrase = it },
            label = { Text("Encryption passphrase") },
            singleLine = true, shape = DlFieldShape,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                DownloadManager.savePipeline(
                    PipelineConfig(
                        repo = repo.trim(),
                        pat = pat.trim(),
                        driveFolderId = folder.trim(),
                        passphrase = passphrase,
                    ),
                )
            },
            shape = PillShape,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Save pipeline settings", fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun DownloadJobCard(job: DownloadJob) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)
                        ?.use { output ->
                            DownloadManager.finishedFile(job)
                                .inputStream().buffered()
                                .use { it.copyTo(output, 256 * 1024) }
                        }
                }
            }
        }
    }
    RelayCard {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconCircle(Icons.Outlined.Download)
                Column(Modifier.weight(1f)) {
                    Text(
                        job.filename.ifBlank { "Download" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        statusText(job),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (job.status == DownloadStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                SmallChip(
                    if (job.kind == DownloadKind.RANGE) {
                        "Relay"
                    } else {
                        "Pipeline"
                    },
                )
            }
            if (job.isActive || job.status == DownloadStatus.PAUSED) {
                LinearProgressIndicator(
                    progress = { job.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    progressText(job),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    job.isActive -> IconButton(
                        onClick = { DownloadManager.pause(job.id) },
                    ) {
                        Icon(Icons.Outlined.Pause, "Pause")
                    }
                    job.status == DownloadStatus.PAUSED ||
                        job.status == DownloadStatus.FAILED ||
                        job.status == DownloadStatus.CANCELLED ->
                        IconButton(
                            onClick = { DownloadManager.start(job.id) },
                        ) {
                            Icon(
                                if (job.status == DownloadStatus.PAUSED) {
                                    Icons.Outlined.PlayArrow
                                } else {
                                    Icons.Outlined.Refresh
                                },
                                "Resume",
                            )
                        }
                }
                if (job.isActive ||
                    job.status == DownloadStatus.PAUSED
                ) {
                    IconButton(
                        onClick = { DownloadManager.cancel(job.id) },
                    ) {
                        Icon(Icons.Outlined.Close, "Cancel")
                    }
                }
                if (job.status == DownloadStatus.COMPLETED) {
                    if (job.savedUri.isNotBlank()) {
                        IconButton(onClick = {
                            DownloadManager.openIntent(job)?.let {
                                runCatching { context.startActivity(it) }
                            }
                        }) {
                            Icon(Icons.Outlined.OpenInNew, "Open")
                        }
                    }
                    IconButton(onClick = {
                        saveLauncher.launch(
                            job.filename.ifBlank { "download" },
                        )
                    }) {
                        Icon(Icons.Outlined.FolderOpen, "Save to…")
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { DownloadManager.delete(job.id) }) {
                    Icon(Icons.Outlined.Delete, "Delete")
                }
            }
        }
    }
}

private fun statusText(job: DownloadJob): String = when (job.status) {
    DownloadStatus.QUEUED -> "Queued"
    DownloadStatus.PROBING -> "Checking file"
    DownloadStatus.DOWNLOADING -> "Downloading"
    DownloadStatus.PAUSED -> "Paused"
    DownloadStatus.WAITING_PIPELINE -> "Waiting for GitHub Actions"
    DownloadStatus.FETCHING_PARTS -> "Fetching parts"
    DownloadStatus.ASSEMBLING -> "Assembling"
    DownloadStatus.COMPLETED ->
        "Saved" + if (job.size > 0) " · ${formatBytes(job.size)}" else ""
    DownloadStatus.FAILED -> job.error.ifBlank { "Failed" }
    DownloadStatus.CANCELLED -> "Cancelled"
}

private fun progressText(job: DownloadJob): String {
    val done = formatBytes(job.downloadedBytes)
    val total = job.progressTotal
    val sizePart = if (total > 0) "$done of ${formatBytes(total)}"
    else done
    val speed = job.speedBps
    if (speed <= 0 || !job.isActive) return sizePart
    val remaining = if (total > job.downloadedBytes) {
        (total - job.downloadedBytes) / speed
    } else 0
    return "$sizePart · ${formatBytes(speed)}/s · " +
        formatEta(remaining)
}

private fun formatEta(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s left"
    seconds < 3600 -> "${seconds / 60}m left"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m left"
}

@Composable
private fun NumberRow(
    label: String,
    value: Int,
    info: String,
    onChange: (Int) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        InfoButton(label, info)
        OutlinedTextField(
            text,
            {
                text = it.filter { c -> c.isDigit() }
                text.toIntOrNull()?.let(onChange)
            },
            singleLine = true,
            shape = DlFieldShape,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
            ),
            modifier = Modifier.size(width = 84.dp, height = 56.dp),
        )
    }
}

@Composable
private fun SwitchInfoRow(
    label: String,
    checked: Boolean,
    info: String,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        InfoButton(label, info)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
