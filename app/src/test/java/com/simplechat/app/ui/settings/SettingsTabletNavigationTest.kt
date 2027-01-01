package com.simplechat.app.ui.settings

import com.simplechat.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract for the tablet/wide settings open/default page, back/close
 * plan, sidebar selection and sidebar entry coverage
 * (`SettingsTabletNavigation.kt`).
 *
 * The user's rules locked here:
 * - two-column floating (>=840dp) opens on USAGE by default;
 * - single-column floating (600–839dp) opens on the first-level index (ROOT);
 * - phone COMPACT keeps ROOT and the existing "remember last page" behaviour;
 * - deep links (image API / API profiles) win on every open;
 * - every ordinary floating open resets to its default; Activity recreation keeps
 *   the current page; one open session remembers in-session navigation;
 * - subpages return to their parent, root-level pages close (two-column) or go
 *   back to the index (single-column), the index closes;
 * - the sidebar covers all root-page entries plus the inline language row.
 */
class SettingsTabletNavigationTest {
    private val rootLevel = setOf(
        SettingsPage.USAGE,
        SettingsPage.DATA,
        SettingsPage.API_PROFILES,
        SettingsPage.CHAT,
        SettingsPage.VOICE,
        SettingsPage.PRESETS,
        SettingsPage.APPEARANCE,
        SettingsPage.ABOUT,
    )

    /** Subpage -> parent map (now identical to SettingsPage.parent; MEMORY is a CHAT child in every mode). */
    private val subpageParent = mapOf(
        SettingsPage.TRASH to SettingsPage.DATA,
        SettingsPage.SYNC to SettingsPage.DATA,
        SettingsPage.API_PROFILE to SettingsPage.API_PROFILES,
        SettingsPage.SEARCH_API to SettingsPage.API_PROFILES,
        SettingsPage.FILES_API to SettingsPage.API_PROFILES,
        SettingsPage.IMAGE_API to SettingsPage.API_PROFILES,
        SettingsPage.MEMORY to SettingsPage.CHAT,
        SettingsPage.AUTO_COMPACT to SettingsPage.CHAT,
        SettingsPage.COT_STYLE to SettingsPage.CHAT,
        SettingsPage.THINKING to SettingsPage.CHAT,
        SettingsPage.SEARCH_SETTINGS to SettingsPage.CHAT,
        SettingsPage.LOADING_WORDS to SettingsPage.CHAT,
        SettingsPage.VOICE_API to SettingsPage.VOICE,
        SettingsPage.LICENSES to SettingsPage.ABOUT,
        SettingsPage.DIAGNOSTICS to SettingsPage.ABOUT,
    )

    private val allModes = listOf(
        SettingsLayoutMode.COMPACT,
        SettingsLayoutMode.FLOATING_SINGLE,
        SettingsLayoutMode.FLOATING_TWO,
    )

    private fun openTarget(
        mode: SettingsLayoutMode,
        active: Boolean = true,
        lastActive: Boolean = false,
        deepLinkKey: String = SettingsDeepLinkRoot,
        rememberedDeepLinkKey: String = SettingsDeepLinkRoot,
    ): SettingsPage? = settingsOpenTargetOnFrame(
        active = active,
        lastActive = lastActive,
        mode = mode,
        deepLinkKey = deepLinkKey,
        rememberedDeepLinkKey = rememberedDeepLinkKey,
    )

    private fun backPlan(
        page: SettingsPage,
        mode: SettingsLayoutMode,
        image: Boolean = false,
        profiles: Boolean = false,
    ): SettingsBackPlan = settingsBackPlan(page, mode, startAtImageApi = image, startAtApiProfiles = profiles)

    // ── Default page per tier ────────────────────────────────────────────────

    @Test
    fun ordinaryOpenDefaultsPerTier() {
        // Phone: unchanged full-screen root.
        assertEquals(SettingsPage.ROOT, settingsOpenPage(SettingsLayoutMode.COMPACT, false, false))
        // Single-column floating: first-level settings index (user: "空间不够只显示第一级界面").
        assertEquals(SettingsPage.ROOT, settingsOpenPage(SettingsLayoutMode.FLOATING_SINGLE, false, false))
        // Two-column floating: usage/account balance page.
        assertEquals(SettingsPage.USAGE, settingsOpenPage(SettingsLayoutMode.FLOATING_TWO, false, false))
    }

