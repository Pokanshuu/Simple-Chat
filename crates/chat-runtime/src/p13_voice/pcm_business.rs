//! PCM playback/session business migrated from SpeechOutput.kt.
//!
//! - `PcmWriterState`: guarantees complete 16-bit frames across arbitrary
//!   InputStream chunk splits (carry half-sample across blocks), skips an initial
//!   RIFF/WAVE 44-byte header, and counts only bytes actually written toward
//!   `bytes_written` (drain waits use this). Partial-write retry loop and the
//!   AudioTrack callback remain in Kotlin.
//! - `PcmPlaybackGateState`: pre-roll buffering ("collect first, then start")
//!   with copied chunks, ordered write-before-start on drain, short-stream
//!   finish, and no start when no data arrived. Actual `AudioTrack.write`/
//!   `play` callbacks remain in Kotlin.
//!
//! JNI hands byte chunks as lowercase hex and gate actions as JSON
//! `{write:[hex...], start:bool}` so the existing Kotlin event-order tests
//! (one `writeAll` per buffered chunk) stay identical.

#[derive(Debug, Clone, Default)]
pub struct PcmWriterState {
    /// Previous odd trailing byte, if any (high byte of a half sample).
    carry: Option<u8>,
    header_checked: bool,
    bytes_written: i64,
}

fn is_riff_wave(data: &[u8]) -> bool {
    data.len() >= 12
        && &data[0..4] == b"RIFF"
        && &data[8..12] == b"WAVE"
}

impl PcmWriterState {
    pub fn new() -> Self {
        Self::default()
    }

    /// Feed one read chunk (first `length` bytes) and return the contiguous,
    /// even-length bytes ready to write to the PCM16 track. Updates carry and
    /// header state immediately; `commit` records successful writes.
    pub fn feed(&mut self, data: &[u8]) -> Vec<u8> {
        let mut offset = 0usize;
        let mut remaining = data.len();
        if !self.header_checked {
            self.header_checked = true;
            if remaining >= 44 && is_riff_wave(data) {
                offset = 44;
            }
        }
        remaining = remaining.saturating_sub(offset);
        if remaining == 0 {
            return Vec::new();
        }
        let mut out = Vec::with_capacity(remaining + 1);
        if let Some(carry) = self.carry.take() {
            out.push(carry);
            out.push(data[offset]);
            offset += 1;
            remaining -= 1;
            if remaining == 0 {
                return out;
            }
        }
        let even = remaining & !1;
        if even > 0 {
            out.extend_from_slice(&data[offset..offset + even]);
        }
        if remaining & 1 == 1 {
            self.carry = Some(data[offset + remaining - 1]);
        }
        out
    }

    pub fn commit(&mut self, bytes_written: i64) {
        if bytes_written > 0 {
            self.bytes_written += bytes_written;
        }
    }

