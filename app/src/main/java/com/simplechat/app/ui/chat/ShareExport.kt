package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.core.shareFileName as nativeShareFileName
import com.simplechat.core.shareMarkdown as nativeShareMarkdown
import com.simplechat.core.sharePlainText as nativeSharePlainText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Kotlin boundary of the three stateless share-export derivations owned by
 * Rust (`chat_core::share_export`):
 *
 * - `shareFileName(title)` — `MessageShareFiles.kt`, the sanitized file name
 *   used for `"<name>.md"`;
 * - `sharedPlainText(document, me, assistant, image)` — the clipboard text;
 * - `writeSharedMarkdown(document, writer, me, assistant, image)` — the
 *   complete Markdown document written to a `.md` file.
 *
 * All three are pure functions of the export snapshot plus the already
 * localized labels. They live in `chat-core` and are reached through the three
 * **stateless** free UniFFI functions generated as
 * `com.simplechat.core.shareFileName(title)`,
 * `com.simplechat.core.sharePlainText(requestJson)` and
 * `com.simplechat.core.shareMarkdown(requestJson)` (Rust names
 * `share_file_name`, `share_plain_text`, `share_markdown`): no handle, no
 * registry and no retained state, safe from any thread and safe to call
 * concurrently. File I/O, attachment bytes, localized string lookup and the
 * long-text copy guard stay in Kotlin.
 *
 * ### Wire contract (camelCase, locked on both sides by tests)
 *
 * `sharePlainText` / `shareMarkdown` take one request JSON
 * ([ShareExportRequestDto]) and return the export **text itself** (not a JSON
 * wrapper), exactly what the old `sharedPlainText` / `writeSharedMarkdown`
 * produced:
 *
 * ```
 * {
 *   "title": <MessageShareDocument.title>,
 *   "groups": [
 *     { "messages": [
 *       { "role": <MessageRole.name>, "content": <UiMessage.content>,
 *         "attachments": [
 *           { "isImage": <Attachment.isImage>, "name": <Attachment.name>,
 *             "data": <Attachment.data, or ""> }
 *         ] }
 *     ] }
 *   ],
 *   "me": <R.string.export_role_me>,
 *   "assistant": <R.string.export_role_ai>,
 *   "image": <R.string.share_image_attachment_note>
 * }
 * ```
 *
 * Only the fields the exports read cross the bridge; `id`, `reasoning`,
 * `model`, `timeline`, status and the other `UiMessage` / `Attachment`
 * metadata never do. `groups` keeps the document's nested shape because
 * Markdown emits a `---` separator per group while plain text flattens the
 * groups; `document.excerptFooter` is not part of either export.
 *
 * `data` is read by Rust only for non-image attachments (the file body and
 * its backtick-run scan) — image `data` is base64 and never appears in either
 * export, so the builder sends `""` for images instead of shipping image bytes
 * through JSON. `isImage` mirrors [Attachment.isImage] exactly
 * (`kind == Kind.IMAGE`).
 *
 * Text fields cross the UniFFI `String` boundary as UTF-8, which cannot carry
 * an unpaired UTF-16 surrogate. The old JNI entry point read the request with
 * `String::from_utf16_lossy`, so [shareExportLossyUtf16] applies the same rule
 * to the encoded request JSON before the UniFFI call: an unpaired surrogate
 * inside a title / content / attachment name / label becomes U+FFFD. Valid
 * surrogate pairs (emoji, other non-BMP characters) are untouched.
 *
 * `shareFileName(title)` takes the title as a plain `String` and returns the
 * sanitized name. It is the only one of the three whose rules are defined on
 * raw UTF-16 code units, and the generated function cannot carry an unpaired
 * surrogate in either direction (Kotlin's UniFFI lowering throws for a lone
 * surrogate, and a `take(70)` cut inside a surrogate pair would come back as
 * U+FFFD). [shareExportFileName] therefore routes through
 * [shareFileNamePreservingUtf16], which keeps the raw-UTF-16 behavior where
 * surrogates are involved and calls the generated function directly otherwise.
 *
 * `crates/chat-core/src/share_export.rs` is the single source of truth for the
 * exact rules:
 *
 * - plain text — `appendLine` for the title, a blank line, the role label, the
 *   content and one line per attachment (`"<image>: <name>"` for images,
 *   `"<name>\n<data>"` for files); group boundaries are not shown; nothing is
 *   trimmed or escaped;
 * - Markdown — `# <title>` with `\n`/`\r` replaced by spaces, `## <label>`,
 *   content verbatim, `> <image>: <name>` for images and
 *   `### <name>` + a `text` fence around file bodies, where the fence is
 *   `max(3, longest backtick run + 1)`, plus `---` between groups (by group
 *   index, even for empty groups);
 * - file name — replace `\ / : * ? " < > |` and Java's ASCII-only
 *   `\p{Cntrl}` (`U+0000–U+001F`, `U+007F`; C1 `U+0080–U+009F` are kept, as the
 *   old Kotlin regex did) with `_`, Kotlin `trim()` (Unicode whitespace as
 *   `Char.isWhitespace()`), `trim('.')`, `take(70)` UTF-16 units, then
 *   `ifBlank { "SimpleChat" }`.
 *
 * ### Failure policy
 *
 * Share export must never fail silently: an empty file name, an empty
 * clipboard payload or a truncated Markdown file would lose the user's
 * conversation. There is **no Kotlin fallback implementation**. The generated
 * functions return `null` for an invalid request (the Rust `Option`), and the
 * native call itself can throw (for example when the UniFFI library cannot be
 * loaded); the request cannot be encoded; or the Rust side answers `null` for
 * a request built here, which is a broken native contract. Every outcome is
 * surfaced as an [IllegalStateException] naming the operation (wrapping the
 * cause where there is one). Request builders are pure and never call native;
 * the single native round trip per export is in [shareExportFileName],
 * [shareExportPlainText] and [shareExportMarkdown].
 */
