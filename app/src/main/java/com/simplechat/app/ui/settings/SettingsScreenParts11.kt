package com.simplechat.app.ui.settings

import android.content.Intent
import java.io.File
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import com.simplechat.app.data.ChatRepository
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlin.reflect.KProperty
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import com.simplechat.app.BuildConfig
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.ui.common.MenuShape
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.common.BubbleShapeOut
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.data.ApiKey
import com.simplechat.app.net.UpdateChecker
import com.simplechat.app.net.UpdateDownloader
import com.simplechat.app.net.UpdateInstaller
import com.simplechat.app.net.DeepSeekBalance
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.data.AppLanguage
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.ThinkingAfter
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.normalizeLoadingWord
import com.simplechat.app.data.ApiProfile
import com.simplechat.app.data.BalancedAutoCompactThresholdPercent
import com.simplechat.app.data.DefaultAutoCompactThresholdSentinel
import com.simplechat.app.data.MinAutoCompactThresholdPercent
import com.simplechat.app.data.userMessage
import com.simplechat.app.data.copyExportFile
import com.simplechat.app.data.copyExportFileToDescriptor
import com.simplechat.app.data.destinationSize
import com.simplechat.app.data.stageArchive
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.ReasoningWire
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.DeepSeekTts
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuCheck
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.chat.SpeechVoice
import com.simplechat.app.ui.chat.autoCompactDefaultThresholdPercent
import com.simplechat.app.ui.chat.autoCompactThresholdPercent
import com.simplechat.app.ui.chat.autoCompactThresholdTokensForSetting
import com.simplechat.app.ui.chat.autoCompactThresholdTokensForPercent
import com.simplechat.app.ui.chat.loadSpeechVoices
import com.simplechat.app.ui.chat.rememberSpeechOutput
import com.simplechat.app.ui.common.PageHeaderAction
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.CloudSyncEnabled
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.screenTransform
import com.simplechat.app.ui.common.pageUnderlay
import dev.simpleui.android.simpleRowClick
import androidx.compose.ui.draw.clipToBounds
import dev.simpleui.android.CornerGeometry
import dev.simpleui.android.LensScene
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.liveWindowBackdrop
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.styledClickable
import dev.simpleui.android.styledSelectable
import dev.simpleui.android.SimpleSettingsActionRow
import dev.simpleui.android.SimpleDialogTextAction
import dev.simpleui.android.SimpleSettingsCard
import dev.simpleui.android.SimpleSettingsChoiceRow
import dev.simpleui.android.SimpleSettingsInfoRow
import dev.simpleui.android.SimpleSettingsRowDivider
import dev.simpleui.android.SimpleSettingsSectionLabel
import dev.simpleui.android.SimpleSettingsStyle
import dev.simpleui.android.SimpleSettingsToggleRow
import dev.simpleui.android.SimpleSettingsValueRow
import dev.simpleui.android.styledSurface
import dev.simpleui.android.progressiveGlassEdge
import dev.simpleui.android.LiquidGrid
import androidx.compose.ui.platform.testTag
import dev.simpleui.android.ViewportEdge
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.drawWallpaper
import androidx.compose.ui.draw.drawBehind
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.dialogBackdropScene
import com.simplechat.app.ui.theme.primary
import com.simplechat.app.ui.theme.rememberGlassPlate
import com.simplechat.app.ui.theme.tokens.AppTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull



// ══════════════════════════════════════════════════════════
//  三级：开源许可与版权
// ══════════════════════════════════════════════════════════

/**
 * 第三方组件清单。
 *
 * 合规要的是**每个组件的五项**：名称与版本、许可证、版权所有、官方链接、许可证全文。
 * 这必须是一页能逐条读的清单 —— 挤在「关于」页里的 `名字 (MIT)` 便签既查不到版本，
 * 也拿不到版权方。
 */

@Composable
internal fun LicensesPage() {
    val colors = LocalChatColors.current
    var selected by remember { mutableStateOf<LicenseEntry?>(null) }

    SettingsSectionLabel(stringResource(R.string.licenses_third_party))

    SettingsCard {
        thirdPartyLicenses.forEachIndexed { index, entry ->
            if (index > 0) RowDivider(inset = 16.dp)
            LicenseRow(entry = entry, onClick = { selected = entry })
        }
    }

    SettingsSectionLabel(stringResource(R.string.licenses_reference_title))

    SettingsCard {
        referenceCredits.forEachIndexed { index, textRes ->
            if (index > 0) RowDivider(inset = 16.dp)
            Text(
                text = stringResource(textRes),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.processText,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.Screen, vertical = Space.RowPadY),
            )
        }
    }

    selected?.let { entry ->
        LicenseDetailDialog(entry = entry, onDismiss = { selected = null })
    }
}


