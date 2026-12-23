package com.simplechat.app.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncCheckpointTest {
    private val baseline = SyncBaseline("local-hash", "etag-1", "conv.json", 1L)
    private val tombstone = SyncTombstoneRecord("conv-old", "old.json", 2L)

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
}
