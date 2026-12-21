//! Allocation-free pointer and animation path. The host stores gesture state in
//! a value, never a native pointer. Status in high 32 bits, float in low bits.
use chat_ui::edge_sheet::{EdgeSheet, Gesture};
use chat_ui::outline::{sections, Row};
use jni::objects::{JByteArray, JObject};
use jni::sys::{jboolean, jfloat, jintArray, jlong};
use jni::JNIEnv;
use std::ptr::null_mut;

const INDEX: EdgeSheet = EdgeSheet::MESSAGE_INDEX;

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_indexMove(
    _: JNIEnv,
    _: JObject,
    state: jlong,
    width: jfloat,
    visible: jfloat,
    dx: jfloat,
    slop: jfloat,
) -> jlong {
    let previous = match state >> 32 {
        0 => Gesture::Waiting(f32::from_bits(state as u32)),
        1 => Gesture::Dragging(visible),
        _ => Gesture::Yield,
    };
    match INDEX.moved(previous, width, visible, dx, slop) {
        Gesture::Waiting(acc) => acc.to_bits() as jlong,
        Gesture::Dragging(px) => (1i64 << 32) | px.to_bits() as jlong,
        Gesture::Yield => 2i64 << 32,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_indexOpen(
    _: JNIEnv,
    _: JObject,
    width: jfloat,
    visible: jfloat,
    velocity: jfloat,
) -> jboolean {
    INDEX.should_open(width, visible, velocity) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_indexFrame(
    _: JNIEnv,
    _: JObject,
    start: jfloat,
    open: jboolean,
    width: jfloat,
    seconds: jfloat,
) -> jfloat {
    INDEX.settle(start, open != 0, width, seconds)
}

// One byte per message, once per snapshot. Complement a starred index so row
// zero is representable without an extra flag array. No prompt content crosses JNI.
#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_indexSections(
    env: JNIEnv,
    _: JObject,
    flags: JByteArray,
) -> jintArray {
    let Ok(bytes) = env.convert_byte_array(&flags) else {
        return null_mut();
    };
    let rows = bytes.into_iter().map(|bits| Row {
        heading: bits & 1 != 0,
        hidden: bits & 2 != 0,
        starred: bits & 4 != 0,
    });
    let indices: Vec<i32> = sections(rows)
        .into_iter()
        .map(|section| {
            let index = section.index as i32;
            if section.starred {
                !index
            } else {
                index
            }
        })
        .collect();
    let Ok(out) = env.new_int_array(indices.len() as i32) else {
        return null_mut();
    };
    if !indices.is_empty() && env.set_int_array_region(&out, 0, &indices).is_err() {
        return null_mut();
    }
    out.into_raw()
}
