//! Event-driven schema state machine for one DeepSeek message.

use std::collections::{HashMap, HashSet};

use serde_json::Value;

use super::super::{push_limited_utf16, utf16_full};
use super::model::*;

#[derive(Debug)]
pub(super) enum Frame {
    Root { field: Option<String> },
    ShareData { field: Option<String> },
    ShareBizData { field: Option<String> },
    MessagesArray,
    Message { field: Option<String> },
    FragmentsArray,
    Fragment { field: Option<String> },
    FilesArray,
    FileObject { field: Option<String> },
    QueriesArray,
    ResultsArray,
    SourceObject { field: Option<String>, source: ArchiveSource },
    ReferencesArray { refs: Vec<Vec<ArchiveSource>> },
    ReferenceObject { field: Option<String>, urls: Vec<ArchiveSource> },
    UrlsArray,
    NestedResult { field: Option<String> },
    Ignore,
}

#[derive(Debug)]
pub(super) enum Capture {
    None,
    MessageId,
    MessageParent,
    MessageRole,
    MessageStatus,
    MessageInsertedAt,
    MessageContent,
    FragmentKind,
    FragmentContent,
    FragmentElapsed,
    FragmentStatus,
    FragmentUrl,
    FragmentTitle,
    FragmentPublishedAt,
    FragmentSnippet,
    FragmentSiteName,
    FragmentPattern,
    FileIsImage,
    FilePath,
    FileName,
    QueryString,
    SourceUrl,
    SourceTitle,
    SourceSnippet,
    SourceSiteName,
    SourceSiteIcon,
    SourcePublishedAt,
    SourceSignature,
    NestedUrl,
    NestedTitle,
    NestedSnippet,
    NestedSiteName,
    NestedPublishedAt,
    UrlString,
    Code,
    BizCode,
}

impl Capture {
    pub(super) fn limited(&self) -> Option<usize> {
        match self {
            Capture::MessageId
            | Capture::MessageParent
            | Capture::FragmentElapsed
            | Capture::Code
            | Capture::BizCode => Some(32),
            Capture::FileIsImage => Some(16),
            _ => None,
        }
    }
}

struct FileState {
    is_image: bool,
    path: Option<String>,
    name: Option<String>,
}

pub(super) struct MessageSink {
    pub(super) mode_share: bool,
    pub(super) plan_kept: HashMap<i64, Option<i64>>,
    pub(super) plan_variants: HashMap<i64, usize>,
    pub(super) plan_active: HashSet<i64>,
    pub(super) plan_created_at: i64,
    pub(super) session_id: String,
    pub(super) frames: Vec<Frame>,
    pub(super) root_seen: bool,
    pub(super) finished: bool,
    pub(super) unavailable: bool,
    pub(super) message: MessageBuilder,
    pub(super) fragment: FragmentBuilder,
    pub(super) file: FileState,
    pub(super) capture: Capture,
    pub(super) capture_buf: String,
    pub(super) outbox: Vec<Value>,
}

impl MessageSink {
    pub(super) fn new(mode_share: bool, plan: ReaderPlan, session_id: &str) -> Self {
        let mut kept = HashMap::new();
        for entry in plan.kept {
            kept.insert(entry.id, entry.parent_id);
        }
        let variants = plan
            .variant_index
            .into_iter()
            .map(|entry| (entry.id, entry.variant_index))
            .collect();
        Self {
            mode_share,
            plan_kept: kept,
            plan_variants: variants,
            plan_active: plan.active.into_iter().collect(),
            plan_created_at: plan.created_at,
            session_id: session_id.to_string(),
            frames: Vec::new(),
            root_seen: false,
            finished: false,
            unavailable: false,
            message: MessageBuilder::default(),
            fragment: FragmentBuilder::default(),
            file: FileState {
                is_image: false,
                path: None,
                name: None,
            },
            capture: Capture::None,
            capture_buf: String::new(),
            outbox: Vec::new(),
        }
    }

