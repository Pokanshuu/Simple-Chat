package com.simplechat.app.data

import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.MessageLight
import com.simplechat.app.ui.chat.MessageRole
import com.simplechat.app.ui.chat.UiMessage
import com.simplechat.app.ui.chat.validCompaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「复制对话」的 JVM 契约 / 接线测试。
 *
 * 共享规则本体（标题唯一性、过滤回收站 / 墓碑、父链 / versionGroup / active
 * 重映射、压缩摘要边界重映射）在 Rust `conversation_duplicate.rs` 的单测里逐条钉住；
 * 这里通过 **UniFFI 真实导出** `conversation_duplicate_plan` 走一遍 JSON 往返，
 * 验证 Kotlin 适配器把源骨架 / 摘要 / 本地化后缀模板 / UUID 池正确送入、把计划
 * 映射回实体，并覆盖无法用 Rust 测的 Kotlin 平台映射（`duplicateFor` 的列保留、
 * 附件路径提取）与真实 `validCompaction` 命中。
 *
 * 仓储事务本身（Room / 文件）由设备回归与 lead 的模拟器验收覆盖。
 */
class ConversationDuplicatePlannerTest {

    private val suffix = "（副本）"
    private val suffixNTemplate = "（副本 %1\$d）"
    private val enSuffix = " (Copy)"
    private val enSuffixNTemplate = " (Copy %1\$d)"

    private fun light(
        id: String,
        parentId: String = "",
        active: Boolean = false,
        variantIndex: Int = 0,
        trashedAt: Long? = null,
        deletedNode: Boolean = false,
        versionGroup: String? = null,
        role: String = if (id.startsWith("a")) "assistant" else "user",
        createdAt: Long = 0,
    ) = MessageLight(
        id = id,
        parentId = parentId,
        variantIndex = variantIndex,
        active = active,
        role = role,
        status = "DONE",
        createdAt = createdAt,
        versionGroup = versionGroup,
        trashedAt = trashedAt,
        isDeletedNode = deletedNode,
    )

    private fun plan(
        rows: List<MessageLight>,
        compactions: List<CompactionEntity> = emptyList(),
        sourceTitle: String = "源会话",
        takenTitles: List<String> = emptyList(),
        copySuffix: String = suffix,
        copySuffixN: String = suffixNTemplate,
        newConversationId: String = "copy-conv",
    ): DuplicatePlan {
        var messageSeq = 0
        var compactionSeq = 0
        var groupSeq = 0
        return ConversationDuplicatePlanner.plan(
            rows = rows,
            compactions = compactions,
            sourceTitle = sourceTitle,
            takenTitles = takenTitles,
            copySuffix = copySuffix,
            copySuffixN = copySuffixN,
            newConversationId = newConversationId,
            newMessageId = { "n${++messageSeq}" },
            newCompactionId = { "c${++compactionSeq}" },
            newGroupKey = { "g${++groupSeq}" },
        )
    }

    /** 标题也走真实 Rust 规则：空消息列表即可单独验证后缀 / 撞名编号。 */
    private fun titleOf(
        sourceTitle: String,
        takenTitles: List<String>,
        copySuffix: String = suffix,
        copySuffixN: String = suffixNTemplate,
    ): String = plan(
        rows = emptyList(),
        sourceTitle = sourceTitle,
        takenTitles = takenTitles,
        copySuffix = copySuffix,
        copySuffixN = copySuffixN,
    ).title

    private fun DuplicatePlan.bySource(sourceId: String): DuplicateMessagePlan =
        messages.single { it.sourceId == sourceId }

    /** 沿新树的 active 边走一遍（与 `MessageTree.activePath` 同一规则）。 */
    private fun DuplicatePlan.activeChain(): List<DuplicateMessagePlan> {
        val chain = ArrayList<DuplicateMessagePlan>()
        val seen = HashSet<String>()
        var parent = MessageEntity.ROOT_PARENT
        while (true) {
            val next = messages
                .filter { it.parentId == parent && it.active }
                .minByOrNull { it.variantIndex } ?: break
            if (!seen.add(next.id)) break
            chain += next
            parent = next.id
        }
        return chain
    }

