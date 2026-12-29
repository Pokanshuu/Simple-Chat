//! JNI only transfers values. No Activity, thread, credential or native handle is retained.
//!
//! FROZEN (2.0.0-r, W2): legacy hand-written JNI bridge.
//! 冻结：不再新增 UI/状态/排版/动效模块，不再新增手写 JNI。
//! 存量导出保持现状、不删不改；新的跨端共享业务 API 只经 UniFFI 绑定暴露。
use chat_ui::motion;
use jni::objects::{JByteArray, JObject, JString};
use jni::sys::{
    jboolean, jbyte, jdouble, jfloat, jfloatArray, jint, jintArray, jlong, jobjectArray, jstring,
};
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
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_fluentAcrylicRecipe(
    env: JNIEnv,
    _: JObject,
    dark: jboolean,
    strength: jfloat,
) -> jfloatArray {
    let values = chat_ui::liquid::fluent_acrylic(dark != 0, strength);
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
// `output` goes through modified UTF-8 (CESU-8), which cannot carry an
// unpaired surrogate. Kotlin's `take(70)` on the share file name counts UTF-16
// units and can end on a lone high surrogate, so `shareFileName` writes its
// result with `NewString` from the raw UTF-16 units instead. The JVM text
// itself is unchanged: both entry points produce the same Java String for
// valid UTF-16.
fn utf16_output(env: &JNIEnv, value: &[u16]) -> jstring {
    let Ok(len) = jint::try_from(value.len()) else {
        return null_mut();
    };
    let raw = env.get_native_interface();
    // SAFETY: `value` is a live slice for the whole call. `NewString` copies
    // `len` UTF-16 units into a fresh java.lang.String and neither retains the
    // pointer nor appends a terminator. It returns null on allocation failure.
    unsafe {
        match (**raw).NewString {
            Some(new_string) => new_string(raw, value.as_ptr(), len),
            None => null_mut(),
        }
    }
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

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageTreeQuery(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::message_tree_query::query(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageTrashPlanChange(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::message_trash::plan_change(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageTrashPlanDelete(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::message_trash::plan_delete(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_conversationForkPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::conversation_fork::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_requestOrderingPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::request_ordering::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_toolPolicyPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::tool_policy::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_toolContextPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::tool_context::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_compactionPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::compaction_plan::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_anthropicTurnsPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::anthropic_turns::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_anthropicContentPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::anthropic_content::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_anthropicSamplingPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::anthropic_sampling::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_anthropicRequestPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::anthropic_request::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_compactionBatchNew(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jlong {
    compaction_batch::guarded(0, || {
        let Some(request_json) = string(&env, &request_json) else {
            return 0;
        };
        compaction_batch::create(&request_json)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_compactionBatchCall(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    request_json: JString,
) -> jstring {
    compaction_batch::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        let Some(response) = compaction_batch::dispatch(handle, &request_json) else {
            return null_mut();
        };
        output(&env, &response)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_compactionBatchFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = compaction_batch::guarded(false, || compaction_batch::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_crossChatMemoryNew(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jlong {
    cross_chat_memory::guarded(0, || {
        let Some(request_json) = string(&env, &request_json) else {
            return 0;
        };
        cross_chat_memory::create(&request_json)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_crossChatMemoryCall(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    request_json: JString,
) -> jstring {
    cross_chat_memory::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        let Some(response) = cross_chat_memory::dispatch(handle, &request_json) else {
            return null_mut();
        };
        output(&env, &response)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_crossChatMemoryFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = cross_chat_memory::guarded(false, || cross_chat_memory::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_crossChatMemoryPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    cross_chat_memory::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_ui::cross_chat_memory::plan(&request_json) {
            Some(response) => output(&env, &response),
            None => null_mut(),
        }
    })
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

/// Opaque shell-state handles for the JNI control surface.
///
/// The Kotlin `ShellController` owns one `jlong` per instance. Handles are
/// monotonically increasing ids into this process-local registry rather than
/// raw pointers: `0`, any never-issued value, a freed handle and a double
/// `shellFree` are all rejected without dereferencing memory. Each state is a
/// `Box<Mutex<ShellState>>`; the registry lock is held while a state is used,
/// so `shellFree` can never race a dispatch/snapshot on the same handle.
/// No Android, Activity or Context object is retained here.
mod shell {
    use chat_ui::ShellState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ShellState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ShellState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later shell call into a failure; the map is only touched
            // by short, non-panicking insert/remove/lookup operations.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`.
    /// Shell state is a rebuildable UI snapshot, so a corrupt saved state must
    /// never block startup. Returns `0` only if a handle cannot be allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ShellState::restore(json).unwrap_or_default(),
            None => ShellState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or a dead handle returns `None` and leaves the state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::{ShellEvent, ShellRoute};

        const DEFAULT_JSON: &str = concat!(
            r#"{"route":"chat","settingsEntry":"root","searchMode":false,"#,
            r#""readingSearchResult":false,"selectedSearchResultKey":null,"#,
            r#""searchWasDocked":false,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"#
        );

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(dispatch(0, r#"{"type":"togglePinnedGroup"}"#), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"togglePinnedGroup"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let opened = dispatch(handle, r#"{"type":"openSearch","docked":true}"#);
            assert_eq!(
                opened.as_deref(),
                Some(concat!(
                    r#"{"route":"chat","settingsEntry":"root","searchMode":true,"#,
                    r#""readingSearchResult":false,"selectedSearchResultKey":null,"#,
                    r#""searchWasDocked":true,"wideSidebarVisible":true,"pinnedGroupExpanded":true,"openingSearchResult":false}"#
                ))
            );
            assert_eq!(snapshot(handle), opened);

            let selected = dispatch(handle, r#"{"type":"selectSearchResult","key":"m-1"}"#);
            assert!(selected
                .as_deref()
                .unwrap()
                .contains(r#""readingSearchResult":true,"selectedSearchResultKey":"m-1""#));
            assert_eq!(snapshot(handle), selected);

            // Malformed event: null result, state unchanged.
            assert_eq!(dispatch(handle, "not json"), None);
            assert_eq!(dispatch(handle, r#"{"type":"explode"}"#), None);
            assert_eq!(dispatch(handle, ""), None);
            assert_eq!(snapshot(handle), selected);

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"exitSearch"}"#), None);
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let saved = concat!(
                r#"{"route":"api_settings","settingsEntry":"api_profiles","searchMode":false,"#,
                r#""readingSearchResult":false,"selectedSearchResultKey":null,"#,
                r#""searchWasDocked":false,"wideSidebarVisible":false,"pinnedGroupExpanded":false,"openingSearchResult":false}"#
            );
            let handle = create(Some(saved));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(saved));
            assert!(free(handle));

            // Blank, malformed and unknown-route snapshots all start clean.
            for bad in ["", "   ", "not json", "{", r#"{"route":"nowhere"}"#, r#"{"searchMode":"yes"}"#] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0, "restore fallback must still create a handle: {bad}");
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON), "restore fallback for {bad}");
                assert!(free(handle));
            }
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);
            let a_next = dispatch(a, r#"{"type":"openFavorites"}"#).unwrap();
            assert!(a_next.contains(r#""route":"favorites""#));
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));
            assert!(free(a));
            let b_next = dispatch(b, r#"{"type":"togglePinnedGroup"}"#).unwrap();
            assert!(b_next.contains(r#""pinnedGroupExpanded":false"#));
            assert!(free(b));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            let workers: Vec<_> = (0..4)
                .map(|_| {
                    std::thread::spawn(move || {
                        for _ in 0..25 {
                            let next = dispatch(handle, r#"{"type":"togglePinnedGroup"}"#)
                                .expect("toggle must succeed");
                            let parsed: ShellState =
                                serde_json::from_str(&next).expect("valid snapshot");
                            assert!(parsed.invariants_hold());
                        }
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            // 4 * 25 toggles = even: back to the default pinned=true.
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            assert!(free(handle));
        }

        #[test]
        fn route_and_search_events_cross_the_handle_unchanged() {
            let handle = create(None);
            let settings = dispatch(handle, r#"{"type":"navigate","route":"settings"}"#).unwrap();
            let parsed: ShellState = serde_json::from_str(&settings).unwrap();
            assert_eq!(parsed.route, ShellRoute::Settings);
            assert!(settings.contains(r#""settingsEntry":"root""#));

            let image = dispatch(handle, r#"{"type":"openSettings","entry":"image_api"}"#).unwrap();
            let parsed: ShellState = serde_json::from_str(&image).unwrap();
            assert_eq!(parsed.route, ShellRoute::ImageSettings);
            assert_eq!(parsed.settings_entry, chat_ui::ShellSettingsEntry::ImageApi);

            // Navigating away while searching exits search; the docked marker
            // restores the hidden wide sidebar.
            dispatch(handle, r#"{"type":"openSearch","docked":true}"#).unwrap();
            dispatch(handle, r#"{"type":"setWideSidebarVisible","value":false}"#).unwrap();
            let left = dispatch(handle, r#"{"type":"openFavorites"}"#).unwrap();
            let parsed: ShellState = serde_json::from_str(&left).unwrap();
            assert_eq!(parsed.route, ShellRoute::Favorites);
            assert!(!parsed.search_mode && !parsed.search_was_docked);
            assert!(parsed.wide_sidebar_visible);
            assert!(parsed.invariants_hold());
            assert_eq!(
                parsed.apply(&ShellEvent::BackToChat).route,
                ShellRoute::Chat
            );
            assert!(free(handle));
        }
    }

}

/// Opaque streaming text-chunk handles. Each `StreamingTextChunks` owns one
/// `jlong`; `free` removes the box so it cannot race an in-flight call.
mod text_chunks {
    use chat_ui::text_layout::ChunksSession;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChunksSession>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChunksSession>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(max_chars: usize) -> i64 {
        let Some(session) = ChunksSession::new(max_chars) else {
            return 0;
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(session)));
        id
    }

    pub(super) fn advance(handle: i64, text: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut session = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        Some(session.advance_json(text))
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

/// Opaque cross-chat-memory session handles. Each Kotlin build owns one `jlong`;
/// the registry holds `Box<Mutex<MemorySession>>` so `free` cannot race a call.
mod cross_chat_memory {
    use chat_ui::cross_chat_memory::Session;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<Session>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<Session>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(request_json: &str) -> i64 {
        let Some(session) = Session::new(request_json) else {
            return 0;
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(session)));
        id
    }

    pub(super) fn dispatch(handle: i64, request_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut session = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        session.apply_json(request_json)
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

/// Opaque compaction-batch session handles. Each Kotlin `CompactionBatchSession`
/// owns one `jlong`; the registry holds `Box<Mutex<Session>>` so `free` can never
/// race an in-flight call. `0`, unknown and already-freed handles are rejected.
mod compaction_batch {
    use chat_ui::compaction_batch::Session;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<Session>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<Session>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(request_json: &str) -> i64 {
        let Some(session) = Session::new(request_json) else {
            return 0;
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(session)));
        id
    }

    pub(super) fn dispatch(handle: i64, request_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut session = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        session.apply_json(request_json)
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

/// Opaque composer-UI handles for the JNI control surface.
///
/// The Kotlin `ComposerUiController` owns one `jlong` per instance. Handles are
/// monotonically increasing ids into this process-local registry rather than
/// raw pointers: `0`, any never-issued value, a freed handle and a double
/// `composerUiFree` are all rejected without dereferencing memory. Each state
/// is a `Box<Mutex<ComposerUiState>>`; the registry lock is held while a state
/// is used, so `composerUiFree` can never race a dispatch/snapshot on the same
/// handle. No Android, Activity or Context object is retained here.
///
/// This registry is independent of `mod shell`: each starts its own id
/// sequence at 1, and an id is only ever passed to the JNI family that issued
/// it. The two state machines are separate values and cannot alias each other.
/// The pattern is intentionally kept beside the shell registry instead of
/// abstracting over both, so the already-shipped shell path stays byte-for-byte
/// untouched.
mod composer_ui {
    use chat_ui::ComposerUiState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ComposerUiState>>>>> =
        OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ComposerUiState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later composer call into a failure; the map is only touched
            // by short, non-panicking insert/remove/lookup operations.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`.
    /// Composer state is a rebuildable UI snapshot, so a corrupt saved state
    /// must never block startup. Returns `0` only if a handle cannot be
    /// allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ComposerUiState::restore(json).unwrap_or_default(),
            None => ComposerUiState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or a dead handle returns `None` and leaves the state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::{ComposerPanel, ComposerUiEvent};

        const DEFAULT_JSON: &str = concat!(
            r#"{"conversationKey":"","panel":"none","composerExpanded":false,"#,
            r#""imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#
        );

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(dispatch(0, r#"{"type":"toggleExpanded"}"#), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"toggleExpanded"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let opened = dispatch(
                handle,
                r#"{"type":"switchConversation","key":"conv-1"}"#,
            );
            assert_eq!(
                opened.as_deref(),
                Some(concat!(
                    r#"{"conversationKey":"conv-1","panel":"none","composerExpanded":false,"#,
                    r#""imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#
                ))
            );
            assert_eq!(snapshot(handle), opened);

            let panel = dispatch(
                handle,
                r#"{"type":"openPanel","panel":"thinking","gpt":true}"#,
            );
            assert!(panel
                .as_deref()
                .unwrap()
                .contains(r#""panel":"thinking","composerExpanded":false"#));
            assert_eq!(snapshot(handle), panel);

            let image = dispatch(handle, r#"{"type":"setImageMode","value":true}"#).unwrap();
            let models = dispatch(
                handle,
                r#"{"type":"openPanel","panel":"image_models","gpt":false}"#,
            )
            .unwrap();
            assert!(image.contains(r#""imageMode":true"#));
            assert!(models.contains(r#""panel":"image_models""#));
            let picked = dispatch(
                handle,
                r#"{"type":"setPickedImageModel","value":"gpt-image-1"}"#,
            )
            .unwrap();
            assert!(picked.contains(r#""pickedImageModel":"gpt-image-1""#));
            assert_eq!(snapshot(handle).as_deref(), Some(picked.as_str()));

            // Malformed event: null result, state unchanged.
            for bad in [
                "not json",
                r#"{"type":"explode"}"#,
                r#"{"type":"openPanel","panel":"thinking"}"#,
                r#"{"type":"openPanel","panel":"imageModels","gpt":false}"#,
                r#"{"type":"openPanel","panel":"thinking","gpt":"yes"}"#,
                "",
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(picked.as_str()));

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"closePanel"}"#), None);
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let saved = concat!(
                r#"{"conversationKey":"conv-1","panel":"image_ratios","composerExpanded":false,"#,
                r#""imageMode":true,"imageAspectRatio":"16:9","pickedImageModel":"img-1"}"#
            );
            let handle = create(Some(saved));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(saved));
            assert!(free(handle));

            // Blank, malformed and unknown-panel snapshots all start clean.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                r#"{"panel":"nowhere"}"#,
                r#"{"imageMode":"yes"}"#,
                r#"{"panel":"image_models","imageMode":false}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0, "restore fallback must still create a handle: {bad}");
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Inconsistent but valid JSON is repaired on the way in: an open
            // panel collapses a raised composer.
            let repaired = create(Some(
                r#"{"conversationKey":"conv-1","panel":"stats","composerExpanded":true}"#,
            ));
            let json = snapshot(repaired).unwrap();
            assert!(json.contains(r#""panel":"stats","composerExpanded":false"#));
            assert!(free(repaired));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);
            let a_next = dispatch(
                a,
                r#"{"type":"openPanel","panel":"settings","gpt":false}"#,
            )
            .unwrap();
            assert!(a_next.contains(r#""panel":"settings""#));
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));
            assert!(free(a));
            let b_next = dispatch(b, r#"{"type":"toggleExpanded"}"#).unwrap();
            assert!(b_next.contains(r#""composerExpanded":true"#));
            assert!(free(b));
        }

        #[test]
        fn composer_and_shell_registries_do_not_alias() {
            let composer = create(None);
            let shell = super::super::shell::create(None);
            assert_ne!(composer, 0);
            assert_ne!(shell, 0);

            // Events through one family never change the other state.
            let opened = dispatch(
                composer,
                r#"{"type":"openPanel","panel":"thinking","gpt":true}"#,
            )
            .unwrap();
            assert!(opened.contains(r#""panel":"thinking""#));
            let shell_json = super::super::shell::snapshot(shell).unwrap();
            assert!(shell_json.contains(r#""route":"chat""#));
            assert!(!shell_json.contains("panel"));

            // Freeing the composer handle does not invalidate the live shell handle.
            assert!(free(composer));
            let shell_next = super::super::shell::dispatch(
                shell,
                r#"{"type":"openFavorites"}"#,
            )
            .unwrap();
            assert!(shell_next.contains(r#""route":"favorites""#));
            assert!(super::super::shell::free(shell));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            // Every worker toggles the expanded composer. An even total (4 * 25)
            // returns to the default snapshot; a lost update would leave it open.
            let workers: Vec<_> = (0..4)
                .map(|_| {
                    std::thread::spawn(move || {
                        for _ in 0..25 {
                            let next = dispatch(handle, r#"{"type":"toggleExpanded"}"#)
                                .expect("toggle must succeed");
                            let parsed: ComposerUiState =
                                serde_json::from_str(&next).expect("valid snapshot");
                            assert!(parsed.invariants_hold());
                        }
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            let handle = create(None);
            let switched = dispatch(
                handle,
                r#"{"type":"switchConversation","key":"conv-1"}"#,
            )
            .unwrap();
            let parsed: ComposerUiState = serde_json::from_str(&switched).unwrap();
            assert_eq!(parsed.conversation_key, "conv-1");

            // Open thinking in GPT style, then go back: attach, then none.
            dispatch(
                handle,
                r#"{"type":"openPanel","panel":"thinking","gpt":true}"#,
            )
            .unwrap();
            let attach = dispatch(handle, r#"{"type":"backPanel","gpt":true}"#).unwrap();
            let parsed: ComposerUiState = serde_json::from_str(&attach).unwrap();
            assert_eq!(parsed.panel, ComposerPanel::Attach);
            let none = dispatch(handle, r#"{"type":"backPanel","gpt":true}"#).unwrap();
            let parsed: ComposerUiState = serde_json::from_str(&none).unwrap();
            assert_eq!(parsed.panel, ComposerPanel::None);

            // Image mode + image panel + selections, then a conversation switch:
            // everything resets.
            dispatch(handle, r#"{"type":"setImageMode","value":true}"#).unwrap();
            dispatch(
                handle,
                r#"{"type":"openPanel","panel":"image_ratios","gpt":false}"#,
            )
            .unwrap();
            dispatch(
                handle,
                r#"{"type":"setImageAspectRatio","value":"16:9"}"#,
            )
            .unwrap();
            dispatch(
                handle,
                r#"{"type":"setPickedImageModel","value":"img-1"}"#,
            )
            .unwrap();
            let reset = dispatch(
                handle,
                r#"{"type":"switchConversation","key":"conv-2"}"#,
            )
            .unwrap();
            assert_eq!(
                reset,
                concat!(
                    r#"{"conversationKey":"conv-2","panel":"none","composerExpanded":false,"#,
                    r#""imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#
                )
            );
            // The parsed state agrees with the direct Rust transition.
            let parsed: ComposerUiState = serde_json::from_str(&reset).unwrap();
            assert_eq!(
                parsed,
                ComposerUiState::default().apply(&ComposerUiEvent::SwitchConversation {
                    key: "conv-2".into()
                })
            );
            assert!(free(handle));
        }
    }
}

/// Opaque multi-select handles for the JNI control surface.
///
/// The Kotlin `SelectionController` owns one `jlong` per instance. Handles are
/// monotonically increasing ids into this process-local registry rather than
/// raw pointers: `0`, any never-issued value, a freed handle and a double
/// `selectionFree` are all rejected without dereferencing memory. Each state is
/// a `Box<Mutex<SelectionState>>`; the registry lock is held while a state is
/// used, so `selectionFree` can never race a dispatch/snapshot on the same
/// handle. No Android, Activity or Context object is retained here.
///
/// This registry is independent of `mod shell` and `mod composer_ui`: each
/// starts its own id sequence at 1, and an id is only ever passed to the JNI
/// family that issued it. The state machines are separate values and cannot
/// alias each other. The pattern is intentionally kept beside the other two
/// registries instead of refactoring the already-shipped shell/composer paths.
mod selection {
    use chat_ui::SelectionState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SelectionState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SelectionState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later selection call into a failure; the map is only touched
            // by short, non-panicking insert/remove/lookup operations.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`.
    /// Selection state is a rebuildable UI snapshot, so a corrupt saved state
    /// must never block startup. Returns `0` only if a handle cannot be
    /// allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SelectionState::restore(json).unwrap_or_default(),
            None => SelectionState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or a dead handle returns `None` and leaves the state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::SelectionEvent;

        const DEFAULT_JSON: &str = r#"{"owner":"","active":false,"selectedIds":[]}"#;
        const ACTIVE_JSON: &str = r#"{"owner":"history","active":true,"selectedIds":["a","b"]}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(dispatch(0, r#"{"type":"toggle","id":"a"}"#), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"toggle","id":"a"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let entered = dispatch(
                handle,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            );
            assert_eq!(
                entered.as_deref(),
                Some(r#"{"owner":"history","active":true,"selectedIds":["a"]}"#)
            );
            assert_eq!(snapshot(handle), entered);

            let toggled = dispatch(handle, r#"{"type":"toggle","id":"b"}"#);
            assert_eq!(toggled.as_deref(), Some(ACTIVE_JSON));
            assert_eq!(snapshot(handle), toggled);

            // Malformed event: null result, state unchanged.
            for bad in [
                "not json",
                r#"{"type":"explode"}"#,
                r#"{"type":"toggle"}"#,
                r#"{"type":"enter","owner":"history","initial":7}"#,
                r#"{"type":"prune","valid_ids":["a"]}"#,
                "",
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(ACTIVE_JSON));

            let exited = dispatch(handle, r#"{"type":"exit"}"#);
            assert_eq!(exited.as_deref(), Some(DEFAULT_JSON));
            assert_eq!(snapshot(handle), exited);

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"enter","owner":"history"}"#), None);
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let handle = create(Some(ACTIVE_JSON));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(ACTIVE_JSON));
            assert!(free(handle));

            // Blank, malformed and wrong-shape snapshots all start clean.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                r#"{"selectedIds":"a"}"#,
                r#"{"active":"yes"}"#,
                r#"{"selectedIds":[1]}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0, "restore fallback must still create a handle: {bad}");
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Inconsistent but well-typed JSON is repaired on the way in.
            let repaired = create(Some(
                r#"{"owner":"history","active":false,"selectedIds":["a"]}"#,
            ));
            assert_eq!(snapshot(repaired).as_deref(), Some(DEFAULT_JSON));
            assert!(free(repaired));

            let deduped = create(Some(
                r#"{"owner":"favorites","active":true,"selectedIds":["b","a","b"]}"#,
            ));
            assert_eq!(
                snapshot(deduped).as_deref(),
                Some(r#"{"owner":"favorites","active":true,"selectedIds":["b","a"]}"#)
            );
            assert!(free(deduped));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);
            let a_next = dispatch(
                a,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            assert!(a_next.contains(r#""selectedIds":["a"]"#));
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));
            assert!(free(a));
            let b_next = dispatch(
                b,
                r#"{"type":"enter","owner":"favorites","initial":"x"}"#,
            )
            .unwrap();
            assert!(b_next.contains(r#""owner":"favorites""#));
            assert!(b_next.contains(r#""selectedIds":["x"]"#));
            assert!(free(b));
        }

        #[test]
        fn selection_registry_does_not_alias_shell_or_composer() {
            let selection = create(None);
            let composer = super::super::composer_ui::create(None);
            let shell = super::super::shell::create(None);
            assert_ne!(selection, 0);
            assert_ne!(composer, 0);
            assert_ne!(shell, 0);

            // Events through one family never change another state.
            let entered = dispatch(
                selection,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            assert!(entered.contains(r#""selectedIds":["a"]"#));
            assert_eq!(
                super::super::composer_ui::snapshot(composer).as_deref(),
                Some(concat!(
                    r#"{"conversationKey":"","panel":"none","composerExpanded":false,"#,
                    r#""imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#
                ))
            );
            let shell_json = super::super::shell::snapshot(shell).unwrap();
            assert!(shell_json.contains(r#""route":"chat""#));
            assert!(!shell_json.contains("selectedIds"));

            // Even though every registry starts numbering at 1, a selection
            // handle is not a valid shell/composer handle and vice versa: the
            // lookup rejects ids that were never issued by that registry.
            let foreign_id = shell + 10_000_000;
            assert_eq!(snapshot(foreign_id), None);
            assert!(!free(foreign_id));

            // Freeing the selection handle does not invalidate the live others.
            assert!(free(selection));
            let shell_next =
                super::super::shell::dispatch(shell, r#"{"type":"openFavorites"}"#).unwrap();
            assert!(shell_next.contains(r#""route":"favorites""#));
            let composer_next = super::super::composer_ui::dispatch(
                composer,
                r#"{"type":"toggleExpanded"}"#,
            )
            .unwrap();
            assert!(composer_next.contains(r#""composerExpanded":true"#));
            assert!(super::super::shell::free(shell));
            assert!(super::super::composer_ui::free(composer));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            dispatch(
                handle,
                r#"{"type":"enter","owner":"history","initial":"seed"}"#,
            )
            .unwrap();
            // Every worker toggles "a". An even total (4 * 25) returns to the
            // active session with only "seed"; a lost update would leave "a".
            let workers: Vec<_> = (0..4)
                .map(|_| {
                    std::thread::spawn(move || {
                        for _ in 0..25 {
                            let next = dispatch(handle, r#"{"type":"toggle","id":"a"}"#)
                                .expect("toggle must succeed");
                            let parsed: SelectionState =
                                serde_json::from_str(&next).expect("valid snapshot");
                            assert!(parsed.invariants_hold());
                        }
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"owner":"history","active":true,"selectedIds":["seed"]}"#)
            );
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            let handle = create(None);
            let entered = dispatch(
                handle,
                r#"{"type":"enter","owner":"favorites","initial":"b"}"#,
            )
            .unwrap();
            let parsed: SelectionState = serde_json::from_str(&entered).unwrap();
            assert_eq!(parsed.owner, "favorites");
            assert!(parsed.active);
            assert_eq!(parsed.selected_ids, vec!["b"]);
            assert_eq!(
                parsed,
                SelectionState::default().apply(&SelectionEvent::Enter {
                    owner: "favorites".into(),
                    initial: Some("b".into()),
                })
            );

            // Toggle keeps insertion order; SetSelected dedupes.
            let toggled = dispatch(handle, r#"{"type":"toggle","id":"a"}"#).unwrap();
            assert_eq!(
                toggled,
                r#"{"owner":"favorites","active":true,"selectedIds":["b","a"]}"#
            );
            let set = dispatch(
                handle,
                r#"{"type":"setSelected","ids":["c","b","c","a"]}"#,
            )
            .unwrap();
            assert_eq!(
                set,
                r#"{"owner":"favorites","active":true,"selectedIds":["c","b","a"]}"#
            );
            let pruned = dispatch(handle, r#"{"type":"prune","validIds":["a","c"]}"#).unwrap();
            assert_eq!(
                pruned,
                r#"{"owner":"favorites","active":true,"selectedIds":["c","a"]}"#
            );

            // Re-entering the same owner resets the ids rather than merging.
            let reset = dispatch(
                handle,
                r#"{"type":"enter","owner":"favorites","initial":null}"#,
            )
            .unwrap();
            assert_eq!(
                reset,
                r#"{"owner":"favorites","active":true,"selectedIds":[]}"#
            );
            // Toggle while inactive is a no-op; Exit returns to the default.
            let exited = dispatch(handle, r#"{"type":"exit"}"#).unwrap();
            assert_eq!(exited, DEFAULT_JSON);
            let after_exit = dispatch(handle, r#"{"type":"toggle","id":"a"}"#).unwrap();
            assert_eq!(after_exit, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

/// Opaque chat share / multi-select delete group-selection handles for the JNI
/// control surface.
///
/// The Kotlin `ShareSelectionController` owns one `jlong` per instance. Handles
/// are monotonically increasing ids into this process-local registry rather
/// than raw pointers: `0`, any never-issued value, a freed handle and a double
/// `shareSelectionFree` are all rejected without dereferencing memory. Each
/// state is a `Box<Mutex<ShareSelectionState>>`; the registry lock is held
/// while a state is used, so `shareSelectionFree` can never race a dispatch or
/// snapshot on the same handle. No Android, Activity or Context object is
/// retained here.
///
/// This registry is independent of `mod shell`, `mod composer_ui` and the
/// history/favorites `mod selection`: each starts its own id sequence at 1, and
/// an id is only ever passed to the JNI family that issued it. The state
/// machines are separate values and cannot alias each other. A `Close` *event*
/// (`{"type":"close"}`) only resets the state; the handle stays alive for a
/// later `begin`, while `shareSelectionFree` releases it for good.
mod share_selection {
    use chat_ui::ShareSelectionState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ShareSelectionState>>>>> =
        OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ShareSelectionState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later share-selection call into a failure; the map is only
            // touched by short, non-panicking insert/remove/lookup operations.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`.
    /// Selection state is a rebuildable UI snapshot, so a corrupt saved state
    /// must never block startup. Returns `0` only if a handle cannot be
    /// allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ShareSelectionState::restore(json).unwrap_or_default(),
            None => ShareSelectionState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or a dead handle returns `None` and leaves the state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::{ShareSelectionEvent, ShareSelectionGroup};

        const DEFAULT_JSON: &str = r#"{"active":false,"selectedIds":[]}"#;
        const ACTIVE_JSON: &str = r#"{"active":true,"selectedIds":["g1","g2"]}"#;
        const GROUPS_JSON: &str = r#"[{"id":"g1","available":true,"messageIds":["m1","a1"]},{"id":"g2","available":true,"messageIds":["m2","a2"]},{"id":"g3","available":false,"messageIds":["m3"]}]"#;

        /// `begin` event using the three standard groups: `g1` and `g2` are
        /// available, `g3` is unavailable.
        fn begin(message_id: &str) -> String {
            format!(r#"{{"type":"begin","messageId":"{message_id}","groups":{GROUPS_JSON}}}"#)
        }

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(dispatch(0, &begin("m1")), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, &begin("m1")), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let opened = dispatch(handle, &begin("m1")).unwrap();
            assert_eq!(opened, r#"{"active":true,"selectedIds":["g1"]}"#);
            assert_eq!(snapshot(handle), Some(opened));

            let toggled = dispatch(
                handle,
                r#"{"type":"toggle","groupId":"g2","available":true}"#,
            );
            assert_eq!(toggled.as_deref(), Some(ACTIVE_JSON));
            assert_eq!(snapshot(handle), toggled);

            // Unavailable toggles are accepted events that leave the state alone.
            let ignored = dispatch(
                handle,
                r#"{"type":"toggle","groupId":"g3","available":false}"#,
            );
            assert_eq!(ignored.as_deref(), Some(ACTIVE_JSON));

            // Malformed event: null result, state unchanged.
            for bad in [
                "not json",
                r#"{"type":"explode"}"#,
                r#"{"type":"begin"}"#,
                r#"{"type":"begin","messageId":"m1"}"#,
                r#"{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true}]}"#,
                r#"{"type":"begin","message_id":"m1","groups":[]}"#,
                r#"{"type":"toggle"}"#,
                r#"{"type":"toggle","groupId":"g1"}"#,
                r#"{"type":"toggle","group_id":"g1","available":true}"#,
                r#"{"type":"toggle","groupId":"g1","available":"yes"}"#,
                r#"{"type":"toggleAll"}"#,
                r#"{"type":"toggleAll","available_ids":["g1"]}"#,
                r#"{"type":"reconcile"}"#,
                r#"{"type":"reconcile","validIds":["g1"]}"#,
                r#"{"type":"setSelected"}"#,
                r#"{"type":"set_selected","ids":["g1"]}"#,
                "",
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(ACTIVE_JSON));

            // "Select all" with everything already selected clears the ids and
            // keeps the session active.
            let cleared = dispatch(
                handle,
                r#"{"type":"toggleAll","availableIds":["g1","g2","g1"]}"#,
            );
            assert_eq!(
                cleared.as_deref(),
                Some(r#"{"active":true,"selectedIds":[]}"#)
            );
            // From an empty selection it fills all available ids.
            let filled = dispatch(
                handle,
                r#"{"type":"toggleAll","availableIds":["g1","g2","g2"]}"#,
            );
            assert_eq!(filled.as_deref(), Some(ACTIVE_JSON));
            // Reconcile keeps only ids still listed as available.
            let pruned = dispatch(handle, r#"{"type":"reconcile","availableIds":["g2"]}"#);
            assert_eq!(
                pruned.as_deref(),
                Some(r#"{"active":true,"selectedIds":["g2"]}"#)
            );

            // The `close` event leaves selection mode but keeps the handle alive.
            let closed = dispatch(handle, r#"{"type":"close"}"#);
            assert_eq!(closed.as_deref(), Some(DEFAULT_JSON));
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            // Toggle after close is a no-op; begin reopens on the same handle.
            let after_close = dispatch(
                handle,
                r#"{"type":"toggle","groupId":"g1","available":true}"#,
            );
            assert_eq!(after_close.as_deref(), Some(DEFAULT_JSON));
            let reopened = dispatch(handle, &begin("a2")).unwrap();
            assert_eq!(reopened, r#"{"active":true,"selectedIds":["g2"]}"#);

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, &begin("m1")), None);
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let handle = create(Some(ACTIVE_JSON));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(ACTIVE_JSON));
            assert!(free(handle));

            // Blank, malformed and wrong-shape snapshots all start clean.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                r#"{"selectedIds":"g1"}"#,
                r#"{"active":"yes"}"#,
                r#"{"selectedIds":[1]}"#,
                r#"{"active":true,"selectedIds":["g1",2]}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(
                    handle, 0,
                    "restore fallback must still create a handle: {bad}"
                );
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Inconsistent but well-typed JSON is repaired on the way in.
            let repaired = create(Some(r#"{"active":false,"selectedIds":["g1"]}"#));
            assert_eq!(snapshot(repaired).as_deref(), Some(DEFAULT_JSON));
            assert!(free(repaired));

            let deduped = create(Some(r#"{"active":true,"selectedIds":["g2","g1","g2"]}"#));
            assert_eq!(
                snapshot(deduped).as_deref(),
                Some(r#"{"active":true,"selectedIds":["g2","g1"]}"#)
            );
            assert!(free(deduped));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);
            let a_next = dispatch(a, &begin("m1")).unwrap();
            assert!(a_next.contains(r#""selectedIds":["g1"]"#));
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));
            assert!(free(a));
            let b_next = dispatch(b, &begin("a2")).unwrap();
            assert!(b_next.contains(r#""selectedIds":["g2"]"#));
            assert!(free(b));
        }

        #[test]
        fn share_selection_registry_does_not_alias_other_registries() {
            let share = create(None);
            let selection = super::super::selection::create(None);
            let composer = super::super::composer_ui::create(None);
            let shell = super::super::shell::create(None);
            assert_ne!(share, 0);
            assert_ne!(selection, 0);
            assert_ne!(composer, 0);
            assert_ne!(shell, 0);

            // Events through one family never change another state.
            let opened = dispatch(share, &begin("m1")).unwrap();
            assert!(opened.contains(r#""selectedIds":["g1"]"#));
            assert_eq!(
                super::super::selection::snapshot(selection).as_deref(),
                Some(r#"{"owner":"","active":false,"selectedIds":[]}"#)
            );
            assert_eq!(
                super::super::composer_ui::snapshot(composer).as_deref(),
                Some(concat!(
                    r#"{"conversationKey":"","panel":"none","composerExpanded":false,"#,
                    r#""imageMode":false,"imageAspectRatio":null,"pickedImageModel":null}"#
                ))
            );
            let shell_json = super::super::shell::snapshot(shell).unwrap();
            assert!(shell_json.contains(r#""route":"chat""#));
            assert!(!shell_json.contains("selectedIds"));

            // Even though every registry starts numbering at 1, a share handle
            // is only meaningful to the share registry. Never-issued ids are
            // rejected here too.
            let foreign_id = share + 10_000_000;
            assert_eq!(snapshot(foreign_id), None);
            assert!(!free(foreign_id));

            // Freeing the share handle does not invalidate the live others.
            assert!(free(share));
            let selection_next = super::super::selection::dispatch(
                selection,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            assert!(selection_next.contains(r#""owner":"history""#));
            let shell_next =
                super::super::shell::dispatch(shell, r#"{"type":"openFavorites"}"#).unwrap();
            assert!(shell_next.contains(r#""route":"favorites""#));
            let composer_next =
                super::super::composer_ui::dispatch(composer, r#"{"type":"toggleExpanded"}"#)
                    .unwrap();
            assert!(composer_next.contains(r#""composerExpanded":true"#));
            assert!(super::super::selection::free(selection));
            assert!(super::super::shell::free(shell));
            assert!(super::super::composer_ui::free(composer));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            dispatch(handle, &begin("m1")).unwrap();
            // Every worker toggles "g2". An even total (4 * 25) returns to the
            // active session with only "g1"; a lost update would leave "g2".
            let workers: Vec<_> = (0..4)
                .map(|_| {
                    std::thread::spawn(move || {
                        for _ in 0..25 {
                            let next = dispatch(
                                handle,
                                r#"{"type":"toggle","groupId":"g2","available":true}"#,
                            )
                            .expect("toggle must succeed");
                            let parsed: ShareSelectionState =
                                serde_json::from_str(&next).expect("valid snapshot");
                            assert!(parsed.invariants_hold());
                        }
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"active":true,"selectedIds":["g1"]}"#)
            );
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            let handle = create(None);
            let opened = dispatch(handle, &begin("a2")).unwrap();
            let parsed: ShareSelectionState = serde_json::from_str(&opened).unwrap();
            assert_eq!(
                parsed,
                ShareSelectionState::default().apply(&ShareSelectionEvent::Begin {
                    message_id: "a2".into(),
                    groups: vec![
                        ShareSelectionGroup {
                            id: "g1".into(),
                            available: true,
                            message_ids: vec!["m1".into(), "a1".into()],
                        },
                        ShareSelectionGroup {
                            id: "g2".into(),
                            available: true,
                            message_ids: vec!["m2".into(), "a2".into()],
                        },
                        ShareSelectionGroup {
                            id: "g3".into(),
                            available: false,
                            message_ids: vec!["m3".into()],
                        },
                    ],
                })
            );
            assert!(parsed.active);
            assert_eq!(parsed.selected_ids, vec!["g2"]);
            assert_eq!(opened, r#"{"active":true,"selectedIds":["g2"]}"#);

            // Toggle keeps insertion order; unavailable toggles are ignored.
            let toggled = dispatch(
                handle,
                r#"{"type":"toggle","groupId":"g1","available":true}"#,
            )
            .unwrap();
            assert_eq!(toggled, r#"{"active":true,"selectedIds":["g2","g1"]}"#);
            let ignored = dispatch(
                handle,
                r#"{"type":"toggle","groupId":"g3","available":false}"#,
            )
            .unwrap();
            assert_eq!(ignored, toggled);

            // toggleAll: every available id is selected -> clear, stay active;
            // then fill with the deduped available set.
            let cleared = dispatch(
                handle,
                r#"{"type":"toggleAll","availableIds":["g1","g2","g1"]}"#,
            )
            .unwrap();
            assert_eq!(cleared, r#"{"active":true,"selectedIds":[]}"#);
            let filled =
                dispatch(handle, r#"{"type":"toggleAll","availableIds":["g2","g1"]}"#).unwrap();
            assert_eq!(filled, r#"{"active":true,"selectedIds":["g2","g1"]}"#);

            // SetSelected dedupes in first-seen order; reconcile filters while
            // keeping the existing selection order.
            let set = dispatch(
                handle,
                r#"{"type":"setSelected","ids":["g2","g1","g3","g2"]}"#,
            )
            .unwrap();
            assert_eq!(set, r#"{"active":true,"selectedIds":["g2","g1","g3"]}"#);
            let pruned =
                dispatch(handle, r#"{"type":"reconcile","availableIds":["g3","g1"]}"#).unwrap();
            assert_eq!(pruned, r#"{"active":true,"selectedIds":["g1","g3"]}"#);

            // A begin for an unavailable/missing message keeps the selection.
            let missed = dispatch(handle, &begin("missing")).unwrap();
            assert_eq!(missed, pruned);
            let streaming = dispatch(handle, &begin("m3")).unwrap();
            assert_eq!(streaming, pruned);

            // Close resets to the default; the same handle accepts a new begin.
            let closed = dispatch(handle, r#"{"type":"close"}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            let reopened = dispatch(handle, &begin("m1")).unwrap();
            assert_eq!(reopened, r#"{"active":true,"selectedIds":["g1"]}"#);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shellNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    shell::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        shell::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shellFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = shell::guarded(false, || shell::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shellDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    shell::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = shell::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shellSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    shell::guarded(null_mut(), || {
        let Some(snapshot) = shell::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerUiNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    composer_ui::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        composer_ui::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerUiFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = composer_ui::guarded(false, || composer_ui::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerUiDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    composer_ui::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = composer_ui::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerUiSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    composer_ui::guarded(null_mut(), || {
        let Some(snapshot) = composer_ui::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_selectionNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    selection::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        selection::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_selectionFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = selection::guarded(false, || selection::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_selectionDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    selection::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = selection::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_selectionSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    selection::guarded(null_mut(), || {
        let Some(snapshot) = selection::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shareSelectionNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    share_selection::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        share_selection::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shareSelectionFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = share_selection::guarded(false, || share_selection::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shareSelectionDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    share_selection::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = share_selection::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shareSelectionSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    share_selection::guarded(null_mut(), || {
        let Some(snapshot) = share_selection::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Opaque history-search lifecycle handles for the JNI control surface.
///
/// The Kotlin `HistorySearchController` owns one `jlong` per instance. Handles
/// are monotonically increasing ids into this process-local registry rather
/// than raw pointers: `0`, any never-issued value, a freed handle and a double
/// `historySearchFree` are all rejected without dereferencing memory. Each
/// state is a `Box<Mutex<HistorySearchState>>`; the registry lock is held
/// while a state is used, so `historySearchFree` can never race a dispatch or
/// snapshot on the same handle. No Android, Activity or Context object is
/// retained here.
///
/// This registry is independent of `mod shell`, `mod composer_ui`, `mod
/// selection` and `mod share_selection`: each starts its own id sequence at 1,
/// and an id is only ever passed to the JNI family that issued it. The state
/// machines are separate values and cannot alias each other. Closing the
/// Kotlin controller releases the handle for good; there is no `close` event
/// (a cleared search box is the `updateQuery` event with a blank value).
mod history_search {
    use chat_ui::HistorySearchState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<HistorySearchState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<HistorySearchState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later history-search call into a failure; the map is only
            // touched by short, non-panicking insert/remove/lookup operations.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`.
    /// Search page state is a rebuildable UI snapshot, so a corrupt saved state
    /// must never block startup. Returns `0` only if a handle cannot be
    /// allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => HistorySearchState::restore(json).unwrap_or_default(),
            None => HistorySearchState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or a dead handle returns `None` and leaves the state untouched.
    /// Stale-generation `results`/`failed` events are well-formed events that
    /// Rust ignores: they return the unchanged current snapshot rather than
    /// `None`, so the caller can compare `generation` and skip its hits commit.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::HistorySearchEvent;

        const DEFAULT_JSON: &str = r#"{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}"#;
        const SEARCHING_JSON: &str = r#"{"query":"needle","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}"#;
        const MORE_JSON: &str = r#"{"query":"needle","limit":100,"isLoading":false,"hasMore":true,"failed":false,"generation":1}"#;
        const PAGING_JSON: &str = r#"{"query":"needle","limit":200,"isLoading":true,"hasMore":true,"failed":false,"generation":2}"#;
        const FAILED_KEPT_JSON: &str = r#"{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":2}"#;
        const GROUPS_JSON: &str = r#"[{"id":"g1","available":true,"messageIds":["m1"]}]"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(dispatch(0, r#"{"type":"updateQuery","value":"needle"}"#), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(
                    dispatch(bad, r#"{"type":"updateQuery","value":"needle"}"#),
                    None
                );
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let searching = dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#);
            assert_eq!(searching.as_deref(), Some(SEARCHING_JSON));
            assert_eq!(snapshot(handle), searching);

            let more = dispatch(handle, r#"{"type":"results","generation":1,"received":101}"#);
            assert_eq!(more.as_deref(), Some(MORE_JSON));
            assert_eq!(snapshot(handle), more);

            let paging = dispatch(handle, r#"{"type":"loadMore"}"#);
            assert_eq!(paging.as_deref(), Some(PAGING_JSON));
            assert_eq!(snapshot(handle), paging);

            let kept = dispatch(
                handle,
                r#"{"type":"failed","generation":2,"keepHits":true}"#,
            );
            assert_eq!(kept.as_deref(), Some(FAILED_KEPT_JSON));
            assert_eq!(snapshot(handle), kept);

            // A stale generation is well-formed: the snapshot comes back
            // unchanged instead of null, so the caller can notice and skip the
            // hits commit.
            let stale = dispatch(handle, r#"{"type":"results","generation":1,"received":5}"#);
            assert_eq!(stale.as_deref(), Some(FAILED_KEPT_JSON));
            let stale_failure = dispatch(handle, r#"{"type":"failed","generation":1}"#);
            assert_eq!(stale_failure.as_deref(), Some(FAILED_KEPT_JSON));
            assert_eq!(snapshot(handle).as_deref(), Some(FAILED_KEPT_JSON));

            // Malformed events: null result, state unchanged.
            for bad in [
                "",
                "not json",
                "[]",
                r#"{"type":"explode"}"#,
                r#"{"type":"updateQuery"}"#,
                r#"{"type":"updateQuery","value":1}"#,
                r#"{"type":"results","generation":2}"#,
                r#"{"type":"results","generation":2,"received":-1}"#,
                r#"{"type":"failed","generation":"2"}"#,
                r#"{"type":"restart","keepHits":"yes"}"#,
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(FAILED_KEPT_JSON));

            // `keepHits` is optional: a plain failed event is a failed page.
            let restarted = dispatch(handle, r#"{"type":"restart"}"#).unwrap();
            assert_eq!(
                restarted,
                r#"{"query":"needle","limit":200,"isLoading":true,"hasMore":false,"failed":false,"generation":3}"#
            );
            let answered = dispatch(handle, r#"{"type":"results","generation":3,"received":10}"#);
            assert_eq!(
                answered.as_deref(),
                Some(r#"{"query":"needle","limit":200,"isLoading":false,"hasMore":false,"failed":false,"generation":3}"#)
            );

            // Clearing the query is an event, not a close: the handle stays live.
            let cleared = dispatch(handle, r#"{"type":"updateQuery","value":""}"#);
            assert_eq!(
                cleared.as_deref(),
                Some(r#"{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":4}"#)
            );
            assert_eq!(snapshot(handle), cleared);

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(
                dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#),
                None
            );
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let handle = create(Some(FAILED_KEPT_JSON));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(FAILED_KEPT_JSON));
            // A restored handle is a live state machine on its own.
            let retried = dispatch(handle, r#"{"type":"loadMore"}"#).unwrap();
            assert_eq!(
                retried,
                r#"{"query":"needle","limit":300,"isLoading":true,"hasMore":true,"failed":false,"generation":3}"#
            );
            assert!(free(handle));

            // Blank, malformed and wrong-shape snapshots all start clean.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                r#"{"query":1}"#,
                r#"{"limit":"100"}"#,
                r#"{"generation":-1}"#,
                r#"{"isLoading":"yes"}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0, "restore fallback must still create a handle: {bad}");
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Inconsistent but well-typed JSON is repaired on the way in.
            let blank = create(Some(
                r#"{"query":"  ","limit":300,"isLoading":true,"hasMore":true,"failed":true,"generation":7}"#,
            ));
            assert_eq!(
                snapshot(blank).as_deref(),
                Some(r#"{"query":"  ","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":7}"#)
            );
            assert!(free(blank));

            let repaired = create(Some(
                r#"{"query":"needle","limit":150,"isLoading":true,"hasMore":true,"failed":true,"generation":4}"#,
            ));
            assert_eq!(
                snapshot(repaired).as_deref(),
                Some(r#"{"query":"needle","limit":100,"isLoading":true,"hasMore":true,"failed":false,"generation":4}"#)
            );
            assert!(free(repaired));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);
            let a_next = dispatch(a, r#"{"type":"updateQuery","value":"alpha"}"#).unwrap();
            assert!(a_next.contains(r#""query":"alpha""#));
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));

            let b_next = dispatch(b, r#"{"type":"updateQuery","value":"beta"}"#).unwrap();
            assert!(b_next.contains(r#""query":"beta""#));
            assert_eq!(
                snapshot(a).as_deref(),
                Some(r#"{"query":"alpha","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}"#)
            );
            assert_eq!(
                snapshot(b).as_deref(),
                Some(r#"{"query":"beta","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}"#)
            );

            // Generation history and paging are per handle.
            dispatch(a, r#"{"type":"results","generation":1,"received":101}"#).unwrap();
            let a_paging = dispatch(a, r#"{"type":"loadMore"}"#).unwrap();
            assert!(a_paging.contains(r#""limit":200"#));
            assert!(a_paging.contains(r#""generation":2"#));
            assert_eq!(
                snapshot(b).as_deref(),
                Some(r#"{"query":"beta","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}"#)
            );

            // Closing one handle never invalidates the other.
            assert!(free(a));
            assert_eq!(snapshot(a), None);
            let b_answered = dispatch(b, r#"{"type":"results","generation":1,"received":2}"#).unwrap();
            assert!(b_answered.contains(r#""isLoading":false"#));
            assert!(b_answered.contains(r#""query":"beta""#));
            assert!(free(b));
        }

        #[test]
        fn history_search_registry_does_not_alias_other_registries() {
            let history = create(None);
            let selection = super::super::selection::create(None);
            let share = super::super::share_selection::create(None);
            let shell = super::super::shell::create(None);
            let composer = super::super::composer_ui::create(None);
            assert_ne!(history, 0);
            assert_ne!(selection, 0);
            assert_ne!(share, 0);
            assert_ne!(shell, 0);
            assert_ne!(composer, 0);

            // Events through the history handle never change another state.
            let searching =
                dispatch(history, r#"{"type":"updateQuery","value":"needle"}"#).unwrap();
            assert_eq!(searching, SEARCHING_JSON);
            assert_eq!(
                super::super::selection::snapshot(selection).as_deref(),
                Some(r#"{"owner":"","active":false,"selectedIds":[]}"#)
            );
            assert_eq!(
                super::super::share_selection::snapshot(share).as_deref(),
                Some(r#"{"active":false,"selectedIds":[]}"#)
            );
            let shell_json = super::super::shell::snapshot(shell).unwrap();
            assert!(shell_json.contains(r#""route":"chat""#));
            assert!(!shell_json.contains("generation"));
            let composer_json = super::super::composer_ui::snapshot(composer).unwrap();
            assert!(composer_json.contains(r#""panel":"none""#));
            assert!(!composer_json.contains("needle"));

            // Even though every registry starts numbering at 1, a history
            // handle is not a valid handle in any other family and vice versa:
            // the lookup rejects ids that were never issued by that registry.
            let foreign_id = shell + 10_000_000;
            assert_eq!(snapshot(foreign_id), None);
            assert!(!free(foreign_id));

            // Events in the other families do not touch the history state.
            super::super::selection::dispatch(
                selection,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            super::super::share_selection::dispatch(
                share,
                &format!(r#"{{"type":"begin","messageId":"m1","groups":{GROUPS_JSON}}}"#),
            )
            .unwrap();
            assert_eq!(snapshot(history).as_deref(), Some(SEARCHING_JSON));

            // Freeing the history handle does not invalidate the live others.
            assert!(free(history));
            assert!(super::super::selection::snapshot(selection)
                .unwrap()
                .contains(r#""selectedIds":["a"]"#));
            assert!(super::super::share_selection::snapshot(share)
                .unwrap()
                .contains(r#""selectedIds":["g1"]"#));
            let shell_next =
                super::super::shell::dispatch(shell, r#"{"type":"openFavorites"}"#).unwrap();
            assert!(shell_next.contains(r#""route":"favorites""#));
            let composer_next = super::super::composer_ui::dispatch(
                composer,
                r#"{"type":"toggleExpanded"}"#,
            )
            .unwrap();
            assert!(composer_next.contains(r#""composerExpanded":true"#));
            assert!(super::super::selection::free(selection));
            assert!(super::super::share_selection::free(share));
            assert!(super::super::shell::free(shell));
            assert!(super::super::composer_ui::free(composer));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            dispatch(handle, r#"{"type":"updateQuery","value":"q"}"#).unwrap();
            dispatch(handle, r#"{"type":"results","generation":1,"received":101}"#).unwrap();

            // Every worker tries to page once and then reports the current
            // (generation 2) answer. Only the first loadMore can win: it bumps
            // limit to 200 and the generation to 2; the others see isLoading
            // and are ignored, and once a results event lands hasMore is false
            // so no later loadMore is accepted either. `results` with
            // generation 2 is idempotent (150 <= 200), so the final state is
            // deterministic no matter how the workers interleave.
            let workers: Vec<_> = (0..4)
                .map(|_| {
                    std::thread::spawn(move || {
                        for _ in 0..25 {
                            dispatch(handle, r#"{"type":"loadMore"}"#).expect("loadMore must succeed");
                            let next = dispatch(
                                handle,
                                r#"{"type":"results","generation":2,"received":150}"#,
                            )
                            .expect("results must succeed");
                            let parsed: HistorySearchState =
                                serde_json::from_str(&next).expect("valid snapshot");
                            assert!(parsed.invariants_hold());
                        }
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"query":"q","limit":200,"isLoading":false,"hasMore":false,"failed":false,"generation":2}"#)
            );
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            let handle = create(None);

            // updateQuery -> results -> loadMore -> failed(keepHits) -> retry
            // loadMore -> results -> restart -> results, comparing every
            // snapshot with the direct Rust transition.
            let mut expected = HistorySearchState::default();
            let steps: Vec<(&str, HistorySearchEvent)> = vec![
                (
                    r#"{"type":"updateQuery","value":"needle"}"#,
                    HistorySearchEvent::UpdateQuery {
                        value: "needle".into(),
                    },
                ),
                (
                    r#"{"type":"results","generation":1,"received":101}"#,
                    HistorySearchEvent::Results {
                        generation: 1,
                        received: 101,
                    },
                ),
                (
                    r#"{"type":"loadMore"}"#,
                    HistorySearchEvent::LoadMore,
                ),
                (
                    r#"{"type":"failed","generation":2,"keepHits":true}"#,
                    HistorySearchEvent::Failed {
                        generation: 2,
                        keep_hits: true,
                    },
                ),
                (
                    r#"{"type":"loadMore"}"#,
                    HistorySearchEvent::LoadMore,
                ),
                (
                    r#"{"type":"results","generation":3,"received":120}"#,
                    HistorySearchEvent::Results {
                        generation: 3,
                        received: 120,
                    },
                ),
                (
                    r#"{"type":"restart","keepHits":false}"#,
                    HistorySearchEvent::Restart { keep_hits: false },
                ),
                (
                    r#"{"type":"results","generation":4,"received":3}"#,
                    HistorySearchEvent::Results {
                        generation: 4,
                        received: 3,
                    },
                ),
            ];
            for (json, event) in steps {
                let actual = dispatch(handle, json).expect("well-formed event");
                expected = expected.apply(&event);
                assert!(expected.invariants_hold());
                assert_eq!(actual, expected.to_json().unwrap(), "event {json}");
                assert_eq!(snapshot(handle).as_deref(), Some(actual.as_str()));
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"query":"needle","limit":300,"isLoading":false,"hasMore":false,"failed":false,"generation":4}"#)
            );

            // Stale answers from generations 1..3 leave that final snapshot
            // exactly as it was.
            for stale in [
                r#"{"type":"results","generation":1,"received":101}"#,
                r#"{"type":"results","generation":2,"received":250}"#,
                r#"{"type":"results","generation":3,"received":250}"#,
                r#"{"type":"failed","generation":3,"keepHits":true}"#,
            ] {
                let unchanged = dispatch(handle, stale).expect("stale event is well-formed");
                assert_eq!(
                    unchanged,
                    r#"{"query":"needle","limit":300,"isLoading":false,"hasMore":false,"failed":false,"generation":4}"#,
                    "stale event {stale}"
                );
            }
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historySearchNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    history_search::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        history_search::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historySearchFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = history_search::guarded(false, || history_search::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historySearchDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    history_search::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = history_search::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historySearchSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    history_search::guarded(null_mut(), || {
        let Some(snapshot) = history_search::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Opaque favorites-page UI-state handles for the JNI control surface.
///
/// The Kotlin `FavoritesUiController` owns one `jlong` per instance. Handles
/// are monotonically increasing ids into this process-local registry rather
/// than raw pointers: `0`, any never-issued value, a freed handle and a double
/// `favoritesUiFree` are all rejected without dereferencing memory. Each
/// state is a `Box<Mutex<FavoritesUiState>>`; the registry lock is held while
/// a state is used, so `favoritesUiFree` can never race a dispatch or snapshot
/// on the same handle. No Android, Activity or Context object is retained
/// here.
///
/// This registry is independent of `mod shell`, `mod composer_ui`, `mod
/// selection`, `mod share_selection` and `mod history_search`: each starts
/// its own id sequence at 1, and an id is only ever passed to the JNI family
/// that issued it. The state machines are separate values and cannot alias
/// each other. Closing the Kotlin controller releases the handle for good;
/// there is no `close` event (clearing the search box is `updateQuery` with a
/// blank value, and `refreshSearch` never clears the query).
mod favorites_ui {
    use chat_ui::FavoritesUiState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<FavoritesUiState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<FavoritesUiState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later favorites-page call into a failure; the map is only
            // touched by short, non-panicking insert/remove/lookup operations.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`.
    /// Favorites-page state is a rebuildable UI snapshot, so a corrupt saved
    /// state must never block startup. Returns `0` only if a handle cannot be
    /// allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => FavoritesUiState::restore(json).unwrap_or_default(),
            None => FavoritesUiState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or a dead handle returns `None` and leaves the state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::FavoritesUiEvent;

        const DEFAULT_JSON: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
        const SEARCHING_JSON: &str =
            r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
        const FILTERED_JSON: &str =
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
        const REFRESHED_JSON: &str =
            r#"{"query":"needle","folderFilter":"f1","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
        const DELETED_JSON: &str = r#"{"query":"needle","folderFilter":null,"searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
        const GROUPS_JSON: &str = r#"[{"id":"g1","available":true,"messageIds":["m1"]}]"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(
                dispatch(0, r#"{"type":"updateQuery","value":"needle"}"#),
                None
            );
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(
                    dispatch(bad, r#"{"type":"updateQuery","value":"needle"}"#),
                    None
                );
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let searching = dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#);
            assert_eq!(searching.as_deref(), Some(SEARCHING_JSON));
            assert_eq!(snapshot(handle), searching);

            let filtered = dispatch(handle, r#"{"type":"selectFolder","id":"f1"}"#);
            assert_eq!(filtered.as_deref(), Some(FILTERED_JSON));
            assert_eq!(snapshot(handle), filtered);

            let refreshed = dispatch(handle, r#"{"type":"refreshSearch"}"#);
            assert_eq!(refreshed.as_deref(), Some(REFRESHED_JSON));
            assert_eq!(snapshot(handle), refreshed);

            // Deleting the filtered folder clears the filter and bumps the
            // generation (the ViewModel then dispatches refreshSearch).
            let deleted = dispatch(handle, r#"{"type":"folderDeleted","id":"f1"}"#);
            assert_eq!(deleted.as_deref(), Some(DELETED_JSON));
            assert_eq!(snapshot(handle), deleted);

            // Malformed events: null result, state unchanged.
            for bad in [
                "",
                "not json",
                "[]",
                r#"{"type":"explode"}"#,
                r#"{"type":"updateQuery"}"#,
                r#"{"type":"updateQuery","value":1}"#,
                r#"{"type":"selectFolder","id":1}"#,
                r#"{"type":"folderDeleted"}"#,
                r#"{"type":"folderDeleted","id":1}"#,
                r#"{"type":"refresh_search"}"#,
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(DELETED_JSON));

            // `id` is optional on selectFolder: omitted and explicit null both
            // mean "all favorites". A blank id normalizes to the same.
            let f2 = dispatch(handle, r#"{"type":"selectFolder","id":"f2"}"#).unwrap();
            assert_eq!(
                f2,
                r#"{"query":"needle","folderFilter":"f2","searchGeneration":3,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            let all = dispatch(handle, r#"{"type":"selectFolder"}"#);
            assert_eq!(all.as_deref(), Some(DELETED_JSON));
            let all_null = dispatch(handle, r#"{"type":"selectFolder","id":null}"#);
            assert_eq!(all_null.as_deref(), Some(DELETED_JSON));
            dispatch(handle, r#"{"type":"selectFolder","id":"f2"}"#).unwrap();
            let blank = dispatch(handle, r#"{"type":"selectFolder","id":"   "}"#);
            assert_eq!(blank.as_deref(), Some(DELETED_JSON));

            // Same raw query is not a no-op for favorites: it starts another
            // search and bumps the generation.
            let same = dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#);
            assert_eq!(
                same.as_deref(),
                Some(r#"{"query":"needle","folderFilter":null,"searchGeneration":4,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );

            // Clearing the query is an event, not a close: the handle stays
            // live and the generation advances once more.
            let cleared = dispatch(handle, r#"{"type":"updateQuery","value":""}"#);
            assert_eq!(
                cleared.as_deref(),
                Some(r#"{"query":"","folderFilter":null,"searchGeneration":5,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert_eq!(snapshot(handle), cleared);

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(
                dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#),
                None
            );
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let saved = r#"{"query":"needle","folderFilter":"f1","searchGeneration":5,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
            let handle = create(Some(saved));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(saved));
            // A restored handle is a live state machine on its own.
            let refreshed = dispatch(handle, r#"{"type":"refreshSearch"}"#).unwrap();
            assert_eq!(
                refreshed,
                r#"{"query":"needle","folderFilter":"f1","searchGeneration":6,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            let deleted = dispatch(handle, r#"{"type":"folderDeleted","id":"f1"}"#).unwrap();
            assert_eq!(
                deleted,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":7,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            assert!(free(handle));

            // Blank, malformed and wrong-shape snapshots all start clean.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                "null",
                r#"{"query":1}"#,
                r#"{"folderFilter":1}"#,
                r#"{"searchGeneration":"5"}"#,
                r#"{"searchGeneration":-1}"#,
                r#"{"searchGeneration":1.5}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(
                    handle, 0,
                    "restore fallback must still create a handle: {bad}"
                );
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Inconsistent but well-typed JSON is repaired on the way in:
            // blank filters become "all", raw queries and non-blank filters
            // are preserved verbatim, and the generation is kept.
            let blank_filter = create(Some(
                r#"{"query":"needle","folderFilter":"   ","searchGeneration":7,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#,
            ));
            assert_eq!(
                snapshot(blank_filter).as_deref(),
                Some(r#"{"query":"needle","folderFilter":null,"searchGeneration":7,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert!(free(blank_filter));

            let verbatim = create(Some(
                r#"{"query":"   ","folderFilter":" f1 ","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#,
            ));
            assert_eq!(
                snapshot(verbatim).as_deref(),
                Some(r#"{"query":"   ","folderFilter":" f1 ","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert!(free(verbatim));

            let partial = create(Some(r#"{"query":"needle","futureField":{"nested":true}}"#));
            assert_eq!(
                snapshot(partial).as_deref(),
                Some(r#"{"query":"needle","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert!(free(partial));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);

            let a_next = dispatch(a, r#"{"type":"updateQuery","value":"alpha"}"#).unwrap();
            assert_eq!(
                a_next,
                r#"{"query":"alpha","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));

            // Filtering one controller is local and does not bump its
            // generation or touch the other controller.
            let b_filtered = dispatch(b, r#"{"type":"selectFolder","id":"fb"}"#).unwrap();
            assert_eq!(
                b_filtered,
                r#"{"query":"","folderFilter":"fb","searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            assert_eq!(
                snapshot(a).as_deref(),
                Some(r#"{"query":"alpha","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );

            let b_next = dispatch(b, r#"{"type":"updateQuery","value":"beta"}"#).unwrap();
            assert_eq!(
                b_next,
                r#"{"query":"beta","folderFilter":"fb","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            let a_refreshed = dispatch(a, r#"{"type":"refreshSearch"}"#).unwrap();
            assert_eq!(
                a_refreshed,
                r#"{"query":"alpha","folderFilter":null,"searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            assert_eq!(
                snapshot(b).as_deref(),
                Some(r#"{"query":"beta","folderFilter":"fb","searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );

            // Closing one handle never invalidates the other.
            assert!(free(a));
            assert_eq!(snapshot(a), None);
            let b_refreshed = dispatch(b, r#"{"type":"refreshSearch"}"#).unwrap();
            assert_eq!(
                b_refreshed,
                r#"{"query":"beta","folderFilter":"fb","searchGeneration":2,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            assert!(free(b));
        }

        #[test]
        fn favorites_ui_registry_does_not_alias_other_registries() {
            let favorites = create(None);
            let history = super::super::history_search::create(None);
            let selection = super::super::selection::create(None);
            let share = super::super::share_selection::create(None);
            let shell = super::super::shell::create(None);
            let composer = super::super::composer_ui::create(None);
            assert_ne!(favorites, 0);
            assert_ne!(history, 0);
            assert_ne!(selection, 0);
            assert_ne!(share, 0);
            assert_ne!(shell, 0);
            assert_ne!(composer, 0);

            // Events through the favorites handle never change another state.
            let searching =
                dispatch(favorites, r#"{"type":"updateQuery","value":"needle"}"#).unwrap();
            assert_eq!(searching, SEARCHING_JSON);
            assert_eq!(
                super::super::history_search::snapshot(history).as_deref(),
                Some(
                    r#"{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}"#
                )
            );
            assert_eq!(
                super::super::selection::snapshot(selection).as_deref(),
                Some(r#"{"owner":"","active":false,"selectedIds":[]}"#)
            );
            assert_eq!(
                super::super::share_selection::snapshot(share).as_deref(),
                Some(r#"{"active":false,"selectedIds":[]}"#)
            );
            let shell_json = super::super::shell::snapshot(shell).unwrap();
            assert!(shell_json.contains(r#""route":"chat""#));
            assert!(!shell_json.contains("searchGeneration"));
            let composer_json = super::super::composer_ui::snapshot(composer).unwrap();
            assert!(composer_json.contains(r#""panel":"none""#));
            assert!(!composer_json.contains("needle"));

            // Even though every registry starts numbering at 1, a handle is
            // only meaningful to the family that issued it: ids never issued
            // by the favorites registry are rejected.
            let foreign_id = history + 10_000_000;
            assert_eq!(snapshot(foreign_id), None);
            assert!(!free(foreign_id));

            // Events in the other families do not touch the favorites state.
            super::super::history_search::dispatch(
                history,
                r#"{"type":"updateQuery","value":"other"}"#,
            )
            .unwrap();
            super::super::selection::dispatch(
                selection,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            super::super::share_selection::dispatch(
                share,
                &format!(r#"{{"type":"begin","messageId":"m1","groups":{GROUPS_JSON}}}"#),
            )
            .unwrap();
            super::super::shell::dispatch(shell, r#"{"type":"openFavorites"}"#).unwrap();
            super::super::composer_ui::dispatch(composer, r#"{"type":"toggleExpanded"}"#).unwrap();
            assert_eq!(snapshot(favorites).as_deref(), Some(SEARCHING_JSON));

            // Freeing the favorites handle does not invalidate the live others.
            assert!(free(favorites));
            assert!(super::super::history_search::snapshot(history)
                .unwrap()
                .contains(r#""query":"other""#));
            assert!(super::super::selection::snapshot(selection)
                .unwrap()
                .contains(r#""selectedIds":["a"]"#));
            assert!(super::super::share_selection::snapshot(share)
                .unwrap()
                .contains(r#""selectedIds":["g1"]"#));
            assert!(super::super::shell::snapshot(shell)
                .unwrap()
                .contains(r#""route":"favorites""#));
            assert!(super::super::composer_ui::snapshot(composer)
                .unwrap()
                .contains(r#""composerExpanded":true"#));
            assert!(super::super::history_search::free(history));
            assert!(super::super::selection::free(selection));
            assert!(super::super::share_selection::free(share));
            assert!(super::super::shell::free(shell));
            assert!(super::super::composer_ui::free(composer));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            // Every worker performs one refresh and one same-value updateQuery:
            // both always bump the generation, so whatever the interleaving the
            // final generation is exactly 4 * 25 * 2 = 200, and the last event
            // any worker sends is updateQuery("needle").
            let workers: Vec<_> = (0..4)
                .map(|_| {
                    std::thread::spawn(move || {
                        for _ in 0..25 {
                            let refreshed = dispatch(handle, r#"{"type":"refreshSearch"}"#)
                                .expect("refreshSearch must succeed");
                            let parsed: FavoritesUiState =
                                serde_json::from_str(&refreshed).expect("valid snapshot");
                            assert!(parsed.invariants_hold());
                            let next =
                                dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#)
                                    .expect("updateQuery must succeed");
                            let parsed: FavoritesUiState =
                                serde_json::from_str(&next).expect("valid snapshot");
                            assert_eq!(parsed.query, "needle");
                            assert!(parsed.invariants_hold());
                        }
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"query":"needle","folderFilter":null,"searchGeneration":200,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            let handle = create(None);

            // updateQuery("needle") -> selectFolder -> same updateQuery (still
            // bumps) -> refresh -> folderDeleted -> selectFolder -> blank
            // selectFolder -> folderDeleted(other) -> blank updateQuery ->
            // blank refresh -> raw updateQuery -> selectFolder, comparing every
            // snapshot with the direct Rust transition.
            let mut expected = FavoritesUiState::default();
            let steps: Vec<(&str, FavoritesUiEvent)> = vec![
                (
                    r#"{"type":"updateQuery","value":"needle"}"#,
                    FavoritesUiEvent::UpdateQuery {
                        value: "needle".into(),
                    },
                ),
                (
                    r#"{"type":"selectFolder","id":"f1"}"#,
                    FavoritesUiEvent::SelectFolder {
                        id: Some("f1".into()),
                    },
                ),
                (
                    r#"{"type":"updateQuery","value":"needle"}"#,
                    FavoritesUiEvent::UpdateQuery {
                        value: "needle".into(),
                    },
                ),
                (
                    r#"{"type":"refreshSearch"}"#,
                    FavoritesUiEvent::RefreshSearch,
                ),
                (
                    r#"{"type":"folderDeleted","id":"f1"}"#,
                    FavoritesUiEvent::FolderDeleted { id: "f1".into() },
                ),
                (
                    r#"{"type":"selectFolder","id":"f2"}"#,
                    FavoritesUiEvent::SelectFolder {
                        id: Some("f2".into()),
                    },
                ),
                (
                    r#"{"type":"selectFolder","id":"   "}"#,
                    FavoritesUiEvent::SelectFolder {
                        id: Some("   ".into()),
                    },
                ),
                (
                    r#"{"type":"folderDeleted","id":"f2"}"#,
                    FavoritesUiEvent::FolderDeleted { id: "f2".into() },
                ),
                (
                    r#"{"type":"updateQuery","value":""}"#,
                    FavoritesUiEvent::UpdateQuery { value: "".into() },
                ),
                (
                    r#"{"type":"refreshSearch"}"#,
                    FavoritesUiEvent::RefreshSearch,
                ),
                (
                    r#"{"type":"updateQuery","value":"  raw  "}"#,
                    FavoritesUiEvent::UpdateQuery {
                        value: "  raw  ".into(),
                    },
                ),
                (
                    r#"{"type":"selectFolder","id":"f9"}"#,
                    FavoritesUiEvent::SelectFolder {
                        id: Some("f9".into()),
                    },
                ),
            ];
            for (json, event) in steps {
                let actual = dispatch(handle, json).expect("well-formed event");
                expected = expected.apply(&event);
                assert!(expected.invariants_hold());
                assert_eq!(actual, expected.to_json().unwrap(), "event {json}");
                assert_eq!(snapshot(handle).as_deref(), Some(actual.as_str()));
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"query":"  raw  ","folderFilter":"f9","searchGeneration":8,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );

            // Selecting the same folder is a true no-op on the wire (same
            // snapshot, same generation); updating with the same raw query
            // still bumps the generation.
            let same_folder = dispatch(handle, r#"{"type":"selectFolder","id":"f9"}"#).unwrap();
            assert_eq!(same_folder, expected.to_json().unwrap());
            let same_query =
                dispatch(handle, r#"{"type":"updateQuery","value":"  raw  "}"#).unwrap();
            assert_eq!(
                same_query,
                r#"{"query":"  raw  ","folderFilter":"f9","searchGeneration":9,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            assert_eq!(snapshot(handle).as_deref(), Some(same_query.as_str()));
            assert!(free(handle));
        }

        #[test]
        fn preferences_cross_the_handle_and_survive_restore() {
            const DEFAULT: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
            const FOLDER_NEWEST: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"FOLDER","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
            const FOLDER_MESSAGE_OLDEST: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#;

            let handle = create(None);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT));

            // setGroupMode / setSortMode are the optimistic user choices and
            // update only their own field; the generation stays 0.
            let folder = dispatch(handle, r#"{"type":"setGroupMode","id":"FOLDER"}"#).unwrap();
            assert_eq!(folder, FOLDER_NEWEST);
            let sorted =
                dispatch(handle, r#"{"type":"setSortMode","id":"MESSAGE_OLDEST"}"#).unwrap();
            assert_eq!(sorted, FOLDER_MESSAGE_OLDEST);

            // Invalid ids are ignored: the same snapshot comes back and the
            // state is unchanged (not an error, not a reset).
            for bad_id in [
                "",
                "folder",
                " FOLDER",
                "FOLDER ",
                "UNKNOWN",
                "MESSAGE_OLDEST",
            ] {
                let event = format!(r#"{{"type":"setGroupMode","id":"{bad_id}"}}"#);
                assert_eq!(
                    dispatch(handle, &event).as_deref(),
                    Some(FOLDER_MESSAGE_OLDEST),
                    "invalid group id {bad_id:?}"
                );
            }
            for bad_id in ["", "oldest", " NEWEST", "NEWEST ", "MESSAGE_NEW", "FOLDER"] {
                let event = format!(r#"{{"type":"setSortMode","id":"{bad_id}"}}"#);
                assert_eq!(
                    dispatch(handle, &event).as_deref(),
                    Some(FOLDER_MESSAGE_OLDEST),
                    "invalid sort id {bad_id:?}"
                );
            }
            assert_eq!(snapshot(handle).as_deref(), Some(FOLDER_MESSAGE_OLDEST));

            // Search events keep the preferences; preference events keep the
            // generation and the query.
            let query = dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#).unwrap();
            assert_eq!(
                query,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#
            );
            let hydrated = dispatch(
                handle,
                r#"{"type":"hydratePreferences","groupModeId":"CONVERSATION","sortModeId":"OLDEST"}"#,
            )
            .unwrap();
            assert_eq!(
                hydrated,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"OLDEST","collapsedGroupKeys":[]}"#
            );

            // hydratePreferences: invalid / blank / omitted ids fall back per
            // field to that field's default.
            let invalid = dispatch(
                handle,
                r#"{"type":"hydratePreferences","groupModeId":"bogus","sortModeId":""}"#,
            )
            .unwrap();
            assert_eq!(
                invalid,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            let partial =
                dispatch(handle, r#"{"type":"hydratePreferences","groupModeId":"FOLDER"}"#)
                    .unwrap();
            assert_eq!(
                partial,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            let restored_defaults = dispatch(handle, r#"{"type":"hydratePreferences"}"#).unwrap();
            assert_eq!(
                restored_defaults,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#
            );
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(restored_defaults.as_str())
            );

            // Malformed preference events are rejected (None) and leave both
            // the handle state and the snapshot untouched.
            for bad in [
                r#"{"type":"hydratePreferences","groupModeId":1,"sortModeId":"NEWEST"}"#,
                r#"{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":null}"#,
                r#"{"type":"setGroupMode"}"#,
                r#"{"type":"setGroupMode","id":1}"#,
                r#"{"type":"setGroupMode","id":null}"#,
                r#"{"type":"setSortMode"}"#,
                r#"{"type":"setSortMode","id":[]}"#,
                r#"{"type":"set_group_mode","id":"FOLDER"}"#,
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad preference event: {bad}");
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(restored_defaults.as_str()),
                    "rejected event changed state: {bad}"
                );
            }

            // A saved snapshot keeps the preferences through restore; a legacy
            // snapshot without the two fields restores with the defaults.
            let with_prefs = dispatch(
                handle,
                r#"{"type":"hydratePreferences","groupModeId":"FOLDER","sortModeId":"MESSAGE_NEWEST"}"#,
            )
            .unwrap();
            assert_eq!(
                with_prefs,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"FOLDER","sortModeId":"MESSAGE_NEWEST","collapsedGroupKeys":[]}"#
            );
            assert!(free(handle));

            let restored = create(Some(with_prefs.as_str()));
            assert_eq!(snapshot(restored).as_deref(), Some(with_prefs.as_str()));
            let next = dispatch(restored, r#"{"type":"refreshSearch"}"#).unwrap();
            assert_eq!(
                next,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"MESSAGE_NEWEST","collapsedGroupKeys":[]}"#
            );
            let flipped =
                dispatch(restored, r#"{"type":"setSortMode","id":"OLDEST"}"#).unwrap();
            assert_eq!(
                flipped,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":2,"groupModeId":"FOLDER","sortModeId":"OLDEST","collapsedGroupKeys":[]}"#
            );
            assert!(free(restored));

            let legacy = create(Some(
                r#"{"query":"needle","folderFilter":"f1","searchGeneration":5}"#,
            ));
            assert_eq!(
                snapshot(legacy).as_deref(),
                Some(r#"{"query":"needle","folderFilter":"f1","searchGeneration":5,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert!(free(legacy));
        }

        #[test]
        fn collapsed_groups_cross_the_handle_and_survive_restore() {
            const DEFAULT: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#;
            const ONE_KEY: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["CONVERSATION:c1"]}"#;
            const TWO_KEYS: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["CONVERSATION:c1","FOLDER:f1"]}"#;
            const REORDERED_KEYS: &str = r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1"]}"#;

            let handle = create(None);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT));

            // Toggling appends the exact composite key in first-collapse order.
            let one = dispatch(
                handle,
                r#"{"type":"toggleGroupCollapsed","key":"CONVERSATION:c1"}"#,
            )
            .unwrap();
            assert_eq!(one, ONE_KEY);
            let two = dispatch(
                handle,
                r#"{"type":"toggleGroupCollapsed","key":"FOLDER:f1"}"#,
            )
            .unwrap();
            assert_eq!(two, TWO_KEYS);
            assert_eq!(snapshot(handle).as_deref(), Some(TWO_KEYS));

            // Toggling a present key removes it; blank keys are ignored (the
            // same snapshot comes back, not an error).
            for blank in ["", " ", "   ", "\\t"] {
                let event = format!(r#"{{"type":"toggleGroupCollapsed","key":"{blank}"}}"#);
                assert_eq!(
                    dispatch(handle, &event).as_deref(),
                    Some(TWO_KEYS),
                    "blank key {blank:?}"
                );
            }
            let reopened = dispatch(
                handle,
                r#"{"type":"toggleGroupCollapsed","key":"CONVERSATION:c1"}"#,
            )
            .unwrap();
            assert_eq!(
                reopened,
                r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1"]}"#
            );
            // Re-collapsing appends after the key that is still collapsed.
            let re_collapsed = dispatch(
                handle,
                r#"{"type":"toggleGroupCollapsed","key":"CONVERSATION:c1"}"#,
            )
            .unwrap();
            assert_eq!(re_collapsed, REORDERED_KEYS);

            // Malformed collapse events are rejected (None) and leave the state
            // alone.
            for bad in [
                r#"{"type":"toggleGroupCollapsed"}"#,
                r#"{"type":"toggleGroupCollapsed","key":1}"#,
                r#"{"type":"toggleGroupCollapsed","key":null}"#,
                r#"{"type":"toggleGroupCollapsed","key":[]}"#,
                r#"{"type":"toggleGroupCollapsed","key":{}}"#,
                r#"{"type":"toggle_group_collapsed","key":"FOLDER:f1"}"#,
                r#"{"type":"clear_collapsed_groups"}"#,
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad collapse event: {bad}");
                assert_eq!(snapshot(handle).as_deref(), Some(REORDERED_KEYS));
            }

            // Search and preference events keep the collapsed keys and their
            // order; collapse events never bump the generation.
            let searched =
                dispatch(handle, r#"{"type":"updateQuery","value":"needle"}"#).unwrap();
            assert_eq!(
                searched,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1"]}"#
            );
            let pref =
                dispatch(handle, r#"{"type":"setSortMode","id":"MESSAGE_OLDEST"}"#).unwrap();
            assert_eq!(
                pref,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1"]}"#
            );
            assert!(free(handle));

            // A saved snapshot keeps the keys through restore.
            let restored = create(Some(pref.as_str()));
            assert_eq!(snapshot(restored).as_deref(), Some(pref.as_str()));
            let cleared =
                dispatch(restored, r#"{"type":"clearCollapsedGroups"}"#).unwrap();
            assert_eq!(
                cleared,
                r#"{"query":"needle","folderFilter":null,"searchGeneration":1,"groupModeId":"CONVERSATION","sortModeId":"MESSAGE_OLDEST","collapsedGroupKeys":[]}"#
            );
            assert!(free(restored));

            // Restore deduplicates keys and drops blanks, keeping first order.
            let dirty = create(Some(
                r#"{"query":"needle","folderFilter":"f1","searchGeneration":3,"groupModeId":"FOLDER","sortModeId":"OLDEST","collapsedGroupKeys":["FOLDER:f1","FOLDER:f1","","   ","CONVERSATION:c1","FOLDER:f1"]}"#,
            ));
            assert_eq!(
                snapshot(dirty).as_deref(),
                Some(r#"{"query":"needle","folderFilter":"f1","searchGeneration":3,"groupModeId":"FOLDER","sortModeId":"OLDEST","collapsedGroupKeys":["FOLDER:f1","CONVERSATION:c1"]}"#)
            );
            assert!(free(dirty));

            // A legacy snapshot without collapsedGroupKeys starts fully expanded.
            let legacy = create(Some(
                r#"{"query":"needle","folderFilter":"f1","searchGeneration":4,"groupModeId":"FOLDER","sortModeId":"OLDEST"}"#,
            ));
            assert_eq!(
                snapshot(legacy).as_deref(),
                Some(r#"{"query":"needle","folderFilter":"f1","searchGeneration":4,"groupModeId":"FOLDER","sortModeId":"OLDEST","collapsedGroupKeys":[]}"#)
            );
            assert!(free(legacy));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoritesUiNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    favorites_ui::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        favorites_ui::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoritesUiFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = favorites_ui::guarded(false, || favorites_ui::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoritesUiDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    favorites_ui::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = favorites_ui::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoritesUiSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    favorites_ui::guarded(null_mut(), || {
        let Some(snapshot) = favorites_ui::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Opaque settings-navigation handles for the JNI control surface.
///
/// The Kotlin `SettingsNavController` owns one `jlong` per instance. Handles
/// are monotonically increasing ids into this process-local registry rather
/// than raw pointers: `0`, any never-issued value, a freed handle and a double
/// `settingsNavFree` are all rejected without dereferencing memory. Each state
/// is a `Box<Mutex<SettingsNavState>>`; the registry lock is held while a state
/// is used, so `settingsNavFree` can never race a dispatch or snapshot on the
/// same handle. No Android, Activity or Context object is retained here.
///
/// This registry is independent of `mod shell`, `mod composer_ui`, `mod
/// selection`, `mod share_selection`, `mod history_search` and `mod
/// favorites_ui`: each starts its own id sequence at 1, and an id is only ever
/// passed to the JNI family that issued it. The state machines are separate
/// values and cannot alias each other. Closing the Kotlin controller releases
/// the handle for good; there is no `close` event (leaving the editor is
/// `back`, and `openProfile` with a blank id is ignored, never a clear).
mod settings_nav {
    use chat_ui::SettingsNavState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SettingsNavState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SettingsNavState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later settings-navigation call into a failure; the map is
            // only touched by short, non-panicking insert/remove/lookup ops.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default` (root).
    /// Navigation state is a rebuildable UI snapshot, so a corrupt saved state
    /// must never block startup. Returns `0` only if a handle cannot be
    /// allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SettingsNavState::restore(json).unwrap_or_default(),
            None => SettingsNavState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event (including an unknown page id) or a dead handle returns `None` and
    /// leaves the state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::{SettingsNavEvent, SettingsPage};

        const DEFAULT_JSON: &str =
            r#"{"page":"root","editingProfileId":null,"serviceVisit":0}"#;
        const COT_STYLE_JSON: &str =
            r#"{"page":"cot_style","editingProfileId":null,"serviceVisit":0}"#;
        const PROFILE_JSON: &str =
            r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":0}"#;
        const SEARCH_VISIT_JSON: &str =
            r#"{"page":"search_api","editingProfileId":"p-1","serviceVisit":1}"#;
        const LIST_AFTER_VISIT_JSON: &str =
            r#"{"page":"api_profiles","editingProfileId":"p-1","serviceVisit":1}"#;
        const ROOT_AFTER_VISIT_JSON: &str =
            r#"{"page":"root","editingProfileId":"p-1","serviceVisit":1}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(dispatch(0, r#"{"type":"open","page":"chat"}"#), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"open","page":"chat"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            // open: only the page changes.
            let opened = dispatch(handle, r#"{"type":"open","page":"cot_style"}"#);
            assert_eq!(opened.as_deref(), Some(COT_STYLE_JSON));
            assert_eq!(snapshot(handle), opened);

            // openProfile: remembers the id and enters the editor.
            let profile = dispatch(handle, r#"{"type":"openProfile","id":"p-1"}"#);
            assert_eq!(profile.as_deref(), Some(PROFILE_JSON));
            assert_eq!(snapshot(handle), profile);

            // openService: bumps the visit counter and switches page.
            let service = dispatch(handle, r#"{"type":"openService","page":"search_api"}"#);
            assert_eq!(service.as_deref(), Some(SEARCH_VISIT_JSON));
            assert_eq!(snapshot(handle), service);
            // Re-opening the same service page is another visit.
            let again = dispatch(handle, r#"{"type":"openService","page":"search_api"}"#);
            assert_eq!(
                again.as_deref(),
                Some(r#"{"page":"search_api","editingProfileId":"p-1","serviceVisit":2}"#)
            );
            // Back goes to the parent list and keeps both remembered values.
            let list = dispatch(handle, r#"{"type":"back"}"#);
            assert_eq!(
                list.as_deref(),
                Some(r#"{"page":"api_profiles","editingProfileId":"p-1","serviceVisit":2}"#)
            );
            let list = dispatch(handle, r#"{"type":"back"}"#);
            assert_eq!(
                list.as_deref(),
                Some(r#"{"page":"root","editingProfileId":"p-1","serviceVisit":2}"#)
            );

            // Malformed events: null result, state unchanged.
            for bad in [
                "",
                "not json",
                "[]",
                "null",
                r#"{"type":"explode"}"#,
                r#"{"type":"open"}"#,
                r#"{"type":"open","page":"nope"}"#,
                r#"{"type":"open","page":1}"#,
                r#"{"type":"open","page":"ROOT"}"#,
                r#"{"type":"openProfile"}"#,
                r#"{"type":"openProfile","id":1}"#,
                r#"{"type":"openService","page":"nope"}"#,
                r#"{"type":"open_service","page":"chat"}"#,
                r#"{"type":"OPEN","page":"chat"}"#,
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"page":"root","editingProfileId":"p-1","serviceVisit":2}"#)
            );

            // A bare open of api_profile is honoured because p-1 is remembered.
            let editor = dispatch(handle, r#"{"type":"open","page":"api_profile"}"#);
            assert_eq!(
                editor.as_deref(),
                Some(r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":2}"#)
            );
            // A blank openProfile id is ignored: page and remembered id stay.
            assert_eq!(
                dispatch(handle, r#"{"type":"openProfile","id":"   "}"#).as_deref(),
                editor.as_deref()
            );
            assert_eq!(
                dispatch(handle, r#"{"type":"openProfile","id":""}"#).as_deref(),
                editor.as_deref()
            );
            assert_eq!(snapshot(handle), editor);

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"back"}"#), None);
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let saved = r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":5}"#;
            let handle = create(Some(saved));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(saved));
            // A restored handle is a live state machine on its own.
            let list = dispatch(handle, r#"{"type":"back"}"#).unwrap();
            assert_eq!(
                list,
                r#"{"page":"api_profiles","editingProfileId":"p-1","serviceVisit":5}"#
            );
            let service = dispatch(handle, r#"{"type":"openService","page":"files_api"}"#).unwrap();
            assert_eq!(
                service,
                r#"{"page":"files_api","editingProfileId":"p-1","serviceVisit":6}"#
            );
            assert_eq!(snapshot(handle), Some(service));
            assert!(free(handle));

            // Blank, malformed, wrong-shape and unknown-page snapshots all
            // start clean at root.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                "null",
                r#"["root",null,0]"#,
                r#"{"page":"bogus"}"#,
                r#"{"page":"ROOT"}"#,
                r#"{"page":"api-profile"}"#,
                r#"{"page":1}"#,
                r#"{"editingProfileId":1}"#,
                r#"{"serviceVisit":"5"}"#,
                r#"{"serviceVisit":-1}"#,
                r#"{"serviceVisit":1.5}"#,
                r#"{"serviceVisit":4294967296}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(
                    handle, 0,
                    "restore fallback must still create a handle: {bad}"
                );
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Inconsistent but well-typed JSON is repaired on the way in.
            let repaired = create(Some(
                r#"{"page":"api_profile","editingProfileId":"   ","serviceVisit":2}"#,
            ));
            assert_eq!(
                snapshot(repaired).as_deref(),
                Some(r#"{"page":"api_profiles","editingProfileId":null,"serviceVisit":2}"#)
            );
            assert!(free(repaired));

            let missing_id = create(Some(r#"{"page":"api_profile","serviceVisit":4}"#));
            assert_eq!(
                snapshot(missing_id).as_deref(),
                Some(r#"{"page":"api_profiles","editingProfileId":null,"serviceVisit":4}"#)
            );
            assert!(free(missing_id));

            // Partial snapshots take defaults; unknown future fields are ignored.
            let partial = create(Some(r#"{"page":"chat","futureField":{"nested":true}}"#));
            assert_eq!(
                snapshot(partial).as_deref(),
                Some(r#"{"page":"chat","editingProfileId":null,"serviceVisit":0}"#)
            );
            assert!(free(partial));

            // A non-blank remembered id is kept verbatim (not trimmed), even on
            // a non-profile page.
            let verbatim = create(Some(
                r#"{"page":"voice","editingProfileId":" p-1 ","serviceVisit":3}"#,
            ));
            assert_eq!(
                snapshot(verbatim).as_deref(),
                Some(r#"{"page":"voice","editingProfileId":" p-1 ","serviceVisit":3}"#)
            );
            assert!(free(verbatim));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);

            let a_next = dispatch(a, r#"{"type":"openProfile","id":"p-1"}"#).unwrap();
            assert_eq!(a_next, PROFILE_JSON);
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));

            let b_next = dispatch(b, r#"{"type":"openService","page":"search_api"}"#).unwrap();
            assert_eq!(
                b_next,
                r#"{"page":"search_api","editingProfileId":null,"serviceVisit":1}"#
            );
            assert_eq!(snapshot(a).as_deref(), Some(PROFILE_JSON));

            let a_back = dispatch(a, r#"{"type":"back"}"#).unwrap();
            assert_eq!(
                a_back,
                r#"{"page":"api_profiles","editingProfileId":"p-1","serviceVisit":0}"#
            );
            assert_eq!(snapshot(b).as_deref(), Some(b_next.as_str()));

            // Closing one handle never invalidates the other.
            assert!(free(a));
            assert_eq!(snapshot(a), None);
            let b_back = dispatch(b, r#"{"type":"back"}"#).unwrap();
            assert_eq!(
                b_back,
                r#"{"page":"api_profiles","editingProfileId":null,"serviceVisit":1}"#
            );
            assert!(free(b));
        }

        #[test]
        fn settings_nav_registry_does_not_alias_other_registries() {
            let settings = create(None);
            let favorites = super::super::favorites_ui::create(None);
            let history = super::super::history_search::create(None);
            let selection = super::super::selection::create(None);
            let share = super::super::share_selection::create(None);
            let shell = super::super::shell::create(None);
            let composer = super::super::composer_ui::create(None);
            assert_ne!(settings, 0);
            assert_ne!(favorites, 0);
            assert_ne!(history, 0);
            assert_ne!(selection, 0);
            assert_ne!(share, 0);
            assert_ne!(shell, 0);
            assert_ne!(composer, 0);

            // Events through the settings handle never change another state.
            let opened = dispatch(settings, r#"{"type":"openProfile","id":"p-1"}"#).unwrap();
            assert_eq!(opened, PROFILE_JSON);
            assert_eq!(
                super::super::favorites_ui::snapshot(favorites).as_deref(),
                Some(r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert_eq!(
                super::super::history_search::snapshot(history).as_deref(),
                Some(
                    r#"{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}"#
                )
            );
            assert_eq!(
                super::super::selection::snapshot(selection).as_deref(),
                Some(r#"{"owner":"","active":false,"selectedIds":[]}"#)
            );
            assert_eq!(
                super::super::share_selection::snapshot(share).as_deref(),
                Some(r#"{"active":false,"selectedIds":[]}"#)
            );
            let shell_json = super::super::shell::snapshot(shell).unwrap();
            assert!(shell_json.contains(r#""route":"chat""#));
            assert!(!shell_json.contains("editingProfileId"));
            let composer_json = super::super::composer_ui::snapshot(composer).unwrap();
            assert!(composer_json.contains(r#""panel":"none""#));
            assert!(!composer_json.contains("editingProfileId"));

            // Even though every registry starts numbering at 1, a handle is
            // only meaningful to the family that issued it: ids never issued
            // by the settings-navigation registry are rejected.
            let foreign_id = favorites + 10_000_000;
            assert_eq!(snapshot(foreign_id), None);
            assert!(!free(foreign_id));

            // Events in the other families do not touch the settings state.
            super::super::favorites_ui::dispatch(
                favorites,
                r#"{"type":"updateQuery","value":"needle"}"#,
            )
            .unwrap();
            super::super::history_search::dispatch(
                history,
                r#"{"type":"updateQuery","value":"other"}"#,
            )
            .unwrap();
            super::super::selection::dispatch(
                selection,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            let groups = r#"[{"id":"g1","available":true,"messageIds":["m1"]}]"#;
            super::super::share_selection::dispatch(
                share,
                &format!(r#"{{"type":"begin","messageId":"m1","groups":{groups}}}"#),
            )
            .unwrap();
            super::super::shell::dispatch(shell, r#"{"type":"openSettings","entry":"image_api"}"#)
                .unwrap();
            super::super::composer_ui::dispatch(composer, r#"{"type":"toggleExpanded"}"#).unwrap();
            assert_eq!(snapshot(settings).as_deref(), Some(PROFILE_JSON));
            assert!(!snapshot(settings).unwrap().contains("route"));
            assert!(!snapshot(settings).unwrap().contains("query"));

            // Freeing the settings handle does not invalidate the live others.
            assert!(free(settings));
            assert_eq!(snapshot(settings), None);
            assert!(super::super::favorites_ui::snapshot(favorites)
                .unwrap()
                .contains(r#""query":"needle""#));
            assert!(super::super::history_search::snapshot(history)
                .unwrap()
                .contains(r#""query":"other""#));
            assert!(super::super::selection::snapshot(selection)
                .unwrap()
                .contains(r#""selectedIds":["a"]"#));
            assert!(super::super::share_selection::snapshot(share)
                .unwrap()
                .contains(r#""selectedIds":["g1"]"#));
            assert!(super::super::shell::snapshot(shell)
                .unwrap()
                .contains(r#""settingsEntry":"image_api""#));
            assert!(super::super::composer_ui::snapshot(composer)
                .unwrap()
                .contains(r#""composerExpanded":true"#));
            assert!(super::super::favorites_ui::free(favorites));
            assert!(super::super::history_search::free(history));
            assert!(super::super::selection::free(selection));
            assert!(super::super::share_selection::free(share));
            assert!(super::super::shell::free(shell));
            assert!(super::super::composer_ui::free(composer));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            // Every worker performs one openService and then one plain open of
            // api_profiles per iteration: openService bumps the visit and
            // switches to search_api, the open resets the page without touching
            // the visit. Because each openService is immediately followed by
            // its worker's open, the last event any worker sends is always an
            // open: whatever the interleaving, the final page is api_profiles
            // and the visit count is exactly 4 * 25 = 100.
            let workers: Vec<_> = (0..4)
                .map(|_| {
                    std::thread::spawn(move || {
                        for _ in 0..25 {
                            let opened =
                                dispatch(handle, r#"{"type":"openService","page":"search_api"}"#)
                                    .expect("openService must succeed");
                            let parsed: SettingsNavState =
                                serde_json::from_str(&opened).expect("valid snapshot");
                            assert_eq!(parsed.page, SettingsPage::SearchApi);
                            assert!(parsed.invariants_hold());
                            let reset = dispatch(handle, r#"{"type":"open","page":"api_profiles"}"#)
                                .expect("open must succeed");
                            let parsed: SettingsNavState =
                                serde_json::from_str(&reset).expect("valid snapshot");
                            assert_eq!(parsed.page, SettingsPage::ApiProfiles);
                            assert_eq!(parsed.editing_profile_id, None);
                            assert!(parsed.invariants_hold());
                        }
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(
                    r#"{"page":"api_profiles","editingProfileId":null,"serviceVisit":100}"#
                )
            );
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            let handle = create(None);

            // Walk a mix of open / openProfile / openService / back, comparing
            // every snapshot with the direct Rust transition.
            let mut expected = SettingsNavState::default();
            let steps: Vec<(&str, SettingsNavEvent)> = vec![
                (
                    r#"{"type":"open","page":"chat"}"#,
                    SettingsNavEvent::Open {
                        page: SettingsPage::Chat,
                    },
                ),
                (
                    r#"{"type":"open","page":"cot_style"}"#,
                    SettingsNavEvent::Open {
                        page: SettingsPage::CotStyle,
                    },
                ),
                (
                    r#"{"type":"openProfile","id":"p-1"}"#,
                    SettingsNavEvent::OpenProfile {
                        id: "p-1".into(),
                    },
                ),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (
                    r#"{"type":"openService","page":"search_api"}"#,
                    SettingsNavEvent::OpenService {
                        page: SettingsPage::SearchApi,
                    },
                ),
                (
                    r#"{"type":"openService","page":"search_api"}"#,
                    SettingsNavEvent::OpenService {
                        page: SettingsPage::SearchApi,
                    },
                ),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (
                    r#"{"type":"openService","page":"files_api"}"#,
                    SettingsNavEvent::OpenService {
                        page: SettingsPage::FilesApi,
                    },
                ),
                (
                    r#"{"type":"openService","page":"image_api"}"#,
                    SettingsNavEvent::OpenService {
                        page: SettingsPage::ImageApi,
                    },
                ),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (
                    r#"{"type":"open","page":"api_profile"}"#,
                    SettingsNavEvent::Open {
                        page: SettingsPage::ApiProfile,
                    },
                ),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (
                    r#"{"type":"openProfile","id":" p-2 "}"#,
                    SettingsNavEvent::OpenProfile {
                        id: " p-2 ".into(),
                    },
                ),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (
                    r#"{"type":"open","page":"root"}"#,
                    SettingsNavEvent::Open {
                        page: SettingsPage::Root,
                    },
                ),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (
                    r#"{"type":"openService","page":"root"}"#,
                    SettingsNavEvent::OpenService {
                        page: SettingsPage::Root,
                    },
                ),
                (
                    r#"{"type":"open","page":"thinking"}"#,
                    SettingsNavEvent::Open {
                        page: SettingsPage::Thinking,
                    },
                ),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (r#"{"type":"back"}"#, SettingsNavEvent::Back),
                (
                    r#"{"type":"openProfile","id":"  "}"#,
                    SettingsNavEvent::OpenProfile { id: "  ".into() },
                ),
                (
                    r#"{"type":"openProfile","id":""}"#,
                    SettingsNavEvent::OpenProfile { id: "".into() },
                ),
            ];
            for (json, event) in steps {
                let actual = dispatch(handle, json).expect("well-formed event");
                expected = expected.apply(&event);
                assert!(expected.invariants_hold());
                assert_eq!(actual, expected.to_json().unwrap(), "event {json}");
                assert_eq!(snapshot(handle).as_deref(), Some(actual.as_str()));
            }
            // Final state: the last real profile remembered was " p-2 " (blank
            // ids were ignored), the last service visit was the 5th, and the
            // page walked back to root.
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(
                    r#"{"page":"root","editingProfileId":" p-2 ","serviceVisit":5}"#
                )
            );
            assert_eq!(
                expected,
                SettingsNavState {
                    page: SettingsPage::Root,
                    editing_profile_id: Some(" p-2 ".into()),
                    service_visit: 5,
                }
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsNavNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    settings_nav::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        settings_nav::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsNavFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = settings_nav::guarded(false, || settings_nav::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsNavDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    settings_nav::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = settings_nav::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsNavSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    settings_nav::guarded(null_mut(), || {
        let Some(snapshot) = settings_nav::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Opaque onboarding-wizard handles for the JNI control surface.
///
/// The Kotlin `OnboardingController` owns one `jlong` per instance. Handles
/// are monotonically increasing ids into this process-local registry rather
/// than raw pointers: `0`, any never-issued value, a freed handle and a double
/// `onboardingFree` are all rejected without dereferencing memory. Each state
/// is a `Box<Mutex<OnboardingState>>`; the registry lock is held while a state
/// is used, so `onboardingFree` can never race a dispatch or snapshot on the
/// same handle. No Android, Activity or Context object is retained here.
///
/// This registry is independent of `mod shell`, `mod composer_ui`, `mod
/// selection`, `mod share_selection`, `mod history_search`, `mod favorites_ui`
/// and `mod settings_nav`: each starts its own id sequence at 1, and an id is
/// only ever passed to the JNI family that issued it. The state machines are
/// separate values and cannot alias each other. Closing the Kotlin controller
/// releases the handle for good; there is no `close` event (leaving the wizard
/// is `previous` / `skipKey`, and closing the import dialog is
/// `setShowImportModes { value: false }`).
mod onboarding {
    use chat_ui::OnboardingState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<OnboardingState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<OnboardingState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later onboarding call into a failure; the map is only
            // touched by short, non-panicking insert/remove/lookup ops.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`
    /// (WELCOME + legacy defaults). Wizard state is a rebuildable UI snapshot,
    /// so a corrupt saved state must never block startup. Returns `0` only if
    /// a handle cannot be allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => OnboardingState::restore(json).unwrap_or_default(),
            None => OnboardingState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event (unknown `type`, wrong/missing field, unknown thinking-display
    /// id) or a dead handle returns `None` and leaves the state untouched.
    /// Unknown string ids in `setModel` / `setTheme` / `setImportMode` are
    /// ignored by the state machine and return the unchanged snapshot.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::{
            OnboardingEvent, OnboardingImportMode, OnboardingModel, OnboardingStep,
            OnboardingTheme, ThinkingAfter, ThinkingDisplayState, ThinkingDuring,
        };

        const DEFAULT_JSON: &str = concat!(
            r#"{"step":"welcome","apiKey":"","selectedModelId":"deepseek-flash","#,
            r#""selectedThemeId":"BLUE","imported":false,"showImportModes":false,"#,
            r#""selectedImportModeId":"MERGE","crossChatMemory":false,"#,
            r#""thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
        );
        const KEY_JSON: &str = concat!(
            r#"{"step":"key","apiKey":"sk-test","selectedModelId":"deepseek-flash","#,
            r#""selectedThemeId":"BLUE","imported":false,"showImportModes":false,"#,
            r#""selectedImportModeId":"MERGE","crossChatMemory":false,"#,
            r#""thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
        );
        const FULL_JSON: &str = concat!(
            r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","#,
            r#""selectedThemeId":"GREEN","imported":true,"showImportModes":false,"#,
            r#""selectedImportModeId":"RENAME","crossChatMemory":true,"#,
            r#""thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
        );

        /// Snapshot of a live handle, parsed back through the same lenient
        /// restore the controller uses.
        fn parsed(handle: i64) -> OnboardingState {
            OnboardingState::restore(&snapshot(handle).expect("live snapshot"))
                .expect("snapshot must be valid state json")
        }

        fn assert_clean(handle: i64) {
            assert!(parsed(handle).invariants_hold(), "snapshot invariants");
        }

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(dispatch(0, r#"{"type":"next"}"#), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"next"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            assert_clean(handle);

            // next: WELCOME -> KEY (the old next()).
            let key = dispatch(handle, r#"{"type":"next"}"#);
            assert_eq!(
                key.as_deref(),
                Some(concat!(
                    r#"{"step":"key","apiKey":"","selectedModelId":"deepseek-flash","#,
                    r#""selectedThemeId":"BLUE","imported":false,"showImportModes":false,"#,
                    r#""selectedImportModeId":"MERGE","crossChatMemory":false,"#,
                    r#""thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
                ))
            );
            assert_eq!(snapshot(handle), key);

            // Type a key: KEY -> MODEL only because the key is non-blank.
            assert_eq!(
                dispatch(handle, r#"{"type":"setApiKey","value":"sk-test"}"#).as_deref(),
                Some(KEY_JSON)
            );
            let model = dispatch(handle, r#"{"type":"next"}"#).unwrap();
            assert_eq!(parsed(handle).step, OnboardingStep::Model);
            assert_eq!(snapshot(handle), Some(model));

            // Model choice, then BACKUP with the import dialog flow.
            assert!(dispatch(handle, r#"{"type":"setModel","id":"deepseek-v4-pro"}"#).is_some());
            assert_eq!(
                parsed(handle).selected_model_id,
                OnboardingModel::DeepSeekPro
            );
            assert!(dispatch(handle, r#"{"type":"next"}"#).is_some());
            assert_eq!(parsed(handle).step, OnboardingStep::Backup);
            assert!(dispatch(handle, r#"{"type":"setShowImportModes","value":true}"#).is_some());
            assert!(parsed(handle).show_import_modes);
            assert!(dispatch(handle, r#"{"type":"setImportMode","id":"RENAME"}"#).is_some());
            assert!(dispatch(handle, r#"{"type":"setImported","value":true}"#).is_some());
            assert!(parsed(handle).imported);

            // next: BACKUP -> THEME closes the dialog; imported stays.
            assert!(dispatch(handle, r#"{"type":"next"}"#).is_some());
            let theme = parsed(handle);
            assert_eq!(theme.step, OnboardingStep::Theme);
            assert!(!theme.show_import_modes);
            assert!(theme.imported);
            assert!(dispatch(handle, r#"{"type":"setTheme","id":"GREEN"}"#).is_some());
            assert_eq!(parsed(handle).selected_theme_id, OnboardingTheme::Green);
            assert!(dispatch(handle, r#"{"type":"next"}"#).is_some());
            assert_eq!(parsed(handle).step, OnboardingStep::Features);

            // Round-8 feature switches.
            assert!(dispatch(handle, r#"{"type":"setCrossChatMemory","value":true}"#).is_some());
            assert!(dispatch(
                handle,
                r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#
            )
            .is_some());
            assert_eq!(snapshot(handle).as_deref(), Some(FULL_JSON));
            assert_clean(handle);
            assert_eq!(
                parsed(handle).thinking_display,
                ThinkingDisplayState {
                    expand: true,
                    during: ThinkingDuring::Partial,
                    after: ThinkingAfter::Collapse,
                }
            );

            // `next` on FEATURES is a no-op snapshot.
            assert_eq!(
                dispatch(handle, r#"{"type":"next"}"#).as_deref(),
                Some(FULL_JSON)
            );

            // Malformed events: null result, state unchanged.
            for bad in [
                "",
                "not json",
                "[]",
                "null",
                r#"{"type":"explode"}"#,
                r#"{"type":"open"}"#,
                r#"{"type":"setModel"}"#,
                r#"{"type":"setModel","id":1}"#,
                r#"{"type":"setImported","value":"true"}"#,
                r#"{"type":"setThinkingDisplay","value":{"during":"BOGUS"}}"#,
                r#"{"type":"setThinkingDisplay","value":{}}"#,
                r#"{"type":"setThinkingDisplay","value":null}"#,
                r#"{"type":"NEXT"}"#,
                r#"{"type":"next_step"}"#,
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(FULL_JSON));

            // Unknown string ids in set events are ignored no-ops that still
            // return the unchanged snapshot (not null, not an error).
            for noop in [
                r#"{"type":"setModel","id":"gpt-4"}"#,
                r#"{"type":"setTheme","id":"ORANGE"}"#,
                r#"{"type":"setImportMode","id":"OVERWRITE"}"#,
            ] {
                assert_eq!(
                    dispatch(handle, noop).as_deref(),
                    Some(FULL_JSON),
                    "no-op event: {noop}"
                );
            }
            assert_eq!(snapshot(handle).as_deref(), Some(FULL_JSON));

            // previous walks back one step at a time without clearing anything.
            for expected in [
                OnboardingStep::Theme,
                OnboardingStep::Backup,
                OnboardingStep::Model,
                OnboardingStep::Key,
                OnboardingStep::Welcome,
                OnboardingStep::Welcome,
            ] {
                assert!(dispatch(handle, r#"{"type":"previous"}"#).is_some());
                let state = parsed(handle);
                assert_eq!(state.step, expected);
                assert_eq!(state.api_key, "sk-test");
                assert_eq!(state.selected_model_id, OnboardingModel::DeepSeekPro);
                assert_eq!(state.selected_theme_id, OnboardingTheme::Green);
                assert!(state.imported);
                assert_eq!(state.selected_import_mode_id, OnboardingImportMode::Rename);
                assert!(state.cross_chat_memory);
                assert_clean(handle);
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(concat!(
                    r#"{"step":"welcome","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","#,
                    r#""selectedThemeId":"GREEN","imported":true,"showImportModes":false,"#,
                    r#""selectedImportModeId":"RENAME","crossChatMemory":true,"#,
                    r#""thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
                ))
            );

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"previous"}"#), None);
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert_eq!(snapshot(fresh).as_deref(), Some(DEFAULT_JSON));
            assert!(free(fresh));
        }

        #[test]
        fn skip_key_and_backup_key_branch_through_the_handle() {
            // KEY with a key: skipKey clears it and jumps to BACKUP; previous
            // then returns to KEY (no key), and next from there skips MODEL.
            let handle = create(None);
            dispatch(handle, r#"{"type":"next"}"#).unwrap();
            dispatch(handle, r#"{"type":"setApiKey","value":"sk-remove"}"#).unwrap();
            let skipped = dispatch(handle, r#"{"type":"skipKey"}"#).unwrap();
            let state = OnboardingState::restore(&skipped).unwrap();
            assert_eq!(state.step, OnboardingStep::Backup);
            assert_eq!(state.api_key, "");
            assert!(state.invariants_hold());
            assert_eq!(snapshot(handle).as_deref(), Some(skipped.as_str()));
            dispatch(handle, r#"{"type":"previous"}"#).unwrap();
            assert_eq!(parsed(handle).step, OnboardingStep::Key);
            dispatch(handle, r#"{"type":"next"}"#).unwrap();
            assert_eq!(parsed(handle).step, OnboardingStep::Backup);
            // BACKUP without a key goes back to KEY, with a key to MODEL.
            dispatch(handle, r#"{"type":"previous"}"#).unwrap();
            assert_eq!(parsed(handle).step, OnboardingStep::Key);
            dispatch(handle, r#"{"type":"setApiKey","value":"sk-typed"}"#).unwrap();
            dispatch(handle, r#"{"type":"next"}"#).unwrap();
            assert_eq!(parsed(handle).step, OnboardingStep::Model);
            dispatch(handle, r#"{"type":"next"}"#).unwrap();
            assert_eq!(parsed(handle).step, OnboardingStep::Backup);
            dispatch(handle, r#"{"type":"previous"}"#).unwrap();
            assert_eq!(parsed(handle).step, OnboardingStep::Model);
            // skipKey outside KEY is ignored (both step and key stay).
            let before = parsed(handle);
            assert_eq!(
                dispatch(handle, r#"{"type":"skipKey"}"#).as_deref(),
                Some(before.to_json().unwrap().as_str())
            );
            assert_eq!(parsed(handle), before);
            assert!(free(handle));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let saved = FULL_JSON;
            let handle = create(Some(saved));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(saved));
            // A restored handle is a live state machine on its own.
            let theme = dispatch(handle, r#"{"type":"previous"}"#).unwrap();
            let state = OnboardingState::restore(&theme).unwrap();
            assert_eq!(state.step, OnboardingStep::Theme);
            assert!(state.imported);
            assert!(state.cross_chat_memory);
            assert_eq!(state.api_key, "sk-test");
            assert_eq!(snapshot(handle).as_deref(), Some(theme.as_str()));
            let model = dispatch(handle, r#"{"type":"previous"}"#).unwrap();
            let state = OnboardingState::restore(&model).unwrap();
            assert_eq!(state.step, OnboardingStep::Backup);
            assert_eq!(state.api_key, "sk-test");
            assert!(state.imported);
            assert_eq!(snapshot(handle), Some(model));
            assert!(free(handle));

            // Blank, malformed, wrong-shape and wrong-type snapshots all start
            // clean at the legacy defaults.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                "null",
                r#"["welcome","","deepseek-flash","BLUE",false,false,"MERGE",false,{"expand":false,"during":"FULL","after":"EXPAND"}]"#,
                r#"{"step":1}"#,
                r#"{"apiKey":null}"#,
                r#"{"imported":"true"}"#,
                r#"{"showImportModes":1}"#,
                r#"{"thinkingDisplay":[]}"#,
                r#"{"thinkingDisplay":null}"#,
                r#"{"thinkingDisplay":{"during":"BOGUS"}}"#,
                r#"{"selectedThemeId":1}"#,
                r#"{"step":"welcome"} trailing"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(
                    handle, 0,
                    "restore fallback must still create a handle: {bad}"
                );
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Unknown ids inside well-typed JSON fall back per field; valid
            // fields and the raw key are kept.
            let lenient = create(Some(
                r#"{"step":"bogus","apiKey":" sk-keep ","selectedModelId":"gpt-4","selectedThemeId":"ORANGE","imported":true,"selectedImportModeId":"OVERWRITE","crossChatMemory":true,"thinkingDisplay":{"expand":true,"during":"BOGUS","after":"BOGUS"}}"#,
            ));
            let state = parsed(lenient);
            assert_eq!(state.step, OnboardingStep::Welcome);
            assert_eq!(state.api_key, " sk-keep ");
            assert_eq!(state.selected_model_id, OnboardingModel::DeepSeekFlash);
            assert_eq!(state.selected_theme_id, OnboardingTheme::Blue);
            assert!(state.imported);
            assert_eq!(state.selected_import_mode_id, OnboardingImportMode::Merge);
            assert!(state.cross_chat_memory);
            assert_eq!(
                state.thinking_display,
                ThinkingDisplayState {
                    expand: true,
                    during: ThinkingDuring::Full,
                    after: ThinkingAfter::Expand,
                }
            );
            assert!(state.invariants_hold());
            assert!(free(lenient));

            // Inconsistent but well-typed JSON is repaired on the way in:
            // MODEL without a key -> KEY; the dialog flag only survives on BACKUP.
            let repaired = create(Some(
                r#"{"step":"model","apiKey":"","imported":true,"showImportModes":true}"#,
            ));
            assert_eq!(
                snapshot(repaired).as_deref(),
                Some(concat!(
                    r#"{"step":"key","apiKey":"","selectedModelId":"deepseek-flash","#,
                    r#""selectedThemeId":"BLUE","imported":true,"showImportModes":false,"#,
                    r#""selectedImportModeId":"MERGE","crossChatMemory":false,"#,
                    r#""thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
                ))
            );
            assert!(free(repaired));

            let missing_key = create(Some(r#"{"step":"model","showImportModes":true}"#));
            let state = parsed(missing_key);
            assert_eq!(state.step, OnboardingStep::Key);
            assert_eq!(state.api_key, "");
            assert!(!state.show_import_modes);
            assert!(state.invariants_hold());
            assert!(free(missing_key));

            // A keyed MODEL stays MODEL and keeps its key verbatim.
            let keyed = create(Some(r#"{"step":"model","apiKey":" sk-test "}"#));
            let state = parsed(keyed);
            assert_eq!(state.step, OnboardingStep::Model);
            assert_eq!(state.api_key, " sk-test ");
            assert_eq!(state.thinking_display, ThinkingDisplayState::DEFAULT);
            assert!(free(keyed));

            // A BACKUP snapshot with the dialog open is a valid state.
            let backup = create(Some(
                r#"{"step":"backup","apiKey":"sk-test","imported":true,"showImportModes":true,"selectedImportModeId":"SYNC_APPLY","futureField":{"nested":true}}"#,
            ));
            let state = parsed(backup);
            assert_eq!(state.step, OnboardingStep::Backup);
            assert!(state.show_import_modes);
            assert!(state.imported);
            assert_eq!(
                state.selected_import_mode_id,
                OnboardingImportMode::SyncApply
            );
            assert!(!snapshot(backup).unwrap().contains("futureField"));
            assert!(free(backup));

            // Partial snapshots take defaults; unknown future fields are ignored.
            let partial = create(Some(r#"{"step":"features","futureField":{"nested":true}}"#));
            let state = parsed(partial);
            assert_eq!(state.step, OnboardingStep::Features);
            assert_eq!(state.api_key, "");
            assert!(!state.cross_chat_memory);
            assert_eq!(state.thinking_display, ThinkingDisplayState::DEFAULT);
            assert!(!snapshot(partial).unwrap().contains("futureField"));
            assert!(free(partial));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);

            // Advance only `a`: next, key, next -> MODEL on a; b stays fresh.
            dispatch(a, r#"{"type":"next"}"#).unwrap();
            dispatch(a, r#"{"type":"setApiKey","value":"sk-a"}"#).unwrap();
            let a_model = dispatch(a, r#"{"type":"next"}"#).unwrap();
            assert_eq!(parsed(a).step, OnboardingStep::Model);
            assert_eq!(parsed(a).api_key, "sk-a");
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));
            assert_eq!(snapshot(a).as_deref(), Some(a_model.as_str()));

            // Advance only `b`: next -> KEY; a is untouched.
            let b_key = dispatch(b, r#"{"type":"next"}"#).unwrap();
            assert_eq!(parsed(b).step, OnboardingStep::Key);
            assert_eq!(parsed(b).api_key, "");
            assert_eq!(snapshot(b).as_deref(), Some(b_key.as_str()));
            assert_eq!(snapshot(a), Some(a_model.clone()));

            // Different settings on each handle do not bleed across.
            dispatch(a, r#"{"type":"setTheme","id":"RED"}"#).unwrap();
            dispatch(b, r#"{"type":"setTheme","id":"GRAY"}"#).unwrap();
            dispatch(a, r#"{"type":"setCrossChatMemory","value":true}"#).unwrap();
            dispatch(
                a,
                r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
            )
            .unwrap();
            assert_eq!(parsed(a).selected_theme_id, OnboardingTheme::Red);
            assert_eq!(parsed(b).selected_theme_id, OnboardingTheme::Gray);
            assert!(parsed(a).cross_chat_memory);
            assert!(!parsed(b).cross_chat_memory);
            assert_eq!(parsed(b).thinking_display, ThinkingDisplayState::DEFAULT);

            // Closing one handle never invalidates or changes the other.
            let b_before_close = snapshot(b).unwrap();
            assert!(free(a));
            assert_eq!(snapshot(a), None);
            assert_eq!(snapshot(b), Some(b_before_close));
            assert_eq!(parsed(b).step, OnboardingStep::Key);
            assert!(dispatch(b, r#"{"type":"setApiKey","value":"sk-b"}"#).is_some());
            assert_eq!(parsed(b).api_key, "sk-b");
            assert!(free(b));
        }

        #[test]
        fn onboarding_registry_does_not_alias_other_registries() {
            let onboarding = create(None);
            let favorites = super::super::favorites_ui::create(None);
            let history = super::super::history_search::create(None);
            let selection = super::super::selection::create(None);
            let share = super::super::share_selection::create(None);
            let shell = super::super::shell::create(None);
            let composer = super::super::composer_ui::create(None);
            let settings = super::super::settings_nav::create(None);
            for handle in [
                onboarding, favorites, history, selection, share, shell, composer, settings,
            ] {
                assert_ne!(handle, 0);
            }

            // Events through the onboarding handle never change another state.
            dispatch(onboarding, r#"{"type":"next"}"#).unwrap();
            dispatch(
                onboarding,
                r#"{"type":"setApiKey","value":"sk-onboarding"}"#,
            )
            .unwrap();
            dispatch(onboarding, r#"{"type":"setTheme","id":"GREEN"}"#).unwrap();
            let onboarding_current = snapshot(onboarding).unwrap();
            assert_eq!(parsed(onboarding).step, OnboardingStep::Key);
            assert_eq!(parsed(onboarding).selected_theme_id, OnboardingTheme::Green);
            assert_eq!(
                super::super::favorites_ui::snapshot(favorites).as_deref(),
                Some(r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert_eq!(
                super::super::history_search::snapshot(history).as_deref(),
                Some(
                    r#"{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}"#
                )
            );
            assert_eq!(
                super::super::selection::snapshot(selection).as_deref(),
                Some(r#"{"owner":"","active":false,"selectedIds":[]}"#)
            );
            assert_eq!(
                super::super::share_selection::snapshot(share).as_deref(),
                Some(r#"{"active":false,"selectedIds":[]}"#)
            );
            let shell_json = super::super::shell::snapshot(shell).unwrap();
            assert!(shell_json.contains(r#""route":"chat""#));
            assert!(!shell_json.contains("apiKey"));
            let composer_json = super::super::composer_ui::snapshot(composer).unwrap();
            assert!(composer_json.contains(r#""panel":"none""#));
            assert!(!composer_json.contains("apiKey"));
            assert_eq!(
                super::super::settings_nav::snapshot(settings).as_deref(),
                Some(r#"{"page":"root","editingProfileId":null,"serviceVisit":0}"#)
            );

            // Even though every registry starts numbering at 1, a handle is
            // only meaningful to the family that issued it: ids never issued
            // by the onboarding registry are rejected.
            let foreign_id = favorites + 10_000_000;
            assert_eq!(snapshot(foreign_id), None);
            assert!(!free(foreign_id));
            assert_eq!(dispatch(foreign_id, r#"{"type":"next"}"#), None);

            // Events in the other seven families do not touch onboarding state.
            super::super::favorites_ui::dispatch(
                favorites,
                r#"{"type":"updateQuery","value":"needle"}"#,
            )
            .unwrap();
            super::super::history_search::dispatch(
                history,
                r#"{"type":"updateQuery","value":"other"}"#,
            )
            .unwrap();
            super::super::selection::dispatch(
                selection,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            let groups = r#"[{"id":"g1","available":true,"messageIds":["m1"]}]"#;
            super::super::share_selection::dispatch(
                share,
                &format!(r#"{{"type":"begin","messageId":"m1","groups":{groups}}}"#),
            )
            .unwrap();
            super::super::shell::dispatch(shell, r#"{"type":"openSettings","entry":"image_api"}"#)
                .unwrap();
            super::super::composer_ui::dispatch(composer, r#"{"type":"toggleExpanded"}"#).unwrap();
            super::super::settings_nav::dispatch(settings, r#"{"type":"openProfile","id":"p-1"}"#)
                .unwrap();
            assert_eq!(
                snapshot(onboarding).as_deref(),
                Some(onboarding_current.as_str())
            );
            let onboarding_json = snapshot(onboarding).unwrap();
            assert!(!onboarding_json.contains("query"));
            assert!(!onboarding_json.contains("page"));
            assert!(!onboarding_json.contains("route"));
            assert!(!onboarding_json.contains("selectedIds"));

            // Freeing the onboarding handle does not invalidate the live others.
            assert!(free(onboarding));
            assert_eq!(snapshot(onboarding), None);
            assert!(super::super::favorites_ui::snapshot(favorites)
                .unwrap()
                .contains(r#""query":"needle""#));
            assert!(super::super::history_search::snapshot(history)
                .unwrap()
                .contains(r#""query":"other""#));
            assert!(super::super::selection::snapshot(selection)
                .unwrap()
                .contains(r#""selectedIds":["a"]"#));
            assert!(super::super::share_selection::snapshot(share)
                .unwrap()
                .contains(r#""selectedIds":["g1"]"#));
            assert!(super::super::shell::snapshot(shell)
                .unwrap()
                .contains(r#""settingsEntry":"image_api""#));
            assert!(super::super::composer_ui::snapshot(composer)
                .unwrap()
                .contains(r#""composerExpanded":true"#));
            assert_eq!(
                super::super::settings_nav::snapshot(settings).as_deref(),
                Some(r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":0}"#)
            );
            assert!(super::super::favorites_ui::free(favorites));
            assert!(super::super::history_search::free(history));
            assert!(super::super::selection::free(selection));
            assert!(super::super::share_selection::free(share));
            assert!(super::super::shell::free(shell));
            assert!(super::super::composer_ui::free(composer));
            assert!(super::super::settings_nav::free(settings));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            // Start on FEATURES with every other field non-default. Workers
            // only touch the two feature switches, each ending with the same
            // final pair of events (thinking policy then cross-chat memory).
            // Whatever the interleaving, the last event is a
            // `setCrossChatMemory(true)` and the last thinking event is the
            // final policy, so the final snapshot is fully deterministic.
            let start = concat!(
                r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","#,
                r#""selectedThemeId":"PURPLE","imported":true,"showImportModes":false,"#,
                r#""selectedImportModeId":"RENAME","crossChatMemory":false,"#,
                r#""thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
            );
            let handle = create(Some(start));
            let workers: Vec<_> = (0..4)
                .map(|worker| {
                    std::thread::spawn(move || {
                        for iteration in 0..25 {
                            let cross = (worker + iteration) % 2 == 0;
                            let switched = dispatch(
                                handle,
                                &format!(
                                    r#"{{"type":"setCrossChatMemory","value":{cross}}}"#
                                ),
                            )
                            .expect("setCrossChatMemory must succeed");
                            let state = OnboardingState::restore(&switched).expect("valid snapshot");
                            assert_eq!(state.cross_chat_memory, cross);
                            assert!(state.invariants_hold());

                            let policy = if cross {
                                r#"{"expand":true,"during":"FULL","after":"COLLAPSE"}"#
                            } else {
                                r#"{"expand":false,"during":"PARTIAL","after":"EXPAND"}"#
                            };
                            let switched = dispatch(
                                handle,
                                &format!(r#"{{"type":"setThinkingDisplay","value":{policy}}}"#),
                            )
                            .expect("setThinkingDisplay must succeed");
                            let state = OnboardingState::restore(&switched).expect("valid snapshot");
                            assert_eq!(state.thinking_display.expand, cross);
                            assert_eq!(state.thinking_display.during, if cross {
                                ThinkingDuring::Full
                            } else {
                                ThinkingDuring::Partial
                            });
                            assert_eq!(state.thinking_display.after, if cross {
                                ThinkingAfter::Collapse
                            } else {
                                ThinkingAfter::Expand
                            });
                            // Unrelated fields are never lost or torn by the
                            // concurrent feature-switch events.
                            assert_eq!(state.step, OnboardingStep::Features);
                            assert_eq!(state.api_key, "sk-test");
                            assert_eq!(state.selected_model_id, OnboardingModel::DeepSeekPro);
                            assert_eq!(state.selected_theme_id, OnboardingTheme::Purple);
                            assert!(state.imported);
                            assert!(!state.show_import_modes);
                            assert_eq!(
                                state.selected_import_mode_id,
                                OnboardingImportMode::Rename
                            );
                            assert!(state.invariants_hold());
                        }
                        // Final pair: identical across every worker.
                        dispatch(
                            handle,
                            r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
                        )
                        .expect("final thinking policy must succeed");
                        dispatch(handle, r#"{"type":"setCrossChatMemory","value":true}"#)
                            .expect("final cross-chat memory must succeed");
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(concat!(
                    r#"{"step":"features","apiKey":"sk-test","selectedModelId":"deepseek-v4-pro","#,
                    r#""selectedThemeId":"PURPLE","imported":true,"showImportModes":false,"#,
                    r#""selectedImportModeId":"RENAME","crossChatMemory":true,"#,
                    r#""thinkingDisplay":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
                ))
            );
            assert_eq!(parsed(handle).cross_chat_memory, true);
            assert_clean(handle);
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            let handle = create(None);

            // Walk a mix of next / previous / skipKey / every setter, comparing
            // every snapshot with the direct Rust transition.
            let mut expected = OnboardingState::default();
            let steps: Vec<(&str, OnboardingEvent)> = vec![
                (r#"{"type":"next"}"#, OnboardingEvent::Next),
                (
                    r#"{"type":"setApiKey","value":"sk-test"}"#,
                    OnboardingEvent::SetApiKey {
                        value: "sk-test".into(),
                    },
                ),
                (r#"{"type":"next"}"#, OnboardingEvent::Next),
                (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
                (r#"{"type":"skipKey"}"#, OnboardingEvent::SkipKey),
                (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
                (
                    r#"{"type":"setApiKey","value":" sk-again "}"#,
                    OnboardingEvent::SetApiKey {
                        value: " sk-again ".into(),
                    },
                ),
                (r#"{"type":"next"}"#, OnboardingEvent::Next),
                (
                    r#"{"type":"setModel","id":"deepseek-v4-pro"}"#,
                    OnboardingEvent::SetModel {
                        id: "deepseek-v4-pro".into(),
                    },
                ),
                (r#"{"type":"next"}"#, OnboardingEvent::Next),
                (
                    r#"{"type":"setShowImportModes","value":true}"#,
                    OnboardingEvent::SetShowImportModes { value: true },
                ),
                (
                    r#"{"type":"setImportMode","id":"SYNC_APPLY"}"#,
                    OnboardingEvent::SetImportMode {
                        id: "SYNC_APPLY".into(),
                    },
                ),
                (
                    r#"{"type":"setImported","value":true}"#,
                    OnboardingEvent::SetImported { value: true },
                ),
                (r#"{"type":"next"}"#, OnboardingEvent::Next),
                (
                    r#"{"type":"setTheme","id":"GRAY"}"#,
                    OnboardingEvent::SetTheme { id: "GRAY".into() },
                ),
                (r#"{"type":"next"}"#, OnboardingEvent::Next),
                (
                    r#"{"type":"setCrossChatMemory","value":true}"#,
                    OnboardingEvent::SetCrossChatMemory { value: true },
                ),
                (
                    r#"{"type":"setThinkingDisplay","value":{"expand":true,"during":"PARTIAL","after":"COLLAPSE"}}"#,
                    OnboardingEvent::SetThinkingDisplay {
                        value: ThinkingDisplayState {
                            expand: true,
                            during: ThinkingDuring::Partial,
                            after: ThinkingAfter::Collapse,
                        },
                    },
                ),
                (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
                (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
                (
                    r#"{"type":"setShowImportModes","value":false}"#,
                    OnboardingEvent::SetShowImportModes { value: false },
                ),
                (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
                (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
                (r#"{"type":"previous"}"#, OnboardingEvent::Previous),
                (
                    r#"{"type":"setApiKey","value":""}"#,
                    OnboardingEvent::SetApiKey { value: "".into() },
                ),
                (
                    r#"{"type":"setTheme","id":"BLUE"}"#,
                    OnboardingEvent::SetTheme { id: "BLUE".into() },
                ),
                (
                    r#"{"type":"setCrossChatMemory","value":false}"#,
                    OnboardingEvent::SetCrossChatMemory { value: false },
                ),
                (
                    r#"{"type":"setThinkingDisplay","value":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
                    OnboardingEvent::SetThinkingDisplay {
                        value: ThinkingDisplayState::DEFAULT,
                    },
                ),
                // From WELCOME the "Later" link has no meaning: true no-op.
                (r#"{"type":"skipKey"}"#, OnboardingEvent::SkipKey),
            ];
            for (json, event) in steps {
                let actual = dispatch(handle, json).expect("well-formed event");
                expected = expected.apply(&event);
                assert!(expected.invariants_hold());
                assert_eq!(actual, expected.to_json().unwrap(), "event {json}");
                assert_eq!(snapshot(handle).as_deref(), Some(actual.as_str()));
            }
            // Final state: WELCOME with the key cleared, the Pro model and
            // backup choices kept, and default theme/feature switches.
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(concat!(
                    r#"{"step":"welcome","apiKey":"","selectedModelId":"deepseek-v4-pro","#,
                    r#""selectedThemeId":"BLUE","imported":true,"showImportModes":false,"#,
                    r#""selectedImportModeId":"SYNC_APPLY","crossChatMemory":false,"#,
                    r#""thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}"#,
                ))
            );
            assert_eq!(
                expected,
                OnboardingState {
                    step: OnboardingStep::Welcome,
                    api_key: String::new(),
                    selected_model_id: OnboardingModel::DeepSeekPro,
                    selected_theme_id: OnboardingTheme::Blue,
                    imported: true,
                    show_import_modes: false,
                    selected_import_mode_id: OnboardingImportMode::SyncApply,
                    cross_chat_memory: false,
                    thinking_display: ThinkingDisplayState::DEFAULT,
                }
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    onboarding::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        onboarding::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = onboarding::guarded(false, || onboarding::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    onboarding::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = onboarding::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    onboarding::guarded(null_mut(), || {
        let Some(snapshot) = onboarding::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Opaque chat-selection / draft-ownership handles for the JNI control surface.
///
/// The Kotlin `ChatSelectionController` owns one `jlong` per instance. Handles
/// are monotonically increasing ids into this process-local registry rather
/// than raw pointers: `0`, any never-issued value, a freed handle and a double
/// `chatSelectionFree` are all rejected without dereferencing memory. Each
/// state is a `Box<Mutex<ChatSelectionState>>`; the registry lock is held while
/// a state is used, so `chatSelectionFree` can never race a dispatch or
/// snapshot on the same handle. No Android, Activity or Context object is
/// retained here.
///
/// This registry is independent of `mod shell`, `mod composer_ui`, `mod
/// selection`, `mod share_selection`, `mod history_search`, `mod favorites_ui`,
/// `mod settings_nav` and `mod onboarding`: each starts its own id sequence at
/// 1, and an id is only ever passed to the JNI family that issued it. The state
/// machines are separate values and cannot alias each other. The `close` event
/// only resets the snapshot (composer owner, delete-selection flag and text
/// selection id back to their defaults); the handle stays alive for later
/// events, while `chatSelectionFree` releases it for good.
mod chat_selection {
    use chat_ui::ChatSelectionState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatSelectionState>>>>> =
        OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatSelectionState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            // A panic elsewhere while holding the registry lock must not turn
            // every later chat-selection call into a failure; the map is only
            // touched by short, non-panicking insert/remove/lookup operations.
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Runs one JNI entry point without letting a panic cross the FFI
    /// boundary. Rust panics inside `extern "system"` would otherwise abort.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java `null`/unreadable restore) and blank,
    /// malformed or incompatible restore JSON all start from `Default`.
    /// Chat selection is a rebuildable UI snapshot, so a corrupt saved state
    /// must never block startup. Returns `0` only if a handle cannot be
    /// allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatSelectionState::restore(json).unwrap_or_default(),
            None => ChatSelectionState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                // Counter wrapped (never in practice); restart without reusing 0.
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or a dead handle returns `None` and leaves the state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        // Serialize before committing so a (theoretical) encoding failure
        // cannot advance Rust while reporting null to Kotlin.
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle. Returns `false` for 0, unknown and already-freed
    /// handles; repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use chat_ui::ChatSelectionEvent;

        const DEFAULT_JSON: &str = concat!(
            r#"{"composerOwner":null,"deleteSelectionMode":false,"#,
            r#""textSelectionMessageId":null}"#,
        );
        const FULL_JSON: &str = concat!(
            r#"{"composerOwner":"conv-1","deleteSelectionMode":true,"#,
            r#""textSelectionMessageId":"m1"}"#,
        );

        /// Snapshot of a live handle, parsed back through the same lenient
        /// restore the controller uses.
        fn parsed(handle: i64) -> ChatSelectionState {
            ChatSelectionState::restore(&snapshot(handle).expect("live snapshot"))
                .expect("snapshot must be valid state json")
        }

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0), "free(0) must always be false");
            assert_eq!(
                dispatch(0, r#"{"type":"setDeleteSelectionMode","value":true}"#),
                None
            );
            assert_eq!(dispatch(0, r#"{"type":"close"}"#), None);
            assert_eq!(snapshot(0), None);
            // These ids are never issued (ids start at 1 and only increase), so
            // they cannot belong to another test's live handle. Avoid small
            // positive guesses: tests share this process-local registry.
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"close"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
            // Freeing an unknown handle twice is harmless.
            assert!(!free(4_000_000_000));
            assert!(!free(4_000_000_000));
        }

        #[test]
        fn lifecycle_create_dispatch_snapshot_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            assert_eq!(parsed(handle), ChatSelectionState::default());

            // composerOwner: assigned verbatim at the end of the switch effect.
            let owned =
                dispatch(handle, r#"{"type":"setComposerOwner","id":"conv-1"}"#).unwrap();
            assert_eq!(
                owned,
                concat!(
                    r#"{"composerOwner":"conv-1","deleteSelectionMode":false,"#,
                    r#""textSelectionMessageId":null}"#,
                )
            );
            assert_eq!(snapshot(handle), Some(owned));

            // deleteSelectionMode: toggled without touching the other fields.
            let deleting =
                dispatch(handle, r#"{"type":"setDeleteSelectionMode","value":true}"#).unwrap();
            assert_eq!(
                deleting,
                concat!(
                    r#"{"composerOwner":"conv-1","deleteSelectionMode":true,"#,
                    r#""textSelectionMessageId":null}"#,
                )
            );
            assert_eq!(snapshot(handle), Some(deleting));

            // textSelectionMessageId: begin sets the owning message id.
            let begun = dispatch(handle, r#"{"type":"beginTextSelection","messageId":"m1"}"#)
                .unwrap();
            assert_eq!(begun, FULL_JSON);
            assert_eq!(snapshot(handle), Some(begun.clone()));

            // Conditional dismiss: a different id is a well-formed no-op, the
            // exact id clears only the text selection.
            let kept = dispatch(handle, r#"{"type":"dismissTextSelection","messageId":"other"}"#)
                .unwrap();
            assert_eq!(kept, FULL_JSON);
            let dismissed =
                dispatch(handle, r#"{"type":"dismissTextSelection","messageId":"m1"}"#).unwrap();
            assert_eq!(
                dismissed,
                concat!(
                    r#"{"composerOwner":"conv-1","deleteSelectionMode":true,"#,
                    r#""textSelectionMessageId":null}"#,
                )
            );
            assert_eq!(snapshot(handle), Some(dismissed.clone()));

            // Malformed event: null result, state unchanged.
            for bad in [
                "not json",
                r#"{"type":"explode"}"#,
                r#"{"type":"setComposerOwner","id":1}"#,
                r#"{"type":"setDeleteSelectionMode"}"#,
                r#"{"type":"setDeleteSelectionMode","value":"yes"}"#,
                r#"{"type":"beginTextSelection"}"#,
                r#"{"type":"beginTextSelection","messageId":1}"#,
                r#"{"type":"dismissTextSelection","messageId":5}"#,
                r#"{"type":"begin_text_selection","messageId":"m2"}"#,
                "",
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(dismissed.as_str()));

            // The `close` event resets the snapshot but keeps the handle alive.
            let closed = dispatch(handle, r#"{"type":"close"}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            // The same handle accepts new events after close.
            let owner =
                dispatch(handle, r#"{"type":"setComposerOwner","id":"conv-2"}"#).unwrap();
            assert!(owner.contains(r#""composerOwner":"conv-2""#));
            let cleared = dispatch(handle, r#"{"type":"clearComposerOwner"}"#).unwrap();
            assert_eq!(cleared, DEFAULT_JSON);

            assert!(free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"close"}"#), None);
            assert!(!free(handle), "double free must be safe and report false");

            // Handle ids are not reused immediately, so a stale id stays dead.
            let fresh = create(None);
            assert_ne!(fresh, 0);
            assert_ne!(fresh, handle);
            assert!(free(fresh));
        }

        #[test]
        fn restore_uses_saved_state_and_falls_back_to_default() {
            let handle = create(Some(FULL_JSON));
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(FULL_JSON));
            assert!(free(handle));

            // Blank, malformed and wrong-shape snapshots all start clean.
            for bad in [
                "",
                "   ",
                "not json",
                "{",
                "[]",
                "null",
                r#"{"composerOwner":1}"#,
                r#"{"deleteSelectionMode":"yes"}"#,
                r#"{"textSelectionMessageId":[1]}"#,
                r#"{"composerOwner":null,"deleteSelectionMode":null}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(
                    handle, 0,
                    "restore fallback must still create a handle: {bad}"
                );
                assert_eq!(
                    snapshot(handle).as_deref(),
                    Some(DEFAULT_JSON),
                    "restore fallback for {bad}"
                );
                assert!(free(handle));
            }

            // Blank ids are repaired to null on the way in (the boolean and
            // every non-blank id survive).
            let repaired = create(Some(
                r#"{"composerOwner":"  ","deleteSelectionMode":true,"textSelectionMessageId":"\t"}"#,
            ));
            assert_eq!(
                snapshot(repaired).as_deref(),
                Some(concat!(
                    r#"{"composerOwner":null,"deleteSelectionMode":true,"#,
                    r#""textSelectionMessageId":null}"#,
                ))
            );
            assert!(free(repaired));

            // Non-blank ids are kept verbatim (not trimmed) on restore.
            let kept = create(Some(
                r#"{"composerOwner":"  conv-2  ","deleteSelectionMode":false,"textSelectionMessageId":"  m2  "}"#,
            ));
            assert_eq!(
                snapshot(kept).as_deref(),
                Some(
                    r#"{"composerOwner":"  conv-2  ","deleteSelectionMode":false,"textSelectionMessageId":"  m2  "}"#
                )
            );
            assert!(free(kept));
        }

        #[test]
        fn handles_are_independent() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);
            let a_next =
                dispatch(a, r#"{"type":"setComposerOwner","id":"conv-a"}"#).unwrap();
            assert_eq!(
                a_next,
                concat!(
                    r#"{"composerOwner":"conv-a","deleteSelectionMode":false,"#,
                    r#""textSelectionMessageId":null}"#,
                )
            );
            assert_eq!(snapshot(b).as_deref(), Some(DEFAULT_JSON));
            assert!(free(a));
            // Freeing `a` never affects `b`, which accepts a new text selection.
            let b_next =
                dispatch(b, r#"{"type":"beginTextSelection","messageId":"m-b"}"#).unwrap();
            assert_eq!(
                b_next,
                concat!(
                    r#"{"composerOwner":null,"deleteSelectionMode":false,"#,
                    r#""textSelectionMessageId":"m-b"}"#,
                )
            );
            assert_eq!(dispatch(a, r#"{"type":"close"}"#), None);
            assert_eq!(snapshot(a), None);
            assert!(free(b));
        }

        #[test]
        fn chat_selection_registry_does_not_alias_other_registries() {
            let chat = create(None);
            let shell = super::super::shell::create(None);
            let composer = super::super::composer_ui::create(None);
            let selection = super::super::selection::create(None);
            let share = super::super::share_selection::create(None);
            let history = super::super::history_search::create(None);
            let favorites = super::super::favorites_ui::create(None);
            let settings = super::super::settings_nav::create(None);
            let onboarding = super::super::onboarding::create(None);
            for handle in [
                chat, shell, composer, selection, share, history, favorites, settings, onboarding,
            ] {
                assert_ne!(handle, 0);
            }

            let onboarding_before = super::super::onboarding::snapshot(onboarding).unwrap();
            let shell_before = super::super::shell::snapshot(shell).unwrap();
            let composer_before = super::super::composer_ui::snapshot(composer).unwrap();

            // Events through the chat-selection handle never change another
            // registry's state.
            dispatch(chat, r#"{"type":"setComposerOwner","id":"conv-1"}"#).unwrap();
            dispatch(chat, r#"{"type":"setDeleteSelectionMode","value":true}"#).unwrap();
            dispatch(chat, r#"{"type":"beginTextSelection","messageId":"m1"}"#).unwrap();
            assert_eq!(snapshot(chat).as_deref(), Some(FULL_JSON));
            assert_eq!(
                super::super::favorites_ui::snapshot(favorites).as_deref(),
                Some(r#"{"query":"","folderFilter":null,"searchGeneration":0,"groupModeId":"CONVERSATION","sortModeId":"NEWEST","collapsedGroupKeys":[]}"#)
            );
            assert_eq!(
                super::super::history_search::snapshot(history).as_deref(),
                Some(
                    r#"{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}"#
                )
            );
            assert_eq!(
                super::super::selection::snapshot(selection).as_deref(),
                Some(r#"{"owner":"","active":false,"selectedIds":[]}"#)
            );
            assert_eq!(
                super::super::share_selection::snapshot(share).as_deref(),
                Some(r#"{"active":false,"selectedIds":[]}"#)
            );
            assert_eq!(
                super::super::settings_nav::snapshot(settings).as_deref(),
                Some(r#"{"page":"root","editingProfileId":null,"serviceVisit":0}"#)
            );
            assert_eq!(
                super::super::onboarding::snapshot(onboarding).as_deref(),
                Some(onboarding_before.as_str())
            );
            assert_eq!(
                super::super::shell::snapshot(shell).as_deref(),
                Some(shell_before.as_str())
            );
            assert_eq!(
                super::super::composer_ui::snapshot(composer).as_deref(),
                Some(composer_before.as_str())
            );

            // Even though every registry starts numbering at 1, an id is only
            // meaningful to the family that issued it. Never-issued ids are
            // rejected here too.
            let foreign_id = onboarding + 10_000_000;
            assert_eq!(snapshot(foreign_id), None);
            assert_eq!(dispatch(foreign_id, r#"{"type":"close"}"#), None);
            assert!(!free(foreign_id));

            // Events in the other eight families do not touch chat state.
            super::super::favorites_ui::dispatch(
                favorites,
                r#"{"type":"updateQuery","value":"needle"}"#,
            )
            .unwrap();
            super::super::history_search::dispatch(
                history,
                r#"{"type":"updateQuery","value":"other"}"#,
            )
            .unwrap();
            super::super::selection::dispatch(
                selection,
                r#"{"type":"enter","owner":"history","initial":"a"}"#,
            )
            .unwrap();
            let groups = r#"[{"id":"g1","available":true,"messageIds":["m1"]}]"#;
            super::super::share_selection::dispatch(
                share,
                &format!(r#"{{"type":"begin","messageId":"m1","groups":{groups}}}"#),
            )
            .unwrap();
            super::super::shell::dispatch(shell, r#"{"type":"openSettings","entry":"image_api"}"#)
                .unwrap();
            super::super::composer_ui::dispatch(composer, r#"{"type":"toggleExpanded"}"#).unwrap();
            super::super::settings_nav::dispatch(settings, r#"{"type":"openProfile","id":"p-1"}"#)
                .unwrap();
            super::super::onboarding::dispatch(onboarding, r#"{"type":"next"}"#).unwrap();
            assert_eq!(snapshot(chat).as_deref(), Some(FULL_JSON));
            let chat_json = snapshot(chat).unwrap();
            assert!(!chat_json.contains("query"));
            assert!(!chat_json.contains("page"));
            assert!(!chat_json.contains("route"));
            assert!(!chat_json.contains("selectedIds"));
            assert!(!chat_json.contains("step"));

            // Freeing the chat handle does not invalidate the live others.
            assert!(free(chat));
            assert_eq!(snapshot(chat), None);
            assert!(super::super::favorites_ui::snapshot(favorites)
                .unwrap()
                .contains(r#""query":"needle""#));
            assert!(super::super::history_search::snapshot(history)
                .unwrap()
                .contains(r#""query":"other""#));
            assert!(super::super::selection::snapshot(selection)
                .unwrap()
                .contains(r#""selectedIds":["a"]"#));
            assert!(super::super::share_selection::snapshot(share)
                .unwrap()
                .contains(r#""selectedIds":["g1"]"#));
            assert!(super::super::shell::snapshot(shell)
                .unwrap()
                .contains(r#""settingsEntry":"image_api""#));
            assert!(super::super::composer_ui::snapshot(composer)
                .unwrap()
                .contains(r#""composerExpanded":true"#));
            assert_eq!(
                super::super::settings_nav::snapshot(settings).as_deref(),
                Some(r#"{"page":"api_profile","editingProfileId":"p-1","serviceVisit":0}"#)
            );
            assert!(super::super::onboarding::snapshot(onboarding)
                .unwrap()
                .contains(r#""step":"key""#));
            assert!(super::super::favorites_ui::free(favorites));
            assert!(super::super::history_search::free(history));
            assert!(super::super::selection::free(selection));
            assert!(super::super::share_selection::free(share));
            assert!(super::super::shell::free(shell));
            assert!(super::super::composer_ui::free(composer));
            assert!(super::super::settings_nav::free(settings));
            assert!(super::super::onboarding::free(onboarding));
        }

        #[test]
        fn concurrent_dispatch_on_one_handle_is_serialized() {
            let handle = create(None);
            // Seed every field so a lost or torn update would be visible.
            dispatch(handle, r#"{"type":"setComposerOwner","id":"seed-owner"}"#).unwrap();
            dispatch(handle, r#"{"type":"setDeleteSelectionMode","value":false}"#).unwrap();
            dispatch(handle, r#"{"type":"beginTextSelection","messageId":"seed-message"}"#)
                .unwrap();

            let workers: Vec<_> = (0..4)
                .map(|worker| {
                    std::thread::spawn(move || {
                        for iteration in 0..25 {
                            // Every event touches exactly one field; the
                            // snapshot returned by this dispatch is the state
                            // immediately after *this* event (the state lock
                            // is held across apply + serialize + commit).
                            let owner = format!("owner-{worker}-{iteration}");
                            let switched = dispatch(
                                handle,
                                &format!(
                                    r#"{{"type":"setComposerOwner","id":"{owner}"}}"#
                                ),
                            )
                            .expect("setComposerOwner must succeed");
                            let state =
                                ChatSelectionState::restore(&switched).expect("valid snapshot");
                            assert_eq!(state.composer_owner.as_deref(), Some(owner.as_str()));
                            assert!(state.text_selection_message_id.is_some());
                            assert!(state.invariants_hold());

                            let message = format!("message-{worker}-{iteration}");
                            let begun = dispatch(
                                handle,
                                &format!(
                                    r#"{{"type":"beginTextSelection","messageId":"{message}"}}"#
                                ),
                            )
                            .expect("beginTextSelection must succeed");
                            let state =
                                ChatSelectionState::restore(&begun).expect("valid snapshot");
                            assert_eq!(
                                state.text_selection_message_id.as_deref(),
                                Some(message.as_str())
                            );
                            assert!(state.composer_owner.is_some());
                            assert!(state.invariants_hold());

                            // A conditional dismiss for a message that is never
                            // the current one must never clear the selection.
                            let kept = dispatch(
                                handle,
                                r#"{"type":"dismissTextSelection","messageId":"never-current"}"#,
                            )
                            .expect("conditional dismiss must succeed");
                            let state =
                                ChatSelectionState::restore(&kept).expect("valid snapshot");
                            assert!(state.text_selection_message_id.is_some());
                            assert!(state.composer_owner.is_some());
                            assert!(state.invariants_hold());
                            assert_eq!(
                                ChatSelectionState::restore(&snapshot(handle).unwrap())
                                    .unwrap()
                                    .invariants_hold(),
                                true
                            );
                        }
                        // Final deterministic writes shared by every worker:
                        // each touches a different field, so any interleaving
                        // ends with the same three values.
                        dispatch(handle, r#"{"type":"setComposerOwner","id":"final-owner"}"#)
                            .expect("final owner must succeed");
                        dispatch(handle, r#"{"type":"setDeleteSelectionMode","value":true}"#)
                            .expect("final delete mode must succeed");
                        dispatch(
                            handle,
                            r#"{"type":"beginTextSelection","messageId":"final-message"}"#,
                        )
                        .expect("final text selection must succeed");
                    })
                })
                .collect();
            for worker in workers {
                worker.join().expect("worker must not panic");
            }
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(concat!(
                    r#"{"composerOwner":"final-owner","deleteSelectionMode":true,"#,
                    r#""textSelectionMessageId":"final-message"}"#,
                ))
            );
            assert_eq!(parsed(handle).composer_owner.as_deref(), Some("final-owner"));
            assert!(parsed(handle).delete_selection_mode);
            assert_eq!(
                parsed(handle).text_selection_message_id.as_deref(),
                Some("final-message")
            );
            assert!(free(handle));
        }

        #[test]
        fn events_cross_the_handle_with_the_rust_state_machine_semantics() {
            use chat_ui::ChatSelectionEvent as E;

            let handle = create(None);
            let mut expected = ChatSelectionState::default();
            let steps: Vec<(&str, ChatSelectionEvent)> = vec![
                (
                    r#"{"type":"setComposerOwner","id":"conv-1"}"#,
                    E::SetComposerOwner {
                        id: Some("conv-1".into()),
                    },
                ),
                (
                    r#"{"type":"setDeleteSelectionMode","value":true}"#,
                    E::SetDeleteSelectionMode { value: true },
                ),
                (
                    r#"{"type":"beginTextSelection","messageId":"m1"}"#,
                    E::BeginTextSelection {
                        message_id: "m1".into(),
                    },
                ),
                (
                    r#"{"type":"dismissTextSelection","messageId":"m2"}"#,
                    E::DismissTextSelection {
                        message_id: Some("m2".into()),
                    },
                ),
                (
                    r#"{"type":"dismissTextSelection","messageId":"m1"}"#,
                    E::DismissTextSelection {
                        message_id: Some("m1".into()),
                    },
                ),
                (
                    r#"{"type":"beginTextSelection","messageId":"m2"}"#,
                    E::BeginTextSelection {
                        message_id: "m2".into(),
                    },
                ),
                (
                    r#"{"type":"setComposerOwner","id":"  conv-2  "}"#,
                    E::SetComposerOwner {
                        id: Some("  conv-2  ".into()),
                    },
                ),
                (
                    r#"{"type":"dismissTextSelection","messageId":null}"#,
                    E::DismissTextSelection { message_id: None },
                ),
                (
                    r#"{"type":"beginTextSelection","messageId":"m3"}"#,
                    E::BeginTextSelection {
                        message_id: "m3".into(),
                    },
                ),
                (
                    r#"{"type":"dismissTextSelection"}"#,
                    E::DismissTextSelection { message_id: None },
                ),
                (
                    r#"{"type":"beginTextSelection","messageId":"m4"}"#,
                    E::BeginTextSelection {
                        message_id: "m4".into(),
                    },
                ),
                (r#"{"type":"close"}"#, E::Close),
                (
                    r#"{"type":"setComposerOwner","id":"conv-3"}"#,
                    E::SetComposerOwner {
                        id: Some("conv-3".into()),
                    },
                ),
                (
                    r#"{"type":"clearComposerOwner"}"#,
                    E::ClearComposerOwner,
                ),
                (
                    r#"{"type":"setDeleteSelectionMode","value":false}"#,
                    E::SetDeleteSelectionMode { value: false },
                ),
                (
                    r#"{"type":"beginTextSelection","messageId":"m5"}"#,
                    E::BeginTextSelection {
                        message_id: "m5".into(),
                    },
                ),
                (
                    r#"{"type":"setComposerOwner","id":null}"#,
                    E::SetComposerOwner { id: None },
                ),
                (
                    r#"{"type":"setComposerOwner","id":"   "}"#,
                    E::SetComposerOwner {
                        id: Some("   ".into()),
                    },
                ),
                (
                    r#"{"type":"beginTextSelection","messageId":"   "}"#,
                    E::BeginTextSelection {
                        message_id: "   ".into(),
                    },
                ),
                (r#"{"type":"close"}"#, E::Close),
            ];
            for (json, event) in steps {
                let actual = dispatch(handle, json).expect("well-formed event");
                expected = expected.apply(&event);
                assert!(expected.invariants_hold());
                assert_eq!(actual, expected.to_json().unwrap(), "event {json}");
                assert_eq!(snapshot(handle).as_deref(), Some(actual.as_str()));
            }
            // Final state: default after the last `close`.
            assert_eq!(expected, ChatSelectionState::default());
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            assert!(free(handle));
        }

        #[test]
        fn malformed_events_are_rejected_and_blank_ids_normalize_at_the_bridge() {
            let handle = create(None);
            dispatch(handle, r#"{"type":"setComposerOwner","id":"conv-1"}"#).unwrap();
            dispatch(handle, r#"{"type":"setDeleteSelectionMode","value":true}"#).unwrap();
            dispatch(handle, r#"{"type":"beginTextSelection","messageId":"m1"}"#).unwrap();
            assert_eq!(snapshot(handle).as_deref(), Some(FULL_JSON));

            for bad in [
                "",
                "not json",
                "[]",
                "null",
                r#""close""#,
                r#"{"type":"explode"}"#,
                r#"{"type":"setComposerOwner","id":1}"#,
                r#"{"type":"setComposerOwner","id":[]}"#,
                r#"{"type":"setComposerOwner","id":true}"#,
                r#"{"type":"setDeleteSelectionMode"}"#,
                r#"{"type":"setDeleteSelectionMode","value":"yes"}"#,
                r#"{"type":"setDeleteSelectionMode","value":null}"#,
                r#"{"type":"beginTextSelection"}"#,
                r#"{"type":"beginTextSelection","messageId":1}"#,
                r#"{"type":"beginTextSelection","messageId":null}"#,
                r#"{"type":"dismissTextSelection","messageId":5}"#,
                r#"{"type":"set_delete_selection_mode","value":true}"#,
                r#"{"type":"begin_text_selection","messageId":"m2"}"#,
                r#"{"type":"dismiss_text_selection"}"#,
            ] {
                assert_eq!(dispatch(handle, bad), None, "bad event: {bad}");
            }
            assert_eq!(snapshot(handle).as_deref(), Some(FULL_JSON));
            assert_eq!(parsed(handle).composer_owner.as_deref(), Some("conv-1"));
            assert!(parsed(handle).delete_selection_mode);
            assert_eq!(
                parsed(handle).text_selection_message_id.as_deref(),
                Some("m1")
            );

            // Well-formed blank events normalize instead of storing blank
            // ids: a blank conditional dismiss never matches a real id, a
            // blank begin clears the text selection, and a blank owner clears
            // the composer owner. The delete flag is untouched by all three.
            let noop = dispatch(handle, r#"{"type":"dismissTextSelection","messageId":"  "}"#)
                .unwrap();
            assert_eq!(noop, FULL_JSON);
            let blank_begin =
                dispatch(handle, r#"{"type":"beginTextSelection","messageId":"   "}"#).unwrap();
            assert_eq!(
                blank_begin,
                concat!(
                    r#"{"composerOwner":"conv-1","deleteSelectionMode":true,"#,
                    r#""textSelectionMessageId":null}"#,
                )
            );
            let blank_owner =
                dispatch(handle, r#"{"type":"setComposerOwner","id":"   "}"#).unwrap();
            assert_eq!(
                blank_owner,
                concat!(
                    r#"{"composerOwner":null,"deleteSelectionMode":true,"#,
                    r#""textSelectionMessageId":null}"#,
                )
            );
            assert_eq!(
                parsed(handle),
                ChatSelectionState {
                    composer_owner: None,
                    delete_selection_mode: true,
                    text_selection_message_id: None,
                }
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSelectionNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_selection::guarded(0, || {
        // `null`, an unreadable string or an exception all read as "no restore".
        let restore = string(&env, &restore_json);
        chat_selection::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSelectionFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_selection::guarded(false, || chat_selection::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSelectionDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_selection::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_selection::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSelectionSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_selection::guarded(null_mut(), || {
        let Some(snapshot) = chat_selection::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Stateless favorites-page view derivation (`chat-ui::favorites_view`): the
/// visible favorites set, its sort order and the conversation / folder display
/// groups used by `FavoritesScreen`.
///
/// This module is deliberately **not** a state registry: there is no handle, no
/// `NEXT_HANDLE`, no map and nothing retained between calls, so the nine
/// stateful JNI registries (`shell`, `composer_ui`, `selection`,
/// `share_selection`, `history_search`, `favorites_ui`, `settings_nav`,
/// `onboarding`, `chat_selection`) stay exactly nine. Every call parses one
/// request JSON, runs the pure derivation and returns one response JSON; there
/// is no shared mutable state, so it is safe from any thread and safe to call
/// concurrently.
///
/// A null Java string, malformed JSON, a missing required field or a wrong
/// field type returns Java `null`. A panic is caught at the FFI boundary and
/// also returns `null`, without affecting any other call.
mod favorites_view {
    use chat_ui::favorites_view::{favorites_view, FavoritesViewRequest};

    /// Parses one request JSON, derives the view and serializes the response.
    /// `None` for an invalid request (or a serialization failure, which cannot
    /// happen for the owned response structs).
    pub(super) fn derive(request_json: &str) -> Option<String> {
        let request: FavoritesViewRequest = serde_json::from_str(request_json).ok()?;
        let response = favorites_view(&request);
        serde_json::to_string(&response).ok()
    }

    /// Runs one JNI entry point without letting a panic cross the FFI boundary.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const REQUEST: &str = concat!(
            r#"{"favorites":["#,
            r#"{"favoriteId":"a","conversationId":"c1","conversationTitle":"Alpha","createdAt":100,"messageCreatedAt":1000},"#,
            r#"{"favoriteId":"b","conversationId":"c1","conversationTitle":"Alpha","createdAt":200,"messageCreatedAt":2000}"#,
            r#"],"searchResultIds":null,"folders":[{"id":"f1","name":"Folder 1"}],"#,
            r#""memberships":[{"favoriteId":"b","folderId":"f1"}],"folderFilter":null,"#,
            r#""groupModeId":"FOLDER","sortModeId":"NEWEST","unfiledTitle":"未分类"}"#,
        );

        #[test]
        fn stateless_derivation_round_trips_through_the_wire_json() {
            assert_eq!(
                derive(REQUEST).as_deref(),
                Some(concat!(
                    r#"{"groups":[{"key":"f1","title":"Folder 1","folderId":"f1","itemIds":["b"]},"#,
                    r#"{"key":"__unfiled__","title":"未分类","folderId":null,"itemIds":["a"]}],"#,
                    r#""visibleIds":["b","a"]}"#,
                )),
            );
        }

        #[test]
        fn omitted_optional_fields_are_treated_as_no_search_and_no_filter() {
            let json = concat!(
                r#"{"favorites":["#,
                r#"{"favoriteId":"a","conversationId":"c1","conversationTitle":"Alpha","createdAt":100,"messageCreatedAt":1000},"#,
                r#"{"favoriteId":"b","conversationId":"c1","conversationTitle":"Alpha","createdAt":200,"messageCreatedAt":2000}"#,
                r#"],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","#,
                r#""sortModeId":"OLDEST","unfiledTitle":"未分类"}"#,
            );
            assert_eq!(
                derive(json).as_deref(),
                Some(concat!(
                    r#"{"groups":[{"key":"c1","title":"Alpha","folderId":null,"itemIds":["a","b"]}],"#,
                    r#""visibleIds":["a","b"]}"#,
                )),
            );
        }

        #[test]
        fn invalid_requests_return_none_without_panicking() {
            for bad in [
                "",
                "   ",
                "not json",
                "null",
                "[]",
                "{}",
                // missing required fields
                r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST"}"#,
                r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","unfiledTitle":"U"}"#,
                r#"{"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}"#,
                // wrong types
                r#"{"favorites":"nope","folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U"}"#,
                r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U","searchResultIds":[1]}"#,
                r#"{"favorites":[],"folders":[],"memberships":[],"groupModeId":"CONVERSATION","sortModeId":"NEWEST","unfiledTitle":"U","folderFilter":7}"#,
            ] {
                assert_eq!(derive(bad), None, "bad request: {bad}");
            }
        }

        #[test]
        fn unknown_mode_and_sort_ids_fall_back_instead_of_failing() {
            let json = concat!(
                r#"{"favorites":["#,
                r#"{"favoriteId":"a","conversationId":"c1","conversationTitle":"Alpha","createdAt":100,"messageCreatedAt":1000},"#,
                r#"{"favoriteId":"b","conversationId":"c2","conversationTitle":"Bravo","createdAt":200,"messageCreatedAt":2000}"#,
                r#"],"folders":[{"id":"f1","name":"Folder 1"}],"memberships":[],"#,
                r#""groupModeId":"garbage","sortModeId":"garbage","unfiledTitle":"未分类"}"#,
            );
            // Unknown group → CONVERSATION; unknown sort → NEWEST (b first).
            assert_eq!(
                derive(json).as_deref(),
                Some(concat!(
                    r#"{"groups":[{"key":"c2","title":"Bravo","folderId":null,"itemIds":["b"]},"#,
                    r#"{"key":"c1","title":"Alpha","folderId":null,"itemIds":["a"]}],"#,
                    r#""visibleIds":["b","a"]}"#,
                )),
            );
        }

        #[test]
        fn guarded_catches_a_panic_at_the_ffi_boundary() {
            assert_eq!(guarded(7_u32, || panic!("simulated derivation panic")), 7);
            assert_eq!(guarded(7_u32, || 11), 11);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoritesView(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    favorites_view::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match favorites_view::derive(&request_json) {
            Some(response) => output(&env, &response),
            None => null_mut(),
        }
    })
}

/// Stateless chat-presentation derivations (`chat-ui::chat_presentation`):
/// share groups, multi-select delete expansion and the chat message-row list.
///
/// This module is deliberately **not** a state registry: there is no handle, no
/// `NEXT_HANDLE`, no map and nothing retained between calls, so the nine
/// stateful JNI registries (`shell`, `composer_ui`, `selection`,
/// `share_selection`, `history_search`, `favorites_ui`, `settings_nav`,
/// `onboarding`, `chat_selection`) stay exactly nine. Every call parses one
/// request JSON, runs one pure derivation and returns one response JSON; there
/// is no shared mutable state, so it is safe from any thread and safe to call
/// concurrently.
///
/// A null Java string, malformed JSON, a missing required field or a wrong
/// field type returns Java `null`. A panic is caught at the FFI boundary and
/// also returns `null`, without affecting any other call.
mod chat_presentation {
    use chat_ui::chat_presentation::{
        deletion_message_ids, message_list_entries, message_share_groups,
        DeletionMessageIdsRequest, MessageListEntriesRequest, ShareGroupsRequest,
    };

    /// Parses one share-groups request JSON, derives the groups and serializes
    /// the response. `None` for an invalid request (or a serialization failure,
    /// which cannot happen for the owned response structs).
    pub(super) fn share_groups(request_json: &str) -> Option<String> {
        let request: ShareGroupsRequest = serde_json::from_str(request_json).ok()?;
        serde_json::to_string(&message_share_groups(&request)).ok()
    }

    /// Parses one deletion-expansion request JSON, derives the ids to delete and
    /// serializes the response. `None` for an invalid request.
    pub(super) fn deletion_ids(request_json: &str) -> Option<String> {
        let request: DeletionMessageIdsRequest = serde_json::from_str(request_json).ok()?;
        serde_json::to_string(&deletion_message_ids(&request)).ok()
    }

    /// Parses one message-row request JSON, derives the rows and serializes the
    /// response. `None` for an invalid request.
    pub(super) fn list_entries(request_json: &str) -> Option<String> {
        let request: MessageListEntriesRequest = serde_json::from_str(request_json).ok()?;
        serde_json::to_string(&message_list_entries(&request)).ok()
    }

    /// Runs one JNI entry point without letting a panic cross the FFI boundary.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const SHARE_REQUEST: &str = concat!(
            r#"{"messages":["#,
            r#"{"id":"orphan","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false},"#,
            r#"{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false},"#,
            r#"{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false},"#,
            r#"{"id":"u2","role":"USER","streaming":false,"hasContent":false,"hasAttachments":false},"#,
            r#"{"id":"a2","role":"ASSISTANT","streaming":true,"hasContent":false,"hasAttachments":false},"#,
            r#"{"id":"a3","role":"ASSISTANT","streaming":false,"hasContent":false,"hasAttachments":true}"#,
            r#"]}"#,
        );

        const DELETION_REQUEST: &str = concat!(
            r#"{"messages":["#,
            r#"{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false},"#,
            r#"{"id":"a1","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false},"#,
            r#"{"id":"u2","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false},"#,
            r#"{"id":"a2","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false},"#,
            r#"{"id":"a3","role":"ASSISTANT","streaming":false,"hasContent":true,"hasAttachments":false}"#,
            r#"],"selectedIds":["u1","a2"]}"#,
        );

        const ENTRIES_REQUEST: &str = concat!(
            r#"{"messages":["#,
            r#"{"id":"u0","parentId":"","streaming":false,"variantCount":2,"deletedNavigation":false},"#,
            r#"{"id":"hidden","parentId":"u0","streaming":false,"variantCount":2,"deletedNavigation":true},"#,
            r#"{"id":"a0","parentId":"u0","streaming":false,"variantCount":1,"deletedNavigation":false}"#,
            r#"],"selecting":false}"#,
        );

        #[test]
        fn share_groups_round_trip_through_the_wire_json() {
            assert_eq!(
                share_groups(SHARE_REQUEST).as_deref(),
                Some(concat!(
                    r#"{"groups":["#,
                    r#"{"id":"orphan","messageIds":["orphan"],"available":true},"#,
                    r#"{"id":"u1","messageIds":["u1","a1"],"available":true},"#,
                    r#"{"id":"u2","messageIds":["u2","a2"],"available":false},"#,
                    r#"{"id":"a3","messageIds":["a3"],"available":true}]}"#,
                )),
            );
        }

        #[test]
        fn deletion_ids_round_trip_through_the_wire_json() {
            // u1 expands its own exchange to u1+a1; a2 is an answer-only pick;
            // the orphan a3 and the unselected group u2 are untouched.
            assert_eq!(
                deletion_ids(DELETION_REQUEST).as_deref(),
                Some(r#"{"ids":["u1","a1","a2"]}"#),
            );
        }

        #[test]
        fn message_list_entries_round_trip_through_the_wire_json() {
            assert_eq!(
                list_entries(ENTRIES_REQUEST).as_deref(),
                Some(concat!(
                    r#"{"entries":["#,
                    r#"{"key":"u0","messageId":"u0","messageIndex":0,"lastOnPath":false,"footer":false,"separateActions":true},"#,
                    r#"{"key":"branch-footer:","messageId":"u0","messageIndex":0,"lastOnPath":false,"footer":true,"separateActions":false},"#,
                    r#"{"key":"branch-footer:u0","messageId":"hidden","messageIndex":1,"lastOnPath":false,"footer":true,"separateActions":false},"#,
                    r#"{"key":"a0","messageId":"a0","messageIndex":2,"lastOnPath":true,"footer":false,"separateActions":false}"#,
                    r#"]}"#,
                )),
            );
        }

        #[test]
        fn selecting_request_suppresses_deleted_navigation_and_footers() {
            let selecting = ENTRIES_REQUEST.replace(r#""selecting":false"#, r#""selecting":true"#);
            assert_eq!(
                list_entries(&selecting).as_deref(),
                Some(concat!(
                    r#"{"entries":["#,
                    r#"{"key":"u0","messageId":"u0","messageIndex":0,"lastOnPath":false,"footer":false,"separateActions":false},"#,
                    r#"{"key":"a0","messageId":"a0","messageIndex":2,"lastOnPath":true,"footer":false,"separateActions":false}"#,
                    r#"]}"#,
                )),
            );
        }

        #[test]
        fn unknown_fields_are_ignored() {
            let share = concat!(
                r#"{"future":1,"messages":["#,
                r#"{"id":"u1","role":"USER","streaming":false,"hasContent":true,"#,
                r#""hasAttachments":false,"future":true}"#,
                r#"]}"#,
            );
            assert_eq!(
                share_groups(share).as_deref(),
                Some(r#"{"groups":[{"id":"u1","messageIds":["u1"],"available":true}]}"#),
            );

            let delete = concat!(
                r#"{"future":1,"messages":["#,
                r#"{"id":"u1","role":"USER","streaming":false,"hasContent":true,"#,
                r#""hasAttachments":false,"future":true}"#,
                r#"],"selectedIds":["u1"],"futureSelected":"ignored"}"#,
            );
            assert_eq!(
                deletion_ids(delete).as_deref(),
                Some(r#"{"ids":["u1"]}"#),
            );

            let entries = concat!(
                r#"{"future":1,"messages":["#,
                r#"{"id":"m0","parentId":"p0","streaming":false,"variantCount":2,"#,
                r#""deletedNavigation":false,"future":true}"#,
                r#"],"selecting":true,"futureSelecting":false}"#,
            );
            assert_eq!(
                list_entries(entries).as_deref(),
                Some(r#"{"entries":[{"key":"m0","messageId":"m0","messageIndex":0,"lastOnPath":true,"footer":false,"separateActions":false}]}"#),
            );
        }

        #[test]
        fn invalid_requests_return_none_without_panicking() {
            for bad in [
                "",
                "   ",
                "not json",
                "null",
                "[]",
                "{}",
                r#"{"messages":{}}"#,
                // Same message DTO as A: id, role, streaming, hasContent and
                // hasAttachments are all required.
                r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true}]}"#,
                r#"{"messages":[{"id":"u1","role":"USER","streaming":"no","hasContent":true,"hasAttachments":false}]}"#,
            ] {
                assert_eq!(share_groups(bad), None, "bad share-groups request: {bad}");
            }

            for bad in [
                "",
                "not json",
                "null",
                "[]",
                "{}",
                r#"{"messages":[]}"#,
                r#"{"messages":[],"selectedIds":"u1"}"#,
                r#"{"messages":[],"selectedIds":[1]}"#,
                r#"{"messages":[{"id":"u1","role":"USER","streaming":false,"hasContent":true,"hasAttachments":false}]}"#,
            ] {
                assert_eq!(deletion_ids(bad), None, "bad deletion request: {bad}");
            }

            for bad in [
                "",
                "not json",
                "null",
                "[]",
                "{}",
                r#"{"messages":[]}"#,
                r#"{"messages":[],"selecting":"false"}"#,
                r#"{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":"2","deletedNavigation":false}],"selecting":false}"#,
                r#"{"messages":[{"id":"m","parentId":"","streaming":false,"variantCount":2}],"selecting":false}"#,
            ] {
                assert_eq!(list_entries(bad), None, "bad list-entries request: {bad}");
            }
        }

        #[test]
        fn guarded_catches_a_panic_at_the_ffi_boundary() {
            assert_eq!(guarded(7_u32, || panic!("simulated derivation panic")), 7);
            assert_eq!(guarded(7_u32, || 11), 11);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatShareGroups(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    chat_presentation::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_presentation::share_groups(&request_json) {
            Some(response) => output(&env, &response),
            None => null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatDeletionMessageIds(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    chat_presentation::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_presentation::deletion_ids(&request_json) {
            Some(response) => output(&env, &response),
            None => null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatMessageListEntries(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    chat_presentation::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_presentation::list_entries(&request_json) {
            Some(response) => output(&env, &response),
            None => null_mut(),
        }
    })
}

/// Stateless history-drawer time grouping (`chat-ui::history_groups`): pinned
/// conversations first, then TODAY / YESTERDAY / LAST_7_DAYS / EARLIER by how
/// long ago each non-pinned conversation was updated.
///
/// This module is deliberately **not** a state registry: there is no handle, no
/// `NEXT_HANDLE`, no map and nothing retained between calls, so the nine
/// stateful JNI registries (`shell`, `composer_ui`, `selection`,
/// `share_selection`, `history_search`, `favorites_ui`, `settings_nav`,
/// `onboarding`, `chat_selection`) stay exactly nine. Every call parses one
/// request JSON, runs the pure derivation and returns one response JSON; there
/// is no shared mutable state, so it is safe from any thread and safe to call
/// concurrently.
///
/// A null Java string, malformed JSON, a missing required field or a wrong
/// field type returns Java `null`. A panic is caught at the FFI boundary and
/// also returns `null`, without affecting any other call.
mod history_groups {
    use chat_ui::history_groups::{history_groups, HistoryGroupsRequest};

    /// Parses one request JSON, derives the history groups and serializes the
    /// response. `None` for an invalid request (or a serialization failure,
    /// which cannot happen for the owned response structs).
    pub(super) fn derive(request_json: &str) -> Option<String> {
        let request: HistoryGroupsRequest = serde_json::from_str(request_json).ok()?;
        let response = history_groups(&request);
        serde_json::to_string(&response).ok()
    }

    /// Runs one JNI entry point without letting a panic cross the FFI boundary.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const REQUEST: &str = concat!(
            r#"{"conversations":["#,
            r#"{"id":"old","pinned":false,"updatedAt":1699395200000},"#,
            r#"{"id":"p1","pinned":true,"updatedAt":1699999000000},"#,
            r#"{"id":"today","pinned":false,"updatedAt":1699999999999},"#,
            r#"{"id":"yesterday","pinned":false,"updatedAt":1699913600000},"#,
            r#"{"id":"week","pinned":false,"updatedAt":1699827200000},"#,
            r#"{"id":"p2","pinned":true,"updatedAt":0},"#,
            r#"{"id":"today2","pinned":false,"updatedAt":1699999500000}"#,
            r#"],"now":1700000000000}"#,
        );

        #[test]
        fn history_groups_round_trip_through_the_wire_json() {
            assert_eq!(
                derive(REQUEST).as_deref(),
                Some(concat!(
                    r#"{"groups":["#,
                    r#"{"group":"PINNED","ids":["p1","p2"]},"#,
                    r#"{"group":"TODAY","ids":["today","today2"]},"#,
                    r#"{"group":"YESTERDAY","ids":["yesterday"]},"#,
                    r#"{"group":"LAST_7_DAYS","ids":["week"]},"#,
                    r#"{"group":"EARLIER","ids":["old"]}]}"#,
                )),
            );
        }

        #[test]
        fn exact_boundaries_and_pinned_priority_round_trip() {
            // now = 1_000_000_000_000; updatedAt = now - DAY / -2*DAY / -7*DAY
            // land in YESTERDAY / LAST_7_DAYS / EARLIER, and a pinned future
            // conversation stays PINNED instead of falling into TODAY.
            let json = concat!(
                r#"{"conversations":["#,
                r#"{"id":"pinned-future","pinned":true,"updatedAt":9999999999999},"#,
                r#"{"id":"today","pinned":false,"updatedAt":9999999999999},"#,
                r#"{"id":"yesterday","pinned":false,"updatedAt":999913600000},"#,
                r#"{"id":"week","pinned":false,"updatedAt":999827200000},"#,
                r#"{"id":"earlier","pinned":false,"updatedAt":999395200000}"#,
                r#"],"now":1000000000000}"#,
            );
            assert_eq!(
                derive(json).as_deref(),
                Some(concat!(
                    r#"{"groups":["#,
                    r#"{"group":"PINNED","ids":["pinned-future"]},"#,
                    r#"{"group":"TODAY","ids":["today"]},"#,
                    r#"{"group":"YESTERDAY","ids":["yesterday"]},"#,
                    r#"{"group":"LAST_7_DAYS","ids":["week"]},"#,
                    r#"{"group":"EARLIER","ids":["earlier"]}]}"#,
                )),
            );
        }

        #[test]
        fn empty_conversations_round_trip_to_no_groups() {
            assert_eq!(
                derive(r#"{"conversations":[],"now":0}"#).as_deref(),
                Some(r#"{"groups":[]}"#),
            );
        }

        #[test]
        fn unknown_fields_are_ignored() {
            let json = concat!(
                r#"{"future":1,"conversations":["#,
                r#"{"id":"t1","pinned":false,"updatedAt":1700000000000,"future":true}"#,
                r#"],"now":1700000000000,"futureNow":false}"#,
            );
            assert_eq!(
                derive(json).as_deref(),
                Some(r#"{"groups":[{"group":"TODAY","ids":["t1"]}]}"#),
            );
        }

        #[test]
        fn invalid_requests_return_none_without_panicking() {
            for bad in [
                "",
                "   ",
                "not json",
                "null",
                "[]",
                "{}",
                // Missing required fields.
                r#"{"conversations":[]}"#,
                r#"{"now":1700000000000}"#,
                r#"{"conversations":[{"id":"a","updatedAt":0}],"now":0}"#,
                r#"{"conversations":[{"id":"a","pinned":false}],"now":0}"#,
                r#"{"conversations":[{"pinned":false,"updatedAt":0}],"now":0}"#,
                // Wrong field types.
                r#"{"conversations":"nope","now":0}"#,
                r#"{"conversations":[],"now":"0"}"#,
                r#"{"conversations":[],"now":0.5}"#,
                r#"{"conversations":[{"id":"a","pinned":"false","updatedAt":0}],"now":0}"#,
                r#"{"conversations":[{"id":"a","pinned":false,"updatedAt":"0"}],"now":0}"#,
            ] {
                assert_eq!(derive(bad), None, "bad request: {bad}");
            }
        }

        #[test]
        fn guarded_catches_a_panic_at_the_ffi_boundary() {
            assert_eq!(guarded(7_u32, || panic!("simulated derivation panic")), 7);
            assert_eq!(guarded(7_u32, || 11), 11);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historyGroups(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    history_groups::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match history_groups::derive(&request_json) {
            Some(response) => output(&env, &response),
            None => null_mut(),
        }
    })
}

/// Stateless share-export derivations (`chat-ui::share_export`): share file
/// name, plain text and Markdown.
///
/// This module is deliberately **not** a state registry: there is no handle,
/// no `NEXT_HANDLE`, no map and nothing retained between calls, so the nine
/// stateful JNI registries (`shell`, `composer_ui`, `selection`,
/// `share_selection`, `history_search`, `favorites_ui`, `settings_nav`,
/// `onboarding`, `chat_selection`) stay exactly nine. Every call is a pure
/// function of its arguments; there is no shared mutable state, so it is safe
/// from any thread and safe to call concurrently.
///
/// - `shareMarkdown(requestJson)` / `sharePlainText(requestJson)` parse one
///   request JSON and return the complete export **text** (not wrapped in
///   JSON): the old `writeSharedMarkdown`/`sharedPlainText` output exactly.
///   A null Java string, malformed JSON, a missing required field or a wrong
///   field type returns Java `null`.
/// - `shareFileName(title)` takes the title as a raw Java string (not JSON)
///   and returns the old `shareFileName(title)` result. It reads the title
///   with `GetStringRegion` and writes the answer with `NewString`, both as
///   UTF-16 code units, so a `take(70)` cut through a supplementary character
///   keeps the same lone high surrogate the old Kotlin returned.
/// - A panic is caught at the FFI boundary and returns Java `null` without
///   affecting any other call.
mod share_export {
    use chat_ui::share_export::{
        share_file_name_utf16, shared_markdown, shared_plain_text, ShareExportRequest,
    };

    /// Parses one request JSON and renders the old `sharedPlainText` output.
    /// `None` for an invalid request.
    pub(super) fn plain_text(request_json: &str) -> Option<String> {
        let request: ShareExportRequest = serde_json::from_str(request_json).ok()?;
        Some(shared_plain_text(&request))
    }

    /// Parses one request JSON and renders the old `writeSharedMarkdown` output
    /// as a complete string. `None` for an invalid request.
    pub(super) fn markdown(request_json: &str) -> Option<String> {
        let request: ShareExportRequest = serde_json::from_str(request_json).ok()?;
        Some(shared_markdown(&request))
    }

    /// The old `shareFileName(title)` on raw UTF-16 units. The input may hold
    /// lone surrogates and a `take(70)` cut may leave one at the end; both are
    /// preserved exactly, which is why this is `Vec<u16>` rather than `String`.
    pub(super) fn file_name(title: &[u16]) -> Vec<u16> {
        share_file_name_utf16(title)
    }

    /// Runs one JNI entry point without letting a panic cross the FFI boundary.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        /// One request covering title escaping, CR/LF in content, a backtick
        /// fence in a file body, an image attachment, an assistant message,
        /// a second group and an empty body file.
        const EXPORT_REQUEST: &str = concat!(
            r#"{"title":"标题\n第二行","groups":["#,
            r#"{"messages":["#,
            r#"{"role":"USER","content":"问题\r\n**加粗**","attachments":["#,
            r#"{"isImage":true,"name":"photo.png","data":""},"#,
            r#"{"isImage":false,"name":"notes.txt","data":"````\noriginal"}"#,
            r#"]},"#,
            r##"{"role":"ASSISTANT","content":"# 回答","attachments":[]}"##,
            r#"]},"#,
            r#"{"messages":[{"role":"ASSISTANT","content":"","attachments":[{"isImage":false,"name":"empty.txt","data":""}]}]}"#,
            r#"],"me":"我","assistant":"AI","image":"图片附件"}"#,
        );

        #[test]
        fn plain_text_round_trips_through_the_wire_json() {
            assert_eq!(
                plain_text(EXPORT_REQUEST).as_deref(),
                Some(concat!(
                    "标题\n第二行\n",
                    "\n我\n问题\r\n**加粗**\n",
                    "图片附件: photo.png\n",
                    "notes.txt\n````\noriginal\n",
                    "\nAI\n# 回答\n",
                    "\nAI\n\n",
                    "empty.txt\n\n",
                )),
            );
        }

        #[test]
        fn markdown_round_trips_through_the_wire_json() {
            assert_eq!(
                markdown(EXPORT_REQUEST).as_deref(),
                Some(concat!(
                    "# 标题 第二行\n\n",
                    "## 我\n\n问题\r\n**加粗**\n\n",
                    "> 图片附件: photo.png\n\n",
                    "### notes.txt\n\n`````text\n````\noriginal\n`````\n\n",
                    "## AI\n\n# 回答\n\n",
                    "---\n\n",
                    "## AI\n\n\n\n",
                    "### empty.txt\n\n```text\n\n```\n\n",
                )),
            );
        }

        #[test]
        fn empty_documents_round_trip() {
            let empty = r#"{"title":"","groups":[],"me":"M","assistant":"A","image":"I"}"#;
            assert_eq!(plain_text(empty).as_deref(), Some("\n"));
            assert_eq!(markdown(empty).as_deref(), Some("# \n\n"));
            let titled = r#"{"title":"T","groups":[],"me":"M","assistant":"A","image":"I"}"#;
            assert_eq!(plain_text(titled).as_deref(), Some("T\n"));
            assert_eq!(markdown(titled).as_deref(), Some("# T\n\n"));
        }

        #[test]
        fn unknown_fields_are_ignored() {
            let json = concat!(
                r#"{"future":1,"title":"T","groups":[{"futureGroup":true,"messages":["#,
                r#"{"futureMessage":1,"role":"USER","content":"c","attachments":["#,
                r#"{"isImage":false,"name":"f.txt","data":"d","futureAttachment":2}"#,
                r#"]}]}],"me":"M","assistant":"A","image":"I","futureTop":true}"#,
            );
            assert_eq!(plain_text(json).as_deref(), Some("T\n\nM\nc\nf.txt\nd\n"),);
            assert_eq!(
                markdown(json).as_deref(),
                Some("# T\n\n## M\n\nc\n\n### f.txt\n\n```text\nd\n```\n\n"),
            );
        }

        #[test]
        fn invalid_requests_return_none_without_panicking() {
            for bad in [
                "",
                "   ",
                "not json",
                "null",
                "[]",
                "{}",
                // missing required fields (one at a time)
                r#"{"groups":[],"me":"M","assistant":"A","image":"I"}"#,
                r#"{"title":"T","me":"M","assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":[],"assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":[],"me":"M","image":"I"}"#,
                r#"{"title":"T","groups":[],"me":"M","assistant":"A"}"#,
                // missing nested fields
                r#"{"title":"T","groups":[{}],"me":"M","assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c"}]}],"me":"M","assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":true,"name":"n"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
                // wrong field types
                r#"{"title":1,"groups":[],"me":"M","assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":{},"me":"M","assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":[],"me":null,"assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":"no","name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
                r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":false,"name":"n","data":1}]}]}],"me":"M","assistant":"A","image":"I"}"#,
                // snake_case is not the wire contract
                r#"{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"is_image":false,"name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}"#,
                // an unpaired surrogate escape is not valid JSON text for serde_json
                r#"{"title":"\ud800","groups":[],"me":"M","assistant":"A","image":"I"}"#,
            ] {
                assert_eq!(plain_text(bad), None, "bad plain-text request: {bad}");
                assert_eq!(markdown(bad), None, "bad markdown request: {bad}");
            }
        }

        #[test]
        fn supplementary_characters_and_escapes_survive_the_json_round_trip() {
            // Emoji as a JSON surrogate-pair escape and as raw UTF-8; NUL and
            // quotes inside the content; CR/LF in the title and attachment name.
            let json = concat!(
                r#"{"title":"😀\u0000标题\n尾","groups":[{"messages":[{"role":"USER","content":"\ud83d\ude00\"quote\"\u0000end","attachments":[{"isImage":false,"name":"a\r\nb😀.txt","data":"```\n😀\u0000\n```"}]}]}],"me":"我","assistant":"AI","image":"图"}"#,
            );
            assert_eq!(
                markdown(json).as_deref(),
                Some(concat!(
                    "# 😀\u{0000}标题 尾\n\n",
                    "## 我\n\n😀\"quote\"\u{0000}end\n\n",
                    "### a  b😀.txt\n\n````text\n```\n😀\u{0000}\n```\n````\n\n",
                )),
            );
            assert_eq!(
                plain_text(json).as_deref(),
                Some(concat!(
                    "😀\u{0000}标题\n尾\n\n我\n😀\"quote\"\u{0000}end\n",
                    "a\r\nb😀.txt\n```\n😀\u{0000}\n```\n",
                )),
            );
        }

        #[test]
        fn file_name_uses_utf16_units_and_keeps_the_lone_surrogate_at_a_70_unit_cut() {
            // "a" * 69 + U+1F600 = 71 UTF-16 units -> first 70 = 69 'a' + D83D.
            let title: Vec<u16> = "a"
                .repeat(69)
                .encode_utf16()
                .chain("😀".encode_utf16())
                .collect();
            assert_eq!(title.len(), 71);
            let name = file_name(&title);
            assert_eq!(name.len(), 70);
            assert!(name[..69].iter().all(|&unit| unit == u16::from(b'a')));
            assert_eq!(name[69], 0xD83D);
            assert!(String::from_utf16(&name).is_err());

            // 68 ASCII + emoji + 'b' = 71 units -> the full emoji fits in 70.
            let title: Vec<u16> = "a"
                .repeat(68)
                .encode_utf16()
                .chain("😀b".encode_utf16())
                .collect();
            let expected: Vec<u16> = "a"
                .repeat(68)
                .encode_utf16()
                .chain("😀".encode_utf16())
                .collect();
            assert_eq!(file_name(&title), expected);

            // 35 emoji = exactly 70 units, kept whole; a 36th unit is cut.
            let title: Vec<u16> = "😀"
                .repeat(35)
                .encode_utf16()
                .chain("x".encode_utf16())
                .collect();
            assert_eq!(
                file_name(&title),
                "😀".repeat(35).encode_utf16().collect::<Vec<u16>>()
            );
        }

        #[test]
        fn file_name_round_trips_control_ranges_unicode_trim_and_dot_trim_through_units() {
            fn units(text: &str) -> Vec<u16> {
                text.encode_utf16().collect()
            }
            // C1 controls are not matched by Java's default (US-ASCII) \p{Cntrl}.
            assert_eq!(file_name(&units("\u{0085}")), units("\u{0085}"));
            assert_eq!(
                file_name(&units("a\u{0080}\u{009F}b")),
                units("a\u{0080}\u{009F}b")
            );
            // ASCII controls and path characters become '_', before trim.
            assert_eq!(file_name(&units("\ta\n")), units("_a_"));
            assert_eq!(
                file_name(&units("a\\b/c:d*e?f\"g<h>i|j")),
                units("a_b_c_d_e_f_g_h_i_j")
            );
            // Kotlin whitespace trim (U+3000, U+00A0, U+2028) then trim('.').
            assert_eq!(
                file_name(&units("\u{3000}\u{00A0}..Report / 报告..\u{2028}\u{3000}")),
                units("Report _ 报告"),
            );
            // Whitespace exposed by trim('.') is not trimmed again.
            assert_eq!(
                file_name(&units("\u{3000}..报告\u{2028}..")),
                units("报告\u{2028}"),
            );
            // Exposed whitespace after trim('.') is not trimmed again.
            assert_eq!(file_name(&units(".. . ..")), units(" . "));
            assert_eq!(file_name(&units(" . . ")), units("SimpleChat"));
            assert_eq!(file_name(&units("")), units("SimpleChat"));
            // A lone surrogate in the input is passed through untouched.
            assert_eq!(
                file_name(&[0xD83D, 0x0061, 0xDE00]),
                vec![0xD83D, 0x0061, 0xDE00]
            );
        }

        #[test]
        fn guarded_catches_a_panic_at_the_ffi_boundary() {
            assert_eq!(guarded(7_u32, || panic!("simulated derivation panic")), 7);
            assert_eq!(guarded(7_u32, || 11), 11);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shareFileName(
    env: JNIEnv,
    _: JObject,
    title: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(title) = units(&env, &title) else {
            return null_mut();
        };
        let name = share_export::file_name(&title);
        utf16_output(&env, &name)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_sharePlainText(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match share_export::plain_text(&request_json) {
            Some(text) => output(&env, &text),
            None => null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shareMarkdown(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match share_export::markdown(&request_json) {
            Some(markdown) => output(&env, &markdown),
            None => null_mut(),
        }
    })
}

/// Stateless share-image render planning (`chat-ui::share_render`): reasoning/
/// text grouping and bounded UTF-16 chunking for long screenshots.
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shareRenderPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_ui::share_render::plan(&request_json) {
            Some(json) => output(&env, &json),
            None => null_mut(),
        }
    })
}

/// Stateless reply-timeline derivation (`chat-ui::reply_timeline`).
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyTimelinePlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_ui::reply_timeline::plan(&request_json) {
            Some(json) => output(&env, &json),
            None => null_mut(),
        }
    })
}

/// Stateless long-text layout operations (`chat-ui::text_layout`):
/// chunking, message paging and TTS chunking.
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_textLayoutPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_ui::text_layout::plan(&request_json) {
            Some(json) => output(&env, &json),
            None => null_mut(),
        }
    })
}

/// Stateless image-intent classification and tool-exposure rules
/// (`chat-ui::image_intent`).
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_imageIntentPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_ui::image_intent::plan(&request_json) {
            Some(json) => output(&env, &json),
            None => null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_normalizedGeminiModel(
    env: JNIEnv,
    _: JObject,
    model: JString,
) -> jstring {
    let model = string(&env, &model).unwrap_or_default();
    output(&env, &chat_ui::image_route::normalized_gemini_model(&model))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_usesGeminiInteractions(
    env: JNIEnv,
    _: JObject,
    model: JString,
) -> jboolean {
    let model = string(&env, &model).unwrap_or_default();
    if chat_ui::image_route::uses_gemini_interactions(&model) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_nativeImageAdapter(
    env: JNIEnv,
    _: JObject,
    native_responses_enabled: jboolean,
    image_generation_enabled: jboolean,
    model: JString,
    resolved_api_style: JString,
) -> jstring {
    let model = string(&env, &model).unwrap_or_default();
    let resolved_api_style = string(&env, &resolved_api_style).unwrap_or_default();
    match chat_ui::image_route::native_image_adapter(
        native_responses_enabled != 0,
        image_generation_enabled != 0,
        &model,
        &resolved_api_style,
    ) {
        Some(adapter) => output(&env, &adapter),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_imagePreviewAspectRatio(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
    size: JString,
    aspect_ratio: JString,
) -> jfloat {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let size = string(&env, &size).unwrap_or_default();
    let aspect_ratio = string(&env, &aspect_ratio).unwrap_or_default();
    chat_ui::image_route::preview_aspect_ratio(&adapter, &size, &aspect_ratio).unwrap_or(f32::NAN)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_imageConnectionBase(
    env: JNIEnv,
    _: JObject,
    chat_base_url: JString,
    configured_base_url: JString,
    reuse_chat_key: jboolean,
) -> jstring {
    let chat_base_url = string(&env, &chat_base_url).unwrap_or_default();
    let configured_base_url = string(&env, &configured_base_url).unwrap_or_default();
    let value = match chat_ui::image_route::connection_base(
        &chat_base_url,
        &configured_base_url,
        reuse_chat_key != 0,
    ) {
        Ok(url) => serde_json::json!({"ok": true, "url": url}),
        Err(error) => serde_json::json!({"ok": false, "error": error.code()}),
    };
    output(&env, &value.to_string())
}

fn jni_image_outcome(
    env: &mut JNIEnv,
    outcome: chat_ui::image_response::ImageOutcome,
) -> jobjectArray {
    use chat_ui::image_response::ImageOutcome;
    let Ok(array) = env.new_object_array(3, "java/lang/Object", JObject::null()) else {
        return std::ptr::null_mut();
    };
    let kind = match &outcome {
        ImageOutcome::Bytes { .. } => "bytes",
        ImageOutcome::Url(_) => "url",
        ImageOutcome::Error(_) => "error",
    };
    let Ok(kind_string) = env.new_string(kind) else {
        return std::ptr::null_mut();
    };
    if env
        .set_object_array_element(&array, 0, JObject::from(kind_string))
        .is_err()
    {
        return std::ptr::null_mut();
    }
    match outcome {
        ImageOutcome::Bytes { bytes, mime } => {
            let Ok(len) = jint::try_from(bytes.len()) else {
                return std::ptr::null_mut();
            };
            let Ok(byte_array) = env.new_byte_array(len) else {
                return std::ptr::null_mut();
            };
            let signed: Vec<jbyte> = bytes.iter().map(|byte| *byte as i8).collect();
            if env
                .set_byte_array_region(&byte_array, 0, &signed)
                .is_err()
            {
                return std::ptr::null_mut();
            }
            if env
                .set_object_array_element(&array, 1, JObject::from(byte_array))
                .is_err()
            {
                return std::ptr::null_mut();
            }
            let Ok(mime_string) = env.new_string(&mime) else {
                return std::ptr::null_mut();
            };
            if env
                .set_object_array_element(&array, 2, JObject::from(mime_string))
                .is_err()
            {
                return std::ptr::null_mut();
            }
        }
        ImageOutcome::Url(url) | ImageOutcome::Error(url) => {
            let Ok(value_string) = env.new_string(&url) else {
                return std::ptr::null_mut();
            };
            if env
                .set_object_array_element(&array, 1, JObject::from(value_string))
                .is_err()
            {
                return std::ptr::null_mut();
            }
        }
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_imageResponse(
    mut env: JNIEnv,
    _: JObject,
    adapter: JString,
    body: JString,
) -> jobjectArray {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let body = string(&env, &body).unwrap_or_default();
    let outcome = chat_ui::image_response::respond(&adapter, &body);
    jni_image_outcome(&mut env, outcome)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_imageHttpError(
    env: JNIEnv,
    _: JObject,
    body: JString,
) -> jstring {
    let body = string(&env, &body).unwrap_or_default();
    match chat_ui::image_response::http_error_message(&body) {
        Some(message) => output(&env, &message),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_imageRequestPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let request_json = string(&env, &request_json).unwrap_or_default();
    match chat_ui::image_request::plan(&request_json) {
        Some(plan) => output(&env, &plan),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_imageModelListingPlan(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
    base: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let base = string(&env, &base).unwrap_or_default();
    match chat_ui::image_listing::model_listing_plan(&adapter, &base) {
        Some(plan) => output(&env, &plan),
        None => null_mut(),
    }
}

/// Keeps the UniFFI rlib linked into the single Android `.so`. The actual
/// cross-platform entry points are the generated `uniffi_*` exports; referencing
/// one Rust entry point prevents the linker from dropping the rlib while the
/// frozen JNI bridge stays in place.
#[inline(never)]
fn anchor_core_ffi_symbols() {
    let _ = std::hint::black_box(chat_core_ffi::parse_model_listing as *const ());
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_modelCatalogParse(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    anchor_core_ffi_symbols();
    let raw = string(&env, &raw).unwrap_or_default();
    output(&env, &chat_ui::model_catalog::parse_catalog(&raw))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_normalizedOpenAiModel(
    env: JNIEnv,
    _: JObject,
    model: JString,
) -> jstring {
    let model = string(&env, &model).unwrap_or_default();
    output(&env, &chat_ui::search_route::normalized_open_ai_model(&model))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_usesAutomaticOpenAiSearch(
    env: JNIEnv,
    _: JObject,
    model: JString,
    style: JString,
) -> jboolean {
    let model = string(&env, &model).unwrap_or_default();
    let style = string(&env, &style).unwrap_or_default();
    if chat_ui::search_route::uses_automatic_open_ai_search(&model, &style) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_supportsOpenAiSearchTool(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
    model: JString,
    style: JString,
) -> jboolean {
    let base_url = string(&env, &base_url).unwrap_or_default();
    let model = string(&env, &model).unwrap_or_default();
    let style = string(&env, &style).unwrap_or_default();
    if chat_ui::search_route::supports_open_ai_search_tool(&base_url, &model, &style) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_agentSearchRouteResolve(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
    model: JString,
    style: JString,
    image_tool: jboolean,
    independent: jboolean,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    let model = string(&env, &model).unwrap_or_default();
    let style = string(&env, &style).unwrap_or_default();
    let route = chat_ui::search_route::resolve_search_route(
        &base_url,
        &model,
        &style,
        image_tool != 0,
        independent != 0,
    );
    output(&env, route.as_str())
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_searchApiConfigured(
    env: JNIEnv,
    _: JObject,
    enabled: jboolean,
    reuse_chat_key: jboolean,
    chat_key_present: jboolean,
    encrypted_key_present: jboolean,
    chat_base_url: JString,
    configured_base_url: JString,
    search_path: JString,
) -> jboolean {
    let chat_base_url = string(&env, &chat_base_url).unwrap_or_default();
    let configured_base_url = string(&env, &configured_base_url).unwrap_or_default();
    let search_path = string(&env, &search_path).unwrap_or_default();
    if chat_ui::agent_session_plan::search_api_configured(
        enabled != 0,
        reuse_chat_key != 0,
        chat_key_present != 0,
        encrypted_key_present != 0,
        &chat_base_url,
        &configured_base_url,
        &search_path,
    ) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_officialFlash(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
    model_id: JString,
) -> jboolean {
    let base_url = string(&env, &base_url).unwrap_or_default();
    let model_id = string(&env, &model_id).unwrap_or_default();
    if chat_ui::agent_session_plan::official_flash(&base_url, &model_id) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_agentSessionPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let request_json = string(&env, &request_json).unwrap_or_default();
    match chat_ui::agent_session_plan::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_webSearchStatePlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let request_json = string(&env, &request_json).unwrap_or_default();
    match chat_ui::web_search_state::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_textChunksNew(
    _: JNIEnv,
    _: JObject,
    max_chars: jint,
) -> jlong {
    text_chunks::guarded(0, || {
        if max_chars < 2 {
            return 0;
        }
        text_chunks::create(max_chars as usize)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_textChunksCall(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    text: JString,
) -> jstring {
    text_chunks::guarded(null_mut(), || {
        let Some(text) = string(&env, &text) else {
            return null_mut();
        };
        match text_chunks::advance(handle, &text) {
            Some(json) => output(&env, &json),
            None => null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_textChunksFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = text_chunks::guarded(false, || text_chunks::free(handle));
}

/// Stateless message-index entry derivation (`chat-ui::message_index`): USER
/// filtering, `deletedNavigation` exclusion, favourite attribution, ordering
/// and preview text in one pure Rust call.
///
/// This module is deliberately **not** a state registry: there is no handle, no
/// `NEXT_HANDLE`, no map and nothing retained between calls, so the nine
/// stateful JNI registries (`shell`, `composer_ui`, `selection`,
/// `share_selection`, `history_search`, `favorites_ui`, `settings_nav`,
/// `onboarding`, `chat_selection`) stay exactly nine. Every call parses one
/// request JSON, runs the pure derivation and returns one response JSON; there
/// is no shared mutable state, so it is safe from any thread and safe to call
/// concurrently.
///
/// A null Java string, malformed JSON, a missing required field or a wrong
/// field type returns Java `null`. A panic is caught at the FFI boundary and
/// also returns `null`, without affecting any other call. This entry point
/// replaces the old two-step section-index + Kotlin preview path used by
/// `buildMessageIndexEntries`; the entries still derive their sections through
/// `chat_ui::outline::sections`, and `chat_ui::outline` stays in place for
/// that shared rule.
mod message_index {
    use chat_ui::message_index::{message_index_entries, MessageIndexEntriesRequest};

    /// Parses one request JSON, derives the entries and serializes the
    /// response. `None` for an invalid request (or a serialization failure,
    /// which cannot happen for the owned response structs).
    pub(super) fn derive(request_json: &str) -> Option<String> {
        let request: MessageIndexEntriesRequest = serde_json::from_str(request_json).ok()?;
        let response = message_index_entries(&request);
        serde_json::to_string(&response).ok()
    }

    /// Runs one JNI entry point without letting a panic cross the FFI boundary.
    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const REQUEST: &str = concat!(
            r#"{"messages":["#,
            r#"{"id":"u1","role":"USER","content":" 第一问 ","deletedNavigation":false,"attachments":[]},"#,
            r#"{"id":"a1","role":"ASSISTANT","content":"reply","deletedNavigation":false,"attachments":[]},"#,
            r#"{"id":"u2","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":false,"name":"设定.md"},{"isImage":true,"name":"a.png"}]},"#,
            r#"{"id":"u3","role":"USER","content":"   ","deletedNavigation":false,"attachments":[{"isImage":true,"name":"a.png"}]}"#,
            r#"],"favoriteIds":["a1","u3"],"labels":{"empty":"（无内容）","attachments":"（附件 {count}）","image":"（图片）","file":"（文件·{name}）"}}"#,
        );

        #[test]
        fn stateless_derivation_round_trips_through_the_wire_json() {
            assert_eq!(
                derive(REQUEST).as_deref(),
                Some(concat!(
                    r#"{"entries":["#,
                    r#"{"id":"u1","index":0,"preview":"第一问","favorited":true},"#,
                    r#"{"id":"u2","index":2,"preview":"（附件 2）","favorited":false},"#,
                    r#"{"id":"u3","index":3,"preview":"（图片）","favorited":true}]}"#,
                )),
            );
        }

        #[test]
        fn localized_templates_and_placeholder_like_names_round_trip() {
            // English-style templates, a file name that looks like {count} (not
            // expanded), a multi-attachment count and the empty label. Unknown
            // fields at every nesting level are ignored.
            let json = concat!(
                r#"{"future":true,"messages":["#,
                r#"{"id":"u1","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":false,"name":"{count}.md"}],"future":1},"#,
                r#"{"id":"u2","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":false,"name":"笔记.md"}]},"#,
                r#"{"id":"u3","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":true,"name":"a.png"},{"isImage":false,"name":"b.md"},{"isImage":false,"name":"c.md"}]},"#,
                r#"{"id":"u4","role":"USER","content":"","deletedNavigation":false,"attachments":[]}"#,
                r#"],"favoriteIds":[],"labels":{"empty":"(no content)","attachments":"({count} attachments / {count})","#,
                r#""image":"(image)","file":"(file · {name})","future":0},"futureNow":false}"#,
            );
            assert_eq!(
                derive(json).as_deref(),
                Some(concat!(
                    r#"{"entries":["#,
                    r#"{"id":"u1","index":0,"preview":"(file · {count}.md)","favorited":false},"#,
                    r#"{"id":"u2","index":1,"preview":"(file · 笔记.md)","favorited":false},"#,
                    r#"{"id":"u3","index":2,"preview":"(3 attachments / 3)","favorited":false},"#,
                    r#"{"id":"u4","index":3,"preview":"(no content)","favorited":false}]}"#,
                )),
            );
        }

        #[test]
        fn empty_messages_round_trip_to_no_entries() {
            assert_eq!(
                derive(concat!(
                    r#"{"messages":[],"favoriteIds":["ghost"],"#,
                    r#""labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                ))
                .as_deref(),
                Some(r#"{"entries":[]}"#),
            );
        }

        #[test]
        fn invalid_requests_return_none_without_panicking() {
            for bad in [
                "",
                "   ",
                "not json",
                "null",
                "[]",
                "{}",
                // Missing required top-level fields.
                r#"{"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[],"favoriteIds":[]}"#,
                // Missing label fields.
                r#"{"messages":[],"favoriteIds":[],"labels":{"attachments":"","image":"","file":""}}"#,
                r#"{"messages":[],"favoriteIds":[],"labels":{"empty":"","image":"","file":""}}"#,
                r#"{"messages":[],"favoriteIds":[],"labels":{"empty":"","attachments":"","file":""}}"#,
                r#"{"messages":[],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":""}}"#,
                // Missing message fields.
                r#"{"messages":[{"role":"USER","content":"","deletedNavigation":false,"attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","content":"","deletedNavigation":false,"attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","deletedNavigation":false,"attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":"","attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                // Missing attachment fields.
                r#"{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{"name":"a"}]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":true}]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                // Wrong field types.
                r#"{"messages":"nope","favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[],"favoriteIds":"u1","labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[],"favoriteIds":[1],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[],"favoriteIds":[],"labels":"labels"}"#,
                r#"{"messages":[],"favoriteIds":[],"labels":{"empty":1,"attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":5,"deletedNavigation":false,"attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":"false","attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":"none"}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":"yes","name":"a"}]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
                r#"{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":true,"name":7}]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}"#,
            ] {
                assert_eq!(derive(bad), None, "bad request: {bad}");
            }
        }

        #[test]
        fn guarded_catches_a_panic_at_the_ffi_boundary() {
            assert_eq!(guarded(7_u32, || panic!("simulated derivation panic")), 7);
            assert_eq!(guarded(7_u32, || 11), 11);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageIndexEntries(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    message_index::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match message_index::derive(&request_json) {
            Some(response) => output(&env, &response),
            None => null_mut(),
        }
    })
}

/// Opaque handles for the Rust streaming reply accumulator
/// (`chat_ui::reply_accumulator::ReplyAccumulatorState`).
///
/// The Kotlin `ReplyAccumulator` facade owns one `jlong` per active stream.
/// Handles are monotonically increasing ids into this process-local registry
/// (never raw pointers): `0`, never-issued ids, freed handles and double frees
/// are rejected without dereferencing memory. Each state is a
/// `Box<Mutex<ReplyAccumulatorState>>`; the registry lock is held while a
/// state is used, so `replyAccumulatorFree` never races a consume / seed /
/// settle / snapshot / thinking-millis call on the same handle.
///
/// This is the tenth stateful UI registry (after `shell`, `composer_ui`,
/// `selection`, `share_selection`, `history_search`, `favorites_ui`,
/// `settings_nav`, `onboarding` and `chat_selection`); each starts its own id
/// sequence at 1 and ids are only passed to the JNI family that issued them.
/// `replyAccumulatorNew` accepts an optional snapshot JSON for restoring
/// (invalid snapshots start empty, like the other controllers); the current
/// facade always creates an empty accumulator. Every event JSON / block list
/// is parsed before mutating, so a rejected input leaves the state untouched.
mod reply_accumulator {
    use chat_ui::ReplyAccumulatorState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ReplyAccumulatorState>>>>> =
        OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ReplyAccumulatorState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (no restore) and unreadable / malformed
    /// restore snapshots start from an empty accumulator. Returns `0` only if
    /// a handle cannot be allocated.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ReplyAccumulatorState::restore(json).unwrap_or_default(),
            None => ReplyAccumulatorState::new(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Releases a handle. `false` for 0, unknown and already-freed handles;
    /// repeated frees are safe.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    fn with_state<T>(
        handle: i64,
        body: impl FnOnce(&mut ReplyAccumulatorState) -> T,
    ) -> Option<T> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        Some(body(&mut state))
    }

    /// Applies one event JSON at `now`. Returns `false` for a dead handle or
    /// a malformed / unknown event (state untouched in both cases).
    pub(super) fn consume(handle: i64, event_json: &str, now: i64) -> bool {
        with_state(handle, |state| state.apply_json(event_json, now).is_ok()).unwrap_or(false)
    }

    /// Replaces the entries with a continuation seed (a JSON array of blocks).
    /// Returns `false` for a dead handle or a malformed block list.
    pub(super) fn seed(handle: i64, blocks_json: &str) -> bool {
        with_state(handle, |state| state.seed(blocks_json).is_ok()).unwrap_or(false)
    }

    /// Closes open thinking blocks of the current response at `now`.
    pub(super) fn settle(handle: i64, now: i64) -> bool {
        with_state(handle, |state| {
            state.settle(now);
            true
        })
        .unwrap_or(false)
    }

    /// Current snapshot JSON (blocks + title + stopReason + answer + thinking).
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        with_state(handle, |state| state.snapshot_json().ok()).flatten()
    }

    /// `None` for a dead handle; `Some(None)` when no thinking block
    /// contributes; `Some(Some(ms))` otherwise.
    pub(super) fn thinking_millis(handle: i64, now: i64) -> Option<Option<i64>> {
        with_state(handle, |state| state.thinking_millis(now))
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        fn snapshot_value(handle: i64) -> serde_json::Value {
            serde_json::from_str(&snapshot(handle).expect("snapshot json")).unwrap()
        }

        #[test]
        fn create_consume_snapshot_and_free_round_trip() {
            let handle = create(None);
            assert!(handle > 0);
            assert_eq!(
                snapshot_value(handle),
                serde_json::json!({
                    "blocks": [],
                    "title": null,
                    "stopReason": null,
                    "answer": "",
                    "thinking": "",
                })
            );
            assert!(consume(
                handle,
                r#"{"type":"blockStart","index":0,"block":{"type":"thinking","thinking":""}}"#,
                1_000
            ));
            assert!(consume(handle, r#"{"type":"thinkingDelta","index":0,"text":"想"}"#, 1_100));
            assert!(consume(handle, r#"{"type":"blockStart","index":1,"block":{"type":"text","text":""}}"#, 1_200));
            assert!(consume(handle, r#"{"type":"textDelta","index":1,"text":"答"}"#, 1_300));
            assert!(consume(
                handle,
                r#"{"type":"citationDelta","index":1,"citation":{"url":"https://a/1","title":"甲","citedText":"答"}}"#,
                1_400
            ));
            assert!(consume(handle, r#"{"type":"title","text":"标题"}"#, 1_500));
            assert!(consume(handle, r#"{"type":"stopped","reason":"end_turn"}"#, 1_600));
            assert!(settle(handle, 2_000));

            let view = snapshot_value(handle);
            assert_eq!(view["blocks"].as_array().map(Vec::len), Some(2));
            assert_eq!(view["blocks"][0]["thinking"], serde_json::json!("想"));
            assert_eq!(view["blocks"][0]["startedAt"], serde_json::json!(1_000));
            assert_eq!(view["blocks"][0]["endedAt"], serde_json::json!(2_000));
            assert_eq!(view["blocks"][1]["text"], serde_json::json!("答"));
            assert_eq!(view["blocks"][1]["citations"][0]["url"], serde_json::json!("https://a/1"));
            assert_eq!(view["title"], serde_json::json!("标题"));
            assert_eq!(view["stopReason"], serde_json::json!("end_turn"));
            assert_eq!(view["answer"], serde_json::json!("答"));
            assert_eq!(view["thinking"], serde_json::json!("想"));
            assert_eq!(thinking_millis(handle, 9_000), Some(Some(1_000)));

            assert!(free(handle));
            assert!(!free(handle), "double free must be rejected");
            assert_eq!(snapshot(handle), None);
            assert_eq!(thinking_millis(handle, 9_000), None);
            assert!(!consume(handle, r#"{"type":"title","text":"x"}"#, 1));
            assert!(!settle(handle, 1));
        }

        #[test]
        fn handles_are_isolated_and_invalid_inputs_leave_state_untouched() {
            let a = create(None);
            let b = create(None);
            assert_ne!(a, b);
            assert!(consume(
                a,
                r#"{"type":"blockStart","index":0,"block":{"type":"text","text":"甲"}}"#,
                10
            ));
            assert!(consume(
                b,
                r#"{"type":"blockStart","index":0,"block":{"type":"text","text":"乙"}}"#,
                10
            ));
            assert_eq!(snapshot_value(a)["answer"], serde_json::json!("甲"));
            assert_eq!(snapshot_value(b)["answer"], serde_json::json!("乙"));

            // Malformed / unknown / wrong-typed events are rejected and the
            // state is unchanged.
            let before = snapshot(a).unwrap();
            for bad in [
                "not json",
                r#"{"type":"nope"}"#,
                r#"{"type":"textDelta","index":0}"#,
                r#"{"type":"textDelta","index":0,"text":7}"#,
            ] {
                assert!(!consume(a, bad, 20), "bad event accepted: {bad}");
                assert_eq!(snapshot(a).as_deref(), Some(before.as_str()));
            }
            // Malformed seed is rejected atomically.
            assert!(!seed(a, "not json"));
            assert!(!seed(a, r#"[{"type":"text","text":7}]"#));
            assert_eq!(snapshot(a).as_deref(), Some(before.as_str()));
            assert_eq!(snapshot_value(b)["answer"], serde_json::json!("乙"));

            assert!(free(a));
            // Freeing `a` never touches `b`.
            assert_eq!(snapshot_value(b)["answer"], serde_json::json!("乙"));
            assert_eq!(snapshot(0), None);
            assert_eq!(snapshot(999_999), None);
            assert!(!consume(0, r#"{"type":"title","text":"x"}"#, 1));
            assert!(free(b));
        }

        #[test]
        fn seed_restarts_response_indices_and_restore_rebuilds_snapshot() {
            let handle = create(None);
            assert!(seed(
                handle,
                r#"[{"type":"thinking","thinking":"旧","startedAt":1000000},{"type":"text","text":"前半"}]"#
            ));
            assert!(consume(
                handle,
                r#"{"type":"blockStart","index":0,"block":{"type":"text","text":"后半"}}"#,
                2_000
            ));
            assert!(settle(handle, 3_000));
            let view = snapshot_value(handle);
            assert_eq!(view["answer"], serde_json::json!("前半后半"));
            // Seeded thinking keeps its original (open) shape: settle only
            // closes current-response thinking blocks.
            assert!(view["blocks"][0].get("endedAt").is_none());
            assert_eq!(thinking_millis(handle, 9_000), Some(None));
            assert_eq!(thinking_millis(handle, 3_000), Some(None));

            let restore_json = snapshot(handle).unwrap();
            let restored = create(Some(&restore_json));
            assert!(restored > 0);
            assert_eq!(snapshot(restored), Some(restore_json));
            // Malformed restore data still yields a usable empty accumulator.
            let broken = create(Some("not json"));
            assert!(broken > 0);
            assert_eq!(snapshot_value(broken)["blocks"], serde_json::json!([]));
            assert!(free(handle));
            assert!(free(restored));
            assert!(free(broken));
        }

        #[test]
        fn thinking_millis_uses_now_for_open_current_blocks_only() {
            let handle = create(None);
            assert!(consume(
                handle,
                r#"{"type":"blockStart","index":0,"block":{"type":"thinking","thinking":""}}"#,
                1_000
            ));
            assert_eq!(thinking_millis(handle, 4_000), Some(Some(3_000)));
            assert!(consume(handle, r#"{"type":"blockStop","index":0}"#, 2_500));
            assert_eq!(thinking_millis(handle, 4_000), Some(Some(1_500)));
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyAccumulatorNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    reply_accumulator::guarded(0, || {
        let restore = string(&env, &restore_json);
        reply_accumulator::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyAccumulatorFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = reply_accumulator::guarded(false, || reply_accumulator::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyAccumulatorConsume(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
    now: jlong,
) -> jboolean {
    reply_accumulator::guarded(false, || {
        let Some(event_json) = string(&env, &event_json) else {
            return false;
        };
        reply_accumulator::consume(handle, &event_json, now)
    }) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyAccumulatorSeed(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    blocks_json: JString,
) -> jboolean {
    reply_accumulator::guarded(false, || {
        let Some(blocks_json) = string(&env, &blocks_json) else {
            return false;
        };
        reply_accumulator::seed(handle, &blocks_json)
    }) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyAccumulatorSettle(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    now: jlong,
) -> jboolean {
    reply_accumulator::guarded(false, || reply_accumulator::settle(handle, now)) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyAccumulatorSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    reply_accumulator::guarded(null_mut(), || {
        let Some(snapshot) = reply_accumulator::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_replyAccumulatorThinkingMillis(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    now: jlong,
) -> jstring {
    reply_accumulator::guarded(null_mut(), || {
        let Some(value) = reply_accumulator::thinking_millis(handle, now) else {
            return null_mut();
        };
        let json = serde_json::to_string(&value).unwrap_or_else(|_| "null".to_string());
        output(&env, &json)
    })
}

/// Opaque composer-edit session handles (the 11th stateful UI registry).
///
/// `ComposerEditController` owns one `jlong` per instance. Handles are
/// monotonically increasing ids into a process-local registry (starting at 1,
/// independent of every other registry); `0`, unknown ids and double frees are
/// rejected without dereferencing memory. Each state is a
/// `Box<Mutex<ComposerEditState>>`; the registry lock serializes dispatch /
/// snapshot against free. No Android, Activity or Context object is retained.
///
/// The `close` event only resets the snapshot (active edit and parked drafts
/// back to defaults) while the handle stays alive; `composerEditFree` releases
/// it for good.
mod composer_edit {
    use chat_ui::ComposerEditState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ComposerEditState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ComposerEditState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None` (Java null/unreadable), blank, malformed or
    /// incompatible restore JSON all start from `Default`: the edit session is
    /// a rebuildable UI snapshot and must never block startup.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ComposerEditState::restore(json).unwrap_or_default(),
            None => ComposerEditState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON. A malformed
    /// event or dead handle returns `None` and leaves state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle; `false` for 0, unknown and already-freed handles.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"active":null,"drafts":{}}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"cancel"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"cancel"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_begin_park_resume_cancel_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let begun = dispatch(
                handle,
                r#"{"type":"begin","messageId":"m1","text":"edited body","currentInput":"old draft"}"#,
            )
            .unwrap();
            assert_eq!(
                begun,
                r#"{"active":{"messageId":"m1","previousDraft":"old draft","text":"edited body"},"drafts":{}}"#
            );

            // Malformed event: rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"begin","messageId":"m2","text":7}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(begun.as_str()));

            let parked = dispatch(handle, r#"{"type":"park","key":"conv-a","text":"typed more"}"#).unwrap();
            assert_eq!(
                parked,
                r#"{"active":null,"drafts":{"conv-a":{"messageId":"m1","previousDraft":"old draft","text":"typed more"}}}"#
            );

            let resumed = dispatch(handle, r#"{"type":"resume","key":"conv-a"}"#).unwrap();
            assert_eq!(
                resumed,
                r#"{"active":{"messageId":"m1","previousDraft":"old draft","text":"typed more"},"drafts":{}}"#
            );

            let cancelled = dispatch(handle, r#"{"type":"cancel"}"#).unwrap();
            assert_eq!(cancelled, DEFAULT_JSON);

            // `close` resets the snapshot but keeps the handle usable.
            let begun_again = dispatch(
                handle,
                r#"{"type":"begin","messageId":"m9","text":"x","currentInput":"y"}"#,
            )
            .unwrap();
            assert!(begun_again.contains("\"m9\""));
            assert_eq!(dispatch(handle, r#"{"type":"close"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"cancel"}"#), None);
        }

        #[test]
        fn restore_blank_or_corrupt_starts_from_defaults_and_valid_json_restores() {
            for garbage in ["", "  ", "{", "[]", r#"{"active":"bad"}"#] {
                let handle = create(Some(garbage));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }
            let handle = create(Some(
                r#"{"active":{"messageId":"m1","previousDraft":"old","text":"edit"},"drafts":{}}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"active":{"messageId":"m1","previousDraft":"old","text":"edit"},"drafts":{}}"#)
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerEditNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    composer_edit::guarded(0, || {
        let restore = string(&env, &restore_json);
        composer_edit::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerEditFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = composer_edit::guarded(false, || composer_edit::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerEditDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    composer_edit::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = composer_edit::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_composerEditSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    composer_edit::guarded(null_mut(), || {
        let Some(snapshot) = composer_edit::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Opaque per-message thinking-panel override handles (the 12th stateful UI registry).
///
/// `ThinkingOverridesController` owns one `jlong` per instance. Handles are
/// monotonically increasing ids into a process-local registry (independent of
/// all other registries); `0`, unknown ids and double frees are rejected
/// without dereferencing memory. Each state is a
/// `Box<Mutex<ThinkingOverridesState>>`; the registry lock serializes dispatch
/// / snapshot against free. No Android, Activity or Context is retained.
mod thinking_overrides {
    use chat_ui::ThinkingOverridesState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ThinkingOverridesState>>>>> =
        OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ThinkingOverridesState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle. `None`/blank/malformed/incompatible restore JSON all
    /// start from `Default`; the override map is rebuildable UI state.
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ThinkingOverridesState::restore(json).unwrap_or_default(),
            None => ThinkingOverridesState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON; malformed
    /// events or dead handles return `None` and leave state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle; `false` for 0, unknown and already-freed handles.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"overrides":[]}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"close"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"close"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_set_update_clear_close_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let first = dispatch(handle, r#"{"type":"setExpanded","messageId":"m1","expanded":true}"#).unwrap();
            assert_eq!(first, r#"{"overrides":[{"messageId":"m1","expanded":true}]}"#);
            dispatch(handle, r#"{"type":"setExpanded","messageId":"m2","expanded":false}"#).unwrap();
            // Updating an existing id keeps its position; new ids append.
            let updated = dispatch(handle, r#"{"type":"setExpanded","messageId":"m1","expanded":false}"#).unwrap();
            assert_eq!(
                updated,
                r#"{"overrides":[{"messageId":"m1","expanded":false},{"messageId":"m2","expanded":false}]}"#
            );
            // Malformed event: rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"setExpanded","messageId":"m3","expanded":1}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(updated.as_str()));

            let cleared = dispatch(handle, r#"{"type":"clear","messageId":"m1"}"#).unwrap();
            assert_eq!(cleared, r#"{"overrides":[{"messageId":"m2","expanded":false}]}"#);

            // `close` resets the snapshot but keeps the handle alive.
            assert_eq!(dispatch(handle, r#"{"type":"close"}"#).as_deref(), Some(DEFAULT_JSON));
            assert_eq!(
                dispatch(handle, r#"{"type":"setExpanded","messageId":"m9","expanded":true}"#).unwrap(),
                r#"{"overrides":[{"messageId":"m9","expanded":true}]}"#
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"close"}"#), None);
        }

        #[test]
        fn restore_blank_or_corrupt_starts_from_defaults_and_valid_json_restores() {
            for garbage in ["", "  ", "{", "[]", r#"{"overrides":"bad"}"#] {
                let handle = create(Some(garbage));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }
            let handle = create(Some(
                r#"{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":false}]}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"overrides":[{"messageId":"m1","expanded":true},{"messageId":"m2","expanded":false}]}"#)
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingOverridesNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    thinking_overrides::guarded(0, || {
        let restore = string(&env, &restore_json);
        thinking_overrides::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingOverridesFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = thinking_overrides::guarded(false, || thinking_overrides::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingOverridesDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    thinking_overrides::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = thinking_overrides::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingOverridesSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    thinking_overrides::guarded(null_mut(), || {
        let Some(snapshot) = thinking_overrides::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

/// Opaque chat in-conversation search navigation handles (the 13th stateful
/// UI registry).
///
/// `ChatSearchController` owns one `jlong` per instance. Handles are
/// monotonically increasing ids into a process-local registry (independent of
/// every other registry); `0`, unknown ids and double frees are rejected
/// without dereferencing memory. Each state is a `Box<Mutex<ChatSearchState>>`;
/// the registry lock serializes dispatch / snapshot against free.
mod chat_search {
    use chat_ui::ChatSearchState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatSearchState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatSearchState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle; `None`/blank/malformed restore JSON starts from
    /// defaults (the search jump is rebuildable UI state).
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatSearchState::restore(json).unwrap_or_default(),
            None => ChatSearchState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON; malformed
    /// events or dead handles return `None` and leave state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle; `false` for 0, unknown and already-freed handles.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"target":null,"counter":0}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"dismiss"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"dismiss"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_request_mark_ready_dismiss_close_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let first = dispatch(
                handle,
                r#"{"type":"request","messageId":"m1","query":"needle","reasoningMatch":true}"#,
            )
            .unwrap();
            assert_eq!(
                first,
                r#"{"target":{"messageId":"m1","query":"needle","request":1,"ready":false,"reasoningMatch":true},"counter":1}"#
            );
            // Malformed event: rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"markReady","request":"1"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(first.as_str()));
            // Stale token: valid event, accepted, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"markReady","request":0}"#).as_deref(), Some(first.as_str()));
            let ready = dispatch(handle, r#"{"type":"markReady","request":1}"#).unwrap();
            assert_eq!(
                ready,
                r#"{"target":{"messageId":"m1","query":"needle","request":1,"ready":true,"reasoningMatch":true},"counter":1}"#
            );
            let second = dispatch(handle, r#"{"type":"request","messageId":"m2","query":"q","reasoningMatch":false}"#).unwrap();
            assert_eq!(
                second,
                r#"{"target":{"messageId":"m2","query":"q","request":2,"ready":false,"reasoningMatch":false},"counter":2}"#
            );
            let dismissed = dispatch(handle, r#"{"type":"dismiss"}"#).unwrap();
            assert_eq!(dismissed, r#"{"target":null,"counter":2}"#);
            let third = dispatch(handle, r#"{"type":"request","messageId":"m3","query":"q","reasoningMatch":false}"#).unwrap();
            assert!(third.contains("\"request\":3"));

            // `close` resets target and counter but keeps the handle usable.
            assert_eq!(dispatch(handle, r#"{"type":"close"}"#).as_deref(), Some(DEFAULT_JSON));
            let after_close = dispatch(handle, r#"{"type":"request","messageId":"m4","query":"q","reasoningMatch":false}"#).unwrap();
            assert!(after_close.contains("\"request\":1"));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"dismiss"}"#), None);
        }

        #[test]
        fn restore_blank_or_corrupt_starts_from_defaults_and_valid_json_restores() {
            for garbage in ["", "  ", "{", "[]", r#"{"counter":-1}"#, r#"{"target":"bad"}"#] {
                let handle = create(Some(garbage));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }
            let handle = create(Some(
                r#"{"target":{"messageId":"m1","query":"q","request":7,"ready":true,"reasoningMatch":false},"counter":3}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"target":{"messageId":"m1","query":"q","request":7,"ready":true,"reasoningMatch":false},"counter":7}"#)
            );
            let next = dispatch(handle, r#"{"type":"request","messageId":"m2","query":"q","reasoningMatch":false}"#).unwrap();
            assert!(next.contains("\"request\":8"), "restored counter must continue at 8: {next}");
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSearchNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_search::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_search::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSearchFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_search::guarded(false, || chat_search::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSearchDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_search::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_search::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSearchSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_search::guarded(null_mut(), || {
        let Some(snapshot) = chat_search::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod path_scroll {
    use chat_ui::PathScrollState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<PathScrollState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<PathScrollState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle; `None`/blank/malformed restore JSON starts from
    /// defaults (pending anchors are transient UI state).
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => PathScrollState::restore(json).unwrap_or_default(),
            None => PathScrollState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON; malformed
    /// events or dead handles return `None` and leave state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle; `false` for 0, unknown and already-freed handles.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"pending":null,"request":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"clear"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"clear"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_queue_resolve_oneshot_clear_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let queued = dispatch(
                handle,
                r#"{"type":"queueReplacement","messageId":"m1","branchKey":"branch-footer:root","replacementId":"m1-new","visibleRows":[{"key":"m0","offset":-10},{"key":"m1","offset":40},{"key":"branch-footer:root","offset":120}]}"#,
            )
            .unwrap();
            assert_eq!(
                queued,
                r#"{"pending":[{"key":"branch-footer:root","offset":120},{"key":"m1-new","offset":40},{"key":"m0","offset":-10}],"request":null}"#
            );

            // Malformed event: rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"resolve","rowKeys":"m1"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(queued.as_str()));

            let resolved = dispatch(handle, r#"{"type":"resolve","rowKeys":["m1-new","branch-footer:root"]}"#).unwrap();
            assert_eq!(
                resolved,
                r#"{"pending":null,"request":{"rowKey":"branch-footer:root","scrollOffset":-120}}"#
            );
            // One-shot: a second resolve never replays the request.
            let again = dispatch(handle, r#"{"type":"resolve","rowKeys":["branch-footer:root"]}"#).unwrap();
            assert_eq!(again, DEFAULT_JSON);

            let deletion = dispatch(
                handle,
                r#"{"type":"queueVisible","visibleRows":[{"key":"m2","offset":80},{"key":"m2","offset":0},{"key":"m3","offset":150}]}"#,
            )
            .unwrap();
            assert_eq!(
                deletion,
                r#"{"pending":[{"key":"m2","offset":80},{"key":"m3","offset":150}],"request":null}"#
            );
            let cleared = dispatch(handle, r#"{"type":"clear"}"#).unwrap();
            assert_eq!(cleared, DEFAULT_JSON);

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_is_normalized_and_malformed_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(
                r#"{"pending":[{"key":"","offset":1},{"key":"m","offset":-7},{"key":"m","offset":9}],"request":{"rowKey":"old","scrollOffset":5}}"#,
            ));
            let restored = snapshot(handle).unwrap();
            assert_eq!(restored, r#"{"pending":[{"key":"m","offset":-7}],"request":null}"#);
            let next = dispatch(handle, r#"{"type":"resolve","rowKeys":["m"]}"#).unwrap();
            assert_eq!(next, r#"{"pending":null,"request":{"rowKey":"m","scrollOffset":7}}"#);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pathScrollNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    path_scroll::guarded(0, || {
        let restore = string(&env, &restore_json);
        path_scroll::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pathScrollFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = path_scroll::guarded(false, || path_scroll::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pathScrollDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    path_scroll::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = path_scroll::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pathScrollSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    path_scroll::guarded(null_mut(), || {
        let Some(snapshot) = path_scroll::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod history_overlays {
    use chat_ui::HistoryOverlayState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<HistoryOverlayState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<HistoryOverlayState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle; `None`/blank/malformed restore JSON starts from
    /// defaults (history dialogs are transient UI state).
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => HistoryOverlayState::restore(json).unwrap_or_default(),
            None => HistoryOverlayState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON; malformed
    /// events or dead handles return `None` and leave state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle; `false` for 0, unknown and already-freed handles.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"active":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"dismiss"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"dismiss"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_open_replace_dismiss_close_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let renamed = dispatch(handle, r#"{"type":"rename","conversationId":"c1"}"#).unwrap();
            assert_eq!(
                renamed,
                r#"{"active":{"kind":"rename","conversationId":"c1"}}"#
            );
            let deleted = dispatch(handle, r#"{"type":"delete","conversationId":"c2"}"#).unwrap();
            assert_eq!(
                deleted,
                r#"{"active":{"kind":"delete","conversationId":"c2"}}"#
            );
            let batch = dispatch(handle, r#"{"type":"confirmBatchDelete"}"#).unwrap();
            assert_eq!(batch, r#"{"active":{"kind":"confirmBatchDelete"}}"#);

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"rename","conversationId":7}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(batch.as_str()));

            // Blank id is a valid no-op while a dialog is open.
            assert_eq!(
                dispatch(handle, r#"{"type":"rename","conversationId":"  "}"#).as_deref(),
                Some(batch.as_str())
            );
            assert_eq!(
                dispatch(handle, r#"{"type":"dismiss"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let reopened = dispatch(handle, r#"{"type":"rename","conversationId":"c3"}"#).unwrap();
            assert!(reopened.contains("\"c3\""));
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_blank_ids_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let blank = create(Some(r#"{"active":{"kind":"delete","conversationId":" "}}"#));
            assert_eq!(snapshot(blank).as_deref(), Some(DEFAULT_JSON));
            assert!(free(blank));

            let handle = create(Some(r#"{"active":{"kind":"rename","conversationId":"c7"}}"#));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"active":{"kind":"rename","conversationId":"c7"}}"#)
            );
            let dismissed = dispatch(handle, r#"{"type":"dismiss"}"#).unwrap();
            assert_eq!(dismissed, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historyOverlayNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    history_overlays::guarded(0, || {
        let restore = string(&env, &restore_json);
        history_overlays::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historyOverlayFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = history_overlays::guarded(false, || history_overlays::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historyOverlayDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    history_overlays::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = history_overlays::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_historyOverlaySnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    history_overlays::guarded(null_mut(), || {
        let Some(snapshot) = history_overlays::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_overlays {
    use chat_ui::ChatOverlayState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatOverlayState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatOverlayState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    /// Creates a handle; `None`/blank/malformed restore JSON starts from
    /// defaults (dialog targets are transient UI state).
    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatOverlayState::restore(json).unwrap_or_default(),
            None => ChatOverlayState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Applies one event JSON and returns the new snapshot JSON; malformed
    /// events or dead handles return `None` and leave state untouched.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    /// Returns the current state JSON without mutating anything.
    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    /// Releases a handle; `false` for 0, unknown and already-freed handles.
    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"deleteMessageId":null,"aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"clear"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"clear"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_show_hide_clear_close_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let deleting = dispatch(handle, r#"{"type":"showDelete","messageId":"m1"}"#).unwrap();
            assert_eq!(
                deleting,
                r#"{"deleteMessageId":"m1","aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}"#
            );
            let editing = dispatch(handle, r#"{"type":"showAiEdit","messageId":"m2"}"#).unwrap();
            assert!(editing.contains(r#""deleteMessageId":"m1""#));
            assert!(editing.contains(r#""aiEditMessageId":"m2""#));
            let batch = dispatch(handle, r#"{"type":"showPendingDeleteGroups"}"#).unwrap();
            assert!(batch.contains(r#""pendingDeleteGroups":true"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"showDelete","messageId":7}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(batch.as_str()));

            // Blank id is a valid no-op while a dialog is open.
            assert_eq!(
                dispatch(handle, r#"{"type":"showDelete","messageId":"  "}"#).as_deref(),
                Some(batch.as_str())
            );
            let hidden = dispatch(handle, r#"{"type":"hideDelete"}"#).unwrap();
            assert!(hidden.contains(r#""deleteMessageId":null"#));
            assert!(hidden.contains(r#""aiEditMessageId":"m2""#));
            let cleared = dispatch(handle, r#"{"type":"clear"}"#).unwrap();
            assert_eq!(cleared, DEFAULT_JSON);
            let reopened = dispatch(handle, r#"{"type":"showFavoriteSheet","messageId":"m3"}"#).unwrap();
            assert!(reopened.contains(r#""favoriteSheetMessageId":"m3""#));
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_blank_ids_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(
                r#"{"deleteMessageId":"  ","aiEditMessageId":"m2","pendingDeleteGroups":true}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"deleteMessageId":null,"aiEditMessageId":"m2","favoriteSheetMessageId":null,"pendingDeleteGroups":true}"#)
            );
            let hidden = dispatch(handle, r#"{"type":"hideAiEdit"}"#).unwrap();
            assert!(hidden.contains(r#""aiEditMessageId":null"#));
            assert!(hidden.contains(r#""pendingDeleteGroups":true"#));
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatOverlayNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_overlays::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_overlays::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatOverlayFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_overlays::guarded(false, || chat_overlays::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatOverlayDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_overlays::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_overlays::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatOverlaySnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_overlays::guarded(null_mut(), || {
        let Some(snapshot) = chat_overlays::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_status {
    use chat_ui::ChatStatusState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatStatusState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatStatusState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatStatusState::restore(json).unwrap_or_default(),
            None => ChatStatusState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"attachError":null,"speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"clear"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"clear"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_errors_uploads_voice_clear_close_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let attach = dispatch(handle, r#"{"type":"setAttachError","message":"read failed"}"#).unwrap();
            assert_eq!(
                attach,
                r#"{"attachError":"read failed","speechError":null,"fileUploads":0,"voiceCancelling":false,"voiceTapMode":false}"#
            );
            let uploads = dispatch(handle, r#"{"type":"beginFileUpload"}"#).unwrap();
            assert!(uploads.contains(r#""fileUploads":1"#));
            assert!(uploads.contains(r#""attachError":"read failed""#));
            let voice = dispatch(handle, r#"{"type":"setVoiceTapMode","value":true}"#).unwrap();
            assert!(voice.contains(r#""voiceTapMode":true"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"setVoiceCancelling","value":"yes"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(voice.as_str()));
            // Blank message clears only that error.
            let cleared = dispatch(handle, r#"{"type":"setAttachError","message":"  "}"#).unwrap();
            assert!(cleared.contains(r#""attachError":null"#));
            assert!(cleared.contains(r#""fileUploads":1"#));
            // Stray end at zero saturates.
            let first_end = dispatch(handle, r#"{"type":"endFileUpload"}"#).unwrap();
            assert!(first_end.contains(r#""fileUploads":0"#));
            let second_end = dispatch(handle, r#"{"type":"endFileUpload"}"#).unwrap();
            assert!(second_end.contains(r#""fileUploads":0"#));
            let reset_voice = dispatch(handle, r#"{"type":"resetVoice"}"#).unwrap();
            assert!(reset_voice.contains(r#""voiceTapMode":false"#));
            let cleared_all = dispatch(handle, r#"{"type":"clear"}"#).unwrap();
            assert_eq!(cleared_all, DEFAULT_JSON);
            let reopened = dispatch(handle, r#"{"type":"setSpeechError","message":"tts"}"#).unwrap();
            assert!(reopened.contains(r#""speechError":"tts""#));
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_blank_errors_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(
                r#"{"attachError":"  ","speechError":"tts","fileUploads":3,"voiceCancelling":true}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"attachError":null,"speechError":"tts","fileUploads":3,"voiceCancelling":true,"voiceTapMode":false}"#)
            );
            let ended = dispatch(handle, r#"{"type":"endFileUpload"}"#).unwrap();
            assert!(ended.contains(r#""fileUploads":2"#));
            assert!(ended.contains(r#""voiceCancelling":true"#));
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStatusNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_status::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_status::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStatusFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_status::guarded(false, || chat_status::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStatusDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_status::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_status::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStatusSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_status::guarded(null_mut(), || {
        let Some(snapshot) = chat_status::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPendingPlaybackFrames(
    _: JNIEnv,
    _: JObject,
    written_frames: jlong,
    played_frames: jlong,
) -> jlong {
    chat_ui::speech_drain::pending_playback_frames(written_frames, played_frames)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechDrainBudgetMs(
    _: JNIEnv,
    _: JObject,
    remaining_frames: jlong,
) -> jlong {
    chat_ui::speech_drain::drain_budget_ms(remaining_frames)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPrepareForSpeech(
    env: JNIEnv,
    _: JObject,
    markdown: JString,
) -> jstring {
    let Some(text) = string(&env, &markdown) else {
        return null_mut();
    };
    let cleaned = chat_ui::speech_text::prepare_for_speech(&text);
    output(&env, &cleaned)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceIsConfigured(
    env: JNIEnv,
    _: JObject,
    enabled: jboolean,
    base_url: JString,
    chat_base_url: JString,
    reuse_chat_key: jboolean,
    chat_key: JString,
    encrypted_key: JString,
) -> jboolean {
    let base_url = string(&env, &base_url).unwrap_or_default();
    let chat_base_url = string(&env, &chat_base_url).unwrap_or_default();
    let chat_key = string(&env, &chat_key).unwrap_or_default();
    let encrypted_key = string(&env, &encrypted_key).unwrap_or_default();
    if chat_ui::voice_rules::is_configured(
        enabled != 0,
        &base_url,
        &chat_base_url,
        reuse_chat_key != 0,
        &chat_key,
        &encrypted_key,
    ) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceSpeechEndpoint(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
    base_url: JString,
    chat_base_url: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let base_url = string(&env, &base_url).unwrap_or_default();
    let chat_base_url = string(&env, &chat_base_url).unwrap_or_default();
    output(
        &env,
        &chat_ui::voice_rules::speech_endpoint(&adapter, &base_url, &chat_base_url),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceSpeechPayload(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
    text: JString,
    voice_name: JString,
    model: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let text = string(&env, &text).unwrap_or_default();
    let voice_name = string(&env, &voice_name).unwrap_or_default();
    let model = string(&env, &model).unwrap_or_default();
    output(
        &env,
        &chat_ui::voice_rules::speech_payload(&adapter, &text, &voice_name, &model),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceSecureUrl(
    env: JNIEnv,
    _: JObject,
    url: JString,
) -> jstring {
    let url = string(&env, &url).unwrap_or_default();
    output(&env, &chat_ui::voice_rules::secure_url(&url))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceFailureReason(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
    status_code: jint,
    body: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let body = string(&env, &body).unwrap_or_default();
    output(
        &env,
        &chat_ui::voice_rules::voice_failure_reason(&adapter, status_code as i64, &body),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceDashScopeAudioUrl(
    env: JNIEnv,
    _: JObject,
    body: JString,
) -> jstring {
    let body = string(&env, &body).unwrap_or_default();
    match chat_ui::voice_rules::dashscope_audio_url(&body) {
        Some(url) => output(&env, &url),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceCatalog(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    output(&env, &chat_ui::voice_catalog::catalog(&adapter))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceAdapterLabel(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    output(&env, &chat_ui::voice_catalog::adapter_label(&adapter))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceLabelOf(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
    id: JString,
    labels_json: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let id = string(&env, &id).unwrap_or_default();
    let labels_json = string(&env, &labels_json).unwrap_or_default();
    output(
        &env,
        &chat_ui::voice_catalog::label_of(&adapter, &id, &labels_json),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceQwenPreset(
    env: JNIEnv,
    _: JObject,
) -> jstring {
    output(&env, &chat_ui::voice_catalog::qwen_preset())
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceMergeBuiltIns(
    env: JNIEnv,
    _: JObject,
    adapter: JString,
    voices_json: JString,
    custom_voices_json: JString,
    labels_json: JString,
) -> jstring {
    let adapter = string(&env, &adapter).unwrap_or_default();
    let voices_json = string(&env, &voices_json).unwrap_or_default();
    let custom_voices_json = string(&env, &custom_voices_json).unwrap_or_default();
    let labels_json = string(&env, &labels_json).unwrap_or_default();
    output(
        &env,
        &chat_ui::voice_catalog::merge_builtins(
            &adapter,
            &voices_json,
            &custom_voices_json,
            &labels_json,
        ),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_voiceDescribe(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let request_json = string(&env, &request_json).unwrap_or_default();
    output(
        &env,
        &chat_ui::speech_voices::describe_voices(&request_json),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_repositoryDraftForStorage(
    env: JNIEnv,
    _: JObject,
    text: JString,
    max_chars: jint,
) -> jstring {
    let Some(text) = string(&env, &text) else {
        return null_mut();
    };
    match chat_ui::repository_text_rules::draft_for_storage(&text, max_chars.max(0) as usize) {
        Some(stored) => output(&env, &stored),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_repositoryTitleForStorage(
    env: JNIEnv,
    _: JObject,
    title: JString,
) -> jstring {
    let Some(title) = string(&env, &title) else {
        return null_mut();
    };
    match chat_ui::repository_text_rules::title_for_storage(&title) {
        Some(stored) => output(&env, &stored),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_presetReconcileFingerprint(
    env: JNIEnv,
    _: JObject,
    name: JString,
    content: JString,
) -> jstring {
    let (Some(name), Some(content)) = (string(&env, &name), string(&env, &content)) else {
        return null_mut();
    };
    let fingerprint = chat_ui::preset_reconcile::preset_reconcile_fingerprint(&name, &content);
    output(&env, &fingerprint)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_presetReconcilePlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    let Ok(request) =
        serde_json::from_str::<chat_ui::preset_reconcile::PresetReconcileRequest>(&request_json)
    else {
        return null_mut();
    };
    let plan = chat_ui::preset_reconcile::plan_built_in_preset_reconcile(&request);
    let Ok(plan_json) = serde_json::to_string(&plan) else {
        return null_mut();
    };
    output(&env, &plan_json)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_agentSessionEncode(
    env: JNIEnv,
    _: JObject,
    snapshot_json: JString,
) -> jstring {
    let Some(snapshot_json) = string(&env, &snapshot_json) else {
        return null_mut();
    };
    match chat_ui::agent_session::encode_snapshot(&snapshot_json) {
        Some(encoded) => output(&env, &encoded),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_agentSessionParse(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let raw = string(&env, &raw).unwrap_or_default();
    let result = chat_ui::agent_session::parse_result_json(&raw);
    output(&env, &result)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoritePreview(
    env: JNIEnv,
    _: JObject,
    text: JString,
) -> jstring {
    let Some(text) = string(&env, &text) else {
        return null_mut();
    };
    output(&env, &chat_ui::favorite_content::preview(&text))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteNormalizeName(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let Some(raw) = string(&env, &raw) else {
        return null_mut();
    };
    match chat_ui::favorite_content::normalize_name(&raw) {
        Some(name) => output(&env, &name),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteEncodeNames(
    env: JNIEnv,
    _: JObject,
    names_json: JString,
) -> jstring {
    let Some(names_json) = string(&env, &names_json) else {
        return null_mut();
    };
    match chat_ui::favorite_content::encode_names(&names_json) {
        Some(encoded) => output(&env, &encoded),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteDecodeNames(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let raw = string(&env, &raw).unwrap_or_default();
    output(&env, &chat_ui::favorite_content::decode_names_json(&raw))
}

fn hex_encode(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        use std::fmt::Write;
        let _ = write!(out, "{byte:02x}");
    }
    out
}

fn gate_actions_json(actions: &chat_ui::pcm_business::GateActions) -> String {
    let writes: Vec<String> = actions.write.iter().map(|chunk| hex_encode(chunk)).collect();
    serde_json::json!({ "write": writes, "start": actions.start }).to_string()
}

mod pcm_business {
    use chat_ui::pcm_business::{PcmPlaybackGateState, PcmWriterState};
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static WRITERS: OnceLock<Mutex<HashMap<i64, Box<Mutex<PcmWriterState>>>>> = OnceLock::new();
    static GATES: OnceLock<Mutex<HashMap<i64, Box<Mutex<PcmPlaybackGateState>>>>> = OnceLock::new();

    fn next_id() -> i64 {
        NEXT_HANDLE.fetch_add(1, Ordering::Relaxed).max(1)
    }

    fn writers() -> MutexGuard<'static, HashMap<i64, Box<Mutex<PcmWriterState>>>> {
        WRITERS.get_or_init(|| Mutex::new(HashMap::new())).lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn gates() -> MutexGuard<'static, HashMap<i64, Box<Mutex<PcmPlaybackGateState>>>> {
        GATES.get_or_init(|| Mutex::new(HashMap::new())).lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn new_writer() -> i64 {
        let id = next_id();
        writers().insert(id, Box::new(Mutex::new(PcmWriterState::new())));
        id
    }

    pub(super) fn free_writer(handle: i64) -> bool {
        handle != 0 && writers().remove(&handle).is_some()
    }

    pub(super) fn with_writer<T>(handle: i64, fallback: T, body: impl FnOnce(&mut PcmWriterState) -> T) -> T {
        if handle == 0 {
            return fallback;
        }
        let map = writers();
        let Some(cell) = map.get(&handle) else {
            return fallback;
        };
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        body(&mut state)
    }

    pub(super) fn new_gate(pre_roll_bytes: i32) -> i64 {
        let id = next_id();
        gates().insert(id, Box::new(Mutex::new(PcmPlaybackGateState::new(pre_roll_bytes))));
        id
    }

    pub(super) fn free_gate(handle: i64) -> bool {
        handle != 0 && gates().remove(&handle).is_some()
    }

    pub(super) fn with_gate<T>(handle: i64, fallback: T, body: impl FnOnce(&mut PcmPlaybackGateState) -> T) -> T {
        if handle == 0 {
            return fallback;
        }
        let map = gates();
        let Some(cell) = map.get(&handle) else {
            return fallback;
        };
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        body(&mut state)
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmWriterNew(
    _: JNIEnv,
    _: JObject,
) -> jlong {
    pcm_business::new_writer()
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmWriterFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = pcm_business::free_writer(handle);
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmWriterFeed(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    buffer: JByteArray,
    length: jint,
) -> jstring {
    let Some(mut data) = env.convert_byte_array(&buffer).ok() else {
        return null_mut();
    };
    let len = (length.max(0) as usize).min(data.len());
    data.truncate(len);
    let out = pcm_business::with_writer(handle, None, |state| Some(hex_encode(&state.feed(&data))));
    match out {
        Some(hex) => output(&env, &hex),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmWriterCommit(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    bytes: jint,
) {
    let _ = pcm_business::with_writer(handle, (), |state| state.commit(bytes.max(0) as i64));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmWriterBytesWritten(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jlong {
    pcm_business::with_writer(handle, 0, |state| state.bytes_written())
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmGateNew(
    _: JNIEnv,
    _: JObject,
    pre_roll_bytes: jint,
) -> jlong {
    pcm_business::new_gate(pre_roll_bytes)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmGateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = pcm_business::free_gate(handle);
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmGateWrite(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    buffer: JByteArray,
    offset: jint,
    length: jint,
) -> jstring {
    let Ok(data) = env.convert_byte_array(&buffer) else {
        return null_mut();
    };
    let start = (offset.max(0) as usize).min(data.len());
    let end = start.saturating_add(length.max(0) as usize).min(data.len());
    let actions = pcm_business::with_gate(handle, None, |state| Some(state.write(&data[start..end])));
    match actions {
        Some(actions) => output(&env, &gate_actions_json(&actions)),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmGateFinish(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    let actions = pcm_business::with_gate(handle, None, |state| Some(state.finish()));
    match actions {
        Some(actions) => output(&env, &gate_actions_json(&actions)),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_speechPcmGateIsStarted(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jboolean {
    if pcm_business::with_gate(handle, false, |state| state.is_started()) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsModelIdsEncode(
    env: JNIEnv,
    _: JObject,
    ids_json: JString,
) -> jstring {
    let Some(ids_json) = string(&env, &ids_json) else {
        return null_mut();
    };
    let ids: Vec<String> = serde_json::from_str(&ids_json).unwrap_or_default();
    output(&env, &chat_ui::settings_model_ids::encode(&ids))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsModelIdsDecode(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let raw = string(&env, &raw).unwrap_or_default();
    let ids = chat_ui::settings_model_ids::decode(&raw);
    match serde_json::to_string(&ids) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsDecode(
    env: JNIEnv,
    _: JObject,
    payload_json: JString,
) -> jstring {
    let Some(payload_json) = string(&env, &payload_json) else {
        return null_mut();
    };
    match chat_ui::settings_decode::decode(&payload_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsProfilesPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::settings_profiles::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsConnectionPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::settings_connection::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsAppearancePlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::settings_appearance::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsThemePlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::settings_theme::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsBehaviorPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::settings_behavior::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsConfigPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::settings_config::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsProfileGet(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let Some(request_json) = string(&env, &request_json) else {
        return null_mut();
    };
    match chat_ui::settings_profiles::profile_get(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiStyleResolve(
    env: JNIEnv,
    _: JObject,
    provider_kind: JString,
    configured_id: JString,
    base_url: JString,
) -> jstring {
    let provider_kind = string(&env, &provider_kind).unwrap_or_default();
    let configured_id = string(&env, &configured_id).unwrap_or_default();
    let base_url = string(&env, &base_url).unwrap_or_default();
    let style = chat_ui::settings_routing::ApiStyle::resolve(
        &provider_kind,
        &configured_id,
        &base_url,
    );
    output(&env, style.as_str())
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_isOfficialDeepSeekEndpoint(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jboolean {
    let base_url = string(&env, &base_url).unwrap_or_default();
    if chat_ui::settings_routing::is_official_deepseek_endpoint(&base_url) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_isOfficialOpenAiEndpoint(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jboolean {
    let base_url = string(&env, &base_url).unwrap_or_default();
    if chat_ui::settings_routing::is_official_openai_endpoint(&base_url) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_effectiveModelId(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
    model_id: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    let model_id = string(&env, &model_id).unwrap_or_default();
    output(
        &env,
        &chat_ui::settings_routing::effective_model_id(&base_url, &model_id),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_officialChatRoot(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    match chat_ui::endpoint_rules::official_chat_root(&base_url) {
        Some(root) => output(&env, &root),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_openAiVersionedBase(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    output(
        &env,
        &chat_ui::endpoint_rules::open_ai_versioned_base(&base_url),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatCompletionsUrl(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    output(
        &env,
        &chat_ui::endpoint_rules::chat_completions_url(&base_url),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_modelsUrl(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    output(&env, &chat_ui::endpoint_rules::models_url(&base_url))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_supportsAnthropicPromptCaching(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jboolean {
    let base_url = string(&env, &base_url).unwrap_or_default();
    if chat_ui::endpoint_rules::supports_anthropic_prompt_caching(&base_url) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_serviceApiEndpoint(
    env: JNIEnv,
    _: JObject,
    chat_base_url: JString,
    configured_base_url: JString,
    path: JString,
) -> jstring {
    let chat_base_url = string(&env, &chat_base_url).unwrap_or_default();
    let configured_base_url = string(&env, &configured_base_url).unwrap_or_default();
    let path = string(&env, &path).unwrap_or_default();
    match chat_ui::endpoint_rules::service_api_endpoint(&chat_base_url, &configured_base_url, &path) {
        Some(endpoint) => output(&env, &endpoint),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_claudeVersionFor(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    match chat_ui::api_endpoint_rules::claude_version_for(&base_url) {
        Some(version) => output(&env, version),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_anthropicMessagesUrl(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    output(
        &env,
        &chat_ui::api_endpoint_rules::anthropic_messages_url(&base_url),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_responsesUrl(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    match chat_ui::api_endpoint_rules::responses_url(&base_url) {
        Some(url) => output(&env, &url),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_modelListingPlan(
    env: JNIEnv,
    _: JObject,
    base_url: JString,
    api_key: JString,
    api_style: JString,
) -> jstring {
    let base_url = string(&env, &base_url).unwrap_or_default();
    let api_key = string(&env, &api_key).unwrap_or_default();
    let api_style = string(&env, &api_style).unwrap_or_default();
    let plan = chat_ui::api_endpoint_rules::model_listing_plan(&base_url, &api_key, &api_style);
    output(&env, &plan.to_string())
}

fn thinking_during(name: &str) -> chat_ui::thinking_display::ThinkingDuring {
    match name {
        "PARTIAL" => chat_ui::thinking_display::ThinkingDuring::Partial,
        _ => chat_ui::thinking_display::ThinkingDuring::Full,
    }
}

fn thinking_after(name: &str) -> chat_ui::thinking_display::ThinkingAfter {
    match name {
        "COLLAPSE" => chat_ui::thinking_display::ThinkingAfter::Collapse,
        _ => chat_ui::thinking_display::ThinkingAfter::Expand,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingFromLegacyAutoCollapse(
    env: JNIEnv,
    _: JObject,
    auto_collapse: jint,
) -> jstring {
    use chat_ui::thinking_display::from_legacy_auto_collapse;
    let legacy = match auto_collapse {
        x if x < 0 => None,
        0 => Some(false),
        _ => Some(true),
    };
    match serde_json::to_string(&from_legacy_auto_collapse(legacy)) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingEffectiveDuring(
    env: JNIEnv,
    _: JObject,
    expand: jboolean,
    during: JString,
) -> jstring {
    use chat_ui::thinking_display::effective_during;
    let during = string(&env, &during).unwrap_or_default();
    let value = effective_during(expand != 0, thinking_during(&during));
    let name = match value {
        chat_ui::thinking_display::ThinkingDuring::Full => "FULL",
        chat_ui::thinking_display::ThinkingDuring::Partial => "PARTIAL",
    };
    output(&env, name)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingEffectiveAfter(
    env: JNIEnv,
    _: JObject,
    expand: jboolean,
    after: JString,
) -> jstring {
    use chat_ui::thinking_display::effective_after;
    let after = string(&env, &after).unwrap_or_default();
    let value = effective_after(expand != 0, thinking_after(&after));
    let name = match value {
        chat_ui::thinking_display::ThinkingAfter::Expand => "EXPAND",
        chat_ui::thinking_display::ThinkingAfter::Collapse => "COLLAPSE",
    };
    output(&env, name)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_thinkingExpandedByDefault(
    env: JNIEnv,
    _: JObject,
    reasoning_streaming: jboolean,
    expand: jboolean,
    during: JString,
    after: JString,
) -> jboolean {
    use chat_ui::thinking_display::thinking_expanded_by_default;
    let during = string(&env, &during).unwrap_or_default();
    let after = string(&env, &after).unwrap_or_default();
    if thinking_expanded_by_default(
        reasoning_streaming != 0,
        expand != 0,
        thinking_during(&during),
        thinking_after(&after),
    ) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_resolveThinkingExpanded(
    env: JNIEnv,
    _: JObject,
    override_value: jint,
    reasoning_streaming: jboolean,
    expand: jboolean,
    during: JString,
    after: JString,
) -> jboolean {
    use chat_ui::thinking_display::resolve_thinking_expanded;
    let override_opt = match override_value {
        x if x < 0 => None,
        0 => Some(false),
        _ => Some(true),
    };
    let during = string(&env, &during).unwrap_or_default();
    let after = string(&env, &after).unwrap_or_default();
    if resolve_thinking_expanded(
        override_opt,
        reasoning_streaming != 0,
        expand != 0,
        thinking_during(&during),
        thinking_after(&after),
    ) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_shouldAnimateThinkingExpand(
    _: JNIEnv,
    _: JObject,
    char_count: jint,
    content_height_px: jint,
    viewport_height_px: jint,
) -> jboolean {
    if chat_ui::thinking_display::should_animate_thinking_expand(char_count, content_height_px, viewport_height_px) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_contextCompactDefaultThresholdPercent(
    _: JNIEnv,
    _: JObject,
    model_window: jint,
) -> jfloat {
    chat_ui::context_compaction_thresholds::default_threshold_percent(model_window)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_contextCompactThresholdPercent(
    _: JNIEnv,
    _: JObject,
    model_window: jint,
    setting_percent: jint,
) -> jfloat {
    chat_ui::context_compaction_thresholds::threshold_percent(model_window, setting_percent)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_contextCompactThresholdTokensForSetting(
    _: JNIEnv,
    _: JObject,
    model_window: jint,
    setting_percent: jint,
) -> jint {
    chat_ui::context_compaction_thresholds::threshold_tokens_for_setting(model_window, setting_percent)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_contextCompactThresholdTokensForPercent(
    _: JNIEnv,
    _: JObject,
    model_window: jint,
    threshold_percent: jfloat,
) -> jint {
    chat_ui::context_compaction_thresholds::threshold_tokens_for_percent(model_window, threshold_percent)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_contextCompactReserveTokens(
    _: JNIEnv,
    _: JObject,
    model_window: jint,
    setting_percent: jint,
) -> jint {
    chat_ui::context_compaction_thresholds::reserve_tokens(model_window, setting_percent)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_contextCompactRecentTokenBudget(
    _: JNIEnv,
    _: JObject,
    model_window: jint,
    request_window: jint,
    setting_percent: jint,
) -> jint {
    let request = if request_window > 0 { Some(request_window) } else { None };
    chat_ui::context_compaction_thresholds::recent_token_budget(model_window, request, setting_percent)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_markdownNormalizeSoftBreaks(
    env: JNIEnv,
    _: JObject,
    markdown: JString,
) -> jstring {
    let Some(markdown) = string(&env, &markdown) else {
        return null_mut();
    };
    output(&env, &chat_ui::markdown_soft_breaks::normalize_soft_breaks(&markdown))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_markdownNeedsSoftBreak(
    env: JNIEnv,
    _: JObject,
    line: JString,
    next: JString,
) -> jboolean {
    let (Some(line), Some(next)) = (string(&env, &line), string(&env, &next)) else {
        return 0;
    };
    if chat_ui::markdown_soft_breaks::needs_soft_break(&line, &next) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_markdownFenceMarkerOf(
    env: JNIEnv,
    _: JObject,
    trimmed: JString,
) -> jstring {
    let Some(trimmed) = string(&env, &trimmed) else {
        return null_mut();
    };
    match chat_ui::markdown_soft_breaks::fence_marker_of(&trimmed) {
        Some(marker) => output(&env, marker),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_markdownNormalizeListIndent(
    env: JNIEnv,
    _: JObject,
    markdown: JString,
) -> jstring {
    let Some(markdown) = string(&env, &markdown) else {
        return null_mut();
    };
    output(&env, &chat_ui::markdown_list_indent::normalize_list_indent(&markdown))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_typographyEffectiveFontScale(
    _: JNIEnv,
    _: JObject,
    override_enabled: jboolean,
    has_custom_scale: jboolean,
    custom_scale: jfloat,
    global_scale: jfloat,
) -> jfloat {
    chat_ui::typography_settings::effective_font_scale(
        override_enabled != 0,
        if has_custom_scale != 0 { Some(custom_scale) } else { None },
        global_scale,
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_typographyEffectiveTextColor(
    _: JNIEnv,
    _: JObject,
    custom_color_enabled: jboolean,
    slot_is_user: jboolean,
    use_theme_color: jboolean,
    is_dark: jboolean,
    has_light: jboolean,
    light_argb: jint,
    has_dark: jboolean,
    dark_argb: jint,
    default_argb: jint,
    has_theme: jboolean,
    theme_argb: jint,
) -> jint {
    chat_ui::typography_settings::effective_text_color(
        custom_color_enabled != 0,
        slot_is_user != 0,
        use_theme_color != 0,
        is_dark != 0,
        if has_light != 0 { Some(light_argb) } else { None },
        if has_dark != 0 { Some(dark_argb) } else { None },
        default_argb,
        if has_theme != 0 { Some(theme_argb) } else { None },
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_markdownSelectionCopyText(
    env: JNIEnv,
    _: JObject,
    normalized_markdown: JString,
) -> jstring {
    let Some(normalized_markdown) = string(&env, &normalized_markdown) else {
        return null_mut();
    };
    output(&env, &chat_ui::selection_copy_text::selection_copy_text(&normalized_markdown))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageMarkInheritedThinking(
    env: JNIEnv,
    _: JObject,
    text: JString,
) -> jstring {
    let Some(text) = string(&env, &text) else {
        return null_mut();
    };
    output(&env, &chat_ui::message_editing::mark_inherited_thinking(&text))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageEditableReasoning(
    env: JNIEnv,
    _: JObject,
    reasoning: JString,
    timeline_json: JString,
) -> jstring {
    let (Some(reasoning), Some(timeline_json)) = (string(&env, &reasoning), string(&env, &timeline_json)) else {
        return null_mut();
    };
    let Ok(timeline) = serde_json::from_str::<Vec<chat_ui::message_editing::ReplyBlockData>>(&timeline_json) else {
        return null_mut();
    };
    let reasoning_opt = if reasoning.trim().is_empty() { None } else { Some(reasoning.as_str()) };
    let value = chat_ui::message_editing::editable_reasoning_of(reasoning_opt, &timeline);
    match serde_json::to_string(&value) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageInheritedThinking(
    env: JNIEnv,
    _: JObject,
    assistant: jboolean,
    timeline_json: JString,
    reasoning: JString,
    reasoning_seconds: jlong,
) -> jstring {
    let (Some(timeline_json), Some(reasoning)) = (string(&env, &timeline_json), string(&env, &reasoning)) else {
        return null_mut();
    };
    let Ok(timeline) = serde_json::from_str::<Vec<chat_ui::message_editing::ReplyBlockData>>(&timeline_json) else {
        return null_mut();
    };
    let reasoning_opt = if reasoning.trim().is_empty() { None } else { Some(reasoning.as_str()) };
    let seconds = if reasoning_seconds > 0 { Some(reasoning_seconds) } else { None };
    let blocks = chat_ui::message_editing::inherited_thinking_from(
        assistant != 0,
        &timeline,
        reasoning_opt,
        seconds,
    );
    match serde_json::to_string(&blocks) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageInheritedThinkingForEdit(
    env: JNIEnv,
    _: JObject,
    assistant: jboolean,
    timeline_json: JString,
    reasoning: JString,
    reasoning_seconds: jlong,
    has_edited_reasoning: jboolean,
    edited_reasoning: JString,
) -> jstring {
    let (Some(timeline_json), Some(reasoning), Some(edited_reasoning)) =
        (string(&env, &timeline_json), string(&env, &reasoning), string(&env, &edited_reasoning))
    else {
        return null_mut();
    };
    let Ok(timeline) = serde_json::from_str::<Vec<chat_ui::message_editing::ReplyBlockData>>(&timeline_json) else {
        return null_mut();
    };
    let reasoning_opt = if reasoning.trim().is_empty() { None } else { Some(reasoning.as_str()) };
    let edited_opt = if has_edited_reasoning != 0 { Some(edited_reasoning.as_str()) } else { None };
    let seconds = if reasoning_seconds > 0 { Some(reasoning_seconds) } else { None };
    let blocks = chat_ui::message_editing::inherited_thinking_for_edit(
        assistant != 0,
        &timeline,
        reasoning_opt,
        seconds,
        edited_opt,
    );
    match serde_json::to_string(&blocks) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageRewriteTimelineReasoning(
    env: JNIEnv,
    _: JObject,
    timeline_json: JString,
    reasoning: JString,
) -> jstring {
    let (Some(timeline_json), Some(reasoning)) = (string(&env, &timeline_json), string(&env, &reasoning)) else {
        return null_mut();
    };
    let Ok(timeline) = serde_json::from_str::<Vec<chat_ui::message_editing::ReplyBlockData>>(&timeline_json) else {
        return null_mut();
    };
    let reasoning_opt = if reasoning.trim().is_empty() { None } else { Some(reasoning.as_str()) };
    let out = chat_ui::message_editing::rewrite_timeline_reasoning(&timeline, reasoning_opt);
    match serde_json::to_string(&out) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageRewriteTimelineText(
    env: JNIEnv,
    _: JObject,
    timeline_json: JString,
    text: JString,
) -> jstring {
    let (Some(timeline_json), Some(text)) = (string(&env, &timeline_json), string(&env, &text)) else {
        return null_mut();
    };
    let Ok(timeline) = serde_json::from_str::<Vec<chat_ui::message_editing::ReplyBlockData>>(&timeline_json) else {
        return null_mut();
    };
    let out = chat_ui::message_editing::rewrite_timeline_text(&timeline, &text);
    match serde_json::to_string(&out) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_attachmentTokenSummary(
    env: JNIEnv,
    _: JObject,
    attachments_json: JString,
) -> jstring {
    let Some(attachments_json) = string(&env, &attachments_json) else {
        return null_mut();
    };
    let Ok(attachments) = serde_json::from_str::<Vec<chat_ui::attachment_tokens::AttachmentTokenInput>>(&attachments_json) else {
        return null_mut();
    };
    let summary = chat_ui::attachment_tokens::attachment_token_summary(&attachments);
    match serde_json::to_string(&summary) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageIsSendableOutgoing(
    env: JNIEnv,
    _: JObject,
    content: JString,
    attachments_json: JString,
) -> jboolean {
    let (Some(content), Some(attachments_json)) = (string(&env, &content), string(&env, &attachments_json)) else {
        return 0;
    };
    let Ok(attachments) = serde_json::from_str::<Vec<chat_ui::attachment_tokens::AttachmentTokenInput>>(&attachments_json) else {
        return 0;
    };
    if chat_ui::attachment_tokens::is_sendable_outgoing(&content, &attachments) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_userContentJson(
    env: JNIEnv,
    _: JObject,
    text: JString,
    attachments_json: JString,
) -> jstring {
    let (Some(text), Some(attachments_json)) = (string(&env, &text), string(&env, &attachments_json)) else {
        return null_mut();
    };
    let Ok(attachments) = serde_json::from_str::<Vec<chat_ui::attachment_tokens::AttachmentTokenInput>>(&attachments_json) else {
        return null_mut();
    };
    output(&env, &chat_ui::user_content::user_content_json(&text, &attachments))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_generatedImageRecentId(
    env: JNIEnv,
    _: JObject,
    path_json: JString,
    latest_user_id: JString,
    explicit_reference: jboolean,
) -> jstring {
    let (Some(path_json), Some(latest_user_id)) = (string(&env, &path_json), string(&env, &latest_user_id)) else {
        return null_mut();
    };
    let Ok(path) = serde_json::from_str::<Vec<chat_ui::generated_image_reference::PathMessageRef>>(&path_json) else {
        return null_mut();
    };
    match chat_ui::generated_image_reference::recent_generated_image_id(&path, &latest_user_id, explicit_reference != 0) {
        Some(id) => output(&env, &id),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageShouldAttachVisualFollowUp(
    env: JNIEnv,
    _: JObject,
    role_user: jboolean,
    id: JString,
    has_latest_user: jboolean,
    latest_user_id: JString,
    has_image_attachment: jboolean,
    has_image: jboolean,
) -> jboolean {
    let (Some(id), Some(latest_user_id)) = (string(&env, &id), string(&env, &latest_user_id)) else {
        return 0;
    };
    if chat_ui::generated_image_reference::should_attach_visual_follow_up(
        role_user != 0,
        &id,
        has_latest_user != 0,
        &latest_user_id,
        has_image_attachment != 0,
        has_image != 0,
    ) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_generatedImageHeadContext(
    env: JNIEnv,
    _: JObject,
    mentions_generated_image: jboolean,
) -> jstring {
    output(&env, &chat_ui::generated_image_reference::head_context_for_generated_image(mentions_generated_image != 0))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_titlePlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    share_export::guarded(null_mut(), || {
        let Some(request_json) = string(&env, &request_json) else {
            return null_mut();
        };
        match chat_ui::conversation_title_plan::plan(&request_json) {
            Some(json) => output(&env, &json),
            None => null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_titleDerived(
    env: JNIEnv,
    _: JObject,
    first_user_message: JString,
    fallback: JString,
) -> jstring {
    let (Some(first_user_message), Some(fallback)) = (string(&env, &first_user_message), string(&env, &fallback)) else {
        return null_mut();
    };
    output(&env, &chat_ui::conversation_title::derived_title(&first_user_message, &fallback))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_titleCleanGenerated(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let Some(raw) = string(&env, &raw) else {
        return null_mut();
    };
    match chat_ui::conversation_title::clean_generated_title(&raw) {
        Some(title) => output(&env, &title),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_titleIsAuto(
    env: JNIEnv,
    _: JObject,
    title: JString,
) -> jboolean {
    let Some(title) = string(&env, &title) else {
        return 0;
    };
    if chat_ui::conversation_title::is_auto_title(&title) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_latestReminderNormalizeRegion(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let Some(raw) = string(&env, &raw) else {
        return null_mut();
    };
    output(&env, &chat_ui::latest_reminder::normalize_region(&raw))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_latestReminderFormat(
    env: JNIEnv,
    _: JObject,
    date: JString,
    weekday: JString,
    region: JString,
    platform: JString,
    language_label: JString,
) -> jstring {
    let (Some(date), Some(weekday), Some(region), Some(platform), Some(language_label)) = (
        string(&env, &date),
        string(&env, &weekday),
        string(&env, &region),
        string(&env, &platform),
        string(&env, &language_label),
    ) else {
        return null_mut();
    };
    output(
        &env,
        &chat_ui::latest_reminder::format_latest_reminder(&date, &weekday, &region, &platform, &language_label),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_timeContextIsTrustworthy(
    _: JNIEnv,
    _: JObject,
    millis: jlong,
    now_millis: jlong,
) -> jboolean {
    if chat_ui::time_context::is_trustworthy(millis, now_millis) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_timeContextSpanLabel(
    env: JNIEnv,
    _: JObject,
    delta_millis: jlong,
    cjk: jboolean,
) -> jstring {
    match chat_ui::time_context::span_label(delta_millis, cjk != 0) {
        Some(label) => output(&env, &label),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_timeContextBuildNote(
    env: JNIEnv,
    _: JObject,
    cjk: jboolean,
    now_millis: jlong,
    last_message_at_millis: jlong,
    conversation_start_millis: jlong,
    date: JString,
    weekday_cjk: JString,
    weekday_en: JString,
    time_hhmm: JString,
    zone_id: JString,
    offset_label: JString,
    start_date: JString,
    include_date: jboolean,
    include_weekday: jboolean,
) -> jstring {
    let (
        Some(date),
        Some(weekday_cjk),
        Some(weekday_en),
        Some(time_hhmm),
        Some(zone_id),
        Some(offset_label),
        Some(start_date),
    ) = (
        string(&env, &date),
        string(&env, &weekday_cjk),
        string(&env, &weekday_en),
        string(&env, &time_hhmm),
        string(&env, &zone_id),
        string(&env, &offset_label),
        string(&env, &start_date),
    ) else {
        return null_mut();
    };
    let pieces = chat_ui::time_context::NotePieces {
        cjk: cjk != 0,
        now_millis,
        last_message_at_millis,
        conversation_start_millis,
        date: &date,
        weekday_cjk: &weekday_cjk,
        weekday_en: &weekday_en,
        time_hhmm: &time_hhmm,
        zone_id: &zone_id,
        offset_label: &offset_label,
        start_date: &start_date,
        include_date: include_date != 0,
        include_weekday: include_weekday != 0,
    };
    output(&env, &chat_ui::time_context::build_note(&pieces))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_timeContextDateInstruction(
    env: JNIEnv,
    _: JObject,
    date: JString,
) -> jstring {
    let Some(date) = string(&env, &date) else {
        return null_mut();
    };
    output(&env, &chat_ui::time_context::date_instruction(&date))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiKeyNormalize(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let Some(raw) = string(&env, &raw) else {
        return null_mut();
    };
    output(&env, &chat_ui::api_key::normalize(&raw))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiKeyIsHeaderSafe(
    env: JNIEnv,
    _: JObject,
    key: JString,
) -> jboolean {
    let Some(key) = string(&env, &key) else {
        return 0;
    };
    if chat_ui::api_key::is_header_safe(&key) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiKeyFirstIllegalCode(
    env: JNIEnv,
    _: JObject,
    key: JString,
) -> jint {
    let Some(key) = string(&env, &key) else {
        return -1;
    };
    chat_ui::api_key::first_illegal_code(&key).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiImageExceedsDimensionLimit(
    _: JNIEnv,
    _: JObject,
    width: jint,
    height: jint,
) -> jboolean {
    if chat_ui::api_image::exceeds_dimension_limit(width, height) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiImageDetect(
    env: JNIEnv,
    _: JObject,
    bytes: JByteArray,
) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&bytes) else {
        return null_mut();
    };
    output(&env, chat_ui::api_image::detect(&bytes).name())
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiImageMediaTypeOf(
    env: JNIEnv,
    _: JObject,
    bytes: JByteArray,
    declared: JString,
) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&bytes) else {
        return null_mut();
    };
    let declared = string(&env, &declared).unwrap_or_default();
    output(&env, chat_ui::api_image::media_type_of(&bytes, &declared))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiImageLegalMediaType(
    env: JNIEnv,
    _: JObject,
    mime: JString,
) -> jstring {
    let mime = string(&env, &mime).unwrap_or_default();
    output(&env, chat_ui::api_image::legal_media_type(&mime))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_compactionFingerprint(
    env: JNIEnv,
    _: JObject,
    parts_json: JString,
) -> jstring {
    let Some(parts_json) = string(&env, &parts_json) else {
        return null_mut();
    };
    let Ok(parts) = serde_json::from_str::<Vec<String>>(&parts_json) else {
        return null_mut();
    };
    output(&env, &chat_ui::compaction_checkpoint::compaction_fingerprint(&parts))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_backupUniqueCopyTitle(
    env: JNIEnv,
    _: JObject,
    candidates_json: JString,
    taken_json: JString,
) -> jstring {
    let (Some(candidates_json), Some(taken_json)) = (string(&env, &candidates_json), string(&env, &taken_json)) else {
        return null_mut();
    };
    let (Ok(candidates), Ok(taken)) = (
        serde_json::from_str::<Vec<String>>(&candidates_json),
        serde_json::from_str::<Vec<String>>(&taken_json),
    ) else {
        return null_mut();
    };
    match chat_ui::backup_import::unique_copy_title(&candidates, &taken) {
        Some(title) => output(&env, &title),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_backupFreshMessageRefs(
    env: JNIEnv,
    _: JObject,
    new_id: JString,
    refs_json: JString,
) -> jstring {
    let (Some(new_id), Some(refs_json)) = (string(&env, &new_id), string(&env, &refs_json)) else {
        return null_mut();
    };
    let Ok(refs) = serde_json::from_str::<Vec<chat_ui::backup_import::FreshMessageRef>>(&refs_json) else {
        return null_mut();
    };
    match serde_json::to_string(&chat_ui::backup_import::fresh_message_refs(&new_id, &refs)) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_backupFreshCompactionRefs(
    env: JNIEnv,
    _: JObject,
    new_id: JString,
    refs_json: JString,
) -> jstring {
    let (Some(new_id), Some(refs_json)) = (string(&env, &new_id), string(&env, &refs_json)) else {
        return null_mut();
    };
    let Ok(refs) = serde_json::from_str::<Vec<chat_ui::backup_import::FreshCompactionRef>>(&refs_json) else {
        return null_mut();
    };
    match serde_json::to_string(&chat_ui::backup_import::fresh_compaction_refs(&new_id, &refs)) {
        Ok(json) => output(&env, &json),
        Err(_) => null_mut(),
    }
}

mod chat_notices {
    use chat_ui::ChatNoticesState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatNoticesState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatNoticesState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatNoticesState::restore(json).unwrap_or_default(),
            None => ChatNoticesState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatNoticesNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_notices::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_notices::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatNoticesFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_notices::guarded(false, || chat_notices::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatNoticesDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_notices::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_notices::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatNoticesSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_notices::guarded(null_mut(), || {
        let Some(snapshot) = chat_notices::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_runtime {
    use chat_ui::ChatRuntimeState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatRuntimeState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatRuntimeState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatRuntimeState::restore(json).unwrap_or_default(),
            None => ChatRuntimeState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatRuntimeNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_runtime::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_runtime::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatRuntimeFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_runtime::guarded(false, || chat_runtime::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatRuntimeDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_runtime::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_runtime::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatRuntimeSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_runtime::guarded(null_mut(), || {
        let Some(snapshot) = chat_runtime::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_loading {
    use chat_ui::ChatLoadingState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatLoadingState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatLoadingState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatLoadingState::restore(json).unwrap_or_default(),
            None => ChatLoadingState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatLoadingNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_loading::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_loading::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatLoadingFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_loading::guarded(false, || chat_loading::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatLoadingDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_loading::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_loading::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatLoadingSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_loading::guarded(null_mut(), || {
        let Some(snapshot) = chat_loading::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_flags {
    use chat_ui::ChatFlagsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatFlagsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatFlagsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatFlagsState::restore(json).unwrap_or_default(),
            None => ChatFlagsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFlagsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_flags::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_flags::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFlagsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_flags::guarded(false, || chat_flags::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFlagsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_flags::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_flags::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFlagsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_flags::guarded(null_mut(), || {
        let Some(snapshot) = chat_flags::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_text {
    use chat_ui::ChatTextState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatTextState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatTextState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatTextState::restore(json).unwrap_or_default(),
            None => ChatTextState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTextNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_text::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_text::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTextFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_text::guarded(false, || chat_text::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTextDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_text::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_text::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTextSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_text::guarded(null_mut(), || {
        let Some(snapshot) = chat_text::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_transient {
    use chat_ui::ChatUsageState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatUsageState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatUsageState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatUsageState::restore(json).unwrap_or_default(),
            None => ChatUsageState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_transient::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_transient::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_transient::guarded(false, || chat_transient::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_transient::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_transient::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_transient::guarded(null_mut(), || {
        let Some(snapshot) = chat_transient::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_compaction {
    use chat_ui::ChatCompactionState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatCompactionState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatCompactionState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatCompactionState::restore(json).unwrap_or_default(),
            None => ChatCompactionState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatCompactionNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_compaction::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_compaction::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatCompactionFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_compaction::guarded(false, || chat_compaction::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatCompactionDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_compaction::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_compaction::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatCompactionSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_compaction::guarded(null_mut(), || {
        let Some(snapshot) = chat_compaction::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_presets {
    use chat_ui::ChatPresetsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatPresetsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatPresetsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatPresetsState::restore(json).unwrap_or_default(),
            None => ChatPresetsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatPresetsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_presets::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_presets::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatPresetsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_presets::guarded(false, || chat_presets::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatPresetsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_presets::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_presets::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatPresetsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_presets::guarded(null_mut(), || {
        let Some(snapshot) = chat_presets::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_models {
    use chat_ui::ChatModelsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatModelsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatModelsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatModelsState::restore(json).unwrap_or_default(),
            None => ChatModelsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatModelsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_models::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_models::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatModelsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_models::guarded(false, || chat_models::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatModelsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_models::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_models::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatModelsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_models::guarded(null_mut(), || {
        let Some(snapshot) = chat_models::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_messages {
    use chat_ui::ChatMessagesState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatMessagesState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatMessagesState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatMessagesState::restore(json).unwrap_or_default(),
            None => ChatMessagesState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    /// Dispatch returns the compact accepted-revision ack, not the whole list.
    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let (next, ack) = state.apply_json(event_json).ok()?;
        let ack_json = serde_json::to_string(&ack).ok()?;
        *state = next;
        Some(ack_json)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatMessagesNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_messages::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_messages::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatMessagesFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_messages::guarded(false, || chat_messages::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatMessagesDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_messages::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(ack) = chat_messages::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &ack)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatMessagesSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_messages::guarded(null_mut(), || {
        let Some(snapshot) = chat_messages::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_stored_settings {
    use chat_ui::ChatStoredSettingsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatStoredSettingsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatStoredSettingsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatStoredSettingsState::restore(json).unwrap_or_default(),
            None => ChatStoredSettingsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStoredSettingsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_stored_settings::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_stored_settings::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStoredSettingsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_stored_settings::guarded(false, || chat_stored_settings::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStoredSettingsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_stored_settings::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_stored_settings::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatStoredSettingsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_stored_settings::guarded(null_mut(), || {
        let Some(snapshot) = chat_stored_settings::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_conversation_settings {
    use chat_ui::ChatConversationSettingsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatConversationSettingsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatConversationSettingsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatConversationSettingsState::restore(json).unwrap_or_default(),
            None => ChatConversationSettingsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatConversationSettingsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_conversation_settings::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_conversation_settings::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatConversationSettingsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_conversation_settings::guarded(false, || chat_conversation_settings::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatConversationSettingsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_conversation_settings::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_conversation_settings::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatConversationSettingsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_conversation_settings::guarded(null_mut(), || {
        let Some(snapshot) = chat_conversation_settings::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_agent_session_state {
    use chat_ui::ChatAgentSessionState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatAgentSessionState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatAgentSessionState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatAgentSessionState::restore(json).unwrap_or_default(),
            None => ChatAgentSessionState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatAgentSessionNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_agent_session_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_agent_session_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatAgentSessionFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_agent_session_state::guarded(false, || chat_agent_session_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatAgentSessionDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_agent_session_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_agent_session_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatAgentSessionSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_agent_session_state::guarded(null_mut(), || {
        let Some(snapshot) = chat_agent_session_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_context_stats_state {
    use chat_ui::ChatContextStatsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatContextStatsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatContextStatsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatContextStatsState::restore(json).unwrap_or_default(),
            None => ChatContextStatsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatContextStatsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_context_stats_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_context_stats_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatContextStatsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_context_stats_state::guarded(false, || chat_context_stats_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatContextStatsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_context_stats_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_context_stats_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatContextStatsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_context_stats_state::guarded(null_mut(), || {
        let Some(snapshot) = chat_context_stats_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_favorites_state {
    use chat_ui::ChatFavoritesState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatFavoritesState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatFavoritesState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatFavoritesState::restore(json).unwrap_or_default(),
            None => ChatFavoritesState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFavoritesNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_favorites_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_favorites_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFavoritesFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_favorites_state::guarded(false, || chat_favorites_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFavoritesDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_favorites_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_favorites_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatFavoritesSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_favorites_state::guarded(null_mut(), || {
        let Some(snapshot) = chat_favorites_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod scroll_follow {
    use chat_ui::ScrollFollowState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ScrollFollowState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ScrollFollowState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ScrollFollowState::restore(json).unwrap_or_default(),
            None => ScrollFollowState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"detached":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"detach"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"detach"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_detach_follow_reset_close_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let detached = dispatch(handle, r#"{"type":"detach"}"#).unwrap();
            assert_eq!(detached, r#"{"detached":true}"#);
            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"bad"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(r#"{"detached":true}"#));
            // Idempotent detach, then follow clears.
            assert_eq!(
                dispatch(handle, r#"{"type":"detach"}"#).as_deref(),
                Some(r#"{"detached":true}"#)
            );
            let followed = dispatch(handle, r#"{"type":"follow","future":1}"#).unwrap();
            assert_eq!(followed, DEFAULT_JSON);
            let again = dispatch(handle, r#"{"type":"detach"}"#).unwrap();
            assert_eq!(again, r#"{"detached":true}"#);
            assert_eq!(
                dispatch(handle, r#"{"type":"reset"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let _ = dispatch(handle, r#"{"type":"detach"}"#);
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(r#"{"detached":true,"future":1}"#));
            assert_eq!(snapshot(handle).as_deref(), Some(r#"{"detached":true}"#));
            let followed = dispatch(handle, r#"{"type":"follow"}"#).unwrap();
            assert_eq!(followed, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_scrollFollowNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    scroll_follow::guarded(0, || {
        let restore = string(&env, &restore_json);
        scroll_follow::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_scrollFollowFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = scroll_follow::guarded(false, || scroll_follow::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_scrollFollowDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    scroll_follow::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = scroll_follow::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_scrollFollowSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    scroll_follow::guarded(null_mut(), || {
        let Some(snapshot) = scroll_follow::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_signals {
    use chat_ui::ChatSignalsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatSignalsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatSignalsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatSignalsState::restore(json).unwrap_or_default(),
            None => ChatSignalsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"composerNudge":0,"hideKeyboardTick":0,"searchPlacementReset":0}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"reset"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"reset"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_increment_reset_close_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let nudged = dispatch(handle, r#"{"type":"nudgeComposer"}"#).unwrap();
            assert_eq!(
                nudged,
                r#"{"composerNudge":1,"hideKeyboardTick":0,"searchPlacementReset":0}"#
            );
            let hid = dispatch(handle, r#"{"type":"hideKeyboard"}"#).unwrap();
            assert!(hid.contains(r#""composerNudge":1"#));
            assert!(hid.contains(r#""hideKeyboardTick":1"#));
            let placed = dispatch(handle, r#"{"type":"resetSearchPlacement","future":1}"#).unwrap();
            assert!(placed.contains(r#""searchPlacementReset":1"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"unknown"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(placed.as_str()));

            assert_eq!(
                dispatch(handle, r#"{"type":"reset"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let _ = dispatch(handle, r#"{"type":"hideKeyboard"}"#);
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(r#"{"composerNudge":2,"searchPlacementReset":5,"future":1}"#));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"composerNudge":2,"hideKeyboardTick":0,"searchPlacementReset":5}"#)
            );
            let nudged = dispatch(handle, r#"{"type":"nudgeComposer"}"#).unwrap();
            assert!(nudged.contains(r#""composerNudge":3"#));
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSignalsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_signals::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_signals::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSignalsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_signals::guarded(false, || chat_signals::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSignalsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_signals::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_signals::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatSignalsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_signals::guarded(null_mut(), || {
        let Some(snapshot) = chat_signals::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod favorites_overlays {
    use chat_ui::FavoriteOverlaysState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<FavoriteOverlaysState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<FavoriteOverlaysState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => FavoriteOverlaysState::restore(json).unwrap_or_default(),
            None => FavoriteOverlaysState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"reset"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"reset"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_overlays_round_trip_and_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let sheet = dispatch(handle, r#"{"type":"openSheet","kind":"single","favoriteId":"f1"}"#).unwrap();
            assert_eq!(
                sheet,
                r#"{"sheet":{"kind":"single","favoriteId":"f1"},"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}"#
            );
            let note = dispatch(handle, r#"{"type":"openNote","favoriteId":"f2"}"#).unwrap();
            assert!(note.contains(r#""noteTargetId":"f2""#));
            assert!(note.contains(r#""sheet":{"kind":"single","favoriteId":"f1"}"#));
            let viewer = dispatch(handle, r#"{"type":"openViewer","favoriteId":"f3"}"#).unwrap();
            assert!(viewer.contains(r#""viewerFavoriteId":"f3""#));
            let batch = dispatch(handle, r#"{"type":"openBatchDelete"}"#).unwrap();
            assert!(batch.contains(r#""batchDeleteOpen":true"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"openSheet","kind":"nope"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(batch.as_str()));
            // Blank id ignored while existing viewer stays.
            assert_eq!(
                dispatch(handle, r#"{"type":"openViewer","favoriteId":"  "}"#).as_deref(),
                Some(batch.as_str())
            );
            assert_eq!(
                dispatch(handle, r#"{"type":"reset"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let _ = dispatch(handle, r#"{"type":"openFilterMenu","future":1}"#);
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(
                r#"{"sheet":{"kind":"single","favoriteId":" "},"noteTargetId":"","viewerFavoriteId":"f4","future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":"f4","batchDeleteOpen":false}"#)
            );
            let closed = dispatch(handle, r#"{"type":"closeViewer"}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteOverlayNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    favorites_overlays::guarded(0, || {
        let restore = string(&env, &restore_json);
        favorites_overlays::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteOverlayFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = favorites_overlays::guarded(false, || favorites_overlays::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteOverlayDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    favorites_overlays::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = favorites_overlays::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteOverlaySnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    favorites_overlays::guarded(null_mut(), || {
        let Some(snapshot) = favorites_overlays::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod favorite_folders_sheet {
    use chat_ui::FavoriteFoldersSheetState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<FavoriteFoldersSheetState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<FavoriteFoldersSheetState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => FavoriteFoldersSheetState::restore(json).unwrap_or_default(),
            None => FavoriteFoldersSheetState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"checked":[],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"reset"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"reset"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_sheet_flow_round_trip_and_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let seeded = dispatch(handle, r#"{"type":"setChecked","ids":["a","b","a"," "]}"#).unwrap();
            assert_eq!(
                seeded,
                r#"{"checked":["a","b"],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}"#
            );
            let toggled = dispatch(handle, r#"{"type":"toggle","id":"a"}"#).unwrap();
            assert!(toggled.contains(r#""checked":["b"]"#));
            let creating = dispatch(handle, r#"{"type":"openCreate"}"#).unwrap();
            assert!(creating.contains(r#""creating":true"#));
            let renaming = dispatch(handle, r#"{"type":"openRename","folderId":"f1"}"#).unwrap();
            assert!(renaming.contains(r#""renameTargetId":"f1""#));
            let closing = dispatch(handle, r#"{"type":"beginClosing"}"#).unwrap();
            assert!(closing.contains(r#""closing":true"#));

            // Closing guards opens; malformed events rejected without mutating.
            assert_eq!(dispatch(handle, r#"{"type":"openDelete","folderId":"f2"}"#).as_deref(), Some(closing.as_str()));
            assert_eq!(dispatch(handle, r#"{"type":"unknown"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(closing.as_str()));
            // Close events still clear their open target.
            let closed_rename = dispatch(handle, r#"{"type":"closeRename"}"#).unwrap();
            assert!(closed_rename.contains(r#""renameTargetId":null"#));
            assert_eq!(
                dispatch(handle, r#"{"type":"reset"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let _ = dispatch(handle, r#"{"type":"openCreate"}"#);
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn seed_and_restore_normalize_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(r#"{"checked":["b","a","b"," "],"closing":true,"future":1}"#));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"checked":["b","a"],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":true}"#)
            );
            assert_eq!(
                dispatch(handle, r#"{"type":"toggle","id":"c"}"#).as_deref(),
                Some(r#"{"checked":["b","a"],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":true}"#)
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteFoldersSheetNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    favorite_folders_sheet::guarded(0, || {
        let restore = string(&env, &restore_json);
        favorite_folders_sheet::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteFoldersSheetFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = favorite_folders_sheet::guarded(false, || favorite_folders_sheet::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteFoldersSheetDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    favorite_folders_sheet::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = favorite_folders_sheet::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_favoriteFoldersSheetSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    favorite_folders_sheet::guarded(null_mut(), || {
        let Some(snapshot) = favorite_folders_sheet::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_viewer {
    use chat_ui::ChatViewerState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatViewerState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatViewerState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatViewerState::restore(json).unwrap_or_default(),
            None => ChatViewerState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"viewer":null,"cropIndex":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"reset"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"reset"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_viewer_and_crop_round_trip_and_finally_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let message = dispatch(handle, r#"{"type":"openMessage","messageId":"m1","imageOrdinal":1}"#).unwrap();
            assert_eq!(
                message,
                r#"{"viewer":{"source":"message","messageId":"m1","imageOrdinal":1,"imageIndex":null,"allowCrop":false},"cropIndex":null}"#
            );
            let pending = dispatch(handle, r#"{"type":"openPending","imageIndex":2,"allowCrop":true}"#).unwrap();
            assert_eq!(
                pending,
                r#"{"viewer":{"source":"pending","messageId":null,"imageOrdinal":null,"imageIndex":2,"allowCrop":true},"cropIndex":null}"#
            );
            let cropping = dispatch(handle, r#"{"type":"beginCrop"}"#).unwrap();
            assert_eq!(cropping, r#"{"viewer":null,"cropIndex":2}"#);

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"openMessage","messageId":"m1"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(cropping.as_str()));
            let finished = dispatch(handle, r#"{"type":"finishCrop"}"#).unwrap();
            assert_eq!(finished, DEFAULT_JSON);
            let _ = dispatch(handle, r#"{"type":"openMessage","messageId":"m2","imageOrdinal":0,"future":1}"#);
            let dismissed = dispatch(handle, r#"{"type":"dismissViewer"}"#).unwrap();
            assert_eq!(dismissed, DEFAULT_JSON);
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(
                r#"{"viewer":{"source":"message","messageId":"  ","imageOrdinal":0},"cropIndex":3,"future":1}"#,
            ));
            assert_eq!(snapshot(handle).as_deref(), Some(r#"{"viewer":null,"cropIndex":3}"#));
            let finished = dispatch(handle, r#"{"type":"finishCrop"}"#).unwrap();
            assert_eq!(finished, DEFAULT_JSON);
            let pending = dispatch(handle, r#"{"type":"openPending","imageIndex":1,"allowCrop":true}"#).unwrap();
            assert!(pending.contains(r#""source":"pending""#));
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatViewerNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_viewer::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_viewer::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatViewerFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_viewer::guarded(false, || chat_viewer::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatViewerDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_viewer::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_viewer::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatViewerSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_viewer::guarded(null_mut(), || {
        let Some(snapshot) = chat_viewer::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod conversation_transition {
    use chat_ui::ConversationTransitionState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ConversationTransitionState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ConversationTransitionState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ConversationTransitionState::restore(json).unwrap_or_default(),
            None => ConversationTransitionState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"switching":false,"loading":false,"showLoading":false,"previousConversationId":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"reset"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"reset"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_switch_spinner_finish_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            // First conversation: previous was null -> switching only.
            let first = dispatch(handle, r#"{"type":"beginConversationChange","conversationId":"c1"}"#).unwrap();
            assert_eq!(
                first,
                r#"{"switching":true,"loading":false,"showLoading":false,"previousConversationId":"c1"}"#
            );
            let _ = dispatch(handle, r#"{"type":"finishConversationChange"}"#);

            // Switch to another conversation: loading eligible + delayed spinner.
            let switching = dispatch(handle, r#"{"type":"beginConversationChange","conversationId":"c2"}"#).unwrap();
            assert_eq!(
                switching,
                r#"{"switching":true,"loading":true,"showLoading":false,"previousConversationId":"c2"}"#
            );
            let spinner = dispatch(handle, r#"{"type":"showSpinner"}"#).unwrap();
            assert!(spinner.contains(r#""showLoading":true"#));
            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"unknown"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(spinner.as_str()));
            let finished = dispatch(handle, r#"{"type":"finishConversationChange","future":1}"#).unwrap();
            assert_eq!(
                finished,
                r#"{"switching":false,"loading":false,"showLoading":false,"previousConversationId":"c2"}"#
            );
            assert_eq!(
                dispatch(handle, r#"{"type":"reset"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let _ = dispatch(handle, r#"{"type":"beginConversationChange","conversationId":"c3"}"#);
            assert_eq!(
                dispatch(handle, r#"{"type":"close"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            let invalid = create(Some("[]"));
            assert_eq!(snapshot(invalid).as_deref(), Some(DEFAULT_JSON));
            assert!(free(invalid));

            let handle = create(Some(
                r#"{"switching":false,"loading":true,"showLoading":true,"previousConversationId":"  ","future":1}"#,
            ));
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            let first = dispatch(handle, r#"{"type":"beginConversationChange","conversationId":"c1"}"#).unwrap();
            assert!(first.contains(r#""switching":true"#));
            assert!(first.contains(r#""loading":false"#));
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_conversationTransitionNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    conversation_transition::guarded(0, || {
        let restore = string(&env, &restore_json);
        conversation_transition::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_conversationTransitionFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = conversation_transition::guarded(false, || conversation_transition::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_conversationTransitionDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    conversation_transition::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = conversation_transition::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_conversationTransitionSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    conversation_transition::guarded(null_mut(), || {
        let Some(snapshot) = conversation_transition::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod settings_dialogs {
    use chat_ui::SettingsDialogsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SettingsDialogsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SettingsDialogsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SettingsDialogsState::restore(json).unwrap_or_default(),
            None => SettingsDialogsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"dialog":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"dismiss"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"dismiss"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_open_profile_preset_share_and_dismiss() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let opened = dispatch(
                handle,
                r#"{"type":"open","dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}"#,
            )
            .unwrap();
            assert_eq!(
                opened,
                r#"{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}"#
            );
            assert_eq!(snapshot(handle).as_deref(), Some(opened.as_str()));

            let capability = dispatch(
                handle,
                r#"{"type":"open","dialog":{"kind":"modelCapability","field":"VISION"}}"#,
            )
            .unwrap();
            assert_eq!(
                capability,
                r#"{"dialog":{"kind":"modelCapability","field":"VISION"}}"#
            );

            let preview = dispatch(
                handle,
                r#"{"type":"open","dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/share.json"}}"#,
            )
            .unwrap();
            assert_eq!(
                preview,
                r#"{"dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/share.json"}}"#
            );

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"open","dialog":{"kind":"nowhere"}}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(preview.as_str()));

            // Invalid open (blank required id) clears the previous target.
            let dropped = dispatch(
                handle,
                r#"{"type":"open","dialog":{"kind":"deletePreset","presetId":"   "}}"#,
            )
            .unwrap();
            assert_eq!(dropped, DEFAULT_JSON);
            assert_eq!(dispatch(handle, r#"{"type":"dismiss"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"dismiss"}"#), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            for bad in ["", "  ", "[]", "not json", r#"{"dialog":{"kind":"nowhere"}}"#] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"dialog":{"kind":"apiProfileName","profileId":"   ","copyCurrent":true},"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":true}}"#)
            );
            let dropped = dispatch(
                handle,
                r#"{"type":"open","dialog":{"kind":"deleteApiProfile","profileId":""}}"#,
            )
            .unwrap();
            assert_eq!(dropped, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsDialogsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    settings_dialogs::guarded(0, || {
        let restore = string(&env, &restore_json);
        settings_dialogs::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsDialogsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = settings_dialogs::guarded(false, || settings_dialogs::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsDialogsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    settings_dialogs::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = settings_dialogs::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsDialogsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    settings_dialogs::guarded(null_mut(), || {
        let Some(snapshot) = settings_dialogs::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod page_layers {
    use chat_ui::PageLayersState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<PageLayersState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<PageLayersState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => PageLayersState::restore(json).unwrap_or_default(),
            None => PageLayersState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str =
            r#"{"overlayShowing":false,"overlayIsFavorites":false,"settingsMounted":false,"favoritesMounted":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"closeOverlay"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"closeOverlay"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_initialize_open_close_warm_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let initialized = dispatch(handle, r#"{"type":"initialize","route":"api_settings"}"#).unwrap();
            assert_eq!(
                initialized,
                r#"{"overlayShowing":true,"overlayIsFavorites":false,"settingsMounted":true,"favoritesMounted":false}"#
            );
            let favorites = dispatch(handle, r#"{"type":"openOverlay","route":"favorites"}"#).unwrap();
            assert_eq!(
                favorites,
                r#"{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":true,"favoritesMounted":true}"#
            );
            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"openOverlay","route":"nowhere"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(favorites.as_str()));

            let closed = dispatch(handle, r#"{"type":"closeOverlay","future":1}"#).unwrap();
            assert_eq!(
                closed,
                r#"{"overlayShowing":false,"overlayIsFavorites":true,"settingsMounted":true,"favoritesMounted":true}"#
            );
            assert_eq!(
                dispatch(handle, r#"{"type":"reset"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let warmed = dispatch(handle, r#"{"type":"warmSettings"}"#).unwrap();
            assert!(warmed.contains(r#""settingsMounted":true"#));
            assert!(!warmed.contains(r#""favoritesMounted":true"#));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"closeOverlay"}"#), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            for bad in ["", "  ", "[]", "not json", r#"{"overlayShowing":"yes"}"#] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":false,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"overlayShowing":true,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":true}"#)
            );
            let hidden = dispatch(handle, r#"{"type":"closeOverlay"}"#).unwrap();
            assert_eq!(
                hidden,
                r#"{"overlayShowing":false,"overlayIsFavorites":true,"settingsMounted":false,"favoritesMounted":true}"#
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pageLayersNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    page_layers::guarded(0, || {
        let restore = string(&env, &restore_json);
        page_layers::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pageLayersFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = page_layers::guarded(false, || page_layers::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pageLayersDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    page_layers::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = page_layers::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_pageLayersSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    page_layers::guarded(null_mut(), || {
        let Some(snapshot) = page_layers::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod sync_settings {
    use chat_ui::SyncSettingsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SyncSettingsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SyncSettingsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SyncSettingsState::restore(json).unwrap_or_default(),
            None => SyncSettingsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"editing":null,"confirmClear":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"closeField"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"closeField"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_edit_field_confirm_clear_close_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let editing = dispatch(handle, r#"{"type":"editField","field":"username"}"#).unwrap();
            assert_eq!(editing, r#"{"editing":"username","confirmClear":false}"#);
            assert_eq!(snapshot(handle).as_deref(), Some(editing.as_str()));
            let confirm = dispatch(handle, r#"{"type":"requestClear"}"#).unwrap();
            assert_eq!(confirm, r#"{"editing":null,"confirmClear":true}"#);
            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"editField","field":"token"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(confirm.as_str()));
            let dismissed = dispatch(handle, r#"{"type":"dismissClear","future":1}"#).unwrap();
            assert_eq!(dismissed, DEFAULT_JSON);

            let password = dispatch(handle, r#"{"type":"editField","field":"password"}"#).unwrap();
            assert_eq!(password, r#"{"editing":"password","confirmClear":false}"#);
            let closed = dispatch(handle, r#"{"type":"closeField"}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"closeField"}"#), None);
        }

        #[test]
        fn restore_normalizes_conflicts_and_bad_restore_falls_back() {
            for bad in ["", "  ", "[]", "not json", r#"{"editing":"token"}"#, r#"{"confirmClear":1}"#] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"editing":"server","confirmClear":true,"future":1}"#,
            ));
            assert_eq!(snapshot(handle).as_deref(), Some(r#"{"editing":null,"confirmClear":true}"#));
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_syncSettingsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    sync_settings::guarded(0, || {
        let restore = string(&env, &restore_json);
        sync_settings::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_syncSettingsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = sync_settings::guarded(false, || sync_settings::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_syncSettingsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    sync_settings::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = sync_settings::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_syncSettingsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    sync_settings::guarded(null_mut(), || {
        let Some(snapshot) = sync_settings::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_syncPlan(
    env: JNIEnv,
    _: JObject,
    request_json: JString,
) -> jstring {
    let request_json = string(&env, &request_json).unwrap_or_default();
    match chat_ui::sync_plan::plan(&request_json) {
        Some(json) => output(&env, &json),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_davShardFileName(
    env: JNIEnv,
    _: JObject,
    conversation_id: JString,
) -> jstring {
    let conversation_id = string(&env, &conversation_id).unwrap_or_default();
    output(
        &env,
        &chat_ui::sync_plan::dav_shard_file_name(&conversation_id),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_davParseMultistatus(
    env: JNIEnv,
    _: JObject,
    xml: JString,
    base_path: JString,
) -> jstring {
    let xml = string(&env, &xml).unwrap_or_default();
    let base_path = string(&env, &base_path).unwrap_or_default();
    match chat_ui::webdav_rules::parse_multistatus(&xml, &base_path) {
        Some(entries) => output(&env, &entries),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_davRelativePath(
    env: JNIEnv,
    _: JObject,
    href: JString,
    base_path: JString,
) -> jstring {
    let href = string(&env, &href).unwrap_or_default();
    let base_path = string(&env, &base_path).unwrap_or_default();
    match chat_ui::webdav_rules::relative_dav_path(&href, &base_path) {
        Some(path) => output(&env, &path),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_davNormalizePath(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let raw = string(&env, &raw).unwrap_or_default();
    output(&env, &chat_ui::webdav_rules::normalize_dav_path(&raw))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_davJoinPath(
    env: JNIEnv,
    _: JObject,
    segments_json: JString,
) -> jstring {
    let segments_json = string(&env, &segments_json).unwrap_or_default();
    let joined = chat_ui::webdav_rules::decode_join_segments(&segments_json).unwrap_or_default();
    output(&env, &joined)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_davNormalizeEtag(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jstring {
    let raw = string(&env, &raw).unwrap_or_default();
    match chat_ui::webdav_rules::normalize_dav_etag(Some(&raw)) {
        Some(etag) => output(&env, &etag),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_davParseHttpDate(
    env: JNIEnv,
    _: JObject,
    raw: JString,
) -> jlong {
    let raw = string(&env, &raw).unwrap_or_default();
    chat_ui::webdav_rules::parse_http_date_millis(&raw).unwrap_or(i64::MIN)
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatboxIndexResources(
    env: JNIEnv,
    _: JObject,
    manifest_json: JString,
) -> jstring {
    let manifest_json = string(&env, &manifest_json).unwrap_or_default();
    output(
        &env,
        &chat_ui::chatbox_backup::index_resources(&manifest_json),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatboxImageKeys(
    env: JNIEnv,
    _: JObject,
    session_json: JString,
) -> jstring {
    let session_json = string(&env, &session_json).unwrap_or_default();
    output(&env, &chat_ui::chatbox_backup::image_keys(&session_json))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatboxParseCopilots(
    env: JNIEnv,
    _: JObject,
    manifest_json: JString,
    now: jlong,
) -> jstring {
    let manifest_json = string(&env, &manifest_json).unwrap_or_default();
    output(
        &env,
        &chat_ui::chatbox_backup::parse_copilots(&manifest_json, now),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatboxParseSession(
    env: JNIEnv,
    _: JObject,
    session_json: JString,
    now: jlong,
) -> jstring {
    let session_json = string(&env, &session_json).unwrap_or_default();
    match chat_ui::chatbox_backup::parse_session(&session_json, now) {
        Some(plan) => output(&env, &plan),
        None => null_mut(),
    }
}

mod settings_overlays {
    use chat_ui::SettingsOverlaysState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SettingsOverlaysState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SettingsOverlaysState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SettingsOverlaysState::restore(json).unwrap_or_default(),
            None => SettingsOverlaysState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"themeEditorOpen":false,"iconRestartOpen":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"openThemeEditor"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"openThemeEditor"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_open_switch_close_reset_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let editor = dispatch(handle, r#"{"type":"openThemeEditor"}"#).unwrap();
            assert_eq!(editor, r#"{"themeEditorOpen":true,"iconRestartOpen":false}"#);
            assert_eq!(snapshot(handle).as_deref(), Some(editor.as_str()));
            let restart = dispatch(handle, r#"{"type":"openIconRestart"}"#).unwrap();
            assert_eq!(restart, r#"{"themeEditorOpen":false,"iconRestartOpen":true}"#);

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"unknown"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(restart.as_str()));

            let closed = dispatch(handle, r#"{"type":"closeIconRestart","future":1}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            let reopened = dispatch(handle, r#"{"type":"openThemeEditor","future":1}"#).unwrap();
            assert!(reopened.contains(r#""themeEditorOpen":true"#));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"openIconRestart"}"#), None);
        }

        #[test]
        fn restore_normalizes_conflicts_and_bad_restore_falls_back() {
            for bad in ["", "  ", "[]", "not json", r#"{"themeEditorOpen":"yes"}"#] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"themeEditorOpen":true,"iconRestartOpen":true,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"themeEditorOpen":true,"iconRestartOpen":false}"#)
            );
            let closed = dispatch(handle, r#"{"type":"closeThemeEditor"}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsOverlaysNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    settings_overlays::guarded(0, || {
        let restore = string(&env, &restore_json);
        settings_overlays::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsOverlaysFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = settings_overlays::guarded(false, || settings_overlays::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsOverlaysDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    settings_overlays::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = settings_overlays::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsOverlaysSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    settings_overlays::guarded(null_mut(), || {
        let Some(snapshot) = settings_overlays::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod settings_api_state {
    use chat_ui::SettingsApiState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SettingsApiState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SettingsApiState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SettingsApiState::restore(json).unwrap_or_default(),
            None => SettingsApiState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str =
            r#"{"testing":false,"testResult":null,"profileError":null,"savingService":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"beginTest"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"beginTest"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_test_success_failure_saving_clear_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let testing = dispatch(handle, r#"{"type":"beginTest"}"#).unwrap();
            assert_eq!(
                testing,
                r#"{"testing":true,"testResult":null,"profileError":null,"savingService":false}"#
            );
            let finished = dispatch(
                handle,
                r#"{"type":"finishTest","result":"Connected · 3 models","error":null}"#,
            )
            .unwrap();
            assert_eq!(
                finished,
                r#"{"testing":false,"testResult":"Connected · 3 models","profileError":null,"savingService":false}"#
            );
            assert_eq!(snapshot(handle).as_deref(), Some(finished.as_str()));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"failProfile"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(finished.as_str()));

            // Failure path: begin clears result, error sets profileError, testing false.
            let _ = dispatch(handle, r#"{"type":"beginTest"}"#);
            let failed = dispatch(handle, r#"{"type":"finishTest","error":"HTTP 401"}"#).unwrap();
            assert_eq!(
                failed,
                r#"{"testing":false,"testResult":null,"profileError":"HTTP 401","savingService":false}"#
            );
            // Saving flag independent; clearFeedback clears messages only.
            let saving = dispatch(handle, r#"{"type":"setSaving","value":true}"#).unwrap();
            assert!(saving.contains(r#""savingService":true"#));
            assert!(saving.contains(r#""profileError":"HTTP 401""#));
            let cleared = dispatch(handle, r#"{"type":"clearFeedback"}"#).unwrap();
            assert_eq!(
                cleared,
                r#"{"testing":false,"testResult":null,"profileError":null,"savingService":true}"#
            );
            let stopped = dispatch(handle, r#"{"type":"setSaving","value":false}"#).unwrap();
            assert_eq!(stopped, DEFAULT_JSON);

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"beginTest"}"#), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            for bad in ["", "  ", "[]", "not json", r#"{"testing":"yes"}"#, r#"{"testResult":7}"#] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"testing":true,"testResult":"  ","profileError":"boom","savingService":true,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"testing":true,"testResult":null,"profileError":"boom","savingService":true}"#)
            );
            let finished = dispatch(handle, r#"{"type":"finishTest","result":"ok"}"#).unwrap();
            assert_eq!(
                finished,
                r#"{"testing":false,"testResult":"ok","profileError":"boom","savingService":true}"#
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsApiStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    settings_api_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        settings_api_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsApiStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = settings_api_state::guarded(false, || settings_api_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsApiStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    settings_api_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = settings_api_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsApiStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    settings_api_state::guarded(null_mut(), || {
        let Some(snapshot) = settings_api_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod loading_words_sheet {
    use chat_ui::LoadingWordsSheetState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<LoadingWordsSheetState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<LoadingWordsSheetState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => LoadingWordsSheetState::restore(json).unwrap_or_default(),
            None => LoadingWordsSheetState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"editingWord":null,"deletingWord":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"closeEdit"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"closeEdit"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_edit_add_switch_delete_close_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let add = dispatch(handle, r#"{"type":"editWord","word":""}"#).unwrap();
            assert_eq!(add, r#"{"editingWord":"","deletingWord":null}"#);
            assert_eq!(snapshot(handle).as_deref(), Some(add.as_str()));
            let edit = dispatch(handle, r#"{"type":"editWord","word":"Loading"}"#).unwrap();
            assert_eq!(edit, r#"{"editingWord":"Loading","deletingWord":null}"#);
            let deleting = dispatch(handle, r#"{"type":"deleteWord","word":"Thinking"}"#).unwrap();
            assert_eq!(deleting, r#"{"editingWord":null,"deletingWord":"Thinking"}"#);

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"editWord","word":7}"#), None);
            assert_eq!(dispatch(handle, r#"{"type":"deleteWord"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(deleting.as_str()));

            let closed = dispatch(handle, r#"{"type":"closeDelete","future":1}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            let reopened = dispatch(handle, r#"{"type":"editWord","word":""}"#).unwrap();
            assert!(reopened.contains(r#""editingWord":"""#));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"editWord","word":"x"}"#), None);
        }

        #[test]
        fn restore_normalizes_conflicts_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"editingWord":7}"#,
                r#"{"deletingWord":false}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"editingWord":"Loading","deletingWord":"Thinking","future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"editingWord":"Loading","deletingWord":null}"#)
            );
            let closed = dispatch(handle, r#"{"type":"closeEdit"}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            assert!(free(handle));

            let add = create(Some(r#"{"editingWord":"  ","deletingWord":null}"#));
            assert_eq!(
                snapshot(add).as_deref(),
                Some(r#"{"editingWord":"","deletingWord":null}"#)
            );
            assert!(free(add));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_loadingWordsSheetNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    loading_words_sheet::guarded(0, || {
        let restore = string(&env, &restore_json);
        loading_words_sheet::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_loadingWordsSheetFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = loading_words_sheet::guarded(false, || loading_words_sheet::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_loadingWordsSheetDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    loading_words_sheet::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = loading_words_sheet::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_loadingWordsSheetSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    loading_words_sheet::guarded(null_mut(), || {
        let Some(snapshot) = loading_words_sheet::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod onboarding_feedback {
    use chat_ui::OnboardingFeedbackState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<OnboardingFeedbackState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<OnboardingFeedbackState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => OnboardingFeedbackState::restore(json).unwrap_or_default(),
            None => OnboardingFeedbackState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"busy":false,"error":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"begin"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"begin"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_begin_finish_fail_cancel_reset_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let busy = dispatch(handle, r#"{"type":"begin"}"#).unwrap();
            assert_eq!(busy, r#"{"busy":true,"error":null}"#);
            let rejected = dispatch(handle, r#"{"type":"finish","error":"Key rejected"}"#).unwrap();
            assert_eq!(rejected, r#"{"busy":false,"error":"Key rejected"}"#);
            assert_eq!(snapshot(handle).as_deref(), Some(rejected.as_str()));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"failLocal"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(rejected.as_str()));

            let retry = dispatch(handle, r#"{"type":"begin"}"#).unwrap();
            assert_eq!(retry, r#"{"busy":true,"error":null}"#);
            let local = dispatch(handle, r#"{"type":"failLocal","message":"bad format"}"#).unwrap();
            assert_eq!(local, r#"{"busy":true,"error":"bad format"}"#);
            let cancelled = dispatch(handle, r#"{"type":"cancel"}"#).unwrap();
            assert_eq!(cancelled, r#"{"busy":false,"error":"bad format"}"#);
            let cleared = dispatch(handle, r#"{"type":"clearError"}"#).unwrap();
            assert_eq!(cleared, DEFAULT_JSON);

            let _ = dispatch(handle, r#"{"type":"begin"}"#);
            let ok = dispatch(handle, r#"{"type":"finish","error":null,"future":1}"#).unwrap();
            assert_eq!(ok, DEFAULT_JSON);

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"begin"}"#), None);
        }

        #[test]
        fn restore_cleans_and_bad_restore_falls_back() {
            for bad in ["", "  ", "[]", "not json", r#"{"busy":"yes"}"#, r#"{"error":7}"#] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(r#"{"busy":true,"error":"   ","future":1}"#));
            assert_eq!(snapshot(handle).as_deref(), Some(r#"{"busy":true,"error":null}"#));
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingFeedbackNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    onboarding_feedback::guarded(0, || {
        let restore = string(&env, &restore_json);
        onboarding_feedback::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingFeedbackFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = onboarding_feedback::guarded(false, || onboarding_feedback::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingFeedbackDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    onboarding_feedback::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = onboarding_feedback::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_onboardingFeedbackSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    onboarding_feedback::guarded(null_mut(), || {
        let Some(snapshot) = onboarding_feedback::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod settings_backup_state {
    use chat_ui::SettingsBackupState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SettingsBackupState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SettingsBackupState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SettingsBackupState::restore(json).unwrap_or_default(),
            None => SettingsBackupState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str =
            r#"{"message":null,"importReading":false,"archiveSaving":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"beginImport"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"beginImport"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_import_export_messages_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let reading = dispatch(handle, r#"{"type":"beginImport"}"#).unwrap();
            assert_eq!(
                reading,
                r#"{"message":null,"importReading":true,"archiveSaving":false}"#
            );
            let failed = dispatch(
                handle,
                r#"{"type":"finishImport","error":"Import failed: bad zip"}"#,
            )
            .unwrap();
            assert_eq!(
                failed,
                r#"{"message":"Import failed: bad zip","importReading":false,"archiveSaving":false}"#
            );
            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"setMessage"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(failed.as_str()));

            let prepared = dispatch(handle, r#"{"type":"beginExportPrepare"}"#).unwrap();
            assert_eq!(prepared, DEFAULT_JSON);
            let saving = dispatch(handle, r#"{"type":"startArchiveSave"}"#).unwrap();
            assert_eq!(
                saving,
                r#"{"message":null,"importReading":false,"archiveSaving":true}"#
            );
            let success = dispatch(handle, r#"{"type":"setMessage","message":"Export complete"}"#).unwrap();
            assert!(success.contains(r#""archiveSaving":true"#));
            let done = dispatch(handle, r#"{"type":"finishArchiveSave"}"#).unwrap();
            assert_eq!(
                done,
                r#"{"message":"Export complete","importReading":false,"archiveSaving":false}"#
            );
            assert_eq!(dispatch(handle, r#"{"type":"clearMessage","future":1}"#).as_deref(), Some(DEFAULT_JSON));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"beginImport"}"#), None);
        }

        #[test]
        fn restore_normalizes_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"message":7}"#,
                r#"{"importReading":"yes"}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"message":"  ","importReading":true,"archiveSaving":true,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"message":null,"importReading":true,"archiveSaving":true}"#)
            );
            let finished = dispatch(handle, r#"{"type":"finishArchiveSave"}"#).unwrap();
            assert_eq!(
                finished,
                r#"{"message":null,"importReading":true,"archiveSaving":false}"#
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsBackupStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    settings_backup_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        settings_backup_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsBackupStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = settings_backup_state::guarded(false, || settings_backup_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsBackupStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    settings_backup_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = settings_backup_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsBackupStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    settings_backup_state::guarded(null_mut(), || {
        let Some(snapshot) = settings_backup_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod chat_transients {
    use chat_ui::ChatTransientsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ChatTransientsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ChatTransientsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ChatTransientsState::restore(json).unwrap_or_default(),
            None => ChatTransientsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str =
            r#"{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"openWallpaperEditor"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"openWallpaperEditor"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_pick_owner_hint_wallpaper_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let picking = dispatch(handle, r#"{"type":"beginReferencePick","owner":"conv-1"}"#).unwrap();
            assert_eq!(
                picking,
                r#"{"referencePickerOwner":"conv-1","exportHint":null,"wallpaperEditorOpen":false}"#
            );
            let done = dispatch(handle, r#"{"type":"finishReferencePick","future":1}"#).unwrap();
            assert_eq!(done, DEFAULT_JSON);
            let hinted = dispatch(handle, r#"{"type":"showExportHint","message":"Export complete"}"#).unwrap();
            assert_eq!(
                hinted,
                r#"{"referencePickerOwner":null,"exportHint":"Export complete","wallpaperEditorOpen":false}"#
            );
            let opened = dispatch(handle, r#"{"type":"openWallpaperEditor"}"#).unwrap();
            assert!(opened.contains(r#""wallpaperEditorOpen":true"#));
            assert!(opened.contains(r#""exportHint":"Export complete""#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"showExportHint"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(opened.as_str()));

            let closed = dispatch(handle, r#"{"type":"closeWallpaperEditor"}"#).unwrap();
            assert!(!closed.contains(r#""wallpaperEditorOpen":true"#));
            assert!(closed.contains(r#""exportHint":"Export complete""#));
            let cleared = dispatch(handle, r#"{"type":"clearExportHint"}"#).unwrap();
            assert_eq!(cleared, DEFAULT_JSON);
            let _ = dispatch(handle, r#"{"type":"beginReferencePick","owner":"c2"}"#);
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"openWallpaperEditor"}"#), None);
        }

        #[test]
        fn restore_cleans_blanks_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"referencePickerOwner":7}"#,
                r#"{"wallpaperEditorOpen":"yes"}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"referencePickerOwner":"  ","exportHint":"  ","wallpaperEditorOpen":true,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"referencePickerOwner":null,"exportHint":null,"wallpaperEditorOpen":true}"#)
            );
            let closed = dispatch(handle, r#"{"type":"closeWallpaperEditor"}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    chat_transients::guarded(0, || {
        let restore = string(&env, &restore_json);
        chat_transients::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = chat_transients::guarded(false, || chat_transients::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    chat_transients::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = chat_transients::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_chatTransientsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    chat_transients::guarded(null_mut(), || {
        let Some(snapshot) = chat_transients::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod message_share_tools {
    use chat_ui::MessageShareToolsState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<MessageShareToolsState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<MessageShareToolsState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => MessageShareToolsState::restore(json).unwrap_or_default(),
            None => MessageShareToolsState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"busy":false,"hint":null,"preview":false,"generatedWallpaper":false,"imageMode":"long","hideBranding":false,"personalizedChoice":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"beginExport"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"beginExport"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_export_preview_options_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let busy = dispatch(handle, r#"{"type":"beginExport"}"#).unwrap();
            assert!(busy.contains(r#""busy":true"#));
            let saved = dispatch(handle, r#"{"type":"setHint","message":"Saved"}"#).unwrap();
            assert!(saved.contains(r#""hint":"Saved""#));
            let done = dispatch(handle, r#"{"type":"finishExport"}"#).unwrap();
            assert!(done.contains(r#""busy":false"#) && done.contains(r#""hint":"Saved""#));
            let preview = dispatch(
                handle,
                r#"{"type":"showPreview","generatedWallpaper":true}"#,
            )
            .unwrap();
            assert!(preview.contains(r#""preview":true"#) && preview.contains(r#""generatedWallpaper":true"#));
            let pages = dispatch(handle, r#"{"type":"setImageMode","mode":"pages"}"#).unwrap();
            assert!(pages.contains(r#""imageMode":"pages""#));
            let branded = dispatch(handle, r#"{"type":"setHideBranding","value":true}"#).unwrap();
            assert!(branded.contains(r#""hideBranding":true"#));
            let choice = dispatch(handle, r#"{"type":"setPersonalizedChoice","value":false}"#).unwrap();
            assert!(choice.contains(r#""personalizedChoice":false"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"setImageMode","mode":"grid"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(choice.as_str()));

            let closed = dispatch(handle, r#"{"type":"closePreview","future":1}"#).unwrap();
            assert!(closed.contains(r#""preview":false"#) && closed.contains(r#""generatedWallpaper":true"#));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"beginExport"}"#), None);
        }

        #[test]
        fn restore_cleans_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"busy":"yes"}"#,
                r#"{"imageMode":"grid"}"#,
                r#"{"personalizedChoice":"yes"}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"busy":true,"hint":"  ","preview":true,"generatedWallpaper":true,"imageMode":"pages","hideBranding":true,"personalizedChoice":true,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"busy":true,"hint":null,"preview":true,"generatedWallpaper":true,"imageMode":"pages","hideBranding":true,"personalizedChoice":true}"#)
            );
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageShareToolsNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    message_share_tools::guarded(0, || {
        let restore = string(&env, &restore_json);
        message_share_tools::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageShareToolsFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = message_share_tools::guarded(false, || message_share_tools::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageShareToolsDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    message_share_tools::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = message_share_tools::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_messageShareToolsSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    message_share_tools::guarded(null_mut(), || {
        let Some(snapshot) = message_share_tools::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod service_form_state {
    use chat_ui::ServiceFormState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ServiceFormState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ServiceFormState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ServiceFormState::restore(json).unwrap_or_default(),
            None => ServiceFormState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"beginTest"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"beginTest"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_test_model_key_back_error_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let testing = dispatch(handle, r#"{"type":"beginTest"}"#).unwrap();
            assert!(testing.contains(r#""testing":true"#));
            let ok = dispatch(
                handle,
                r#"{"type":"finishTest","status":{"message":"Connected · 3 models","failed":false}}"#,
            )
            .unwrap();
            assert!(
                ok.contains(r#""testStatus":{"message":"Connected · 3 models","failed":false}"#)
                    && ok.contains(r#""testing":false"#)
            );
            let picking = dispatch(handle, r#"{"type":"openModelPicker"}"#).unwrap();
            assert!(picking.contains(r#""pickingModel":true"#));
            let manual = dispatch(handle, r#"{"type":"openManualModel"}"#).unwrap();
            assert!(
                manual.contains(r#""editingModel":true"#)
                    && manual.contains(r#""pickingModel":false"#)
            );
            let back = dispatch(handle, r#"{"type":"closeManualModelToPicker"}"#).unwrap();
            assert!(back.contains(r#""pickingModel":true"#) && back.contains(r#""editingModel":false"#));
            let key = dispatch(handle, r#"{"type":"openKeyEditor"}"#).unwrap();
            assert!(key.contains(r#""editingKey":true"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"failBack"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(key.as_str()));

            let backing = dispatch(handle, r#"{"type":"beginBack"}"#).unwrap();
            assert!(backing.contains(r#""backInProgress":true"#));
            let failed = dispatch(handle, r#"{"type":"failBack","message":"No API key"}"#).unwrap();
            assert!(
                failed.contains(r#""error":"No API key""#)
                    && failed.contains(r#""errorAttempt":1"#)
                    && failed.contains(r#""backInProgress":false"#)
            );
            let _ = dispatch(handle, r#"{"type":"beginBack"}"#);
            let failed_again = dispatch(handle, r#"{"type":"failBack","message":"No API key"}"#).unwrap();
            assert!(failed_again.contains(r#""errorAttempt":2"#));
            let cleared = dispatch(handle, r#"{"type":"clearError"}"#).unwrap();
            assert!(cleared.contains(r#""error":null"#) && cleared.contains(r#""errorAttempt":2"#));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"beginTest"}"#), None);
        }

        #[test]
        fn restore_cleans_conflicts_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"testing":"yes"}"#,
                r#"{"errorAttempt":-1}"#,
                r#"{"testStatus":{"message":"x","failed":"no"}}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"pickingModel":true,"editingModel":true,"editingKey":true,"error":"   ","errorAttempt":3,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":true,"editingKey":false,"error":null,"errorAttempt":3,"backInProgress":false}"#)
            );
            let closed = dispatch(handle, r#"{"type":"finishManualModel"}"#).unwrap();
            assert_eq!(
                closed,
                r#"{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":3,"backInProgress":false}"#
            );
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_serviceFormStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    service_form_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        service_form_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_serviceFormStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = service_form_state::guarded(false, || service_form_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_serviceFormStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    service_form_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = service_form_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_serviceFormStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    service_form_state::guarded(null_mut(), || {
        let Some(snapshot) = service_form_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod theme_editor_state {
    use chat_ui::ThemeEditorState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<ThemeEditorState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<ThemeEditorState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => ThemeEditorState::restore(json).unwrap_or_default(),
            None => ThemeEditorState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"dark":false,"mainTab":"adjust","textPane":"assistant","importSlot":null,"managing":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"setDark","value":true}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"setDark","value":true}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_dark_tabs_import_manager_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let dark = dispatch(handle, r#"{"type":"setDark","value":true}"#).unwrap();
            assert!(dark.contains(r#""dark":true"#));
            let tab = dispatch(handle, r#"{"type":"selectTab","tab":"text"}"#).unwrap();
            assert!(tab.contains(r#""mainTab":"text""#));
            let pane = dispatch(handle, r#"{"type":"selectTextPane","pane":"ui"}"#).unwrap();
            assert!(pane.contains(r#""textPane":"ui""#));
            let slot = dispatch(handle, r#"{"type":"beginFontImport","slot":"assistant"}"#).unwrap();
            assert!(slot.contains(r#""importSlot":"assistant""#));
            let managing = dispatch(handle, r#"{"type":"openFontManager"}"#).unwrap();
            assert!(managing.contains(r#""managing":true"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"selectTab","tab":"grid"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(managing.as_str()));

            let finished = dispatch(handle, r#"{"type":"finishFontImport","future":1}"#).unwrap();
            assert!(finished.contains(r#""importSlot":null"#) && finished.contains(r#""managing":true"#));
            let closed = dispatch(handle, r#"{"type":"closeFontManager"}"#).unwrap();
            assert!(closed.contains(r#""managing":false"#) && closed.contains(r#""mainTab":"text""#));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"openFontManager"}"#), None);
        }

        #[test]
        fn restore_cleans_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"dark":"yes"}"#,
                r#"{"mainTab":"grid"}"#,
                r#"{"textPane":"all"}"#,
                r#"{"importSlot":"chat"}"#,
                r#"{"managing":"yes"}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"dark":true,"mainTab":"effects","textPane":"user","importSlot":"user","managing":true,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"dark":true,"mainTab":"effects","textPane":"user","importSlot":"user","managing":true}"#)
            );
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_themeEditorStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    theme_editor_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        theme_editor_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_themeEditorStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = theme_editor_state::guarded(false, || theme_editor_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_themeEditorStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    theme_editor_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = theme_editor_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_themeEditorStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    theme_editor_state::guarded(null_mut(), || {
        let Some(snapshot) = theme_editor_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod settings_feedback_state {
    use chat_ui::SettingsFeedbackState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<SettingsFeedbackState>>>>> =
        OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<SettingsFeedbackState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => SettingsFeedbackState::restore(json).unwrap_or_default(),
            None => SettingsFeedbackState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str =
            r#"{"loadingWordsError":null,"speechError":null,"deepLinkKey":"root"}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"clearSpeechError"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"clearSpeechError"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_errors_deep_link_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let words = dispatch(handle, r#"{"type":"failLoadingWords","message":"Disk full"}"#).unwrap();
            assert!(words.contains(r#""loadingWordsError":"Disk full""#));
            let speech = dispatch(handle, r#"{"type":"showSpeechError","message":"No TTS engine"}"#).unwrap();
            assert!(speech.contains(r#""speechError":"No TTS engine""#));
            assert!(speech.contains(r#""loadingWordsError":"Disk full""#));
            let link = dispatch(handle, r#"{"type":"rememberDeepLink","key":"image_api"}"#).unwrap();
            assert!(link.contains(r#""deepLinkKey":"image_api""#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"rememberDeepLink","key":"settings"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(link.as_str()));

            let cleared_speech = dispatch(handle, r#"{"type":"clearSpeechError"}"#).unwrap();
            assert!(cleared_speech.contains(r#""speechError":null"#));
            assert!(cleared_speech.contains(r#""loadingWordsError":"Disk full""#));
            assert!(cleared_speech.contains(r#""deepLinkKey":"image_api""#));
            let cleared_words = dispatch(handle, r#"{"type":"clearLoadingWordsError"}"#).unwrap();
            assert!(cleared_words.contains(r#""deepLinkKey":"image_api""#));
            assert_eq!(
                dispatch(handle, r#"{"type":"rememberDeepLink","key":"root"}"#).as_deref(),
                Some(DEFAULT_JSON)
            );
            let _ = dispatch(handle, r#"{"type":"failLoadingWords","message":"boom"}"#);
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"failLoadingWords","message":"late"}"#), None);
        }

        #[test]
        fn restore_cleans_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"loadingWordsError":7}"#,
                r#"{"speechError":false}"#,
                r#"{"deepLinkKey":"settings"}"#,
                r#"{"deepLinkKey":true}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"loadingWordsError":"  ","speechError":"   ","deepLinkKey":"api_profiles","future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"loadingWordsError":null,"speechError":null,"deepLinkKey":"api_profiles"}"#)
            );
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsFeedbackStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    settings_feedback_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        settings_feedback_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsFeedbackStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = settings_feedback_state::guarded(false, || settings_feedback_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsFeedbackStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    settings_feedback_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = settings_feedback_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_settingsFeedbackStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    settings_feedback_state::guarded(null_mut(), || {
        let Some(snapshot) = settings_feedback_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod wallpaper_edit_state {
    use chat_ui::WallpaperEditState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<WallpaperEditState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<WallpaperEditState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => WallpaperEditState::restore(json).unwrap_or_default(),
            None => WallpaperEditState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"removed":false,"saving":false,"imageAction":0}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"pickNewImage"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"pickNewImage"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_pick_remove_save_counter_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let picked = dispatch(handle, r#"{"type":"pickNewImage"}"#).unwrap();
            assert_eq!(picked, r#"{"removed":false,"saving":false,"imageAction":1}"#);
            let removed = dispatch(handle, r#"{"type":"removeImage"}"#).unwrap();
            assert_eq!(removed, r#"{"removed":true,"saving":false,"imageAction":2}"#);
            let saving = dispatch(handle, r#"{"type":"beginSave"}"#).unwrap();
            assert!(saving.contains(r#""saving":true"#) && saving.contains(r#""removed":true"#));
            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"unknown"}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(saving.as_str()));

            let done = dispatch(handle, r#"{"type":"finishSave","future":1}"#).unwrap();
            assert!(done.contains(r#""saving":false"#) && done.contains(r#""imageAction":2"#));
            let replaced = dispatch(handle, r#"{"type":"pickNewImage"}"#).unwrap();
            assert_eq!(replaced, r#"{"removed":false,"saving":false,"imageAction":3}"#);
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"removeImage"}"#), None);
        }

        #[test]
        fn restore_cleans_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"removed":"yes"}"#,
                r#"{"saving":1}"#,
                r#"{"imageAction":-1}"#,
                r#"{"imageAction":"2"}"#,
                r#"{"imageAction":1.5}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(r#"{"removed":true,"saving":true,"imageAction":7,"future":1}"#));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"removed":true,"saving":true,"imageAction":7}"#)
            );
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_wallpaperEditStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    wallpaper_edit_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        wallpaper_edit_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_wallpaperEditStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = wallpaper_edit_state::guarded(false, || wallpaper_edit_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_wallpaperEditStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    wallpaper_edit_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = wallpaper_edit_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_wallpaperEditStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    wallpaper_edit_state::guarded(null_mut(), || {
        let Some(snapshot) = wallpaper_edit_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod input_panel_ui_state {
    use chat_ui::InputPanelUiState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<InputPanelUiState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<InputPanelUiState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => InputPanelUiState::restore(json).unwrap_or_default(),
            None => InputPanelUiState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"legendExpanded":false,"compactionMenuOpen":false,"promptPreviewExpanded":false,"exportMenuOpen":false}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"toggleLegend"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"toggleLegend"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_toggles_menus_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let legend = dispatch(handle, r#"{"type":"toggleLegend"}"#).unwrap();
            assert!(legend.contains(r#""legendExpanded":true"#));
            let preview = dispatch(handle, r#"{"type":"togglePromptPreview"}"#).unwrap();
            assert!(preview.contains(r#""promptPreviewExpanded":true"#) && preview.contains(r#""legendExpanded":true"#));
            let compaction = dispatch(handle, r#"{"type":"setCompactionMenuOpen","value":true}"#).unwrap();
            assert!(compaction.contains(r#""compactionMenuOpen":true"#));
            let export = dispatch(handle, r#"{"type":"setExportMenuOpen","value":true}"#).unwrap();
            assert!(export.contains(r#""exportMenuOpen":true"#));

            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"setLegendExpanded","value":1}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(export.as_str()));

            let compaction_closed = dispatch(handle, r#"{"type":"setCompactionMenuOpen","value":false,"future":1}"#).unwrap();
            assert!(compaction_closed.contains(r#""compactionMenuOpen":false"#));
            assert!(compaction_closed.contains(r#""exportMenuOpen":true"#));
            let legend_closed = dispatch(handle, r#"{"type":"setLegendExpanded","value":false}"#).unwrap();
            assert!(legend_closed.contains(r#""legendExpanded":false"#));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"toggleLegend"}"#), None);
        }

        #[test]
        fn restore_cleans_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"legendExpanded":"yes"}"#,
                r#"{"compactionMenuOpen":1}"#,
                r#"{"promptPreviewExpanded":null}"#,
                r#"{"exportMenuOpen":0}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(
                r#"{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":true,"exportMenuOpen":true,"future":1}"#,
            ));
            assert_eq!(
                snapshot(handle).as_deref(),
                Some(r#"{"legendExpanded":true,"compactionMenuOpen":false,"promptPreviewExpanded":true,"exportMenuOpen":true}"#)
            );
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_inputPanelUiStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    input_panel_ui_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        input_panel_ui_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_inputPanelUiStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = input_panel_ui_state::guarded(false, || input_panel_ui_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_inputPanelUiStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    input_panel_ui_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = input_panel_ui_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_inputPanelUiStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    input_panel_ui_state::guarded(null_mut(), || {
        let Some(snapshot) = input_panel_ui_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

mod row_menu_state {
    use chat_ui::RowMenuState;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicI64, Ordering};
    use std::sync::{Mutex, MutexGuard, OnceLock};

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    static HANDLES: OnceLock<Mutex<HashMap<i64, Box<Mutex<RowMenuState>>>>> = OnceLock::new();

    fn registry() -> MutexGuard<'static, HashMap<i64, Box<Mutex<RowMenuState>>>> {
        HANDLES
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    pub(super) fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)).unwrap_or(fallback)
    }

    pub(super) fn create(restore_json: Option<&str>) -> i64 {
        let state = match restore_json {
            Some(json) => RowMenuState::restore(json).unwrap_or_default(),
            None => RowMenuState::default(),
        };
        let mut handles = registry();
        let mut id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        while id <= 0 || handles.contains_key(&id) {
            if id <= 0 {
                NEXT_HANDLE.store(1, Ordering::Relaxed);
            }
            id = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        }
        handles.insert(id, Box::new(Mutex::new(state)));
        id
    }

    pub(super) fn dispatch(handle: i64, event_json: &str) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let mut state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let next = state.apply_json(event_json).ok()?;
        let snapshot = next.to_json().ok()?;
        *state = next;
        Some(snapshot)
    }

    pub(super) fn snapshot(handle: i64) -> Option<String> {
        if handle == 0 {
            return None;
        }
        let handles = registry();
        let cell = handles.get(&handle)?;
        let state = cell.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        state.to_json().ok()
    }

    pub(super) fn free(handle: i64) -> bool {
        if handle == 0 {
            return false;
        }
        registry().remove(&handle).is_some()
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        const DEFAULT_JSON: &str = r#"{"openTarget":null}"#;

        #[test]
        fn zero_and_unknown_handles_are_rejected_without_panicking() {
            assert!(!free(0));
            assert_eq!(dispatch(0, r#"{"type":"open","target":"favorite:1"}"#), None);
            assert_eq!(snapshot(0), None);
            for bad in [-1, 4_000_000_000, i64::MAX, i64::MIN] {
                assert_eq!(dispatch(bad, r#"{"type":"open","target":"favorite:1"}"#), None);
                assert_eq!(snapshot(bad), None);
                assert!(!free(bad));
            }
        }

        #[test]
        fn lifecycle_open_replace_close_and_free() {
            let handle = create(None);
            assert_ne!(handle, 0);
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));

            let favorite = dispatch(handle, r#"{"type":"open","target":"favorite:1"}"#).unwrap();
            assert_eq!(favorite, r#"{"openTarget":"favorite:1"}"#);
            let folder = dispatch(handle, r#"{"type":"open","target":"folder:f1"}"#).unwrap();
            assert_eq!(folder, r#"{"openTarget":"folder:f1"}"#);
            // Malformed event rejected, state unchanged.
            assert_eq!(dispatch(handle, r#"{"type":"open","target":7}"#), None);
            assert_eq!(snapshot(handle).as_deref(), Some(folder.as_str()));

            let closed = dispatch(handle, r#"{"type":"close","future":1}"#).unwrap();
            assert_eq!(closed, DEFAULT_JSON);
            assert_eq!(dispatch(handle, r#"{"type":"close"}"#).as_deref(), Some(DEFAULT_JSON));
            // Blank target is same as no open menu.
            let _ = dispatch(handle, r#"{"type":"open","target":"folder:f2"}"#);
            assert_eq!(dispatch(handle, r#"{"type":"open","target":"   "}"#).as_deref(), Some(DEFAULT_JSON));
            assert_eq!(dispatch(handle, r#"{"type":"reset"}"#).as_deref(), Some(DEFAULT_JSON));

            assert!(free(handle));
            assert!(!free(handle));
            assert_eq!(snapshot(handle), None);
            assert_eq!(dispatch(handle, r#"{"type":"open","target":"favorite:1"}"#), None);
        }

        #[test]
        fn restore_cleans_and_bad_restore_falls_back() {
            for bad in [
                "",
                "  ",
                "[]",
                "not json",
                r#"{"openTarget":7}"#,
                r#"{"openTarget":false}"#,
                r#"{"openTarget":[]}"#,
            ] {
                let handle = create(Some(bad));
                assert_ne!(handle, 0);
                assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
                assert!(free(handle));
            }

            let handle = create(Some(r#"{"openTarget":"   ","future":1}"#));
            assert_eq!(snapshot(handle).as_deref(), Some(DEFAULT_JSON));
            assert!(free(handle));
            let handle = create(Some(r#"{"openTarget":"history:conv-1","future":1}"#));
            assert_eq!(snapshot(handle).as_deref(), Some(r#"{"openTarget":"history:conv-1"}"#));
            let reset = dispatch(handle, r#"{"type":"reset"}"#).unwrap();
            assert_eq!(reset, DEFAULT_JSON);
            assert!(free(handle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_rowMenuStateNew(
    env: JNIEnv,
    _: JObject,
    restore_json: JString,
) -> jlong {
    row_menu_state::guarded(0, || {
        let restore = string(&env, &restore_json);
        row_menu_state::create(restore.as_deref())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_rowMenuStateFree(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) {
    let _ = row_menu_state::guarded(false, || row_menu_state::free(handle));
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_rowMenuStateDispatch(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    event_json: JString,
) -> jstring {
    row_menu_state::guarded(null_mut(), || {
        let Some(event_json) = string(&env, &event_json) else {
            return null_mut();
        };
        let Some(snapshot) = row_menu_state::dispatch(handle, &event_json) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_rowMenuStateSnapshot(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    row_menu_state::guarded(null_mut(), || {
        let Some(snapshot) = row_menu_state::snapshot(handle) else {
            return null_mut();
        };
        output(&env, &snapshot)
    })
}
