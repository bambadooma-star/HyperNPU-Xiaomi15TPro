package com.hypernpu.ai.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LocalToolRegistryTest {

    @Test
    fun `extracts tool call json from noisy llm output`() {
        val raw = "Thinking... ```json\n{\"tool\":\"curate_gallery\",\"percent\":15}\n```"
        val parsed = LocalToolRegistry.extractToolCallJson(raw)
        assertNotNull(parsed)
        assertEquals("curate_gallery", parsed?.tool)
        assertEquals(15, parsed?.percent)
    }

    @Test
    fun `routes hebrew and english prompts deterministically`() {
        val curate = LocalToolRegistry.routeDeterministically("נקה 25% מהתמונות")
        assertEquals("curate_gallery", curate.tool)
        assertEquals(25, curate.percent)

        val diag = LocalToolRegistry.routeDeterministically("בדוק סוללה וטמפרטורה")
        assertEquals("run_diagnostics", diag.tool)

        val search = LocalToolRegistry.routeDeterministically("Search gallery screenshots")
        assertEquals("search_gallery", search.tool)
    }
}