    pub(super) fn top_field(&self) -> Option<&str> {
        match self.frames.last() {
            Some(Frame::Root { field })
            | Some(Frame::ShareData { field })
            | Some(Frame::ShareBizData { field })
            | Some(Frame::Message { field })
            | Some(Frame::Fragment { field })
            | Some(Frame::FileObject { field })
            | Some(Frame::SourceObject { field, .. })
            | Some(Frame::ReferenceObject { field, .. })
            | Some(Frame::NestedResult { field }) => field.as_deref(),
            _ => None,
        }
    }

    pub(super) fn set_field(&mut self, key: &str) {
        match self.frames.last_mut() {
            Some(Frame::Root { field })
            | Some(Frame::ShareData { field })
            | Some(Frame::ShareBizData { field })
            | Some(Frame::Message { field })
            | Some(Frame::Fragment { field })
            | Some(Frame::FileObject { field })
            | Some(Frame::SourceObject { field, .. })
            | Some(Frame::ReferenceObject { field, .. })
            | Some(Frame::NestedResult { field }) => *field = Some(key.to_string()),
            _ => {}
        }
    }

    pub(super) fn top_is_array(&self) -> bool {
        matches!(
            self.frames.last(),
            Some(Frame::MessagesArray)
                | Some(Frame::FragmentsArray)
                | Some(Frame::FilesArray)
                | Some(Frame::QueriesArray)
                | Some(Frame::ResultsArray)
                | Some(Frame::ReferencesArray { .. })
                | Some(Frame::UrlsArray)
                | Some(Frame::Ignore)
        )
    }

    pub(super) fn begin_capture(&mut self) -> Result<(), String> {
        self.capture_buf.clear();
        self.capture = match self.frames.last() {
            Some(Frame::Root { field: Some(name) }) if self.mode_share && name == "code" => {
                Capture::Code
            }
            Some(Frame::ShareData { field: Some(name) }) if name == "biz_code" => Capture::BizCode,
            Some(Frame::Message { field: Some(name) }) => match name.as_str() {
                "id" | "message_id" => Capture::MessageId,
                "parent_id" => Capture::MessageParent,
                "role" => Capture::MessageRole,
                "status" => Capture::MessageStatus,
                "inserted_at" => Capture::MessageInsertedAt,
                "content" => Capture::MessageContent,
                _ => Capture::None,
            },
            Some(Frame::Fragment { field: Some(name) }) => match name.as_str() {
                "type" => Capture::FragmentKind,
                "content" => Capture::FragmentContent,
                "elapsed_secs" => Capture::FragmentElapsed,
                "status" => Capture::FragmentStatus,
                "url" => Capture::FragmentUrl,
                "title" => Capture::FragmentTitle,
                "published_at" => Capture::FragmentPublishedAt,
                "snippet" => Capture::FragmentSnippet,
                "site_name" => Capture::FragmentSiteName,
                "pattern" => Capture::FragmentPattern,
                _ => Capture::None,
            },
            Some(Frame::FileObject { field: Some(name) }) => match name.as_str() {
                "is_image" => Capture::FileIsImage,
                "export_path" => Capture::FilePath,
                "file_name" => Capture::FileName,
                _ => Capture::None,
            },
            Some(Frame::QueriesArray) => Capture::QueryString,
            Some(Frame::SourceObject { field: Some(name), .. }) => match name.as_str() {
                "url" | "source_page_url" => Capture::SourceUrl,
                "title" => Capture::SourceTitle,
                "snippet" => Capture::SourceSnippet,
                "site_name" => Capture::SourceSiteName,
                "site_icon" => Capture::SourceSiteIcon,
                "published_at" => Capture::SourcePublishedAt,
                "signature" => Capture::SourceSignature,
                _ => Capture::None,
            },
            Some(Frame::NestedResult { field: Some(name) }) => match name.as_str() {
                "url" => Capture::NestedUrl,
                "title" => Capture::NestedTitle,
                "snippet" => Capture::NestedSnippet,
                "site_name" => Capture::NestedSiteName,
                "published_at" => Capture::NestedPublishedAt,
                _ => Capture::None,
            },
            Some(Frame::UrlsArray) => Capture::UrlString,
            _ => Capture::None,
        };
        // Large fields are appended directly to their destination (no duplicate
        // capture buffer).
        if matches!(self.capture, Capture::MessageContent) {
            self.message.top_content = Some(String::new());
        } else if matches!(self.capture, Capture::FragmentContent) {
            self.fragment.content.clear();
        }
        Ok(())
    }

