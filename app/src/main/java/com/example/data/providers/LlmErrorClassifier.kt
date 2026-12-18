package com.example.data.providers

enum class LlmErrorClass {
    AUTH,
    QUOTA_EXHAUSTED,
    RATE_LIMIT,
    TRANSIENT,
    TOOL_UNSUPPORTED,
    CONTEXT_LENGTH_EXCEEDED,
    CONTENT_REFUSAL,
    CLIENT_ERROR,
    UNKNOWN
}

data class ClassifiedLlmError(
    val errorClass: LlmErrorClass,
    val statusCode: Int?,
    val retryAfterMs: Long?,
    val retryable: Boolean,
    val shouldOpenCircuitImmediately: Boolean,
    val shouldTripCircuit: Boolean,
    val shouldRotateKey: Boolean,
    val message: String
)

object LlmErrorClassifier {

    fun classify(
        statusCode: Int? = null,
        message: String? = null,
        retryAfterMs: Long? = null
    ): ClassifiedLlmError {
        val cleanMsg = message?.trim().orEmpty()
        val lower = cleanMsg.lowercase()

        val errorClass = when {
            statusCode == 401 || statusCode == 403 ||
                lower.contains("unauthorized") ||
                lower.contains("invalid api key") ||
                lower.contains("invalid_api_key") ||
                lower.contains("authentication error") ||
                lower.contains("permission denied") ||
                lower.contains("forbidden") -> LlmErrorClass.AUTH

            statusCode == 402 ||
                lower.contains("insufficient_quota") ||
                lower.contains("quota exceeded") ||
                lower.contains("credit balance") ||
                lower.contains("billing") ||
                lower.contains("payment required") -> LlmErrorClass.QUOTA_EXHAUSTED

            statusCode == 429 ||
                lower.contains("rate limit") ||
                lower.contains("rate_limit") ||
                lower.contains("too many requests") -> LlmErrorClass.RATE_LIMIT

            isToolUnsupported(statusCode, lower) -> LlmErrorClass.TOOL_UNSUPPORTED

            statusCode == 413 ||
                lower.contains("context_length") ||
                lower.contains("context length") ||
                lower.contains("maximum context") ||
                lower.contains("too many tokens") ||
                lower.contains("token limit") -> LlmErrorClass.CONTEXT_LENGTH_EXCEEDED

            lower.contains("content_filter") ||
                lower.contains("content filter") ||
                lower.contains("safety") ||
                lower.contains("refusal") ||
                lower.contains("policy violation") -> LlmErrorClass.CONTENT_REFUSAL

            statusCode != null && statusCode in 500..599 -> LlmErrorClass.TRANSIENT

            statusCode == null && (
                lower.contains("timeout") ||
                    lower.contains("timed out") ||
                    lower.contains("connection reset") ||
                    lower.contains("connectexception") ||
                    lower.contains("socket") ||
                    lower.contains("network error") ||
                    lower.contains("eof") ||
                    lower.contains("broken pipe")
                ) -> LlmErrorClass.TRANSIENT

            statusCode in setOf(400, 404, 422) -> LlmErrorClass.CLIENT_ERROR

            else -> LlmErrorClass.UNKNOWN
        }

        val retryable = errorClass == LlmErrorClass.RATE_LIMIT || errorClass == LlmErrorClass.TRANSIENT
        val shouldRotateKey = errorClass == LlmErrorClass.AUTH ||
            errorClass == LlmErrorClass.QUOTA_EXHAUSTED ||
            errorClass == LlmErrorClass.RATE_LIMIT
        val shouldOpenImmediately = errorClass == LlmErrorClass.AUTH || errorClass == LlmErrorClass.QUOTA_EXHAUSTED
        val shouldTrip = errorClass != LlmErrorClass.TOOL_UNSUPPORTED &&
            errorClass != LlmErrorClass.CONTEXT_LENGTH_EXCEEDED &&
            errorClass != LlmErrorClass.CONTENT_REFUSAL &&
            errorClass != LlmErrorClass.CLIENT_ERROR

        return ClassifiedLlmError(
            errorClass = errorClass,
            statusCode = statusCode,
            retryAfterMs = retryAfterMs,
            retryable = retryable,
            shouldOpenCircuitImmediately = shouldOpenImmediately,
            shouldTripCircuit = shouldTrip,
            shouldRotateKey = shouldRotateKey,
            message = cleanMsg.ifEmpty { "Unknown provider error (${errorClass.name})" }
        )
    }

    private fun isToolUnsupported(statusCode: Int?, lower: String): Boolean {
        if (statusCode != null && statusCode !in setOf(400, 404, 422, 500, 501)) {
            return false
        }
        val mentionsTools = lower.contains("tool") || lower.contains("function_call") || lower.contains("function calling")
        val mentionsUnsupported = lower.contains("not support") ||
            lower.contains("unsupported") ||
            lower.contains("not available") ||
            lower.contains("does not accept") ||
            lower.contains("invalid_request_error") ||
            lower.contains("unknown field") ||
            lower.contains("unrecognized")
        return mentionsTools && mentionsUnsupported
    }
}
