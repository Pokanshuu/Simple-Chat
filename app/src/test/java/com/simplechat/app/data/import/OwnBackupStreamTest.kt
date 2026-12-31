package com.simplechat.app.data.import

import com.simplechat.app.data.*
import java.io.File
import java.io.StringReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OwnBackupStreamTest {
    @Test fun `rollback only removes new files including those created before message decode fails`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("own-rollback-").toFile()
        val removed = mutableListOf<String>()
        val naming = ExternalBackup.ImportNaming(storeImageStream = { input, _ -> input.readBytes(); "new.png" },
            discardImage = { removed += it })
        val raw = """{"format":"simplechat-backup","version":2,"conversations":[
            {"id":"c","title":"x","mode":"CREATIVE","createdAt":1,"updatedAt":1,"messages":[
                {"id":"a","role":"user","content":"x","createdAt":1,"attachments":[
                    {"kind":"IMAGE","name":"old","data":"","path":"existing.png"}]},
                {"id":"b","createdAt":2,"attachments":[
                    {"kind":"IMAGE","name":"new","mime":"image/png","data":"AQID"}]}
            ]}]}"""
        try {
            val stream = OwnBackupStream.open({ StringReader(raw) }, dir, naming) { error("unexpected scan failure") }
            stream.forEachSession { session ->
                assertTrue(runCatching { session.forEachMessage { } }.isFailure)
                session.discard()
            }
            assertEquals(listOf("new.png"), removed)
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally { dir.delete() }
    }
    @Test
    fun `file streamed backup restores all branches presets empty sessions and attachment bytes`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("own-stream-").toFile()
        val file = File(dir, "backup.json")
        val headers = listOf(
            BackupConversation("c", "Title", "CREATIVE", createdAt = 1, updatedAt = 2, enabledPresetIds = listOf("p")),
            BackupConversation("empty", "Empty", "CREATIVE", createdAt = 1, updatedAt = 2),
        )
        val bytes = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val image = Attachment(Attachment.Kind.IMAGE, "image", "image/png", "", path = "source-file")
        val message = BackupMessage("m", role = "user", content = "中文😀\u0000", createdAt = 3, attachments = listOf(image))
        val presets = listOf(BackupPreset("p", "Preset", "Body", 0, 1))
        try {
            file.writer().buffered().use { writer ->
                writeBackupStream(writer, 5, headers, presets, attachmentSource = { bytes.inputStream() }) { id, sink ->
                    if (id == "c") sink(message)
                }
            }
            var restoredBytes = ByteArray(0)
            val naming = ExternalBackup.ImportNaming(storeImageStream = { input, _ -> restoredBytes = input.readBytes(); "restored-file" })
            val failures = mutableListOf<ImportFailure>()
            val stream = OwnBackupStream.open({ file.reader() }, dir, naming) { failures += it }
            assertEquals(2, stream.expected)
            assertEquals(presets, stream.presets)
            val received = mutableListOf<BackupMessage>()
            var windows = 0
            stream.forEachSession { session ->
                windows++
                session.forEachMessage { received += it }
            }
            assertEquals(2, windows)
            assertEquals(message.copy(attachments = listOf(image.copy(path = "restored-file"))), received.single())
            assertArrayEquals(bytes, restoredBytes)
            assertTrue(failures.isEmpty())
            assertEquals(listOf("backup.json"), dir.listFiles()!!.map { it.name })
        } finally { dir.listFiles()?.forEach { it.delete() }; dir.delete() }
    }

    @Test
    fun `stream carries favorite folders and favorites`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("own-stream-favorites-").toFile()
        val file = File(dir, "backup.json")
        val folders = listOf(BackupFavoriteFolder("default", "收藏", 0, 1, 2))
        val favorite = BackupFavorite(
            id = "fav",
            messageId = "m",
            conversationId = "c",
            conversationTitle = "会话",
            role = "user",
            content = "正文",
            preview = "正文",
            note = "备注",
            messageCreatedAt = 3,
            createdAt = 4,
            folderIds = listOf("default"),
        )
        try {
            file.writer().buffered().use { writer ->
                writeBackupStream(
                    writer, 5, emptyList(), emptyList(),
                    favoriteFolders = folders,
                    favorites = listOf(favorite),
                ) { _, _ -> }
            }
            val stream = OwnBackupStream.open({ file.reader() }, dir) { error("unexpected scan failure") }
            assertEquals(folders, stream.favoriteFolders)
            assertEquals(listOf(favorite), stream.favorites)
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun `wrong backup version fails instead of importing an empty history`() {
        val raw = """{"format":"simplechat-backup","version":1,"conversations":[],"presets":[]}"""
        val dir = java.nio.file.Files.createTempDirectory("own-version-").toFile()
        try {
            assertTrue(runCatching { OwnBackupStream.open({ StringReader(raw) }, dir) { } }.isFailure)
        } finally { dir.delete() }
    }

    @Test
    fun `gate messages and format probe keep the old open wording`() {
        val dir = java.nio.file.Files.createTempDirectory("own-gate-").toFile()
        try {
            fun failure(raw: String) = runCatching {
                OwnBackupStream.open({ StringReader(raw) }, dir) { }
            }.exceptionOrNull()?.message

            // 旧 `OwnBackupStream.open` 的两句英文文案（Rust gate 给出）。
            assertEquals("Unrecognized backup format", failure("""{"format":"chatbox-backup","version":2,"conversations":[]}"""))
            assertEquals("Unrecognized backup format", failure("""{"version":2,"conversations":[]}"""))
            assertEquals("Unsupported backup version 1 (expected 2)", failure("""{"format":"simplechat-backup","version":1,"conversations":[]}"""))
            assertEquals("Unsupported backup version -1 (expected 2)", failure("""{"format":"simplechat-backup","version":"two","conversations":[]}"""))
            assertEquals("Unsupported backup version -1 (expected 2)", failure("""{"format":"simplechat-backup","version":2.0,"conversations":[]}"""))

            // 旧备份没有 version 字段时按当前版本 2 处理；presets/favorites 缺省为空。
            val legacy = OwnBackupStream.open({ StringReader("""{"format":"simplechat-backup","conversations":[]}""") }, dir) { }
            assertEquals(0, legacy.expected)
            assertTrue(legacy.presets.isEmpty() && legacy.favoriteFolders.isEmpty() && legacy.favorites.isEmpty())

            // 非 ZIP 的 format 探测也走 Rust gate：只认 `simplechat-backup`，版本在 open 里再门。
            assertTrue(OwnBackupStream.isOwnFormat { StringReader("""{"format":"simplechat-backup","version":1,"conversations":[]}""") })
            assertTrue(OwnBackupStream.isOwnFormat { StringReader("""{"version":99,"conversations":[],"format":"simplechat-backup"}""") })
            assertFalse(OwnBackupStream.isOwnFormat { StringReader("""{"format":"chatbox-backup","version":2}""") })
            assertFalse(OwnBackupStream.isOwnFormat { StringReader("""{"version":2}""") })
            // 非 JSON / 坏 JSON / format 值本身坏掉：探测返回 false，不抛（调用方转外部备份分支）。
            assertFalse(OwnBackupStream.isOwnFormat { StringReader("not json") })
            assertFalse(OwnBackupStream.isOwnFormat { StringReader("""{"format":oops}""") })
            assertFalse(OwnBackupStream.isOwnFormat { StringReader("""{"format":"simplechat-backup""") })
            assertFalse(OwnBackupStream.isOwnFormat { StringReader("") })
        } finally { dir.delete() }
    }

    @Test
    fun `old backup without newer fields loads with defaults through the stream`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("own-legacy-").toFile()
        // 上一版备份：没有 provider/model/compactions/memoryEnabled/agentSession，
        // 消息没有 attachments/reasoning/status/timeline/...，顶层没有 presets/favorites。
        val raw = """{"format":"simplechat-backup","version":2,"exportedAt":9,"conversations":[
            {"id":"c","title":"旧会话","mode":"CREATIVE","createdAt":1,"updatedAt":2,"messages":[
                {"id":"m","role":"user","content":"旧正文","createdAt":3},
                {"id":"a","parentId":"m","role":"assistant","content":"旧回复","createdAt":4}
            ]}]}"""
        try {
            val stream = OwnBackupStream.open({ StringReader(raw) }, dir) { error("unexpected scan failure") }
            assertEquals(1, stream.expected)
            assertTrue(stream.presets.isEmpty() && stream.favoriteFolders.isEmpty() && stream.favorites.isEmpty())
            stream.forEachSession { session ->
                assertEquals("DEEPSEEK", session.header.provider)
                assertEquals("", session.header.model)
                assertEquals(null, session.header.systemPrompt)
                assertEquals(false, session.header.pinned)
                assertEquals(null, session.header.pinnedAt)
                assertTrue(session.header.enabledPresetIds.isEmpty())
                assertTrue(session.header.compactions.isEmpty())
                assertEquals(true, session.header.memoryEnabled)
                assertEquals(null, session.header.agentSession)
                assertEquals(2, session.expectedMessages)
                val messages = mutableListOf<BackupMessage>()
                session.forEachMessage { messages += it }
                assertEquals(listOf("m", "a"), messages.map { it.id })
                val first = messages.first()
                assertEquals("", first.parentId)
                assertEquals(0, first.variantIndex)
                assertEquals(true, first.active)
                assertEquals("DONE", first.status)
                assertTrue(first.attachments.isEmpty())
                assertEquals(null, first.reasoning)
                assertTrue(first.timeline.isEmpty())
                assertEquals(false, first.isDeletedNode)
                assertEquals("m", messages.last().parentId)
            }
        } finally { dir.delete() }
    }

    @Test
    fun `inline and disk decisions follow the old attachment rule`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("own-attachments-").toFile()
        val raw = """{"format":"simplechat-backup","version":2,"conversations":[
            {"id":"c","title":"x","mode":"CREATIVE","createdAt":1,"updatedAt":1,"messages":[
                {"id":"u","role":"user","content":"","createdAt":1,"attachments":[
                    {"kind":"IMAGE","name":"inline","mime":"image/png","data":"AQID"},
                    {"kind":"TEXT","name":"notes.md","data":"原文"},
                    {"kind":"IMAGE","name":"kept","mime":"image/png","data":"","path":"existing.png"}
                ]},
                {"id":"broken","role":"user","content":"","createdAt":2,"attachments":[
                    {"kind":"IMAGE","name":"no-data","mime":"image/png"}
                ]}
            ]}]}"""
        try {
            val storedBytes = mutableListOf<ByteArray>()
            val mimes = mutableListOf<String>()
            val naming = ExternalBackup.ImportNaming(storeImageStream = { input, mime ->
                storedBytes += input.readBytes(); mimes += mime; "stored.png"
            })
            val received = mutableListOf<BackupMessage>()
            val stream = OwnBackupStream.open({ StringReader(raw) }, dir, naming) { error("unexpected scan failure") }
            stream.forEachSession { session ->
                val drained = runCatching { session.forEachMessage { received += it } }
                // 缺 data 的附件在 Rust `ownBackupAttachmentPlan` 处失败（旧必填解码失败）。
                assertTrue(drained.isFailure)
            }
            val attachments = received.single().attachments
            assertEquals(3, attachments.size)
            // 图片 + 非空 data + 有落盘能力 → 落盘，data 清空，新 path 覆盖旧值。
            assertEquals("stored.png", attachments[0].path)
            assertEquals("", attachments[0].data)
            assertEquals(listOf("image/png"), mimes)
            assertArrayEquals(byteArrayOf(1, 2, 3), storedBytes.single())
            // 文本附件永远内联（即使有图片落盘能力）。
            assertEquals("原文", attachments[1].data)
            assertEquals(null, attachments[1].path)
            // 已有 path 且 data 为空的图片保持原样。
            assertEquals("existing.png", attachments[2].path)
            assertEquals("", attachments[2].data)

            // 没有图片落盘能力（单测默认命名）：图片保留 base64 内联，旧 path 原样保留。
            // 缺 `data` 的附件与落盘能力无关：旧实现里 `Attachment.data` 必填，解码同样失败
            //（不是跳过该附件）——这里锁定"已产出的消息保留、坏消息报错"的旧语义。
            val inline = mutableListOf<BackupMessage>()
            val plainStream = OwnBackupStream.open({ StringReader(raw) }, dir) { error("unexpected scan failure") }
            plainStream.forEachSession { session ->
                val drained = runCatching { session.forEachMessage { inline += it } }
                assertTrue(drained.isFailure)
            }
            val plain = inline.single().attachments
            assertEquals("AQID", plain[0].data)
            assertEquals(null, plain[0].path)
            assertEquals("原文", plain[1].data)
            assertEquals("existing.png", plain[2].path)
        } finally { dir.delete() }
    }

    @Test
    fun `unreadable session header is reported and later sessions still stream`() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("own-failures-").toFile()
        val raw = """{"format":"simplechat-backup","version":2,"conversations":[
            {"id":"bad","title":"Missing mode","createdAt":1,"updatedAt":1,"messages":[]},
            {"id":"good","title":"Good","mode":"CREATIVE","createdAt":1,"updatedAt":1,"messages":[
                {"id":"m","role":"user","content":"ok","createdAt":1}
            ]}
        ]}"""
        try {
            val failures = mutableListOf<ImportFailure>()
            val titles = mutableListOf<String>()
            val stream = OwnBackupStream.open({ StringReader(raw) }, dir) { failures += it }
            assertEquals(2, stream.expected)
            stream.forEachSession { session ->
                titles += session.header.title
                session.forEachMessage { }
            }
            assertEquals(listOf("Good"), titles)
            assertEquals(1, failures.size)
            assertEquals("conversation-1", failures.single().reference)
            assertEquals(ImportFailure.Reason.UNREADABLE, failures.single().reason)
            assertTrue(failures.single().detail?.contains("Invalid own backup session") == true)
        } finally { dir.delete() }
    }
}
