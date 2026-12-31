//! UniFFI exports for P1-3 package B (speech/voice/PCM rules).
//!
//! Replaces the former 25 hand-written JNI entry points:
//! - 15 speech/voice functions (drain budget, markdown cleanup, readiness,
//!   endpoint/payload, secure URL, failure reason, DashScope audio URL,
//!   catalog/labels, Qwen preset, built-in merge, system-voice listing);
//! - 10 PCM writer/gate entry points.
//!
//! Pure rules live in `chat_runtime::p13_voice`; this module only widens
//! arguments/results into UniFFI types. The PCM writer/gate are UniFFI
//! [`uniffi::Object`]s guarded by a `Mutex` instead of opaque `i64` handles, so
//! the generated Kotlin binding owns their lifetime (`AutoCloseable` / GC
//! cleaner) and no `New`/`Free` pair is exported.
//!
//! Semantics kept from the JNI wrappers and their Kotlin callers:
//! - writer `feed`: `length < 0` means 0 and is clamped to `buffer.len()`;
//! - writer `commit`: negative byte counts are ignored;
//! - gate `write`: `offset < 0` means 0, `length < 0` means 0, both clamped to
//!   `buffer.len()` (`offset` beyond the end yields an empty slice);
//! - gate `finish` / `is_started` behave as before, including the no-start
//!   guarantee when no data arrived;
//! - `voice_dash_scope_audio_url` returns `None` (Kotlin `null`) when the body
//!   is not a successful DashScope response.

use std::sync::{Mutex, MutexGuard};

use chat_runtime::p13_voice::{
    pcm_business, speech_drain, speech_text, speech_voices, voice_catalog, voice_rules,
};
use chat_runtime::auto_read;

// ---------------------------------------------------------------------------
// Speech drain, markdown cleanup and voice rules
// ---------------------------------------------------------------------------

/// Frames still queued between the write head and the playback head.
///
/// Never negative: a playback head slightly past the write head clamps to 0.
#[uniffi::export]
pub fn speech_pending_playback_frames(written_frames: i64, played_frames: i64) -> i64 {
    speech_drain::pending_playback_frames(written_frames, played_frames)
}

/// Maximum drain wait in ms for `remaining_frames` at 24 kHz plus 1s slack.
///
/// Truncating division is intentional: `drain_budget_ms(-5) == 1000`.
#[uniffi::export]
pub fn speech_drain_budget_ms(remaining_frames: i64) -> i64 {
    speech_drain::drain_budget_ms(remaining_frames)
}

/// Strip markdown scaffolding (code fences, tables, links, markers) so the
/// result reads naturally aloud. Empty/blank input yields an empty string.
#[uniffi::export]
pub fn speech_prepare_for_speech(markdown: String) -> String {
    speech_text::prepare_for_speech(&markdown)
}

/// Local TTS readiness: enabled, valid base URL and a usable key for the
/// selected `reuseChatKey` mode. No network or decryption happens here.
#[uniffi::export]
pub fn voice_is_configured(
    enabled: bool,
    base_url: String,
    chat_base_url: String,
    reuse_chat_key: bool,
    chat_key: String,
    encrypted_key: String,
) -> bool {
    voice_rules::is_configured(
        enabled,
        &base_url,
        &chat_base_url,
        reuse_chat_key,
        &chat_key,
        &encrypted_key,
    )
}

/// Speech endpoint for the adapter, derived from the configured or chat base.
#[uniffi::export]
pub fn voice_speech_endpoint(adapter: String, base_url: String, chat_base_url: String) -> String {
    voice_rules::speech_endpoint(&adapter, &base_url, &chat_base_url)
}

/// Complete JSON request body for the OpenAI-compatible or DashScope adapter.
#[uniffi::export]
pub fn voice_speech_payload(
    adapter: String,
    text: String,
    voice_name: String,
    model: String,
) -> String {
    voice_rules::speech_payload(&adapter, &text, &voice_name, &model)
}

/// Upgrade a leading `http://` audio URL to `https://`.
#[uniffi::export]
pub fn voice_secure_url(url: String) -> String {
    voice_rules::secure_url(&url)
}

/// Human-readable failure for a non-2xx TTS response.
///
/// DashScope prefers JSON `message`/`code`; other adapters keep the first 200
/// UTF-16 units of the body (never splitting a surrogate pair).
#[uniffi::export]
pub fn voice_failure_reason(adapter: String, status_code: i32, body: String) -> String {
    voice_rules::voice_failure_reason(&adapter, i64::from(status_code), &body)
}

