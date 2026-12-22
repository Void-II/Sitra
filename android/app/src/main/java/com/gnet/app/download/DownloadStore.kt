package com.gnet.app.download

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistence for the Downloader:
 *  - jobs: filesDir/downloads/jobs.json (plain; no secrets in jobs)
 *  - pipeline config (PAT + passphrase): filesDir/downloads/pipeline.enc,
 *    AES-GCM with an AndroidKeyStore key, same pattern as the admin key
 *    in SettingsStore. Never part of config export.
 *  - prefs: filesDir/downloads/prefs.json (plain)
 * Job payloads live beside jobs.json: <id>.part (range), <id>/part-N
 * (pipeline parts), <id>.out (assembled file before saving).
 */
class DownloadStore(context: Context) {

    val dir: File = File(context.filesDir, "downloads").apply { mkdirs() }
    private val jobsFile = File(dir, "jobs.json")
    private val prefsFile = File(dir, "prefs.json")
    private val pipelineFile = File(dir, "pipeline.enc")

    fun rangeFile(jobId: String): File = File(dir, "$jobId.part")
    fun outputFile(jobId: String): File = File(dir, "$jobId.out")
    fun partsDir(jobId: String): File =
        File(dir, jobId).apply { mkdirs() }
    fun partFile(jobId: String, index: Int): File =
        File(partsDir(jobId), "part-$index")

    @Synchronized
    fun loadJobs(): List<DownloadJob> = runCatching {
        if (!jobsFile.exists()) return emptyList()
        val arr = JSONArray(jobsFile.readText())
        List(arr.length()) { DownloadJob.fromJson(arr.getJSONObject(it)) }
            .filter { it.id.isNotBlank() }
    }.getOrDefault(emptyList())

    @Synchronized
    fun saveJobs(jobs: List<DownloadJob>) {
        val arr = JSONArray().apply { jobs.forEach { put(it.toJson()) } }
        writeAtomic(jobsFile, arr.toString())
    }

    @Synchronized
    fun loadPrefs(): DownloadPrefs = runCatching {
        if (!prefsFile.exists()) DownloadPrefs()
        else DownloadPrefs.fromJson(JSONObject(prefsFile.readText()))
    }.getOrDefault(DownloadPrefs())

    @Synchronized
    fun savePrefs(prefs: DownloadPrefs) =
        writeAtomic(prefsFile, prefs.toJson().toString())

    @Synchronized
    fun loadPipeline(): PipelineConfig = runCatching {
        if (!pipelineFile.exists()) return PipelineConfig()
        val plain = decrypt(pipelineFile.readText().trim())
            ?: return PipelineConfig()
        PipelineConfig.fromJson(JSONObject(plain))
    }.getOrDefault(PipelineConfig())

    @Synchronized
    fun savePipeline(config: PipelineConfig) {
        if (config == PipelineConfig()) {
            pipelineFile.delete()
            return
        }
        writeAtomic(pipelineFile, encrypt(config.toJson().toString()))
    }

    fun deleteJobFiles(job: DownloadJob) {
        rangeFile(job.id).delete()
        outputFile(job.id).delete()
        File(dir, job.id).deleteRecursively()
    }

    private fun writeAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    // ── AndroidKeyStore AES-GCM (mirrors SettingsStore) ─────────────────

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = runCatching {
        val (ivB64, ctB64) = stored.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, secretKey(),
            GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)),
        )
        String(
            cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP)),
            Charsets.UTF_8,
        )
    }.getOrNull()

    companion object {
        private const val KEY_ALIAS = "gnet_download_pipeline"
    }
}
