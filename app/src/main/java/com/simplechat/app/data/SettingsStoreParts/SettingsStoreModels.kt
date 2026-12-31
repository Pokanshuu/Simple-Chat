package com.simplechat.app.data

import android.content.Context
import com.simplechat.core.settingsModelIdsDecode
import com.simplechat.core.settingsModelIdsEncode
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.RemoteModelMetadata
import com.simplechat.app.net.ProviderKind
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable

// 设置模型与文件级常量（自 SettingsStore.kt 拆出；同为 com.simplechat.app.data 包，公开 API 不变）。

internal val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "simplechat_settings",
)

/** 语言档位（[AppLanguage] 的枚举名）。抽到文件级，供 [readStoredLanguageSync] 共用。 */
private val LANGUAGE_KEY = stringPreferencesKey("language_id")

/**
 * 「这个端点有哪些模型」的持久化格式（换行分隔）。
 *
 * 为什么不存 JSON：这里只有一串 id，没有结构；换行在模型 id 里不可能出现
 * （OpenAI 兼容端点用 `[a-zA-Z0-9._:/-]`），于是编解码就是两行 `map`，
 * 而 JSON 要引解析器、还要处理坏数据。读取侧对任何异常输入都只说"没有列表"。
 */
internal object ModelIdList {

    /**
     * 上限。正常端点几十个，这里只为拦住"网关把整张目录表倒出来"的极端情况 ——
     * 几千个 id 会撑大 DataStore，而选择器里也没人翻得到底。
     */
    const val MAX_IDS = 500

    fun encode(ids: List<String>): String = settingsModelIdsEncode(ids)

    fun decode(raw: String?): List<String> =
        runCatching { settingsModelIdsDecode(raw.orEmpty()) }.getOrDefault(emptyList())
}

/**
 * 同步读语言档位 —— 只为 `attachBaseContext`：那时一切异步入口都还没起来。
 * 值就一行，阻塞读在毫秒级；读不出来（IO 异常）按 [AppLanguage.SYSTEM] 处理，不拦启动。
 */
internal fun readStoredLanguageSync(context: Context): AppLanguage = runCatching {
    runBlocking {
        AppLanguage.fromId(context.settingsDataStore.data.first()[LANGUAGE_KEY])
    }
}.getOrDefault(AppLanguage.SYSTEM)

internal const val MaxPanelAccentOpacity = 1f
internal const val MaxWallpaperBlur = 160f

/** 自动压缩阈值滑块：25% / 50% 为命名档，100 是“默认保留 32k”的哨兵值。 */
const val MinAutoCompactThresholdPercent = 25
const val BalancedAutoCompactThresholdPercent = 50
const val DefaultAutoCompactThresholdSentinel = 100
const val MaxAutoCompactReserveTokens = 32_000

/**
 * 界面底色不透明度的默认值：1 = 实色。
 *
 * 透明是用户主动调低后启用的效果。数据层与 Compose 的静态兜底共用这个常量，
 * 避免「设置里默认实色、首帧却先闪一层半透明」。
 */
internal const val DefaultPanelOpacity = 1f

/**
 * 面板不透明度的历史下限（0.36f）。
 *
 * 与 Rust `settings_decode` / `settings_theme` 的 `MIN_PANEL_OPACITY` 契约一致：
 * 仅作为 `minPanelOpacity` 字段传给 settingsCore，**值不可改**。`Legacy` 只表示
 * 它源自旧 Simple_UI 的 `LiquidSettings.MinPanelOpacity`（B5 已本地化）。
 */
internal const val LegacyMinPanelOpacity = 0.36f

@kotlinx.serialization.Serializable
internal data class WallpaperAppearance(
    val opacity: Float,
    val blur: Float,
    val brightness: Float,
    val contrast: Float,
    val saturation: Float,
    val dim: Float,
    val flipH: Boolean,
)

enum class InterfaceControl(val id: String) {
    INPUT("input"), INPUT_PANEL("input_panel"), SIDEBAR("sidebar"), MENU("menu"), SCROLL_BUTTON("scroll_button"),
    USER_BUBBLE("user_bubble"), MESSAGE_INDEX("message_index"), SIDEBAR_FOOTER("sidebar_footer"),
}

/** Store exclusions so older profiles and newly introduced controls inherit the global effects. */
@kotlinx.serialization.Serializable
data class ControlEffects(
    val acrylicExcluded: Set<String> = emptySet(),
    val accentExcluded: Set<String> = emptySet(),
    val opacityExcluded: Set<String> = emptySet(),
) {
    fun usesOpacity(control: InterfaceControl) = control.id !in opacityExcluded

    fun withOpacity(control: InterfaceControl, apply: Boolean) = copy(
        opacityExcluded = if (apply) opacityExcluded - control.id else opacityExcluded + control.id,
    )

    fun usesAcrylic(control: InterfaceControl) = control.id !in acrylicExcluded
    fun usesAccent(control: InterfaceControl) = control.id !in accentExcluded

    fun withAcrylic(control: InterfaceControl, apply: Boolean) = copy(
        acrylicExcluded = if (apply) acrylicExcluded - control.id else acrylicExcluded + control.id,
    )

    fun withAccent(control: InterfaceControl, apply: Boolean) = copy(
        accentExcluded = if (apply) accentExcluded - control.id else accentExcluded + control.id,
    )
}

