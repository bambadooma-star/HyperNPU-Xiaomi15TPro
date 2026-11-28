package com.hypernpu.ai.vision

import org.junit.Assert.assertTrue
import org.junit.Test

class TechnicalQualityAnalyzerTest {

    @Test
    fun `flat image has zero laplacian variance and sharp checkerboard has high variance`() {
        val flat = FloatArray(16 * 16) { 128f }
        val flatVar = TechnicalQualityAnalyzer.computeLaplacianVariance(flat, 16, 16)
        assertTrue("Expected near-zero variance for flat image, got $flatVar", flatVar < 0.01f)

        val sharp = FloatArray(16 * 16) { idx ->
            val x = idx % 16
            val y = idx / 16
            if ((x + y) % 2 == 0) 240f else 15f
        }
        val sharpVar = TechnicalQualityAnalyzer.computeLaplacianVariance(sharp, 16, 16)
        assertTrue("Expected high variance for checkerboard, got $sharpVar", sharpVar > 10000f)
    }

    @Test
    fun `detects screenshot and messaging media heuristics`() {
        val flags = TechnicalQualityAnalyzer.detectArtifactFlags(
            displayName = "IMG-20261128-WA0001.jpg",
            relativePath = "Pictures/Screenshots/",
            width = 1080,
            height = 2400,
            blurScore = 10f,
            darkFraction = 0.8f,
            blownFraction = 0.1f
        )
        assertTrue(flags.contains("SCREENSHOT"))
        assertTrue(flags.contains("MESSAGING_MEDIA"))
        assertTrue(flags.contains("BLURRY"))
        assertTrue(flags.contains("UNDEREXPOSED"))
    }
}
