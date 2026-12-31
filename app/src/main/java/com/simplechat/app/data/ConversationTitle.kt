package com.simplechat.app.data

import com.simplechat.app.R
import com.simplechat.core.titleCleanGenerated
import com.simplechat.core.titleDerived
import com.simplechat.core.titleIsAuto
import com.simplechat.core.titlePlan
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 标题最多多少字。抽屉一行放得下，也不会挤掉分组标签。 */
const val TITLE_MAX_CHARS = 20

/**
 * 生成标题用的系统提示词。**随界面语言取**（`values` 与 `values-en` 下的
 * `strings.xml`，键 `prompt_title_system`）—— 英文界面生成的标题才是英文。
 *
 * 要求写得很死：**只输出标题**。模型很爱解释"我为你起了这样一个标题…"，
 * 那会直接被当成标题显示出来。
 */
fun titleSystemPrompt(): String = Res.get(R.string.prompt_title_system)

/**
 * 各语言的**兜底标题**。
 *
 * 判"标题有没有被人改过"时两种都要认：会话可能建于中文界面、
 * 之后切到英文界面（或反过来），认不出来的后果是 AI 生成的标题永远盖不上去。
 */
val AUTO_TITLES = setOf("新对话", "New chat")

/** 这个标题还只是兜底值吗？是 → AI 生成的结果可以覆盖上去。 */
fun isAutoTitle(title: String): Boolean = titleIsAuto(title)

/** 生成标题的上限 token。标题很短，给多了纯属浪费。 */
const val TITLE_MAX_TOKENS = 32

/**
 * 从首条用户消息里**兜底**推出一个标题。
 *
 * 两个用途，所以必须是纯函数：
 * 1. 建会话时先写一个（AI 生成之前总得有个能看的名字）；
 * 2. 之后判断"标题有没有被人改过" —— 只有还等于这个兜底值时，
 *    AI 生成的结果才允许覆盖上去。
 *
 * 规则必须和写库时用的**完全一致**，否则第 2 条永远不成立、标题永远覆盖不了。
 *
 * [fallback] 由调用方从资源里取（`conversation_default_title`，随界面语言）：
 * 这是纯函数，不碰 Android Resources —— 单测直接把字符串传进来。
 */
fun derivedTitle(firstUserMessage: String, fallback: String): String =
    titleDerived(firstUserMessage, fallback)

/**
 * 把模型吐出来的标题收拾干净。
 *
 * 模型非常爱加包装：「标题：xxx」、`"xxx"`、`《xxx》`、结尾还带个句号。
 * 这些符号在抽屉里只占位置、不提供信息，一律剥掉。
 *
 * 返回 null 表示"这东西没法当标题"（空、或者只剩符号），调用方应当保留原名字。
 */
fun cleanGeneratedTitle(raw: String): String? = titleCleanGenerated(raw)

enum class TitlePlanAction { SKIP, MARK, GENERATE }

/** Rust `conversation_title_plan` 的生成计划：跳过、仅记录尝试，或生成并给出素材与兜底值。 */
data class TitleGenerationPlan(
    val action: TitlePlanAction,
    val fallback: String,
    val material: String,
)

private fun titlePlanJson(
    op: String,
    conversationId: String?,
    generatedFor: String?,
    messages: List<Pair<String, String>>,
    currentTitle: String?,
    fallbackDefault: String,
    streaming: Boolean = false,
    officialDeepSeekEndpoint: Boolean = false,
    apiStyle: String = "",
    roleUserLabel: String = "",
    roleAssistantLabel: String = "",
): JsonElement {
    val request = buildJsonObject {
        put("op", op)
        conversationId?.let { put("conversationId", it) }
        generatedFor?.let { put("generatedFor", it) }
        put("streaming", streaming)
        put("officialDeepSeekEndpoint", officialDeepSeekEndpoint)
        put("apiStyle", apiStyle)
        putJsonArray("messages") {
            messages.forEach { (role, content) ->
                addJsonObject {
                    put("role", role)
                    put("content", content)
                }
            }
        }
        currentTitle?.let { put("currentTitle", it) }
        put("fallbackDefault", fallbackDefault)
        put("roleUserLabel", roleUserLabel)
        put("roleAssistantLabel", roleAssistantLabel)
    }
    val raw = requireNotNull(titlePlan(request.toString())) {
        "Native title plan returned null"
    }
    return apiProfileJson.parseToJsonElement(raw)
}

/**
 * **旧服务端内联标题**请求门的纯判定（首轮、标题未改、每会话只试一次）。
 *
 * ⚠️ 主聊天已**不再**请求官方内联 title（主请求 `requestTitle=false`，见
 * `docs/TITLE-GENERATION.md`）；主路径也不再调用本函数。它连同 Rust 的
 * `request` op 只为兼容保留（旧契约/旧测试/迁移期调用），新代码不要再用它
 * 决定是否向服务端要标题 —— 标题统一在首轮回复后用当前对话模型本地生成。
 */
fun shouldRequestServerTitle(
    conversationId: String?,
    requestedFor: String?,
    messages: List<Pair<String, String>>,
    currentTitle: String?,
    fallbackDefault: String,
): Boolean = titlePlanJson(
    op = "request",
    conversationId = conversationId,
    generatedFor = requestedFor,
    messages = messages,
    currentTitle = currentTitle,
    fallbackDefault = fallbackDefault,
).jsonPrimitive.boolean

/**
 * 本地标题生成计划。Rust 判定流式/首轮/单用户/标题未改/单次尝试护栏，
 * 并拼接 600 UTF-16 单元以内的 user/assistant 素材与兜底标题；Kotlin 负责按
 * 当前对话协议、用当前对话模型发起最小请求与落库。
 *
 * `officialDeepSeekEndpoint` / `apiStyle` 仅为兼容旧调用保留：所有路由（官方
 * DeepSeek 的 OpenAI/Responses/Anthropic 路由与第三方端点）现在都允许本地生成，
 * Rust 不再据此跳过；传什么值都不影响结果。
 */
fun planTitleGeneration(
    conversationId: String,
    generatedFor: String?,
    streaming: Boolean,
    officialDeepSeekEndpoint: Boolean,
    apiStyle: String,
    messages: List<Pair<String, String>>,
    currentTitle: String?,
    fallbackDefault: String,
    roleUserLabel: String,
    roleAssistantLabel: String,
): TitleGenerationPlan {
    val value = titlePlanJson(
        op = "generate",
        conversationId = conversationId,
        generatedFor = generatedFor,
        messages = messages,
        currentTitle = currentTitle,
        fallbackDefault = fallbackDefault,
        streaming = streaming,
        officialDeepSeekEndpoint = officialDeepSeekEndpoint,
        apiStyle = apiStyle,
        roleUserLabel = roleUserLabel,
        roleAssistantLabel = roleAssistantLabel,
    ).jsonObject
    return TitleGenerationPlan(
        action = TitlePlanAction.valueOf(value.getValue("action").jsonPrimitive.content.uppercase()),
        fallback = value.getValue("fallback").jsonPrimitive.content,
        material = value.getValue("material").jsonPrimitive.content,
    )
}
