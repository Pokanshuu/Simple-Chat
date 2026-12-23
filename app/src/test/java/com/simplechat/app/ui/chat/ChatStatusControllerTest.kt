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
 * Cross-language contract + controller behaviour for the Rust chat transient
 * status (`chat_ui::chat_status`, the 17th independent stateful UI registry).
 */
class ChatStatusControllerTest {
    private companion object {
        const val DEFAULT_JSON =
            """{"attachError":null,"speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"""
        const val ATTACH_JSON =
            """{"attachError":"read failed","speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"""
        const val FULL_JSON =
            """{"attachError":"read failed","speechError":"tts","fileUploads":2,"voiceCancelling":true,"voiceTapMode":true}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native chat status tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    @Test
    fun defaultAndStateDtoMatchRustWireShape() {
        val empty = ChatStatusStateDto()
        assertEquals(DEFAULT_JSON, ChatStatusJson.encodeToString(ChatStatusStateDto.serializer(), empty))
        assertEquals(empty, ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), "{}"))

        val full = ChatStatusStateDto("read failed", "tts", 2, true, true)
        assertEquals(FULL_JSON, ChatStatusJson.encodeToString(ChatStatusStateDto.serializer(), full))
        assertEquals(full, ChatStatusJson.decodeFromString(ChatStatusStateDto.serializer(), FULL_JSON))

        // Missing fields default; unknown fields ignored.
        val future = ChatStatusJson.decodeFromString(
            ChatStatusStateDto.serializer(),
            """{"future":1,"attachError":"e","fileUploads":4}""",
        )
        assertEquals(ChatStatusStateDto(attachError = "e", fileUploads = 4), future)
    }

    @Test
    fun errorBannersSetClearIndependentlyAndPassTextVerbatim() {
        requireNative()
        val controller = ChatStatusController()
        try {
            controller.setAttachError("read failed")
            assertEquals(ATTACH_JSON, controller.saveJson())
            assertEquals("read failed", controller.attachError)
            assertNull(controller.speechError)

            controller.setSpeechError("tts")
            assertEquals("tts", controller.speechError)
            assertEquals("read failed", controller.attachError)

            // Blank / null clear only their own banner.
            controller.setSpeechError("   ")
            assertNull(controller.speechError)
            assertEquals("read failed", controller.attachError)
            controller.setAttachError(null)
            assertNull(controller.attachError)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            // Non-blank strings are kept verbatim (not trimmed).
            controller.setAttachError("  keep me  ")
            assertEquals("  keep me  ", controller.attachError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun uploadCounterIncrementsDecrementsAndSaturatesAtZero() {
        requireNative()
        val controller = ChatStatusController()
        try {
            assertNull(controller.endFileUpload()?.takeIf { it.fileUploads != 0 })
            assertEquals(0, controller.fileUploads)
            controller.beginFileUpload()
            controller.beginFileUpload()
            assertEquals(2, controller.fileUploads)
            assertTrue(controller.saveJson().contains(""""fileUploads":2"""))
            controller.endFileUpload()
            assertEquals(1, controller.fileUploads)
            controller.endFileUpload()
            controller.endFileUpload()
            assertEquals(0, controller.fileUploads)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun voiceFlagsToggleIndependentlyAndResetTogetherWithoutTouchingOtherFields() {
        requireNative()
        val controller = ChatStatusController()
        try {
            controller.setAttachError("e")
            controller.beginFileUpload()
            controller.setVoiceCancelling(true)
            assertTrue(controller.voiceCancelling)
            assertFalse(controller.voiceTapMode)

            controller.setVoiceTapMode(true)
            assertTrue(controller.voiceCancelling)
            assertTrue(controller.voiceTapMode)

            controller.setVoiceCancelling(false)
            assertFalse(controller.voiceCancelling)
            assertTrue(controller.voiceTapMode)

            controller.setVoiceCancelling(true)
            controller.resetVoice()
            assertFalse(controller.voiceCancelling)
            assertFalse(controller.voiceTapMode)
            // Errors and upload count survive a voice reset.
            assertEquals("e", controller.attachError)
            assertEquals(1, controller.fileUploads)
        } finally {
            controller.close()
        }
    }

    @Test
    fun resetAndCloseClearEverythingAndAreIdempotent() {
        requireNative()
        val controller = ChatStatusController()
        fun fill() {
            controller.setAttachError("read failed")
            controller.setSpeechError("tts")
            controller.beginFileUpload()
            controller.beginFileUpload()
            controller.setVoiceCancelling(true)
            controller.setVoiceTapMode(true)
        }
        try {
            fill()
            assertEquals(FULL_JSON, controller.saveJson())
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.attachError)
            assertNull(controller.speechError)
            assertEquals(0, controller.fileUploads)
            assertFalse(controller.voiceCancelling)
            assertFalse(controller.voiceTapMode)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            fill()
            controller.close()
            assertTrue(controller.closed)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertNull(controller.setAttachError("late"))
            assertNull(controller.beginFileUpload())
            assertNull(controller.resetVoice())
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        requireNative()
        val controller = ChatStatusController()
        try {
            controller.setAttachError("a")
            controller.beginFileUpload()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"setAttachError","message":7}"""))
            assertNull(controller.dispatch("""{"type":"setSpeechError","message":["x"]}"""))
            assertNull(controller.dispatch("""{"type":"setVoiceCancelling","value":"yes"}"""))
            assertNull(controller.dispatch("""{"type":"setVoiceTapMode","value":1}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)

            // Missing optional message clears; unknown fields on valid events are ignored.
            assertNull(controller.dispatch("""{"type":"setAttachError"}""")?.attachError)
            assertEquals(1, controller.fileUploads)
            val next = controller.dispatch("""{"type":"beginFileUpload","future":1}""")
            assertEquals(2, next?.fileUploads)
            assertNull(controller.attachError)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripsAfterClose() {
        requireNative()
        val normalized = ChatStatusController(
            """{"attachError":"  ","speechError":"tts","fileUploads":2,"voiceCancelling":true,"future":true}""",
        )
        try {
            assertNull(normalized.attachError)
            assertEquals("tts", normalized.speechError)
            assertEquals(2, normalized.fileUploads)
            assertTrue(normalized.voiceCancelling)
            assertFalse(normalized.voiceTapMode)
            assertEquals(
                """{"attachError":null,"speechError":"tts","fileUploads":2,"voiceCancelling":true,"voiceTapMode":false}""",
                normalized.saveJson(),
            )
        } finally {
            normalized.close()
        }

        val corrupt = ChatStatusController("{not json")
        try {
            assertEquals(ChatStatusStateDto(), corrupt.state)
        } finally {
            corrupt.close()
        }

        val saved = ChatStatusController(ATTACH_JSON)
        val encoded = saved.saveJson()
        assertEquals(ATTACH_JSON, encoded)
        val restored = checkNotNull(ChatStatusController.saver.restore(encoded))
        try {
            assertEquals("read failed", restored.attachError)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(ChatStatusController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = ChatStatusController()
        val b = ChatStatusController()
        try {
            a.setAttachError("a")
            b.setSpeechError("b")
            a.close()
            assertNull(a.attachError)
            assertFalse(b.closed)
            assertEquals("b", b.speechError)
        } finally {
            a.close()
            b.close()
        }
    }
}
