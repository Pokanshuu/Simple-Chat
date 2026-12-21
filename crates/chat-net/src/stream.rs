//! OpenAI-compatible SSE. OkHttp supplies complete UTF-8 lines on Android;
//! the optional native HTTP client may instead split a code point across chunks.
use crate::NetError;
use chat_core::Citation;
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", content = "value", rename_all = "snake_case")]
pub enum StreamEvent {
    TextDelta(String),
    ReasoningDelta(String),
    Title(String),
    Citation(Citation),
    Tool {
        index: i32,
        id: Option<String>,
        name: Option<String>,
        arguments: Option<String>,
    },
    Usage {
        prompt_tokens: Option<i32>,
        completion_tokens: Option<i32>,
        cache_hit_tokens: Option<i32>,
    },
    Stopped(String),
    Finished,
    Error {
        message: String,
        retryable: bool,
    },
}

fn text(v: &Value) -> Option<&str> {
    v.as_str().filter(|s| !s.is_empty())
}
fn number(v: &Value) -> Option<i32> {
    i32::try_from(v.as_i64()?).ok()
}
fn summary(v: &Value) -> Option<String> {
    let parts = v
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_else(|| std::slice::from_ref(v));
    let mut out = String::new();
    for part in parts {
        if let Some(s) = text(part) {
            out.push_str(s);
        } else if part["type"] == "summary_text" {
            out.push_str(text(&part["text"]).unwrap_or(""));
        }
    }
    (!out.is_empty()).then_some(out)
}
fn reasoning(d: &Value) -> Option<String> {
    let aliases = ["reasoning_content", "reasoning", "reasoning_text"].map(|k| text(&d[k]));
    if let Some(s) = aliases.into_iter().flatten().find(|s| !s.trim().is_empty()) {
        return Some(s.into());
    }
    for value in [
        &d["reasoning_summary"],
        &d["reasoning"]["summary"],
        &d["reasoning_content"]["summary"],
    ] {
        if let Some(s) = summary(value) {
            return Some(s);
        }
    }
    let explicit: String = d["reasoning_details"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|part| part["type"] == "reasoning.summary")
        .filter_map(|part| summary(&part["summary"]))
        .collect();
    if !explicit.is_empty() {
        return Some(explicit);
    }
    aliases.into_iter().flatten().next().map(str::to_owned)
}

/// Decode one data field. A malformed line is isolated; never drop later frames.
pub fn parse_payload(raw: &str) -> Vec<StreamEvent> {
    use StreamEvent::*;
    let raw = raw.trim();
    if raw == "[DONE]" {
        return vec![Finished];
    }
    let Ok(obj) = serde_json::from_str::<Value>(raw) else {
        return vec![];
    };
    if let Some(message) = text(&obj["error"]["message"]).filter(|s| !s.trim().is_empty()) {
        return vec![Error {
            message: message.into(),
            retryable: false,
        }];
    }
    let choice = &obj["choices"][0];
    let d = &choice["delta"];
    let mut out = Vec::new();
    for call in d["tool_calls"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|c| c.is_object())
    {
        out.push(Tool {
            index: number(&call["index"]).unwrap_or(0),
            id: call["id"].as_str().map(str::to_owned),
            name: call["function"]["name"].as_str().map(str::to_owned),
            arguments: call["function"]["arguments"].as_str().map(str::to_owned),
        });
    }
    for a in d["annotations"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|a| a["type"] == "url_citation")
    {
        let fields = if a["url_citation"].is_object() {
            &a["url_citation"]
        } else {
            a
        };
        if let Some(url) = text(&fields["url"])
            .filter(|url| url.starts_with("https://") || url.starts_with("http://"))
        {
            out.push(Citation(chat_core::Citation {
                url: url.into(),
                title: fields["title"].as_str().map(str::to_owned),
            }));
        }
    }
    if let Some(s) = text(&d["title"]).filter(|s| !s.trim().is_empty()) {
        out.push(Title(s.into()));
    }
    if let Some(s) = reasoning(d) {
        out.push(ReasoningDelta(s));
    }
    let refusal = &d["refusal"];
    if let Some(s) = text(&d["content"])
        .or_else(|| text(refusal))
        .or_else(|| text(&refusal["refusal"]))
        .or_else(|| text(&refusal["text"]).filter(|_| refusal["type"] == "refusal"))
    {
        out.push(TextDelta(s.into()));
    }
    let u = &obj["usage"];
    if u.is_object() {
        out.push(Usage {
            prompt_tokens: number(&u["prompt_tokens"]),
            completion_tokens: number(&u["completion_tokens"]),
            cache_hit_tokens: number(&u["prompt_cache_hit_tokens"])
                .or_else(|| number(&u["prompt_tokens_details"]["cached_tokens"])),
        });
    }
    if let Some(reason) = choice["finish_reason"].as_str() {
        out.push(Stopped(reason.into()));
    }
    out
}

