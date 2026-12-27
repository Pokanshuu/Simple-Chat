package com.simplechat.app.ui.settings

import com.simplechat.app.ui.theme.rememberGlassPlate
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.recordBackdrop
import dev.simpleui.android.controlPress
import dev.simpleui.android.SimpleCheckbox
import dev.simpleui.android.controlThumb
import dev.simpleui.android.controlSurface
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.styledClickable
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import com.simplechat.app.ui.theme.sharedSceneBackground
import com.simplechat.app.ui.theme.LocalBubbleBackdrop
import com.simplechat.app.ui.theme.rememberBubbleBackdrop
import com.simplechat.app.ui.theme.needsLiveSurface
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.common.screenTransform
import com.simplechat.app.ui.common.controlPalette
import com.simplechat.app.ui.theme.LocalAcrylicEnabled
import com.simplechat.app.ui.theme.LocalControlEffects
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.data.MaxPanelAccentOpacity
import com.simplechat.app.data.MaxWallpaperBlur
import com.simplechat.app.data.PanelAppearance
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SegmentedSwitch
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.LiquidSettings
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.VisualStyle
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalAccentColor
import com.simplechat.app.ui.theme.themePageBackground
import com.simplechat.app.ui.theme.WallpaperState
import com.simplechat.app.ui.theme.WallpaperImage
import com.simplechat.app.ui.theme.LocalFloatingBaseOpacity
import com.simplechat.app.ui.theme.LocalFloatingGlass
import com.simplechat.app.ui.theme.LocalPanelAccentOpacity
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.MenuBackdropHost
import com.simplechat.app.ui.theme.drawWallpaper
import com.simplechat.app.ui.theme.drawWallpaperImage
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.max



@Composable
internal fun PanelControls(panels: PanelAppearance, liveBlur: Boolean, onChange: (PanelAppearance) -> Unit) {
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val minOpacity = if (liquid) LiquidSettings.MinPanelOpacity else 0f
    ThemeEffectSlider(
        R.string.theme_base_opacity, panels.opacity.coerceAtLeast(minOpacity), minOpacity..1f,
        detentPercents = listOf(50, 85),
        detentLabels = listOf(stringResource(R.string.theme_acrylic_clear), stringResource(R.string.theme_acrylic_heavy)),
    ) {
        onChange(panels.copy(opacity = it))
    }
    if (liquid) {
        val radius = LiquidSettings.panels(panels.floatingGlass, panels.opacity).blurDp
        ThemeEffectSlider(R.string.theme_liquid_blur, panels.floatingGlass, 0f..1f,
            displayValue = stringResource(R.string.theme_liquid_radius, radius)) {
            onChange(panels.copy(floatingGlass = it))
        }
    } else {
        SettingsSwitchRow(stringResource(R.string.floating_glass_title) + " " + stringResource(R.string.theme_recommended), panels.acrylicEnabled, { onChange(panels.copy(acrylicEnabled = it)) })
        ThemeEffectSlider(R.string.theme_acrylic_strength, panels.floatingGlass, 0f..1f, panels.acrylicEnabled, defaultPercent = 25, detentPercents = listOf(25, 75), detentLabels = listOf(stringResource(R.string.theme_acrylic_clear), stringResource(R.string.theme_acrylic_heavy))) {
            onChange(panels.copy(floatingGlass = it))
        }
    }
    if ((liquid || panels.acrylicEnabled) && !liveBlur) {
        Text(
            stringResource(R.string.floating_glass_note_fallback),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Space.Screen),
        )
    }
    RowDivider(inset = Space.Screen)
    SettingsSwitchRow(stringResource(R.string.theme_apply_accent), panels.accentEnabled, { onChange(panels.copy(accentEnabled = it)) })
    ThemeEffectSlider(R.string.theme_panel_accent_opacity, panels.accentOpacity, 0f..MaxPanelAccentOpacity, panels.accentEnabled) {
        onChange(panels.copy(accentOpacity = it))
    }
    AdvancedControlOptions(panels, onChange)
}