internal val ShareExportJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

// ── Request DTOs (property order mirrors the Rust structs) ───────────────────

/** One attachment projected into the export request: only the three fields both exports read. */
@Serializable
internal data class ShareExportAttachmentDto(
    val isImage: Boolean,
    val name: String,
    val data: String,
)

/** One message projected into the export request; `role` is `MessageRole.name`. */
@Serializable
internal data class ShareExportMessageDto(
    val role: String,
    val content: String,
    val attachments: List<ShareExportAttachmentDto>,
)

/** One share group projected into the export request, preserving message order. */
@Serializable
internal data class ShareExportGroupDto(
    val messages: List<ShareExportMessageDto>,
)

/** Request of UniFFI `sharePlainText` / `shareMarkdown`; field order matches Rust. */
@Serializable
internal data class ShareExportRequestDto(
    val title: String,
    val groups: List<ShareExportGroupDto>,
    val me: String,
    val assistant: String,
    val image: String,
)

// ── Pure request builders (no native calls) ──────────────────────────────────

/**
 * Projects one [Attachment] into the export DTO. `data` is carried only for
 * non-image attachments: Rust never reads image `data` (neither export emits
 * it), so base64 image bytes are not sent across the bridge. The output is
 * identical to sending the real bytes.
 */
internal fun shareExportAttachmentDto(attachment: Attachment): ShareExportAttachmentDto =
    ShareExportAttachmentDto(
        isImage = attachment.isImage,
        name = attachment.name,
        data = if (attachment.isImage) "" else attachment.data,
    )

/** Projects one [UiMessage] into the export DTO; private metadata is not projected. */
internal fun shareExportMessageDto(message: UiMessage): ShareExportMessageDto =
    ShareExportMessageDto(
        role = message.role.name,
        content = message.content,
        attachments = message.attachments.map(::shareExportAttachmentDto),
    )

/** Builds the export request from a snapshot and the already-localized labels. */
internal fun shareExportRequest(
    document: MessageShareDocument,
    me: String,
    assistant: String,
    image: String,
): ShareExportRequestDto = ShareExportRequestDto(
    title = document.title,
    groups = document.groups.map { group ->
        ShareExportGroupDto(messages = group.messages.map(::shareExportMessageDto))
    },
    me = me,
    assistant = assistant,
    image = image,
)

// ── Error + wire helpers ─────────────────────────────────────────────────────

/**
 * Unwraps a UniFFI export result. The generated `shareMarkdown` / `sharePlainText`
 * functions answer `null` for an invalid request (Rust `None`); for a request
 * built here that is a broken native contract, never a value to paper over
 * with an empty string. Throws [IllegalStateException] naming the operation
 * and the generated function.
 */
