//! History-search page lifecycle: query, page size, loading/error flags and the
//! generation token that keeps stale database results from overwriting newer
//! state.
//!
//! `HistoryViewModel` used to keep all of this in Kotlin next to the `hits`
//! payload: `searchLimit`, a `SearchPage(query, hits, hasMore, isLoading,
//! failed)` flow, a debounce coroutine and several "cancel and start again"
//! branches. The flags, the paging arithmetic and the staleness rules now live
//! in [`HistorySearchState`]; Compose still reads the returned snapshot, but
//! only through the Kotlin `HistorySearchController`.
//!
//! What deliberately stays in Kotlin (data and side effects, not UI state):
//! the Room hits payload (`List<ConversationSearchHit>`), reading the current
//! search options from `SettingsStore`, the 180 ms debounce, cancelling the
//! previous repository collection, and calling `searchConversations`.
//!
//! Wire format is fixed and covered by tests:
//! - the state uses camelCase fields: `query`, `limit`, `isLoading`, `hasMore`,
//!   `failed`, `generation`;
//! - events are internally tagged with `type` and camelCase variant/field names:
//!   `{"type":"updateQuery","value":"needle"}`, `{"type":"loadMore"}`,
//!   `{"type":"results","generation":1,"received":101}`,
//!   `{"type":"failed","generation":1,"keepHits":true}` and
//!   `{"type":"restart","keepHits":false}`.
//!
//! ## Events
//!
//! - `updateQuery { value }` — the search box changed. A value equal to the
//!   stored (raw) query is a no-op, mirroring the old
//!   `if (value == query) return`. Any other value replaces the query verbatim
//!   (not trimmed), resets `limit` to [`PAGE_SIZE`], clears `hasMore`/`failed`,
//!   bumps `generation` and sets `isLoading` to `!value.trim().is_empty()`.
//!   The new generation invalidates every in-flight request, and the cleared
//!   page is what lets Kotlin drop the previous query's hits synchronously.
//! - `loadMore` — accepted only when the query is non-blank, `hasMore` is set
//!   and the page is not already loading. Bumps `limit` by [`PAGE_SIZE`], bumps
//!   `generation`, sets `isLoading` and clears a previous `failed` (a new
//!   attempt starts). `hasMore` is kept so a failed load-more can be retried.
//!   (The old Kotlin `copy(isLoading = true)` left `failed` set while such a
//!   retry was loading; clearing it is the one intentional snapshot difference.
//!   A page with kept hits renders the list, never the failed label, so the
//!   visible behaviour is unchanged.)
//! - `results { generation, received }` — the database answered with
//!   `received` rows for the `limit + 1` lookahead query. Accepted only for the
//!   current generation and a non-blank query; then `isLoading = false`,
//!   `failed = false` and `hasMore = received > limit`. Any other generation is
//!   ignored completely. Repeated results for the same generation are accepted
//!   because Room may re-emit the collected flow after a database change; the
//!   old code replaced the page on every emission too.
//! - `failed { generation, keepHits? }` — the database read failed. Accepted only
//!   for the current generation and a non-blank query; then `isLoading = false`
//!   and `failed = true`. `keepHits` (default `false`) says whether Kotlin is
//!   keeping the already-shown hits: `true` (a failed load-more) preserves
//!   `hasMore` so the user can retry; `false` (no hits on screen, or the first
//!   page failed after a re-search) clears `hasMore` to a plain failed page.
//! - `restart { keepHits? }` — re-run the *same* query without changing it or
//!   the current `limit`. This is the old "search options changed" call
//!   `startSearch(query)` (it did not reset `searchLimit`) and also models a
//!   retry of a failed query. It always bumps `generation` and sets
//!   `isLoading = true`. With `keepHits = false` (the default, used when the
//!   options change) it clears `hasMore` and `failed`, like the old
//!   `SearchPage(query = value, isLoading = true)`; Kotlin drops the hits.
//!   With `keepHits = true` it preserves `hasMore` and only clears `failed`,
//!   like `_searchPage.value.copy(isLoading = true)` for a retry (except that
//!   the stale failure flag is cleared while the retry loads). On a blank query
//!   it has nothing to run and normalizes to the idle blank page.
//!
//! ## Invariants (enforced by [`HistorySearchState::normalized`] after every
//! event and restore)
//!
//! 1. `limit` is a positive multiple of [`PAGE_SIZE`] (at least 100).
//! 2. A blank query (`query.trim().is_empty()`) is always an idle, empty page:
//!    `limit == PAGE_SIZE`, `!isLoading`, `!hasMore`, `!failed`.
//! 3. `isLoading` and `failed` are mutually exclusive: a new attempt clears the
//!    previous failure and a finished attempt is never still loading.
//! 4. `generation` never decreases. Every accepted state-changing event bumps
//!    it by exactly one; no-ops and ignored/stale events never touch it.
//!
//! ## Staleness (generation) policy
//!
//! Every request Kotlin launches captures `(generation, limit)` from the
//! snapshot returned by `updateQuery` / `loadMore` / `restart`. Kotlin submits
//! the database answer with that generation, and only touches its `hits`
//! payload when the snapshot returned by Rust still carries the same
//! generation. Because `updateQuery`, `loadMore` and `restart` each bump the
//! generation, results or a failure from an older query or an older load-more
//! (or from before an options re-search) can never flip `isLoading`, overwrite
//! `hasMore`, mark `failed`, or replace the hits of the current page.

