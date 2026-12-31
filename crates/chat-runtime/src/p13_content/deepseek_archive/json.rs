//! Incremental JSON event parser for the DeepSeek import pipeline.
//!
//! DeepSeek conversations can be tens of megabytes (or more) and are imported
//! in two streaming passes. The host reads the UTF-8 JSON in bounded chunks and
//! calls [`Feed::feed`]; this parser turns the chunks into SAX-like callbacks
//! without ever buffering the whole document, the current top-level array, or
//! even a skipped field value. Plain string runs are passed through as `&str`
//! slices (zero copy); escapes and surrogate pairs are decoded incrementally
//! and may be split at any chunk boundary.
//!
//! It is deliberately a structural parser:
//! - callbacks receive decoded strings in chunks (`string_start` → zero or
//!   more `string_chunk` → `string_end`), so a handler can append huge fields
//!   directly and ignore fields it does not need with no allocation;
//! - numbers/literals are accumulated only for the current scalar token;
//! - malformed structure returns `Err`, callers treat it as a bad session/share
//!   payload.
//!
//! Kotlin's old `JsonStream` was pull-based and accepted a few lenient shapes
//! (trailing commas, unescaped control characters, any scalar token spelling).
//! The state machine matches those lenient behaviours where they matter and
//! rejects the same structural mistakes.

