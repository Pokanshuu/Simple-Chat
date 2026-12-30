package com.simplechat.app.net

import com.simplechat.app.data.ImageGenConfig
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ApiImage
import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.ImageOutcome
import com.simplechat.core.imageHttpError
import com.simplechat.core.imageModelListingPlan
import com.simplechat.core.imageRequestPlan
import com.simplechat.core.imageResponse
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.EOFException
import java.net.SocketException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Request
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class GeneratedImage(val bytes: ByteArray, val mime: String)

@Serializable
private data class ImageReferenceMeta(
    val mime: String,
    val isImage: Boolean,
    val remoteImage: Boolean,
    val hasData: Boolean,
)

@Serializable
private data class ImageRequestPlanRequest(
    val kind: String,
    val base: String,
    val prompt: String,
    val modelId: String,
    val size: String? = null,
    val aspectRatio: String = "",
    val geminiImageSize: String = "",
    val references: List<ImageReferenceMeta> = emptyList(),
)

@Serializable
private data class ImagePlanField(val name: String, val value: String)

@Serializable
private data class ImagePlanReplacement(val token: String, val refIndex: Int, val kind: String)

@Serializable
private data class ImagePlanFile(val field: String, val refIndex: Int)

@Serializable
private data class ImageRequestPlan(
    val endpoint: String,
    val authHeader: String = "",
    val authPrefix: String = "",
    val headers: List<ImagePlanField> = emptyList(),
    val bodyKind: String = "json",
    val bodyTemplate: String = "",
    val replacements: List<ImagePlanReplacement> = emptyList(),
    val multipartFields: List<ImagePlanField> = emptyList(),
    val multipartFiles: List<ImagePlanFile> = emptyList(),
    val responseAdapter: String = "",
)

@Serializable
private data class ImageModelListingPlan(
    val endpoint: String,
    val authHeader: String = "",
    val authPrefix: String = "",
)

