//! Chat share / multi-select delete group selection state.
//!
//! `MessageShareSelection` used to keep `active` and `selectedIds` in Compose
//! `mutableStateOf` inside `MessageShare.kt` and re-implemented the group rules
//! in Kotlin. That state is now one [`ShareSelectionState`] snapshot owned by
//! Rust; Compose reads the snapshot and forwards intents as
//! [`ShareSelectionEvent`] values. `android-bridge` exposes the same state
//! through `NativeCore.shareSelection*` and the Kotlin
//! `ShareSelectionController` / `MessageShareSelection` facade.
//!
//! What deliberately stays in Kotlin:
//! - the messages/groups themselves (`MessageShareGroup.available` is derived
//!   from streaming state, non-blank content and attachments);
//! - `selected(groups)`, the pure filter that returns the selected groups in
//!   group order (`available && id in selectedIds`);
//! - exporting, deleting, dialogs and the "delete selection mode" flag.
//!
//! Wire format is fixed and covered by tests:
//! - states use camelCase fields: `active`, `selectedIds`;
//! - events are internally tagged with `type` and camelCase variant/field names,
//!   for example
//!   `{"type":"begin","messageId":"m","groups":[{"id":"g","available":true,"messageIds":["m"]}]}`,
//!   `{"type":"toggle","groupId":"g","available":true}`,
//!   `{"type":"toggleAll","availableIds":["g"]}`,
//!   `{"type":"reconcile","availableIds":["g"]}`,
//!   `{"type":"close"}` or `{"type":"setSelected","ids":["g"]}`.
//!
//! Business rules (the old `MessageShareSelection` semantics):
//! - `begin` activates only when `messageId` belongs to an *available* group.
//!   It then selects exactly that group's id (the first matching group wins).
//!   When no available group contains the message, the state is left
//!   completely unchanged — an already active selection survives a `begin`
//!   for a streaming/deleted message, matching the old `?: return`.
//! - `toggle` adds/removes one group id and ignores unavailable groups.
//!   Deselecting the last id keeps the session active.
//! - `toggleAll` uses set semantics: when every available id is already
//!   selected, the selection is cleared; otherwise it becomes exactly the set
//!   of available ids (stale ids are dropped). With no available ids the
//!   "everything is selected" check is vacuously true, so the selection is
//!   cleared while the session stays active.
//! - `reconcile` keeps only still-available ids in their existing order; it
//!   never opens or closes the session (an empty result keeps `active`).
//! - `close` returns to the default (inactive, empty) snapshot and is
//!   idempotent. Closing the *event* does not release the native handle;
//!   another `begin` may follow on the same handle.
//!
//! Invariants (enforced by [`ShareSelectionState::normalized`], checked after
//! every event and after restoring a snapshot):
//! 1. An inactive snapshot has no selected ids: `!active => selected_ids.is_empty()`.
//!    The converse is not required: `toggleAll` clearing a full selection keeps
//!    the session active with nothing selected.
//! 2. `selectedIds` never contains duplicates.
//!
//! `begin` is the only event that opens a session. `toggle`, `toggleAll`,
//! `reconcile` and `setSelected` are ignored while inactive: they carry no
//! intent to enter selection mode, and an inactive snapshot is always empty.
//! (The old Kotlin object could be poked into `active == false` with a
//! non-empty set, but ChatScreen only ever renders those controls while
//! active, so that state was unreachable in the app.)

use serde::{Deserialize, Serialize};
use std::collections::HashSet;

/// Everything `MessageShareSelection` used to keep in local Compose state.
///
/// Missing JSON fields fall back to [`Default`], so older snapshots keep
/// restoring after new fields are added.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ShareSelectionState {
    /// `true` while the chat page shows share/delete checkboxes and its action
    /// bar.
    pub active: bool,
    /// Selected share-group ids. Order is preserved; membership is what the UI
    /// renders, and `selected(groups)` re-orders to group order in Kotlin.
    pub selected_ids: Vec<String>,
}

