//! One-shot path-scroll anchoring (the 14th stateful UI registry).
//!
//! Rebuilding the message path (switching variants, regenerating, deleting a
//! message or a group of selected versions) replaces rows under the same keys
//! or shifts their indices. `ChatScreen` used to keep a `MessagePathAnchor`
//! plus a growing `anchorTopSpace` content padding and a `pathRebuilding` flag
//! in Compose; short branches accumulated blank top space and the viewport
//! drifted after repeated variant switches. This module owns the state machine
//! that replaces that machinery:
//!
//! - `pending` — candidate anchors captured from the visible rows before the
//!   path rebuild, in priority order;
//! - `request` — the single scroll request produced by the last [`PathScrollEvent::Resolve`],
//!   or `None` when nothing could be resolved. It is consumed by the next
//!   queue/clear/resolve, never replayed.
//!
//! Anchors carry the row `key` and its LazyColumn `offset` (which excludes top
//! content padding and may be negative). The resolved `scrollOffset` is the
//! negated offset, i.e. the signed `scrollToItem` / `requestScrollToItem`
//! value that puts the row back at its previous viewport position; short lists
//! clamp naturally at their bounds, with no cumulative padding.
//!
//! Events (internally tagged `type`, camelCase):
//! - `queueReplacement { messageId, branchKey, replacementId, visibleRows }`
//!   — variant switch / replacement. Candidate priority mirrors the old
//!   `replacementPathAnchors`: the branch/footer row first (the control the
//!   user tapped must not move), then the replaced main message row mapped to
//!   `replacementId` as fallback, then the remaining visible rows in order
//!   (excluding the old message/branch keys, de-duplicated).
//! - `queueVisible { visibleRows }` — deletion paths. Candidates are the
//!   visible rows in order with duplicate/blank keys dropped; the first row
//!   still present after the rebuild is anchored, so content above the
//!   deletion stays put.
//! - `resolve { rowKeys }` — consume `pending` exactly once against the new
//!   row keys. The first candidate whose key exists becomes `request`
//!   (`scrollOffset = -offset`, saturating); no match yields `request = None`.
//! - `clear` — forget pending and request (resume following, search jump,
//!   conversation change).
//!
//! Wire shape (default): `{"pending":null,"request":null}`. Blank row keys
//! are dropped on restore and on every queue/resolve path; unknown fields are
//! ignored, malformed JSON or wrong field types return `Err` and leave state
//! untouched. Invariants: pending anchors have non-blank unique keys, request
//! has a non-blank `rowKey`, and `pending` and `request` are never both set.
//!
//! What stays in Compose: reading `LazyListState.layoutInfo.visibleItemsInfo`
//! to build the candidate rows, calling `requestScrollToItem` with the
//! resolved request, and all scroll/follow side effects.

use serde::{Deserialize, Serialize};
use std::collections::HashSet;

/// One visible message row before a path rebuild.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PathRowAnchor {
    pub key: String,
    pub offset: i32,
}

impl PathRowAnchor {
    fn valid(&self) -> bool {
        !self.key.trim().is_empty()
    }
}

/// Signed placement request returned to Compose.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PathScrollRequest {
    pub row_key: String,
    pub scroll_offset: i32,
}

impl PathScrollRequest {
    fn valid(&self) -> bool {
        !self.row_key.trim().is_empty()
    }
}

/// Pending candidate anchors plus the last one-shot resolved request.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct PathScrollState {
    pub pending: Option<Vec<PathRowAnchor>>,
    pub request: Option<PathScrollRequest>,
}

/// One path-scroll intent. JSON is internally tagged with `type`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum PathScrollEvent {
    /// Queue replacement anchors (`branchKey` > mapped `messageId` > others).
    QueueReplacement {
        #[serde(default, rename = "messageId")]
        message_id: String,
        #[serde(default, rename = "branchKey")]
        branch_key: String,
        #[serde(default, rename = "replacementId")]
        replacement_id: String,
        #[serde(default, rename = "visibleRows")]
        visible_rows: Vec<PathRowAnchor>,
    },
    /// Queue deletion anchors (first still-visible row wins).
    QueueVisible {
        #[serde(default, rename = "visibleRows")]
        visible_rows: Vec<PathRowAnchor>,
    },
    /// Consume pending anchors against the rebuilt row keys.
    Resolve {
        #[serde(default, rename = "rowKeys")]
        row_keys: Vec<String>,
    },
    /// Forget pending anchors and the last resolved request.
    Clear,
}

