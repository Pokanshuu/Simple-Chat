package com.simplechat.app.data.sync

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 多端同步的本地基线与墓碑（docs/40 §50.7）。
 *
 * 全部是**派生数据**：丢了最多下次同步全量比对，绝不丢聊天内容 —— 因此放在
 * 本机 JSON 文件里，不升 Room 版本、不进备份。
 */
@Serializable
data class SyncBaseline(
    /** 上次成功同步时本地分片的内容哈希（SHA-256）。 */
    val localHash: String,
    /** 上次成功同步时远端的 ETag（服务器没给则为 null）。 */
    val remoteEtag: String?,
    /** 该会话在远端的文件名（`sha256(conversationId).json`）。 */
    val remoteFile: String,
    val syncedAtMillis: Long,
)

/** 一条"本机永久删除、尚未上传"的墓碑。 */
@Serializable
data class SyncTombstoneRecord(
    val conversationId: String,
    val remoteFile: String,
    val deletedAtMillis: Long,
)

@Serializable
data class SyncState(
    val version: Int = 1,
    val baselines: Map<String, SyncBaseline> = emptyMap(),
    val pendingTombstones: List<SyncTombstoneRecord> = emptyList(),
    val lastSyncAtMillis: Long = 0L,
) {
    companion object {
        const val CurrentVersion = 1
    }
}

/** 本地分片：活动会话导出后的文件与内容哈希。 */
data class LocalShard(
    val conversationId: String,
    val hash: String,
    val file: File,
)

/** 远端分片（PROPFIND 一行）；[conversationId] 由基线反查得出，新设备可能为 null。 */
data class RemoteShard(
    val fileName: String,
    val etag: String?,
    val conversationId: String?,
    val isDirectory: Boolean = false,
)

/** 远端墓碑文件。 */
data class RemoteTombstone(
    val fileName: String,
    val etag: String?,
    val conversationId: String?,
)

internal enum class PushReason {
    /** 远端没有（新会话或远端被删）。 */
    NEW,

    /** 本地在上次同步之后改过，远端没动 → 用 If-Match 覆盖基线。 */
    LOCAL_CHANGED,

    /** 远端墓碑先到，但本机有改动：删除让位于数据，把本机内容传上去。 */
    DELETE_WON,
}

internal sealed interface SyncAction {
    data class Push(
        val conversationId: String,
        val remoteFile: String,
        /** 覆盖已知基线时带；新建/覆盖未知远端时为 null。 */
        val ifMatch: String?,
        /** 首次创建时带 `If-None-Match: *`，防止覆盖别的设备刚上传的分片。 */
        val ifNoneMatch: Boolean,
        val reason: PushReason,
    ) : SyncAction

    /** 纯下载：本机没改，远端变了 → 直接应用。 */
    data class Pull(
        val conversationId: String,
        val remoteFile: String,
        val etag: String?,
    ) : SyncAction

    /** 下载后按 id 更新本地（远端内容未知哈希时，用作"先比再决定"）。 */
    data class PullCompare(
        val conversationId: String,
        val remoteFile: String,
        val etag: String?,
    ) : SyncAction

    /** 新设备：远端有本机从未见过的分片，下载后按 MERGE 导入。 */
    data class PullUnknown(
        val remoteFile: String,
        val etag: String?,
    ) : SyncAction

    /** 远端墓碑而本机未改：删除本机会话（进回收站还是永久删由仓库决定，MVP 永久删）。 */
    data class DeleteLocal(val conversationId: String) : SyncAction

    /** 上传墓碑并删除远端分片。 */
    data class PushTombstone(val conversationId: String, val remoteFile: String) : SyncAction

    data class DeleteRemote(val remoteFile: String) : SyncAction
}

internal enum class SyncConflictKind {
    /** 两台设备都改过同一条会话。 */
    BOTH_CHANGED,

    /** 别的设备删了、本机改过：保留本机并回传。 */
    DELETED_REMOTE_KEPT_LOCAL,
}

internal data class SyncConflict(val conversationId: String, val kind: SyncConflictKind)

internal data class SyncPlan(
    val actions: List<SyncAction>,
    val conflicts: List<SyncConflict>,
)

/**
 * 三向比较生成同步计划（计划与分片文件名归 Rust `sync_plan`，本地只做 JSON 适配）。
 *
 * 输入与远端无关：网络、文件、仓库都在协调器里；这里只回答"该做什么"。
 *
 * @param active 活动会话的本地分片（回收站里的会话不参与同步）
 * @param localIds 本机**全部**会话 id（含回收站）—— 用来判断基线里的会话
 *   到底是"永久删除"还是"只是进了回收站"
 * @param trashedIds 回收站中的会话 id
 * @param remote 远端 `conversations/` 目录里的分片
 * @param remoteTombstones 远端 `tombstones/` 目录里的墓碑
 */
