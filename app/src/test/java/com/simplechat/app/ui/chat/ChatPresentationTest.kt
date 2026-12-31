package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.core.chatDeletionMessageIdsResponse
import com.simplechat.core.chatMessageListEntriesResponse
import com.simplechat.core.chatShareGroupsResponse
import com.simplechat.core.chatSingleMessageGroupsResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the chat-presentation derivations: share groups,
 * multi-select delete expansion and the rendered message-row list.
 *
 * The rules live in Rust (`p13_content::chat_presentation`); these tests call
 * the real UniFFI exports (`chatShareGroupsResponse`,
 * `chatDeletionMessageIdsResponse`, `chatMessageListEntriesResponse`,
 * `chatSingleMessageGroupsResponse`, `chatShareGroupAvailable`), so the 40 old
 * vectors (A/B/C rule matrices,
 * role-string edge cases, unknown-field handling, strict malformed-request
 * rejection and the camelCase wire shapes) are FFI contract checks now. The
 * host-side boundary tests remain: request builders + JSON encoding, strict
 * response decoding, wrapper mapping back to the original `UiMessage` objects,
 * stored availability, mapping validation and statelessness.
 */
class ChatPresentationTest {
    private data class Row(
        val key: String,
        val messageId: String,
        val messageIndex: Int,
        val lastOnPath: Boolean,
        val footer: Boolean,
        val separateActions: Boolean,
    )

    // ── Builders ─────────────────────────────────────────────────────────────

    private fun lite(
        id: String,
        role: String = "ASSISTANT",
        streaming: Boolean = false,
        hasContent: Boolean = true,
        hasAttachments: Boolean = false,
    ) = ChatShareMessageDto(id, role, streaming, hasContent, hasAttachments)

    private fun userLite(id: String) = lite(id, role = "USER")
    private fun assistantLite(id: String, role: String = "ASSISTANT") = lite(id, role = role)
    private fun withRole(message: ChatShareMessageDto, role: String) = message.copy(role = role)
    private fun streaming(message: ChatShareMessageDto) = message.copy(streaming = true)
    private fun blank(message: ChatShareMessageDto) = message.copy(hasContent = false)
    private fun attached(message: ChatShareMessageDto) = message.copy(hasAttachments = true)

    private fun listMessage(id: String, parentId: String) =
        ChatListEntryMessageDto(id, parentId, streaming = false, variantCount = 1, deletedNavigation = false)

    private fun withVariants(message: ChatListEntryMessageDto, variantCount: Int) =
        message.copy(variantCount = variantCount)

    private fun streamingRow(message: ChatListEntryMessageDto) = message.copy(streaming = true)
    private fun deletedNavigation(message: ChatListEntryMessageDto) = message.copy(deletedNavigation = true)

    private fun user(id: String, body: String = id) = UiMessage(id, MessageRole.USER, body)
    private fun answer(id: String, body: String = id) = UiMessage(id, MessageRole.ASSISTANT, body)

    private fun textAttachment(name: String = "note.txt") =
        Attachment(Attachment.Kind.TEXT, name, data = "附件内容")

    // ── UniFFI helpers ───────────────────────────────────────────────────────
    // Requests go through the same typed DTOs + ChatPresentationJson encoding
    // the production adapters use; responses are decoded strictly and mapped.

    private fun rawShareGroups(messages: List<ChatShareMessageDto>): String? =
        chatShareGroupsResponse(
            ChatPresentationJson.encodeToString(
                ChatShareGroupsRequestDto.serializer(),
                ChatShareGroupsRequestDto(messages),
            ),
        )

    private fun rawDeletion(messages: List<ChatShareMessageDto>, selected: List<String>): String? =
        chatDeletionMessageIdsResponse(
            ChatPresentationJson.encodeToString(
                ChatDeletionMessageIdsRequestDto.serializer(),
                ChatDeletionMessageIdsRequestDto(messages, selected),
            ),
        )

    private fun rawEntries(messages: List<ChatListEntryMessageDto>, selecting: Boolean): String? =
        chatMessageListEntriesResponse(
            ChatPresentationJson.encodeToString(
                ChatMessageListEntriesRequestDto.serializer(),
                ChatMessageListEntriesRequestDto(messages, selecting),
            ),
        )

    private fun shareGroupsFromRaw(json: String): ChatShareGroupsResponseDto? =
        chatShareGroupsResponse(json)?.let(::decodeChatShareGroupsResponse)

    private fun deletionFromRaw(json: String): ChatDeletionMessageIdsResponseDto? =
        chatDeletionMessageIdsResponse(json)?.let(::decodeChatDeletionMessageIdsResponse)

    private fun entriesFromRaw(json: String): ChatMessageListEntriesResponseDto? =
        chatMessageListEntriesResponse(json)?.let(::decodeChatMessageListEntriesResponse)

    private fun shareGroups(messages: List<ChatShareMessageDto>): ChatShareGroupsResponseDto =
        checkNotNull(decodeChatShareGroupsResponse(checkNotNull(rawShareGroups(messages))))

    private fun shape(response: ChatShareGroupsResponseDto): List<Triple<String, List<String>, Boolean>> =
        response.groups.map { Triple(it.id, it.messageIds, it.available) }

    private fun availability(response: ChatShareGroupsResponseDto): List<Boolean> =
        response.groups.map { it.available }

    private fun deletedResponse(
        messages: List<ChatShareMessageDto>,
        selected: List<String>,
    ): ChatDeletionMessageIdsResponseDto =
        checkNotNull(decodeChatDeletionMessageIdsResponse(checkNotNull(rawDeletion(messages, selected))))

    private fun deleted(messages: List<ChatShareMessageDto>, selected: List<String>): List<String> =
        deletedResponse(messages, selected).ids

    private fun entries(
        messages: List<ChatListEntryMessageDto>,
        selecting: Boolean,
    ): ChatMessageListEntriesResponseDto =
        checkNotNull(decodeChatMessageListEntriesResponse(checkNotNull(rawEntries(messages, selecting))))

    private fun rows(response: ChatMessageListEntriesResponseDto): List<Row> =
        response.entries.map { Row(it.key, it.messageId, it.messageIndex, it.lastOnPath, it.footer, it.separateActions) }

