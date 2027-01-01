package com.simplechat.app.data

import android.content.Context
import com.simplechat.core.SettingsCore
import com.simplechat.app.net.ProviderKind
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// 本文件是 SettingsStore 的公开门面：公开成员签名与 DataStore 行为保持不变，实现见同包
// SettingsStoreParts/（模型在 SettingsStoreModels.kt，plan/apply 机制与键表在 SettingsStorePlans.kt）。
/**
 * 配置存储（DataStore Preferences）。
 *
 * **API Key 不落明文**：加解密走 [SecretBox]（Android Keystore 里的
 * 不可导出 AES-256 密钥 + AES-GCM），DataStore 里只存密文。
 * 密钥随应用卸载 / 清除数据一起消失，届时解不开只会当"未设置"处理，
 * 不会崩，也不会把密文当 Key 发出去。
 */
class SettingsStore(
    internal val context: Context,
    internal val preferences: DataStore<Preferences> = context.settingsDataStore,
) {
    /**
     * UniFFI settings owner: decode/plan + stored-settings state live in chat-runtime.
     *
     * Lazily created: constructing [SettingsCore] loads the native library and
     * verifies every UniFFI checksum, which was a measurable cold-start cost
     * paid in `Application.onCreate` before any UI existed. The first settings
     * read now pays it after the first frame, under the splash fade.
     */
    internal val settingsCore by lazy { SettingsCore(null) }

    val flow: Flow<StoredSettings> = preferences.data.map { prefs ->
        val payload = buildJsonObject {
            put("prefs", prefs.toRustPrefsJson())
            put("decryptedApiKey", readApiKey(prefs))
            put("legacyProfileName", legacyProfileName(prefs))
            put("minPanelOpacity", LegacyMinPanelOpacity)
        }
        val decoded = settingsCore.decode(payload.toString())
        apiProfileJson.decodeFromString<StoredSettings>(decoded)
    }.flowOn(Dispatchers.IO)

    suspend fun setProvider(providerId: String, baseUrl: String, modelId: String) = setProviderImpl(providerId, baseUrl, modelId)
    suspend fun setBaseUrl(baseUrl: String) = setBaseUrlImpl(baseUrl)
    suspend fun setModel(modelId: String, expectedProfileId: String? = null) = setModelImpl(modelId, expectedProfileId)
    suspend fun setApiKey(apiKey: String) = setApiKeyImpl(apiKey)
    suspend fun migrateLegacyApiKey() = migrateLegacyApiKeyImpl()
    suspend fun setReasoningLevel(levelId: String, expectedProfileId: String? = null) = setReasoningLevelImpl(levelId, expectedProfileId)
    suspend fun setTemperature(value: Float, expectedProfileId: String? = null) = setTemperatureImpl(value, expectedProfileId)
    suspend fun setTopP(value: Float, expectedProfileId: String? = null) = setTopPImpl(value, expectedProfileId)
    suspend fun setMaxTokens(value: Int, expectedProfileId: String? = null) = setMaxTokensImpl(value, expectedProfileId)
    suspend fun setThemeMode(modeId: String) = setThemeModeImpl(modeId)
    suspend fun setUiStyle(styleId: String) = setUiStyleImpl(styleId)
    suspend fun setInputStyle(styleId: String) = setInputStyleImpl(styleId)
    suspend fun setUseSimpleCatIcon(enabled: Boolean) = setUseSimpleCatIconImpl(enabled)
    suspend fun setAccentColor(colorId: String) = setAccentColorImpl(colorId)
    suspend fun setOnboardingComplete() = setOnboardingCompleteImpl()
    suspend fun setFontScale(scale: Float) = setFontScaleImpl(scale)
    suspend fun setShareImageSettings(settings: ShareImageSettings) = setShareImageSettingsImpl(settings)
    suspend fun setFavoritesGroupMode(modeId: String) = setFavoritesGroupModeImpl(modeId)
    suspend fun setFavoritesSort(sortId: String) = setFavoritesSortImpl(sortId)
    suspend fun markPresetRemoved(presetId: String) = markPresetRemovedImpl(presetId)
    suspend fun setFollowSystemFont(follow: Boolean) = setFollowSystemFontImpl(follow)
    suspend fun addLoadingWord(word: String) = addLoadingWordImpl(word)
    suspend fun renameLoadingWord(oldWord: String, newWord: String) = renameLoadingWordImpl(oldWord, newWord)
    suspend fun removeLoadingWord(word: String) = removeLoadingWordImpl(word)
    internal suspend fun setLoadingWordsUseThemeColor(enabled: Boolean) = setLoadingWordsUseThemeColorImpl(enabled)
    suspend fun setAutoCollapseThinking(enabled: Boolean) = setAutoCollapseThinkingImpl(enabled)
    suspend fun setThinkingDisplay(settings: ThinkingDisplaySettings) = setThinkingDisplayImpl(settings)
    suspend fun setTimeAwareness(enabled: Boolean) = setTimeAwarenessImpl(enabled)
    suspend fun setBanEnglishThinking(enabled: Boolean) = setBanEnglishThinkingImpl(enabled)
    suspend fun setAutoCompactThresholdPercent(percent: Int) = setAutoCompactThresholdPercentImpl(percent)
    suspend fun setSyncBaseUrl(url: String) = setSyncBaseUrlImpl(url)
    suspend fun setSyncUsername(username: String) = setSyncUsernameImpl(username)
    suspend fun setSyncPassword(password: String) = setSyncPasswordImpl(password)
    suspend fun readSyncPassword(): String = readSyncPasswordImpl()
    suspend fun setSyncRootDir(dir: String) = setSyncRootDirImpl(dir)
    suspend fun setSyncWifiOnly(enabled: Boolean) = setSyncWifiOnlyImpl(enabled)
    suspend fun setSyncEnabled(enabled: Boolean) = setSyncEnabledImpl(enabled)
    suspend fun setSyncLastAt(millis: Long) = setSyncLastAtImpl(millis)
    suspend fun ensureSyncDevice(defaultName: String): Pair<String, String> = ensureSyncDeviceImpl(defaultName)
    suspend fun setSyncDeviceName(name: String) = setSyncDeviceNameImpl(name)
    suspend fun clearSyncConfig() = clearSyncConfigImpl()
    suspend fun setHoldToTalk(enabled: Boolean) = setHoldToTalkImpl(enabled)
    suspend fun setCrossChatMemory(enabled: Boolean) = setCrossChatMemoryImpl(enabled)
    suspend fun setCrossChatMemoryLimit(limit: Int) = setCrossChatMemoryLimitImpl(limit)
    suspend fun setDefaultMode(modeId: String) = setDefaultModeImpl(modeId)
    suspend fun setLanguage(languageId: String) = setLanguageImpl(languageId)
    suspend fun setApiStyle(styleId: String) = setApiStyleImpl(styleId)
    suspend fun setWebSearch(enabled: Boolean, profileId: String, writeId: String) = setWebSearchImpl(enabled, profileId, writeId)
    suspend fun setImageGenApi(config: ImageGenConfig) = setImageGenApiImpl(config)
    suspend fun setVoiceApi(config: VoiceApiConfig) = setVoiceApiImpl(config)
    suspend fun setFonts(fonts: List<ImportedFont>) = setFontsImpl(fonts)
    suspend fun addImportedFont(font: ImportedFont) = addImportedFontImpl(font)
    suspend fun removeImportedFont(id: String) = removeImportedFontImpl(id)
    suspend fun setFontSlot(slot: FontSlot, fontId: String?) = setFontSlotImpl(slot, fontId)
    suspend fun setServiceApi(files: Boolean, config: ServiceApiConfig) = setServiceApiImpl(files, config)
    fun encryptServiceKey(key: String): String = encryptServiceKeyImpl(key)
    suspend fun setLocationRegion(region: String) = setLocationRegionImpl(region)
    internal suspend fun saveCustomTheme(
        wallpaperPath: String?,
        wallpaper: WallpaperAppearance,
        panels: PanelAppearance,
        resetWallpaperPlacement: Boolean,
        typographyDraft: TypographyDraft? = null,
    ) = saveCustomThemeImpl(wallpaperPath, wallpaper, panels, resetWallpaperPlacement, typographyDraft)
    suspend fun saveTypographySettings(draft: TypographyDraft) = saveTypographySettingsImpl(draft)
    suspend fun setWallpaperCustomCrop(enabled: Boolean) = setWallpaperCustomCropImpl(enabled)
    suspend fun setWallpaperOffset(x: Float, y: Float) = setWallpaperOffsetImpl(x, y)
    suspend fun setTtsVoice(name: String, label: String) = setTtsVoiceImpl(name, label)
    suspend fun migrateApiProfiles() = migrateApiProfilesImpl()
    suspend fun muteRetrySkipNotice() = muteRetrySkipNoticeImpl()
    suspend fun setShowImageSkipNotice(enabled: Boolean) = setShowImageSkipNoticeImpl(enabled)
    suspend fun setSearchInactiveBranches(enabled: Boolean) = setSearchInactiveBranchesImpl(enabled)
    suspend fun setSearchReasoning(enabled: Boolean) = setSearchReasoningImpl(enabled)
    suspend fun setReadAloudEnabled(enabled: Boolean) = setReadAloudEnabledImpl(enabled)
    suspend fun setAutoReadAloud(enabled: Boolean) = setAutoReadAloudImpl(enabled)
    internal suspend fun updateApiProfile(id: String, transform: (ApiProfile) -> ApiProfile) = updateApiProfileImpl(id, transform)
    internal suspend fun readApiKeyForProfile(id: String): String = readApiKeyForProfileImpl(id)
    suspend fun selectApiProfile(id: String) = selectApiProfileImpl(id)
    suspend fun selectProvider(provider: ProviderKind) = selectProviderImpl(provider)
    suspend fun createApiProfile(name: String, copyCurrent: Boolean = false) = createApiProfileImpl(name, copyCurrent)
    suspend fun renameApiProfile(id: String, name: String) = renameApiProfileImpl(id, name)
    suspend fun deleteApiProfile(id: String) = deleteApiProfileImpl(id)
    suspend fun clear() = clearImpl()
}