    /** 每一条都要满足的结构不变量：id 全新且唯一、无悬空 parentId、同父 variantIndex 不重、至多一个 active。 */
    private fun assertStructurallySound(plan: DuplicatePlan, rows: List<MessageLight>) {
        val oldIds = rows.map { it.id }.toSet()
        val newIds = plan.messages.map { it.id }
        val visibleIds = rows.filter { it.visible }.map { it.id }.toSet()
        assertEquals("each kept message exactly once", visibleIds, plan.sourceToNewId.keys)
        assertEquals("dropped = trash + tombstones", rows.map { it.id }.toSet() - visibleIds, plan.droppedMessageIds)
        assertEquals(plan.messages.size, newIds.size)
        assertEquals("new message ids must be unique", newIds.size, newIds.toSet().size)
        assertTrue("new ids must not reuse source ids", newIds.none { it in oldIds || it.isEmpty() })
        plan.messages.forEach { message ->
            assertTrue(
                "dangling parentId ${message.parentId} (source ${message.sourceId})",
                message.parentId.isEmpty() || message.parentId in newIds,
            )
            assertTrue("source id must not leak into parentId", message.parentId !in oldIds)
        }
        plan.messages.groupBy { it.parentId }.forEach { (parent, siblings) ->
            assertEquals(
                "variantIndex must be unique under parent $parent",
                siblings.size,
                siblings.map { it.variantIndex }.toSet().size,
            )
            assertEquals(
                "variantIndex must be contiguous from 0 under parent $parent",
                (0 until siblings.size).toList(),
                siblings.map { it.variantIndex }.sorted(),
            )
            assertTrue(
                "at most one active child under parent $parent",
                siblings.count { it.active } <= 1,
            )
        }
        // 新父链不能成环（坏数据里的保留消息环必须在复制时断开）。
        val byNewId = plan.messages.associateBy { it.id }
        plan.messages.forEach { start ->
            val seen = HashSet<String>()
            var currentId: String? = start.id
            while (currentId != null) {
                assertTrue("parent cycle reaches ${byNewId[currentId]?.sourceId}", seen.add(currentId))
                val node = byNewId.getValue(currentId)
                currentId = node.parentId.takeIf { it.isNotEmpty() }
            }
        }
    }

    // ── 标题 ──────────────────────────────────────────────

    @Test
    fun `first copy is strictly source title plus localized suffix`() {
        // 即使原标题本身没被占用，副本也必须是「标题+（副本）」，而不是原标题。
        assertEquals("周末计划（副本）", titleOf("周末计划", listOf("别的")))
        assertEquals("周末计划（副本）", titleOf("周末计划", emptyList()))
        assertEquals("周末计划（副本）", titleOf("周末计划", listOf("周末计划", "别的")))
        assertEquals(" (Copy)", titleOf("", emptyList(), enSuffix, enSuffixNTemplate))
    }

    @Test
    fun `title collisions number deterministically`() {
        assertEquals(
            "周末计划（副本 2）",
            titleOf("周末计划", listOf("周末计划", "周末计划（副本）")),
        )
        assertEquals(
            "周末计划（副本 3）",
            titleOf(
                "周末计划",
                listOf("周末计划", "周末计划（副本）", "周末计划（副本 2）"),
            ),
        )
        // 跳过已被占用的序号，取最小的空位（顺序确定，不依赖集合遍历顺序）。
        assertEquals(
            "周末计划（副本 2）",
            titleOf(
                "周末计划",
                listOf("周末计划", "周末计划（副本）", "周末计划（副本 3）", "周末计划（副本 4）"),
            ),
        )
        // 回收站里的同名也算占用：标题集合来自全库（allTitles 不带 deletedAt 过滤）。
        assertEquals(
            "周末计划（副本 4）",
            titleOf(
                "周末计划",
                listOf("周末计划（副本）", "周末计划（副本 2）", "周末计划（副本 3）"),
            ),
        )
    }

