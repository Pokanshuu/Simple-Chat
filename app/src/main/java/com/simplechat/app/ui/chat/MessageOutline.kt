package com.simplechat.app.ui.chat

import com.simplechat.core.messageIndexOutlinePlan
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString

/**
 * Pure section-outline projection (Rust `p13_content::message_index`,
 * P2-2). This file only carries the wire types and the FFI JSON adapter.
 *
 * Each row says whether it is a chapter heading, whether it is hidden (a
 * deleted-navigation bridge) and whether it is starred/favourited. Hidden
 * headings (deleted navigation bridges) end the preceding section but cannot be
 * jumped to, so replies after a deleted prompt are never attributed to an
 * unrelated earlier question.
 */
@Serializable
internal data class OutlineRow(
    val heading: Boolean,
    val hidden: Boolean,
    val starred: Boolean,
)

@Serializable
internal data class OutlineSection(
    val index: Int,
    val starred: Boolean,
)

/**
 * Projects `rows` into visible jump targets via Rust
 * `message_index_outline_plan` (single implementation shared with iOS).
 */
internal fun outlineSections(rows: List<OutlineRow>): List<OutlineSection> {
    val requestJson = MessageIndexJson.encodeToString(
        ListSerializer(OutlineRow.serializer()),
        rows,
    )
    val raw = messageIndexOutlinePlan(requestJson)
        ?: throw IllegalStateException("messageIndexOutlinePlan returned null")
    return MessageIndexJson.decodeFromString(
        ListSerializer(OutlineSection.serializer()),
        raw,
    )
}
