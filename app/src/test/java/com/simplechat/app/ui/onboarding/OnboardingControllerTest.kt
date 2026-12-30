package com.simplechat.app.ui.onboarding

import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.ThinkingAfter
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.DEEPSEEK_PRO
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.theme.AccentColor
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract and behaviour tests for the Kotlin onboarding wizard state
 * machine and controller (formerly Rust `chat_ui::onboarding`, 36 tests) and
 * the former JNI-backed controller tests.
 *
 * Two groups are kept side by side, so every former test has a direct
 * counterpart:
 * 1. the former Rust tests, ported one-for-one under the same camelCase names
 *    (`defaultStateIsWelcomeWithLegacyDefaults` ... `applyJsonAcceptsTheDocumentedWireEvents`);
 * 2. the former controller tests (Kotlin enum/wire consistency, DTO round
 *    trips, wizard walks, import-mode dialog, thinking policy, save/restore,
 *    closed controller, raw dispatch, independent controllers), now pure JVM
 *    with no native library / `assumeTrue`.
 *
 * The wizard snapshot, wire ids and step order are locked against the former
 * Rust contract; strict type checks (`"true"`/`1`/`null`/missing subfields)
 * are asserted explicitly because restore/event parsing no longer goes through
 * serde. The transient `busy` / `error` / `pendingFile` / import progress and
 * the `finish()` SettingsStore writes stay in `OnboardingScreen` /
 * `OnboardingFeedbackController`; `finishSnapshotCarriesEverySettingWritten`
 * locks the values that function reads from the controller.
 */
class OnboardingControllerTest {
    private companion object {
        // Byte-for-byte shapes locked by the former Rust tests
        // (`default_state_is_welcome_with_legacy_defaults` /
        // `state_json_is_locked_and_camel_case` / `event_json_shapes_are_locked`).
        const val DEFAULT_JSON =
            """{"step":"welcome","apiKey":"","selectedModelId":"deepseek-flash","selectedThemeId":"BLUE","imported":false,"showImportModes":false,"selectedImportModeId":"MERGE","crossChatMemory":false,"thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"""

        /** Former Rust `OnboardingStep::ALL`, in Kotlin declaration order. */
        val STEP_WIRES = listOf("welcome", "key", "model", "backup", "theme", "features")

        /** `ModelPage`'s two model ids as the former Rust `OnboardingModel::ALL` listed them. */
        val MODEL_IDS = listOf("deepseek-flash", "deepseek-v4-pro")

        /** Kotlin `AccentColor.entries.map { it.name }`, in declaration order. */
        val THEME_IDS = listOf("BLUE", "GREEN", "RED", "PINK", "PURPLE", "BROWN", "GRAY")

        /** Kotlin `ImportMode.entries.map { it.name }`, in declaration order. */
        val IMPORT_MODE_IDS = listOf("MERGE", "REPLACE_SAME", "RENAME", "SYNC_APPLY")

        const val FULL_FEATURES_JSON =
            """{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GREEN","imported":true,"showImportModes":false,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"""
    }

    private fun OnboardingStateDto.applyJson(json: String): OnboardingStateDto? =
        parseOnboardingEvent(json)?.let { apply(it) }

    private fun OnboardingStateDto.toJson(): String =
        OnboardingJson.encodeToString(OnboardingStateDto.serializer(), this)

    private fun restore(json: String): OnboardingStateDto? = decodeOnboardingState(json)

    private fun state(json: String): OnboardingStateDto =
        requireNotNull(restore(json)) { "bad state $json" }

    private fun event(json: String): OnboardingEvent =
        requireNotNull(parseOnboardingEvent(json)) { "bad event $json" }

    private fun applyChecked(base: OnboardingStateDto, event: OnboardingEvent): OnboardingStateDto {
        val next = base.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        assertEquals("transition must return a normalized snapshot", next, next.normalized())
        return next
    }

    private fun on(base: OnboardingStateDto, json: String): OnboardingStateDto =
        applyChecked(base, event(json))

    private fun stateJson(step: String, apiKey: String): String =
        buildJsonObject {
            put("step", step)
            put("apiKey", apiKey)
        }.toString()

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

    // ════════════════════════════════════════════════════════════════════════
    //  Former Rust tests, ported one-for-one (36)
    // ════════════════════════════════════════════════════════════════════════

    // ── Wire shape ───────────────────────────────────────────────────────────

    @Test
    fun defaultStateIsWelcomeWithLegacyDefaults() {
        val default = OnboardingStateDto()
        assertEquals("welcome", default.step)
        assertEquals("", default.apiKey)
        assertEquals("deepseek-flash", default.selectedModelId)
        assertEquals("deepseek-flash", default.selectedModelId)
        assertEquals("BLUE", default.selectedThemeId)
        assertFalse(default.imported)
        assertFalse(default.showImportModes)
        assertEquals("MERGE", default.selectedImportModeId)
        assertFalse(default.crossChatMemory)
        assertEquals(ThinkingDisplaySettings(), default.thinkingDisplay)
        assertEquals(
            ThinkingDisplaySettings(expand = false, during = ThinkingDuring.FULL, after = ThinkingAfter.EXPAND),
            default.thinkingDisplay,
        )
        assertTrue(default.invariantsHold())
        assertEquals(DEFAULT_JSON, default.toJson())
        assertEquals(default, state(DEFAULT_JSON))
    }