    pub(super) fn finish_capture(&mut self) -> Result<(), String> {
        let capture = std::mem::replace(&mut self.capture, Capture::None);
        let text = std::mem::take(&mut self.capture_buf);
        match capture {
            Capture::None | Capture::MessageContent | Capture::FragmentContent => {}
            Capture::MessageId => self.message.number_raw = Some(text),
            Capture::MessageParent => self.message.parent_raw = Some(text),
            Capture::MessageRole => self.message.role = Some(text),
            Capture::MessageStatus => self.message.status = Some(text),
            Capture::MessageInsertedAt => self.message.inserted_at = Some(text),
            Capture::FragmentKind => self.fragment.kind = Some(text),
            Capture::FragmentElapsed => self.fragment.elapsed_raw = Some(text),
            Capture::FragmentStatus => self.fragment.status = Some(text),
            Capture::FragmentUrl => self.fragment.url = archive_web_url(Some(&text)),
            Capture::FragmentTitle => self.fragment.title = Some(text),
            Capture::FragmentPublishedAt => self.fragment.published_at = Some(text),
            Capture::FragmentSnippet => self.fragment.snippet = Some(text),
            Capture::FragmentSiteName => self.fragment.site_name = Some(text),
            Capture::FragmentPattern => self.fragment.pattern = text,
            Capture::FileIsImage => self.file.is_image = text == "true",
            Capture::FilePath => self.file.path = Some(text),
            Capture::FileName => self.file.name = Some(text),
            Capture::QueryString => self.fragment.queries.push(text),
            Capture::SourceUrl => self.set_source_url(archive_web_url(Some(&text))),
            Capture::SourceTitle => self.set_source_field(|source| source.title = Some(text)),
            Capture::SourceSnippet => {
                self.set_source_field(|source| source.snippet = Some(text))
            }
            Capture::SourceSiteName => {
                self.set_source_field(|source| source.site_name = Some(text))
            }
            Capture::SourceSiteIcon => {
                self.set_source_field(|source| source.site_icon = Some(text))
            }
            Capture::SourcePublishedAt => {
                self.set_source_field(|source| source.published_at = Some(text))
            }
            Capture::SourceSignature => {
                self.set_source_field(|source| source.signature = Some(text))
            }
            Capture::NestedUrl => self.fragment.url = archive_web_url(Some(&text)),
            Capture::NestedTitle => self.fragment.title = Some(text),
            Capture::NestedSnippet => self.fragment.snippet = Some(text),
            Capture::NestedSiteName => self.fragment.site_name = Some(text),
            Capture::NestedPublishedAt => self.fragment.published_at = Some(text),
            Capture::UrlString => self.push_url_string(&text),
            Capture::Code => {
                if text.parse::<i64>().ok() != Some(0) {
                    self.unavailable = true;
                }
            }
            Capture::BizCode => {
                if text.parse::<i64>().ok() != Some(0) {
                    self.unavailable = true;
                }
            }
        }
        Ok(())
    }

    pub(super) fn set_source_url(&mut self, url: Option<String>) {
        if let Some(Frame::SourceObject { source, .. }) = self.frames.last_mut() {
            source.url = url;
        }
    }

    pub(super) fn set_source_field(&mut self, apply: impl FnOnce(&mut ArchiveSource)) {
        if let Some(Frame::SourceObject { source, .. }) = self.frames.last_mut() {
            apply(source);
        }
    }

