//! P1-3 package B: speech/voice/PCM business rules moved out of `chat-ui`.
//!
//! Pure rules only: no IO, clock, thread or platform access. The host keeps the
//! AudioTrack, HTTP, DataStore and SecretBox; `chat-core-ffi` exposes these
//! modules through UniFFI.

pub mod pcm_business;
pub mod speech_drain;
pub mod speech_text;
pub mod speech_voices;
pub mod voice_catalog;
pub mod voice_rules;
