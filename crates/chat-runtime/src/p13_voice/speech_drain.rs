//! Speech playback drain business logic (migrated from SpeechOutput.kt).
//!
//! Moved out of Kotlin: the two pure predicates used when finishing a spoken
//! segment. `pending_playback_frames` reports how many PCM frames are still
//! queued between the write head and the playback head; `drain_budget_ms`
//! converts that backlog into the maximum wait budget (1s slack). Kotlin keeps
//! only the AudioTrack I/O loop around these values.
//!
//! Original Kotlin semantics are preserved, including truncating division for
//! negative input (so `drain_budget_ms(-5) == 1000`).

pub const SAMPLE_RATE: i64 = 24_000;

pub fn pending_playback_frames(written_frames: i64, played_frames: i64) -> i64 {
    (written_frames - played_frames).max(0)
}

pub fn drain_budget_ms(remaining_frames: i64) -> i64 {
    remaining_frames * 1000 / SAMPLE_RATE + 1_000
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pending_frames_clamps_at_zero() {
        assert_eq!(pending_playback_frames(24_000, 19_000), 5_000);
        assert_eq!(pending_playback_frames(24_000, 24_000), 0);
        assert_eq!(pending_playback_frames(24_000, 24_100), 0);
        assert_eq!(pending_playback_frames(0, 0), 0);
    }

    #[test]
    fn drain_budget_matches_legacy_values() {
        assert_eq!(drain_budget_ms(0), 1_000);
        assert_eq!(drain_budget_ms(-5), 1_000);
        assert_eq!(drain_budget_ms(24_000), 2_000);
        assert_eq!(drain_budget_ms(12_000), 1_500);
        assert_eq!(drain_budget_ms(1), 1_000);
    }
}
