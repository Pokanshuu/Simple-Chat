package com.simplechat.app.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3-1c：chat-ui::controls 三个可达纯 helper 的 JVM 规格。
 * 覆盖滑块夹取/磁吸/步进、开关阈值/反转/原始抓握、弹窗翻转/夹取/pivot/margin/无效几何。
 */
class ControlPhysicsTest {

    // ── sliderValue ──────────────────────────────────────────────

    @Test
    fun `slider clamps to bounds and magnetically snaps near ticks`() {
        // 0..100 / step 10 / track 20..220（对应 Rust slider_clamps_and_magnetically_snaps_near_ticks）
        assertEquals(60f, sliderValue(0f, 100f, 10f, 137f, 20f, 220f), 0.0001f)
        assertEquals(65.5f, sliderValue(0f, 100f, 10f, 151f, 20f, 220f), 0.0001f)
        assertEquals(0f, sliderValue(0f, 100f, 10f, -100f, 20f, 220f), 0f)
        assertEquals(100f, sliderValue(0f, 100f, 10f, 1000f, 20f, 220f), 0f)
        // 轨道端点本身
        assertEquals(0f, sliderValue(0f, 100f, 10f, 20f, 20f, 220f), 0f)
        assertEquals(100f, sliderValue(0f, 100f, 10f, 220f, 20f, 220f), 0f)
    }

    @Test
    fun `slider magnetic region is local and leaves between-tick values raw`() {
        // step 10 / 阈值 2.2。离刻度 <=2.2 吸附，>2.2 保留原值（不是整轨量化）。
        assertEquals(80f, sliderValue(0f, 100f, 10f, 77.9f, 0f, 100f), 0.001f)
        assertEquals(80f, sliderValue(0f, 100f, 10f, 82.1f, 0f, 100f), 0.001f)
        val outside = sliderValue(0f, 100f, 10f, 77.7f, 0f, 100f)
        assertEquals(77.7f, outside, 0.01f)
        val outsideHigh = sliderValue(0f, 100f, 10f, 82.3f, 0f, 100f)
        assertEquals(82.3f, outsideHigh, 0.01f)
    }

    @Test
    fun `slider steps honor short last interval and both endpoints as ticks`() {
        // 对应 Rust slider_distinguishes_haptic_edges_from_snap_level 的 0..10 / step 3
        assertEquals(3f, sliderValue(0f, 10f, 3f, 31f, 0f, 100f), 0.0001f)
        assertEquals(3f, sliderValue(0f, 10f, 3f, 32f, 0f, 100f), 0.0001f)
        assertEquals(6f, sliderValue(0f, 10f, 3f, 60f, 0f, 100f), 0.0001f)
        assertEquals(10f, sliderValue(0f, 10f, 3f, 99f, 0f, 100f), 0.0001f)
        // 最后一段只有 1（9..10）：9.6 吸附到端点 10，9.3 吸附到常规刻度 9。
        assertEquals(10f, sliderValue(0f, 10f, 3f, 96f, 0f, 100f), 0.0001f)
        assertEquals(9f, sliderValue(0f, 10f, 3f, 93f, 0f, 100f), 0.0001f)
    }

    @Test
    fun `slider handles invalid tracks bounds positions and continuous steps`() {
        // 无效轨道（零长度/反向/非有限）按 fraction=0 处理
        assertEquals(0f, sliderValue(0f, 100f, 10f, 50f, 20f, 20f), 0f)
        assertEquals(0f, sliderValue(0f, 100f, 10f, 50f, 220f, 20f), 0f)
        assertEquals(0f, sliderValue(0f, 100f, 10f, 50f, 0f, Float.NaN), 0f)
        // 非有限位置 → fraction 0
        assertEquals(0f, sliderValue(0f, 100f, 10f, Float.NaN, 0f, 100f), 0f)
        // step <= 0 或非有限：连续滑块，只夹取
        assertEquals(55.5f, sliderValue(0f, 100f, 0f, 55.5f, 0f, 100f), 0f)
        assertEquals(55.5f, sliderValue(0f, 100f, Float.NaN, 55.5f, 0f, 100f), 0f)
        // 非法值域回退 0..1
        assertEquals(0.5f, sliderValue(Float.NaN, 100f, 0f, 50f, 0f, 100f), 0.0001f)
        assertEquals(0.5f, sliderValue(100f, 0f, 0f, 50f, 0f, 100f), 0.0001f)
        // min == max：值域退化但返回该值
        assertEquals(5f, sliderValue(5f, 5f, 1f, 50f, 0f, 100f), 0f)
    }

    // ── switchPosition ───────────────────────────────────────────