    @Test
    fun `copying a copy appends the suffix again instead of stripping it`() {
        assertEquals(
            "周末计划（副本）（副本）",
            titleOf(
                "周末计划（副本）",
                listOf("周末计划", "周末计划（副本）"),
            ),
        )
        assertEquals(
            "周末计划（副本）（副本 2）",
            titleOf(
                "周末计划（副本）",
                listOf("周末计划", "周末计划（副本）", "周末计划（副本）（副本）"),
            ),
        )
    }

    @Test
    fun `english copy title keeps the leading space and numbers copies`() {
        assertEquals("Plan (Copy)", titleOf("Plan", listOf("Plan"), enSuffix, enSuffixNTemplate))
        assertEquals(
            "Plan (Copy 2)",
            titleOf("Plan", listOf("Plan", "Plan (Copy)"), enSuffix, enSuffixNTemplate),
        )
        assertEquals(
            "Plan (Copy) (Copy)",
            titleOf("Plan (Copy)", listOf("Plan", "Plan (Copy)"), enSuffix, enSuffixNTemplate),
        )
    }

    // ── 过滤 + 父链 / 版本 / active ───────────────────────

    @Test
    fun `drops trashed and tombstoned rows and promotes their surviving children`() {
        val rows = listOf(
            light("u1", active = true, variantIndex = 0),
            light("a1", parentId = "u1", active = true, variantIndex = 0),
            light("u2", parentId = "a1", active = true, variantIndex = 0, trashedAt = 111),
            light("a2", parentId = "u2", active = true, variantIndex = 0),
            light("tomb", parentId = "a1", variantIndex = 1, deletedNode = true),
            light("u3", parentId = "tomb", variantIndex = 0),
            light("a1old", parentId = "u1", variantIndex = 1),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)

        assertEquals(setOf("u2", "tomb"), result.droppedMessageIds)
        assertEquals(listOf("u1", "a1", "a2", "u3", "a1old"), result.messages.map { it.sourceId })

        // u1 -> a1 -> a2（a2 跨过被删的 u2 接到 a1；u3 跨过墓碑接到 a1）。
        assertEquals("", result.bySource("u1").parentId)
        assertEquals(result.bySource("u1").id, result.bySource("a1").parentId)
        assertEquals(result.bySource("a1").id, result.bySource("a2").parentId)
        assertEquals(result.bySource("a1").id, result.bySource("u3").parentId)
        assertEquals(result.bySource("u1").id, result.bySource("a1old").parentId)

        // 原 a1 下的保留孩子按先序：a2（来自 u2 的位置 0）、u3（来自 tomb 的位置 1）。
        assertEquals(0, result.bySource("a2").variantIndex)
        assertEquals(1, result.bySource("u3").variantIndex)
        // 原 u1 下的两个保留孩子：a1（v0）、a1old（v1）。
        assertEquals(0, result.bySource("a1").variantIndex)
        assertEquals(1, result.bySource("a1old").variantIndex)

        // active 路径：u1 -> a1 -> a2；隐藏桥 u2 由它下面第一个保留消息 a2 接任。
        assertTrue(result.bySource("u1").active)
        assertTrue(result.bySource("a1").active)
        assertTrue(result.bySource("a2").active)
        assertFalse(result.bySource("a1old").active)
        assertFalse(result.bySource("u3").active)
        assertEquals(listOf("u1", "a1", "a2"), result.activeChain().map { it.sourceId })
    }

