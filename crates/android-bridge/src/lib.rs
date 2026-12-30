//! JNI only transfers values. No Activity, thread, credential or native handle is retained.
//!
//! FROZEN (2.0.0-r, W2): legacy hand-written JNI bridge.
//! 冻结：不再新增 UI/状态/排版/动效模块，不再新增手写 JNI。
//! 存量导出保持现状、不删不改；新的跨端共享业务 API 只经 UniFFI 绑定暴露。
use jni::objects::{JByteArray, JObject, JString};
use jni::sys::{
    jboolean, jbyte, jfloat, jint, jintArray, jlong, jobjectArray, jstring,
};
use jni::JNIEnv;
use std::ptr::null_mut;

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

/// Stateless share-export derivations (`chat-ui::share_export`): share file
/// name, plain text and Markdown.
///
/// This module is deliberately **not** a state registry: there is no handle,
/// no `NEXT_HANDLE`, no map and nothing retained between calls, so the
/// remaining stateful JNI registries stay unchanged. Every call is a pure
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
    // The UniFFI entry points share this cdylib; anchor them in a retained export.
    anchor_core_ffi_symbols();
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
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiImageExceedsDimensionLimit(
    _: JNIEnv,
    _: JObject,
    width: jint,
    height: jint,
) -> jboolean {
    if chat_runtime::api_image::exceeds_dimension_limit(width, height) { 1 } else { 0 }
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
    output(&env, chat_runtime::api_image::detect(&bytes).name())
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
    output(&env, chat_runtime::api_image::media_type_of(&bytes, &declared))
}

