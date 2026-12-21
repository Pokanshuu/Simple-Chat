//! Input composer layout recipes. The host owns text editing and IME; this module decides chrome and panel geometry.
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum InputStyle {
    #[default]
    Simple,
    #[serde(alias = "deepseek")]
    DeepSeek,
    #[serde(alias = "chatgpt")]
    ChatGpt,
    Claude,
}
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum ComposerPanel {
    #[default]
    None,
    Tools,
    Thinking,
    Attachments,
    Settings,
    Statistics,
}
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ComposerLayoutInput {
    pub style: InputStyle,
    pub width_dp: f32,
    pub text_lines: u32,
    pub expanded: bool,
    pub panel: ComposerPanel,
    pub has_attachments: bool,
    pub generating: bool,
}
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ComposerLayout {
    pub horizontal_padding_dp: f32,
    pub vertical_padding_dp: f32,
    pub corner_radius_dp: f32,
    pub min_editor_height_dp: f32,
    pub max_editor_height_dp: f32,
    pub toolbar_height_dp: f32,
    pub panel_gap_dp: f32,
    pub show_tools_row: bool,
    pub show_attachment_button: bool,
    pub show_stop_button: bool,
    pub panel: ComposerPanel,
}
impl ComposerLayoutInput {
    pub fn resolve(self) -> ComposerLayout {
        let narrow = self.width_dp.is_finite() && self.width_dp < 380.;
        let mut x = match self.style {
            InputStyle::Simple => ComposerLayout {
                horizontal_padding_dp: 16.,
                vertical_padding_dp: 12.,
                corner_radius_dp: 24.,
                min_editor_height_dp: 26.,
                max_editor_height_dp: 160.,
                toolbar_height_dp: 40.,
                panel_gap_dp: 6.,
                show_tools_row: true,
                show_attachment_button: true,
                show_stop_button: self.generating,
                panel: self.panel,
            },
            InputStyle::DeepSeek => ComposerLayout {
                horizontal_padding_dp: 12.,
                vertical_padding_dp: 9.,
                corner_radius_dp: 22.,
                min_editor_height_dp: 28.,
                max_editor_height_dp: 176.,
                toolbar_height_dp: 38.,
                panel_gap_dp: 4.,
                show_tools_row: true,
                show_attachment_button: true,
                show_stop_button: self.generating,
                panel: self.panel,
            },
            InputStyle::ChatGpt => ComposerLayout {
                horizontal_padding_dp: 16.,
                vertical_padding_dp: 12.,
                corner_radius_dp: 28.,
                min_editor_height_dp: 28.,
                max_editor_height_dp: 184.,
                toolbar_height_dp: 42.,
                panel_gap_dp: 8.,
                show_tools_row: false,
                show_attachment_button: true,
                show_stop_button: self.generating,
                panel: self.panel,
            },
            InputStyle::Claude => ComposerLayout {
                horizontal_padding_dp: 18.,
                vertical_padding_dp: 11.,
                corner_radius_dp: 18.,
                min_editor_height_dp: 30.,
                max_editor_height_dp: 190.,
                toolbar_height_dp: 40.,
                panel_gap_dp: 8.,
                show_tools_row: false,
                show_attachment_button: true,
                show_stop_button: self.generating,
                panel: self.panel,
            },
        };
        if narrow {
            x.horizontal_padding_dp = (x.horizontal_padding_dp - 2.).max(8.);
            x.max_editor_height_dp = x.max_editor_height_dp.min(144.);
            x.toolbar_height_dp = x.toolbar_height_dp.min(38.);
        }
        x.show_attachment_button |= self.has_attachments;
        if !self.expanded && self.text_lines <= 1 {
            x.max_editor_height_dp = x.max_editor_height_dp.min(96.);
        }
        x
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    fn i(s: InputStyle) -> ComposerLayoutInput {
        ComposerLayoutInput {
            style: s,
            width_dp: 420.,
            text_lines: 2,
            expanded: false,
            panel: ComposerPanel::None,
            has_attachments: false,
            generating: false,
        }
    }
    #[test]
    fn styles_change_recipes() {
        let a = i(InputStyle::Simple).resolve();
        let b = i(InputStyle::DeepSeek).resolve();
        let c = i(InputStyle::ChatGpt).resolve();
        let d = i(InputStyle::Claude).resolve();
        assert!(a.corner_radius_dp > d.corner_radius_dp);
        assert!(c.horizontal_padding_dp > b.horizontal_padding_dp);
        assert_eq!(a.show_attachment_button, b.show_attachment_button);
        assert_eq!(c.show_tools_row, d.show_tools_row);
    }
    #[test]
    fn compact_is_bounded() {
        let x = ComposerLayoutInput {
            width_dp: 320.,
            text_lines: 1,
            expanded: false,
            panel: ComposerPanel::Tools,
            has_attachments: true,
            generating: true,
            ..i(InputStyle::ChatGpt)
        }
        .resolve();
        assert!(
            x.horizontal_padding_dp >= 8.
                && x.max_editor_height_dp <= 96.
                && x.show_attachment_button
                && x.show_stop_button
        );
        assert_eq!(x.panel, ComposerPanel::Tools);
    }
}
