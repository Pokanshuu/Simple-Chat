package com.simplechat.app.db

import com.simplechat.core.messageTrashPlanChange
import com.simplechat.core.messageTrashPlanDelete
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Adapter for Rust-planned trash/delete transactions (Round 182).
 *
 * Room remains responsible for reading skeleton rows and applying the returned
 * ids to trash/scrub/delete/activate plus attachment/favorite side effects.
 * Rust owns scope expansion, compaction invalidation, tombstone collection and
 * navigation repair decisions. No message content crosses the bridge.
 */
internal object MessageTrashPlanner {
    @Serializable
    private data class RowDto(
        val id: String,
        val parentId: String,
        val role: String,
        val active: Boolean,
        val visible: Boolean,
        val variantIndex: Int,
        val versionGroup: String? = null,
        val trashedAt: Long? = null,
        val trashOperationId: String? = null,
        val isDeletedNode: Boolean = false,
    )

    @Serializable
    private data class ChangeRequest(
        val rows: List<RowDto>,
        val operationIds: List<String>,
        val restore: Boolean,
    )

    @Serializable
    private data class DeleteRequest(
        val rows: List<RowDto>,
        val selected: List<String>,
        val scope: String,
        val compactions: List<CompactionDto>,
    )

    @Serializable
    private data class CompactionDto(val id: String, val throughMessageId: String)

    @Serializable
    data class ActivationDto(val id: String, val parentId: String)

    @Serializable
    data class ChangePlan(
        val targetIds: List<String> = emptyList(),
        val deleteIds: List<String> = emptyList(),
        val activations: List<ActivationDto> = emptyList(),
    )

    @Serializable
    data class DeletePlan(
        val trashIds: List<String> = emptyList(),
        val compactionIds: List<String> = emptyList(),
    )

    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    private fun row(message: MessageLight): RowDto = RowDto(
        id = message.id,
        parentId = message.parentId,
        role = message.role,
        active = message.active,
        visible = message.visible,
        variantIndex = message.variantIndex,
        versionGroup = message.versionGroup,
        trashedAt = message.trashedAt,
        trashOperationId = message.trashOperationId,
        isDeletedNode = message.isDeletedNode,
    )

    fun planChange(rows: List<MessageLight>, operationIds: Set<String>, restore: Boolean): ChangePlan {
        if (rows.isEmpty() || operationIds.isEmpty()) return ChangePlan()
        val request = ChangeRequest(rows.map(::row), operationIds.toList(), restore)
        val raw = checkNotNull(
            messageTrashPlanChange(json.encodeToString(ChangeRequest.serializer(), request)),
        ) { "Invalid native message-trash plan" }
        return json.decodeFromString(ChangePlan.serializer(), raw)
    }

    fun planDelete(
        rows: List<MessageLight>,
        selected: Set<String>,
        scope: MessageDeletionScope,
        compactions: List<Pair<String, String>>,
    ): DeletePlan {
        if (rows.isEmpty() || selected.isEmpty()) return DeletePlan()
        val request = DeleteRequest(
            rows = rows.map(::row),
            selected = selected.toList(),
            scope = scope.name,
            compactions = compactions.map { (id, through) -> CompactionDto(id, through) },
        )
        val raw = checkNotNull(
            messageTrashPlanDelete(json.encodeToString(DeleteRequest.serializer(), request)),
        ) { "Invalid native message-delete plan" }
        return json.decodeFromString(DeletePlan.serializer(), raw)
    }
}