/// The part of a `MessageShareGroup` the state machine needs: its id, whether
/// it can be shared/deleted right now, and the message ids it contains.
/// Messages themselves never cross the bridge.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShareSelectionGroup {
    pub id: String,
    pub available: bool,
    pub message_ids: Vec<String>,
}

/// One selection intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ShareSelectionEvent {
    /// Long-press/enter selection on `messageId`. The first *available* group
    /// whose `messageIds` contain `messageId` becomes the only selected group
    /// and the session opens. No match leaves the state unchanged.
    Begin {
        #[serde(rename = "messageId")]
        message_id: String,
        groups: Vec<ShareSelectionGroup>,
    },
    /// Add `groupId` to the selection, or remove it when already selected.
    /// Unavailable groups and inactive sessions are ignored; toggling off then
    /// on appends the id at the end.
    Toggle {
        #[serde(rename = "groupId")]
        group_id: String,
        available: bool,
    },
    /// "Select all": if every `availableIds` entry is selected, clear the
    /// selection (keeping the session active); otherwise replace it with
    /// `availableIds`, deduplicated in first-seen order. An empty list counts
    /// as "all selected" and clears the selection. Ignored while inactive.
    ToggleAll {
        #[serde(rename = "availableIds")]
        available_ids: Vec<String>,
    },
    /// Keep only selected ids still listed in `availableIds`, in their existing
    /// order. An empty list clears the ids but keeps the session active.
    /// Ignored while inactive.
    Reconcile {
        #[serde(rename = "availableIds")]
        available_ids: Vec<String>,
    },
    /// Leave selection mode: `active = false` and `selectedIds = []`. The
    /// native handle stays usable for a later `Begin`.
    Close,
    /// Replace the selection with `ids`, deduplicated in first-seen order.
    /// Ignored while inactive; an empty list keeps an active session open.
    SetSelected { ids: Vec<String> },
}

