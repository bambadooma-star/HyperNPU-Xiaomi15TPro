package com.hypernpu.ai.vision

import android.graphics.Bitmap
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.core.models.ModelRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Vision inference engine targeting MediaTek NPU 890 via LiteRT CompiledModel API
 * (with automatic GPU -> CPU fallback, plus zero-model heuristic fallback).
 */
class NpuVisionEngine(private val modelRepository: ModelRepository) {

    private val mutex = Mutex()
    private var environment: Environment? = null
    private var imageEmbedModel: CompiledModel? = null
    private var aestheticModel: CompiledModel? = null
    private var activeBackendLabel: String = "Heuristic (No .tflite loaded)"

    fun getActiveBackendLabel(): String = activeBackendLabel

    suspend fun ensureLoaded(): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val env = environment ?: Environment.create().also { environment = it }
            val options = CompiledModel.Options(Accelerator.NPU, Accelerator.GPU, Accelerator.CPU)

            if (imageEmbedModel == null) {
                val clipFile = modelRepository.getInstalledModelFile(ModelRole.VISION_EMBEDDER)
                if (clipFile != null && clipFile.exists()) {
                    runCatching {
                        imageEmbedModel = CompiledModel.create(clipFile.absolutePath, options, env)
                        activeBackendLabel = "LiteRT NPU 890 (MobileCLIP)"
                    }.onFailure {
                        activeBackendLabel = "LiteRT Fallback (Check .tflite)"
                    }
                }
            }

            if (aestheticModel == null) {
                val nimaFile = modelRepository.getInstalledModelFile(ModelRole.AESTHETIC_SCORER)
                if (nimaFile != null && nimaFile.exists()) {
                    runCatching {
                        aestheticModel = CompiledModel.create(nimaFile.absolutePath, options, env)
                    }
                }
            }

            activeBackendLabel
        }
    }

    suspend fun embedImage(bitmap: Bitmap): Pair<FloatArray, String> = withContext(Dispatchers.Default) {
        val model = imageEmbedModel
        if (model != null) {
            val npuResult = runCatching {
                runImageModel(model, bitmap, 256, 512)
            }.getOrNull()
            if (npuResult != null) {
                return@withContext l2Normalize(npuResult) to activeBackendLabel
            }
        }
        computeSpatialHistogramEmbedding(bitmap, 512) to activeBackendLabel
    }

    suspend fun scoreAesthetic(
        bitmap: Bitmap,
        metrics: TechnicalQualityMetrics
    ): Pair<Float, String> = withContext(Dispatchers.Default) {
        val model = aestheticModel
        if (model != null) {
            val nimaScore = runCatching {
                val probs = runImageModel(model, bitmap, 224, 10)
                // NIMA outputs 1..10 score distribution
                var weighted = 0f
                var sum = 0f
                for (i in probs.indices) {
                    val p = max(0f, probs[i])
                    weighted += (i + 1) * p
                    sum += p
                }
                if (sum > 0f) ((weighted / sum) * 10f).coerceIn(0f, 100f) else 50f
            }.getOrNull()
            if (nimaScore != null) {
                return@withContext nimaScore to "LiteRT NPU 890 (NIMA)"
            }
        }

        // Calibrated heuristic fallback combining sharpness, exposure & artifact penalties
        val artifactPenalty = metrics.artifactFlags.size * 12f
        val score = (metrics.blurScore * 0.55f + metrics.exposureScore * 0.45f - artifactPenalty)
            .coerceIn(0f, 100f)
        score to activeBackendLabel
    }

    suspend fun unload() = mutex.withLock {
        runCatching { imageEmbedModel?.close() }
        runCatching { aestheticModel?.close() }
        imageEmbedModel = null
        aestheticModel = null
        activeBackendLabel = "Unloaded (RAM Freed)"
    }

    private fun runImageModel(
        model: CompiledModel,
        bitmap: Bitmap,
        inputSize: Int,
        expectedOutputDim: Int
    ): FloatArray {
        val resized = if (bitmap.width != inputSize || bitmap.height != inputSize) {
            Bitmap.createScaledBitmap(bitmap, inputSize, inputSize, true)
        } else {
            bitmap
        }

        val pixels = IntArray(inputSize * inputSize)
        resized.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        val inputFloats = FloatArray(inputSize * inputSize * 3)
        var idx = 0
        for (p in pixels) {
            inputFloats[idx++] = ((p shr 16) and 0xFF) / 255f
            inputFloats[idx++] = ((p shr 8) and 0xFF) / 255f
            inputFloats[idx++] = (p and 0xFF) / 255f
        }
        if (resized !== bitmap) resized.recycle()

        val inputs = model.createInputBuffers()
        val outputs = model.createOutputBuffers()
        try {
            inputs[0].writeFloat(inputFloats)
            model.run(inputs, outputs)
            val raw = outputs[0].readFloat()
            return if (raw.size >= expectedOutputDim) raw.copyOf(expectedOutputDim) else raw
        } finally {
            inputs.forEach { it.close() }
            outputs.forEach { it.close() }
        }
    }

    companion object {
        /**
         * Deterministic 512-dim spatial color + edge gradient embedding (L2-normalized).
         * Enables burst duplicate clustering and basic visual similarity even before .tflite models are installed.
         */
        fun computeSpatialHistogramEmbedding(bitmap: Bitmap, dim: Int = 512): FloatArray {
            val size = 32
            val small = if (bitmap.width != size || bitmap.height != size) {
                Bitmap.createScaledBitmap(bitmap, size, size, true)
            } else {
                bitmap
            }
            val pixels = IntArray(size * size)
            small.getPixels(pixels, 0, size, 0, 0, size, size)
            if (small !== bitmap) small.recycle()

            val vec = FloatArray(dim)
            // 4x4 spatial grid -> 16 cells * 32 dims/cell = 512 dims
            for (y in 0 until size) {
                val cellY = (y * 4) / size
                for (x in 0 until size) {
                    val cellX = (x * 4) / size
                    val cellIdx = cellY * 4 + cellX
                    val base = cellIdx * 32
                    val p = pixels[y * size + x]
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF

                    val rBin = r shr 5 // 0..7
                    val gBin = g shr 5 // 0..7
                    val bBin = b shr 5 // 0..7
                    vec[base + rBin] += 1f
                    vec[base + 8 + gBin] += 1f
                    vec[base + 16 + bBin] += 1f

                    if (x + 1 < size && y + 1 < size) {
                        val pRight = pixels[y * size + x + 1]
                        val pDown = pixels[(y + 1) * size + x]
                        val dx = abs(((pRight shr 8) and 0xFF) - g)
                        val dy = abs(((pDown shr 8) and 0xFF) - g)
                        val edgeBin = ((dx + dy) shr 5).coerceIn(0, 7)
                        vec[base + 24 + edgeBin] += 1f
                    }
                }
            }
            return l2Normalize(vec)
        }

        fun l2Normalize(vec: FloatArray): FloatArray {
            var normSq = 0.0
            for (v in vec) normSq += v * v
            val norm = sqrt(normSq).toFloat()
            if (norm <= 1e-6f) return vec
            return FloatArray(vec.size) { i -> vec[i] / norm }
        }
    }
}