    @Test
    fun `explicit displayed active path wins and falls back when a deleted bridge has no survivor`() {
        val rows = listOf(
            light("u1", active = true, variantIndex = 0),
            light("a1", parentId = "u1", active = true, variantIndex = 0),
            light("u2", parentId = "a1", active = true, variantIndex = 0, trashedAt = 5),
            light("u2b", parentId = "a1", variantIndex = 1),
            light("a1old", parentId = "u1", variantIndex = 1),
        )
        // 源会话的显示路径（Rust active_path_for_projection，规划器内部自算）：active 的 u2 被删且没有可见后代，
        // 于是回退到第一个可见兄弟 u2b。
        val result = plan(rows)
        assertStructurallySound(result, rows)

        assertEquals(setOf("u2"), result.droppedMessageIds)
        assertEquals(result.bySource("a1").id, result.bySource("u2b").parentId)
        assertEquals(0, result.bySource("u2b").variantIndex)
        assertTrue(result.bySource("u2b").active)
        assertFalse(result.bySource("a1old").active)
        assertEquals(listOf("u1", "a1", "u2b"), result.activeChain().map { it.sourceId })
    }

    @Test
    fun `inactive branches keep their own selected versions`() {
        val rows = listOf(
            light("u1", active = true),
            light("a1", parentId = "u1", active = true),
            light("a1b", parentId = "u1", variantIndex = 1),
            light("u2", parentId = "a1b", active = true),
            light("a2", parentId = "u2", active = true, variantIndex = 0),
            light("a2old", parentId = "u2", variantIndex = 1),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)

        assertTrue(result.bySource("a1").active)
        // 不在当前路径上的分支 a1b，其内部的选中版本（u2 -> a2）原样保留。
        assertFalse(result.bySource("a1b").active)
        assertTrue(result.bySource("u2").active)
        assertTrue(result.bySource("a2").active)
        assertFalse(result.bySource("a2old").active)
        assertEquals(listOf("u1", "a1"), result.activeChain().map { it.sourceId })
        // 所有保留消息都在（两条分支的旧版本也都在）。
        assertEquals(setOf("u1", "a1", "a1b", "u2", "a2", "a2old"), result.messages.map { it.sourceId }.toSet())
    }

    @Test
    fun `off-path branch with a deleted active bridge selects its first surviving descendant`() {
        val rows = listOf(
            light("u1", active = true),
            light("a1", parentId = "u1", active = true),
            light("a1b", parentId = "u1", variantIndex = 1),
            light("h1", parentId = "a1b", active = true, trashedAt = 7, variantIndex = 0),
            light("c1", parentId = "h1", variantIndex = 0),
            light("k1", parentId = "a1b", variantIndex = 1),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)
        assertEquals(setOf("h1"), result.droppedMessageIds)
        // 若进入 a1b 分支：源会话会经 active 的桥 h1 落到 c1；副本里 c1 被提升为 a1b 的孩子并接任 active。
        assertEquals(result.bySource("a1b").id, result.bySource("c1").parentId)
        assertEquals(result.bySource("a1b").id, result.bySource("k1").parentId)
        assertTrue(result.bySource("c1").active)
        assertFalse(result.bySource("k1").active)
        assertEquals(0, result.bySource("c1").variantIndex)
        assertEquals(1, result.bySource("k1").variantIndex)
    }

    @Test
    fun `children promoted from several hidden siblings get collision-free contiguous variants`() {
        val rows = listOf(
            light("u1", active = true),
            light("a1", parentId = "u1", active = true),
            light("h1", parentId = "a1", trashedAt = 10, variantIndex = 0),
            light("c1", parentId = "h1", variantIndex = 0),
            light("h2", parentId = "a1", trashedAt = 11, variantIndex = 1),
            light("c2", parentId = "h2", variantIndex = 0),
            light("k", parentId = "a1", variantIndex = 2),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)
        assertEquals(setOf("h1", "h2"), result.droppedMessageIds)
        assertEquals(listOf("c1", "c2", "k"), result.messages.filter { it.parentId == result.bySource("a1").id }.map { it.sourceId })
        assertEquals(listOf(0, 1, 2), listOf("c1", "c2", "k").map { result.bySource(it).variantIndex })
        assertTrue(result.bySource("k").active)
        assertFalse(result.bySource("c1").active)
        assertFalse(result.bySource("c2").active)
        assertEquals(listOf("u1", "a1", "k"), result.activeChain().map { it.sourceId })
    }

