package com.simplechat.app.data

import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import dev.simpleui.android.LiquidSettings
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for Rust-planned custom theme and typography drafts
 * (`chat_ui::settings_theme`, Round 184).
 */
class SettingsThemePlanTest {
    private val settingsCore by lazy { SettingsCore(null) }

    private fun settingsPlan(command: SettingsCommand): String? =
        try { settingsCore.plan(command).rawJson } catch (_: SettingsException) { null }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; theme plan tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun plan(prefs: JsonObject, extras: JsonObject): JsonObject {
        val request = buildJsonObject {
            put("prefs", prefs)
            extras.forEach { (key, value) -> put(key, value) }
        }
        val raw = settingsPlan(SettingsCommand.Theme(request.toString()))
        assertNotNull("theme plan for ${extras["op"]}", raw)
        return apiProfileJson.parseToJsonElement(raw!!).jsonObject
    }

    private fun applyPatches(prefs: JsonObject, plan: JsonObject): JsonObject {
        val next = LinkedHashMap<String, JsonElement>(prefs)
        plan.getValue("patches").jsonArray.forEach { element ->
            val patch = element.jsonObject
            val key = patch.getValue("key").jsonPrimitive.content
            val value = patch["value"]
            if (value == null || value is JsonNull) next.remove(key) else next[key] = value
        }
        return JsonObject(next)
    }

    private fun wallpaper() = buildJsonObject {
        put("opacity", 1.5f)
        put("blur", 999f)
        put("brightness", 0f)
        put("contrast", 5f)
        put("saturation", -1f)
        put("dim", 9f)
        put("flipH", true)
    }

