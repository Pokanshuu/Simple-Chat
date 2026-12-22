package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust settings-page
 * navigation state (`chat_ui::settings_nav::SettingsNavState`).
 *
 * The DTO/wire tests and the `SettingsPage` wire-id/table checks run everywhere.
 * The controller tests exercise the real `android-bridge` JNI library and
 * therefore only run where NativeCore is enabled (the `:android-app` module); a
 * module with `RUST_ENABLED=false` skips them via JUnit assumptions.
 *
 * The important cross-language assertions are:
 * - `settingsPageWireIdsMatchTheRustPageTable` — the Kotlin enum's `wire` ids
 *   equal the Rust `SettingsPage` table, in the same order;
 * - `openNavigatesAcrossEverySettingsPage` — Rust accepts every Kotlin enum
 *   entry as an `open` target and echoes back the same wire id;
 * - `backFromEveryPageFollowsKotlinParentTable` — for every Kotlin
 *   `SettingsPage`, Rust's `back` lands exactly on `page.parent ?:
 *   SettingsPage.ROOT`, so the two parent tables cannot drift apart.
 *
 * The old Compose state was `var page by rememberSaveable`, `var
 * editingProfileId by rememberSaveable` and `var serviceVisit by remember`; the
 * remembered profile id was never cleared when leaving the editor, and every
 * `openService` bumped the visit counter. Those legacy behaviours are locked in
 * `crates/chat-ui/src/settings_nav.rs` and mirrored by the controller tests
 * here. `SettingsScreen` itself is Compose-only and relies on the Saver
 * compiled here; surviving an Activity recreation by language switch is covered
 * by compilation plus the `saverRoundTrips...` test, not by a device run.
 */
class SettingsNavControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in `crates/chat-ui/src/settings_nav.rs`
        // (`default_state_is_root_without_profile_or_visits` /
        // `state_json_is_locked_and_camel_case` / `event_json_shapes_are_locked`).
        const val DEFAULT_JSON =
            """{"page":"root","editingProfileId":null,"serviceVisit":0}"""

        /**
         * The Rust `SettingsPage` wire-id table, in Kotlin declaration order.
         * Only an expectation for the cross-language checks: the Rust unit
         * tests lock the parent table and every id on the Rust side.
         */
        val RUST_PAGE_IDS = listOf(
            "root", "data", "api_profiles", "api_profile", "search_api", "files_api", "image_api",
            "presets", "memory", "appearance", "chat", "auto_compact", "cot_style", "thinking",
            "search_settings", "loading_words", "voice", "voice_api", "trash", "sync", "usage",
            "about", "licenses", "diagnostics",
        )
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native settings-nav tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    // ── DTO ↔ Rust wire contract + page-table checks (pure Kotlin) ────────────

    @Test
    fun settingsPageWireIdsMatchTheRustPageTable() {
        val pages = SettingsPage.entries
        assertEquals(24, pages.size)
        assertEquals(RUST_PAGE_IDS, pages.map { it.wire })
        assertEquals("wire ids must be unique", 24, pages.map { it.wire }.toSet().size)

        // `wire` is the lowercase enum name and `fromWire` is its inverse.
        for (page in pages) {
            assertEquals(page.name.lowercase(), page.wire)
            assertEquals(page, SettingsPage.fromWire(page.wire))
        }
        // Unknown/corrupt ids (never produced by Rust) fall back to root, the
        // same fallback the Rust restore uses for an unknown page.
        for (bad in listOf("", " ", "bogus", "ROOT", "API_PROFILES", "api-profile", "api_profiles ")) {
            assertEquals("fromWire($bad)", SettingsPage.ROOT, SettingsPage.fromWire(bad))
        }
        // The Kotlin enum keeps only the valid target pages; `api_profile` is a
        // real page too, entered through openProfile in the UI.
        assertTrue(SettingsPage.API_PROFILE in pages)
        assertTrue(SettingsPage.COT_STYLE in pages)
        assertTrue(SettingsPage.THINKING in pages)
        assertNull(SettingsPage.ROOT.parent)
        assertEquals(SettingsPage.CHAT, SettingsPage.AUTO_COMPACT.parent)
        assertEquals(SettingsPage.API_PROFILES, SettingsPage.API_PROFILE.parent)
        assertEquals(SettingsPage.API_PROFILES, SettingsPage.IMAGE_API.parent)
    }

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = SettingsNavStateDto()
        assertEquals("root", dto.page)
        assertNull(dto.editingProfileId)
        assertEquals(0, dto.serviceVisit)

        assertEquals(
            DEFAULT_JSON,
            SettingsNavJson.encodeToString(SettingsNavStateDto.serializer(), dto),
        )
        assertEquals(
            dto,
            SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), DEFAULT_JSON),
        )
    }

    @Test
    fun dtoDecodesSnapshotsAndIgnoresUnknownFutureFields() {
        val editorJson = """{"page":"api_profile","editingProfileId":"p-1","serviceVisit":3}"""
        val editor = SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), editorJson)
        assertEquals("api_profile", editor.page)
        assertEquals("p-1", editor.editingProfileId)
        assertEquals(3, editor.serviceVisit)
        assertEquals(
            editorJson,
            SettingsNavJson.encodeToString(SettingsNavStateDto.serializer(), editor),
        )

        val serviceJson = """{"page":"search_api","editingProfileId":null,"serviceVisit":2}"""
        val service = SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), serviceJson)
        assertEquals("search_api", service.page)
        assertNull(service.editingProfileId)
        assertEquals(2, service.serviceVisit)
        assertEquals(
            serviceJson,
            SettingsNavJson.encodeToString(SettingsNavStateDto.serializer(), service),
        )

        // A newer Rust may add fields; an older Kotlin layer must still read it.
        val future =
            """{"futureField":{"nested":true},"page":"cot_style","editingProfileId":"p-1","serviceVisit":1,"later":[1,2]}"""
        val decoded = SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), future)
        assertEquals(SettingsNavStateDto(page = "cot_style", editingProfileId = "p-1", serviceVisit = 1), decoded)
        assertEquals(
            """{"page":"cot_style","editingProfileId":"p-1","serviceVisit":1}""",
            SettingsNavJson.encodeToString(SettingsNavStateDto.serializer(), decoded),
        )

        // Missing fields take their defaults, matching Rust's `#[serde(default)]`.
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
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefault() {
        requireNative()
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
    fun initialPageSeedsOnlyAFreshController() {
        requireNative()
        SettingsNavController(initialPage = SettingsPage.IMAGE_API).use { nav ->
            assertEquals(SettingsPage.IMAGE_API, nav.page)
            assertEquals("image_api", nav.state.page)
            assertNull(nav.editingProfileId)
            assertEquals(0, nav.serviceVisit)
            assertEquals(
                """{"page":"image_api","editingProfileId":null,"serviceVisit":0}""",
                nav.saveJson(),
            )
            // Back from the image API page goes to the profile list, like the
            // old `page.parent ?: ROOT`.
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

        // A saved snapshot is authoritative: initialPage (a deep link flag
        // recomputed from the shell) must not overwrite the restored state.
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
    fun openNavigatesAcrossEverySettingsPage() {
        requireNative()
        SettingsNavController().use { nav ->
            // Remember a profile first so even `api_profile` is a legal bare
            // `open` target (otherwise Rust repairs it to `api_profiles`).
            assertNotNull(nav.openProfile("p0"))
            for (page in SettingsPage.entries) {
                val next = nav.open(page)
                assertNotNull("open(${page.wire}) must be accepted by Rust", next)
                assertEquals(page, nav.page)
                assertEquals(page.wire, nav.state.page)
                assertEquals(page.wire, next?.page)
                assertEquals("open must keep the remembered profile", "p0", nav.editingProfileId)
                assertEquals("open must not bump serviceVisit", 0, nav.serviceVisit)
                assertEquals(
                    """{"page":"${page.wire}","editingProfileId":"p0","serviceVisit":0}""",
                    nav.saveJson(),
                )
                assertEquals(next, nav.state)
            }
        }
    }

    @Test
    fun backFromEveryPageFollowsKotlinParentTable() {
        requireNative()
        SettingsNavController().use { nav ->
            assertNotNull(nav.openProfile("p0"))
            assertNotNull(nav.openService(SettingsPage.SEARCH_API))
            for (page in SettingsPage.entries) {
                assertEquals(page, nav.open(page)?.let { nav.page })
                val next = nav.back()
                val expectedParent = page.parent ?: SettingsPage.ROOT
                assertNotNull("back from ${page.wire} must be accepted", next)
                assertEquals(
                    "Rust parent table must match Kotlin SettingsPage.parent for ${page.wire}",
                    expectedParent,
                    nav.page,
                )
                assertEquals(expectedParent.wire, nav.state.page)
                assertEquals(expectedParent, next?.let { SettingsPage.fromWire(it.page) })
                // The old code never cleared editingProfileId or decremented
                // serviceVisit on back.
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
    fun openProfileSetsEditingProfileAndEntersEditor() {
        requireNative()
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

            // Leaving the editor keeps the remembered id; the profile editor is
            // re-entered with the same profile via a bare open or a new id via
            // openProfile.
            nav.open(SettingsPage.COT_STYLE)
            assertEquals(SettingsPage.COT_STYLE, nav.page)
            assertEquals("p-1", nav.editingProfileId)
            nav.open(SettingsPage.API_PROFILE)
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            assertEquals("p-1", nav.editingProfileId)

            // A new profile replaces the remembered id (and jumps to the editor).
            nav.open(SettingsPage.ABOUT)
            val replaced = nav.openProfile("p-2")
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            assertEquals("p-2", nav.editingProfileId)
            assertEquals("p-2", replaced?.editingProfileId)
            assertEquals(
                """{"page":"api_profile","editingProfileId":"p-2","serviceVisit":0}""",
                nav.saveJson(),
            )

            // Non-blank ids are stored verbatim (not trimmed), like the old
            // `editingProfileId = profile.id`.
            nav.openProfile(" p-2 ")
            assertEquals(" p-2 ", nav.editingProfileId)
            assertEquals(" p-2 ", nav.state.editingProfileId)
        }
    }

    @Test
    fun openProfileWithBlankIdIsIgnored() {
        requireNative()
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
    fun openApiProfileWithoutRememberedProfileFallsBackToProfileList() {
        requireNative()
        SettingsNavController().use { nav ->
            // A bare open of api_profile without any remembered id normalizes
            // to its parent (the profile list), never a profile editor with no
            // profile.
            val next = nav.open(SettingsPage.API_PROFILE)
            assertNotNull(next)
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
    fun openServiceBumpsVisitEveryTime() {
        requireNative()
        SettingsNavController().use { nav ->
            assertNotNull(nav.openService(SettingsPage.SEARCH_API))
            assertEquals(SettingsPage.SEARCH_API, nav.page)
            assertEquals(1, nav.serviceVisit)
            assertEquals(
                """{"page":"search_api","editingProfileId":null,"serviceVisit":1}""",
                nav.saveJson(),
            )

            // Re-opening the same service page is a fresh visit (old
            // `serviceVisit++; page = target`).
            nav.openService(SettingsPage.SEARCH_API)
            assertEquals(SettingsPage.SEARCH_API, nav.page)
            assertEquals(2, nav.serviceVisit)

            nav.openService(SettingsPage.FILES_API)
            assertEquals(3, nav.serviceVisit)
            assertEquals(SettingsPage.FILES_API, nav.page)

            nav.openService(SettingsPage.IMAGE_API)
            assertEquals(4, nav.serviceVisit)
            assertEquals(SettingsPage.IMAGE_API, nav.page)

            // Back to the list keeps the counter; re-opening bumps it again.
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
    fun plainOpenDoesNotBumpServiceVisit() {
        requireNative()
        SettingsNavController().use { nav ->
            nav.open(SettingsPage.SEARCH_API)
            assertEquals(SettingsPage.SEARCH_API, nav.page)
            assertEquals(0, nav.serviceVisit)
            nav.back()
            assertEquals(SettingsPage.API_PROFILES, nav.page)
            assertEquals(0, nav.serviceVisit)
            nav.open(SettingsPage.IMAGE_API)
            assertEquals(0, nav.serviceVisit)

            // Only openService counts, even when used on a non-service page
            // (Rust accepts any valid page for openService).
            nav.openService(SettingsPage.COT_STYLE)
            assertEquals(SettingsPage.COT_STYLE, nav.page)
            assertEquals(1, nav.serviceVisit)
            nav.open(SettingsPage.ABOUT)
            assertEquals(SettingsPage.ABOUT, nav.page)
            assertEquals("plain open must keep the counter", 1, nav.serviceVisit)
        }
    }

    @Test
    fun backWalksParentsAndKeepsRememberedValues() {
        requireNative()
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
    fun backFromProfileKeepsEditingIdAndStopsAtRoot() {
        requireNative()
        SettingsNavController().use { nav ->
            nav.openProfile("p1")
            assertEquals(SettingsPage.API_PROFILE, nav.page)
            val list = nav.back()
            assertNotNull(list)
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
    fun rememberedProfileSurvivesUnrelatedPages() {
        requireNative()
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
    fun restoreContinuesFromTheSavedSnapshot() {
        requireNative()
        val first = SettingsNavController()
        first.openProfile("p-1")
        first.openService(SettingsPage.FILES_API)
        val saved = first.saveJson()
        assertEquals(
            """{"page":"files_api","editingProfileId":"p-1","serviceVisit":1}""",
            saved,
        )
        first.close()
        // After close, saveJson still re-encodes the last published state so a
        // save during disposal remains valid.
        assertEquals(saved, first.saveJson())

        SettingsNavController.restore(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
            assertEquals(SettingsPage.FILES_API, restored.page)
            assertEquals("p-1", restored.editingProfileId)
            assertEquals(1, restored.serviceVisit)
            // A restored handle is a live state machine, not a frozen snapshot.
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
        // `restore(null)` starts from the Rust default.
        SettingsNavController.restore(null).use { fresh ->
            assertEquals(SettingsPage.ROOT, fresh.page)
            assertEquals(DEFAULT_JSON, fresh.saveJson())
        }
    }

    @Test
    fun restoreFallsBackToRootOnCorruptOrUnknownSavedState() {
        requireNative()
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
        // initialPage: only a *fresh* controller consumes the deep-link seed.
        SettingsNavController(restoreJson = "not json", initialPage = SettingsPage.IMAGE_API).use { nav ->
            assertEquals(SettingsPage.ROOT, nav.page)
            assertEquals(DEFAULT_JSON, nav.saveJson())
        }
        // Well-typed but inconsistent snapshots are repaired like Rust:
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
        val nav = SettingsNavController(initialPage = SettingsPage.API_PROFILES)
        nav.openProfile("p-1")
        nav.openService(SettingsPage.SEARCH_API)
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        // `Saver.save` is a member extension on `SaverScope`, so both receivers
        // must be implicit: `with(saver) { with(scope) { save(nav) } }`.
        val saved = with(SettingsNavController.saver) { with(saverScope) { save(nav) } }
        assertNotNull("Saver must save the Rust snapshot", saved)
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
            // It is a real live handle: back + a fresh visit still work, which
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
