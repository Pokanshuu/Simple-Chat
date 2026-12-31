//! UniFFI exports for DeepSeek official export / share import (P0-3).
//!
//! The host owns ZIP/file/HTTP IO and feeds UTF-8 chunks into the scanner /
//! message-reader objects; all parsing, tree planning, share preview and
//! archive/index rules live in `chat_runtime::p13_content::deepseek_archive`.
//! No object ever buffers the whole session, archive or file: peak memory is
//! `chunk + current message + completed batch`.

use std::sync::{Arc, Mutex, MutexGuard};

use chat_runtime::p13_content::deepseek_archive;
use chat_runtime::p13_content::deepseek_archive::message::{MessageError, MessageReader};
use chat_runtime::p13_content::deepseek_archive::scan::{SessionScanner, ShareScanner};
use chat_runtime::p13_content::deepseek_archive::share::ShareError;

/// Errors crossing the FFI boundary. The host maps `ShareUnavailable` /
/// `ShareNoText` to its existing localized share messages and treats `Parse`
/// as a malformed session/share payload.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum DeepSeekError {
    #[error("DeepSeek JSON error: {detail}")]
    Parse { detail: String },
    #[error("DeepSeek share is unavailable")]
    ShareUnavailable,
    #[error("DeepSeek share has no text")]
    ShareNoText,
}

fn parse_error(message: impl Into<String>) -> DeepSeekError {
    DeepSeekError::Parse {
        detail: message.into(),
    }
}

fn map_message_error(error: MessageError) -> DeepSeekError {
    match error {
        MessageError::Parse(message) => parse_error(message),
        MessageError::ShareUnavailable => DeepSeekError::ShareUnavailable,
    }
}

fn map_share_error(error: ShareError) -> DeepSeekError {
    match error {
        ShareError::Parse(message) => parse_error(message),
        ShareError::Unavailable => DeepSeekError::ShareUnavailable,
        ShareError::NoText => DeepSeekError::ShareNoText,
    }
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

// ---------------------------------------------------------------------------
// Pure planning functions
// ---------------------------------------------------------------------------

/// Plan the conversation tree from the scan JSON produced by
/// [`DeepSeekSessionScanner::finish`].
///
/// `scan_json`: `{header:{...raw scalars...}, messages:[{id,parentId,role,
/// requestHead}]}`; `session_id` is the raw id (without the `deepseek-`
/// prefix); `fallback_title` is the host's localized fallback; `now` is the
/// host clock used only when `inserted_at` is missing/invalid.
///
/// Returns `{sessionId, header, kept:[{id,parentId}], variantIndex:[{id,
/// variantIndex}], active:[ids], createdAt, repairs}` or `None` when the scan
/// is malformed, has duplicate ids or an unreachable tree.
#[uniffi::export]
pub fn deepseek_plan_session(
    scan_json: String,
    session_id: String,
    fallback_title: String,
    now: i64,
) -> Option<String> {
    deepseek_archive::plan_session_json(&scan_json, &session_id, &fallback_title, now)
}

/// Linearize the current branch from `{messages:[{id,parentId}], currentId}`
/// (raw parent edges, cycle guarded, current missing → largest id). Returns a
/// JSON array of ids.
#[uniffi::export]
pub fn deepseek_branch_of(request_json: String) -> Option<String> {
    deepseek_archive::branch_of_json(&request_json)
}

/// DeepSeek ZIP routing from the manifest/index texts and entry names.
///
/// Request: `{manifestRaw?, indexRaw?, entries:[nonDirectoryNames]}`.
/// Response: `{detected, open:"ok"|"not_deepseek"|"damaged"|"unrecognised"|
/// "unsupported", version, expectedVersion, sessionEntries, expected,
/// indexVerified, missing:[{id,title}], indexTitles}`.
#[uniffi::export]
pub fn deepseek_archive_plan(request_json: String) -> Option<String> {
    deepseek_archive::archive_plan_json(&request_json)
}

/// Extract the share id from a public DeepSeek share link, or `None` when the
/// URL is not exactly `https://chat.deepseek.com/share/<id>` (default port, no
/// credentials, id = 1–128 ASCII letters/digits/underscore/hyphen).
#[uniffi::export]
pub fn deepseek_share_id(link: String) -> Option<String> {
    deepseek_archive::share_id_from_link(&link)
}

// ---------------------------------------------------------------------------
// Streaming objects
// ---------------------------------------------------------------------------

/// Pass 1 of the official export import: feed session JSON chunks, then
/// `finish()` to get the bounded scan JSON.
#[derive(uniffi::Object)]
pub struct DeepSeekSessionScanner {
    inner: Mutex<Option<SessionScanner>>,
}

#[uniffi::export]
impl DeepSeekSessionScanner {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(Some(SessionScanner::new())),
        })
    }

    /// Feed the next UTF-8 chunk. The host keeps UTF-16 surrogate pairs inside
    /// one chunk and reads in bounded blocks (16–64KB).
    pub fn feed(&self, chunk: String) -> Result<(), DeepSeekError> {
        let mut guard = lock(&self.inner);
        let scanner = guard
            .as_mut()
            .ok_or_else(|| parse_error("scanner already finished"))?;
        scanner.feed(&chunk).map_err(parse_error)
    }

    /// Finish pass 1 and return the scan JSON. Consumes the scanner state.
    pub fn finish(&self) -> Result<String, DeepSeekError> {
        let mut guard = lock(&self.inner);
        let mut scanner = guard
            .take()
            .ok_or_else(|| parse_error("scanner already finished"))?;
        scanner.finish().map_err(parse_error)
    }
}

