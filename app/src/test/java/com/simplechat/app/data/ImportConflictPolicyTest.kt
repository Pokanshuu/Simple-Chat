package com.simplechat.app.data

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-3 导入冲突/合并策略的 FFI 契约：`planSessionImport`（Rust
 * `p13_content::import_policy`）。
 *
 * 旧 `prepareConversation` 里四种 mode 的判定、保护本次已导入会话、同名删除、
 * 草稿/收藏/附件引用/压缩检查点清理决定，现在全部由 Rust 计划给出；这里按 JSON
 * 断言锁住 wire 契约与各 mode 的决策矩阵。宿主如何把计划落到 Room（删除行、清理
 * 草稿/收藏、写会话行）由设备回归 `DataIntegrityRegression` / `BackupCompatibilityRegression`
 * 覆盖，纯规则见 `crates/chat-runtime/src/p13_content/import_policy.rs` 单测。
 */
class ImportConflictPolicyTest {

    private fun deleteJson(
        id: String,
        draft: String,
        favorites: String,
        attachmentRefs: String,
        compactionCheckpoint: String,
    ) = buildJsonObject {
        put("id", id)
        put("draft", draft)
        put("favorites", favorites)
        put("attachmentRefs", attachmentRefs)
        put("compactionCheckpoint", compactionCheckpoint)
    }

    // ── MERGE ────────────────────────────────────────────────

    @Test
    fun `MERGE 按 id 跳过已存在会话并忽略同名`() {
        val skipped = planSession("MERGE", "c1", "标题", existingId = "c1")
        // 完整 wire 形状：action/targetId/title/delete/remap/titlesAdded/code/message。
        assertEquals(
            buildJsonObject {
                put("action", "SKIP")
                put("targetId", "c1")
                put("title", "标题")
                put("delete", JsonNull)
                put("remap", JsonNull)
                put("titlesAdded", buildJsonArray { })
                put("code", JsonNull)
                put("message", JsonNull)
            },
            skipped,
        )
        // 同名但不同 id：MERGE 不按标题判重，直接插入（标题集合加入该标题）。
        val inserted = planSession(
            "MERGE", "c2", "标题",
            titleClashId = "c1",
            takenTitles = listOf("标题"),
        )
        assertEquals("INSERT", inserted.text("action"))
        assertEquals("c2", inserted.text("targetId"))
        assertEquals(listOf("标题"), inserted.strings("titlesAdded"))
        assertNull(inserted.obj("delete"))
        assertNull(inserted.obj("remap"))

        // 同一次导入里的重复源 id：第一条写入后 host 把它算作 existingId → 跳过。
        val repeated = planSession(
            "MERGE", "c1", "标题",
            existingId = "c1",
            protectedIds = listOf("c1"),
            takenTitles = listOf("标题"),
        )
        assertEquals("SKIP", repeated.text("action"))
        assertTrue(repeated.strings("titlesAdded").isEmpty())
    }

    // ── REPLACE_SAME ─────────────────────────────────────────

    @Test
    fun `REPLACE_SAME 优先按 id 删除，其次按最早的标题同名会话删除`() {
        // id 撞了：删除旧行，草稿清空、收藏断链、压缩检查点删除、附件引用保持
        //（旧 deleteConversationRecords 的清理范围）。
        val byId = planSession("REPLACE_SAME", "c1", "标题", existingId = "c1")
        assertEquals("REPLACE", byId.text("action"))
        assertEquals("c1", byId.text("targetId"))
        assertEquals("标题", byId.text("title"))
        assertEquals(deleteJson("c1", "clear", "detach", "keep", "delete"), byId.obj("delete"))
        assertNull(byId.obj("remap"))
        assertEquals(listOf("标题"), byId.strings("titlesAdded"))

        // id 没撞，但标题撞了：删除 host 给出的 findIdByTitle 结果（可能不是源 id）。
        val byTitle = planSession(
            "REPLACE_SAME", "c2", "标题",
            titleClashId = "local-title-owner",
        )
        assertEquals("REPLACE", byTitle.text("action"))
        assertEquals("c2", byTitle.text("targetId"))
        assertEquals("local-title-owner", byTitle.obj("delete")!!.text("id"))
        assertEquals(deleteJson("local-title-owner", "clear", "detach", "keep", "delete"), byTitle.obj("delete"))

        // id 与标题同时撞：ids 优先（即使同名会话受保护）。
        val both = planSession(
            "REPLACE_SAME", "c1", "标题",
            existingId = "c1",
            titleClashId = "protected-title-owner",
            protectedIds = listOf("protected-title-owner"),
        )
        assertEquals("REPLACE", both.text("action"))
        assertEquals("c1", both.obj("delete")!!.text("id"))

        // 什么都没撞：普通插入。
        val fresh = planSession("REPLACE_SAME", "c3", "新标题")
        assertEquals("INSERT", fresh.text("action"))
        assertNull(fresh.obj("delete"))
        assertEquals(listOf("新标题"), fresh.strings("titlesAdded"))
    }