internal fun planSync(
    active: List<LocalShard>,
    localIds: Set<String>,
    trashedIds: Set<String>,
    remote: List<RemoteShard>,
    remoteTombstones: List<RemoteTombstone>,
    state: SyncState,
): SyncPlan {
    val request = buildJsonObject {
        put("active", buildJsonArray {
            active.forEach { shard ->
                add(buildJsonObject {
                    put("conversationId", shard.conversationId)
                    put("hash", shard.hash)
                })
            }
        })
        put("localIds", buildJsonArray { localIds.forEach { add(it) } })
        put("trashedIds", buildJsonArray { trashedIds.forEach { add(it) } })
        put("remote", buildJsonArray {
            remote.forEach { shard ->
                add(buildJsonObject {
                    put("fileName", shard.fileName)
                    shard.etag?.let { put("etag", it) }
                    shard.conversationId?.let { put("conversationId", it) }
                    put("isDirectory", shard.isDirectory)
                })
            }
        })
        put("remoteTombstones", buildJsonArray {
            remoteTombstones.forEach { tombstone ->
                add(buildJsonObject {
                    put("fileName", tombstone.fileName)
                    tombstone.etag?.let { put("etag", it) }
                    tombstone.conversationId?.let { put("conversationId", it) }
                })
            }
        })
        put("state", buildJsonObject {
            put("baselines", buildJsonArray {
                state.baselines.forEach { (id, baseline) ->
                    add(buildJsonObject {
                        put("id", id)
                        put("localHash", baseline.localHash)
                        baseline.remoteEtag?.let { put("remoteEtag", it) }
                        put("remoteFile", baseline.remoteFile)
                    })
                }
            })
            put("pendingTombstones", buildJsonArray {
                state.pendingTombstones.forEach { tombstone ->
                    add(buildJsonObject {
                        put("conversationId", tombstone.conversationId)
                        put("remoteFile", tombstone.remoteFile)
                    })
                }
            })
        })
    }
    val raw = requireNotNull(NativeCore.syncPlan(request.toString())) {
        "Native sync plan returned null"
    }
    val root = apiProfileJson.parseToJsonElement(raw).jsonObject
    val actions = root.getValue("actions").jsonArray.map(::decodeSyncAction)
    val conflicts = root.getValue("conflicts").jsonArray.map { element ->
        val conflict = element.jsonObject
        SyncConflict(
            conversationId = conflict.getValue("conversationId").jsonPrimitive.content,
            kind = SyncConflictKind.valueOf(conflict.getValue("kind").jsonPrimitive.content),
        )
    }
    return SyncPlan(actions, conflicts)
}

private fun JsonObject.nullableString(key: String): String? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

private fun decodeSyncAction(element: JsonElement): SyncAction {
    val action = element.jsonObject
    return when (action.getValue("type").jsonPrimitive.content) {
        "push" -> SyncAction.Push(
            conversationId = action.getValue("conversationId").jsonPrimitive.content,
            remoteFile = action.getValue("remoteFile").jsonPrimitive.content,
            ifMatch = action.nullableString("ifMatch"),
            ifNoneMatch = action.getValue("ifNoneMatch").jsonPrimitive.boolean,
            reason = PushReason.valueOf(action.getValue("reason").jsonPrimitive.content),
        )
        "pull" -> SyncAction.Pull(
            conversationId = action.getValue("conversationId").jsonPrimitive.content,
            remoteFile = action.getValue("remoteFile").jsonPrimitive.content,
            etag = action.nullableString("etag"),
        )
        "pullCompare" -> SyncAction.PullCompare(
            conversationId = action.getValue("conversationId").jsonPrimitive.content,
            remoteFile = action.getValue("remoteFile").jsonPrimitive.content,
            etag = action.nullableString("etag"),
        )
        "pullUnknown" -> SyncAction.PullUnknown(
            remoteFile = action.getValue("remoteFile").jsonPrimitive.content,
            etag = action.nullableString("etag"),
        )
        "deleteLocal" -> SyncAction.DeleteLocal(
            conversationId = action.getValue("conversationId").jsonPrimitive.content,
        )
        "pushTombstone" -> SyncAction.PushTombstone(
            conversationId = action.getValue("conversationId").jsonPrimitive.content,
            remoteFile = action.getValue("remoteFile").jsonPrimitive.content,
        )
        "deleteRemote" -> SyncAction.DeleteRemote(
            remoteFile = action.getValue("remoteFile").jsonPrimitive.content,
        )
        else -> error("Unknown sync action: ${action.getValue("type").jsonPrimitive.content}")
    }
}

/** 会话 id → 远端分片文件名（与 [com.simplechat.app.net.davShardFileName] 同一规则）。 */
internal fun davFileName(conversationId: String): String = com.simplechat.app.net.davShardFileName(conversationId)
