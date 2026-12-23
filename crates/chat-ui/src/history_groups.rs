//! History-drawer time grouping: pinned conversations first, then the
//! non-pinned ones bucketed by how long ago they were updated.
//!
//! This derivation used to live in Kotlin next to the drawer:
//!
//! ```text
//! groupConversations(conversations, now) -> HistoryDrawer.kt
//! groupOf(conversation, now)             -> HistoryViewModel.kt
//! ```
//!
//! It is a pure function of `(id, pinned, updatedAt)` per conversation plus
//! `now`, so it now lives here and is reached through one **stateless** JNI
//! function, `NativeCore.historyGroups(requestJson)`: no handle, no registry,
//! no retained state, safe from any thread and safe to call concurrently. The
//! nine stateful JNI registries therefore stay nine. Kotlin keeps the
//! `ConversationEntity` payload and only maps the returned ids back to the
//! original conversation objects for rendering.
//!
//! ## Wire format (camelCase, fixed and covered by tests)
//!
//! Request ([`HistoryGroupsRequest`]):
//! - `conversations`: the caller's conversation list **in display order**.
//!   Each entry is `{id, pinned, updatedAt}`: `id` is `ConversationEntity.id`,
//!   `pinned` is `ConversationEntity.pinned`, and `updatedAt` is
//!   `ConversationEntity.updatedAt` in milliseconds since the Unix epoch.
//! - `now`: the current time in the same unit, captured once by the caller
//!   (`System.currentTimeMillis()` by default) and sent verbatim.
//!
//! Response ([`HistoryGroupsResponse`]): `{groups: [{group, ids}]}`.
//! `group` is one of `"PINNED"`, `"TODAY"`, `"YESTERDAY"`, `"LAST_7_DAYS"`,
//! `"EARLIER"` — the Kotlin `HistoryGroup` enum names, in that enum order.
//! `ids` are the `id`s of that group's conversations in the caller's input
//! order. Only non-empty groups are emitted, so an empty input yields
//! `{"groups":[]}`.
//!
//! ## Rules (identical to the old Kotlin `groupOf` + filter)
//!
//! - `pinned == true` → `PINNED`, regardless of `updatedAt` (a pinned
//!   conversation never appears in a time bucket).
//! - Otherwise let `day = 86_400_000` and `delta = now - updatedAt`:
//!   - `delta < day` → `TODAY` (this includes `delta == 0` and every negative
//!     delta, i.e. a conversation updated in the future);
//!   - `delta < 2 * day` → `YESTERDAY`;
//!   - `delta < 7 * day` → `LAST_7_DAYS`;
//!   - otherwise → `EARLIER`.
//!   Every comparison is strictly `<`: exactly `day` ago is `YESTERDAY`,
//!   exactly `2 * day` ago is `LAST_7_DAYS`, exactly `7 * day` ago is
//!   `EARLIER`.
//!   The subtraction is done in `i128`, so no `i64` input can overflow it
//!   (the old Kotlin `Long` subtraction wrapped for differences outside the
//!   `i64` range; no real epoch-millisecond timestamp comes close to that).
//! - Groups follow the enum order `PINNED, TODAY, YESTERDAY, LAST_7_DAYS,
//!   EARLIER`, skipping empty ones; inside a group the caller's input order is
//!   preserved exactly (the old `conversations.filter { groupOf(it, now) == group }`,
//!   including duplicate ids if the caller ever sent them).
//!
//! Unknown request fields are ignored at every nesting level (forward
//! compatibility). A missing required field, a wrong field type or malformed
//! JSON is a deserialization error; the JNI entry point answers Java `null` for
//! those and never panics.

use serde::{Deserialize, Serialize};

/// Milliseconds in one day (`24 * 60 * 60 * 1000`), the unit of `updatedAt`
/// and `now`.
const DAY_MS: i128 = 24 * 60 * 60 * 1000;

/// One conversation reduced to the fields history grouping reads.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryConversationLite {
    /// `ConversationEntity.id`; echoed verbatim in the response `ids`.
    pub id: String,
    /// `ConversationEntity.pinned`; pinned always wins over the timestamp.
    pub pinned: bool,
    /// `ConversationEntity.updatedAt`, milliseconds since the Unix epoch.
    pub updated_at: i64,
}

/// Request of the history-grouping derivation.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryGroupsRequest {
    /// Caller's conversation order; preserved inside every returned group.
    pub conversations: Vec<HistoryConversationLite>,
    /// Current time in milliseconds, captured once by the caller.
    pub now: i64,
}

