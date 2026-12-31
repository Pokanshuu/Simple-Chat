package com.simplechat.app.data

import com.simplechat.app.ui.chat.MessageRole
import com.simplechat.app.ui.chat.UiMessage
import com.simplechat.core.deepseekExportIndexPlan
import com.simplechat.core.deepseekExportManifestPlan
import com.simplechat.core.deepseekExportMessagePlan
import com.simplechat.core.deepseekExportSessionPlan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-6 FFI 契约：Markdown 文稿布局与 DeepSeek v3 导出计划都走真实 UniFFI 导出
 * （`exportMarkdown*Plan` / `exportMarkdownFooter` / `deepseekExport*Plan`）。
 * 规则本身的逐项向量与旧 Kotlin 输出 golden 在 Rust
 * `p13_content::export_formats` 单测；这里钉住 Kotlin 侧组装与 wire 形状。
 */
class ExportFormatsTest {
    private val zh = ExportMarkdownLabels(
        unknownModel = "未知模型",
        metaTemplate = "共 %1\$d 条 · 导出于 %2\$s",
        scopeNote = "仅含当前分支、当前选中版本的正文，不含思考内容",
        roleMe = "我",
        roleAi = "AI",
        imageTemplate = "🖼 图片附件：%1\$s（%2\$d×%3\$d，正文导出版不含图片数据）",
        attachmentTemplate = "附件：%1\$s",
    )

    private val en = ExportMarkdownLabels(
        unknownModel = "Unknown model",
        metaTemplate = "%1\$d messages · exported %2\$s",
        scopeNote = "Current branch and active versions only; thinking content excluded",
        roleMe = "Me",
        roleAi = "AI",
        imageTemplate = "🖼 Image attachment: %1\$s (%2\$d×%3\$d, image data not included in the text export)",
        attachmentTemplate = "Attachment: %1\$s",
    )

    @Test
    fun markdownManuscriptMatchesTheOldLayoutThroughFfi() {
        val header = markdownHeader("雨夜", "deepseek-chat", 2, "2026-12-31 18:00", zh)
        val user = UiMessage(
            "u1", MessageRole.USER, "  你好  \n",
            attachments = listOf(Attachment(Attachment.Kind.TEXT, "notes.txt", data = "第一行\n第二行  \n\n")),
        )
        val assistant = UiMessage(
            "a1", MessageRole.ASSISTANT, "  \n ",
            attachments = listOf(Attachment(Attachment.Kind.IMAGE, "图 1.png", data = "", width = 640, height = 480)),
        )
        val document = header + markdownMessage(user, zh) + markdownMessage(assistant, zh) + markdownFooter()
        val expected = "# 雨夜\n\n" +
            "> deepseek-chat · 共 2 条 · 导出于 2026-12-31 18:00\n" +
            "> 仅含当前分支、当前选中版本的正文，不含思考内容\n" +
            "\n---\n\n**我**\n\n你好\n" +
            "\n**附件：notes.txt**\n\n```\n第一行\n第二行\n```\n" +
            "\n---\n\n**AI**\n\n" +
            "\n> 🖼 图片附件：图 1.png（640×480，正文导出版不含图片数据）\n" +
            "\n---\n"
        assertEquals(expected, document)
        assertEquals("\n---\n", markdownFooter())
    }

    @Test
    fun markdownEnglishLabelsBlankModelAndWhitespaceEdgesGoThroughRust() {
        assertEquals(
            "# Rain\n\n> Unknown model · 3 messages · exported now\n" +
                "> Current branch and active versions only; thinking content excluded\n",
            markdownHeader("Rain", "  ", 3, "now", en),
        )
        // Blank content emits the role line + blank line only; image width/height
        // and empty text fences keep their literal values.
        val blank = UiMessage("a1", MessageRole.ASSISTANT, " \n\t")
        assertEquals("\n---\n\n**AI**\n\n", markdownMessage(blank, en))
        val attachments = UiMessage(
            "u1", MessageRole.USER, "",
            attachments = listOf(
                Attachment(Attachment.Kind.TEXT, "empty.txt", data = "  \n"),
                Attachment(Attachment.Kind.IMAGE, "zero.png", data = "QUJD", width = 0, height = 0),
            ),
        )
        assertEquals(
            "\n---\n\n**Me**\n\n\n**Attachment: empty.txt**\n\n```\n\n```\n" +
                "\n> 🖼 Image attachment: zero.png (0×0, image data not included in the text export)\n",
            markdownMessage(attachments, en),
        )
        // Kotlin whitespace semantics: U+001C/U+001F are trimmed, U+0085 is not.
        assertEquals("\n---\n\n**AI**\n\nhi\n", markdownMessage(UiMessage("a", MessageRole.ASSISTANT, "\u001Chi\u001F"), en))
        assertEquals("\n---\n\n**AI**\n\n\u0085\n", markdownMessage(UiMessage("a", MessageRole.ASSISTANT, "\u0085"), en))
    }

    @Test
    fun deepseekExportFfiMatchesTheGoldenManifestAndBridgeSession() {
        assertEquals(
            """{"entry":"manifest.json","content":"{\"export_format_version\":3}"}""",
            deepseekExportManifestPlan(),
        )
        assertEquals(
            """{"entry":"chat_session_index.json","content":"[]"}""",
            deepseekExportIndexPlan("""{"entries":[]}"""),
        )
        assertNull(deepseekExportIndexPlan("{}"))
        assertNull(deepseekExportSessionPlan("{}"))

        // Assistant root + assistant child: two compatibility bridge nodes are
        // inserted so the official viewer sees alternating roles.
        val session = """{"id":"s","title":"t","pinned":false,"createdAt":1,"updatedAt":2,"tree":[""" +
            """{"id":"a","parentId":"","role":"assistant","active":true,"createdAt":1},""" +
            """{"id":"b","parentId":"a","role":"assistant","active":true,"createdAt":2}]}"""
        val plan = Json.parseToJsonElement(checkNotNull(deepseekExportSessionPlan(session))).jsonObject
        assertEquals(4, plan.getValue("messageCount").jsonPrimitive.content.toInt())
        assertEquals(4, plan.getValue("current").jsonPrimitive.content.toInt())
        val nodes = plan.getValue("nodes").jsonArray.map { it.jsonObject }
        assertEquals(listOf("null", "a", "null", "b"), nodes.map { it["original"]?.jsonPrimitive?.content ?: "null" })
        val bridge = nodes[0].getValue("bridgeMessage").jsonPrimitive.content
        assertTrue(bridge.contains(""""role":"USER""""))
        assertTrue(bridge.contains(""""fragments":[{"type":"REQUEST","content":""}]"""))

        // Per-message plan: user text/attachment message -> exact JSON + no images.
        val message = """{"sessionId":"sid","number":1,"parent":null,"message":""" +
            """{"id":"m","role":"user","content":"hi","createdAt":0,"status":"DONE"}}"""
        val messagePlan = Json.parseToJsonElement(checkNotNull(deepseekExportMessagePlan(message))).jsonObject
        assertEquals(
            """{"id":1,"parent_id":null,"role":"USER","status":"FINISHED","thinking_enabled":false,""" +
                """"search_enabled":false,"accumulated_token_usage":0,"inserted_at":"1970-01-01T00:00:00Z",""" +
                """"fragments":[{"type":"REQUEST","content":"hi"}]}""",
            messagePlan.getValue("messageJson").jsonPrimitive.content,
        )
        assertTrue(messagePlan.getValue("images").jsonArray.isEmpty())
        assertNull(deepseekExportMessagePlan("{}"))
    }
}