    @Test
    fun stateJsonIsLockedAndCamelCase() {
        val full = OnboardingStateDto(
            step = "features",
            apiKey = "sk-test",
            selectedModelId = "deepseek-v4-pro",
            selectedThemeId = "GREEN",
            imported = true,
            showImportModes = false,
            selectedImportModeId = "RENAME",
            crossChatMemory = true,
            thinkingDisplay = ThinkingDisplaySettings(
                expand = true,
                during = ThinkingDuring.PARTIAL,
                after = ThinkingAfter.COLLAPSE,
            ),
        )
        assertEquals(
            """{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GREEN","imported":true,"showImportModes":false,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
            full.toJson(),
        )
        assertEquals(full, state(full.toJson()))

        // Every step serializes to its documented lowercase wire id, and a
        // default state with just that step round-trips (MODEL needs a key).
        for (step in OnboardingStep.entries) {
            var sample = OnboardingStateDto()
            sample = sample.copy(step = step.wire)
            if (step == OnboardingStep.MODEL) sample = sample.copy(apiKey = "sk-test")
            val json = sample.toJson()
            assertTrue("step prefix of $step: $json", json.startsWith("""{"step":"${step.wire}""""))
            assertEquals(sample, state(json))
        }
    }

    @Test
    fun stepTableMatchesKotlinOnboardingStepOrder() {
        // Sole source of truth: entries order, wire id and lowercase name agree.
        val table = listOf(
            "welcome" to OnboardingStep.WELCOME,
            "key" to OnboardingStep.KEY,
            "model" to OnboardingStep.MODEL,
            "backup" to OnboardingStep.BACKUP,
            "theme" to OnboardingStep.THEME,
            "features" to OnboardingStep.FEATURES,
        )
        assertEquals(6, OnboardingStep.entries.size)
        assertEquals(6, table.size)
        for ((index, pair) in table.withIndex()) {
            val (wire, step) = pair
            assertEquals("entries order at $index", step, OnboardingStep.entries[index])
            assertEquals("wire of $step", wire, step.wire)
            assertEquals("wire is the lowercase enum name", wire, step.name.lowercase())
            assertEquals("fromWire($wire)", step, OnboardingStep.fromWire(wire))
        }
        for (bad in listOf("", "Welcome", "WELCOME", "welcome ", "intro", "models", " ", "models ")) {
            assertEquals("fromWire($bad)", OnboardingStep.WELCOME, OnboardingStep.fromWire(bad))
        }
        // Declaration order drives the progress indicator and slide direction.
        assertEquals(
            listOf("welcome", "key", "model", "backup", "theme", "features"),
            OnboardingStep.entries.map { it.wire },
        )
    }

    @Test
    fun modelTableMatchesKotlinModelOptions() {
        val table = listOf(
            "deepseek-flash" to "deepseek-flash",
            "deepseek-v4-pro" to "deepseek-v4-pro",
        )
        assertEquals(2, OnboardingController.MODEL_IDS.size)
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), OnboardingController.MODEL_IDS)
        assertEquals(ProviderKind.DEEPSEEK.defaultModel, OnboardingController.MODEL_IDS.first())
        assertEquals(DEEPSEEK_FLASH, OnboardingController.MODEL_IDS.first())
        assertEquals(DEEPSEEK_PRO, OnboardingController.MODEL_IDS.last())
        assertEquals("deepseek-flash", DEEPSEEK_FLASH)
        assertEquals("deepseek-v4-pro", DEEPSEEK_PRO)
        assertEquals(2, OnboardingController.MODEL_IDS.toSet().size)
        assertEquals(table.map { it.first }, OnboardingController.MODEL_IDS)
        assertEquals("deepseek-flash", OnboardingStateDto().selectedModelId)
        // Unknown ids are ignored (the wizard selection stays on its value).
        val base = state("""{"step":"model","apiKey":"sk-test","selectedModelId":"deepseek-flash"}""")
        for (bad in listOf("", " ", "deepseek", "deepseek-v4-flash", "deepseek-v4-pro ", "DEEPSEEK-FLASH", "DEEPSEEK-V4-PRO", "gpt-4")) {
            assertEquals("invalid model id $bad", base, applyChecked(base, OnboardingEvent.SetModel(bad)))
        }
    }

    @Test
    fun themeIdsAreTheKotlinAccentColorNames() {
        val expected = listOf("BLUE", "GREEN", "RED", "PINK", "PURPLE", "BROWN", "GRAY")
        assertEquals(7, AccentColor.entries.size)
        assertEquals(expected, AccentColor.entries.map { it.name })
        for ((wire, color) in expected.zip(AccentColor.entries)) {
            assertEquals("accentColorFromWire($wire)", color, accentColorFromWire(wire))
            assertEquals("accentColorFromWire($wire).name", wire, accentColorFromWire(wire).name)
        }
        // The old `mutableStateOf(AccentColor.BLUE)` default.
        assertEquals(AccentColor.BLUE, accentColorFromWire("BLUE"))
        for (bad in listOf("", "blue", "Blue", "BLUE ", "ORANGE", "DEFAULT")) {
            assertEquals("accentColorFromWire($bad)", AccentColor.BLUE, accentColorFromWire(bad))
        }
    }

    @Test
    fun importModeIdsAreTheKotlinImportModeNames() {
        val expected = listOf("MERGE", "REPLACE_SAME", "RENAME", "SYNC_APPLY")
        assertEquals(4, ImportMode.entries.size)
        assertEquals(expected, ImportMode.entries.map { it.name })
        for ((wire, mode) in expected.zip(ImportMode.entries)) {
            assertEquals("importModeFromWire($wire)", mode, importModeFromWire(wire))
            assertEquals("importModeFromWire($wire).name", wire, importModeFromWire(wire).name)
        }
        // The old `mutableStateOf(ImportMode.MERGE)` default.
        assertEquals(ImportMode.MERGE, importModeFromWire("MERGE"))
        for (bad in listOf("", "merge", "Merge", "MERGE ", "REPLACE", "replace_same", "OVERWRITE")) {
            assertEquals("importModeFromWire($bad)", ImportMode.MERGE, importModeFromWire(bad))
        }
    }

    @Test
    fun thinkingDisplayIdsMatchKotlinSerialization() {
        // Kotlin: `apiProfileJson.encodeToString(ThinkingDisplaySettings())`
        // (encodeDefaults = true) is exactly this JSON.
        assertEquals(
            """{"expand":false,"during":"FULL","after":"EXPAND"}""",
            apiProfileJson.encodeToString(ThinkingDisplaySettings.serializer(), ThinkingDisplaySettings()),
        )
        assertEquals(
            """{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}""",
            apiProfileJson.encodeToString(
                ThinkingDisplaySettings.serializer(),
                ThinkingDisplaySettings(expand = true, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.COLLAPSE),
            ),
        )
        // Enum names equal the old ThinkingDuring.name / ThinkingAfter.name.
        assertEquals(listOf("FULL", "PARTIAL"), ThinkingDuring.entries.map { it.name })
        assertEquals(listOf("EXPAND", "COLLAPSE"), ThinkingAfter.entries.map { it.name })
        for (during in ThinkingDuring.entries) {
            for (after in ThinkingAfter.entries) {
                val value = ThinkingDisplaySettings(expand = true, during = during, after = after)
                val json = apiProfileJson.encodeToString(ThinkingDisplaySettings.serializer(), value)
                assertEquals(
                    """{"expand":true,"during":"${during.name}","after":"${after.name}"}""",
                    json,
                )
                assertEquals(
                    value,
                    apiProfileJson.decodeFromString(ThinkingDisplaySettings.serializer(), json),
                )
            }
        }
        // The default is `ThinkingDisplaySettings()` (expand off, FULL, EXPAND),
        // not the legacy `autoCollapseThinking = true` migration.
        assertFalse(ThinkingDisplaySettings().expand)
        assertEquals(ThinkingDuring.FULL, ThinkingDisplaySettings().during)
        assertEquals(ThinkingAfter.EXPAND, ThinkingDisplaySettings().after)
    }

    @Test
    fun eventJsonShapesAreLocked() {
        val cases: List<Pair<OnboardingEvent, String>> = listOf(
            OnboardingEvent.Next to """{"type":"next"}""",
            OnboardingEvent.Previous to """{"type":"previous"}""",
            OnboardingEvent.SkipKey to """{"type":"skipKey"}""",
            OnboardingEvent.SetApiKey("sk- test ") to """{"type":"setApiKey","value":"sk- test "}""",
            OnboardingEvent.SetModel("deepseek-v4-pro") to """{"type":"setModel","id":"deepseek-v4-pro"}""",
            OnboardingEvent.SetTheme("GREEN") to """{"type":"setTheme","id":"GREEN"}""",
            OnboardingEvent.SetImported(true) to """{"type":"setImported","value":true}""",
            OnboardingEvent.SetShowImportModes(true) to """{"type":"setShowImportModes","value":true}""",
            OnboardingEvent.SetImportMode("RENAME") to """{"type":"setImportMode","id":"RENAME"}""",
            OnboardingEvent.SetCrossChatMemory(true) to """{"type":"setCrossChatMemory","value":true}""",
            OnboardingEvent.SetThinkingDisplay(
                ThinkingDisplaySettings(expand = true, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.COLLAPSE),
            ) to """{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
        )
        for ((expectedEvent, json) in cases) {
            assertEquals(json, expectedEvent, event(json))
        }
        // Unknown extra event fields are ignored by the parser, like the other
        // wire events; they never change the transition.
        assertEquals(OnboardingEvent.Next, event("""{"type":"next","future":true}"""))
        assertEquals(
            OnboardingEvent.SetModel("deepseek-v4-pro"),
            event("""{"type":"setModel","id":"deepseek-v4-pro","future":1}"""),
        )
        assertEquals(
            OnboardingEvent.SetThinkingDisplay(
                ThinkingDisplaySettings(expand = false, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.EXPAND),
            ),
            event(
                """{"type":"setThinkingDisplay","value":{"expand":false,"during":"PARTIAL","after":"EXPAND"},"future":[1,2]}""",
            ),
        )
        // The wire forms build the same events as the controller's typed methods.
        assertEquals(OnboardingEvent.SetApiKey("sk-raw"), event("""{"type":"setApiKey","value":"sk-raw"}"""))
        assertEquals(OnboardingEvent.SetTheme("PINK"), event("""{"type":"setTheme","id":"PINK"}"""))
        assertEquals(OnboardingEvent.SetImportMode("SYNC_APPLY"), event("""{"type":"setImportMode","id":"SYNC_APPLY"}"""))
    }

    @Test
    fun eventJsonRejectsUnknownTypesAndWrongShapes() {
        val base = state(
            """{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"PURPLE","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
        )
        val expected = base.copy()
        for (bad in listOf(
            "",
            "not json",
            "{",
            "[]",
            "null",
            "0",
            """"next"""",
            "{}",
            """{"type":"jump"}""",
            """{"type":"NEXT"}""",
            """{"type":"next","value":1} trailing""",
            """{"type":"next_step"}""",
            """{"type":7}""",
            """{"type":null}""",
            """{"type":"setApiKey"}""",
            """{"type":"setApiKey","value":null}""",
            """{"type":"setApiKey","value":1}""",
            """{"type":"setApiKey","value":true}""",
            """{"type":"setModel"}""",
            """{"type":"setModel","id":null}""",
            """{"type":"setModel","id":1}""",
            """{"type":"setTheme"}""",
            """{"type":"setTheme","id":null}""",
            """{"type":"setTheme","id":[]}""",
            """{"type":"setImported"}""",
            """{"type":"setImported","value":null}""",
            """{"type":"setImported","value":1}""",
            """{"type":"setImported","value":"true"}""",
            """{"type":"setShowImportModes"}""",
            """{"type":"setShowImportModes","value":1}""",
            """{"type":"setShowImportModes","value":"true"}""",
            """{"type":"setShowImportModes","value":null}""",
            """{"type":"setImportMode"}""",
            """{"type":"setImportMode","id":null}""",
            """{"type":"setCrossChatMemory"}""",
            """{"type":"setCrossChatMemory","value":null}""",
            """{"type":"setCrossChatMemory","value":"true"}""",
            """{"type":"setThinkingDisplay"}""",
            """{"type":"setThinkingDisplay","value":null}""",
            """{"type":"setThinkingDisplay","value":[]}""",
            """{"type":"setThinkingDisplay","value":"FULL"}""",
            """{"type":"setThinkingDisplay","value":{}}""",
            """{"type":"setThinkingDisplay","value":{"expand":true}}""",
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"FULL"}}""",
            """{"type":"setThinkingDisplay","value":{"during":"FULL","after":"EXPAND"}}""",
            """{"type":"setThinkingDisplay","value":{"expand":"true","during":"FULL","after":"EXPAND"}}""",
            """{"type":"setThinkingDisplay","value":{"expand":1,"during":"FULL","after":"EXPAND"}}""",
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"BOGUS","after":"EXPAND"}}""",
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"FULL","after":"HIDDEN"}}""",
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"full","after":"EXPAND"}}""",
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"FULL","after":"EXPAND"},"extra":1,"value2":2} trailing""",
        )) {
            assertNull("bad event must be rejected: $bad", base.applyJson(bad))
            assertEquals("rejected event mutated state: $bad", expected, base)
        }
    }

    // ── Navigation ───────────────────────────────────────────────────────────

    @Test
    fun nextWalksTheHappyPathWithAKey() {
        var cursor = OnboardingStateDto()
        cursor = on(cursor, """{"type":"next"}""")
        assertEquals(OnboardingStep.KEY, OnboardingStep.fromWire(cursor.step))
        cursor = on(cursor, """{"type":"setApiKey","value":"sk-test"}""")
        cursor = on(cursor, """{"type":"next"}""")
        assertEquals(OnboardingStep.MODEL, OnboardingStep.fromWire(cursor.step))
        cursor = on(cursor, """{"type":"next"}""")
        assertEquals(OnboardingStep.BACKUP, OnboardingStep.fromWire(cursor.step))
        cursor = on(cursor, """{"type":"next"}""")
        assertEquals(OnboardingStep.THEME, OnboardingStep.fromWire(cursor.step))
        cursor = on(cursor, """{"type":"next"}""")
        assertEquals(OnboardingStep.FEATURES, OnboardingStep.fromWire(cursor.step))
    }

    @Test
    fun nextFromKeyWithoutAKeySkipsModelToBackup() {
        for (blank in listOf("", " ", "   ", "\t\n", "\u00A0")) {
            val key = state(stateJson("key", blank))
            val next = applyChecked(key, event("""{"type":"next"}"""))
            assertEquals("blank key $blank", OnboardingStep.BACKUP, OnboardingStep.fromWire(next.step))
            assertEquals(blank, next.apiKey)
        }
        // Even one visible character counts, matching Kotlin's isNotBlank().
        val keyed = state("""{"step":"key","apiKey":" x "}""")
        assertEquals(OnboardingStep.MODEL, OnboardingStep.fromWire(on(keyed, """{"type":"next"}""").step))
    }

    @Test
    fun nextStaysOnFeatures() {
        val features = state(FULL_FEATURES_JSON)
        val next = applyChecked(features, event("""{"type":"next"}"""))
        assertEquals(features, next)
        assertEquals(features, applyChecked(next, event("""{"type":"next"}""")))
        assertEquals("features", next.step)
    }

    @Test
    fun previousReversesTheHappyPath() {
        val keyed = state(FULL_FEATURES_JSON)
        var cursor = keyed.copy()
        for (expected in listOf(
            OnboardingStep.THEME,
            OnboardingStep.BACKUP,
            OnboardingStep.MODEL,
            OnboardingStep.KEY,
            OnboardingStep.WELCOME,
            OnboardingStep.WELCOME,
        )) {
            cursor = applyChecked(cursor, event("""{"type":"previous"}"""))
            assertEquals("previous walk", expected, OnboardingStep.fromWire(cursor.step))
            // previous() only changed the step; nothing was cleared or reset.
            assertEquals("sk-test", cursor.apiKey)
            assertEquals("deepseek-v4-pro", cursor.selectedModelId)
            assertEquals("GREEN", cursor.selectedThemeId)
            assertTrue(cursor.imported)
            assertEquals("RENAME", cursor.selectedImportModeId)
            assertTrue(cursor.crossChatMemory)
            assertEquals(ThinkingDisplaySettings(expand = true, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.COLLAPSE), cursor.thinkingDisplay)
        }
        // The last back press left the whole state at its original values
        // except for the step.
        assertEquals(keyed.copy(step = "welcome"), cursor)
    }

    @Test
    fun previousFromBackupDependsOnWhetherAKeyIsPresent() {
        val keyed = state("""{"step":"backup","apiKey":"sk-test"}""")
        assertEquals(OnboardingStep.MODEL, OnboardingStep.fromWire(applyChecked(keyed, event("""{"type":"previous"}""")).step))
        for (blank in listOf("", " ", "   ", "\t\n")) {
            val key = state(stateJson("backup", blank))
            val previous = applyChecked(key, event("""{"type":"previous"}"""))
            assertEquals("blank key $blank", OnboardingStep.KEY, OnboardingStep.fromWire(previous.step))
            assertEquals(blank, previous.apiKey)
            // BACKUP without a key is a legal skip-key state.
            assertTrue(key.invariantsHold())
        }
        // And next from BACKUP always goes to THEME, key or not.
        assertEquals(
            OnboardingStep.THEME,
            OnboardingStep.fromWire(applyChecked(keyed, event("""{"type":"next"}""")).step),
        )
        assertEquals(
            OnboardingStep.THEME,
            OnboardingStep.fromWire(applyChecked(state("""{"step":"backup","apiKey":""}"""), event("""{"type":"next"}""")).step),
        )
    }

    @Test
    fun skipKeyClearsKeyAndEntersBackupOnlyFromKey() {
        val typed = state(
            """{"step":"key","apiKey":"sk-remove","selectedThemeId":"GREEN","crossChatMemory":true}""",
        )
        val skipped = applyChecked(typed, event("""{"type":"skipKey"}"""))
        assertEquals(
            state("""{"step":"backup","apiKey":"","selectedThemeId":"GREEN","crossChatMemory":true}"""),
            skipped,
        )
        assertEquals("backup", skipped.step)
        assertEquals("", skipped.apiKey)
        assertTrue(skipped.invariantsHold())
        // Back from the skipped key page lands on KEY with the key still empty.
        val back = applyChecked(skipped, event("""{"type":"previous"}"""))
        assertEquals("key", back.step)
        assertEquals("", back.apiKey)

        // With no key typed the link is still a plain KEY -> BACKUP jump.
        val empty = state("""{"step":"key","apiKey":"  "}""")
        val skippedEmpty = applyChecked(empty, event("""{"type":"skipKey"}"""))
        assertEquals(state("""{"step":"backup","apiKey":""}"""), skippedEmpty)

        // The "Later" link only exists on KEY. From elsewhere the event is a
        // true no-op: neither the step nor the key changes.
        for (base in listOf(
            state("""{"step":"welcome","apiKey":"sk-keep"}"""),
            state("""{"step":"model","apiKey":"sk-keep"}"""),
            state("""{"step":"backup","apiKey":"sk-keep"}"""),
            state("""{"step":"theme","apiKey":"sk-keep"}"""),
            state("""{"step":"features","apiKey":"sk-keep"}"""),
        )) {
            val next = applyChecked(base, event("""{"type":"skipKey"}"""))
            assertEquals("skipKey must be ignored from ${base.step}", base, next)
            assertEquals("sk-keep", next.apiKey)
        }
    }

    @Test
    fun navigationDoesNotMutateTheReceiver() {
        val base = state("""{"step":"key","apiKey":"sk-test","selectedThemeId":"RED"}""")
        val snapshot = base.copy()
        for (json in listOf(
            """{"type":"next"}""",
            """{"type":"previous"}""",
            """{"type":"skipKey"}""",
        )) {
            on(base, json)
            assertEquals(base, snapshot)
        }
        on(base, """{"type":"setTheme","id":"GRAY"}""")
        assertEquals("RED", base.selectedThemeId)
    }

    // ── Setters ──────────────────────────────────────────────────────────────

    @Test
    fun setApiKeyIsStoredVerbatim() {
        var cursor = OnboardingStateDto()
        cursor = applyChecked(cursor, OnboardingEvent.SetApiKey("  sk-partial  "))
        assertEquals("  sk-partial  ", cursor.apiKey)
        assertEquals("welcome", cursor.step)
        cursor = on(cursor, """{"type":"next"}""")
        assertEquals("key", cursor.step)
        // A non-blank key (even with surrounding whitespace) advances to MODEL;
        // the state machine never trims or rewrites it, and verifyKey() keeps
        // validating the format on the Kotlin side.
        cursor = on(cursor, """{"type":"next"}""")
        assertEquals("model", cursor.step)
        assertEquals("  sk-partial  ", cursor.apiKey)

        // Arbitrary partial input is accepted while typing, e.g. "not-a-key".
        val raw = applyChecked(OnboardingStateDto(), OnboardingEvent.SetApiKey("not-a-key"))
        assertEquals("not-a-key", raw.apiKey)
        assertTrue(raw.invariantsHold())
        // Empty and whitespace-only values are stored raw as well.
        assertEquals("", applyChecked(raw, OnboardingEvent.SetApiKey("")).apiKey)
        assertEquals("   ", applyChecked(raw, OnboardingEvent.SetApiKey("   ")).apiKey)
    }

    @Test
    fun setApiKeyClearingOnModelFallsBackToKey() {
        val model = state("""{"step":"model","apiKey":"sk-test","selectedThemeId":"GREEN"}""")
        for (blank in listOf("", " ", "   ", "\t\n")) {
            val next = applyChecked(model, OnboardingEvent.SetApiKey(blank))
            assertEquals("blank $blank", OnboardingStep.KEY, OnboardingStep.fromWire(next.step))
            // The raw text is still kept exactly; only the step is repaired.
            assertEquals(blank, next.apiKey)
            assertEquals("GREEN", next.selectedThemeId)
            assertTrue(next.invariantsHold())
            // From KEY the wizard now follows the skip-key branch.
            val previous = applyChecked(next, event("""{"type":"previous"}"""))
            assertEquals("welcome", previous.step)
            val forward = applyChecked(next, event("""{"type":"next"}"""))
            assertEquals("backup", forward.step)
            // The repaired state round-trips through the wire shape.
            assertEquals(next, state(next.toJson()))
        }
        // A non-blank replacement keeps MODEL.
        val replaced = applyChecked(model, OnboardingEvent.SetApiKey("sk-again"))
        assertEquals("model", replaced.step)
        assertEquals("sk-again", replaced.apiKey)
        assertTrue(replaced.invariantsHold())
    }

    @Test
    fun setModelAcceptsBothWizardModelsAndIgnoresUnknown() {
        val base = state("""{"step":"model","apiKey":"sk-test","selectedModelId":"deepseek-flash"}""")
        assertEquals("deepseek-flash", base.selectedModelId)
        val pro = applyChecked(base, OnboardingEvent.SetModel("deepseek-v4-pro"))
        assertEquals("deepseek-v4-pro", pro.selectedModelId)
        assertTrue(pro.toJson().contains(""""selectedModelId":"deepseek-v4-pro""""))
        // Same through the wire event and back to Flash.
        val proWire = on(base, """{"type":"setModel","id":"deepseek-v4-pro"}""")
        assertEquals(pro, proWire)
        val flash = on(pro, """{"type":"setModel","id":"deepseek-flash"}""")
        assertEquals("deepseek-flash", flash.selectedModelId)
        // Unknown ids are ignored; the previous selection (and everything else)
        // is returned unchanged.
        for (bad in listOf(
            "",
            " ",
            "gpt-4",
            "deepseek",
            "deepseek-v4-flash",
            "deepseek-v4-pro ",
            " deepseek-v4-pro",
            "DEEPSEEK-V4-PRO",
            "DeepSeekPro",
        )) {
            assertEquals("invalid model id $bad", pro, applyChecked(pro, OnboardingEvent.SetModel(bad)))
        }
        // The receiver was never mutated.
        assertEquals("deepseek-flash", base.selectedModelId)
    }

    @Test
    fun setThemeAcceptsEveryAccentColorAndIgnoresUnknown() {
        val base = state(
            """{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"BLUE","selectedImportModeId":"RENAME"}""",
        )
        for (theme in AccentColor.entries) {
            val next = applyChecked(base, OnboardingEvent.SetTheme(theme.name))
            assertEquals(theme.name, next.selectedThemeId)
            assertEquals(theme, accentColorFromWire(next.selectedThemeId))
            assertEquals(theme.name, accentColorFromWire(next.selectedThemeId).name)
            assertEquals(theme.name, state(next.toJson()).selectedThemeId)
            // Choosing a theme touches nothing else.
            assertEquals("features", next.step)
            assertEquals("deepseek-v4-pro", next.selectedModelId)
            assertEquals("RENAME", next.selectedImportModeId)
        }
        val baseAgain = base.copy()
        for (bad in listOf("", "blue", "Blue", "BLUE ", " ORANGE", "ORANGE", "DEFAULT")) {
            val next = applyChecked(base, OnboardingEvent.SetTheme(bad))
            assertEquals("invalid theme id $bad", base, next)
        }
        assertEquals(baseAgain, base)
    }

    @Test
    fun setImportModeAcceptsEveryImportModeAndIgnoresUnknown() {
        val base = state(
            """{"step":"backup","apiKey":"sk-test","imported":true,"showImportModes":true,"selectedImportModeId":"MERGE"}""",
        )
        for (mode in ImportMode.entries) {
            val next = applyChecked(base, OnboardingEvent.SetImportMode(mode.name))
            assertEquals(mode.name, next.selectedImportModeId)
            assertEquals(mode, importModeFromWire(next.selectedImportModeId))
            assertEquals(mode.name, state(next.toJson()).selectedImportModeId)
            // Picking a mode never closes the dialog or resets `imported`.
            assertTrue(next.showImportModes)
            assertTrue(next.imported)
            assertEquals("backup", next.step)
        }
        val baseAgain = base.copy()
        for (bad in listOf(
            "",
            "merge",
            "Merge",
            "MERGE ",
            "REPLACE",
            "replace_same",
            "SYNC",
            "SYNC_APPLY ",
            "OVERWRITE",
        )) {
            val next = applyChecked(base, OnboardingEvent.SetImportMode(bad))
            assertEquals("invalid import mode id $bad", base, next)
        }
        assertEquals(baseAgain, base)
    }

    @Test
    fun setImportedAndShowImportModesTrackTheBackupFlow() {
        // BackupPage: staging a picked file opens the mode dialog; confirming
        // closes it and starts the import; success sets `imported = true`.
        var cursor = state("""{"step":"backup","apiKey":"sk-test"}""")
        cursor = on(cursor, """{"type":"setShowImportModes","value":true}""")
        assertTrue(cursor.showImportModes)
        cursor = on(cursor, """{"type":"setImportMode","id":"RENAME"}""")
        cursor = on(cursor, """{"type":"setImported","value":true}""")
        assertTrue(cursor.imported)
        assertTrue(cursor.showImportModes)
        assertEquals("RENAME", cursor.selectedImportModeId)

        // Leaving BACKUP (even through next/previous) closes the dialog and
        // keeps `imported`.
        val theme = on(cursor, """{"type":"next"}""")
        assertEquals("theme", theme.step)
        assertFalse(theme.showImportModes)
        assertTrue(theme.imported)
        val backup = on(theme, """{"type":"previous"}""")
        assertEquals("backup", backup.step)
        assertFalse(backup.showImportModes)
        assertTrue(backup.imported)

        // Cancelling the dialog only closes it: `imported` stays true and the
        // last chosen mode is remembered for the next attempt.
        val reopened = on(backup, """{"type":"setShowImportModes","value":true}""")
        assertTrue(reopened.showImportModes)
        val cancelled = on(reopened, """{"type":"setShowImportModes","value":false}""")
        assertFalse(cancelled.showImportModes)
        assertTrue(cancelled.imported)
        assertEquals("RENAME", cancelled.selectedImportModeId)
        // `setImported(false)` is allowed (the old `imported` var was a plain
        // bool; a failed re-import never sets it, but a test/reset may).
        assertFalse(on(cancelled, """{"type":"setImported","value":false}""").imported)
        assertTrue(cancelled.imported)
    }

    @Test
    fun showImportModesOnlySticksOnBackup() {
        for (step in OnboardingStep.entries) {
            var base = OnboardingStateDto()
            base = base.copy(step = step.wire)
            if (step == OnboardingStep.MODEL) base = base.copy(apiKey = "sk-test")
            assertTrue("base for $step", base.invariantsHold())
            val next = applyChecked(base, event("""{"type":"setShowImportModes","value":true}"""))
            assertEquals("step must not change from $step", step.wire, next.step)
            assertEquals("dialog visibility from $step", step == OnboardingStep.BACKUP, next.showImportModes)
            assertTrue(next.invariantsHold())
            // The wire/save round trip keeps the normalized flag.
            assertEquals(next, state(next.toJson()))
        }
        // On BACKUP it is a normal boolean both ways.
        val backup = state("""{"step":"backup","apiKey":"sk-test"}""")
        val opened = applyChecked(backup, event("""{"type":"setShowImportModes","value":true}"""))
        assertTrue(opened.showImportModes)
        val closed = applyChecked(opened, event("""{"type":"setShowImportModes","value":false}"""))
        assertFalse(closed.showImportModes)
    }

    @Test
    fun setCrossChatMemoryRoundTrips() {
        val base = state("""{"step":"features","apiKey":"sk-test"}""")
        assertFalse(base.crossChatMemory)
        val enabled = on(base, """{"type":"setCrossChatMemory","value":true}""")
        assertTrue(enabled.crossChatMemory)
        assertTrue(enabled.toJson().contains(""""crossChatMemory":true"""))
        assertEquals(enabled, state(enabled.toJson()))
        // Sticky across navigation; only toggling it off clears it.
        val theme = on(enabled, """{"type":"previous"}""")
        assertEquals("theme", theme.step)
        assertTrue(theme.crossChatMemory)
        val features = on(theme, """{"type":"next"}""")
        assertTrue(features.crossChatMemory)
        val disabled = on(features, """{"type":"setCrossChatMemory","value":false}""")
        assertFalse(disabled.crossChatMemory)
        assertEquals(base, disabled)
    }

    @Test
    fun setThinkingDisplayRoundTripsEveryPolicy() {
        val base = state("""{"step":"features","apiKey":"sk-test"}""")
        assertEquals(ThinkingDisplaySettings(), base.thinkingDisplay)
        for (expand in listOf(false, true)) {
            for (during in ThinkingDuring.entries) {
                for (after in ThinkingAfter.entries) {
                    val value = ThinkingDisplaySettings(expand, during, after)
                    val event = OnboardingEvent.SetThinkingDisplay(value)
                    val next = applyChecked(base, event)
                    assertEquals("set $value", value, next.thinkingDisplay)
                    assertEquals("round trip $value", value, state(next.toJson()).thinkingDisplay)
                    // Setting the same policy again is a no-op.
                    assertEquals(next, applyChecked(next, event))
                    // Only the policy changed.
                    assertEquals("features", next.step)
                    assertEquals("sk-test", next.apiKey)
                    // The wire enum names are Kotlin's enum names.
                    val json = next.toJson()
                    assertTrue(
                        "thinkingDisplay fragment for $value: $json",
                        json.contains(
                            """"thinkingDisplay":{"expand":$expand,"during":"${during.name}","after":"${after.name}"}""",
                        ),
                    )
                }
            }
        }
        // Raw wire event matches the typed event.
        val viaJson = on(
            base,
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
        )
        assertEquals(
            ThinkingDisplaySettings(expand = true, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.COLLAPSE),
            viaJson.thinkingDisplay,
        )
    }

    @Test
    fun turningExpandOffKeepsHiddenThinkingChoices() {
        // ThinkingDisplayControls does `thinking.copy(expand = false)` and
        // `copy(expand = true)`: the hidden during/after choices must survive a
        // full off/on cycle, because finish() writes the whole value.
        val custom = state(
            """{"step":"features","apiKey":"sk-test","thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
        )
        val off = on(
            custom,
            """{"type":"setThinkingDisplay","value":{"expand":false,"during":"PARTIAL","after":"COLLAPSE"}}""",
        )
        assertFalse(off.thinkingDisplay.expand)
        assertEquals(ThinkingDuring.PARTIAL, off.thinkingDisplay.during)
        assertEquals(ThinkingAfter.COLLAPSE, off.thinkingDisplay.after)
        val onAgain = on(
            off,
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
        )
        assertEquals(custom, onAgain)
    }

    @Test
    fun invalidSetIdsAreIgnoredButAccepted() {
        // Unknown string ids in otherwise well-formed set events are a no-op,
        // not a rejected event: dispatch returns the unchanged snapshot instead
        // of null.
        val base = state(
            """{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"PURPLE","selectedImportModeId":"RENAME","crossChatMemory":true}""",
        )
        for (bad in listOf(
            """{"type":"setModel","id":"gpt-4"}""",
            """{"type":"setModel","id":""}""",
            """{"type":"setTheme","id":"ORANGE"}""",
            """{"type":"setTheme","id":"blue"}""",
            """{"type":"setImportMode","id":"OVERWRITE"}""",
            """{"type":"setImportMode","id":"rename"}""",
        )) {
            val next = requireNotNull(base.applyJson(bad)) { "no-op event must be accepted: $bad" }
            assertEquals("no-op event $bad", base, next)
        }
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    @Test
    fun restoreRoundTripsSavedSnapshots() {
        val samples = listOf(
            OnboardingStateDto(),
            state("""{"step":"key","apiKey":"sk-test"}"""),
            state(
                """{"step":"model","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","selectedThemeId":"PURPLE","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""",
            ),
            state(
                """{"step":"backup","apiKey":"sk-test","imported":true,"showImportModes":true,"selectedImportModeId":"REPLACE_SAME"}""",
            ),
            state(
                """{"step":"backup","apiKey":"","imported":false,"showImportModes":true,"selectedImportModeId":"SYNC_APPLY"}""",
            ),
            state(
                """{"step":"theme","apiKey":"sk-test","selectedThemeId":"GRAY","crossChatMemory":true,"thinkingDisplay":{"expand":false,"during":"PARTIAL","after":"COLLAPSE"}}""",
            ),
            state(
                """{"step":"features","apiKey":" sk-test ","selectedModelId":"deepseek-v4-pro","selectedThemeId":"GREEN","imported":true,"selectedImportModeId":"RENAME","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"FULL","after":"EXPAND"}}""",
            ),
        )
        for (sample in samples) {
            val json = sample.toJson()
            val restored = state(json)
            assertEquals("round trip of $json", sample, restored)
            assertTrue(restored.invariantsHold())
            assertEquals(json, restored.toJson())
        }
        assertEquals(OnboardingStateDto(), state(DEFAULT_JSON))
    }

    @Test
    fun restoreTreatsBlankStringsAsDefault() {
        for (blank in listOf("", "   ", "\n\t  \r\n")) {
            assertEquals("blank restore $blank", OnboardingStateDto(), restore(blank))
        }
    }

    @Test
    fun restoreRejectsMalformedOrWrongShapedJson() {
        for (bad in listOf(
            "not json",
            "{",
            "null",
            "[]",
            """["welcome","", "deepseek-flash", "BLUE", false, false, "MERGE", false, {"expand":false,"during":"FULL","after":"EXPAND"}]""",
            """"welcome"""",
            "0",
            "true",
            """{"step":"welcome"} trailing""",
            """{"step":null}""",
            """{"step":1}""",
            """{"step":["welcome"]}""",
            """{"step":{}}""",
            """{"apiKey":null}""",
            """{"apiKey":1}""",
            """{"apiKey":[]}""",
            """{"apiKey":{}}""",
            """{"selectedModelId":null}""",
            """{"selectedModelId":1}""",
            """{"selectedModelId":true}""",
            """{"selectedModelId":[]}""",
            """{"selectedThemeId":null}""",
            """{"selectedThemeId":1}""",
            """{"selectedThemeId":{}}""",
            """{"imported":null}""",
            """{"imported":"true"}""",
            """{"imported":1}""",
            """{"imported":1.0}""",
            """{"imported":[]}""",
            """{"showImportModes":null}""",
            """{"showImportModes":"true"}""",
            """{"showImportModes":1}""",
            """{"selectedImportModeId":null}""",
            """{"selectedImportModeId":false}""",
            """{"selectedImportModeId":1}""",
            """{"crossChatMemory":null}""",
            """{"crossChatMemory":"false"}""",
            """{"crossChatMemory":0}""",
            """{"crossChatMemory":[]}""",
            """{"thinkingDisplay":null}""",
            """{"thinkingDisplay":[]}""",
            """{"thinkingDisplay":"FULL"}""",
            """{"thinkingDisplay":1}""",
            """{"thinkingDisplay":true}""",
            """{"thinkingDisplay":{"expand":"no"}}""",
            """{"thinkingDisplay":{"expand":1}}""",
            """{"thinkingDisplay":{"expand":null}}""",
            """{"thinkingDisplay":{"expand":"false"}}""",
            """{"thinkingDisplay":{"during":true}}""",
            """{"thinkingDisplay":{"during":null}}""",
            """{"thinkingDisplay":{"during":1}}""",
            """{"thinkingDisplay":{"after":[]}}""",
            """{"thinkingDisplay":{"after":null}}""",
            """{"thinkingDisplay":{"after":false}}""",
            """{"apiKey":"sk-x","imported":true} trailing""",
        )) {
            assertNull("restore must reject $bad", restore(bad))
        }
        // The root must be an object: positional struct arrays are rejected too.
        assertNull(restore("""["welcome","sk", "deepseek-flash", "BLUE", false, false, "MERGE", false, {"expand":false,"during":"FULL","after":"EXPAND"}]"""))
    }

    @Test
    fun restoreDefaultsMissingFieldsAndIgnoresUnknownFields() {
        assertEquals(OnboardingStateDto(), state("{}"))
        assertEquals(
            OnboardingStateDto(step = "theme"),
            state("""{"step":"theme"}"""),
        )
        assertEquals(
            OnboardingStateDto(apiKey = "sk-x"),
            state("""{"apiKey":"sk-x","futureField":{"nested":true},"later":[1,2]}"""),
        )
        val partial = state(
            """{"step":"backup","imported":true,"selectedModelId":"deepseek-v4-pro","selectedImportModeId":"SYNC_APPLY","crossChatMemory":true,"future":null}""",
        )
        assertEquals("backup", partial.step)
        assertTrue(partial.imported)
        assertEquals("deepseek-v4-pro", partial.selectedModelId)
        assertEquals("SYNC_APPLY", partial.selectedImportModeId)
        assertTrue(partial.crossChatMemory)
        // Missing fields keep the legacy defaults.
        assertEquals("", partial.apiKey)
        assertEquals("BLUE", partial.selectedThemeId)
        assertFalse(partial.showImportModes)
        assertEquals(ThinkingDisplaySettings(), partial.thinkingDisplay)
        assertTrue(partial.invariantsHold())

        // Missing thinking-display subfields default individually; unknown
        // subfields inside the object are ignored too.
        assertEquals(
            ThinkingDisplaySettings(expand = true, during = ThinkingDuring.FULL, after = ThinkingAfter.EXPAND),
            state("""{"thinkingDisplay":{"expand":true}}""").thinkingDisplay,
        )
        assertEquals(
            ThinkingDisplaySettings(expand = false, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.EXPAND),
            state("""{"thinkingDisplay":{"during":"PARTIAL","future":1}}""").thinkingDisplay,
        )
        assertEquals(
            ThinkingDisplaySettings(),
            state("""{"thinkingDisplay":{}}""").thinkingDisplay,
        )
        // `null` on optional-but-present fields is rejected, not defaulted.
        assertNull(restore("""{"thinkingDisplay":{"expand":null}}"""))
    }

    @Test
    fun restoreFallsBackToDefaultsForUnknownIds() {
        // Each unknown id falls back to that field's own default; the other
        // (valid) fields are kept, including the raw key and switches.
        val restored = state(
            """{"step":"bogus","apiKey":" sk-test ","selectedModelId":"gpt-4","selectedThemeId":"ORANGE","imported":true,"showImportModes":false,"selectedImportModeId":"OVERWRITE","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"BOGUS","after":"SO_BOGUS"}}""",
        )
        assertEquals("welcome", restored.step)
        assertEquals(" sk-test ", restored.apiKey)
        assertEquals("deepseek-flash", restored.selectedModelId)
        assertEquals("BLUE", restored.selectedThemeId)
        assertTrue(restored.imported)
        assertFalse(restored.showImportModes)
        assertEquals("MERGE", restored.selectedImportModeId)
        assertTrue(restored.crossChatMemory)
        // `expand` is a valid bool and stays; only the bad enum ids default.
        assertEquals(
            ThinkingDisplaySettings(expand = true, during = ThinkingDuring.FULL, after = ThinkingAfter.EXPAND),
            restored.thinkingDisplay,
        )
        assertTrue(restored.invariantsHold())
        // The repaired snapshot is stable on the next round trip.
        assertEquals(restored, state(restored.toJson()))

        // Case/whitespace variants are unknown ids too and fall back to the
        // default for that field.
        assertEquals("BLUE", state("""{"selectedThemeId":"blue"}""").selectedThemeId)
        assertEquals("BLUE", state("""{"selectedThemeId":"GREEN "}""").selectedThemeId)
        assertEquals("deepseek-flash", state("""{"selectedModelId":"DEEPSEEK-V4-PRO"}""").selectedModelId)
        assertEquals("MERGE", state("""{"selectedImportModeId":"rename"}""").selectedImportModeId)
        assertEquals("welcome", state("""{"step":"WELCOME"}""").step)
        assertEquals("welcome", state("""{"step":"review","apiKey":"sk-test"}""").step)
        // The model id during that fallback is still the legacy default.
        state("""{"step":"bogus","selectedModelId":"gpt-4"}""").let { fallback ->
            assertEquals("welcome", fallback.step)
            assertEquals("deepseek-flash", fallback.selectedModelId)
        }
    }

    @Test
    fun restoreRepairsModelWithoutKeyToKey() {
        for (blank in listOf("", " ", "   ", "\t\n")) {
            val restored = state(stateJson("model", blank))
            assertEquals("blank $blank", "key", restored.step)
            // The raw key text is kept exactly; only the step is repaired.
            assertEquals(blank, restored.apiKey)
            assertTrue(restored.invariantsHold())
            assertEquals(restored, state(restored.toJson()))
        }
        // The same through the wire with an explicit non-blank key (even
        // surrounded by spaces) keeps MODEL and the key verbatim.
        val keyed = state("""{"step":"model","apiKey":" sk-test "}""")
        assertEquals("model", keyed.step)
        assertEquals(" sk-test ", keyed.apiKey)
        assertTrue(keyed.invariantsHold())
        // `{"step":"model"}` with no apiKey field at all uses the default ""
        // and is therefore repaired to KEY.
        assertEquals("key", state("""{"step":"model"}""").step)
        // Whitespace-only keys repair too, and the dialog flag never survives.
        assertEquals("key", state("""{"step":"model","apiKey":" ","showImportModes":true}""").step)
    }

    @Test
    fun restoreRepairsImportDialogOffNonBackupSteps() {
        for (step in OnboardingStep.entries) {
            var sample = OnboardingStateDto()
            sample = sample.copy(step = step.wire)
            if (step == OnboardingStep.MODEL) sample = sample.copy(apiKey = "sk-test")
            val json = buildJsonObject {
                put("step", step.wire)
                put("apiKey", sample.apiKey)
                put("imported", true)
                put("showImportModes", true)
            }.toString()
            val restored = state(json)
            assertEquals("step $step", step.wire, restored.step)
            assertEquals("dialog repair for $step", step == OnboardingStep.BACKUP, restored.showImportModes)
            // `imported` is never touched by the dialog repair.
            assertTrue(restored.imported)
            assertTrue(restored.invariantsHold())
            assertEquals(restored, state(restored.toJson()))
        }
    }

    @Test
    fun restoreKeepsBackupThemeAndFeaturesWithoutAKey() {
        // The "Later" link skips the key; BACKUP, THEME and FEATURES are legal
        // with an empty or whitespace-only key and must not be repaired.
        for (step in listOf(OnboardingStep.BACKUP, OnboardingStep.THEME, OnboardingStep.FEATURES)) {
            for (blank in listOf("", "   ")) {
                val sample = OnboardingStateDto(
                    step = step.wire,
                    apiKey = blank,
                    imported = true,
                    showImportModes = step == OnboardingStep.BACKUP,
                )
                assertTrue(sample.invariantsHold())
                val restored = state(sample.toJson())
                assertEquals("$step without key", sample, restored)
            }
        }
        // A key typed before going back to WELCOME is kept there too.
        val welcome = state("""{"step":"welcome","apiKey":"sk-kept"}""")
        assertEquals("welcome", welcome.step)
        assertEquals("sk-kept", welcome.apiKey)
        assertTrue(welcome.invariantsHold())
    }

    // ── Event sequences through apply_json ───────────────────────────────────

    @Test
    fun applyJsonAcceptsTheDocumentedWireEvents() {
        var expected = OnboardingStateDto()
        val steps: List<Pair<String, OnboardingEvent>> = listOf(
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"setApiKey","value":"sk-test"}""" to OnboardingEvent.SetApiKey("sk-test"),
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"setModel","id":"deepseek-v4-pro"}""" to OnboardingEvent.SetModel("deepseek-v4-pro"),
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"setShowImportModes","value":true}""" to OnboardingEvent.SetShowImportModes(true),
            """{"type":"setImportMode","id":"RENAME"}""" to OnboardingEvent.SetImportMode("RENAME"),
            """{"type":"setImported","value":true}""" to OnboardingEvent.SetImported(true),
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"setTheme","id":"GREEN"}""" to OnboardingEvent.SetTheme("GREEN"),
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"setCrossChatMemory","value":true}""" to OnboardingEvent.SetCrossChatMemory(true),
            """{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}""" to OnboardingEvent.SetThinkingDisplay(
                ThinkingDisplaySettings(expand = true, during = ThinkingDuring.PARTIAL, after = ThinkingAfter.COLLAPSE),
            ),
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"previous"}""" to OnboardingEvent.Previous,
            """{"type":"previous"}""" to OnboardingEvent.Previous,
            """{"type":"setShowImportModes","value":false}""" to OnboardingEvent.SetShowImportModes(false),
            """{"type":"previous"}""" to OnboardingEvent.Previous,
            """{"type":"previous"}""" to OnboardingEvent.Previous,
            """{"type":"previous"}""" to OnboardingEvent.Previous,
            """{"type":"skipKey"}""" to OnboardingEvent.SkipKey,
            """{"type":"previous"}""" to OnboardingEvent.Previous,
            """{"type":"setApiKey","value":"sk-again"}""" to OnboardingEvent.SetApiKey("sk-again"),
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"next"}""" to OnboardingEvent.Next,
            """{"type":"setTheme","id":"BLUE"}""" to OnboardingEvent.SetTheme("BLUE"),
            """{"type":"setCrossChatMemory","value":false}""" to OnboardingEvent.SetCrossChatMemory(false),
            """{"type":"setThinkingDisplay","value":{"expand":false,"during":"FULL","after":"EXPAND"}}""" to OnboardingEvent.SetThinkingDisplay(
                ThinkingDisplaySettings(),
            ),
        )
        for ((json, event) in steps) {
            val actual = requireNotNull(expected.applyJson(json)) { "event $json" }
            expected = applyChecked(expected, event)
            assertEquals("event $json", expected, actual)
        }
        // Final state after the sequence: back on MODEL with the new key,
        // default theme/features, and the Pro model and backup choices kept.
        assertEquals("model", expected.step)
        assertEquals("sk-again", expected.apiKey)
        assertEquals("deepseek-v4-pro", expected.selectedModelId)
        assertEquals("BLUE", expected.selectedThemeId)
        assertTrue(expected.imported)
        assertFalse(expected.showImportModes)
        assertEquals("RENAME", expected.selectedImportModeId)
        assertFalse(expected.crossChatMemory)
        assertEquals(ThinkingDisplaySettings(), expected.thinkingDisplay)
        assertEquals(expected, state(expected.toJson()))
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Former controller tests (25), now pure JVM
    // ════════════════════════════════════════════════════════════════════════

    // ── Kotlin enums / ids vs the locked tables ──────────────────────────────

    @Test
    fun onboardingStepWireIdsMatchRustOrder() {
        val steps = OnboardingStep.entries
        assertEquals(6, steps.size)
        assertEquals(STEP_WIRES, steps.map { it.wire })
        assertEquals("wire is the lowercase enum name", STEP_WIRES, steps.map { it.name.lowercase() })
        assertEquals("wire ids must be unique", 6, steps.map { it.wire }.toSet().size)

        // `fromWire` is the inverse of `wire`; unknown/corrupt ids fall back to
        // WELCOME, the same default restore uses for an unknown step.
        for (step in steps) assertEquals(step, OnboardingStep.fromWire(step.wire))
        for (bad in listOf("", " ", "Starting", "WELCOME", "features ", "next", "settings", "Welcome", "welcome ", "intro", "models")) {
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
        // DEEPSEEK_FLASH; the Pro row is DEEPSEEK_PRO. Same order as the old Rust table.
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

    // ── DTO ↔ wire contract ──────────────────────────────────────────────────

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

        // Kotlin default == locked default snapshot, byte for byte.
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

        // A newer snapshot may add fields; the DTO decode still reads it and
        // re-encodes only the fields it knows.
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

        // Missing fields take their defaults, matching the wire fallback.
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
        // The four enum names are the Kotlin enum names (wire ids).
        assertEquals(listOf("FULL", "PARTIAL"), ThinkingDuring.entries.map { it.name })
        assertEquals(listOf("EXPAND", "COLLAPSE"), ThinkingAfter.entries.map { it.name })
    }

    // ── Controller behaviour (former JNI-backed tests) ───────────────────────

    @Test
    fun freshControllerStartsFromRustDefault() {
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
    fun controllerSetCrossChatMemoryRoundTrips() {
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
    fun controllerSetThinkingDisplayRoundTripsEveryPolicy() {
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
                        // Save/restore round trip keeps the same policy and bytes.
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
    fun controllerTurningExpandOffKeepsHiddenThinkingChoices() {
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
        // Blank, malformed, wrong-shape and wrong-type restore JSON start from
        // the defaults instead of throwing.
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
            """{"step":"welcome"} trailing""",
            """{"thinkingDisplay":{"during":null}}""",
            """{"crossChatMemory":"true"}""",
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
        // flag only survives on BACKUP; unknown ids fall back.
        OnboardingController(
            """{"step":"model","apiKey":"","showImportModes":true,"selectedThemeId":"ORANGE","selectedModelId":"gpt-4","selectedImportModeId":"OVERWRITE"}""",
        ).use { onboarding ->
            assertEquals(OnboardingStateDto(step = "key"), onboarding.state)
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
        assertNull(onboarding.skipKey())
        assertNull(onboarding.setModel(DEEPSEEK_PRO))
        assertNull(onboarding.setImported(true))
        assertNull(onboarding.setShowImportModes(true))
        assertNull(onboarding.setImportMode(ImportMode.RENAME))
        assertNull(onboarding.setCrossChatMemory(true))
        assertNull(onboarding.setThinkingDisplay(ThinkingDisplaySettings(true, ThinkingDuring.PARTIAL, ThinkingAfter.COLLAPSE)))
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
        assertNull(onboarding.dispatch("""{"type":"begin"}"""))
        assertEquals(last, onboarding.saveJson())
    }

    @Test
    fun dispatchRoutesRawEventsAndRejectsMalformedOnes() {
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
                "null",
                """{"type":"jump"}""",
                """{"type":"NEXT"}""",
                """{"type":"next_step"}""",
                """{"type":"setModel"}""",
                """{"type":"setModel","id":null}""",
                """{"type":"setTheme","id":1}""",
                """{"type":"setImported","value":"true"}""",
                """{"type":"setImported","value":1}""",
                """{"type":"setShowImportModes"}""",
                """{"type":"setShowImportModes","value":"true"}""",
                """{"type":"setApiKey","value":null}""",
                """{"type":"setApiKey","value":7}""",
                """{"type":"setThinkingDisplay","value":{"during":"BOGUS"}}""",
                """{"type":"setThinkingDisplay","value":{}}""",
                """{"type":"setThinkingDisplay","value":null}""",
                """{"type":"setThinkingDisplay","value":{"expand":"true","during":"FULL","after":"EXPAND"}}""",
                """{"type":"next","future":1} trailing""",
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
