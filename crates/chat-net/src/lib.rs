//! Provider independent streaming network primitives.
//! The UI consumes `StreamEvent`; provider wire formats stay in this crate.

use chat_core::{Attachment, Role};
#[cfg(feature = "http")]
use futures_util::StreamExt;
#[cfg(feature = "http")]
use reqwest::{header, Client};
use serde::{Deserialize, Serialize};

#[cfg(feature = "http")]
use std::time::Duration;
use thiserror::Error;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProviderConfig {
    pub base_url: String,
    pub api_key: String,
    pub model: String,
    #[serde(default)]
    pub provider: Provider,
    #[serde(default)]
    pub temperature: Option<f32>,
    #[serde(default)]
    pub max_tokens: Option<u32>,
    #[serde(default)]
    pub thinking: ThinkingMode,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum Provider {
    #[default]
    OpenAi,
    DeepSeek,
    AnthropicCompatible,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum ThinkingMode {
    #[default]
    Off,
    Low,
    High,
    Max,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatMessage {
    pub role: Role,
    pub content: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub attachments: Option<Vec<Attachment>>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatRequest {
    pub model: String,
    pub messages: Vec<ChatMessage>,
    pub stream: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub temperature: Option<f32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub max_tokens: Option<u32>,
}

mod stream;
pub use stream::{parse_payload, SseLineParser, StreamEvent};

#[derive(Debug, Error)]
pub enum NetError {
    #[error("invalid provider URL: {0}")]
    InvalidUrl(String),
    #[cfg(feature = "http")]
    #[error("request failed: {0}")]
    Request(#[from] reqwest::Error),
    #[error("server returned {status}: {body}")]
    Http { status: u16, body: String },
    #[error("invalid stream payload: {0}")]
    Payload(String),
}

#[cfg(feature = "http")]
pub struct ChatClient {
    client: Client,
}
#[cfg(feature = "http")]
impl Default for ChatClient {
    fn default() -> Self {
        Self::new().expect("reqwest client")
    }
}
#[cfg(feature = "http")]
impl ChatClient {
    pub fn new() -> Result<Self, NetError> {
        Ok(Self {
            client: Client::builder()
                .connect_timeout(Duration::from_secs(20))
                .build()?,
        })
    }
    pub async fn stream(
        &self,
        config: &ProviderConfig,
        request: ChatRequest,
        mut on_event: impl FnMut(StreamEvent) + Send,
    ) -> Result<(), NetError> {
        let base = config.base_url.trim_end_matches('/');
        if config.provider == Provider::AnthropicCompatible {
            return Err(NetError::Payload(
                "Anthropic requires the Messages adapter".into(),
            ));
        }
        let url = format!("{base}/chat/completions");
        let mut headers = header::HeaderMap::new();
        headers.insert(
            header::ACCEPT,
            header::HeaderValue::from_static("text/event-stream"),
        );
        headers.insert(
            header::CONTENT_TYPE,
            header::HeaderValue::from_static("application/json"),
        );
        if !config.api_key.is_empty() {
            headers.insert(
                header::AUTHORIZATION,
                header::HeaderValue::from_str(&format!("Bearer {}", config.api_key))
                    .map_err(|e| NetError::InvalidUrl(e.to_string()))?,
            );
        }
        let response = self
            .client
            .post(url)
            .headers(headers)
            .json(&request)
            .send()
            .await?;
        let status = response.status();
        if !status.is_success() {
            return Err(NetError::Http {
                status: status.as_u16(),
                body: response.text().await.unwrap_or_default(),
            });
        }
        let mut parser = SseLineParser::new();
        let mut stream = response.bytes_stream();
        while let Some(chunk) = stream.next().await {
            for event in parser.push(&chunk?)? {
                let terminal = matches!(event, StreamEvent::Finished | StreamEvent::Error { .. });
                on_event(event);
                if terminal {
                    return Ok(());
                }
            }
        }
        for event in parser.finish()? {
            on_event(event);
        }
        Ok(())
    }
}

pub fn make_request(config: &ProviderConfig, messages: Vec<ChatMessage>) -> ChatRequest {
    ChatRequest {
        model: config.model.clone(),
        messages,
        stream: true,
        temperature: config.temperature,
        max_tokens: config.max_tokens,
    }
}

pub fn error_event(message: impl Into<String>) -> StreamEvent {
    StreamEvent::Error {
        message: message.into(),
        retryable: true,
    }
}
