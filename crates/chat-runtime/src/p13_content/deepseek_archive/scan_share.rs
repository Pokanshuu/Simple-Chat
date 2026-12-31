//! Public share preview scanner: envelope validation + lightweight scan + plan.

use super::super::json::{Feed, Sink};
use super::super::plan::{plan_from_share, LightMessage};
use super::super::share::{excerpt_of, first_user_prompt, resolve_share_title, ShareError};
use super::super::{push_limited_utf16, utf16_full, SHARE_TITLE_CHARS};

// ---------------------------------------------------------------------------
// Share preview scanner
// ---------------------------------------------------------------------------

enum ShareFrame {
    Root { field: Option<String> },
    Data { field: Option<String> },
    BizData { field: Option<String> },
    MessagesArray,
    Message { field: Option<String> },
    FragmentsArray,
    Fragment { field: Option<String> },
    FilesArray,
    Ignore,
}

enum ShareCapture {
    None,
    Code(bool), // true = biz_code
    Title,
    MessageNumber,
    MessageParent,
    MessageRole,
    MessageContent,
    FragmentKind,
    FragmentContent,
}

#[derive(Default)]
struct FragmentLight {
    kind: Option<String>,
    content: Option<String>,
    files: usize,
}

#[derive(Default)]
struct MessageLightState {
    number: Option<i64>,
    parent: Option<i64>,
    role: Option<String>,
    request: Option<String>,
    files: usize,
}

struct ShareSink {
    frames: Vec<ShareFrame>,
    root_seen: bool,
    finished: bool,
    unavailable: bool,
    title: Option<String>,
    messages: Vec<LightMessage>,
    attachments: usize,
    message: MessageLightState,
    fragment: FragmentLight,
    capture: ShareCapture,
    capture_buf: String,
}

impl ShareSink {
    fn new() -> Self {
        Self {
            frames: Vec::new(),
            root_seen: false,
            finished: false,
            unavailable: false,
            title: None,
            messages: Vec::new(),
            attachments: 0,
            message: MessageLightState::default(),
            fragment: FragmentLight::default(),
            capture: ShareCapture::None,
            capture_buf: String::new(),
        }
    }

    fn set_field(&mut self, key: &str) {
        match self.frames.last_mut() {
            Some(ShareFrame::Root { field })
            | Some(ShareFrame::Data { field })
            | Some(ShareFrame::BizData { field })
            | Some(ShareFrame::Message { field })
            | Some(ShareFrame::Fragment { field }) => *field = Some(key.to_string()),
            _ => {}
        }
    }

    fn validate_code(&mut self, raw: Option<String>, biz: bool) {
        if raw.and_then(|text| text.parse::<i64>().ok()) != Some(0) {
            self.unavailable = true;
        }
        let _ = biz;
    }

    fn begin_string_capture(&mut self) {
        self.capture_buf.clear();
        self.capture = match self.frames.last() {
            Some(ShareFrame::Root { field: Some(name) }) if name == "code" => ShareCapture::Code(false),
            Some(ShareFrame::Data { field: Some(name) }) if name == "biz_code" => ShareCapture::Code(true),
            Some(ShareFrame::BizData { field: Some(name) }) if name == "title" => ShareCapture::Title,
            Some(ShareFrame::Message { field: Some(name) }) => match name.as_str() {
                "message_id" | "id" => ShareCapture::MessageNumber,
                "parent_id" => ShareCapture::MessageParent,
                "role" => ShareCapture::MessageRole,
                "content" => ShareCapture::MessageContent,
                _ => ShareCapture::None,
            },
            Some(ShareFrame::Fragment { field: Some(name) }) => match name.as_str() {
                "type" => ShareCapture::FragmentKind,
                "content" => ShareCapture::FragmentContent,
                _ => ShareCapture::None,
            },
            _ => ShareCapture::None,
        };
    }

    fn finish_string_capture(&mut self) {
        let capture = std::mem::replace(&mut self.capture, ShareCapture::None);
        let text = std::mem::take(&mut self.capture_buf);
        match capture {
            ShareCapture::None => {}
            ShareCapture::Code(biz) => self.validate_code(Some(text), biz),
            ShareCapture::Title => self.title = Some(text),
            ShareCapture::MessageNumber => self.message.number = text.parse::<i64>().ok(),
            ShareCapture::MessageParent => self.message.parent = text.parse::<i64>().ok(),
            ShareCapture::MessageRole => self.message.role = Some(text),
            ShareCapture::MessageContent => self.message.request = Some(text),
            ShareCapture::FragmentKind => self.fragment.kind = Some(text),
            ShareCapture::FragmentContent => self.fragment.content = Some(text),
        }
    }

