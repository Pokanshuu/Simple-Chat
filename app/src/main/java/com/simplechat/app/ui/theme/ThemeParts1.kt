package com.simplechat.app.ui.theme

import dev.simpleui.android.LiquidShape
import dev.simpleui.android.LocalRippleSampler
import dev.simpleui.android.LiquidSettings
import dev.simpleui.android.NoInkIndication
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.LocalRippleConfiguration
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SimpleUiStyle
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.material
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.simplechat.app.ui.theme.tokens.ThemeTokens
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.simplechat.app.data.FontSlot
import com.simplechat.app.data.TypographyDraft
import com.simplechat.app.data.TypographySettings
import com.simplechat.app.R
import com.simplechat.app.data.Res


internal fun staticScheme(dark: Boolean, accent: AccentColor): ColorScheme {
    val primary = accent.primary(dark)
    val tint = tintOf(primary, dark)
    return if (dark) {
        darkColorScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = tint,
            onPrimaryContainer = primary,
            background = PageBgDark,
            onBackground = TextPrimaryDark,
            surface = CardDark,
            onSurface = TextPrimaryDark,
            surfaceVariant = FieldBgDark,
            onSurfaceVariant = TextSecondaryDark,
            outline = OutlineDark,
            outlineVariant = DividerDark,
            error = DangerRedDark,
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = tint,
            onPrimaryContainer = primary,
            background = PageBgLight,
            onBackground = TextPrimaryLight,
            surface = CardLight,
            onSurface = TextPrimaryLight,
            surfaceVariant = FieldBgLight,
            onSurfaceVariant = TextSecondaryLight,
            outline = OutlineLight,
            outlineVariant = DividerLight,
            error = DangerRed,
            onError = Color.White,
        )
    }
}


/**
 * @param accent 主题色（设置页「个性化 → 主题色」）。只影响品牌色那一族，
 *   页面底色与功能色不动 —— 见 [AccentColor]。
 * @param fontScale 全局字号倍率（设置页「字体大小」）。
 *
 * 用 `LocalDensity.fontScale` 实现，而不是逐个改 `TextStyle`：
 * `sp` 换算受影响、`dp` 布局不受影响 —— 正是"只调字号"的语义，
 * 且对 `MarkdownBodyStyle`、`CodeTextStyle` 这些散落的样式一并生效，
 * 不会漏改。
 */

@Composable
fun SimpleChatTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    accent: AccentColor = AccentColor.BLUE,
    uiStyle: UiStylePreset = UiStylePreset.SIMPLE,
    inputStyle: InputStylePreset = InputStylePreset.SIMPLE,
    fontScale: Float = 1f,
    /** 软件 UI 字体层；null = 系统字体。不影响用户发言与模型回复（那两层各自覆盖）。 */
    uiFontFamily: FontFamily? = null,
    typographySettings: TypographySettings? = null,
    typographyFonts: TypographyFonts = TypographyFonts(ui = uiFontFamily),
    /**
     * 主题文件（docs/33）。null = 内置主题。解析顺序：内置默认值 ← 主题文件 ← 用户设置（accent 等），
     * 最后由 [com.simplechat.app.ui.theme.tokens.ThemeResolver] 做可读性兜底。
     */
    themeSpec: com.simplechat.app.ui.theme.tokens.ThemeSpec? = null,
    liquidSettings: LiquidSettings = LiquidSettings(),
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val tokens = androidx.compose.runtime.remember(dark, accent, uiStyle, themeSpec) {
        val base = com.simplechat.app.ui.theme.tokens.ThemeTokens(
            dark = dark,
            colors = chatColors(dark, accent),
            scheme = staticScheme(dark, accent),
        )
        val resolved = com.simplechat.app.ui.theme.tokens.ThemeResolver.resolve(base, themeSpec).tokens
        when (uiStyle) {
            UiStylePreset.SIMPLE -> resolved
            UiStylePreset.LIQUID -> resolved.copy(
                shapes = resolved.shapes.copy(
                    soft = LiquidShape.soft, menu = LiquidShape.menu, container = LiquidShape.panel,
                    bubble = LiquidShape.bubble, bubbleTail = LiquidShape.bubble,
                ),
                surface = resolved.surface.copy(
                    material = uiStyle.material(resolved.surface.material),
                    drawerFloor = LiquidShape.drawerOpacityFloor,
                    userBubbleFloor = LiquidShape.userBubbleOpacityFloor,
                ),
            )
        }
    }
    val scheme = tokens.scheme

    val baseDensity = LocalDensity.current

    val systemTextScale = baseDensity.fontScale
    val typographyGlobalScale = systemTextScale * fontScale
    CompositionLocalProvider(
        com.simplechat.app.ui.theme.tokens.LocalThemeTokens provides tokens,
        // Simple UI's shared row/button wheels read the host's native frame
        // sampler here. Without it Simple would fall back to the platform
        // indication; Liquid rows are ripple-free either way.
        LocalRippleSampler provides com.simplechat.app.ui.common.nativeRippleSampler,
        // 旧入口保留：LocalChatColors 与 MaterialTheme.colorScheme 都来自同一份 tokens，
        // 存量组件不用改就能吃到主题文件（迁移计划见 docs/33 §33.7）。
        LocalChatColors provides tokens.colors,
        LocalIsDarkTheme provides dark,
        LocalAccentColor provides accent,
        LocalInputStyle provides inputStyle,
        LocalTypographySettings provides typographySettings,
        LocalTypographyFonts provides typographyFonts,
        LocalTypographyGlobalScale provides typographyGlobalScale,
        LocalSystemTextScale provides systemTextScale,
        LocalBaseTextScheme provides scheme,
        LocalBaseChatColors provides tokens.colors,
        LocalDensity provides Density(
            density = baseDensity.density,
            fontScale = baseDensity.fontScale * fontScale,
        ),
    ) {
        SimpleUiStyle(uiStyle, dark, tokens.surface.material, liquid = liquidSettings) {
            MaterialTheme(
                colorScheme = scheme,
                typography = if (uiFontFamily != null) SimpleChatTypography.withFontFamily(uiFontFamily) else SimpleChatTypography,
            ) {
                ThemeContent(scheme.onBackground) {
                    TypographyCategory(FontSlot.UI, content)
                }
            }
        }
    }
}
