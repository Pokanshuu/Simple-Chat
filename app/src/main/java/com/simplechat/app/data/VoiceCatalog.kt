package com.simplechat.app.data

import com.simplechat.core.*
import kotlinx.serialization.Serializable

/**
 * 内置音色目录。
 *
 * 第三方 TTS 的音色在协议里只是一个 id（`Cherry` / `alloy` / `zh-CN-XiaoxiaoNeural`）。
 * 把已知且实测能出声的音色写进 App：选音色变成点选，真正的 id 仍原样发给服务端。
 *
 * 目录数据、显示名与协议名由 Rust `voice_catalog` 拥有；这里只保留不可变 DTO
 * 缓存与薄适配。服务端未授权的音色仍由错误文案原样带出。
 */
@Serializable
data class VoiceEntry(
    /** 发给服务端的音色 id，必须逐字一致。 */
    val id: String,
    /** 用户看到的标题（通常就是 id 本身，便于和文档对上）。 */
    val name: String,
    /** 一句话说明：性别 / 音色气质。 */
    val desc: String,
    /** 列表、朗读页统一用这个串：`Cherry · 女声 · 温柔`。 */
    val label: String,
)

object VoiceCatalog {

    /** 千问 MaaS / DashScope（`qwen3-tts-flash`，实测可用）。 */
    val dashScope: List<VoiceEntry> by lazy { catalog("DASHSCOPE_TTS") }

    /** OpenAI 兼容的 `/v1/audio/speech`（`tts-1` / `tts-1-hd`）。 */
    val openAi: List<VoiceEntry> by lazy { catalog("OPENAI_TTS") }

    /** 当前协议对应的内置清单。 */
    fun builtIn(adapter: String): List<VoiceEntry> =
        if (adapter == VoiceApiConfig.AdapterDashScope) dashScope else openAi

    /** 协议的中文名（界面用）。 */
    fun adapterLabel(adapter: String): String = voiceAdapterLabel(adapter)

    private fun catalog(adapter: String): List<VoiceEntry> =
        runCatching {
            apiProfileJson.decodeFromString<List<VoiceEntry>>(voiceCatalog(adapter))
        }.getOrDefault(emptyList())
}
