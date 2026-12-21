//! Message-list policy shared by virtualized renderers.
use serde::{Deserialize, Serialize};
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct VirtualWindow {
    pub first: usize,
    pub last: usize,
    pub overscan: usize,
}
impl VirtualWindow {
    pub fn calculate(
        total: usize,
        first_visible: usize,
        visible_count: usize,
        overscan: usize,
    ) -> Self {
        if total == 0 {
            return Self {
                first: 0,
                last: 0,
                overscan,
            };
        }
        let first = first_visible.saturating_sub(overscan).min(total - 1);
        let last = first_visible
            .saturating_add(visible_count)
            .saturating_add(overscan)
            .min(total);
        Self {
            first,
            last,
            overscan,
        }
    }
    pub fn contains(self, index: usize) -> bool {
        index >= self.first && index < self.last
    }
}
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FollowState {
    pub remaining_px: f32,
    pub frame_ns: i64,
    pub user_detached: bool,
    pub can_scroll_forward: bool,
}
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum FollowAction {
    None,
    ScrollBy(f32),
    JumpToEnd,
}
pub fn follow_action(s: FollowState) -> FollowAction {
    if s.user_detached || !s.can_scroll_forward {
        return FollowAction::None;
    }
    if !s.remaining_px.is_finite() {
        return FollowAction::JumpToEnd;
    }
    if s.remaining_px <= 1. {
        return FollowAction::ScrollBy(s.remaining_px.max(0.));
    }
    let ms = (s.frame_ns as f64 / 1e6).clamp(1., 32.);
    FollowAction::ScrollBy((s.remaining_px as f64 * -(-ms / 38.).exp_m1()) as f32)
}
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ScrollPreview {
    pub row: usize,
    pub fraction: f32,
}
pub fn preview_target(fraction: f32, total_rows: usize) -> Option<ScrollPreview> {
    if total_rows == 0 || !fraction.is_finite() {
        return None;
    }
    let fraction = fraction.clamp(0., 1.);
    Some(ScrollPreview {
        row: ((fraction * (total_rows - 1) as f32).round() as usize).min(total_rows - 1),
        fraction,
    })
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn window_has_overscan() {
        let w = VirtualWindow::calculate(100, 50, 10, 3);
        assert_eq!((w.first, w.last), (47, 63));
        assert!(w.contains(50) && !w.contains(63));
        assert_eq!(VirtualWindow::calculate(0, 10, 2, 3).last, 0);
    }
    #[test]
    fn follow_preserves_detached() {
        assert!(matches!(
            follow_action(FollowState {
                remaining_px: 80.,
                frame_ns: 16_000_000,
                user_detached: true,
                can_scroll_forward: true
            }),
            FollowAction::None
        ));
        assert!(matches!(
            follow_action(FollowState {
                remaining_px: f32::INFINITY,
                frame_ns: 16_000_000,
                user_detached: false,
                can_scroll_forward: true
            }),
            FollowAction::JumpToEnd
        ));
        match follow_action(FollowState {
            remaining_px: 100.,
            frame_ns: 16_000_000,
            user_detached: false,
            can_scroll_forward: true,
        }) {
            FollowAction::ScrollBy(x) => assert!(x > 0. && x < 100.),
            _ => panic!(),
        }
    }
    #[test]
    fn preview_maps_fraction() {
        assert_eq!(
            preview_target(0.5, 11),
            Some(ScrollPreview {
                row: 5,
                fraction: 0.5
            })
        );
        assert!(preview_target(f32::NAN, 11).is_none());
    }
}
