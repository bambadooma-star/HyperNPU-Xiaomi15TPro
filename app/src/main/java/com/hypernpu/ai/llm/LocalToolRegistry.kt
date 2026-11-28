package com.hypernpu.ai.llm

import com.hypernpu.ai.core.arbiter.ResourceArbiter
import com.hypernpu.ai.core.arbiter.WorkloadKind
import com.hypernpu.ai.core.logging.HyperLog
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.diagnostics.DiagnosticsEngine
import com.hypernpu.ai.rag.VisualRagEngine
import com.hypernpu.ai.vision.SmartCurationEngine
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
 * Module D: Conversational Orchestrator & Quantized Multilingual Guardrail.
 * - Routes explicit tool intents (curate, search, diagnostics, models) deterministically.
 * - Routes general chat & reasoning to the installed MT6991 NPU .litertlm model when available.
 * - Provides fast bilingual offline fallback when no LLM binary is installed yet.
 */
class LocalToolRegistry(
    private val arbiter: ResourceArbiter,
    private val modelRepository: ModelRepository,
    private val llmEngine: LlmEngine,
    private val curationEngine: SmartCurationEngine,
    private val visualRagEngine: VisualRagEngine,
    private val diagnosticsEngine: DiagnosticsEngine
) {

    suspend fun handleUserPrompt(userMessage: String): AssistantTurnResult {
        val t0 = System.currentTimeMillis()
        val isHebrew = userMessage.any { it in '\u0590'..'\u05FF' }
        HyperLog.i("Chat", "Prompt (${if (isHebrew) "HE" else "EN"}): $userMessage")

        // 1. Check for direct deterministic tool commands first
        val directTool = routeDeterministically(userMessage)
        if (directTool.tool != "chat") {
            HyperLog.i("Chat", "Matched tool: ${directTool.tool}")
            return executeToolCall(directTool, isHebrew)
        }

        // 2. General conversation: use installed MT6991 NPU / GPU .litertlm model if present
        val bestLlm = modelRepository.getBestInstalledLlmModel()
        if (bestLlm != null) {
            val acquired = arbiter.acquireWorkload(WorkloadKind.LLM_ENGINE)
            if (acquired.isFailure) {
                val msg = acquired.exceptionOrNull()?.message ?: "Resource arbiter busy"
                HyperLog.w("Chat", "Arbiter blocked LLM: $msg")
                return AssistantTurnResult(msg, executedTool = "Arbiter Guard")
            }

            val loadRes = if (!llmEngine.isLoaded()) llmEngine.load(bestLlm.localPath) else Result.success(Unit)
            if (loadRes.isFailure) {
                val err = loadRes.exceptionOrNull()?.message ?: "Unknown load error"
                HyperLog.e("Chat", "LLM load failed: $err")
                return AssistantTurnResult("Model load error: $err", executedTool = "LLM Error")
            }

            val llmPrompt = if (isHebrew) {
                "Answer concisely and naturally (2-3 sentences). If asked in Hebrew, reply briefly in Hebrew or clear English.\nUser: $userMessage"
            } else {
                "Answer concisely (2-3 sentences).\nUser: $userMessage"
            }

            val genRes = llmEngine.generateOnce(llmPrompt)
            val dt = System.currentTimeMillis() - t0
            return genRes.fold(
                onSuccess = { text ->
                    val cleaned = text.trim().ifBlank { "(Empty model output)" }
                    HyperLog.i("Chat", "LLM replied in ${dt}ms via ${llmEngine.backendName}")
                    AssistantTurnResult(
                        replyText = cleaned,
                        executedTool = "${llmEngine.backendName} • ${dt}ms"
                    )
                },
                onFailure = { err ->
                    HyperLog.e("Chat", "LLM generation failed", err)
                    AssistantTurnResult("Generation error: ${err.message}", executedTool = "LLM Error")
                }
            )
        }

        // 3. No .litertlm installed yet: friendly bilingual fallback
        return executeToolCall(directTool, isHebrew, originalInput = userMessage)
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
                            "סרקתי ${r.totalScanned} תמונות (${r.backendUsed}). נמצאו ${r.flagged.size} מועמדות למחיקה (${r.burstDuplicatesCount} כפילויות רצף), חיסכון של ${"%.1f".format(mb)} MB."
                        } else {
                            "Scanned ${r.totalScanned} photos (${r.backendUsed}). Flagged ${r.flagged.size} items (${r.burstDuplicatesCount} burst duplicates), ~${"%.1f".format(mb)} MB reclaimable."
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
                    "חיפוש עבור \"$q\" החזיר ${res.results.size} תוצאות תוך ${res.latencyMs}ms (${res.modeLabel})."
                } else {
                    "Search for \"$q\" returned ${res.results.size} matches in ${res.latencyMs}ms (${res.modeLabel})."
                }
                AssistantTurnResult(msg, executedTool = "search_gallery($q)", navigationTarget = "search")
            }

            "run_diagnostics" -> {
                val snap = diagnosticsEngine.collectSnapshot()
                val advice = diagnosticsEngine.analyzeDeterministic(snap)
                HyperLog.i("Diagnostics", "Snapshot: ${snap.batteryPercent}% ${snap.batteryTempC}C, RAM=${snap.ramAvailableMb}MB")
                val msg = if (isHebrew) {
                    "מצב מערכת (${advice.severity}): סוללה ${snap.batteryPercent}% (${snap.batteryTempC}°C), זיכרון פנוי ${snap.ramAvailableMb}MB, אחסון פנוי ${"%.1f".format(snap.storageFreeGb)}GB. ${advice.summary}"
                } else {
                    "Diagnostics (${advice.severity}): Battery ${snap.batteryPercent}% (${snap.batteryTempC}°C), RAM ${snap.ramAvailableMb}MB free, Storage ${"%.1f".format(snap.storageFreeGb)}GB free. ${advice.summary}"
                }
                AssistantTurnResult(msg, executedTool = "run_diagnostics()", navigationTarget = "diagnostics")
            }

            "model_status" -> {
                val statuses = modelRepository.refreshStatuses()
                val installed = statuses.count { it.installed }
                val msg = if (isHebrew) {
                    "מותקנים $installed מתוך ${statuses.size} מודלים. לחץ על אייקון האחסון למעלה להורדה (למשל Gemma 3 270M ל-NPU 890)."
                } else {
                    "$installed of ${statuses.size} manifest models installed. Tap the Models icon in the top bar to download Gemma 3 270M (MT6991 NPU)."
                }
                AssistantTurnResult(msg, executedTool = "model_status()")
            }

            else -> {
                val lower = originalInput.lowercase().trim()
                val isGreeting = lower in listOf("היי", "הי", "שלום", "אהלן", "מה נשמע", "hi", "hello", "hey") ||
                    lower.startsWith("היי ") || lower.startsWith("שלום ") || lower.startsWith("hi ")
                val msg = if (isGreeting) {
                    if (isHebrew) {
                        "היי! 👋 אני העוזר המקומי של HyperNPU. כרגע לא מותקן מודל שפה במכשיר — לחץ על אייקון האחסון למעלה כדי להוריד את Gemma 3 270M (NPU 890), או נסה פקודה מהירה כמו 'בדוק סוללה'."
                    } else {
                        "Hey! 👋 I'm HyperNPU's offline assistant. No LLM weights are downloaded yet — tap the Storage icon at the top to download Gemma 3 270M (MT6991 NPU 890), or try 'Run diagnostics'."
                    }
                } else if (isHebrew) {
                    "כדי לענות על שאלות חופשיות על ה-NPU, הורד תחילה מודל שפה (Gemma 3 270M MT6991) מאייקון האחסון למעלה. בינתיים אפשר לבקש: 'בדוק סוללה', 'מצב מודלים', או 'נקה 20% מהתמונות'."
                } else {
                    "No LLM weights installed yet. Tap the Storage icon at the top to download Gemma 3 270M (MT6991 NPU), or try: 'Run diagnostics' or 'Model status'."
                }
                AssistantTurnResult(msg, executedTool = "Offline Router (No LLM)")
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
                    lower.contains("נקה") || lower.contains("סינון") || lower.contains("מחיק") || lower.contains("סרוק") -> {
                    val pct = Regex("(\\d{1,2})\\s*%").find(lower)?.groupValues?.get(1)?.toIntOrNull() ?: 20
                    ToolCallPayload(tool = "curate_gallery", percent = pct)
                }
                lower.contains("search") || lower.contains("find") || lower.contains("photo") ||
                    lower.contains("חפש") || lower.contains("תמונ") || lower.contains("מצא") -> {
                    val cleaned = input.replace(Regex("(search|find|photos|pictures|חפש|מצא|תמונות|של)"), "").trim()
                    ToolCallPayload(tool = "search_gallery", query = cleaned.ifBlank { "screenshot" })
                }
                lower.contains("diag") || lower.contains("battery") || lower.contains("thermal") || lower.contains("ram") ||
                    lower.contains("סוללה") || lower.contains("חום") || lower.contains("טמפ") || lower.contains("אבחון") -> {
                    ToolCallPayload(tool = "run_diagnostics")
                }
                lower.contains("model") || lower.contains("מודל") -> {
                    ToolCallPayload(tool = "model_status")
                }
                else -> ToolCallPayload(tool = "chat", reply = "")
            }
        }
    }
}
