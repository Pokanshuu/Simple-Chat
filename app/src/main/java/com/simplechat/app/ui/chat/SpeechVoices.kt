package com.simplechat.app.ui.chat

import android.speech.tts.Voice
import com.simplechat.app.R
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.Res
import com.simplechat.app.data.apiProfileJson
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * 一个可选的朗读音色（系统 TTS 引擎提供的）。
 *
 * 只收**与界面语言同语言**的音色：用户让模型念的正文多半就是界面语言，
 * 把几十种语言全列出来只会让选择变难。引擎里一个匹配的都没有时退回全量列表。
 */
@Serializable
internal data class SpeechVoice(
    /** 引擎里的机器标识，落库用它。 */
    val name: String,
    /** 给人看的名字（地区 + 是否需联网）。 */
    val label: String,
    /** 是否依赖网络合成（离线音色更稳、更快）。 */
    val needsNetwork: Boolean,
)

@Serializable
private data class VoiceListingRequest(
    val wantedLanguage: String,
    val onlineLabel: String,
    val voices: List<VoiceListingInput>,
)

@Serializable
private data class VoiceListingInput(
    val name: String,
    val language: String,
    val place: String,
    val network: Boolean,
)

/**
 * 音色 → 展示用的清单。平台只提供原始 `Voice` 与本地化文案；语言筛选（无匹配回落
 * 全量）、离线优先与 label→name 排序、同名补机器标识由 Rust `speech_voices` 拥有。
 */
internal fun describeVoices(voices: Collection<Voice>): List<SpeechVoice> {
    if (voices.isEmpty()) return emptyList()
    val cjk = Res.bool(R.bool.ui_is_cjk)
    val displayLocale = if (cjk) Locale.SIMPLIFIED_CHINESE else Locale.getDefault()
    val wantedLanguage = if (cjk) "zh" else Locale.getDefault().language
    val online = Res.get(R.string.tts_voice_online)
    val request = VoiceListingRequest(
        wantedLanguage = wantedLanguage,
        onlineLabel = online,
        voices = voices.map { voice ->
            VoiceListingInput(
                name = voice.name,
                language = voice.locale.language,
                place = voice.locale.getDisplayName(displayLocale).ifBlank { voice.locale.toLanguageTag() },
                network = voice.isNetworkConnectionRequired,
            )
        },
    )
    return runCatching {
        apiProfileJson.decodeFromString<List<SpeechVoice>>(
            NativeCore.voiceDescribe(apiProfileJson.encodeToString(request)),
        )
    }.getOrDefault(emptyList())
}
