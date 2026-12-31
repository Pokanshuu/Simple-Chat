package com.simplechat.app.data

import com.simplechat.core.tokenWeight
import com.simplechat.core.tokenEstimateFromWeight
import kotlin.math.roundToInt

/**
 * Token 数的**本地估算**。
 *
 * 刻意不引 tiktoken 之类的分词器：
 * - 它是按目标模型精确编码的，换个服务商就不准；
 * - 体积与耗时都不小，而这里只要"够用的量级感"（12k 还是 120k）。
 *
 * 分 CJK 与非 CJK 加权，比"字符数 ÷ 常数"稳：
 * 中文 ≈ 1 token / 1.5 字符，英文 ≈ 1 token / 4 字符 —— 两者差 2.7 倍，
 * 用同一个常数会把纯中文或纯英文的场景估偏一倍以上。
 *
 * 用途：上下文占用圆环、统计面板、发送前的估算校验、压缩分批预算。
 * **不用于**计费或任何需要精确值的场合。
 */
object TokenEstimate {

    // Use twelfths to combine cached text weights without rounding each message separately.
    // The UTF-16 weighting rule lives in Rust (`chat-runtime::p13_content::token_weight`)
    // and is reached through the generated UniFFI binding; there is no Kotlin fallback.
    internal fun weight(text: String): Long {
        // The rule itself stays in Rust: per-UTF-16-unit weights are additive, so long
        // strings can be sent in code-point-aligned chunks. That caps the transient UTF-8
        // buffer allocated by UniFFI's string converter (a single multi-MB passage used to
        // OOM on small-heap devices during context stats/auto-compaction).
        if (text.length <= WEIGHT_CHUNK) {
            return tokenWeight(text).also { check(it >= 0) }
        }
        var total = 0L
        var start = 0
        while (start < text.length) {
            var end = minOf(start + WEIGHT_CHUNK, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
                end -= 1
            }
            val part = tokenWeight(text.substring(start, end))
            check(part >= 0)
            total += part
            start = end
        }
        return total
    }

    private const val WEIGHT_CHUNK = 16_384

    // Rounding (including the "non-zero weight => at least 1" floor) is a shared
    // rule in Rust (`chat-runtime::p13_content::context_stats::from_weight`);
    // there is no Kotlin fallback.
    internal fun fromWeight(weight: Long): Int = tokenEstimateFromWeight(weight)

    fun of(text: String): Int = fromWeight(weight(text))

    /** 多段文本的合计，避免逐段取整带来的累计误差。 */
    fun ofAll(texts: Iterable<String>): Int = fromWeight(texts.sumOf(::weight))

    fun ofAll(vararg texts: String): Int = ofAll(texts.asIterable())

    /**
     * 人类可读的紧凑写法：`12k` / `1.2M` / `980`。
     *
     * 圆环旁边只有 ~4 个字符的位置，写不下 `1,048,576`。
     */
    fun format(count: Int): String = when {
        count < 1_000 -> count.toString()
        count < 1_000_000 -> {
            val k = count / 1000.0
            if (k < 10) trimZero(k) + "k" else k.roundToInt().toString() + "k"
        }
        else -> {
            val m = count / 1_000_000.0
            trimZero(m) + "M"
        }
    }

    private fun trimZero(value: Double): String {
        val rounded = (value * 10).roundToInt() / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }

}
