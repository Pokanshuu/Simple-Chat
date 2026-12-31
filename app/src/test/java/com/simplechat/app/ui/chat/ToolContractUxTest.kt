package com.simplechat.app.ui.chat

import com.simplechat.app.data.AgentSessionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具契约 UX 的纯 JVM 状态测试（G8 / G12）。
 *
 * 锁定的核心不变式：
 * 1. 记忆开关的 `checked` 恒等于真实准入（契约允许 ∧ 全局开 ∧ 会话开）；
 * 2. 只有拨动开关真能改变准入时 `toggleEnabled` 才为 true，且每个禁用态都有一行原因；
 * 3. 全局关闭与会话关闭都显示为“关”（前者置灰 + 原因，后者可在此打开）；
 * 4. legacy 与“允许记忆”的有效快照在记忆 UI/准入上完全一致，且不显示损坏/重建；
 * 5. 损坏快照 fail-closed，只给“契约异常”原因与重建入口；
 * 6. 预取结果在发送时按当前门控重新判定，关掉开关后不会被旧预取注入。
 */
class ToolContractUxTest {

    private fun snapshot(vararg tools: String, createdAt: Long = 1_700_000_000_000L) =
        AgentSessionSnapshot(
            providerId = "DEEPSEEK",
            modelId = "deepseek-flash",
            apiStyleId = "ANTHROPIC",
            enabledToolIds = tools.toSet(),
            createdAt = createdAt,
        )

    private val memoryAllowed = snapshot(
        AgentSessionSnapshot.TOOL_WEB_SEARCH,
        AgentSessionSnapshot.TOOL_IMAGE_GENERATION,
        AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY,
    )
    private val memoryFrozenOff = snapshot(
        AgentSessionSnapshot.TOOL_WEB_SEARCH,
        AgentSessionSnapshot.TOOL_IMAGE_GENERATION,
    )
    private val failClosed = AgentSessionSnapshot.failClosed(
        providerId = "DEEPSEEK",
        modelId = "deepseek-flash",
        apiStyleId = "ANTHROPIC",
        createdAt = 42L,
    )

    // ── 契约分类 ─────────────────────────────────────────────────────────────

    @Test
    fun contractClassificationCoversLegacyValidAndCorrupt() {
        assertEquals(MemoryContract.LEGACY, memoryContractOf(null, invalid = false))
        assertEquals(MemoryContract.ALLOWED, memoryContractOf(memoryAllowed, invalid = false))
        assertEquals(MemoryContract.DENIED, memoryContractOf(memoryFrozenOff, invalid = false))

        // 损坏快照：即使 controller 里装的是含记忆的临时快照，invalid 标志也优先。
        assertEquals(MemoryContract.INVALID, memoryContractOf(memoryAllowed, invalid = true))
        assertEquals(MemoryContract.INVALID, memoryContractOf(failClosed, invalid = true))

        // 切换会话期间的临时 fail-closed（invalid=false）不是损坏，也不等于 legacy。
        assertEquals(MemoryContract.DENIED, memoryContractOf(failClosed, invalid = false))

        assertTrue(MemoryContract.LEGACY.allowsMemory())
        assertTrue(MemoryContract.ALLOWED.allowsMemory())
        assertFalse(MemoryContract.DENIED.allowsMemory())
        assertFalse(MemoryContract.INVALID.allowsMemory())
    }

    @Test
    fun legacyMemoryBehaviourIsIdenticalToAnAllowingContract() {
        for (global in listOf(true, false)) {
            for (conversation in listOf(true, false)) {
                for (switching in listOf(true, false)) {
                    val legacy = conversationMemoryUiState(global, conversation, MemoryContract.LEGACY, switching)
                    val allowed = conversationMemoryUiState(global, conversation, MemoryContract.ALLOWED, switching)
                    assertEquals("global=$global conversation=$conversation switching=$switching", allowed, legacy)
                }
            }
        }
        // legacy 的健康状态不提供重建入口（invalid = false）。
        assertEquals(ToolContractRepairUiState(visible = false, rebuildEnabled = false), toolContractRepairUiState(false, false, false))
    }

    // ── G8：显示 / 可操作与真实准入一致 ──────────────────────────────────────

