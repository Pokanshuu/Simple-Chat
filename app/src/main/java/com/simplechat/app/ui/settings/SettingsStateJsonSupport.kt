package com.simplechat.app.ui.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Strict JSON helpers shared by the pure Kotlin settings state machines.
 *
 * These replicate the validation the former Rust `serde` derives performed for
 * the event wire protocol and for snapshot restore (non-object JSON, missing
 * required fields, wrong field types and explicit `null` for non-nullable
 * fields are rejected; unknown fields are ignored). Keeping the checks in one
 * place makes the seven state machines short and consistent.
 */

/** Parses [raw] as a JSON object; malformed JSON and non-object shapes return `null`. */
internal fun parseSettingsJsonObject(raw: String): JsonObject? =
    try {
        Json.parseToJsonElement(raw) as? JsonObject
    } catch (_: Exception) {
        null
    }

/** A required JSON string field; missing, `null`, or non-string values return `null`. */
internal fun JsonObject.stringField(name: String): String? {
    val element = this[name]
    if (element == null || element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.content else null
}

/**
 * Result of reading an optional JSON string field:
 * - absent or explicit `null` -> [Value] with `null`;
 * - a JSON string -> [Value] with its content;
 * - any other JSON type -> [Invalid].
 */
internal sealed interface OptionalStringField {
    data class Value(val value: String?) : OptionalStringField
    data object Invalid : OptionalStringField
}

internal fun JsonObject.optionalStringField(name: String): OptionalStringField {
    val element = this[name]
    if (element == null || element is JsonNull) return OptionalStringField.Value(null)
    val primitive = element as? JsonPrimitive ?: return OptionalStringField.Invalid
    return if (primitive.isString) {
        OptionalStringField.Value(primitive.content)
    } else {
        OptionalStringField.Invalid
    }
}

/** A required JSON boolean field; missing, `null`, strings and numbers return `null`. */
internal fun JsonObject.booleanField(name: String): Boolean? {
    val element = this[name]
    if (element == null || element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    return primitive.booleanLiteral()
}

/**
 * An optional JSON boolean field with a default: absent -> [default], explicit
 * `null` or a non-boolean value -> `null` (invalid).
 */
internal fun JsonObject.booleanFieldOrDefault(name: String, default: Boolean): Boolean? {
    val element = this[name] ?: return default
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    return primitive.booleanLiteral()
}

/** Non-string JSON literals only: `true`/`false`; numbers, strings and arrays are invalid. */
private fun JsonPrimitive.booleanLiteral(): Boolean? {
    if (isString) return null
    return when (content) {
        "true" -> true
        "false" -> false
        else -> null
    }
}

/**
 * A required JSON string field with a default for a missing key. Missing ->
 * [default]; present but `null` or any non-string type (including a number or
 * boolean, which lenient decoders would coerce) -> `null` (invalid).
 */
internal fun JsonObject.stringFieldOrDefault(name: String, default: String): String? {
    val element = this[name] ?: return default
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.content else null
}

/**
 * A non-negative JSON integer field with a default for a missing key.
 *
 * Only JSON number literals with a plain integer spelling (`0`, `12`, ...) are
 * accepted: quoted numbers, booleans, fractional/exponent literals, negative
 * values and values outside the Int range are all invalid (`null`). This is
 * stricter than `kotlinx.serialization`'s default primitives, which would
 * otherwise accept `"1"` for an `Int` field.
 */
internal fun JsonObject.strictIntFieldOrDefault(name: String, default: Int): Int? {
    val element = this[name] ?: return default
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val raw = primitive.content
    if (raw.isEmpty()) return null
    val digits = if (raw.startsWith("-")) raw.substring(1) else raw
    if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
    val value = raw.toLongOrNull() ?: return null
    if (value < 0L || value > Int.MAX_VALUE.toLong()) return null
    return value.toInt()
}