    @Test
    fun `REPLACE_SAME 保护本次已导入的会话并拒绝重复源 id`() {
        // 同名旧行是本次导入刚写入的（protected）：不删，直接插入新会话。
        val protectedTitle = planSession(
            "REPLACE_SAME", "c2", "标题",
            titleClashId = "c1",
            protectedIds = listOf("c1"),
        )
        assertEquals("INSERT", protectedTitle.text("action"))
        assertNull(protectedTitle.obj("delete"))
        assertEquals(listOf("标题"), protectedTitle.strings("titlesAdded"))

        // 同一源 id 在同一轮导入里再次出现：旧的 check(...) 失败 → REJECT，
        // message 与旧异常逐字一致（host 再抛成 IllegalStateException），不删任何行。
        val rejected = planSession(
            "REPLACE_SAME", "c1", "标题",
            existingId = "c1",
            protectedIds = listOf("c1"),
            takenTitles = listOf("标题"),
        )
        assertEquals(
            buildJsonObject {
                put("action", "REJECT")
                put("targetId", "c1")
                put("title", "标题")
                put("delete", JsonNull)
                put("remap", JsonNull)
                put("titlesAdded", buildJsonArray { })
                put("code", "DUPLICATE_SOURCE_ID")
                put("message", "Duplicate source conversation id: c1")
            },
            rejected,
        )

        // 保护检查发生在任何 clash 判定之前：即使 host 没查到旧行，也照旧拒绝。
        val protectedWithoutRow = planSession(
            "REPLACE_SAME", "c1", "标题",
            protectedIds = listOf("c1"),
        )
        assertEquals("REJECT", protectedWithoutRow.text("action"))
        assertEquals("DUPLICATE_SOURCE_ID", protectedWithoutRow.text("code"))
    }

    @Test
    fun `REPLACE_SAME 对空标题与空白标题只做精确匹配`() {
        // 空标题撞了（findIdByTitle("") 的结果）：删旧行，标题保持空串。
        val empty = planSession(
            "REPLACE_SAME", "c1", "",
            titleClashId = "empty-owner",
        )
        assertEquals("REPLACE", empty.text("action"))
        assertEquals("", empty.text("title"))
        assertEquals("empty-owner", empty.obj("delete")!!.text("id"))

        // 空白不是"空标题"的别名：两个空格只与"两个空格"撞。
        val blanks = planSession(
            "REPLACE_SAME", "c1", "  ",
            titleClashId = "two-space-owner",
        )
        assertEquals("REPLACE", blanks.text("action"))
        assertEquals("  ", blanks.text("title"))
        assertEquals("two-space-owner", blanks.obj("delete")!!.text("id"))

        // 没有精确同名的旧行：原样插入（不 trim、不当作空标题）。
        val verbatim = planSession("REPLACE_SAME", "c1", "  ")
        assertEquals("INSERT", verbatim.text("action"))
        assertEquals("  ", verbatim.text("title"))
    }

