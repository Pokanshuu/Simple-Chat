//! UniFFI exports for P1-3 package D (context compaction thresholds,
//! compaction fingerprint and sync/WebDAV rules).
//!
//! Fifteen stateless free functions replace the hand-written JNI entry points
//! that used to live in `android-bridge`. The rules themselves live in
//! `chat_runtime::p13_sync`; this module only widens them into UniFFI types:
//!
//! - six `context_compact_*` threshold helpers. The pure math is `f32`, exactly
//!   as the old `jfloat` JNI surface. UniFFI exposes the two percentage results
//!   as `f64` (Kotlin `Double`); the Android wrapper narrows back with
//!   `.toFloat()`, which is lossless because every `f32` value is exactly
//!   representable as `f64`. `threshold_percent` takes an `f64` and narrows to
//!   `f32` before the math so the JNI `jfloat` comparison is unchanged.
//! - `compaction_fingerprint` takes the parts as `Vec<String>`. The old JNI
//!   entry point took a JSON array string; the Kotlin wrapper encoded its
//!   `Sequence<String>` to JSON only for JNI to parse it again.
//! - `sync_plan` and the DAV helpers keep their camelCase JSON wire contracts
//!   and their `Option`/`null` results (`None` was the old JNI `null`; for
//!   `dav_parse_http_date` it replaces the `Long.MIN_VALUE` sentinel).
//!   `dav_join_path` takes `Vec<String>` directly instead of a JSON array
//!   string. `dav_normalize_etag` keeps the old per-argument shape: a missing
//!   ETag is `null` in Kotlin and never reaches Rust, while an empty or
//!   whitespace-only string reaches Rust and normalizes to `None`.
//!
//! All fifteen are synchronous and pure: the caller decides the thread, and
//! there is no handle, registry or retained state.

use chat_runtime::p13_sync::{
    compaction_checkpoint, context_compaction_thresholds, sync_plan as sync, webdav_rules as dav,
};

/// The old `contextCompactDefaultThresholdPercent(modelWindow)`: the default
/// percentage for a model window, derived from keeping at most a 32k reserve.
///
/// Non-positive windows return the 25% floor. Returned as `f64`; the value is
/// the old `f32` result widened losslessly (Kotlin `Double`).
#[uniffi::export]
pub fn context_compact_default_threshold_percent(model_window: i32) -> f64 {
    context_compaction_thresholds::default_threshold_percent(model_window) as f64
}

/// The old `contextCompactThresholdPercent(modelWindow, settingPercent)`:
/// resolve a persisted setting (25 / 50 literal, 100 = default-reserve
/// sentinel, custom clamped to `[25, default]`) to the effective percentage.
#[uniffi::export]
pub fn context_compact_threshold_percent(model_window: i32, setting_percent: i32) -> f64 {
    context_compaction_thresholds::threshold_percent(model_window, setting_percent) as f64
}

/// The old `contextCompactThresholdTokensForSetting(modelWindow, settingPercent)`:
/// token count at the resolved threshold percentage, rounded to nearest (`>= 1`,
/// `0` for a non-positive window).
#[uniffi::export]
pub fn context_compact_threshold_tokens_for_setting(model_window: i32, setting_percent: i32) -> i32 {
    context_compaction_thresholds::threshold_tokens_for_setting(model_window, setting_percent)
}

/// The old `contextCompactThresholdTokensForPercent(modelWindow, thresholdPercent)`:
/// token count for an explicit percentage. `threshold_percent` is received as
/// `f64` and narrowed to `f32` before clamping/rounding so it matches the old
/// `jfloat` JNI parameter bit for bit. Non-finite values clamp like `0.0`.
#[uniffi::export]
pub fn context_compact_threshold_tokens_for_percent(model_window: i32, threshold_percent: f64) -> i32 {
    context_compaction_thresholds::threshold_tokens_for_percent(
        model_window,
        threshold_percent as f32,
    )
}

/// The old `contextCompactReserveTokens(modelWindow, settingPercent)`: the
/// complement of the threshold, never below 1 (`0` for a non-positive window).
#[uniffi::export]
pub fn context_compact_reserve_tokens(model_window: i32, setting_percent: i32) -> i32 {
    context_compaction_thresholds::reserve_tokens(model_window, setting_percent)
}

