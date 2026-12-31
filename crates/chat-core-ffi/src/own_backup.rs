//! P0-2 own backup (`simplechat-backup` v2 JSON / `simplechat-archive` v1 ZIP)
//! UniFFI surface.
//!
//! All rules live in `chat_runtime::p13_content::own_backup`; these exports
//! only widen them into UniFFI-friendly JSON plans (`Option<String>` → Kotlin
//! `String?` / Swift `nil`). Every function is synchronous and pure: the caller
//! owns JSON tokenising, file/ZIP IO, base64 and image bytes, UUIDs and
//! localization.
//!
//! | export | purpose |
//! | --- | --- |
//! | `ownBackupHeaderPlan` | top-level gate + presets/favorites defaults + conversation count |
//! | `ownBackupFilePlan` | whole `backup.json` gate + normalized file |
//! | `ownBackupSessionHeaderPlan` | one conversation header (no `messages`) |
//! | `ownBackupAttachmentPlan` | inline-vs-disk decision for one attachment |
//! | `ownBackupMessagePlan` | one normalized message |
//! | `ownBackupRestorableCompactions` | compactions whose boundary survived import |
//! | `ownBackupArchiveReadPlan` | manifest routing (`own` / `legacy-deepseek` / `foreign` / `invalid`) |
//! | `ownBackupArchivePlan` | manifest JSON + archive entry names |
//! | `ownBackupDocumentName` | `NNNN-<title>.md` |
//! | `ownBackupExportOpen` / `ownBackupExportConversationOpen` / `ownBackupExportMessagePlan` / `ownBackupExportConversationClose` / `ownBackupExportTail` | streamed export framing, messages and trailing sections |
//! | `ownBackupFileJson` | canonical pretty/compact whole-document JSON |

use chat_runtime::p13_content::own_backup as rules;

/// Top-level own-backup header plan: `{gate, format, version, exportedAt,
/// conversationCount, presets, favoriteFolders, favorites}`.
///
/// Accepts a full top-level object (`conversations` is counted but not
/// decoded) or a streamed header carrying `conversationCount`. Returns `None`
/// for malformed JSON/shape; a format/version mismatch is reported through
/// `gate.errorKind` / `gate.errorMessage` with the old `OwnBackupStream.open`
/// wording (`Unrecognized backup format`, `Unsupported backup version N
/// (expected 2)`).
#[uniffi::export]
pub fn own_backup_header_plan(request_json: String) -> Option<String> {
    rules::header_plan(&request_json)
}

/// Whole own-backup document plan: `{gate, file}`. On a gate mismatch `file`
/// is `null`; a gate-valid but malformed document returns `None`.
#[uniffi::export]
pub fn own_backup_file_plan(raw_json: String) -> Option<String> {
    rules::file_plan(&raw_json)
}

/// One conversation header (the `messages` key is ignored) with every default
/// materialized. Returns `None` when required fields are missing or mistyped.
#[uniffi::export]
pub fn own_backup_session_header_plan(session_json: String) -> Option<String> {
    rules::session_header_plan(&session_json)
}

/// Inline-vs-disk decision for one attachment. Request:
/// `{attachment, dataPresent, dataNonEmpty, canStoreImages}`; response:
/// `{action: "store"|"inline", attachment}` with `data: ""` (the caller fills
/// bytes). `data`-less attachments return `None`.
#[uniffi::export]
pub fn own_backup_attachment_plan(request_json: String) -> Option<String> {
    rules::attachment_plan(&request_json)
}

/// One normalized message (defaults filled, unknown fields dropped). Required
/// fields/types are validated; invalid input returns `None`.
#[uniffi::export]
pub fn own_backup_message_plan(message_json: String) -> Option<String> {
    rules::message_plan(&message_json)
}

/// Compactions whose boundary survived import (`summary` non-blank, at most
/// 262 144 UTF-16 units, `throughMessageId` in the imported id list). Both
/// arguments are JSON arrays; malformed input yields `[]`.
#[uniffi::export]
pub fn own_backup_restorable_compactions(
    compactions_json: String,
    message_ids_json: String,
) -> String {
    rules::restorable_compactions(&compactions_json, &message_ids_json)
}

/// Manifest routing for an own archive (or legacy DeepSeek export with the
/// SimpleChat extension): `{kind, backupEntry}` where `backupEntry` is
/// `backup.json`, `user.json` or `null`.
#[uniffi::export]
pub fn own_backup_archive_read_plan(manifest_json: String) -> String {
    rules::archive_read_plan(&manifest_json)
}

