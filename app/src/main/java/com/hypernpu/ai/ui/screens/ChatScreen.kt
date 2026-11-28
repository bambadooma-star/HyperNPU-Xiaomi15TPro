package com.hypernpu.ai.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.llm.ChatHistoryStore
import com.hypernpu.ai.llm.ChatSession
import com.hypernpu.ai.llm.LlmEngine
import com.hypernpu.ai.llm.LocalToolRegistry
import com.hypernpu.ai.llm.OutputLength
import com.hypernpu.ai.llm.ThinkingLevel
import com.hypernpu.ai.ui.theme.AmberWarn
import com.hypernpu.ai.ui.theme.CoralAlert
import com.hypernpu.ai.ui.theme.EmeraldOk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatBubble(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val thoughtText: String? = null,
    val toolBadge: String? = null
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    toolRegistry: LocalToolRegistry,
    modelRepository: ModelRepository,
    llmEngine: LlmEngine,
    chatHistoryStore: ChatHistoryStore,
    appScope: CoroutineScope,
    onOpenModelManager: () -> Unit,
    onNavigateTab: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    val statuses by modelRepository.statuses.collectAsState()
    val selectedLlmId by modelRepository.selectedLlmId.collectAsState()

    val activeLlm = remember(statuses, selectedLlmId) {
        modelRepository.getBestInstalledLlmModel()
    }

    val welcomeBubble = remember {
        ChatBubble(
            id = 1L,
            isUser = false,
            text = "HyperNPU Assistant ready (Live Web + Phone Telemetry). Ask anything in Hebrew or English!"
        )
    }

    var currentSessionId by remember {
        val latest = chatHistoryStore.listSessions().firstOrNull() ?: chatHistoryStore.createSession()
        mutableLongStateOf(latest.id)
    }
    var messages by remember {
        val stored = chatHistoryStore.getMessages(currentSessionId)
        val initial = if (stored.isEmpty()) {
            listOf(welcomeBubble)
        } else {
            stored.map { ChatBubble(it.id + 10_000L, it.isUser, it.text, it.thoughtText, it.toolBadge) }
        }
        mutableStateOf(initial)
    }
    var sessions by remember { mutableStateOf(chatHistoryStore.listSessions()) }
    var showHistorySheet by remember { mutableStateOf(false) }

    var input by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var webEnabled by remember { mutableStateOf(true) }
    var npuOnly by remember { mutableStateOf(true) }
    var ragEnabled by remember { mutableStateOf(false) }
    var thinkingLevel by remember { mutableStateOf(ThinkingLevel.MID) }
    var outputLength by remember { mutableStateOf(OutputLength.AUTO) }
    var showThinking by remember { mutableStateOf(false) }
    var settingsExpanded by remember { mutableStateOf(false) }
    var currentBackend by remember { mutableStateOf(llmEngine.backendName) }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty() && !listState.isScrollInProgress) {
            listState.scrollToItem(messages.lastIndex, scrollOffset = 100_000)
        }
    }

    fun startNewChat() {
        if (isBusy) return
        toolRegistry.resetChatSession()
        ragEnabled = false
        val fresh = chatHistoryStore.createSession()
        currentSessionId = fresh.id
        messages = listOf(welcomeBubble)
        sessions = chatHistoryStore.listSessions()
    }

    fun loadSession(session: ChatSession) {
        if (isBusy) return
        toolRegistry.resetChatSession()
        currentSessionId = session.id
        val stored = chatHistoryStore.getMessages(session.id)
        messages = if (stored.isEmpty()) {
            listOf(welcomeBubble)
        } else {
            stored.map { ChatBubble(it.id + 10_000L, it.isUser, it.text, it.thoughtText, it.toolBadge) }
        }
        showHistorySheet = false
    }

    fun send(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || isBusy) return
        isBusy = true
        input = ""
        val history = messages.filter { it.id != 1L }.takeLast(6).map {
            (if (it.isUser) "User" else "Assistant") to it.text
        }
        chatHistoryStore.appendMessage(currentSessionId, isUser = true, text = trimmed)

        val userMsg = ChatBubble(System.nanoTime(), isUser = true, text = trimmed)
        val streamingId = System.nanoTime() + 1L
        val placeholderAi = ChatBubble(streamingId, isUser = false, text = "Thinking...", toolBadge = "Streaming...")
        messages = messages + userMsg + placeholderAi

        activeJob = appScope.launch {
            val result = toolRegistry.handleUserPrompt(
                userMessage = trimmed,
                webEnabled = webEnabled,
                npuOnly = npuOnly,
                ragEnabled = ragEnabled,
                thinkingLevel = thinkingLevel,
                outputLength = outputLength,
                history = history,
                onPartialUpdate = { answer, thought ->
                    messages = messages.map {
                        if (it.id == streamingId) {
                            it.copy(
                                text = answer.ifBlank { if (thought.isNotBlank()) "Thinking on NPU..." else "Thinking..." },
                                thoughtText = thought.ifBlank { null }
                            )
                        } else it
                    }
                }
            )
            currentBackend = llmEngine.backendName
            val finalThought = result.thoughtText ?: messages.firstOrNull { it.id == streamingId }?.thoughtText
            chatHistoryStore.appendMessage(
                sessionId = currentSessionId,
                isUser = false,
                text = result.replyText,
                thoughtText = finalThought,
                toolBadge = result.executedTool
            )
            sessions = chatHistoryStore.listSessions()
            messages = messages.map {
                if (it.id == streamingId) {
                    it.copy(
                        text = result.replyText,
                        thoughtText = finalThought,
                        toolBadge = result.executedTool
                    )
                } else it
            }
            isBusy = false
            activeJob = null
        }
    }

    fun stopGeneration() {
        toolRegistry.cancelActivePrompt()
        activeJob?.cancel()
        activeJob = null
        isBusy = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { settingsExpanded = !settingsExpanded },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (activeLlm != null) activeLlm.entry.name else "No LLM (Live Web Router)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (activeLlm != null) EmeraldOk else AmberWarn
                        )
                        Text(
                            text = if (settingsExpanded) {
                                "Engine: $currentBackend"
                            } else {
                                "${if (npuOnly) "NPU Only" else "Auto"} • ${if (webEnabled) "Web" else "Offline"}${if (ragEnabled) " • RAG" else ""} • Think: ${thinkingLevel.label} • Out: ${outputLength.label}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                sessions = chatHistoryStore.listSessions()
                                showHistorySheet = true
                            },
                            enabled = !isBusy
                        ) {
                            Icon(Icons.Default.History, contentDescription = "Chat History")
                        }
                        IconButton(
                            onClick = { startNewChat() },
                            enabled = !isBusy
                        ) {
                            Icon(Icons.Default.AddComment, contentDescription = "New Chat")
                        }
                        IconButton(onClick = { settingsExpanded = !settingsExpanded }) {
                            Icon(
                                imageVector = if (settingsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (settingsExpanded) "Minimize Settings" else "Expand Settings"
                            )
                        }
                    }
                }
                AnimatedVisibility(visible = settingsExpanded) {
                    Column {
                        Spacer(Modifier.height(4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = webEnabled,
                                onClick = { webEnabled = !webEnabled },
                                label = { Text(if (webEnabled) "Web: ON" else "Web: OFF", style = MaterialTheme.typography.labelSmall) }
                            )
                            FilterChip(
                                selected = npuOnly,
                                onClick = { npuOnly = !npuOnly },
                                label = { Text(if (npuOnly) "NPU Only: ON" else "NPU Only: OFF", style = MaterialTheme.typography.labelSmall) }
                            )
                            FilterChip(
                                selected = ragEnabled,
                                onClick = { ragEnabled = !ragEnabled },
                                label = { Text(if (ragEnabled) "RAG: ON" else "RAG: OFF", style = MaterialTheme.typography.labelSmall) }
                            )
                            FilterChip(
                                selected = thinkingLevel != ThinkingLevel.LOW,
                                onClick = {
                                    val entries = ThinkingLevel.entries
                                    thinkingLevel = entries[(entries.indexOf(thinkingLevel) + 1) % entries.size]
                                },
                                label = { Text("Think: ${thinkingLevel.label}", style = MaterialTheme.typography.labelSmall) }
                            )
                            FilterChip(
                                selected = outputLength != OutputLength.AUTO,
                                onClick = {
                                    val entries = OutputLength.entries
                                    outputLength = entries[(entries.indexOf(outputLength) + 1) % entries.size]
                                },
                                label = { Text("Out: ${outputLength.label}", style = MaterialTheme.typography.labelSmall) }
                            )
                            FilterChip(
                                selected = showThinking,
                                onClick = { showThinking = !showThinking },
                                label = { Text(if (showThinking) "Thought: ON" else "Thought: OFF", style = MaterialTheme.typography.labelSmall) }
                            )
                            OutlinedButton(onClick = onOpenModelManager) {
                                Text("Switch Model", maxLines = 1, softWrap = false)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            listOf(
                                "חדשות" to "תעשה לי סיכום חדשות היום",
                                "תאריך" to "איזה יום היום?",
                                "מצב טלפון" to "מה מצב הטלפון?",
                                "סוללה" to "בדוק סוללה וטמפרטורה"
                            ).forEach { (label, prompt) ->
                                AssistChip(
                                    onClick = { send(prompt) },
                                    enabled = !isBusy,
                                    label = { Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                val container = if (msg.isUser) {
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = container),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (msg.isUser) "You" else "HyperNPU",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (!msg.isUser && msg.text.isNotBlank()) {
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(msg.text)) },
                                    modifier = Modifier.size(20.dp)
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "Copy",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                        msg.toolBadge?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        if (showThinking && !msg.thoughtText.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.background.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(8.dp)) {
                                    Text(
                                        text = "Thinking Process",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = msg.thoughtText,
                                        fontFamily = FontFamily.Monospace,
                                        fontStyle = FontStyle.Italic,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(msg.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        if (isBusy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Spacer(Modifier.height(6.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text(if (isBusy) "Generating (tap Stop to cancel)..." else "Ask HyperNPU (EN / עברית)...") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(input) }),
                modifier = Modifier.weight(1f)
            )
            if (isBusy) {
                IconButton(onClick = { stopGeneration() }) {
                    Icon(
                        imageVector = Icons.Default.StopCircle,
                        contentDescription = "Stop",
                        tint = CoralAlert,
                        modifier = Modifier.size(32.dp)
                    )
                }
            } else {
                IconButton(onClick = { send(input) }) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                }
            }
        }
    }

    if (showHistorySheet) {
        val dateFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }
        ModalBottomSheet(onDismissRequest = { showHistorySheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Chat History (${sessions.size})",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Button(onClick = {
                        showHistorySheet = false
                        startNewChat()
                    }) {
                        Text("New Chat", maxLines = 1, softWrap = false)
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(380.dp)
                ) {
                    items(sessions, key = { it.id }) { session ->
                        val isCurrent = session.id == currentSessionId
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCurrent) {
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { loadSession(session) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = session.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${dateFmt.format(Date(session.updatedAt))} • ${session.messageCount} msgs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = {
                                    chatHistoryStore.deleteSession(session.id)
                                    val remaining = chatHistoryStore.listSessions()
                                    sessions = remaining
                                    if (session.id == currentSessionId) {
                                        val next = remaining.firstOrNull() ?: chatHistoryStore.createSession()
                                        loadSession(next)
                                    }
                                }) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = "Delete Chat",
                                        tint = CoralAlert
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
