//! Fragment / message finalization: timeline + citations → `BackupMessage` draft.

use serde_json::{json, Value};

use super::super::plan::parse_iso;
use super::super::ID_PREFIX;
use super::model::*;
use super::state::MessageSink;
use super::MessageError;

impl MessageSink {
    pub(super) fn ensure_timeline(&mut self) {
        if self.message.timeline.is_some() {
            return;
        }
        let mut blocks = Vec::new();
        for (text, millis) in &self.message.thinks {
            blocks.push(Block::Thinking {
                text: text.clone(),
                millis: *millis,
            });
        }
        let response = self.message.response.value();
        if !response.is_empty() {
            blocks.push(Block::Text(response));
        }
        let template = self.message.template.value();
        if !template.is_empty() {
            blocks.push(Block::Text(template));
        }
        self.message.timeline = Some(blocks);
    }

    pub(super) fn finish_fragment(&mut self) {
        let mut fragment = std::mem::take(&mut self.fragment);
        if let Some(references) = &fragment.references {
            self.message.share_refs = references.clone();
        }
        let content = std::mem::take(&mut fragment.content);
        let elapsed = fragment.elapsed_millis();
        match fragment.kind.as_deref() {
            Some("REQUEST") => self.message.request.add(&content),
            Some("RESPONSE") => {
                self.message.response.add(&content);
                if !content.is_empty() {
                    if let Some(timeline) = self.message.timeline.as_mut() {
                        timeline.push(Block::Text(content));
                    }
                }
            }
            Some("TEMPLATE_RESPONSE") => {
                self.message.template.add(&content);
                if !content.is_empty() {
                    if let Some(timeline) = self.message.timeline.as_mut() {
                        timeline.push(Block::Text(content));
                    }
                }
            }
            Some("THINK") => {
                self.message.thinks.push((content.clone(), elapsed));
                if let Some(timeline) = self.message.timeline.as_mut() {
                    timeline.push(Block::Thinking {
                        text: content,
                        millis: elapsed,
                    });
                }
            }
            Some("FILE") => self.message.images.extend(fragment.files.iter().cloned()),
            Some(kind @ ("TOOL_SEARCH" | "TOOL_IMAGE_SEARCH" | "TOOL_OPEN" | "TOOL_FIND" | "READ_LINK")) => {
                self.ensure_timeline();
                let tool_id = format!("archive-{}", self.message.tool_index);
                self.message.tool_index += 1;
                let failed = fragment.status.as_deref() == Some("FAILED");
                let Some(timeline) = self.message.timeline.as_mut() else {
                    return;
                };
                match kind {
                    "TOOL_SEARCH" | "TOOL_IMAGE_SEARCH" => {
                        let search_kind = if kind == "TOOL_SEARCH" {
                            "web_search"
                        } else {
                            "image_search"
                        };
                        timeline.push(Block::ToolUse {
                            id: tool_id.clone(),
                            kind: search_kind.to_string(),
                            action: "search".to_string(),
                            queries: fragment.queries.clone(),
                            url: String::new(),
                            pattern: String::new(),
                        });
                        timeline.push(Block::SearchResult {
                            tool_use_id: tool_id,
                            kind: search_kind.to_string(),
                            results: fragment
                                .results
                                .iter()
                                .filter_map(ArchiveSource::to_web_source)
                                .collect(),
                            failed,
                        });
                    }
                    "TOOL_OPEN" | "TOOL_FIND" => {
                        let action = if kind == "TOOL_OPEN" {
                            "open_page"
                        } else {
                            "find_in_page"
                        };
                        let url = fragment.url.clone().unwrap_or_default();
                        timeline.push(Block::ToolUse {
                            id: tool_id.clone(),
                            kind: "deep_search".to_string(),
                            action: action.to_string(),
                            queries: Vec::new(),
                            url: url.clone(),
                            pattern: fragment.pattern.clone(),
                        });
                        timeline.push(Block::FetchResult {
                            tool_use_id: tool_id,
                            kind: "deep_search".to_string(),
                            url,
                            title: fragment.title.clone(),
                            published_at: fragment.published_at.clone(),
                            signature: None,
                            failed: failed || fragment.status.as_deref() == Some("NO_RESULT"),
                            snippet: fragment.snippet.clone(),
                            site_name: fragment.site_name.clone(),
                        });
                    }
                    _ => {
                        for (index, result) in fragment.results.iter().enumerate() {
                            let Some(signature) = result.signature.clone() else {
                                continue;
                            };
                            let result_id = format!("{tool_id}-{index}");
                            let kind = "archive_read_link";
                            if let Some(url) = result
                                .url
                                .as_ref()
                                .filter(|url| !url.trim().is_empty())
                            {
                                timeline.push(Block::ToolUse {
                                    id: result_id.clone(),
                                    kind: kind.to_string(),
                                    action: "open_page".to_string(),
                                    queries: Vec::new(),
                                    url: url.clone(),
                                    pattern: String::new(),
                                });
                            }
                            timeline.push(Block::FetchResult {
                                tool_use_id: result_id,
                                kind: kind.to_string(),
                                url: result.url.clone().unwrap_or_default(),
                                title: result.title.clone(),
                                published_at: None,
                                signature: Some(signature),
                                failed: false,
                                snippet: None,
                                site_name: None,
                            });
                        }
                    }
                }
            }
            _ => {}
        }
    }

