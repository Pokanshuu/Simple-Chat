use super::*;

fn dav(id: &str) -> String {
    dav_shard_file_name(id)
}

fn baseline(id: &str, hash: &str, etag: Option<&str>) -> Value {
    json!({
        "id": id,
        "localHash": hash,
        "remoteEtag": etag,
        "remoteFile": dav(id),
    })
}

fn remote(id: &str, etag: Option<&str>) -> Value {
    json!({
        "fileName": dav(id),
        "etag": etag,
        "conversationId": id,
        "isDirectory": false,
    })
}

fn run(
    active: Vec<Value>,
    local_ids: &[&str],
    trashed_ids: &[&str],
    remote_shards: Vec<Value>,
    remote_tombstones: Vec<Value>,
    baselines: Vec<Value>,
    pending: Vec<Value>,
) -> Value {
    let input = json!({
        "active": active,
        "localIds": local_ids,
        "trashedIds": trashed_ids,
        "remote": remote_shards,
        "remoteTombstones": remote_tombstones,
        "state": {
            "baselines": baselines,
            "pendingTombstones": pending,
        },
    });
    let raw = plan(&input.to_string()).unwrap();
    serde_json::from_str(&raw).unwrap()
}

fn local(id: &str, hash: &str) -> Vec<Value> {
    vec![json!({"conversationId": id, "hash": hash})]
}

fn actions<'a>(plan: &'a Value, kind: &str) -> Vec<&'a Value> {
    plan["actions"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|action| action["type"] == kind)
        .collect()
}

fn single<'a>(plan: &'a Value, kind: &str) -> &'a Value {
    let matches = actions(plan, kind);
    assert_eq!(matches.len(), 1, "expected one {kind}");
    matches[0]
}

#[test]
fn shard_file_name_is_sha256_hex_plus_json() {
    assert_eq!(
        dav("conv-1"),
        "36524fd8f6747fc2712506d01fee0e18b48cd6261295e2f7e79106460a79899f.json"
    );
    assert_eq!(dav("").len(), 69);
    assert_eq!(dav("conv-1"), dav("conv-1"));
    assert_ne!(dav("conv-1"), dav("conv-2"));
}

#[test]
fn new_local_conversation_is_uploaded_with_if_none_match() {
    let plan = run(
        local("conv-1", "h1"),
        &["conv-1"],
        &[],
        vec![],
        vec![],
        vec![],
        vec![],
    );
    let push = single(&plan, "push");
    assert_eq!(push["reason"], "NEW");
    assert_eq!(push["ifNoneMatch"], true);
    assert_eq!(push["ifMatch"], Value::Null);
    assert_eq!(push["remoteFile"], dav("conv-1"));
}

