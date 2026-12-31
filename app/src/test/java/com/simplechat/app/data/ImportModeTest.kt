package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入策略的**副本命名与换 id**语义。
 *
 * 这些规则原先在 Kotlin（`uniqueCopyTitle` / `withFreshIds`），现在由 Rust
 * `p13_content::import_policy` 的 `planSessionImport` 决定；本测试改为 **FFI 契约**
 * 断言，原有语义逐项保留：标题候选顺序与编号、新 id、消息/父子引用与压缩摘要的重映射、
 * 正文与时间不变、新旧 id 不相撞。DB 删除/保护（草稿、收藏、附件引用）见
 * [ImportConflictPolicyTest] 与 Rust 单测。
 */
class ImportModeTest {

    // ── 副本命名 ────────────────────────────────────────────

    @Test
    fun `标题没被占用时原样返回`() {
        // 没有任何冲突：不改名、不换 id。
        val free = planSession("RENAME", "c1", "周末计划", takenTitles = listOf("别的"))
        assertEquals("INSERT", free.text("action"))
        assertEquals("周末计划", free.text("title"))
        assertEquals("c1", free.text("targetId"))
        assertNull(free.obj("remap"))

        // 只有 id 撞了、标题仍空闲：标题保持原样，只换 id。
        val idClash = planSession("RENAME", "c1", "周末计划", existingId = "c1", takenTitles = listOf("别的"))
        assertEquals("RENAME", idClash.text("action"))
        assertEquals("周末计划", idClash.text("title"))
        assertEquals("c1~$IMPORT_PLAN_TOKEN", idClash.text("targetId"))
    }

    @Test
    fun `标题撞名时加副本后缀`() {
        val plan = planSession(
            "RENAME", "周末计划-id", "周末计划",
            takenTitles = listOf("周末计划"),
            copySuffix = "（副本）",
            copySuffixN = "（副本 %1\$d）",
        )
        assertEquals("RENAME", plan.text("action"))
        assertEquals("周末计划（副本）", plan.text("title"))
        assertEquals("周末计划-id~$IMPORT_PLAN_TOKEN", plan.text("targetId"))
        assertEquals(listOf("周末计划（副本）"), plan.strings("titlesAdded"))
        assertNull(plan.obj("delete"))
    }

    @Test
    fun `副本也撞名时从 2 开始编号`() {
        val plan = planSession(
            "RENAME", "c1", "周末计划",
            takenTitles = listOf("周末计划", "周末计划（副本）"),
        )
        assertEquals("周末计划（副本 2）", plan.text("title"))
    }

    @Test
    fun `连续编号跳过已被占用的序号`() {
        val plan = planSession(
            "RENAME", "c1", "a",
            takenTitles = listOf("a", "a（副本）", "a（副本 2）", "a（副本 3）"),
        )
        assertEquals("a（副本 4）", plan.text("title"))
    }

    @Test
    fun `英文模板沿用同一拼接与编号规则`() {
        val plan = planSession(
            "RENAME", "c1", "Plan",
            takenTitles = listOf("Plan", "Plan(copy)"),
            copySuffix = "(copy)",
            copySuffixN = "(copy %1\$d)",
        )
        assertEquals("Plan(copy 2)", plan.text("title"))
    }

    // ── 换 id ──────────────────────────────────────────────

    private fun conversation(id: String) = BackupConversation(
        id = id,
        title = "标题",
        mode = "CREATIVE",
        createdAt = 1_000L,
        updatedAt = 2_000L,
        messages = listOf(
            BackupMessage(
                id = "$id-u1",
                parentId = "",
                role = "USER",
                content = "问题",
                createdAt = 1_000L,
            ),
            BackupMessage(
                id = "$id-a1",
                parentId = "$id-u1",
                role = "ASSISTANT",
                content = "回答",
                createdAt = 1_500L,
            ),
        ),
        compactions = listOf(
            BackupCompaction(
                id = "$id-cmp",
                throughMessageId = "$id-a1",
                summary = "前情",
                createdAt = 1_600L,
                updatedAt = 1_700L,
            ),
        ),
    )

