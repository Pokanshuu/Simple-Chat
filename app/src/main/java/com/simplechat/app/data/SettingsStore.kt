package com.simplechat.app.data

import android.content.Context
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.effectiveModelId
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.RemoteModelMetadata
import com.simplechat.app.net.ProviderKind

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "simplechat_settings",
)

/** 语言档位（[AppLanguage] 的枚举名）。抽到文件级，供 [readStoredLanguageSync] 共用。 */
private val LANGUAGE_KEY = stringPreferencesKey("language_id")

@Serializable
private data class ProfilePatchDto(
    val key: String,
    val kind: String,
    val value: JsonElement? = null,
)

@Serializable
private data class ProfilePlanDto(val patches: List<ProfilePatchDto> = emptyList())

@Serializable
private data class ConfigPlanDto(
    val patches: List<ProfilePatchDto> = emptyList(),
    val error: String? = null,
)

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

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    fun encode(ids: List<String>): String =
        NativeCore.settingsModelIdsEncode(json.encodeToString(ids))

    fun decode(raw: String?): List<String> =
        runCatching { json.decodeFromString<List<String>>(NativeCore.settingsModelIdsDecode(raw.orEmpty())) }
            .getOrDefault(emptyList())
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
    USER_BUBBLE("user_bubble"), MESSAGE_INDEX("message_index"),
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
    val officialFlash: Boolean get() = isOfficialDeepSeekEndpoint(baseUrl) && effectiveModelId(baseUrl, modelId) == DEEPSEEK_FLASH
    val hasConfiguredSearchApi: Boolean get() = searchApi.enabled &&
        (if (searchApi.reuseChatKey) apiKey.isNotBlank() else searchApi.apiKeyEncrypted.isNotBlank()) &&
        runCatching { searchApi.endpoint(baseUrl, searchApi.searchPath) }.isSuccess
    val supportsWebSearch: Boolean get() = hasConfiguredSearchApi || officialFlash ||
        com.simplechat.app.net.usesAutomaticOpenAiSearch(modelId, resolvedApiStyle) ||
        com.simplechat.app.net.supportsOpenAiSearchTool(baseUrl, modelId, resolvedApiStyle)
    val supportsFileReferences: Boolean get() = !isOfficialDeepSeekEndpoint(baseUrl) || officialFlash
    val useRemoteFiles: Boolean get() = filesApi.enabled && supportsFileReferences
}

/**
 * 配置存储（DataStore Preferences）。
 *
 * **API Key 不落明文**：加解密走 [SecretBox]（Android Keystore 里的
 * 不可导出 AES-256 密钥 + AES-GCM），DataStore 里只存密文。
 * 密钥随应用卸载 / 清除数据一起消失，届时解不开只会当"未设置"处理，
 * 不会崩，也不会把密文当 Key 发出去。
 */
