//! P1-3 backup import conflict / merge policy UniFFI surface.
//!
//! All decisions live in `chat_runtime::p13_content::import_policy`; this
//! export only widens it into a UniFFI-friendly JSON plan. It is synchronous
//! and pure: the host supplies the DB facts (`existingId`, `titleClashId`),
//! the running `protectedIds` / `takenTitles` sets, a host-generated UUID
//! token and localized copy suffixes, then executes the returned plan
//! (delete old rows per `delete`, upsert the conversation row, apply
//! `remap.prefix` to streamed message ids and `remap.compactions` to summary
//! ids/boundaries, add `titlesAdded` to its running title set).
//!
//! | export | purpose |
//! | --- | --- |
//! | `planSessionImport` | one conversation's `SKIP / INSERT / REPLACE / RENAME / SYNC_APPLY / REJECT` plan |

use chat_runtime::p13_content::import_policy as rules;

/// Plan one imported conversation.
///
/// Request JSON:
/// `{mode, source:{id,title,compactions?:[{id,throughMessageId}]},
/// existingId?, titleClashId?, protectedIds?, takenTitles?, newIdToken,
/// copySuffix, copySuffixN}`.
///
/// * `mode`: `MERGE` / `REPLACE_SAME` / `RENAME` / `SYNC_APPLY`.
/// * `existingId`: live `findExistingId(source.id)` result (or `null`).
/// * `titleClashId`: live `findIdByTitle(source.title)` result (or `null`);
///   only consulted by `REPLACE_SAME` when `existingId` is absent.
/// * `protectedIds`: ids already imported in this run (never deleted).
/// * `takenTitles`: running set of occupied titles (existing titles + titles
///   claimed by earlier sessions).
/// * `newIdToken`: host UUID text; a renamed copy becomes
///   `<source.id>~<newIdToken>`.
/// * `copySuffix` / `copySuffixN`: localized copy suffixes;
///   `copySuffixN` carries `%1$d` (or `%d`).
///
/// Response JSON:
/// `{action, targetId, title, delete, remap, titlesAdded, code, message}`.
///
/// * `action`: `SKIP` | `INSERT` | `REPLACE` | `RENAME` | `SYNC_APPLY` |
///   `REJECT`.
/// * `delete`: `null` or
///   `{id, draft:"clear"|"keep", favorites:"detach"|"keep",
///   attachmentRefs:"clear"|"keep", compactionCheckpoint:"delete"|"keep"}`.
///   `REPLACE` clears the draft, detaches favorites, deletes the compaction
///   checkpoint and keeps attachment refs; `SYNC_APPLY` keeps draft and
///   favorites, clears attachment refs and deletes the checkpoint.
/// * `remap`: `null` or `{prefix:"<targetId>#", compactions:[{id,
///   throughMessageId}]}` for `RENAME`; streamed message ids rewrite to
///   `prefix + old` (blank stays blank), summary ids/boundaries are already
///   remapped.
/// * `titlesAdded`: titles to add to the host's running `takenTitles` (final
///   title only; empty for `SKIP` / `REJECT`).
/// * `code` / `message`: set only for `REJECT`:
///   `DUPLICATE_SOURCE_ID` → `Duplicate source conversation id: <id>` (old
///   `check(...)` failure) or `TITLE_EXHAUSTED` →
///   `backupUniqueCopyTitle returned null` (old `error(...)`).
///
/// Returns `None` for malformed JSON, missing required fields, wrong field
/// types or an unknown mode. A valid request always produces a plan, including
/// `REJECT`.
#[uniffi::export]
pub fn plan_session_import(request_json: String) -> Option<String> {
    rules::plan_session_import(&request_json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn run(request: Value) -> Value {
        let raw = plan_session_import(request.to_string())
            .unwrap_or_else(|| panic!("planSessionImport returned null for {request}"));
        serde_json::from_str(&raw).unwrap()
    }

    fn request(mode: &str, id: &str, title: &str) -> Value {
        json!({
            "mode": mode,
            "source": {"id": id, "title": title},
            "existingId": null,
            "titleClashId": null,
            "protectedIds": [],
            "takenTitles": [],
            "newIdToken": "1720000000000-uuid",
            "copySuffix": "（副本）",
            "copySuffixN": "（副本 %1$d）",
        })
    }

    #[test]
    fn ffi_surface_locks_actions_and_wire_fields() {
        // MERGE: existing id → SKIP with empty titlesAdded.
        let mut merge = request("MERGE", "c1", "标题");
        merge["existingId"] = json!("c1");
        assert_eq!(
            run(merge),
            json!({
                "action": "SKIP", "targetId": "c1", "title": "标题",
                "delete": null, "remap": null, "titlesAdded": [],
                "code": null, "message": null,
            })
        );

        // REPLACE_SAME by title: delete cleanup keeps attachment refs.
        let mut replace = request("REPLACE_SAME", "c1", "标题");
        replace["titleClashId"] = json!("local-same-title");
        let replace = run(replace);
        assert_eq!(replace["action"], json!("REPLACE"));
        assert_eq!(replace["delete"]["id"], json!("local-same-title"));
        assert_eq!(
            replace["delete"],
            json!({
                "id": "local-same-title", "draft": "clear", "favorites": "detach",
                "attachmentRefs": "keep", "compactionCheckpoint": "delete",
            })
        );
        assert_eq!(replace["remap"], Value::Null);
        assert_eq!(replace["titlesAdded"], json!(["标题"]));

        // REPLACE_SAME duplicate source id → REJECT carrying the old message.
        let mut duplicate = request("REPLACE_SAME", "c1", "标题");
        duplicate["protectedIds"] = json!(["c1"]);
        let duplicate = run(duplicate);
        assert_eq!(duplicate["action"], json!("REJECT"));
        assert_eq!(duplicate["code"], json!("DUPLICATE_SOURCE_ID"));
        assert_eq!(
            duplicate["message"],
            json!("Duplicate source conversation id: c1")
        );
        assert_eq!(duplicate["delete"], Value::Null);
        assert_eq!(duplicate["titlesAdded"], json!([]));

        // RENAME: fresh id, numbered title, remap prefix + compaction refs.
        let mut rename = request("RENAME", "old", "标题");
        rename["takenTitles"] = json!(["标题", "标题（副本）"]);
        rename["source"]["compactions"] =
            json!([{"id": "old-cmp", "throughMessageId": "old-a1"}]);
        let rename = run(rename);
        assert_eq!(
            rename,
            json!({
                "action": "RENAME",
                "targetId": "old~1720000000000-uuid",
                "title": "标题（副本 2）",
                "delete": null,
                "remap": {
                    "prefix": "old~1720000000000-uuid#",
                    "compactions": [{
                        "id": "old~1720000000000-uuid#old-cmp",
                        "throughMessageId": "old~1720000000000-uuid#old-a1",
                    }],
                },
                "titlesAdded": ["标题（副本 2）"],
                "code": null,
                "message": null,
            })
        );

        // SYNC_APPLY: in-place replace keeps draft/favorites, clears refs.
        let mut sync = request("SYNC_APPLY", "c1", "标题");
        sync["existingId"] = json!("c1");
        let sync = run(sync);
        assert_eq!(sync["action"], json!("SYNC_APPLY"));
        assert_eq!(sync["targetId"], json!("c1"));
        assert_eq!(
            sync["delete"],
            json!({
                "id": "c1", "draft": "keep", "favorites": "keep",
                "attachmentRefs": "clear", "compactionCheckpoint": "delete",
            })
        );
        assert_eq!(sync["remap"], Value::Null);

        // SYNC_APPLY never treats an equal title with another id as the same
        // conversation.
        let mut sync_sibling = request("SYNC_APPLY", "remote", "标题");
        sync_sibling["titleClashId"] = json!("local-same-title");
        let sync_sibling = run(sync_sibling);
        assert_eq!(sync_sibling["action"], json!("INSERT"));
        assert_eq!(sync_sibling["delete"], Value::Null);
    }

    #[test]
    fn ffi_surface_reports_rename_exhaustion_and_malformed_input() {
        let mut exhausted = request("RENAME", "c1", "标题");
        exhausted["takenTitles"] = json!(["标题"]);
        exhausted["copySuffix"] = json!("");
        exhausted["copySuffixN"] = json!("");
        let exhausted = run(exhausted);
        assert_eq!(exhausted["action"], json!("REJECT"));
        assert_eq!(exhausted["code"], json!("TITLE_EXHAUSTED"));
        assert_eq!(
            exhausted["message"],
            json!("backupUniqueCopyTitle returned null")
        );

        assert_eq!(plan_session_import("not json".to_string()), None);
        assert_eq!(plan_session_import("{}".to_string()), None);
        let mut unknown = request("MERGE", "c1", "标题");
        unknown["mode"] = json!("OVERWRITE");
        assert_eq!(plan_session_import(unknown.to_string()), None);
        let mut wrong_type = request("MERGE", "c1", "标题");
        wrong_type["takenTitles"] = json!("not-an-array");
        assert_eq!(plan_session_import(wrong_type.to_string()), None);
    }
}
