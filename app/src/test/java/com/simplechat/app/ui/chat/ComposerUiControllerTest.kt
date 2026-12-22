package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust composer UI state
 * machine (`chat_ui::composer_ui`).
 *
 * The DTO/wire tests run everywhere. The controller tests exercise the real
 * `android-bridge` JNI library and therefore only run where NativeCore is
 * enabled (`:android-app`, RUST_ENABLED=true); the legacy `:app` module skips
 * them via JUnit assumptions.
 */
class ComposerUiControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in `crates/chat-ui/src/composer_ui.rs`
        // (`default_state_json_is_locked`, `full_state_json_is_camel_case_and_snake_case_enums`).
        const val DEFAULT_JSON =
            """{"conversationKey":"","panel":"none","composerExpanded":false,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"""

        const val IMAGE_JSON =
            """{"conversationKey":"conv-1","panel":"image_models","composerExpanded":false,"imageMode":true,"imageAspectRatio":"16:9","pickedImageModel":"gpt-image-1"}"""

        const val EXPANDED_JSON =
            """{"conversationKey":"conv-1","panel":"none","composerExpanded":true,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"""
    }

    private fun requireNative() {
        assumeTrue("NativeCore.enabled=false in this module; native composer UI tests need RUST_ENABLED=true", NativeCore.enabled)
    }

    // ── DTO ↔ Rust wire contract (pure Kotlin, no native library) ────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = ComposerUiStateDto()
        assertEquals("", dto.conversationKey)
        assertEquals(ComposerPanelDto.None, dto.panel)
        assertFalse(dto.composerExpanded)
        assertFalse(dto.imageMode)
        assertNull(dto.imageAspectRatio)
        assertNull(dto.pickedImageModel)

        assertEquals(DEFAULT_JSON, ComposerUiJson.encodeToString(ComposerUiStateDto.serializer(), dto))
        assertEquals(dto, ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), DEFAULT_JSON))
    }

    @Test
    fun panelWireNamesMatchRustSerdeNames() {
        assertEquals(
            listOf("none", "thinking", "stats", "settings", "attach", "image_models", "image_ratios"),
            ComposerPanelDto.entries.map { it.wire },
        )
        for (panel in ComposerPanelDto.entries) {
            assertEquals("\"${panel.wire}\"", ComposerUiJson.encodeToString(ComposerPanelDto.serializer(), panel))
            assertEquals(
                panel,
                ComposerUiJson.decodeFromString(ComposerPanelDto.serializer(), "\"${panel.wire}\""),
            )
        }
    }

    @Test
    fun dtoDecodesRustImageSnapshotExactly() {
        val state = ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), IMAGE_JSON)
        assertEquals("conv-1", state.conversationKey)
        assertEquals(ComposerPanelDto.ImageModels, state.panel)
        assertFalse(state.composerExpanded)
        assertTrue(state.imageMode)
        assertEquals("16:9", state.imageAspectRatio)
        assertEquals("gpt-image-1", state.pickedImageModel)
        assertEquals(IMAGE_JSON, ComposerUiJson.encodeToString(ComposerUiStateDto.serializer(), state))
    }

    @Test
    fun dtoDecodesExpandedSnapshotAndUnknownFutureFields() {
        val state = ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), EXPANDED_JSON)
        assertEquals("conv-1", state.conversationKey)
        assertEquals(ComposerPanelDto.None, state.panel)
        assertTrue(state.composerExpanded)
        assertFalse(state.imageMode)
        assertNull(state.imageAspectRatio)
        assertNull(state.pickedImageModel)
        assertEquals(EXPANDED_JSON, ComposerUiJson.encodeToString(ComposerUiStateDto.serializer(), state))

        // A newer Rust may add fields; an older Kotlin layer must still read it.
        val future = EXPANDED_JSON.replaceFirst("{", """{"futureField":{"nested":true},""")
        val decoded = ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), future)
        assertEquals(state, decoded)
    }

    @Test
    fun panelDtoMapsBothWaysToComposeInputPanelState() {
        assertEquals(
            listOf(
                InputPanelState.NONE,
                InputPanelState.THINKING,
                InputPanelState.STATS,
                InputPanelState.SETTINGS,
                InputPanelState.ATTACH,
                InputPanelState.IMAGE_MODELS,
                InputPanelState.IMAGE_RATIOS,
            ),
            ComposerPanelDto.entries.map { it.toInputPanelState() },
        )
        for (panel in InputPanelState.entries) {
            assertEquals(panel, panel.toComposerPanelDto().toInputPanelState())
        }
        for (panel in ComposerPanelDto.entries) {
            assertEquals(panel, panel.toInputPanelState().toComposerPanelDto())
        }
        // Explicit spot checks so a reordering of the two enums cannot silently
        // map, for example, image_models to IMAGE_RATIOS.
        assertEquals(InputPanelState.IMAGE_MODELS, ComposerPanelDto.ImageModels.toInputPanelState())
        assertEquals(InputPanelState.IMAGE_RATIOS, ComposerPanelDto.ImageRatios.toInputPanelState())
        assertEquals(ComposerPanelDto.Settings, InputPanelState.SETTINGS.toComposerPanelDto())
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefaultAndNativeSnapshotMatchesDto() {
        requireNative()
        ComposerUiController().use { composer ->
            assertEquals(ComposerUiStateDto(), composer.state)
            assertEquals(DEFAULT_JSON, composer.saveJson())
            assertFalse(composer.closed)
        }
    }

    @Test
    fun openPanelTogglesSamePanelClosesAndAlwaysCollapsesExpandedComposer() {
        requireNative()
        ComposerUiController().use { composer ->
            // Open each tool panel; the result does not depend on the GPT style.
            for (panel in listOf(
                ComposerPanelDto.Thinking,
                ComposerPanelDto.Stats,
                ComposerPanelDto.Settings,
                ComposerPanelDto.Attach,
            )) {
                assertNotNull(composer.openPanel(panel, gpt = false))
                assertEquals(panel, composer.state.panel)
                assertFalse(composer.state.composerExpanded)

                // Same panel again: toggled closed.
                composer.openPanel(panel, gpt = true)
                assertEquals(ComposerPanelDto.None, composer.state.panel)
                assertEquals(ComposerUiStateDto(), composer.state)
            }

            // Direct switch replaces the current panel.
            composer.openPanel(ComposerPanelDto.Thinking, gpt = true)
            composer.openPanel(ComposerPanelDto.Attach, gpt = true)
            assertEquals(ComposerPanelDto.Attach, composer.state.panel)

            // Opening a panel while expanded collapses the composer and closes
            // any previously open panel.
            composer.closePanel()
            composer.setExpanded(true)
            assertTrue(composer.state.composerExpanded)
            composer.openPanel(ComposerPanelDto.Stats, gpt = true)
            assertFalse(composer.state.composerExpanded)
            assertEquals(ComposerPanelDto.Stats, composer.state.panel)

            // gpt only affects back, never the open/toggle result.
            composer.closePanel()
            composer.openPanel(ComposerPanelDto.Settings, gpt = false)
            val plain = composer.state
            composer.closePanel()
            composer.openPanel(ComposerPanelDto.Settings, gpt = true)
            assertEquals(plain, composer.state)

            // closePanel only closes the panel.
            composer.closePanel()
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            assertEquals(plain.copy(panel = ComposerPanelDto.None), composer.state)
        }
    }

    @Test
    fun imagePanelsOpenOnlyInImageModeAndClosingLeavesImageMode() {
        requireNative()
        ComposerUiController().use { composer ->
            // Outside image mode the image-only panels are not reachable through
            // the UI; a raw open is repaired to "no panel".
            for (panel in listOf(ComposerPanelDto.ImageModels, ComposerPanelDto.ImageRatios)) {
                assertNotNull(composer.openPanel(panel, gpt = false))
                assertEquals(ComposerPanelDto.None, composer.state.panel)
                assertFalse(composer.state.imageMode)
                assertEquals(DEFAULT_JSON, composer.saveJson())
            }

            composer.setImageMode(true)
            assertTrue(composer.state.imageMode)

            composer.openPanel(ComposerPanelDto.ImageModels, gpt = false)
            assertEquals(ComposerPanelDto.ImageModels, composer.state.panel)
            composer.openPanel(ComposerPanelDto.ImageModels, gpt = false)
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            assertTrue("toggling the picker closed must not leave image mode", composer.state.imageMode)

            composer.openPanel(ComposerPanelDto.ImageRatios, gpt = false)
            assertEquals(ComposerPanelDto.ImageRatios, composer.state.panel)
            // Leaving image mode closes the image-only panel.
            composer.setImageMode(false)
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            assertFalse(composer.state.imageMode)

            // Image mode and the expanded composer are independent.
            composer.setExpanded(true)
            composer.setImageMode(true)
            assertTrue(composer.state.composerExpanded && composer.state.imageMode)
            composer.openPanel(ComposerPanelDto.ImageModels, gpt = false)
            assertFalse(composer.state.composerExpanded)
            assertEquals(ComposerPanelDto.ImageModels, composer.state.panel)
        }
    }

    @Test
    fun backPanelMatchesGptToolAndPlainReturnSemantics() {
        requireNative()
        ComposerUiController().use { composer ->
            // THINKING / STATS / SETTINGS: gpt=true goes to ATTACH, then NONE.
            for (panel in listOf(
                ComposerPanelDto.Thinking,
                ComposerPanelDto.Stats,
                ComposerPanelDto.Settings,
            )) {
                composer.openPanel(panel, gpt = true)
                composer.backPanel(gpt = true)
                assertEquals("GPT back from $panel lands on attach", ComposerPanelDto.Attach, composer.state.panel)
                composer.backPanel(gpt = true)
                assertEquals(ComposerPanelDto.None, composer.state.panel)
                assertEquals(ComposerUiStateDto(), composer.state)

                // Without GPT tool style the same panel goes straight to none.
                composer.openPanel(panel, gpt = false)
                composer.backPanel(gpt = false)
                assertEquals(ComposerPanelDto.None, composer.state.panel)
                assertEquals(ComposerUiStateDto(), composer.state)
            }

            // ATTACH is the GPT root: back always closes it.
            composer.openPanel(ComposerPanelDto.Attach, gpt = true)
            composer.backPanel(gpt = true)
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            composer.openPanel(ComposerPanelDto.Attach, gpt = false)
            composer.backPanel(gpt = true)
            assertEquals(ComposerPanelDto.None, composer.state.panel)

            // Back when no panel is open is a no-op in both styles.
            val base = composer.state
            assertNotNull(composer.backPanel(gpt = true))
            assertEquals(base, composer.state)
            assertNotNull(composer.backPanel(gpt = false))
            assertEquals(base, composer.state)
        }
    }

    @Test
    fun backFromImagePanelClosesPanelButKeepsImageModeAndSelections() {
        requireNative()
        ComposerUiController().use { composer ->
            composer.switchConversation("conv-1")
            composer.setImageMode(true)
            composer.setImageAspectRatio("3:2")
            composer.setPickedImageModel("img-1")
            composer.openPanel(ComposerPanelDto.ImageRatios, gpt = false)

            // Even though the UI never sends gpt=true here (image mode disables
            // the GPT tool style), back must not jump to Attach from an image panel.
            for (gpt in listOf(false, true)) {
                composer.openPanel(ComposerPanelDto.ImageRatios, gpt = false)
                composer.backPanel(gpt = gpt)
                assertEquals(ComposerPanelDto.None, composer.state.panel)
                assertTrue("back from an image panel stays in image mode", composer.state.imageMode)
                assertEquals("3:2", composer.state.imageAspectRatio)
                assertEquals("img-1", composer.state.pickedImageModel)
            }
        }
    }

    @Test
    fun rustBackPanelFollowsTheDocumentedTransitionTable() {
        requireNative()
        // Rust is the single owner of panel back transitions (BackHandler and
        // the GPT back-row visibility both derive from its snapshot); this table
        // is the contract locked independently for every panel and tool style.
        for (panel in InputPanelState.entries) {
            for (gpt in listOf(false, true)) {
                ComposerUiController().use { composer ->
                    if (panel == InputPanelState.IMAGE_MODELS || panel == InputPanelState.IMAGE_RATIOS) {
                        composer.setImageMode(true)
                    }
                    composer.openPanel(panel.toComposerPanelDto(), gpt)
                    assertEquals("setup for $panel gpt=$gpt", panel, composer.state.panel.toInputPanelState())
                    composer.backPanel(gpt)
                    assertEquals(
                        "back from $panel with gpt=$gpt",
                        when (panel) {
                            InputPanelState.THINKING, InputPanelState.STATS, InputPanelState.SETTINGS ->
                                if (gpt) InputPanelState.ATTACH else InputPanelState.NONE
                            else -> InputPanelState.NONE
                        },
                        composer.state.panel.toInputPanelState(),
                    )
                }
            }
        }
    }

    @Test
    fun expandedComposerTogglesAndClosesOpenPanels() {
        requireNative()
        ComposerUiController().use { composer ->
            // setExpanded / toggleExpanded round-trip.
            composer.setExpanded(true)
            assertTrue(composer.state.composerExpanded)
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            composer.setExpanded(true) // idempotent
            assertTrue(composer.state.composerExpanded)
            composer.setExpanded(false)
            assertFalse(composer.state.composerExpanded)
            assertEquals(DEFAULT_JSON, composer.saveJson())

            composer.toggleExpanded()
            assertTrue(composer.state.composerExpanded)
            composer.toggleExpanded()
            assertFalse(composer.state.composerExpanded)
            assertEquals(DEFAULT_JSON, composer.saveJson())

            // Expanding closes a plain tool panel.
            composer.openPanel(ComposerPanelDto.Thinking, gpt = false)
            composer.setExpanded(true)
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            assertTrue(composer.state.composerExpanded)

            // Toggle from a panel closes the panel and raises the composer, just
            // like `panel = NONE; composerExpanded = !composerExpanded` did.
            composer.setExpanded(false)
            composer.openPanel(ComposerPanelDto.Attach, gpt = true)
            composer.toggleExpanded()
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            assertTrue(composer.state.composerExpanded)

            // Expanding an image panel closes it but keeps image mode.
            composer.setExpanded(false)
            composer.setImageMode(true)
            composer.openPanel(ComposerPanelDto.ImageModels, gpt = false)
            composer.toggleExpanded()
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            assertTrue(composer.state.composerExpanded)
            assertTrue(composer.state.imageMode)
        }
    }

    @Test
    fun imageSelectionsPersistAcrossImageModeAndResetOnConversationSwitch() {
        requireNative()
        ComposerUiController().use { composer ->
            composer.switchConversation("conv-1")
            composer.setImageMode(true)
            composer.setImageAspectRatio("16:9")
            composer.setPickedImageModel("img-1")
            assertEquals("16:9", composer.state.imageAspectRatio)
            assertEquals("img-1", composer.state.pickedImageModel)

            // Leaving image mode keeps the selections (the old rememberSaveable
            // values did too); re-entering sees them again.
            composer.setImageMode(false)
            assertFalse(composer.state.imageMode)
            assertEquals("16:9", composer.state.imageAspectRatio)
            assertEquals("img-1", composer.state.pickedImageModel)
            composer.setImageMode(true)
            assertEquals("16:9", composer.state.imageAspectRatio)
            assertEquals("img-1", composer.state.pickedImageModel)

            // Selections are independent; null clears one, empty maps to null.
            composer.setImageAspectRatio(null)
            assertNull(composer.state.imageAspectRatio)
            assertEquals("img-1", composer.state.pickedImageModel)
            composer.setImageAspectRatio("1:1")
            composer.setPickedImageModel("")
            assertEquals("1:1", composer.state.imageAspectRatio)
            assertNull("empty model id means first catalog model", composer.state.pickedImageModel)
            composer.setImageAspectRatio("")
            assertNull("empty ratio means provider default", composer.state.imageAspectRatio)
            composer.setPickedImageModel("img-2")
            assertEquals("img-2", composer.state.pickedImageModel)

            // A real conversation switch resets panel, expansion, image mode and
            // both selections, and records the new key.
            composer.openPanel(ComposerPanelDto.ImageRatios, gpt = false)
            composer.setImageAspectRatio("4:3")
            val switched = composer.switchConversation("conv-2")
            assertEquals(
                ComposerUiStateDto(conversationKey = "conv-2"),
                switched,
            )
            assertEquals(
                """{"conversationKey":"conv-2","panel":"none","composerExpanded":false,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}""",
                composer.saveJson(),
            )
        }
    }

    @Test
    fun switchConversationIsIdempotentForTheSameKeyAndClearsExpandedStateForANewKey() {
        requireNative()
        ComposerUiController().use { composer ->
            // First event for the initial (empty) key is a no-op; a real key
            // resets from the default snapshot.
            composer.switchConversation("")
            assertEquals(DEFAULT_JSON, composer.saveJson())
            composer.switchConversation("conv-1")

            composer.setExpanded(true)
            composer.setImageMode(true)
            composer.setImageAspectRatio("9:16")
            composer.setPickedImageModel("img-9")
            val dirty = composer.state
            assertTrue(dirty.composerExpanded && dirty.imageMode)

            // Same key: nothing is cleared (re-entering ChatScreen keeps the snapshot).
            composer.switchConversation("conv-1")
            assertEquals(dirty, composer.state)
            assertEquals(dirty, composer.saveJson().let {
                ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), it)
            })

            // Different key: everything resets, including the raised composer.
            composer.switchConversation("conv-2")
            assertEquals(
                ComposerUiStateDto(conversationKey = "conv-2"),
                composer.state,
            )

            // Switching to the empty (new-chat) key resets the same way.
            composer.openPanel(ComposerPanelDto.Attach, gpt = true)
            composer.switchConversation("")
            assertEquals(ComposerUiStateDto(), composer.state)

            // Idempotent repeat of the new key.
            composer.openPanel(ComposerPanelDto.Stats, gpt = false)
            val stats = composer.state
            composer.switchConversation("")
            assertEquals(stats, composer.state)
        }
    }

    @Test
    fun rawDispatchAcceptsRustWireEventsAndRejectsInvalidOnes() {
        requireNative()
        ComposerUiController().use { composer ->
            val opened = composer.dispatch("""{"type":"openPanel","panel":"thinking","gpt":true}""")
            assertNotNull(opened)
            assertEquals(ComposerPanelDto.Thinking, composer.state.panel)

            val expanded = composer.dispatch("""{"type":"setExpanded","value":true}""")
            assertNotNull(expanded)
            assertTrue(composer.state.composerExpanded)
            assertEquals(ComposerPanelDto.None, composer.state.panel)

            val image = composer.dispatch("""{"type":"setImageMode","value":true}""")
            assertNotNull(image)
            assertTrue(composer.state.imageMode)

            val selected = composer.dispatch("""{"type":"setPickedImageModel","value":"img-1"}""")
            assertEquals("img-1", selected?.pickedImageModel)

            val before = composer.state
            val beforeJson = composer.saveJson()
            for (bad in listOf(
                "",
                "not json",
                "{}",
                "[]",
                """{"type":"explode"}""",
                """{"type":"openPanel"}""",
                """{"type":"openPanel","panel":"thinking"}""", // missing gpt
                """{"type":"openPanel","panel":"imageModels","gpt":false}""", // wrong dialect
                """{"type":"openPanel","panel":"nowhere","gpt":false}""",
                """{"type":"openPanel","panel":"thinking","gpt":"yes"}""",
                """{"type":"open_panel","panel":"thinking","gpt":true}""",
                """{"type":"backPanel"}""",
                """{"type":"switchConversation"}""",
                """{"type":"setExpanded","value":1}""",
                """{"type":"setImageMode","value":"yes"}""",
                """{"type":"setImageAspectRatio","value":16}""",
                """{"type":"setPickedImageModel","value":7}""",
            )) {
                assertNull("event must be rejected: $bad", composer.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, composer.state)
                assertEquals("rejected event must not change native state: $bad", beforeJson, composer.saveJson())
            }

            // An omitted optional value is accepted as "clear" and matches the
            // explicit null the controller sends.
            composer.dispatch("""{"type":"setImageAspectRatio","value":"16:9"}""")
            val omitted = composer.dispatch("""{"type":"setImageAspectRatio"}""")
            assertNotNull(omitted)
            assertNull(composer.state.imageAspectRatio)
        }
    }

    @Test
    fun restoreRoundTripsThroughSaveJsonAndConstructor() {
        requireNative()
        val saved = ComposerUiController().use { original ->
            original.switchConversation("conv-1")
            original.setImageMode(true)
            original.setImageAspectRatio("16:9")
            original.setPickedImageModel("gpt-image-1")
            original.openPanel(ComposerPanelDto.ImageModels, gpt = false)
            val json = original.saveJson()
            assertEquals(IMAGE_JSON, json)
            json
        }

        // Companion factory.
        ComposerUiController.restore(saved).use { restored ->
            assertEquals("conv-1", restored.state.conversationKey)
            assertEquals(ComposerPanelDto.ImageModels, restored.state.panel)
            assertTrue(restored.state.imageMode)
            assertEquals("16:9", restored.state.imageAspectRatio)
            assertEquals("gpt-image-1", restored.state.pickedImageModel)
            assertEquals(saved, restored.saveJson())
        }
        // Primary constructor.
        ComposerUiController(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
        }
        // Restoring from the saved JSON is a fresh, independent state machine.
        ComposerUiController.restore(saved).use { restored ->
            restored.setImageMode(false)
            assertEquals(ComposerPanelDto.None, restored.state.panel)
            assertFalse(restored.state.imageMode)
            assertEquals(saved, ComposerUiController.restore(saved).use { it.saveJson() })
        }
    }

    @Test
    fun corruptOrMissingRestoreFallsBackToRustDefaults() {
        requireNative()
        for (bad in listOf(
            null,
            "",
            "   ",
            "not json",
            "{",
            "[]",
            "null",
            """{"panel":"nowhere"}""",
            """{"imageMode":"yes"}""",
            """{"panel":"image_models","imageMode":false}""", // valid JSON, repaired to default panel
        )) {
            ComposerUiController.restore(bad).use { composer ->
                assertNotNull("restore must always produce a usable controller: $bad", composer)
                assertEquals(ComposerUiStateDto(), composer.state)
                assertEquals(DEFAULT_JSON, composer.saveJson())
            }
        }
    }

    @Test
    fun inconsistentRestoreIsNormalizedByRust() {
        requireNative()
        // Expanded composer + open panel: the panel wins and expanded is cleared.
        ComposerUiController.restore(
            """{"conversationKey":"conv-1","panel":"stats","composerExpanded":true}""",
        ).use { composer ->
            assertEquals("conv-1", composer.state.conversationKey)
            assertEquals(ComposerPanelDto.Stats, composer.state.panel)
            assertFalse(composer.state.composerExpanded)
        }

        // Image-only panel without image mode is closed; a valid raised composer
        // is preserved when the only problem was the panel.
        ComposerUiController.restore(
            """{"panel":"image_models","imageMode":false,"composerExpanded":true}""",
        ).use { composer ->
            assertEquals(ComposerPanelDto.None, composer.state.panel)
            assertTrue(composer.state.composerExpanded)
            assertFalse(composer.state.imageMode)
        }

        // Empty selection strings restore as "no selection"; image mode stays.
        ComposerUiController.restore(
            """{"imageMode":true,"panel":"image_ratios","imageAspectRatio":"","pickedImageModel":""}""",
        ).use { composer ->
            assertTrue(composer.state.imageMode)
            assertEquals(ComposerPanelDto.ImageRatios, composer.state.panel)
            assertNull(composer.state.imageAspectRatio)
            assertNull(composer.state.pickedImageModel)
        }

        // A snapshot missing fields still restores the values that are present.
        ComposerUiController.restore("""{"conversationKey":"conv-9"}""").use { composer ->
            assertEquals(ComposerUiStateDto(conversationKey = "conv-9"), composer.state)
            assertEquals(
                """{"conversationKey":"conv-9","panel":"none","composerExpanded":false,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}""",
                composer.saveJson(),
            )
        }
    }

    @Test
    fun closeIsIdempotentAndRejectsLaterDispatchesWithoutLosingLastState() {
        requireNative()
        val composer = ComposerUiController()
        composer.switchConversation("conv-7")
        composer.openPanel(ComposerPanelDto.Settings, gpt = false)
        val before = composer.state
        val beforeJson = composer.saveJson()

        composer.close()
        assertTrue(composer.closed)
        assertNull("dispatch after close must be rejected", composer.dispatch("""{"type":"closePanel"}"""))
        assertNull("semantic calls after close must be rejected", composer.closePanel())
        assertNull(composer.setExpanded(true))
        assertNull(composer.switchConversation("conv-8"))
        assertEquals("state stays readable after close", before, composer.state)
        assertEquals("saveJson after close re-encodes the last state", beforeJson, composer.saveJson())
        assertEquals(before, ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), composer.saveJson()))

        composer.close() // repeated close is safe
        composer.close()
        assertTrue(composer.closed)
        assertNull(composer.toggleExpanded())
        assertEquals(before, composer.state)
    }

    @Test
    fun controllersOwnIndependentNativeHandles() {
        requireNative()
        ComposerUiController().use { first ->
            ComposerUiController().use { second ->
                first.switchConversation("conv-a")
                first.openPanel(ComposerPanelDto.Thinking, gpt = true)
                assertEquals("conv-a", first.state.conversationKey)
                assertEquals(ComposerPanelDto.Thinking, first.state.panel)
                assertEquals(ComposerUiStateDto(), second.state)

                second.setImageMode(true)
                second.setImageAspectRatio("1:1")
                first.setExpanded(true)
                assertTrue(second.state.imageMode)
                assertEquals("1:1", second.state.imageAspectRatio)
                assertTrue(first.state.composerExpanded)
                assertEquals(ComposerPanelDto.None, first.state.panel)
                assertFalse(first.state.imageMode)
                assertNull(first.state.imageAspectRatio)

                // Closing one must not invalidate the other's handle.
                first.close()
                second.openPanel(ComposerPanelDto.ImageRatios, gpt = false)
                assertEquals(ComposerPanelDto.ImageRatios, second.state.panel)
                assertEquals("conv-a", first.state.conversationKey)
                assertNotEquals(first.state, second.state)
            }
        }
    }
}
