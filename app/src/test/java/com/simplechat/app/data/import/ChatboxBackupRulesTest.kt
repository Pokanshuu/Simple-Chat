package com.simplechat.app.data.import

import com.simplechat.core.chatboxImageKeys
import com.simplechat.core.chatboxIndexResources
import com.simplechat.core.chatboxPlanArchive
import com.simplechat.core.chatboxPlanSession
import com.simplechat.core.chatboxParseSession
import com.simplechat.core.chatboxResolveResources
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract and edge semantics for Rust `chatbox_backup` (Round 220). */
class ChatboxBackupRulesTest {

    @Test
    fun `resource index keeps only images and expands storage keys`() {
        val manifest = """
            {"resources":[
              {"kind":"image","path":"resources/a.png","mimeType":"image/png",
               "originalStorageKeys":["k1","k2"]},
              {"kind":"avatar","path":"resources/avatar.png","originalStorageKeys":["avatar"]},
              {"kind":"image","path":"resources/b.bin","originalStorageKeys":["k3"]}
            ]}
        """.trimIndent()
        val parsed = Json.parseToJsonElement(chatboxIndexResources(manifest)).jsonObject
        assertEquals(
            Json.parseToJsonElement("""{"path":"resources/a.png","mime":"image/png"}"""),
            parsed["k1"],
        )
        assertEquals("resources/b.bin", parsed["k3"]!!.jsonObject["path"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", parsed["k3"]!!.jsonObject["mime"]!!.jsonPrimitive.content)
        assertNull(parsed["avatar"])
    }

    @Test
    fun `image keys are unique and keep first-seen order`() {
        val session = """
            {"messages":[
              {"contentParts":[{"type":"image","storageKey":"k2"},{"type":"text","text":"x"},
                               {"type":"image","storageKey":"k1"}]},
              {"contentParts":[{"type":"image","storageKey":"k2"},{"type":"image","storageKey":"k3"}]}
            ]}
        """.trimIndent()
        val keys = Json.parseToJsonElement(chatboxImageKeys(session)).jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("k2", "k1", "k3"), keys)
    }

    @Test
    fun `copilot object insertion order drives sort order across UniFFI`() {
        val backup = """
            {"format":"chatbox-backup",
             "data":{"copilots":{
               "z":{"name":"First","prompt":"P1"},
               "a":{"id":"a","name":"Second","description":"D2"}
             }},
             "sessions":[{"id":"s1","name":"CopilotOrder",
                          "messages":[{"id":"m1","role":"user","content":"hi"}]}]}
        """.trimIndent()
        val presets = ExternalBackup.parse(backup.toByteArray()).file.presets
        assertEquals(listOf("First", "Second"), presets.map { it.name })
        assertEquals(listOf(0, 1), presets.map { it.sortOrder })
        assertEquals("chatbox-cb-copilot-0", presets[0].id)
        assertEquals("chatbox-a", presets[1].id)
        assertEquals("D2", presets[1].content)
    }

    @Test
    fun `session plan handles ISO dates and null timestamp without created fallback`() {
        val session = """
            {"messages":[
              {"id":"a","role":"user","content":"iso","createdAt":"2024-01-02T03:04:05.678Z"},
              {"id":"b","role":"user","content":"offset","timestamp":"2024-01-02T11:04:05+08:00"},
              {"id":"c","role":"user","content":"null","timestamp":null,"createdAt":1700000000000},
              {"id":"d","role":"assistant","content":"bad","timestamp":"garbage","createdAt":1700000000000}
            ]}
        """.trimIndent()
        val plan = Json.parseToJsonElement(
            chatboxParseSession(session, 4242)!!,
        ).jsonObject
        val messages = plan["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(
            listOf(1_704_164_645_678L, 1_704_164_645_000L, 4242L, 4242L),
            messages.map { it["timestamp"]!!.jsonPrimitive.content.toLong() },
        )
        assertNull(chatboxParseSession("not json", 4242))
    }

    @Test
    fun `missing ids still use Kotlin name UUIDs and ISO min max timestamps`() {
        val session = """
            {"name":"No IDs","messages":[
              {"role":"user","content":"hi","timestamp":"2024-01-02T03:04:05.678Z"},
              {"role":"assistant","content":"yo","timestamp":1700000005000}
            ]}
        """.trimIndent()
        val backup = """{"format":"chatbox-backup","sessions":[$session]}"""
        val conversation = ExternalBackup.parse(backup.toByteArray()).file.conversations.single()

        val rawMessages = Json.parseToJsonElement(session).jsonObject["messages"]!!
            .jsonArray.map { it.jsonObject }
        val expectedSessionId =
            UUID.nameUUIDFromBytes(rawMessages.toString().toByteArray()).toString()
        assertEquals(expectedSessionId, conversation.id)
        assertEquals(
            listOf(
                UUID.nameUUIDFromBytes("$expectedSessionId#0".toByteArray()).toString(),
                UUID.nameUUIDFromBytes("$expectedSessionId#1".toByteArray()).toString(),
            ),
            conversation.messages.map { it.id },
        )
        assertEquals("No IDs", conversation.title)
        assertEquals(1_700_000_005_000L, conversation.createdAt)
        assertEquals(1_704_164_645_678L, conversation.updatedAt)
        assertTrue(conversation.messages.all { it.parentId == "" || it.parentId in conversation.messages.map { m -> m.id } })
        assertEquals("", conversation.messages[0].parentId)
        assertEquals(conversation.messages[0].id, conversation.messages[1].parentId)
    }

    @Test
    fun `archive and resource plans expose routing labels and tolerant resolution`() {
        val archive = Json.parseToJsonElement(
            chatboxPlanArchive(
                """{"manifest":{"format":"chatbox-backup","formatVersion":4,"layout":"rows"},"entries":["sessions/%E4%B8%AD.jsonl","sessions/bad%ZZ.jsonl","sessions/v2.json","resources.jsonl","resources/000000.png"]}""",
            )!!,
        ).jsonObject
        assertEquals("v3", archive["mode"]!!.jsonPrimitive.content)
        assertEquals("4", archive["formatVersionLabel"]!!.jsonPrimitive.content)
        assertEquals("rows", archive["layoutLabel"]!!.jsonPrimitive.content)
        val sessions = archive["sessions"]!!.jsonArray.map { it.jsonObject }
        assertEquals("中", sessions[0]["hintId"]!!.jsonPrimitive.content)
        assertNull(sessions[1]["hintId"]!!.jsonPrimitive.contentOrNull)
        assertEquals("sessions/v2.json", archive["v2Sessions"]!!.jsonArray.single().jsonPrimitive.content)
        assertNull(chatboxPlanArchive("not json"))

        val resolved = Json.parseToJsonElement(
            chatboxResolveResources(
                """{"entries":["resources/000000.png"],"resources":[{"id":"a","path":"file:///tmp/out/resources/000000.png"},{"id":"b","path":"resources%2F000000.png"},{"id":"c","path":"resources/missing.png"}]}""",
            )!!,
        ).jsonObject["resolved"]!!.jsonObject
        assertEquals("resources/000000.png", resolved["a"]!!.jsonObject["entry"]!!.jsonPrimitive.content)
        assertEquals("resources/000000.png", resolved["b"]!!.jsonObject["entry"]!!.jsonPrimitive.content)
        assertNull(resolved["c"]!!.jsonObject["entry"]!!.jsonPrimitive.contentOrNull)

        val plan = Json.parseToJsonElement(
            chatboxPlanSession(
                """{"name":"  ","messages":[{"role":"user","content":"hi","timestamp":7}]}""",
                "[]",
                9,
            )!!,
        ).jsonObject
        assertNull(plan["title"]!!.jsonPrimitive.contentOrNull)
        assertEquals("7", plan["createdAt"]!!.jsonPrimitive.content)
        assertEquals(1, plan["messages"]!!.jsonArray.size)
        assertNull(chatboxPlanSession("not json", "[]", 1))
    }
}