    @Test
    fun `switch reconstructs grip from the origin and clamps both ends`() {
        // 对应 Rust switch_reverses_and_preserves_pointer_offset / switch_drag_reports_threshold...
        assertEquals(0.3f, switchPosition(0f, 0.3f), 0.000001f)
        assertEquals(0.4f, switchPosition(0.8f, -0.4f), 0.000001f)
        assertEquals(0.5f, switchPosition(1f, -0.5f), 0.000001f)
        assertEquals(1f, switchPosition(0.9f, 0.5f), 0f)
        assertEquals(0f, switchPosition(0.1f, -0.5f), 0f)
        // origin 先夹到 0..1，再叠加位移
        assertEquals(0.75f, switchPosition(1.5f, -0.25f), 0f)
        assertEquals(0.25f, switchPosition(-0.5f, 0.25f), 0f)
    }

    @Test
    fun `switch threshold flips at half and reversing keeps pointer offset`() {
        // 阈值 >= 0.5 由调用方用于 checked；这里验证位置跨阈值时连续且反向不跳变。
        assertTrue(switchPosition(0f, 0.5f) >= 0.5f)
        assertTrue(switchPosition(0f, 0.49f) < 0.5f)
        // 越过阈值后回拖同样距离：位置相对当前 origin 连续，不丢原始抓握。
        assertEquals(0.48f, switchPosition(0.6f, -0.12f), 0.000001f)
        assertEquals(0.6f, switchPosition(0.6f, 0f), 0f)
        assertEquals(0f, switchPosition(1f, -1f), 0f)
    }

    @Test
    fun `switch keeps non finite inputs non finite`() {
        assertTrue(switchPosition(Float.NaN, 0.2f).isNaN())
        assertTrue(switchPosition(0.6f, Float.NaN).isNaN())
        assertEquals(1f, switchPosition(Float.POSITIVE_INFINITY, 0f), 0f)
        assertEquals(0f, switchPosition(Float.NEGATIVE_INFINITY, 0f), 0f)
    }

    // ── popupLayout ──────────────────────────────────────────────

    private fun assertPopup(
        layout: FloatArray?,
        x: Float,
        y: Float,
        pivotX: Float,
        pivotY: Float,
        flipped: Boolean,
        side: Int,
    ) {
        assertNotNull("expected a popup layout", layout)
        val actual = layout!!
        assertEquals(6, actual.size)
        assertEquals(x, actual[0], 0.001f)
        assertEquals(y, actual[1], 0.001f)
        assertEquals(pivotX, actual[2], 0.001f)
        assertEquals(pivotY, actual[3], 0.001f)
        assertEquals(if (flipped) 1f else 0f, actual[4], 0f)
        assertEquals(side.toFloat(), actual[5], 0f)
    }

    @Test
    fun `popup flips above when below would leave the viewport`() {
        val layout = popupLayout(
            anchorX = 100f, anchorY = 700f, anchorWidth = 40f, anchorHeight = 30f,
            viewportWidth = 400f, viewportHeight = 800f,
            popupWidth = 120f, popupHeight = 100f,
            side = 0, align = 0, offset = 8f, margin = 8f,
        )
        assertPopup(layout, x = 100f, y = 592f, pivotX = 0f, pivotY = 1f, flipped = true, side = 1)
        assertTrue(layout!![1] + 100f <= 792f)
    }

    @Test
    fun `popup clamps cross axis and keeps pivot inside`() {
        val layout = popupLayout(
            anchorX = 370f, anchorY = 100f, anchorWidth = 20f, anchorHeight = 20f,
            viewportWidth = 400f, viewportHeight = 300f,
            popupWidth = 160f, popupHeight = 80f,
            side = 0, align = 2, offset = 4f, margin = 10f,
        )
        assertPopup(layout, x = 230f, y = 124f, pivotX = 1f, pivotY = 0f, flipped = false, side = 0)
        val rect = layout!!
        assertTrue(rect[0] >= 10f && rect[0] + 160f <= 390f)
        assertTrue(rect[2] in 0f..1f && rect[3] in 0f..1f)
    }

    @Test
    fun `popup flips horizontal side when needed`() {
        val layout = popupLayout(
            anchorX = 370f, anchorY = 200f, anchorWidth = 20f, anchorHeight = 20f,
            viewportWidth = 400f, viewportHeight = 600f,
            popupWidth = 100f, popupHeight = 120f,
            side = 2, align = 1, offset = 0f, margin = 0f,
        )
        assertPopup(layout, x = 270f, y = 150f, pivotX = 1f, pivotY = 0.5f, flipped = true, side = 3)
    }

    @Test
    fun `popup keeps right and left placements when they fit`() {
        val right = popupLayout(
            anchorX = 100f, anchorY = 200f, anchorWidth = 20f, anchorHeight = 20f,
            viewportWidth = 400f, viewportHeight = 600f,
            popupWidth = 100f, popupHeight = 120f,
            side = 2, align = 0, offset = 4f, margin = 10f,
        )
        assertPopup(right, x = 124f, y = 200f, pivotX = 0f, pivotY = 0f, flipped = false, side = 2)
        val left = popupLayout(
            anchorX = 300f, anchorY = 200f, anchorWidth = 20f, anchorHeight = 20f,
            viewportWidth = 400f, viewportHeight = 600f,
            popupWidth = 100f, popupHeight = 120f,
            side = 3, align = 2, offset = 4f, margin = 10f,
        )
        assertPopup(left, x = 196f, y = 100f, pivotX = 1f, pivotY = 1f, flipped = false, side = 3)
    }

