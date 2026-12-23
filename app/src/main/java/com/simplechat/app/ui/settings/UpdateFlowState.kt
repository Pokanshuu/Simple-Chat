package com.simplechat.app.ui.settings

import com.simplechat.app.net.UpdateChecker

/**
 * 「关于」页应用更新的显式阶段。执行句柄（Coroutine Job）不参与表达状态。
 *
 * 旧实现用 updateRelease / updateCheck / downloadProgress / checking 等多个 nullable/Boolean
 * 变量推断阶段，合法组合靠约定。这里每阶段都是独立类型，异步结果必须携带当前 requestId 才能提交。
 */
internal sealed interface UpdateFlowState {
    data object Idle : UpdateFlowState
    data class Checking(val requestId: Long) : UpdateFlowState
    data class Available(val requestId: Long, val release: UpdateChecker.ReleaseInfo) : UpdateFlowState
    data class CheckResult(val requestId: Long, val state: UpdateCheckState) : UpdateFlowState
    data class Downloading(val requestId: Long, val progress: Float) : UpdateFlowState
    data class Installing(val requestId: Long) : UpdateFlowState
}
