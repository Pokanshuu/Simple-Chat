package com.simplechat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM smoke for the generated UniFFI Kotlin binding against the real host library. */
class ModelListingBindingSmokeTest {
    private val raw = """{
      "data": [
        {"id":"google/gemini-3.1-pro-preview","context_length":1048576,
         "top_provider":{"context_length":65536},"display_name":"Gemini 3.1 Pro",
         "input_modalities":["text","image"],
         "effort":{"supported_levels":["high","low"]},"context_window":65536,
         "supported_parameters":["reasoning"],"max_output_tokens":4096},
        {"id":"deepseek-flash","context_window":1000000,"supports_thinking":false}
      ]
    }"""

    @Test
    fun `generated Kotlin binding calls Rust parse_model_listing`() {
        val catalog = parseModelListing(raw)
        assertEquals(listOf("google/gemini-3.1-pro-preview", "deepseek-flash"), catalog.ids)
        assertEquals(65_536, catalog.contextWindows["google/gemini-3.1-pro-preview"])
        assertEquals(1_000_000, catalog.contextWindows["deepseek-flash"])
        assertEquals(
            listOf("deepseek-flash", "google/gemini-3.1-pro-preview"),
            catalog.metadata.map { it.id },
        )
        val gemini = catalog.metadata.first { it.id == "google/gemini-3.1-pro-preview" }
        assertEquals("Gemini 3.1 Pro", gemini.name)
        assertEquals(true, gemini.supportsVision)
        assertEquals(true, gemini.supportsThinking)
        assertEquals(listOf("high", "low"), gemini.effortLevels)
        assertEquals("REASONING_OBJECT", gemini.reasoningWire)
        assertEquals(4096, gemini.maxOutputTokens)
        val deepseek = catalog.metadata.first { it.id == "deepseek-flash" }
        assertEquals(false, deepseek.supportsThinking)
        assertTrue(deepseek.name == null)
    }

    @Test
    fun `generated errors are typed and discrimable`() {
        assertThrows(CatalogException.MissingCollection::class.java) {
            parseModelListing("{}")
        }
        assertThrows(CatalogException.InvalidListing::class.java) {
            parseModelListing("not json")
        }
    }
}
