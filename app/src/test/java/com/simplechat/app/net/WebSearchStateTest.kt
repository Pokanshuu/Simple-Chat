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
    ) = webSearchPlan(
        baseUrl = baseUrl,
        modelId = modelId,
        apiStyle = apiStyle,
        hasConfiguredSearchApi = hasConfiguredSearchApi,
        manualSwitch = manualSwitch,
        activeProfileId = activeProfileId,
        routeProfileId = routeProfileId,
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
    fun `live switch ignores frozen sessions and follows the current route`() {
        // Legacy helper no longer takes a snapshot value at all; live state is computed
        // only from the current route / model / protocol / profile / switch.
        val flashOn = state(manualSwitch = true)
        assertTrue(flashOn.liveSwitch)
        assertTrue(flashOn.effective)
        assertTrue(flashOn.canToggle)

        // Off on the request profile stays off and remains toggleable.
        assertFalse(state(manualSwitch = false).effective)
        assertTrue(state(manualSwitch = false).canToggle)

        // A switch belonging to another profile is not applied to this request.
        val otherProfile = state(manualSwitch = true, routeProfileId = "other")
        assertFalse(otherProfile.liveSwitch)
        assertFalse(otherProfile.effective)
        assertTrue(otherProfile.canToggle)

        // Changing the model recomputes the route live: automatic model locks the switch on.
        val automatic = state(
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-5-search-api",
            apiStyle = ApiStyle.OPENAI,
            manualSwitch = false,
        )
        assertTrue(automatic.automatic)
        assertTrue(automatic.effective)
        assertFalse(automatic.canToggle)

        // Same URL / protocol but a non-search model: no automatic route, now toggleable.
        val nonSearch = state(
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-5.4",
            apiStyle = ApiStyle.OPENAI_RESPONSES,
            manualSwitch = false,
        )
        assertFalse(nonSearch.automatic)
        assertTrue(nonSearch.supports)
        assertTrue(nonSearch.canToggle)

        // Official non-Flash DeepSeek model has no route: switch cannot be toggled on.
        val pro = state(modelId = "deepseek-v4-pro", manualSwitch = true)
        assertFalse(pro.supports)
        assertFalse(pro.effective)
        assertFalse(pro.canToggle)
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
