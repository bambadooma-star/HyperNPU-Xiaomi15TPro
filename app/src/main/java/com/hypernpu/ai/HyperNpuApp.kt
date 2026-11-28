package com.hypernpu.ai

import android.app.Application
import com.hypernpu.ai.core.arbiter.ResourceArbiter
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.diagnostics.DiagnosticsEngine
import com.hypernpu.ai.llm.ChatHistoryStore
import com.hypernpu.ai.llm.LiteRtLmBackend
import com.hypernpu.ai.llm.LlmEngine
import com.hypernpu.ai.llm.LocalToolRegistry
import com.hypernpu.ai.rag.VectorStore
import com.hypernpu.ai.rag.VisualRagEngine
import com.hypernpu.ai.vision.NpuVisionEngine
import com.hypernpu.ai.vision.SmartCurationEngine
import com.hypernpu.ai.web.WebSearchEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val arbiter = ResourceArbiter(app)
    val modelRepository = ModelRepository(app)
    val visionEngine = NpuVisionEngine(modelRepository)
    val vectorStore = VectorStore(app)
    val smartCurationEngine = SmartCurationEngine(app, arbiter, visionEngine, vectorStore)
    val visualRagEngine = VisualRagEngine(app, arbiter, visionEngine, modelRepository, vectorStore)
    val diagnosticsEngine = DiagnosticsEngine(app)
    val webSearchEngine = WebSearchEngine()
    val chatHistoryStore = ChatHistoryStore(app)
    val llmEngine: LlmEngine = LiteRtLmBackend(app)
    val toolRegistry = LocalToolRegistry(
        arbiter = arbiter,
        modelRepository = modelRepository,
        llmEngine = llmEngine,
        curationEngine = smartCurationEngine,
        visualRagEngine = visualRagEngine,
        diagnosticsEngine = diagnosticsEngine,
        webSearchEngine = webSearchEngine
    )

    init {
        arbiter.registerEvictionHooks(
            evictVision = { visionEngine.unload() },
            evictLlm = { llmEngine.unload() }
        )
    }
}

class HyperNpuApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        com.hypernpu.ai.core.logging.HyperLog.init(this)
        container = AppContainer(this)
        container.modelRepository.refreshStatuses()
    }
}
