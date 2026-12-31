//! Export pass 1: header scalars + per-message skeleton + bounded request head.

use serde_json::{Map, Value};

use super::super::json::{Feed, Sink};
use super::super::plan::LightMessage;
use super::super::{push_limited_utf16, utf16_full, TITLE_CANDIDATE_CHARS};

const HEADER_FIELDS: [&str; 6] = [
    "id",
    "title",
    "pinned",
    "current_message_id",
    "inserted_at",
    "updated_at",
];

// ---------------------------------------------------------------------------
// Export pass 1: session scan
// ---------------------------------------------------------------------------

enum ScanFrame {
    Root { field: Option<String> },
    MessagesArray,
    Message { field: Option<String> },
    FragmentsArray,
    Fragment { field: Option<String> },
    Ignore,
}

enum ScanCapture {
    None,
    Header(String),
    MessageId,
    MessageParent,
    MessageRole,
    FragmentKind,
    FragmentContent,
}

#[derive(Default)]
struct FragmentScan {
    kind: Option<String>,
    content: String,
}

struct ScanSink {
    frames: Vec<ScanFrame>,
    root_seen: bool,
    finished: bool,
    header: Map<String, Value>,
    messages: Vec<LightMessage>,
    current_id_raw: Option<String>,
    current_parent_raw: Option<String>,
    current_role: Option<String>,
    current_head: Option<String>,
    fragment: Option<FragmentScan>,
    capture: ScanCapture,
    capture_buf: String,
}

impl ScanSink {
    fn new() -> Self {
        Self {
            frames: Vec::new(),
            root_seen: false,
            finished: false,
            header: Map::new(),
            messages: Vec::new(),
            current_id_raw: None,
            current_parent_raw: None,
            current_role: None,
            current_head: None,
            fragment: None,
            capture: ScanCapture::None,
            capture_buf: String::new(),
        }
    }

    fn begin_string_capture(&mut self) -> Result<(), String> {
        self.capture_buf.clear();
        self.capture = match self.frames.last() {
            Some(ScanFrame::Root { field: Some(name) }) if HEADER_FIELDS.contains(&name.as_str()) => {
                ScanCapture::Header(name.clone())
            }
            Some(ScanFrame::Message { field: Some(name) }) => match name.as_str() {
                "id" => ScanCapture::MessageId,
                "parent_id" => ScanCapture::MessageParent,
                "role" => ScanCapture::MessageRole,
                _ => ScanCapture::None,
            },
            Some(ScanFrame::Fragment { field: Some(name) }) => match name.as_str() {
                "type" => ScanCapture::FragmentKind,
                "content" => ScanCapture::FragmentContent,
                _ => ScanCapture::None,
            },
            _ => ScanCapture::None,
        };
        Ok(())
    }

    fn finish_string_capture(&mut self) -> Result<(), String> {
        let capture = std::mem::replace(&mut self.capture, ScanCapture::None);
        let text = std::mem::take(&mut self.capture_buf);
        match capture {
            ScanCapture::None => {}
            ScanCapture::Header(name) => {
                self.header.insert(name, Value::String(text));
            }
            ScanCapture::MessageId => self.current_id_raw = Some(text),
            ScanCapture::MessageParent => self.current_parent_raw = Some(text),
            ScanCapture::MessageRole => self.current_role = Some(text),
            ScanCapture::FragmentKind => {
                if let Some(fragment) = self.fragment.as_mut() {
                    fragment.kind = Some(text);
                }
            }
            ScanCapture::FragmentContent => {
                if let Some(fragment) = self.fragment.as_mut() {
                    fragment.content = text;
                }
            }
        }
        Ok(())
    }

    fn scalar_as_text(&mut self, raw: Option<String>) {
        let Some(raw) = raw else {
            return;
        };
        match self.frames.last() {
            Some(ScanFrame::Root { field: Some(name) })
                if HEADER_FIELDS.contains(&name.as_str()) =>
            {
                let value = serde_json::from_str::<Value>(&raw).unwrap_or(Value::Null);
                self.header.insert(name.clone(), value);
            }
            Some(ScanFrame::Message { field: Some(name) }) => match name.as_str() {
                "id" => self.current_id_raw = Some(raw),
                "parent_id" => self.current_parent_raw = Some(raw),
                "role" => self.current_role = Some(raw),
                _ => {}
            },
            Some(ScanFrame::Fragment { field: Some(name) }) => match name.as_str() {
                "type" => {
                    if let Some(fragment) = self.fragment.as_mut() {
                        fragment.kind = Some(raw);
                    }
                }
                "content" => {
                    if let Some(fragment) = self.fragment.as_mut() {
                        fragment.content = raw;
                    }
                }
                _ => {}
            },
            _ => {}
        }
    }

