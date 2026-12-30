package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract for Rust `voice_rules` (Round 214). */
class VoiceApiConfigTest {
    @Test
    fun `readiness requires enabled valid endpoint and matching key mode`() {
        val config = VoiceApiConfig(enabled = true)
        assertTrue(config.isConfigured("https://chat.example/v1", "sk-key"))
        assertTrue(
            config.copy(baseUrl = "https://voice.example/v1", reuseChatKey = false, apiKeyEncrypted = "enc")
                .isConfigured("not a url", ""),
        )
        assertFalse(config.copy(enabled = false).isConfigured("https://chat.example", "sk-key"))
        assertFalse(config.isConfigured("not a url", "sk-key"))
        assertFalse(config.isConfigured("https://chat.example", ""))
        assertFalse(config.isConfigured("https://chat.example", "sk-\u4f60"))
        assertFalse(config.copy(reuseChatKey = false).isConfigured("https://chat.example", "sk-key"))
    }

    @Test
    fun `speech endpoint follows official root stripping and adapter path`() {
        val openAi = VoiceApiConfig(baseUrl = "https://api.deepseek.com/anthropic/v1")
        assertEquals("https://api.deepseek.com/v1/audio/speech", openAi.speechEndpoint("https://unused.invalid"))
        val chatBase = VoiceApiConfig()
        assertEquals("https://chat.example/v1/audio/speech", chatBase.speechEndpoint("https://chat.example/v1"))
        val dashScope = VoiceApiConfig(adapter = VoiceApiConfig.AdapterDashScope, baseUrl = "https://maas.example/compatible-mode/v1")
        assertEquals(
            "https://maas.example/api/v1/services/aigc/multimodal-generation/generation",
            dashScope.speechEndpoint("https://unused.invalid"),
        )
    }
}
