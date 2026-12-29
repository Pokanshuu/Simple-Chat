package com.simplechat.app.ui.chat

import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import com.simplechat.app.R
import com.simplechat.app.data.ApiKey
import com.simplechat.app.data.Res
import com.simplechat.app.net.DeepSeekTts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 官方通道：逐块合成、边下边播。
 *
 * 主要逻辑在 IO 线程（网络读取 + `AudioTrack.write` 都是阻塞调用），
 * 状态切回主线程 —— Compose 的状态读写在后台线程虽然也能工作，
 * 但"在哪个线程改的"这种事不要靠运气。

 */
internal fun SpeechOutputController.speakOfficial(id: String, text: String, voiceId: String) {
    val generation = playbackGeneration
    val config = officialConfig
    if (config == null) {
        error = Res.get(R.string.tts_official_unavailable)
        return
    }
    // 与对话请求同一条底线：Key 里混进非 ASCII 时 OkHttp 只会报一个码点，
    // 在这里提前说清楚（见 ApiKey）
    if (!ApiKey.isHeaderSafe(config.apiKey)) {
        error = Res.get(R.string.error_api_key_chars)
        return
    }
    val chunks = DeepSeekTts.splitForSpeech(text)
    if (chunks.isEmpty()) {
        error = Res.get(R.string.tts_empty)
        return
    }
    error = null
    stopRequested = false
    officialJob?.cancel()
    speakingId = id
    officialJob = scope.launch {
        var failure: String? = null
        withContext(Dispatchers.IO) {
            var track: AudioTrack? = null
            try {
                // 用 val 接住再给 var：`track.write` 在 lambda 里，对捕获的可变局部变量
                // 无法智能转换（编译期拿不到非空证明）
                val created = createAudioTrack()
                track = created
                if (generation != playbackGeneration || stopRequested) throw CancellationException("tts stopped")
                audioTrack = created
                /*
                 * ★ **先攒够一段，再 `play()`。**
                 *
                 * 以前是建完轨道**立刻** `play()`，然后才去发请求。第一次朗读时
                 * 这条请求要走 TLS 握手 + 服务端起合成，头一块音频往往 1 秒以上才到
                 * （真机 logcat：`start()` 之后 1.2 秒才出现
                 * `restartIfDisabled(2225): releaseBuffer() track ... disabled due to
                 * previous underrun, restarting`）。空轨道在 `play()` 里等数据就是
                 * **欠载**；这次真机（HyperOS / 高通）在欠载恢复的那一刻把数据通路
                 * 重新拉起来，用户听到的就是"炸麦雪花杂音"。
                 *
                 * 第二次朗读之所以正常，是因为连接已经热了、头一块音频在几百毫秒内
                 * 就到了，赶在缓冲耗尽之前 —— 这也解释了"只有第一次放会炸"。
                 *
                 * 所以改成：先往轨道里写够 [PreRollBytes]，再 `play()`。
                 * `AudioTrack` 的文档也建议 MODE_STREAM 先 prime 再 play。
                 */
                val gate = PcmPlaybackGate(
                    preRollBytes = preRollBytesFor(bufferBytesOf(created)),
                    start = {
                        if (generation != playbackGeneration || stopRequested) throw CancellationException("tts stopped")
                        created.play()
                    },
                    writeAll = { buffer, offset, length ->
                        if (generation != playbackGeneration || stopRequested) throw CancellationException("tts stopped")
                        writeFully(created, buffer, offset, length)
                    },
                )
                val writer = PcmWriter { buffer, offset, length -> gate.write(buffer, offset, length) }
                val createdAt = SystemClock.elapsedRealtime()
                var firstPcmAt = 0L
                for (chunk in chunks) {
                    if (generation != playbackGeneration || stopRequested) break
                    DeepSeekTts.streamPcm(config, chunk, voiceId) { bytes, length ->
                        // 回调在 IO 线程、且是阻塞写的：这里检查停止标记，
                        // 用户点「停止」后下一次回调就会抛出去，不会把整段读完
                        if (generation != playbackGeneration || stopRequested) throw CancellationException("tts stopped")
                        if (firstPcmAt == 0L) firstPcmAt = SystemClock.elapsedRealtime()
                        writer.write(bytes, length)
                    }
                }
                // 短句可能连预滚量都凑不满：流结束时把剩下的放出来，别憋着不响。
                // 用户按了停止就不该再开嗓（否则停了还会冒出一截声音）。
                if (generation == playbackGeneration && !stopRequested) {
                    gate.finish()
                    /*
                     * ★ **写完不等于播完。**
                     *
                     * `AudioTrack.write` 只是把数据塞进缓冲（这里整整 1 秒 / 48000 字节），
                     * `finally` 里紧接着 `pause()` + `flush()` + `release()` 会把还没播出去的
                     * 尾巴一起丢掉 —— 用户听到的就是"最后几个字读不到"。
                     * 所以在收尾之前等播放头追上已写入的帧数（见 [awaitPlaybackEnd]）。
                     */
                    awaitPlaybackEnd(
                        track = created,
                        writtenFrames = writer.bytesWritten / DeepSeekTts.BYTES_PER_FRAME,
                        shouldStop = { stopRequested },
                    )
                }
                logPlayback(created, createdAt, firstPcmAt)
            } catch (cancelled: CancellationException) {
                // 用户停止 / 被新的朗读顶掉：不是错误
            } catch (t: Throwable) {
                failure = officialErrorText(t)
                Log.w(TtsLogTag, "官方朗读失败", t)
            } finally {
                if (audioTrack === track) audioTrack = null
                runCatching { track?.pause() }
                runCatching { track?.flush() }
                runCatching { track?.release() }
            }
        }
        if (generation == playbackGeneration) {
            if (speakingId == id) speakingId = null
            failure?.let { error = it }
        }
    }
}
// ── 第三方 TTS（千问 MaaS / OpenAI 兼容）───────────────