/// The old `contextCompactRecentTokenBudget(modelWindow, requestWindow, settingPercent)`:
/// reserve room for the summary inside the smaller of the model window and the
/// request window, keeping recent turns verbatim.
///
/// The old JNI `jint` parameter is kept: `request_window <= 0` means "no
/// request override" (`None`, same as the old JNI `request_window > 0` check),
/// so Kotlin's `requestWindow ?: 0` call site is unchanged.
#[uniffi::export]
pub fn context_compact_recent_token_budget(
    model_window: i32,
    request_window: i32,
    setting_percent: i32,
) -> i32 {
    let request = if request_window > 0 {
        Some(request_window)
    } else {
        None
    };
    context_compaction_thresholds::recent_token_budget(model_window, request, setting_percent)
}

/// The old `compactionFingerprint(partsJson)`: SHA-256 (lowercase hex) over the
/// UTF-16-length-prefixed, NUL-separated parts, chunked at 8192 UTF-16 units
/// without splitting a surrogate pair.
///
/// Segment boundaries are part of the hash (`["ab","c"] != ["a","bc"]`).
/// Unlike the JNI entry point there is no JSON parse step that could fail, so
/// this never returns `null`.
#[uniffi::export]
pub fn compaction_fingerprint(parts: Vec<String>) -> String {
    compaction_checkpoint::compaction_fingerprint(&parts)
}

/// The old `syncPlan(requestJson)`: the three-way sync plan for one camelCase
/// request JSON, returned as the unchanged `{actions, conflicts}` JSON string.
///
/// Returns `None` for malformed JSON (the old JNI `null`); missing optional
/// fields default exactly as before.
#[uniffi::export]
pub fn sync_plan(request_json: String) -> Option<String> {
    sync::plan(&request_json)
}

/// The old `davShardFileName(conversationId)`: SHA-256 lowercase hex plus
/// `.json`; never `null`.
#[uniffi::export]
pub fn dav_shard_file_name(conversation_id: String) -> String {
    sync::dav_shard_file_name(&conversation_id)
}

/// The old `davParseMultistatus(xml, basePath)`: parse a WebDAV `multistatus`
/// response into the unchanged JSON array of
/// `{path, etag, isDirectory, size, lastModifiedMillis}` entries.
///
/// Returns `None` for invalid XML (the old JNI `null`; the Kotlin wrapper turns
/// that and a blank response into `DavParseException`).
#[uniffi::export]
pub fn dav_parse_multistatus(xml: String, base_path: String) -> Option<String> {
    dav::parse_multistatus(&xml, &base_path)
}

/// The old `davRelativePath(href, basePath)`: resolve a PROPFIND href
/// (absolute URL, encoded path or plain path) to a path relative to `basePath`,
/// or `None` when it is not under that base.
#[uniffi::export]
pub fn dav_relative_path(href: String, base_path: String) -> Option<String> {
    dav::relative_dav_path(&href, &base_path)
}

/// The old `davNormalizePath(raw)`: strip scheme/host, collapse repeated `/`
/// and drop leading/trailing `/`; never `null`.
#[uniffi::export]
pub fn dav_normalize_path(raw: String) -> String {
    dav::normalize_dav_path(&raw)
}

/// The old `davJoinPath(segmentsJson)`: trim each segment and join the
/// non-empty ones with `/` (the first segment may be an absolute URL).
///
/// Takes the segments directly; the old JNI JSON-array decode (which fell back
/// to `""` on malformed JSON) is no longer needed because a `Vec<String>` is
/// always well-formed. An empty list returns `""`.
#[uniffi::export]
pub fn dav_join_path(segments: Vec<String>) -> String {
    dav::join_dav_path(&segments)
}

/// The old `davNormalizeEtag(raw)`: strip a weak prefix (`W/`) and surrounding
/// double quotes and lowercase the rest; `None` when nothing is left.
#[uniffi::export]
pub fn dav_normalize_etag(raw: String) -> Option<String> {
    dav::normalize_dav_etag(Some(&raw))
}

