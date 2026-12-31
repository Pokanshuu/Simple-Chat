package com.simplechat.app.ui.chat

import com.simplechat.app.data.AgentSessionRead
import com.simplechat.app.data.AgentSessionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G12 重建工具契约的状态机 / FFI 契约测试（JVM，复用宿主 native 库）。
 *
 * 只走现有 Rust 入口：`agentSessionPlan`（[AgentSessionSnapshot.freeze]）、
 * `agentSessionEncode` / `agentSessionParse` 与 `chat_agent_session_state`
 * （[ChatAgentSessionStateController]），不引入第二套冻结规则。覆盖：
 * - 新控制器 / 空列 → legacy（无契约、不损坏、不出现修复入口、记忆按全局∧会话）；
 * - 合法快照冻结为否 → DENIED，不是损坏，不给重建入口；
 * - 损坏快照 → fail-closed（工具全关）+ invalid + 原因 → 记忆行“关 + 契约异常 + 重建入口”；
 * - 重建（当前设置）→ 编码可由同一 Rust 解析回合法 → `set` 清掉 invalid/reason →
 *   记忆按新契约与当前全局/会话开关恢复准入，重建入口消失；
 * - 重建结果完全由当前设置经 `agent_session_plan` 决定（记忆/图片冻结，联网位仅记录）。
 */
class ToolContractRebuildTest {
    private val corrupt =
        """{"schemaVersion":99,"providerId":"DEEPSEEK","modelId":"old-model","apiStyleId":"OPENAI","enabledToolIds":["cross_chat_memory"],"createdAt":1}"""

    /** 与 `ChatViewModel.buildAgentSessionSnapshotImpl` 完全同一个冻结入口。 */
    private fun rebuild(
        crossChatMemory: Boolean = true,
        imageGenEnabled: Boolean = false,
        webSearch: Boolean = false,
        modelId: String = "deepseek-flash",
        baseUrl: String = "https://api.deepseek.com",
    ) = AgentSessionSnapshot.freeze(
        providerId = "DEEPSEEK",
        baseUrl = baseUrl,
        modelId = modelId,
        apiStyle = "ANTHROPIC",
        webSearch = webSearch,
        hasConfiguredSearchApi = false,
        crossChatMemory = crossChatMemory,
        imageGenEnabled = imageGenEnabled,
        nativeResponsesEnabled = false,
    )

    private fun contract(c: ChatAgentSessionStateController) = memoryContractOf(c.snapshot, c.invalid)

    @Test
    fun freshControllerIsLegacyNotCorrupt() {
        val c = ChatAgentSessionStateController()
        assertFalse(c.invalid)
        assertNull(c.snapshot)
        assertNull(c.state.reason)
        assertEquals(MemoryContract.LEGACY, contract(c))
        assertTrue(
            crossChatMemoryAllowed(
                globalEnabled = true,
                conversationEnabled = true,
                contract = contract(c),
            ),
        )
        assertFalse(toolContractRepairUiState(c.invalid, switching = false, rebuilding = false).visible)
    }

    @Test
    fun legacyLoadKeepsNoContractAndNoRepairEntry() {
        val c = ChatAgentSessionStateController()
        val reason = c.load(
            raw = null,
            providerId = "DEEPSEEK",
            modelId = "deepseek-flash",
            apiStyleId = "ANTHROPIC",
            createdAt = 7L,
        )
        assertNull(reason)
        assertFalse(c.invalid)
        assertNull(c.snapshot)
        assertEquals(MemoryContract.LEGACY, contract(c))
        val ui = conversationMemoryUiState(
            globalEnabled = true,
            conversationEnabled = true,
            contract = contract(c),
        )
        assertTrue(ui.checked)
        assertTrue(ui.toggleEnabled)
        assertNull(ui.reason)
        assertFalse(toolContractRepairUiState(c.invalid, switching = false, rebuilding = false).visible)

        // 空 / 空白列同样是 legacy：不把“没有契约”误判成需要修复的损坏。
        assertNull(c.load(raw = "  ", providerId = "DEEPSEEK", modelId = "deepseek-flash", apiStyleId = "ANTHROPIC"))
        assertNull(c.snapshot)
        assertFalse(c.invalid)
    }

