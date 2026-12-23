package com.gnet.app.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.gnet.app.core.CfModelInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** AI utility local state: chat history, prefs, usage ledgers,
 *  Groq model cache. Plain prefs (no secrets — Groq keys live in
 *  the encrypted UtilityAccounts store). */
object AiStore {
    private const val PREFS = "gnet_ai"
    private fun prefs(c: Context) =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class Msg(val role: String, val content: String, val at: Long = System.currentTimeMillis())

    fun history(c: Context): List<Msg> = runCatching {
        val arr = JSONArray(prefs(c).getString("history", "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Msg(o.optString("r"), o.optString("c"), o.optLong("at"))
        }
    }.getOrDefault(emptyList())

    fun saveHistory(c: Context, msgs: List<Msg>) {
        val arr = JSONArray()
        msgs.takeLast(200).forEach { m ->
            arr.put(JSONObject().put("r", m.role)
                .put("c", m.content.take(12000)).put("at", m.at))
        }
        prefs(c).edit().putString("history", arr.toString()).apply()
    }

    fun pref(c: Context, key: String, def: String): String =
        prefs(c).getString("pref:$key", def) ?: def
    fun setPref(c: Context, key: String, value: String) =
        prefs(c).edit().putString("pref:$key", value).apply()

    fun nextRr(c: Context): Int {
        val v = prefs(c).getInt("groqRr", 0)
        prefs(c).edit().putInt("groqRr", v + 1).apply()
        return v
    }

    // Groq model cache: [{id,ctx}], refreshed daily or on demand.
    fun groqModels(c: Context): Pair<List<Pair<String, Int>>, Long> = runCatching {
        val o = JSONObject(prefs(c).getString("groqModels", "{}"))
        val arr = o.optJSONArray("models") ?: JSONArray()
        List(arr.length()) { i ->
            val m = arr.getJSONObject(i)
            m.optString("id") to m.optInt("ctx")
        } to o.optLong("at")
    }.getOrDefault(emptyList<Pair<String, Int>>() to 0L)

    // Cloudflare model catalog cache: [{id,name,task,description}]
    // + fetchedAt epoch ms (0 if never fetched).
    fun cfModels(c: Context): Pair<List<CfModelInfo>, Long> = runCatching {
        val o = JSONObject(prefs(c).getString("cfModels", "{}"))
        val arr = o.optJSONArray("models") ?: JSONArray()
        List(arr.length()) { i ->
            val m = arr.getJSONObject(i)
            CfModelInfo(m.optString("id"), m.optString("name"),
                m.optString("task"), m.optString("description"))
        }.filter { it.id.isNotBlank() } to o.optLong("at")
    }.getOrDefault(emptyList<CfModelInfo>() to 0L)

    fun saveCfModels(c: Context, models: List<CfModelInfo>) {
        val arr = JSONArray()
        models.forEach { m ->
            arr.put(JSONObject().put("id", m.id).put("name", m.name)
                .put("task", m.task).put("description", m.description))
        }
        prefs(c).edit().putString("cfModels",
            JSONObject().put("at", System.currentTimeMillis())
                .put("models", arr).toString()).apply()
    }

    fun saveGroqModels(c: Context, models: List<Pair<String, Int>>) {
        val arr = JSONArray()
        models.forEach { (id, ctx) ->
            arr.put(JSONObject().put("id", id).put("ctx", ctx))
        }
        prefs(c).edit().putString("groqModels",
            JSONObject().put("at", System.currentTimeMillis())
                .put("models", arr).toString()).apply()
    }

    /** One day of the local ledger (bot parity: CF binding/REST does
     *  not expose account quota, so the app counts its own calls). */
    data class Day(var req: Int = 0, var neurons: Double = 0.0,
                   var measured: Int = 0,
                   val models: MutableMap<String, IntArray> = mutableMapOf(),
                   val modelNeurons: MutableMap<String, Double> = mutableMapOf(),
                   var warned80: Boolean = false, var warned95: Boolean = false)

    private fun dayKey(prefix: String, date: LocalDate = LocalDate.now()) =
        "$prefix:$date"

    fun day(c: Context, prefix: String, date: LocalDate = LocalDate.now()): Day =
        runCatching {
            val o = JSONObject(prefs(c).getString(dayKey(prefix, date), null)
                ?: return Day())
            val d = Day(o.optInt("req"), o.optDouble("neurons"),
                o.optInt("measured"), warned80 = o.optBoolean("w80"),
                warned95 = o.optBoolean("w95"))
            o.optJSONObject("models")?.let { ms ->
                ms.keys().forEach { k ->
                    val m = ms.optJSONObject(k) ?: JSONObject()
                    d.models[k] = intArrayOf(m.optInt("req"), m.optInt("measured"))
                    d.modelNeurons[k] = m.optDouble("neurons")
                }
            }
            d
        }.getOrDefault(Day())

    private fun saveDay(c: Context, prefix: String, d: Day) {
        val ms = JSONObject()
        d.models.forEach { (k, v) ->
            ms.put(k, JSONObject().put("req", v[0]).put("measured", v[1])
                .put("neurons", d.modelNeurons[k] ?: 0.0))
        }
        prefs(c).edit().putString(dayKey(prefix), JSONObject()
            .put("req", d.req).put("neurons", d.neurons)
            .put("measured", d.measured).put("w80", d.warned80)
            .put("w95", d.warned95).put("models", ms).toString()).apply()
    }

    /** Record a CF call; returns crossed warning thresholds (80/95). */
    fun recordCf(c: Context, model: String, neurons: Double?): List<Int> {
        val d = day(c, "usage")
        d.req++
        val m = d.models.getOrPut(model) { intArrayOf(0, 0) }; m[0]++
        if (neurons != null) {
            d.neurons += neurons; d.measured++; m[1]++
            d.modelNeurons[model] = (d.modelNeurons[model] ?: 0.0) + neurons
        }
        val crossed = mutableListOf<Int>()
        if (!d.warned80 && d.neurons >= 8000) { d.warned80 = true; crossed += 80 }
        if (!d.warned95 && d.neurons >= 9500) { d.warned95 = true; crossed += 95 }
        saveDay(c, "usage", d)
        return crossed
    }

    data class GroqDay(var req: Int = 0, var tin: Long = 0, var tout: Long = 0,
                       var errors: Int = 0,
                       val keys: MutableMap<Int, LongArray> = mutableMapOf(),
                       val rate: MutableMap<Int, String> = mutableMapOf())

    fun groqDay(c: Context): GroqDay = runCatching {
        val o = JSONObject(prefs(c).getString(dayKey("groqusage"), null)
            ?: return GroqDay())
        val d = GroqDay(o.optInt("req"), o.optLong("tin"), o.optLong("tout"),
            o.optInt("errors"))
        o.optJSONObject("keys")?.let { ks ->
            ks.keys().forEach { k ->
                val v = ks.optJSONObject(k) ?: JSONObject()
                d.keys[k.toInt()] = longArrayOf(v.optLong("req"),
                    v.optLong("tin"), v.optLong("tout"), v.optLong("err"))
                v.optString("rate").takeIf { it.isNotBlank() }
                    ?.let { d.rate[k.toInt()] = it }
            }
        }
        d
    }.getOrDefault(GroqDay())

    fun recordGroq(c: Context, keyIndex: Int, tin: Long, tout: Long,
                   error: Boolean, rate: Map<String, String>) {
        val d = groqDay(c)
        d.req++; d.tin += tin; d.tout += tout; if (error) d.errors++
        val k = d.keys.getOrPut(keyIndex) { longArrayOf(0, 0, 0, 0) }
        k[0]++; k[1] += tin; k[2] += tout; if (error) k[3]++
        val rr = rate["x-ratelimit-remaining-requests"]
        val rt = rate["x-ratelimit-remaining-tokens"]
        if (rr != null || rt != null) {
            d.rate[keyIndex] = "remaining ${rr ?: "?"} req / ${rt ?: "?"} tokens"
        }
        val ks = JSONObject()
        d.keys.forEach { (i, v) ->
            ks.put(i.toString(), JSONObject().put("req", v[0]).put("tin", v[1])
                .put("tout", v[2]).put("err", v[3])
                .put("rate", d.rate[i] ?: ""))
        }
        prefs(c).edit().putString(dayKey("groqusage"), JSONObject()
            .put("req", d.req).put("tin", d.tin).put("tout", d.tout)
            .put("errors", d.errors).put("keys", ks).toString()).apply()
    }

    /** Save bytes to Downloads/g-net; returns display path or throws. */
    fun saveToDownloads(c: Context, name: String, bytes: ByteArray,
                        mime: String): String {
        val safe = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^\\w.\\- ]"), "_").take(120).ifBlank { "file" }
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/g-net")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = c.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed")
            c.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: error("Cannot write file")
            values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
            c.contentResolver.update(uri, values, null, null)
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "g-net").apply { mkdirs() }
            File(dir, safe).writeBytes(bytes)
        }
        return "Downloads/g-net/$safe"
    }

    fun cacheFile(c: Context, name: String, bytes: ByteArray): File {
        val dir = File(c.cacheDir, "ai").apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }
}