fn clean_rows(rows: &[PathRowAnchor]) -> Vec<PathRowAnchor> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for row in rows {
        if row.valid() && seen.insert(row.key.clone()) {
            out.push(row.clone());
        }
    }
    out
}

fn replacement_candidates(
    message_id: &str,
    branch_key: &str,
    replacement_id: &str,
    visible_rows: &[PathRowAnchor],
) -> Vec<PathRowAnchor> {
    let rows = clean_rows(visible_rows);
    let valid_message = !message_id.trim().is_empty();
    let valid_branch = !branch_key.trim().is_empty();
    let valid_replacement = !replacement_id.trim().is_empty();
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    let mut add = |key: &str, offset: i32| {
        if !key.trim().is_empty() && seen.insert(key.to_string()) {
            out.push(PathRowAnchor {
                key: key.to_string(),
                offset,
            });
        }
    };
    if valid_branch {
        if let Some(row) = rows.iter().find(|row| row.key == branch_key) {
            add(&row.key, row.offset);
        }
    }
    if valid_message && valid_replacement {
        if let Some(row) = rows.iter().find(|row| row.key == message_id) {
            add(replacement_id, row.offset);
        }
    }
    for row in &rows {
        if (valid_message && row.key == message_id) || (valid_branch && row.key == branch_key) {
            continue;
        }
        add(&row.key, row.offset);
    }
    out
}

