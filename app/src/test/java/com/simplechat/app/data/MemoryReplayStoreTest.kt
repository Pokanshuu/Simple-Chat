package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** G10 memory-replay sidecar: pure JVM tests over the storage boundary. */
class MemoryReplayStoreTest {

    private class FakeStorage : MemoryReplayStorage {
        val data = mutableMapOf<String, String>()
        override fun get(key: String): String? = data[key]
        override fun put(key: String, value: String) {
            data[key] = value
        }
        override fun remove(key: String) {
            data.remove(key)
        }
        override fun clear() {
            data.clear()
        }
    }

    @Test
    fun saveLoadOverwriteAndConversationIsolation() {
        val storage = FakeStorage()
        val store = MemoryReplayStore(storage)
        store.save("c1", "u1", "M1")
        store.save("c1", "u2", "M2")
        store.save("c2", "u1", "OTHER")
        // Blank inputs are ignored; overwriting one message keeps the other.
        store.save("", "u1", "X")
        store.save("c1", "", "X")
        store.save("c1", "u3", "   ")
        store.save("c2", "u1", "OTHER2")

        assertEquals(mapOf("u1" to "M1", "u2" to "M2"), store.load("c1"))
        assertEquals(mapOf("u1" to "OTHER2"), store.load("c2"))
        assertEquals(emptyMap<String, String>(), store.load("missing"))

        // A fresh store instance (app restart) reads the persisted JSON back.
        val restarted = MemoryReplayStore(storage)
        assertEquals(mapOf("u1" to "M1", "u2" to "M2"), restarted.load("c1"))
        assertTrue(storage.data.containsKey("c1"))
    }

    @Test
    fun clearAndClearAllDropPersistedEntries() {
        val storage = FakeStorage()
        val store = MemoryReplayStore(storage)
        store.save("c1", "u1", "M1")
        store.save("c2", "u1", "M2")

        store.clear("c1")
        assertEquals(emptyMap<String, String>(), store.load("c1"))
        assertFalse(storage.data.containsKey("c1"))
        assertEquals(mapOf("u1" to "M2"), store.load("c2"))

        store.clearAll()
        assertEquals(emptyMap<String, String>(), store.load("c2"))
        assertTrue(storage.data.isEmpty())
        // Invalid blank id is a no-op.
        store.clear("")
    }

    @Test
    fun corruptOrBlankStoredValuesFallBackSafelyAndCanBeReplaced() {
        val storage = FakeStorage()
        storage.data["c1"] = "not-json"
        val store = MemoryReplayStore(storage)
        assertEquals(emptyMap<String, String>(), store.load("c1"))
        store.save("c1", "u1", "M1")
        assertEquals(mapOf("u1" to "M1"), store.load("c1"))
        assertEquals(mapOf("u1" to "M1"), MemoryReplayStore(storage).load("c1"))

        // Blank values already on disk are filtered out.
        storage.data["c2"] = """{"u1":"","u2":"M2"}"""
        assertEquals(mapOf("u2" to "M2"), MemoryReplayStore(storage).load("c2"))
    }
}
