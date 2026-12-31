package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UniFFI contract for Rust `conversation_title_plan` (Round 209).
 *
 * 2026-12 决策：标题统一用当前对话模型本地生成，所有路由（官方端点 / Anthropic /
 * OpenAI / Responses）都 GENERATE；官方内联 title 请求门仅作兼容保留（见
 * docs/TITLE-GENERATION.md）。
 */
class ConversationTitlePlanTest {
    private val fallback = "新对话"
    private val firstTurn = listOf(
        "USER" to "帮我写一段开头",
        "ASSISTANT" to "好的，这是开头。",
    )

    private fun generate(
        messages: List<Pair<String, String>> = firstTurn,
        generatedFor: String? = null,
        streaming: Boolean = false,
        official: Boolean = false,
        apiStyle: String = "OPENAI",
        currentTitle: String? = "新对话",
    ) = planTitleGeneration(
        conversationId = "c1",
        generatedFor = generatedFor,
        streaming = streaming,
        officialDeepSeekEndpoint = official,
        apiStyle = apiStyle,
        messages = messages,
        currentTitle = currentTitle,
        fallbackDefault = fallback,
        roleUserLabel = "用户",
        roleAssistantLabel = "助手",
    )

    @Test
    fun `legacy server request gate keeps one first turn, unmodified title and one attempt`() {
        // 主聊天已不再调用它请求服务端内联标题；这里只钉住兼容保留的纯判定语义。
        assertTrue(shouldRequestServerTitle("c1", null, firstTurn, "新对话", fallback))
        assertTrue(shouldRequestServerTitle("c1", null, firstTurn, null, fallback))
        assertTrue(shouldRequestServerTitle("c1", null, firstTurn, "帮我写一段开头", fallback))
        assertFalse(shouldRequestServerTitle("c1", "c1", firstTurn, null, fallback))
        assertFalse(shouldRequestServerTitle(null, null, firstTurn, null, fallback))
        assertFalse(shouldRequestServerTitle("c1", null, firstTurn, "自定义标题", fallback))
        assertFalse(
            shouldRequestServerTitle(
                "c1", null, firstTurn + ("USER" to "第二条"), "新对话", fallback,
            ),
        )
    }

    @Test
    fun `local generation is available on every route and skips ineligible turns`() {
        assertEquals(TitlePlanAction.GENERATE, generate().action)
        // officialDeepSeekEndpoint / apiStyle 仅为兼容入参：官方端点、Anthropic 协议
        // 以及两者叠加都必须 GENERATE（不再按路由跳过）。
        assertEquals(TitlePlanAction.GENERATE, generate(official = true).action)
        assertEquals(TitlePlanAction.GENERATE, generate(apiStyle = "ANTHROPIC").action)
        assertEquals(
            TitlePlanAction.GENERATE,
            generate(official = true, apiStyle = "ANTHROPIC").action,
        )
        assertEquals(TitlePlanAction.SKIP, generate(streaming = true).action)
        assertEquals(TitlePlanAction.SKIP, generate(generatedFor = "c1").action)
        assertEquals(TitlePlanAction.SKIP, generate(messages = firstTurn.take(1)).action)
        assertEquals(
            TitlePlanAction.SKIP,
            generate(messages = listOf("USER" to "问", "ASSISTANT" to "   ")).action,
        )

        val custom = generate(currentTitle = "灯塔与守夜人")
        assertEquals(TitlePlanAction.MARK, custom.action)
        assertEquals("帮我写一段开头", custom.fallback)
        assertEquals("", custom.material)
    }

    @Test
    fun `generation material is bounded and uses first assistant reply`() {
        val large = generate(
            messages = listOf("USER" to "用".repeat(700), "ASSISTANT" to "答".repeat(700)),
            currentTitle = null,
        )
        assertEquals(TitlePlanAction.GENERATE, large.action)
        assertEquals("用".repeat(20), large.fallback)
        assertEquals("用户\n${"用".repeat(600)}\n\n助手\n${"答".repeat(600)}", large.material)

        val withBlank = generate(
            messages = listOf(
                "USER" to "第一行标题\n第二行",
                "ASSISTANT" to "  ",
                "ASSISTANT" to "第一条\n回复",
                "ASSISTANT" to "第二条回复",
            ),
            currentTitle = "第一行标题",
        )
        assertEquals(TitlePlanAction.GENERATE, withBlank.action)
        assertEquals("用户\n第一行标题\n第二行\n\n助手\n第一条\n回复", withBlank.material)
    }
}
