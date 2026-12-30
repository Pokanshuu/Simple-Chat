//! UniFFI exports for P1-3 package C (content/archive/image/favorite rules).
//!
//! These 39 exports replace the hand-written JNI entry points that used to live
//! in `android-bridge`. The pure rules live in `chat_runtime::p13_content` and
//! `chat_runtime::api_image`; this module only widens arguments/results into
//! UniFFI types:
//!
//! - JSON facades keep their camelCase wire contracts and their `Option`
//!   results (`None` was the old JNI `null`: malformed JSON, missing required
//!   field, wrong field type or an unknown op).
//! - `token_weight`, `decode_payload` and `render_ranges` replace the old JNI
//!   wrappers over `chat-core` / `chat-net` / `chat-markdown`; `api_image_*`
//!   keeps the runtime `api_image` module that already existed.
//! - The stateful compaction-batch and cross-chat-memory sessions are
//!   [`uniffi::Object`]s guarded by a `Mutex` instead of opaque `i64` handles.
//!   `*_new` returns `None` for an invalid session request (the old handle `0`);
//!   `call` returns `None` for an unknown op, invalid JSON or a freed session;
//!   `free` releases the state and reports whether a live session was released
//!   (the old `*Free` return value), so calls after `free` behave like the old
//!   unknown-handle rejection.
//! - `image_response` returns a typed [`ImageOutcome`] instead of the old
//!   `Array<Any?>` (`["bytes", ByteArray, mime]`, `["url", url, null]`,
//!   `["error", message, null]`).

use std::sync::{Arc, Mutex, MutexGuard};

use chat_runtime::p13_content::{
    backup_import, chatbox_backup, compaction_batch, compaction_plan, conversation_fork,
    cross_chat_memory as cross_chat_memory_rules, decode_payload as decode_payload_rules,
    favorite_content, image_listing, image_request, image_response as image_response_rules,
    message_tree_query, message_trash, preset_reconcile, render_ranges as render_ranges_rules,
    repository_text_rules, token_weight, tree_indices,
};

// ---------------------------------------------------------------------------
// Message tree / trash / fork planning
// ---------------------------------------------------------------------------

/// Compact index query behind the old `treeIndices(metadata, op)` JNI.
///
/// `metadata_json` is the compact `[rows, selected]` JSON array of lightweight
/// message rows. Ops: `0` active path, `1` active path for projection,
/// `2..=4` deletion ids for `CURRENT_KEEP_BRANCHES` / `ALL_VERSIONS` /
/// `CURRENT_AND_DESCENDANTS`. Returns indices into `rows`; malformed input or
/// an unknown op returns `None` (the old JNI `null`).
#[uniffi::export]
pub fn tree_indices(metadata_json: String, op: i32) -> Option<Vec<i32>> {
    tree_indices::indices(&metadata_json, op)
}

/// The old `messageTreeQuery(requestJson)`: one JSON message-tree query
/// (`ancestry`, `siblingCounts`, `siblingCountsOf`, `reachable`, `navigable`,
/// `versionIds`, `descendantIds`, `deletionPlan`, `lastSibling`, `pathTo`,
/// `forkLinks`). Invalid requests / unknown ops return `None`.
#[uniffi::export]
pub fn message_tree_query(request_json: String) -> Option<String> {
    message_tree_query::query(&request_json)
}

/// The old `messageTrashPlanChange(requestJson)`: plan a restore or permanent
/// purge. Invalid requests return `None`.
#[uniffi::export]
pub fn message_trash_plan_change(request_json: String) -> Option<String> {
    message_trash::plan_change(&request_json)
}

/// The old `messageTrashPlanDelete(requestJson)`: trash-scope expansion plus
/// compaction invalidation. Invalid requests / scopes return `None`.
#[uniffi::export]
pub fn message_trash_plan_delete(request_json: String) -> Option<String> {
    message_trash::plan_delete(&request_json)
}

/// The old `conversationForkPlan(requestJson)`: title + fresh parent links for
/// a fork. Invalid requests (including a short `newMessageIds` batch) return
/// `None`.
#[uniffi::export]
pub fn conversation_fork_plan(request_json: String) -> Option<String> {
    conversation_fork::plan(&request_json)
}

// ---------------------------------------------------------------------------
// Compaction plan + batch session
// ---------------------------------------------------------------------------

/// The old `compactionPlan(requestJson)`: `candidates`, `cutIndex`,
/// `summaryReduced`, `classify`, `fittingPrefix` or `messageSegments`.
/// Invalid requests / unknown ops return `None`.
#[uniffi::export]
pub fn compaction_plan(request_json: String) -> Option<String> {
    compaction_plan::plan(&request_json)
}

/// Compaction-batch session state. Replaces `compactionBatchNew/Call/Free`;
/// the generated binding owns the Rust object, and [`CompactionBatch::free`]
/// releases the session state on the old `close()` path.
#[derive(uniffi::Object)]
pub struct CompactionBatch {
    inner: Mutex<Option<compaction_batch::Session>>,
}

impl CompactionBatch {
    fn lock(&self) -> MutexGuard<'_, Option<compaction_batch::Session>> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[uniffi::export]
impl CompactionBatch {
    /// The old `compactionBatchCall(handle, requestJson)`: apply one JSON op
    /// (`snapshot`, `beginLevel`, `nextRequest`, `accept`, `pushSegment`,
    /// `finishChunks`, `fail`, `finishLevel`). Returns `None` for invalid JSON,
    /// an unknown op or an already-freed session.
    pub fn call(&self, request_json: String) -> Option<String> {
        self.lock().as_mut()?.apply_json(&request_json)
    }