/**
 * 第三方通道：整段合成 → 落临时文件 → MediaPlayer 播放。
 *
 * 与官方通道（流式 PCM + AudioTrack）的区别：
 * - 第三方返回的是**完整音频文件**（wav/mp3），不是裸 PCM；
 * - 所以用 MediaPlayer 省去自己解 wav 头 / 处理采样率的麻烦，
 *   代价是首包延迟更高（要等合成完）。文字朗读场景可以接受。
 *
 * 停止：`stopPlayback` 会 `release()` 播放器并删临时文件；这里每次
 * 播放前都用新的 [playbackGeneration] 校验，避免"停了又响"。
 */
internal fun SpeechOutputController.speakThirdParty(
    id: String,
    text: String,
    config: com.simplechat.app.data.VoiceApiConfig,
    voiceName: String,
) {
    val generation = playbackGeneration
    error = null
    speakingId = id
    thirdPartyJob?.cancel()
    thirdPartyJob = scope.launch {
        val result = withContext(Dispatchers.IO) {
            com.simplechat.app.data.VoiceTtsClient.synthesize(
                config = config,
                chatKey = thirdPartyChatKey,
                chatBaseUrl = thirdPartyChatBaseUrl,
                text = text,
                voiceName = voiceName,
            )
        }
        if (generation != playbackGeneration) return@launch
        when (result) {
            is com.simplechat.app.data.VoiceTtsClient.Result.Failed -> {
                com.simplechat.app.data.Diagnostics.log("TTS", "synth failed reason=${result.reason}")
                speakingId = null
                error = result.reason
            }
            is com.simplechat.app.data.VoiceTtsClient.Result.Ok -> {
                val file = runCatching {
                    java.io.File(context.cacheDir, "tts-${java.util.UUID.randomUUID()}.wav")
                }.getOrNull()
                if (file == null) {
                    speakingId = null
                    error = Res.get(R.string.tts_failed)
                    return@launch
                }
                thirdPartyAudioFile = file
                runCatching {
                    file.writeBytes(result.bytes)
                    val player = android.media.MediaPlayer()
                    mediaPlayer = player
                    player.setDataSource(file.absolutePath)
                    player.setOnCompletionListener {
                        if (generation == playbackGeneration) {
                            speakingId = null
                            releaseThirdPartyAudio()
                        }
                    }
                    player.setOnErrorListener { _, _, _ ->
                        if (generation == playbackGeneration) {
                            speakingId = null
                            error = Res.get(R.string.tts_failed)
                            releaseThirdPartyAudio()
                        }
                        true
                    }
                    player.setOnPreparedListener {
                        if (generation == playbackGeneration && mediaPlayer === player) {
                            runCatching { player.start() }.onFailure {
                                speakingId = null
                                error = Res.get(R.string.tts_failed)
                                releaseThirdPartyAudio()
                            }
                        }
                    }
                    player.prepareAsync()
                }.onFailure {
                    speakingId = null
                    error = Res.get(R.string.tts_failed)
                    releaseThirdPartyAudio()
                }
            }
        }
    }
}
