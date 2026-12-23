//! Chat in-conversation search navigation state (the 13th stateful UI registry).
//!
//! `ChatViewModel` used to keep two Compose fields for jumping from history,
//! favorites or search results to a message and fading a highlight on it:
//! `var searchTarget by mutableStateOf<SearchTarget?>(null)` and
//! `private var searchRequest = 0L`, plus three tiny mutations
//! (`openConversation` target assignment with `++searchRequest`,
//! `markSearchReady(request)`, `dismissSearch()` and clearing in
//! `newConversation` / failed reveal). This module owns them in Rust:
//!
//! - `target` is the active search target (message id, query, request token,
//!   `ready` flag and `reasoningMatch` flag), or `None` when no search jump is
//!   active;
//! - `counter` is the monotonically increasing request sequence used to give
//!   every jump a fresh token. It never rolls back when a target is dismissed
//!   or a reveal fails; only `close` resets it.
//!
//! Events:
//! - `{"type":"request","messageId":"m1","query":"needle","reasoningMatch":false}`
//!   — old `searchTarget = targetMessageId?.let { SearchTarget(it, query,
//!   ++searchRequest, reasoningMatch) }`: a non-blank `messageId` increments
//!   `counter` (saturating) and installs a new target with `request = counter`
//!   and `ready = false`, replacing any previous target. `messageId: null`,
//!   missing or blank clears `target` and leaves `counter` untouched (old
//!   `targetMessageId == null` case). `query` defaults to `""`,
//!   `reasoningMatch` defaults to `false`.
//! - `{"type":"markReady","request":N}` — old `markSearchReady(request)`:
//!   set `ready = true` only when the current target's `request == N`; a stale
//!   token is a no-op. `ready` never flips back except by a new `request`.
//! - `{"type":"dismiss"}` — old `dismissSearch()` and the reveal-failure /
//!   `newConversation` clears: `target = None`, `counter` kept.
//! - `{"type":"close"}` — reset target and counter to defaults; idempotent;
//!   does not release the native handle.
//!
//! Wire shape (camelCase): `{"target":{"messageId":"m1","query":"needle",
//! "request":1,"ready":false,"reasoningMatch":false},"counter":1}`; default is
//! `{"target":null,"counter":0}`. Restore drops a blank/whitespace-only target
//! message id, clamps `counter` to at least `target.request` (so a future
//! request never reuses a restored token) and keeps strings verbatim (never
//! trimmed). Malformed JSON / wrong field types return `Err` and leave state
//! untouched.
//!
//! What stays in Kotlin/Compose: the `SearchTarget` data class consumed by
//! `MessageList` (mapped from this snapshot), highlight drawing/animation
//! (`SearchHighlightState`), scroll placement, and all navigation/reveal side
//! effects (`repository.revealSearchMessage`, conversation switching).

use serde::{Deserialize, Serialize};

/// The active message-search jump, as stored in Rust.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct SearchTargetState {
    #[serde(rename = "messageId")]
    pub message_id: String,
    pub query: String,
    pub request: u64,
    pub ready: bool,
    #[serde(rename = "reasoningMatch")]
    pub reasoning_match: bool,
}

impl SearchTargetState {
    fn valid(&self) -> bool {
        !self.message_id.trim().is_empty()
    }
}

/// Active search target plus the monotonic request counter.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct ChatSearchState {
    pub target: Option<SearchTargetState>,
    pub counter: u64,
}

/// One chat-search intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChatSearchEvent {
    /// Start a jump to `messageId` (old `openConversation(..., targetMessageId, query, reasoningMatch)`).
    Request {
        #[serde(default, rename = "messageId")]
        message_id: Option<String>,
        #[serde(default)]
        query: String,
        #[serde(default, rename = "reasoningMatch")]
        reasoning_match: bool,
    },
    /// Mark the current target ready when its request token matches.
    MarkReady { request: u64 },
    /// Clear the active target, keeping the request counter (old `dismissSearch()`).
    Dismiss,
    /// Reset target and counter to defaults (does not release the handle).
    Close,
}

