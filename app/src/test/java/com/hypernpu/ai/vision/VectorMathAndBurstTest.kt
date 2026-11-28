package com.hypernpu.ai.vision

import android.net.Uri
import com.hypernpu.ai.rag.VectorStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorMathAndBurstTest {

    @Test
    fun `cosine similarity and byte serialization roundtrip`() {
        val a = floatArrayOf(1f, 0f, 0f, 0f)
        val b = floatArrayOf(1f, 0f, 0f, 0f)
        val c = floatArrayOf(0f, 1f, 0f, 0f)
        assertEquals(1.0f, VectorStore.cosineSimilarity(a, b), 0.0001f)
        assertEquals(0.0f, VectorStore.cosineSimilarity(a, c), 0.0001f)

        val bytes = VectorStore.floatArrayToBytes(floatArrayOf(0.5f, -0.25f, 3.14f))
        val restored = VectorStore.bytesToFloatArray(bytes)
        assertEquals(3, restored.size)
        assertEquals(0.5f, restored[0], 0.0001f)
        assertEquals(-0.25f, restored[1], 0.0001f)
        assertEquals(3.14f, restored[2], 0.0001f)
    }

    @Test
    fun `burst clustering keeps only sharpest frame within 60s window`() {
        val baseVec = FloatArray(8) { if (it == 0) 1f else 0f }
        val nearVec = FloatArray(8) { if (it == 0) 0.99f else 0.05f }

        val t0 = 1_700_000_000_000L
        val photos = listOf(
            fakeAnalyzed(1L, t0, 40f, baseVec),
            fakeAnalyzed(2L, t0 + 15_000L, 88f, nearVec), // sharpest in burst -> KEEP
            fakeAnalyzed(3L, t0 + 30_000L, 55f, baseVec),
            fakeAnalyzed(4L, t0 + 120_000L, 45f, baseVec) // outside 60s window -> KEEP
        )

        val dups = SmartCurationEngine.detectBurstDuplicates(photos)
        assertTrue(dups.contains(1L))
        assertFalse(dups.contains(2L))
        assertTrue(dups.contains(3L))
        assertFalse(dups.contains(4L))
    }

    private fun fakeAnalyzed(id: Long, dateTaken: Long, score: Float, vec: FloatArray): SmartCurationEngine.AnalyzedPhoto {
        return SmartCurationEngine.AnalyzedPhoto(
            item = SmartCurationEngine.MediaItem(
                mediaId = id,
                uri = null,
                displayName = "p$id.jpg",
                relativePath = "DCIM/Camera/",
                dateTaken = dateTaken,
                sizeBytes = 1000L,
                width = 4000,
                height = 3000
            ),
            tech = TechnicalQualityMetrics(score, score, 100f, 0.1f, 0.1f, emptyList()),
            embedding = vec,
            aestheticScore = score,
            combinedScore = score
        )
    }
}
