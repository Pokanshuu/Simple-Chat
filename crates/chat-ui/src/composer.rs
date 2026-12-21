//! Headless composer policy. The host owns the IME, selection and recording;
//! no message body crosses the bridge to decide which controls are visible.
#[derive(Clone, Copy, Debug, Default)]
pub struct ComposerState {
    pub has_text: bool,
    pub has_content: bool,
    pub attachments: usize,
    pub can_submit: bool,
    pub generating: bool,
    pub recording: bool,
    pub voice_available: bool,
    pub expanded: bool,
    pub focused: bool,
    pub lines: usize,
    pub thinking: bool,
    pub search: bool,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PrimaryAction {
    Disabled,
    Send,
    Stop,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ComposerView {
    pub primary: PrimaryAction,
    pub offer_expand: bool,
    pub offer_record: bool,
    pub tools_active: bool,
}
impl ComposerState {
    pub fn view(self) -> ComposerView {
        use PrimaryAction::*;
        let primary = if self.generating {
            Stop
        } else if self.can_submit && (self.has_content || self.attachments > 0) {
            Send
        } else {
            Disabled
        };
        ComposerView {
            primary,
            offer_expand: !self.recording && (self.expanded || (self.has_text && self.lines >= 4)),
            offer_record: self.voice_available && !self.has_text && !self.expanded && !self.focused,
            tools_active: self.thinking || self.search,
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn stop_wins_over_disabled_input() {
        for can_submit in [true, false] {
            for has_content in [true, false] {
                for attachments in [0, 1] {
                    let s = ComposerState {
                        can_submit,
                        has_content,
                        attachments,
                        ..Default::default()
                    };
                    assert_eq!(
                        s.view().primary == PrimaryAction::Send,
                        can_submit && (has_content || attachments > 0)
                    );
                    assert_eq!(
                        ComposerState {
                            generating: true,
                            ..s
                        }
                        .view()
                        .primary,
                        PrimaryAction::Stop
                    );
                }
            }
        }
    }
    #[test]
    fn whitespace_reserves_selection_gesture() {
        let s = ComposerState {
            voice_available: true,
            can_submit: true,
            ..Default::default()
        };
        assert!(s.view().offer_record);
        let spaces = ComposerState {
            has_text: true,
            lines: 4,
            ..s
        };
        assert!(!spaces.view().offer_record && spaces.view().offer_expand);
        assert_eq!(spaces.view().primary, PrimaryAction::Disabled);
        assert!(
            !ComposerState {
                recording: true,
                ..spaces
            }
            .view()
            .offer_expand
        );
        assert!(!ComposerState { focused: true, ..s }.view().offer_record);
        assert!(ComposerState { search: true, ..s }.view().tools_active);
    }
}
