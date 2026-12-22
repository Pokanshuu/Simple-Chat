//! Persistence compatibility only. Layout is owned by Simple UI's PromptComposer.
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum InputStyle {
    #[default]
    #[serde(
        alias = "deep_seek",
        alias = "deepseek",
        alias = "claude",
        alias = "DEEPSEEK",
        alias = "CLAUDE",
        alias = "SIMPLE"
    )]
    Simple,
    #[serde(alias = "chatgpt", alias = "CHATGPT")]
    ChatGpt,
}
