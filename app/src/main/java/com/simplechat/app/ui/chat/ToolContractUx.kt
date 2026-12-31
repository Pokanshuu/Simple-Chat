package com.simplechat.app.ui.chat

import com.simplechat.app.data.AgentSessionSnapshot

/**
 * 工具契约 UX 的纯状态推导（G8 跨对话记忆三重门控 / G12 损坏快照修复）。
 *
 * 这里只有纯函数，不读 Compose、Android、网络或数据库；真实请求、上下文统计与界面
 * 都从同一组判定取结果，避免“开关显示能用、请求却没带记忆”这类漂移。
 *
 * ### 跨对话记忆的唯一真相
 *
 * 检索/注入记忆必须同时满足四件事（前三件对应审计 G8 的三重门控）：
 * 1. 当前会话的契约允许 `cross_chat_memory`（legacy 没有契约 → 视为允许；损坏快照
 *    fail-closed → 不允许）；
 * 2. 全局 `stored.crossChatMemory` 打开；
 * 3. 当前会话的 `memoryEnabled` 打开；
 * 4. 检索上限 `crossChatMemoryLimit > 0`（全局设置只提供 1..10，这里只是防御）。
 *
 * 界面只用 [ConversationMemoryUiState]：`checked` 恒等于真实准入，`toggleEnabled` 只在
 * “拨动这一下真能改变准入”时为 true；每个不可操作状态都给一条简短原因（不给可拨但无效
 * 的假开关，也不写长解释）。全局关闭与会话关闭都显示为“关”：前者本面板改不了（置灰 +
 * 原因），后者可以在这里打开。
 *
 * ### 三种契约状态
 *
 * - **legacy**（`snapshot == null && !invalid`）：不冻结；记忆与图片按允许处理（与一份
 *   允许这两项的合法快照行为一致），联网仍是 live。不是损坏：不显示异常、不提供重建。
 * - **valid**（解析成功的快照）：只有 `allows(TOOL_CROSS_CHAT_MEMORY)` 决定记忆；
 *   冻结为否就是永久的“本对话创建时未开启”。
 * - **invalid**（非空但解析失败 / 不支持的 schema）：fail-closed，工具照旧全关；界面给出
 *   状态与“重建工具契约”出口（见 [toolContractRepairUiState] 与 [rebuildAgentSessionImpl]）。
 */
internal enum class MemoryContract {
    /** 旧会话：没有持久化契约 → 不冻结，按允许处理。 */
    LEGACY,

    /** 合法快照且包含 `cross_chat_memory`。 */
    ALLOWED,

    /** 合法快照但冻结为“否”（创建时全局记忆关闭）—— 本对话永久不可用。 */
    DENIED,

    /** 非空但无法解析 / 不支持的版本：fail-closed，需要重建。 */
    INVALID,
}

/** 契约视角下是否允许跨对话记忆（legacy 与显式允许等效）。 */
internal fun MemoryContract.allowsMemory(): Boolean =
    this == MemoryContract.LEGACY || this == MemoryContract.ALLOWED

/**
 * 从 `ChatViewModel.agentSession` + `agentSessionInvalid` 推导记忆契约状态。
 *
 * 注意 `snapshot == null` 只在 legacy 出现；加载目标会话期间控制器装的是临时
 * fail-closed 快照（`invalid == false`、无工具），会落到 [MemoryContract.DENIED]，
 * 界面在 `switching` 时另有处理，不把它当永久冻结展示。
 */
internal fun memoryContractOf(snapshot: AgentSessionSnapshot?, invalid: Boolean): MemoryContract = when {
    invalid -> MemoryContract.INVALID
    snapshot == null -> MemoryContract.LEGACY
    snapshot.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY) -> MemoryContract.ALLOWED
    else -> MemoryContract.DENIED
}

/**
 * 跨对话记忆的真实准入：三重门控 + 检索上限。请求侧（现取、预取、发送时复用预取）
 * 与界面 `checked` 都调用它，不许任何调用点再自己抄条件。
 */
internal fun crossChatMemoryAllowed(
    globalEnabled: Boolean,
    conversationEnabled: Boolean,
    contract: MemoryContract,
    limit: Int = Int.MAX_VALUE,
): Boolean = contract.allowsMemory() && globalEnabled && conversationEnabled && limit > 0

/**
 * 记忆开关当前置灰 / 不可用的简短原因；可用或加载中为 null。
 *
 * 公开给 `ConversationSettingsPanelContent`（public composable）的参数使用。
 */
enum class MemoryUnavailableReason {
    /** 全局跨对话记忆已关闭（本面板改不了，需去设置打开）。 */
    GLOBAL_OFF,