    @Test
    fun deepLinksOverrideTheDefaultInEveryTier() {
        for (mode in allModes) {
            assertEquals(SettingsPage.IMAGE_API, settingsOpenPage(mode, true, false))
            assertEquals(SettingsPage.API_PROFILES, settingsOpenPage(mode, false, true))
            // Same precedence as the existing startAtImageApi-then-startAtApiProfiles check.
            assertEquals(SettingsPage.IMAGE_API, settingsOpenPage(mode, true, true))
        }
    }

    // ── Open / reset semantics ───────────────────────────────────────────────

    @Test
    fun everyOrdinaryFloatingOpenResetsToThatTiersDefault() {
        // Whatever was open last time, a fresh ordinary open in two-column lands on USAGE
        // (the pure transition only sees "just opened, ordinary entry", not the previous page).
        assertEquals(SettingsPage.USAGE, openTarget(SettingsLayoutMode.FLOATING_TWO))
        assertEquals(SettingsPage.USAGE, openTarget(SettingsLayoutMode.FLOATING_TWO, deepLinkKey = SettingsDeepLinkRoot))
        // Fresh ordinary open in single-column lands on the index.
        assertEquals(SettingsPage.ROOT, openTarget(SettingsLayoutMode.FLOATING_SINGLE))
    }

    @Test
    fun compactKeepsTheExistingRememberLastPageBehaviour() {
        // Phone: opening again without a deep-link change must not reset the page.
        assertNull(openTarget(SettingsLayoutMode.COMPACT))
        // ...but a deep-link flag change still navigates, as before.
        assertEquals(
            SettingsPage.IMAGE_API,
            openTarget(SettingsLayoutMode.COMPACT, deepLinkKey = SettingsDeepLinkImageApi),
        )
        assertEquals(
            SettingsPage.API_PROFILES,
            openTarget(
                SettingsLayoutMode.COMPACT,
                deepLinkKey = SettingsDeepLinkApiProfiles,
                rememberedDeepLinkKey = SettingsDeepLinkRoot,
            ),
        )
    }

    @Test
    fun deepLinkedOpenAndReopenLandOnTheDeepLinkPage() {
        for (mode in allModes) {
            assertEquals(
                SettingsPage.IMAGE_API,
                openTarget(mode, deepLinkKey = SettingsDeepLinkImageApi),
            )
            assertEquals(
                SettingsPage.API_PROFILES,
                openTarget(
                    mode,
                    deepLinkKey = SettingsDeepLinkApiProfiles,
                    rememberedDeepLinkKey = SettingsDeepLinkRoot,
                ),
            )
        }
        // Floating: opening from a deep link after a previous ordinary visit still wins.
        assertEquals(
            SettingsPage.IMAGE_API,
            openTarget(
                SettingsLayoutMode.FLOATING_TWO,
                deepLinkKey = SettingsDeepLinkImageApi,
                rememberedDeepLinkKey = SettingsDeepLinkRoot,
            ),
        )
        // Floating: an ordinary reopen after a deep-link visit resets to the tier default.
        assertEquals(
            SettingsPage.USAGE,
            openTarget(
                SettingsLayoutMode.FLOATING_TWO,
                deepLinkKey = SettingsDeepLinkRoot,
                rememberedDeepLinkKey = SettingsDeepLinkImageApi,
            ),
        )
        assertEquals(
            SettingsPage.ROOT,
            openTarget(
                SettingsLayoutMode.FLOATING_SINGLE,
                deepLinkKey = SettingsDeepLinkRoot,
                rememberedDeepLinkKey = SettingsDeepLinkImageApi,
            ),
        )
    }

    @Test
    fun activityRecreationKeepsTheCurrentPage() {
        // lastActive is rememberSaveable: after recreation it is already true, so the
        // first composition of the restored screen must not navigate anywhere.
        for (mode in allModes) {
            assertNull(openTarget(mode, active = true, lastActive = true))
            assertNull(
                openTarget(
                    mode,
                    active = true,
                    lastActive = true,
                    deepLinkKey = SettingsDeepLinkApiProfiles,
                    rememberedDeepLinkKey = SettingsDeepLinkApiProfiles,
                ),
            )
        }
    }

