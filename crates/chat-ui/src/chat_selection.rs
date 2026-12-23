//! Chat-page selection / draft-ownership state shared by `ChatScreen` and
//! `MessageTextSelection`: which conversation owns the composer draft, whether
//! the chat is in per-message delete multi-select mode, and which message
//! currently owns the text selection.
//!
//! Three pieces that used to live in Compose `mutableStateOf` inside
//! `ChatScreen` / `MessageTextSelection` are now one [`ChatSelectionState`]
//! snapshot owned by Rust:
//! - `composer_owner` ↔ the old `var composerOwner by remember {
//!   mutableStateOf<String?>(null) }`: the conversation that currently owns
//!   the composer text and the image prompt. It is assigned only at the end of
//!   the conversation-switch effect (`composerOwner = composerKey`), and read
//!   by the draft `snapshotFlow`, the debounced/lifecycle saves, `addPending`,
//!   `importBatch`, submit/cancel-edit guards, image generation and voice.
//!   `null` means "no conversation owns the composer yet" (initial state, and
//!   after an explicit clear).
//! - `delete_selection_mode` ↔ the old `var deleteSelectionMode by
//!   remember(vm) { mutableStateOf(false) }`: `true` while the active
//!   share/delete multi-select session is in "delete messages" mode (the group
//!   selection itself lives in [`crate::share_selection`]).
//! - `text_selection_message_id` ↔ the old `MessageTextSelection.messageId`:
//!   the id of the message whose text selection is active, or `null` when no
//!   text selection is active.
//!
//! What deliberately stays in Kotlin (side effects and data, not UI state):
//! - Compose's `SelectionState` (`MessageTextSelection.nativeState`), the
//!   native selection geometry, anchors and handles. Rust only knows which
//!   message id owns the selection; the Compose `SelectionState` object is
//!   never sent across the bridge and is still cleared synchronously by the
//!   `MessageTextSelection` facade.
//! - the active share/delete group selection (`ShareSelectionState`), the
//!   share groups, messages, drafts, attachments, the composer edit session
//!   (`composer_edit`), `imageMode` / `panel` (`ComposerUiState`) and every
//!   `viewModel` side effect (`saveDraft`, `loadDraft`, `generateImage`, ...).
//!
//! Wire format is fixed and covered by tests:
//! - states use camelCase fields: `composerOwner`, `deleteSelectionMode`,
//!   `textSelectionMessageId`. Absent ids are written explicitly as `null`;
//!   every field is always present in a Rust-produced snapshot.
//! - events are internally tagged with `type` and camelCase variant/field
//!   names, for example
//!   `{"type":"setComposerOwner","id":"conv-1"}`,
//!   `{"type":"setComposerOwner","id":null}` / `{"type":"setComposerOwner"}`,
//!   `{"type":"clearComposerOwner"}`,
//!   `{"type":"setDeleteSelectionMode","value":true}`,
//!   `{"type":"beginTextSelection","messageId":"m1"}`,
//!   `{"type":"dismissTextSelection","messageId":"m1"}`,
//!   `{"type":"dismissTextSelection"}` / `{"type":"dismissTextSelection","messageId":null}`
//!   or `{"type":"close"}`.
//!
//! Business rules (the old ChatScreen / MessageTextSelection semantics):
//! - `setComposerOwner` stores a non-blank id verbatim (never trimmed); `null`,
//!   a missing `id` and a blank/whitespace-only id all clear the owner to
//!   `None`. `clearComposerOwner` always clears it and is idempotent. Both
//!   leave the other two fields untouched. Old code could hold the owner of
//!   the *previous* conversation for the duration of a switch, so an empty /
//!   non-matching owner is a valid state and is never derived from anything
//!   else.
//! - `setDeleteSelectionMode` stores the boolean verbatim. Rust does not infer
//!   it from `composerOwner` or from the text selection: the old ChatScreen
//!   reset it in each of its own places (conversation change, `canDeleteMessages`
//!   becoming false, Back, top-bar close, delete cancel, delete confirm) and
//!   those call sites still decide *when* to send the event.
//! - `beginTextSelection` stores a non-blank message id verbatim. A blank id
//!   is not a selectable message and normalizes to `None` (the selection is
//!   cleared), matching how blank ids are repaired on restore.
//! - `dismissTextSelection` with `messageId: null` (or omitted) clears the
//!   text selection unconditionally. With `messageId: "x"` it clears only when
//!   the current `text_selection_message_id` is exactly `"x"` — the old
//!   `if (this.messageId == messageId) dismiss()`. The comparison is exact
//!   (no trimming) and a blank `Some("")` / `Some("   ")` matches nothing,
//!   because stored ids are never blank.
//! - `close` resets all three fields to the default snapshot and is
//!   idempotent. It is an event only: the native handle stays alive for later
//!   events, while the Kotlin controller's `close()` lifecycle method releases
//!   the handle.
//!
//! Invariants (enforced by [`ChatSelectionState::normalized`], checked after
//! every event and after restoring a snapshot):
//! 1. `composerOwner`, when present, is non-blank.
//! 2. `textSelectionMessageId`, when present, is non-blank.
//!
//! There are deliberately **no cross-field invariants**: the old code allowed
//! any combination (a text selection while entering share/delete selection, a
//! composer owner during a conversation switch, per-message delete mode with
//! no composer owner, ...), and each event changes only its own field.

