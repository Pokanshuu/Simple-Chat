package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract, state-machine and lifecycle tests for the Kotlin settings
 * navigation state (formerly Rust `chat_ui::settings_nav::SettingsNavState`).
 *
 * Ported one-for-one from the 32 former Rust `settings_nav` tests (the module
 * was removed from `crates/chat-ui` in P3-4) plus the former JNI-backed
 * controller tests (`SettingsNavControllerTest`). No native library or JUnit
 * assumption is involved.
 *
 * The important cross-language assertions are kept as wire-contract checks:
 * - `pageTableMatchesKotlinSettingsPageOrder` — the Kotlin enum's `wire` ids
 *   and parent/depth tables equal the explicit historical page table in
 *   declaration order;
 * - `openAcceptsEveryLegalPage` — `open` accepts every enum entry and echoes
 *   back the same wire id (state machine and controller);
 * - `backFollowsParentTableFromEveryPage` — for every `SettingsPage`, `back`
 *   lands exactly on `page.parent ?: SettingsPage.ROOT`.
 */
class SettingsNavControllerTest {
    private data class PageRow(
        val page: SettingsPage,
        val wire: String,
        val parent: SettingsPage?,
        val depth: Int,
    )

    private companion object {
        const val DEFAULT_JSON =
            """{"page":"root","editingProfileId":null,"serviceVisit":0}"""

        val RUST_PAGE_IDS = listOf(
            "root", "data", "api_profiles", "api_profile", "search_api", "files_api", "image_api",
            "presets", "memory", "appearance", "chat", "auto_compact", "cot_style", "thinking",
            "search_settings", "loading_words", "voice", "voice_api", "trash", "sync", "usage",
            "about", "licenses", "diagnostics",
        )

        /**
         * The immutable page table: every page, its snake_case wire id, parent
         * and depth, in Kotlin declaration order. The historical Rust source of
         * truth and the Kotlin enum must both agree with this table.
         */
        val TABLE = listOf(
            PageRow(SettingsPage.ROOT, "root", null, 0),
            PageRow(SettingsPage.DATA, "data", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.API_PROFILES, "api_profiles", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.API_PROFILE, "api_profile", SettingsPage.API_PROFILES, 2),
            PageRow(SettingsPage.SEARCH_API, "search_api", SettingsPage.API_PROFILES, 2),
            PageRow(SettingsPage.FILES_API, "files_api", SettingsPage.API_PROFILES, 2),
            PageRow(SettingsPage.IMAGE_API, "image_api", SettingsPage.API_PROFILES, 2),
            PageRow(SettingsPage.PRESETS, "presets", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.MEMORY, "memory", SettingsPage.CHAT, 2),
            PageRow(SettingsPage.APPEARANCE, "appearance", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.CHAT, "chat", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.AUTO_COMPACT, "auto_compact", SettingsPage.CHAT, 2),
            PageRow(SettingsPage.COT_STYLE, "cot_style", SettingsPage.CHAT, 2),
            PageRow(SettingsPage.THINKING, "thinking", SettingsPage.CHAT, 2),
            PageRow(SettingsPage.SEARCH_SETTINGS, "search_settings", SettingsPage.CHAT, 2),
            PageRow(SettingsPage.LOADING_WORDS, "loading_words", SettingsPage.CHAT, 2),
            PageRow(SettingsPage.VOICE, "voice", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.VOICE_API, "voice_api", SettingsPage.VOICE, 2),
            PageRow(SettingsPage.TRASH, "trash", SettingsPage.DATA, 2),
            PageRow(SettingsPage.SYNC, "sync", SettingsPage.DATA, 2),
            PageRow(SettingsPage.USAGE, "usage", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.ABOUT, "about", SettingsPage.ROOT, 1),
            PageRow(SettingsPage.LICENSES, "licenses", SettingsPage.ABOUT, 2),
            PageRow(SettingsPage.DIAGNOSTICS, "diagnostics", SettingsPage.ABOUT, 2),
        )
    }

    private fun state(page: SettingsPage, profile: String?, visit: Int): SettingsNavStateDto =
        SettingsNavStateDto(page = page.wire, editingProfileId = profile, serviceVisit = visit)

    private fun SettingsNavStateDto.applyJson(json: String): SettingsNavStateDto? =
        parseSettingsNavEvent(json)?.let { apply(it) }

    private fun SettingsNavStateDto.toJson(): String =
        SettingsNavJson.encodeToString(SettingsNavStateDto.serializer(), this)

    private fun restore(json: String): SettingsNavStateDto? = decodeSettingsNavState(json)

