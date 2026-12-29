package com.simplechat.app.data.sync

import kotlinx.coroutines.CancellationException

/**
 * 一轮同步的**可持久化进度快照**。
 *
 * 同步按动作执行；每完成一个会改基线的动作就写一次这个快照，而不是只在整轮末尾写。
 * 进程被杀/协程取消后，下一轮从最近成功动作继续，不会把已拉取/已推送的内容重新判成双改。
 */
internal data class SyncCheckpointSnapshot(
    val baselines: Map<String, SyncBaseline>,
    val pendingTombstones: List<SyncTombstoneRecord>,
) {
    fun toState(lastSyncAtMillis: Long): SyncState = SyncState(
        version = SyncState.CurrentVersion,
        baselines = baselines,
        pendingTombstones = pendingTombstones,
        lastSyncAtMillis = lastSyncAtMillis,
    )

    fun differsFrom(previous: SyncCheckpointSnapshot): Boolean =
        baselines != previous.baselines || pendingTombstones != previous.pendingTombstones

    companion object {
        fun of(state: SyncState): SyncCheckpointSnapshot =
            SyncCheckpointSnapshot(state.baselines, state.pendingTombstones)
    }
}

/**
 * 逐动作执行同步计划，并在**每个**动作结束后（无论成功、失败还是取消，走 finally）
 * 检查基线/待上传墓碑是否变化；变了就立刻把当前进度落盘。
 *
 * 抽成独立的纯 JVM 逻辑是为了钉死「取消/失败时已经完成的动作必须已持久化」：
 * [execute] 里执行单个动作（可以抛 [CancellationException] 或抛其他错误），
 * [persist] 负责原子写盘；写盘失败在这里被 runCatching 吞掉，不会打断后面的动作，
 * 也不改变原来的冲突/失败处理。
 *
 * @param onActionStart 第 index 个动作开始前的进度回调。
 * @param snapshot 读取当前 baselines/pendingTombstones 的不可变快照。
 * @param persist 把快照写进 SyncStore（写盘失败不影响主流程）。
 * @param now 时钟：动作时间与 checkpoint 的 lastSyncAtMillis 都取自它，便于测试。
 * @param execute 执行单个动作；action 与动作开始时间（原 `now`）由这里传入。
 */
internal suspend fun runSyncActionsWithCheckpoints(
    actions: List<SyncAction>,
    onActionStart: (Int) -> Unit,
    snapshot: () -> SyncCheckpointSnapshot,
    persist: (SyncState) -> Unit,
    now: () -> Long = System::currentTimeMillis,
    execute: suspend (SyncAction, Long) -> Unit,
) {
    actions.forEachIndexed { index, action ->
        onActionStart(index)
        val actionNow = now()
        val before = snapshot()
        try {
            execute(action, actionNow)
        } finally {
            val after = snapshot()
            if (after.differsFrom(before)) {
                runCatching { persist(after.toState(now())) }
            }
        }
    }
}
