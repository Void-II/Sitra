package com.gnet.app.download

import org.json.JSONArray
import org.json.JSONObject
import java.util.BitSet

enum class DownloadKind { RANGE, PIPELINE }

enum class DownloadStatus {
    QUEUED, PROBING, DOWNLOADING, PAUSED, WAITING_PIPELINE,
    FETCHING_PARTS, ASSEMBLING, COMPLETED, FAILED, CANCELLED,
}

/** One part of a pipeline (Actions/Drive) job, from manifest.json. */
data class DownloadPart(
    val index: Int,
    val name: String,
    /** Drive file id (empty until the manifest arrives). */
    val driveId: String = "",
    /** Ciphertext (or raw slice) size in bytes. */
    val size: Long = 0,
    /** SHA-256 hex of the part file as stored on Drive. */
    val sha256: String = "",
    val done: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index); put("name", name); put("driveId", driveId)
        put("size", size); put("sha256", sha256); put("done", done)
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadPart = DownloadPart(
            index = o.optInt("index"),
            name = o.optString("name"),
            driveId = o.optString("driveId"),
            size = o.optLong("size"),
            sha256 = o.optString("sha256"),
            done = o.optBoolean("done"),
        )
    }
}

/**
 * A download job, persisted as JSON (see DownloadStore). For RANGE jobs
 * [doneChunks] is a base64-encoded [BitSet] over [chunkSize]-byte chunks
 * of the target file; the bytes live in downloads/<id>.part. For
 * PIPELINE jobs [parts] mirrors the Actions manifest and part files live
 * in downloads/<id>/part-<index>.
 */
data class DownloadJob(
    val id: String,
    val kind: DownloadKind,
    val url: String,
    val filename: String = "",
    /** Total plaintext size; -1 until probed / manifest known. */
    val size: Long = -1,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val createdAtMs: Long = System.currentTimeMillis(),
    val error: String = "",
    /** Optional user-supplied SHA-256 (hex) of the finished file. */
    val expectedSha256: String = "",
    /** SHA-256 (hex) computed over the finished file. */
    val sha256: String = "",
    // RANGE
    val chunkSize: Int = DEFAULT_CHUNK_BYTES,
    val rangeSupported: Boolean = true,
    val doneChunksB64: String = "",
    /** Outbound id captured at creation ("" = settings selection). */
    val outboundId: String = "",
    // PIPELINE
    val parts: List<DownloadPart> = emptyList(),
    val encrypted: Boolean = true,
    val splitMb: Int = DEFAULT_SPLIT_MB,
    /** Encryption params from the manifest (base64); empty if raw. */
    val encSaltB64: String = "",
    val encNonceBaseB64: String = "",
    val encIterations: Int = 0,
    /** GitHub Actions run id once found (0 = not yet). */
    val runId: Long = 0,
    val dispatchedAtMs: Long = 0,
    /** Fetch Drive parts through the relay instead of directly. */
    val partsViaRelay: Boolean = false,
    /** content:// URI in Downloads after completion ("" = internal only). */
    val savedUri: String = "",
    // Transient progress (not persisted as authoritative state, but kept
    // in the flow copy for the UI; speed/ETA are computed by the manager).
    val speedBps: Long = 0,
) {
    val chunkCount: Int
        get() = if (size <= 0) 0
        else ((size + chunkSize - 1) / chunkSize).toInt()

    fun doneChunkSet(): BitSet =
        if (doneChunksB64.isBlank()) BitSet()
        else BitSet.valueOf(
            android.util.Base64.decode(doneChunksB64, android.util.Base64.DEFAULT),
        )

    /** Bytes safely on disk (range chunks, or finished parts). */
    val downloadedBytes: Long
        get() = when (kind) {
            DownloadKind.RANGE -> {
                if (size <= 0) 0 else {
                    val set = doneChunkSet()
                    var total = 0L
                    var i = set.nextSetBit(0)
                    while (i >= 0 && i < chunkCount) {
                        val start = i.toLong() * chunkSize
                        total += minOf(chunkSize.toLong(), size - start)
                        i = set.nextSetBit(i + 1)
                    }
                    total
                }
            }
            DownloadKind.PIPELINE ->
                parts.filter { it.done }.sumOf { it.size }
        }

    /** Progress denominator: plaintext size, or sum of part sizes. */
    val progressTotal: Long
        get() = when (kind) {
            DownloadKind.RANGE -> size
            DownloadKind.PIPELINE ->
                parts.sumOf { it.size }.takeIf { it > 0 } ?: size
        }

    val progress: Float
        get() {
            val total = progressTotal
            if (total <= 0) return 0f
            return (downloadedBytes.toFloat() / total).coerceIn(0f, 1f)
        }

    val isActive: Boolean
        get() = status in ACTIVE_STATUSES

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind.name); put("url", url)
        put("filename", filename); put("size", size)
        put("status", status.name); put("createdAtMs", createdAtMs)
        put("error", error); put("expectedSha256", expectedSha256)
        put("sha256", sha256); put("chunkSize", chunkSize)
        put("rangeSupported", rangeSupported)
        put("doneChunksB64", doneChunksB64)
        put("outboundId", outboundId)
        put("parts", JSONArray().apply { parts.forEach { put(it.toJson()) } })
        put("encrypted", encrypted); put("splitMb", splitMb)
        put("encSaltB64", encSaltB64)
        put("encNonceBaseB64", encNonceBaseB64)
        put("encIterations", encIterations)
        put("runId", runId); put("dispatchedAtMs", dispatchedAtMs)
        put("partsViaRelay", partsViaRelay); put("savedUri", savedUri)
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 4 * 1024 * 1024
        const val DEFAULT_SPLIT_MB = 100
        val ACTIVE_STATUSES = setOf(
            DownloadStatus.QUEUED, DownloadStatus.PROBING,
            DownloadStatus.DOWNLOADING, DownloadStatus.WAITING_PIPELINE,
            DownloadStatus.FETCHING_PARTS, DownloadStatus.ASSEMBLING,
        )

        fun fromJson(o: JSONObject): DownloadJob {
            val partsArr = o.optJSONArray("parts")
            return DownloadJob(
                id = o.optString("id"),
                kind = runCatching {
                    DownloadKind.valueOf(o.optString("kind"))
                }.getOrDefault(DownloadKind.RANGE),
                url = o.optString("url"),
                filename = o.optString("filename"),
                size = o.optLong("size", -1),
                status = runCatching {
                    DownloadStatus.valueOf(o.optString("status"))
                }.getOrDefault(DownloadStatus.FAILED),
                createdAtMs = o.optLong("createdAtMs"),
                error = o.optString("error"),
                expectedSha256 = o.optString("expectedSha256"),
                sha256 = o.optString("sha256"),
                chunkSize = o.optInt("chunkSize", DEFAULT_CHUNK_BYTES)
                    .coerceIn(256 * 1024, 16 * 1024 * 1024),
                rangeSupported = o.optBoolean("rangeSupported", true),
                doneChunksB64 = o.optString("doneChunksB64"),
                outboundId = o.optString("outboundId"),
                parts = if (partsArr == null) emptyList() else
                    List(partsArr.length()) {
                        DownloadPart.fromJson(partsArr.getJSONObject(it))
                    },
                encrypted = o.optBoolean("encrypted", true),
                splitMb = o.optInt("splitMb", DEFAULT_SPLIT_MB),
                encSaltB64 = o.optString("encSaltB64"),
                encNonceBaseB64 = o.optString("encNonceBaseB64"),
                encIterations = o.optInt("encIterations"),
                runId = o.optLong("runId"),
                dispatchedAtMs = o.optLong("dispatchedAtMs"),
                partsViaRelay = o.optBoolean("partsViaRelay"),
                savedUri = o.optString("savedUri"),
            )
        }
    }
}

