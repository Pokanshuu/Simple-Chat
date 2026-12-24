package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.Closeable

/** Result line of an image API connection test. */
@Serializable
data class ServiceTestStatusDto(
    val message: String = "",
    val failed: Boolean = false,
)

/** Rust snapshot for `chat_ui::service_form_state`. */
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
 * Compose-facing wrapper around Rust service API page workflow state
 * (`chat_ui::service_form_state`, the 34th stateful UI registry).
 *
 * ImageGenApiPage / ServiceApiForm keep their text drafts, secrets and paths
 * as Compose inputs; Rust owns test progress/result, model/key dialog targets,
 * error/errorAttempt and Back auto-save progress. Store writes, network calls,
 * formatted error text and UI remain at the call sites.
 */
class ServiceFormStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: ServiceFormStateDto by mutableStateOf(ServiceFormStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ServiceFormStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Service form workflow state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.serviceFormStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.serviceFormStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.serviceFormStateSnapshot(created)
                ?: error("NativeCore.serviceFormStateSnapshot returned null for a fresh handle")
            state = ServiceFormStateJson.decodeFromString(ServiceFormStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.serviceFormStateFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val testing: Boolean get() = state.testing
    val testStatus: ServiceTestStatusDto? get() = state.testStatus
    val pickingModel: Boolean get() = state.pickingModel
    val editingModel: Boolean get() = state.editingModel
    val editingKey: Boolean get() = state.editingKey
    val error: String? get() = state.error
    val errorAttempt: Int get() = state.errorAttempt
    val backInProgress: Boolean get() = state.backInProgress

    fun dispatch(eventJson: String): ServiceFormStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.serviceFormStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ServiceFormStateJson.decodeFromString(ServiceFormStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    fun beginTest(): ServiceFormStateDto? = dispatch("""{"type":"beginTest"}""")

    /** Finish a test; a null status (cancellation) only clears testing. */
    fun finishTest(status: ServiceTestStatusDto? = null): ServiceFormStateDto? = dispatch(
        buildJsonObject {
            put("type", "finishTest")
            if (status == null) {
                put("status", JsonNull)
            } else {
                putJsonObject("status") {
                    put("message", status.message)
                    put("failed", status.failed)
                }
            }
        }.toString(),
    )

    /** Clear the test result when connection inputs change. */
    fun clearTestStatus(): ServiceFormStateDto? = dispatch("""{"type":"clearTestStatus"}""")

    fun openModelPicker(): ServiceFormStateDto? = dispatch("""{"type":"openModelPicker"}""")
    fun closeModelPicker(): ServiceFormStateDto? = dispatch("""{"type":"closeModelPicker"}""")
    fun openManualModel(): ServiceFormStateDto? = dispatch("""{"type":"openManualModel"}""")
    fun closeManualModelToPicker(): ServiceFormStateDto? = dispatch("""{"type":"closeManualModelToPicker"}""")
    fun finishManualModel(): ServiceFormStateDto? = dispatch("""{"type":"finishManualModel"}""")
    fun openKeyEditor(): ServiceFormStateDto? = dispatch("""{"type":"openKeyEditor"}""")
    fun closeKeyEditor(): ServiceFormStateDto? = dispatch("""{"type":"closeKeyEditor"}""")

    /** Back auto-save starts (guards double Back). */
    fun beginBack(): ServiceFormStateDto? = dispatch("""{"type":"beginBack"}""")

    /** Back auto-save failed: sets error, bumps errorAttempt, clears back progress. */
    fun failBack(message: String): ServiceFormStateDto? = dispatch(
        buildJsonObject {
            put("type", "failBack")
            put("message", message)
        }.toString(),
    )

    /** Cancelled back save: clears only the in-progress guard. */
    fun cancelBack(): ServiceFormStateDto? = dispatch("""{"type":"cancelBack"}""")

    fun clearError(): ServiceFormStateDto? = dispatch("""{"type":"clearError"}""")

    fun reset(): ServiceFormStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.serviceFormStateSnapshot(current) else null
        snapshot ?: ServiceFormStateJson.encodeToString(ServiceFormStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ServiceFormStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.serviceFormStateFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): ServiceFormStateController = ServiceFormStateController(savedJson)

        val saver: Saver<ServiceFormStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { ServiceFormStateController.restore(it) },
        )
    }
}
