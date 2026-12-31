package com.simplechat.app.data

import com.simplechat.app.db.PresetEntity
import com.simplechat.app.ui.chat.Preset
import com.simplechat.core.presetReconcilePlan
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class PresetRefDto(val id: String, val name: String, val content: String)

@Serializable
private data class PresetRowDto(
    val id: String,
    val name: String,
    val content: String,
    val sortOrder: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
private data class PresetReconcileRequestDto(
    val builtIns: List<PresetRefDto>,
    val existing: List<PresetRowDto>,
    /** `null` lets Rust use its built-in retired-id catalog; `[]` overrides to none. */
    val retiredIds: List<String>? = null,
    /** `null` lets Rust use its built-in legacy fingerprints; `{}` overrides to none. */
    val retiredDefaultFingerprints: Map<String, List<String>>? = null,
    val removedIds: List<String>,
    val now: Long,
)

@Serializable
private data class PresetReconcilePlanDto(val upserts: List<PresetRowDto>, val deletes: List<String>)

private val PresetReconcileJson = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Bridges the built-in preset reconciliation business to Rust
 * (`chat_runtime::p13_content::preset_reconcile`). The Kotlin side only maps
 * Room entities to the JSON wire and back; hashing, the built-in catalog,
 * retired ids/fingerprints and plan rules live in Rust.
 */
internal fun rustPlanBuiltInPresetReconcile(
    builtIns: List<Preset>,
    existing: Map<String, PresetEntity>,
    retiredIds: List<String>?,
    retiredDefaultFingerprints: Map<String, Set<String>>?,
    removedIds: Set<String>,
    now: Long,
): BuiltInPresetReconcilePlan {
    val request = PresetReconcileRequestDto(
        builtIns = builtIns.map { PresetRefDto(it.id, it.name, it.content) },
        existing = existing.values.map {
            PresetRowDto(it.id, it.name, it.content, it.sortOrder, it.createdAt, it.updatedAt)
        },
        retiredIds = retiredIds,
        retiredDefaultFingerprints = retiredDefaultFingerprints?.mapValues { (_, v) -> v.toList() },
        removedIds = removedIds.toList(),
        now = now,
    )
    val response = presetReconcilePlan(PresetReconcileJson.encodeToString(request))
        ?: error("presetReconcilePlan returned null")
    val plan = PresetReconcileJson.decodeFromString(PresetReconcilePlanDto.serializer(), response)
    return BuiltInPresetReconcilePlan(
        upserts = plan.upserts.map {
            PresetEntity(it.id, it.name, it.content, it.sortOrder, it.createdAt, it.updatedAt)
        },
        deletes = plan.deletes,
    )
}