    @Test
    fun globalOffAndConversationOffBothShowOffButOnlyConversationOffIsOperable() {
        // 全局关闭：本面板改不了 → 显示“关”，置灰，给原因。
        val globalOff = conversationMemoryUiState(globalEnabled = false, conversationEnabled = true, contract = MemoryContract.ALLOWED)
        assertTrue(globalOff.visible)
        assertFalse(globalOff.checked)
        assertFalse(globalOff.toggleEnabled)
        assertEquals(MemoryUnavailableReason.GLOBAL_OFF, globalOff.reason)

        // 全局关闭时，无论会话偏好是开是关都显示为关、置灰、同一原因。
        for (contract in listOf(MemoryContract.LEGACY, MemoryContract.ALLOWED)) {
            for (conversation in listOf(true, false)) {
                val ui = conversationMemoryUiState(globalEnabled = false, conversationEnabled = conversation, contract = contract)
                assertTrue(ui.visible)
                assertFalse(ui.checked)
                assertFalse(ui.toggleEnabled)
                assertEquals(MemoryUnavailableReason.GLOBAL_OFF, ui.reason)
            }
        }

        // 会话关闭（全局开、契约允许）：同样显示“关”，但拨动即可打开 → 可操作、无原因。
        val conversationOff = conversationMemoryUiState(globalEnabled = true, conversationEnabled = false, contract = MemoryContract.ALLOWED)
        assertFalse(conversationOff.checked)
        assertTrue(conversationOff.toggleEnabled)
        assertNull(conversationOff.reason)

        // 全部打开：显示开、可操作、无原因。
        val on = conversationMemoryUiState(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.ALLOWED)
        assertTrue(on.checked)
        assertTrue(on.toggleEnabled)
        assertNull(on.reason)
    }

    @Test
    fun frozenOffContractBlocksMemoryInEveryGlobalAndConversationCombination() {
        for (global in listOf(true, false)) {
            for (conversation in listOf(true, false)) {
                val ui = conversationMemoryUiState(global, conversation, MemoryContract.DENIED)
                assertFalse("global=$global conversation=$conversation", ui.checked)
                assertFalse("global=$global conversation=$conversation", ui.toggleEnabled)
                assertEquals(MemoryUnavailableReason.CONTRACT_DENIED, ui.reason)
                assertTrue(ui.visible)
            }
        }
    }

    @Test
    fun corruptContractFailsClosedWithRebuildReasonInEveryCombination() {
        for (global in listOf(true, false)) {
            for (conversation in listOf(true, false)) {
                val ui = conversationMemoryUiState(global, conversation, MemoryContract.INVALID)
                assertFalse(ui.checked)
                assertFalse(ui.toggleEnabled)
                assertEquals(MemoryUnavailableReason.CONTRACT_INVALID, ui.reason)
                assertTrue(ui.visible)
            }
        }
    }

    @Test
    fun switchingDisablesTheRowWithoutShowingAClosedStateConclusion() {
        for (contract in MemoryContract.entries) {
            for (global in listOf(true, false)) {
                for (conversation in listOf(true, false)) {
                    val ui = conversationMemoryUiState(global, conversation, contract, switching = true)
                    assertTrue(ui.visible)
                    assertFalse(ui.checked)
                    assertFalse(ui.toggleEnabled)
                    assertNull(ui.reason)
                }
            }
        }
    }

    @Test
    fun checkedAlwaysEqualsRealAdmissionAndReasonsCoverEveryDisabledCase() {
        for (contract in MemoryContract.entries) {
            for (global in listOf(true, false)) {
                for (conversation in listOf(true, false)) {
                    for (switching in listOf(true, false)) {
                        val ui = conversationMemoryUiState(global, conversation, contract, switching)
                        val realAdmission = crossChatMemoryAllowed(
                            globalEnabled = global,
                            conversationEnabled = conversation,
                            contract = contract,
                        )
                        val label = "contract=$contract global=$global conversation=$conversation switching=$switching"
                        assertEquals(label, !switching && realAdmission, ui.checked)
                        assertTrue(label, ui.toggleEnabled implies (!switching && contract.allowsMemory() && global))
                        if (switching) {
                            assertNull(label, ui.reason)
                        } else if (ui.reason == null) {
                            // 无原因 ⇔ 开关可操作（契约允许且全局开）。
                            assertTrue(label, ui.toggleEnabled)
                        } else {
                            // 有原因 ⇒ 一定不可操作。
                            assertFalse(label, ui.toggleEnabled)
                        }
                    }
                }
            }
        }
    }

    // ── 请求侧与界面共用同一 gate ─────────────────────────────────────────────

