package com.simplechat.app.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract for Rust `web_search_state` (Round 215). */
class WebSearchStateTest {
    private fun state(
        baseUrl: String = "https://api.deepseek.com",
        modelId: String = "deepseek-flash",
        apiStyle: ApiStyle = ApiStyle.ANTHROPIC,
        hasConfiguredSearchApi: Boolean = false,
        manualSwitch: Boolean = false,
        activeProfileId: String = "p1",
        routeProfileId: String = "p1",
        snapshotAllowsWebSearch: Boolean? = null,
    ) = webSearchPlan(
        baseUrl = baseUrl,
        modelId = modelId,
        apiStyle = apiStyle,
        hasConfiguredSearchApi = hasConfiguredSearchApi,
        manualSwitch = manualSwitch,
        activeProfileId = activeProfileId,
        routeProfileId = routeProfileId,
        snapshotAllowsWebSearch = snapshotAllowsWebSearch,
    )

    @Test
    fun `legacy manual switch follows the active profile and route support`() {
        val off = state()
        assertTrue(off.supports)
        assertFalse(off.automatic)
        assertFalse(off.liveSwitch)
        assertFalse(off.effective)
        assertTrue(off.canToggle)

        assertTrue(state(manualSwitch = true).effective)
        assertFalse(state(manualSwitch = true, routeProfileId = "p2").liveSwitch)
        assertFalse(state(manualSwitch = true, routeProfileId = "p2").effective)
    }

    @Test
    fun `automatic search is effective and cannot be toggled`() {
        val automatic = state(
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-5-search-api",
            apiStyle = ApiStyle.OPENAI,
        )
        assertTrue(automatic.automatic)
        assertTrue(automatic.supports)
        assertTrue(automatic.effective)
        assertFalse(automatic.canToggle)

        val responses = state(
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-5.4",
            apiStyle = ApiStyle.OPENAI_RESPONSES,
            routeProfileId = "p2",
        )
        assertFalse(responses.automatic)
        assertTrue(responses.supports)
        assertFalse(responses.effective)
        assertTrue(responses.canToggle)
    }

    @Test
    fun `frozen snapshot overrides manual switch and blocks toggle`() {
        val denied = state(
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-5-search-api",
            apiStyle = ApiStyle.OPENAI,
            manualSwitch = true,
            snapshotAllowsWebSearch = false,
        )
        assertFalse(denied.automatic)
        assertTrue(denied.supports)
        assertFalse(denied.liveSwitch)
        assertFalse(denied.effective)
        assertFalse(denied.canToggle)

        val allowed = state(
            manualSwitch = false,
            routeProfileId = "other",
            snapshotAllowsWebSearch = true,
        )
        assertTrue(allowed.liveSwitch)
        assertTrue(allowed.effective)
        assertFalse(allowed.canToggle)
    }

    @Test
    fun `independent search and unavailable routes`() {
        val independent = state(
            baseUrl = "https://gw.example/v1",
            hasConfiguredSearchApi = true,
            manualSwitch = true,
        )
        assertTrue(independent.supports)
        assertFalse(independent.automatic)
        assertTrue(independent.effective)
        assertTrue(independent.canToggle)

        val unavailable = state(
            baseUrl = "https://gw.example/v1",
            manualSwitch = true,
        )
        assertFalse(unavailable.supports)
        assertFalse(unavailable.effective)
        assertFalse(unavailable.canToggle)
    }
}
