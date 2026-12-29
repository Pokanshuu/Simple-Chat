package com.simplechat.app.data

import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.RemoteModelMetadata
import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import com.simplechat.core.SettingsOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-language contract for the P1-1 `SettingsCore` UniFFI object
 * (`chat_runtime::settings_core`): settings decode/plan/snapshot plus the
 * chat-domain `StoredSettings` root that replaced the old
 * `chatStoredSettings*` JNI handle family and its Kotlin controller.
 */
class SettingsCoreTest {
    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    private fun settings(): StoredSettings = StoredSettings().copy(
        providerId = "CUSTOM",
        baseUrl = "https://one.example/v1",
        modelId = "m1",
        apiKey = "sk-live",
        modelIds = listOf("m1", "m2"),
        modelContextWindows = mapOf("m1" to 32_000, "m2" to 64_000),
        modelMetadata = mapOf("m1" to RemoteModelMetadata(supportsVision = true, maxOutputTokens = 4096)),
        modelOverrides = mapOf("m2" to ModelCapabilityOverride(thinking = true)),
        themeModeId = "DARK",
        crossChatMemory = false,
    )

    private fun snapshot(core: SettingsCore): JsonObject =
        json.parseToJsonElement(core.storedSnapshot()).jsonObject

    private fun publish(core: SettingsCore, value: StoredSettings): JsonObject =
        json.parseToJsonElement(
            core.publishStoredSettings(json.encodeToString(StoredSettings.serializer(), value)),
        ).jsonObject

    private fun stored(snapshot: JsonObject): StoredSettings =
        json.decodeFromJsonElement(StoredSettings.serializer(), snapshot.getValue("settings"))

    @Test
    fun decodePlanAndSnapshotStayOnOneUniffiObject() {
        val core = SettingsCore(null)
        val payload = buildJsonObject {
            put("prefs", buildJsonObject {})
            put("decryptedApiKey", "")
            put("legacyProfileName", "DeepSeek")
            put("minPanelOpacity", 0.36f)
        }.toString()
        val decoded = core.decode(payload)
        assertTrue(decoded.contains("\"providerId\":\"DEEPSEEK\""))
        assertEquals(decoded, core.snapshot())

        val appearance = buildJsonObject {
            put("op", "setThemeMode")
            put("prefs", buildJsonObject {})
            put("value", "DARK")
        }.toString()
        val plan = core.plan(SettingsCommand.Appearance(appearance))
        assertEquals(SettingsOutcome.Accepted, plan.outcome)
        val patch = plan.patches.single()
        assertEquals("theme_mode", patch.key)
        assertEquals("string", patch.kind)
        assertEquals("\"DARK\"", patch.valueJson)
        assertNull(plan.resultJson)

        // Semantic rejection stays inside the typed plan (config `noModel`).
        val config = buildJsonObject {
            put("op", "setImageGenApi")
            put("prefs", buildJsonObject {})
            put("value", buildJsonObject {
                put("enabled", true)
                put("adapter", "OPENAI_IMAGES")
                put("modelId", "")
                put("size", "1024x1024")
                put("aspectRatio", "1:1")
            })
        }.toString()
        val rejected = core.plan(SettingsCommand.Config(config))
        assertEquals(SettingsOutcome.Rejected("noModel"), rejected.outcome)
        assertTrue(rejected.patches.isEmpty())

        // NotFound and Invalid are distinguishable error variants.
        val profileRequest = buildJsonObject {
            put("prefs", buildJsonObject {})
            put("legacyProfileName", "DeepSeek")
            put("id", "missing")
        }.toString()
        val missing = runCatching { core.plan(SettingsCommand.ProfileGet(profileRequest)) }.exceptionOrNull()
        assertTrue("expected NotFound, got $missing", missing is SettingsException.NotFound)
        val invalid = runCatching { core.plan(SettingsCommand.Appearance("not json")) }.exceptionOrNull()
        assertTrue("expected Invalid, got $invalid", invalid is SettingsException.Invalid)

        val legacyRequest = buildJsonObject {
            put("prefs", buildJsonObject {})
            put("legacyProfileName", "DeepSeek")
            put("id", "legacy")
        }.toString()
        val legacy = core.plan(SettingsCommand.ProfileGet(legacyRequest))
        assertTrue(legacy.resultJson!!.contains("\"id\":\"legacy\""))
    }