impl PathScrollState {
    /// Parses a saved snapshot. Blank input restores defaults; non-object JSON
    /// or wrong field types are errors.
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
    pub fn apply(&self, event: &PathScrollEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            PathScrollEvent::QueueReplacement {
                message_id,
                branch_key,
                replacement_id,
                visible_rows,
            } => {
                let candidates = replacement_candidates(
                    message_id,
                    branch_key,
                    replacement_id,
                    visible_rows,
                );
                next.pending = if candidates.is_empty() {
                    None
                } else {
                    Some(candidates)
                };
                next.request = None;
            }
            PathScrollEvent::QueueVisible { visible_rows } => {
                let candidates = clean_rows(visible_rows);
                next.pending = if candidates.is_empty() {
                    None
                } else {
                    Some(candidates)
                };
                next.request = None;
            }
            PathScrollEvent::Resolve { row_keys } => {
                let mut resolved = None;
                if let Some(pending) = next.pending.take() {
                    if let Some(anchor) = pending
                        .into_iter()
                        .find(|anchor| row_keys.iter().any(|key| key == &anchor.key))
                    {
                        resolved = Some(PathScrollRequest {
                            row_key: anchor.key,
                            scroll_offset: anchor.offset.saturating_neg(),
                        });
                    }
                }
                next.request = resolved;
            }
            PathScrollEvent::Clear => return Self::default(),
        }
        next.normalized()
    }

    /// Parses one event JSON and applies it; malformed events return `Err` and
    /// leave the caller's state untouched.
    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: PathScrollEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.pending = self
            .pending
            .map(|rows| clean_rows(&rows))
            .filter(|rows| !rows.is_empty());
        if self.pending.is_some()
            || self.request.as_ref().is_some_and(|request| !request.valid())
        {
            self.request = None;
        }
        self
    }

    /// Invariants: unique non-blank pending keys, non-blank request key, and
    /// pending/request never set at the same time.
    pub fn invariants_hold(&self) -> bool {
        let pending_ok = self.pending.as_ref().is_none_or(|rows| {
            !rows.is_empty()
                && rows.iter().all(PathRowAnchor::valid)
                && rows.iter().map(|row| row.key.as_str()).collect::<HashSet<_>>().len()
                    == rows.len()
        });
        let request_ok = self
            .request
            .as_ref()
            .is_none_or(PathScrollRequest::valid);
        pending_ok && request_ok && !(self.pending.is_some() && self.request.is_some())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"pending":null,"request":null}"#;

    fn row(key: &str, offset: i32) -> serde_json::Value {
        json!({ "key": key, "offset": offset })
    }

    fn event(value: serde_json::Value) -> PathScrollEvent {
        serde_json::from_value(value).expect("valid event")
    }

    fn queue_replacement(
        state: &PathScrollState,
        message: &str,
        branch: &str,
        replacement: &str,
        rows: Vec<PathRowAnchor>,
    ) -> PathScrollState {
        state.apply(&event(json!({
            "type": "queueReplacement",
            "messageId": message,
            "branchKey": branch,
            "replacementId": replacement,
            "visibleRows": rows,
        })))
    }

    fn queue_visible(state: &PathScrollState, rows: Vec<PathRowAnchor>) -> PathScrollState {
        state.apply(&event(json!({ "type": "queueVisible", "visibleRows": rows })))
    }

    fn resolve(state: &PathScrollState, keys: &[&str]) -> PathScrollState {
        state.apply(&event(json!({ "type": "resolve", "rowKeys": keys })))
    }

    fn anchors(rows: &[(&str, i32)]) -> Vec<PathRowAnchor> {
        rows.iter()
            .map(|(key, offset)| PathRowAnchor {
                key: (*key).into(),
                offset: *offset,
            })
            .collect()
    }

    fn pending_keys(state: &PathScrollState) -> Vec<&str> {
        state
            .pending
            .as_ref()
            .map(|rows| rows.iter().map(|row| row.key.as_str()).collect())
            .unwrap_or_default()
    }

    #[test]
    fn default_wire_shape_and_exact_snapshot() {
        let state = PathScrollState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());
        let queued = queue_visible(&state, anchors(&[("m1", 40)]));
        assert_eq!(
            queued.to_json().unwrap(),
            r#"{"pending":[{"key":"m1","offset":40}],"request":null}"#
        );
        let resolved = resolve(&queued, &["m1"]);
        assert_eq!(
            resolved.to_json().unwrap(),
            r#"{"pending":null,"request":{"rowKey":"m1","scrollOffset":-40}}"#
        );
    }

    #[test]
    fn replacement_prefers_footer_then_mapped_message_then_remaining_rows() {
        let visible = anchors(&[
            ("m0", -100),
            ("m1", 40),
            ("branch-footer:root", 120),
            ("m2", 200),
        ]);
        let queued = queue_replacement(&PathScrollState::default(), "m1", "branch-footer:root", "m1-new", visible);
        assert_eq!(pending_keys(&queued), vec!["branch-footer:root", "m1-new", "m0", "m2"]);
        let rows = queued.pending.as_ref().unwrap();
        assert_eq!(rows[0].offset, 120);
        assert_eq!(rows[1].offset, 40);
        assert_eq!(rows[2].offset, -100);
        assert_eq!(rows[3].offset, 200);
        assert_eq!(queued.request, None);
        assert!(queued.invariants_hold());

        // Footer row first even when it appears after the message row.
        let resolved = resolve(&queued, &["m0", "m1-new", "branch-footer:root", "m2"]);
        assert_eq!(
            resolved.request,
            Some(PathScrollRequest { row_key: "branch-footer:root".into(), scroll_offset: -120 })
        );
        assert_eq!(resolved.pending, None);
        assert!(resolved.invariants_hold());
    }

    #[test]
    fn replacement_falls_back_to_mapped_message_and_then_other_rows() {
        let visible = anchors(&[("m0", -30), ("m1", 55), ("m2", 160)]);
        let queued = queue_replacement(&PathScrollState::default(), "m1", "footer:root", "m1-b", visible);
        // No footer in the visible rows, so the mapped replacement row comes first.
        assert_eq!(pending_keys(&queued), vec!["m1-b", "m0", "m2"]);
        let mapped = resolve(&queued, &["m0", "m1-b", "m2"]);
        assert_eq!(
            mapped.request,
            Some(PathScrollRequest { row_key: "m1-b".into(), scroll_offset: -55 })
        );
        // If the replacement key is absent too, the next visible row anchors.
        let fallback = resolve(&queued, &["m0", "m2"]);
        assert_eq!(
            fallback.request,
            Some(PathScrollRequest { row_key: "m0".into(), scroll_offset: 30 })
        );
    }

    #[test]
    fn replacement_handles_blank_and_duplicate_input_rows() {
        let visible = anchors(&[
            ("", 10),
            ("m1", 40),
            ("m1", 999),
            ("branch", 80),
            ("m2", 120),
            ("m2", -5),
        ]);
        let queued = queue_replacement(&PathScrollState::default(), "m1", "branch", "m1-new", visible);
        assert_eq!(pending_keys(&queued), vec!["branch", "m1-new", "m2"]);
        // Duplicate inputs keep their first occurrence, including offset.
        assert_eq!(queued.pending.as_ref().unwrap()[1].offset, 40);
        assert_eq!(queued.pending.as_ref().unwrap()[2].offset, 120);

        // Blank replacement id skips the mapped candidate; absent branch row
        // leaves only the remaining non-replaced visible rows.
        let no_replacement = queue_replacement(&PathScrollState::default(), "m1", "branch", "  ", anchors(&[("m1", 40), ("m2", 80)]));
        assert_eq!(pending_keys(&no_replacement), vec!["m2"]);
        let blank_message = queue_replacement(&PathScrollState::default(), "", "", "m-new", anchors(&[("m1", 40), ("m2", 80)]));
        assert_eq!(pending_keys(&blank_message), vec!["m1", "m2"]);
        assert!(blank_message.invariants_hold());
    }

    #[test]
    fn visible_anchors_dedupe_and_consume_only_once() {
        let queued = queue_visible(
            &PathScrollState::default(),
            anchors(&[("m0", -50), ("m0", 20), (" ", 35), ("m2", 30), ("m3", 70)]),
        );
        assert_eq!(pending_keys(&queued), vec!["m0", "m2", "m3"]);
        assert_eq!(queued.pending.as_ref().unwrap()[0].offset, -50);

        let resolved = resolve(&queued, &["m2", "m3"]);
        assert_eq!(
            resolved.request,
            Some(PathScrollRequest { row_key: "m2".into(), scroll_offset: -30 })
        );
        assert_eq!(resolved.pending, None);
        assert!(resolved.invariants_hold());

        // A second resolve without a new queue never replays the old request.
        let again = resolve(&resolved, &["m2", "m3"]);
        assert_eq!(again.request, None);
        assert_eq!(again.pending, None);

        // Empty or all-blank visible rows leave nothing pending.
        let empty = queue_visible(&resolved, vec![]);
        assert_eq!(empty.pending, None);
        assert_eq!(resolve(&empty, &["m2"]).request, None);
        let blanks = queue_visible(&empty, anchors(&[(" ", 1), ("", 2)]));
        assert_eq!(blanks.pending, None);
    }

    #[test]
    fn resolve_without_match_or_without_pending_yields_no_request() {
        let queued = queue_visible(&PathScrollState::default(), anchors(&[("a", 10), ("b", 20)]));
        let missing = resolve(&queued, &["c", "d"]);
        assert_eq!(missing.pending, None);
        assert_eq!(missing.request, None);
        // No match consumed the pending list, so the next resolve stays empty.
        assert_eq!(resolve(&missing, &["a"]).request, None);
        assert_eq!(resolve(&PathScrollState::default(), &["a"]).request, None);
    }

    #[test]
    fn queueing_replaces_previous_request_and_clear_resets_everything() {
        let resolved = resolve(
            &queue_visible(&PathScrollState::default(), anchors(&[("a", 10)])),
            &["a"],
        );
        assert!(resolved.request.is_some());
        let queued_again = queue_visible(&resolved, anchors(&[("b", -20)]));
        assert_eq!(queued_again.request, None);
        assert_eq!(pending_keys(&queued_again), vec!["b"]);
        let replacement = queue_replacement(&queued_again, "m", "br", "m2", anchors(&[("m", 5)]));
        assert_eq!(replacement.request, None);
        assert_eq!(pending_keys(&replacement), vec!["m2"]);

        let cleared = replacement.apply(&event(json!({ "type": "clear" })));
        assert_eq!(cleared, PathScrollState::default());
        assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
        // Clearing an already-empty state is idempotent.
        assert_eq!(cleared.apply(&event(json!({ "type": "clear" }))), cleared);
        assert!(cleared.invariants_hold());
    }

    #[test]
    fn offsets_are_negated_with_saturation() {
        let queued = queue_visible(
            &PathScrollState::default(),
            anchors(&[("neg", -123), ("zero", 0), ("min", i32::MIN)]),
        );
        assert_eq!(resolve(&queued, &["neg"]).request.unwrap().scroll_offset, 123);
        assert_eq!(resolve(&queued, &["zero"]).request.unwrap().scroll_offset, 0);
        assert_eq!(resolve(&queued, &["min"]).request.unwrap().scroll_offset, i32::MAX);
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = queue_visible(&PathScrollState::default(), anchors(&[("m1", 40)]));
        for bad in [
            r#"{"type":"resolve","rowKeys":"m1"}"#,
            r#"{"type":"queueVisible","visibleRows":[{"key":"m1","offset":"40"}]}"#,
            r#"{"type":"unknown"}"#,
            r#"{"type":"resolve","rowKeys":[1]}"#,
            r#"[]"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Missing optional event fields are valid and resolve nothing.
        assert_eq!(state.apply_json(r#"{"type":"resolve"}"#).unwrap().request, None);
        let unchanged = state.apply_json(r#"{"type":"resolve","rowKeys":["m1","extra"]}"#).unwrap();
        assert_eq!(unchanged.request.unwrap().row_key, "m1");
    }

    #[test]
    fn restore_normalizes_blank_duplicates_and_mutual_exclusion() {
        assert_eq!(PathScrollState::restore("  ").unwrap(), PathScrollState::default());
        assert!(PathScrollState::restore("[]").is_err());
        assert!(PathScrollState::restore("{bad").is_err());
        assert!(PathScrollState::restore(r#"{"pending":[{"key":7,"offset":0}]}"#).is_err());

        let restored = PathScrollState::restore(
            r#"{"pending":[{"key":"","offset":1},{"key":"m","offset":3},{"key":"m","offset":9},{"key":"m2","offset":-4}],"request":{"rowKey":"old","scrollOffset":7}}"#,
        )
        .unwrap();
        assert_eq!(restored.pending, Some(anchors(&[("m", 3), ("m2", -4)])));
        assert_eq!(restored.request, None, "pending wins over a stale request on restore");
        assert!(restored.invariants_hold());

        let only_blank_pending = PathScrollState::restore(
            r#"{"pending":[{"key":" ","offset":1}],"request":{"rowKey":"m","scrollOffset":7}}"#,
        )
        .unwrap();
        assert_eq!(only_blank_pending.pending, None);
        assert_eq!(
            only_blank_pending.request,
            Some(PathScrollRequest { row_key: "m".into(), scroll_offset: 7 })
        );

        let blank_request = PathScrollState::restore(r#"{"request":{"rowKey":"  ","scrollOffset":7}}"#).unwrap();
        assert_eq!(blank_request.request, None);

        let only_request = PathScrollState::restore(r#"{"request":{"rowKey":"m","scrollOffset":-9}}"#).unwrap();
        assert_eq!(
            only_request.request,
            Some(PathScrollRequest { row_key: "m".into(), scroll_offset: -9 })
        );
        assert!(only_request.invariants_hold());

        // Unknown fields stay forward-compatible.
        let unknown = PathScrollState::restore(r#"{"pending":null,"request":null,"future":true}"#).unwrap();
        assert_eq!(unknown, PathScrollState::default());
    }

    #[test]
    fn missing_optional_fields_default_safely() {
        let state = PathScrollState::default();
        let queued = state.apply(&event(json!({"type":"queueVisible"})));
        assert_eq!(queued.pending, None);
        let replacement = state.apply(&event(json!({"type":"queueReplacement"})));
        assert_eq!(replacement.pending, None);
        assert_eq!(replacement.request, None);
        let resolved = state.apply(&event(json!({"type":"resolve"})));
        assert_eq!(resolved.request, None);
        assert_eq!(resolved.pending, None);
    }
}