    @Test
    fun `tombstone bridge behaves like trash and orphaned parents attach to root`() {
        val rows = listOf(
            light("u1", active = true, variantIndex = 0),
            light("a1", parentId = "u1", active = true, variantIndex = 0),
            light("orphan", parentId = "ghost", variantIndex = 5),
            light("cycleA", parentId = "cycleB", variantIndex = 0),
            light("cycleB", parentId = "cycleA", variantIndex = 0),
            light("tomb", parentId = "a1", deletedNode = true, variantIndex = 1),
            light("u2", parentId = "tomb", active = true, variantIndex = 0),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)
        assertEquals(setOf("tomb"), result.droppedMessageIds)
        assertEquals("", result.bySource("orphan").parentId)
        assertEquals("", result.bySource("cycleA").parentId)
        // 环在保留父链上被断开：按源行顺序，先遇到 cycleA，它的父边断到根；cycleB 仍挂在 cycleA 下。
        assertEquals(result.bySource("cycleA").id, result.bySource("cycleB").parentId)
        assertEquals(result.bySource("a1").id, result.bySource("u2").parentId)
        // 环里的消息不能互相指着对方。
        assertFalse(
            result.bySource("cycleA").parentId == result.bySource("cycleB").id &&
                result.bySource("cycleB").parentId == result.bySource("cycleA").id,
        )
        // 正常根分支的 active 不受孤儿 / 环影响。
        assertTrue(result.bySource("u1").active)
        assertTrue(result.bySource("a1").active)
        // a1 原孩子只有被删的墓碑 tomb（未选中）；提升上来的 u2 成为第一个保留孩子，
        // 接任 active（否则打开副本时可见兜底也会显示它）。
        assertTrue(result.bySource("u2").active)
        assertEquals(listOf("u1", "a1", "u2"), result.activeChain().map { it.sourceId })
    }

    // ── versionGroup ──────────────────────────────────────

    @Test
    fun `versionGroup keys are remapped to fresh ids without dangling references`() {
        val rows = listOf(
            light("u1", active = true, variantIndex = 0),
            light("a1", parentId = "u1", active = true, variantIndex = 0, versionGroup = "u1"),
            light("a1b", parentId = "u1", variantIndex = 1, versionGroup = ""),
            light("a1c", parentId = "u1", variantIndex = 2, versionGroup = "opaque-key"),
            light("a1d", parentId = "u1", variantIndex = 3, versionGroup = "opaque-key"),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)

        // 指向保留消息 → 换成该消息的新 id。
        assertEquals(result.bySource("u1").id, result.bySource("a1").versionGroup)
        // 空串保持空串（历史导入“无跨父分组”的约定）。
        assertEquals("", result.bySource("a1b").versionGroup)
        // 认不出来的旧组键换成新组键，且原来同组的仍同组、不再泄漏旧键。
        val freshKey = result.bySource("a1c").versionGroup
        assertTrue(freshKey != null && freshKey.isNotEmpty())
        assertNotEquals("opaque-key", freshKey)
        assertEquals(freshKey, result.bySource("a1d").versionGroup)
        assertEquals(result.bySource("a1c").versionGroup, result.bySource("a1d").versionGroup)
    }

    @Test
    fun `versionGroup that pointed at a dropped message points at its nearest kept ancestor`() {
        val rows = listOf(
            light("u1", active = true, variantIndex = 0),
            light("a1", parentId = "u1", active = true, variantIndex = 0),
            light("h1", parentId = "a1", trashedAt = 3, variantIndex = 1),
            light("c1", parentId = "h1", active = true, variantIndex = 0, versionGroup = "h1"),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)
        assertEquals(setOf("h1"), result.droppedMessageIds)
        assertEquals(result.bySource("a1").id, result.bySource("c1").parentId)
        assertEquals(result.bySource("a1").id, result.bySource("c1").versionGroup)
        assertNotEquals("h1", result.bySource("c1").versionGroup)
    }

