package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 缓冲里**还没播出去**的帧数。
 *
 * `writtenFrames` = 已经交给 `AudioTrack` 的帧数，`playedFrames` = 播放头位置。
 * 差值就是还在缓冲里排队的那一段 —— 朗读收尾要等的正是它（见 `awaitPlaybackEnd`）。
 * 纯函数，有单测（`SpeechDrainTest`）。
 */
internal fun pendingPlaybackFrames(writtenFrames: Long, playedFrames: Long): Long =
    NativeCore.speechPendingPlaybackFrames(writtenFrames, playedFrames)

/**
 * 等这一小段播完最多要多久：按采样率换算，再给 1 秒余量。
 *
 * 只用于**收尾**（此时几乎全部音频已经播完），所以它是个几百毫秒到一秒级的数；
 * 用它去等整段朗读会等上几分钟 —— 那是 `AudioTrack.write` 的阻塞行为，不是这里的事。
 */
internal fun drainBudgetMs(remainingFrames: Long): Long =
    NativeCore.speechDrainBudgetMs(remainingFrames)

/**
 * PCM 写入器：保证写进 `AudioTrack` 的永远是**完整的 16 bit 帧**。
 *
 * 网络 `InputStream.read` 返回的字节数不保证是偶数。直接把奇数字节写进 PCM16
 * 轨道，从那一刻起采样就错位了（每两字节被拆成"上一帧的高字节 + 下一帧的低字节"），
 * 听起来正是**炸麦雪花音**。真机反馈的"试听正常、读正文突然炸麦，过一会儿又正常"
 * 就是这个：每个分块是一条独立 HTTP 流，错位只发生在同一个分块内，下一块重新对齐。
 *
 * 顺手兼容"服务端返回 WAV"（协议参数被网关忽略时）：首个数据块带 `RIFF` 头就跳过。
 */
@Serializable
private data class PcmGateActions(val write: List<String> = emptyList(), val start: Boolean = false)

private val PcmGateJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private fun hexBytes(hex: String): ByteArray {
    require(hex.length % 2 == 0) { "odd hex length" }
    return ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

internal class PcmWriter(
    /** 实际写入：返回写进去的字节数（`AudioTrack.write` 的语义）。 */
    private val write: (buffer: ByteArray, offset: Int, length: Int) -> Int,
) {
    /** Frame alignment, WAV-header detection and carry/bytes accounting live in Rust. */
    private val handle: Long = NativeCore.speechPcmWriterNew()

    init { check(handle != 0L) { "NativeCore.speechPcmWriterNew returned 0" } }

    /** 已交给 AudioTrack 的完整帧字节数（不含 carry / WAV 头）。 */
    val bytesWritten: Long get() = NativeCore.speechPcmWriterBytesWritten(handle)

    fun write(buffer: ByteArray, length: Int) {
        val hex = NativeCore.speechPcmWriterFeed(handle, buffer, length)
            ?: error("NativeCore.speechPcmWriterFeed returned null")
        if (hex.isEmpty()) return
        val ready = hexBytes(hex)
        var done = 0
        while (done < ready.size) {
            val written = write(ready, done, ready.size - done)
            if (written <= 0) throw IOException("AudioTrack.write returned $written")
            done += written
        }
        NativeCore.speechPcmWriterCommit(handle, ready.size)
    }

    protected fun finalize() {
        NativeCore.speechPcmWriterFree(handle)
    }
}

/**
 * "先攒够，再开嗓"。
 *
 * `AudioTrack` 一 `play()` 就开始**按实时速率消费缓冲**。轨道还没数据就 `play()`，
 * 它立刻进入欠载（underrun）；恢复那一刻设备端会把数据通路重新拉起来 —— 真机
 * （HyperOS / 高通）实测这时会放出"炸麦雪花杂音"。第一次朗读必然踩到：头发一条
 * TTS 请求要走 TLS 握手 + 服务端起合成，1 秒以上才吐第一块音频；第二次连接热了，
 * 数据赶在缓冲耗尽前到，就不炸了 —— 这正是"只有第一次放会炸"的原因。
 *
 * 所以在 `write` 里先按 [preRollBytes] 攒着，攒够了再一次性写进去并 [start]。
 * 攒的字节数必须小于轨道缓冲（见 `preRollBytesFor`），否则写超会阻塞到死。
 *
 * 上游 [DeepSeekTts.streamPcm] 会复用同一个 `ByteArray`，所以攒的时候必须拷贝。
 * 纯逻辑，有单测（`PcmPlaybackGateTest`）。
 */
internal class PcmPlaybackGate(
    /** 攒到多少字节才开嗓。0 = 一有数据就放（缓冲太小、留不出预滚空间的兜底）。 */
    preRollBytes: Int,
    /** 开嗓：`AudioTrack.play()`。 */
    private val start: () -> Unit,
    /** 写满：把 `length` 字节**全部**写进轨道（阻塞写）。 */
    private val writeAll: (buffer: ByteArray, offset: Int, length: Int) -> Unit,
) {
    /** Pre-roll buffering, copied chunks, drain order and start state live in Rust. */
    private val handle: Long = NativeCore.speechPcmGateNew(preRollBytes)

    init { check(handle != 0L) { "NativeCore.speechPcmGateNew returned 0" } }

    /** 供界面/日志用：是否已经开嗓。 */
    val isStarted: Boolean get() = NativeCore.speechPcmGateIsStarted(handle)

    /** 收下一个（已对齐的）PCM 块；返回收到的字节数，语义同 `AudioTrack.write`。 */
    fun write(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        perform(NativeCore.speechPcmGateWrite(handle, buffer, offset, length))
        return length
    }

    /** 流结束：不足预滚量也要把剩下的放出来；没有数据时绝不开嗓。 */
    fun finish() {
        perform(NativeCore.speechPcmGateFinish(handle))
    }

    private fun perform(reply: String?) {
        val json = reply ?: error("NativeCore speech PCM gate returned null")
        val actions = PcmGateJson.decodeFromString(PcmGateActions.serializer(), json)
        for (hex in actions.write) {
            val chunk = hexBytes(hex)
            writeAll(chunk, 0, chunk.size)
        }
        if (actions.start) start()
    }

    protected fun finalize() {
        NativeCore.speechPcmGateFree(handle)
    }
}

/**
 * 把一段 markdown 正文变成**适合念出来**的纯文本。
 *
 * 剥掉：围栏代码块（整块）、行内代码的反引号、表格行、图片、链接语法
 * （保留链接文字）、引用与列表的记号、强调星号、标题井号。
 *
 * 刻意不追求完美：念出来的内容只要**可听**就行，多剥一个字符远比
 * "把 `**` 念成星号星号"要好。纯函数，有单测（`SpeechTextTest`）。
 */
internal fun prepareForSpeech(markdown: String): String {
    return NativeCore.speechPrepareForSpeech(markdown)
}
