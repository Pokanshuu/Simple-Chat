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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Slider
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

private enum class ModelCapabilityField(val label: Int) {
    VISION(R.string.api_model_vision), THINKING(R.string.api_model_thinking),
    CONTEXT(R.string.api_model_context), WIRE(R.string.api_model_wire),
}

private sealed interface SettingsDialog {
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
private class SettingsDialogDelegate(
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
private enum class ApiStylePreference(val labelRes: Int) {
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

@Composable
internal fun SettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier,
    store: SettingsStore,
    startAtImageApi: Boolean = false,
    startAtApiProfiles: Boolean = false,
    onMessagesRestored: (String) -> Unit = {},
    repository: ChatRepository = (LocalContext.current.applicationContext as App).container.chatRepository,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == UiStylePreset.LIQUID
    val direction = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Ltr) 1 else -1
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    val scope = rememberCoroutineScope()

    /*
     * 回收站的 15 天自动清理：放在这里而不是 Application/WorkManager ——
     * 设置页是用户几乎必然会打开的地方，粒度又是"天"，启动时顺手跑一次足够。
     * 失败只吞掉，绝不打扰用户。
     */
    androidx.compose.runtime.LaunchedEffect(Unit) {
        runCatching { repository.purgeExpiredTrash() }
    }

    var stored by remember { mutableStateOf(StoredSettings()) }
    var settingsLoaded by remember { mutableStateOf(false) }
    /*
     * 设置页导航状态（当前页 / 正在编辑的 API 配置 id / 服务页访问计数）由
     * Rust 持有（chat_ui::settings_nav），Compose 只读快照、发事件。
     * rememberSaveable 的 Saver 把 Rust 快照存进 saved state：换语言重建
     * Activity 后仍回到原页、原 profile、原 visit 计数；startAt... 只在
     * 首次创建时作为初值（restore 后以快照为准）。
     */
    val nav = rememberSaveable(saver = SettingsNavController.saver) {
        SettingsNavController(initialPage = when {
            startAtImageApi -> SettingsPage.IMAGE_API
            startAtApiProfiles -> SettingsPage.API_PROFILES
            else -> SettingsPage.ROOT
        })
    }
    DisposableEffect(nav) { onDispose { nav.close() } }
    val page = nav.page
    val editingProfileId = nav.editingProfileId
    val editingProfile = stored.apiProfiles.firstOrNull { it.id == editingProfileId }
    val editingSettings = editingProfile?.let { profile ->
        stored.copy(providerId = profile.providerId, baseUrl = profile.baseUrl,
            modelId = profile.modelId, apiStyleId = profile.apiStyleId, modelIds = profile.modelIds,
            modelContextWindows = profile.modelContextWindows,
            modelMetadata = profile.modelMetadata,
            modelOverrides = profile.modelOverrides,
            webSearch = profile.webSearch)
    }
    // API 连接测试 / 服务页自动保存反馈（testing/testResult/profileError/savingService）
    // 归 Rust `chat_ui::settings_api_state`（第 28 个注册表）所有；网络/存储/协程仍在页面接线。
    val apiState = remember { SettingsApiStateController() }
    DisposableEffect(apiState) { onDispose { apiState.close() } }
    var serviceBack by remember { mutableStateOf<(() -> Unit)?>(null) }

    val serviceVisit = nav.serviceVisit
    fun openService(target: SettingsPage) {
        nav.openService(target)
    }
    fun updateProfile(action: suspend () -> Unit) {
        scope.launch {
            try { action(); apiState.clearProfileError() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { apiState.failProfile(error.userMessage()) }
        }
    }
    // 加载词条错误 / 朗读错误 / 深链游标 归 Rust `chat_ui::settings_feedback_state`
    // （第 36 个注册表）所有；TTS/语音列表/词条存取与导航栈仍在 Compose。
    val deepLinkKey = when {
        startAtImageApi -> "image_api"
        startAtApiProfiles -> "api_profiles"
        else -> "root"
    }
    val feedback = rememberSaveable(saver = SettingsFeedbackStateController.saver) {
        SettingsFeedbackStateController(initialDeepLinkKey = deepLinkKey)
    }
    DisposableEffect(feedback) { onDispose { feedback.close() } }
    fun updateLoadingWordsSettings(save: suspend () -> Unit) {
        scope.launch {
            try {
                save()
                feedback.clearLoadingWordsError()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                feedback.failLoadingWords(error.userMessage())
            }
        }
    }
    // 备份/导入/导出反馈（message / importReading / archiveSaving）归 Rust
    // `chat_ui::settings_backup_state`（第 31 个注册表）所有；临时文件、进度 Flow、SAF 与仓库 I/O 仍在页面接线。
    val backupState = remember { SettingsBackupStateController() }
    DisposableEffect(backupState) { onDispose { backupState.close() } }
    var pendingImport by remember { mutableStateOf<File?>(null) }
    var pendingShare by remember { mutableStateOf<File?>(null) }
    // 导入进度：null = 没在导入；0..1 = 解析进度（拷贝阶段是 indeterminate）
    val importProgress = remember { MutableStateFlow<Float?>(null) }
    val importPercent by importProgress.collectAsState()
    // 读文件 / 开包阶段：没有可用进度，界面给循环进度条 + 「读取中」
    val archiveProgress = remember { MutableStateFlow<Float?>(null) }
    fun runShareImport(action: suspend () -> Unit) {
        if (backupState.importReading || importProgress.value != null || archiveProgress.value != null) return
        backupState.beginImport()
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                backupState.setMessage(Res.get(R.string.error_import_failed, error.userMessage()))
            } finally {
                backupState.finishImport()
            }
        }
    }
    val archivePercent by archiveProgress.collectAsState()
    var pendingArchive by remember { mutableStateOf<File?>(null) }
    DisposableEffect(Unit) {
        onDispose { pendingArchive?.delete(); pendingImport?.delete(); pendingShare?.delete() }
    }
    var presets by remember { mutableStateOf<List<Preset>>(emptyList()) }
    // 设置对话框目标归 Rust `chat_ui::settings_dialogs`（第 24 个注册表）：
    // Compose 只保留解析成对象的投影（profiles/presets 按 id 解析）与带
    // ShareStream 计划的分享预览资产；`dialog` 的原有赋值/读取语义不变。
    var sharePreview by remember { mutableStateOf<Pair<File, DeepSeekShare.Preview>?>(null) }
    val settingsDialogs = remember { SettingsDialogsController() }
    DisposableEffect(settingsDialogs) { onDispose { settingsDialogs.close() } }
    val dialogBridge: SettingsDialogDelegate = remember(settingsDialogs) {
        SettingsDialogDelegate(
            controller = settingsDialogs,
            storedProvider = { stored },
            presetsProvider = { presets },
            previewProvider = { sharePreview },
            previewSaver = { sharePreview = it },
        )
    }
    var dialog: SettingsDialog? by dialogBridge

    /*
     * 朗读音色。
     *
     * - 清单要**临时起一个 TTS 引擎**才拿得到（见 loadSpeechVoices），所以只在
     *   进二级页时读一次，读到就缓存到页面关闭；
     * - [speaker] 只用于「试听」与选完顺手念一句，不参与对话页的朗读。
     */
    var speechVoices by remember { mutableStateOf<List<SpeechVoice>?>(null) }

    /*
     * DeepSeek 官方 TTS（/v1/tools/tts，音色 stella / tide）。
     *
     * 只在「服务商 = DeepSeek 官方 + Base URL 指向官方域 + Key 已填」时可用 ——
     * 那个端点是官方域专有的。可用时列在音色页最前面；不可用时整块不出现，
     * 只留一句说明（不支持的 API 不做入口，也不在点了之后才报错）。
     */
    val officialTtsConfig = remember(stored.providerId, stored.apiKey) {
        if (DeepSeekTts.isOfficialTtsVoiceAvailable(stored.providerId, stored.apiKey)) {
            DeepSeekTts.Config(stored.apiKey)
        } else {
            null
        }
    }
    val officialVoices = remember(officialTtsConfig) {
        if (officialTtsConfig == null) {
            emptyList()
        } else {
            DeepSeekTts.Voice.entries.map { voice ->
                SpeechVoice(
                    name = DeepSeekTts.storageNameOf(voice.id),
                    label = Res.get(voice.labelRes),
                    // 官方合成走网络（不是设备引擎），标"需联网"符合用户预期
                    needsNetwork = true,
                )
            }
        }
    }

    val speaker = rememberSpeechOutput(
        stored.ttsVoiceName,
        officialTtsConfig,
        stored.voiceApi,
        stored.apiKey,
        stored.baseUrl,
    )
    /** 朗读相关的报错（引擎缺失 / 合成失败）归 Rust feedback；显示在音色页说明位置。 */
    LaunchedEffect(speaker.error) {
        speaker.error?.let {
            feedback.showSpeechError(it)
            speaker.consumeError()
        }
    }
    /*
     * 只要有新的播放开始，就把上一次的报错收掉（保底）。
     *
     * 音色行的回调里已经清了，这条兜的是"别处发起的播放"：自动朗读、
     * 从聊天页切回来、或点了「停止」之后再试听。失败路径会重新写一次 error，
     * 所以这里清掉不会把真错误吞掉。
     */
    LaunchedEffect(speaker.speakingId) {
        if (speaker.speakingId != null) feedback.clearSpeechError()
    }
    LaunchedEffect(stored.readAloudEnabled) {
        if (!stored.readAloudEnabled) {
            speaker.stop()
            feedback.clearSpeechError()
        }
    }
    LaunchedEffect(page, stored.readAloudEnabled) {
        if (stored.readAloudEnabled && page == SettingsPage.VOICE && speechVoices == null) {
            feedback.clearSpeechError()
            /*
             * 加超时兜底：个别设备的 TTS 引擎初始化回调可能**永远不来**
             * （引擎被禁用 / 服务被冻结）。不设限的话这一页会永远停在「正在读取…」，
             * 而用户完全不知道该怎么办。超时按"没有可用引擎"处理，至少给一句提示。
             */
            speechVoices = withTimeoutOrNull(TtsVoiceLoadTimeoutMs) {
                loadSpeechVoices(context)
            } ?: emptyList()
        }
    }

    LaunchedEffect(store) { store.flow.collect { stored = it; settingsLoaded = true } }
    LaunchedEffect(Unit) { repository.observePresets().collect { presets = it } }

    fun previousPage() {
        if (apiState.savingService) return
        val current = nav.page
        if (current == SettingsPage.IMAGE_API && startAtImageApi || current == SettingsPage.API_PROFILES && startAtApiProfiles) {
            onBack()
            return
        }
        apiState.clearFeedback()
        nav.back()
    }
    fun requestBack() {
        if (apiState.savingService) return
        val current = nav.page
        if (current == SettingsPage.ROOT) onBack()
        else if (current in listOf(SettingsPage.SEARCH_API, SettingsPage.FILES_API, SettingsPage.IMAGE_API) && settingsLoaded) serviceBack?.invoke()
        else previousPage()
    }
    // RootScreen keeps this screen composed across visits. Follow a new deep
    // link (Chat composer → API/Image settings) and reset to root when the
    // shell entry returns to Root; ordinary in-page navigation leaves these
    // flags unchanged and keeps its local page.
    // `feedback.deepLinkKey` is rememberSaveable (Rust settings_feedback_state): after an Activity recreation
    // (language switch) the shell flags and the restored page already agree, so
    // the first composition must NOT reset the restored page. Only a real
    // change of the deep-link flags after composition navigates.
    LaunchedEffect(deepLinkKey) {
        if (deepLinkKey != feedback.deepLinkKey) {
            feedback.rememberDeepLink(deepLinkKey)
            nav.open(when (deepLinkKey) {
                "image_api" -> SettingsPage.IMAGE_API
                "api_profiles" -> SettingsPage.API_PROFILES
                else -> SettingsPage.ROOT
            })
        }
    }
    BackHandler(enabled = page != SettingsPage.ROOT) { requestBack() }
    LaunchedEffect(stored.activeApiProfileId, stored.baseUrl) { apiState.clearTestResult() }

    val profileSettings = editingSettings ?: stored
    val provider = runCatching { ProviderKind.valueOf(profileSettings.providerId) }
        .getOrDefault(ProviderKind.DEEPSEEK)
    fun editProfile(change: (ApiProfile) -> ApiProfile) {
        val id = nav.editingProfileId ?: return
        updateProfile { store.updateApiProfile(id, change) }
    }
    fun openProfile(profile: ApiProfile) {
        nav.openProfile(profile.id)
        apiState.clearFeedback()
    }
    var keyDialogValue by remember { mutableStateOf("") }
    fun pickProfileField(field: SettingsDialog) {
        if (field != SettingsDialog.ApiKey) {
            dialog = field
            return
        }
        val id = nav.editingProfileId ?: return
        updateProfile {
            val key = store.readApiKeyForProfile(id)
            if (nav.page == SettingsPage.API_PROFILE && nav.editingProfileId == id) {
                keyDialogValue = key
                dialog = field
            }
        }
    }

    val themeMode = runCatching { ThemeMode.valueOf(stored.themeModeId) }
        .getOrDefault(ThemeMode.SYSTEM)

    val accentColor = runCatching { AccentColor.valueOf(stored.accentColorId) }
        .getOrDefault(AccentColor.BLUE)
    val uiStyle = UiStylePreset.fromId(stored.uiStyleId)
    val inputStyle = InputStylePreset.fromId(stored.inputStyleId)

    // ── 文件读写：导出 / 导入 ─────────────────────────────

