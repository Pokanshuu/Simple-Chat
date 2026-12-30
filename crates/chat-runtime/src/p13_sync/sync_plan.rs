//! Three-way sync planning and shard file names (Round 217).

use serde::Deserialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};

pub fn dav_shard_file_name(conversation_id: &str) -> String {
    let digest = Sha256::digest(conversation_id.as_bytes());
    let mut name = String::with_capacity(digest.len() * 2 + 5);
    for byte in digest {
        name.push_str(&format!("{byte:02x}"));
    }
    name.push_str(".json");
    name
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ActiveShard {
    conversation_id: String,
    hash: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct RemoteShard {
    file_name: String,
    etag: Option<String>,
    conversation_id: Option<String>,
    is_directory: bool,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct RemoteTombstone {
    file_name: String,
    etag: Option<String>,
    conversation_id: Option<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Baseline {
    id: String,
    local_hash: String,
    remote_etag: Option<String>,
    remote_file: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PendingTombstone {
    conversation_id: String,
    remote_file: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct SyncStateInput {
    baselines: Vec<Baseline>,
    pending_tombstones: Vec<PendingTombstone>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanInput {
    active: Vec<ActiveShard>,
    local_ids: HashSet<String>,
    trashed_ids: HashSet<String>,
    remote: Vec<RemoteShard>,
    remote_tombstones: Vec<RemoteTombstone>,
    state: SyncStateInput,
}

fn push_action(
    actions: &mut Vec<Value>,
    conversation_id: &str,
    remote_file: &str,
    if_match: Option<&str>,
    if_none_match: bool,
    reason: &str,
) {
    actions.push(json!({
        "type": "push",
        "conversationId": conversation_id,
        "remoteFile": remote_file,
        "ifMatch": if_match,
        "ifNoneMatch": if_none_match,
        "reason": reason,
    }));
}

pub fn plan(input_json: &str) -> Option<String> {
    let input: PlanInput = serde_json::from_str(input_json).ok()?;
    let mut actions: Vec<Value> = Vec::new();
    let mut conflicts: Vec<Value> = Vec::new();
    let active_by_id: HashMap<&str, &ActiveShard> = input
        .active
        .iter()
        .map(|shard| (shard.conversation_id.as_str(), shard))
        .collect();
    let baselines_by_id: HashMap<&str, &Baseline> = input
        .state
        .baselines
        .iter()
        .map(|baseline| (baseline.id.as_str(), baseline))
        .collect();

    // ① Local pending tombstones: upload and remove remote shards.
    let pending_ids: HashSet<&str> = input
        .state
        .pending_tombstones
        .iter()
        .map(|tombstone| tombstone.conversation_id.as_str())
        .collect();
    for tombstone in &input.state.pending_tombstones {
        actions.push(json!({
            "type": "pushTombstone",
            "conversationId": tombstone.conversation_id,
            "remoteFile": tombstone.remote_file,
        }));
        if input
            .remote
            .iter()
            .any(|remote| remote.file_name == tombstone.remote_file)
        {
            actions.push(json!({"type": "deleteRemote", "remoteFile": tombstone.remote_file}));
        }
    }

    // ② Baselines whose conversations vanished locally and are not trashed.
    for baseline in &input.state.baselines {
        let id = baseline.id.as_str();
        if !input.local_ids.contains(id)
            && !pending_ids.contains(id)
            && !input.trashed_ids.contains(id)
        {
            actions.push(json!({
                "type": "pushTombstone",
                "conversationId": id,
                "remoteFile": baseline.remote_file,
            }));
            if input
                .remote
                .iter()
                .any(|remote| remote.file_name == baseline.remote_file)
            {
                actions.push(json!({"type": "deleteRemote", "remoteFile": baseline.remote_file}));
            }
        }
    }

    // ③ Remote tombstones: local changes win and are pushed back, otherwise delete locally.
    let mut tombstoned_ids: Vec<&str> = Vec::new();
    let mut seen_tombstones: HashSet<&str> = HashSet::new();
    for tombstone in &input.remote_tombstones {
        if let Some(id) = tombstone.conversation_id.as_deref() {
            if seen_tombstones.insert(id) {
                tombstoned_ids.push(id);
            }
        }
    }
    for id in &tombstoned_ids {
        let Some(local) = active_by_id.get(id) else {
            continue;
        };
        if input.trashed_ids.contains(*id) {
            continue;
        }
        let baseline = baselines_by_id.get(id).copied();
        let local_changed = baseline.map_or(true, |baseline| local.hash != baseline.local_hash);
        if local_changed {
            push_action(
                &mut actions,
                id,
                &dav_shard_file_name(id),
                baseline.and_then(|baseline| baseline.remote_etag.as_deref()),
                false,
                "DELETE_WON",
            );
            conflicts.push(json!({
                "conversationId": id,
                "kind": "DELETED_REMOTE_KEPT_LOCAL",
            }));
        } else {
            actions.push(json!({"type": "deleteLocal", "conversationId": id}));
        }
    }

    // ④ Active local shards vs remote shards.
    let remote_by_file: HashMap<&str, &RemoteShard> = input
        .remote
        .iter()
        .map(|remote| (remote.file_name.as_str(), remote))
        .collect();
    let remote_by_conversation: HashMap<&str, &RemoteShard> = input
        .remote
        .iter()
        .filter_map(|remote| remote.conversation_id.as_deref().map(|id| (id, remote)))
        .collect();
    for local in &input.active {
        let id = local.conversation_id.as_str();
        if tombstoned_ids.contains(&id) {
            continue;
        }
        if pending_ids.contains(id) {
            continue;
        }
        let file_name = dav_shard_file_name(id);
        let baseline = baselines_by_id.get(id).copied();
        let remote_entry = remote_by_file
            .get(file_name.as_str())
            .copied()
            .or_else(|| remote_by_conversation.get(id).copied());
        let Some(remote_entry) = remote_entry else {
            push_action(
                &mut actions,
                id,
                &file_name,
                baseline.and_then(|baseline| baseline.remote_etag.as_deref()),
                baseline.is_none(),
                if baseline.is_none() {
                    "NEW"
                } else {
                    "LOCAL_CHANGED"
                },
            );
            continue;
        };
        let Some(baseline) = baseline else {
            actions.push(json!({
                "type": "pullCompare",
                "conversationId": id,
                "remoteFile": remote_entry.file_name,
                "etag": remote_entry.etag,
            }));
            conflicts.push(json!({"conversationId": id, "kind": "BOTH_CHANGED"}));
            continue;
        };
        let local_changed = local.hash != baseline.local_hash;
        let remote_changed = remote_entry.etag.is_none()
            || remote_entry.etag.as_deref() != baseline.remote_etag.as_deref();
        match (local_changed, remote_changed) {
            (false, false) => {}
            (true, false) => push_action(
                &mut actions,
                id,
                &remote_entry.file_name,
                baseline.remote_etag.as_deref(),
                false,
                "LOCAL_CHANGED",
            ),
            (false, true) => actions.push(json!({
                "type": "pull",
                "conversationId": id,
                "remoteFile": remote_entry.file_name,
                "etag": remote_entry.etag,
            })),
            (true, true) => {
                actions.push(json!({
                    "type": "pullCompare",
                    "conversationId": id,
                    "remoteFile": remote_entry.file_name,
                    "etag": remote_entry.etag,
                }));
                conflicts.push(json!({"conversationId": id, "kind": "BOTH_CHANGED"}));
            }
        }
    }

    // ⑤ Remote shards never seen by this device.
    let baseline_files: HashSet<&str> = input
        .state
        .baselines
        .iter()
        .map(|baseline| baseline.remote_file.as_str())
        .collect();
    let local_files: HashSet<String> = input
        .active
        .iter()
        .map(|local| dav_shard_file_name(&local.conversation_id))
        .collect();
    for entry in &input.remote {
        if entry.is_directory {
            continue;
        }
        if baseline_files.contains(entry.file_name.as_str())
            || local_files.contains(&entry.file_name)
        {
            continue;
        }
        if let Some(id) = entry.conversation_id.as_deref() {
            if input.local_ids.contains(id) {
                continue;
            }
        }
        actions.push(json!({
            "type": "pullUnknown",
            "remoteFile": entry.file_name,
            "etag": entry.etag,
        }));
    }

    serde_json::to_string(&json!({"actions": actions, "conflicts": conflicts})).ok()
}

#[cfg(test)]
#[path = "sync_plan_tests.rs"]
mod tests;
