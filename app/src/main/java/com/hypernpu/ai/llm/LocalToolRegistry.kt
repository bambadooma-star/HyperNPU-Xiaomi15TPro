package com.hypernpu.ai.llm

import com.hypernpu.ai.core.arbiter.ResourceArbiter
import com.hypernpu.ai.core.arbiter.WorkloadKind
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.core.models.ModelRole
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
    val navigationTarget: String? = null // "curate", "search", "diagnostics", or null
)

/**
 * Module D: Conversational Orchestrator & Quantized Multilingual Guardrail.
 * - Enforces English-only internal reasoning + strict JSON tool schema when an LLM is loaded.
 * - Constrains Hebrew user-facing output to concise deterministic templates so 2B-4B INT4 models
 *   never suffer morphological degradation.
 * - Provides instant bilingual heuristic routing when no LLM binary is sideloaded yet.
 */
class LocalToolRegistry(
    private val arbiter: ResourceArbiter,
    private val modelRepository: ModelRepository,
    private val llmEngine: LlmEngine,
    private val curationEngine: SmartCurationEngine,
    private val visualRagEngine: VisualRagEngine,
    private val diagnosticsEngine: DiagnosticsEngine
) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun handleUserPrompt(userMessage: String): AssistantTurnResult {
        val isHebrew = userMessage.any { it in '\u0590'..'\u05FF' }

        // Check if a .litertlm model is installed and try LLM-driven JSON tool calling
        val llmFile = modelRepository.getInstalledModelFile(ModelRole.LLM_LITERTLM)
        if (llmFile != null && llmFile.exists()) {
            val acquired = arbiter.acquireWorkload(WorkloadKind.LLM_ENGINE)
            if (acquired.isSuccess) {
                if (!llmEngine.isLoaded()) {
                    llmEngine.load(llmFile.absolutePath)
                }
                if (llmEngine.isLoaded()) {
                    val prompt = buildSystemPrompt(userMessage)
                    val raw = llmEngine.generateOnce(prompt).getOrNull()
                    val parsed = raw?.let { extractToolCallJson(it) }
                    if (parsed != null) {
                        return executeToolCall(parsed, isHebrew)
                    }
                }
            }
        }

        // Fast deterministic bilingual router fallback (works out-of-the-box with zero LLM)
        val routed = routeDeterministically(userMessage)
        return executeToolCall(routed, isHebrew)
    }

    private suspend fun executeToolCall(call: ToolCallPayload, isHebrew: Boolean): AssistantTurnResult {
        return when (call.tool.lowercase()) {
            "curate_gallery" -> {
                val pct = call.percent.coerceIn(5, 50)
                val res = curationEngine.scanGallery(bottomPercent = pct, maxPhotosToScan = 250)
                res.fold(
                    onSuccess = { r ->
                        val mb = r.reclaimableBytes / (1024.0 * 1024.0)
                        val msg = if (isHebrew) {
                            "סרקתי ${r.totalScanned} תמונות (${r.backendUsed}). נמצאו ${r.flagged.size} מועמדות למחיקה (${r.burstDuplicatesCount} כפילויות רצף), חיסכון של ${"%.1f".format(mb)} MB. עברתי ללשונית הסינון לאישור סופי."
                        } else {
                            "Scanned ${r.totalScanned} photos (${r.backendUsed}). Flagged ${r.flagged.size} items (${r.burstDuplicatesCount} burst duplicates), ~${"%.1f".format(mb)} MB reclaimable. Open Curate tab to review & move to Trash."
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
                    "מותקנים $installed מתוך ${statuses.size} מודלים. לחץ על אייקון המודלים למעלה לטעינה."
                } else {
                    "$installed of ${statuses.size} manifest models installed. Tap the Models icon in the top bar to sideload or download."
                }
                AssistantTurnResult(msg, executedTool = "model_status()")
            }

            else -> {
                val msg = if (call.reply.isNotBlank()) {
                    call.reply
                } else if (isHebrew) {
                    "אני עוזר ה-AI המקומי של HyperNPU. אפשר לבקש ממני: 'נקה 20% מהתמונות', 'חפש צילומי מסך', או 'בדוק סוללה וטמפרטורה'."
                } else {
                    "I am HyperNPU's offline assistant. Try: 'Curate bottom 20% photos', 'Search screenshots', or 'Run battery diagnostics'."
                }
                AssistantTurnResult(msg, executedTool = null)
            }
        }
    }

    companion object {
        internal fun buildSystemPrompt(userMessage: String): String = """
            You are HyperNPU's on-device router. Think in English ONLY and output ONLY a single valid JSON object matching one of these tools:
            {"tool":"curate_gallery","percent":20}
            {"tool":"search_gallery","query":"keywords"}
            {"tool":"run_diagnostics"}
            {"tool":"model_status"}
            {"tool":"chat","reply":"concise English answer under 40 words"}
            User request: $userMessage
        """.trimIndent()

        internal fun extractToolCallJson(raw: String): ToolCallPayload? {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start == -1 || end <= start) return null
            val slice = raw.substring(start, end + 1)
            return runCatching {
                Json { ignoreUnknownKeys = true; isLenient = true }
                    .decodeFromString(ToolCallPayload.serializer(), slice)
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
