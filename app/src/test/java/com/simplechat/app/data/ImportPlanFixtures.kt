package com.simplechat.app.data

import com.simplechat.core.planSessionImport
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 导入冲突/合并计划的 FFI 契约测试夹具。
 *
 * 请求只用 JSON 字面量构造（不经过生产 DTO 序列化），响应按 JSON 断言，钉住
 * `planSessionImport` 的 wire 契约；不经过 Room/DB（DB 动作由宿主执行，另由设备回归覆盖）。
 */
internal const val IMPORT_PLAN_TOKEN = "1720000000000"

internal fun planSession(
    mode: String,
    id: String,
    title: String,
    existingId: String? = null,
    titleClashId: String? = null,
    protectedIds: List<String> = emptyList(),
    takenTitles: List<String> = emptyList(),
    token: String = IMPORT_PLAN_TOKEN,
    copySuffix: String = "（副本）",
    copySuffixN: String = "（副本 %1\$d）",
    compactions: List<Pair<String, String>> = emptyList(),
): JsonObject {
    val request = buildJsonObject {
        put("mode", mode)
        putJsonObject("source") {
            put("id", id)
            put("title", title)
            put(
                "compactions",
                JsonArray(
                    compactions.map { (compactionId, through) ->
                        buildJsonObject {
                            put("id", compactionId)
                            put("throughMessageId", through)
                        }
                    },
                ),
            )
        }
        put("existingId", existingId?.let { JsonPrimitive(it) } ?: JsonNull)
        put("titleClashId", titleClashId?.let { JsonPrimitive(it) } ?: JsonNull)
        put("protectedIds", JsonArray(protectedIds.map { JsonPrimitive(it) }))
        put("takenTitles", JsonArray(takenTitles.map { JsonPrimitive(it) }))
        put("newIdToken", token)
        put("copySuffix", copySuffix)
        put("copySuffixN", copySuffixN)
    }
    val raw = planSessionImport(request.toString()) ?: error("planSessionImport returned null for $request")
    return apiProfileJson.parseToJsonElement(raw).jsonObject
}

/** Raw malformed/partial request: `null` is the FFI contract for "invalid request". */
internal fun rawPlanSession(requestJson: String): JsonObject? =
    planSessionImport(requestJson)?.let { apiProfileJson.parseToJsonElement(it).jsonObject }

internal fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
internal fun JsonObject.obj(key: String): JsonObject? =
    get(key)?.takeUnless { it is JsonNull }?.jsonObject
internal fun JsonObject.strings(key: String): List<String> =
    getValue(key).jsonArray.map { it.jsonPrimitive.content }
internal fun JsonObject.remapPlan(): ImportPlanRemap? =
    obj("remap")?.let { apiProfileJson.decodeFromString<ImportPlanRemap>(it.toString()) }
