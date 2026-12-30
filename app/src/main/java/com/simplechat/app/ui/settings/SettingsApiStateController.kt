package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the API connection-test and service auto-save feedback state. */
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
 * Compose-facing holder for API connection-test / service-save feedback state.
 *
 * The state machine lives in Kotlin (`SettingsApiStateMachine.kt`): the
 * controller owns `testing`, `testResult`, `profileError` and `savingService`
 * and their transitions. Compose still owns the network call/store mutation,
 * staleness checks, coroutine scope, formatted message strings and rendering.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the indicators like the old handle release did.
 */
class SettingsApiStateController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. */
    var state: SettingsApiStateDto by mutableStateOf(
        if (restoreJson == null) {
            SettingsApiStateDto()
        } else {
            decodeSettingsApiState(restoreJson) ?: SettingsApiStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val testing: Boolean get() = state.testing
    val testResult: String? get() = state.testResult
    val profileError: String? get() = state.profileError
    val savingService: Boolean get() = state.savingService

    /**
     * Applies one JSON event (`beginTest` / `finishTest` / `failProfile` /
     * `clear*` / `setSaving` / `reset` / `close`) and publishes the result.
     * Malformed events return `null` without changing [state].
     */
    fun dispatch(eventJson: String): SettingsApiStateDto? {
        if (isClosed) return null
        val event = parseSettingsApiEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: SettingsApiEvent): SettingsApiStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** Start a connection test: in-flight true, stale test result cleared. */
    fun beginTest(): SettingsApiStateDto? = publish(SettingsApiEvent.BeginTest)

    /**
     * Finish a connection test: clears in-flight; a non-blank [result] sets
     * the test message and a non-blank [error] sets the profile error.
     * Omitted/null/blank values leave the respective message untouched.
     */
    fun finishTest(result: String? = null, error: String? = null): SettingsApiStateDto? =
        publish(SettingsApiEvent.FinishTest(result = result, error = error))

    /** Set a profile mutation/test exception message (blank clears it). */
    fun failProfile(message: String): SettingsApiStateDto? =
        publish(SettingsApiEvent.FailProfile(message))

    fun clearProfileError(): SettingsApiStateDto? = publish(SettingsApiEvent.ClearProfileError)

    fun clearTestResult(): SettingsApiStateDto? = publish(SettingsApiEvent.ClearTestResult)

    /** Clear both test result and profile error messages. */
    fun clearFeedback(): SettingsApiStateDto? = publish(SettingsApiEvent.ClearFeedback)

    /** Service auto-save in-flight indicator (`onSavingChange`). */
    fun setSaving(value: Boolean): SettingsApiStateDto? = publish(SettingsApiEvent.SetSaving(value))

    /** Clear all indicators while keeping the controller usable. */
    fun reset(): SettingsApiStateDto? = publish(SettingsApiEvent.Reset)

    fun saveJson(): String = SettingsApiStateJson.encodeToString(SettingsApiStateDto.serializer(), state)

    /** Stops accepting events and clears all indicators. Idempotent. */
    override fun close() {
        isClosed = true
        state = SettingsApiStateDto()
    }

    companion object {
        fun restore(savedJson: String?): SettingsApiStateController = SettingsApiStateController(savedJson)

        val saver: Saver<SettingsApiStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsApiStateController.restore(it) },
        )
    }
}
