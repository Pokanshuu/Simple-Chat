//! SettingsStore API-profile registry transactions (Round 180).
//!
//! Rust owns the profile schema/registry rules and computes DataStore patches:
//! `ensure` (legacy migration), `syncActive` (re-snapshot after an edit),
//! `select`, `selectProvider`, `create` (new/copy), `rename`, `delete`,
//! `update`. Kotlin only reads DataStore, encrypts a legacy plaintext key via
//! SecretBox, supplies UUID/now/localized provider display name and applies
//! returned patches to its own typed preferences. SecretBox stays Kotlin-side.

use crate::settings_decode::Prefs;
use crate::settings_profile_state::*;
use serde::Deserialize;
use serde_json::{json, Map, Value};

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ProfileRequest {
    op: String,
    prefs: Map<String, Value>,
    legacy_profile_name: String,
    encrypted_legacy_key: Option<String>,
    now_millis: i64,
    id: Option<String>,
    name: Option<String>,
    copy_current: bool,
    updated_profile: Option<Value>,
    new_profile_id: Option<String>,
    provider_id: Option<String>,
    provider_name: Option<String>,
    provider_base_url: Option<String>,
    provider_default_model: Option<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct GetRequest {
    prefs: Map<String, Value>,
    legacy_profile_name: String,
    id: String,
}

/// Plan a profile-registry transaction and return the DataStore patches.
pub fn plan(input_json: &str) -> Option<String> {
    let request: ProfileRequest = serde_json::from_str(input_json).ok()?;
    let legacy_name = if request.legacy_profile_name.trim().is_empty() {
        "DeepSeek"
    } else {
        request.legacy_profile_name.as_str()
    };
    let encrypted = request.encrypted_legacy_key.clone();
    let mut work = Work::new(&request.prefs);
    let now = request.now_millis;

    match request.op.as_str() {
        "ensure" => {
            work.ensure(legacy_name, encrypted)?;
        }
        "migrateLegacySeed" => {
            let has_existing_settings = request.prefs.keys().any(|key| {
                !matches!(
                    key.as_str(),
                    "api_profiles_v1" | "active_api_profile" | "onboarding_complete"
                )
            });
            let onboarding_complete = request
                .prefs
                .get("onboarding_complete")
                .and_then(Value::as_bool)
                .unwrap_or(true);
            work.set_bool(
                "onboarding_complete",
                onboarding_complete && has_existing_settings,
            );
            work.ensure(legacy_name, encrypted)?;
        }
        "syncActive" => {
            work.sync_active()?;
        }
        "select" => {
            let profiles = work.ensure(legacy_name, encrypted)?;
            if let Some(id) = request.id.as_deref() {
                if let Some(position) = profiles.iter().position(|p| profile_id(p) == id) {
                    let mut current = profiles[position].clone();
                    current["lastUsedAt"] = json!(now);
                    work.activate(&current);
                    let mut next = profiles;
                    next[position] = current;
                    work.set_string(PROFILES, serde_json::to_string(&next).ok()?);
                }
            }
        }
        "selectProvider" => {
            let profiles = work.ensure(legacy_name, encrypted)?;
            let provider_id = request.provider_id.clone()?;
            if work.prefs().get("provider_id").and_then(Value::as_str) != Some(provider_id.as_str())
            {
                let current = match latest_for_provider(&profiles, &provider_id) {
                    Some(mut profile) => {
                        profile["lastUsedAt"] = json!(now);
                        profile
                    }
                    None => {
                        let id = request.new_profile_id.clone()?;
                        new_profile(
                            &id,
                            request.provider_name.as_deref().unwrap_or(&provider_id),
                            &provider_id,
                            request.provider_base_url.as_deref().unwrap_or(""),
                            request.provider_default_model.as_deref().unwrap_or(""),
                            now,
                        )
                    }
                };
                work.activate(&current);
                let current_id = profile_id(&current).to_string();
                let mut next: Vec<Value> = profiles
                    .into_iter()
                    .filter(|p| profile_id(p) != current_id)
                    .collect();
                next.push(current);
                work.set_string(PROFILES, serde_json::to_string(&next).ok()?);
            }
        }
        "create" => {
            let profiles = work.ensure(legacy_name, encrypted)?;
            let id = request.new_profile_id.clone()?;
            let title = clip_title(request.name.as_deref().unwrap_or(""))?;
            let profile = if request.copy_current {
                snapshot_profile(&work.prefs(), &id, &title, now)
            } else {
                new_profile(&id, &title, "CUSTOM", "", "", now)
            };
            work.activate(&profile);
            let mut next = profiles;
            next.push(profile);
            work.set_string(PROFILES, serde_json::to_string(&next).ok()?);
        }
        "rename" => {
            let profiles = work.ensure(legacy_name, encrypted)?;
            let id = request.id.clone()?;
            let title = clip_title(request.name.as_deref().unwrap_or(""))?;
            let next: Vec<Value> = profiles
                .into_iter()
                .map(|mut profile| {
                    if profile_id(&profile) == id {
                        profile["name"] = json!(title);
                    }
                    profile
                })
                .collect();
            work.set_string(PROFILES, serde_json::to_string(&next).ok()?);
        }
        "delete" => {
            let profiles = work.ensure(legacy_name, encrypted)?;
            if profiles.len() <= 1 {
                return None;
            }
            let id = request.id.clone()?;
            let remaining: Vec<Value> = profiles
                .iter()
                .filter(|p| profile_id(p) != id)
                .cloned()
                .collect();
            if work.prefs().string("active_api_profile", "legacy") == id {
                let replacement = latest_overall(&remaining)?;
                work.activate(replacement);
            }
            work.set_string(PROFILES, serde_json::to_string(&remaining).ok()?);
        }
        "update" => {
            let id = request.id.clone()?;
            let updated = request.updated_profile.clone()?;
            if profile_id(&updated) != id {
                return None;
            }
            if work.prefs().raw_json(PROFILES).is_none() && id != "legacy" {
                return finish(work);
            }
            let profiles = work.ensure(legacy_name, encrypted)?;
            if !profiles.iter().any(|p| profile_id(p) == id) {
                return finish(work);
            }
            if work.prefs().string("active_api_profile", "legacy") == id {
                work.activate(&updated);
            }
            let next: Vec<Value> = profiles
                .into_iter()
                .map(|p| {
                    if profile_id(&p) == id {
                        updated.clone()
                    } else {
                        p
                    }
                })
                .collect();
            work.set_string(PROFILES, serde_json::to_string(&next).ok()?);
        }
        _ => return None,
    }
    finish(work)
}

/// Read one profile from the raw preference map (legacy profile synthesized
/// when the registry is absent). Used by key lookup and update transforms.
pub fn profile_get(input_json: &str) -> Option<String> {
    let request: GetRequest = serde_json::from_str(input_json).ok()?;
    let prefs = Prefs(&request.prefs);
    let profiles = match prefs.raw_json(PROFILES) {
        Some(raw) => parse_profiles(raw)?,
        None => {
            let name = if request.legacy_profile_name.trim().is_empty() {
                "DeepSeek"
            } else {
                request.legacy_profile_name.as_str()
            };
            vec![snapshot_profile(&prefs, "legacy", name, 0)]
        }
    };
    profiles
        .into_iter()
        .find(|p| profile_id(p) == request.id)
        .and_then(|p| serde_json::to_string(&p).ok())
}

/// P1-5: default name for a newly created API profile.
///
/// `base` is the localized default ("新配置" / "New profile"); collisions are
/// compared after trimming both sides, and numbering starts at 2, reusing the
/// first free suffix (`base`, `base 2`, `base 3`, ...). A whitespace-only base
/// is kept verbatim when it is not itself taken (matching the old Kotlin
/// `base.trim().ifEmpty { base }`).
pub fn unique_profile_name(base: &str, existing: &[String]) -> String {
    let trimmed = base.trim();
    let stem = if trimmed.is_empty() { base } else { trimmed };
    let taken = existing
        .iter()
        .map(|name| name.trim())
        .collect::<std::collections::HashSet<_>>();
    if !taken.contains(stem) {
        return stem.to_string();
    }
    let mut index = 2u64;
    loop {
        let candidate = format!("{stem} {index}");
        if !taken.contains(candidate.as_str()) {
            return candidate;
        }
        index += 1;
    }
}

#[cfg(test)]
#[path = "settings_profiles_tests.rs"]
mod tests;
