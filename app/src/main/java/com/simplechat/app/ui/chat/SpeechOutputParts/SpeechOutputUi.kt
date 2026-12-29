package com.simplechat.app.ui.chat

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.simplechat.app.net.DeepSeekTts
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * 读系统里可用的音色。
 *
 * 必须**临时起一个 TTS 引擎**：`Voice` 列表只能从引擎实例上拿，没有静态查询接口。
 * 拿完立刻 `shutdown()` —— 设置页只是来列个清单，不该常驻第二个引擎。
 * 引擎起不来（设备没有 TTS 服务）返回空列表，界面据此给出"装一个 TTS 引擎"的提示。
 */
internal suspend fun loadSpeechVoices(context: Context): List<SpeechVoice> = withContext(Dispatchers.Main) {
    suspendCancellableCoroutine { continuation ->
        var engineRef: TextToSpeech? = null
        var resumed = false
        val engine = TextToSpeech(context) { status ->
            val voices = if (status == TextToSpeech.SUCCESS) engineRef?.voices.orEmpty() else emptySet()
            if (!resumed) {
                resumed = true
                continuation.resume(describeVoices(voices))
            }
            runCatching { engineRef?.shutdown() }
        }
        engineRef = engine
        continuation.invokeOnCancellation { runCatching { engine.shutdown() } }
    }
}

/**
 * 朗读控制器。
 *
 * @param voiceName 用户选的音色（空 = 系统默认）。
 * @param officialConfig 官方 TTS 的接入参数；null = 当前服务商不支持官方朗读。
 *
 * 换音色/换服务商后立即生效，正在念的那一句不会被打断 —— 换音色不该像"点了停止"。
 */
@Composable
fun rememberSpeechOutput(
    voiceName: String = "",
    officialConfig: DeepSeekTts.Config? = null,
    thirdPartyConfig: com.simplechat.app.data.VoiceApiConfig? = null,
    chatKey: String = "",
    chatBaseUrl: String = "",
): SpeechOutputController {
    val context = LocalContext.current
    // 与语音输入同一个道理：TTS 引擎会持有 Context，别把 Activity 留在地基里
    val appContext = remember(context) { context.applicationContext }
    val controller = remember(appContext) { SpeechOutputController(appContext) }
    DisposableEffect(controller) {
        controller.initialize()
        onDispose { controller.release() }
    }
    LaunchedEffect(controller, voiceName) { controller.applyVoice(voiceName) }
    LaunchedEffect(controller, officialConfig) { controller.applyOfficialConfig(officialConfig) }
    LaunchedEffect(controller, thirdPartyConfig, chatKey, chatBaseUrl) {
        controller.updateThirdParty(thirdPartyConfig, chatKey, chatBaseUrl)
    }
    return controller
}
