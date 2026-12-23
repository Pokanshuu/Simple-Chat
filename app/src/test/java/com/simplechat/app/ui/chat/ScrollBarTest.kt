package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollBarTest {
    @Test fun `end drag clears stale preview and row state`() {
        val state = ChatScrollBarState().apply {
            mode = ScrollBarMode.DRAGGING
            dragUnit = 0.4f
            dragRow = 3
            previewText = "旧分支内容"
        }

        state.endDrag()

        assertEquals(ScrollBarMode.READY, state.mode)
        assertNull(state.dragUnit)
        assertEquals(-1, state.dragRow)
        assertNull(state.previewText)
    }

    @Test fun `thumb advances while scrolling inside one tall message`() {
        val positions = (0..8).map { step ->
            scrollBarItemPosition(index = 2, offset = -step * 100, extent = 900, viewportEdge = 0, leadingPadding = 0)
        }
        assertTrue(positions.zipWithNext().all { (previous, current) -> previous < current })
        assertTrue(positions.last() < 3f)
    }

    @Test fun `different height messages meet at the same position`() {
        val endOfTallMessage = scrollBarItemPosition(2, -900, 900, 0, 0)
        val startOfShortMessage = scrollBarItemPosition(3, 0, 40, 0, 0)
        assertEquals(3f, endOfTallMessage, 0f)
        assertEquals(endOfTallMessage, startOfShortMessage, 0f)
    }

    @Test fun `minimum height thumb reaches both ends and advances within an item`() {
        // A 100px track with a 28px minimum thumb has 72px of travel.
        assertEquals(0f, scrollBarThumbTop(0f, 1f, 101, 72f), 0f)
        assertEquals(0.36f, scrollBarThumbTop(0.5f, 1f, 101, 72f), 0.0001f)
        assertEquals(72f, scrollBarThumbTop(100f, 1f, 101, 72f), 0f)
    }

    @Test fun `full viewport or short track keeps thumb at the top`() {
        assertEquals(0f, scrollBarThumbTop(0f, 2f, 2, 30f), 0f)
        assertEquals(0f, scrollBarThumbTop(4f, 1f, 10, 0f), 0f)
    }

    @Test fun `first message includes top padding in its travel`() {
        assertEquals(0f, scrollBarItemPosition(0, 0, 80, -20, 20), 0f)
        assertEquals(0.2f, scrollBarItemPosition(0, -20, 80, -20, 20), 0.001f)
    }

    @Test fun `thumb height clamps around the minimum`() {
        assertEquals(28f, scrollBarThumbHeight(track = 200f, visibleFraction = 0.1f, minThumb = 28f), 0f)
        assertEquals(80f, scrollBarThumbHeight(track = 200f, visibleFraction = 0.4f, minThumb = 28f), 0f)
        assertEquals(200f, scrollBarThumbHeight(track = 200f, visibleFraction = 1f, minThumb = 28f), 0f)
        // 轨道比最小滑块还短时以轨道为上限，不越界
        assertEquals(20f, scrollBarThumbHeight(track = 20f, visibleFraction = 0.2f, minThumb = 28f), 0f)
    }

    @Test fun `unit and thumb top round-trip`() {
        val travel = 120f
        listOf(0f, 0.25f, 0.5f, 1f).forEach { unit ->
            val top = scrollBarThumbTopForUnit(unit, travel)
            assertEquals(unit, scrollBarUnitForThumbTop(top, travel), 0.0001f)
        }
        // 零行程（内容正好一屏）：位置固定为 0
        assertEquals(0f, scrollBarThumbTopForUnit(0.7f, 0f), 0f)
        assertEquals(0f, scrollBarUnitForThumbTop(50f, 0f), 0f)
    }

    @Test fun `drag unit maps to row endpoints and middle`() {
        assertEquals(0, scrollBarRowForUnit(0f, 10))
        assertEquals(9, scrollBarRowForUnit(1f, 10))
        assertEquals(5, scrollBarRowForUnit(0.5f, 10))
        assertEquals(0, scrollBarRowForUnit(0.5f, 1))
        assertEquals(0, scrollBarRowForUnit(0.5f, 0))
    }

    @Test fun `overshoot beyond both ends is damped`() {
        assertEquals(0f, scrollBarDampedUnit(0f), 0f)
        assertEquals(1f, scrollBarDampedUnit(1f), 0f)
        assertEquals(0.5f, scrollBarDampedUnit(0.5f), 0f)
        // 越界时位移被压缩到最多约 overshoot 的 40%
        val below = scrollBarDampedUnit(-1f, overshoot = 0.06f)
        val above = scrollBarDampedUnit(2f, overshoot = 0.06f)
        assertTrue(below < 0f && below > -0.06f)
        assertTrue(above > 1f && above < 1.06f)
    }

    @Test fun `hit test only claims the interactive band`() {
        val geometry = ScrollBarGeometry(unit = 0.5f, thumbTop = 100f, thumbHeight = 48f, travel = 200f, track = 300f)
        // 命中带宽度 32dp：x 在带外一律不拦
        assertEquals(ScrollBarHit.NONE, scrollBarHitTest(100f, 120f, 400f, geometry, interactive = true, 96f, 30f))
        // Ready：滑块内是 THUMB，滑块外但仍在带内是 TRACK
        assertEquals(ScrollBarHit.THUMB, scrollBarHitTest(360f, 120f, 400f, geometry, interactive = true, 96f, 30f))
        assertEquals(ScrollBarHit.TRACK, scrollBarHitTest(360f, 20f, 400f, geometry, interactive = true, 96f, 30f))
        // Thin：远离滑块的落点不拦
        assertEquals(ScrollBarHit.NONE, scrollBarHitTest(360f, 20f, 400f, geometry, interactive = false, 96f, 30f))
        assertEquals(ScrollBarHit.THUMB, scrollBarHitTest(360f, 130f, 400f, geometry, interactive = false, 96f, 30f))
    }

    // ── 滑块长度：滚动期间不动，只有内容真的变了才慢慢跟上 ──────────────

    @Test fun `thumb length stays put while scrolling over mixed heights`() {
        // 长回复（视口 1.6 条）与短消息（4.2 条）混排：原始比例在 0.09~0.44 之间来回跳，
        // 这就是之前"滚起来反复变短"的来源。滚动期间长度必须纹丝不动。
        var displayed = scrollBarSteppedFraction(
            previous = null,
            rawFraction = 0.2f,
            scrolling = true,
            contentGrowing = false,
        )
        repeat(30) {
            for (raw in listOf(0.42f, 0.11f, 0.38f, 0.09f, 0.44f, 0.15f)) {
                displayed = scrollBarSteppedFraction(displayed, raw, scrolling = true, contentGrowing = false)
            }
        }
        assertEquals(0.2f, displayed, 0f)
    }

    @Test fun `thumb length follows while streaming content grows`() {
        // 流式正文在长：内容变高 → 比例变小，允许它平滑跟下去
        var displayed = 0.5f
        repeat(30) { displayed = scrollBarSteppedFraction(displayed, 0.2f, scrolling = true, contentGrowing = true) }
        assertEquals(0.2f, displayed, 0.001f)
    }

    @Test fun `thumb length settles once the scroll stops`() {
        var displayed: Float? = 0.4f
        repeat(30) { displayed = scrollBarSteppedFraction(displayed, 0.1f, scrolling = false, contentGrowing = false) }
        assertEquals(0.1f, displayed!!, 0.001f)
    }

    @Test fun `first frame and un-scrollable content use the raw fraction`() {
        assertEquals(0.3f, scrollBarSteppedFraction(null, 0.3f, scrolling = true, contentGrowing = false), 0f)
        // 比例≈1（内容还不到一屏）不冻结
        assertEquals(0.7f, scrollBarSteppedFraction(0.999f, 0.7f, scrolling = true, contentGrowing = false), 0f)
        // 越界钳到 0..1
        assertEquals(1f, scrollBarSteppedFraction(null, 2f, scrolling = true, contentGrowing = false), 0f)
        assertEquals(0f, scrollBarSteppedFraction(null, -1f, scrolling = true, contentGrowing = false), 0f)
    }

    // ── 长度口径：视口 / 内容，超长上下文不消失 ────────────────────────

    @Test fun `length fraction is viewport over content minus composer inset`() {
        assertEquals(0.5f, scrollBarLengthFraction(track = 1000f, contentHeight = 2400f, afterContentPadding = 400), 0.0001f)
        // 内容还没到一屏：比例夹到 1
        assertEquals(1f, scrollBarLengthFraction(track = 1000f, contentHeight = 600f, afterContentPadding = 400), 0f)
    }

    @Test fun `very long conversation keeps a visible minimum thumb`() {
        // 40 屏内容：比例约 2.5%，在 2000px 轨道上只有 50px；必须夹到最小 48dp(=144px)
        val fraction = scrollBarLengthFraction(track = 2000f, contentHeight = 2000f * 40f, afterContentPadding = 0)
        assertTrue(fraction < 0.03f)
        assertEquals(144f, scrollBarThumbHeight(2000f, fraction, minThumb = 144f), 0f)
        // 极端 1000 屏也不能变成看不见
        val extreme = scrollBarLengthFraction(2000f, 2000f * 1000f, 0)
        assertTrue(extreme > 0f)
        assertEquals(144f, scrollBarThumbHeight(2000f, extreme, 144f), 0f)
    }

    @Test fun `measured extent averages de-duplicated items`() {
        assertEquals(0f, scrollBarMeasuredExtent(extentSum = 0, measuredCount = 0, spacing = 12f), 0f)
        // 3 条共 900px + 每条 12px 间距
        assertEquals(312f, scrollBarMeasuredExtent(extentSum = 900, measuredCount = 3, spacing = 12f), 0f)
        // 流式那一条从 300 长到 2100：总和 +1800，平均只涨 600（按 1/3 权重），
        // 不会被当成"整张列表都变高了"而把滑块一下子缩没
        assertEquals(912f, scrollBarMeasuredExtent(extentSum = 2700, measuredCount = 3, spacing = 12f), 0f)
    }

    @Test fun `scroll progress is continuous through item boundaries`() {
        val total = 20
        val span = 4f
        val travel = 1800f
        var previousTop = -1f
        for (step in 0..100) {
            val start = step * (total - span) / 100f
            val progress = scrollBarVisualPosition(start, span, total, true, true)
            val top = scrollBarThumbTopForUnit(progress, travel)
            if (previousTop >= 0f) assertTrue("step=$step top=$top prev=$previousTop", top >= previousTop)
            assertEquals(step * travel / 100f, top, 0.01f)
            previousTop = top
        }
    }

    @Test fun `scroll progress pins exact endpoints`() {
        assertEquals(0f, scrollBarVisualPosition(0f, 4f, 20, false, true), 0f)
        assertEquals(1f, scrollBarVisualPosition(16f, 4f, 20, true, false), 0f)
        assertEquals(0f, scrollBarVisualPosition(0f, 1f, 0, true, true), 0f)
    }

    @Test fun `position tracker uses exact shared item pixel deltas at boundaries`() {
        val tracker = ScrollBarPositionTracker()
        val first = listOf(
            TestItemInfo(4, 0, 500),
            TestItemInfo(5, 500, 80),
        )
        val startPosition = tracker.update(first, 2000f, 10000f, 9000f, true, true)
        assertEquals(2000f / 9000f, startPosition, 0f)

        // The list advances 40px while row 4 is still shared: the thumb advances exactly 40px / contentHeight.
        val moved = listOf(
            TestItemInfo(4, -40, 500),
            TestItemInfo(5, 460, 80),
        )
        val movedPosition = tracker.update(moved, 2040f, 10000f, 9000f, true, true)
        assertEquals(2040f / 9000f, movedPosition, 0.00001f)

        // Row 4 leaves, row 5 remains, so the next boundary-crossing delta is still exact.
        val crossed = listOf(TestItemInfo(5, 420, 80))
        val crossedPosition = tracker.update(crossed, 2080f, 10000f, 9000f, true, true)
        assertEquals(2080f / 9000f, crossedPosition, 0.00001f)

        val bottom = tracker.update(crossed, 9000f, 10000f, 9000f, true, false)
        assertEquals(1f, bottom, 0f)
        val top = tracker.update(first, 0f, 10000f, 9000f, false, true)
        assertEquals(0f, top, 0f)
    }

    // ── 拖动端点：最后一行按"底对齐"落地 ──────────────────────────────

    private data class TestItemInfo(
        override val index: Int,
        override val offset: Int,
        override val size: Int,
    ) : androidx.compose.foundation.lazy.LazyListItemInfo {
        override val key: Any = index
        override val contentType: Any? = null
    }

    @Test fun `drag endpoint targets the last row`() {
        for (rows in listOf(2, 7, 40)) {
            assertEquals(rows - 1, scrollBarRowForUnit(1f, rows))
            assertEquals(rows - 1, scrollBarRowForUnit(1.06f, rows)) // 橡皮筋越界仍落在端点
        }
        assertEquals(0, scrollBarRowForUnit(0f, 40))
        assertEquals(0, scrollBarRowForUnit(-0.06f, 40))
    }
}
