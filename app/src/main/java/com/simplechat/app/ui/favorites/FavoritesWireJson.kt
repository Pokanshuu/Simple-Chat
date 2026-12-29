package com.simplechat.app.ui.favorites

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

/**
 * Strict JSON readers shared by the pure-Kotlin favorites state machines.
 *
 * The former Rust modules used serde with `#[serde(default)]`:
 * - a missing field takes its default;
 * - a present field of the wrong type (including an explicit `null` where the
 *   field is not an `Option`) is a hard error, so the whole restore falls back
 *   to defaults and a malformed event is rejected without touching state;
 * - unknown fields are ignored for forward compatibility.
 *
 * These helpers reproduce that contract. They are internal and pure JVM (no
 * Android, no Compose, no native library) so the state-machine tests can lock
 * every wire shape and every rejection case.
 */
internal class FavoritesWireException(message: String) : Exception(message)

/** Parses [json] as a JSON object; malformed JSON and non-object roots throw. */
internal fun parseFavoritesJsonObject(json: String): JsonObject {
    val element: JsonElement = try {
        Json.Default.parseToJsonElement(json)
    } catch (failure: Exception) {
        throw FavoritesWireException("malformed JSON: ${failure.message}")
    }
    return element as? JsonObject ?: throw FavoritesWireException("expected a JSON object")
}

private fun primitiveOf(value: JsonElement, field: String): JsonPrimitive {
    if (value is JsonPrimitive && value !is JsonNull) {
        return value
    }
    throw FavoritesWireException("field '$field' has the wrong type")
}

private fun stringOf(value: JsonElement, field: String): String {
    val primitive = primitiveOf(value, field)
    if (!primitive.isString) {
        throw FavoritesWireException("field '$field' must be a string")
    }
    return primitive.content
}

private fun booleanOf(value: JsonElement, field: String): Boolean {
    val primitive = primitiveOf(value, field)
    if (primitive.isString) {
        throw FavoritesWireException("field '$field' must be a boolean")
    }
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> throw FavoritesWireException("field '$field' must be a boolean")
    }
}

private val INTEGER_LITERAL = Regex("-?(0|[1-9][0-9]*)")
private val UNSIGNED_LITERAL = Regex("[0-9]+")

private fun longOf(value: JsonElement, field: String): Long {
    val primitive = primitiveOf(value, field)
    if (primitive.isString || !INTEGER_LITERAL.matches(primitive.content)) {
        throw FavoritesWireException("field '$field' must be an integer")
    }
    return primitive.content.toLongOrNull()
        ?: throw FavoritesWireException("field '$field' is out of range")
}

/** Required string field: missing or `null` is rejected. */
internal fun JsonObject.requiredString(field: String): String {
    val value = this[field] ?: throw FavoritesWireException("missing field '$field'")
    return stringOf(value, field)
}

/** Optional `Option<String>` field: missing and `null` both become `null`. */
internal fun JsonObject.optionalStringOrNull(field: String): String? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return stringOf(value, field)
}

/**
 * Optional `#[serde(default)] String` field: missing becomes `""`, while an
 * explicit `null` is a type error (it is not an `Option` in the former wire
 * structs).
 */
internal fun JsonObject.optionalStringDefaultEmpty(field: String): String {
    if (!containsKey(field)) return ""
    return requiredString(field)
}

/** Optional bool with serde default `false`; a present `null`/string is rejected. */
internal fun JsonObject.optionalBoolean(field: String): Boolean {
    if (!containsKey(field)) return false
    return booleanOf(this[field]!!, field)
}

/** Required bool (`setNameError.value`); missing, `null` or wrong type is rejected. */
internal fun JsonObject.requiredBoolean(field: String): Boolean {
    val value = this[field] ?: throw FavoritesWireException("missing field '$field'")
    return booleanOf(value, field)
}

private fun stringArray(value: JsonElement, field: String): List<String> {
    val array = value as? JsonArray ?: throw FavoritesWireException("field '$field' must be an array")
    return array.mapIndexed { index, item -> stringOf(item, "$field[$index]") }
}

/**
 * Optional `Vec<String>` with serde default `[]`: missing becomes empty; a
 * present `null`, wrong type or non-string array element is rejected.
 */
internal fun JsonObject.optionalStringArray(field: String): List<String> {
    if (!containsKey(field)) return emptyList()
    return stringArray(this[field]!!, field)
}

/** Required `Vec<String>` (`setChecked.ids`); missing or wrong type is rejected. */
internal fun JsonObject.requiredStringArray(field: String): List<String> {
    val value = this[field] ?: throw FavoritesWireException("missing field '$field'")
    return stringArray(value, field)
}

/** Optional `Option<Vec<String>>`: missing and `null` both become `null`. */
internal fun JsonObject.optionalStringArrayOrNull(field: String): List<String>? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return stringArray(value, field)
}

/** Optional `Option<JsonObject>`: missing and `null` both become `null`. */
internal fun JsonObject.optionalObjectOrNull(field: String): JsonObject? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value as? JsonObject ?: throw FavoritesWireException("field '$field' must be an object")
}

/** Required array of objects (`favorites`, `folders`, `memberships`). */
internal fun JsonObject.requiredObjectArray(field: String): List<JsonObject> {
    val value = this[field] ?: throw FavoritesWireException("missing field '$field'")
    val array = value as? JsonArray ?: throw FavoritesWireException("field '$field' must be an array")
    return array.mapIndexed { index, item ->
        item as? JsonObject ?: throw FavoritesWireException("field '$field[$index]' must be an object")
    }
}

/** Required signed 64-bit integer (favorites view timestamps). */
internal fun JsonObject.requiredLong(field: String): Long {
    val value = this[field] ?: throw FavoritesWireException("missing field '$field'")
    return longOf(value, field)
}

/**
 * Optional `u64` search generation with serde default `0`.
 *
 * The Kotlin DTO keeps the historical `Long` field. Negative values, strings,
 * fractional numbers and `null` are rejected exactly like serde's `u64`; values
 * above `Long.MAX_VALUE` (the former Rust range extends to `u64::MAX`) clamp to
 * `Long.MAX_VALUE` so saturation semantics survive the port.
 */
internal fun JsonObject.optionalUnsignedGeneration(field: String, default: Long): Long {
    if (!containsKey(field)) return default
    val primitive = primitiveOf(this[field]!!, field)
    if (primitive.isString || !UNSIGNED_LITERAL.matches(primitive.content)) {
        throw FavoritesWireException("field '$field' must be an unsigned integer")
    }
    val parsed = BigInteger(primitive.content)
    val max = BigInteger.valueOf(Long.MAX_VALUE)
    return if (parsed > max) Long.MAX_VALUE else parsed.toLong()
}
