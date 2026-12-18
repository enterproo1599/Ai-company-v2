package com.example.data.providers

import com.example.data.room.entity.ProviderEntity
import com.example.data.security.KeyVault
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.ModelInfo
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.StreamEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

class OpenAiCompatProvider(
    private val provider: ProviderEntity,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val rateLimiter: ProviderRateLimiter,
    override val capabilities: ProviderCapabilities = ProviderCapabilities(),
    private val modelPricingLookup: (String) -> Pair<Double, Double> = { 0.0 to 0.0 },
    private val probeFallbackModelId: String? = null
) : LlmProvider {

    private val json = Json { ignoreUnknownKeys = true }
    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    override fun chat(request: LlmRequest): Flow<StreamEvent> = callbackFlow {
        val validation = ProviderUrlValidator.validateBaseUrl(provider.baseUrl)
        if (validation == UrlValidationStatus.INVALID_URL || validation == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
            trySend(StreamEvent.Error("Invalid or blocked base URL: ${provider.baseUrl}"))
            close()
            return@callbackFlow
        }

        val apiKey = keyVault.getKey(provider.keyAlias)?.trim().orEmpty()
        val (inPrice, outPrice) = modelPricingLookup(request.model)
        val estimatedInputChars = request.messages.sumOf { msg ->
            msg.parts.sumOf { part ->
                when (part) {
                    is Part.Text -> part.text.length
                    is Part.ToolResult -> part.content.length
                    is Part.ToolCall -> part.name.length + part.argumentsJson.length
                    is Part.File -> part.contentOrUri.length
                    is Part.Image -> 256
                }
            }
        }

        val endpoint = buildEndpointUrl("chat/completions")
        val payload = buildChatPayload(request, stream = capabilities.streaming)
        val parser = OpenAiCompatSseParser(
            estimatedInputChars = estimatedInputChars,
            inputPricePer1M = inPrice,
            outputPricePer1M = outPrice
        )

        if (!capabilities.streaming) {
            val httpRequest = buildAuthorizedRequest(endpoint, apiKey)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()

            val result = rateLimiter.withPermit(provider.id) {
                executeWithHttpRetries(httpRequest)
            }
            result.fold(
                onSuccess = { body ->
                    parser.parseNonStreamingResponse(body).forEach { trySend(it) }
                },
                onFailure = { ex ->
                    val httpEx = ex as? HttpStatusException
                    val code = httpEx?.code
                    val msg = ex.message ?: "Request failed"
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
        val factory = EventSources.createFactory(httpClient)
        val retryConfig = RetryConfig()
        var attempt = 0

        rateLimiter.withPermit(provider.id) {
            while (!cancelled) {
                var shouldRetry = false
                var retryAfterHeader: String? = null
                val doneSignal = kotlinx.coroutines.CompletableDeferred<Unit>()

                val httpRequest = buildAuthorizedRequest(endpoint, apiKey)
                    .header("Accept", "text/event-stream")
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()

                val listener = object : EventSourceListener() {
                    override fun onEvent(
                        eventSource: EventSource,
                        id: String?,
                        type: String?,
                        data: String
                    ) {
                        parser.onEventData(data).forEach { trySend(it) }
                    }

                    override fun onClosed(eventSource: EventSource) {
                        parser.onStreamClosed().forEach { trySend(it) }
                        doneSignal.complete(Unit)
                    }

                    override fun onFailure(
                        eventSource: EventSource,
                        t: Throwable?,
                        response: Response?
                    ) {
                        if (cancelled) {
                            doneSignal.complete(Unit)
                            return
                        }
                        val code = response?.code
                        val rawRetryAfter = response?.header("Retry-After")
                        val parsedRetryAfterMs = RetryPolicy.parseRetryAfterMs(rawRetryAfter)
                        if (RetryPolicy.shouldRetryInline(code, rawRetryAfter, retryConfig) && attempt < retryConfig.maxRetries) {
                            shouldRetry = true
                            retryAfterHeader = rawRetryAfter
                            response?.close()
                            doneSignal.complete(Unit)
                            return
                        }
                        val bodySnippet = runCatching { response?.body?.string()?.take(300) }.getOrNull()
                        response?.close()
                        val msg = buildHttpErrorMessage(code, bodySnippet, t)
                        val classified = LlmErrorClassifier.classify(code, msg, parsedRetryAfterMs)
                        trySend(
                            StreamEvent.Error(
                                message = msg,
                                code = code,
                                retryable = classified.retryable,
                                retryAfterMs = parsedRetryAfterMs,
                                errorClass = classified.errorClass
                            )
                        )
                        doneSignal.complete(Unit)
                    }
                }

                activeEventSource = factory.newEventSource(httpRequest, listener)
                doneSignal.await()

                if (shouldRetry && !cancelled) {
                    val waitMs = RetryPolicy.computeDelayMs(attempt, retryAfterHeader, retryConfig)
                    attempt++
                    delay(waitMs)
                } else {
                    break
                }
            }
        }

        close()
        awaitClose {
            cancelled = true
            activeEventSource?.cancel()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun listModels(): Result<List<ModelInfo>> = withContext(Dispatchers.IO) {
        val validation = ProviderUrlValidator.validateBaseUrl(provider.baseUrl)
        if (validation == UrlValidationStatus.INVALID_URL || validation == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
            return@withContext Result.failure(IllegalArgumentException("Invalid or blocked base URL"))
        }

        val apiKey = keyVault.getKey(provider.keyAlias)?.trim().orEmpty()
        val endpoint = buildEndpointUrl("models")
        val request = buildAuthorizedRequest(endpoint, apiKey).get().build()

        val bodyResult = rateLimiter.withPermit(provider.id) {
            executeWithHttpRetries(request)
        }
        bodyResult.mapCatching { body ->
            val root = json.parseToJsonElement(body).jsonObject
            val dataArray = root["data"]?.jsonArray ?: JsonArray(emptyList())
            dataArray.mapNotNull { el ->
                val obj = el.jsonObject
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val reportedContext = listOf("context_length", "max_model_len", "context_window")
                    .firstNotNullOfOrNull { key ->
                        obj[key]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                    }
                    ?.takeIf { it >= 1024 }
                val effectiveCaps = if (reportedContext != null) {
                    capabilities.copy(contextWindow = reportedContext)
                } else {
                    capabilities
                }
                ModelInfo(
                    id = id,
                    displayName = id,
                    capabilities = effectiveCaps
                )
            }.sortedBy { it.id }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        val modelsResult = listModels()
        if (modelsResult.isSuccess) {
            val count = modelsResult.getOrDefault(emptyList()).size
            return@withContext Result.success("Connected ($count models available)")
        }
        val errMsg = modelsResult.exceptionOrNull()?.message ?: "Connection failed"
        // For endpoints where GET /models is unavailable or restricted (e.g. NVIDIA/custom inference relays),
        // fall back to a minimal chat inference check if a target model is configured.
        val fallbackModel = probeFallbackModelId?.takeIf { it.isNotBlank() }
        if (fallbackModel != null && !errMsg.contains("401") && !errMsg.contains("403")) {
            val validation = ProviderUrlValidator.validateBaseUrl(provider.baseUrl)
            if (validation == UrlValidationStatus.INVALID_URL || validation == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
                return@withContext Result.failure(IllegalArgumentException(errMsg))
            }
            val apiKey = keyVault.getKey(provider.keyAlias)?.trim().orEmpty()
            val probeReq = LlmRequest(
                model = fallbackModel,
                messages = listOf(
                    com.example.domain.models.ChatMessage(MessageRole.USER, listOf(Part.Text("Reply with OK.")))
                ),
                temperature = 0.0,
                maxTokens = 8
            )
            val endpoint = buildEndpointUrl("chat/completions")
            val payload = buildChatPayload(probeReq, stream = false)
            val httpRequest = buildAuthorizedRequest(endpoint, apiKey)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
            val inferenceRes = rateLimiter.withPermit(provider.id) {
                executeWithHttpRetries(httpRequest)
            }
            if (inferenceRes.isSuccess) {
                return@withContext Result.success("Connected via inference probe ($fallbackModel)")
            }
            return@withContext Result.failure(
                inferenceRes.exceptionOrNull() ?: IllegalStateException(errMsg)
            )
        }
        Result.failure(IllegalStateException(errMsg))
    }

    private suspend fun executeWithHttpRetries(request: Request): Result<String> {
        val retryConfig = RetryConfig()
        var attempt = 0
        while (true) {
            var retryAfter: String? = null
            var code: Int? = null
            val callResult = runCatching {
                httpClient.newCall(request).execute().use { response ->
                    code = response.code
                    retryAfter = response.header("Retry-After")
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw HttpStatusException(
                            response.code,
                            buildHttpErrorMessage(response.code, body.take(300), null),
                            RetryPolicy.parseRetryAfterMs(retryAfter)
                        )
                    }
                    body
                }
            }
            if (callResult.isSuccess) return callResult
            val retryable = RetryPolicy.shouldRetryInline(code, retryAfter, retryConfig)
            if (!retryable || attempt >= retryConfig.maxRetries) {
                return callResult
            }
            delay(RetryPolicy.computeDelayMs(attempt, retryAfter, retryConfig))
            attempt++
        }
    }

    private fun buildAuthorizedRequest(url: String, apiKey: String): Request.Builder {
        val builder = Request.Builder().url(url)
        if (apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer $apiKey")
        }
        return builder
    }

    internal fun buildEndpointUrl(path: String): String {
        val cleanBase = provider.baseUrl.trim().trimEnd('/')
        val cleanPath = path.trimStart('/')
        val lower = cleanBase.lowercase()
        val alreadyVersioned = lower.endsWith("/v1") ||
            lower.endsWith("/v1beta/openai") ||
            lower.endsWith("/v3/openai") ||
            lower.endsWith("/v1/openai") ||
            lower.endsWith("/paas/v4") ||
            Regex("""/v\d+$""").containsMatchIn(lower)
        return if (alreadyVersioned) {
            "$cleanBase/$cleanPath"
        } else {
            "$cleanBase/v1/$cleanPath"
        }
    }

    private fun buildChatPayload(request: LlmRequest, stream: Boolean): String {
        val jsonObj = buildJsonObject {
            put("model", request.model)
            put("temperature", request.temperature)
            request.maxTokens?.let { put("max_tokens", it) }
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
                                if (textContent.isNotEmpty()) put("content", textContent) else put("content", JsonPrimitive(""))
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
                                                is Part.Text -> {
                                                    if (part.text.isNotEmpty()) {
                                                        add(buildJsonObject {
                                                            put("type", "text")
                                                            put("text", part.text)
                                                        })
                                                    }
                                                }
                                                is Part.Image -> {
                                                    add(buildJsonObject {
                                                        put("type", "image_url")
                                                        put("image_url", buildJsonObject {
                                                            put("url", "data:${part.mimeType};base64,${part.base64Data}")
                                                        })
                                                    })
                                                }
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

    private fun buildHttpErrorMessage(code: Int?, bodySnippet: String?, throwable: Throwable?): String {
        val base = when (code) {
            401, 403 -> "Authentication error (HTTP $code): check your API key"
            404 -> "Endpoint or model not found (HTTP 404)"
            429 -> "Rate limited (HTTP 429)"
            null -> throwable?.message ?: "Network error"
            else -> "HTTP $code error"
        }
        val detail = bodySnippet?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching {
                val obj = json.parseToJsonElement(raw).jsonObject
                obj["error"]?.let { err ->
                    if (err is JsonObject) err["message"]?.jsonPrimitive?.contentOrNull else err.toString()
                } ?: raw
            }.getOrDefault(raw)
        }
        return if (detail.isNullOrBlank()) base else "$base — $detail"
    }

    private class HttpStatusException(
        val code: Int,
        message: String,
        val retryAfterMs: Long? = null
    ) : IllegalStateException(message)
}
