package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the frozen agent contract codec.
 *
 * The important boundary is that "no contract" (legacy) and "broken contract" are different
 * states: corrupt/unknown-version data must never be silently treated as an unfrozen legacy
 * conversation, because that would re-open every tool.
 */
@Suppress("DEPRECATION") // decode() is exercised only to pin its legacy-compatible behavior
class AgentSessionTest {
    private val full = AgentSessionSnapshot(
        providerId = "DEEPSEEK",
        modelId = "deepseek-flash",
        apiStyleId = "ANTHROPIC",
        enabledToolIds = setOf(
            AgentSessionSnapshot.TOOL_WEB_SEARCH,
            AgentSessionSnapshot.TOOL_IMAGE_GENERATION,
            AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY,
        ),
        createdAt = 1_700_000_000_000L,
    )

    private val validJson = """{"schemaVersion":1,"providerId":"DEEPSEEK","modelId":"deepseek-flash","apiStyleId":"ANTHROPIC","enabledToolIds":["web_search","image_generation","cross_chat_memory"],"createdAt":1700000000000}"""

    private fun validRead(json: String): AgentSessionRead.Valid {
        val read = AgentSessionSnapshot.parse(json)
        assertTrue("expected Valid but was $read", read is AgentSessionRead.Valid)
        return read as AgentSessionRead.Valid
    }

    private fun invalidRead(json: String?): AgentSessionRead.Invalid {
        val read = AgentSessionSnapshot.parse(json)
        assertTrue("expected Invalid for <$json> but was $read", read is AgentSessionRead.Invalid)
        return read as AgentSessionRead.Invalid
    }

    @Test
    fun encodeDecodeRoundTripKeepsFrozenContract() {
        val encoded = AgentSessionSnapshot.encode(full)
        assertTrue(encoded.contains("\"schemaVersion\":1"))

        val snapshot = validRead(encoded).snapshot
        assertEquals(full, snapshot)
        assertEquals(full, AgentSessionSnapshot.decode(encoded))
        assertEquals(AgentSessionSnapshot.SCHEMA_VERSION, snapshot.schemaVersion)
        assertEquals("DEEPSEEK", snapshot.providerId)
        assertEquals("deepseek-flash", snapshot.modelId)
        assertEquals("ANTHROPIC", snapshot.apiStyleId)
        assertEquals(1_700_000_000_000L, snapshot.createdAt)
        assertTrue(snapshot.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
        assertTrue(snapshot.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION))
        assertTrue(snapshot.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY))
        assertFalse(snapshot.allows("web_fetch"))
    }

    @Test
    fun encodeWritesSchemaVersionDefaultsAndEmptyToolSet() {
        val minimal = AgentSessionSnapshot(
            providerId = "P",
            modelId = "M",
            apiStyleId = "OPENAI",
            createdAt = 7L,
        )
        val encoded = AgentSessionSnapshot.encode(minimal)
        assertTrue(encoded.contains("\"schemaVersion\":1"))
        assertTrue(encoded.contains("\"enabledToolIds\":[]"))
        assertEquals(minimal, validRead(encoded).snapshot)
        assertTrue(minimal.enabledToolIds.isEmpty())
        assertFalse(minimal.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
    }

    @Test
    fun nullOrBlankColumnIsLegacy() {
        listOf<String?>(null, "", " ", "\t\n ").forEach { raw ->
            assertSame(AgentSessionRead.Legacy, AgentSessionSnapshot.parse(raw))
            assertNull(AgentSessionSnapshot.decode(raw))
        }
    }

    @Test
    fun malformedAndNonObjectJsonIsInvalidNotLegacy() {
        listOf("{", "{not json}", "not json at all", "null", "[]", "[{}]", "\"text\"", "42", "true").forEach { raw ->
            invalidRead(raw)
            // The deprecated helper still cannot distinguish these from legacy.
            assertNull(raw, AgentSessionSnapshot.decode(raw))
        }
    }

    @Test
    fun requiredIdentityAndFieldTypesAreValidated() {
        invalidRead("{}")
        invalidRead("""{"schemaVersion":1}""")
        invalidRead(validJson.replace("\"providerId\":\"DEEPSEEK\",", ""))
        invalidRead(validJson.replace("\"modelId\":\"deepseek-flash\",", ""))
        invalidRead(validJson.replace("\"apiStyleId\":\"ANTHROPIC\",", ""))
        invalidRead(validJson.replace("[\"web_search\",\"image_generation\",\"cross_chat_memory\"]", "\"web_search\""))
        invalidRead(validJson.replace("[\"web_search\",\"image_generation\",\"cross_chat_memory\"]", "[1]"))
        invalidRead(validJson.replace("1700000000000", "\"not-a-timestamp\""))
    }

    @Test
    fun schemaVersionMustBeExplicitlyOne() {
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":2"))
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":0"))
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":-1"))
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":99"))
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""))
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":true"))
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":1.5"))
        invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":null"))
        // A snapshot written by encode() always carries the field; absence cannot prove schema 1.
        invalidRead(validJson.replace("\"schemaVersion\":1,", ""))

        val unsupported = invalidRead(validJson.replace("\"schemaVersion\":1", "\"schemaVersion\":2"))
        assertTrue(unsupported.reason.contains("schema_version"))
        assertTrue(unsupported.reason.contains("2"))
    }

    @Test
    fun validSnapshotParsesFieldsAndToleratesUnknownKeys() {
        val snapshot = validRead(validJson.replace("}", ",\"futureField\":{\"nested\":1}}")).snapshot
        assertEquals(1, snapshot.schemaVersion)
        assertEquals("DEEPSEEK", snapshot.providerId)
        assertEquals("deepseek-flash", snapshot.modelId)
        assertEquals("ANTHROPIC", snapshot.apiStyleId)
        assertEquals(1_700_000_000_000L, snapshot.createdAt)
        assertEquals(
            setOf("web_search", "image_generation", "cross_chat_memory"),
            snapshot.enabledToolIds,
        )
    }

    @Test
    fun omittedToolSetDefaultsToEmptyWhenSchemaIsValid() {
        val snapshot = validRead(
            """{"schemaVersion":1,"providerId":"P","modelId":"M","apiStyleId":"OPENAI","createdAt":5}""",
        ).snapshot
        assertTrue(snapshot.enabledToolIds.isEmpty())
        assertFalse(snapshot.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
        assertEquals(5L, snapshot.createdAt)
    }

    @Test
    fun failClosedSnapshotPermitsNoToolAndRoundTrips() {
        val closed = AgentSessionSnapshot.failClosed(
            providerId = "DEEPSEEK",
            modelId = "deepseek-flash",
            apiStyleId = "ANTHROPIC",
            createdAt = 9L,
        )
        assertEquals(AgentSessionSnapshot.SCHEMA_VERSION, closed.schemaVersion)
        assertTrue(closed.enabledToolIds.isEmpty())
        assertFalse(closed.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
        assertFalse(closed.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION))
        assertFalse(closed.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY))
        assertEquals(9L, closed.createdAt)

        val parsed = validRead(AgentSessionSnapshot.encode(closed)).snapshot
        assertEquals(closed, parsed)
        assertFalse(parsed.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH))
    }

    @Test
    fun legacyDecodeHelperStillReturnsSnapshotOnlyForValidData() {
        assertEquals(full, AgentSessionSnapshot.decode(validJson))
        assertEquals(full, AgentSessionSnapshot.decode("  $validJson  "))
        assertNull(AgentSessionSnapshot.decode("{}"))
        assertNull(AgentSessionSnapshot.decode("garbage"))
        assertNull(AgentSessionSnapshot.decode(null))
    }
}
