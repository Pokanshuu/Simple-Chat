package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** Rust snapshot for `chat_ui::loading_words_sheet`. */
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
 * Compose-facing wrapper around Rust loading-words sheet targets
 * (`chat_ui::loading_words_sheet`, the 29th stateful UI registry).
 *
 * `LoadingWordsPage` previously kept two `rememberSaveable` `String?` fields:
 * - [editingWord]: `null` closed, `""` add mode, otherwise the word being edited;
 * - [deletingWord]: word awaiting delete confirmation (`null` closed).
 *
 * Rust owns both targets (mutually exclusive; restore conflict keeps the edit
 * target). Word list, normalization, validation, text input and persistence
 * stay with Compose / `SettingsStore`. Use through
 * `rememberSaveable(saver = LoadingWordsSheetController.saver)`.
 */
class LoadingWordsSheetController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    var state: LoadingWordsSheetStateDto by mutableStateOf(LoadingWordsSheetStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "LoadingWordsSheetController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Loading-words sheet targets live in Rust and are not duplicated in Kotlin."
        }
        val created = NativeCore.loadingWordsSheetNew(restoreJson)
        check(created != 0L) {
            "NativeCore.loadingWordsSheetNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.loadingWordsSheetSnapshot(created)
                ?: error("NativeCore.loadingWordsSheetSnapshot returned null for a fresh handle")
            state = LoadingWordsSheetJson.decodeFromString(LoadingWordsSheetStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.loadingWordsSheetFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** `null` closed, `""` add mode, otherwise the word being edited. */
    val editingWord: String? get() = state.editingWord

    /** Word awaiting delete confirmation, or `null`. */
    val deletingWord: String? get() = state.deletingWord

    fun dispatch(eventJson: String): LoadingWordsSheetStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.loadingWordsSheetDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = LoadingWordsSheetJson.decodeFromString(LoadingWordsSheetStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    private fun wordEvent(type: String, word: String): LoadingWordsSheetStateDto? = dispatch(
        buildJsonObject {
            put("type", type)
            put("word", word)
        }.toString(),
    )

    /** Open the text-input dialog for [word]; empty string opens add mode. */
    fun editWord(word: String): LoadingWordsSheetStateDto? = wordEvent("editWord", word)

    /** Open delete confirmation for [word] (blank drops the target). */
    fun deleteWord(word: String): LoadingWordsSheetStateDto? = wordEvent("deleteWord", word)

    /** Dismiss the add/edit word dialog. */
    fun closeEdit(): LoadingWordsSheetStateDto? = dispatch("""{"type":"closeEdit"}""")

    /** Dismiss the delete confirmation. */
    fun closeDelete(): LoadingWordsSheetStateDto? = dispatch("""{"type":"closeDelete"}""")

    /** Clear both targets while keeping the handle usable. */
    fun reset(): LoadingWordsSheetStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.loadingWordsSheetSnapshot(current) else null
        snapshot ?: LoadingWordsSheetJson.encodeToString(LoadingWordsSheetStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = LoadingWordsSheetStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.loadingWordsSheetFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): LoadingWordsSheetController = LoadingWordsSheetController(savedJson)

        val saver: Saver<LoadingWordsSheetController, String> = Saver(
            save = { it.saveJson() },
            restore = { LoadingWordsSheetController.restore(it) },
        )
    }
}