    fun savePreparedExport(uri: Uri?) {
        val staged = pendingArchive
        pendingArchive = null
        if (uri == null) {
            staged?.delete()
            archiveProgress.value = null
            backupState.clearMessage()
            return
        }
        scope.launch {
            backupState.startArchiveSave()
            archiveProgress.value = 0f
            var saved = false
            try {
                checkNotNull(staged) { Res.get(R.string.export_failed_short) }
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val expected = staged.length()
                    fun destinationOk(): Boolean {
                        val size = destinationSize(resolver, uri)
                        // -1 = provider 不支持查询，只能信流写入的字节数。
                        return size < 0L || size == expected
                    }
                    copyExportFile(
                        staged,
                        openDestination = {
                            resolver.openOutputStream(uri, "wt")
                                ?: error(Res.get(R.string.error_write_failed))
                        },
                        onProgress = { archiveProgress.value = it },
                    )
                    if (!destinationOk()) {
                        /*
                         * 0 字节目标：容器（鸿蒙 / 卓易通）里的 DocumentsProvider 把流内容丢了。
                         * 换原生 FD 再写一次；仍然对不上就明确报错，别再说"已导出"。
                         */
                        copyExportFileToDescriptor(resolver, uri, staged) { archiveProgress.value = it }
                        if (!destinationOk()) {
                            DocumentsContract.deleteDocument(resolver, uri)
                            error(Res.get(R.string.export_verify_failed))
                        }
                    }
                }
                saved = true
                backupState.setMessage(Res.get(R.string.export_done))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                backupState.setMessage(Res.get(R.string.export_failed, error.userMessage()))
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    staged?.delete()
                    if (!saved) runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                }
                backupState.finishArchiveSave()
                archiveProgress.value = null
            }
        }
    }

    fun prepareExport(extension: String, launch: (String) -> Unit, prefix: String = "simplechat-", datePattern: String = "yyyyMMdd-HHmm", generate: suspend (File) -> Unit) {
        if (archiveProgress.value != null || importProgress.value != null || backupState.importReading) return
        backupState.beginExportPrepare()
        archiveProgress.value = 0f
        scope.launch {
            var staged: File? = null
            try {
                val target = File.createTempFile("prepared-export-", ".$extension", context.cacheDir)
                staged = target
                withContext(Dispatchers.IO) {
                    generate(target)
                    check(target.length() > 0) { Res.get(R.string.export_failed_short) }
                }
                pendingArchive = target
                val stamp = SimpleDateFormat(datePattern, Locale.US).format(Date())
                launch("$prefix$stamp.$extension")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                pendingArchive = null
                archiveProgress.value = null
                backupState.setMessage(Res.get(R.string.export_failed, error.userMessage()))
            } finally {
                if (pendingArchive !== staged) withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? -> savePreparedExport(uri) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            /*
             * **流式**落到缓存文件，不再整包读进内存。
             *
             * 实测一份 228MB 的 DeepSeek 导出包：`readBytes()` 会直接 OOM，
             * 或者卡到用户以为"点了没反应"。这里改成按块拷贝 —— 内存占用是常量，
             * 之后 `ZipFile` 直接按中央目录读这个文件。
             */
            backupState.beginImport()
            var staged: File? = null
            var errorMessage: String? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    val target = File.createTempFile("import-", ".bak", context.cacheDir)
                    staged = target
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    } ?: error(Res.get(R.string.import_read_failed))
                    check(target.length() > 0L) { Res.get(R.string.import_read_failed) }
                    target
                }
                pendingImport = file
                dialog = SettingsDialog.ImportMode
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errorMessage = Res.get(R.string.error_import_failed, error.userMessage())
            } finally {
                if (pendingImport !== staged) withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
                backupState.finishImport(error = errorMessage)
            }
        }
    }

    fun startExport() = prepareExport("json", { exportLauncher.launch(it) }) { file ->
        repository.exportBackup(file, onProgress = { archiveProgress.value = it })
    }

    fun startReportExport() = prepareExport("json", { exportLauncher.launch(it) }) { file ->
        val report = repository.lastImportReportFile()
            ?: error(Res.get(R.string.import_report_missing))
        report.inputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        archiveProgress.value = 1f
    }

    val archiveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? -> savePreparedExport(uri) }

    fun startArchiveExport() = prepareExport("zip", { archiveLauncher.launch(it) }) { file ->
        stageArchive(file) { repository.exportArchive(it) { p -> archiveProgress.value = p } }
    }
    fun startDeepSeekExport() = prepareExport("zip", { archiveLauncher.launch(it) }, prefix = "deepseek_data-", datePattern = "yyyy-MM-dd") { file ->
        repository.exportDeepSeekArchive(file) { p -> archiveProgress.value = p }
        java.util.zip.ZipFile(file).use { zip ->
            check(zip.entries().asSequence().firstOrNull()?.name == "manifest.json")
            check(zip.getEntry("chat_session_index.json") != null && zip.getEntry("user.json") == null)
        }
    }
    // 自定义主题编辑页 / 图标重启确认两个覆盖层目标归 Rust `chat_ui::settings_overlays`
    // （第 27 个注册表）所有；rememberSaveable 保存 Rust 快照，Activity 重建后仍保留。
    val overlays = rememberSaveable(saver = SettingsOverlaysController.saver) {
        SettingsOverlaysController()
    }
    DisposableEffect(overlays) { onDispose { overlays.close() } }
    val showThemeEditor = overlays.themeEditorOpen
    val showIconRestart = overlays.iconRestartOpen
    if (showIconRestart) {
        AppConfirmDialog(
            title = stringResource(R.string.settings_icon_restart_title),
            message = stringResource(R.string.settings_icon_restart_message),
            confirmText = stringResource(R.string.action_close),
            onDismiss = { overlays.closeIconRestart() },
            onConfirm = { overlays.closeIconRestart() },
            showCancel = false,
        )
    }
    if (showThemeEditor) {
        CustomThemeEditor(stored, store, onDismiss = { overlays.closeThemeEditor() })
    }

    // ── 页面 ──────────────────────────────────────────────

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.settingsBackground)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val header: @Composable (SettingsPage) -> Unit = { titlePage ->
            SettingsTopBar(
                modifier = Modifier.widthIn(max = 640.dp),
                title = when (titlePage) {
                    SettingsPage.ROOT -> stringResource(R.string.settings_title)
                    SettingsPage.DATA -> stringResource(R.string.settings_data)
                    SettingsPage.API_PROFILES -> stringResource(R.string.settings_api)
                    SettingsPage.API_PROFILE -> editingProfile?.name
                        ?: stringResource(R.string.settings_api)
                    SettingsPage.SEARCH_API -> stringResource(R.string.service_search_title)
                    SettingsPage.FILES_API -> stringResource(R.string.service_files_title)
                    SettingsPage.IMAGE_API -> stringResource(R.string.image_api_title)
                    SettingsPage.PRESETS -> stringResource(R.string.settings_presets)
                    SettingsPage.MEMORY -> stringResource(R.string.settings_group_memory)
                    SettingsPage.APPEARANCE -> stringResource(R.string.settings_appearance)
                    SettingsPage.CHAT -> stringResource(R.string.settings_chat_behavior)
                    SettingsPage.AUTO_COMPACT -> stringResource(R.string.settings_auto_compact)
                    SettingsPage.COT_STYLE -> stringResource(R.string.settings_cot_style)
                    SettingsPage.THINKING -> stringResource(R.string.settings_thinking_title)
                    SettingsPage.SEARCH_SETTINGS -> stringResource(R.string.settings_search_options)
                    SettingsPage.LOADING_WORDS -> stringResource(R.string.settings_loading_words)
                    SettingsPage.VOICE -> stringResource(R.string.settings_read_aloud)
                    SettingsPage.VOICE_API -> stringResource(R.string.tts_third_party_api)
                    SettingsPage.TRASH -> stringResource(R.string.trash_title)
                    SettingsPage.SYNC -> stringResource(R.string.settings_group_sync)
                    SettingsPage.USAGE -> stringResource(
                        if (isOfficialDeepSeekEndpoint(stored.baseUrl)) R.string.settings_usage_title else R.string.settings_usage_only,
                    )
                    SettingsPage.ABOUT -> stringResource(R.string.settings_about)
                    SettingsPage.LICENSES -> stringResource(R.string.about_licenses)
                    SettingsPage.DIAGNOSTICS -> stringResource(R.string.about_diagnostics_group)
                },
                onBack = {
                    if (archiveProgress.value == null && importProgress.value == null && !backupState.importReading) {
                        requestBack()
                    }
                },
            )
        }
        if (!liquid) header(page)
        BackHandler(enabled = archivePercent != null || importPercent != null || backupState.importReading) { }

        /*
         * 二级页面从右侧滑入、返回原路退回（见 ui/common/Motion.kt）。
         *
         * 滚动容器放在 AnimatedContent **里面**，有两个原因：
         *   1. 转场要在整个内容栏内滑动，放在外层 16dp 内边距里会从内容边缘"挤"出来；
         *   2. 顺带修掉一个真问题 —— 六个页面原先共用同一个 scroll state，
         *      从「设置」滚到底再进「数据管理」，进去就是滚到底的。
         *      现在每页各有一份，且用 SaveableStateHolder 存档，来回切不丢位置。
         */
        val pageStates = rememberSaveableStateHolder()

        val navigation = updateTransition(page, label = "settingsNavigation")
        navigation.AnimatedContent(
            transitionSpec = {
                screenTransform(forward = targetState.depth > initialState.depth, liquid = liquid, direction = direction)
            },
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds(),
        ) { target ->
            pageStates.SaveableStateProvider(target) {
                val scrolling = rememberScrollState()
                val opticalHeader = liquid
                val trashPager = if (target == SettingsPage.TRASH) rememberPagerState { 2 } else null
                val trashScrolls = if (trashPager != null) listOf(rememberScrollState(), rememberScrollState()) else emptyList()
                val activeScroll = if (trashPager != null) trashScrolls[trashPager.currentPage] else scrolling
                val hasTopCoverage by remember(activeScroll) {
                    androidx.compose.runtime.derivedStateOf { activeScroll.value > 0 }
                }
                val live = liquid && rememberLiveBlurAvailable()
                val scene = rememberBackdropSource(live)
                val wallSource = rememberBackdropSource(live)
                val wallpaper = LocalWallpaper.current
                val bitmap = rememberWallpaperBitmap(wallpaper)
                val titleScene = rememberBackdropSource(live && opticalHeader)
                /*
                 * Liquid 的固定顶栏覆盖在滚动内容上方，内容必须从**第一帧**起就预留
                 * 同一高度。以前用 onSizeChanged 量出 titleHeight 再插 Spacer：首帧
                 * titleHeight=0 → 内容贴顶，下一帧才整体下跳，顶部玻璃边也要等一帧
                 * 才出现。现在直接算确定高度，不再做逐帧测量：
                 *   SettingsTopBar 自己带 statusBarsPadding() + LiquidGrid.headerHeight；
                 *   回收站再叠加固定高度的 compact 分段标签条（见 TrashTabsHeight）。
                 * 这里用和 SettingsTopBar 同一个 WindowInsets.statusBars 状态，只加一次
                 * 状态栏高度，不会双算；insets 到达时占位与顶栏也在同一帧更新。
                 */
                val titleInset = if (!opticalHeader) 0.dp else {
                    val density = LocalDensity.current
                    val statusBarTop = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
                    statusBarTop + LiquidGrid.headerHeight + if (trashPager != null) TrashTabsHeight else 0.dp
                }
                Box(Modifier.fillMaxSize().then(pageUnderlay(liquid,
                    target.depth < maxOf(navigation.currentState.depth, navigation.targetState.depth)))
                    .background(colors.settingsBackground)) {
                Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                CompositionLocalProvider(LocalBackdropSource provides wallSource) {
                // Record the wallpaper underlay with the page content for the top edge.
                // Child controls keep sampling wallSource; the edge and header stay outside.
                Box(Modifier.fillMaxSize().recordBackdrop(scene)) {
                Box(Modifier.matchParentSize().recordBackdrop(wallSource).drawBehind {
                    drawRect(colors.settingsBackground)
                    if (liquid) bitmap?.let { drawWallpaper(it, wallpaper, colors.settingsBackground) }
                })
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (!liquid) Modifier.background(colors.settingsBackground) else Modifier)
                        .then(if (target == SettingsPage.TRASH) Modifier else Modifier.verticalScroll(scrolling))
                        .padding(horizontal = Space.Screen),
                ) {
                    if (opticalHeader && trashPager == null) Spacer(Modifier.height(titleInset))
                    when (target) {
                        SettingsPage.ROOT -> RootPage(
                            stored = stored,
                            presetCount = presets.size,
                            themeMode = themeMode,
                            accentColor = accentColor,
                            language = AppLanguage.fromId(stored.languageId),
                            onOpen = { nav.open(it) },
                            onLanguageChange = { scope.launch { store.setLanguage(it.name) } },
                        )

                        SettingsPage.APPEARANCE -> AppearancePage(
                            stored = stored,
                            themeMode = themeMode,
                            accentColor = accentColor,
                            uiStyle = uiStyle,
                            inputStyle = inputStyle,
                            onThemeChange = { scope.launch { store.setThemeMode(it.name) } },
                            onAccentChange = { scope.launch { store.setAccentColor(it.name) } },
                            onUiStyleChange = { scope.launch { store.setUiStyle(it.name) } },
                            onInputStyleChange = { scope.launch { store.setInputStyle(it.name) } },
                            onIconChange = { enabled ->
                                scope.launch {
                                    try {
                                        store.setUseSimpleCatIcon(enabled)
                                        overlays.openIconRestart()
                                    } catch (_: java.io.IOException) {
                                        android.widget.Toast.makeText(context, R.string.diagnostics_save_failed, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onOpenCustomTheme = { overlays.openThemeEditor() },
                        )

                        SettingsPage.CHAT -> ChatBehaviorPage(
                            stored = stored,
                            onToggleTimeAwareness = { enabled ->
                                scope.launch { store.setTimeAwareness(enabled) }
                            },
                            onOpenCotStyle = { nav.open(SettingsPage.COT_STYLE) },
                            onOpenThinking = { nav.open(SettingsPage.THINKING) },
                            onOpenAutoCompact = { nav.open(SettingsPage.AUTO_COMPACT) },
                            onOpenSearch = { nav.open(SettingsPage.SEARCH_SETTINGS) },
                            onToggleHoldToTalk = {
                                scope.launch { store.setHoldToTalk(it) }
                            },
                            onOpenLoadingWords = { nav.open(SettingsPage.LOADING_WORDS) },
                        )

                        SettingsPage.AUTO_COMPACT -> AutoCompactPage(
                            thresholdPercent = stored.autoCompactThresholdPercent,
                            modelWindow = autoCompactModelWindow(stored),
                            onSetPercent = { percent ->
                                scope.launch { store.setAutoCompactThresholdPercent(percent) }
                            },
                        )

                        SettingsPage.COT_STYLE -> CotStylePage(
                            stored = stored,
                            onToggleBanEnglishThinking = { enabled ->
                                scope.launch { store.setBanEnglishThinking(enabled) }
                            },
                        )

                        SettingsPage.THINKING -> ThinkingDisplayControls(
                            thinking = stored.thinkingDisplay,
                            onSetThinkingDisplay = { display ->
                                scope.launch { store.setThinkingDisplay(display) }
                            },
                        )

                        SettingsPage.SEARCH_SETTINGS -> SearchSettingsPage(
                            stored,
                            onToggleSearchInactiveBranches = { scope.launch { store.setSearchInactiveBranches(it) } },
                            onToggleSearchReasoning = { scope.launch { store.setSearchReasoning(it) } },
                        )

                        SettingsPage.MEMORY -> MemoryPage(
                            stored = stored,
                            onToggleCrossChatMemory = {
                                scope.launch { store.setCrossChatMemory(it) }
                            },
                            onCrossChatMemoryLimitChange = {
                                scope.launch { store.setCrossChatMemoryLimit(it) }
                            },
                        )

                        SettingsPage.LOADING_WORDS -> if (settingsLoaded) LoadingWordsPage(
                            words = stored.loadingWords,
                            useThemeColor = stored.loadingWordsUseThemeColor,
                            onUseThemeColorChange = { enabled ->
                                updateLoadingWordsSettings { store.setLoadingWordsUseThemeColor(enabled) }
                            },
                            error = feedback.loadingWordsError,
                            onChange = { update ->
                                updateLoadingWordsSettings { store.editLoadingWords(update) }
                            },
                        )

                        SettingsPage.DATA -> DataPage(
                            message = backupState.message,
                            progress = importPercent,
                            reading = backupState.importReading,
                            exportProgress = archivePercent,
                            exportSaving = backupState.archiveSaving,
                            onExport = { startExport() },
                            onExportArchive = { startArchiveExport() },
                            onExportDeepSeek = { startDeepSeekExport() },
                            onImport = {
                                // 全放行：Chatbox 的备份是 .zip，有的设备报的 MIME 还很不标准。
                                // 真正的判定放在解析那一步，认不出来会给出明确原因。
                                importLauncher.launch(arrayOf("*/*"))
                            },
                            onImportDeepSeekShare = { dialog = SettingsDialog.DeepSeekShareLink },
                            onDeleteAll = { dialog = SettingsDialog.DeleteAll },
                            onOpenTrash = { nav.open(SettingsPage.TRASH) },
                            onOpenSync = { nav.open(SettingsPage.SYNC) },
                        )

                        SettingsPage.SYNC -> SyncSettingsPage(
                            stored = stored,
                            coordinator = container.syncCoordinator,
                            onSetBaseUrl = { scope.launch { store.setSyncBaseUrl(it) } },
                            onSetUsername = { scope.launch { store.setSyncUsername(it) } },
                            onSetPassword = { scope.launch { store.setSyncPassword(it) } },
                            onSetRootDir = { scope.launch { store.setSyncRootDir(it) } },
                            onClear = {
                                scope.launch {
                                    runCatching { container.syncCoordinator.clearConfig() }
                                }
                            },
                        )

                        SettingsPage.API_PROFILE -> if (editingProfile != null && editingSettings != null) ApiPage(
                            stored = editingSettings,
                            profile = editingProfile,
                            onRename = { dialog = SettingsDialog.ApiProfileName(profile = editingProfile) },
                            provider = provider,
                            testing = apiState.testing,
                            testResult = apiState.testResult,
                            onPick = ::pickProfileField,
                            profileError = apiState.profileError,
                            onWebSearch = { enabled -> editProfile { it.copy(webSearch = enabled) } },
                            onTest = {
                                if (apiState.testing) return@ApiPage
                                apiState.beginTest()
                                val source = editingProfile
                                scope.launch {
                                    var resultMessage: String? = null
                                    var errorMessage: String? = null
                                    try {
                                    val result = container.chatApi.fetchModelCatalog(
                                        baseUrl = source.baseUrl.ifBlank { provider.defaultBaseUrl },
                                        apiKey = if (provider.modelListNeedsAuth) store.readApiKeyForProfile(source.id) else "",
                                        apiStyle = ApiStyle.resolve(provider, source.apiStyleId, source.baseUrl.ifBlank { provider.defaultBaseUrl }),
                                    )
                                    // 拉到的列表**必须落库**：它就是「模型」选择器的数据源，
                                    // 早先只报了个条数、列表丢掉，于是自定义端点明明"连接成功"，
                                    // 点开「模型」却是一个只有标题的白框。
                                    result.onSuccess { catalog ->
                                        store.updateApiProfile(source.id) {
                                            if (it.baseUrl == source.baseUrl && it.providerId == source.providerId &&
                                                it.apiKeyEncrypted == source.apiKeyEncrypted && it.apiStyleId == source.apiStyleId) it.copy(modelIds = catalog.ids, modelContextWindows = catalog.contextWindows, modelMetadata = catalog.metadata) else it
                                        }
                                    }
                                    if (nav.page == SettingsPage.API_PROFILE && nav.editingProfileId == source.id &&
                                        stored.apiProfiles.any { it.id == source.id && it.baseUrl == source.baseUrl &&
                                            it.providerId == source.providerId && it.apiKeyEncrypted == source.apiKeyEncrypted && it.apiStyleId == source.apiStyleId }) resultMessage = result.fold(
                                        onSuccess = { Res.get(R.string.api_test_ok, it.ids.size) },
                                        onFailure = { Res.get(R.string.api_test_failed, it.userMessage()) },
                                    )
                                    } catch (error: CancellationException) { throw error }
                                    catch (error: Exception) { errorMessage = error.userMessage() }
                                    finally { apiState.finishTest(result = resultMessage, error = errorMessage) }
                                }
                            },
                        )

                        SettingsPage.API_PROFILES -> if (settingsLoaded) {
                            ApiProfilesPage(
                                stored = stored, error = apiState.profileError,
                                onSelect = { profile -> updateProfile { store.selectApiProfile(profile.id) } },
                                onNew = { dialog = SettingsDialog.ApiProfileName() },
                                onCopy = { dialog = SettingsDialog.ApiProfileName(copyCurrent = true) },
                                onEdit = ::openProfile,
                                onDelete = { dialog = SettingsDialog.DeleteApiProfile(it) },
                            )
                            ToolApisPage(
                                stored = stored,
                                onOpenSearch = { openService(SettingsPage.SEARCH_API) },
                                onOpenFiles = { openService(SettingsPage.FILES_API) },
                                onOpenImage = { openService(SettingsPage.IMAGE_API) },
                            )
                        }

                        SettingsPage.SEARCH_API, SettingsPage.FILES_API -> if (settingsLoaded) ServiceApiPage(
                            files = target == SettingsPage.FILES_API,
                            visit = serviceVisit,
                            stored = stored,
                            store = store,
                            saving = apiState.savingService,
                            onSavingChange = { apiState.setSaving(it) },
                            onBackAction = { serviceBack = it },
                            onSaved = { if (nav.page == target) previousPage() },
                        )

                        SettingsPage.IMAGE_API -> if (settingsLoaded) ImageGenApiPage(
                            visit = serviceVisit,
                            stored = stored,
                            store = store,
                            saving = apiState.savingService,
                            onSavingChange = { apiState.setSaving(it) },
                            onBackAction = { serviceBack = it },
                            onSaved = { if (nav.page == target) previousPage() },
                        )

                        SettingsPage.PRESETS -> PresetsPage(
                            presets = presets,
                            onEdit = { dialog = SettingsDialog.PresetEditor(it) },
                            onDelete = { dialog = SettingsDialog.DeletePreset(it) },
                        )

                        SettingsPage.ABOUT -> AboutPage(
                            onOpenLicenses = { nav.open(SettingsPage.LICENSES) },
                            onOpenDiagnostics = { nav.open(SettingsPage.DIAGNOSTICS) },
                        )

                        SettingsPage.LICENSES -> LicensesPage()

                        SettingsPage.DIAGNOSTICS -> DiagnosticsPage(
                            exportMessage = backupState.message,
                            exportBusy = archiveProgress.value != null,
                            onExportReport = { startReportExport() },
                        )

                        SettingsPage.USAGE -> UsagePage(
                            stored = stored,
                            loadTotals = { repository.usageTotals() },
                            loadDaily = { repository.dailyUsage(it) },
                        )

                        SettingsPage.VOICE -> VoicePage(
                            enabled = stored.readAloudEnabled,
                            onToggle = { enabled ->
                                if (!enabled) speaker.stop()
                                scope.launch { store.setReadAloudEnabled(enabled) }
                            },
                            onOpenVoice = { nav.open(SettingsPage.VOICE_API) },
                            selectedName = stored.ttsVoiceName,
                            voices = speechVoices,
                            officialVoices = officialVoices,
                            officialAvailable = officialTtsConfig != null,
                            previewing = speaker.previewing,
                            previewingVoice = speaker.previewingVoice,
                            error = feedback.speechError,
                            thirdPartyVoices = stored.voiceApi.allVoices.takeIf {
                                stored.voiceApi.isConfigured(stored.baseUrl, stored.apiKey)
                            }.orEmpty().map { id ->
                                // 界面上给「名字 · 说明」，落库和发给服务端的始终是 id
                                SpeechVoice(
                                    name = id,
                                    label = stored.voiceApi.labelOf(id),
                                    needsNetwork = true,
                                )
                            },
                            onSelect = { voice ->
                                /*
                                 * 落库的 label 只留「名字」那一段：设置主页那一行空间有限，
                                 * `Cherry · 女声 · 温柔` 会被截断成半个词。
                                 * 别名（用户自己起的）本来就没有 ` · `，原样保留。
                                 */
                                scope.launch {
                                    store.setTtsVoice(
                                        voice?.name.orEmpty(),
                                        voice?.label.orEmpty().substringBefore(" · "),
                                    )
                                }
                                /*
                                 * 点任何音色都先把上一次的报错收掉。
                                 *
                                 * 之前 `speechError` 只在"关掉朗读"和"第一次进这一页"
                                 * 时清除，于是点一个没授权的音色报错之后，换一个能用的
                                 * 音色照样挂着那行红字 —— 界面说失败了，耳机里却在出声。
                                 * 新的合成失败时会重新写一次，所以这里清掉不会吞掉真错误。
                                 */
                                feedback.clearSpeechError()
                                // 选完顺手念一句：省得用户"选了但不知道变了没有"
                                speaker.preview(Res.get(R.string.tts_voice_preview_text), voice?.name.orEmpty())
                            },
                            onPreview = { voice ->
                                feedback.clearSpeechError()
                                speaker.preview(Res.get(R.string.tts_voice_preview_text), voice?.name.orEmpty())
                            },
                            onStopPreview = {
                                feedback.clearSpeechError()
                                speaker.stop()
                            },
                        )

                        SettingsPage.VOICE_API -> VoiceApiPage(
                            stored = stored,
                            store = store,
                        )

                        SettingsPage.TRASH -> RecycleBinPages(
                            pager = checkNotNull(trashPager),
                            scrolls = trashScrolls,
                            topInset = if (liquid) titleInset else 0.dp,
                            showTabs = !liquid,
                            repository = repository,
                            onMessagesRestored = onMessagesRestored,
                            loadTrash = { repository.observeTrash() },
                            onRestore = { ids -> scope.launch { repository.restoreConversations(ids) } },
                            onPurge = { ids -> scope.launch { repository.deleteConversations(ids) } },
                        )
                    }

                    if (trashPager == null) Spacer(Modifier.height(if (liquid) 24.dp else 32.dp))
                }
                }
                }
                if (opticalHeader) Box(Modifier.fillMaxWidth().height(titleInset + 16.dp)
                    .progressiveGlassEdge(
                        scene?.scene, ViewportEdge.TOP, colors.settingsBackground,
                        if (hasTopCoverage) titleScene?.scene else null,
                    ) {
                        (activeScroll.value / 28f).coerceIn(0f, 1f)
                    })
                if (opticalHeader) Box(Modifier.fillMaxWidth()) {
                    CompositionLocalProvider(
                        LocalBackdropSource provides (if (hasTopCoverage) titleScene else scene),
                    ) {
                        Column {
                            header(target)
                            if (trashPager != null) RecycleBinTabs(trashPager, Modifier.padding(horizontal = Space.Screen))
                        }
                    }
                }
                }
                }
                }
            }
        }
    }

    // ── 弹窗 ──────────────────────────────────────────────

    // 先收进局部变量：dialog 是委托属性，直接 when(dialog) 无法智能转换
    val activeDialog = dialog
    when (activeDialog) {
        SettingsDialog.Provider -> ChoiceDialog(
            title = stringResource(R.string.label_provider),
            options = ProviderKind.entries.map { it to it.displayName },
            selected = provider,
            onDismiss = { dialog = null },
            onSelect = { picked ->
                dialog = null
                editProfile { if (it.providerId == picked.name) it else it.copy(providerId = picked.name, baseUrl = picked.defaultBaseUrl, modelId = picked.defaultModel, modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap(), modelOverrides = emptyMap()) }
            },
        )

        is SettingsDialog.ApiProfileName -> TextInputDialog(
            title = stringResource(if (activeDialog.profile != null) R.string.api_profile_rename
                else if (activeDialog.copyCurrent) R.string.api_profile_copy else R.string.api_profile_new),
            initial = activeDialog.profile?.name ?: if (activeDialog.copyCurrent)
                stored.apiProfiles.firstOrNull { it.id == stored.activeApiProfileId }?.name.orEmpty() +
                    stringResource(R.string.conversation_fork_suffix) else "",
            placeholder = stringResource(R.string.api_profile_name_hint),
            onDismiss = { dialog = null },
            onConfirm = { value ->
                if (value.isNotBlank()) {
                    dialog = null
                    updateProfile {
                        if (activeDialog.profile != null) store.renameApiProfile(activeDialog.profile.id, value)
                        else {
                            store.createApiProfile(value, activeDialog.copyCurrent)
                            stored = store.flow.first()
                            if (nav.page == SettingsPage.API_PROFILES) stored.apiProfiles.firstOrNull { it.id == stored.activeApiProfileId }?.let(::openProfile)
                        }
                    }
                }
            },
        )

        is SettingsDialog.DeleteApiProfile -> AppConfirmDialog(
            title = stringResource(R.string.api_profile_delete),
            message = stringResource(R.string.api_profile_delete_body, activeDialog.profile.name),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = { dialog = null; updateProfile { store.deleteApiProfile(activeDialog.profile.id) } },
        )

        SettingsDialog.BaseUrl -> TextInputDialog(
            title = "Base URL",
            initial = profileSettings.baseUrl.ifBlank { provider.defaultBaseUrl },
            placeholder = "https://api.deepseek.com",
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                editProfile { if (it.baseUrl == value.trim()) it else it.copy(baseUrl = value.trim(), modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap(), modelOverrides = emptyMap()) }
            },
        )

        SettingsDialog.Model -> {
            /*
             * 选项 = **这个端点拉到的模型**（落库的那份）在前，内置能力表补在后。
             *
             * 早先只读 `knownModels(provider)`：自定义服务商的内置目录是空的，
             * 于是「测试连接」显示"可用模型 45 个"、点开「模型」却什么都没有 ——
             * 拉取结果根本没进界面。
             */
            val models = ModelCatalog.pickerModels(provider, profileSettings.modelIds, profileSettings.modelContextWindows,
                profileSettings.modelMetadata, profileSettings.modelOverrides)
            ChoiceDialog(
                title = stringResource(R.string.label_model),
                options = models.map { it to it.displayName },
                selected = models.firstOrNull { it.id == profileSettings.modelId },
                emptyHint = stringResource(R.string.api_model_empty_hint),
                extraAction = stringResource(R.string.api_model_manual) to {
                    dialog = SettingsDialog.ModelManual
                },
                onDismiss = { dialog = null },
                onSelect = { picked ->
                    dialog = null
                    editProfile { it.copy(modelId = picked.id) }
                },
            )
        }

        SettingsDialog.ModelManual -> TextInputDialog(
            title = stringResource(R.string.api_model_manual),
            initial = profileSettings.modelId,
            // 例子用**当前服务商的默认模型**：用户照抄一个多半就是能用的
            placeholder = provider.defaultModel.ifBlank { ProviderKind.DEEPSEEK.defaultModel },
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                val id = value.trim()
                // 空值等于"没选"，不要拿它覆盖已选模型
                if (id.isNotEmpty()) editProfile { it.copy(modelId = id) }
            },
        )

        SettingsDialog.ModelCapabilities -> {
            val automatic = ModelCatalog.find(provider, profileSettings.modelId,
                profileSettings.modelContextWindows, profileSettings.modelMetadata)
            val manual = profileSettings.modelOverrides[profileSettings.modelId] ?: ModelCapabilityOverride()
            val auto = stringResource(R.string.api_model_automatic)
            val fields = listOf(
                ModelCapabilityField.VISION to "${stringResource(R.string.api_model_vision)} · ${capabilityLabel(manual.vision, automatic.supportsVision)}",
                ModelCapabilityField.THINKING to "${stringResource(R.string.api_model_thinking)} · ${capabilityLabel(manual.thinking, automatic.supportsThinking)}",
                ModelCapabilityField.CONTEXT to "${stringResource(R.string.api_model_context)} · " +
                    (manual.contextWindow?.toString() ?: stringResource(R.string.api_model_auto_window, automatic.contextWindow)),
            ) + if (profileSettings.resolvedApiStyle == ApiStyle.OPENAI) {
                listOf(ModelCapabilityField.WIRE to "${stringResource(R.string.api_model_wire)} · ${manual.reasoningWire?.let(::reasoningWireLabel) ?: auto}")
            } else emptyList()
            ChoiceDialog(
                title = stringResource(R.string.api_model_capabilities),
                options = fields,
                selected = null,
                onDismiss = { dialog = null },
                onSelect = { dialog = SettingsDialog.ModelCapability(it) },
            )
        }

        is SettingsDialog.ModelCapability -> {
            val id = profileSettings.modelId
            val title = stringResource(activeDialog.field.label)
            val manual = profileSettings.modelOverrides[id] ?: ModelCapabilityOverride()
            val automatic = ModelCatalog.find(provider, id, profileSettings.modelContextWindows, profileSettings.modelMetadata)
            val auto = stringResource(R.string.api_model_automatic)
            fun save(change: (ModelCapabilityOverride) -> ModelCapabilityOverride) {
                editProfile { profile ->
                    val next = change(profile.modelOverrides[id] ?: ModelCapabilityOverride())
                    val updated = if (next == ModelCapabilityOverride()) profile.modelOverrides - id
                        else profile.modelOverrides + (id to next)
                    profile.copy(modelOverrides = updated)
                }
                dialog = SettingsDialog.ModelCapabilities
            }
            val back = { dialog = SettingsDialog.ModelCapabilities }
            when (activeDialog.field) {
                ModelCapabilityField.CONTEXT -> {
                    val invalid = stringResource(R.string.api_model_invalid_window)
                    TextInputDialog(
                        title = title,
                        initial = manual.contextWindow?.toString().orEmpty(),
                        placeholder = stringResource(R.string.api_model_auto_window, automatic.contextWindow),
                        onDismiss = back,
                        validate = { raw -> if (raw.isBlank() || (raw.trim().toIntOrNull() ?: 0) > 0) null else invalid },
                        onConfirm = { raw -> save { it.copy(contextWindow = raw.trim().toIntOrNull()) } },
                    )
                }
                ModelCapabilityField.WIRE -> ChoiceDialog(
                    title = title,
                    options = listOf(null to auto) + ReasoningWire.entries.map { it to reasoningWireLabel(it) },
                    selected = manual.reasoningWire,
                    onDismiss = back,
                    onSelect = { value -> save { it.copy(reasoningWire = value) } },
                )
                ModelCapabilityField.VISION, ModelCapabilityField.THINKING -> {
                    val vision = activeDialog.field == ModelCapabilityField.VISION
                    ChoiceDialog(
                        title = title,
                        options = listOf(null to auto, true to stringResource(R.string.api_model_enabled),
                            false to stringResource(R.string.api_model_disabled)),
                        selected = if (vision) manual.vision else manual.thinking,
                        onDismiss = back,
                        onSelect = { value -> save { if (vision) it.copy(vision = value) else it.copy(thinking = value) } },
                    )
                }
            }
        }

        SettingsDialog.ApiKey -> TextInputDialog(
            title = "API Key",
            initial = keyDialogValue,
            placeholder = "sk-…",
            secret = true,
            /*
             * 粘进来的东西经常带换行、空格，甚至整段中文占位符。HTTP 头只接受可见 ASCII，
             * 不拦的话错误会以 `Unexpected char 0x4f55 at 8 in Authorization value`
             * 的形式出现在对话里 —— 用户完全看不懂（见 `ApiKey`）。
             */
            validate = { raw ->
                val clean = ApiKey.normalize(raw)
                val illegal = ApiKey.firstIllegalChar(clean)
                if (illegal == null) {
                    null
                } else {
                    Res.get(
                        R.string.api_key_illegal_chars,
                        "0x%04x".format(illegal.code),
                    )
                }
            },
            onDismiss = { dialog = null; keyDialogValue = "" },
            onConfirm = { value ->
                dialog = null
                keyDialogValue = ""
                editProfile { it.copy(apiKeyEncrypted = if (ApiKey.normalize(value).isEmpty()) "" else store.encryptServiceKey(value), modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap()) }
            },
        )

        SettingsDialog.ApiStyle -> ChoiceDialog(
            title = stringResource(R.string.settings_api_style),
            options = ApiStylePreference.entries.map { it to stringResource(it.labelRes) },
            selected = ApiStylePreference.fromId(profileSettings.apiStyleId),
            onDismiss = { dialog = null },
            onSelect = { picked ->
                dialog = null
                editProfile { if (it.apiStyleId == picked.name) it else it.copy(apiStyleId = picked.name, modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap()) }
            },
        )

        SettingsDialog.Location -> TextInputDialog(
            title = stringResource(R.string.settings_location),
            initial = stored.locationRegion,
            // 占位符要给出**可照抄的例子**，而不是复述"这是干什么用的"
            placeholder = stringResource(R.string.settings_location_placeholder),
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                scope.launch { store.setLocationRegion(value) }
            },
        )

        SettingsDialog.DeleteAll -> AppConfirmDialog(
            title = stringResource(R.string.settings_delete_all_title),
            message = stringResource(R.string.settings_delete_all_body),
            confirmText = stringResource(R.string.settings_delete_all_confirm),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                scope.launch {
                    val outcome = runCatching { repository.deleteAllConversations() }
                    backupState.setMessage(outcome.fold(
                        onSuccess = { Res.get(R.string.settings_delete_all_done) },
                        onFailure = { Res.get(R.string.error_delete_failed, it.userMessage()) },
                    ))
                }
            },
        )

        SettingsDialog.DeepSeekShareLink -> TextInputDialog(
            title = stringResource(R.string.deepseek_share_import),
            initial = "",
            placeholder = "https://chat.deepseek.com/share/…",
            onDismiss = { dialog = null },
            validate = { link ->
                if (DeepSeekShare.idFromLink(link) == null) Res.get(R.string.deepseek_share_invalid_link) else null
            },
            onConfirm = { link ->
                DeepSeekShare.idFromLink(link)?.let { id ->
                    dialog = null
                    runShareImport {
                        val staged = withContext(Dispatchers.IO) {
                            File.createTempFile("deepseek-share-", ".json", context.cacheDir)
                        }
                        pendingShare = staged
                        try {
                            DeepSeekShare.download(id, staged) { fraction ->
                                importProgress.value = fraction.coerceIn(0f, 1f)
                            }
                            val preview = withContext(Dispatchers.IO) {
                                repository.previewDeepSeekShare(staged, id, Res.get(R.string.deepseek_share_default_title))
                            }
                            dialog = SettingsDialog.DeepSeekSharePreview(staged, preview)
                        } catch (error: Throwable) {
                            pendingShare = null
                            staged.delete()
                            throw error
                        } finally {
                            importProgress.value = null
                        }
                    }
                }
            },
        )

        is SettingsDialog.DeepSeekSharePreview -> {
            AppConfirmDialog(
                title = stringResource(R.string.deepseek_share_preview),
                message = stringResource(
                    R.string.deepseek_share_preview_body,
                    activeDialog.preview.title,
                    activeDialog.preview.messages,
                    activeDialog.preview.attachments,
                    activeDialog.preview.excerpt,
                ),
                confirmText = stringResource(R.string.deepseek_share_confirm),
                onDismiss = {
                    dialog = null
                    if (pendingShare === activeDialog.file) pendingShare = null
                    activeDialog.file.delete()
                },
                onConfirm = {
                    dialog = null
                    if (pendingShare === activeDialog.file) pendingShare = null
                    runShareImport {
                        importProgress.value = 0f
                        try {
                            backupState.setMessage(withContext(Dispatchers.IO) {
                                repository.importDeepSeekShare(
                                    activeDialog.preview.stream,
                                ) { fraction -> importProgress.value = fraction.coerceIn(0f, 1f) }
                            })
                        } finally {
                            importProgress.value = null
                            withContext(NonCancellable + Dispatchers.IO) { activeDialog.file.delete() }
                        }
                    }
                },
            )
        }

        SettingsDialog.ImportMode -> ChoiceDialog(
            title = stringResource(R.string.import_mode_title),
            options = listOf(
                ImportMode.MERGE to stringResource(R.string.import_mode_merge),
                ImportMode.REPLACE_SAME to stringResource(R.string.import_mode_replace_same),
                ImportMode.RENAME to stringResource(R.string.import_mode_rename),
            ),
            selected = null,
            onDismiss = {
                dialog = null
                pendingImport?.delete()
                pendingImport = null
            },
            onSelect = { mode ->
                dialog = null
                val file = pendingImport
                pendingImport = null
                if (file == null) return@ChoiceDialog
                scope.launch {
                    backupState.setMessage(Res.get(R.string.import_working))
                    importProgress.value = 0f
                    // 认得三种备份：本应用的 JSON / ZIP、Chatbox 的 ZIP / JSON、DeepSeek 导出
                    try {
                        withContext(Dispatchers.IO) {
                            val (_, summary) = repository.importExternal(file, context.cacheDir, mode) { p ->
                                // 回调来自 IO 线程：StateFlow 是线程安全的，界面侧 collectAsState 收。
                                // 0 就先不给 —— 停在 0% 看着像卡死，等真有进展再显示百分比
                                importProgress.value = p.coerceIn(0f, 1f)
                            }
                            backupState.setMessage(summary)
                        }
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { backupState.setMessage(Res.get(R.string.error_import_failed, error.userMessage())) }
                    finally {
                        importProgress.value = null
                        withContext(NonCancellable + Dispatchers.IO) { file.delete() }
                    }
                }
            },
        )

        is SettingsDialog.PresetEditor -> PresetEditorDialog(
            initial = activeDialog.preset,
            onDismiss = { dialog = null },
            onConfirm = { name, content ->
                val target = activeDialog.preset
                dialog = null
                scope.launch {
                    repository.upsertPreset(
                        preset = Preset(
                            id = target?.id ?: UUID.randomUUID().toString(),
                            name = name,
                            content = content,
                        ),
                        // 新建排在末尾；编辑保持原有位置
                        order = target?.let { presets.indexOfFirst { p -> p.id == it.id } }
                            ?.takeIf { it >= 0 }
                            ?: presets.size,
                    )
                }
            },
        )

        is SettingsDialog.DeletePreset -> AppConfirmDialog(
            title = stringResource(R.string.preset_delete_title, activeDialog.preset.name),
            message = stringResource(R.string.preset_delete_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = {
                val id = activeDialog.preset.id
                dialog = null
                scope.launch {
                    repository.deletePreset(id)
                    // 记一张墓碑：内置预设下次启动对账时不再插回来（docs/47）。
                    store.markPresetRemoved(id)
                }
            },
        )

        null -> Unit
    }
}

