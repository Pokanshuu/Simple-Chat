package com.simplechat.app.ui.chat

import org.junit.Assert.*
import org.junit.Test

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
