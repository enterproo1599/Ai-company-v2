package com.example.data.providers

import com.example.data.room.entity.ProviderEntity
import com.example.data.security.KeyVault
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource

class AnthropicProvider(
    private val provider: ProviderEntity,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val rateLimiter: ProviderRateLimiter,
    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        streaming = true,
        toolCalling = true,
        vision = true,
        jsonMode = false,
        contextWindow = 200_000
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
            trySend(StreamEvent.Error("Anthropic API key is missing for '${provider.name}'", code = 401))
            close()
            return@callbackFlow
        }

        val (inPrice, outPrice) = modelPricingLookup(request.model)
        val parser = AnthropicSseParser(
            estimatedInputChars = ProviderHttpSupport.estimateInputChars(request),
            inputPricePer1M = inPrice,
            outputPricePer1M = outPrice
        )
        val endpoint = buildEndpointUrl("messages")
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
                    val msg = ex.message ?: "Anthropic request failed"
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
            onEvent = { type, data -> parser.onEvent(type, data) },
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
            return@withContext Result.failure(IllegalStateException("Authentication error (HTTP 401): Anthropic API key is missing"))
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
                val displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull ?: id
                ModelInfo(
                    id = id,
                    displayName = displayName,
                    capabilities = ProviderCapabilities(
                        streaming = true,
                        toolCalling = true,
                        vision = true,
                        jsonMode = false,
                        contextWindow = 200_000
                    )
                )
            }.sortedBy { it.id }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        val modelsResult = listModels()
        if (modelsResult.isSuccess) {
            val count = modelsResult.getOrDefault(emptyList()).size
            return@withContext Result.success("Connected to Anthropic ($count models available)")
        }
        val errMsg = modelsResult.exceptionOrNull()?.message ?: "Connection failed"
        val fallbackModel = probeFallbackModelId?.takeIf { it.isNotBlank() }
        if (fallbackModel != null && !errMsg.contains("401") && !errMsg.contains("403")) {
            val apiKey = keyVault.getKey(provider.keyAlias)?.trim().orEmpty()
            if (apiKey.isNotEmpty()) {
                val endpoint = buildEndpointUrl("messages")
                val payload = buildChatPayload(
                    LlmRequest(
                        model = fallbackModel,
                        messages = listOf(com.example.domain.models.ChatMessage(MessageRole.USER, listOf(Part.Text("Reply OK.")))),
                        temperature = 0.0,
                        maxTokens = 8
                    ),
                    stream = false
                )
                val req = buildAuthorizedRequest(endpoint, apiKey)
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()
                val probe = rateLimiter.withPermit(provider.id) {
                    ProviderHttpSupport.executeWithHttpRetries(httpClient, req)
                }
                if (probe.isSuccess) {
                    return@withContext Result.success("Connected to Anthropic-compatible ($fallbackModel)")
                }
                return@withContext Result.failure(
                    probe.exceptionOrNull() ?: modelsResult.exceptionOrNull() ?: IllegalStateException(errMsg)
                )
            }
        }
        Result.failure(modelsResult.exceptionOrNull() ?: IllegalStateException("Connection failed"))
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
        val systemText = request.messages
            .filter { it.role == MessageRole.SYSTEM }
            .flatMap { it.parts }
            .filterIsInstance<Part.Text>()
            .joinToString("\n\n") { it.text }
            .trim()

        // Anthropic requires strict user/assistant alternation; TOOL messages map to role "user".
        val normalizedTurns = mutableListOf<Pair<String, MutableList<JsonElement>>>()
        request.messages
            .filter { it.role != MessageRole.SYSTEM }
            .forEach { msg ->
                val anthropicRole = if (msg.role == MessageRole.ASSISTANT) "assistant" else "user"
                val contentBlocks = buildContentBlocks(msg.role, msg.parts)
                if (contentBlocks.isNotEmpty()) {
                    val last = normalizedTurns.lastOrNull()
                    if (last != null && last.first == anthropicRole) {
                        last.second.addAll(contentBlocks)
                    } else {
                        normalizedTurns.add(anthropicRole to contentBlocks.toMutableList())
                    }
                }
            }

        val payload = buildJsonObject {
            put("model", request.model)
            put("max_tokens", request.maxTokens ?: DEFAULT_MAX_TOKENS)
            put("temperature", request.temperature)
            put("stream", stream)
            if (systemText.isNotEmpty()) {
                val splitMarker = "\n\n## 6. RUNTIME FACTS"
                val splitIdx = systemText.indexOf(splitMarker)
                if (splitIdx > 0 && splitIdx >= MIN_CACHEABLE_CHARS) {
                    val staticPart = systemText.substring(0, splitIdx)
                    val dynamicPart = systemText.substring(splitIdx + 2)
                    put("system", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", staticPart)
                            put("cache_control", buildJsonObject { put("type", "ephemeral") })
                        })
                        if (dynamicPart.isNotBlank()) {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", dynamicPart)
                            })
                        }
                    })
                } else if (systemText.length >= MIN_CACHEABLE_CHARS) {
                    put("system", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", systemText)
                            put("cache_control", buildJsonObject { put("type", "ephemeral") })
                        })
                    })
                } else {
                    put("system", systemText)
                }
            }
            if (request.tools.isNotEmpty() && capabilities.toolCalling) {
                val sortedTools = request.tools.sortedBy { it.name }
                val toolsJsonLen = sortedTools.sumOf { it.name.length + it.description.length + it.jsonSchema.length }
                val cacheTools = toolsJsonLen >= MIN_CACHEABLE_CHARS
                put("tools", buildJsonArray {
                    sortedTools.forEachIndexed { idx, spec ->
                        add(buildJsonObject {
                            put("name", spec.name)
                            put("description", spec.description)
                            val schemaEl = runCatching { json.parseToJsonElement(spec.jsonSchema) }
                                .getOrElse { buildJsonObject { put("type", "object") } }
                            put("input_schema", schemaEl)
                            if (cacheTools && idx == sortedTools.lastIndex) {
                                put("cache_control", buildJsonObject { put("type", "ephemeral") })
                            }
                        })
                    }
                })
            }
            put("messages", buildJsonArray {
                normalizedTurns.forEach { (role, blocks) ->
                    add(buildJsonObject {
                        put("role", role)
                        put("content", JsonArray(blocks))
                    })
                }
            })
        }
        return payload.toString()
    }

    private fun buildContentBlocks(role: MessageRole, parts: List<Part>): List<JsonElement> {
        val blocks = mutableListOf<JsonElement>()
        parts.forEach { part ->
            when (part) {
                is Part.Text -> if (part.text.isNotEmpty()) {
                    blocks.add(buildJsonObject {
                        put("type", "text")
                        put("text", part.text)
                    })
                }
                is Part.Image -> if (role == MessageRole.USER) {
                    blocks.add(buildJsonObject {
                        put("type", "image")
                        put("source", buildJsonObject {
                            put("type", "base64")
                            put("media_type", part.mimeType)
                            put("data", part.base64Data)
                        })
                    })
                }
                is Part.ToolCall -> if (role == MessageRole.ASSISTANT) {
                    val inputObj = runCatching {
                        json.parseToJsonElement(part.argumentsJson) as? JsonObject
                    }.getOrNull() ?: buildJsonObject { }
                    blocks.add(buildJsonObject {
                        put("type", "tool_use")
                        put("id", part.id)
                        put("name", part.name)
                        put("input", inputObj)
                    })
                }
                is Part.ToolResult -> {
                    blocks.add(buildJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", part.toolCallId)
                        put("content", part.content)
                        if (part.isError) put("is_error", true)
                    })
                }
                is Part.File -> if (part.contentOrUri.isNotEmpty()) {
                    blocks.add(buildJsonObject {
                        put("type", "text")
                        put("text", "[File: ${part.name}]\n${part.contentOrUri}")
                    })
                }
            }
        }
        return blocks
    }

    private fun buildAuthorizedRequest(url: String, apiKey: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("x-api-key", apiKey)
            .header("anthropic-version", ANTHROPIC_VERSION)

    companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"
        const val DEFAULT_MAX_TOKENS = 4096
        const val MIN_CACHEABLE_CHARS = 4_096
    }
}
