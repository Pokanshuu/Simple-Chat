package com.simplechat.app.data

import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Raw DataStore preferences → Rust `settings_decode` → `StoredSettings` wire
 * contract (Round 179). Android's DataStore adapter is covered by API29
 * services/onboarding/appearanceMatrix; this test pins schema, defaults,
 * migrations and clamping across JNI.
 */
class SettingsDecodeTest {
    private val settingsCore by lazy { SettingsCore(null) }

    private fun settingsPlan(command: SettingsCommand): String? =
        try { settingsCore.plan(command).rawJson } catch (_: SettingsException) { null }

    private fun settingsDecode(payload: String): String? =
        try { settingsCore.decode(payload) } catch (_: SettingsException) { null }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; settings decode tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun decode(
        prefs: Map<String, JsonElement> = emptyMap(),
        apiKey: String = "",
        legacyProfileName: String = "DeepSeek",
    ): StoredSettings? {
        val payload = buildJsonObject {
            put("prefs", JsonObject(prefs))
            put("decryptedApiKey", apiKey)
            put("legacyProfileName", legacyProfileName)
            put("minPanelOpacity", 0.36f)
        }
        val raw = settingsDecode(payload.toString()) ?: return null
        return apiProfileJson.decodeFromString(StoredSettings.serializer(), raw)
    }

    @Test
    fun emptyPreferencesUseRustDefaultsAndLegacyProfile() {
        requireNative()
        val settings = decode()!!
        assertEquals("DEEPSEEK", settings.providerId)
        assertEquals("https://api.deepseek.com", settings.baseUrl)
        assertEquals("deepseek-flash", settings.modelId)
        assertEquals("", settings.apiKey)
        assertEquals("legacy", settings.activeApiProfileId)
        val legacy = settings.apiProfiles.single()
        assertEquals("legacy", legacy.id)
        assertEquals("DeepSeek", legacy.name)
        assertEquals("deepseek-flash", legacy.modelId)
        assertEquals(0L, legacy.lastUsedAt)
        assertEquals(
            ThinkingDisplaySettings(expand = false, during = ThinkingDuring.FULL, after = ThinkingAfter.EXPAND),
            settings.thinkingDisplay,
        )
        assertTrue(settings.autoCollapseThinking)
        assertTrue(settings.loadingWordsUseThemeColor)
        assertEquals(100, settings.autoCompactThresholdPercent)
        assertFalse(settings.onboardingComplete)
        assertEquals(emptySet<String>(), settings.removedPresetIds)
    }

    @Test
    fun rawKeysMigrateClampAndBridgeToTypedStoredSettings() {
        requireNative()
        val prefs = mapOf(
            "provider_id" to JsonPrimitive("DEEPSEEK"),
            "base_url" to JsonPrimitive("https://api.deepseek.com/v1/chat/completions"),
            "model_id" to JsonPrimitive("deepseek-v4-flash"),
            "api_style" to JsonPrimitive("AUTO"),
            "temperature" to JsonPrimitive(0.7f),
            "top_p" to JsonPrimitive(0.9f),
            "max_tokens" to JsonPrimitive(2048),
            "auto_compact_threshold_percent" to JsonPrimitive(999),
            "thinking_display" to JsonPrimitive(
                """{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}""",
            ),
            "removed_preset_ids" to JsonPrimitive("p1,p2, ,p3"),
            "interface_acrylic_excluded" to JsonArray(listOf(JsonPrimitive("input"), JsonPrimitive("menu"))),
            "model_ids" to JsonPrimitive("m2\nm1\nm2\n"),
            "model_context_windows" to JsonPrimitive("""{"m1":64000}"""),
            "model_metadata" to JsonPrimitive("""{"m1":{"supportsVision":true}}"""),
            "search_api_config" to JsonPrimitive("""{"enabled":true,"count":7}"""),
            "loading_words" to JsonPrimitive("""["a"," ","a","b"]"""),
            "onboarding_complete" to JsonPrimitive(true),
            "sync_password_enc" to JsonPrimitive("secret-cipher"),
            "sync_last_at" to JsonPrimitive(123456789L),
            "wallpaper_blur" to JsonPrimitive(999f),
            "wallpaper_glass_panel" to JsonPrimitive(false),
            "ui_style" to JsonPrimitive("LIQUID"),
            "liquid_panel_alpha" to JsonPrimitive(0.2f),
            "fonts" to JsonPrimitive("""[{"id":"f1","displayName":"F","fileName":"f1.ttf"}]"""),
        )
        val settings = decode(prefs, apiKey = "sk-live")!!
        assertEquals("sk-live", settings.apiKey)
        assertEquals("deepseek-flash", settings.modelId)
        assertEquals("deepseek-flash", settings.apiProfiles.single().modelId)
        assertEquals(100, settings.autoCompactThresholdPercent)
        assertEquals(160f, settings.wallpaperBlur)
        assertEquals(0.36f, settings.wallpaperPanelAlpha, 0.0001f)
        assertTrue(settings.syncHasPassword)
        assertEquals(123456789L, settings.syncLastAtMillis)
        assertTrue(settings.thinkingDisplay.expand)
        assertEquals(ThinkingDuring.PARTIAL, settings.thinkingDisplay.during)
        assertEquals(ThinkingAfter.COLLAPSE, settings.thinkingDisplay.after)
        assertTrue(settings.autoCollapseThinking)
        assertEquals(setOf("p1", "p2", "p3"), settings.removedPresetIds)
        assertEquals(setOf("input", "menu"), settings.controlEffects.acrylicExcluded)
        assertEquals(listOf("m2", "m1"), settings.modelIds)
        assertEquals(64000, settings.modelContextWindows["m1"])
        assertEquals(true, settings.modelMetadata["m1"]?.supportsVision)
        assertEquals(7, settings.searchApi.count)
        assertTrue(settings.searchApi.enabled)
        assertEquals(listOf("a", "b"), settings.loadingWords)
        assertTrue(settings.onboardingComplete)
        assertEquals("f1", settings.fonts.single().id)
        assertEquals(0.7f, settings.temperature, 0.0001f)
        assertEquals(2048, settings.maxTokens)
    }

    @Test
    fun explicitProfilesNormalizeModelIdsAndCorruptRegistriesFailClosed() {
        requireNative()
        val registry = """[{"id":"p1","name":"P1","providerId":"CUSTOM","baseUrl":"https://api.deepseek.com","modelId":"deepseek-v4.1-flash"}]"""
        val settings = decode(mapOf("api_profiles_v1" to JsonPrimitive(registry)))!!
        assertEquals("p1", settings.apiProfiles.single().id)
        assertEquals("deepseek-flash", settings.apiProfiles.single().modelId)

        assertNull(decode(mapOf("api_profiles_v1" to JsonPrimitive("[]"))))
        assertNull(decode(mapOf("api_profiles_v1" to JsonPrimitive("not json"))))
        assertNull(decode(mapOf("api_profiles_v1" to JsonPrimitive("""[{"id":"a"},{"id":"a"}]"""))))
    }
}
