package com.hypernpu.ai.llm

import kotlinx.coroutines.flow.Flow

data class GenerationOutput(
    val answer: String,
    val thought: String,
    val elapsedMs: Long,
    val approxTokPerSec: Double
)

interface LlmEngine {
    val backendName: String
    var npuOnlyMode: Boolean
    fun isLoaded(): Boolean
    suspend fun load(modelPath: String): Result<Unit>
    fun generateStream(prompt: String): Flow<String>
    suspend fun generateStreaming(
        prompt: String,
        enableThinking: Boolean = true,
        thinkingBudget: Int = 256,
        maxOutputTokens: Int? = null,
        onPartial: (answer: String, thought: String) -> Unit
    ): Result<GenerationOutput>
    suspend fun generateOnce(prompt: String): Result<String>
    fun resetSession()
    fun cancelGeneration()
    suspend fun unload()
}
