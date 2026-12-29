//! Generated-image follow-up rules migrated from RequestContent.kt.
//!
//! Rust owns three small request-assembly decisions:
//! - `should_attach_visual_follow_up`: only the latest user turn (matching id,
//!   USER role), has no image attachment yet, and has a generated image to add;
//! - `recent_generated_image_id`: look back 1 message (or 6 when the user
//!   explicitly refers to the generated image) from the latest user turn for a
//!   DONE assistant message with `imageGeneration` and an image attachment;
//!   return the first (most recent) match — never past the start or across an
//!   ERROR/interrupted reply; missing latest user id selects nothing;
//! - `head_context_for_generated_image`: stable head-context explanation
//!   (no dates/times, to keep prefix cache stable).
//! Kotlin still builds UiMessage snapshots and performs the copy/attachment add.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PathMessageRef {
    pub id: String,
    pub role: String,
    pub status: String,
    #[serde(default)]
    pub image_generation: bool,
    #[serde(default)]
    pub has_image: bool,
}

pub fn should_attach_visual_follow_up(
    role_user: bool,
    id: &str,
    has_latest_user: bool,
    latest_user_id: &str,
    has_image_attachment: bool,
    has_image: bool,
) -> bool {
    has_image
        && role_user
        && has_latest_user
        && id == latest_user_id
        && !has_image_attachment
}

pub fn recent_generated_image_id(
    path: &[PathMessageRef],
    latest_user_id: &str,
    explicit_reference: bool,
) -> Option<String> {
    let user_index = path
        .iter()
        .rposition(|message| message.id == latest_user_id && message.role == "USER")?;
    if user_index == 0 {
        return None;
    }
    let count = if explicit_reference { 6usize } else { 1usize };
    let start = user_index.saturating_sub(count);
    path[start..user_index]
        .iter()
        .rev()
        .find(|message| {
            message.role == "ASSISTANT"
                && message.status == "DONE"
                && message.image_generation
                && message.has_image
        })
        .map(|message| message.id.clone())
}

pub fn head_context_for_generated_image(mentions_generated_image: bool) -> String {
    if !mentions_generated_image {
        String::new()
    } else {
        "The user refers to an image generated earlier in this chat. This chat model cannot view the image pixels. Do not claim to have seen the image or deny that the app generated it.".to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn msg(id: &str, role: &str, status: &str, generation: bool, image: bool) -> PathMessageRef {
        PathMessageRef {
            id: id.into(),
            role: role.into(),
            status: status.into(),
            image_generation: generation,
            has_image: image,
        }
    }

    #[test]
    fn visual_follow_up_only_for_latest_user_without_image() {
        assert!(should_attach_visual_follow_up(true, "u1", true, "u1", false, true));
        assert!(!should_attach_visual_follow_up(true, "u1", true, "u1", true, true));
        assert!(!should_attach_visual_follow_up(false, "u1", true, "u1", false, true));
        assert!(!should_attach_visual_follow_up(true, "u2", true, "u1", false, true));
        assert!(!should_attach_visual_follow_up(true, "u1", false, "", false, true));
        assert!(!should_attach_visual_follow_up(true, "u1", true, "u1", false, false));
    }

    #[test]
    fn recent_generated_image_looks_back_one_or_six_and_requires_done_description() {
        let original = msg("generated", "ASSISTANT", "DONE", true, true);
        let question = msg("question", "USER", "DONE", false, false);
        let answer = msg("answer", "ASSISTANT", "DONE", false, false);
        let edit = msg("edit", "USER", "DONE", false, false);
        let path = vec![original.clone(), question.clone(), answer, edit.clone()];
        assert_eq!(recent_generated_image_id(&path, "edit", true), Some("generated".into()));
        assert_eq!(recent_generated_image_id(&path, "edit", false), None);
        assert_eq!(recent_generated_image_id(&path, "question", false), Some("generated".into()));
        assert_eq!(recent_generated_image_id(&path, "missing", true), None);
        let errored = vec![msg("generated", "ASSISTANT", "ERROR", true, true), edit.clone()];
        assert_eq!(recent_generated_image_id(&errored, "edit", true), None);
        let mut six_turns = vec![original.clone()];
        for i in 0..6 {
            six_turns.push(msg(&format!("answer-{i}"), "ASSISTANT", "DONE", false, false));
        }
        six_turns.push(edit);
        assert_eq!(recent_generated_image_id(&six_turns, "edit", true), None);
        // The latest user turn at index 0 has nothing before it.
        assert_eq!(recent_generated_image_id(&[question], "question", true), None);
        // Assistant message after latest user is not part of the look-back.
        let trailing = vec![original.clone(), msg("u", "USER", "DONE", false, false), original];
        assert_eq!(recent_generated_image_id(&trailing, "u", true), Some("generated".into()));
    }

    #[test]
    fn head_context_is_stable_prompt_without_dates() {
        assert_eq!(head_context_for_generated_image(false), "");
        let prompt = head_context_for_generated_image(true);
        assert!(prompt.starts_with("The user refers to an image generated earlier"));
        assert!(prompt.contains("Do not claim to have seen the image"));
        assert!(!prompt.chars().any(|c| c.is_ascii_digit()));
        assert_eq!(prompt, head_context_for_generated_image(true));
    }
}
