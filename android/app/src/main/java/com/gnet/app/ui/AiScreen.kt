package com.gnet.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gnet.app.core.CloudflareApi
import com.gnet.app.data.LogStore
import com.gnet.app.data.UtilityAccounts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Workers AI models offered in the picker (id -> short label). */
private val AI_MODELS = listOf(
    "@cf/meta/llama-3.1-8b-instruct" to "Llama 3.1 8B",
    "@cf/meta/llama-3.2-3b-instruct" to "Llama 3.2 3B",
    "@cf/meta/llama-3.3-70b-instruct-fp8-fast" to "Llama 3.3 70B",
    "@cf/qwen/qwen1.5-7b-chat-awq" to "Qwen 1.5 7B",
)

private data class AiMessage(val role: String, val content: String)

/**
 * Utilities -> AI: chat with Cloudflare Workers AI on the active
 * Cloudflare account (Utilities -> Cloudflare). Calls follow the
 * "ai" Use G-net switch. [stopToken] increments when the Utilities
 * list stop button is pressed; the in-flight generation job is
 * cancelled (the underlying request may still finish server-side).
 */
@Composable
fun AiScreen(
    vm: GNetViewModel,
    stopToken: Int,
    onOpenCloudflare: () -> Unit,
) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()
    // Reloaded each time the page is entered (fresh composition),
    // so an account added in the Cloudflare section shows up here.
    val account = remember(context) {
        UtilityAccounts.load(context).activeCf
    }
    val usable = account != null && account.token.isNotBlank() &&
        account.accountId.isNotBlank()

    var messages by remember { mutableStateOf<List<AiMessage>>(emptyList()) }
    var input by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(AI_MODELS.first().first) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    // Generation counter: a stopped request that finishes late must
    // not clear the busy state (or append) over a newer request.
    var generation by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    fun stopGeneration() {
        if (busy) error = "Stopped."
        generation++
        job?.cancel()
        job = null
        busy = false
    }

    // Utilities-list stop button.
    LaunchedEffect(stopToken) {
        if (stopToken > 0) stopGeneration()
    }
    LaunchedEffect(messages.size, busy) {
        val count = messages.size + if (busy) 1 else 0
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || busy || !usable) return
        val acct = account ?: return
        val history = messages + AiMessage("user", text)
        messages = history
        input = ""
        error = null
        busy = true
        val gen = ++generation
        val chosenModel = model
        job = scope.launch {
            val myJob = currentCoroutineContext()[Job]
            try {
                val api = CloudflareApi(
                    settings, acct.token,
                    useGnet = settings.useGnetFor("ai"),
                )
                val payload = JSONObject().put(
                    "messages",
                    JSONArray().apply {
                        history.takeLast(20).forEach { m ->
                            put(
                                JSONObject()
                                    .put("role", m.role)
                                    .put("content", m.content),
                            )
                        }
                    },
                )
                val response = api.postJson(
                    "/accounts/${acct.accountId}/ai/run/$chosenModel",
                    payload,
                )
                val result = response.result()
                val reply = when (result) {
                    is JSONObject -> result.optString("response")
                    is String -> result
                    else -> ""
                }.trim()
                if (reply.isBlank()) {
                    throw IllegalStateException(
                        "The model returned an empty reply.",
                    )
                }
                if (gen == generation) {
                    messages = messages + AiMessage("assistant", reply)
                }
            } catch (e: CancellationException) {
                if (gen == generation) error = "Stopped."
                throw e
            } catch (e: Exception) {
                LogStore.log("ai", "run failed: ${e.message}")
                if (gen == generation) {
                    error = e.message ?: "AI request failed."
                }
            } finally {
                if (gen == generation) busy = false
                if (job === myJob) job = null
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader(
            title = "AI",
            info = "Chat with Cloudflare Workers AI using the " +
                "active Cloudflare account. Requests follow the " +
                "AI Use G-net switch on the Utilities list.",
            actions = {
                if (messages.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            stopGeneration()
                            messages = emptyList()
                            error = null
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "Clear chat",
                            tint = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            },
        )

        if (!usable) {
            RelayCard {
                Column(
                    Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        IconCircle(Icons.Outlined.Cloud)
                        Text(
                            if (account == null) {
                                "No Cloudflare account yet."
                            } else {
                                "The active Cloudflare account is " +
                                    "missing its token or account ID."
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        "AI runs on Workers AI, so it needs a " +
                            "Cloudflare API token with Workers AI " +
                            "access. Add one in the Cloudflare " +
                            "section, then come back here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    Button(
                        onClick = onOpenCloudflare,
                        shape = PillShape,
                    ) { Text("Open Cloudflare") }
                }
            }
            return@Column
        }

        // Model picker.
        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AI_MODELS.forEach { (id, label) ->
                FilterChip(
                    selected = model == id,
                    onClick = { model = id },
                    label = {
                        Text(
                            label, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = if (model == id) {
                        {
                            Icon(
                                Icons.Outlined.AutoAwesome, null,
                                Modifier.size(16.dp),
                            )
                        }
                    } else {
                        null
                    },
                    shape = PillShape,
                )
            }
            InfoButton(
                "Model",
                "Workers AI model for the next message. Larger " +
                    "models answer better but use more of the " +
                    "account's daily neuron allowance.",
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (messages.isEmpty()) {
                item {
                    RelayCard {
                        Row(
                            Modifier.padding(
                                horizontal = 18.dp, vertical = 16.dp,
                            ),
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(12.dp),
                        ) {
                            IconCircle(Icons.Outlined.AutoAwesome)
                            Text(
                                "Ask anything to start the chat.",
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            items(messages) { message ->
                val mine = message.role == "user"
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = if (mine) {
                        Arrangement.End
                    } else {
                        Arrangement.Start
                    },
                ) {
                    Surface(
                        shape = CardShape,
                        color = if (mine) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = if (mine) {
                            null
                        } else {
                            BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme
                                    .outlineVariant,
                            )
                        },
                        modifier = Modifier.widthIn(max = 320.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                message.content,
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                color = if (mine) {
                                    MaterialTheme.colorScheme.surface
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.padding(
                                    horizontal = 14.dp, vertical = 10.dp,
                                ),
                            )
                        }
                    }
                }
            }
            if (busy) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            "Generating…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            }
        }

        error?.let { message ->
            Surface(
                shape = CardShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp, MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(
                        horizontal = 14.dp, vertical = 10.dp,
                    ),
                )
            }
        }

        // Composer.
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("Message") },
                shape = RoundedCornerShape(8.dp),
                minLines = 1,
                maxLines = 4,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                IconButton(onClick = { stopGeneration() }) {
                    Icon(
                        Icons.Filled.Stop,
                        contentDescription = "Stop generation",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                IconButton(
                    onClick = { send() },
                    enabled = input.isNotBlank(),
                ) {
                    Icon(
                        Icons.Outlined.Send,
                        contentDescription = "Send",
                        tint = if (input.isNotBlank()) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