use serde::{Deserialize, Serialize};

/// Everything `ChatScreen` and `MessageTextSelection` used to keep in local
/// Compose state for chat draft ownership / selection.
///
/// Missing JSON fields fall back to [`Default`], so older snapshots keep
/// restoring after new fields are added.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatSelectionState {
    /// Conversation that currently owns the composer text / image prompt, or
    /// `None` before the first conversation-switch effect finishes / after a
    /// clear. Never blank.
    pub composer_owner: Option<String>,
    /// `true` while the chat is in per-message delete multi-select mode.
    pub delete_selection_mode: bool,
    /// Message whose text selection is active, or `None` when there is none.
    /// Never blank.
    pub text_selection_message_id: Option<String>,
}

/// One chat-selection intent. JSON: `{"type":"<camelCase variant>", ...fields}`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatSelectionEvent {
    /// Set the conversation that owns the composer (old `composerOwner = id`).
    /// A non-blank `id` is stored verbatim; `null`, a missing `id` or a blank
    /// id clear the owner to `None` (old `composerOwner = null`).
    SetComposerOwner {
        #[serde(default)]
        id: Option<String>,
    },
    /// Clear the composer owner (old `composerOwner = null`). Idempotent.
    ClearComposerOwner,
    /// Enter/leave per-message delete multi-select mode (old
    /// `deleteSelectionMode = value`).
    SetDeleteSelectionMode { value: bool },
    /// Mark `messageId` as the message owning the active text selection (old
    /// `MessageTextSelection.begin`). A non-blank id is stored verbatim; a
    /// blank id clears the selection instead.
    BeginTextSelection {
        #[serde(rename = "messageId")]
        message_id: String,
    },
    /// Clear the text selection. `messageId: None` (also when the field is
    /// missing or `null`) clears unconditionally (old `dismiss()`); `Some(id)`
    /// clears only when the current id equals `id` (old `dismiss(messageId)`).
    DismissTextSelection {
        #[serde(default, rename = "messageId")]
        message_id: Option<String>,
    },
    /// Reset all three fields to the default snapshot. Idempotent; does not
    /// release the native handle.
    Close,
}

