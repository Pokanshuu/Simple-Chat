package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the composer UI state machine
 * (formerly Rust `chat_ui::composer_ui`).
 *
 * Ports all 28 former Rust tests one-for-one, then keeps every original
 * controller test (DTO wire shape, panel mapping, lifecycle, restore, close,
 * independent controllers). No native library is involved.
 */
class ComposerUiControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in the former `crates/chat-ui/src/composer_ui.rs`
        // (`default_state_json_is_locked`, `full_state_json_is_camel_case_and_snake_case_enums`).
        const val DEFAULT_JSON =
            """{"conversationKey":"","panel":"none","composerExpanded":false,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"""

        const val IMAGE_JSON =
            """{"conversationKey":"conv-1","panel":"image_models","composerExpanded":false,"imageMode":true,"imageAspectRatio":"16:9","pickedImageModel":"gpt-image-1"}"""

        const val EXPANDED_JSON =
            """{"conversationKey":"conv-1","panel":"none","composerExpanded":true,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"""
    }

    private fun json(state: ComposerUiStateDto): String =
        ComposerUiJson.encodeToString(ComposerUiStateDto.serializer(), state)

    private fun state(json: String): ComposerUiStateDto =
        checkNotNull(decodeComposerUiState(json)) { "valid state json: $json" }

    private fun event(json: String): ComposerUiEvent =
        checkNotNull(parseComposerUiEvent(json)) { "valid event json: $json" }

    private fun apply(state: ComposerUiStateDto, eventJson: String): ComposerUiStateDto {
        val next = state.apply(event(eventJson))
        assertTrue("invariant broken by $eventJson: $next", next.invariantsHold())
        return next
    }

    private fun applyEvent(state: ComposerUiStateDto, event: ComposerUiEvent): ComposerUiStateDto {
        val next = state.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        return next
    }

    private fun allPanels(): List<ComposerPanelDto> = ComposerPanelDto.entries

    private fun allEvents(): List<ComposerUiEvent> {
        val events = mutableListOf<ComposerUiEvent>(
            ComposerUiEvent.SwitchConversation(""),
            ComposerUiEvent.SwitchConversation("conv-1"),
            ComposerUiEvent.SwitchConversation("conv-2"),
            ComposerUiEvent.ClosePanel,
            ComposerUiEvent.BackPanel(gpt = false),
            ComposerUiEvent.BackPanel(gpt = true),
            ComposerUiEvent.SetExpanded(value = true),
            ComposerUiEvent.SetExpanded(value = false),
            ComposerUiEvent.ToggleExpanded,
            ComposerUiEvent.SetImageMode(value = true),
            ComposerUiEvent.SetImageMode(value = false),
            ComposerUiEvent.SetImageAspectRatio(value = null),
            ComposerUiEvent.SetImageAspectRatio(value = "16:9"),
            ComposerUiEvent.SetImageAspectRatio(value = ""),
            ComposerUiEvent.SetPickedImageModel(value = null),
            ComposerUiEvent.SetPickedImageModel(value = "img-1"),
            ComposerUiEvent.SetPickedImageModel(value = ""),
        )
        for (panel in allPanels()) {
            for (gpt in listOf(false, true)) {
                events += ComposerUiEvent.OpenPanel(panel, gpt)
            }
        }
        return events
    }

    // ── Rust port: composer_ui.rs (28 tests) ─────────────────────────────────

    @Test
    fun defaultStateJsonIsLocked() {
        val default = ComposerUiStateDto()
        assertEquals(DEFAULT_JSON, json(default))
        assertEquals(default, state(DEFAULT_JSON))
        assertEquals("", default.conversationKey)
        assertEquals(ComposerPanelDto.None, default.panel)
        assertFalse(default.composerExpanded)
        assertFalse(default.imageMode)
        assertNull(default.imageAspectRatio)
        assertNull(default.pickedImageModel)
        assertTrue(default.invariantsHold())
    }

    @Test
    fun panelWireNamesAreSnakeCase() {
        val cases = listOf(
            ComposerPanelDto.None to "\"none\"",
            ComposerPanelDto.Thinking to "\"thinking\"",
            ComposerPanelDto.Stats to "\"stats\"",
            ComposerPanelDto.Settings to "\"settings\"",
            ComposerPanelDto.Attach to "\"attach\"",
            ComposerPanelDto.ImageModels to "\"image_models\"",
            ComposerPanelDto.ImageRatios to "\"image_ratios\"",
        )
        for ((panel, expected) in cases) {
            assertEquals(expected, ComposerUiJson.encodeToString(ComposerPanelDto.serializer(), panel))
            assertEquals(
                panel,
                ComposerUiJson.decodeFromString(ComposerPanelDto.serializer(), expected),
            )
        }
        assertFalse(ComposerPanelDto.None.isImageOnly())
        assertFalse(ComposerPanelDto.Thinking.isImageOnly())
        assertFalse(ComposerPanelDto.Stats.isImageOnly())
        assertFalse(ComposerPanelDto.Settings.isImageOnly())
        assertFalse(ComposerPanelDto.Attach.isImageOnly())
        assertTrue(ComposerPanelDto.ImageModels.isImageOnly())
        assertTrue(ComposerPanelDto.ImageRatios.isImageOnly())
    }

    @Test
    fun fullStateJsonIsCamelCaseAndSnakeCaseEnums() {
        val image = ComposerUiStateDto()
            .apply(ComposerUiEvent.SwitchConversation("conv-1"))
            .apply(ComposerUiEvent.SetImageMode(true))
            .apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.ImageModels, gpt = false))
            .apply(ComposerUiEvent.SetImageAspectRatio("16:9"))
            .apply(ComposerUiEvent.SetPickedImageModel("gpt-image-1"))
        assertEquals(
            """{"conversationKey":"conv-1","panel":"image_models","composerExpanded":false,"imageMode":true,"imageAspectRatio":"16:9","pickedImageModel":"gpt-image-1"}""",
            json(image),
        )
        assertEquals(image, state(json(image)))

        val expanded = ComposerUiStateDto()
            .apply(ComposerUiEvent.SwitchConversation("conv-1"))
            .apply(ComposerUiEvent.SetExpanded(true))
        assertEquals(
            """{"conversationKey":"conv-1","panel":"none","composerExpanded":true,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}""",
            json(expanded),
        )
        assertEquals(expanded, state(json(expanded)))
    }

    @Test
    fun eventJsonShapesAreLocked() {
        val cases: List<Pair<ComposerUiEvent, String>> = listOf(
            ComposerUiEvent.SwitchConversation("conv-1") to """{"type":"switchConversation","key":"conv-1"}""",
            ComposerUiEvent.OpenPanel(ComposerPanelDto.Thinking, gpt = true) to
                """{"type":"openPanel","panel":"thinking","gpt":true}""",
            ComposerUiEvent.OpenPanel(ComposerPanelDto.Stats, gpt = false) to
                """{"type":"openPanel","panel":"stats","gpt":false}""",
            ComposerUiEvent.OpenPanel(ComposerPanelDto.Settings, gpt = false) to
                """{"type":"openPanel","panel":"settings","gpt":false}""",
            ComposerUiEvent.OpenPanel(ComposerPanelDto.Attach, gpt = true) to
                """{"type":"openPanel","panel":"attach","gpt":true}""",
            ComposerUiEvent.OpenPanel(ComposerPanelDto.ImageModels, gpt = false) to
                """{"type":"openPanel","panel":"image_models","gpt":false}""",
            ComposerUiEvent.OpenPanel(ComposerPanelDto.ImageRatios, gpt = false) to
                """{"type":"openPanel","panel":"image_ratios","gpt":false}""",
            ComposerUiEvent.OpenPanel(ComposerPanelDto.None, gpt = false) to
                """{"type":"openPanel","panel":"none","gpt":false}""",
            ComposerUiEvent.ClosePanel to """{"type":"closePanel"}""",
            ComposerUiEvent.BackPanel(gpt = true) to """{"type":"backPanel","gpt":true}""",
            ComposerUiEvent.BackPanel(gpt = false) to """{"type":"backPanel","gpt":false}""",
            ComposerUiEvent.SetExpanded(true) to """{"type":"setExpanded","value":true}""",
            ComposerUiEvent.SetExpanded(false) to """{"type":"setExpanded","value":false}""",
            ComposerUiEvent.ToggleExpanded to """{"type":"toggleExpanded"}""",
            ComposerUiEvent.SetImageMode(true) to """{"type":"setImageMode","value":true}""",
            ComposerUiEvent.SetImageMode(false) to """{"type":"setImageMode","value":false}""",
            ComposerUiEvent.SetImageAspectRatio("16:9") to
                """{"type":"setImageAspectRatio","value":"16:9"}""",
            ComposerUiEvent.SetImageAspectRatio(null) to
                """{"type":"setImageAspectRatio","value":null}""",
            ComposerUiEvent.SetPickedImageModel("gpt-image-1") to
                """{"type":"setPickedImageModel","value":"gpt-image-1"}""",
            ComposerUiEvent.SetPickedImageModel(null) to
                """{"type":"setPickedImageModel","value":null}""",
        )
        val base = ComposerUiStateDto(conversationKey = "conv-1", imageMode = true)
        for ((expectedEvent, wire) in cases) {
            assertEquals("decode $wire", expectedEvent, event(wire))
            assertEquals("wire/typed parity for $wire", applyEvent(base, expectedEvent), apply(base, wire))
        }
    }

    @Test
    fun eventDeserializationIsStrictAboutDialect() {
        // Snake_case variant names and camelCase panel names are not accepted.
        assertNull(parseComposerUiEvent("""{"type":"open_panel","panel":"thinking","gpt":true}"""))
        assertNull(parseComposerUiEvent("""{"type":"openPanel","panel":"imageModels","gpt":false}"""))
        // Every field on an event is required, including `gpt` and `key`.
        assertNull(parseComposerUiEvent("""{"type":"openPanel"}"""))
        assertNull(parseComposerUiEvent("""{"type":"openPanel","panel":"thinking"}"""))
        assertNull(parseComposerUiEvent("""{"type":"openPanel","panel":"thinking","gpt":"yes"}"""))
        assertNull(parseComposerUiEvent("""{"type":"openPanel","panel":"thinking","gpt":1}"""))
        assertNull(parseComposerUiEvent("""{"type":"backPanel"}"""))
        assertNull(parseComposerUiEvent("""{"type":"switchConversation"}"""))
        assertNull(parseComposerUiEvent("""{"type":"switchConversation","key":7}"""))
        assertNull(parseComposerUiEvent("""{"type":"switchConversation","key":null}"""))
        // `value` is an Option<String>: an omitted or null value both mean
        // "clear the selection". Explicit null is the shape the controller sends.
        assertEquals(ComposerUiEvent.SetImageAspectRatio(null), event("""{"type":"setImageAspectRatio"}"""))
        assertEquals(ComposerUiEvent.SetPickedImageModel(null), event("""{"type":"setPickedImageModel"}"""))
        assertEquals(ComposerUiEvent.SetImageAspectRatio(null), event("""{"type":"setImageAspectRatio","value":null}"""))
        assertEquals(ComposerUiEvent.SetPickedImageModel(null), event("""{"type":"setPickedImageModel","value":null}"""))
        // Unknown variants and wrong types are rejected.
        assertNull(parseComposerUiEvent("""{"type":"explode"}"""))
        assertNull(parseComposerUiEvent("""{"type":"setExpanded","value":1}"""))
        assertNull(parseComposerUiEvent("""{"type":"setExpanded","value":"true"}"""))
        assertNull(parseComposerUiEvent("""{"type":"setExpanded","value":null}"""))
        assertNull(parseComposerUiEvent("""{"type":"setExpanded"}"""))
        assertNull(parseComposerUiEvent("""{"type":"setImageMode","value":"yes"}"""))
        assertNull(parseComposerUiEvent("""{"type":"setImageMode","value":0}"""))
        assertNull(parseComposerUiEvent("""{"type":"setImageAspectRatio","value":16}"""))
        assertNull(parseComposerUiEvent("""{"type":"setImageAspectRatio","value":true}"""))
        assertNull(parseComposerUiEvent("""{"type":"setImageAspectRatio","value":["16:9"]}"""))
        assertNull(parseComposerUiEvent("""{"type":"setPickedImageModel","value":7}"""))
        assertNull(parseComposerUiEvent("""{"type":"setPickedImageModel","value":false}"""))
        assertNull(parseComposerUiEvent("not json"))
        assertNull(parseComposerUiEvent(""))
        assertNull(parseComposerUiEvent("{}"))
        assertNull(parseComposerUiEvent("[]"))
        assertNull(parseComposerUiEvent("null"))
        // Unit events ignore unknown fields.
        assertEquals(ComposerUiEvent.ClosePanel, event("""{"type":"closePanel","future":1}"""))
        assertEquals(ComposerUiEvent.ToggleExpanded, event("""{"type":"toggleExpanded","future":{"x":1}}"""))
    }

    @Test
    fun switchingConversationResetsPanelExpansionImageModeAndSelections() {
        // Dirty state: image mode + image panel + both selections.
        val dirty = ComposerUiStateDto()
            .apply(ComposerUiEvent.SwitchConversation("conv-1"))
            .apply(ComposerUiEvent.SetImageMode(true))
            .apply(ComposerUiEvent.SetImageAspectRatio("16:9"))
            .apply(ComposerUiEvent.SetPickedImageModel("img-1"))
            .apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.ImageRatios, gpt = false))
        assertEquals(ComposerPanelDto.ImageRatios, dirty.panel)
        assertTrue(dirty.imageMode)
        assertEquals("16:9", dirty.imageAspectRatio)
        assertEquals("img-1", dirty.pickedImageModel)

        val switched = applyEvent(dirty, ComposerUiEvent.SwitchConversation("conv-2"))
        assertEquals(ComposerUiStateDto(conversationKey = "conv-2"), switched)
        assertEquals(ComposerPanelDto.None, switched.panel)
        assertFalse(switched.composerExpanded)
        assertFalse(switched.imageMode)
        assertNull(switched.imageAspectRatio)
        assertNull(switched.pickedImageModel)

        // Same key: nothing is cleared, including the open panel.
        assertEquals(dirty, applyEvent(dirty, ComposerUiEvent.SwitchConversation("conv-1")))

        // A different key also clears a raised composer and a plain tool panel.
        val expanded = state(
            """{"conversationKey":"conv-1","panel":"none","composerExpanded":true,"imageMode":true,"imageAspectRatio":"1:1","pickedImageModel":"img-2"}""",
        )
        assertTrue(expanded.composerExpanded && expanded.imageMode)
        val switchedExpanded = applyEvent(expanded, ComposerUiEvent.SwitchConversation("conv-2"))
        assertFalse(switchedExpanded.composerExpanded)
        assertFalse(switchedExpanded.imageMode)
        assertNull(switchedExpanded.imageAspectRatio)
        assertNull(switchedExpanded.pickedImageModel)

        val toolOpen = state(
            """{"conversationKey":"conv-1","panel":"attach","composerExpanded":false,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}""",
        )
        val switchedEmpty = applyEvent(toolOpen, ComposerUiEvent.SwitchConversation(""))
        assertEquals("", switchedEmpty.conversationKey)
        assertEquals(ComposerPanelDto.None, switchedEmpty.panel)
        // Switching to the already-current key (even the empty new-chat key) is a no-op.
        assertEquals(toolOpen, applyEvent(toolOpen, ComposerUiEvent.SwitchConversation("conv-1")))
    }

    @Test
    fun switchConversationIsIdempotentAndPreservesTheNewKey() {
        val switched = applyEvent(ComposerUiStateDto(), ComposerUiEvent.SwitchConversation("conv-9"))
        val again = applyEvent(switched, ComposerUiEvent.SwitchConversation("conv-9"))
        assertEquals(switched, again)
        assertEquals("conv-9", again.conversationKey)
    }

    @Test
    fun openPanelOpensEachToolPanelAndTogglesTheSamePanelClosed() {
        val base = ComposerUiStateDto()
        val toolPanels = listOf(
            ComposerPanelDto.Thinking,
            ComposerPanelDto.Stats,
            ComposerPanelDto.Settings,
            ComposerPanelDto.Attach,
        )
        for (panel in toolPanels) {
            val opened = applyEvent(base, ComposerUiEvent.OpenPanel(panel, gpt = false))
            assertEquals("open $panel", panel, opened.panel)
            assertFalse(opened.composerExpanded)
            assertFalse(opened.imageMode)

            // Same panel again: toggle closed.
            val closed = applyEvent(opened, ComposerUiEvent.OpenPanel(panel, gpt = false))
            assertEquals("toggle $panel", ComposerPanelDto.None, closed.panel)
            assertEquals(base, closed)

            // Switching directly to another panel replaces the current one.
            val other = if (panel == ComposerPanelDto.Attach) ComposerPanelDto.Thinking else ComposerPanelDto.Attach
            val replaced = applyEvent(opened, ComposerUiEvent.OpenPanel(other, gpt = true))
            assertEquals(other, replaced.panel)
        }
    }

    @Test
    fun openPanelResultIsIndependentOfGptStyle() {
        for (panel in listOf(
            ComposerPanelDto.Thinking,
            ComposerPanelDto.Stats,
            ComposerPanelDto.Settings,
            ComposerPanelDto.Attach,
        )) {
            val plain = applyEvent(ComposerUiStateDto(), ComposerUiEvent.OpenPanel(panel, gpt = false))
            val gpt = applyEvent(ComposerUiStateDto(), ComposerUiEvent.OpenPanel(panel, gpt = true))
            assertEquals("open $panel must not depend on gpt style", plain, gpt)
            assertEquals(panel, plain.panel)
            // Toggling closed is equally style-independent.
            assertEquals(
                applyEvent(plain, ComposerUiEvent.OpenPanel(panel, gpt = true)),
                applyEvent(gpt, ComposerUiEvent.OpenPanel(panel, gpt = false)),
            )
        }
    }

    @Test
    fun openPanelAlwaysCollapsesTheExpandedComposer() {
        val expanded = ComposerUiStateDto().apply(ComposerUiEvent.ToggleExpanded)
        assertTrue(expanded.composerExpanded)
        val opened = applyEvent(expanded, ComposerUiEvent.OpenPanel(ComposerPanelDto.Thinking, gpt = true))
        assertEquals(ComposerPanelDto.Thinking, opened.panel)
        assertFalse(opened.composerExpanded)

        // Asking for the panel that is already open while the composer was
        // expanded is impossible after normalization, but still ends closed.
        val raw = state("""{"panel":"stats","composerExpanded":true,"imageMode":false}""")
        assertFalse("normalize clears expanded when a panel is open", raw.composerExpanded)
        val toggled = applyEvent(raw, ComposerUiEvent.OpenPanel(ComposerPanelDto.Stats, gpt = false))
        assertEquals(ComposerPanelDto.None, toggled.panel)
        assertFalse(toggled.composerExpanded)
    }

    @Test
    fun imagePanelsOpenOnlyInImageMode() {
        val base = ComposerUiStateDto()
        for (panel in listOf(ComposerPanelDto.ImageModels, ComposerPanelDto.ImageRatios)) {
            // Outside image mode the request settles back on none.
            val ignored = applyEvent(base, ComposerUiEvent.OpenPanel(panel, gpt = false))
            assertEquals("image panel $panel requires image mode", base, ignored)

            val image = base.apply(ComposerUiEvent.SetImageMode(true))
            val opened = applyEvent(image, ComposerUiEvent.OpenPanel(panel, gpt = false))
            assertEquals(panel, opened.panel)
            assertTrue(opened.imageMode)
            assertFalse(opened.composerExpanded)

            // Toggling with gpt=true still closes instead of jumping to Attach.
            val toggled = applyEvent(opened, ComposerUiEvent.OpenPanel(panel, gpt = true))
            assertEquals(ComposerPanelDto.None, toggled.panel)
            assertTrue("closing the panel does not leave image mode", toggled.imageMode)
        }
    }

    @Test
    fun openPanelNoneClosesAnyPanelOrIsANoOp() {
        val base = ComposerUiStateDto()
        assertEquals(base, applyEvent(base, ComposerUiEvent.OpenPanel(ComposerPanelDto.None, gpt = false)))
        val opened = base.apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.Attach, gpt = true))
        assertEquals(base, applyEvent(opened, ComposerUiEvent.OpenPanel(ComposerPanelDto.None, gpt = true)))
    }

    @Test
    fun closePanelOnlyTouchesThePanel() {
        val base = ComposerUiStateDto()
            .apply(ComposerUiEvent.SwitchConversation("conv-1"))
            .apply(ComposerUiEvent.SetImageMode(true))
            .apply(ComposerUiEvent.SetImageAspectRatio("1:1"))
            .apply(ComposerUiEvent.SetPickedImageModel("img-1"))
        val withPanel = base.apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.ImageRatios, gpt = false))
        val closed = applyEvent(withPanel, ComposerUiEvent.ClosePanel)
        assertEquals(ComposerPanelDto.None, closed.panel)
        // Image mode and its selections survive closing the panel.
        assertTrue(closed.imageMode)
        assertEquals("1:1", closed.imageAspectRatio)
        assertEquals("img-1", closed.pickedImageModel)
        assertEquals("conv-1", closed.conversationKey)

        // Idempotent and harmless when no panel is open.
        assertEquals(closed, applyEvent(closed, ComposerUiEvent.ClosePanel))
        val expanded = base.apply(ComposerUiEvent.SetExpanded(true))
        assertEquals(
            "ClosePanel must not collapse the expanded composer",
            expanded,
            applyEvent(expanded, ComposerUiEvent.ClosePanel),
        )
    }

    @Test
    fun backPanelRoutesChildToolPanelsToAttachOnlyInGptStyle() {
        for (panel in listOf(
            ComposerPanelDto.Thinking,
            ComposerPanelDto.Stats,
            ComposerPanelDto.Settings,
        )) {
            val open = ComposerUiStateDto().apply(ComposerUiEvent.OpenPanel(panel, gpt = false))
            val gptBack = applyEvent(open, ComposerUiEvent.BackPanel(gpt = true))
            assertEquals("gpt back from $panel", ComposerPanelDto.Attach, gptBack.panel)
            // Root Attach then goes to None, never back to a child.
            val rootBack = applyEvent(gptBack, ComposerUiEvent.BackPanel(gpt = true))
            assertEquals(ComposerPanelDto.None, rootBack.panel)
            assertEquals(ComposerUiStateDto(), rootBack)

            val plainBack = applyEvent(open, ComposerUiEvent.BackPanel(gpt = false))
            assertEquals("plain back from $panel", ComposerPanelDto.None, plainBack.panel)
            assertEquals(ComposerUiStateDto(), plainBack)
        }
    }

    @Test
    fun backPanelAlwaysClosesAttachImageAndNonePanels() {
        // Attach: both styles go to None (it is the GPT root, not a child).
        val attach = ComposerUiStateDto().apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.Attach, gpt = true))
        for (gpt in listOf(false, true)) {
            val back = applyEvent(attach, ComposerUiEvent.BackPanel(gpt))
            assertEquals(ComposerPanelDto.None, back.panel)
            assertEquals(ComposerUiStateDto(), back)
        }

        // Image panels: even gpt=true (which cannot happen in the UI because
        // image mode disables the GPT tool style) never jumps to Attach.
        for (panel in listOf(ComposerPanelDto.ImageModels, ComposerPanelDto.ImageRatios)) {
            val image = ComposerUiStateDto()
                .apply(ComposerUiEvent.SwitchConversation("conv-1"))
                .apply(ComposerUiEvent.SetImageMode(true))
                .apply(ComposerUiEvent.SetImageAspectRatio("3:2"))
                .apply(ComposerUiEvent.SetPickedImageModel("img-1"))
            val open = image.apply(ComposerUiEvent.OpenPanel(panel, gpt = false))
            for (gpt in listOf(false, true)) {
                val back = applyEvent(open, ComposerUiEvent.BackPanel(gpt))
                assertEquals("back from $panel gpt=$gpt", ComposerPanelDto.None, back.panel)
                assertTrue("back from an image panel stays in image mode", back.imageMode)
                assertEquals("3:2", back.imageAspectRatio)
                assertEquals("img-1", back.pickedImageModel)
            }
        }

        // None: no-op in both styles.
        val base = ComposerUiStateDto()
        assertEquals(base, applyEvent(base, ComposerUiEvent.BackPanel(gpt = true)))
        assertEquals(base, applyEvent(base, ComposerUiEvent.BackPanel(gpt = false)))

        // Back never touches a raised composer (it cannot be raised while a
        // panel is open, so only the none case is reachable).
        val expanded = base.apply(ComposerUiEvent.SetExpanded(true))
        assertEquals(
            "BackPanel must not collapse the expanded composer",
            expanded,
            applyEvent(expanded, ComposerUiEvent.BackPanel(gpt = true)),
        )
    }

    @Test
    fun setExpandedAndToggleExpandedFollowTheComposeHandler() {
        val base = ComposerUiStateDto()
        val expanded = applyEvent(base, ComposerUiEvent.SetExpanded(true))
        assertTrue(expanded.composerExpanded)
        assertEquals(ComposerPanelDto.None, expanded.panel)
        // Idempotent true / explicit false.
        assertEquals(expanded, applyEvent(expanded, ComposerUiEvent.SetExpanded(true)))
        val collapsed = applyEvent(expanded, ComposerUiEvent.SetExpanded(false))
        assertEquals(base, collapsed)
        assertEquals(base, applyEvent(base, ComposerUiEvent.SetExpanded(false)))

        // Toggle: false -> true -> false.
        val toggled = applyEvent(base, ComposerUiEvent.ToggleExpanded)
        assertTrue(toggled.composerExpanded)
        assertEquals(expanded, toggled)
        assertEquals(base, applyEvent(toggled, ComposerUiEvent.ToggleExpanded))
    }

    @Test
    fun expandingClosesAnOpenPanel() {
        for (panel in listOf(
            ComposerPanelDto.Thinking,
            ComposerPanelDto.Stats,
            ComposerPanelDto.Settings,
            ComposerPanelDto.Attach,
        )) {
            val open = ComposerUiStateDto().apply(ComposerUiEvent.OpenPanel(panel, gpt = false))
            val expanded = applyEvent(open, ComposerUiEvent.SetExpanded(true))
            assertEquals("SetExpanded closes $panel", ComposerPanelDto.None, expanded.panel)
            assertTrue(expanded.composerExpanded)

            val toggled = applyEvent(open, ComposerUiEvent.ToggleExpanded)
            assertEquals("ToggleExpanded closes $panel", ComposerPanelDto.None, toggled.panel)
            assertTrue(toggled.composerExpanded)
        }

        // An image panel is closed by expanding too, but image mode survives.
        val image = ComposerUiStateDto()
            .apply(ComposerUiEvent.SetImageMode(true))
            .apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.ImageModels, gpt = false))
        val expanded = applyEvent(image, ComposerUiEvent.ToggleExpanded)
        assertEquals(ComposerPanelDto.None, expanded.panel)
        assertTrue(expanded.composerExpanded)
        assertTrue(expanded.imageMode)
    }

    @Test
    fun setImageModeEntersAndLeavesWithoutLosingSelections() {
        val base = ComposerUiStateDto().apply(ComposerUiEvent.SwitchConversation("conv-1"))
        val image = applyEvent(base, ComposerUiEvent.SetImageMode(true))
        assertTrue(image.imageMode)
        assertEquals(ComposerPanelDto.None, image.panel)
        assertNull(image.imageAspectRatio)
        assertNull(image.pickedImageModel)
        assertEquals(image, applyEvent(image, ComposerUiEvent.SetImageMode(true)))

        // Pick a model and ratio, then leave image mode: same as the old UI the
        // selections stay remembered for the next entry into image mode.
        val picked = image
            .apply(ComposerUiEvent.SetImageAspectRatio("16:9"))
            .apply(ComposerUiEvent.SetPickedImageModel("img-1"))
        val left = applyEvent(picked, ComposerUiEvent.SetImageMode(false))
        assertFalse(left.imageMode)
        assertEquals("16:9", left.imageAspectRatio)
        assertEquals("img-1", left.pickedImageModel)
        assertEquals(ComposerPanelDto.None, left.panel)
        assertEquals("conv-1", left.conversationKey)

        // Re-entering keeps them; the conversation switch is what clears them.
        assertEquals(picked, applyEvent(left, ComposerUiEvent.SetImageMode(true)))
        assertEquals(left, applyEvent(left, ComposerUiEvent.SetImageMode(false)))

        // Leaving image mode closes an image-only panel (the old UI could only
        // exit from a closed panel or the cancel button; this keeps the
        // snapshot consistent when a submit happens with a picker open).
        for (panel in listOf(ComposerPanelDto.ImageModels, ComposerPanelDto.ImageRatios)) {
            val open = picked.apply(ComposerUiEvent.OpenPanel(panel, gpt = false))
            val closed = applyEvent(open, ComposerUiEvent.SetImageMode(false))
            assertEquals("leaving image mode closes $panel", ComposerPanelDto.None, closed.panel)
            assertFalse(closed.imageMode)
            assertEquals("16:9", closed.imageAspectRatio)
            assertEquals("img-1", closed.pickedImageModel)
        }
    }

    @Test
    fun setImageModeDoesNotDisturbToolPanelsOrExpansion() {
        // A tool panel can in principle be open in image mode (the message
        // "choose model" entry is reachable while image mode is on). Entering
        // image mode must not silently drop it; only image-only panels are
        // mode-dependent.
        val thinking = ComposerUiStateDto()
            .apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.Thinking, gpt = false))
            .apply(ComposerUiEvent.SetImageMode(true))
        assertEquals(ComposerPanelDto.Thinking, thinking.panel)
        assertTrue(thinking.imageMode)

        // Expanded composer survives entering and leaving image mode.
        val expanded = ComposerUiStateDto()
            .apply(ComposerUiEvent.SetExpanded(true))
            .apply(ComposerUiEvent.SetImageMode(true))
        assertTrue(expanded.composerExpanded && expanded.imageMode)
        val left = applyEvent(expanded, ComposerUiEvent.SetImageMode(false))
        assertEquals(expanded.apply(ComposerUiEvent.SetImageMode(false)), left)
        assertTrue(left.composerExpanded)
    }

    @Test
    fun aspectRatioAndModelAreExplicitIndependentSelections() {
        val base = ComposerUiStateDto().apply(ComposerUiEvent.SetImageMode(true))

        val ratio = applyEvent(base, ComposerUiEvent.SetImageAspectRatio("9:16"))
        assertEquals("9:16", ratio.imageAspectRatio)
        assertNull(ratio.pickedImageModel)
        assertTrue(ratio.imageMode)
        assertEquals(ComposerPanelDto.None, ratio.panel)

        val model = applyEvent(ratio, ComposerUiEvent.SetPickedImageModel("img-2"))
        assertEquals("9:16", model.imageAspectRatio)
        assertEquals("img-2", model.pickedImageModel)

        // Replacing one selection leaves the other alone.
        val replaced = applyEvent(model, ComposerUiEvent.SetImageAspectRatio("1:1"))
        assertEquals("1:1", replaced.imageAspectRatio)
        assertEquals("img-2", replaced.pickedImageModel)

        // Clearing one leaves the other alone; repeating is idempotent.
        val clearedRatio = applyEvent(replaced, ComposerUiEvent.SetImageAspectRatio(null))
        assertNull(clearedRatio.imageAspectRatio)
        assertEquals("img-2", clearedRatio.pickedImageModel)
        assertEquals(clearedRatio, applyEvent(clearedRatio, ComposerUiEvent.SetImageAspectRatio(null)))
        val clearedModel = applyEvent(clearedRatio, ComposerUiEvent.SetPickedImageModel(null))
        assertNull(clearedModel.imageAspectRatio)
        assertNull(clearedModel.pickedImageModel)
        assertEquals(base, clearedModel)
    }

    @Test
    fun emptySelectionStringsNormalizeToNone() {
        val base = ComposerUiStateDto().apply(ComposerUiEvent.SetImageMode(true))
        val withValues = base
            .apply(ComposerUiEvent.SetImageAspectRatio("16:9"))
            .apply(ComposerUiEvent.SetPickedImageModel("img-1"))

        // An empty ratio means "default" (the empty option in the ratio menu).
        val clearedRatio = applyEvent(withValues, ComposerUiEvent.SetImageAspectRatio(""))
        assertNull(clearedRatio.imageAspectRatio)
        assertEquals("img-1", clearedRatio.pickedImageModel)
        assertTrue(clearedRatio.invariantsHold())

        val clearedModel = applyEvent(withValues, ComposerUiEvent.SetPickedImageModel(""))
        assertNull(clearedModel.pickedImageModel)
        assertEquals("16:9", clearedModel.imageAspectRatio)
        assertTrue(clearedModel.invariantsHold())

        // Whitespace is not silently stripped: only the exact empty string is
        // the "default" sentinel.
        val spaced = applyEvent(base, ComposerUiEvent.SetImageAspectRatio(" "))
        assertEquals(" ", spaced.imageAspectRatio)
    }

    @Test
    fun restoreFillsMissingFieldsFromDefault() {
        assertEquals(ComposerUiStateDto(), decodeComposerUiState(""))
        assertEquals(ComposerUiStateDto(), decodeComposerUiState("  \n\t"))

        // Only `panel` is supplied: everything else defaults.
        val stats = state("""{"panel":"stats"}""")
        assertEquals(ComposerPanelDto.Stats, stats.panel)
        assertEquals("", stats.conversationKey)
        assertFalse(stats.composerExpanded)
        assertFalse(stats.imageMode)
        assertNull(stats.imageAspectRatio)
        assertNull(stats.pickedImageModel)

        // A partial image snapshot keeps what is present and defaults the rest.
        val image = state("""{"imageMode":true,"panel":"image_ratios","imageAspectRatio":"1:1"}""")
        assertTrue(image.imageMode)
        assertEquals(ComposerPanelDto.ImageRatios, image.panel)
        assertEquals("1:1", image.imageAspectRatio)
        assertNull(image.pickedImageModel)
        assertTrue(image.invariantsHold())

        val expanded = state("""{"conversationKey":"conv-3","composerExpanded":true}""")
        assertEquals("conv-3", expanded.conversationKey)
        assertTrue(expanded.composerExpanded)
        assertEquals(ComposerPanelDto.None, expanded.panel)
    }

    @Test
    fun restoreRoundtripsAndIgnoresUnknownFields() {
        val state = ComposerUiStateDto()
            .apply(ComposerUiEvent.SwitchConversation("conv-1"))
            .apply(ComposerUiEvent.SetImageMode(true))
            .apply(ComposerUiEvent.SetImageAspectRatio("4:3"))
            .apply(ComposerUiEvent.SetPickedImageModel("img-1"))
            .apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.ImageRatios, gpt = false))
        val encoded = json(state)
        assertEquals(state, decodeComposerUiState(encoded))
        val future = encoded.replaceFirst("{", """{"futureField":{"nested":true},""")
        assertEquals(state, decodeComposerUiState(future))
    }

    @Test
    fun restoreRejectsMalformedOrUnknownValues() {
        assertNull(decodeComposerUiState("not json"))
        assertNull(decodeComposerUiState("{"))
        assertNull(decodeComposerUiState("[]"))
        assertNull(decodeComposerUiState("null"))
        assertNull(decodeComposerUiState("true"))
        assertNull(decodeComposerUiState("""{"panel":"nowhere"}"""))
        assertNull(decodeComposerUiState("""{"panel":"imageModels"}"""))
        assertNull(decodeComposerUiState("""{"panel":"THINKING"}"""))
        assertNull(decodeComposerUiState("""{"panel":""}"""))
        assertNull(decodeComposerUiState("""{"panel":null}"""))
        assertNull(decodeComposerUiState("""{"panel":7}"""))
        assertNull(decodeComposerUiState("""{"composerExpanded":"yes"}"""))
        assertNull(decodeComposerUiState("""{"composerExpanded":1}"""))
        assertNull(decodeComposerUiState("""{"composerExpanded":null}"""))
        assertNull(decodeComposerUiState("""{"imageMode":1}"""))
        assertNull(decodeComposerUiState("""{"imageMode":"true"}"""))
        assertNull(decodeComposerUiState("""{"imageAspectRatio":16}"""))
        assertNull(decodeComposerUiState("""{"imageAspectRatio":true}"""))
        assertNull(decodeComposerUiState("""{"pickedImageModel":7}"""))
        assertNull(decodeComposerUiState("""{"conversationKey":null}"""))
        assertNull(decodeComposerUiState("""{"conversationKey":7}"""))
    }

    @Test
    fun restoreRepairsInconsistentSnapshots() {
        // Expanded composer plus an open panel: the panel wins and the composer
        // collapses, matching "opening a panel always collapses expanded".
        val toolPanels = listOf(
            "thinking" to ComposerPanelDto.Thinking,
            "stats" to ComposerPanelDto.Stats,
            "settings" to ComposerPanelDto.Settings,
            "attach" to ComposerPanelDto.Attach,
        )
        for ((wire, expected) in toolPanels) {
            val fixed = state("""{"conversationKey":"conv-1","panel":"$wire","composerExpanded":true}""")
            assertEquals(expected, fixed.panel)
            assertFalse("panel $wire collapses expanded", fixed.composerExpanded)
            assertTrue(fixed.invariantsHold())
        }

        // Image-only panels without image mode are closed. If the composer was
        // expanded as well, that (valid) expansion is preserved.
        val fixed1 = state("""{"panel":"image_models","imageMode":false,"composerExpanded":false}""")
        assertEquals(ComposerPanelDto.None, fixed1.panel)
        assertFalse(fixed1.imageMode)
        assertFalse(fixed1.composerExpanded)

        val fixed2 = state("""{"panel":"image_ratios","imageMode":false,"composerExpanded":true}""")
        assertEquals(ComposerPanelDto.None, fixed2.panel)
        assertTrue("valid expansion survives closing an invalid panel", fixed2.composerExpanded)
        assertTrue(fixed2.invariantsHold())

        // ... while the same panel with image mode on is left alone.
        val fixed3 = state("""{"panel":"image_models","imageMode":true}""")
        assertEquals(ComposerPanelDto.ImageModels, fixed3.panel)
        assertTrue(fixed3.imageMode)

        // Empty selection strings restore as "no selection".
        val fixed4 = state("""{"imageMode":true,"imageAspectRatio":"","pickedImageModel":""}""")
        assertNull(fixed4.imageAspectRatio)
        assertNull(fixed4.pickedImageModel)
        assertTrue(fixed4.invariantsHold())
    }

    @Test
    fun normalizationRepairsEveryRawCombination() {
        val keys = listOf("", "conv-1")
        val aspects = listOf(null, "", "16:9")
        val models = listOf(null, "", "img-1")
        var checked = 0
        for (key in keys) {
            for (panel in allPanels()) {
                for (expanded in listOf(false, true)) {
                    for (imageMode in listOf(false, true)) {
                        for (aspect in aspects) {
                            for (model in models) {
                                val raw = ComposerUiStateDto(
                                    conversationKey = key,
                                    panel = panel,
                                    composerExpanded = expanded,
                                    imageMode = imageMode,
                                    imageAspectRatio = aspect,
                                    pickedImageModel = model,
                                )
                                val fixed = raw.normalized()
                                assertTrue("normalized state breaks invariant: $raw -> $fixed", fixed.invariantsHold())
                                // Normalization is idempotent and JSON-restorable.
                                assertEquals(fixed, fixed.normalized())
                                assertEquals(fixed, state(json(fixed)))
                                // The conversation key is never rewritten by repair.
                                assertEquals(key, fixed.conversationKey)
                                // Image mode itself is only normalized when the
                                // panel is image-only.
                                if (!panel.isImageOnly()) assertEquals(imageMode, fixed.imageMode)
                                // Every non-empty selection is preserved verbatim.
                                assertEquals(aspect?.takeIf { it.isNotEmpty() }, fixed.imageAspectRatio)
                                assertEquals(model?.takeIf { it.isNotEmpty() }, fixed.pickedImageModel)
                                checked += 1
                            }
                        }
                    }
                }
            }
        }
        assertEquals(2 * 7 * 2 * 2 * 3 * 3, checked)
    }

    @Test
    fun applyJsonRejectsMalformedEventsWithoutSideEffects() {
        val base = ComposerUiStateDto()
            .apply(ComposerUiEvent.SwitchConversation("conv-1"))
            .apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.Thinking, gpt = true))
        for (bad in listOf(
            "",
            "not json",
            "{}",
            "[]",
            """{"type":"explode"}""",
            """{"type":"openPanel"}""",
            """{"type":"openPanel","panel":"thinking"}""",
            """{"type":"openPanel","panel":"thinking","gpt":"yes"}""",
            """{"type":"openPanel","panel":"imageModels","gpt":false}""",
            """{"type":"open_panel","panel":"thinking","gpt":true}""",
            """{"type":"switchConversation"}""",
            """{"type":"backPanel"}""",
            """{"type":"setExpanded","value":1}""",
            """{"type":"setImageMode","value":"yes"}""",
            """{"type":"setImageAspectRatio","value":16}""",
            """{"type":"setPickedImageModel","value":7}""",
        )) {
            assertNull("expected rejection for $bad", parseComposerUiEvent(bad))
        }
        // The caller's state is untouched by failed parses.
        val again = ComposerUiStateDto()
            .apply(ComposerUiEvent.SwitchConversation("conv-1"))
            .apply(ComposerUiEvent.OpenPanel(ComposerPanelDto.Thinking, gpt = true))
        assertEquals(base, again)
        // Valid round trip through the JSON API.
        val next = checkNotNull(base.apply(event("""{"type":"backPanel","gpt":true}""")))
        assertEquals(ComposerPanelDto.Attach, next.panel)
        assertEquals("conv-1", next.conversationKey)
    }

    @Test
    fun reachableStateSpaceIsClosedUnderEveryEvent() {
        // Exhaustive closure: every state reachable from Default by any sequence
        // of events keeps all invariants, and every event from it is in the set.
        val events = allEvents()
        val seen = mutableListOf(ComposerUiStateDto())
        var index = 0
        while (index < seen.size) {
            val current = seen[index]
            assertTrue("unreachable invariant: $current", current.invariantsHold())
            for (event in events) {
                val next = current.apply(event)
                assertTrue("$event broke invariants from $current: $next", next.invariantsHold())
                if (next !in seen) seen += next
            }
            index += 1
        }
        // Sanity: the closure explores many combinations (panels, modes,
        // expansion, selections and conversation keys).
        assertTrue("state space suspiciously small: ${seen.size}", seen.size >= 40)
        // Every reachable state survives a save/restore round trip unchanged.
        for (candidate in seen) {
            val restored = state(json(candidate))
            assertEquals(candidate, restored)
        }
        assertNull(parseComposerUiEvent("not json"))
    }

    // ── Old controller tests (DTO wire, lifecycle, restore, close) ───────────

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

        // A newer version may add fields; an older Kotlin layer must still read it.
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

    @Test
    fun freshControllerStartsFromKotlinDefaultAndSnapshotMatchesDto() {
        ComposerUiController().use { composer ->
            assertEquals(ComposerUiStateDto(), composer.state)
            assertEquals(DEFAULT_JSON, composer.saveJson())
            assertFalse(composer.closed)
        }
    }

    @Test
    fun openPanelTogglesSamePanelClosesAndAlwaysCollapsesExpandedComposer() {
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
    fun kotlinBackPanelFollowsTheDocumentedTransitionTable() {
        // The Kotlin state machine is the single owner of panel back
        // transitions (BackHandler and the GPT back-row visibility both derive
        // from its snapshot); this table is the contract locked independently
        // for every panel and tool style.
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
            assertEquals(ComposerUiStateDto(conversationKey = "conv-2"), switched)
            assertEquals(
                """{"conversationKey":"conv-2","panel":"none","composerExpanded":false,"imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}""",
                composer.saveJson(),
            )
        }
    }

    @Test
    fun switchConversationIsIdempotentForTheSameKeyAndClearsExpandedStateForANewKey() {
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
            assertEquals(
                dirty,
                ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), composer.saveJson()),
            )

            // Different key: everything resets, including the raised composer.
            composer.switchConversation("conv-2")
            assertEquals(ComposerUiStateDto(conversationKey = "conv-2"), composer.state)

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
    fun rawDispatchAcceptsWireEventsAndRejectsInvalidOnes() {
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
                assertEquals("rejected event must not change saved state: $bad", beforeJson, composer.saveJson())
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
    fun corruptOrMissingRestoreFallsBackToDefaults() {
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
    fun inconsistentRestoreIsNormalized() {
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
    fun controllersAreIndependent() {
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

                // Closing one must not invalidate the other's state.
                first.close()
                second.openPanel(ComposerPanelDto.ImageRatios, gpt = false)
                assertEquals(ComposerPanelDto.ImageRatios, second.state.panel)
                assertEquals("conv-a", first.state.conversationKey)
                assertNotEquals(first.state, second.state)
            }
        }
    }
}
