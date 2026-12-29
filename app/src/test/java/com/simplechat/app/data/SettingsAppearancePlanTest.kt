package com.simplechat.app.data

import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for Rust-planned appearance/font/wallpaper settings writes
 * (`chat_ui::settings_appearance`, Round 183).
 */
class SettingsAppearancePlanTest {
    private val settingsCore by lazy { SettingsCore(null) }

    private fun settingsPlan(command: SettingsCommand): String? =
        try { settingsCore.plan(command).rawJson } catch (_: SettingsException) { null }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; appearance plan tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun apply(prefs: JsonObject, op: String, vararg extras: Pair<String, JsonElement>): JsonObject {
        val request = buildJsonObject {
            put("op", op)
            put("prefs", prefs)
            extras.forEach { (key, value) -> put(key, value) }
        }
        val raw = settingsPlan(SettingsCommand.Appearance(request.toString()))
        assertNotNull("plan for $op", raw)
        val plan = apiProfileJson.parseToJsonElement(raw!!).jsonObject
        val next = LinkedHashMap<String, JsonElement>(prefs)
        plan.getValue("patches").jsonArray.forEach { element ->
            val patch = element.jsonObject
            val key = patch.getValue("key").jsonPrimitive.content
            val value = patch["value"]
            if (value == null || value is JsonNull) next.remove(key) else next[key] = value
        }
        return JsonObject(next)
    }

    @Test
    fun displayPreferencesAndShareImageUseRustPlan() {
        requireNative()
        var prefs = JsonObject(emptyMap())
        prefs = apply(prefs, "setThemeMode", "value" to JsonPrimitive("DARK"))
        prefs = apply(prefs, "setUiStyle", "value" to JsonPrimitive("LIQUID"))
        prefs = apply(prefs, "setInputStyle", "value" to JsonPrimitive("CHATGPT"))
        prefs = apply(prefs, "setAccentColor", "value" to JsonPrimitive("GREEN"))
        prefs = apply(prefs, "setUseSimpleCatIcon", "value" to JsonPrimitive(false))
        prefs = apply(prefs, "setFontScale", "value" to JsonPrimitive(1.25f))
        prefs = apply(prefs, "setOnboardingComplete")
        prefs = apply(
            prefs,
            "setShareImageSettings",
            "value" to buildJsonObject { put("usePersonalizedStyle", false) },
        )
        assertEquals("DARK", prefs.getValue("theme_mode").jsonPrimitive.content)
        assertEquals("LIQUID", prefs.getValue("ui_style").jsonPrimitive.content)
        assertEquals("CHATGPT", prefs.getValue("input_style").jsonPrimitive.content)
        assertEquals("GREEN", prefs.getValue("accent_color").jsonPrimitive.content)
        assertEquals("false", prefs.getValue("use_simple_cat_icon").jsonPrimitive.content)
        assertEquals(1.25f, prefs.getValue("font_scale").jsonPrimitive.content.toFloat())
        assertEquals("true", prefs.getValue("onboarding_complete").jsonPrimitive.content)
        assertEquals(
            "{\"usePersonalizedStyle\":false}",
            prefs.getValue("share_image_settings").jsonPrimitive.content,
        )
    }

    @Test
    fun fontRegistrySlotsAndWallpaperOffsetRoundTrip() {
        requireNative()
        var prefs = JsonObject(emptyMap())
        prefs = apply(
            prefs,
            "setFonts",
            "value" to apiProfileJson.parseToJsonElement(
                """[{"id":"f1","displayName":"F1","fileName":"f1.ttf"},{"id":"f1","displayName":"dup","fileName":"dup.ttf"},{"id":"f2","displayName":"F2","fileName":"f2.ttf"}]""",
            ),
        )
        val fonts = apiProfileJson.parseToJsonElement(
            prefs.getValue("fonts").jsonPrimitive.content,
        ).jsonArray
        assertEquals(2, fonts.size)
        prefs = apply(
            prefs,
            "addImportedFont",
            "value" to buildJsonObject {
                put("id", "f1")
                put("displayName", "NEW")
                put("fileName", "new.ttf")
            },
        )
        prefs = apply(prefs, "setFontSlot", "slot" to JsonPrimitive("USER"), "fontId" to JsonPrimitive("f1"))
        prefs = apply(prefs, "setFontSlot", "slot" to JsonPrimitive("UI"), "fontId" to JsonPrimitive("f2"))
        assertEquals("f1", prefs.getValue("user_font").jsonPrimitive.content)
        assertEquals("f2", prefs.getValue("ui_font").jsonPrimitive.content)

        prefs = apply(prefs, "removeImportedFont", "id" to JsonPrimitive("f1"))
        assertFalse(prefs.containsKey("user_font"))
        assertTrue(prefs.getValue("fonts").jsonPrimitive.content.contains("NEW").not())
        assertEquals("f2", prefs.getValue("ui_font").jsonPrimitive.content)

        prefs = apply(prefs, "setWallpaperOffset", "x" to JsonPrimitive(-2.0), "y" to JsonPrimitive(3.5))
        assertEquals(0f, prefs.getValue("wallpaper_offset_x").jsonPrimitive.content.toFloat())
        assertEquals(1f, prefs.getValue("wallpaper_offset_y").jsonPrimitive.content.toFloat())
    }
}
