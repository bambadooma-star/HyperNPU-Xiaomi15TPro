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
 * LiteRT-LM backend supporting strict NPU-Only mode (no GPU/CPU fallback)
 * as well as automatic NPU -> GPU -> CPU routing.
 */
class LiteRtLmBackend(private val context: Context) : LlmEngine {

    private val mutex = Mutex()
    private var engine: Engine? = null
    private var loadedModelPath: String? = null
    private var loadedWithNpuOnly: Boolean = false
    private var activeBackend: String = "LiteRT-LM (Unloaded)"

    override var npuOnlyMode: Boolean = false

    override val backendName: String
        get() = activeBackend

    override fun isLoaded(): Boolean = engine != null && loadedWithNpuOnly == npuOnlyMode

    override suspend fun load(modelPath: String): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (engine != null && loadedModelPath == modelPath && loadedWithNpuOnly == npuOnlyMode) {
                return@withContext Result.success(Unit)
            }
            runCatching {
                engine?.close()
                engine = null
                loadedModelPath = null

                val t0 = System.currentTimeMillis()
                val nativeLibDir = context.applicationInfo.nativeLibraryDir
                val isGpuOnly = modelPath.contains("-gpu.", ignoreCase = true)
                HyperLog.i("LLM", "Loading $modelPath (npuOnly=$npuOnlyMode, isGpuOnly=$isGpuOnly)")

                val createdEngine: Engine = if (npuOnlyMode) {
                    runCatching {
                        val npuCfg = EngineConfig(
                            modelPath = modelPath,
                            backend = Backend.NPU(nativeLibraryDir = nativeLibDir),
                            cacheDir = context.cacheDir.path
                        )
                        Engine(npuCfg).also {
                            it.initialize()
                            activeBackend = "LiteRT-LM (NPU 890 ONLY)"
                        }
                    }.getOrElse { err ->
                        activeBackend = "NPU-Only Blocked (No MT6991 NPU graph)"
                        HyperLog.e("LLM", "NPU-Only mode rejected GPU/CPU fallback", err)
                        throw IllegalStateException(
                            "NPU-Only mode is ON: this .litertlm lacks a precompiled MT6991 NPU graph (GPU/CPU fallback blocked). Turn NPU-Only OFF to run on Immortalis-G925 GPU.",
                            err
                        )
                    }
                } else if (!isGpuOnly) {
                    runCatching {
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
                        HyperLog.w("LLM", "NPU init failed, falling back to GPU", err)
                    }.getOrElse {
                        initGpuOrCpu(modelPath)
                    }
                } else {
                    initGpuOrCpu(modelPath)
                }

                engine = createdEngine
                loadedModelPath = modelPath
                loadedWithNpuOnly = npuOnlyMode
                val dt = System.currentTimeMillis() - t0
                HyperLog.i("LLM", "Model ready on $activeBackend in ${dt}ms")
                Unit
            }.onFailure { err ->
                HyperLog.e("LLM", "Failed to load LLM from $modelPath", err)
            }
        }
    }

    private fun initGpuOrCpu(modelPath: String): Engine {
        return runCatching {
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
            HyperLog.w("LLM", "GPU init failed, falling back to CPU", err)
        }.getOrElse {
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

    override fun generateStream(prompt: String): Flow<String> = flow {
        val currentEngine = engine ?: error("LLM engine not loaded")
        currentEngine.createConversation().use { conversation ->
            conversation.sendMessageAsync(prompt).collect { chunk ->
                emit(chunk.toString())
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun generateOnce(prompt: String): Result<String> = withContext(Dispatchers.IO) {
        val currentEngine = engine ?: return@withContext Result.failure(IllegalStateException("LLM engine not loaded"))
        val t0 = System.currentTimeMillis()
        runCatching {
            HyperLog.i("LLM", "Starting generation on $activeBackend...")
            val reply = currentEngine.createConversation().use { conversation ->
                conversation.sendMessage(prompt).toString()
            }
            val dt = System.currentTimeMillis() - t0
            HyperLog.i("LLM", "Generated ${reply.length} chars on $activeBackend in ${dt}ms")
            reply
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
