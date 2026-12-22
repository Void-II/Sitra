package com.gnet.app.download

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.gnet.app.core.RelayClient
import com.gnet.app.core.RelayItem
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.service.ProxyService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.BitSet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Download engine (both paths) + job registry.
 *
 * Path A (RANGE): probe with `Range: bytes=0-0`, then fetch chunks
 * through the existing relay envelope (Range header forwarded by
 * Code.gs/Worker; 206 + Content-Range preserved). Parallel chunk
 * workers, per-chunk retry/backoff, persisted chunk bitmap for resume.
 * Note on script-direct: UrlFetchApp may drop/ignore Range — the probe
 * detects that (200 instead of 206) and the job fails with a hint to
 * pick a Worker outbound; the Worker path is the supported one.
 *
 * Path B (PIPELINE): dispatch GitHub Actions, poll the run, fetch the
 * manifest artifact, download Drive parts (direct, or via relay range
 * chunks), verify, decrypt/reassemble.
 *
 * A foreground service (DownloadService, dataSync) keeps the process
 * alive while any job is active; the manager starts/stops it.
 */
object DownloadManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context
    private lateinit var store: DownloadStore
    @Volatile private var settingsProvider: () -> GNetSettings =
        { GNetSettings() }

    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs
    private val _prefs = MutableStateFlow(DownloadPrefs())
    val prefs: StateFlow<DownloadPrefs> = _prefs
    private val _pipeline = MutableStateFlow(PipelineConfig())
    val pipeline: StateFlow<PipelineConfig> = _pipeline

    private val running = ConcurrentHashMap<String, Job>()
    private val speedMarks = ConcurrentHashMap<String, Pair<Long, Long>>()

    @Synchronized
    fun init(context: Context, settings: () -> GNetSettings) {
        if (::store.isInitialized) {
            settingsProvider = settings
            return
        }
        appContext = context.applicationContext
        store = DownloadStore(appContext)
        settingsProvider = settings
        _prefs.value = store.loadPrefs()
        _pipeline.value = store.loadPipeline()
        // Jobs that were mid-flight when the process died come back as
        // PAUSED (range/pipeline state is persisted, so resume works).
        _jobs.value = store.loadJobs().map { job ->
            if (job.isActive) job.copy(status = DownloadStatus.PAUSED)
            else job
        }.sortedByDescending { it.createdAtMs }
        persist()
    }

    // ── public API ───────────────────────────────────────────────────────

    fun addRangeJob(url: String, expectedSha256: String = ""): DownloadJob {
        val job = DownloadJob(
            id = newId(),
            kind = DownloadKind.RANGE,
            url = url.trim(),
            filename = filenameFromUrl(url),
            expectedSha256 = expectedSha256.trim().lowercase(),
            chunkSize = _prefs.value.chunkMb * 1024 * 1024,
            outboundId = settingsProvider().selectedOutboundId,
        )
        upsert(job)
        start(job.id)
        return job
    }

    fun addPipelineJob(url: String): DownloadJob {
        val job = DownloadJob(
            id = newId(),
            kind = DownloadKind.PIPELINE,
            url = url.trim(),
            filename = filenameFromUrl(url),
            encrypted = _prefs.value.encryptParts,
            splitMb = _prefs.value.splitMb,
            partsViaRelay = _prefs.value.partsViaRelay,
        )
        upsert(job)
        start(job.id)
        return job
    }

    fun start(jobId: String) {
        if (running.containsKey(jobId)) return
        val job = _jobs.value.firstOrNull { it.id == jobId } ?: return
        if (job.status == DownloadStatus.COMPLETED) return
        running[jobId] = scope.launch {
            try {
                when (job.kind) {
                    DownloadKind.RANGE -> runRangeJob(jobId)
                    DownloadKind.PIPELINE -> runPipelineJob(jobId)
                }
            } catch (e: CancellationException) {
                // Pause/cancel handled by caller via status.
            } catch (e: Exception) {
                LogStore.log("download", "${job.filename}: ${e.message}")
                update(jobId) {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        error = e.message ?: "Download failed",
                        speedBps = 0,
                    )
                }
            } finally {
                running.remove(jobId)
                speedMarks.remove(jobId)
                updateService()
            }
        }
        updateService()
    }

    fun pause(jobId: String) {
        running.remove(jobId)?.cancel()
        update(jobId) {
            if (it.isActive) it.copy(
                status = DownloadStatus.PAUSED, speedBps = 0,
            ) else it
        }
        updateService()
    }

    fun cancel(jobId: String) {
        running.remove(jobId)?.cancel()
        update(jobId) {
            it.copy(status = DownloadStatus.CANCELLED, speedBps = 0)
        }
        updateService()
    }

    fun delete(jobId: String) {
        running.remove(jobId)?.cancel()
        val job = _jobs.value.firstOrNull { it.id == jobId } ?: return
        _jobs.value = _jobs.value.filter { it.id != jobId }
        persist()
        scope.launch { store.deleteJobFiles(job) }
        updateService()
    }

    fun savePrefs(prefs: DownloadPrefs) {
        _prefs.value = prefs
        scope.launch { store.savePrefs(prefs) }
    }

    fun savePipeline(config: PipelineConfig) {
        _pipeline.value = config
        scope.launch { store.savePipeline(config) }
    }

    /** Quota estimate for a range job of [size] bytes (info dialog). */
    fun quotaEstimate(size: Long, chunkSize: Int): Pair<Long, Long> {
        if (size <= 0) return 1L to 1L
        val chunks = (size + chunkSize - 1) / chunkSize
        // Google items: 1 probe + 1 per chunk. Cloudflare requests:
        // about one envelope per chunk (batching may merge some).
        return (chunks + 1) to chunks
    }

    // ── path A: range-relay ──────────────────────────────────────────────

    private suspend fun runRangeJob(jobId: String) {
        var job = current(jobId) ?: return
        if (job.size <= 0 || job.filename.isBlank()) {
            update(jobId) { it.copy(status = DownloadStatus.PROBING) }
            job = probe(job)
            upsert(job)
        }
        if (!job.rangeSupported) {
            // Single-stream fallback only when the whole file fits one
            // relay response comfortably; otherwise point at path B.
            if (job.size in 1..MAX_SINGLE_STREAM_BYTES) {
                downloadSingleStream(job)
                finishRangeJob(jobId)
                return
            }
            throw IOException(
                "Server does not support Range requests (or the " +
                    "Apps Script direct path dropped it). Pick a Worker " +
                    "outbound, or use the GitHub + Drive pipeline.",
            )
        }
        update(jobId) {
            it.copy(status = DownloadStatus.DOWNLOADING, error = "")
        }
        val done = job.doneChunkSet()
        val missing = (0 until job.chunkCount).filter { !done.get(it) }
        val semaphore = Semaphore(_prefs.value.parallelChunks)
        val file = store.rangeFile(jobId)
        coroutineScope {
            missing.map { index ->
                async {
                    semaphore.withPermit {
                        fetchChunkWithRetry(job, index, file)
                        synchronized(done) { done.set(index) }
                        val snapshot = synchronized(done) {
                            Base64.encodeToString(
                                done.toByteArray(), Base64.NO_WRAP,
                            )
                        }
                        update(jobId, persist = true) {
                            it.copy(doneChunksB64 = snapshot)
                        }
                        markSpeed(jobId)
                    }
                }
            }.awaitAll()
        }
        finishRangeJob(jobId)
    }

    private suspend fun probe(job: DownloadJob): DownloadJob {
        val result = relayFetch(
            job,
            headers = mapOf(
                "Range" to "bytes=0-0",
                "Accept-Encoding" to "identity",
            ),
        )
        val headers = result.headers.mapKeys { it.key.lowercase() }
        val filename = filenameFromDisposition(
            headers["content-disposition"],
        ) ?: job.filename.ifBlank { filenameFromUrl(job.url) }
        return when (result.status) {
            206 -> {
                val total = parseContentRangeTotal(
                    headers["content-range"],
                ) ?: throw IOException(
                    "Probe reply had no Content-Range total",
                )
                job.copy(
                    filename = filename, size = total,
                    rangeSupported = true,
                )
            }
            200 -> {
                val total = headers["content-length"]?.toLongOrNull()
                    ?: -1
                // Keep the body if it already is the whole file.
                if (total > 0 && result.body.size.toLong() == total) {
                    store.rangeFile(job.id).writeBytes(result.body)
                    val set = BitSet().apply {
                        set(0, max(1, ((total + job.chunkSize - 1) /
                            job.chunkSize).toInt()))
                    }
                    return job.copy(
                        filename = filename, size = total,
                        rangeSupported = true,
                        doneChunksB64 = Base64.encodeToString(
                            set.toByteArray(), Base64.NO_WRAP,
                        ),
                    )
                }
                job.copy(
                    filename = filename, size = total,
                    rangeSupported = false,
                )
            }
            else -> throw IOException(
                "Probe failed (HTTP ${result.status})",
            )
        }
    }

    private suspend fun fetchChunkWithRetry(
        job: DownloadJob,
        index: Int,
        file: File,
    ) {
        val start = index.toLong() * job.chunkSize
        val end = minOf(job.size - 1, start + job.chunkSize - 1)
        var lastError: Exception? = null
        repeat(MAX_CHUNK_ATTEMPTS) { attempt ->
            try {
                val result = relayFetch(
                    job,
                    headers = mapOf(
                        "Range" to "bytes=$start-$end",
                        "Accept-Encoding" to "identity",
                    ),
                )
                if (result.status != 206) {
                    throw IOException(
                        "Chunk $index: HTTP ${result.status} " +
                            "(expected 206)",
                    )
                }
                val encoding = result.headers.entries
                    .firstOrNull { it.key.equals("content-encoding", true) }
                    ?.value?.lowercase().orEmpty()
                if (encoding.isNotBlank() && encoding != "identity") {
                    throw IOException(
                        "Chunk $index: unexpected content-encoding " +
                            encoding,
                    )
                }
                val expected = (end - start + 1).toInt()
                if (result.body.size != expected) {
                    throw IOException(
                        "Chunk $index: got ${result.body.size} of " +
                            "$expected bytes",
                    )
                }
                withContext(Dispatchers.IO) {
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(start)
                        raf.write(result.body)
                    }
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt < MAX_CHUNK_ATTEMPTS - 1) {
                    delay(1_000L shl attempt)
                }
            }
        }
        throw lastError ?: IOException("Chunk $index failed")
    }

    private suspend fun downloadSingleStream(job: DownloadJob) {
        update(job.id) { it.copy(status = DownloadStatus.DOWNLOADING) }
        val result = relayFetch(
            job,
            headers = mapOf("Accept-Encoding" to "identity"),
        )
        if (result.status !in 200..299) {
            throw IOException("Download failed (HTTP ${result.status})")
        }
        store.rangeFile(job.id).writeBytes(result.body)
        val set = BitSet().apply { set(0, max(1, job.chunkCount)) }
        update(job.id) {
            it.copy(
                size = result.body.size.toLong(),
                doneChunksB64 = Base64.encodeToString(
                    set.toByteArray(), Base64.NO_WRAP,
                ),
            )
        }
    }

    private suspend fun finishRangeJob(jobId: String) {
        val job = current(jobId) ?: return
        val file = store.rangeFile(jobId)
        if (!file.exists() || file.length() != job.size) {
            throw IOException(
                "File incomplete (${file.length()} of ${job.size} bytes)",
            )
        }
        verifyAndSave(job, file)
    }

    // ── path B: Actions + Drive ──────────────────────────────────────────

    private suspend fun runPipelineJob(jobId: String) {
        var job = current(jobId) ?: return
        val config = _pipeline.value
        if (!config.isConfigured) {
            throw IOException(
                "Pipeline not configured (repo, token, Drive folder)",
            )
        }
        if (job.parts.isEmpty()) {
            update(jobId) {
                it.copy(status = DownloadStatus.WAITING_PIPELINE, error = "")
            }
            if (job.dispatchedAtMs == 0L) {
                withContext(Dispatchers.IO) {
                    GitHubPipeline.dispatch(config, job)
                }
                val now = System.currentTimeMillis()
                update(jobId) { it.copy(dispatchedAtMs = now) }
                job = current(jobId) ?: return
                LogStore.log(
                    "download",
                    "pipeline dispatched for ${job.filename}",
                )
            }
            val manifest = awaitManifest(config, job)
            job = applyManifest(job, manifest)
            upsert(job)
        }
        update(jobId) {
            it.copy(status = DownloadStatus.FETCHING_PARTS, error = "")
        }
        fetchParts(job)
        job = current(jobId) ?: return
        update(jobId) { it.copy(status = DownloadStatus.ASSEMBLING) }
        assemble(job)
        val assembled = store.outputFile(jobId)
        verifyAndSave(job, assembled)
        if (_prefs.value.deletePartsAfter) {
            File(store.dir, jobId).deleteRecursively()
        }
    }

    private suspend fun awaitManifest(
        config: PipelineConfig,
        job: DownloadJob,
    ): JSONObject {
        val deadline = System.currentTimeMillis() + PIPELINE_TIMEOUT_MS
        var runId = job.runId
        while (System.currentTimeMillis() < deadline) {
            val run = withContext(Dispatchers.IO) {
                if (runId != 0L) GitHubPipeline.getRun(config, runId)
                else GitHubPipeline.findRun(
                    config, job.id, job.dispatchedAtMs,
                )
            }
            if (run != null) {
                if (run.id != runId) {
                    runId = run.id
                    update(job.id) { it.copy(runId = runId) }
                }
                if (run.status == "completed") {
                    if (run.conclusion != "success") {
                        throw IOException(
                            "Workflow ${run.conclusion.ifBlank { "failed" }}" +
                                " — see ${run.htmlUrl}",
                        )
                    }
                    return withContext(Dispatchers.IO) {
                        GitHubPipeline.fetchManifest(config, runId, job.id)
                    }
                }
            }
            delay(PIPELINE_POLL_MS)
        }
        throw IOException("Timed out waiting for the workflow run")
    }

    private fun applyManifest(
        job: DownloadJob,
        manifest: JSONObject,
    ): DownloadJob {
        val enc = manifest.optJSONObject("encryption")
        val partsArr = manifest.optJSONArray("parts")
            ?: throw IOException("Manifest has no parts")
        val parts = List(partsArr.length()) { i ->
            val p = partsArr.getJSONObject(i)
            DownloadPart(
                index = p.optInt("index", i),
                name = p.optString("name"),
                driveId = p.optString("drive_id"),
                size = p.optLong("size"),
                sha256 = p.optString("sha256"),
                done = store.partFile(job.id, p.optInt("index", i))
                    .let { it.exists() && it.length() == p.optLong("size") },
            )
        }.sortedBy { it.index }
        return job.copy(
            filename = manifest.optString("filename")
                .ifBlank { job.filename },
            size = manifest.optLong("size", job.size),
            sha256 = manifest.optString("sha256"),
            parts = parts,
            encrypted = enc != null,
            encSaltB64 = enc?.optString("salt").orEmpty(),
            encNonceBaseB64 = enc?.optString("nonce_base").orEmpty(),
            encIterations = enc?.optInt(
                "iterations", PartCrypto.DEFAULT_ITERATIONS,
            ) ?: 0,
        )
    }

    private suspend fun fetchParts(job: DownloadJob) {
        val missing = job.parts.filter { !it.done }
        val semaphore = Semaphore(2)
        coroutineScope {
            missing.map { part ->
                async {
                    semaphore.withPermit {
                        fetchPartWithRetry(job, part)
                        update(job.id, persist = true) { current ->
                            current.copy(
                                parts = current.parts.map {
                                    if (it.index == part.index) {
                                        it.copy(done = true)
                                    } else it
                                },
                            )
                        }
                        markSpeed(job.id)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun fetchPartWithRetry(
        job: DownloadJob,
        part: DownloadPart,
    ) {
        var lastError: Exception? = null
        repeat(MAX_CHUNK_ATTEMPTS) { attempt ->
            try {
                val dest = store.partFile(job.id, part.index)
                if (job.partsViaRelay) {
                    fetchPartViaRelay(job, part, dest)
                } else {
                    withContext(Dispatchers.IO) {
                        downloadDriveFile(part.driveId, dest)
                    }
                }
                if (dest.length() != part.size) {
                    throw IOException(
                        "Part ${part.index}: got ${dest.length()} of " +
                            "${part.size} bytes",
                    )
                }
                if (part.sha256.isNotBlank() &&
                    PartCrypto.sha256Hex(dest) != part.sha256.lowercase()
                ) {
                    dest.delete()
                    throw IOException(
                        "Part ${part.index}: checksum mismatch",
                    )
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt < MAX_CHUNK_ATTEMPTS - 1) {
                    delay(1_000L shl attempt)
                }
            }
        }
        throw lastError ?: IOException("Part ${part.index} failed")
    }

    /** Drive direct download with the large-file confirm interstitial. */
    private fun downloadDriveFile(driveId: String, dest: File) {
        require(driveId.isNotBlank()) { "Part has no Drive file id" }
        var url = "https://drive.google.com/uc?export=download" +
            "&id=$driveId&confirm=t"
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        repeat(8) {
            val conn = (URL(url).openConnection() as HttpURLConnection)
                .apply {
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "G-net")
                }
            val code = conn.responseCode
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Drive redirect without Location")
                }
                url = location
                return@repeat
            }
            if (code != 200) {
                conn.disconnect()
                throw IOException("Drive download failed (HTTP $code)")
            }
            val type = conn.contentType.orEmpty().lowercase()
            if ("text/html" in type) {
                // Virus-scan interstitial: pull the confirm form action.
                val html = conn.inputStream.bufferedReader()
                    .use { it.readText() }
                conn.disconnect()
                val action = Regex("""action="([^"]+)"""")
                    .find(html)?.groupValues?.get(1)
                    ?.replace("&amp;", "&")
                val uuid = Regex("""name="uuid" value="([^"]+)"""")
                    .find(html)?.groupValues?.get(1)
                url = when {
                    action != null && uuid != null ->
                        "$action?id=$driveId&export=download" +
                            "&confirm=t&uuid=$uuid"
                    action != null -> action
                    else -> throw IOException(
                        "Drive returned a confirmation page " +
                            "(file may not be shared with the link)",
                    )
                }
                return@repeat
            }
            conn.inputStream.use { input ->
                tmp.outputStream().buffered().use { output ->
                    input.copyTo(output, 256 * 1024)
                }
            }
            conn.disconnect()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return
        }
        throw IOException("Drive download: too many redirects")
    }

    /** Fetch a Drive part through the relay in range chunks. */
    private suspend fun fetchPartViaRelay(
        job: DownloadJob,
        part: DownloadPart,
        dest: File,
    ) {
        val url = "https://drive.google.com/uc?export=download" +
            "&id=${part.driveId}&confirm=t"
        val chunk = _prefs.value.chunkMb * 1024 * 1024
        var offset = 0L
        RandomAccessFile(dest, "rw").use { raf ->
            raf.setLength(0)
            while (offset < part.size) {
                val end = minOf(part.size - 1, offset + chunk - 1)
                val pseudoJob = job.copy(url = url)
                val result = relayFetch(
                    pseudoJob,
                    headers = mapOf(
                        "Range" to "bytes=$offset-$end",
                        "Accept-Encoding" to "identity",
                    ),
                )
                if (result.status != 206) {
                    throw IOException(
                        "Part ${part.index} via relay: HTTP " +
                            "${result.status} (expected 206)",
                    )
                }
                raf.seek(offset)
                raf.write(result.body)
                offset += result.body.size
                if (result.body.isEmpty()) {
                    throw IOException("Part ${part.index}: empty chunk")
                }
            }
        }
    }

    private suspend fun assemble(job: DownloadJob) {
        withContext(Dispatchers.IO) {
            val out = store.outputFile(job.id)
            val key = if (job.encrypted) {
                val passphrase = _pipeline.value.passphrase
                if (passphrase.isBlank()) {
                    throw IOException(
                        "Encryption passphrase not set in pipeline " +
                            "settings",
                    )
                }
                PartCrypto.deriveKey(
                    passphrase,
                    Base64.decode(job.encSaltB64, Base64.DEFAULT),
                    job.encIterations.takeIf { it > 0 }
                        ?: PartCrypto.DEFAULT_ITERATIONS,
                )
            } else null
            val nonceBase = if (job.encrypted) {
                Base64.decode(job.encNonceBaseB64, Base64.DEFAULT)
            } else ByteArray(0)
            out.outputStream().buffered().use { output ->
                for (part in job.parts.sortedBy { it.index }) {
                    val partFile = store.partFile(job.id, part.index)
                    if (!partFile.exists()) {
                        throw IOException("Part ${part.index} missing")
                    }
                    if (key != null) {
                        try {
                            PartCrypto.decryptPart(
                                partFile, part.index, key, nonceBase,
                                output,
                            )
                        } catch (e: Exception) {
                            throw IOException(
                                "Decrypting part ${part.index} failed " +
                                    "(wrong passphrase?)",
                            )
                        }
                    } else {
                        partFile.inputStream().buffered().use {
                            it.copyTo(output, 256 * 1024)
                        }
                    }
                }
            }
        }
    }

    // ── shared ───────────────────────────────────────────────────────────

    private suspend fun verifyAndSave(job: DownloadJob, file: File) {
        val sha = withContext(Dispatchers.IO) { PartCrypto.sha256Hex(file) }
        val expected = job.expectedSha256.ifBlank { job.sha256 }
        if (expected.isNotBlank() && sha != expected.lowercase()) {
            throw IOException(
                "Checksum mismatch (expected ${expected.take(12)}…, " +
                    "got ${sha.take(12)}…)",
            )
        }
        val savedUri = withContext(Dispatchers.IO) {
            saveToDownloads(file, job.filename)
        }
        update(job.id) {
            it.copy(
                status = DownloadStatus.COMPLETED,
                sha256 = sha,
                savedUri = savedUri,
                error = "",
                speedBps = 0,
            )
        }
        LogStore.log("download", "completed ${job.filename}")
    }

    /** Copy into MediaStore Downloads (API 29+); "" when unavailable —
     *  the internal copy stays and the UI offers SAF export. */
    private fun saveToDownloads(file: File, filename: String): String {
        if (Build.VERSION.SDK_INT < 29) return ""
        return runCatching {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS,
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values,
            ) ?: return ""
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().buffered().use {
                    it.copyTo(output, 256 * 1024)
                }
            } ?: return ""
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri.toString()
        }.getOrDefault("")
    }

    /** Internal finished file for SAF export / open fallback. */
    fun finishedFile(job: DownloadJob): File =
        if (job.kind == DownloadKind.RANGE) store.rangeFile(job.id)
        else store.outputFile(job.id)

    fun openIntent(job: DownloadJob): Intent? {
        val uri = job.savedUri.takeIf { it.isNotBlank() }
            ?.let { Uri.parse(it) } ?: return null
        val type = appContext.contentResolver.getType(uri) ?: "*/*"
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private suspend fun relayFetch(
        job: DownloadJob,
        headers: Map<String, String>,
    ): com.gnet.app.core.RelayResult {
        val settings = settingsProvider()
        val relay = ProxyService.core?.relay ?: RelayClient(settings)
        val outboundId = job.outboundId.ifBlank {
            settings.selectedOutboundId
        }
        val outbound = settings.outboundFor(hostOf(job.url))
        val useId = if (job.outboundId.isNotBlank()) outboundId
        else outbound.id
        val item = RelayItem(
            url = job.url,
            method = "GET",
            headers = headers + mapOf("User-Agent" to "G-net"),
            body = null,
            contentType = null,
            followRedirects = true,
            outbound = outbound.inlineJson ?: useId,
            outboundIsInline = outbound.inlineJson != null &&
                job.outboundId.isBlank(),
        )
        return relay.fetch(item, useCache = false)
    }

    // ── registry helpers ─────────────────────────────────────────────────

    private fun current(jobId: String): DownloadJob? =
        _jobs.value.firstOrNull { it.id == jobId }

    private fun upsert(job: DownloadJob) {
        _jobs.value = (listOf(job) +
            _jobs.value.filter { it.id != job.id })
            .sortedByDescending { it.createdAtMs }
        persist()
        updateService()
    }

    private fun update(
        jobId: String,
        persist: Boolean = true,
        transform: (DownloadJob) -> DownloadJob,
    ) {
        _jobs.value = _jobs.value.map {
            if (it.id == jobId) transform(it) else it
        }
        if (persist) persist()
        updateService()
    }

    private fun persist() {
        if (!::store.isInitialized) return
        val snapshot = _jobs.value.map { it.copy(speedBps = 0) }
        scope.launch { store.saveJobs(snapshot) }
    }

    private fun markSpeed(jobId: String) {
        val job = current(jobId) ?: return
        val now = System.currentTimeMillis()
        val bytes = job.downloadedBytes
        val prev = speedMarks.put(jobId, now to bytes)
        if (prev != null && now > prev.first) {
            val bps = (bytes - prev.second) * 1000 / (now - prev.first)
            val smoothed = if (job.speedBps > 0) {
                (job.speedBps * 2 + bps) / 3
            } else bps
            update(jobId, persist = false) {
                it.copy(speedBps = smoothed.coerceAtLeast(0))
            }
        }
    }

    private fun updateService() {
        if (!::appContext.isInitialized) return
        val active = _jobs.value.any { it.isActive }
        if (active) DownloadService.start(appContext)
        else DownloadService.stop(appContext)
    }

    private fun newId(): String =
        UUID.randomUUID().toString().replace("-", "").take(16)

    private fun hostOf(url: String): String =
        runCatching { URL(url).host.lowercase() }.getOrDefault("")

    companion object {
        private const val MAX_CHUNK_ATTEMPTS = 4
        private const val MAX_SINGLE_STREAM_BYTES = 24L * 1024 * 1024
        private const val PIPELINE_POLL_MS = 15_000L
        private const val PIPELINE_TIMEOUT_MS = 6L * 60 * 60 * 1000

        fun filenameFromUrl(url: String): String {
            val path = runCatching { URL(url).path }.getOrDefault("")
            val raw = path.substringAfterLast('/').ifBlank { "download" }
            return sanitizeFilename(
                runCatching {
                    URLDecoder.decode(raw, "UTF-8")
                }.getOrDefault(raw),
            )
        }

        fun filenameFromDisposition(header: String?): String? {
            if (header.isNullOrBlank()) return null
            val star = Regex(
                """filename\*\s*=\s*UTF-8''([^;]+)""",
                RegexOption.IGNORE_CASE,
            ).find(header)?.groupValues?.get(1)
            val plain = Regex(
                """filename\s*=\s*"?([^";]+)"?""",
                RegexOption.IGNORE_CASE,
            ).find(header)?.groupValues?.get(1)
            val name = star ?: plain ?: return null
            return sanitizeFilename(
                runCatching {
                    URLDecoder.decode(name.trim(), "UTF-8")
                }.getOrDefault(name.trim()),
            ).takeIf { it.isNotBlank() }
        }

        fun sanitizeFilename(name: String): String =
            name.replace(Regex("""[/\\:*?"<>|]"""), "_")
                .trim().ifBlank { "download" }

        /** "bytes 0-0/12345" -> 12345; "*" total -> null. */
        fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val total = header.substringAfterLast('/').trim()
            return total.toLongOrNull()
        }
    }
}
