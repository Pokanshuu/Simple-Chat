package com.simplechat.app.data

import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

// SettingsStore 的「工具服务 / 字体 / 主题 / 同步 / 通知设置写入」实现（internal 扩展函数；公开入口见 SettingsStore.kt）。

internal suspend fun SettingsStore.setImageGenApiImpl(config: ImageGenConfig) {
    setConfig(
        "setImageGenApi",
        buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(ImageGenConfig.serializer(), config)) },
    )
}

/** 第三方声音模型配置。 */
internal suspend fun SettingsStore.setVoiceApiImpl(config: VoiceApiConfig) {
    setConfig(
        "setVoiceApi",
        buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(VoiceApiConfig.serializer(), config)) },
    )
}

/** 保存导入的字体列表（只存元数据，字节在 filesDir/fonts）。 */
internal suspend fun SettingsStore.setFontsImpl(fonts: List<ImportedFont>) {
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
internal suspend fun SettingsStore.addImportedFontImpl(font: ImportedFont) {
    setAppearance(
        "addImportedFont",
        buildJsonObject { put("value", apiProfileJson.encodeToJsonElement(ImportedFont.serializer(), font)) },
    )
}

/** Remove the registry entry and clear selections that refer to it atomically. */
internal suspend fun SettingsStore.removeImportedFontImpl(id: String) {
    if (id.isBlank()) return
    setAppearance("removeImportedFont", buildJsonObject { put("id", id) })
}

/** 设置某一层用哪个字体；`null` 表示回到系统字体。 */
internal suspend fun SettingsStore.setFontSlotImpl(slot: FontSlot, fontId: String?) {
    val extras = buildJsonObject {
        put("slot", slot.name)
        fontId?.let { put("fontId", it) }
    }
    setAppearance("setFontSlot", extras)
}

internal suspend fun SettingsStore.setServiceApiImpl(files: Boolean, config: ServiceApiConfig) {
    // URL/endpoint validation stays with the network layer; Rust owns the
    // count/long-text/purpose rules and the persisted JSON shape.
    config.endpoint("https://api.deepseek.com", if (files) config.filesPath else config.searchPath)
    if (!files) config.endpoint("https://api.deepseek.com", config.fetchPath)
    setConfig(
        "setServiceApi",
        buildJsonObject {
            put("files", files)
            put("value", apiProfileJson.encodeToJsonElement(ServiceApiConfig.serializer(), config))
        },
    )
}

internal fun SettingsStore.encryptServiceKeyImpl(key: String): String {
    val normalized = ApiKey.normalize(key)
    if (!ApiKey.isHeaderSafe(normalized)) throw AppTextException(com.simplechat.app.R.string.error_api_key_chars)
    return SecretBox.encrypt(normalized)
        ?: throw AppTextException(com.simplechat.app.R.string.api_profile_save_failed)
}

internal suspend fun SettingsStore.setLocationRegionImpl(region: String) {
    // 存**洗过**的值：逗号会把时间地点提醒的五个字段挤成六段（见 normalizeRegion）
    setConfig("setLocationRegion", buildJsonObject { put("value", region) })
}

/** 提交同一次主题编辑，避免聊天页看到新壁纸和旧面板参数的混合状态。 */
internal suspend fun SettingsStore.saveCustomThemeImpl(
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
internal suspend fun SettingsStore.saveTypographySettingsImpl(draft: TypographyDraft) {
    preferences.edit { prefs ->
        check(applyThemePlan("saveTypographySettings", prefs, buildJsonObject { put("draft", typographyPayload(draft)) })) {
            "Typography settings update rejected"
        }
    }
}

internal fun typographyPayload(draft: TypographyDraft): JsonObject = buildJsonObject {
    put("fontScale", draft.fontScale)
    put("followSystemFont", draft.followSystemFont)
    if (draft.uiFontId == null) put("uiFontId", JsonNull) else put("uiFontId", draft.uiFontId)
    if (draft.userFontId == null) put("userFontId", JsonNull) else put("userFontId", draft.userFontId)
    if (draft.assistantFontId == null) put("assistantFontId", JsonNull) else put("assistantFontId", draft.assistantFontId)
    put("typography", apiProfileJson.encodeToJsonElement(TypographySettings.serializer(), draft.typography))
}

/** 自定义截取位置开关。 */
internal suspend fun SettingsStore.setWallpaperCustomCropImpl(enabled: Boolean) {
    setAppearance("setWallpaperCustomCrop", buildJsonObject { put("value", enabled) })
}

/** 拖动预览时更新截取位置（0..1）。 */
internal suspend fun SettingsStore.setWallpaperOffsetImpl(x: Float, y: Float) {
    setAppearance("setWallpaperOffset", buildJsonObject { put("x", x); put("y", y) })
}

/** 朗读音色：名字用来精确选中，标签用来在设置页显示（见 [StoredSettings.ttsVoiceName]）。 */
internal suspend fun SettingsStore.setTtsVoiceImpl(name: String, label: String) {
    setBehavior("setTtsVoice", buildJsonObject { put("name", name); put("label", label) })
}

/** Seed the registry without mistaking the automatic default profile for a legacy setup. */
internal suspend fun SettingsStore.migrateApiProfilesImpl() {
    preferences.edit { prefs ->
        check(applyProfilePlan("migrateLegacySeed", prefs)) { "Settings profile migration was rejected" }
    }
}

internal suspend fun SettingsStore.muteRetrySkipNoticeImpl() {
    setBehavior("muteRetrySkipNotice")
}

internal suspend fun SettingsStore.setShowImageSkipNoticeImpl(enabled: Boolean) {
    setBehavior("setShowImageSkipNotice", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setSearchInactiveBranchesImpl(enabled: Boolean) {
    setBehavior("setSearchInactiveBranches", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setSearchReasoningImpl(enabled: Boolean) {
    setBehavior("setSearchReasoning", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setReadAloudEnabledImpl(enabled: Boolean) {
    setBehavior("setReadAloudEnabled", buildJsonObject { put("value", enabled) })
}

internal suspend fun SettingsStore.setAutoReadAloudImpl(enabled: Boolean) {
    setBehavior("setAutoReadAloud", buildJsonObject { put("value", enabled) })
}
