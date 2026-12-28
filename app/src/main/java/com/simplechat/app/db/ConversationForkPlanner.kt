package com.simplechat.app.db

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import kotlinx.serialization.Serializable

/**
 * Adapter for Rust-planned conversation forks (Round 186).
 *
 * Room still reads the source rows and writes the new conversation, message
 * copies, attachment refs and preset links. Rust owns active-path selection,
 * trash/tombstone filtering, fresh-id parent rewiring and the localized copy
 * title collision rule.
 */
internal object ConversationForkPlanner {
    @Serializable
    private data class RowDto(
        val id: String,
        val parentId: String,
        val active: Boolean,
        val variantIndex: Int,
        val versionGroup: String? = null,
        val trashedAt: Long? = null,
        val isDeletedNode: Boolean = false,
    )

    @Serializable
    private data class Request(
        val fromMessageId: String,
        val rows: List<RowDto>,
        val title: String,
        val takenTitles: List<String>,
        val forkSuffix: String,
        val forkSuffixN: String,
        val newMessageIds: List<String>,
    )

    @Serializable
    data class Link(
        val sourceId: String,
        val id: String,
        val parentId: String,
    )

    @Serializable
    data class Plan(
        val title: String,
        val links: List<Link>,
    )

    fun plan(
        fromMessageId: String,
        rows: List<MessageLight>,
        title: String,
        takenTitles: List<String>,
        forkSuffix: String,
        forkSuffixN: String,
        newMessageIds: List<String>,
    ): Plan? {
        val request = Request(
            fromMessageId = fromMessageId,
            rows = rows.map { row ->
                RowDto(
                    id = row.id,
                    parentId = row.parentId,
                    active = row.active,
                    variantIndex = row.variantIndex,
                    versionGroup = row.versionGroup,
                    trashedAt = row.trashedAt,
                    isDeletedNode = row.isDeletedNode,
                )
            },
            title = title,
            takenTitles = takenTitles,
            forkSuffix = forkSuffix,
            forkSuffixN = forkSuffixN,
            newMessageIds = newMessageIds,
        )
        val raw = NativeCore.conversationForkPlan(
            apiProfileJson.encodeToString(Request.serializer(), request),
        ) ?: return null
        return apiProfileJson.decodeFromString(Plan.serializer(), raw)
    }
}