internal fun requireShareExportResult(operation: String, functionName: String, result: String?): String =
    result ?: throw IllegalStateException(
        "$operation: $functionName returned null for a well-formed request; " +
            "the Rust share export is the only implementation",
    )

private inline fun encodeShareExportRequest(operation: String, encode: () -> String): String =
    try {
        encode()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not encode the request JSON", failure)
    }

private inline fun callShareExport(operation: String, functionName: String, call: () -> String?): String? =
    try {
        call()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: $functionName threw", failure)
    }

/**
 * Replaces every unpaired UTF-16 surrogate in [value] with U+FFFD and keeps
 * valid surrogate pairs untouched — exactly `String::from_utf16_lossy`, which
 * the old JNI `string()` helper applied to the request JSON. The generated
 * UniFFI functions take UTF-8 strings and reject lone surrogates, so this
 * keeps the old lossy behavior at the wire boundary.
 */
private fun shareExportLossyUtf16(value: String): String {
    var index = 0
    while (index < value.length) {
        val unit = value[index]
        if (unit.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate()) {
            index += 2
        } else if (unit.isSurrogate()) {
            break
        } else {
            index += 1
        }
    }
    if (index == value.length) return value
    val out = StringBuilder(value.length)
    index = 0
    while (index < value.length) {
        val unit = value[index]
        if (unit.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate()) {
            out.append(unit).append(value[index + 1])
            index += 2
        } else {
            out.append(if (unit.isSurrogate()) '\uFFFD' else unit)
            index += 1
        }
    }
    return out.toString()
}

// ── File name: raw UTF-16 behavior over a UTF-8 UniFFI String ────────────────

/** `take(70)` in `chat_core::share_export::share_file_name_utf16` counts UTF-16 code units. */
private const val SHARE_FILE_NAME_UNITS = 70

/**
 * True for the Kotlin/JVM whitespace units that the file-name rule still sees
 * as whitespace after its replace step: `Char.isWhitespace() || Char.isSpaceChar()`
 * minus the ASCII controls (`U+0009–U+000D`, `U+001C–U+001F`), which the regex
 * step turns into `_` before `trim()` runs. Only used to find where the
 * leading trims end; the trim itself stays in Rust.
 */
private fun isShareExportTrimWhitespace(unit: Char): Boolean =
    unit == ' ' ||
        unit == '\u00A0' ||
        unit == '\u1680' ||
        unit in '\u2000'..'\u200A' ||
        unit == '\u2028' ||
        unit == '\u2029' ||
        unit == '\u202F' ||
        unit == '\u205F' ||
        unit == '\u3000'

/**
 * Index of the first unit after the leading trims of the file-name rule:
 * leading Kotlin whitespace (as it survives the replace step), then leading
 * dots. Whitespace exposed by the dot trim is not trimmed again, matching
 * `trim_units` in `chat-core`.
 */
private fun shareFileNameWindowStart(title: String): Int {
    var start = 0
    while (start < title.length && isShareExportTrimWhitespace(title[start])) start++
    while (start < title.length && title[start] == '.') start++
    return start
}

/**
 * The old raw-UTF-16 `shareFileName(title)` over the generated UniFFI
 * function.
 *
 * The generated `shareFileName` is UTF-8 on the wire and cannot carry an
 * unpaired surrogate in either direction, while the old JNI entry point moved
 * raw UTF-16 code units. Without surrogates the two are identical (the Rust
 * rules are defined on UTF-16 units), so the common case calls the generated
 * function directly. Otherwise:
 *
 * - the result can only contain units from the first 70 units after the
 *   leading trims ([shareFileNameWindowStart]), so those units form the
 *   window; every surrogate unit inside it is mapped to a distinct opaque BMP
 *   sentinel that does not occur in the window;
 * - surrogate units outside the window cannot reach the result (`take(70)`),
 *   so they map to one safe opaque sentinel just to keep the string valid;
 * - opaque sentinels are indistinguishable from ordinary text to the Rust
 *   rules (never forbidden, whitespace, `'.'` or a `SimpleChat` letter), so
 *   replace, both trims, `take(70)` and the blank check see the same unit
 *   positions and lengths as with the original code units;
 * - the generated result is mapped back sentinel → original surrogate unit.
 *
 * That preserves both an input containing lone surrogates (passed through as
 * units) and a 70-unit cut inside a surrogate pair (the lone high surrogate
 * stays in the String), exactly like the old JNI path.
 */
