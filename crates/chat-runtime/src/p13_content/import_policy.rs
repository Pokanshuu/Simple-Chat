//! Backup import conflict / merge policy (P1-3).
//!
//! The old Kotlin `ChatRepositoryImportSessions.prepareConversation` mixed pure
//! decisions (skip / replace / rename / sync-apply, copy-title numbering, fresh
//! id / remap rules, which draft / favorite / attachment-ref / checkpoint rows
//! must be cleaned up) with Room queries and writes. This module owns every one
//! of those decisions as one pure JSON plan:
//!
//! * `MERGE`: an existing conversation with the same id is skipped; otherwise
//!   insert (titles never matter for merge).
//! * `REPLACE_SAME`: a previously imported id from this run is rejected
//!   (`REJECT` / `DUPLICATE_SOURCE_ID`); otherwise the conversation whose id
//!   matches, else the earliest-created local conversation with the same title
//!   (when not protected), is deleted first with the
//!   `draft=clear / favorites=detach / attachmentRefs=keep /
//!   compactionCheckpoint=delete` cleanup, then the source is inserted.
//! * `RENAME`: when the title is already taken or the id exists, the imported
//!   copy gets a fresh id `<source.id>~<newIdToken>` and the first free title
//!   candidate (`title`, `title+suffix`, `title+suffixN(2)`, …); the returned
//!   `remap.prefix` re-keys streamed message ids and `remap.compactions`
//!   re-keys summary ids / boundaries, so nothing overwrites or crosses over.
//! * `SYNC_APPLY`: only an existing conversation with the same id is replaced
//!   in place. Its draft and favorites stay (message ids are unchanged) while
//!   attachment refs and the compaction checkpoint are cleared. Equal titles
//!   with different ids are never treated as the same conversation.
//!
//! The host (Kotlin/Swift) owns the DB facts and IO: it passes the live
//! `findExistingId(source.id)` / `findIdByTitle(source.title)` results, the
//! ids imported earlier in this run (`protectedIds`), the running title set
//! (`takenTitles`: existing titles + titles claimed by earlier sessions), a
//! host UUID (`newIdToken`) and the localized copy suffixes; it then executes
//! the returned delete/write plan and applies `remap` when streaming rows.
//!
//! `takenTitles` is a *set* that never shrinks in the old flow: the
//! `titles.remove(title)` before a replace is immediately followed by
//! `titles += title`. `titlesAdded` therefore carries the titles the host must
//! add after each non-skipped plan. The old `protectedIds` guard for
//! `REPLACE_SAME` runs before any deletion and only depends on `source.id`.
//!
//! Behaviour details that are easy to get wrong and are locked by tests:
//! title comparison is exact (no trim / case folding); empty and whitespace
//! titles are handled literally; trashed conversations (`deletedAt`) still
//! count because `allTitles` / `findExistingId` / `findIdByTitle` do not filter
//! them; `REPLACE_SAME` does not clear attachment refs (preserving the old
//! `deleteConversationRecords` behaviour) while `SYNC_APPLY` does.

use serde::{Deserialize, Serialize};

use crate::p13_content::backup_import::{self, FreshCompactionRef};

/// The four import modes, serialized as the Kotlin enum names.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ImportMode {
    Merge,
    ReplaceSame,
    Rename,
    SyncApply,
}

/// What the host should do for one imported conversation.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ImportAction {
    /// Already present under `MERGE`: write nothing, keep the local row.
    Skip,
    /// Write the source conversation (optionally after deleting `delete`).
    Insert,
    /// `REPLACE_SAME`: delete `delete.id`, then write `targetId`.
    Replace,
    /// `RENAME`: write under fresh `targetId` / `title`, apply `remap`.
    Rename,
    /// `SYNC_APPLY`: delete `delete.id`, then write it again in place.
    SyncApply,
    /// Refuse this conversation (`code` / `message`); the host turns it into
    /// the old `IllegalStateException` so the session is recorded as failed.
    Reject,
}

/// One cleanup decision for the conversation being deleted. Values are
/// explicit strings so the plan is readable across languages and the host
/// only executes the branch it was told to.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Cleanup {
    /// Delete the draft rows (`drafts.clearAll`).
    Clear,
    /// Detach favorites (`favorites.detachConversations`): messageId → NULL.
    Detach,
    /// Delete the compaction checkpoint file/metadata.
    Delete,
    /// Leave the rows untouched.
    Keep,
}

/// Which existing conversation to delete and what to do with its satellite
/// records before inserting the imported one. `None` when nothing is deleted.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeletePlan {
    pub id: String,
    pub draft: Cleanup,
    pub favorites: Cleanup,
    pub attachment_refs: Cleanup,
    pub compaction_checkpoint: Cleanup,
}

