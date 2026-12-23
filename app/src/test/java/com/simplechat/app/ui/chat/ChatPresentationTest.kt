package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Contract + equivalence tests for the three stateless Rust chat-presentation
 * derivations (`chat_ui::chat_presentation`): share groups, multi-select delete
 * expansion and the rendered message-row list, reached through the real
 * `android-bridge` JNI functions `NativeCore.chatShareGroups`,
 * `NativeCore.chatDeletionMessageIds` and `NativeCore.chatMessageListEntries`.
 *
 * The DTO/wire and mapping tests run everywhere; the derivation tests require
 * `NativeCore.enabled` (`:android-app` always builds with `RUST_ENABLED=true`)
 * and skip via JUnit assumptions otherwise. The rules themselves are unit-tested
 * exhaustively in `crates/chat-ui/src/chat_presentation.rs`; these tests lock
 * the Kotlin boundary, the camelCase wire shape, the mapping back to the
 * original `UiMessage` objects (by id for groups / delete, by index for rows),
 * and the loud failure policy (never a silent empty result). The existing
 * `MessageShareTest` / `MessageDeletionTest` / `OutlineInteractionTest`
 * behavioural suites still run unchanged against the Rust implementation.
 */
class ChatPresentationTest {
    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; chat presentation tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun user(id: String, body: String = id) = UiMessage(id, MessageRole.USER, body)
    private fun answer(id: String, body: String = id) = UiMessage(id, MessageRole.ASSISTANT, body)

    private fun textAttachment(name: String = "note.txt") =
        Attachment(Attachment.Kind.TEXT, name, data = "附件内容")

    // ── Request DTO / wire contract (pure Kotlin, no native library) ─────────

