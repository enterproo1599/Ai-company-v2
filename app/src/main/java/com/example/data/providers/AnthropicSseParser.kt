package com.example.data.providers

import com.example.domain.models.StreamEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Parses Anthropic Messages API SSE events (`message_start`, `content_block_start`,
 * `content_block_delta`, `content_block_stop`, `message_delta`, `message_stop`, `error`)
 * into unified [StreamEvent] instances.
 */
class AnthropicSseParser(
    private val estimatedInputChars: Int,
    private val inputPricePer1M: Double,
    private val outputPricePer1M: Double
) {
    private val json = Json { ignoreUnknownKeys = true }

    private data class ToolBlockAccumulator(
        val id: String,
        val name: String,
        val args: StringBuilder = StringBuilder(),
        var initialInputJson: String? = null
    )

    private val openToolBlocks = linkedMapOf<Int, ToolBlockAccumulator>()
    private var outputCharCount = 0
    private var inputTokens = 0
    private var outputTokens = 0
    private var cacheReadTokens = 0
    private var cacheWriteTokens = 0
    private var hasExplicitUsage = false
    private var lastStopReason: String? = null
    private var messageStopReceived = false
    private var errorEmitted = false

    fun onEvent(eventType: String?, rawData: String): List<StreamEvent> {
        val data = rawData.trim()
        if (data.isEmpty()) return emptyList()

        val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
            ?: return listOf(StreamEvent.Error("Malformed Anthropic SSE JSON payload"))

        val resolvedType = root["type"]?.jsonPrimitive?.contentOrNull
            ?: eventType?.trim()
            ?: return emptyList()

        val events = mutableListOf<StreamEvent>()
        when (resolvedType) {
            "ping" -> Unit

            "message_start" -> {
                val message = root["message"]?.takeIf { it is JsonObject }?.jsonObject
                val usage = message?.get("usage")?.takeIf { it is JsonObject }?.jsonObject
                if (usage != null) {
                    val baseIn = usage["input_tokens"]?.jsonPrimitive?.intOrNull ?: 0
                    val cacheCreate = usage["cache_creation_input_tokens"]?.jsonPrimitive?.intOrNull ?: 0
                    val cacheRead = usage["cache_read_input_tokens"]?.jsonPrimitive?.intOrNull ?: 0
                    cacheWriteTokens = cacheCreate
                    cacheReadTokens = cacheRead
                    inputTokens = baseIn + cacheCreate + cacheRead
                    usage["output_tokens"]?.jsonPrimitive?.intOrNull?.let { out ->
                        if (out > outputTokens) outputTokens = out
                    }
                    hasExplicitUsage = true
                }
            }

            "content_block_start" -> {
                val index = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                val block = root["content_block"]?.takeIf { it is JsonObject }?.jsonObject ?: return emptyList()
                when (block["type"]?.jsonPrimitive?.contentOrNull) {
                    "text" -> {
                        val initialText = block["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (initialText.isNotEmpty()) {
                            outputCharCount += initialText.length
                            events.add(StreamEvent.TextDelta(initialText))
                        }
                    }
                    "tool_use" -> {
                        val id = block["id"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "toolu_$index" }
                        val name = block["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val initialInput = block["input"]?.takeIf { it is JsonObject }?.jsonObject
                            ?.takeIf { it.isNotEmpty() }?.toString()
                        if (name.isNotBlank()) {
                            openToolBlocks[index] = ToolBlockAccumulator(
                                id = id,
                                name = name,
                                initialInputJson = initialInput
                            )
                        }
                    }
                }
            }

            "content_block_delta" -> {
                val index = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                val delta = root["delta"]?.takeIf { it is JsonObject }?.jsonObject ?: return emptyList()
                when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                    "text_delta" -> {
                        val text = delta["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (text.isNotEmpty()) {
                            outputCharCount += text.length
                            events.add(StreamEvent.TextDelta(text))
                        }
                    }
                    "input_json_delta" -> {
                        val partial = delta["partial_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (partial.isNotEmpty()) {
                            outputCharCount += partial.length
                            openToolBlocks[index]?.args?.append(partial)
                        }
                    }
                    "thinking_delta" -> {
                        val thinking = delta["thinking"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        outputCharCount += thinking.length
                    }
                }
            }

            "content_block_stop" -> {
                val index = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                openToolBlocks.remove(index)?.let { acc ->
                    events.add(buildToolCallEvent(acc))
                }
            }

            "message_delta" -> {
                val delta = root["delta"]?.takeIf { it is JsonObject }?.jsonObject
                delta?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { reason ->
                    if (reason.isNotBlank()) lastStopReason = reason
                }
                val usage = root["usage"]?.takeIf { it is JsonObject }?.jsonObject
                if (usage != null) {
                    usage["input_tokens"]?.jsonPrimitive?.intOrNull?.let { inTok ->
                        if (inTok > 0) inputTokens = inTok
                    }
                    usage["output_tokens"]?.jsonPrimitive?.intOrNull?.let { outTok ->
                        outputTokens = outTok
                    }
                    hasExplicitUsage = true
                }
            }

            "message_stop" -> {
                messageStopReceived = true
                flushRemainingTools(events)
                if (!errorEmitted) {
                    events.add(buildFinalUsageEvent())
                    events.add(StreamEvent.Done(lastStopReason))
                }
            }

            "error" -> {
                errorEmitted = true
                val errorObj = root["error"]?.takeIf { it is JsonObject }?.jsonObject
                val errorType = errorObj?.get("type")?.jsonPrimitive?.contentOrNull.orEmpty()
                val msg = errorObj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: extractErrorMessage(root["error"])
                val retryable = errorType == "overloaded_error" || errorType == "rate_limit_error"
                events.add(StreamEvent.Error(message = msg, retryable = retryable))
            }
        }
        return events
    }

    fun onStreamClosed(): List<StreamEvent> {
        if (messageStopReceived || errorEmitted) return emptyList()
        val events = mutableListOf<StreamEvent>()
        flushRemainingTools(events)
        if (hasExplicitUsage || outputCharCount > 0) {
            events.add(buildFinalUsageEvent())
        }
        events.add(
            StreamEvent.Error(
                message = "Anthropic stream truncated before message_stop",
                retryable = true
            )
        )
        return events
    }

    fun parseNonStreamingResponse(body: String): List<StreamEvent> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return listOf(StreamEvent.Error("Malformed Anthropic JSON response"))

        if (root["type"]?.jsonPrimitive?.contentOrNull == "error" || root["error"] != null) {
            return listOf(StreamEvent.Error(extractErrorMessage(root["error"] ?: root)))
        }

        val events = mutableListOf<StreamEvent>()
        val stopReason = root["stop_reason"]?.jsonPrimitive?.contentOrNull

        root["content"]?.jsonArray?.forEachIndexed { idx, blockEl ->
            val block = blockEl.jsonObject
            when (block["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> {
                    val text = block["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (text.isNotEmpty()) {
                        outputCharCount += text.length
                        events.add(StreamEvent.TextDelta(text))
                    }
                }
                "tool_use" -> {
                    val id = block["id"]?.jsonPrimitive?.contentOrNull ?: "toolu_$idx"
                    val name = block["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val args = block["input"]?.toString() ?: "{}"
                    outputCharCount += args.length
                    if (name.isNotBlank()) {
                        events.add(StreamEvent.ToolCall(id = id, name = name, argumentsJson = args))
                    }
                }
            }
        }

        val usage = root["usage"]?.takeIf { it is JsonObject }?.jsonObject
        if (usage != null) {
            val baseIn = usage["input_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            val cacheCreate = usage["cache_creation_input_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            val cacheRead = usage["cache_read_input_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            cacheWriteTokens = cacheCreate
            cacheReadTokens = cacheRead
            inputTokens = baseIn + cacheCreate + cacheRead
            outputTokens = usage["output_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            hasExplicitUsage = true
        }
        events.add(buildFinalUsageEvent())
        events.add(StreamEvent.Done(stopReason))
        return events
    }

    private fun flushRemainingTools(events: MutableList<StreamEvent>) {
        if (openToolBlocks.isEmpty()) return
        openToolBlocks.entries.sortedBy { it.key }.forEach { (_, acc) ->
            events.add(buildToolCallEvent(acc))
        }
        openToolBlocks.clear()
    }

    private fun buildToolCallEvent(acc: ToolBlockAccumulator): StreamEvent.ToolCall {
        val rawArgs = acc.args.toString().trim()
        val resolvedArgs = when {
            rawArgs.isNotEmpty() -> rawArgs
            !acc.initialInputJson.isNullOrBlank() -> acc.initialInputJson!!
            else -> "{}"
        }
        return StreamEvent.ToolCall(
            id = acc.id,
            name = acc.name,
            argumentsJson = resolvedArgs
        )
    }

    private fun buildFinalUsageEvent(): StreamEvent.Usage {
        if (hasExplicitUsage) {
            return StreamEvent.Usage(
                inTokens = inputTokens,
                outTokens = outputTokens,
                costUsd = computeCost(inputTokens, outputTokens),
                estimated = false,
                cacheReadTokens = cacheReadTokens,
                cacheWriteTokens = cacheWriteTokens
            )
        }
        val estIn = if (estimatedInputChars > 0) ((estimatedInputChars + 3) / 4).coerceAtLeast(1) else 0
        val estOut = if (outputCharCount > 0) ((outputCharCount + 3) / 4).coerceAtLeast(1) else 0
        return StreamEvent.Usage(
            inTokens = estIn,
            outTokens = estOut,
            costUsd = computeCost(estIn, estOut),
            estimated = true
        )
    }

    private fun computeCost(inTokens: Int, outTokens: Int): Double {
        val safeIn = ModelPricingCatalog.sanitizePricePer1M(inputPricePer1M)
        val safeOut = ModelPricingCatalog.sanitizePricePer1M(outputPricePer1M)
        val raw = (inTokens.coerceAtLeast(0) / 1_000_000.0) * safeIn +
            (outTokens.coerceAtLeast(0) / 1_000_000.0) * safeOut
        return ModelPricingCatalog.sanitizeCostUsd(raw)
    }

    private fun extractErrorMessage(el: JsonElement?): String {
        if (el == null) return "Anthropic API error"
        return if (el is JsonObject) {
            el["message"]?.jsonPrimitive?.contentOrNull ?: el.toString()
        } else {
            el.toString()
        }
    }
}