/// The old `davParseHttpDate(raw)`: parse an RFC 1123 HTTP date in GMT/UTC to
/// epoch milliseconds, validating weekday, month length and leap years.
///
/// Returns `None` for anything unparseable (the old JNI `Long.MIN_VALUE`
/// sentinel, which the Kotlin wrapper mapped to `null`). This only parses; it
/// never reads the current time.
#[uniffi::export]
pub fn dav_parse_http_date(raw: String) -> Option<i64> {
    dav::parse_http_date_millis(&raw)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    #[test]
    fn threshold_exports_keep_jni_float_and_int_semantics() {
        // Default-reserve sentinel: 128k -> 75%, 16k -> 25%, non-positive -> 25%.
        assert_eq!(context_compact_default_threshold_percent(128_000), 75.0);
        // The percentage is the old `f32` result widened to `f64`; 1M gives the
        // same `f32` value as the literal `96.8f32`, not the `f64` 96.8.
        assert_eq!(
            context_compact_default_threshold_percent(1_000_000),
            96.8_f32 as f64
        );
        assert_eq!(context_compact_default_threshold_percent(16_000), 25.0);
        assert_eq!(context_compact_default_threshold_percent(0), 25.0);
        assert_eq!(context_compact_default_threshold_percent(-5), 25.0);

        // Slider values are literal; 100 is the sentinel; custom clamps to
        // [25, default] so it never fires later than the default.
        assert_eq!(context_compact_threshold_percent(128_000, 10), 25.0);
        assert_eq!(context_compact_threshold_percent(128_000, 25), 25.0);
        assert_eq!(context_compact_threshold_percent(128_000, 50), 50.0);
        assert_eq!(context_compact_threshold_percent(128_000, 60), 60.0);
        assert_eq!(context_compact_threshold_percent(128_000, 90), 75.0);
        assert_eq!(context_compact_threshold_percent(128_000, 100), 75.0);
        assert_eq!(context_compact_threshold_percent(128_000, 999), 75.0);
        assert_eq!(context_compact_threshold_percent(16_000, 50), 25.0);

        // Token thresholds round to nearest and keep at least 1 token.
        assert_eq!(context_compact_threshold_tokens_for_setting(128_000, 25), 32_000);
        assert_eq!(context_compact_threshold_tokens_for_setting(128_000, 50), 64_000);
        assert_eq!(context_compact_threshold_tokens_for_setting(128_000, 100), 96_000);
        assert_eq!(context_compact_threshold_tokens_for_setting(1_000_000, 100), 968_000);
        assert_eq!(context_compact_threshold_tokens_for_setting(16_000, 100), 4_000);
        assert_eq!(context_compact_threshold_tokens_for_setting(0, 100), 0);

        assert_eq!(context_compact_threshold_tokens_for_percent(1_000, 33.333), 333);
        assert_eq!(context_compact_threshold_tokens_for_percent(3, 50.0), 2);
        assert_eq!(context_compact_threshold_tokens_for_percent(100, 0.0), 1);
        assert_eq!(context_compact_threshold_tokens_for_percent(100, 150.0), 100);
        assert_eq!(context_compact_threshold_tokens_for_percent(100, f64::NAN), 1);
        assert_eq!(context_compact_threshold_tokens_for_percent(100, f64::INFINITY), 1);
        assert_eq!(context_compact_threshold_tokens_for_percent(-5, 50.0), 0);

        // Reserve is the complement of the setting threshold.
        assert_eq!(context_compact_reserve_tokens(128_000, 25), 96_000);
        assert_eq!(context_compact_reserve_tokens(128_000, 50), 64_000);
        assert_eq!(context_compact_reserve_tokens(128_000, 100), 32_000);
        assert_eq!(context_compact_reserve_tokens(16_000, 100), 12_000);
        assert_eq!(context_compact_reserve_tokens(0, 100), 0);

        // Recent budget uses min(model window, request window); `<= 0` or no
        // override falls back to the model window exactly like the old JNI.
        assert_eq!(context_compact_recent_token_budget(128_000, 0, 100), 32_000);
        assert_eq!(context_compact_recent_token_budget(128_000, -7, 100), 32_000);
        assert_eq!(context_compact_recent_token_budget(128_000, 32_000, 100), 24_000);
        assert_eq!(context_compact_recent_token_budget(32_000, 128_000, 100), 24_000);
        assert_eq!(context_compact_recent_token_budget(0, 32_000, 100), 0);
    }

    #[test]
    fn fingerprint_export_hashes_segments_and_utf16_chunks() {
        let parts = |values: &[&str]| {
            values
                .iter()
                .map(|value| value.to_string())
                .collect::<Vec<_>>()
        };

        // Empty input is SHA-256 of the empty byte stream.
        assert_eq!(
            compaction_fingerprint(vec![]),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );

        let source = "中文😀".repeat(20_000);
        let fingerprint = compaction_fingerprint(parts(&["model", "endpoint", "key", &source]));
        assert_eq!(fingerprint.len(), 64);
        assert!(fingerprint
            .chars()
            .all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));
        assert_eq!(
            fingerprint,
            compaction_fingerprint(parts(&["model", "endpoint", "key", &source]))
        );
        assert_ne!(
            fingerprint,
            compaction_fingerprint(parts(&["different-model", "endpoint", "key", &source]))
        );
        let edited = format!("{source}edit");
        assert_ne!(
            fingerprint,
            compaction_fingerprint(parts(&["model", "endpoint", "key", &edited]))
        );

        // Segment boundaries are part of the hash, even across the 8192-unit
        // chunk boundary the implementation must not split a surrogate pair on.
        assert_ne!(
            compaction_fingerprint(parts(&["ab", "c"])),
            compaction_fingerprint(parts(&["a", "bc"]))
        );
        let emoji = "😀".repeat(5_000);
        assert_eq!(compaction_fingerprint(vec![emoji.clone()]).len(), 64);
        assert_eq!(
            compaction_fingerprint(vec![emoji.clone()]),
            compaction_fingerprint(vec![emoji.clone()])
        );
        assert_ne!(
            compaction_fingerprint(vec!["x".to_string(), emoji]),
            compaction_fingerprint(vec!["x😀".to_string()])
        );
    }

    #[test]
    fn sync_plan_export_round_trips_the_camel_case_wire() {
        // Malformed JSON is `None`; an empty object still deserializes with
        // every field defaulted, exactly like the old JNI entry point.
        assert!(sync_plan("not json".to_string()).is_none());
        let empty: Value = serde_json::from_str(&sync_plan("{}".to_string()).unwrap()).unwrap();
        assert_eq!(empty, json!({"actions": [], "conflicts": []}));

        let request = json!({
            "active": [{"conversationId": "conv-1", "hash": "h2"}],
            "localIds": ["conv-1"],
            "trashedIds": [],
            "remote": [{
                "fileName": dav_shard_file_name("conv-1".to_string()),
                "etag": "e2",
                "conversationId": "conv-1",
                "isDirectory": false,
            }],
            "remoteTombstones": [],
            "state": {
                "baselines": [{
                    "id": "conv-1",
                    "localHash": "h1",
                    "remoteEtag": "e1",
                    "remoteFile": dav_shard_file_name("conv-1".to_string()),
                }],
                "pendingTombstones": [],
            },
        });
        let raw = sync_plan(request.to_string()).expect("valid request");
        let plan: Value = serde_json::from_str(&raw).unwrap();
        let actions = plan["actions"].as_array().unwrap();
        assert_eq!(actions.len(), 1);
        assert_eq!(actions[0]["type"], "pullCompare");
        assert_eq!(actions[0]["conversationId"], "conv-1");
        assert_eq!(actions[0]["etag"], "e2");
        assert_eq!(plan["conflicts"][0]["kind"], "BOTH_CHANGED");
    }

    #[test]
    fn dav_path_etag_export_rules_are_unchanged() {
        assert_eq!(
            dav_shard_file_name("conv-1".to_string()),
            "36524fd8f6747fc2712506d01fee0e18b48cd6261295e2f7e79106460a79899f.json"
        );
        assert_eq!(dav_shard_file_name(String::new()).len(), 69);

        assert_eq!(
            dav_normalize_path("/SimpleChat/conversations/".to_string()),
            "SimpleChat/conversations"
        );
        assert_eq!(
            dav_normalize_path("https://host/dav//x/".to_string()),
            "dav/x"
        );
        assert_eq!(dav_normalize_path("  ".to_string()), "");

        assert_eq!(
            dav_join_path(vec!["https://host/dav".to_string(), "x".to_string()]),
            "https://host/dav/x"
        );
        assert_eq!(
            dav_join_path(vec!["a/".to_string(), "/b/".to_string(), "c".to_string()]),
            "a/b/c"
        );
        assert_eq!(dav_join_path(vec![]), "");

        assert_eq!(
            dav_relative_path("/dav/conv/abc.json".to_string(), "conv".to_string()).as_deref(),
            Some("abc.json")
        );
        assert_eq!(
            dav_relative_path("/dav/other/x.json".to_string(), "conv".to_string()),
            None
        );
        assert_eq!(
            dav_relative_path(
                "/dav/conv/%E4%B8%AD%E6%96%87.json".to_string(),
                "conv".to_string()
            )
            .as_deref(),
            Some("中文.json")
        );
        assert_eq!(
            dav_relative_path(
                "https://host/dav/conv/a.json?x=1".to_string(),
                "conv".to_string()
            )
            .as_deref(),
            Some("a.json")
        );
        // The base directory itself resolves to the empty relative path; the
        // multistatus parser is what drops it.
        assert_eq!(
            dav_relative_path("/dav/conv/".to_string(), "conv".to_string()).as_deref(),
            Some("")
        );

        assert_eq!(
            dav_normalize_etag("\"abc\"".to_string()).as_deref(),
            Some("abc")
        );
        assert_eq!(
            dav_normalize_etag("W/\"abc\"".to_string()).as_deref(),
            Some("abc")
        );
        assert_eq!(
            dav_normalize_etag("  w/ABC  ".to_string()).as_deref(),
            Some("abc")
        );
        assert_eq!(dav_normalize_etag(String::new()), None);
        assert_eq!(dav_normalize_etag("  ".to_string()), None);
        assert_eq!(dav_normalize_etag("W/".to_string()), None);
    }

    #[test]
    fn dav_http_date_export_parses_and_rejects_garbage() {
        assert_eq!(
            dav_parse_http_date("Sun, 29 Nov 2026 02:00:00 GMT".to_string()),
            Some(1_795_917_600_000)
        );
        // UTC is accepted like GMT; leap day 2016-02-29 was a Monday.
        assert_eq!(
            dav_parse_http_date("Sun, 29 Nov 2026 02:00:00 UTC".to_string()),
            Some(1_795_917_600_000)
        );
        assert_eq!(
            dav_parse_http_date("Mon, 29 Feb 2016 00:00:00 GMT".to_string()),
            Some(1_456_704_000_000)
        );
        // Non-leap year, wrong weekday, unknown zone and plain garbage fail.
        assert_eq!(
            dav_parse_http_date("Mon, 29 Feb 2026 00:00:00 GMT".to_string()),
            None
        );
        assert_eq!(
            dav_parse_http_date("Mon, 29 Nov 2026 02:00:00 GMT".to_string()),
            None
        );
        assert_eq!(
            dav_parse_http_date("Sun, 29 Nov 2026 02:00:00 PST".to_string()),
            None
        );
        assert_eq!(dav_parse_http_date("not a date".to_string()), None);
        assert_eq!(dav_parse_http_date(String::new()), None);
    }

    #[test]
    fn dav_multistatus_export_keeps_entry_json_and_rejects_invalid_xml() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/dav/SimpleChat/conversations/</d:href>
    <d:propstat>
      <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/SimpleChat/conversations/abc123.json</d:href>
    <d:propstat>
      <d:prop>
        <d:resourcetype/>
        <d:getetag>"ETAG-1"</d:getetag>
        <d:getcontentlength>2048</d:getcontentlength>
        <d:getlastmodified>Sun, 29 Nov 2026 02:00:00 GMT</d:getlastmodified>
      </d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/SimpleChat/other/outside.json</d:href>
    <d:propstat>
      <d:prop><d:resourcetype/><d:getetag>"outside"</d:getetag></d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
