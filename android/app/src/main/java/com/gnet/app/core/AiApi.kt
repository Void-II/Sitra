package com.gnet.app.core

import android.util.Base64
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Catalogs ported from Mahdi's Telegram bot worker. */
object AiCatalog {
    data class Model(val key: String, val id: String, val label: String, val detail: String)
    val chat = listOf(
        Model("smart", "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "Smart Llama 3.3 70B", "Best all-round, high quota burn"),
        Model("fast", "@cf/meta/llama-3.1-8b-instruct-fast", "Fast Llama 3.1 8B", "Quick, low quota burn"),
        Model("qwen", "@cf/qwen/qwen3.8-27b", "Qwen 3.8 27B", "262k context, multilingual"),
        Model("gemma", "@cf/google/gemma-4-26b-a4b-it", "Gemma 4 26B", "MoE, efficient"),
        Model("gptoss", "@cf/openai/gpt-oss-120b", "GPT-OSS 120B", "Deepest reasoning, slowest"),
        Model("coder", "@cf/qwen/qwen2.5-coder-32b-instruct", "Qwen Coder 32B", "Code specialist"),
        Model("glm", "@cf/zai-org/glm-4.7-flash", "GLM-4.7 Flash", "Fast, multilingual, cheap"),
        Model("gptoss20", "@cf/openai/gpt-oss-20b", "GPT-OSS 20B", "Reasoning, faster"),
        Model("scout", "@cf/meta/llama-4-scout-17b-16e-instruct", "Llama 4 Scout", "MoE, multimodal"),
    )
    val vision = listOf(
        Model("moondream", "@cf/moondream/moondream3.1-9B-A2B", "Moondream 3.1", "OCR and visual reasoning"),
        Model("llama", "@cf/meta/llama-3.2-11b-vision-instruct", "Llama 3.2 Vision", "Captioning and visual Q&A"),
    )
    val image = listOf(
        Model("klein", "@cf/black-forest-labs/flux-2-klein-4b", "FLUX.2 klein 4B", "Ultra-fast"),
        Model("klein9", "@cf/black-forest-labs/flux-2-klein-9b", "FLUX.2 klein 9B", "Better quality"),
        Model("dev", "@cf/black-forest-labs/flux-2-dev", "FLUX.2 dev", "Most realistic"),
        Model("schnell", "@cf/black-forest-labs/flux-1-schnell", "FLUX.1 schnell", "Cheapest"),
    )
    const val WHISPER = "@cf/openai/whisper-large-v3-turbo"
    const val NOVA = "@cf/deepgram/nova-3"
    const val TTS_EN = "@cf/deepgram/aura-2-en"
    const val TTS_ES = "@cf/deepgram/aura-2-es"
    const val TRANSLATE = "@cf/meta/m2m100-1.2b"
    val styles = listOf(
        "none" to "", "photo" to ", photorealistic, ultra-detailed, sharp focus, natural lighting, 85mm lens",
        "cinematic" to ", cinematic film still, dramatic lighting, film grain, moody color grading",
        "anime" to ", anime style, Studio Ghibli inspired, cel shading, vibrant colors",
        "digital" to ", digital painting, concept art, highly detailed, dramatic lighting",
        "oil" to ", classical oil painting, visible brushstrokes, canvas texture, chiaroscuro",
        "watercolor" to ", delicate watercolor painting, soft washes, paper texture",
        "cyberpunk" to ", cyberpunk style, neon lights, rain-soaked streets, futuristic",
        "fantasy" to ", epic fantasy art, magical atmosphere, ethereal glow, painterly",
        "render3d" to ", 3D render, octane render, soft studio lighting, CGI",
        "pixel" to ", pixel art, 16-bit retro game style, crisp pixels",
        "sketch" to ", pencil sketch, hand-drawn, fine line work, monochrome",
        "minimal" to ", minimalist design, flat illustration, negative space, clean vector",
        "synthwave" to ", synthwave retro 80s style, neon grid, sunset gradient, chrome",
        "comic" to ", comic book art, bold ink outlines, halftone dots, vibrant pop colors",
    )
    const val SYSTEM = "You are a helpful personal AI assistant in the G-net app. " +
        "Write Markdown: bold key parts, inline code for commands/paths/IDs, fenced code blocks, " +
        "short headings, bullet lists, small tables, > quote for key takeaway. Math as LaTeX. " +
        "Match the user's language, be direct. To give a downloadable file emit a fenced block " +
        "```file:name.ext ... ``` and keep a short summary outside. Never invent file contents " +
        "marked unavailable."
}

/** Generic HTTP honoring Use-G-net (relay envelope vs direct). */
class AiHttp(private val settings: GNetSettings, private val useGnet: Boolean) {
    data class Resp(val status: Int, val body: ByteArray, val headers: Map<String, String>) {
        val text get() = body.toString(Charsets.UTF_8)
    }
    suspend fun request(method: String, url: String, headers: Map<String, String>,
                        body: ByteArray? = null, contentType: String = "application/json"): Resp {
        val h = headers + mapOf("Accept-Encoding" to "identity")
        val resp = if (useGnet) {
            val relay = RelayClient(settings.copy(parallelRelay = false))
            val r = relay.fetch(RelayItem(url = url, method = method, headers = h, body = body,
                contentType = contentType, followRedirects = false,
                outbound = settings.selectedOutboundId.ifBlank { "direct" },
                readTimeoutMs = 120_000, fetchTimeoutMs = 110_000,
                immediate = true, singleAttempt = true, skipBlacklist = true), useCache = false)
            Resp(r.status, r.body, r.headers)
        } else withContext(Dispatchers.IO) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = method; c.connectTimeout = 20_000; c.readTimeout = 110_000
            c.instanceFollowRedirects = false
            h.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) { c.doOutput = true; c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) } }
            val st = c.responseCode
            val bytes = (if (st in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            val hdrs = c.headerFields.entries.mapNotNull { (k, v) ->
                if (k == null) null else k.lowercase() to v.joinToString(",") }.toMap()
            c.disconnect(); Resp(st, bytes, hdrs)
        }
        LogStore.log("ai", "$method ${url.substringBefore('?')} -> HTTP ${resp.status} (${resp.body.size}B, ${if (useGnet) "relay" else "direct"})")
        return resp
    }
}