/// Archive write plan. Request: `{exportedAt, conversationCount, messageCount,
/// presetCount, documentFileNames}`; response: `{manifest, entries}` with the
/// exact compact manifest text and the ZIP entry names in write order.
#[uniffi::export]
pub fn own_backup_archive_plan(request_json: String) -> Option<String> {
    rules::archive_plan(&request_json)
}

/// `NNNN-<sanitized title>.md` for the 1-based archive index; stays within 60
/// UTF-16 units of the title and falls back to `conversation`.
#[uniffi::export]
pub fn own_backup_document_name(index: i64, title: String) -> String {
    rules::document_name(index, &title)
}

/// Start of the streamed compact backup document:
/// `{"format":"simplechat-backup","version":2,"exportedAt":N,"conversations":[`.
#[uniffi::export]
pub fn own_backup_export_open(exported_at: i64) -> String {
    rules::export_open(exported_at)
}

/// One streamed conversation's prefix: normalized header fields in
/// `BackupConversation` order minus `messages`, followed by `,"messages":[`.
#[uniffi::export]
pub fn own_backup_export_conversation_open(header_json: String) -> Option<String> {
    rules::export_conversation_open(&header_json)
}

/// One streamed message as ordered `{parts: [{text} | {stream: attachmentIndex}]}`.
/// Inline attachments are complete JSON objects in a text part; an attachment
/// with a non-blank `path` becomes a `stream` marker (when
/// `canStreamAttachments`) whose base64 the caller writes between the
/// surrounding text parts, with the metadata emitted using `path: null`.
#[uniffi::export]
pub fn own_backup_export_message_plan(
    message_json: String,
    can_stream_attachments: bool,
) -> Option<String> {
    rules::export_message_plan(&message_json, can_stream_attachments)
}

/// Closing delimiter after a streamed conversation (`]}`).
#[uniffi::export]
pub fn own_backup_export_conversation_close() -> String {
    rules::export_conversation_close()
}

/// Trailing sections after `conversations` (closes the array and emits
/// `presets`, `favoriteFolders`, `favorites`, then `}`). Request:
/// `{presets, favoriteFolders, favorites}` from the host models.
#[uniffi::export]
pub fn own_backup_export_tail(request_json: String) -> Option<String> {
    rules::export_tail(&request_json)
}