#[derive(Debug, Default, Clone)]
pub struct SseLineParser {
    pending: Vec<u8>,
    finished: bool,
}
impl SseLineParser {
    pub fn new() -> Self {
        Self::default()
    }
    pub fn push(&mut self, bytes: &[u8]) -> Result<Vec<StreamEvent>, NetError> {
        let mut out = Vec::new();
        for part in bytes.split_inclusive(|&b| b == b'\n') {
            if self.finished {
                break;
            }
            self.pending.extend_from_slice(part);
            if part.ends_with(b"\n") {
                out.extend(self.finish()?);
            }
        }
        Ok(out)
    }
    pub fn finish(&mut self) -> Result<Vec<StreamEvent>, NetError> {
        if self.finished {
            return Ok(Vec::new());
        }
        let line = std::mem::take(&mut self.pending);
        let events = std::str::from_utf8(&line)
            .ok()
            .and_then(|s| s.strip_prefix("data:"))
            .map(parse_payload)
            .unwrap_or_default();
        self.finished = events
            .iter()
            .any(|e| matches!(e, StreamEvent::Finished | StreamEvent::Error { .. }));
        Ok(events)
    }
}

#[cfg(test)]
mod tests {
    use super::{parse_payload, SseLineParser, StreamEvent::*};
    #[test]
    fn every_byte_boundary() {
        let data=":keepalive\r\ndata: broken\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"🦀中文\",\"reasoning\":\"想\"}}]}\r\ndata: [DONE]\n\ndata: [DONE]\n".as_bytes();
        for i in 0..=data.len() {
            let mut p = SseLineParser::new();
            let mut got = p.push(&data[..i]).unwrap();
            got.extend(p.push(&data[i..]).unwrap());
            got.extend(p.finish().unwrap());
            assert_eq!(
                got,
                vec![
                    ReasoningDelta("想".into()),
                    TextDelta("🦀中文".into()),
                    Finished
                ]
            );
        }
    }
    #[test]
    fn usage_order() {
        assert_eq!(
            parse_payload(
                r#"{"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.encrypted","data":"ignore"},{"type":"reasoning.summary","summary":"摘要"}],"refusal":{"type":"refusal","text":"reply"}},"finish_reason":"length"}],"usage":{"prompt_tokens":7,"prompt_tokens_details":{"cached_tokens":3}}}"#
            ),
            vec![
                ReasoningDelta("摘要".into()),
                TextDelta("reply".into()),
                Usage {
                    prompt_tokens: Some(7),
                    completion_tokens: None,
                    cache_hit_tokens: Some(3)
                },
                Stopped("length".into())
            ]
        );
    }
    #[test]
    fn tools_and_sources() {
        let e = parse_payload(
            r#"{"choices":[{"delta":{"tool_calls":[{"index":2,"function":{"arguments":"{"}}],"annotations":[{"type":"url_citation","url":"file:///bad"},{"type":"url_citation","url_citation":{"url":"https://example.org"}}],"title":"name","reasoning_content":" ","reasoning":"alias"}}]}"#,
        );
        assert!(
            matches!(&e[..],[Tool{index:2,..},Citation(_),Title(_),ReasoningDelta(s)] if s=="alias")
        );
    }
}
