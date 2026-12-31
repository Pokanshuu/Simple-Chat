package com.simplechat.app.ui.chat

import com.simplechat.app.data.ImageGenConfig
import com.simplechat.app.data.ServiceApiConfig
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ProviderKind
import com.simplechat.core.turnToolPolicyPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        val policy = resolveTurnToolPolicyPlan(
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
        val policy = resolveTurnToolPolicyPlan(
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
        val policy = resolveTurnToolPolicyPlan(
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

        val imageTurn = resolveTurnToolPolicyPlan(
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

        val textTurn = resolveTurnToolPolicyPlan(settings, route, ApiStyle.ANTHROPIC, intent("你好"))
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
        val policy = resolveTurnToolPolicyPlan(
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
        val allowed = resolveTurnToolPolicyPlan(settings, route, ApiStyle.OPENAI, TurnIntentContext("你好", false, false))
        assertTrue(allowed.imageToolEnabled)
        val frozenOut = resolveTurnToolPolicyPlan(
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
        val automatic = resolveTurnToolPolicyPlan(settings, route, ApiStyle.OPENAI, TurnIntentContext("你好", false, false))
        assertTrue(automatic.automaticSearch)
        assertTrue(automatic.runtimeState(webSwitchOn = false, textOnly = false).automaticSearchEnabled)

        // 同一模型换到 Responses 协议后不再是自动搜索路由；下一条立即按新路由计算。
        val responses = resolveTurnToolPolicyPlan(
            settings, route, ApiStyle.OPENAI_RESPONSES, TurnIntentContext("你好", false, false),
        )
        assertFalse(responses.automaticSearch)
        assertFalse(responses.runtimeState(webSwitchOn = false, textOnly = false).automaticSearchEnabled)

        // 非自动搜索路由下，联网只由当前手动开关决定（仍可随时拨动）。
        val manualRoute = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://api.openai.com/v1", modelId = "gpt-5.4",
            apiKey = "sk-test",
        )
        val manual = resolveTurnToolPolicyPlan(
            settings(ProviderKind.CUSTOM, "gpt-5.4"), manualRoute, ApiStyle.OPENAI_RESPONSES,
            TurnIntentContext("你好", false, false),
        )
        assertFalse(manual.automaticSearch)
        assertEquals(AgentSearchRoute.RESPONSES_NATIVE, manual.searchRoute)
        assertTrue(manual.runtimeState(webSwitchOn = true, textOnly = false).nativeSearchEnabled)
        assertFalse(manual.runtimeState(webSwitchOn = false, textOnly = false).nativeSearchEnabled)
    }

    @Test
    fun `官方 Flash 的图片工具与独立搜索组合矩阵由 FFI 统一给出`() {
        val flashSettings = settings(ProviderKind.DEEPSEEK, "deepseek-flash")
        val baseRoute = StoredSettings(
            providerId = "DEEPSEEK", baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-flash", apiKey = "sk-test",
            imageGenApi = ImageGenConfig(enabled = true, modelId = "image-model"),
        )
        val bridge = resolveTurnToolPolicyPlan(
            flashSettings, baseRoute, ApiStyle.ANTHROPIC, TurnIntentContext("你好", false, false),
        )
        assertEquals(AgentSearchRoute.FLASH_BRIDGE, bridge.searchRoute)
        assertTrue(bridge.imageRouteAvailable)
        assertTrue(bridge.imageToolEnabled)
        assertTrue(bridge.officialFlash)

        // 独立搜索配置可用时，图片工具保留，搜索路由改为 INDEPENDENT。
        val independentRoute = baseRoute.copy(
            searchApi = ServiceApiConfig(
                enabled = true, reuseChatKey = true, baseUrl = "https://api.deepseek.com",
            ),
        )
        val independent = resolveTurnToolPolicyPlan(
            flashSettings, independentRoute, ApiStyle.ANTHROPIC, TurnIntentContext("你好", false, false),
        )
        assertEquals(AgentSearchRoute.INDEPENDENT, independent.searchRoute)
        assertTrue(independent.imageToolEnabled)

        // 冻结快照不允许生图工具时回到 FLASH_NATIVE。
        val frozen = resolveTurnToolPolicyPlan(
            flashSettings, baseRoute, ApiStyle.ANTHROPIC,
            TurnIntentContext("你好", false, false, imageGenerationAllowed = false),
        )
        assertFalse(frozen.imageToolEnabled)
        assertEquals(AgentSearchRoute.FLASH_NATIVE, frozen.searchRoute)
        assertTrue(frozen.officialFlash)
    }

    @Test
    fun `readablePageUrls 经 FFI 保留前 6 个、尾标点裁剪、去重与 hasUrl 语义`() {
        val route = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1",
            modelId = "custom-model", apiKey = "sk-test",
        )
        val custom = settings(ProviderKind.CUSTOM, "custom-model")
        val question = "https://a.example.com/1). https://b.example.com/2）。 " +
            "https://c.example.com/3， https://d.example.com/4. " +
            "https://e.example.com/5) https://f.example.com/6） https://g.example.com/7"
        val policy = resolveTurnToolPolicyPlan(custom, route, ApiStyle.ANTHROPIC, intent(question))
        assertTrue(policy.hasUrl)
        assertEquals(
            listOf(
                "https://a.example.com/1",
                "https://b.example.com/2",
                "https://c.example.com/3",
                "https://d.example.com/4",
                "https://e.example.com/5",
                "https://f.example.com/6",
            ),
            policy.readablePageUrls.toList(),
        )

        // 前 6 个全部无效时，第 7 个也不会被提升；hasUrl 仍由正则命中。
        val invalidFirst = List(6) { "https://localhost/$it" }.joinToString(" ") +
            " https://good.example.com/x"
        val filtered = resolveTurnToolPolicyPlan(custom, route, ApiStyle.ANTHROPIC, intent(invalidFirst))
        assertTrue(filtered.hasUrl)
        assertTrue(filtered.readablePageUrls.isEmpty())

        // 规范化后相同的链接只保留首次出现（fragment 被去掉、host 小写）。
        val deduped = resolveTurnToolPolicyPlan(
            custom, route, ApiStyle.ANTHROPIC,
            intent("https://A.example.com/x#one https://a.example.com/x#two https://A.example.com/x"),
        )
        assertEquals(listOf("https://a.example.com/x"), deduped.readablePageUrls.toList())
    }

    @Test
    fun `turnToolPolicyPlan FFI 输出完整字段并对非法请求返回 null`() {
        val plan = requireNotNull(
            turnToolPolicyPlan(
                """{"providerId":"DEEPSEEK","baseUrl":"","modelId":"deepseek-v4.1-flash","apiStyle":"ANTHROPIC","apiStyleId":"AUTO","question":"看 https://Example.COM/a). 和 https://localhost/x"}""",
            ),
        )
        assertEquals("ANTHROPIC", plan.apiStyle)
        assertEquals("https://api.deepseek.com", plan.baseUrl)
        assertEquals("deepseek-flash", plan.wireModelId)
        assertEquals("NONE", plan.imageIntent)
        assertNull(plan.nativeImageAdapter)
        assertFalse(plan.imageRouteAvailable)
        assertFalse(plan.nativeGeminiTurn)
        assertFalse(plan.automaticSearch)
        assertFalse(plan.imageToolEnabled)
        assertEquals("FLASH_NATIVE", plan.searchRoute)
        assertTrue(plan.officialDeepseek)
        assertTrue(plan.officialFlash)
        assertTrue(plan.flashExtensions)
        assertTrue(plan.hasUrl)
        assertEquals(listOf("https://example.com/a"), plan.readablePageUrls)
        assertTrue(plan.allowClientSession)

        // 缺省 intent 字段按旧数据类默认（允许客户端工具）；非法 apiStyle/JSON 一律拒绝。
        val defaults = requireNotNull(turnToolPolicyPlan("""{"apiStyle":"ANTHROPIC"}"""))
        assertTrue(defaults.allowClientSession)
        assertNull(turnToolPolicyPlan("""{"apiStyle":"BOGUS"}"""))
        assertNull(turnToolPolicyPlan("not json"))
    }

    @Test
    fun `G14 轮内工具预算在窗口安全线处停止工具且未知窗口保持兼容`() {
        // 50k used + 20k live, 10% reserve of 100k = 10k -> 30k remaining, allowed.
        assertTrue(toolTurnBudgetAllowsTools(windowTokens = 100_000, usedTokens = 50_000, liveToolHistoryTokens = 20_000))
        // 85k + 5k leaves exactly the 10k reserve -> tools withheld.
        assertFalse(toolTurnBudgetAllowsTools(windowTokens = 100_000, usedTokens = 85_000, liveToolHistoryTokens = 5_000))
        assertTrue(toolTurnBudgetAllowsTools(windowTokens = 100_000, usedTokens = 84_999, liveToolHistoryTokens = 5_000))
        // Small window: reserve floor is 1024 tokens.
        assertFalse(toolTurnBudgetAllowsTools(windowTokens = 8_000, usedTokens = 6_000, liveToolHistoryTokens = 1_000))
        assertTrue(toolTurnBudgetAllowsTools(windowTokens = 8_000, usedTokens = 6_000, liveToolHistoryTokens = 500))
        // Unknown window keeps the historical allow (host cannot compute a budget).
        assertTrue(toolTurnBudgetAllowsTools(windowTokens = 0, usedTokens = 999_999, liveToolHistoryTokens = 999_999))

        // G14 result cap: plenty of slack keeps the legacy 12k chars; at the
        // reserve it floors at 2k; partial slack shrinks proportionally (2k
        // tokens of slack -> 6k chars); unknown windows stay at 12k.
        assertEquals(12_000, toolTurnBudget(100_000, 50_000, 20_000).resultCharBudget)
        assertEquals(12_000, toolTurnBudget(0, 999_999, 999_999).resultCharBudget)
        assertEquals(2_000, toolTurnBudget(100_000, 85_000, 5_000).resultCharBudget)
        assertEquals(6_000, toolTurnBudget(100_000, 85_000, 3_000).resultCharBudget)

        // G14 round call cap: unknown/healthy -> policy default 4; at the reserve
        // (tools withheld) -> 0; just above -> 1; 6k-char budget -> 3; small window -> 1.
        assertEquals(4, toolTurnBudget(0, 999_999, 999_999).maxToolCallsThisRound)
        assertEquals(4, toolTurnBudget(100_000, 50_000, 20_000).maxToolCallsThisRound)
        assertEquals(0, toolTurnBudget(100_000, 85_000, 5_000).maxToolCallsThisRound)
        assertEquals(1, toolTurnBudget(100_000, 84_999, 5_000).maxToolCallsThisRound)
        assertEquals(3, toolTurnBudget(100_000, 85_000, 3_000).maxToolCallsThisRound)
        assertEquals(1, toolTurnBudget(8_000, 6_000, 500).maxToolCallsThisRound)

        // G14 cumulative turn budget: unknown window keeps no cap (MAX_VALUE);
        // healthy slack -> 24k; at the reserve -> 4k floor; 2k slack -> 12k.
        assertEquals(Int.MAX_VALUE, toolTurnBudget(0, 999_999, 999_999).turnResultCharBudget)
        assertEquals(24_000, toolTurnBudget(100_000, 50_000, 20_000).turnResultCharBudget)
        assertEquals(4_000, toolTurnBudget(100_000, 85_000, 5_000).turnResultCharBudget)
        assertEquals(12_000, toolTurnBudget(100_000, 85_000, 3_000).turnResultCharBudget)
        assertEquals(4_000, toolTurnBudget(8_000, 6_000, 500).turnResultCharBudget)

        // G14 history compaction: unknown window never compacts; live > remaining/2
        // (or 2048 floor) compacts older results, keeping 2 newest and trimming old
        // ones to resultCharBudget/4 (300..1200). Even withheld tools compact a
        // still-oversized live history.
        assertFalse(toolTurnBudget(0, 999_999, 999_999).compactToolHistory)
        assertTrue(toolTurnBudget(100_000, 50_000, 20_000).compactToolHistory)
        assertEquals(2, toolTurnBudget(100_000, 50_000, 20_000).keepRecentToolResults)
        assertEquals(1_200, toolTurnBudget(100_000, 50_000, 20_000).oldToolResultCharLimit)
        assertFalse(toolTurnBudget(100_000, 85_000, 5_000).compactToolHistory)
        assertEquals(500, toolTurnBudget(100_000, 85_000, 5_000).oldToolResultCharLimit)
        assertFalse(toolTurnBudget(100_000, 85_000, 3_000).compactToolHistory)
        assertTrue(toolTurnBudget(100_000, 120_000, 5_000).compactToolHistory)
        assertFalse(toolTurnBudget(8_000, 6_000, 500).compactToolHistory)
    }

    @Test
    fun `G11 显式生图与原生直连共用同一契约准入规则`() {
        val geminiSettings = settings(ProviderKind.CUSTOM, "gemini-2.5-flash-image")
        val geminiRoute = StoredSettings(
            providerId = "CUSTOM", baseUrl = "https://gateway.example/v1",
            modelId = "gemini-2.5-flash-image", apiKey = "sk-test",
            imageGenApi = ImageGenConfig(nativeResponsesEnabled = true),
        )
        // Contract allows + native Gemini route -> explicit mode and native direct allowed.
        val allowed = imageAdmissionPlan(geminiSettings, geminiRoute, ApiStyle.ANTHROPIC, imageGenerationAllowed = true)
        assertTrue(allowed.allowExplicit)
        assertTrue(allowed.allowNativeDirect)
        assertTrue(allowed.contractAllowed)
        assertEquals("ok", allowed.reason)
        // Frozen contract denies image_generation -> explicit and native direct are both denied
        // (old G11: native direct bypassed the snapshot).
        val denied = imageAdmissionPlan(geminiSettings, geminiRoute, ApiStyle.ANTHROPIC, imageGenerationAllowed = false)
        assertFalse(denied.allowExplicit)
        assertFalse(denied.allowNativeDirect)
        assertFalse(denied.allowAutoTool)
        assertEquals("contract_denied", denied.reason)
        val imageIntent = TurnIntentContext("帮我生成一张图片", false, false)
        assertTrue(resolveTurnToolPolicyPlan(geminiSettings, geminiRoute, ApiStyle.ANTHROPIC, imageIntent).nativeGeminiTurn)
        assertFalse(
            resolveTurnToolPolicyPlan(
                geminiSettings, geminiRoute, ApiStyle.ANTHROPIC,
                TurnIntentContext("帮我生成一张图片", false, false, imageGenerationAllowed = false),
            ).nativeGeminiTurn,
        )
        // Dedicated image API: explicit allowed, native direct not applicable.
        val explicitRoute = StoredSettings(
            providerId = "DEEPSEEK", baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-chat", apiKey = "sk-test",
            imageGenApi = ImageGenConfig(enabled = true, modelId = "image-model"),
        )
        val explicit = imageAdmissionPlan(
            settings(ProviderKind.DEEPSEEK, "deepseek-chat"), explicitRoute, ApiStyle.ANTHROPIC,
            imageGenerationAllowed = true,
        )
        assertTrue(explicit.allowExplicit)
        assertFalse(explicit.allowNativeDirect)
        // No image route configured: route_unavailable even when the contract allows.
        val noRoute = StoredSettings(
            providerId = "DEEPSEEK", baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-chat", apiKey = "sk-test",
        )
        val unavailable = imageAdmissionPlan(
            settings(ProviderKind.DEEPSEEK, "deepseek-chat"), noRoute, ApiStyle.ANTHROPIC,
            imageGenerationAllowed = true,
        )
        assertFalse(unavailable.allowExplicit)
        assertEquals("route_unavailable", unavailable.reason)
    }
}
