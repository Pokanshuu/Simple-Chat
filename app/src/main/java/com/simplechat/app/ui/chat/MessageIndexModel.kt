package com.simplechat.app.ui.chat

import com.simplechat.app.R
import com.simplechat.app.data.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 消息索引（§34）的一条。
 *
 * [index] 是这条在 `vm.messages`（当前分支路径）里的下标。高亮用它，跳转用稳定 id 定位渲染行，
 * 因为版本选择器也可能单独占一行。
 */
data class MessageIndexEntry(
    val id: String,
    val index: Int,
    val preview: String,
    val favorited: Boolean = false,
)

/**
 * 预览占位的四句话。
 *
 * **做成 lambda 是为了让取词留在 Kotlin**：默认实现只在真被调用时才走 [Res]（随界面语言），
 * 单测则把中文直接塞进来。
 *
 * ### `labels` 契约：`empty` / `image` 是最终串，`attachments` / `file` 是模板
 *
 * `empty()` 与 `image()` 原样成为最终文案。`attachments(count)` 与 `file(name)` 的结果
 * 需要填入实际的附件数 / 文件名，所以它们以**模板**形式交给派生（见下）：
 * 派生把 `attachments` 模板里的 `{count}` 替换成十进制附件数、把 `file` 模板里的
 * `{name}` 替换成附件名（只替换模板本身，插入的值不再递归替换）。
 *
 * 为了不破坏本类的构造 API（默认 `Res.get` 与测试里的字面量 lambda 都不变），模板由
 * 下面 [messageIndexLabelsDto] 通过**哨兵参数**向 lambda 本身问出来：
 * `attachments(Int.MIN_VALUE)` 的结果里把 `"-2147483648"` 换回 `"{count}"`，
 * `file("{name}")` 的结果直接把 `"{name}"` 当作占位符。对“把参数原样插入文案”的
 * label（默认 `Res.get(R.string.…, arg)` 和所有现有测试字面量都是）这是逐字符精确的：
 * 任意本地化文案、占位符前后缀、重复出现都一致。**边界**：若自定义 lambda 对 count
 * 做了非线性变换（如 `count * 2`、把数字转成本地数字），或对 name 做了改写
 * （如 `trim()` / `uppercase()`），模板无法表达这种变换 —— 这类 lambda 不在此契约内；
 * 同时 `{count}` / `{name}` 在两个模板里是保留占位符。
 */
class MessageIndexLabels(
    val empty: () -> String = { Res.get(R.string.msg_index_empty) },
    val attachments: (Int) -> String = { count -> Res.get(R.string.msg_index_attachments, count) },
    val image: () -> String = { Res.get(R.string.msg_index_image) },
    val file: (String) -> String = { name -> Res.get(R.string.msg_index_file, name) },
)

/** Capture on the caller's UI thread before the index traverses messages in the background. */
internal suspend fun buildMessageIndexSnapshot(
    messages: List<UiMessage>,
    labels: MessageIndexLabels = MessageIndexLabels(),
    favoriteIds: Set<String> = emptySet(),
): List<MessageIndexEntry> {
    val snapshot = messages.toList()
    return withContext(Dispatchers.Default) { buildMessageIndexEntries(snapshot, labels, favoriteIds) }
}

// ── Wire DTOs (property order mirrors the former Rust structs) ──────────────

/**
 * One attachment reduced to what the preview reads: `isImage` and `name`.
 * The base64 image bytes / text file body (`Attachment.data`) never enter the
 * derivation.
 */
@Serializable
internal data class MessageIndexAttachmentDto(
    val isImage: Boolean,
    val name: String,
)

/** One message projected into the index request; `role` is `MessageRole.name`. */
@Serializable
internal data class MessageIndexMessageDto(
    val id: String,
    val role: String,
    val content: String,
    val deletedNavigation: Boolean,
    val attachments: List<MessageIndexAttachmentDto>,
)

/**
 * Localized preview labels resolved by Kotlin. `empty` / `image` are final
 * strings; `attachments` / `file` are templates with the reserved `{count}` /
 * `{name}` placeholders that [messageIndexEntriesResponse] substitutes.
 */
@Serializable
internal data class MessageIndexLabelsDto(
    val empty: String,
    val attachments: String,
    val image: String,
    val file: String,
)

/** Request of [messageIndexEntriesResponse]; field order matches the former wire. */
@Serializable
internal data class MessageIndexEntriesRequestDto(
    val messages: List<MessageIndexMessageDto>,
    val favoriteIds: List<String>,
    val labels: MessageIndexLabelsDto,
)

/** One derived entry; `index` indexes the request's messages. */
@Serializable
internal data class MessageIndexEntryDto(
    val id: String,
    val index: Int,
    val preview: String,
    val favorited: Boolean,
)