/// `output.audio.url` from a successful DashScope synthesis response, or `None`.
#[uniffi::export]
pub fn voice_dash_scope_audio_url(body: String) -> Option<String> {
    voice_rules::dashscope_audio_url(&body)
}

// ---------------------------------------------------------------------------
// Voice catalog / labels / system voice listing (JSON wire kept verbatim)
// ---------------------------------------------------------------------------

/// Built-in catalog JSON for an adapter: DashScope's five voices or the six
/// OpenAI-compatible voices.
#[uniffi::export]
pub fn voice_catalog(adapter: String) -> String {
    voice_catalog::catalog(&adapter)
}

/// Human-readable protocol name shown in settings.
#[uniffi::export]
pub fn voice_adapter_label(adapter: String) -> String {
    voice_catalog::adapter_label(&adapter)
}

/// Display-name precedence: non-blank user label, then catalog label, then id.
#[uniffi::export]
pub fn voice_label_of(adapter: String, id: String, labels_json: String) -> String {
    voice_catalog::label_of(&adapter, &id, &labels_json)
}

/// Qwen DashScope quick-preset JSON (key handling stays in the host).
#[uniffi::export]
pub fn voice_qwen_preset() -> String {
    voice_catalog::qwen_preset()
}

/// Merge missing built-in voices into the custom list and label map.
/// Invalid JSON degrades to empty inputs instead of failing the save.
#[uniffi::export]
pub fn voice_merge_built_ins(
    adapter: String,
    voices_json: String,
    custom_voices_json: String,
    labels_json: String,
) -> String {
    voice_catalog::merge_builtins(&adapter, &voices_json, &custom_voices_json, &labels_json)
}

/// Filter/sort/disambiguate system TTS voices from the request JSON.
/// Malformed or empty requests yield `[]`.
#[uniffi::export]
pub fn voice_describe(request_json: String) -> String {
    speech_voices::describe_voices(&request_json)
}

// ---------------------------------------------------------------------------
// PCM writer (frame alignment, WAV header skip, bytes accounting)
// ---------------------------------------------------------------------------

/// PCM writer state object. Replaces `speechPcmWriterNew/Free/Feed/Commit/
/// BytesWritten`; the generated binding releases the Rust state on close/GC.
#[derive(uniffi::Object)]
pub struct SpeechPcmWriter {
    inner: Mutex<pcm_business::PcmWriterState>,
}

#[uniffi::export]
impl SpeechPcmWriter {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(pcm_business::PcmWriterState::new()),
        }
    }

    /// Feed the first `length` bytes of `buffer` and return the complete
    /// even-length frames ready for `AudioTrack`. `length < 0` means 0; a
    /// `length` past the end of `buffer` is clamped.
    pub fn feed(&self, buffer: Vec<u8>, length: i32) -> Vec<u8> {
        let len = (length.max(0) as usize).min(buffer.len());
        self.lock().feed(&buffer[..len])
    }

    /// Record bytes successfully written to the track. Negative counts are
    /// ignored, matching the old JNI `bytes.max(0)` clamp.
    pub fn commit(&self, bytes: i32) {
        self.lock().commit(i64::from(bytes.max(0)));
    }

    /// Total bytes committed toward the track (carry and WAV header excluded).
    pub fn bytes_written(&self) -> i64 {
        self.lock().bytes_written()
    }
}

impl SpeechPcmWriter {
    fn lock(&self) -> MutexGuard<'_, pcm_business::PcmWriterState> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

impl Default for SpeechPcmWriter {
    fn default() -> Self {
        Self::new()
    }
}

// ---------------------------------------------------------------------------
// PCM playback gate (pre-roll buffering, ordered write-before-start)
// ---------------------------------------------------------------------------

/// Write chunks and whether `start()` should follow, in write order.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PcmGateActions {
    /// Buffered/copied chunks, in original order, ready for `writeAll`.
    pub write: Vec<Vec<u8>>,
    /// Whether playback should start after writing every chunk.
    pub start: bool,
}

impl From<pcm_business::GateActions> for PcmGateActions {
    fn from(value: pcm_business::GateActions) -> Self {
        Self {
            write: value.write,
            start: value.start,
        }
    }
}