use serde::{Deserialize, Serialize};

/// Page size the history search page starts from and grows by on `loadMore`.
pub const PAGE_SIZE: u32 = 100;

/// Everything the history search page used to keep in `HistoryViewModel`
/// besides the hits payload. Missing JSON fields fall back to [`Default`], so
/// older snapshots keep restoring after new fields are added.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct HistorySearchState {
    /// Raw search-box value (not trimmed); blank means "no search".
    pub query: String,
    /// Page size, always a positive multiple of [`PAGE_SIZE`].
    pub limit: u32,
    /// A database request for the current generation is in flight.
    pub is_loading: bool,
    /// The last accepted result had more rows than `limit` (lookahead row).
    pub has_more: bool,
    /// The last attempt failed; `has_more` tells whether the kept hits can be
    /// paginated further.
    pub failed: bool,
    /// Monotonic token identifying the latest search attempt.
    pub generation: u64,
}

impl Default for HistorySearchState {
    fn default() -> Self {
        Self {
            query: String::new(),
            limit: PAGE_SIZE,
            is_loading: false,
            has_more: false,
            failed: false,
            generation: 0,
        }
    }
}

/// One history-search intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum HistorySearchEvent {
    /// Search box changed to `value`; same value as the stored query is a no-op.
    UpdateQuery { value: String },
    /// Load the next page: only when idle and `hasMore`.
    LoadMore,
    /// Database answer for the current generation with `received` rows fetched
    /// for the `limit + 1` lookahead. Stale generations are ignored.
    Results { generation: u64, received: u32 },
    /// Database read failed for `generation`. `keepHits` says whether Kotlin
    /// keeps the shown hits (preserving `hasMore` for a load-more retry).
    Failed {
        generation: u64,
        #[serde(rename = "keepHits", default)]
        keep_hits: bool,
    },
    /// Re-run the same query (options changed / retry) without resetting query
    /// or limit. `keepHits` preserves `hasMore` for a retry.
    Restart {
        #[serde(rename = "keepHits", default)]
        keep_hits: bool,
    },
}

