package com.simplechat.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.ui.shell.ShellRoute
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Immutable snapshot of the root page-layer mount lifecycle (formerly
 * `chat_ui::page_layers::PageLayersState`).
 *
 * - [overlayShowing] — an overlay route is currently presented;
 * - [overlayIsFavorites] — which overlay is presented (kept after hiding,
 *   matching the old close path that only cleared `overlayShowing`);
 * - [settingsMounted] / [favoritesMounted] — the layer has been composed at
 *   least once (opened or warmed while chat was idle).
 *
 * Field order and defaults match the former Rust struct: the default DTO
 * encodes byte-identically to `{"overlayShowing":false,"overlayIsFavorites":
 * false,"settingsMounted":false,"favoritesMounted":false}` (locked by
 * `RootPageLayersControllerTest`), so saved state restores.
 */
@Serializable
data class PageLayersStateDto(
    val overlayShowing: Boolean = false,
    val overlayIsFavorites: Boolean = false,
    val settingsMounted: Boolean = false,
    val favoritesMounted: Boolean = false,
)

/**
 * JSON dialect of saved snapshots ([RootPageLayersController.saveJson] /
 * restore). `encodeDefaults` keeps all four flags on the wire (byte-identical
 * to the former Rust snapshot); `ignoreUnknownKeys` lets a running build read
 * snapshots written after new fields were added.
 */
internal val PageLayersJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** One root page-layer intent (formerly `chat_ui::page_layers::PageLayersEvent`). */
internal sealed interface PageLayersEvent {
    /** Initial flags for the startup/restored route. */
    data class Initialize(val route: ShellRoute) : PageLayersEvent

    /** Present an overlay for a non-chat route (`chat` is ignored). */
    data class OpenOverlay(val route: ShellRoute) : PageLayersEvent

    /** Hide the overlay, keeping the last overlay kind and mount flags. */
    data object CloseOverlay : PageLayersEvent

    /** First idle warm-up step: mount Settings only while no overlay is showing. */
    data object WarmSettings : PageLayersEvent

    /** Second idle warm-up step: mount Favorites. */
    data object WarmFavorites : PageLayersEvent

    /** Clear all flags back to the default chat state. */
    data object Reset : PageLayersEvent

    /** Former `close` event: same as [Reset] (no native handle to release). */
    data object Close : PageLayersEvent
}

/**
 * Pure transition, ported one-for-one from the former Rust
 * `PageLayersState::apply`: the current snapshot is normalized first, the
 * event is applied, and the result is normalized again, so
 * [invariantsHold] always holds afterwards.
 */
internal fun PageLayersStateDto.apply(event: PageLayersEvent): PageLayersStateDto {
    val next = normalized()
    val result = when (event) {
        is PageLayersEvent.Initialize -> forRoute(event.route)
        is PageLayersEvent.OpenOverlay -> when (event.route) {
            ShellRoute.Chat -> next
            ShellRoute.Favorites -> next.copy(
                overlayShowing = true,
                overlayIsFavorites = true,
                favoritesMounted = true,
            )
            ShellRoute.Settings, ShellRoute.ImageSettings, ShellRoute.ApiSettings -> next.copy(
                overlayShowing = true,
                overlayIsFavorites = false,
                settingsMounted = true,
            )
        }
        PageLayersEvent.CloseOverlay -> next.copy(overlayShowing = false)
        PageLayersEvent.WarmSettings -> if (next.overlayShowing) next else next.copy(settingsMounted = true)
        PageLayersEvent.WarmFavorites -> next.copy(favoritesMounted = true)
        PageLayersEvent.Reset, PageLayersEvent.Close -> PageLayersStateDto()
    }
    return result.normalized()
}

/**
 * Normalizes mount guarantees: while an overlay is showing, the layer it
 * belongs to must be marked mounted. Hidden state is preserved as-is (the
 * last overlay kind and the independent mount flags survive).
 */
internal fun PageLayersStateDto.normalized(): PageLayersStateDto = when {
    !overlayShowing -> this
    overlayIsFavorites -> copy(favoritesMounted = true)
    else -> copy(settingsMounted = true)
}

/**
 * Invariant: showing an overlay always implies its layer is mounted:
 * `overlayShowing ⇒ (overlayIsFavorites && favoritesMounted) ||
 * (!overlayIsFavorites && settingsMounted)`.
 */
internal fun PageLayersStateDto.invariantsHold(): Boolean =
    !overlayShowing ||
        (overlayIsFavorites && favoritesMounted) ||
        (!overlayIsFavorites && settingsMounted)

private fun forRoute(route: ShellRoute): PageLayersStateDto = when (route) {
    ShellRoute.Chat -> PageLayersStateDto()
    ShellRoute.Favorites -> PageLayersStateDto(
        overlayShowing = true,
        overlayIsFavorites = true,
        favoritesMounted = true,
    )
    ShellRoute.Settings, ShellRoute.ImageSettings, ShellRoute.ApiSettings -> PageLayersStateDto(
        overlayShowing = true,
        settingsMounted = true,
    )
}

