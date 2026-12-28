package com.simplechat.app.db

import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Thin adapter for the Rust-owned message-tree rules (`chat-core::message_tree`
 * + `chat-ui::message_tree_query`, Round 177).
 *
 * Only skeleton metadata crosses the bridge: no message body, timeline or
 * attachment bytes. Kotlin has no tree-walking fallback; if the native call
 * fails the error is surfaced instead of silently using a different rule set.
 */
internal object NativeTree {
    const val ACTIVE = 0
    const val DISPLAY = 1

    fun deletion(scope: MessageDeletionScope): Int = when (scope) {
        MessageDeletionScope.CURRENT_KEEP_BRANCHES -> 2
        MessageDeletionScope.ALL_VERSIONS -> 3
        MessageDeletionScope.CURRENT_AND_DESCENDANTS -> 4
    }

    @Serializable
    private data class TreeRow(
        val id: String,
        val parent_id: String,
        val role: String,
        val active: Boolean,
        val visible: Boolean,
        val variant_index: Int,
        val version_group: String? = null,
        val trashed_at: Long? = null,
    )

    internal data class PromotedRow(
        val id: String,
        val parentId: String,
        val variantIndex: Int,
        val active: Boolean,
        val versionGroup: String?,
    )

    internal data class TreePlan(
        val deletedIds: Set<String>,
        val promoted: List<PromotedRow>,
        val activateExisting: Set<String>,
        val clearActiveChildren: Set<String>,
        val replacementId: String?,
    )

    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    private fun row(message: MessageLight): TreeRow = TreeRow(
        id = message.id,
        parent_id = message.parentId,
        role = message.role,
        active = message.active,
        visible = message.visible,
        variant_index = message.variantIndex,
        version_group = message.versionGroup,
        trashed_at = message.trashedAt,
    )

    internal fun lightOf(entity: MessageEntity): MessageLight = MessageLight(
        id = entity.id,
        parentId = entity.parentId,
        variantIndex = entity.variantIndex,
        active = entity.active,
        role = entity.role,
        status = entity.status,
        createdAt = entity.createdAt,
        versionGroup = entity.versionGroup,
        trashedAt = entity.trashedAt,
        trashOperationId = entity.trashOperationId,
        isDeletedNode = entity.isDeletedNode,
    )

    /** Existing compact index ops (active path, projection, deletion scope). */
    fun query(rows: List<MessageLight>, op: Int, selected: Set<String> = emptySet()): List<String> {
        if (rows.isEmpty()) return emptyList()
        val payload = "[${json.encodeToString(rows.map(::row))},${json.encodeToString(selected)}]"
        return checkNotNull(NativeCore.treeIndices(payload, op)) { "Invalid native tree response" }
            .map { rows[it].id }
    }

    private fun request(
        op: String,
        rows: List<MessageLight> = emptyList(),
        vararg extras: Pair<String, JsonElement>,
    ): JsonObject = buildJsonObject {
        put("op", op)
        put("rows", JsonArray(rows.map { json.encodeToJsonElement(TreeRow.serializer(), row(it)) }))
        extras.forEach { (name, value) -> put(name, value) }
    }

    private fun call(request: JsonObject): JsonObject {
        val raw = NativeCore.messageTreeQuery(request.toString())
            ?: error("Invalid native message-tree response")
        return json.parseToJsonElement(raw).jsonObject
    }

    private fun ids(response: JsonObject): List<String> =
        response.getValue("ids").jsonArray.map { it.jsonPrimitive.content }

    private fun selectedArray(selected: Set<String>): JsonArray =
        JsonArray(selected.map(::JsonPrimitive))

    fun ancestry(rows: List<MessageLight>, targetId: String): List<String> {
        if (rows.isEmpty()) return emptyList()
        return ids(call(request("ancestry", rows, "targetId" to JsonPrimitive(targetId))))
    }

    fun siblingCounts(rows: List<MessageLight>): Map<String, Int> {
        if (rows.isEmpty()) return emptyMap()
        return call(request("siblingCounts", rows)).getValue("counts").jsonObject
            .mapValues { it.value.jsonPrimitive.int }
    }

