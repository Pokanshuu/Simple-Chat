package com.simplechat.app.data

import com.simplechat.app.db.PresetEntity
import com.simplechat.app.ui.chat.Preset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置预设对账（`planBuiltInPresetReconcile`）。
 *
 * 修复的事故：内置预设删掉后，下次启动对账发现"库里没有"就当成缺了再插回来 ——
 * 用户看到的就是"系统预设删不掉"。现在用户删过的 id 会进墓碑（[removedIds]），对账跳过。
 */
class PresetReconcileTest {

    private val now = 10_000L

    private fun builtIn(id: String) = Preset(id = id, name = "名字-$id", content = "正文-$id")

    private fun row(
        id: String,
        createdAt: Long = 1_000,
        updatedAt: Long = 1_000,
    ) = PresetEntity(id = id, name = "旧-$id", content = "旧正文-$id", sortOrder = 0, createdAt = createdAt, updatedAt = updatedAt)

    @Test
    fun `库里没有且没删过时插入`() {
        val plan = planBuiltInPresetReconcile(
            builtIns = listOf(builtIn("a")),
            existing = emptyMap(),
            retiredIds = emptyList(),
            removedIds = emptySet(),
            now = now,
        )
        assertEquals(listOf("a"), plan.upserts.map { it.id })
        assertEquals(now, plan.upserts.single().createdAt)
        assertEquals(now, plan.upserts.single().updatedAt)
        assertTrue(plan.deletes.isEmpty())
    }

    @Test
    fun `用户删过的内置预设不再插回来`() {
        val plan = planBuiltInPresetReconcile(
            builtIns = listOf(builtIn("novel"), builtIn("essay")),
            existing = emptyMap(),
            retiredIds = emptyList(),
            removedIds = setOf("novel"),
            now = now,
        )
        assertEquals(listOf("essay"), plan.upserts.map { it.id })
    }

    @Test
    fun `没改过的内置预设同步最新文案并保留 createdAt`() {
        val plan = planBuiltInPresetReconcile(
            builtIns = listOf(builtIn("a")),
            existing = mapOf("a" to row("a", createdAt = 500, updatedAt = 500)),
            retiredIds = emptyList(),
            removedIds = emptySet(),
            now = now,
        )
        val upsert = plan.upserts.single()
        assertEquals("名字-a", upsert.name)
        assertEquals("正文-a", upsert.content)
        // createdAt 是"改过没"的判据，必须保留
        assertEquals(500, upsert.createdAt)
        assertEquals(now, upsert.updatedAt)
    }

    @Test
    fun `用户改过的内置预设原样不动`() {
        val plan = planBuiltInPresetReconcile(
            builtIns = listOf(builtIn("a")),
            existing = mapOf("a" to row("a", createdAt = 500, updatedAt = 900)),
            retiredIds = emptyList(),
            removedIds = emptySet(),
            now = now,
        )
        assertTrue(plan.upserts.isEmpty())
    }

    @Test
    fun `下线的旧内置预设没改过就删掉`() {
        val plan = planBuiltInPresetReconcile(
            builtIns = emptyList(),
            existing = mapOf(
                "third-person" to row("third-person"),
                "slow-pace" to row("slow-pace", createdAt = 500, updatedAt = 900),
            ),
            retiredIds = listOf("third-person", "slow-pace"),
            removedIds = emptySet(),
            now = now,
        )
        assertEquals(listOf("third-person"), plan.deletes)
    }

    @Test
    fun `墓碑不影响用户自己新建的预设`() {
        val plan = planBuiltInPresetReconcile(
            builtIns = listOf(builtIn("novel")),
            existing = mapOf("user-created" to row("user-created", createdAt = 500, updatedAt = 900)),
            retiredIds = emptyList(),
            removedIds = setOf("novel"),
            now = now,
        )
        assertTrue(plan.upserts.isEmpty())
        assertTrue(plan.deletes.isEmpty())
    }
}