/// PCM playback gate state object. Replaces `speechPcmGateNew/Free/Write/
/// Finish/IsStarted`; the generated binding releases the Rust state on
/// close/GC.
#[derive(uniffi::Object)]
pub struct SpeechPcmGate {
    inner: Mutex<pcm_business::PcmPlaybackGateState>,
}

#[uniffi::export]
impl SpeechPcmGate {
    /// `pre_roll_bytes < 0` is treated as 0 (first chunk starts playback).
    #[uniffi::constructor]
    pub fn new(pre_roll_bytes: i32) -> Self {
        Self {
            inner: Mutex::new(pcm_business::PcmPlaybackGateState::new(pre_roll_bytes)),
        }
    }

    /// Feed `buffer[offset .. offset + length]` (both clamped like the old JNI
    /// wrapper: negatives become 0, end clamps to `buffer.len()`).
    pub fn write(&self, buffer: Vec<u8>, offset: i32, length: i32) -> PcmGateActions {
        let start = (offset.max(0) as usize).min(buffer.len());
        let end = start
            .saturating_add(length.max(0) as usize)
            .min(buffer.len());
        self.lock().write(&buffer[start..end]).into()
    }

    /// Flush a short stream that never reached the pre-roll threshold.
    /// No data means no start.
    pub fn finish(&self) -> PcmGateActions {
        self.lock().finish().into()
    }

    /// Whether playback has already been started for this stream.
    pub fn is_started(&self) -> bool {
        self.lock().is_started()
    }
}