impl ShareSelectionState {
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
    pub fn apply(&self, event: &ShareSelectionEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ShareSelectionEvent::Begin { message_id, groups } => {
                // First available group containing the message, like the old
                // `groups.firstOrNull { it.available && it.messages.any { ... } }`.
                let found = groups.iter().find(|group| {
                    group.available && group.message_ids.iter().any(|id| id == message_id)
                });
                // No match is the old `?: return`: keep the previous state
                // (including an active selection) untouched.
                if let Some(group) = found {
                    next.active = true;
                    next.selected_ids.clear();
                    next.selected_ids.push(group.id.clone());
                }
            }
            ShareSelectionEvent::Toggle {
                group_id,
                available,
            } => {
                if next.active && *available {
                    if let Some(index) = next
                        .selected_ids
                        .iter()
                        .position(|current| current == group_id)
                    {
                        next.selected_ids.remove(index);
                    } else {
                        next.selected_ids.push(group_id.clone());
                    }
                }
            }
            ShareSelectionEvent::ToggleAll { available_ids } => {
                if next.active {
                    // Set semantics: the order of `availableIds` is not part of
                    // the contract, but dedupe first-seen so the snapshot never
                    // contains duplicates.
                    let available = dedupe(available_ids);
                    // `containsAll(empty)` is true, so an empty available set
                    // clears the selection while keeping the session active.
                    if available.iter().all(|id| next.selected_ids.contains(id)) {
                        next.selected_ids.clear();
                    } else {
                        next.selected_ids = available;
                    }
                }
            }
            ShareSelectionEvent::Reconcile { available_ids } => {
                if next.active {
                    let valid: HashSet<&str> = available_ids.iter().map(String::as_str).collect();
                    next.selected_ids.retain(|id| valid.contains(id.as_str()));
                }
            }
            ShareSelectionEvent::Close => {
                next.active = false;
                next.selected_ids.clear();
            }
            ShareSelectionEvent::SetSelected { ids } => {
                if next.active {
                    next.selected_ids.clear();
                    for id in ids {
                        if !next.selected_ids.contains(id) {
                            next.selected_ids.push(id.clone());
                        }
                    }
                }
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ShareSelectionEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level.
    pub fn invariants_hold(&self) -> bool {
        // `!active => selected empty` is the same statement as
        // `selected non-empty => active`.
        let selection_shape = self.active || self.selected_ids.is_empty();
        let mut seen = HashSet::new();
        let unique = self.selected_ids.iter().all(|id| seen.insert(id));
        selection_shape && unique
    }

    /// Repairs every invariant deterministically:
    /// - an inactive snapshot drops any selected ids;
    /// - an active snapshot drops duplicate ids while keeping first-seen order.
    fn normalized(mut self) -> Self {
        if !self.active {
            self.selected_ids.clear();
            return self;
        }
        let mut seen = HashSet::new();
        self.selected_ids.retain(|id| seen.insert(id.clone()));
        self
    }
}

/// Deduplicates ids in first-seen order.
fn dedupe(ids: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    ids.iter()
        .filter(|id| seen.insert((*id).as_str()))
        .cloned()
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = r#"{"active":false,"selectedIds":[]}"#;

    fn state(json: &str) -> ShareSelectionState {
        ShareSelectionState::restore(json).expect("valid state json")
    }

    fn event(json: &str) -> ShareSelectionEvent {
        serde_json::from_str(json).expect("valid event json")
    }

    fn apply(state: &ShareSelectionState, event: &ShareSelectionEvent) -> ShareSelectionState {
        let next = state.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    fn group(id: &str, available: bool, message_ids: &[&str]) -> ShareSelectionGroup {
        ShareSelectionGroup {
            id: id.into(),
            available,
            message_ids: message_ids.iter().map(|id| (*id).into()).collect(),
        }
    }

    /// Two available groups (`g1`, `g2`) and one unavailable group (`g3`).
    fn standard_groups() -> Vec<ShareSelectionGroup> {
        vec![
            group("g1", true, &["m1", "a1"]),
            group("g2", true, &["m2", "a2"]),
            group("g3", false, &["m3", "a3"]),
        ]
    }

    fn begin(message_id: &str) -> ShareSelectionEvent {
        begin_in(message_id, standard_groups())
    }

    fn begin_in(message_id: &str, groups: Vec<ShareSelectionGroup>) -> ShareSelectionEvent {
        ShareSelectionEvent::Begin {
            message_id: message_id.into(),
            groups,
        }
    }

    fn toggle(group_id: &str, available: bool) -> ShareSelectionEvent {
        ShareSelectionEvent::Toggle {
            group_id: group_id.into(),
            available,
        }
    }

    fn toggle_all(ids: &[&str]) -> ShareSelectionEvent {
        ShareSelectionEvent::ToggleAll {
            available_ids: ids.iter().map(|id| (*id).into()).collect(),
        }
    }

    fn reconcile(ids: &[&str]) -> ShareSelectionEvent {
        ShareSelectionEvent::Reconcile {
            available_ids: ids.iter().map(|id| (*id).into()).collect(),
        }
    }

    fn selected(ids: &[&str]) -> ShareSelectionEvent {
        ShareSelectionEvent::SetSelected {
            ids: ids.iter().map(|id| (*id).into()).collect(),
        }
    }

    /// Opens the session on `g1`, then toggles every other listed id on.
    fn with_selected(ids: &[&str]) -> ShareSelectionState {
        let mut next = apply(&ShareSelectionState::default(), &begin("m1"));
        for id in ids {
            if *id != "g1" {
                next = apply(&next, &toggle(id, true));
            }
        }
        next
    }

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = ShareSelectionState::default();
        assert_eq!(default, state(DEFAULT_JSON));
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert!(default.invariants_hold());
    }

    #[test]
    fn active_state_json_is_locked_and_camel_case() {
        let next = apply(&with_selected(&["g1", "g2"]), &toggle("g3", true));
        assert_eq!(
            next.to_json().unwrap(),
            r#"{"active":true,"selectedIds":["g1","g2","g3"]}"#
        );
        // The serialized snapshot restores to the exact same value.
        assert_eq!(state(&next.to_json().unwrap()), next);
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases = [
            (
                ShareSelectionEvent::Begin {
                    message_id: "m1".into(),
                    groups: vec![group("g1", true, &["m1", "a1"]), group("g2", false, &[])],
                },
                r#"{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true,"messageIds":["m1","a1"]},{"id":"g2","available":false,"messageIds":[]}]}"#,
            ),
            (
                ShareSelectionEvent::Toggle {
                    group_id: "g1".into(),
                    available: true,
                },
                r#"{"type":"toggle","groupId":"g1","available":true}"#,
            ),
            (
                ShareSelectionEvent::ToggleAll {
                    available_ids: vec!["g1".into(), "g2".into()],
                },
                r#"{"type":"toggleAll","availableIds":["g1","g2"]}"#,
            ),
            (
                ShareSelectionEvent::Reconcile {
                    available_ids: vec!["g2".into()],
                },
                r#"{"type":"reconcile","availableIds":["g2"]}"#,
            ),
            (ShareSelectionEvent::Close, r#"{"type":"close"}"#),
            (
                ShareSelectionEvent::SetSelected {
                    ids: vec!["g1".into(), "g2".into()],
                },
                r#"{"type":"setSelected","ids":["g1","g2"]}"#,
            ),
        ];
        for (value, json) in &cases {
            assert_eq!(&serde_json::to_string(value).unwrap(), json);
            assert_eq!(&event(json), value);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_changing_the_state() {
        let active = with_selected(&["g1", "g2"]);
        for bad in [
            "",
            "not json",
            "[]",
            "null",
            r#""close""#,
            r#"{"type":"explode"}"#,
            r#"{"type":"begin"}"#,
            r#"{"type":"begin","messageId":"m1"}"#,
            r#"{"type":"begin","messageId":1,"groups":[]}"#,
            r#"{"type":"begin","messageId":"m1","groups":"g"}"#,
            r#"{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true}]}"#,
            r#"{"type":"begin","messageId":"m1","groups":[{"id":"g1","messageIds":["m1"]}]}"#,
            r#"{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true,"messageIds":"m1"}]}"#,
            r#"{"type":"begin","messageId":"m1","groups":[{"id":1,"available":true,"messageIds":[]}]}"#,
            r#"{"type":"begin","message_id":"m1","groups":[]}"#,
            r#"{"type":"toggle"}"#,
            r#"{"type":"toggle","groupId":"g1"}"#,
            r#"{"type":"toggle","available":true}"#,
            r#"{"type":"toggle","groupId":"g1","available":"yes"}"#,
            r#"{"type":"toggle","id":"g1","available":true}"#,
            r#"{"type":"toggle","group_id":"g1","available":true}"#,
            r#"{"type":"toggleAll"}"#,
            r#"{"type":"toggleAll","availableIds":"g1"}"#,
            r#"{"type":"toggleAll","available_ids":["g1"]}"#,
            r#"{"type":"reconcile"}"#,
            r#"{"type":"reconcile","validIds":["g1"]}"#,
            r#"{"type":"reconcile","available_ids":["g1"]}"#,
            r#"{"type":"setSelected"}"#,
            r#"{"type":"setSelected","ids":"g1"}"#,
            r#"{"type":"set_selected","ids":["g1"]}"#,
        ] {
            assert!(active.apply_json(bad).is_err(), "bad event accepted: {bad}");
        }
        // Rejected events never mutate the caller's snapshot.
        assert_eq!(active, with_selected(&["g1", "g2"]));
        assert!(active
            .apply_json(r#"{"type":"close"}"#)
            .unwrap()
            .invariants_hold());
    }

    // ── Begin ────────────────────────────────────────────────────────────────

    #[test]
    fn begin_selects_the_group_containing_the_pressed_message() {
        let opened = apply(&ShareSelectionState::default(), &begin("m1"));
        assert!(opened.active);
        assert_eq!(opened.selected_ids, vec!["g1"]);
        assert_eq!(
            opened.to_json().unwrap(),
            r#"{"active":true,"selectedIds":["g1"]}"#
        );

        // A reply in another group selects that group instead.
        let other = apply(&ShareSelectionState::default(), &begin("a2"));
        assert!(other.active);
        assert_eq!(other.selected_ids, vec!["g2"]);
    }

    #[test]
    fn begin_replaces_any_previous_selection() {
        let previous = with_selected(&["g1", "g2"]);
        let next = apply(&previous, &begin("a2"));
        assert!(next.active);
        assert_eq!(next.selected_ids, vec!["g2"]);
        // Re-entering on the same group resets to that single id as well.
        let again = apply(&next, &begin("m1"));
        assert_eq!(again.selected_ids, vec!["g1"]);
    }

    #[test]
    fn begin_skips_unavailable_groups_and_uses_the_first_available_match() {
        let groups = vec![
            group("stale", false, &["m"]),
            group("other", true, &["x"]),
            group("first", true, &["m", "a"]),
            group("second", true, &["m"]),
        ];
        let next = apply(
            &ShareSelectionState::default(),
            &begin_in("m", groups.clone()),
        );
        assert!(next.active);
        assert_eq!(next.selected_ids, vec!["first"]);

        // A message that only appears in unavailable groups never activates;
        // the previous selection survives.
        let previous = with_selected(&["g1", "g2"]);
        let only_unavailable = vec![
            group("stale", false, &["only"]),
            group("other", true, &["x"]),
        ];
        let next = apply(&previous, &begin_in("only", only_unavailable));
        assert_eq!(next, previous);
    }

    #[test]
    fn begin_without_an_available_match_leaves_the_state_unchanged() {
        // Inactive default: a streaming group's message cannot open the mode.
        let untouched = apply(&ShareSelectionState::default(), &begin("m3"));
        assert_eq!(untouched, ShareSelectionState::default());
        assert!(!untouched.active);

        // Active with several ids: a missing message is the old `?: return`.
        let previous = with_selected(&["g1", "g2"]);
        for missing in ["missing", "m3", ""] {
            let next = apply(&previous, &begin(missing));
            assert_eq!(next, previous, "begin on {missing:?} must be a no-op");
        }
        // No groups at all is also a no-op.
        let none = apply(&previous, &begin_in("m1", Vec::new()));
        assert_eq!(none, previous);
        let none_from_default = apply(&ShareSelectionState::default(), &begin_in("m1", Vec::new()));
        assert_eq!(none_from_default, ShareSelectionState::default());
    }

    // ── Toggle ───────────────────────────────────────────────────────────────

    #[test]
    fn toggle_adds_and_removes_while_preserving_insertion_order() {
        let state = apply(&ShareSelectionState::default(), &begin("m1"));
        let state = apply(&state, &toggle("g2", true));
        let state = apply(&state, &toggle("g3", true));
        assert_eq!(state.selected_ids, vec!["g1", "g2", "g3"]);

        // Removing the middle id keeps the order of the rest.
        let state = apply(&state, &toggle("g2", true));
        assert_eq!(state.selected_ids, vec!["g1", "g3"]);
        // Toggling it on again appends it at the end.
        let state = apply(&state, &toggle("g2", true));
        assert_eq!(state.selected_ids, vec!["g1", "g3", "g2"]);

        // Toggling off then on moves an id to the end.
        let state = apply(&state, &toggle("g1", true));
        assert_eq!(state.selected_ids, vec!["g3", "g2"]);
        let state = apply(&state, &toggle("g1", true));
        assert_eq!(state.selected_ids, vec!["g3", "g2", "g1"]);
        assert!(state.active);
    }

    #[test]
    fn toggle_can_empty_an_active_session_without_closing_it() {
        let state = apply(&with_selected(&["g1"]), &toggle("g1", true));
        assert!(
            state.active,
            "deselecting the last group keeps the mode open"
        );
        assert!(state.selected_ids.is_empty());
    }

    #[test]
    fn toggle_ignores_unavailable_groups() {
        let active = with_selected(&["g1"]);
        // Toggling an unavailable group on is ignored.
        let next = apply(&active, &toggle("g3", false));
        assert_eq!(next, active);
        // Toggling an unavailable group that is already selected does not remove it.
        let next = apply(&active, &toggle("g1", false));
        assert_eq!(next, active);
        assert_eq!(next.selected_ids, vec!["g1"]);
    }

    #[test]
    fn toggle_is_ignored_while_inactive() {
        let state = apply(&ShareSelectionState::default(), &toggle("g1", true));
        assert_eq!(state, ShareSelectionState::default());
        // After the close event the old ids cannot be toggled back into existence.
        let exited = apply(&with_selected(&["g1", "g2"]), &ShareSelectionEvent::Close);
        let toggled = apply(&exited, &toggle("g1", true));
        assert_eq!(toggled, ShareSelectionState::default());
    }

    // ── ToggleAll ────────────────────────────────────────────────────────────

    #[test]
    fn toggle_all_selects_every_available_id_or_clears_when_all_are_selected() {
        let state = apply(&ShareSelectionState::default(), &begin("m1"));
        // Partial selection: "select all" fills in the rest.
        let state = apply(&state, &toggle_all(&["g1", "g2"]));
        assert_eq!(state.selected_ids, vec!["g1", "g2"]);
        assert!(state.active);
        // Everything available is already selected: clear, but stay active.
        let state = apply(&state, &toggle_all(&["g1", "g2"]));
        assert!(state.active);
        assert!(state.selected_ids.is_empty());
        // Empty selection is not "all selected": fill again.
        let state = apply(&state, &toggle_all(&["g2", "g1"]));
        assert_eq!(state.selected_ids, vec!["g2", "g1"]);
        assert_eq!(state.selected_ids.len(), 2);
    }

    #[test]
    fn toggle_all_replaces_stale_selection_and_dedupes_available_ids() {
        // `g1` is stale (no longer available): not all available ids are
        // selected, so the result becomes exactly `availableIds`.
        let state = apply(&with_selected(&["g1"]), &toggle_all(&["g2"]));
        assert_eq!(state.selected_ids, vec!["g2"]);
        // Duplicates in the event do not leak into the snapshot.
        let state = apply(&state, &toggle_all(&["g1", "g1", "g2", "g2"]));
        assert_eq!(state.selected_ids, vec!["g1", "g2"]);
        // The selection now contains every available id, so the next toggleAll
        // clears it even if the available list repeats ids.
        let state = apply(&state, &toggle_all(&["g2", "g1", "g2"]));
        assert!(state.active);
        assert!(state.selected_ids.is_empty());
        // A selection that misses an available id is replaced, not merged:
        // stale `g1` is dropped, `g2` stays and newly available `g3` is added.
        let state = apply(&with_selected(&["g1", "g2"]), &toggle_all(&["g2", "g3"]));
        assert_eq!(state.selected_ids, vec!["g2", "g3"]);
    }

    #[test]
    fn toggle_all_with_empty_available_ids_clears_selection_but_keeps_mode_active() {
        // Old code: selectedIds.containsAll(emptySet()) == true -> emptySet().
        let state = apply(&with_selected(&["g1", "g2"]), &toggle_all(&[]));
        assert!(state.active);
        assert!(state.selected_ids.is_empty());
        // Already empty and active: stays active and empty.
        let state = apply(&state, &toggle_all(&[]));
        assert!(state.active);
        assert!(state.selected_ids.is_empty());
    }

    #[test]
    fn toggle_all_is_ignored_while_inactive() {
        let state = apply(&ShareSelectionState::default(), &toggle_all(&["g1"]));
        assert_eq!(state, ShareSelectionState::default());
        let exited = apply(&with_selected(&["g1"]), &ShareSelectionEvent::Close);
        assert_eq!(
            apply(&exited, &toggle_all(&["g1"])),
            ShareSelectionState::default()
        );
    }

    // ── Reconcile ────────────────────────────────────────────────────────────

    #[test]
    fn reconcile_keeps_only_available_ids_in_their_existing_order() {
        // Selected in order g2, g1, g3.
        let state = apply(&ShareSelectionState::default(), &begin("m2"));
        let state = apply(&state, &toggle("g1", true));
        let state = apply(&state, &toggle("g3", true));
        assert_eq!(state.selected_ids, vec!["g2", "g1", "g3"]);

        // The valid list's order is irrelevant; the existing selection order wins.
        let next = apply(&state, &reconcile(&["g3", "g1", "g1"]));
        assert_eq!(next.selected_ids, vec!["g1", "g3"]);
        assert!(next.active);
        // A valid set disjoint from the selection clears ids but keeps the mode.
        let none = apply(&next, &reconcile(&["g2"]));
        assert!(none.active);
        assert!(none.selected_ids.is_empty());
        // Pruning to an empty valid set behaves the same way.
        let empty = apply(&with_selected(&["g1"]), &reconcile(&[]));
        assert!(empty.active);
        assert!(empty.selected_ids.is_empty());
    }

    #[test]
    fn reconcile_never_activates_or_exits() {
        let state = apply(&ShareSelectionState::default(), &reconcile(&["g1"]));
        assert_eq!(state, ShareSelectionState::default());
        let exited = apply(&with_selected(&["g1"]), &ShareSelectionEvent::Close);
        assert_eq!(
            apply(&exited, &reconcile(&["g1"])),
            ShareSelectionState::default()
        );
        // Pruning every id does not exit; the UI sends Close explicitly.
        let state = apply(&with_selected(&["g1"]), &reconcile(&[]));
        assert!(state.active);
    }

    // ── Close ────────────────────────────────────────────────────────────────

    #[test]
    fn close_clears_the_session_and_is_idempotent() {
        let state = apply(&with_selected(&["g1", "g2"]), &ShareSelectionEvent::Close);
        assert_eq!(state, ShareSelectionState::default());
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        // Close is idempotent.
        assert_eq!(
            apply(&state, &ShareSelectionEvent::Close),
            ShareSelectionState::default()
        );
        // Closing an active-but-empty session is the same default state.
        let empty = apply(&with_selected(&["g1"]), &toggle("g1", true));
        assert!(empty.active);
        assert_eq!(
            apply(&empty, &ShareSelectionEvent::Close),
            ShareSelectionState::default()
        );
        // Close then Begin starts clean, regardless of the previous ids.
        let reopened = apply(&state, &begin("a2"));
        assert_eq!(reopened.selected_ids, vec!["g2"]);
        assert!(reopened.active);
    }

    // ── SetSelected ──────────────────────────────────────────────────────────

    #[test]
    fn set_selected_dedupes_and_preserves_first_seen_order() {
        let state = apply(
            &with_selected(&["g1"]),
            &selected(&["g2", "g1", "g3", "g2", "g1"]),
        );
        assert_eq!(state.selected_ids, vec!["g2", "g1", "g3"]);
        assert!(state.active);
        // Replacing with an empty list keeps the session (mode) active.
        let cleared = apply(&state, &selected(&[]));
        assert!(cleared.active);
        assert!(cleared.selected_ids.is_empty());
    }

    #[test]
    fn set_selected_is_ignored_while_inactive() {
        // It carries no intent to open a session.
        let state = apply(&ShareSelectionState::default(), &selected(&["g1", "g2"]));
        assert_eq!(state, ShareSelectionState::default());
        let exited = apply(&with_selected(&["g1"]), &ShareSelectionEvent::Close);
        assert_eq!(
            apply(&exited, &selected(&["g1", "g2"])),
            ShareSelectionState::default()
        );
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    #[test]
    fn restore_round_trips_valid_snapshots() {
        let saved = r#"{"active":true,"selectedIds":["g2","g1"]}"#;
        let restored = state(saved);
        assert!(restored.active);
        assert_eq!(restored.selected_ids, vec!["g2", "g1"]);
        assert_eq!(restored.to_json().unwrap(), saved);

        // An active empty snapshot is valid and survives a round trip.
        let empty = state(r#"{"active":true,"selectedIds":[]}"#);
        assert!(empty.active);
        assert_eq!(
            empty.to_json().unwrap(),
            r#"{"active":true,"selectedIds":[]}"#
        );
    }

    #[test]
    fn restore_repairs_inconsistent_but_well_typed_snapshots() {
        // Inactive with leftovers: the ids are dropped.
        let dangling = state(r#"{"active":false,"selectedIds":["g1"]}"#);
        assert_eq!(dangling, ShareSelectionState::default());
        assert_eq!(dangling.to_json().unwrap(), DEFAULT_JSON);
        // Duplicates are removed while keeping first-seen order.
        let deduped = state(r#"{"active":true,"selectedIds":["g2","g1","g2","g3","g1"]}"#);
        assert!(deduped.active);
        assert_eq!(deduped.selected_ids, vec!["g2", "g1", "g3"]);
        assert!(deduped.invariants_hold());
    }

    #[test]
    fn restore_tolerates_missing_and_unknown_fields_but_rejects_wrong_shapes() {
        // Missing fields take their defaults; unknown fields are ignored.
        assert_eq!(state("{}"), ShareSelectionState::default());
        assert_eq!(
            state(r#"{"active":true}"#),
            ShareSelectionState {
                active: true,
                selected_ids: Vec::new(),
            }
        );
        assert_eq!(
            state(
                r#"{"futureField":{"nested":true},"active":true,"selectedIds":["g1"],"later":1}"#
            ),
            ShareSelectionState {
                active: true,
                selected_ids: vec!["g1".into()],
            }
        );
        // Blank input restores the default.
        assert_eq!(state(""), ShareSelectionState::default());
        assert_eq!(state("   \n"), ShareSelectionState::default());
        // Malformed JSON, non-object shapes and wrong field types are errors.
        for bad in [
            "not json",
            "{",
            "[]",
            "[true]",
            r#"{"selectedIds":"g1"}"#,
            r#"{"selectedIds":[1]}"#,
            r#"{"active":"yes"}"#,
            r#"{"active":true,"selectedIds":["g1",2]}"#,
            "null",
        ] {
            assert!(
                ShareSelectionState::restore(bad).is_err(),
                "bad snapshot accepted: {bad}"
            );
        }
    }

    // ── Invariants across the event space ────────────────────────────────────

    #[test]
    fn every_event_from_every_reachable_state_preserves_the_invariants() {
        let states = [
            ShareSelectionState::default(),
            apply(&ShareSelectionState::default(), &begin("m1")),
            with_selected(&["g1", "g2"]),
            apply(
                &with_selected(&["g1", "g2", "g3"]),
                &toggle_all(&["g1", "g2", "g3", "g1"]),
            ),
            apply(&with_selected(&["g1"]), &ShareSelectionEvent::Close),
        ];
        let events = [
            begin("m1"),
            begin("a2"),
            begin("m3"),
            begin("missing"),
            begin_in("m1", Vec::new()),
            toggle("g1", true),
            toggle("g2", true),
            toggle("g3", true),
            toggle("g3", false),
            toggle("", true),
            toggle_all(&[]),
            toggle_all(&["g1"]),
            toggle_all(&["g1", "g2"]),
            toggle_all(&["g2", "g2", "g1"]),
            reconcile(&[]),
            reconcile(&["g1"]),
            reconcile(&["g2", "g3", "g1"]),
            selected(&[]),
            selected(&["g1"]),
            selected(&["g1", "g2", "g1"]),
            ShareSelectionEvent::Close,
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
                let round_trip = ShareSelectionState::restore(&next.to_json().unwrap()).unwrap();
                assert_eq!(round_trip, next, "not canonical after {action:?}");
            }
        }
    }

    #[test]
    fn json_round_trip_never_breaks_invariants_for_inconsistent_inputs() {
        for raw in [
            DEFAULT_JSON,
            r#"{"active":false,"selectedIds":["g1","g1"]}"#,
            r#"{"active":true,"selectedIds":["g1","g1","g2"]}"#,
            r#"{"active":true,"selectedIds":[]}"#,
            r#"{"active":true}"#,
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