    @Test
    fun `versionGroup pointing at a dropped root message gets a fresh group key`() {
        val rows = listOf(
            light("u1", active = true, variantIndex = 0),
            light("h0", trashedAt = 4, variantIndex = 1),
            light("c0", parentId = "h0", variantIndex = 0, versionGroup = "h0"),
            light("c0b", parentId = "h0", variantIndex = 1, versionGroup = "h0"),
        )
        val result = plan(rows)
        assertStructurallySound(result, rows)
        assertEquals(setOf("h0"), result.droppedMessageIds)
        assertEquals("", result.bySource("c0").parentId)
        assertEquals("", result.bySource("c0b").parentId)
        val key = result.bySource("c0").versionGroup
        assertTrue(key != null && key.isNotEmpty() && key != "h0")
        assertEquals(key, result.bySource("c0b").versionGroup)
    }

    // ── 压缩摘要 ──────────────────────────────────────────

    private fun compaction(id: String, through: String, summary: String = "summary-$id", createdAt: Long = 1, updatedAt: Long = 2) =
        CompactionEntity(
            id = id,
            conversationId = "source-conv",
            throughMessageId = through,
            summary = summary,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )

    private fun DuplicatePlan.uiActivePath(rows: List<MessageLight>): List<UiMessage> {
        val sourceById = rows.associateBy { it.id }
        return activeChain().map { planned ->
            val source = sourceById.getValue(planned.sourceId)
            UiMessage(
                id = planned.id,
                role = if (source.role == "assistant") MessageRole.ASSISTANT else MessageRole.USER,
                content = "text-${planned.sourceId}",
                parentId = planned.parentId,
                variantIndex = planned.variantIndex,
            )
        }
    }

    @Test
    fun `compactions follow kept messages and drop boundaries that were excluded`() {
        val rows = listOf(
            light("u1", active = true),
            light("a1", parentId = "u1", active = true),
            light("u2", parentId = "a1", active = true),
            light("a2", parentId = "u2", active = true, variantIndex = 0),
            light("aOld", parentId = "u2", trashedAt = 8, variantIndex = 1),
        )
        val compactions = listOf(
            compaction("cmp1", "a2", summary = "前情", createdAt = 10, updatedAt = 20),
            compaction("cmp2", "u2", summary = "更早", createdAt = 30, updatedAt = 40),
            compaction("cmp-trash", "aOld", summary = "盖住已删消息"),
            compaction("cmp-missing", "ghost", summary = "盖住不存在的消息"),
        )
        val result = plan(rows, compactions)
        assertStructurallySound(result, rows)

        assertEquals(listOf("c1", "c2"), result.compactions.map { it.id })
        assertEquals(setOf("cmp-trash", "cmp-missing"), result.droppedCompactionIds)
        val copiedFirst = result.compactions[0]
        assertEquals("c1", copiedFirst.id)
        assertEquals("copy-conv", copiedFirst.conversationId)
        assertEquals(result.bySource("a2").id, copiedFirst.throughMessageId)
        assertEquals("前情", copiedFirst.summary)
        assertEquals(10L, copiedFirst.createdAt)
        assertEquals(20L, copiedFirst.updatedAt)
        assertEquals(result.bySource("u2").id, result.compactions[1].throughMessageId)

        // 没有任何摘要再指向旧消息 id 或副本里不存在的消息。
        val newIds = result.messages.map { it.id }.toSet()
        val oldIds = rows.map { it.id }.toSet()
        result.compactions.forEach { compaction ->
            assertTrue("dangling throughMessageId ${compaction.throughMessageId}", compaction.throughMessageId in newIds)
            assertTrue(compaction.throughMessageId !in oldIds)
        }

        // 真正的判据：用请求装配的 validCompaction 验证副本的 active 路径能命中这条摘要。
        val path = result.uiActivePath(rows)
        assertEquals(listOf("u1", "a1", "u2", "a2"), result.activeChain().map { it.sourceId })
        assertEquals(copiedFirst, validCompaction(path, copiedFirst))
        assertEquals(result.compactions[1], validCompaction(path, result.compactions[1]))
        // 旧边界的摘要（即使 id 被换成新值）在副本里不生效。
        assertNull(validCompaction(path, copiedFirst.copy(throughMessageId = "a2")))
        // 被排除边界的摘要不会以任何形式出现在副本里。
        assertTrue(result.compactions.none { it.summary == "盖住已删消息" || it.summary == "盖住不存在的消息" })
    }