// ══════════════════════════════════════════════════════════
//  一级页面
// ══════════════════════════════════════════════════════════

@Composable
private fun RootPage(
    stored: StoredSettings,
    presetCount: Int,
    themeMode: ThemeMode,
    accentColor: AccentColor,
    language: AppLanguage,
    onOpen: (SettingsPage) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
) {
    var languageMenuOpen by remember { mutableStateOf(false) }

    /*
     * 账户余额：只有官方端点有 `/user/balance`。这里进页面自动查一次，点行再刷。
     * 查询失败不弹窗、不打扰 —— 余额是辅助信息，失败时行内文字说明即可。
     */
    var balanceState by remember { mutableStateOf<BalanceRowState>(BalanceRowState.Loading) }
    LaunchedEffect(stored.baseUrl, stored.apiKey) {
        if (!isOfficialDeepSeekEndpoint(stored.baseUrl)) {
            balanceState = BalanceRowState.Unsupported
            return@LaunchedEffect
        }
        if (stored.apiKey.isBlank()) {
            balanceState = BalanceRowState.NoKey
            return@LaunchedEffect
        }
        balanceState = BalanceRowState.Loading
        balanceState = when (val result = DeepSeekBalance.fetch(stored.baseUrl, stored.apiKey)) {
            is DeepSeekBalance.Result.Ok ->
                result.snapshot.primary
                    ?.let { BalanceRowState.Balance(it.currency, it.totalBalance) }
                    ?: BalanceRowState.Failed
            is DeepSeekBalance.Result.Failed -> BalanceRowState.Failed
        }
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_account))

    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Database,
            label = stringResource(R.string.settings_data),
            value = stringResource(R.string.settings_data_summary),
            onClick = { onOpen(SettingsPage.DATA) },
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Server,
            label = stringResource(R.string.settings_api),
            value = stored.apiProfiles.firstOrNull { it.id == stored.activeApiProfileId }?.name,
            onClick = { onOpen(SettingsPage.API_PROFILES) },
        )
        RowDivider()
        if (isOfficialDeepSeekEndpoint(stored.baseUrl)) {
            BalanceRow(state = balanceState, onClick = { onOpen(SettingsPage.USAGE) })
        } else {
            SettingsNavRow(
                icon = AppIcons.FileText,
                label = stringResource(R.string.settings_usage_only),
                value = null,
                onClick = { onOpen(SettingsPage.USAGE) },
            )
        }
    }

    /*
     * 个性化只放「界面看起来怎样」：外观（主题模式 / 主题色 / 字号收进二级页）与语言。
     * 原来八行挤在一张卡里 —— 主题、语言、主题色、预设、字号、两个对话开关、朗读音色 ——
     * 「改界面」和「改对话」交错排列，找一项要从头扫到尾。
     */
    SettingsSectionLabel(stringResource(R.string.settings_group_personal))

    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Contrast,
            label = stringResource(R.string.settings_appearance),
            value = "${themeModeLabel(themeMode)} · ${accentColor.label}",
            onClick = { onOpen(SettingsPage.APPEARANCE) },
        )

        RowDivider()

        // 语言：三个互斥选项，弹菜单。换语言 = 改缓存 + 整页重建（见 MainActivity）
        Box {
            SettingsNavRow(
                icon = AppIcons.Globe,
                label = stringResource(R.string.settings_language),
                value = when (language) {
                    AppLanguage.SYSTEM -> stringResource(R.string.value_follow_system)
                    AppLanguage.ZH -> stringResource(R.string.lang_chinese)
                    AppLanguage.EN -> stringResource(R.string.lang_english)
                },
                onClick = { languageMenuOpen = true },
            )
            AppMenu(
                expanded = languageMenuOpen,
                onDismissRequest = { languageMenuOpen = false },
            ) {
                listOf(
                    AppLanguage.SYSTEM to stringResource(R.string.value_follow_system),
                    AppLanguage.ZH to stringResource(R.string.lang_chinese),
                    AppLanguage.EN to stringResource(R.string.lang_english),
                ).forEach { (option, label) ->
                    AppMenuItem(
                        label = label,
                        selected = option == language,
                        singleChoice = true,
                        onClick = {
                            languageMenuOpen = false
                            onLanguageChange(option)
                        },
                    )
                }
            }
        }

        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Prompt,
            label = stringResource(R.string.settings_presets),
            value = if (presetCount == 0) stringResource(R.string.preset_count_empty) else stringResource(R.string.preset_count, presetCount),
            onClick = { onOpen(SettingsPage.PRESETS) },
        )

        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Brain,
            label = stringResource(R.string.settings_group_memory),
            value = stringResource(
                if (stored.crossChatMemory) R.string.settings_memory_status_basic
                else R.string.settings_memory_status_closed,
            ),
            onClick = { onOpen(SettingsPage.MEMORY) },
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Volume,
            label = stringResource(R.string.settings_read_aloud),
            value = if (stored.readAloudEnabled) {
                stored.ttsVoiceLabel.ifBlank { stringResource(R.string.tts_voice_default) }
            } else stringResource(R.string.settings_read_aloud_off),
            onClick = { onOpen(SettingsPage.VOICE) },
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Sliders,
            label = stringResource(R.string.settings_chat_behavior),
            value = null,
            onClick = { onOpen(SettingsPage.CHAT) },
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_about))

    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Info,
            label = stringResource(R.string.settings_about_title),
            value = null,
            onClick = { onOpen(SettingsPage.ABOUT) },
        )
    }
}

