package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.RemoteModelMetadata
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable

@Serializable
data class StoredCatalogInputDto(
    val providerKind: String = "DEEPSEEK",
    val modelIds: List<String> = emptyList(),
    val modelContextWindows: Map<String, Int> = emptyMap(),
    val modelMetadata: Map<String, RemoteModelMetadata> = emptyMap(),
    val modelOverrides: Map<String, ModelCapabilityOverride> = emptyMap(),
)

@Serializable
data class ChatStoredSettingsSnapshotDto(
    val settings: StoredSettings = StoredSettings(),
    val hasKey: Boolean = false,
    val providerKind: String = "DEEPSEEK",
    val apiStyle: String = "ANTHROPIC",
    val endpointChanged: Boolean = false,
    val catalogChanged: Boolean = false,
    val catalogInput: StoredCatalogInputDto = StoredCatalogInputDto(),
)

@Serializable
private data class PublishStoredSettingsEvent(
    val type: String = "publish",
    val settings: StoredSettings,
)

@Serializable
private data class StoredSettingsCommandEvent(val type: String)

internal val StoredSettingsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Rust-owned `StoredSettings` root snapshot for `ChatViewModel`
 * (`chat_ui::chat_stored_settings_state`).
 *
 * SettingsStore remains the Android DataStore adapter and emits the full
 * settings object. `publish` is the intent boundary: Rust validates/keeps the
 * snapshot and returns endpoint/catalog transition flags plus the exact model
 * catalog inputs. Kotlin only decodes that snapshot into the existing
 * `@Serializable StoredSettings` value type for rendering/request wiring.
 * `state` is the Compose observation mirror of the Rust snapshot, not a
 * second owner: every write goes through the Rust handle.
 */
class ChatStoredSettingsStateController(
    initial: StoredSettings? = null,
    restoreJson: String? = null,
) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatStoredSettingsSnapshotDto by mutableStateOf(ChatStoredSettingsSnapshotDto())
        private set

    val stored: StoredSettings get() = state.settings
    val hasKey: Boolean get() = state.hasKey

    /** Adapter for Kotlin call sites that still switch on the enum. */
    val providerKind: ProviderKind
        get() = when (state.providerKind) {
            "OPENCODE_GO" -> ProviderKind.OPENCODE_GO
            "CUSTOM" -> ProviderKind.CUSTOM
            else -> ProviderKind.DEEPSEEK
        }

    /** Protocol selected by Rust from provider + base URL + configured style. */
    val apiStyle: ApiStyle
        get() = when (state.apiStyle) {
            "OPENAI" -> ApiStyle.OPENAI
            "OPENAI_RESPONSES" -> ApiStyle.OPENAI_RESPONSES
            else -> ApiStyle.ANTHROPIC
        }

    init {
        check(NativeCore.enabled) {
            "ChatStoredSettingsStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatStoredSettingsNew(restoreJson)
        check(created != 0L) { "NativeCore.chatStoredSettingsNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatStoredSettingsSnapshot(created)
                ?: error("NativeCore.chatStoredSettingsSnapshot returned null for a fresh handle")
            state = StoredSettingsJson.decodeFromString(ChatStoredSettingsSnapshotDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatStoredSettingsFree(created)
            throw failure
        }
        handle = created
        if (restoreJson == null && initial != null) publish(initial)
    }

    /** Publish the latest settings snapshot from the SettingsStore adapter. */
    fun publish(value: StoredSettings): ChatStoredSettingsSnapshotDto? = dispatch(
        StoredSettingsJson.encodeToString(PublishStoredSettingsEvent(settings = value)),
    )

    fun reset(): ChatStoredSettingsSnapshotDto? =
        dispatch(StoredSettingsJson.encodeToString(StoredSettingsCommandEvent(type = "reset")))

    private fun dispatch(eventJson: String): ChatStoredSettingsSnapshotDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatStoredSettingsDispatch(current, eventJson) ?: return@synchronized null
        val next = StoredSettingsJson.decodeFromString(ChatStoredSettingsSnapshotDto.serializer(), snapshot)
        state = next
        next
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatStoredSettingsFree(current)
    }
}