    fun siblingCountsOf(parentIds: List<String>): Map<String, Int> {
        if (parentIds.isEmpty()) return emptyMap()
        return call(
            request(
                "siblingCountsOf",
                emptyList(),
                "parentIds" to JsonArray(parentIds.map(::JsonPrimitive)),
            ),
        ).getValue("counts").jsonObject.mapValues { it.value.jsonPrimitive.int }
    }

    fun reachable(rows: List<MessageLight>, includeTrash: Boolean): Set<String> {
        if (rows.isEmpty()) return emptySet()
        return ids(
            call(request("reachable", rows, "includeTrash" to JsonPrimitive(includeTrash))),
        ).toSet()
    }

    fun navigable(rows: List<MessageLight>): Set<String> {
        if (rows.isEmpty()) return emptySet()
        return ids(call(request("navigable", rows))).toSet()
    }

    fun versionIds(rows: List<MessageLight>, message: MessageLight): Set<String> {
        if (rows.isEmpty()) return emptySet()
        return ids(
            call(
                request(
                    "versionIds",
                    rows,
                    "message" to json.encodeToJsonElement(TreeRow.serializer(), row(message)),
                ),
            ),
        ).toSet()
    }

    fun descendantIds(rows: List<MessageLight>, selected: Set<String>): Set<String> {
        if (rows.isEmpty() || selected.isEmpty()) return emptySet()
        return ids(call(request("descendantIds", rows, "selected" to selectedArray(selected)))).toSet()
    }

    fun deletionPlan(
        rows: List<MessageLight>,
        selected: Set<String>,
        allVersions: Boolean,
    ): TreePlan {
        val response = call(
            request(
                "deletionPlan",
                rows,
                "selected" to selectedArray(selected),
                "allVersions" to JsonPrimitive(allVersions),
            ),
        )
        val promoted = response.getValue("promoted").jsonArray.map { element ->
            val item = element.jsonObject
            PromotedRow(
                id = item.getValue("id").jsonPrimitive.content,
                parentId = item.getValue("parentId").jsonPrimitive.content,
                variantIndex = item.getValue("variantIndex").jsonPrimitive.int,
                active = item.getValue("active").jsonPrimitive.content.toBoolean(),
                versionGroup = (item["versionGroup"] as? JsonPrimitive)?.contentOrNull,
            )
        }
        return TreePlan(
            deletedIds = response.getValue("deletedIds").jsonArray.map { it.jsonPrimitive.content }.toSet(),
            promoted = promoted,
            activateExisting = response.getValue("activateExisting").jsonArray.map { it.jsonPrimitive.content }.toSet(),
            clearActiveChildren = response.getValue("clearActiveChildren").jsonArray.map { it.jsonPrimitive.content }.toSet(),
            replacementId = (response["replacementId"] as? JsonPrimitive)?.contentOrNull,
        )
    }

    fun lastSiblingId(rows: List<MessageLight>, parentId: String): String? {
        if (rows.isEmpty()) return null
        val response = call(request("lastSibling", rows, "parentId" to JsonPrimitive(parentId)))
        return (response["id"] as? JsonPrimitive)?.contentOrNull
    }

    fun pathTo(rows: List<MessageLight>, messageId: String): List<String> {
        if (rows.isEmpty()) return emptyList()
        return ids(call(request("pathTo", rows, "messageId" to JsonPrimitive(messageId))))
    }

    fun forkLinks(rows: List<MessageLight>, newIds: List<String>): List<Pair<String, String>> {
        if (rows.isEmpty()) return emptyList()
        val response = call(
            request(
                "forkLinks",
                rows,
                "newIds" to JsonArray(newIds.map(::JsonPrimitive)),
            ),
        )
        return response.getValue("links").jsonArray.map { element ->
            val item = element.jsonObject
            item.getValue("id").jsonPrimitive.content to item.getValue("parentId").jsonPrimitive.content
        }
    }
}