    fn scalar_text(&mut self, raw: Option<String>) {
        let raw = match raw {
            Some(raw) => raw,
            None => {
                self.null_scalar();
                return;
            }
        };
        match self.frames.last() {
            Some(ShareFrame::Root { field: Some(name) }) if name == "code" => {
                self.validate_code(Some(raw), false)
            }
            Some(ShareFrame::Data { field: Some(name) }) if name == "biz_code" => {
                self.validate_code(Some(raw), true)
            }
            Some(ShareFrame::BizData { field: Some(name) }) if name == "title" => {
                self.title = Some(raw)
            }
            Some(ShareFrame::Message { field: Some(name) }) => match name.as_str() {
                "message_id" | "id" => self.message.number = raw.parse::<i64>().ok(),
                "parent_id" => self.message.parent = raw.parse::<i64>().ok(),
                "role" => self.message.role = Some(raw),
                "content" => self.message.request = Some(raw),
                _ => {}
            },
            Some(ShareFrame::Fragment { field: Some(name) }) => match name.as_str() {
                "type" => self.fragment.kind = Some(raw),
                "content" => self.fragment.content = Some(raw),
                _ => {}
            },
            _ => {}
        }
    }

    fn null_scalar(&mut self) {
        match self.frames.last() {
            Some(ShareFrame::Root { field: Some(name) }) if name == "code" => {
                self.validate_code(None, false)
            }
            Some(ShareFrame::Data { field: Some(name) }) if name == "biz_code" => {
                self.validate_code(None, true)
            }
            Some(ShareFrame::BizData { field: Some(name) }) if name == "title" => {
                self.title = Some(String::new())
            }
            Some(ShareFrame::Message { field: Some(name) }) => match name.as_str() {
                "message_id" | "id" => self.message.number = None,
                "parent_id" => self.message.parent = None,
                "role" => self.message.role = None,
                "content" => self.message.request = None,
                _ => {}
            },
            Some(ShareFrame::Fragment { field: Some(name) }) => match name.as_str() {
                "type" => self.fragment.kind = None,
                "content" => self.fragment.content = None,
                _ => {}
            },
            _ => {}
        }
    }

    fn finish_message(&mut self) {
        let files = self.message.files;
        self.attachments += files;
        if let Some(id) = self.message.number {
            self.messages.push(LightMessage {
                id,
                parent_id: self.message.parent,
                role: self.message.role.as_deref().map(str::to_uppercase),
                request_head: self.message.request.take(),
            });
        }
        self.message = MessageLightState::default();
    }

    fn finish_fragment(&mut self) {
        self.message.files += self.fragment.files;
        if self.fragment.kind.as_deref() == Some("REQUEST")
            && self
                .message
                .request
                .as_deref()
                .is_none_or(|request| request.trim().is_empty())
        {
            self.message.request = self.fragment.content.take();
        }
        self.fragment = FragmentLight::default();
    }

    fn output(&mut self, share_id: &str, fallback_title: &str, now: i64) -> Result<String, ShareError> {
        if self.finished {
            return Err(ShareError::Parse("scanner already finished".into()));
        }
        self.finished = true;
        if self.unavailable {
            return Err(ShareError::Unavailable);
        }
        if self.messages.is_empty() {
            return Err(ShareError::NoText);
        }
        let first_prompt = first_user_prompt(
            &self
                .messages
                .iter()
                .map(|message| (message.role.clone(), message.request_head.clone()))
                .collect::<Vec<_>>(),
        );
        let mut excerpt = String::new();
        for message in &self.messages {
            if excerpt.is_empty() {
                excerpt = excerpt_of(message.request_head.as_deref());
            }
        }
        let title = resolve_share_title(self.title.as_deref(), &first_prompt, fallback_title);
        let plan = plan_from_share(&self.messages, share_id, &title, fallback_title, now)
            .ok_or_else(|| ShareError::Parse("invalid share tree".into()))?;
        let output = serde_json::json!({
            "title": title,
            "messages": self.messages.len(),
            "attachments": self.attachments,
            "excerpt": excerpt,
            "plan": plan,
        });
        serde_json::to_string(&output).map_err(|error| ShareError::Parse(error.to_string()))
    }
}

