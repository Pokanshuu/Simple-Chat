package com.simplechat.app.ui.chat

import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ProviderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「禁止英文思考」开关：默认不改提示词，开启后在末尾追加硬性禁令。 */
class BanEnglishThinkingTest {
    private fun settings(
        banEnglishThinking: Boolean = false,
        systemPrompt: String = "",
        enabledPresetIds: List<String> = emptyList(),
    ) = ConversationSettings(
        model = ModelCatalog.find(ProviderKind.DEEPSEEK, ProviderKind.DEEPSEEK.defaultModel),
        systemPrompt = systemPrompt,
        enabledPresetIds = enabledPresetIds,
        banEnglishThinking = banEnglishThinking,
    )

    @Test
    fun `default keeps system prompt unchanged`() {
        assertFalse(settings().banEnglishThinking)
        assertEquals("", settings().composedSystemPrompt(emptyList()))
    }

    @Test
    fun `enabled appends prohibition after presets and conversation prompt`() {
        val preset = Preset("p", "P", "预设内容")
        val banPrompt = systemPresetPlan(settings(banEnglishThinking = true), emptyList()).banEnglishPrompt
        val composed = settings(
            banEnglishThinking = true,
            systemPrompt = "会话补充",
            enabledPresetIds = listOf("p"),
        ).composedSystemPrompt(listOf(preset))
        assertEquals(
            listOf("预设内容", "会话补充", banPrompt).joinToString("\n\n"),
            composed,
        )
        assertTrue(composed.startsWith("预设内容\n\n会话补充\n\n"))
        assertTrue(composed.contains("严禁使用英文进行任何内部思考"))
        assertEquals(134, banPrompt.length)
        // 只禁内部思考，不把最终回复语言也锁成中文
        assertFalse(banPrompt.contains("最终回复"))
        assertFalse(banPrompt.contains("请使用中文"))
    }

    @Test
    fun `disabled with presets does not include prohibition`() {
        val composed = settings(enabledPresetIds = listOf("p"))
            .composedSystemPrompt(listOf(Preset("p", "P", "预设内容")))
        assertEquals("预设内容", composed)
        assertFalse(composed.contains("严禁使用英文"))
    }
}
