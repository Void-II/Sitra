package com.gnet.app.download

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * GitHub Actions side of the pipeline (path B). The app:
 *  1. POST /repos/{repo}/dispatches  event_type=gnet-download,
 *     client_payload={url, job_id, split_mb, encrypt, drive_folder_id}
 *     (the passphrase is NOT sent; the workflow reads the repo secret
 *     GNET_DOWNLOAD_PASSPHRASE, which must match the app value).
 *  2. Polls workflow runs (event=repository_dispatch) for the run whose
 *     name contains the job id (workflow sets run-name accordingly).
 *  3. On success, downloads the `manifest-<job_id>` artifact zip and
 *     parses manifest.json (Drive file ids for the parts).
 * Direct HTTPS to api.github.com — if GitHub is filtered on the user's
 * network this fails with a clear error; the range-relay path remains.
 */
object GitHubPipeline {

    data class RunInfo(
        val id: Long,
        val status: String,      // queued | in_progress | completed
        val conclusion: String,  // success | failure | cancelled | ""
        val htmlUrl: String,
    )

    fun dispatch(
        config: PipelineConfig,
        job: DownloadJob,
    ) {
        val payload = JSONObject().apply {
            put("event_type", "gnet-download")
            put("client_payload", JSONObject().apply {
                put("url", job.url)
                put("job_id", job.id)
                put("split_mb", job.splitMb)
                put("encrypt", job.encrypted)
                put("drive_folder_id", config.driveFolderId)
            })
        }
        val (code, body) = request(
            config, "POST",
            "https://api.github.com/repos/${config.repo}/dispatches",
            payload.toString(),
        )
        if (code != 204) {
            throw IOException(
                "GitHub dispatch failed (HTTP $code): ${body.take(200)}",
            )
        }
    }

    /** Latest repository_dispatch run whose name carries [jobId]. */
    fun findRun(
        config: PipelineConfig,
        jobId: String,
        dispatchedAtMs: Long,
    ): RunInfo? {
        val (code, body) = request(
            config, "GET",
            "https://api.github.com/repos/${config.repo}" +
                "/actions/runs?event=repository_dispatch&per_page=20",
            null,
        )
        if (code != 200) {
            throw IOException(
                "GitHub runs query failed (HTTP $code): ${body.take(200)}",
            )
        }
        val runs = JSONObject(body).optJSONArray("workflow_runs")
            ?: return null
        var best: RunInfo? = null
        var newestAfterDispatch: RunInfo? = null
        for (i in 0 until runs.length()) {
            val run = runs.getJSONObject(i)
            val name = run.optString("name") + " " +
                run.optString("display_title")
            val createdMs = parseIsoMs(run.optString("created_at"))
            if (createdMs >= dispatchedAtMs - 5 * 60_000) {
                val candidate = RunInfo(
                    id = run.optLong("id"),
                    status = run.optString("status"),
                    conclusion = run.optString("conclusion"),
                    htmlUrl = run.optString("html_url"),
                )
                if (newestAfterDispatch == null ||
                    candidate.id > newestAfterDispatch.id
                ) {
                    newestAfterDispatch = candidate
                }
            }
            if (jobId !in name) continue
            // Ignore runs from an earlier dispatch of the same job id
            // (job ids are unique per job, so this is just belt & braces
            // against clock skew: allow 5 min slack).
            val created = parseIsoMs(run.optString("created_at"))
            if (created > 0 && created < dispatchedAtMs - 5 * 60_000) {
                continue
            }
            val info = RunInfo(
                id = run.optLong("id"),
                status = run.optString("status"),
                conclusion = run.optString("conclusion"),
                htmlUrl = run.optString("html_url"),
            )
            if (best == null || info.id > best.id) best = info
        }
        // Fallback if run-name did not expand the payload: the newest
        // dispatch run created after we dispatched.
        return best ?: newestAfterDispatch
    }

    fun getRun(config: PipelineConfig, runId: Long): RunInfo {
        val (code, body) = request(
            config, "GET",
            "https://api.github.com/repos/${config.repo}" +
                "/actions/runs/$runId",
            null,
        )
        if (code != 200) {
            throw IOException(
                "GitHub run query failed (HTTP $code): ${body.take(200)}",
            )
        }
        val run = JSONObject(body)
        return RunInfo(
            id = run.optLong("id"),
            status = run.optString("status"),
            conclusion = run.optString("conclusion"),
            htmlUrl = run.optString("html_url"),
        )
    }

    /** Download + parse manifest.json from the run's artifacts. */
    fun fetchManifest(
        config: PipelineConfig,
        runId: Long,
        jobId: String,
    ): JSONObject {
        val (code, body) = request(
            config, "GET",
            "https://api.github.com/repos/${config.repo}" +
                "/actions/runs/$runId/artifacts?per_page=20",
            null,
        )
        if (code != 200) {
            throw IOException(
                "GitHub artifacts query failed (HTTP $code): " +
                    body.take(200),
            )
        }
        val artifacts = JSONObject(body).optJSONArray("artifacts")
            ?: throw IOException("No artifacts on the workflow run")
        var artifactId = 0L
        for (i in 0 until artifacts.length()) {
            val a = artifacts.getJSONObject(i)
            if (a.optString("name") == "manifest-$jobId" &&
                !a.optBoolean("expired")
            ) {
                artifactId = a.optLong("id")
                break
            }
        }
        if (artifactId == 0L) {
            throw IOException(
                "Manifest artifact not found (expired or workflow " +
                    "did not upload it)",
            )
        }
        val zipBytes = downloadBytes(
            config,
            "https://api.github.com/repos/${config.repo}" +
                "/actions/artifacts/$artifactId/zip",
        )
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.endsWith("manifest.json")) {
                    return JSONObject(
                        zip.readBytes().toString(Charsets.UTF_8),
                    )
                }
                entry = zip.nextEntry
            }
        }
        throw IOException("manifest.json missing inside the artifact")
    }

    // ── HTTP plumbing ────────────────────────────────────────────────────

    private fun open(
        config: PipelineConfig,
        method: String,
        url: String,
    ): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("Authorization", "Bearer ${config.pat}")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "Sitra")
        }

    private fun request(
        config: PipelineConfig,
        method: String,
        url: String,
        jsonBody: String?,
    ): Pair<Int, String> {
        val conn = open(config, method, url)
        if (jsonBody != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use {
                it.write(jsonBody.toByteArray(Charsets.UTF_8))
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream
        else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        return code to text
    }

    /** GET bytes, following redirects manually and dropping the
     *  Authorization header once we leave api.github.com (artifact zips
     *  redirect to signed storage URLs). */
    private fun downloadBytes(
        config: PipelineConfig,
        startUrl: String,
    ): ByteArray {
        var url = startUrl
        repeat(6) {
            val conn = if (url.startsWith("https://api.github.com/")) {
                open(config, "GET", url)
            } else {
                (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "Sitra")
                }
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect without Location")
                }
                url = location
                return@repeat
            }
            if (code != 200) {
                conn.disconnect()
                throw IOException("Download failed (HTTP $code)")
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            return bytes
        }
        throw IOException("Too many redirects")
    }

    private fun parseIsoMs(iso: String): Long = runCatching {
        java.time.Instant.parse(iso).toEpochMilli()
    }.getOrDefault(0L)
}
