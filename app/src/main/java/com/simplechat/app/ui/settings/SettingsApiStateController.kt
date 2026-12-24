package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** Rust snapshot for `chat_ui::settings_api_state`. */
@Serializable
data class SettingsApiStateDto(
    val testing: Boolean = false,
    val testResult: String? = null,
    val profileError: String? = null,
    val savingService: Boolean = false,
)

internal val SettingsApiStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust API connection-test / service-save
 * feedback state (`chat_ui::settings_api_state`, the 28th stateful registry).
 *
 * Rust owns `testing`, `testResult`, `profileError` and `savingService` and
 * their transitions. Compose still owns the network call/store mutation,
 * staleness checks, coroutine scope, formatted message strings and rendering.
 */
class SettingsApiStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    var state: SettingsApiStateDto by mutableStateOf(SettingsApiStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SettingsApiStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). API test/service feedback state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.settingsApiStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.settingsApiStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.settingsApiStateSnapshot(created)
                ?: error("NativeCore.settingsApiStateSnapshot returned null for a fresh handle")
            state = SettingsApiStateJson.decodeFromString(SettingsApiStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.settingsApiStateFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val testing: Boolean get() = state.testing
    val testResult: String? get() = state.testResult
    val profileError: String? get() = state.profileError
    val savingService: Boolean get() = state.savingService

    fun dispatch(eventJson: String): SettingsApiStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.settingsApiStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SettingsApiStateJson.decodeFromString(SettingsApiStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Start a connection test: in-flight true, stale test result cleared. */
    fun beginTest(): SettingsApiStateDto? = dispatch("""{"type":"beginTest"}""")

    /**
     * Finish a connection test: clears in-flight; a non-blank [result] sets
     * the test message and a non-blank [error] sets the profile error.
     * Omitted/null values leave the respective message untouched.
     */
    fun finishTest(result: String? = null, error: String? = null): SettingsApiStateDto? = dispatch(
        buildJsonObject {
            put("type", "finishTest")
            put("result", result?.let(::JsonPrimitive) ?: JsonNull)
            put("error", error?.let(::JsonPrimitive) ?: JsonNull)
        }.toString(),
    )

    /** Set a profile mutation/test exception message (blank clears it). */
    fun failProfile(message: String): SettingsApiStateDto? = dispatch(
        buildJsonObject {
            put("type", "failProfile")
            put("message", message)
        }.toString(),
    )

    fun clearProfileError(): SettingsApiStateDto? = dispatch("""{"type":"clearProfileError"}""")

    fun clearTestResult(): SettingsApiStateDto? = dispatch("""{"type":"clearTestResult"}""")

    /** Clear both test result and profile error messages. */
    fun clearFeedback(): SettingsApiStateDto? = dispatch("""{"type":"clearFeedback"}""")

    /** Service auto-save in-flight indicator (`onSavingChange`). */
    fun setSaving(value: Boolean): SettingsApiStateDto? = dispatch(
        buildJsonObject {
            put("type", "setSaving")
            put("value", value)
        }.toString(),
    )

    /** Clear all indicators while keeping the handle usable. */
    fun reset(): SettingsApiStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.settingsApiStateSnapshot(current) else null
        snapshot ?: SettingsApiStateJson.encodeToString(SettingsApiStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = SettingsApiStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.settingsApiStateFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): SettingsApiStateController = SettingsApiStateController(savedJson)

        val saver: Saver<SettingsApiStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsApiStateController.restore(it) },
        )
    }
}
