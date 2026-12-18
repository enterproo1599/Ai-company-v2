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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource

class OpenAiProvider(
    private val provider: ProviderEntity,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val rateLimiter: ProviderRateLimiter,
    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        streaming = true,
        toolCalling = true,
        vision = true,
        jsonMode = true,
        contextWindow = 128_000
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
            trySend(StreamEvent.Error("OpenAI API key is missing for '${provider.name}'", code = 401))
            close()
            return@callbackFlow
        }

        val (inPrice, outPrice) = modelPricingLookup(request.model)
        val parser = OpenAiCompatSseParser(
            estimatedInputChars = ProviderHttpSupport.estimateInputChars(request),
            inputPricePer1M = inPrice,
            outputPricePer1M = outPrice
        )
        val endpoint = buildEndpointUrl("chat/completions")
        val payload = buildChatPayload(request, stream = capabilities.streaming)

        if (!capabilities.streaming) {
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
                    val msg = ex.message ?: "OpenAI request failed"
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
            return@withContext Result.failure(IllegalStateException("Authentication error (HTTP 401): OpenAI API key is missing"))
        }

        val endpoint = buildEndpointUrl("models")
        val request = buildAuthorizedRequest(endpoint, apiKey).get().build()
        val bodyResult = rateLimiter.withPermit(provider.id) {
            ProviderHttpSupport.executeWithHttpRetries(httpClient, request)
        }
        bodyResult.mapCatching { body ->
            val root = json.parseToJsonElement(body).jsonObject
            val dataArray = root["data"]?.jsonArray ?: JsonArray(emptyList())
            dataArray.mapNotNull { el ->
                val obj = el.jsonObject
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                ModelInfo(
                    id = id,
                    displayName = id,
                    capabilities = inferOpenAiCapabilities(id)
                )
            }.sortedBy { it.id }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        val modelsResult = listModels()
        if (modelsResult.isSuccess) {
            val count = modelsResult.getOrDefault(emptyList()).size
            Result.success("Connected to OpenAI ($count models available)")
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
                val payload = buildChatPayload(probeReq, stream = false)
                val httpRequest = buildAuthorizedRequest(buildEndpointUrl("chat/completions"), apiKey)
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()
                rateLimiter.withPermit(provider.id) {
                    ProviderHttpSupport.executeWithHttpRetries(httpClient, httpRequest)
                }.map { "Connected via inference probe ($probeModel)" }
            }
        }
    }

    internal fun buildEndpointUrl(path: String): String {
        val cleanBase = provider.baseUrl.trim().trimEnd('/')
        val cleanPath = path.trimStart('/')
        return if (cleanBase.endsWith("/v1")) {
            "$cleanBase/$cleanPath"
        } else {
            "$cleanBase/v1/$cleanPath"
        }
    }

    internal fun buildChatPayload(request: LlmRequest, stream: Boolean): String {
        val isReasoning = isReasoningModel(request.model)
        val jsonObj = buildJsonObject {
            put("model", request.model)
            if (!isReasoning) {
                put("temperature", request.temperature)
            }
            request.maxTokens?.let { tokens ->
                if (isReasoning) put("max_completion_tokens", tokens) else put("max_tokens", tokens)
            }
            put("stream", stream)
            if (stream) {
                put("stream_options", buildJsonObject { put("include_usage", true) })
            }
            if (request.jsonMode && capabilities.jsonMode) {
                put("response_format", buildJsonObject { put("type", "json_object") })
            }
            if (request.tools.isNotEmpty() && capabilities.toolCalling) {
                put("tools", buildJsonArray {
                    request.tools.forEach { spec ->
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", spec.name)
                                put("description", spec.description)
                                val schemaEl = runCatching { json.parseToJsonElement(spec.jsonSchema) }
                                    .getOrElse { buildJsonObject { put("type", "object") } }
                                put("parameters", schemaEl)
                            })
                        })
                    }
                })
                put("tool_choice", "auto")
            }
            put("messages", buildJsonArray {
                request.messages.forEach { msg ->
                    when (msg.role) {
                        MessageRole.TOOL -> {
                            msg.parts.filterIsInstance<Part.ToolResult>().forEach { res ->
                                add(buildJsonObject {
                                    put("role", "tool")
                                    put("tool_call_id", res.toolCallId)
                                    put("content", res.content)
                                })
                            }
                        }
                        MessageRole.ASSISTANT -> {
                            val textContent = msg.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                            val toolCalls = msg.parts.filterIsInstance<Part.ToolCall>()
                            add(buildJsonObject {
                                put("role", "assistant")
                                put("content", JsonPrimitive(textContent))
                                if (toolCalls.isNotEmpty()) {
                                    put("tool_calls", buildJsonArray {
                                        toolCalls.forEach { tc ->
                                            add(buildJsonObject {
                                                put("id", tc.id)
                                                put("type", "function")
                                                put("function", buildJsonObject {
                                                    put("name", tc.name)
                                                    put("arguments", tc.argumentsJson)
                                                })
                                            })
                                        }
                                    })
                                }
                            })
                        }
                        MessageRole.SYSTEM, MessageRole.USER -> {
                            val roleName = if (msg.role == MessageRole.SYSTEM) "system" else "user"
                            val images = msg.parts.filterIsInstance<Part.Image>()
                            if (images.isEmpty()) {
                                val text = msg.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                                add(buildJsonObject {
                                    put("role", roleName)
                                    put("content", text)
                                })
                            } else {
                                add(buildJsonObject {
                                    put("role", roleName)
                                    put("content", buildJsonArray {
                                        msg.parts.forEach { part ->
                                            when (part) {
                                                is Part.Text -> if (part.text.isNotEmpty()) {
                                                    add(buildJsonObject {
                                                        put("type", "text")
                                                        put("text", part.text)
                                                    })
                                                }
                                                is Part.Image -> add(buildJsonObject {
                                                    put("type", "image_url")
                                                    put("image_url", buildJsonObject {
                                                        put("url", "data:${part.mimeType};base64,${part.base64Data}")
                                                    })
                                                })
                                                else -> Unit
                                            }
                                        }
                                    })
                                })
                            }
                        }
                    }
                }
            })
        }
        return jsonObj.toString()
    }

    private fun buildAuthorizedRequest(url: String, apiKey: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")

    private fun isReasoningModel(modelId: String): Boolean {
        val lower = modelId.trim().lowercase()
        return lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4")
    }

    private fun inferOpenAiCapabilities(modelId: String): ProviderCapabilities {
        val lower = modelId.lowercase()
        val supportsVision = lower.contains("gpt-4o") ||
            lower.contains("gpt-4.1") ||
            lower.contains("gpt-4.5") ||
            lower.contains("gpt-5") ||
            lower.contains("vision") ||
            lower.startsWith("o4")
        return ProviderCapabilities(
            streaming = true,
            toolCalling = true,
            vision = supportsVision,
            jsonMode = true,
            contextWindow = 128_000
        )
    }
}