    pub(super) fn push_url_string(&mut self, text: &str) {
        if let Some(url) = stream_url(text) {
            if let Some(Frame::ReferenceObject { urls, .. }) = self.frames.iter_mut().rev().find(
                |frame| matches!(frame, Frame::ReferenceObject { .. }),
            ) {
                urls.push(ArchiveSource {
                    url: Some(url),
                    ..ArchiveSource::empty()
                });
            }
        }
    }

    pub(super) fn begin_message_field_scalar(&mut self, raw: Option<String>) {
        let field = self.top_field().map(str::to_string);
        match field.as_deref() {
            Some("id") | Some("message_id") => self.message.number_raw = raw,
            Some("parent_id") => self.message.parent_raw = raw,
            Some("role") => self.message.role = raw,
            Some("status") => self.message.status = raw,
            Some("inserted_at") => self.message.inserted_at = raw,
            Some("content") => self.message.top_content = raw,
            _ => {}
        }
    }

    pub(super) fn fragment_scalar(&mut self, raw: Option<String>, field: &str) {
        match field {
            "type" => self.fragment.kind = raw,
            "content" => self.fragment.content = raw.unwrap_or_default(),
            "elapsed_secs" => self.fragment.elapsed_raw = raw,
            "status" => self.fragment.status = raw,
            "url" => self.fragment.url = archive_web_url(raw.as_deref()),
            "title" => self.fragment.title = raw,
            "published_at" => self.fragment.published_at = raw,
            "snippet" => self.fragment.snippet = raw,
            "site_name" => self.fragment.site_name = raw,
            "pattern" => self.fragment.pattern = raw.unwrap_or_default(),
            _ => {}
        }
    }

    pub(super) fn file_scalar(&mut self, raw: Option<String>, field: &str) {
        match field {
            "is_image" => self.file.is_image = raw.as_deref() == Some("true"),
            "export_path" => self.file.path = raw,
            "file_name" => self.file.name = raw,
            _ => {}
        }
    }

    pub(super) fn source_scalar(&mut self, raw: Option<String>, field: &str) {
        if let Some(Frame::SourceObject { source, .. }) = self.frames.last_mut() {
            match field {
                "url" | "source_page_url" => source.url = archive_web_url(raw.as_deref()),
                "title" => source.title = raw,
                "snippet" => source.snippet = raw,
                "site_name" => source.site_name = raw,
                "site_icon" => source.site_icon = raw,
                "published_at" => source.published_at = raw,
                "signature" => source.signature = raw,
                _ => {}
            }
        }
    }

    pub(super) fn nested_result_scalar(&mut self, raw: Option<String>, field: &str) {
        match field {
            "url" => self.fragment.url = archive_web_url(raw.as_deref()),
            "title" => self.fragment.title = raw,
            "snippet" => self.fragment.snippet = raw,
            "site_name" => self.fragment.site_name = raw,
            "published_at" => self.fragment.published_at = raw,
            _ => {}
        }
    }

    pub(super) fn url_scalar(&mut self, raw: Option<String>) {
        if let Some(raw) = raw {
            self.push_url_string(&raw);
        }
    }


