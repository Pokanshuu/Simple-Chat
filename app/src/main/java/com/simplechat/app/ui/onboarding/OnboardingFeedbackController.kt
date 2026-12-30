package com.simplechat.app.ui.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of onboarding async feedback. */
@Serializable
data class OnboardingFeedbackStateDto(
    val busy: Boolean = false,
    val error: String? = null,
)

internal val OnboardingFeedbackJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for onboarding async feedback (formerly Rust
 * `chat_ui::onboarding_feedback`).
 *
 * `OnboardingScreen` kept `busy` (key verification / backup read / import in
 * flight) and `error` (format/rejection/import message) as Compose fields; the
 * pure Kotlin state machine ([OnboardingFeedbackStateMachine.kt]) owns them
 * now. Network/file/import work, progress flow, temporary pending file and
 * rendered strings/dialogs remain with Compose / `ChatApi` / `ChatRepository`.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the feedback state like the old handle release did.
 */
class OnboardingFeedbackController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. Corrupt/incompatible restore JSON falls back to defaults. */
    var state: OnboardingFeedbackStateDto by mutableStateOf(
        if (restoreJson == null) {
            OnboardingFeedbackStateDto()
        } else {
            decodeOnboardingFeedbackState(restoreJson) ?: OnboardingFeedbackStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val busy: Boolean get() = state.busy
    val error: String? get() = state.error

    /**
     * Applies one JSON event (`begin` / `finish` / `failLocal` / `clearError` /
     * `cancel` / `reset` / `close`) and publishes the result. Malformed events
     * return `null` without changing [state].
     */
    fun dispatch(eventJson: String): OnboardingFeedbackStateDto? {
        if (isClosed) return null
        val event = parseOnboardingFeedbackEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: OnboardingFeedbackEvent): OnboardingFeedbackStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** Start a verification/import attempt: busy=true, error cleared. */
    fun begin(): OnboardingFeedbackStateDto? = publish(OnboardingFeedbackEvent.Begin)

    /**
     * Complete the attempt: busy=false; a non-blank [error] sets the message,
     * while null/blank keeps the existing message (so cancellation/finally
     * only clears busy).
     */
    fun finish(error: String? = null): OnboardingFeedbackStateDto? =
        publish(OnboardingFeedbackEvent.Finish(error))

    /** Set a synchronous error (e.g. key-format pre-check) without touching busy. */
    fun failLocal(message: String): OnboardingFeedbackStateDto? =
        publish(OnboardingFeedbackEvent.FailLocal(message))

    /** Clear the error message (typing a key, going back). */
    fun clearError(): OnboardingFeedbackStateDto? = publish(OnboardingFeedbackEvent.ClearError)

    /** Cancel the in-flight operation: busy=false, existing error kept. */
    fun cancel(): OnboardingFeedbackStateDto? = publish(OnboardingFeedbackEvent.Cancel)

    /** Clear both flags while keeping the controller usable. */
    fun reset(): OnboardingFeedbackStateDto? = publish(OnboardingFeedbackEvent.Reset)

    fun saveJson(): String = OnboardingFeedbackJson.encodeToString(OnboardingFeedbackStateDto.serializer(), state)

    /** Stops accepting events and clears the feedback state. Idempotent. */
    override fun close() {
        isClosed = true
        state = OnboardingFeedbackStateDto()
    }

    companion object {
        fun restore(savedJson: String?): OnboardingFeedbackController = OnboardingFeedbackController(savedJson)

        val saver: Saver<OnboardingFeedbackController, String> = Saver(
            save = { it.saveJson() },
            restore = { OnboardingFeedbackController.restore(it) },
        )
    }
}