impl ChatSelectionState {
    /// Parses a saved snapshot and repairs it to satisfy the invariants.
    ///
    /// A blank string restores [`Default`]; malformed JSON, a non-object shape
    /// or a wrong field type is an `Err` so callers can decide how to recover
    /// (the JNI entry point starts from defaults). Unknown fields are ignored,
    /// missing fields take their default, and blank ids are normalized to
    /// `None` (non-blank ids are kept verbatim, never trimmed).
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
    /// Each event changes only its own field; the other two are preserved.
    pub fn apply(&self, event: &ChatSelectionEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ChatSelectionEvent::SetComposerOwner { id } => {
                next.composer_owner = id.clone();
            }
            ChatSelectionEvent::ClearComposerOwner => {
                next.composer_owner = None;
            }
            ChatSelectionEvent::SetDeleteSelectionMode { value } => {
                next.delete_selection_mode = *value;
            }
            ChatSelectionEvent::BeginTextSelection { message_id } => {
                next.text_selection_message_id = Some(message_id.clone());
            }
            ChatSelectionEvent::DismissTextSelection { message_id } => {
                match message_id {
                    // Old `dismiss()`: clear the active selection (if any).
                    None => next.text_selection_message_id = None,
                    // Old `if (this.messageId == messageId) dismiss()`: only
                    // the exact same message id clears the selection.
                    Some(id) => {
                        if next.text_selection_message_id.as_deref() == Some(id.as_str()) {
                            next.text_selection_message_id = None;
                        }
                    }
                }
            }
            ChatSelectionEvent::Close => {
                return Self::default();
            }
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it. Malformed events return `Err` and
    /// leave the caller's state untouched (this method does not mutate).
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatSelectionEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    /// Checks every invariant documented at module level. There are no
    /// cross-field invariants; only present ids must be non-blank.
    pub fn invariants_hold(&self) -> bool {
        let composer_owner_shape = self
            .composer_owner
            .as_deref()
            .map_or(true, |id| !id.trim().is_empty());
        let text_selection_shape = self
            .text_selection_message_id
            .as_deref()
            .map_or(true, |id| !id.trim().is_empty());
        composer_owner_shape && text_selection_shape
    }

    /// Repairs every invariant deterministically: a blank owner or blank text
    /// selection id becomes `None`. Non-blank ids are kept verbatim (never
    /// trimmed), and the boolean is kept as-is.
    fn normalized(mut self) -> Self {
        if self
            .composer_owner
            .as_deref()
            .map_or(false, |id| id.trim().is_empty())
        {
            self.composer_owner = None;
        }
        if self
            .text_selection_message_id
            .as_deref()
            .map_or(false, |id| id.trim().is_empty())
        {
            self.text_selection_message_id = None;
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT_JSON: &str = concat!(
        r#"{"composerOwner":null,"deleteSelectionMode":false,"#,
        r#""textSelectionMessageId":null}"#,
    );
    const FULL_JSON: &str = concat!(
        r#"{"composerOwner":"conv-1","deleteSelectionMode":true,"#,
        r#""textSelectionMessageId":"m1"}"#,
    );

    fn state(json: &str) -> ChatSelectionState {
        ChatSelectionState::restore(json).expect("valid state json")
    }

    fn event(json: &str) -> ChatSelectionEvent {
        serde_json::from_str(json).expect("valid event json")
    }

    fn apply(state: &ChatSelectionState, event: &ChatSelectionEvent) -> ChatSelectionState {
        let next = state.apply(event);
        assert!(
            next.invariants_hold(),
            "invariant broken by {event:?}: {next:?}"
        );
        next
    }

    fn set_owner(id: Option<&str>) -> ChatSelectionEvent {
        ChatSelectionEvent::SetComposerOwner {
            id: id.map(str::to_owned),
        }
    }

    fn begin(message_id: &str) -> ChatSelectionEvent {
        ChatSelectionEvent::BeginTextSelection {
            message_id: message_id.into(),
        }
    }

    fn dismiss(message_id: Option<&str>) -> ChatSelectionEvent {
        ChatSelectionEvent::DismissTextSelection {
            message_id: message_id.map(str::to_owned),
        }
    }

    fn set_delete(value: bool) -> ChatSelectionEvent {
        ChatSelectionEvent::SetDeleteSelectionMode { value }
    }

    fn full_state() -> ChatSelectionState {
        let mut next = apply(&ChatSelectionState::default(), &set_owner(Some("conv-1")));
        next = apply(&next, &set_delete(true));
        apply(&next, &begin("m1"))
    }

    // ── Wire shape ───────────────────────────────────────────────────────────

    #[test]
    fn default_state_json_is_locked() {
        let default = ChatSelectionState::default();
        assert_eq!(default, state(DEFAULT_JSON));
        assert_eq!(default.to_json().unwrap(), DEFAULT_JSON);
        assert!(default.invariants_hold());
        assert_eq!(default.composer_owner, None);
        assert!(!default.delete_selection_mode);
        assert_eq!(default.text_selection_message_id, None);
    }

    #[test]
    fn populated_state_json_is_locked_and_camel_case() {
        let next = full_state();
        assert_eq!(next.to_json().unwrap(), FULL_JSON);
        // The serialized snapshot restores to the exact same value.
        assert_eq!(state(&next.to_json().unwrap()), next);
        assert!(next.invariants_hold());
    }

    #[test]
    fn event_json_shapes_are_locked() {
        let cases = [
            (
                ChatSelectionEvent::SetComposerOwner {
                    id: Some("conv-1".into()),
                },
                r#"{"type":"setComposerOwner","id":"conv-1"}"#,
            ),
            (
                ChatSelectionEvent::SetComposerOwner { id: None },
                r#"{"type":"setComposerOwner","id":null}"#,
            ),
            (
                ChatSelectionEvent::ClearComposerOwner,
                r#"{"type":"clearComposerOwner"}"#,
            ),
            (
                ChatSelectionEvent::SetDeleteSelectionMode { value: true },
                r#"{"type":"setDeleteSelectionMode","value":true}"#,
            ),
            (
                ChatSelectionEvent::SetDeleteSelectionMode { value: false },
                r#"{"type":"setDeleteSelectionMode","value":false}"#,
            ),
            (
                ChatSelectionEvent::BeginTextSelection {
                    message_id: "m1".into(),
                },
                r#"{"type":"beginTextSelection","messageId":"m1"}"#,
            ),
            (
                ChatSelectionEvent::DismissTextSelection {
                    message_id: Some("m1".into()),
                },
                r#"{"type":"dismissTextSelection","messageId":"m1"}"#,
            ),
            (
                ChatSelectionEvent::DismissTextSelection { message_id: None },
                r#"{"type":"dismissTextSelection","messageId":null}"#,
            ),
            (ChatSelectionEvent::Close, r#"{"type":"close"}"#),
        ];
        for (value, json) in &cases {
            assert_eq!(&serde_json::to_string(value).unwrap(), json);
            assert_eq!(&event(json), value);
        }
    }

    #[test]
    fn optional_fields_default_to_clear_and_snake_case_is_not_accepted() {
        // `id` may be omitted (clears the owner) and `messageId` may be
        // omitted on dismiss (clears the selection).
        assert_eq!(
            event(r#"{"type":"setComposerOwner"}"#),
            ChatSelectionEvent::SetComposerOwner { id: None }
        );
        assert_eq!(
            event(r#"{"type":"setComposerOwner","id":null}"#),
            ChatSelectionEvent::SetComposerOwner { id: None }
        );
        assert_eq!(
            event(r#"{"type":"dismissTextSelection"}"#),
            ChatSelectionEvent::DismissTextSelection { message_id: None }
        );
        assert_eq!(
            event(r#"{"type":"dismissTextSelection","messageId":null}"#),
            ChatSelectionEvent::DismissTextSelection { message_id: None }
        );
        // Wire names are camelCase only.
        for bad in [
            r#"{"type":"set_composer_owner","id":"c"}"#,
            r#"{"type":"clear_composer_owner"}"#,
            r#"{"type":"set_delete_selection_mode","value":true}"#,
            r#"{"type":"begin_text_selection","messageId":"m"}"#,
            r#"{"type":"dismiss_text_selection"}"#,
            r#"{"type":"beginTextSelection","message_id":"m"}"#,
            r#"{"type":"setDeleteSelectionMode","enabled":true}"#,
        ] {
            assert!(
                serde_json::from_str::<ChatSelectionEvent>(bad).is_err(),
                "bad event accepted: {bad}"
            );
        }
        // NOTE: `id` (on setComposerOwner) and `messageId` (on
        // dismissTextSelection) are optional, so a misspelled / snake_case key
        // is an unknown field and the event means "clear", never a silent
        // no-op. Rust-produced events always use the camelCase names locked by
        // `event_json_shapes_are_locked`.
        assert_eq!(
            event(r#"{"type":"dismissTextSelection","message_id":"m1"}"#),
            ChatSelectionEvent::DismissTextSelection { message_id: None }
        );
        // Unknown extra fields on a known event are ignored, so future
        // producers can add fields without breaking an older bridge.
        assert_eq!(
            event(r#"{"type":"setComposerOwner","id":"c","future":1}"#),
            ChatSelectionEvent::SetComposerOwner {
                id: Some("c".into())
            }
        );
        assert_eq!(
            event(r#"{"type":"beginTextSelection","messageId":"m","future":true}"#),
            ChatSelectionEvent::BeginTextSelection {
                message_id: "m".into()
            }
        );
    }

    #[test]
    fn malformed_events_are_rejected_without_changing_the_state() {
        let full = full_state();
        for bad in [
            "",
            "not json",
            "[]",
            "null",
            r#""close""#,
            "42",
            "true",
            r#"{"type":"explode"}"#,
            r#"{"type":"setComposerOwner","id":1}"#,
            r#"{"type":"setComposerOwner","id":[]}"#,
            r#"{"type":"setComposerOwner","id":{}}"#,
            r#"{"type":"setComposerOwner","id":true}"#,
            r#"{"type":"setDeleteSelectionMode"}"#,
            r#"{"type":"setDeleteSelectionMode","value":"yes"}"#,
            r#"{"type":"setDeleteSelectionMode","value":1}"#,
            r#"{"type":"setDeleteSelectionMode","value":null}"#,
            r#"{"type":"beginTextSelection"}"#,
            r#"{"type":"beginTextSelection","messageId":1}"#,
            r#"{"type":"beginTextSelection","messageId":null}"#,
            r#"{"type":"beginTextSelection","messageId":["m"]}"#,
            r#"{"type":"dismissTextSelection","messageId":5}"#,
            r#"{"type":"dismissTextSelection","messageId":true}"#,
        ] {
            assert!(full.apply_json(bad).is_err(), "bad event accepted: {bad}");
        }
        // Rejected events never mutate the caller's snapshot.
        assert_eq!(full, full_state());
        assert!(full
            .apply_json(r#"{"type":"close"}"#)
            .unwrap()
            .invariants_hold());
    }

    // ── composerOwner ────────────────────────────────────────────────────────

    #[test]
    fn composer_owner_is_stored_verbatim_and_replaced_or_cleared() {
        let owned = apply(&ChatSelectionState::default(), &set_owner(Some("conv-1")));
        assert_eq!(owned.composer_owner.as_deref(), Some("conv-1"));
        assert_eq!(
            owned.to_json().unwrap(),
            r#"{"composerOwner":"conv-1","deleteSelectionMode":false,"textSelectionMessageId":null}"#
        );

        // Replacing is a plain assignment: the previous owner is dropped.
        let replaced = apply(&owned, &set_owner(Some("conv-2")));
        assert_eq!(replaced.composer_owner.as_deref(), Some("conv-2"));

        // Non-blank ids are kept verbatim; surrounding spaces are NOT trimmed
        // (old `composerOwner = composerKey` assigned whatever key it got).
        let spaced = apply(&replaced, &set_owner(Some("  conv-3  ")));
        assert_eq!(spaced.composer_owner.as_deref(), Some("  conv-3  "));
        assert_eq!(
            spaced.to_json().unwrap(),
            r#"{"composerOwner":"  conv-3  ","deleteSelectionMode":false,"textSelectionMessageId":null}"#
        );
        assert!(spaced.invariants_hold());
        assert_eq!(state(&spaced.to_json().unwrap()), spaced);
    }

    #[test]
    fn null_missing_and_blank_composer_owner_clear_to_none() {
        // `None` (explicit null or a missing field) clears.
        let owner_only = apply(&ChatSelectionState::default(), &set_owner(Some("conv-1")));
        assert_eq!(apply(&owner_only, &set_owner(None)).composer_owner, None);
        assert_eq!(
            apply(&owner_only, &event(r#"{"type":"setComposerOwner"}"#)).composer_owner,
            None
        );
        assert_eq!(
            apply(
                &owner_only,
                &event(r#"{"type":"setComposerOwner","id":null}"#)
            )
            .composer_owner,
            None
        );
        // Blank and whitespace-only ids normalize to `None`, never to a
        // blank Some("").
        for blank in ["", " ", "   ", "\t", "\n", " \t\n "] {
            let clearing = apply(&owner_only, &set_owner(Some(blank)));
            assert_eq!(clearing.composer_owner, None, "owner {blank:?}");
            assert_eq!(clearing, ChatSelectionState::default(), "owner {blank:?}");
            assert!(clearing.invariants_hold());
            // Clearing from the default is a no-op.
            assert_eq!(
                apply(&ChatSelectionState::default(), &set_owner(Some(blank))),
                ChatSelectionState::default()
            );
        }
    }

    #[test]
    fn clear_composer_owner_is_idempotent_and_leaves_the_other_fields_alone() {
        let full = full_state();
        let cleared = apply(&full, &ChatSelectionEvent::ClearComposerOwner);
        assert_eq!(cleared.composer_owner, None);
        // The other two fields are not touched by the owner events.
        assert!(cleared.delete_selection_mode);
        assert_eq!(cleared.text_selection_message_id.as_deref(), Some("m1"));
        assert_eq!(
            cleared.to_json().unwrap(),
            r#"{"composerOwner":null,"deleteSelectionMode":true,"textSelectionMessageId":"m1"}"#
        );
        // Idempotent, and clearing an already-null owner changes nothing.
        assert_eq!(
            apply(&cleared, &ChatSelectionEvent::ClearComposerOwner),
            cleared
        );
        assert_eq!(
            apply(
                &ChatSelectionState::default(),
                &ChatSelectionEvent::ClearComposerOwner
            ),
            ChatSelectionState::default()
        );
        // setComposerOwner(None) is the same transition as the named clear.
        assert_eq!(apply(&full, &set_owner(None)), cleared);
    }

    // ── deleteSelectionMode ──────────────────────────────────────────────────

    #[test]
    fn delete_selection_mode_toggles_without_touching_other_fields() {
        let default = ChatSelectionState::default();
        assert!(!default.delete_selection_mode);

        let entered = apply(&default, &set_delete(true));
        assert!(entered.delete_selection_mode);
        assert_eq!(entered.composer_owner, None);
        assert_eq!(entered.text_selection_message_id, None);
        assert_eq!(
            entered.to_json().unwrap(),
            r#"{"composerOwner":null,"deleteSelectionMode":true,"textSelectionMessageId":null}"#
        );

        // Setting the same value again is idempotent.
        assert_eq!(apply(&entered, &set_delete(true)), entered);

        // Leaving clears only the flag.
        let left = apply(&entered, &set_delete(false));
        assert!(!left.delete_selection_mode);
        assert_eq!(left, default);

        // It coexists with the other two fields and never changes them.
        let full = full_state();
        let left_full = apply(&full, &set_delete(false));
        assert!(!left_full.delete_selection_mode);
        assert_eq!(left_full.composer_owner.as_deref(), Some("conv-1"));
        assert_eq!(left_full.text_selection_message_id.as_deref(), Some("m1"));
        assert_eq!(apply(&left_full, &set_delete(true)), full);
        // The owner / text-selection events never change the delete flag.
        assert!(apply(&full, &set_owner(None)).delete_selection_mode);
        assert!(apply(&full, &begin("m2")).delete_selection_mode);
        assert!(apply(&full, &dismiss(None)).delete_selection_mode);
        assert!(apply(&full, &dismiss(Some("m1"))).delete_selection_mode);
    }

    // ── textSelectionMessageId ───────────────────────────────────────────────

    #[test]
    fn begin_text_selection_sets_the_message_id_and_blank_clears_it() {
        let default = ChatSelectionState::default();
        let begun = apply(&default, &begin("m1"));
        assert_eq!(begun.text_selection_message_id.as_deref(), Some("m1"));
        assert_eq!(begun.composer_owner, None);
        assert!(!begun.delete_selection_mode);
        assert_eq!(
            begun.to_json().unwrap(),
            r#"{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":"m1"}"#
        );

        // A new begin replaces the previous message id (the facade first
        // clears the old selection, then begins the new one).
        let replaced = apply(&begun, &begin("m2"));
        assert_eq!(replaced.text_selection_message_id.as_deref(), Some("m2"));

        // Non-blank ids are stored verbatim (no trimming); a message id from
        // the real model is never blank.
        let spaced = apply(&replaced, &begin("  m3  "));
        assert_eq!(spaced.text_selection_message_id.as_deref(), Some("  m3  "));
        assert_eq!(state(&spaced.to_json().unwrap()), spaced);

        // A blank id is not a selectable message: it clears the selection
        // instead of storing a blank id, exactly like `dismiss`.
        for blank in ["", " ", "   ", "\t\n"] {
            let cleared = apply(&spaced, &begin(blank));
            assert_eq!(cleared.text_selection_message_id, None, "id {blank:?}");
            assert!(cleared.invariants_hold());
            assert_eq!(
                apply(&default, &begin(blank)),
                ChatSelectionState::default(),
                "id {blank:?}"
            );
        }
        // begin never touches the owner or the delete flag.
        let full = full_state();
        let rebound = apply(&full, &begin("m9"));
        assert_eq!(rebound.composer_owner.as_deref(), Some("conv-1"));
        assert!(rebound.delete_selection_mode);
        assert_eq!(rebound.text_selection_message_id.as_deref(), Some("m9"));
    }

    #[test]
    fn conditional_dismiss_only_clears_the_matching_message_id() {
        let begun = apply(&ChatSelectionState::default(), &begin("m1"));

        // A different id does not clear the active selection — old
        // `if (this.messageId == messageId) dismiss()`.
        for other in ["m2", "missing", "m10", "m", "M1", " m1", "m1 ", "  m1  "] {
            let kept = apply(&begun, &dismiss(Some(other)));
            assert_eq!(
                kept.text_selection_message_id.as_deref(),
                Some("m1"),
                "dismiss({other:?}) must not clear m1"
            );
            assert_eq!(kept, begun, "dismiss({other:?}) must be a no-op");
        }
        // A blank conditional id matches nothing because stored ids are never
        // blank: it is a no-op, NOT a clear-all.
        for blank in ["", " ", "\t"] {
            let kept = apply(&begun, &dismiss(Some(blank)));
            assert_eq!(kept.text_selection_message_id.as_deref(), Some("m1"));
            assert_eq!(kept, begun);
        }

        // The exact same id clears the selection.
        let cleared = apply(&begun, &dismiss(Some("m1")));
        assert_eq!(cleared.text_selection_message_id, None);
        assert_eq!(cleared, ChatSelectionState::default());

        // Conditional dismiss on an inactive selection / default is a no-op.
        for id in ["m1", "", "  "] {
            assert_eq!(
                apply(&cleared, &dismiss(Some(id))),
                ChatSelectionState::default()
            );
            assert_eq!(
                apply(&ChatSelectionState::default(), &dismiss(Some(id))),
                ChatSelectionState::default()
            );
        }
    }

    #[test]
    fn unconditional_dismiss_clears_any_active_text_selection() {
        let begun = apply(&ChatSelectionState::default(), &begin("m1"));

        // None (typed, explicit null, or an omitted/`null` messageId) clears.
        for clear in [
            dismiss(None),
            event(r#"{"type":"dismissTextSelection","messageId":null}"#),
            event(r#"{"type":"dismissTextSelection"}"#),
        ] {
            let cleared = apply(&begun, &clear);
            assert_eq!(cleared.text_selection_message_id, None, "{clear:?}");
            assert_eq!(cleared, ChatSelectionState::default(), "{clear:?}");
            // Idempotent on an already-clear state.
            assert_eq!(apply(&cleared, &clear), ChatSelectionState::default());
        }

        // It only clears the text selection, never the other two fields.
        let full = full_state();
        let cleared = apply(&full, &dismiss(None));
        assert_eq!(cleared.text_selection_message_id, None);
        assert_eq!(cleared.composer_owner.as_deref(), Some("conv-1"));
        assert!(cleared.delete_selection_mode);
        // And from any other message id.
        let other = apply(&full, &begin("m2"));
        assert_eq!(
            apply(&other, &dismiss(None)).text_selection_message_id,
            None
        );
    }

    // ── Independence and Close ───────────────────────────────────────────────

    #[test]
    fn all_three_fields_can_coexist_and_each_event_only_touches_its_own_field() {
        // No cross-field invariants: the old code allowed a stale composer
        // owner (switch in progress), per-message delete mode and an active
        // text selection at the same time (e.g. `beginSelection` dismisses the
        // text selection, but other orderings could leave both).
        let full = full_state();
        assert_eq!(full.to_json().unwrap(), FULL_JSON);
        assert!(full.invariants_hold());

        // Clearing the owner keeps both selection fields.
        let no_owner = apply(&full, &set_owner(None));
        assert!(no_owner.delete_selection_mode);
        assert_eq!(no_owner.text_selection_message_id.as_deref(), Some("m1"));
        // Leaving delete mode keeps the owner and the text selection.
        let no_delete = apply(&full, &set_delete(false));
        assert_eq!(no_delete.composer_owner.as_deref(), Some("conv-1"));
        assert_eq!(no_delete.text_selection_message_id.as_deref(), Some("m1"));
        // Clearing the text selection keeps the owner and delete mode.
        let no_text = apply(&full, &dismiss(None));
        assert_eq!(no_text.composer_owner.as_deref(), Some("conv-1"));
        assert!(no_text.delete_selection_mode);
        // The three pieces are independent also in a different order.
        let rebuilt = apply(
            &apply(
                &apply(&ChatSelectionState::default(), &begin("m1")),
                &set_delete(true),
            ),
            &set_owner(Some("conv-1")),
        );
        assert_eq!(rebuilt, full);
    }

    #[test]
    fn close_resets_every_field_to_default_and_is_idempotent() {
        let full = full_state();
        let closed = apply(&full, &ChatSelectionEvent::Close);
        assert_eq!(closed, ChatSelectionState::default());
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        // Close is idempotent.
        assert_eq!(
            apply(&closed, &ChatSelectionEvent::Close),
            ChatSelectionState::default()
        );
        // Closing a partially populated state clears it completely.
        for partial in [
            apply(&ChatSelectionState::default(), &set_owner(Some("conv-1"))),
            apply(&ChatSelectionState::default(), &set_delete(true)),
            apply(&ChatSelectionState::default(), &begin("m1")),
        ] {
            assert_eq!(
                apply(&partial, &ChatSelectionEvent::Close),
                ChatSelectionState::default()
            );
        }
        // The state machine stays reusable after close.
        let reopened = apply(
            &closed,
            &event(r#"{"type":"beginTextSelection","messageId":"m7"}"#),
        );
        assert_eq!(reopened.text_selection_message_id.as_deref(), Some("m7"));
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    #[test]
    fn restore_round_trips_valid_snapshots() {
        for saved in [
            DEFAULT_JSON,
            FULL_JSON,
            r#"{"composerOwner":"conv-1","deleteSelectionMode":false,"textSelectionMessageId":null}"#,
            r#"{"composerOwner":null,"deleteSelectionMode":true,"textSelectionMessageId":"m1"}"#,
            r#"{"composerOwner":"  conv-2  ","deleteSelectionMode":false,"textSelectionMessageId":"  m2  "}"#,
        ] {
            let parsed = state(saved);
            assert!(
                parsed.invariants_hold(),
                "restore produced invalid state: {saved}"
            );
            assert_eq!(parsed.to_json().unwrap(), saved);
            assert_eq!(state(&parsed.to_json().unwrap()), parsed);
        }
    }

    #[test]
    fn restore_repairs_blank_ids_and_tolerates_missing_and_unknown_fields() {
        // Blank / whitespace-only ids are repaired to null.
        assert_eq!(
            state(r#"{"composerOwner":"","textSelectionMessageId":""}"#),
            ChatSelectionState::default()
        );
        assert_eq!(
            state(r#"{"composerOwner":"   ","textSelectionMessageId":"\t\n"}"#),
            ChatSelectionState::default()
        );
        assert_eq!(
            state(
                r#"{"composerOwner":"   ","deleteSelectionMode":true,"textSelectionMessageId":" "}"#
            ),
            ChatSelectionState {
                composer_owner: None,
                delete_selection_mode: true,
                text_selection_message_id: None,
            }
        );

        // Missing fields take their defaults; missing ids are None.
        assert_eq!(state("{}"), ChatSelectionState::default());
        assert_eq!(
            state(r#"{"composerOwner":"conv-1"}"#),
            ChatSelectionState {
                composer_owner: Some("conv-1".into()),
                delete_selection_mode: false,
                text_selection_message_id: None,
            }
        );
        assert_eq!(
            state(r#"{"deleteSelectionMode":true}"#),
            ChatSelectionState {
                composer_owner: None,
                delete_selection_mode: true,
                text_selection_message_id: None,
            }
        );
        assert_eq!(
            state(r#"{"textSelectionMessageId":"m1"}"#),
            ChatSelectionState {
                composer_owner: None,
                delete_selection_mode: false,
                text_selection_message_id: Some("m1".into()),
            }
        );
        assert_eq!(
            state(
                r#"{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":null}"#
            ),
            ChatSelectionState::default()
        );

        // Unknown fields are ignored, including nested future objects.
        assert_eq!(
            state(
                r#"{"futureField":{"nested":true},"composerOwner":"conv-1","deleteSelectionMode":true,"textSelectionMessageId":"m1","later":1}"#
            ),
            ChatSelectionState {
                composer_owner: Some("conv-1".into()),
                delete_selection_mode: true,
                text_selection_message_id: Some("m1".into()),
            }
        );
        // Non-blank ids keep their surrounding whitespace on restore too
        // (normalization only removes blank ids, never trims real ones).
        let spaced = state(
            r#"{"composerOwner":"  conv-2  ","deleteSelectionMode":false,"textSelectionMessageId":"  m2  "}"#,
        );
        assert_eq!(spaced.composer_owner.as_deref(), Some("  conv-2  "));
        assert_eq!(spaced.text_selection_message_id.as_deref(), Some("  m2  "));
    }

    #[test]
    fn restore_rejects_malformed_shapes_and_wrong_field_types() {
        // Blank input restores the default, matching the other UI snapshots.
        for blank in ["", "   \n"] {
            assert_eq!(state(blank), ChatSelectionState::default());
        }
        // Malformed JSON, non-object shapes and wrong field types are errors.
        for bad in [
            "not json",
            "{",
            "[]",
            "[true]",
            r#"["conv-1",true,"m1"]"#,
            r#"null"#,
            r#"42"#,
            r#""conv-1""#,
            r#"{"composerOwner":1}"#,
            r#"{"composerOwner":[]}"#,
            r#"{"composerOwner":{}}"#,
            r#"{"composerOwner":true}"#,
            r#"{"deleteSelectionMode":"yes"}"#,
            r#"{"deleteSelectionMode":1}"#,
            r#"{"deleteSelectionMode":null}"#,
            r#"{"deleteSelectionMode":[]}"#,
            r#"{"textSelectionMessageId":7}"#,
            r#"{"textSelectionMessageId":{}}"#,
            r#"{"textSelectionMessageId":false}"#,
            r#"{"textSelectionMessageId":["m1"]}"#,
        ] {
            assert!(
                ChatSelectionState::restore(bad).is_err(),
                "bad snapshot accepted: {bad}"
            );
        }
    }

    #[test]
    fn restore_rejects_positional_array_form_even_with_matching_arity() {
        // A struct serialized as a positional array is NOT the wire shape: the
        // camelCase object must be the only accepted state form.
        for bad in [
            r#"["conv-1",true,"m1"]"#,
            r#"[null,false,null]"#,
            r#"["conv-1"]"#,
        ] {
            assert!(
                ChatSelectionState::restore(bad).is_err(),
                "positional state accepted: {bad}"
            );
        }
    }

    // ── Invariants across the event space ────────────────────────────────────

    #[test]
    fn every_event_from_every_reachable_state_preserves_the_invariants() {
        let states = [
            ChatSelectionState::default(),
            apply(&ChatSelectionState::default(), &set_owner(Some("conv-1"))),
            apply(&ChatSelectionState::default(), &set_delete(true)),
            apply(&ChatSelectionState::default(), &begin("m1")),
            full_state(),
            apply(&full_state(), &ChatSelectionEvent::Close),
            apply(&full_state(), &dismiss(None)),
            apply(&full_state(), &set_owner(None)),
        ];
        let events = [
            set_owner(Some("conv-1")),
            set_owner(Some("conv-2")),
            set_owner(Some("  conv-3  ")),
            set_owner(Some("")),
            set_owner(Some("   ")),
            set_owner(Some("\t\n")),
            set_owner(None),
            ChatSelectionEvent::ClearComposerOwner,
            set_delete(true),
            set_delete(false),
            begin("m1"),
            begin("m2"),
            begin("  m3  "),
            begin(""),
            begin("   "),
            dismiss(Some("m1")),
            dismiss(Some("m2")),
            dismiss(Some("")),
            dismiss(Some("   ")),
            dismiss(Some("m1 ")),
            dismiss(None),
            ChatSelectionEvent::Close,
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
                let round_trip = ChatSelectionState::restore(&next.to_json().unwrap()).unwrap();
                assert_eq!(round_trip, next, "not canonical after {action:?}");
            }
        }
    }

    #[test]
    fn json_round_trip_never_breaks_invariants_for_inconsistent_inputs() {
        for raw in [
            DEFAULT_JSON,
            FULL_JSON,
            r#"{}"#,
            r#"{"composerOwner":""}"#,
            r#"{"composerOwner":"   "}"#,
            r#"{"composerOwner":"conv-1","deleteSelectionMode":true}"#,
            r#"{"deleteSelectionMode":true,"futureField":1}"#,
            r#"{"textSelectionMessageId":"m1"}"#,
            r#"{"textSelectionMessageId":"  "}"#,
        ] {
            let parsed = state(raw);
            assert!(
                parsed.invariants_hold(),
                "restore produced invalid state for {raw}"
            );
            assert_eq!(state(&parsed.to_json().unwrap()), parsed);
        }
    }

    #[test]
    fn apply_json_matches_the_typed_transition_for_every_event() {
        let mut expected = ChatSelectionState::default();
        let steps = [
            (
                r#"{"type":"setComposerOwner","id":"conv-1"}"#,
                set_owner(Some("conv-1")),
            ),
            (
                r#"{"type":"setDeleteSelectionMode","value":true}"#,
                set_delete(true),
            ),
            (
                r#"{"type":"beginTextSelection","messageId":"m1"}"#,
                begin("m1"),
            ),
            (
                r#"{"type":"dismissTextSelection","messageId":"other"}"#,
                dismiss(Some("other")),
            ),
            (
                r#"{"type":"dismissTextSelection","messageId":"m1"}"#,
                dismiss(Some("m1")),
            ),
            (
                r#"{"type":"beginTextSelection","messageId":"m2"}"#,
                begin("m2"),
            ),
            (r#"{"type":"dismissTextSelection"}"#, dismiss(None)),
            (
                r#"{"type":"setComposerOwner","id":"   "}"#,
                set_owner(Some("   ")),
            ),
            (
                r#"{"type":"clearComposerOwner"}"#,
                ChatSelectionEvent::ClearComposerOwner,
            ),
            (
                r#"{"type":"setDeleteSelectionMode","value":false}"#,
                set_delete(false),
            ),
            (r#"{"type":"close"}"#, ChatSelectionEvent::Close),
        ];
        for (json, typed) in steps {
            let actual = expected.apply_json(json).expect("well-formed event");
            expected = expected.apply(&typed);
            assert!(expected.invariants_hold());
            assert_eq!(actual, expected, "event {json}");
            assert_eq!(actual.to_json().unwrap(), expected.to_json().unwrap());
        }
        assert_eq!(expected, ChatSelectionState::default());
    }
}
