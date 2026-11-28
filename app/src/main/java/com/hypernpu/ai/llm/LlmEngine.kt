package com.hypernpu.ai.llm

import kotlinx.coroutines.flow.Flow

interface LlmEngine {
    val backendName: String
    var npuOnlyMode: Boolean
    fun isLoaded(): Boolean
    suspend fun load(modelPath: String): Result<Unit>
    fun generateStream(prompt: String): Flow<String>
    suspend fun generateStreaming(prompt: String, onToken: (String) -> Unit): Result<String>
    suspend fun generateOnce(prompt: String): Result<String>
    fun cancelGeneration()
    suspend fun unload()
}
