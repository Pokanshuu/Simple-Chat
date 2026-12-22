package com.simplechat.app.ui.onboarding

import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.ThinkingAfter
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.DEEPSEEK_PRO
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.theme.AccentColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust onboarding
 * wizard state (`chat_ui::onboarding::OnboardingState`).
 *
 * The DTO/wire tests and the Kotlin enum consistency checks run everywhere. The
 * controller tests exercise the real `android-bridge` JNI library and therefore
 * only run where NativeCore is enabled (the `:android-app` module); a module
 * with `RUST_ENABLED=false` skips them via JUnit assumptions.
 *
 * The important cross-language assertions are:
 * - `onboardingStepWireIdsMatchRustOrder` — the Kotlin `OnboardingStep` enum's
 *   wire ids equal the Rust `OnboardingStep` table, in the same order (6 steps,
 *   so 5 progress segments);
 * - `modelThemeAndImportIdsMatchLegacyEnums` — the model ids, accent-colour
 *   names and import-mode names match the legacy Kotlin enums/constants and the
 *   Rust tables;
 * - `defaultDtoMatchesRustDefaultsAndEncodesByteForByte` /
 *   `thinkingDisplayDtoRoundTripsEveryPolicy` — the Kotlin default encodes
 *   byte-identically to the Rust default, and the nested `thinkingDisplay`
 *   fragment uses the same `ThinkingDisplaySettings` serialization as
 *   `apiProfileJson` (the existing `SettingsStore` writer);
 * - the JNI tests walk every Kotlin step/model/theme/import-mode entry through
 *   the real native state machine and assert the snapshot echoes the same id.
 *
 * The legacy Compose state was `remember`, not `rememberSaveable`, so the
 * controller exposes `saveJson`/`restore` only as a backup and the screen does
 * not install a Saver. The old transient `busy` / `error` / `pendingFile` /
 * import progress and the `finish()` SettingsStore writes stay in
 * `OnboardingScreen`; `finishSnapshotCarriesEverySettingWritten` locks the
 * values that function reads from the controller.
 */
class OnboardingControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in `crates/chat-ui/src/onboarding.rs`
        // (`default_state_is_welcome_with_legacy_defaults` /
        // `state_json_is_locked_and_camel_case` / `event_json_shapes_are_locked`).
        const val DEFAULT_JSON =
            """{"step":"welcome","apiKey":"","selectedModelId":"deepseek-flash","selectedThemeId":"BLUE","imported":false,"showImportModes":false,"selectedImportModeId":"MERGE","crossChatMemory":false,"thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"""

        /** Rust `OnboardingStep::ALL`, in Kotlin declaration order. */
        val STEP_WIRES = listOf("welcome", "key", "model", "backup", "theme", "features")

        /** `ModelPage`'s two model ids as Rust `OnboardingModel::ALL` lists them. */
        val MODEL_IDS = listOf("deepseek-flash", "deepseek-v4-pro")

        /** Kotlin `AccentColor.entries.map { it.name }`, in declaration order. */
        val THEME_IDS = listOf("BLUE", "GREEN", "RED", "PINK", "PURPLE", "BROWN", "GRAY")

        /** Kotlin `ImportMode.entries.map { it.name }`, in declaration order. */
        val IMPORT_MODE_IDS = listOf("MERGE", "REPLACE_SAME", "RENAME", "SYNC_APPLY")
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native onboarding tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun OnboardingController.walkToBackup() {
        assertNotNull(next())
        assertEquals(OnboardingStep.KEY, step)
        assertNotNull(setApiKey("sk-test"))
        assertNotNull(next())
        assertEquals(OnboardingStep.MODEL, step)
        assertNotNull(next())
        assertEquals(OnboardingStep.BACKUP, step)
    }

    private fun OnboardingController.walkToFeatures() {
        walkToBackup()
        assertNotNull(next())
        assertEquals(OnboardingStep.THEME, step)
        assertNotNull(next())
        assertEquals(OnboardingStep.FEATURES, step)
    }

    // ── Kotlin enums / ids vs the Rust tables (pure Kotlin) ──────────────────

    @Test
    fun onboardingStepWireIdsMatchRustOrder() {
        val steps = OnboardingStep.entries
        assertEquals(6, steps.size)
        assertEquals(STEP_WIRES, steps.map { it.wire })
        assertEquals("wire is the lowercase enum name", STEP_WIRES, steps.map { it.name.lowercase() })
        assertEquals("wire ids must be unique", 6, steps.map { it.wire }.toSet().size)

        // `fromWire` is the inverse of `wire`; unknown/corrupt ids fall back to
        // WELCOME, the same default Rust's restore uses for an unknown step.
        for (step in steps) assertEquals(step, OnboardingStep.fromWire(step.wire))
        for (bad in listOf("", " ", "Starting", "WELCOME", "features ", "next", "settings")) {
            assertEquals("fromWire($bad)", OnboardingStep.WELCOME, OnboardingStep.fromWire(bad))
        }

        // Declaration order is part of the UI contract: the old progress
        // indicator is step.ordinal out of `entries.size - 1` (5 segments,
        // WELCOME excluded), and AnimatedContent's slide direction uses ordinal.
        assertEquals(OnboardingStep.WELCOME, steps.first())
        assertEquals(OnboardingStep.FEATURES, steps.last())
        assertEquals(listOf(0, 1, 2, 3, 4, 5), steps.map { it.ordinal })
        assertEquals(5, steps.size - 1)
        assertEquals(1, OnboardingStep.KEY.ordinal)
        assertEquals(5, OnboardingStep.FEATURES.ordinal)
    }

    @Test
    fun modelThemeAndImportIdsMatchLegacyEnums() {
        // Model ids: the default is ProviderKind.DEEPSEEK.defaultModel /
        // DEEPSEEK_FLASH; the Pro row is DEEPSEEK_PRO. Same order as Rust.
        assertEquals(MODEL_IDS, OnboardingController.MODEL_IDS)
        assertEquals(ProviderKind.DEEPSEEK.defaultModel, OnboardingController.MODEL_IDS.first())
        assertEquals(DEEPSEEK_FLASH, OnboardingController.MODEL_IDS.first())
        assertEquals(DEEPSEEK_PRO, OnboardingController.MODEL_IDS.last())
        assertEquals("deepseek-flash", DEEPSEEK_FLASH)
        assertEquals("deepseek-v4-pro", DEEPSEEK_PRO)
        assertEquals(2, OnboardingController.MODEL_IDS.toSet().size)

        // Accent colour wire ids are the enum names (`setAccentColor(name)`).
        assertEquals(THEME_IDS, AccentColor.entries.map { it.name })
        assertEquals(THEME_IDS, AccentColor.entries.map { accentColorFromWire(it.name).name })
        assertEquals("BLUE", AccentColor.BLUE.name)
        for (bad in listOf("", " ", "blue", "Blue", "BLUE ", "ORANGE", "DEFAULT")) {
            assertEquals("accentColorFromWire($bad)", AccentColor.BLUE, accentColorFromWire(bad))
        }

        // Import-mode wire ids are the enum names; SYNC_APPLY is a legal enum
        // value (accepted by the state) even though the dialog offers only the
        // first three, exactly like the old listOf(MERGE, REPLACE_SAME, RENAME).
        assertEquals(IMPORT_MODE_IDS, ImportMode.entries.map { it.name })
        assertEquals(IMPORT_MODE_IDS, ImportMode.entries.map { importModeFromWire(it.name).name })
        assertEquals("MERGE", ImportMode.MERGE.name)
        assertEquals(4, ImportMode.entries.size)
        for (bad in listOf("", " ", "merge", "Merge", "MERGE ", "REPLACE", "replace_same", "OVERWRITE")) {
            assertEquals("importModeFromWire($bad)", ImportMode.MERGE, importModeFromWire(bad))
        }
    }

    // ── DTO ↔ Rust wire contract (pure Kotlin) ───────────────────────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = OnboardingStateDto()
        assertEquals("welcome", dto.step)
        assertEquals("", dto.apiKey)
        assertEquals("deepseek-flash", dto.selectedModelId)
        assertEquals(ProviderKind.DEEPSEEK.defaultModel, dto.selectedModelId)
        assertEquals("BLUE", dto.selectedThemeId)
        assertEquals(AccentColor.BLUE.name, dto.selectedThemeId)
        assertFalse(dto.imported)
        assertFalse(dto.showImportModes)
        assertEquals("MERGE", dto.selectedImportModeId)
        assertEquals(ImportMode.MERGE.name, dto.selectedImportModeId)
        assertFalse(dto.crossChatMemory)
        assertEquals(ThinkingDisplaySettings(), dto.thinkingDisplay)
        assertEquals(
            ThinkingDisplaySettings(expand = false, during = ThinkingDuring.FULL, after = ThinkingAfter.EXPAND),
            dto.thinkingDisplay,
        )

        // Kotlin default == Rust default == DEFAULT_JSON, byte for byte.
        assertEquals(DEFAULT_JSON, OnboardingJson.encodeToString(OnboardingStateDto.serializer(), dto))
        assertEquals(dto, OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), DEFAULT_JSON))
        assertEquals(DEFAULT_JSON, OnboardingJson.encodeToString(OnboardingStateDto.serializer(), OnboardingStateDto()))

        // The thinkingDisplay fragment is exactly what SettingsStore's
        // apiProfileJson writes for ThinkingDisplaySettings(): finish() can pass
        // the controller's value straight to settingsStore.setThinkingDisplay.
        val thinkingJson = apiProfileJson.encodeToString(ThinkingDisplaySettings.serializer(), ThinkingDisplaySettings())
        assertEquals("""{"expand":false,"during":"FULL","after":"EXPAND"}""", thinkingJson)
        assertTrue(
            "default snapshot must embed the SettingsStore thinking JSON: $DEFAULT_JSON",
            DEFAULT_JSON.contains("\"thinkingDisplay\":$thinkingJson"),
        )
    }

    @Test
    fun dtoDecodesSnapshotsAndIgnoresUnknownFutureFields() {
        val fullJson =
            """{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GREEN","imported":true,"showImportModes":false,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"""
        val full = OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), fullJson)
        assertEquals(
            OnboardingStateDto(
                step = "features",
                apiKey = "sk-test",
                selectedModelId = "deepseek-v4-pro",
                selectedThemeId = "GREEN",
                imported = true,
                showImportModes = false,
                selectedImportModeId = "RENAME",
                crossChatMemory = true,
                thinkingDisplay = ThinkingDisplaySettings(true, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE),
            ),
            full,
        )
        assertEquals(fullJson, OnboardingJson.encodeToString(OnboardingStateDto.serializer(), full))

        // A newer Rust may add fields; an older Kotlin layer must still read it
        // and re-encode only the fields it knows.
        val future =
            """{"futureField":{"nested":true},"step":"backup","apiKey":"sk-x","showImportModes":true,"later":[1,2]}"""
        val decoded = OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), future)
        assertEquals(
            OnboardingStateDto(step = "backup", apiKey = "sk-x", showImportModes = true),
            decoded,
        )
        assertEquals(
            """{"step":"backup","apiKey":"sk-x","selectedModelId":"deepseek-flash","selectedThemeId":"BLUE","imported":false,"showImportModes":true,"selectedImportModeId":"MERGE","crossChatMemory":false,"thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}""",
            OnboardingJson.encodeToString(OnboardingStateDto.serializer(), decoded),
        )

        // Missing fields take their defaults, matching Rust's wire fallback.
        assertEquals(
            OnboardingStateDto(),
            OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), "{}"),
        )
        assertEquals(
            OnboardingStateDto(step = "theme"),
            OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), """{"step":"theme"}"""),
        )
        assertEquals(
            OnboardingStateDto(crossChatMemory = true),
            OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), """{"crossChatMemory":true}"""),
        )
        assertEquals(
            OnboardingStateDto(thinkingDisplay = ThinkingDisplaySettings(true, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE)),
            OnboardingJson.decodeFromString(
                OnboardingStateDto.serializer(),
                """{"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
            ),
        )
    }

    @Test
    fun thinkingDisplayDtoRoundTripsEveryPolicy() {
        // 2 (expand) × 2 (during) × 2 (after) = all 8 ThinkingDisplaySettings
        // combinations; none is normalized away when expand is false because
        // ThinkingDisplayControls keeps the hidden choices via copy().
        var combinations = 0
        for (expand in listOf(false, true)) {
            for (during in ThinkingDuring.entries) {
                for (after in ThinkingAfter.entries) {
                    combinations += 1
                    val settings = ThinkingDisplaySettings(expand, during, after)
                    val dto = OnboardingStateDto(step = "features", thinkingDisplay = settings)
                    val json = OnboardingJson.encodeToString(OnboardingStateDto.serializer(), dto)
                    // Same nested bytes as the existing SettingsStore writer.
                    val settingsJson = apiProfileJson.encodeToString(ThinkingDisplaySettings.serializer(), settings)
                    assertTrue(
                        "thinkingDisplay fragment for $settings: $json",
                        json.contains("\"thinkingDisplay\":$settingsJson"),
                    )
                    // Kotlin round trip through the wire dialect.
                    val decoded = OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), json)
                    assertEquals(settings, decoded.thinkingDisplay)
                    assertEquals(dto, decoded)
                    assertEquals(json, OnboardingJson.encodeToString(OnboardingStateDto.serializer(), decoded))
                }
            }
        }
        assertEquals(8, combinations)
        // The four enum names are the Kotlin enum names (Rust wire ids).
        assertEquals(listOf("FULL", "PARTIAL"), ThinkingDuring.entries.map { it.name })
        assertEquals(listOf("EXPAND", "COLLAPSE"), ThinkingAfter.entries.map { it.name })
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefault() {
        requireNative()
        OnboardingController().use { onboarding ->
            assertEquals(OnboardingStateDto(), onboarding.state)
            assertEquals(OnboardingStep.WELCOME, onboarding.step)
            assertEquals("welcome", onboarding.state.step)
            assertEquals("", onboarding.apiKey)
            assertEquals("deepseek-flash", onboarding.selectedModel)
            assertEquals(AccentColor.BLUE, onboarding.selectedTheme)
            assertFalse(onboarding.imported)
            assertFalse(onboarding.showImportModes)
            assertEquals(ImportMode.MERGE, onboarding.selectedImportMode)
            assertFalse(onboarding.crossChatMemory)
            assertEquals(ThinkingDisplaySettings(), onboarding.thinkingDisplay)
            assertEquals(DEFAULT_JSON, onboarding.saveJson())
            assertFalse(onboarding.closed)
        }
    }

    @Test
    fun nextWalksTheWizardWithAKey() {
        requireNative()
        OnboardingController().use { onboarding ->
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("key", onboarding.state.step)

            assertNotNull(onboarding.setApiKey("sk-test"))
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("sk-test", onboarding.apiKey)

            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertEquals("deepseek-flash", onboarding.selectedModel)

            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.THEME, onboarding.step)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.FEATURES, onboarding.step)
            // 6 steps with WELCOME excluded from the indicator: FEATURES is 5/5.
            assertEquals(5, onboarding.step.ordinal)

            // next on FEATURES is the old FEATURES -> FEATURES no-op.
            val atFeatures = onboarding.saveJson()
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.FEATURES, onboarding.step)
            assertEquals(atFeatures, onboarding.saveJson())
        }
    }

    @Test
    fun nextSkipsModelWhenKeyIsBlank() {
        requireNative()
        OnboardingController().use { onboarding ->
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            // Empty key: KEY -> BACKUP, never MODEL.
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertEquals("", onboarding.apiKey)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.KEY, onboarding.step)

            // Whitespace-only is blank too (Kotlin isNotBlank semantics).
            assertNotNull(onboarding.setApiKey("   "))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.KEY, onboarding.step)

            // Any visible character counts; the raw key keeps its spaces.
            assertNotNull(onboarding.setApiKey(" sk-test "))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertEquals(" sk-test ", onboarding.apiKey)
        }
    }

    @Test
    fun previousRetracesPathAndKeepsSelections() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.walkToBackup()
            assertNotNull(onboarding.setModel(DEEPSEEK_PRO))
            assertNotNull(onboarding.setShowImportModes(true))
            assertNotNull(onboarding.setImportMode(ImportMode.RENAME))
            assertNotNull(onboarding.setImported(true))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.THEME, onboarding.step)
            assertNotNull(onboarding.setTheme(AccentColor.GREEN))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.FEATURES, onboarding.step)
            assertNotNull(onboarding.setCrossChatMemory(true))
            val policy = ThinkingDisplaySettings(true, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE)
            assertNotNull(onboarding.setThinkingDisplay(policy))

            // FEATURES -> THEME -> BACKUP -> MODEL (key present) -> KEY ->
            // WELCOME -> WELCOME; nothing is cleared or reset on the way back.
            for (expected in listOf(
                OnboardingStep.THEME,
                OnboardingStep.BACKUP,
                OnboardingStep.MODEL,
                OnboardingStep.KEY,
                OnboardingStep.WELCOME,
                OnboardingStep.WELCOME,
            )) {
                assertNotNull(onboarding.previous())
                assertEquals(expected, onboarding.step)
                assertEquals("sk-test", onboarding.apiKey)
                assertEquals(DEEPSEEK_PRO, onboarding.selectedModel)
                assertEquals(AccentColor.GREEN, onboarding.selectedTheme)
                assertTrue(onboarding.imported)
                assertEquals(ImportMode.RENAME, onboarding.selectedImportMode)
                assertTrue(onboarding.crossChatMemory)
                assertEquals(policy, onboarding.thinkingDisplay)
            }
            assertEquals("sk-test", onboarding.state.apiKey)
            assertEquals("deepseek-v4-pro", onboarding.state.selectedModelId)
            assertEquals("GREEN", onboarding.state.selectedThemeId)
            assertEquals("RENAME", onboarding.state.selectedImportModeId)
            assertEquals("welcome", onboarding.state.step)
        }
    }

    @Test
    fun previousFromBackupSkipsModelWhenKeyIsBlank() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.walkToBackup()

            // Key present: BACKUP -> MODEL -> KEY -> WELCOME.
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.WELCOME, onboarding.step)

            // Key blank: BACKUP -> KEY (MODEL is never passed through).
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.setApiKey(""))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.WELCOME, onboarding.step)

            // Clearing the key while on MODEL repairs the step to KEY.
            assertNotNull(onboarding.next())
            assertNotNull(onboarding.setApiKey("sk-test"))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertNotNull(onboarding.setApiKey(""))
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("", onboarding.apiKey)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            // A whitespace-only key on MODEL also falls back, raw text kept.
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.setApiKey("  "))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("  ", onboarding.apiKey)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
        }
    }

    @Test
    fun skipKeyClearsTheKeyAndJumpsToBackup() {
        requireNative()
        OnboardingController().use { onboarding ->
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.setApiKey("sk-remove"))
            assertNotNull(onboarding.setCrossChatMemory(true))

            // The "Later" link: clear the key, jump straight to BACKUP.
            assertNotNull(onboarding.skipKey())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertEquals("", onboarding.apiKey)
            assertEquals("", onboarding.state.apiKey)
            assertTrue(onboarding.crossChatMemory)
            // BACKUP with no key goes back to KEY.
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("", onboarding.apiKey)

            // From any other step the event is a true no-op (the link only
            // exists on KEY): neither step nor key changes.
            assertNotNull(onboarding.setApiKey("sk-keep"))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            val atModel = onboarding.saveJson()
            assertNotNull(onboarding.skipKey())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertEquals("sk-keep", onboarding.apiKey)
            assertEquals(atModel, onboarding.saveJson())

            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            val atBackup = onboarding.saveJson()
            assertNotNull(onboarding.skipKey())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertEquals("sk-keep", onboarding.apiKey)
            assertEquals(atBackup, onboarding.saveJson())
        }
    }

    @Test
    fun setApiKeyStoresRawValueAndModelWithoutKeyFallsBackToKey() {
        requireNative()
        OnboardingController().use { onboarding ->
            // Raw value stored verbatim, even on WELCOME and with spaces.
            assertNotNull(onboarding.setApiKey("  sk-partial  "))
            assertEquals("  sk-partial  ", onboarding.apiKey)
            assertEquals(OnboardingStep.WELCOME, onboarding.step)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertEquals("  sk-partial  ", onboarding.apiKey)

            // Clearing the key on MODEL repairs the step to KEY and keeps the
            // raw whitespace text; it does not auto-advance again.
            assertNotNull(onboarding.setApiKey("   "))
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("   ", onboarding.apiKey)
            assertNotNull(onboarding.setApiKey("sk-again"))
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("sk-again", onboarding.apiKey)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertNotNull(onboarding.setApiKey(""))
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.WELCOME, onboarding.step)

            // Arbitrary partial input is accepted; format validation stays in
            // verifyKey() (Kotlin) and never blocks typing.
            assertNotNull(onboarding.setApiKey("not-a-key"))
            assertEquals("not-a-key", onboarding.apiKey)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.next())
            // "not-a-key" is non-blank, so the old next() rule still goes to MODEL.
            assertEquals(OnboardingStep.MODEL, onboarding.step)
        }
    }

    @Test
    fun setModelRoundTripsBothWizardModelsAndIgnoresUnknown() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.next()
            onboarding.setApiKey("sk-test")
            onboarding.next()
            assertEquals(OnboardingStep.MODEL, onboarding.step)

            for (id in OnboardingController.MODEL_IDS) {
                val next = onboarding.setModel(id)
                assertNotNull("setModel($id) must be accepted", next)
                assertEquals(id, onboarding.selectedModel)
                assertEquals(id, onboarding.state.selectedModelId)
                assertEquals(id, next?.selectedModelId)
            }
            assertNotNull(onboarding.setModel(DEEPSEEK_PRO))
            val before = onboarding.saveJson()
            for (bad in listOf("", " ", "gpt-4", "deepseek", "deepseek-v4-flash", "DEEPSEEK-V4-PRO", "deepseek-v4-pro ", " deepseek-v4-pro")) {
                val next = onboarding.setModel(bad)
                assertNotNull("no-op setModel($bad) must still return the snapshot", next)
                assertEquals("unknown model id $bad must be ignored", DEEPSEEK_PRO, onboarding.selectedModel)
                assertEquals(before, onboarding.saveJson())
            }
        }
    }

    @Test
    fun setThemeRoundTripsEveryAccentColorAndIgnoresUnknown() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.next()
            for (accent in AccentColor.entries) {
                val next = onboarding.setTheme(accent)
                assertNotNull("setTheme(${accent.name}) must be accepted", next)
                assertEquals(accent, onboarding.selectedTheme)
                assertEquals(accent.name, onboarding.state.selectedThemeId)
                assertEquals(accent.name, next?.selectedThemeId)
                assertEquals(accent.name, onboarding.saveJson().substringAfter("\"selectedThemeId\":\"").substringBefore('"'))
            }
            assertNotNull(onboarding.setTheme(AccentColor.GREEN))
            val before = onboarding.saveJson()
            for (bad in listOf("", "green", "Green", "GREEN ", "ORANGE", "DEFAULT")) {
                val next = onboarding.dispatch("""{"type":"setTheme","id":"$bad"}""")
                assertNotNull("unknown theme id $bad must be a no-op, not an error", next)
                assertEquals(AccentColor.GREEN, onboarding.selectedTheme)
                assertEquals(before, onboarding.saveJson())
            }
        }
    }

    @Test
    fun setImportModeRoundTripsEveryImportModeAndIgnoresUnknown() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.walkToBackup()
            assertNotNull(onboarding.setShowImportModes(true))
            assertNotNull(onboarding.setImported(true))

            for (mode in ImportMode.entries) {
                val next = onboarding.setImportMode(mode)
                assertNotNull("setImportMode(${mode.name}) must be accepted", next)
                assertEquals(mode, onboarding.selectedImportMode)
                assertEquals(mode.name, onboarding.state.selectedImportModeId)
                assertEquals(mode.name, next?.selectedImportModeId)
                // Choosing a mode never closes the dialog or clears imported.
                assertTrue(onboarding.showImportModes)
                assertTrue(onboarding.imported)
                assertEquals(OnboardingStep.BACKUP, onboarding.step)
            }
            assertNotNull(onboarding.setImportMode(ImportMode.RENAME))
            val before = onboarding.saveJson()
            for (bad in listOf("", "rename", "Rename", "RENAME ", "REPLACE", "replace_same", "OVERWRITE")) {
                val next = onboarding.dispatch("""{"type":"setImportMode","id":"$bad"}""")
                assertNotNull("unknown import mode id $bad must be a no-op", next)
                assertEquals(ImportMode.RENAME, onboarding.selectedImportMode)
                assertEquals(before, onboarding.saveJson())
            }
        }
    }

    @Test
    fun importedAndImportDialogFlow() {
        requireNative()
        OnboardingController().use { onboarding ->
            // The dialog only exists on BACKUP: opening it from WELCOME is ignored.
            assertNotNull(onboarding.setShowImportModes(true))
            assertFalse(onboarding.showImportModes)
            assertEquals(OnboardingStep.WELCOME, onboarding.step)

            onboarding.walkToBackup()
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertFalse(onboarding.imported)
            assertFalse(onboarding.showImportModes)

            // File staged -> dialog opens.
            assertNotNull(onboarding.setShowImportModes(true))
            assertTrue(onboarding.showImportModes)
            assertNotNull(onboarding.setImportMode(ImportMode.RENAME))
            // Import succeeded -> imported is sticky.
            assertNotNull(onboarding.setImported(true))
            assertTrue(onboarding.imported)
            assertTrue(onboarding.showImportModes)

            // Leaving BACKUP closes the dialog but keeps imported and the mode.
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.THEME, onboarding.step)
            assertFalse(onboarding.showImportModes)
            assertTrue(onboarding.imported)
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertFalse(onboarding.showImportModes)
            assertTrue(onboarding.imported)

            // Re-opening and cancelling only closes the dialog.
            assertNotNull(onboarding.setShowImportModes(true))
            assertTrue(onboarding.showImportModes)
            assertNotNull(onboarding.setShowImportModes(false))
            assertFalse(onboarding.showImportModes)
            assertTrue(onboarding.imported)
            assertEquals(ImportMode.RENAME, onboarding.selectedImportMode)

            // setImported(false) is accepted (plain bool); a failed import
            // simply never calls setImported(true).
            assertNotNull(onboarding.setImported(false))
            assertFalse(onboarding.imported)
            assertEquals(ImportMode.RENAME, onboarding.selectedImportMode)
            assertNotNull(onboarding.setShowImportModes(true))
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.THEME, onboarding.step)
            assertFalse(onboarding.showImportModes)
        }
    }

    @Test
    fun setCrossChatMemoryRoundTrips() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.walkToFeatures()
            assertFalse(onboarding.crossChatMemory)
            assertFalse(onboarding.state.crossChatMemory)

            val enabled = onboarding.setCrossChatMemory(true)
            assertNotNull(enabled)
            assertTrue(onboarding.crossChatMemory)
            assertTrue(onboarding.state.crossChatMemory)
            assertEquals(true, enabled?.crossChatMemory)
            assertTrue(onboarding.saveJson().contains("\"crossChatMemory\":true"))

            // Sticky across navigation; only toggling it off clears it.
            assertNotNull(onboarding.previous())
            assertEquals(OnboardingStep.THEME, onboarding.step)
            assertTrue(onboarding.crossChatMemory)
            assertNotNull(onboarding.next())
            assertEquals(OnboardingStep.FEATURES, onboarding.step)
            assertTrue(onboarding.crossChatMemory)

            val disabled = onboarding.setCrossChatMemory(false)
            assertNotNull(disabled)
            assertFalse(onboarding.crossChatMemory)
            assertEquals(false, disabled?.crossChatMemory)
            assertTrue(onboarding.saveJson().contains("\"crossChatMemory\":false"))
        }
    }

    @Test
    fun setThinkingDisplayRoundTripsEveryPolicy() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.walkToFeatures()
            assertEquals(ThinkingDisplaySettings(), onboarding.thinkingDisplay)
            assertEquals(
                ThinkingDisplaySettings(expand = false, during = ThinkingDuring.FULL, after = ThinkingAfter.EXPAND),
                onboarding.thinkingDisplay,
            )

            for (expand in listOf(false, true)) {
                for (during in ThinkingDuring.entries) {
                    for (after in ThinkingAfter.entries) {
                        val settings = ThinkingDisplaySettings(expand, during, after)
                        val next = onboarding.setThinkingDisplay(settings)
                        assertNotNull("setThinkingDisplay($settings) must be accepted", next)
                        assertEquals(settings, onboarding.thinkingDisplay)
                        assertEquals(settings, onboarding.state.thinkingDisplay)
                        assertEquals(settings, next?.thinkingDisplay)
                        val json = onboarding.saveJson()
                        val settingsJson = apiProfileJson.encodeToString(ThinkingDisplaySettings.serializer(), settings)
                        assertTrue(
                            "thinkingDisplay fragment for $settings: $json",
                            json.contains("\"thinkingDisplay\":$settingsJson"),
                        )
                        // Rust round trip: saveJson restores to the same policy.
                        OnboardingController(json).use { restored ->
                            assertEquals(settings, restored.thinkingDisplay)
                            assertEquals(json, restored.saveJson())
                        }
                        // Only the policy changed.
                        assertEquals(OnboardingStep.FEATURES, onboarding.step)
                        assertEquals("sk-test", onboarding.apiKey)
                        assertFalse(onboarding.crossChatMemory)
                    }
                }
            }
        }
    }

    @Test
    fun turningExpandOffKeepsHiddenThinkingChoices() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.walkToFeatures()
            // ThinkingDisplayControls does `thinking.copy(expand = ...)`; the
            // hidden during/after choices survive an off -> on cycle.
            val expanded = ThinkingDisplaySettings(expand = true, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.COLLAPSE)
            val collapsed = ThinkingDisplaySettings(expand = false, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.COLLAPSE)
            assertNotNull(onboarding.setThinkingDisplay(expanded))
            assertEquals(expanded, onboarding.thinkingDisplay)
            assertNotNull(onboarding.setThinkingDisplay(collapsed))
            assertEquals(collapsed, onboarding.thinkingDisplay)
            assertEquals(ThinkingDuring.PARTIAL, onboarding.thinkingDisplay.during)
            assertEquals(ThinkingAfter.COLLAPSE, onboarding.thinkingDisplay.after)
            // The stored value is the raw policy, not effective*(): finish()
            // writes the whole value, just like the old code.
            assertEquals(ThinkingDuring.PARTIAL, onboarding.thinkingDisplay.effectiveDuring())
            assertEquals(ThinkingAfter.COLLAPSE, onboarding.thinkingDisplay.effectiveAfter())
            assertNotNull(onboarding.setThinkingDisplay(expanded))
            assertEquals(expanded, onboarding.thinkingDisplay)
            assertEquals(expanded, onboarding.state.thinkingDisplay)
        }
    }

    @Test
    fun finishSnapshotCarriesEverySettingWritten() {
        requireNative()
        OnboardingController().use { onboarding ->
            onboarding.walkToBackup()
            assertNotNull(onboarding.setModel(DEEPSEEK_PRO))
            assertNotNull(onboarding.setImported(true))
            assertNotNull(onboarding.setShowImportModes(true))
            assertNotNull(onboarding.setImportMode(ImportMode.REPLACE_SAME))
            assertNotNull(onboarding.next())
            assertNotNull(onboarding.setTheme(AccentColor.PURPLE))
            assertNotNull(onboarding.next())
            assertNotNull(onboarding.setCrossChatMemory(true))
            val policy = ThinkingDisplaySettings(true, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE)
            assertNotNull(onboarding.setThinkingDisplay(policy))

            // This is exactly the snapshot OnboardingScreen.finish() reads:
            // setProvider(DEEPSEEK, defaultBaseUrl, selectedModelId),
            // setApiKey(apiKey), setAccentColor(selectedThemeId),
            // setCrossChatMemory(crossChatMemory),
            // setThinkingDisplay(thinkingDisplay), then setOnboardingComplete().
            val snapshot = onboarding.state
            assertEquals(OnboardingStep.FEATURES, onboarding.step)
            assertEquals("sk-test", snapshot.apiKey)
            assertEquals(DEEPSEEK_PRO, snapshot.selectedModelId)
            assertEquals(AccentColor.PURPLE.name, snapshot.selectedThemeId)
            assertEquals("PURPLE", snapshot.selectedThemeId)
            assertTrue(snapshot.crossChatMemory)
            assertEquals(policy, snapshot.thinkingDisplay)
            assertEquals(ThinkingDuring.PARTIAL, snapshot.thinkingDisplay.during)
            assertEquals(ThinkingAfter.COLLAPSE, snapshot.thinkingDisplay.after)
            // The same value SettingsStore.setThinkingDisplay serializes.
            assertEquals(
                apiProfileJson.encodeToString(ThinkingDisplaySettings.serializer(), policy),
                apiProfileJson.encodeToString(ThinkingDisplaySettings.serializer(), snapshot.thinkingDisplay),
            )
            assertTrue(snapshot.imported)
            assertEquals("REPLACE_SAME", snapshot.selectedImportModeId)
            assertEquals(ImportMode.REPLACE_SAME, onboarding.selectedImportMode)
        }
    }

    @Test
    fun saveJsonAndRestoreRoundTrip() {
        requireNative()
        OnboardingController().use { original ->
            original.walkToBackup()
            assertNotNull(original.setApiKey(" sk-test "))
            assertNotNull(original.setModel(DEEPSEEK_PRO))
            assertNotNull(original.setShowImportModes(true))
            assertNotNull(original.setImportMode(ImportMode.REPLACE_SAME))
            assertNotNull(original.setImported(true))
            assertNotNull(original.setTheme(AccentColor.BROWN))
            assertNotNull(original.setCrossChatMemory(true))
            val policy = ThinkingDisplaySettings(false, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE)
            assertNotNull(original.setThinkingDisplay(policy))
            assertEquals(OnboardingStep.BACKUP, original.step)
            assertTrue(original.showImportModes)
            val saved = original.saveJson()

            OnboardingController(saved).use { restored ->
                assertEquals(original.state, restored.state)
                assertEquals(saved, restored.saveJson())
                assertEquals(OnboardingStep.BACKUP, restored.step)
                assertEquals(" sk-test ", restored.apiKey)
                assertEquals(DEEPSEEK_PRO, restored.selectedModel)
                assertEquals(AccentColor.BROWN, restored.selectedTheme)
                assertTrue(restored.showImportModes)
                assertEquals(ImportMode.REPLACE_SAME, restored.selectedImportMode)
                assertTrue(restored.imported)
                assertTrue(restored.crossChatMemory)
                assertEquals(policy, restored.thinkingDisplay)
                // A restored controller is still a live state machine.
                assertNotNull(restored.next())
                assertEquals(OnboardingStep.THEME, restored.step)
                assertFalse(restored.showImportModes)
                assertTrue(restored.imported)
                assertEquals(AccentColor.BROWN, restored.selectedTheme)
                assertTrue(restored.crossChatMemory)
                assertEquals(policy, restored.thinkingDisplay)
            }
        }
    }

    @Test
    fun restoreNormalizesCorruptAndInconsistentSnapshots() {
        requireNative()
        // Blank, malformed, wrong-shape and wrong-type restore JSON start from
        // the Rust defaults instead of throwing.
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "{",
            "[]",
            "null",
            """{"step":1}""",
            """{"apiKey":null}""",
            """{"imported":"yes"}""",
            """{"showImportModes":1}""",
            """{"thinkingDisplay":[]}""",
            """{"thinkingDisplay":null}""",
            """{"thinkingDisplay":{"during":"BOGUS"}}""",
        )) {
            OnboardingController(bad).use { onboarding ->
                assertEquals("restore fallback for $bad", OnboardingStateDto(), onboarding.state)
                assertEquals("restore fallback for $bad", DEFAULT_JSON, onboarding.saveJson())
                assertEquals(OnboardingStep.WELCOME, onboarding.step)
                assertEquals(AccentColor.BLUE, onboarding.selectedTheme)
                assertEquals(ImportMode.MERGE, onboarding.selectedImportMode)
            }
        }

        // Unknown ids fall back per field; valid fields and the raw key are kept.
        OnboardingController(
            """{"step":"bogus","apiKey":" sk-keep ","selectedModelId":"gpt-4","selectedThemeId":"ORANGE","imported":true,"selectedImportModeId":"OVERWRITE","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"BOGUS","after":"BOGUS"}}""",
        ).use { onboarding ->
            assertEquals(OnboardingStep.WELCOME, onboarding.step)
            assertEquals(" sk-keep ", onboarding.apiKey)
            assertEquals("deepseek-flash", onboarding.selectedModel)
            assertEquals(AccentColor.BLUE, onboarding.selectedTheme)
            assertTrue(onboarding.imported)
            assertEquals(ImportMode.MERGE, onboarding.selectedImportMode)
            assertTrue(onboarding.crossChatMemory)
            // expand is a valid bool and stays; only the bad enum ids default.
            assertEquals(
                ThinkingDisplaySettings(expand = true, during = ThinkingDuring.FULL, after = ThinkingAfter.EXPAND),
                onboarding.thinkingDisplay,
            )
        }

        // Inconsistent but well-typed: MODEL without a key -> KEY; the dialog
        // flag only survives on BACKUP; unknown ids and ids fall back.
        OnboardingController(
            """{"step":"model","apiKey":"","showImportModes":true,"selectedThemeId":"ORANGE","selectedModelId":"gpt-4","selectedImportModeId":"OVERWRITE"}""",
        ).use { onboarding ->
            assertEquals(
                OnboardingStateDto(step = "key"),
                onboarding.state,
            )
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("", onboarding.apiKey)
            assertFalse(onboarding.showImportModes)
            assertEquals(AccentColor.BLUE, onboarding.selectedTheme)
            assertEquals("deepseek-flash", onboarding.selectedModel)
            assertEquals(ImportMode.MERGE, onboarding.selectedImportMode)
            assertEquals(ThinkingDisplaySettings(), onboarding.thinkingDisplay)
        }

        // A valid BACKUP snapshot with the dialog open round-trips untouched.
        val backupJson =
            """{"step":"backup","apiKey":" sk-test ","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GRAY","imported":true,"showImportModes":true,"selectedImportModeId":"SYNC_APPLY","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"FULL","after":"EXPAND"}}"""
        OnboardingController(backupJson).use { onboarding ->
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertEquals(" sk-test ", onboarding.apiKey)
            assertEquals(DEEPSEEK_PRO, onboarding.selectedModel)
            assertEquals(AccentColor.GRAY, onboarding.selectedTheme)
            assertTrue(onboarding.imported)
            assertTrue(onboarding.showImportModes)
            assertEquals(ImportMode.SYNC_APPLY, onboarding.selectedImportMode)
            assertTrue(onboarding.crossChatMemory)
            assertEquals(ThinkingDisplaySettings(true, ThinkingDuring.FULL, ThinkingAfter.EXPAND), onboarding.thinkingDisplay)
            assertEquals(backupJson, onboarding.saveJson())
        }
    }

    @Test
    fun closedControllerRejectsDispatchAndKeepsLastState() {
        requireNative()
        val onboarding = OnboardingController()
        assertNotNull(onboarding.next())
        assertNotNull(onboarding.setApiKey("sk-test"))
        assertNotNull(onboarding.setTheme(AccentColor.RED))
        val last = onboarding.saveJson()
        assertFalse(onboarding.closed)

        onboarding.close()
        assertTrue(onboarding.closed)
        assertNull(onboarding.next())
        assertNull(onboarding.previous())
        assertNull(onboarding.setApiKey("sk-other"))
        assertNull(onboarding.setTheme(AccentColor.GRAY))
        assertNull(onboarding.dispatch("""{"type":"next"}"""))
        // The last published snapshot stays readable and saveJson keeps
        // re-encoding it, so a late save cannot crash or resurrect state.
        assertEquals(last, onboarding.saveJson())
        assertEquals(OnboardingStep.KEY, onboarding.step)
        assertEquals("sk-test", onboarding.apiKey)
        assertEquals(AccentColor.RED, onboarding.selectedTheme)

        // close() is idempotent and safe after a rejected dispatch.
        onboarding.close()
        assertTrue(onboarding.closed)
        assertNull(onboarding.dispatch("not json"))
        assertEquals(last, onboarding.saveJson())
    }

    @Test
    fun dispatchRoutesRawEventsAndRejectsMalformedOnes() {
        requireNative()
        OnboardingController().use { onboarding ->
            // The raw JSON event names are the ones the semantic methods build.
            assertNotNull(onboarding.dispatch("""{"type":"next"}"""))
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertNotNull(onboarding.dispatch("""{"type":"setApiKey","value":"sk-raw"}"""))
            assertEquals("sk-raw", onboarding.apiKey)
            // Unknown extra event fields are ignored, like the other wire events.
            assertNotNull(onboarding.dispatch("""{"type":"next","future":true}"""))
            assertEquals(OnboardingStep.MODEL, onboarding.step)
            assertNotNull(onboarding.dispatch("""{"type":"previous"}"""))
            assertEquals(OnboardingStep.KEY, onboarding.step)

            // Malformed events / unknown type / missing or wrong fields /
            // unknown thinking values: null result, state unchanged.
            for (bad in listOf(
                "",
                "not json",
                "{}",
                "[]",
                """{"type":"jump"}""",
                """{"type":"NEXT"}""",
                """{"type":"next_step"}""",
                """{"type":"setModel"}""",
                """{"type":"setTheme","id":1}""",
                """{"type":"setImported","value":"true"}""",
                """{"type":"setShowImportModes"}""",
                """{"type":"setThinkingDisplay","value":{"during":"BOGUS"}}""",
                """{"type":"setThinkingDisplay","value":{}}""",
                """{"type":"setThinkingDisplay","value":null}""",
            )) {
                val before = onboarding.saveJson()
                assertNull("must reject: $bad", onboarding.dispatch(bad))
                assertEquals("rejected event $bad must not change state", before, onboarding.saveJson())
            }
            assertEquals(OnboardingStep.KEY, onboarding.step)
            assertEquals("sk-raw", onboarding.apiKey)

            // Unknown string ids in set events are accepted no-ops: non-null,
            // snapshot unchanged (not an error).
            assertNotNull(onboarding.setModel(DEEPSEEK_PRO))
            val before = onboarding.saveJson()
            for (noop in listOf(
                """{"type":"setModel","id":"gpt-4"}""",
                """{"type":"setTheme","id":"ORANGE"}""",
                """{"type":"setImportMode","id":"OVERWRITE"}""",
            )) {
                assertNotNull("no-op event must return the unchanged snapshot: $noop", onboarding.dispatch(noop))
                assertEquals("no-op event $noop", before, onboarding.saveJson())
            }

            // Raw wire events for the remaining setters use the documented shape.
            assertNotNull(onboarding.dispatch("""{"type":"setTheme","id":"PINK"}"""))
            assertEquals(AccentColor.PINK, onboarding.selectedTheme)
            assertNotNull(onboarding.dispatch("""{"type":"setImportMode","id":"RENAME"}"""))
            assertEquals(ImportMode.RENAME, onboarding.selectedImportMode)
            assertNotNull(onboarding.dispatch("""{"type":"setImported","value":true}"""))
            assertTrue(onboarding.imported)
            assertNotNull(onboarding.dispatch("""{"type":"setCrossChatMemory","value":true}"""))
            assertTrue(onboarding.crossChatMemory)
            assertNotNull(
                onboarding.dispatch(
                    """{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
                ),
            )
            assertEquals(
                ThinkingDisplaySettings(true, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE),
                onboarding.thinkingDisplay,
            )
            assertNotNull(onboarding.dispatch("""{"type":"skipKey"}"""))
            assertEquals(OnboardingStep.BACKUP, onboarding.step)
            assertEquals("", onboarding.apiKey)
        }
    }

    @Test
    fun controllersAreIndependent() {
        requireNative()
        OnboardingController().use { a ->
            OnboardingController().use { b ->
                assertNotNull(a.next())
                assertNotNull(a.setApiKey("sk-a"))
                assertNotNull(a.next())
                assertNotNull(a.setTheme(AccentColor.RED))
                assertNotNull(a.setCrossChatMemory(true))

                // b is untouched by everything a did.
                assertEquals(OnboardingStateDto(), b.state)
                assertEquals(OnboardingStep.WELCOME, b.step)
                assertEquals("", b.apiKey)
                assertEquals(AccentColor.BLUE, b.selectedTheme)
                assertFalse(b.crossChatMemory)

                // Events on b do not reach a.
                assertNotNull(b.next())
                assertNotNull(b.setApiKey("sk-b"))
                assertNotNull(b.setTheme(AccentColor.GRAY))
                assertNotNull(b.setThinkingDisplay(ThinkingDisplaySettings(true, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE)))
                assertEquals(OnboardingStep.MODEL, a.step)
                assertEquals("sk-a", a.apiKey)
                assertEquals(AccentColor.RED, a.selectedTheme)
                assertTrue(a.crossChatMemory)
                assertEquals(ThinkingDisplaySettings(), a.thinkingDisplay)
                assertEquals(OnboardingStep.KEY, b.step)
                assertEquals("sk-b", b.apiKey)
                assertEquals(AccentColor.GRAY, b.selectedTheme)
                assertFalse(b.crossChatMemory)
                assertNotEquals(a.saveJson(), b.saveJson())
            }
            // Closing b never invalidates a.
            assertEquals(OnboardingStep.MODEL, a.step)
            assertNotNull(a.next())
            assertEquals(OnboardingStep.BACKUP, a.step)
            assertEquals("sk-a", a.apiKey)
            assertEquals(AccentColor.RED, a.selectedTheme)
            assertTrue(a.crossChatMemory)
        }
    }
}