impl ChatSearchState {
    /// Parses a saved snapshot, dropping a blank target and repairing `counter`
    /// to at least the target's request token. Blank input is default; a
    /// non-object JSON shape is an `Err`.
    pub fn restore(json: &str) -> Result<Self, serde_json::Error> {
        if json.trim().is_empty() {
            return Ok(Self::default());
        }
        let object: serde_json::Map<String, serde_json::Value> = serde_json::from_str(json)?;
        serde_json::from_value::<Self>(serde_json::Value::Object(object)).map(Self::normalized)
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    /// Pure transition: returns the state after `event` without mutating `self`.
    pub fn apply(&self, event: &ChatSearchEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            ChatSearchEvent::Request {
                message_id,
                query,
                reasoning_match,
            } => {
                let Some(message_id) = message_id
                    .as_deref()
                    .filter(|id| !id.trim().is_empty())
                else {
                    next.target = None;
                    return next;
                };
                next.counter = next.counter.saturating_add(1);
                next.target = Some(SearchTargetState {
                    message_id: message_id.to_string(),
                    query: query.clone(),
                    request: next.counter,
                    ready: false,
                    reasoning_match: *reasoning_match,
                });
            }
            ChatSearchEvent::MarkReady { request } => {
                if let Some(target) = next.target.as_mut() {
                    if target.request == *request {
                        target.ready = true;
                    }
                }
            }
            ChatSearchEvent::Dismiss => {
                next.target = None;
            }
            ChatSearchEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed events return `Err` and
    /// leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: ChatSearchEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        if self.target.as_ref().is_some_and(|target| !target.valid()) {
            self.target = None;
        }
        if let Some(target) = self.target.as_ref() {
            self.counter = self.counter.max(target.request);
        }
        self
    }

    /// The only invariants: a present target has a non-blank message id and the
    /// counter is never smaller than the target's request token.
    pub fn invariants_hold(&self) -> bool {
        self.target.as_ref().map_or(true, SearchTargetState::valid)
            && self
                .target
                .as_ref()
                .map_or(true, |target| self.counter >= target.request)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"target":null,"counter":0}"#;

    fn event(value: serde_json::Value) -> ChatSearchEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn request(state: &ChatSearchState, message_id: Option<&str>, query: &str, reasoning: bool) -> ChatSearchState {
        state.apply(&event(json!({
            "type": "request",
            "messageId": message_id,
            "query": query,
            "reasoningMatch": reasoning,
        })))
    }

    fn target(state: &ChatSearchState) -> Option<(&str, &str, u64, bool, bool)> {
        state.target.as_ref().map(|t| {
            (
                t.message_id.as_str(),
                t.query.as_str(),
                t.request,
                t.ready,
                t.reasoning_match,
            )
        })
    }

