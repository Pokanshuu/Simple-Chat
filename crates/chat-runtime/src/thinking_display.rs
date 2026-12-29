//! Thinking display policy migrated from data/ThinkingDisplaySettings.kt.
//!
//! Rust owns the pure policy rules: effective during/after when the master
//! switch is off, legacy `autoCollapseThinking` migration, default expansion
//! for streaming vs. settled reasoning, manual-override precedence, and the
//! "animate only short content" threshold (long reasoning expands instantly).
//! Kotlin keeps the `@Serializable` value type / Compose rendering.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ThinkingDuring {
    Full,
    Partial,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ThinkingAfter {
    Expand,
    Collapse,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ThinkingPolicy {
    pub expand: bool,
    pub during: ThinkingDuring,
    pub after: ThinkingAfter,
}

impl Default for ThinkingPolicy {
    fn default() -> Self {
        Self { expand: false, during: ThinkingDuring::Full, after: ThinkingAfter::Expand }
    }
}

pub fn effective_during(expand: bool, during: ThinkingDuring) -> ThinkingDuring {
    if expand { during } else { ThinkingDuring::Partial }
}

pub fn effective_after(expand: bool, after: ThinkingAfter) -> ThinkingAfter {
    if expand { after } else { ThinkingAfter::Collapse }
}

/// Legacy key: missing/true → default (off: tail + collapse); false → expanded
/// with partial during and keep-expanded after (old "manual uncollapse").
pub fn from_legacy_auto_collapse(auto_collapse: Option<bool>) -> ThinkingPolicy {
    match auto_collapse {
        None | Some(true) => ThinkingPolicy::default(),
        Some(false) => ThinkingPolicy {
            expand: true,
            during: ThinkingDuring::Partial,
            after: ThinkingAfter::Expand,
        },
    }
}

pub fn thinking_expanded_by_default(reasoning_streaming: bool, expand: bool, during: ThinkingDuring, after: ThinkingAfter) -> bool {
    if reasoning_streaming {
        effective_during(expand, during) == ThinkingDuring::Full
    } else {
        effective_after(expand, after) == ThinkingAfter::Expand
    }
}

pub fn resolve_thinking_expanded(
    override_value: Option<bool>,
    reasoning_streaming: bool,
    expand: bool,
    during: ThinkingDuring,
    after: ThinkingAfter,
) -> bool {
    override_value.unwrap_or_else(|| thinking_expanded_by_default(reasoning_streaming, expand, during, after))
}

/// Long text / taller-than-viewport content expands instantly to avoid
/// per-frame reflow jank; only short content animates the 220ms expand.
pub fn should_animate_thinking_expand(char_count: i32, content_height_px: i32, viewport_height_px: i32) -> bool {
    char_count < 4000 && content_height_px < viewport_height_px
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn master_switch_off_ignores_children() {
        let p = ThinkingPolicy { expand: false, during: ThinkingDuring::Full, after: ThinkingAfter::Expand };
        assert_eq!(effective_during(p.expand, p.during), ThinkingDuring::Partial);
        assert_eq!(effective_after(p.expand, p.after), ThinkingAfter::Collapse);
        let p2 = ThinkingPolicy { expand: false, during: ThinkingDuring::Partial, after: ThinkingAfter::Collapse };
        assert_eq!(effective_during(p2.expand, p2.during), ThinkingDuring::Partial);
        assert_eq!(effective_after(p2.expand, p2.after), ThinkingAfter::Collapse);
        // Master on: children decide each stage independently.
        assert_eq!(effective_during(true, ThinkingDuring::Full), ThinkingDuring::Full);
        assert_eq!(effective_after(true, ThinkingAfter::Expand), ThinkingAfter::Expand);
        assert_eq!(effective_during(true, ThinkingDuring::Partial), ThinkingDuring::Partial);
        assert_eq!(effective_after(true, ThinkingAfter::Collapse), ThinkingAfter::Collapse);
    }

    #[test]
    fn legacy_migration_maps_missing_true_and_false() {
        assert_eq!(from_legacy_auto_collapse(None), ThinkingPolicy::default());
        assert_eq!(from_legacy_auto_collapse(Some(true)), ThinkingPolicy::default());
        assert_eq!(
            from_legacy_auto_collapse(Some(false)),
            ThinkingPolicy { expand: true, during: ThinkingDuring::Partial, after: ThinkingAfter::Expand }
        );
    }

    #[test]
    fn expanded_defaults_follow_stage_and_override_wins() {
        // Default off: never expanded while streaming, collapsed after.
        assert!(!thinking_expanded_by_default(true, false, ThinkingDuring::Full, ThinkingAfter::Expand));
        assert!(!thinking_expanded_by_default(false, false, ThinkingDuring::Full, ThinkingAfter::Expand));
        // Master on: each phase independent.
        assert!(thinking_expanded_by_default(true, true, ThinkingDuring::Full, ThinkingAfter::Collapse));
        assert!(!thinking_expanded_by_default(true, true, ThinkingDuring::Partial, ThinkingAfter::Expand));
        assert!(thinking_expanded_by_default(false, true, ThinkingDuring::Partial, ThinkingAfter::Expand));
        assert!(!thinking_expanded_by_default(false, true, ThinkingDuring::Full, ThinkingAfter::Collapse));
        // Manual override beats any policy.
        assert!(resolve_thinking_expanded(Some(true), true, false, ThinkingDuring::Full, ThinkingAfter::Expand));
        assert!(!resolve_thinking_expanded(Some(false), false, true, ThinkingDuring::Full, ThinkingAfter::Expand));
        assert!(resolve_thinking_expanded(None, true, true, ThinkingDuring::Full, ThinkingAfter::Collapse));
    }

    #[test]
    fn animation_only_for_short_content_below_viewport() {
        assert!(should_animate_thinking_expand(3999, 100, 200));
        assert!(!should_animate_thinking_expand(4000, 100, 200));
        assert!(should_animate_thinking_expand(100, 199, 200));
        assert!(!should_animate_thinking_expand(100, 200, 200));
        assert!(!should_animate_thinking_expand(5000, 10, 200));
    }
}
