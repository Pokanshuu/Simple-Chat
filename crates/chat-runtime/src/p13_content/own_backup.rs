//! Own backup wire rules (P0-2): `simplechat-backup` v2 JSON and
//! `simplechat-archive` v1 ZIP (manifest + `backup.json` + markdown documents).
//!
//! The host (Kotlin/Swift) keeps stream/JSON tokenising, file/ZIP reads and
//! writes, base64-byte/disk IO, UUIDs and localization. Everything that decides
//! **what a backup file means** lives here and is reachable through
//! `chat-core-ffi::own_backup` (JSON-plan functions, camelCase):
//!
//! Import (one FFI call per unit the host already streams):
//! - [`header_plan`] (`ownBackupHeaderPlan`): top-level `format`/`version` gate
//!   (`simplechat-backup`, v2; messages match the old `OwnBackupStream.open`
//!   errors), defaults for presets/favorite folders/favorites and the declared
//!   conversation count.
//! - [`session_header_plan`] (`ownBackupSessionHeaderPlan`): one conversation
//!   header (everything except `messages`) with every default filled in.
//! - [`attachment_plan`] (`ownBackupAttachmentPlan`): per-attachment
//!   inline-vs-disk decision. Images with non-empty `data` are written to disk
//!   when the host offers an image store; everything else keeps its `data`
//!   inline. `data`-less attachments are rejected like the old decoder did.
//! - [`message_plan`] (`ownBackupMessagePlan`): one message with defaults
//!   filled in, so the host never needs a second schema/default table.
//! - [`file_plan`] (`ownBackupFilePlan`): whole `backup.json` (single-file own
//!   backup / archive member) with the same gate; return the normalized file
//!   plus the gate so callers can distinguish "not our version" from "not
//!   JSON".
//!
//! Export (host streams IO; Rust supplies every byte of JSON framing/order):
//! - [`export_open`], [`export_conversation_open`], [`export_message_plan`],
//!   [`export_conversation_close`], [`export_tail`] compose the compact
//!   `writeBackupStream` document. Message plans are text/stream parts so a
//!   stored image is base64-streamed by the host without building a full
//!   message string; attachment metadata keeps the old key order and
//!   `path: null`.
//! - [`file_json`] (`ownBackupFileJson`): canonical whole-document JSON for the
//!   pretty in-memory exports (`exportBackup()` / `exportConversation()`).
//!
//! Archive (`simplechat-archive`):
//! - [`archive_plan`] (`ownBackupArchivePlan`): manifest JSON (exact byte
//!   layout), entry names (`manifest.json`, `backup.json`,
//!   `markdown/<name>`) and document count.
//! - [`archive_read_plan`] (`ownBackupArchiveReadPlan`): manifest routing:
//!   `simplechat-archive` → `backup.json`; legacy DeepSeek extension
//!   (`export_format_version: 3`, `simplechat_extension_version: 1`,
//!   `simplechat_backup: "user.json"`) → `user.json`; anything else is foreign.
//! - [`document_name`] (`ownBackupDocumentName`): `NNNN-<sanitized title>.md`
//!   with the old illegal-character/control/trim/60-UTF-16-unit rules.
//!
//! Remaining host responsibilities (intentionally not here): JSON tokenising
//! and streaming (`JsonStream`), file/ZIP IO, base64 encode/decode and image
//! bytes, UUID/temporary names, localized prompts, and the compaction boundary
//! check ([`restorable_compactions`] is exposed for it; the caller supplies the
//! imported message ids).

use std::fmt::Write as _;

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::ser::PrettyFormatter;
use serde_json::{Map, Serializer, Value};

pub const FORMAT: &str = "simplechat-backup";
pub const VERSION: i64 = 2;
pub const ARCHIVE_FORMAT: &str = "simplechat-archive";
pub const ARCHIVE_VERSION: i64 = 1;
pub const MANIFEST_ENTRY: &str = "manifest.json";
pub const BACKUP_ENTRY: &str = "backup.json";
pub const LEGACY_DEEPSEEK_ENTRY: &str = "user.json";
pub const MARKDOWN_DIR: &str = "markdown";
pub const ARCHIVE_APP: &str = "SimpleChat";
pub const MAX_DOCUMENT_TITLE_UNITS: usize = 60;
pub const DEFAULT_DOCUMENT_NAME: &str = "conversation";
/// Same bound as `MaxCompactionSummaryChars` in `CompactionCheckpoint.kt`.
pub const MAX_COMPACTION_SUMMARY_CHARS: usize = 262_144;

// ── Wire models (Kotlin `Backup*` / `Attachment` field order & defaults) ──

fn default_true() -> bool {
    true
}

fn default_status() -> String {
    "DONE".to_string()
}

fn default_provider() -> String {
    "DEEPSEEK".to_string()
}

fn default_format() -> String {
    FORMAT.to_string()
}

fn default_version() -> i64 {
    VERSION
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum AttachmentKind {
    #[serde(rename = "IMAGE")]
    Image,
    #[serde(rename = "TEXT")]
    Text,
}

/// Mirrors `Attachment` (`Attachment.kt`) in declaration order.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Attachment {
    pub kind: AttachmentKind,
    pub name: String,
    #[serde(default)]
    pub mime: String,
    /// Inline base64 for images / plain text for TEXT attachments; empty for a
    /// stored image (bytes live in `path`).
    pub data: String,
    #[serde(default)]
    pub width: i32,
    #[serde(default)]
    pub height: i32,
    #[serde(default)]
    pub path: Option<String>,
    #[serde(default)]
    pub file_id: Option<String>,
    #[serde(default)]
    pub file_endpoint: Option<String>,
    #[serde(default)]
    pub file_account: Option<String>,
    #[serde(default)]
    pub original_text_chars: i32,
    #[serde(default)]
    pub original_bytes: i64,
    #[serde(default)]
    pub remote_image: bool,
}

impl Attachment {
    fn is_image(&self) -> bool {
        self.kind == AttachmentKind::Image
    }

    fn is_stored(&self) -> bool {
        self.path
            .as_deref()
            .map(|path| !path.trim_matches(kotlin_is_whitespace).is_empty())
            .unwrap_or(false)
    }
}

/// Mirrors `BackupMessage` in declaration order. `timeline` is kept opaque
/// (`ReplyBlock` is a network-domain payload schema, not a backup rule); the
/// array shape is still validated so a malformed message fails before any
/// attachment is written to disk.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Message {
    pub id: String,
    #[serde(default)]
    pub parent_id: String,
    #[serde(default)]
    pub variant_index: i32,
    #[serde(default = "default_true")]
    pub active: bool,
    pub role: String,
    pub content: String,
    #[serde(default)]
    pub attachments: Vec<Attachment>,
    #[serde(default)]
    pub reasoning: Option<String>,
    #[serde(default = "default_status")]
    pub status: String,
    #[serde(default)]
    pub error_message: Option<String>,
    #[serde(default)]
    pub model: Option<String>,
    #[serde(default)]
    pub thinking_ms: Option<i64>,
    #[serde(default)]
    pub ttft_ms: Option<i64>,
    #[serde(default)]
    pub tps: Option<f32>,
    #[serde(default)]
    pub timeline: Vec<Value>,
    #[serde(default)]
    pub stop_reason: Option<String>,
    #[serde(default)]
    pub image_generation: bool,
    pub created_at: i64,
    #[serde(default)]
    pub version_group: Option<String>,
    #[serde(default)]
    pub is_deleted_node: bool,
}

/// Mirrors `BackupCompaction`; every field is required.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Compaction {
    pub id: String,
    pub through_message_id: String,
    pub summary: String,
    pub created_at: i64,
    pub updated_at: i64,
}

/// Conversation without `messages`: the streaming header unit and the prefix
/// of the streamed export object.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConversationHeader {
    pub id: String,
    pub title: String,
    pub mode: String,
    #[serde(default = "default_provider")]
    pub provider: String,
    #[serde(default)]
    pub model: String,
    #[serde(default)]
    pub system_prompt: Option<String>,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub pinned_at: Option<i64>,
    pub created_at: i64,
    pub updated_at: i64,
    #[serde(default)]
    pub enabled_preset_ids: Vec<String>,
    #[serde(default)]
    pub compactions: Vec<Compaction>,
    #[serde(default = "default_true")]
    pub memory_enabled: bool,
    #[serde(default)]
    pub agent_session: Option<String>,
}

/// Full `BackupConversation` in `Backup.kt` declaration order.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Conversation {
    pub id: String,
    pub title: String,
    pub mode: String,
    #[serde(default = "default_provider")]
    pub provider: String,
    #[serde(default)]
    pub model: String,
    #[serde(default)]
    pub system_prompt: Option<String>,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub pinned_at: Option<i64>,
    pub created_at: i64,
    pub updated_at: i64,
    #[serde(default)]
    pub enabled_preset_ids: Vec<String>,
    #[serde(default)]
    pub messages: Vec<Message>,
    #[serde(default)]
    pub compactions: Vec<Compaction>,
    #[serde(default = "default_true")]
    pub memory_enabled: bool,
    #[serde(default)]
    pub agent_session: Option<String>,
}

/// Mirrors `BackupPreset`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Preset {
    pub id: String,
    pub name: String,
    pub content: String,
    #[serde(default)]
    pub sort_order: i32,
    pub created_at: i64,
    #[serde(default)]
    pub updated_at: i64,
}

/// Mirrors `BackupFavoriteFolder`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FavoriteFolder {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub sort_order: i32,
    pub created_at: i64,
    pub updated_at: i64,
}

/// Mirrors `BackupFavorite`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Favorite {
    pub id: String,
    #[serde(default)]
    pub message_id: Option<String>,
    pub conversation_id: String,
    pub conversation_title: String,
    pub role: String,
    pub content: String,
    pub preview: String,
    #[serde(default)]
    pub note: Option<String>,
    #[serde(default)]
    pub attachments: Vec<Attachment>,
    #[serde(default)]
    pub attachment_names: Vec<String>,
    #[serde(default)]
    pub image_count: i32,
    pub message_created_at: i64,
    pub created_at: i64,
    #[serde(default)]
    pub folder_ids: Vec<String>,
}