@Composable
internal fun AdvancedControlOptions(panels: PanelAppearance, onChange: (PanelAppearance) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    RowDivider(inset = Space.Screen)
    Row(
        Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 48.dp).padding(horizontal = Space.Screen),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.theme_advanced), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Icon(AppIcons.ChevronDown, null, Modifier.size(20.dp).rotate(if (expanded) 180f else 0f))
    }
    AnimatedVisibility(expanded) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.Screen)) {
            val opacity = stringResource(R.string.theme_opacity_column)
            val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
            val acrylic = stringResource(if (liquid) R.string.theme_liquid_blur else R.string.floating_glass_title)
            val accent = stringResource(R.string.theme_accent_column)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1.4f))
                for (title in listOf(opacity, acrylic, accent)) Text(title, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
            }
            val effects = panels.controlEffects
            for (control in InterfaceControl.entries) {
                val label = stringResource(when (control) {
                    InterfaceControl.INPUT -> R.string.theme_input
                    InterfaceControl.INPUT_PANEL -> R.string.theme_input_panel
                    InterfaceControl.SIDEBAR -> R.string.theme_sidebar
                    InterfaceControl.MENU -> R.string.theme_popup
                    InterfaceControl.SCROLL_BUTTON -> R.string.theme_scroll_bottom_button
                    InterfaceControl.USER_BUBBLE -> R.string.theme_user_bubble
                    InterfaceControl.MESSAGE_INDEX -> R.string.theme_message_index
                })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1.4f), style = MaterialTheme.typography.bodyMedium)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SimpleCheckbox(
                            checked = effects.usesOpacity(control),
                            onCheckedChange = { onChange(panels.copy(controlEffects = effects.withOpacity(control, it))) },
                            palette = controlPalette(),
                            modifier = Modifier.semantics { contentDescription = "$label · $opacity" },
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SimpleCheckbox(
                            checked = effects.usesAcrylic(control),
                            onCheckedChange = { onChange(panels.copy(controlEffects = effects.withAcrylic(control, it))) },
                            palette = controlPalette(),
                            modifier = Modifier.semantics { contentDescription = "$label · $acrylic" },
                            enabled = liquid || panels.acrylicEnabled,
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SimpleCheckbox(
                            checked = effects.usesAccent(control),
                            onCheckedChange = { onChange(panels.copy(controlEffects = effects.withAccent(control, it))) },
                            palette = controlPalette(),
                            modifier = Modifier.semantics { contentDescription = "$label · $accent" },
                            enabled = panels.accentEnabled,
                        )
                    }
                }
            }
        }
    }
}


@Composable
internal fun ThemeEffectSlider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean = true, defaultPercent: Int? = null, detentPercents: List<Int> = emptyList(), detentLabels: List<String> = emptyList(), displayValue: String? = null, onChange: (Float) -> Unit) {
    val defaultValue = defaultPercent?.div(100f)
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.Screen, vertical = Space.Gap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(label),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else LocalChatColors.current.placeholder,
            )
            val percent = (value * 100).roundToInt()
            val detentIndex = detentPercents.indexOfFirst { value == it / 100f }
            val namedStop = detentLabels.getOrNull(detentIndex)
            val labelText = displayValue ?: when {
                value == defaultValue -> stringResource(R.string.theme_slider_default)
                namedStop != null -> "$namedStop $percent%"
                else -> "$percent%"
            }
            Text(labelText, style = MaterialTheme.typography.labelMedium)
        }
        AppSlider(
            value, onChange, valueRange = range, enabled = enabled, detent = defaultValue,
            detents = detentPercents.map { it / 100f },
            tickLabels = detentLabels.takeIf { it.isNotEmpty() },
            tickPositions = detentPercents.map { (it / 100f - range.start) / (range.endInclusive - range.start) },
        )
    }
}


internal fun Tool.label(): Int = when (this) {
    Tool.OPACITY -> R.string.theme_wallpaper_overlay
    Tool.DIM -> R.string.wallpaper_dim
    Tool.BLUR -> R.string.floating_glass_title
    Tool.BRIGHTNESS -> R.string.wallpaper_brightness
    Tool.CONTRAST -> R.string.wallpaper_contrast
    Tool.SATURATION -> R.string.wallpaper_saturation
}


