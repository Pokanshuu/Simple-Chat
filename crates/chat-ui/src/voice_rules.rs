//! Voice API readiness, speech endpoint/payload and audio URL rules (Round 214).

use chat_runtime::api_key::is_header_safe;
use chat_runtime::endpoint_rules::{official_chat_root, parse_http_url};
use serde_json::Value;

pub fn is_configured(
    enabled: bool,
    configured_base_url: &str,
    chat_base_url: &str,
    reuse_chat_key: bool,
    chat_key: &str,
    encrypted_key: &str,
) -> bool {
    if !enabled {
        return false;
    }
    let raw_base = if configured_base_url.trim().is_empty() {
        chat_base_url
    } else {
        configured_base_url
    };
    if parse_http_url(raw_base).is_none() {
        return false;
    }
    if reuse_chat_key {
        !chat_key.trim().is_empty() && is_header_safe(chat_key)
    } else {
        !encrypted_key.trim().is_empty()
    }
}

/// Resolve the speech endpoint from the configured/chat base; protocol-specific
/// paths follow the adapter. Invalid base strings still pass through (the caller
/// reports the network error), matching the Kotlin lookup.
///
/// DashScope MaaS has no `/v1/audio/speech` (404) and expects `input: {text}`;
/// its endpoint and payload are kept separate so both adapters stay explicit.
pub fn speech_endpoint(adapter: &str, configured_base_url: &str, chat_base_url: &str) -> String {
    let configured = if configured_base_url.trim().is_empty() {
        chat_base_url
    } else {
        configured_base_url
    };
    let base = official_chat_root(configured).unwrap_or_else(|| configured.to_string());
    let base = base.trim().trim_end_matches('/');
    let base = base.strip_suffix("/anthropic/v1").unwrap_or(base);
    let base = base.strip_suffix("/anthropic").unwrap_or(base);
    let base = base.strip_suffix("/compatible-mode/v1").unwrap_or(base);
    let base = base.strip_suffix("/v1").unwrap_or(base);
    if adapter == "DASHSCOPE_TTS" {
        format!("{base}/api/v1/services/aigc/multimodal-generation/generation")
    } else {
        format!("{base}/v1/audio/speech")
    }
}

fn quote(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 2);
    out.push('"');
    for ch in value.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            ch if (ch as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", ch as u32)),
            ch => out.push(ch),
        }
    }
    out.push('"');
    out
}

/// Complete JSON request body for the two voice adapters.
pub fn speech_payload(adapter: &str, text: &str, voice_name: &str, model: &str) -> String {
    if adapter == "DASHSCOPE_TTS" {
        let mut out = String::new();
        out.push_str("{\"model\":");
        out.push_str(&quote(if model.trim().is_empty() {
            "qwen3-tts-flash"
        } else {
            model
        }));
        out.push_str(",\"input\":{\"text\":");
        out.push_str(&quote(text));
        out.push_str("},\"parameters\":{");
        if !voice_name.trim().is_empty() {
            out.push_str("\"voice\":");
            out.push_str(&quote(voice_name));
            out.push(',');
        }
        out.push_str("\"format\":\"wav\"}}");
        out
    } else {
        let mut out = String::new();
        out.push_str("{\"model\":");
        out.push_str(&quote(if model.trim().is_empty() {
            "tts-1"
        } else {
            model
        }));
        out.push_str(",\"input\":");
        out.push_str(&quote(text));
        out.push_str(",\"voice\":");
        out.push_str(&quote(if voice_name.trim().is_empty() {
            "alloy"
        } else {
            voice_name
        }));
        out.push('}');
        out
    }
}

/// Upgrade OSS audio URLs from http to https (Android 9+ blocks cleartext).
pub fn secure_url(url: &str) -> String {
    if let Some(rest) = url.strip_prefix("http://") {
        format!("https://{rest}")
    } else {
        url.to_string()
    }
}

fn take_utf16(text: &str, max_units: usize) -> String {
    let mut units: Vec<u16> = text.encode_utf16().take(max_units).collect();
    if units
        .last()
        .is_some_and(|unit| (0xD800..=0xDBFF).contains(unit))
    {
        units.pop();
    }
    String::from_utf16_lossy(&units)
}

fn humanize(raw: &str) -> String {
    let lower = raw.to_lowercase();
    if lower.contains("invalid audio was returned") {
        "合成失败：请求结构不被接受（input 应为 {\"text\": ...}）".to_string()
    } else if lower.contains("not licensed") {
        "该音色不在当前 Key 的授权范围内".to_string()
    } else if lower.contains("voice property is required") {
        "缺少音色参数".to_string()
    } else if raw.starts_with("http ") {
        format!("请求失败（{raw}）")
    } else {
        raw.to_string()
    }
}

/// Human-readable failure for a non-2xx TTS response. DashScope tries its JSON
/// message/code first; OpenAI-compatible adapters use the first 200 UTF-16 units.
pub fn voice_failure_reason(adapter: &str, status_code: i64, body: &str) -> String {
    if adapter == "DASHSCOPE_TTS" {
        let parsed = serde_json::from_str::<Value>(body).ok();
        let message = parsed
            .as_ref()
            .and_then(|value| value.get("message"))
            .and_then(Value::as_str);
        let code = parsed
            .as_ref()
            .and_then(|value| value.get("code"))
            .and_then(Value::as_str);
        let raw = message
            .or(code)
            .map(str::to_string)
            .unwrap_or_else(|| format!("http {status_code}"));
        return humanize(&raw);
    }
    let text = take_utf16(body, 200);
    let raw = if text.trim().is_empty() {
        format!("http {status_code}")
    } else {
        text
    };
    humanize(&raw)
}

/// Extract `output.audio.url` from a successful DashScope synthesis response.
pub fn dashscope_audio_url(body: &str) -> Option<String> {
    let value: Value = serde_json::from_str(body).ok()?;
    value
        .get("output")?
        .get("audio")?
        .get("url")?
        .as_str()
        .map(str::to_string)
}

#[cfg(test)]
#[path = "voice_rules_tests.rs"]
mod tests;