/// Share preview: feed payload JSON chunks, then `finish(shareId,
/// fallbackTitle, now)` returns `{title, messages, attachments, excerpt,
/// plan}` or `ShareUnavailable` / `ShareNoText` / `Parse`.
#[derive(uniffi::Object)]
pub struct DeepSeekShareScanner {
    inner: Mutex<Option<ShareScanner>>,
}

#[uniffi::export]
impl DeepSeekShareScanner {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(Some(ShareScanner::new())),
        })
    }

    pub fn feed(&self, chunk: String) -> Result<(), DeepSeekError> {
        let mut guard = lock(&self.inner);
        let scanner = guard
            .as_mut()
            .ok_or_else(|| parse_error("share scanner already finished"))?;
        scanner.feed(&chunk).map_err(parse_error)
    }

    pub fn finish(
        &self,
        share_id: String,
        fallback_title: String,
        now: i64,
    ) -> Result<String, DeepSeekError> {
        let mut guard = lock(&self.inner);
        let mut scanner = guard
            .take()
            .ok_or_else(|| parse_error("share scanner already finished"))?;
        scanner
            .finish(&share_id, &fallback_title, now)
            .map_err(map_share_error)
    }
}

enum ReaderState {
    Ready(Option<MessageReader>),
    InitError(String),
}

/// Pass 2 (export) or share import: feed payload/session chunks and receive a
/// JSON array of `BackupMessage` drafts completed by each chunk.
///
/// `mode`: `"EXPORT"` (root `messages` array; conversation scan plan) or
/// `"SHARE"` (envelope `data.biz_data.messages`; share preview plan).
/// `plan_json`: plan output from `deepseek_plan_session` (export) or the
/// `plan` object from `DeepSeekShareScanner.finish` (share).
/// `session_id`: raw id (`"s1"` or `"share-abc"`).
///
/// Draft shape: `{id, parentId, variantIndex, active, role, content,
/// reasoning?, status, thinkingMs?, timeline, stopReason?, createdAt,
/// images:[{path,name?}]}`. The host resolves `images` to attachments.
#[derive(uniffi::Object)]
pub struct DeepSeekMessageReader {
    inner: Mutex<ReaderState>,
}

#[uniffi::export]
impl DeepSeekMessageReader {
    #[uniffi::constructor]
    pub fn new(mode: String, plan_json: String, session_id: String) -> Arc<Self> {
        let state = match MessageReader::new(&mode, &plan_json, &session_id) {
            Ok(reader) => ReaderState::Ready(Some(reader)),
            Err(error) => ReaderState::InitError(error),
        };
        Arc::new(Self {
            inner: Mutex::new(state),
        })
    }

    /// Consume one chunk and return the JSON array of drafts completed so far
    /// (`"[]"` when none). Messages are emitted the moment their closing brace
    /// is parsed; the host writes each one before feeding the next chunk.
    pub fn feed(&self, chunk: String) -> Result<String, DeepSeekError> {
        let mut guard = lock(&self.inner);
        match &mut *guard {
            ReaderState::InitError(error) => Err(parse_error(error.clone())),
            ReaderState::Ready(reader) => {
                let reader = reader
                    .as_mut()
                    .ok_or_else(|| parse_error("message reader already finished"))?;
                reader.feed(&chunk).map_err(map_message_error)
            }
        }
    }