    @Test
    fun inSessionNavigationIsRememberedUntilTheNextOpen() {
        // While open (lastActive already true), no open-frame reset fires: switching to
        // Appearance and recomposing keeps it.
        for (mode in allModes) {
            assertNull(openTarget(mode, active = true, lastActive = true))
        }
        // Closing the overlay (active=false) only syncs the cursor; the next open resets.
        for (mode in allModes) {
            assertNull(openTarget(mode, active = false, lastActive = true))
        }
        assertEquals(SettingsPage.USAGE, openTarget(SettingsLayoutMode.FLOATING_TWO, active = true, lastActive = false))
        assertEquals(SettingsPage.ROOT, openTarget(SettingsLayoutMode.FLOATING_SINGLE, active = true, lastActive = false))
        assertNull(openTarget(SettingsLayoutMode.COMPACT, active = true, lastActive = false))
    }

    @Test
    fun deepLinkKeyChangeWhileActiveNavigates() {
        assertEquals(
            SettingsPage.IMAGE_API,
            openTarget(
                SettingsLayoutMode.FLOATING_TWO,
                active = true,
                lastActive = true,
                deepLinkKey = SettingsDeepLinkImageApi,
                rememberedDeepLinkKey = SettingsDeepLinkRoot,
            ),
        )
        assertEquals(
            SettingsPage.ROOT,
            openTarget(
                SettingsLayoutMode.FLOATING_SINGLE,
                active = true,
                lastActive = true,
                deepLinkKey = SettingsDeepLinkRoot,
                rememberedDeepLinkKey = SettingsDeepLinkApiProfiles,
            ),
        )
    }

    @Test
    fun deepLinkKeyChangeWhileHiddenResetsCompactButNotFloating() {
        // Compact keeps the historical behaviour: when a deep-linked settings visit ends
        // (entry goes back to root) the hidden page is reset too, so the next ordinary
        // open starts from ROOT rather than the old deep-link editor.
        assertEquals(
            SettingsPage.ROOT,
            openTarget(
                SettingsLayoutMode.COMPACT,
                active = false,
                lastActive = true,
                deepLinkKey = SettingsDeepLinkRoot,
                rememberedDeepLinkKey = SettingsDeepLinkImageApi,
            ),
        )
        assertEquals(
            SettingsPage.IMAGE_API,
            openTarget(
                SettingsLayoutMode.COMPACT,
                active = false,
                lastActive = true,
                deepLinkKey = SettingsDeepLinkImageApi,
                rememberedDeepLinkKey = SettingsDeepLinkRoot,
            ),
        )
        // Floating waits for the next open instead of swapping the page under the
        // closing fade-out; the ordinary open frame then resets to the tier default.
        for (mode in listOf(SettingsLayoutMode.FLOATING_SINGLE, SettingsLayoutMode.FLOATING_TWO)) {
            assertNull(
                openTarget(
                    mode,
                    active = false,
                    lastActive = true,
                    deepLinkKey = SettingsDeepLinkRoot,
                    rememberedDeepLinkKey = SettingsDeepLinkImageApi,
                ),
            )
            assertNull(
                openTarget(
                    mode,
                    active = false,
                    lastActive = true,
                    deepLinkKey = SettingsDeepLinkImageApi,
                    rememberedDeepLinkKey = SettingsDeepLinkRoot,
                ),
            )
        }
        // Next ordinary open after a deep-link visit: two-column -> USAGE, single -> ROOT.
        assertEquals(
            SettingsPage.USAGE,
            openTarget(
                SettingsLayoutMode.FLOATING_TWO,
                active = true,
                lastActive = false,
                deepLinkKey = SettingsDeepLinkRoot,
                rememberedDeepLinkKey = SettingsDeepLinkRoot,
            ),
        )
        assertEquals(
            SettingsPage.ROOT,
            openTarget(
                SettingsLayoutMode.FLOATING_SINGLE,
                active = true,
                lastActive = false,
                deepLinkKey = SettingsDeepLinkRoot,
                rememberedDeepLinkKey = SettingsDeepLinkRoot,
            ),
        )
    }

    @Test
    fun warmUpBeforeFirstOpenDoesNotNavigate() {
        // Settings is composed while hidden to warm the first open. Both the very
        // first frame and frames before opening must leave the (default) page alone.
        for (mode in allModes) {
            assertNull(openTarget(mode, active = false, lastActive = false))
        }
    }

    // ── Back / close semantics ───────────────────────────────────────────────

