package com.simplechat.app.data.import

import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.deepseekPlanSession

/**
 * P0-3：DeepSeek 会话树计划适配（树修复/环/变体/active/标题/时间/置顶规则在
 * Rust `p13_content::deepseek_archive::plan`）。
 *
 * 旧 `planDeepSeekSession` / `deepSeekBranchOf` 的 Kotlin 规则实现已删除；这里只
 * 调 FFI 并把计划 JSON 解成宿主模型。`planDeepSeekSession` 在树非法
 * （重复 id / 不可达）时返回 null（由调用方按失败处理）。
 */
internal fun planDeepSeekSession(
    scan: DeepSeekHistory.SessionScan,
    sessionId: String,
    naming: ExternalBackup.ImportNaming,
): DeepSeekHistory.SessionPlan {
    val raw = deepseekPlanSession(
        scanJson = scan.rawJson,
        sessionId = sessionId,
        fallbackTitle = naming.conversationFallbackTitle(),
        now = System.currentTimeMillis(),
    ) ?: error("Invalid DeepSeek session tree")
    return decodeDeepSeekPlan(raw).second
}

/** Decode the Rust plan JSON (also nested as `plan` in share preview JSON). */
internal fun decodeDeepSeekPlan(planRaw: String): Pair<DeepSeekPlanDto, DeepSeekHistory.SessionPlan> {
    val dto = apiProfileJson.decodeFromString<DeepSeekPlanDto>(planRaw)
    val plan = DeepSeekHistory.SessionPlan(
        sessionId = dto.sessionId,
        header = dto.header,
        kept = LinkedHashMap<Long, Long?>().apply {
            dto.kept.forEach { entry -> put(entry.id, entry.parentId) }
        },
        variantIndex = dto.variantIndex.associate { it.id to it.variantIndex },
        active = dto.active.toSet(),
        createdAt = dto.createdAt,
        repairs = dto.repairs,
        rawJson = planRaw,
    )
    return dto to plan
}
