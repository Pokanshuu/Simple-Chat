package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Anthropic sampling/thinking rules executed by the Rust plan over UniFFI. */
class AnthropicSamplingPlanTest {
    private fun user(text: String) = UiMessage(
        id = "u-$text",
        role = MessageRole.USER,
        content = text,
        model = null,
    )

    @Test
    fun `原版自适应 Claude 使用 adaptive 与 summarized 展示`() {
        val request = buildAnthropicRequest(
            model = "claude-sonnet-5-5", systemPrompt = "", path = listOf(user("你好")),
            searchEnabled = false, thinkingEnabled = true, requestTitle = false, latestReminder = null,
            deepSeekExtensions = false, temperature = 0.5, topP = 0.9, outputLimit = 16_000, maxTokens = 20_000,
        )
        val thinking = request.thinking!!
        assertEquals("adaptive", thinking.type)
        assertEquals("summarized", thinking.display)
        assertNull(thinking.budgetTokens)
        assertNull(request.temperature)
        assertNull(request.topP)
        assertEquals(16_000, request.maxTokens)
    }

    @Test
    fun `原版不可关闭思考的自适应模型关闭开关仍使用 adaptive`() {
        val request = buildAnthropicRequest(
            model = "claude-mythos-preview", systemPrompt = "", path = listOf(user("你好")),
            searchEnabled = false, thinkingEnabled = false, requestTitle = false, latestReminder = null,
            deepSeekExtensions = false, temperature = 0.5,
        )
        val thinking = request.thinking!!
        assertEquals("adaptive", thinking.type)
        assertEquals("summarized", thinking.display)
        assertNull(request.temperature)
    }

    @Test
    fun `DeepSeek pro 关闭思考才发 top_p 而开启思考发 effort`() {
        fun request(thinking: Boolean) = buildAnthropicRequest(
            model = "deepseek-v4-pro", systemPrompt = "", path = listOf(user("你好")),
            searchEnabled = false, thinkingEnabled = thinking, requestTitle = false, latestReminder = null,
            temperature = 0.7, topP = 0.9, reasoningEffort = "high",
        )
        val off = request(false)
        assertEquals("disabled", off.thinking!!.type)
        assertEquals(0.7, off.temperature)
        assertEquals(0.9, off.topP)
        assertNull(off.outputConfig)

        val on = request(true)
        assertEquals("enabled", on.thinking!!.type)
        assertNull(on.temperature)
        assertNull(on.topP)
        assertEquals("high", on.outputConfig!!.effort)
    }
}
