package com.simplechat.app.ui.chat

import com.simplechat.app.data.ImageGenConfig
import com.simplechat.app.data.ServiceApiConfig
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.WebToolHistory
import com.simplechat.app.net.anthropic.AnthropicMessageParam
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestOverheadEstimateTest {

    private val question = listOf(UiMessage("u1", MessageRole.USER, "帮我看一个普通问题"))

    private fun settings(kind: ProviderKind, id: String) =
        ConversationSettings(model = ModelCatalog.find(kind, id))

    @Test
    fun `官方 Flash 开启联网时工具声明与说明都计入且与开关一致`() {
        val route = StoredSettings(
            providerId = "DEEPSEEK", baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-flash", apiKey = "sk-test",
        )
        val settings = settings(ProviderKind.DEEPSEEK, "deepseek-flash")

        val off = estimateToolContext(question, settings, route, ApiStyle.ANTHROPIC, webSwitchOn = false)
        val on = estimateToolContext(question, settings, route, ApiStyle.ANTHROPIC, webSwitchOn = true)

        assertEquals(0, off.declarationTokens)
        assertTrue("运行时工具状态在每轮都会发送", off.instructionTokens > 0)
        assertTrue("内置搜索工具声明应计入", on.declarationTokens > 0)
        assertTrue("搜索说明应比关闭时多", on.instructionTokens > off.instructionTokens)
    }

    @Test
    fun `开启生图工具后函数声明与使用说明增加`() {
        val baseRoute = StoredSettings(
            providerId = "DEEPSEEK", baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-flash", apiKey = "sk-test",
        )
        val withImage = baseRoute.copy(
            imageGenApi = ImageGenConfig(enabled = true, modelId = "image-model", apiKeyEncrypted = "x"),
        )
        val settings = settings(ProviderKind.DEEPSEEK, "deepseek-flash")

        val plain = estimateToolContext(question, settings, baseRoute, ApiStyle.ANTHROPIC, webSwitchOn = false)
        val image = estimateToolContext(question, settings, withImage, ApiStyle.ANTHROPIC, webSwitchOn = false)

        assertTrue("generate_image 的 schema 应计入", image.declarationTokens > plain.declarationTokens)
        assertTrue("生图工具说明应计入", image.instructionTokens > plain.instructionTokens)
    }

    @Test
    fun `独立联网工具只在开关打开时计入声明`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1", modelId = "custom-model",
            apiKey = "sk-test",
            searchApi = ServiceApiConfig(enabled = true, reuseChatKey = true, baseUrl = "https://gateway.example/v1"),
        )
        val settings = settings(ProviderKind.CUSTOM, "custom-model")

        val off = estimateToolContext(question, settings, route, ApiStyle.ANTHROPIC, webSwitchOn = false)
        val on = estimateToolContext(question, settings, route, ApiStyle.ANTHROPIC, webSwitchOn = true)

        assertEquals(0, off.declarationTokens)
        assertTrue(on.declarationTokens > 0)
        assertTrue(on.instructionTokens > off.instructionTokens)
        assertTrue("关闭联网也仍有运行时工具状态", off.instructionTokens > 0)
    }

    @Test
    fun `本轮临时工具调用结果只在有历史时增加占用`() {
        assertEquals(0, liveToolHistoryTokens(null))
        assertEquals(0, liveToolHistoryTokens(WebToolHistory()))

        val chat = WebToolHistory()
        chat.chat += OutMessageDto(
            "assistant", JsonPrimitive(""),
            toolCalls = listOf(JsonPrimitive("{\"name\":\"web_search\",\"arguments\":\"{\\\"query\\\":\\\"token accounting\\\"}\"}")),
            reasoningContent = "先查一下资料",
        )
        chat.chat += OutMessageDto("tool", JsonPrimitive("工具返回的一段网页证据"))
        assertTrue("工具调用与结果应计入后续轮次输入", liveToolHistoryTokens(chat) > 0)

        val anthropic = WebToolHistory()
        anthropic.messages += AnthropicMessageParam("assistant", JsonPrimitive("{\"type\":\"tool_use\",\"name\":\"web_search\"}"))
        anthropic.messages += AnthropicMessageParam("user", JsonPrimitive("evidence from tool result"))
        assertTrue(liveToolHistoryTokens(anthropic) > 0)

        val responses = WebToolHistory()
        responses.responses += JsonPrimitive("{\"type\":\"function_call_output\",\"output\":\"evidence\"}")
        assertTrue(liveToolHistoryTokens(responses) > 0)
    }
}