/** 清单里的一行：名称 + 版本 · 许可证 + 版权方。 */
@Composable
internal fun LicenseRow(entry: LicenseEntry, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(3.dp))
            Text(
                text = "${entry.version} · ${entry.license}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.size(2.dp))
            Text(
                text = entry.copyright,
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.size(8.dp))
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = colors.placeholder,
            modifier = Modifier.size(16.dp),
        )
    }
}


/** 单个组件的详情：五项信息齐全，链接可直接打开。 */
@Composable
internal fun LicenseDetailDialog(entry: LicenseEntry, onDismiss: () -> Unit) {
    val motion = rememberDialogMotion()
    Dialog(onDismissRequest = { motion.run(onDismiss) }) {
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth(),
            contentModifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        ) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.size(12.dp))
            InfoRow(label = stringResource(R.string.license_version), value = entry.version)
            RowDivider(inset = 16.dp)
            InfoRow(label = stringResource(R.string.license_type), value = entry.license)
            RowDivider(inset = 16.dp)
            InfoRow(label = stringResource(R.string.license_copyright), value = entry.copyright)
            RowDivider(inset = 16.dp)
            LinkRow(
                label = stringResource(R.string.license_project),
                value = entry.projectUrl,
                url = entry.projectUrl,
            )
            RowDivider(inset = 16.dp)
            LinkRow(
                label = stringResource(R.string.license_full_text),
                value = entry.licenseUrl,
                url = entry.licenseUrl,
            )
            Spacer(Modifier.size(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextAction(stringResource(R.string.action_close), onClick = { motion.run(onDismiss) })
            }
        }
    }
}


// ══════════════════════════════════════════════════════════
//  基础组件
// ══════════════════════════════════════════════════════════

@Composable
fun SettingsTopBar(title: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val liquid = LocalVisualStyle.current == UiStylePreset.LIQUID
    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(if (liquid) LiquidGrid.headerHeight else 56.dp)
            .testTag("settings-header-row"),
    ) {
        PageHeaderAction(
            icon = AppIcons.ChevronLeft,
            contentDescription = stringResource(R.string.action_back),
            onClick = onBack,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = if (liquid) LiquidGrid.headerTargetInset else 10.dp),
        )

        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 64.dp),
        )
    }
}


internal fun Modifier.settingsSectionGrid(): Modifier =
    padding(start = 4.dp, top = Space.Section, bottom = Space.Gap)


@Composable
fun SettingsSectionLabel(text: String) {
    // 分组标签的次级文字色、排版与 4dp/24dp/8dp 间距来自共享 SimpleSettingsSectionLabel。
    SimpleSettingsSectionLabel(text = text, style = settingsStyle())
}


@Composable
fun SettingsCard(content: @Composable () -> Unit) {
    SimpleSettingsCard(
        style = settingsStyle(),
        shape = MenuShape,
        // Keep rows flush with the card's rounded contour. A Liquid-only 4dp
        // vertical inset left the neutral hover/press mask short of the card's
        // top/bottom rounded edges on first/last rows.
        verticalPadding = 0.dp,
    ) { content() }
}


@Composable
internal fun RowDivider(inset: androidx.compose.ui.unit.Dp = Space.Screen + Space.Icon + Space.IconGap) {
    SimpleSettingsRowDivider(
        color = LocalChatColors.current.divider,
        inset = inset,
    )
}


/** 宿主主题 → 共享设置页/列表行轮子的调色板与排版。 */
@Composable
internal fun settingsStyle(): SimpleSettingsStyle {
    val colors = LocalChatColors.current
    return SimpleSettingsStyle(
        cardColor = colors.card,
        dividerColor = colors.divider,
        primary = MaterialTheme.colorScheme.primary,
        onSurface = MaterialTheme.colorScheme.onSurface,
        muted = colors.placeholder,
        onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant,
        danger = colors.danger,
        titleStyle = MaterialTheme.typography.titleSmall,
        bodyStyle = MaterialTheme.typography.bodyMedium,
        labelStyle = MaterialTheme.typography.labelMedium,
        hintStyle = MaterialTheme.typography.labelSmall,
    )
}


/**
 * 读系统音色列表的超时。
 *
 * `TextToSpeech` 的初始化回调在个别设备上可能永远不来（引擎被禁用 / 服务被冻结）。
 * 不设上限的话，音色页会永远停在「正在读取…」—— 用户既看不到音色、也不知道该怎么办。
 */

internal const val TtsVoiceLoadTimeoutMs = 4_000L


/**
 * 主题色菜单里的一个色块。
 *
 * 选中的那个在**外面**套一圈描边，而不是压着色块边缘画 ——
 * 色块本身不因为"选中"而变形，只是外圈标出"当前是这个"。
 *
 * 描边色用 `onSurface`（浅色下近黑、深色下近白）：不写死黑色，
 * 否则深色主题下选中态就看不见了。
 */