class ImageGenerationApi(
    private val client: OkHttpClient = ChatApi.defaultClient().newBuilder()
        .readTimeout(180, TimeUnit.SECONDS).callTimeout(4, TimeUnit.MINUTES)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** List models without creating an image or consuming image generation quota. */
    suspend fun fetchModels(config: ImageGenConfig, chatBaseUrl: String, chatKey: String): List<String> =
        withTimeoutOrNull(30_000) {
            withContext(Dispatchers.IO) {
                val request = imageModelListingRequest(config, chatBaseUrl, chatKey)
                cancellableRequest(request) { response ->
                    if (!response.isSuccessful) throw ServiceApi.HttpFailure(response.code, null)
                    val source = response.body.source()
                    val limit = 2 * 1024 * 1024L
                    if (source.request(limit + 1)) throw IOException("Model listing is too large")
                    parseRemoteModelCatalog(source.readUtf8()).ids.map {
                        if (config.adapter == "GEMINI") it.removePrefix("models/") else it
                    }.distinct()
                }
            }
        } ?: throw SocketTimeoutException("Model listing timed out")

    suspend fun generateIndependent(
        config: ImageGenConfig, chatBaseUrl: String, chatKey: String, prompt: String,
        references: List<Attachment> = emptyList(),
    ): GeneratedImage {
        require(config.enabled) { "Independent image API is disabled" }
        require(prompt.isNotBlank()) { "Prompt is empty" }
        require(config.modelId.isNotBlank()) { "Image model is missing" }
        if (config.adapter == "GEMINI") return generateGemini(config, chatBaseUrl, chatKey, prompt, references)
        if (config.adapter == "DASHSCOPE") return generateFromPlan(
            planRequest("dashscope", config.connectionBase(chatBaseUrl), prompt, config, references),
            references,
            config.key(chatKey),
        )
        require(config.adapter == "OPENAI_IMAGES") { "Unsupported image API protocol" }
        return generateFromPlan(
            planRequest("openai", config.connectionBase(chatBaseUrl), prompt, config, references),
            references,
            config.key(chatKey),
        )
    }

    internal suspend fun generateGemini(
        config: ImageGenConfig, chatBaseUrl: String, chatKey: String, prompt: String,
        references: List<Attachment> = emptyList(),
    ): GeneratedImage {
        require(config.modelId.isNotBlank()) { "Choose a Gemini image model" }
        return generateFromPlan(
            planRequest("gemini", config.connectionBase(chatBaseUrl), prompt, config, references),
            references,
            config.key(chatKey),
        )
    }

    suspend fun generateWithResponses(
        baseUrl: String, apiKey: String, model: String, prompt: String,
        references: List<Attachment> = emptyList(), size: String? = null,
    ): GeneratedImage {
        require(prompt.isNotBlank()) { "Prompt is empty" }
        val request = ImageRequestPlanRequest(
            kind = "responses",
            base = baseUrl,
            prompt = prompt,
            modelId = model,
            size = size,
            references = referenceMetas(references),
        )
        return generateFromPlan(request, references, apiKey)
    }

    private fun planRequest(
        kind: String,
        base: String,
        prompt: String,
        config: ImageGenConfig,
        references: List<Attachment>,
    ): ImageRequestPlanRequest = ImageRequestPlanRequest(
        kind = kind,
        base = base,
        prompt = prompt,
        modelId = config.modelId,
        size = config.size,
        aspectRatio = config.aspectRatio,
        geminiImageSize = config.geminiImageSize,
        references = referenceMetas(references),
    )

    private fun referenceMetas(references: List<Attachment>): List<ImageReferenceMeta> =
        references.map { reference ->
            ImageReferenceMeta(
                mime = reference.mime,
                isImage = reference.isImage,
                remoteImage = reference.remoteImage,
                hasData = reference.data.isNotBlank(),
            )
        }

    private suspend fun generateFromPlan(
        request: ImageRequestPlanRequest,
        references: List<Attachment>,
        key: String,
    ): GeneratedImage {
        val raw = imageRequestPlan(apiProfileJson.encodeToString(request))
            ?: throw IOException("Invalid Responses URL")
        val plan = runCatching { apiProfileJson.decodeFromString<ImageRequestPlan>(raw) }.getOrNull()
            ?: throw IOException("Invalid image request plan")
        val builder = Request.Builder().url(plan.endpoint)
        if (plan.authHeader.isNotEmpty()) builder.header(plan.authHeader, plan.authPrefix + key)
        plan.headers.forEach { builder.header(it.name, it.value) }
        val httpRequest = if (plan.bodyKind == "multipart") {
            val editBody = MultipartBody.Builder().setType(MultipartBody.FORM)
            plan.multipartFields.forEach { editBody.addFormDataPart(it.name, it.value) }
            plan.multipartFiles.forEach { file ->
                val reference = references.getOrNull(file.refIndex)
                    ?: throw IOException("Invalid image reference plan")
                val bytes = Base64.getDecoder().decode(reference.data)
                editBody.addFormDataPart(
                    file.field,
                    reference.name,
                    bytes.toRequestBody(ApiImage.legalMediaType(reference.mime).toMediaType()),
                )
            }
            builder.post(editBody.build()).build()
        } else {
            builder.post(expandBody(plan, references).toRequestBody("application/json".toMediaType())).build()
        }
        return execute(plan.responseAdapter, httpRequest)
    }

    private fun expandBody(plan: ImageRequestPlan, references: List<Attachment>): String {
        var body = plan.bodyTemplate
        for (replacement in plan.replacements) {
            val reference = references.getOrNull(replacement.refIndex)
                ?: throw IOException("Invalid image reference plan")
            val value = when (replacement.kind) {
                "data" -> reference.data
                "dataUrl" -> reference.toDataUrl()
                else -> throw IOException("Invalid image reference plan")
            }
            body = body.replace(replacement.token, value)
        }
        return body
    }

    private suspend fun execute(adapter: String, request: Request): GeneratedImage = withContext(Dispatchers.IO) {
        val text = retryImageTransport { readImageResponse(request) }
        when (val result = imageResponse(adapter, text)) {
            is ImageOutcome.Bytes -> GeneratedImage(result.bytes, result.mime)
            is ImageOutcome.Url -> downloadImage(result.url)
            is ImageOutcome.Error -> throw IOException(result.message)
        }
    }

    private suspend fun readImageResponse(request: Request): String =
        cancellableRequest(request) { response ->
            val source = response.body.source()
            val limit = if (response.isSuccessful) MaxImageBytes * 4L / 3 + 65_536 else 65_536L
            if (source.request(limit + 1) && response.isSuccessful) throw IOException("Image response is too large")
            val text = source.readUtf8(minOf(source.buffer.size, limit))
            if (!response.isSuccessful) {
                val detail = imageHttpError(text)
                throw IOException(detail ?: "Image request failed (HTTP ${response.code})")
            }
            text
        }

    private suspend fun downloadImage(url: String): GeneratedImage = withContext(Dispatchers.IO) {
        val parsed = url.toHttpUrlOrNull()
            ?: throw IOException("Invalid image URL")
        if (parsed.scheme != "https" || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw IOException("Image URL must use HTTPS")
        }
        val request = Request.Builder().url(parsed).get().build()
        retryImageTransport { cancellableRequest(request, downloads) { response ->
            if (!response.isSuccessful) throw IOException("Image download failed (HTTP ${response.code})")
            val body = response.body
            if (body.contentLength() > MaxImageBytes) throw IOException("Generated image is too large")
            val output = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MaxImageBytes) throw IOException("Generated image is too large")
                    output.write(buffer, 0, count)
                }
            }
            GeneratedImage(output.toByteArray(), body.contentType()?.let { "image/${it.subtype}" } ?: "image/png")
        } }
    }

    private suspend fun <T> cancellableRequest(
        request: Request,
        requestClient: OkHttpClient = client,
        action: suspend (Response) -> T,
    ): T {
        val call = requestClient.newCall(request)
        val cancellation = call.cancelWithCoroutine()
        try {
            return call.execute().use { action(it) }
        } finally {
            cancellation.cancel()
            currentCoroutineContext().ensureActive()
        }
    }

    private val downloads by lazy {
        client.newBuilder().proxy(java.net.Proxy.NO_PROXY).dns { host ->
            okhttp3.Dns.SYSTEM.lookup(host).also { addresses ->
                if (addresses.any { address ->
                    val bytes = address.address
                    val first = bytes.first().toInt() and 255
                    val second = bytes[1].toInt() and 255
                    address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                        address.isSiteLocalAddress || address.isMulticastAddress ||
                        (bytes.size == 16 && first in 252..253) ||
                        (bytes.size == 4 && (first == 0 || first == 100 && second in 64..127))
                }) throw java.net.UnknownHostException("Image URL must resolve to a public address")
            }
        }.build()
    }

    companion object { private const val MaxImageBytes = 20 * 1024 * 1024 }
}

internal fun imageModelListingRequest(config: ImageGenConfig, chatBaseUrl: String, chatKey: String): Request {
    val raw = imageModelListingPlan(config.adapter, config.connectionBase(chatBaseUrl))
        ?: throw IllegalArgumentException("Invalid image model listing URL")
    val plan = runCatching { apiProfileJson.decodeFromString<ImageModelListingPlan>(raw) }.getOrNull()
        ?: throw IllegalArgumentException("Invalid image model listing URL")
    val key = config.key(chatKey)
    return Request.Builder().url(plan.endpoint).get().header("Accept", "application/json")
        .header(plan.authHeader, plan.authPrefix + key).build()
}

/** Reopen a broken connection once. Provider responses and cancellations are terminal. */
internal suspend fun <T> retryImageTransport(block: suspend () -> T): T {
    try {
        return block()
    } catch (error: IOException) {
        val droppedConnection = error is SocketException || error is EOFException ||
            error is SocketTimeoutException || error is ProtocolException && error.message?.contains("unexpected end", ignoreCase = true) == true ||
            error.cause is EOFException
        if (!droppedConnection) throw error
        currentCoroutineContext().ensureActive()
        delay(350)
        return block()
    }
}
