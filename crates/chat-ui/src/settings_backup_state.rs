//! Settings backup/import/export feedback state owned by Rust (the 31st stateful UI registry).
//!
//! `SettingsScreen` kept three Compose fields around backup I/O:
//! - `dataMessage` — result/error text shown on Data / Diagnostics pages and
//!   produced by imports, exports, DeepSeek share import and "delete all";
//! - `importReading` — the picked backup file is being streamed into a staged
//!   temp file (blocks Back / other imports / exports);
//! - `archiveSaving` — a prepared archive is being copied to the user-chosen
//!   document destination.
//!
//! Rust owns these indicators and their transitions; progress `StateFlow`s,
//! pending temp files (`pendingImport/pendingShare/pendingArchive`), the
//! SAF/system launchers, repository I/O, coroutine scope and all UI/labels stay
//! with Compose / repositories.
//!
//! Wire default:
//! `{"message":null,"importReading":false,"archiveSaving":false}`.
//! Events (camelCase, internally tagged `type`):
//! - `beginImport` — reading=true, message=null (start streaming picked file);
//! - `finishImport{error?}` — reading=false; non-blank error sets message,
//!   omitted/null keeps it (cancellation/finally only clears reading);
//! - `beginExportPrepare` — archiveSaving=false, message=null (old prepareExport
//!   prologue; archive saving is marked only when the copy coroutine starts);
//! - `startArchiveSave` — archiveSaving=true;
//! - `finishArchiveSave` — archiveSaving=false (keeps the result message);
//! - `setMessage{message}` — set result/error text (blank clears);
//! - `clearMessage`;
//! - `reset`/`close` — defaults (idempotent; `close` keeps the handle usable
//!   until freed).
//! Restore ignores unknown fields, cleans blank messages to null, treats blank
//! input as defaults and rejects wrong types / non-object JSON.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct SettingsBackupState {
    pub message: Option<String>,
    pub import_reading: bool,
    pub archive_saving: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum SettingsBackupEvent {
    BeginImport,
    FinishImport {
        #[serde(default)]
        error: Option<String>,
    },
    BeginExportPrepare,
    StartArchiveSave,
    FinishArchiveSave,
    SetMessage {
        message: String,
    },
    ClearMessage,
    Reset,
    Close,
}

fn clean_message(message: Option<String>) -> Option<String> {
    message.filter(|message| !message.trim().is_empty())
}

impl SettingsBackupState {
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

    pub fn apply(&self, event: &SettingsBackupEvent) -> Self {
        let mut next = self.clone().normalized();
        match event {
            SettingsBackupEvent::BeginImport => {
                next.import_reading = true;
                next.message = None;
            }
            SettingsBackupEvent::FinishImport { error } => {
                next.import_reading = false;
                if let Some(error) = clean_message(error.clone()) {
                    next.message = Some(error);
                }
            }
            SettingsBackupEvent::BeginExportPrepare => {
                next.archive_saving = false;
                next.message = None;
            }
            SettingsBackupEvent::StartArchiveSave => next.archive_saving = true,
            SettingsBackupEvent::FinishArchiveSave => next.archive_saving = false,
            SettingsBackupEvent::SetMessage { message } => {
                next.message = clean_message(Some(message.clone()));
            }
            SettingsBackupEvent::ClearMessage => next.message = None,
            SettingsBackupEvent::Reset | SettingsBackupEvent::Close => return Self::default(),
        }
        next.normalized()
    }

    pub fn apply_json(&self, event_json: &str) -> Result<Self, serde_json::Error> {
        let event: SettingsBackupEvent = serde_json::from_str(event_json)?;
        Ok(self.apply(&event))
    }

    fn normalized(mut self) -> Self {
        self.message = clean_message(self.message);
        self
    }