    @Test
    fun `compaction not on the active path is still duplicated with a live boundary`() {
        // 源会话同一时刻只选一条摘要，但库里可能留着别的分支的摘要；边界消息保留就一起带走。
        val rows = listOf(
            light("u1", active = true),
            light("a1", parentId = "u1", active = true, variantIndex = 0),
            light("a1b", parentId = "u1", variantIndex = 1),
        )
        val compactions = listOf(compaction("cmp-branch", "a1b", summary = "旧分支摘要"))
        val result = plan(rows, compactions)
        assertStructurallySound(result, rows)
        assertEquals(1, result.compactions.size)
        assertEquals(result.bySource("a1b").id, result.compactions.single().throughMessageId)
        assertEquals("旧分支摘要", result.compactions.single().summary)
        // 它不在当前 active 路径上，所以请求装配不会选中它（与源会话一致）。
        assertNull(validCompaction(result.uiActivePath(rows), result.compactions.single()))
    }

    @Test
    fun `all-trashed conversation copies as an empty conversation without dangling compactions`() {
        val rows = listOf(
            light("u1", active = true, trashedAt = 1),
            light("a1", parentId = "u1", trashedAt = 2),
            light("tomb", parentId = "u1", deletedNode = true),
        )
        val compactions = listOf(compaction("cmp1", "a1"))
        val result = plan(rows, compactions)
        assertStructurallySound(result, rows)
        assertTrue(result.messages.isEmpty())
        assertTrue(result.compactions.isEmpty())
        assertEquals(setOf("u1", "a1", "tomb"), result.droppedMessageIds)
        assertEquals(setOf("cmp1"), result.droppedCompactionIds)
    }

    // ── 实体映射：其余列原样保留 ──────────────────────────

    private fun entity(id: String, attachments: String? = null) = MessageEntity(
        id = id,
        conversationId = "source-conv",
        parentId = "p",
        variantIndex = 0,
        active = false,
        role = "user",
        content = "x",
        attachments = attachments,
        createdAt = 1,
    )

    @Test
    fun `conversation copy keeps every metadata column and resets list position fields`() {
        val origin = ConversationEntity(
            id = "source-conv",
            title = "原标题",
            mode = "ROLEPLAY",
            provider = "provider-x",
            model = "model-y",
            systemPrompt = "会话系统提示词",
            createdAt = 100,
            updatedAt = 200,
            pinned = true,
            pinnedAt = 300,
            memoryEnabled = false,
            deletedAt = 400,
            wallpaperOverride = "{\"fileName\":\"wallpaper_x.jpg\"}",
            agentSession = "{\"schemaVersion\":1}",
        )
        val copy = origin.duplicateFor(
            newId = "new-conv",
            title = "原标题（副本）",
            now = 999,
            wallpaperOverride = "{\"fileName\":\"wallpaper_y.jpg\"}",
        )
        assertEquals("new-conv", copy.id)
        assertEquals("原标题（副本）", copy.title)
        assertEquals(999L, copy.createdAt)
        assertEquals(999L, copy.updatedAt)
        assertFalse(copy.pinned)
        assertNull(copy.pinnedAt)
        assertNull(copy.deletedAt)
        assertEquals("wallpaper_y.jpg" in copy.wallpaperOverride.orEmpty(), true)
        // 其余所有列原样带过去。
        assertEquals("ROLEPLAY", copy.mode)
        assertEquals("provider-x", copy.provider)
        assertEquals("model-y", copy.model)
        assertEquals("会话系统提示词", copy.systemPrompt)
        assertFalse(copy.memoryEnabled)
        assertEquals("{\"schemaVersion\":1}", copy.agentSession)
    }

