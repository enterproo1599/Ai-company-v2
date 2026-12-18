package com.example.data.providers

import com.example.data.room.entity.ProviderEntity
import com.example.data.security.KeyVault
import com.example.domain.models.ChatMessage
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.ModelInfo
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.StreamEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource

class GeminiProvider(
    private val provider: ProviderEntity,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val rateLimiter: ProviderRateLimiter,
    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        streaming = true,
        toolCalling = true,
        vision = true,
        nativeWebSearch = true,
        nativeCodeExecution = true,
        jsonMode = true,
        contextWindow = 1_048_576
    ),
    private val modelPricingLookup: (String) -> Pair<Double, Double> = { 0.0 to 0.0 },
    private val probeFallbackModelId: String? = null
) : LlmProvider {

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    override fun chat(request: LlmRequest): Flow<StreamEvent> = callbackFlow {
        val urlErr = ProviderHttpSupport.validateUrlOrError(provider.baseUrl)
        if (urlErr != null) {
            trySend(StreamEvent.Error(urlErr))
            close()
            return@callbackFlow
        }

        val apiKey = keyVault.getKey(provider.keyAlias)?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            trySend(StreamEvent.Error("Gemini API key is missing for '${provider.name}'", code = 401))
            close()
            return@callbackFlow
        }

        val (inPrice, outPrice) = modelPricingLookup(request.model)
        val parser = GeminiSseParser(
            estimatedInputChars = ProviderHttpSupport.estimateInputChars(request),
            inputPricePer1M = inPrice,
            outputPricePer1M = outPrice
        )
        val payload = buildChatPayload(request)

        if (!capabilities.streaming) {
            val endpoint = buildModelActionUrl(request.model, "generateContent")
            val httpRequest = buildAuthorizedRequest(endpoint, apiKey)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
            val result = rateLimiter.withPermit(provider.id) {
                ProviderHttpSupport.executeWithHttpRetries(httpClient, httpRequest)
            }
            result.fold(
                onSuccess = { body -> parser.parseNonStreamingResponse(body).forEach { trySend(it) } },
                onFailure = { ex ->
                    val httpEx = ex as? ProviderHttpSupport.HttpStatusException
                    val code = httpEx?.code
                    val msg = ex.message ?: "Gemini request failed"
                    val classified = LlmErrorClassifier.classify(code, msg, httpEx?.retryAfterMs)
                    trySend(
                        StreamEvent.Error(
                            message = msg,
                            code = code,
                            retryable = classified.retryable,
                            retryAfterMs = httpEx?.retryAfterMs,
                            errorClass = classified.errorClass
                        )
                    )
                }
            )
            close()
            return@callbackFlow
        }

        val endpoint = buildModelActionUrl(request.model, "streamGenerateContent?alt=sse")
        var activeEventSource: EventSource? = null
        var cancelled = false

        ProviderHttpSupport.executeSseStream(
            scope = this,
            httpClient = httpClient,
            rateLimiter = rateLimiter,
            providerId = provider.id,
            requestBuilder = {
                buildAuthorizedRequest(endpoint, apiKey)
                    .header("Accept", "text/event-stream")
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()
            },
            onEvent = { _, data -> parser.onEventData(data) },
            onClosed = { parser.onStreamClosed() },
            isCancelled = { cancelled },
            onActiveEventSource = { activeEventSource = it }
        )

        close()
        awaitClose {
            cancelled = true
            activeEventSource?.cancel()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun listModels(): Result<List<ModelInfo>> = withContext(Dispatchers.IO) {
        val urlErr = ProviderHttpSupport.validateUrlOrError(provider.baseUrl)
        if (urlErr != null) {
            return@withContext Result.failure(IllegalArgumentException(urlErr))
        }
        val apiKey = keyVault.getKey(provider.keyAlias)?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Authentication error (HTTP 401): Gemini API key is missing"))
        }

        val endpoint = buildBaseV1BetaUrl("models")
        val request = buildAuthorizedRequest(endpoint, apiKey).get().build()
        val bodyResult = rateLimiter.withPermit(provider.id) {
            ProviderHttpSupport.executeWithHttpRetries(httpClient, request)
        }
        bodyResult.mapCatching { body ->
            val root = json.parseToJsonElement(body).jsonObject
            val modelsArray = root["models"]?.jsonArray ?: JsonArray(emptyList())
            modelsArray.mapNotNull { el ->
                val obj = el.jsonObject
                val rawName = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val methods = obj["supportedGenerationMethods"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                if (methods != null && "generateContent" !in methods) {
                    return@mapNotNull null
                }
                val cleanId = rawName.removePrefix("models/")
                val displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull ?: cleanId
                val contextWindow = obj["inputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 1_048_576
                ModelInfo(
                    id = cleanId,
                    displayName = displayName,
                    capabilities = ProviderCapabilities(
                        streaming = true,
                        toolCalling = true,
                        vision = true,
                        nativeWebSearch = true,
                        nativeCodeExecution = true,
                        jsonMode = true,
                        contextWindow = contextWindow
                    )
                )
            }.sortedBy { it.id }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        val modelsResult = listModels()
        if (modelsResult.isSuccess) {
            val count = modelsResult.getOrDefault(emptyList()).size
            Result.success("Connected to Gemini ($count models available)")
        } else {
            val ex = modelsResult.exceptionOrNull()
            val statusCode = (ex as? ProviderHttpSupport.HttpStatusException)?.code
            val probeModel = probeFallbackModelId?.trim()?.takeIf { it.isNotEmpty() }
            if (statusCode == 401 || statusCode == 403 || probeModel == null) {
                Result.failure(ex ?: IllegalStateException("Connection failed"))
            } else {
                val apiKey = keyVault.getKey(provider.keyAlias)?.trim().orEmpty()
                val probeReq = LlmRequest(
                    model = probeModel,
                    messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("OK")))),
                    temperature = 0.0,
                    maxTokens = 8
                )
                val payload = buildChatPayload(probeReq)
                val endpoint = buildModelActionUrl(probeModel, "generateContent")
                val httpRequest = buildAuthorizedRequest(endpoint, apiKey)
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()
                rateLimiter.withPermit(provider.id) {
                    ProviderHttpSupport.executeWithHttpRetries(httpClient, httpRequest)
                }.map { "Connected via inference probe ($probeModel)" }
            }
        }
    }

    internal fun buildBaseV1BetaUrl(path: String): String {
        val cleanBase = provider.baseUrl.trim().trimEnd('/')
        val cleanPath = path.trimStart('/')
        return if (cleanBase.endsWith("/v1beta")) {
            "$cleanBase/$cleanPath"
        } else {
            "$cleanBase/v1beta/$cleanPath"
        }
    }

    internal fun buildModelActionUrl(modelId: String, action: String): String {
        val cleanModel = modelId.trim().removePrefix("models/")
        return buildBaseV1BetaUrl("models/$cleanModel:$action")
    }

    internal fun buildChatPayload(request: LlmRequest): String {
        val systemText = request.messages
            .filter { it.role == MessageRole.SYSTEM }
            .flatMap { it.parts }
            .filterIsInstance<Part.Text>()
            .joinToString("\n\n") { it.text }
            .trim()

        val payload = buildJsonObject {
            if (systemText.isNotEmpty()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemText) })
                    })
                })
            }

            put("contents", buildJsonArray {
                request.messages
                    .filter { it.role != MessageRole.SYSTEM }
                    .forEach { msg ->
                        val geminiRole = if (msg.role == MessageRole.ASSISTANT) "model" else "user"
                        val parts = buildGeminiParts(msg.parts)
                        if (parts.isNotEmpty()) {
                            add(buildJsonObject {
                                put("role", geminiRole)
                                put("parts", JsonArray(parts))
                            })
                        }
                    }
            })

            if (request.tools.isNotEmpty() && capabilities.toolCalling) {
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            request.tools.forEach { spec ->
                                add(buildJsonObject {
                                    put("name", spec.name)
                                    put("description", spec.description)
                                    val schemaEl = runCatching { json.parseToJsonElement(spec.jsonSchema) }
                                        .getOrElse { buildJsonObject { put("type", "OBJECT") } }
                                    put("parameters", schemaEl)
                                })
                            }
                        })
                    })
                })
            }

            put("generationConfig", buildJsonObject {
                put("temperature", request.temperature)
                request.maxTokens?.let { put("maxOutputTokens", it) }
                if (request.jsonMode && capabilities.jsonMode) {
                    put("responseMimeType", "application/json")
                }
            })
        }
        return payload.toString()
    }

    private fun buildGeminiParts(parts: List<Part>): List<JsonElement> {
        val result = mutableListOf<JsonElement>()
        parts.forEach { part ->
            when (part) {
                is Part.Text -> if (part.text.isNotEmpty()) {
                    result.add(buildJsonObject { put("text", part.text) })
                }
                is Part.Image -> result.add(buildJsonObject {
                    put("inlineData", buildJsonObject {
                        put("mimeType", part.mimeType)
                        put("data", part.base64Data)
                    })
                })
                is Part.ToolCall -> {
                    val argsObj = runCatching {
                        json.parseToJsonElement(part.argumentsJson) as? JsonObject
                    }.getOrNull() ?: buildJsonObject { }
                    result.add(buildJsonObject {
                        put("functionCall", buildJsonObject {
                            put("name", part.name)
                            put("args", argsObj)
                        })
                    })
                }
                is Part.ToolResult -> {
                    val responseObj = runCatching {
                        json.parseToJsonElement(part.content) as? JsonObject
                    }.getOrNull() ?: buildJsonObject {
                        put("result", part.content)
                        if (part.isError) put("isError", true)
                    }
                    result.add(buildJsonObject {
                        put("functionResponse", buildJsonObject {
                            put("name", part.name)
                            put("response", responseObj)
                        })
                    })
                }
                is Part.File -> if (part.contentOrUri.isNotEmpty()) {
                    result.add(buildJsonObject {
                        put("text", "[File: ${part.name}]\n${part.contentOrUri}")
                    })
                }
            }
        }
        return result
    }

    /**
     * Passes Gemini API key strictly in the `x-goog-api-key` header (never in URL query parameters).
     */
    private fun buildAuthorizedRequest(url: String, apiKey: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
}
