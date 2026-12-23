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
            if (body != null && h.keys.none { it.equals("Content-Type", true) })
                c.setRequestProperty("Content-Type", contentType)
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

/** One entry from GET /ai/models/search. [id] is the model id
 *  (the API's `name`, e.g. "@cf/meta/llama-3.1-8b-instruct-fast");
 *  [name] mirrors it (API has no separate display name). */
data class CfModelInfo(val id: String, val name: String, val task: String, val description: String)

/** Cloudflare Workers AI over REST (token auth). Note: REST differs
 *  from the Worker binding — image/TTS may return raw bytes instead
 *  of {result:{image|audio:base64}}; both shapes are handled.
 *
 *  [agreedModels] = model ids whose license agreement was already
 *  accepted (persisted by caller); [onAgreed] fires when a fresh
 *  "agree" POST succeeds so the caller can persist it. */
class CfAi(private val http: AiHttp, private val token: String, private val accountId: String,
           agreedModels: Set<String> = emptySet(),
           private val onAgreed: (String) -> Unit = {}) {
    private val agreed = agreedModels.toMutableSet()

    private fun runUrl(model: String) =
        "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/run/$model"

    /** POST to /ai/run/[model]; throws IOException(cfError) on non-2xx.
     *  Model Agreement 403: POST {prompt:"agree"} once (JSON even for
     *  multipart models), remember + report via [onAgreed], then retry
     *  the original request exactly once. */
    private suspend fun runRaw(model: String, body: ByteArray, contentType: String): AiHttp.Resp {
        suspend fun attempt() = http.request("POST", runUrl(model),
            mapOf("Authorization" to "Bearer $token", "Content-Type" to contentType),
            body, contentType)
        var r = attempt()
        if (r.status !in 200..299 && model !in agreed && isAgreementError(r)) {
            LogStore.log("ai", "model agreement required for $model, sending agree")
            val agree = runCatching {
                http.request("POST", runUrl(model),
                    mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
                    JSONObject().put("prompt", "agree").toString().toByteArray(),
                    "application/json")
            }.getOrNull()
            if (agree != null && agree.status in 200..299) {
                agreed += model
                runCatching { onAgreed(model) }
            } else {
                LogStore.log("ai", "agree POST for $model -> HTTP ${agree?.status}, retrying anyway")
            }
            r = attempt()
        }
        if (r.status !in 200..299) throw IOException(cfError(r))
        return r
    }

    private fun isAgreementError(r: AiHttp.Resp): Boolean {
        val t = r.text
        return t.contains("model agreement", ignoreCase = true) ||
            (r.status == 403 && t.contains("agree", ignoreCase = true))
    }

    private suspend fun run(model: String, payload: JSONObject): AiHttp.Resp =
        runRaw(model, payload.toString().toByteArray(), "application/json")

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

    /** Live model catalog: GET /ai/models/search, paginated
     *  (per_page=100, up to 5 pages). Throws IOException on failure. */
    suspend fun models(): List<CfModelInfo> {
        val out = mutableListOf<CfModelInfo>()
        var page = 1
        while (page <= 5) {
            val r = http.request("GET",
                "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/models/search?per_page=100&page=$page",
                mapOf("Authorization" to "Bearer $token"))
            if (r.status !in 200..299) throw IOException(cfError(r))
            val o = runCatching { JSONObject(r.text) }.getOrNull()
                ?: throw IOException("Cloudflare returned non-JSON (HTTP ${r.status})")
            if (!o.optBoolean("success", true)) throw IOException(cfError(r))
            val arr = o.optJSONArray("result") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val id = m.optString("name")
                if (id.isBlank()) continue
                out += CfModelInfo(
                    id = id,
                    name = id,
                    task = m.optJSONObject("task")?.optString("name").orEmpty(),
                    description = m.optString("description"),
                )
            }
            if (arr.length() < 100) break
            page++
        }
        return out
    }

    suspend fun chat(model: String, messages: List<Pair<String, String>>,
                     temperature: Double = 0.7, maxTokens: Int? = null): Pair<String, Double?> {
        val payload = JSONObject().put("messages", JSONArray().apply {
            messages.forEach { (role, content) ->
                put(JSONObject().put("role", role).put("content", content)) }
        }).put("max_tokens", maxTokens
            ?: if (Regex("gpt-oss|qwen3.8|glm").containsMatchIn(model)) 3200 else 1600)
          .put("temperature", temperature)
        val r = run(model, payload); val res = result(r)
        val text = res.optString("response").ifBlank {
            res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?.optString("content").orEmpty() }
        if (text.isBlank()) throw IOException("The model returned an empty reply.")
        return text.trim() to neurons(r)
    }

    /** Recursive text hunt: priority keys (answer/caption/response/
     *  text/description/output) as string values at any depth, plus
     *  choices[0].message.content, plus a bare string node. */
    private fun extractText(node: Any?, depth: Int = 0): String {
        if (depth > 6) return ""
        return when (node) {
            is String -> node
            is JSONObject -> {
                for (k in listOf("answer", "caption", "response", "text", "description", "output")) {
                    val v = node.opt(k)
                    if (v is String && v.isNotBlank()) return v
                }
                node.optJSONArray("choices")?.optJSONObject(0)?.let { ch ->
                    val c = ch.optJSONObject("message")?.optString("content").orEmpty()
                        .ifBlank { ch.optString("text") }
                    if (c.isNotBlank()) return c
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val v = node.opt(keys.next())
                    if (v is JSONObject || v is JSONArray) {
                        val found = extractText(v, depth + 1)
                        if (found.isNotBlank()) return found
                    }
                }
                ""
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = extractText(node.opt(i), depth + 1)
                    if (found.isNotBlank()) return found
                }
                ""
            }
            else -> ""
        }
    }

    /** Key paths only (no values), for diagnosing empty replies. */
    private fun keyPaths(node: Any?, prefix: String = "", depth: Int = 0): List<String> {
        if (depth > 4) return emptyList()
        return when (node) {
            is JSONObject -> node.keys().asSequence().flatMap { k ->
                val p = if (prefix.isEmpty()) k else "$prefix.$k"
                sequenceOf(p) + keyPaths(node.opt(k), p, depth + 1)
            }.toList()
            is JSONArray -> if (node.length() > 0)
                keyPaths(node.opt(0), "$prefix[]", depth + 1) else emptyList()
            else -> emptyList()
        }
    }

    /** [primaryModelId]: full model id, or legacy "moondream"/"llama".
     *  Moondream primary falls back to catalog Llama vision on
     *  empty/error (quota errors rethrow); any other model runs
     *  directly with the chat-messages shape. */
    suspend fun vision(primaryModelId: String, image: ByteArray, mime: String,
                       question: String): Pair<String, Double?> {
        val model = when (primaryModelId) {
            "moondream" -> AiCatalog.vision[0].id
            "llama" -> AiCatalog.vision[1].id
            else -> primaryModelId
        }
        val b64 = Base64.encodeToString(image, Base64.NO_WRAP)
        if (model.contains("moondream", ignoreCase = true)) {
            try {
                val r = run(model, JSONObject()
                    .put("task", "query").put("image", "data:$mime;base64,$b64")
                    .put("question", question.take(2000)).put("reasoning", false)
                    .put("max_tokens", 1200))
                val o = runCatching { JSONObject(r.text) }.getOrNull()
                // Parse the whole envelope: result may be a bare string
                // or nest the answer under unexpected keys (54B 200s).
                val ans = if (o != null) extractText(o.opt("result") ?: o) else ""
                if (ans.isNotBlank()) return ans.trim() to neurons(r)
                LogStore.log("ai", "moondream empty reply (HTTP ${r.status}, ${r.body.size}B) keys=" +
                    (o?.let { keyPaths(it).joinToString(",") } ?: "<non-json>"))
                if (o != null && !o.optBoolean("success", true)) throw IOException(cfError(r))
                throw IOException("Moondream returned no answer.")
            } catch (e: IOException) {
                if (Regex("neuron|quota|limit|429", RegexOption.IGNORE_CASE).containsMatchIn(e.message ?: "")) throw e
                LogStore.log("ai", "moondream failed, llama fallback: ${e.message}")
            }
            return llamaVision(image, b64, mime, question)
        }
        if (model == AiCatalog.vision[1].id) return llamaVision(image, b64, mime, question)
        // Any other vision/multimodal model: chat-messages shape only.
        val r = run(model, JSONObject().put("messages", visionMessages(b64, mime, question))
            .put("max_tokens", 1200))
        val o = runCatching { JSONObject(r.text) }.getOrNull()
            ?: throw IOException("Cloudflare returned non-JSON (HTTP ${r.status})")
        if (!o.optBoolean("success", true)) throw IOException(cfError(r))
        val ans = extractText(o.opt("result") ?: o)
        if (ans.isBlank()) {
            LogStore.log("ai", "vision empty reply from $model (HTTP ${r.status}, ${r.body.size}B) keys=" +
                keyPaths(o).joinToString(","))
            throw IOException("Vision model returned no answer.")
        }
        return ans.trim() to neurons(r)
    }

    private fun visionMessages(b64: String, mime: String, question: String): JSONArray =
        JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
            .put(JSONObject().put("type", "text").put("text", question))
            .put(JSONObject().put("type", "image_url").put("image_url",
                JSONObject().put("url", "data:$mime;base64,$b64")))))

    private suspend fun llamaVision(image: ByteArray, b64: String, mime: String,
                                    question: String): Pair<String, Double?> {
        val model = AiCatalog.vision[1].id
        // Llama vision REST: try chat-messages shape, then {image:[bytes],prompt}.
        try {
            val r = run(model, JSONObject().put("messages", visionMessages(b64, mime, question))
                .put("max_tokens", 1200))
            val o = runCatching { JSONObject(r.text) }.getOrNull()
            val ans = if (o != null) extractText(o.opt("result") ?: o) else ""
            if (ans.isNotBlank()) return ans.trim() to neurons(r)
            throw IOException("Vision model returned no answer.")
        } catch (e: IOException) {
            if (Regex("neuron|quota|limit|429", RegexOption.IGNORE_CASE).containsMatchIn(e.message ?: "")) throw e
            val arr = JSONArray().apply { image.forEach { put(it.toInt() and 0xff) } }
            val r = run(model, JSONObject().put("image", arr)
                .put("prompt", question).put("max_tokens", 1200))
            val o = runCatching { JSONObject(r.text) }.getOrNull()
            val ans = if (o != null) extractText(o.opt("result") ?: o) else ""
            if (ans.isBlank()) throw e
            return ans.trim() to neurons(r)
        }
    }

    suspend fun image(modelId: String, prompt: String): Pair<ByteArray, Double?> {
        val r = if (modelId.contains("flux-2", ignoreCase = true)) {
            // FLUX.2 REST requires multipart/form-data (JSON is rejected).
            // Boundary goes in both the Content-Type header and the relay
            // envelope `ct` (AiHttp contentType), so direct and relay agree.
            val boundary = "----GNetBoundary" +
                java.util.UUID.randomUUID().toString().replace("-", "")
            val body = buildString {
                fun field(name: String, value: String) {
                    append("--").append(boundary).append("\r\n")
                    append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
                    append(value).append("\r\n")
                }
                field("prompt", prompt)
                field("width", "1024")
                field("height", "1024")
                append("--").append(boundary).append("--\r\n")
            }.toByteArray(Charsets.UTF_8)
            runRaw(modelId, body, "multipart/form-data; boundary=$boundary")
        } else {
            val payload = JSONObject().put("prompt", prompt)
            if (modelId.contains("schnell", ignoreCase = true)) payload.put("steps", 4)
            run(modelId, payload)
        }
        // Raw image bytes (REST) vs JSON {result:{image:base64}}.
        val ct = r.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value.orEmpty()
        if (ct.startsWith("image/", ignoreCase = true) || isImageBytes(r.body)) {
            return r.body to neurons(r)
        }
        val o = runCatching { JSONObject(r.text) }.getOrNull()
        if (o != null && !o.optBoolean("success", true)) throw IOException(cfError(r))
        val res = o?.optJSONObject("result")
        val b64 = res?.optString("image").orEmpty()
            .ifBlank { (o?.opt("result") as? String).orEmpty() }
        if (b64.isBlank()) throw IOException("Image model returned no image.")
        return Base64.decode(b64, Base64.DEFAULT) to neurons(r)
    }

    private fun isImageBytes(b: ByteArray): Boolean =
        b.size > 12 && (
            (b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()) ||          // PNG
            (b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) ||             // JPEG
            (b[0] == 'R'.code.toByte() && b[8] == 'W'.code.toByte()) ||     // RIFF/WEBP
            (b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte()))       // GIF

    /** [engineOrModelId]: legacy "nova"/"whisper" or a full model id
     *  (containing "/"). */
    suspend fun transcribe(engineOrModelId: String, audio: ByteArray, mime: String): Pair<String, Double?> {
        val model = when {
            engineOrModelId.contains("/") -> engineOrModelId
            engineOrModelId == "nova" -> AiCatalog.NOVA
            else -> AiCatalog.WHISPER
        }
        val r = try {
            run(model, JSONObject().put("audio", Base64.encodeToString(audio, Base64.NO_WRAP)))
        } catch (e: IOException) {
            if (!model.contains("nova", ignoreCase = true) &&
                !model.contains("deepgram", ignoreCase = true)) throw e
            // Nova REST may want raw audio body instead of JSON base64.
            try {
                runRaw(model, audio, mime)
            } catch (rawError: IOException) {
                throw e
            }
        }
        val res = result(r)
        val text = res.optString("text").ifBlank { res.optString("transcript") }.ifBlank {
            res.optJSONObject("results")?.optJSONArray("channels")?.optJSONObject(0)
                ?.optJSONArray("alternatives")?.optJSONObject(0)?.optString("transcript").orEmpty() }
        if (text.isBlank()) throw IOException("Transcription returned nothing.")
        return text.trim() to neurons(r)
    }

    suspend fun tts(text: String, lang: String, modelId: String? = null): Pair<ByteArray, Double?> {
        val model = modelId?.takeIf { it.isNotBlank() }
            ?: if (lang == "es") AiCatalog.TTS_ES else AiCatalog.TTS_EN
        val payload = JSONObject().put("text", text.take(1500))
        if (model.contains("aura", ignoreCase = true)) {
            payload.put("encoding", "mp3")
            if (model == AiCatalog.TTS_EN) payload.put("speaker", "luna")
        }
        val r = run(model, payload)
        val ct = r.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value.orEmpty()
        if (ct.startsWith("audio/", ignoreCase = true) || isAudioBytes(r.body)) {
            return r.body to neurons(r)
        }
        val o = runCatching { JSONObject(r.text) }.getOrNull()
        if (o == null) {
            // Non-JSON body from a TTS model is audio in some encoding.
            if (r.body.isNotEmpty()) return r.body to null
            throw IOException("Speech model returned no audio.")
        }
        if (!o.optBoolean("success", true)) throw IOException(cfError(r))
        val b64 = o.optJSONObject("result")?.optString("audio").orEmpty()
            .ifBlank { (o.opt("result") as? String).orEmpty() }
        if (b64.isBlank()) throw IOException("Speech model returned no audio.")
        return Base64.decode(b64, Base64.DEFAULT) to neurons(r)
    }

    private fun isAudioBytes(b: ByteArray): Boolean =
        b.size > 4 && (
            (b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte()) || // ID3
            (b[0] == 0xFF.toByte() && (b[1].toInt() and 0xE0) == 0xE0) ||                            // MP3 frame
            (b[0] == 'R'.code.toByte() && b[8] == 'W'.code.toByte()) ||                              // RIFF/WAVE
            (b[0] == 'O'.code.toByte() && b[1] == 'g'.code.toByte()) ||                              // Ogg
            (b[0] == 'f'.code.toByte() && b[1] == 'L'.code.toByte()))                                // FLAC

    suspend fun translate(text: String, source: String, target: String,
                          modelId: String? = null): Pair<String, Double?> {
        val model = modelId?.takeIf { it.isNotBlank() } ?: AiCatalog.TRANSLATE
        val r = run(model, JSONObject().put("text", text.take(4000))
            .put("source_lang", source).put("target_lang", target))
        val res = result(r)
        val out = res.optString("translated_text").ifBlank { res.optString("response") }
            .ifBlank { res.optString("translation") }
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

    suspend fun chat(model: String, messages: List<Pair<String, String>>,
                     temperature: Double = 0.7, maxTokens: Int? = null): Outcome {
        if (keys.isEmpty()) throw IOException("No Groq key configured. Add one in AI > Keys.")
        var last: Exception? = null
        for (idx in order()) {
            val payload = JSONObject().put("model", model)
                .put("messages", JSONArray().apply {
                    messages.forEach { (role, content) ->
                        put(JSONObject().put("role", role).put("content", content)) } })
                .put("max_tokens", maxTokens ?: 3200).put("temperature", temperature)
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
