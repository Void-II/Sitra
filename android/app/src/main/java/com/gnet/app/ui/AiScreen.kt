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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.gnet.app.core.AiCatalog
import com.gnet.app.core.AiHttp
import com.gnet.app.core.CfAi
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
import java.time.LocalDate

private data class Attachment(val name: String, val mime: String, val bytes: ByteArray)

/**
 * Utilities -> AI: full AI suite adapted from Mahdi's Telegram bot.
 * Chat (CF + Groq), vision, image generation with styles, voice
 * in/out, translation, usage ledger, Groq key management. All calls
 * follow the "ai" Use G-net switch; Stop cancels the in-flight job.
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
        return CfAi(http(), a.token, a.accountId)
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
        val msgs = listOf("system" to AiCatalog.SYSTEM) +
            history.takeLast(24).map { it.role to it.content }
        return if (modelSel.startsWith("groq:")) {
            val id = modelSel.removePrefix("groq:")
            val out = GroqAi(http(), accounts.groqKeys, accounts.groqPinned,
                AiStore.nextRr(context)).chat(id, msgs)
            AiStore.recordGroq(context, out.keyIndex,
                out.usage?.optLong("prompt_tokens") ?: 0,
                out.usage?.optLong("completion_tokens") ?: 0, false, out.rate)
            out.text
        } else {
            val key = modelSel.removePrefix("cf:")
            val model = AiCatalog.chat.firstOrNull { it.key == key }
                ?: AiCatalog.chat[0]
            val (text, neurons) = cf().chat(model.id, msgs)
            warnCheck(AiStore.recordCf(context, model.id, neurons))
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
                    val modelId = AiCatalog.vision
                        .firstOrNull { it.key == vision }?.id ?: AiCatalog.vision[0].id
                    val (ans, neurons) = cf().vision(vision, att.bytes, att.mime, q)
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
            val model = if (stt == "nova") AiCatalog.NOVA else AiCatalog.WHISPER
            val (transcript, neurons) = cf().transcribe(stt, bytes, "audio/mp4")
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
                "Groq keys. Requests follow the AI Use G-net switch.",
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
            listOf("Chat", "Image", "Voice", "Translate", "Usage", "Keys")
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
                // Model picker: CF models + Groq models tagged.
                Row(Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    AiCatalog.chat.forEach { m ->
                        FilterChip(selected = modelSel == "cf:${m.key}",
                            onClick = {
                                modelSel = "cf:${m.key}"
                                AiStore.setPref(context, "model", modelSel)
                            },
                            label = { Text(m.label + " [CF]", maxLines = 1) },
                            shape = PillShape)
                    }
                    groqModels.forEach { (id, _) ->
                        FilterChip(selected = modelSel == "groq:$id",
                            onClick = {
                                modelSel = "groq:$id"
                                AiStore.setPref(context, "model", modelSel)
                            },
                            label = { Text("$id [Groq]", maxLines = 1) },
                            shape = PillShape)
                    }
                    InfoButton("Model",
                        "Cloudflare models share 10,000 free Neurons/day. " +
                            "Groq models use your keys (Keys tab).")
                }
                Row(Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Vision:", style = MaterialTheme.typography.labelLarge)
                    AiCatalog.vision.forEach { m ->
                        FilterChip(selected = vision == m.key,
                            onClick = {
                                vision = m.key
                                AiStore.setPref(context, "vision", vision)
                            },
                            label = { Text(m.label) }, shape = PillShape)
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
                                                            .take(1500), "en")
                                                    warnCheck(AiStore.recordCf(
                                                        context, AiCatalog.TTS_EN,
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
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AiCatalog.image.forEach { m ->
                            FilterChip(selected = imageModel == m.key,
                                onClick = {
                                    imageModel = m.key
                                    AiStore.setPref(context, "imageModel", m.key)
                                },
                                label = { Text(m.label) }, shape = PillShape)
                        }
                    }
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
                            val m = AiCatalog.image
                                .firstOrNull { it.key == imageModel }
                                ?: AiCatalog.image[0]
                            val suffix = AiCatalog.styles
                                .firstOrNull { it.first == style }?.second ?: ""
                            run("Drawing…") {
                                val (bytes, neurons) = cf().image(m.id,
                                    (imagePrompt.trim() + suffix).take(2000))
                                warnCheck(AiStore.recordCf(context, m.id, neurons))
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
                                Text(" Save to Downloads/g-net")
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("whisper" to "Whisper", "nova" to "Nova-3")
                            .forEach { (key, label) ->
                                FilterChip(selected = stt == key,
                                    onClick = {
                                        stt = key
                                        AiStore.setPref(context, "stt", key)
                                    },
                                    label = { Text(label) }, shape = PillShape)
                            }
                    }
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
                                    val (bytes, neurons) = cf()
                                        .tts(sayText.trim(), sayLang)
                                    warnCheck(AiStore.recordCf(context,
                                        if (sayLang == "es") AiCatalog.TTS_ES
                                        else AiCatalog.TTS_EN, neurons))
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
                                val (out, neurons) = cf()
                                    .translate(trText.trim(), source, target)
                                warnCheck(AiStore.recordCf(context,
                                    AiCatalog.TRANSLATE, neurons))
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
                        Text("No keys yet. Add one to use Groq models in Chat.",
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
                                        "now in the Chat picker."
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
        }
        Spacer(Modifier.height(4.dp))
    }
}