</d:multistatus>"#;

        let raw = dav_parse_multistatus(xml.to_string(), "SimpleChat/conversations".to_string())
            .expect("valid xml");
        let entries: Vec<Value> = serde_json::from_str(&raw).unwrap();
        assert_eq!(entries.len(), 1);
        assert_eq!(
            entries[0],
            json!({
                "path": "abc123.json",
                "etag": "etag-1",
                "isDirectory": false,
                "size": 2048,
                "lastModifiedMillis": 1_795_917_600_000_i64,
            })
        );

        // An entry with no usable props still appears, with JSON nulls and 0.
        let bare = r#"<d:multistatus xmlns:d="DAV:"><d:response>
            <d:href>/root/a.json</d:href>
            <d:propstat><d:prop><d:resourcetype/></d:prop>
              <d:status>HTTP/1.1 200 OK</d:status></d:propstat>
        </d:response></d:multistatus>"#;
        let entries: Vec<Value> =
            serde_json::from_str(&dav_parse_multistatus(bare.to_string(), "root".to_string()).unwrap())
                .unwrap();
        assert_eq!(
            entries,
            vec![json!({
                "path": "a.json",
                "etag": null,
                "isDirectory": false,
                "size": 0,
                "lastModifiedMillis": null,
            })]
        );

        // Invalid or empty XML is `None` (the Kotlin wrapper raises
        // DavParseException for it and for a blank response).
        assert_eq!(
            dav_parse_multistatus("<html><d:response".to_string(), "SimpleChat".to_string()),
            None
        );
        assert_eq!(
            dav_parse_multistatus(String::new(), "SimpleChat".to_string()),
            None
        );
    }
}
