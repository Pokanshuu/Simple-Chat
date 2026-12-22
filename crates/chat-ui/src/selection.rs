//! Multi-select UI state machine: which screen owns the selection session and
//! which entity ids are currently selected.
//!
//! Both `HistoryViewModel` (the conversation drawer) and `FavoritesScreen` used
//! to keep their own `selectionMode`/`selectedIds` pair in Compose state with
//! slightly different hand-written toggles. That state is now one
//! [`SelectionState`] snapshot owned by Rust; Compose reads the snapshot and
//! forwards intents as [`SelectionEvent`] values. `android-bridge` exposes the
//! same state through `NativeCore.selection*` and the Kotlin
//! `SelectionController`.
//!
//! What deliberately stays in Kotlin (side effects and data, not UI state):
//! the selected conversations/favorites themselves, pinning/deleting/assigning
//! folders, which sheet or confirmation dialog is open, and the derived
//! "visible items" that decide when to prune.
//!
//! Wire format is fixed and covered by tests:
//! - states use camelCase fields: `owner`, `active`, `selectedIds`;
//! - events are internally tagged with `type` and camelCase variant/field names,
//!   for example `{"type":"enter","owner":"history","initial":"id"}`,
//!   `{"type":"toggle","id":"id"}`, `{"type":"exit"}`,
//!   `{"type":"setSelected","ids":["a","b"]}` or
//!   `{"type":"prune","validIds":["a","b"]}`.
//!
//! Invariants (enforced by [`SelectionState::normalized`], checked after every
//! event and after restoring a snapshot):
//! 1. Outside an active session both `owner` and `selectedIds` are empty/clear:
//!    `!active => owner == "" && selected_ids.is_empty()`.
//! 2. A non-empty selection implies an active session:
//!    `!selected_ids.is_empty() => active`. The converse is not required:
//!    `Enter { initial: None }` opens a session with nothing selected yet.
//! 3. `selectedIds` never contains duplicates; toggling and pruning preserve
//!    insertion order (toggling an id off and back on appends it at the end).
//! 4. An active session always has a non-blank `owner`; a session cannot be
//!    opened without one. `Exit` clears the owner too, so an exited snapshot is
//!    byte-identical to [`SelectionState::default`].
//!
//! `owner` is an open string so new screens can join without a wire break; the
//! two current values are `history` and `favorites`.

use serde::{Deserialize, Serialize};
use std::collections::HashSet;

/// Everything the drawer and the favorites page used to keep in local Compose
/// state for multi-select.
///
/// Missing JSON fields fall back to [`Default`], so older snapshots keep
/// restoring after new fields are added.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct SelectionState {
    /// Screen that owns the current session (`history` / `favorites`); empty
    /// while no session is active.
    pub owner: String,
    /// `true` while the screen shows checkboxes and the selection action bar.
    pub active: bool,
    /// Selected conversation/favorite ids in the order they were selected.
    pub selected_ids: Vec<String>,
}

impl Default for SelectionState {
    fn default() -> Self {
        Self {
            owner: String::new(),
            active: false,
            selected_ids: Vec::new(),
        }
    }
}

/// One selection intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SelectionEvent {
    /// Open (or restart) a selection session for `owner`. The selected list is
    /// always replaced — `[initial]` when given, `[]` otherwise — so an `Enter`
    /// from a previous session never leaks old ids. A blank owner cannot own a
    /// session and normalizes to the default (inactive) state.
    Enter {
        owner: String,
        #[serde(default)]
        initial: Option<String>,
    },
    /// Add `id` to the selection, or remove it when already selected. Toggling
    /// off then on appends `id` at the end. Ignored while no session is active
    /// (there is nothing to toggle).
    Toggle { id: String },
    /// Close the session: `active = false`, `selectedIds = []` and `owner = ""`.
    /// Idempotent.
    Exit,
    /// Replace the selection with `ids`, deduplicated in first-seen order. Used
    /// by "select all" and by callers that compute a selection set in bulk.
    /// Ignored while no session is active: it carries no owner, so it cannot
    /// implicitly open one; `[]` while active keeps the session open.
    SetSelected { ids: Vec<String> },
    /// Keep only the currently valid ids (`validIds`), in their existing order.
    /// Used when the visible set shrinks after data changes. An empty valid set
    /// clears the ids but keeps the session active (the UI decides to `Exit`).
    /// Ignored while no session is active.
    Prune {
        #[serde(rename = "validIds")]
        valid_ids: Vec<String>,
    },
}