@Composable
private fun themeModeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> stringResource(R.string.value_follow_system)
    ThemeMode.LIGHT -> stringResource(R.string.value_light)
    ThemeMode.DARK -> stringResource(R.string.value_dark)
}

// ══════════════════════════════════════════════════════════
//  二级：外观
// ══════════════════════════════════════════════════════════

/**
 * 外观：主题模式、主题色、字体大小。
 *
 * 显示模式保持平铺，界面风格与输入框风格是主题卡片中的两个独立下拉项。
 */
@Composable
private fun AppearancePage(
    stored: StoredSettings,
    themeMode: ThemeMode,
    accentColor: AccentColor,
    uiStyle: UiStylePreset,
    inputStyle: InputStylePreset,
    onThemeChange: (ThemeMode) -> Unit,
    onAccentChange: (AccentColor) -> Unit,
    onUiStyleChange: (UiStylePreset) -> Unit,
    onInputStyleChange: (InputStylePreset) -> Unit,
    onIconChange: (Boolean) -> Unit,
    onOpenCustomTheme: () -> Unit,
) {
    SettingsSectionLabel(stringResource(R.string.settings_theme_mode))
    SettingsCard {
        listOf(
            ThemeMode.SYSTEM to AppIcons.Monitor,
            ThemeMode.LIGHT to AppIcons.Sun,
            ThemeMode.DARK to AppIcons.Moon,
        ).forEachIndexed { index, (mode, icon) ->
            if (index > 0) RowDivider()
            SettingsChoiceRow(icon, themeModeLabel(mode), mode == themeMode) { onThemeChange(mode) }
        }
    }

    SettingsSectionLabel(stringResource(R.string.settings_accent))

    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccentColor.entries.forEach { color ->
                AccentSwatch(
                    color = color,
                    selected = color == accentColor,
                    onClick = { onAccentChange(color) },
                )
            }
        }
        RowDivider(inset = Space.Screen)
        SettingsDropdownRow(
            icon = AppIcons.Palette,
            title = stringResource(R.string.settings_ui_style),
            options = UiStylePreset.entries,
            selected = uiStyle,
            optionLabel = { uiStyleLabel(it) },
            onSelect = onUiStyleChange,
        )
        RowDivider(inset = Space.Screen)
        SettingsDropdownRow(
            icon = AppIcons.Edit,
            title = stringResource(R.string.settings_input_style),
            options = InputStylePreset.entries,
            selected = inputStyle,
            optionLabel = { inputStyleLabel(it) },
            onSelect = onInputStyleChange,
        )
        RowDivider(inset = Space.Screen)
        SettingsDropdownRow(
            icon = if (stored.useSimpleCatIcon) AppIcons.SimpleCat else AppIcons.ClassicMessageSquare,
            title = stringResource(R.string.settings_icon_style),
            options = listOf(false, true),
            selected = stored.useSimpleCatIcon,
            optionLabel = { stringResource(if (it) R.string.settings_icon_simple_cat else R.string.settings_icon_classic) },
            optionIcon = { if (it) AppIcons.SimpleCat else AppIcons.ClassicMessageSquare },
            onSelect = onIconChange,
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = AppIcons.Image,
            label = stringResource(R.string.settings_custom_theme),
            value = null,
            onClick = onOpenCustomTheme,
        )
    }
}

@Composable
private fun <T> SettingsDropdownRow(
    icon: ImageVector?,
    title: String,
    options: List<T>,
    selected: T,
    optionLabel: @Composable (T) -> String,
    optionIcon: (T) -> ImageVector? = { null },
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsValueRow(
            icon = icon,
            label = title,
            value = optionLabel(selected),
            trailingIcon = if (expanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
            onClick = { expanded = true },
        )
        AppMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                // 单选组：RadioButton + selected，TalkBack 会读“已选中 / 未选中”。
                AppMenuItem(
                    label = optionLabel(option),
                    icon = optionIcon(option),
                    selected = option == selected,
                    singleChoice = true,
                ) {
                    expanded = false
                    if (option != selected) onSelect(option)
                }
            }
        }
    }
}

@Composable
private fun uiStyleLabel(style: UiStylePreset): String = when (style) {
    UiStylePreset.SIMPLE -> stringResource(R.string.ui_style_simple)
    UiStylePreset.LIQUID -> stringResource(R.string.ui_style_liquid)
}

@Composable
private fun inputStyleLabel(style: InputStylePreset): String = when (style) {
    InputStylePreset.SIMPLE -> stringResource(R.string.input_style_simple)
    InputStylePreset.CHATGPT -> stringResource(R.string.input_style_chatgpt)
}

// ══════════════════════════════════════════════════════════
//  二级：对话行为
// ══════════════════════════════════════════════════════════

@Composable
private fun ChatBehaviorPage(
    stored: StoredSettings,
    onToggleTimeAwareness: (Boolean) -> Unit,
    onOpenCotStyle: () -> Unit,
    onOpenThinking: () -> Unit,
    onOpenAutoCompact: () -> Unit,
    onOpenSearch: () -> Unit,
    onToggleHoldToTalk: (Boolean) -> Unit,
    onOpenLoadingWords: () -> Unit,
) {
    SettingsSectionLabel(stringResource(R.string.settings_group_display))

    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Sparkles,
            label = stringResource(R.string.settings_thinking_title),
            value = when {
                /*
                 * 关闭 = 生成中只显示尾巴、生成结束折叠；打开后才有「进一步设置」。
                 * 入口值只说"默认折叠还是展开"，不把"尾巴"这种中间态写进来。
                 */
                stored.thinkingDisplay.effectiveAfter() == ThinkingAfter.EXPAND ->
                    stringResource(R.string.settings_thinking_state_expand)
                else -> stringResource(R.string.settings_thinking_state_collapsed)
            },
            onClick = onOpenThinking,
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Collapse,
            label = stringResource(R.string.settings_auto_compact),
            value = autoCompactThresholdSummary(stored),
            onClick = onOpenAutoCompact,
        )
        RowDivider()
        SettingsSwitchRow(
            icon = AppIcons.Mic,
            label = stringResource(R.string.settings_hold_to_talk),
            checked = stored.holdToTalk,
            onCheckedChange = onToggleHoldToTalk,
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Edit,
            label = stringResource(R.string.settings_loading_words),
            value = if (stored.loadingWords.isEmpty()) stringResource(R.string.loading_words_default)
                else stringResource(R.string.loading_words_count, stored.loadingWords.size),
            onClick = onOpenLoadingWords,
        )
    }
    SettingsSectionLabel(stringResource(R.string.settings_group_conversation_style))
    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Sparkles,
            label = stringResource(R.string.settings_cot_style_experimental),
            value = null,
            onClick = onOpenCotStyle,
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_time))
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Clock,
            label = stringResource(R.string.settings_time_awareness),
            checked = stored.timeAwareness,
            onCheckedChange = onToggleTimeAwareness,
        )
    }
    // 说明文字跟设置页其它说明同一个位置：卡片外、左对齐缩进 4dp 的次级灰小字
    Text(
        text = stringResource(R.string.settings_time_awareness_hint),
        style = MaterialTheme.typography.bodySmall,
        color = LocalChatColors.current.placeholder,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
    )

    SettingsSectionLabel(stringResource(R.string.settings_group_search))
    SettingsCard {
        SettingsNavRow(AppIcons.Search, stringResource(R.string.settings_search_options), null, onOpenSearch)
    }
}

private fun autoCompactModelWindow(stored: StoredSettings): Int {
    val provider = runCatching { ProviderKind.valueOf(stored.providerId) }
        .getOrDefault(ProviderKind.DEEPSEEK)
    return ModelCatalog.find(
        kind = provider,
        modelId = stored.modelId,
        contextWindows = stored.modelContextWindows,
        metadata = stored.modelMetadata,
        overrides = stored.modelOverrides,
    ).contextWindow
}

@Composable
private fun autoCompactThresholdSummary(stored: StoredSettings): String {
    val modelWindow = autoCompactModelWindow(stored)
    val percent = autoCompactThresholdPercent(
        modelWindow,
        stored.autoCompactThresholdPercent,
    )
    val tokens = autoCompactThresholdTokensForSetting(modelWindow, stored.autoCompactThresholdPercent)
    return stringResource(
        R.string.settings_auto_compact_value,
        formatAutoCompactPercent(percent),
        TokenEstimate.format(tokens),
    )
}

private fun formatAutoCompactPercent(percent: Float): String =
    if (kotlin.math.abs(percent - percent.roundToInt()) < 0.05f) percent.roundToInt().toString()
    else String.format(Locale.US, "%.1f", percent)

/**
 * 自动压缩阈值。
 *
 * 滑块控制“已用上下文达到窗口多少百分比时自动压缩”。25% / 50% 是经济与平衡
 * 两个阻尼点，右端默认档按保留 32k 反推。拖动时只改本地预览，松手才写 DataStore。
 */
@Composable
private fun AutoCompactPage(
    thresholdPercent: Int,
    modelWindow: Int,
    onSetPercent: (Int) -> Unit,
) {
    val defaultPercent = autoCompactDefaultThresholdPercent(modelWindow)
    val minimumPercent = MinAutoCompactThresholdPercent.toFloat().coerceAtMost(defaultPercent)
    val actualPercent = autoCompactThresholdPercent(modelWindow, thresholdPercent)
    var draft by remember(thresholdPercent, modelWindow) { mutableStateOf(actualPercent) }
    val shownPercent = draft.coerceIn(minimumPercent, defaultPercent)
    val thresholdTokens = autoCompactThresholdTokensForPercent(modelWindow, shownPercent)
    val hasBalancedStop = defaultPercent > BalancedAutoCompactThresholdPercent.toFloat()
    val stops = buildList {
        add(minimumPercent)
        if (hasBalancedStop) add(BalancedAutoCompactThresholdPercent.toFloat())
        add(defaultPercent)
    }.distinct()
    val stopLabels = stops.map { stop ->
        when (stop) {
            minimumPercent -> stringResource(R.string.settings_auto_compact_economy)
            defaultPercent -> stringResource(R.string.settings_auto_compact_default)
            else -> stringResource(R.string.settings_auto_compact_balanced)
        }
    }
    val stopPositions = stops.map { stop ->
        if (defaultPercent == minimumPercent) 0f
        else (stop - minimumPercent) / (defaultPercent - minimumPercent)
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.Gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.settings_auto_compact),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(
                R.string.settings_auto_compact_value,
                formatAutoCompactPercent(shownPercent),
                TokenEstimate.format(thresholdTokens),
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.Screen, vertical = Space.Gap)) {
            AppSlider(
                value = draft,
                onValueChange = { draft = it },
                valueRange = minimumPercent..defaultPercent,
                detents = stops,
                tickLabels = stopLabels,
                tickPositions = stopPositions,
                selectedTick = stops.indexOfFirst { kotlin.math.abs(it - shownPercent) < 0.05f },
                onValueChangeFinished = {
                    onSetPercent(
                        if (kotlin.math.abs(shownPercent - defaultPercent) < 0.05f) {
                            DefaultAutoCompactThresholdSentinel
                        } else {
                            shownPercent.roundToInt()
                        },
                    )
                },
            )
        }
    }
}

@Composable
private fun CotStylePage(
    stored: StoredSettings,
    onToggleBanEnglishThinking: (Boolean) -> Unit,
) {
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Sparkles,
            label = stringResource(R.string.settings_ban_english_thinking),
            checked = stored.banEnglishThinking,
            onCheckedChange = onToggleBanEnglishThinking,
        )
    }
}

/**
 * 二级：思考过程（docs/42 §52.4.1，本轮改为独立二级页，见 docs/46 §46.7）。
 *
 * 结构是"总开关 → 打开后才出现的两阶段策略"：
 * 关着的时候这一页只有一行，和旧版观感一致；打开后「生成中」与「生成结束」
 * 各自一张卡片，结构本身说明白了这是两段。
 */
@Composable
internal fun ThinkingDisplayControls(
    thinking: ThinkingDisplaySettings,
    onSetThinkingDisplay: (ThinkingDisplaySettings) -> Unit,
) {
    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.settings_thinking_expand),
            checked = thinking.expand,
            onCheckedChange = { onSetThinkingDisplay(thinking.copy(expand = it)) },
        )
    }

    if (thinking.expand) {
        SettingsSectionLabel(stringResource(R.string.settings_thinking_during))
        SettingsCard {
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_during_full),
                selected = thinking.during == ThinkingDuring.FULL,
                onClick = { onSetThinkingDisplay(thinking.copy(during = ThinkingDuring.FULL)) },
            )
            RowDivider()
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_during_partial),
                selected = thinking.during == ThinkingDuring.PARTIAL,
                onClick = { onSetThinkingDisplay(thinking.copy(during = ThinkingDuring.PARTIAL)) },
            )
        }

        SettingsSectionLabel(stringResource(R.string.settings_thinking_after))
        SettingsCard {
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_after_expand),
                selected = thinking.after == ThinkingAfter.EXPAND,
                onClick = { onSetThinkingDisplay(thinking.copy(after = ThinkingAfter.EXPAND)) },
            )
            RowDivider()
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_after_collapse),
                selected = thinking.after == ThinkingAfter.COLLAPSE,
                onClick = { onSetThinkingDisplay(thinking.copy(after = ThinkingAfter.COLLAPSE)) },
            )
        }
    }
}

@Composable
private fun SearchSettingsPage(
    stored: StoredSettings,
    onToggleSearchInactiveBranches: (Boolean) -> Unit,
    onToggleSearchReasoning: (Boolean) -> Unit,
) {
    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.settings_search_inactive_branches),
            checked = stored.searchInactiveBranches,
            onCheckedChange = onToggleSearchInactiveBranches,
        )
        RowDivider(inset = Space.Screen)
        SettingsSwitchRow(
            label = stringResource(R.string.settings_search_reasoning),
            checked = stored.searchReasoning,
            onCheckedChange = onToggleSearchReasoning,
        )
    }

}

