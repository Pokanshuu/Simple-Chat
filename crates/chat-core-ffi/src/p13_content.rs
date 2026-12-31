//! UniFFI exports for P1-3 package C (content/archive/image/favorite rules).
//!
//! These exports replace the former hand-written JNI entry points. The pure
//! rules live in `chat_runtime::p13_content` and `chat_runtime::api_image`;
//! this module only widens arguments/results into UniFFI types:
//!
//! - JSON facades keep their camelCase wire contracts and their `Option`
//!   results (`None` was the old JNI `null`: malformed JSON, missing required
//!   field, wrong field type or an unknown op).
//! - `token_weight`, `decode_payload` and `render_ranges` wrap the pure rules
//!   in `chat-core` / `chat-runtime`; `api_image_*` wraps `runtime::api_image`.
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
//! - `context_stats_plan`, `context_stats_derive` and
//!   `context_system_preset_plan` are the P0-1 context-usage rules
//!   (`chat_runtime::p13_content::context_stats`); `token_estimate_from_weight`
//!   exposes the shared twelfths-to-tokens rounding behind
//!   `TokenEstimate.fromWeight`.

use std::sync::{Arc, Mutex, MutexGuard};

use chat_runtime::p13_content::{
    backup_import, chatbox_archive, chatbox_backup, chatbox_backup_v3, compaction_batch,
    compaction_plan, context_stats, conversation_duplicate, conversation_fork,
    cross_chat_memory as cross_chat_memory_rules,
    decode_payload as decode_payload_rules,
    favorite_content, image_listing, image_request, image_response as image_response_rules,
    message_tree_query, message_trash, preset_reconcile, render_ranges as render_ranges_rules,
    repository_text_rules, token_weight, tree_indices,
};
use chat_runtime::p13_content::anthropic_stream;
use chat_runtime::{prompt_assembly, tool_definitions};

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

