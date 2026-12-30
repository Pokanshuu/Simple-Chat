package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the loading-words sheet dialog targets. */
@Serializable
data class LoadingWordsSheetStateDto(
    val editingWord: String? = null,
    val deletingWord: String? = null,
)

internal val LoadingWordsSheetJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for loading-words sheet targets (formerly Rust
 * `chat_ui::loading_words_sheet`).
 *
 * The state machine lives in Kotlin ([LoadingWordsSheetStateMachine.kt]):
 * - [editingWord]: `null` closed, `""` add mode, otherwise the word being edited;
 * - [deletingWord]: word awaiting delete confirmation (`null` closed).
 *
 * The two targets are mutually exclusive and a restored conflict keeps the
 * edit target. Word-list data, normalization, validation, text input and
 * persistence stay with Compose / `SettingsStore`. Use through
 * `rememberSaveable(saver = LoadingWordsSheetController.saver)`.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the targets like the old handle release did.
 */
class LoadingWordsSheetController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. Corrupt/incompatible restore JSON falls back to defaults. */
    var state: LoadingWordsSheetStateDto by mutableStateOf(
        if (restoreJson == null) {
            LoadingWordsSheetStateDto()
        } else {
            decodeLoadingWordsSheetState(restoreJson) ?: LoadingWordsSheetStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    /** `null` closed, `""` add mode, otherwise the word being edited. */
    val editingWord: String? get() = state.editingWord

    /** Word awaiting delete confirmation, or `null`. */
    val deletingWord: String? get() = state.deletingWord

    /**
     * Applies one JSON event (`editWord` / `deleteWord` / `closeEdit` /
     * `closeDelete` / `reset` / `close`) and publishes the result. Malformed
     * events return `null` without changing [state].
     */
    fun dispatch(eventJson: String): LoadingWordsSheetStateDto? {
        if (isClosed) return null
        val event = parseLoadingWordsSheetEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: LoadingWordsSheetEvent): LoadingWordsSheetStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** Open the text-input dialog for [word]; empty string opens add mode. */
    fun editWord(word: String): LoadingWordsSheetStateDto? =
        publish(LoadingWordsSheetEvent.EditWord(word))

    /** Open delete confirmation for [word] (blank drops the target). */
    fun deleteWord(word: String): LoadingWordsSheetStateDto? =
        publish(LoadingWordsSheetEvent.DeleteWord(word))

    /** Dismiss the add/edit word dialog. */
    fun closeEdit(): LoadingWordsSheetStateDto? = publish(LoadingWordsSheetEvent.CloseEdit)

    /** Dismiss the delete confirmation. */
    fun closeDelete(): LoadingWordsSheetStateDto? = publish(LoadingWordsSheetEvent.CloseDelete)

    /** Clear both targets while keeping the controller usable. */
    fun reset(): LoadingWordsSheetStateDto? = publish(LoadingWordsSheetEvent.Reset)

    fun saveJson(): String = LoadingWordsSheetJson.encodeToString(LoadingWordsSheetStateDto.serializer(), state)

    /** Stops accepting events and clears both targets. Idempotent. */
    override fun close() {
        isClosed = true
        state = LoadingWordsSheetStateDto()
    }

    companion object {
        fun restore(savedJson: String?): LoadingWordsSheetController = LoadingWordsSheetController(savedJson)

        val saver: Saver<LoadingWordsSheetController, String> = Saver(
            save = { it.saveJson() },
            restore = { LoadingWordsSheetController.restore(it) },
        )
    }
}
