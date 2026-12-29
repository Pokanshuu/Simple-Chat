package com.simplechat.app.data

import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsException
import com.simplechat.core.SettingsOutcome
import com.simplechat.core.SettingsPatch
import com.simplechat.core.SettingsPlan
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
import kotlinx.coroutines.flow.map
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

// SettingsStore 的 plan/apply 机制与 DataStore 键表（internal；公开入口见 SettingsStore.kt）。

/**
 * Only marshals the DataStore map. The read schema, defaults, clamping,
 * legacy migrations and nested-config fallbacks live in Rust
 * (`chat_ui::settings_decode`); SecretBox decryption and Android resource
 * localization stay on this side.
 */
internal fun Preferences.toRustPrefsJson(): JsonObject = buildJsonObject {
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

internal fun legacyProfileName(prefs: Preferences): String {
    val provider = ProviderKind.entries.firstOrNull { it.name == prefs[SettingsStoreKeys.PROVIDER] }
        ?: ProviderKind.DEEPSEEK
    return provider.displayName
}

/** SecretBox stays a Kotlin/Android boundary; Rust only sees the ciphertext. */
internal fun encryptedLegacyKey(prefs: Preferences): String? {
    val legacy = prefs[SettingsStoreKeys.API_KEY]
    if (!legacy.isNullOrBlank() && prefs[SettingsStoreKeys.API_KEY_ENC] == null) {
        return SecretBox.encrypt(legacy)
            ?: throw AppTextException(com.simplechat.app.R.string.api_profile_save_failed)
    }
    return null
}

internal fun profilePlanPayload(op: String, prefs: Preferences, extras: JsonObject): String =
    buildJsonObject {
        put("op", op)
        put("prefs", prefs.toRustPrefsJson())
        put("legacyProfileName", legacyProfileName(prefs))
        encryptedLegacyKey(prefs)?.let { put("encryptedLegacyKey", it) }
        put("nowMillis", System.currentTimeMillis())
        extras.forEach { (key, value) -> put(key, value) }
    }.toString()

/** Apply a Rust-planned profile transaction to the DataStore edit buffer. */
internal fun SettingsStore.applyProfilePlan(op: String, prefs: MutablePreferences, extras: JsonObject = JsonObject(emptyMap())): Boolean {
    val plan = planSettings(SettingsCommand.Profiles(profilePlanPayload(op, prefs, extras))) ?: return false
    plan.patches.forEach { patch -> applyPatch(prefs, patch) }
    return true
}

internal fun SettingsStore.applyConnectionPlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
    val plan = planSettings(SettingsCommand.Connection(profilePlanPayload(op, prefs, extras))) ?: return false
    plan.patches.forEach { patch -> applyPatch(prefs, patch) }
    return true
}

internal fun SettingsStore.applyAppearancePlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
    val payload = buildJsonObject {
        put("op", op)
        put("prefs", prefs.toRustPrefsJson())
        extras.forEach { (key, value) -> put(key, value) }
    }.toString()
    val plan = planSettings(SettingsCommand.Appearance(payload)) ?: return false
    plan.patches.forEach { patch -> applyPatch(prefs, patch) }
    return true
}

internal suspend fun SettingsStore.setAppearance(op: String, extras: JsonObject = JsonObject(emptyMap())) {
    preferences.edit { prefs ->
        check(applyAppearancePlan(op, prefs, extras)) { "Appearance settings update rejected: $op" }
    }
}

internal fun SettingsStore.applyThemePlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
    val payload = buildJsonObject {
        put("op", op)
        put("prefs", prefs.toRustPrefsJson())
        extras.forEach { (key, value) -> put(key, value) }
    }.toString()
    val plan = planSettings(SettingsCommand.Theme(payload)) ?: return false
    plan.patches.forEach { patch -> applyPatch(prefs, patch) }
    return true
}

internal fun SettingsStore.applyBehaviorPlan(op: String, prefs: MutablePreferences, extras: JsonObject): Boolean {
    val payload = buildJsonObject {
        put("op", op)
        put("prefs", prefs.toRustPrefsJson())
        extras.forEach { (key, value) -> put(key, value) }
    }.toString()
    val plan = planSettings(SettingsCommand.Behavior(payload)) ?: return false
    plan.patches.forEach { patch -> applyPatch(prefs, patch) }
    return true
}

internal suspend fun SettingsStore.setBehavior(op: String, extras: JsonObject = JsonObject(emptyMap())) {
    preferences.edit { prefs ->
        check(applyBehaviorPlan(op, prefs, extras)) { "Behavior settings update rejected: $op" }
    }
}

internal fun SettingsStore.applyConfigPlan(op: String, prefs: MutablePreferences, extras: JsonObject): String {
    val payload = buildJsonObject {
        put("op", op)
        put("prefs", prefs.toRustPrefsJson())
        extras.forEach { (key, value) -> put(key, value) }
    }.toString()
    val plan = planSettings(SettingsCommand.Config(payload)) ?: return "rejected"
    val outcome = plan.outcome
    if (outcome is SettingsOutcome.Rejected) return outcome.reason
    plan.patches.forEach { patch -> applyPatch(prefs, patch) }
    return ""
}

/** Plans are a typed UniFFI call; a rejected/malformed request maps to the old null/false path. */
internal fun SettingsStore.planSettings(command: SettingsCommand): SettingsPlan? =
    try {
        settingsCore.plan(command)
    } catch (_: SettingsException) {
        null
    }

internal suspend fun SettingsStore.setConfig(op: String, extras: JsonObject = JsonObject(emptyMap())) {
    preferences.edit { prefs ->
        val error = applyConfigPlan(op, prefs, extras)
        if (error.isNotEmpty()) {
            throw settingsConfigError(error)
        }
    }
}

internal fun settingsConfigError(code: String): RuntimeException = when (code) {
    "noModel" -> AppTextException(com.simplechat.app.R.string.error_no_model)
    else -> IllegalArgumentException("Invalid settings configuration: $code")
}

internal fun applyPatch(prefs: MutablePreferences, patch: SettingsPatch) {
    val value = patch.valueJson?.let { apiProfileJson.parseToJsonElement(it) }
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

internal fun SettingsStore.profileGet(id: String, prefs: Preferences): ApiProfile? {
    val payload = buildJsonObject {
        put("prefs", prefs.toRustPrefsJson())
        put("legacyProfileName", legacyProfileName(prefs))
        put("id", id)
    }.toString()
    val raw = planSettings(SettingsCommand.ProfileGet(payload))?.resultJson ?: return null
    return apiProfileJson.decodeFromString(ApiProfile.serializer(), raw)
}

/** 读 API Key：优先密文，其次兼容老版本的明文。 */
internal fun readApiKey(prefs: Preferences): String {
    prefs[SettingsStoreKeys.API_KEY_ENC]?.takeIf { it.isNotBlank() }?.let { return SecretBox.decrypt(it) }
    return prefs[SettingsStoreKeys.API_KEY].orEmpty()
}

internal object SettingsStoreKeys {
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