@kotlinx.serialization.Serializable
internal data class ConversationWallpaper(val fileName: String, val appearance: WallpaperAppearance) {
    fun encode(): String = kotlinx.serialization.json.Json.encodeToString(this)

    companion object {
        fun decode(raw: String?): ConversationWallpaper? = raw?.let {
            runCatching { kotlinx.serialization.json.Json.decodeFromString<ConversationWallpaper>(it) }.getOrNull()
        }
    }
}

internal data class PanelAppearance(
    val floatingGlass: Float,
    val acrylicEnabled: Boolean,
    val opacity: Float,
    val accentEnabled: Boolean,
    val accentOpacity: Float,
    val controlEffects: ControlEffects,
)

/** 持久化的全局配置。 */
@kotlinx.serialization.Serializable
data class StoredSettings(
    val providerId: String = "DEEPSEEK",
    val baseUrl: String = "https://api.deepseek.com",
    val modelId: String = "deepseek-flash",
    val apiKey: String = "",
    val apiProfiles: List<ApiProfile> = emptyList(),
    val activeApiProfileId: String = "legacy",
    val searchApi: ServiceApiConfig = ServiceApiConfig(),
    val filesApi: ServiceApiConfig = ServiceApiConfig(),
    val imageGenApi: ImageGenConfig = ImageGenConfig(),
    /** 第三方声音模型（朗读）配置。 */
    val voiceApi: VoiceApiConfig = VoiceApiConfig(),
    val autoReadAloud: Boolean = false,
    val showImageSkipNotice: Boolean = true,
    val showRetrySkipNotice: Boolean = true,
    /** Include messages from inactive conversation branches in global search. */
    val searchInactiveBranches: Boolean = false,
    val searchReasoning: Boolean = false,
    val readAloudEnabled: Boolean = true,
    val reasoningLevelId: String = "OFF",
    val temperature: Float = 1.0f,
    val topP: Float = 1.0f,
    val maxTokens: Int = 0,
    /** 外观：SYSTEM / LIGHT / DARK。 */
    val themeModeId: String = "SYSTEM",
    /** 2.0 visual recipe: SIMPLE / LIQUID. Older IDs are resolved to Simple by Simple UI. */
    val uiStyleId: String = "SIMPLE",
    /** Composer layout: SIMPLE / CHATGPT. Legacy DeepSeek and Claude IDs resolve to Simple. */
    val inputStyleId: String = "SIMPLE",
    val useSimpleCatIcon: Boolean = true,
    /** 主题色：AccentColor.name，见 ui/theme/Theme.kt。 */
    val accentColorId: String = "BLUE",
    /** 字号倍率。 */
    val fontScale: Float = 1.0f,
    /** 字号是否跟随系统辅助功能设置。 */
    val followSystemFont: Boolean = true,
    /** 思考内容是否自动折叠（关闭则默认展开，需手动收起）。旧键，只用于迁移与降级镜像。 */
    val autoCollapseThinking: Boolean = true,
    /** 思考过程展示策略：总开关 + 生成中 / 生成结束两阶段。 */
    val thinkingDisplay: ThinkingDisplaySettings = ThinkingDisplaySettings(),
    /** 时间感知：每轮在请求尾部注入当前时间上下文（docs/43）。 */
    val timeAwareness: Boolean = true,
    /** 禁止英文内部思考：开启后在系统提示词末尾追加硬性禁令。 */
    val banEnglishThinking: Boolean = false,
    /**
     * 自动压缩触发阈值（占模型窗口的百分比）。
     *
     * 25 = 经济，50 = 平衡；100 不是“窗口用满”，而是“按默认保留 32k 反推阈值”
     * 的哨兵值。阈值越低，保留空间越大，圆环越早变色并触发压缩。
     */
    val autoCompactThresholdPercent: Int = DefaultAutoCompactThresholdSentinel,
    /** 云同步：是否已启用（保存配置即启用）。 */
    val syncEnabled: Boolean = false,
    /** WebDAV 服务器地址，如 `https://dav.jianguoyun.com/dav/`。 */
    val syncBaseUrl: String = "",
    val syncUsername: String = "",
    /** 是否已保存应用密码（密文存在与否；明文永远不在这里）。 */
    val syncHasPassword: Boolean = false,
    /** 同步根目录（服务器上的子目录）。 */
    val syncRootDir: String = "SimpleChat",
    /** 本机设备 id（首次同步生成，退出同步不删）。 */
    val syncDeviceId: String = "",
    /** 设备显示名（默认厂商+型号，用户可改）。 */
    val syncDeviceName: String = "",
    val syncWifiOnly: Boolean = true,
    val syncLastAtMillis: Long = 0L,
    /** 长按输入框开始语音输入（关闭后长按不再触发）。 */
    val holdToTalk: Boolean = true,
    /**
     * 跨对话记忆：发消息时从**其它会话**里检索相关片段，附在当前用户消息前。
     *
     * 只在这条消息明显"想回忆"（提到「之前/上次/记得」等）或实词足够多时才注入，
     * 免得每句「你好」都拖一段历史。
     */
    val crossChatMemory: Boolean = true,
    /** 一次最多参考几个历史会话（1..10）。 */
    val crossChatMemoryLimit: Int = 4,
    /** 新对话默认模式：CREATIVE / ROLEPLAY。 */
    val defaultModeId: String = "CREATIVE",
    /** 界面语言：AppLanguage 的枚举名，见 data/LocaleHelper.kt。 */
    val languageId: String = "SYSTEM",
    /**
     * 协议通道：`AUTO` / `OPENAI` / `ANTHROPIC`。
     *
     * `AUTO` 按端点解析 —— DeepSeek 官方走扩展通道，其余走 OpenAI 兼容（见 `ApiStyle`）。
     */
    val apiStyleId: String = "AUTO",
    /** 用户导入的字体（元数据；字节在 filesDir/fonts）。 */
    val fonts: List<ImportedFont> = emptyList(),
    /** 软件 UI 字体层选中的字体 id；null = 系统字体。 */
    val uiFontId: String? = null,
    /** 用户发言层选中的字体 id；null = 系统字体。 */
    val userFontId: String? = null,
    /** 模型回复层选中的字体 id；null = 系统字体。 */
    val assistantFontId: String? = null,
    /** Per-category type size and color overrides; absent in legacy settings means all inherit defaults. */
    val typography: TypographySettings = TypographySettings(),
    /** 分享图片是否跟随当前外观（主题色、字体、字号、深浅色、壁纸）。 */
    val shareImage: ShareImageSettings = ShareImageSettings(),
    /** 收藏页分组：CONVERSATION / FOLDER。 */
    val favoritesGroupModeId: String = "CONVERSATION",
    /** 收藏页排序：NEWEST / OLDEST / MESSAGE_NEWEST / MESSAGE_OLDEST（docs/47）。 */
    val favoritesSortId: String = "NEWEST",
    /** 用户删掉过的内置预设 id；启动对账时跳过它们（否则"系统预设删不掉"）。 */
    val removedPresetIds: Set<String> = emptySet(),
    /** 聊天背景壁纸：`filesDir/wallpaper/` 下的文件名；null = 不使用。 */
    val wallpaperPath: String? = null,
    /** 壁纸叠在背景色上的不透明度（0..1）。太实会盖住气泡对比度，默认偏淡。 */
    val wallpaperOpacity: Float = 0.35f,
    /**
     * 悬浮控件（输入栏 / 输入面板）的玻璃质感 0..1：一个值同时驱动混色与实时模糊。
     * 0 = 实色，与旧版完全一致，且不创建任何离屏图层（docs/32 §32.3.3）。
     */
    val floatingGlass: Float = 0f,
    val acrylicEnabled: Boolean = false,
    /** 壁纸模糊半径（dp）；0 = 不模糊。 */
    val wallpaperBlur: Float = 0f,
    /** 亮度倍率（1 = 原样）。 */
    val wallpaperBrightness: Float = 1f,
    /** 对比度倍率（1 = 原样）。 */
    val wallpaperContrast: Float = 1f,
    /** 饱和度倍率（1 = 原样，0 = 黑白）。 */
    val wallpaperSaturation: Float = 1f,
    /** 画面横向/纵向位置（0..1，0.5 = 居中）。 */
    val wallpaperOffsetX: Float = 0.5f,
    val wallpaperOffsetY: Float = 0.5f,
    /** 缩放倍率（1 = 适配后原尺寸）。 */
    val wallpaperScale: Float = 1f,
    /** 额外压暗（0..1，叠一层黑色）。 */
    val wallpaperDim: Float = 0f,
    /** 适配方式：COVER / FILL / CENTER / STRETCH。 */
    val wallpaperFit: String = "COVER",
    /** 水平翻转。 */
    val wallpaperFlipH: Boolean = false,
    /** 自定义截取位置：开启后可在预览上拖动选择显示区域。 */
    val wallpaperCustomCrop: Boolean = false,
    /** 壁纸设置页的毛玻璃面板圆角（dp）。 */
    val wallpaperPanelRadius: Float = 18f,
    /**
     * 界面底色不透明度（0..1，越大越实）。
     *
     * 默认 1 = 实色。透明是用户主动调低后才启用的效果，不随更新默认打开。
     */
    val wallpaperPanelAlpha: Float = DefaultPanelOpacity,
    val controlEffects: ControlEffects = ControlEffects(),
    val panelAccentEnabled: Boolean = false,
    val panelAccentOpacity: Float = 0.12f,
    /**
     * 智能搜索（联网搜索）开关。
     *
     * 默认**关**：搜索会让这一轮变慢、变贵，而长文创作绝大多数轮次用不上。
     * 与官方 Chat Demo 的默认值一致。
     */
    val webSearch: Boolean = false,
    val webSearchWriteId: String? = null,
    /**
     * 地区（用于「时间地点提醒」里的地点那一项），自由文本，留空则不填。
     *
     * 不做省/市二级联动：那套 13KB 的数据与三级选择器，收益远小于维护成本，
     * 而提醒里这一项本来就只是给模型一个「用户在哪儿」的粗略印象。
     */
    val locationRegion: String = "",
    /**
     * 朗读音色。
     *
     * - [ttsVoiceName]：系统 TTS 引擎里的 `Voice.name`（机器标识，用来精确选中）。
     *   空串 = 跟随系统默认（按界面语言挑一个本地音色）。
     * - [ttsVoiceLabel]：选中时给用户看的名字（地区 + 是否联网）。**单独存一份**，
     *   因为音色名是 `zh-cn-x-ccc-local` 这种机器 ID，界面不可能现算，而每次进设置页
     *   都去初始化一次 TTS 引擎只为显示一个名字也不划算。
     */
    val ttsVoiceName: String = "",
    val ttsVoiceLabel: String = "",

    /**
     * 当前端点 `/models` 拉回来的模型 id（[ModelIdList] 编解码）。
     *
     * 存下来而不是只放内存：拉取动作发生在「测试连接」或对话面板的刷新里，
     * 而用户随后进设置页选模型可能已经过了一次重启 —— 列表一丢，选择器就只剩
     * 内置能力表（自定义端点干脆是空的），于是"能拉到模型，却选不到模型"。
     * 端点（服务商 / Base URL）一换就清空，见 [SettingsStore.setProvider]。
     */
    val modelIds: List<String> = emptyList(),
    val modelContextWindows: Map<String, Int> = emptyMap(),
    val modelMetadata: Map<String, RemoteModelMetadata> = emptyMap(),
    val modelOverrides: Map<String, ModelCapabilityOverride> = emptyMap(),
    val onboardingComplete: Boolean = false,
    val loadingWords: List<String> = emptyList(),
    val loadingWordsUseThemeColor: Boolean = true,

) {
    val hasKey: Boolean get() = apiKey.isNotBlank()

    /**
     * 这一套配置**实际走的是不是扩展通道**（联网搜索等能力的唯一前提）。
     *
     * 判据与请求时用的是同一个 [`ApiStyle.resolve`]：配置档位 + 端点共同决定。
     * 用在设置页与输入面板上"要不要显示联网搜索" —— 只有扩展通道有
     * `deepseek_web_search` 这个工具，OpenAI 兼容通道没有对应入口，
     * 那就别把一个打开了也没用的开关摆在用户面前。
     */
    val resolvedApiStyle: ApiStyle
        get() = ApiStyle.resolve(
            kind = runCatching { ProviderKind.valueOf(providerId) }.getOrDefault(ProviderKind.DEEPSEEK),
            configuredId = apiStyleId,
            baseUrl = baseUrl,
        )

    /** 当前通道是否支持联网搜索。 */
    val officialFlash: Boolean get() = com.simplechat.core.officialFlash(baseUrl, modelId)
    val hasConfiguredSearchApi: Boolean get() = com.simplechat.core.searchApiConfigured(
        searchApi.enabled,
        searchApi.reuseChatKey,
        apiKey.isNotBlank(),
        searchApi.apiKeyEncrypted.isNotBlank(),
        baseUrl,
        searchApi.baseUrl,
        searchApi.searchPath,
    )
    val supportsWebSearch: Boolean get() = hasConfiguredSearchApi || officialFlash ||
        com.simplechat.app.net.usesAutomaticOpenAiSearch(modelId, resolvedApiStyle) ||
        com.simplechat.app.net.supportsOpenAiSearchTool(baseUrl, modelId, resolvedApiStyle)
    val supportsFileReferences: Boolean get() = !isOfficialDeepSeekEndpoint(baseUrl) || officialFlash
    val useRemoteFiles: Boolean get() = filesApi.enabled && supportsFileReferences
}
