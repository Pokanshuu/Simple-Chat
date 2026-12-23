package com.simplechat.app.ui.chat

/**
 * 一次流式回复的显式 turn 状态（不可变快照）。
 *
 * 旧实现散落 6 个 local var；现在所有转换都经具名方法，最终分类只由这个快照决定。
 * ViewModel 的协程局部仍持有当前值，但不会再出现“其中一个清掉了、另一个忘了”的状态。
 */
internal data class TurnSignals(
    val canDegrade: Boolean = false,
    val pendingImageTool: Boolean = false,
    val generatedImageAttached: Boolean = false,
    val imageToolFailed: Boolean = false,
    val cancelled: Boolean = false,
    val failure: String? = null,
) {
    val hasImageToolResult: Boolean get() = generatedImageAttached || imageToolFailed

    fun markDegradable(): TurnSignals = copy(canDegrade = true)
    fun clearDegradable(): TurnSignals = copy(canDegrade = false)
    fun beginImageTool(): TurnSignals = copy(pendingImageTool = true)
    fun markImageAttached(): TurnSignals = copy(generatedImageAttached = true)
    fun markImageFailed(): TurnSignals = copy(imageToolFailed = true)
    fun markCancelled(): TurnSignals = copy(cancelled = true)
    fun fail(text: String): TurnSignals = copy(failure = text)
    fun clearFailure(): TurnSignals = copy(failure = null)

    /** 退回纯文本重试：不再允许降级循环，也不再挂起图片工具。 */
    fun forTextOnlyRetry(): TurnSignals = copy(canDegrade = false, pendingImageTool = false)

    fun canRetryTurn(otherConditions: Boolean): Boolean = otherConditions && !pendingImageTool

    /** 只有没有错误、未取消、没有未完成的工具、也没有本地兜底回答才算“空回复”。 */
    fun isEmptyAnswer(
        generationCurrent: Boolean,
        hasLocalAnswer: Boolean,
        contentBlank: Boolean,
    ): Boolean = failure == null && !cancelled && generationCurrent &&
        !pendingImageTool && !hasImageToolResult && !hasLocalAnswer && contentBlank

    fun status(generationCurrent: Boolean): TurnOutcome = when {
        cancelled || !generationCurrent -> TurnOutcome.STOPPED
        generatedImageAttached -> TurnOutcome.GENERATED_IMAGE
        imageToolFailed -> TurnOutcome.FAILED
        failure != null -> TurnOutcome.FAILED
        else -> TurnOutcome.STREAMED
    }

    /** 本地要清掉临时展示块的情况：生图未落地或存在本地兜底文案。 */
    fun clearsTransientBlocks(hasLocalAnswer: Boolean): Boolean =
        (pendingImageTool && !hasImageToolResult) || hasLocalAnswer
}

internal enum class TurnOutcome { STREAMED, GENERATED_IMAGE, STOPPED, FAILED }
