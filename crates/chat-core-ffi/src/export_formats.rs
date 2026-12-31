//! P1-6 export-format UniFFI surface: whole-conversation Markdown manuscripts
//! and the DeepSeek-compatible v3 archive writer rules.
//!
//! All rules live in `chat_runtime::p13_content::export_formats`; these exports
//! only widen them into camelCase JSON plans (`Option<String>` → Kotlin
//! `String?` / Swift `nil`) or plain strings. Every function is synchronous and
//! pure. The host owns database reads, file/ZIP IO, attachment bytes, locale
//! resources, the export clock and image streaming; large conversations and
//! archives are streamed one message at a time through the per-message plans.
//!
//! | export | purpose |
//! | --- | --- |
//! | `exportMarkdownHeaderPlan` | manuscript header (`# title`, meta line, scope line) |
//! | `exportMarkdownMessagePlan` | one message block (`\n---\n\n**role**\n\n...` + attachments) |
//! | `exportMarkdownFooter` | closing `\n---\n` |
//! | `deepseekExportManifestPlan` | `{entry:"manifest.json", content:"{\"export_format_version\":3}"}` |
//! | `deepseekExportSessionPlan` | session id, numbered nodes (+ bridge messages), entry prefix/framing and index entry |
//! | `deepseekExportMessagePlan` | one message JSON + image refs to copy after the index |
//! | `deepseekExportIndexPlan` | `{entry:"chat_session_index.json", content:"[...]"}` |

use chat_runtime::p13_content::export_formats as rules;

/// Markdown manuscript header. Request JSON `{title, model, messageCount,
/// exportedAt, labels:{unknownModel, metaTemplate, scopeNote, roleMe, roleAi,
/// imageTemplate, attachmentTemplate}}`; response is the exact header text
/// (`# title\n\n> model · meta\n> scope\n`). `None` for malformed/mistyped
/// requests.
#[uniffi::export]
pub fn export_markdown_header_plan(request_json: String) -> Option<String> {
    rules::markdown_header_json(&request_json)
}

/// One Markdown message block. Request JSON `{role, content, attachments:
/// [{kind, name, width, height, data}], labels}`; response is the exact block
/// text (leading `\n---\n`, role line, trimmed content when non-blank,
/// attachment placeholders / fenced text bodies). `None` for malformed
/// requests.
#[uniffi::export]
pub fn export_markdown_message_plan(request_json: String) -> Option<String> {
    rules::markdown_message_json(&request_json)
}

/// Markdown manuscript closing rule: always `"\n---\n"`.
#[uniffi::export]
pub fn export_markdown_footer() -> String {
    rules::markdown_footer().to_string()
}

/// DeepSeek v3 manifest entry plan: `{"entry":"manifest.json","content":
/// "{\"export_format_version\":3}"}`.
#[uniffi::export]
pub fn deepseek_export_manifest_plan() -> String {
    rules::deepseek_manifest_plan_json()
}

/// DeepSeek v3 session plan. Request JSON `{id, title, pinned, createdAt,
/// updatedAt, tree:[{id, parentId, role, active, createdAt}]}` (tree in host
/// read order, including trashed/tombstoned rows). Response JSON
/// `{sessionId, entry, headerPrefix, messagesOpen, entryClose, indexEntry,
/// current, messageCount, nodes:[{number, parent, original, bridgeMessage}]}`.
/// The host writes `headerPrefix + messagesOpen`, then each node's message
/// (bridge nodes use `bridgeMessage`; original nodes are read by id and
/// planned through `deepseekExportMessagePlan`) joined by `,`, then
/// `entryClose`, into ZIP entry `entry`. `None` for malformed requests or
/// invalid trees (duplicate ids, missing parents, cycles).
#[uniffi::export]
pub fn deepseek_export_session_plan(request_json: String) -> Option<String> {
    rules::deepseek_session_plan_json(&request_json)
}

/// DeepSeek v3 per-message plan. Request JSON `{sessionId, number, parent,
/// message:{id, role, content, reasoning?, thinkingMs?, status?, errorMessage?,
/// stopReason?, createdAt, timeline?, attachments?}}` where `timeline` uses
/// the stored `ReplyBlock` polymorphic JSON (`type`: `text` / `thinking` /
/// `tool_use` / `search_result` / `fetch_result`) and attachments carry
/// `{kind, name, data, width, height, path?, storedSize?}`. Response JSON
/// `{messageJson, images:[{path, messageId, attachmentIndex, stored}]}`: the
/// exact message JSON to stream into the session entry plus the image refs the
/// host copies after the index (stored → `attachmentSource`; inline → base64
/// decode from the re-read message). `None` for malformed requests.
#[uniffi::export]
pub fn deepseek_export_message_plan(request_json: String) -> Option<String> {
    rules::deepseek_message_plan_json(&request_json)
}

/// DeepSeek v3 session-index entry plan. Request JSON `{entries:[indexEntry,
/// ...]}` (the `indexEntry` strings of every session in write order); response
/// `{entry:"chat_session_index.json", content:"[...]"}`. `None` for malformed
/// requests.
#[uniffi::export]
pub fn deepseek_export_index_plan(request_json: String) -> Option<String> {
    rules::deepseek_index_plan_json(&request_json)
}

#[cfg(test)]
mod tests {
    use super::*;