impl SpeechPcmGate {
    fn lock(&self) -> MutexGuard<'_, pcm_business::PcmPlaybackGateState> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

/// P2-7: index of the first message that is the completed live assistant reply
/// eligible for auto read-aloud. `messages_json` is
/// `[{id, role, status, content}, ...]`; playback/lifecycle stays on the host.
#[uniffi::export]
pub fn auto_read_reply_index(
    event_conversation_id: String,
    message_id: String,
    current_conversation_id: Option<String>,
    enabled: bool,
    available: bool,
    messages_json: String,
) -> Option<u32> {
    auto_read::auto_read_reply_index(
        &event_conversation_id,
        &message_id,
        current_conversation_id.as_deref(),
        enabled,
        available,
        &messages_json,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn drain_and_speech_text_match_legacy_values() {
        assert_eq!(speech_pending_playback_frames(24_000, 19_000), 5_000);
        assert_eq!(speech_pending_playback_frames(24_000, 24_100), 0);
        assert_eq!(speech_drain_budget_ms(0), 1_000);
        assert_eq!(speech_drain_budget_ms(-5), 1_000);
        assert_eq!(speech_drain_budget_ms(12_000), 1_500);

        assert_eq!(speech_prepare_for_speech(String::new()), "");
        assert_eq!(speech_prepare_for_speech("   \n\n  ".to_string()), "");
        assert_eq!(
            speech_prepare_for_speech("用 `remember` 就够了".to_string()),
            "用 remember 就够了"
        );
        assert_eq!(
            speech_prepare_for_speech("## 第一章\n- 第一条".to_string()),
            "第一章\n第一条"
        );
        assert!(!speech_prepare_for_speech("```kotlin\nfun main() {}\n```".to_string())
            .contains("fun main"));
    }

    #[test]
    fn voice_rules_keep_readiness_payload_and_failure_semantics() {
        let official = "https://chat.example";
        let configured = |enabled, base: &str, chat: &str, reuse, key: &str, enc: &str| {
            voice_is_configured(
                enabled,
                base.to_string(),
                chat.to_string(),
                reuse,
                key.to_string(),
                enc.to_string(),
            )
        };
        assert!(configured(true, "", official, true, "sk-key", ""));
        assert!(!configured(false, "", official, true, "sk-key", ""));
        assert!(!configured(true, "", "not a url", true, "sk-key", ""));
        assert!(!configured(true, "", official, true, "sk-\u{4f60}", ""));
        assert!(!configured(true, "", official, false, "sk-key", "   "));
        assert!(configured(true, "", official, false, "", "encrypted"));

        assert_eq!(
            voice_speech_endpoint(
                "OPENAI_TTS".to_string(),
                "https://api.deepseek.com/anthropic/v1".to_string(),
                String::new()
            ),
            "https://api.deepseek.com/v1/audio/speech"
        );
        assert_eq!(
            voice_speech_endpoint(
                "DASHSCOPE_TTS".to_string(),
                "https://maas.qianwenaiapi.com".to_string(),
                "https://chat.example".to_string()
            ),
            "https://maas.qianwenaiapi.com/api/v1/services/aigc/multimodal-generation/generation"
        );
        assert_eq!(
            voice_speech_payload(
                "OPENAI_TTS".to_string(),
                "hello \"world\"\nnext".to_string(),
                String::new(),
                String::new()
            ),
            r#"{"model":"tts-1","input":"hello \"world\"\nnext","voice":"alloy"}"#
        );
        assert_eq!(
            voice_speech_payload(
                "DASHSCOPE_TTS".to_string(),
                "x".to_string(),
                "Cherry".to_string(),
                "qwen3-tts-flash".to_string()
            ),
            r#"{"model":"qwen3-tts-flash","input":{"text":"x"},"parameters":{"voice":"Cherry","format":"wav"}}"#
        );
        assert_eq!(
            voice_secure_url("http://oss.example/a.wav?sign=1".to_string()),
            "https://oss.example/a.wav?sign=1"
        );
        assert_eq!(
            voice_secure_url("HTTP://oss.example/a.wav".to_string()),
            "HTTP://oss.example/a.wav"
        );

        assert_eq!(
            voice_failure_reason(
                "DASHSCOPE_TTS".to_string(),
                400,
                r#"{"code":"Bad","message":"Due to invalid text, invalid audio was returned"}"#
                    .to_string()
            ),
            "合成失败：请求结构不被接受（input 应为 {\"text\": ...}）"
        );
        assert_eq!(
            voice_failure_reason("DASHSCOPE_TTS".to_string(), 502, "<html>bad</html>".to_string()),
            "请求失败（http 502）"
        );
        assert_eq!(
            voice_failure_reason("OPENAI_TTS".to_string(), 503, "   ".to_string()),
            "请求失败（http 503）"
        );
        // 150 emoji = 300 UTF-16 units, cut at 200 units without splitting a pair.
        assert_eq!(
            voice_failure_reason("OPENAI_TTS".to_string(), 500, "😀".repeat(150)),
            "😀".repeat(100)
        );

        assert_eq!(
            voice_dash_scope_audio_url(
                r#"{"output":{"audio":{"url":"http://oss.example/a.wav?sign=1"}}}"#.to_string()
            )
            .as_deref(),
            Some("http://oss.example/a.wav?sign=1")
        );
        assert_eq!(
            voice_dash_scope_audio_url(r#"{"output":{"audio":{}}}"#.to_string()),
            None
        );
        assert_eq!(voice_dash_scope_audio_url("not json".to_string()), None);
    }

    #[test]
    fn catalog_labels_and_voice_listing_keep_json_wire() {
        let dashscope: serde_json::Value =
            serde_json::from_str(&voice_catalog("DASHSCOPE_TTS".to_string())).unwrap();
        let ids: Vec<&str> = dashscope
            .as_array()
            .unwrap()
            .iter()
            .map(|entry| entry["id"].as_str().unwrap())
            .collect();
        assert_eq!(ids, ["Cherry", "Ethan", "Nofish", "Jennifer", "Dylan"]);
        assert_eq!(dashscope[0]["label"], "Cherry · 女声 · 温柔");

        let openai: serde_json::Value =
            serde_json::from_str(&voice_catalog("CUSTOM_OPENAI".to_string())).unwrap();
        assert_eq!(openai.as_array().unwrap().len(), 6);
        assert_eq!(openai[5]["id"], "shimmer");

        assert_eq!(
            voice_adapter_label("DASHSCOPE_TTS".to_string()),
            "千问 MaaS（DashScope）"
        );
        assert_eq!(
            voice_adapter_label("OPENAI_TTS".to_string()),
            "OpenAI 兼容（/v1/audio/speech）"
        );

        let labels = r#"{"Cherry":"  我的主音","alloy":"我的合金","orphan":"保留"}"#;
        assert_eq!(
            voice_label_of("DASHSCOPE_TTS".to_string(), "Cherry".to_string(), labels.to_string()),
            "  我的主音"
        );
        assert_eq!(
            voice_label_of("DASHSCOPE_TTS".to_string(), "Ethan".to_string(), labels.to_string()),
            "Ethan · 男声 · 沉稳"
        );
        assert_eq!(
            voice_label_of("OPENAI_TTS".to_string(), "alloy".to_string(), String::new()),
            "alloy · 中性 · 百搭"
        );
        assert_eq!(
            voice_label_of("DASHSCOPE_TTS".to_string(), "cloned".to_string(), "not json".to_string()),
            "cloned"
        );

        let preset: serde_json::Value = serde_json::from_str(&voice_qwen_preset()).unwrap();
        assert_eq!(preset["adapter"], "DASHSCOPE_TTS");
        assert_eq!(preset["model"], "qwen3-tts-flash");
        assert_eq!(
            preset["customVoices"],
            serde_json::json!(["Cherry", "Ethan", "Nofish", "Jennifer", "Dylan"])
        );

        let merged: serde_json::Value = serde_json::from_str(&voice_merge_built_ins(
            "DASHSCOPE_TTS".to_string(),
            r#"["Ethan","Cherry"]"#.to_string(),
            r#"["mine","Ethan","mine"]"#.to_string(),
            r#"{"mine":"我的","Cherry":"我的 Cherry"}"#.to_string(),
        ))
        .unwrap();
        assert_eq!(
            merged["customVoices"],
            serde_json::json!(["mine", "Ethan", "Nofish", "Jennifer", "Dylan"])
        );
        assert_eq!(merged["voiceLabels"]["Cherry"], "我的 Cherry");
        assert_eq!(merged["voiceLabels"]["Nofish"], "Nofish · 女声 · 活泼");
        // Invalid JSON degrades to empty inputs instead of failing the merge.
        let merged: serde_json::Value = serde_json::from_str(&voice_merge_built_ins(
            "DASHSCOPE_TTS".to_string(),
            "bad".to_string(),
            "bad".to_string(),
            "bad".to_string(),
        ))
        .unwrap();
        assert_eq!(merged["customVoices"].as_array().unwrap().len(), 5);

        let described: serde_json::Value = serde_json::from_str(&voice_describe(
            r#"{"wantedLanguage":"zh","onlineLabel":"需联网","voices":[
                {"name":"z-net","language":"zh","place":"中文（中国）","network":true},
                {"name":"b-local","language":"zh","place":"中文（中国）","network":false},
                {"name":"a-local","language":"zh","place":"中文（中国）","network":false},
                {"name":"en","language":"en","place":"English","network":false}
            ]}"#
                .to_string(),
        ))
        .unwrap();
        let names: Vec<&str> = described
            .as_array()
            .unwrap()
            .iter()
            .map(|voice| voice["name"].as_str().unwrap())
            .collect();
        assert_eq!(names, ["a-local", "b-local", "z-net"]);
        assert_eq!(described[0]["label"], "中文（中国）（a-local）");
        assert_eq!(described[2]["label"], "中文（中国） · 需联网");
        assert_eq!(voice_describe("not json".to_string()), "[]");
        assert_eq!(voice_describe("{}".to_string()), "[]");
    }

    #[test]
    fn pcm_writer_object_clamps_lengths_and_accounts_bytes() {
        let writer = SpeechPcmWriter::new();
        // Negative length and empty buffers produce nothing.
        assert!(writer.feed(vec![1, 2, 3], -7).is_empty());
        assert!(writer.feed(Vec::new(), 10).is_empty());
        assert!(writer.feed(vec![1, 2, 3], 0).is_empty());
        // Length past the end is clamped to the buffer.
        assert_eq!(writer.feed(vec![7, 8], 99), vec![7, 8]);
        writer.commit(-5);
        writer.commit(2);
        assert_eq!(writer.bytes_written(), 2);

        // Odd chunks and carry across blocks.
        let source: Vec<u8> = (0..1001).map(|i| ((i * 31) & 0xFF) as u8).collect();
        let writer = SpeechPcmWriter::new();
        let mut out = Vec::new();
        let mut offset = 0;
        let sizes = [1usize, 3, 7, 13, 1, 255, 129];
        let mut i = 0;
        while offset < source.len() {
            let size = sizes[i % sizes.len()].min(source.len() - offset);
            let ready = writer.feed(source[offset..offset + size].to_vec(), size as i32);
            assert_eq!(ready.len() % 2, 0, "each write must be frame aligned");
            writer.commit(ready.len() as i32);
            out.extend(ready);
            offset += size;
            i += 1;
        }
        assert_eq!(out.len(), 1000);
        assert_eq!(out, source[..1000]);
        assert_eq!(writer.bytes_written(), 1000);

        // Initial RIFF/WAVE header is skipped once.
        let writer = SpeechPcmWriter::new();
        let mut stream = vec![0u8; 44];
        stream[0..4].copy_from_slice(b"RIFF");
        stream[8..12].copy_from_slice(b"WAVE");
        let body: Vec<u8> = (0..100).map(|i| (i & 0xFF) as u8).collect();
        stream.extend_from_slice(&body);
        let ready = writer.feed(stream, 144);
        assert_eq!(ready, body);
        writer.commit(ready.len() as i32);
        assert_eq!(writer.bytes_written(), 100);
    }

    #[test]
    fn pcm_gate_object_clamps_offset_and_length_and_orders_writes() {
        let gate = SpeechPcmGate::new(10);
        // Out-of-range offset and negative length clamp to an empty slice and
        // leave the gate untouched.
        assert_eq!(
            gate.write(vec![1, 2, 3, 4], 99, 4),
            PcmGateActions { write: Vec::new(), start: false }
        );
        assert_eq!(
            gate.write(vec![1, 2, 3, 4], 0, -3),
            PcmGateActions { write: Vec::new(), start: false }
        );
        // Negative offset means 0: 4 bytes buffered, still below the 10-byte pre-roll.
        assert_eq!(
            gate.write(vec![1, 2, 3, 4], -1, 4),
            PcmGateActions { write: Vec::new(), start: false }
        );
        assert!(!gate.is_started());
        // Length past the end is clamped: 2 more bytes buffered (6 total).
        assert_eq!(
            gate.write(vec![5, 6], 0, 99),
            PcmGateActions { write: Vec::new(), start: false }
        );
        // 4 more bytes reach the pre-roll: every buffered chunk is copied and
        // returned in order, then playback starts.
        let actions = gate.write(vec![7, 8, 9, 10, 11], 1, 4);
        assert_eq!(
            actions,
            PcmGateActions {
                write: vec![vec![1, 2, 3, 4], vec![5, 6], vec![8, 9, 10, 11]],
                start: true
            }
        );
        assert!(gate.is_started());
        // After start, chunks bypass and never start again.
        let more = gate.write(vec![9, 8, 7], 0, 99);
        assert_eq!(
            more,
            PcmGateActions { write: vec![vec![9, 8, 7]], start: false }
        );
        assert_eq!(
            gate.finish(),
            PcmGateActions { write: Vec::new(), start: false }
        );

        // Short stream: finish flushes buffered chunks in order after a start.
        let short = SpeechPcmGate::new(10);
        assert_eq!(
            short.write(vec![0, 1, 2, 3], 0, 4),
            PcmGateActions { write: Vec::new(), start: false }
        );
        let finish = short.finish();
        assert_eq!(
            finish,
            PcmGateActions {
                write: vec![vec![0, 1, 2, 3]],
                start: true
            }
        );
        assert!(short.is_started());
        assert_eq!(
            short.finish(),
            PcmGateActions { write: Vec::new(), start: false }
        );

        // No data, zero length and negative offset never start playback.
        let empty = SpeechPcmGate::new(10);
        assert_eq!(
            empty.finish(),
            PcmGateActions { write: Vec::new(), start: false }
        );
        assert!(!empty.is_started());
        let zero = SpeechPcmGate::new(0);
        assert_eq!(
            zero.write(vec![5], 0, 0),
            PcmGateActions { write: Vec::new(), start: false }
        );
        assert_eq!(
            zero.write(vec![5], 5, 1),
            PcmGateActions { write: Vec::new(), start: false }
        );
        assert_eq!(
            zero.finish(),
            PcmGateActions { write: Vec::new(), start: false }
        );
        assert!(!zero.is_started());
        let started = zero.write(vec![5, 6], 0, 2);
        assert_eq!(
            started,
            PcmGateActions { write: vec![vec![5, 6]], start: true }
        );
        assert!(zero.is_started());
        // Negative pre-roll behaves like zero.
        let negative = SpeechPcmGate::new(-4);
        assert_eq!(
            negative.write(vec![5], 0, 1),
            PcmGateActions { write: vec![vec![5]], start: true }
        );
    }
}