    /// The old `compactionBatchFree(handle)` with its bool result: release the
    /// session state. Returns whether a live session was released; calls after
    /// `free` return `None`.
    pub fn free(&self) -> bool {
        self.lock().take().is_some()
    }
}

/// The old `compactionBatchNew(requestJson)`: create a batch session from the
/// checkpoint/context-window/system/budget JSON. Invalid input (including
/// non-positive windows, missing chunk sizes or a negative offset) returns
/// `None`, which was the old handle `0`.
#[uniffi::export]
pub fn compaction_batch_new(request_json: String) -> Option<Arc<CompactionBatch>> {
    compaction_batch::Session::new(&request_json).map(|session| {
        Arc::new(CompactionBatch {
            inner: Mutex::new(Some(session)),
        })
    })
}

// ---------------------------------------------------------------------------
// Cross-chat memory session + tokenizer plan
// ---------------------------------------------------------------------------

/// Cross-chat-memory session state. Replaces `crossChatMemoryNew/Call/Free`;
/// the generated binding owns the Rust object, and [`CrossChatMemory::free`]
/// releases the session state on the old `close()` path.
#[derive(uniffi::Object)]
pub struct CrossChatMemory {
    inner: Mutex<Option<cross_chat_memory_rules::Session>>,
}

impl CrossChatMemory {
    fn lock(&self) -> MutexGuard<'_, Option<cross_chat_memory_rules::Session>> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[uniffi::export]
impl CrossChatMemory {
    /// The old `crossChatMemoryCall(handle, requestJson)`: apply one JSON op
    /// (`plan`, `add`, `finish`). Returns `None` for invalid JSON, an unknown
    /// op, a session that has not passed `plan`, or an already-freed session.
    pub fn call(&self, request_json: String) -> Option<String> {
        self.lock().as_mut()?.apply_json(&request_json)
    }