/// Mirrors `BackupFile`; used for whole-document import/export only.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupFile {
    #[serde(default = "default_format")]
    pub format: String,
    #[serde(default = "default_version")]
    pub version: i64,
    pub exported_at: i64,
    #[serde(default)]
    pub conversations: Vec<Conversation>,
    #[serde(default)]
    pub presets: Vec<Preset>,
    #[serde(default)]
    pub favorite_folders: Vec<FavoriteFolder>,
    #[serde(default)]
    pub favorites: Vec<Favorite>,
}

// ── Gate ─────────────────────────────────────────────────────────────────

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Gate {
    pub ok: bool,
    pub error_kind: Option<&'static str>,
    pub error_message: Option<String>,
}

impl Gate {
    fn ok() -> Self {
        Self { ok: true, error_kind: None, error_message: None }
    }
}

/// `format` as the old streaming reader saw it: strings decode to their
/// content, scalars to their JSON literal, arrays/objects to their JSON text,
/// null/missing to `None`.
fn format_text(value: Option<&Value>) -> Option<String> {
    match value {
        None | Some(Value::Null) => None,
        Some(Value::String(text)) => Some(text.clone()),
        Some(other) => Some(other.to_string()),
    }
}

/// Kotlin `String.toIntOrNull()` (optional sign, ASCII digits, `Int` range).
fn kotlin_to_int_or_null(text: &str) -> Option<i32> {
    let bytes = text.as_bytes();
    let (negative, digits) = match bytes.first() {
        Some(b'+') => (false, &bytes[1..]),
        Some(b'-') => (true, &bytes[1..]),
        _ => (false, bytes),
    };
    if digits.is_empty() || !digits.iter().all(u8::is_ascii_digit) {
        return None;
    }
    let mut value: i64 = 0;
    for digit in digits {
        value = value.checked_mul(10)?.checked_add(i64::from(digit - b'0'))?;
        if value > i64::from(i32::MAX) + 1 {
            return None;
        }
    }
    let signed = if negative { -value } else { value };
    if signed < i64::from(i32::MIN) || signed > i64::from(i32::MAX) {
        return None;
    }
    Some(signed as i32)
}

/// Old `OwnBackupStream.open` version handling: missing defaults to `VERSION`
/// (2), a number or numeric string is parsed as an `Int`, anything else is -1.
fn version_of(value: Option<&Value>) -> i64 {
    match value {
        None => VERSION,
        Some(Value::Number(number)) => number
            .as_i64()
            .filter(|v| *v >= i64::from(i32::MIN) && *v <= i64::from(i32::MAX))
            .unwrap_or(-1),
        Some(Value::String(text)) => kotlin_to_int_or_null(text).map(i64::from).unwrap_or(-1),
        _ => -1,
    }
}

fn gate_for(format: Option<String>, version: i64) -> Gate {
    if format.as_deref() != Some(FORMAT) {
        return Gate {
            ok: false,
            error_kind: Some("format"),
            error_message: Some("Unrecognized backup format".to_string()),
        };
    }
    if version != VERSION {
        return Gate {
            ok: false,
            error_kind: Some("version"),
            error_message: Some(format!(
                "Unsupported backup version {version} (expected {VERSION})"
            )),
        };
    }
    Gate::ok()
}

fn take_array<T: DeserializeOwned>(root: &mut Map<String, Value>, key: &str) -> Option<Vec<T>> {
    match root.remove(key) {
        None => Some(Vec::new()),
        // Kotlin's `beginArray()` / non-null List decoding rejects `null`.
        Some(Value::Null) => None,
        Some(value) => serde_json::from_value(value).ok(),
    }
}

// ── Import plans ─────────────────────────────────────────────────────────

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct HeaderPlan {
    gate: Gate,
    format: Option<String>,
    version: i64,
    exported_at: Option<i64>,
    conversation_count: i64,
    presets: Vec<Preset>,
    favorite_folders: Vec<FavoriteFolder>,
    favorites: Vec<Favorite>,
}

