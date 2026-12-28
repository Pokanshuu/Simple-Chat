package com.simplechat.app.db

import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for the Rust-planned delete/trash transactions
 * (`chat_ui::message_trash`, Round 182).
 */
class MessageTrashPlannerTest {
    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; message trash tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun light(
        id: String,
        parentId: String = "",
        role: String = "user",
        active: Boolean = false,
        visible: Boolean = true,
        variantIndex: Int = 0,
        trashedAt: Long? = null,
        trashOperationId: String? = null,
        isDeletedNode: Boolean = false,
    ) = MessageLight(
        id = id,
        parentId = parentId,
        variantIndex = variantIndex,
        active = active,
        role = role,
        status = "DONE",
        createdAt = 0,
        trashedAt = trashedAt,
        trashOperationId = trashOperationId,
        isDeletedNode = isDeletedNode,
    )

    @Test
    fun deletePlanExpandsVersionsAndInvalidatesCompactions() {
        requireNative()
        val tree = listOf(
            light("u1", active = true),
            light("a1", "u1", "assistant", active = true),
            light("a2", "u1", "assistant", variantIndex = 1),
            light("u2", "a1", active = true),
        )
        val plan = MessageTrashPlanner.planDelete(
            rows = tree,
            selected = setOf("a1"),
            scope = MessageDeletionScope.ALL_VERSIONS,
            compactions = listOf("c1" to "a1", "c2" to "u2"),
        )
        assertEquals(listOf("a1", "a2"), plan.trashIds)
        assertEquals(listOf("c1", "c2"), plan.compactionIds)
    }

    @Test
    fun purgeRepairsNavigationAndRestoreKeepsTombstoneRules() {
        requireNative()
        val purgeTree = listOf(
            light("u1", active = true),
            light(
                "a1", "u1", "assistant", active = true, visible = false,
                trashedAt = 10, trashOperationId = "op1", isDeletedNode = true,
            ),
            light("a1b", "u1", "assistant", variantIndex = 1),
        )
        val purge = MessageTrashPlanner.planChange(purgeTree, setOf("op1"), restore = false)
        assertEquals(listOf("a1"), purge.targetIds)
        assertEquals(listOf("a1"), purge.deleteIds)
        assertEquals(listOf(MessageTrashPlanner.ActivationDto("a1b", "u1")), purge.activations)

        val restoreTree = listOf(
            light("u1", active = true),
            light(
                "a1", "u1", "assistant", active = true, visible = false,
                trashedAt = 10, trashOperationId = "op1", isDeletedNode = true,
            ),
        )
        val restore = MessageTrashPlanner.planChange(restoreTree, setOf("op1"), restore = true)
        assertEquals(listOf("a1"), restore.targetIds)
        assertTrue(restore.deleteIds.isEmpty())
        assertTrue(restore.activations.isEmpty())
    }
}
