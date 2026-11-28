package com.hypernpu.ai.llm

/**
 * Optional JNI bridge for llama.cpp compiled with Vulkan GPU backend (-DGGML_VULKAN=ON).
 * Enabled when building with -PenableLlamaCpp=true and NDK/CMake installed.
 */
object LlamaCppBridge {

    val isNativeAvailable: Boolean by lazy {
        runCatching {
            System.loadLibrary("hypernpu_llama")
            true
        }.getOrDefault(false)
    }

    external fun nativeLoadModel(modelPath: String, nGpuLayers: Int, nCtx: Int): Long
    external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int): String
    external fun nativeFreeModel(handle: Long)
}
