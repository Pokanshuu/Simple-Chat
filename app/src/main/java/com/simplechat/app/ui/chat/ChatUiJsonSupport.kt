package com.simplechat.app.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

/**
 * Strict JSON readers for the pure-Kotlin chat interaction state machines
 * (P3-8: former Rust `chat_ui::{chat_selection, share_selection, chat_search,
 * path_scroll, share_render}`) — deliberately independent from the other
 * migration helpers so each family can be reviewed and removed on its own.
 *
 * The former wire protocol used `serde`'s derives, and these readers reproduce
 * that contract explicitly (kotlinx's JSON decoder is not used for event or
 * snapshot decoding because it can coerce quoted primitives):
 * - a missing field takes the documented default (only where serde had
 *   `#[serde(default)]` / `Option`); a missing required field is an error;
 * - a present field of the wrong type — including an explicit `null` where the
 *   field is not an `Option` — is a hard error, so a malformed event is
 *   rejected without touching state and a corrupt snapshot falls back to
 *   defaults;
 * - unknown fields are ignored for forward compatibility;
 * - quoted numbers / booleans (`"1"`, `"true"`), booleans where a number is
 *   expected, fractional numbers, negative unsigned values and values outside
 *   the former Rust integer range are rejected;
 * - a snapshot root that is not a JSON object is rejected (serde's positional
 *   struct form `[]` must never silently restore a state).
 */

/** Thrown by the strict readers below; callers turn it into `null` / defaults. */
internal class ChatUiWireException(message: String) : Exception(message)

/** Parses [json] as a JSON object; malformed JSON and non-object roots throw. */
internal fun parseChatUiJsonObject(json: String): JsonObject {
    val element: JsonElement = try {
        Json.parseToJsonElement(json)
    } catch (failure: Exception) {
        throw ChatUiWireException("malformed JSON: ${failure.message}")
    }
    return element as? JsonObject ?: throw ChatUiWireException("expected a JSON object")
}

private fun JsonElement.uiString(field: String): String {
    if (this is JsonNull) throw ChatUiWireException("field '$field' must be a string")
    val primitive = this as? JsonPrimitive ?: throw ChatUiWireException("field '$field' must be a string")
    if (!primitive.isString) throw ChatUiWireException("field '$field' must be a string")
    return primitive.content
}

private fun JsonElement.uiBoolean(field: String): Boolean {
    if (this is JsonNull) throw ChatUiWireException("field '$field' must be a boolean")
    val primitive = this as? JsonPrimitive ?: throw ChatUiWireException("field '$field' must be a boolean")
    if (primitive.isString) throw ChatUiWireException("field '$field' must be a boolean")
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> throw ChatUiWireException("field '$field' must be a boolean")
    }
}

private fun JsonElement.uiNumberText(field: String): String {
    if (this is JsonNull) throw ChatUiWireException("field '$field' must be a number")
    val primitive = this as? JsonPrimitive ?: throw ChatUiWireException("field '$field' must be a number")
    if (primitive.isString) throw ChatUiWireException("field '$field' must be a number")
    return primitive.content
}

private val UI_SIGNED_INT_LITERAL = Regex("-?(0|[1-9][0-9]*)")
private val UI_UNSIGNED_INT_LITERAL = Regex("[0-9]+")
private val UI_U64_MAX: BigInteger = BigInteger("18446744073709551615")

/** Required string field: missing, `null` or any non-string value throws. */
internal fun JsonObject.requiredUiString(field: String): String {
    val value = this[field] ?: throw ChatUiWireException("missing field '$field'")
    return value.uiString(field)
}

/** Optional `Option<String>`: missing and `null` both become `null`; wrong type throws. */
internal fun JsonObject.optionalUiStringOrNull(field: String): String? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value.uiString(field)
}

/**
 * Optional `#[serde(default)] String`: missing becomes `""`, while an explicit
 * `null`, number, boolean or array is a type error.
 */
internal fun JsonObject.optionalUiStringDefaultEmpty(field: String): String {
    if (!containsKey(field)) return ""
    return this[field]!!.uiString(field)
}

/** Required bool: missing, `null`, quoted `"true"` and numbers are rejected. */
internal fun JsonObject.requiredUiBoolean(field: String): Boolean {
    val value = this[field] ?: throw ChatUiWireException("missing field '$field'")
    return value.uiBoolean(field)
}

/** Optional bool (`#[serde(default)]`): missing -> [default]; `null`/wrong type throws. */
internal fun JsonObject.optionalUiBoolean(field: String, default: Boolean = false): Boolean {
    if (!containsKey(field)) return default
    return this[field]!!.uiBoolean(field)
}

/** Required signed 32-bit integer (`i32`): strings, floats and booleans are rejected. */
internal fun JsonObject.requiredUiInt(field: String): Int {
    val raw = (this[field] ?: throw ChatUiWireException("missing field '$field'")).uiNumberText(field)
    if (!UI_SIGNED_INT_LITERAL.matches(raw)) throw ChatUiWireException("field '$field' must be an integer")
    return raw.toIntOrNull() ?: throw ChatUiWireException("field '$field' is out of range")
}

/** Required signed 64-bit integer (`i64`): strings, floats and booleans are rejected. */
internal fun JsonObject.requiredUiLong(field: String): Long {
    val raw = (this[field] ?: throw ChatUiWireException("missing field '$field'")).uiNumberText(field)
    if (!UI_SIGNED_INT_LITERAL.matches(raw)) throw ChatUiWireException("field '$field' must be an integer")
    return raw.toLongOrNull() ?: throw ChatUiWireException("field '$field' is out of range")
}

