package com.simplechat.app.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

/**
 * Strict JSON helpers for the pure-Kotlin chat state machines and derivations
 * (formerly Rust `crates/chat-ui` modules using serde).
 *
 * The former wire protocol used serde's derives:
 * - a missing field with `#[serde(default)]` takes its default;
 * - a present field of the wrong type (including an explicit `null` where the
 *   field is not an `Option`) is a hard error, so a malformed event is rejected
 *   without touching state and a corrupt snapshot falls back to defaults;
 * - unknown fields are ignored for forward compatibility;
 * - quoted numbers / booleans (`"1"`, `"true"`), fractional numbers, negative
 *   unsigned values and values out of the Rust integer range are rejected.
 *
 * `kotlinx.serialization`'s JSON decoder is deliberately not used for event
 * or snapshot decoding: it can coerce quoted primitives and would accept
 * shapes serde never accepted. These helpers reproduce the serde contract
 * explicitly so every rejection case can be locked by pure-JVM tests.
 */

/** Thrown by the strict readers below; callers turn it into `null` / defaults. */
internal class ChatWireException(message: String) : Exception(message)

/** Parses [json] as a JSON object; malformed JSON and non-object roots throw. */
internal fun parseChatJsonObject(json: String): JsonObject {
    val element: JsonElement = try {
        Json.parseToJsonElement(json)
    } catch (failure: Exception) {
        throw ChatWireException("malformed JSON: ${failure.message}")
    }
    return element as? JsonObject ?: throw ChatWireException("expected a JSON object")
}

/** Non-throwing variant: malformed JSON and non-object roots become `null`. */
internal fun parseChatJsonObjectOrNull(json: String): JsonObject? = try {
    Json.parseToJsonElement(json) as? JsonObject
} catch (_: Exception) {
    null
}

private fun JsonElement.chatString(field: String): String {
    if (this is JsonNull) throw ChatWireException("field '$field' must be a string")
    val primitive = this as? JsonPrimitive ?: throw ChatWireException("field '$field' must be a string")
    if (!primitive.isString) throw ChatWireException("field '$field' must be a string")
    return primitive.content
}

private fun JsonElement.chatBoolean(field: String): Boolean {
    if (this is JsonNull) throw ChatWireException("field '$field' must be a boolean")
    val primitive = this as? JsonPrimitive ?: throw ChatWireException("field '$field' must be a boolean")
    if (primitive.isString) throw ChatWireException("field '$field' must be a boolean")
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> throw ChatWireException("field '$field' must be a boolean")
    }
}

private fun JsonElement.chatNumberText(field: String): String {
    if (this is JsonNull) throw ChatWireException("field '$field' must be a number")
    val primitive = this as? JsonPrimitive ?: throw ChatWireException("field '$field' must be a number")
    if (primitive.isString) throw ChatWireException("field '$field' must be a number")
    return primitive.content
}

private val CHAT_SIGNED_INT_LITERAL = Regex("-?(0|[1-9][0-9]*)")
private val CHAT_UNSIGNED_INT_LITERAL = Regex("[0-9]+")
private val CHAT_U64_MAX: BigInteger = BigInteger("18446744073709551615")

/** Required string field: missing, `null` or any non-string value throws. */
internal fun JsonObject.requiredChatString(field: String): String {
    val value = this[field] ?: throw ChatWireException("missing field '$field'")
    return value.chatString(field)
}

/** Optional `Option<String>`: missing and `null` both become `null`. */
internal fun JsonObject.optionalChatStringOrNull(field: String): String? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value.chatString(field)
}

/**
 * Optional `#[serde(default)] String`: missing becomes `""`, while an explicit
 * `null`, number, boolean or array is a type error.
 */
internal fun JsonObject.optionalChatStringDefaultEmpty(field: String): String {
    if (!containsKey(field)) return ""
    return this[field]!!.chatString(field)
}

/** Required bool: missing, `null`, quoted `"true"` and numbers are rejected. */
internal fun JsonObject.requiredChatBoolean(field: String): Boolean {
    val value = this[field] ?: throw ChatWireException("missing field '$field'")
    return value.chatBoolean(field)
}

/** Optional bool (`#[serde(default)]`): missing -> [default]; `null`/wrong type throws. */
internal fun JsonObject.optionalChatBoolean(field: String, default: Boolean = false): Boolean {
    if (!containsKey(field)) return default
    return this[field]!!.chatBoolean(field)
}

