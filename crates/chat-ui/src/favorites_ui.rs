//! Favorites-page UI state: the search-box query, the active folder filter, the
//! generation token that keeps stale favorites-search results from overwriting
//! newer UI state, the grouping / sorting preference ids the page renders, and
//! the set of group keys the user collapsed.
//!
//! `FavoritesViewModel` used to keep all of this in Kotlin next to the
//! `results` payload: `query`, `folderFilter`, a `searchJob` and a
//! `refreshSearch()` that cancelled the previous job and queried Room again;
//! `groupMode` / `sortMode` were two `StateFlow`s mapped from
//! `SettingsStore.flow`; `collapsed` was a `remember { mutableStateMapOf<String,
//! Boolean>() }` inside `FavoritesScreen` (missing key = expanded, only
//! collapsed keys carried state). The search/filter state, the staleness rule,
//! the displayed grouping / sorting ids and the collapsed group keys now live
//! in [`FavoritesUiState`]; Compose still reads the snapshot through the Kotlin
//! `FavoritesUiController`, while `vm.query`, `vm.folderFilter`, `vm.groupMode`,
//! `vm.sortMode` and `vm.results` keep their old shapes.
//!
//! What deliberately stays in Kotlin (data and side effects, not UI state):
//! the Room results payload (`List<FavoriteEntity>?`), calling
//! `searchFavorites`, cancelling the previous coroutine, persisting
//! `groupMode` / `sortMode` to `SettingsStore` and reading the settings flow,
//! and the folder/favorite mutations themselves. `SettingsStore` remains the
//! persisted source of truth for the two preferences: the ViewModel
//! `hydratePreferences` Rust from the settings flow and writes settings on
//! change; Rust never persists anything. The Kotlin `FavoriteGroupMode` /
//! `FavoriteSort` enums stay as the UI mapping; Rust validates the same id
//! lists and the tests cross-check every enum id.
//!
//! Collapsed groups are a pure UI convenience and are **not** persisted in
//! `SettingsStore` (the old map was not saveable either): they live for the
//! lifetime of the `FavoritesViewModel`, so leaving the page and coming back
//! keeps them (the old `remember` map reset on leaving; query/folder filter
//! already persisted this long).
//!
//! Wire format is fixed and covered by tests:
//! - the state uses camelCase fields: `query`, `folderFilter`,
//!   `searchGeneration`, `groupModeId`, `sortModeId`, `collapsedGroupKeys`;
//! - events are internally tagged with `type` and camelCase variant/field
//!   names: `{"type":"updateQuery","value":"needle"}`,
//!   `{"type":"selectFolder","id":"f1"}` (or `"id":null` / omitted),
//!   `{"type":"folderDeleted","id":"f1"}`, `{"type":"refreshSearch"}`,
//!   `{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":"OLDEST"}`,
//!   `{"type":"setGroupMode","id":"FOLDER"}`,
//!   `{"type":"setSortMode","id":"MESSAGE_OLDEST"}`,
//!   `{"type":"toggleGroupCollapsed","key":"CONVERSATION:c1"}` and
//!   `{"type":"clearCollapsedGroups"}`.
//!
//! ## Events
//!
//! - `updateQuery { value }` — the search box changed. The raw value is stored
//!   verbatim (not trimmed) and `searchGeneration` is bumped **even when
//!   `value` equals the stored query**. That is the old behaviour:
//!   `updateQuery(value) { query = value; refreshSearch() }` always cancelled
//!   the in-flight job and started another Room query, so re-submitting the
//!   same text was a real refresh, not a no-op (unlike history search's
//!   `updateQuery`). `folderFilter` is untouched. The caller starts exactly
//!   one search for the returned generation; it must not also call
//!   `refreshSearch`, or one keystroke would consume two generations.
//! - `selectFolder { id }` — the folder chip changed. Sets `folderFilter` to
//!   `id` (`null` / omitted = "all favorites"). A blank id (empty or
//!   whitespace-only) normalizes to `None`; non-blank ids are kept verbatim
//!   so they still compare equal to stored folder ids. Consumes **no**
//!   generation: the old `selectFolder(id) { folderFilter = id }` never
//!   re-queried, it only filtered the already-loaded list locally, and an
//!   in-flight search for the same query stays valid.
//! - `folderDeleted { id }` — a folder was removed from the database. If the
//!   active filter is exactly `id`, the filter falls back to `None` ("all");
//!   a filter for a different folder is kept. `searchGeneration` is always
//!   bumped (whether or not the filter matched), because the old
//!   `deleteFolder` cleared the dangling filter and then called
//!   `refreshSearch()`; requests started before the deletion are stale from
//!   this instant on. `query` is untouched. The ViewModel still calls
//!   `refreshSearch` right afterwards, which bumps the generation once more;
//!   only that last generation launches the replacement search.
//! - `refreshSearch` — re-run the current query without changing it or the
//!   folder filter (favorite/folder/note mutations and folder deletion do
//!   this). Always bumps `searchGeneration`, even on a blank query, so every
//!   earlier in-flight answer is invalidated and any `results` payload it
//!   could still write is rejected.
//! - `hydratePreferences { groupModeId, sortModeId }` — the settings flow
//!   arrived (initial read, own write echo, or an external settings edit).
//!   Each field is applied independently: a valid id is adopted, while a
//!   missing, blank or unknown id falls back to that field's **default**
//!   (`CONVERSATION` / `NEWEST`) so a garbage stored value can never leave an
//!   invalid id in the snapshot. It never touches `query`, `folderFilter` or
//!   `searchGeneration`, and it does not write anything back: persisting the
//!   choice is Kotlin's job, so a hydrated value can never echo into a loop.
//!   Hydrating the values already stored is a true no-op.
//! - `setGroupMode { id }` — the user picked a grouping mode. `id` must be one
//!   of `CONVERSATION` / `FOLDER`; any other value (wrong case, padding,
//!   blank, unknown) is **ignored** and the state stays untouched. An accepted
//!   id only updates `groupModeId`; it never touches the query, the folder
//!   filter or the generation.
//! - `setSortMode { id }` — the user picked a sort order. `id` must be one of
//!   `NEWEST` / `OLDEST` / `MESSAGE_NEWEST` / `MESSAGE_OLDEST`; anything else
//!   is ignored. An accepted id only updates `sortModeId`; it never touches
//!   the query, the folder filter or the generation.
//! - `toggleGroupCollapsed { key }` — the user tapped a group header. The page
//!   keys groups by `"${groupMode.id}:${group.key}"` (for example
//!   `"CONVERSATION:c1"`, `"FOLDER:f1"` or `"FOLDER:__unfiled__"`), and the
//!   old map only ever carried the "collapsed" state (`missing`/`true` both
//!   rendered expanded), so this state is a list of collapsed keys, not a
//!   boolean map. A non-blank key already present is **removed** (expanded
//!   again); a non-blank key absent is **appended** (collapsed), keeping the
//!   first-collapse order of the remaining/present keys. A blank or
//!   whitespace-only key is **ignored** and the state stays untouched;
//!   non-blank keys are kept verbatim (they are opaque composite keys, not
//!   trimmed) so only the exact same key toggles. It never touches the query,
//!   folder filter, preferences or generation.
//! - `clearCollapsedGroups` — expand every group at once (empty the list).
//!   Optional convenience event; the page does not call it (the old map was
//!   never cleared on filter/group/search changes either), but it keeps the
//!   state machine complete and lets a caller reset collapse state. It only
//!   empties `collapsedGroupKeys` and never bumps the generation.
//!
//! ## Invariants (enforced by [`FavoritesUiState::normalized`] after every
//! event and restore)
//!
//! 1. `folder_filter` is `None` or non-blank: `Some("")` and `Some("   ")`
//!    normalize to `None`; non-blank ids are kept verbatim.
//! 2. `search_generation` never decreases; every event that can start or
//!    invalidate a search bumps it by one (saturating at `u64::MAX`).
//!    `selectFolder` and ignored/no-op transitions never touch it.
//! 3. `query` is stored raw: an empty or whitespace-only query is preserved
//!    exactly as typed; Kotlin decides "blank" with `isBlank()`.
//! 4. `group_mode_id` is always one of [`GROUP_MODE_IDS`] and `sort_mode_id`
//!    is always one of [`SORT_MODE_IDS`]; a blank, unknown or wrong-case id
//!    normalizes to that field's default. Every valid id is stored verbatim
//!    (already uppercase `SCREAMING_SNAKE_CASE`).
//! 5. The preference events (`hydratePreferences`, `setGroupMode`,
//!    `setSortMode`) and the search events are orthogonal: preferences never
//!    change `query` / `folder_filter` / `search_generation`, and search
//!    events never change the two preference ids. Changing grouping or sort
//!    order therefore never invalidates an in-flight search: the Kotlin
//!    commit guard captures `(query, searchGeneration)` and both stay intact.
//! 6. `collapsed_group_keys` holds no blank keys and no duplicates, in
//!    first-collapse order: restore drops blank entries and keeps the first
//!    occurrence of each key; `toggleGroupCollapsed` never appends a duplicate
//!    and never leaves a blank key behind. Collapse events never touch the
//!    query, folder filter, preferences or generation, and no other event
//!    changes the collapsed keys (the old map likewise survived filter,
//!    search and grouping/sorting changes).
//!
//! ## Staleness (generation) policy
//!
//! Rust only owns the token; Kotlin owns the `results` payload. For each
//! search it launches, `FavoritesViewModel` captures the `(query,
//! searchGeneration)` pair from the snapshot returned by `updateQuery` or
//! `refresh`. When `repository.searchFavorites(value)` returns, the answer may
//! replace `results` only when the controller is still open and its current
//! snapshot still carries that exact generation and query. Because
//! `updateQuery`, `folderDeleted` and `refreshSearch` each bump the
//! generation, an answer for an older query, an answer started before a
//! deletion, or an answer for an earlier refresh of the same query is
//! dropped. A new non-blank query deliberately keeps the previous `results`
//! snapshot visible until its own answer arrives (the old `refreshSearch` did
//! not clear it either; `FavoritesScreen` shows `vm.results ?: favorites`),
//! while a blank query clears `results` synchronously in Kotlin.

