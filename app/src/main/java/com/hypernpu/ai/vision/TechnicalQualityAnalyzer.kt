package com.hypernpu.ai.vision

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

data class TechnicalQualityMetrics(
    val blurScore: Float,          // 0..100 (higher = sharper)
    val exposureScore: Float,      // 0..100 (higher = better balanced)
    val laplacianVariance: Float,
    val darkFraction: Float,
    val blownFraction: Float,
    val artifactFlags: List<String>
)

/**
 * Fast CPU Stage-1 technical filter:
 * - 3x3 Laplacian variance for motion/focus blur
 * - Luminance histogram for pocket-dark & blown-out frames
 * - Path/filename/resolution heuristics for screenshots & compressed chat media
 */
object TechnicalQualityAnalyzer {

    fun analyze(
        bitmap: Bitmap,
        displayName: String = "",
        relativePath: String = "",
        originalWidth: Int = bitmap.width,
        originalHeight: Int = bitmap.height
    ): TechnicalQualityMetrics {
        val scaled = if (bitmap.width > 256 || bitmap.height > 256) {
            val scale = 256f / max(bitmap.width, bitmap.height)
            Bitmap.createScaledBitmap(
                bitmap,
                max(16, (bitmap.width * scale).toInt()),
                max(16, (bitmap.height * scale).toInt()),
                true
            )
        } else {
            bitmap
        }

        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

        val luma = FloatArray(w * h)
        var darkCount = 0
        var blownCount = 0

        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val y = 0.299f * r + 0.587f * g + 0.114f * b
            luma[i] = y
            if (y < 22f) darkCount++
            if (y > 245f) blownCount++
        }

        val lapVar = computeLaplacianVariance(luma, w, h)
        val blurScore = ((lapVar / 450f) * 100f).coerceIn(0f, 100f)

        val darkFraction = darkCount.toFloat() / pixels.size
        val blownFraction = blownCount.toFloat() / pixels.size
        val exposurePenalty = (max(0f, darkFraction - 0.55f) * 140f) +
            (max(0f, blownFraction - 0.35f) * 140f)
        val exposureScore = (100f - exposurePenalty).coerceIn(0f, 100f)

        val flags = detectArtifactFlags(
            displayName = displayName,
            relativePath = relativePath,
            width = originalWidth,
            height = originalHeight,
            blurScore = blurScore,
            darkFraction = darkFraction,
            blownFraction = blownFraction
        )

        if (scaled !== bitmap) {
            scaled.recycle()
        }

        return TechnicalQualityMetrics(
            blurScore = blurScore,
            exposureScore = exposureScore,
            laplacianVariance = lapVar,
            darkFraction = darkFraction,
            blownFraction = blownFraction,
            artifactFlags = flags
        )
    }

    internal fun computeLaplacianVariance(luma: FloatArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3) return 0f
        var sum = 0.0
        var sumSq = 0.0
        var count = 0

        for (y in 1 until height - 1) {
            val row = y * width
            val prevRow = (y - 1) * width
            val nextRow = (y + 1) * width
            for (x in 1 until width - 1) {
                val lap = (-4f * luma[row + x] +
                    luma[row + x - 1] +
                    luma[row + x + 1] +
                    luma[prevRow + x] +
                    luma[nextRow + x]).toDouble()
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        if (count == 0) return 0f
        val mean = sum / count
        return max(0.0, (sumSq / count) - (mean * mean)).toFloat()
    }

    internal fun detectArtifactFlags(
        displayName: String,
        relativePath: String,
        width: Int,
        height: Int,
        blurScore: Float,
        darkFraction: Float,
        blownFraction: Float
    ): List<String> {
        val flags = mutableListOf<String>()
        val lowerName = displayName.lowercase()
        val lowerPath = relativePath.lowercase()

        if (lowerPath.contains("screenshot") || lowerName.startsWith("screenshot")) {
            flags += "SCREENSHOT"
        }
        if (lowerPath.contains("whatsapp") || lowerPath.contains("telegram") || lowerName.contains("wa0")) {
            flags += "MESSAGING_MEDIA"
        }
        if (min(width, height) in 1 until 640) {
            flags += "LOW_RES"
        }
        if (blurScore < 22f) {
            flags += "BLURRY"
        }
        if (darkFraction > 0.72f) {
            flags += "UNDEREXPOSED"
        }
        if (blownFraction > 0.48f) {
            flags += "OVEREXPOSED"
        }
        return flags
    }
}