    pub fn bytes_written(&self) -> i64 {
        self.bytes_written
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct GateActions {
    pub write: Vec<Vec<u8>>,
    pub start: bool,
}

#[derive(Debug, Clone, Default)]
pub struct PcmPlaybackGateState {
    pre_roll_bytes: usize,
    pending: Vec<Vec<u8>>,
    pending_bytes: usize,
    started: bool,
}

impl PcmPlaybackGateState {
    pub fn new(pre_roll_bytes: i32) -> Self {
        Self {
            pre_roll_bytes: pre_roll_bytes.max(0) as usize,
            ..Default::default()
        }
    }

    pub fn is_started(&self) -> bool {
        self.started
    }

    /// Returns the bytes to write now and whether `start()` should follow.
    /// Chunks are copied because upstream reuses its ByteArray.
    pub fn write(&mut self, data: &[u8]) -> GateActions {
        if data.is_empty() {
            return GateActions::default();
        }
        if self.started {
            return GateActions { write: vec![data.to_vec()], start: false };
        }
        self.pending.push(data.to_vec());
        self.pending_bytes += data.len();
        if self.pending_bytes >= self.pre_roll_bytes {
            self.drain()
        } else {
            GateActions::default()
        }
    }

    pub fn finish(&mut self) -> GateActions {
        if self.started || self.pending_bytes == 0 {
            return GateActions::default();
        }
        self.drain()
    }

    fn drain(&mut self) -> GateActions {
        self.started = true;
        let chunks = std::mem::take(&mut self.pending);
        self.pending_bytes = 0;
        GateActions { write: chunks, start: true }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pcm(size: usize, seed: usize) -> Vec<u8> {
        (0..size).map(|i| ((i * 31 + seed) & 0xFF) as u8).collect()
    }

    fn feed_all(state: &mut PcmWriterState, chunks: &[&[u8]]) -> Vec<u8> {
        let mut out = Vec::new();
        for chunk in chunks {
            let ready = state.feed(chunk);
            state.commit(ready.len() as i64);
            out.extend(ready);
        }
        out
    }

    #[test]
    fn writer_odd_chunks_restore_complete_frames_and_carry() {
        let source = pcm(1001, 0);
        let sizes = [1usize, 3, 7, 13, 1, 255, 129];
        let mut state = PcmWriterState::new();
        let mut offset = 0;
        let mut i = 0;
        let mut out = Vec::new();
        while offset < source.len() {
            let size = sizes[i % sizes.len()].min(source.len() - offset);
            let ready = state.feed(&source[offset..offset + size]);
            assert!(ready.len() % 2 == 0, "each write must be frame aligned");
            state.commit(ready.len() as i64);
            out.extend(ready);
            offset += size;
            i += 1;
        }
        assert_eq!(out.len(), 1000);
        assert_eq!(out, source[..1000]);
        assert_eq!(state.bytes_written(), 1000);
    }

    #[test]
    fn writer_carry_across_blocks_and_wav_header_skip() {
        let source = pcm(10, 0);
        let mut state = PcmWriterState::new();
        assert!(state.feed(&source[..1]).is_empty());
        assert_eq!(state.feed(&source[1..]), source);
        let mut state2 = PcmWriterState::new();
        let mut stream = vec![0u8; 44];
        stream[0..4].copy_from_slice(b"RIFF");
        stream[8..12].copy_from_slice(b"WAVE");
        let body = pcm(100, 0);
        stream.extend_from_slice(&body);
        let out = state2.feed(&stream);
        assert_eq!(out, body);
        state2.commit(out.len() as i64);
        assert_eq!(state2.bytes_written(), 100);
    }

    #[test]
    fn writer_odd_tail_of_header_chunk_and_zero_lengths_are_safe() {
        assert!(PcmWriterState::new().feed(&[]).is_empty());
        let mut state = PcmWriterState::new();
        let mut chunk = vec![0u8; 45];
        chunk[0..4].copy_from_slice(b"RIFF");
        chunk[8..12].copy_from_slice(b"WAVE");
        let out = state.feed(&chunk);
        assert!(out.is_empty());
        // One byte after WAV header: stays in carry until next block.
        let mut state = PcmWriterState::new();
        let mut first = vec![0u8; 44];
        first[0..4].copy_from_slice(b"RIFF");
        first[8..12].copy_from_slice(b"WAVE");
        assert!(state.feed(&first).is_empty());
        assert!(state.feed(&[7]).is_empty());
        assert_eq!(state.feed(&[8]), vec![7, 8]);
    }

    #[test]
    fn gate_buffers_until_preroll_then_writes_in_order_before_start() {
        let mut gate = PcmPlaybackGateState::new(10);
        assert_eq!(gate.write(&pcm(4, 0)), GateActions::default());
        assert_eq!(gate.write(&pcm(5, 1)), GateActions::default());
        assert!(!gate.is_started());
        let actions = gate.write(&pcm(4, 2));
        assert_eq!(actions.write, vec![pcm(4, 0), pcm(5, 1), pcm(4, 2)]);
        assert!(actions.start);
        assert!(gate.is_started());
        // Bypass after start, no second start.
        assert_eq!(gate.write(&pcm(8, 3)), GateActions { write: vec![pcm(8, 3)], start: false });
        assert_eq!(gate.finish(), GateActions::default());
    }

    #[test]
    fn gate_copies_input_short_stream_finish_and_empty_rules() {
        let source = pcm(16, 0);
        let mut buffer = source[..16].to_vec();
        let mut gate = PcmPlaybackGateState::new(10);
        assert_eq!(gate.write(&buffer[..4]), GateActions::default());
        buffer.fill(0); // upstream reuses the same buffer
        assert_eq!(gate.write(&source[4..8]), GateActions::default());
        let actions = gate.write(&source[8..12]);
        assert_eq!(actions.write.concat(), source[..12].to_vec());
        assert!(actions.start);

        let mut short = PcmPlaybackGateState::new(10);
        assert_eq!(short.write(&pcm(4, 0)), GateActions::default());
        let actions = short.finish();
        assert_eq!(actions.write, vec![pcm(4, 0)]);
        assert!(actions.start);
        assert_eq!(short.finish(), GateActions::default());

        let mut empty = PcmPlaybackGateState::new(10);
        assert_eq!(empty.finish(), GateActions::default());
        assert!(!empty.is_started());
        let mut zero = PcmPlaybackGateState::new(0);
        assert_eq!(zero.write(&[]), GateActions::default());
        assert_eq!(zero.finish(), GateActions::default());
        assert!(!zero.is_started());
        assert_eq!(
            zero.write(&pcm(4, 0)),
            GateActions { write: vec![pcm(4, 0)], start: true }
        );
    }
}
