package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Result line of an image API connection test. */
@Serializable
data class ServiceTestStatusDto(
    val message: String = "",
    val failed: Boolean = false,
)

/** Snapshot of the service API page workflow state. */
@Serializable
data class ServiceFormStateDto(
    val testing: Boolean = false,
    val testStatus: ServiceTestStatusDto? = null,
    val pickingModel: Boolean = false,
    val editingModel: Boolean = false,
    val editingKey: Boolean = false,
    val error: String? = null,
    val errorAttempt: Int = 0,
    val backInProgress: Boolean = false,
)

internal val ServiceFormStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the service API page workflow state (formerly
 * Rust `chat_ui::service_form_state`).
 *
 * The state machine lives in Kotlin ([ServiceFormStateMachine.kt]): the
 * controller owns `testing` / `testStatus`, the model-picker, manual-model and
 * key-editor targets, `error` / `errorAttempt` and `backInProgress`, and their
 * transitions. Drafts, secrets, text inputs, `SettingsStore` writes,
 * `ImageGenerationApi` calls, formatted error strings and UI stay at the call
 * sites.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the workflow state like the old handle release did.
 */
class ServiceFormStateController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. Corrupt/incompatible restore JSON falls back to defaults. */
    var state: ServiceFormStateDto by mutableStateOf(
        if (restoreJson == null) {
            ServiceFormStateDto()
        } else {
            decodeServiceFormState(restoreJson) ?: ServiceFormStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val testing: Boolean get() = state.testing
    val testStatus: ServiceTestStatusDto? get() = state.testStatus
    val pickingModel: Boolean get() = state.pickingModel
    val editingModel: Boolean get() = state.editingModel
    val editingKey: Boolean get() = state.editingKey
    val error: String? get() = state.error
    val errorAttempt: Int get() = state.errorAttempt
    val backInProgress: Boolean get() = state.backInProgress

    /**
     * Applies one JSON event (`beginTest` / `finishTest` / `clearTestStatus` /
     * dialog events / `beginBack` / `failBack` / `cancelBack` / `clearError` /
     * `reset` / `close`) and publishes the result. Malformed events return
     * `null` without changing [state].
     */
    fun dispatch(eventJson: String): ServiceFormStateDto? {
        if (isClosed) return null
        val event = parseServiceFormEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: ServiceFormEvent): ServiceFormStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    fun beginTest(): ServiceFormStateDto? = publish(ServiceFormEvent.BeginTest)

    /** Finish a test; a null status (cancellation) only clears testing. */
    fun finishTest(status: ServiceTestStatusDto? = null): ServiceFormStateDto? =
        publish(ServiceFormEvent.FinishTest(status))

    /** Clear the test result when connection inputs change. */
    fun clearTestStatus(): ServiceFormStateDto? = publish(ServiceFormEvent.ClearTestStatus)

    fun openModelPicker(): ServiceFormStateDto? = publish(ServiceFormEvent.OpenModelPicker)
    fun closeModelPicker(): ServiceFormStateDto? = publish(ServiceFormEvent.CloseModelPicker)
    fun openManualModel(): ServiceFormStateDto? = publish(ServiceFormEvent.OpenManualModel)
    fun closeManualModelToPicker(): ServiceFormStateDto? = publish(ServiceFormEvent.CloseManualModelToPicker)
    fun finishManualModel(): ServiceFormStateDto? = publish(ServiceFormEvent.FinishManualModel)
    fun openKeyEditor(): ServiceFormStateDto? = publish(ServiceFormEvent.OpenKeyEditor)
    fun closeKeyEditor(): ServiceFormStateDto? = publish(ServiceFormEvent.CloseKeyEditor)

    /** Back auto-save starts (guards double Back). */
    fun beginBack(): ServiceFormStateDto? = publish(ServiceFormEvent.BeginBack)

    /** Back auto-save failed: sets error, bumps errorAttempt, clears back progress. */
    fun failBack(message: String): ServiceFormStateDto? = publish(ServiceFormEvent.FailBack(message))

    /** Cancelled back save: clears only the in-progress guard. */
    fun cancelBack(): ServiceFormStateDto? = publish(ServiceFormEvent.CancelBack)

    fun clearError(): ServiceFormStateDto? = publish(ServiceFormEvent.ClearError)

    fun reset(): ServiceFormStateDto? = publish(ServiceFormEvent.Reset)

    fun saveJson(): String = ServiceFormStateJson.encodeToString(ServiceFormStateDto.serializer(), state)

    /** Stops accepting events and clears the workflow state. Idempotent. */
    override fun close() {
        isClosed = true
        state = ServiceFormStateDto()
    }

    companion object {
        fun restore(savedJson: String?): ServiceFormStateController = ServiceFormStateController(savedJson)

        val saver: Saver<ServiceFormStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { ServiceFormStateController.restore(it) },
        )
    }
}
