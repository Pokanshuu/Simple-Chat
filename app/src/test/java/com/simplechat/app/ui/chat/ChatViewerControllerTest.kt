package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust chat image
 * viewer / pending-crop target (`chat_ui::chat_viewer`, registry 22).
 */
class ChatViewerControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"viewer":null,"cropIndex":null}"""
        const val MESSAGE_JSON =
            """{"viewer":{"source":"message","messageId":"m1","imageOrdinal":2,"imageIndex":null,"allowCrop":false},"cropIndex":null}"""
        const val PENDING_JSON =
            """{"viewer":{"source":"pending","messageId":null,"imageOrdinal":null,"imageIndex":1,"allowCrop":true},"cropIndex":null}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native chat viewer tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndTargetStateDtoMatchRustWireShape() {
        val empty = ChatViewerStateDto()
        assertEquals(DEFAULT_JSON, ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), empty))
        assertEquals(empty, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), "{}"))

        val message = ChatViewerStateDto(ChatViewerTargetDto("message", messageId = "m1", imageOrdinal = 2))
        assertEquals(MESSAGE_JSON, ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), message))
        assertEquals(message, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), MESSAGE_JSON))

        val pending = ChatViewerStateDto(ChatViewerTargetDto("pending", imageIndex = 1, allowCrop = true))
        assertEquals(PENDING_JSON, ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), pending))
        assertEquals(pending, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), PENDING_JSON))

        val cropping = ChatViewerStateDto(cropIndex = 4)
        assertEquals("""{"viewer":null,"cropIndex":4}""", ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), cropping))
        assertEquals(cropping, ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), """{"viewer":null,"cropIndex":4}"""))
    }

    @Test
    fun openMessageAndPendingReplaceEachOtherAndBlankMessageIsIgnored() {
        requireNative()
        val controller = ChatViewerController()
        try {
            controller.openMessage("m1", 2)
            assertEquals(MESSAGE_JSON, controller.saveJson())
            assertEquals("message", controller.viewer?.source)
            assertEquals("m1", controller.viewer?.messageId)
            assertEquals(2, controller.viewer?.imageOrdinal)
            assertNull(controller.viewer?.imageIndex)
            assertFalse(controller.viewer?.allowCrop ?: true)

            val before = controller.state
            assertEquals(before, controller.openMessage("   ", 0))
            assertEquals(MESSAGE_JSON, controller.saveJson())

            controller.openPending(1, allowCrop = true)
            assertEquals(PENDING_JSON, controller.saveJson())
            assertEquals("pending", controller.viewer?.source)
            assertEquals(1, controller.viewer?.imageIndex)
            assertTrue(controller.viewer?.allowCrop ?: false)
            assertNull(controller.viewer?.messageId)
            assertNull(controller.viewer?.imageOrdinal)

            controller.openPending(0, allowCrop = false)
            assertFalse(controller.viewer?.allowCrop ?: true)
            controller.openMessage("m9", 0)
            assertEquals("m9", controller.viewer?.messageId)
            assertEquals(0, controller.viewer?.imageOrdinal)
        } finally {
            controller.close()
        }
    }

    @Test
    fun dismissClearsOnlyViewerAndResetClearsEverything() {
        requireNative()
        val controller = ChatViewerController()
        try {
            controller.openPending(1, allowCrop = true)
            controller.dismissViewer()
            assertNull(controller.viewer)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.dismissViewer()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.openPending(2, allowCrop = true)
            controller.beginCrop()
            assertEquals("""{"viewer":null,"cropIndex":2}""", controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.cropIndex)
            assertNull(controller.viewer)
        } finally {
            controller.close()
        }
    }

    @Test
    fun beginCropMovesOnlyCroppablePendingTargetsAndFinishClears() {
        requireNative()
        val controller = ChatViewerController()
        try {
            // Message viewer cannot crop.
            controller.openMessage("m1", 2)
            val message = controller.state
            assertEquals(message, controller.beginCrop())
            assertEquals(MESSAGE_JSON, controller.saveJson())

            // Image-reference pending viewer (allowCrop=false) cannot crop.
            controller.openPending(2, allowCrop = false)
            val references = controller.state
            assertEquals(references, controller.beginCrop())
            assertEquals(2, controller.viewer?.imageIndex)

            // Plain pending viewer moves to cropIndex and clears viewer.
            controller.openPending(4, allowCrop = true)
            controller.beginCrop()
            assertNull(controller.viewer)
            assertEquals(4, controller.cropIndex)
            assertEquals("""{"viewer":null,"cropIndex":4}""", controller.saveJson())
            val cropping = controller.state
            assertEquals(cropping, controller.beginCrop())

            controller.finishCrop()
            assertNull(controller.cropIndex)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            controller.finishCrop()
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun openingAViewerClearsStaleCropIndex() {
        requireNative()
        val controller = ChatViewerController()
        try {
            controller.openPending(1, allowCrop = true)
            controller.beginCrop()
            assertEquals(1, controller.cropIndex)
            controller.openPending(2, allowCrop = false)
            assertNull(controller.cropIndex)
            assertEquals(2, controller.viewer?.imageIndex)

            controller.openPending(3, allowCrop = true)
            controller.beginCrop()
            controller.openMessage("m2", 0)
            assertNull(controller.cropIndex)
            assertEquals("m2", controller.viewer?.messageId)
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsRestoreAndSaverBehaveSafely() {
        requireNative()
        val controller = ChatViewerController()
        try {
            controller.openPending(1, allowCrop = true)
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"openMessage","messageId":"m1"}"""))
            assertNull(controller.dispatch("""{"type":"openPending","imageIndex":"1"}"""))
            assertNull(controller.dispatch("""{"type":"openPending","imageIndex":1,"allowCrop":"yes"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            // Missing messageId defaults blank -> valid no-op, state unchanged.
            assertEquals(before, controller.dispatch("""{"type":"openMessage","imageOrdinal":1}"""))
            // Unknown fields on valid events are ignored.
            assertTrue(controller.dispatch("""{"type":"openMessage","messageId":"m2","imageOrdinal":0,"future":1}""")?.viewer?.messageId == "m2")
        } finally {
            controller.close()
        }

        val normalized = ChatViewerController(
            """{"viewer":{"source":"message","messageId":"m1","imageOrdinal":1,"imageIndex":9,"allowCrop":true},"cropIndex":4,"future":1}""",
        )
        try {
            val viewer = checkNotNull(normalized.viewer)
            assertEquals("m1", viewer.messageId)
            assertEquals(1, viewer.imageOrdinal)
            assertNull(viewer.imageIndex)
            assertFalse(viewer.allowCrop)
            assertNull(normalized.cropIndex)
        } finally {
            normalized.close()
        }
        val dropped = ChatViewerController("""{"viewer":{"source":"message","messageId":"  ","imageOrdinal":0},"cropIndex":3}""")
        try {
            assertNull(dropped.viewer)
            assertEquals(3, dropped.cropIndex)
        } finally {
            dropped.close()
        }
        val corrupt = ChatViewerController("{not json")
        try {
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = ChatViewerController()
        saved.openMessage("m5", 1)
        val encoded = saved.saveJson()
        val restored = checkNotNull(ChatViewerController.saver.restore(encoded))
        try {
            assertEquals("m5", restored.viewer?.messageId)
            assertEquals(1, restored.viewer?.imageOrdinal)
        } finally {
            restored.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatViewerController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ChatViewerController()
        val b = ChatViewerController()
        try {
            a.openMessage("a", 0)
            b.openPending(1, allowCrop = true)
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.viewer)
            assertEquals(1, b.viewer?.imageIndex)
            assertNull(a.openMessage("late", 0))
            assertNull(a.beginCrop())
            assertNull(a.finishCrop())
            assertNull(a.reset())
        } finally {
            a.close()
            b.close()
        }
    }
}