@Composable
internal fun Tool.display(e: WallpaperEdit): String = when (this) {
    Tool.OPACITY -> "${(e.baseOpacity * 100).toInt()}%"
    Tool.DIM -> "${(e.dim * 100).toInt()}%"
    Tool.BLUR -> {
        val percentage = (e.blur * 100f / MaxWallpaperBlur).roundToInt()
        if (e.blur > 0f && percentage == 0) "<1%" else "$percentage%"
    }
    Tool.BRIGHTNESS -> signed(e.brightness)
    Tool.CONTRAST -> signed(e.contrast)
    Tool.SATURATION -> signed(e.saturation)
}


/** 1.0 为中点，显示成 −40 … +40 这种相册式的相对值。 */
internal fun signed(v: Float): String {
    val n = ((v - 1f) * 100).toInt()
    return if (n > 0) "+$n" else "$n"
}


@Composable
internal fun ToolSlider(tool: Tool, e: WallpaperEdit, onChange: (WallpaperEdit) -> Unit) {
    fun snapMid(v: Float) = if (kotlin.math.abs(v - 1f) < 0.03f) 1f else v
    when (tool) {
        Tool.OPACITY -> AppSlider(e.baseOpacity, { onChange(e.copy(baseOpacity = it)) })
        Tool.DIM -> AppSlider(e.dim, { onChange(e.copy(dim = it)) }, valueRange = 0f..0.6f)
        Tool.BLUR -> AppSlider(e.blur, { onChange(e.copy(blur = it)) }, valueRange = 0f..MaxWallpaperBlur)
        Tool.BRIGHTNESS -> AppSlider(e.brightness, { onChange(e.copy(brightness = snapMid(it))) }, valueRange = 0.6f..1.4f)
        Tool.CONTRAST -> AppSlider(e.contrast, { onChange(e.copy(contrast = snapMid(it))) }, valueRange = 0.6f..1.4f)
        Tool.SATURATION -> AppSlider(e.saturation, { onChange(e.copy(saturation = snapMid(it))) }, valueRange = 0f..1.6f)
    }
}


/** 按住看原图（不带调色、不带界面），松手恢复。 */
@Composable
internal fun CompareButton(onComparing: (Boolean) -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .clip(PillShape)
            .background(LocalChatColors.current.card)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    onComparing(true)
                    tryAwaitRelease()
                    onComparing(false)
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            AppIcons.Contrast,
            contentDescription = stringResource(R.string.wallpaper_editor_compare),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(18.dp),
        )
    }
}


@Composable
internal fun Modifier.editorAction(fill: Color, tile: Boolean = false, enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val press = rememberLiquidControlPress()
        ?: return clip(if (tile) SoftShape else PillShape).background(fill).clickable(enabled, onClick = onClick)
    val scene = LocalBackdropSource.current?.scene
    return controlPress(press)
        .then(if (tile) Modifier.controlSurface(fill, scene, press) else Modifier.controlThumb(fill, scene, press))
        .styledClickable(MaterialTheme.colorScheme.onSurface, enabled, onClick = onClick)
}


@Composable
internal fun ToolTile(label: String, value: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    val fill = if (selected) MaterialTheme.colorScheme.primary else colors.card
    val content = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Column(
        Modifier
            .widthIn(min = 76.dp)
            .editorAction(fill, tile = true, onClick = onClick)
            .padding(horizontal = Space.Inline, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(value, style = MaterialTheme.typography.labelSmall, color = content.copy(alpha = 0.72f), maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
    }
}


@Composable
internal fun EditorPill(
    text: String,
    selected: Boolean = false,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val fill = when {
        selected && filled -> MaterialTheme.colorScheme.primary
        selected -> colors.capsuleSelected
        else -> colors.card
    }
    val content = when {
        selected && filled -> MaterialTheme.colorScheme.onPrimary
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Box(
        Modifier
            .editorAction(fill, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = content)
    }
}


/** 裁切时的三分线，便于构图。 */
@Composable
internal fun CropGuides() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(alpha = 0.35f)
        for (i in 1..2) {
            val x = size.width * i / 3f
            val y = size.height * i / 3f
            drawLine(c, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            drawLine(c, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
    }
}
