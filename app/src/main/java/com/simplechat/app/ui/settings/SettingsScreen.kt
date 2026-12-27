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



/**
 * 设置页内的页面层级。
 *
 * [depth] 只用来判断转场方向：子页从右侧进来，返回时原路退回。
 */

enum class SettingsPage(private val parentName: String?) {
    ROOT(null),
    DATA("ROOT"),
    API_PROFILES("ROOT"),
    API_PROFILE("API_PROFILES"),
    SEARCH_API("API_PROFILES"),
    FILES_API("API_PROFILES"),
    IMAGE_API("API_PROFILES"),
    PRESETS("ROOT"),
    MEMORY("ROOT"),
    /** 外观：主题模式、主题色、字体大小入口。 */
    APPEARANCE("ROOT"),
    /** 对话行为：思考折叠、搜索范围等开关。 */
    CHAT("ROOT"),
    /** 自动压缩阈值（对话行为 → 二级）。 */
    AUTO_COMPACT("CHAT"),
    /** 实验性思维链风格设置（对话行为 → 对话风格）。 */
    COT_STYLE("CHAT"),
    /** 思考过程：总开关 + 生成中 / 生成结束两阶段策略（对话行为 → 二级，docs/42）。 */
    THINKING("CHAT"),
    SEARCH_SETTINGS("CHAT"),
    LOADING_WORDS("CHAT"),
    /** 朗读音色（系统 TTS）。 */
    VOICE("ROOT"),
    /** 第三方声音模型（朗读 → 第三方声音 API 二级页）。 */
    VOICE_API("VOICE"),
    /** 回收站（数据管理 → 二级）。 */
    TRASH("DATA"),
    /** 云同步（数据管理 → 二级，docs/40）。 */
    SYNC("DATA"),
    /** 用量与余额：账户余额 + 全部会话累计消耗。 */
    USAGE("ROOT"),
    ABOUT("ROOT"),
    /** 开源许可与版权清单（关于 → 二级）。 */
    LICENSES("ABOUT"),
    /** 诊断日志（关于 → 二级；复制/导出当前运行日志）。 */
    DIAGNOSTICS("ABOUT");

    /** 返回键回到哪一页；层级只在这里声明一次，转场方向也由它推出。 */
    val parent: SettingsPage? get() = parentName?.let { valueOf(it) }
    val depth: Int get() = parent?.let { it.depth + 1 } ?: 0

    /**
     * 与 Rust `chat_ui::settings_nav::SettingsPage` 共用的 wire id：
     * 枚举名小写（`API_PROFILES` → `api_profiles`，`COT_STYLE` → `cot_style`）。
     * Rust 的 parent 表与合法页集合由单测锁定；`SettingsNavControllerTest`
     * 会把每个枚举项经真实 JNI 走一遍 `open` / `back`，确保两边一致。
     */
    val wire: String get() = name.lowercase()

    companion object {
        /** 未知/损坏的 wire id 一律回落到首页（Rust 侧 restore 也回落到 root）。 */
        fun fromWire(id: String): SettingsPage = entries.firstOrNull { it.wire == id } ?: ROOT
    }
}


internal enum class ModelCapabilityField(val label: Int) {
    VISION(R.string.api_model_vision), THINKING(R.string.api_model_thinking),
    CONTEXT(R.string.api_model_context), WIRE(R.string.api_model_wire),
}


internal sealed interface SettingsDialog {
    data object Provider : SettingsDialog
    data object BaseUrl : SettingsDialog
    data object Model : SettingsDialog
    /** 手动填写模型 id：端点没实现 `/models`、或列表里没有目标模型时的出口。 */
    data object ModelManual : SettingsDialog
    data object ModelCapabilities : SettingsDialog
    data class ModelCapability(val field: ModelCapabilityField) : SettingsDialog
    data object ApiKey : SettingsDialog
    data class ApiProfileName(val profile: ApiProfile? = null, val copyCurrent: Boolean = false) : SettingsDialog
    data class DeleteApiProfile(val profile: ApiProfile) : SettingsDialog
    data object DeleteAll : SettingsDialog
    data object DeepSeekShareLink : SettingsDialog
    data class DeepSeekSharePreview(val file: File, val preview: DeepSeekShare.Preview) : SettingsDialog
    data object ImportMode : SettingsDialog
    /** 协议通道（自动 / OpenAI 兼容 / Anthropic 兼容）。 */
    data object ApiStyle : SettingsDialog
    /** 地区（时间地点提醒里的地点那一项）。 */
    data object Location : SettingsDialog
    /** 编辑预设；[preset] 为 null 表示新建。 */
    data class PresetEditor(val preset: Preset?) : SettingsDialog
    data class DeletePreset(val preset: Preset) : SettingsDialog
}


/**
 * 对话框目标的 Compose 投影：状态本体（当前打开哪一个、profile/preset id、
 * copyCurrent、能力字段名、分享临时文件路径）归 Rust `chat_ui::settings_dialogs`
 * 所有；这里只把 id 解析成当前 `stored`/`presets` 对象，并把带 `ShareStream`
 * 导入计划的分享预览资产挂在本地 `sharePreview` 槽。赋值时反向映射为
 * `SettingsDialogsController` 的语义事件，保持原有 `dialog = ...` 调用点不变。
 */