    pub(super) fn object_start(&mut self) -> Result<(), String> {
        if self.frames.is_empty() {
            if self.root_seen {
                return Err("multiple JSON roots".into());
            }
            self.frames.push(Frame::Root { field: None });
            self.root_seen = true;
            return Ok(());
        }
        let next = match self.frames.last() {
            None => return Err("DeepSeek JSON must be an object".into()),
            Some(Frame::Root { field: Some(name) }) => {
                if self.mode_share {
                    match name.as_str() {
                        "data" => Frame::ShareData { field: None },
                        "code" => {
                            self.unavailable = true;
                            Frame::Ignore
                        }
                        _ => Frame::Ignore,
                    }
                } else {
                    match name.as_str() {
                        "messages" => return Err("messages must be an array".into()),
                        _ => Frame::Ignore,
                    }
                }
            }
            Some(Frame::ShareData { field: Some(name) }) => match name.as_str() {
                "biz_data" => Frame::ShareBizData { field: None },
                "messages" => return Err("messages must be an array".into()),
                _ => Frame::Ignore,
            },
            Some(Frame::ShareBizData { field: Some(name) }) => match name.as_str() {
                "messages" => return Err("messages must be an array".into()),
                _ => Frame::Ignore,
            },
            Some(Frame::MessagesArray) => {
                self.message = MessageBuilder::default();
                Frame::Message { field: None }
            }
            Some(Frame::FragmentsArray) => {
                self.fragment = FragmentBuilder::default();
                Frame::Fragment { field: None }
            }
            Some(Frame::Message { field: Some(name) }) => match name.as_str() {
                "fragments" => return Err("fragments must be an array".into()),
                _ => Frame::Ignore,
            },
            Some(Frame::Fragment { field: Some(name) }) => match name.as_str() {
                "files" => return Err("files must be an array".into()),
                "result" => Frame::NestedResult { field: None },
                "queries" => {
                    self.fragment.queries.clear();
                    Frame::Ignore
                }
                "results" => {
                    self.fragment.results.clear();
                    Frame::Ignore
                }
                "references" => {
                    self.fragment.references = Some(Vec::new());
                    Frame::Ignore
                }
                _ => Frame::Ignore,
            },
            Some(Frame::FilesArray) => {
                self.file = FileState {
                    is_image: false,
                    path: None,
                    name: None,
                };
                Frame::FileObject { field: None }
            }
            Some(Frame::ResultsArray) => Frame::SourceObject {
                field: None,
                source: ArchiveSource::empty(),
            },
            Some(Frame::ReferencesArray { .. }) => Frame::ReferenceObject {
                field: None,
                urls: Vec::new(),
            },
            Some(Frame::ReferenceObject { field: Some(name), .. }) if name == "urls" => {
                return Err("urls must be an array".into())
            }
            Some(Frame::Root { field: None })
            | Some(Frame::ShareData { field: None })
            | Some(Frame::ShareBizData { field: None })
            | Some(Frame::Message { field: None })
            | Some(Frame::Fragment { field: None })
            | Some(Frame::FileObject { field: None })
            | Some(Frame::SourceObject { field: None, .. })
            | Some(Frame::ReferenceObject { field: None, .. })
            | Some(Frame::NestedResult { field: None })
            | Some(Frame::Ignore)
            | Some(Frame::QueriesArray)
            | Some(Frame::UrlsArray) => Frame::Ignore,
            Some(Frame::FileObject { field: Some(_) })
            | Some(Frame::SourceObject { field: Some(_), .. })
            | Some(Frame::ReferenceObject { field: Some(_), .. })
            | Some(Frame::NestedResult { field: Some(_) }) => Frame::Ignore,
        };
        self.frames.push(next);
        Ok(())
    }

    pub(super) fn object_end(&mut self) -> Result<(), String> {
        let frame = self
            .frames
            .pop()
            .ok_or_else(|| "unbalanced object end".to_string())?;
        match frame {
            Frame::Message { .. } => self.finish_message()?,
            Frame::Fragment { .. } => self.finish_fragment(),
            Frame::FileObject { .. } => {
                if self.file.is_image
                    && self
                        .file
                        .path
                        .as_deref()
                        .is_some_and(|path| !path.trim().is_empty())
                {
                    self.fragment.files.push((
                        self.file.path.clone().unwrap_or_default(),
                        self.file.name.clone(),
                    ));
                }
                self.file = FileState {
                    is_image: false,
                    path: None,
                    name: None,
                };
            }
            Frame::SourceObject { source, .. } => {
                self.fragment.results.push(source);
            }
            Frame::ReferenceObject { urls, .. } => {
                if let Some(Frame::ReferencesArray { refs }) = self.frames.last_mut() {
                    refs.push(urls);
                }
            }
            Frame::Root { .. }
            | Frame::ShareData { .. }
            | Frame::ShareBizData { .. }
            | Frame::NestedResult { .. }
            | Frame::Ignore => {}
            Frame::MessagesArray
            | Frame::FragmentsArray
            | Frame::FilesArray
            | Frame::QueriesArray
            | Frame::ResultsArray
            | Frame::ReferencesArray { .. }
            | Frame::UrlsArray => return Err("unbalanced object end in message reader".into()),
        }
        Ok(())
    }