    @Test
    fun `回收站里的同名会话仍参与判重与替换`() {
        // host 的 findIdByTitle / findExistingId / allTitles 都不按 deletedAt 过滤，
        // 所以回收站行和普通行一样进入计划；计划里没有"回收站"特例。
        val trashedSameTitle = planSession(
            "REPLACE_SAME", "c1", "旧标题",
            titleClashId = "trashed-row",
        )
        assertEquals("REPLACE", trashedSameTitle.text("action"))
        assertEquals("trashed-row", trashedSameTitle.obj("delete")!!.text("id"))

        val trashedSameId = planSession("MERGE", "trashed-row", "旧标题", existingId = "trashed-row")
        assertEquals("SKIP", trashedSameId.text("action"))

        val trashedTitleClash = planSession(
            "RENAME", "c2", "旧标题",
            existingId = "c2",
            takenTitles = listOf("旧标题"),
        )
        assertEquals("RENAME", trashedTitleClash.text("action"))
        assertEquals("旧标题（副本）", trashedTitleClash.text("title"))
    }

    // ── RENAME ───────────────────────────────────────────────

    @Test
    fun `RENAME 在标题或 id 任一撞名时改名换 id，并重映射压缩摘要`() {
        val plan = planSession(
            "RENAME", "old", "标题",
            takenTitles = listOf("标题", "标题（副本）"),
            compactions = listOf("old-cmp" to "old-a1"),
        )
        assertEquals("RENAME", plan.text("action"))
        val newId = "old~$IMPORT_PLAN_TOKEN"
        assertEquals(newId, plan.text("targetId"))
        assertEquals("标题（副本 2）", plan.text("title"))
        assertNull(plan.obj("delete"))
        assertEquals(listOf("标题（副本 2）"), plan.strings("titlesAdded"))
        val remap = plan.remapPlan()!!
        assertEquals("$newId#", remap.prefix)
        assertEquals(
            listOf(ImportPlanRef(id = "$newId#old-cmp", throughMessageId = "$newId#old-a1")),
            remap.compactions,
        )

        // 只有 id 撞、标题空闲：标题原样保留，仍换 id 与前缀。
        val idOnly = planSession("RENAME", "old", "空闲标题", existingId = "old")
        assertEquals("RENAME", idOnly.text("action"))
        assertEquals("空闲标题", idOnly.text("title"))
        assertEquals(newId, idOnly.text("targetId"))
        assertEquals("$newId#", idOnly.obj("remap")!!.text("prefix"))

        // 本次导入已写入的 id 受保护只影响"删除"，不影响改名换 id。
        val protectedClash = planSession(
            "RENAME", "c1", "标题",
            existingId = "c1",
            protectedIds = listOf("c1"),
            takenTitles = listOf("标题"),
        )
        assertEquals("RENAME", protectedClash.text("action"))
        assertNull(protectedClash.obj("delete"))
        assertEquals("标题（副本）", protectedClash.text("title"))
    }

    @Test
    fun `RENAME 对空标题与空白标题按字面撞名，编号后缀直接拼接`() {
        val emptyTaken = planSession("RENAME", "c1", "", takenTitles = listOf("", "别的"))
        assertEquals("RENAME", emptyTaken.text("action"))
        assertEquals("（副本）", emptyTaken.text("title"))

        val blankTaken = planSession("RENAME", "c1", "  ", takenTitles = listOf("", " ", "  "))
        assertEquals("RENAME", blankTaken.text("action"))
        assertEquals("  （副本）", blankTaken.text("title"))

        val emptyFree = planSession("RENAME", "c1", "", takenTitles = listOf(" ", "别的"))
        assertEquals("INSERT", emptyFree.text("action"))
        assertEquals("", emptyFree.text("title"))

        val blankFree = planSession("RENAME", "c1", " ", takenTitles = listOf("", "  "))
        assertEquals("INSERT", blankFree.text("action"))
        assertEquals(" ", blankFree.text("title"))
    }

    @Test
    fun `RENAME 在副本候选全部被占用时按旧错误拒绝`() {
        // 病态本地化模板（空后缀）让所有候选都等于原标题；旧 uniqueCopyTitle
        // 拿不到候选就 error(...)，计划返回 REJECT + 同一句 message。
        val exhausted = planSession(
            "RENAME", "c1", "标题",
            takenTitles = listOf("标题"),
            copySuffix = "",
            copySuffixN = "",
        )
        assertEquals("REJECT", exhausted.text("action"))
        assertEquals("TITLE_EXHAUSTED", exhausted.text("code"))
        assertEquals("backupUniqueCopyTitle returned null", exhausted.text("message"))
        assertNull(exhausted.obj("delete"))
        assertTrue(exhausted.strings("titlesAdded").isEmpty())
        assertNull(exhausted.obj("remap"))
    }

