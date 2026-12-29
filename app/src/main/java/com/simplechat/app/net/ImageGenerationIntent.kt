package com.simplechat.app.net

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal enum class ImageGenerationIntent { NONE, CAPABILITY, CREATE, EDIT }

private fun plan(request: JsonObject): JsonElement {
    val raw = requireNotNull(NativeCore.imageIntentPlan(request.toString())) {
        "Native image intent returned null"
    }
    return apiProfileJson.parseToJsonElement(raw)
}

/** 中英文意图分类、非执行护栏、明确请求收窄与工具暴露判定归 Rust `image_intent`。 */
private fun analyze(text: String, hasReference: Boolean = false): JsonObject = plan(
    buildJsonObject {
        put("op", "analyze")
        put("text", text)
        put("hasReference", hasReference)
    }
).jsonObject

private fun booleanPlan(
    op: String,
    text: String = "",
    intent: ImageGenerationIntent? = null,
    imageRouteAvailable: Boolean = false,
): Boolean {
    val request = buildJsonObject {
        put("op", op)
        put("text", text)
        intent?.let { put("intent", it.name) }
        if (op == "shouldOffer") put("imageRouteAvailable", imageRouteAvailable)
    }
    return plan(request).jsonPrimitive.boolean
}

/** Tool exposure is stricter than provider availability: unrelated turns must not see image generation. */
internal fun shouldOfferImageTool(
    imageRouteAvailable: Boolean,
    intent: ImageGenerationIntent,
): Boolean = booleanPlan("shouldOffer", intent = intent, imageRouteAvailable = imageRouteAvailable)

/** Known non-execution requests are a guardrail, not an allowlist of image prompts. */
internal fun blocksImageToolExecution(text: String): Boolean =
    analyze(text).getValue("blocksExecution").jsonPrimitive.boolean

internal fun requestsContextualImageEdit(text: String): Boolean =
    analyze(text).getValue("contextualEdit").jsonPrimitive.boolean

internal fun mentionsRecentGeneratedImage(text: String): Boolean =
    analyze(text).getValue("recentImage").jsonPrimitive.boolean

/** The broader candidate rules expose tools but must not force a potentially billable request. */
internal fun isDefiniteImageCreation(text: String): Boolean =
    analyze(text).getValue("definiteCreation").jsonPrimitive.boolean

/** Direct execution is narrower than tool exposure and never relies on the model's prose. */
internal fun isExplicitImageRequest(text: String, intent: ImageGenerationIntent): Boolean =
    booleanPlan("explicit", text, intent)

/** History only resolves an edit/retry reference; it cannot create new intent on its own. */
internal fun imageGenerationIntent(text: String, hasReference: Boolean = false): ImageGenerationIntent =
    ImageGenerationIntent.valueOf(
        analyze(text, hasReference).getValue("intent").jsonPrimitive.content
    )
