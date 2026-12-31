//! UniFFI exports for the message-index / outline rules (P2-2).
//!
//! Pure JSON facades over `chat_runtime::p13_content::message_index`; the host
//! supplies localized label strings and does all UI/IO work.

use chat_runtime::p13_content::message_index;

/// Derive message-index entries from one camelCase request JSON:
/// `{messages:[{id, role, content, deletedNavigation, attachments:[{isImage,
/// name}]}], favoriteIds:[...], labels:{empty, attachments, image, file}}`.
///
/// Returns `{entries:[{id, index, preview, favorited}]}`. Unknown fields are
/// ignored; malformed JSON, non-object roots, missing/wrong-typed fields return
/// `None`. Localized labels are substituted literally (non-recursive):
/// `{count}` in `labels.attachments`, `{name}` in `labels.file`.
#[uniffi::export]
pub fn message_index_entries_plan(request_json: String) -> Option<String> {
    message_index::entries_response(&request_json)
}

/// Project outline rows (JSON array `[{heading, hidden, starred}]`) into
/// visible jump targets (`[{index, starred}]`). Invalid input returns `None`.
#[uniffi::export]
pub fn message_index_outline_plan(rows_json: String) -> Option<String> {
    message_index::outline_response(&rows_json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    #[test]
    fn entries_and_outline_wire_contracts() {
        let request = json!({
            "messages": [
                {"id": "u1", "role": "USER", "content": " 第一问 ", "deletedNavigation": false, "attachments": []},
                {"id": "a1", "role": "ASSISTANT", "content": "reply", "deletedNavigation": false, "attachments": []},
                {"id": "u2", "role": "USER", "content": "", "deletedNavigation": false, "attachments": [{"isImage": true, "name": "a.png"}]},
                {"id": "hidden", "role": "USER", "content": "deleted", "deletedNavigation": true, "attachments": []},
                {"id": "a2", "role": "ASSISTANT", "content": "orphan", "deletedNavigation": false, "attachments": []}
            ],
            "favoriteIds": ["a1", "a2"],
            "labels": {"empty": "（无内容）", "attachments": "（附件 {count}）", "image": "（图片）", "file": "（文件·{name}）"}
        });
        let raw = message_index_entries_plan(request.to_string()).expect("entries plan");
        assert_eq!(
            raw,
            r#"{"entries":[{"id":"u1","index":0,"preview":"第一问","favorited":true},{"id":"u2","index":2,"preview":"（图片）","favorited":false}]}"#
        );
        assert_eq!(message_index_entries_plan("not json".into()), None);
        assert_eq!(message_index_entries_plan("{}".into()), None);
        assert_eq!(message_index_entries_plan("[]".into()), None);

        let rows = json!([
            {"heading": false, "hidden": false, "starred": true},
            {"heading": true, "hidden": false, "starred": false},
            {"heading": false, "hidden": false, "starred": true},
            {"heading": true, "hidden": true, "starred": false},
            {"heading": true, "hidden": false, "starred": false},
            {"heading": false, "hidden": false, "starred": true}
        ]);
        let outline = message_index_outline_plan(rows.to_string()).expect("outline plan");
        let value: Value = serde_json::from_str(&outline).unwrap();
        assert_eq!(
            value,
            json!([{"index": 1, "starred": true}, {"index": 4, "starred": true}])
        );
        assert_eq!(message_index_outline_plan("{}".into()), None);
        assert_eq!(message_index_outline_plan("not json".into()), None);
    }
}