    private fun panels(opacity: Float) = buildJsonObject {
        put("floatingGlass", 2f)
        put("acrylicEnabled", true)
        put("opacity", opacity)
        put("accentEnabled", true)
        put("accentOpacity", 2f)
        put("controlEffects", buildJsonObject {
            put("acrylicExcluded", kotlinx.serialization.json.JsonArray(
                listOf(JsonPrimitive("input"), JsonPrimitive("menu"), JsonPrimitive("input")),
            ))
            put("accentExcluded", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("composer"))))
            put("opacityExcluded", kotlinx.serialization.json.JsonArray(emptyList()))
        })
    }

    @Test
    fun customThemeClampsFieldsAndClearsClassicLiquidState() {
        requireNative()
        val prefs = buildJsonObject {
            put("ui_style", "SIMPLE")
            put("wallpaper_glass_panel", true)
            put("liquid_panel_alpha", 0.8f)
            put("wallpaper_panel_alpha", 0.4f)
        }
        val plan = plan(
            prefs,
            buildJsonObject {
                put("op", "saveCustomTheme")
                put("wallpaperPath", "/files/wall.png")
                put("wallpaper", wallpaper())
                put("panels", panels(-1f))
                put("resetWallpaperPlacement", true)
            },
        )
        assertTrue(plan.getValue("patches").jsonArray.any {
            it.jsonObject.getValue("kind").jsonPrimitive.content == "stringSet"
        })
        val next = applyPatches(prefs, plan)
        assertEquals("/files/wall.png", next.getValue("wallpaper").jsonPrimitive.content)
        assertEquals(1f, next.getValue("wallpaper_opacity").jsonPrimitive.content.toFloat())
        assertEquals(160f, next.getValue("wallpaper_blur").jsonPrimitive.content.toFloat())
        assertEquals(0.2f, next.getValue("wallpaper_brightness").jsonPrimitive.content.toFloat())
        assertEquals(2f, next.getValue("wallpaper_contrast").jsonPrimitive.content.toFloat())
        assertEquals(0f, next.getValue("wallpaper_saturation").jsonPrimitive.content.toFloat())
        assertEquals(1f, next.getValue("wallpaper_dim").jsonPrimitive.content.toFloat())
        assertEquals(true, next.getValue("wallpaper_flip_h").jsonPrimitive.boolean)
        assertEquals(0.5f, next.getValue("wallpaper_offset_x").jsonPrimitive.content.toFloat())
        assertEquals(0.5f, next.getValue("wallpaper_offset_y").jsonPrimitive.content.toFloat())
        assertEquals(1f, next.getValue("wallpaper_scale").jsonPrimitive.content.toFloat())
        assertEquals("COVER", next.getValue("wallpaper_fit").jsonPrimitive.content)
        assertEquals(true, next.getValue("interface_acrylic_enabled").jsonPrimitive.boolean)
        assertEquals(1f, next.getValue("floating_glass").jsonPrimitive.content.toFloat())
        assertFalse(next.containsKey("wallpaper_glass_panel"))
        assertEquals(0f, next.getValue("wallpaper_panel_alpha").jsonPrimitive.content.toFloat())
        assertEquals(0.8f, next.getValue("liquid_panel_alpha").jsonPrimitive.content.toFloat())
        assertEquals(
            listOf("input", "menu"),
            next.getValue("interface_acrylic_excluded").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("composer"),
            next.getValue("interface_accent_excluded").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(0, next.getValue("interface_opacity_excluded").jsonArray.size)
        assertEquals(true, next.getValue("panel_accent_enabled").jsonPrimitive.boolean)
        assertEquals(1f, next.getValue("panel_accent_opacity").jsonPrimitive.content.toFloat())
    }

    @Test
    fun liquidThemeUsesSharedMinimumAndWritesTypographyAtomically() {
        requireNative()
        val prefs = buildJsonObject {
            put("ui_style", "LIQUID")
            put("wallpaper_glass_panel", true)
            put("wallpaper_panel_alpha", 0.4f)
            put("ui_font", "old")
            put("assistant_font", "old")
        }
        val draft = buildJsonObject {
            put("fontScale", 1.25f)
            put("followSystemFont", false)
            put("uiFontId", "f1")
            put("userFontId", JsonNull)
            put("assistantFontId", "f2")
            put("typography", buildJsonObject {
                put("user", buildJsonObject {
                    put("fontScale", 0.8f)
                    put("overrideFontSizeEnabled", true)
                })
                put("assistant", buildJsonObject {
                    put("fontScale", JsonNull)
                    put("customColorEnabled", true)
                    put("darkTextColorArgb", -1)
                })
                put("ui", buildJsonObject {
                    put("fontScale", 1.1f)
                    put("useThemeColor", true)
                })
            })
        }
        val plan = plan(
            prefs,
            buildJsonObject {
                put("op", "saveCustomTheme")
                put("wallpaperPath", "/files/wall.png")
                put("wallpaper", wallpaper())
                put("panels", panels(0.1f))
                put("resetWallpaperPlacement", false)
                put("typographyDraft", draft)
            },
        )
        val next = applyPatches(prefs, plan)
        assertEquals(
            LiquidSettings.MinPanelOpacity,
            next.getValue("liquid_panel_alpha").jsonPrimitive.content.toFloat(),
            0.0001f,
        )
        assertEquals(true, next.getValue("wallpaper_glass_panel").jsonPrimitive.boolean)
        assertEquals(0.4f, next.getValue("wallpaper_panel_alpha").jsonPrimitive.content.toFloat())
        assertEquals(1.25f, next.getValue("font_scale").jsonPrimitive.content.toFloat())
        assertEquals(false, next.getValue("follow_system_font").jsonPrimitive.boolean)
        assertEquals("f1", next.getValue("ui_font").jsonPrimitive.content)
        assertFalse(next.containsKey("user_font"))
        assertEquals("f2", next.getValue("assistant_font").jsonPrimitive.content)
        val typography = apiProfileJson.decodeFromString<TypographySettings>(
            next.getValue("typography_settings").jsonPrimitive.content,
        )
        assertEquals(0.8f, typography.user.fontScale)
        assertEquals(true, typography.user.overrideFontSizeEnabled)
        assertNull(typography.assistant.fontScale)
        assertEquals(-1, typography.assistant.darkTextColorArgb)
        assertEquals(true, typography.assistant.customColorEnabled)
        assertEquals(1.1f, typography.ui.fontScale)
        assertEquals(true, typography.ui.useThemeColor)
    }

    @Test
    fun typographyClearsFontSlotsAndRejectsInvalidScales() {
        requireNative()
        val prefs = buildJsonObject {
            put("ui_font", "old-ui")
            put("user_font", "old-user")
            put("assistant_font", "keep")
        }
        val draft = buildJsonObject {
            put("fontScale", 1.5f)
            put("followSystemFont", true)
            put("uiFontId", JsonNull)
            put("userFontId", "f9")
            put("assistantFontId", JsonNull)
            put("typography", buildJsonObject {
                put("user", buildJsonObject {})
                put("assistant", buildJsonObject {})
                put("ui", buildJsonObject {})
            })
        }
        val next = applyPatches(
            prefs,
            plan(prefs, buildJsonObject { put("op", "saveTypographySettings"); put("draft", draft) }),
        )
        assertFalse(next.containsKey("ui_font"))
        assertEquals("f9", next.getValue("user_font").jsonPrimitive.content)
        assertFalse(next.containsKey("assistant_font"))
        assertEquals(1.5f, next.getValue("font_scale").jsonPrimitive.content.toFloat())
        assertEquals(true, next.getValue("follow_system_font").jsonPrimitive.boolean)

        fun invalid(draftOverride: JsonObject): String? = settingsPlan(
            SettingsCommand.Theme(
                buildJsonObject {
                    put("op", "saveTypographySettings")
                    put("prefs", prefs)
                    put("draft", draftOverride)
                }.toString(),
            ),
        )
        val zeroGlobal = buildJsonObject {
            put("fontScale", 0f)
            put("followSystemFont", true)
            put("typography", buildJsonObject {})
        }
        val zeroCategory = buildJsonObject {
            put("fontScale", 1f)
            put("followSystemFont", true)
            put("typography", buildJsonObject {
                put("user", buildJsonObject { put("fontScale", -0.5f) })
            })
        }
        assertNull(invalid(zeroGlobal))
        assertNull(invalid(zeroCategory))
        assertNull(settingsPlan(SettingsCommand.Theme("""{"op":"nope","prefs":{}}""")))
        assertNull(settingsPlan(SettingsCommand.Theme("not json")))
    }
}