    pub(super) fn array_start(&mut self) -> Result<(), String> {
        let next = match self.frames.last() {
            None => return Err("DeepSeek JSON must be an object".into()),
            Some(Frame::Root { field: Some(name) }) => {
                if self.mode_share {
                    match name.as_str() {
                        "data" => return Err("data must be an object".into()),
                        "code" => {
                            self.unavailable = true;
                            Frame::Ignore
                        }
                        _ => Frame::Ignore,
                    }
                } else if name == "messages" {
                    Frame::MessagesArray
                } else {
                    Frame::Ignore
                }
            }
            Some(Frame::ShareData { field: Some(name) }) => match name.as_str() {
                "biz_data" => return Err("biz_data must be an object".into()),
                "biz_code" => {
                    self.unavailable = true;
                    Frame::Ignore
                }
                _ => Frame::Ignore,
            },
            Some(Frame::ShareBizData { field: Some(name) }) => {
                if name == "messages" {
                    Frame::MessagesArray
                } else {
                    Frame::Ignore
                }
            }
            Some(Frame::Message { field: Some(name) }) => match name.as_str() {
                "fragments" => Frame::FragmentsArray,
                _ => Frame::Ignore,
            },
            Some(Frame::Fragment { field: Some(name) }) => match name.as_str() {
                "files" => Frame::FilesArray,
                "queries" => {
                    self.fragment.queries.clear();
                    Frame::QueriesArray
                }
                "results" => {
                    self.fragment.results.clear();
                    Frame::ResultsArray
                }
                "references" => Frame::ReferencesArray { refs: Vec::new() },
                _ => Frame::Ignore,
            },
            Some(Frame::ReferenceObject { field: Some(name), .. }) if name == "urls" => {
                if let Some(Frame::ReferenceObject { urls, .. }) = self.frames.last_mut() {
                    urls.clear();
                }
                Frame::UrlsArray
            }
            Some(Frame::Root { field: None })
            | Some(Frame::ShareData { field: None })
            | Some(Frame::ShareBizData { field: None })
            | Some(Frame::Message { field: None })
            | Some(Frame::Fragment { field: None })
            | Some(Frame::FileObject { field: None })
            | Some(Frame::SourceObject { field: None, .. })
            | Some(Frame::ReferenceObject { field: None, .. })
            | Some(Frame::NestedResult { field: None })
            | Some(Frame::Ignore)
            | Some(Frame::QueriesArray)
            | Some(Frame::ResultsArray)
            | Some(Frame::UrlsArray) => Frame::Ignore,
            Some(Frame::FileObject { field: Some(_) })
            | Some(Frame::SourceObject { field: Some(_), .. })
            | Some(Frame::ReferenceObject { field: Some(_), .. })
            | Some(Frame::NestedResult { field: Some(_) }) => Frame::Ignore,
            Some(Frame::MessagesArray) | Some(Frame::FragmentsArray) | Some(Frame::FilesArray) => {
                return Err("expected object element in array".into())
            }
            Some(Frame::ReferencesArray { .. }) => {
                return Err("expected object element in references".into())
            }
        };
        self.frames.push(next);
        Ok(())
    }

    pub(super) fn array_end(&mut self) -> Result<(), String> {
        let frame = self
            .frames
            .pop()
            .ok_or_else(|| "unbalanced array end".to_string())?;
        match frame {
            Frame::ReferencesArray { refs } => {
                self.fragment.references = Some(refs);
            }
            Frame::MessagesArray
            | Frame::FragmentsArray
            | Frame::FilesArray
            | Frame::QueriesArray
            | Frame::ResultsArray
            | Frame::UrlsArray
            | Frame::Ignore => {}
            _ => return Err("unbalanced array end in message reader".into()),
        }
        Ok(())
    }