#[no_mangle]
pub extern "system" fn Java_com_simplechat_app_data_NativeCore_apiImageLegalMediaType(
    env: JNIEnv,
    _: JObject,
    mime: JString,
) -> jstring {
    let mime = string(&env, &mime).unwrap_or_default();
    output(&env, chat_runtime::api_image::legal_media_type(&mime))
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

/// P1-2a concurrency contracts for the `ConversationRuntime` UniFFI object.
///
/// Thread usage is confined to the Android host bridge tests: pure-core sources
/// (including `chat-runtime`/`chat-core-ffi`) are forbidden from naming threads
/// by `scripts/check_core_boundaries.py`. The host is the single writer for
/// `push_stream`, while `poll_events` / `cancel_turn` / `finish_turn` may run
/// concurrently.
#[cfg(test)]
mod conversation_runtime_concurrency_tests {
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::{Arc, Barrier};
    use std::thread;

    use chat_core_ffi::conversation_runtime::{
        ConversationRuntime, MessageDelta, MessageStatus, NewMessage, RuntimeEvent,
        RuntimeException, StreamDelta, TurnOutcome, TurnRequest,
    };

    fn text(value: &str) -> StreamDelta {
        StreamDelta::Text {
            text: value.to_string(),
        }
    }

    fn started_runtime() -> Arc<ConversationRuntime> {
        let runtime = ConversationRuntime::new();
        runtime
            .create_conversation("c1".into(), "Chat".into(), 1_000)
            .expect("create conversation");
        runtime
            .begin_turn(TurnRequest {
                turn_id: "t1".into(),
                conversation_id: "c1".into(),
                message_id: "a1".into(),
                user_message: Some(NewMessage {
                    id: "u1".into(),
                    content: "question".into(),
                    reasoning: String::new(),
                }),
                seed: None,
                now_millis: 1_000,
            })
            .expect("begin turn");
        runtime
    }

    #[test]
    fn cancel_returns_while_a_push_thread_is_still_running() {
        let runtime = started_runtime();
        let gate = Arc::new(Barrier::new(2));
        let pusher = {
            let runtime = runtime.clone();
            let gate = gate.clone();
            thread::spawn(move || {
                let mut seq = 1i64;
                for index in 0..5_000u64 {
                    match runtime.push_stream(
                        "t1".into(),
                        seq,
                        1_000 + index as i64,
                        vec![text(&format!("{index},"))],
                    ) {
                        Ok(ack) => {
                            if ack.ignored {
                                return (seq, true);
                            }
                            assert_eq!(ack.accepted, 1);
                            seq = ack.next_seq;
                        }
                        Err(
                            RuntimeException::StaleSequence { .. }
                            | RuntimeException::SequenceGap { .. },
                        ) => return (seq, false),
                        Err(other) => panic!("unexpected push error: {other:?}"),
                    }
                    if index == 0 {
                        gate.wait();
                    }
                }
                (seq, false)
            })
        };
        gate.wait();
        // cancel only flips the phase to Cancelling and returns; it never waits
        // for the push loop or the network. The host would close its socket here.
        runtime.cancel_turn("t1".into()).expect("cancel");
        let summary = runtime
            .finish_turn("t1".into(), TurnOutcome::Cancelled, 99_999)
            .expect("finish cancelled");
        assert_eq!(summary.status, MessageStatus::Stopped);
        let (next_seq, _saw_ignored) = pusher.join().expect("pusher thread");
        assert!(next_seq >= 2, "the first batch was accepted before cancel");
        // Whatever prefix was accepted before cancel is committed; no delta that
        // arrived after cancel (nor after finish) is present.
        assert!(summary.snapshot.content.starts_with("0,"));
        assert_eq!(
            summary.snapshot.content.matches(',').count() as i64,
            next_seq - 1,
            "committed content is exactly the accepted prefix"
        );
        let late = runtime
            .push_stream("t1".into(), next_seq + 100, 100_000, vec![text("late")])
            .expect("late push after finish");
        assert!(late.ignored);
        assert_eq!(late.accepted, 0);
        let window = runtime.messages("c1".into(), 0, 10).expect("messages");
        assert_eq!(
            window.messages.last().expect("assistant message").content,
            summary.snapshot.content
        );
        // A second finish stays idempotent.
        assert_eq!(
            runtime
                .finish_turn("t1".into(), TurnOutcome::Completed, 100_001)
                .expect("second finish"),
            summary
        );
    }

    #[test]
    fn concurrent_duplicate_batches_accept_exactly_one() {
        let runtime = ConversationRuntime::new();
        runtime
            .create_conversation("c1".into(), "Chat".into(), 1_000)
            .expect("create");
        runtime
            .begin_turn(TurnRequest {
                turn_id: "t1".into(),
                conversation_id: "c1".into(),
                message_id: "a1".into(),
                user_message: None,
                seed: None,
                now_millis: 1_000,
            })
            .expect("begin");

        let gate = Arc::new(Barrier::new(3));
        let spawn = |payload: &'static str, gate: Arc<Barrier>, runtime: Arc<ConversationRuntime>| {
            thread::spawn(move || {
                gate.wait();
                runtime.push_stream("t1".into(), 1, 1_050, vec![text(payload)])
            })
        };
        let first = spawn("A", gate.clone(), runtime.clone());
        let second = spawn("B", gate.clone(), runtime.clone());
        gate.wait();
        let results = [first.join().expect("first"), second.join().expect("second")];
        let mut accepted = 0usize;
        let mut stale = 0usize;
        let mut accepted_text = String::new();
        for result in results {
            match result {
                Ok(ack) => {
                    assert!(!ack.ignored);
                    assert_eq!(ack.accepted, 1);
                    assert_eq!(ack.next_seq, 2);
                    accepted += 1;
                }
                Err(RuntimeException::StaleSequence {
                    expected: 2,
                    actual: 1,
                }) => stale += 1,
                Err(other) => panic!("unexpected concurrent push result: {other:?}"),
            }
        }
        assert_eq!(accepted, 1, "exactly one duplicate batch is accepted");
        assert_eq!(stale, 1, "the replay is rejected as stale");
        // Recover which payload won from canonical state.
        let window = runtime.messages("c1".into(), 0, 10).expect("messages");
        accepted_text = window
            .messages
            .last()
            .expect("assistant message")
            .content
            .clone();
        assert!(
            accepted_text == "A" || accepted_text == "B",
            "content must match the winning batch, got {accepted_text:?}"
        );
        let summary = runtime
            .finish_turn("t1".into(), TurnOutcome::Completed, 1_100)
            .expect("finish");
        assert_eq!(summary.snapshot.content, accepted_text);
        assert_eq!(summary.snapshot.content.len(), 1);
    }

    #[test]
    fn poller_observes_every_delta_once_in_order_while_pushing_and_cancelling() {
        let runtime = started_runtime();
        let done = Arc::new(AtomicBool::new(false));
        let poller = {
            let runtime = runtime.clone();
            let done = done.clone();
            thread::spawn(move || {
                let mut cursor = 0i64;
                let mut observed_text = String::new();
                let mut seqs: Vec<i64> = Vec::new();
                let mut commits = 0usize;
                let mut resyncs = 0usize;
                let mut last_commit_status = None;
                loop {
                    let batch = runtime.poll_events(cursor, 7);
                    if batch.events.is_empty() {
                        if done.load(Ordering::SeqCst) {
                            break;
                        }
                        std::thread::yield_now();
                        continue;
                    }
                    assert!(
                        batch.next_cursor > cursor,
                        "a non-empty batch must advance the cursor"
                    );
                    assert!(batch.events.len() <= 7, "poll batch is bounded");
                    cursor = batch.next_cursor;
                    for event in batch.events {
                        match event {
                            RuntimeEvent::MessageDelta {
                                turn_id, seq, delta, ..
                            } => {
                                assert_eq!(turn_id, "t1");
                                seqs.push(seq);
                                if let MessageDelta::Text { text } = delta {
                                    observed_text.push_str(&text);
                                }
                            }
                            RuntimeEvent::MessageCommitted {
                                snapshot: Some(snapshot),
                                ..
                            } => {
                                commits += 1;
                                last_commit_status = Some(snapshot.status);
                            }
                            RuntimeEvent::Resync { .. } => resyncs += 1,
                            _ => {}
                        }
                    }
                }
                (observed_text, seqs, commits, resyncs, last_commit_status)
            })
        };

        let gate = Arc::new(Barrier::new(2));
        let pusher = {
            let runtime = runtime.clone();
            let gate = gate.clone();
            thread::spawn(move || {
                let mut seq = 1i64;
                for index in 0..200u64 {
                    let payload = format!("{index}|");
                    match runtime.push_stream("t1".into(), seq, 1_000 + index as i64, vec![text(&payload)]) {
                        Ok(ack) => {
                            if ack.ignored {
                                return seq;
                            }
                            seq = ack.next_seq;
                        }
                        Err(
                            RuntimeException::StaleSequence { .. }
                            | RuntimeException::SequenceGap { .. },
                        ) => return seq,
                        Err(other) => panic!("unexpected push error: {other:?}"),
                    }
                    if index == 0 {
                        gate.wait();
                    }
                }
                seq
            })
        };
        gate.wait();
        runtime.cancel_turn("t1".into()).expect("cancel");
        let next_seq = pusher.join().expect("pusher thread");
        let summary = runtime
            .finish_turn("t1".into(), TurnOutcome::Cancelled, 99_999)
            .expect("finish");
        done.store(true, Ordering::SeqCst);
        let (observed_text, seqs, commits, resyncs, last_commit_status) =
            poller.join().expect("poller thread");

        assert_eq!(resyncs, 0, "the default queue did not overflow");
        assert_eq!(commits, 3, "user + placeholder + final commit");
        assert_eq!(last_commit_status, Some(MessageStatus::Stopped));
        assert_eq!(summary.status, MessageStatus::Stopped);
        // Every accepted batch is seen exactly once, in strict order, and the
        // concatenation matches the committed reply byte for byte.
        let accepted = next_seq - 1;
        let expected_seqs: Vec<i64> = (1..=accepted).collect();
        assert_eq!(seqs, expected_seqs);
        assert_eq!(observed_text, summary.snapshot.content);
        assert_eq!(
            runtime
                .messages("c1".into(), 0, 10)
                .expect("messages")
                .messages
                .last()
                .expect("assistant message")
                .content,
            observed_text
        );

        // Checkpoint after the race is consistent with what the poller saw.
        let checkpoint = runtime.checkpoint("c1".into()).expect("checkpoint");
        assert!(checkpoint.turn.is_none());
        assert_eq!(
            checkpoint.messages.last().expect("assistant message").content,
            observed_text
        );
        assert_eq!(
            checkpoint.messages.last().expect("assistant message").status,
            MessageStatus::Stopped
        );
    }
}