use serde::{Deserialize, Serialize};

/// Default grouping id — `FavoriteGroupMode.CONVERSATION.id` in Kotlin.
pub const DEFAULT_GROUP_MODE_ID: &str = "CONVERSATION";
/// Default sorting id — `FavoriteSort.NEWEST.id` in Kotlin.
pub const DEFAULT_SORT_MODE_ID: &str = "NEWEST";
/// Every accepted grouping-mode id, mirroring `FavoriteGroupMode.id` in Kotlin.
/// Kept in sync by the Kotlin cross-check test that round-trips every enum id.
pub const GROUP_MODE_IDS: [&str; 2] = ["CONVERSATION", "FOLDER"];
/// Every accepted sorting id, mirroring `FavoriteSort.id` in Kotlin.
pub const SORT_MODE_IDS: [&str; 4] = ["NEWEST", "OLDEST", "MESSAGE_NEWEST", "MESSAGE_OLDEST"];

/// Whether `id` is one of the grouping-mode ids the favorites page renders.
pub fn is_valid_group_mode_id(id: &str) -> bool {
    GROUP_MODE_IDS.contains(&id)
}

/// Whether `id` is one of the sorting ids the favorites page renders.
pub fn is_valid_sort_mode_id(id: &str) -> bool {
    SORT_MODE_IDS.contains(&id)
}

/// Everything the favorites page used to keep in `FavoritesViewModel` besides
/// the Room results payload. Missing JSON fields fall back to [`Default`], so
/// older snapshots keep restoring after new fields are added; in particular a
/// snapshot saved before grouping / sorting moved here restores with the
/// default `CONVERSATION` / `NEWEST` ids, and a snapshot saved before
/// `collapsedGroupKeys` existed restores with every group expanded (`[]`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct FavoritesUiState {
    /// Raw search-box value (not trimmed); blank means "no search".
    pub query: String,
    /// Active folder filter, or `None` for "all favorites". Never `Some("")`
    /// and never whitespace-only after normalization.
    pub folder_filter: Option<String>,
    /// Monotonic token identifying the latest search attempt or invalidation.
    pub search_generation: u64,
    /// Grouping mode currently rendered (`CONVERSATION` or `FOLDER`).
    pub group_mode_id: String,
    /// Sort order currently rendered (`NEWEST`, `OLDEST`, `MESSAGE_NEWEST` or
    /// `MESSAGE_OLDEST`).
    pub sort_mode_id: String,
    /// Composite group keys (`"${groupModeId}:${groupKey}"`) currently
    /// collapsed, in first-collapse order. Never contains blank keys or
    /// duplicates; a missing key means that group is expanded (the default).
    pub collapsed_group_keys: Vec<String>,
}

impl Default for FavoritesUiState {
    fn default() -> Self {
        Self {
            query: String::new(),
            folder_filter: None,
            search_generation: 0,
            group_mode_id: DEFAULT_GROUP_MODE_ID.to_owned(),
            sort_mode_id: DEFAULT_SORT_MODE_ID.to_owned(),
            collapsed_group_keys: Vec::new(),
        }
    }
}

/// One favorites-page intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum FavoritesUiEvent {
    /// Search box changed to `value`; always a new generation, even for the
    /// same raw value (the old `updateQuery` always called `refreshSearch`).
    UpdateQuery { value: String },
    /// Folder chip changed. `None` (or an omitted/blank id) selects "all".
    /// Does not bump the generation: selecting a folder never re-queried.
    SelectFolder {
        #[serde(default)]
        id: Option<String>,
    },
    /// A folder was deleted: drop a matching filter and invalidate in-flight
    /// searches. The caller follows up with `refreshSearch`.
    FolderDeleted { id: String },
    /// Re-run the current query without changing query or filter; always bumps
    /// the generation (even on a blank query) to invalidate older answers.
    RefreshSearch,
    /// Settings flow arrived. Each field is applied independently; a missing,
    /// blank or unknown id falls back to that field's default. Never bumps the
    /// search generation and never touches the query or folder filter.
    HydratePreferences {
        #[serde(default, rename = "groupModeId")]
        group_mode_id: String,
        #[serde(default, rename = "sortModeId")]
        sort_mode_id: String,
    },
    /// User picked a grouping mode: only ids in [`GROUP_MODE_IDS`] apply,
    /// anything else is ignored. Never bumps the search generation.
    SetGroupMode { id: String },
    /// User picked a sort order: only ids in [`SORT_MODE_IDS`] apply, anything
    /// else is ignored. Never bumps the search generation.
    SetSortMode { id: String },
    /// A group header was tapped: a non-blank key already in
    /// `collapsedGroupKeys` is removed (expanded), a non-blank key not present
    /// is appended (collapsed). Blank keys are ignored. Never bumps the search
    /// generation and never touches the search state or preferences.
    ToggleGroupCollapsed { key: String },
    /// Expand every group (clear `collapsedGroupKeys`). Never bumps the search
    /// generation and never touches the search state or preferences.
    ClearCollapsedGroups,
}

