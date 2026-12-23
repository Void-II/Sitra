package com.gnet.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.gnet.app.core.AiCatalog
import com.gnet.app.core.AiHttp
import com.gnet.app.core.CfAi
import com.gnet.app.core.CfModelInfo
import com.gnet.app.core.GroqAi
import com.gnet.app.data.AiStore
import com.gnet.app.data.LogStore
import com.gnet.app.data.UtilityAccounts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

private data class Attachment(val name: String, val mime: String, val bytes: ByteArray)

/**
 * Utilities -> AI: full AI suite adapted from Mahdi's Telegram bot.
 * Chat (CF + Groq), vision, image generation with styles, voice
 * in/out, translation, usage ledger, Groq key management. All calls
 * follow the "ai" Use Sitra switch; Stop cancels the in-flight job.
 */
@Composable
fun AiScreen(vm: GNetViewModel, stopToken: Int, onOpenCloudflare: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val settings by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf(UtilityAccounts.load(context)) }
    val account = accounts.activeCf
    val usable = account != null && account.token.isNotBlank() &&
        account.accountId.isNotBlank()

    var tab by remember { mutableStateOf("Chat") }
    var messages by remember { mutableStateOf(AiStore.history(context)) }
    var input by remember { mutableStateOf("") }
    var modelSel by remember {
        mutableStateOf(AiStore.pref(context, "model", "cf:smart")) }
    var vision by remember {
        mutableStateOf(AiStore.pref(context, "vision", "moondream")) }
    var stt by remember { mutableStateOf(AiStore.pref(context, "stt", "whisper")) }
    var style by remember { mutableStateOf(AiStore.pref(context, "style", "none")) }
    var imageModel by remember {
        mutableStateOf(AiStore.pref(context, "imageModel", "klein")) }
    var groqModels by remember { mutableStateOf(AiStore.groqModels(context).first) }
    // Fetched Cloudflare catalog (cache; refreshed only on demand).
    var cfModels by remember { mutableStateOf(AiStore.cfModels(context).first) }
    var cfModelsAt by remember {
        mutableLongStateOf(AiStore.cfModels(context).second) }
    var cfModelsError by remember { mutableStateOf<String?>(null) }
    var fetchingModels by remember { mutableStateOf(false) }
    // AI settings (Settings tab; persisted via AiStore prefs).
    var systemPrompt by remember { mutableStateOf(
        AiStore.pref(context, "systemPrompt", AiCatalog.SYSTEM)) }
    var temperature by remember { mutableFloatStateOf(
        AiStore.pref(context, "temperature", "0.7").toFloatOrNull()
            ?.coerceIn(0f, 2f) ?: 0.7f) }
    var maxTokensText by remember {
        mutableStateOf(AiStore.pref(context, "maxTokens", "0")) }
    var historyLengthText by remember {
        mutableStateOf(AiStore.pref(context, "historyLength", "24")) }
    var ttsModel by remember {
        mutableStateOf(AiStore.pref(context, "ttsModel", "")) }
    var translateModel by remember {
        mutableStateOf(AiStore.pref(context, "translateModel", "")) }
    var agreedModels by remember { mutableStateOf(
        AiStore.pref(context, "agreedModels", "")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .toSet()) }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("Generating…") }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var attachment by remember { mutableStateOf<Attachment?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var usageTick by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    // Image tab state.
    var imagePrompt by remember { mutableStateOf("") }
    var imageBytes by remember { mutableStateOf<ByteArray?>(null) }
    var imageFull by remember { mutableStateOf(false) }
    // Voice tab state.
    var sayText by remember { mutableStateOf("") }
    var sayLang by remember { mutableStateOf("en") }
    var recording by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordFile by remember { mutableStateOf<File?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var audioFile by remember { mutableStateOf<File?>(null) }
    // Translate state.
    var trText by remember { mutableStateOf("") }
    var trTarget by remember { mutableStateOf("auto") }
    var trResult by remember { mutableStateOf("") }
    // Keys state.
    var newKey by remember { mutableStateOf("") }

    fun http() = AiHttp(settings, settings.useGnetFor("ai"))
    fun cf(): CfAi {
        val a = account ?: error("No Cloudflare account.")
        return CfAi(http(), a.token, a.accountId, agreedModels) { id ->
            if (id !in agreedModels) {
                agreedModels = agreedModels + id
                AiStore.setPref(context, "agreedModels",
                    agreedModels.joinToString(","))
            }
        }
    }

    // modelSel: legacy "cf:<key>", fetched "cfid:<full id>", "groq:<id>".
    fun chatModelId(): String = when {
        modelSel.startsWith("cfid:") -> modelSel.removePrefix("cfid:")
        modelSel.startsWith("cf:") -> AiCatalog.chat
            .firstOrNull { it.key == modelSel.removePrefix("cf:") }?.id
            ?: AiCatalog.chat[0].id
        modelSel.startsWith("groq:") -> modelSel.removePrefix("groq:")
        else -> AiCatalog.chat[0].id
    }
    fun chatModelLabel(): String = when {
        modelSel.startsWith("groq:") ->
            shortModelName(modelSel.removePrefix("groq:"))
        modelSel.startsWith("cf:") -> AiCatalog.chat
            .firstOrNull { it.key == modelSel.removePrefix("cf:") }?.label
            ?: AiCatalog.chat[0].label
        else -> cfModels.firstOrNull { it.id == chatModelId() }?.name
            ?.takeIf { it.isNotBlank() } ?: shortModelName(chatModelId())
    }
    // vision / imageModel / stt prefs: legacy key or full model id.
    fun visionModelId(): String = AiCatalog.vision
        .firstOrNull { it.key == vision }?.id
        ?: vision.removePrefix("cfid:").removePrefix("cf:")
    fun imageModelId(): String = AiCatalog.image
        .firstOrNull { it.key == imageModel }?.id
        ?: imageModel.removePrefix("cfid:").removePrefix("cf:")
    fun sttModelId(): String = when (stt) {
        "nova" -> AiCatalog.NOVA
        "whisper" -> AiCatalog.WHISPER
        else -> stt.removePrefix("cfid:").removePrefix("cf:")
    }
    fun fetchedByTask(vararg keywords: String): List<CfModelInfo> =
        cfModels.filter { m ->
            keywords.any { k -> m.task.contains(k, ignoreCase = true) }
        }.sortedBy { it.name.lowercase() }
    fun labelForId(id: String): String =
        cfModels.firstOrNull { it.id == id }?.let { cfModelLabel(it) }
            ?: shortModelName(id)
    fun visionLabel(): String = AiCatalog.vision
        .firstOrNull { it.key == vision }?.label ?: labelForId(visionModelId())
    fun imageLabel(): String = AiCatalog.image
        .firstOrNull { it.key == imageModel }?.label
        ?: labelForId(imageModelId())
    fun sttLabel(): String = when (stt) {
        "whisper" -> "Whisper"; "nova" -> "Nova-3"
        else -> labelForId(sttModelId())
    }
    fun warnCheck(crossed: List<Int>) {
        crossed.maxOrNull()?.let {
            notice = "Workers AI usage at $it% of the free daily " +
                "10,000 Neurons (local ledger). Resets 00:00 UTC."
        }
    }
    fun stopAll() {
        if (busy) error = "Stopped."
        generation++; job?.cancel(); job = null; busy = false
        runCatching { player?.stop() }; playing = false
    }
    LaunchedEffect(stopToken) { if (stopToken > 0) stopAll() }
    // First AI open with an empty cache: fetch the CF catalog once.
    // Afterwards only the Settings "Refresh models" button refetches.
    LaunchedEffect(Unit) {
        if (cfModels.isEmpty() && usable) {
            fetchingModels = true
            try {
                val models = cf().models()
                if (models.isNotEmpty()) {
                    cfModels = models
                    cfModelsAt = System.currentTimeMillis()
                    AiStore.saveCfModels(context, models)
                    cfModelsError = null
                } else {
                    cfModelsError = "Cloudflare returned no models; " +
                        "using the built-in catalog."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogStore.log("ai", "CF model fetch failed: ${e.message}")
                cfModelsError = "Could not fetch Cloudflare models " +
                    "(${e.message}); using the built-in catalog."
            } finally {
                fetchingModels = false
            }
        }
    }
    LaunchedEffect(messages.size, busy) {
        val n = messages.size + if (busy) 1 else 0
        if (n > 0 && tab == "Chat") listState.animateScrollToItem(n - 1)
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { player?.release() }
            runCatching { recorder?.release() }
        }
    }

    /** Run an AI operation with busy/stop/error handling. */
    fun run(label: String, block: suspend () -> Unit) {
        if (busy) return
        error = null; busy = true; busyLabel = label
        val gen = ++generation
        job = scope.launch {
            val myJob = currentCoroutineContext()[Job]
            try {
                block()
            } catch (e: CancellationException) {
                if (gen == generation) error = "Stopped."
                throw e
            } catch (e: Exception) {
                LogStore.log("ai", "$label failed: ${e.message}")
                if (gen == generation) error = e.message ?: "AI request failed."
            } finally {
                if (gen == generation) { busy = false; usageTick++ }
                if (job === myJob) job = null
            }
        }
    }

    fun appendHistory(userText: String, reply: String) {
        val (clean, files) = extractAiFileBlocks(reply)
        var finalText = clean.ifBlank { "File attached." }
        for ((name, content) in files) {
            runCatching {
                val path = AiStore.saveToDownloads(context, name,
                    content.toByteArray(), "text/plain")
                notice = "Saved $path"
            }.onFailure { finalText += "\n\nCould not save $name: ${it.message}" }
        }
        messages = messages + AiStore.Msg("user", userText) +
            AiStore.Msg("assistant", finalText)
        AiStore.saveHistory(context, messages)
    }

    suspend fun chatReply(history: List<AiStore.Msg>): String {
        val historyLength = historyLengthText.toIntOrNull()
            ?.coerceIn(1, 200) ?: 24
        val maxTokens = maxTokensText.toIntOrNull()?.takeIf { it > 0 }
        val msgs = listOf("system" to
            systemPrompt.ifBlank { AiCatalog.SYSTEM }) +
            history.takeLast(historyLength).map { it.role to it.content }
        return if (modelSel.startsWith("groq:")) {
            val id = modelSel.removePrefix("groq:")
            val out = GroqAi(http(), accounts.groqKeys, accounts.groqPinned,
                AiStore.nextRr(context))
                .chat(id, msgs, temperature.toDouble(), maxTokens)
            AiStore.recordGroq(context, out.keyIndex,
                out.usage?.optLong("prompt_tokens") ?: 0,
                out.usage?.optLong("completion_tokens") ?: 0, false, out.rate)
            out.text
        } else {
            val modelId = chatModelId()
            val (text, neurons) = cf().chat(modelId, msgs,
                temperature.toDouble(), maxTokens)
            warnCheck(AiStore.recordCf(context, modelId, neurons))
            text
        }
    }

    fun send() {
        val text = input.trim()
        val att = attachment
        if (busy || (text.isEmpty() && att == null)) return
        if (!usable && !modelSel.startsWith("groq:")) {
            error = "Add a Cloudflare account first (Cloudflare section)."
            return
        }
        val display = buildString {
            if (att != null) append("[${att.name}] ")
            append(text.ifBlank { "Look at this file and tell me what's in it." })
        }
        input = ""; attachment = null
        run("Thinking…") {
            val reply = when {
                att != null && att.mime.startsWith("image/") -> {
                    if (!usable) error("Vision needs a Cloudflare account.")
                    val q = text.ifBlank { "What's in this image?" }
                    val modelId = visionModelId()
                    // Full id or legacy key; moondream falls back to
                    // the llama vision model inside CfAi.
                    val (ans, neurons) = cf().vision(
                        vision.removePrefix("cfid:"), att.bytes, att.mime, q)
                    warnCheck(AiStore.recordCf(context, modelId, neurons))
                    ans
                }
                att != null -> {
                    val body = att.bytes.toString(Charsets.UTF_8)
                    if (body.contains('\u0000')) {
                        error("That file type is not readable. Send text, code, or an image.")
                    }
                    val note = "Attached text file `${att.name}` " +
                        "(${att.bytes.size} bytes).\n<file>\n" +
                        body.take(60_000) + "\n</file>"
                    chatReply(messages + AiStore.Msg("user",
                        (text.ifBlank { "Read this file." }) + "\n\n" + note))
                }
                else -> chatReply(messages + AiStore.Msg("user", text))
            }
            appendHistory(display, reply)
        }
    }

    val attachLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val name = context.contentResolver.query(uri, null, null, null, null)
                    ?.use { c ->
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (c.moveToFirst() && i >= 0) c.getString(i) else null
                    } ?: "file"
                val mime = context.contentResolver.getType(uri) ?: ""
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)
                        ?.use { it.readBytes() } ?: error("Cannot read file")
                }
                if (bytes.size > 12 * 1024 * 1024) {
                    error("File over 12 MB inline limit.")
                }
                attachment = Attachment(name, mime, bytes)
                notice = "Attached $name (${bytes.size / 1024} KB)"
            }.onFailure { error = it.message }
        }
    }

    fun playFile(file: File) {
        runCatching { player?.release() }
        val mp = MediaPlayer()
        mp.setDataSource(file.absolutePath)
        mp.setOnCompletionListener { playing = false }
        mp.prepare(); mp.start()
        player = mp; playing = true; audioFile = file
    }

    fun transcribeAndAsk(file: File) {
        if (!usable) { error = "Voice needs a Cloudflare account."; return }
        run("Transcribing…") {
            val bytes = withContext(Dispatchers.IO) { file.readBytes() }
            val model = sttModelId()
            val (transcript, neurons) = cf().transcribe(
                stt.removePrefix("cfid:"), bytes, "audio/mp4")
            warnCheck(AiStore.recordCf(context, model, neurons))
            val reply = chatReply(messages + AiStore.Msg("user", transcript))
            appendHistory(transcript, reply)
            tab = "Chat"
        }
    }

    fun startRecording() {
        val file = File(context.cacheDir, "ai-voice.m4a")
        val rec = if (android.os.Build.VERSION.SDK_INT >= 31) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION") MediaRecorder()
        }
        rec.setAudioSource(MediaRecorder.AudioSource.MIC)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        rec.setOutputFile(file.absolutePath)
        rec.prepare(); rec.start()
        recorder = rec; recordFile = file; recording = true
    }
    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) runCatching { startRecording() }
            .onFailure { error = it.message }
        else error = "Microphone permission denied."
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        UtilityPageHeader(
            title = "AI",
            info = "Chat, vision, images, voice and translation on " +
                "Cloudflare Workers AI (active account) plus optional " +
                "Groq keys. Requests follow the AI Use Sitra switch.",
            actions = {
                if (tab == "Chat" && messages.isNotEmpty()) {
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(
                            messages.joinToString("\n\n") {
                                "## ${if (it.role == "user") "You" else "Assistant"}\n\n${it.content}"
                            }))
                        notice = "Chat copied as Markdown."
                    }) { Icon(Icons.Outlined.ContentCopy, "Copy chat") }
                    IconButton(onClick = {
                        runCatching {
                            val md = messages.joinToString("\n\n") {
                                "## ${if (it.role == "user") "You" else "Assistant"}\n\n${it.content}"
                            }
                            val f = AiStore.cacheFile(context, "chat-export.md",
                                md.toByteArray())
                            val uri = FileProvider.getUriForFile(context,
                                context.packageName + ".files", f)
                            context.startActivity(Intent(Intent.ACTION_SEND).apply {
                                type = "text/markdown"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        }.onFailure { error = it.message }
                    }) { Icon(Icons.Outlined.Share, "Export chat") }
                    IconButton(onClick = {
                        stopAll(); messages = emptyList()
                        AiStore.saveHistory(context, emptyList()); error = null
                    }) { Icon(Icons.Outlined.Delete, "Reset memory") }
                }
            },
        )

        if (!usable && accounts.groqKeys.isEmpty()) {
            RelayCard {
                Column(Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        IconCircle(Icons.Outlined.Cloud)
                        Text("No Cloudflare account yet.",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f))
                    }
                    Text("AI runs on Workers AI, so it needs a Cloudflare " +
                        "API token with Workers AI access. Add one in the " +
                        "Cloudflare section, or add Groq keys in the Keys tab.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = onOpenCloudflare, shape = PillShape) {
                        Text("Open Cloudflare")
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Chat", "Image", "Voice", "Translate", "Usage", "Keys",
                    "Settings")
                .forEach { t ->
                    FilterChip(selected = tab == t, onClick = { tab = t },
                        label = { Text(t) }, shape = PillShape)
                }
        }

        error?.let { msg ->
            Surface(shape = CardShape, color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()) {
                Text(msg, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp, 10.dp))
            }
        }
        notice?.let { msg ->
            Surface(shape = CardShape, color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp,
                    MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
                    .clickable { notice = null }) {
                Text(msg, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp, 10.dp))
            }
        }
        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(busyLabel, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f))
                IconButton(onClick = { stopAll() }) {
                    Icon(Icons.Filled.Stop, "Stop",
                        tint = MaterialTheme.colorScheme.error)
                }
            }
        }

        when (tab) {
            "Chat" -> {
                // Short model tag only; model selection lives in
                // the Settings tab. Tap opens it.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = PillShape,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp,
                            MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.clickable { tab = "Settings" }) {
                        Row(Modifier.padding(horizontal = 10.dp,
                                vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(7.dp)) {
                            Icon(Icons.Outlined.Settings,
                                "AI settings", Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme
                                    .onSurfaceVariant)
                            Text(shortModelName(chatModelId()),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 220.dp))
                            Surface(shape = PillShape,
                                color = MaterialTheme.colorScheme.onSurface) {
                                Text(if (modelSel.startsWith("groq:"))
                                        "Groq" else "CF",
                                    style = MaterialTheme.typography
                                        .labelSmall,
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.padding(
                                        horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }
                }
                LazyColumn(state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (messages.isEmpty()) {
                        item {
                            RelayCard {
                                Row(Modifier.padding(18.dp, 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement =
                                        Arrangement.spacedBy(12.dp)) {
                                    IconCircle(Icons.Outlined.AutoAwesome)
                                    Text("Ask anything, attach a photo or " +
                                        "file, or record a voice note.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant)
                                }
                            }
                        }
                    }
                    items(messages) { message ->
                        val mine = message.role == "user"
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = if (mine) Arrangement.End
                                else Arrangement.Start) {
                            Surface(shape = CardShape,
                                color = if (mine)
                                    MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.surface,
                                border = if (mine) null else BorderStroke(1.dp,
                                    MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.widthIn(max = 340.dp)) {
                                Column(Modifier.padding(14.dp, 10.dp)) {
                                    if (mine) {
                                        Text(message.content,
                                            style = MaterialTheme.typography
                                                .bodyMedium,
                                            color = MaterialTheme.colorScheme
                                                .surface)
                                    } else {
                                        AiMarkdown(message.content,
                                            MaterialTheme.colorScheme.onSurface)
                                        Row {
                                            IconButton(onClick = {
                                                clipboard.setText(AnnotatedString(
                                                    message.content))
                                                notice = "Message copied."
                                            }, modifier = Modifier.size(32.dp)) {
                                                Icon(Icons.Outlined.ContentCopy,
                                                    "Copy message",
                                                    Modifier.size(16.dp))
                                            }
                                            IconButton(onClick = {
                                                if (!usable) {
                                                    error = "Speech needs a " +
                                                        "Cloudflare account."
                                                } else run("Speaking…") {
                                                    val (bytes, neurons) = cf()
                                                        .tts(message.content
                                                            .take(1500), "en",
                                                            ttsModel.ifBlank { null })
                                                    warnCheck(AiStore.recordCf(
                                                        context,
                                                        ttsModel.ifBlank {
                                                            AiCatalog.TTS_EN },
                                                        neurons))
                                                    playFile(AiStore.cacheFile(
                                                        context, "ai-tts.mp3",
                                                        bytes))
                                                }
                                            }, modifier = Modifier.size(32.dp)) {
                                                Icon(Icons.Outlined.VolumeUp,
                                                    "Speak", Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                attachment?.let { att ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.AttachFile, null, Modifier.size(16.dp))
                        Text(" ${att.name} (${att.bytes.size / 1024} KB)",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        IconButton(onClick = { attachment = null }) {
                            Icon(Icons.Outlined.Close, "Remove attachment")
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = {
                        attachLauncher.launch(arrayOf("*/*"))
                    }) { Icon(Icons.Outlined.AttachFile, "Attach file") }
                    IconButton(onClick = {
                        if (recording) {
                            runCatching { recorder?.stop() }
                            runCatching { recorder?.release() }
                            recorder = null; recording = false
                            recordFile?.let { transcribeAndAsk(it) }
                        } else if (ContextCompat.checkSelfPermission(context,
                                Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED) {
                            runCatching { startRecording() }
                                .onFailure { error = it.message }
                        } else {
                            micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }) {
                        Icon(if (recording) Icons.Filled.Stop
                            else Icons.Outlined.Mic,
                            if (recording) "Stop recording" else "Record voice",
                            tint = if (recording)
                                MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface)
                    }
                    OutlinedTextField(value = input, onValueChange = { input = it },
                        placeholder = { Text("Message") },
                        shape = RoundedCornerShape(8.dp),
                        minLines = 1, maxLines = 4,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { send() },
                        enabled = !busy &&
                            (input.isNotBlank() || attachment != null)) {
                        Icon(Icons.Outlined.Send, "Send")
                    }
                }
            }

            "Image" -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ModelTag(imageLabel()) { tab = "Settings" }
                    Text("Style", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AiCatalog.styles.forEach { (key, _) ->
                            FilterChip(selected = style == key,
                                onClick = {
                                    style = key
                                    AiStore.setPref(context, "style", key)
                                },
                                label = { Text(key.replaceFirstChar {
                                    it.uppercase() }) }, shape = PillShape)
                        }
                    }
                    OutlinedTextField(value = imagePrompt,
                        onValueChange = { imagePrompt = it },
                        label = { Text("Prompt") }, minLines = 2, maxLines = 4,
                        modifier = Modifier.fillMaxWidth())
                    Button(enabled = !busy && imagePrompt.isNotBlank() && usable,
                        shape = PillShape, onClick = {
                            val modelId = imageModelId()
                            val suffix = AiCatalog.styles
                                .firstOrNull { it.first == style }?.second ?: ""
                            run("Drawing…") {
                                val (bytes, neurons) = cf().image(modelId,
                                    (imagePrompt.trim() + suffix).take(2000))
                                warnCheck(AiStore.recordCf(
                                    context, modelId, neurons))
                                imageBytes = bytes
                            }
                        }) { Text("Generate") }
                    imageBytes?.let { bytes ->
                        val bmp = remember(bytes) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                        if (bmp != null) {
                            Image(bmp.asImageBitmap(), "Generated image",
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { imageFull = true })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(shape = PillShape, onClick = {
                                runCatching {
                                    notice = "Saved " + AiStore.saveToDownloads(
                                        context,
                                        "ai-image-${System.currentTimeMillis()}.png",
                                        bytes, "image/png")
                                }.onFailure { error = it.message }
                            }) {
                                Icon(Icons.Outlined.Download, null,
                                    Modifier.size(16.dp))
                                Text(" Save to Downloads/Sitra")
                            }
                            OutlinedButton(shape = PillShape,
                                onClick = { imageFull = true }) {
                                Text("Full screen")
                            }
                        }
                    }
                }
                if (imageFull) {
                    Dialog(onDismissRequest = { imageFull = false }) {
                        imageBytes?.let { bytes ->
                            val bmp = remember(bytes) {
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }
                            if (bmp != null) {
                                Image(bmp.asImageBitmap(), "Generated image",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxWidth()
                                        .clickable { imageFull = false })
                            }
                        }
                    }
                }
            }

            "Voice" -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Transcription engine",
                        style = MaterialTheme.typography.labelLarge)
                    ModelTag(sttLabel()) { tab = "Settings" }
                    Text("Record in the Chat tab with the mic button; the " +
                        "transcript is answered there.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider()
                    Text("Text to speech (Aura-2)",
                        style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("en" to "English", "es" to "Spanish")
                            .forEach { (key, label) ->
                                FilterChip(selected = sayLang == key,
                                    onClick = { sayLang = key },
                                    label = { Text(label) }, shape = PillShape)
                            }
                    }
                    OutlinedTextField(value = sayText,
                        onValueChange = { sayText = it },
                        label = { Text("Text to speak") },
                        minLines = 2, maxLines = 4,
                        modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy && sayText.isNotBlank() && usable,
                            shape = PillShape, onClick = {
                                run("Speaking…") {
                                    val (bytes, neurons) = cf().tts(
                                        sayText.trim(), sayLang,
                                        ttsModel.ifBlank { null })
                                    warnCheck(AiStore.recordCf(context,
                                        ttsModel.ifBlank {
                                            if (sayLang == "es")
                                                AiCatalog.TTS_ES
                                            else AiCatalog.TTS_EN
                                        }, neurons))
                                    playFile(AiStore.cacheFile(context,
                                        "ai-tts.mp3", bytes))
                                }
                            }) {
                            Icon(Icons.Outlined.VolumeUp, null,
                                Modifier.size(16.dp)); Text(" Speak")
                        }
                        if (audioFile != null) {
                            OutlinedButton(shape = PillShape, onClick = {
                                if (playing) {
                                    runCatching { player?.pause() }
                                    playing = false
                                } else {
                                    runCatching { player?.start() }
                                    playing = true
                                }
                            }) {
                                Icon(if (playing) Icons.Outlined.Pause
                                    else Icons.Outlined.PlayArrow, null,
                                    Modifier.size(16.dp))
                                Text(if (playing) " Pause" else " Play")
                            }
                            OutlinedButton(shape = PillShape, onClick = {
                                audioFile?.let { f ->
                                    runCatching {
                                        notice = "Saved " +
                                            AiStore.saveToDownloads(context,
                                                "ai-voice-${System.currentTimeMillis()}.mp3",
                                                f.readBytes(), "audio/mpeg")
                                    }.onFailure { error = it.message }
                                }
                            }) { Text("Save") }
                        }
                    }
                }
            }

            "Translate" -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("auto" to "Auto fa/en", "fa" to "Persian",
                            "en" to "English", "ar" to "Arabic", "tr" to "Turkish",
                            "de" to "German", "fr" to "French", "ru" to "Russian",
                            "es" to "Spanish").forEach { (key, label) ->
                            FilterChip(selected = trTarget == key,
                                onClick = { trTarget = key },
                                label = { Text(label) }, shape = PillShape)
                        }
                    }
                    OutlinedTextField(value = trText,
                        onValueChange = { trText = it },
                        label = { Text("Text") }, minLines = 3, maxLines = 6,
                        modifier = Modifier.fillMaxWidth())
                    Button(enabled = !busy && trText.isNotBlank() && usable,
                        shape = PillShape, onClick = {
                            run("Translating…") {
                                val isFa = trText.any { it in '\u0600'..'\u06FF' }
                                val source = if (isFa) "fa" else "en"
                                val target = if (trTarget == "auto")
                                    if (isFa) "en" else "fa" else trTarget
                                val (out, neurons) = cf().translate(
                                    trText.trim(), source, target,
                                    translateModel.ifBlank { null })
                                warnCheck(AiStore.recordCf(context,
                                    translateModel.ifBlank {
                                        AiCatalog.TRANSLATE }, neurons))
                                trResult = out
                            }
                        }) { Text("Translate") }
                    if (trResult.isNotBlank()) {
                        RelayCard {
                            Column(Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(trResult,
                                    style = MaterialTheme.typography.bodyLarge)
                                Row {
                                    IconButton(onClick = {
                                        clipboard.setText(AnnotatedString(trResult))
                                        notice = "Translation copied."
                                    }) {
                                        Icon(Icons.Outlined.ContentCopy, "Copy")
                                    }
                                    IconButton(onClick = {
                                        input = trResult; tab = "Chat"
                                    }) {
                                        Icon(Icons.Outlined.Send, "Send to chat")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            "Usage" -> {
                key(usageTick) {
                    val today = AiStore.day(context, "usage")
                    val groq = AiStore.groqDay(context)
                    Column(Modifier.weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        RelayCard {
                            Column(Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Cloudflare Workers AI — today (UTC)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium)
                                val pct = (today.neurons / 100).toInt()
                                LinearProgressIndicator(
                                    progress = { (today.neurons / 10000)
                                        .toFloat().coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth())
                                Text("${today.neurons.toInt()} / 10,000 Neurons " +
                                    "($pct%) · ${today.req} requests " +
                                    "(${today.measured} measured)",
                                    style = MaterialTheme.typography.bodyMedium)
                                Text("Local ledger: image/speech calls that " +
                                    "report no Neurons count as requests only.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant)
                                today.models.entries
                                    .sortedByDescending { it.value[0] }
                                    .forEach { (model, v) ->
                                        Text("${model.removePrefix("@cf/")} — " +
                                            "${v[0]} req, " +
                                            "${(today.modelNeurons[model] ?: 0.0).toInt()} N",
                                            style = MaterialTheme.typography
                                                .bodySmall)
                                    }
                            }
                        }
                        RelayCard {
                            Column(Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Last 7 days",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium)
                                for (i in 0..6) {
                                    val date = LocalDate.now().minusDays(i.toLong())
                                    val d = AiStore.day(context, "usage", date)
                                    if (d.req > 0) {
                                        Text("$date — ${d.req} req, " +
                                            "${d.neurons.toInt()} N",
                                            style = MaterialTheme.typography
                                                .bodySmall)
                                    }
                                }
                            }
                        }
                        RelayCard {
                            Column(Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Groq — today (UTC)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium)
                                if (accounts.groqKeys.isEmpty()) {
                                    Text("No Groq keys configured (Keys tab).",
                                        style = MaterialTheme.typography.bodyMedium)
                                } else {
                                    Text("${groq.req} requests · " +
                                        "${groq.tin + groq.tout} tokens " +
                                        "(${groq.tin} in / ${groq.tout} out)" +
                                        if (groq.errors > 0)
                                            " · ${groq.errors} errors" else "",
                                        style = MaterialTheme.typography.bodyMedium)
                                    groq.keys.entries.sortedBy { it.key }
                                        .forEach { (i, v) ->
                                            Text("Key ${i + 1}: ${v[0]} req, " +
                                                "${v[1] + v[2]} tokens" +
                                                (groq.rate[i]?.let { " · $it" } ?: ""),
                                                style = MaterialTheme.typography
                                                    .bodySmall)
                                        }
                                }
                            }
                        }
                    }
                }
            }

            "Keys" -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Groq API keys (encrypted on device, shown masked)",
                        style = MaterialTheme.typography.labelLarge)
                    if (accounts.groqKeys.isEmpty()) {
                        Text("No keys yet. Add one to use Groq models (Settings tab).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    accounts.groqKeys.forEachIndexed { i, key ->
                        RelayCard {
                            Row(Modifier.padding(14.dp, 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("Key ${i + 1} (…${key.takeLast(4)})" +
                                    if (accounts.groqPinned == i) " · pinned" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    accounts = UtilityAccounts.update(context) {
                                        it.copy(groqPinned =
                                            if (it.groqPinned == i) -1 else i)
                                    }
                                }) {
                                    Text(if (accounts.groqPinned == i)
                                        "Unpin" else "Pin")
                                }
                                IconButton(onClick = {
                                    accounts = UtilityAccounts.update(context) {
                                        it.copy(groqKeys = it.groqKeys
                                            .filterIndexed { j, _ -> j != i },
                                            groqPinned = -1)
                                    }
                                }) { Icon(Icons.Outlined.Delete, "Delete key") }
                            }
                        }
                    }
                    Text("Mode: " + if (accounts.groqPinned >= 0)
                        "pinned to Key ${accounts.groqPinned + 1}"
                        else "auto rotate + failover on 401/403/429",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(value = newKey,
                        onValueChange = { newKey = it },
                        label = { Text("Add Groq key") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = newKey.isNotBlank(), shape = PillShape,
                            onClick = {
                                val added = newKey.split(',', '\n')
                                    .map { it.trim() }.filter { it.isNotEmpty() }
                                accounts = UtilityAccounts.update(context) {
                                    it.copy(groqKeys =
                                        (it.groqKeys + added).distinct())
                                }
                                newKey = ""
                                notice = "Groq key saved."
                            }) { Text("Add key") }
                        OutlinedButton(enabled = !busy &&
                            accounts.groqKeys.isNotEmpty(), shape = PillShape,
                            onClick = {
                                run("Refreshing Groq models…") {
                                    val models = GroqAi(http(), accounts.groqKeys,
                                        accounts.groqPinned, 0).models()
                                    AiStore.saveGroqModels(context, models)
                                    groqModels = models
                                    notice = "${models.size} Groq chat models " +
                                        "now in the Settings picker."
                                }
                            }) {
                            Icon(Icons.Outlined.Refresh, null,
                                Modifier.size(16.dp))
                            Text(" Refresh models")
                        }
                    }
                    if (groqModels.isNotEmpty()) {
                        Text("Groq models (${groqModels.size})",
                            style = MaterialTheme.typography.labelLarge)
                        groqModels.forEach { (id, ctx) ->
                            Text("$id [Groq]" +
                                if (ctx > 0) " · ${ctx / 1024}k context" else "",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            "Settings" -> {
                val fetchedChat = fetchedByTask("Text Generation")
                val fetchedVision = fetchedByTask("Image-to-Text")
                val fetchedImage = fetchedByTask("Text-to-Image")
                val fetchedStt = fetchedByTask(
                    "Automatic Speech Recognition", "Speech Recognition")
                val fetchedTts = fetchedByTask("Text-to-Speech")
                val fetchedTranslate = fetchedByTask("Translation")
                // Legacy selections map onto their fetched equivalent
                // so the picker shows the check mark on the same model.
                val chatSelValue = if (modelSel.startsWith("cf:") &&
                    fetchedChat.any { it.id == chatModelId() })
                    "cfid:${chatModelId()}" else modelSel
                val visionSelValue = if (fetchedVision.any {
                        it.id == visionModelId() }) visionModelId()
                    else vision.removePrefix("cfid:")
                val imageSelValue = if (fetchedImage.any {
                        it.id == imageModelId() }) imageModelId()
                    else imageModel.removePrefix("cfid:")
                val sttSelValue = if (fetchedStt.any {
                        it.id == sttModelId() }) sttModelId()
                    else stt.removePrefix("cfid:")

                Column(Modifier.weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsCard("Models") {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (cfModels.isNotEmpty())
                                        "${cfModels.size} Cloudflare models" +
                                            if (cfModelsAt > 0) " · fetched " +
                                                SimpleDateFormat(
                                                    "yyyy-MM-dd HH:mm",
                                                    Locale.US)
                                                    .format(Date(cfModelsAt))
                                            else ""
                                    else "Built-in catalog",
                                    style = MaterialTheme.typography
                                        .bodyMedium)
                                if (agreedModels.isNotEmpty()) {
                                    Text("License agreed for " +
                                        "${agreedModels.size} model(s)",
                                        style = MaterialTheme.typography
                                            .bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant)
                                }
                            }
                            if (fetchingModels) {
                                CircularProgressIndicator(
                                    Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                            OutlinedButton(
                                enabled = !busy && !fetchingModels && usable,
                                shape = PillShape,
                                onClick = {
                                    run("Refreshing models…") {
                                        fetchingModels = true
                                        try {
                                            val models = cf().models()
                                            if (models.isEmpty()) {
                                                error("Cloudflare returned " +
                                                    "no models.")
                                            }
                                            cfModels = models
                                            cfModelsAt =
                                                System.currentTimeMillis()
                                            AiStore.saveCfModels(
                                                context, models)
                                            cfModelsError = null
                                            notice = "${models.size} " +
                                                "Cloudflare models loaded."
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            cfModelsError =
                                                "Could not fetch " +
                                                    "Cloudflare models " +
                                                    "(${e.message}); using " +
                                                    if (cfModels.isNotEmpty())
                                                        "the cached list."
                                                    else "the built-in catalog."
                                            throw e
                                        } finally {
                                            fetchingModels = false
                                        }
                                    }
                                }) {
                                Icon(Icons.Outlined.Refresh, null,
                                    Modifier.size(16.dp))
                                Text(" Refresh models")
                            }
                        }
                        if (!usable) {
                            Text("Add a Cloudflare account to fetch the " +
                                "live model catalog.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant)
                        }
                        cfModelsError?.let { msg ->
                            Text(msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }

                        ModelPicker(
                            icon = Icons.Outlined.SmartToy,
                            label = "Chat model",
                            selectedValue = chatSelValue,
                            selectedLabel = chatModelLabel() +
                                if (modelSel.startsWith("groq:"))
                                    " [Groq]" else " [CF]",
                            options = buildList {
                                if (fetchedChat.isNotEmpty()) {
                                    fetchedChat.forEach { m ->
                                        add(Triple("cfid:${m.id}",
                                            cfModelLabel(m) + " [CF]",
                                            m.description))
                                    }
                                } else {
                                    AiCatalog.chat.forEach { m ->
                                        add(Triple("cf:${m.key}",
                                            m.label + " [CF]", m.detail))
                                    }
                                }
                                groqModels.forEach { (id, ctx) ->
                                    add(Triple("groq:$id", "$id [Groq]",
                                        if (ctx > 0)
                                            "${ctx / 1024}k context"
                                        else ""))
                                }
                            },
                        ) { value ->
                            modelSel = value
                            AiStore.setPref(context, "model", value)
                        }
                        if (groqModels.isEmpty()) {
                            Text("Groq models appear here after adding " +
                                "keys and refreshing them (Keys tab).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant)
                        }

                        ModelPicker(
                            icon = Icons.Outlined.Visibility,
                            label = "Vision model",
                            selectedValue = visionSelValue,
                            selectedLabel = visionLabel(),
                            options = if (fetchedVision.isNotEmpty())
                                fetchedVision.map { m ->
                                    Triple(m.id, cfModelLabel(m),
                                        m.description)
                                }
                            else AiCatalog.vision.map { m ->
                                Triple(m.key, m.label, m.detail)
                            },
                        ) { value ->
                            vision = value
                            AiStore.setPref(context, "vision", value)
                        }

                        ModelPicker(
                            icon = Icons.Outlined.Photo,
                            label = "Image model",
                            selectedValue = imageSelValue,
                            selectedLabel = imageLabel(),
                            options = if (fetchedImage.isNotEmpty())
                                fetchedImage.map { m ->
                                    Triple(m.id, cfModelLabel(m),
                                        m.description)
                                }
                            else AiCatalog.image.map { m ->
                                Triple(m.key, m.label, m.detail)
                            },
                        ) { value ->
                            imageModel = value
                            AiStore.setPref(context, "imageModel", value)
                        }
                        Text("Image style (default)",
                            style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(
                                rememberScrollState()),
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp)) {
                            AiCatalog.styles.forEach { (key, _) ->
                                FilterChip(selected = style == key,
                                    onClick = {
                                        style = key
                                        AiStore.setPref(
                                            context, "style", key)
                                    },
                                    label = { Text(key.replaceFirstChar {
                                        it.uppercase() }) },
                                    shape = PillShape)
                            }
                        }

                        ModelPicker(
                            icon = Icons.Outlined.Mic,
                            label = "Speech to text",
                            selectedValue = sttSelValue,
                            selectedLabel = sttLabel(),
                            options = if (fetchedStt.isNotEmpty())
                                fetchedStt.map { m ->
                                    Triple(m.id, cfModelLabel(m),
                                        m.description)
                                }
                            else listOf(
                                Triple("whisper", "Whisper", ""),
                                Triple("nova", "Nova-3", "")),
                        ) { value ->
                            stt = value
                            AiStore.setPref(context, "stt", value)
                        }

                        ModelPicker(
                            icon = Icons.Outlined.VolumeUp,
                            label = "Text to speech",
                            selectedValue = ttsModel,
                            selectedLabel = if (ttsModel.isBlank())
                                "Auto (by language)"
                            else labelForId(ttsModel),
                            options = buildList {
                                add(Triple("", "Auto (by language)",
                                    "Aura-2 English / Spanish"))
                                if (fetchedTts.isNotEmpty()) {
                                    fetchedTts.forEach { m ->
                                        add(Triple(m.id, cfModelLabel(m),
                                            m.description))
                                    }
                                } else {
                                    add(Triple(AiCatalog.TTS_EN,
                                        "Aura-2 English", ""))
                                    add(Triple(AiCatalog.TTS_ES,
                                        "Aura-2 Spanish", ""))
                                }
                            },
                        ) { value ->
                            ttsModel = value
                            AiStore.setPref(context, "ttsModel", value)
                        }

                        ModelPicker(
                            icon = Icons.Outlined.Language,
                            label = "Translation model",
                            selectedValue = translateModel,
                            selectedLabel = if (translateModel.isBlank())
                                "Auto (m2m100)"
                            else labelForId(translateModel),
                            options = buildList {
                                add(Triple("", "Auto (m2m100)", ""))
                                if (fetchedTranslate.isNotEmpty()) {
                                    fetchedTranslate.forEach { m ->
                                        add(Triple(m.id, cfModelLabel(m),
                                            m.description))
                                    }
                                } else {
                                    add(Triple(AiCatalog.TRANSLATE,
                                        "m2m100 1.2B", ""))
                                }
                            },
                        ) { value ->
                            translateModel = value
                            AiStore.setPref(
                                context, "translateModel", value)
                        }
                    }

                    SettingsCard("Chat generation") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("System prompt",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                systemPrompt = AiCatalog.SYSTEM
                                AiStore.setPref(context, "systemPrompt",
                                    AiCatalog.SYSTEM)
                            }) { Text("Reset") }
                        }
                        OutlinedTextField(value = systemPrompt,
                            onValueChange = {
                                systemPrompt = it
                                AiStore.setPref(
                                    context, "systemPrompt", it)
                            },
                            minLines = 3, maxLines = 8,
                            modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Temperature",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f))
                            Text(String.format(Locale.US, "%.1f",
                                    temperature),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        Slider(value = temperature,
                            onValueChange = {
                                temperature = it
                                AiStore.setPref(context, "temperature",
                                    String.format(Locale.US, "%.1f", it))
                            },
                            valueRange = 0f..2f, steps = 19)
                        Row(horizontalArrangement =
                                Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(value = maxTokensText,
                                onValueChange = { v ->
                                    maxTokensText =
                                        v.filter { it.isDigit() }
                                            .take(7)
                                    AiStore.setPref(context, "maxTokens",
                                        maxTokensText)
                                },
                                label = { Text("Max tokens") },
                                supportingText = { Text("0 = auto") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f))
                            OutlinedTextField(value = historyLengthText,
                                onValueChange = { v ->
                                    historyLengthText =
                                        v.filter { it.isDigit() }
                                            .take(3)
                                    AiStore.setPref(context,
                                        "historyLength", historyLengthText)
                                },
                                label = { Text("History length") },
                                supportingText = {
                                    Text("Messages sent, default 24") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}


/** Short display name for a model id: last path segment with common
 *  suffixes trimmed ("@cf/meta/llama-3.3-70b-instruct-fp8-fast"
 *  becomes "llama-3.3-70b"). */
private fun shortModelName(id: String): String {
    var name = id.removePrefix("@cf/").substringAfterLast('/')
    val suffixes = listOf("-instruct-fp8-fast", "-instruct-fast",
        "-instruct", "-fp8-fast", "-chat", "-it", "-fast", "-turbo")
    var changed = true
    while (changed) {
        changed = false
        for (suffix in suffixes) {
            if (name.endsWith(suffix) && name.length > suffix.length) {
                name = name.dropLast(suffix.length); changed = true
            }
        }
    }
    return name.ifBlank { id }
}

private fun cfModelLabel(model: CfModelInfo): String =
    model.name.takeIf { it.isNotBlank() && it != model.id }
        ?: shortModelName(model.id)

/** Short model tag (tap opens AI Settings). */
@Composable
private fun ModelTag(label: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = PillShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp,
                MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.clickable { onClick() }) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(Icons.Outlined.Settings, "AI settings",
                    Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 260.dp))
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String,
                         content: @Composable ColumnScope.() -> Unit) {
    RelayCard {
        Column(Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium)
            content()
        }
    }
}

/** Model selector: SelectorField + dropdown of (value, label,
 *  description) options, check mark on the current selection. */
@Composable
private fun ModelPicker(
    icon: ImageVector,
    label: String,
    selectedValue: String,
    selectedLabel: String,
    options: List<Triple<String, String, String>>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        SelectorField(icon, label, selectedLabel, { expanded = true })
        DropdownMenu(expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 380.dp)
                .widthIn(min = 300.dp, max = 440.dp)) {
            options.forEach { (value, optionLabel, description) ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(optionLabel, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            if (description.isNotBlank()) {
                                Text(description, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant)
                            }
                        }
                    },
                    leadingIcon = {
                        if (value == selectedValue) {
                            Icon(Icons.Outlined.Check, "Selected",
                                Modifier.size(18.dp))
                        } else {
                            Spacer(Modifier.size(18.dp))
                        }
                    },
                    onClick = { expanded = false; onSelect(value) },
                )
            }
        }
    }
}