    @Test
    fun compactBackKeepsTheExistingParentTable() {
        for (page in SettingsPage.entries) {
            val plan = backPlan(page, SettingsLayoutMode.COMPACT)
            if (page == SettingsPage.ROOT) {
                assertTrue("compact ROOT closes", plan.closeOverlay)
            } else {
                assertFalse("compact $page returns to its enum parent", plan.closeOverlay)
                assertEquals("compact $page", page.parent ?: SettingsPage.ROOT, plan.target)
            }
        }
        // MEMORY follows its visible home in every mode, including phone: back goes to CHAT, not ROOT.
        assertEquals(SettingsPage.CHAT, SettingsPage.MEMORY.parent)
        assertEquals(SettingsPage.CHAT, backPlan(SettingsPage.MEMORY, SettingsLayoutMode.COMPACT).target)
    }

    @Test
    fun singleColumnBackReturnsRootLevelPagesToTheIndex() {
        for (page in rootLevel) {
            val plan = backPlan(page, SettingsLayoutMode.FLOATING_SINGLE)
            assertFalse("$page should return to the index", plan.closeOverlay)
            assertEquals(SettingsPage.ROOT, plan.target)
        }
    }

    @Test
    fun singleColumnBackReturnsSubpagesToTheirParent() {
        for ((page, parent) in subpageParent) {
            val plan = backPlan(page, SettingsLayoutMode.FLOATING_SINGLE)
            assertFalse("$page should return to $parent", plan.closeOverlay)
            assertEquals(parent, plan.target)
        }
        // The index itself closes the overlay.
        assertTrue(backPlan(SettingsPage.ROOT, SettingsLayoutMode.FLOATING_SINGLE).closeOverlay)
    }

    @Test
    fun twoColumnBackReturnsSubpagesToTheParentAndClosesRootLevel() {
        for (page in rootLevel + SettingsPage.ROOT) {
            assertTrue("$page closes in two-column", backPlan(page, SettingsLayoutMode.FLOATING_TWO).closeOverlay)
        }
        for ((page, parent) in subpageParent) {
            val plan = backPlan(page, SettingsLayoutMode.FLOATING_TWO)
            assertFalse("$page should return to $parent", plan.closeOverlay)
            assertEquals(parent, plan.target)
        }
    }

    @Test
    fun memoryIsAChildOfChatInEveryMode() {
        for (mode in allModes) {
            val plan = backPlan(SettingsPage.MEMORY, mode)
            assertFalse("$mode: MEMORY returns to CHAT", plan.closeOverlay)
            assertEquals("$mode: MEMORY -> CHAT", SettingsPage.CHAT, plan.target)
            assertFalse("$mode: MEMORY is not a root-level entry", settingsIsRootLevel(SettingsPage.MEMORY))
            assertEquals("$mode: sidebar highlights CHAT", SettingsPage.CHAT, settingsRootAncestor(SettingsPage.MEMORY))
        }
        // The enum parent now matches the visible home, so compact no longer jumps to ROOT.
        assertEquals(SettingsPage.CHAT, SettingsPage.MEMORY.parent)
        assertEquals(2, SettingsPage.MEMORY.depth)
        assertEquals(SettingsPage.CHAT, settingsVisualParent(SettingsPage.MEMORY))
    }

    @Test
    fun compactChatToMemoryReturnsToChatAndAnimatesForward() {
        // Phone path: CHAT -> MEMORY -> back. MEMORY lives under CHAT, so back must land on
        // CHAT (not ROOT), and entering MEMORY must be a forward (right-to-left) transition.
        var state = SettingsNavStateDto(page = SettingsPage.CHAT.wire)
        state = state.apply(SettingsNavEvent.Open(SettingsPage.MEMORY))
        assertEquals(SettingsPage.MEMORY, SettingsPage.fromWire(state.page))
        assertTrue("CHAT -> MEMORY is forward", settingsForward(SettingsPage.CHAT, SettingsPage.MEMORY))
        val plan = backPlan(SettingsPage.MEMORY, SettingsLayoutMode.COMPACT)
        assertFalse("compact MEMORY stays inside settings", plan.closeOverlay)
        assertEquals(SettingsPage.CHAT, plan.target)
        val back = state.apply(SettingsNavEvent.Back)
        assertEquals(SettingsPage.CHAT, SettingsPage.fromWire(back.page))
        assertFalse("MEMORY -> CHAT is backward", settingsForward(SettingsPage.MEMORY, SettingsPage.CHAT))
        // The old ROOT jump must not come back.
        assertFalse(settingsForward(SettingsPage.MEMORY, SettingsPage.ROOT))
    }

