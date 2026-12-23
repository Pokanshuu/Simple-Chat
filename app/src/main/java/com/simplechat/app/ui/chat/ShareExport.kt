package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Kotlin boundary of the three stateless share-export derivations owned by
 * Rust (`chat_ui::share_export`):
 *
 * - `shareFileName(title)` — `MessageShareFiles.kt`, the sanitized file name
 *   used for `"<name>.md"`;
 * - `sharedPlainText(document, me, assistant, image)` — the clipboard text;
 * - `writeSharedMarkdown(document, writer, me, assistant, image)` — the
 *   complete Markdown document written to a `.md` file.
 *
 * All three are pure functions of the export snapshot plus the already
 * localized labels, so they now live in Rust and are reached through three
 * **stateless** JNI functions — `NativeCore.shareFileName(title)`,
 * `NativeCore.sharePlainText(requestJson)` and
 * `NativeCore.shareMarkdown(requestJson)`: no handle, no registry and no
 * retained state (the nine stateful UI registries stay nine), safe from any
 * thread and safe to call concurrently. File I/O, attachment bytes, localized
 * string lookup and the long-text copy guard stay in Kotlin.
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
 * through JSON and JNI. `isImage` mirrors [Attachment.isImage] exactly
 * (`kind == Kind.IMAGE`).
 *
 * `shareFileName(title)` takes the title as a raw Java string (not JSON) and
 * returns the sanitized name; it is the only one of the three that can carry a
 * lone UTF-16 surrogate: Kotlin's old `take(70)` counts UTF-16 code units and
 * may split an emoji, so `NativeCore.shareFileName` reads and writes raw
 * UTF-16 units (`GetStringRegion` / `NewString`) instead of UTF-8. Text fields
 * of the JSON request go through the bridge's existing `String::from_utf16_lossy`
 * read, so an unpaired surrogate inside a title / content / attachment name
 * becomes U+FFFD (it is not valid Unicode and cannot exist in a Rust `String`);
 * that is the same boundary as the other JSON-based Rust derivations.
 *
 * `crates/chat-ui/src/share_export.rs` is the single source of truth for the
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
 * conversation. There is **no Kotlin fallback implementation**. If
 * [NativeCore.enabled] is `false`, the request cannot be encoded, the JNI call
 * throws, Rust answers `null` (invalid request / panic / JNI failure), the
 * helper throws a clear [IllegalStateException] naming the operation (wrapping
 * the cause where there is one). Request builders are pure and never call JNI;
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

/** Request of `NativeCore.sharePlainText` / `NativeCore.shareMarkdown`; field order matches Rust. */
@Serializable
internal data class ShareExportRequestDto(
    val title: String,
    val groups: List<ShareExportGroupDto>,
    val me: String,
    val assistant: String,
    val image: String,
)

// ── Pure request builders (no JNI) ───────────────────────────────────────────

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

// ── Native availability + error helpers ─────────────────────────────────────

/**
 * Fails loudly when the native library is unavailable. There is no Kotlin
 * fallback export: silently returning an empty name / text / file would lose
 * the shared content and duplicate the Rust rules.
 *
 * [enabled] exists only as a test seam; production callers always use the
 * default [NativeCore.enabled].
 */
internal fun requireShareExportNative(operation: String, enabled: Boolean = NativeCore.enabled) {
    check(enabled) {
        "$operation requires the Rust android_bridge library, but NativeCore.enabled is false " +
            "(RUST_ENABLED=false). Share export derivations (file name, plain text, Markdown) live " +
            "in Rust only and are not duplicated in Kotlin."
    }
}

/**
 * Unwraps a native export result. Rust answers Java `null` for an invalid
 * request, a caught panic or a JNI output failure; for a request built here
 * that is a broken native contract, never a value to paper over with an empty
 * string. Throws [IllegalStateException] naming the operation and JNI function.
 */
internal fun requireShareExportResult(operation: String, jniName: String, result: String?): String =
    result ?: throw IllegalStateException(
        "$operation: NativeCore.$jniName returned null for a well-formed request; " +
            "the Rust share export is the only implementation",
    )

private inline fun encodeShareExportRequest(operation: String, encode: () -> String): String =
    try {
        encode()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not encode the request JSON", failure)
    }

private inline fun callShareExport(operation: String, jniName: String, call: () -> String?): String? =
    try {
        call()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: NativeCore.$jniName threw", failure)
    }

// ── Stateless JNI round trips ────────────────────────────────────────────────

/**
 * The old `shareFileName(title)` through the stateless Rust JNI function
 * `NativeCore.shareFileName`; [MessageShareFiles.kt]'s `shareFileName` is the
 * public entry point.
 *
 * The title is passed as a raw Java string and returned as raw UTF-16 units,
 * so all Kotlin string shapes round-trip: Unicode whitespace, C1 controls,
 * emoji / other non-BMP characters, combining marks and even a lone surrogate
 * left by the old `take(70)`. Throws [IllegalStateException] when native is
 * disabled, the call throws or Rust returns `null`.
 */
internal fun shareExportFileName(title: String): String {
    val operation = "shareFileName"
    requireShareExportNative(operation)
    val result = callShareExport(operation, "shareFileName") { NativeCore.shareFileName(title) }
    return requireShareExportResult(operation, "shareFileName", result)
}

/**
 * The old `sharedPlainText(document, me, assistant, image)` through the
 * stateless Rust JNI function `NativeCore.sharePlainText`; `MessageShare.kt`'s
 * `sharedPlainText` is the public entry point.
 *
 * Throws [IllegalStateException] when native is disabled, the request cannot be
 * encoded, the call throws or Rust returns `null` — never an empty string as a
 * silent failure.
 */
internal fun shareExportPlainText(
    document: MessageShareDocument,
    me: String,
    assistant: String,
    image: String,
): String {
    val operation = "sharedPlainText"
    requireShareExportNative(operation)
    val requestJson = encodeShareExportRequest(operation) {
        ShareExportJson.encodeToString(
            ShareExportRequestDto.serializer(),
            shareExportRequest(document, me, assistant, image),
        )
    }
    val result = callShareExport(operation, "sharePlainText") { NativeCore.sharePlainText(requestJson) }
    return requireShareExportResult(operation, "sharePlainText", result)
}

/**
 * The old `writeSharedMarkdown(document, writer, me, assistant, image)` body
 * through the stateless Rust JNI function `NativeCore.shareMarkdown`;
 * `MessageShare.kt`'s `writeSharedMarkdown` writes the returned string to the
 * caller's `Writer`.
 *
 * Throws [IllegalStateException] when native is disabled, the request cannot be
 * encoded, the call throws or Rust returns `null` — never a truncated or empty
 * Markdown document.
 */
internal fun shareExportMarkdown(
    document: MessageShareDocument,
    me: String,
    assistant: String,
    image: String,
): String {
    val operation = "sharedMarkdown"
    requireShareExportNative(operation)
    val requestJson = encodeShareExportRequest(operation) {
        ShareExportJson.encodeToString(
            ShareExportRequestDto.serializer(),
            shareExportRequest(document, me, assistant, image),
        )
    }
    val result = callShareExport(operation, "shareMarkdown") { NativeCore.shareMarkdown(requestJson) }
    return requireShareExportResult(operation, "shareMarkdown", result)
}
