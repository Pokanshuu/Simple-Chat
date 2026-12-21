package com.simplechat.app.db

import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Transfer a snapshot of the skeleton, never message content or file data. */
@Serializable
private data class TreeRow(
    val id: String, val parent_id: String, val role: String, val active: Boolean,
    val visible: Boolean, val variant_index: Int, val version_group: String?,
)

internal object NativeTree {
    const val ACTIVE = 0
    const val DISPLAY = 1
    fun deletion(scope: MessageDeletionScope) = when (scope) {
        MessageDeletionScope.CURRENT_KEEP_BRANCHES -> 2
        MessageDeletionScope.ALL_VERSIONS -> 3
        MessageDeletionScope.CURRENT_AND_DESCENDANTS -> 4
    }
    fun query(rows: List<MessageLight>, op: Int, selected: Set<String> = emptySet()): List<String> {
        if (rows.isEmpty()) return emptyList()
        val metadata = rows.map { TreeRow(it.id, it.parentId, it.role, it.active, it.visible, it.variantIndex, it.versionGroup) }
        val payload = "[${Json.encodeToString(metadata)},${Json.encodeToString(selected)}]"
        return checkNotNull(NativeCore.treeIndices(payload, op)) { "Invalid native tree response" }.map { rows[it].id }
    }
}