    /// The old `crossChatMemoryFree(handle)` with its bool result: release the
    /// session state. Returns whether a live session was released; calls after
    /// `free` return `None`.
    pub fn free(&self) -> bool {
        self.lock().take().is_some()
    }
}

/// The old `crossChatMemoryNew(requestJson)`: create a retrieval session from
/// `{"query": ..., "limit": ...}`. Invalid JSON returns `None` (the old
/// handle `0`); missing fields default to an empty query and limit `0`, which
/// the old parser also accepted.
#[uniffi::export]
pub fn cross_chat_memory_new(request_json: String) -> Option<Arc<CrossChatMemory>> {
    cross_chat_memory_rules::Session::new(&request_json).map(|session| {
        Arc::new(CrossChatMemory {
            inner: Mutex::new(Some(session)),
        })
    })
}

/// The old `crossChatMemoryPlan(requestJson)`: the stateless request tokenizer
/// (`{"op":"tokenize","text":...,"filter":[...]}`); returns `{"tokens":[...]}`
/// or `None` for an invalid op / missing `text` / malformed JSON.
#[uniffi::export]
pub fn cross_chat_memory_plan(request_json: String) -> Option<String> {
    cross_chat_memory_rules::plan(&request_json)
}

// ---------------------------------------------------------------------------
// Token weight, SSE payload decoding and markdown render ranges
// ---------------------------------------------------------------------------

/// The old `tokenWeight(text)`: twelfths-of-a-token weight over UTF-16 code
/// units (Kotlin `String.length` semantics; non-BMP characters count as two
/// non-CJK units). Never negative.
#[uniffi::export]
pub fn token_weight(text: String) -> i64 {
    token_weight::weight(&text)
}

/// The old `decodePayload(data)`: decode one OpenAI-compatible SSE `data`
/// payload into the compact JSON array of tagged events. Malformed frames
/// yield `Some("[]")`; `[DONE]` yields the `finished` event.
#[uniffi::export]
pub fn decode_payload(data: String) -> Option<String> {
    decode_payload_rules::decode_payload_json(&data)
}

/// The old `renderRanges(source)`: Markdown block boundaries as UTF-16
/// code-unit `[start, end, ...]` pairs for the host's inline Markdown engine.
/// Empty/blank input yields an empty list.
#[uniffi::export]
pub fn render_ranges(source: String) -> Vec<i32> {
    render_ranges_rules::render_ranges(&source)
}

// ---------------------------------------------------------------------------
// Backup / Chatbox / presets / favorites / repository text rules
// ---------------------------------------------------------------------------

/// The old `backupUniqueCopyTitle(candidatesJson, takenJson)`: first candidate
/// not present in `taken`. Both arguments are JSON string arrays; malformed
/// JSON or no free candidate returns `None`.
#[uniffi::export]
pub fn backup_unique_copy_title(candidates_json: String, taken_json: String) -> Option<String> {
    backup_import::unique_copy_title_json(&candidates_json, &taken_json)
}

/// The old `backupFreshMessageRefs(newId, refsJson)`: remap message ids,
/// parent ids and version groups to `<newId>#<oldId>` (blank stays blank,
/// absent `versionGroup` stays `null`). Invalid JSON returns `None`.
#[uniffi::export]
pub fn backup_fresh_message_refs(new_id: String, refs_json: String) -> Option<String> {
    backup_import::fresh_message_refs_json(&new_id, &refs_json)
}

/// The old `backupFreshCompactionRefs(newId, refsJson)`: remap compaction ids
/// and `throughMessageId` to `<newId>#<oldId>`. Invalid JSON returns `None`.
#[uniffi::export]
pub fn backup_fresh_compaction_refs(new_id: String, refs_json: String) -> Option<String> {
    backup_import::fresh_compaction_refs_json(&new_id, &refs_json)
}

/// The old `chatboxIndexResources(manifestJson)`: `storageKey -> {path, mime}`
/// index of `kind == "image"` resources. Malformed manifests yield `{}`.
#[uniffi::export]
pub fn chatbox_index_resources(manifest_json: String) -> String {
    chatbox_backup::index_resources(&manifest_json)
}

/// The old `chatboxImageKeys(sessionJson)`: unique image storage keys in
/// first-seen order. Malformed sessions yield `[]`.
#[uniffi::export]
pub fn chatbox_image_keys(session_json: String) -> String {
    chatbox_backup::image_keys(&session_json)
}

/// The old `chatboxParseCopilots(manifestJson, now)`: map Chatbox copilots to
/// preset JSON rows. Malformed manifests yield `[]`.
#[uniffi::export]
pub fn chatbox_parse_copilots(manifest_json: String, now: i64) -> String {
    chatbox_backup::parse_copilots(&manifest_json, now)
}

/// The old `chatboxParseSession(sessionJson, now)`: normalize one Chatbox
/// session into its import plan JSON. Invalid JSON / non-object root returns
/// `None`; a valid session with no messages yields an empty message list.
#[uniffi::export]
pub fn chatbox_parse_session(session_json: String, now: i64) -> Option<String> {
    chatbox_backup::parse_session(&session_json, now)
}

/// The old `presetReconcileFingerprint(name, content)`: lowercase SHA-256 hex
/// of `name\ncontent`.
#[uniffi::export]
pub fn preset_reconcile_fingerprint(name: String, content: String) -> String {
    preset_reconcile::preset_reconcile_fingerprint(&name, &content)
}

/// The old `presetReconcilePlan(requestJson)`: built-in preset upserts and
/// retired deletes. Invalid requests / missing `now` return `None`.
#[uniffi::export]
pub fn preset_reconcile_plan(request_json: String) -> Option<String> {
    preset_reconcile::plan_json(&request_json)
}

/// The old `favoritePreview(text)`: whitespace-collapsed, 280-UTF-16-unit
/// preview. Never `None` (the old JNI returned `null` only for a null string).
#[uniffi::export]
pub fn favorite_preview(text: String) -> String {
    favorite_content::preview(&text)
}

/// The old `favoriteNormalizeName(raw)`: trim, reject blank or more than 20
/// UTF-16 units. Returns `None` for an invalid folder name.
#[uniffi::export]
pub fn favorite_normalize_name(raw: String) -> Option<String> {
    favorite_content::normalize_name(&raw)
}

/// The old `favoriteEncodeNames(namesJson)`: canonical JSON of a non-empty
/// string array; empty array, malformed JSON or wrong entries return `None`.
#[uniffi::export]
pub fn favorite_encode_names(names_json: String) -> Option<String> {
    favorite_content::encode_names(&names_json)
}

/// The old `favoriteDecodeNames(raw)`: JSON string array of attachment names;
/// blank / malformed / non-string entries degrade to `[]`.
#[uniffi::export]
pub fn favorite_decode_names(raw: String) -> String {
    favorite_content::decode_names_json(&raw)
}

/// The old `repositoryDraftForStorage(text, maxChars)`: empty text deletes the
/// draft (`None`); otherwise keep at most `max(0, maxChars)` UTF-16 units,
/// never splitting a surrogate pair.
#[uniffi::export]
pub fn repository_draft_for_storage(text: String, max_chars: i32) -> Option<String> {
    repository_text_rules::draft_for_storage(&text, max_chars.max(0) as usize)
}

/// The old `repositoryTitleForStorage(title)`: trimmed title, or `None` when
/// blank.
#[uniffi::export]
pub fn repository_title_for_storage(title: String) -> Option<String> {
    repository_text_rules::title_for_storage(&title)
}

// ---------------------------------------------------------------------------
// API image rules (runtime `api_image`, already migrated)
// ---------------------------------------------------------------------------

/// The old `apiImageExceedsDimensionLimit(width, height)`: non-positive sides,
/// a side over 4096 or more than 30,000,000 pixels (64-bit product).
#[uniffi::export]
pub fn api_image_exceeds_dimension_limit(width: i32, height: i32) -> bool {
    chat_runtime::api_image::exceeds_dimension_limit(width, height)
}

/// The old `apiImageDetect(bytes)`: file-header sniffing; returns the format
/// name (`JPEG`, `PNG`, `GIF`, `WEBP`, `BMP`, `TIFF`, `HEIF`, `AVIF`,
/// `UNKNOWN`).
#[uniffi::export]
pub fn api_image_detect(bytes: Vec<u8>) -> String {
    chat_runtime::api_image::detect(&bytes).name().to_string()
}

/// The old `apiImageMediaTypeOf(bytes, declared)`: MIME from the sniffed
/// content, else the declared value when legal, else `image/jpeg`.
#[uniffi::export]
pub fn api_image_media_type_of(bytes: Vec<u8>, declared: String) -> String {
    chat_runtime::api_image::media_type_of(&bytes, &declared).to_string()
}

/// The old `apiImageLegalMediaType(mime)`: trim + lowercase; only
/// jpeg/png/gif/webp pass, otherwise `image/jpeg`.
#[uniffi::export]
pub fn api_image_legal_media_type(mime: String) -> String {
    chat_runtime::api_image::legal_media_type(&mime).to_string()
}

// ---------------------------------------------------------------------------
// Image generation request / response / model listing
// ---------------------------------------------------------------------------

/// Typed replacement for the old `Array<Any?>` image outcome.
///
/// - `Bytes`: inline image bytes and normalized MIME (`image/png`,
///   `image/jpeg` or `image/webp`); the old `["bytes", ByteArray, mime]`.
/// - `Url`: a URL to download; the old `["url", url, null]`.
/// - `Error`: a user-displayable message; the old `["error", message, null]`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ImageOutcome {
    Bytes { bytes: Vec<u8>, mime: String },
    Url { url: String },
    Error { message: String },
}

impl From<image_response_rules::ImageOutcome> for ImageOutcome {
    fn from(value: image_response_rules::ImageOutcome) -> Self {
        match value {
            image_response_rules::ImageOutcome::Bytes { bytes, mime } => {
                ImageOutcome::Bytes { bytes, mime }
            }
            image_response_rules::ImageOutcome::Url(url) => ImageOutcome::Url { url },
            image_response_rules::ImageOutcome::Error(message) => ImageOutcome::Error { message },
        }
    }
}

/// The old `imageResponse(adapter, body)`: protocol-specific image selection,
/// base64 decoding and MIME normalization. Invalid bodies / unknown adapters
/// yield `ImageOutcome::Error("Invalid image response")`; it is never absent.
#[uniffi::export]
pub fn image_response(adapter: String, body: String) -> ImageOutcome {
    image_response_rules::respond(&adapter, &body).into()
}

/// The old `imageHttpError(body)`: message from a JSON error body; `None`
/// means the caller should use its HTTP-status fallback.
#[uniffi::export]
pub fn image_http_error(body: String) -> Option<String> {
    image_response_rules::http_error_message(&body)
}

/// The old `imageRequestPlan(requestJson)`: protocol endpoint, auth, body
/// template and token replacements. Invalid JSON / unknown kind / invalid
/// Responses base URL return `None`.
#[uniffi::export]
pub fn image_request_plan(request_json: String) -> Option<String> {
    image_request::plan(&request_json)
}

/// The old `imageModelListingPlan(adapter, base)`: model-listing endpoint and
/// auth scheme for an image adapter. Invalid input / base URL returns `None`.
#[uniffi::export]
pub fn image_model_listing_plan(adapter: String, base: String) -> Option<String> {
    image_listing::model_listing_plan(&adapter, &base)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn json_value(raw: &str) -> Value {
        serde_json::from_str(raw).expect("valid JSON")
    }

    fn light_row(id: &str, parent: &str, role: &str, active: bool, variant: i32) -> Value {
        json!({
            "id": id, "parent_id": parent, "role": role, "active": active,
            "visible": true, "trashed_at": null, "variant_index": variant,
            "version_group": null
        })
    }

    #[test]
    fn tree_trash_fork_and_compaction_plans_keep_wire_and_null_semantics() {
        let rows = vec![
            light_row("u1", "", "user", true, 0),
            light_row("a1", "u1", "assistant", true, 0),
            light_row("a1b", "u1", "assistant", false, 1),
            light_row("u2", "a1", "user", true, 0),
        ];
        let metadata = json!([rows, ["a1"]]).to_string();
        assert_eq!(tree_indices(metadata.clone(), 0), Some(vec![0, 1, 3]));
        assert_eq!(tree_indices(metadata.clone(), 1), Some(vec![0, 1, 3]));
        assert_eq!(tree_indices(metadata.clone(), 2), Some(vec![1]));
        assert_eq!(tree_indices(metadata.clone(), 3), Some(vec![1, 2]));
        assert_eq!(tree_indices(metadata.clone(), 4), Some(vec![1, 3]));
        assert_eq!(tree_indices(metadata.clone(), 9), None);
        assert_eq!(tree_indices("not json".to_string(), 0), None);

        // messageTreeQuery: valid ids response, unknown op and bad JSON are None.
        let query = json!({"op": "pathTo", "rows": rows, "messageId": "u2"}).to_string();
        assert_eq!(
            json_value(&message_tree_query(query).expect("tree query"))["ids"],
            json!(["u1", "a1", "u2"])
        );
        assert_eq!(
            message_tree_query(json!({"op": "nope", "rows": rows}).to_string()),
            None
        );
        assert_eq!(message_tree_query("not json".to_string()), None);

        // messageTrashPlanChange: empty operations plan and invalid JSON.
        let empty_change = json!({"rows": [], "operationIds": [], "restore": false}).to_string();
        assert_eq!(
            json_value(&message_trash_plan_change(empty_change).unwrap()),
            json!({"targetIds": [], "deleteIds": [], "activations": []})
        );
        assert_eq!(
            message_trash_plan_change("not json".to_string()),
            None
        );

        // messageTrashPlanDelete: valid scope, unknown scope, invalid JSON.
        // Trash/fork rows use the camelCase `TrashRow` / `ForkRow` wire, unlike
        // the snake_case `MessageLight` rows above.
        let trash_rows = vec![
            json!({"id": "u1", "parentId": "", "role": "user", "active": true, "visible": true, "variantIndex": 0}),
            json!({"id": "a1", "parentId": "u1", "role": "assistant", "active": true, "visible": true, "variantIndex": 0}),
            json!({"id": "a1b", "parentId": "u1", "role": "assistant", "active": false, "visible": true, "variantIndex": 1}),
            json!({"id": "u2", "parentId": "a1", "role": "user", "active": true, "visible": true, "variantIndex": 0}),
        ];
        let delete = json!({
            "rows": trash_rows,
            "selected": ["a1"],
            "scope": "ALL_VERSIONS",
            "compactions": [{"id": "c1", "throughMessageId": "a1"}]
        })
        .to_string();
        assert_eq!(
            json_value(&message_trash_plan_delete(delete).unwrap()),
            json!({"trashIds": ["a1", "a1b"], "compactionIds": ["c1"]})
        );
        assert_eq!(
            message_trash_plan_delete(
                json!({"rows": trash_rows, "selected": ["a1"], "scope": "BOGUS", "compactions": []})
                    .to_string()
            ),
            None
        );
        assert_eq!(message_trash_plan_delete("not json".to_string()), None);

        // conversationForkPlan: valid plan, short id batch and invalid JSON.
        let fork = json!({
            "fromMessageId": "u2",
            "rows": [
                {"id": "u1", "parentId": "", "active": true, "variantIndex": 0},
                {"id": "a1", "parentId": "u1", "active": true, "variantIndex": 0},
                {"id": "u2", "parentId": "a1", "active": true, "variantIndex": 0}
            ],
            "title": "Plan",
            "takenTitles": [],
            "forkSuffix": "（副本）",
            "forkSuffixN": "（副本 %1$d）",
            "newMessageIds": ["n1", "n2", "n3"]
        })
        .to_string();
        assert_eq!(
            json_value(&conversation_fork_plan(fork).unwrap()),
            json!({
                "title": "Plan",
                "links": [
                    {"sourceId": "u1", "id": "n1", "parentId": ""},
                    {"sourceId": "a1", "id": "n2", "parentId": "n1"},
                    {"sourceId": "u2", "id": "n3", "parentId": "n2"}
                ]
            })
        );
        assert_eq!(conversation_fork_plan("not json".to_string()), None);
        assert_eq!(
            conversation_fork_plan(
                json!({"fromMessageId": "u2", "rows": [], "title": "P", "takenTitles": [],
                    "forkSuffix": "x", "forkSuffixN": "y", "newMessageIds": []})
                .to_string()
            ),
            None
        );

        // compactionPlan: cut index, bad op and malformed JSON.
        let cut = json!({
            "op": "cutIndex",
            "rows": [{"id": "m0", "isUser": true, "cost": 1}, {"id": "m1", "cost": 1}],
            "recentTokenBudget": 1000
        })
        .to_string();
        assert_eq!(json_value(&compaction_plan(cut).unwrap())["cut"], json!(0));
        assert_eq!(
            compaction_plan(json!({"op": "nope"}).to_string()),
            None
        );
        assert_eq!(compaction_plan("not json".to_string()), None);
    }

    #[test]
    fn token_payload_and_render_rules_match_the_device_regression() {
        // Android RustFlowRegression values.
        assert_eq!(token_weight("🦀中".to_string()), 14);
        assert_eq!(token_weight("🦀中\u{0000}".to_string()), 17);
        assert_eq!(token_weight(String::new()), 0);

        assert_eq!(
            decode_payload(r#"{"choices":[{"delta":{"content":"hi"}}]}"#.to_string()).as_deref(),
            Some(r#"[{"kind":"text_delta","value":"hi"}]"#)
        );
        assert_eq!(decode_payload("not json".to_string()).as_deref(), Some("[]"));
        assert_eq!(
            decode_payload("[DONE]".to_string()).as_deref(),
            Some(r#"[{"kind":"finished"}]"#)
        );

        assert_eq!(
            render_ranges("🦀中\u{0000}\n\nA".to_string()),
            vec![0, 4, 6, 7]
        );
        assert_eq!(render_ranges(String::new()), Vec::<i32>::new());
    }

    #[test]
    fn backup_chatbox_preset_favorite_and_repository_rules() {
        // Backup title numbering and fresh-id remapping.
        assert_eq!(
            backup_unique_copy_title(
                r#"["周末计划","周末计划（副本）"]"#.to_string(),
                r#"["周末计划"]"#.to_string()
            )
            .as_deref(),
            Some("周末计划（副本）")
        );
        assert_eq!(
            backup_unique_copy_title("not json".to_string(), "[]".to_string()),
            None
        );
        assert_eq!(
            backup_unique_copy_title("[]".to_string(), "[]".to_string()),
            None
        );
        assert_eq!(
            backup_fresh_message_refs(
                "new".to_string(),
                r#"[{"id":"u1","parentId":"","versionGroup":null},{"id":"a1","parentId":"u1","versionGroup":"g"}]"#
                    .to_string()
            )
            .as_deref(),
            Some(r#"[{"id":"new#u1","parentId":"","versionGroup":null},{"id":"new#a1","parentId":"new#u1","versionGroup":"new#g"}]"#)
        );
        assert_eq!(
            backup_fresh_compaction_refs(
                "new".to_string(),
                r#"[{"id":"c","throughMessageId":"a1"}]"#.to_string()
            )
            .as_deref(),
            Some(r#"[{"id":"new#c","throughMessageId":"new#a1"}]"#)
        );
        assert_eq!(
            backup_fresh_compaction_refs("new".to_string(), "not json".to_string()),
            None
        );

        // Chatbox index / image keys / copilots / session plan.
        let manifest = r#"{
            "resources":[{"kind":"image","path":"resources/a.png","mimeType":"image/png",
                          "originalStorageKeys":["k1"]}],
            "data":{"copilots":{"z":{"name":"First","prompt":"P1"},
                                "a":{"id":"a","name":"Second","description":"D2"}}}
        }"#;
        assert_eq!(
            json_value(&chatbox_index_resources(manifest.to_string()))["k1"],
            json!({"path": "resources/a.png", "mime": "image/png"})
        );
        assert_eq!(chatbox_index_resources("not json".to_string()), "{}");
        assert_eq!(
            json_value(&chatbox_image_keys(
                r#"{"messages":[{"contentParts":[{"type":"image","storageKey":"k2"},{"type":"image","storageKey":"k1"},{"type":"image","storageKey":"k2"}]}]}"#
                    .to_string()
            )),
            json!(["k2", "k1"])
        );
        assert_eq!(chatbox_image_keys("not json".to_string()), "[]");
        let presets = json_value(&chatbox_parse_copilots(manifest.to_string(), 42));
        assert_eq!(presets[0]["id"], "chatbox-cb-copilot-0");
        assert_eq!(presets[0]["sortOrder"], 0);
        assert_eq!(presets[0]["createdAt"], 42);
        assert_eq!(presets[1]["id"], "chatbox-a");
        assert_eq!(presets[1]["content"], "D2");
        assert_eq!(presets[1]["sortOrder"], 1);
        assert_eq!(chatbox_parse_copilots("not json".to_string(), 1), "[]");
        assert_eq!(
            json_value(&chatbox_parse_session("{}".to_string(), 7).expect("empty session")),
            json!({
                "id": null, "name": null, "provider": "DEEPSEEK", "model": "",
                "systemPrompt": null, "messages": []
            })
        );
        assert_eq!(
            chatbox_parse_session("not json".to_string(), 7),
            None
        );
        assert_eq!(chatbox_parse_session("[]".to_string(), 7), None);

        // Preset fingerprint / plan.
        assert_eq!(
            preset_reconcile_fingerprint("a".to_string(), "b".to_string()),
            "7e18f737311b2dc3b2f269dd78396b0351f14fb66efa879f768cb23181883c78"
        );
        assert_eq!(
            preset_reconcile_plan(
                r#"{"builtIns":[{"id":"a","name":"N","content":"C"}],"existing":[],"retiredIds":[],"retiredDefaultFingerprints":{},"removedIds":[],"now":10}"#
                    .to_string()
            )
            .as_deref(),
            Some(r#"{"upserts":[{"id":"a","name":"N","content":"C","sortOrder":0,"createdAt":10,"updatedAt":10}],"deletes":[]}"#)
        );
        assert_eq!(preset_reconcile_plan("not json".to_string()), None);
        assert_eq!(preset_reconcile_plan(r#"{"now":"x"}"#.to_string()), None);

        // Favorites preview / name / attachment-name codec.
        assert_eq!(favorite_preview("  a\n\t b  ".to_string()), "a b");
        assert_eq!(favorite_preview(String::new()), "");
        assert_eq!(favorite_normalize_name("  人物设定  ".to_string()).as_deref(), Some("人物设定"));
        assert_eq!(favorite_normalize_name("   ".to_string()), None);
        assert_eq!(favorite_normalize_name("x".repeat(20)), Some("x".repeat(20)));
        assert_eq!(favorite_normalize_name("x".repeat(21)), None);
        assert_eq!(
            favorite_encode_names(r#"["设定.md","大纲.txt"]"#.to_string()).as_deref(),
            Some(r#"["设定.md","大纲.txt"]"#)
        );
        assert_eq!(favorite_encode_names("[]".to_string()), None);
        assert_eq!(favorite_encode_names("not json".to_string()), None);
        assert_eq!(favorite_decode_names(r#"["a"]"#.to_string()), r#"["a"]"#);
        assert_eq!(favorite_decode_names("garbage".to_string()), "[]");
        assert_eq!(favorite_decode_names(String::new()), "[]");

        // Repository text rules (negative max chars clamp like the old JNI).
        assert_eq!(
            repository_draft_for_storage(String::new(), 100).as_deref(),
            None
        );
        assert_eq!(
            repository_draft_for_storage("  ".to_string(), 100).as_deref(),
            Some("  ")
        );
        assert_eq!(
            repository_draft_for_storage("abcdef".to_string(), 3).as_deref(),
            Some("abc")
        );
        // Truncation never leaves a lone high surrogate.
        assert_eq!(
            repository_draft_for_storage("😀😀".to_string(), 3).as_deref(),
            Some("😀")
        );
        assert_eq!(
            repository_draft_for_storage("abc".to_string(), -5).as_deref(),
            Some("")
        );
        assert_eq!(
            repository_title_for_storage("  秋夜  ".to_string()).as_deref(),
            Some("秋夜")
        );
        assert_eq!(repository_title_for_storage(" \n\t".to_string()), None);
    }

    #[test]
    fn api_image_and_image_protocol_rules_keep_types_and_errors() {
        let png = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
        let jpeg = vec![0xFF, 0xD8, 0xFF, 0xE0];
        assert!(!api_image_exceeds_dimension_limit(4096, 4096));
        assert!(api_image_exceeds_dimension_limit(4097, 1));
        assert!(api_image_exceeds_dimension_limit(0, 100));
        assert!(api_image_exceeds_dimension_limit(1_000_000, 1_000_000));
        assert_eq!(api_image_detect(png.clone()), "PNG");
        assert_eq!(api_image_detect(jpeg), "JPEG");
        assert_eq!(api_image_detect(b"not an image".to_vec()), "UNKNOWN");
        assert_eq!(api_image_detect(Vec::new()), "UNKNOWN");
        assert_eq!(api_image_media_type_of(png.clone(), "image/jpeg".to_string()), "image/png");
        assert_eq!(api_image_media_type_of(b"raw".to_vec(), "  IMAGE/GIF ".to_string()), "image/gif");
        assert_eq!(api_image_media_type_of(b"raw".to_vec(), "image/heic".to_string()), "image/jpeg");
        assert_eq!(api_image_legal_media_type(" IMAGE/WEBP ".to_string()), "image/webp");
        assert_eq!(api_image_legal_media_type("image/jpg".to_string()), "image/jpeg");
        assert_eq!(api_image_legal_media_type(String::new()), "image/jpeg");

        // imageResponse: bytes / url / error outcomes are typed and never null.
        assert_eq!(
            image_response(
                "OPENAI_IMAGES".to_string(),
                r#"{"data":[{"b64_json":"data:image/png;base64,AQID","mime_type":"image/jpeg"}]}"#
                    .to_string()
            ),
            ImageOutcome::Bytes { bytes: vec![1, 2, 3], mime: "image/jpeg".to_string() }
        );
        assert_eq!(
            image_response(
                "GEMINI".to_string(),
                r#"{"candidates":[{"content":{"parts":[{"inline_data":{"mime_type":"image/gif","data":"AQI"}}]}}]}"#
                    .to_string()
            ),
            ImageOutcome::Bytes { bytes: vec![1, 2], mime: "image/png".to_string() }
        );
        assert_eq!(
            image_response(
                "DASHSCOPE".to_string(),
                r#"{"output":{"choices":[{"message":{"content":[{"image":"http://oss.example/a.png"}]}}]}}"#
                    .to_string()
            ),
            ImageOutcome::Url { url: "http://oss.example/a.png".to_string() }
        );
        assert_eq!(
            image_response(
                "OPENAI_IMAGES".to_string(),
                r#"{"error":{"message":"quota exhausted"}}"#.to_string()
            ),
            ImageOutcome::Error { message: "quota exhausted".to_string() }
        );
        assert_eq!(
            image_response("OPENAI_IMAGES".to_string(), "not json".to_string()),
            ImageOutcome::Error { message: "Invalid image response".to_string() }
        );
        assert_eq!(
            image_response("UNKNOWN".to_string(), "{}".to_string()),
            ImageOutcome::Error { message: "Invalid image response".to_string() }
        );

        assert_eq!(
            image_http_error(r#"{"error":{"message":"quota"}}"#.to_string()).as_deref(),
            Some("quota")
        );
        assert_eq!(
            image_http_error(r#"{"message":"top"}"#.to_string()).as_deref(),
            Some("top")
        );
        assert_eq!(image_http_error(r#"{"error":{}}"#.to_string()), None);
        assert_eq!(image_http_error("<html>bad gateway</html>".to_string()), None);

        // imageRequestPlan: valid OpenAI plan, invalid requests are None.
        let plan = json_value(
            &image_request_plan(
                json!({"kind": "openai", "base": "https://fixture.example/v1",
                    "prompt": "a fox", "modelId": "fixture", "size": "1024x1024"})
                .to_string(),
            )
            .expect("request plan"),
        );
        assert_eq!(plan["endpoint"], "https://fixture.example/v1/images/generations");
        assert_eq!(plan["authHeader"], "Authorization");
        assert_eq!(plan["bodyKind"], "json");
        assert_eq!(plan["responseAdapter"], "OPENAI_IMAGES");
        assert_eq!(
            json_value(plan["bodyTemplate"].as_str().unwrap()),
            json!({"model": "fixture", "prompt": "a fox", "size": "1024x1024", "n": 1})
        );
        assert_eq!(image_request_plan("not json".to_string()), None);
        assert_eq!(
            image_request_plan(json!({"kind": "unknown", "base": "https://x", "prompt": "p", "modelId": "m"}).to_string()),
            None
        );

        // imageModelListingPlan: adapter endpoint/auth and invalid base URL.
        let listing = json_value(
            &image_model_listing_plan(
                "OPENAI_IMAGES".to_string(),
                "https://fixture.example/v1/images/generations".to_string(),
            )
            .expect("listing plan"),
        );
        assert_eq!(listing["endpoint"], "https://fixture.example/v1/models");
        assert_eq!(listing["authHeader"], "Authorization");
        assert_eq!(listing["authPrefix"], "Bearer ");
        let gemini = json_value(
            &image_model_listing_plan(
                "GEMINI".to_string(),
                "https://generativelanguage.googleapis.com/v1beta/openai/".to_string(),
            )
            .unwrap(),
        );
        assert_eq!(
            gemini["endpoint"],
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=500"
        );
        assert_eq!(gemini["authHeader"], "x-goog-api-key");
        assert_eq!(
            image_model_listing_plan("GEMINI".to_string(), "not a url".to_string()),
            None
        );
    }

    #[test]
    fn compaction_batch_object_runs_ops_and_releases_like_a_handle() {
        assert!(compaction_batch_new("not json".to_string()).is_none());
        assert!(compaction_batch_new(r#"{"contextWindow":0}"#.to_string()).is_none());
        let input = json!({
            "contextWindow": 8192,
            "system": "system",
            "harnessBudget": false,
            "maxChunkChars": 1000,
            "maxSummaryChars": 500,
            "checkpoint": {"chunkChars": 1000, "requestWindow": 8192}
        })
        .to_string();
        let session = compaction_batch_new(input.clone()).expect("batch session");
        let other = compaction_batch_new(input).expect("second batch session");

        // Independent instances own independent state.
        let snapshot = json_value(&session.call(r#"{"op":"snapshot"}"#.to_string()).unwrap());
        assert_eq!(snapshot["chunkChars"], 1000);
        assert_eq!(snapshot["offset"], 0);
        assert_eq!(
            json_value(&other.call(r#"{"op":"snapshot"}"#.to_string()).unwrap())["offset"],
            0
        );

        // Full single-request flow through the object methods.
        assert_eq!(
            json_value(&session.call(r#"{"op":"beginLevel","totalChars":10}"#.to_string()).unwrap())
                ["bufferSize"],
            1000
        );
        let next = json_value(
            &session
                .call(r#"{"op":"nextRequest","pending":"hello"}"#.to_string())
                .unwrap(),
        );
        assert_eq!(next["end"], 5);
        let accepted = json_value(
            &session
                .call(r#"{"op":"accept","summary":"small"}"#.to_string())
                .unwrap(),
        );
        assert_eq!(accepted["action"], "accepted");
        assert_eq!(accepted["checkpoint"]["offset"], 5);
        let finished = json_value(
            &session
                .call(r#"{"op":"finishLevel"}"#.to_string())
                .unwrap(),
        );
        assert_eq!(finished["action"], "return");
        assert_eq!(finished["text"], "small");

        // Invalid offset / unknown ops / malformed JSON are rejected as None.
        assert_eq!(
            json_value(&session.call(r#"{"op":"beginLevel","totalChars":-1}"#.to_string()).unwrap())
                ["error"],
            "invalidOffset"
        );
        assert_eq!(session.call(r#"{"op":"nope"}"#.to_string()), None);
        assert_eq!(session.call("not json".to_string()), None);

        // free() releases the state once; later calls behave like old unknown handles.
        assert!(session.free());
        assert!(!session.free());
        assert_eq!(session.call(r#"{"op":"snapshot"}"#.to_string()), None);
        // The other session is unaffected by the first one's free.
        assert_eq!(
            json_value(&other.call(r#"{"op":"snapshot"}"#.to_string()).unwrap())["chunkChars"],
            1000
        );
    }

    #[test]
    fn cross_chat_memory_object_runs_ops_and_releases_like_a_handle() {
        assert!(cross_chat_memory_new("not json".to_string()).is_none());

        // Stateless tokenizer plan.
        let tokens = json_value(
            &cross_chat_memory_plan(
                json!({"op": "tokenize", "text": "我们之前聊过什么 hello world"}).to_string(),
            )
            .unwrap(),
        );
        let tokens: Vec<&str> = tokens["tokens"]
            .as_array()
            .unwrap()
            .iter()
            .map(|token| token.as_str().unwrap())
            .collect();
        assert!(tokens.contains(&"聊过"));
        assert!(tokens.contains(&"hello"));
        assert!(!tokens.contains(&"我们"));
        assert!(!tokens.contains(&"什么"));
        assert_eq!(
            json_value(
                &cross_chat_memory_plan(
                    json!({"op": "tokenize", "text": "hello world", "filter": ["hello"]})
                        .to_string(),
                )
                .unwrap()
            )["tokens"],
            json!(["hello"])
        );
        assert_eq!(cross_chat_memory_plan(r#"{"op":"nope"}"#.to_string()), None);
        assert_eq!(cross_chat_memory_plan("not json".to_string()), None);

        // Short query defers early.
        let short = cross_chat_memory_new(json!({"query": "你好", "limit": 4}).to_string())
            .expect("short session");
        let plan = json_value(&short.call(r#"{"op":"plan"}"#.to_string()).unwrap());
        assert_eq!(plan["early"], true);
        assert_eq!(plan["result"]["reason"], "short-query");
        // add before an accepted plan is rejected (the old session returned 0/null).
        assert_eq!(short.call(r#"{"op":"add","id":"x","messages":[]}"#.to_string()), None);
        assert!(short.free());
        assert_eq!(short.call(r#"{"op":"plan"}"#.to_string()), None);

        // Indexed retrieval flow: plan -> add -> finish.
        let session = cross_chat_memory_new(
            json!({"query": "还记得我们聊过的 hello 吗", "limit": 4}).to_string(),
        )
        .expect("memory session");
        assert_eq!(
            json_value(&session.call(r#"{"op":"plan"}"#.to_string()).unwrap())["early"],
            false
        );
        let added = json_value(
            &session
                .call(
                    json!({
                        "op": "add",
                        "id": "a",
                        "title": "问候回应",
                        "updatedAt": 1_700_000_000_000i64,
                        "timeLabel": "2023/11/15 06:13",
                        "messages": [
                            {"role": "user", "content": "hello"},
                            {"role": "assistant", "content": "你好！有什么可以帮你的吗？"}
                        ]
                    })
                    .to_string(),
                )
                .unwrap(),
        );
        assert_eq!(added["ok"], true);
        let result = json_value(
            &session
                .call(
                    json!({
                        "op": "finish",
                        "candidateCount": 1,
                        "budgetHit": false,
                        "nowMillis": 1_700_000_000_000i64
                    })
                    .to_string(),
                )
                .unwrap(),
        );
        let text = result["text"].as_str().unwrap();
        assert!(text.contains("对话《问候回应》"));
        assert!(text.contains("hello"));
        assert_eq!(result["picked"], 1);
        assert_eq!(result["fallback"], false);
        assert_eq!(result["reason"], "ok");
        // Unknown op / malformed JSON on a live object are None.
        assert_eq!(session.call(r#"{"op":"nope"}"#.to_string()), None);
        assert_eq!(session.call("not json".to_string()), None);
        assert!(session.free());
        assert!(!session.free());
    }
}
