package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class OutlineInteractionTest {
    // `buildMessageIndexEntries` now resolves every label lambda eagerly for
    // the request (Rust computes the previews). Pure JVM tests have no Android
    // Resources, so pass the same explicit Chinese labels as MessageIndexModelTest.
    private val zhLabels = MessageIndexLabels(
        empty = { "（无内容）" },
        attachments = { count -> "（附件 $count）" },
        image = { "（图片）" },
        file = { name -> "（文件·$name）" },
    )

    @Test fun movementsMatchOriginalTouchContract() {
        val random = Random(34)
        repeat(1000) {
            val width = random.nextInt(1, 1800).toFloat()
            var x = if (it % 2 == 0) 0f else width
            var acc = 0f
            var claimed = false
            var gesture = IndexGesture.Waiting
            val slop = random.nextInt(2, 32).toFloat()
            for (i in 0..30) {
                val dx = random.nextInt(-24, 25) / 2f
                gesture = gesture.move(width, x, dx, slop)
                if (!claimed) {
                    acc += dx
                    if (x == 0f && acc > 0f) {
                        assertTrue(gesture.yielded)
                        assertTrue(gesture.move(width, x, -width, slop).yielded)
                        break
                    }
                    if (abs(acc) >= slop) {
                        claimed = true
                        x = (x - (acc - if (acc > 0f) slop else -slop)).coerceIn(0f, width)
                    }
                } else x = (x - dx).coerceIn(0f, width)
                assertFalse(gesture.yielded)
                assertEquals(claimed, gesture.claimed)
                assertEquals(if (claimed) x else acc, gesture.value, 0f)
            }
        }
    }

    @Test fun footerRowsAndDeletedBridgesAreNotHeadings() {
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "First", variantCount = 2),
            UiMessage("a0", MessageRole.ASSISTANT, "Reply"),
            UiMessage("u1", MessageRole.USER, "Next"),
            UiMessage("hidden", MessageRole.USER, "", deletedNavigation = true),
            UiMessage("a1", MessageRole.ASSISTANT, "Orphan"),
        )
        val headings = buildMessageIndexEntries(messages, zhLabels, favoriteIds = setOf("a0", "a1"))
        assertEquals(listOf(MessageIndexEntry("u0", 0, "First", true), MessageIndexEntry("u1", 2, "Next")), headings)
        val rows = messageListEntries(messages, false)
        assertEquals(listOf(0, 0, 0, 1, 1), rows.map { headings.currentSection(it.messageIndex) })
        assertEquals(-1, headings.currentSection(-1))
        assertEquals(-1, emptyList<MessageIndexEntry>().currentSection(1))
    }

    @Test fun longNavigatorKeepsExactOriginalIndices() {
        val rows = List(20_000) { i -> UiMessage("id$i", if (i % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, "row$i") }
        val headings = buildMessageIndexEntries(rows, zhLabels, favoriteIds = setOf("id19999"))
        assertEquals(10_000, headings.size)
        assertEquals(MessageIndexEntry("id19998", 19998, "row19998", true), headings.last())
        for (i in rows.indices) assertEquals(i / 2, headings.currentSection(i))
    }

    @Test fun springAndFlingMatchSimple() {
        if (!NativeCore.enabled) return
        for (width in listOf(1f, 388.8f, 1440f)) {
            for (v in listOf(-800f, -799f, 0f, 799f, 800f)) {
                for (p in listOf(0f, 0.249f, 0.25f, 1f)) {
                    assertEquals(v <= -800f || (v < 800f && p >= 0.25f), NativeCore.indexOpen(width, p * width, v))
                }
            }
            for (open in listOf(true, false)) {
                val target = if (open) 1.0 else 0.0
                for (ms in 0..900 step 7) {
                    val t = ms / 1000.0 * 20
                    val expected = target + (0.4 - target) * (1 + t) * kotlin.math.exp(-t)
                    val frame = NativeCore.indexFrame(0.4f, open, width, ms / 1000f)
                    assertEquals(expected * width, frame * width.toDouble(), 0.011)
                }
            }
        }
    }
}
