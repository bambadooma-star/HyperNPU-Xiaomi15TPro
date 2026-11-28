package com.hypernpu.ai.core.models

import kotlinx.serialization.Serializable

@Serializable
enum class ModelRole {
    VISION_EMBEDDER,
    TEXT_EMBEDDER,
    AESTHETIC_SCORER,
    LLM_LITERTLM,
    LLM_GGUF
}

@Serializable
enum class AcceleratorTarget {
    NPU,
    GPU,
    CPU
}

@Serializable
data class ModelEntry(
    val id: String,
    val name: String,
    val role: ModelRole,
    val format: String,
    val accelerator: AcceleratorTarget = AcceleratorTarget.NPU,
    val filename: String,
    val sizeMb: Double = 0.0,
    val embeddingDim: Int = 512,
    val inputSize: Int = 256,
    val downloadUrl: String = "",
    val sha256: String = "",
    val description: String = ""
)

@Serializable
data class ManifestConfig(
    val manifestVersion: Int = 1,
    val targetDevice: String = "Xiaomi 15T Pro",
    val models: List<ModelEntry> = emptyList()
)

data class ModelInstallStatus(
    val entry: ModelEntry,
    val installed: Boolean,
    val localPath: String,
    val actualSizeMb: Double
)