    @Test
    fun publishMovesRootOwnershipAndTracksEndpointAndCatalogTransitions() {
        val core = SettingsCore(null)
        val initial = snapshot(core)
        assertFalse(initial.getValue("hasKey").jsonPrimitive.content.toBoolean())
        assertEquals("DEEPSEEK", initial.getValue("providerKind").jsonPrimitive.content)
        assertEquals("ANTHROPIC", initial.getValue("apiStyle").jsonPrimitive.content)
        assertEquals("SYSTEM", stored(initial).themeModeId)

        val first = settings()
        val applied = publish(core, first)
        assertEquals("true", applied.getValue("endpointChanged").jsonPrimitive.content)
        assertEquals("true", applied.getValue("catalogChanged").jsonPrimitive.content)
        assertEquals("true", applied.getValue("hasKey").jsonPrimitive.content)
        assertEquals("CUSTOM", applied.getValue("providerKind").jsonPrimitive.content)
        assertEquals("OPENAI", applied.getValue("apiStyle").jsonPrimitive.content)
        assertEquals(first, stored(applied))
        val catalog = applied.getValue("catalogInput").jsonObject
        assertEquals("""["m1","m2"]""", catalog.getValue("modelIds").toString())
        assertEquals("32000", catalog.getValue("modelContextWindows").jsonObject.getValue("m1").jsonPrimitive.content)
        assertEquals("true", catalog.getValue("modelMetadata").jsonObject.getValue("m1").jsonObject.getValue("supportsVision").jsonPrimitive.content)
        assertEquals("true", catalog.getValue("modelOverrides").jsonObject.getValue("m2").jsonObject.getValue("thinking").jsonPrimitive.content)

        // Fields outside Rust's chat-domain routing subset survive serde flatten.
        assertEquals("DARK", stored(applied).themeModeId)
        assertFalse(stored(applied).crossChatMemory)

        val same = publish(core, first)
        assertEquals("false", same.getValue("endpointChanged").jsonPrimitive.content)
        assertEquals("false", same.getValue("catalogChanged").jsonPrimitive.content)

        val catalogChanged = first.copy(
            modelIds = first.modelIds + "m3",
            modelContextWindows = first.modelContextWindows + ("m3" to 128_000),
        )
        val catalogPlan = publish(core, catalogChanged)
        assertEquals("false", catalogPlan.getValue("endpointChanged").jsonPrimitive.content)
        assertEquals("true", catalogPlan.getValue("catalogChanged").jsonPrimitive.content)
        assertEquals(catalogChanged, stored(catalogPlan))

        val endpointMoved = catalogChanged.copy(baseUrl = "https://two.example/v1")
        val moved = publish(core, endpointMoved)
        assertEquals("true", moved.getValue("endpointChanged").jsonPrimitive.content)
        assertEquals("true", moved.getValue("catalogChanged").jsonPrimitive.content)
        assertEquals("https://two.example/v1", stored(moved).baseUrl)
    }

    @Test
    fun providerFallbackAndRestoreComeFromRustSnapshot() {
        val writer = SettingsCore(null)
        val first = settings()
        val appliedRaw = writer.publishStoredSettings(
            json.encodeToString(StoredSettings.serializer(), first),
        )
        assertNotNull(appliedRaw)

        val fallback = publish(writer, first.copy(providerId = "BOGUS", apiKey = " \t "))
        assertEquals("DEEPSEEK", fallback.getValue("providerKind").jsonPrimitive.content)
        assertEquals("false", fallback.getValue("hasKey").jsonPrimitive.content)
        assertEquals("BOGUS", stored(fallback).providerId)

        // Restore from a previous snapshot JSON: derived fields recompute and
        // diff baselines are dropped, so the first publish reports a refresh.
        val restored = SettingsCore(appliedRaw)
        val restoredSnapshot = snapshot(restored)
        assertEquals("true", restoredSnapshot.getValue("hasKey").jsonPrimitive.content)
        assertEquals("CUSTOM", restoredSnapshot.getValue("providerKind").jsonPrimitive.content)
        assertEquals(first, stored(restoredSnapshot))

        val refreshed = publish(restored, first)
        assertEquals("true", refreshed.getValue("endpointChanged").jsonPrimitive.content)
        assertEquals("true", refreshed.getValue("catalogChanged").jsonPrimitive.content)

        val reset = json.parseToJsonElement(writer.resetStoredSettings()).jsonObject
        assertEquals("false", reset.getValue("hasKey").jsonPrimitive.content)
        assertEquals("DEEPSEEK", stored(reset).providerId)
        assertEquals(ProviderKind.DEEPSEEK, ProviderKind.valueOf(reset.getValue("providerKind").jsonPrimitive.content))
        assertEquals(ApiStyle.ANTHROPIC, ApiStyle.valueOf(reset.getValue("apiStyle").jsonPrimitive.content))
    }
}
