//! Chatbox V2/V3 archive and resource resolution UniFFI exports.
//! Split from the former monolithic `p13_content.rs`; rules live in `chat_runtime::p13_content::chatbox_*`.

use chat_runtime::p13_content::{chatbox_archive, chatbox_backup, chatbox_backup_v3};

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

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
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

}
