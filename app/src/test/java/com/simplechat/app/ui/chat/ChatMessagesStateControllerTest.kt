package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ImageRequest
import com.simplechat.app.data.NativeCore
import com.simplechat.app.net.ReplyBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract for the Rust-owned visible message list
 * (`chat_ui::chat_messages_state`, Round 178).
 */
class ChatMessagesStateControllerTest {
    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; message-list tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun richMessage(id: String): UiMessage = UiMessage(
        id = id,
        role = MessageRole.ASSISTANT,
        content = "你好",
        attachments = listOf(
            Attachment(
                kind = Attachment.Kind.IMAGE,
                name = "p.png",
                mime = "image/png",
                data = "",
                width = 10,
                height = 20,
                path = "p.png",
                fileId = "f1",
                fileEndpoint = "https://api.example",
                fileAccount = "acct",
                originalTextChars = 12,
                originalBytes = 34,
                remoteImage = true,
            ),
        ),
        reasoning = "想",
        reasoningSeconds = 2,
        reasoningDone = true,
        status = MessageStatus.STREAMING,
        model = "deepseek-flash",
        parentId = "u1",
        variantIndex = 1,
        variantCount = 2,
        ttftMs = 12,
        tps = 3.5f,
        timeline = listOf(
            ReplyBlock.Text(
                text = "hi",
                citations = listOf(com.simplechat.app.net.Citation("https://e", "E", "hi")),
            ),
        ),
        stopReason = "end_turn",
        tokensIn = 5,
        tokensOut = 6,
        cacheHitTokens = 1,
        imageGeneration = true,
        imageRequest = ImageRequest(
            prompt = "cat",
            modelId = "img",
            adapter = "GEMINI",
            independent = true,
            size = "1024x1024",
            aspectRatio = "1:1",
            geminiImageSize = "1K",
            usesReferences = true,
            referenceMessageId = "m0",
        ),
        createdAt = 99,
    )

    @Test
    fun intentsUpdateRustOwnedListAndPreserveFullMessageRoundTrip() {
        requireNative()
        val controller = ChatMessagesStateController()
        try {
            assertTrue(controller.messages.isEmpty())
            assertEquals(0L, controller.revision)

            val first = richMessage("m1")
            val second = UiMessage(id = "m2", role = MessageRole.USER, content = "next")
            assertTrue(controller.replaceAll(listOf(first, second)))
            assertEquals(listOf(first, second), controller.messages)
            assertEquals(1L, controller.revision)
            val snapshot = controller.snapshotJson()
            assertTrue(snapshot.contains("\"fileId\":\"f1\""))
            assertTrue(snapshot.contains("\"timeline\":[{\"type\":\"text\""))
            assertTrue(controller.messages[0] == first)

            val third = UiMessage(
                id = "m3",
                role = MessageRole.ASSISTANT,
                content = "",
                status = MessageStatus.STREAMING,
            )
            assertTrue(controller.append(third))
            assertEquals(listOf("m1", "m2", "m3"), controller.messages.map { it.id })
            assertEquals(2L, controller.revision)

            val patched = third.copy(content = "streamed", status = MessageStatus.DONE, ttftMs = 7)
            assertTrue(controller.replace("m3", patched))
            assertEquals(patched, controller.messages[2])
            assertEquals(2, controller.messages.indexOfFirst { it.id == "m3" })
            assertEquals(3L, controller.revision)
            assertFalse(controller.replace("missing", patched.copy(id = "missing")))
            assertEquals(3L, controller.revision)

            val restored = ChatMessagesStateController(restoreJson = controller.snapshotJson())
            try {
                assertEquals(controller.messages.toList(), restored.messages.toList())
                assertEquals(controller.revision, restored.revision)
                assertEquals(first, restored.messages[0])
            } finally {
                restored.close()
            }

            assertTrue(controller.clear())
            assertTrue(controller.messages.isEmpty())
            assertEquals(4L, controller.revision)
        } finally {
            controller.close()
        }
    }

    @Test
    fun replaceTargetsLastDuplicateIdLikeTheRustRule() {
        requireNative()
        val controller = ChatMessagesStateController()
        try {
            val first = UiMessage(id = "same", role = MessageRole.USER, content = "first")
            val second = UiMessage(id = "same", role = MessageRole.USER, content = "second")
            val third = UiMessage(id = "other", role = MessageRole.ASSISTANT, content = "other")
            assertTrue(controller.replaceAll(listOf(first, second, third)))
            val updated = second.copy(content = "patched")
            assertTrue(controller.replace("same", updated))
            assertEquals(listOf(first, updated, third), controller.messages)
            // The Rust snapshot is the canonical list and agrees with the mirror.
            val restored = ChatMessagesStateController(restoreJson = controller.snapshotJson())
            try {
                assertEquals(listOf(first, updated, third), restored.messages)
            } finally {
                restored.close()
            }
        } finally {
            controller.close()
        }
    }
}