/** Optional `Option<i64>`: missing and `null` both become `null`; wrong type throws. */
internal fun JsonObject.optionalUiLongOrNull(field: String): Long? {
    if (!containsKey(field)) return null
    return this[field]!!.let { value ->
        if (value is JsonNull) null else {
            val raw = value.uiNumberText(field)
            if (!UI_SIGNED_INT_LITERAL.matches(raw)) throw ChatUiWireException("field '$field' must be an integer")
            raw.toLongOrNull() ?: throw ChatUiWireException("field '$field' is out of range")
        }
    }
}

/**
 * Required unsigned 64-bit integer (`u64`), clamped to the Kotlin `Long` DTO
 * range. The historical DTO keeps `Long`, so values above `Long.MAX_VALUE`
 * clamp to `Long.MAX_VALUE` (the saturation boundary is preserved); values
 * above `u64::MAX`, negatives, strings, fractions and booleans are rejected
 * exactly like serde.
 */
internal fun JsonObject.requiredUiUInt64Clamped(field: String): Long {
    val raw = (this[field] ?: throw ChatUiWireException("missing field '$field'")).uiNumberText(field)
    return raw.toUiUInt64Clamped(field)
}

/** Optional unsigned 64-bit integer (`u64`) with default; see [requiredUiUInt64Clamped]. */
internal fun JsonObject.optionalUiUInt64Clamped(field: String, default: Long = 0L): Long {
    if (!containsKey(field)) return default
    val raw = this[field]!!.uiNumberText(field)
    return raw.toUiUInt64Clamped(field)
}

private fun String.toUiUInt64Clamped(field: String): Long {
    if (!UI_UNSIGNED_INT_LITERAL.matches(this)) {
        throw ChatUiWireException("field '$field' must be an unsigned integer")
    }
    val value = BigInteger(this)
    if (value > UI_U64_MAX) throw ChatUiWireException("field '$field' is out of range")
    val max = BigInteger.valueOf(Long.MAX_VALUE)
    return if (value > max) Long.MAX_VALUE else value.toLong()
}

private fun JsonElement.uiStringList(field: String): List<String> {
    val array = this as? JsonArray ?: throw ChatUiWireException("field '$field' must be an array")
    return array.mapIndexed { index, element -> element.uiString("$field[$index]") }
}

/** Required `Vec<String>`: missing, `null`, non-array or non-string elements throw. */
internal fun JsonObject.requiredUiStringArray(field: String): List<String> {
    val value = this[field] ?: throw ChatUiWireException("missing field '$field'")
    return value.uiStringList(field)
}

/** Optional `Vec<String>` with an empty default; present `null`/wrong type throws. */
internal fun JsonObject.optionalUiStringArray(
    field: String,
    default: List<String> = emptyList(),
): List<String> {
    if (!containsKey(field)) return default
    return this[field]!!.uiStringList(field)
}

/** Required JSON object field. */
internal fun JsonObject.requiredUiObject(field: String): JsonObject {
    val value = this[field] ?: throw ChatUiWireException("missing field '$field'")
    if (value is JsonNull) throw ChatUiWireException("field '$field' must be an object")
    return value as? JsonObject ?: throw ChatUiWireException("field '$field' must be an object")
}

/** Optional `Option<JsonObject>`: missing and `null` become `null`; wrong type throws. */
internal fun JsonObject.optionalUiObjectOrNull(field: String): JsonObject? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value as? JsonObject ?: throw ChatUiWireException("field '$field' must be an object")
}

private fun JsonElement.uiObjectList(field: String): List<JsonObject> {
    val array = this as? JsonArray ?: throw ChatUiWireException("field '$field' must be an array")
    return array.mapIndexed { index, element ->
        element as? JsonObject ?: throw ChatUiWireException("field '$field[$index]' must be an object")
    }
}

/** Required array of JSON objects; missing, `null`, non-array and non-object elements throw. */
internal fun JsonObject.requiredUiObjectArray(field: String): List<JsonObject> {
    val value = this[field] ?: throw ChatUiWireException("missing field '$field'")
    return value.uiObjectList(field)
}

/**
 * Optional `Vec<Struct>` (`#[serde(default)]`): missing -> [default];
 * present `null`/wrong type throws.
 */
internal fun JsonObject.optionalUiObjectArray(
    field: String,
    default: List<JsonObject> = emptyList(),
): List<JsonObject> {
    if (!containsKey(field)) return default
    return this[field]!!.uiObjectList(field)
}

/**
 * Optional `Option<Vec<Struct>>`: missing and `null` become `null`; any other
 * non-array or non-object element throws.
 */
internal fun JsonObject.optionalUiObjectArrayOrNull(field: String): List<JsonObject>? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value.uiObjectList(field)
}

/**
 * Optional `Vec<Value>` (`#[serde(default)]`): missing -> [default]; present
 * `null`/non-array throws, while any JSON element inside the array is kept
 * verbatim (the share timeline only inspects object entries).
 */
internal fun JsonObject.optionalUiValueArray(
    field: String,
    default: List<JsonElement> = emptyList(),
): List<JsonElement> {
    if (!containsKey(field)) return default
    val value = this[field]!!
    if (value is JsonNull) throw ChatUiWireException("field '$field' must be an array")
    val array = value as? JsonArray ?: throw ChatUiWireException("field '$field' must be an array")
    return array
}
