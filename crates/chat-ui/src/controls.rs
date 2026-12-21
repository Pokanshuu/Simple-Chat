//! Reusable, platform-independent interaction models for Simple UI controls.
//!
//! These types deliberately stop at state, geometry and animation samples. A host
//! renderer owns pointer dispatch, drawing, haptics and frame scheduling.

use serde::{Deserialize, Serialize};

// -----------------------------------------------------------------------------
// Button
// -----------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ButtonShape {
    Circle,
    Capsule,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ButtonVisualState {
    /// Loading takes precedence so a busy button always communicates progress.
    Loading,
    /// Disabled takes precedence over all pointer states.
    Disabled,
    Pressed,
    Selected,
    Hovered,
    Focused,
    Idle,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ButtonActivation {
    Activate,
    IgnoredDisabled,
    IgnoredLoading,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct ButtonState {
    pub selected: bool,
    pub disabled: bool,
    pub loading: bool,
    pub pressed: bool,
    pub hovered: bool,
    pub focused: bool,
}

impl ButtonState {
    /// Resolve visual priority in one place so every button recipe behaves the same.
    ///
    /// The order is loading, disabled, pressed, selected, hovered, focused, idle.
    pub fn visual_state(self) -> ButtonVisualState {
        if self.loading {
            ButtonVisualState::Loading
        } else if self.disabled {
            ButtonVisualState::Disabled
        } else if self.pressed {
            ButtonVisualState::Pressed
        } else if self.selected {
            ButtonVisualState::Selected
        } else if self.hovered {
            ButtonVisualState::Hovered
        } else if self.focused {
            ButtonVisualState::Focused
        } else {
            ButtonVisualState::Idle
        }
    }

    pub fn activation(self) -> ButtonActivation {
        if self.loading {
            ButtonActivation::IgnoredLoading
        } else if self.disabled {
            ButtonActivation::IgnoredDisabled
        } else {
            ButtonActivation::Activate
        }
    }

    pub fn is_interactive(self) -> bool {
        matches!(self.activation(), ButtonActivation::Activate)
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ButtonSpec {
    pub shape: ButtonShape,
    pub state: ButtonState,
    pub press_scale: f32,
}

impl ButtonSpec {
    pub const fn circle(state: ButtonState) -> Self {
        Self {
            shape: ButtonShape::Circle,
            state,
            press_scale: 0.96,
        }
    }

    pub const fn capsule(state: ButtonState) -> Self {
        Self {
            shape: ButtonShape::Capsule,
            state,
            press_scale: 0.98,
        }
    }

    /// Fit the visual surface within the host slot. The touch target may be larger.
    pub fn surface(self, slot: Rect) -> Rect {
        match self.shape {
            ButtonShape::Capsule => slot,
            ButtonShape::Circle => {
                let diameter = slot.width.min(slot.height);
                Rect::new(
                    slot.center_x() - diameter * 0.5,
                    slot.center_y() - diameter * 0.5,
                    diameter,
                    diameter,
                )
            }
        }
    }

    /// A renderer-ready snapshot. Loading and disabled never receive a pressed scale.
    pub fn frame(self) -> ButtonFrame {
        let visual_state = self.state.visual_state();
        let scale =
            if matches!(visual_state, ButtonVisualState::Pressed) && self.press_scale.is_finite() {
                self.press_scale.clamp(0.75, 1.0)
            } else {
                1.0
            };
        ButtonFrame {
            shape: self.shape,
            visual_state,
            activation: self.state.activation(),
            selected: self.state.selected,
            show_spinner: self.state.loading,
            scale,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ButtonFrame {
    pub shape: ButtonShape,
    pub visual_state: ButtonVisualState,
    pub activation: ButtonActivation,
    pub selected: bool,
    pub show_spinner: bool,
    pub scale: f32,
}

// -----------------------------------------------------------------------------
// Slider
// -----------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SliderConfig {
    pub min: f32,
    pub max: f32,
    /// A `None` step gives a continuous slider. A step enables local magnetic
    /// snapping near each tick without making the whole slider quantized.
    pub step: Option<f32>,
    /// Fraction of one step within which a value is pulled to the tick.
    pub snap_threshold: f32,
}

impl SliderConfig {
    pub const fn continuous(min: f32, max: f32) -> Self {
        Self {
            min,
            max,
            step: None,
            snap_threshold: 0.22,
        }
    }

    pub const fn stepped(min: f32, max: f32, step: f32) -> Self {
        Self {
            min,
            max,
            step: Some(step),
            snap_threshold: 0.22,
        }
    }

    fn bounds(self) -> (f32, f32) {
        if self.min.is_finite() && (self.max - self.min).is_finite() && self.max >= self.min {
            (self.min, self.max)
        } else {
            (0.0, 1.0)
        }
    }

    fn normalize(self, value: f32) -> f32 {
        let (min, max) = self.bounds();
        if max <= min {
            0.0
        } else {
            ((value - min) / (max - min)).clamp(0.0, 1.0)
        }
    }

    fn denormalize(self, fraction: f32) -> f32 {
        let (min, max) = self.bounds();
        min + (max - min) * fraction.clamp(0.0, 1.0)
    }

    fn snap(self, value: f32) -> (f32, bool) {
        let (min, max) = self.bounds();
        let value = if value.is_finite() {
            value.clamp(min, max)
        } else {
            min
        };
        let Some(step) = self.step.filter(|step| step.is_finite() && *step > 0.0) else {
            return (value.clamp(min, max), false);
        };
        let tick = ((value - min) / step).round();
        // Both endpoints are ticks, including a short last interval.
        let regular = (min + tick * step).clamp(min, max);
        let snapped = if max - value < (regular - value).abs() {
            max
        } else {
            regular
        };
        let threshold = step.min(max - min) * self.snap_threshold.clamp(0.0, 0.5);
        if (snapped - value).abs() <= threshold {
            (snapped, true)
        } else {
            (value.clamp(min, max), false)
        }
    }

    pub fn value_at(self, position: f32, track: SliderTrack) -> SliderUpdate {
        let fraction = track.fraction_at(position);
        let raw = self.denormalize(fraction);
        let (value, snapped) = self.snap(raw);
        SliderUpdate {
            value,
            snapped,
            entered_tick: false,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SliderTrack {
    pub start: f32,
    pub end: f32,
}

impl SliderTrack {
    pub const fn new(start: f32, end: f32) -> Self {
        Self { start, end }
    }

    fn valid(self) -> bool {
        (self.end - self.start).is_finite() && self.end > self.start
    }

    fn fraction_at(self, position: f32) -> f32 {
        if !self.valid() || !position.is_finite() {
            return 0.0;
        }
        ((position - self.start) / (self.end - self.start)).clamp(0.0, 1.0)
    }

    pub fn position_at(self, fraction: f32) -> f32 {
        self.start + (self.end - self.start) * fraction.clamp(0.0, 1.0)
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SliderUpdate {
    pub value: f32,
    /// True for every sample inside the magnetic region.
    pub snapped: bool,
    /// Haptic cue emitted once per tick entry, including direct tick-to-tick jumps.
    pub entered_tick: bool,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SliderState {
    pub config: SliderConfig,
    pub value: f32,
    pub dragging: bool,
    pub last_snapped: bool,
    drag_start: f32,
}

impl SliderState {
    pub fn new(config: SliderConfig, value: f32) -> Self {
        let (value, last_snapped) = config.snap(value);
        Self {
            config,
            value,
            dragging: false,
            last_snapped,
            drag_start: value,
        }
    }

    pub fn fraction(self) -> f32 {
        self.config.normalize(self.value)
    }

    fn current(&self) -> SliderUpdate {
        SliderUpdate {
            value: self.value,
            snapped: self.last_snapped,
            entered_tick: false,
        }
    }

    pub fn begin_drag(&mut self, position: f32, track: SliderTrack) -> SliderUpdate {
        if self.dragging || !track.valid() || !position.is_finite() {
            return self.current();
        }
        self.drag_start = self.value;
        self.dragging = true;
        self.drag_to(position, track)
    }

    pub fn drag_to(&mut self, position: f32, track: SliderTrack) -> SliderUpdate {
        if !self.dragging || !track.valid() || !position.is_finite() {
            return self.current();
        }
        let mut update = self.config.value_at(position, track);
        update.entered_tick = update.snapped && (!self.last_snapped || self.value != update.value);
        self.value = update.value;
        self.last_snapped = update.snapped;
        update
    }

    pub fn end_drag(&mut self) {
        self.dragging = false;
    }

    pub fn cancel_drag(&mut self) {
        if self.dragging {
            self.set_value(self.drag_start);
        }
    }

    /// Programmatic changes supersede an active gesture without a haptic cue.
    pub fn set_value(&mut self, value: f32) -> SliderUpdate {
        if value.is_finite() {
            self.dragging = false;
            (self.value, self.last_snapped) = self.config.snap(value);
        }
        self.current()
    }
}

// -----------------------------------------------------------------------------
// Switch
// -----------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SwitchConfig {
    pub transition_ms: u32,
    pub on_threshold: f32,
}

impl Default for SwitchConfig {
    fn default() -> Self {
        Self {
            transition_ms: 180,
            on_threshold: 0.5,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SwitchDragUpdate {
    pub position: f32,
    /// True only on the frame where the thumb crosses the toggle threshold.
    pub crossed_threshold: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SwitchRelease {
    pub checked: bool,
    pub changed: bool,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SwitchFrame {
    pub checked: bool,
    pub position: f32,
    pub dragging: bool,
    pub transitioning: bool,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SwitchState {
    pub config: SwitchConfig,
    pub checked: bool,
    pub position: f32,
    pub dragging: bool,
    drag_offset: f32,
    transition_from: f32,
    transition_elapsed_ms: u32,
    target_position: f32,
    track_start: f32,
    track_end: f32,
}

impl SwitchState {
    pub fn new(config: SwitchConfig, checked: bool) -> Self {
        let position = if checked { 1.0 } else { 0.0 };
        Self {
            config,
            checked,
            position,
            dragging: false,
            drag_offset: 0.0,
            transition_from: position,
            transition_elapsed_ms: config.transition_ms,
            target_position: position,
            track_start: 0.0,
            track_end: 1.0,
        }
    }

    pub fn set_checked(&mut self, checked: bool) {
        // Repeated state from the host must not rewind an animation or a drag.
        if self.checked != checked {
            self.dragging = false;
            self.checked = checked;
            self.start_transition(if checked { 1.0 } else { 0.0 });
        }
    }

    pub fn cancel_drag(&mut self) {
        if self.dragging {
            self.dragging = false;
            self.start_transition(if self.checked { 1.0 } else { 0.0 });
        }
    }

    pub fn begin_drag(&mut self, pointer: f32, track: SliderTrack) -> bool {
        if self.dragging || !pointer.is_finite() || !track.valid() {
            return false;
        }
        self.dragging = true;
        self.track_start = track.start;
        self.track_end = track.end;
        let thumb = track.position_at(self.position);
        self.drag_offset = pointer - thumb;
        self.transition_elapsed_ms = self.config.transition_ms;
        true
    }

    pub fn drag_to(&mut self, pointer: f32) -> SwitchDragUpdate {
        if !self.dragging || !pointer.is_finite() {
            return SwitchDragUpdate {
                position: self.position,
                crossed_threshold: false,
            };
        }
        let previous = self.position >= self.threshold();
        let position = ((pointer - self.drag_offset - self.track_start)
            / (self.track_end - self.track_start))
            .clamp(0.0, 1.0);
        self.position = position;
        self.target_position = position;
        let current = self.position >= self.threshold();
        SwitchDragUpdate {
            position,
            crossed_threshold: previous != current,
        }
    }

    pub fn end_drag(&mut self) -> SwitchRelease {
        if !self.dragging {
            return SwitchRelease {
                checked: self.checked,
                changed: false,
            };
        }
        let old = self.checked;
        self.dragging = false;
        let checked = self.position >= self.threshold();
        self.checked = checked;
        self.start_transition(if checked { 1.0 } else { 0.0 });
        SwitchRelease {
            checked,
            changed: old != checked,
        }
    }

    /// Advance the settle animation. The host should request another frame while
    /// `frame().transitioning` remains true.
    pub fn tick(&mut self, elapsed_ms: u32) -> SwitchFrame {
        if !self.dragging && self.position != self.target_position {
            self.transition_elapsed_ms = self.transition_elapsed_ms.saturating_add(elapsed_ms);
            let duration = self.config.transition_ms.max(1);
            let t = (self.transition_elapsed_ms as f32 / duration as f32).clamp(0.0, 1.0);
            let eased = t * t * (3.0 - 2.0 * t);
            self.position =
                self.transition_from + (self.target_position - self.transition_from) * eased;
            if t >= 1.0 {
                self.position = self.target_position;
            }
        }
        self.frame()
    }

    pub fn frame(self) -> SwitchFrame {
        SwitchFrame {
            checked: self.checked,
            position: self.position.clamp(0.0, 1.0),
            dragging: self.dragging,
            transitioning: !self.dragging && self.position != self.target_position,
        }
    }

    fn threshold(self) -> f32 {
        let threshold = self.config.on_threshold;
        if threshold > 0.0 && threshold <= 1.0 {
            threshold
        } else {
            0.5
        }
    }

    fn start_transition(&mut self, target: f32) {
        if self.config.transition_ms == 0 {
            self.position = target;
        }
        self.transition_from = self.position;
        self.target_position = target;
        self.transition_elapsed_ms = 0;
    }
}

// -----------------------------------------------------------------------------
// Menu state
// -----------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MenuMove {
    Previous,
    Next,
    First,
    Last,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MenuState {
    pub open: bool,
    pub item_count: usize,
    pub highlighted: Option<usize>,
}

impl MenuState {
    pub const fn new(item_count: usize) -> Self {
        Self {
            open: false,
            item_count,
            highlighted: None,
        }
    }

    pub fn open(&mut self) -> Option<usize> {
        self.open = true;
        if self.item_count == 0 {
            self.highlighted = None;
        } else {
            self.highlighted = Some(self.highlighted.unwrap_or(0).min(self.item_count - 1));
        }
        self.highlighted
    }

    pub fn close(&mut self) {
        self.open = false;
        self.highlighted = None;
    }

    pub fn hover(&mut self, index: usize) -> bool {
        if self.open && index < self.item_count {
            self.highlighted = Some(index);
            true
        } else {
            false
        }
    }

    pub fn move_highlight(&mut self, movement: MenuMove) -> Option<usize> {
        if !self.open || self.item_count == 0 {
            return None;
        }
        let current = self.highlighted.unwrap_or(0).min(self.item_count - 1);
        let index = match movement {
            MenuMove::Previous => current.saturating_sub(1),
            MenuMove::Next => (current + 1).min(self.item_count - 1),
            MenuMove::First => 0,
            MenuMove::Last => self.item_count - 1,
        };
        self.highlighted = Some(index);
        self.highlighted
    }

    pub fn activate(&self) -> Option<usize> {
        if self.open {
            self.highlighted.filter(|&index| index < self.item_count)
        } else {
            None
        }
    }
}

// -----------------------------------------------------------------------------
// Popup / menu placement
// -----------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Point {
    pub x: f32,
    pub y: f32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Size {
    pub width: f32,
    pub height: f32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
}

impl Rect {
    pub const fn new(x: f32, y: f32, width: f32, height: f32) -> Self {
        Self {
            x,
            y,
            width,
            height,
        }
    }

    pub fn right(self) -> f32 {
        self.x + self.width
    }

    pub fn bottom(self) -> f32 {
        self.y + self.height
    }

    pub fn center_x(self) -> f32 {
        self.x + self.width * 0.5
    }

    pub fn center_y(self) -> f32 {
        self.y + self.height * 0.5
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum PopupSide {
    Below,
    Above,
    Right,
    Left,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum PopupAlign {
    Start,
    Center,
    End,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct PopupPlacement {
    pub side: PopupSide,
    pub align: PopupAlign,
}

impl PopupPlacement {
    pub const BELOW_START: Self = Self {
        side: PopupSide::Below,
        align: PopupAlign::Start,
    };

    pub const fn opposite(self) -> Self {
        Self {
            side: match self.side {
                PopupSide::Below => PopupSide::Above,
                PopupSide::Above => PopupSide::Below,
                PopupSide::Right => PopupSide::Left,
                PopupSide::Left => PopupSide::Right,
            },
            align: self.align,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PopupConfig {
    pub size: Size,
    pub placement: PopupPlacement,
    pub offset: f32,
    pub viewport_margin: f32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MenuConfig {
    pub width: f32,
    pub row_height: f32,
    pub item_count: usize,
    pub max_visible_items: usize,
    pub placement: PopupPlacement,
    pub offset: f32,
    pub viewport_margin: f32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MenuLayout {
    pub popup: PopupLayout,
    pub visible_items: usize,
}

impl MenuConfig {
    pub fn layout(self, anchor: Rect, viewport: Rect) -> Option<MenuLayout> {
        let visible_items = self.item_count.min(self.max_visible_items);
        if visible_items == 0
            || !self.width.is_finite()
            || !self.row_height.is_finite()
            || self.width <= 0.0
            || self.row_height <= 0.0
        {
            return None;
        }
        let popup = PopupConfig {
            size: Size {
                width: self.width,
                height: self.row_height * visible_items as f32,
            },
            placement: self.placement,
            offset: self.offset,
            viewport_margin: self.viewport_margin,
        }
        .layout(anchor, viewport)?;
        // Count only fully visible rows after the popup has been constrained.
        let visible_items =
            visible_items.min((popup.rect.height / self.row_height).floor() as usize);
        Some(MenuLayout {
            popup,
            visible_items,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PopupLayout {
    pub rect: Rect,
    pub placement: PopupPlacement,
    pub flipped: bool,
    /// Normalized transform origin for scale/fade animation.
    pub animation_pivot: Point,
}

impl PopupConfig {
    pub fn layout(self, anchor: Rect, viewport: Rect) -> Option<PopupLayout> {
        if [
            anchor.x,
            anchor.y,
            anchor.width,
            anchor.height,
            viewport.x,
            viewport.y,
            viewport.width,
            viewport.height,
            self.size.width,
            self.size.height,
            anchor.right(),
            anchor.bottom(),
            viewport.right(),
            viewport.bottom(),
            self.offset,
            self.viewport_margin,
        ]
        .iter()
        .any(|value| !value.is_finite())
            || anchor.width < 0.0
            || anchor.height < 0.0
            || viewport.width <= 0.0
            || viewport.height <= 0.0
            || self.size.width <= 0.0
            || self.size.height <= 0.0
        {
            return None;
        }

        let margin = self.viewport_margin.max(0.0);
        let safe = Rect::new(
            viewport.x + margin,
            viewport.y + margin,
            (viewport.width - margin * 2.0).max(0.0),
            (viewport.height - margin * 2.0).max(0.0),
        );
        if safe.width <= 0.0 || safe.height <= 0.0 {
            return None;
        }
        let width = self.size.width.min(safe.width);
        let height = self.size.height.min(safe.height);
        let size = Size { width, height };
        let preferred = self.placement;
        let opposite = preferred.opposite();
        // Cross-axis overflow can be corrected by sliding alone. Only flip if
        // the requested side runs out of room along the opening direction.
        let extent = match preferred.side {
            PopupSide::Above | PopupSide::Below => height,
            PopupSide::Left | PopupSide::Right => width,
        };
        let room = available_space(anchor, preferred.side, safe);
        let placement =
            if room < extent + self.offset && available_space(anchor, opposite.side, safe) > room {
                opposite
            } else {
                preferred
            };

        let raw = candidate(anchor, size, placement, self.offset);
        let rect = clamp_to(raw, safe);
        let pivot = animation_pivot(anchor, rect, placement);
        Some(PopupLayout {
            rect,
            placement,
            flipped: placement != preferred,
            animation_pivot: pivot,
        })
    }
}

fn candidate(anchor: Rect, size: Size, placement: PopupPlacement, offset: f32) -> Rect {
    match placement.side {
        PopupSide::Below => Rect::new(
            aligned_x(anchor, size.width, placement.align),
            anchor.bottom() + offset,
            size.width,
            size.height,
        ),
        PopupSide::Above => Rect::new(
            aligned_x(anchor, size.width, placement.align),
            anchor.y - offset - size.height,
            size.width,
            size.height,
        ),
        PopupSide::Right => Rect::new(
            anchor.right() + offset,
            aligned_y(anchor, size.height, placement.align),
            size.width,
            size.height,
        ),
        PopupSide::Left => Rect::new(
            anchor.x - offset - size.width,
            aligned_y(anchor, size.height, placement.align),
            size.width,
            size.height,
        ),
    }
}

fn aligned_x(anchor: Rect, width: f32, align: PopupAlign) -> f32 {
    match align {
        PopupAlign::Start => anchor.x,
        PopupAlign::Center => anchor.center_x() - width * 0.5,
        PopupAlign::End => anchor.right() - width,
    }
}

fn aligned_y(anchor: Rect, height: f32, align: PopupAlign) -> f32 {
    match align {
        PopupAlign::Start => anchor.y,
        PopupAlign::Center => anchor.center_y() - height * 0.5,
        PopupAlign::End => anchor.bottom() - height,
    }
}

fn available_space(anchor: Rect, side: PopupSide, viewport: Rect) -> f32 {
    match side {
        PopupSide::Below => (viewport.bottom() - anchor.bottom()).max(0.0),
        PopupSide::Above => (anchor.y - viewport.y).max(0.0),
        PopupSide::Right => (viewport.right() - anchor.right()).max(0.0),
        PopupSide::Left => (anchor.x - viewport.x).max(0.0),
    }
}

fn clamp_to(rect: Rect, viewport: Rect) -> Rect {
    Rect::new(
        rect.x
            .clamp(viewport.x, (viewport.right() - rect.width).max(viewport.x)),
        rect.y.clamp(
            viewport.y,
            (viewport.bottom() - rect.height).max(viewport.y),
        ),
        rect.width,
        rect.height,
    )
}

fn animation_pivot(anchor: Rect, popup: Rect, placement: PopupPlacement) -> Point {
    let anchor_x = match placement.align {
        PopupAlign::Start => anchor.x,
        PopupAlign::Center => anchor.center_x(),
        PopupAlign::End => anchor.right(),
    };
    let anchor_y = match placement.align {
        PopupAlign::Start => anchor.y,
        PopupAlign::Center => anchor.center_y(),
        PopupAlign::End => anchor.bottom(),
    };
    let (x, y) = match placement.side {
        PopupSide::Below => (anchor_x, popup.y),
        PopupSide::Above => (anchor_x, popup.bottom()),
        PopupSide::Right => (popup.x, anchor_y),
        PopupSide::Left => (popup.right(), anchor_y),
    };
    Point {
        x: ((x - popup.x) / popup.width).clamp(0.0, 1.0),
        y: ((y - popup.y) / popup.height).clamp(0.0, 1.0),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn approx(left: f32, right: f32) {
        assert!((left - right).abs() < 0.0001, "{left} != {right}");
    }

    #[test]
    fn button_status_priority_and_activation_are_consistent() {
        let state = ButtonState {
            selected: true,
            disabled: true,
            loading: true,
            pressed: true,
            hovered: true,
            focused: true,
        };
        let frame = ButtonSpec::capsule(state).frame();
        assert_eq!(frame.shape, ButtonShape::Capsule);
        assert_eq!(frame.visual_state, ButtonVisualState::Loading);
        assert_eq!(frame.activation, ButtonActivation::IgnoredLoading);
        assert!(frame.show_spinner);
        assert_eq!(frame.scale, 1.0);

        let pressed = ButtonSpec::circle(ButtonState {
            pressed: true,
            ..ButtonState::default()
        })
        .frame();
        assert_eq!(pressed.visual_state, ButtonVisualState::Pressed);
        assert!(pressed.scale < 1.0);

        let disabled = ButtonState {
            disabled: true,
            pressed: true,
            ..ButtonState::default()
        };
        assert_eq!(disabled.visual_state(), ButtonVisualState::Disabled);
        assert!(!disabled.is_interactive());
    }

    #[test]
    fn slider_clamps_and_magnetically_snaps_near_ticks() {
        let config = SliderConfig::stepped(0.0, 100.0, 10.0);
        let track = SliderTrack::new(20.0, 220.0);
        let near = config.value_at(137.0, track);
        approx(near.value, 60.0);
        assert!(near.snapped);

        let between = config.value_at(151.0, track);
        approx(between.value, 65.5);
        assert!(!between.snapped);

        let outside = config.value_at(-100.0, track);
        approx(outside.value, 0.0);
        let mut state = SliderState::new(config, 50.0);
        state.begin_drag(220.0, track);
        assert_eq!(state.value, 100.0);
        state.end_drag();
        assert!(!state.dragging);
    }

    #[test]
    fn switch_drag_reports_threshold_and_settles_with_easing() {
        let mut switch = SwitchState::new(SwitchConfig::default(), false);
        let track = SliderTrack::new(10.0, 50.0);
        assert!(switch.begin_drag(10.0, track));
        assert!(!switch.drag_to(28.0).crossed_threshold);
        let crossed = switch.drag_to(40.0);
        assert!(crossed.crossed_threshold);
        let release = switch.end_drag();
        assert_eq!(
            release,
            SwitchRelease {
                checked: true,
                changed: true
            }
        );
        assert!(switch.frame().transitioning);
        switch.tick(90);
        assert!(switch.frame().position > 0.4);
        switch.tick(90);
        assert_eq!(switch.frame().position, 1.0);
        assert!(!switch.frame().transitioning);
    }

    #[test]
    fn switch_reverses_and_preserves_pointer_offset() {
        let mut switch = SwitchState::new(SwitchConfig::default(), true);
        let track = SliderTrack::new(100.0, 140.0);
        assert!(switch.begin_drag(140.0, track));
        let update = switch.drag_to(100.0);
        approx(update.position, 0.0);
        assert!(!switch.end_drag().checked);
    }

    #[test]
    fn popup_flips_above_when_below_would_leave_viewport() {
        let config = PopupConfig {
            size: Size {
                width: 120.0,
                height: 100.0,
            },
            placement: PopupPlacement::BELOW_START,
            offset: 8.0,
            viewport_margin: 8.0,
        };
        let layout = config
            .layout(
                Rect::new(100.0, 700.0, 40.0, 30.0),
                Rect::new(0.0, 0.0, 400.0, 800.0),
            )
            .unwrap();
        assert_eq!(layout.placement.side, PopupSide::Above);
        assert!(layout.flipped);
        assert!(layout.rect.bottom() <= 792.0);
        approx(layout.animation_pivot.y, 1.0);
    }

    #[test]
    fn popup_clamps_cross_axis_and_keeps_pivot_inside() {
        let config = PopupConfig {
            size: Size {
                width: 160.0,
                height: 80.0,
            },
            placement: PopupPlacement {
                side: PopupSide::Below,
                align: PopupAlign::End,
            },
            offset: 4.0,
            viewport_margin: 10.0,
        };
        let layout = config
            .layout(
                Rect::new(370.0, 100.0, 20.0, 20.0),
                Rect::new(0.0, 0.0, 400.0, 300.0),
            )
            .unwrap();
        assert!(layout.rect.x >= 10.0);
        assert!(layout.rect.right() <= 390.0);
        assert!((0.0..=1.0).contains(&layout.animation_pivot.x));
        assert_eq!(layout.placement.side, PopupSide::Below);
    }

    #[test]
    fn popup_flips_horizontal_side_when_needed() {
        let config = PopupConfig {
            size: Size {
                width: 100.0,
                height: 120.0,
            },
            placement: PopupPlacement {
                side: PopupSide::Right,
                align: PopupAlign::Center,
            },
            offset: 0.0,
            viewport_margin: 0.0,
        };
        let layout = config
            .layout(
                Rect::new(370.0, 200.0, 20.0, 20.0),
                Rect::new(0.0, 0.0, 400.0, 600.0),
            )
            .unwrap();
        assert_eq!(layout.placement.side, PopupSide::Left);
        approx(layout.animation_pivot.x, 1.0);
    }

    #[test]
    fn menu_navigation_is_bounded_and_activation_is_explicit() {
        let mut menu = MenuState::new(3);
        assert_eq!(menu.activate(), None);
        assert_eq!(menu.open(), Some(0));
        assert_eq!(menu.move_highlight(MenuMove::Previous), Some(0));
        assert_eq!(menu.move_highlight(MenuMove::Next), Some(1));
        assert_eq!(menu.move_highlight(MenuMove::Last), Some(2));
        assert!(menu.hover(1));
        assert_eq!(menu.activate(), Some(1));
        menu.close();
        assert_eq!(menu.activate(), None);
        assert!(!menu.hover(0));
    }

    #[test]
    fn menu_layout_uses_visible_rows_and_popup_flip() {
        let menu = MenuConfig {
            width: 180.0,
            row_height: 40.0,
            item_count: 10,
            max_visible_items: 4,
            placement: PopupPlacement::BELOW_START,
            offset: 6.0,
            viewport_margin: 8.0,
        };
        let layout = menu
            .layout(
                Rect::new(100.0, 700.0, 40.0, 30.0),
                Rect::new(0.0, 0.0, 400.0, 800.0),
            )
            .unwrap();
        assert_eq!(layout.visible_items, 4);
        assert_eq!(layout.popup.rect.height, 160.0);
        assert_eq!(layout.popup.placement.side, PopupSide::Above);
    }

    #[test]
    fn invalid_popup_geometry_is_rejected() {
        let config = PopupConfig {
            size: Size {
                width: 0.0,
                height: 10.0,
            },
            placement: PopupPlacement::BELOW_START,
            offset: 0.0,
            viewport_margin: 0.0,
        };
        assert!(config
            .layout(
                Rect::new(0.0, 0.0, 10.0, 10.0),
                Rect::new(0.0, 0.0, 100.0, 100.0)
            )
            .is_none());
    }

    #[test]
    fn selection_survives_press_and_circle_is_centered() {
        let slot = Rect::new(4., 8., 80., 40.);
        let mut state = ButtonState {
            selected: true,
            hovered: true,
            ..Default::default()
        };
        assert_eq!(state.visual_state(), ButtonVisualState::Selected);
        assert_eq!(ButtonSpec::capsule(state).surface(slot), slot);
        state.pressed = true;
        let button = ButtonSpec::circle(state);
        assert_eq!(button.surface(slot), Rect::new(24., 8., 40., 40.));
        assert_eq!(button.frame().visual_state, ButtonVisualState::Pressed);
        assert!(button.frame().selected);
    }

    #[test]
    fn slider_distinguishes_haptic_edges_from_snap_level() {
        let mut slider = SliderState::new(SliderConfig::stepped(0., 10., 3.), 4.);
        let track = SliderTrack::new(0., 100.);
        assert!(slider.begin_drag(31., track).entered_tick);
        assert!(!slider.drag_to(32., track).entered_tick);
        assert!(slider.drag_to(60., track).entered_tick);
        assert_eq!(slider.drag_to(99., track).value, 10.);
        assert_eq!(slider.drag_to(f32::NAN, track).value, 10.);
        slider.cancel_drag();
        assert_eq!(slider.drag_to(0., track).value, 4.);
        slider.begin_drag(15., SliderTrack::new(15., 15.));
        assert!(!slider.dragging);
    }

    #[test]
    fn switch_animation_survives_recomposition_and_cancellation() {
        let mut switch = SwitchState::new(SwitchConfig::default(), false);
        switch.set_checked(true);
        approx(switch.tick(90).position, 0.5);
        switch.set_checked(true);
        assert_eq!(switch.tick(90).position, 1.);
        assert!(switch.begin_drag(95., SliderTrack::new(0., 100.)));
        approx(switch.drag_to(35.).position, 0.4);
        switch.cancel_drag();
        assert!(!switch.end_drag().changed);
        assert_eq!(switch.drag_to(0.).position, 0.4);
        assert_eq!(switch.tick(180).position, 1.);
        switch.config.transition_ms = 0;
        switch.set_checked(false);
        assert_eq!(switch.frame().position, 0.);
        assert!(!switch.frame().transitioning);
    }

    #[test]
    fn cross_axis_clipping_does_not_flip_a_popup_that_fits_below() {
        let popup = PopupConfig {
            size: Size {
                width: 100.,
                height: 40.,
            },
            placement: PopupPlacement::BELOW_START,
            offset: 4.,
            viewport_margin: 10.,
        };
        let layout = popup
            .layout(
                Rect::new(270., 220., 10., 10.),
                Rect::new(0., 0., 300., 300.),
            )
            .unwrap();
        assert!(!layout.flipped);
        assert_eq!(layout.rect, Rect::new(190., 234., 100., 40.));
        approx(layout.animation_pivot.x, 0.8);
        assert_eq!(layout.animation_pivot.y, 0.);
    }

    #[test]
    fn menu_counts_complete_rows_and_rejects_stale_selection() {
        let cfg = MenuConfig {
            width: 80.,
            row_height: 40.,
            item_count: 5,
            max_visible_items: 5,
            placement: PopupPlacement::BELOW_START,
            offset: 0.,
            viewport_margin: 5.,
        };
        let layout = cfg
            .layout(Rect::new(10., 10., 0., 0.), Rect::new(0., 0., 100., 105.))
            .unwrap();
        assert_eq!(layout.visible_items, 2);
        let mut menu = MenuState::new(5);
        menu.open();
        menu.move_highlight(MenuMove::Last);
        menu.item_count = 2;
        assert_eq!(menu.activate(), None);
        assert_eq!(menu.move_highlight(MenuMove::First), Some(0));
    }
}