    // ═════════════════════════════════════════════════════════════════════════
    // A. messageShareGroups — Rust chat_presentation.rs tests 1..12
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun share_groups_wire_shape_is_locked_camel_case() {
        val request = ChatShareGroupsRequestDto(
            listOf(
                lite("q1", role = "USER", streaming = false, hasContent = true, hasAttachments = false),
                lite("a1", role = "ASSISTANT", streaming = false, hasContent = false, hasAttachments = true),
            ),
        )
        assertEquals(
            ChatShareGroupsRequestDto(
                listOf(
                    ChatShareMessageDto("q1", "USER", false, true, false),
                    ChatShareMessageDto("a1", "ASSISTANT", false, false, true),
                ),
            ),
            request,
        )
        val response = shareGroups(request.messages)
        assertEquals(
            ChatShareGroupsResponseDto(listOf(ChatShareGroupDto("q1", listOf("q1", "a1"), available = true))),
            response,
        )
    }

    @Test
    fun share_groups_empty_input_yields_no_groups() {
        val response = shareGroups(emptyList())
        assertTrue(response.groups.isEmpty())
        assertEquals(ChatShareGroupsResponseDto(emptyList()), response)
    }

    @Test
    fun user_and_the_single_following_assistant_form_a_group_keyed_by_the_user() {
        val response = shareGroups(listOf(userLite("q1"), assistantLite("a1"), userLite("q2"), assistantLite("a2")))
        assertEquals(
            listOf(
                Triple("q1", listOf("q1", "a1"), true),
                Triple("q2", listOf("q2", "a2"), true),
            ),
            shape(response),
        )
    }

    @Test
    fun an_orphan_assistant_opens_its_own_group() {
        val response = shareGroups(listOf(assistantLite("a0"), userLite("q1"), assistantLite("a1")))
        assertEquals(
            listOf(
                Triple("a0", listOf("a0"), true),
                Triple("q1", listOf("q1", "a1"), true),
            ),
            shape(response),
        )
    }

    @Test
    fun consecutive_assistants_never_share_a_group() {
        val response = shareGroups(
            listOf(userLite("u1"), assistantLite("a1"), assistantLite("a2"), assistantLite("a3")),
        )
        assertEquals(
            listOf(
                Triple("u1", listOf("u1", "a1"), true),
                Triple("a2", listOf("a2"), true),
                Triple("a3", listOf("a3"), true),
            ),
            shape(response),
        )
    }

    @Test
    fun a_user_message_always_opens_a_new_group() {
        val response = shareGroups(listOf(userLite("u1"), userLite("u2"), userLite("u3")))
        assertEquals(
            listOf(
                Triple("u1", listOf("u1"), true),
                Triple("u2", listOf("u2"), true),
                Triple("u3", listOf("u3"), true),
            ),
            shape(response),
        )
        val response2 = shareGroups(listOf(userLite("u1"), assistantLite("a1"), userLite("u2")))
        assertEquals(
            listOf(
                Triple("u1", listOf("u1", "a1"), true),
                Triple("u2", listOf("u2"), true),
            ),
            shape(response2),
        )
    }

    @Test
    fun a_mixed_branch_keeps_group_and_message_order() {
        val response = shareGroups(
            listOf(
                userLite("u1"), assistantLite("a1"), assistantLite("a2"),
                userLite("u2"), assistantLite("a3"),
                userLite("u3"), userLite("u4"), assistantLite("a4"),
            ),
        )
        assertEquals(
            listOf(
                Triple("u1", listOf("u1", "a1"), true),
                Triple("a2", listOf("a2"), true),
                Triple("u2", listOf("u2", "a3"), true),
                Triple("u3", listOf("u3"), true),
                Triple("u4", listOf("u4", "a4"), true),
            ),
            shape(response),
        )
    }

    @Test
    fun availability_is_group_local_not_global() {
        val response = shareGroups(
            listOf(
                userLite("u1"), assistantLite("a1"),
                userLite("u2"), streaming(assistantLite("a2")),
                userLite("u3"), assistantLite("a3"),
            ),
        )
        assertEquals(listOf(true, false, true), availability(response))

        val response2 = shareGroups(
            listOf(streaming(assistantLite("a0")), userLite("u1"), assistantLite("a1")),
        )
        assertEquals(listOf(false, true), availability(response2))

        val response3 = shareGroups(listOf(streaming(userLite("u2")), assistantLite("a2")))
        assertEquals(listOf(false), availability(response3))
    }

    @Test
    fun availability_requires_no_streaming_member_and_some_text_or_attachment() {
        assertFalse(shareGroups(listOf(blank(userLite("u1")), blank(assistantLite("a1")))).groups[0].available)
        assertTrue(
            shareGroups(listOf(blank(userLite("u2")), attached(blank(assistantLite("a2"))))).groups[0].available,
        )
        assertTrue(shareGroups(listOf(blank(userLite("u3")), assistantLite("a3"))).groups[0].available)
        assertTrue(shareGroups(listOf(userLite("u4"), blank(assistantLite("a4")))).groups[0].available)
        assertFalse(shareGroups(listOf(blank(userLite("u5")), blank(assistantLite("a5")))).groups[0].available)
        assertTrue(
            shareGroups(listOf(blank(userLite("u6")), attached(blank(assistantLite("a6"))))).groups[0].available,
        )
        assertEquals(
            listOf(true, false),
            availability(shareGroups(listOf(assistantLite("a7"), blank(assistantLite("a8"))))),
        )
    }

    @Test
    fun only_the_exact_user_role_is_special() {
        val messages = listOf(
            withRole(userLite("x"), "user"),
            assistantLite("y"),
            userLite("u"),
            withRole(assistantLite("s"), "SYSTEM"),
            assistantLite("n"),
        )
        val response = shareGroups(messages)
        assertEquals(
            listOf(
                Triple("x", listOf("x"), true),
                Triple("y", listOf("y"), true),
                Triple("u", listOf("u", "s"), true),
                Triple("n", listOf("n"), true),
            ),
            shape(response),
        )
    }

    @Test
    fun share_groups_ignore_unknown_fields_at_every_level() {
        val response = checkNotNull(
            shareGroupsFromRaw(
                """{"futureField":{"x":1},"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false,"futureMessageField":true},{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false,"futureMessageField":[1,2]}]}""",
            ),
        )
        assertEquals(
            listOf(Triple("u1", listOf("u1", "a1"), true)),
            shape(response),
        )
    }