class SettingsStore(
    private val context: Context,
    private val preferences: DataStore<Preferences> = context.settingsDataStore,
) {

    val flow: Flow<StoredSettings> = preferences.data.map { prefs ->
        val payload = buildJsonObject {
            put("prefs", prefs.toRustPrefsJson())
            put("decryptedApiKey", readApiKey(prefs))
            put("legacyProfileName", legacyProfileName(prefs))
            put("minPanelOpacity", dev.simpleui.android.LiquidSettings.MinPanelOpacity)
        }
        val decoded = NativeCore.settingsDecode(payload.toString())
            ?: throw IllegalStateException("Native settings decode returned null")
        apiProfileJson.decodeFromString<StoredSettings>(decoded)
    }

    /**
     * Only marshals the DataStore map. The read schema, defaults, clamping,
     * legacy migrations and nested-config fallbacks live in Rust
     * (`chat_ui::settings_decode`); SecretBox decryption and Android resource
     * localization stay on this side.
     */
    private fun Preferences.toRustPrefsJson(): JsonObject = buildJsonObject {
        asMap().forEach { (key, value) ->
            when (value) {
                is Set<*> -> put(key.name, JsonArray(value.map { JsonPrimitive(it.toString()) }))
                is Boolean -> put(key.name, JsonPrimitive(value))
                is Int -> put(key.name, JsonPrimitive(value))
                is Long -> put(key.name, JsonPrimitive(value))
                is Float -> put(key.name, JsonPrimitive(value))
                is String -> put(key.name, JsonPrimitive(value))
                else -> Unit
            }
        }
    }

    private fun legacyProfileName(prefs: Preferences): String {
        val provider = ProviderKind.entries.firstOrNull { it.name == prefs[Keys.PROVIDER] }
            ?: ProviderKind.DEEPSEEK
        return provider.displayName
    }

    /** SecretBox stays a Kotlin/Android boundary; Rust only sees the ciphertext. */
    private fun encryptedLegacyKey(prefs: Preferences): String? {
        val legacy = prefs[Keys.API_KEY]
        if (!legacy.isNullOrBlank() && prefs[Keys.API_KEY_ENC] == null) {
            return SecretBox.encrypt(legacy)
                ?: throw AppTextException(com.simplechat.app.R.string.api_profile_save_failed)
        }
        return null
    }

    private fun profilePlanPayload(op: String, prefs: Preferences, extras: JsonObject): String =
        buildJsonObject {
            put("op", op)
            put("prefs", prefs.toRustPrefsJson())
            put("legacyProfileName", legacyProfileName(prefs))
            encryptedLegacyKey(prefs)?.let { put("encryptedLegacyKey", it) }
            put("nowMillis", System.currentTimeMillis())
            extras.forEach { (key, value) -> put(key, value) }
        }.toString()

    /** Apply a Rust-planned profile transaction to the DataStore edit buffer. */
    private fun applyProfilePlan(op: String, prefs: MutablePreferences, extras: JsonObject = JsonObject(emptyMap())): Boolean {
        val raw = NativeCore.settingsProfilesPlan(profilePlanPayload(op, prefs, extras)) ?: return false
        val plan = apiProfileJson.decodeFromString(ProfilePlanDto.serializer(), raw)
        plan.patches.forEach { patch -> applyPatch(prefs, patch) }
        return true
    }

    private fun applyConnectionPlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
        val raw = NativeCore.settingsConnectionPlan(profilePlanPayload(op, prefs, extras)) ?: return false
        val plan = apiProfileJson.decodeFromString(ProfilePlanDto.serializer(), raw)
        plan.patches.forEach { patch -> applyPatch(prefs, patch) }
        return true
    }

    private fun applyAppearancePlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
        val payload = buildJsonObject {
            put("op", op)
            put("prefs", prefs.toRustPrefsJson())
            extras.forEach { (key, value) -> put(key, value) }
        }.toString()
        val raw = NativeCore.settingsAppearancePlan(payload) ?: return false
        val plan = apiProfileJson.decodeFromString(ProfilePlanDto.serializer(), raw)
        plan.patches.forEach { patch -> applyPatch(prefs, patch) }
        return true
    }

    private suspend fun setAppearance(op: String, extras: JsonObject = JsonObject(emptyMap())) {
        preferences.edit { prefs ->
            check(applyAppearancePlan(op, prefs, extras)) { "Appearance settings update rejected: $op" }
        }
    }

    private fun applyThemePlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
        val payload = buildJsonObject {
            put("op", op)
            put("prefs", prefs.toRustPrefsJson())
            extras.forEach { (key, value) -> put(key, value) }
        }.toString()
        val raw = NativeCore.settingsThemePlan(payload) ?: return false
        val plan = apiProfileJson.decodeFromString(ProfilePlanDto.serializer(), raw)
        plan.patches.forEach { patch -> applyPatch(prefs, patch) }
        return true
    }

    private fun applyBehaviorPlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
        val payload = buildJsonObject {
            put("op", op)
            put("prefs", prefs.toRustPrefsJson())
            extras.forEach { (key, value) -> put(key, value) }
        }.toString()
        val raw = NativeCore.settingsBehaviorPlan(payload) ?: return false
        val plan = apiProfileJson.decodeFromString(ProfilePlanDto.serializer(), raw)
        plan.patches.forEach { patch -> applyPatch(prefs, patch) }
        return true
    }

    private suspend fun setBehavior(op: String, extras: JsonObject = JsonObject(emptyMap())) {
        preferences.edit { prefs ->
            check(applyBehaviorPlan(op, prefs, extras)) { "Behavior settings update rejected: $op" }
        }
    }

    private fun applyConfigPlan(op: String, prefs: MutablePreferences, extras: JsonObject): String {
        val payload = buildJsonObject {
            put("op", op)
            put("prefs", prefs.toRustPrefsJson())
            extras.forEach { (key, value) -> put(key, value) }
        }.toString()
        val raw = NativeCore.settingsConfigPlan(payload) ?: return "rejected"
        val plan = apiProfileJson.decodeFromString(ConfigPlanDto.serializer(), raw)
        plan.error?.let { return it }
        plan.patches.forEach { patch -> applyPatch(prefs, patch) }
        return ""
    }

    private suspend fun setConfig(op: String, extras: JsonObject = JsonObject(emptyMap())) {
        preferences.edit { prefs ->
            val error = applyConfigPlan(op, prefs, extras)
            if (error.isNotEmpty()) {
                throw settingsConfigError(error)
            }
        }
    }

    private fun settingsConfigError(code: String): RuntimeException = when (code) {
        "noModel" -> AppTextException(com.simplechat.app.R.string.error_no_model)
        else -> IllegalArgumentException("Invalid settings configuration: $code")
    }

    private fun applyPatch(prefs: MutablePreferences, patch: ProfilePatchDto) {
        val value = patch.value
        val remove = value == null || value is JsonNull
        when (patch.kind) {
            "string" -> {
                val key = stringPreferencesKey(patch.key)
                if (remove) prefs.remove(key) else prefs[key] = value.jsonPrimitive.content
            }
            "bool" -> {
                val key = booleanPreferencesKey(patch.key)
                if (remove) prefs.remove(key) else prefs[key] = value.jsonPrimitive.boolean
            }
            "int" -> {
                val key = intPreferencesKey(patch.key)
                if (remove) prefs.remove(key) else prefs[key] = value.jsonPrimitive.int
            }
            "float" -> {
                val key = floatPreferencesKey(patch.key)
                if (remove) prefs.remove(key) else prefs[key] = value.jsonPrimitive.float
            }
            "long" -> {
                val key = longPreferencesKey(patch.key)
                if (remove) prefs.remove(key) else prefs[key] = value.jsonPrimitive.long
            }
            "stringSet" -> {
                val key = stringSetPreferencesKey(patch.key)
                if (remove) prefs.remove(key) else prefs[key] = value.jsonArray.map { it.jsonPrimitive.content }.toSet()
            }
            else -> error("Unknown settings profile patch kind: ${patch.kind}")
        }
    }

    private fun profileGet(id: String, prefs: Preferences): ApiProfile? {
        val payload = buildJsonObject {
            put("prefs", prefs.toRustPrefsJson())
            put("legacyProfileName", legacyProfileName(prefs))
            put("id", id)
        }.toString()
        val raw = NativeCore.settingsProfileGet(payload) ?: return null
        return apiProfileJson.decodeFromString(ApiProfile.serializer(), raw)
    }

    suspend fun setProvider(providerId: String, baseUrl: String, modelId: String) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("providerId", providerId)
                put("baseUrl", baseUrl)
                put("modelId", modelId)
            }
            check(applyConnectionPlan("setProvider", prefs, extras)) { "Connection settings update was rejected" }
        }
    }

    suspend fun setBaseUrl(baseUrl: String) {
        preferences.edit { prefs ->
            check(applyConnectionPlan("setBaseUrl", prefs, buildJsonObject { put("baseUrl", baseUrl) })) {
                "Connection settings update was rejected"
            }
        }
    }

    suspend fun setModel(modelId: String, expectedProfileId: String? = null) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("modelId", modelId)
                expectedProfileId?.let { put("expectedProfileId", it) }
            }
            check(applyConnectionPlan("setModel", prefs, extras)) { "Connection settings update was rejected" }
        }
    }

    suspend fun setApiKey(apiKey: String) {
        // 清洗在**入口**做一次：粘贴带进来的换行/空格是 OkHttp 报
        // `Unexpected char 0x0a in Authorization value` 的头号原因
        // （见 ApiKey 的说明）。非 ASCII 不在这里静默丢弃，交给界面拦。
        val normalized = ApiKey.normalize(apiKey)
        val encrypted = if (normalized.isEmpty()) null else {
            SecretBox.encrypt(normalized)
                ?: throw AppTextException(com.simplechat.app.R.string.api_profile_save_failed)
        }
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("apiKey", apiKey)
                encrypted?.let { put("encryptedApiKey", it) }
            }
            check(applyConnectionPlan("setApiKey", prefs, extras)) { "API key update was rejected" }
        }
    }

    /**
     * 把 v1.7 之前留下的**明文** Key 就地加密（一次性）。
     *
     * 启动时调用一次即可。老版本直接把 Key 写在 `api_key` 里，
     * 升级后那份明文必须尽快消失，否则"加密存储"只是新数据的待遇。
     */
    suspend fun migrateLegacyApiKey() {
        preferences.edit { prefs ->
            encryptedLegacyKey(prefs)?.let { prefs[Keys.API_KEY_ENC] = it }
            prefs.remove(Keys.API_KEY)
        }
    }

    suspend fun setReasoningLevel(levelId: String, expectedProfileId: String? = null) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("levelId", levelId)
                expectedProfileId?.let { put("expectedProfileId", it) }
            }
            check(applyConnectionPlan("setReasoningLevel", prefs, extras)) { "Connection settings update was rejected" }
        }
    }

    suspend fun setTemperature(value: Float, expectedProfileId: String? = null) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("valueFloat", value)
                expectedProfileId?.let { put("expectedProfileId", it) }
            }
            check(applyConnectionPlan("setTemperature", prefs, extras)) { "Connection settings update was rejected" }
        }
    }

    suspend fun setTopP(value: Float, expectedProfileId: String? = null) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("valueFloat", value)
                expectedProfileId?.let { put("expectedProfileId", it) }
            }
            check(applyConnectionPlan("setTopP", prefs, extras)) { "Connection settings update was rejected" }
        }
    }

    suspend fun setMaxTokens(value: Int, expectedProfileId: String? = null) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("valueInt", value)
                expectedProfileId?.let { put("expectedProfileId", it) }
            }
            check(applyConnectionPlan("setMaxTokens", prefs, extras)) { "Connection settings update was rejected" }
        }
    }

    suspend fun setThemeMode(modeId: String) {
        setAppearance("setThemeMode", buildJsonObject { put("value", modeId) })
    }

    suspend fun setUiStyle(styleId: String) {
        setAppearance("setUiStyle", buildJsonObject { put("value", styleId) })
    }

    suspend fun setInputStyle(styleId: String) {
        setAppearance("setInputStyle", buildJsonObject { put("value", styleId) })
    }

    suspend fun setUseSimpleCatIcon(enabled: Boolean) {
        setAppearance("setUseSimpleCatIcon", buildJsonObject { put("value", enabled) })
    }

    suspend fun setAccentColor(colorId: String) {
        setAppearance("setAccentColor", buildJsonObject { put("value", colorId) })
    }

    suspend fun setOnboardingComplete() {
        setAppearance("setOnboardingComplete")
    }

    suspend fun setFontScale(scale: Float) {
        setAppearance("setFontScale", buildJsonObject { put("value", scale) })
    }

    suspend fun setShareImageSettings(settings: ShareImageSettings) {
        setAppearance(
            "setShareImageSettings",
            buildJsonObject {
                put("value", apiProfileJson.encodeToJsonElement(ShareImageSettings.serializer(), settings))
            },
        )
    }

    suspend fun setFavoritesGroupMode(modeId: String) {
        setAppearance("setFavoritesGroupMode", buildJsonObject { put("value", modeId) })
    }

    suspend fun setFavoritesSort(sortId: String) {
        setAppearance("setFavoritesSort", buildJsonObject { put("value", sortId) })
    }

    /**
     * 记住"用户删掉了哪个内置预设"，否则每次启动的对账会把它当成"缺了"再插回来。
     *
     * 只存 id（内置预设 id 是代码里的短标识，不含分隔符）；用逗号拼起来，
     * 数量级永远是个位数，不值得为它开一张表或走 JSON。
     */
    suspend fun markPresetRemoved(presetId: String) {
        setBehavior("markPresetRemoved", buildJsonObject { put("presetId", presetId) })
    }

    suspend fun setFollowSystemFont(follow: Boolean) {
        setAppearance("setFollowSystemFont", buildJsonObject { put("value", follow) })
    }

    private fun readLoadingWords(prefs: Preferences): List<String> =
        prefs[Keys.LOADING_WORDS]?.let { raw ->
            runCatching { apiProfileJson.decodeFromString<List<String>>(raw) }.getOrNull()
        }.orEmpty().filter(String::isNotBlank).distinct()

    internal suspend fun editLoadingWords(update: (List<String>) -> List<String>) {
        preferences.edit { prefs ->
            val words = update(readLoadingWords(prefs))
            if (words.isEmpty()) prefs.remove(Keys.LOADING_WORDS)
            else prefs[Keys.LOADING_WORDS] = apiProfileJson.encodeToString(words)
        }
    }

    internal suspend fun setLoadingWordsUseThemeColor(enabled: Boolean) {
        setBehavior("setLoadingWordsUseThemeColor", buildJsonObject { put("value", enabled) })
    }

    suspend fun setAutoCollapseThinking(enabled: Boolean) {
        // 旧入口：等价于"生成结束是否折叠"这一半策略，保留给旧调用方。
        setBehavior("setAutoCollapseThinking", buildJsonObject { put("value", enabled) })
    }

    /**
     * 写入思考展示策略，并把旧键镜像成"结束后是否折叠"。
     *
     * 镜像让用户降级回旧版本时，至少这一半行为仍然合理；新版本读取时新键优先。
     */
    suspend fun setThinkingDisplay(settings: ThinkingDisplaySettings) {
        setBehavior(
            "setThinkingDisplay",
            buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(ThinkingDisplaySettings.serializer(), settings)) },
        )
    }

    /** 时间感知开关（docs/43 §53.13）。 */
    suspend fun setTimeAwareness(enabled: Boolean) {
        setBehavior("setTimeAwareness", buildJsonObject { put("value", enabled) })
    }

    /** 禁止英文思考开关。 */
    suspend fun setBanEnglishThinking(enabled: Boolean) {
        setBehavior("setBanEnglishThinking", buildJsonObject { put("value", enabled) })
    }

    /** 自动压缩阈值：25 / 50 / 默认 32k 是三个阻尼点，中间值允许用户自定义。 */
    suspend fun setAutoCompactThresholdPercent(percent: Int) {
        setBehavior("setAutoCompactThresholdPercent", buildJsonObject { put("value", percent) })
    }

    // ── 云同步配置（docs/40 §50.8.5）──────────────────────

    suspend fun setSyncBaseUrl(url: String) {
        setConfig("setSyncBaseUrl", buildJsonObject { put("value", url) })
    }

    suspend fun setSyncUsername(username: String) {
        setConfig("setSyncUsername", buildJsonObject { put("value", username) })
    }

    /**
     * 保存应用密码（只存密文）。
     *
     * 空串 = 清除已保存的密码。加密失败时**抛错**而不是回落明文 ——
     * 同步凭据明文落盘比"同步失败"严重得多。
     */
    suspend fun setSyncPassword(password: String) {
        val trimmed = password.trim()
        if (trimmed.isEmpty()) {
            preferences.edit { it.remove(Keys.SYNC_PASSWORD_ENC) }
            return
        }
        val encrypted = SecretBox.encrypt(trimmed)
            ?: throw AppTextException(com.simplechat.app.R.string.sync_save_failed)
        preferences.edit { it[Keys.SYNC_PASSWORD_ENC] = encrypted }
    }

    /** 读回应用密码明文（仅供同步网络层使用，不写日志、不进备份）。 */
    suspend fun readSyncPassword(): String {
        val encrypted = preferences.data.first()[Keys.SYNC_PASSWORD_ENC] ?: return ""
        return runCatching { SecretBox.decrypt(encrypted) }.getOrDefault("")
    }

    suspend fun setSyncRootDir(dir: String) {
        setConfig("setSyncRootDir", buildJsonObject { put("value", dir) })
    }

    suspend fun setSyncWifiOnly(enabled: Boolean) {
        setConfig("setSyncWifiOnly", buildJsonObject { put("value", enabled) })
    }

    suspend fun setSyncEnabled(enabled: Boolean) {
        setConfig("setSyncEnabled", buildJsonObject { put("value", enabled) })
    }

    suspend fun setSyncLastAt(millis: Long) {
        setConfig("setSyncLastAt", buildJsonObject { put("value", millis) })
    }

    /** 首次同步时生成并记住设备身份；[defaultName] 一般是「厂商 型号」。 */
    suspend fun ensureSyncDevice(defaultName: String): Pair<String, String> {
        val snapshot = preferences.data.first()
        val existingId = snapshot[Keys.SYNC_DEVICE_ID]
        val existingName = snapshot[Keys.SYNC_DEVICE_NAME]
        if (!existingId.isNullOrBlank()) {
            return existingId to (existingName?.takeIf { it.isNotBlank() } ?: defaultName)
        }
        val id = java.util.UUID.randomUUID().toString()
        val name = existingName?.takeIf { it.isNotBlank() } ?: defaultName
        preferences.edit {
            it[Keys.SYNC_DEVICE_ID] = id
            it[Keys.SYNC_DEVICE_NAME] = name
        }
        return id to name
    }

    suspend fun setSyncDeviceName(name: String) {
        setConfig("setSyncDeviceName", buildJsonObject { put("value", name) })
    }

    /**
     * 退出同步：清除账号、密码与启用标记；**保留设备 id**，也**不删本地聊天数据**。
     * 同步状态文件由协调器清空。
     */
    suspend fun clearSyncConfig() {
        setConfig("clearSyncConfig")
    }

    suspend fun setHoldToTalk(enabled: Boolean) {
        setBehavior("setHoldToTalk", buildJsonObject { put("value", enabled) })
    }

    suspend fun setCrossChatMemory(enabled: Boolean) {
        setBehavior("setCrossChatMemory", buildJsonObject { put("value", enabled) })
    }

    suspend fun setCrossChatMemoryLimit(limit: Int) {
        setBehavior("setCrossChatMemoryLimit", buildJsonObject { put("value", limit) })
    }

    suspend fun setDefaultMode(modeId: String) {
        setBehavior("setDefaultMode", buildJsonObject { put("value", modeId) })
    }

    suspend fun setLanguage(languageId: String) {
        setBehavior("setLanguage", buildJsonObject { put("value", languageId) })
    }

    suspend fun setApiStyle(styleId: String) {
        preferences.edit { prefs ->
            check(applyConnectionPlan("setApiStyle", prefs, buildJsonObject { put("styleId", styleId) })) {
                "Connection settings update was rejected"
            }
        }
    }

    suspend fun setWebSearch(enabled: Boolean, profileId: String, writeId: String) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("enabled", enabled)
                put("expectedProfileId", profileId)
                put("writeId", writeId)
            }
            check(applyConnectionPlan("setWebSearch", prefs, extras)) { "Connection settings update was rejected" }
        }
    }

    suspend fun setImageGenApi(config: ImageGenConfig) {
        setConfig(
            "setImageGenApi",
            buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(ImageGenConfig.serializer(), config)) },
        )
    }

    /** 第三方声音模型配置。 */
    suspend fun setVoiceApi(config: VoiceApiConfig) {
        setConfig(
            "setVoiceApi",
            buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(VoiceApiConfig.serializer(), config)) },
        )
    }

    /** 保存导入的字体列表（只存元数据，字节在 filesDir/fonts）。 */
    suspend fun setFonts(fonts: List<ImportedFont>) {
        setAppearance(
            "setFonts",
            buildJsonObject {
                put(
                    "value",
                    JsonArray(fonts.map { apiProfileJson.encodeToJsonElement(ImportedFont.serializer(), it) }),
                )
            },
        )
    }

    /** Append an imported font without racing another editor operation. */
    suspend fun addImportedFont(font: ImportedFont) {
        setAppearance(
            "addImportedFont",
            buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(ImportedFont.serializer(), font)) },
        )
    }

    /** Remove the registry entry and clear selections that refer to it atomically. */
    suspend fun removeImportedFont(id: String) {
        if (id.isBlank()) return
        setAppearance("removeImportedFont", buildJsonObject { put("id", id) })
    }

    /** 设置某一层用哪个字体；`null` 表示回到系统字体。 */
    suspend fun setFontSlot(slot: FontSlot, fontId: String?) {
        val extras = buildJsonObject {
            put("slot", slot.name)
            fontId?.let { put("fontId", it) }
        }
        setAppearance("setFontSlot", extras)
    }

    suspend fun setServiceApi(files: Boolean, config: ServiceApiConfig) {
        config.endpoint("https://api.deepseek.com", if (files) config.filesPath else config.searchPath)
        if (!files) config.endpoint("https://api.deepseek.com", config.fetchPath)
        require(config.count in 1..50)
        require(config.longTextChars in 4_000..1_000_000)
        require(config.purpose in listOf("user_data", "text_recognition", "rich_layout_recognition"))
        preferences.edit { it[if (files) Keys.FILES_API else Keys.SEARCH_API] = apiProfileJson.encodeToString(config) }
    }

    fun encryptServiceKey(key: String): String {
        val normalized = ApiKey.normalize(key)
        if (!ApiKey.isHeaderSafe(normalized)) throw AppTextException(com.simplechat.app.R.string.error_api_key_chars)
        return SecretBox.encrypt(normalized)
            ?: throw AppTextException(com.simplechat.app.R.string.api_profile_save_failed)
    }

    suspend fun setLocationRegion(region: String) {
        // 存**洗过**的值：逗号会把时间地点提醒的五个字段挤成六段（见 normalizeRegion）
        setConfig("setLocationRegion", buildJsonObject { put("value", region) })
    }

    /** 提交同一次主题编辑，避免聊天页看到新壁纸和旧面板参数的混合状态。 */
    internal suspend fun saveCustomTheme(
        wallpaperPath: String?,
        wallpaper: WallpaperAppearance,
        panels: PanelAppearance,
        resetWallpaperPlacement: Boolean,
        typographyDraft: TypographyDraft? = null,
    ) {
        val extras = buildJsonObject {
            if (wallpaperPath == null) put("wallpaperPath", JsonNull)
            else put("wallpaperPath", wallpaperPath)
            put("wallpaper", buildJsonObject {
                put("opacity", wallpaper.opacity)
                put("blur", wallpaper.blur)
                put("brightness", wallpaper.brightness)
                put("contrast", wallpaper.contrast)
                put("saturation", wallpaper.saturation)
                put("dim", wallpaper.dim)
                put("flipH", wallpaper.flipH)
            })
            put("panels", buildJsonObject {
                put("floatingGlass", panels.floatingGlass)
                put("acrylicEnabled", panels.acrylicEnabled)
                put("opacity", panels.opacity)
                put("accentEnabled", panels.accentEnabled)
                put("accentOpacity", panels.accentOpacity)
                put("controlEffects", buildJsonObject {
                    put("acrylicExcluded", JsonArray(panels.controlEffects.acrylicExcluded.map { JsonPrimitive(it) }))
                    put("accentExcluded", JsonArray(panels.controlEffects.accentExcluded.map { JsonPrimitive(it) }))
                    put("opacityExcluded", JsonArray(panels.controlEffects.opacityExcluded.map { JsonPrimitive(it) }))
                })
            })
            put("resetWallpaperPlacement", resetWallpaperPlacement)
            typographyDraft?.let { put("typographyDraft", typographyPayload(it)) }
        }
        preferences.edit { prefs ->
            check(applyThemePlan("saveCustomTheme", prefs, extras)) { "Theme settings update rejected" }
        }
    }

    /** Save the global font preferences, font selections and text overrides in one update. */
    suspend fun saveTypographySettings(draft: TypographyDraft) {
        preferences.edit { prefs ->
            check(applyThemePlan("saveTypographySettings", prefs, buildJsonObject { put("draft", typographyPayload(draft)) })) {
                "Typography settings update rejected"
            }
        }
    }

    private fun typographyPayload(draft: TypographyDraft): JsonObject = buildJsonObject {
        put("fontScale", draft.fontScale)
        put("followSystemFont", draft.followSystemFont)
        if (draft.uiFontId == null) put("uiFontId", JsonNull) else put("uiFontId", draft.uiFontId)
        if (draft.userFontId == null) put("userFontId", JsonNull) else put("userFontId", draft.userFontId)
        if (draft.assistantFontId == null) put("assistantFontId", JsonNull) else put("assistantFontId", draft.assistantFontId)
        put("typography", apiProfileJson.encodeToJsonElement(TypographySettings.serializer(), draft.typography))
    }

    /** 自定义截取位置开关。 */
    suspend fun setWallpaperCustomCrop(enabled: Boolean) {
        setAppearance("setWallpaperCustomCrop", buildJsonObject { put("value", enabled) })
    }

    /** 拖动预览时更新截取位置（0..1）。 */
    suspend fun setWallpaperOffset(x: Float, y: Float) {
        setAppearance("setWallpaperOffset", buildJsonObject { put("x", x); put("y", y) })
    }

    /** 朗读音色：名字用来精确选中，标签用来在设置页显示（见 [StoredSettings.ttsVoiceName]）。 */
    suspend fun setTtsVoice(name: String, label: String) {
        setBehavior("setTtsVoice", buildJsonObject { put("name", name); put("label", label) })
    }



    /** Seed the registry without mistaking the automatic default profile for a legacy setup. */
    suspend fun migrateApiProfiles() {
        preferences.edit { prefs ->
            val hasExistingSettings = prefs.hasSettingsBeyondProfileSeed()
            val onboardingComplete = prefs[Keys.ONBOARDING_COMPLETE]
            // Build 36 could mark a seed-only install complete on its second launch.
            prefs[Keys.ONBOARDING_COMPLETE] = (onboardingComplete ?: true) && hasExistingSettings
            check(applyProfilePlan("ensure", prefs)) { "Settings profile migration was rejected" }
        }
    }

    private fun Preferences.hasSettingsBeyondProfileSeed(): Boolean = asMap().keys.any {
        it != Keys.PROFILES && it != Keys.ACTIVE_PROFILE && it != Keys.ONBOARDING_COMPLETE
    }

    suspend fun muteRetrySkipNotice() {
        setBehavior("muteRetrySkipNotice")
    }

    suspend fun setShowImageSkipNotice(enabled: Boolean) {
        setBehavior("setShowImageSkipNotice", buildJsonObject { put("value", enabled) })
    }

    suspend fun setSearchInactiveBranches(enabled: Boolean) {
        setBehavior("setSearchInactiveBranches", buildJsonObject { put("value", enabled) })
    }

    suspend fun setSearchReasoning(enabled: Boolean) {
        setBehavior("setSearchReasoning", buildJsonObject { put("value", enabled) })
    }

    suspend fun setReadAloudEnabled(enabled: Boolean) {
        setBehavior("setReadAloudEnabled", buildJsonObject { put("value", enabled) })
    }

    suspend fun setAutoReadAloud(enabled: Boolean) {
        setBehavior("setAutoReadAloud", buildJsonObject { put("value", enabled) })
    }

    /** Update a profile without selecting it or changing its recency. */
    internal suspend fun updateApiProfile(id: String, transform: (ApiProfile) -> ApiProfile) {
        preferences.edit { prefs ->
            if (prefs[Keys.PROFILES] == null && id != "legacy") return@edit
            check(applyProfilePlan("ensure", prefs)) { "Settings profile migration was rejected" }
            val current = profileGet(id, prefs) ?: return@edit
            val updated = transform(current)
            val extras = buildJsonObject {
                put("id", id)
                put("updatedProfile", apiProfileJson.encodeToJsonElement(ApiProfile.serializer(), updated))
            }
            if (!applyProfilePlan("update", prefs, extras)) {
                throw IllegalArgumentException("Cannot change a profile ID")
            }
        }
    }

    internal suspend fun readApiKeyForProfile(id: String): String {
        val prefs = preferences.data.first()
        if (prefs[Keys.PROFILES] == null) return if (id == "legacy") readApiKey(prefs) else ""
        val profile = profileGet(id, prefs) ?: return ""
        return profile.apiKeyEncrypted.takeIf { it.isNotBlank() }?.let(SecretBox::decrypt).orEmpty()
    }

    suspend fun selectApiProfile(id: String) {
        preferences.edit { prefs ->
            check(applyProfilePlan("select", prefs, buildJsonObject { put("id", id) })) {
                "Settings profile selection was rejected"
            }
        }
    }

    /** Provider picker recalls the last used profile for that provider, including its own key. */
    suspend fun selectProvider(provider: ProviderKind) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("providerId", provider.name)
                put("providerName", provider.displayName)
                put("providerBaseUrl", provider.defaultBaseUrl)
                put("providerDefaultModel", provider.defaultModel)
                put("newProfileId", java.util.UUID.randomUUID().toString())
            }
            check(applyProfilePlan("selectProvider", prefs, extras)) {
                "Settings provider selection was rejected"
            }
        }
    }

    suspend fun createApiProfile(name: String, copyCurrent: Boolean = false) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("name", name)
                put("copyCurrent", copyCurrent)
                put("newProfileId", java.util.UUID.randomUUID().toString())
            }
            if (!applyProfilePlan("create", prefs, extras)) {
                throw IllegalArgumentException("Profile name must not be blank")
            }
        }
    }

    suspend fun renameApiProfile(id: String, name: String) {
        preferences.edit { prefs ->
            val extras = buildJsonObject {
                put("id", id)
                put("name", name)
            }
            if (!applyProfilePlan("rename", prefs, extras)) {
                throw IllegalArgumentException("Profile name must not be blank")
            }
        }
    }

    suspend fun deleteApiProfile(id: String) {
        preferences.edit { prefs ->
            if (!applyProfilePlan("delete", prefs, buildJsonObject { put("id", id) })) {
                throw IllegalArgumentException("Cannot delete the last profile")
            }
        }
    }

    /** 清空全部配置（「删除所有数据」时一并调用）。 */
    suspend fun clear() {
        preferences.edit { it.clear() }
    }

    /** 读 API Key：优先密文，其次兼容老版本的明文。 */
    private fun readApiKey(prefs: Preferences): String {
        prefs[Keys.API_KEY_ENC]?.takeIf { it.isNotBlank() }?.let { return SecretBox.decrypt(it) }
        return prefs[Keys.API_KEY].orEmpty()
    }

    private object Keys {
        val PROFILES = stringPreferencesKey("api_profiles_v1")
        val SEARCH_API = stringPreferencesKey("search_api_config")
        val FILES_API = stringPreferencesKey("files_api_config")
        val VOICE_API = stringPreferencesKey("voice_api_config")
        val IMAGE_GEN_API = stringPreferencesKey("image_gen_api_config")
        val ACTIVE_PROFILE = stringPreferencesKey("active_api_profile")
        val RETRY_SKIP_NOTICE = booleanPreferencesKey("show_retry_skip_notice")
        val IMAGE_SKIP_NOTICE = booleanPreferencesKey("show_image_skip_notice")
        val LOADING_WORDS = stringPreferencesKey("loading_words")
        val LOADING_WORDS_USE_THEME_COLOR = booleanPreferencesKey("loading_words_use_theme_color")
        val SEARCH_REASONING = booleanPreferencesKey("search_reasoning")
        val READ_ALOUD_ENABLED = booleanPreferencesKey("read_aloud_enabled")
        val SEARCH_INACTIVE_BRANCHES = booleanPreferencesKey("search_inactive_branches")
        val AUTO_READ_ALOUD = booleanPreferencesKey("auto_read_aloud")
        val PROVIDER = stringPreferencesKey("provider_id")
        val BASE_URL = stringPreferencesKey("base_url")
        val MODEL = stringPreferencesKey("model_id")

        /** API Key 的**密文**（base64）。 */
        val API_KEY_ENC = stringPreferencesKey("api_key_enc")

        /** 历史遗留的明文槽位，只读一次用于迁移，之后不再写入。 */
        val API_KEY = stringPreferencesKey("api_key")
        val REASONING = stringPreferencesKey("reasoning_level")
        val TEMPERATURE = floatPreferencesKey("temperature")
        val TOP_P = floatPreferencesKey("top_p")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val UI_STYLE = stringPreferencesKey("ui_style")
        val INPUT_STYLE = stringPreferencesKey("input_style")
        val USE_SIMPLE_CAT_ICON = booleanPreferencesKey("use_simple_cat_icon")
        val ACCENT_COLOR = stringPreferencesKey("accent_color")
        val FONT_SCALE = floatPreferencesKey("font_scale")
        val FOLLOW_SYSTEM_FONT = booleanPreferencesKey("follow_system_font")
        val AUTO_COLLAPSE_THINKING = booleanPreferencesKey("auto_collapse_thinking")

        /** 时间感知：每轮请求尾部注入当前时间上下文。 */
        val TIME_AWARENESS = booleanPreferencesKey("time_awareness")

        /** 禁止英文内部思考：开启后在系统提示词末尾追加硬性禁令。 */
        val BAN_ENGLISH_THINKING = booleanPreferencesKey("ban_english_thinking")

        /** 自动压缩阈值百分比；100 表示默认保留 32k 的哨兵档。 */
        val AUTO_COMPACT_THRESHOLD_PERCENT = intPreferencesKey("auto_compact_threshold_percent")

        // ── 云同步（docs/40）────────────────────────────────
        val SYNC_ENABLED = booleanPreferencesKey("sync_enabled")
        val SYNC_BASE_URL = stringPreferencesKey("sync_base_url")
        val SYNC_USERNAME = stringPreferencesKey("sync_username")

        /** 应用密码的**密文**（SecretBox 加密；明文绝不落盘）。 */
        val SYNC_PASSWORD_ENC = stringPreferencesKey("sync_password_enc")
        val SYNC_ROOT_DIR = stringPreferencesKey("sync_root_dir")
        val SYNC_DEVICE_ID = stringPreferencesKey("sync_device_id")
        val SYNC_DEVICE_NAME = stringPreferencesKey("sync_device_name")
        val SYNC_WIFI_ONLY = booleanPreferencesKey("sync_wifi_only")
        val SYNC_LAST_AT = longPreferencesKey("sync_last_at")

        /** 思考展示策略（JSON blob：总开关 + 生成中 / 生成结束）。 */
        val THINKING_DISPLAY = stringPreferencesKey("thinking_display")
        val HOLD_TO_TALK = booleanPreferencesKey("hold_to_talk")
        val CROSS_CHAT_MEMORY = booleanPreferencesKey("cross_chat_memory")
        val CROSS_CHAT_MEMORY_LIMIT = intPreferencesKey("cross_chat_memory_limit")
        val DEFAULT_MODE = stringPreferencesKey("default_mode")
        val API_STYLE = stringPreferencesKey("api_style")
        val WEB_SEARCH = booleanPreferencesKey("web_search")
        val WEB_SEARCH_WRITE_ID = stringPreferencesKey("web_search_write_id")
        val LOCATION = stringPreferencesKey("location_region")

        /** 朗读音色：机器标识；空 = 系统默认。 */
        val TTS_VOICE = stringPreferencesKey("tts_voice_name")

        /** 朗读音色的人类可读名字（仅用于显示）。 */
        val TTS_VOICE_LABEL = stringPreferencesKey("tts_voice_label")

        /** 当前端点 `/models` 拉回来的 id，换行分隔（[ModelIdList]）。 */
        val MODEL_IDS = stringPreferencesKey("model_ids")

        /** 导入的字体列表（JSON，见 [ImportedFont]）。 */
        val FONTS = stringPreferencesKey("fonts")

        /** 三层各自选中的字体 id；空 = 该层用系统字体。 */
        val UI_FONT = stringPreferencesKey("ui_font")
        val USER_FONT = stringPreferencesKey("user_font")
        val ASSISTANT_FONT = stringPreferencesKey("assistant_font")
        /** Version-tolerant typography overrides; missing keys inherit existing global/theme settings. */
        val TYPOGRAPHY = stringPreferencesKey("typography_settings")
        /** 分享图片外观选项。 */
        val SHARE_IMAGE = stringPreferencesKey("share_image_settings")

        /** 收藏页分组方式。 */
        val FAVORITES_GROUP_MODE = stringPreferencesKey("favorites_group_mode")

        /** 收藏页排序方式（docs/47）。 */
        val FAVORITES_SORT = stringPreferencesKey("favorites_sort")

        /** 用户删掉过的内置预设 id（逗号分隔）；对账时跳过，避免"删了又回来"。 */
        val REMOVED_PRESET_IDS = stringPreferencesKey("removed_preset_ids")

        /** 壁纸文件名（filesDir/wallpaper 下）；空 = 不使用。 */
        val WALLPAPER = stringPreferencesKey("wallpaper")
        val WALLPAPER_OPACITY = floatPreferencesKey("wallpaper_opacity")
        val ACRYLIC_ENABLED = booleanPreferencesKey("interface_acrylic_enabled")
        val FLOATING_GLASS = floatPreferencesKey("floating_glass")
        val WALLPAPER_BLUR = floatPreferencesKey("wallpaper_blur")
        val WALLPAPER_BRIGHTNESS = floatPreferencesKey("wallpaper_brightness")
        val WALLPAPER_CONTRAST = floatPreferencesKey("wallpaper_contrast")
        val WALLPAPER_SATURATION = floatPreferencesKey("wallpaper_saturation")
        val WALLPAPER_OFFSET_X = floatPreferencesKey("wallpaper_offset_x")
        val WALLPAPER_OFFSET_Y = floatPreferencesKey("wallpaper_offset_y")
        val WALLPAPER_SCALE = floatPreferencesKey("wallpaper_scale")
        val WALLPAPER_DIM = floatPreferencesKey("wallpaper_dim")
        val WALLPAPER_PANEL_RADIUS = floatPreferencesKey("wallpaper_panel_radius")
        val WALLPAPER_PANEL_ALPHA = floatPreferencesKey("wallpaper_panel_alpha")
        val LIQUID_PANEL_ALPHA = floatPreferencesKey("liquid_panel_alpha")
        val ACRYLIC_EXCLUDED = stringSetPreferencesKey("interface_acrylic_excluded")
        val ACCENT_EXCLUDED = stringSetPreferencesKey("interface_accent_excluded")
        val OPACITY_EXCLUDED = stringSetPreferencesKey("interface_opacity_excluded")
        val PANEL_ACCENT_ENABLED = booleanPreferencesKey("panel_accent_enabled")
        val PANEL_ACCENT_OPACITY = floatPreferencesKey("panel_accent_opacity")
        val WALLPAPER_GLASS_PANEL = booleanPreferencesKey("wallpaper_glass_panel")
        val WALLPAPER_CUSTOM_CROP = booleanPreferencesKey("wallpaper_custom_crop")
        val WALLPAPER_FIT = stringPreferencesKey("wallpaper_fit")
        val WALLPAPER_FLIP_H = booleanPreferencesKey("wallpaper_flip_h")
        val MODEL_CONTEXT_WINDOWS = stringPreferencesKey("model_context_windows")
        val MODEL_METADATA = stringPreferencesKey("model_metadata")
        val MODEL_OVERRIDES = stringPreferencesKey("model_overrides")
        val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")

    }
}
