package com.simplechat.app.ui.settings

/**
 * Pure Kotlin settings-navigation state machine (formerly Rust
 * `chat_ui::settings_nav::SettingsNavState`).
 *
 * The state is the [SettingsNavStateDto] snapshot published by
 * [SettingsNavController]: the current [SettingsPage] wire id, the remembered
 * API-profile editor id and the service-page visit counter. Rendering metadata
 * (`SettingsPage` titles/order/parent/depth), page routing, `previousPage()` /
 * `requestBack()` early-outs, `onBack` and `savingService` side effects all
 * stay in Compose.
 *
 * Invariants (checked by [invariantsHold], enforced by [normalized] after every
 * event and restore):
 * 1. `editingProfileId` is `null` or non-blank; blank ids normalize to `null`
 *    and non-blank ids are kept verbatim (not trimmed).
 * 2. `page == "api_profile"` implies a remembered profile id; otherwise the
 *    state normalizes to `"api_profiles"` (the profile list).
 * 3. `editingProfileId` is not tied to the current page: leaving the editor
 *    keeps it remembered until another [SettingsNavEvent.OpenProfile] replaces
 *    it.
 * 4. `serviceVisit` only increases, by exactly one per accepted
 *    [SettingsNavEvent.OpenService], and saturates at [Int.MAX_VALUE] (the DTO
 *    uses `Int`; the former Rust counter was `u32`). It never decreases.
 */

/** One settings-navigation intent (formerly `chat_ui::settings_nav::SettingsNavEvent`). */
internal sealed interface SettingsNavEvent {
    /** Switch to a page; the remembered profile id and visit counter are untouched. */
    data class Open(val page: SettingsPage) : SettingsNavEvent

    /** Remember a profile id and open the editor; blank ids are ignored. */
    data class OpenProfile(val id: String) : SettingsNavEvent

    /** Bump the visit counter and switch to a page. */
    data class OpenService(val page: SettingsPage) : SettingsNavEvent

    /** Go to the current page's parent, or stay at root. */
    data object Back : SettingsNavEvent
}

/** Strict wire-id lookup: unknown ids return `null` instead of falling back to root. */
internal fun settingsPageFromWireOrNull(wire: String): SettingsPage? =
    SettingsPage.entries.firstOrNull { it.wire == wire }

/**
 * Repairs every invariant deterministically: blank profile ids become `null`,
 * `api_profile` without a remembered id falls back to `api_profiles`, unknown
 * page wire ids fall back to root and a negative visit counter is clamped to 0.
 */
internal fun SettingsNavStateDto.normalized(): SettingsNavStateDto {
    var next = this
    if (next.editingProfileId != null && next.editingProfileId.trim().isEmpty()) {
        next = next.copy(editingProfileId = null)
    }
    if (next.serviceVisit < 0) {
        next = next.copy(serviceVisit = 0)
    }
    val page = settingsPageFromWireOrNull(next.page)
    if (page == null) {
        next = next.copy(page = SettingsPage.ROOT.wire)
    } else if (page == SettingsPage.API_PROFILE && next.editingProfileId == null) {
        next = next.copy(page = SettingsPage.API_PROFILES.wire)
    }
    return next
}

/** Checks every invariant documented at the top of this file. */
internal fun SettingsNavStateDto.invariantsHold(): Boolean {
    val profileIdShape = editingProfileId == null || editingProfileId.trim().isNotEmpty()
    val pageIsKnown = settingsPageFromWireOrNull(page) != null
    val profilePageHasId = page != SettingsPage.API_PROFILE.wire || editingProfileId != null
    return profileIdShape && pageIsKnown && profilePageHasId
}

/**
 * Pure transition: returns the state after [event] without mutating this
 * snapshot. The input and result are normalized, so [invariantsHold] always
 * holds afterwards.
 */
internal fun SettingsNavStateDto.apply(event: SettingsNavEvent): SettingsNavStateDto {
    val base = normalized()
    val next = when (event) {
        is SettingsNavEvent.Open -> base.copy(page = event.page.wire)
        is SettingsNavEvent.OpenProfile -> if (event.id.trim().isEmpty()) {
            base
        } else {
            base.copy(editingProfileId = event.id, page = SettingsPage.API_PROFILE.wire)
        }
        is SettingsNavEvent.OpenService -> base.copy(
            serviceVisit = if (base.serviceVisit == Int.MAX_VALUE) Int.MAX_VALUE else base.serviceVisit + 1,
            page = event.page.wire,
        )
        SettingsNavEvent.Back -> base.copy(
            page = (settingsPageFromWireOrNull(base.page)?.parent ?: SettingsPage.ROOT).wire,
        )
    }
    return next.normalized()
}

/**
 * Parses one event JSON object, mirroring the former serde event shape:
 * `{"type":"open","page":"..."}`, `{"type":"openProfile","id":"..."}`,
 * `{"type":"openService","page":"..."}` or `{"type":"back"}`. Unknown fields
 * are ignored; unknown types, unknown page ids, missing/wrong-typed fields and
 * malformed/non-object JSON return `null` without changing any state.
 */
internal fun parseSettingsNavEvent(eventJson: String): SettingsNavEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "open" -> {
            val page = settingsPageFromWireOrNull(obj.stringField("page") ?: return null) ?: return null
            SettingsNavEvent.Open(page)
        }
        "openProfile" -> SettingsNavEvent.OpenProfile(obj.stringField("id") ?: return null)
        "openService" -> {
            val page = settingsPageFromWireOrNull(obj.stringField("page") ?: return null) ?: return null
            SettingsNavEvent.OpenService(page)
        }
        "back" -> SettingsNavEvent.Back
        else -> null
    }
}

/**
 * Decodes a saved snapshot and repairs it to satisfy the invariants. Blank
 * input returns defaults; malformed/non-object JSON, wrong field types,
 * unknown page ids, out-of-range integers and negative visit counters return
 * `null` (the controller then starts from defaults). Unknown fields are
 * ignored and missing fields take their defaults.
 */
internal fun decodeSettingsNavState(savedJson: String): SettingsNavStateDto? {
    if (savedJson.trim().isEmpty()) return SettingsNavStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val page = obj.stringFieldOrDefault("page", SettingsPage.ROOT.wire) ?: return null
    if (settingsPageFromWireOrNull(page) == null) return null
    val editingProfileId = when (val field = obj.optionalStringField("editingProfileId")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val serviceVisit = obj.strictIntFieldOrDefault("serviceVisit", 0) ?: return null
    return SettingsNavStateDto(
        page = page,
        editingProfileId = editingProfileId,
        serviceVisit = serviceVisit,
    ).normalized()
}