    pub fn invariants_hold(&self) -> bool {
        self.message
            .as_ref()
            .is_none_or(|message| !message.trim().is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const DEFAULT_JSON: &str = r#"{"message":null,"importReading":false,"archiveSaving":false}"#;

    fn apply(state: &SettingsBackupState, value: serde_json::Value) -> SettingsBackupState {
        let next = state.apply_json(&value.to_string()).expect("valid event");
        assert!(next.invariants_hold(), "broken invariants: {next:?}");
        next
    }

    #[test]
    fn default_and_import_reading_lifecycle() {
        let state = SettingsBackupState::default();
        assert_eq!(state.to_json().unwrap(), DEFAULT_JSON);
        assert!(state.invariants_hold());

        let reading = apply(&state, json!({"type":"beginImport"}));
        assert_eq!(
            reading.to_json().unwrap(),
            r#"{"message":null,"importReading":true,"archiveSaving":false}"#
        );
        assert!(reading.import_reading && !reading.archive_saving);

        // Success: finish without error keeps message null and clears reading.
        let ok = apply(&reading, json!({"type":"finishImport"}));
        assert_eq!(ok.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&reading, json!({"type":"finishImport","error":null})), ok);

        // Failure: finish with error sets message atomically with reading=false.
        let failed = apply(&reading, json!({"type":"finishImport","error":"Import failed: bad zip"}));
        assert_eq!(
            failed.to_json().unwrap(),
            r#"{"message":"Import failed: bad zip","importReading":false,"archiveSaving":false}"#
        );
        // Begin clears a previous message.
        let retry = apply(&failed, json!({"type":"beginImport"}));
        assert_eq!(retry.to_json().unwrap(), r#"{"message":null,"importReading":true,"archiveSaving":false}"#);
        assert_eq!(retry.message, None);
    }

    #[test]
    fn export_prepare_save_and_finish_transitions() {
        // Prepare clears message and archiveSaving, but does not mark saving yet.
        let dirty = apply(
            &apply(&SettingsBackupState::default(), json!({"type":"setMessage","message":"old"})),
            json!({"type":"startArchiveSave"}),
        );
        assert!(dirty.archive_saving);
        let prepared = apply(&dirty, json!({"type":"beginExportPrepare"}));
        assert_eq!(
            prepared.to_json().unwrap(),
            r#"{"message":null,"importReading":false,"archiveSaving":false}"#
        );

        // Saving starts when the copy coroutine runs, keeps null message.
        let saving = apply(&prepared, json!({"type":"startArchiveSave"}));
        assert_eq!(
            saving.to_json().unwrap(),
            r#"{"message":null,"importReading":false,"archiveSaving":true}"#
        );
        // Success sets message; finish clears saving but keeps message.
        let success_message = apply(&saving, json!({"type":"setMessage","message":"Export complete"}));
        assert!(success_message.archive_saving);
        let done = apply(&success_message, json!({"type":"finishArchiveSave"}));
        assert_eq!(
            done.to_json().unwrap(),
            r#"{"message":"Export complete","importReading":false,"archiveSaving":false}"#
        );
        // Failure keeps message error, finish clears saving only.
        let failed = apply(
            &apply(&saving, json!({"type":"setMessage","message":"Export failed: no space"})),
            json!({"type":"finishArchiveSave"}),
        );
        assert_eq!(failed.message.as_deref(), Some("Export failed: no space"));
        assert!(!failed.archive_saving);
        // finish without start is safe/no-op on the flag.
        assert_eq!(apply(&done, json!({"type":"finishArchiveSave"})), done);
    }

    #[test]
    fn message_set_clear_source_flows_and_blank_normalization() {
        let state = SettingsBackupState::default();
        // ImportMode flow only sets messages while progress drives busy UI.
        let working = apply(&state, json!({"type":"setMessage","message":"Importing…"}));
        assert_eq!(working.message.as_deref(), Some("Importing…"));
        let summary = apply(&working, json!({"type":"setMessage","message":"Imported 12 conversations"}));
        assert_eq!(summary.message.as_deref(), Some("Imported 12 conversations"));
        let cleared = apply(&summary, json!({"type":"clearMessage"}));
        assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
        assert_eq!(apply(&cleared, json!({"type":"clearMessage"})), cleared);
        // Blank setMessage clears the message.
        let blank = apply(&summary, json!({"type":"setMessage","message":"   "}));
        assert_eq!(blank.message, None);
    }

    #[test]
    fn flags_are_independent_and_reset_close_clear_everything() {
        let both = apply(
            &apply(&SettingsBackupState::default(), json!({"type":"beginImport"})),
            json!({"type":"startArchiveSave"}),
        );
        assert!(both.import_reading && both.archive_saving);
        let reading_done = apply(&both, json!({"type":"finishImport"}));
        assert!(!reading_done.import_reading && reading_done.archive_saving);
        let saving_done = apply(&reading_done, json!({"type":"finishArchiveSave"}));
        assert!(!saving_done.archive_saving);

        let dirty = apply(
            &apply(&saving_done, json!({"type":"beginImport"})),
            json!({"type":"setMessage","message":"boom"}),
        );
        for kind in ["reset", "close"] {
            let cleared = apply(&dirty, json!({"type": kind}));
            assert_eq!(cleared, SettingsBackupState::default());
            assert_eq!(cleared.to_json().unwrap(), DEFAULT_JSON);
            assert_eq!(apply(&cleared, json!({"type": kind})), cleared);
        }
    }

    #[test]
    fn malformed_events_are_rejected_without_mutating_state() {
        let state = apply(&SettingsBackupState::default(), json!({"type":"beginImport"}));
        for bad in [
            r#"{"type":"unknown"}"#,
            r#"{"type":"finishImport","error":7}"#,
            r#"{"type":"setMessage"}"#,
            r#"{"type":"setMessage","message":7}"#,
            r#"{"type":"setMessage","message":false}"#,
            r#"[]"#,
            r#"null"#,
        ] {
            assert!(state.apply_json(bad).is_err(), "should reject {bad}");
        }
        // Unknown fields on valid events are ignored; events still apply.
        let failed = apply(&state, json!({"type":"finishImport","error":"bad","future":1}));
        assert!(!failed.import_reading);
        assert_eq!(failed.message.as_deref(), Some("bad"));
        let started = apply(&failed, json!({"type":"startArchiveSave","future":1}));
        assert!(started.archive_saving);
    }

    #[test]
    fn restore_cleans_blank_messages_and_rejects_bad_shapes() {
        assert_eq!(SettingsBackupState::restore("  ").unwrap(), SettingsBackupState::default());
        assert_eq!(SettingsBackupState::restore("{}").unwrap(), SettingsBackupState::default());
        assert_eq!(SettingsBackupState::restore(DEFAULT_JSON).unwrap(), SettingsBackupState::default());
        for bad in [
            "[]",
            "not json",
            r#"{"message":7}"#,
            r#"{"importReading":"yes"}"#,
            r#"{"archiveSaving":1}"#,
        ] {
            assert!(SettingsBackupState::restore(bad).is_err(), "should reject {bad}");
        }
        let cleaned = SettingsBackupState::restore(
            r#"{"message":"   ","importReading":true,"archiveSaving":true,"future":1}"#,
        )
        .unwrap();
        assert_eq!(cleaned.to_json().unwrap(), r#"{"message":null,"importReading":true,"archiveSaving":true}"#);
        let restored = SettingsBackupState::restore(
            r#"{"message":"Export complete","importReading":false,"archiveSaving":false}"#,
        )
        .unwrap();
        assert_eq!(restored.message.as_deref(), Some("Export complete"));
    }
}
