package com.simplechat.app.ui.chat

import com.simplechat.app.data.TITLE_MAX_TOKENS
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 标题请求的纯构造规则（docs/TITLE-GENERATION.md）。
 *
 * 2026-12 决策后标题由**当前对话模型**按**当前实际协议**在首轮回复落地后静默生成：
 * - 协议选择只看 [ApiStyle]：OPENAI / OPENAI_RESPONSES 走 `streamChat`，ANTHROPIC 走
 *   `streamMessage`；官方端点/模型不再决定通道。
 * - 两种通道都只发 system（标题提示词）+ user（Rust 拼接的素材），不请求内联 title。
 * - 思考关闭、max_tokens=32、temperature=0.3，不带工具/附件/搜索/提醒。
 * - 文本收集要兼容两种流编码：OpenAI 的 Content 与 Anthropic 块通道的 TextDelta。
 *
 * 不依赖网络与 ViewModel：这里只验证请求构造与事件取文本；落库/护栏见
 * `ConversationTitlePlanTest` 与 `maybeGenerateTitleImpl`。
 */
class TitleRequestTest {
    private val model = ModelInfo(id = "deepseek-v4-pro")
    private val system = "你是标题助手：只输出一个简短标题。"
    private val material = "用户\n帮我写一段开头\n\n助手\n好的，这是开头。"

    @Test
    fun `title request follows the resolved protocol`() {
        assertEquals(TitleRequestChannel.OPENAI, titleRequestChannel(ApiStyle.OPENAI))
        assertEquals(TitleRequestChannel.OPENAI, titleRequestChannel(ApiStyle.OPENAI_RESPONSES))
        assertEquals(TitleRequestChannel.ANTHROPIC, titleRequestChannel(ApiStyle.ANTHROPIC))
    }

    @Test
    fun `openai title messages are a minimal system plus user pair`() {
        val messages = titleChatMessages(system, material)

        assertEquals(2, messages.size)
        assertEquals("system", messages[0].role)
        assertEquals(system, messages[0].content.jsonPrimitive.content)
        assertEquals("user", messages[1].role)
        assertEquals(material, messages[1].content.jsonPrimitive.content)
        // 极简请求：没有工具调用 / 工具结果 / 旧推理字段。
        assertTrue(messages.all { it.toolCalls == null && it.toolCallId == null && it.reasoningContent == null })
    }

    @Test
    fun `official deepseek anthropic title request is minimal and never asks for inline title`() {
        // Flash 与 Pro 一视同仁：标题请求本身不再走官方 title 扩展（Flash 也不再带 title）。
        for (id in listOf("deepseek-flash", "deepseek-v4-pro")) {
            val request = titleAnthropicRequest(
                ModelInfo(id = id), system, material, officialDeepSeekEndpoint = true,
            )

            assertEquals(id, request.model)
            assertEquals(system, request.system)
            assertEquals(1, request.messages.size)
            assertEquals("user", request.messages[0].role)
            assertEquals(material, request.messages[0].content.jsonPrimitive.content)
            // 官方扩展域：思考显式关闭（不发 budget），但仍不带服务端工具 / title 字段。
            assertEquals("disabled", request.thinking?.type)
            assertNull(request.thinking?.budgetTokens)
            assertTrue(request.tools.isEmpty())
            assertNull(request.title)
            assertEquals(TITLE_MAX_TOKENS, request.maxTokens)
            assertEquals(0.3, request.temperature!!, 1e-9)
            assertNull(request.topP)
            assertNull(request.outputConfig)
        }
    }

    @Test
    fun `third party anthropic title request stays minimal and sends no deepseek extensions`() {
        val request = titleAnthropicRequest(model, system, material, officialDeepSeekEndpoint = false)

        assertEquals(1, request.messages.size)
        assertEquals("user", request.messages[0].role)
        assertEquals(material, request.messages[0].content.jsonPrimitive.content)
        assertEquals(system, request.system)
        // 非官方域不发 thinking / deepseek_* 工具 / title；原版协议只保留 max_tokens 与温度。
        assertNull(request.thinking)
        assertTrue(request.tools.isEmpty())
        assertNull(request.title)
        assertEquals(TITLE_MAX_TOKENS, request.maxTokens)
        assertEquals(0.3, request.temperature!!, 1e-9)
    }

    @Test
    fun `title text extraction handles both stream encodings`() {
        // OpenAI / Responses 通道。
        assertEquals("灯塔与守夜人", titleTextFromEvent(StreamEvent.Content("灯塔与守夜人")))
        // Anthropic 块通道：正文在 TextDelta 里；首段若随 BlockStart 到达也要收。
        assertEquals("灯塔与守夜人", titleTextFromEvent(StreamEvent.TextDelta(0, "灯塔与守夜人")))
        assertEquals("灯塔与守夜人", titleTextFromEvent(StreamEvent.BlockStart(0, ReplyBlock.Text("灯塔与守夜人"))))
        // 思考 / 非文本块 / 结束 / 错误不参与标题。
        assertEquals("", titleTextFromEvent(StreamEvent.Reasoning("先想一想")))
        assertEquals("", titleTextFromEvent(StreamEvent.ThinkingDelta(0, "先想一想")))
        assertEquals("", titleTextFromEvent(StreamEvent.Done))
        assertEquals("", titleTextFromEvent(StreamEvent.Error("boom")))
    }
}