/// The five `HistoryGroup` buckets, in the exact order the drawer renders them.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum HistoryGroupKind {
    #[serde(rename = "PINNED")]
    Pinned,
    #[serde(rename = "TODAY")]
    Today,
    #[serde(rename = "YESTERDAY")]
    Yesterday,
    #[serde(rename = "LAST_7_DAYS")]
    Last7Days,
    #[serde(rename = "EARLIER")]
    Earlier,
}

/// One non-empty group: its bucket and member ids in caller order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryGroupBucket {
    pub group: HistoryGroupKind,
    pub ids: Vec<String>,
}

/// Response of the history-grouping derivation, in enum order, non-empty only.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryGroupsResponse {
    pub groups: Vec<HistoryGroupBucket>,
}

/// The enum order the drawer renders, matching Kotlin `HistoryGroup.entries`.
const ALL_GROUPS: [HistoryGroupKind; 5] = [
    HistoryGroupKind::Pinned,
    HistoryGroupKind::Today,
    HistoryGroupKind::Yesterday,
    HistoryGroupKind::Last7Days,
    HistoryGroupKind::Earlier,
];

/// Bucket of one conversation: the exact old Kotlin `groupOf(conversation, now)`.
fn group_of(conversation: &HistoryConversationLite, now: i64) -> HistoryGroupKind {
    if conversation.pinned {
        return HistoryGroupKind::Pinned;
    }
    // i128 difference: same ordering as the old `Long` subtraction for every
    // difference that fits in i64, without wrapping at the i64 extremes.
    let delta = now as i128 - conversation.updated_at as i128;
    if delta < DAY_MS {
        HistoryGroupKind::Today
    } else if delta < 2 * DAY_MS {
        HistoryGroupKind::Yesterday
    } else if delta < 7 * DAY_MS {
        HistoryGroupKind::Last7Days
    } else {
        HistoryGroupKind::Earlier
    }
}