    @Test
    fun validFrozenOffSnapshotIsDeniedButNotCorrupt() {
        val c = ChatAgentSessionStateController()
        val encoded = AgentSessionSnapshot.encode(rebuild(crossChatMemory = false, imageGenEnabled = true))
        val reason = c.load(
            raw = encoded,
            providerId = "DEEPSEEK",
            modelId = "deepseek-flash",
            apiStyleId = "ANTHROPIC",
            createdAt = 7L,
        )
        assertNull(reason)
        assertFalse(c.invalid)
        val snapshot = checkNotNull(c.snapshot)
        assertTrue(snapshot.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION))
        assertFalse(snapshot.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY))
        assertEquals(MemoryContract.DENIED, contract(c))

        // 即便全局与会话开关都开，记忆也被契约冻结为否；开关置灰并说明原因。
        val ui = conversationMemoryUiState(
            globalEnabled = true,
            conversationEnabled = true,
            contract = contract(c),
        )
        assertFalse(ui.checked)
        assertFalse(ui.toggleEnabled)
        assertEquals(MemoryUnavailableReason.CONTRACT_DENIED, ui.reason)
        assertFalse(
            crossChatMemoryAllowed(
                globalEnabled = true,
                conversationEnabled = true,
                contract = contract(c),
            ),
        )
        // 合法冻结 ≠ 损坏：不给重建入口（否则会把“创建时未开”悄悄改成当前设置）。
        assertFalse(toolContractRepairUiState(c.invalid, switching = false, rebuilding = false).visible)
    }

    @Test
    fun temporaryFailClosedWhileLoadingIsDeniedButUiStaysNeutralWhileSwitching() {
        val c = ChatAgentSessionStateController()
        // openConversationImpl 在读到目标会话前先 failClosed（invalid=false、空工具）。
        c.failClosed(providerId = "DEEPSEEK", modelId = "deepseek-flash", apiStyleId = "ANTHROPIC")
        assertFalse(c.invalid)
        assertTrue(checkNotNull(c.snapshot).enabledToolIds.isEmpty())
        assertEquals(MemoryContract.DENIED, contract(c))
        // 读取期间界面上不展示“永久冻结”的结论、也不允许拨动。
        val ui = conversationMemoryUiState(
            globalEnabled = true,
            conversationEnabled = true,
            contract = contract(c),
            switching = true,
        )
        assertFalse(ui.checked)
        assertFalse(ui.toggleEnabled)
        assertNull(ui.reason)
        // 读取期间也不显示“损坏 / 重建”（invalid=false）。
        assertFalse(toolContractRepairUiState(c.invalid, switching = true, rebuilding = false).visible)
    }

    @Test
    fun loadingAnotherConversationClearsThePreviousConversationsInvalidFlag() {
        val c = ChatAgentSessionStateController()
        assertNotNull(
            c.load(
                raw = corrupt,
                providerId = "DEEPSEEK",
                modelId = "deepseek-flash",
                apiStyleId = "ANTHROPIC",
            ),
        )
        assertTrue(c.invalid)
        // 切到一个 legacy 会话：不能把上一个会话的损坏状态 / 修复入口带过来。
        assertNull(c.load(raw = null, providerId = "DEEPSEEK", modelId = "deepseek-flash", apiStyleId = "ANTHROPIC"))
        assertFalse(c.invalid)
        assertNull(c.snapshot)
        assertNull(c.state.reason)
        assertEquals(MemoryContract.LEGACY, contract(c))
        assertFalse(toolContractRepairUiState(c.invalid, switching = false, rebuilding = false).visible)
    }

    @Test
    fun corruptSnapshotFailsClosedAndRebuildAdoptsCurrentSettings() {
        val c = ChatAgentSessionStateController()
        val reason = c.load(
            raw = corrupt,
            providerId = "DEEPSEEK",
            modelId = "deepseek-flash",
            apiStyleId = "ANTHROPIC",
            createdAt = 42L,
        )
        assertNotNull(reason)
        assertTrue(c.invalid)
        val corruptSnapshot = checkNotNull(c.snapshot)
        assertTrue("fail-closed snapshot must carry no tools", corruptSnapshot.enabledToolIds.isEmpty())
        assertFalse(corruptSnapshot.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY))
        assertFalse(corruptSnapshot.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION))
        assertEquals(MemoryContract.INVALID, contract(c))

        // 损坏状态：记忆行显示“关 + 契约异常 + 重建入口”，请求门控也拒绝。
        val before = conversationMemoryUiState(
            globalEnabled = true,
            conversationEnabled = true,
            contract = contract(c),
        )
        assertFalse(before.checked)
        assertFalse(before.toggleEnabled)
        assertEquals(MemoryUnavailableReason.CONTRACT_INVALID, before.reason)
        assertFalse(
            crossChatMemoryAllowed(
                globalEnabled = true,
                conversationEnabled = true,
                contract = contract(c),
                limit = 4,
            ),
        )
        assertEquals(
            ToolContractRepairUiState(visible = true, rebuildEnabled = true),
            toolContractRepairUiState(c.invalid, switching = false, rebuilding = false),
        )

        // 重建：当前设置 = 全局记忆开、生图 API 关、手动联网关、官方 DeepSeek Anthropic 路由。
        val rebuilt = rebuild(crossChatMemory = true, imageGenEnabled = false, webSearch = false)
        val encoded = AgentSessionSnapshot.encode(rebuilt)
        // 写库前验证编码能被同一套 Rust 解析回合法快照（持久化后重开不会再损坏）。
        val persisted = AgentSessionSnapshot.parse(encoded)
        assertTrue("rebuilt snapshot must round-trip as Valid, was $persisted", persisted is AgentSessionRead.Valid)
        val persistedValid = persisted as AgentSessionRead.Valid
        assertEquals(rebuilt, persistedValid.snapshot)
        assertEquals(setOf("cross_chat_memory"), persistedValid.snapshot.enabledToolIds)

        // `set` 是 Rust 状态机的“装入合法快照”：清 invalid / reason。
        c.set(rebuilt)
        assertFalse(c.invalid)
        assertNull(c.state.reason)
        assertEquals(rebuilt, c.snapshot)
        assertEquals(MemoryContract.ALLOWED, contract(c))

        // 重建后：记忆行按当前全局/会话开关恢复真实准入，重建入口消失。
        val after = conversationMemoryUiState(
            globalEnabled = true,
            conversationEnabled = true,
            contract = contract(c),
        )
        assertTrue(after.checked)
        assertTrue(after.toggleEnabled)
        assertNull(after.reason)
        assertFalse(toolContractRepairUiState(c.invalid, switching = false, rebuilding = false).visible)
        assertTrue(
            crossChatMemoryAllowed(
                globalEnabled = true,
                conversationEnabled = true,
                contract = contract(c),
                limit = 4,
            ),
        )

        // 会话开关仍关时：允许但未生效，可在此打开（不是“关着还显示开”）。
        val conversationOff = conversationMemoryUiState(
            globalEnabled = true,
            conversationEnabled = false,
            contract = contract(c),
        )
        assertFalse(conversationOff.checked)
        assertTrue(conversationOff.toggleEnabled)
        assertNull(conversationOff.reason)
    }

    @Test
    fun rebuiltContractFreezesWhateverTheCurrentSettingsSay() {
        // 同一入口、不同“当前设置”：工具集完全由 Rust agent_session_plan 决定。
        val memoryOffImageOn = rebuild(crossChatMemory = false, imageGenEnabled = true, webSearch = true)
        assertEquals(
            setOf(
                AgentSessionSnapshot.TOOL_WEB_SEARCH,
                AgentSessionSnapshot.TOOL_IMAGE_GENERATION,
            ),
            memoryOffImageOn.enabledToolIds,
        )
        assertFalse(memoryOffImageOn.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY))

        val memoryOn = rebuild(crossChatMemory = true, imageGenEnabled = false, webSearch = false)
        assertEquals(setOf(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY), memoryOn.enabledToolIds)

        // 联网位仍记录创建时状态；它的 live 门控不在快照里，由 web_search_state 决定。
        assertFalse(memoryOn.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
        assertTrue(rebuild(webSearch = true).allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
    }
}