    pub(super) fn key(&mut self, key: &str) -> Result<(), String> {
        match self.frames.last() {
            Some(Frame::Root { .. })
            | Some(Frame::ShareData { .. })
            | Some(Frame::ShareBizData { .. })
            | Some(Frame::Message { .. })
            | Some(Frame::Fragment { .. })
            | Some(Frame::FileObject { .. })
            | Some(Frame::SourceObject { .. })
            | Some(Frame::ReferenceObject { .. })
            | Some(Frame::NestedResult { .. })
            | Some(Frame::Ignore) => {
                self.set_field(key);
                Ok(())
            }
            _ => Err("object key outside object".into()),
        }
    }

    pub(super) fn scalar_guard(&self) -> Result<(), String> {
        match self.frames.last() {
            None => Err("DeepSeek JSON must be an object".into()),
            Some(Frame::MessagesArray) | Some(Frame::FragmentsArray) | Some(Frame::FilesArray) => {
                Err("expected object element in array".into())
            }
            Some(Frame::ReferencesArray { .. }) => {
                Err("expected object element in references".into())
            }
            Some(Frame::Root { field: Some(name) }) if !self.mode_share && name == "messages" => {
                Err("messages must be an array".into())
            }
            Some(Frame::Root { field: Some(name) }) if self.mode_share && name == "data" => {
                Err("data must be an object".into())
            }
            Some(Frame::ShareData { field: Some(name) }) if name == "biz_data" => {
                Err("biz_data must be an object".into())
            }
            Some(Frame::ShareBizData { field: Some(name) }) if name == "messages" => {
                Err("messages must be an array".into())
            }
            Some(Frame::Message { field: Some(name) }) if name == "fragments" => {
                Err("fragments must be an array".into())
            }
            Some(Frame::Fragment { field: Some(name) }) if name == "files" => {
                Err("files must be an array".into())
            }
            Some(Frame::ReferenceObject { field: Some(name), .. }) if name == "urls" => {
                Err("urls must be an array".into())
            }
            _ => Ok(()),
        }
    }

    pub(super) fn scalar(&mut self, raw: Option<String>) {
        let Some(frame) = self.frames.last() else {
            return;
        };
        match frame {
            Frame::Root { field: Some(name) } if self.mode_share && name == "code" => {
                if raw.and_then(|text| text.parse::<i64>().ok()) != Some(0) {
                    self.unavailable = true;
                }
            }
            Frame::ShareData { field: Some(name) } if name == "biz_code" => {
                if raw.and_then(|text| text.parse::<i64>().ok()) != Some(0) {
                    self.unavailable = true;
                }
            }
            Frame::Root { .. }
            | Frame::ShareData { .. }
            | Frame::ShareBizData { .. }
            | Frame::Ignore => {}
            Frame::Message { .. } => {
                if let Some(field) = self.top_field().map(str::to_string) {
                    self.begin_message_field_scalar(raw);
                    let _ = field;
                }
            }
            Frame::Fragment { .. } => {
                if let Some(field) = self.top_field().map(str::to_string) {
                    let field = field.as_str();
                    match field {
                        "queries" => self.fragment.queries.clear(),
                        "results" => self.fragment.results.clear(),
                        "references" => self.fragment.references = Some(Vec::new()),
                        _ => self.fragment_scalar(raw, field),
                    }
                }
            }
            Frame::FileObject { .. } => {
                if let Some(field) = self.top_field().map(str::to_string) {
                    self.file_scalar(raw, &field);
                }
            }
            Frame::QueriesArray => { /* only string elements are collected */ }
            Frame::ResultsArray | Frame::UrlsArray => {}
            Frame::SourceObject { .. } => {
                if let Some(field) = self.top_field().map(str::to_string) {
                    self.source_scalar(raw, &field);
                }
            }
            Frame::NestedResult { .. } => {
                if let Some(field) = self.top_field().map(str::to_string) {
                    self.nested_result_scalar(raw, &field);
                }
            }
            Frame::ReferenceObject { .. } => {}
            Frame::MessagesArray
            | Frame::FragmentsArray
            | Frame::FilesArray
            | Frame::ReferencesArray { .. } => {}
        }
    }
}