@Composable
private fun MemoryPage(
    stored: StoredSettings,
    onToggleCrossChatMemory: (Boolean) -> Unit,
    onCrossChatMemoryLimitChange: (Int) -> Unit,
) {
    var memoryLimitMenuOpen by remember { mutableStateOf(false) }
    Text(
        text = stringResource(R.string.settings_memory_hint),
        style = MaterialTheme.typography.bodySmall,
        color = LocalChatColors.current.placeholder,
        modifier = Modifier.settingsSectionGrid(),
    )
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Brain,
            label = stringResource(R.string.settings_cross_chat_memory),
            checked = stored.crossChatMemory,
            onCheckedChange = { enabled ->
                if (!enabled) memoryLimitMenuOpen = false
                onToggleCrossChatMemory(enabled)
            },
        )
        if (stored.crossChatMemory) {
            RowDivider()
            Box {
                SettingsNavRow(
                    icon = AppIcons.ListChecks,
                    label = stringResource(R.string.settings_cross_chat_memory_limit),
                    value = stringResource(
                        R.string.settings_cross_chat_memory_limit_value,
                        stored.crossChatMemoryLimit,
                    ),
                    onClick = { memoryLimitMenuOpen = true },
                )
                AppMenu(
                    expanded = memoryLimitMenuOpen,
                    onDismissRequest = { memoryLimitMenuOpen = false },
                ) {
                    (1..10).forEach { count ->
                        AppMenuItem(
                            label = stringResource(R.string.settings_cross_chat_memory_limit_value, count),
                            selected = count == stored.crossChatMemoryLimit,
                            singleChoice = true,
                            onClick = {
                                memoryLimitMenuOpen = false
                                onCrossChatMemoryLimitChange(count)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingWordsPage(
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
@Composable
private fun VoicePage(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpenVoice: () -> Unit,
    selectedName: String,
    voices: List<SpeechVoice>?,
    /** DeepSeek 官方音色；空 = 当前服务商不支持官方朗读（整块不显示）。 */
    officialVoices: List<SpeechVoice>,
    officialAvailable: Boolean,
    previewing: Boolean,
    error: String?,
    onSelect: (SpeechVoice?) -> Unit,
    onPreview: (SpeechVoice?) -> Unit,
    /** 正在试听的音色 id；界面据此把该行的「试听」换成「停止」。 */
    previewingVoice: String? = null,
    /** 停止当前试听。 */
    onStopPreview: () -> Unit = {},
    /** 第三方服务提供的音色（服务端清单 + 手填，已带上显示名）。 */
    thirdPartyVoices: List<SpeechVoice> = emptyList(),
) {
    SettingsCard {
        SettingsSwitchRow(stringResource(R.string.tts_enabled), enabled, onToggle)
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.tts_third_party_api),
            value = stringResource(if (thirdPartyVoices.isNotEmpty()) R.string.service_enabled else R.string.service_disabled),
            onClick = onOpenVoice,
        )
    }
    if (!enabled) return

    SettingsSectionLabel(stringResource(R.string.tts_voice))

    SettingsCard {
        VoiceRow(
            label = stringResource(R.string.tts_voice_default),
            selected = selectedName.isBlank(),
            onClick = { onSelect(null) },
        )
        voices?.forEach { voice ->
            RowDivider()
            VoiceRow(
                label = voice.label,
                selected = voice.name == selectedName,
                previewing = voice.name == previewingVoice,
                onClick = { onSelect(voice) },
                onPreview = {
                    if (voice.name == previewingVoice) onStopPreview() else onPreview(voice)
                },
            )
        }
    }

    /*
     * 官方音色单独一组、排在系统音色**后面**：系统音色是"一定可用"的兜底，
     * 官方的音质更好但依赖服务商与网络。不支持时不显示这一组 —— 连入口都没有，
     * 用户就不会点了才发现不行。
     */
    if (officialVoices.isNotEmpty()) {
        Spacer(Modifier.size(24.dp))
        SettingsSectionLabel(stringResource(R.string.tts_voice_official_section))
        SettingsCard {
            officialVoices.forEachIndexed { index, voice ->
                if (index > 0) RowDivider()
                VoiceRow(
                    label = voice.label,
                    selected = voice.name == selectedName,
                    previewing = voice.name == previewingVoice,
                    onClick = { onSelect(voice) },
                    onPreview = {
                        if (voice.name == previewingVoice) onStopPreview() else onPreview(voice)
                    },
                )
            }
        }
    }

    if (thirdPartyVoices.isNotEmpty()) {
        SettingsSectionLabel(stringResource(R.string.tts_third_party_section))
        SettingsCard {
            thirdPartyVoices.forEachIndexed { index, voice ->
                if (index > 0) RowDivider()
                VoiceRow(
                    label = voice.label,
                    selected = voice.name == selectedName,
                    onClick = { onSelect(voice) },
                    previewing = voice.name == previewingVoice,
                    onPreview = {
                        if (voice.name == previewingVoice) onStopPreview() else onPreview(voice)
                    },
                )
            }
        }
    }

    val colors = LocalChatColors.current
    val hint = when {
        // 报错优先：引擎缺失 / 合成失败时，"正在试听"之类的说明就是误导
        error != null -> error
        voices == null -> stringResource(R.string.tts_voice_loading)
        voices.isEmpty() && officialVoices.isEmpty() && thirdPartyVoices.isEmpty() -> stringResource(R.string.tts_voice_empty)
        previewing -> stringResource(R.string.tts_voice_preview_running)
        else -> stringResource(R.string.tts_voice_hint)
    }
    Text(
        text = hint,
        style = MaterialTheme.typography.bodySmall,
        color = colors.placeholder,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
    )
    // 官方音色没出现时说明原因与条件，而不是让用户以为"这个 App 只有系统音色"
    if (!officialAvailable) {
        Text(
            text = stringResource(R.string.tts_voice_official_hint),
            style = MaterialTheme.typography.bodySmall,
            color = colors.placeholder,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
    }
}

/** 一行音色：名字 +（可选）试听 + 选中标记。 */
@Composable
private fun VoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onPreview: (() -> Unit)? = null,
    /** 这一行正在试听：右侧按钮换成「停止」。 */
    previewing: Boolean = false,
) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (onPreview != null) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onPreview),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (previewing) AppIcons.Stop else AppIcons.Play,
                    contentDescription = stringResource(
                        if (previewing) R.string.tts_voice_stop else R.string.tts_voice_preview,
                    ),
                    tint = colors.placeholder,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = AppIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  二级：数据管理
// ══════════════════════════════════════════════════════════

@Composable
private fun DataPage(
    message: String?,
    /** 确定进度：null = 还没开始或已经结束；0..1 = 已解析的会话占比。 */
    progress: Float? = null,
    /** 无进度阶段（读文件、开包）—— 给循环进度条，别让界面看着像卡死。 */
    reading: Boolean = false,
    exportProgress: Float? = null,
    exportSaving: Boolean = false,
    onExport: () -> Unit,
    onExportArchive: () -> Unit,
    onExportDeepSeek: () -> Unit,
    onImport: () -> Unit,
    onImportDeepSeekShare: () -> Unit,
    onDeleteAll: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenSync: () -> Unit,
) {
    var backupMenu by remember { mutableStateOf(false) }
    SettingsSectionLabel(stringResource(R.string.settings_group_backup))

    SettingsCard {
        /*
         * 两种格式合并成一个入口：点一下弹菜单再选 JSON / ZIP。
         * 它们本来就是同一份 SimpleChat 备份的两种打包方式（ZIP 多带 Markdown 文稿），
         * 平铺成两行只会让用户以为这是两种不同的备份。
         */
        Box {
            SettingsActionRow(
                label = stringResource(R.string.settings_export_backup),
                hint = stringResource(R.string.settings_export_backup_summary),
                onClick = { backupMenu = true },
                enabled = !reading && progress == null && exportProgress == null,
            )
            AppMenu(
                expanded = backupMenu,
                onDismissRequest = { backupMenu = false },
                alignEnd = true,
                width = 300.dp,
            ) {
                AppMenuItem(
                    label = stringResource(R.string.settings_export_backup_json),
                    icon = AppIcons.FileText,
                ) {
                    backupMenu = false
                    onExport()
                }
                AppMenuItem(
                    label = stringResource(R.string.settings_export_backup_zip),
                    icon = AppIcons.Download,
                ) {
                    backupMenu = false
                    onExportArchive()
                }
            }
        }
        RowDivider()
        SettingsActionRow(
            label = stringResource(R.string.settings_export_deepseek),
            hint = stringResource(R.string.settings_export_deepseek_hint),
            onClick = onExportDeepSeek,
            enabled = !reading && progress == null && exportProgress == null,
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_import_all))
    SettingsCard {
        SettingsActionRow(
            label = stringResource(R.string.settings_import_all),
            hint = stringResource(R.string.settings_import_all_summary),
            onClick = onImport,
            icon = AppIcons.Import,
            enabled = !reading && progress == null && exportProgress == null,
        )
        RowDivider()
        SettingsActionRow(
            label = stringResource(R.string.deepseek_share_import),
            hint = stringResource(R.string.deepseek_share_hint),
            onClick = onImportDeepSeekShare,
            icon = AppIcons.Link,
            enabled = !reading && progress == null && exportProgress == null,
        )
    }

    /*
     * 云同步（docs/40）：MVP 还没达到可发布标准（无后台自动、无收藏/设置同步、
     * 未做真实双机联调），beta 系列先把入口藏起来，下一个大版本继续打磨。
     * 开关见 `FeatureFlags.CloudSyncEnabled`；代码与设置页保留，不拆。
     */
    if (CloudSyncEnabled) {
        SettingsSectionLabel(stringResource(R.string.settings_group_sync))
        SettingsCard {
            SettingsNavRow(
                icon = AppIcons.Globe,
                label = stringResource(R.string.settings_group_sync),
                value = null,
                onClick = onOpenSync,
            )
        }
    }

    /*
     * 进度条。大包（几百 MB）要走上分钟，没有进度的话界面上就是"点了没反应"——
     * 这正是先前那份 228MB 导出包给人的印象。
     *
     * 解析阶段按"已处理多少条会话"给确定进度；拷贝与收尾阶段只有 indeterminate。
     */
    if (exportProgress != null) {
        Spacer(Modifier.size(12.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), progress = { exportProgress })
            Spacer(Modifier.size(6.dp))
            Text(
                text = stringResource(
                    if (exportSaving) R.string.export_saving_progress else R.string.export_preparing_progress,
                    (exportProgress * 100).toInt(),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = LocalChatColors.current.placeholder,
            )
        }
    }
    if (reading || progress != null) {
        Spacer(Modifier.size(12.dp))
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            /*
             * 两个阶段用两种进度条：
             * - **读取中**（落盘、开 ZIP、读索引）：无从得知比例 → 循环进度条；
             * - **导入中**（逐条会话）：按已处理会话数给百分比。
             *
             * 先前读文件阶段也塞了个 0% 的确定进度条，几十秒不动 —— 看着就是"卡死"。
             */
            if (reading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(6.dp))
                Text(
                    text = stringResource(R.string.import_reading),
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalChatColors.current.placeholder,
                )
            } else if (progress != null) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    progress = { progress },
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = stringResource(R.string.import_progress, (progress * 100).toInt()),
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalChatColors.current.placeholder,
                )
            }
        }
    }

    /*
     * 回收站**单独一个分组**，不放进「重置」里。
     *
     * 重置组整组都是危险操作（清除历史、清空数据），回收站却是个**安全**入口
     * （去恢复误删的会话）。混在一起，用户想找回收站时会在"红字区"里翻，
     * 也容易在确认框弹出前误点旁边的「清除所有历史」。
     */
    SettingsSectionLabel(stringResource(R.string.trash_group_section))

    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Trash,
            label = stringResource(R.string.trash_title),
            value = null,
            onClick = onOpenTrash,
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_reset))

    SettingsCard {
        SettingsActionRow(
            label = stringResource(R.string.settings_delete_all),
            hint = stringResource(R.string.settings_destructive_hint),
            destructive = true,
            onClick = onDeleteAll,
            enabled = !reading && progress == null && exportProgress == null,
        )
    }

    message?.let {
        Spacer(Modifier.size(12.dp))
        Text(
            text = it,
            style = MaterialTheme.typography.labelMedium,
            color = LocalChatColors.current.placeholder,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

// ══════════════════════════════════════════════════════════
//  二级：API 配置
// ══════════════════════════════════════════════════════════

@Composable
private fun ApiPage(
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

    profileError?.let { Text(it, color = colors.danger, style = MaterialTheme.typography.labelMedium) }
    SettingsCard {
        SettingsNavRow(null, stringResource(R.string.api_profile_rename), profile.name, onRename)
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_service))

    SettingsCard {
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.label_provider),
            value = provider.displayName,
            onClick = { onPick(SettingsDialog.Provider) },
        )
        RowDivider(inset = 16.dp)
        SettingsNavRow(
            icon = null,
            label = "Base URL",
            value = stored.baseUrl.ifBlank { provider.defaultBaseUrl },
            onClick = { onPick(SettingsDialog.BaseUrl) },
        )
        RowDivider(inset = 16.dp)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.label_model),
            // 自定义服务商初始没有模型，空串不该显示成一行空白
            value = stored.modelId.ifBlank { stringResource(R.string.api_model_unset) },
            onClick = { onPick(SettingsDialog.Model) },
        )
        if (stored.modelId.isNotBlank()) {
            RowDivider(inset = 16.dp)
            SettingsNavRow(null, stringResource(R.string.api_model_capabilities), null) {
                onPick(SettingsDialog.ModelCapabilities)
            }
        }
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_auth))

    SettingsCard {
        SettingsNavRow(
            icon = null,
            label = "API Key",
            value = stringResource(if (profile.apiKeyEncrypted.isNotBlank()) R.string.api_profile_key_saved else R.string.api_key_unset),
            onClick = { onPick(SettingsDialog.ApiKey) },
        )
        RowDivider(inset = 16.dp)
        SettingsActionRow(
            label = if (testing) stringResource(R.string.api_testing) else stringResource(R.string.api_test),
            hint = null,
            onClick = onTest,
        )
    }

    testResult?.let {
        Spacer(Modifier.size(12.dp))
        Text(
            text = it,
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    /*
     * 通道与联网。
     *
     * 这一组是「扩展能力」的开关：协议通道决定走哪条端到端路径，
     * 智能搜索决定本轮要不要向服务端声明搜索工具，地区只进时间地点提醒。
     * 三者都不是必填项 —— 不碰它们，原来的行为一点不变。
     */
    SettingsSectionLabel(stringResource(R.string.settings_api_style))

    SettingsCard {
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.settings_api_style),
            value = stringResource(ApiStylePreference.fromId(stored.apiStyleId).labelRes),
            onClick = { onPick(SettingsDialog.ApiStyle) },
        )
        /*
         * 联网搜索只在扩展通道上有意义（`deepseek_web_search` 是那套协议里的工具），
         * OpenAI 兼容通道没有对应入口 —— 那就**不显示**这一行，而不是显示一个
         * 打开了也没用的开关。
         */
        if (stored.supportsWebSearch) {
            RowDivider(inset = 16.dp)
            SettingsSwitchRow(
                icon = null,
                label = stringResource(R.string.settings_web_search),
                checked = stored.webSearch,
                onCheckedChange = onWebSearch,
            )
        } else if (com.simplechat.app.net.isOfficialDeepSeekEndpoint(stored.baseUrl) && stored.modelId == com.simplechat.app.net.DEEPSEEK_PRO) {
            Text(stringResource(R.string.deepseek_pro_search_hint), modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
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

@Composable
internal fun ApiProfilesPage(
    stored: StoredSettings, error: String?, onSelect: (ApiProfile) -> Unit,
    onNew: () -> Unit, onCopy: () -> Unit, onEdit: (ApiProfile) -> Unit, onDelete: (ApiProfile) -> Unit,
) {
    val colors = LocalChatColors.current
    SettingsSectionLabel(stringResource(R.string.api_profiles_title))
    Text(stringResource(R.string.api_profiles_hint), style = MaterialTheme.typography.bodySmall,
        color = colors.placeholder, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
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
        SettingsActionRow(stringResource(R.string.api_profile_new), stringResource(R.string.api_profile_new_hint), onNew, icon = AppIcons.PlusCircle)
        RowDivider(inset = 16.dp)
        SettingsActionRow(stringResource(R.string.api_profile_copy), stringResource(R.string.api_profile_copy_hint), onCopy)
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
private fun PresetsPage(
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

@Composable
private fun PresetRow(
    preset: Preset,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .padding(start = 16.dp, end = 8.dp, top = Space.RowPadY, bottom = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = preset.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = preset.content,
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconCircleButton(
            icon = AppIcons.Trash,
            contentDescription = stringResource(R.string.preset_delete_action),
            onClick = onDelete,
            size = 34.dp,
            iconSize = 16.dp,
            tint = colors.processText,
        )
    }
}

/** 预设编辑器：名称 + 提示词正文。 */
@Composable
private fun PresetEditorDialog(
    initial: Preset?,
    onDismiss: () -> Unit,
    onConfirm: (name: String, content: String) -> Unit,
) {
    val colors = LocalChatColors.current
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var content by remember { mutableStateOf(initial?.content.orEmpty()) }
    val nameFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { nameFocus.requestFocus() } }

    val canSave = name.isNotBlank() && content.isNotBlank()
    val motion = rememberDialogMotion()

    Dialog(onDismissRequest = { motion.run(onDismiss) }) {
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth(),
            contentModifier = Modifier.padding(20.dp),
        ) {
            Text(
                text = if (initial == null) stringResource(R.string.preset_new) else stringResource(R.string.preset_edit),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(14.dp))

            FieldBox {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(nameFocus),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    singleLine = true,
                    decorationBox = { inner ->
                        Box {
                            if (name.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.preset_name_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.placeholder,
                                )
                            }
                            inner()
                        }
                    },
                )
            }

            Spacer(Modifier.size(10.dp))

            FieldBox {
                BasicTextField(
                    value = content,
                    onValueChange = { content = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 300.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { inner ->
                        Box {
                            if (content.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.preset_body_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.placeholder,
                                )
                            }
                            inner()
                        }
                    },
                )
            }

            Spacer(Modifier.size(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextAction(stringResource(R.string.action_cancel), onClick = { motion.run(onDismiss) })
                Spacer(Modifier.size(8.dp))
                TextAction(
                    text = stringResource(R.string.action_save),
                    primary = true,
                    enabled = canSave,
                    onClick = { onConfirm(name.trim(), content.trim()) },
                )
            }
        }
    }
}

@Composable
private fun FieldBox(content: @Composable () -> Unit) {
    val colors = LocalChatColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MenuShape)
            .background(colors.fieldBackground)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        content()
    }
}

// ══════════════════════════════════════════════════════════
//  二级：关于
// ══════════════════════════════════════════════════════════

@Composable
private fun AboutPage(
    onOpenLicenses: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
) {
    val colors = LocalChatColors.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var showProjectLicense by rememberSaveable { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    /*
     * 更新流程的状态机（都是"没有就 null"的三个变量，不值得为它建 sealed class）：
     * - updateRelease 非空 = 「发现新版本」对话框开着；
     * - downloadProgress 非空 = 正在下载（0..1；负数 = 总量未知，走不确定进度条）；
     * - updateMessage = 一行结果提示（已是最新 / 检查失败 / 下载失败 / 需要授权）。
     */
    var updateRelease by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    /*
     * 「检查更新」面板：点检查先开它，再在面板里出结果（检查中 / 已是最新 / 失败）。
     * 有新版本时切到 [UpdateAvailableDialog]（下载源 / 更新说明都在那边）。
     */
    var updateCheck by remember { mutableStateOf<UpdateCheckState?>(null) }
    var downloadProgress by remember { mutableStateOf<Float?>(null) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    /*
     * 已下载安装包的大小：决定更新面板里的「清理」入口是否出现。
     * 下载完成 / 清理之后要重新算 —— 用户下过又装了，这里不该还显示 4.8 MB。
     */
    var cachedBytes by remember { mutableStateOf(UpdateDownloader.downloadedBytes(context)) }

    val installPermissionText = stringResource(R.string.update_install_permission)
    val installFailedText = stringResource(R.string.update_install_failed)

    /** 清理已下载的安装包（两个更新面板共用同一个入口，docs/47 §47.9）。 */
    fun clearCachedPackage() {
        val freed = UpdateDownloader.clear(context)
        cachedBytes = 0L
        updateMessage = context.getString(R.string.update_cache_cleared, formatSize(freed))
    }

    /** 发起一次检查：面板先亮"检查中"，再按结果切换形态。 */
    fun beginUpdateCheck() {
        if (BuildConfig.RUST_ENABLED) {
            updateMessage = context.getString(R.string.rust_update_channel_unavailable)
            return
        }
        if (checking) return
        checking = true
        updateMessage = null
        updateCheck = UpdateCheckState.Checking
        scope.launch {
            when (val result = UpdateChecker.check(BuildConfig.VERSION_NAME)) {
                is UpdateChecker.Result.Newer -> {
                    updateCheck = null
                    updateRelease = result.release
                }
                UpdateChecker.Result.UpToDate -> updateCheck = UpdateCheckState.UpToDate
                is UpdateChecker.Result.Failed ->
                    updateCheck = UpdateCheckState.Failed(result.reason)
            }
            checking = false
        }
    }

    /**
     * 下载并安装。
     *
     * 取消走协程取消：`UpdateDownloader` 每个块 `ensureActive()`，点了取消立刻停写盘。
     * 装完不主动删包 —— 系统安装器要读它；下次下载同名文件会复用/覆盖。
     */
    fun startDownload(mirror: UpdateChecker.Mirror) {
        val asset = updateRelease?.asset ?: return
        updateRelease = null
        downloadProgress = -1f
        downloadJob = scope.launch {
            try {
                val file = UpdateDownloader.download(context, asset, mirror) { progress ->
                    // 总量未知时保持 -1（不确定进度条），别让用户盯着 0%。
                    downloadProgress = if (progress.total > 0L) progress.fraction else -1f
                }
                downloadProgress = null
                cachedBytes = UpdateDownloader.downloadedBytes(context)
                if (!UpdateInstaller.install(context, file)) {
                    updateMessage = if (UpdateInstaller.canInstall(context)) {
                        installFailedText
                    } else {
                        installPermissionText
                    }
                }
            } catch (cancel: CancellationException) {
                downloadProgress = null
                throw cancel
            } catch (error: Throwable) {
                downloadProgress = null
                updateMessage = context.getString(
                    R.string.update_download_failed,
                    error.message.orEmpty(),
                )
            }
        }
    }

    SettingsSectionLabel(stringResource(R.string.about_version))

    SettingsCard {
        InfoRow(label = stringResource(R.string.about_version), value = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        RowDivider(inset = 16.dp)
        InfoRow(label = stringResource(R.string.about_package), value = BuildConfig.APPLICATION_ID)
        RowDivider()
        SettingsActionRow(
            label = stringResource(R.string.about_check_update),
            hint = stringResource(R.string.about_current_version, BuildConfig.VERSION_NAME),
            onClick = { beginUpdateCheck() },
            enabled = !checking,
        )
    }

    /*
     * 检查结果就地显示一行：不弹 toast 也不弹对话框 —— 点完立刻能在同一张卡片下面
     * 看到答案，比"弹窗要点掉"少一步。
     */
    updateMessage?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
    }

    SettingsSectionLabel(stringResource(R.string.about_project))
    SettingsCard {
        LinkRow(label = stringResource(R.string.about_project_url), value = ProjectUrl, url = ProjectUrl)
        RowDivider(inset = 16.dp)
        SettingsNavRow(icon = null, label = stringResource(R.string.license_type), value = APP_LICENSE,
            onClick = { showProjectLicense = true })
        RowDivider(inset = 16.dp)
        SettingsNavRow(icon = null, label = stringResource(R.string.about_licenses),
            value = stringResource(R.string.licenses_count, thirdPartyLicenses.size), onClick = onOpenLicenses)
    }
    if (showProjectLicense) {
        val context = LocalContext.current
        val license = remember(context) { context.resources.openRawResource(R.raw.simplechat_license).bufferedReader().use { it.readText() } }
        val colors = LocalChatColors.current
        val motion = rememberDialogMotion()
        Dialog(onDismissRequest = { motion.run { showProjectLicense = false } }) {
            GlassDialogCard(
                motion = motion,
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                contentModifier = Modifier.padding(20.dp),
            ) {
                Text("SimpleChat · MIT", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.size(12.dp))
                Text(license, Modifier.weight(1f, fill = false).heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall, color = colors.processText)
                Spacer(Modifier.size(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextAction(stringResource(R.string.action_close), onClick = { motion.run { showProjectLicense = false } })
                }
            }
        }
    }

    SettingsSectionLabel(stringResource(R.string.about_diagnostics_group))

    /*
     * 诊断日志：出问题时让用户把「刚才那一段」直接复制给我们。
     * 只统计当前进程的内存缓冲，不落盘，退出即清 —— 页面里会写明。
     */
    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Info,
            label = stringResource(R.string.about_diagnostics_group),
            value = null,
            onClick = onOpenDiagnostics,
        )
    }

    Spacer(Modifier.size(16.dp))

    Text(
        text = stringResource(R.string.about_ai_disclaimer),
        style = MaterialTheme.typography.labelSmall,
        color = LocalChatColors.current.placeholder,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    updateRelease?.let { release ->
        UpdateAvailableDialog(
            release = release,
            currentVersion = BuildConfig.VERSION_NAME,
            onDismiss = { updateRelease = null },
            onDownload = { mirror -> startDownload(mirror) },
            onOpenPage = {
                updateRelease = null
                openInBrowser(context, release.pageUrl)
            },
            cachedBytes = cachedBytes,
            onClearCache = { clearCachedPackage() },
        )
    }

    updateCheck?.let { state ->
        UpdateCheckDialog(
            state = state,
            currentVersion = BuildConfig.VERSION_NAME,
            cachedBytes = cachedBytes,
            onClearCache = { clearCachedPackage() },
            onRetry = { beginUpdateCheck() },
            onDismiss = { if (state != UpdateCheckState.Checking) updateCheck = null },
        )
    }

    downloadProgress?.let { progress ->
        UpdateDownloadingDialog(
            progress = progress,
            onCancel = {
                downloadJob?.cancel()
                downloadJob = null
                downloadProgress = null
            },
        )
    }
}

/**
 * 用浏览器打开链接；没有浏览器时静默失败（不值得为一步跳转崩掉整个设置页）。
 */
private fun openInBrowser(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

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
private fun LicensesPage() {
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
private fun LicenseRow(entry: LicenseEntry, onClick: () -> Unit) {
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
private fun LicenseDetailDialog(entry: LicenseEntry, onDismiss: () -> Unit) {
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

private fun Modifier.settingsSectionGrid(): Modifier =
    padding(start = 4.dp, top = Space.Section, bottom = Space.Gap)

@Composable
fun SettingsSectionLabel(text: String) {
    // 分组标签的次级文字色、排版与 4dp/24dp/8dp 间距来自共享 SimpleSettingsSectionLabel。
    SimpleSettingsSectionLabel(text = text, style = settingsStyle())
}

@Composable
fun SettingsCard(content: @Composable () -> Unit) {
    val liquid = LocalVisualStyle.current == UiStylePreset.LIQUID
    SimpleSettingsCard(
        style = settingsStyle(),
        shape = MenuShape,
        verticalPadding = if (liquid) 4.dp else 0.dp,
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
private fun settingsStyle(): SimpleSettingsStyle {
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
private const val TtsVoiceLoadTimeoutMs = 4_000L

/**
 * 主题色菜单里的一个色块。
 *
 * 选中的那个在**外面**套一圈描边，而不是压着色块边缘画 ——
 * 色块本身不因为"选中"而变形，只是外圈标出"当前是这个"。
 *
 * 描边色用 `onSurface`（浅色下近黑、深色下近白）：不写死黑色，
 * 否则深色主题下选中态就看不见了。
 */
@Composable
private fun AccentSwatch(
    color: AccentColor,
    selected: Boolean,
    onClick: () -> Unit,
) {
    // 色块展示的是**当前主题模式下**的那个档位（深色下用提亮过的那一档）
    val dark = LocalIsDarkTheme.current
    val swatchDesc = stringResource(R.string.a11y_accent_color, color.label)
    Box(
        modifier = Modifier.size(30.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(color.primary(dark)),
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape),
            )
        }
        /*
         * 点击层单独一个**圆形**节点，而且放在最上面。
         *
         * ⚠️ 不能把 `clickable` 挂到外层 Box 上：水波纹的形状就是**节点的裁剪形状**，
         * 而外层恰恰**不能裁剪**（选中那圈描边是外溢到 30dp 之外的，裁了就会缺一圈）——
         * 于是波纹就成了一个方块。这里让一层 30dp 的圆来吃点击，波纹自然是圆的。
         */
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(CircleShape)
                .semantics { contentDescription = swatchDesc }
                .clickable(onClick = onClick),
        )
    }
}

/** 余额行的状态。 */
private sealed interface BalanceRowState {
    /** 正在查。 */
    data object Loading : BalanceRowState

    /** 查到了：币种 + 总额。服务端给的是字符串，原样显示，避免浮点误差。 */
    data class Balance(val currency: String, val total: String) : BalanceRowState

    /** 还没配 API Key。 */
    data object NoKey : BalanceRowState

    /** 当前端点不是 DeepSeek 官方端点，没有 `/user/balance`。 */
    data object Unsupported : BalanceRowState

    /** 查失败：网络、鉴权、响应结构不认识都落这里。 */
    data object Failed : BalanceRowState
}

/** 币种符号。认不出来就不加符号，只显示数字。 */
private fun balanceSymbol(currency: String): String = when (currency.uppercase()) {
    "CNY", "RMB" -> "¥"
    "USD" -> "$"
    "EUR" -> "€"
    "JPY" -> "JP¥"
    else -> ""
}

/**
 * 「账户余额」行：图标 + 标题 + 右侧余额 + 刷新图标。
 *
 * 与 [SettingsNavRow] 不同，这行**不是导航**，所以右侧不带箭头 —— 放刷新图标，
 * 点整行即重新查询。查询中 / 失败态同样可点，方便网络恢复后重试。
 */
@Composable
private fun BalanceRow(
    state: BalanceRowState,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val value: String = when (state) {
        BalanceRowState.Loading -> stringResource(R.string.settings_balance_loading)
        is BalanceRowState.Balance -> balanceSymbol(state.currency) + state.total
        BalanceRowState.NoKey -> stringResource(R.string.settings_balance_no_key)
        BalanceRowState.Unsupported -> stringResource(R.string.settings_balance_unsupported)
        BalanceRowState.Failed -> stringResource(R.string.settings_balance_failed)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.IconGap),
    ) {
        val contentTint = MaterialTheme.colorScheme.onSurface
        Icon(
            imageVector = AppIcons.Wallet,
            contentDescription = null,
            tint = contentTint,
            modifier = Modifier.size(Space.Icon),
        )
        Text(
            text = stringResource(R.string.settings_balance),
            style = MaterialTheme.typography.titleSmall,
            color = contentTint,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.placeholder,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
        )
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = colors.placeholder,
            modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * 一级入口行：图标 + 标题 +（可选）当前值 + 箭头。
 * 图标传 `null` 即为二级页面里的行 —— 二级不配图标。
 */
@Composable
fun SettingsNavRow(
    icon: ImageVector?,
    label: String,
    value: String?,
    onClick: () -> Unit,
) {
    SettingsValueRow(icon, label, value, AppIcons.ChevronRight, onClick)
}

@Composable
private fun SettingsValueRow(
    icon: ImageVector?,
    label: String,
    value: String?,
    trailingIcon: ImageVector,
    onClick: () -> Unit,
) {
    // 行高/图标/文字权重/值省略与中性按压遮罩全部在共享 SimpleSettingsValueRow；
    // App 只提供图标、文案与 settingsStyle（titleSmall/bodyMedium/主题色）。
    SimpleSettingsValueRow(
        icon = icon,
        label = label,
        value = value,
        trailingIcon = trailingIcon,
        onClick = onClick,
        style = settingsStyle(),
    )
}

/** 二级页面的动作行：标题 +（可选）说明，无图标。 */
@Composable
internal fun SettingsActionRow(
    label: String,
    hint: String?,
    onClick: () -> Unit,
    destructive: Boolean = false,
    /** 导入进行中之类的"暂时不能点"。 */
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    SimpleSettingsActionRow(
        label = label,
        hint = hint,
        icon = icon,
        onClick = onClick,
        style = settingsStyle(),
        destructive = destructive,
        enabled = enabled,
    )
}

@Composable
private fun SettingsInfoRow(label: String, hint: String) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalArrangement = Arrangement.spacedBy(Space.Gap),
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = LocalChatColors.current.placeholder)
    }
}

/** 开关行。 */
@Composable
internal fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    SimpleSettingsToggleRow(
        label = label,
        checked = checked,
        onCheckedChange = onCheckedChange,
        style = settingsStyle(),
        icon = icon,
        enabled = enabled,
    ) {
        AppSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

/**
 * 仓库地址。写成常量而不是资源：它是**代码里的一个事实**，不随界面语言变，
 * 也不该被翻译（翻成别的语言反而点不开）。改仓库时只改这一处。
 */
private const val ProjectUrl = "https://github.com/Pokanshuu/Simple-Chat"

/**
 * 可点击的信息行 —— 样式与 [InfoRow] 一致，只是值用主色、整行可点。
 *
 * 用系统的 `ACTION_VIEW` 交给浏览器：应用内 WebView 打开 GitHub 只会带来
 * 一个返回键更别扭的界面，而"在浏览器里打开"也符合用户对这个动作的预期。
 */
@Composable
private fun LinkRow(label: String, value: String, url: String) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                // 没有浏览器时不要崩：提示一句就够了
                runCatching { context.startActivity(intent) }
            }
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 只读信息行。 */
@Composable
private fun InfoRow(label: String, value: String) {
    // 值与右边缘对齐由共享 SimpleSettingsInfoRow 的 weight(1f)+TextAlign.End 保证。
    SimpleSettingsInfoRow(label = label, value = value, style = settingsStyle())
}

// ══════════════════════════════════════════════════════════
//  弹窗
// ══════════════════════════════════════════════════════════

@Composable
private fun capabilityLabel(manual: Boolean?, automatic: Boolean): String {
    val status = stringResource(if (manual ?: automatic) R.string.api_model_enabled else R.string.api_model_disabled)
    return if (manual == null) "${stringResource(R.string.api_model_automatic)} ($status)" else status
}

private fun reasoningWireLabel(wire: ReasoningWire): String = when (wire) {
    ReasoningWire.DEEPSEEK -> "thinking (DeepSeek)"
    ReasoningWire.EFFORT -> "reasoning_effort"
    ReasoningWire.REASONING_OBJECT -> "reasoning"
    ReasoningWire.ENABLE_THINKING -> "enable_thinking"
}

/**
 * 设置页 Liquid 弹窗共用的进出场状态（与 Dialogs.kt 的 AppTextInputDialog /
 * AppConfirmDialog 同一节奏）：进场淡入 + 轻收放，退场先播完再执行动作。
 * 回调没有关窗（例如异步校验失败、调用方仍留着窗口）时等两帧确认卡片还在
 * 组合中，再把它淡回来，不能让它停在透明态。
 */
@Stable
private class SettingsDialogMotion(
    val liquid: Boolean,
    private val scope: CoroutineScope,
    val progress: Animatable<Float, AnimationVector1D>,
) {
    var closing by mutableStateOf(false)
        private set

    suspend fun enter() {
        if (!liquid) return
        // Dialog 窗口上屏也要一两帧；等稳了再起动画，免得进场在不可见时跑掉一截。
        withFrameNanos { }
        withFrameNanos { }
        if (!closing) progress.animateTo(1f, tween(MotionDurationMs, easing = MotionEasing))
    }

    fun run(action: () -> Unit) {
        if (!liquid) {
            action()
            return
        }
        if (closing) return
        closing = true
        scope.launch {
            progress.animateTo(0f, tween(FoldAnimMs, easing = MotionEasing))
            action()
            withFrameNanos { }
            withFrameNanos { }
            progress.animateTo(1f, tween(MotionDurationMs, easing = MotionEasing))
            closing = false
        }
    }
}

@Composable
private fun rememberSettingsDialogMotion(): SettingsDialogMotion {
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val scope = rememberCoroutineScope()
    val motion = remember(liquid) { SettingsDialogMotion(liquid, scope, Animatable(if (liquid) 0f else 1f)) }
    LaunchedEffect(motion) { motion.enter() }
    return motion
}

/** Liquid 对话框进场 / 退场：沿用面板时长，只做淡入和轻微收放。 */
private fun Modifier.settingsDialogMotion(motion: SettingsDialogMotion): Modifier =
    if (!motion.liquid) {
        this
    } else {
        graphicsLayer {
            val phase = motion.progress.value
            alpha = phase
            val scale = .94f + .06f * phase
            scaleX = scale
            scaleY = scale
        }
    }

/**
 * 设置页弹窗的卡片底子。
 *
 * Simple：与原来完全一致的实色 `ContainerShape` 卡片（调用方维持既有 padding / 内容）。
 * Liquid：与 AppTextInputDialog 同族的实时玻璃面板 —— `liveWindowBackdrop` +
 * `SurfaceRole.PANEL` + 玻璃板（`plate`）；圆角交给共用角色 token，不再另 clip 一层。
 * 同时 `imePadding()` 让键盘弹起时整张卡片上移（Dialog 已关掉 decorFitsSystemWindows）。
 */
@Composable
private fun Modifier.settingsDialogSurface(
    liquid: Boolean,
    motion: SettingsDialogMotion,
    backdrop: LensScene?,
    plate: LensScene?,
): Modifier {
    val colors = LocalChatColors.current
    if (!liquid) return clip(ContainerShape).background(colors.card)
    val panelFill = LocalLiquidSettings.current.fillPercent * .01f
    return imePadding()
        .settingsDialogMotion(motion)
        .liveWindowBackdrop(backdrop)
        .styledSurface(colors.card.copy(alpha = panelFill), SurfaceRole.PANEL, backdrop, plate)
}

/** 选项行内容：标题 + 行尾选中勾（Simple / Liquid 共用同一份角色）。 */
@Composable
private fun RowScope.ChoiceOptionContent(label: String, selected: Boolean) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyLarge,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.weight(1f),
    )
    AppMenuCheck(selected = selected)
}

@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T?,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
    /** 一个选项都没有时显示的话。给 null 就是只留标题（其余调用方没有空列表）。 */
    emptyHint: String? = null,
    /** 列表下面多出来的那一条动作（例如「手动填写模型」），与选中状态无关。 */
    extraAction: Pair<String, () -> Unit>? = null,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val motion = rememberSettingsDialogMotion()
    val backdrop = dialogBackdropScene()
    val plate = rememberGlassPlate()?.scene
    Dialog(
        onDismissRequest = { motion.run(onDismiss) },
        // Liquid 需要自己吃 IME inset（imePadding 才有值）；Simple 保持原窗口策略。
        properties = if (liquid) DialogProperties(decorFitsSystemWindows = false) else DialogProperties(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .settingsDialogSurface(liquid, motion, backdrop, plate)
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = Space.RowPadY),
            )

            if (options.isEmpty()) {
                emptyHint?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.placeholder,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                    )
                }
            } else {
                /*
                 * 用 LazyColumn 而不是 Column：自定义端点的 `/models` 动辄四五十个
                 * （用户那台中转站是 45 个），一次性铺开会把弹窗顶穿屏幕、底部
                 * 超出窗口的部分**点不到也看不见** —— 看起来又像"列表没显示"。
                 */
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(options.size) { index ->
                        val (item, label) = options[index]
                        if (liquid) {
                            // 行是胶囊形、裁剪在自身 clip(PillShape) 内；按压只画中性灰
                            // 遮罩（styledSelectable 的 Liquid 路径），不恢复 ripple；
                            // 保留 Role.RadioButton + selected 单选语义。
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp)
                                    .clip(PillShape)
                                    .styledSelectable(
                                        MaterialTheme.colorScheme.onSurface,
                                        selected = item == selected,
                                        role = Role.RadioButton,
                                    ) { motion.run { onSelect(item) } }
                                    .heightIn(min = Space.Row)
                                    .padding(horizontal = 12.dp, vertical = Space.RowPadY),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ChoiceOptionContent(label, item == selected)
                            }
                        } else {
                            // Simple：保持原来的整行无圆角 clickable + 水波纹。
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(item) }
                                    .heightIn(min = Space.Row)
                                    .padding(horizontal = 20.dp, vertical = Space.RowPadY),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ChoiceOptionContent(label, item == selected)
                            }
                        }
                    }
                }
            }

            extraAction?.let { (label, onClick) ->
                if (options.isNotEmpty()) RowDivider(inset = 16.dp)
                if (liquid) {
                    // 与选项行同一套胶囊语言：primary 文案 + 单层中性按压遮罩。
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                            .clip(PillShape)
                            .styledClickable(
                                MaterialTheme.colorScheme.primary,
                                neutralFeedback = true,
                            ) { motion.run(onClick) }
                            .heightIn(min = Space.Row)
                            .padding(horizontal = 12.dp, vertical = Space.RowPadY),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onClick)
                            .heightIn(min = Space.Row)
                            .padding(horizontal = 20.dp, vertical = Space.RowPadY),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

/** [TextInputDialog] 里的那颗输入胶囊，单独抽出来给双字段对话框复用。 */
@Composable
private fun PillField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    val colors = LocalChatColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PillShape)
            .background(colors.fieldBackground)
            .padding(horizontal = 16.dp, vertical = 13.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            singleLine = true,
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.placeholder,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

/**
 * 加一个音色：id + 显示名。
 *
 * 为什么不复用 [TextInputDialog]：加音色本来就要填两样东西，拆成两次弹窗
 * 会让人以为第一次没保存上。id 是给服务端看的，名字是给自己看的。
 */
@Composable
private fun VoiceEntryDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (id: String, name: String) -> Unit,
) {
    val colors = LocalChatColors.current
    var id by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    val motion = rememberDialogMotion()

    Dialog(onDismissRequest = { motion.run(onDismiss) }) {
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth(),
            contentModifier = Modifier.padding(20.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(6.dp))
            Text(
                text = stringResource(R.string.tts_third_party_voice_custom_hint),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(14.dp))
            PillField(
                value = id,
                onValueChange = { id = it },
                placeholder = stringResource(R.string.tts_third_party_voice_id),
            )
            Spacer(Modifier.size(10.dp))
            PillField(
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(R.string.tts_third_party_voice_name_hint),
            )
            Spacer(Modifier.size(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextAction(stringResource(R.string.action_cancel), onClick = { motion.run(onDismiss) })
                Spacer(Modifier.size(8.dp))
                TextAction(
                    stringResource(R.string.action_save),
                    primary = true,
                    enabled = id.isNotBlank(),
                    onClick = { onConfirm(id, name) },
                )
            }
        }
    }
}

