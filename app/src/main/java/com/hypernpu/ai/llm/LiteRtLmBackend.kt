package com.hypernpu.ai.llm

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * LiteRT-LM backend targeting Immortalis-G925 GPU (with CPU fallback) for .litertlm models.
 */
class LiteRtLmBackend(private val context: Context) : LlmEngine {

    private val mutex = Mutex()
    private var engine: Engine? = null
    private var activeBackend: String = "LiteRT-LM (Unloaded)"

    override val backendName: String
        get() = activeBackend

    override fun isLoaded(): Boolean = engine != null

    override suspend fun load(modelPath: String): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                engine?.close()
                engine = null

                val gpuAttempt = runCatching {
                    val cfg = EngineConfig(
                        modelPath = modelPath,
                        backend = Backend.GPU(),
                        cacheDir = context.cacheDir.path
                    )
                    Engine(cfg).also {
                        it.initialize()
                        activeBackend = "LiteRT-LM (GPU)"
                    }
                }

                engine = gpuAttempt.getOrElse {
                    val cpuCfg = EngineConfig(
                        modelPath = modelPath,
                        backend = Backend.CPU(),
                        cacheDir = context.cacheDir.path
                    )
                    Engine(cpuCfg).also {
                        it.initialize()
                        activeBackend = "LiteRT-LM (CPU Fallback)"
                    }
                }
                Unit
            }
        }
    }

    override fun generateStream(prompt: String): Flow<String> = flow {
        val currentEngine = engine ?: error("LLM engine not loaded")
        currentEngine.createConversation().use { conversation ->
            conversation.sendMessageAsync(prompt).collect { chunk ->
                emit(chunk.toString())
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun generateOnce(prompt: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val sb = StringBuilder()
            generateStream(prompt).collect { sb.append(it) }
            sb.toString()
        }
    }

    override suspend fun unload() = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching { engine?.close() }
            engine = null
            activeBackend = "LiteRT-LM (Unloaded)"
        }
    }
}