    @Test
    fun share_groups_reject_malformed_requests() {
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            """{"messages":{}}""",
            """{"messages":"nope"}""",
            """{"messages":[null]}""",
            """{"messages":[{"role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","role":"USER","hasContent":true,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}]}""",
            """{"messages":[{"id":1,"role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","role":null,"streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":"false","hasContent":true,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":0,"hasAttachments":false}]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":[]}]}""",
        )) {
            assertNull("bad request must be rejected: $bad", chatShareGroupsResponse(bad))
        }
        assertTrue(shareGroups(emptyList()).groups.isEmpty())
    }

    // ═════════════════════════════════════════════════════════════════════════
    // B. deletion_message_ids — Rust tests 13..26
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun deletion_message_ids_wire_shape_is_locked_camel_case() {
        val request = ChatDeletionMessageIdsRequestDto(
            listOf(userLite("q1"), assistantLite("a1"), userLite("q2")),
            listOf("q1"),
        )
        assertEquals(
            ChatDeletionMessageIdsResponseDto(listOf("q1", "a1")),
            deletedResponse(request.messages, request.selectedIds),
        )
    }

    @Test
    fun deletion_with_empty_selection_or_empty_messages_yields_no_ids() {
        val messages = listOf(userLite("u1"), assistantLite("a1"))
        assertTrue(deleted(messages, emptyList()).isEmpty())
        assertTrue(deleted(emptyList(), listOf("u1")).isEmpty())
        assertTrue(deleted(emptyList(), emptyList()).isEmpty())
        assertEquals(ChatDeletionMessageIdsResponseDto(emptyList()), deletedResponse(emptyList(), emptyList()))
    }

    @Test
    fun selecting_a_prompt_expands_to_its_whole_exchange() {
        val messages = listOf(userLite("u1"), assistantLite("a1"), userLite("u2"), assistantLite("a2"))
        assertEquals(listOf("u1", "a1"), deleted(messages, listOf("u1")))
    }

    @Test
    fun selecting_only_a_reply_deletes_only_that_reply() {
        val messages = listOf(userLite("u1"), assistantLite("a1"), userLite("u2"), assistantLite("a2"))
        assertEquals(listOf("a1"), deleted(messages, listOf("a1")))
        assertEquals(listOf("a2"), deleted(messages, listOf("a2")))
    }

    @Test
    fun selecting_prompt_and_reply_deduplicates_and_keeps_each_other_group() {
        val messages = listOf(userLite("u1"), assistantLite("a1"), userLite("u2"), assistantLite("a2"))
        assertEquals(listOf("u1", "a1"), deleted(messages, listOf("u1", "a1")))
        assertEquals(listOf("u1", "a1", "a2"), deleted(messages, listOf("a2", "u1")))
        assertEquals(listOf("a1", "a2"), deleted(messages, listOf("a2", "a1")))
    }

    @Test
    fun consecutive_assistants_are_independent_exchanges() {
        val messages = listOf(
            userLite("u1"), assistantLite("a1"), assistantLite("a1b"), userLite("u2"), assistantLite("a2"),
        )
        assertEquals(listOf("u1", "a1"), deleted(messages, listOf("u1")))
        assertEquals(listOf("a1b"), deleted(messages, listOf("a1b")))
        assertEquals(listOf("a2"), deleted(messages, listOf("a2")))
        assertEquals(listOf("a1b", "a2"), deleted(messages, listOf("a1b", "a2")))
        assertEquals(listOf("u1", "a1", "a1b"), deleted(messages, listOf("a1b", "u1")))
    }

    @Test
    fun orphan_at_the_head_stands_alone() {
        val messages = listOf(assistantLite("a0"), userLite("u1"), assistantLite("a1"))
        assertEquals(listOf("a0"), deleted(messages, listOf("a0")))
        assertEquals(listOf("u1", "a1"), deleted(messages, listOf("u1")))
        assertEquals(listOf("a1"), deleted(messages, listOf("a1")))
    }

    @Test
    fun deletion_ids_follow_group_order_then_message_order_not_selection_order() {
        val messages = listOf(
            userLite("u1"), assistantLite("a1"), userLite("u2"), assistantLite("a2"), userLite("u3"), assistantLite("a3"),
        )
        assertEquals(listOf("u1", "a1", "u2", "a2", "a3"), deleted(messages, listOf("a3", "u2", "u1")))
        assertEquals(listOf("u2", "a2", "u3", "a3"), deleted(messages, listOf("u3", "u2")))
        assertEquals(listOf("u1", "a1", "a2"), deleted(messages, listOf("a2", "u1")))
    }

    @Test
    fun unknown_selected_ids_are_ignored_and_other_groups_are_untouched() {
        val messages = listOf(userLite("u1"), assistantLite("a1"), userLite("u2"), assistantLite("a2"))
        assertTrue(deleted(messages, listOf("ghost")).isEmpty())
        assertTrue(deleted(messages, listOf("", "u1-missing")).isEmpty())
        assertEquals(listOf("u1", "a1", "a2"), deleted(messages, listOf("ghost", "a2", "u1")))
        assertEquals(listOf("a1"), deleted(messages, listOf("ghost", "a1")))
    }

    @Test
    fun a_selected_non_user_unknown_role_is_deleted_alone() {
        val messages = listOf(userLite("u1"), withRole(assistantLite("s1"), "SYSTEM"), assistantLite("a1"))
        assertEquals(listOf("s1"), deleted(messages, listOf("s1")))
        assertEquals(listOf("u1", "s1"), deleted(messages, listOf("u1")))
        assertEquals(listOf("a1"), deleted(messages, listOf("a1")))
    }

    @Test
    fun duplicate_message_ids_are_deduplicated_in_first_seen_order() {
        val messages = listOf(userLite("dup"), assistantLite("dup2"), userLite("dup"), assistantLite("dup3"))
        assertEquals(listOf("dup", "dup2", "dup3"), deleted(messages, listOf("dup")))

        val pair = listOf(userLite("u1"), assistantLite("a1"))
        assertEquals(listOf("u1", "a1"), deleted(pair, listOf("u1", "u1", "a1", "a1")))

        val same = listOf(userLite("same"), assistantLite("same"))
        assertEquals(listOf("same"), deleted(same, listOf("same")))
    }

    @Test
    fun deletion_expansion_ignores_availability_streaming_and_text() {
        val messages = listOf(
            streaming(blank(userLite("u1"))),
            streaming(blank(assistantLite("a1"))),
            userLite("u2"),
            assistantLite("a2"),
        )
        assertEquals(listOf("u1", "a1"), deleted(messages, listOf("u1")))
        assertEquals(listOf("a1"), deleted(messages, listOf("a1")))
        assertEquals(listOf("u2", "a2"), deleted(messages, listOf("u2")))
    }

    @Test
    fun deletion_message_ids_ignore_unknown_fields() {
        val response = checkNotNull(
            deletionFromRaw(
                """{"future":true,"selectedIds":["u1"],"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false,"future":1},{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            ),
        )
        assertEquals(listOf("u1", "a1"), response.ids)
    }

    @Test
    fun deletion_message_ids_reject_malformed_requests() {
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            """{"messages":[]}""",
            """{"messages":[],"selectedIds":"u1"}""",
            """{"messages":[],"selectedIds":[1]}""",
            """{"messages":[],"selectedIds":null}""",
            """{"selectedIds":["u1"]}""",
            """{"messages":{},"selectedIds":["u1"]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}],"selectedIds":["u1"]}""",
            """{"messages":[{"id":"u1","role":"USER","hasContent":true,"hasAttachments":false}],"selectedIds":["u1"]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false,"extra":1}],"selectedIds":"u1"}""",
            """{"messages":[{"id":1,"role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}],"selectedIds":["u1"]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":0,"hasContent":true,"hasAttachments":false}],"selectedIds":["u1"]}""",
            """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}],"selectedIds":[null]}""",
        )) {
            assertNull("bad request must be rejected: $bad", chatDeletionMessageIdsResponse(bad))
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // C. message_list_entries — Rust tests 27..40
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun message_list_entries_wire_shape_is_locked_camel_case() {
        val request = ChatMessageListEntriesRequestDto(
            listOf(ChatListEntryMessageDto("m1", "p1", streaming = false, variantCount = 2, deletedNavigation = false)),
            selecting = false,
        )
        assertEquals(
            ChatMessageListEntriesResponseDto(
                listOf(
                    ChatMessageListEntryDto("m1", "m1", 0, true, footer = false, separateActions = true),
                    ChatMessageListEntryDto("branch-footer:p1", "m1", 0, true, footer = true, separateActions = false),
                ),
            ),
            entries(request.messages, request.selecting),
        )
    }

    @Test
    fun message_list_entries_empty_input_yields_no_rows() {
        for (selecting in listOf(false, true)) {
            val response = entries(emptyList(), selecting)
            assertTrue(response.entries.isEmpty())
            assertEquals(ChatMessageListEntriesResponseDto(emptyList()), response)
        }
    }

    @Test
    fun a_single_settled_single_variant_message_is_one_main_row() {
        val response = entries(listOf(listMessage("m0", "")), false)
        assertEquals(listOf(Row("m0", "m0", 0, true, false, false)), rows(response))
    }

    @Test
    fun variant_count_above_one_appends_a_footer_and_marks_separate_actions() {
        val response = entries(listOf(withVariants(listMessage("m0", "p0"), 2)), false)
        assertEquals(
            listOf(
                Row("m0", "m0", 0, true, false, true),
                Row("branch-footer:p0", "m0", 0, true, true, false),
            ),
            rows(response),
        )
        val response3 = entries(listOf(withVariants(listMessage("m0", "p0"), 3)), false)
        assertEquals(rows(response), rows(response3))
    }

    @Test
    fun variant_count_zero_or_negative_never_adds_a_footer() {
        for (count in listOf(0, -1)) {
            val response = entries(listOf(withVariants(listMessage("m0", "p0"), count)), false)
            assertEquals("variantCount $count", listOf(Row("m0", "m0", 0, true, false, false)), rows(response))
        }
    }

    @Test
    fun selecting_hides_every_footer_and_separate_actions_but_keeps_main_rows() {
        val messages = listOf(
            withVariants(listMessage("u0", ""), 2),
            listMessage("a0", "u0"),
            withVariants(listMessage("u1", ""), 3),
        )
        val response = entries(messages, true)
        assertEquals(
            listOf(
                Row("u0", "u0", 0, false, false, false),
                Row("a0", "a0", 1, false, false, false),
                Row("u1", "u1", 2, true, false, false),
            ),
            rows(response),
        )
    }

    @Test
    fun streaming_hides_only_its_own_footer_and_separate_actions() {
        val messages = listOf(
            streamingRow(withVariants(listMessage("u0", ""), 2)),
            withVariants(listMessage("u1", ""), 2),
        )
        val response = entries(messages, false)
        assertEquals(
            listOf(
                Row("u0", "u0", 0, false, false, false),
                Row("u1", "u1", 1, true, false, true),
                Row("branch-footer:", "u1", 1, true, true, false),
            ),
            rows(response),
        )
    }

    @Test
    fun deleted_navigation_rows_are_replaced_by_their_footer_or_omitted() {
        val response = entries(listOf(deletedNavigation(listMessage("hidden", "u0"))), false)
        assertTrue(response.entries.isEmpty())

        val messages = listOf(
            withVariants(listMessage("u0", ""), 2),
            deletedNavigation(withVariants(listMessage("hidden", "u0"), 2)),
        )
        val response2 = entries(messages, false)
        assertEquals(
            listOf(
                Row("u0", "u0", 0, false, false, true),
                Row("branch-footer:", "u0", 0, false, true, false),
                Row("branch-footer:u0", "hidden", 1, true, true, false),
            ),
            rows(response2),
        )
        val response3 = entries(messages, true)
        assertEquals(listOf(Row("u0", "u0", 0, false, false, false)), rows(response3))

        val response4 = entries(
            listOf(deletedNavigation(streamingRow(withVariants(listMessage("hidden", "u0"), 2)))),
            false,
        )
        assertTrue(response4.entries.isEmpty())
    }

    @Test
    fun last_on_path_is_the_final_input_index_even_when_that_row_emits_nothing() {
        val response = entries(
            listOf(
                withVariants(listMessage("u0", ""), 2),
                deletedNavigation(listMessage("hidden", "u0")),
            ),
            false,
        )
        assertEquals(
            listOf(
                Row("u0", "u0", 0, false, false, true),
                Row("branch-footer:", "u0", 0, false, true, false),
            ),
            rows(response),
        )

        val response2 = entries(
            listOf(
                listMessage("u0", ""),
                deletedNavigation(withVariants(listMessage("hidden", "u0"), 2)),
            ),
            false,
        )
        assertEquals(
            listOf(
                Row("u0", "u0", 0, false, false, false),
                Row("branch-footer:u0", "hidden", 1, true, true, false),
            ),
            rows(response2),
        )

        val response3 = entries(
            listOf(
                withVariants(listMessage("u0", ""), 2),
                deletedNavigation(withVariants(listMessage("hidden", "u0"), 2)),
            ),
            true,
        )
        assertEquals(listOf(Row("u0", "u0", 0, false, false, false)), rows(response3))
    }

    @Test
    fun footer_keys_use_the_parent_id_verbatim_even_when_empty_or_punctuated() {
        val response = entries(
            listOf(
                withVariants(listMessage("root", ""), 2),
                withVariants(listMessage("child", "p:1/中文"), 2),
            ),
            false,
        )
        assertEquals(
            listOf(
                Row("root", "root", 0, false, false, true),
                Row("branch-footer:", "root", 0, false, true, false),
                Row("child", "child", 1, true, false, true),
                Row("branch-footer:p:1/中文", "child", 1, true, true, false),
            ),
            rows(response),
        )
    }

    @Test
    fun duplicate_message_ids_keep_one_row_per_index_with_the_original_index() {
        val response = entries(
            listOf(
                withVariants(listMessage("dup", ""), 2),
                listMessage("dup", "other"),
            ),
            false,
        )
        assertEquals(
            listOf(
                Row("dup", "dup", 0, false, false, true),
                Row("branch-footer:", "dup", 0, false, true, false),
                Row("dup", "dup", 1, true, false, false),
            ),
            rows(response),
        )
    }

    @Test
    fun mixed_matrix_matches_the_old_message_list_entries_rules() {
        val messages = listOf(
            withVariants(listMessage("u0", ""), 2),
            listMessage("a0", "u0"),
            streamingRow(withVariants(listMessage("u1", ""), 3)),
            deletedNavigation(withVariants(listMessage("hidden", "u1"), 2)),
            withVariants(listMessage("a1", "hidden"), 2),
            withVariants(listMessage("u2", ""), 2),
        )
        val response = entries(messages, false)
        assertEquals(
            listOf(
                Row("u0", "u0", 0, false, false, true),
                Row("branch-footer:", "u0", 0, false, true, false),
                Row("a0", "a0", 1, false, false, false),
                Row("u1", "u1", 2, false, false, false),
                Row("branch-footer:u1", "hidden", 3, false, true, false),
                Row("a1", "a1", 4, false, false, true),
                Row("branch-footer:hidden", "a1", 4, false, true, false),
                Row("u2", "u2", 5, true, false, true),
                Row("branch-footer:", "u2", 5, true, true, false),
            ),
            rows(response),
        )
        val selectingResponse = entries(messages, true)
        assertEquals(
            listOf(
                Row("u0", "u0", 0, false, false, false),
                Row("a0", "a0", 1, false, false, false),
                Row("u1", "u1", 2, false, false, false),
                Row("a1", "a1", 4, false, false, false),
                Row("u2", "u2", 5, true, false, false),
            ),
            rows(selectingResponse),
        )
    }

    @Test
    fun message_list_entries_ignore_unknown_fields() {
        val response = checkNotNull(
            entriesFromRaw(
                """{"future":true,"selecting":true,"messages":[{"id":"m0","parentId":"p0","streaming":false,"variantCount":2,"deletedNavigation":false,"futureMessageField":1}]}""",
            ),
        )
        assertEquals(
            listOf(Row("m0", "m0", 0, true, false, false)),
            rows(response),
        )
    }

    @Test
    fun message_list_entries_reject_malformed_requests() {
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            """{"selecting":false}""",
            """{"messages":{},"selecting":false}""",
            """{"messages":"nope","selecting":false}""",
            """{"messages":[null],"selecting":false}""",
            """{"messages":[]}""",
            """{"messages":[],"selecting":"false"}""",
            """{"messages":[],"selecting":null}""",
            """{"messages":[{"parentId":"","streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":"","variantCount":1,"deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":"","streaming":false,"deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":1}],"selecting":false}""",
            """{"messages":[{"id":1,"parentId":"","streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":null,"streaming":false,"variantCount":1,"deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":"","streaming":1,"variantCount":1,"deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":"2","deletedNavigation":false}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":2,"deletedNavigation":"no"}],"selecting":false}""",
            """{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":2.5,"deletedNavigation":false}],"selecting":false}""",
        )) {
            assertNull("bad request must be rejected: $bad", chatMessageListEntriesResponse(bad))
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Old Kotlin boundary tests (converted from JSON wire to pure data)
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun shareGroupsAndDeletionRequestsMatchTheFormerCamelCaseContract() {
        val messages = listOf(
            user("u1", "问题"),
            answer("a1", "  \n "),
            answer("a2", "答").copy(
                status = MessageStatus.STREAMING,
                attachments = listOf(textAttachment()),
            ),
            answer("a3", "写"),
        )
        assertEquals(
            ChatShareGroupsRequestDto(
                listOf(
                    ChatShareMessageDto("u1", "USER", false, hasContent = true, hasAttachments = false),
                    ChatShareMessageDto("a1", "ASSISTANT", false, hasContent = false, hasAttachments = false),
                    ChatShareMessageDto("a2", "ASSISTANT", true, hasContent = true, hasAttachments = true),
                    ChatShareMessageDto("a3", "ASSISTANT", false, hasContent = true, hasAttachments = false),
                ),
            ),
            chatShareGroupsRequest(messages),
        )
        assertEquals(
            ChatDeletionMessageIdsRequestDto(
                listOf(ChatShareMessageDto("u1", "USER", false, hasContent = true, hasAttachments = false)),
                listOf("u1", "ghost"),
            ),
            chatDeletionMessageIdsRequest(listOf(user("u1", "问题")), linkedSetOf("u1", "ghost")),
        )
    }

    @Test
    fun messageListEntriesRequestMatchesTheFormerCamelCaseContract() {
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q", parentId = "", variantCount = 2),
            UiMessage(
                "a0", MessageRole.ASSISTANT, "a",
                parentId = "u0", status = MessageStatus.STREAMING, variantCount = 3, deletedNavigation = true,
            ),
        )
        assertEquals(
            ChatMessageListEntriesRequestDto(
                listOf(
                    ChatListEntryMessageDto("u0", "", streaming = false, variantCount = 2, deletedNavigation = false),
                    ChatListEntryMessageDto("a0", "u0", streaming = true, variantCount = 3, deletedNavigation = true),
                ),
                selecting = true,
            ),
            chatMessageListEntriesRequest(messages, selecting = true),
        )
    }

    @Test
    fun rustDerivationsProduceExactResponsesForTheFormerWireCases() {
        assertEquals(
            ChatShareGroupsResponseDto(listOf(ChatShareGroupDto("u1", listOf("u1", "a1"), available = true))),
            shareGroups(
                listOf(
                    ChatShareMessageDto("u1", "USER", false, true, false),
                    ChatShareMessageDto("a1", "ASSISTANT", false, true, false),
                ),
            ),
        )
        assertEquals(
            ChatDeletionMessageIdsResponseDto(listOf("u1", "a1")),
            deletedResponse(
                listOf(
                    ChatShareMessageDto("u1", "USER", false, true, false),
                    ChatShareMessageDto("a1", "ASSISTANT", false, true, false),
                ),
                listOf("u1"),
            ),
        )
        assertEquals(
            ChatMessageListEntriesResponseDto(
                listOf(ChatMessageListEntryDto("u1", "u1", 0, true, footer = false, separateActions = false)),
            ),
            entries(listOf(ChatListEntryMessageDto("u1", "", false, 1, false)), selecting = false),
        )
    }

    @Test
    fun rustPlanExportsRejectMalformedRequestsForAllThreeDerivations() {
        for (bad in listOf("", "   ", "not json", "{}", "[]", "null")) {
            assertNull("chatShareGroups($bad)", chatShareGroupsResponse(bad))
            assertNull("chatDeletionMessageIds($bad)", chatDeletionMessageIdsResponse(bad))
            assertNull("chatMessageListEntries($bad)", chatMessageListEntriesResponse(bad))
        }
        assertNull(
            chatShareGroupsResponse(
                """{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}]}""",
            ),
        )
        assertNull(chatDeletionMessageIdsResponse("""{"messages":[],"selectedIds":"u1"}"""))
        assertNull(chatMessageListEntriesResponse("""{"messages":[],"selecting":"no"}"""))
    }

    @Test
    fun requestBuildersEncodeToTheFormerCamelCaseWireContract() {
        assertEquals(
            """{"messages":[{"id":"q1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false},{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false}]}""",
            ChatPresentationJson.encodeToString(
                ChatShareGroupsRequestDto.serializer(),
                ChatShareGroupsRequestDto(listOf(userLite("q1"), assistantLite("a1"))),
            ),
        )
        assertEquals(
            """{"messages":[{"id":"q1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}],"selectedIds":["q1"]}""",
            ChatPresentationJson.encodeToString(
                ChatDeletionMessageIdsRequestDto.serializer(),
                ChatDeletionMessageIdsRequestDto(listOf(userLite("q1")), listOf("q1")),
            ),
        )
        assertEquals(
            """{"messages":[{"id":"m1","parentId":"p1","streaming":false,"variantCount":2,"deletedNavigation":false}],"selecting":true}""",
            ChatPresentationJson.encodeToString(
                ChatMessageListEntriesRequestDto.serializer(),
                ChatMessageListEntriesRequestDto(
                    listOf(ChatListEntryMessageDto("m1", "p1", streaming = false, variantCount = 2, deletedNavigation = false)),
                    selecting = true,
                ),
            ),
        )
    }

    @Test
    fun rustPlanResponsesUseTheFormerCamelCaseWireContract() {
        assertEquals(
            """{"groups":[{"id":"q1","messageIds":["q1","a1"],"available":true}]}""",
            rawShareGroups(listOf(userLite("q1"), assistantLite("a1"))),
        )
        assertEquals(
            """{"ids":["q1","a1"]}""",
            rawDeletion(listOf(userLite("q1"), assistantLite("a1"), userLite("q2")), listOf("q1")),
        )
        assertEquals(
            """{"entries":[{"key":"m1","messageId":"m1","messageIndex":0,"lastOnPath":true,"footer":false,"separateActions":true},{"key":"branch-footer:p1","messageId":"m1","messageIndex":0,"lastOnPath":true,"footer":true,"separateActions":false}]}""",
            rawEntries(
                listOf(ChatListEntryMessageDto("m1", "p1", streaming = false, variantCount = 2, deletedNavigation = false)),
                selecting = false,
            ),
        )
        // Empty inputs stay valid and produce exact empty responses.
        assertEquals("""{"groups":[]}""", rawShareGroups(emptyList()))
        assertEquals("""{"ids":[]}""", rawDeletion(emptyList(), emptyList()))
        assertEquals("""{"entries":[]}""", rawEntries(emptyList(), selecting = true))
        // Delete-mode per-message groups share the wire shape and per-message rule.
        assertEquals(
            """{"groups":[{"id":"q1","messageIds":["q1"],"available":false},{"id":"a1","messageIds":["a1"],"available":true}]}""",
            chatSingleMessageGroupsResponse(
                ChatPresentationJson.encodeToString(
                    ChatShareGroupsRequestDto.serializer(),
                    ChatShareGroupsRequestDto(listOf(blank(userLite("q1")), attached(blank(assistantLite("a1"))))),
                ),
            ),
        )
    }

    @Test
    fun groupAvailabilityDefaultIsDerivedByRust() {
        // The direct-construction default (chatPresentationGroupAvailable) and
        // the plan's per-group flag are the same Rust rule.
        assertTrue(chatPresentationGroupAvailable(listOf(user("q"))))
        assertFalse(chatPresentationGroupAvailable(listOf(user("q").copy(status = MessageStatus.STREAMING))))
        assertFalse(chatPresentationGroupAvailable(listOf(user("q", "  \n "))))
        assertTrue(
            chatPresentationGroupAvailable(
                listOf(user("q", " ").copy(attachments = listOf(textAttachment()))),
            ),
        )
        assertTrue(chatPresentationGroupAvailable(listOf(user("q", " "), answer("a"))))
        assertFalse(chatPresentationGroupAvailable(listOf(user("q", " "), answer("a", " "))))
        assertFalse(chatPresentationGroupAvailable(emptyList()))
        val exchange = listOf(user("q"), answer("a", " "))
        assertEquals(messageShareGroups(exchange).single().available, chatPresentationGroupAvailable(exchange))
    }

    @Test
    fun messageDeletionGroupsDeriveOneGroupPerMessageThroughRust() {
        val messages = listOf(
            user("u1"),
            answer("a1").copy(status = MessageStatus.STREAMING),
            user("u2", "  \n "),
            answer("a2", " ").copy(attachments = listOf(textAttachment())),
        )
        val groups = messageDeletionGroups(messages)
        assertEquals(listOf("u1", "a1", "u2", "a2"), groups.map { it.id })
        assertEquals(
            listOf(listOf("u1"), listOf("a1"), listOf("u2"), listOf("a2")),
            groups.map { group -> group.messages.map { it.id } },
        )
        assertEquals(listOf(true, false, false, true), groups.map { it.available })
        groups.forEachIndexed { index, group -> assertSame(messages[index], group.messages.single()) }
        assertTrue(messageDeletionGroups(emptyList()).isEmpty())

        // Duplicate ids keep one group per input position with the right instance.
        val duplicate = listOf(
            UiMessage("dup", MessageRole.USER, "first"),
            UiMessage("dup", MessageRole.ASSISTANT, "second"),
        )
        val duplicateGroups = messageDeletionGroups(duplicate)
        assertEquals(2, duplicateGroups.size)
        assertSame(duplicate[0], duplicateGroups[0].messages.single())
        assertSame(duplicate[1], duplicateGroups[1].messages.single())
        assertEquals(listOf("first", "second"), duplicateGroups.map { it.messages.single().content })
    }

    @Test
    fun singleMessageGroupMappingRejectsBrokenResponses() {
        val messages = listOf(user("u1"), answer("a1"))
        val nullFailure = assertThrows(IllegalStateException::class.java) {
            mapChatSingleMessageGroupsResponse(null, messages)
        }
        assertTrue(nullFailure.message!!.contains("returned null"))
        assertTrue(nullFailure.message!!.contains("singleMessageGroups"))
        for (bad in listOf("", "not json", "{}", """{"groups":"nope"}""")) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapChatSingleMessageGroupsResponse(bad, messages)
            }
            assertTrue(failure.message!!.contains("could not decode"))
            assertTrue(failure.message!!.contains("singleMessageGroups"))
        }
        // Missing / extra / misordered / non-singleton groups are rejected.
        val wrongCount = assertThrows(IllegalStateException::class.java) {
            mapChatSingleMessageGroupsResponse(
                """{"groups":[{"id":"u1","messageIds":["u1"],"available":true}]}""",
                messages,
            )
        }
        assertTrue(wrongCount.message!!.contains("exactly one group per input message"))
        val swapped = assertThrows(IllegalStateException::class.java) {
            mapChatSingleMessageGroupsResponse(
                """{"groups":[{"id":"a1","messageIds":["a1"],"available":true},{"id":"u1","messageIds":["u1"],"available":true}]}""",
                messages,
            )
        }
        assertTrue(swapped.message!!.contains("does not match input message"))
        val pair = assertThrows(IllegalStateException::class.java) {
            mapChatSingleMessageGroupsResponse(
                """{"groups":[{"id":"u1","messageIds":["u1","a1"],"available":true},{"id":"a1","messageIds":["a1"],"available":true}]}""",
                messages,
            )
        }
        assertTrue(pair.message!!.contains("does not match input message"))
        assertEquals(
            listOf("u1" to true, "a1" to false),
            mapChatSingleMessageGroupsResponse(
                """{"groups":[{"id":"u1","messageIds":["u1"],"available":true},{"id":"a1","messageIds":["a1"],"available":false}]}""",
                messages,
            ).map { it.id to it.available },
        )
    }

    @Test
    fun messageShareGroupsGroupsOrphansConsecutiveAnswersAndPreservesInstances() {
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
    fun messageShareGroupsAvailabilityIsComputedPerGroup() {
        val messages = listOf(
            user("q1"), answer("a1"),
            user("q2"), answer("a2").copy(status = MessageStatus.STREAMING),
            user("q3", "   \n\t"), answer("a3", "  "),
            user("q4", " "), answer("a4", " ").copy(attachments = listOf(textAttachment())),
            user("q5"), answer("a5").copy(status = MessageStatus.STREAMING),
        )
        assertEquals(
            listOf("q1" to true, "q2" to false, "q3" to false, "q4" to true, "q5" to false),
            messageShareGroups(messages).map { it.id to it.available },
        )
    }

    @Test
    fun emptyInputYieldsEmptyResultsForAllThreeDerivations() {
        assertTrue(messageShareGroups(emptyList()).isEmpty())
        assertTrue(deletionMessageIds(emptyList(), setOf("u1")).isEmpty())
        assertTrue(deletionMessageIds(emptyList(), emptySet()).isEmpty())
        assertTrue(messageListEntries(emptyList(), selecting = false).isEmpty())
        assertTrue(messageListEntries(emptyList(), selecting = true).isEmpty())
    }

    @Test
    fun directTwoArgumentGroupConstructionKeepsLegacyAvailability() {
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
        assertTrue(MessageShareGroup("q", listOf(user("q", " "), answer("a"))).available)
        assertFalse(MessageShareGroup("q", listOf(user("q", " "), answer("a", " "))).available)
    }

    @Test
    fun shareGroupAvailabilityIsStoredAndNotRecomputedFromMessages() {
        val group = messageShareGroups(listOf(user("q1"), answer("a1"))).single()
        assertTrue(group.available)
        val blanked = group.copy(messages = listOf(user("q1", " "), answer("a1", " ")))
        assertTrue("available must be the stored derived value, not recomputed on read", blanked.available)
        assertFalse(group.copy(available = false).available)
    }

    @Test
    fun deletionMessageIdsExpandsPromptsDeletesRepliesAloneAndHandlesOrphans() {
        val messages = listOf(user("u1"), answer("a1"), answer("a1b"), user("u2"), answer("a2"))
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1")))
        assertEquals(setOf("a1"), deletionMessageIds(messages, setOf("a1")))
        assertEquals(setOf("a1b"), deletionMessageIds(messages, setOf("a1b")))
        assertEquals(setOf("a2"), deletionMessageIds(messages, setOf("a2")))
        assertEquals(setOf("u1", "a1", "a1b"), deletionMessageIds(messages, setOf("a1b", "u1")))
        assertEquals(emptySet<String>(), deletionMessageIds(messages, emptySet()))
        assertEquals(emptySet<String>(), deletionMessageIds(messages, setOf("ghost")))
    }

    @Test
    fun deletionMessageIdsKeepsGroupThenMessageOrderInALinkedHashSet() {
        val messages = listOf(
            user("u1"), answer("a1"),
            user("u2"), answer("a2"),
            user("u3"), answer("a3"),
        )
        assertEquals(
            listOf("u1", "a1", "u2", "a2", "a3"),
            deletionMessageIds(messages, linkedSetOf("a3", "u2", "u1")).toList(),
        )
        assertEquals(listOf("a1", "a2"), deletionMessageIds(messages, setOf("a2", "a1")).toList())
        assertEquals(listOf("u1", "a1", "a2"), deletionMessageIds(messages, setOf("a2", "u1")).toList())
    }

    @Test
    fun deletionExpansionIgnoresStreamingAndBlankContent() {
        val messages = listOf(
            user("u1", " ").copy(status = MessageStatus.STREAMING),
            answer("a1", " ").copy(status = MessageStatus.STREAMING),
            user("u2"),
            answer("a2"),
        )
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1")))
        assertEquals(setOf("a1"), deletionMessageIds(messages, setOf("a1")))
        assertEquals(setOf("u2", "a2"), deletionMessageIds(messages, setOf("u2")))
    }

    @Test
    fun messageListEntriesDerivesFootersSeparateActionsAndLastOnPath() {
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0", variantCount = 2),
            UiMessage("a0", MessageRole.ASSISTANT, "a0"),
            UiMessage("u1", MessageRole.USER, "q1", variantCount = 3, status = MessageStatus.STREAMING),
        )
        val rows = messageListEntries(messages, selecting = false)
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
        assertTrue(rows.filter { it.footer }.all { it.key == messageBranchKey(it.message) })
        assertTrue(rows.filterNot { it.footer }.all { it.key == it.message.id })
    }

    @Test
    fun selectingSuppressesFootersAndOffersNoSeparateActions() {
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0", variantCount = 2),
            UiMessage("a0", MessageRole.ASSISTANT, "a0", parentId = "u0"),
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
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0", variantCount = 2),
            UiMessage(
                "hidden", MessageRole.ASSISTANT, "",
                parentId = "u0", variantCount = 2, deletedNavigation = true,
            ),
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
        val messages = listOf(
            UiMessage("u0", MessageRole.USER, "q0"),
            UiMessage(
                "hidden", MessageRole.ASSISTANT, "",
                parentId = "u0", variantCount = 2, deletedNavigation = true,
            ),
        )
        val rows = messageListEntries(messages, selecting = false)
        assertEquals(listOf("u0", "branch-footer:u0"), rows.map { it.key })
        assertEquals(listOf(false, true), rows.map { it.lastOnPath })
        assertEquals(listOf(false, true), rows.map { it.footer })
        assertEquals(listOf(false, false), rows.map { it.separateActions })
    }

    @Test
    fun messageListEntriesMapsRowsByIndexEvenWhenMessageIdsRepeat() {
        val first = UiMessage("dup", MessageRole.USER, "first", variantCount = 2)
        val second = UiMessage("dup", MessageRole.ASSISTANT, "second", parentId = "other")
        val messages = listOf(first, second)
        val rows = messageListEntries(messages, selecting = false)
        assertEquals(listOf("dup", "branch-footer:", "dup"), rows.map { it.key })
        assertEquals(listOf(0, 0, 1), rows.map { it.messageIndex })
        assertSame(first, rows[0].message)
        assertSame(first, rows[1].message)
        assertSame(second, rows[2].message)
        assertEquals("second", rows[2].message.content)
        assertEquals(listOf(false, false, true), rows.map { it.lastOnPath })
        assertEquals(listOf(true, false, false), rows.map { it.separateActions })
    }

    // ── Mapping validation (broken responses still fail loudly) ──────────────

    @Test
    fun shareGroupMappingRejectsBrokenResponses() {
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
            """{"groups":[{"id":"u1","messageIds":["u1","a1"]}]}""",
            """{"groups":[{"id":"u1","messageIds":["u1","a1"],"available":"true"}]}""",
            """{"groups":[{"id":"u1","messageIds":[1],"available":true}]}""",
        )) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapChatShareGroupsResponse(bad, messages)
            }
            assertTrue(failure.message!!.contains("messageShareGroups"))
            assertTrue(failure.message!!.contains("could not decode"))
        }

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
    fun deletionMappingRejectsBrokenResponses() {
        val messages = listOf(user("u1"), answer("a1"))
        val nullFailure = assertThrows(IllegalStateException::class.java) {
            mapChatDeletionMessageIdsResponse(null, messages)
        }
        assertTrue(nullFailure.message!!.contains("returned null"))
        assertTrue(nullFailure.message!!.contains("deletionMessageIds"))

        for (bad in listOf("", "not json", "{}", """{"ids":"u1"}""", """{"ids":[1]}""")) {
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

        assertEquals(
            listOf("u1", "a1"),
            mapChatDeletionMessageIdsResponse("""{"ids":["u1","a1","u1"]}""", messages).toList(),
        )
    }

    @Test
    fun messageListEntryMappingRejectsBrokenResponses() {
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
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":0,"lastOnPath":false}]}""",
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":"0","lastOnPath":false,"footer":false,"separateActions":false}]}""",
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":0,"lastOnPath":"no","footer":false,"separateActions":false}]}""",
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
        rejection(
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":2,"lastOnPath":false,"footer":false,"separateActions":false}]}""",
            "outside 0 until 2",
        )
        // A negative index is rejected by the strict response decoder (serde
        // `usize` semantics); a typed DTO with a negative index is still
        // rejected by the mapper as out of range.
        val negative = assertThrows(IllegalStateException::class.java) {
            mapChatMessageListEntries(
                ChatMessageListEntriesResponseDto(
                    listOf(ChatMessageListEntryDto("u1", "u1", -1, false, false, false)),
                ),
                messages,
            )
        }
        assertTrue(negative.message!!.contains("outside 0 until 2"))
        rejection(
            """{"entries":[{"key":"u1","messageId":"u1","messageIndex":1,"lastOnPath":false,"footer":false,"separateActions":false}]}""",
            "messages[1].id is \"a1\"",
        )
        rejection(
            """{"entries":[{"key":"wrong","messageId":"u1","messageIndex":0,"lastOnPath":false,"footer":false,"separateActions":false}]}""",
            "expected \"u1\"",
        )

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

    @Test
    fun statelessDerivationsDoNotRetainStateBetweenCalls() {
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
