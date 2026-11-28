package com.hypernpu.ai.llm

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.hypernpu.ai.core.logging.HyperLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * LiteRT-LM backend targeting MediaTek NPU 890 (MT6991) FIRST,
 * with automatic fallback to Immortalis-G925 GPU -> CPU.
 */
class LiteRtLmBackend(private val context: Context) : LlmEngine {

    private val mutex = Mutex()
    private var engine: Engine? = null
    private var loadedModelPath: String? = null
    private var activeBackend: String = "LiteRT-LM (Unloaded)"

    override val backendName: String
        get() = activeBackend

    override fun isLoaded(): Boolean = engine != null

    override suspend fun load(modelPath: String): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (engine != null && loadedModelPath == modelPath) {
                return@withContext Result.success(Unit)
            }
            runCatching {
                engine?.close()
                engine = null
                loadedModelPath = null

                val t0 = System.currentTimeMillis()
                val nativeLibDir = context.applicationInfo.nativeLibraryDir
                HyperLog.i("LLM", "Loading $modelPath (nativeLibDir=$nativeLibDir)")

                // 1. Try MediaTek NPU 890 first
                val npuAttempt = runCatching {
                    val npuCfg = EngineConfig(
                        modelPath = modelPath,
                        backend = Backend.NPU(nativeLibraryDir = nativeLibDir),
                        cacheDir = context.cacheDir.path
                    )
                    Engine(npuCfg).also {
                        it.initialize()
                        activeBackend = "LiteRT-LM (NPU 890)"
                    }
                }.onFailure { err ->
                    HyperLog.w("LLM", "NPU backend init failed, falling back to GPU", err)
                }

                // 2. Fallback to Immortalis-G925 GPU
                val gpuOrNpu = npuAttempt.getOrElse {
                    runCatching {
                        val gpuCfg = EngineConfig(
                            modelPath = modelPath,
                            backend = Backend.GPU(),
                            cacheDir = context.cacheDir.path
                        )
                        Engine(gpuCfg).also {
                            it.initialize()
                            activeBackend = "LiteRT-LM (GPU)"
                        }
                    }.onFailure { err ->
                        HyperLog.w("LLM", "GPU backend init failed, falling back to CPU", err)
                    }.getOrElse {
                        // 3. Final fallback to CPU
                        val cpuCfg = EngineConfig(
                            modelPath = modelPath,
                            backend = Backend.CPU(),
                            cacheDir = context.cacheDir.path
                        )
                        Engine(cpuCfg).also {
                            it.initialize()
                            activeBackend = "LiteRT-LM (CPU)"
                        }
                    }
                }

                engine = gpuOrNpu
                loadedModelPath = modelPath
                val dt = System.currentTimeMillis() - t0
                HyperLog.i("LLM", "Model ready on $activeBackend in ${dt}ms")
                Unit
            }.onFailure { err ->
                HyperLog.e("LLM", "Failed to load LLM from $modelPath", err)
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
        val t0 = System.currentTimeMillis()
        runCatching {
            val sb = StringBuilder()
            generateStream(prompt).collect { sb.append(it) }
            val dt = System.currentTimeMillis() - t0
            HyperLog.i("LLM", "Generated ${sb.length} chars on $activeBackend in ${dt}ms")
            sb.toString()
        }.onFailure { err ->
            HyperLog.e("LLM", "Generation failed on $activeBackend", err)
        }
    }

    override suspend fun unload() = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching { engine?.close() }
            engine = null
            loadedModelPath = null
            activeBackend = "LiteRT-LM (Unloaded)"
            HyperLog.i("LLM", "Engine unloaded")
        }
    }
}
