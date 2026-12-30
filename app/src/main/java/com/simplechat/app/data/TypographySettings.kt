package com.simplechat.app.data

import kotlinx.serialization.Serializable

/** Independent typography overrides for one of the existing font slots. */
@Serializable
data class CategoryTypographySettings(
    /** Last custom value is retained while the override is disabled. */
    val fontScale: Float? = null,
    val overrideFontSizeEnabled: Boolean = false,
    val customColorEnabled: Boolean = false,
    val lightTextColorArgb: Int? = null,
    val darkTextColorArgb: Int? = null,
    /** Only meaningful for [FontSlot.USER]; retained when custom color is enabled. */
    val useThemeColor: Boolean = false,
) {
    /**
     * Effective font scale for this category (former Rust `typography_settings`):
     * an enabled size override uses the custom value and falls back to
     * [globalScale] when it is missing; a disabled override always follows
     * [globalScale] while retaining the stored custom value.
     */
    fun effectiveFontScale(globalScale: Float): Float =
        if (overrideFontSizeEnabled) fontScale ?: globalScale else globalScale

    /**
     * Effective text colour (former Rust `typography_settings`):
     * - enabled custom colour wins with [lightTextColorArgb]/[darkTextColorArgb]
     *   for the current [isDark] theme, falling back to [defaultArgb] when that
     *   side is absent;
     * - otherwise the USER slot may use [themeArgb] when `useThemeColor` is on
     *   and a theme colour is provided;
     * - everything else uses [defaultArgb].
     */
    fun effectiveTextColor(slot: FontSlot, isDark: Boolean, defaultArgb: Int, themeArgb: Int? = null): Int {
        if (customColorEnabled) {
            return (if (isDark) darkTextColorArgb else lightTextColorArgb) ?: defaultArgb
        }
        if (slot == FontSlot.USER && useThemeColor) {
            themeArgb?.let { return it }
        }
        return defaultArgb
    }
}

/** Persisted text settings. Missing/invalid legacy data decodes to these defaults. */
@Serializable
data class TypographySettings(
    val user: CategoryTypographySettings = CategoryTypographySettings(),
    val assistant: CategoryTypographySettings = CategoryTypographySettings(),
    val ui: CategoryTypographySettings = CategoryTypographySettings(),
) {
    operator fun get(slot: FontSlot): CategoryTypographySettings = when (slot) {
        FontSlot.USER -> user
        FontSlot.ASSISTANT -> assistant
        FontSlot.UI -> ui
    }

    fun withSlot(slot: FontSlot, value: CategoryTypographySettings): TypographySettings = when (slot) {
        FontSlot.USER -> copy(user = value)
        FontSlot.ASSISTANT -> copy(assistant = value)
        FontSlot.UI -> copy(ui = value)
    }

    val hasFontSizeOverride: Boolean
        get() = user.overrideFontSizeEnabled || assistant.overrideFontSizeEnabled || ui.overrideFontSizeEnabled
}

/** Single editor draft, committed atomically with the existing custom-theme preferences. */
data class TypographyDraft(
    val fontScale: Float,
    val followSystemFont: Boolean,
    val uiFontId: String?,
    val userFontId: String?,
    val assistantFontId: String?,
    val typography: TypographySettings,
)
