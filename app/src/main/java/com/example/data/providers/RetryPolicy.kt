package com.example.data.providers

import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.random.Random

data class RetryConfig(
    val maxRetries: Int = 3,
    val baseDelayMs: Long = 600L,
    val maxDelayMs: Long = 15_000L,
    val maxInlineRetryAfterMs: Long = 5_000L
)

object RetryPolicy {

    fun isRetryableStatus(code: Int): Boolean = code == 429 || code in 500..599

    fun parseRetryAfterMs(retryAfterHeader: String?): Long? {
        val raw = retryAfterHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val seconds = raw.toLongOrNull() ?: return null
        return (seconds.coerceAtLeast(0L)) * 1000L
    }

    /**
     * Avoid sleeping for multi-second Retry-After inside the HTTP adapter when key rotation
     * or provider failover can handle the 429 immediately in FallbackLlmExecutor.
     */
    fun shouldRetryInline(
        code: Int?,
        retryAfterHeader: String?,
        config: RetryConfig = RetryConfig()
    ): Boolean {
        if (code == null || !isRetryableStatus(code)) return false
        if (code == 429) {
            val parsedMs = parseRetryAfterMs(retryAfterHeader)
            if (parsedMs != null && parsedMs > config.maxInlineRetryAfterMs) {
                return false
            }
        }
        return true
    }

    fun computeDelayMs(
        attempt: Int,
        retryAfterHeader: String?,
        config: RetryConfig = RetryConfig(),
        jitterFraction: Double = Random.nextDouble(0.0, 0.25)
    ): Long {
        val retryAfterMs = parseRetryAfterMs(retryAfterHeader)
        if (retryAfterMs != null && retryAfterMs > 0) {
            return min(retryAfterMs, config.maxDelayMs)
        }
        val exp = config.baseDelayMs * (1L shl attempt.coerceIn(0, 6))
        val capped = min(exp, config.maxDelayMs)
        val jitter = (capped * jitterFraction).toLong()
        return min(capped + jitter, config.maxDelayMs)
    }

    suspend fun <T> executeWithRetry(
        config: RetryConfig = RetryConfig(),
        shouldRetry: (Result<T>) -> Boolean,
        retryAfterProvider: (Result<T>) -> String? = { null },
        action: suspend (attempt: Int) -> Result<T>
    ): Result<T> {
        var attempt = 0
        while (true) {
            val result = action(attempt)
            if (result.isSuccess || attempt >= config.maxRetries || !shouldRetry(result)) {
                return result
            }
            val delayMs = computeDelayMs(attempt, retryAfterProvider(result), config)
            delay(delayMs)
            attempt++
        }
    }
}