    fn null_scalar(&mut self) {
        match self.frames.last() {
            Some(ScanFrame::Root { field: Some(name) })
                if HEADER_FIELDS.contains(&name.as_str()) =>
            {
                self.header.insert(name.clone(), Value::Null);
            }
            Some(ScanFrame::Message { field: Some(name) }) => match name.as_str() {
                "id" => self.current_id_raw = None,
                "parent_id" => self.current_parent_raw = None,
                "role" => self.current_role = None,
                _ => {}
            },
            Some(ScanFrame::Fragment { field: Some(name) }) => match name.as_str() {
                "type" => {
                    if let Some(fragment) = self.fragment.as_mut() {
                        fragment.kind = None;
                    }
                }
                "content" => {
                    if let Some(fragment) = self.fragment.as_mut() {
                        fragment.content.clear();
                    }
                }
                _ => {}
            },
            _ => {}
        }
    }

    fn finish_message(&mut self) -> Result<(), String> {
        let id_text = self
            .current_id_raw
            .take()
            .ok_or_else(|| "Message has no supported numeric id".to_string())?;
        let id = id_text
            .parse::<i64>()
            .map_err(|_| "Message has no supported numeric id".to_string())?;
        let parent_id = self
            .current_parent_raw
            .take()
            .and_then(|raw| raw.parse::<i64>().ok());
        let role = self.current_role.take();
        let request_head = self.current_head.take();
        self.messages.push(LightMessage {
            id,
            parent_id,
            role,
            request_head,
        });
        Ok(())
    }

    fn output(&mut self) -> Result<String, String> {
        if self.finished {
            return Err("scanner already finished".into());
        }
        self.finished = true;
        if !self.root_seen {
            return Err("session JSON must be an object".into());
        }
        serde_json::to_string(&serde_json::json!({
            "header": Value::Object(std::mem::take(&mut self.header)),
            "messages": std::mem::take(&mut self.messages),
        }))
        .map_err(|error| error.to_string())
    }
}

impl Sink for ScanSink {
    fn object_start(&mut self) -> Result<(), String> {
        if self.frames.is_empty() {
            self.frames.push(ScanFrame::Root { field: None });
            self.root_seen = true;
            return Ok(());
        }
        let next = match self.frames.last() {
            None => return Err("session JSON must be an object".into()),
            Some(ScanFrame::Root { field: Some(name) }) => match name.as_str() {
                "messages" => return Err("messages must be an array".into()),
                _ => ScanFrame::Ignore,
            },
            Some(ScanFrame::Message { field: Some(name) }) => match name.as_str() {
                "fragments" => return Err("fragments must be an array".into()),
                _ => ScanFrame::Ignore,
            },
            Some(ScanFrame::MessagesArray) => {
                self.current_id_raw = None;
                self.current_parent_raw = None;
                self.current_role = None;
                self.current_head = None;
                ScanFrame::Message { field: None }
            }
            Some(ScanFrame::FragmentsArray) => {
                self.fragment = Some(FragmentScan::default());
                ScanFrame::Fragment { field: None }
            }
            Some(ScanFrame::Root { field: None })
            | Some(ScanFrame::Message { field: None })
            | Some(ScanFrame::Fragment { field: None })
            | Some(ScanFrame::Fragment { field: Some(_) }) => ScanFrame::Ignore,
            Some(ScanFrame::Ignore) => ScanFrame::Ignore,
        };
        self.frames.push(next);
        Ok(())
    }

    fn object_end(&mut self) -> Result<(), String> {
        let frame = self
            .frames
            .pop()
            .ok_or_else(|| "unbalanced object end".to_string())?;
        match frame {
            ScanFrame::Message { .. } => self.finish_message()?,
            ScanFrame::Fragment { .. } => {
                let fragment = self.fragment.take().unwrap_or_default();
                if fragment.kind.as_deref() == Some("REQUEST")
                    && !fragment.content.trim().is_empty()
                    && self.current_head.is_none()
                {
                    self.current_head = Some(fragment.content);
                }
            }
            ScanFrame::Root { .. } | ScanFrame::Ignore => {}
            ScanFrame::MessagesArray | ScanFrame::FragmentsArray => {
                return Err("unbalanced object end in scan".into());
            }
        }
        Ok(())
    }

    fn array_start(&mut self) -> Result<(), String> {
        let next = match self.frames.last() {
            Some(ScanFrame::Root { field: Some(name) }) if name == "messages" => {
                ScanFrame::MessagesArray
            }
            Some(ScanFrame::Message { field: Some(name) }) if name == "fragments" => {
                ScanFrame::FragmentsArray
            }
            Some(ScanFrame::Root { .. }) => ScanFrame::Ignore,
            Some(ScanFrame::Message { .. }) => ScanFrame::Ignore,
            Some(ScanFrame::Fragment { .. }) => ScanFrame::Ignore,
            Some(ScanFrame::Ignore) => ScanFrame::Ignore,
            Some(ScanFrame::MessagesArray) | Some(ScanFrame::FragmentsArray) => {
                return Err("expected a message/fragment object in array".into());
            }
            None => return Err("session JSON must be an object".into()),
        };
        self.frames.push(next);
        Ok(())
    }

