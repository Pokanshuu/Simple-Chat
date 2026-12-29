package com.simplechat.app.data

import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// SettingsStore 的「连接 / 外观 / 行为设置写入」实现（internal 扩展函数；公开入口见 SettingsStore.kt）。

internal suspend fun SettingsStore.setProviderImpl(providerId: String, baseUrl: String, modelId: String) {
    preferences.edit { prefs ->
        val extras = buildJsonObject {
            put("providerId", providerId)
            put("baseUrl", baseUrl)
            put("modelId", modelId)
        }
        check(applyConnectionPlan("setProvider", prefs, extras)) { "Connection settings update was rejected" }
    }
}

internal suspend fun SettingsStore.setBaseUrlImpl(baseUrl: String) {
    preferences.edit { prefs ->
        check(applyConnectionPlan("setBaseUrl", prefs, buildJsonObject { put("baseUrl", baseUrl) })) {
            "Connection settings update was rejected"
        }
    }
}

internal suspend fun SettingsStore.setModelImpl(modelId: String, expectedProfileId: String? = null) {
    preferences.edit { prefs ->
        val extras = buildJsonObject {
            put("modelId", modelId)
            expectedProfileId?.let { put("expectedProfileId", it) }
        }
        check(applyConnectionPlan("setModel", prefs, extras)) { "Connection settings update was rejected" }
    }
}