/// Id remap for a renamed copy. `prefix` is `<targetId>#`: streamed message
/// ids rewrite as `prefix + old` (blank stays blank, see
/// [`backup_import::remap_prefix`]); `compactions` carries the already
/// remapped summary id / boundary pairs (`<targetId>#<old>`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemapPlan {
    pub prefix: String,
    pub compactions: Vec<FreshCompactionRef>,
}

/// Result of planning one imported conversation. All fields are always
/// present on the wire (`null` when not applicable) so the host contract does
/// not depend on optional-key behaviour.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportPlan {
    pub action: ImportAction,
    /// Conversation id to write (the fresh id for `RENAME`).
    pub target_id: String,
    /// Title to write (the copy title for `RENAME`).
    pub title: String,
    pub delete: Option<DeletePlan>,
    pub remap: Option<RemapPlan>,
    /// Titles the host adds to its running `takenTitles` set (at most one:
    /// the final title; empty for `SKIP` / `REJECT`).
    pub titles_added: Vec<String>,
    /// Machine-readable rejection code (`DUPLICATE_SOURCE_ID` /
    /// `TITLE_EXHAUSTED`); `null` unless `action == REJECT`.
    pub code: Option<String>,
    /// Human/diagnostic message matching the old thrown exception text;
    /// `null` unless `action == REJECT`.
    pub message: Option<String>,
}

fn field_contains(values: &[String], value: &str) -> bool {
    values.iter().any(|item| item == value)
}

/// Host-owned input for one conversation. Every field is a pure value; no
/// clock, random, locale or DB access happens in Rust.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlanRequest {
    pub mode: ImportMode,
    pub source: PlanSource,
    /// Live `conversations.findExistingId(source.id)` result (includes rows
    /// in the trash); `null` when absent.
    #[serde(default)]
    pub existing_id: Option<String>,
    /// Live `conversations.findIdByTitle(source.title)` result (earliest
    /// `createdAt` first, includes rows in the trash); only used by
    /// `REPLACE_SAME` when the id does not clash.
    #[serde(default)]
    pub title_clash_id: Option<String>,
    /// Conversation ids already written by this import run; they must never be
    /// deleted by a later session.
    #[serde(default)]
    pub protected_ids: Vec<String>,
    /// Running set of occupied titles: local titles at run start plus every
    /// title claimed by earlier sessions (`existingTitles ∪ titlesAdded`).
    #[serde(default)]
    pub taken_titles: Vec<String>,
    /// Host-generated UUID text (no random in Rust). Appended to
    /// `source.id` with `~` only when `RENAME` applies.
    pub new_id_token: String,
    /// Localized copy suffix, e.g. `（副本）` / `(copy)`.
    pub copy_suffix: String,
    /// Localized numbered copy suffix template with `%1$d` / `%d`, e.g.
    /// `（副本 %1$d）` / `(copy %1$d)`.
    pub copy_suffix_n: String,
}

/// Source conversation header (messages are streamed separately; only the
/// summary refs are needed for id remapping).
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlanSource {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub compactions: Vec<FreshCompactionRef>,
}

/// Render a localized numbered suffix template: `%1$d` first, then `%d`
/// (same replacement order as the conversation-fork planner).
fn format_suffix_number(template: &str, number: usize) -> String {
    let number = number.to_string();
    template
        .replace("%1$d", &number)
        .replace("%d", &number)
}

/// Copy-title selection for import. Order and bound mirror the old Kotlin
/// candidate list exactly: `title`, `title + suffix`, then
/// `title + suffixN(n)` for `n = 2 ..= taken.len() + 2`. The title is NOT
/// stripped or trimmed (unlike conversation fork) — only exact matches count.
fn unique_copy_title(
    title: &str,
    taken: &[String],
    suffix: &str,
    suffix_n: &str,
) -> Option<String> {
    let mut candidates = Vec::with_capacity(taken.len() + 3);
    candidates.push(title.to_string());
    candidates.push(format!("{title}{suffix}"));
    for number in 2..=taken.len() + 2 {
        candidates.push(format!("{title}{}", format_suffix_number(suffix_n, number)));
    }
    candidates
        .into_iter()
        .find(|candidate| !field_contains(taken, candidate))
}

impl ImportPlan {
    fn insert(id: &str, title: &str) -> Self {
        ImportPlan {
            action: ImportAction::Insert,
            target_id: id.to_string(),
            title: title.to_string(),
            delete: None,
            remap: None,
            titles_added: vec![title.to_string()],
            code: None,
            message: None,
        }
    }

    fn skip(id: &str, title: &str) -> Self {
        ImportPlan {
            action: ImportAction::Skip,
            target_id: id.to_string(),
            title: title.to_string(),
            delete: None,
            remap: None,
            titles_added: Vec::new(),
            code: None,
            message: None,
        }
    }