/// Canonical whole-document JSON from a backup model JSON (`pretty` = old
/// 4-space readable layout, otherwise compact). `format`/`version` are
/// normalized to the current wire constants.
#[uniffi::export]
pub fn own_backup_file_json(request_json: String, pretty: bool) -> Option<String> {
    rules::file_json(&request_json, pretty)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn decode(raw: &str) -> Value {
        serde_json::from_str(raw).expect("valid json")
    }

    #[test]
    fn export_import_round_trip_through_the_uniffi_surface() {
        let header = json!({
            "id": "c1", "title": "标题", "mode": "CREATIVE", "createdAt": 1, "updatedAt": 2,
            "enabledPresetIds": ["p"], "compactions": [{"id":"cmp","throughMessageId":"u","summary":"前情","createdAt":1,"updatedAt":2}]
        });
        let open = own_backup_export_conversation_open(header.to_string()).unwrap();
        let message = json!({
            "id":"u","role":"user","content":"中文😀","createdAt":3,
            "attachments":[
                {"kind":"IMAGE","name":"图.png","mime":"image/png","data":"QUJD","path":"old.png"},
                {"kind":"TEXT","name":"a.txt","data":"原文"}
            ]
        });
        let plan = decode(&own_backup_export_message_plan(message.to_string(), true).unwrap());
        let parts = plan["parts"].as_array().unwrap();
        assert_eq!(parts[1], json!({"stream": 0}));
        let mut rendered = String::new();
        for part in parts {
            match part["text"].as_str() {
                Some(text) => rendered.push_str(text),
                None => rendered.push_str("QUJD"),
            }
        }
        let tail = own_backup_export_tail(
            json!({"presets":[{"id":"p","name":"预设","content":"正文","createdAt":1}],
                   "favoriteFolders":[],"favorites":[]})
            .to_string(),
        )
        .unwrap();
        let mut document = own_backup_export_open(999);
        document.push_str(&open);
        document.push_str(&rendered);
        document.push_str(&own_backup_export_conversation_close());
        document.push_str(&tail);

        let file_plan = decode(&own_backup_file_plan(document.clone()).unwrap());
        assert_eq!(file_plan["gate"]["ok"], json!(true));
        let file = &file_plan["file"];
        assert_eq!(file["exportedAt"], json!(999));
        assert_eq!(file["conversations"][0]["title"], json!("标题"));
        assert_eq!(file["conversations"][0]["messages"][0]["content"], json!("中文😀"));
        assert_eq!(file["conversations"][0]["messages"][0]["attachments"][0]["data"], json!("QUJD"));
        assert_eq!(file["conversations"][0]["messages"][0]["attachments"][0]["path"], Value::Null);
        assert_eq!(file["presets"][0]["name"], json!("预设"));

        // Whole-file canonical JSON (pretty) re-reads identically.
        let pretty = own_backup_file_json(document.clone(), true).unwrap();
        assert!(pretty.contains("\n    \"format\": \"simplechat-backup\""));
        assert_eq!(
            own_backup_file_plan(pretty).unwrap(),
            own_backup_file_plan(document.clone()).unwrap()
        );

        // Streaming import plans agree with the whole-file plan.
        let header_plan = decode(&own_backup_header_plan(document.clone()).unwrap());
        assert_eq!(header_plan["gate"]["ok"], json!(true));
        assert_eq!(header_plan["conversationCount"], json!(1));
        assert_eq!(header_plan["presets"][0]["name"], json!("预设"));
        let session = decode(&own_backup_session_header_plan(header.to_string()).unwrap());
        assert_eq!(session["provider"], json!("DEEPSEEK"));
        let planned = decode(
            &own_backup_message_plan(
                json!({"id":"u","role":"user","content":"中文😀","createdAt":3}).to_string(),
            )
            .unwrap(),
        );
        assert_eq!(planned["status"], json!("DONE"));
        let attachment = decode(
            &own_backup_attachment_plan(
                json!({"attachment":{"kind":"IMAGE","name":"图.png","mime":"image/png","data":""},
                       "dataPresent":true,"dataNonEmpty":true,"canStoreImages":true})
                .to_string(),
            )
            .unwrap(),
        );
        assert_eq!(attachment["action"], json!("store"));
    }

    #[test]
    fn gate_archive_and_document_name_surface() {
        // Gate messages are the old `OwnBackupStream.open` ones.
        let bad = decode(&own_backup_header_plan(r#"{"format":"simplechat-backup","version":1}"#.to_string()).unwrap());
        assert_eq!(bad["gate"]["errorMessage"], json!("Unsupported backup version 1 (expected 2)"));
        let old_file = decode(
            &own_backup_file_plan(r#"{"format":"simplechat-backup","version":1,"conversations":[]}"#.to_string())
                .unwrap(),
        );
        assert_eq!(old_file["gate"]["ok"], json!(false));
        assert_eq!(old_file["file"], Value::Null);
        assert!(own_backup_file_plan("{oops".to_string()).is_none());
        assert!(own_backup_session_header_plan(r#"{"id":"c"}"#.to_string()).is_none());

        let archive = decode(
            &own_backup_archive_plan(
                json!({"exportedAt":1,"conversationCount":0,"messageCount":0,"presetCount":0,
                       "documentFileNames":[own_backup_document_name(1, "雨夜/序章".to_string())]})
                .to_string(),
            )
            .unwrap(),
        );
        assert_eq!(
            archive["manifest"],
            json!(r#"{"format":"simplechat-archive","version":1,"exportedAt":1,"conversations":0,"messages":0,"presets":0,"documents":1,"app":"SimpleChat"}"#)
        );
        assert_eq!(archive["entries"], json!(["manifest.json", "backup.json", "markdown/0001-雨夜_序章.md"]));

        let own = decode(&own_backup_archive_read_plan(r#"{"format":"simplechat-archive","version":1}"#.to_string()));
        assert_eq!(own["backupEntry"], json!("backup.json"));
        let legacy = decode(
            &own_backup_archive_read_plan(
                r#"{"export_format_version":3,"simplechat_extension_version":1,"simplechat_backup":"user.json"}"#.to_string(),
            ),
        );
        assert_eq!(legacy["backupEntry"], json!("user.json"));
        let foreign = decode(&own_backup_archive_read_plan(r#"{"format":"chatbox-backup"}"#.to_string()));
        assert_eq!(foreign["backupEntry"], Value::Null);

        assert_eq!(own_backup_document_name(7, "标题".to_string()), "0007-标题.md");
        assert_eq!(own_backup_document_name(1, "///".to_string()), "0001-conversation.md");
    }
}