impl FavoritesUiState {
    /// Parses a saved snapshot and repairs it to satisfy the invariants.
    ///
    /// A blank string restores [`Default`]; malformed JSON, a non-object shape
    /// or a wrong field type is an `Err` so callers can decide how to recover
    /// (the JNI entry point starts from defaults). Unknown fields are ignored
    /// and missing fields take their default.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        // A snapshot must be a JSON object. Parsing through `Map` first stops
        // serde's positional struct form from accepting `[]`/`["x", ...]` as a
        // state, which would let a wrong wire shape silently restore defaults.
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    /// Serializes the snapshot in the camelCase wire shape.
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &FavoritesUiEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            FavoritesUiEvent::UpdateQuery { value } => {
                // Old `updateQuery(value) { query = value; refreshSearch() }`:
                // every call started a new search, including for the same
                // value, so the generation always advances.
                next.query = value.clone();
                next.search_generation = next.search_generation.saturating_add(1);
            }
            FavoritesUiEvent::SelectFolder { id } => {
                // Old `selectFolder(id) { folderFilter = id }`: local filter
                // only, no re-query and no generation change.
                next.folder_filter = id.clone();
            }
            FavoritesUiEvent::FolderDeleted { id } => {
                // Old `deleteFolder`: clear only the filter that pointed at the
                // deleted folder, then `refreshSearch()` regardless.
                if next.folder_filter.as_deref() == Some(id.as_str()) {
                    next.folder_filter = None;
                }
                next.search_generation = next.search_generation.saturating_add(1);
            }
            FavoritesUiEvent::RefreshSearch => {
                // Old `refreshSearch`: cancel the in-flight job and (for a
                // non-blank query) start a new query. Always invalidate older
                // answers, even when the query is blank and no query is run.
                next.search_generation = next.search_generation.saturating_add(1);
            }
            FavoritesUiEvent::HydratePreferences {
                group_mode_id,
                sort_mode_id,
            } => {
                // Settings are authoritative for the page: adopt both fields.
                // `normalized()` below turns each missing / blank / unknown id
                // into that field's default. No generation bump: grouping and
                // sorting never re-query or invalidate an in-flight search.
                next.group_mode_id = group_mode_id.clone();
                next.sort_mode_id = sort_mode_id.clone();
            }
            FavoritesUiEvent::SetGroupMode { id } => {
                // Optimistic UI choice. Unknown ids are ignored (state stays
                // normalized), not coerced, so a bad caller cannot corrupt it.
                if is_valid_group_mode_id(id) {
                    next.group_mode_id = id.clone();
                }
            }
            FavoritesUiEvent::SetSortMode { id } => {
                if is_valid_sort_mode_id(id) {
                    next.sort_mode_id = id.clone();
                }
            }
            FavoritesUiEvent::ToggleGroupCollapsed { key } => {
                // Old `collapsed[key] = !expanded`: missing/true both rendered
                // expanded, so only the collapsed keys are state. Ignore blank
                // keys; keep non-blank keys verbatim. A present key is removed
                // (first occurrence only — normalized state has no duplicates),
                // an absent key is appended, preserving insertion order.
                if !key.trim().is_empty() {
                    if let Some(index) = next.collapsed_group_keys.iter().position(|k| k == key) {
                        next.collapsed_group_keys.remove(index);
                    } else {
                        next.collapsed_group_keys.push(key.clone());
                    }
                }
            }
            FavoritesUiEvent::ClearCollapsedGroups => {
                // Expand every group; nothing else changes, no generation bump.
                next.collapsed_group_keys.clear();
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: FavoritesUiEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    pub fn invariants_hold(&self) -> bool {
        let filter_shape = self
            .folder_filter
            .as_deref()
            .is_none_or(|id| !id.trim().is_empty());
        let collapsed_shape = self
            .collapsed_group_keys
            .iter()
            .all(|key| !key.trim().is_empty())
            && self
                .collapsed_group_keys
                .iter()
                .enumerate()
                .all(|(index, key)| !self.collapsed_group_keys[..index].contains(key));
        filter_shape
            && is_valid_group_mode_id(&self.group_mode_id)
            && is_valid_sort_mode_id(&self.sort_mode_id)
            && collapsed_shape
    }

    /// Repairs every invariant deterministically:
    /// - a blank `folderFilter` (`Some("")`, `Some("   ")`, ...) becomes
    ///   `None`; non-blank ids are kept verbatim (not trimmed) so they still
    ///   match the stored folder id exactly;
    /// - a blank / unknown / wrong-case `groupModeId` or `sortModeId` becomes
    ///   that field's default; valid ids are kept verbatim;
    /// - `collapsedGroupKeys` drops blank keys and later duplicates while
    ///   keeping the first occurrence of every non-blank key in order;
    /// - the raw query is never rewritten.
    fn normalized(mut self) -> Self {
        if self
            .folder_filter
            .as_deref()
            .is_some_and(|id| id.trim().is_empty())
        {
            self.folder_filter = None;
        }
        if !is_valid_group_mode_id(&self.group_mode_id) {
            self.group_mode_id = DEFAULT_GROUP_MODE_ID.to_owned();
        }
        if !is_valid_sort_mode_id(&self.sort_mode_id) {
            self.sort_mode_id = DEFAULT_SORT_MODE_ID.to_owned();
        }
        let mut seen = std::collections::HashSet::new();
        self.collapsed_group_keys
            .retain(|key| !key.trim().is_empty() && seen.insert(key.clone()));
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;

    fn state(json: &str) -> FavoritesUiState {
        FavoritesUiState::restore(json).expect("valid state json")
    }

    fn event(json: &str) -> FavoritesUiEvent {
        serde_json::from_str(json).expect("valid event json")
    }

    fn apply(state: &FavoritesUiState, event: &FavoritesUiEvent) -> FavoritesUiState {
        let next = state.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    /// Applies one wire-shape event to `state` and checks the invariants.
    fn on(state: &FavoritesUiState, json: &str) -> FavoritesUiState {
        apply(state, &event(json))
    }

    fn query(value: &str) -> FavoritesUiEvent {
        FavoritesUiEvent::UpdateQuery {
            value: value.into(),
        }
    }

    fn folder(id: Option<&str>) -> FavoritesUiEvent {
        FavoritesUiEvent::SelectFolder {
            id: id.map(str::to_owned),
        }
    }

    fn deleted(id: &str) -> FavoritesUiEvent {
        FavoritesUiEvent::FolderDeleted { id: id.into() }
    }

    fn refresh() -> FavoritesUiEvent {
        FavoritesUiEvent::RefreshSearch
    }

    fn hydrate(group_mode: &str, sort_mode: &str) -> FavoritesUiEvent {
        FavoritesUiEvent::HydratePreferences {
            group_mode_id: group_mode.into(),
            sort_mode_id: sort_mode.into(),
        }
    }

    fn set_group(id: &str) -> FavoritesUiEvent {
        FavoritesUiEvent::SetGroupMode { id: id.into() }
    }

    fn set_sort(id: &str) -> FavoritesUiEvent {
        FavoritesUiEvent::SetSortMode { id: id.into() }
    }

    /// A default search state with the given preference ids, for `apply` tests.
    fn prefs(group_mode: &str, sort_mode: &str) -> FavoritesUiState {
        FavoritesUiState {
            group_mode_id: group_mode.into(),
            sort_mode_id: sort_mode.into(),
            ..FavoritesUiState::default()
        }
    }

    fn toggle_group(key: &str) -> FavoritesUiEvent {
        FavoritesUiEvent::ToggleGroupCollapsed { key: key.into() }
    }

    fn clear_groups() -> FavoritesUiEvent {
        FavoritesUiEvent::ClearCollapsedGroups
    }

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = FavoritesUiState::default();
        assert_eq!(default, state(DEFAULT_JSON));
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(default.query, "");
        assert_eq!(default.folder_filter, None);
        assert_eq!(default.search_generation, 0);
        assert_eq!(default.group_mode_id, "CONVERSATION");
        assert_eq!(default.sort_mode_id, "NEWEST");
        assert_eq!(default.group_mode_id, DEFAULT_GROUP_MODE_ID);
        assert_eq!(default.sort_mode_id, DEFAULT_SORT_MODE_ID);
        assert!(default.collapsed_group_keys.is_empty());
        assert!(default.invariants_hold());
    }

    #[test]
    fn state_json_is_locked_and_camel_case() {
        let searching = apply(&FavoritesUiState::default(), &query("needle"));
        assert_eq!(
            searching.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
        assert_eq!(state(&searching.to_json().unwrap()), searching);

        let filtered = apply(&searching, &folder(Some("f1")));
        assert_eq!(
            filtered.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
        assert_eq!(state(&filtered.to_json().unwrap()), filtered);

        let refreshed = apply(&filtered, &refresh());
        assert_eq!(
            refreshed.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        let deleted = apply(&refreshed, &deleted("f1"));
        assert_eq!(
            deleted.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
        assert_eq!(state(&deleted.to_json().unwrap()), deleted);
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases = [
            (
                query("needle"),
                r#"{"type":"updateQuery","value":"needle"}"#,
            ),
            (folder(Some("f1")), r#"{"type":"selectFolder","id":"f1"}"#),
            (folder(None), r#"{"type":"selectFolder","id":null}"#),
            (deleted("f1"), r#"{"type":"folderDeleted","id":"f1"}"#),
            (refresh(), r#"{"type":"refreshSearch"}"#),
            (
                hydrate("FOLDER", "MESSAGE_OLDEST"),
                r#"{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST"}"#,
            ),
            (
                set_group("FOLDER"),
                r#"{"type":"setGroupMode","id":"FOLDER"}"#,
            ),
            (
                set_sort("OLDEST"),
                r#"{"type":"setSortMode","id":"OLDEST"}"#,
            ),
            (
                toggle_group("CONVERSATION:c1"),
                r#"{"type":"toggleGroupCollapsed","key":"CONVERSATION:c1"}"#,
            ),
            (clear_groups(), r#"{"type":"clearCollapsedGroups"}"#),
        ];
        for (value, json) in cases {
            assert_eq!(serde_json::to_string(&value).unwrap(), json);
            assert_eq!(event(json), value, "parsed {json}");
        }

        // `id` is optional on selectFolder; omitting it means "all favorites".
        assert_eq!(event(r#"{"type":"selectFolder"}"#), folder(None));

        // Both preference ids are optional on hydratePreferences; an omitted
        // id deserializes as "" and the transition falls back to its default.
        assert_eq!(event(r#"{"type":"hydratePreferences"}"#), hydrate("", ""));
        assert_eq!(
            event(r#"{"type":"hydratePreferences","groupModeId":"FOLDER"}"#),
            hydrate("FOLDER", "")
        );
        assert_eq!(
            event(r#"{"type":"hydratePreferences","sortModeId":"OLDEST"}"#),
            hydrate("", "OLDEST")
        );
    }

    // ── updateQuery ──────────────────────────────────────────────────────────

    #[test]
    fn update_query_preserves_the_raw_value_and_bumps_generation() {
        let next = apply(&FavoritesUiState::default(), &query("  needle  "));
        assert_eq!(next.query, "  needle  ");
        assert_eq!(next.folder_filter, None);
        assert_eq!(next.search_generation, 1);
        assert!(next.invariants_hold());

        // Whitespace-only differs from the empty string and is stored raw too.
        let spaces = apply(&FavoritesUiState::default(), &query("   "));
        assert_eq!(spaces.query, "   ");
        assert_eq!(spaces.search_generation, 1);
    }

    #[test]
    fn update_query_with_the_same_value_still_bumps_generation() {
        // Unlike history search, the old favorites `updateQuery` always ran
        // `refreshSearch()`; the same raw value is therefore a real retry.
        let first = apply(&FavoritesUiState::default(), &query("needle"));
        assert_eq!(first.search_generation, 1);

        let same = apply(&first, &query("needle"));
        assert_eq!(same.query, "needle");
        assert_eq!(same.search_generation, 2);
        assert_eq!(
            same.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        let again = apply(&same, &query("needle"));
        assert_eq!(again.search_generation, 3);

        // Even the empty string re-submitted against the default state (the
        // old updateQuery("") cancelled the previous job and ran refresh).
        let blank = apply(&FavoritesUiState::default(), &query(""));
        assert_eq!(blank.query, "");
        assert_eq!(blank.search_generation, 1);
    }

    #[test]
    fn update_query_never_touches_the_folder_filter() {
        let filtered = apply(
            &apply(&FavoritesUiState::default(), &folder(Some("f1"))),
            &query("needle"),
        );
        assert_eq!(filtered.folder_filter.as_deref(), Some("f1"));
        assert_eq!(filtered.search_generation, 1);

        let other = apply(&filtered, &query("other"));
        assert_eq!(other.folder_filter.as_deref(), Some("f1"));
        assert_eq!(other.search_generation, 2);
    }

    // ── selectFolder ─────────────────────────────────────────────────────────

    #[test]
    fn select_folder_sets_the_filter_without_bumping_generation() {
        let searching = apply(&FavoritesUiState::default(), &query("needle"));
        let f1 = apply(&searching, &folder(Some("f1")));
        assert_eq!(f1.folder_filter.as_deref(), Some("f1"));
        assert_eq!(f1.query, "needle");
        assert_eq!(f1.search_generation, 1, "selectFolder never re-queried");

        let f2 = apply(&f1, &folder(Some("f2")));
        assert_eq!(f2.folder_filter.as_deref(), Some("f2"));
        assert_eq!(f2.search_generation, 1);

        let all = apply(&f2, &folder(None));
        assert_eq!(all.folder_filter, None);
        assert_eq!(all.search_generation, 1);
        assert_eq!(all.query, "needle");
    }

    #[test]
    fn select_folder_blank_normalizes_to_none() {
        let filtered = apply(&FavoritesUiState::default(), &folder(Some("f1")));
        for blank in ["", "   ", "\t\n"] {
            let cleared = apply(&filtered, &folder(Some(blank)));
            assert_eq!(cleared.folder_filter, None, "blank filter {blank:?}");
            assert_eq!(cleared.search_generation, filtered.search_generation);
            assert!(cleared.invariants_hold());
        }

        // Same normalization on the raw wire shape.
        let cleared = on(&filtered, r#"{"type":"selectFolder","id":"   "}"#);
        assert_eq!(cleared.folder_filter, None);

        // Only blank ids are repaired; a non-blank id is kept verbatim and is
        // not trimmed, so it still matches the stored folder id exactly.
        let padded = apply(&filtered, &folder(Some(" f1 ")));
        assert_eq!(padded.folder_filter.as_deref(), Some(" f1 "));
        assert!(padded.invariants_hold());
    }

    #[test]
    fn select_folder_accepts_explicit_null_and_omitted_id() {
        let filtered = apply(&FavoritesUiState::default(), &folder(Some("f1")));
        assert_eq!(
            on(&filtered, r#"{"type":"selectFolder","id":null}"#).folder_filter,
            None
        );
        assert_eq!(
            on(&filtered, r#"{"type":"selectFolder"}"#).folder_filter,
            None
        );
        // Both forms leave the generation alone.
        assert_eq!(
            on(&filtered, r#"{"type":"selectFolder","id":null}"#).search_generation,
            filtered.search_generation
        );
        assert_eq!(
            on(&filtered, r#"{"type":"selectFolder"}"#).search_generation,
            filtered.search_generation
        );
    }

    #[test]
    fn selecting_the_same_folder_is_a_no_op() {
        let filtered = apply(&FavoritesUiState::default(), &folder(Some("f1")));
        assert_eq!(apply(&filtered, &folder(Some("f1"))), filtered);

        let default = FavoritesUiState::default();
        assert_eq!(apply(&default, &folder(None)), default);
        // A blank id normalizes to None, so it is a no-op against "all" too.
        assert_eq!(apply(&default, &folder(Some("   "))), default);
    }

    // ── folderDeleted ────────────────────────────────────────────────────────

    #[test]
    fn folder_deleted_clears_the_matching_filter_and_bumps_generation() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        let deleted_state = apply(&current, &deleted("f1"));
        assert_eq!(deleted_state.folder_filter, None);
        assert_eq!(deleted_state.query, "needle");
        assert_eq!(deleted_state.search_generation, 2);
        assert_eq!(
            deleted_state.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        // The ViewModel follows with `refreshSearch`, bumping once more; the
        // replacement search runs for that last generation.
        let refreshed = apply(&deleted_state, &refresh());
        assert_eq!(refreshed.folder_filter, None);
        assert_eq!(refreshed.query, "needle");
        assert_eq!(refreshed.search_generation, 3);
    }

    #[test]
    fn folder_deleted_keeps_another_filter_but_still_bumps_generation() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f2")));
        let other = apply(&current, &deleted("f1"));
        assert_eq!(other.folder_filter.as_deref(), Some("f2"));
        assert_eq!(other.query, "needle");
        assert_eq!(other.search_generation, 2);

        let matching = apply(&other, &deleted("f2"));
        assert_eq!(matching.folder_filter, None);
        assert_eq!(matching.search_generation, 3);
    }

    #[test]
    fn folder_deleted_without_a_filter_still_bumps_generation() {
        let next = apply(&FavoritesUiState::default(), &deleted("f1"));
        assert_eq!(next.folder_filter, None);
        assert_eq!(next.query, "");
        assert_eq!(next.search_generation, 1);
        assert_eq!(
            next.to_json().unwrap(),
            r#"{"query":"","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
    }

    #[test]
    fn folder_deleted_matches_the_filter_id_verbatim() {
        // A filter for "F1" is not the deleted folder "f1".
        let upper = apply(&FavoritesUiState::default(), &folder(Some("F1")));
        let lower_deleted = apply(&upper, &deleted("f1"));
        assert_eq!(lower_deleted.folder_filter.as_deref(), Some("F1"));
        assert_eq!(lower_deleted.search_generation, 1);

        let padded_deleted = apply(&lower_deleted, &deleted(" F1 "));
        assert_eq!(padded_deleted.folder_filter.as_deref(), Some("F1"));
        assert_eq!(padded_deleted.search_generation, 2);

        let matching = apply(&padded_deleted, &deleted("F1"));
        assert_eq!(matching.folder_filter, None);
        assert_eq!(matching.search_generation, 3);

        // Non-blank filters are kept verbatim, so the exact same text clears it.
        let padded = apply(&FavoritesUiState::default(), &folder(Some(" f1 ")));
        let other = apply(&padded, &deleted("f1"));
        assert_eq!(other.folder_filter.as_deref(), Some(" f1 "));
        let same = apply(&padded, &deleted(" f1 "));
        assert_eq!(same.folder_filter, None);
    }

    #[test]
    fn folder_deleted_preserves_the_raw_query() {
        let mut current = apply(&FavoritesUiState::default(), &query("  needle  "));
        current = apply(&current, &folder(Some("f1")));
        let next = apply(&current, &deleted("f1"));
        assert_eq!(next.query, "  needle  ");
        assert_eq!(next.folder_filter, None);
        assert_eq!(next.search_generation, 2);
    }

    // ── refreshSearch ────────────────────────────────────────────────────────

    #[test]
    fn refresh_bumps_generation_and_keeps_query_and_filter() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        assert_eq!(current.search_generation, 1);

        let first_refresh = apply(&current, &refresh());
        assert_eq!(first_refresh.query, "needle");
        assert_eq!(first_refresh.folder_filter.as_deref(), Some("f1"));
        assert_eq!(first_refresh.search_generation, 2);

        let second_refresh = apply(&first_refresh, &refresh());
        assert_eq!(second_refresh.query, "needle");
        assert_eq!(second_refresh.folder_filter.as_deref(), Some("f1"));
        assert_eq!(second_refresh.search_generation, 3);
        assert_eq!(
            second_refresh.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
    }

    #[test]
    fn refresh_on_a_blank_query_still_bumps_generation() {
        let first = apply(&FavoritesUiState::default(), &refresh());
        assert_eq!(first.query, "");
        assert_eq!(first.folder_filter, None);
        assert_eq!(first.search_generation, 1);

        let second = apply(&first, &refresh());
        assert_eq!(second.search_generation, 2);

        // Whitespace-only is blank for the ViewModel but still raw and has a
        // filter that a refresh must preserve.
        let mut spaced = apply(&second, &query("   "));
        spaced = apply(&spaced, &folder(Some("f1")));
        let refreshed = apply(&spaced, &refresh());
        assert_eq!(refreshed.query, "   ");
        assert_eq!(refreshed.folder_filter.as_deref(), Some("f1"));
        assert_eq!(refreshed.search_generation, 4);
    }

    // ── generation accounting ────────────────────────────────────────────────

    #[test]
    fn generation_is_monotonic_across_update_select_delete_and_refresh() {
        let mut current = FavoritesUiState::default();
        assert_eq!(current.search_generation, 0);

        // selectFolder never consumes a generation, even when it changes the
        // filter or clears it.
        current = apply(&current, &folder(Some("f1")));
        assert_eq!(current.search_generation, 0);
        current = apply(&current, &folder(Some("f1")));
        assert_eq!(current.search_generation, 0);

        current = apply(&current, &query("a")); // 1
        assert_eq!(current.search_generation, 1);
        current = apply(&current, &folder(Some("f2")));
        assert_eq!(current.search_generation, 1);
        current = apply(&current, &query("a")); // same value still bumps: 2
        assert_eq!(current.search_generation, 2);
        current = apply(&current, &refresh()); // 3
        assert_eq!(current.search_generation, 3);
        current = apply(&current, &deleted("f2")); // 4 (also clears the filter)
        assert_eq!(current.search_generation, 4);
        assert_eq!(current.folder_filter, None);
        current = apply(&current, &query("")); // 5
        assert_eq!(current.search_generation, 5);
        current = apply(&current, &refresh()); // 6 (blank refresh still bumps)
        assert_eq!(current.search_generation, 6);
        current = apply(&current, &deleted("missing")); // 7
        assert_eq!(current.search_generation, 7);
        current = apply(&current, &folder(None));
        assert_eq!(current.search_generation, 7);
        current = apply(&current, &query("b")); // 8
        assert_eq!(current.search_generation, 8);
        assert!(current.invariants_hold());
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"b","folderFilter":null,"searchGeneration":8,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
    }

    #[test]
    fn every_invalidating_event_yields_a_fresh_generation_while_select_folder_does_not() {
        // Simulates the Kotlin guard: a request token `(query, generation)` is
        // only current while the snapshot still carries that generation.
        let mut current = apply(&FavoritesUiState::default(), &query("first"));
        let first = current.search_generation;

        // New query: the first request is stale.
        current = apply(&current, &query("second"));
        let second = current.search_generation;
        assert_ne!(first, second);

        // Selecting a folder keeps an in-flight request for "second" valid.
        let selected = apply(&current, &folder(Some("f1")));
        assert_eq!(selected.search_generation, second);
        current = selected;

        // A refresh of the same query invalidates the earlier request.
        current = apply(&current, &refresh());
        let third = current.search_generation;
        assert_ne!(second, third);

        // A folder deletion invalidates the refresh request before the
        // follow-up refresh even runs.
        current = apply(&current, &deleted("f1"));
        let fourth = current.search_generation;
        assert_ne!(third, fourth);

        // The follow-up refresh that the ViewModel launches gets yet another
        // generation; only its answer may be committed.
        current = apply(&current, &refresh());
        let fifth = current.search_generation;
        assert_ne!(fourth, fifth);
        assert_eq!(current.query, "second");
        assert_eq!(current.folder_filter, None);
    }

    #[test]
    fn generation_saturates_instead_of_wrapping() {
        let max = state(
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":18446744073709551615,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#,
        );
        assert_eq!(max.search_generation, u64::MAX);

        let refreshed = apply(&max, &refresh());
        assert_eq!(refreshed.search_generation, u64::MAX);
        assert!(refreshed.invariants_hold());

        let retyped = apply(&max, &query("needle"));
        assert_eq!(retyped.search_generation, u64::MAX);

        let deleted = apply(&max, &deleted("f1"));
        assert_eq!(deleted.search_generation, u64::MAX);
        assert_eq!(deleted.folder_filter, None);
    }

    // ── preferences: hydratePreferences / setGroupMode / setSortMode ─────────

    #[test]
    fn preference_ids_and_defaults_are_locked() {
        assert_eq!(GROUP_MODE_IDS, ["CONVERSATION", "FOLDER"]);
        assert_eq!(
            SORT_MODE_IDS,
            ["NEWEST", "OLDEST", "MESSAGE_NEWEST", "MESSAGE_OLDEST"]
        );
        assert_eq!(DEFAULT_GROUP_MODE_ID, "CONVERSATION");
        assert_eq!(DEFAULT_SORT_MODE_ID, "NEWEST");
        for id in GROUP_MODE_IDS {
            assert!(is_valid_group_mode_id(id), "group id {id}");
        }
        for id in SORT_MODE_IDS {
            assert!(is_valid_sort_mode_id(id), "sort id {id}");
        }
        for invalid in [
            "",
            " ",
            "FOLDER ",
            " FOLDER",
            "folder",
            "Folder",
            "UNKNOWN",
            "MESSAGE_NEWEST",
        ] {
            assert!(!is_valid_group_mode_id(invalid), "group id {invalid:?}");
        }
        for invalid in [
            "",
            " ",
            "NEWEST ",
            " NEWEST",
            "newest",
            "MESSAGE_NEW",
            "RELEVANCE",
            "FOLDER",
        ] {
            assert!(!is_valid_sort_mode_id(invalid), "sort id {invalid:?}");
        }
    }

    #[test]
    fn set_group_mode_applies_only_valid_ids_and_never_touches_search_state() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        current = apply(&current, &refresh());
        let before = current.clone();
        assert_eq!(before.search_generation, 2);

        let folder_mode = apply(&current, &set_group("FOLDER"));
        assert_eq!(folder_mode.group_mode_id, "FOLDER");
        assert_eq!(folder_mode.sort_mode_id, "NEWEST");
        assert_eq!(folder_mode.query, "needle");
        assert_eq!(folder_mode.folder_filter.as_deref(), Some("f1"));
        assert_eq!(folder_mode.search_generation, 2);
        assert_eq!(
            folder_mode.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        // Choosing the active mode again is a true no-op; the other preference
        // field is untouched.
        assert_eq!(apply(&folder_mode, &set_group("FOLDER")), folder_mode);

        // Every invalid id is ignored (state unchanged), never coerced.
        for invalid in [
            "",
            "   ",
            "folder",
            "Folder",
            " FOLDER",
            "FOLDER ",
            "UNKNOWN",
            "MESSAGE_NEWEST",
            "CONVERSATION ",
        ] {
            assert_eq!(
                apply(&folder_mode, &set_group(invalid)),
                folder_mode,
                "invalid group id {invalid:?}"
            );
        }

        // Back to the default mode explicitly; sort and search state stay put.
        let conversation = apply(&folder_mode, &set_group("CONVERSATION"));
        assert_eq!(conversation.group_mode_id, "CONVERSATION");
        assert_eq!(conversation.sort_mode_id, "NEWEST");
        assert_eq!(conversation.query, "needle");
        assert_eq!(conversation.folder_filter.as_deref(), Some("f1"));
        assert_eq!(conversation.search_generation, 2);
        assert_eq!(
            conversation,
            FavoritesUiState {
                group_mode_id: "CONVERSATION".into(),
                ..before
            }
        );
    }

    #[test]
    fn set_sort_mode_round_trips_every_valid_id_and_ignores_invalid_ones() {
        let mut current = apply(&prefs("FOLDER", "NEWEST"), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        current = apply(&current, &refresh());
        let generation = current.search_generation;
        assert_eq!(generation, 2);

        for id in SORT_MODE_IDS {
            let next = apply(&current, &set_sort(id));
            assert_eq!(next.sort_mode_id, id);
            assert_eq!(next.group_mode_id, "FOLDER", "sort must not touch group");
            assert_eq!(next.query, "needle");
            assert_eq!(next.folder_filter.as_deref(), Some("f1"));
            assert_eq!(next.search_generation, generation);
            assert_eq!(state(&next.to_json().unwrap()), next);
            // Re-selecting the active sort is a true no-op.
            assert_eq!(apply(&next, &set_sort(id)), next);
        }

        let oldest = apply(&current, &set_sort("OLDEST"));
        assert_eq!(
            oldest.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"OLDEST","collapsedGroupKeys":[]}"#
        );

        for invalid in [
            "",
            "   ",
            "newest",
            "oldest",
            "Newest",
            " NEWEST",
            "NEWEST ",
            "MESSAGE_NEW",
            "MESSAGE_NEWEST_",
            "UNKNOWN",
            "CONVERSATION",
        ] {
            assert_eq!(
                apply(&oldest, &set_sort(invalid)),
                oldest,
                "invalid sort id {invalid:?}"
            );
        }
    }

    #[test]
    fn hydrate_preferences_adopts_both_settings_fields_without_bumping_generation() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        current = apply(&current, &refresh()); // generation 2
                                               // Optimistic local choices made before the settings flow arrives.
        current = apply(&current, &set_group("FOLDER"));
        current = apply(&current, &set_sort("MESSAGE_OLDEST"));
        assert_eq!(current.search_generation, 2);

        // The stored settings are authoritative: both fields are adopted, even
        // when that overrides the optimistic choices.
        let hydrated = apply(&current, &hydrate("CONVERSATION", "OLDEST"));
        assert_eq!(hydrated.group_mode_id, "CONVERSATION");
        assert_eq!(hydrated.sort_mode_id, "OLDEST");
        assert_eq!(hydrated.query, "needle");
        assert_eq!(hydrated.folder_filter.as_deref(), Some("f1"));
        assert_eq!(
            hydrated.search_generation, 2,
            "hydrate never bumps the generation"
        );
        assert_eq!(
            hydrated.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"OLDEST","collapsedGroupKeys":[]}"#
        );

        // Hydrating the values already stored is a true no-op (echo-loop guard).
        assert_eq!(
            apply(&hydrated, &hydrate("CONVERSATION", "OLDEST")),
            hydrated
        );
        assert_eq!(state(&hydrated.to_json().unwrap()), hydrated);

        // Hydrating a different valid pair replaces both fields.
        let next = apply(&hydrated, &hydrate("FOLDER", "MESSAGE_NEWEST"));
        assert_eq!(next.group_mode_id, "FOLDER");
        assert_eq!(next.sort_mode_id, "MESSAGE_NEWEST");
        assert_eq!(next.search_generation, 2);
        assert_eq!(next.query, "needle");
        assert_eq!(next.folder_filter.as_deref(), Some("f1"));
    }

    #[test]
    fn hydrate_preferences_falls_back_to_default_per_field_for_invalid_ids() {
        let start = prefs("FOLDER", "MESSAGE_OLDEST");

        // A garbage id resets only its own field to the default; the other
        // field is still adopted from the settings payload.
        let bad_group = apply(&start, &hydrate("bogus", "OLDEST"));
        assert_eq!(bad_group.group_mode_id, "CONVERSATION");
        assert_eq!(bad_group.sort_mode_id, "OLDEST");

        let bad_sort = apply(&start, &hydrate("FOLDER", "bogus"));
        assert_eq!(bad_sort.group_mode_id, "FOLDER");
        assert_eq!(bad_sort.sort_mode_id, "NEWEST");

        // Blank, padded and wrong-case ids are all invalid.
        for invalid in [
            "",
            "   ",
            "folder",
            " FOLDER",
            "FOLDER ",
            "CONVERSATION_",
            "MESSAGE_NEWEST",
        ] {
            let next = apply(&start, &hydrate(invalid, "MESSAGE_NEWEST"));
            assert_eq!(
                next.group_mode_id, "CONVERSATION",
                "group id {invalid:?} must fall back to default"
            );
            assert_eq!(
                next.sort_mode_id, "MESSAGE_NEWEST",
                "sort id from the same hydrate"
            );
        }
        for invalid in [
            "",
            "   ",
            "newest",
            " NEWEST",
            "NEWEST ",
            "MESSAGE_NEW",
            "FOLDER",
        ] {
            let next = apply(&start, &hydrate("FOLDER", invalid));
            assert_eq!(
                next.group_mode_id, "FOLDER",
                "group id from the same hydrate"
            );
            assert_eq!(
                next.sort_mode_id, "NEWEST",
                "sort id {invalid:?} must fall back to default"
            );
        }

        // The same fallback happens on the raw wire shape, including omitted
        // fields: every field is independent.
        let cleared = on(
            &start,
            r#"{"type":"hydratePreferences","groupModeId":"bogus","sortModeId":"bogus"}"#,
        );
        assert_eq!(cleared, FavoritesUiState::default());
        assert_eq!(
            on(
                &start,
                r#"{"type":"hydratePreferences","groupModeId":"FOLDER"}"#
            ),
            prefs("FOLDER", "NEWEST")
        );
        assert_eq!(
            on(
                &start,
                r#"{"type":"hydratePreferences","sortModeId":"OLDEST"}"#
            ),
            prefs("CONVERSATION", "OLDEST")
        );
        assert_eq!(
            on(&start, r#"{"type":"hydratePreferences"}"#),
            FavoritesUiState::default()
        );
    }

    #[test]
    fn preference_events_never_bump_generation_and_keep_an_in_flight_request_valid() {
        // Mirrors the Kotlin commit guard: a request token `(query, generation)`
        // stays valid while the snapshot still carries that exact pair.
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        let request = (current.query.clone(), current.search_generation);
        assert_eq!(request.1, 1);

        for event in [
            set_group("FOLDER"),
            set_sort("MESSAGE_OLDEST"),
            hydrate("CONVERSATION", "NEWEST"),
            hydrate("FOLDER", "OLDEST"),
            set_group("UNKNOWN"), // ignored
            set_sort("UNKNOWN"),  // ignored
            set_group("CONVERSATION"),
            set_sort("NEWEST"),
        ] {
            current = apply(&current, &event);
            assert_eq!(
                current.search_generation, 1,
                "generation changed by {event:?}"
            );
            assert_eq!(current.query, "needle");
            assert_eq!(
                (current.query.clone(), current.search_generation),
                request,
                "in-flight request token invalidated by {event:?}"
            );
        }

        // Search events, in turn, never change the displayed preferences.
        let mut with_prefs = apply(&FavoritesUiState::default(), &set_group("FOLDER"));
        with_prefs = apply(&with_prefs, &set_sort("MESSAGE_OLDEST"));
        for event in [
            query("needle"),
            folder(Some("f1")),
            refresh(),
            deleted("f1"),
            query(""),
        ] {
            with_prefs = apply(&with_prefs, &event);
            assert_eq!(with_prefs.group_mode_id, "FOLDER", "after {event:?}");
            assert_eq!(with_prefs.sort_mode_id, "MESSAGE_OLDEST", "after {event:?}");
        }
        assert_eq!(with_prefs.search_generation, 4);
        assert_eq!(
            with_prefs.to_json().unwrap(),
            r#"{"query":"","folderFilter":null,"searchGeneration":4,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#
        );
    }

    // ── collapsed groups: toggleGroupCollapsed / clearCollapsedGroups ────────

    #[test]
    fn toggle_group_collapsed_appends_and_removes_keys_in_order() {
        // Every group starts expanded: the collapsed list is empty by default.
        let mut current = FavoritesUiState::default();
        assert!(current.collapsed_group_keys.is_empty());

        // First tap collapses a group: its composite key is appended.
        current = apply(&current, &toggle_group("CONVERSATION:c1"));
        assert_eq!(current.collapsed_group_keys, vec!["CONVERSATION:c1"]);
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["CONVERSATION:c1"]}"#
        );
        assert_eq!(state(&current.to_json().unwrap()), current);

        // A second key is appended after the first (first-collapse order).
        current = apply(&current, &toggle_group("FOLDER:f1"));
        assert_eq!(
            current.collapsed_group_keys,
            vec!["CONVERSATION:c1", "FOLDER:f1"]
        );

        // Tapping the first key again expands it: remove it, keep the order of
        // the remaining keys.
        let expanded_first = apply(&current, &toggle_group("CONVERSATION:c1"));
        assert_eq!(expanded_first.collapsed_group_keys, vec!["FOLDER:f1"]);
        assert!(!expanded_first
            .collapsed_group_keys
            .contains(&"CONVERSATION:c1".to_string()));
        // Re-collapsing appends it after the keys that are still collapsed.
        let re_collapsed = apply(&expanded_first, &toggle_group("CONVERSATION:c1"));
        assert_eq!(
            re_collapsed.collapsed_group_keys,
            vec!["FOLDER:f1", "CONVERSATION:c1"]
        );

        // Toggling every key off again returns to the default JSON.
        let mut expanded_all = current.clone();
        expanded_all = apply(&expanded_all, &toggle_group("CONVERSATION:c1"));
        expanded_all = apply(&expanded_all, &toggle_group("FOLDER:f1"));
        assert!(expanded_all.collapsed_group_keys.is_empty());
        assert_eq!(expanded_all, FavoritesUiState::default());
        assert_eq!(expanded_all.to_json().unwrap(), DEFAULT_JSON);
    }

    #[test]
    fn toggle_group_collapsed_ignores_blank_keys_and_keeps_non_blank_keys_verbatim() {
        let start = apply(&prefs("FOLDER", "OLDEST"), &toggle_group("FOLDER:f1"));
        let before_json = start.to_json().unwrap();

        // Empty / whitespace-only keys are ignored entirely (same state, same
        // JSON, no duplicate, no generation change).
        for blank in ["", " ", "   ", "\t\n", " \t "] {
            let after = apply(&start, &toggle_group(blank));
            assert_eq!(after, start, "blank key {blank:?} must be ignored");
            assert_eq!(after.to_json().unwrap(), before_json);
        }

        // Non-blank keys are opaque and kept verbatim (not trimmed): " f1 " and
        // "FOLDER:f1" are different keys, and only the exact same key toggles.
        let padded = apply(&start, &toggle_group(" FOLDER:f1 "));
        assert_eq!(
            padded.collapsed_group_keys,
            vec!["FOLDER:f1", " FOLDER:f1 "]
        );
        assert_eq!(
            apply(&padded, &toggle_group("FOLDER:f1")).collapsed_group_keys,
            vec![" FOLDER:f1 "]
        );
        assert_eq!(
            apply(&padded, &toggle_group(" FOLDER:f1 ")).collapsed_group_keys,
            vec!["FOLDER:f1"]
        );
        // A key without the mode prefix is a distinct key too.
        let unprefixed = apply(&start, &toggle_group("f1"));
        assert_eq!(unprefixed.collapsed_group_keys, vec!["FOLDER:f1", "f1"]);
        // The same key under another grouping mode is also distinct (the page
        // keys by "${groupMode.id}:${group.key}"); grouping mode changes do
        // not rewrite existing keys.
        let other_mode = apply(&start, &toggle_group("CONVERSATION:f1"));
        assert_eq!(
            other_mode.collapsed_group_keys,
            vec!["FOLDER:f1", "CONVERSATION:f1"]
        );
    }

    #[test]
    fn clear_collapsed_groups_only_empties_the_collapsed_keys() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        current = apply(&current, &refresh()); // generation 2
        current = apply(&current, &set_group("FOLDER"));
        current = apply(&current, &set_sort("MESSAGE_OLDEST"));
        current = apply(&current, &toggle_group("FOLDER:f1"));
        current = apply(&current, &toggle_group("FOLDER:__unfiled__"));
        assert_eq!(current.collapsed_group_keys.len(), 2);

        let cleared = apply(&current, &clear_groups());
        assert!(cleared.collapsed_group_keys.is_empty());
        assert!(cleared.invariants_hold());
        // Everything else is untouched: search, preferences, generation.
        assert_eq!(cleared.query, "needle");
        assert_eq!(cleared.folder_filter.as_deref(), Some("f1"));
        assert_eq!(cleared.search_generation, 2);
        assert_eq!(cleared.group_mode_id, "FOLDER");
        assert_eq!(cleared.sort_mode_id, "MESSAGE_OLDEST");
        assert_eq!(
            cleared.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#
        );

        // Clearing an already-empty list is a true no-op.
        assert_eq!(apply(&cleared, &clear_groups()), cleared);
        assert_eq!(
            apply(&FavoritesUiState::default(), &clear_groups()),
            FavoritesUiState::default()
        );
    }

    #[test]
    fn group_collapse_events_are_orthogonal_to_search_and_preferences() {
        // Mirrors the Kotlin commit guard: collapsing a group while a search is
        // in flight keeps the `(query, generation)` token valid.
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        let request = (current.query.clone(), current.search_generation);
        assert_eq!(request.1, 1);

        for event in [
            toggle_group("CONVERSATION:c1"),
            toggle_group("FOLDER:f1"),
            toggle_group("   "), // ignored
            clear_groups(),
            toggle_group("CONVERSATION:c1"),
        ] {
            current = apply(&current, &event);
            assert_eq!(
                current.search_generation, 1,
                "generation changed by {event:?}"
            );
            assert_eq!(current.query, "needle");
            assert_eq!(
                (current.query.clone(), current.search_generation),
                request,
                "in-flight request token invalidated by {event:?}"
            );
        }
        assert_eq!(current.collapsed_group_keys, vec!["CONVERSATION:c1"]);
        // Collapse events never touch the folder filter or preferences either.
        assert_eq!(current.folder_filter, None);
        assert_eq!(current.group_mode_id, "CONVERSATION");
        assert_eq!(current.sort_mode_id, "NEWEST");

        // Search events and preference events, in turn, never change the
        // collapsed keys (the old `remember` map survived all of them too).
        let mut with_collapsed = apply(&FavoritesUiState::default(), &set_group("FOLDER"));
        with_collapsed = apply(&with_collapsed, &set_sort("MESSAGE_OLDEST"));
        with_collapsed = apply(&with_collapsed, &toggle_group("FOLDER:f1"));
        with_collapsed = apply(&with_collapsed, &toggle_group("CONVERSATION:c1"));
        for event in [
            query("needle"),
            folder(Some("f1")),
            refresh(),
            deleted("f1"),
            query(""),
            set_group("CONVERSATION"),
            set_sort("OLDEST"),
            hydrate("CONVERSATION", "NEWEST"),
        ] {
            with_collapsed = apply(&with_collapsed, &event);
            assert_eq!(
                with_collapsed.collapsed_group_keys,
                vec!["FOLDER:f1", "CONVERSATION:c1"],
                "collapsed keys changed by {event:?}"
            );
        }
        assert_eq!(with_collapsed.search_generation, 4);
        assert_eq!(
            with_collapsed.to_json().unwrap(),
            r#"{"query":"","folderFilter":null,"searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1"]}"#
        );
    }

    // ── restore ──────────────────────────────────────────────────────────────

    #[test]
    fn restore_round_trips_a_filtered_snapshot() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        current = apply(&current, &refresh());
        let json = current.to_json().unwrap();
        assert_eq!(
            json,
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        let restored = state(&json);
        assert_eq!(restored, current);
        assert!(restored.invariants_hold());
        // A restored snapshot is still a live state machine; its generation
        // keeps increasing and the restored filter is still active.
        let refreshed = apply(&restored, &refresh());
        assert_eq!(refreshed.search_generation, 3);
        assert_eq!(refreshed.folder_filter.as_deref(), Some("f1"));
        let deleted = apply(&refreshed, &deleted("f1"));
        assert_eq!(deleted.search_generation, 4);
        assert_eq!(deleted.folder_filter, None);
    }

    #[test]
    fn restore_rejects_malformed_or_wrong_shaped_json() {
        for bad in [
            "not json",
            "{",
            "[]",
            "null",
            "true",
            r#""needle""#,
            "100",
            r#"{"query":1}"#,
            r#"{"query":null}"#,
            r#"{"folderFilter":1}"#,
            r#"{"folderFilter":[]}"#,
            r#"{"folderFilter":{}}"#,
            r#"{"searchGeneration":"1"}"#,
            r#"{"searchGeneration":-1}"#,
            r#"{"searchGeneration":1.5}"#,
            r#"{"searchGeneration":null}"#,
            r#"{"groupModeId":1}"#,
            r#"{"groupModeId":null}"#,
            r#"{"groupModeId":[]}"#,
            r#"{"groupModeId":{}}"#,
            r#"{"sortModeId":1}"#,
            r#"{"sortModeId":null}"#,
            r#"{"sortModeId":false}"#,
            r#"{"sortModeId":[]}"#,
            r#"{"collapsedGroupKeys":null}"#,
            r#"{"collapsedGroupKeys":"FOLDER:f1"}"#,
            r#"{"collapsedGroupKeys":1}"#,
            r#"{"collapsedGroupKeys":{}}"#,
            r#"{"collapsedGroupKeys":[1]}"#,
            r#"{"collapsedGroupKeys":["ok",null]}"#,
            r#"{"collapsedGroupKeys":[["nested"]]}"#,
            r#"{"collapsedGroupKeys":[{}]}"#,
        ] {
            assert!(
                FavoritesUiState::restore(bad).is_err(),
                "expected restore to reject {bad}"
            );
        }
    }

    #[test]
    fn restore_treats_blank_strings_as_default() {
        assert_eq!(state(""), FavoritesUiState::default());
        assert_eq!(state("   "), FavoritesUiState::default());
        assert_eq!(state("\n\t "), FavoritesUiState::default());
    }

    #[test]
    fn restore_repairs_blank_filters_and_takes_defaults_for_missing_fields() {
        // Unknown fields are ignored, missing fields take their defaults.
        let partial = state(r#"{"query":"needle","futureField":{"nested":true}}"#);
        assert_eq!(
            partial,
            FavoritesUiState {
                query: "needle".into(),
                ..FavoritesUiState::default()
            }
        );

        // Empty and whitespace-only folder filters normalize to None but keep
        // the query and generation.
        for blank in ["", "   ", "\\t"] {
            let repaired = state(&format!(
                r#"{{"query":"needle","folderFilter":"{blank}","searchGeneration":9,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}}"#
            ));
            assert_eq!(repaired.folder_filter, None, "blank filter {blank:?}");
            assert_eq!(repaired.query, "needle");
            assert_eq!(repaired.search_generation, 9);
            assert!(repaired.invariants_hold());
        }

        // A raw blank query is preserved as typed; generation is kept.
        let blank_query = state(
            r#"{"query":"   ","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#,
        );
        assert_eq!(blank_query.query, "   ");
        assert_eq!(blank_query.search_generation, 2);

        // A non-blank filter is kept verbatim (not trimmed) and survives.
        let padded = state(
            r#"{"folderFilter":" f1 ","searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#,
        );
        assert_eq!(padded.folder_filter.as_deref(), Some(" f1 "));
        assert_eq!(padded.query, "");
        assert_eq!(padded.search_generation, 4);
        assert!(padded.invariants_hold());

        // A fully consistent snapshot survives untouched.
        let active = state(
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":12,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#,
        );
        assert_eq!(active.query, "needle");
        assert_eq!(active.folder_filter.as_deref(), Some("f1"));
        assert_eq!(active.search_generation, 12);
        assert!(active.invariants_hold());
    }

    #[test]
    fn restore_normalizes_preferences_and_fills_defaults_for_legacy_snapshots() {
        // A snapshot saved before groupModeId/sortModeId existed restores with
        // the default preferences and keeps query/filter/generation.
        let legacy = state(r#"{"query":"needle","folderFilter":"f1","searchGeneration":7}"#);
        assert_eq!(
            legacy,
            FavoritesUiState {
                query: "needle".into(),
                folder_filter: Some("f1".into()),
                search_generation: 7,
                ..FavoritesUiState::default()
            }
        );
        assert_eq!(legacy.group_mode_id, "CONVERSATION");
        assert_eq!(legacy.sort_mode_id, "NEWEST");
        assert_eq!(
            legacy.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
        assert_eq!(state(&legacy.to_json().unwrap()), legacy);

        // Valid ids survive restore verbatim and round-trip.
        let stored = state(
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#,
        );
        assert_eq!(stored.group_mode_id, "FOLDER");
        assert_eq!(stored.sort_mode_id, "MESSAGE_OLDEST");
        assert_eq!(stored.query, "needle");
        assert_eq!(stored.folder_filter.as_deref(), Some("f1"));
        assert_eq!(stored.search_generation, 7);
        assert_eq!(state(&stored.to_json().unwrap()), stored);

        // Junk/blank/wrong-case ids are repaired per field to the defaults,
        // not rejected and not coerced to another valid value.
        for (raw, expect_group, expect_sort) in [
            (
                r#"{"groupModeId":"bogus","sortModeId":"OLDEST"}"#,
                "CONVERSATION",
                "OLDEST",
            ),
            (
                r#"{"groupModeId":"FOLDER","sortModeId":"bogus"}"#,
                "FOLDER",
                "NEWEST",
            ),
            (
                r#"{"groupModeId":"","sortModeId":""}"#,
                "CONVERSATION",
                "NEWEST",
            ),
            (
                r#"{"groupModeId":"   ","sortModeId":"   "}"#,
                "CONVERSATION",
                "NEWEST",
            ),
            (
                r#"{"groupModeId":"folder","sortModeId":"newest"}"#,
                "CONVERSATION",
                "NEWEST",
            ),
            (
                r#"{"groupModeId":" FOLDER","sortModeId":"MESSAGE_NEWEST "}"#,
                "CONVERSATION",
                "NEWEST",
            ),
            (
                r#"{"groupModeId":"CONVERSATION","sortModeId":"MESSAGE_NEWEST"}"#,
                "CONVERSATION",
                "MESSAGE_NEWEST",
            ),
        ] {
            let repaired = state(raw);
            assert_eq!(repaired.group_mode_id, expect_group, "group id for {raw}");
            assert_eq!(repaired.sort_mode_id, expect_sort, "sort id for {raw}");
            assert!(repaired.invariants_hold(), "invariants for {raw}");
            assert_eq!(state(&repaired.to_json().unwrap()), repaired);
        }

        // A restored snapshot is still live: preference events keep working and
        // a search event still bumps the generation without touching prefs.
        let mut live = stored.clone();
        live = apply(&live, &set_group("CONVERSATION"));
        assert_eq!(live.group_mode_id, "CONVERSATION");
        assert_eq!(live.sort_mode_id, "MESSAGE_OLDEST");
        assert_eq!(live.search_generation, 7);
        live = apply(&live, &refresh());
        assert_eq!(live.search_generation, 8);
        assert_eq!(live.group_mode_id, "CONVERSATION");
        assert_eq!(live.sort_mode_id, "MESSAGE_OLDEST");
    }

    #[test]
    fn restore_deduplicates_collapsed_keys_and_drops_blank_ones() {
        // Duplicates keep their first occurrence; blank entries are dropped;
        // order is the first-collapse order of the surviving keys.
        let restored = state(
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":6,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1","FOLDER:f1","","   ","FOLDER:__unfiled__","CONVERSATION:c1","\t"]}"#,
        );
        assert_eq!(
            restored.collapsed_group_keys,
            vec!["FOLDER:f1", "CONVERSATION:c1", "FOLDER:__unfiled__"]
        );
        assert!(restored.invariants_hold());
        assert_eq!(restored.query, "needle");
        assert_eq!(restored.folder_filter.as_deref(), Some("f1"));
        assert_eq!(restored.search_generation, 6);
        assert_eq!(restored.group_mode_id, "FOLDER");
        assert_eq!(restored.sort_mode_id, "MESSAGE_OLDEST");
        // The canonical JSON is deduped and round-trips unchanged.
        let json = restored.to_json().unwrap();
        assert_eq!(
            json,
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":6,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1","FOLDER:__unfiled__"]}"#
        );
        assert_eq!(state(&json), restored);

        // Non-blank keys are kept verbatim (not trimmed), so a padded key is a
        // different collapsed group and survives as-is.
        let padded = state(r#"{"collapsedGroupKeys":[" FOLDER:f1 ","FOLDER:f1"," FOLDER:f1 "]}"#);
        assert_eq!(
            padded.collapsed_group_keys,
            vec![" FOLDER:f1 ", "FOLDER:f1"]
        );

        // All-blank lists normalize to the empty default.
        for raw in [
            r#"{"collapsedGroupKeys":[]}"#,
            r#"{"collapsedGroupKeys":["","   ","\t"]}"#,
        ] {
            let cleaned = state(raw);
            assert!(cleaned.collapsed_group_keys.is_empty(), "for {raw}");
            assert_eq!(cleaned, FavoritesUiState::default());
        }

        // A restored snapshot is live: toggling works from the deduped order.
        let mut live = restored.clone();
        live = apply(&live, &toggle_group("CONVERSATION:c1"));
        assert_eq!(
            live.collapsed_group_keys,
            vec!["FOLDER:f1", "FOLDER:__unfiled__"]
        );
        live = apply(&live, &toggle_group("CONVERSATION:c1"));
        assert_eq!(
            live.collapsed_group_keys,
            vec!["FOLDER:f1", "FOLDER:__unfiled__", "CONVERSATION:c1"]
        );
    }

    #[test]
    fn restore_fills_default_collapsed_keys_for_legacy_snapshots() {
        // Snapshot saved before collapsedGroupKeys existed (with preferences):
        // every group is expanded and nothing else changes.
        let legacy_with_prefs = state(
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST"}"#,
        );
        assert!(legacy_with_prefs.collapsed_group_keys.is_empty());
        assert_eq!(legacy_with_prefs.query, "needle");
        assert_eq!(legacy_with_prefs.folder_filter.as_deref(), Some("f1"));
        assert_eq!(legacy_with_prefs.search_generation, 7);
        assert_eq!(legacy_with_prefs.group_mode_id, "FOLDER");
        assert_eq!(legacy_with_prefs.sort_mode_id, "MESSAGE_OLDEST");
        assert_eq!(
            legacy_with_prefs.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#
        );
        assert_eq!(
            state(&legacy_with_prefs.to_json().unwrap()),
            legacy_with_prefs
        );

        // Even older snapshot without the preference fields as well.
        let oldest = state(r#"{"query":"needle","folderFilter":"f1","searchGeneration":7}"#);
        assert!(oldest.collapsed_group_keys.is_empty());
        assert_eq!(oldest.group_mode_id, "CONVERSATION");
        assert_eq!(oldest.sort_mode_id, "NEWEST");
        assert_eq!(
            oldest.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":7,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
        assert_eq!(state(&oldest.to_json().unwrap()), oldest);
    }

    // ── JSON events ──────────────────────────────────────────────────────────

    #[test]
    fn apply_json_accepts_the_documented_wire_events() {
        let mut current = FavoritesUiState::default();
        current = current
            .apply_json(r#"{"type":"updateQuery","value":"needle"}"#)
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        current = current
            .apply_json(r#"{"type":"selectFolder","id":"f1"}"#)
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        current = current.apply_json(r#"{"type":"refreshSearch"}"#).unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        current = current
            .apply_json(r#"{"type":"folderDeleted","id":"f1"}"#)
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );

        current = current
            .apply_json(r#"{"type":"selectFolder","id":"f2"}"#)
            .unwrap();
        current = current.apply_json(r#"{"type":"selectFolder"}"#).unwrap();
        assert_eq!(current.folder_filter, None);
        assert_eq!(current.search_generation, 3);

        current = current
            .apply_json(r#"{"type":"setGroupMode","id":"FOLDER"}"#)
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"FOLDER","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
        );
        current = current
            .apply_json(r#"{"type":"setSortMode","id":"MESSAGE_OLDEST"}"#)
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#
        );
        current = current
            .apply_json(
                r#"{"type":"hydratePreferences","groupModeId":"CONVERSATION","sortModeId":"OLDEST"}"#,
            )
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"OLDEST","collapsedGroupKeys":[]}"#
        );
        // An ignored invalid set and an invalid hydrate fallback still go
        // through apply_json successfully (they are valid events).
        current = current
            .apply_json(r#"{"type":"setGroupMode","id":"UNKNOWN"}"#)
            .unwrap();
        assert_eq!(current.group_mode_id, "CONVERSATION");
        current = current
            .apply_json(
                r#"{"type":"hydratePreferences","groupModeId":"UNKNOWN","sortModeId":"UNKNOWN"}"#,
            )
            .unwrap();
        assert_eq!(current.group_mode_id, "CONVERSATION");
        assert_eq!(current.sort_mode_id, "NEWEST");
        assert_eq!(current.search_generation, 3);

        // Collapse events go through apply_json with the same semantics as
        // apply: toggle adds/removes one exact key, clear empties the list, and
        // neither bumps the search generation.
        current = current
            .apply_json(r#"{"type":"toggleGroupCollapsed","key":"FOLDER:f1"}"#)
            .unwrap();
        assert_eq!(current.collapsed_group_keys, vec!["FOLDER:f1"]);
        assert_eq!(current.search_generation, 3);
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1"]}"#
        );
        current = current
            .apply_json(r#"{"type":"toggleGroupCollapsed","key":"   "}"#)
            .unwrap();
        assert_eq!(current.collapsed_group_keys, vec!["FOLDER:f1"]);
        current = current
            .apply_json(r#"{"type":"toggleGroupCollapsed","key":"FOLDER:f1"}"#)
            .unwrap();
        assert!(current.collapsed_group_keys.is_empty());
        current = current
            .apply_json(r#"{"type":"toggleGroupCollapsed","key":"FOLDER:f2"}"#)
            .unwrap();
        current = current
            .apply_json(r#"{"type":"clearCollapsedGroups"}"#)
            .unwrap();
        assert!(current.collapsed_group_keys.is_empty());
        assert_eq!(current.search_generation, 3);
        assert_eq!(current.query, "needle");
        assert_eq!(current.group_mode_id, "CONVERSATION");
        assert_eq!(current.sort_mode_id, "NEWEST");
    }

    #[test]
    fn apply_json_rejects_malformed_events() {
        let current = apply(
            &apply(&FavoritesUiState::default(), &query("needle")),
            &folder(Some("f1")),
        );
        let snapshot = current.clone();
        for bad in [
            "",
            "not json",
            "{}",
            "[]",
            "null",
            r#"{"type":"explode"}"#,
            r#"{"type":"update_query","value":"x"}"#,
            r#"{"type":"updateQuery"}"#,
            r#"{"type":"updateQuery","value":1}"#,
            r#"{"type":"updateQuery","value":null}"#,
            r#"{"type":"updateQuery","value":["x"]}"#,
            r#"{"type":"selectFolder","id":1}"#,
            r#"{"type":"selectFolder","id":[]}"#,
            r#"{"type":"folderDeleted"}"#,
            r#"{"type":"folderDeleted","id":1}"#,
            r#"{"type":"folderDeleted","id":null}"#,
            r#"{"type":"refresh_search"}"#,
            r#"{"type":"hydrate_preferences","groupModeId":"FOLDER","sortModeId":"NEWEST"}"#,
            r#"{"type":"hydratePreferences","groupModeId":1,"sortModeId":"NEWEST"}"#,
            r#"{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":null}"#,
            r#"{"type":"hydratePreferences","groupModeId":[],"sortModeId":"NEWEST"}"#,
            r#"{"type":"setGroupMode"}"#,
            r#"{"type":"setGroupMode","id":1}"#,
            r#"{"type":"setGroupMode","id":null}"#,
            r#"{"type":"setGroupMode","id":[]}"#,
            r#"{"type":"setSortMode"}"#,
            r#"{"type":"setSortMode","id":null}"#,
            r#"{"type":"setSortMode","id":[]}"#,
            r#"{"type":"set_sort_mode","id":"OLDEST"}"#,
            r#"{"type":"toggle_group_collapsed","key":"FOLDER:f1"}"#,
            r#"{"type":"toggleGroupCollapsed"}"#,
            r#"{"type":"toggleGroupCollapsed","key":1}"#,
            r#"{"type":"toggleGroupCollapsed","key":null}"#,
            r#"{"type":"toggleGroupCollapsed","key":["FOLDER:f1"]}"#,
            r#"{"type":"toggleGroupCollapsed","key":{}}"#,
            r#"{"type":"clear_collapsed_groups"}"#,
        ] {
            assert!(current.apply_json(bad).is_err(), "bad event: {bad}");
            // Parsing fails before any transition, so the state is untouched
            // (apply_json takes &self and returns a fresh value).
            assert_eq!(current, snapshot);
        }
    }
}
