package com.simplechat.app.ui.onboarding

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

/** Rust snapshot for `chat_ui::onboarding_feedback`. */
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
 * Compose-facing wrapper around Rust onboarding async feedback
 * (`chat_ui::onboarding_feedback`, the 30th stateful UI registry).
 *
 * `OnboardingScreen` kept `busy` (key verification / backup read / import in
 * flight) and `error` (format/rejection/import message) as Compose fields.
 * Rust owns them now; network/file/import work, progress flow, temporary
 * pending file and rendered strings/dialogs remain with Compose / `ChatApi` /
 * `ChatRepository`.
 */
class OnboardingFeedbackController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: OnboardingFeedbackStateDto by mutableStateOf(OnboardingFeedbackStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "OnboardingFeedbackController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Onboarding feedback state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.onboardingFeedbackNew(restoreJson)
        check(created != 0L) {
            "NativeCore.onboardingFeedbackNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.onboardingFeedbackSnapshot(created)
                ?: error("NativeCore.onboardingFeedbackSnapshot returned null for a fresh handle")
            state = OnboardingFeedbackJson.decodeFromString(OnboardingFeedbackStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.onboardingFeedbackFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val busy: Boolean get() = state.busy
    val error: String? get() = state.error

    fun dispatch(eventJson: String): OnboardingFeedbackStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.onboardingFeedbackDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = OnboardingFeedbackJson.decodeFromString(OnboardingFeedbackStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Start a verification/import attempt: busy=true, error cleared. */
    fun begin(): OnboardingFeedbackStateDto? = dispatch("""{"type":"begin"}""")

    /**
     * Complete the attempt: busy=false; a non-blank [error] sets the message,
     * while null/blank keeps the existing message (so cancellation/finally
     * only clears busy).
     */
    fun finish(error: String? = null): OnboardingFeedbackStateDto? = dispatch(
        buildJsonObject {
            put("type", "finish")
            put("error", error?.let(::JsonPrimitive) ?: JsonNull)
        }.toString(),
    )

    /** Set a synchronous error (e.g. key-format pre-check) without touching busy. */
    fun failLocal(message: String): OnboardingFeedbackStateDto? = dispatch(
        buildJsonObject {
            put("type", "failLocal")
            put("message", message)
        }.toString(),
    )

    /** Clear the error message (typing a key, going back). */
    fun clearError(): OnboardingFeedbackStateDto? = dispatch("""{"type":"clearError"}""")

    /** Cancel the in-flight operation: busy=false, existing error kept. */
    fun cancel(): OnboardingFeedbackStateDto? = dispatch("""{"type":"cancel"}""")

    /** Clear both flags while keeping the handle usable. */
    fun reset(): OnboardingFeedbackStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.onboardingFeedbackSnapshot(current) else null
        snapshot ?: OnboardingFeedbackJson.encodeToString(OnboardingFeedbackStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = OnboardingFeedbackStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.onboardingFeedbackFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): OnboardingFeedbackController = OnboardingFeedbackController(savedJson)

        val saver: Saver<OnboardingFeedbackController, String> = Saver(
            save = { it.saveJson() },
            restore = { OnboardingFeedbackController.restore(it) },
        )
    }
}
