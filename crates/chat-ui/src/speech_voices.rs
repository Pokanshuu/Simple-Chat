//! System TTS voice listing rules (Round 222).
//!
//! The platform supplies raw engine voices and localized display names
//! (`Locale.getDisplayName`, `Res` strings). Rust owns the pure selection:
//! interface-language filter with all-voices fallback, offline-first ordering
//! and the duplicate-label disambiguation suffix.

use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::HashMap;

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct Request {
    wanted_language: String,
    online_label: String,
    voices: Vec<InputVoice>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct InputVoice {
    name: String,
    language: String,
    place: String,
    network: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OutputVoice {
    name: String,
    label: String,
    needs_network: bool,
}

fn utf16_cmp(left: &str, right: &str) -> Ordering {
    left.encode_utf16().cmp(right.encode_utf16())
}

fn count_labels(voices: &[OutputVoice]) -> HashMap<String, usize> {
    let mut counts: HashMap<String, usize> = HashMap::new();
    for voice in voices {
        *counts.entry(voice.label.clone()).or_default() += 1;
    }
    counts
}

/// Deserialize the request, filter by language, sort and disambiguate.
pub fn describe_voices(request_json: &str) -> String {
    let request = serde_json::from_str::<Request>(request_json).unwrap_or_default();
    let has_matching_language = request
        .voices
        .iter()
        .any(|voice| voice.language == request.wanted_language);
    let selected: Vec<InputVoice> = request
        .voices
        .into_iter()
        .filter(|voice| !has_matching_language || voice.language == request.wanted_language)
        .collect();

    let mut mapped: Vec<OutputVoice> = selected
        .into_iter()
        .map(|voice| {
            let label = if voice.network {
                format!("{} · {}", voice.place, request.online_label)
            } else {
                voice.place
            };
            OutputVoice {
                name: voice.name,
                label,
                needs_network: voice.network,
            }
        })
        .collect();
    mapped.sort_by(|left, right| {
        left.needs_network
            .cmp(&right.needs_network)
            .then_with(|| utf16_cmp(&left.label, &right.label))
            .then_with(|| utf16_cmp(&left.name, &right.name))
    });

    let counts = count_labels(&mapped);
    for voice in &mut mapped {
        if counts.get(&voice.label).copied().unwrap_or(0) > 1 {
            voice.label = format!("{}（{}）", voice.label, voice.name);
        }
    }
    serde_json::to_string(&mapped).unwrap_or_else(|_| "[]".to_string())
}

#[cfg(test)]
#[path = "speech_voices_tests.rs"]
mod tests;
