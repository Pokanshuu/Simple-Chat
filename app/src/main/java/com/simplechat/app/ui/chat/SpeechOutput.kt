package com.simplechat.app.ui.chat

import android.content.Context
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.R
import com.simplechat.app.data.Res
import com.simplechat.app.net.DeepSeekTts
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 朗读（TTS）。两条通道：
 *
 * 1. **系统 TTS 引擎**：不需要权限、不额外计费，音色取决于设备装了哪个引擎；
 * 2. **DeepSeek 官方 TTS**（`POST /v1/tools/tts`，音色 `stella` / `tide`）：
 *    音色明显更好，但只在官方服务商（`api.deepseek.com` + 已填 Key）上可用。
 *    官方返回的是**裸 PCM**（16 bit / 单声道 / 24 kHz），这里用 `AudioTrack`
 *    边收边播 —— 几千字的回复不需要先攒成一个 `ByteArray`。
 *
 * 选哪条由**音色名**决定：`deepseek:` 前缀走官方，其余走系统（见 [speak]）。
 *
 * ### 只念正文，不念代码块与表格
 *
 * 与官方一致：代码块逐字符念出来毫无意义。这里在 [prepareForSpeech] 里剥掉
 * 围栏代码块、行内代码、表格行与链接语法 —— **纯文本替换，不改动消息本身**。
 * 官方通道把这份纯文本发过去，同时再带 `filter_markdown = true`（双保险）。
 */
class SpeechOutputController(internal val context: Context) {

    /** 正在朗读哪条消息；null 表示没在念。 */
    var speakingId by mutableStateOf<String?>(null)
        internal set

    /** 引擎就绪与否。没就绪时按钮点了只会弹一句提示。 */
    var ready by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        internal set

    /** 正在念试听样例（设置页据此把「试听」换成「停止」）。 */
    val previewing: Boolean get() = speakingId == PreviewUtteranceId

    /**
     * 正在试听的是哪一个音色；null = 没在试听。
     *
     * 试听态由 [speakingId] 承载，音色只是"这一次试听用的谁"。所以这里用
     * 派生值而不是独立字段：`speakingId` 一被清掉（播完 / 停止 / 失败），
     * 这里自动变 null，不会出现"音乐停了、按钮还显示成停止"的错位。
     */
    val previewingVoice: String? get() = if (previewing) lastPreviewVoice else null
    private var lastPreviewVoice: String? = null

    private var engine: TextToSpeech? = null
    private var pending: Pair<String, String>? = null
    private var utteranceId: String? = null
    @Volatile internal var playbackGeneration = 0L

    /** 官方 TTS 的接入参数；null = 当前服务商不支持（界面会隐藏朗读键）。 */
    internal var officialConfig: DeepSeekTts.Config? = null

    /**
     * 第三方声音模型配置；null / 未启用 = 不走第三方通道。
     * 由设置流推送过来（见 `ChatScreen` 调用 `updateThirdParty`）。
     */
    internal var thirdPartyConfig: com.simplechat.app.data.VoiceApiConfig? = null
    internal var thirdPartyChatKey: String = ""
    internal var thirdPartyChatBaseUrl: String = ""

    /** 第三方通道的播放器（wav/mp3 都交给 MediaPlayer 解）。 */
    internal var mediaPlayer: android.media.MediaPlayer? = null
    internal var thirdPartyAudioFile: java.io.File? = null
    internal var thirdPartyJob: Job? = null

    fun updateThirdParty(
        config: com.simplechat.app.data.VoiceApiConfig?,
        chatKey: String,
        chatBaseUrl: String,
    ) {
        thirdPartyConfig = config
        thirdPartyChatKey = chatKey
        thirdPartyChatBaseUrl = chatBaseUrl
    }

    /** 这个音色属于第三方通道时返回配置，否则 null。 */
    private fun thirdPartyVoice(
        config: com.simplechat.app.data.VoiceApiConfig?,
        voiceName: String,
    ): com.simplechat.app.data.VoiceApiConfig? {
        if (config == null || !config.enabled) return null
        if (voiceName.isBlank()) return null
        return config.takeIf { voiceName in it.allVoices }
    }

    /** 官方朗读任务与它自己的作用域（控制器不是 ViewModel，自己管生命周期）。 */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal var officialJob: Job? = null
    internal var audioTrack: AudioTrack? = null

    /**
     * 用户点了停止。
     *
     * 用标记而不是只 `cancel()` 协程：`AudioTrack.write` 与 `InputStream.read`
     * 都是**阻塞调用**，取消协程不会立刻打断它们；下一次回调检查这个标记就能退出。
     */
    @Volatile
    internal var stopRequested = false

    /**
     * 引擎**起不来**（设备没装 TTS / 引擎被禁用）。
     *
     * 单独一个标记而不是直接写 `error`：初始化在页面一进来就发生了，若那时就报错，
     * 用户一打开对话就会看到一条跟自己操作无关的提示。等到他真去点朗读时再报。
     */
    private var initFailed = false