/*
 * 以前这里还有一个 `private fun ChoiceDialog(title, options, onDismiss, onPick)`，
 * 只给语音适配器那一个调用方用，内容和泛型版几乎一样（只少了选中勾）。
 * 已合并到上面的泛型 ChoiceDialog（传 selected = null），不再保留第三套弹窗实现。
 */

@Composable
internal fun TextInputDialog(
    title: String,
    initial: String,
    placeholder: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    secret: Boolean = false,
    /** 返回非空字符串 = 校验失败的原因；此时不关窗、不提交。 */
    validate: ((String) -> String?)? = null,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val motion = rememberSettingsDialogMotion()
    val backdrop = dialogBackdropScene()
    val plate = rememberGlassPlate()?.scene
    var value by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    // Liquid：与 AppTextInputDialog 同族的输入胶囊（面板内缩圆角）；Simple 仍是胶囊。
    val fieldShape = if (liquid) {
        RoundedCornerShape(CornerGeometry.insetRadius(AppTheme.tokens.shapes.container, 20.dp))
    } else {
        PillShape
    }

    Dialog(
        onDismissRequest = { motion.run(onDismiss) },
        // Liquid 需要自己吃 IME inset（imePadding 才有值）；Simple 保持原窗口策略。
        properties = if (liquid) DialogProperties(decorFitsSystemWindows = false) else DialogProperties(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .settingsDialogSurface(liquid, motion, backdrop, plate)
                .padding(20.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(14.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(fieldShape)
                    .background(colors.fieldBackground)
                    .padding(
                        horizontal = if (liquid) 12.dp else 16.dp,
                        vertical = if (liquid) 12.dp else 13.dp,
                    ),
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = {
                        value = it
                        // 用户开始改了就把旧的红字收掉，别让它跟着新内容一起错着
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    singleLine = !secret,
                    visualTransformation = if (secret) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    decorationBox = { inner ->
                        Box {
                            if (value.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.placeholder,
                                )
                            }
                            inner()
                        }
                    },
                )
            }

            Spacer(Modifier.size(18.dp))

            /*
             * 校验失败时**不关窗**：把原因就地写在按钮上方，用户改一个字就能再点。
             * 关掉窗再弹一句提示，等于让他重新打开一遍再粘一次。
             */
            error?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalChatColors.current.danger,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextAction(
                    text = stringResource(R.string.action_cancel),
                    onClick = { motion.run(onDismiss) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                )
                Spacer(Modifier.size(8.dp))
                TextAction(
                    text = stringResource(R.string.action_save),
                    primary = true,
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                    onClick = {
                        val problem = validate?.invoke(value)
                        if (problem != null) {
                            // 校验失败：不播退场、不关窗，就地显示红字。
                            error = problem
                        } else {
                            // 退场期间仍可打字；提交的是按下保存那一刻的内容。
                            val submitted = value
                            motion.run { onConfirm(submitted) }
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun TextAction(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    /** Liquid 下按压变玻璃时取样的来源；设置弹窗传自己的 plate，其它调用沿用当前页面 backdrop。 */
    backdrop: LensScene? = null,
) {
    val colors = LocalChatColors.current
    val tint = when {
        !enabled -> colors.placeholder
        destructive -> colors.danger
        primary -> MaterialTheme.colorScheme.primary
        else -> colors.processText
    }
    if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        // Liquid：与 Dialogs.kt 的 DialogTextAction 同族 —— 静息无底，按住才浮出
        // 液态玻璃（controlThumb）；语义仍是按钮，不走 Material Button / ripple。
        val press = rememberLiquidControlPress()
        val scene = backdrop ?: LocalBackdropSource.current?.scene
        Box(
            modifier = Modifier
                .controlPress(press)
                .then(if (press != null) Modifier.controlThumb(Color.Transparent, scene, press) else Modifier)
                .semantics { role = Role.Button }
                .simpleRowClick(tint, onClick, enabled)
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleSmall,
                color = tint,
            )
        }
        return
    }
    // Simple：保持原来的实色胶囊 + clickable（水波纹由 LocalIndication 提供）。
    Box(
        modifier = Modifier
            .clip(PillShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = tint,
        )
    }
}

private fun maskKey(key: String): String {
    if (key.length <= 8) return "••••"
    return key.take(4) + "••••" + key.takeLast(4)
}




// ══════════════════════════════════════════════════════════
//  用量与余额
// ══════════════════════════════════════════════════════════

/** 全库累计消耗的展示状态。 */
private data class UsageTotalsUi(
    val loading: Boolean = true,
    val replies: Int = 0,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cacheHitTokens: Int = 0,
    val failed: Boolean = false,
)

/**
 * 「用量与余额」页：账户余额 + 全部会话的累计 token 消耗与估算费用。
 *
 * 余额只对官方端点可查（`/user/balance`）；消耗统计是本地库里的服务端 usage，
 * 与余额无关 —— 所以即使余额查不到，消耗也能显示。
 */
@Composable
private fun UsagePage(
    stored: StoredSettings,
    loadTotals: suspend () -> com.simplechat.app.db.UsageTotals,
    loadDaily: suspend (Long) -> List<com.simplechat.app.db.DailyUsage>,
) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    var balance by remember { mutableStateOf<BalanceRowState>(BalanceRowState.Loading) }
    var totals by remember { mutableStateOf(UsageTotalsUi()) }
    val today = java.time.LocalDate.now()
    val firstDay = today.minusDays(29)
    var daily by remember(firstDay) { mutableStateOf<List<com.simplechat.app.db.DailyUsage>?>(null) }

    LaunchedEffect(stored.baseUrl, stored.apiKey, refreshTick) {
        balance = BalanceRowState.Loading
        balance = when {
            !isOfficialDeepSeekEndpoint(stored.baseUrl) -> BalanceRowState.Unsupported
            stored.apiKey.isBlank() -> BalanceRowState.NoKey
            else -> {
                when (val result = DeepSeekBalance.fetch(stored.baseUrl, stored.apiKey)) {
                    is DeepSeekBalance.Result.Ok ->
                        result.snapshot.primary
                            ?.let { BalanceRowState.Balance(it.currency, it.totalBalance) }
                            ?: BalanceRowState.Failed
                    is DeepSeekBalance.Result.Failed -> BalanceRowState.Failed
                }
            }
        }
    }

    LaunchedEffect(firstDay, refreshTick) {
        val since = firstDay.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        daily = try {
            loadDaily(since)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    LaunchedEffect(refreshTick) {
        totals = runCatching { loadTotals() }.fold(
            onSuccess = { t ->
                UsageTotalsUi(
                    loading = false,
                    replies = t.replies,
                    promptTokens = t.promptTokens,
                    completionTokens = t.completionTokens,
                    cacheHitTokens = t.cacheHitTokens,
                )
            },
            onFailure = { UsageTotalsUi(loading = false, failed = true) },
        )
    }

    val cost = com.simplechat.app.data.Pricing.cost(
        promptTokens = totals.promptTokens,
        completionTokens = totals.completionTokens,
        cacheHitTokens = totals.cacheHitTokens.takeIf { it > 0 },
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.Screen),
    ) {
        Spacer(Modifier.size(Space.Section))

        if (isOfficialDeepSeekEndpoint(stored.baseUrl)) {
            SettingsSectionLabel(stringResource(R.string.settings_deepseek_balance))
            SettingsCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when (val state = balance) {
                                BalanceRowState.Loading -> "…"
                                is BalanceRowState.Balance -> balanceSymbol(state.currency) + state.total
                                BalanceRowState.NoKey -> stringResource(R.string.settings_balance_no_key)
                                BalanceRowState.Unsupported -> stringResource(R.string.settings_balance_unsupported)
                                BalanceRowState.Failed -> stringResource(R.string.settings_balance_failed)
                            },
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconCircleButton(
                            icon = AppIcons.Refresh,
                            contentDescription = stringResource(R.string.settings_balance_refresh),
                            onClick = { refreshTick++ },
                            size = 36.dp,
                            iconSize = 18.dp,
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                        IconCircleButton(
                            icon = AppIcons.ExternalLink,
                            contentDescription = stringResource(R.string.settings_balance_top_up),
                            onClick = { openInBrowser(context, "https://platform.deepseek.com/usage") },
                            size = 36.dp,
                            iconSize = 18.dp,
                        )
                    }
                }
            }

            Spacer(Modifier.size(Space.Section))
        }

        SettingsSectionLabel(stringResource(R.string.stats_usage_title_all))
        SettingsCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                UsageStatRow(
                    label = stringResource(R.string.stats_usage_requests),
                    value = stringResource(R.string.stats_usage_requests_value, totals.replies),
                )
                UsageStatRow(
                    label = stringResource(R.string.stats_usage_input),
                    value = "${TokenEstimate.format(totals.promptTokens)} tokens",
                )
                UsageStatRow(
                    label = stringResource(R.string.stats_usage_output),
                    value = "${TokenEstimate.format(totals.completionTokens)} tokens",
                )
                if (totals.cacheHitTokens > 0) {
                    UsageStatRow(
                        label = stringResource(R.string.stats_usage_cache_hit),
                        value = "${TokenEstimate.format(totals.cacheHitTokens)} tokens",
                    )
                }
                if (isOfficialDeepSeekEndpoint(stored.baseUrl)) {
                    UsageStatRow(
                        label = stringResource(R.string.stats_usage_cost),
                        value = com.simplechat.app.data.Pricing.format(cost),
                    )
                    Text(
                        text = stringResource(R.string.stats_usage_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.placeholder,
                    )
                }
            }
        }

        daily?.let { rows ->
            SettingsSectionLabel(stringResource(R.string.stats_usage_recent))
            SettingsCard { DailyUsageChart(firstDay, rows) }
        }
        Spacer(Modifier.size(Space.Section))
    }
}

@Composable
private fun UsageStatRow(label: String, value: String) {
    val colors = LocalChatColors.current
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
// ══════════════════════════════════════════════════════════
//  诊断日志
// ══════════════════════════════════════════════════════════

/**
 * 将当前运行日志与最近一次崩溃堆栈作为同一份诊断内容导出。
 * 运行日志保存在进程内存，崩溃堆栈单独保存在本地文件；清空操作同时删除两者。
 */
@Composable
private fun DiagnosticsPage(
    exportMessage: String?,
    exportBusy: Boolean,
    onExportReport: () -> Unit,
) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var exportMenuOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf(Diagnostics.snapshot()) }
    fun fullDiagnosticText(): String = buildString {
        append(Diagnostics.exportText())
        val crash = com.simplechat.app.data.CrashDiagnostics.text(context)
        if (crash != null) {
            appendLine()
            appendLine("Latest crash report")
            appendLine("----------")
            append(crash)
        }
    }

    // 日志是活的：停在页面上时每秒拉一次，用户一边复现一边就能看到新行。
    LaunchedEffect(Unit) {
        while (true) {
            lines = Diagnostics.snapshot()
            kotlinx.coroutines.delay(1000)
        }
    }

    val saveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val text = fullDiagnosticText()
                    val stream = context.contentResolver.openOutputStream(uri, "wt")
                        ?: error("no output stream")
                    stream.use { it.write(text.toByteArray()) }
                }
            }.isSuccess
            android.widget.Toast.makeText(
                context,
                Res.get(if (ok) R.string.diagnostics_saved else R.string.diagnostics_save_failed),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }
    SettingsSectionLabel(stringResource(R.string.about_diagnostics_group))

    SettingsCard {
        Box {
            SettingsActionRow(
                label = stringResource(R.string.diagnostics_export),
                hint = stringResource(R.string.diagnostics_count, lines.size),
                onClick = { exportMenuOpen = true },
            )
            AppMenu(expanded = exportMenuOpen, onDismissRequest = { exportMenuOpen = false }) {
                AppMenuItem(stringResource(R.string.diagnostics_copy), AppIcons.Copy) {
                    exportMenuOpen = false
                    clipboard.setText(AnnotatedString(fullDiagnosticText()))
                    android.widget.Toast.makeText(context, Res.get(R.string.diagnostics_copied), android.widget.Toast.LENGTH_SHORT).show()
                }
                AppMenuItem(stringResource(R.string.diagnostics_export), AppIcons.Share) {
                    exportMenuOpen = false
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "SimpleChat diagnostics")
                        putExtra(Intent.EXTRA_TEXT, fullDiagnosticText())
                    }
                    context.startActivity(Intent.createChooser(send, Res.get(R.string.diagnostics_export)))
                }
                AppMenuItem(stringResource(R.string.diagnostics_save_file), AppIcons.Download) {
                    exportMenuOpen = false
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
                    saveFile.launch("SimpleChat-diagnostics-$stamp.txt")
                }
            }
        }
        RowDivider()
        SettingsActionRow(
            label = stringResource(R.string.diagnostics_clear),
            hint = null,
            onClick = {
                Diagnostics.clear()
                com.simplechat.app.data.CrashDiagnostics.clear(context)
                lines = emptyList()
            },
        )
    }

    SettingsSectionLabel(stringResource(R.string.diagnostics_backup_title))
    SettingsCard {
        SettingsActionRow(
            label = stringResource(R.string.import_report_export),
            hint = stringResource(R.string.import_report_hint),
            onClick = onExportReport,
            enabled = !exportBusy,
        )
    }

    if (exportBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
    exportMessage?.let {
        Text(it, modifier = Modifier.padding(horizontal = Space.Screen, vertical = Space.RowPadY),
            style = MaterialTheme.typography.bodySmall, color = colors.processText)
    }

    SettingsSectionLabel(stringResource(R.string.diagnostics_log_section))

    if (lines.isEmpty()) {
        Text(
            text = stringResource(R.string.diagnostics_empty),
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
            modifier = Modifier.padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        )
    } else {
        /*
         * 只渲染最近 300 行：环形缓冲有 2000 条，全画出来会让这一页变成卡顿现场。
         * 复制 / 导出仍是完整内容 —— 看的是样本，交出去的是全量。
         */
        lines.takeLast(300).asReversed().forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = colors.processText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.Screen, vertical = 2.dp),
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  自定义字体
// ══════════════════════════════════════════════════════════

/** 从 content Uri 读展示名（文件管理器里看到的文件名）。 */
internal fun displayNameOf(context: android.content.Context, uri: android.net.Uri): String? =
    runCatching {
        context.contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

// ══════════════════════════════════════════════════════════
//  壁纸
// ══════════════════════════════════════════════════════════

// ══════════════════════════════════════════════════════════
//  第三方声音模型 API
// ══════════════════════════════════════════════════════════

/**
 * 第三方声音模型（TTS）配置页。
 *
 * 结构对齐「独立工具 API → 搜索 / 文件 / 生图」：端点、密钥、模型、协议。
 * 音色清单是 TTS 特有的：服务端能列就列，不能列就靠手填（见 [VoiceApiConfig]）。
 *
 * ⚠️ 当前**尚未接线播放**：选中的第三方音色会写进 `ttsVoiceName`，
 * 但真正的合成仍走系统 TTS / DeepSeek 官方通道。接线点在
 * `SpeechOutput`（按 `stored.voiceApi.enabled` 分流到 `POST /v1/audio/speech`）。
 */
@Composable
private fun VoiceApiPage(
    stored: StoredSettings,
    store: SettingsStore,
) {
    val config = stored.voiceApi
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableIntStateOf(0) }

    fun save(updated: com.simplechat.app.data.VoiceApiConfig) {
        scope.launch { runCatching { store.setVoiceApi(updated) } }
    }

    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.tts_third_party_enable),
            checked = config.enabled,
            onCheckedChange = { save(config.copy(enabled = it)) },
        )
    }
    if (!config.enabled) return

    SettingsSectionLabel(stringResource(R.string.service_connection))
    SettingsCard {
        val preset = com.simplechat.app.data.VoiceApiConfig.qwenDashScopePreset()
        val presetApplied = config.baseUrl == preset.baseUrl && config.adapter == preset.adapter && config.model == preset.model
        if (!presetApplied) {
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_preset_qwen),
                hint = stringResource(R.string.tts_third_party_preset_qwen_hint),
                onClick = {
                    save(config.copy(baseUrl = preset.baseUrl, adapter = preset.adapter, model = preset.model,
                        customVoices = config.customVoices + preset.customVoices.filterNot { it in config.allVoices },
                        voiceLabels = preset.voiceLabels + config.voiceLabels))
                },
            )
            RowDivider(inset = Space.Screen)
        }
        /*
         * 协议放最前面：它决定端点路径、请求体结构和内置音色表。
         * 以前只能靠「填入千问预设」间接切换，配别的服务商时根本改不了。
         */
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.tts_third_party_adapter),
            value = com.simplechat.app.data.VoiceCatalog.adapterLabel(config.adapter),
            onClick = { dialog = 5 },
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = null,
            label = "Base URL",
            value = config.baseUrl.ifBlank { stringResource(R.string.value_follow_system) },
            onClick = { dialog = 1 },
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.tts_third_party_model),
            value = config.model,
            onClick = { dialog = 2 },
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_auth))
    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.tts_third_party_reuse_key),
            checked = config.reuseChatKey,
            onCheckedChange = { save(config.copy(reuseChatKey = it)) },
        )
        if (!config.reuseChatKey) {
            RowDivider(inset = Space.Screen)
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_key),
                hint = if (config.apiKeyEncrypted.isBlank()) {
                    stringResource(R.string.service_key_missing)
                } else {
                    stringResource(R.string.api_profile_key_saved)
                },
                onClick = { dialog = 3 },
            )
        }
    }

    SettingsSectionLabel(stringResource(R.string.tts_third_party_voices))

    SettingsCard {
        /*
         * 内置清单：点一下就按当前协议把音色全加进来。
         *
         * 这是「不用记 id」的主路径 —— 大多数人不需要知道 Cherry 是谁，
         * 只需要有人把可选的东西摆出来。
         */
        val missing = com.simplechat.app.data.VoiceCatalog.builtIn(config.adapter).count { it.id !in config.allVoices }
        if (missing > 0) {
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_built_in, missing),
                hint = stringResource(R.string.tts_third_party_built_in_hint),
                onClick = { save(com.simplechat.app.data.VoiceApiConfig.withBuiltInVoices(config)) },
            )
            RowDivider(inset = Space.Screen)
        }
        SettingsActionRow(
            label = stringResource(R.string.tts_third_party_add_voice),
            hint = stringResource(R.string.tts_third_party_voice_custom_hint),
            onClick = { dialog = 4 },
        )
        if (config.allVoices.isNotEmpty()) {
            config.allVoices.forEach { voiceId ->
                RowDivider(inset = Space.Screen)
                val label = config.labelOf(voiceId)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = Space.Row)
                        .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        /*
                         * 别名和 id 不同时把 id 放在下面一行：排查时能对上服务端文档，
                         * 平时又不占视觉。同一个串就不重复显示了。
                         */
                        if (label != voiceId) {
                            Text(
                                text = voiceId,
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalChatColors.current.placeholder,
                            )
                        }
                    }
                    TextButton(
                        onClick = {
                            save(
                                config.copy(
                                    customVoices = config.customVoices - voiceId,
                                    voices = config.voices - voiceId,
                                    voiceLabels = config.voiceLabels - voiceId,
                                ),
                            )
                        },
                    ) {
                        Text(stringResource(R.string.fonts_remove), color = LocalChatColors.current.danger)
                    }
                }
            }
        }
    }

    Text(
        text = stringResource(R.string.tts_third_party_note),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.settingsSectionGrid(),
    )

    when (dialog) {
        1 -> TextInputDialog(
            title = "Base URL",
            initial = config.baseUrl,
            placeholder = "https://api.example.com",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                save(config.copy(baseUrl = value.trim()))
            },
        )
        2 -> TextInputDialog(
            title = stringResource(R.string.tts_third_party_model),
            initial = config.model,
            placeholder = "tts-1",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                save(config.copy(model = value.trim().ifBlank { "tts-1" }))
            },
        )
        3 -> TextInputDialog(
            title = stringResource(R.string.tts_third_party_key),
            initial = "",
            placeholder = "sk-…",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                val trimmed = value.trim()
                if (trimmed.isNotEmpty()) {
                    val encrypted = runCatching { store.encryptServiceKey(trimmed) }.getOrNull()
                    if (encrypted != null) save(config.copy(apiKeyEncrypted = encrypted))
                }
            },
        )
        4 -> VoiceEntryDialog(
            title = stringResource(R.string.tts_third_party_add_voice),
            onDismiss = { dialog = 0 },
            onConfirm = { voiceId, displayName ->
                dialog = 0
                val id = voiceId.trim()
                val name = displayName.trim()
                if (id.isNotEmpty()) {
                    save(
                        config.copy(
                            customVoices = (config.customVoices + id).distinct(),
                            // 手填的 id 一定是"用户自己加的"，从服务端缓存里摘掉，
                            // 免得下次刷新清单时又被当成"服务端给的"删不掉
                            voices = config.voices - id,
                            voiceLabels = if (name.isEmpty()) {
                                config.voiceLabels - id
                            } else {
                                config.voiceLabels + (id to name)
                            },
                        ),
                    )
                }
            },
        )
        5 -> ChoiceDialog(
            title = stringResource(R.string.tts_third_party_adapter),
            options = listOf(
                com.simplechat.app.data.VoiceApiConfig.AdapterDashScope to
                    com.simplechat.app.data.VoiceCatalog.adapterLabel(
                        com.simplechat.app.data.VoiceApiConfig.AdapterDashScope,
                    ),
                com.simplechat.app.data.VoiceApiConfig.AdapterOpenAi to
                    com.simplechat.app.data.VoiceCatalog.adapterLabel(
                        com.simplechat.app.data.VoiceApiConfig.AdapterOpenAi,
                    ),
            ),
            // 原本这里的私有 ChoiceDialog 重载已合并到泛型版：没有预选项，
            // 选中标记全灭（和旧版观感一致），单选语义由 Role.RadioButton 提供。
            selected = null,
            onDismiss = { dialog = 0 },
            onSelect = { adapter ->
                dialog = 0
                save(config.copy(adapter = adapter))
            },
        )
    }
}
// ══════════════════════════════════════════════════════════
//  回收站
// ══════════════════════════════════════════════════════════