impl SelectionState {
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
        // serde's positional struct form from accepting `[]`/`[true, ...]` as a
        // state, which would let a wrong wire shape silently restore defaults.
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    /// Serializes the snapshot in the camelCase wire shape.
    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &SelectionEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            SelectionEvent::Enter { owner, initial } => {
                // Always reset: the previous session's ids never survive.
                next.owner = owner.clone();
                next.active = true;
                next.selected_ids = initial.iter().cloned().collect();
            }
            SelectionEvent::Toggle { id } => {
                if next.active {
                    if let Some(index) = next.selected_ids.iter().position(|current| current == id)
                    {
                        next.selected_ids.remove(index);
                    } else {
                        next.selected_ids.push(id.clone());
                    }
                }
            }
            SelectionEvent::Exit => {
                next.active = false;
                next.selected_ids.clear();
                // `normalized` also clears the owner of an inactive session.
            }
            SelectionEvent::SetSelected { ids } => {
                if next.active {
                    next.selected_ids.clear();
                    for id in ids {
                        if !next.selected_ids.contains(id) {
                            next.selected_ids.push(id.clone());
                        }
                    }
                }
            }
            SelectionEvent::Prune { valid_ids } => {
                if next.active {
                    let valid: HashSet<&str> = valid_ids.iter().map(String::as_str).collect();
                    next.selected_ids.retain(|id| valid.contains(id.as_str()));
                }
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SelectionEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    pub fn invariants_hold(&self) -> bool {
        let owner_shape = if self.active {
            !self.owner.trim().is_empty()
        } else {
            self.owner.is_empty()
        };
        // `!active => selected empty` is the same statement as
        // `selected non-empty => active`.
        let selection_shape = self.active || self.selected_ids.is_empty();
        let mut seen = HashSet::new();
        let unique = self.selected_ids.iter().all(|id| seen.insert(id));
        owner_shape && selection_shape && unique
    }

    /// Repairs every invariant deterministically:
    /// - an inactive session drops its owner and selected ids;
    /// - an active session drops duplicate ids while keeping first-seen order;
    /// - an active session without a non-blank owner is not a session at all,
    ///   so it falls back to the default inactive state.
    fn normalized(mut self) -> Self {
        if !self.active {
            self.owner.clear();
            self.selected_ids.clear();
            return self;
        }
        let mut seen = HashSet::new();
        self.selected_ids.retain(|id| seen.insert(id.clone()));
        if self.owner.trim().is_empty() {
            self.owner.clear();
            self.selected_ids.clear();
            self.active = false;
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = r#"{"owner":"","active":false,"selectedIds":[]}"#;

    fn state(json: &str) -> SelectionState {
        SelectionState::restore(json).expect("valid state json")
    }

    fn event(json: &str) -> SelectionEvent {
        serde_json::from_str(json).expect("valid event json")
    }

    fn apply(state: &SelectionState, event: &SelectionEvent) -> SelectionState {
        let next = state.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    fn enter(owner: &str) -> SelectionEvent {
        SelectionEvent::Enter {
            owner: owner.into(),
            initial: None,
        }
    }

    fn enter_with(owner: &str, initial: &str) -> SelectionEvent {
        SelectionEvent::Enter {
            owner: owner.into(),
            initial: Some(initial.into()),
        }
    }

    fn toggle(id: &str) -> SelectionEvent {
        SelectionEvent::Toggle { id: id.into() }
    }

    fn selected(ids: &[&str]) -> SelectionEvent {
        SelectionEvent::SetSelected {
            ids: ids.iter().map(|id| (*id).into()).collect(),
        }
    }

    fn prune(ids: &[&str]) -> SelectionEvent {
        SelectionEvent::Prune {
            valid_ids: ids.iter().map(|id| (*id).into()).collect(),
        }
    }

    fn history_with(ids: &[&str]) -> SelectionState {
        let mut next = apply(&SelectionState::default(), &enter("history"));
        for id in ids {
            next = apply(&next, &toggle(id));
        }
        next
    }

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = SelectionState::default();
        assert_eq!(default, state(DEFAULT_JSON));
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert!(default.invariants_hold());
    }

    #[test]
    fn active_state_json_is_locked_and_camel_case() {
        let next = apply(&history_with(&["b", "a"]), &toggle("c"));
        assert_eq!(
            next.to_json().unwrap(),
            r#"{"owner":"history","active":true,"selectedIds":["b","a","c"]}"#
        );
        // The serialized snapshot restores to the exact same value.
        assert_eq!(state(&next.to_json().unwrap()), next);
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases = [
            (
                SelectionEvent::Enter {
                    owner: "history".into(),
                    initial: Some("id".into()),
                },
                r#"{"type":"enter","owner":"history","initial":"id"}"#,
            ),
            (
                SelectionEvent::Enter {
                    owner: "favorites".into(),
                    initial: None,
                },
                r#"{"type":"enter","owner":"favorites","initial":null}"#,
            ),
            (
                SelectionEvent::Toggle { id: "id".into() },
                r#"{"type":"toggle","id":"id"}"#,
            ),
            (SelectionEvent::Exit, r#"{"type":"exit"}"#),
            (
                SelectionEvent::SetSelected {
                    ids: vec!["a".into(), "b".into()],
                },
                r#"{"type":"setSelected","ids":["a","b"]}"#,
            ),
            (
                SelectionEvent::Prune {
                    valid_ids: vec!["a".into(), "b".into()],
                },
                r#"{"type":"prune","validIds":["a","b"]}"#,
            ),
        ];
        for (value, json) in &cases {
            assert_eq!(&serde_json::to_string(value).unwrap(), json);
            assert_eq!(&event(json), value);
        }
    }

    #[test]
    fn enter_initial_is_optional_and_snake_case_is_not_accepted() {
        // `initial` may be omitted; it defaults to `None`.
        assert_eq!(
            event(r#"{"type":"enter","owner":"history"}"#),
            SelectionEvent::Enter {
                owner: "history".into(),
                initial: None,
            }
        );
        assert_eq!(
            event(r#"{"type":"enter","owner":"history","initial":null}"#),
            SelectionEvent::Enter {
                owner: "history".into(),
                initial: None,
            }
        );
        // Wire names are camelCase only.
        assert!(serde_json::from_str::<SelectionEvent>(
            r#"{"type":"enter","owner":"history","initial":"id"}"#
        )
        .is_ok());
        assert!(
            serde_json::from_str::<SelectionEvent>(r#"{"type":"setSelected","ids":["a"]}"#).is_ok()
        );
        assert!(
            serde_json::from_str::<SelectionEvent>(r#"{"type":"set_selected","ids":["a"]}"#)
                .is_err()
        );
        assert!(
            serde_json::from_str::<SelectionEvent>(r#"{"type":"prune","valid_ids":["a"]}"#)
                .is_err()
        );
        assert!(serde_json::from_str::<SelectionEvent>(r#"{"type":"toggle","id":"a"}"#).is_ok());
        assert!(serde_json::from_str::<SelectionEvent>(r#"{"type":"toggle","key":"a"}"#).is_err());
    }

    #[test]
    fn malformed_events_are_rejected_without_changing_the_state() {
        let active = history_with(&["a"]);
        for bad in [
            "",
            "not json",
            "[]",
            r#"{"type":"explode"}"#,
            r#"{"type":"enter"}"#,
            r#"{"type":"enter","owner":1}"#,
            r#"{"type":"enter","owner":"history","initial":7}"#,
            r#"{"type":"toggle"}"#,
            r#"{"type":"toggle","id":null}"#,
            r#"{"type":"setSelected"}"#,
            r#"{"type":"setSelected","ids":"a"}"#,
            r#"{"type":"prune"}"#,
            r#"{"type":"prune","validIds":"a"}"#,
        ] {
            assert!(active.apply_json(bad).is_err(), "bad event accepted: {bad}");
        }
        // Rejected events never mutate the caller's snapshot.
        assert_eq!(active, history_with(&["a"]));
        assert!(active
            .apply_json(r#"{"type":"exit"}"#)
            .unwrap()
            .invariants_hold());
    }

    // ── Enter ────────────────────────────────────────────────────────────────

    #[test]
    fn enter_with_initial_opens_a_session_with_that_id() {
        let next = apply(&SelectionState::default(), &enter_with("history", "id"));
        assert_eq!(next.owner, "history");
        assert!(next.active);
        assert_eq!(next.selected_ids, vec!["id"]);
        assert_eq!(
            next.to_json().unwrap(),
            r#"{"owner":"history","active":true,"selectedIds":["id"]}"#
        );
    }

    #[test]
    fn enter_without_initial_opens_an_empty_session() {
        // "Manage selection" opens the mode with nothing selected: active does
        // not imply a non-empty selection.
        let next = apply(&SelectionState::default(), &enter("favorites"));
        assert_eq!(next.owner, "favorites");
        assert!(next.active);
        assert!(next.selected_ids.is_empty());
        assert!(next.invariants_hold());
    }

    #[test]
    fn enter_always_resets_the_previous_session() {
        let previous = history_with(&["a", "b"]);
        let next = apply(&previous, &enter_with("favorites", "x"));
        assert_eq!(next.owner, "favorites");
        assert!(next.active);
        assert_eq!(next.selected_ids, vec!["x"]);
        // The previous ids are gone even when re-entering the same owner.
        let same_owner = apply(&previous, &enter_with("history", "z"));
        assert_eq!(same_owner.selected_ids, vec!["z"]);
        // A fresh Enter with no initial clears ids but keeps the session open.
        let empty = apply(&previous, &enter("history"));
        assert_eq!(empty.owner, "history");
        assert!(empty.active);
        assert!(empty.selected_ids.is_empty());
        // Re-entering from a favorite session does not keep the old owner.
        let again = apply(&next, &enter("history"));
        assert_eq!(again.owner, "history");
    }

    #[test]
    fn enter_with_a_blank_owner_does_not_open_a_session() {
        for owner in ["", " ", "\t\n"] {
            let next = apply(&SelectionState::default(), &enter_with(owner, "a"));
            assert_eq!(next, SelectionState::default(), "owner {owner:?}");
            assert!(next.invariants_hold());
            // Entering with a blank owner from an active session closes it.
            let closed = apply(&history_with(&["a"]), &enter_with(owner, "b"));
            assert_eq!(closed, SelectionState::default(), "owner {owner:?}");
        }
    }

    #[test]
    fn entering_an_already_selected_initial_id_yields_a_single_id() {
        let previous = history_with(&["a"]);
        let next = apply(&previous, &enter_with("history", "a"));
        assert_eq!(next.selected_ids, vec!["a"]);
        assert!(next.invariants_hold());
    }

    // ── Toggle ───────────────────────────────────────────────────────────────

    #[test]
    fn toggle_adds_and_removes_while_preserving_insertion_order() {
        let state = apply(&SelectionState::default(), &enter("history"));
        let state = apply(&state, &toggle("a"));
        let state = apply(&state, &toggle("b"));
        let state = apply(&state, &toggle("c"));
        assert_eq!(state.selected_ids, vec!["a", "b", "c"]);
        // Removing the middle id keeps the order of the rest.
        let state = apply(&state, &toggle("b"));
        assert_eq!(state.selected_ids, vec!["a", "c"]);
        // Toggling it on again appends it at the end (insertion order).
        let state = apply(&state, &toggle("b"));
        assert_eq!(state.selected_ids, vec!["a", "c", "b"]);
        // Toggling off then on moves an id to the end: removing "a" leaves
        // ["c", "b"] and re-adding it appends, yielding ["c", "b", "a"].
        let state = apply(&state, &toggle("a"));
        let state = apply(&state, &toggle("a"));
        assert_eq!(state.selected_ids, vec!["c", "b", "a"]);
        assert_eq!(state.owner, "history");
        assert!(state.active);
    }

    #[test]
    fn toggle_can_empty_an_active_session_without_closing_it() {
        let state = apply(&history_with(&["a"]), &toggle("a"));
        assert!(state.active, "deselecting the last id keeps the mode open");
        assert_eq!(state.owner, "history");
        assert!(state.selected_ids.is_empty());
    }

    #[test]
    fn toggle_is_ignored_while_inactive() {
        let state = apply(&SelectionState::default(), &toggle("a"));
        assert_eq!(state, SelectionState::default());
        // After Exit the old ids cannot be toggled back into existence.
        let exited = apply(&history_with(&["a", "b"]), &SelectionEvent::Exit);
        let toggled = apply(&exited, &toggle("a"));
        assert_eq!(toggled, SelectionState::default());
    }

    #[test]
    fn toggle_accepts_ids_that_look_like_other_owners() {
        // The state machine does not validate ids against any catalog; Prune is
        // how callers drop stale ids.
        let state = history_with(&["favorites", "history", ""]);
        assert_eq!(state.selected_ids, vec!["favorites", "history", ""]);
        assert!(state.invariants_hold());
        let pruned = apply(&state, &prune(&["history"]));
        assert_eq!(pruned.selected_ids, vec!["history"]);
    }

    // ── Exit ─────────────────────────────────────────────────────────────────

    #[test]
    fn exit_closes_the_session_and_clears_owner_and_ids() {
        let state = apply(&history_with(&["a", "b"]), &SelectionEvent::Exit);
        assert_eq!(state, SelectionState::default());
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        // Exit is idempotent.
        assert_eq!(
            apply(&state, &SelectionEvent::Exit),
            SelectionState::default()
        );
        // Exit after an empty active session is the same default state.
        let empty = apply(&SelectionState::default(), &enter("favorites"));
        assert_eq!(
            apply(&empty, &SelectionEvent::Exit),
            SelectionState::default()
        );
        // Exit then Enter starts clean, regardless of the previous ids.
        let reopened = apply(&state, &enter_with("favorites", "z"));
        assert_eq!(reopened.selected_ids, vec!["z"]);
        assert_eq!(reopened.owner, "favorites");
    }

    // ── SetSelected ──────────────────────────────────────────────────────────

    #[test]
    fn set_selected_dedupes_and_preserves_first_seen_order() {
        let state = history_with(&["a"]);
        let next = apply(&state, &selected(&["c", "a", "b", "a", "c"]));
        assert_eq!(next.selected_ids, vec!["c", "a", "b"]);
        assert!(next.active);
        assert_eq!(next.owner, "history");
        // Replacing with an empty list keeps the session (mode) active.
        let cleared = apply(&next, &selected(&[]));
        assert!(cleared.active);
        assert_eq!(cleared.owner, "history");
        assert!(cleared.selected_ids.is_empty());
    }

    #[test]
    fn set_selected_is_ignored_while_inactive() {
        // It carries no owner, so it cannot implicitly open a session.
        let state = apply(&SelectionState::default(), &selected(&["a", "b"]));
        assert_eq!(state, SelectionState::default());
        let exited = apply(&history_with(&["a"]), &SelectionEvent::Exit);
        assert_eq!(
            apply(&exited, &selected(&["a", "b"])),
            SelectionState::default()
        );
    }

    // ── Prune ────────────────────────────────────────────────────────────────

    #[test]
    fn prune_keeps_valid_ids_in_their_existing_order() {
        let state = history_with(&["a", "b", "c", "d"]);
        // The valid list's order is irrelevant; the selection order wins.
        let next = apply(&state, &prune(&["d", "b", "z", "d", "c"]));
        assert_eq!(next.selected_ids, vec!["b", "c", "d"]);
        assert_eq!(next.owner, "history");
        assert!(next.active);
        // A valid set disjoint from the selection clears ids but keeps the mode.
        let none = apply(&next, &prune(&["x", "y"]));
        assert!(none.active);
        assert_eq!(none.owner, "history");
        assert!(none.selected_ids.is_empty());
        // Pruning to an empty valid set behaves the same way.
        let empty = apply(&next, &prune(&[]));
        assert!(empty.active);
        assert!(empty.selected_ids.is_empty());
    }

    #[test]
    fn prune_is_ignored_while_inactive_and_never_activates_or_exits() {
        let state = apply(&SelectionState::default(), &prune(&["a"]));
        assert_eq!(state, SelectionState::default());
        let exited = apply(&history_with(&["a"]), &SelectionEvent::Exit);
        assert_eq!(apply(&exited, &prune(&["a"])), SelectionState::default());
        // Pruning every id does not exit; the UI calls Exit explicitly.
        let state = history_with(&["a"]);
        let next = apply(&state, &prune(&[]));
        assert!(next.active);
        assert_eq!(next.owner, "history");
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    #[test]
    fn restore_round_trips_valid_snapshots() {
        let saved = r#"{"owner":"favorites","active":true,"selectedIds":["a","b"]}"#;
        let state = state(saved);
        assert_eq!(state.owner, "favorites");
        assert!(state.active);
        assert_eq!(state.selected_ids, vec!["a", "b"]);
        assert_eq!(state.to_json().unwrap(), saved);
    }

    #[test]
    fn restore_repairs_inconsistent_but_well_typed_snapshots() {
        // Inactive with leftovers: both owner and ids are dropped.
        let dangling = state(r#"{"owner":"history","active":false,"selectedIds":["a"]}"#);
        assert_eq!(dangling, SelectionState::default());
        assert_eq!(dangling.to_json().unwrap(), DEFAULT_JSON);
        // Inactive with only an owner is already exited.
        assert_eq!(
            state(r#"{"owner":"history","active":false,"selectedIds":[]}"#),
            SelectionState::default()
        );
        // Selected ids without an active session are cleared.
        assert_eq!(
            state(r#"{"owner":"","active":false,"selectedIds":["a","b"]}"#),
            SelectionState::default()
        );
        // Active without an owner is not a session.
        assert_eq!(
            state(r#"{"owner":"","active":true,"selectedIds":["a"]}"#),
            SelectionState::default()
        );
        assert_eq!(
            state(r#"{"owner":"   ","active":true,"selectedIds":["a"]}"#),
            SelectionState::default()
        );
        // Duplicates are removed while keeping first-seen order.
        let deduped =
            state(r#"{"owner":"history","active":true,"selectedIds":["b","a","b","c","a"]}"#);
        assert_eq!(deduped.owner, "history");
        assert!(deduped.active);
        assert_eq!(deduped.selected_ids, vec!["b", "a", "c"]);
        assert!(deduped.invariants_hold());
        // An active empty session is valid and survives a round trip.
        let empty = state(r#"{"owner":"favorites","active":true,"selectedIds":[]}"#);
        assert!(empty.active);
        assert_eq!(empty.owner, "favorites");
        assert_eq!(
            empty.to_json().unwrap(),
            r#"{"owner":"favorites","active":true,"selectedIds":[]}"#
        );
    }

    #[test]
    fn restore_tolerates_missing_and_unknown_fields_but_rejects_wrong_shapes() {
        // Missing fields take their defaults; unknown fields are ignored.
        assert_eq!(state("{}"), SelectionState::default());
        assert_eq!(
            state(r#"{"owner":"history","active":true}"#),
            SelectionState {
                owner: "history".into(),
                active: true,
                selected_ids: Vec::new(),
            }
        );
        assert_eq!(
            state(
                r#"{"futureField":{"nested":true},"owner":"history","active":true,"selectedIds":["a"],"later":1}"#
            ),
            SelectionState {
                owner: "history".into(),
                active: true,
                selected_ids: vec!["a".into()],
            }
        );
        // Blank input restores the default, matching the other UI snapshots.
        assert_eq!(state(""), SelectionState::default());
        assert_eq!(state("   \n"), SelectionState::default());
        // Malformed JSON, non-object shapes and wrong field types are errors.
        for bad in [
            "not json",
            "{",
            "[]",
            "[true]",
            r#"{"selectedIds":"a"}"#,
            r#"{"selectedIds":[1]}"#,
            r#"{"owner":1}"#,
            r#"{"active":"yes"}"#,
            r#"null"#,
        ] {
            assert!(
                SelectionState::restore(bad).is_err(),
                "bad snapshot accepted: {bad}"
            );
        }
    }

    // ── Invariants across the event space ────────────────────────────────────

    #[test]
    fn every_event_from_every_reachable_state_preserves_the_invariants() {
        let states = [
            SelectionState::default(),
            apply(&SelectionState::default(), &enter("history")),
            history_with(&["a", "b", "c"]),
            apply(&history_with(&["a", "b"]), &SelectionEvent::Exit),
        ];
        let events = [
            enter("history"),
            enter("favorites"),
            enter_with("history", "a"),
            enter_with("favorites", "x"),
            enter_with("", "a"),
            enter_with("   ", "a"),
            toggle("a"),
            toggle("b"),
            toggle("x"),
            toggle(""),
            selected(&[]),
            selected(&["a"]),
            selected(&["a", "b", "a"]),
            prune(&[]),
            prune(&["a"]),
            prune(&["a", "c", "z"]),
            SelectionEvent::Exit,
        ];
        for state in &states {
            assert!(state.invariants_hold(), "initial state invalid: {state:?}");
            for action in &events {
                let next = state.apply(action);
                assert!(
                    next.invariants_hold(),
                    "invariant broken by {action:?} on {state:?}: {next:?}"
                );
                // normalized is idempotent and canonical: re-applying
                // normalization (through restore of its wire form) changes nothing.
                let round_trip = SelectionState::restore(&next.to_json().unwrap()).unwrap();
                assert_eq!(round_trip, next, "not canonical after {action:?}");
            }
        }
    }

    #[test]
    fn json_round_trip_never_breaks_invariants_for_inconsistent_inputs() {
        for raw in [
            DEFAULT_JSON,
            r#"{"owner":"history","active":false,"selectedIds":["a","a"]}"#,
            r#"{"owner":"history","active":true,"selectedIds":["a","a","b"]}"#,
            r#"{"owner":"","active":true,"selectedIds":[]}"#,
            r#"{"owner":"favorites","active":true,"selectedIds":[]}"#,
        ] {
            let parsed = state(raw);
            assert!(
                parsed.invariants_hold(),
                "restore produced invalid state for {raw}"
            );
            assert_eq!(state(&parsed.to_json().unwrap()), parsed);
        }
    }
}