    pub(super) fn finish_message(&mut self) -> Result<(), String> {
        let builder = std::mem::take(&mut self.message);
        let number = builder
            .number_raw
            .as_deref()
            .and_then(|raw| raw.parse::<i64>().ok())
            .ok_or_else(|| "Message has no supported numeric id".to_string())?;
        if !self.plan_kept.contains_key(&number) {
            return Err(format!("Unplanned message {number}"));
        }
        let kept_parent = self.plan_kept.get(&number).copied().flatten();
        let variant_index = self.plan_variants.get(&number).copied().unwrap_or(0);
        let active = self.plan_active.contains(&number);
        let role = if builder.role.as_deref() == Some("USER") {
            "user"
        } else {
            "assistant"
        };
        let content = if role == "user" {
            let parts = builder.request.value();
            if parts.is_empty() {
                builder.top_content.clone().unwrap_or_default()
            } else {
                parts
            }
        } else {
            let response = builder.response.value();
            if builder.template.value().is_empty() {
                response
            } else {
                response + &builder.template.value()
            }
        };
        let reasoning = {
            let joined = if builder.thinks.len() == 1 {
                builder.thinks[0].0.clone()
            } else {
                builder
                    .thinks
                    .iter()
                    .map(|(text, _)| text.as_str())
                    .collect::<Vec<_>>()
                    .join("\n")
            };
            if joined.trim().is_empty() {
                None
            } else {
                Some(joined)
            }
        };
        let thinking_ms: i64 = builder.thinks.iter().map(|(_, millis)| *millis).sum();
        let status = match builder.status.as_deref() {
            Some("FINISHED") => "DONE",
            Some("INCOMPLETE") | Some("WIP") => "STOPPED",
            Some("FAILED") | Some("CONTEXT_LENGTH_EXCEEDED") | Some("TIMEOUT") => "ERROR",
            Some("CONTENT_FILTER") => "DONE",
            _ => "DONE",
        };
        let stop_reason = match builder.status.as_deref() {
            Some("CONTENT_FILTER") => Some("refusal"),
            Some("TIMEOUT") => Some("timeout"),
            Some("CONTEXT_LENGTH_EXCEEDED") => Some("context_length_exceeded"),
            _ => None,
        };
        let created_at = parse_iso(builder.inserted_at.as_deref()).unwrap_or(self.plan_created_at);
        let timeline = if role == "user" {
            Vec::new()
        } else {
            builder
                .timeline
                .as_ref()
                .map(|blocks| {
                    blocks
                        .iter()
                        .map(|block| block_json(block, &builder.share_refs))
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default()
        };
        let prefix = format!("{ID_PREFIX}{}-", self.session_id);
        let parent_id = kept_parent
            .map(|parent| format!("{prefix}{parent}"))
            .unwrap_or_default();
        let images: Vec<Value> = builder
            .images
            .iter()
            .map(|(path, name)| {
                let mut object = serde_json::Map::new();
                object.insert("path".into(), Value::String(path.clone()));
                if let Some(name) = name {
                    object.insert("name".into(), Value::String(name.clone()));
                }
                Value::Object(object)
            })
            .collect();
        let draft = json!({
            "id": format!("{prefix}{number}"),
            "parentId": parent_id,
            "variantIndex": variant_index,
            "active": active,
            "role": role,
            "content": content,
            "reasoning": reasoning,
            "status": status,
            "thinkingMs": (thinking_ms > 0).then_some(thinking_ms),
            "timeline": timeline,
            "stopReason": stop_reason,
            "createdAt": created_at,
            "images": images,
        });
        self.outbox.push(draft);
        Ok(())
    }

    pub(super) fn take_batch(&mut self) -> Result<String, MessageError> {
        let drafts = std::mem::take(&mut self.outbox);
        serde_json::to_string(&drafts).map_err(|error| MessageError::Parse(error.to_string()))
    }
}
