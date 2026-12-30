package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM outline tests: the old `OutlineInteractionTest` cases plus the two
 * former Rust `chat_ui::outline` tests (folded into `outlineSections` used by
 * the message-index derivation).
 */
class OutlineInteractionTest {
    // `buildMessageIndexEntries` resolves every label lambda eagerly for the
    // derivation. Pure JVM tests have no Android Resources, so pass the same
    // explicit Chinese labels as MessageIndexModelTest.
    private val zhLabels = MessageIndexLabels(
        empty = { "（无内容）" },
        attachments = { count -> "（附件 $count）" },
        image = { "（图片）" },
        file = { name -> "（文件·$name）" },
    )

    private val question = OutlineRow(heading = true, hidden = false, starred = false)
    private val answer = OutlineRow(heading = false, hidden = false, starred = true)

    // ── Rust port: outline.rs (2 tests) ──────────────────────────────────────

    @Test
    fun trailing_stars_belong_to_nearest_heading() {
        assertEquals(
            listOf(
                OutlineSection(index = 1, starred = false),
                OutlineSection(index = 2, starred = true),
                OutlineSection(index = 5, starred = false),
            ),
            outlineSections(listOf(answer, question, question, answer, answer, question)),
        )
        assertTrue(outlineSections(listOf(answer)).isEmpty())
    }

    @Test
    fun invisible_headings_are_boundaries_not_jump_targets() {
        assertEquals(
            listOf(
                OutlineSection(index = 0, starred = false),
                OutlineSection(index = 3, starred = true),
            ),
            outlineSections(
                listOf(
                    question,
                    question.copy(hidden = true),
                    answer,
                    question.copy(starred = true),
                ),
            ),
        )
    }

    // ── Old OutlineInteractionTest cases ─────────────────────────────────────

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
}