impl HistorySearchState {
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
        // serde's positional struct form from accepting `[]`/`[100, ...]` as a
        // state, which would let a wrong wire shape silently restore defaults.
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    /// Serializes the snapshot in the camelCase wire shape.
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &HistorySearchEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            HistorySearchEvent::UpdateQuery { value } => {
                // Same raw value: keep the in-flight request, page size and
                // failures untouched (old `if (value == query) return`).
                if *value == next.query {
                    return next;
                }
                next.query = value.clone();
                next.limit = PAGE_SIZE;
                next.is_loading = !next.query.trim().is_empty();
                next.has_more = false;
                next.failed = false;
                next.generation = next.generation.saturating_add(1);
            }
            HistorySearchEvent::LoadMore => {
                if next.query.trim().is_empty() || next.is_loading || !next.has_more {
                    return next;
                }
                next.limit = next.limit.saturating_add(PAGE_SIZE);
                next.is_loading = true;
                next.failed = false;
                next.generation = next.generation.saturating_add(1);
            }
            HistorySearchEvent::Results {
                generation,
                received,
            } => {
                if next.query.trim().is_empty() || *generation != next.generation {
                    return next;
                }
                next.is_loading = false;
                next.failed = false;
                next.has_more = *received > next.limit;
            }
            HistorySearchEvent::Failed {
                generation,
                keep_hits,
            } => {
                if next.query.trim().is_empty() || *generation != next.generation {
                    return next;
                }
                next.is_loading = false;
                next.failed = true;
                // A failed load-more keeps the shown page (and its "load more"
                // affordance so the user can retry); a failed page without kept
                // hits is a plain failed page with no pagination.
                next.has_more = *keep_hits && next.has_more;
            }
            HistorySearchEvent::Restart { keep_hits } => {
                if next.query.trim().is_empty() {
                    // Nothing to re-run: normalize to the idle blank page.
                    next.limit = PAGE_SIZE;
                    next.is_loading = false;
                    next.has_more = false;
                    next.failed = false;
                    next.generation = next.generation.saturating_add(1);
                } else if *keep_hits {
                    next.is_loading = true;
                    next.failed = false;
                    next.generation = next.generation.saturating_add(1);
                } else {
                    next.is_loading = true;
                    next.has_more = false;
                    next.failed = false;
                    next.generation = next.generation.saturating_add(1);
                }
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: HistorySearchEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    pub fn invariants_hold(&self) -> bool {
        let blank = self.query.trim().is_empty();
        let page_shape = self.limit >= PAGE_SIZE && self.limit % PAGE_SIZE == 0;
        let blank_shape = !blank
            || (self.limit == PAGE_SIZE && !self.is_loading && !self.has_more && !self.failed);
        let activity_shape = !(self.is_loading && self.failed);
        page_shape && blank_shape && activity_shape
    }

    /// Repairs every invariant deterministically:
    /// - a limit that is not a positive multiple of [`PAGE_SIZE`] falls back to
    ///   the default page size;
    /// - a blank query drops every active flag and resets the limit;
    /// - a snapshot that is both loading and failed keeps the loading attempt
    ///   (and its generation) and drops the stale failure.
    fn normalized(mut self) -> Self {
        if self.limit < PAGE_SIZE || self.limit % PAGE_SIZE != 0 {
            self.limit = PAGE_SIZE;
        }
        if self.query.trim().is_empty() {
            self.limit = PAGE_SIZE;
            self.is_loading = false;
            self.has_more = false;
            self.failed = false;
        }
        if self.is_loading {
            self.failed = false;
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = r#"{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}"#;

    fn state(json: &str) -> HistorySearchState {
        HistorySearchState::restore(json).expect("valid state json")
    }

    fn event(json: &str) -> HistorySearchEvent {
        serde_json::from_str(json).expect("valid event json")
    }

    fn apply(state: &HistorySearchState, event: &HistorySearchEvent) -> HistorySearchState {
        let next = state.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    /// Applies one wire-shape event to `state` and checks the invariants.
    fn on(state: &HistorySearchState, json: &str) -> HistorySearchState {
        apply(state, &event(json))
    }

    fn query(value: &str) -> HistorySearchEvent {
        HistorySearchEvent::UpdateQuery {
            value: value.into(),
        }
    }

    fn results(generation: u64, received: u32) -> HistorySearchEvent {
        HistorySearchEvent::Results {
            generation,
            received,
        }
    }

    fn failed(generation: u64, keep_hits: bool) -> HistorySearchEvent {
        HistorySearchEvent::Failed {
            generation,
            keep_hits,
        }
    }

    fn restart(keep_hits: bool) -> HistorySearchEvent {
        HistorySearchEvent::Restart { keep_hits }
    }

    /// Search "needle" and accept a first page of 100 rows out of 101 fetched.
    fn first_page(limit: u32) -> HistorySearchState {
        let mut next = apply(&HistorySearchState::default(), &query("needle"));
        next = apply(&next, &results(1, limit + 1));
        next
    }

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = HistorySearchState::default();
        assert_eq!(default, state(DEFAULT_JSON));
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert!(default.invariants_hold());
    }

    #[test]
    fn searching_state_json_is_locked_and_camel_case() {
        let loading = apply(&HistorySearchState::default(), &query("needle"));
        assert_eq!(
            loading.to_json().unwrap(),
            r#"{"query":"needle","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}"#
        );
        assert_eq!(state(&loading.to_json().unwrap()), loading);

        let more = apply(&loading, &results(1, 101));
        assert_eq!(
            more.to_json().unwrap(),
            r#"{"query":"needle","limit":100,"isLoading":false,"hasMore":true,"failed":false,"generation":1}"#
        );
        let paging = apply(&more, &HistorySearchEvent::LoadMore);
        assert_eq!(
            paging.to_json().unwrap(),
            r#"{"query":"needle","limit":200,"isLoading":true,"hasMore":true,"failed":false,"generation":2}"#
        );
        let kept_failure = apply(&paging, &failed(2, true));
        assert_eq!(
            kept_failure.to_json().unwrap(),
            r#"{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":2}"#
        );
        let restarted = apply(&kept_failure, &restart(false));
        assert_eq!(
            restarted.to_json().unwrap(),
            r#"{"query":"needle","limit":200,"isLoading":true,"hasMore":false,"failed":false,"generation":3}"#
        );
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases = [
            (
                query("needle"),
                r#"{"type":"updateQuery","value":"needle"}"#,
            ),
            (HistorySearchEvent::LoadMore, r#"{"type":"loadMore"}"#),
            (
                results(2, 150),
                r#"{"type":"results","generation":2,"received":150}"#,
            ),
            (
                failed(2, true),
                r#"{"type":"failed","generation":2,"keepHits":true}"#,
            ),
            (
                failed(2, false),
                r#"{"type":"failed","generation":2,"keepHits":false}"#,
            ),
            (restart(false), r#"{"type":"restart","keepHits":false}"#),
            (restart(true), r#"{"type":"restart","keepHits":true}"#),
        ];
        for (value, json) in cases {
            assert_eq!(serde_json::to_string(&value).unwrap(), json);
            assert_eq!(event(json), value, "parsed {json}");
        }

        // `keepHits` is optional on the two retry-ish events; omitting it means
        // "do not keep hits" (plain failed page / options re-search).
        assert_eq!(
            event(r#"{"type":"failed","generation":2}"#),
            failed(2, false)
        );
        assert_eq!(event(r#"{"type":"restart"}"#), restart(false));
    }

    // ── updateQuery ──────────────────────────────────────────────────────────

    #[test]
    fn update_query_starts_a_search_and_preserves_the_raw_value() {
        let next = apply(&HistorySearchState::default(), &query("  needle  "));
        assert_eq!(next.query, "  needle  ");
        assert_eq!(next.limit, PAGE_SIZE);
        assert!(next.is_loading);
        assert!(!next.has_more);
        assert!(!next.failed);
        assert_eq!(next.generation, 1);
    }

    #[test]
    fn same_query_is_a_no_op() {
        let failed_page = apply(&first_page(100), &failed(1, false));
        let snapshot = failed_page.clone();
        // Same raw value after a failure: no retry, no reset, no bump.
        assert_eq!(apply(&failed_page, &query("needle")), snapshot);
        // Even when the current state is loading a first page.
        let loading = apply(&HistorySearchState::default(), &query("needle"));
        assert_eq!(apply(&loading, &query("needle")), loading);
    }

    #[test]
    fn whitespace_query_is_blank_but_preserved() {
        let next = apply(&HistorySearchState::default(), &query("   "));
        assert_eq!(next.query, "   ");
        assert_eq!(next, HistorySearchState::default().apply(&query("   ")));
        assert!(!next.is_loading);
        assert!(!next.has_more);
        assert!(!next.failed);
        assert_eq!(next.limit, PAGE_SIZE);
        assert_eq!(next.generation, 1);
        assert!(next.invariants_hold());

        // Typing after whitespace is a new query that starts loading.
        let typed = apply(&next, &query("  x"));
        assert_eq!(typed.query, "  x");
        assert!(typed.is_loading);
        assert_eq!(typed.generation, 2);
    }

    #[test]
    fn blank_query_resets_to_an_idle_empty_page() {
        let loaded = apply(&first_page(100), &HistorySearchEvent::LoadMore);
        let cleared = apply(&loaded, &query(""));
        assert_eq!(cleared.query, "");
        assert_eq!(cleared.limit, PAGE_SIZE);
        assert!(!cleared.is_loading);
        assert!(!cleared.has_more);
        assert!(!cleared.failed);
        assert_eq!(cleared.generation, 3);

        // Blanking an already blank search is the same value: a no-op that
        // neither bumps the generation nor revives anything.
        let twice = apply(&cleared, &query(""));
        assert_eq!(twice, cleared);
        assert_eq!(twice.generation, 3);
        assert!(!twice.is_loading);
        assert_eq!(twice.limit, PAGE_SIZE);

        // A whitespace-only value differs from the empty string: it is stored
        // raw and still is an idle blank page.
        let spaces = apply(&cleared, &query("   "));
        assert_eq!(spaces.query, "   ");
        assert_eq!(spaces.generation, 4);
        assert!(!spaces.is_loading);
        assert!(!spaces.has_more);
        assert!(!spaces.failed);
    }

    #[test]
    fn new_query_resets_paging_and_drops_the_previous_page() {
        let loaded = apply(&first_page(100), &HistorySearchEvent::LoadMore);
        let with_more = apply(&loaded, &results(2, 201));
        assert!(with_more.invariants_hold());
        assert!(with_more.has_more);
        assert_eq!(with_more.limit, 200);

        let next = apply(&with_more, &query("other"));
        assert_eq!(next.query, "other");
        assert_eq!(next.limit, PAGE_SIZE);
        assert!(next.is_loading);
        assert!(!next.has_more, "the old page's hasMore must not leak");
        assert!(!next.failed);
        assert_eq!(next.generation, 3);
    }

    #[test]
    fn update_query_same_value_after_failure_does_not_retry() {
        let loading = apply(&HistorySearchState::default(), &query("needle"));
        let failed_page = apply(&loading, &failed(1, false));
        assert!(failed_page.failed);
        assert_eq!(apply(&failed_page, &query("needle")), failed_page);
        // A real retry is `restart`.
        let retried = apply(&failed_page, &restart(false));
        assert!(retried.is_loading);
        assert!(!retried.failed);
        assert_eq!(retried.generation, 2);
    }

    // ── loadMore ─────────────────────────────────────────────────────────────

    #[test]
    fn load_more_requires_more_results_and_an_idle_page() {
        // Fresh page: nothing more to load.
        let fresh = HistorySearchState::default();
        assert_eq!(apply(&fresh, &HistorySearchEvent::LoadMore), fresh);

        // First page fully consumed: hasMore is false.
        let exhausted = apply(&first_page(100), &results(1, 100));
        assert!(!exhausted.has_more);
        assert_eq!(apply(&exhausted, &HistorySearchEvent::LoadMore), exhausted);

        // While the first page is still loading.
        let loading = apply(&HistorySearchState::default(), &query("needle"));
        assert_eq!(apply(&loading, &HistorySearchEvent::LoadMore), loading);
    }

    #[test]
    fn load_more_grows_limit_and_generation() {
        let first = first_page(100);
        assert!(first.has_more);
        let more = apply(&first, &HistorySearchEvent::LoadMore);
        assert_eq!(more.query, "needle");
        assert_eq!(more.limit, 200);
        assert!(more.is_loading);
        assert!(
            more.has_more,
            "the button stays until the next page answers"
        );
        assert!(!more.failed);
        assert_eq!(more.generation, 2);

        // A second page with 150 rows is the last one: limit 200, no more.
        let last = apply(&more, &results(2, 150));
        assert_eq!(last.limit, 200);
        assert!(!last.is_loading);
        assert!(!last.has_more);
        assert!(!last.failed);
        assert_eq!(last.generation, 2);
    }

    #[test]
    fn load_more_is_ignored_while_already_loading() {
        let first = first_page(100);
        let loading_more = apply(&first, &HistorySearchEvent::LoadMore);
        assert_eq!(
            apply(&loading_more, &HistorySearchEvent::LoadMore),
            loading_more,
            "paging again while the next page is loading must not add 100"
        );
        assert_eq!(loading_more.limit, 200);
        assert_eq!(loading_more.generation, 2);
    }

    #[test]
    fn load_more_can_walk_across_several_pages() {
        let first = first_page(100);
        let second_loading = apply(&first, &HistorySearchEvent::LoadMore);
        let second = apply(&second_loading, &results(2, 201));
        assert_eq!(second.limit, 200);
        assert!(second.has_more, "201 fetched > 200 kept");

        let third_loading = apply(&second, &HistorySearchEvent::LoadMore);
        assert_eq!(third_loading.limit, 300);
        assert_eq!(third_loading.generation, 3);
        let third = apply(&third_loading, &results(3, 300));
        assert!(!third.has_more, "exactly `limit` rows: no lookahead row");
        assert_eq!(third.limit, 300);

        let after_last = apply(&third, &HistorySearchEvent::LoadMore);
        assert_eq!(after_last, third);
    }

    // ── results ──────────────────────────────────────────────────────────────

    #[test]
    fn results_accept_the_current_generation_and_compute_has_more() {
        let mut current = apply(&HistorySearchState::default(), &query("needle"));

        // `limit + 1` rows fetched: the extra row becomes hasMore = true.
        current = apply(&current, &results(1, 101));
        assert!(!current.is_loading);
        assert!(current.has_more);
        assert!(!current.failed);
        assert_eq!(current.query, "needle");
        assert_eq!(current.limit, 100);

        // Exactly `limit` rows: nothing more.
        let exact = apply(&first_page(100), &results(1, 100));
        assert!(!exact.has_more);
        assert!(!exact.is_loading);

        // Nothing found still finishes the load (no stuck spinner).
        let empty = apply(&first_page(100), &results(1, 0));
        assert!(!empty.is_loading);
        assert!(!empty.has_more);
        assert!(!empty.failed);
        assert_eq!(empty.generation, 1);

        // The boundary follows the current limit, not a hard-coded 100.
        let paging = apply(&first_page(100), &HistorySearchEvent::LoadMore);
        let at_limit = apply(&paging, &results(2, 200));
        assert!(!at_limit.has_more);
        let over_limit = apply(&paging, &results(2, 201));
        assert!(over_limit.has_more);
    }

    #[test]
    fn results_for_the_same_generation_can_refresh_the_page() {
        // A Room flow may re-emit for the same in-flight search after a DB
        // change; each emission replaces the page, exactly like the old collect.
        let first = first_page(100);
        let fewer = apply(&first, &results(1, 50));
        assert_eq!(fewer.limit, 100);
        assert!(!fewer.is_loading);
        assert!(!fewer.has_more);
        assert_eq!(fewer.generation, 1);

        let more_again = apply(&fewer, &results(1, 150));
        assert!(more_again.has_more);
        assert!(!more_again.failed);
    }

    #[test]
    fn stale_results_are_ignored() {
        // Loading "other" (generation 2): an answer for generation 1 arrives
        // late and must not finish the current load or set hasMore.
        let loading = apply(
            &apply(&HistorySearchState::default(), &query("first")),
            &query("other"),
        );
        let stale = apply(&loading, &results(1, 101));
        assert_eq!(stale, loading);
        assert!(stale.is_loading);
        assert!(!stale.has_more);

        // A future/unknown generation is ignored too.
        let future = apply(&loading, &results(3, 101));
        assert_eq!(future, loading);
        // Generation 0 was never a request generation.
        let zero = apply(&loading, &results(0, 101));
        assert_eq!(zero, loading);
    }

    #[test]
    fn results_are_ignored_for_a_blank_query() {
        let default = HistorySearchState::default();
        assert_eq!(apply(&default, &results(0, 101)), default);

        let blank = apply(&apply(&default, &query("x")), &query(""));
        assert!(!blank.is_loading);
        assert_eq!(apply(&blank, &results(blank.generation, 101)), blank);
    }

    #[test]
    fn old_query_results_cannot_overwrite_a_new_query() {
        let first = first_page(100);
        let second_query = apply(&first, &query("second"));
        assert!(second_query.is_loading);
        assert_eq!(second_query.generation, 2);

        // Old generation: ignored, new query keeps loading with no hasMore.
        assert_eq!(apply(&second_query, &results(1, 101)), second_query);

        // Current generation: accepted under the new query.
        let answered = apply(&second_query, &results(2, 3));
        assert_eq!(answered.query, "second");
        assert!(!answered.is_loading);
        assert!(!answered.has_more);
        assert_eq!(answered.generation, 2);
    }

    #[test]
    fn stale_load_more_results_cannot_overwrite_a_new_query() {
        let first = first_page(100);
        let paging = apply(&first, &HistorySearchEvent::LoadMore);
        assert_eq!(paging.limit, 200);
        assert_eq!(paging.generation, 2);

        // User types a new keyword while the second page is in flight.
        let next_query = apply(&paging, &query("second"));
        assert_eq!(next_query.limit, 100);
        assert!(next_query.is_loading);
        assert_eq!(next_query.generation, 3);

        // The old load-more answer (generation 2) arrives late: ignored.
        let late = apply(&next_query, &results(2, 250));
        assert_eq!(late, next_query);
        assert_eq!(late.limit, 100);
        assert_eq!(late.query, "second");

        // The new query's own answer is accepted with its own page size.
        let answered = apply(&late, &results(3, 25));
        assert!(!answered.is_loading);
        assert!(!answered.has_more);
        assert_eq!(answered.query, "second");
        assert_eq!(answered.limit, 100);
    }

    #[test]
    fn stale_load_more_results_cannot_overwrite_a_restarted_search() {
        let first = first_page(100);
        let paging = apply(&first, &HistorySearchEvent::LoadMore);
        assert_eq!(paging.generation, 2);

        // Options changed while the load-more was in flight: same query, reset
        // page, new generation. The limit stays where the user expanded it.
        let restarted = apply(&paging, &restart(false));
        assert_eq!(restarted.query, "needle");
        assert_eq!(restarted.limit, 200);
        assert!(restarted.is_loading);
        assert!(!restarted.has_more);
        assert_eq!(restarted.generation, 3);

        // The old load-more answer (generation 2) must not flip the restart.
        assert_eq!(apply(&restarted, &results(2, 250)), restarted);

        // The restarted request (generation 3) is accepted.
        let answered = apply(&restarted, &results(3, 150));
        assert!(!answered.is_loading);
        assert!(!answered.has_more);
        assert_eq!(answered.limit, 200);
    }

    // ── failed ───────────────────────────────────────────────────────────────

    #[test]
    fn failed_first_page_is_a_plain_failed_page() {
        let loading = apply(&HistorySearchState::default(), &query("needle"));
        let plain = apply(&loading, &failed(1, false));
        assert_eq!(
            plain.to_json().unwrap(),
            r#"{"query":"needle","limit":100,"isLoading":false,"hasMore":false,"failed":true,"generation":1}"#
        );
        assert!(plain.invariants_hold());

        // Omitting `keepHits` on the wire is the same as false.
        assert_eq!(on(&loading, r#"{"type":"failed","generation":1}"#), plain);
    }

    #[test]
    fn failed_load_more_keeps_has_more_and_can_be_retried() {
        let first = first_page(100);
        let paging = apply(&first, &HistorySearchEvent::LoadMore);
        let kept = apply(&paging, &failed(2, true));
        assert!(!kept.is_loading);
        assert!(kept.failed);
        assert!(
            kept.has_more,
            "the kept page can still be paginated / retried"
        );
        assert_eq!(kept.limit, 200);
        assert_eq!(kept.generation, 2);

        // Retry: allowed even though failed, because loading is done and
        // hasMore is still set. A new attempt clears the failure.
        let retried = apply(&kept, &HistorySearchEvent::LoadMore);
        assert_eq!(retried.limit, 300);
        assert!(retried.is_loading);
        assert!(!retried.failed);
        assert!(retried.has_more);
        assert_eq!(retried.generation, 3);

        // Answer for the retry clears everything and ends paging.
        let answered = apply(&retried, &results(3, 120));
        assert!(!answered.is_loading);
        assert!(!answered.failed);
        assert!(!answered.has_more);
        assert_eq!(answered.limit, 300);
        assert_eq!(answered.generation, 3);
    }

    #[test]
    fn failed_without_kept_hits_clears_has_more() {
        // Even if a previous page had more, a failure that does not keep the
        // hits becomes a plain failed page (old `SearchPage(query, failed=true)`).
        let first = first_page(100);
        let paging = apply(&first, &HistorySearchEvent::LoadMore);
        let plain = apply(&paging, &failed(2, false));
        assert!(!plain.is_loading);
        assert!(plain.failed);
        assert!(!plain.has_more);
        assert_eq!(plain.limit, 200, "the page size is not rolled back");

        // No load-more retry is offered from a plain failed page.
        assert_eq!(apply(&plain, &HistorySearchEvent::LoadMore), plain);

        // The same holds for a failure on a refreshed page for the same
        // generation (first page had hasMore, a later emission failed).
        let refreshed = apply(&first, &failed(1, false));
        assert!(refreshed.failed);
        assert!(!refreshed.has_more);
    }

    #[test]
    fn stale_failure_is_ignored() {
        // Old query failing after the user already typed a new one.
        let first = apply(&HistorySearchState::default(), &query("first"));
        let second = apply(&first, &query("second"));
        assert_eq!(apply(&second, &failed(1, false)), second);
        assert_eq!(apply(&second, &failed(1, true)), second);
        assert!(second.is_loading);
        assert!(!second.failed);

        // Old load-more failing after an options restart.
        let first_page = first_page(100);
        let paging = apply(&first_page, &HistorySearchEvent::LoadMore);
        let restarted = apply(&paging, &restart(false));
        let stale = apply(&restarted, &failed(2, true));
        assert_eq!(stale, restarted);
        assert!(stale.is_loading);
        assert!(!stale.failed);
        assert!(!stale.has_more);

        // Unknown/future generation is ignored as well.
        assert_eq!(apply(&restarted, &failed(99, false)), restarted);
    }

    #[test]
    fn failure_is_ignored_for_a_blank_query() {
        let default = HistorySearchState::default();
        assert_eq!(apply(&default, &failed(0, false)), default);

        let blank = apply(&apply(&default, &query("x")), &query(""));
        assert_eq!(apply(&blank, &failed(blank.generation, true)), blank);
        assert!(!blank.failed);
    }

    // ── restart / options re-search ──────────────────────────────────────────

    #[test]
    fn restart_clears_the_page_but_keeps_limit_and_query() {
        let first = first_page(100);
        let paging = apply(&first, &HistorySearchEvent::LoadMore);
        let second = apply(&paging, &results(2, 150));
        assert_eq!(second.limit, 200);

        let restarted = apply(&second, &restart(false));
        assert_eq!(restarted.query, "needle");
        assert_eq!(
            restarted.limit, 200,
            "old startSearch did not reset the limit"
        );
        assert!(restarted.is_loading);
        assert!(!restarted.has_more);
        assert!(!restarted.failed);
        assert_eq!(restarted.generation, 3);
    }

    #[test]
    fn restart_with_keep_hits_preserves_has_more() {
        let paging = apply(&first_page(100), &HistorySearchEvent::LoadMore);
        let kept = apply(&paging, &failed(2, true));

        let retried = apply(&kept, &restart(true));
        assert_eq!(retried.query, "needle");
        assert_eq!(retried.limit, 200);
        assert!(retried.is_loading);
        assert!(retried.has_more, "kept hits stay paginatable");
        assert!(!retried.failed, "a new attempt clears the previous failure");
        assert_eq!(retried.generation, 3);

        // Answer for the retry is accepted and finishes the page.
        let answered = apply(&retried, &results(3, 120));
        assert!(!answered.is_loading);
        assert!(!answered.has_more);
        assert!(!answered.failed);
    }

    #[test]
    fn restart_recovers_from_a_failed_first_page() {
        let loading = apply(&HistorySearchState::default(), &query("needle"));
        let failed_page = apply(&loading, &failed(1, false));
        let retried = apply(&failed_page, &restart(false));
        assert!(retried.is_loading);
        assert!(!retried.failed);
        assert!(!retried.has_more);
        assert_eq!(retried.limit, 100);
        assert_eq!(retried.generation, 2);

        let answered = apply(&retried, &results(2, 101));
        assert!(!answered.is_loading);
        assert!(answered.has_more);
        assert!(!answered.failed);
        assert_eq!(answered.generation, 2);
    }

    #[test]
    fn restart_on_a_blank_query_resets_to_idle() {
        let default = HistorySearchState::default();
        let restarted = apply(&default, &restart(false));
        assert_eq!(restarted.query, "");
        assert_eq!(restarted.limit, PAGE_SIZE);
        assert!(!restarted.is_loading);
        assert!(!restarted.has_more);
        assert!(!restarted.failed);
        assert_eq!(restarted.generation, 1);

        let blank = apply(&apply(&default, &query("x")), &query("  "));
        let normalized = apply(&blank, &restart(true));
        assert_eq!(normalized.query, "  ");
        assert!(!normalized.is_loading);
        assert!(!normalized.has_more);
        assert!(!normalized.failed);
        assert_eq!(normalized.limit, PAGE_SIZE);
        assert_eq!(normalized.generation, blank.generation + 1);
    }

    #[test]
    fn restart_invalidates_the_previous_generation() {
        let first = first_page(100);
        assert!(first.has_more);
        let restarted = apply(&first, &restart(false));
        assert_eq!(restarted.generation, 2);

        // In-flight first-page refresh for generation 1 arrives late.
        assert_eq!(apply(&restarted, &results(1, 101)), restarted);
        // The restarted attempt itself can answer.
        let answered = apply(&restarted, &results(2, 101));
        assert!(answered.has_more);
        assert_eq!(answered.query, "needle");
    }

    // ── generation accounting ────────────────────────────────────────────────

    #[test]
    fn generation_is_monotonic_and_ignored_events_do_not_bump_it() {
        let mut current = HistorySearchState::default();
        assert_eq!(current.generation, 0);

        current = apply(&current, &query("a")); // 1
        current = apply(&current, &results(1, 101)); // unchanged
        assert_eq!(current.generation, 1);

        // Rejected events: stale result, stale failure, loadMore while loading
        // (state is settled here, so force loading first).
        assert_eq!(apply(&current, &results(0, 10)).generation, 1);
        assert_eq!(apply(&current, &failed(0, false)).generation, 1);

        current = apply(&current, &HistorySearchEvent::LoadMore); // 2
        assert_eq!(current.generation, 2);
        assert_eq!(apply(&current, &HistorySearchEvent::LoadMore).generation, 2);

        current = apply(&current, &failed(2, true)); // unchanged
        current = apply(&current, &restart(false)); // 3
        assert_eq!(current.generation, 3);
        current = apply(&current, &results(3, 10)); // unchanged
        current = apply(&current, &query("b")); // 4
        current = apply(&current, &query("")); // 5
        current = apply(&current, &restart(false)); // 6 (blank restart still bumps)
        assert_eq!(current.generation, 6);
        current = apply(&current, &query("c")); // 7
        assert_eq!(current.generation, 7);
        assert!(current.is_loading);
    }

    // ── restore ──────────────────────────────────────────────────────────────

    #[test]
    fn restore_round_trips_a_mid_search_snapshot() {
        let first = first_page(100);
        let paging = apply(&first, &HistorySearchEvent::LoadMore);
        let snapshot = apply(&paging, &failed(2, true));
        let json = snapshot.to_json().unwrap();

        let restored = state(&json);
        assert_eq!(restored, snapshot);
        assert!(restored.invariants_hold());
        // A restored snapshot is still a live state machine: its generation is
        // the one Kotlin would submit results for.
        assert_eq!(restored.generation, 2);
        let retried = apply(&restored, &HistorySearchEvent::LoadMore);
        assert_eq!(retried.generation, 3);
        assert_eq!(retried.limit, 300);
    }

    #[test]
    fn restore_rejects_malformed_or_wrong_shaped_json() {
        // Blank restores the default.
        assert_eq!(state(""), HistorySearchState::default());
        assert_eq!(state("   "), HistorySearchState::default());

        for bad in [
            "not json",
            "{",
            "[]",
            "null",
            r#""needle""#,
            "100",
            r#"{"query":1}"#,
            r#"{"limit":"100"}"#,
            r#"{"isLoading":"yes"}"#,
            r#"{"hasMore":1}"#,
            r#"{"failed":null}"#,
            r#"{"generation":-1}"#,
            r#"{"generation":1.5}"#,
            r#"{"limit":-100}"#,
        ] {
            assert!(
                HistorySearchState::restore(bad).is_err(),
                "expected restore to reject {bad}"
            );
        }
    }

    #[test]
    fn restore_repairs_inconsistent_snapshots() {
        // Unknown fields are ignored, missing fields take defaults.
        let partial = state(r#"{"query":"needle","futureField":{"nested":true}}"#);
        assert_eq!(
            partial,
            HistorySearchState {
                query: "needle".into(),
                ..HistorySearchState::default()
            }
        );

        // A blank query drops the limit and every active flag, but keeps the
        // generation.
        let blank = state(
            r#"{"query":"   ","limit":300,"isLoading":true,"hasMore":true,"failed":true,"generation":9}"#,
        );
        assert_eq!(blank.query, "   ");
        assert_eq!(blank.limit, PAGE_SIZE);
        assert!(!blank.is_loading);
        assert!(!blank.has_more);
        assert!(!blank.failed);
        assert_eq!(blank.generation, 9);
        assert!(blank.invariants_hold());

        // A limit that is not a positive multiple of the page size falls back.
        for bad_limit in [0u32, 1, 99, 101, 150, 250] {
            let repaired = state(&format!(r#"{{"query":"needle","limit":{bad_limit}}}"#));
            assert_eq!(repaired.limit, PAGE_SIZE, "limit {bad_limit}");
            assert!(repaired.invariants_hold());
        }

        // Loading and failed together: the in-flight attempt wins and the
        // stale failure is dropped.
        let both = state(
            r#"{"query":"needle","limit":200,"isLoading":true,"hasMore":true,"failed":true,"generation":4}"#,
        );
        assert!(both.is_loading);
        assert!(!both.failed);
        assert!(both.has_more);
        assert_eq!(both.limit, 200);
        assert_eq!(both.generation, 4);
        assert!(both.invariants_hold());

        // A consistent snapshot survives untouched.
        let active = state(
            r#"{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":4}"#,
        );
        assert!(!active.is_loading);
        assert!(active.has_more);
        assert!(active.failed);
        assert_eq!(active.limit, 200);
        assert_eq!(active.generation, 4);
        assert!(active.invariants_hold());
    }

    #[test]
    fn apply_json_rejects_malformed_events() {
        let current = first_page(100);
        for bad in [
            "",
            "not json",
            "{}",
            "[]",
            "null",
            r#"{"type":"explode"}"#,
            r#"{"type":"updateQuery"}"#,
            r#"{"type":"updateQuery","value":1}"#,
            r#"{"type":"update_query","value":"x"}"#,
            r#"{"type":"results"}"#,
            r#"{"type":"results","generation":1}"#,
            r#"{"type":"results","generation":1,"received":-1}"#,
            r#"{"type":"results","generation":1,"received":"101"}"#,
            r#"{"type":"results","received":101}"#,
            r#"{"type":"failed"}"#,
            r#"{"type":"failed","generation":"1"}"#,
            r#"{"type":"failed","generation":1,"keepHits":"yes"}"#,
            r#"{"type":"restart","keepHits":1}"#,
        ] {
            assert!(current.apply_json(bad).is_err(), "bad event: {bad}");
            // Parsing fails before any transition, so the state is untouched
            // (apply_json takes &self and returns a fresh value).
            assert_eq!(current, first_page(100));
        }
    }
}
