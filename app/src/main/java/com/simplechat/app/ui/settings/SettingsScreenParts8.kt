package com.simplechat.app.ui.settings

import android.content.Intent
import java.io.File
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuCheck
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.styledClickable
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.drawWallpaper
import androidx.compose.ui.draw.drawBehind
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.primary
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
//  二级：API 配置
// ══════════════════════════════════════════════════════════

/**
 * 二级：单个 API 配置档。
 *
 * 动线按「先定义连什么，再认证，再连接取模型，最后按需调参」排：
 * 1 基础信息（名称 / 服务商 / API 协议 / Base URL）→ 2 认证（API Key）→
 * 3 连接与模型（测试连接并获取模型列表 → 选择模型 → 模型能力与参数）。
 * 协议通道、智能搜索、地区等按需项收进默认折叠的「高级设置」。
 *
 * 持久化仍是即时保存：所有行只发原有回调，没有新增保存/完成按钮。
 */
@Composable
internal fun ApiPage(
    stored: StoredSettings,
    profile: ApiProfile,
    onRename: () -> Unit,
    provider: ProviderKind,
    testing: Boolean,
    testResult: String?,
    onPick: (SettingsDialog) -> Unit,
    profileError: String?,
    onTest: () -> Unit,
    onWebSearch: (Boolean) -> Unit,
) {
    val colors = LocalChatColors.current
    var advancedExpanded by rememberSaveable(profile.id) { mutableStateOf(false) }

    /*
     * 测试失败时 PageBody 用 `api_test_failed`（"连接失败：<原因>"）拼 testResult；
     * 成功则用 `api_test_ok`。这里只取失败模板 %1$s 之前的固定前缀做颜色判定，
     * 不改 PageBody、也不依赖成功文案的具体措辞；异常仍走 profileError。
     */
    val failurePrefix = stringResource(R.string.api_test_failed, "\u0000").substringBefore('\u0000')

    // 能力摘要与 ModelCapabilities 对话框同源：内置能力表 + 端点元数据 + 手动覆盖。
    val modelInfo = stored.modelId.takeIf { it.isNotBlank() }?.let { id ->
        ModelCatalog.find(provider, id, stored.modelContextWindows, stored.modelMetadata, stored.modelOverrides)
    }
    val capabilitySummary = modelInfo?.let { info ->
        val parts = mutableListOf<String>()
        parts += stringResource(R.string.api_flow_summary_context, TokenEstimate.format(info.contextWindow))
        info.maxOutputTokens?.takeIf { it > 0 }?.let {
            parts += stringResource(R.string.api_flow_summary_output, TokenEstimate.format(it))
        }
        if (info.supportsVision) parts += stringResource(R.string.api_flow_summary_vision)
        if (info.supportsThinking) parts += stringResource(R.string.api_flow_summary_thinking)
        parts.joinToString(" · ")
    }
    /*
     * 与「选择模型」对话框（ModelCatalog.pickerModels）同口径：
     * 远端列表或内置目录任一非空，选择器里就有可选项。
     */
    val hasPickableModels = stored.modelIds.any { it.isNotBlank() } || ModelCatalog.knownModels(provider).isNotEmpty()

    profileError?.let {
        Text(
            it,
            color = colors.danger,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }

    // ── 1 基础信息：先定义「连什么」──────────────────────────
    SettingsSectionLabel(stringResource(R.string.api_flow_section_basics))
    SettingsCard {
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.api_flow_profile_name),
            value = profile.name,
            onClick = onRename,
        )
        RowDivider(inset = 16.dp)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.label_provider),
            value = provider.displayName,
            onClick = { onPick(SettingsDialog.Provider) },
        )
        RowDivider(inset = 16.dp)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.api_flow_protocol),
            value = stringResource(ApiStylePreference.fromId(stored.apiStyleId).labelRes),
            onClick = { onPick(SettingsDialog.ApiStyle) },
        )
        RowDivider(inset = 16.dp)
        SettingsNavRow(
            icon = null,
            label = "Base URL",
            // 空白时显示该服务商实际会用的默认地址；CUSTOM 没有默认值才显示「未设置」。
            value = stored.baseUrl.ifBlank { provider.defaultBaseUrl }
                .ifBlank { stringResource(R.string.api_flow_unset) },
            onClick = { onPick(SettingsDialog.BaseUrl) },
        )
    }

    // ── 2 认证 ──────────────────────────────────────────────
    SettingsSectionLabel(stringResource(R.string.api_flow_section_auth))
    SettingsCard {
        SettingsNavRow(
            icon = null,
            label = "API Key",
            // 只展示「有没有」，不回显任何明文/密文。
            value = stringResource(if (profile.apiKeyEncrypted.isNotBlank()) R.string.api_profile_key_saved else R.string.api_key_unset),
            onClick = { onPick(SettingsDialog.ApiKey) },
        )
    }

    // ── 3 连接与模型：先测通拿到列表，再选模型，最后才调能力 ──
    SettingsSectionLabel(stringResource(R.string.api_flow_section_connection))
    SettingsCard {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 主操作：唯一一个主色胶囊按钮；testing 时禁用并切换为进行中文案。
            CapsuleButton(
                text = if (testing) stringResource(R.string.api_flow_testing_models)
                    else stringResource(R.string.api_flow_test_models),
                onClick = onTest,
                selected = true,
                enabled = !testing,
                leadingIcon = AppIcons.Refresh,
                modifier = Modifier.heightIn(min = 48.dp),
            )
            testResult?.let { result ->
                Spacer(Modifier.size(8.dp))
                Text(
                    text = result,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (failurePrefix.isNotEmpty() && result.startsWith(failurePrefix)) colors.danger else colors.placeholder,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Space.Screen),
                )
            }
        }
        RowDivider(inset = 16.dp)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.api_flow_pick_model),
            // 自定义服务商初始没有模型，空串不该显示成一行空白
            value = stored.modelId.ifBlank { stringResource(R.string.api_model_unset) },
            onClick = { onPick(SettingsDialog.Model) },
        )
        if (stored.modelId.isBlank() && !hasPickableModels) {
            // 列表为空时模型选择器里没有可选项，只留一句最短的出口提示。
            Text(
                text = stringResource(R.string.api_flow_model_empty),
                style = MaterialTheme.typography.labelMedium,
                color = colors.placeholder,
                modifier = Modifier.padding(start = Space.Screen, end = Space.Screen, bottom = 12.dp),
            )
        }
        if (modelInfo != null) {
            RowDivider(inset = 16.dp)
            ApiModelCapabilityRow(summary = capabilitySummary) { onPick(SettingsDialog.ModelCapabilities) }
        }
    }

    Spacer(Modifier.size(16.dp))

    /*
     * 高级设置（默认折叠）。
     *
     * 协议已在「基础信息」里可选，这里只放按需调整的联网与地区 ——
     * 不重复展示同一设置，折叠也让首屏只保留主路径。
     * 联网搜索的显示条件与回调保持原样：只有扩展通道才有意义，
     * OpenAI 兼容通道不显示一个打开了也没用的开关。
     */
    SettingsCard {
        SettingsValueRow(
            icon = null,
            label = stringResource(R.string.api_flow_advanced),
            value = null,
            trailingIcon = if (advancedExpanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
            onClick = { advancedExpanded = !advancedExpanded },
        )
        Column(Modifier.fillMaxWidth()) {
            AnimatedVisibility(visible = advancedExpanded) {
                Column(Modifier.fillMaxWidth()) {
                    if (stored.supportsWebSearch) {
                        RowDivider(inset = 16.dp)
                        SettingsSwitchRow(
                            icon = null,
                            label = stringResource(R.string.settings_web_search),
                            checked = stored.webSearch,
                            onCheckedChange = onWebSearch,
                        )
                    } else if (isOfficialDeepSeekEndpoint(stored.baseUrl) && stored.modelId == com.simplechat.app.net.DEEPSEEK_PRO) {
                        RowDivider(inset = 16.dp)
                        Text(
                            text = stringResource(R.string.api_flow_pro_search_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.placeholder,
                            modifier = Modifier.padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                        )
                    }
                    RowDivider(inset = 16.dp)
                    SettingsNavRow(
                        icon = null,
                        label = stringResource(R.string.settings_location),
                        value = stored.locationRegion.ifBlank {
                            stringResource(R.string.settings_location_hint_short)
                        },
                        onClick = { onPick(SettingsDialog.Location) },
                    )
                }
            }
        }
    }
}


/**
 * 选中模型后的次级入口：标题 + 一行能力摘要 + 右箭头。
 *
 * 摘要来自与「模型能力」对话框同源的有效 [com.simplechat.app.net.ModelInfo]
 * （上下文窗口 / 最大输出 / 视觉 / 思考）；最大输出拿不到就省略该项。
 * 行高、内边距与按下反馈沿用设置行节奏，外观与 SettingsNavRow 对齐。
 */
@Composable
private fun ApiModelCapabilityRow(summary: String?, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .styledClickable(MaterialTheme.colorScheme.onSurface, neutralFeedback = true, onClick = onClick)
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.IconGap),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = stringResource(R.string.api_flow_model_params),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
                )
            }
        }
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = colors.placeholder,
            modifier = Modifier.size(16.dp),
        )
    }
}


