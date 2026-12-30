package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TypographySettingsTest {
    private companion object {
        const val TextPrimaryArgb: Int = 0xFF1A1A1A.toInt()
        const val LightColor: Int = 0xFF118844.toInt()
        const val DarkColor: Int = 0xFFEEEEEE.toInt()
        const val ThemeColor: Int = 0xFF4D6BFE.toInt()
    }

    // ── Rust port: typography_settings.rs (3 tests) ──────────────────────────

    @Test
    fun `font size override only applies when enabled and retains custom`() {
        // Disabled custom value is ignored for effective scale.
        assertEquals(0.9f, CategoryTypographySettings(fontScale = 1.2f).effectiveFontScale(0.9f))
        assertEquals(1.2f, CategoryTypographySettings(fontScale = 1.2f, overrideFontSizeEnabled = true).effectiveFontScale(0.9f))
        // Enabled but missing custom value falls back to global.
        assertEquals(0.9f, CategoryTypographySettings(overrideFontSizeEnabled = true).effectiveFontScale(0.9f))
        assertEquals(0.85f, CategoryTypographySettings().effectiveFontScale(0.85f))
    }

    @Test
    fun `custom colour defaults off and is ignored when disabled`() {
        assertEquals(
            TextPrimaryArgb,
            CategoryTypographySettings().effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb),
        )
        assertEquals(
            LightColor,
            CategoryTypographySettings(customColorEnabled = true, lightTextColorArgb = LightColor)
                .effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb),
        )
        // Enabled but light side missing -> default; dark side independent.
        assertEquals(
            TextPrimaryArgb,
            CategoryTypographySettings(customColorEnabled = true, darkTextColorArgb = DarkColor)
                .effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb),
        )
        assertEquals(
            DarkColor,
            CategoryTypographySettings(
                customColorEnabled = true,
                lightTextColorArgb = LightColor,
                darkTextColorArgb = DarkColor,
            ).effectiveTextColor(FontSlot.USER, true, TextPrimaryArgb),
        )
        // Enabled dark mode with only a light colour -> default (not the light value).
        assertEquals(
            TextPrimaryArgb,
            CategoryTypographySettings(customColorEnabled = true, lightTextColorArgb = LightColor)
                .effectiveTextColor(FontSlot.USER, true, TextPrimaryArgb),
        )
    }

    @Test
    fun `theme colour only for user slot and only when custom is off`() {
        // Custom colour wins over theme even for USER.
        assertEquals(
            LightColor,
            CategoryTypographySettings(
                customColorEnabled = true,
                useThemeColor = true,
                lightTextColorArgb = LightColor,
            ).effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb, ThemeColor),
        )
        // Custom off -> USER + useTheme -> theme.
        assertEquals(
            ThemeColor,
            CategoryTypographySettings(useThemeColor = true)
                .effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb, ThemeColor),
        )
        // Assistant never gets theme colour; missing theme falls back to default.
        assertEquals(
            TextPrimaryArgb,
            CategoryTypographySettings(useThemeColor = true)
                .effectiveTextColor(FontSlot.ASSISTANT, false, TextPrimaryArgb, ThemeColor),
        )
        assertEquals(
            TextPrimaryArgb,
            CategoryTypographySettings(useThemeColor = true)
                .effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb, null),
        )
        assertEquals(
            TextPrimaryArgb,
            CategoryTypographySettings(useThemeColor = false)
                .effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb, ThemeColor),
        )
        // The UI slot is not the USER slot: even with useThemeColor set it never
        // receives the theme colour (Rust `slot_is_user` gate).
        assertEquals(
            TextPrimaryArgb,
            CategoryTypographySettings(useThemeColor = true)
                .effectiveTextColor(FontSlot.UI, false, TextPrimaryArgb, ThemeColor),
        )
    }

    // ── Original data-layer tests ────────────────────────────────────────────

    @Test fun `font size override follows global while retaining disabled value`() {
        val saved = CategoryTypographySettings(fontScale = 1.2f)
        assertEquals(0.9f, saved.effectiveFontScale(0.9f))
        val enabled = saved.copy(overrideFontSizeEnabled = true)
        assertEquals(1.2f, enabled.effectiveFontScale(0.9f))
        assertEquals(1.2f, enabled.copy(overrideFontSizeEnabled = false).fontScale!!)
    }

    @Test fun `one size override disables global size and other categories still inherit it`() {
        val settings = TypographySettings(user = CategoryTypographySettings(fontScale = 1.1f, overrideFontSizeEnabled = true))
        assertEquals(true, settings.hasFontSizeOverride)
        assertEquals(1.1f, settings[FontSlot.USER].effectiveFontScale(0.85f))
        assertEquals(0.85f, settings[FontSlot.ASSISTANT].effectiveFontScale(0.85f))
        assertEquals(0.85f, settings[FontSlot.UI].effectiveFontScale(0.85f))
        assertEquals(false, settings.copy(user = settings.user.copy(overrideFontSizeEnabled = false)).hasFontSizeOverride)
    }

    @Test fun `custom colors default off and are retained when disabled`() {
        val default = CategoryTypographySettings()
        assertEquals(false, default.customColorEnabled)
        assertEquals(TextPrimaryArgb, default.effectiveTextColor(FontSlot.ASSISTANT, false, TextPrimaryArgb))
        val custom = default.copy(customColorEnabled = true, lightTextColorArgb = 0xFF118844.toInt())
        assertEquals(0xFF118844.toInt(), custom.effectiveTextColor(FontSlot.ASSISTANT, false, TextPrimaryArgb))
        val disabled = custom.copy(customColorEnabled = false)
        assertEquals(0xFF118844.toInt(), disabled.lightTextColorArgb!!)
        assertEquals(TextPrimaryArgb, disabled.effectiveTextColor(FontSlot.ASSISTANT, false, TextPrimaryArgb))
    }

    @Test fun `theme color can be toggled after custom color is turned off`() {
        val custom = CategoryTypographySettings(customColorEnabled = true, useThemeColor = true, lightTextColorArgb = 0xFF334455.toInt())
        assertEquals(0xFF334455.toInt(), custom.effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb, 0xFF4D6BFE.toInt()))
        val restored = custom.copy(customColorEnabled = false)
        assertEquals(0xFF4D6BFE.toInt(), restored.effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb, 0xFF4D6BFE.toInt()))
        val default = restored.copy(useThemeColor = false)
        assertEquals(TextPrimaryArgb, default.effectiveTextColor(FontSlot.USER, false, TextPrimaryArgb, 0xFF4D6BFE.toInt()))
        assertEquals(0xFF334455.toInt(), default.lightTextColorArgb!!)
    }

    @Test fun `light and dark custom colors remain independent`() {
        val colors = CategoryTypographySettings(customColorEnabled = true, lightTextColorArgb = 0xFF111111.toInt(), darkTextColorArgb = 0xFFEEEEEE.toInt())
        assertEquals(0xFF111111.toInt(), colors.effectiveTextColor(FontSlot.UI, false, TextPrimaryArgb))
        assertEquals(0xFFEEEEEE.toInt(), colors.effectiveTextColor(FontSlot.UI, true, TextPrimaryArgb))
    }
}