    @Test
    fun `cross axis clipping does not flip a popup that fits below`() {
        val layout = popupLayout(
            anchorX = 270f, anchorY = 220f, anchorWidth = 10f, anchorHeight = 10f,
            viewportWidth = 300f, viewportHeight = 300f,
            popupWidth = 100f, popupHeight = 40f,
            side = 0, align = 0, offset = 4f, margin = 10f,
        )
        assertPopup(layout, x = 190f, y = 234f, pivotX = 0.8f, pivotY = 0f, flipped = false, side = 0)
    }

    @Test
    fun `popup flips only when the opposite side has more room`() {
        // 下方空间不足，但上方更小：不翻，靠纵向夹取留在视口内。
        val layout = popupLayout(
            anchorX = 50f, anchorY = 10f, anchorWidth = 10f, anchorHeight = 10f,
            viewportWidth = 200f, viewportHeight = 100f,
            popupWidth = 100f, popupHeight = 90f,
            side = 0, align = 0, offset = 0f, margin = 0f,
        )
        assertPopup(layout, x = 50f, y = 10f, pivotX = 0f, pivotY = 0f, flipped = false, side = 0)
    }

    @Test
    fun `popup clamps pivot into 0 to 1 when anchor sits outside the safe area`() {
        val layout = popupLayout(
            anchorX = -50f, anchorY = 100f, anchorWidth = 10f, anchorHeight = 10f,
            viewportWidth = 300f, viewportHeight = 300f,
            popupWidth = 100f, popupHeight = 50f,
            side = 0, align = 0, offset = 0f, margin = 20f,
        )
        assertPopup(layout, x = 20f, y = 110f, pivotX = 0f, pivotY = 0f, flipped = false, side = 0)
    }

    @Test
    fun `popup end alignment maps pivot to the anchor edge`() {
        val layout = popupLayout(
            anchorX = 100f, anchorY = 700f, anchorWidth = 40f, anchorHeight = 30f,
            viewportWidth = 400f, viewportHeight = 800f,
            popupWidth = 120f, popupHeight = 100f,
            side = 0, align = 2, offset = 8f, margin = 8f,
        )
        assertPopup(layout, x = 20f, y = 592f, pivotX = 1f, pivotY = 1f, flipped = true, side = 1)
    }

    @Test
    fun `invalid popup geometry is rejected`() {
        // 对应 Rust invalid_popup_geometry_is_rejected
        assertNull(popupLayout(0f, 0f, 10f, 10f, 100f, 100f, 0f, 10f, 0, 0, 0f, 0f))
        assertNull(popupLayout(0f, 0f, 10f, 10f, 100f, 100f, 10f, -1f, 0, 0, 0f, 0f))
        assertNull(popupLayout(0f, 0f, -1f, 10f, 100f, 100f, 10f, 10f, 0, 0, 0f, 0f))
        assertNull(popupLayout(0f, 0f, 10f, -1f, 100f, 100f, 10f, 10f, 0, 0, 0f, 0f))
        assertNull(popupLayout(0f, 0f, 10f, 10f, 0f, 100f, 10f, 10f, 0, 0, 0f, 0f))
        assertNull(popupLayout(0f, 0f, 10f, 10f, 100f, 0f, 10f, 10f, 0, 0, 0f, 0f))
        assertNull(popupLayout(Float.NaN, 0f, 10f, 10f, 100f, 100f, 10f, 10f, 0, 0, 0f, 0f))
        assertNull(popupLayout(0f, 0f, 10f, 10f, 100f, 100f, 10f, 10f, 0, 0, Float.NaN, 0f))
        assertNull(popupLayout(0f, 0f, 10f, 10f, 100f, 100f, 10f, 10f, 0, 0, 0f, Float.NaN))
        // margin 吃掉整个安全区
        assertNull(popupLayout(0f, 0f, 10f, 10f, 100f, 100f, 10f, 10f, 0, 0, 0f, 50f))
        // anchor.bottom/right 溢出为非有限
        assertNull(popupLayout(Float.MAX_VALUE, 0f, Float.MAX_VALUE, 10f, 100f, 100f, 10f, 10f, 0, 0, 0f, 0f))
    }

    @Test
    fun `negative margin is treated as zero`() {
        val layout = popupLayout(
            anchorX = 0f, anchorY = 0f, anchorWidth = 10f, anchorHeight = 10f,
            viewportWidth = 100f, viewportHeight = 100f,
            popupWidth = 10f, popupHeight = 10f,
            side = 0, align = 0, offset = 0f, margin = -5f,
        )
        assertPopup(layout, x = 0f, y = 10f, pivotX = 0f, pivotY = 0f, flipped = false, side = 0)
    }
}
