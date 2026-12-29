package com.simplechat.app.data

import com.simplechat.app.net.ProviderKind
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// SettingsStore 的「API 配置档与清空」实现（internal 扩展函数；公开入口见 SettingsStore.kt）。

/** Update a profile without selecting it or changing its recency. */
internal suspend fun SettingsStore.updateApiProfileImpl(id: String, transform: (ApiProfile) -> ApiProfile) {
    preferences.edit { prefs ->
        if (prefs[SettingsStoreKeys.PROFILES] == null && id != "legacy") return@edit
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

internal suspend fun SettingsStore.readApiKeyForProfileImpl(id: String): String {
    val prefs = preferences.data.first()
    if (prefs[SettingsStoreKeys.PROFILES] == null) return if (id == "legacy") readApiKey(prefs) else ""
    val profile = profileGet(id, prefs) ?: return ""
    return profile.apiKeyEncrypted.takeIf { it.isNotBlank() }?.let(SecretBox::decrypt).orEmpty()
}

internal suspend fun SettingsStore.selectApiProfileImpl(id: String) {
    preferences.edit { prefs ->
        check(applyProfilePlan("select", prefs, buildJsonObject { put("id", id) })) {
            "Settings profile selection was rejected"
        }
    }
}

/** Provider picker recalls the last used profile for that provider, including its own key. */
internal suspend fun SettingsStore.selectProviderImpl(provider: ProviderKind) {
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

internal suspend fun SettingsStore.createApiProfileImpl(name: String, copyCurrent: Boolean = false) {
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

internal suspend fun SettingsStore.renameApiProfileImpl(id: String, name: String) {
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

internal suspend fun SettingsStore.deleteApiProfileImpl(id: String) {
    preferences.edit { prefs ->
        if (!applyProfilePlan("delete", prefs, buildJsonObject { put("id", id) })) {
            throw IllegalArgumentException("Cannot delete the last profile")
        }
    }
}

/** 清空全部配置（「删除所有数据」时一并调用）。 */
internal suspend fun SettingsStore.clearImpl() {
    preferences.edit { it.clear() }
}