    #[test]
    fn default_wire_shape_and_restore() {
        let state = ChatSearchState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());
        assert_eq!(ChatSearchState::restore(DEFAULT_JSON).unwrap(), state);
        assert_eq!(ChatSearchState::restore("  ").unwrap(), state);
        assert_eq!(ChatSearchState::restore("{}").unwrap(), state);
        assert!(ChatSearchState::restore("[]").is_err());
        assert!(ChatSearchState::restore("null").is_err());
        assert!(ChatSearchState::restore(r#"{"counter":-1}"#).is_err());
        assert!(ChatSearchState::restore(r#"{"target":"x"}"#).is_err());
    }

    #[test]
    fn request_installs_target_with_monotonic_fresh_token_and_ready_false() {
        let state = ChatSearchState::default();
        let first = request(&state, Some("m1"), "needle", false);
        assert_eq!(target(&first), Some(("m1", "needle", 1, false, false)));
        assert_eq!(first.counter, 1);
        assert_eq!(
            first.to_json().unwrap(),
            r#"{"target":{"messageId":"m1","query":"needle","request":1,"ready":false,"reasoningMatch":false},"counter":1}"#
        );

        // New request replaces target, increments token and resets ready.
        let state = first.apply(&event(json!({"type":"markReady","request":1})));
        assert_eq!(target(&state), Some(("m1", "needle", 1, true, false)));
        let second = request(&state, Some("m2"), "other", true);
        assert_eq!(target(&second), Some(("m2", "other", 2, false, true)));
        assert_eq!(second.counter, 2);
    }

    #[test]
    fn request_without_message_id_clears_target_but_keeps_counter() {
        let started = request(&ChatSearchState::default(), Some("m1"), "q", false);
        for cleared in [
            started.apply(&event(json!({"type":"request","query":"q"}))),
            started.apply(&event(json!({"type":"request","messageId":null,"query":"q"}))),
            started.apply(&event(json!({"type":"request","messageId":"   ","query":"q"}))),
        ] {
            assert_eq!(cleared.target, None);
            assert_eq!(cleared.counter, 1);
            assert!(cleared.invariants_hold());
        }
        // The next real request still gets a fresh token (2, never reuse 1).
        let next = request(&started.apply(&event(json!({"type":"request"}))), Some("m9"), "q", false);
        assert_eq!(next.target.unwrap().request, 2);
    }

    #[test]
    fn request_defaults_optional_fields_and_keeps_ids_verbatim() {
        let state = ChatSearchState::default()
            .apply(&event(json!({"type":"request","messageId":"  m 1  "})));
        assert_eq!(target(&state), Some(("  m 1  ", "", 1, false, false)));
    }

    #[test]
    fn mark_ready_applies_only_to_the_matching_request_token() {
        let started = request(&ChatSearchState::default(), Some("m1"), "q", false);
        // Stale token (0 or 2) is a no-op and does not mark ready.
        for stale in [0_u64, 2, 99] {
            let unchanged = started.apply(&event(json!({"type":"markReady","request":stale})));
            assert_eq!(unchanged, started);
            assert_eq!(target(&unchanged), Some(("m1", "q", 1, false, false)));
        }
        let ready = started.apply(&event(json!({"type":"markReady","request":1})));
        assert_eq!(target(&ready), Some(("m1", "q", 1, true, false)));
        // Repeating the same token is idempotent.
        assert_eq!(ready.apply(&event(json!({"type":"markReady","request":1}))), ready);
        // markReady without any target is a no-op.
        assert_eq!(
            ChatSearchState::default().apply(&event(json!({"type":"markReady","request":1}))),
            ChatSearchState::default()
        );
    }

    #[test]
    fn dismiss_clears_target_keeps_counter_and_next_request_continues_sequence() {
        let started = request(&ChatSearchState::default(), Some("m1"), "q", false);
        let ready = started.apply(&event(json!({"type":"markReady","request":1})));
        let dismissed = ready.apply(&event(json!({"type":"dismiss"})));
        assert_eq!(dismissed.target, None);
        assert_eq!(dismissed.counter, 1);
        assert_eq!(dismissed.apply(&event(json!({"type":"dismiss"}))), dismissed);
        let next = request(&dismissed, Some("m2"), "q2", false);
        assert_eq!(target(&next), Some(("m2", "q2", 2, false, false)));
        assert_eq!(next.counter, 2);
    }

    #[test]
    fn close_resets_target_and_counter_and_is_idempotent() {
        let started = request(&ChatSearchState::default(), Some("m1"), "q", false);
        let closed = started.apply(&ChatSearchEvent::Close);
        assert_eq!(closed, ChatSearchState::default());
        assert_eq!(closed.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(closed.apply(&ChatSearchEvent::Close), closed);
        let next = request(&closed, Some("m1"), "q", false);
        assert_eq!(next.target.unwrap().request, 1);
    }

    #[test]
    fn restore_normalizes_blank_target_and_clamps_counter_to_target_request() {
        let restored = ChatSearchState::restore(
            r#"{"target":{"messageId":"  ","query":"q","request":7,"ready":true,"reasoningMatch":true},"counter":9}"#,
        )
        .unwrap();
        assert_eq!(restored.target, None);
        assert_eq!(restored.counter, 9);

        let clamped = ChatSearchState::restore(
            r#"{"target":{"messageId":"m1","query":" q ","request":7,"ready":true,"reasoningMatch":true},"counter":2}"#,
        )
        .unwrap();
        assert_eq!(clamped.counter, 7);
        assert_eq!(target(&clamped), Some(("m1", " q ", 7, true, true)));
        assert!(clamped.invariants_hold());
        let next = request(&clamped, Some("m2"), "q", false);
        assert_eq!(next.target.unwrap().request, 8);

        // Missing fields default; a target without a message id is dropped.
        let partial = ChatSearchState::restore(r#"{"target":{"query":"q"}}"#).unwrap();
        assert_eq!(partial.target, None);
        assert_eq!(partial.counter, 0);
        // Unknown fields are ignored.
        let future = ChatSearchState::restore(r#"{"future":1,"target":null,"counter":4}"#).unwrap();
        assert_eq!(future.counter, 4);
    }

    #[test]
    fn malformed_events_are_rejected_and_leave_state_untouched() {
        let state = request(&ChatSearchState::default(), Some("m1"), "q", true);
        for bad in [
            "",
            "not json",
            "{}",
            r#"{"type":"unknown"}"#,
            r#"{"type":"markReady"}"#,
            r#"{"type":"markReady","request":"1"}"#,
            r#"{"type":"markReady","request":-1}"#,
            r#"{"type":"request","messageId":7}"#,
            r#"{"type":"dismiss","extra":1"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        let next = state.apply_json(r#"{"type":"dismiss"}"#).unwrap();
        assert_eq!(next.target, None);
        assert_eq!(next.counter, 1);
    }

    #[test]
    fn counter_saturates_instead_of_wrapping_to_zero() {
        let saturated = ChatSearchState {
            target: None,
            counter: u64::MAX,
        };
        let next = request(&saturated, Some("m1"), "q", false);
        assert_eq!(next.counter, u64::MAX);
        assert_eq!(next.target.as_ref().unwrap().request, u64::MAX);
        assert!(next.invariants_hold());
    }
}
