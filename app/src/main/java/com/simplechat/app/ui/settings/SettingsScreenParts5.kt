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



@Composable
internal fun LoadingWordsPage(
    words: List<String>,
    useThemeColor: Boolean,
    onUseThemeColorChange: (Boolean) -> Unit,
    error: String?,
    onChange: ((List<String>) -> List<String>) -> Unit,
) {
    // 添加/编辑/删除词条的弹窗目标归 Rust `chat_ui::loading_words_sheet`（第 29 个注册表）所有；
    // rememberSaveable 保存 Rust 快照。null 关闭编辑器，空串 "" 表示添加模式。
    val sheets = rememberSaveable(saver = LoadingWordsSheetController.saver) { LoadingWordsSheetController() }
    DisposableEffect(sheets) { onDispose { sheets.close() } }
    val editing = sheets.editingWord
    val deleting = sheets.deletingWord
    val colors = LocalChatColors.current

    Text(
        text = stringResource(if (words.isEmpty()) R.string.loading_words_empty else R.string.loading_words_hint),
        style = MaterialTheme.typography.bodySmall,
        color = colors.placeholder,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
    )
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Palette,
            label = stringResource(R.string.loading_words_use_theme_color),
            checked = useThemeColor,
            onCheckedChange = onUseThemeColorChange,
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.PlusCircle,
            label = stringResource(R.string.loading_words_add),
            value = null,
            onClick = { sheets.editWord("") },
        )
        words.forEach { word ->
            RowDivider(inset = Space.Screen)
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = Space.Row)
                    .padding(start = Space.Screen, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = word,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f).padding(vertical = Space.RowPadY),
                )
                IconCircleButton(
                    icon = AppIcons.Edit,
                    contentDescription = stringResource(R.string.loading_words_edit_item, word),
                    onClick = { sheets.editWord(word) },
                    size = 48.dp,
                    iconSize = 18.dp,
                )
                IconCircleButton(
                    icon = AppIcons.Trash,
                    contentDescription = stringResource(R.string.loading_words_delete_item, word),
                    onClick = { sheets.deleteWord(word) },
                    size = 48.dp,
                    iconSize = 18.dp,
                    tint = colors.danger,
                )
            }
        }
    }
    error?.let {
        Text(it, color = colors.danger, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp))
    }
    Spacer(Modifier.height(24.dp))

    editing?.let { original ->
        val blank = stringResource(R.string.loading_words_invalid)
        val duplicate = stringResource(R.string.loading_words_duplicate)
        TextInputDialog(
            title = stringResource(if (original.isEmpty()) R.string.loading_words_add else R.string.loading_words_edit),
            initial = original,
            placeholder = stringResource(R.string.loading_words_placeholder),
            onDismiss = { sheets.closeEdit() },
            validate = { raw ->
                val word = normalizeLoadingWord(raw)
                when {
                    word.isEmpty() -> blank
                    word != original && word in words -> duplicate
                    else -> null
                }
            },
            onConfirm = { raw ->
                val word = normalizeLoadingWord(raw)
                onChange { current ->
                    when {
                        word == original || word in current -> current
                        original.isEmpty() -> current + word
                        else -> current.map { if (it == original) word else it }
                    }
                }
                sheets.closeEdit()
            },
        )
    }
    deleting?.let { word ->
        AppConfirmDialog(
            title = stringResource(R.string.loading_words_delete_item, word),
            confirmText = stringResource(R.string.action_delete),
            onDismiss = { sheets.closeDelete() },
            onConfirm = {
                onChange { it - word }
                sheets.closeDelete()
            },
            destructive = true,
        )
    }
}


/** 单选行：图标 + 标题 + 选中时行尾一个主色对勾。 */
@Composable
internal fun SettingsChoiceRow(
    icon: ImageVector?,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SimpleSettingsChoiceRow(
        icon = icon,
        label = label,
        selected = selected,
        checkIcon = AppIcons.Check,
        onClick = onClick,
        style = settingsStyle(),
    )
}


// ══════════════════════════════════════════════════════════
//  二级：朗读音色
// ══════════════════════════════════════════════════════════

/**
 * 朗读音色选择。
 *
 * 为什么是"列表 + 试听"而不是下拉框：音色名是 `zh-cn-x-ccc-local` 这种机器标识，
 * 光看名字根本分不出区别 —— 唯一的判断方式就是**听一句**。所以每一行都带试听，
 * 选中后也顺手念一遍（见调用处）。
 */