    /** 合法快照冻结为否：创建本对话时全局记忆是关的，需新开对话。 */
    CONTRACT_DENIED,

    /** 契约损坏、已 fail-closed：需要“重建工具契约”。 */
    CONTRACT_INVALID,
}

/**
 * 对话设置面板里“记忆对话”一行的完整状态。
 *
 * @property visible 是否显示这一行（目前恒为 true：即使不可用也如实显示“关 + 原因”，
 *   不再出现“全局关时整段消失、会话关时又可见”的不一致）。
 * @property checked 开关显示值，恒等于 [crossChatMemoryAllowed] 的真实准入。
 * @property toggleEnabled 仅当拨动开关能改变真实准入时为 true；全局关闭、契约冻结为否、
 *   契约损坏或会话加载中一律 false。
 * @property reason 不可用原因（一行短文案）；可用或加载中为 null。
 */
internal data class ConversationMemoryUiState(
    val visible: Boolean,
    val checked: Boolean,
    val toggleEnabled: Boolean,
    val reason: MemoryUnavailableReason?,
)

internal fun conversationMemoryUiState(
    globalEnabled: Boolean,
    conversationEnabled: Boolean,
    contract: MemoryContract,
    switching: Boolean = false,
): ConversationMemoryUiState {
    if (switching) {
        // 读到目标会话前不展示上一会话 / 临时 fail-closed 的结论，也不允许拨动。
        return ConversationMemoryUiState(
            visible = true,
            checked = false,
            toggleEnabled = false,
            reason = null,
        )
    }
    val checked = crossChatMemoryAllowed(
        globalEnabled = globalEnabled,
        conversationEnabled = conversationEnabled,
        contract = contract,
    )
    val reason = when {
        contract == MemoryContract.INVALID -> MemoryUnavailableReason.CONTRACT_INVALID
        contract == MemoryContract.DENIED -> MemoryUnavailableReason.CONTRACT_DENIED
        !globalEnabled -> MemoryUnavailableReason.GLOBAL_OFF
        else -> null
    }
    return ConversationMemoryUiState(
        visible = true,
        checked = checked,
        toggleEnabled = contract.allowsMemory() && globalEnabled,
        reason = reason,
    )
}

/**
 * 一次请求尝试里记忆文本的来源选择。
 *
 * 预取只是缓存：停手时预取过，不代表发送时门控仍成立（用户可能在这之间关掉会话开关、
 * 全局开关、契约或换模型）。因此发送时先用当前门控算 [allowed]，再决定是否复用预取。
 */
internal enum class MemoryInjectionPlan {
    /** 门控不通过：本轮不注入任何记忆（包括已存在的预取结果）。 */
    SKIP,

    /** 门控通过且预取命中：直接复用。 */
    USE_PREFETCHED,

    /** 门控通过但没有可用预取：现取。 */
    RETRIEVE,
}

internal fun memoryInjectionPlan(allowed: Boolean, hasPrefetched: Boolean): MemoryInjectionPlan = when {
    !allowed -> MemoryInjectionPlan.SKIP
    hasPrefetched -> MemoryInjectionPlan.USE_PREFETCHED
    else -> MemoryInjectionPlan.RETRIEVE
}

/**
 * 工具面板里的契约修复入口状态（G12）。
 *
 * 只有损坏 / 不支持的快照显示状态与按钮；legacy（没有契约）和合法快照都不显示——它们
 * 不是错误。切换会话或重建写入期间按钮置灰，避免对旧会话/并发写入误操作。
 */
internal data class ToolContractRepairUiState(
    val visible: Boolean,
    val rebuildEnabled: Boolean,
)

internal fun toolContractRepairUiState(
    invalid: Boolean,
    switching: Boolean,
    rebuilding: Boolean,
): ToolContractRepairUiState {
    val visible = invalid && !switching
    return ToolContractRepairUiState(
        visible = visible,
        rebuildEnabled = visible && !rebuilding,
    )
}

/**
 * 重建契约“写库完成”后是否把它装进内存（G12）。
 *
 * - 写库失败（会话已删 / IO 异常）→ **不装**：保持 fail-closed，绝不让内存显示已修复而
 *   重启后又坏掉；
 * - 写库成功但用户已切到别的会话 → **不装**：旧会话已在库里修好，但别把它的快照覆盖到
 *   新会话的内存状态上；
 * - 写库成功且仍停在目标会话 → 装。`targetConversationId == null` 只用于未落库的新对话
 *   防御路径（实际损坏态不会出现在新对话）。
 */
internal fun shouldInstallRebuiltContract(
    saved: Boolean,
    targetConversationId: String?,
    currentConversationId: String?,
): Boolean = saved && (targetConversationId == null || targetConversationId == currentConversationId)
