//! Backup id-ref remapping plus preset/favorite/repository text UniFFI exports.
//! Split from the former monolithic `p13_content.rs`; rules live in `chat_runtime::p13_content`.

use chat_runtime::p13_content::{
    backup_import, favorite_content, preset_reconcile, repository_text_rules,
};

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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::chatbox_ffi::*;
    use chat_runtime::p13_content::chatbox_backup_v3;
    use serde_json::{json, Value};

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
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

}
