package com.hypernpu.ai.llm

import com.hypernpu.ai.core.arbiter.ResourceArbiter
import com.hypernpu.ai.core.arbiter.WorkloadKind
import com.hypernpu.ai.core.logging.HyperLog
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.diagnostics.DiagnosticsEngine
import com.hypernpu.ai.rag.VisualRagEngine
import com.hypernpu.ai.vision.SmartCurationEngine
import com.hypernpu.ai.web.WebSearchEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ToolCallPayload(
    val tool: String,
    val percent: Int = 20,
    val query: String = "",
    val reply: String = ""
)

enum class ThinkingLevel(
    val label: String,
    val enableThinking: Boolean,
    val tokenBudget: Int,
    val instruction: String
) {
    LOW("LOW", false, 0, "Answer directly and fast with minimal reasoning."),
    MID("MID", true, 192, "Think briefly through the key facts before answering clearly."),
    HIGH("HIGH", true, 512, "Think deeply step-by-step, verify details and edge cases, and provide a well-structured answer.")
}

enum class OutputLength(val label: String, val maxTokens: Int?, val instruction: String) {
    AUTO("AUTO", null, "Automatically choose the ideal response length for the question."),
    SHORT("LOW", 160, "Keep the answer very short: 3 to 5 lines maximum."),
    MEDIUM("MID", 420, "Write a medium-length answer: 1 to 2 clear paragraphs."),
    LONG("HIGH", 1536, "Write a comprehensive, in-depth multi-section answer with full details.")
}

data class AssistantTurnResult(
    val replyText: String,
    val thoughtText: String? = null,
    val executedTool: String? = null,
    val navigationTarget: String? = null
)

/**
 * Module D: Conversational Orchestrator with Live Internet RAG + Local Diagnostics + ThinkingConfig.
 */
