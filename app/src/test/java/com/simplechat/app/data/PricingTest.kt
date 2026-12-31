package com.simplechat.app.data

import com.simplechat.core.pricingCost
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pricing 的 JVM 契约测试（P2-6）。
 *
 * 单价、负值 / 缓存命中钳制与 `cost` 公式都在 Rust `chat-core::pricing`（经
 * `pricingCost` FFI）；这里校验 Kotlin 薄适配与 FFI 完全一致，并保留原行为语义：
 * - 缓存命中 ¥0.50 / 未命中 ¥2.00 / 输出 ¥8.00 每百万 token；
 * - `cacheHitTokens == null` 时全部输入按未命中价；
 * - 负的输入 / 输出按 0；缓存命中数钳制到 `0..promptTokens`；
 * - 极小金额不被丢弃（展示格式 [Pricing.format] 留平台）。
 */
class PricingTest {

    @Test
    fun `published per million rates`() {
        assertEquals(2.0, Pricing.cost(1_000_000, 0, null), 0.0)
        assertEquals(0.5, Pricing.cost(1_000_000, 0, 1_000_000), 0.0)
        assertEquals(8.5, Pricing.cost(1_000_000, 1_000_000, 1_000_000), 0.0)
        assertEquals(10.0, Pricing.cost(1_000_000, 1_000_000, 0), 0.0)
        assertEquals(1.7, Pricing.cost(1_000_000, 0, 200_000), 1e-12)
        assertEquals(17.75, Pricing.cost(2_000_000, 2_000_000, 1_500_000), 0.0)
    }

    @Test
    fun `null cache hit counts every prompt token as cache miss`() {
        assertEquals(Pricing.cost(1_000_000, 0, 0), Pricing.cost(1_000_000, 0, null), 0.0)
        assertEquals(2.0, Pricing.cost(1_000_000, 0, null), 0.0)
        assertEquals(10.0, Pricing.cost(1_000_000, 1_000_000, null), 0.0)
    }

    @Test
    fun `negative inputs clamp to zero`() {
        assertEquals(0.0, Pricing.cost(0, 0, null), 0.0)
        assertEquals(0.0, Pricing.cost(-1, 0, null), 0.0)
        assertEquals(0.0, Pricing.cost(0, -1, null), 0.0)
        assertEquals(0.0, Pricing.cost(-100, -5, -3), 0.0)
        // Negative prompt clamps to 0, so cache hits clamp to 0 as well.
        assertEquals(8.0, Pricing.cost(-100, 1_000_000, 999), 0.0)
        // Negative completion clamps, positive prompt is still billed as miss.
        assertEquals(2.0, Pricing.cost(1_000_000, -1, null), 0.0)
    }

    @Test
    fun `cache hit clamps between zero and prompt`() {
        assertEquals(0.5, Pricing.cost(1_000_000, 0, 2_500_000), 0.0)
        assertEquals(2.0, Pricing.cost(1_000_000, 0, -5), 0.0)
        assertEquals(
            Pricing.cost(1_000_000, 0, 0),
            Pricing.cost(1_000_000, 0, -5),
            0.0,
        )
    }

    @Test
    fun `tiny amounts stay positive and are not rounded away`() {
        assertTrue(Pricing.cost(1, 0, null) > 0.0)
        assertTrue(Pricing.cost(1, 0, 1) > 0.0)
        assertTrue(Pricing.cost(1, 0, 0) > 0.0)
        assertEquals(2e-6, Pricing.cost(1, 0, null), 1e-12)
        assertEquals(5e-7, Pricing.cost(1, 0, 1), 1e-12)
        assertEquals(8.5e-6, Pricing.cost(1, 1, 1), 1e-12)
        assertEquals(8e-6, Pricing.cost(0, 1, null), 1e-12)
    }

    @Test
    fun `large values stay finite`() {
        val cost = Pricing.cost(Int.MAX_VALUE, Int.MAX_VALUE, null)
        assertTrue(cost.isFinite())
        assertEquals(
            Int.MAX_VALUE / 1_000_000.0 * 2.0 + Int.MAX_VALUE / 1_000_000.0 * 8.0,
            cost,
            1e-6,
        )
        assertTrue(Pricing.cost(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE).isFinite())
        assertEquals(0.0, Pricing.cost(Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE), 0.0)
    }

    @Test
    fun `adapter delegates every case to the Rust pricingCost export`() {
        val cases: List<Triple<Int, Int, Int?>> = listOf(
            Triple(0, 0, null),
            Triple(1_000_000, 0, null),
            Triple(1_000_000, 0, 1_000_000),
            Triple(1_000_000, 1_000_000, 1_000_000),
            Triple(1_000_000, 1_000_000, 0),
            Triple(1_000_000, 0, 200_000),
            Triple(2_000_000, 2_000_000, 1_500_000),
            Triple(1, 1, 1),
            Triple(1, 0, null),
            Triple(-100, -5, -3),
            Triple(-100, 1_000_000, 999),
            Triple(1_000_000, -1, null),
            Triple(1_000_000, 0, 2_500_000),
            Triple(1_000_000, 0, -5),
            Triple(1, 0, 0),
            Triple(Int.MAX_VALUE, Int.MAX_VALUE, null),
            Triple(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE),
            Triple(Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE),
            Triple(4048, 1001, 500),
            Triple(999_999, 1, null),
        )
        for ((prompt, completion, cache) in cases) {
            assertEquals(
                "prompt=$prompt completion=$completion cache=$cache",
                pricingCost(prompt, completion, cache),
                Pricing.cost(prompt, completion, cache),
                0.0,
            )
        }
    }

    @Test
    fun `format is platform display and keeps the sub-cent four-decimal rule`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("¥0.00", Pricing.format(0.0))
            assertEquals("¥0.0050", Pricing.format(0.005))
            assertEquals("¥0.0000", Pricing.format(0.00001))
            assertEquals("¥0.01", Pricing.format(0.01))
            assertEquals("¥1.23", Pricing.format(1.234))
            assertEquals("¥-1.00", Pricing.format(-1.0))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
