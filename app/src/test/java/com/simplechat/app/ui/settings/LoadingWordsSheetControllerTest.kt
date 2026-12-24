package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Cross-language contract + lifecycle for Rust `chat_ui::loading_words_sheet` (registry 29). */
class LoadingWordsSheetControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"editingWord":null,"deletingWord":null}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native loading-words sheet tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndEditTargetsPreserveMeaningfulEmptyAddMode() {
        requireNative()
        val controller = LoadingWordsSheetController()
        try {
            assertNull(controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                LoadingWordsSheetJson.encodeToString(LoadingWordsSheetStateDto.serializer(), controller.state),
            )
            assertEquals(
                LoadingWordsSheetStateDto(),
                LoadingWordsSheetJson.decodeFromString(LoadingWordsSheetStateDto.serializer(), DEFAULT_JSON),
            )

            controller.editWord("")
            assertEquals("", controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals("""{"editingWord":"","deletingWord":null}""", controller.saveJson())
            controller.editWord("Loading")
            assertEquals("Loading", controller.editingWord)
            assertEquals("""{"editingWord":"Loading","deletingWord":null}""", controller.saveJson())
            controller.editWord("")
            assertEquals("", controller.editingWord)
            controller.closeEdit()
            assertNull(controller.editingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.closeEdit())
        } finally {
            controller.close()
        }
    }

    @Test
    fun deleteTargetAndMutualExclusion() {
        requireNative()
        val controller = LoadingWordsSheetController()
        try {
            controller.editWord("Loading")
            controller.deleteWord("Loading")
            assertNull(controller.editingWord)
            assertEquals("Loading", controller.deletingWord)
            assertEquals("""{"editingWord":null,"deletingWord":"Loading"}""", controller.saveJson())

            controller.editWord("")
            assertNull(controller.deletingWord)
            assertEquals("", controller.editingWord)
            // Close-delete while editing is a no-op.
            assertEquals(controller.state, controller.closeDelete())
            // A fresh delete target closes the editor again.
            controller.deleteWord("Thinking")
            assertNull(controller.editingWord)
            assertEquals("Thinking", controller.deletingWord)
            controller.closeDelete()
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun blankDeleteWordDropsTargetAndWhitespaceEditBecomesAdd() {
        requireNative()
        val controller = LoadingWordsSheetController()
        try {
            controller.editWord("Loading")
            controller.deleteWord("   ")
            assertNull(controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.editWord("   ")
            assertEquals("", controller.editingWord)
            assertEquals("""{"editingWord":"","deletingWord":null}""", controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndClosedControllerAreIdempotent() {
        requireNative()
        val controller = LoadingWordsSheetController()
        try {
            controller.deleteWord("Loading")
            controller.reset()
            assertNull(controller.editingWord)
            assertNull(controller.deletingWord)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(controller.state, controller.reset())
            controller.editWord("Loading")
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.editWord("late"))
            assertNull(controller.deleteWord("late"))
            assertNull(controller.closeEdit())
            assertNull(controller.closeDelete())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreSaverAndIndependentControllers() {
        requireNative()
        val controller = LoadingWordsSheetController()
        try {
            controller.editWord("Loading")
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"editWord"}"""))
            assertNull(controller.dispatch("""{"type":"editWord","word":7}"""))
            assertNull(controller.dispatch("""{"type":"deleteWord"}"""))
            assertNull(controller.dispatch("""{"type":"deleteWord","word":false}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Unknown fields on valid events are ignored; closeEdit applies normally.
            controller.dispatch("""{"type":"closeEdit","future":1}""")
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = LoadingWordsSheetController(
            """{"editingWord":"Loading","deletingWord":"Thinking","future":1}""",
        )
        try {
            // Conflict keeps the edit target and drops the delete target.
            assertEquals("Loading", restored.editingWord)
            assertNull(restored.deletingWord)
            assertEquals("""{"editingWord":"Loading","deletingWord":null}""", restored.saveJson())
        } finally {
            restored.close()
        }
        val add = LoadingWordsSheetController("""{"editingWord":"  ","deletingWord":null}""")
        try {
            assertEquals("", add.editingWord)
        } finally {
            add.close()
        }
        for (bad in listOf(
            "",
            "  ",
            "[]",
            "{not json",
            """{"editingWord":7}""",
            """{"deletingWord":false}""",
        )) {
            val fallback = LoadingWordsSheetController(bad)
            try {
                assertEquals(DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = LoadingWordsSheetController()
        saved.deleteWord("Thinking")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(LoadingWordsSheetController.saver.restore(encoded))
        try {
            assertNull(roundTrip.editingWord)
            assertEquals("Thinking", roundTrip.deletingWord)
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(LoadingWordsSheetController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = LoadingWordsSheetController()
        val b = LoadingWordsSheetController()
        try {
            a.editWord("")
            b.deleteWord("Thinking")
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("Thinking", b.deletingWord)
            assertNull(a.editWord("late"))
        } finally {
            a.close()
            b.close()
        }
    }
}
