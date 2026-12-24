package com.simplechat.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import com.simplechat.app.ui.shell.ShellRoute
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Root page-layer mount flags owned by Rust (`chat_ui::page_layers`).
 * `overlayIsFavorites` keeps the last presented overlay kind while hidden,
 * matching the old effect that only cleared `overlayShowing`.
 */
@Serializable
data class PageLayersStateDto(
    val overlayShowing: Boolean = false,
    val overlayIsFavorites: Boolean = false,
    val settingsMounted: Boolean = false,
    val favoritesMounted: Boolean = false,
)

internal val PageLayersJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust root page-layer lifecycle state
 * (`chat_ui::page_layers`, the 25th stateful UI registry).
 *
 * RootScreen keeps chat composed and mounts the Settings/Favorites overlay
 * layers lazily, warming them 350 ms (+120 ms for favorites) after the first
 * chat frame. This controller owns the four mount/presentation flags; Compose
 * still owns the `overlayProgress` Animatable, layer transforms/z-order,
 * SaveableStateHolder pages, and the delayed warm-up effect.
 */
class RootPageLayersController(
    initialRoute: ShellRoute = ShellRoute.Chat,
    restoreJson: String? = null,
) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    var state: PageLayersStateDto by mutableStateOf(PageLayersStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "RootPageLayersController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Page-layer state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.pageLayersNew(restoreJson)
        check(created != 0L) {
            "NativeCore.pageLayersNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        handle = created
        try {
            val snapshot = NativeCore.pageLayersSnapshot(created)
                ?: error("NativeCore.pageLayersSnapshot returned null for a fresh handle")
            state = PageLayersJson.decodeFromString(PageLayersStateDto.serializer(), snapshot)
            if (restoreJson == null) {
                initialize(initialRoute)
            }
        } catch (failure: Throwable) {
            handle = 0L
            runCatching { NativeCore.pageLayersFree(created) }
            throw failure
        }
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val overlayShowing: Boolean get() = state.overlayShowing
    val overlayIsFavorites: Boolean get() = state.overlayIsFavorites
    val settingsMounted: Boolean get() = state.settingsMounted
    val favoritesMounted: Boolean get() = state.favoritesMounted

    fun dispatch(eventJson: String): PageLayersStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.pageLayersDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = PageLayersJson.decodeFromString(PageLayersStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    private fun routeEvent(type: String, route: ShellRoute): PageLayersStateDto? = dispatch(
        buildJsonObject {
            put("type", type)
            put("route", route.wire)
        }.toString(),
    )

    /** Initial flags for the startup/restored route. */
    fun initialize(route: ShellRoute): PageLayersStateDto? = routeEvent("initialize", route)

    /** Present an overlay for a non-chat route and mark its layer mounted (`chat` is ignored). */
    fun openOverlay(route: ShellRoute): PageLayersStateDto? = routeEvent("openOverlay", route)

    /** Hide the overlay, keeping the last overlay kind and mount flags. */
    fun closeOverlay(): PageLayersStateDto? = dispatch("""{"type":"closeOverlay"}""")

    /** First idle warm-up step: mount Settings only while no overlay is showing. */
    fun warmSettings(): PageLayersStateDto? = dispatch("""{"type":"warmSettings"}""")

    /** Second idle warm-up step: mount Favorites. */
    fun warmFavorites(): PageLayersStateDto? = dispatch("""{"type":"warmFavorites"}""")

    /** Clear all flags back to the default chat state while keeping the handle usable. */
    fun reset(): PageLayersStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.pageLayersSnapshot(current) else null
        snapshot ?: PageLayersJson.encodeToString(PageLayersStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = PageLayersStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.pageLayersFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): RootPageLayersController =
            RootPageLayersController(restoreJson = savedJson)

        val saver: Saver<RootPageLayersController, String> = Saver(
            save = { it.saveJson() },
            restore = { RootPageLayersController(restoreJson = it) },
        )
    }
}