    /// Validate end of document and release the reader state. Drafts are
    /// already delivered by `feed`.
    pub fn finish(&self) -> Result<(), DeepSeekError> {
        let mut guard = lock(&self.inner);
        match &mut *guard {
            ReaderState::InitError(error) => Err(parse_error(error.clone())),
            ReaderState::Ready(reader) => {
                let mut reader = reader
                    .take()
                    .ok_or_else(|| parse_error("message reader already finished"))?;
                reader.finish().map_err(map_message_error)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn value(raw: &str) -> Value {
        serde_json::from_str(raw).expect("json")
    }

    #[test]
    fn plan_reader_share_and_archive_wire_contracts() {
        // Share link recognition (FFI).
        assert_eq!(deepseek_share_id("https://chat.deepseek.com/share/abc_1/?x=1".into()), Some("abc_1".into()));
        assert_eq!(deepseek_share_id("http://chat.deepseek.com/share/abc".into()), None);
        assert_eq!(deepseek_share_id("https://chat.deepseek.com:8443/share/abc".into()), None);

        // Export: scanner → plan → message reader over chunks.
        let session = r#"{"id":"s1","title":"T","current_message_id":2,"inserted_at":"2026-11-11T02:00:00Z","messages":[
          {"id":1,"parent_id":null,"role":"USER","fragments":[{"type":"REQUEST","content":"hi"}]},
          {"id":2,"parent_id":1,"role":"ASSISTANT","status":"FINISHED","fragments":[{"type":"RESPONSE","content":"ok"}]}
        ]}"#;
        let scanner = DeepSeekSessionScanner::new();
        scanner.feed("{\"id\":\"s1\",\"title\":\"T\",".into()).unwrap();
        scanner.feed(session["{\"id\":\"s1\",\"title\":\"T\",".len()..].to_string()).unwrap();
        let scan = scanner.finish().unwrap();
        let plan = deepseek_plan_session(scan, "s1".into(), "Fallback".into(), 1_800_000_000_000).unwrap();
        let plan_value = value(&plan);
        assert_eq!(plan_value["header"]["id"], "deepseek-s1");
        assert_eq!(plan_value["kept"].as_array().unwrap().len(), 2);
        assert_eq!(
            value(&deepseek_branch_of(json!({"messages":[{"id":1,"parentId":null},{"id":2,"parentId":1}],"currentId":2}).to_string()).unwrap()),
            json!([1, 2])
        );
        let reader = DeepSeekMessageReader::new("EXPORT".into(), plan.clone(), "s1".into());
        let first = value(&reader.feed(session[..session.len() - 1].to_string()).unwrap());
        let mut drafts: Vec<Value> = first.as_array().cloned().unwrap_or_default();
        let rest = value(&reader.feed("}".into()).unwrap());
        drafts.extend(rest.as_array().cloned().unwrap_or_default());
        assert_eq!(drafts.len(), 2);
        assert_eq!(drafts[1]["id"], "deepseek-s1-2");
        assert_eq!(drafts[1]["content"], "ok");
        assert_eq!(drafts[1]["parentId"], "deepseek-s1-1");
        reader.finish().unwrap();

        // Invalid plan is reported by feed/finish rather than failing the constructor.
        let broken = DeepSeekMessageReader::new("EXPORT".into(), "not json".into(), "s".into());
        assert!(matches!(broken.feed("{}".into()), Err(DeepSeekError::Parse { .. })));

        // Share preview + import.
        let payload = r#"{"code":0,"data":{"biz_code":0,"biz_data":{"title":"Shared","messages":[
          {"message_id":1,"parent_id":null,"role":"USER","content":"q","fragments":[{"type":"REQUEST","content":"q"}]},
          {"message_id":2,"parent_id":1,"role":"ASSISTANT","fragments":[{"type":"RESPONSE","content":"a"}]}
        ]}}}"#;
        let share_scanner = DeepSeekShareScanner::new();
        share_scanner.feed(payload.into()).unwrap();
        let preview = value(&share_scanner.finish("ex".into(), "Fallback".into(), 1).unwrap());
        assert_eq!(preview["title"], "Shared");
        assert_eq!(preview["messages"], 2);
        let share_reader = DeepSeekMessageReader::new(
            "SHARE".into(),
            preview["plan"].to_string(),
            "share-ex".into(),
        );
        let drafts = value(&share_reader.feed(payload.into()).unwrap());
        assert_eq!(drafts[0]["id"], "deepseek-share-ex-1");
        assert_eq!(drafts[1]["parentId"], "deepseek-share-ex-1");
        share_reader.finish().unwrap();

        let bad_code = payload.replace("\"code\":0", "\"code\":7");
        let share_scanner = DeepSeekShareScanner::new();
        share_scanner.feed(bad_code.clone()).unwrap();
        assert!(matches!(
            share_scanner.finish("ex".into(), "Fallback".into(), 1),
            Err(DeepSeekError::ShareUnavailable)
        ));
        let share_reader = DeepSeekMessageReader::new(
            "SHARE".into(),
            preview["plan"].to_string(),
            "share-ex".into(),
        );
        assert!(matches!(share_reader.feed(bad_code), Err(DeepSeekError::ShareUnavailable)));

        let no_text = r#"{"code":0,"data":{"biz_code":0,"biz_data":{"messages":[]}}}"#;
        let share_scanner = DeepSeekShareScanner::new();
        share_scanner.feed(no_text.into()).unwrap();
        assert!(matches!(
            share_scanner.finish("ex".into(), "Fallback".into(), 1),
            Err(DeepSeekError::ShareNoText)
        ));

        // Archive plan.
        let archive = value(
            &deepseek_archive_plan(
                json!({
                    "manifestRaw": "{\"export_format_version\":3}",
                    "indexRaw": "[{\"id\":\"a\",\"title\":\"A\"},{\"id\":\"b\",\"title\":\"B\"}]",
                    "entries": ["manifest.json", "chat_sessions/a.json"]
                })
                .to_string(),
            )
            .unwrap(),
        );
        assert_eq!(archive["detected"], true);
        assert_eq!(archive["open"], "ok");
        assert_eq!(archive["sessionEntries"], json!(["chat_sessions/a.json"]));
        assert_eq!(archive["missing"], json!([{"id":"b","title":"B"}]));
        assert_eq!(archive["expected"], 2);
        assert_eq!(archive["indexVerified"], true);
    }
}