impl Sink for ShareSink {
    fn object_start(&mut self) -> Result<(), String> {
        if self.frames.is_empty() {
            self.frames.push(ShareFrame::Root { field: None });
            self.root_seen = true;
            return Ok(());
        }
        let next = match self.frames.last() {
            None => return Err("share JSON must be an object".into()),
            Some(ShareFrame::Root { field: Some(name) }) if name == "data" => {
                ShareFrame::Data { field: None }
            }
            Some(ShareFrame::Root { field: Some(name) }) if name == "messages" => {
                return Err("messages must be an array".into());
            }
            Some(ShareFrame::Data { field: Some(name) }) if name == "biz_data" => {
                ShareFrame::BizData { field: None }
            }
            Some(ShareFrame::Data { field: Some(name) }) if name == "messages" => {
                return Err("messages must be an array".into());
            }
            Some(ShareFrame::BizData { field: Some(name) }) if name == "messages" => {
                return Err("messages must be an array".into());
            }
            Some(ShareFrame::Fragment { field: Some(name) }) if name == "files" => {
                return Err("files must be an array".into());
            }
            Some(ShareFrame::MessagesArray) => {
                self.message = MessageLightState::default();
                ShareFrame::Message { field: None }
            }
            Some(ShareFrame::FragmentsArray) => {
                self.fragment = FragmentLight::default();
                ShareFrame::Fragment { field: None }
            }
            Some(ShareFrame::Root { field: None })
            | Some(ShareFrame::Data { field: None })
            | Some(ShareFrame::BizData { field: None })
            | Some(ShareFrame::Message { field: None })
            | Some(ShareFrame::Fragment { field: None }) => ShareFrame::Ignore,
            Some(ShareFrame::Ignore) => ShareFrame::Ignore,
            Some(ShareFrame::Root { .. })
            | Some(ShareFrame::Data { .. })
            | Some(ShareFrame::BizData { .. })
            | Some(ShareFrame::Message { .. })
            | Some(ShareFrame::Fragment { .. }) => ShareFrame::Ignore,
            Some(ShareFrame::FilesArray) => {
                self.files_element();
                ShareFrame::Ignore
            }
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
            ShareFrame::Message { .. } => self.finish_message(),
            ShareFrame::Fragment { .. } => self.finish_fragment(),
            ShareFrame::Root { .. }
            | ShareFrame::Data { .. }
            | ShareFrame::BizData { .. }
            | ShareFrame::Ignore => {}
            ShareFrame::MessagesArray
            | ShareFrame::FragmentsArray
            | ShareFrame::FilesArray => return Err("unbalanced object end in share scan".into()),
        }
        Ok(())
    }

    fn array_start(&mut self) -> Result<(), String> {
        let next = match self.frames.last() {
            Some(ShareFrame::BizData { field: Some(name) }) if name == "messages" => {
                ShareFrame::MessagesArray
            }
            Some(ShareFrame::Root { field: Some(name) }) if name == "data" => {
                return Err("data must be an object".into());
            }
            Some(ShareFrame::Data { field: Some(name) }) if name == "biz_data" => {
                return Err("biz_data must be an object".into());
            }
            Some(ShareFrame::Message { field: Some(name) }) if name == "fragments" => {
                ShareFrame::FragmentsArray
            }
            Some(ShareFrame::Fragment { field: Some(name) }) if name == "files" => {
                ShareFrame::FilesArray
            }
            Some(ShareFrame::Root { .. })
            | Some(ShareFrame::Data { .. })
            | Some(ShareFrame::BizData { .. })
            | Some(ShareFrame::Message { .. })
            | Some(ShareFrame::Fragment { .. })
            | Some(ShareFrame::Ignore) => ShareFrame::Ignore,
            Some(ShareFrame::MessagesArray) | Some(ShareFrame::FragmentsArray) => {
                return Err("expected message/fragment object in array".into());
            }
            Some(ShareFrame::FilesArray) => {
                self.files_element();
                ShareFrame::Ignore
            }
            None => return Err("share JSON must be an object".into()),
        };
        self.frames.push(next);
        Ok(())
    }

    fn array_end(&mut self) -> Result<(), String> {
        match self.frames.pop() {
            Some(ShareFrame::MessagesArray)
            | Some(ShareFrame::FragmentsArray)
            | Some(ShareFrame::FilesArray)
            | Some(ShareFrame::Ignore) => Ok(()),
            _ => Err("unbalanced array end in share scan".into()),
        }
    }

    fn key(&mut self, key: &str) -> Result<(), String> {
        match self.frames.last() {
            Some(ShareFrame::Root { .. })
            | Some(ShareFrame::Data { .. })
            | Some(ShareFrame::BizData { .. })
            | Some(ShareFrame::Message { .. })
            | Some(ShareFrame::Fragment { .. })
            | Some(ShareFrame::Ignore) => {
                self.set_field(key);
                Ok(())
            }
            _ => Err("object key outside object".into()),
        }
    }

