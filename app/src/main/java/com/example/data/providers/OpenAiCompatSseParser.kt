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
 * Parses OpenAI-compatible SSE data payloads into unified [StreamEvent] instances.
 * Accumulates tool_calls argument deltas by index and estimates tokens when usage is omitted.
 */
class OpenAiCompatSseParser(
    private val estimatedInputChars: Int,
    private val inputPricePer1M: Double,
    private val outputPricePer1M: Double
) {
    private val json = Json { ignoreUnknownKeys = true }

    private data class ToolCallAccumulator(
        var id: String = "",
        var name: String = "",
        val args: StringBuilder = StringBuilder()
    )

    private val toolCallsByIndex = linkedMapOf<Int, ToolCallAccumulator>()
    private var outputCharCount = 0
    private var usageEmitted = false
    private var doneReceived = false
    private var lastFinishReason: String? = null
    private var errorEmitted = false

    fun onEventData(rawData: String): List<StreamEvent> {
        val data = rawData.trim()
        if (data.isEmpty()) return emptyList()
        if (data == "[DONE]") {
            doneReceived = true
            val events = mutableListOf<StreamEvent>()
            flushToolCalls(events)
            if (!usageEmitted && !errorEmitted) {
                events.add(buildEstimatedUsage())
                usageEmitted = true
            }
            if (!errorEmitted) {
                events.add(StreamEvent.Done(lastFinishReason))
            }
            return events
        }

        val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
            ?: return listOf(StreamEvent.Error("Malformed SSE JSON chunk"))

        val events = mutableListOf<StreamEvent>()

        // Handle provider error object inside SSE payload
        root["error"]?.let { errorEl ->
            val message = extractErrorMessage(errorEl)
            errorEmitted = true
            events.add(StreamEvent.Error(message = message, retryable = false))
            return events
        }

        // Parse choices delta
        val choices = root["choices"]?.jsonArray
        val firstChoice = choices?.firstOrNull()?.jsonObject
        if (firstChoice != null) {
            val finishReason = firstChoice["finish_reason"]?.jsonPrimitive?.contentOrNull
            if (!finishReason.isNullOrBlank()) {
                lastFinishReason = finishReason
            }

            val delta = firstChoice["delta"]?.jsonObject
            if (delta != null) {
                val textDelta = delta["content"]?.jsonPrimitive?.contentOrNull
                    ?: delta["refusal"]?.jsonPrimitive?.contentOrNull
                textDelta?.let { content ->
                    if (content.isNotEmpty()) {
                        outputCharCount += content.length
                        events.add(StreamEvent.TextDelta(content))
                    }
                }

                delta["tool_calls"]?.jsonArray?.forEach { tcEl ->
                    val tcObj = tcEl.jsonObject
                    val index = tcObj["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val acc = toolCallsByIndex.getOrPut(index) { ToolCallAccumulator() }
                    tcObj["id"]?.jsonPrimitive?.contentOrNull?.let { id ->
                        if (id.isNotBlank()) acc.id = id
                    }
                    tcObj["function"]?.jsonObject?.let { fn ->
                        fn["name"]?.jsonPrimitive?.contentOrNull?.let { name ->
                            if (name.isNotBlank()) acc.name += name
                        }
                        fn["arguments"]?.jsonPrimitive?.contentOrNull?.let { argsPart ->
                            acc.args.append(argsPart)
                            outputCharCount += argsPart.length
                        }
                    }
                }
            }

            if (finishReason == "tool_calls") {
                flushToolCalls(events)
            }
        }

        // Parse usage if present in this chunk
        root["usage"]?.takeIf { it is JsonObject }?.jsonObject?.let { usageObj ->
            val inTokens = usageObj["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            val outTokens = usageObj["completion_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            val costUsd = computeCost(inTokens, outTokens)
            usageEmitted = true
            events.add(
                StreamEvent.Usage(
                    inTokens = inTokens,
                    outTokens = outTokens,
                    costUsd = costUsd,
                    estimated = false
                )
            )
        }

        return events
    }

    fun onStreamClosed(): List<StreamEvent> {
        if (doneReceived || errorEmitted) return emptyList()
        val events = mutableListOf<StreamEvent>()
        flushToolCalls(events)
        if (!usageEmitted && outputCharCount > 0) {
            events.add(buildEstimatedUsage())
            usageEmitted = true
        }
        // If finish_reason arrived before EOF without [DONE], treat as graceful completion;
        // otherwise flag unexpected truncation cleanly.
        if (lastFinishReason != null) {
            events.add(StreamEvent.Done(lastFinishReason))
        } else {
            events.add(
                StreamEvent.Error(
                    message = "Stream truncated before completion",
                    retryable = true
                )
            )
        }
        return events
    }

    fun parseNonStreamingResponse(body: String): List<StreamEvent> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return listOf(StreamEvent.Error("Malformed JSON response"))

        root["error"]?.let { errorEl ->
            return listOf(StreamEvent.Error(extractErrorMessage(errorEl)))
        }

        val events = mutableListOf<StreamEvent>()
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
        val finishReason = choice?.get("finish_reason")?.jsonPrimitive?.contentOrNull
        val message = choice?.get("message")?.jsonObject

        val content = message?.get("content")?.jsonPrimitive?.contentOrNull
        if (!content.isNullOrEmpty()) {
            outputCharCount += content.length
            events.add(StreamEvent.TextDelta(content))
        }

        message?.get("tool_calls")?.jsonArray?.forEachIndexed { idx, tcEl ->
            val tcObj = tcEl.jsonObject
            val id = tcObj["id"]?.jsonPrimitive?.contentOrNull ?: "call_$idx"
            val fn = tcObj["function"]?.jsonObject
            val name = fn?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
            val args = fn?.get("arguments")?.jsonPrimitive?.contentOrNull ?: "{}"
            outputCharCount += args.length
            if (name.isNotBlank()) {
                events.add(StreamEvent.ToolCall(id = id, name = name, argumentsJson = args))
            }
        }

        val usageObj = root["usage"]?.takeIf { it is JsonObject }?.jsonObject
        if (usageObj != null) {
            val inTokens = usageObj["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            val outTokens = usageObj["completion_tokens"]?.jsonPrimitive?.intOrNull ?: 0
            events.add(
                StreamEvent.Usage(
                    inTokens = inTokens,
                    outTokens = outTokens,
                    costUsd = computeCost(inTokens, outTokens),
                    estimated = false
                )
            )
        } else {
            events.add(buildEstimatedUsage())
        }

        events.add(StreamEvent.Done(finishReason))
        return events
    }

    private fun flushToolCalls(events: MutableList<StreamEvent>) {
        if (toolCallsByIndex.isEmpty()) return
        toolCallsByIndex.entries.sortedBy { it.key }.forEach { (index, acc) ->
            if (acc.name.isNotBlank()) {
                val resolvedId = acc.id.ifBlank { "call_$index" }
                val resolvedArgs = acc.args.toString().ifBlank { "{}" }
                events.add(
                    StreamEvent.ToolCall(
                        id = resolvedId,
                        name = acc.name,
                        argumentsJson = resolvedArgs
                    )
                )
            }
        }
        toolCallsByIndex.clear()
    }

    private fun buildEstimatedUsage(): StreamEvent.Usage {
        val inTokens = if (estimatedInputChars > 0) ((estimatedInputChars + 3) / 4).coerceAtLeast(1) else 0
        val outTokens = if (outputCharCount > 0) ((outputCharCount + 3) / 4).coerceAtLeast(1) else 0
        return StreamEvent.Usage(
            inTokens = inTokens,
            outTokens = outTokens,
            costUsd = computeCost(inTokens, outTokens),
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

    private fun extractErrorMessage(errorEl: JsonElement): String {
        return if (errorEl is JsonObject) {
            errorEl["message"]?.jsonPrimitive?.contentOrNull
                ?: errorEl.toString()
        } else {
            errorEl.toString()
        }
    }
}