/** Response of [messageIndexEntriesResponse]; field order matches the former wire. */
@Serializable
internal data class MessageIndexEntriesResponseDto(
    val entries: List<MessageIndexEntryDto>,
)

internal val MessageIndexJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** Reserved placeholder in the `attachments` label template: the decimal count. */
internal const val MESSAGE_INDEX_COUNT_PLACEHOLDER = "{count}"

/** Reserved placeholder in the `file` label template: the single attachment name. */
internal const val MESSAGE_INDEX_NAME_PLACEHOLDER = "{name}"

/** Maximum number of UTF-16 code units of `content` inspected for a preview. */
internal const val MESSAGE_INDEX_PREVIEW_SOURCE_UNITS = 240

/** The former Rust `USER_ROLE`: only the exact string `"USER"` opens a chapter. */
internal const val MESSAGE_INDEX_USER_ROLE = "USER"

/**
 * The sentinel passed to `MessageIndexLabels.attachments` to discover its
 * template. `Int.MIN_VALUE` formats as `"-2147483648"` through the default
 * `Res.get(R.string.msg_index_attachments, count)` and through every literal
 * interpolation lambda, so that substring is turned back into `{count}`.
 */
private const val LABEL_COUNT_SENTINEL = Int.MIN_VALUE

// ── Pure request builders (no JNI, no I/O) ──────────────────────────────────

/** Projects one message: full body + only `isImage` / `name` of each attachment. */
internal fun messageIndexMessageDto(message: UiMessage): MessageIndexMessageDto =
    MessageIndexMessageDto(
        id = message.id,
        role = message.role.name,
        content = message.content,
        deletedNavigation = message.deletedNavigation,
        attachments = message.attachments.map { attachment ->
            MessageIndexAttachmentDto(isImage = attachment.isImage, name = attachment.name)
        },
    )

/**
 * Resolves the four label lambdas into the request's `labels` strings.
 *
 * `empty` and `image` are final strings. `attachments` and `file` are templates:
 * the count template is `attachments(Int.MIN_VALUE)` with the sentinel's decimal
 * form replaced by `{count}`; the file template is `file("{name}")` (the
 * placeholder itself is passed as the name, so no sentinel rewriting is needed).
 * See [MessageIndexLabels] for the exact contract and its boundary.
 */
internal fun messageIndexLabelsDto(labels: MessageIndexLabels): MessageIndexLabelsDto {
    val empty = labels.empty()
    val attachments = labels.attachments(LABEL_COUNT_SENTINEL)
        .replace(LABEL_COUNT_SENTINEL.toString(), MESSAGE_INDEX_COUNT_PLACEHOLDER)
    val image = labels.image()
    val file = labels.file(MESSAGE_INDEX_NAME_PLACEHOLDER)
    return MessageIndexLabelsDto(
        empty = empty,
        attachments = attachments,
        image = image,
        file = file,
    )
}

/** Builds the index request, preserving message order and the full body text. */
internal fun messageIndexEntriesRequest(
    messages: List<UiMessage>,
    labels: MessageIndexLabels,
    favoriteIds: Set<String>,
): MessageIndexEntriesRequestDto = MessageIndexEntriesRequestDto(
    messages = messages.map(::messageIndexMessageDto),
    // Membership only: order and duplicates are irrelevant, and ids that match
    // no message are ignored. The set's iteration order is sent as-is.
    favoriteIds = favoriteIds.toList(),
    labels = messageIndexLabelsDto(labels),
)

// ── Pure derivation: request DTO → entry DTOs ───────────────────────────────

/**
 * `content.take(240)` on UTF-16 units, then Kotlin `trim()`, then lossy UTF-16
 * conversion (the old Rust `String::from_utf16_lossy` boundary): a 240-unit cut
 * that lands inside a surrogate pair becomes U+FFFD instead of keeping an
 * unpaired high surrogate. Normal valid text is unaffected.
 */
internal fun messageIndexPreviewBody(content: String): String {
    val window = content.take(MESSAGE_INDEX_PREVIEW_SOURCE_UNITS)
    return lossyUtf16(window.trim())
}

private fun lossyUtf16(value: String): String {
    if (value.isEmpty()) return value
    val builder = StringBuilder(value.length)
    var index = 0
    while (index < value.length) {
        val ch = value[index]
        when {
            ch.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate() -> {
                builder.append(ch).append(value[index + 1])
                index += 2
            }

            ch.isHighSurrogate() || ch.isLowSurrogate() -> {
                builder.append('\uFFFD')
                index += 1
            }

            else -> {
                builder.append(ch)
                index += 1
            }
        }
    }
    return builder.toString()
}

