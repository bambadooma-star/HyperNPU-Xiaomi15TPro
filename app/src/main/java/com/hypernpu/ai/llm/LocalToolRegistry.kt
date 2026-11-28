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

data class AssistantTurnResult(
    val replyText: String,
    val executedTool: String? = null,
    val navigationTarget: String? = null
)

/**
 * Module D: Conversational Orchestrator with Live Internet RAG + Local Diagnostics + Strict NPU-Only Support.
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

    suspend fun handleUserPrompt(
        userMessage: String,
        webEnabled: Boolean = true,
        npuOnly: Boolean = false
    ): AssistantTurnResult {
        val t0 = System.currentTimeMillis()
        val isHebrew = userMessage.any { it in '\u0590'..'\u05FF' }
        val lower = userMessage.lowercase()
        llmEngine.npuOnlyMode = npuOnly
        HyperLog.i("Chat", "Prompt (${if (isHebrew) "HE" else "EN"}, web=$webEnabled, npuOnly=$npuOnly): $userMessage")

        // 1. Direct gallery/model tools
        val directTool = routeDeterministically(userMessage)
        if (directTool.tool in listOf("curate_gallery", "search_gallery", "model_status")) {
            return executeToolCall(directTool, isHebrew)
        }

        // 2. Gather live grounded context (Date/Time + Diagnostics + News/Web)
        val liveDate = webSearchEngine.getLiveDateTimeContext()
        val isNewsQuery = lower.contains("חדשות") || lower.contains("news") || lower.contains("עדכונ") || lower.contains("מה חדש")
        val isDateQuery = lower.contains("איזה יום") || lower.contains("מה התאריך") || lower.contains("מה השעה") ||
            lower.contains("what day") || lower.contains("what date") || lower.contains("what time")
        val isPhoneQuery = directTool.tool == "run_diagnostics" || lower.contains("מצב הטלפון") || lower.contains("phone status")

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
            val headlines = webSearchEngine.fetchTopNews(hebrew = isHebrew, limit = 7)
            if (headlines.isNotEmpty()) {
                val joined = headlines.mapIndexed { i, h -> "${i + 1}. $h" }.joinToString("\n")
                contextBlocks += "Live Top News Headlines:\n$joined"
                fallbackLiveText = (if (isHebrew) "כותרות החדשות להיום ($liveDate):\n" else "Top News ($liveDate):\n") + joined
            }
        } else if (webEnabled && !isDateQuery && !isPhoneQuery && !isGreeting(lower)) {
            val snippets = webSearchEngine.searchWeb(userMessage, limit = 4)
            if (snippets.isNotEmpty()) {
                val joined = snippets.joinToString("\n- ", prefix = "- ")
                contextBlocks += "Live Web Search Results:\n$joined"
                fallbackLiveText = joined
            }
        }

        // 3. Run on-device LLM with grounded live context (if installed)
        val bestLlm = modelRepository.getBestInstalledLlmModel()
        if (bestLlm != null) {
            val acquired = arbiter.acquireWorkload(WorkloadKind.LLM_ENGINE)
            if (acquired.isFailure) {
                val msg = acquired.exceptionOrNull()?.message ?: "Resource arbiter busy"
                HyperLog.w("Chat", "Arbiter blocked LLM: $msg")
                return AssistantTurnResult(fallbackLiveText ?: msg, executedTool = "Arbiter Guard")
            }

            val loadRes = if (!llmEngine.isLoaded()) llmEngine.load(bestLlm.localPath) else Result.success(Unit)
            if (loadRes.isFailure) {
                val err = loadRes.exceptionOrNull()?.message ?: "Model load failed"
                val combined = if (fallbackLiveText != null) "$fallbackLiveText\n\n[$err]" else err
                return AssistantTurnResult(combined, executedTool = llmEngine.backendName)
            }

            val groundedPrompt = buildString {
                appendLine("You are HyperNPU, an intelligent on-device AI assistant with live internet & phone telemetry access.")
                appendLine("Use ONLY the verified live context below when answering about date, news, weather, or phone status. Be concise and helpful.")
                if (isHebrew) appendLine("Reply in natural, clear Hebrew (or concise English if technical).")
                appendLine()
                appendLine("[LIVE CONTEXT]")
                contextBlocks.forEach { appendLine(it) }
                appendLine("[/LIVE CONTEXT]")
                appendLine("User: $userMessage")
            }

            val genRes = llmEngine.generateOnce(groundedPrompt)
            val dt = System.currentTimeMillis() - t0
            return genRes.fold(
                onSuccess = { text ->
                    val cleaned = text.trim().ifBlank { fallbackLiveText ?: "(Empty model output)" }
                    HyperLog.i("Chat", "LLM replied in ${dt}ms via ${llmEngine.backendName}")
                    AssistantTurnResult(
                        replyText = cleaned,
                        executedTool = "${bestLlm.entry.name} • ${llmEngine.backendName} • ${dt}ms"
                    )
                },
                onFailure = { err ->
                    HyperLog.e("Chat", "LLM generation failed", err)
                    AssistantTurnResult(
                        replyText = fallbackLiveText ?: "Generation error: ${err.message}",
                        executedTool = "Live Fallback (${err.message})"
                    )
                }
            )
        }

        // 4. No LLM installed: return live web/news/date/phone result directly
        val dt = System.currentTimeMillis() - t0
        if (fallbackLiveText != null) {
            return AssistantTurnResult(fallbackLiveText, executedTool = "Live Web/System • ${dt}ms")
        }
        return executeToolCall(directTool, isHebrew, originalInput = userMessage)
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
