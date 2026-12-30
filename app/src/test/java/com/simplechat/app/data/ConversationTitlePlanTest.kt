package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract for Rust `conversation_title_plan` (Round 209). */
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
    fun `server request gate requires one first turn, unmodified title and one attempt`() {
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
    fun `local generation skips ineligible routes and marks customized titles`() {
        assertEquals(TitlePlanAction.GENERATE, generate().action)
        assertEquals(TitlePlanAction.SKIP, generate(official = true).action)
        assertEquals(TitlePlanAction.SKIP, generate(streaming = true).action)
        assertEquals(TitlePlanAction.SKIP, generate(apiStyle = "ANTHROPIC").action)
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