    /** 用户选中的音色名（空 = 跟随系统默认，按界面语言挑）。 */
    private var preferredVoice: String = ""

    fun initialize() {
        if (engine != null) return
        engine = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) {
                /*
                 * 引擎起不来时**只记标记**，不立刻报错（见 [initFailed]）：
                 * 用户可能根本不会用到朗读，不该一进对话就被一条提示打扰。
                 * 若他刚才已经点了朗读（pending 非空），那这会儿才该告诉他为什么没声。
                 */
                initFailed = true
                if (pending != null) {
                    pending = null
                    speakingId = null
                    error = Res.get(R.string.tts_unavailable)
                }
                return@TextToSpeech
            }
            initFailed = false
            /*
             * ⚠️ **绝不能 `engine.voice = null`。**
             *
             * Android 15 的 `TextToSpeech.setVoice(Voice)` 实现里没有空值检查
             * （`lambda$setVoice$13` 直接 `voice.getName()`），传 null 会在引擎
             * 初始化回调里抛 NPE —— 而这条回调在主线程上，进程当场崩溃。
             * 真机崩溃栈：`TextToSpeech.setVoice` → `pu2.onInit`。
             *
             * "回到系统默认音色"的唯一正确做法是设 `language`，让引擎自己挑默认。
             */
            engine?.language = preferredLocale()
            applyVoice(preferredVoice)
            engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    scope.launch {
                        if (utteranceId == this@SpeechOutputController.utteranceId) speakingId = null
                    }
                }

                @Deprecated("旧接口，仍需实现")
                override fun onError(utteranceId: String?) {
                    scope.launch {
                        if (isCurrentUtterance(utteranceId)) {
                            speakingId = null
                            error = Res.get(R.string.tts_failed)
                        }
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    scope.launch { if (isCurrentUtterance(utteranceId)) {
                        speakingId = null
                        error = Res.get(R.string.tts_failed)
                    } }
                }
            })
            pending?.let { (id, text) -> pending = null; speak(id, text) }
        }
    }

    /**
     * 应用音色偏好。空串 = 系统默认；找不到同名音色（引擎换了 / 音色被删了）也退回默认。
     *
     * 在引擎就绪前调用是安全的：偏好先记下来，初始化回调里会再调一次。
     */
    fun applyVoice(name: String) {
        preferredVoice = name
        val tts = engine ?: return
        if (!ready) return
        val wanted = name.takeIf { it.isNotBlank() && !DeepSeekTts.isOfficialVoice(it) }
        val voice = wanted?.let { name ->
            // 引擎换过 / 音色被删了：`voices` 里找不到就是"回默认"，不抛
            runCatching { tts.voices?.firstOrNull { it.name == name } }.getOrNull()
        }
        if (voice != null) {
            /*
             * setVoice 在个别引擎 / 系统版本上会抛（数据被删、引擎自相矛盾）；
             * 一个坏音色不值得让整个 App 崩掉 —— 退回默认语言继续念。
             */
            runCatching { tts.voice = voice }
                .onFailure { runCatching { tts.language = preferredLocale() } }
        } else {
            // 回默认：**只能设 language**，不能设 voice = null（见 initialize 的说明）
            runCatching { tts.language = preferredLocale() }
        }
    }

    /**
     * 应用官方 TTS 的接入参数（null = 当前服务商不支持官方朗读）。
     *
     * 只有"服务商 = DeepSeek 官方 + Key 已填"时界面才会列官方音色；这里再兜一层：
     * 配置为空时，即便音色名还是 `deepseek:*` 也不会去发请求（界面会隐藏朗读键）。
     */
    fun applyOfficialConfig(config: DeepSeekTts.Config?) {
        officialConfig = config
    }

    /** 念 / 停止念同一条消息。 */
    fun toggle(id: String, raw: String) {
        if (speakingId == id) {
            stop()
            return
        }
        speak(id, raw)
    }

    /** Start reading a completed reply without toggle semantics. */
    fun read(id: String, raw: String) { speak(id, raw) }

    private fun isCurrentUtterance(id: String?): Boolean =
        utteranceId?.let { id == it || id?.startsWith("$it-") == true } == true

    /**
     * 试听（设置页用）：临时切换到 [voiceName] 念一段样例。
     *
     * 刻意**不落库** —— 试听只是"听听看"，最后选哪个由用户点「确定」那一下决定。
     */
    fun preview(text: String, voiceName: String) {
        applyVoice(voiceName)
        lastPreviewVoice = voiceName
        speak(PreviewUtteranceId, text)
    }

    private fun speak(id: String, raw: String) {
        val text = prepareForSpeech(raw)
        if (text.isBlank()) {
            error = Res.get(R.string.tts_empty)
            return
        }
        /*
         * ★ **每次开口之前，先停掉所有正在播的东西。**
         *
         * 两个 `AudioTrack` 同时播同一段 PCM 会混成"炸麦雪花音"——
         * 真机反馈过"试听还好好的，一读正文就炸麦"。触发路径有两条：
         * 1. 设置页的试听还没播完就回到对话页点朗读（两个控制器、两条轨道）；
         * 2. 正在念 A 时点了 B 的朗读（同一个控制器里，`toggle` 只在**同一条**上
         *    才会先停，换了目标就直接 `speak`）。
         * 所以这里统一收口：先停旧，再开新。
         */
        stopPlayback(clearSpeaking = true)
        ActiveController?.takeIf { it !== this }?.stop()
        ActiveController = this
        /*
         * 第三方音色优先：它是有意配置的（用户选了具体音色），
         * 不该被"官方音色恰好有空"或系统引擎抢走。
         */
        thirdPartyVoice(thirdPartyConfig, preferredVoice)?.let { config ->
            com.simplechat.app.data.Diagnostics.log(
                "TTS",
                "third-party voice=$preferredVoice adapter=${config.adapter} enabled=${config.enabled}",
            )
            speakThirdParty(id, text, config, preferredVoice)
            return
        }
        com.simplechat.app.data.Diagnostics.log(
            "TTS",
            "fallback system voice='$preferredVoice' cfg=${thirdPartyConfig?.let { "on/${it.allVoices.size}" } ?: "off"}",
        )
        // 官方音色：只有当配置在的时候才走官方通道；不在时界面根本不该显示朗读键
        // （见 `showReadAloud`），真走到了这里也只是给一句提示，不发请求。
        val voiceId = DeepSeekTts.voiceIdOf(preferredVoice)
        if (voiceId != null) {
            speakOfficial(id, text, voiceId)
            return
        }
        val tts = engine
        if (tts == null || !ready) {
            if (initFailed) {
                // 引擎压根起不来：直接说清楚，别让按钮变成"点了没反应"
                pending = null
                error = Res.get(R.string.tts_unavailable)
                return
            }
            // 引擎还在初始化：先记下来，就绪后自动开口，不让用户再点一次
            pending = id to raw
            speakingId = id
            initialize()
            return
        }
        error = null
        speakingId = id
        val token = UUID.randomUUID().toString()
        utteranceId = token
        val chunks = speechTextChunks(text, TextToSpeech.getMaxSpeechInputLength())
        val failed = try {
            chunks.withIndex().any { (index, chunk) ->
                val chunkId = if (index == chunks.lastIndex) token else "$token-$index"
                tts.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, Bundle(), chunkId) != TextToSpeech.SUCCESS
            }
        } catch (_: Exception) { true }
        if (failed) {
            runCatching { tts.stop() }
            speakingId = null
            error = Res.get(R.string.tts_failed)
        }
    }

    fun stop() {
        stopPlayback(clearSpeaking = true)
        if (ActiveController === this) ActiveController = null
    }

    /**
     * 停掉当前播放（官方 PCM 与系统 TTS 都停）。
     *
     * 不碰 [error]：调用方可能正要写新的错误。
     */
    private fun stopPlayback(clearSpeaking: Boolean) {
        ++playbackGeneration
        pending = null
        utteranceId = null
        stopRequested = true
        officialJob?.cancel()
        officialJob = null
        thirdPartyJob?.cancel()
        thirdPartyJob = null
        releaseThirdPartyAudio()
        runCatching { audioTrack?.pause() }
        runCatching { audioTrack?.flush() }
        runCatching { engine?.stop() }
        if (clearSpeaking) speakingId = null
    }

    internal fun releaseThirdPartyAudio() {
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        runCatching { thirdPartyAudioFile?.delete() }
        thirdPartyAudioFile = null
    }

    fun consumeError() {
        error = null
    }

    /**
     * 当前音色**能不能出声**。
     *
     * 界面据此决定要不要显示"朗读"按钮（用户要求：不支持的 API 直接隐藏，而不是
     * 点下去再弹错误）。官方音色只有拿到配置才算可用；系统音色恒为 true ——
     * 引擎缺失那种情况在真的点了之后才提示（不该因为设备没装引擎就藏掉所有入口）。
     */
    fun isReadAloudSupported(voiceName: String): Boolean =
        !DeepSeekTts.isOfficialVoice(voiceName) || officialConfig != null

    fun release() {
        stopPlayback(clearSpeaking = true)
        if (ActiveController === this) ActiveController = null
        runCatching { audioTrack?.stop() }
        runCatching { audioTrack?.release() }
        audioTrack = null
        scope.cancel()
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
        ready = false
        initFailed = false
        speakingId = null
    }

    private companion object {
        const val PreviewUtteranceId = "__preview__"

        /**
         * 当前正在出声的控制器。
         *
         * 设置页的试听与对话页的朗读是**两个控制器**，各自有自己的 `AudioTrack`。
         * 两条轨道同时播同一段语音会混成"炸麦雪花音"；真机反馈过"试听还好好的、
         * 一读正文就炸麦"。开新播放前先停掉这个，跨页面的并发就没了。
         */
        @Volatile
        var ActiveController: SpeechOutputController? = null
    }
}