    fn string_start(&mut self) -> Result<(), String> {
        match self.frames.last() {
            None | Some(ShareFrame::MessagesArray) | Some(ShareFrame::FragmentsArray) => {
                return Err("expected object where string element appeared".into());
            }
            Some(ShareFrame::Root { field: Some(name) }) if name == "data" => {
                return Err("data must be an object".into());
            }
            Some(ShareFrame::Data { field: Some(name) }) if name == "biz_data" => {
                return Err("biz_data must be an object".into());
            }
            Some(ShareFrame::BizData { field: Some(name) }) if name == "messages" => {
                return Err("messages must be an array".into());
            }
            Some(ShareFrame::Message { field: Some(name) }) if name == "fragments" => {
                return Err("fragments must be an array".into());
            }
            Some(ShareFrame::Fragment { field: Some(name) }) if name == "files" => {
                return Err("files must be an array".into());
            }
            Some(ShareFrame::FilesArray) => {
                self.files_element();
                return Ok(());
            }
            _ => {}
        }
        self.begin_string_capture();
        Ok(())
    }

    fn string_chunk(&mut self, chunk: &str) -> Result<(), String> {
        match self.capture {
            ShareCapture::Title
            | ShareCapture::MessageRole
            | ShareCapture::FragmentKind => self.capture_buf.push_str(chunk),
            ShareCapture::Code(_)
            | ShareCapture::MessageNumber
            | ShareCapture::MessageParent => {
                if self.capture_buf.len() < 32 {
                    let mut out = std::mem::take(&mut self.capture_buf);
                    push_limited_utf16(&mut out, chunk, 32);
                    self.capture_buf = out;
                }
            }
            ShareCapture::MessageContent | ShareCapture::FragmentContent => {
                if !utf16_full(&self.capture_buf, SHARE_TITLE_CHARS) {
                    push_limited_utf16(&mut self.capture_buf, chunk, SHARE_TITLE_CHARS);
                }
            }
            ShareCapture::None => {}
        }
        Ok(())
    }

    fn string_end(&mut self) -> Result<(), String> {
        self.finish_string_capture();
        Ok(())
    }

    fn number(&mut self, raw: &str) -> Result<(), String> {
        self.scalar_guard()?;
        self.scalar_text(Some(raw.to_string()));
        Ok(())
    }

    fn bool_value(&mut self, value: bool) -> Result<(), String> {
        self.scalar_guard()?;
        self.scalar_text(Some(if value { "true" } else { "false" }.to_string()));
        Ok(())
    }

    fn null_value(&mut self) -> Result<(), String> {
        // `fragments`/`files` treat JSON null as absent; `messages` requires an
        // array (Kotlin `beginArray` throws on null), matching the old walker.
        if let Some(ShareFrame::Message { field: Some(name) }) = self.frames.last() {
            if name == "fragments" {
                return Ok(());
            }
        }
        if let Some(ShareFrame::Fragment { field: Some(name) }) = self.frames.last() {
            if name == "files" {
                return Ok(());
            }
        }
        self.scalar_guard()?;
        self.scalar_text(None);
        Ok(())
    }
}

impl ShareSink {
    fn files_element(&mut self) {
        let Some(ShareFrame::FilesArray) = self.frames.last() else {
            return;
        };
        // `files` lives inside the fragment frame; the count belongs to the
        // current fragment (added to the message when the fragment ends).
        self.fragment.files += 1;
    }

    fn scalar_guard(&mut self) -> Result<(), String> {
        match self.frames.last() {
            None | Some(ShareFrame::MessagesArray) | Some(ShareFrame::FragmentsArray) => {
                Err("expected object where scalar element appeared".into())
            }
            Some(ShareFrame::Root { field: Some(name) }) if name == "data" => {
                Err("data must be an object".into())
            }
            Some(ShareFrame::Data { field: Some(name) }) if name == "biz_data" => {
                Err("biz_data must be an object".into())
            }
            Some(ShareFrame::BizData { field: Some(name) }) if name == "messages" => {
                Err("messages must be an array".into())
            }
            Some(ShareFrame::Message { field: Some(name) }) if name == "fragments" => {
                Err("fragments must be an array".into())
            }
            Some(ShareFrame::Fragment { field: Some(name) }) if name == "files" => {
                Err("files must be an array".into())
            }
            Some(ShareFrame::FilesArray) => {
                self.files_element();
                Ok(())
            }
            _ => Ok(()),
        }
    }
}

pub struct ShareScanner {
    feed: Feed,
    sink: ShareSink,
}

impl ShareScanner {
    pub fn new() -> Self {
        Self {
            feed: Feed::new(),
            sink: ShareSink::new(),
        }
    }

    pub fn feed(&mut self, chunk: &str) -> Result<(), String> {
        self.feed.feed(chunk, &mut self.sink)
    }

    /// Finish the preview scan. Request/response shape matches the old
    /// `DeepSeekShare.preview` + tree plan; caller supplies the share id,
    /// localized fallback title and clock.
    pub fn finish(
        &mut self,
        share_id: &str,
        fallback_title: &str,
        now: i64,
    ) -> Result<String, ShareError> {
        self.feed
            .finish(&mut self.sink)
            .map_err(ShareError::Parse)?;
        self.sink.output(share_id, fallback_title, now)
    }
}
