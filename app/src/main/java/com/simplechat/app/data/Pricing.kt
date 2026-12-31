package com.simplechat.app.data

import com.simplechat.core.pricingCost

/**
 * 费用估算。
 *
 * 价格用 DeepSeek 官方 2026 年公布的人民币价（每百万 token）：
 * 输入命中缓存 ¥0.50、未命中 ¥2.00、输出 ¥8.00。
 *
 * **只是估算**：换厂商、官方调价、或网关另计费时都会偏。UI 上必须写明，
 * 不能让用户以为这是账单金额。
 *
 * ### 职责边界（P2-6，见 docs/ERROR-POLICY.md）
 *
 * 单价、负值/缓存命中钳制与 [cost] 公式都在 Rust `chat-core::pricing`
 * （经 `pricingCost` FFI）；这里只做薄适配。[format] 是平台展示格式，留 Kotlin。
 */
object Pricing {

    /**
     * 用量的估算费用（元）。
     *
     * [cacheHitTokens] 为 null（服务端没报缓存字段）时全部输入按未命中价算 ——
     * 宁可估高，也不假装知道哪部分命中了。负的 token 数按 0 处理；缓存命中数
     * 钳制在 `0..promptTokens`。规则与单测在 Rust `chat-core::pricing::cost`。
     */
    fun cost(promptTokens: Int, completionTokens: Int, cacheHitTokens: Int?): Double =
        pricingCost(promptTokens, completionTokens, cacheHitTokens)

    /** 金额文案：不足一分钱时多给两位小数，免得一堆 ¥0.00。 */
    fun format(yuan: Double): String =
        if (yuan > 0 && yuan < 0.01) String.format("¥%.4f", yuan) else String.format("¥%.2f", yuan)
}