    @Test
    fun `换 id 时会话与消息一起换，父子引用同步重映射`() {
        val old = conversation("old")
        val plan = planSession(
            "RENAME", "old", "标题",
            takenTitles = listOf("标题"),
            compactions = listOf("old-cmp" to "old-a1"),
        )
        assertEquals("RENAME", plan.text("action"))
        val newId = plan.text("targetId")
        assertEquals("old~$IMPORT_PLAN_TOKEN", newId)
        val prefix = plan.obj("remap")!!.text("prefix")
        assertEquals("$newId#", prefix)

        // 生产路径：会话头按计划换 id/标题（applyImportPlan），流式消息按前缀换 id
        // （withImportRemap），两者用同一个 newId / prefix。
        val fresh = old.applyImportPlan(newId, plan.text("title"), plan.remapPlan())
        val freshMessages = old.messages.map { it.withImportRemap(prefix) }
        assertEquals(newId, fresh.id)
        assertEquals("标题（副本）", fresh.title)
        assertEquals(listOf("${newId}#old-u1", "${newId}#old-a1"), freshMessages.map { it.id })
        // 根消息的 parentId 保持空串（不是 remap 成 "new#"）
        assertEquals("", freshMessages[0].parentId)
        assertEquals("${newId}#old-u1", freshMessages[1].parentId)
    }

    @Test
    fun `空白 parentId 与 versionGroup 重映射后仍为空串`() {
        val remapped = BackupMessage(
            id = "a",
            parentId = "  ",
            versionGroup = " ",
            role = "ASSISTANT",
            content = "x",
            createdAt = 1L,
        ).withImportRemap("new#")
        assertEquals("new#a", remapped.id)
        assertEquals("", remapped.parentId)
        assertEquals("", remapped.versionGroup)

        val root = BackupMessage(
            id = "u",
            parentId = "",
            versionGroup = null,
            role = "USER",
            content = "q",
            createdAt = 1L,
        ).withImportRemap("new#")
        assertEquals("new#u", root.id)
        assertEquals("", root.parentId)
        assertNull(root.versionGroup)
    }

    @Test
    fun `换 id 计划只改标识字段，正文与时间保持不变`() {
        val old = conversation("old")
        val plan = planSession(
            "RENAME", "old", "标题",
            takenTitles = listOf("标题"),
            compactions = listOf("old-cmp" to "old-a1"),
        )
        val fresh = old.applyImportPlan(plan.text("targetId"), plan.text("title"), plan.remapPlan())
        assertEquals("标题（副本）", fresh.title)
        assertEquals(listOf("问题", "回答"), fresh.messages.map { it.content })
        assertEquals(1_000L, fresh.messages[0].createdAt)
        assertEquals(2_000L, fresh.updatedAt)
        // 消息本身不在计划里改写：只有流式写入时才按前缀换 id。
        assertEquals(listOf("old-u1", "old-a1"), fresh.messages.map { it.id })
    }

    @Test
    fun `换 id 时压缩摘要的边界跟着消息一起换`() {
        val old = conversation("old")
        val plan = planSession(
            "RENAME", "old", "标题",
            takenTitles = listOf("标题"),
            compactions = listOf("old-cmp" to "old-a1"),
        )
        val newId = plan.text("targetId")
        val prefix = plan.obj("remap")!!.text("prefix")
        val fresh = old.applyImportPlan(newId, plan.text("title"), plan.remapPlan())

        val compaction = fresh.compactions.single()
        assertEquals("${newId}#old-cmp", compaction.id)
        assertEquals("${newId}#old-a1", compaction.throughMessageId)
        assertEquals("前情", compaction.summary)
        // 边界必须落在换过 id 的后一条消息上，否则导入后摘要永远不生效
        assertTrue(old.messages.map { it.withImportRemap(prefix) }.any { it.id == compaction.throughMessageId })
    }

    @Test
    fun `换 id 之后不会与原来的会话撞`() {
        val old = conversation("same")
        val plan = planSession(
            "RENAME", "same", "标题",
            existingId = "same",
            takenTitles = listOf("标题"),
        )
        val newId = plan.text("targetId")
        val prefix = plan.obj("remap")!!.text("prefix")
        assertNotEquals(old.id, newId)
        assertEquals("same~$IMPORT_PLAN_TOKEN", newId)
        val freshIds = old.messages.map { it.withImportRemap(prefix).id }
        assertTrue(freshIds.none { message -> old.messages.any { it.id == message } })
    }

    // ── 策略枚举 ────────────────────────────────────────────

    @Test
    fun `导入菜单三项之外多一个同步专用的按 id 更新模式`() {
        // 前三个是用户可见的导入菜单；SYNC_APPLY 只给多端同步用（按 id 原地更新），
        // 不暴露在菜单里 —— 它的身份判定（id）和 REPLACE_SAME（标题）是安全边界。
        assertEquals(
            listOf("MERGE", "REPLACE_SAME", "RENAME", "SYNC_APPLY"),
            ImportMode.entries.map { it.name },
        )
    }
}
