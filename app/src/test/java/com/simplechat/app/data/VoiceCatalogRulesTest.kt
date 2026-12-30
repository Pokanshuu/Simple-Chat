package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract for Rust `voice_catalog` (Round 221). */
class VoiceCatalogRulesTest {

    @Test
    fun `catalog entries and adapter labels come from Rust`() {
        val dashScope = VoiceCatalog.builtIn(VoiceApiConfig.AdapterDashScope)
        assertEquals(listOf("Cherry", "Ethan", "Nofish", "Jennifer", "Dylan"), dashScope.map { it.id })
        assertEquals("Cherry · 女声 · 温柔", dashScope.first().label)
        assertEquals("女声 · 温柔", dashScope.first().desc)

        val openAi = VoiceCatalog.builtIn(VoiceApiConfig.AdapterCustomOpenAi)
        assertEquals(listOf("alloy", "echo", "fable", "onyx", "nova", "shimmer"), openAi.map { it.id })
        assertEquals("shimmer · 女声 · 柔和", openAi.last().label)

        assertEquals("千问 MaaS（DashScope）", VoiceCatalog.adapterLabel(VoiceApiConfig.AdapterDashScope))
        assertEquals("OpenAI 兼容（/v1/audio/speech）", VoiceCatalog.adapterLabel(VoiceApiConfig.AdapterOpenAi))
        assertEquals("OpenAI 兼容（/v1/audio/speech）", VoiceCatalog.adapterLabel("CUSTOM_OPENAI"))
    }

    @Test
    fun `qwen preset wires endpoint model catalog and labels`() {
        val preset = VoiceApiConfig.qwenDashScopePreset()
        assertTrue(preset.enabled)
        assertEquals("https://maas.qianwenaiapi.com", preset.baseUrl)
        assertTrue(preset.reuseChatKey)
        assertEquals(VoiceApiConfig.AdapterDashScope, preset.adapter)
        assertEquals("qwen3-tts-flash", preset.model)
        assertEquals(VoiceCatalog.dashScope.map { it.id }, preset.customVoices)
        assertEquals(
            VoiceCatalog.dashScope.associate { it.id to it.label },
            preset.voiceLabels,
        )
        assertEquals("", preset.apiKeyEncrypted)
        assertTrue(preset.voices.isEmpty())
    }

    @Test
    fun `label lookup prefers user label then adapter catalog then raw id`() {
        val config = VoiceApiConfig(
            adapter = VoiceApiConfig.AdapterDashScope,
            voiceLabels = mapOf(
                "mine" to "我的音色",
                "Cherry" to "   ",
                "orphan" to "旧名字",
                "alloy" to "合金",
            ),
        )
        assertEquals("我的音色", config.labelOf("mine"))
        assertEquals("Cherry · 女声 · 温柔", config.labelOf("Cherry"))
        assertEquals("合金", config.labelOf("alloy"))
        assertEquals("echo", config.labelOf("echo"))
        assertEquals("cloned-voice", config.labelOf("cloned-voice"))

        val openAi = config.copy(adapter = VoiceApiConfig.AdapterOpenAi, voiceLabels = emptyMap())
        assertEquals("echo · 男声 · 清亮", openAi.labelOf("echo"))
        assertEquals("alloy · 中性 · 百搭", openAi.labelOf("alloy"))
        assertEquals("Cherry", openAi.labelOf("Cherry"))
    }

    @Test
    fun `adding built in voices preserves custom order and user labels`() {
        val config = VoiceApiConfig(
            adapter = VoiceApiConfig.AdapterDashScope,
            voices = listOf("Ethan", "Cherry"),
            customVoices = listOf("mine", "Ethan", "mine"),
            voiceLabels = mapOf(
                "mine" to "我的音色",
                "Cherry" to "我的 Cherry",
                "Dylan" to "已有 Dylan",
                "orphan" to "保留",
            ),
        )
        val merged = VoiceApiConfig.withBuiltInVoices(config)

        assertEquals(listOf("mine", "Ethan", "Nofish", "Jennifer", "Dylan"), merged.customVoices)
        assertEquals(listOf("Ethan", "Cherry"), merged.voices)
        assertEquals(listOf("Ethan", "Cherry", "mine", "Nofish", "Jennifer", "Dylan"), merged.allVoices)
        assertEquals("我的音色", merged.voiceLabels["mine"])
        assertEquals("我的 Cherry", merged.voiceLabels["Cherry"])
        assertEquals("已有 Dylan", merged.voiceLabels["Dylan"])
        assertEquals("Nofish · 女声 · 活泼", merged.voiceLabels["Nofish"])
        assertEquals("保留", merged.voiceLabels["orphan"])
        assertFalse("Ethan" in merged.voiceLabels)
        // The source config is not mutated.
        assertEquals(listOf("mine", "Ethan", "mine"), config.customVoices)
        assertEquals(4, config.voiceLabels.size)
    }

    @Test
    fun `non dashscope adapters add the openai catalog`() {
        val merged = VoiceApiConfig.withBuiltInVoices(
            VoiceApiConfig(adapter = VoiceApiConfig.AdapterCustomOpenAi),
        )
        assertEquals(
            listOf("alloy", "echo", "fable", "onyx", "nova", "shimmer"),
            merged.customVoices,
        )
        assertEquals("alloy · 中性 · 百搭", merged.voiceLabels["alloy"])
        assertEquals("shimmer · 女声 · 柔和", merged.voiceLabels["shimmer"])
    }
}