/** Pipeline configuration. Secrets live in DownloadStore's encrypted
 *  file, never in the settings JSON / config export. */
data class PipelineConfig(
    /** "owner/repo" of the private download repo. */
    val repo: String = "",
    /** Fine-grained PAT (Actions: read/write on that repo only). */
    val pat: String = "",
    /** Drive folder id the service account uploads into. */
    val driveFolderId: String = "",
    /** Passphrase for part encryption (shared with the workflow run). */
    val passphrase: String = "",
) {
    val isConfigured: Boolean
        get() = repo.contains('/') && pat.isNotBlank() &&
            driveFolderId.isNotBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        put("repo", repo); put("pat", pat)
        put("driveFolderId", driveFolderId); put("passphrase", passphrase)
    }

    companion object {
        fun fromJson(o: JSONObject): PipelineConfig = PipelineConfig(
            repo = o.optString("repo"),
            pat = o.optString("pat"),
            driveFolderId = o.optString("driveFolderId"),
            passphrase = o.optString("passphrase"),
        )
    }
}

/** Downloader preferences (plain, non-secret). */
data class DownloadPrefs(
    val chunkMb: Int = 4,
    val parallelChunks: Int = 3,
    val splitMb: Int = DownloadJob.DEFAULT_SPLIT_MB,
    val encryptParts: Boolean = true,
    val partsViaRelay: Boolean = false,
    val deletePartsAfter: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("chunkMb", chunkMb); put("parallelChunks", parallelChunks)
        put("splitMb", splitMb); put("encryptParts", encryptParts)
        put("partsViaRelay", partsViaRelay)
        put("deletePartsAfter", deletePartsAfter)
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadPrefs = DownloadPrefs(
            chunkMb = o.optInt("chunkMb", 4).coerceIn(1, 16),
            parallelChunks = o.optInt("parallelChunks", 3).coerceIn(1, 4),
            splitMb = o.optInt("splitMb", DownloadJob.DEFAULT_SPLIT_MB)
                .coerceIn(10, 500),
            encryptParts = o.optBoolean("encryptParts", true),
            partsViaRelay = o.optBoolean("partsViaRelay"),
            deletePartsAfter = o.optBoolean("deletePartsAfter", true),
        )
    }
}