internal class SettingsDialogDelegate(
    private val controller: SettingsDialogsController,
    private val storedProvider: () -> StoredSettings,
    private val presetsProvider: () -> List<Preset>,
    private val previewProvider: () -> Pair<File, DeepSeekShare.Preview>?,
    private val previewSaver: (Pair<File, DeepSeekShare.Preview>?) -> Unit,
) {
    operator fun getValue(thisRef: Any?, property: KProperty<*>): SettingsDialog? {
        val target = controller.state.dialog ?: return null
        return when (target.kind) {
            "provider" -> SettingsDialog.Provider
            "baseUrl" -> SettingsDialog.BaseUrl
            "model" -> SettingsDialog.Model
            "modelManual" -> SettingsDialog.ModelManual
            "modelCapabilities" -> SettingsDialog.ModelCapabilities
            "modelCapability" -> target.field
                ?.let { name -> ModelCapabilityField.entries.firstOrNull { it.name == name } }
                ?.let(SettingsDialog::ModelCapability)
            "apiKey" -> SettingsDialog.ApiKey
            "apiProfileName" -> {
                val id = target.profileId
                if (id == null) SettingsDialog.ApiProfileName(null, target.copyCurrent)
                else storedProvider().apiProfiles.firstOrNull { it.id == id }
                    ?.let { SettingsDialog.ApiProfileName(it, target.copyCurrent) }
            }
            "deleteApiProfile" -> target.profileId
                ?.let { id -> storedProvider().apiProfiles.firstOrNull { it.id == id } }
                ?.let(SettingsDialog::DeleteApiProfile)
            "deleteAll" -> SettingsDialog.DeleteAll
            "deepSeekShareLink" -> SettingsDialog.DeepSeekShareLink
            "deepSeekSharePreview" -> previewProvider()
                ?.let { (file, preview) -> SettingsDialog.DeepSeekSharePreview(file, preview) }
            "importMode" -> SettingsDialog.ImportMode
            "apiStyle" -> SettingsDialog.ApiStyle
            "location" -> SettingsDialog.Location
            "presetEditor" -> {
                val id = target.presetId
                if (id == null) SettingsDialog.PresetEditor(null)
                else presetsProvider().firstOrNull { it.id == id }?.let(SettingsDialog::PresetEditor)
            }
            "deletePreset" -> target.presetId
                ?.let { id -> presetsProvider().firstOrNull { it.id == id } }
                ?.let(SettingsDialog::DeletePreset)
            else -> null
        }
    }

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: SettingsDialog?) {
        previewSaver((value as? SettingsDialog.DeepSeekSharePreview)?.let { it.file to it.preview })
        when (value) {
            null -> controller.dismiss()
            SettingsDialog.Provider -> controller.showProvider()
            SettingsDialog.BaseUrl -> controller.showBaseUrl()
            SettingsDialog.Model -> controller.showModel()
            SettingsDialog.ModelManual -> controller.showModelManual()
            SettingsDialog.ModelCapabilities -> controller.showModelCapabilities()
            is SettingsDialog.ModelCapability -> controller.showModelCapability(value.field.name)
            SettingsDialog.ApiKey -> controller.showApiKey()
            is SettingsDialog.ApiProfileName -> controller.showApiProfileName(value.profile?.id, value.copyCurrent)
            is SettingsDialog.DeleteApiProfile -> controller.showDeleteApiProfile(value.profile.id)
            SettingsDialog.DeleteAll -> controller.showDeleteAll()
            SettingsDialog.DeepSeekShareLink -> controller.showDeepSeekShareLink()
            is SettingsDialog.DeepSeekSharePreview -> controller.showDeepSeekSharePreview(value.file.absolutePath)
            SettingsDialog.ImportMode -> controller.showImportMode()
            SettingsDialog.ApiStyle -> controller.showApiStyle()
            SettingsDialog.Location -> controller.showLocation()
            is SettingsDialog.PresetEditor -> controller.showPresetEditor(value.preset?.id)
            is SettingsDialog.DeletePreset -> controller.showDeletePreset(value.preset.id)
        }
    }
}


/**
 * 协议通道的**可选档位**（持久化的是枚举名）。
 *
 * 与 `net.ApiStyle` 刻意分开：那个是"实际走哪条"，只有两档；
 * 这里的 `AUTO` 是用户意图（"你看着办"），落库后由 `ApiStyle.resolve` 按端点解析。
 * 把 `AUTO` 塞进 `ApiStyle` 会让"实际通道"变成可选值，到处都是 null 判断。
 */

internal enum class ApiStylePreference(val labelRes: Int) {
    AUTO(R.string.api_style_auto),
    OPENAI(R.string.api_style_openai),
    OPENAI_RESPONSES(R.string.api_style_openai_responses),
    ANTHROPIC(R.string.api_style_anthropic),
    ;

    companion object {
        fun fromId(id: String?): ApiStylePreference =
            entries.firstOrNull { it.name == id } ?: AUTO
    }
}


/** 字号档位。与官方一致：中间一档为「标准」。 */internal val fontSizeSteps = listOf(
    0.85f to R.string.font_step_small,
    0.925f to R.string.font_step_smaller,
    1.0f to R.string.font_step_standard,
    1.10f to R.string.font_step_larger,
    1.20f to R.string.font_step_large,
    1.30f to R.string.font_step_largest,

)


/**
 * 设置页。
 *
 * 一级页面按账户、个性化、对话和数据管理分组。
 * 外观包含主题、主题色和字体大小；对话行为包含思考折叠和搜索范围。
 * 子页面使用 [SettingsPage.parent] 处理返回路径。
 */

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    startAtImageApi: Boolean = false,
    startAtApiProfiles: Boolean = false,
    onMessagesRestored: (String) -> Unit = {},
) {
    val context = LocalContext.current
    SettingsScreen(
        onBack, modifier, (context.applicationContext as App).container.settingsStore,
        startAtImageApi, startAtApiProfiles, onMessagesRestored,
    )
}
