package com.simplechat.app.data.import

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ImportFailure
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chatbox V3 备份（formatVersion=3 / layout=rows）的解析与映射。
 *
 * fixture 在 `android-app/src/test/resources/chatbox-v3/minimal/`，是与官方
 * `packages/chatbox-core/src/backup-v3` 结构一致的最小合成数据：1 个会话、
 * 2 个线程（当前 + 历史）、7 条可导入消息、1 张 68 字节 PNG、1 个缺失图片引用。
 *
 * 覆盖：会话元数据、system 提示词、分支/历史线程、思考/正文、图片（含缺失计数）、
 * Copilot 预设、版本/layout 错误、V2 路由回归，以及 `message.files` 里的图片与
 * provider/model 兜底。
 */
class ChatboxV3BackupTest {

    private val storedSizes = mutableListOf<Int>()

    private fun naming() = ExternalBackup.ImportNaming(
        imageName = { w, h -> "图片-${w}x${h}" },
        imageFallbackName = { "图片" },
        conversationFallbackTitle = { "导入的对话" },
        storeImage = { bytes, _ ->
            storedSizes += bytes.size
            "stored-${bytes.size}.png"
        },
    )

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/chatbox-v3/minimal/$name")) {
            "缺少 fixture：$name"
        }.use { it.readBytes() }

    private val fixtureEntries = listOf(
        "manifest.json",
        "settings.json",
        "copilots.json",
        "session-settings.json",
        "resources.jsonl",
        "sessions/s1.jsonl",
        "complete.json",
        "resources/000000.png",
    )

    private fun zipOf(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun fixtureZip(exclude: Set<String> = emptySet()): ByteArray =
        zipOf(fixtureEntries.filterNot { it in exclude }.associateWith { fixture(it) })

    private fun parseFixture(): ExternalBackup.Parsed = ExternalBackup.parse(fixtureZip(), naming = naming())

    private fun minimalManifest(version: Int, layout: String): ByteArray = """
        {
          "format": "chatbox-backup",
          "formatVersion": $version,
          "layout": "$layout",
          "archiveId": "error-fixture",
          "createdAt": "2026-12-30T12:00:00.000Z",
          "producer": "fixture",
          "selection": { "sessions": true, "settings": false, "copilots": false, "credentials": false }
        }
    """.trimIndent().toByteArray()

    // ── 正常路径 ──────────────────────────────────────────

    @Test
    fun `parses the v3 zip fixture into one conversation`() {
        val parsed = parseFixture()

        assertEquals(ExternalBackup.Source.CHATBOX, parsed.source)
        assertEquals(1, parsed.expected)
        assertEquals(1, parsed.file.conversations.size)
        assertTrue(parsed.failures.isEmpty())
        assertEquals(1, parsed.droppedImages)

        val conversation = parsed.file.conversations.single()
        assertEquals("s1", conversation.id)
        assertEquals("灯塔与雾", conversation.title)
        assertEquals("CREATIVE", conversation.mode)
        assertEquals("DEEPSEEK", conversation.provider)
        assertEquals("deepseek-chat", conversation.model)
        assertEquals("你是冷静的叙述者。", conversation.systemPrompt)
        assertTrue(conversation.pinned)
        assertEquals(9_000L, conversation.pinnedAt)
        assertEquals(900L, conversation.createdAt)
        assertEquals(9_000L, conversation.updatedAt)
        assertTrue(conversation.memoryEnabled)
        assertTrue(conversation.enabledPresetIds.isEmpty())
    }

    @Test
    fun `restores branches and historical threads without breaking the active path`() {
        val conversation = parseFixture().file.conversations.single()
        val byId = conversation.messages.associateBy { it.id }

        // 顺序是整棵树的先序；m0(system)、m5(空) 不导入。
        assertEquals(listOf("m1", "m2", "m3", "m4", "m2b", "m6", "m7"), conversation.messages.map { it.id })
        assertEquals(
            listOf("user", "assistant", "user", "assistant", "assistant", "user", "assistant"),
            conversation.messages.map { it.role },
        )

        // 当前线程：m0(system) 被去掉后，m1 成为根；m1 下 m2/m2b 是兄弟版本。
        val m1 = byId.getValue("m1")
        val m2 = byId.getValue("m2")
        val m2b = byId.getValue("m2b")
        assertEquals("", m1.parentId)
        assertEquals(0, m1.variantIndex)
        assertEquals("m1", m2.parentId)
        assertEquals("m1", m2b.parentId)
        assertEquals(0, m2.variantIndex)
        assertEquals(1, m2b.variantIndex)
        assertTrue(m2.active)
        assertFalse(m2b.active)

        // m2 → m3 → m4 是 activeChildId 指定的路径；m5 空消息被跳过，不影响 m3/m4 的父链。
        val m3 = byId.getValue("m3")
        val m4 = byId.getValue("m4")
        assertEquals("m2", m3.parentId)
        assertEquals("m3", m4.parentId)
        assertTrue(m3.active)
        assertTrue(m4.active)
        assertTrue(byId.getValue("m1").active)
        assertTrue(byId.getValue("m2").active)

        // 历史线程并入同一会话：根级变体，active 但 variantIndex 排在当前线程之后。
        val m6 = byId.getValue("m6")
        val m7 = byId.getValue("m7")
        assertEquals("", m6.parentId)
        assertEquals(1, m6.variantIndex)
        assertTrue(m6.active)
        assertTrue(m7.active)
        assertEquals("m6", m7.parentId)

        // system / tool / 空消息不混进对话流。
        assertFalse(byId.containsKey("m0"))
        assertFalse(byId.containsKey("m5"))
    }

    @Test
    fun `maps text, reasoning, model and image attachments`() {
        val parsed = parseFixture()
        val conversation = parsed.file.conversations.single()
        val byId = conversation.messages.associateBy { it.id }

        val m2 = byId.getValue("m2")
        assertEquals("海雾漫上灯塔。", m2.content)
        assertEquals("先确定意象", m2.reasoning)
        assertEquals("deepseek-chat", m2.model)
        assertTrue(m2.attachments.isEmpty())

        val m2b = byId.getValue("m2b")
        assertEquals("另一种写法：雾像潮水。", m2b.content)
        assertEquals("deepseek-reasoner", m2b.model)

        val attachment = byId.getValue("m3").attachments.single()
        assertEquals(Attachment.Kind.IMAGE, attachment.kind)
        assertEquals("图片-1x1", attachment.name)
        assertEquals("image/png", attachment.mime)
        assertEquals("stored-68.png", attachment.path)
        assertEquals("", attachment.data)
        assertEquals(1, attachment.width)
        assertEquals(1, attachment.height)
        assertFalse(attachment.remoteImage)
        assertEquals(listOf(68), storedSizes)

        // 索引里没有 picture:missing：正文保留、图片记入 droppedImages，不伪造空图。
        val m4 = byId.getValue("m4")
        assertEquals("灯灭了。", m4.content)
        assertTrue(m4.attachments.isEmpty())
        assertEquals(1, parsed.droppedImages)
    }

    @Test
    fun `maps copilots to presets and warns about unmapped v3 fields`() {
        val parsed = parseFixture()

        val preset = parsed.file.presets.single()
        assertEquals("chatbox-c1", preset.id)
        assertEquals("冷静叙述", preset.name)
        assertEquals("保持克制，多用短句。", preset.content)
        assertEquals(0, preset.sortOrder)

        assertEquals(listOf(R.string.warn_chatbox_v3_limited), parsed.warnings.map { it.resId })
    }

    @Test
    fun `reads the v3 archive through the file entry point`() {
        val file = File.createTempFile("chatbox-v3-", ".zip")
        val scratch = File(System.getProperty("java.io.tmpdir"), "chatbox-v3-scratch-${System.nanoTime()}")
        try {
            file.writeBytes(fixtureZip())
            scratch.mkdirs()
            val parsed = ExternalBackup.parse(file, scratch, naming = naming())
            assertEquals("灯塔与雾", parsed.file.conversations.single().title)
            assertEquals("s1", parsed.file.conversations.single().id)
        } finally {
            file.delete()
            scratch.deleteRecursively()
        }
    }

    @Test
    fun `keeps v2 zips on the legacy parser path`() {
        val manifest = """
            {
              "format": "chatbox-backup",
              "formatVersion": 2,
              "sessions": [ { "path": "sessions/s1/session.json" } ]
            }
        """.trimIndent()
        val session = """
            {
              "id": "legacy-1",
              "name": "旧版备份",
              "messages": [
                { "id": "u1", "role": "user", "content": "旧格式的问题", "timestamp": 1700000000000 },
                { "id": "a1", "role": "assistant", "content": "旧格式的回答", "timestamp": 1700000001000 }
              ]
            }
        """.trimIndent()
        val parsed = ExternalBackup.parse(
            zipOf(
                mapOf(
                    "manifest.json" to manifest.toByteArray(),
                    "sessions/s1/session.json" to session.toByteArray(),
                ),
            ),
            naming = naming(),
        )

        val conversation = parsed.file.conversations.single()
        assertEquals("legacy-1", conversation.id)
        assertEquals("旧版备份", conversation.title)
        assertEquals(listOf("u1", "a1"), conversation.messages.map { it.id })
        assertEquals(listOf("旧格式的问题", "旧格式的回答"), conversation.messages.map { it.content })
    }

    // ── 容错 / 错误提示 ───────────────────────────────────

    @Test
    fun `v3 text still imports when the resource index is missing`() {
        val parsed = ExternalBackup.parse(fixtureZip(exclude = setOf("resources.jsonl")), naming = naming())
        val conversation = parsed.file.conversations.single()

        assertEquals(1, parsed.expected)
        assertEquals(7, conversation.messages.size)
        assertEquals(2, parsed.droppedImages)
        assertTrue(conversation.messages.none { it.attachments.isNotEmpty() })
        assertEquals("海雾漫上灯塔。", conversation.messages.first { it.id == "m2" }.content)
    }

    @Test
    fun `maps image files and falls back to message provider and model`() {
        val rows = listOf(
            """{"type":"session","session":{"id":"f1","name":"文件图","activeThreadId":"f-t"}}""",
            """{"type":"thread","thread":{"sessionId":"f1","threadId":"f-t","threadOrder":-1,"name":null,"createdAt":1,"rootMessageId":"u1","compactionPoints":[]}}""",
            """{"type":"message","message":{"sessionId":"f1","threadId":"f-t","messageId":"u1","parentMessageId":null,"activeChildId":"a1","siblingOrder":0,"kind":"message","createdAt":10,"updatedAt":10,"branchId":null,"message":{"id":"u1","role":"user","contentParts":[{"type":"text","text":"看图"}],"files":[{"id":"file1","name":"photo.png","fileType":"image/png","storageKey":"file:img"},{"id":"file2","name":"notes.txt","fileType":"text/plain","storageKey":"file:doc"}]}}}""",
            """{"type":"message","message":{"sessionId":"f1","threadId":"f-t","messageId":"a1","parentMessageId":"u1","activeChildId":null,"siblingOrder":0,"kind":"message","createdAt":20,"updatedAt":20,"branchId":null,"message":{"id":"a1","role":"assistant","aiProvider":"openai","modelId":"gpt-x","contentParts":[{"type":"text","text":"看到了"}]}}}""",
        ).joinToString("\n")
        val parsed = ExternalBackup.parse(
            zipOf(
                mapOf(
                    "manifest.json" to fixture("manifest.json"),
                    "sessions/f1.jsonl" to rows.toByteArray(),
                    "resources.jsonl" to
                        """{"type":"resource","resourceId":"file:img","path":"resources/000000.png","mimeType":"image/png","contentType":"binary","size":68}"""
                            .toByteArray(),
                    "resources/000000.png" to fixture("resources/000000.png"),
                ),
            ),
            naming = naming(),
        )

        val conversation = parsed.file.conversations.single()
        assertEquals("OPENAI", conversation.provider)
        assertEquals("gpt-x", conversation.model)
        assertEquals(listOf("u1", "a1"), conversation.messages.map { it.id })

        val attachment = conversation.messages.first().attachments.single()
        assertEquals(Attachment.Kind.IMAGE, attachment.kind)
        assertEquals("image/png", attachment.mime)
        assertEquals("stored-68.png", attachment.path)
        assertEquals("gpt-x", conversation.messages.last().model)
        assertTrue(parsed.failures.isEmpty())
    }

    @Test
    fun `rejects an unsupported formatVersion with a precise message`() {
        val error = assertThrows(AppTextException::class.java) {
            ExternalBackup.parse(zipOf(mapOf("manifest.json" to minimalManifest(version = 4, layout = "rows"))))
        }
        assertEquals(R.string.err_chatbox_backup_unsupported, error.text.resId)
        assertEquals(listOf<Any>("4", "rows"), error.text.args)
    }

    @Test
    fun `rejects a v3 manifest with an unknown layout`() {
        val error = assertThrows(AppTextException::class.java) {
            ExternalBackup.parse(zipOf(mapOf("manifest.json" to minimalManifest(version = 3, layout = "flat"))))
        }
        assertEquals(R.string.err_chatbox_backup_unsupported, error.text.resId)
        assertEquals(listOf<Any>("3", "flat"), error.text.args)
    }

    @Test
    fun `rejects a bare v3 manifest json and points at the zip`() {
        val error = assertThrows(AppTextException::class.java) {
            ExternalBackup.parse(minimalManifest(version = 3, layout = "rows"))
        }
        assertEquals(R.string.err_chatbox_v3_zip_only, error.text.resId)
    }

    @Test
    fun `rejects a v3 manifest-only zip without sessions`() {
        val error = assertThrows(AppTextException::class.java) {
            ExternalBackup.parse(zipOf(mapOf("manifest.json" to minimalManifest(version = 3, layout = "rows"))))
        }
        assertEquals(R.string.err_no_sessions, error.text.resId)
    }

    // ── P0-4：文件名百分号解码、入口失败分类、资源路径解析、V2 映射树 ──

    @Test
    fun `decodes a url-encoded session file name and falls back to title and message time`() {
        val rows = listOf(
            """{"type":"session","session":{"id":"","name":"   ","activeThreadId":"t"},"meta":{"sortOrder":0}}""",
            """{"type":"thread","thread":{"sessionId":"x","threadId":"t","threadOrder":-1,"rootMessageId":"m1"}}""",
            """{"type":"message","message":{"threadId":"t","messageId":"m1","parentMessageId":null,"activeChildId":null,"siblingOrder":0,"createdAt":120,"message":{"id":"m1","role":"user","contentParts":[{"type":"text","text":"hi"}]}}}""",
        ).joinToString("\n")
        val parsed = ExternalBackup.parse(
            zipOf(
                mapOf(
                    "manifest.json" to fixture("manifest.json"),
                    "sessions/%E4%B8%AD%E6%96%87%20id.jsonl" to rows.toByteArray(),
                ),
            ),
            naming = naming(),
        )
        val conversation = parsed.file.conversations.single()
        // hintId 来自文件名解码；name 空白 -> 本地化兜底标题；无 meta -> 最早消息时间。
        assertEquals("中文 id", conversation.id)
        assertEquals("导入的对话", conversation.title)
        assertEquals(120L, conversation.createdAt)
        assertEquals(120L, conversation.updatedAt)
        assertEquals(1, parsed.expected)
        assertTrue(parsed.failures.isEmpty())
    }

    @Test
    fun `invalid percent-encoded session names become unreadable failures`() {
        val valid = listOf(
            """{"type":"session","session":{"id":"ok","name":"Valid","activeThreadId":"t"}}""",
            """{"type":"message","message":{"threadId":"t","messageId":"m1","parentMessageId":null,"siblingOrder":0,"createdAt":5,"message":{"id":"m1","role":"user","contentParts":[{"type":"text","text":"hi"}]}}}""",
        ).joinToString("\n")
        val noId = """{"type":"session","session":{"name":"No id"}}"""
        val parsed = ExternalBackup.parse(
            zipOf(
                mapOf(
                    "manifest.json" to fixture("manifest.json"),
                    "sessions/ok.jsonl" to valid.toByteArray(),
                    "sessions/bad%ZZ.jsonl" to noId.toByteArray(),
                ),
            ),
            naming = naming(),
        )
        assertEquals(2, parsed.expected)
        assertEquals(listOf("ok"), parsed.file.conversations.map { it.id })
        val failure = parsed.failures.single()
        assertEquals(ImportFailure.Reason.UNREADABLE, failure.reason)
        // 非法百分号编码 -> hint 为 null，且没有 session 头 id 可兜底。
        assertNull(failure.reference)
    }

    @Test
    fun `resolves resources through file urls and percent-encoded paths`() {
        val resources = """{"type":"resource","resourceId":"picture:img1","path":"file:///tmp/export/resources%2Fnested%2F000000.png","mimeType":"image/png","contentType":"binary","size":68}"""
        val parsed = ExternalBackup.parse(
            zipOf(
                mapOf(
                    "manifest.json" to fixture("manifest.json"),
                    "sessions/s1.jsonl" to fixture("sessions/s1.jsonl"),
                    "resources.jsonl" to resources.toByteArray(),
                    "resources/nested/000000.png" to fixture("resources/000000.png"),
                ),
            ),
            naming = naming(),
        )
        val attachment = parsed.file.conversations.single().messages.first { it.id == "m3" }.attachments.single()
        assertEquals("image/png", attachment.mime)
        assertEquals("stored-68.png", attachment.path)
        // 只有 picture:missing 仍缺失；file URL 的 img1 已被解析。
        assertEquals(1, parsed.droppedImages)
    }

    @Test
    fun `v2 mapped plan resolves fallbacks and tolerant image resources`() {
        val manifest = """
            {
              "format": "chatbox-backup",
              "formatVersion": 2,
              "resources": [
                { "kind": "image", "path": "file:///tmp/export/resources/v2.png", "mimeType": "image/png", "originalStorageKeys": ["k1"] }
              ]
            }
        """.trimIndent()
        val session = """
            {
              "name": "",
              "messages": [
                { "role": "user", "content": "look", "contentParts": [ { "type": "image", "storageKey": "k1" } ], "timestamp": 20 },
                { "role": "assistant", "contentParts": [ { "type": "image", "storageKey": "gone" } ], "timestamp": 30 },
                { "role": "assistant", "content": "done", "timestamp": 10 }
              ]
            }
        """.trimIndent()
        val parsed = ExternalBackup.parse(
            zipOf(
                mapOf(
                    "manifest.json" to manifest.toByteArray(),
                    "sessions/s1/session.json" to session.toByteArray(),
                    "resources/v2.png" to fixture("resources/000000.png"),
                ),
            ),
            naming = naming(),
        )
        val conversation = parsed.file.conversations.single()
        // 空 name -> 本地化标题；纯图消息里 gone 缺失被丢弃并计入 droppedImages；
        // 保留消息重新连成线性链（uuid fallback 仍按原始消息序号）。
        assertEquals("导入的对话", conversation.title)
        assertEquals(2, conversation.messages.size)
        assertEquals(listOf("look", "done"), conversation.messages.map { it.content })
        assertEquals("", conversation.messages[0].parentId)
        assertEquals(conversation.messages[0].id, conversation.messages[1].parentId)
        assertTrue(conversation.messages.all { it.active && it.variantIndex == 0 })
        assertEquals("image/png", conversation.messages[0].attachments.single().mime)
        assertEquals(10L, conversation.createdAt)
        // 时间只聚合保留消息（被丢弃的纯图消息 timestamp=30 不计入）。
        assertEquals(20L, conversation.updatedAt)
        assertEquals(1, parsed.droppedImages)
    }
}
