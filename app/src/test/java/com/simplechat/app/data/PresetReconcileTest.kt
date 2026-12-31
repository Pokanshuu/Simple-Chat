package com.simplechat.app.data

import com.simplechat.app.db.PresetEntity
import com.simplechat.app.ui.chat.Preset
import com.simplechat.core.presetCatalogDefaults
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
    fun `已下线的思维链预设只删除未编辑版本`() {
        val ids = listOf("cot-first-person", "cot-user-intent", "cot-structured")
        val firstPerson = row(ids[0], createdAt = 500, updatedAt = 900).copy(
            name = "第一人称内心活动",
            content = "你在思考阶段使用中文。先以第一人称“我”记录简短的内心活动：我收到的请求是什么、我正在权衡什么、下一步准备怎么做。只写真正影响判断的内容，不复述题目，不堆砌形容词。内心活动结束后继续完成任务。最终回答不要重复内心活动，除非用户明确要求。",
        )
        val userEdited = row(ids[1], createdAt = 500, updatedAt = 900).copy(
            name = "我的意图分析",
            content = "用户自己的思维链提示词",
        )
        val structured = row(ids[2], createdAt = 500, updatedAt = 900).copy(
            name = "Structured reasoning",
            content = "在思考阶段使用中文，按“识别意图 → 列出已知条件与假设 → 比较关键方案 → 检查风险与反例 → 形成可验证结论”的顺序推进。每一步保持简洁，不展示与结论无关的冗长推演，不虚构尚未验证的信息。最终回答只给出结论、依据和必要的执行步骤。",
        )
        val existing = mapOf(ids[0] to firstPerson, ids[1] to userEdited, ids[2] to structured)
        val plan = planBuiltInPresetReconcile(
            builtIns = emptyList(),
            existing = existing,
            retiredIds = ids,
            removedIds = emptySet(),
            now = now,
        )
        assertEquals(listOf(ids[0], ids[2]), plan.deletes)
        assertTrue(plan.upserts.isEmpty())
    }

    @Test
    fun `思维链退役指纹覆盖旧版中英文六组默认文案`() {
        // 旧版每次启动都会刷新更新时间，只能靠名称 + 正文指纹识别"没改过的默认预设"。
        // P2-8 后指纹表归 Rust `presetCatalogDefaults()`；这里用旧文案字面量反算，
        // 防止 Rust 常量或 FFI 映射漂移。
        val bodies = mapOf(
            "cot-first-person" to "你在思考阶段使用中文。先以第一人称“我”记录简短的内心活动：我收到的请求是什么、我正在权衡什么、下一步准备怎么做。只写真正影响判断的内容，不复述题目，不堆砌形容词。内心活动结束后继续完成任务。最终回答不要重复内心活动，除非用户明确要求。",
            "cot-user-intent" to "在思考阶段先做用户意图分析，并用中文区分：显性请求、隐含目标、关键约束、可能歧义和验收标准。只有歧义会改变结论时才向用户提问；否则采用最保守、可验证的合理假设，并在答案中简短说明。分析完成后直接完成任务，不要在最终回答里机械复述整张分析清单。",
            "cot-structured" to "在思考阶段使用中文，按“识别意图 → 列出已知条件与假设 → 比较关键方案 → 检查风险与反例 → 形成可验证结论”的顺序推进。每一步保持简洁，不展示与结论无关的冗长推演，不虚构尚未验证的信息。最终回答只给出结论、依据和必要的执行步骤。",
        )
        val names = mapOf(
            "cot-first-person" to Pair("第一人称内心活动", "First-person inner monologue"),
            "cot-user-intent" to Pair("用户意图分析", "User intent analysis"),
            "cot-structured" to Pair("结构化思维链", "Structured reasoning"),
        )
        val retiredPresetDefaultFingerprints = presetCatalogDefaults().retiredDefaultFingerprints
            .associate { it.id to it.fingerprints.toSet() }
        bodies.forEach { (id, body) ->
            val expected = names.getValue(id).toList().map { presetReconcileFingerprint(it, body) }.toSet()
            assertEquals(expected, retiredPresetDefaultFingerprints[id])
        }
        assertEquals(bodies.keys, retiredPresetDefaultFingerprints.keys)
    }

    @Test
    fun `内置目录与退役清单来自 Rust FFI，Kotlin 不再硬编码 id 或指纹`() {
        val defaults = presetCatalogDefaults()
        assertEquals(
            listOf("novel", "essay", "poem", "deepseek-client-prompt"),
            defaults.builtIns.map { it.id },
        )
        assertEquals(
            listOf(
                "preset_novel_name" to "preset_novel_body",
                "preset_prose_name" to "preset_prose_body",
                "preset_poem_name" to "preset_poem_body",
                "preset_deepseek_client_name" to "preset_deepseek_client_body",
            ),
            defaults.builtIns.map { it.nameKey to it.contentKey },
        )
        assertEquals(
            listOf("third-person", "slow-pace", "role-a", "cot-first-person", "cot-user-intent", "cot-structured"),
            defaults.retiredIds,
        )
        assertEquals(
            listOf("cot-first-person", "cot-user-intent", "cot-structured"),
            defaults.retiredDefaultFingerprints.map { it.id },
        )
        assertTrue(defaults.retiredDefaultFingerprints.all { it.fingerprints.size == 2 })
        assertTrue(defaults.retiredDefaultFingerprints.flatMap { it.fingerprints }.all { it.length == 64 })
    }

    @Test
    fun `省略退役参数时用 Rust 默认清单和指纹清理旧默认预设`() {
        // 生产调用（ChatRepositoryEditing）只传 builtIns/existing/removedIds/now；
        // 退役 id 与默认指纹必须由 Rust 侧自动补齐，且不改写用户改过的版本。
        val firstPerson = row("cot-first-person", createdAt = 500, updatedAt = 900).copy(
            name = "第一人称内心活动",
            content = "你在思考阶段使用中文。先以第一人称“我”记录简短的内心活动：我收到的请求是什么、我正在权衡什么、下一步准备怎么做。只写真正影响判断的内容，不复述题目，不堆砌形容词。内心活动结束后继续完成任务。最终回答不要重复内心活动，除非用户明确要求。",
        )
        val userEdited = row("cot-user-intent", createdAt = 500, updatedAt = 900).copy(
            name = "我的意图分析",
            content = "用户自己的思维链提示词",
        )
        val untouched = row("third-person", createdAt = 500, updatedAt = 500)
        val plan = planBuiltInPresetReconcile(
            builtIns = emptyList(),
            existing = mapOf(
                "cot-first-person" to firstPerson,
                "cot-user-intent" to userEdited,
                "third-person" to untouched,
            ),
            removedIds = emptySet(),
            now = now,
        )
        assertEquals(listOf("third-person", "cot-first-person"), plan.deletes)
        assertTrue(plan.upserts.isEmpty())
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