@Composable
internal fun ApiProfilesPage(
    stored: StoredSettings, error: String?, onSelect: (ApiProfile) -> Unit,
    onNew: () -> Unit, onCopy: () -> Unit, onEdit: (ApiProfile) -> Unit, onDelete: (ApiProfile) -> Unit,
) {
    val colors = LocalChatColors.current
    SettingsSectionLabel(stringResource(R.string.api_profiles_title))
    error?.let { Text(it, color = colors.danger) }
    SettingsCard {
        stored.apiProfiles.forEachIndexed { index, profile ->
            if (index > 0) RowDivider(inset = 16.dp)
            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { onSelect(profile) }.padding(horizontal = Space.Screen, vertical = Space.RowPadY)) {
                    Text(profile.name, style = MaterialTheme.typography.titleSmall,
                        color = if (profile.id == stored.activeApiProfileId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    val provider = ProviderKind.entries.firstOrNull { it.name == profile.providerId }
                    Text(listOfNotNull(provider?.displayName, profile.modelId.takeIf { it.isNotBlank() }).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = colors.placeholder,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (profile.baseUrl.isNotBlank()) Text(profile.baseUrl,
                        style = MaterialTheme.typography.labelSmall, color = colors.placeholder,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(if (profile.id == stored.activeApiProfileId) R.string.api_profile_selected
                        else if (profile.apiKeyEncrypted.isNotBlank()) R.string.api_profile_key_saved else R.string.api_key_unset),
                        style = MaterialTheme.typography.labelSmall, color = colors.placeholder)
                }
                IconCircleButton(AppIcons.Edit, stringResource(R.string.api_profile_edit), { onEdit(profile) }, size = 36.dp, iconSize = 18.dp)
                if (stored.apiProfiles.size > 1) IconCircleButton(AppIcons.Trash,
                    stringResource(R.string.api_profile_delete), { onDelete(profile) }, size = 36.dp, iconSize = 18.dp)
            }
        }
    }
    Spacer(Modifier.size(16.dp))
    SettingsCard {
        SettingsActionRow(stringResource(R.string.api_profile_new), null, onNew, icon = AppIcons.PlusCircle)
        RowDivider(inset = 16.dp)
        SettingsActionRow(stringResource(R.string.api_profile_copy), null, onCopy)
    }
}


// ══════════════════════════════════════════════════════════
//  二级：预设（系统提示词库）
// ══════════════════════════════════════════════════════════

/**
 * 预设 = **一段可命名的系统提示词**（设计文档 §9.1.1①）。
 *
 * 刻意不做结构化字段、不兼容外部角色卡格式 —— 那些约束最终都会限制表达。
 * 一个会话可挂多条，按顺序拼接。
 */

@Composable
internal fun PresetsPage(
    presets: List<Preset>,
    onEdit: (Preset?) -> Unit,
    onDelete: (Preset) -> Unit,
) {
    val colors = LocalChatColors.current

    SettingsSectionLabel(stringResource(R.string.settings_group_presets))

    if (presets.isEmpty()) {
        SettingsCard {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.preset_empty),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.placeholder,
                )
            }
        }
    } else {
        SettingsCard {
            presets.forEachIndexed { index, preset ->
                if (index > 0) RowDivider(inset = 16.dp)
                PresetRow(
                    preset = preset,
                    onEdit = { onEdit(preset) },
                    onDelete = { onDelete(preset) },
                )
            }
        }
    }

    Spacer(Modifier.size(12.dp))

    SettingsCard {
        SettingsActionRow(
            label = stringResource(R.string.preset_new),
            hint = stringResource(R.string.preset_new_hint),
            onClick = { onEdit(null) },
        )
    }

    Spacer(Modifier.size(16.dp))

    Text(
        text = stringResource(R.string.preset_order_hint),
        style = MaterialTheme.typography.labelSmall,
        color = colors.placeholder,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}