    @Test
    fun `message copy keeps every content and usage column while replacing identity and trash flags`() {
        val attachments = Attachments.encode(
            listOf(Attachment(Attachment.Kind.IMAGE, "a.png", "image/png", "", 10, 20, path = "stored.png")),
        )
        val source = MessageEntity(
            id = "old",
            conversationId = "source-conv",
            parentId = "old-parent",
            variantIndex = 3,
            active = false,
            role = "assistant",
            content = "正文",
            attachments = attachments,
            reasoning = "思考",
            status = "ERROR",
            errorMessage = "boom",
            model = "deepseek-flash",
            excluded = true,
            thinkingMs = 11,
            ttftMs = 22,
            tps = 33.5f,
            tokensIn = 44,
            tokensOut = 55,
            cacheHitTokens = 66,
            timeline = "[{\"type\":\"text\"}]",
            stopReason = "max_tokens",
            imageGeneration = true,
            imageRequest = "{\"prompt\":\"x\"}",
            createdAt = 1234,
            versionGroup = "group-old",
            trashedAt = 999,
            trashOperationId = "op",
            isDeletedNode = true,
        )
        val planned = DuplicateMessagePlan(
            sourceId = "old",
            id = "new",
            parentId = "new-parent",
            variantIndex = 2,
            active = true,
            versionGroup = "group-new",
        )
        val copy = source.duplicateFor(planned, "new-conv")

        assertEquals("new", copy.id)
        assertEquals("new-conv", copy.conversationId)
        assertEquals("new-parent", copy.parentId)
        assertEquals(2, copy.variantIndex)
        assertTrue(copy.active)
        assertEquals("group-new", copy.versionGroup)
        assertNull(copy.trashedAt)
        assertNull(copy.trashOperationId)
        assertFalse(copy.isDeletedNode)

        assertEquals("assistant", copy.role)
        assertEquals("正文", copy.content)
        assertEquals(attachments, copy.attachments)
        assertEquals("思考", copy.reasoning)
        assertEquals("ERROR", copy.status)
        assertEquals("boom", copy.errorMessage)
        assertEquals("deepseek-flash", copy.model)
        assertTrue(copy.excluded)
        assertEquals(11L, copy.thinkingMs)
        assertEquals(22L, copy.ttftMs)
        assertEquals(33.5f, copy.tps!!, 0.0001f)
        assertEquals(44, copy.tokensIn)
        assertEquals(55, copy.tokensOut)
        assertEquals(66, copy.cacheHitTokens)
        assertEquals("[{\"type\":\"text\"}]", copy.timeline)
        assertEquals("max_tokens", copy.stopReason)
        assertTrue(copy.imageGeneration)
        assertEquals("{\"prompt\":\"x\"}", copy.imageRequest)
        assertEquals(1234L, copy.createdAt)
    }

    @Test
    fun `attachment refs cover only stored image paths and are deduplicated`() {
        val inline = entity(
            "inline",
            Attachments.encode(
                listOf(
                    Attachment(Attachment.Kind.IMAGE, "inline.png", "image/png", data = "base64-bytes"),
                    Attachment(Attachment.Kind.TEXT, "notes.txt", data = "文本原文"),
                ),
            ),
        )
        val stored = entity(
            "stored",
            Attachments.encode(
                listOf(
                    Attachment(Attachment.Kind.IMAGE, "a.png", "image/png", data = "", path = "p1.png"),
                    Attachment(Attachment.Kind.IMAGE, "b.png", "image/png", data = "", path = "p1.png"),
                    Attachment(Attachment.Kind.IMAGE, "c.png", "image/png", data = "", path = "p2.png"),
                ),
            ),
        )
        val broken = entity("broken", "{not json")
        val none = entity("none", null)
        val blank = entity("blank", "")

        assertEquals(
            listOf("p1.png", "p2.png"),
            duplicateAttachmentRefPaths(listOf(inline, stored, broken, none, blank)),
        )
        assertTrue(duplicateAttachmentRefPaths(listOf(inline, none, broken)).isEmpty())
    }
}