    @Test
    fun transitionDirectionFollowsDepth() {
        assertTrue(settingsForward(SettingsPage.ROOT, SettingsPage.CHAT))
        assertFalse(settingsForward(SettingsPage.CHAT, SettingsPage.ROOT))
        assertTrue(settingsForward(SettingsPage.CHAT, SettingsPage.MEMORY))
        assertFalse(settingsForward(SettingsPage.MEMORY, SettingsPage.CHAT))
        assertTrue(settingsForward(SettingsPage.API_PROFILES, SettingsPage.API_PROFILE))
        assertFalse(settingsForward(SettingsPage.API_PROFILE, SettingsPage.API_PROFILES))
        assertFalse(settingsForward(SettingsPage.CHAT, SettingsPage.VOICE))
        assertFalse(settingsForward(SettingsPage.MEMORY, SettingsPage.MEMORY))
    }

    @Test
    fun deepLinkedPagesCloseOnBackInEveryTier() {
        for (mode in allModes) {
            assertTrue(backPlan(SettingsPage.IMAGE_API, mode, image = true).closeOverlay)
            assertTrue(backPlan(SettingsPage.API_PROFILES, mode, profiles = true).closeOverlay)
        }
        // Non-deep-linked editors still return to their parent.
        for (mode in listOf(SettingsLayoutMode.FLOATING_SINGLE, SettingsLayoutMode.FLOATING_TWO)) {
            assertEquals(SettingsPage.API_PROFILES, backPlan(SettingsPage.IMAGE_API, mode).target)
            assertEquals(SettingsPage.API_PROFILES, backPlan(SettingsPage.API_PROFILE, mode).target)
        }
        // Deep-link flags belong to the page they opened, not to unrelated pages.
        assertEquals(SettingsPage.ROOT, backPlan(SettingsPage.USAGE, SettingsLayoutMode.FLOATING_SINGLE, image = true).target)
        assertFalse(backPlan(SettingsPage.TRASH, SettingsLayoutMode.FLOATING_TWO, profiles = true).closeOverlay)
        assertEquals(SettingsPage.DATA, backPlan(SettingsPage.TRASH, SettingsLayoutMode.FLOATING_TWO, profiles = true).target)
    }

    @Test
    fun backPlanIsExhaustiveAndNeverReturnsANullTargetWhenOpen() {
        for (mode in allModes) {
            for (page in SettingsPage.entries) {
                for (image in listOf(false, true)) {
                    for (profiles in listOf(false, true)) {
                        val plan = backPlan(page, mode, image = image, profiles = profiles)
                        assertTrue("close/target mismatch: $plan", plan.closeOverlay == (plan.target == null))
                        if (!plan.closeOverlay) assertNotNull(plan.target)
                    }
                }
            }
        }
    }

    // ── Sidebar selection and entry coverage ─────────────────────────────────

    @Test
    fun rootAncestorMapsEveryPageToItsSidebarEntry() {
        assertNull(settingsRootAncestor(SettingsPage.ROOT))
        for ((page, parent) in subpageParent) {
            val ancestor = settingsRootAncestor(page)
            assertNotNull("$page has a sidebar entry", ancestor)
            assertTrue("$page -> $ancestor is a root-level entry", ancestor in rootLevel)
            assertEquals("$page belongs under $parent", settingsRootAncestor(parent), ancestor)
        }
        for (page in rootLevel) {
            assertEquals(page, settingsRootAncestor(page))
        }
        // Covers the full enum, so a newly added page cannot silently lose its highlight.
        val expected = SettingsPage.entries.filter { it != SettingsPage.ROOT }.toSet()
        val covered = rootLevel + subpageParent.keys
        assertEquals(expected, covered)
    }

    @Test
    fun sidebarSelectedRootForNestedPages() {
        assertEquals(SettingsPage.DATA, settingsRootAncestor(SettingsPage.TRASH))
        assertEquals(SettingsPage.DATA, settingsRootAncestor(SettingsPage.SYNC))
        assertEquals(SettingsPage.API_PROFILES, settingsRootAncestor(SettingsPage.API_PROFILE))
        assertEquals(SettingsPage.API_PROFILES, settingsRootAncestor(SettingsPage.IMAGE_API))
        assertEquals(SettingsPage.CHAT, settingsRootAncestor(SettingsPage.AUTO_COMPACT))
        assertEquals(SettingsPage.CHAT, settingsRootAncestor(SettingsPage.MEMORY))
        assertEquals(SettingsPage.VOICE, settingsRootAncestor(SettingsPage.VOICE_API))
        assertEquals(SettingsPage.ABOUT, settingsRootAncestor(SettingsPage.DIAGNOSTICS))
    }

