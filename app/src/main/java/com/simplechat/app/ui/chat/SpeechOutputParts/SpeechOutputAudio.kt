package com.simplechat.app.ui.chat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import com.simplechat.app.R
import com.simplechat.app.data.Res
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.DeepSeekTts
import com.simplechat.app.net.httpErrorText
import java.io.IOException
import java.util.Locale

/**
 * 等轨道把**缓冲区里剩下的音频**播完。
 *
 * ### 为什么要等
 *
 * `AudioTrack.write` 返回只代表"数据进了缓冲"，不代表"已经播出来"。
 * 轨道缓冲是 1 秒（24 kHz × 2 B），流结束后立刻 `pause()` / `flush()` / `release()`
 * 会把这段还没播的尾巴整段丢掉 —— 真机反馈的"朗读提前截断、最后几个字听不到"
 * 就是这一处（一句话末尾一秒 ≈ 三四个汉字）。
 *
 * ### 判据
 *
 * `playbackHeadPosition` 是"已经播出去的帧数"，让它追上"已经交给轨道的帧数"
 * 就说明缓冲空了。轮询间隔 20ms 足够细（人耳感知不到），也不会把 IO 线程占满。
 *
 * 超时兜底：设备欠载 / 调度异常时不能把 IO 线程永远挂在这里 —— 那时这一秒
 * 本来也播不出来，记一行日志就好。用户按了停止则立即返回（停止就该立刻没声）。
 */
internal fun awaitPlaybackEnd(track: AudioTrack, writtenFrames: Long, shouldStop: () -> Boolean) {
    var played = runCatching { track.playbackHeadPosition.toLong() and UnsignedIntMask }
        .getOrNull() ?: return
    var remaining = pendingPlaybackFrames(writtenFrames, played)
    if (remaining <= 0L) return
    val deadline = SystemClock.elapsedRealtime() + drainBudgetMs(remaining)
    while (SystemClock.elapsedRealtime() < deadline) {
        if (shouldStop()) return
        played = runCatching { track.playbackHeadPosition.toLong() and UnsignedIntMask }
            .getOrNull() ?: return
        remaining = pendingPlaybackFrames(writtenFrames, played)
        if (remaining <= 0L) return
        SystemClock.sleep(PlaybackPollMs)
    }
    Log.w(TtsLogTag, "官方朗读收尾超时：仍有 $remaining 帧（约 ${remaining * 1000 / DeepSeekTts.SAMPLE_RATE}ms）未播完")
}

/**
 * 把 PCM **完整**写进轨道（阻塞写）。
 *
 * 阻塞模式下正常应当一次写满；写不动（轨道被 release / 参数非法）就报错 ——
 * 静默丢字节同样会变成杂音。
 */
internal fun writeFully(track: AudioTrack, buffer: ByteArray, offset: Int, length: Int) {
    var done = 0
    while (done < length) {
        val written = track.write(buffer, offset + done, length - done)
        if (written <= 0) throw IOException("AudioTrack.write returned $written")
        done += written
    }
}

/**
 * 一次朗读的播放诊断（真机排查用，用户看不到）。
 *
 * `AudioTrack.underrunCount` 是判断"炸麦"的硬证据：只要它不是 0，说明数据没跟上播放，
 * 设备端就可能吐出杂音。正常应当是 0 —— 留一行日志，下次真机反馈时不用再猜。
 */
internal fun logPlayback(track: AudioTrack, createdAt: Long, firstPcmAt: Long) {
    val underruns = runCatching { track.underrunCount }.getOrDefault(0)
    val total = SystemClock.elapsedRealtime() - createdAt
    val firstData = if (firstPcmAt == 0L) -1 else firstPcmAt - createdAt
    val detail = "首块 ${firstData}ms / 共 ${total}ms / 缓冲 ${bufferBytesOf(track)}B / 欠载 $underruns 次"
    if (underruns > 0) Log.w(TtsLogTag, "官方朗读播放欠载：$detail") else Log.d(TtsLogTag, "官方朗读播放正常：$detail")
}