/** Plain, non-recursive placeholder substitution (`value` is inserted verbatim). */
internal fun messageIndexFill(template: String, placeholder: String, value: String): String =
    template.replace(placeholder, value)

/**
 * The old `messageIndexPreview` exactly: body first, then the attachment /
 * empty placeholder. `empty` is a final string, `attachments` / `file` are
 * templates filled literally (never recursively).
 */
internal fun messageIndexPreview(
    message: MessageIndexMessageDto,
    labels: MessageIndexLabelsDto,
): String {
    val body = messageIndexPreviewBody(message.content)
    if (body.isNotEmpty()) return body
    val attachments = message.attachments
    return when {
        attachments.isEmpty() -> labels.empty
        attachments.size == 1 && attachments[0].isImage -> labels.image
        attachments.size == 1 -> messageIndexFill(labels.file, MESSAGE_INDEX_NAME_PLACEHOLDER, attachments[0].name)
        else -> messageIndexFill(labels.attachments, MESSAGE_INDEX_COUNT_PLACEHOLDER, attachments.size.toString())
    }
}

/**
 * Derives the complete message-index snapshot for one request:
 * `outlineSections` (USER-only visible chapters, deletedNavigation exclusion,
 * favourite attribution) + per-chapter preview text. Pure and total: same
 * request, same response; no state, no I/O. Only the exact `"USER"` role opens
 * a chapter.
 */
internal fun messageIndexEntriesResponse(
    request: MessageIndexEntriesRequestDto,
): MessageIndexEntriesResponseDto {
    val favorites = HashSet<String>(request.favoriteIds.size)
    request.favoriteIds.forEach { favorites.add(it) }
    val rows = request.messages.map { message ->
        OutlineRow(
            heading = message.role == MESSAGE_INDEX_USER_ROLE,
            hidden = message.deletedNavigation,
            starred = message.id in favorites,
        )
    }
    val entries = outlineSections(rows).map { section ->
        val message = request.messages[section.index]
        MessageIndexEntryDto(
            id = message.id,
            index = section.index,
            preview = messageIndexPreview(message, request.labels),
            favorited = section.starred,
        )
    }
    return MessageIndexEntriesResponseDto(entries = entries)
}

// ── Strict wire decoding (serde-compatible typing) ──────────────────────────

/**
 * Decodes and strictly validates one message-index request:
 * `{messages: [{id, role, content, deletedNavigation, attachments: [{isImage,
 * name}]}], favoriteIds, labels: {empty, attachments, image, file}}`. Unknown
 * fields are ignored at every level; missing required fields and wrong JSON
 * types (including quoted numbers/booleans) return `null`.
 */
internal fun decodeMessageIndexEntriesRequest(json: String): MessageIndexEntriesRequestDto? = try {
    val obj = parseChatJsonObject(json)
    val messages = obj.requiredChatObjectArray("messages").map { message ->
        MessageIndexMessageDto(
            id = message.requiredChatString("id"),
            role = message.requiredChatString("role"),
            content = message.requiredChatString("content"),
            deletedNavigation = message.requiredChatBoolean("deletedNavigation"),
            attachments = message.requiredChatObjectArray("attachments").map { attachment ->
                MessageIndexAttachmentDto(
                    isImage = attachment.requiredChatBoolean("isImage"),
                    name = attachment.requiredChatString("name"),
                )
            },
        )
    }
    val favoriteIds = obj.requiredChatStringArray("favoriteIds")
    val labelsObj = obj.requiredChatObject("labels")
    val labels = MessageIndexLabelsDto(
        empty = labelsObj.requiredChatString("empty"),
        attachments = labelsObj.requiredChatString("attachments"),
        image = labelsObj.requiredChatString("image"),
        file = labelsObj.requiredChatString("file"),
    )
    MessageIndexEntriesRequestDto(messages = messages, favoriteIds = favoriteIds, labels = labels)
} catch (_: Exception) {
    null
}

/**
 * Decodes and strictly validates one message-index response:
 * `{entries: [{id, index, preview, favorited}]}`. `index` must be a plain
 * non-negative JSON integer; all four fields are required.
 */
internal fun decodeMessageIndexEntriesResponse(json: String): MessageIndexEntriesResponseDto? = try {
    val obj = parseChatJsonObject(json)
    val entries = obj.requiredChatObjectArray("entries").map { entry ->
        MessageIndexEntryDto(
            id = entry.requiredChatString("id"),
            index = entry.requiredChatUnsignedInt("index"),
            preview = entry.requiredChatString("preview"),
            favorited = entry.requiredChatBoolean("favorited"),
        )
    }
    MessageIndexEntriesResponseDto(entries = entries)
} catch (_: Exception) {
    null
}

