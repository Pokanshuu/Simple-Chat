//! Built-in preset reconciliation business logic (migrated from ChatRepository).
//!
//! Moved out of Kotlin: `presetReconcileFingerprint` (SHA-256 of `name\ncontent`,
//! lowercase hex) and `planBuiltInPresetReconcile` (which built-ins to upsert,
//! which retired built-ins to delete). Room reads/writes stay in Kotlin; Rust
//! computes the pure plan and the fingerprint used for legacy default cleanup.
//!
//! A single JSON bridge entry point is used for the plan to avoid many JNI args:
//! request `{builtIns, existing, retiredIds, retiredDefaultFingerprints,
//! removedIds, now}` -> response `{upserts:[PresetRow], deletes:[String]}`.

use crate::p13_states::chat_presets_state::PresetData;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// One built-in preset shipped with the app. Text stays in platform string
/// resources; Rust owns the catalog order, ids and the resource keys used to
/// localize each entry (`preset_novel_name` -> `preset_novel_body`, etc.).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PresetCatalogSpec {
    pub id: &'static str,
    pub name_key: &'static str,
    pub content_key: &'static str,
}

/// Built-in preset catalog, in insertion order (`builtInPresets()`).
pub const PRESET_CATALOG: [PresetCatalogSpec; 4] = [
    PresetCatalogSpec {
        id: "novel",
        name_key: "preset_novel_name",
        content_key: "preset_novel_body",
    },
    PresetCatalogSpec {
        id: "essay",
        name_key: "preset_prose_name",
        content_key: "preset_prose_body",
    },
    PresetCatalogSpec {
        id: "poem",
        name_key: "preset_poem_name",
        content_key: "preset_poem_body",
    },
    PresetCatalogSpec {
        id: "deepseek-client-prompt",
        name_key: "preset_deepseek_client_name",
        content_key: "preset_deepseek_client_body",
    },
];

/// Previous-generation built-in preset ids cleaned up after startup reconcile.
pub const RETIRED_PRESET_IDS: [&str; 6] = [
    "third-person",
    "slow-pace",
    "role-a",
    "cot-first-person",
    "cot-user-intent",
    "cot-structured",
];

/// `name + "\n" + content` SHA-256 fingerprints of the old beta1/beta2 default
/// chain-of-thought presets (Chinese + English defaults). They were refreshed
/// on every launch, so `updatedAt` cannot tell whether the user edited them;
/// only an exact default fingerprint authorizes deletion.
pub const RETIRED_PRESET_DEFAULT_FINGERPRINTS: [(&str, [&str; 2]); 3] = [
    (
        "cot-first-person",
        [
            "3c2b985a4f2672ccecafeb9fde1ef60a6ad53d33756465c11dc70d556bd1ebb0",
            "c7c8138a3b7c9a9063ca4d88357c416fa51e96e321478d54f0079537a3f68262",
        ],
    ),
    (
        "cot-user-intent",
        [
            "b6bfb9b94291b3f953f68980c6185e6bfa05125ee8b2ba8a28244eface6b3725",
            "6c5ddc317f6c74c927f2e4a462b9d14e5b2c4fb9a677f226b48404ae1ab13f2c",
        ],
    ),
    (
        "cot-structured",
        [
            "a0bb2c2d9a5f6a3d0688e8afb16bbdebabf31b640990572e6690c76b4deec22c",
            "a24504b54c1c577edbac33beed1ab9947d6f3b894bcef9d872fe0cc250a76af1",
        ],
    ),
];

/// Map form of [`RETIRED_PRESET_DEFAULT_FINGERPRINTS`] for plan defaults/tests.
pub fn retired_preset_default_fingerprints() -> BTreeMap<String, BTreeSet<String>> {
    RETIRED_PRESET_DEFAULT_FINGERPRINTS
        .iter()
        .map(|(id, fingerprints)| {
            (
                (*id).to_string(),
                fingerprints.iter().map(|value| (*value).to_string()).collect(),
            )
        })
        .collect()
}

