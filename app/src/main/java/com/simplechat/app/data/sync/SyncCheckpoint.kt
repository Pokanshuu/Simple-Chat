package com.simplechat.app.data.sync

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