    @Test
    fun crossChatMemoryAllowedRequiresEveryGateAndPositiveLimit() {
        assertTrue(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.ALLOWED))
        assertTrue(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.ALLOWED, limit = 4))
        assertTrue(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.LEGACY))
        assertFalse(crossChatMemoryAllowed(globalEnabled = false, conversationEnabled = true, contract = MemoryContract.ALLOWED))
        assertFalse(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = false, contract = MemoryContract.ALLOWED))
        assertFalse(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.DENIED))
        assertFalse(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.INVALID))
        assertFalse(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.ALLOWED, limit = 0))
        assertFalse(crossChatMemoryAllowed(globalEnabled = true, conversationEnabled = true, contract = MemoryContract.ALLOWED, limit = -1))
    }

    @Test
    fun prefetchedMemoryIsReGatedAtSendTime() {
        // 预取命中 ≠ 可以注入：门控不通过时一律跳过（修复“预取后关掉开关仍被注入”）。
        assertEquals(MemoryInjectionPlan.SKIP, memoryInjectionPlan(allowed = false, hasPrefetched = true))
        assertEquals(MemoryInjectionPlan.SKIP, memoryInjectionPlan(allowed = false, hasPrefetched = false))
        assertEquals(MemoryInjectionPlan.USE_PREFETCHED, memoryInjectionPlan(allowed = true, hasPrefetched = true))
        assertEquals(MemoryInjectionPlan.RETRIEVE, memoryInjectionPlan(allowed = true, hasPrefetched = false))

        // 场景复现：全局开、契约允许时会话开关从开→关，预取仍在缓存里，但发送门控已失败。
        val allowedWhenPrefetched = crossChatMemoryAllowed(
            globalEnabled = true,
            conversationEnabled = true,
            contract = MemoryContract.ALLOWED,
            limit = 4,
        )
        assertTrue(allowedWhenPrefetched)
        val allowedAtSend = crossChatMemoryAllowed(
            globalEnabled = true,
            conversationEnabled = false,
            contract = MemoryContract.ALLOWED,
            limit = 4,
        )
        assertFalse(allowedAtSend)
        assertEquals(MemoryInjectionPlan.SKIP, memoryInjectionPlan(allowedAtSend, hasPrefetched = true))
    }

    @Test
    fun globalOffOrFrozenOffContractAlsoRejectsAStalePrefetch() {
        // Triple(globalEnabled, conversationEnabled, contract)
        val cases = listOf(
            Triple(false, true, MemoryContract.ALLOWED),
            Triple(true, true, MemoryContract.DENIED),
            Triple(true, true, MemoryContract.INVALID),
            Triple(true, true, MemoryContract.ALLOWED),
        )
        val verdicts = cases.map { (global, conversation, contract) ->
            memoryInjectionPlan(
                allowed = crossChatMemoryAllowed(
                    globalEnabled = global,
                    conversationEnabled = conversation,
                    contract = contract,
                    limit = 4,
                ),
                hasPrefetched = true,
            )
        }
        // 只有最后一条（全部满足）允许用预取；其余都被门控拦下。
        assertEquals(
            listOf(
                MemoryInjectionPlan.SKIP,
                MemoryInjectionPlan.SKIP,
                MemoryInjectionPlan.SKIP,
                MemoryInjectionPlan.USE_PREFETCHED,
            ),
            verdicts,
        )
    }

    // ── G12：重建入口只在损坏时出现 ───────────────────────────────────────────

    @Test
    fun repairUiShowsOnlyForCorruptContractAndDisablesWhileBusyOrSwitching() {
        assertEquals(ToolContractRepairUiState(visible = true, rebuildEnabled = true), toolContractRepairUiState(invalid = true, switching = false, rebuilding = false))
        assertEquals(ToolContractRepairUiState(visible = true, rebuildEnabled = false), toolContractRepairUiState(invalid = true, switching = false, rebuilding = true))
        assertEquals(ToolContractRepairUiState(visible = false, rebuildEnabled = false), toolContractRepairUiState(invalid = true, switching = true, rebuilding = false))
        assertEquals(ToolContractRepairUiState(visible = false, rebuildEnabled = false), toolContractRepairUiState(invalid = false, switching = false, rebuilding = false))
        assertEquals(ToolContractRepairUiState(visible = false, rebuildEnabled = false), toolContractRepairUiState(invalid = false, switching = false, rebuilding = true))
    }

    @Test
    fun rebuiltContractIsInstalledOnlyAfterPersistenceAndOnlyForTheCurrentConversation() {
        // 写库成功且仍停在目标会话 → 装入内存。
        assertTrue(shouldInstallRebuiltContract(saved = true, targetConversationId = "c1", currentConversationId = "c1"))
        // 写库成功但已切走：旧会话已在库里修好，但不能覆盖新会话的内存状态。
        assertFalse(shouldInstallRebuiltContract(saved = true, targetConversationId = "c1", currentConversationId = "c2"))
        // 写库失败（会话已删 / IO）：保持 fail-closed，内存不能领先于持久化。
        assertFalse(shouldInstallRebuiltContract(saved = false, targetConversationId = "c1", currentConversationId = "c1"))
        assertFalse(shouldInstallRebuiltContract(saved = false, targetConversationId = "c1", currentConversationId = "c2"))
        // 未落库的新对话（防御路径）：无目标 id 时允许安装。
        assertTrue(shouldInstallRebuiltContract(saved = true, targetConversationId = null, currentConversationId = null))
    }

    private infix fun Boolean.implies(other: Boolean): Boolean = !this || other
}
