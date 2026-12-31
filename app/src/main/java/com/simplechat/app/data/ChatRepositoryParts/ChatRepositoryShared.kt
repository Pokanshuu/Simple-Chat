package com.simplechat.app.data

import kotlinx.coroutines.flow.map
import com.simplechat.app.R
import com.simplechat.app.db.DraftEntity
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.PresetEntity
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.chat.UiMessage
import com.simplechat.core.presetCatalogDefaults
import com.simplechat.core.presetReconcileFingerprint as nativePresetReconcileFingerprint
import com.simplechat.core.repositoryDraftForStorage
import com.simplechat.core.repositoryTitleForStorage

/**
 * 落库前的归一：空文本返回 `null`（= 删行、不留空壳），超长**截尾**到
 * [DraftEntity.MaxChars]（只截落库的那份，界面上照旧）。
 */
internal fun draftForStorage(text: String): String? =
    repositoryDraftForStorage(text, DraftEntity.MaxChars)

/**
 * 待用标题的归一：`trim` 之后为空 / 全空白一律当**没起过名**。
 *
 * 空白标题比"新对话"更糟 —— 顶栏会空着一行，抽屉里那条也认不出来。
 */
internal fun titleForStorage(title: String?): String? =
    title?.let { repositoryTitleForStorage(it) }

/**
 * 内置预设。刻意只做「一段提示词」，不做结构化角色卡（§9.1.1①）。
 *
 * P2-8：内置目录（4 个 id、顺序、文案资源 key）归 Rust `presetCatalogDefaults`；
 * Android 只负责把 `nameKey` / `contentKey` 映射到本地化字符串资源。文案仍是
 * 每次现取，换语言后下次启动 reconcile 会把没改过的内置预设同步成新语言。
 *
 * ⚠️ 这里的文案是**会被 reconcileBuiltInPresets 同步到库里**的：改完下次启动生效，
 * 不用清数据；但用户在界面上改过的预设不会被覆盖（见那个函数的规则）。
 *
 * 是**函数**而不是 val：文案随界面语言取（`preset_*`），换语言后
 * 下次启动就会把没改过的内置预设同步成新语言 —— 这正是想要的行为。
 */
internal fun builtInPresets(): List<Preset> =
    presetCatalogDefaults().builtIns.map { entry ->
        Preset(
            id = entry.id,
            name = Res.get(presetTextRes(entry.nameKey)),
            content = Res.get(presetTextRes(entry.contentKey)),
        )
    }

/** Rust 目录只带稳定的文案 key；Android 侧只保留 key → 本地化资源的映射。 */
private fun presetTextRes(key: String): Int = when (key) {
    "preset_novel_name" -> R.string.preset_novel_name
    "preset_novel_body" -> R.string.preset_novel_body
    "preset_prose_name" -> R.string.preset_prose_name
    "preset_prose_body" -> R.string.preset_prose_body
    "preset_poem_name" -> R.string.preset_poem_name
    "preset_poem_body" -> R.string.preset_poem_body
    "preset_deepseek_client_name" -> R.string.preset_deepseek_client_name
    "preset_deepseek_client_body" -> R.string.preset_deepseek_client_body
    else -> error("Unknown built-in preset text key: $key")
}

/** 内置预设对账要写什么、删什么。 */
internal data class BuiltInPresetReconcilePlan(
    val upserts: List<PresetEntity>,
    val deletes: List<String>,
)

/**
 * [ChatRepository.reconcileBuiltInPresets] 的纯逻辑（便于单测）。
 *
 * - 内置预设：**用户删过**（[removedIds]）→ 跳过；**改过**（updatedAt > createdAt）→ 跳过；
 *   其余按代码里的最新文案覆盖 / 插入。
 * - 已下线的旧内置：6 个退役 id 与默认指纹归 Rust；没被改过（或仍匹配旧默认指纹）就删掉。
 * - [retiredIds] / [retiredDefaultFingerprints] 传 `null`（生产调用）时用 Rust 内置表；
 *   传非空列表/Map 只用于测试或显式覆盖，`emptyList()`/`emptyMap()` 表示禁用该清理。
 */
internal fun presetReconcileFingerprint(name: String, content: String): String =
    nativePresetReconcileFingerprint(name, content)

internal fun planBuiltInPresetReconcile(
    builtIns: List<Preset>,
    existing: Map<String, PresetEntity>,
    retiredIds: List<String>? = null,
    retiredDefaultFingerprints: Map<String, Set<String>>? = null,
    removedIds: Set<String>,
    now: Long,
): BuiltInPresetReconcilePlan {
    return rustPlanBuiltInPresetReconcile(
        builtIns = builtIns,
        existing = existing,
        retiredIds = retiredIds,
        retiredDefaultFingerprints = retiredDefaultFingerprints,
        removedIds = removedIds,
        now = now,
    )
}

/** 供 DAO 之外使用：把实体列表转成 UI 模型。 */
fun List<MessageEntity>.toUiMessages(): List<UiMessage> = map { it.toUi() }

/**
 * 流式导入时每条会话里一次写多少条消息。
 *
 * 与 512,000 字符阈值共同控制批次；单条超大消息仍会单独处理。
 */
internal const val ImportMessageBatch = 32

/**
 * 导入链路的日志 tag。
 *
 * 用户看不到日志，但"哪条会话被跳过 / 为什么"必须留痕 —— 否则用户说
 * "少了两个对话"时，我们只能猜。
 */
internal const val ImportLogTag = "SimpleChat/Import"

/** 导入结果里最多列出几个失败会话的标题（再多就把提示撑成一段日志了）。 */
internal const val MaxFailedTitlesInSummary = 3

/**
 * 按 id 批量取消息时，一次带多少个 id。
 *
 * SQLite 的绑定变量数有上限（老系统 999），400 留足余量，又不会因为批太小
 * 而把一条路径拆成上百次查询。
 */
internal const val MessageQueryChunk = 400

/** Five byte slices plus metadata stay well below a CursorWindow's capacity. */
internal const val ExportTextChunkBytes = 16_384

/** 回收站保留天数：超过就真删（与 dsh-session-delete 的约定一致）。 */
const val TRASH_RETENTION_DAYS = 15