/** Required signed 32-bit integer (`i32`): strings, floats and booleans are rejected. */
internal fun JsonObject.requiredChatInt(field: String): Int {
    val raw = (this[field] ?: throw ChatWireException("missing field '$field'")).chatNumberText(field)
    if (!CHAT_SIGNED_INT_LITERAL.matches(raw)) throw ChatWireException("field '$field' must be an integer")
    return raw.toIntOrNull() ?: throw ChatWireException("field '$field' is out of range")
}

/**
 * Required unsigned index (`usize`): a plain non-negative JSON integer within
 * the Kotlin `Int` range; quoted numbers, fractions and negatives are rejected.
 */
internal fun JsonObject.requiredChatUnsignedInt(field: String): Int {
    val raw = (this[field] ?: throw ChatWireException("missing field '$field'")).chatNumberText(field)
    if (!CHAT_UNSIGNED_INT_LITERAL.matches(raw)) {
        throw ChatWireException("field '$field' must be an unsigned integer")
    }
    return raw.toIntOrNull() ?: throw ChatWireException("field '$field' is out of range")
}

/**
 * Optional unsigned 32-bit integer with default `0`; values above `u32::MAX`
 * (the former Rust range) are rejected exactly like serde.
 */
internal fun JsonObject.optionalChatUInt32(field: String, default: Long = 0L): Long {
    if (!containsKey(field)) return default
    val raw = this[field]!!.chatNumberText(field)
    if (!CHAT_UNSIGNED_INT_LITERAL.matches(raw)) {
        throw ChatWireException("field '$field' must be an unsigned integer")
    }
    val value = raw.toLongOrNull() ?: throw ChatWireException("field '$field' is out of range")
    if (value > 0xFFFF_FFFFL) throw ChatWireException("field '$field' is out of range")
    return value
}

/**
 * Optional unsigned 64-bit integer with default `0`.
 *
 * The Kotlin DTO keeps the historical `Long` field, so values above
 * `Long.MAX_VALUE` clamp to `Long.MAX_VALUE`: the former Rust `u64` saturation
 * range is preserved through the saturation boundary. Values above `u64::MAX`,
 * negatives, strings, fractions and booleans are rejected like serde.
 */
internal fun JsonObject.optionalChatUInt64Clamped(field: String, default: Long = 0L): Long {
    if (!containsKey(field)) return default
    val raw = this[field]!!.chatNumberText(field)
    if (!CHAT_UNSIGNED_INT_LITERAL.matches(raw)) {
        throw ChatWireException("field '$field' must be an unsigned integer")
    }
    val value = BigInteger(raw)
    if (value > CHAT_U64_MAX) throw ChatWireException("field '$field' is out of range")
    val max = BigInteger.valueOf(Long.MAX_VALUE)
    return if (value > max) Long.MAX_VALUE else value.toLong()
}

private fun JsonElement.chatStringList(field: String): List<String> {
    val array = this as? JsonArray ?: throw ChatWireException("field '$field' must be an array")
    return array.mapIndexed { index, element -> element.chatString("$field[$index]") }
}

/** Required `Vec<String>`: missing, `null` or non-string elements throw. */
internal fun JsonObject.requiredChatStringArray(field: String): List<String> {
    val value = this[field] ?: throw ChatWireException("missing field '$field'")
    return value.chatStringList(field)
}

/** Optional `Vec<String>` with an empty default; present `null`/wrong type throws. */
internal fun JsonObject.optionalChatStringArray(
    field: String,
    default: List<String> = emptyList(),
): List<String> {
    if (!containsKey(field)) return default
    return this[field]!!.chatStringList(field)
}

/** Required JSON object field. */
internal fun JsonObject.requiredChatObject(field: String): JsonObject {
    val value = this[field] ?: throw ChatWireException("missing field '$field'")
    if (value is JsonNull) throw ChatWireException("field '$field' must be an object")
    return value as? JsonObject ?: throw ChatWireException("field '$field' must be an object")
}

/** Optional `Option<JsonObject>`: missing and `null` become `null`. */
internal fun JsonObject.optionalChatObjectOrNull(field: String): JsonObject? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value as? JsonObject ?: throw ChatWireException("field '$field' must be an object")
}

/** Required array of JSON objects. */
internal fun JsonObject.requiredChatObjectArray(field: String): List<JsonObject> {
    val value = this[field] ?: throw ChatWireException("missing field '$field'")
    if (value is JsonNull) throw ChatWireException("field '$field' must be an array")
    val array = value as? JsonArray ?: throw ChatWireException("field '$field' must be an array")
    return array.mapIndexed { index, element ->
        element as? JsonObject ?: throw ChatWireException("field '$field[$index]' must be an object")
    }
}