    fn reject(id: &str, title: &str, code: &str, message: String) -> Self {
        ImportPlan {
            action: ImportAction::Reject,
            target_id: id.to_string(),
            title: title.to_string(),
            delete: None,
            remap: None,
            titles_added: Vec::new(),
            code: Some(code.to_string()),
            message: Some(message),
        }
    }

    /// `REPLACE_SAME` old-row cleanup: same as the old
    /// `deleteConversationRecords` — clear the draft, detach favorites, delete
    /// the compaction checkpoint; attachment refs are intentionally kept
    /// (the old path did not clear them).
    fn replace(id: &str, title: &str, delete_id: &str) -> Self {
        ImportPlan {
            action: ImportAction::Replace,
            target_id: id.to_string(),
            title: title.to_string(),
            delete: Some(DeletePlan {
                id: delete_id.to_string(),
                draft: Cleanup::Clear,
                favorites: Cleanup::Detach,
                attachment_refs: Cleanup::Keep,
                compaction_checkpoint: Cleanup::Delete,
            }),
            remap: None,
            titles_added: vec![title.to_string()],
            code: None,
            message: None,
        }
    }

    /// `SYNC_APPLY` in-place replacement: keep the draft and favorites (message
    /// ids do not change, so favorite pointers stay valid), clear attachment
    /// refs and the compaction checkpoint.
    fn sync_apply(id: &str, title: &str, delete_id: &str) -> Self {
        ImportPlan {
            action: ImportAction::SyncApply,
            target_id: id.to_string(),
            title: title.to_string(),
            delete: Some(DeletePlan {
                id: delete_id.to_string(),
                draft: Cleanup::Keep,
                favorites: Cleanup::Keep,
                attachment_refs: Cleanup::Clear,
                compaction_checkpoint: Cleanup::Delete,
            }),
            remap: None,
            titles_added: vec![title.to_string()],
            code: None,
            message: None,
        }
    }

    fn rename(
        id: &str,
        title: &str,
        new_id: String,
        new_title: String,
        compactions: &[FreshCompactionRef],
    ) -> Self {
        let prefix = backup_import::remap_prefix(&new_id);
        ImportPlan {
            action: ImportAction::Rename,
            target_id: new_id.clone(),
            title: new_title.clone(),
            delete: None,
            remap: Some(RemapPlan {
                prefix,
                compactions: backup_import::fresh_compaction_refs(&new_id, compactions),
            }),
            titles_added: vec![new_title],
            code: None,
            message: None,
        }
    }
}

/// Decide what to do with one imported conversation.
///
/// Precedence mirrors the old Kotlin exactly:
/// * `REPLACE_SAME` rejects `source.id ∈ protectedIds` before looking at any
///   clash; the delete target is `existingId` first, then `titleClashId`.
/// * `RENAME` clashes on `title ∈ takenTitles` OR `existingId.is_some()`.
/// * `SYNC_APPLY` only looks at `existingId`; a same-title row with another id
///   is never touched.
pub fn plan(request: &PlanRequest) -> ImportPlan {
    let id = request.source.id.as_str();
    let title = request.source.title.as_str();
    let protected = |value: &str| field_contains(&request.protected_ids, value);

    match request.mode {
        ImportMode::Merge => {
            if request.existing_id.is_some() {
                ImportPlan::skip(id, title)
            } else {
                ImportPlan::insert(id, title)
            }
        }
        ImportMode::ReplaceSame => {
            if protected(id) {
                return ImportPlan::reject(
                    id,
                    title,
                    "DUPLICATE_SOURCE_ID",
                    format!("Duplicate source conversation id: {id}"),
                );
            }
            let clash = request
                .existing_id
                .as_deref()
                .or(request.title_clash_id.as_deref());
            match clash {
                Some(clash_id) if !protected(clash_id) => {
                    ImportPlan::replace(id, title, clash_id)
                }
                // No clash, or the same-title row is protected (e.g. imported
                // earlier in this run): insert without deleting anything.
                _ => ImportPlan::insert(id, title),
            }
        }
        ImportMode::Rename => {
            let clash =
                field_contains(&request.taken_titles, title) || request.existing_id.is_some();
            if !clash {
                return ImportPlan::insert(id, title);
            }
            let Some(new_title) = unique_copy_title(
                title,
                &request.taken_titles,
                &request.copy_suffix,
                &request.copy_suffix_n,
            ) else {
                // Old `uniqueCopyTitle` threw from `error(...)` when the FFI
                // returned null; the host turns this REJECT back into
                // `IllegalStateException` with the same message.
                return ImportPlan::reject(
                    id,
                    title,
                    "TITLE_EXHAUSTED",
                    "backupUniqueCopyTitle returned null".to_string(),
                );
            };
            let new_id = format!("{id}~{}", request.new_id_token);
            ImportPlan::rename(id, title, new_id, new_title, &request.source.compactions)
        }
        ImportMode::SyncApply => match request.existing_id.as_deref() {
            Some(existing) if !protected(existing) => ImportPlan::sync_apply(id, title, existing),
            // No local row, or it was imported earlier in this run: upsert
            // without deleting/cleaning anything (old behaviour).
            _ => ImportPlan::insert(id, title),
        },
    }
}