/**
 * 回收站：被删除的会话保留 15 天，可恢复或彻底删除。
 *
 * 设计参照本机 `dsh-session-delete` 插件：删除不是 `rm`，而是打标记移入回收站；
 * 恢复只是清掉标记，消息与附件原样回来。超过 [TRASH_RETENTION_DAYS] 天由启动时的
 * 自动清理真删（见 `ChatRepository.purgeExpiredTrash`）。
 */
@Composable
private fun RecycleBinPages(
    pager: PagerState,
    scrolls: List<ScrollState>,
    topInset: Dp,
    showTabs: Boolean,
    repository: ChatRepository,
    onMessagesRestored: (String) -> Unit,
    loadTrash: () -> kotlinx.coroutines.flow.Flow<List<com.simplechat.app.db.ConversationEntity>>,
    onRestore: (List<String>) -> Unit,
    onPurge: (List<String>) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (showTabs) RecycleBinTabs(pager)
        HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().weight(1f)) { page ->
            if (page == 0) TrashPage(loadTrash, onRestore, onPurge, scrolls[0], topInset)
            else MessageTrashPage(repository, onMessagesRestored, scrolls[1], topInset)
        }
    }
}

/**
 * Liquid 回收站顶部标签条的确定高度。
 *
 * 与 [RecycleBinTabs] 保持同一来源：`SegmentedSwitch(compact = true)` 固定 36dp，
 * 外面再包 `Space.Gap`（上）与 `Space.Inline`（下）的内边距。标题占位和
 * 回收站内容首帧的 topInset 都用它，不再等 onSizeChanged 量完再补。
 */