#[test]
fn locally_changed_with_unchanged_remote_pushes_with_if_match() {
    let plan = run(
        local("conv-1", "h2"),
        &["conv-1"],
        &[],
        vec![remote("conv-1", Some("e1"))],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    let push = single(&plan, "push");
    assert_eq!(push["reason"], "LOCAL_CHANGED");
    assert_eq!(push["ifMatch"], "e1");
    assert!(actions(&plan, "pull").is_empty());
    assert!(plan["conflicts"].as_array().unwrap().is_empty());
}

#[test]
fn remote_deleted_without_tombstone_still_uploads_local_copy() {
    let plan = run(
        local("conv-1", "h1"),
        &["conv-1"],
        &[],
        vec![],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    assert_eq!(single(&plan, "push")["reason"], "LOCAL_CHANGED");
}

#[test]
fn unchanged_local_with_changed_remote_is_pulled() {
    let plan = run(
        local("conv-1", "h1"),
        &["conv-1"],
        &[],
        vec![remote("conv-1", Some("e2"))],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    let pull = single(&plan, "pull");
    assert_eq!(pull["etag"], "e2");
    assert!(plan["conflicts"].as_array().unwrap().is_empty());
}

#[test]
fn nothing_changed_is_a_no_op() {
    let plan = run(
        local("conv-1", "h1"),
        &["conv-1"],
        &[],
        vec![remote("conv-1", Some("e1"))],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    assert!(plan["actions"].as_array().unwrap().is_empty());
    assert!(plan["conflicts"].as_array().unwrap().is_empty());
}

#[test]
fn remote_without_baseline_is_downloaded_for_comparison_as_a_conflict() {
    let plan = run(
        local("conv-1", "h1"),
        &["conv-1"],
        &[],
        vec![remote("conv-1", Some("e9"))],
        vec![],
        vec![],
        vec![],
    );
    assert_eq!(single(&plan, "pullCompare")["etag"], "e9");
    assert_eq!(single(&plan, "pullCompare")["conversationId"], "conv-1");
    assert_eq!(plan["conflicts"].as_array().unwrap().len(), 1);
    assert_eq!(plan["conflicts"][0]["kind"], "BOTH_CHANGED");
}

#[test]
fn unknown_remote_shard_is_pulled_as_new_data() {
    let plan = run(
        vec![],
        &[],
        &[],
        vec![json!({"fileName":"abc.json","etag":"e1","conversationId":null,"isDirectory":false})],
        vec![],
        vec![],
        vec![],
    );
    assert_eq!(single(&plan, "pullUnknown")["remoteFile"], "abc.json");
}

#[test]
fn both_changed_downloads_for_comparison_and_records_a_conflict() {
    let plan = run(
        local("conv-1", "h2"),
        &["conv-1"],
        &[],
        vec![remote("conv-1", Some("e2"))],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    assert_eq!(single(&plan, "pullCompare")["etag"], "e2");
    assert_eq!(single(&plan, "pullCompare")["conversationId"], "conv-1");
    assert_eq!(plan["conflicts"].as_array().unwrap().len(), 1);
    assert_eq!(plan["conflicts"][0]["kind"], "BOTH_CHANGED");
}

#[test]
fn permanently_deleted_local_conversation_pushes_tombstone_and_deletes_remote() {
    let plan = run(
        vec![],
        &[],
        &[],
        vec![remote("conv-1", Some("e1"))],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    assert_eq!(single(&plan, "pushTombstone")["conversationId"], "conv-1");
    assert_eq!(single(&plan, "deleteRemote")["remoteFile"], dav("conv-1"));
}

#[test]
fn conversation_in_trash_is_not_tombstoned() {
    let plan = run(
        vec![],
        &["conv-1"],
        &["conv-1"],
        vec![remote("conv-1", Some("e1"))],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    assert!(plan["actions"].as_array().unwrap().is_empty());
}

#[test]
fn pending_tombstone_is_uploaded_then_baseline_deletion_skipped() {
    let plan = run(
        vec![],
        &[],
        &[],
        vec![remote("conv-1", Some("e1"))],
        vec![],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![json!({"conversationId":"conv-1","remoteFile":dav("conv-1")})],
    );
    assert_eq!(actions(&plan, "pushTombstone").len(), 1);
    assert_eq!(actions(&plan, "deleteRemote").len(), 1);
}

#[test]
fn remote_tombstone_deletes_unchanged_local_conversation() {
    let plan = run(
        local("conv-1", "h1"),
        &["conv-1"],
        &[],
        vec![],
        vec![json!({"fileName":"tomb.json","etag":"e1","conversationId":"conv-1"})],
        vec![baseline("conv-1", "h1", None)],
        vec![],
    );
    assert_eq!(single(&plan, "deleteLocal")["conversationId"], "conv-1");
    assert!(plan["conflicts"].as_array().unwrap().is_empty());
}

#[test]
fn remote_tombstone_yields_to_local_changes_and_records_conflict() {
    let plan = run(
        local("conv-1", "h2"),
        &["conv-1"],
        &[],
        vec![],
        vec![json!({"fileName":"tomb.json","etag":"e1","conversationId":"conv-1"})],
        vec![baseline("conv-1", "h1", Some("e1"))],
        vec![],
    );
    assert_eq!(single(&plan, "push")["reason"], "DELETE_WON");
    assert_eq!(single(&plan, "push")["ifMatch"], "e1");
    assert_eq!(plan["conflicts"][0]["kind"], "DELETED_REMOTE_KEPT_LOCAL");
    assert!(actions(&plan, "deleteLocal").is_empty());
}

#[test]
fn remote_tombstone_for_trashed_local_conversation_is_ignored() {
    let plan = run(
        vec![],
        &["conv-1"],
        &["conv-1"],
        vec![],
        vec![json!({"fileName":"tomb.json","etag":"e1","conversationId":"conv-1"})],
        vec![baseline("conv-1", "h1", None)],
        vec![],
    );
    assert!(actions(&plan, "deleteLocal").is_empty());
}

#[test]
fn malformed_input_is_rejected() {
    assert!(plan("not json").is_none());
}