/** Cloudflare Workers AI over REST (token auth). Note: REST differs
 *  from the Worker binding — image/TTS may return raw bytes instead
 *  of {result:{image|audio:base64}}; both shapes are handled. */
class CfAi(private val http: AiHttp, private val token: String, private val accountId: String) {
    private suspend fun run(model: String, payload: JSONObject): AiHttp.Resp {
        val r = http.request("POST",
            "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/$model",
            mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
            payload.toString().toByteArray())
        if (r.status !in 200..299) throw IOException(cfError(r))
        return r
    }
    private fun cfError(r: AiHttp.Resp): String {
        val o = runCatching { JSONObject(r.text) }.getOrNull()
        val msg = o?.optJSONArray("errors")?.optJSONObject(0)?.optString("message").orEmpty()
        return if (msg.isNotBlank()) "Cloudflare: $msg" else "Cloudflare AI failed (HTTP ${r.status})"
    }
    private fun result(r: AiHttp.Resp): JSONObject {
        val o = runCatching { JSONObject(r.text) }.getOrNull()
            ?: throw IOException("Cloudflare returned non-JSON (HTTP ${r.status})")
        if (!o.optBoolean("success", true)) throw IOException(cfError(r))
        return o.optJSONObject("result") ?: o
    }
    fun neurons(r: AiHttp.Resp): Double? =
        runCatching { JSONObject(r.text).optJSONObject("result")?.optJSONObject("usage")
            ?.optDouble("neurons") }.getOrNull()?.takeIf { !it.isNaN() }

    suspend fun chat(model: String, messages: List<Pair<String, String>>): Pair<String, Double?> {
        val payload = JSONObject().put("messages", JSONArray().apply {
            messages.forEach { (role, content) ->
                put(JSONObject().put("role", role).put("content", content)) }
        }).put("max_tokens", if (Regex("gpt-oss|qwen3.8|glm").containsMatchIn(model)) 3200 else 1600)
          .put("temperature", 0.7)
        val r = run(model, payload); val res = result(r)
        val text = res.optString("response").ifBlank {
            res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?.optString("content").orEmpty() }
        if (text.isBlank()) throw IOException("The model returned an empty reply.")
        return text.trim() to neurons(r)
    }