class LocalToolRegistry(
    private val arbiter: ResourceArbiter,
    private val modelRepository: ModelRepository,
    private val llmEngine: LlmEngine,
    private val curationEngine: SmartCurationEngine,
    private val visualRagEngine: VisualRagEngine,
    private val diagnosticsEngine: DiagnosticsEngine,
    private val webSearchEngine: WebSearchEngine
) {

    fun cancelActivePrompt() {
        llmEngine.cancelGeneration()
    }

    fun resetChatSession() {
        llmEngine.resetSession()
    }

    suspend fun handleUserPrompt(
        userMessage: String,
        webEnabled: Boolean = true,
        npuOnly: Boolean = true,
        ragEnabled: Boolean = false,
        thinkingLevel: ThinkingLevel = ThinkingLevel.MID,
        outputLength: OutputLength = OutputLength.AUTO,
        history: List<Pair<String, String>> = emptyList(),
        onPartialUpdate: (answer: String, thought: String) -> Unit = { _, _ -> }
    ): AssistantTurnResult {
        val t0 = System.currentTimeMillis()
        val isHebrew = userMessage.any { it in '\u0590'..'\u05FF' }
        val lower = userMessage.lowercase()
        llmEngine.npuOnlyMode = npuOnly
        HyperLog.i("Chat", "Prompt (${if (isHebrew) "HE" else "EN"}, web=$webEnabled, npuOnly=$npuOnly, rag=$ragEnabled, think=${thinkingLevel.label}, out=${outputLength.label}): $userMessage")

        val directTool = routeDeterministically(userMessage)
        if (directTool.tool == "model_status" || (ragEnabled && directTool.tool in listOf("curate_gallery", "search_gallery"))) {
            return executeToolCall(directTool, isHebrew)
        }

        val liveDate = webSearchEngine.getLiveDateTimeContext()
        val isNewsQuery = lower.contains("חדשות") || lower.contains("news") || lower.contains("עדכונ") || lower.contains("מה חדש")
        val isDateQuery = lower.contains("איזה יום") || lower.contains("מה התאריך") || lower.contains("מה השעה") ||
            lower.contains("what day") || lower.contains("what date") || lower.contains("what time") || lower == "תאריך"
        val isPhoneQuery = directTool.tool == "run_diagnostics" || lower.contains("מצב הטלפון") ||
            lower.contains("מצב טלפון") || lower.contains("phone status")
        val isMathQuery = isPureMathQuery(lower)

        val contextBlocks = mutableListOf("Current Date/Time: $liveDate")
        var fallbackLiveText: String? = null

        if (isPhoneQuery) {
            val snap = diagnosticsEngine.collectSnapshot()
            val advice = diagnosticsEngine.analyzeDeterministic(snap)
            val phoneSummary = if (isHebrew) {
                "מצב הטלפון (${advice.severity}): סוללה ${snap.batteryPercent}% (${snap.batteryTempC}°C), זיכרון פנוי ${snap.ramAvailableMb}MB/${snap.ramTotalMb}MB, אחסון פנוי ${"%.1f".format(snap.storageFreeGb)}GB, תרמיקה: ${snap.thermalLabel}. ${advice.summary}"
            } else {
                "Phone Status (${advice.severity}): Battery ${snap.batteryPercent}% (${snap.batteryTempC}°C), RAM ${snap.ramAvailableMb}MB/${snap.ramTotalMb}MB free, Storage ${"%.1f".format(snap.storageFreeGb)}GB free, Thermal: ${snap.thermalLabel}. ${advice.summary}"
            }
            contextBlocks += phoneSummary
            fallbackLiveText = phoneSummary
        }

        if (isDateQuery) {
            fallbackLiveText = if (isHebrew) "היום $liveDate" else "Today is $liveDate"
        }

        if (webEnabled && isNewsQuery) {
            val headlines = webSearchEngine.fetchTopNews(hebrew = isHebrew, limit = 6)
            if (headlines.isNotEmpty()) {
                val joined = headlines.mapIndexed { i, h -> "${i + 1}. $h" }.joinToString("\n")
                contextBlocks += "Live Top News Headlines:\n$joined"
                fallbackLiveText = (if (isHebrew) "כותרות החדשות להיום ($liveDate):\n" else "Top News ($liveDate):\n") + joined
            }
        } else if (webEnabled && !isDateQuery && !isPhoneQuery && !isGreeting(lower) && !isMathQuery) {
            val snippets = webSearchEngine.searchWeb(userMessage, limit = 4)
            if (snippets.isNotEmpty()) {
                val joined = snippets.joinToString("\n- ", prefix = "- ")
                contextBlocks += "Live Web Search Results:\n$joined"
                fallbackLiveText = joined
            }
        }
        if (ragEnabled && !isDateQuery && !isPhoneQuery && !isGreeting(lower) && !isMathQuery) {
            val ragResponse = visualRagEngine.search(userMessage, limit = 5)
            if (ragResponse.results.isNotEmpty()) {
                val ragLines = ragResponse.results.joinToString("\n") { scored ->
                    val pct = (scored.similarity * 100f).toInt()
                    val tags = if (scored.photo.tags.isNotBlank()) " [${scored.photo.tags}]" else ""
                    "- ${scored.photo.displayName} (${pct}% match, ${scored.photo.relativePath})$tags"
                }
                contextBlocks += "[GALLERY RAG MATCHES]\n$ragLines"
            }
        }

        val bestLlm = modelRepository.getBestInstalledLlmModel()
        if (bestLlm != null) {
            val exclusiveRes = arbiter.withExclusiveWorkload(WorkloadKind.LLM_ENGINE, "NPU Chat") {
                val loadRes = if (!llmEngine.isLoaded()) llmEngine.load(bestLlm.localPath) else Result.success(Unit)
                if (loadRes.isFailure) {
                    throw loadRes.exceptionOrNull() ?: IllegalStateException("Model load failed")
                }

                val groundedPrompt = buildString {
                    appendLine("You are HyperNPU, an intelligent on-device AI assistant with live internet & phone telemetry access.")
                    appendLine("Use ONLY the verified live context below when answering about date, news, or phone status.")
                    appendLine("Thinking depth (${thinkingLevel.label}): ${thinkingLevel.instruction}")
                    appendLine("Output length (${outputLength.label}): ${outputLength.instruction}")
                    if (isHebrew) appendLine("Reply in natural, clear Hebrew (or concise English if technical).")
                    if (history.isNotEmpty()) {
                        appendLine("\n[RECENT CONVERSATION]")
                        history.takeLast(3).forEach { (role, text) ->
                            appendLine("$role: ${text.take(240)}")
                        }
                    }
                    appendLine("\n[LIVE CONTEXT]")
                    contextBlocks.forEach { appendLine(it) }
                    appendLine("[/LIVE CONTEXT]")
                    appendLine("User: $userMessage")
                }

                llmEngine.generateStreaming(
                    prompt = groundedPrompt,
                    enableThinking = thinkingLevel.enableThinking,
                    thinkingBudget = thinkingLevel.tokenBudget,
                    maxOutputTokens = outputLength.maxTokens,
                    onPartial = onPartialUpdate
                ).getOrThrow()
            }

            val dt = System.currentTimeMillis() - t0
            return exclusiveRes.fold(
                onSuccess = { out ->
                    val cleaned = out.answer.trim().ifBlank { fallbackLiveText ?: "(Empty model output)" }
                    val speedStr = if (out.approxTokPerSec > 0.1) " • ~${"%.1f".format(out.approxTokPerSec)} tok/s" else ""
                    HyperLog.i("Chat", "LLM replied in ${dt}ms via ${llmEngine.backendName}$speedStr")
                    AssistantTurnResult(
                        replyText = cleaned,
                        thoughtText = out.thought.trim().ifBlank { null },
                        executedTool = "${bestLlm.entry.name} • ${llmEngine.backendName} • ${dt}ms$speedStr"
                    )
                },
                onFailure = { err ->
                    HyperLog.e("Chat", "LLM blocked or failed", err)
                    val msg = err.message ?: "Generation error"
                    AssistantTurnResult(
                        replyText = if (fallbackLiveText != null) "$fallbackLiveText\n\n[$msg]" else msg,
                        executedTool = llmEngine.backendName
                    )
                }
            )
        }

        val dt = System.currentTimeMillis() - t0
        if (fallbackLiveText != null) {
            return AssistantTurnResult(fallbackLiveText, executedTool = "Live Web/System • ${dt}ms")
        }
        return executeToolCall(directTool, isHebrew, originalInput = userMessage)
    }

    private fun isPureMathQuery(lower: String): Boolean {
        val t = lower.trim()
        if (t.startsWith("calculate ") || t.startsWith("calc ") || t.startsWith("חשב ")) return true
        return t.matches(Regex("^[\\d\\s+\\-*/().=x×÷^%]+$"))
    }

    private fun isGreeting(lower: String): Boolean {
        val t = lower.trim()
        return t in listOf("היי", "הי", "שלום", "אהלן", "מה נשמע", "hi", "hello", "hey")
    }

    private suspend fun executeToolCall(
        call: ToolCallPayload,
        isHebrew: Boolean,
        originalInput: String = ""
    ): AssistantTurnResult {
        return when (call.tool.lowercase()) {
            "curate_gallery" -> {
                val pct = call.percent.coerceIn(5, 50)
                val res = curationEngine.scanGallery(bottomPercent = pct, maxPhotosToScan = 250)
                res.fold(
                    onSuccess = { r ->
                        val mb = r.reclaimableBytes / (1024.0 * 1024.0)
                        val msg = if (isHebrew) {
                            "סרקתי ${r.totalScanned} תמונות (${r.backendUsed}). נמצאו ${r.flagged.size} מועמדות למחיקה."
                        } else {
                            "Scanned ${r.totalScanned} photos (${r.backendUsed}). Flagged ${r.flagged.size} items (~${"%.1f".format(mb)} MB)."
                        }
                        AssistantTurnResult(msg, executedTool = "curate_gallery($pct%)", navigationTarget = "curate")
                    },
                    onFailure = { err ->
                        AssistantTurnResult("Curation paused: ${err.message}", executedTool = "curate_gallery")
                    }
                )
            }

            "search_gallery" -> {
                val q = call.query.ifBlank { "screenshot" }
                val res = visualRagEngine.search(q, limit = 20)
                val msg = if (isHebrew) {
                    "חיפוש עבור \"$q\" החזיר ${res.results.size} תוצאות תוך ${res.latencyMs}ms."
                } else {
                    "Search for \"$q\" returned ${res.results.size} matches in ${res.latencyMs}ms."
                }
                AssistantTurnResult(msg, executedTool = "search_gallery($q)", navigationTarget = "search")
            }

            "model_status" -> {
                val statuses = modelRepository.refreshStatuses()
                val installed = statuses.count { it.installed }
                val msg = if (isHebrew) {
                    "מותקנים $installed מתוך ${statuses.size} מודלים."
                } else {
                    "$installed of ${statuses.size} manifest models installed."
                }
                AssistantTurnResult(msg, executedTool = "model_status()")
            }

            else -> {
                val msg = if (isHebrew) {
                    "היי! 👋 אני מחובר לאינטרנט ולטלפון. נסה לשאול: 'איזה יום היום?', 'תעשה לי סיכום חדשות היום', או 'מה מצב הטלפון?'."
                } else {
                    "Hey! 👋 I have live Web & Phone access. Ask: 'What day is it?', 'Summarize today's news', or 'Phone status'."
                }
                AssistantTurnResult(msg, executedTool = "Live Assistant")
            }
        }
    }

    companion object {
        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun extractToolCallJson(raw: String): ToolCallPayload? {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start == -1 || end <= start) return null
            val slice = raw.substring(start, end + 1)
            return runCatching {
                jsonParser.decodeFromString(ToolCallPayload.serializer(), slice)
            }.getOrNull()
        }

        internal fun routeDeterministically(input: String): ToolCallPayload {
            val lower = input.lowercase()
            return when {
                lower.contains("curate") || lower.contains("trash") || lower.contains("clean") ||
                    lower.contains("נקה") || lower.contains("סינון") || lower.contains("סרוק תמונות") -> {
                    val pct = Regex("(\\d{1,2})\\s*%").find(lower)?.groupValues?.get(1)?.toIntOrNull() ?: 20
                    ToolCallPayload(tool = "curate_gallery", percent = pct)
                }
                lower.contains("search gallery") || lower.contains("find photo") ||
                    lower.contains("חפש בגלריה") || lower.contains("תמונות של") -> {
                    val cleaned = input.replace(Regex("(search gallery|find photo|חפש בגלריה|תמונות של)"), "").trim()
                    ToolCallPayload(tool = "search_gallery", query = cleaned.ifBlank { "screenshot" })
                }
                lower.contains("diag") || lower.contains("battery") || lower.contains("thermal") || lower.contains("ram") ||
                    lower.contains("סוללה") || lower.contains("טמפ") || lower.contains("אבחון") || lower.contains("מצב הטלפון") -> {
                    ToolCallPayload(tool = "run_diagnostics")
                }
                lower.contains("model status") || lower.contains("מצב מודלים") -> {
                    ToolCallPayload(tool = "model_status")
                }
                else -> ToolCallPayload(tool = "chat", reply = "")
            }
        }
    }
}