/// Plan a full-conversation duplicate ("Duplicate chat"): drop trashed /
/// tombstoned messages (promoting their surviving descendants), rewire fresh
/// ids / parent links / variant order / active path / version groups, remap
/// compaction boundaries and compute the unique localized copy title.
/// Malformed JSON, invalid or duplicate ids, exhausted id pools or an
/// impossible title request return `None`.
#[uniffi::export]
pub fn conversation_duplicate_plan(request_json: String) -> Option<String> {
    conversation_duplicate::plan(&request_json)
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

/// `TokenEstimate.fromWeight(weight)`: round accumulated twelfths-of-a-token
/// weights into whole tokens (`0` stays `0`, a non-zero weight is at least `1`,
/// halfway values round up exactly like Kotlin `roundToInt`).
#[uniffi::export]
pub fn token_estimate_from_weight(weight: i64) -> i32 {
    context_stats::from_weight(weight)
}

// ---------------------------------------------------------------------------
// Context statistics (P0-1)
// ---------------------------------------------------------------------------

/// Plan the complete context-usage statistics from the weights/counts the host
/// collected (message/tool/attachment/runtime/memory inputs, usage aggregates
/// and the cached message weights). Rust owns the system/preset split
/// subtraction, twelfths rounding, the per-message 8-token overhead, bucket
/// order, `usedTokens` reconciliation, auto-compaction reserve/threshold/
/// remaining, warning/danger ratios, free space, segment list, grouped
/// breakdown and cumulative cache-hit ratio.
///
/// The result is the flat camelCase `ContextStats` JSON expected by the host
/// snapshot plus the derived fields (`ratio`, `percent`,
/// `autoCompactThresholdTokens`, `autoCompactRemainingTokens`,
/// `warningRatio`, `dangerRatio`, `freeTokens`, `segments` with `used`,
/// `usageCacheHitRatio`, `groups`). Malformed JSON, a non-object root or a
/// wrong field type returns `None`; missing fields default to zero/false
/// (except the 100 threshold sentinel and the 0.6 / 0.9 base ratios).
#[uniffi::export]
pub fn context_stats_plan(request_json: String) -> Option<String> {
    context_stats::plan(&request_json)
}

/// Recompute the derived context-stats fields from a completed base snapshot
/// (`usedTokens`, `windowTokens`, `usagePromptTokens`, `usageCacheHitTokens`,
/// `breakdown`, `memoryReserveTokens`, `autoCompactReserveTokens`, optional
/// `baseWarningRatio` / `baseDangerRatio`). Used once after snapshot restore
/// and by the host `ContextStats` adapter for directly constructed models.
/// Malformed JSON / unknown segment kinds return `None`.
#[uniffi::export]
pub fn context_stats_derive(request_json: String) -> Option<String> {
    context_stats::derive(&request_json)
}

/// Enabled preset contents, their `"\n\n"` join and the composed system prompt
/// (presets → trimmed conversation prompt → ban-English prohibition). This is
/// the single system/preset split rule shared by request assembly, the prompt
/// preview and the context breakdown.
///
/// Request shape: `{presets:[{id,content}], enabledPresetIds:[...],
/// systemPrompt, banEnglishThinking}`. A legacy `banEnglishPrompt` field is
/// ignored: the canonical ban-English prompt lives in Rust
/// (`prompt_assembly::BAN_ENGLISH_THINKING_PROMPT`, P0-5). The result is
/// `{presetContents, presetPromptText, composedSystemPrompt, banEnglishPrompt}`.
#[uniffi::export]
pub fn context_system_preset_plan(request_json: String) -> Option<String> {
    prompt_assembly::system_preset_plan(&request_json)
}

/// Prompt and request assembly rules (P0-5): system blocks for OpenAI/Responses,
/// the single Anthropic system string (legacy newline layout preserved),
/// outgoing message filtering + cross-chat memory injection, the memory
/// target/prefix for the Anthropic path, and the tail-note flag branch.
///
/// Request shape (camelCase): `{protocol:"ANTHROPIC"|"OPENAI"|
/// "OPENAI_RESPONSES", presets, enabledPresetIds, systemPrompt,
/// banEnglishThinking, headContext, modelSwitchContext?, recapIntro, summary?,
/// research, officialDeepSeek, memoryText, messages:[{id, role, content,
/// sendable, hasAttachments}]}`.
/// Result: `{protocol, presetContents, presetPromptText,
/// composedSystemPrompt, banEnglishPrompt, systemBlocks:[{role, kind, text}],
/// anthropicSystem, messages:[{id, role, text, hasAttachments}], hasUser,
/// memoryMessageId, memoryPrefix, tailNote:{includeDate, includeWeekday,
/// dateFromReminder}}`. Malformed JSON, non-object roots, wrong field types
/// and unknown protocols return `None`.
#[uniffi::export]
pub fn prompt_plan(request_json: String) -> Option<String> {
    prompt_assembly::plan(&request_json)
}

/// Per-turn OpenAI/Responses app instructions and insertion index (P0-5).
///
/// Request shape (camelCase): `{roles:[...], independentWeb,
/// webToolCompleted, imageToolCompleted, agentStateInstruction,
/// generateImageTool, serverSearchEnabled, automaticSearch, turnContextNote}`.
/// Result: `{instructions:[...], insertIndex}`. Instructions are returned in
/// the fixed prompt order and inserted before the latest user message (end
/// when there is none). The instruction texts come from `tool_definitions`.
#[uniffi::export]
pub fn prompt_instructions_plan(request_json: String) -> Option<String> {
    prompt_assembly::openai_instructions_plan(&request_json)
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

/// Chatbox V2 → V3-shaped mapped session plan (P0-4). Resolves the session id
/// and message ids (name-based UUID fallbacks), builds the linear parent chain
/// (`parentId`/`variantIndex: 0`/`active: true`), computes `createdAt`/`updatedAt`
/// over the kept messages, returns `title: null` when the host should use its
/// localized fallback title (raw `name` is preserved for EMPTY failure rows),
/// and reports `missingImageCount` for unresolved image references.
///
/// `available_image_keys_json` is the JSON string array of storage keys the
/// host actually resolved to attachments; pure-image messages are kept only
/// when at least one of their keys is available (the old Kotlin "resolve
/// attachments, then drop empty messages" rule). Malformed session JSON, a
/// non-object root or a malformed available-keys list returns `None`.
#[uniffi::export]
pub fn chatbox_plan_session(
    session_json: String,
    available_image_keys_json: String,
    now: i64,
) -> Option<String> {
    chatbox_backup::plan_session(&session_json, &available_image_keys_json, now)
}

/// Chatbox backup ZIP layout plan (P0-4): manifest routing (`mode: "v3"|"v2"`,
/// `supported`, version/layout labels for the unsupported error), entry
/// classification (config files, `resources/*` binaries, `sessions/*.jsonl`
/// V3 entries with URL percent-decoded `hintId`s, V2 `sessions/**/*.json`
/// entries, unknown files).
///
/// Request: `{manifest: {...}, entries: [non-directory entry names in ZIP order]}`.
#[uniffi::export]
pub fn chatbox_plan_archive(request_json: String) -> Option<String> {
    chatbox_archive::plan_archive(&request_json)
}

/// Resolve resource `path` values from `resources.jsonl` / the V2 manifest to
/// actual ZIP entry names (P0-4). Exact name first (existing behavior), then
/// tolerant `file:` URL / percent-encoded / separator normalization, longest
/// `/`-boundary suffix match, and ASCII case-insensitive variants.
///
/// Request: `{entries: [non-directory entry names], resources: [{id, path}]}`.
/// Response: `{resolved: {id: {entry: string|null, matchedBy: string|null}}}`.
#[uniffi::export]
pub fn chatbox_resolve_resources(request_json: String) -> Option<String> {
    chatbox_archive::resolve_resources(&request_json)
}

// ---------------------------------------------------------------------------
// P0-6: shared tool definitions / instructions and Anthropic stream decoding
// ---------------------------------------------------------------------------

/// Shared tool contract table (P0-6): wire names (`simplechat_independent_*`,
/// `generate_image`, `deepseek_*`), all English instruction strings (image
/// tool, server search, web target/tool/answer, image answer, text-only
/// recovery), the image tool definition (name/description/schema in the
/// original key order), both independent web tool definitions and the
/// `clientToolNames` list. Request shape is `{}`; malformed / non-object JSON
/// returns `None`.
#[uniffi::export]
pub fn tool_definitions_plan(request_json: String) -> Option<String> {
    tool_definitions::plan(&request_json)
}

/// Select the independent web tool definitions for the current turn: disabled
/// → `[]`; otherwise search (when `search`) and fetch (when `fetch`), in the
/// original table order.
#[uniffi::export]
pub fn tool_web_tools(enabled: bool, fetch: bool, search: bool) -> String {
    tool_definitions::web_tools(enabled, fetch, search)
}

/// Per-turn runtime tool-state instruction (formerly Kotlin
/// `agentCapabilityInstruction`), from
/// `{webConfigured, webEnabled, webFetchEnabled, imageConfigured, imageExposed,
/// webSwitchOn, webBudgetExhausted}`. All flags default to `false`; malformed /
/// non-object JSON returns `None`.
#[uniffi::export]
pub fn tool_runtime_instruction(request_json: String) -> Option<String> {
    tool_definitions::runtime_instruction(&request_json)
}

/// Anthropic-compatible SSE `data` payload decoder (P0-6). The host keeps SSE
/// framing, the `data:` prefix and HTTP; this returns
/// `{"result":"events","events":[...]}`, `{"result":"done"}` (`message_stop` /
/// `[DONE]`) or `{"result":"ignore"}` (ping / malformed / unknown type).
/// `accept_image_tool` enables `tool_use` / `input_json_delta` forwarding as
/// `tool_call_delta` events. Malformed payloads are isolated, never thrown.
#[uniffi::export]
pub fn anthropic_stream_decode_payload(data: String, accept_image_tool: bool) -> Option<String> {
    Some(anthropic_stream::decode_payload(&data, accept_image_tool))
}

/// Extract a readable message from a non-2xx Anthropic response body: JSON
/// `error.message` when non-blank, else the raw body truncated to 300 UTF-16
/// code units (blank input → `None`).
#[uniffi::export]
pub fn anthropic_stream_error_message(raw: String) -> Option<String> {
    anthropic_stream::error_message(&raw)
}

/// Chatbox V3 (`resources.jsonl`) → `resourceId -> { path, mime }` index JSON.
/// Malformed lines / non-resource rows are skipped; invalid input yields `{}`.
#[uniffi::export]
pub fn chatbox_v3_index_resources(resources_jsonl: String) -> String {
    chatbox_backup_v3::index_resources(&resources_jsonl)
}

/// Chatbox V3 (`sessions/<id>.jsonl`) → import-plan JSON. The plan carries the
/// active/historical threads, branch variants, roles, content, reasoning, image
/// keys, title/timestamps/provider/model. `resource_index_json` is the output
/// of [`chatbox_v3_index_resources`]; `hint_id` is the file-name-derived id used
/// only when the session header has no id. Invalid input yields `None`.
#[uniffi::export]
pub fn chatbox_v3_parse_session(
    session_jsonl: String,
    resource_index_json: String,
    hint_id: String,
    now: i64,
) -> Option<String> {
    chatbox_backup_v3::parse_session(&session_jsonl, &resource_index_json, &hint_id, now)
}

/// Chatbox V3 (`copilots.json`) → preset JSON rows using the shared V2 rule
/// set. Malformed input yields `[]`.
#[uniffi::export]
pub fn chatbox_v3_parse_copilots(copilots_json: String, now: i64) -> String {
    chatbox_backup_v3::parse_copilots(&copilots_json, now)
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

    #[test]
    fn conversation_duplicate_plan_wires_json_and_null_semantics() {
        let request = json!({
            "rows": [
                {"id": "u1", "parentId": "", "variantIndex": 0, "active": true},
                {"id": "a1", "parentId": "u1", "variantIndex": 0, "active": true},
                {"id": "u2", "parentId": "a1", "variantIndex": 0, "active": true},
                {"id": "trash", "parentId": "a1", "variantIndex": 1, "trashedAt": 9},
                {"id": "a2", "parentId": "u2", "variantIndex": 0, "active": true}
            ],
            "compactions": [
                {"id": "cmp1", "throughMessageId": "a2"},
                {"id": "cmp-old", "throughMessageId": "trash"}
            ],
            "title": "周末计划",
            "takenTitles": ["周末计划"],
            "copySuffix": "（副本）",
            "copySuffixN": "（副本 %1$d）",
            "newMessageIds": ["n1", "n2", "n3", "n4", "n5"],
            "newCompactionIds": ["c1", "c2"],
            "newGroupKeys": ["g1", "g2"]
        })
        .to_string();
        let plan = json_value(&conversation_duplicate_plan(request).expect("duplicate plan"));
        assert_eq!(plan["title"], json!("周末计划（副本）"));
        assert_eq!(plan["droppedMessageIds"], json!(["trash"]));
        assert_eq!(plan["droppedCompactionIds"], json!(["cmp-old"]));
        assert_eq!(plan["messages"].as_array().unwrap().len(), 4);
        assert_eq!(plan["messages"][1]["parentId"], json!("n1"));
        assert_eq!(plan["messages"][3]["id"], json!("n4"));
        assert_eq!(plan["messages"][3]["parentId"], json!("n3"));
        assert_eq!(plan["compactions"][0]["id"], json!("c1"));
        assert_eq!(plan["compactions"][0]["throughMessageId"], json!("n4"));

        // Malformed JSON and exhausted id pools are None, never a partial plan.
        assert_eq!(conversation_duplicate_plan("not json".to_string()), None);
        assert_eq!(
            conversation_duplicate_plan(
                json!({
                    "rows": [{"id": "u1"}], "title": "T", "takenTitles": [],
                    "copySuffix": "x", "copySuffixN": "x %1$d", "newMessageIds": []
                })
                .to_string()
            ),
            None
        );
    }

    #[test]
    fn context_stats_plan_derive_and_preset_split_wire_json_and_null_semantics() {
        assert_eq!(token_estimate_from_weight(0), 0);
        assert_eq!(token_estimate_from_weight(6), 1);
        assert_eq!(token_estimate_from_weight(18), 2);
        assert_eq!(token_estimate_from_weight(-6), 1);

        let request = json!({
            "windowTokens": 128000,
            "autoCompactThresholdPercent": 100,
            "systemPromptWeight": 360, // 30 total, 20 preset => system-only 10
            "presetWeight": 240, // 20
            "runtimeWeight": 60, // 5 -> SYSTEM_PROMPT 15
            "messageWeight": 480, // 40
            "outgoingMessageCount": 2, // + 16
            "attachmentTokens": 1024,
            "toolDeclarationTokens": 40,
            "toolHistoryTokens": 7,
            "memoryWeight": 24, // 2
            "usageReplies": 1,
            "usagePromptTokens": 900,
            "usageCacheHitTokens": 200,
            "totalContentWeight": 600, // 50
            "localAttachmentTokens": 1024
        })
        .to_string();
        let plan = json_value(&context_stats_plan(request).expect("context stats plan"));
        assert_eq!(plan["windowTokens"], json!(128000));
        assert_eq!(plan["usedTokens"], json!(1164));
        assert_eq!(plan["totalTokens"], json!(1074));
        assert_eq!(plan["autoCompactReserveTokens"], json!(32000));
        assert_eq!(plan["autoCompactThresholdTokens"], json!(96000));
        assert_eq!(plan["autoCompactRemainingTokens"], json!(94836));
        assert_eq!(plan["freeTokens"], json!(94836));
        assert_eq!(plan["ratio"], json!(1164.0 / 128000.0));
        assert_eq!(plan["percent"], json!(0));
        assert_eq!(plan["warningRatio"], json!(0.75));
        assert_eq!(plan["dangerRatio"], json!(0.875));
        assert_eq!(plan["usagePromptTokens"], json!(900));
        assert_eq!(plan["usageCacheHitTokens"], json!(200));
        assert!((plan["usageCacheHitRatio"].as_f64().unwrap() - 200.0 / 900.0).abs() < 1e-6);
        assert_eq!(
            plan["breakdown"],
            json!([
                {"kind": "SYSTEM_PROMPT", "tokens": 15},
                {"kind": "PRESETS", "tokens": 20},
                {"kind": "MESSAGES", "tokens": 56},
                {"kind": "ATTACHMENTS", "tokens": 1024},
                {"kind": "TOOL_DECLARATIONS", "tokens": 40},
                {"kind": "TOOL_HISTORY", "tokens": 7},
                {"kind": "MEMORY", "tokens": 2}
            ])
        );
        assert_eq!(
            plan["segments"].as_array().unwrap().last().unwrap(),
            &json!({"kind": "FREE_SPACE", "tokens": 94836, "used": false})
        );
        assert_eq!(
            plan["groups"]["config"],
            json!([
                {"kind": "TOOL_DECLARATIONS", "tokens": 40},
                {"kind": "PRESETS", "tokens": 20},
                {"kind": "SYSTEM_PROMPT", "tokens": 15}
            ])
        );
        assert_eq!(
            plan["groups"]["session"],
            json!([
                {"kind": "ATTACHMENTS", "tokens": 1024},
                {"kind": "MESSAGES", "tokens": 56},
                {"kind": "TOOL_HISTORY", "tokens": 7},
                {"kind": "MEMORY", "tokens": 2}
            ])
        );

        // Snapshot restore path: derive from the base fields only.
        let derive_request = json!({
            "usedTokens": plan["usedTokens"],
            "windowTokens": plan["windowTokens"],
            "usagePromptTokens": plan["usagePromptTokens"],
            "usageCacheHitTokens": plan["usageCacheHitTokens"],
            "breakdown": plan["breakdown"],
            "memoryReserveTokens": plan["memoryReserveTokens"],
            "autoCompactReserveTokens": plan["autoCompactReserveTokens"]
        })
        .to_string();
        let derived = json_value(&context_stats_derive(derive_request).expect("derive"));
        for field in [
            "ratio",
            "percent",
            "autoCompactThresholdTokens",
            "autoCompactRemainingTokens",
            "warningRatio",
            "dangerRatio",
            "freeTokens",
            "segments",
            "usageCacheHitRatio",
            "groups",
        ] {
            assert_eq!(derived[field], plan[field], "derive mismatch: {field}");
        }

        // System/preset split shared by request assembly and stats.
        let split = json_value(
            &context_system_preset_plan(
                json!({
                    "presets": [
                        {"id": "p1", "name": "One", "content": "A"},
                        {"id": "p2", "content": "B"},
                        {"id": "p3", "content": "   "},
                        {"id": "p4", "content": "off"}
                    ],
                    "enabledPresetIds": ["p3", "p2", "p1"],
                    "systemPrompt": "  Sys  ",
                    "banEnglishThinking": true
                })
                .to_string(),
            )
            .expect("system/preset plan"),
        );
        assert_eq!(split["presetContents"], json!(["A", "B"]));
        assert_eq!(split["presetPromptText"], json!("A\n\nB"));
        assert_eq!(
            split["composedSystemPrompt"],
            json!(format!(
                "A\n\nB\n\nSys\n\n{}",
                prompt_assembly::BAN_ENGLISH_THINKING_PROMPT
            ))
        );
        assert_eq!(
            split["banEnglishPrompt"],
            json!(prompt_assembly::BAN_ENGLISH_THINKING_PROMPT)
        );

        // Null semantics: malformed/non-object JSON, wrong types, missing ban text,
        // unknown segment kinds.
        assert_eq!(context_stats_plan("not json".to_string()), None);
        assert_eq!(context_stats_plan("[]".to_string()), None);
        assert_eq!(
            context_stats_plan(r#"{"windowTokens":"128000"}"#.to_string()),
            None
        );
        assert_eq!(context_stats_derive("not json".to_string()), None);
        assert_eq!(
            context_stats_derive(
                r#"{"breakdown":[{"kind":"NOT_A_KIND","tokens":1}]}"#.to_string()
            ),
            None
        );
        // Legacy host-supplied ban text is ignored; enabling the ban uses the
        // canonical Rust prompt even when the legacy field is blank.
        assert!(context_system_preset_plan(
            json!({"banEnglishThinking": true, "banEnglishPrompt": " "}).to_string()
        )
        .is_some());
        assert_eq!(context_system_preset_plan("[]".to_string()), None);

        // P0-5 prompt plan: Anthropic system + tail flags + memory target and
        // OpenAI system blocks/messages from one FFI entry point.
        let prompt = json_value(
            &prompt_plan(
                json!({
                    "protocol": "ANTHROPIC",
                    "presets": [{"id": "p1", "content": "Preset"}],
                    "enabledPresetIds": ["p1"],
                    "systemPrompt": "Sys",
                    "banEnglishThinking": true,
                    "headContext": "HEAD",
                    "modelSwitchContext": "SWITCH",
                    "recapIntro": "RECAP:",
                    "summary": "SUMMARY",
                    "officialDeepSeek": true,
                    "memoryText": "MEMORY",
                    "messages": [
                        {"id": "u1", "role": "user", "content": "first", "sendable": true, "hasAttachments": false},
                        {"id": "u2", "role": "user", "content": "second", "sendable": true, "hasAttachments": false}
                    ]
                })
                .to_string(),
            )
            .expect("prompt plan"),
        );
        assert_eq!(
            prompt["anthropicSystem"],
            json!(format!(
                "Preset\n\nSys\n\n{}\nHEAD\n\nSWITCH\n\n\nRECAP:SUMMARY",
                prompt_assembly::BAN_ENGLISH_THINKING_PROMPT
            ))
        );
        assert_eq!(
            prompt["tailNote"],
            json!({"includeDate": false, "includeWeekday": false, "dateFromReminder": true})
        );
        assert_eq!(prompt["memoryMessageId"], json!("u2"));
        assert_eq!(prompt["memoryPrefix"], json!("MEMORY\n\n"));
        assert_eq!(prompt["messages"][1]["text"], json!("MEMORY\n\nsecond"));
        assert_eq!(prompt["hasUser"], json!(true));
        assert_eq!(prompt_plan("not json".to_string()), None);
        assert_eq!(prompt_plan("[]".to_string()), None);
        assert_eq!(
            prompt_plan(json!({"protocol": "GEMINI"}).to_string()),
            None
        );

        let instructions = json_value(
            &prompt_instructions_plan(
                json!({
                    "roles": ["system", "user", "assistant"],
                    "webToolCompleted": true,
                    "turnContextNote": "NOTE"
                })
                .to_string(),
            )
            .expect("instructions plan"),
        );
        assert_eq!(
            instructions["instructions"],
            json!([tool_definitions::WEB_ANSWER_INSTRUCTION, "NOTE"])
        );
        assert_eq!(instructions["insertIndex"], json!(1));
        assert_eq!(
            prompt_instructions_plan("not json".to_string()),
            None
        );
        // A valid empty plan still yields zeroed stats (never None for `{}`).
        assert_eq!(
            json_value(&context_stats_plan("{}".to_string()).unwrap())["usedTokens"],
            json!(0)
        );
    }

    #[test]
    fn chatbox_archive_layout_resource_resolution_and_v2_plan_keep_wire_semantics() {
        let manifest = json!({"format": "chatbox-backup", "formatVersion": 3, "layout": "rows"});
        let entries = [
            "manifest.json",
            "resources.jsonl",
            "sessions/%E4%B8%AD.jsonl",
            "sessions/s1.json",
            "resources/000000.png",
            "readme.txt",
        ];
        let archive = json_value(
            &chatbox_plan_archive(
                json!({"manifest": manifest, "entries": entries}).to_string(),
            )
            .expect("archive plan"),
        );
        assert_eq!(archive["mode"], json!("v3"));
        assert_eq!(archive["supported"], json!(true));
        assert_eq!(archive["formatVersion"], json!(3));
        assert_eq!(archive["formatVersionLabel"], json!("3"));
        assert_eq!(archive["layoutLabel"], json!("rows"));
        assert_eq!(
            archive["sessions"],
            json!([{"entry": "sessions/%E4%B8%AD.jsonl", "hintId": "中"}])
        );
        assert_eq!(archive["v2Sessions"], json!(["sessions/s1.json"]));
        assert_eq!(archive["entries"]["manifest"], json!("manifest.json"));
        assert_eq!(archive["entries"]["resources"], json!("resources.jsonl"));
        assert_eq!(archive["resourceEntries"], json!(["resources/000000.png"]));
        assert_eq!(archive["unknownEntries"], json!(["readme.txt"]));
        // The routing labels are the exact error arguments used by the host.
        let unsupported = json_value(
            &chatbox_plan_archive(
                json!({"manifest": {"format": "chatbox-backup", "formatVersion": 4, "layout": "rows"}, "entries": []})
                    .to_string(),
            )
            .expect("unsupported plan"),
        );
        assert_eq!(unsupported["mode"], json!("v3"));
        assert_eq!(unsupported["supported"], json!(false));
        assert_eq!(unsupported["formatVersionLabel"], json!("4"));
        assert_eq!(unsupported["layoutLabel"], json!("rows"));
        assert_eq!(chatbox_plan_archive("not json".to_string()), None);
        assert_eq!(chatbox_plan_archive("[]".to_string()), None);
        assert_eq!(
            chatbox_plan_archive(r#"{"entries": []}"#.to_string()),
            None
        );

        let resolved = json_value(
            &chatbox_resolve_resources(
                json!({
                    "entries": ["resources/000000.png", "resources/000001.jpg"],
                    "resources": [
                        {"id": "exact", "path": "resources/000000.png"},
                        {"id": "url", "path": "file:///tmp/out/resources/000001.jpg"},
                        {"id": "encoded", "path": "resources%2F000000.png"},
                        {"id": "missing", "path": "resources/none.png"}
                    ]
                })
                .to_string(),
            )
            .expect("resource plan"),
        );
        assert_eq!(
            resolved["resolved"]["exact"],
            json!({"entry": "resources/000000.png", "matchedBy": "exact"})
        );
        assert_eq!(
            resolved["resolved"]["url"],
            json!({"entry": "resources/000001.jpg", "matchedBy": "suffix"})
        );
        assert_eq!(
            resolved["resolved"]["encoded"],
            json!({"entry": "resources/000000.png", "matchedBy": "normalized"})
        );
        assert_eq!(
            resolved["resolved"]["missing"],
            json!({"entry": null, "matchedBy": null})
        );
        assert_eq!(chatbox_resolve_resources("not json".to_string()), None);
        assert_eq!(chatbox_resolve_resources("[]".to_string()), None);

        // V2 mapped plan (V3-shaped): resolved ids, chain, times and image counts.
        // Raw text keeps the source key order: the fallback session id hashes
        // `JsonArray.toString()`, whose key order is the input order.
        let session = r#"{
            "name": "No IDs",
            "messages": [
                {"role": "user", "content": "hi", "timestamp": "2024-01-02T03:04:05.678Z"},
                {"role": "assistant", "content": "yo", "timestamp": 1700000005000}
            ]
        }"#
        .to_string();
        let plan = json_value(
            &chatbox_plan_session(session, "[]".to_string(), 4242).expect("v2 mapped plan"),
        );
        // Legacy Kotlin `List.toString()` separates message objects with ", ".
        assert_eq!(plan["id"], json!("013f1ce6-49ce-38bd-851e-ddf533cc874b"));
        assert_eq!(plan["name"], json!("No IDs"));
        assert_eq!(plan["title"], json!("No IDs"));
        assert_eq!(plan["createdAt"], json!(1_700_000_005_000_i64));
        assert_eq!(plan["updatedAt"], json!(1_704_164_645_678_i64));
        assert_eq!(plan["missingImageCount"], json!(0));
        assert_eq!(
            plan["messages"][0]["id"],
            json!("3d15a890-d7e3-3587-9454-002211e127ae")
        );
        assert_eq!(plan["messages"][0]["parentId"], json!(""));
        assert_eq!(
            plan["messages"][1]["id"],
            json!("d02bf583-17cb-360d-8f7e-cf1c6f2dac62")
        );
        assert_eq!(
            plan["messages"][1]["parentId"],
            json!("3d15a890-d7e3-3587-9454-002211e127ae")
        );
        assert_eq!(plan["messages"][1]["active"], json!(true));
        assert_eq!(chatbox_plan_session("not json".to_string(), "[]".to_string(), 1), None);
        assert_eq!(chatbox_plan_session("{}".to_string(), "not json".to_string(), 1), None);
        // The legacy V2 export keeps its old raw/nullable shape.
        assert_eq!(
            json_value(&chatbox_parse_session("{}".to_string(), 7).unwrap())["id"],
            Value::Null
        );

        // V3 plan now carries resolved createdAt and pinnedAt through the FFI.
        let rows = concat!(
            r#"{"type":"session","session":{"id":"v","name":"V","starred":true},"meta":{}}"#,
            "\n",
            r#"{"type":"message","message":{"threadId":"t","messageId":"m1","createdAt":10,"message":{"id":"m1","role":"user","contentParts":[{"type":"text","text":"q"}]}}}"#
        );
        let v3 = json_value(
            &chatbox_v3_parse_session(rows.to_string(), "{}".to_string(), "".to_string(), 5)
                .expect("v3 plan"),
        );
        assert_eq!(v3["title"], json!("V"));
        assert_eq!(v3["createdAt"], json!(10));
        assert_eq!(v3["updatedAt"], json!(10));
        assert_eq!(v3["pinnedAt"], json!(10));
        assert_eq!(
            chatbox_v3_parse_session("[]".to_string(), "{}".to_string(), "".to_string(), 5),
            None
        );
    }

    #[test]
    fn tool_definitions_and_anthropic_stream_wire_contracts() {
        // P0-6: shared tool table (names, instructions, definitions, client set).
        let raw = tool_definitions_plan("{}".to_string()).expect("tool definitions");
        let table = json_value(&raw);
        assert_eq!(table["names"]["independentSearch"], json!("simplechat_independent_search"));
        assert_eq!(table["names"]["independentFetch"], json!("simplechat_independent_fetch"));
        assert_eq!(table["names"]["generateImage"], json!("generate_image"));
        assert_eq!(table["names"]["deepseekWebSearch"], json!("deepseek_web_search"));
        assert_eq!(table["names"]["deepseekReadUrl"], json!("deepseek_read_url"));
        assert_eq!(table["names"]["independentSearchKind"], json!("independent_web_search"));
        assert_eq!(
            table["clientToolNames"],
            json!([
                "simplechat_independent_search",
                "simplechat_independent_fetch",
                "generate_image"
            ])
        );
        assert_eq!(table["imageTool"]["name"], json!("generate_image"));
        assert!(table["instructions"]["imageTool"]
            .as_str()
            .unwrap()
            .starts_with("SimpleChat provides generate_image"));
        assert!(table["instructions"]["serverSearch"]
            .as_str()
            .unwrap()
            .contains("server-side web search tool"));
        assert!(table["instructions"]["webTool"]
            .as_str()
            .unwrap()
            .contains("Use the web tools listed"));
        assert_eq!(table["webToolDefinitions"].as_array().unwrap().len(), 2);
        assert_eq!(tool_definitions_plan("not json".to_string()), None);
        assert_eq!(tool_definitions_plan("[]".to_string()), None);

        let names = |raw: &str| -> Vec<String> {
            json_value(raw)
                .as_array()
                .unwrap()
                .iter()
                .map(|tool| tool["name"].as_str().unwrap().to_string())
                .collect()
        };
        assert_eq!(tool_web_tools(false, true, true), "[]");
        assert_eq!(
            names(&tool_web_tools(true, true, true)),
            ["simplechat_independent_search", "simplechat_independent_fetch"]
        );
        assert_eq!(
            names(&tool_web_tools(true, true, false)),
            ["simplechat_independent_fetch"]
        );

        let runtime = tool_runtime_instruction(
            json!({"webConfigured": true, "webEnabled": false, "webFetchEnabled": false,
                   "imageConfigured": false, "imageExposed": false, "webSwitchOn": false})
            .to_string(),
        )
        .expect("runtime instruction");
        assert!(runtime.contains("web_search=configured_but_disabled_by_user"));
        assert!(runtime.contains("image_generation=unavailable"));
        assert!(runtime.contains("The user disabled web search for this turn: do not search."));
        assert_eq!(tool_runtime_instruction("not json".to_string()), None);
        assert_eq!(tool_runtime_instruction("[]".to_string()), None);

        // P0-6: Anthropic SSE payload decode + error extraction.
        let decode = |data: &str, accept: bool| -> Value {
            json_value(
                &anthropic_stream_decode_payload(data.to_string(), accept)
                    .expect("decode result"),
            )
        };
        assert_eq!(decode(r#"{"type":"message_stop"}"#, false)["result"], "done");
        assert_eq!(decode("[DONE]", false)["result"], "done");
        assert_eq!(decode("{oops", false)["result"], "ignore");
        assert_eq!(decode(r#"{"type":"ping"}"#, false)["result"], "ignore");
        let error = decode(r#"{"type":"error","error":{"message":"boom"}}"#, false);
        assert_eq!(
            error["events"],
            json!([{"kind": "error", "value": {"message": "boom"}}])
        );
        let text = decode(
            r#"{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}"#,
            false,
        );
        assert_eq!(
            text["events"],
            json!([{"kind": "text_delta", "value": {"index": 0, "text": "hi"}}])
        );
        let block = decode(
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"#,
            false,
        );
        assert_eq!(
            block["events"][0]["value"]["block"],
            json!({"type": "text", "text": "", "citations": []})
        );
        let tool = decode(
            r#"{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{}}}"#,
            true,
        );
        assert_eq!(
            tool["events"],
            json!([{"kind": "tool_call_delta", "value": {"index": 1, "id": "call1", "name": "generate_image", "arguments": null}}])
        );
        assert_eq!(
            decode(
                r#"{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{}}}"#,
                false
            )["events"],
            json!([])
        );
        assert_eq!(
            anthropic_stream_error_message(r#"{"error":{"message":"rate limit"}}"#.to_string())
                .as_deref(),
            Some("rate limit")
        );
        assert_eq!(
            anthropic_stream_error_message("Bad Gateway".to_string()).as_deref(),
            Some("Bad Gateway")
        );
        assert_eq!(anthropic_stream_error_message("   ".to_string()), None);
    }
}
