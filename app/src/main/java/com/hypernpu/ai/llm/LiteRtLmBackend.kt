package com.hypernpu.ai.llm

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.hypernpu.ai.core.logging.HyperLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * LiteRT-LM backend supporting:
 * - Real-time token streaming via MessageCallback (no SendChannel ABI issues)
 * - Native cancelProcess() stop support
 * - Strict NPU-Only mode (no GPU/CPU fallback) or NPU -> GPU -> CPU routing
 */
class LiteRtLmBackend(private val context: Context) : LlmEngine {

    private val mutex = Mutex()
    private var engine: Engine? = null
    private var loadedModelPath: String? = null
    private var loadedWithNpuOnly: Boolean = false
    private var activeBackend: String = "LiteRT-LM (Unloaded)"

    @Volatile
    private var activeConversation: Conversation? = null

    @Volatile
    private var cancelled: Boolean = false

    override var npuOnlyMode: Boolean = true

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
                            "NPU-Only mode is ON: this .litertlm lacks a precompiled MT6991 NPU graph (GPU/CPU fallback blocked).",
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
        val res = generateStreaming(prompt) {}
        emit(res.getOrThrow())
    }.flowOn(Dispatchers.IO)

    override suspend fun generateStreaming(
        prompt: String,
        onToken: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val currentEngine = engine ?: return@withContext Result.failure(IllegalStateException("LLM engine not loaded"))
        val t0 = System.currentTimeMillis()
        cancelled = false
        val deferred = CompletableDeferred<String>()
        val sb = StringBuilder()
        var conv: Conversation? = null

        try {
            HyperLog.i("LLM", "Starting streaming generation on $activeBackend...")
            conv = currentEngine.createConversation()
            activeConversation = conv

            conv.sendMessageAsync(prompt, object : MessageCallback {
                override fun onMessage(message: Message) {
                    if (cancelled) return
                    val chunk = message.toString()
                    if (chunk.isNotEmpty()) {
                        sb.append(chunk)
                        onToken(sb.toString())
                    }
                }

                override fun onDone() {
                    deferred.complete(sb.toString())
                }

                override fun onError(throwable: Throwable) {
                    if (cancelled) {
                        val partial = sb.toString().trimEnd()
                        val stopped = if (partial.isEmpty()) "[Stopped]" else "$partial\n\n[Stopped]"
                        deferred.complete(stopped)
                    } else {
                        deferred.completeExceptionally(throwable)
                    }
                }
            })

            val finalReply = deferred.await()
            val dt = System.currentTimeMillis() - t0
            HyperLog.i("LLM", "Generated ${finalReply.length} chars on $activeBackend in ${dt}ms (cancelled=$cancelled)")
            Result.success(finalReply)
        } catch (t: Throwable) {
            if (cancelled) {
                val partial = sb.toString().trimEnd()
                val stopped = if (partial.isEmpty()) "[Stopped]" else "$partial\n\n[Stopped]"
                Result.success(stopped)
            } else {
                HyperLog.e("LLM", "Streaming generation failed on $activeBackend", t)
                Result.failure(t)
            }
        } finally {
            activeConversation = null
            runCatching { conv?.close() }
        }
    }

    override suspend fun generateOnce(prompt: String): Result<String> = generateStreaming(prompt) {}

    override fun cancelGeneration() {
        cancelled = true
        val conv = activeConversation
        if (conv != null) {
            HyperLog.i("LLM", "Cancelling active NPU/GPU generation...")
            runCatching { conv.cancelProcess() }
        }
    }

    override suspend fun unload() = mutex.withLock {
        withContext(Dispatchers.IO) {
            cancelGeneration()
            runCatching { engine?.close() }
            engine = null
            loadedModelPath = null
            activeBackend = "LiteRT-LM (Unloaded)"
            HyperLog.i("LLM", "Engine unloaded")
        }
    }
}
