package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract for Rust `agent_session_plan` (Round 213). */
class AgentSessionPlanTest {
    private fun freeze(
        baseUrl: String = "https://api.deepseek.com",
        modelId: String = "deepseek-flash",
        apiStyle: String = "ANTHROPIC",
        webSearch: Boolean = false,
        hasConfiguredSearchApi: Boolean = false,
        crossChatMemory: Boolean = true,
        imageGenEnabled: Boolean = false,
        nativeResponsesEnabled: Boolean = false,
    ) = AgentSessionSnapshot.freeze(
        providerId = "DEEPSEEK",
        baseUrl = baseUrl,
        modelId = modelId,
        apiStyle = apiStyle,
        webSearch = webSearch,
        hasConfiguredSearchApi = hasConfiguredSearchApi,
        crossChatMemory = crossChatMemory,
        imageGenEnabled = imageGenEnabled,
        nativeResponsesEnabled = nativeResponsesEnabled,
    )

    @Test
    fun `freeze selects web search from automatic route or manual switch`() {
        assertEquals(setOf("cross_chat_memory"), freeze().enabledToolIds)
        assertEquals(
            setOf("web_search", "cross_chat_memory"),
            freeze(webSearch = true).enabledToolIds,
        )
        assertEquals(
            setOf("web_search", "cross_chat_memory"),
            freeze(
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-5-search-api",
                apiStyle = "OPENAI",
                webSearch = false,
            ).enabledToolIds,
        )
        assertEquals(
            setOf("cross_chat_memory"),
            freeze(
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-5.4",
                apiStyle = "OPENAI_RESPONSES",
                webSearch = false,
            ).enabledToolIds,
        )
        assertEquals(
            setOf("web_search", "cross_chat_memory"),
            freeze(
                baseUrl = "https://gw.example/v1",
                hasConfiguredSearchApi = true,
                webSearch = true,
            ).enabledToolIds,
        )
    }

    @Test
    fun `freeze selects image generation for independent and native routes`() {
        assertEquals(
            setOf("image_generation", "cross_chat_memory"),
            freeze(imageGenEnabled = true).enabledToolIds,
        )
        assertEquals(
            setOf("image_generation", "cross_chat_memory"),
            freeze(
                baseUrl = "https://gw.example/v1beta/openai/",
                modelId = "google/gemini-3-pro-image-preview",
                apiStyle = "OPENAI",
                nativeResponsesEnabled = true,
            ).enabledToolIds,
        )
        assertEquals(
            setOf("image_generation", "cross_chat_memory"),
            freeze(
                baseUrl = "https://api.openai.com/v1/responses",
                modelId = "gpt-5.4",
                apiStyle = "OPENAI_RESPONSES",
                nativeResponsesEnabled = true,
            ).enabledToolIds,
        )
        assertEquals(
            setOf("cross_chat_memory"),
            freeze(nativeResponsesEnabled = true).enabledToolIds,
        )
        assertTrue(freeze(crossChatMemory = false).enabledToolIds.isEmpty())
    }

    @Test
    fun `frozen snapshot roundtrips through canonical encode and parse`() {
        val snapshot = freeze(webSearch = true)
        assertEquals(1, snapshot.schemaVersion)
        assertEquals("DEEPSEEK", snapshot.providerId)
        assertEquals("deepseek-flash", snapshot.modelId)
        assertEquals("ANTHROPIC", snapshot.apiStyleId)
        assertTrue(snapshot.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
        val parsed = AgentSessionSnapshot.parse(AgentSessionSnapshot.encode(snapshot))
        assertTrue(parsed is AgentSessionRead.Valid)
        assertEquals(snapshot.enabledToolIds, (parsed as AgentSessionRead.Valid).snapshot.enabledToolIds)
    }

    @Test
    fun `stored settings derive official flash and configured search API in Rust`() {
        val official = StoredSettings(baseUrl = "https://api.deepseek.com", apiKey = "key")
        assertTrue(official.officialFlash)
        assertTrue(official.copy(modelId = "deepseek-v4-flash").officialFlash)
        assertFalse(official.copy(modelId = "deepseek-v4-pro").officialFlash)
        assertFalse(official.copy(baseUrl = "https://gw.example/v1").officialFlash)

        val configured = official.copy(searchApi = ServiceApiConfig(enabled = true))
        assertTrue(configured.hasConfiguredSearchApi)
        assertFalse(configured.copy(apiKey = "").hasConfiguredSearchApi)
        assertFalse(configured.copy(searchApi = configured.searchApi.copy(enabled = false)).hasConfiguredSearchApi)
        assertFalse(
            official.copy(
                searchApi = ServiceApiConfig(enabled = true, baseUrl = "not a URL"),
            ).hasConfiguredSearchApi,
        )
        assertTrue(
            official.copy(
                apiKey = "",
                searchApi = ServiceApiConfig(
                    enabled = true, reuseChatKey = false, apiKeyEncrypted = "encrypted-key",
                ),
            ).hasConfiguredSearchApi,
        )
    }
}