// Small self-contained SHA-256: ring's C/asm build needs per-target clang on
// Android, which this build does not provide. This pure-Rust implementation
// keeps preset reconciliation testable on JVM and Android alike.
const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

/// Shared pure-Rust SHA-256 (also used by compaction checkpoint fingerprints).
pub(crate) fn sha256(data: &[u8]) -> [u8; 32] {
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ];
    let mut msg = data.to_vec();
    let bit_len = (data.len() as u64).wrapping_mul(8);
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_be_bytes());
    for chunk in msg.chunks_exact(64) {
        let mut w = [0u32; 64];
        for (i, word) in chunk.chunks_exact(4).enumerate() {
            w[i] = u32::from_be_bytes([word[0], word[1], word[2], word[3]]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(s0).wrapping_add(w[i - 7]).wrapping_add(s1);
        }
        let mut a = h[0];
        let mut b = h[1];
        let mut c = h[2];
        let mut d = h[3];
        let mut e = h[4];
        let mut f = h[5];
        let mut g = h[6];
        let mut hh = h[7];
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ (!e & g);
            let temp1 = hh.wrapping_add(s1).wrapping_add(ch).wrapping_add(SHA256_K[i]).wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }
        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }
    let mut out = [0u8; 32];
    for (i, word) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
    }
    out
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresetRow {
    pub id: String,
    pub name: String,
    pub content: String,
    pub sort_order: i32,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresetReconcileRequest {
    #[serde(default)]
    pub built_ins: Vec<PresetData>,
    #[serde(default)]
    pub existing: Vec<PresetRow>,
    /// `None` uses [`RETIRED_PRESET_IDS`]; `Some([])` explicitly retires nothing.
    #[serde(default)]
    pub retired_ids: Option<Vec<String>>,
    /// `None` uses [`RETIRED_PRESET_DEFAULT_FINGERPRINTS`]; `Some({})` disables
    /// fingerprint-based cleanup.
    #[serde(default)]
    pub retired_default_fingerprints: Option<BTreeMap<String, BTreeSet<String>>>,
    #[serde(default)]
    pub removed_ids: BTreeSet<String>,
    pub now: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresetReconcilePlan {
    pub upserts: Vec<PresetRow>,
    pub deletes: Vec<String>,
}

pub fn preset_reconcile_fingerprint(name: &str, content: &str) -> String {
    let input = format!("{name}\n{content}");
    let digest = sha256(input.as_bytes());
    let mut out = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write;
        let _ = write!(out, "{byte:02x}");
    }
    out
}

pub fn plan_built_in_preset_reconcile(request: &PresetReconcileRequest) -> PresetReconcilePlan {
    let existing: BTreeMap<&str, &PresetRow> =
        request.existing.iter().map(|row| (row.id.as_str(), row)).collect();
    let mut upserts = Vec::new();
    for (index, preset) in request.built_ins.iter().enumerate() {
        if request.removed_ids.contains(&preset.id) {
            continue;
        }
        let row = existing.get(preset.id.as_str()).copied();
        if let Some(row) = row {
            if row.updated_at > row.created_at {
                continue;
            }
        }
        upserts.push(PresetRow {
            id: preset.id.clone(),
            name: preset.name.clone(),
            content: preset.content.clone(),
            sort_order: index as i32,
            created_at: row.map(|r| r.created_at).unwrap_or(request.now),
            updated_at: request.now,
        });
    }
    let default_fingerprints = retired_preset_default_fingerprints();
    let retired_ids: Vec<&str> = match &request.retired_ids {
        Some(ids) => ids.iter().map(String::as_str).collect(),
        None => RETIRED_PRESET_IDS.to_vec(),
    };
    let retired_default_fingerprints = request
        .retired_default_fingerprints
        .as_ref()
        .unwrap_or(&default_fingerprints);
    let deletes = retired_ids
        .iter()
        .filter(|id| {
            let Some(row) = existing.get(**id).copied() else {
                return false;
            };
            row.updated_at == row.created_at
                || retired_default_fingerprints
                    .get(**id)
                    .is_some_and(|set| {
                        set.contains(&preset_reconcile_fingerprint(&row.name, &row.content))
                    })
        })
        .map(|id| (*id).to_string())
        .collect();
    PresetReconcilePlan { upserts, deletes }
}

/// JSON facade for the old `presetReconcilePlan(requestJson)` JNI: malformed
/// requests or missing required fields (`now`) return `None` (the old `null`).
pub fn plan_json(request_json: &str) -> Option<String> {
    let request: PresetReconcileRequest = serde_json::from_str(request_json).ok()?;
    serde_json::to_string(&plan_built_in_preset_reconcile(&request)).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn preset(id: &str) -> PresetData {
        PresetData { id: id.into(), name: format!("名字-{id}"), content: format!("正文-{id}") }
    }

    fn row(id: &str, created_at: i64, updated_at: i64) -> PresetRow {
        PresetRow {
            id: id.into(),
            name: format!("旧-{id}"),
            content: format!("旧正文-{id}"),
            sort_order: 0,
            created_at,
            updated_at,
        }
    }

    fn request(built_ins: Vec<PresetData>, existing: Vec<PresetRow>, retired: Vec<&str>) -> PresetReconcileRequest {
        PresetReconcileRequest {
            built_ins,
            existing,
            retired_ids: Some(retired.into_iter().map(str::to_string).collect()),
            retired_default_fingerprints: Some(BTreeMap::new()),
            removed_ids: BTreeSet::new(),
            now: 10_000,
        }
    }

    #[test]
    fn inserts_missing_and_respects_removed_ids() {
        let mut req = request(vec![preset("a"), preset("b")], vec![], vec![]);
        req.removed_ids.insert("a".into());
        let plan = plan_built_in_preset_reconcile(&req);
        assert_eq!(plan.upserts.len(), 1);
        assert_eq!(plan.upserts[0].id, "b");
        assert_eq!(plan.upserts[0].created_at, 10_000);
    }

    #[test]
    fn updates_unmodified_preserving_created_at_and_skips_user_edited() {
        let req = request(
            vec![preset("a"), preset("b")],
            vec![row("a", 500, 500), row("b", 500, 900)],
            vec![],
        );
        let plan = plan_built_in_preset_reconcile(&req);
        assert_eq!(plan.upserts.len(), 1);
        let up = &plan.upserts[0];
        assert_eq!(up.id, "a");
        assert_eq!(up.name, "名字-a");
        assert_eq!(up.created_at, 500);
        assert_eq!(up.updated_at, 10_000);
        assert_eq!(up.sort_order, 0);
    }

    #[test]
    fn deletes_retired_unmodified_or_matching_legacy_fingerprint() {
        let edited = row("retired-edited", 500, 900);
        let mut fp = BTreeMap::new();
        fp.insert(
            "retired-edited".to_string(),
            BTreeSet::from([preset_reconcile_fingerprint(&edited.name, &edited.content)]),
        );
        let req = PresetReconcileRequest {
            built_ins: vec![],
            existing: vec![row("retired-clean", 500, 500), edited, row("retired-user", 500, 900)],
            retired_ids: Some(vec!["retired-clean".into(), "retired-edited".into(), "retired-user".into()]),
            retired_default_fingerprints: Some(fp),
            removed_ids: BTreeSet::new(),
            now: 10_000,
        };
        let plan = plan_built_in_preset_reconcile(&req);
        assert_eq!(plan.deletes, vec!["retired-clean", "retired-edited"]);
    }

    #[test]
    fn fingerprint_is_lowercase_sha256_of_name_newline_content() {
        let fp = preset_reconcile_fingerprint("名字-a", "正文-a");
        assert_eq!(fp.len(), 64);
        assert!(fp.chars().all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));
        assert_eq!(fp, preset_reconcile_fingerprint("名字-a", "正文-a"));
        assert_ne!(fp, preset_reconcile_fingerprint("名字-a", "正文-b"));
        // SHA-256("a\nb")
        assert_eq!(
            preset_reconcile_fingerprint("a", "b"),
            "7e18f737311b2dc3b2f269dd78396b0351f14fb66efa879f768cb23181883c78"
        );
    }

    #[test]
    fn json_facade_round_trips_plan_and_rejects_bad_requests() {
        let raw = r#"{
            "builtIns":[{"id":"a","name":"名字-a","content":"正文-a"}],
            "existing":[{"id":"a","name":"旧-a","content":"旧正文-a","sortOrder":0,"createdAt":500,"updatedAt":500}],
            "retiredIds":[],
            "retiredDefaultFingerprints":{"retired":["deadbeef"]},
            "removedIds":[],
            "now":10000
        }"#;
        let plan: PresetReconcilePlan =
            serde_json::from_str(&plan_json(raw).expect("plan json")).unwrap();
        let mut expected_row = row("a", 500, 10_000);
        expected_row.name = "名字-a".into();
        expected_row.content = "正文-a".into();
        assert_eq!(
            plan,
            PresetReconcilePlan {
                upserts: vec![expected_row],
                deletes: Vec::new(),
            }
        );
        // Missing `now` (the only required field) and malformed JSON are None.
        assert_eq!(plan_json(r#"{"builtIns":[],"existing":[],"retiredIds":[],"retiredDefaultFingerprints":{},"removedIds":[]}"#), None);
        assert_eq!(plan_json("not json"), None);
        // `removedIds` must be an array (a set in JSON), not a map.
        assert_eq!(plan_json(r#"{"removedIds":{},"now":1}"#), None);
        // Empty request with `now` is valid and yields an empty plan.
        assert_eq!(plan_json(r#"{"now":1}"#).as_deref(), Some(r#"{"upserts":[],"deletes":[]}"#));
    }

    #[test]
    fn catalog_owns_four_built_ins_and_six_retired_ids_in_order() {
        assert_eq!(
            PRESET_CATALOG
                .iter()
                .map(|entry| (entry.id, entry.name_key, entry.content_key))
                .collect::<Vec<_>>(),
            vec![
                ("novel", "preset_novel_name", "preset_novel_body"),
                ("essay", "preset_prose_name", "preset_prose_body"),
                ("poem", "preset_poem_name", "preset_poem_body"),
                (
                    "deepseek-client-prompt",
                    "preset_deepseek_client_name",
                    "preset_deepseek_client_body"
                ),
            ]
        );
        assert_eq!(
            RETIRED_PRESET_IDS,
            [
                "third-person",
                "slow-pace",
                "role-a",
                "cot-first-person",
                "cot-user-intent",
                "cot-structured",
            ]
        );
    }

    #[test]
    fn retired_default_fingerprints_match_the_old_beta1_beta2_default_texts() {
        // Literal old strings from the pre-migration Kotlin test; hashing them
        // here keeps the Rust constants from drifting if a digit is mistyped.
        let bodies = [
            (
                "cot-first-person",
                "你在思考阶段使用中文。先以第一人称“我”记录简短的内心活动：我收到的请求是什么、我正在权衡什么、下一步准备怎么做。只写真正影响判断的内容，不复述题目，不堆砌形容词。内心活动结束后继续完成任务。最终回答不要重复内心活动，除非用户明确要求。",
            ),
            (
                "cot-user-intent",
                "在思考阶段先做用户意图分析，并用中文区分：显性请求、隐含目标、关键约束、可能歧义和验收标准。只有歧义会改变结论时才向用户提问；否则采用最保守、可验证的合理假设，并在答案中简短说明。分析完成后直接完成任务，不要在最终回答里机械复述整张分析清单。",
            ),
            (
                "cot-structured",
                "在思考阶段使用中文，按“识别意图 → 列出已知条件与假设 → 比较关键方案 → 检查风险与反例 → 形成可验证结论”的顺序推进。每一步保持简洁，不展示与结论无关的冗长推演，不虚构尚未验证的信息。最终回答只给出结论、依据和必要的执行步骤。",
            ),
        ];
        let names = [
            ("cot-first-person", ["第一人称内心活动", "First-person inner monologue"]),
            ("cot-user-intent", ["用户意图分析", "User intent analysis"]),
            ("cot-structured", ["结构化思维链", "Structured reasoning"]),
        ];
        let actual = retired_preset_default_fingerprints();
        assert_eq!(actual.len(), 3);
        assert_eq!(actual.values().map(BTreeSet::len).sum::<usize>(), 6);
        for (id, body) in bodies {
            let (_, pair) = names.iter().find(|(name, _)| *name == id).unwrap();
            let expected: BTreeSet<String> = pair
                .iter()
                .map(|name| preset_reconcile_fingerprint(name, body))
                .collect();
            assert_eq!(actual.get(id), Some(&expected), "id={id}");
        }
    }

    #[test]
    fn omitted_retired_fields_use_catalog_defaults_but_explicit_empty_disables_them() {
        let mut existing = vec![
            row("third-person", 500, 500),
            row("slow-pace", 500, 900),
            row("role-a", 500, 500),
            row("cot-first-person", 500, 900),
        ];
        existing[3].name = "第一人称内心活动".into();
        existing[3].content = "你在思考阶段使用中文。先以第一人称“我”记录简短的内心活动：我收到的请求是什么、我正在权衡什么、下一步准备怎么做。只写真正影响判断的内容，不复述题目，不堆砌形容词。内心活动结束后继续完成任务。最终回答不要重复内心活动，除非用户明确要求。".into();
        let base = PresetReconcileRequest {
            built_ins: vec![],
            existing,
            retired_ids: None,
            retired_default_fingerprints: None,
            removed_ids: BTreeSet::new(),
            now: 10_000,
        };
        // Defaults: retired ids + legacy fingerprints are supplied by Rust.
        let plan = plan_built_in_preset_reconcile(&base);
        assert_eq!(plan.deletes, vec!["third-person", "role-a", "cot-first-person"]);

        // Explicit empty lists/maps keep the old override semantics.
        let mut no_retired = base.clone();
        no_retired.retired_ids = Some(Vec::new());
        assert!(plan_built_in_preset_reconcile(&no_retired).deletes.is_empty());
        let mut no_fingerprints = base.clone();
        no_fingerprints.retired_default_fingerprints = Some(BTreeMap::new());
        assert_eq!(
            plan_built_in_preset_reconcile(&no_fingerprints).deletes,
            vec!["third-person", "role-a"]
        );
    }

    #[test]
    fn json_facade_uses_retired_defaults_only_when_fields_are_absent_or_null() {
        let existing = r#"[{"id":"third-person","name":"旧","content":"旧正文","sortOrder":0,"createdAt":500,"updatedAt":500}]"#;
        let omitted = format!(r#"{{"existing":{existing},"now":10000}}"#);
        let plan: PresetReconcilePlan =
            serde_json::from_str(&plan_json(&omitted).expect("plan json")).unwrap();
        assert_eq!(plan.deletes, vec!["third-person"]);

        let explicit_empty = format!(
            r#"{{"existing":{existing},"retiredIds":[],"retiredDefaultFingerprints":{{}},"now":10000}}"#
        );
        let plan: PresetReconcilePlan =
            serde_json::from_str(&plan_json(&explicit_empty).expect("plan json")).unwrap();
        assert!(plan.deletes.is_empty());

        let nulls = format!(
            r#"{{"existing":{existing},"retiredIds":null,"retiredDefaultFingerprints":null,"now":10000}}"#
        );
        let plan: PresetReconcilePlan =
            serde_json::from_str(&plan_json(&nulls).expect("plan json")).unwrap();
        assert_eq!(plan.deletes, vec!["third-person"]);
    }
}