private val TrashTabsHeight: Dp = Space.Gap + 36.dp + Space.Inline

@Composable
private fun RecycleBinTabs(pager: PagerState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val labels = listOf(stringResource(R.string.trash_conversations_tab), stringResource(R.string.trash_messages_tab))
    if (LocalVisualStyle.current == UiStylePreset.LIQUID) {
        SegmentedSwitch(
            options = labels.indices.toList(),
            selected = pager.settledPage,
            onSelect = { target -> scope.launch { pager.animateScrollToPage(target) } },
            label = labels::get,
            modifier = modifier.padding(top = Space.Gap, bottom = Space.Inline).testTag("liquid-trash-tabs"),
            compact = true,
        )
    } else {
        PrimaryTabRow(
            selectedTabIndex = pager.currentPage,
            modifier = modifier.fillMaxWidth().padding(vertical = Space.Gap)
                .testTag("simple-trash-tabs"),
            containerColor = Color.Transparent,
            divider = {},
        ) {
            labels.forEachIndexed { index, label ->
                Tab(
                    selected = pager.currentPage == index,
                    onClick = { scope.launch { pager.animateScrollToPage(index) } },
                    text = { Text(label) },
                )
            }
        }
    }
}

@Composable
private fun MessageTrashPage(
    repository: ChatRepository,
    onMessagesRestored: (String) -> Unit,
    scrolling: ScrollState,
    topInset: Dp,
) {
    val entries by remember(repository) { repository.observeMessageTrash() }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val colors = LocalChatColors.current
    var pending by remember { mutableStateOf<List<com.simplechat.app.db.TrashedMessage>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val rows = entries ?: return
    fun change(selection: List<com.simplechat.app.db.TrashedMessage>, restore: Boolean) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                repository.changeMessageTrash(selection, restore)
                if (restore) selection.map { it.conversationId }.distinct().forEach(onMessagesRestored)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topInset)) {
            EmptyPlaceholder(icon = AppIcons.Trash, text = stringResource(R.string.trash_messages_empty))
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(scrolling).padding(top = topInset)) {
        if (failed) Text(stringResource(R.string.trash_message_failed), color = colors.danger)
        SettingsSectionLabel(stringResource(R.string.trash_messages_tab))
        SettingsCard {
            rows.forEachIndexed { index, row ->
                if (index > 0) RowDivider(inset = Space.Screen)
                androidx.compose.runtime.key(row.conversationId, row.operationId, row.groupKey) {
                    RecycleBinRow(
                        title = row.title.ifBlank { stringResource(R.string.history_untitled) },
                        detail = stringResource(R.string.trash_message_versions, row.versions) + " · " + formatTrashDate(row.deletedAt),
                        preview = row.preview.ifBlank { stringResource(R.string.trash_message_preview_empty) },
                        restoreLabel = stringResource(R.string.trash_restore_versions),
                        enabled = !busy,
                        onRestore = { change(listOf(row), true) },
                        onPurge = { pending = listOf(row) },
                    )
                }
            }
        }
        Spacer(Modifier.size(Space.Section))
        SettingsCard {
            SettingsActionRow(label = stringResource(R.string.trash_messages_clear), hint = null, icon = AppIcons.Trash, destructive = true,
                enabled = !busy, onClick = { pending = rows })
        }
        Spacer(Modifier.size(Space.Section))
    }
    pending?.let { selection ->
        AppConfirmDialog(
            title = stringResource(R.string.trash_purge),
            message = stringResource(if (selection.size == 1) R.string.trash_message_purge_confirm else R.string.trash_messages_clear_confirm),
            confirmText = stringResource(R.string.trash_purge),
            destructive = true,
            onDismiss = { pending = null },
            onConfirm = { pending = null; change(selection, false) },
        )
    }
}

@Composable
private fun TrashPage(
    loadTrash: () -> kotlinx.coroutines.flow.Flow<List<com.simplechat.app.db.ConversationEntity>>,
    onRestore: (List<String>) -> Unit,
    onPurge: (List<String>) -> Unit,
    scrolling: ScrollState,
    topInset: Dp,
) {
    val trash by remember(loadTrash) { loadTrash() }.collectAsState(initial = null)
    var confirmPurge by remember { mutableStateOf<com.simplechat.app.db.ConversationEntity?>(null) }
    var confirmEmptyAll by remember { mutableStateOf(false) }
    val list = trash ?: return

    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topInset)) {
            EmptyPlaceholder(icon = AppIcons.Trash, text = stringResource(R.string.trash_empty_hint))
        }
        return
    }

    Column(Modifier.fillMaxSize().verticalScroll(scrolling).padding(top = topInset)) {
        SettingsSectionLabel(stringResource(R.string.trash_group_items))
        SettingsCard {
            list.forEachIndexed { index, conversation ->
                if (index > 0) RowDivider(inset = Space.Screen)
                androidx.compose.runtime.key(conversation.id) {
                    val dayMs = 86_400_000L
                    val days = conversation.deletedAt?.let { deletedAt ->
                        val remaining = deletedAt + com.simplechat.app.data.TRASH_RETENTION_DAYS * dayMs - System.currentTimeMillis()
                        ((remaining.coerceAtLeast(0) + dayMs - 1) / dayMs).toInt()
                    }
                    val deleted = stringResource(R.string.trash_deleted_at, formatTrashDate(conversation.deletedAt))
                    RecycleBinRow(
                        title = conversation.title.ifBlank { stringResource(R.string.history_untitled) },
                        detail = if (days == null) deleted else deleted + " · " +
                            androidx.compose.ui.res.pluralStringResource(R.plurals.trash_days_remaining, days, days),
                        warning = days != null && days <= 2,
                        restoreLabel = stringResource(R.string.trash_restore),
                        onRestore = { onRestore(listOf(conversation.id)) },
                        onPurge = { confirmPurge = conversation },
                    )
                }
            }
        }
        Spacer(Modifier.size(Space.Section))

        SettingsCard {
            SettingsActionRow(
                label = stringResource(R.string.trash_empty_all),
                icon = AppIcons.Trash,
                hint = stringResource(R.string.trash_empty_all_hint),
                destructive = true,
                onClick = { confirmEmptyAll = true },
            )
        }
        Spacer(Modifier.size(Space.Section))
    }
    confirmPurge?.let { target ->
        AppConfirmDialog(
            title = stringResource(R.string.trash_purge),
            message = stringResource(R.string.trash_purge_confirm, target.title) + "\n" + stringResource(R.string.trash_conversation_cascade),
            confirmText = stringResource(R.string.trash_purge),
            onDismiss = { confirmPurge = null },
            onConfirm = {
                confirmPurge = null
                onPurge(listOf(target.id))
            },
        )
    }
    if (confirmEmptyAll) {
        AppConfirmDialog(
            title = stringResource(R.string.trash_empty_all),
            message = stringResource(R.string.trash_empty_all_confirm) + "\n" + stringResource(R.string.trash_conversation_cascade),
            confirmText = stringResource(R.string.trash_empty_all),
            onDismiss = { confirmEmptyAll = false },
            onConfirm = {
                confirmEmptyAll = false
                onPurge(list.map { it.id })
            },
        )
    }
}

@Composable
private fun RecycleBinRow(
    title: String,
    detail: String,
    restoreLabel: String,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
    preview: String? = null,
    enabled: Boolean = true,
    warning: Boolean = false,
) {
    val colors = LocalChatColors.current
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.IconGap),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (preview != null) {
                Text(preview, style = MaterialTheme.typography.bodySmall, color = colors.processText,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(detail, style = MaterialTheme.typography.labelSmall,
                color = if (warning) colors.warning else colors.processText)
        }
        Box {
            IconCircleButton(AppIcons.More, stringResource(R.string.trash_row_actions, title),
                onClick = { menuOpen = true }, size = Space.Row, iconSize = Space.Icon, enabled = enabled)
            AppMenu(expanded = menuOpen && enabled, onDismissRequest = { menuOpen = false }) {
                AppMenuItem(restoreLabel, AppIcons.Check) {
                    menuOpen = false
                    onRestore()
                }
                AppMenuDivider()
                AppMenuItem(stringResource(R.string.trash_purge), AppIcons.Trash, destructive = true) {
                    menuOpen = false
                    onPurge()
                }
            }
        }
    }
}

/** 删除时间 → `MM-dd HH:mm`（跨年才带年份）。 */
private fun formatTrashDate(millis: Long?): String {
    if (millis == null) return "—"
    return runCatching {
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        val now = java.util.Calendar.getInstance()
        val sameYear = calendar.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)
        String.format(
            if (sameYear) "%02d-%02d %02d:%02d" else "%04d-%02d-%02d %02d:%02d",
            *(
                if (sameYear) {
                    arrayOf(
                        calendar.get(java.util.Calendar.MONTH) + 1,
                        calendar.get(java.util.Calendar.DAY_OF_MONTH),
                        calendar.get(java.util.Calendar.HOUR_OF_DAY),
                        calendar.get(java.util.Calendar.MINUTE),
                    )
                } else {
                    arrayOf(
                        calendar.get(java.util.Calendar.YEAR),
                        calendar.get(java.util.Calendar.MONTH) + 1,
                        calendar.get(java.util.Calendar.DAY_OF_MONTH),
                        calendar.get(java.util.Calendar.HOUR_OF_DAY),
                        calendar.get(java.util.Calendar.MINUTE),
                    )
                }
            ),
        )
    }.getOrDefault("—")
}
