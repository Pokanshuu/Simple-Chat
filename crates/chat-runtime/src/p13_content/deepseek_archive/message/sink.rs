//! `json::Sink` value callbacks for the DeepSeek message reader.

use super::super::json::Sink;
use super::super::{push_limited_utf16, utf16_full};
use super::state::*;

impl Sink for MessageSink {
    fn object_start(&mut self) -> Result<(), String> {
        self.object_start()
    }

    fn object_end(&mut self) -> Result<(), String> {
        self.object_end()
    }

    fn array_start(&mut self) -> Result<(), String> {
        self.array_start()
    }

    fn array_end(&mut self) -> Result<(), String> {
        self.array_end()
    }

    fn key(&mut self, key: &str) -> Result<(), String> {
        self.key(key)
    }

    fn string_start(&mut self) -> Result<(), String> {
        if self.frames.is_empty() {
            return Err("DeepSeek JSON must be an object".into());
        }
        match self.frames.last() {
            Some(Frame::MessagesArray) | Some(Frame::FragmentsArray) | Some(Frame::FilesArray) => {
                return Err("expected object element in array".into());
            }
            Some(Frame::ReferencesArray { .. }) => {
                return Err("expected object element in references".into());
            }
            Some(Frame::Root { field: Some(name) }) if !self.mode_share && name == "messages" => {
                return Err("messages must be an array".into());
            }
            Some(Frame::Root { field: Some(name) }) if self.mode_share && name == "data" => {
                return Err("data must be an object".into());
            }
            Some(Frame::ShareData { field: Some(name) }) if name == "biz_data" => {
                return Err("biz_data must be an object".into());
            }
            Some(Frame::ShareBizData { field: Some(name) }) if name == "messages" => {
                return Err("messages must be an array".into());
            }
            Some(Frame::Message { field: Some(name) }) if name == "fragments" => {
                return Err("fragments must be an array".into());
            }
            Some(Frame::Fragment { field: Some(name) }) if name == "files" => {
                return Err("files must be an array".into());
            }
            Some(Frame::ReferenceObject { field: Some(name), .. }) if name == "urls" => {
                return Err("urls must be an array".into());
            }
            Some(Frame::Root { field: Some(name) }) if self.mode_share && name == "code" => {
                // A string code is a scalar, handled by begin_capture below.
            }
            Some(Frame::Fragment { field: Some(name) })
                if matches!(name.as_str(), "queries" | "results" | "references") =>
            {
                if name == "queries" {
                    self.fragment.queries.clear();
                } else if name == "results" {
                    self.fragment.results.clear();
                } else {
                    self.fragment.references = Some(Vec::new());
                }
                self.capture = Capture::None;
                return Ok(());
            }
            _ => {}
        }
        self.begin_capture()
    }

    fn string_chunk(&mut self, chunk: &str) -> Result<(), String> {
        match self.capture {
            Capture::MessageContent => {
                if let Some(content) = self.message.top_content.as_mut() {
                    content.push_str(chunk);
                }
            }
            Capture::FragmentContent => self.fragment.content.push_str(chunk),
            Capture::None => {}
            _ => {
                if let Some(limit) = self.capture.limited() {
                    if !utf16_full(&self.capture_buf, limit) {
                        push_limited_utf16(&mut self.capture_buf, chunk, limit);
                    }
                } else {
                    self.capture_buf.push_str(chunk);
                }
            }
        }
        Ok(())
    }

    fn string_end(&mut self) -> Result<(), String> {
        self.finish_capture()
    }

    fn number(&mut self, raw: &str) -> Result<(), String> {
        if self.top_is_array() {
            if matches!(self.frames.last(), Some(Frame::QueriesArray) | Some(Frame::ResultsArray)) {
                return Ok(());
            }
            if matches!(self.frames.last(), Some(Frame::UrlsArray)) {
                self.url_scalar(Some(raw.to_string()));
                return Ok(());
            }
            if matches!(self.frames.last(), Some(Frame::Ignore)) {
                return Ok(());
            }
        }
        if let Some(Frame::Fragment { field: Some(name) }) = self.frames.last() {
            match name.as_str() {
                "queries" => {
                    self.fragment.queries.clear();
                    return Ok(());
                }
                "results" => {
                    self.fragment.results.clear();
                    return Ok(());
                }
                "references" => {
                    self.fragment.references = Some(Vec::new());
                    return Ok(());
                }
                "result" => return Ok(()),
                _ => {}
            }
        }
        if let Some(Frame::Fragment { field: Some(name) }) = self.frames.last() {
            if matches!(name.as_str(), "files") {
                return Err("files must be an array".into());
            }
        }
        self.scalar_guard()?;
        self.scalar(Some(raw.to_string()));
        Ok(())
    }

    fn bool_value(&mut self, value: bool) -> Result<(), String> {
        self.number(if value { "true" } else { "false" })
    }

    fn null_value(&mut self) -> Result<(), String> {
        if let Some(Frame::Root { field: Some(name) }) = self.frames.last() {
            if (!self.mode_share && name == "messages")
                || (self.mode_share && name == "data")
            {
                if name == "messages" {
                    return Ok(());
                }
                return Err("data must be an object".into());
            }
            if self.mode_share && name == "code" {
                self.unavailable = true;
                return Ok(());
            }
        }
        if let Some(Frame::ShareData { field: Some(name) }) = self.frames.last() {
            if name == "biz_data" {
                return Err("biz_data must be an object".into());
            }
            if name == "biz_code" {
                self.unavailable = true;
                return Ok(());
            }
        }
        if let Some(Frame::ShareBizData { field: Some(name) }) = self.frames.last() {
            if name == "messages" {
                return Err("messages must be an array".into());
            }
        }
        if let Some(Frame::Message { field: Some(name) }) = self.frames.last() {
            if name == "fragments" {
                return Ok(());
            }
        }
        if let Some(Frame::Fragment { field: Some(name) }) = self.frames.last() {
            match name.as_str() {
                "files" => return Ok(()),
                "queries" => {
                    self.fragment.queries.clear();
                    return Ok(());
                }
                "results" => {
                    self.fragment.results.clear();
                    return Ok(());
                }
                "references" => {
                    self.fragment.references = Some(Vec::new());
                    return Ok(());
                }
                "result" => return Ok(()),
                _ => {}
            }
        }
        if let Some(Frame::ReferenceObject { field: Some(name), .. }) = self.frames.last() {
            if name == "urls" {
                return Ok(());
            }
        }
        if let Some(Frame::Ignore) = self.frames.last() {
            return Ok(());
        }
        if let Some(Frame::QueriesArray) | Some(Frame::ResultsArray) | Some(Frame::UrlsArray) =
            self.frames.last()
        {
            return Ok(());
        }
        self.scalar_guard()?;
        self.scalar(None);
        Ok(())
    }
}

