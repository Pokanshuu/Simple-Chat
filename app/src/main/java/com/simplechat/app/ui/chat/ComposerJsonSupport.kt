package com.simplechat.app.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Strict JSON helpers shared by the pure-Kotlin composer / input / viewer /
 * transition state machines (formerly the Rust `chat_ui` modules that used
 * serde's derives for their event and snapshot wire formats).
 *
 * The former wire contract is reproduced explicitly:
 * - a missing field with `#[serde(default)]` takes its default;
 * - a present field of the wrong type (including an explicit `null` where the
 *   field is not an `Option`, and quoted numbers/booleans such as `"1"`/`"true"`)
 *   is a hard error, so a malformed event is rejected without touching state
 *   and a corrupt snapshot falls back to defaults;
 * - unknown fields are ignored for forward compatibility;
 * - non-object roots are rejected (except blank restore input, which is the
 *   default snapshot).
 *
 * `kotlinx.serialization`'s derived decoder is deliberately not used for event
 * or snapshot decoding: it coerces quoted primitives and would accept shapes
 * serde never accepted. Keeping the checks in one place makes the seven state
 * machines short and consistent, and every rejection case is locked by pure-JVM
 * tests.
 */

/** Thrown by the strict readers below; `parse*` functions turn it into `null`. */
internal class ComposerWireException(message: String) : Exception(message)

/** Parses [json] as a JSON object; malformed JSON and non-object roots throw. */
internal fun parseComposerJsonObject(json: String): JsonObject {
    val element: JsonElement = try {
        Json.parseToJsonElement(json)
    } catch (failure: Exception) {
        throw ComposerWireException("malformed JSON: ${failure.message}")
    }
    return element as? JsonObject ?: throw ComposerWireException("expected a JSON object")
}

private fun JsonElement.requireString(field: String): String {
    if (this is JsonNull) throw ComposerWireException("field '$field' must be a string")
    val primitive = this as? JsonPrimitive ?: throw ComposerWireException("field '$field' must be a string")
    if (!primitive.isString) throw ComposerWireException("field '$field' must be a string")
    return primitive.content
}

private fun JsonElement.requireBoolean(field: String): Boolean {
    if (this is JsonNull) throw ComposerWireException("field '$field' must be a boolean")
    val primitive = this as? JsonPrimitive ?: throw ComposerWireException("field '$field' must be a boolean")
    if (primitive.isString) throw ComposerWireException("field '$field' must be a boolean")
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> throw ComposerWireException("field '$field' must be a boolean")
    }
}

private val COMPOSER_UNSIGNED_INT_LITERAL = Regex("[0-9]+")

private fun JsonElement.requireUnsignedInt(field: String): Int {
    if (this is JsonNull) throw ComposerWireException("field '$field' must be an unsigned integer")
    val primitive = this as? JsonPrimitive ?: throw ComposerWireException("field '$field' must be an unsigned integer")
    // Quoted numbers, booleans, fractions, exponents and negatives are rejected.
    if (primitive.isString) throw ComposerWireException("field '$field' must be an unsigned integer")
    val raw = primitive.content
    if (!COMPOSER_UNSIGNED_INT_LITERAL.matches(raw)) {
        throw ComposerWireException("field '$field' must be an unsigned integer")
    }
    // The Kotlin DTOs store these indices as non-negative `Int`; values outside
    // that range cannot be represented and are treated as out of range.
    return raw.toIntOrNull()?.takeIf { it >= 0 }
        ?: throw ComposerWireException("field '$field' is out of range")
}

/** Required JSON string field: missing, `null` or any non-string value throws. */
internal fun JsonObject.composerString(field: String): String {
    val value = this[field] ?: throw ComposerWireException("missing field '$field'")
    return value.requireString(field)
}

/**
 * Optional `Option<String>`: missing and explicit `null` both become `null`;
 * strings are kept verbatim; any other value throws.
 */
internal fun JsonObject.composerStringOrNull(field: String): String? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value.requireString(field)
}

/**
 * Optional `#[serde(default)] String`: missing becomes `""`, while an explicit
 * `null`, number, boolean, array or object is a type error.
 */
internal fun JsonObject.composerStringOrEmpty(field: String): String {
    if (!containsKey(field)) return ""
    return this[field]!!.requireString(field)
}

/** Required bool: missing, `null`, quoted `"true"` and numbers are rejected. */
internal fun JsonObject.composerBoolean(field: String): Boolean {
    val value = this[field] ?: throw ComposerWireException("missing field '$field'")
    return value.requireBoolean(field)
}

/** Optional bool (`#[serde(default)]`): missing -> [default]; `null`/wrong type throws. */
internal fun JsonObject.composerBooleanOrDefault(field: String, default: Boolean = false): Boolean {
    if (!containsKey(field)) return default
    return this[field]!!.requireBoolean(field)
}

/** Optional `Option<bool>`: missing and `null` become `null`; non-booleans throw. */
internal fun JsonObject.composerBooleanOrNull(field: String): Boolean? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value.requireBoolean(field)
}

/** Required unsigned 32-bit index: missing, `null`, quoted/negative/fractional values throw. */
internal fun JsonObject.composerUnsignedInt(field: String): Int {
    val value = this[field] ?: throw ComposerWireException("missing field '$field'")
    return value.requireUnsignedInt(field)
}

/** Optional `Option<u32>`: missing and `null` become `null`; other types throw. */
internal fun JsonObject.composerUnsignedIntOrNull(field: String): Int? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value.requireUnsignedInt(field)
}

/** Required JSON array field; wrong shapes and explicit `null` throw. */
internal fun JsonObject.composerArray(field: String): JsonArray {
    val value = this[field] ?: throw ComposerWireException("missing field '$field'")
    if (value is JsonNull) throw ComposerWireException("field '$field' must be an array")
    return value as? JsonArray ?: throw ComposerWireException("field '$field' must be an array")
}

/** Optional `Option<JsonObject>`: missing and `null` become `null`; other shapes throw. */
internal fun JsonObject.composerObjectOrNull(field: String): JsonObject? {
    if (!containsKey(field)) return null
    val value = this[field]!!
    if (value is JsonNull) return null
    return value as? JsonObject ?: throw ComposerWireException("field '$field' must be an object")
}

/**
 * Optional JSON object map (`#[serde(default)] BTreeMap<String, T>`): missing
 * becomes an empty map; explicit `null` or a non-object root throws; every
 * value must itself be a JSON object (the caller decodes each entry). Map keys
 * are kept verbatim; insertion order is preserved so the caller can re-sort.
 */
internal fun JsonObject.composerObjectMap(field: String): Map<String, JsonObject> {
    if (!containsKey(field)) return emptyMap()
    val value = this[field]!!
    if (value is JsonNull) throw ComposerWireException("field '$field' must be an object")
    val obj = value as? JsonObject ?: throw ComposerWireException("field '$field' must be an object")
    val result = LinkedHashMap<String, JsonObject>(obj.size)
    for ((key, entry) in obj) {
        result[key] = entry as? JsonObject
            ?: throw ComposerWireException("field '$field[$key]' must be an object")
    }
    return result
}