/// SAX-style sink. Implementations keep the schema state machine.
///
/// `key` is emitted before each object member's value. String values emit
/// `string_start`, chunks (possibly none for `""`), then `string_end`. Other
/// scalars arrive as complete events.
pub(crate) trait Sink {
    fn object_start(&mut self) -> Result<(), String>;
    fn object_end(&mut self) -> Result<(), String>;
    fn array_start(&mut self) -> Result<(), String>;
    fn array_end(&mut self) -> Result<(), String>;
    fn key(&mut self, key: &str) -> Result<(), String>;
    fn string_start(&mut self) -> Result<(), String>;
    fn string_chunk(&mut self, chunk: &str) -> Result<(), String>;
    fn string_end(&mut self) -> Result<(), String>;
    fn number(&mut self, raw: &str) -> Result<(), String>;
    fn bool_value(&mut self, value: bool) -> Result<(), String>;
    fn null_value(&mut self) -> Result<(), String>;
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Expect {
    Value,
    ArrayValueOrEnd,
    KeyOrEnd,
    Colon,
    CommaOrEnd,
    Done,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Container {
    Object,
    Array,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum TokenKind {
    Number,
    True,
    False,
    Null,
}

struct StringState {
    is_key: bool,
    escape: bool,
    /// `Some((digits_collected, value))` while reading the 4 hex digits of `\u`.
    unicode: Option<(u8, u32)>,
    pending_high: Option<u16>,
}

enum Mode {
    Normal,
    String(StringState),
    Token(TokenKind),
}

pub(crate) struct Feed {
    expect: Expect,
    stack: Vec<Container>,
    mode: Mode,
    key_buf: String,
    token: String,
    started: bool,
}

impl Feed {
    pub(crate) fn new() -> Self {
        Self {
            expect: Expect::Value,
            stack: Vec::new(),
            mode: Mode::Normal,
            key_buf: String::new(),
            token: String::new(),
            started: false,
        }
    }

    /// Feed one well-formed UTF-8 chunk (the host keeps surrogate pairs inside
    /// one chunk). Completed callbacks are delivered synchronously.
    pub(crate) fn feed(&mut self, chunk: &str, sink: &mut dyn Sink) -> Result<(), String> {
        let bytes = chunk.as_bytes();
        let mut i = 0usize;
        while i < bytes.len() {
            match self.mode {
                Mode::Normal => {
                    let b = bytes[i];
                    match self.expect {
                        Expect::Done => {
                            if is_ws(b) {
                                i += 1;
                            } else {
                                return Err(format!(
                                    "unexpected trailing character after JSON value: {:?}",
                                    b as char
                                ));
                            }
                        }
                        Expect::Colon => {
                            if is_ws(b) {
                                i += 1;
                            } else if b == b':' {
                                i += 1;
                                self.expect = Expect::Value;
                            } else {
                                return Err(format!("expected ':' but found {:?}", b as char));
                            }
                        }
                        Expect::KeyOrEnd => {
                            if is_ws(b) {
                                i += 1;
                            } else if b == b'}' {
                                sink.object_end()?;
                                self.pop(Container::Object)?;
                                self.after_container();
                                i += 1;
                            } else if b == b'"' {
                                self.key_buf.clear();
                                self.mode = Mode::String(StringState {
                                    is_key: true,
                                    escape: false,
                                    unicode: None,
                                    pending_high: None,
                                });
                                i += 1;
                            } else {
                                return Err(format!(
                                    "expected object key or '}}' but found {:?}",
                                    b as char
                                ));
                            }
                        }
                        Expect::ArrayValueOrEnd => {
                            if is_ws(b) {
                                i += 1;
                            } else if b == b']' {
                                sink.array_end()?;
                                self.pop(Container::Array)?;
                                self.after_container();
                                i += 1;
                            } else {
                                i = self.start_value(bytes, i, sink)?;
                            }
                        }
                        Expect::Value => {
                            if is_ws(b) {
                                i += 1;
                            } else {
                                i = self.start_value(bytes, i, sink)?;
                            }
                        }
                        Expect::CommaOrEnd => {
                            if is_ws(b) {
                                i += 1;
                            } else if b == b',' {
                                i += 1;
                                match self.stack.last() {
                                    Some(Container::Object) => self.expect = Expect::KeyOrEnd,
                                    Some(Container::Array) => {
                                        self.expect = Expect::ArrayValueOrEnd
                                    }
                                    None => return Err("',' outside container".into()),
                                }
                            } else if b == b'}' {
                                sink.object_end()?;
                                self.pop(Container::Object)?;
                                self.after_container();
                                i += 1;
                            } else if b == b']' {
                                sink.array_end()?;
                                self.pop(Container::Array)?;
                                self.after_container();
                                i += 1;
                            } else {
                                return Err(format!(
                                    "expected ',' or closing bracket but found {:?}",
                                    b as char
                                ));
                            }
                        }
                    }
                }
                Mode::String(_) => {
                    let mut state = match std::mem::replace(&mut self.mode, Mode::Normal) {
                        Mode::String(state) => state,
                        _ => unreachable!(),
                    };
                    let result = self.feed_string(&mut state, chunk, bytes, &mut i, sink);
                    match result {
                        Ok(true) => {}
                        Ok(false) => self.mode = Mode::String(state),
                        Err(error) => {
                            self.mode = Mode::String(state);
                            return Err(error);
                        }
                    }
                }
                Mode::Token(kind) => {
                    match self.feed_token(kind, bytes, &mut i, sink) {
                        Ok(true) => {}
                        Ok(false) => self.mode = Mode::Token(kind),
                        Err(error) => {
                            self.mode = Mode::Token(kind);
                            return Err(error);
                        }
                    }
                }
            }
        }
        Ok(())
    }

    /// Validate end of document / flush a token that ended at EOF.
    pub(crate) fn finish(&mut self, sink: &mut dyn Sink) -> Result<(), String> {
        match std::mem::replace(&mut self.mode, Mode::Normal) {
            Mode::Token(kind) => self.finish_token(kind, sink)?,
            Mode::String(_) => return Err("unterminated JSON string".into()),
            Mode::Normal => {}
        }
        if !self.started {
            return Err("empty JSON document".into());
        }
        if self.expect == Expect::Done && self.stack.is_empty() {
            Ok(())
        } else {
            Err("unexpected end of JSON document".into())
        }
    }

    fn pop(&mut self, expected: Container) -> Result<(), String> {
        match self.stack.pop() {
            Some(kind) if kind == expected => Ok(()),
            _ => Err("mismatched JSON container close".into()),
        }
    }

    fn after_container(&mut self) {
        self.expect = if self.stack.is_empty() {
            Expect::Done
        } else {
            Expect::CommaOrEnd
        };
    }

    fn after_value(&mut self) {
        self.expect = if self.stack.is_empty() {
            Expect::Done
        } else {
            Expect::CommaOrEnd
        };
    }

    fn start_value(
        &mut self,
        bytes: &[u8],
        i: usize,
        sink: &mut dyn Sink,
    ) -> Result<usize, String> {
        let b = bytes[i];
        self.started = true;
        match b {
            b'{' => {
                sink.object_start()?;
                self.stack.push(Container::Object);
                self.expect = Expect::KeyOrEnd;
                Ok(i + 1)
            }
            b'[' => {
                sink.array_start()?;
                self.stack.push(Container::Array);
                self.expect = Expect::ArrayValueOrEnd;
                Ok(i + 1)
            }
            b'"' => {
                sink.string_start()?;
                self.mode = Mode::String(StringState {
                    is_key: false,
                    escape: false,
                    unicode: None,
                    pending_high: None,
                });
                Ok(i + 1)
            }
            b't' | b'f' | b'n' | b'-' | b'0'..=b'9' => {
                let kind = match b {
                    b't' => TokenKind::True,
                    b'f' => TokenKind::False,
                    b'n' => TokenKind::Null,
                    _ => TokenKind::Number,
                };
                self.token.clear();
                self.token.push(b as char);
                self.mode = Mode::Token(kind);
                Ok(i + 1)
            }
            _ => Err(format!("unexpected character where value expected: {:?}", b as char)),
        }
    }

    /// Consume as much of a string as possible. Returns `Ok(true)` when the
    /// closing quote was reached (mode left `Normal`), `Ok(false)` at a chunk
    /// boundary.
    fn feed_string(
        &mut self,
        st: &mut StringState,
        chunk: &str,
        bytes: &[u8],
        i: &mut usize,
        sink: &mut dyn Sink,
    ) -> Result<bool, String> {
        while *i < bytes.len() {
            let b = bytes[*i];
            if let Some((digits, value)) = st.unicode {
                let digit = hex_value(b)
                    .ok_or_else(|| format!("invalid \\u hex digit: {:?}", b as char))?;
                let next_digits = digits + 1;
                let next_value = (value << 4) | digit;
                if next_digits == 4 {
                    st.unicode = None;
                    self.emit_code_unit(st, next_value as u16, sink)?;
                } else {
                    st.unicode = Some((next_digits, next_value));
                }
                *i += 1;
                continue;
            }
            if st.escape {
                st.escape = false;
                match b {
                    b'u' => {
                        st.unicode = Some((0, 0));
                    }
                    b'"' => self.emit_plain_char(st, '"', sink)?,
                    b'\\' => self.emit_plain_char(st, '\\', sink)?,
                    b'/' => self.emit_plain_char(st, '/', sink)?,
                    b'b' => self.emit_plain_char(st, '\u{0008}', sink)?,
                    b'f' => self.emit_plain_char(st, '\u{000C}', sink)?,
                    b'n' => self.emit_plain_char(st, '\n', sink)?,
                    b'r' => self.emit_plain_char(st, '\r', sink)?,
                    b't' => self.emit_plain_char(st, '\t', sink)?,
                    _ => return Err(format!("unsupported JSON escape: \\{:?}", b as char)),
                }
                *i += 1;
                continue;
            }
            match b {
                b'\\' => {
                    st.escape = true;
                    *i += 1;
                }
                b'"' => {
                    self.flush_pending_high(st, sink)?;
                    if st.is_key {
                        let key = std::mem::take(&mut self.key_buf);
                        sink.key(&key)?;
                        self.key_buf = key;
                        self.expect = Expect::Colon;
                    } else {
                        sink.string_end()?;
                        self.after_value();
                    }
                    *i += 1;
                    return Ok(true);
                }
                _ => {
                    let start = *i;
                    while *i < bytes.len() && bytes[*i] != b'"' && bytes[*i] != b'\\' {
                        *i += 1;
                    }
                    // The chunk is valid UTF-8 and the slice starts/ends on
                    // ASCII delimiters, so this slice is always on char bounds.
                    let span = &chunk[start..*i];
                    self.flush_pending_high(st, sink)?;
                    if st.is_key {
                        self.key_buf.push_str(span);
                    } else {
                        sink.string_chunk(span)?;
                    }
                }
            }
        }
        Ok(false)
    }

    fn flush_pending_high(
        &mut self,
        st: &mut StringState,
        sink: &mut dyn Sink,
    ) -> Result<(), String> {
        if st.pending_high.take().is_some() {
            self.emit_char(st, '\u{FFFD}', sink)?;
        }
        Ok(())
    }

    fn emit_plain_char(
        &mut self,
        st: &mut StringState,
        ch: char,
        sink: &mut dyn Sink,
    ) -> Result<(), String> {
        self.flush_pending_high(st, sink)?;
        self.emit_char(st, ch, sink)
    }

    fn emit_code_unit(
        &mut self,
        st: &mut StringState,
        unit: u16,
        sink: &mut dyn Sink,
    ) -> Result<(), String> {
        if (0xD800..=0xDBFF).contains(&unit) {
            if st.pending_high.replace(unit).is_some() {
                self.emit_char(st, '\u{FFFD}', sink)?;
            }
            return Ok(());
        }
        if (0xDC00..=0xDFFF).contains(&unit) {
            if let Some(high) = st.pending_high.take() {
                let code =
                    0x1_0000 + (((high as u32 - 0xD800) << 10) | (unit as u32 - 0xDC00));
                let ch = char::from_u32(code).unwrap_or('\u{FFFD}');
                self.emit_char(st, ch, sink)?;
            } else {
                self.emit_char(st, '\u{FFFD}', sink)?;
            }
            return Ok(());
        }
        self.flush_pending_high(st, sink)?;
        let ch = char::from_u32(unit as u32).unwrap_or('\u{FFFD}');
        self.emit_char(st, ch, sink)
    }

    fn emit_char(
        &mut self,
        st: &mut StringState,
        ch: char,
        sink: &mut dyn Sink,
    ) -> Result<(), String> {
        if st.is_key {
            self.key_buf.push(ch);
        } else {
            let mut buf = [0u8; 4];
            sink.string_chunk(ch.encode_utf8(&mut buf))?;
        }
        Ok(())
    }

    /// Accumulate a number/literal token until a structural delimiter. Returns
    /// `Ok(true)` when the token was finalized (delimiter not consumed),
    /// `Ok(false)` at a chunk boundary.
    fn feed_token(
        &mut self,
        kind: TokenKind,
        bytes: &[u8],
        i: &mut usize,
        sink: &mut dyn Sink,
    ) -> Result<bool, String> {
        while *i < bytes.len() {
            let b = bytes[*i];
            if is_token_delimiter(b) {
                self.finish_token(kind, sink)?;
                return Ok(true);
            }
            self.token.push(b as char);
            *i += 1;
        }
        Ok(false)
    }

    fn finish_token(&mut self, kind: TokenKind, sink: &mut dyn Sink) -> Result<(), String> {
        let raw = std::mem::take(&mut self.token);
        match kind {
            TokenKind::Number => {
                if raw.is_empty() {
                    return Err("empty number token".into());
                }
                sink.number(&raw)?;
            }
            TokenKind::True => {
                if raw != "true" {
                    return Err(format!("invalid JSON literal: {raw}"));
                }
                sink.bool_value(true)?;
            }
            TokenKind::False => {
                if raw != "false" {
                    return Err(format!("invalid JSON literal: {raw}"));
                }
                sink.bool_value(false)?;
            }
            TokenKind::Null => {
                if raw != "null" {
                    return Err(format!("invalid JSON literal: {raw}"));
                }
                sink.null_value()?;
            }
        }
        self.mode = Mode::Normal;
        self.after_value();
        Ok(())
    }
}

fn is_ws(b: u8) -> bool {
    matches!(b, b' ' | b'\n' | b'\r' | b'\t')
}

fn is_token_delimiter(b: u8) -> bool {
    is_ws(b) || matches!(b, b',' | b']' | b'}')
}

fn hex_value(b: u8) -> Option<u32> {
    match b {
        b'0'..=b'9' => Some((b - b'0') as u32),
        b'a'..=b'f' => Some((b - b'a' + 10) as u32),
        b'A'..=b'F' => Some((b - b'A' + 10) as u32),
        _ => None,
    }
}

#[cfg(test)]
#[path = "tests/json_tests.rs"]
mod tests;