/**
 * Decodes a saved snapshot. Blank input, malformed/non-object JSON and wrong
 * field types fall back to the defaults (the former bridge swallowed restore
 * errors the same way), and a valid snapshot is normalized so a showing
 * overlay always carries its mounted flag.
 */
private fun restorePageLayersState(savedJson: String): PageLayersStateDto {
    if (savedJson.trim().isEmpty()) return PageLayersStateDto()
    return try {
        PageLayersJson.decodeFromString(PageLayersStateDto.serializer(), savedJson).normalized()
    } catch (_: Exception) {
        PageLayersStateDto()
    }
}

/**
 * Compose-facing holder for the root page-layer lifecycle.
 *
 * This used to wrap the Rust `chat_ui::page_layers` state machine behind a JNI
 * handle. The state machine now lives in Kotlin ([PageLayersEvent], [apply],
 * [normalized]) and the controller is a plain state holder: one immutable
 * [PageLayersStateDto] in a Compose `mutableStateOf`, each semantic call
 * applies the pure transition and publishes the result. Nothing here retains
 * an Android `Context`, `ViewModel`, `Activity` or native handle, and the
 * controller is no longer [java.io.Closeable].
 *
 * `RootScreen` keeps chat composed and mounts the Settings/Favorites overlay
 * layers lazily, warming them 350 ms (+120 ms for favorites) after the first
 * chat frame. This controller owns the four mount/presentation flags; Compose
 * still owns the `overlayProgress` Animatable, layer transforms/z-order,
 * SaveableStateHolder pages, and the delayed warm-up effect.
 *
 * ### Lifecycle
 * Create with `rememberSaveable(saver = RootPageLayersController.saver)` (or
 * `remember` for a non-saved lifetime); there is nothing to release. A
 * `null` [restoreJson] starts from the defaults and applies [initialize] for
 * [initialRoute]; any non-null [restoreJson] (including blank or corrupt
 * input) restores instead, falling back to the defaults.
 */
class RootPageLayersController(
    initialRoute: ShellRoute = ShellRoute.Chat,
    restoreJson: String? = null,
) {
    /** Latest immutable snapshot. */
    var state: PageLayersStateDto by mutableStateOf(
        if (restoreJson == null) {
            PageLayersStateDto().apply(PageLayersEvent.Initialize(initialRoute))
        } else {
            restorePageLayersState(restoreJson)
        },
    )
        private set

    val overlayShowing: Boolean get() = state.overlayShowing
    val overlayIsFavorites: Boolean get() = state.overlayIsFavorites
    val settingsMounted: Boolean get() = state.settingsMounted
    val favoritesMounted: Boolean get() = state.favoritesMounted

    /** Applies one typed event and publishes the resulting snapshot. */
    internal fun dispatch(event: PageLayersEvent): PageLayersStateDto {
        val next = state.apply(event)
        state = next
        return next
    }

    /** Initial flags for the startup/restored route. */
    fun initialize(route: ShellRoute): PageLayersStateDto =
        dispatch(PageLayersEvent.Initialize(route))

    /** Present an overlay for a non-chat route and mark its layer mounted (`chat` is ignored). */
    fun openOverlay(route: ShellRoute): PageLayersStateDto =
        dispatch(PageLayersEvent.OpenOverlay(route))

    /** Hide the overlay, keeping the last overlay kind and mount flags. */
    fun closeOverlay(): PageLayersStateDto = dispatch(PageLayersEvent.CloseOverlay)

    /** First idle warm-up step: mount Settings only while no overlay is showing. */
    fun warmSettings(): PageLayersStateDto = dispatch(PageLayersEvent.WarmSettings)

    /** Second idle warm-up step: mount Favorites. */
    fun warmFavorites(): PageLayersStateDto = dispatch(PageLayersEvent.WarmFavorites)

    /** Clear all flags back to the default chat state. */
    fun reset(): PageLayersStateDto = dispatch(PageLayersEvent.Reset)

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Encodes [state]
     * with the camelCase wire dialect documented in [PageLayersJson];
     * round-trips through [restore].
     */
    fun saveJson(): String = PageLayersJson.encodeToString(PageLayersStateDto.serializer(), state)

    companion object {
        /** Restores a controller from [saveJson] output; null, blank or corrupt JSON starts from defaults. */
        fun restore(savedJson: String?): RootPageLayersController =
            RootPageLayersController(restoreJson = savedJson)

        val saver: Saver<RootPageLayersController, String> = Saver(
            save = { it.saveJson() },
            restore = { RootPageLayersController(restoreJson = it) },
        )
    }
}
