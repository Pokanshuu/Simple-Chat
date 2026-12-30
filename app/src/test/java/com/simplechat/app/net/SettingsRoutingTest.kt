package com.simplechat.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-language checks for the routing rules moved to
 * `chat_ui::settings_routing` in Round 176.
 */
class SettingsRoutingTest {

    @Test
    fun officialEndpointsRequireExactHostSchemeAndNoLookalikes() {
        assertTrue(isOfficialDeepSeekEndpoint("https://api.deepseek.com"))
        assertTrue(isOfficialDeepSeekEndpoint("  https://API.DEEPSEEK.COM:443/v1  "))
        assertTrue(isOfficialDeepSeekEndpoint("https://api.deepseek.com?x=1"))
        assertFalse(isOfficialDeepSeekEndpoint("http://api.deepseek.com"))
        assertFalse(isOfficialDeepSeekEndpoint("https://api.deepseek.com:8443"))
        assertFalse(isOfficialDeepSeekEndpoint("https://gw.example/api.deepseek.com"))
        assertFalse(isOfficialDeepSeekEndpoint("https://api.deepseek.com.evil.test"))
        assertFalse(isOfficialDeepSeekEndpoint("not a URL"))

        assertTrue(isOfficialOpenAiEndpoint("https://api.openai.com/v1"))
        assertTrue(isOfficialOpenAiEndpoint("HTTPS://API.OPENAI.COM"))
        assertFalse(isOfficialOpenAiEndpoint("http://api.openai.com"))
        assertFalse(isOfficialOpenAiEndpoint("https://api.openai.com.evil.test"))
    }

    @Test
    fun apiStyleResolvesExplicitAndAutoRoutes() {
        assertEquals(
            ApiStyle.OPENAI_RESPONSES,
            ApiStyle.resolve(ProviderKind.DEEPSEEK, "OPENAI_RESPONSES", "https://api.deepseek.com"),
        )
        assertEquals(
            ApiStyle.ANTHROPIC,
            ApiStyle.resolve(ProviderKind.DEEPSEEK, "AUTO", "https://api.deepseek.com"),
        )
        assertEquals(
            ApiStyle.OPENAI,
            ApiStyle.resolve(ProviderKind.DEEPSEEK, "AUTO", "https://api.deepseek.com/v1/chat/completions"),
        )
        assertEquals(
            ApiStyle.ANTHROPIC,
            ApiStyle.resolve(ProviderKind.DEEPSEEK, "AUTO", "https://api.deepseek.com/anthropic/v1/messages"),
        )
        assertEquals(
            ApiStyle.OPENAI_RESPONSES,
            ApiStyle.resolve(ProviderKind.CUSTOM, "AUTO", "https://gateway.example/v1/responses/"),
        )
        assertEquals(
            ApiStyle.OPENAI,
            ApiStyle.resolve(ProviderKind.CUSTOM, "AUTO", "https://gateway.example/v1"),
        )
        assertEquals(
            ApiStyle.ANTHROPIC,
            ApiStyle.resolve(ProviderKind.CUSTOM, "AUTO", "https://api.anthropic.com"),
        )
        assertEquals(
            ApiStyle.OPENAI,
            ApiStyle.resolve(ProviderKind.DEEPSEEK, "AUTO", "https://gw.example/api.deepseek.com"),
        )
        assertEquals(
            ApiStyle.ANTHROPIC,
            ApiStyle.resolve(ProviderKind.CUSTOM, "ANTHROPIC", "https://gateway.example/v1"),
        )
    }

    @Test
    fun legacyModelAliasOnlyAppliesOnOfficialHost() {
        val official = "https://api.deepseek.com/v1/chat/completions"
        assertEquals("deepseek-flash", effectiveModelId(official, "deepseek-v4-flash"))
        assertEquals("deepseek-flash", effectiveModelId(official, "deepseek-v4.1-flash"))
        assertEquals("deepseek-v4-pro", effectiveModelId(official, "deepseek-v4-pro"))
        assertEquals(
            "deepseek-v4-flash",
            effectiveModelId("https://gw.example/v1", "deepseek-v4-flash"),
        )
    }
}