    // ── SYNC_APPLY ───────────────────────────────────────────

    @Test
    fun `SYNC_APPLY 按 id 原地替换并保留草稿与收藏`() {
        val plan = planSession(
            "SYNC_APPLY", "c1", "标题",
            existingId = "c1",
            titleClashId = "same-title-elsewhere",
            takenTitles = listOf("标题"),
        )
        assertEquals("SYNC_APPLY", plan.text("action"))
        assertEquals("c1", plan.text("targetId"))
        assertEquals("标题", plan.text("title"))
        // 草稿/收藏保留；附件引用表清掉重建；压缩检查点删除。
        assertEquals(deleteJson("c1", "keep", "keep", "clear", "delete"), plan.obj("delete"))
        assertNull(plan.obj("remap"))
        assertEquals(listOf("标题"), plan.strings("titlesAdded"))
    }

    @Test
    fun `SYNC_APPLY 只按 id 定位，同名不同 id 的本地会话绝不被删`() {
        // 远端分片 id 本地不存在：即使本地有同名会话，也只插入，不删除。
        val inserted = planSession(
            "SYNC_APPLY", "remote-id", "标题",
            titleClashId = "local-same-title",
            takenTitles = listOf("标题"),
        )
        assertEquals("INSERT", inserted.text("action"))
        assertEquals("remote-id", inserted.text("targetId"))
        assertEquals("标题", inserted.text("title"))
        assertNull(inserted.obj("delete"))
        assertNull(inserted.obj("remap"))
        assertEquals(listOf("标题"), inserted.strings("titlesAdded"))

        // 同名行是本次导入刚写入的（protected）：同样不删。
        val protectedTitle = planSession(
            "SYNC_APPLY", "remote-id", "标题",
            titleClashId = "c1",
            protectedIds = listOf("c1"),
        )
        assertEquals("INSERT", protectedTitle.text("action"))
        assertNull(protectedTitle.obj("delete"))
    }

    @Test
    fun `SYNC_APPLY 同一轮重复源 id 不拒绝，覆盖写入且不做清理`() {
        // 与 REPLACE_SAME 的安全边界不同：同步里 existingId 已在 protectedIds 中时
        // 不删不清理，后续 upsert 直接覆盖同一 id；不会 REJECT。
        val repeated = planSession(
            "SYNC_APPLY", "c1", "标题",
            existingId = "c1",
            protectedIds = listOf("c1"),
            takenTitles = listOf("标题"),
        )
        assertEquals(
            buildJsonObject {
                put("action", "INSERT")
                put("targetId", "c1")
                put("title", "标题")
                put("delete", JsonNull)
                put("remap", JsonNull)
                put("titlesAdded", buildJsonArray { add(JsonPrimitive("标题")) })
                put("code", JsonNull)
                put("message", JsonNull)
            },
            repeated,
        )
    }

    // ── 畸形输入 ─────────────────────────────────────────────

    @Test
    fun `畸形或字段缺失的请求返回 null 而不是猜测`() {
        assertNull(rawPlanSession("not json"))
        assertNull(rawPlanSession("{}"))
        assertNull(rawPlanSession("[]"))
        // 未知 mode / 小写 mode。
        assertNull(
            rawPlanSession(
                """{"mode":"OVERWRITE","source":{"id":"c1","title":"t"},"newIdToken":"x","copySuffix":"","copySuffixN":""}""",
            ),
        )
        assertNull(
            rawPlanSession(
                """{"mode":"merge","source":{"id":"c1","title":"t"},"newIdToken":"x","copySuffix":"","copySuffixN":""}""",
            ),
        )
        // 缺 newIdToken / copySuffix / copySuffixN / source。
        assertNull(rawPlanSession("""{"mode":"MERGE","source":{"id":"c1","title":"t"}}"""))
        assertNull(rawPlanSession("""{"mode":"MERGE","source":{"id":"c1","title":7},"newIdToken":"x","copySuffix":"","copySuffixN":""}"""))
        assertNull(rawPlanSession("""{"mode":"MERGE","source":{"id":"c1","title":"t"},"newIdToken":"x","copySuffix":"","copySuffixN":"","takenTitles":"x"}"""))
    }
}
