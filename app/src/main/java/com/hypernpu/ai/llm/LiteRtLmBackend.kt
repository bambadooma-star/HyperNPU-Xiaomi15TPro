package com.hypernpu.ai.llm

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ThinkingConfig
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
 * - Fresh Conversation per turn (avoids MT6991 NPU SetCurrentStep multi-turn rollback error)
 * - Real-time token streaming via MessageCallback + ThinkingConfig + budget-aware maxOutputToken
 * - Separate thought channel extraction (`message.channels["thought"]`)
 * - Native cancelProcess() stop support & strict NPU-Only mode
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
                runCatching { activeConversation?.close() }
                activeConversation = null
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
        val res = generateStreaming(prompt) { _, _ -> }
        emit(res.getOrThrow().answer)
    }.flowOn(Dispatchers.IO)

    override suspend fun generateStreaming(
        prompt: String,
        enableThinking: Boolean,
        thinkingBudget: Int,
        maxOutputTokens: Int?,
        onPartial: (answer: String, thought: String) -> Unit
    ): Result<GenerationOutput> = withContext(Dispatchers.IO) {
        val currentEngine = engine ?: return@withContext Result.failure(IllegalStateException("LLM engine not loaded"))
        val t0 = System.currentTimeMillis()
        cancelled = false
        val deferred = CompletableDeferred<Pair<String, String>>()
        val answerSb = StringBuilder()
        val thoughtSb = StringBuilder()
        var conv: Conversation? = null

        try {
            conv = currentEngine.createConversation()
            activeConversation = conv

            // Add thinkingBudget on top of maxOutputTokens so thought tokens never starve the answer!
            val effectiveMaxOut = maxOutputTokens?.let { it + if (enableThinking) thinkingBudget else 0 }
            HyperLog.i("LLM", "Streaming on $activeBackend (thinking=$enableThinking, budget=$thinkingBudget, maxOut=$effectiveMaxOut)")

            val thinkingCfg = ThinkingConfig(
                enableThinking = enableThinking,
                thinkingTokenBudget = thinkingBudget
            )

            conv.sendMessageAsync(
                text = prompt,
                callback = object : MessageCallback {
                    override fun onMessage(message: Message) {
                        if (cancelled) return
                        val thoughtChunk = message.channels["thought"].orEmpty()
                        if (thoughtChunk.isNotEmpty()) {
                            thoughtSb.append(thoughtChunk)
                        }
                        val answerChunk = message.toString()
                        if (answerChunk.isNotEmpty()) {
                            answerSb.append(answerChunk)
                        }
                        if (thoughtChunk.isNotEmpty() || answerChunk.isNotEmpty()) {
                            onPartial(answerSb.toString(), thoughtSb.toString())
                        }
                    }

                    override fun onDone() {
                        deferred.complete(answerSb.toString() to thoughtSb.toString())
                    }

                    override fun onError(throwable: Throwable) {
                        if (cancelled) {
                            val partial = answerSb.toString().trimEnd()
                            val stopped = if (partial.isEmpty()) "[Stopped]" else "$partial\n\n[Stopped]"
                            deferred.complete(stopped to thoughtSb.toString())
                        } else {
                            deferred.completeExceptionally(throwable)
                        }
                    }
                },
                maxOutputToken = effectiveMaxOut,
                thinkingConfig = thinkingCfg
            )

            val (finalAnswer, finalThought) = deferred.await()
            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(50L)
            val approxTokens = ((finalAnswer.length + finalThought.length) / 4.0).coerceAtLeast(1.0)
            val tokPerSec = approxTokens / (dt / 1000.0)
            HyperLog.i(
                "LLM",
                "Generated ${finalAnswer.length} ans + ${finalThought.length} thought chars in ${dt}ms (~${"%.1f".format(tokPerSec)} tok/s)"
            )
            Result.success(GenerationOutput(finalAnswer, finalThought, dt, tokPerSec))
        } catch (t: Throwable) {
            if (cancelled) {
                val dt = (System.currentTimeMillis() - t0).coerceAtLeast(50L)
                val partial = answerSb.toString().trimEnd()
                val stopped = if (partial.isEmpty()) "[Stopped]" else "$partial\n\n[Stopped]"
                Result.success(GenerationOutput(stopped, thoughtSb.toString(), dt, 0.0))
            } else {
                HyperLog.e("LLM", "Streaming generation failed on $activeBackend", t)
                Result.failure(t)
            }
        } finally {
            activeConversation = null
            runCatching { conv?.close() }
        }
    }

    override suspend fun generateOnce(prompt: String): Result<String> =
        generateStreaming(prompt) { _, _ -> }.map { it.answer }

    override fun resetSession() {
        runCatching { activeConversation?.close() }
        activeConversation = null
    }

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
            resetSession()
            runCatching { engine?.close() }
            engine = null
            loadedModelPath = null
            activeBackend = "LiteRT-LM (Unloaded)"
            HyperLog.i("LLM", "Engine unloaded")
        }
    }
}
