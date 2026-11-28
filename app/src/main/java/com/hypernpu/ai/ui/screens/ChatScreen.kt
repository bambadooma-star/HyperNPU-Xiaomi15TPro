package com.hypernpu.ai.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.llm.LlmEngine
import com.hypernpu.ai.llm.LocalToolRegistry
import com.hypernpu.ai.ui.theme.AmberWarn
import com.hypernpu.ai.ui.theme.EmeraldOk
import kotlinx.coroutines.launch

data class ChatBubble(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val toolBadge: String? = null
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    toolRegistry: LocalToolRegistry,
    modelRepository: ModelRepository,
    llmEngine: LlmEngine,
    onOpenModelManager: () -> Unit,
    onNavigateTab: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val statuses by modelRepository.statuses.collectAsState()
    val selectedLlmId by modelRepository.selectedLlmId.collectAsState()

    val activeLlm = remember(statuses, selectedLlmId) {
        modelRepository.getBestInstalledLlmModel()
    }

    var input by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var webEnabled by remember { mutableStateOf(true) }
    var npuOnly by remember { mutableStateOf(false) }
    var currentBackend by remember { mutableStateOf(llmEngine.backendName) }
    var messages by remember {
        mutableStateOf(
            listOf(
                ChatBubble(
                    id = 1L,
                    isUser = false,
                    text = "HyperNPU Assistant ready (Live Web + Phone Telemetry). Ask anything in Hebrew or English!"
                )
            )
        )
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    fun send(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || isBusy) return
        isBusy = true
        input = ""
        val userMsg = ChatBubble(System.nanoTime(), isUser = true, text = trimmed)
        messages = messages + userMsg

        scope.launch {
            val result = toolRegistry.handleUserPrompt(
                userMessage = trimmed,
                webEnabled = webEnabled,
                npuOnly = npuOnly
            )
            currentBackend = llmEngine.backendName
            messages = messages + ChatBubble(
                id = System.nanoTime(),
                isUser = false,
                text = result.replyText,
                toolBadge = result.executedTool
            )
            isBusy = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        // Active Model Banner + Web & NPU-Only Toggles
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (activeLlm != null) "Model: ${activeLlm.entry.name}" else "Model: None (Live Web Router)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (activeLlm != null) EmeraldOk else AmberWarn
                        )
                        Text(
                            text = "Engine: $currentBackend",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(onClick = onOpenModelManager) {
                        Text("Switch", maxLines = 1, softWrap = false)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            listOf(
                "חדשות היום" to "תעשה לי סיכום חדשות היום",
                "איזה יום היום?" to "איזה יום היום?",
                "מצב הטלפון" to "מה מצב הטלפון?",
                "בדוק סוללה" to "בדוק סוללה וטמפרטורה"
            ).forEach { (label, prompt) ->
                AssistChip(
                    onClick = { send(prompt) },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
                )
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
                        Text(
                            text = if (msg.isUser) "You" else "HyperNPU",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        msg.toolBadge?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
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
                placeholder = { Text(if (isBusy) "Thinking..." else "Ask HyperNPU (EN / עברית)...") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(input) }),
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { send(input) }, enabled = !isBusy) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
        }
    }
}
