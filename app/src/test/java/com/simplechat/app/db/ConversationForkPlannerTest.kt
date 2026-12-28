package com.simplechat.app.db

import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for Rust-planned conversation forks
 * (`chat_ui::conversation_fork`, Round 186).
 */
class ConversationForkPlannerTest {
    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; fork plan tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun light(
        id: String,
        parentId: String = "",
        active: Boolean = false,
        variantIndex: Int = 0,
        trashedAt: Long? = null,
        isDeletedNode: Boolean = false,
    ) = MessageLight(
        id = id,
        parentId = parentId,
        variantIndex = variantIndex,
        active = active,
        role = "user",
        status = "DONE",
        createdAt = 0,
        trashedAt = trashedAt,
        isDeletedNode = isDeletedNode,
    )

    private fun plan(
        rows: List<MessageLight>,
        title: String = "Plan",
        taken: List<String> = emptyList(),
        newIds: List<String> = rows.mapIndexed { index, _ -> "n${index + 1}" },
        suffix: String = "（副本）",
        suffixN: String = "（副本 %1\$d）",
        from: String = "u2",
    ) = ConversationForkPlanner.plan(
        fromMessageId = from,
        rows = rows,
        title = title,
        takenTitles = taken,
        forkSuffix = suffix,
        forkSuffixN = suffixN,
        newMessageIds = newIds,
    )

    @Test
    fun planSelectsActivePrefixAndDropsTrashOrTombstones() {
        requireNative()
        val rows = listOf(
            light("u1", active = true),
            light("a1", parentId = "u1", active = true),
            light("u2", parentId = "a1", active = true),
            light("a2", parentId = "u2", active = true),
            light("old", parentId = "a1", active = false),
            light("u1b", active = false, variantIndex = 1),
            light("trash", parentId = "u2", active = false, variantIndex = 1, trashedAt = 9),
            light("tomb", parentId = "u2", active = false, variantIndex = 2, isDeletedNode = true),
        )
        val result = plan(rows, taken = listOf("Plan"))!!
        assertEquals("Plan（副本）", result.title)
        assertEquals(
            listOf(
                ConversationForkPlanner.Link("u1", "n1", ""),
                ConversationForkPlanner.Link("a1", "n2", "n1"),
                ConversationForkPlanner.Link("u2", "n3", "n2"),
            ),
            result.links,
        )

        assertNull(plan(rows, from = "old"))
        assertNull(plan(rows, from = "trash"))
        assertNull(plan(rows, from = "tomb"))
    }

    @Test
    fun planStripsBundledSuffixesAndNumbersCopies() {
        requireNative()
        val rows = listOf(light("u1", active = true), light("u2", parentId = "u1", active = true))
        val taken = listOf("周末计划", "周末计划（副本）", "周末计划（副本 2）")
        assertEquals(
            "周末计划（副本 3）",
            plan(rows, title = "周末计划（副本 2）", taken = taken)!!.title,
        )
        assertEquals(
            "Weekend(copy 2)",
            plan(
                rows,
                title = "Weekend(copy)",
                taken = listOf("Weekend", "Weekend(copy)"),
                suffix = "(copy)",
                suffixN = "(copy %1\$d)",
            )!!.title,
        )
        // A title that is only a copy suffix is preserved before numbering.
        assertEquals(
            "(copy)(copy)",
            plan(
                rows,
                title = "(copy)",
                taken = listOf("(copy)"),
                suffix = "(copy)",
                suffixN = "(copy %1\$d)",
            )!!.title,
        )
    }

    @Test
    fun planRejectsShortIdBatchEmptyPathAndMalformedJson() {
        requireNative()
        val rows = listOf(
            light("u1", active = true),
            light("a1", parentId = "u1", active = true),
            light("u2", parentId = "a1", active = true),
        )
        assertNull(plan(rows, newIds = listOf("n1", "n2")))
        assertNull(plan(emptyList()))
        assertNull(NativeCore.conversationForkPlan("not json"))
        assertNull(NativeCore.conversationForkPlan("""{"fromMessageId":"u2"}"""))
    }
}