// ── Pure decoding + response mapping back to UiMessage ──────────────────────

/**
 * 建索引：**只列用户消息**（§34.3）。
 *
 * 用户说的话是"章节标记"，AI 回复是"展开"；长会话里想找的是"我当初是怎么说的"。
 * 哪些消息成为章节、被收藏的回复/用户消息如何挂角标、`deletedNavigation` 的过滤、
 * 顺序与编码，以及每条的预览文案（正文 `take(240)` 后 trim、纯附件的占位文案），
 * 全部由纯 Kotlin [messageIndexEntriesResponse] 一次算出（原 Rust
 * `chat_ui::message_index::message_index_entries`）。Kotlin 只做薄封装：取本地化
 * label → 组请求 → 派生 → 校验并映射成 [MessageIndexEntry]。
 *
 * 标签取词失败（如无 Android Resources 时的默认 lambda）会抛
 * [IllegalStateException] 而不是静默降级；结构校验失败同样抛出。
 */
internal fun buildMessageIndexEntries(
    messages: List<UiMessage>,
    labels: MessageIndexLabels = MessageIndexLabels(),
    favoriteIds: Set<String> = emptySet(),
): List<MessageIndexEntry> {
    val request = try {
        messageIndexEntriesRequest(messages, labels, favoriteIds)
    } catch (failure: Throwable) {
        throw IllegalStateException("buildMessageIndexEntries: could not encode the request JSON", failure)
    }
    val response = messageIndexEntriesResponse(request)
    return mapMessageIndexEntries(response, messages)
}

/**
 * Decodes a message-index response and maps every entry back to the request's
 * [UiMessage] **by `index`** (not by id, so duplicate ids cannot attach an
 * entry to the wrong message object).
 *
 * An entry is accepted only when its index is in range, its `id` equals the id
 * of the message at that index, that message is an exact `USER` message, it is
 * not `deletedNavigation`, and the indices strictly increase (the derivation
 * emits one entry per visible chapter in input order). `preview` and
 * `favorited` are carried verbatim and never recomputed here. A `null`
 * response, unreadable JSON or any violated invariant throws
 * [IllegalStateException].
 */
internal fun mapMessageIndexEntriesResponse(
    responseJson: String?,
    messages: List<UiMessage>,
): List<MessageIndexEntry> {
    val operation = "buildMessageIndexEntries"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: message-index response JSON returned null; the Kotlin derivation " +
                "always produces a response, so a null answer is never valid",
        )
    }
    val response = decodeMessageIndexEntriesResponse(responseJson)
        ?: throw IllegalStateException("$operation: could not decode the response JSON")
    return mapMessageIndexEntries(response, messages)
}

internal fun mapMessageIndexEntries(
    response: MessageIndexEntriesResponseDto,
    messages: List<UiMessage>,
): List<MessageIndexEntry> {
    val operation = "buildMessageIndexEntries"
    var previousIndex = -1
    return response.entries.map { entry ->
        val message = messages.getOrNull(entry.index)
            ?: throw IllegalStateException(
                "$operation: response entry \"${entry.id}\" has index ${entry.index} " +
                    "outside 0 until ${messages.size}",
            )
        if (message.id != entry.id) {
            throw IllegalStateException(
                "$operation: response entry says id \"${entry.id}\" at index ${entry.index}, " +
                    "but messages[${entry.index}].id is \"${message.id}\"",
            )
        }
        if (message.role != MessageRole.USER) {
            throw IllegalStateException(
                "$operation: response lists messages[${entry.index}] (\"${message.id}\") whose role is " +
                    "${message.role.name}; only USER messages can be index entries",
            )
        }
        if (message.deletedNavigation) {
            throw IllegalStateException(
                "$operation: response lists deleted-navigation message messages[${entry.index}] " +
                    "(\"${message.id}\"); deleted prompts are never index entries",
            )
        }
        if (entry.index <= previousIndex) {
            throw IllegalStateException(
                "$operation: response entries are not in strictly increasing message-index order " +
                    "(index ${entry.index} after $previousIndex)",
            )
        }
        previousIndex = entry.index
        MessageIndexEntry(
            id = entry.id,
            index = entry.index,
            preview = entry.preview,
            favorited = entry.favorited,
        )
    }
}

/** A footer is a second LazyColumn row, not a second message. Resolve the
 * logical position before looking up the last heading at or before it. */
internal fun List<MessageIndexEntry>.currentSection(top: Int): Int {
    val hit = binarySearchBy(top) { it.index }
    return if (hit >= 0) hit else -hit - 2
}
