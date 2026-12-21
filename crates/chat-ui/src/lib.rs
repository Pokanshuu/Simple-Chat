//! Application UI contracts. Components consume semantic tokens; a style changes
//! recipes rather than duplicating page code.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum StylePreset {
    #[default]
    Simple,
    Liquid,
    Fluent,
    Studio,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Appearance {
    #[default]
    Light,
    Dark,
    System,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Color(pub u32);
impl Color {
    pub const fn argb(value: u32) -> Self {
        Self(value)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct SemanticPalette {
    pub canvas: Color,
    pub surface: Color,
    pub surface_alt: Color,
    pub ink: Color,
    pub ink_muted: Color,
    pub line: Color,
    pub accent: Color,
    pub accent_soft: Color,
    pub user_message: Color,
    pub assistant_message: Color,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct ShapeTokens {
    pub window_radius: f32,
    pub surface_radius: f32,
    pub control_radius: f32,
    pub pill_radius: f32,
}
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct MotionTokens {
    pub press_ms: u32,
    pub surface_ms: u32,
}
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct StyleTokens {
    pub preset: StylePreset,
    pub appearance: Appearance,
    pub palette: SemanticPalette,
    pub shape: ShapeTokens,
    pub motion: MotionTokens,
    pub ripple: RippleSpec,
}

impl StyleTokens {
    pub fn simple(appearance: Appearance) -> Self {
        let dark = matches!(appearance, Appearance::Dark);
        Self {
            preset: StylePreset::Simple,
            appearance,
            palette: if dark {
                SemanticPalette {
                    canvas: Color(0xFF151619),
                    surface: Color(0xFF1F2024),
                    surface_alt: Color(0xFF292A30),
                    ink: Color(0xFFF7F7F8),
                    ink_muted: Color(0xFF9B9DA6),
                    line: Color(0xFF3A3B42),
                    accent: Color(0xFF6C83FF),
                    accent_soft: Color(0xFF252F5E),
                    user_message: Color(0xFF27335F),
                    assistant_message: Color(0xFF202126),
                }
            } else {
                SemanticPalette {
                    canvas: Color(0xFFFEFEFE),
                    surface: Color(0xFFFFFFFF),
                    surface_alt: Color(0xFFF7F7F8),
                    ink: Color(0xFF17181B),
                    ink_muted: Color(0xFF8E929B),
                    line: Color(0xFFECECEF),
                    accent: Color(0xFF4E6BFF),
                    accent_soft: Color(0xFFE7ECFF),
                    user_message: Color(0xFFE7ECFF),
                    assistant_message: Color(0xFFF7F7F8),
                }
            },
            shape: ShapeTokens {
                window_radius: 0.0,
                surface_radius: 28.0,
                control_radius: 18.0,
                pill_radius: 999.0,
            },
            motion: MotionTokens {
                press_ms: 120,
                surface_ms: 180,
            },
            ripple: RippleSpec::SIMPLE,
        }
    }

    pub fn resolve(preset: StylePreset, appearance: Appearance) -> Self {
        let mut tokens = Self::simple(appearance);
        tokens.preset = preset;
        match preset {
            StylePreset::Simple => tokens,
            StylePreset::Liquid => {
                tokens.shape.surface_radius = 24.0;
                tokens.ripple.alpha = 0.14;
                tokens.motion.surface_ms = 320;
                tokens
            }
            StylePreset::Fluent => {
                tokens.shape.surface_radius = 8.0;
                tokens.shape.control_radius = 6.0;
                tokens.ripple.alpha = 0.12;
                tokens
            }
            StylePreset::Studio => {
                tokens.shape.surface_radius = 10.0;
                tokens.shape.control_radius = 6.0;
                tokens.ripple.alpha = 0.20;
                tokens.motion.press_ms = 90;
                tokens
            }
        }
    }
}

pub mod composer;
pub mod composer_layout;
pub mod controls;
pub mod edge_sheet;
pub mod liquid;
pub mod message_list;
pub mod motion;
pub mod outline;
pub mod product;
pub mod ripple;
pub use composer_layout::{ComposerLayout, ComposerLayoutInput, ComposerPanel, InputStyle};
pub use controls::{
    ButtonActivation, ButtonFrame, ButtonShape, ButtonSpec, ButtonState, ButtonVisualState,
    MenuConfig, MenuLayout, MenuMove, MenuState, Point, PopupAlign, PopupConfig, PopupLayout,
    PopupPlacement, PopupSide, Rect, Size, SliderConfig, SliderState, SliderTrack, SliderUpdate,
    SwitchConfig, SwitchDragUpdate, SwitchFrame, SwitchRelease, SwitchState,
};
pub use message_list::{
    follow_action, preview_target, FollowAction, FollowState, ScrollPreview, VirtualWindow,
};
pub use ripple::{RippleFrame, RippleSpec};
