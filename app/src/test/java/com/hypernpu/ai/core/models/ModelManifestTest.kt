package com.hypernpu.ai.core.models

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelManifestTest {

    @Test
    fun `parses models manifest json cleanly`() {
        val raw = """
            {
              "manifestVersion": 1,
              "targetDevice": "Xiaomi 15T Pro",
              "models": [
                {
                  "id": "mobileclip_s2_image",
                  "name": "MobileCLIP-S2",
                  "role": "VISION_EMBEDDER",
                  "format": "TFLITE",
                  "accelerator": "NPU",
                  "filename": "mobileclip_s2_image_int8.tflite",
                  "sizeMb": 18.4,
                  "embeddingDim": 512,
                  "inputSize": 256
                }
              ]
            }
        """.trimIndent()
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString(ManifestConfig.serializer(), raw)
        assertEquals(1, parsed.models.size)
        assertEquals(ModelRole.VISION_EMBEDDER, parsed.models.first().role)
        assertTrue(parsed.models.first().accelerator == AcceleratorTarget.NPU)
    }
}
