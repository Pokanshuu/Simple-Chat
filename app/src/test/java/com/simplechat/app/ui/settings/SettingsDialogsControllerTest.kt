package com.simplechat.app.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import com.simplechat.app.data.ApiProfile
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.ui.chat.Preset
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract, lifecycle and projection tests for the Kotlin
 * settings-dialog state machine/controller (formerly Rust
 * `chat_ui::settings_dialogs`, registry 24).
 *
 * Ported from the former Rust tests
 * (`default_and_simple_targets_use_internally_tagged_camel_case_wire`,
 * `profile_and_capability_targets_keep_ids_and_switches`,
 * `delete_targets_require_ids_and_blank_ids_drop_the_dialog`,
 * `share_preview_keeps_staged_path_and_rejects_blank_path`,
 * `dismiss_reset_and_close_clear_the_target_idempotently`,
 * `malformed_events_and_unknown_kinds_are_rejected_without_mutation`,
 * `restore_normalizes_stale_targets_and_rejects_bad_shapes`) plus the former
 * JNI-backed controller tests (wire shape, Saver, closed flag, independent
 * controllers).
 *
 * The two projection tests exercise the real `SettingsDialogDelegate` used by
 * `SettingsScreen`: references are resolved against the current
 * `StoredSettings`/presets and stale targets must hide instead of showing a
 * stale object; only one dialog target can be open at a time.
 */
class SettingsDialogsControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"dialog":null}"""
    }

    private fun SettingsDialogsStateDto.toJson(): String = encodeSettingsDialogsState(this)

    private fun restore(json: String): SettingsDialogsStateDto? = decodeSettingsDialogsState(json)

    private fun SettingsDialogsStateDto.applyJson(json: String): SettingsDialogsStateDto? =
        parseSettingsDialogsEvent(json)?.let { apply(it) }

    private fun openTarget(targetJson: String): SettingsDialogsStateDto {
        val event = requireNotNull(parseSettingsDialogsEvent("""{"type":"open","dialog":$targetJson}""")) {
            "valid open rejected: $targetJson"
        }
        val next = SettingsDialogsStateDto().apply(event)
        assertTrue("broken invariants: $next", next.invariantsHold())
        return next
    }

    // ── Rust test ports ──────────────────────────────────────────────────────

    @Test
    fun defaultAndSimpleTargetsUseInternallyTaggedCamelCaseWire() {
        val state = SettingsDialogsStateDto()
        assertEquals(DEFAULT_JSON, state.toJson())
        assertTrue(state.invariantsHold())

        for (kind in listOf(
            "provider",
            "baseUrl",
            "model",
            "modelManual",
            "modelCapabilities",
            "apiKey",
            "deleteAll",
            "deepSeekShareLink",
            "importMode",
            "apiStyle",
            "location",
        )) {
            val expected = """{"dialog":{"kind":"$kind"}}"""
            val open = openTarget("""{"kind":"$kind"}""")
            assertEquals(expected, open.toJson())
            assertTrue(open.invariantsHold())
            assertEquals(open, restore(expected))

            val event = parseSettingsDialogsEvent("""{"type":"open","dialog":{"kind":"$kind"}}""")
            assertEquals(SettingsDialogsEvent.Open(SettingsDialogDto(kind = kind)), event)
        }
    }

    @Test
    fun profileAndCapabilityTargetsKeepIdsAndSwitches() {
        val name = openTarget("""{"kind":"apiProfileName","profileId":"p1","copyCurrent":true}""")
        assertEquals(
            """{"dialog":{"kind":"apiProfileName","profileId":"p1","copyCurrent":true}}""",
            name.toJson(),
        )
        val newName = openTarget("""{"kind":"apiProfileName"}""")
        assertEquals(
            """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":false}}""",
            newName.toJson(),
        )
        val copyFromCurrent = openTarget("""{"kind":"apiProfileName","copyCurrent":true}""")
        assertEquals(
            """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}""",
            copyFromCurrent.toJson(),
        )
        val blank = openTarget("""{"kind":"apiProfileName","profileId":"   ","copyCurrent":true}""")
        assertEquals(
            """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}""",
            blank.toJson(),
        )

        val cap = openTarget("""{"kind":"modelCapability","field":" VISION "}""")
        assertEquals("""{"dialog":{"kind":"modelCapability","field":"VISION"}}""", cap.toJson())
        assertTrue(cap.invariantsHold())
        val blankCap = openTarget("""{"kind":"modelCapability","field":"  "}""")
        assertEquals(DEFAULT_JSON, blankCap.toJson())
    }

    @Test
    fun deleteTargetsRequireIdsAndBlankIdsDropTheDialog() {
        val deleteProfile = openTarget("""{"kind":"deleteApiProfile","profileId":"p9"}""")
        assertEquals(
            """{"dialog":{"kind":"deleteApiProfile","profileId":"p9"}}""",
            deleteProfile.toJson(),
        )
        assertEquals(
            DEFAULT_JSON,
            openTarget("""{"kind":"deleteApiProfile","profileId":"  "}""").toJson(),
        )
        val deletePreset = openTarget("""{"kind":"deletePreset","presetId":"pr1"}""")
        assertEquals(
            """{"dialog":{"kind":"deletePreset","presetId":"pr1"}}""",
            deletePreset.toJson(),
        )
        assertEquals(
            DEFAULT_JSON,
            openTarget("""{"kind":"deletePreset","presetId":""}""").toJson(),
        )

        val edit = openTarget("""{"kind":"presetEditor","presetId":"pr2"}""")
        assertEquals(
            """{"dialog":{"kind":"presetEditor","presetId":"pr2"}}""",
            edit.toJson(),
        )
        val newEdit = openTarget("""{"kind":"presetEditor"}""")
        assertEquals(
            """{"dialog":{"kind":"presetEditor","presetId":null}}""",
            newEdit.toJson(),
        )
        val blankEdit = openTarget("""{"kind":"presetEditor","presetId":"  "}""")
        assertEquals(
            """{"dialog":{"kind":"presetEditor","presetId":null}}""",
            blankEdit.toJson(),
        )
    }

    @Test
    fun sharePreviewKeepsStagedPathAndRejectsBlankPath() {
        val preview = openTarget(
            """{"kind":"deepSeekSharePreview","filePath":"/tmp/deepseek-share-1.json"}""",
        )
        assertEquals(
            """{"dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/deepseek-share-1.json"}}""",
            preview.toJson(),
        )
        assertTrue(preview.invariantsHold())
        assertEquals(
            DEFAULT_JSON,
            openTarget("""{"kind":"deepSeekSharePreview","filePath":"   "}""").toJson(),
        )
        // Paths with spaces are preserved verbatim (only the blank check trims).
        val spaced = openTarget(
            """{"kind":"deepSeekSharePreview","filePath":" C:\\temp\\share file.json "}""",
        )
        assertEquals(
            """{"dialog":{"kind":"deepSeekSharePreview","filePath":" C:\\temp\\share file.json "}}""",
            spaced.toJson(),
        )
    }

    @Test
    fun dismissResetAndCloseClearTheTargetIdempotently() {
        val open = openTarget("""{"kind":"deleteAll"}""")
        for (kind in listOf("dismiss", "reset", "close")) {
            val cleared = open.applyJson("""{"type":"$kind"}""")
            assertEquals(DEFAULT_JSON, cleared?.toJson())
            assertTrue(cleared?.invariantsHold() == true)
            assertEquals(cleared, cleared?.applyJson("""{"type":"$kind"}"""))
        }
        // Opening replaces the previous target; a later invalid open clears it.
        val replaced = open.applyJson("""{"type":"open","dialog":{"kind":"apiKey"}}""")
        assertEquals("""{"dialog":{"kind":"apiKey"}}""", replaced?.toJson())
        val dropped = replaced?.applyJson(
            """{"type":"open","dialog":{"kind":"deletePreset","presetId":" "}}""",
        )
        assertEquals(DEFAULT_JSON, dropped?.toJson())
    }

    @Test
    fun malformedEventsAndUnknownKindsAreRejectedWithoutMutation() {
        val state = openTarget("""{"kind":"provider"}""")
        for (bad in listOf(
            """{"type":"unknown"}""",
            """{"type":"open"}""",
            """{"type":"open","dialog":7}""",
            """{"type":"open","dialog":{"kind":"nowhere"}}""",
            """{"type":"open","dialog":{"kind":"deleteApiProfile"}}""",
            """{"type":"open","dialog":{"kind":"deletePreset","presetId":null}}""",
            """{"type":"open","dialog":{"kind":"presetEditor","presetId":5}}""",
            """{"type":"open","dialog":{"kind":"apiProfileName","copyCurrent":"yes"}}""",
            """{"type":"open","dialog":{"kind":"modelCapability"}}""",
            """{"type":"open","dialog":{"kind":"deepSeekSharePreview"}}""",
            "[]",
            "null",
            "",
            "not json",
        )) {
            assertNull("should reject $bad", state.applyJson(bad))
        }
        assertEquals("""{"dialog":{"kind":"provider"}}""", state.toJson())
        // Unknown fields on valid events/targets are ignored.
        val next = state.applyJson("""{"type":"open","dialog":{"kind":"provider","future":1},"future":2}""")
        assertEquals(state, next)
        val dismissed = state.applyJson("""{"type":"dismiss","future":1}""")
        assertEquals(DEFAULT_JSON, dismissed?.toJson())
    }

    @Test
    fun restoreNormalizesStaleTargetsAndRejectsBadShapes() {
        for (blank in listOf("  ", "\t\n", "{}", DEFAULT_JSON, """{"future":1}""")) {
            assertEquals(SettingsDialogsStateDto(), restore(blank))
        }
        for (bad in listOf(
            "[]",
            "not json",
            "{",
            "null",
            """{"dialog":"provider"}""",
            """{"dialog":7}""",
            """{"dialog":{"kind":"nowhere"}}""",
            """{"dialog":{"kind":"apiProfileName","copyCurrent":"yes"}}""",
            """{"dialog":{"kind":"apiProfileName","profileId":5}}""",
            """{"dialog":{"kind":"deleteApiProfile"}}""",
            """{"dialog":{"kind":"deletePreset","presetId":null}}""",
            """{"dialog":{"kind":"modelCapability"}}""",
            """{"dialog":{"kind":"deepSeekSharePreview"}}""",
        )) {
            assertNull("should reject $bad", restore(bad))
        }
        val normalized = restore(
            """{"dialog":{"kind":"apiProfileName","profileId":"  ","copyCurrent":false},"future":1}""",
        )
        assertEquals(
            """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":false}}""",
            normalized?.toJson(),
        )
        val dropped = restore("""{"dialog":{"kind":"deleteApiProfile","profileId":"   "}}""")
        assertEquals(DEFAULT_JSON, dropped?.toJson())
        val droppedCap = restore("""{"dialog":{"kind":"modelCapability","field":"   "}}""")
        assertEquals(DEFAULT_JSON, droppedCap?.toJson())
        // Every variant round-trips through restore.
        for (json in listOf(
            """{"dialog":{"kind":"provider"}}""",
            """{"dialog":{"kind":"modelCapability","field":"VISION"}}""",
            """{"dialog":{"kind":"apiProfileName","profileId":"p1","copyCurrent":true}}""",
            """{"dialog":{"kind":"deleteApiProfile","profileId":"p1"}}""",
            """{"dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/x.json"}}""",
            """{"dialog":{"kind":"presetEditor","presetId":"pr1"}}""",
            """{"dialog":{"kind":"deletePreset","presetId":"pr1"}}""",
        )) {
            assertEquals(json, restore(json)?.toJson())
        }
    }

    // ── Controller lifecycle (former JNI-backed tests) ───────────────────────

    @Test
    fun defaultControllerWireSimpleTargetsAndProfileFlow() {
        val controller = SettingsDialogsController()
        try {
            assertNull(controller.dialog)
            assertEquals(DEFAULT_JSON, controller.saveJson())
            assertEquals(
                DEFAULT_JSON,
                SettingsDialogsJson.encodeToString(SettingsDialogsStateDto.serializer(), controller.state),
            )
            assertNull(
                SettingsDialogsJson.decodeFromString(SettingsDialogsStateDto.serializer(), DEFAULT_JSON).dialog,
            )

            for ((kind, action) in listOf<Pair<String, () -> Any?>>(
                "provider" to controller::showProvider,
                "baseUrl" to controller::showBaseUrl,
                "model" to controller::showModel,
                "modelManual" to controller::showModelManual,
                "modelCapabilities" to controller::showModelCapabilities,
                "apiKey" to controller::showApiKey,
                "deleteAll" to controller::showDeleteAll,
                "deepSeekShareLink" to controller::showDeepSeekShareLink,
                "importMode" to controller::showImportMode,
                "apiStyle" to controller::showApiStyle,
                "location" to controller::showLocation,
            )) {
                action()
                assertEquals(kind, controller.dialog?.kind)
                assertEquals("""{"dialog":{"kind":"$kind"}}""", controller.saveJson())
            }
            controller.dismiss()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.showApiProfileName("p1")
            assertEquals("apiProfileName", controller.dialog?.kind)
            assertEquals("p1", controller.dialog?.profileId)
            assertFalse(controller.dialog?.copyCurrent ?: true)
            assertEquals(
                """{"dialog":{"kind":"apiProfileName","profileId":"p1","copyCurrent":false}}""",
                controller.saveJson(),
            )
            // Updating the dialog replaces the previous target.
            controller.showApiProfileName(null, copyCurrent = true)
            assertNull(controller.dialog?.profileId)
            assertTrue(controller.dialog?.copyCurrent == true)
            assertEquals(
                """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}""",
                controller.saveJson(),
            )
            // Blank optional id normalizes to null.
            controller.showApiProfileName("   ", copyCurrent = false)
            assertNull(controller.dialog?.profileId)
            assertEquals("apiProfileName", controller.dialog?.kind)
            assertNotNull(controller.state)

            controller.showDeleteApiProfile("p2")
            assertEquals("deleteApiProfile", controller.dialog?.kind)
            assertEquals("p2", controller.dialog?.profileId)
            assertEquals(
                """{"dialog":{"kind":"deleteApiProfile","profileId":"p2"}}""",
                controller.saveJson(),
            )
            // Blank required id drops the target instead of showing a stale dialog.
            controller.showDeleteApiProfile("  ")
            assertNull(controller.dialog)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.showModelCapability("VISION")
            assertEquals("modelCapability", controller.dialog?.kind)
            assertEquals("VISION", controller.dialog?.field)
            assertEquals(
                """{"dialog":{"kind":"modelCapability","field":"VISION"}}""",
                controller.saveJson(),
            )
            controller.showPresetEditor(null)
            assertEquals("presetEditor", controller.dialog?.kind)
            assertNull(controller.dialog?.presetId)
            assertEquals(
                """{"dialog":{"kind":"presetEditor","presetId":null}}""",
                controller.saveJson(),
            )
            controller.showPresetEditor("pr1")
            assertEquals("pr1", controller.dialog?.presetId)
            controller.showDeletePreset("pr2")
            assertEquals("deletePreset", controller.dialog?.kind)
            assertEquals("pr2", controller.dialog?.presetId)
            controller.showDeletePreset(" ")
            assertNull(controller.dialog)
            controller.showDeepSeekSharePreview("/tmp/deepseek-share-1.json")
            assertEquals("deepSeekSharePreview", controller.dialog?.kind)
            assertEquals("/tmp/deepseek-share-1.json", controller.dialog?.filePath)
            assertEquals(
                """{"dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/deepseek-share-1.json"}}""",
                controller.saveJson(),
            )
            controller.showDeepSeekSharePreview("  ")
            assertNull(controller.dialog)
        } finally {
            controller.close()
        }
    }

    @Test
    fun dismissResetAndClosedControllerAreIdempotent() {
        val controller = SettingsDialogsController()
        try {
            controller.showApiKey()
            controller.dismiss()
            assertNull(controller.dialog)
            controller.dismiss()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.showDeleteAll()
            controller.reset()
            assertNull(controller.dialog)
            controller.reset()
            assertEquals(DEFAULT_JSON, controller.saveJson())

            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.dialog)
            assertNull(controller.showProvider())
            assertNull(controller.dismiss())
            assertNull(controller.reset())
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun malformedEventsControllerRestoreSaverAndIndependentControllers() {
        val controller = SettingsDialogsController()
        try {
            controller.showImportMode()
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("""{"type":"open","dialog":{"kind":"nowhere"}}"""))
            assertNull(controller.dispatch("""{"type":"open","dialog":{"kind":"deletePreset"}}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
            assertEquals("""{"dialog":{"kind":"importMode"}}""", controller.saveJson())
        } finally {
            controller.close()
        }

        val restored = SettingsDialogsController(
            """{"dialog":{"kind":"apiProfileName","profileId":"   ","copyCurrent":true},"future":1}""",
        )
        try {
            assertEquals("apiProfileName", restored.dialog?.kind)
            assertNull(restored.dialog?.profileId)
            assertEquals(true, restored.dialog?.copyCurrent)
            assertEquals(
                """{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}""",
                restored.saveJson(),
            )
        } finally {
            restored.close()
        }
        for (bad in listOf("", "[]", "{not json", """{"dialog":{"kind":"nowhere"}}""")) {
            val fallback = SettingsDialogsController(bad)
            try {
                assertEquals("fallback for $bad", DEFAULT_JSON, fallback.saveJson())
            } finally {
                fallback.close()
            }
        }

        val saved = SettingsDialogsController()
        saved.showDeletePreset("pr9")
        val encoded = saved.saveJson()
        val roundTrip = checkNotNull(SettingsDialogsController.saver.restore(encoded))
        try {
            assertEquals("deletePreset", roundTrip.dialog?.kind)
            assertEquals("pr9", roundTrip.dialog?.presetId)
            assertEquals(encoded, roundTrip.saveJson())
        } finally {
            roundTrip.close()
        }
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(SettingsDialogsController.saver) { with(scope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)

        val a = SettingsDialogsController()
        val b = SettingsDialogsController()
        try {
            a.showModel()
            b.showLocation()
            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertEquals("location", b.dialog?.kind)
            assertNull(a.showProvider())
        } finally {
            a.close()
            b.close()
        }
    }

    // ── Consumer projection: stale references hide; single target is exclusive ─

    /** Delegated property holder so tests exercise the real delegate operators. */
    private class DialogHolder(delegate: SettingsDialogDelegate) {
        var dialog: SettingsDialog? by delegate
    }

    @Test
    fun dialogProjectionHidesWhenReferencedObjectsDisappear() {
        val profile = ApiProfile(
            id = "p1",
            name = "Profile 1",
            providerId = "DEEPSEEK",
            baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-chat",
        )
        val preset = Preset(id = "pr1", name = "Preset 1", content = "You are helpful.")
        var stored = StoredSettings(apiProfiles = listOf(profile))
        var presets = listOf(preset)
        var preview: Pair<File, DeepSeekShare.Preview>? = null
        val controller = SettingsDialogsController()
        val delegate = SettingsDialogDelegate(
            controller = controller,
            storedProvider = { stored },
            presetsProvider = { presets },
            previewProvider = { preview },
            previewSaver = { preview = it },
        )
        val holder = DialogHolder(delegate)
        try {
            // Existing references resolve to live objects.
            controller.showApiProfileName("p1", copyCurrent = true)
            assertEquals(SettingsDialog.ApiProfileName(profile, copyCurrent = true), holder.dialog)
            controller.showDeleteApiProfile("p1")
            assertEquals(SettingsDialog.DeleteApiProfile(profile), holder.dialog)
            controller.showPresetEditor("pr1")
            assertEquals(SettingsDialog.PresetEditor(preset), holder.dialog)
            controller.showDeletePreset("pr1")
            assertEquals(SettingsDialog.DeletePreset(preset), holder.dialog)

            // New/copy targets without an id still resolve even when lists are empty.
            controller.showApiProfileName(null, copyCurrent = true)
            assertEquals(SettingsDialog.ApiProfileName(null, copyCurrent = true), holder.dialog)
            controller.showPresetEditor(null)
            assertEquals(SettingsDialog.PresetEditor(null), holder.dialog)

            // Referenced profile disappears -> projection hides; state keeps only the id.
            controller.showApiProfileName("p1", copyCurrent = true)
            stored = StoredSettings(apiProfiles = listOf(profile.copy(id = "other")))
            assertNull(holder.dialog)
            assertEquals("p1", controller.dialog?.profileId)
            // It reappears if the profile comes back, proving the projection is live.
            stored = StoredSettings(apiProfiles = listOf(profile))
            assertEquals(SettingsDialog.ApiProfileName(profile, copyCurrent = true), holder.dialog)

            controller.showDeleteApiProfile("missing")
            assertNull(holder.dialog)
            stored = StoredSettings(apiProfiles = emptyList())
            controller.showDeleteApiProfile("p1")
            assertNull(holder.dialog)

            // Referenced preset disappears -> projection hides; deleting it removes it.
            controller.showPresetEditor("pr1")
            assertEquals(SettingsDialog.PresetEditor(preset), holder.dialog)
            presets = emptyList()
            assertNull(holder.dialog)
            assertEquals("pr1", controller.dialog?.presetId)
            controller.showDeletePreset("pr1")
            assertNull(holder.dialog)

            // Share preview needs its local staged asset; a missing asset hides it.
            controller.showDeepSeekSharePreview("/tmp/staged-share.json")
            assertNull(holder.dialog)
            assertEquals("/tmp/staged-share.json", controller.dialog?.filePath)

            // After any target disappears the bridge can still clear/dismiss safely.
            holder.dialog = null
            assertNull(controller.dialog)
            assertEquals(DEFAULT_JSON, controller.saveJson())
        } finally {
            controller.close()
        }
    }

    @Test
    fun dialogProjectionRoundTripsAndSingleTargetIsMutuallyExclusive() {
        val profile = ApiProfile(
            id = "p1",
            name = "Profile 1",
            providerId = "DEEPSEEK",
            baseUrl = "https://api.deepseek.com",
            modelId = "deepseek-chat",
        )
        var preview: Pair<File, DeepSeekShare.Preview>? = null
        val controller = SettingsDialogsController()
        val delegate = SettingsDialogDelegate(
            controller = controller,
            storedProvider = { StoredSettings(apiProfiles = listOf(profile)) },
            presetsProvider = { emptyList() },
            previewProvider = { preview },
            previewSaver = { preview = it },
        )
        val holder = DialogHolder(delegate)
        try {
            // Compose's `dialog = X` writes map to stable ids/fields in the state machine.
            holder.dialog = SettingsDialog.Provider
            assertEquals("provider", controller.dialog?.kind)
            assertEquals("""{"dialog":{"kind":"provider"}}""", controller.saveJson())

            // Assigning another target replaces the previous one (single target slot).
            holder.dialog = SettingsDialog.DeleteAll
            assertEquals("deleteAll", controller.dialog?.kind)
            assertEquals("""{"dialog":{"kind":"deleteAll"}}""", controller.saveJson())
            holder.dialog = SettingsDialog.ModelCapability(ModelCapabilityField.VISION)
            assertEquals("modelCapability", controller.dialog?.kind)
            assertEquals("VISION", controller.dialog?.field)
            holder.dialog = SettingsDialog.ApiProfileName(profile, copyCurrent = true)
            assertEquals("apiProfileName", controller.dialog?.kind)
            assertEquals("p1", controller.dialog?.profileId)
            assertEquals(true, controller.dialog?.copyCurrent)
            holder.dialog = SettingsDialog.DeleteApiProfile(profile)
            assertEquals("deleteApiProfile", controller.dialog?.kind)
            assertEquals("p1", controller.dialog?.profileId)
            holder.dialog = SettingsDialog.PresetEditor(null)
            assertEquals("presetEditor", controller.dialog?.kind)
            assertNull(controller.dialog?.presetId)
            holder.dialog = SettingsDialog.DeepSeekShareLink
            assertEquals("deepSeekShareLink", controller.dialog?.kind)
            assertEquals(
                """{"dialog":{"kind":"deepSeekShareLink"}}""",
                controller.saveJson(),
            )

            // Reading back resolves the same target; clearing dismisses.
            holder.dialog = SettingsDialog.Location
            assertEquals(SettingsDialog.Location, holder.dialog)
            holder.dialog = null
            assertNull(controller.dialog)
            assertNull(holder.dialog)
            assertEquals(DEFAULT_JSON, controller.saveJson())

            // State saved mid-flow restores to the same live dialog target.
            holder.dialog = SettingsDialog.DeleteAll
            val saved = controller.saveJson()
            val restored = SettingsDialogsController(saved)
            try {
                assertEquals("deleteAll", restored.dialog?.kind)
                assertEquals(saved, restored.saveJson())
            } finally {
                restored.close()
            }
        } finally {
            controller.close()
        }
    }
}