    private fun applyChecked(base: SettingsNavStateDto, json: String): SettingsNavStateDto {
        val next = requireNotNull(base.applyJson(json)) { "valid event rejected: $json" }
        assertTrue("broken invariants: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    // ── Historical Rust test ports (settings_nav.rs, removed in P3-4) ────────

    @Test
    fun defaultStateIsRootWithoutProfileOrVisits() {
        val default = SettingsNavStateDto()
        assertEquals(SettingsPage.ROOT, SettingsPage.fromWire(default.page))
        assertNull(default.editingProfileId)
        assertEquals(0, default.serviceVisit)
        assertTrue(default.invariantsHold())
        assertEquals(DEFAULT_JSON, default.toJson())

        SettingsNavController().use { nav ->
            assertEquals(SettingsNavStateDto(), nav.state)
            assertEquals(SettingsPage.ROOT, nav.page)
            assertNull(nav.editingProfileId)
            assertEquals(0, nav.serviceVisit)
            assertEquals(DEFAULT_JSON, nav.saveJson())
            assertFalse(nav.closed)
        }
    }

    @Test
    fun stateJsonIsLockedAndCamelCaseAndDecodesUnknownFutureFields() {
        assertEquals(
            """{"page":"api_profile","editingProfileId":"p-1","serviceVisit":3}""",
            state(SettingsPage.API_PROFILE, "p-1", 3).toJson(),
        )
        assertEquals(
            """{"page":"search_api","editingProfileId":null,"serviceVisit":2}""",
            state(SettingsPage.SEARCH_API, null, 2).toJson(),
        )
        // Every page serializes to its documented wire id, keeping the field
        // order page -> editingProfileId -> serviceVisit.
        for (row in TABLE) {
            assertEquals(
                """{"page":"${row.wire}","editingProfileId":null,"serviceVisit":0}""",
                state(row.page, null, 0).toJson(),
            )
        }
        // DTO decoding ignores unknown future fields and fills missing defaults.
        val future =
            """{"futureField":{"nested":true},"page":"cot_style","editingProfileId":"p-1","serviceVisit":1,"later":[1,2]}"""
        val decoded = SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), future)
        assertEquals(state(SettingsPage.COT_STYLE, "p-1", 1), decoded)
        assertEquals(
            """{"page":"cot_style","editingProfileId":"p-1","serviceVisit":1}""",
            decoded.toJson(),
        )
        assertEquals(
            SettingsNavStateDto(),
            SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), "{}"),
        )
        assertEquals(
            SettingsNavStateDto(page = "chat"),
            SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), """{"page":"chat"}"""),
        )
        assertEquals(
            SettingsNavStateDto(serviceVisit = 4),
            SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), """{"serviceVisit":4}"""),
        )
        assertEquals(
            DEFAULT_JSON,
            SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), DEFAULT_JSON).toJson(),
        )
    }

    @Test
    fun pageTableMatchesKotlinSettingsPageOrder() {
        val pages = SettingsPage.entries
        assertEquals(24, pages.size)
        assertEquals(24, TABLE.size)
        assertEquals(RUST_PAGE_IDS, pages.map { it.wire })
        assertEquals("wire ids must be unique", 24, pages.map { it.wire }.toSet().size)

        for ((index, row) in TABLE.withIndex()) {
            assertEquals("declaration order at $index", row.page, pages[index])
            assertEquals("wire() of ${row.page}", row.wire, row.page.wire)
            assertEquals("wire is the lowercase enum name", row.page.name.lowercase(), row.wire)
            assertEquals("fromWire(${row.wire})", row.page, SettingsPage.fromWire(row.wire))
            assertEquals("parent of ${row.page}", row.parent, row.page.parent)
            assertEquals("depth of ${row.page}", row.depth, row.page.depth)
            val parent = row.parent
            if (parent != null) {
                assertTrue("parent must be a valid page", parent in pages)
                assertEquals("depth of ${row.page}", row.depth, parent.depth + 1)
            }
        }
        assertEquals(
            "only root has no parent",
            listOf(SettingsPage.ROOT),
            TABLE.filter { it.parent == null }.map { it.page },
        )
        // Unknown/corrupt ids fall back to root, the same fallback restore uses.
        for (bad in listOf("", " ", "bogus", "ROOT", "API_PROFILES", "api-profile", "api_profiles ")) {
            assertEquals("fromWire($bad)", SettingsPage.ROOT, SettingsPage.fromWire(bad))
        }
        assertTrue(SettingsPage.API_PROFILE in pages)
        assertTrue(SettingsPage.COT_STYLE in pages)
        assertTrue(SettingsPage.THINKING in pages)
    }

    @Test
    fun eventJsonShapesAreLocked() {
        assertEquals(
            SettingsNavEvent.Open(SettingsPage.COT_STYLE),
            parseSettingsNavEvent("""{"type":"open","page":"cot_style"}"""),
        )
        assertEquals(
            SettingsNavEvent.OpenProfile("p-1"),
            parseSettingsNavEvent("""{"type":"openProfile","id":"p-1"}"""),
        )
        assertEquals(
            SettingsNavEvent.OpenService(SettingsPage.SEARCH_API),
            parseSettingsNavEvent("""{"type":"openService","page":"search_api"}"""),
        )
        assertEquals(
            SettingsNavEvent.Back,
            parseSettingsNavEvent("""{"type":"back"}"""),
        )
        // Unknown extra event fields are ignored, like every other wire event.
        assertEquals(
            SettingsNavEvent.Back,
            parseSettingsNavEvent("""{"type":"back","page":"chat","future":true}"""),
        )
        assertEquals(
            SettingsNavEvent.Open(SettingsPage.CHAT),
            parseSettingsNavEvent("""{"type":"open","page":"chat","future":true}"""),
        )
        // The documented events drive the same transitions through the controller.
        SettingsNavController().use { nav ->
            nav.open(SettingsPage.COT_STYLE)
            assertEquals("""{"page":"cot_style","editingProfileId":null,"serviceVisit":0}""", nav.saveJson())
            nav.openProfile("p-1")
            assertEquals("""{"page":"api_profile","editingProfileId":"p-1","serviceVisit":0}""", nav.saveJson())
            nav.back()
            nav.openService(SettingsPage.SEARCH_API)
            assertEquals("""{"page":"search_api","editingProfileId":"p-1","serviceVisit":1}""", nav.saveJson())
            nav.back()
            assertEquals("""{"page":"api_profiles","editingProfileId":"p-1","serviceVisit":1}""", nav.saveJson())
        }
    }

    @Test
    fun eventJsonRejectsUnknownPagesAndWrongShapes() {
        val base = state(SettingsPage.ABOUT, "p-1", 2)
        for (bad in listOf(
            "",
            "not json",
            "[]",
            "{}",
            "null",
            """{"type":"open"}""",
            """{"type":"open","page":null}""",
            """{"type":"open","page":1}""",
            """{"type":"open","page":"bogus"}""",
            """{"type":"open","page":"ROOT"}""",
            """{"type":"open","page":"api-profile"}""",
            """{"type":"open","page":"api_profiles "}""",
            """{"type":"openProfile"}""",
            """{"type":"openProfile","id":null}""",
            """{"type":"openProfile","id":1}""",
            """{"type":"openService"}""",
            """{"type":"openService","page":"bogus"}""",
            """{"type":"open_service","page":"chat"}""",
            """{"type":"closed"}""",
            """{"type":"open","page":"chat"} trailing""",
        )) {
            assertNull("bad event must be rejected: $bad", base.applyJson(bad))
            assertEquals("rejected event must not mutate the receiver", state(SettingsPage.ABOUT, "p-1", 2), base)
        }
    }

    @Test
    fun openSwitchesPageAndLeavesProfileAndVisitUntouched() {
        val base = state(SettingsPage.COT_STYLE, "p-1", 4)
        val next = base.apply(SettingsNavEvent.Open(SettingsPage.THINKING))
        assertEquals(state(SettingsPage.THINKING, "p-1", 4), next)
        val root = next.apply(SettingsNavEvent.Open(SettingsPage.ROOT))
        assertEquals(state(SettingsPage.ROOT, "p-1", 4), root)
        // Opening the page that is already current is a true no-op.
        assertEquals(base, base.apply(SettingsNavEvent.Open(SettingsPage.COT_STYLE)))
        // The receiver was never mutated.
        assertEquals(state(SettingsPage.COT_STYLE, "p-1", 4), base)
    }

    @Test
    fun openAcceptsEveryLegalPage() {
        // A remembered profile id makes even api_profile reachable by `open`.
        val base = state(SettingsPage.ROOT, "p0", 0)
        for (row in TABLE) {
            val next = requireNotNull(base.applyJson("""{"type":"open","page":"${row.wire}"}""")) {
                "open ${row.wire} must be accepted"
            }
            assertEquals(row.page, SettingsPage.fromWire(next.page))
            assertEquals("open ${row.wire}", "p0", next.editingProfileId)
            assertEquals("open ${row.wire}", 0, next.serviceVisit)
            assertTrue(next.invariantsHold())
            assertEquals(
                """{"page":"${row.wire}","editingProfileId":"p0","serviceVisit":0}""",
                next.toJson(),
            )
        }

        // Same walk through the controller's typed API.
        SettingsNavController().use { nav ->
            assertNotNull(nav.openProfile("p0"))
            for (row in TABLE) {
                val next = nav.open(row.page)
                assertNotNull("open(${row.wire}) must be accepted", next)
                assertEquals(row.page, nav.page)
                assertEquals(row.wire, nav.state.page)
                assertEquals(row.wire, next?.page)
                assertEquals("open must keep the remembered profile", "p0", nav.editingProfileId)
                assertEquals("open must not bump serviceVisit", 0, nav.serviceVisit)
                assertEquals(
                    """{"page":"${row.wire}","editingProfileId":"p0","serviceVisit":0}""",
                    nav.saveJson(),
                )
                assertEquals(next, nav.state)
            }
        }
    }

    @Test
    fun openApiProfileWithoutRememberedProfileFallsBackToProfileList() {
        val next = SettingsNavStateDto().apply(SettingsNavEvent.Open(SettingsPage.API_PROFILE))
        assertEquals(state(SettingsPage.API_PROFILES, null, 0), next)
        assertTrue(next.invariantsHold())

        val fromChat = state(SettingsPage.CHAT, null, 3).apply(SettingsNavEvent.Open(SettingsPage.API_PROFILE))
        assertEquals(state(SettingsPage.API_PROFILES, null, 3), fromChat)

        SettingsNavController().use { nav ->
            // A bare open of api_profile without any remembered id normalizes
            // to its parent (the profile list), never a profile editor with no profile.
            val controllerNext = nav.open(SettingsPage.API_PROFILE)
            assertNotNull(controllerNext)
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals("api_profiles", nav.state.page)
            assertNull(nav.editingProfileId)
            assertEquals(
                """{"page":"api_profiles","editingProfileId":null,"serviceVisit":0}""",
                nav.saveJson(),
            )
            // After a profile was remembered, the same open is honoured.
            nav.openProfile("p-1")
            nav.back()
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            nav.open(SettingsPage.API_PROFILE)
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            assertEquals("p-1", nav.editingProfileId)
        }
    }

    @Test
    fun openApiProfileWithRememberedProfileEntersEditor() {
        val next = state(SettingsPage.ROOT, "p9", 2).apply(SettingsNavEvent.Open(SettingsPage.API_PROFILE))
        assertEquals(state(SettingsPage.API_PROFILE, "p9", 2), next)
    }

    @Test
    fun openProfileRemembersIdAndEntersEditor() {
        val base = SettingsNavStateDto()
        val opened = base.apply(SettingsNavEvent.OpenProfile("p-1"))
        assertEquals(state(SettingsPage.API_PROFILE, "p-1", 0), opened)
        assertEquals(
            """{"page":"api_profile","editingProfileId":"p-1","serviceVisit":0}""",
            opened.toJson(),
        )
        // The same JSON through applyJson.
        assertEquals(
            opened,
            base.applyJson("""{"type":"openProfile","id":"p-1"}"""),
        )
        // Editing another profile replaces the remembered id.
        val replaced = opened.apply(SettingsNavEvent.OpenProfile("p-2"))
        assertEquals(state(SettingsPage.API_PROFILE, "p-2", 0), replaced)
        // Re-opening the same profile is a no-op.
        assertEquals(replaced, replaced.apply(SettingsNavEvent.OpenProfile("p-2")))
        // Opening a profile from another page jumps back to the editor.
        val fromElsewhere = state(SettingsPage.ABOUT, "p-old", 5).apply(SettingsNavEvent.OpenProfile("p-3"))
        assertEquals(state(SettingsPage.API_PROFILE, "p-3", 5), fromElsewhere)

        SettingsNavController().use { nav ->
            val next = nav.openProfile("p-1")
            assertNotNull(next)
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            assertEquals("p-1", nav.editingProfileId)
            assertEquals(0, nav.serviceVisit)
            assertEquals(
                """{"page":"api_profile","editingProfileId":"p-1","serviceVisit":0}""",
                nav.saveJson(),
            )
            assertEquals(next, nav.state)

            // Leaving the editor keeps the remembered id; the editor is
            // re-entered with the same profile via a bare open.
            nav.open(SettingsPage.COT_STYLE)
            assertEquals(SettingsPage.COT_STYLE, nav.page)
            assertEquals("p-1", nav.editingProfileId)
            nav.open(SettingsPage.API_PROFILE)
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            assertEquals("p-1", nav.editingProfileId)

            // A new profile replaces the remembered id (and jumps to the editor).
            nav.open(SettingsPage.ABOUT)
            val replacedByController = nav.openProfile("p-2")
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            assertEquals("p-2", nav.editingProfileId)
            assertEquals("p-2", replacedByController?.editingProfileId)
            assertEquals(
                """{"page":"api_profile","editingProfileId":"p-2","serviceVisit":0}""",
                nav.saveJson(),
            )

            // Non-blank ids are stored verbatim (not trimmed).
            nav.openProfile(" p-2 ")
            assertEquals(" p-2 ", nav.editingProfileId)
            assertEquals(" p-2 ", nav.state.editingProfileId)
        }
    }

    @Test
    fun openProfileIgnoresBlankIds() {
        for (blank in listOf("", "   ", "\t\n")) {
            assertEquals(
                SettingsNavStateDto(),
                SettingsNavStateDto().apply(SettingsNavEvent.OpenProfile(blank)),
            )
            val base = state(SettingsPage.CHAT, "p-1", 2)
            assertEquals(
                "blank id $blank must not clear the remembered id or move",
                base,
                base.apply(SettingsNavEvent.OpenProfile(blank)),
            )
        }

        SettingsNavController().use { nav ->
            assertNotNull(nav.openProfile(""))
            assertEquals(SettingsNavStateDto(), nav.state)
            assertEquals(DEFAULT_JSON, nav.saveJson())

            nav.openProfile("p-1")
            nav.back() // api_profiles, p-1 still remembered
            val before = nav.state
            val beforeJson = nav.saveJson()
            for (blank in listOf("", "   ", "\t\n")) {
                val next = nav.openProfile(blank)
                assertNotNull("blank openProfile is a no-op event, not a rejection", next)
                assertEquals("blank id must not move or clear", before, nav.state)
                assertEquals("p-1", nav.editingProfileId)
                assertEquals(SettingsPage.API_PROFILES, nav.page)
                assertEquals(beforeJson, nav.saveJson())
            }
        }
    }

    @Test
    fun openProfileKeepsNonBlankIdVerbatim() {
        val opened = SettingsNavStateDto().apply(SettingsNavEvent.OpenProfile(" p-1 "))
        assertEquals(state(SettingsPage.API_PROFILE, " p-1 ", 0), opened)
        assertTrue(opened.invariantsHold())
        // ... and it survives a snapshot round trip untouched.
        val restored = restore(opened.toJson())
        assertEquals(opened, restored)
    }

    @Test
    fun openProfileDoesNotTouchServiceVisit() {
        val next = state(SettingsPage.ROOT, null, 7).apply(SettingsNavEvent.OpenProfile("p-1"))
        assertEquals(state(SettingsPage.API_PROFILE, "p-1", 7), next)
    }

    @Test
    fun backFollowsParentTableFromEveryPage() {
        for (row in TABLE) {
            // Remember a profile so even api_profile is a valid starting state.
            val base = state(row.page, "p-keep", 5)
            assertTrue("base for ${row.page}", base.invariantsHold())
            val next = base.apply(SettingsNavEvent.Back)
            val expected = state(row.parent ?: SettingsPage.ROOT, "p-keep", 5)
            assertEquals("back from ${row.page}", expected, next)
            assertTrue("after back from ${row.page}", next.invariantsHold())
            assertEquals("back never changes visit from ${row.page}", 5, next.serviceVisit)
        }

        SettingsNavController().use { nav ->
            assertNotNull(nav.openProfile("p0"))
            assertNotNull(nav.openService(SettingsPage.SEARCH_API))
            for (row in TABLE) {
                assertEquals(row.page, nav.open(row.page)?.let { nav.page })
                val next = nav.back()
                val expectedParent = row.page.parent ?: SettingsPage.ROOT
                assertNotNull("back from ${row.wire} must be accepted", next)
                assertEquals(
                    "parent table must match SettingsPage.parent for ${row.wire}",
                    expectedParent,
                    nav.page,
                )
                assertEquals(expectedParent.wire, nav.state.page)
                assertEquals(expectedParent, next?.let { SettingsPage.fromWire(it.page) })
                assertEquals("back must keep the remembered profile", "p0", nav.editingProfileId)
                assertEquals("back must keep serviceVisit", 1, nav.serviceVisit)
                assertEquals(
                    """{"page":"${expectedParent.wire}","editingProfileId":"p0","serviceVisit":1}""",
                    nav.saveJson(),
                )
            }
        }
    }

    @Test
    fun backFromRootIsANoop() {
        assertEquals(SettingsNavStateDto(), SettingsNavStateDto().apply(SettingsNavEvent.Back))
        val withProfile = state(SettingsPage.ROOT, "p-1", 2)
        assertEquals(withProfile, withProfile.apply(SettingsNavEvent.Back))
        // Repeated back at root stays at root without clearing anything.
        var cursor = state(SettingsPage.CHAT, "p-1", 3)
        repeat(5) { cursor = cursor.apply(SettingsNavEvent.Back) }
        assertEquals(state(SettingsPage.ROOT, "p-1", 3), cursor)
    }

    @Test
    fun chatToMemoryReturnsToChat() {
        // 跨对话记忆的显示入口在「对话体验 → 搜索与记忆」，parent 必须同为 CHAT：
        // 手机从 CHAT 进入 MEMORY 后，返回应回到 CHAT（不再跳回 ROOT）。
        assertEquals(SettingsPage.CHAT, SettingsPage.MEMORY.parent)
        assertEquals(2, SettingsPage.MEMORY.depth)
        val atMemory = state(SettingsPage.CHAT, null, 0).apply(SettingsNavEvent.Open(SettingsPage.MEMORY))
        assertEquals(SettingsPage.MEMORY, SettingsPage.fromWire(atMemory.page))
        val back = atMemory.apply(SettingsNavEvent.Back)
        assertEquals(SettingsPage.CHAT, SettingsPage.fromWire(back.page))
    }

    @Test
    fun backKeepsRememberedProfileIdWhenLeavingTheEditor() {
        val opened = SettingsNavStateDto().apply(SettingsNavEvent.OpenProfile("p1"))
        val list = opened.apply(SettingsNavEvent.Back)
        assertEquals(state(SettingsPage.API_PROFILES, "p1", 0), list)
        val root = list.apply(SettingsNavEvent.Back)
        assertEquals(state(SettingsPage.ROOT, "p1", 0), root)
        assertEquals(
            """{"page":"root","editingProfileId":"p1","serviceVisit":0}""",
            root.toJson(),
        )

        SettingsNavController().use { nav ->
            nav.openProfile("p1")
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            val listNext = nav.back()
            assertNotNull(listNext)
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals("p1", nav.editingProfileId)
            assertEquals(
                """{"page":"api_profiles","editingProfileId":"p1","serviceVisit":0}""",
                nav.saveJson(),
            )
            nav.back()
            assertEquals(SettingsPage.ROOT, nav.page)
            assertEquals("p1", nav.editingProfileId)
            assertEquals(
                """{"page":"root","editingProfileId":"p1","serviceVisit":0}""",
                nav.saveJson(),
            )
            val atRoot = nav.state
            nav.back()
            assertEquals(atRoot, nav.state)
            assertEquals(SettingsPage.ROOT, nav.page)
            assertEquals("p1", nav.editingProfileId)
        }
    }

    @Test
    fun backFromNestedPagesWalksUpOneLevelAtATime() {
        val chains: List<Pair<SettingsPage, List<SettingsPage>>> = listOf(
            SettingsPage.AUTO_COMPACT to listOf(SettingsPage.CHAT, SettingsPage.ROOT),
            SettingsPage.COT_STYLE to listOf(SettingsPage.CHAT, SettingsPage.ROOT),
            SettingsPage.THINKING to listOf(SettingsPage.CHAT, SettingsPage.ROOT),
            SettingsPage.SEARCH_SETTINGS to listOf(SettingsPage.CHAT, SettingsPage.ROOT),
            SettingsPage.LOADING_WORDS to listOf(SettingsPage.CHAT, SettingsPage.ROOT),
            SettingsPage.VOICE_API to listOf(SettingsPage.VOICE, SettingsPage.ROOT),
            SettingsPage.TRASH to listOf(SettingsPage.DATA, SettingsPage.ROOT),
            SettingsPage.SYNC to listOf(SettingsPage.DATA, SettingsPage.ROOT),
            SettingsPage.LICENSES to listOf(SettingsPage.ABOUT, SettingsPage.ROOT),
            SettingsPage.DIAGNOSTICS to listOf(SettingsPage.ABOUT, SettingsPage.ROOT),
            SettingsPage.SEARCH_API to listOf(SettingsPage.API_PROFILES, SettingsPage.ROOT),
            SettingsPage.FILES_API to listOf(SettingsPage.API_PROFILES, SettingsPage.ROOT),
            SettingsPage.IMAGE_API to listOf(SettingsPage.API_PROFILES, SettingsPage.ROOT),
        )
        for ((start, trail) in chains) {
            var cursor = state(start, null, 0)
            for (expected in trail) {
                cursor = cursor.apply(SettingsNavEvent.Back)
                assertEquals("walk from $start", expected, SettingsPage.fromWire(cursor.page))
            }
            assertEquals("walk from $start", SettingsPage.ROOT, SettingsPage.fromWire(cursor.page))
        }

        SettingsNavController().use { nav ->
            nav.openProfile("p-1")
            nav.openService(SettingsPage.IMAGE_API)
            assertEquals(
                """{"page":"image_api","editingProfileId":"p-1","serviceVisit":1}""",
                nav.saveJson(),
            )
            // image_api -> api_profiles -> root -> root (no-op at root).
            nav.back()
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            nav.back()
            assertEquals(SettingsPage.ROOT, nav.page)
            val rootState = nav.state
            nav.back()
            assertEquals(SettingsPage.ROOT, nav.page)
            assertEquals(rootState, nav.state)
            assertEquals("p-1", nav.editingProfileId)
            assertEquals(1, nav.serviceVisit)

            // Nested chains walk up one level at a time and stop at root.
            nav.open(SettingsPage.VOICE)
            nav.open(SettingsPage.VOICE_API)
            nav.back()
            assertEquals(SettingsPage.VOICE, nav.page)
            nav.back()
            assertEquals(SettingsPage.ROOT, nav.page)

            nav.open(SettingsPage.ABOUT)
            nav.open(SettingsPage.LICENSES)
            nav.back()
            assertEquals(SettingsPage.ABOUT, nav.page)
            nav.open(SettingsPage.DIAGNOSTICS)
            nav.back()
            assertEquals(SettingsPage.ABOUT, nav.page)
            nav.back()
            assertEquals(SettingsPage.ROOT, nav.page)

            nav.open(SettingsPage.CHAT)
            nav.open(SettingsPage.THINKING)
            nav.back()
            assertEquals(SettingsPage.CHAT, nav.page)
            nav.open(SettingsPage.AUTO_COMPACT)
            nav.back()
            assertEquals(SettingsPage.CHAT, nav.page)
            nav.open(SettingsPage.COT_STYLE)
            nav.back()
            assertEquals(SettingsPage.CHAT, nav.page)
            nav.back()
            assertEquals(SettingsPage.ROOT, nav.page)

            nav.open(SettingsPage.DATA)
            nav.open(SettingsPage.TRASH)
            nav.back()
            assertEquals(SettingsPage.DATA, nav.page)
            nav.open(SettingsPage.SYNC)
            nav.back()
            assertEquals(SettingsPage.DATA, nav.page)
            nav.back()
            assertEquals(SettingsPage.ROOT, nav.page)

            // Neither remembered value was touched by any of the walks.
            assertEquals("p-1", nav.editingProfileId)
            assertEquals(1, nav.serviceVisit)
        }
    }

    @Test
    fun openServiceIncrementsVisitEachTime() {
        var cursor = SettingsNavStateDto()
        cursor = cursor.apply(SettingsNavEvent.OpenService(SettingsPage.SEARCH_API))
        assertEquals(state(SettingsPage.SEARCH_API, null, 1), cursor)
        // Re-opening the same service page is a new visit.
        cursor = cursor.apply(SettingsNavEvent.OpenService(SettingsPage.SEARCH_API))
        assertEquals(state(SettingsPage.SEARCH_API, null, 2), cursor)
        cursor = cursor.apply(SettingsNavEvent.OpenService(SettingsPage.FILES_API))
        assertEquals(state(SettingsPage.FILES_API, null, 3), cursor)
        // Back to the list keeps the counter; re-opening image API bumps it once.
        cursor = cursor.apply(SettingsNavEvent.Back)
        assertEquals(state(SettingsPage.API_PROFILES, null, 3), cursor)
        cursor = cursor.apply(SettingsNavEvent.OpenService(SettingsPage.IMAGE_API))
        assertEquals(state(SettingsPage.IMAGE_API, null, 4), cursor)
        cursor = cursor.apply(SettingsNavEvent.Back)
        cursor = cursor.apply(SettingsNavEvent.OpenService(SettingsPage.IMAGE_API))
        assertEquals(state(SettingsPage.IMAGE_API, null, 5), cursor)
        assertEquals(
            """{"page":"image_api","editingProfileId":null,"serviceVisit":5}""",
            cursor.toJson(),
        )

        SettingsNavController().use { nav ->
            assertNotNull(nav.openService(SettingsPage.SEARCH_API))
            assertEquals(SettingsPage.SEARCH_API, nav.page)
            assertEquals(1, nav.serviceVisit)
            assertEquals(
                """{"page":"search_api","editingProfileId":null,"serviceVisit":1}""",
                nav.saveJson(),
            )
            nav.openService(SettingsPage.SEARCH_API)
            assertEquals(SettingsPage.SEARCH_API, nav.page)
            assertEquals(2, nav.serviceVisit)
            nav.openService(SettingsPage.FILES_API)
            assertEquals(3, nav.serviceVisit)
            assertEquals(SettingsPage.FILES_API, nav.page)
            nav.openService(SettingsPage.IMAGE_API)
            assertEquals(4, nav.serviceVisit)
            assertEquals(SettingsPage.IMAGE_API, nav.page)
            nav.back()
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals(4, nav.serviceVisit)
            nav.openService(SettingsPage.IMAGE_API)
            assertEquals(SettingsPage.IMAGE_API, nav.page)
            assertEquals(5, nav.serviceVisit)
            assertEquals(
                """{"page":"image_api","editingProfileId":null,"serviceVisit":5}""",
                nav.saveJson(),
            )
        }
    }

    @Test
    fun openServiceAcceptsAnyPageAndLeavesProfileUntouched() {
        val next = state(SettingsPage.CHAT, "p", 0).apply(SettingsNavEvent.OpenService(SettingsPage.COT_STYLE))
        assertEquals(state(SettingsPage.COT_STYLE, "p", 1), next)
        val root = next.apply(SettingsNavEvent.OpenService(SettingsPage.ROOT))
        assertEquals(state(SettingsPage.ROOT, "p", 2), root)
        // api_profile without a remembered id falls back to the list after the
        // visit has been counted.
        val fallback = SettingsNavStateDto().apply(SettingsNavEvent.OpenService(SettingsPage.API_PROFILE))
        assertEquals(state(SettingsPage.API_PROFILES, null, 1), fallback)
    }

    @Test
    fun plainOpenNeverBumpsServiceVisit() {
        var cursor = SettingsNavStateDto()
        cursor = cursor.apply(SettingsNavEvent.Open(SettingsPage.SEARCH_API))
        assertEquals(state(SettingsPage.SEARCH_API, null, 0), cursor)
        cursor = cursor.apply(SettingsNavEvent.Back)
        cursor = cursor.apply(SettingsNavEvent.Open(SettingsPage.IMAGE_API))
        assertEquals(state(SettingsPage.IMAGE_API, null, 0), cursor)
        cursor = cursor.apply(SettingsNavEvent.Open(SettingsPage.FILES_API))
        assertEquals(state(SettingsPage.FILES_API, null, 0), cursor)

        SettingsNavController().use { nav ->
            nav.open(SettingsPage.SEARCH_API)
            assertEquals(SettingsPage.SEARCH_API, nav.page)
            assertEquals(0, nav.serviceVisit)
            nav.back()
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals(0, nav.serviceVisit)
            nav.open(SettingsPage.IMAGE_API)
            assertEquals(0, nav.serviceVisit)
            // Only openService counts, even when used on a non-service page.
            nav.openService(SettingsPage.COT_STYLE)
            assertEquals(SettingsPage.COT_STYLE, nav.page)
            assertEquals(1, nav.serviceVisit)
            nav.open(SettingsPage.ABOUT)
            assertEquals(SettingsPage.ABOUT, nav.page)
            assertEquals("plain open must keep the counter", 1, nav.serviceVisit)
        }
    }

    @Test
    fun serviceVisitSaturatesAtIntMaxInsteadOfWrapping() {
        // The DTO keeps the historical `Int` API; the maximal value is Int.MAX_VALUE
        // (the former Rust counter was u32 and saturated at u32::MAX).
        val atMax = state(SettingsPage.ROOT, null, Int.MAX_VALUE)
            .apply(SettingsNavEvent.OpenService(SettingsPage.SEARCH_API))
        assertEquals(state(SettingsPage.SEARCH_API, null, Int.MAX_VALUE), atMax)
        val reachesMax = state(SettingsPage.ROOT, null, Int.MAX_VALUE - 1)
            .apply(SettingsNavEvent.OpenService(SettingsPage.SEARCH_API))
        assertEquals(state(SettingsPage.SEARCH_API, null, Int.MAX_VALUE), reachesMax)
        assertEquals(
            """{"page":"search_api","editingProfileId":null,"serviceVisit":2147483647}""",
            atMax.toJson(),
        )
        assertEquals(atMax, restore(atMax.toJson()))
        // The controller preserves the saturated counter through restore/Saver.
        val savedJson = """{"page":"root","editingProfileId":null,"serviceVisit":2147483647}"""
        SettingsNavController(restoreJson = savedJson).use { nav ->
            assertEquals(Int.MAX_VALUE, nav.serviceVisit)
            nav.openService(SettingsPage.SEARCH_API)
            assertEquals(Int.MAX_VALUE, nav.serviceVisit)
            assertEquals(state(SettingsPage.SEARCH_API, null, Int.MAX_VALUE), nav.state)
        }
    }

    @Test
    fun profileIdIsRememberedAcrossUnrelatedPages() {
        var cursor = SettingsNavStateDto()
        cursor = cursor.apply(SettingsNavEvent.OpenProfile("p1"))
        cursor = cursor.apply(SettingsNavEvent.Back)
        for (page in listOf(
            SettingsPage.COT_STYLE,
            SettingsPage.ABOUT,
            SettingsPage.API_PROFILES,
            SettingsPage.TRASH,
            SettingsPage.ROOT,
        )) {
            cursor = cursor.apply(SettingsNavEvent.Open(page))
            assertEquals(page, SettingsPage.fromWire(cursor.page))
            assertEquals("profile remembered on $page", "p1", cursor.editingProfileId)
        }

        SettingsNavController().use { nav ->
            nav.openProfile("p1")
            nav.back()
            for (page in listOf(
                SettingsPage.COT_STYLE,
                SettingsPage.ABOUT,
                SettingsPage.TRASH,
                SettingsPage.VOICE_API,
                SettingsPage.API_PROFILES,
                SettingsPage.ROOT,
            )) {
                nav.open(page)
                assertEquals(page, nav.page)
                assertEquals("profile remembered on ${page.wire}", "p1", nav.editingProfileId)
                assertEquals("p1", nav.state.editingProfileId)
            }
            // The remembered id still opens the editor with a bare open.
            nav.open(SettingsPage.API_PROFILE)
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            assertEquals("p1", nav.editingProfileId)
        }
    }

    @Test
    fun restoreRoundTripsSavedSnapshots() {
        val samples = listOf(
            SettingsNavStateDto(),
            state(SettingsPage.API_PROFILE, "p-1", 0),
            state(SettingsPage.API_PROFILES, "p-1", 2),
            state(SettingsPage.ROOT, "p-1", 0),
            state(SettingsPage.SEARCH_API, null, 3),
            state(SettingsPage.COT_STYLE, null, 7),
            state(SettingsPage.LICENSES, null, Int.MAX_VALUE),
        )
        for (sample in samples) {
            val json = sample.toJson()
            val restored = restore(json)
            assertEquals("round trip of $json", sample, restored)
            assertTrue("invariants of $json", restored?.invariantsHold() == true)
        }
        assertEquals(SettingsNavStateDto(), restore(DEFAULT_JSON))
    }

    @Test
    fun restoreTreatsBlankStringsAsDefault() {
        for (blank in listOf("", "   ", "\n\t  \r\n")) {
            assertEquals(SettingsNavStateDto(), restore(blank))
        }
    }

    @Test
    fun restoreRejectsMalformedOrWrongShapedJson() {
        for (bad in listOf(
            "not json",
            "{",
            "null",
            "[]",
            """["root",null,0]""",
            """"root"""",
            "0",
            """{"page":"bogus"}""",
            """{"page":"ROOT"}""",
            """{"page":"api-profile"}""",
            """{"page":"api_profile "}""",
            """{"page":null}""",
            """{"page":1}""",
            """{"page":["root"]}""",
            """{"editingProfileId":1}""",
            """{"editingProfileId":[]}""",
            """{"serviceVisit":"1"}""",
            """{"serviceVisit":-1}""",
            """{"serviceVisit":1.5}""",
            """{"serviceVisit":4294967296}""",
            """{"serviceVisit":null}""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
    }

    @Test
    fun restoreDefaultsMissingFieldsAndIgnoresUnknownFields() {
        assertEquals(SettingsNavStateDto(), restore("{}"))
        assertEquals(state(SettingsPage.CHAT, null, 0), restore("""{"page":"chat"}"""))
        assertEquals(
            state(SettingsPage.SEARCH_API, null, 0),
            restore("""{"page":"search_api","futureField":{"nested":true},"later":[1,2]}"""),
        )
        assertEquals(state(SettingsPage.ROOT, null, 3), restore("""{"serviceVisit":3}"""))
        assertEquals(
            state(SettingsPage.VOICE, "p-1", 4),
            restore("""{"editingProfileId":"p-1","page":"voice","serviceVisit":4,"future":null}"""),
        )
    }

    @Test
    fun restorePreservesProfileIdOnNonProfilePages() {
        // A remembered id is not page-scoped: leaving the editor keeps it.
        val restored = restore("""{"page":"chat","editingProfileId":"p-1","serviceVisit":2}""")
        assertEquals(state(SettingsPage.CHAT, "p-1", 2), restored)
        assertTrue(restored?.invariantsHold() == true)
    }

    @Test
    fun restoreRepairsBlankProfileIdsToNone() {
        for ((json, expected) in listOf(
            """{"page":"api_profiles","editingProfileId":""}""" to
                state(SettingsPage.API_PROFILES, null, 0),
            """{"page":"chat","editingProfileId":"   ","serviceVisit":2}""" to
                state(SettingsPage.CHAT, null, 2),
            """{"page":"api_profile","editingProfileId":"   ","serviceVisit":2}""" to
                state(SettingsPage.API_PROFILES, null, 2),
            """{"page":"api_profile","editingProfileId":null,"serviceVisit":4}""" to
                state(SettingsPage.API_PROFILES, null, 4),
            """{"page":"api_profile","serviceVisit":1}""" to
                state(SettingsPage.API_PROFILES, null, 1),
        )) {
            val restored = restore(json)
            assertEquals("repair of $json", expected, restored)
            assertTrue(restored?.invariantsHold() == true)
            // The repaired snapshot is stable on the next round trip.
            assertEquals(expected, restore(restored!!.toJson()))
        }
    }

    @Test
    fun restoreKeepsAValidProfileEditorSnapshot() {
        val json = """{"page":"api_profile","editingProfileId":"p-1","serviceVisit":2}"""
        val restored = restore(json)
        assertEquals(state(SettingsPage.API_PROFILE, "p-1", 2), restored)
        assertEquals(json, restored?.toJson())
    }

    @Test
    fun applyJsonAcceptsTheDocumentedWireEvents() {
        var expected = SettingsNavStateDto()
        val steps: List<Pair<String, SettingsNavEvent>> = listOf(
            """{"type":"open","page":"chat"}""" to SettingsNavEvent.Open(SettingsPage.CHAT),
            """{"type":"open","page":"cot_style"}""" to SettingsNavEvent.Open(SettingsPage.COT_STYLE),
            """{"type":"openProfile","id":"p-1"}""" to SettingsNavEvent.OpenProfile("p-1"),
            """{"type":"back"}""" to SettingsNavEvent.Back,
            """{"type":"openService","page":"search_api"}""" to
                SettingsNavEvent.OpenService(SettingsPage.SEARCH_API),
            """{"type":"back"}""" to SettingsNavEvent.Back,
            """{"type":"openService","page":"files_api"}""" to
                SettingsNavEvent.OpenService(SettingsPage.FILES_API),
            """{"type":"back"}""" to SettingsNavEvent.Back,
            """{"type":"openService","page":"image_api"}""" to
                SettingsNavEvent.OpenService(SettingsPage.IMAGE_API),
            """{"type":"back"}""" to SettingsNavEvent.Back,
            """{"type":"open","page":"voice"}""" to SettingsNavEvent.Open(SettingsPage.VOICE),
            """{"type":"open","page":"voice_api"}""" to SettingsNavEvent.Open(SettingsPage.VOICE_API),
            """{"type":"back"}""" to SettingsNavEvent.Back,
            """{"type":"back"}""" to SettingsNavEvent.Back,
            """{"type":"openProfile","id":"p-2"}""" to SettingsNavEvent.OpenProfile("p-2"),
            """{"type":"back"}""" to SettingsNavEvent.Back,
        )
        for ((json, event) in steps) {
            val actual = expected.applyJson(json)
            expected = expected.apply(event)
            assertTrue(expected.invariantsHold())
            assertEquals("event $json", expected, actual)
            assertEquals("event $json wire", expected.toJson(), actual?.toJson())
        }
        assertEquals(state(SettingsPage.API_PROFILES, "p-2", 3), expected)
        assertEquals(
            """{"page":"api_profiles","editingProfileId":"p-2","serviceVisit":3}""",
            expected.toJson(),
        )
    }

    @Test
    fun applyJsonIsAPureTransitionThatNeverMutatesTheReceiver() {
        val base = state(SettingsPage.COT_STYLE, "p-1", 2)
        val snapshot = base.copy()
        base.applyJson("""{"type":"openService","page":"image_api"}""")
        base.applyJson("""{"type":"openProfile","id":"p-2"}""")
        base.applyJson("""{"type":"back"}""")
        base.applyJson("""{"type":"open","page":"root"}""")
        base.applyJson("""{"type":"bad"}""")
        assertEquals(snapshot, base)
    }

    @Test
    fun everyEventFromEveryRawStateHoldsInvariantsAndRoundTrips() {
        // Raw combinations include the dirty shapes normalization must repair:
        // blank ids, api_profile without an id and the extreme visit counter.
        val rawStates = buildList {
            for (row in TABLE) {
                for (profile in listOf(null, "", "   ", "p-1", " p-1 ")) {
                    for (visit in listOf(0, 1, Int.MAX_VALUE)) {
                        add(state(row.page, profile, visit))
                    }
                }
            }
        }
        val events = buildList {
            for (row in TABLE) {
                add(SettingsNavEvent.Open(row.page))
                add(SettingsNavEvent.OpenService(row.page))
            }
            add(SettingsNavEvent.OpenProfile(""))
            add(SettingsNavEvent.OpenProfile("   "))
            add(SettingsNavEvent.OpenProfile("p-1"))
            add(SettingsNavEvent.Back)
        }
        for (raw in rawStates) {
            for (event in events) {
                val next = raw.apply(event)
                assertTrue("invariants after $event from $raw: $next", next.invariantsHold())
                // Idempotent normalization: applying the event to an already
                // normalized base gives the same state.
                val normalizedBase = restore(raw.toJson())
                assertNotNull("normalized base for $raw", normalizedBase)
                assertEquals("normalized() must match restore() for $raw", raw.normalized(), normalizedBase)
                assertEquals("event $event from normalized $raw", next, normalizedBase!!.apply(event))
                assertEquals("idempotent normalize", next, next.normalized())
                // Every reachable snapshot round-trips through the wire.
                val json = next.toJson()
                assertEquals("restore round trip of $json", next, restore(json))
            }
        }
    }

    // ── Controller lifecycle (former JNI-backed tests) ───────────────────────

    @Test
    fun initialPageSeedsOnlyAFreshController() {
        SettingsNavController(initialPage = SettingsPage.IMAGE_API).use { nav ->
            assertEquals(SettingsPage.IMAGE_API, nav.page)
            assertEquals("image_api", nav.state.page)
            assertNull(nav.editingProfileId)
            assertEquals(0, nav.serviceVisit)
            assertEquals(
                """{"page":"image_api","editingProfileId":null,"serviceVisit":0}""",
                nav.saveJson(),
            )
            // Back from the image API page goes to the profile list.
            nav.back()
            assertEquals(SettingsPage.API_PROFILES, nav.page)
        }
        SettingsNavController(initialPage = SettingsPage.API_PROFILES).use { nav ->
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals(
                """{"page":"api_profiles","editingProfileId":null,"serviceVisit":0}""",
                nav.saveJson(),
            )
        }
        // Seed of api_profile without a remembered id normalizes to the list.
        SettingsNavController(initialPage = SettingsPage.API_PROFILE).use { nav ->
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals(
                """{"page":"api_profiles","editingProfileId":null,"serviceVisit":0}""",
                nav.saveJson(),
            )
        }

        // A saved snapshot is authoritative: initialPage must not overwrite it.
        SettingsNavController().use { original ->
            original.openProfile("p-1")
            original.openService(SettingsPage.SEARCH_API)
            val saved = original.saveJson()
            assertEquals(
                """{"page":"search_api","editingProfileId":"p-1","serviceVisit":1}""",
                saved,
            )
            SettingsNavController(restoreJson = saved, initialPage = SettingsPage.COT_STYLE).use { restored ->
                assertEquals(SettingsPage.SEARCH_API, restored.page)
                assertEquals("p-1", restored.editingProfileId)
                assertEquals(1, restored.serviceVisit)
                assertEquals(saved, restored.saveJson())
            }
        }
    }

    @Test
    fun restoreContinuesFromTheSavedSnapshot() {
        val first = SettingsNavController()
        first.openProfile("p-1")
        first.openService(SettingsPage.FILES_API)
        val saved = first.saveJson()
        assertEquals(
            """{"page":"files_api","editingProfileId":"p-1","serviceVisit":1}""",
            saved,
        )
        first.close()
        // After close, saveJson still encodes the last published state so a
        // save during disposal remains valid.
        assertEquals(saved, first.saveJson())

        SettingsNavController.restore(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
            assertEquals(SettingsPage.FILES_API, restored.page)
            assertEquals("p-1", restored.editingProfileId)
            assertEquals(1, restored.serviceVisit)
            // A restored controller is a live state machine, not a frozen snapshot.
            restored.back()
            assertEquals(SettingsPage.API_PROFILES, restored.page)
            assertEquals("p-1", restored.editingProfileId)
            restored.openService(SettingsPage.IMAGE_API)
            assertEquals(SettingsPage.IMAGE_API, restored.page)
            assertEquals(2, restored.serviceVisit)
            assertEquals(
                """{"page":"image_api","editingProfileId":"p-1","serviceVisit":2}""",
                restored.saveJson(),
            )
        }
        // `restore(null)` starts from defaults.
        SettingsNavController.restore(null).use { fresh ->
            assertEquals(SettingsPage.ROOT, fresh.page)
            assertEquals(DEFAULT_JSON, fresh.saveJson())
        }
    }

    @Test
    fun restoreFallsBackToRootOnCorruptOrUnknownSavedState() {
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "{",
            "[]",
            "null",
            """["root",null,0]""",
            """{"page":"bogus"}""",
            """{"page":"ROOT"}""",
            """{"page":1}""",
            """{"editingProfileId":1}""",
            """{"serviceVisit":"1"}""",
            """{"serviceVisit":-1}""",
            """{"serviceVisit":1.5}""",
        )) {
            SettingsNavController.restore(bad).use { nav ->
                assertEquals("restore fallback for $bad", SettingsNavStateDto(), nav.state)
                assertEquals("restore fallback for $bad", SettingsPage.ROOT, nav.page)
                assertEquals("restore fallback for $bad", DEFAULT_JSON, nav.saveJson())
            }
        }
        // A caller-supplied restoreJson (even corrupt) is authoritative over
        // initialPage: only a *fresh* controller consumes the seed.
        SettingsNavController(restoreJson = "not json", initialPage = SettingsPage.IMAGE_API).use { nav ->
            assertEquals(SettingsPage.ROOT, nav.page)
            assertEquals(DEFAULT_JSON, nav.saveJson())
        }
        // Well-typed but inconsistent snapshots are repaired:
        // api_profile without a profile id falls back to the profile list.
        SettingsNavController.restore(
            """{"page":"api_profile","editingProfileId":"   ","serviceVisit":2}""",
        ).use { nav ->
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertNull(nav.editingProfileId)
            assertEquals(2, nav.serviceVisit)
            assertEquals(
                """{"page":"api_profiles","editingProfileId":null,"serviceVisit":2}""",
                nav.saveJson(),
            )
        }
        SettingsNavController.restore("""{"page":"api_profile","serviceVisit":4}""").use { nav ->
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertNull(nav.editingProfileId)
            assertEquals(4, nav.serviceVisit)
        }
        // Future/unknown fields are ignored; missing fields take defaults.
        SettingsNavController.restore("""{"page":"chat","futureField":{"nested":true}}""").use { nav ->
            assertEquals(SettingsPage.CHAT, nav.page)
            assertNull(nav.editingProfileId)
            assertEquals(0, nav.serviceVisit)
            assertEquals(
                """{"page":"chat","editingProfileId":null,"serviceVisit":0}""",
                nav.saveJson(),
            )
        }
        // A remembered non-blank id survives verbatim, even on a non-editor page.
        SettingsNavController.restore(
            """{"page":"voice","editingProfileId":" p-1 ","serviceVisit":3}""",
        ).use { nav ->
            assertEquals(SettingsPage.VOICE, nav.page)
            assertEquals(" p-1 ", nav.editingProfileId)
            assertEquals(3, nav.serviceVisit)
            assertEquals(
                """{"page":"voice","editingProfileId":" p-1 ","serviceVisit":3}""",
                nav.saveJson(),
            )
        }
    }

    @Test
    fun rejectedEventsLeaveStateUntouched() {
        SettingsNavController().use { nav ->
            nav.openProfile("p-1")
            nav.openService(SettingsPage.SEARCH_API)
            val before = nav.state
            val beforeJson = nav.saveJson()
            for (bad in listOf(
                "",
                "not json",
                "[]",
                "null",
                """{"type":"explode"}""",
                """{"type":"open"}""",
                """{"type":"open","page":"nope"}""",
                """{"type":"open","page":"API_PROFILES"}""",
                """{"type":"open","page":1}""",
                """{"type":"openProfile"}""",
                """{"type":"openProfile","id":1}""",
                """{"type":"openService","page":"nope"}""",
                """{"type":"open_service","page":"chat"}""",
                """{"type":"OPEN","page":"chat"}""",
            )) {
                assertNull("bad event must be rejected: $bad", nav.dispatch(bad))
                assertEquals("bad event must not change state: $bad", before, nav.state)
                assertEquals("bad event must not change page: $bad", SettingsPage.SEARCH_API, nav.page)
                assertEquals("bad event must not change profile: $bad", "p-1", nav.editingProfileId)
                assertEquals("bad event must not change visit: $bad", 1, nav.serviceVisit)
                assertEquals("bad event must not change save: $bad", beforeJson, nav.saveJson())
            }
            // A well-formed event through `dispatch` still works afterwards.
            val next = nav.dispatch("""{"type":"back"}""")
            assertNotNull(next)
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals("p-1", nav.editingProfileId)
            assertEquals(1, nav.serviceVisit)
        }
    }

    @Test
    fun closedControllerRejectsFurtherDispatchAndKeepsSnapshot() {
        val nav = SettingsNavController()
        nav.openProfile("p-1")
        nav.openService(SettingsPage.SEARCH_API)
        val state = nav.state
        val saved = nav.saveJson()
        nav.close()
        assertTrue(nav.closed)
        assertNull(nav.dispatch("""{"type":"back"}"""))
        assertNull(nav.open(SettingsPage.ROOT))
        assertNull(nav.openProfile("p-2"))
        assertNull(nav.openService(SettingsPage.IMAGE_API))
        assertNull(nav.back())
        assertEquals(state, nav.state)
        assertEquals(SettingsPage.SEARCH_API, nav.page)
        assertEquals("p-1", nav.editingProfileId)
        assertEquals(1, nav.serviceVisit)
        assertEquals(saved, nav.saveJson())
        // Idempotent close.
        nav.close()
        nav.close()
        assertTrue(nav.closed)
        assertEquals(saved, nav.saveJson())
    }

    @Test
    fun twoControllersAreIndependent() {
        val a = SettingsNavController()
        val b = SettingsNavController()
        try {
            a.openService(SettingsPage.SEARCH_API)
            assertEquals(1, a.serviceVisit)
            assertEquals(SettingsPage.SEARCH_API, a.page)
            assertEquals(SettingsNavStateDto(), b.state)

            b.openProfile("p-b")
            assertEquals(SettingsPage.API_PROFILE, b.page)
            assertEquals("p-b", b.editingProfileId)
            assertEquals(0, b.serviceVisit)
            assertEquals(1, a.serviceVisit)
            assertNull(a.editingProfileId)
            assertEquals(SettingsPage.SEARCH_API, a.page)

            // Closing one controller never invalidates the other.
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            b.openService(SettingsPage.IMAGE_API)
            assertEquals(SettingsPage.IMAGE_API, b.page)
            assertEquals(1, b.serviceVisit)
            assertEquals("p-b", b.editingProfileId)
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun saverRoundTripsStateAndRestoresALiveController() {
        val nav = SettingsNavController(initialPage = SettingsPage.API_PROFILES)
        nav.openProfile("p-1")
        nav.openService(SettingsPage.SEARCH_API)
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        // `Saver.save` is a member extension on `SaverScope`, so both receivers
        // must be implicit: `with(saver) { with(scope) { save(nav) } }`.
        val saved = with(SettingsNavController.saver) { with(saverScope) { save(nav) } }
        assertNotNull("Saver must save the snapshot", saved)
        assertEquals(nav.saveJson(), saved)
        assertEquals(
            """{"page":"search_api","editingProfileId":"p-1","serviceVisit":1}""",
            saved,
        )

        // The old controller is disposed (as Compose would after saving), then
        // the Saver rebuilds a live controller from exactly that string.
        nav.close()
        val restored = SettingsNavController.saver.restore(saved!!)
        assertNotNull(restored)
        restored!!.use { live ->
            assertEquals(SettingsPage.SEARCH_API, live.page)
            assertEquals("p-1", live.editingProfileId)
            assertEquals(1, live.serviceVisit)
            assertEquals(saved, live.saveJson())
            // It is a real live controller: back + a fresh visit still work, which
            // is what a language-switch Activity recreation relies on.
            live.back()
            assertEquals(SettingsPage.API_PROFILES, live.page)
            assertEquals("p-1", live.editingProfileId)
            assertEquals(1, live.serviceVisit)
            live.openService(SettingsPage.IMAGE_API)
            assertEquals(SettingsPage.IMAGE_API, live.page)
            assertEquals(2, live.serviceVisit)
            assertEquals(
                """{"page":"image_api","editingProfileId":"p-1","serviceVisit":2}""",
                live.saveJson(),
            )
        }
    }
}