    const LABELS: &str = r#"{"unknownModel":"未知模型","metaTemplate":"共 %1$d 条 · 导出于 %2$s","scopeNote":"仅含当前分支、当前选中版本的正文，不含思考内容","roleMe":"我","roleAi":"AI","imageTemplate":"🖼 图片附件：%1$s（%2$d×%3$d，正文导出版不含图片数据）","attachmentTemplate":"附件：%1$s"}"#;

    #[test]
    fn ffi_markdown_surface_locks_layout_and_rejects_malformed_requests() {
        let header = format!(
            r#"{{"title":"雨夜","model":"deepseek-chat","messageCount":2,"exportedAt":"2026-12-31 18:00","labels":{LABELS}}}"#
        );
        assert_eq!(
            export_markdown_header_plan(header).as_deref(),
            Some("# 雨夜\n\n> deepseek-chat · 共 2 条 · 导出于 2026-12-31 18:00\n> 仅含当前分支、当前选中版本的正文，不含思考内容\n")
        );
        let user_message = format!(
            r#"{{"role":"USER","content":"  你好  ","attachments":[{{"kind":"TEXT","name":"notes.txt","width":0,"height":0,"data":"第一行\n第二行  \n"}}],"labels":{LABELS}}}"#
        );
        assert_eq!(
            export_markdown_message_plan(user_message).as_deref(),
            Some("\n---\n\n**我**\n\n你好\n\n**附件：notes.txt**\n\n```\n第一行\n第二行\n```\n")
        );
        let ai_message = format!(
            r#"{{"role":"ASSISTANT","content":"","attachments":[{{"kind":"IMAGE","name":"图 1.png","width":640,"height":480,"data":""}}],"labels":{LABELS}}}"#
        );
        assert_eq!(
            export_markdown_message_plan(ai_message).as_deref(),
            Some("\n---\n\n**AI**\n\n\n> 🖼 图片附件：图 1.png（640×480，正文导出版不含图片数据）\n")
        );
        assert_eq!(export_markdown_footer(), "\n---\n");

        assert_eq!(export_markdown_header_plan("not json".into()), None);
        assert_eq!(export_markdown_header_plan("{}".into()), None);
        assert_eq!(export_markdown_message_plan("{}".into()), None);
        assert_eq!(
            export_markdown_message_plan(r#"{"role":"USER","content":"x","attachments":[],"labels":{}}"#.into()),
            None
        );
    }

    #[test]
    fn ffi_deepseek_surface_locks_wire_shapes_and_rejects_malformed_requests() {
        assert_eq!(
            deepseek_export_manifest_plan(),
            r#"{"entry":"manifest.json","content":"{\"export_format_version\":3}"}"#
        );
        assert_eq!(
            deepseek_export_index_plan(r#"{"entries":[]}"#.into()).as_deref(),
            Some(r#"{"entry":"chat_session_index.json","content":"[]"}"#)
        );

        let session = r#"{"id":"s","title":"标题","pinned":false,"createdAt":0,"updatedAt":0,"tree":[{"id":"a","parentId":"","role":"user","active":true,"createdAt":0}]}"#;
        let plan: serde_json::Value =
            serde_json::from_str(&deepseek_export_session_plan(session.into()).unwrap()).unwrap();
        let session_id = plan["sessionId"].as_str().unwrap();
        assert_eq!(
            plan["entry"],
            serde_json::json!(format!("chat_sessions/{session_id}.json"))
        );
        assert_eq!(plan["current"], serde_json::json!(1));
        assert_eq!(plan["messageCount"], serde_json::json!(1));
        assert_eq!(plan["messagesOpen"], serde_json::json!(",\"messages\":["));
        assert_eq!(plan["entryClose"], serde_json::json!("]}"));
        assert_eq!(plan["nodes"][0]["original"], serde_json::json!("a"));
        assert_eq!(plan["nodes"][0]["bridgeMessage"], serde_json::Value::Null);
        assert_eq!(
            plan["indexEntry"],
            serde_json::json!(format!(
                r#"{{"id":"{session_id}","title":"标题","pinned":false,"inserted_at":"1970-01-01T00:00:00Z","updated_at":"1970-01-01T00:00:00Z","message_count":1}}"#
            ))
        );

        let message = r#"{"sessionId":"sid","number":1,"parent":null,"message":{"id":"m","role":"user","content":"hi","createdAt":0}}"#;
        let message_plan: serde_json::Value =
            serde_json::from_str(&deepseek_export_message_plan(message.into()).unwrap()).unwrap();
        assert_eq!(
            message_plan["messageJson"],
            serde_json::json!(r#"{"id":1,"parent_id":null,"role":"USER","status":"FINISHED","thinking_enabled":false,"search_enabled":false,"accumulated_token_usage":0,"inserted_at":"1970-01-01T00:00:00Z","fragments":[{"type":"REQUEST","content":"hi"}]}"#)
        );
        assert_eq!(message_plan["images"], serde_json::json!([]));

        // Invalid trees and malformed payloads return None.
        assert_eq!(deepseek_export_session_plan("{}".into()), None);
        assert_eq!(
            deepseek_export_session_plan(
                r#"{"id":"s","title":"t","pinned":false,"createdAt":0,"updatedAt":0,"tree":[{"id":"a","parentId":"missing","role":"user","active":true,"createdAt":0}]}"#.into()
            ),
            None
        );
        assert_eq!(deepseek_export_index_plan("{}".into()), None);
        assert_eq!(deepseek_export_message_plan("{}".into()), None);
    }
}
