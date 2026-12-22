//! Favorites-page UI state: the search-box query, the active folder filter and
//! the generation token that keeps stale favorites-search results from
//! overwriting newer UI state.
//!
//! `FavoritesViewModel` used to keep all of this in Kotlin next to the
//! `results` payload: `query`, `folderFilter`, a `searchJob` and a
//! `refreshSearch()` that cancelled the previous job and queried Room again.
//! The search/filter state and the staleness rule now live in
//! [`FavoritesUiState`]; Compose still reads the snapshot through the Kotlin
//! `FavoritesUiController`, while `vm.query`, `vm.folderFilter` and
//! `vm.results` keep their old shapes.
//!
//! What deliberately stays in Kotlin (data and side effects, not UI state):
//! the Room results payload (`List<FavoriteEntity>?`), calling
//! `searchFavorites`, cancelling the previous coroutine, reading
//! `SettingsStore` for `groupMode` / `sortMode` (those stay `StateFlow`s in
//! `FavoritesViewModel`), and the folder/favorite mutations themselves.
//!
//! Wire format is fixed and covered by tests:
//! - the state uses camelCase fields: `query`, `folderFilter`,
//!   `searchGeneration`;
//! - events are internally tagged with `type` and camelCase variant/field
//!   names: `{"type":"updateQuery","value":"needle"}`,
//!   `{"type":"selectFolder","id":"f1"}` (or `"id":null` / omitted),
//!   `{"type":"folderDeleted","id":"f1"}` and `{"type":"refreshSearch"}`.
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

/// Everything the favorites page used to keep in `FavoritesViewModel` besides
/// the Room results payload. Missing JSON fields fall back to [`Default`], so
/// older snapshots keep restoring after new fields are added.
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
}

impl Default for FavoritesUiState {
    fn default() -> Self {
        Self {
            query: String::new(),
            folder_filter: None,
            search_generation: 0,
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
        filter_shape
    }

    /// Repairs every invariant deterministically:
    /// - a blank `folderFilter` (`Some("")`, `Some("   ")`, ...) becomes
    ///   `None`; non-blank ids are kept verbatim (not trimmed) so they still
    ///   match the stored folder id exactly;
    /// - the raw query is never rewritten.
    fn normalized(mut self) -> Self {
        if self
            .folder_filter
            .as_deref()
            .is_some_and(|id| id.trim().is_empty())
        {
            self.folder_filter = None;
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0}"#;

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

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = FavoritesUiState::default();
        assert_eq!(default, state(DEFAULT_JSON));
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(default.query, "");
        assert_eq!(default.folder_filter, None);
        assert_eq!(default.search_generation, 0);
        assert!(default.invariants_hold());
    }

    #[test]
    fn state_json_is_locked_and_camel_case() {
        let searching = apply(&FavoritesUiState::default(), &query("needle"));
        assert_eq!(
            searching.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":1}"#
        );
        assert_eq!(state(&searching.to_json().unwrap()), searching);

        let filtered = apply(&searching, &folder(Some("f1")));
        assert_eq!(
            filtered.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":1}"#
        );
        assert_eq!(state(&filtered.to_json().unwrap()), filtered);

        let refreshed = apply(&filtered, &refresh());
        assert_eq!(
            refreshed.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2}"#
        );

        let deleted = apply(&refreshed, &deleted("f1"));
        assert_eq!(
            deleted.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3}"#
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
        ];
        for (value, json) in cases {
            assert_eq!(serde_json::to_string(&value).unwrap(), json);
            assert_eq!(event(json), value, "parsed {json}");
        }

        // `id` is optional on selectFolder; omitting it means "all favorites".
        assert_eq!(event(r#"{"type":"selectFolder"}"#), folder(None));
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
            r#"{"query":"needle","folderFilter":null,"searchGeneration":2}"#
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
            r#"{"query":"needle","folderFilter":null,"searchGeneration":2}"#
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
            r#"{"query":"","folderFilter":null,"searchGeneration":1}"#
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
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":3}"#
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
            r#"{"query":"b","folderFilter":null,"searchGeneration":8}"#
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
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":18446744073709551615}"#,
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

    // ── restore ──────────────────────────────────────────────────────────────

    #[test]
    fn restore_round_trips_a_filtered_snapshot() {
        let mut current = apply(&FavoritesUiState::default(), &query("needle"));
        current = apply(&current, &folder(Some("f1")));
        current = apply(&current, &refresh());
        let json = current.to_json().unwrap();
        assert_eq!(
            json,
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2}"#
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
                r#"{{"query":"needle","folderFilter":"{blank}","searchGeneration":9}}"#
            ));
            assert_eq!(repaired.folder_filter, None, "blank filter {blank:?}");
            assert_eq!(repaired.query, "needle");
            assert_eq!(repaired.search_generation, 9);
            assert!(repaired.invariants_hold());
        }

        // A raw blank query is preserved as typed; generation is kept.
        let blank_query = state(r#"{"query":"   ","folderFilter":null,"searchGeneration":2}"#);
        assert_eq!(blank_query.query, "   ");
        assert_eq!(blank_query.search_generation, 2);

        // A non-blank filter is kept verbatim (not trimmed) and survives.
        let padded = state(r#"{"folderFilter":" f1 ","searchGeneration":4}"#);
        assert_eq!(padded.folder_filter.as_deref(), Some(" f1 "));
        assert_eq!(padded.query, "");
        assert_eq!(padded.search_generation, 4);
        assert!(padded.invariants_hold());

        // A fully consistent snapshot survives untouched.
        let active = state(r#"{"query":"needle","folderFilter":"f1","searchGeneration":12}"#);
        assert_eq!(active.query, "needle");
        assert_eq!(active.folder_filter.as_deref(), Some("f1"));
        assert_eq!(active.search_generation, 12);
        assert!(active.invariants_hold());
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
            r#"{"query":"needle","folderFilter":null,"searchGeneration":1}"#
        );

        current = current
            .apply_json(r#"{"type":"selectFolder","id":"f1"}"#)
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":1}"#
        );

        current = current.apply_json(r#"{"type":"refreshSearch"}"#).unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2}"#
        );

        current = current
            .apply_json(r#"{"type":"folderDeleted","id":"f1"}"#)
            .unwrap();
        assert_eq!(
            current.to_json().unwrap(),
            r#"{"query":"needle","folderFilter":null,"searchGeneration":3}"#
        );

        current = current
            .apply_json(r#"{"type":"selectFolder","id":"f2"}"#)
            .unwrap();
        current = current.apply_json(r#"{"type":"selectFolder"}"#).unwrap();
        assert_eq!(current.folder_filter, None);
        assert_eq!(current.search_generation, 3);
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
        ] {
            assert!(current.apply_json(bad).is_err(), "bad event: {bad}");
            // Parsing fails before any transition, so the state is untouched
            // (apply_json takes &self and returns a fresh value).
            assert_eq!(current, snapshot);
        }
    }
}
