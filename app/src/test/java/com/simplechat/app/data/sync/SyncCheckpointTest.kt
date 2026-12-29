package com.simplechat.app.data.sync

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SyncCheckpointTest {
    private val baseline = SyncBaseline("local-hash", "etag-1", "conv.json", 1L)
    private val otherBaseline = SyncBaseline("other-hash", "etag-2", "other.json", 2L)
    private val tombstone = SyncTombstoneRecord("conv-old", "old.json", 2L)

    // ── 快照语义（与 main e49c4a2 对齐） ────────────────────

    @Test
    fun `baseline and tombstone changes are visible to checkpoint comparison`() {
        val before = SyncCheckpointSnapshot(emptyMap(), emptyList())
        val baselineAdded = SyncCheckpointSnapshot(mapOf("c1" to baseline), emptyList())
        val tombstoneRemoved = SyncCheckpointSnapshot(mapOf("c1" to baseline), emptyList())
        val withPending = SyncCheckpointSnapshot(mapOf("c1" to baseline), listOf(tombstone))

        assertFalse(before.differsFrom(SyncCheckpointSnapshot(emptyMap(), emptyList())))
        assertTrue(before.differsFrom(baselineAdded))
        assertTrue(withPending.differsFrom(tombstoneRemoved))
        assertFalse(tombstoneRemoved.differsFrom(SyncCheckpointSnapshot.of(tombstoneRemoved.toState(1L))))
    }

    @Test
    fun `checkpoint serializes a self consistent state with current progress time`() {
        val snapshot = SyncCheckpointSnapshot(mapOf("c1" to baseline), listOf(tombstone))
        val state = snapshot.toState(99L)
        assertEquals(SyncState.CurrentVersion, state.version)
        assertEquals(snapshot.baselines, state.baselines)
        assertEquals(snapshot.pendingTombstones, state.pendingTombstones)
        assertEquals(99L, state.lastSyncAtMillis)
        assertEquals(snapshot, SyncCheckpointSnapshot.of(state))
    }

    // ── 逐动作 checkpoint：取消 / 失败时已完成动作已落盘 ─────

    @Test
    fun `completed actions are checkpointed when a later action is cancelled`() = runBlocking {
        withStore { store, dir ->
            val initial = SyncState(
                baselines = mapOf("c1" to baseline, "c2" to otherBaseline),
                // 这一轮上传 c2 的墓碑：动作内部会把它从 pending 里移除。
                pendingTombstones = listOf(SyncTombstoneRecord("c2", "c2.json", 2L)),
                lastSyncAtMillis = 10L,
            )
            store.write(initial)

            val baselines = initial.baselines.toMutableMap()
            val pending = initial.pendingTombstones.toMutableList()
            var clock = 100L
            val executed = ArrayList<String>()

            try {
                runSyncActionsWithCheckpoints(
                    actions = listOf(
                        SyncAction.DeleteLocal("c1"), // 会改基线：已完成，必须落盘
                        SyncAction.Push("c2", "c2.json", "etag-2", false, PushReason.LOCAL_CHANGED), // 改基线，然后被取消
                        SyncAction.DeleteLocal("c3"), // 取消后不应执行
                    ),
                    onActionStart = {},
                    snapshot = { SyncCheckpointSnapshot(baselines.toMap(), pending.toList()) },
                    persist = { store.write(it) },
                    now = { clock },
                    execute = { action, now ->
                        executed += (action as? SyncAction.DeleteLocal)?.conversationId
                            ?: (action as? SyncAction.Push)?.conversationId
                            ?: "?"
                        when (action) {
                            is SyncAction.DeleteLocal -> {
                                baselines.remove(action.conversationId)
                                clock += 1
                            }
                            is SyncAction.Push -> {
                                // 模拟：动作内部已经推进了基线/墓碑，随后协程被取消。
                                baselines[action.conversationId] = SyncBaseline(
                                    localHash = "pushed-hash",
                                    remoteEtag = "etag-3",
                                    remoteFile = action.remoteFile,
                                    syncedAtMillis = now,
                                )
                                pending.removeAll { it.conversationId == action.conversationId }
                                clock = 500L
                                throw CancellationException("cancelled mid action")
                            }
                            else -> fail("unexpected action $action")
                        }
                    },
                )
                fail("expected cancellation to propagate")
            } catch (cancelled: CancellationException) {
                assertEquals("cancelled mid action", cancelled.message)
            }

            // 第三个动作没跑；前两个动作的进度都已持久化，且第二个动作在抛取消前改的基线也算数。
            assertEquals(listOf("c1", "c2"), executed)
            val saved = store.read()
            assertEquals(setOf("c2"), saved.baselines.keys)
            assertEquals("pushed-hash", saved.baselines.getValue("c2").localHash)
            assertEquals("etag-3", saved.baselines.getValue("c2").remoteEtag)
            // 动作的时间戳取动作开始时的时钟（101），checkpoint 的时间取动作结束后的时钟（500）。
            assertEquals(101L, saved.baselines.getValue("c2").syncedAtMillis)
            assertEquals(emptyList<SyncTombstoneRecord>(), saved.pendingTombstones)
            assertEquals(SyncState.CurrentVersion, saved.version)
            // checkpoint 的时间取自动作结束后的时钟，而非整轮开始/结束。
            assertEquals(500L, saved.lastSyncAtMillis)
        }
    }

    @Test
    fun `failed action that already changed baselines is persisted before the error propagates`() = runBlocking {
        withStore { store, _ ->
            val initial = SyncState(baselines = mapOf("c1" to baseline))
            store.write(initial)

            val baselines = initial.baselines.toMutableMap()
            val pending = initial.pendingTombstones.toMutableList()
            var clock = 200L

            try {
                runSyncActionsWithCheckpoints(
                    actions = listOf(SyncAction.DeleteLocal("c1"), SyncAction.DeleteLocal("c2")),
                    onActionStart = {},
                    snapshot = { SyncCheckpointSnapshot(baselines.toMap(), pending.toList()) },
                    persist = { store.write(it) },
                    now = { clock },
                    execute = { action, _ ->
                        val id = (action as SyncAction.DeleteLocal).conversationId
                        if (id == "c1") {
                            baselines.remove(id)
                            clock = 201L
                        } else {
                            // 模拟动作在失败前已经写了一半进度（例如远端上传成功、基线已更新）。
                            baselines[id] = otherBaseline
                            clock = 202L
                            throw IllegalStateException("network failed")
                        }
                    },
                )
                fail("expected failure to propagate")
            } catch (error: IllegalStateException) {
                assertEquals("network failed", error.message)
            }

            val saved = store.read()
            assertEquals(setOf("c2"), saved.baselines.keys)
            assertEquals(otherBaseline, saved.baselines.getValue("c2"))
            assertEquals(202L, saved.lastSyncAtMillis)
        }
    }

    @Test
    fun `actions that leave baselines and tombstones untouched do not write`() = runBlocking {
        val writes = ArrayList<Long>()
        val snapshot = SyncCheckpointSnapshot(mapOf("c1" to baseline), listOf(tombstone))
        var clock = 1L

        runSyncActionsWithCheckpoints(
            actions = listOf(SyncAction.DeleteLocal("c1"), SyncAction.DeleteLocal("c2")),
            onActionStart = {},
            snapshot = { snapshot },
            persist = { writes += it.lastSyncAtMillis },
            now = { clock },
            execute = { _, _ -> clock += 1 },
        )

        assertTrue("no-op actions must not checkpoint", writes.isEmpty())
        assertEquals(3L, clock)
    }

    @Test
    fun `checkpoint write failure does not abort the remaining actions`() = runBlocking {
        val baselines = mutableMapOf("c1" to baseline)
        val executed = ArrayList<String>()
        var clock = 10L

        // persist 抛错由 runSyncActionsWithCheckpoints 吞掉，后面的动作照常执行。
        runSyncActionsWithCheckpoints(
            actions = listOf(SyncAction.DeleteLocal("c1"), SyncAction.DeleteLocal("c2")),
            onActionStart = {},
            snapshot = { SyncCheckpointSnapshot(baselines.toMap(), emptyList()) },
            persist = { error("disk full") },
            now = { clock },
            execute = { action, _ ->
                val id = (action as SyncAction.DeleteLocal).conversationId
                executed += id
                baselines.remove(id)
                clock += 1
            },
        )

        assertEquals(listOf("c1", "c2"), executed)
        assertTrue(baselines.isEmpty())
    }

    private inline fun withStore(block: (SyncStore, File) -> Unit) {
        val dir = Files.createTempDirectory("sync-checkpoint-test").toFile()
        try {
            block(SyncStore(dir), dir)
        } finally {
            dir.deleteRecursively()
        }
    }
}