/// JSON facade for the UniFFI export. Malformed JSON, missing required fields
/// or an unknown mode returns `None`; valid requests always produce a plan
/// (including `REJECT` plans).
pub fn plan_session_import(request_json: &str) -> Option<String> {
    let request: PlanRequest = serde_json::from_str(request_json).ok()?;
    serde_json::to_string(&plan(&request)).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    const TOKEN: &str = "1720000000000-aaaa-bbbb";
    const ZH_SUFFIX: &str = "（副本）";
    const ZH_SUFFIX_N: &str = "（副本 %1$d）";

    fn raw_request(mode: &str, id: &str, title: &str) -> Value {
        json!({
            "mode": mode,
            "source": {"id": id, "title": title},
            "existingId": null,
            "titleClashId": null,
            "protectedIds": [],
            "takenTitles": [],
            "newIdToken": TOKEN,
            "copySuffix": ZH_SUFFIX,
            "copySuffixN": ZH_SUFFIX_N,
        })
    }

    fn plan_with(mode: &str, id: &str, title: &str, edit: impl FnOnce(&mut Value)) -> Value {
        let mut request = raw_request(mode, id, title);
        edit(&mut request);
        let raw = plan_session_import(&request.to_string())
            .unwrap_or_else(|| panic!("plan returned None for {request}"));
        serde_json::from_str(&raw).unwrap()
    }

    fn plan_ok(request: Value) -> Value {
        let raw = plan_session_import(&request.to_string())
            .unwrap_or_else(|| panic!("plan returned None for {request}"));
        serde_json::from_str(&raw).unwrap()
    }

    fn assert_action(plan: &Value, action: &str) {
        assert_eq!(plan["action"], json!(action), "plan: {plan}");
    }

    fn delete_plan(id: &str, draft: &str, favorites: &str, attachment_refs: &str, checkpoint: &str) -> Value {
        json!({
            "id": id,
            "draft": draft,
            "favorites": favorites,
            "attachmentRefs": attachment_refs,
            "compactionCheckpoint": checkpoint,
        })
    }

    // ── MERGE ────────────────────────────────────────────────────────────

    #[test]
    fn merge_skips_existing_ids_and_inserts_everything_else() {
        // Existing id (also when the row is in the trash: the host passes it
        // because `findExistingId` does not filter `deletedAt`).
        let skipped = plan_with("MERGE", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
        });
        assert_eq!(
            skipped,
            json!({
                "action": "SKIP",
                "targetId": "c1",
                "title": "标题",
                "delete": null,
                "remap": null,
                "titlesAdded": [],
                "code": null,
                "message": null,
            })
        );

        // A duplicate source id later in the same run is skipped too.
        let repeated = plan_with("MERGE", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["protectedIds"] = json!(["c1"]);
            request["takenTitles"] = json!(["标题"]);
        });
        assert_action(&repeated, "SKIP");
        assert_eq!(repeated["titlesAdded"], json!([]));

        // MERGE ignores title clashes entirely: same title with a new id is
        // inserted next to the local row.
        let inserted = plan_with("MERGE", "c2", "标题", |request| {
            request["titleClashId"] = json!("c1");
            request["takenTitles"] = json!(["标题"]);
        });
        assert_eq!(inserted["action"], json!("INSERT"));
        assert_eq!(inserted["targetId"], json!("c2"));
        assert_eq!(inserted["title"], json!("标题"));
        assert_eq!(inserted["delete"], Value::Null);
        assert_eq!(inserted["remap"], Value::Null);
        assert_eq!(inserted["titlesAdded"], json!(["标题"]));
    }

    // ── REPLACE_SAME ─────────────────────────────────────────────────────

    #[test]
    fn replace_same_deletes_by_id_first_then_by_title_with_replace_cleanup() {
        // No clash at all → plain insert.
        let fresh = plan_with("REPLACE_SAME", "c1", "标题", |_| {});
        assert_eq!(fresh["action"], json!("INSERT"));
        assert_eq!(fresh["delete"], Value::Null);
        assert_eq!(fresh["titlesAdded"], json!(["标题"]));

        // Id clash wins and deletes by id.
        let by_id = plan_with("REPLACE_SAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
        });
        assert_action(&by_id, "REPLACE");
        assert_eq!(by_id["targetId"], json!("c1"));
        assert_eq!(by_id["title"], json!("标题"));
        assert_eq!(by_id["remap"], Value::Null);
        assert_eq!(
            by_id["delete"],
            delete_plan("c1", "clear", "detach", "keep", "delete")
        );
        assert_eq!(by_id["titlesAdded"], json!(["标题"]));

        // No id clash: the earliest-created same-title row decides the delete
        // target (host-provided `findIdByTitle` fact).
        let by_title = plan_with("REPLACE_SAME", "c2", "标题", |request| {
            request["titleClashId"] = json!("local-title-owner");
        });
        assert_action(&by_title, "REPLACE");
        assert_eq!(by_title["targetId"], json!("c2"));
        assert_eq!(
            by_title["delete"],
            delete_plan("local-title-owner", "clear", "detach", "keep", "delete")
        );

        // Id clash takes precedence over a title clash (even when the
        // same-title row is protected).
        let both = plan_with("REPLACE_SAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["titleClashId"] = json!("other-title-owner");
        });
        assert_action(&both, "REPLACE");
        assert_eq!(both["delete"]["id"], json!("c1"));
        let both_protected_title = plan_with("REPLACE_SAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["titleClashId"] = json!("protected-other");
            request["protectedIds"] = json!(["protected-other"]);
        });
        assert_action(&both_protected_title, "REPLACE");
        assert_eq!(both_protected_title["delete"]["id"], json!("c1"));

        // A trashed row with the same title is still found by `findIdByTitle`
        // and replaced; the plan has no "trash" special case.
        let trashed = plan_with("REPLACE_SAME", "c3", "旧标题", |request| {
            request["titleClashId"] = json!("trashed-row");
        });
        assert_action(&trashed, "REPLACE");
        assert_eq!(trashed["delete"]["id"], json!("trashed-row"));
    }

    #[test]
    fn replace_same_protects_previous_imports_and_rejects_duplicate_source_ids() {
        // A same-title row imported earlier in this run is protected: insert
        // the new conversation without deleting it (old behaviour).
        let protected_title = plan_with("REPLACE_SAME", "c2", "标题", |request| {
            request["titleClashId"] = json!("c1");
            request["protectedIds"] = json!(["c1"]);
        });
        assert_eq!(protected_title["action"], json!("INSERT"));
        assert_eq!(protected_title["delete"], Value::Null);
        assert_eq!(protected_title["titlesAdded"], json!(["标题"]));

        // Same source id imported earlier in this run → old `check(...)`
        // failure before any deletion; targetId/title are still echoed.
        let rejected = plan_with("REPLACE_SAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["protectedIds"] = json!(["c1"]);
            request["takenTitles"] = json!(["标题"]);
        });
        assert_eq!(
            rejected,
            json!({
                "action": "REJECT",
                "targetId": "c1",
                "title": "标题",
                "delete": null,
                "remap": null,
                "titlesAdded": [],
                "code": "DUPLICATE_SOURCE_ID",
                "message": "Duplicate source conversation id: c1",
            })
        );

        // The guard runs before looking at `existingId`: even when the host
        // could not find the id, a protected source id is rejected.
        let rejected_without_row = plan_with("REPLACE_SAME", "c1", "标题", |request| {
            request["protectedIds"] = json!(["c1"]);
        });
        assert_eq!(rejected_without_row["action"], json!("REJECT"));
        assert_eq!(rejected_without_row["code"], json!("DUPLICATE_SOURCE_ID"));
    }

    #[test]
    fn replace_same_handles_empty_and_blank_titles_without_trimming() {
        // Empty title with an existing empty-title row → that row is the
        // title clash and gets replaced.
        let empty = plan_with("REPLACE_SAME", "c1", "", |request| {
            request["titleClashId"] = json!("empty-owner");
        });
        assert_action(&empty, "REPLACE");
        assert_eq!(empty["title"], json!(""));
        assert_eq!(empty["delete"]["id"], json!("empty-owner"));

        // Whitespace is a real title, not a blank sentinel: "  " collides
        // only with "  ", never with "" or " ".
        let blank = plan_with("REPLACE_SAME", "c1", "  ", |request| {
            request["titleClashId"] = json!("two-space-owner");
        });
        assert_action(&blank, "REPLACE");
        assert_eq!(blank["title"], json!("  "));
        assert_eq!(blank["delete"]["id"], json!("two-space-owner"));

        // No clash for the exact title → insert verbatim.
        let verbatim = plan_with("REPLACE_SAME", "c1", "  ", |_| {});
        assert_eq!(verbatim["action"], json!("INSERT"));
        assert_eq!(verbatim["title"], json!("  "));
    }

    // ── RENAME ───────────────────────────────────────────────────────────

    #[test]
    fn rename_leaves_free_titles_alone_and_only_rekeys_on_clash() {
        // Nothing clashes: plain insert under the source identity.
        let free = plan_with("RENAME", "c1", "标题", |_| {});
        assert_eq!(
            free,
            json!({
                "action": "INSERT",
                "targetId": "c1",
                "title": "标题",
                "delete": null,
                "remap": null,
                "titlesAdded": ["标题"],
                "code": null,
                "message": null,
            })
        );

        // Title taken → new id + copy title; no local row is deleted.
        let title_clash = plan_with("RENAME", "c1", "标题", |request| {
            request["takenTitles"] = json!(["标题"]);
        });
        assert_eq!(title_clash["action"], json!("RENAME"));
        assert_eq!(title_clash["targetId"], json!(format!("c1~{TOKEN}")));
        assert_eq!(title_clash["title"], json!("标题（副本）"));
        assert_eq!(title_clash["delete"], Value::Null);
        assert_eq!(title_clash["titlesAdded"], json!(["标题（副本）"]));
        assert_eq!(
            title_clash["remap"],
            json!({"prefix": format!("c1~{TOKEN}#"), "compactions": []})
        );

        // Only the id clashes: the title is free, so it stays as-is while the
        // copy gets a fresh id.
        let id_clash = plan_with("RENAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
        });
        assert_action(&id_clash, "RENAME");
        assert_eq!(id_clash["targetId"], json!(format!("c1~{TOKEN}")));
        assert_eq!(id_clash["title"], json!("标题"));
        assert_eq!(id_clash["titlesAdded"], json!(["标题"]));
        assert_eq!(
            id_clash["remap"]["prefix"],
            json!(format!("c1~{TOKEN}#"))
        );

        // A protected id never stops RENAME from re-keying (it only protects
        // against deletion).
        let protected_clash = plan_with("RENAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["protectedIds"] = json!(["c1"]);
        });
        assert_action(&protected_clash, "RENAME");
        assert_eq!(protected_clash["targetId"], json!(format!("c1~{TOKEN}")));
    }

    #[test]
    fn rename_numbers_copy_titles_and_skips_taken_numbers() {
        let one = plan_with("RENAME", "c1", "周末计划", |request| {
            request["takenTitles"] = json!(["周末计划"]);
        });
        assert_eq!(one["title"], json!("周末计划（副本）"));

        let two = plan_with("RENAME", "c1", "周末计划", |request| {
            request["takenTitles"] = json!(["周末计划", "周末计划（副本）"]);
        });
        assert_eq!(two["title"], json!("周末计划（副本 2）"));

        let four = plan_with("RENAME", "c1", "a", |request| {
            request["takenTitles"] = json!(["a", "a（副本）", "a（副本 2）", "a（副本 3）"]);
        });
        assert_eq!(four["title"], json!("a（副本 4）"));
        assert_eq!(four["titlesAdded"], json!(["a（副本 4）"]));

        // Taken copy numbers for other titles do not matter while the original
        // title is free: an id-only clash keeps the title as-is.
        let unrelated = plan_with("RENAME", "c1", "周末计划", |request| {
            request["takenTitles"] = json!(["别的", "周末计划（副本 2）"]);
            request["existingId"] = json!("c1");
        });
        assert_action(&unrelated, "RENAME");
        assert_eq!(unrelated["title"], json!("周末计划"));

        // English templates use the same "title+suffix" concatenation with no
        // inserted space (matching conversation_fork_suffix / _n).
        let english = plan_with("RENAME", "c1", "Plan", |request| {
            request["takenTitles"] = json!(["Plan", "Plan(copy)"]);
            request["copySuffix"] = json!("(copy)");
            request["copySuffixN"] = json!("(copy %1$d)");
        });
        assert_eq!(english["title"], json!("Plan(copy 2)"));
    }

    #[test]
    fn rename_numbers_duplicate_source_ids_across_one_import_run() {
        // First pass: no local clash → inserted under the source id/title.
        let first = plan_with("RENAME", "c1", "标题", |_| {});
        assert_action(&first, "INSERT");
        assert_eq!(first["targetId"], json!("c1"));

        // Second pass in the same run: the id now exists and the title was
        // claimed → copy gets fresh id and "（副本）".
        let second = plan_with("RENAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["protectedIds"] = json!(["c1"]);
            request["takenTitles"] = json!(["标题"]);
            request["newIdToken"] = json!("token-2");
        });
        assert_action(&second, "RENAME");
        assert_eq!(second["targetId"], json!("c1~token-2"));
        assert_eq!(second["title"], json!("标题（副本）"));

        // Third pass: running titles now include the first copy → "（副本 2）"
        // and a third fresh id (the host generates a new UUID each time).
        let third = plan_with("RENAME", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["protectedIds"] = json!(["c1", "c1~token-2"]);
            request["takenTitles"] = json!(["标题", "标题（副本）"]);
            request["newIdToken"] = json!("token-3");
        });
        assert_action(&third, "RENAME");
        assert_eq!(third["targetId"], json!("c1~token-3"));
        assert_eq!(third["title"], json!("标题（副本 2）"));

        // Same-backup duplicate when the original title was free: first imports
        // as-is, second clashes on both id and running title.
        let first_free = plan_with("RENAME", "c9", "独有", |_| {});
        assert_action(&first_free, "INSERT");
        let second_free = plan_with("RENAME", "c9", "独有", |request| {
            request["existingId"] = json!("c9");
            request["protectedIds"] = json!(["c9"]);
            request["takenTitles"] = json!(["独有"]);
        });
        assert_action(&second_free, "RENAME");
        assert_eq!(second_free["title"], json!("独有（副本）"));
        assert_eq!(second_free["targetId"], json!(format!("c9~{TOKEN}")));
    }

    #[test]
    fn rename_empty_and_blank_titles_collide_literally() {
        // Empty title already taken → suffix-only copy title.
        let empty_taken = plan_with("RENAME", "c1", "", |request| {
            request["takenTitles"] = json!(["", "别的"]);
        });
        assert_action(&empty_taken, "RENAME");
        assert_eq!(empty_taken["title"], json!("（副本）"));

        // Whitespace is not trimmed: the suffix is appended to "  ".
        let blank_taken = plan_with("RENAME", "c1", "  ", |request| {
            request["takenTitles"] = json!(["", " ", "  "]);
        });
        assert_action(&blank_taken, "RENAME");
        assert_eq!(blank_taken["title"], json!("  （副本）"));

        // An empty title is free when no "" exists — no whitespace fallback.
        let empty_free = plan_with("RENAME", "c1", "", |request| {
            request["takenTitles"] = json!([" ", "别的"]);
        });
        assert_eq!(empty_free["action"], json!("INSERT"));
        assert_eq!(empty_free["title"], json!(""));

        let blank_free = plan_with("RENAME", "c1", " ", |request| {
            request["takenTitles"] = json!(["", "  "]);
        });
        assert_eq!(blank_free["action"], json!("INSERT"));
        assert_eq!(blank_free["title"], json!(" "));
    }

    #[test]
    fn rename_remaps_compaction_ids_and_boundaries_but_keeps_content_input_untouched() {
        let plan = plan_with("RENAME", "old", "标题", |request| {
            request["takenTitles"] = json!(["标题"]);
            request["source"]["compactions"] = json!([
                {"id": "old-cmp", "throughMessageId": "old-a1"},
                {"id": "  ", "throughMessageId": ""},
            ]);
        });
        assert_action(&plan, "RENAME");
        let new_id = format!("old~{TOKEN}");
        assert_eq!(plan["targetId"], json!(new_id));
        assert_eq!(
            plan["remap"],
            json!({
                "prefix": format!("{new_id}#"),
                "compactions": [
                    {"id": format!("{new_id}#old-cmp"), "throughMessageId": format!("{new_id}#old-a1")},
                    {"id": "", "throughMessageId": ""},
                ],
            })
        );
        // The prefix rule and the batch remap rule are the same Rust rule.
        assert_eq!(
            plan["remap"]["prefix"],
            json!(backup_import::remap_prefix(&new_id))
        );
    }

    #[test]
    fn rename_rejects_when_every_copy_candidate_is_taken() {
        // Pathological localized templates (empty suffix) make every candidate
        // equal to the original title; the old helper returned null and Kotlin
        // threw. The plan reports REJECT with the same message instead.
        let rejected = plan_with("RENAME", "c1", "标题", |request| {
            request["takenTitles"] = json!(["标题"]);
            request["copySuffix"] = json!("");
            request["copySuffixN"] = json!("%d");
        });
        // "标题" + "2".. is not taken here, so it still resolves to "标题2":
        // the bound is taken.len()+2 (n = 2..=4) and candidate 2 is free.
        assert_action(&rejected, "RENAME");
        assert_eq!(rejected["title"], json!("标题2"));

        let exhausted = plan_with("RENAME", "c1", "标题", |request| {
            request["takenTitles"] = json!(["标题"]);
            request["copySuffix"] = json!("");
            request["copySuffixN"] = json!("");
        });
        assert_eq!(
            exhausted,
            json!({
                "action": "REJECT",
                "targetId": "c1",
                "title": "标题",
                "delete": null,
                "remap": null,
                "titlesAdded": [],
                "code": "TITLE_EXHAUSTED",
                "message": "backupUniqueCopyTitle returned null",
            })
        );
    }

    // ── SYNC_APPLY ───────────────────────────────────────────────────────

    #[test]
    fn sync_apply_replaces_in_place_and_keeps_draft_and_favorites() {
        let replaced = plan_with("SYNC_APPLY", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["titleClashId"] = json!("same-title-elsewhere");
            request["takenTitles"] = json!(["标题"]);
        });
        assert_eq!(
            replaced,
            json!({
                "action": "SYNC_APPLY",
                "targetId": "c1",
                "title": "标题",
                "delete": delete_plan("c1", "keep", "keep", "clear", "delete"),
                "remap": null,
                "titlesAdded": ["标题"],
                "code": null,
                "message": null,
            })
        );

        // No row with this id: insert. A same-title conversation with another
        // id is NEVER deleted in sync.
        let new_id = plan_with("SYNC_APPLY", "remote-id", "标题", |request| {
            request["titleClashId"] = json!("local-same-title");
            request["takenTitles"] = json!(["标题"]);
        });
        assert_eq!(new_id["action"], json!("INSERT"));
        assert_eq!(new_id["targetId"], json!("remote-id"));
        assert_eq!(new_id["delete"], Value::Null);
        assert_eq!(new_id["remap"], Value::Null);
        assert_eq!(new_id["titlesAdded"], json!(["标题"]));

        // A same-title row that was imported earlier in this run is protected
        // and untouched; the new conversation is still inserted.
        let protected_title = plan_with("SYNC_APPLY", "remote-id", "标题", |request| {
            request["titleClashId"] = json!("c1");
            request["protectedIds"] = json!(["c1"]);
        });
        assert_eq!(protected_title["action"], json!("INSERT"));
        assert_eq!(protected_title["delete"], Value::Null);
    }

    #[test]
    fn sync_apply_duplicate_source_id_in_same_run_upserts_without_cleanup() {
        // Unlike REPLACE_SAME, SYNC_APPLY does not reject a duplicate source
        // id: `existing` is protected, so no delete/cleanup runs and the row
        // write simply overwrites the row imported earlier in this run.
        let repeated = plan_with("SYNC_APPLY", "c1", "标题", |request| {
            request["existingId"] = json!("c1");
            request["protectedIds"] = json!(["c1"]);
            request["takenTitles"] = json!(["标题"]);
        });
        assert_eq!(
            repeated,
            json!({
                "action": "INSERT",
                "targetId": "c1",
                "title": "标题",
                "delete": null,
                "remap": null,
                "titlesAdded": ["标题"],
                "code": null,
                "message": null,
            })
        );
    }

    // ── wire contract / malformed input ─────────────────────────────────

    #[test]
    fn malformed_requests_return_none_and_unknown_values_are_rejected() {
        assert!(plan_session_import("not json").is_none());
        assert!(plan_session_import("{}").is_none());
        assert!(plan_session_import("[]").is_none());

        // Unknown / lowercase mode.
        let mut request = raw_request("MERGE", "c1", "标题");
        request["mode"] = json!("OVERWRITE");
        assert!(plan_session_import(&request.to_string()).is_none());
        request["mode"] = json!("merge");
        assert!(plan_session_import(&request.to_string()).is_none());

        // Missing required fields: source, source.id, source.title, token,
        // suffix templates.
        for field in [
            "source",
            "newIdToken",
            "copySuffix",
            "copySuffixN",
            "mode",
        ] {
            let mut missing = raw_request("RENAME", "c1", "标题");
            missing.as_object_mut().unwrap().remove(field);
            assert!(
                plan_session_import(&missing.to_string()).is_none(),
                "missing {field} must be rejected"
            );
        }
        let mut missing_id = raw_request("MERGE", "c1", "标题");
        missing_id["source"].as_object_mut().unwrap().remove("id");
        assert!(plan_session_import(&missing_id.to_string()).is_none());
        let mut missing_title = raw_request("MERGE", "c1", "标题");
        missing_title["source"].as_object_mut().unwrap().remove("title");
        assert!(plan_session_import(&missing_title.to_string()).is_none());

        // Wrong field types.
        let mut wrong_types = raw_request("MERGE", "c1", "标题");
        wrong_types["source"]["title"] = json!(7);
        assert!(plan_session_import(&wrong_types.to_string()).is_none());
        let mut wrong_ids = raw_request("MERGE", "c1", "标题");
        wrong_ids["protectedIds"] = json!([1]);
        assert!(plan_session_import(&wrong_ids.to_string()).is_none());
    }

    #[test]
    fn optional_fields_may_be_omitted_and_compactions_default_to_empty() {
        // Only the required fields: RENAME with an id clash still works and
        // yields an empty compaction remap list.
        let minimal = json!({
            "mode": "RENAME",
            "source": {"id": "c1", "title": "标题"},
            "existingId": "c1",
            "newIdToken": TOKEN,
            "copySuffix": ZH_SUFFIX,
            "copySuffixN": ZH_SUFFIX_N,
        });
        let plan = plan_ok(minimal);
        assert_action(&plan, "RENAME");
        assert_eq!(plan["remap"]["compactions"], json!([]));
        assert_eq!(plan["title"], json!("标题"));
    }

    #[test]
    fn format_suffix_number_handles_both_placeholder_forms() {
        assert_eq!(format_suffix_number("（副本 %1$d）", 2), "（副本 2）");
        assert_eq!(format_suffix_number("(copy %d)", 12), "(copy 12)");
        assert_eq!(format_suffix_number("(copy)", 2), "(copy)");
    }
}