    suspend fun vision(modelKey: String, image: ByteArray, mime: String, question: String): Pair<String, Double?> {
        val b64 = Base64.encodeToString(image, Base64.NO_WRAP)
        if (modelKey != "llama") {
            try {
                val r = run(AiCatalog.vision[0].id, JSONObject()
                    .put("task", "query").put("image", "data:$mime;base64,$b64")
                    .put("question", question.take(2000)).put("reasoning", false)
                    .put("max_tokens", 1200))
                val res = result(r)
                val ans = res.optString("answer").ifBlank { res.optString("caption") }
                if (ans.isNotBlank()) return ans.trim() to neurons(r)
                throw IOException("Moondream returned no answer.")
            } catch (e: IOException) {
                if (Regex("neuron|quota|limit|429", RegexOption.IGNORE_CASE).containsMatchIn(e.message ?: "")) throw e
                LogStore.log("ai", "moondream failed, llama fallback: ${e.message}")
            }
        }
        // Llama vision REST: try chat-messages shape, then {image:[bytes],prompt}.
        try {
            val msgs = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
                .put(JSONObject().put("type", "text").put("text", question))
                .put(JSONObject().put("type", "image_url").put("image_url",
                    JSONObject().put("url", "data:$mime;base64,$b64")))))
            val r = run(AiCatalog.vision[1].id, JSONObject().put("messages", msgs).put("max_tokens", 1200))
            val res = result(r)
            val ans = res.optString("response").ifBlank {
                res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                    ?.optString("content").orEmpty() }
            if (ans.isNotBlank()) return ans.trim() to neurons(r)
            throw IOException("Vision model returned no answer.")
        } catch (e: IOException) {
            val arr = JSONArray().apply { image.forEach { put(it.toInt() and 0xff) } }
            val r = run(AiCatalog.vision[1].id, JSONObject().put("image", arr)
                .put("prompt", question).put("max_tokens", 1200))
            val ans = result(r).optString("description").ifBlank { result(r).optString("response") }
            if (ans.isBlank()) throw e
            return ans.trim() to neurons(r)
        }
    }

    suspend fun image(model: String, prompt: String): Pair<ByteArray, Double?> {
        val payload = if (model == AiCatalog.image[3].id)
            JSONObject().put("prompt", prompt).put("steps", 4)
        else JSONObject().put("prompt", prompt).put("width", 1024).put("height", 1024)
        val r = run(model, payload)
        // Raw image bytes (REST) vs JSON {result:{image:base64}} (binding-like).
        if (r.body.size > 8 && (r.body[0] == 0x89.toByte() || r.body[0] == 0xFF.toByte())) {
            return r.body to null
        }
        val res = result(r)
        val b64 = res.optString("image")
        if (b64.isBlank()) throw IOException("Image model returned no image.")
        return Base64.decode(b64, Base64.DEFAULT) to neurons(r)
    }

    suspend fun transcribe(engine: String, audio: ByteArray, mime: String): Pair<String, Double?> {
        val model = if (engine == "nova") AiCatalog.NOVA else AiCatalog.WHISPER
        val r = try {
            run(model, JSONObject().put("audio", Base64.encodeToString(audio, Base64.NO_WRAP)))
        } catch (e: IOException) {
            if (engine != "nova") throw e
            // Nova REST may want raw audio body instead of JSON base64.
            val raw = http.request("POST",
                "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/$model",
                mapOf("Authorization" to "Bearer $token", "Content-Type" to mime), audio, mime)
            if (raw.status !in 200..299) throw e
            raw
        }
        val res = result(r)
        val text = res.optString("text").ifBlank { res.optString("transcript") }.ifBlank {
            res.optJSONObject("results")?.optJSONArray("channels")?.optJSONObject(0)
                ?.optJSONArray("alternatives")?.optJSONObject(0)?.optString("transcript").orEmpty() }
        if (text.isBlank()) throw IOException("Transcription returned nothing.")
        return text.trim() to neurons(r)
    }

    suspend fun tts(text: String, lang: String): Pair<ByteArray, Double?> {
        val model = if (lang == "es") AiCatalog.TTS_ES else AiCatalog.TTS_EN
        val payload = JSONObject().put("text", text.take(1500)).put("encoding", "mp3")
        if (lang != "es") payload.put("speaker", "luna")
        val r = run(model, payload)
        if (r.body.size > 3 && r.body[0] == 'I'.code.toByte() && r.body[1] == 'D'.code.toByte() ||
            r.body.size > 2 && r.body[0] == 0xFF.toByte()) return r.body to null
        val res = result(r)
        val b64 = res.optString("audio")
        if (b64.isBlank()) throw IOException("Speech model returned no audio.")
        return Base64.decode(b64, Base64.DEFAULT) to neurons(r)
    }

    suspend fun translate(text: String, source: String, target: String): Pair<String, Double?> {
        val r = run(AiCatalog.TRANSLATE, JSONObject().put("text", text.take(4000))
            .put("source_lang", source).put("target_lang", target))
        val res = result(r)
        val out = res.optString("translated_text").ifBlank { res.optString("response") }
        if (out.isBlank()) throw IOException("Translation returned nothing.")
        return out.trim() to neurons(r)
    }
}