/// Top-level own-backup header (`format`, `version`, `exportedAt`, presets,
/// favorite folders, favorites) plus the gate.
///
/// Accepts either a full top-level object (`conversations` is counted, never
/// decoded) or the streamed header the host builds with `conversationCount`
/// (no `conversations` key). Unknown fields are ignored.
///
/// Returns `None` when the request is not a JSON object, `conversations` is
/// present but not an array, or any of presets/favoriteFolders/favorites is
/// malformed — mirroring the old `decodeFromString` failures. A format/version
/// mismatch is *not* `None`: it is reported through `gate`.
pub fn header_plan(request_json: &str) -> Option<String> {
    let value: Value = serde_json::from_str(request_json).ok()?;
    let Value::Object(mut root) = value else { return None };
    let format = format_text(root.get("format"));
    let version = version_of(root.get("version"));
    let gate = gate_for(format.clone(), version);
    let exported_at = root.get("exportedAt").and_then(Value::as_i64);
    let conversation_count = match root.get("conversations") {
        Some(Value::Array(conversations)) => conversations.len() as i64,
        Some(_) => return None,
        None => root
            .get("conversationCount")
            .and_then(Value::as_i64)
            .unwrap_or(0)
            .max(0),
    };
    let presets = take_array::<Preset>(&mut root, "presets")?;
    let favorite_folders = take_array::<FavoriteFolder>(&mut root, "favoriteFolders")?;
    let favorites = take_array::<Favorite>(&mut root, "favorites")?;
    serde_json::to_string(&HeaderPlan {
        gate,
        format,
        version,
        exported_at,
        conversation_count,
        presets,
        favorite_folders,
        favorites,
    })
    .ok()
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct FilePlan {
    gate: Gate,
    file: Option<BackupFile>,
}

/// Whole own-backup document (`backup.json`) import plan.
///
/// Whole-document decoding keeps the old `BackupFile` defaults: a missing
/// `format`/`version` means `simplechat-backup` v2 (older writers such as the
/// legacy DeepSeek `user.json` extension may omit defaulted fields), while an
/// explicit mismatch goes through the gate. On a gate mismatch the plan carries
/// the gate error and `file: null` (so a v1 file reports the version error
/// instead of a generic parse failure). A gate-valid but malformed document
/// (missing `exportedAt`, wrong field types, non-array `conversations`, …)
/// returns `None`.
pub fn file_plan(raw_json: &str) -> Option<String> {
    let value: Value = serde_json::from_str(raw_json).ok()?;
    let gate = {
        let root = value.as_object()?;
        // `BackupFile.format` / `.version` have defaults in the old model:
        // absent → current constants; present → must match the gate.
        let format = match root.get("format") {
            None => Some(FORMAT.to_string()),
            Some(value) => format_text(Some(value)),
        };
        gate_for(
            format,
            version_of(root.get("version")),
        )
    };
    if !gate.ok {
        return serde_json::to_string(&FilePlan { gate, file: None }).ok();
    }
    let mut file: BackupFile = serde_json::from_value(value).ok()?;
    file.format = FORMAT.to_string();
    file.version = VERSION;
    serde_json::to_string(&FilePlan {
        gate,
        file: Some(file),
    })
    .ok()
}

/// One conversation header (the host streams the `messages` array itself).
/// `messages` in the input is ignored; unknown fields are ignored; every
/// default is materialized. Returns `None` for a malformed header.
pub fn session_header_plan(session_json: &str) -> Option<String> {
    let value: Value = serde_json::from_str(session_json).ok()?;
    let Value::Object(mut root) = value else { return None };
    root.remove("messages");
    let header: ConversationHeader = serde_json::from_value(Value::Object(root)).ok()?;
    serde_json::to_string(&header).ok()
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct AttachmentPlanRequest {
    attachment: Attachment,
    #[serde(default)]
    data_present: bool,
    #[serde(default)]
    data_non_empty: bool,
    #[serde(default)]
    can_store_images: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct AttachmentPlan {
    /// `"store"`: the host decodes the base64 file stream to its image store
    /// and uses the returned path. `"inline"`: the host puts the decoded data
    /// text back into `data` and keeps `path`.
    action: &'static str,
    attachment: Attachment,
}

/// Inline-vs-disk decision for one attachment record.
///
/// Request: `{attachment, dataPresent, dataNonEmpty, canStoreImages}` where
/// `attachment.data` is a placeholder. Decision (old `OwnBackupStream` rule):
/// `store` iff the attachment is an image, the `data` field was present with
/// non-empty decoded text, and the host offers `storeImageStream`; otherwise
/// `inline`. An attachment whose `data` field was absent is rejected (`None`),
/// exactly like the old required-field decode failure.
///
/// The returned attachment has `data: ""` so the caller can attach the bytes
/// it read/stored. `path` is passed through; for `store` the caller replaces
/// it with the newly stored file name.
pub fn attachment_plan(request_json: &str) -> Option<String> {
    let request: AttachmentPlanRequest = serde_json::from_str(request_json).ok()?;
    if !request.data_present {
        return None;
    }
    let mut attachment = request.attachment;
    let action = if attachment.is_image() && request.data_non_empty && request.can_store_images {
        "store"
    } else {
        "inline"
    };
    attachment.data.clear();
    serde_json::to_string(&AttachmentPlan { action, attachment }).ok()
}

/// Normalized message (every default materialized, unknown fields dropped,
/// `timeline` passed through). Missing required fields or wrong types return
/// `None`.
pub fn message_plan(message_json: &str) -> Option<String> {
    let message: Message = serde_json::from_str(message_json).ok()?;
    serde_json::to_string(&message).ok()
}

/// Compactions that can take effect after import (`Backup.kt::restorable`):
/// non-blank summary, summary length ≤ `MAX_COMPACTION_SUMMARY_CHARS` UTF-16
/// units, and `throughMessageId` among the imported message ids.
///
/// Malformed JSON inputs yield `[]` (the host passes typed models).
pub fn restorable_compactions(compactions_json: &str, message_ids_json: &str) -> String {
    let compactions: Vec<Compaction> = match serde_json::from_str(compactions_json) {
        Ok(value) => value,
        Err(_) => return "[]".to_string(),
    };
    let message_ids: Vec<String> = match serde_json::from_str(message_ids_json) {
        Ok(value) => value,
        Err(_) => return "[]".to_string(),
    };
    let kept: Vec<Compaction> = compactions
        .into_iter()
        .filter(|compaction| {
            compaction
                .summary
                .chars()
                .any(|ch| !kotlin_is_whitespace(ch))
                && compaction.summary.encode_utf16().count() <= MAX_COMPACTION_SUMMARY_CHARS
                && message_ids.iter().any(|id| id == &compaction.through_message_id)
        })
        .collect();
    serde_json::to_string(&kept).unwrap_or_else(|_| "[]".to_string())
}

// ── Archive ──────────────────────────────────────────────────────────────

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ArchiveReadPlan {
    /// `own`, `legacy-deepseek`, `foreign` or `invalid`.
    kind: &'static str,
    backup_entry: Option<&'static str>,
}

fn archive_read(kind: &'static str, backup_entry: Option<&'static str>) -> String {
    serde_json::to_string(&ArchiveReadPlan { kind, backup_entry }).expect("static archive plan")
}

/// Manifest routing for a `simplechat-archive` ZIP (or a legacy DeepSeek
/// export carrying the SimpleChat `user.json` extension).
///
/// Rules (old `ChatArchive.readBackupJson` + `ChatRepositoryImport`):
/// 1. unparseable / non-object manifest → `invalid`;
/// 2. legacy extension: numeric `export_format_version == 3`, numeric
///    `simplechat_extension_version == 1`, string `simplechat_backup ==
///    "user.json"` → `legacy-deepseek`, entry `user.json`;
/// 3. `format == "simplechat-archive"` → `own`, entry `backup.json`;
/// 4. anything else → `foreign`.
///
/// Legacy is checked before `format` (the old code read `user.json` whenever
/// the extension marker was present).
pub fn archive_read_plan(manifest_json: &str) -> String {
    let value: Value = match serde_json::from_str(manifest_json) {
        Ok(value) => value,
        Err(_) => return archive_read("invalid", None),
    };
    let Some(root) = value.as_object() else {
        return archive_read("invalid", None);
    };
    let is_int = |key: &str, expected: i64| {
        matches!(root.get(key), Some(Value::Number(number)) if number.as_i64() == Some(expected))
    };
    let legacy = is_int("export_format_version", 3)
        && is_int("simplechat_extension_version", 1)
        && matches!(root.get("simplechat_backup"), Some(Value::String(text)) if text == LEGACY_DEEPSEEK_ENTRY);
    if legacy {
        return archive_read("legacy-deepseek", Some(LEGACY_DEEPSEEK_ENTRY));
    }
    if matches!(root.get("format"), Some(Value::String(text)) if text == ARCHIVE_FORMAT) {
        return archive_read("own", Some(BACKUP_ENTRY));
    }
    archive_read("foreign", None)
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ArchivePlanRequest {
    exported_at: i64,
    conversation_count: i64,
    message_count: i64,
    preset_count: i64,
    #[serde(default)]
    document_file_names: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ArchiveManifest {
    format: &'static str,
    version: i64,
    exported_at: i64,
    conversations: i64,
    messages: i64,
    presets: i64,
    documents: i64,
    app: &'static str,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ArchivePlan {
    manifest: String,
    entries: Vec<String>,
}

/// Archive write plan: `manifest` is the exact compact `manifest.json` text
/// (`format, version, exportedAt, conversations, messages, presets, documents,
/// app` in `ChatArchive.kt` order); `entries` lists `manifest.json`,
/// `backup.json`, then `markdown/<documentFileName>` for each supplied name.
pub fn archive_plan(request_json: &str) -> Option<String> {
    let request: ArchivePlanRequest = serde_json::from_str(request_json).ok()?;
    let manifest = ArchiveManifest {
        format: ARCHIVE_FORMAT,
        version: ARCHIVE_VERSION,
        exported_at: request.exported_at,
        conversations: request.conversation_count,
        messages: request.message_count,
        presets: request.preset_count,
        documents: request.document_file_names.len() as i64,
        app: ARCHIVE_APP,
    };
    let manifest = serde_json::to_string(&manifest).ok()?;
    let mut entries = Vec::with_capacity(2 + request.document_file_names.len());
    entries.push(MANIFEST_ENTRY.to_string());
    entries.push(BACKUP_ENTRY.to_string());
    entries.extend(
        request
            .document_file_names
            .iter()
            .map(|name| format!("{MARKDOWN_DIR}/{name}")),
    );
    serde_json::to_string(&ArchivePlan { manifest, entries }).ok()
}

/// Kotlin `Char.isWhitespace()` (Java `Character.isWhitespace` ∪
/// `Character.isSpaceChar`): differs from Rust's `char::is_whitespace` for the
/// C0 separators U+001C..U+001F (Kotlin: whitespace) and U+0085 (Kotlin: not).
fn kotlin_is_whitespace(ch: char) -> bool {
    matches!(ch, '\u{001C}'..='\u{001F}') || (ch.is_whitespace() && ch != '\u{0085}')
}

fn is_iso_control(ch: char) -> bool {
    matches!(ch, '\u{0000}'..='\u{001F}' | '\u{007F}'..='\u{009F}')
}

const ILLEGAL_TITLE_CHARS: [char; 9] = ['/', '\\', ':', '*', '?', '"', '<', '>', '|'];

/// `NNNN-<title>.md`, the old `ChatArchive.documentName`:
/// 1. Kotlin `trim()` (whitespace both ends);
/// 2. replace `/ \ : * ? " < > |` and ISO control chars with `_`;
/// 3. trim `.` and space from both ends;
/// 4. take at most 60 UTF-16 code units (a pair cut in half becomes the `?`
///    the ZIP UTF-8 encoder used to write for a lone surrogate);
/// 5. all-empty/all-`_` → `conversation`;
/// 6. zero-pad the 1-based index to 4 chars.
pub fn document_name(index: i64, title: &str) -> String {
    let trimmed = title.trim_matches(kotlin_is_whitespace);
    let mut sanitized = String::with_capacity(trimmed.len());
    for ch in trimmed.chars() {
        if ILLEGAL_TITLE_CHARS.contains(&ch) || is_iso_control(ch) {
            sanitized.push('_');
        } else {
            sanitized.push(ch);
        }
    }
    let trimmed = sanitized.trim_matches(|ch| ch == '.' || ch == ' ');
    let mut safe = String::new();
    let mut units = 0usize;
    for ch in trimmed.chars() {
        let width = ch.len_utf16();
        if units + width > MAX_DOCUMENT_TITLE_UNITS {
            // `take(60)` cut a surrogate pair: the lone high surrogate became
            // `?` once ZIP encoded the entry name as UTF-8.
            if units < MAX_DOCUMENT_TITLE_UNITS && width == 2 {
                safe.push('?');
            }
            break;
        }
        safe.push(ch);
        units += width;
    }
    let meaningful = if safe.chars().any(|ch| ch != '_') {
        safe
    } else {
        DEFAULT_DOCUMENT_NAME.to_string()
    };
    let raw_index = index.to_string();
    let padding = 4usize.saturating_sub(raw_index.chars().count());
    format!("{}{raw_index}-{meaningful}.md", "0".repeat(padding))
}

// ── Export plans ─────────────────────────────────────────────────────────

/// `{"format":"simplechat-backup","version":2,"exportedAt":<n>,"conversations":[`
/// — the exact prefix `writeBackupStream` used to write.
pub fn export_open(exported_at: i64) -> String {
    format!(
        "{{\"format\":\"{FORMAT}\",\"version\":{VERSION},\"exportedAt\":{exported_at},\"conversations\":["
    )
}

/// Conversation header fields (defaults materialized) followed by
/// `,"messages":[`. The header is emitted in `BackupConversation` order minus
/// `messages`, which is where the old streaming writer appended the message
/// array. Returns `None` for a malformed header.
pub fn export_conversation_open(header_json: &str) -> Option<String> {
    let header: ConversationHeader = serde_json::from_str(header_json).ok()?;
    let mut text = serde_json::to_string(&header).ok()?;
    // Drop the closing `}` and append the messages field.
    text.pop();
    text.push_str(",\"messages\":[");
    Some(text)
}

/// Closing delimiter after a streamed conversation.
pub fn export_conversation_close() -> String {
    "]}".to_string()
}

#[derive(Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
struct ExportPart {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    text: Option<String>,
    /// Index into `message.attachments` whose raw bytes the host must
    /// base64-stream at this position.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    stream: Option<usize>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ExportMessagePlan {
    parts: Vec<ExportPart>,
}

fn push_text(parts: &mut Vec<ExportPart>, buffer: &mut String) {
    if !buffer.is_empty() {
        parts.push(ExportPart {
            text: Some(std::mem::take(buffer)),
            stream: None,
        });
    }
}

fn push_field<T: Serialize + ?Sized>(
    buffer: &mut String,
    first: &mut bool,
    name: &str,
    value: &T,
) -> Option<()> {
    if !*first {
        buffer.push(',');
    }
    *first = false;
    buffer.push('"');
    buffer.push_str(name);
    buffer.push_str("\":");
    buffer.push_str(&serde_json::to_string(value).ok()?);
    Some(())
}

/// Export plan for one message: an ordered list of text and base64-stream
/// parts. Inline attachments are complete JSON objects inside a text part;
/// a stored image (`path` non-blank) with a host attachment source becomes
/// `{"stream":<attachment index>}` between the `"data":"` and `"` pieces, with
/// the attachment's metadata emitted using `path: null` (the old streaming
/// writer's shape). With `can_stream_attachments = false` every attachment is
/// serialized inline.
pub fn export_message_plan(message_json: &str, can_stream_attachments: bool) -> Option<String> {
    let message: Message = serde_json::from_str(message_json).ok()?;
    let mut parts: Vec<ExportPart> = Vec::new();
    let mut buffer = String::new();
    buffer.push('{');
    let mut first = true;
    push_field(&mut buffer, &mut first, "id", &message.id)?;
    push_field(&mut buffer, &mut first, "parentId", &message.parent_id)?;
    push_field(&mut buffer, &mut first, "variantIndex", &message.variant_index)?;
    push_field(&mut buffer, &mut first, "active", &message.active)?;
    push_field(&mut buffer, &mut first, "role", &message.role)?;
    push_field(&mut buffer, &mut first, "content", &message.content)?;
    if !first {
        buffer.push(',');
    }
    first = false;
    buffer.push_str("\"attachments\":[");
    for (index, attachment) in message.attachments.iter().enumerate() {
        if index > 0 {
            buffer.push(',');
        }
        if can_stream_attachments && attachment.is_stored() {
            // Metadata exactly as `attachment.copy(data = "", path = null)`,
            // but with `data` replaced by the stream marker.
            let metadata = Attachment {
                data: String::new(),
                path: None,
                ..attachment.clone()
            };
            let metadata_json = serde_json::to_string(&metadata).ok()?;
            const MARKER: &str = "\"data\":\"\"";
            let position = metadata_json.find(MARKER)?;
            // Keep the opening quote of the data value in the text part; the
            // stream fills the base64 body and the next text starts with the
            // closing quote.
            let split = position + MARKER.len() - 1;
            buffer.push_str(&metadata_json[..split]);
            push_text(&mut parts, &mut buffer);
            parts.push(ExportPart {
                text: None,
                stream: Some(index),
            });
            buffer.push_str(&metadata_json[split..]);
        } else {
            buffer.push_str(&serde_json::to_string(attachment).ok()?);
        }
    }
    buffer.push(']');
    push_field(&mut buffer, &mut first, "reasoning", &message.reasoning)?;
    push_field(&mut buffer, &mut first, "status", &message.status)?;
    push_field(&mut buffer, &mut first, "errorMessage", &message.error_message)?;
    push_field(&mut buffer, &mut first, "model", &message.model)?;
    push_field(&mut buffer, &mut first, "thinkingMs", &message.thinking_ms)?;
    push_field(&mut buffer, &mut first, "ttftMs", &message.ttft_ms)?;
    push_field(&mut buffer, &mut first, "tps", &message.tps)?;
    push_field(&mut buffer, &mut first, "timeline", &message.timeline)?;
    push_field(&mut buffer, &mut first, "stopReason", &message.stop_reason)?;
    push_field(&mut buffer, &mut first, "imageGeneration", &message.image_generation)?;
    push_field(&mut buffer, &mut first, "createdAt", &message.created_at)?;
    push_field(&mut buffer, &mut first, "versionGroup", &message.version_group)?;
    push_field(&mut buffer, &mut first, "isDeletedNode", &message.is_deleted_node)?;
    buffer.push('}');
    push_text(&mut parts, &mut buffer);
    serde_json::to_string(&ExportMessagePlan { parts }).ok()
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ExportTailRequest {
    #[serde(default)]
    presets: Vec<Preset>,
    #[serde(default)]
    favorite_folders: Vec<FavoriteFolder>,
    #[serde(default)]
    favorites: Vec<Favorite>,
}

/// Trailing top-level sections after `conversations`: closes the conversations
/// array and emits `presets`, `favoriteFolders`, `favorites` in order, then the
/// object's closing brace. Compact JSON (the old writer pretty-printed each
/// preset/favorite element; whitespace is the only difference).
pub fn export_tail(request_json: &str) -> Option<String> {
    let value: Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    let request: ExportTailRequest = serde_json::from_value(value).ok()?;
    let mut out = String::from("],\"presets\":");
    out.push_str(&serde_json::to_string(&request.presets).ok()?);
    out.push_str(",\"favoriteFolders\":");
    out.push_str(&serde_json::to_string(&request.favorite_folders).ok()?);
    out.push_str(",\"favorites\":");
    out.push_str(&serde_json::to_string(&request.favorites).ok()?);
    out.push('}');
    Some(out)
}

/// Canonical whole-document JSON from a backup model JSON. `pretty` uses the
/// 4-space Kotlin `prettyPrint` layout (`exportBackup()`/`exportConversation()`
/// shape); otherwise compact. `format`/`version` are normalized to the current
/// wire constants.
pub fn file_json(request_json: &str, pretty: bool) -> Option<String> {
    let mut file: BackupFile = serde_json::from_str(request_json).ok()?;
    file.format = FORMAT.to_string();
    file.version = VERSION;
    if pretty {
        let mut out = Vec::new();
        let formatter = PrettyFormatter::with_indent(b"    ");
        let mut serializer = Serializer::with_formatter(&mut out, formatter);
        file.serialize(&mut serializer).ok()?;
        String::from_utf8(out).ok()
    } else {
        serde_json::to_string(&file).ok()
    }
}

// ── Tests ────────────────────────────────────────────────────────────────

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn decode(raw: &str) -> Value {
        serde_json::from_str(raw).expect("valid plan json")
    }

    fn model_message() -> Value {
        json!({
            "id": "m1",
            "role": "assistant",
            "content": "正文",
            "createdAt": 10
        })
    }

    fn header_json(extra: &str) -> String {
        format!(
            r#"{{"id":"c1","title":"标题","mode":"CREATIVE","createdAt":1,"updatedAt":2{extra}}}"#
        )
    }

    // ── Gate ──────────────────────────────────────────────────────────

    #[test]
    fn header_plan_gate_matches_old_open_semantics() {
        let ok = decode(&header_plan(
            r#"{"format":"simplechat-backup","version":2,"exportedAt":5,"conversations":[],"presets":[],"favoriteFolders":[],"favorites":[]}"#,
        )
        .unwrap());
        assert_eq!(ok["gate"], json!({"ok": true, "errorKind": null, "errorMessage": null}));
        assert_eq!(ok["format"], json!("simplechat-backup"));
        assert_eq!(ok["version"], json!(2));
        assert_eq!(ok["exportedAt"], json!(5));
        assert_eq!(ok["conversationCount"], json!(0));
        assert_eq!(ok["presets"], json!([]));
        assert_eq!(ok["favoriteFolders"], json!([]));
        assert_eq!(ok["favorites"], json!([]));

        // Missing version defaulted to the current version (old `var version = VERSION`).
        let missing = decode(&header_plan(r#"{"format":"simplechat-backup"}"#).unwrap());
        assert_eq!(missing["gate"]["ok"], json!(true));
        assert_eq!(missing["version"], json!(2));
        // Missing exportedAt is fine for the streaming header (old `open` ignored it).
        assert_eq!(missing["exportedAt"], Value::Null);

        // Wrong format wins over a wrong version; messages are the exact old ones.
        for (raw, kind, message) in [
            (r#"{"format":"chatbox-backup","version":1}"#, "format", "Unrecognized backup format"),
            (r#"{"version":2}"#, "format", "Unrecognized backup format"),
            (r#"{"format":"simplechat-backup","version":1}"#, "version", "Unsupported backup version 1 (expected 2)"),
            (r#"{"format":"simplechat-backup","version":-1}"#, "version", "Unsupported backup version -1 (expected 2)"),
            (r#"{"format":"simplechat-backup","version":"x"}"#, "version", "Unsupported backup version -1 (expected 2)"),
            (r#"{"format":"simplechat-backup","version":2.0}"#, "version", "Unsupported backup version -1 (expected 2)"),
            (r#"{"format":"simplechat-backup","version":null}"#, "version", "Unsupported backup version -1 (expected 2)"),
        ] {
            let plan = decode(&header_plan(raw).unwrap());
            assert_eq!(plan["gate"]["ok"], json!(false), "{raw}");
            assert_eq!(plan["gate"]["errorKind"], json!(kind), "{raw}");
            assert_eq!(plan["gate"]["errorMessage"], json!(message), "{raw}");
        }

        // Numeric string accepted like `textValue()?.toIntOrNull()`; int range enforced.
        let numeric = decode(&header_plan(r#"{"format":"simplechat-backup","version":"2"}"#).unwrap());
        assert_eq!(numeric["gate"]["ok"], json!(true));
        let big = decode(&header_plan(r#"{"format":"simplechat-backup","version":2147483648}"#).unwrap());
        assert_eq!(big["gate"]["errorMessage"], json!("Unsupported backup version -1 (expected 2)"));
        assert_eq!(kotlin_to_int_or_null("+2"), Some(2));
        assert_eq!(kotlin_to_int_or_null(" 2"), None);
        assert_eq!(kotlin_to_int_or_null("2147483648"), None);
    }

    #[test]
    fn header_plan_counts_conversations_and_streams_header_only() {
        let full = decode(&header_plan(
            r#"{"format":"simplechat-backup","version":2,"exportedAt":9,"conversations":[{"id":"a"},{"id":"b"},{"id":"c"}],"unknown":{"x":1}}"#,
        )
        .unwrap());
        assert_eq!(full["conversationCount"], json!(3));
        assert!(full.get("conversations").is_none());

        // The streaming host replaces `conversations` with the scanned count.
        let streamed = decode(&header_plan(
            r#"{"format":"simplechat-backup","version":2,"conversationCount":7}"#,
        )
        .unwrap());
        assert_eq!(streamed["conversationCount"], json!(7));

        // A non-array conversations value failed the old `beginArray()`.
        assert!(header_plan(r#"{"format":"simplechat-backup","version":2,"conversations":{}}"#).is_none());
        assert!(header_plan("not json").is_none());
        assert!(header_plan("[]").is_none());
    }

    #[test]
    fn header_plan_defaults_presets_folders_and_favorites() {
        let plan = decode(&header_plan(
            r#"{"format":"simplechat-backup","version":2,"exportedAt":3,
                "presets":[{"id":"p","name":"预设","content":"内容","createdAt":1}],
                "favoriteFolders":[{"id":"f","name":"夹","createdAt":2,"updatedAt":3}],
                "favorites":[{"id":"fav","conversationId":"c","conversationTitle":"会话","role":"user",
                    "content":"正文","preview":"预览","messageCreatedAt":4,"createdAt":5,
                    "attachments":[{"kind":"IMAGE","name":"图","data":"AAAA"}],
                    "folderIds":["f"]}]}"#,
        )
        .unwrap());
        assert_eq!(plan["presets"], json!([{"id":"p","name":"预设","content":"内容","sortOrder":0,"createdAt":1,"updatedAt":0}]));
        assert_eq!(plan["favoriteFolders"], json!([{"id":"f","name":"夹","sortOrder":0,"createdAt":2,"updatedAt":3}]));
        let favorite = &plan["favorites"][0];
        assert_eq!(favorite["messageId"], Value::Null);
        assert_eq!(favorite["note"], Value::Null);
        assert_eq!(favorite["attachmentNames"], json!([]));
        assert_eq!(favorite["imageCount"], json!(0));
        let attachment = &favorite["attachments"][0];
        assert_eq!(attachment["kind"], json!("IMAGE"));
        assert_eq!(attachment["mime"], json!(""));
        assert_eq!(attachment["data"], json!("AAAA"));
        assert_eq!(attachment["width"], json!(0));
        assert_eq!(attachment["path"], Value::Null);
        assert_eq!(attachment["originalBytes"], json!(0));
        assert_eq!(attachment["remoteImage"], json!(false));

        // Malformed arrays / wrong element types fail like the old decoders.
        assert!(header_plan(r#"{"format":"simplechat-backup","version":2,"presets":null}"#).is_none());
        assert!(header_plan(r#"{"format":"simplechat-backup","version":2,"presets":{}}"#).is_none());
        assert!(header_plan(r#"{"format":"simplechat-backup","version":2,"presets":[{"id":"p"}]}"#).is_none());
        assert!(header_plan(r#"{"format":"simplechat-backup","version":2,"favorites":[{"id":"f"}]}"#).is_none());
        // Unknown attachment kinds fail like the Kotlin enum decoder.
        assert!(header_plan(
            r#"{"format":"simplechat-backup","version":2,"presets":[],"favorites":[{"id":"f","conversationId":"c","conversationTitle":"t","role":"r","content":"c","preview":"p","messageCreatedAt":1,"createdAt":1,"attachments":[{"kind":"AUDIO","name":"a","data":""}]}]}"#,
        )
        .is_none());
    }

    // ── Whole-file plan ───────────────────────────────────────────────

    #[test]
    fn file_plan_fills_old_backup_defaults() {
        // A minimal v2 file: no presets/favorites/compactions/attachments and
        // none of the newer optional fields.
        let raw = r#"{"format":"simplechat-backup","version":2,"exportedAt":7,
            "conversations":[{"id":"c","title":"t","mode":"CREATIVE","createdAt":1,"updatedAt":2,
                "messages":[{"id":"m","role":"user","content":"hi","createdAt":3}]}]}"#;
        let plan = decode(&file_plan(raw).unwrap());
        assert_eq!(plan["gate"]["ok"], json!(true));
        let file = &plan["file"];
        assert_eq!(file["format"], json!("simplechat-backup"));
        assert_eq!(file["version"], json!(2));
        assert_eq!(file["exportedAt"], json!(7));
        assert_eq!(file["presets"], json!([]));
        assert_eq!(file["favoriteFolders"], json!([]));
        assert_eq!(file["favorites"], json!([]));
        let conversation = &file["conversations"][0];
        assert_eq!(conversation["provider"], json!("DEEPSEEK"));
        assert_eq!(conversation["model"], json!(""));
        assert_eq!(conversation["systemPrompt"], Value::Null);
        assert_eq!(conversation["pinned"], json!(false));
        assert_eq!(conversation["pinnedAt"], Value::Null);
        assert_eq!(conversation["enabledPresetIds"], json!([]));
        assert_eq!(conversation["compactions"], json!([]));
        assert_eq!(conversation["memoryEnabled"], json!(true));
        assert_eq!(conversation["agentSession"], Value::Null);
        let message = &conversation["messages"][0];
        assert_eq!(
            message,
            &json!({
                "id": "m", "parentId": "", "variantIndex": 0, "active": true,
                "role": "user", "content": "hi", "attachments": [],
                "reasoning": null, "status": "DONE", "errorMessage": null,
                "model": null, "thinkingMs": null, "ttftMs": null, "tps": null,
                "timeline": [], "stopReason": null, "imageGeneration": false,
                "createdAt": 3, "versionGroup": null, "isDeletedNode": false
            })
        );
        // Field order is the Kotlin declaration order (wire golden).
        let text = file_plan(raw).unwrap();
        let id_at = text.find("\"id\":\"c\"").unwrap();
        let title_at = text.find("\"title\":\"t\"").unwrap();
        let mode_at = text.find("\"mode\":\"CREATIVE\"").unwrap();
        assert!(id_at < title_at && title_at < mode_at);
    }

    #[test]
    fn file_plan_reports_gate_errors_and_rejects_malformed_documents() {
        // A v1 file reports the version error even though its shape is v1.
        let old = decode(&file_plan(r#"{"format":"simplechat-backup","version":1,"conversations":[{"slotIndex":0}]}"#).unwrap());
        assert_eq!(old["gate"]["ok"], json!(false));
        assert_eq!(old["gate"]["errorKind"], json!("version"));
        assert_eq!(old["gate"]["errorMessage"], json!("Unsupported backup version 1 (expected 2)"));
        assert_eq!(old["file"], Value::Null);

        // Format mismatch is a format error.
        let foreign = decode(&file_plan(r#"{"format":"chatbox-backup","version":2,"exportedAt":1}"#).unwrap());
        assert_eq!(foreign["gate"]["errorKind"], json!("format"));
        assert_eq!(foreign["file"], Value::Null);

        // Whole-file defaults: an absent format/version is the current pair. The
        // legacy DeepSeek `user.json` extension is written with `encodeDefaults =
        // false`, so `{"exportedAt":1}` must still decode (old `BackupFile` defaults).
        let legacy = decode(&file_plan(r#"{"exportedAt":1}"#).unwrap());
        assert_eq!(legacy["gate"]["ok"], json!(true));
        assert_eq!(legacy["file"]["format"], json!("simplechat-backup"));
        assert_eq!(legacy["file"]["version"], json!(2));
        assert_eq!(legacy["file"]["conversations"], json!([]));
        assert_eq!(legacy["file"]["presets"], json!([]));
        // Explicit null / wrong values are still gated.
        let null_format = decode(&file_plan(r#"{"format":null,"version":2,"exportedAt":1}"#).unwrap());
        assert_eq!(null_format["gate"]["errorKind"], json!("format"));
        assert_eq!(null_format["file"], Value::Null);
        let null_version = decode(&file_plan(r#"{"format":"simplechat-backup","version":null,"exportedAt":1}"#).unwrap());
        assert_eq!(null_version["gate"]["errorKind"], json!("version"));

        // Gate-valid but malformed: missing exportedAt, wrong types, bad nested data.
        assert!(file_plan(r#"{"format":"simplechat-backup","version":2,"conversations":[]}"#).is_none());
        assert!(file_plan(r#"{"format":"simplechat-backup","version":2,"exportedAt":"1"}"#).is_none());
        assert!(file_plan(r#"{"format":"simplechat-backup","version":"2","exportedAt":1}"#).is_none());
        assert!(file_plan(r#"{"format":"simplechat-backup","version":2,"exportedAt":1,"conversations":{}}"#).is_none());
        assert!(file_plan(r#"{"format":"simplechat-backup","version":2,"exportedAt":1,"presets":null}"#).is_none());
        assert!(file_plan(
            r#"{"format":"simplechat-backup","version":2,"exportedAt":1,"conversations":[{"id":"c","title":"t","mode":"CREATIVE","createdAt":1,"updatedAt":1,"messages":[{"id":"m","role":"user","content":"x"}]}]}"#,
        )
        .is_none());
        assert!(file_plan("not json").is_none());
    }

    #[test]
    fn file_plan_round_trips_every_field_in_kotlin_order() {
        let raw = json!({
            "format": "simplechat-backup",
            "version": 2,
            "exportedAt": 1_700_000_000_000i64,
            "conversations": [{
                "id": "c1", "title": "中文\"标题", "mode": "ROLEPLAY", "provider": "OPENCODE_GO",
                "model": "deepseek-flash", "systemPrompt": "保持第三人称", "pinned": true,
                "pinnedAt": 1_700_000_000_001i64, "createdAt": 1_699_000_000_000i64,
                "updatedAt": 1_700_000_000_000i64, "enabledPresetIds": ["p1", "p2"],
                "memoryEnabled": false, "agentSession": "{\"providerId\":\"DEEPSEEK\"}",
                "compactions": [{"id":"cmp","throughMessageId":"m1","summary":"前情","createdAt":2,"updatedAt":3}],
                "messages": [{
                    "id": "m1", "parentId": "m0", "variantIndex": 1, "active": false,
                    "role": "assistant", "content": "正文\n\"转义\"😀\u{0000}", "reasoning": "思考",
                    "status": "STOPPED", "errorMessage": "err", "model": "deepseek-flash",
                    "thinkingMs": 1200, "ttftMs": 300, "tps": 42.5,
                    "timeline": [{"type":"text","text":"A","citations":[]},{"type":"search_result","id":"s"}],
                    "stopReason": "max_tokens", "imageGeneration": true, "createdAt": 1_700_000_000_002i64,
                    "versionGroup": "g", "isDeletedNode": true,
                    "attachments": [
                        {"kind":"IMAGE","name":"shot.png","mime":"image/jpeg","data":"AAAA","width":100,"height":50,
                         "path":"old.png","fileId":"fid","fileEndpoint":"ep","fileAccount":"acc","originalTextChars":7,
                         "originalBytes":8,"remoteImage":true},
                        {"kind":"TEXT","name":"设定.md","mime":"","data":"# 世界观","width":0,"height":0,
                         "path":null,"fileId":null,"fileEndpoint":null,"fileAccount":null,
                         "originalTextChars":0,"originalBytes":0,"remoteImage":false}
                    ]
                }]
            }],
            "presets": [{"id":"p1","name":"慢节奏","content":"放慢","sortOrder":2,"createdAt":1,"updatedAt":2}],
            "favoriteFolders": [{"id":"default","name":"收藏","sortOrder":0,"createdAt":1,"updatedAt":2}],
            "favorites": [{
                "id":"fav","messageId":"m1","conversationId":"c1","conversationTitle":"会话","role":"assistant",
                "content":"正文","preview":"预览","note":"备注",
                "attachments":[{"kind":"IMAGE","name":"图","mime":"image/png","data":"AAAA","width":1,"height":2,
                    "path":null,"fileId":null,"fileEndpoint":null,"fileAccount":null,
                    "originalTextChars":0,"originalBytes":0,"remoteImage":false}],
                "attachmentNames":["设定.txt"],"imageCount":1,"messageCreatedAt":3,"createdAt":4,"folderIds":["default"]
            }]
        });
        let plan = decode(&file_plan(&raw.to_string()).unwrap());
        assert_eq!(plan["file"], raw);

        // Streaming header plan of the same conversation: all header fields, no messages.
        let header = decode(&session_header_plan(&raw["conversations"][0].to_string()).unwrap());
        let mut expected = raw["conversations"][0].clone();
        expected.as_object_mut().unwrap().remove("messages");
        assert_eq!(header, expected);
    }

    // ── Session header / message / attachment plans ───────────────────

    #[test]
    fn session_header_plan_ignores_messages_and_fills_defaults() {
        let plan = decode(&session_header_plan(&header_json(",\"messages\":[{\"bad\":true}]")).unwrap());
        assert!(plan.get("messages").is_none());
        assert_eq!(plan["provider"], json!("DEEPSEEK"));
        assert_eq!(plan["model"], json!(""));
        assert_eq!(plan["systemPrompt"], Value::Null);
        assert_eq!(plan["pinned"], json!(false));
        assert_eq!(plan["pinnedAt"], Value::Null);
        assert_eq!(plan["enabledPresetIds"], json!([]));
        assert_eq!(plan["compactions"], json!([]));
        assert_eq!(plan["memoryEnabled"], json!(true));
        assert_eq!(plan["agentSession"], Value::Null);

        assert!(session_header_plan(r#"{"id":"c","title":"t","mode":"CREATIVE","createdAt":1}"#).is_none());
        assert!(session_header_plan(r#"{"id":"c","title":"t","createdAt":1,"updatedAt":2}"#).is_none());
        assert!(session_header_plan(r#"{"id":"c","title":"t","mode":"CREATIVE","createdAt":1,"updatedAt":2,"compactions":[{"id":"x"}]}"#).is_none());
        // Error messages and modes are open strings (no enum validation in the old model).
        let stopped = decode(&session_header_plan(&header_json(",\"mode\":\"CUSTOM\"")).unwrap());
        assert_eq!(stopped["mode"], json!("CUSTOM"));
    }

    #[test]
    fn message_plan_materializes_defaults_and_validates_required_fields() {
        let plan = decode(&message_plan(&model_message().to_string()).unwrap());
        assert_eq!(plan["parentId"], json!(""));
        assert_eq!(plan["variantIndex"], json!(0));
        assert_eq!(plan["active"], json!(true));
        assert_eq!(plan["status"], json!("DONE"));
        assert_eq!(plan["attachments"], json!([]));
        assert_eq!(plan["timeline"], json!([]));
        assert_eq!(plan["imageGeneration"], json!(false));
        assert_eq!(plan["isDeletedNode"], json!(false));
        // Wire order: content precedes attachments precedes reasoning.
        let text = message_plan(&model_message().to_string()).unwrap();
        let content = text.find("\"content\":\"正文\"").unwrap();
        let attachments = text.find("\"attachments\":[]").unwrap();
        let reasoning = text.find("\"reasoning\":null").unwrap();
        assert!(content < attachments && attachments < reasoning);

        // `role`, `content`, `createdAt` and `id` stay required; null lists fail.
        for raw in [
            r#"{"id":"m","content":"x","createdAt":1}"#,
            r#"{"id":"m","role":"user","createdAt":1}"#,
            r#"{"id":"m","role":"user","content":"x"}"#,
            r#"{"role":"user","content":"x","createdAt":1}"#,
            r#"{"id":"m","role":"user","content":"x","createdAt":1,"attachments":null}"#,
            r#"{"id":"m","role":"user","content":"x","createdAt":1,"timeline":{}}"#,
            r#"{"id":"m","role":"user","content":"x","createdAt":1,"status":null}"#,
        ] {
            assert!(message_plan(raw).is_none(), "{raw}");
        }
    }

    #[test]
    fn attachment_plan_decides_store_vs_inline_and_rejects_missing_data() {
        let image = r#"{"kind":"IMAGE","name":"new","mime":"image/png","data":"","path":null}"#;
        let store = decode(&attachment_plan(&format!(
            r#"{{"attachment":{image},"dataPresent":true,"dataNonEmpty":true,"canStoreImages":true}}"#
        ))
        .unwrap());
        assert_eq!(store["action"], json!("store"));
        assert_eq!(store["attachment"]["data"], json!(""));
        assert_eq!(store["attachment"]["name"], json!("new"));
        assert_eq!(store["attachment"]["mime"], json!("image/png"));

        // No image store on this host (unit-test naming) → keep base64 inline.
        let inline = decode(&attachment_plan(&format!(
            r#"{{"attachment":{image},"dataPresent":true,"dataNonEmpty":true,"canStoreImages":false}}"#
        ))
        .unwrap());
        assert_eq!(inline["action"], json!("inline"));

        // Empty data: an already stored / empty image keeps its inline form.
        let empty = decode(&attachment_plan(&format!(
            r#"{{"attachment":{image},"dataPresent":true,"dataNonEmpty":false,"canStoreImages":true}}"#
        ))
        .unwrap());
        assert_eq!(empty["action"], json!("inline"));

        // Text attachments never go to the image store even with data present.
        let text = r#"{"kind":"TEXT","name":"设定.md","data":""}"#;
        let keep = decode(&attachment_plan(&format!(
            r#"{{"attachment":{text},"dataPresent":true,"dataNonEmpty":true,"canStoreImages":true}}"#
        ))
        .unwrap());
        assert_eq!(keep["action"], json!("inline"));
        assert_eq!(keep["attachment"]["kind"], json!("TEXT"));

        // An image that already has a path but non-empty data is stored again
        // (new path replaces the old one); with empty data the old path is kept.
        let stored = r#"{"kind":"IMAGE","name":"old","data":"","path":"existing.png"}"#;
        let kept = decode(&attachment_plan(&format!(
            r#"{{"attachment":{stored},"dataPresent":true,"dataNonEmpty":false,"canStoreImages":true}}"#
        ))
        .unwrap());
        assert_eq!(kept["action"], json!("inline"));
        assert_eq!(kept["attachment"]["path"], json!("existing.png"));

        // `data` absent: the old required-field decode failed → None.
        assert!(attachment_plan(&format!(
            r#"{{"attachment":{image},"dataPresent":false,"dataNonEmpty":false,"canStoreImages":true}}"#
        ))
        .is_none());
        assert!(attachment_plan(r#"{"attachment":{"kind":"IMAGE","name":"x"},"dataPresent":true}"#).is_none());
        assert!(attachment_plan(r#"{"attachment":{"kind":"IMAGE","data":""},"dataPresent":true}"#).is_none());
        // The attachment's own unknown `dataPresent`-like keys are ignored; the
        // decision comes from the top-level flags only.
        let ignored = decode(&attachment_plan(
            r#"{"attachment":{"kind":"IMAGE","name":"x","data":"","dataPresent":false},"dataPresent":true,"dataNonEmpty":true,"canStoreImages":true}"#,
        )
        .unwrap());
        assert_eq!(ignored["action"], json!("store"));
        assert!(attachment_plan("not json").is_none());
    }

    // ── Archive ───────────────────────────────────────────────────────

    #[test]
    fn archive_plan_manifest_and_entries_match_old_zip_layout() {
        let plan = decode(
            &archive_plan(
                r#"{"exportedAt":123,"conversationCount":2,"messageCount":5,"presetCount":1,"documentFileNames":["0001-雨夜.md","0002-第二稿.md"]}"#,
            )
            .unwrap(),
        );
        assert_eq!(
            plan["manifest"],
            json!(r#"{"format":"simplechat-archive","version":1,"exportedAt":123,"conversations":2,"messages":5,"presets":1,"documents":2,"app":"SimpleChat"}"#)
        );
        assert_eq!(
            plan["entries"],
            json!(["manifest.json", "backup.json", "markdown/0001-雨夜.md", "markdown/0002-第二稿.md"])
        );

        // Empty database: still manifest + backup only.
        let empty = decode(
            &archive_plan(r#"{"exportedAt":9,"conversationCount":0,"messageCount":0,"presetCount":0,"documentFileNames":[]}"#).unwrap(),
        );
        assert_eq!(
            empty["manifest"],
            json!(r#"{"format":"simplechat-archive","version":1,"exportedAt":9,"conversations":0,"messages":0,"presets":0,"documents":0,"app":"SimpleChat"}"#)
        );
        assert_eq!(empty["entries"], json!(["manifest.json", "backup.json"]));

        assert!(archive_plan("not json").is_none());
        assert!(archive_plan(r#"{"exportedAt":1}"#).is_none());
        assert!(archive_plan(r#"{"exportedAt":1,"conversationCount":1,"messageCount":1,"presetCount":1,"documentFileNames":"x"}"#).is_none());
    }

    #[test]
    fn archive_read_plan_routes_own_legacy_and_foreign_manifests() {
        let own = decode(&archive_read_plan(r#"{"format":"simplechat-archive","version":1}"#));
        assert_eq!(own, json!({"kind":"own","backupEntry":"backup.json"}));
        // Old `readBackupJson` accepted a type that is not a string only if it
        // was not primitive; numbers/bools are not our format.
        let foreign = decode(&archive_read_plan(r#"{"format":"chatbox-backup","formatVersion":3}"#));
        assert_eq!(foreign, json!({"kind":"foreign","backupEntry":null}));
        assert_eq!(decode(&archive_read_plan(r#"{"format":123}"#))["kind"], json!("foreign"));
        assert_eq!(decode(&archive_read_plan(r#"{"format":null}"#))["kind"], json!("foreign"));

        // Legacy DeepSeek extension: numeric 3 / numeric 1 / string "user.json".
        let legacy = decode(&archive_read_plan(
            r#"{"export_format_version":3,"simplechat_extension_version":1,"simplechat_backup":"user.json"}"#,
        ));
        assert_eq!(legacy, json!({"kind":"legacy-deepseek","backupEntry":"user.json"}));
        // Legacy wins even if `format` happens to be ours (old read used user.json then).
        let both = decode(&archive_read_plan(
            r#"{"format":"simplechat-archive","export_format_version":3,"simplechat_extension_version":1,"simplechat_backup":"user.json"}"#,
        ));
        assert_eq!(both["backupEntry"], json!("user.json"));
        // `toString() == "3"` in Kotlin: numeric 3.0 / "3" / other markers do NOT match.
        for raw in [
            r#"{"export_format_version":3.0,"simplechat_extension_version":1,"simplechat_backup":"user.json"}"#,
            r#"{"export_format_version":"3","simplechat_extension_version":1,"simplechat_backup":"user.json"}"#,
            r#"{"export_format_version":3,"simplechat_extension_version":"1","simplechat_backup":"user.json"}"#,
            r#"{"export_format_version":3,"simplechat_extension_version":1,"simplechat_backup":"backup.json"}"#,
            r#"{"export_format_version":4,"simplechat_extension_version":1,"simplechat_backup":"user.json"}"#,
        ] {
            assert_eq!(decode(&archive_read_plan(raw))["kind"], json!("foreign"), "{raw}");
        }

        assert_eq!(decode(&archive_read_plan("{oops"))["kind"], json!("invalid"));
        assert_eq!(decode(&archive_read_plan("[]"))["kind"], json!("invalid"));
        assert_eq!(decode(&archive_read_plan(""))["kind"], json!("invalid"));
    }

    #[test]
    fn document_name_matches_old_kotlin_vectors() {
        assert_eq!(document_name(1, "雨夜/序章: 第一稿"), "0001-雨夜_序章_ 第一稿.md");
        assert_eq!(document_name(7, "标题"), "0007-标题.md");
        assert_eq!(document_name(123, "标题"), "0123-标题.md");
        assert_eq!(document_name(1, "   "), "0001-conversation.md");
        assert_eq!(document_name(1, "///"), "0001-conversation.md");
        assert_eq!(document_name(1, "..标题.. "), "0001-标题.md");
        assert_eq!(document_name(1, "___"), "0001-conversation.md");
        assert_eq!(document_name(1, ""), "0001-conversation.md");
        assert_eq!(document_name(10_000, "标题"), "10000-标题.md");
        assert_eq!(document_name(-1, "标题"), "00-1-标题.md");
        // Every illegal character plus ISO control chars → `_`.
        assert_eq!(document_name(2, "a\\b*c?d\"e<f>g|h\u{0001}i\u{007f}j"), "0002-a_b_c_d_e_f_g_h_i_j.md");
        // External whitespace is trimmed; inner whitespace survives.
        assert_eq!(document_name(1, "\t  a b \n"), "0001-a b.md");
        // U+00A0 is Kotlin whitespace; U+0085 is control → `_`.
        assert_eq!(document_name(1, "\u{00A0}标题\u{00A0}"), "0001-标题.md");
        assert_eq!(document_name(1, "a\u{0085}b"), "0001-a_b.md");

        // Max 60 UTF-16 units; `长` is 1 unit, emoji is 2 units.
        let long = document_name(1, &"长".repeat(200));
        assert_eq!(long, format!("0001-{}.md", "长".repeat(60)));
        assert!(long.chars().count() < 80);
        let emoji = document_name(1, &"😀".repeat(40));
        assert_eq!(emoji, format!("0001-{}.md", "😀".repeat(30)));
        // 59 ASCII + one emoji: unit 60 is the high surrogate; ZIP wrote `?`.
        let split = document_name(1, &format!("{}😀", "a".repeat(59)));
        assert_eq!(split, format!("0001-{}?.md", "a".repeat(59)));
        // 58 ASCII + emoji fits exactly in 60 units and is kept.
        let fits = document_name(1, &format!("{}😀", "a".repeat(58)));
        assert_eq!(fits, format!("0001-{}😀.md", "a".repeat(58)));
    }

    // ── Compaction boundary ───────────────────────────────────────────

    #[test]
    fn restorable_compactions_apply_blank_length_and_boundary_rules() {
        let too_long = "x".repeat(MAX_COMPACTION_SUMMARY_CHARS + 1);
        // Emoji are 2 UTF-16 units each: 131_073 emoji exceed the 262_144 limit
        // even though they are fewer than 262_144 chars.
        let emoji_too_long = "😀".repeat(MAX_COMPACTION_SUMMARY_CHARS / 2 + 1);
        let just_fits = "😀".repeat(MAX_COMPACTION_SUMMARY_CHARS / 2);
        let compactions = json!([
            {"id":"keep","throughMessageId":"u","summary":"有效的","createdAt":1,"updatedAt":2},
            {"id":"missing","throughMessageId":"gone","summary":"边界没导入","createdAt":1,"updatedAt":2},
            {"id":"blank","throughMessageId":"u","summary":"  \n\t","createdAt":1,"updatedAt":2},
            {"id":"space","throughMessageId":"u","summary":"\u{00A0}\u{3000}","createdAt":1,"updatedAt":2},
            {"id":"long","throughMessageId":"u","summary":too_long,"createdAt":1,"updatedAt":2},
            {"id":"emojiLong","throughMessageId":"u","summary":emoji_too_long,"createdAt":1,"updatedAt":2},
            {"id":"emojiFits","throughMessageId":"u","summary":just_fits,"createdAt":1,"updatedAt":2}
        ]);
        let kept = decode(&restorable_compactions(
            &compactions.to_string(),
            &json!(["u"]).to_string(),
        ));
        let ids: Vec<&str> = kept.as_array().unwrap().iter().map(|c| c["id"].as_str().unwrap()).collect();
        assert_eq!(ids, vec!["keep", "emojiFits"]);
        // Defaults filled like the other plans.
        assert_eq!(kept[0]["summary"], json!("有效的"));
        assert_eq!(restorable_compactions("not json", "[]"), "[]");
        assert_eq!(restorable_compactions("[]", "not json"), "[]");
    }

    // ── Export framing & golden wire layout ───────────────────────────

    fn compose_stream(
        exported_at: i64,
        conversation_opens: &[String],
        messages: &[Vec<String>],
        tail: &str,
    ) -> String {
        let mut out = export_open(exported_at);
        for (index, open) in conversation_opens.iter().enumerate() {
            if index > 0 {
                out.push(',');
            }
            out.push_str(open);
            for (m_index, message) in messages[index].iter().enumerate() {
                if m_index > 0 {
                    out.push(',');
                }
                out.push_str(message);
            }
            out.push_str(&export_conversation_close());
        }
        out.push_str(tail);
        out
    }

    fn render_message_plan(message_json: &str, can_stream: bool, stored: &[&str]) -> String {
        let plan = decode(&export_message_plan(message_json, can_stream).unwrap());
        let mut out = String::new();
        for part in plan["parts"].as_array().unwrap() {
            if let Some(text) = part["text"].as_str() {
                out.push_str(text);
            } else {
                let index = part["stream"].as_u64().unwrap() as usize;
                out.push_str(stored[index]);
            }
        }
        out
    }

    /// Golden for the `BackupStreamTest` sample (old Kotlin `writeBackupStream`
    /// layout: header fields minus `messages` in declaration order, then
    /// `messages`, then the top-level trailing sections).
    #[test]
    fn streamed_export_golden_matches_old_kotlin_layout() {
        let header = json!({
            "id": "c1", "title": "中文\"标题", "mode": "CREATIVE",
            "provider": "DEEPSEEK", "model": "", "systemPrompt": null,
            "pinned": true, "pinnedAt": 456, "createdAt": 123, "updatedAt": 456,
            "enabledPresetIds": ["preset"],
            "compactions": [{"id":"cmp1","throughMessageId":"u","summary":"前情","createdAt":200,"updatedAt":300}],
            "memoryEnabled": true, "agentSession": null
        });
        let open = export_conversation_open(&header.to_string()).unwrap();
        assert_eq!(
            open,
            r#"{"id":"c1","title":"中文\"标题","mode":"CREATIVE","provider":"DEEPSEEK","model":"","systemPrompt":null,"pinned":true,"pinnedAt":456,"createdAt":123,"updatedAt":456,"enabledPresetIds":["preset"],"compactions":[{"id":"cmp1","throughMessageId":"u","summary":"前情","createdAt":200,"updatedAt":300}],"memoryEnabled":true,"agentSession":null,"messages":["#
        );

        let messages = [
            "{\"id\":\"u\",\"parentId\":\"\",\"variantIndex\":0,\"active\":true,\"role\":\"user\",\"content\":\"中文 😀\\n\\\"转义\\\"\",\"attachments\":[],\"reasoning\":null,\"status\":\"DONE\",\"errorMessage\":null,\"model\":null,\"thinkingMs\":null,\"ttftMs\":null,\"tps\":null,\"timeline\":[],\"stopReason\":null,\"imageGeneration\":false,\"createdAt\":123,\"versionGroup\":null,\"isDeletedNode\":false}",
            "{\"id\":\"a\",\"parentId\":\"u\",\"variantIndex\":0,\"active\":false,\"role\":\"assistant\",\"content\":\"旧分支\",\"attachments\":[],\"reasoning\":null,\"status\":\"DONE\",\"errorMessage\":null,\"model\":null,\"thinkingMs\":null,\"ttftMs\":null,\"tps\":null,\"timeline\":[],\"stopReason\":null,\"imageGeneration\":false,\"createdAt\":124,\"versionGroup\":null,\"isDeletedNode\":false}",
            "{\"id\":\"b\",\"parentId\":\"u\",\"variantIndex\":1,\"active\":true,\"role\":\"assistant\",\"content\":\"新分支\",\"attachments\":[],\"reasoning\":\"思考\",\"status\":\"DONE\",\"errorMessage\":null,\"model\":null,\"thinkingMs\":null,\"ttftMs\":null,\"tps\":null,\"timeline\":[],\"stopReason\":null,\"imageGeneration\":false,\"createdAt\":125,\"versionGroup\":null,\"isDeletedNode\":false}",
        ];
        let empty_open = export_conversation_open(
            &json!({"id":"empty","title":"Empty","mode":"CREATIVE","createdAt":123,"updatedAt":456}).to_string(),
        )
        .unwrap();
        assert_eq!(
            empty_open,
            r#"{"id":"empty","title":"Empty","mode":"CREATIVE","provider":"DEEPSEEK","model":"","systemPrompt":null,"pinned":false,"pinnedAt":null,"createdAt":123,"updatedAt":456,"enabledPresetIds":[],"compactions":[],"memoryEnabled":true,"agentSession":null,"messages":["#
        );

        let tail = export_tail(
            &json!({
                "presets": [{"id":"preset","name":"预设","content":"内容","sortOrder":0,"createdAt":100,"updatedAt":0}],
                "favoriteFolders": [], "favorites": []
            })
            .to_string(),
        )
        .unwrap();
        assert_eq!(
            tail,
            r#"],"presets":[{"id":"preset","name":"预设","content":"内容","sortOrder":0,"createdAt":100,"updatedAt":0}],"favoriteFolders":[],"favorites":[]}"#
        );

        // Compose the full stream; parse it back with the Rust import path and
        // check semantics (all branches/presets/attachments survive).
        let message_jsons = [
            json!({"id":"u","role":"user","content":"中文 😀\n\"转义\"","createdAt":123}),
            json!({"id":"a","parentId":"u","role":"assistant","content":"旧分支","active":false,"createdAt":124}),
            json!({"id":"b","parentId":"u","variantIndex":1,"role":"assistant","content":"新分支","reasoning":"思考","createdAt":125}),
        ];
        let rendered: Vec<String> = message_jsons
            .iter()
            .zip(messages.iter())
            .map(|(model, expected)| {
                let rendered = render_message_plan(&model.to_string(), true, &[]);
                assert_eq!(&rendered, expected);
                rendered
            })
            .collect();
        let stream = compose_stream(
            999,
            &[open, empty_open],
            &[rendered, vec![]],
            &tail,
        );
        assert!(stream.starts_with(r#"{"format":"simplechat-backup","version":2,"exportedAt":999,"conversations":["#));
        assert!(stream.ends_with(r#""favorites":[]}"#));
        let plan = decode(&file_plan(&stream).unwrap());
        assert_eq!(plan["gate"]["ok"], json!(true));
        let file = &plan["file"];
        assert_eq!(file["exportedAt"], json!(999));
        assert_eq!(file["conversations"].as_array().unwrap().len(), 2);
        let restored = &file["conversations"][0];
        assert_eq!(restored["messages"].as_array().unwrap().len(), 3);
        assert_eq!(restored["messages"][2]["reasoning"], json!("思考"));
        assert_eq!(restored["messages"][0]["content"], json!("中文 😀\n\"转义\""));
        assert_eq!(restored["compactions"][0]["summary"], json!("前情"));
        assert_eq!(restored["title"], json!("中文\"标题"));
        assert_eq!(file["presets"][0]["name"], json!("预设"));
        assert_eq!(file["conversations"][1]["messages"], json!([]));

        // The same document read through Rust's header gate (no explicit
        // format/version fields in the header request: the host scans them).
        let header_plan_out = decode(&header_plan(&stream).unwrap());
        assert_eq!(header_plan_out["conversationCount"], json!(2));
    }

    #[test]
    fn export_message_plan_streams_stored_images_and_keeps_metadata_order() {
        let image = json!({
            "kind":"IMAGE","name":"图.png","mime":"image/png","data":"QUJD","width":100,"height":50,
            "path":"uuid.png","fileId":null,"fileEndpoint":null,"fileAccount":null,
            "originalTextChars":0,"originalBytes":0,"remoteImage":false
        });
        let message = json!({
            "id":"m","role":"user","content":"","createdAt":1,
            "attachments":[image,
                {"kind":"TEXT","name":"a.txt","data":"原文"},
                {"kind":"IMAGE","name":"inline.png","data":"QUJD","path":null}]
        });
        let plan = decode(&export_message_plan(&message.to_string(), true).unwrap());
        let parts = plan["parts"].as_array().unwrap();
        // Text before the first stream ends with the opening data quote; the
        // stream marker is attachment 0; the next text starts with `"` and
        // contains the inline text + inline image attachments.
        assert_eq!(parts[0]["text"].as_str().unwrap().ends_with("\"data\":\""), true);
        assert_eq!(parts[1], json!({"stream": 0}));
        let after = parts[2]["text"].as_str().unwrap();
        assert!(after.starts_with("\",\"width\":100,\"height\":50,\"path\":null,\"fileId\":null"));
        assert!(after.contains(r#"{"kind":"TEXT","name":"a.txt","mime":"","data":"原文","width":0,"height":0,"path":null"#));
        assert!(after.contains(r#"{"kind":"IMAGE","name":"inline.png","mime":"","data":"QUJD","width":0,"height":0,"path":null"#));

        // Streaming the stored bytes (`QUJD` = base64 of "ABC") reconstitutes
        // a fully inline attachment, exactly like the old writer.
        let rendered = render_message_plan(&message.to_string(), true, &["QUJD"]);
        let parsed = decode(&rendered);
        assert_eq!(parsed["attachments"][0]["data"], json!("QUJD"));
        assert_eq!(parsed["attachments"][0]["path"], Value::Null);
        assert_eq!(parsed["attachments"][1]["data"], json!("原文"));
        assert_eq!(parsed["attachments"][2]["path"], Value::Null);
        assert_eq!(parsed["id"], json!("m"));
        assert_eq!(parsed["parentId"], json!(""));
        assert_eq!(parsed["status"], json!("DONE"));

        // Without an attachment source every attachment is inline (path kept).
        let inline_plan = decode(&export_message_plan(&message.to_string(), false).unwrap());
        assert_eq!(inline_plan["parts"].as_array().unwrap().len(), 1);
        let inline_text = inline_plan["parts"][0]["text"].as_str().unwrap();
        let inline = decode(inline_text);
        assert_eq!(inline["attachments"][0]["path"], json!("uuid.png"));
        assert_eq!(inline["attachments"][0]["data"], json!("QUJD"));

        // Whitespace-only path is not "stored" (`isBlank`); missing path too.
        let blank = json!({"id":"m","role":"user","content":"","createdAt":1,
            "attachments":[{"kind":"IMAGE","name":"x","data":"QQ==","path":"  "}]});
        let blank_plan = decode(&export_message_plan(&blank.to_string(), true).unwrap());
        assert_eq!(blank_plan["parts"].as_array().unwrap().len(), 1);

        // An attachment with a path but empty data is still streamed when a
        // source exists; the written JSON looks the same as the old copy.
        let empty_data = json!({"id":"m","role":"user","content":"","createdAt":1,
            "attachments":[{"kind":"IMAGE","name":"x","data":"","path":"uuid.png"}]});
        let empty_plan = decode(&export_message_plan(&empty_data.to_string(), true).unwrap());
        assert_eq!(empty_plan["parts"][1], json!({"stream": 0}));

        assert!(export_message_plan(r#"{"id":"m"}"#, true).is_none());
        assert!(export_conversation_open(r#"{"id":"c"}"#).is_none());
    }

    #[test]
    fn export_header_and_message_escape_like_kotlin_json() {
        // Old `writeJsonString`: only quote, backslash, \b \f \n \r \t and
        // other < U+0020 chars (lowercase \uXXXX) are escaped; DEL, `/`,
        // emoji and CJK stay raw.
        let message = json!({
            "id":"m","role":"user","content":"a/b\u{0001}\u{0008}\u{000C}\n\r\t\"\\\u{007F}😀",
            "createdAt":1
        });
        let rendered = render_message_plan(&message.to_string(), false, &[]);
        assert!(rendered.contains(r#""content":"a/b\u0001\b\f\n\r\t\"\\"#));
        assert!(rendered.contains("\u{007F}😀\""));
        assert!(rendered.contains(r#""reasoning":null"#));
        // `file_json` pretty uses 4-space kotlinx layout.
        let file = json!({"format":"simplechat-backup","version":2,"exportedAt":1,
            "conversations":[{"id":"c","title":"t","mode":"CREATIVE","createdAt":1,"updatedAt":2}],
            "presets":[],"favoriteFolders":[],"favorites":[]});
        let pretty = file_json(&file.to_string(), true).unwrap();
        let expected = "{\n    \"format\": \"simplechat-backup\",\n    \"version\": 2,\n    \"exportedAt\": 1,\n    \"conversations\": [\n        {\n            \"id\": \"c\",\n            \"title\": \"t\",\n            \"mode\": \"CREATIVE\",\n            \"provider\": \"DEEPSEEK\",\n            \"model\": \"\",\n            \"systemPrompt\": null,\n            \"pinned\": false,\n            \"pinnedAt\": null,\n            \"createdAt\": 1,\n            \"updatedAt\": 2,\n            \"enabledPresetIds\": [],\n            \"messages\": [],\n            \"compactions\": [],\n            \"memoryEnabled\": true,\n            \"agentSession\": null\n        }\n    ],\n    \"presets\": [],\n    \"favoriteFolders\": [],\n    \"favorites\": []\n}";
        assert_eq!(pretty, expected);
        let compact = file_json(&file.to_string(), false).unwrap();
        assert_eq!(
            compact,
            r#"{"format":"simplechat-backup","version":2,"exportedAt":1,"conversations":[{"id":"c","title":"t","mode":"CREATIVE","provider":"DEEPSEEK","model":"","systemPrompt":null,"pinned":false,"pinnedAt":null,"createdAt":1,"updatedAt":2,"enabledPresetIds":[],"messages":[],"compactions":[],"memoryEnabled":true,"agentSession":null}],"presets":[],"favoriteFolders":[],"favorites":[]}"#
        );
        // Pretty output decodes back to the same model.
        assert_eq!(file_plan(&pretty).unwrap(), file_plan(&file.to_string()).unwrap());
        assert!(file_json("not json", true).is_none());
    }

    #[test]
    fn export_tail_keeps_presets_folders_favorites_order_and_defaults() {
        let tail = export_tail(
            &json!({
                "presets": [{"id":"p","name":"n","content":"c","createdAt":1}],
                "favoriteFolders": [{"id":"default","name":"收藏","createdAt":1,"updatedAt":2}],
                "favorites": [{"id":"fav","conversationId":"c","conversationTitle":"t","role":"user",
                    "content":"c","preview":"p","messageCreatedAt":3,"createdAt":4,
                    "attachments":[{"kind":"IMAGE","name":"图","data":"AAAA"}],"folderIds":["default"]}]
            })
            .to_string(),
        )
        .unwrap();
        assert_eq!(
            tail,
            r#"],"presets":[{"id":"p","name":"n","content":"c","sortOrder":0,"createdAt":1,"updatedAt":0}],"favoriteFolders":[{"id":"default","name":"收藏","sortOrder":0,"createdAt":1,"updatedAt":2}],"favorites":[{"id":"fav","messageId":null,"conversationId":"c","conversationTitle":"t","role":"user","content":"c","preview":"p","note":null,"attachments":[{"kind":"IMAGE","name":"图","mime":"","data":"AAAA","width":0,"height":0,"path":null,"fileId":null,"fileEndpoint":null,"fileAccount":null,"originalTextChars":0,"originalBytes":0,"remoteImage":false}],"attachmentNames":[],"imageCount":0,"messageCreatedAt":3,"createdAt":4,"folderIds":["default"]}]}"#
        );
        assert!(export_tail("[]").is_none());
        // Missing sections default to empty arrays.
        assert_eq!(export_tail("{}").unwrap(), r#"],"presets":[],"favoriteFolders":[],"favorites":[]}"#);
    }
}
