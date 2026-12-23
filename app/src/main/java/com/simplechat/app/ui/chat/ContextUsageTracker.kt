package com.simplechat.app.ui.chat

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 最近一次真正拼进请求的跨对话记忆，以及它所属的流式回合和用户消息。
 *
 * 这不是“当前草稿预取到了什么”，而是已经作为请求输入发送过的文本；统计只从这里取。
 */
@Immutable
internal data class InjectedMemory(
    val generation: Long,
    val conversationId: String,
    val messageId: String,
    val text: String,
)

/**
 * 上下文占用追踪的显式生命周期。
 *
 * 状态只描述“生成侧正在发生什么”，不直接等于 UI 最终结果：
 *
 * ```
 * Idle --begin(gen1)--> Active(gen1) --settle(gen1)--> Settled(gen1)
 *                            ^                              |
 *                            +-------- begin(gen2) ---------+
 * ```
 *
 * - [Active] 是当前正在准备/流式请求的回合，可带已注入记忆和本轮临时工具历史 token；
 * - [Settled] 是回合已结束或停止，保留该回合实际注入过的记忆供统计展示，工具历史立即清零；
 * - 所有事件都带 generation，只有当前 owner 能写入；旧协程迟到的回调/收尾是 no-op。
 *
 * 这样 ViewModel 不再直接维护两个无主的 `mutableStateOf`，估算层也只读这一个不可变快照。
 */
internal sealed interface TurnContextState {
    val generation: Long?
    val injectedMemory: InjectedMemory?
    val liveToolHistoryTokens: Int

    data object Idle : TurnContextState {
        override val generation: Long? get() = null
        override val injectedMemory: InjectedMemory? get() = null
        override val liveToolHistoryTokens: Int get() = 0
    }

    @Immutable
    data class Active(
        override val generation: Long,
        override val injectedMemory: InjectedMemory? = null,
        override val liveToolHistoryTokens: Int = 0,
    ) : TurnContextState

    @Immutable
    data class Settled(
        override val generation: Long,
        override val injectedMemory: InjectedMemory? = null,
    ) : TurnContextState {
        override val liveToolHistoryTokens: Int get() = 0
    }
}

/**
 * 带 owner 校验的上下文追踪状态机。
 *
 * 纯 Kotlin + Compose snapshot state；不持有 ViewModel、Context 或网络/数据库依赖。
 * 对同一 generation 的写入按当前阶段接受，跨 generation 或已 [TurnContextState.Settled] 的
 * 迟到写入一律忽略，因此调用方不需要在 `finally` 里猜测“现在是否还是我的回合”。
 */
internal class ContextUsageTracker {
    var state by mutableStateOf<TurnContextState>(TurnContextState.Idle)
        private set

    /** 新回合开始：旧回合的记忆与工具历史全部作废，避免新请求显示上一轮残留。 */
    fun begin(generation: Long) {
        require(generation > 0L) { "generation must be positive" }
        state = TurnContextState.Active(generation)
    }

    /**
     * 记录本回合真正注入的记忆。空文本/无消息 id 表示本回合没有注入，会清掉同回合旧值。
     * 只在 [TurnContextState.Active] 且 generation 匹配时生效。
     */
    fun recordInjectedMemory(
        generation: Long,
        conversationId: String,
        messageId: String?,
        text: String,
    ) {
        val current = state as? TurnContextState.Active ?: return
        if (current.generation != generation) return
        val memory = if (messageId != null && text.isNotBlank()) {
            InjectedMemory(generation, conversationId, messageId, text)
        } else {
            null
        }
        if (current.injectedMemory != memory) state = current.copy(injectedMemory = memory)
    }

    /** agent 循环发出下一轮请求前记录临时 tool_use/tool_result 历史；只认当前活动回合。 */
    fun recordLiveToolHistory(generation: Long, tokens: Int) {
        val current = state as? TurnContextState.Active ?: return
        if (current.generation != generation) return
        val bounded = tokens.coerceAtLeast(0)
        if (current.liveToolHistoryTokens != bounded) state = current.copy(liveToolHistoryTokens = bounded)
    }

    /** 一次请求尝试结束/出错时清掉它的临时工具历史；迟到的旧回合清理不会碰新回合。 */
    fun clearLiveToolHistory(generation: Long) {
        val current = state as? TurnContextState.Active ?: return
        if (current.generation != generation || current.liveToolHistoryTokens == 0) return
        state = current.copy(liveToolHistoryTokens = 0)
    }

    /**
     * 回合自然结束或被用户停止。保留已注入记忆（它确实随该条消息发过），清掉临时工具历史。
     * 已经是 Settled 或 generation 不是当前 owner 时不做任何事。
     */
    fun settle(generation: Long) {
        val current = state as? TurnContextState.Active ?: return
        if (current.generation != generation) return
        state = TurnContextState.Settled(generation, current.injectedMemory)
    }
}