/** Groq chat + model list, multi-key rotate/failover (bot parity). */
class GroqAi(private val http: AiHttp, private val keys: List<String>,
             private val pinned: Int, private val rrStart: Int) {
    data class Outcome(val text: String, val keyIndex: Int, val usage: JSONObject?,
                       val rate: Map<String, String>)
    private fun order(): List<Int> =
        if (pinned in keys.indices) listOf(pinned)
        else keys.indices.map { (rrStart + it) % keys.size }

    suspend fun models(): List<Pair<String, Int>> {
        var last: Exception? = null
        for (key in keys) {
            try {
                val r = http.request("GET", "https://api.groq.com/openai/v1/models",
                    mapOf("Authorization" to "Bearer $key"))
                if (r.status !in 200..299) throw IOException("Groq HTTP ${r.status}")
                val data = JSONObject(r.text).optJSONArray("data") ?: JSONArray()
                return List(data.length()) { data.optJSONObject(it) }.filterNotNull()
                    .filter { it.optBoolean("active", true) &&
                        !Regex("whisper|tts|guard|embed|orpheus|playai", RegexOption.IGNORE_CASE)
                            .containsMatchIn(it.optString("id")) }
                    .map { it.optString("id") to it.optInt("context_window") }
                    .filter { it.first.isNotBlank() }.sortedBy { it.first }
            } catch (e: Exception) { last = e }
        }
        throw last ?: IOException("No Groq key configured.")
    }

    suspend fun chat(model: String, messages: List<Pair<String, String>>): Outcome {
        if (keys.isEmpty()) throw IOException("No Groq key configured. Add one in AI > Keys.")
        var last: Exception? = null
        for (idx in order()) {
            val payload = JSONObject().put("model", model)
                .put("messages", JSONArray().apply {
                    messages.forEach { (role, content) ->
                        put(JSONObject().put("role", role).put("content", content)) } })
                .put("max_tokens", 3200).put("temperature", 0.7)
            val r = http.request("POST", "https://api.groq.com/openai/v1/chat/completions",
                mapOf("Authorization" to "Bearer ${keys[idx]}",
                    "Content-Type" to "application/json"), payload.toString().toByteArray())
            val rate = r.headers.filterKeys { it.startsWith("x-ratelimit") }
            if (r.status !in 200..299) {
                val msg = runCatching { JSONObject(r.text).optJSONObject("error")
                    ?.optString("message") }.getOrNull().orEmpty()
                last = IOException("Groq ${r.status} (Key ${idx + 1} …${keys[idx].takeLast(4)}): $msg")
                if (pinned !in keys.indices && r.status in listOf(401, 403, 429)) continue
                throw last
            }
            val o = JSONObject(r.text)
            val text = o.optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content").orEmpty()
            if (text.isBlank()) throw IOException("Groq returned an empty reply.")
            return Outcome(text.trim(), idx, o.optJSONObject("usage"), rate)
        }
        throw last ?: IOException("All Groq keys failed.")
    }
}
