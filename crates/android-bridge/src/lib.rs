//! JNI only transfers values. No Activity, thread, credential or native handle is retained.
use chat_ui::motion;
use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jdouble, jfloat, jfloatArray, jint, jintArray, jlong, jstring};
use jni::JNIEnv;
use std::ptr::null_mut;

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_previewRow(
    _: JNIEnv,
    _: JObject,
    unit: jfloat,
    count: jint,
) -> jint {
    chat_ui::preview_target(unit, count.max(0) as usize).map_or(0, |p| p.row as jint)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_switchPosition(
    _: JNIEnv,
    _: JObject,
    origin: jfloat,
    distance: jfloat,
) -> jfloat {
    // Reconstruct the drag from its initial thumb position, never from the
    // previous frame. Reversing after overshoot keeps the original grip.
    let mut state = chat_ui::SwitchState::new(chat_ui::SwitchConfig::default(), origin >= 0.5);
    state.position = origin.clamp(0., 1.);
    state.begin_drag(0., chat_ui::SliderTrack::new(0., 1.));
    state.drag_to(distance).position
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_liquidGlassOptics(
    env: JNIEnv,
    _: JObject,
    dark: jboolean,
    strength: jfloat,
) -> jfloatArray {
    let optics = chat_ui::liquid::LiquidGlassOptics::resolve(dark != 0, strength);
    let values = [
        optics.frost,
        optics.opacity,
        optics.refraction,
        optics.rim,
        optics.bevel,
        optics.power,
        optics.dispersion,
        optics.saturation,
        optics.response_ms as f32,
    ];
    let Ok(out) = env.new_float_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_float_array_region(&out, 0, &values).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_fluentAcrylicRecipe(
    env: JNIEnv,
    _: JObject,
    dark: jboolean,
    strength: jfloat,
) -> jfloatArray {
    let values = chat_ui::liquid::LiquidGlassOptics::fluent_acrylic(dark != 0, strength);
    let Ok(out) = env.new_float_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_float_array_region(&out, 0, &values).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_sliderValue(
    _: JNIEnv,
    _: JObject,
    min: jfloat,
    max: jfloat,
    step: jfloat,
    position: jfloat,
    track_start: jfloat,
    track_end: jfloat,
) -> jfloat {
    let config = chat_ui::SliderConfig::stepped(min, max, step);
    config
        .value_at(position, chat_ui::SliderTrack::new(track_start, track_end))
        .value
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_followDecision(
    _: JNIEnv,
    _: JObject,
    remaining: jfloat,
    frame_ns: jlong,
    detached: jboolean,
    can_scroll_forward: jboolean,
) -> jfloat {
    match chat_ui::follow_action(chat_ui::FollowState {
        remaining_px: remaining,
        frame_ns,
        user_detached: detached != 0,
        can_scroll_forward: can_scroll_forward != 0,
    }) {
        chat_ui::FollowAction::None => -2.0,
        chat_ui::FollowAction::JumpToEnd => -1.0,
        chat_ui::FollowAction::ScrollBy(value) => value,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerLayout(
    env: JNIEnv,
    _: JObject,
    style: jint,
    width_dp: jfloat,
    lines: jint,
    expanded: jboolean,
    panel: jint,
    attachments: jboolean,
    generating: jboolean,
) -> jfloatArray {
    use chat_ui::{ComposerLayoutInput, ComposerPanel, InputStyle};
    let style = match style {
        1 => InputStyle::DeepSeek,
        2 => InputStyle::ChatGpt,
        3 => InputStyle::Claude,
        _ => InputStyle::Simple,
    };
    let panel = match panel {
        1 => ComposerPanel::Tools,
        2 => ComposerPanel::Thinking,
        3 => ComposerPanel::Attachments,
        4 => ComposerPanel::Settings,
        5 => ComposerPanel::Statistics,
        _ => ComposerPanel::None,
    };
    let layout = ComposerLayoutInput {
        style,
        width_dp,
        text_lines: lines.max(0) as u32,
        expanded: expanded != 0,
        panel,
        has_attachments: attachments != 0,
        generating: generating != 0,
    }
    .resolve();
    use chat_ui::composer_layout::ComposerAction;
    let mut values = [0.0; 12];
    values[..7].copy_from_slice(&[
        layout.horizontal_padding_dp,
        layout.vertical_padding_dp,
        layout.corner_radius_dp,
        layout.min_editor_height_dp,
        layout.max_editor_height_dp,
        layout.toolbar_height_dp,
        layout.panel_gap_dp,
    ]);
    for (slot, action) in values[7..].iter_mut().zip(layout.toolbar) {
        *slot = match action {
            ComposerAction::Settings => 0.,
            ComposerAction::Thinking => 1.,
            ComposerAction::Statistics => 2.,
            ComposerAction::Spacer => 3.,
            ComposerAction::Attach => 4.,
        };
    }
    let Ok(out) = env.new_float_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_float_array_region(&out, 0, &values).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

/// Shared popup placement and animation pivot. The host keeps its popup
/// window/bleed mechanics; Rust resolves the card geometry within that window.
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_popupLayout(
    env: JNIEnv,
    _: JObject,
    ax: jfloat,
    ay: jfloat,
    aw: jfloat,
    ah: jfloat,
    vw: jfloat,
    vh: jfloat,
    pw: jfloat,
    ph: jfloat,
    side: jint,
    align: jint,
    offset: jfloat,
    margin: jfloat,
) -> jfloatArray {
    use chat_ui::{PopupAlign, PopupConfig, PopupPlacement, PopupSide, Rect, Size};
    let side = match side {
        1 => PopupSide::Above,
        2 => PopupSide::Right,
        3 => PopupSide::Left,
        _ => PopupSide::Below,
    };
    let align = match align {
        1 => PopupAlign::Center,
        2 => PopupAlign::End,
        _ => PopupAlign::Start,
    };
    let Some(layout) = (PopupConfig {
        size: Size {
            width: pw,
            height: ph,
        },
        placement: PopupPlacement { side, align },
        offset,
        viewport_margin: margin,
    })
    .layout(Rect::new(ax, ay, aw, ah), Rect::new(0.0, 0.0, vw, vh)) else {
        return std::ptr::null_mut();
    };
    let values = [
        layout.rect.x,
        layout.rect.y,
        layout.animation_pivot.x,
        layout.animation_pivot.y,
        layout.flipped as u8 as f32,
        layout.placement.side as u8 as f32,
    ];
    let Ok(out) = env.new_float_array(values.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_float_array_region(&out, 0, &values).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

// ART may return a mixture of standard 4-byte UTF-8 and modified UTF-8
// for supplementary characters next to NUL. Read the original UTF-16 instead.
fn units(env: &JNIEnv, input: &JString) -> Option<Vec<u16>> {
    if input.is_null() {
        return None;
    }
    let raw = env.get_native_interface();
    // SAFETY: `input` is a live local java.lang.String from this JNI call. The
    // Java string is immutable; the buffer has exactly GetStringLength units.
    // GetStringRegion does not append a terminator or retain the buffer.
    unsafe {
        let len = (**raw).GetStringLength?(raw, input.as_raw());
        let mut data = vec![0u16; usize::try_from(len).ok()?];
        if len > 0 {
            (**raw).GetStringRegion?(raw, input.as_raw(), 0, len, data.as_mut_ptr());
        }
        if env.exception_check().ok()? {
            return None;
        }
        Some(data)
    }
}
fn string(env: &JNIEnv, input: &JString) -> Option<String> {
    Some(String::from_utf16_lossy(&units(env, input)?))
}
fn output(env: &JNIEnv, value: &str) -> jstring {
    env.new_string(value).map_or(null_mut(), |s| s.into_raw())
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_tokenWeight(
    env: JNIEnv,
    _: JObject,
    input: JString,
) -> jlong {
    units(&env, &input).map_or(-1, |s| chat_core::token_weight_utf16(s))
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_decodePayload(
    env: JNIEnv,
    _: JObject,
    input: JString,
) -> jstring {
    let Some(s) = string(&env, &input) else {
        return null_mut();
    };
    let events = chat_net::parse_payload(&s);
    // A failed JSON parse is isolated to this frame. No full request or API key crosses JNI.
    match serde_json::to_string(&events) {
        Ok(encoded) => output(&env, &encoded),
        Err(_) => null_mut(),
    }
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_renderRanges(
    env: JNIEnv,
    _: JObject,
    input: JString,
) -> jintArray {
    let Some(s) = string(&env, &input) else {
        return null_mut();
    };
    let ranges = chat_markdown::render_ranges(&s);
    let Ok(array) = env.new_int_array(ranges.len() as i32) else {
        return null_mut();
    };
    if !ranges.is_empty() && env.set_int_array_region(&array, 0, &ranges).is_err() {
        return null_mut();
    }
    array.into_raw()
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_preview(
    env: JNIEnv,
    _: JObject,
    input: JString,
    limit: jint,
) -> jstring {
    let Some(s) = string(&env, &input) else {
        return null_mut();
    };
    output(&env, &motion::preview(&s, limit.max(0) as usize))
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_followStep(
    _: JNIEnv,
    _: JObject,
    remaining: jfloat,
    elapsed: jlong,
) -> jfloat {
    motion::follow_step(remaining, elapsed)
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thumbFraction(
    _: JNIEnv,
    _: JObject,
    previous: jfloat,
    raw: jfloat,
    scrolling: jboolean,
    growing: jboolean,
) -> jfloat {
    motion::thumb_fraction(previous, raw, scrolling != 0, growing != 0)
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_revealCredit(
    _: JNIEnv,
    _: JObject,
    pending: jint,
    elapsed: jlong,
    fraction: jdouble,
) -> jdouble {
    motion::reveal_credit(pending, elapsed, fraction)
}
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_cooldown(
    _: JNIEnv,
    _: JObject,
    cost: jlong,
) -> jlong {
    motion::cooldown_ms(cost)
}

/// Input contains metadata only. Return indices into this exact Room snapshot,
/// so neither message bodies nor attachment payloads are copied over the bridge.
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_treeIndices(
    env: JNIEnv,
    _: JObject,
    input: JString,
    op: jint,
) -> jintArray {
    use chat_core::{message_tree as tree, MessageDeletionScope as Scope, MessageLight};
    use std::collections::{HashMap, HashSet};
    let Some(encoded) = string(&env, &input) else {
        return null_mut();
    };
    let Ok((rows, selected)) =
        serde_json::from_str::<(Vec<MessageLight>, HashSet<String>)>(&encoded)
    else {
        return null_mut();
    };
    let indices: Vec<i32> = match op {
        0 | 1 => {
            let path = if op == 0 {
                tree::active_path(&rows)
            } else {
                tree::active_path_for_projection(&rows)
            };
            let positions: HashMap<_, _> = rows
                .iter()
                .enumerate()
                .map(|(i, row)| (row.id.as_str(), i as i32))
                .collect();
            path.iter()
                .filter_map(|row| positions.get(row.id.as_str()).copied())
                .collect()
        }
        2..=4 => {
            let scope = match op {
                2 => Scope::CurrentKeepBranches,
                3 => Scope::AllVersions,
                _ => Scope::CurrentAndDescendants,
            };
            let deleted = tree::deletion_ids(&rows, &selected, scope);
            rows.iter()
                .enumerate()
                .filter(|(_, row)| deleted.contains(&row.id))
                .map(|(i, _)| i as i32)
                .collect()
        }
        _ => return null_mut(),
    };
    let Ok(array) = env.new_int_array(indices.len() as i32) else {
        return null_mut();
    };
    if !indices.is_empty() && env.set_int_array_region(&array, 0, &indices).is_err() {
        return null_mut();
    }
    array.into_raw()
}

// Bit layout is kept at the FFI boundary; the reusable view uses typed fields.
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerView(
    _: JNIEnv,
    _: JObject,
    has_text: jboolean,
    content: jboolean,
    attachments: jint,
    allowed: jboolean,
    generating: jboolean,
    recording: jboolean,
    voice: jboolean,
    expanded: jboolean,
    focused: jboolean,
    lines: jint,
    thinking: jboolean,
    search: jboolean,
) -> jint {
    use chat_ui::composer::{ComposerState, PrimaryAction};
    let v = ComposerState {
        has_text: has_text != 0,
        has_content: content != 0,
        attachments: attachments.max(0) as usize,
        can_submit: allowed != 0,
        generating: generating != 0,
        recording: recording != 0,
        voice_available: voice != 0,
        expanded: expanded != 0,
        focused: focused != 0,
        lines: lines.max(0) as usize,
        thinking: thinking != 0,
        search: search != 0,
    }
    .view();
    let primary = match v.primary {
        PrimaryAction::Disabled => 0,
        PrimaryAction::Send => 1,
        PrimaryAction::Stop => 2,
    };
    primary
        | ((v.offer_expand as i32) << 2)
        | ((v.offer_record as i32) << 3)
        | ((v.tools_active as i32) << 4)
}

mod outline;

/// Writes into one reusable per-node draw buffer. 0 = gone, 1 = held, 2 = animate.
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_rippleFrame(
    env: JNIEnv,
    _: JObject,
    width: jfloat,
    height: jfloat,
    x: jfloat,
    y: jfloat,
    age: jfloat,
    released_at: jfloat,
    out: jni::objects::JFloatArray,
) -> jint {
    use chat_ui::ripple::{Phase, RippleSpec};
    let phase = if released_at < 0. {
        Phase::Held
    } else {
        Phase::Released { at_ms: released_at }
    };
    let Some(frame) = RippleSpec::SIMPLE.sample([width, height], [x, y], age, phase) else {
        return 0;
    };
    let values = [frame.center[0], frame.center[1], frame.radius, frame.alpha];
    if env.set_float_array_region(&out, 0, &values).is_err() {
        return 0;
    }
    if frame.request_frame {
        2
    } else {
        1
    }
}
