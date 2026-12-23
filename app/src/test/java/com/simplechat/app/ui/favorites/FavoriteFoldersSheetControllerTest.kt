package com.simplechat.app.ui.favorites

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust favorites
 * folder-sheet local state (`chat_ui::favorite_folders_sheet`, registry 21).
 */
class FavoriteFoldersSheetControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"checked":[],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native folder-sheet tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndStateDtoMatchRustWireShape() {
        val empty = FavoriteFoldersSheetStateDto()
        assertEquals(DEFAULT_JSON, FavoriteFoldersSheetJson.encodeToString(FavoriteFoldersSheetStateDto.serializer(), empty))
        assertEquals(empty, FavoriteFoldersSheetJson.decodeFromString(FavoriteFoldersSheetStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, FavoriteFoldersSheetJson.decodeFromString(FavoriteFoldersSheetStateDto.serializer(), "{}"))

        val full = FavoriteFoldersSheetStateDto(listOf("a", "b"), true, "f1", "f2", true, true)
        val encoded = FavoriteFoldersSheetJson.encodeToString(FavoriteFoldersSheetStateDto.serializer(), full)
        assertEquals(
            """{"checked":["a","b"],"creating":true,"renameTargetId":"f1","deleteTargetId":"f2","nameError":true,"closing":true}""",
            encoded,
        )
        assertEquals(full, FavoriteFoldersSheetJson.decodeFromString(FavoriteFoldersSheetStateDto.serializer(), encoded))
    }

    @Test
    fun seededInitializesCheckedAndSetCheckedNormalizes() {
        requireNative()
        val seeded = FavoriteFoldersSheetController.seeded(listOf("b", "a"))
        try {
            assertEquals(listOf("b", "a"), seeded.checked)
            assertEquals(
                """{"checked":["b","a"],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}""",
                seeded.saveJson(),
            )
            seeded.setChecked(listOf("b", "a", "b", "  ", "", "c"))
            assertEquals(listOf("b", "a", "c"), seeded.checked)
            seeded.setChecked(emptyList())
            assertEquals(emptyList<String>(), seeded.checked)
        } finally {
            seeded.close()
        }
    }

    @Test
    fun toggleAddsRemovesAndIgnoresBlankIds() {
        requireNative()
        val controller = FavoriteFoldersSheetController.seeded(listOf("a"))
        try {
            controller.toggle("b")
            assertEquals(listOf("a", "b"), controller.checked)
            controller.toggle("a")
            assertEquals(listOf("b"), controller.checked)
            val before = controller.state
            assertEquals(before, controller.toggle("   "))
            assertEquals(before, controller.toggle(""))
            assertEquals(before, controller.toggle("\t"))
        } finally {
            controller.close()
        }
    }

    @Test
    fun createRenameDeleteTargetsOpenReplaceAndClose() {
        requireNative()
        val controller = FavoriteFoldersSheetController()
        try {
            controller.openCreate()
            assertTrue(controller.creating)
            controller.openCreate()
            assertTrue(controller.creating)
            controller.closeCreate()
            assertFalse(controller.creating)

            controller.openRename("f1")
            assertEquals("f1", controller.renameTargetId)
            controller.openRename("f2")
            assertEquals("f2", controller.renameTargetId)
            val before = controller.state
            assertEquals(before, controller.openRename("  "))
            controller.closeRename()
            assertNull(controller.renameTargetId)

            controller.openDelete("f3")
            assertEquals("f3", controller.deleteTargetId)
            controller.openRename("f2")
            assertEquals("f2", controller.renameTargetId)
            assertEquals("f3", controller.deleteTargetId)
            controller.closeDelete()
            assertNull(controller.deleteTargetId)
            assertEquals("f2", controller.renameTargetId)
        } finally {
            controller.close()
        }
    }

    @Test
    fun nameErrorAndClosingLatchBehaveLikeTheSheet() {
        requireNative()
        val controller = FavoriteFoldersSheetController()
        try {
            controller.openCreate()
            controller.setNameError(true)
            assertTrue(controller.nameError && controller.creating)
            controller.setNameError(false)
            assertFalse(controller.nameError)
            assertTrue(controller.creating)

            controller.toggle("a")
            controller.beginClosing()
            assertTrue(controller.closing)
            val closing = controller.state
            assertEquals(closing, controller.beginClosing())
            // Opens/toggles are ignored once closing started.
            assertEquals(closing, controller.openCreate())
            assertEquals(closing, controller.openRename("f1"))
            assertEquals(closing, controller.openDelete("f1"))
            assertEquals(closing, controller.toggle("b"))
            assertEquals(listOf("a"), controller.checked)
            // Explicit close events still clear an open target.
            controller.closeRename()
            assertNull(controller.renameTargetId)
            controller.closeDelete()
            assertNull(controller.deleteTargetId)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndCloseForgetEverythingAndClosedControllerRejectsEvents() {
        requireNative()
        val controller = FavoriteFoldersSheetController.seeded(listOf("a"))
        try {
            controller.openCreate()
            controller.openRename("f1")
            controller.openDelete("f2")
            controller.setNameError(true)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertTrue(controller.checked.isEmpty())
            assertFalse(controller.creating || controller.nameError || controller.closing)
            assertNull(controller.renameTargetId)
            assertNull(controller.deleteTargetId)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.toggle("late"))
            assertNull(controller.openCreate())
            assertNull(controller.beginClosing())
            assertNull(controller.reset())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = FavoriteFoldersSheetController.seeded(listOf("a"))
        try {
            controller.openRename("f1")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"setChecked","ids":"a"}"""))
            assertNull(controller.dispatch("""{"type":"setChecked","ids":["a",7]}"""))
            assertNull(controller.dispatch("""{"type":"setNameError","value":"yes"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            assertEquals(before, controller.dispatch("""{"type":"openDelete"}"""))
            assertTrue(controller.dispatch("""{"type":"openDelete","folderId":"f2","future":1}""")?.deleteTargetId == "f2")
        } finally {
            controller.close()
        }

        val restored = FavoriteFoldersSheetController(
            """{"checked":["a"," ","a","b"],"renameTargetId":"  ","deleteTargetId":"f2","closing":true,"future":1}""",
        )
        try {
            assertEquals(listOf("a", "b"), restored.checked)
            assertNull(restored.renameTargetId)
            assertEquals("f2", restored.deleteTargetId)
            assertTrue(restored.closing)
        } finally {
            restored.close()
        }
        val corrupt = FavoriteFoldersSheetController("{not json")
        try {
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = FavoriteFoldersSheetController.seeded(listOf("x"))
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(FavoriteFoldersSheetController.saver.restore(encoded))
        try {
            assertEquals(listOf("x"), roundTrip.checked)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(FavoriteFoldersSheetController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = FavoriteFoldersSheetController()
        val b = FavoriteFoldersSheetController()
        try {
            a.toggle("a")
            b.toggle("b")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals(listOf("b"), b.checked)
            assertNull(a.toggle("late"))
        } finally {
            a.close()
            b.close()
        }
    }
}
