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
 * Cross-language contract + controller behaviour for Rust Favorites overlay
 * targets (`chat_ui::favorites_overlays`, the 20th independent UI registry).
 */
class FavoriteOverlaysControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"""
        const val MANAGE_JSON =
            """{"sheet":{"kind":"manage","favoriteId":null},"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"""
        const val SINGLE_JSON =
            """{"sheet":{"kind":"single","favoriteId":"f1"},"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native favorites overlay tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndStateDtoMatchRustWireShape() {
        val empty = FavoriteOverlaysStateDto()
        assertEquals(DEFAULT_JSON, FavoriteOverlaysJson.encodeToString(FavoriteOverlaysStateDto.serializer(), empty))
        assertEquals(empty, FavoriteOverlaysJson.decodeFromString(FavoriteOverlaysStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, FavoriteOverlaysJson.decodeFromString(FavoriteOverlaysStateDto.serializer(), "{}"))

        val manage = FavoriteOverlaysStateDto(sheet = FavoriteSheetDto("manage"))
        assertEquals(MANAGE_JSON, FavoriteOverlaysJson.encodeToString(FavoriteOverlaysStateDto.serializer(), manage))
        assertEquals(manage, FavoriteOverlaysJson.decodeFromString(FavoriteOverlaysStateDto.serializer(), MANAGE_JSON))

        val single = FavoriteOverlaysStateDto(sheet = FavoriteSheetDto("single", "f1"))
        assertEquals(SINGLE_JSON, FavoriteOverlaysJson.encodeToString(FavoriteOverlaysStateDto.serializer(), single))
        assertEquals(single, FavoriteOverlaysJson.decodeFromString(FavoriteOverlaysStateDto.serializer(), SINGLE_JSON))
    }

    @Test
    fun sheetVariantsReplaceEachOtherAndBlankSingleIsIgnored() {
        requireNative()
        val controller = FavoriteOverlaysController()
        try {
            controller.openSheetManage()
            assertEquals(MANAGE_JSON, controller.saveJson())
            assertEquals(FavoriteSheetDto("manage"), controller.sheet)

            controller.openSheetBatch()
            assertEquals("batch", controller.sheet?.kind)
            assertNull(controller.sheet?.favoriteId)

            val batch = controller.state
            assertEquals(batch, controller.openSheetSingle("  "))
            assertEquals("batch", controller.sheet?.kind)

            controller.openSheetSingle("f1")
            assertEquals(SINGLE_JSON, controller.saveJson())
            assertEquals("f1", controller.sheet?.favoriteId)
            assertEquals(FavoriteSheetDto("single", "f1"), controller.sheet)

            controller.closeSheet()
            assertNull(controller.sheet)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.closeSheet()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun targetIdsOpenReplaceCloseAndIgnoreBlank() {
        requireNative()
        val controller = FavoriteOverlaysController()
        try {
            controller.openNote("f2")
            assertEquals("f2", controller.noteTargetId)
            controller.openNote("f5")
            assertEquals("f5", controller.noteTargetId)
            val note = controller.state
            assertEquals(note, controller.openNote("   "))
            assertEquals(note, controller.openNote(""))

            controller.openDelete("f3")
            assertEquals("f3", controller.deleteTargetId)
            controller.openNote("f2") // restoring note after blank test
            controller.openViewer("f4")
            assertEquals("f4", controller.viewerFavoriteId)
            assertEquals("f3", controller.deleteTargetId)
            assertEquals("f2", controller.noteTargetId)
            assertEquals(controller.state, controller.openViewer(""))

            controller.closeNote()
            assertNull(controller.noteTargetId)
            assertEquals("f3", controller.deleteTargetId)
            assertEquals("f4", controller.viewerFavoriteId)
            controller.closeDelete()
            assertNull(controller.deleteTargetId)
            controller.closeViewer()
            assertNull(controller.viewerFavoriteId)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun booleansToggleIndependentlyAndIdempotently() {
        requireNative()
        val controller = FavoriteOverlaysController()
        try {
            controller.openFilterMenu()
            assertTrue(controller.filterMenuOpen)
            val menu = controller.state
            assertEquals(menu, controller.openFilterMenu())
            controller.openCreateFolder()
            controller.openBatchDelete()
            assertTrue(controller.filterMenuOpen && controller.creatingFolder && controller.batchDeleteOpen)

            controller.closeFilterMenu()
            assertFalse(controller.filterMenuOpen)
            assertTrue(controller.creatingFolder && controller.batchDeleteOpen)
            controller.closeCreateFolder()
            assertFalse(controller.creatingFolder)
            assertTrue(controller.batchDeleteOpen)
            controller.closeBatchDelete()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.closeBatchDelete()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetForgetsEverythingAndClosedControllerRejectsEvents() {
        requireNative()
        val controller = FavoriteOverlaysController()
        try {
            controller.openSheetSingle("f1")
            controller.openFilterMenu()
            controller.openCreateFolder()
            controller.openNote("f2")
            controller.openDelete("f3")
            controller.openViewer("f4")
            controller.openBatchDelete()
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.sheet)
            assertFalse(controller.filterMenuOpen || controller.creatingFolder || controller.batchDeleteOpen)
            assertNull(controller.noteTargetId)
            assertNull(controller.deleteTargetId)
            assertNull(controller.viewerFavoriteId)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.openSheetManage())
            assertNull(controller.openNote("late"))
            assertNull(controller.openViewer("late"))
            assertNull(controller.openBatchDelete())
            assertNull(controller.reset())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreAndSaverBehaveSafely() {
        requireNative()
        val controller = FavoriteOverlaysController()
        try {
            controller.openNote("f1")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"openSheet"}"""))
            assertNull(controller.dispatch("""{"type":"openSheet","kind":"nope"}"""))
            assertNull(controller.dispatch("""{"type":"openNote","favoriteId":7}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Missing note id is a valid blank no-op; unknown fields on valid events ignored.
            assertEquals(before, controller.dispatch("""{"type":"openNote"}"""))
            assertTrue(controller.dispatch("""{"type":"openBatchDelete","future":1}""")?.batchDeleteOpen == true)
            assertEquals("f1", controller.noteTargetId)
        } finally {
            controller.close()
        }

        val normalized = FavoriteOverlaysController(
            """{"sheet":{"kind":"single","favoriteId":" "},"noteTargetId":"","viewerFavoriteId":"f4","future":1}""",
        )
        try {
            assertNull(normalized.sheet)
            assertNull(normalized.noteTargetId)
            assertEquals("f4", normalized.viewerFavoriteId)
            assertEquals(
                """{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":"f4","batchDeleteOpen":false}""",
                normalized.saveJson(),
            )
        } finally {
            normalized.close()
        }
        val corrupt = FavoriteOverlaysController("{not json")
        try {
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = FavoriteOverlaysController()
        saved.openSheetSingle("f9")
        val encoded = saved.saveJson()
        val restored = checkNotNull(FavoriteOverlaysController.saver.restore(encoded))
        try {
            assertEquals(FavoriteSheetDto("single", "f9"), restored.sheet)
        } finally {
            restored.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(FavoriteOverlaysController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = FavoriteOverlaysController()
        val b = FavoriteOverlaysController()
        try {
            a.openCreateFolder()
            b.openSheetManage()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("manage", b.sheet?.kind)
            assertNull(a.openNote("late"))
        } finally {
            a.close()
            b.close()
        }
    }
}