    @Test
    fun sidebarGroupsCoverEveryRootEntryInRootPageOrder() {
        // Matches RootPage's "Connection & data -> Conversation -> Appearance & display -> About"
        // order, including the user's data -> API -> balance/usage order.
        assertEquals(
            listOf(
                SettingsPage.DATA,
                SettingsPage.API_PROFILES,
                SettingsPage.USAGE,
                SettingsPage.CHAT,
                SettingsPage.VOICE,
                SettingsPage.PRESETS,
                SettingsPage.APPEARANCE,
                SettingsPage.ABOUT,
            ),
            settingsSidebarRootPages,
        )
        assertEquals(rootLevel, settingsSidebarRootPages.toSet())
        assertEquals(settingsSidebarRootPages.size, settingsSidebarRootPages.toSet().size)
        assertTrue(settingsSidebarRootPages.all { settingsIsRootLevel(it) })
        // 8 page entries + the inline language row = 9 root-page entries.
        assertEquals(9, settingsSidebarEntryCount)
        assertEquals(1, SettingsSidebarLanguageEntries)
    }

    @Test
    fun sidebarGroupLabelsReuseTheRootPageSectionLabels() {
        // 前三组复用根页分组标签；单入口的“关于”组不加标签（只画分隔线），
        // 避免侧栏同时出现“关于”标签 + “关于”行。
        assertEquals(
            listOf(
                R.string.settings_group_connection_data,
                R.string.settings_group_dialogue,
                R.string.settings_group_appearance_display,
                null,
            ),
            settingsSidebarGroups.map { it.labelRes },
        )
    }

    // ── Panel header action / labels ─────────────────────────────────────────

    @Test
    fun panelNavSingleColumnShowsBackOnEveryPageExceptTheIndex() {
        assertEquals(SettingsPanelNav.NONE, settingsPanelNav(SettingsPage.ROOT, SettingsLayoutMode.FLOATING_SINGLE, false, false))
        for (page in SettingsPage.entries.filter { it != SettingsPage.ROOT }) {
            assertEquals(
                "single-column $page",
                SettingsPanelNav.BACK,
                settingsPanelNav(page, SettingsLayoutMode.FLOATING_SINGLE, false, false),
            )
        }
        // Deep-linked pages also show the back chevron (which closes the overlay).
        assertEquals(
            SettingsPanelNav.BACK,
            settingsPanelNav(SettingsPage.IMAGE_API, SettingsLayoutMode.FLOATING_SINGLE, true, false),
        )
    }

    @Test
    fun panelNavTwoColumnOnlyShowsBackOnSubpagesAndDeepLinks() {
        assertEquals(SettingsPanelNav.NONE, settingsPanelNav(SettingsPage.ROOT, SettingsLayoutMode.FLOATING_TWO, false, false))
        for (page in rootLevel) {
            assertEquals(
                "two-column $page has the sidebar as navigation",
                SettingsPanelNav.NONE,
                settingsPanelNav(page, SettingsLayoutMode.FLOATING_TWO, false, false),
            )
        }
        for (page in subpageParent.keys) {
            assertEquals(
                "two-column subpage $page",
                SettingsPanelNav.BACK,
                settingsPanelNav(page, SettingsLayoutMode.FLOATING_TWO, false, false),
            )
        }
        // Deep links keep an explicit "return to chat" chevron; other pages are unaffected.
        assertEquals(
            SettingsPanelNav.BACK,
            settingsPanelNav(SettingsPage.IMAGE_API, SettingsLayoutMode.FLOATING_TWO, true, false),
        )
        assertEquals(
            SettingsPanelNav.BACK,
            settingsPanelNav(SettingsPage.API_PROFILES, SettingsLayoutMode.FLOATING_TWO, false, true),
        )
        assertEquals(
            SettingsPanelNav.NONE,
            settingsPanelNav(SettingsPage.USAGE, SettingsLayoutMode.FLOATING_TWO, true, true),
        )
        assertEquals(
            SettingsPanelNav.BACK,
            settingsPanelNav(SettingsPage.TRASH, SettingsLayoutMode.FLOATING_TWO, false, true),
        )
    }

    @Test
    fun usageLabelFollowsEndpointSemantics() {
        // Official endpoint -> Account balance; non-official -> Usage stats.
        assertEquals(R.string.settings_balance, settingsUsageLabelRes(officialDeepSeekEndpoint = true))
        assertEquals(R.string.settings_usage_only, settingsUsageLabelRes(officialDeepSeekEndpoint = false))
    }
}