/// Derives the history groups from `request` without any side effect or
/// retained state. Total over every request value: every conversation lands in
/// exactly one non-empty group, groups follow [`HistoryGroupKind`] enum order
/// and members keep the caller's order.
pub fn history_groups(request: &HistoryGroupsRequest) -> HistoryGroupsResponse {
    // Old: HistoryGroup.entries.map { group ->
    //          group to conversations.filter { groupOf(it, now) == group } }
    //      .filter { it.second.isNotEmpty() }
    let groups = ALL_GROUPS
        .iter()
        .copied()
        .map(|group| HistoryGroupBucket {
            group,
            ids: request
                .conversations
                .iter()
                .filter(|conversation| group_of(conversation, request.now) == group)
                .map(|conversation| conversation.id.clone())
                .collect(),
        })
        .filter(|bucket| !bucket.ids.is_empty())
        .collect();
    HistoryGroupsResponse { groups }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DAY: i64 = 86_400_000;
    const NOW: i64 = 1_700_000_000_000;

    // ── Builders and compact assertions ──────────────────────────────────────

    fn conversation(id: &str, pinned: bool, updated_at: i64) -> HistoryConversationLite {
        HistoryConversationLite {
            id: id.to_owned(),
            pinned,
            updated_at,
        }
    }

    fn at(id: &str, updated_at: i64) -> HistoryConversationLite {
        conversation(id, false, updated_at)
    }

    /// A non-pinned conversation updated `delta` milliseconds before [`NOW`].
    fn ago(id: &str, delta: i64) -> HistoryConversationLite {
        at(id, NOW - delta)
    }

    fn run(conversations: Vec<HistoryConversationLite>, now: i64) -> HistoryGroupsResponse {
        history_groups(&HistoryGroupsRequest { conversations, now })
    }

    fn wire_name(group: HistoryGroupKind) -> &'static str {
        match group {
            HistoryGroupKind::Pinned => "PINNED",
            HistoryGroupKind::Today => "TODAY",
            HistoryGroupKind::Yesterday => "YESTERDAY",
            HistoryGroupKind::Last7Days => "LAST_7_DAYS",
            HistoryGroupKind::Earlier => "EARLIER",
        }
    }

    /// `(group, ids)` of every emitted group, for compact whole-response
    /// assertions.
    fn shape(response: &HistoryGroupsResponse) -> Vec<(&'static str, Vec<&str>)> {
        response
            .groups
            .iter()
            .map(|bucket| {
                (
                    wire_name(bucket.group),
                    bucket.ids.iter().map(String::as_str).collect(),
                )
            })
            .collect()
    }

    // ── Wire contract ────────────────────────────────────────────────────────

    #[test]
    fn wire_shape_is_locked_camel_case_with_screaming_snake_group_names() {
        let request = HistoryGroupsRequest {
            conversations: vec![
                conversation("p1", true, 1_000),
                at("t1", NOW - 1),
                at("y1", NOW - DAY),
                at("w1", NOW - 2 * DAY),
                at("e1", NOW - 7 * DAY),
            ],
            now: NOW,
        };
        let request_json = serde_json::to_string(&request).unwrap();
        assert_eq!(
            request_json,
            concat!(
                r#"{"conversations":["#,
                r#"{"id":"p1","pinned":true,"updatedAt":1000},"#,
                r#"{"id":"t1","pinned":false,"updatedAt":1699999999999},"#,
                r#"{"id":"y1","pinned":false,"updatedAt":1699913600000},"#,
                r#"{"id":"w1","pinned":false,"updatedAt":1699827200000},"#,
                r#"{"id":"e1","pinned":false,"updatedAt":1699395200000}"#,
                r#"],"now":1700000000000}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<HistoryGroupsRequest>(&request_json).unwrap(),
            request
        );

        let response = history_groups(&request);
        let response_json = serde_json::to_string(&response).unwrap();
        assert_eq!(
            response_json,
            concat!(
                r#"{"groups":["#,
                r#"{"group":"PINNED","ids":["p1"]},"#,
                r#"{"group":"TODAY","ids":["t1"]},"#,
                r#"{"group":"YESTERDAY","ids":["y1"]},"#,
                r#"{"group":"LAST_7_DAYS","ids":["w1"]},"#,
                r#"{"group":"EARLIER","ids":["e1"]}"#,
                r#"]}"#,
            )
        );
        assert_eq!(
            serde_json::from_str::<HistoryGroupsResponse>(&response_json).unwrap(),
            response
        );
    }

    #[test]
    fn response_group_names_are_exact_and_only_the_five_known_buckets_decode() {
        for bad in [
            r#"{"groups":[{"group":"today","ids":["a"]}]}"#,
            r#"{"groups":[{"group":"LAST7_DAYS","ids":["a"]}]}"#,
            r#"{"groups":[{"group":"SOMEWHERE","ids":["a"]}]}"#,
            r#"{"groups":[{"ids":["a"]}]}"#,
            r#"{"groups":[{"group":"TODAY","ids":"a"}]}"#,
            r#"{"groups":[{"group":"TODAY"}]}"#,
        ] {
            assert!(
                serde_json::from_str::<HistoryGroupsResponse>(bad).is_err(),
                "bad response must be rejected: {bad}"
            );
        }
        for (name, expected) in [
            ("PINNED", HistoryGroupKind::Pinned),
            ("TODAY", HistoryGroupKind::Today),
            ("YESTERDAY", HistoryGroupKind::Yesterday),
            ("LAST_7_DAYS", HistoryGroupKind::Last7Days),
            ("EARLIER", HistoryGroupKind::Earlier),
        ] {
            let parsed: HistoryGroupsResponse = serde_json::from_str(&format!(
                r#"{{"groups":[{{"group":"{name}","ids":["a"]}}]}}"#
            ))
            .unwrap();
            assert_eq!(parsed.groups[0].group, expected);
        }
    }

    // ── Grouping rules ───────────────────────────────────────────────────────

    #[test]
    fn empty_input_yields_no_groups() {
        let response = run(Vec::new(), NOW);
        assert!(response.groups.is_empty());
        assert_eq!(
            serde_json::to_string(&response).unwrap(),
            r#"{"groups":[]}"#
        );
    }

    #[test]
    fn pinned_wins_over_every_timestamp_bucket() {
        let response = run(
            vec![
                conversation("pinned-old", true, 0),
                conversation("pinned-future", true, NOW + 30 * DAY),
                conversation("pinned-boundary", true, NOW - 7 * DAY),
                at("plain-today", NOW),
            ],
            NOW,
        );
        // All three pinned conversations are PINNED — none leaks into a time
        // bucket — and keep their input order.
        assert_eq!(
            shape(&response),
            vec![
                (
                    "PINNED",
                    vec!["pinned-old", "pinned-future", "pinned-boundary"]
                ),
                ("TODAY", vec!["plain-today"]),
            ]
        );
    }

    #[test]
    fn today_covers_zero_negative_and_just_under_one_day() {
        let response = run(
            vec![
                at("same-time", NOW),
                at("just-before-day", NOW - (DAY - 1)),
                at("future-1ms", NOW + 1),
                at("future-whole-day", NOW + DAY),
                at("future-many-days", NOW + 30 * DAY),
            ],
            NOW,
        );
        // delta == 0 and every negative delta (updatedAt in the future) are
        // below one day, so they all land in TODAY.
        assert_eq!(
            shape(&response),
            vec![(
                "TODAY",
                vec![
                    "same-time",
                    "just-before-day",
                    "future-1ms",
                    "future-whole-day",
                    "future-many-days",
                ]
            )]
        );
    }

    #[test]
    fn one_day_boundary_is_strict() {
        let response = run(
            vec![
                ago("day-minus-1", DAY - 1),
                ago("exact-day", DAY),
                ago("day-plus-1", DAY + 1),
            ],
            NOW,
        );
        assert_eq!(
            shape(&response),
            vec![
                ("TODAY", vec!["day-minus-1"]),
                ("YESTERDAY", vec!["exact-day", "day-plus-1"]),
            ]
        );
    }

    #[test]
    fn two_day_boundary_is_strict() {
        let response = run(
            vec![
                ago("two-days-minus-1", 2 * DAY - 1),
                ago("exact-two-days", 2 * DAY),
                ago("two-days-plus-1", 2 * DAY + 1),
            ],
            NOW,
        );
        assert_eq!(
            shape(&response),
            vec![
                ("YESTERDAY", vec!["two-days-minus-1"]),
                ("LAST_7_DAYS", vec!["exact-two-days", "two-days-plus-1"]),
            ]
        );
    }

    #[test]
    fn seven_day_boundary_is_strict() {
        let response = run(
            vec![
                ago("seven-days-minus-1", 7 * DAY - 1),
                ago("exact-seven-days", 7 * DAY),
                ago("seven-days-plus-1", 7 * DAY + 1),
                ago("very-old", 365 * DAY),
            ],
            NOW,
        );
        assert_eq!(
            shape(&response),
            vec![
                ("LAST_7_DAYS", vec!["seven-days-minus-1"]),
                (
                    "EARLIER",
                    vec!["exact-seven-days", "seven-days-plus-1", "very-old"]
                ),
            ]
        );
    }

    #[test]
    fn groups_follow_enum_order_and_keep_input_order_inside_each_group() {
        let response = run(
            vec![
                ago("old-first", 8 * DAY),
                ago("today-second-in-input", DAY / 2),
                conversation("pinned-first", true, 100 * DAY),
                ago("week-first", 3 * DAY),
                ago("today-first-in-input", 0),
                ago("yesterday-only", DAY),
                conversation("pinned-second", true, 0),
                ago("week-second", 6 * DAY),
                ago("old-second", 7 * DAY),
                ago("today-last-in-input", DAY - 1),
            ],
            NOW,
        );
        // Enum order: PINNED, TODAY, YESTERDAY, LAST_7_DAYS, EARLIER. Inside
        // each group the caller's order is kept, not timestamp-sorted.
        assert_eq!(
            shape(&response),
            vec![
                ("PINNED", vec!["pinned-first", "pinned-second"]),
                (
                    "TODAY",
                    vec![
                        "today-second-in-input",
                        "today-first-in-input",
                        "today-last-in-input",
                    ]
                ),
                ("YESTERDAY", vec!["yesterday-only"]),
                ("LAST_7_DAYS", vec!["week-first", "week-second"]),
                ("EARLIER", vec!["old-first", "old-second"]),
            ]
        );
    }

    #[test]
    fn empty_buckets_are_omitted() {
        // Only YESTERDAY and EARLIER are present: the three buckets before
        // them and LAST_7_DAYS between them must not appear.
        assert_eq!(
            shape(&run(vec![ago("y", DAY), ago("e", 7 * DAY)], NOW)),
            vec![("YESTERDAY", vec!["y"]), ("EARLIER", vec!["e"])]
        );
        // Only the pinned bucket.
        assert_eq!(
            shape(&run(vec![conversation("p", true, 0)], NOW)),
            vec![("PINNED", vec!["p"])]
        );
        // Only TODAY.
        assert_eq!(
            shape(&run(vec![at("t", NOW - DAY + 1)], NOW)),
            vec![("TODAY", vec!["t"])]
        );
        // LAST_7_DAYS and EARLIER, with no earlier time bucket.
        assert_eq!(
            shape(&run(vec![ago("w", 2 * DAY), ago("e", 7 * DAY)], NOW)),
            vec![("LAST_7_DAYS", vec!["w"]), ("EARLIER", vec!["e"])]
        );
    }

    #[test]
    fn duplicate_ids_are_grouped_in_input_order_like_the_old_filter() {
        // ConversationEntity.id is a Room primary key, so real input never has
        // duplicates; the total function still behaves like the old filter if
        // it ever does (Kotlin rejects such input while mapping ids back).
        let response = run(vec![ago("dup", DAY), at("dup", NOW), at("other", NOW)], NOW);
        assert_eq!(
            shape(&response),
            vec![("TODAY", vec!["dup", "other"]), ("YESTERDAY", vec!["dup"])]
        );
    }

    #[test]
    fn extreme_timestamps_use_i128_difference_and_never_overflow() {
        let cases: [(i64, i64, &str); 9] = [
            (i64::MAX, i64::MIN, "EARLIER"), // huge positive delta
            (i64::MIN, i64::MAX, "TODAY"),   // huge negative delta
            (i64::MAX, i64::MAX, "TODAY"),
            (i64::MIN, i64::MIN, "TODAY"),
            (i64::MAX, i64::MAX - (DAY - 1), "TODAY"),
            (i64::MAX, i64::MAX - DAY, "YESTERDAY"),
            (i64::MAX, i64::MAX - 2 * DAY, "LAST_7_DAYS"),
            (i64::MAX, i64::MAX - 7 * DAY, "EARLIER"),
            (i64::MIN, i64::MIN + DAY, "TODAY"), // negative delta
        ];
        for (now, updated_at, expected) in cases {
            let response = run(vec![at("x", updated_at)], now);
            assert_eq!(
                shape(&response),
                vec![(expected, vec!["x"])],
                "now={now}, updatedAt={updated_at}"
            );
        }
    }

    // ── Request robustness ───────────────────────────────────────────────────

    #[test]
    fn unknown_fields_are_ignored_at_every_level() {
        let parsed: HistoryGroupsRequest = serde_json::from_str(concat!(
            r#"{"futureTop":{"x":1},"conversations":["#,
            r#"{"id":"p1","pinned":true,"updatedAt":0,"futureConversation":true},"#,
            r#"{"id":"t1","pinned":false,"updatedAt":1699999999999,"futureConversation":[1,2]}"#,
            r#"],"now":1700000000000,"futureNow":"ignored"}"#,
        ))
        .unwrap();
        assert_eq!(
            shape(&history_groups(&parsed)),
            vec![("PINNED", vec!["p1"]), ("TODAY", vec!["t1"])]
        );
    }

    #[test]
    fn malformed_requests_are_rejected() {
        for bad in [
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            // conversations / now missing or wrong type.
            r#"{"conversations":[]}"#,
            r#"{"now":1700000000000}"#,
            r#"{"conversations":{},"now":1700000000000}"#,
            r#"{"conversations":null,"now":1700000000000}"#,
            r#"{"conversations":[],"now":"1700000000000"}"#,
            r#"{"conversations":[],"now":1.5}"#,
            r#"{"conversations":[],"now":null}"#,
            r#"{"conversations":[null],"now":1700000000000}"#,
            // Every conversation field is required.
            r#"{"conversations":[{"pinned":false,"updatedAt":0}],"now":0}"#,
            r#"{"conversations":[{"id":"a","updatedAt":0}],"now":0}"#,
            r#"{"conversations":[{"id":"a","pinned":false}],"now":0}"#,
            // Wrong conversation field types.
            r#"{"conversations":[{"id":1,"pinned":false,"updatedAt":0}],"now":0}"#,
            r#"{"conversations":[{"id":"a","pinned":"false","updatedAt":0}],"now":0}"#,
            r#"{"conversations":[{"id":"a","pinned":0,"updatedAt":0}],"now":0}"#,
            r#"{"conversations":[{"id":"a","pinned":false,"updatedAt":"0"}],"now":0}"#,
            r#"{"conversations":[{"id":"a","pinned":false,"updatedAt":null}],"now":0}"#,
        ] {
            assert!(
                serde_json::from_str::<HistoryGroupsRequest>(bad).is_err(),
                "bad request must be rejected: {bad}"
            );
        }
    }
}