private fun shareFileNamePreservingUtf16(title: String): String {
    if (title.none { it.isSurrogate() }) return nativeShareFileName(title)
    val windowStart = shareFileNameWindowStart(title)
    val windowEnd = minOf(windowStart + SHARE_FILE_NAME_UNITS, title.length)
    val windowUnits = HashSet<Char>(windowEnd - windowStart)
    for (index in windowStart until windowEnd) windowUnits.add(title[index])
    val toSentinel = HashMap<Char, Char>()
    val toOriginal = HashMap<Char, Char>()
    var candidate = '\u4E00'
    for (index in windowStart until windowEnd) {
        val unit = title[index]
        if (!unit.isSurrogate() || toSentinel.containsKey(unit)) continue
        while (windowUnits.contains(candidate) || toOriginal.containsKey(candidate)) candidate++
        check(candidate <= '\u9FFF') { "shareFileName: no free sentinel unit left" }
        toSentinel[unit] = candidate
        toOriginal[candidate] = unit
        candidate++
    }
    val fallback = toOriginal.keys.firstOrNull() ?: '\u4E00'
    val encoded = buildString(title.length) {
        for (unit in title) append(if (unit.isSurrogate()) toSentinel[unit] ?: fallback else unit)
    }
    val result = nativeShareFileName(encoded)
    return buildString(result.length) {
        for (unit in result) append(toOriginal[unit] ?: unit)
    }
}

// ── Stateless UniFFI round trips ─────────────────────────────────────────────

/**
 * The old `shareFileName(title)` through the generated UniFFI function
 * `com.simplechat.core.shareFileName`; [MessageShareFiles.kt]'s `shareFileName`
 * is the public entry point.
 *
 * The title keeps its full raw-UTF-16 behavior: Unicode whitespace, C1
 * controls, emoji / other non-BMP characters, combining marks, an input lone
 * surrogate and a lone high surrogate left by the old `take(70)` all round-trip
 * exactly (see [shareFileNamePreservingUtf16]). Throws
 * [IllegalStateException] when the native call throws or answers `null`.
 */
internal fun shareExportFileName(title: String): String {
    val operation = "shareFileName"
    val functionName = "com.simplechat.core.shareFileName"
    val result = callShareExport(operation, functionName) { shareFileNamePreservingUtf16(title) }
    return requireShareExportResult(operation, functionName, result)
}

/**
 * The old `sharedPlainText(document, me, assistant, image)` through the
 * generated UniFFI function `com.simplechat.core.sharePlainText`;
 * [MessageShare.kt]'s `sharedPlainText` is the public entry point.
 *
 * Throws [IllegalStateException] when the request cannot be encoded, the call
 * throws or Rust answers `null` — never an empty string as a silent failure.
 */
internal fun shareExportPlainText(
    document: MessageShareDocument,
    me: String,
    assistant: String,
    image: String,
): String {
    val operation = "sharedPlainText"
    val functionName = "com.simplechat.core.sharePlainText"
    val requestJson = encodeShareExportRequest(operation) {
        ShareExportJson.encodeToString(
            ShareExportRequestDto.serializer(),
            shareExportRequest(document, me, assistant, image),
        )
    }
    val result = callShareExport(operation, functionName) {
        nativeSharePlainText(shareExportLossyUtf16(requestJson))
    }
    return requireShareExportResult(operation, functionName, result)
}

/**
 * The old `writeSharedMarkdown(document, writer, me, assistant, image)` body
 * through the generated UniFFI function `com.simplechat.core.shareMarkdown`;
 * [MessageShare.kt]'s `writeSharedMarkdown` writes the returned string to the
 * caller's `Writer`.
 *
 * Throws [IllegalStateException] when the request cannot be encoded, the call
 * throws or Rust answers `null` — never a truncated or empty Markdown
 * document.
 */
internal fun shareExportMarkdown(
    document: MessageShareDocument,
    me: String,
    assistant: String,
    image: String,
): String {
    val operation = "sharedMarkdown"
    val functionName = "com.simplechat.core.shareMarkdown"
    val requestJson = encodeShareExportRequest(operation) {
        ShareExportJson.encodeToString(
            ShareExportRequestDto.serializer(),
            shareExportRequest(document, me, assistant, image),
        )
    }
    val result = callShareExport(operation, functionName) {
        nativeShareMarkdown(shareExportLossyUtf16(requestJson))
    }
    return requireShareExportResult(operation, functionName, result)
}
