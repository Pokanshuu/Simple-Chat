package com.simplechat.app.ui.chat

import com.simplechat.app.data.ImageGenConfig
import com.simplechat.app.data.ServiceApiConfig
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ProviderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnToolPolicyTest {

    private fun settings(kind: ProviderKind, id: String) =
        ConversationSettings(model = ModelCatalog.find(kind, id))

    private fun intent(question: String, attached: Boolean = false, previous: Boolean = false, allow: Boolean = true) =
        TurnIntentContext(question, attached, previous, allow)

    @Test
    fun `官方 Flash 正常轮与 textOnly 降级共享同一份运行时状态`() {
        val route = StoredSettings(
            providerId = "DEEPSEEK", baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-flash", apiKey = "sk-test",
        )
        val policy = resolveTurnToolPolicy(
            settings(ProviderKind.DEEPSEEK, "deepseek-flash"), route, ApiStyle.ANTHROPIC, intent("你好"),
        )

        assertEquals("https://api.deepseek.com", policy.baseUrl)
        assertEquals("deepseek-flash", policy.wireModelId)
        assertEquals("https://api.deepseek.com", policy.resolvedRoute.baseUrl)
        assertTrue(policy.officialDeepSeek)
        assertTrue(policy.officialFlash)
        assertTrue(policy.flashExtensions)
        assertFalse(policy.imageToolEnabled)
        assertEquals(AgentSearchRoute.FLASH_NATIVE, policy.searchRoute)

        val normal = policy.runtimeState(webSwitchOn = true, textOnly = false)
        assertTrue(normal.webConfigured)
        assertTrue(normal.nativeSearchEnabled)
        assertFalse(normal.clientSearchEnabled)
        assertEquals(normal, policy.runtimeState(webSwitchOn = true, textOnly = false))

        val degraded = policy.runtimeState(webSwitchOn = true, textOnly = true)
        assertFalse(degraded.nativeSearchEnabled)
        assertFalse("textOnly 恢复重试不再暴露生图工具", degraded.imageExposed)
    }

    @Test
    fun `独立搜索会话允许开关打开时同时声明搜索与抓取`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1", modelId = "custom-model",
            apiKey = "sk-test",
            searchApi = ServiceApiConfig(enabled = true, reuseChatKey = true, baseUrl = "https://gateway.example/v1"),
        )
        val policy = resolveTurnToolPolicy(
            settings(ProviderKind.CUSTOM, "custom-model"), route, ApiStyle.ANTHROPIC, intent("你好"),
        )

        assertEquals(AgentSearchRoute.INDEPENDENT, policy.searchRoute)
        assertFalse(policy.imageToolEnabled)
        val on = policy.runtimeState(webSwitchOn = true, textOnly = false)
        assertTrue(on.clientSearchEnabled)
        assertTrue(on.webFetchEnabled)
        val off = policy.runtimeState(webSwitchOn = false, textOnly = false)
        assertFalse(off.clientSearchEnabled)
        assertFalse(off.webFetchEnabled)
        val degraded = policy.runtimeState(webSwitchOn = true, textOnly = true)
        assertFalse(degraded.clientSearchEnabled)
        assertFalse(degraded.webFetchEnabled)
    }

    @Test
    fun `续写前缀或省略附件时关闭客户端研究会话入口`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1", modelId = "custom-model",
            apiKey = "sk-test",
            searchApi = ServiceApiConfig(enabled = true, reuseChatKey = true, baseUrl = "https://gateway.example/v1"),
        )
        val policy = resolveTurnToolPolicy(
            settings(ProviderKind.CUSTOM, "custom-model"), route, ApiStyle.ANTHROPIC,
            intent("你好", allow = false),
        )

        assertFalse(policy.allowClientSession)
        assertFalse(policy.imageToolEnabled)
        val state = policy.runtimeState(webSwitchOn = true, textOnly = false)
        assertFalse(state.clientSearchEnabled)
        assertFalse(state.webFetchEnabled)
    }

    @Test
    fun `原生生图模型只在图片意图轮走 Gemini 分支`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1",
            modelId = "gemini-2.5-flash-image", apiKey = "sk-test",
            imageGenApi = ImageGenConfig(nativeResponsesEnabled = true),
        )
        val settings = settings(ProviderKind.CUSTOM, "gemini-2.5-flash-image")

        val imageTurn = resolveTurnToolPolicy(
            settings, route, ApiStyle.ANTHROPIC, intent("帮我生成一张图片"),
        )
        assertNotNull(imageTurn.nativeImageAdapter)
        assertEquals("GEMINI", imageTurn.nativeImageAdapter)
        assertTrue(imageTurn.imageRouteAvailable)
        assertEquals(ImageGenerationIntent.CREATE, imageTurn.imageIntent)
        assertTrue(imageTurn.nativeGeminiTurn)
        assertFalse("原生 Gemini 生图轮不暴露客户端函数工具", imageTurn.imageToolEnabled)
        assertTrue(imageTurn.runtimeState(webSwitchOn = false, textOnly = false).imageConfigured)
        assertFalse(imageTurn.runtimeState(webSwitchOn = false, textOnly = false).imageExposed)

        val textTurn = resolveTurnToolPolicy(settings, route, ApiStyle.ANTHROPIC, intent("你好"))
        assertEquals(ImageGenerationIntent.NONE, textTurn.imageIntent)
        assertFalse(textTurn.nativeGeminiTurn)
        assertTrue("普通文本轮可以由模型自主决定是否调用生图函数", textTurn.imageToolEnabled)
        assertTrue(textTurn.runtimeState(webSwitchOn = false, textOnly = false).imageExposed)
    }

    @Test
    fun `独立图片 API 配置时无原生适配器也暴露生图工具`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1", modelId = "custom-model", apiKey = "sk-test",
            imageGenApi = ImageGenConfig(enabled = true, modelId = "image-model", apiKeyEncrypted = "x"),
        )
        val policy = resolveTurnToolPolicy(
            settings(ProviderKind.CUSTOM, "custom-model"), route, ApiStyle.OPENAI, intent("你好"),
        )

        assertTrue(policy.imageRouteAvailable)
        assertTrue(policy.imageToolEnabled)
        assertFalse(policy.nativeGeminiTurn)
    }

    @Test
    fun `冻结会话未允许图片工具时文字轮不暴露生图工具`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1", modelId = "custom-model",
            apiKey = "sk-test", imageGenApi = ImageGenConfig(enabled = true, modelId = "image-model", apiKeyEncrypted = "x"),
        )
        val settings = settings(ProviderKind.CUSTOM, "custom-model")
        val allowed = resolveTurnToolPolicy(settings, route, ApiStyle.OPENAI, TurnIntentContext("你好", false, false))
        assertTrue(allowed.imageToolEnabled)
        val frozenOut = resolveTurnToolPolicy(
            settings, route, ApiStyle.OPENAI,
            TurnIntentContext("你好", false, false, imageGenerationAllowed = false),
        )
        assertFalse("冻结快照未允许 image_generation 时不得暴露生图工具", frozenOut.imageToolEnabled)
    }

    @Test
    fun `自动搜索跟随实时模型与协议路由而不受会话快照门控`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://api.openai.com/v1", modelId = "gpt-5-search-api",
            apiKey = "sk-test",
        )
        val settings = settings(ProviderKind.CUSTOM, "gpt-5-search-api")
        val automatic = resolveTurnToolPolicy(settings, route, ApiStyle.OPENAI, TurnIntentContext("你好", false, false))
        assertTrue(automatic.automaticSearch)
        assertTrue(automatic.runtimeState(webSwitchOn = false, textOnly = false).automaticSearchEnabled)

        // 同一模型换到 Responses 协议后不再是自动搜索路由；下一条立即按新路由计算。
        val responses = resolveTurnToolPolicy(
            settings, route, ApiStyle.OPENAI_RESPONSES, TurnIntentContext("你好", false, false),
        )
        assertFalse(responses.automaticSearch)
        assertFalse(responses.runtimeState(webSwitchOn = false, textOnly = false).automaticSearchEnabled)

        // 非自动搜索路由下，联网只由当前手动开关决定（仍可随时拨动）。
        val manualRoute = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://api.openai.com/v1", modelId = "gpt-5.4",
            apiKey = "sk-test",
        )
        val manual = resolveTurnToolPolicy(
            settings(ProviderKind.CUSTOM, "gpt-5.4"), manualRoute, ApiStyle.OPENAI_RESPONSES,
            TurnIntentContext("你好", false, false),
        )
        assertFalse(manual.automaticSearch)
        assertEquals(AgentSearchRoute.RESPONSES_NATIVE, manual.searchRoute)
        assertTrue(manual.runtimeState(webSwitchOn = true, textOnly = false).nativeSearchEnabled)
        assertFalse(manual.runtimeState(webSwitchOn = false, textOnly = false).nativeSearchEnabled)
    }
}
