package com.example.data.providers

import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.Part
import com.example.domain.models.StreamEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

internal object ProviderHttpSupport {

    private val json = Json { ignoreUnknownKeys = true }

    fun validateUrlOrError(baseUrl: String): String? {
        return when (ProviderUrlValidator.validateBaseUrl(baseUrl)) {
            UrlValidationStatus.INVALID_URL -> "Invalid base URL: $baseUrl"
            UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED ->
                "Cleartext http:// is blocked for public endpoints ($baseUrl). Use https://"
            UrlValidationStatus.VALID_HTTPS,
            UrlValidationStatus.LOCAL_CLEARTEXT_WARNING -> null
        }
    }

    fun estimateInputChars(request: LlmRequest): Int {
        return request.messages.sumOf { msg ->
            msg.parts.sumOf { part ->
                when (part) {
                    is Part.Text -> part.text.length
                    is Part.ToolResult -> part.content.length + part.name.length
                    is Part.ToolCall -> part.name.length + part.argumentsJson.length
                    is Part.File -> part.contentOrUri.length
                    is Part.Image -> 256
                }
            }
        }
    }

    suspend fun executeWithHttpRetries(
        httpClient: OkHttpClient,
        request: Request,
        retryConfig: RetryConfig = RetryConfig()
    ): Result<String> {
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
                        val msg = buildHttpErrorMessage(response.code, body.take(400), null)
                        val parsedRetryAfterMs = RetryPolicy.parseRetryAfterMs(retryAfter)
                        throw HttpStatusException(response.code, msg, parsedRetryAfterMs)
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

    suspend fun executeSseStream(
        scope: ProducerScope<StreamEvent>,
        httpClient: OkHttpClient,
        rateLimiter: ProviderRateLimiter,
        providerId: String,
        requestBuilder: () -> Request,
        onEvent: (eventType: String?, data: String) -> List<StreamEvent>,
        onClosed: () -> List<StreamEvent>,
        isCancelled: () -> Boolean,
        onActiveEventSource: (EventSource?) -> Unit,
        retryConfig: RetryConfig = RetryConfig()
    ) {
        val factory = EventSources.createFactory(httpClient)
        var attempt = 0

        rateLimiter.withPermit(providerId) {
            while (!isCancelled()) {
                var shouldRetry = false
                var retryAfterHeader: String? = null
                val doneSignal = CompletableDeferred<Unit>()

                val httpRequest = requestBuilder()
                val listener = object : EventSourceListener() {
                    override fun onEvent(
                        eventSource: EventSource,
                        id: String?,
                        type: String?,
                        data: String
                    ) {
                        onEvent(type, data).forEach { scope.trySend(it) }
                    }

                    override fun onClosed(eventSource: EventSource) {
                        onClosed().forEach { scope.trySend(it) }
                        doneSignal.complete(Unit)
                    }

                    override fun onFailure(
                        eventSource: EventSource,
                        t: Throwable?,
                        response: Response?
                    ) {
                        if (isCancelled()) {
                            response?.close()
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
                        val bodySnippet = runCatching { response?.body?.string()?.take(400) }.getOrNull()
                        response?.close()
                        val msg = buildHttpErrorMessage(code, bodySnippet, t)
                        val classified = LlmErrorClassifier.classify(code, msg, parsedRetryAfterMs)
                        scope.trySend(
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

                val es = factory.newEventSource(httpRequest, listener)
                onActiveEventSource(es)
                doneSignal.await()

                if (shouldRetry && !isCancelled()) {
                    val waitMs = RetryPolicy.computeDelayMs(attempt, retryAfterHeader, retryConfig)
                    attempt++
                    delay(waitMs)
                } else {
                    break
                }
            }
        }
    }

    fun buildHttpErrorMessage(code: Int?, bodySnippet: String?, throwable: Throwable?): String {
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
                } ?: obj["message"]?.jsonPrimitive?.contentOrNull ?: raw
            }.getOrDefault(raw)
        }
        return if (detail.isNullOrBlank()) base else "$base — $detail"
    }

    class HttpStatusException(
        val code: Int,
        message: String,
        val retryAfterMs: Long? = null
    ) : IllegalStateException(message)
}