    @Test
    fun shareGroupsAndDeletionRequestsMatchTheRustCamelCaseContract() {
        val messages = listOf(
            user("u1", "问题"),
            answer("a1", "  \n "),
            answer("a2", "答").copy(
                status = MessageStatus.STREAMING,
                attachments = listOf(textAttachment()),
            ),
            answer("a3", "写"),
        )
        // Field order and camelCase names mirror Rust `ShareGroupsRequest` /
        // `ShareMessageLite`; hasContent is content.isNotBlank() and
        // hasAttachments is attachments.isNotEmpty(), both evaluated in Kotlin.
        assertEquals(
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false},{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":false,"hasAttachments":false},{"id":"a2","role":"ASSISTANT","streaming":true,"hasContent":true,"hasAttachments":true},{"id":"a3","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            ChatPresentationJson.encodeToString(
                ChatShareGroupsRequestDto.serializer(),
                chatShareGroupsRequest(messages),
            ),
        )

        // The delete request reuses the same message DTO and appends selectedIds;
        // the set's iteration order is sent as-is (Rust only does membership).
        assertEquals(
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}],"selectedIds":["u1","ghost"]}""",
            ChatPresentationJson.encodeToString(
                ChatDeletionMessageIdsRequestDto.serializer(),
                chatDeletionMessageIdsRequest(listOf(user("u1", "问题")), linkedSetOf("u1", "ghost")),
            ),
        )
    }

    @Test
    fun messageListEntriesRequestMatchesTheRustCamelCaseContract() {
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q", parentId = "", variantCount = 2),
            UiMessage(
                "a0", MessageRole.ASSISTANT, "a",
                parentId = "u0", status = MessageStatus.STREAMING, variantCount = 3, deletedNavigation = true,
            ),
        )
        // Only the five fields the row derivation reads cross the bridge; the
        // field order mirrors Rust `ListEntryMessageLite` and selecting trails
        // the message array in `MessageListEntriesRequest`.
        assertEquals(
            """{"messages":[{"id":"u0","parentId":"","streaming":false,"variantCount":2,"deletedNavigation":false},{"id":"a0","parentId":"u0","streaming":true,"variantCount":3,"deletedNavigation":true}],"selecting":true}""",
            ChatPresentationJson.encodeToString(
                ChatMessageListEntriesRequestDto.serializer(),
                chatMessageListEntriesRequest(messages, selecting = true),
            ),
        )
    }

    // ── Raw JNI boundary: exact wire JSON, invalid requests → null ────────────

    @Test
    fun statelessJniFunctionsRoundTripTheExactWireJson() {
        requireNative()
        assertEquals(
            """{"groups":[{"id":"u1","messageIds":["u1","a1"],"available":true}]}""",
            NativeCore.chatShareGroups(
                """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false},{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            ),
        )
        assertEquals(
            """{"ids":["u1","a1"]}""",
            NativeCore.chatDeletionMessageIds(
                """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false},{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false}],"selectedIds":["u1"]}""",
            ),
        )
        assertEquals(
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":0,"lastOnPath":true,"footer":false,"separateActions":false}]}""",
            NativeCore.chatMessageListEntries(
                """{"messages":[{"id":"u1","parentId":"","streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}""",
            ),
        )
    }

    @Test
    fun invalidRequestsReturnNullFromTheRawJniFunctions() {
        requireNative()
        for (bad in listOf("", "   ", "not json", "{}", "[]", "null")) {
            assertNull("chatShareGroups($bad)", NativeCore.chatShareGroups(bad))
            assertNull("chatDeletionMessageIds($bad)", NativeCore.chatDeletionMessageIds(bad))
            assertNull("chatMessageListEntries($bad)", NativeCore.chatMessageListEntries(bad))
        }
        // Missing required fields / wrong field types are rejected per derivation.
        assertNull(
            NativeCore.chatShareGroups(
                """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}]}""",
            ),
        )
        assertNull(NativeCore.chatDeletionMessageIds("""{"messages":[],"selectedIds":"u1"}"""))
        assertNull(NativeCore.chatMessageListEntries("""{"messages":[],"selecting":"no"}"""))
    }

    // ── A. messageShareGroups through real JNI ────────────────────────────────

    @Test
    fun messageShareGroupsUsesRealJniForOrphansConsecutiveAnswersAndOrder() {
        requireNative()
        val messages = listOf(
            answer("orphan"), user("q1"), answer("a1"), answer("continued"), user("q2"), answer("a2"),
        )
        val groups = messageShareGroups(messages)
        assertEquals(listOf("orphan", "q1", "continued", "q2"), groups.map { it.id })
        assertEquals(
            listOf(
                listOf("orphan"),
                listOf("q1", "a1"),
                listOf("continued"),
                listOf("q2", "a2"),
            ),
            groups.map { group -> group.messages.map { it.id } },
        )
        // Mapping returns the original UiMessage instances in input order.
        assertSame(messages[0], groups[0].messages.single())
        assertSame(messages[1], groups[1].messages[0])
        assertSame(messages[2], groups[1].messages[1])
        assertSame(messages[3], groups[2].messages.single())
        assertSame(messages[5], groups[3].messages[1])
        assertTrue(groups.all { it.available })
    }

    @Test
    fun messageShareGroupsAvailabilityComesFromRustPerGroup() {
        requireNative()
        val messages = listOf(
            // q1: settled text exchange → available.
            user("q1"), answer("a1"),
            // q2: streaming answer → unavailable, without affecting q1.
            user("q2"), answer("a2").copy(status = MessageStatus.STREAMING),
            // q3: whitespace-only content and no attachment → unavailable.
            user("q3", "   \n\t"), answer("a3", "  "),
            // q4: whitespace-only text but an attachment → available.
            user("q4", " "), answer("a4", " ").copy(attachments = listOf(textAttachment())),
            // q5: streaming answer → unavailable, without affecting q4.
            user("q5"), answer("a5").copy(status = MessageStatus.STREAMING),
        )
        assertEquals(
            listOf("q1" to true, "q2" to false, "q3" to false, "q4" to true, "q5" to false),
            messageShareGroups(messages).map { it.id to it.available },
        )
    }

    @Test
    fun emptyInputYieldsEmptyResultsForAllThreeDerivations() {
        requireNative()
        assertTrue(messageShareGroups(emptyList()).isEmpty())
        assertTrue(deletionMessageIds(emptyList(), setOf("u1")).isEmpty())
        assertTrue(deletionMessageIds(emptyList(), emptySet()).isEmpty())
        assertTrue(messageListEntries(emptyList(), selecting = false).isEmpty())
        assertTrue(messageListEntries(emptyList(), selecting = true).isEmpty())
    }

    @Test
    fun directTwoArgumentGroupConstructionKeepsLegacyAvailability() {
        // MessageShareGroup(id, messages) is still constructed directly in
        // ChatScreen for per-message delete groups and excerpt quotes; those
        // ad-hoc groups must keep the old computed availability exactly.
        assertTrue(MessageShareGroup("q", listOf(user("q"))).available)
        assertFalse(MessageShareGroup("q", listOf(user("q").copy(status = MessageStatus.STREAMING))).available)
        assertFalse(MessageShareGroup("q", listOf(user("q", "  \n "))).available)
        assertTrue(
            MessageShareGroup(
                "q",
                listOf(user("q", " ").copy(attachments = listOf(textAttachment()))),
            ).available,
        )
        assertTrue(MessageShareGroup("q", listOf(user("q"), answer("a"))).available)
        // A non-blank answer keeps the group available even if the prompt is blank...
        assertTrue(MessageShareGroup("q", listOf(user("q", " "), answer("a"))).available)
        // ...but when every member is blank and there is no attachment it is not.
        assertFalse(MessageShareGroup("q", listOf(user("q", " "), answer("a", " "))).available)
    }

    @Test
    fun shareGroupAvailabilityIsStoredFromRustAndNotRecomputedFromMessages() {
        requireNative()
        val group = messageShareGroups(listOf(user("q1"), answer("a1"))).single()
        assertTrue(group.available)
        // `available` is the stored Rust result: changing the carried messages
        // through copy() does not re-evaluate it (the old computed property
        // would flip to false here), unless the flag itself is overridden.
        val blanked = group.copy(messages = listOf(user("q1", " "), answer("a1", " ")))
        assertTrue("available must be the stored Rust value, not recomputed on read", blanked.available)
        assertFalse(group.copy(available = false).available)
    }

    // ── B. deletionMessageIds through real JNI ────────────────────────────────

    @Test
    fun deletionMessageIdsUsesRealJniForPromptExpansionReplyOnlyAndOrphans() {
        requireNative()
        val messages = listOf(user("u1"), answer("a1"), answer("a1b"), user("u2"), answer("a2"))
        // A prompt brings its exchange, never the neighbouring orphan answer.
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1")))
        // Answers can be deleted alone; the prompt stays.
        assertEquals(setOf("a1"), deletionMessageIds(messages, setOf("a1")))
        assertEquals(setOf("a1b"), deletionMessageIds(messages, setOf("a1b")))
        assertEquals(setOf("a2"), deletionMessageIds(messages, setOf("a2")))
        // Multiple groups combine; empty selection and unknown ids yield nothing.
        assertEquals(setOf("u1", "a1", "a1b"), deletionMessageIds(messages, setOf("a1b", "u1")))
        assertEquals(emptySet<String>(), deletionMessageIds(messages, emptySet()))
        assertEquals(emptySet<String>(), deletionMessageIds(messages, setOf("ghost")))
    }

    @Test
    fun deletionMessageIdsKeepsGroupThenMessageOrderInALinkedHashSet() {
        requireNative()
        val messages = listOf(
            user("u1"), answer("a1"),
            user("u2"), answer("a2"),
            user("u3"), answer("a3"),
        )
        // Selection order is irrelevant; the result is a LinkedHashSet in group
        // order then message order (the old `out` insertion order).
        assertEquals(
            listOf("u1", "a1", "u2", "a2", "a3"),
            deletionMessageIds(messages, linkedSetOf("a3", "u2", "u1")).toList(),
        )
        assertEquals(listOf("a1", "a2"), deletionMessageIds(messages, setOf("a2", "a1")).toList())
        assertEquals(listOf("u1", "a1", "a2"), deletionMessageIds(messages, setOf("a2", "u1")).toList())
    }

    @Test
    fun deletionExpansionIgnoresStreamingAndBlankContent() {
        requireNative()
        val messages = listOf(
            user("u1", " ").copy(status = MessageStatus.STREAMING),
            answer("a1", " ").copy(status = MessageStatus.STREAMING),
            user("u2"),
            answer("a2"),
        )
        // deletionMessageIds never consulted `available`: streaming / blank
        // messages still expand and delete exactly like settled ones.
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1")))
        assertEquals(setOf("a1"), deletionMessageIds(messages, setOf("a1")))
        assertEquals(setOf("u2", "a2"), deletionMessageIds(messages, setOf("u2")))
    }

    // ── C. messageListEntries through real JNI ────────────────────────────────

    @Test
    fun messageListEntriesUsesRealJniForFootersSeparateActionsAndLastOnPath() {
        requireNative()
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0", variantCount = 2),
            UiMessage("a0", MessageRole.ASSISTANT, "a0"),
            UiMessage("u1", MessageRole.USER, "q1", variantCount = 3, status = MessageStatus.STREAMING),
        )
        val rows = messageListEntries(messages, selecting = false)
        // u0 (variant 2, settled) → main + footer; a0 → main; u1 (streaming) →
        // main only, without separateActions; u1 is the last input index.
        assertEquals(listOf("u0", "branch-footer:", "a0", "u1"), rows.map { it.key })
        assertEquals(listOf("u0", "u0", "a0", "u1"), rows.map { it.message.id })
        assertEquals(listOf(0, 0, 1, 2), rows.map { it.messageIndex })
        assertEquals(listOf(false, false, false, true), rows.map { it.lastOnPath })
        assertEquals(listOf(false, true, false, false), rows.map { it.footer })
        assertEquals(listOf(true, false, false, false), rows.map { it.separateActions })
        assertSame(messages[0], rows[0].message)
        assertSame(messages[0], rows[1].message)
        assertSame(messages[1], rows[2].message)
        assertSame(messages[2], rows[3].message)
        // Footer keys are `messageBranchKey(message)`; main keys are the id.
        assertTrue(rows.filter { it.footer }.all { it.key == messageBranchKey(it.message) })
        assertTrue(rows.filterNot { it.footer }.all { it.key == it.message.id })
    }

    @Test
    fun selectingSuppressesFootersAndOffersNoSeparateActions() {
        requireNative()
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0", variantCount = 2),
            UiMessage("a0", MessageRole.ASSISTANT, "a0", parentId = "u0"),
            // Last input is a deleted-navigation message: selecting emits no
            // row for it, and the rows before it are still not lastOnPath.
            UiMessage("u1", MessageRole.USER, "q1", variantCount = 5, deletedNavigation = true),
        )
        val rows = messageListEntries(messages, selecting = true)
        assertEquals(listOf("u0", "a0"), rows.map { it.key })
        assertEquals(listOf(0, 1), rows.map { it.messageIndex })
        assertTrue(rows.all { !it.footer && !it.separateActions })
        assertEquals(listOf(false, false), rows.map { it.lastOnPath })
    }

    @Test
    fun deletedNavigationRowsEmitOnlyTheirFooterWhenSettledWithVariants() {
        requireNative()
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0", variantCount = 2),
            UiMessage(
                "hidden", MessageRole.ASSISTANT, "",
                parentId = "u0", variantCount = 2, deletedNavigation = true,
            ),
            // deletedNavigation without variants emits no row at all.
            UiMessage("hidden-plain", MessageRole.USER, "", parentId = "u0", deletedNavigation = true),
            UiMessage("a0", MessageRole.ASSISTANT, "a0", parentId = "hidden"),
        )
        val rows = messageListEntries(messages, selecting = false)
        assertEquals(listOf("u0", "branch-footer:", "branch-footer:u0", "a0"), rows.map { it.key })
        assertEquals(listOf("u0", "u0", "hidden", "a0"), rows.map { it.message.id })
        assertEquals(listOf(0, 0, 1, 3), rows.map { it.messageIndex })
        assertEquals(listOf(false, false, false, true), rows.map { it.lastOnPath })
        assertEquals(listOf(false, true, true, false), rows.map { it.footer })
        assertEquals(listOf(true, false, false, false), rows.map { it.separateActions })
        assertSame(messages[1], rows[2].message)
        assertSame(messages[3], rows[3].message)
    }

    @Test
    fun lastOnPathFollowsTheFinalInputEvenWhenOnlyAFooterIsEmitted() {
        requireNative()
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0"),
            UiMessage(
                "hidden", MessageRole.ASSISTANT, "",
                parentId = "u0", variantCount = 2, deletedNavigation = true,
            ),
        )
        val rows = messageListEntries(messages, selecting = false)
        // The last input emits only its footer; that footer is lastOnPath and
        // the earlier main row is not.
        assertEquals(listOf("u0", "branch-footer:u0"), rows.map { it.key })
        assertEquals(listOf(false, true), rows.map { it.lastOnPath })
        assertEquals(listOf(false, true), rows.map { it.footer })
        assertEquals(listOf(false, false), rows.map { it.separateActions })
    }

    @Test
    fun messageListEntriesMapsRowsByIndexEvenWhenMessageIdsRepeat() {
        requireNative()
        val first = UiMessage("dup", MessageRole.USER, "first", variantCount = 2)
        val second = UiMessage("dup", MessageRole.ASSISTANT, "second", parentId = "other")
        val messages = listOf(first, second)
        val rows = messageListEntries(messages, selecting = false)
        // A lookup by id would return `first` (or `second`) for both rows; the
        // index mapping returns the exact message at messageIndex.
        assertEquals(listOf("dup", "branch-footer:", "dup"), rows.map { it.key })
        assertEquals(listOf(0, 0, 1), rows.map { it.messageIndex })
        assertSame(first, rows[0].message)
        assertSame(first, rows[1].message)
        assertSame(second, rows[2].message)
        assertEquals("second", rows[2].message.content)
        assertEquals(listOf(false, false, true), rows.map { it.lastOnPath })
        assertEquals(listOf(true, false, false), rows.map { it.separateActions })
    }

    // ── Mapping validation: broken native answers fail loudly ─────────────────

    @Test
    fun shareGroupMappingRejectsBrokenNativeAnswers() {
        val messages = listOf(user("u1"), answer("a1"))
        val nullFailure = assertThrows(IllegalStateException::class.java) {
            mapChatShareGroupsResponse(null, messages)
        }
        assertTrue(nullFailure.message!!.contains("returned null"))
        assertTrue(nullFailure.message!!.contains("messageShareGroups"))

        for (bad in listOf(
            "",
            "not json",
            "{}",
            // Missing the required `available` flag.
            """{"groups":[{"id":"u1","messageIds":["u1","a1"]}]}""",
        )) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapChatShareGroupsResponse(bad, messages)
            }
            assertTrue(failure.message!!.contains("messageShareGroups"))
            assertTrue(failure.message!!.contains("could not decode"))
        }

        // An empty group, an unknown id, a group id that is not the first
        // message id, and a response that omits or reorders an input message
        // are rejected rather than silently dropping messages from sharing.
        val contradictory = listOf(
            """{"groups":[{"id":"u1","messageIds":[],"available":true}]}""" to "has no messageIds",
            """{"groups":[{"id":"u1","messageIds":["u1","ghost"],"available":true}]}""" to "unknown message id",
            """{"groups":[{"id":"a1","messageIds":["u1","a1"],"available":true}]}""" to "not its first message id",
            """{"groups":[{"id":"u1","messageIds":["u1"],"available":true}]}""" to "exactly once in order",
            """{"groups":[{"id":"a1","messageIds":["a1"],"available":true},{"id":"u1","messageIds":["u1"],"available":true}]}""" to "exactly once in order",
        )
        for ((json, expected) in contradictory) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapChatShareGroupsResponse(json, messages)
            }
            assertTrue("expected \"$expected\" in ${failure.message}", failure.message!!.contains(expected))
            assertTrue(failure.message!!.contains("messageShareGroups"))
        }
    }

    @Test
    fun deletionMappingRejectsBrokenNativeAnswers() {
        val messages = listOf(user("u1"), answer("a1"))
        val nullFailure = assertThrows(IllegalStateException::class.java) {
            mapChatDeletionMessageIdsResponse(null, messages)
        }
        assertTrue(nullFailure.message!!.contains("returned null"))
        assertTrue(nullFailure.message!!.contains("deletionMessageIds"))

        for (bad in listOf("", "not json", "{}", """{"ids":"u1"}""")) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapChatDeletionMessageIdsResponse(bad, messages)
            }
            assertTrue(failure.message!!.contains("deletionMessageIds"))
            assertTrue(failure.message!!.contains("could not decode"))
        }

        val unknown = assertThrows(IllegalStateException::class.java) {
            mapChatDeletionMessageIdsResponse("""{"ids":["u1","ghost"]}""", messages)
        }
        assertTrue(unknown.message!!.contains("deletionMessageIds"))
        assertTrue(unknown.message!!.contains("not an input message"))
        assertTrue(unknown.message!!.contains("ghost"))

        // A valid response maps to an insertion-ordered set and hurts no one if
        // a broken native answer repeats an id: it is deduplicated.
        assertEquals(
            listOf("u1", "a1"),
            mapChatDeletionMessageIdsResponse("""{"ids":["u1","a1","u1"]}""", messages).toList(),
        )
    }

    @Test
    fun messageListEntryMappingRejectsBrokenNativeAnswers() {
        val messages = listOf(user("u1"), answer("a1"))
        val nullFailure = assertThrows(IllegalStateException::class.java) {
            mapChatMessageListEntriesResponse(null, messages)
        }
        assertTrue(nullFailure.message!!.contains("returned null"))
        assertTrue(nullFailure.message!!.contains("messageListEntries"))

        for (bad in listOf(
            "",
            "not json",
            "{}",
            // Missing the required footer / separateActions flags.
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":0,"lastOnPath":false}]}""",
        )) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapChatMessageListEntriesResponse(bad, messages)
            }
            assertTrue(failure.message!!.contains("messageListEntries"))
            assertTrue(failure.message!!.contains("could not decode"))
        }

        fun rejection(json: String, expected: String) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapChatMessageListEntriesResponse(json, messages)
            }
            assertTrue("expected \"$expected\" in ${failure.message}", failure.message!!.contains(expected))
            assertTrue(failure.message!!.contains("messageListEntries"))
        }
        // Index past the end and negative index.
        rejection(
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":2,"lastOnPath":false,"footer":false,"separateActions":false}]}""",
            "outside 0 until 2",
        )
        rejection(
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":-1,"lastOnPath":false,"footer":false,"separateActions":false}]}""",
            "outside 0 until 2",
        )
        // messageId does not match the message at the claimed index.
        rejection(
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":1,"lastOnPath":false,"footer":false,"separateActions":false}]}""",
            "messages[1].id is \"a1\"",
        )
        // Main-row key must be the message id.
        rejection(
            """{"entries":[{"key":"wrong","messageId":"u1","messageIndex":0,"lastOnPath":false,"footer":false,"separateActions":false}]}""",
            "expected \"u1\"",
        )

        // Footer key must be `messageBranchKey(message)` = "branch-footer:<parentId>".
        val variant = listOf(UiMessage("u1", MessageRole.USER, "q", parentId = "p0", variantCount = 2))
        val footerFailure = assertThrows(IllegalStateException::class.java) {
            mapChatMessageListEntriesResponse(
                """{"entries":[{"key":"branch-footer:wrong","messageId":"u1","messageIndex":0,"lastOnPath":true,"footer":true,"separateActions":false}]}""",
                variant,
            )
        }
        assertTrue(footerFailure.message!!.contains("messageListEntries"))
        assertTrue(footerFailure.message!!.contains("expected \"branch-footer:p0\""))
        assertEquals(
            "branch-footer:p0",
            mapChatMessageListEntriesResponse(
                """{"entries":[{"key":"branch-footer:p0","messageId":"u1","messageIndex":0,"lastOnPath":true,"footer":true,"separateActions":false}]}""",
                variant,
            ).single().key,
        )
    }

    // ── Failure policy + statelessness ────────────────────────────────────────

    @Test
    fun nativeDisabledFailsLoudlyInsteadOfReturningAnEmptyResult() {
        requireNative()
        // The production helpers read NativeCore.enabled (true in :android-app)
        // and pass; the test seam locks the disabled branch's message.
        requireChatPresentationNative("messageShareGroups", enabled = true)
        val failure = assertThrows(IllegalStateException::class.java) {
            requireChatPresentationNative("messageShareGroups", enabled = false)
        }
        assertTrue(failure.message!!.contains("messageShareGroups"))
        assertTrue(failure.message!!.contains("NativeCore.enabled is false"))
        assertTrue(failure.message!!.contains("RUST_ENABLED=false"))
    }

    @Test
    fun statelessDerivationsDoNotRetainStateBetweenCalls() {
        requireNative()
        val a = listOf(user("u1"), answer("a1"))
        val b = listOf(user("u2"), answer("a2").copy(parentId = "u2", variantCount = 2))
        val groups = messageShareGroups(a)
        val deleted = deletionMessageIds(a, setOf("u1"))
        val rows = messageListEntries(b, selecting = false)
        // Interleaved calls do not leak state: each result reflects only its
        // own request, and repeating a call gives the same answer.
        assertEquals(listOf("u1"), groups.map { it.id })
        assertEquals(setOf("u1", "a1"), deleted)
        assertEquals(listOf("u2", "a2", "branch-footer:u2"), rows.map { it.key })
        assertEquals(listOf("u2"), messageShareGroups(b).map { it.id })
        assertEquals(groups, messageShareGroups(a))
        assertTrue(messageShareGroups(emptyList()).isEmpty())
        assertTrue(messageListEntries(emptyList(), selecting = true).isEmpty())
    }
}