/** 24 kHz / 单声道 / 16 bit 的流式播放器。 */
internal fun createAudioTrack(): AudioTrack {
    val minBuffer = AudioTrack.getMinBufferSize(
        DeepSeekTts.SAMPLE_RATE,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    )
    /*
     * 缓冲 1 秒（48000 字节）：跨分块请求的空档（重新建连 + 服务端重新起合成）
     * 也吃得下，不至于每换一块就欠载一次。
     */
    val wanted = DeepSeekTts.SAMPLE_RATE * DeepSeekTts.BYTES_PER_FRAME
    val bufferSize = maxOf(if (minBuffer > 0) minBuffer else 0, wanted)
    return AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(DeepSeekTts.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(bufferSize)
        .build()
}

/**
 * 预滚字节数：攒够这么多才 `play()`（见 [speakOfficial] 的"先攒够再放"）。
 *
 * 必须给缓冲留出**至少一个网络读块**的空余：预滚阶段轨道还没 `play()`，写进去的
 * 数据不会被消费，写超缓冲会直接阻塞到死（`AudioTrack.write` 在阻塞模式下等空间）。
 */
internal fun preRollBytesFor(trackBufferSize: Int): Int =
    minOf(PreRollBytes, trackBufferSize - DeepSeekTts.STREAM_CHUNK_BYTES).coerceAtLeast(0)

/**
 * 轨道缓冲的字节数。
 *
 * compileSdk 37 里 `getBufferSizeInBytes()` 已经没了，只剩帧数版本 —— 单声道
 * 16 bit 每帧 [DeepSeekTts.BYTES_PER_FRAME] 字节，换算回来即可。
 */
internal fun bufferBytesOf(track: AudioTrack): Int =
    runCatching { track.bufferSizeInFrames * DeepSeekTts.BYTES_PER_FRAME }
        .getOrDefault(0)
        .coerceAtLeast(0)

/** 官方通道的失败原因 → 人话（带状态码与原文，便于排查）。 */
internal fun officialErrorText(error: Throwable): String = when (error) {
    is DeepSeekTts.TtsException ->
        // 400 通常是"没有可朗读的文本"（代码/表格被过滤空）或参数问题
        if (error.code == 400) {
            Res.get(R.string.tts_official_empty)
        } else {
            Res.get(R.string.tts_official_failed, httpErrorText(error.code, error.detail))
        }

    is IOException -> Res.get(R.string.tts_official_failed, error.userMessage())
    else -> Res.get(R.string.tts_official_failed, error.message.orEmpty())
}

internal fun preferredLocale(): Locale =
    if (Res.bool(R.bool.ui_is_cjk)) Locale.SIMPLIFIED_CHINESE else Locale.getDefault()

/** 官方朗读的诊断日志 tag（用户看不到，真机排查时要它）。 */
internal const val TtsLogTag = "SimpleChat/Tts"

/**
 * 开嗓前先攒多少字节 = 0.5 秒（24 kHz × 2 B × 0.5）。
 *
 * 真机 logcat 实测：建轨道后立刻 `play()`，第一次朗读要等 1.2 秒才等到头一块
 * 音频（TLS 握手 + 服务端起合成），空轨道欠载，恢复时数据通路被重新拉起，
 * 出来就是"炸麦雪花杂音"。攒够半秒再 `play()`，轨道一开声就有数据。
 */
internal const val PreRollBytes = 24_000

/** `playbackHeadPosition` 是 32 位无符号帧计数，读成 Long 时要按无符号解释。 */
internal const val UnsignedIntMask = 0xFFFF_FFFFL

/** 收尾轮询间隔：20ms 内播出的音频还不到人耳能分辨的一小段。 */
internal const val PlaybackPollMs = 20L

/** 收尾预算的余量：算出来的时长之外再给一点，避免临界值上误报超时。 */
internal const val DrainGraceMs = 1_000L