    fn array_end(&mut self) -> Result<(), String> {
        match self.frames.pop() {
            Some(ScanFrame::MessagesArray) | Some(ScanFrame::FragmentsArray) | Some(ScanFrame::Ignore) => {
                Ok(())
            }
            _ => Err("unbalanced array end in scan".into()),
        }
    }

    fn key(&mut self, key: &str) -> Result<(), String> {
        match self.frames.last_mut() {
            Some(ScanFrame::Root { field })
            | Some(ScanFrame::Message { field })
            | Some(ScanFrame::Fragment { field }) => {
                *field = Some(key.to_string());
                Ok(())
            }
            Some(ScanFrame::Ignore) => Ok(()),
            _ => Err("object key outside object".into()),
        }
    }

    fn string_start(&mut self) -> Result<(), String> {
        match self.frames.last() {
            None | Some(ScanFrame::MessagesArray) | Some(ScanFrame::FragmentsArray) => {
                return Err("expected object where string element appeared".into());
            }
            Some(ScanFrame::Root { field: Some(name) }) if name == "messages" => {
                return Err("messages must be an array".into());
            }
            Some(ScanFrame::Message { field: Some(name) }) if name == "fragments" => {
                return Err("fragments must be an array".into());
            }
            _ => {}
        }
        self.begin_string_capture()
    }

    fn string_chunk(&mut self, chunk: &str) -> Result<(), String> {
        match self.capture {
            ScanCapture::Header(_)
            | ScanCapture::MessageId
            | ScanCapture::MessageParent
            | ScanCapture::MessageRole
            | ScanCapture::FragmentKind => self.capture_buf.push_str(chunk),
            ScanCapture::FragmentContent => {
                if !utf16_full(&self.capture_buf, TITLE_CANDIDATE_CHARS) {
                    push_limited_utf16(&mut self.capture_buf, chunk, TITLE_CANDIDATE_CHARS);
                }
            }
            ScanCapture::None => {}
        }
        Ok(())
    }

    fn string_end(&mut self) -> Result<(), String> {
        self.finish_string_capture()
    }

    fn number(&mut self, raw: &str) -> Result<(), String> {
        self.scalar_guard()?;
        self.scalar_as_text(Some(raw.to_string()));
        Ok(())
    }

    fn bool_value(&mut self, value: bool) -> Result<(), String> {
        self.scalar_guard()?;
        self.scalar_as_text(Some(if value { "true" } else { "false" }.to_string()));
        Ok(())
    }

    fn null_value(&mut self) -> Result<(), String> {
        // `messages`/`fragments` accept null as "absent"; other fields treat
        // null as a missing scalar.
        if let Some(ScanFrame::Root { field: Some(name) }) = self.frames.last() {
            if name == "messages" {
                return Ok(());
            }
        }
        if let Some(ScanFrame::Message { field: Some(name) }) = self.frames.last() {
            if name == "fragments" {
                return Ok(());
            }
        }
        self.scalar_guard()?;
        self.null_scalar();
        Ok(())
    }
}

impl ScanSink {
    fn scalar_guard(&mut self) -> Result<(), String> {
        match self.frames.last() {
            None | Some(ScanFrame::MessagesArray) | Some(ScanFrame::FragmentsArray) => {
                Err("expected object where scalar element appeared".into())
            }
            Some(ScanFrame::Root { field: Some(name) }) if name == "messages" => {
                Err("messages must be an array".into())
            }
            Some(ScanFrame::Message { field: Some(name) }) if name == "fragments" => {
                Err("fragments must be an array".into())
            }
            _ => Ok(()),
        }
    }
}

pub struct SessionScanner {
    feed: Feed,
    sink: ScanSink,
}

impl SessionScanner {
    pub fn new() -> Self {
        Self {
            feed: Feed::new(),
            sink: ScanSink::new(),
        }
    }

    pub fn feed(&mut self, chunk: &str) -> Result<(), String> {
        self.feed.feed(chunk, &mut self.sink)
    }

    /// Finish pass 1 and return the scan JSON:
    /// `{header:{...raw scalars...}, messages:[{id,parentId,role,requestHead}]}`.
    pub fn finish(&mut self) -> Result<String, String> {
        self.feed.finish(&mut self.sink)?;
        self.sink.output()
    }
}