internal suspend fun SettingsStore.setApiKeyImpl(apiKey: String) {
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
internal suspend fun SettingsStore.migrateLegacyApiKeyImpl() {
    preferences.edit { prefs ->
        encryptedLegacyKey(prefs)?.let { prefs[SettingsStoreKeys.API_KEY_ENC] = it }
        prefs.remove(SettingsStoreKeys.API_KEY)
    }
}

internal suspend fun SettingsStore.setReasoningLevelImpl(levelId: String, expectedProfileId: String? = null) {
    preferences.edit { prefs ->
        val extras = buildJsonObject {
            put("levelId", levelId)
            expectedProfileId?.let { put("expectedProfileId", it) }
        }
        check(applyConnectionPlan("setReasoningLevel", prefs, extras)) { "Connection settings update was rejected" }
    }
}

internal suspend fun SettingsStore.setTemperatureImpl(value: Float, expectedProfileId: String? = null) {
    preferences.edit { prefs ->
        val extras = buildJsonObject {
            put("valueFloat", value)
            expectedProfileId?.let { put("expectedProfileId", it) }
        }
        check(applyConnectionPlan("setTemperature", prefs, extras)) { "Connection settings update was rejected" }
    }
}

internal suspend fun SettingsStore.setTopPImpl(value: Float, expectedProfileId: String? = null) {
    preferences.edit { prefs ->
        val extras = buildJsonObject {
            put("valueFloat", value)
            expectedProfileId?.let { put("expectedProfileId", it) }
        }
        check(applyConnectionPlan("setTopP", prefs, extras)) { "Connection settings update was rejected" }
    }
}

internal suspend fun SettingsStore.setMaxTokensImpl(value: Int, expectedProfileId: String? = null) {
    preferences.edit { prefs ->
        val extras = buildJsonObject {
            put("valueInt", value)
            expectedProfileId?.let { put("expectedProfileId", it) }
        }
        check(applyConnectionPlan("setMaxTokens", prefs, extras)) { "Connection settings update was rejected" }
    }
}

internal suspend fun SettingsStore.setThemeModeImpl(modeId: String) {
    setAppearance("setThemeMode", buildJsonObject { put("value", modeId) })
}

internal suspend fun SettingsStore.setUiStyleImpl(styleId: String) {
    setAppearance("setUiStyle", buildJsonObject { put("value", styleId) })
}

internal suspend fun SettingsStore.setInputStyleImpl(styleId: String) {
    setAppearance("setInputStyle", buildJsonObject { put("value", styleId) })
}

internal suspend fun SettingsStore.setUseSimpleCatIconImpl(enabled: Boolean) {
    setAppearance("setUseSimpleCatIcon", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setAccentColorImpl(colorId: String) {
    setAppearance("setAccentColor", buildJsonObject { put("value", colorId) })
}

internal suspend fun SettingsStore.setOnboardingCompleteImpl() {
    setAppearance("setOnboardingComplete")
}

internal suspend fun SettingsStore.setFontScaleImpl(scale: Float) {
    setAppearance("setFontScale", buildJsonObject { put("value", scale) })
}

internal suspend fun SettingsStore.setShareImageSettingsImpl(settings: ShareImageSettings) {
    setAppearance(
        "setShareImageSettings",
        buildJsonObject {
            put("value", apiProfileJson.encodeToJsonElement(ShareImageSettings.serializer(), settings))
        },
    )
}

internal suspend fun SettingsStore.setFavoritesGroupModeImpl(modeId: String) {
    setAppearance("setFavoritesGroupMode", buildJsonObject { put("value", modeId) })
}

internal suspend fun SettingsStore.setFavoritesSortImpl(sortId: String) {
    setAppearance("setFavoritesSort", buildJsonObject { put("value", sortId) })
}

/**
 * 记住"用户删掉了哪个内置预设"，否则每次启动的对账会把它当成"缺了"再插回来。
 *
 * 只存 id（内置预设 id 是代码里的短标识，不含分隔符）；用逗号拼起来，
 * 数量级永远是个位数，不值得为它开一张表或走 JSON。
 */
internal suspend fun SettingsStore.markPresetRemovedImpl(presetId: String) {
    setBehavior("markPresetRemoved", buildJsonObject { put("presetId", presetId) })
}

internal suspend fun SettingsStore.setFollowSystemFontImpl(follow: Boolean) {
    setAppearance("setFollowSystemFont", buildJsonObject { put("value", follow) })
}

internal suspend fun SettingsStore.addLoadingWordImpl(word: String) {
    setBehavior("addLoadingWord", buildJsonObject { put("word", word) })
}

internal suspend fun SettingsStore.renameLoadingWordImpl(oldWord: String, newWord: String) {
    setBehavior("renameLoadingWord", buildJsonObject { put("oldWord", oldWord); put("newWord", newWord) })
}

internal suspend fun SettingsStore.removeLoadingWordImpl(word: String) {
    setBehavior("removeLoadingWord", buildJsonObject { put("word", word) })
}

internal suspend fun SettingsStore.setLoadingWordsUseThemeColorImpl(enabled: Boolean) {
    setBehavior("setLoadingWordsUseThemeColor", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setAutoCollapseThinkingImpl(enabled: Boolean) {
    // 旧入口：等价于"生成结束是否折叠"这一半策略，保留给旧调用方。
    setBehavior("setAutoCollapseThinking", buildJsonObject { put("value", enabled) })
}

/**
 * 写入思考展示策略，并把旧键镜像成"结束后是否折叠"。
 *
 * 镜像让用户降级回旧版本时，至少这一半行为仍然合理；新版本读取时新键优先。
 */
internal suspend fun SettingsStore.setThinkingDisplayImpl(settings: ThinkingDisplaySettings) {
    setBehavior(
        "setThinkingDisplay",
        buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(ThinkingDisplaySettings.serializer(), settings)) },
    )
}

/** 时间感知开关（docs/43 §53.13）。 */
internal suspend fun SettingsStore.setTimeAwarenessImpl(enabled: Boolean) {
    setBehavior("setTimeAwareness", buildJsonObject { put("value", enabled) })
}

/** 禁止英文思考开关。 */
internal suspend fun SettingsStore.setBanEnglishThinkingImpl(enabled: Boolean) {
    setBehavior("setBanEnglishThinking", buildJsonObject { put("value", enabled) })
}

/** 自动压缩阈值：25 / 50 / 默认 32k 是三个阻尼点，中间值允许用户自定义。 */
internal suspend fun SettingsStore.setAutoCompactThresholdPercentImpl(percent: Int) {
    setBehavior("setAutoCompactThresholdPercent", buildJsonObject { put("value", percent) })
}

// ── 云同步配置（docs/40 §50.8.5）──────────────────────

internal suspend fun SettingsStore.setSyncBaseUrlImpl(url: String) {
    setConfig("setSyncBaseUrl", buildJsonObject { put("value", url) })
}

internal suspend fun SettingsStore.setSyncUsernameImpl(username: String) {
    setConfig("setSyncUsername", buildJsonObject { put("value", username) })
}

/**
 * 保存应用密码（只存密文）。
 *
 * 空串 = 清除已保存的密码。加密失败时**抛错**而不是回落明文 ——
 * 同步凭据明文落盘比"同步失败"严重得多。
 */
internal suspend fun SettingsStore.setSyncPasswordImpl(password: String) {
    val trimmed = password.trim()
    if (trimmed.isEmpty()) {
        preferences.edit { it.remove(SettingsStoreKeys.SYNC_PASSWORD_ENC) }
        return
    }
    val encrypted = SecretBox.encrypt(trimmed)
        ?: throw AppTextException(com.simplechat.app.R.string.sync_save_failed)
    preferences.edit { it[SettingsStoreKeys.SYNC_PASSWORD_ENC] = encrypted }
}

/** 读回应用密码明文（仅供同步网络层使用，不写日志、不进备份）。 */
internal suspend fun SettingsStore.readSyncPasswordImpl(): String {
    val encrypted = preferences.data.first()[SettingsStoreKeys.SYNC_PASSWORD_ENC] ?: return ""
    return runCatching { SecretBox.decrypt(encrypted) }.getOrDefault("")
}

internal suspend fun SettingsStore.setSyncRootDirImpl(dir: String) {
    setConfig("setSyncRootDir", buildJsonObject { put("value", dir) })
}

internal suspend fun SettingsStore.setSyncWifiOnlyImpl(enabled: Boolean) {
    setConfig("setSyncWifiOnly", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setSyncEnabledImpl(enabled: Boolean) {
    setConfig("setSyncEnabled", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setSyncLastAtImpl(millis: Long) {
    setConfig("setSyncLastAt", buildJsonObject { put("value", millis) })
}

/** 首次同步时生成并记住设备身份；[defaultName] 一般是「厂商 型号」。 */
internal suspend fun SettingsStore.ensureSyncDeviceImpl(defaultName: String): Pair<String, String> {
    val snapshot = preferences.data.first()
    val existingId = snapshot[SettingsStoreKeys.SYNC_DEVICE_ID]
    val existingName = snapshot[SettingsStoreKeys.SYNC_DEVICE_NAME]
    if (!existingId.isNullOrBlank()) {
        return existingId to (existingName?.takeIf { it.isNotBlank() } ?: defaultName)
    }
    val id = java.util.UUID.randomUUID().toString()
    val name = existingName?.takeIf { it.isNotBlank() } ?: defaultName
    preferences.edit {
        it[SettingsStoreKeys.SYNC_DEVICE_ID] = id
        it[SettingsStoreKeys.SYNC_DEVICE_NAME] = name
    }
    return id to name
}

internal suspend fun SettingsStore.setSyncDeviceNameImpl(name: String) {
    setConfig("setSyncDeviceName", buildJsonObject { put("value", name) })
}

/**
 * 退出同步：清除账号、密码与启用标记；**保留设备 id**，也**不删本地聊天数据**。
 * 同步状态文件由协调器清空。
 */
internal suspend fun SettingsStore.clearSyncConfigImpl() {
    setConfig("clearSyncConfig")
}

internal suspend fun SettingsStore.setHoldToTalkImpl(enabled: Boolean) {
    setBehavior("setHoldToTalk", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setCrossChatMemoryImpl(enabled: Boolean) {
    setBehavior("setCrossChatMemory", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setCrossChatMemoryLimitImpl(limit: Int) {
    setBehavior("setCrossChatMemoryLimit", buildJsonObject { put("value", limit) })
}

internal suspend fun SettingsStore.setDefaultModeImpl(modeId: String) {
    setBehavior("setDefaultMode", buildJsonObject { put("value", modeId) })
}

internal suspend fun SettingsStore.setLanguageImpl(languageId: String) {
    setBehavior("setLanguage", buildJsonObject { put("value", languageId) })
}

internal suspend fun SettingsStore.setApiStyleImpl(styleId: String) {
    preferences.edit { prefs ->
        check(applyConnectionPlan("setApiStyle", prefs, buildJsonObject { put("styleId", styleId) })) {
            "Connection settings update was rejected"
        }
    }
}

internal suspend fun SettingsStore.setWebSearchImpl(enabled: Boolean, profileId: String, writeId: String) {
    preferences.edit { prefs ->
        val extras = buildJsonObject {
            put("enabled", enabled)
            put("expectedProfileId", profileId)
            put("writeId", writeId)
        }
        check(applyConnectionPlan("setWebSearch", prefs, extras)) { "Connection settings update was rejected" }
    }
}
