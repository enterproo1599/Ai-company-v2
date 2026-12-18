package com.example.data.providers

import com.example.domain.models.StreamEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Parses Google Gemini `:streamGenerateContent?alt=sse` and `:generateContent` payloads
 * into unified [StreamEvent] instances.
 */
class GeminiSseParser(
    private val estimatedInputChars: Int,
    private val inputPricePer1M: Double,
    private val outputPricePer1M: Double
) {
    private val json = Json { ignoreUnknownKeys = true }

    private var outputCharCount = 0
    private var toolCallCounter = 0
    private var latestInTokens = 0
    private var latestOutTokens = 0
    private var hasExplicitUsage = false
    private var lastFinishReason: String? = null
    private var errorEmitted = false
    private var closedHandled = false

    fun onEventData(rawData: String): List<StreamEvent> {
        val data = rawData.trim()
        if (data.isEmpty() || data == "[DONE]") return emptyList()

        val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
            ?: return listOf(StreamEvent.Error("Malformed Gemini SSE JSON payload"))

        val events = mutableListOf<StreamEvent>()
        root["error"]?.let { errorEl ->
            errorEmitted = true
            events.add(StreamEvent.Error(extractErrorMessage(errorEl), retryable = false))
            return events
        }

        parseCandidateAndUsage(root, events)
        return events
    }

    fun onStreamClosed(): List<StreamEvent> {
        if (closedHandled || errorEmitted) return emptyList()
        closedHandled = true
        val events = mutableListOf<StreamEvent>()
        if (hasExplicitUsage || outputCharCount > 0) {
            events.add(buildFinalUsageEvent())
        }
        if (lastFinishReason != null) {
            events.add(StreamEvent.Done(lastFinishReason))
        } else {
            events.add(
                StreamEvent.Error(
                    message = "Gemini stream truncated before completion",
                    retryable = true
                )
            )
        }
        return events
    }

    fun parseNonStreamingResponse(body: String): List<StreamEvent> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return listOf(StreamEvent.Error("Malformed Gemini JSON response"))

        root["error"]?.let { errorEl ->
            return listOf(StreamEvent.Error(extractErrorMessage(errorEl)))
        }

        val events = mutableListOf<StreamEvent>()
        parseCandidateAndUsage(root, events)
        events.add(buildFinalUsageEvent())
        events.add(StreamEvent.Done(lastFinishReason))
        return events
    }

    private fun parseCandidateAndUsage(root: JsonObject, events: MutableList<StreamEvent>) {
        val firstCandidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        if (firstCandidate != null) {
            firstCandidate["finishReason"]?.jsonPrimitive?.contentOrNull?.let { reason ->
                if (reason.isNotBlank()) lastFinishReason = reason
            }

            val parts = firstCandidate["content"]?.jsonObject?.get("parts")?.jsonArray
            parts?.forEach { partEl ->
                val partObj = partEl.jsonObject
                val isThought = partObj["thought"]?.jsonPrimitive?.booleanOrNull == true
                if (!isThought) {
                    partObj["text"]?.jsonPrimitive?.contentOrNull?.let { text ->
                        if (text.isNotEmpty()) {
                            outputCharCount += text.length
                            events.add(StreamEvent.TextDelta(text))
                        }
                    }
                }
                partObj["functionCall"]?.takeIf { it is JsonObject }?.jsonObject?.let { fn ->
                    val name = fn["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val args = fn["args"]?.toString() ?: "{}"
                    if (name.isNotBlank()) {
                        toolCallCounter++
                        outputCharCount += args.length
                        events.add(
                            StreamEvent.ToolCall(
                                id = "gemini_call_$toolCallCounter",
                                name = name,
                                argumentsJson = args
                            )
                        )
                    }
                }
            }
        }

        root["usageMetadata"]?.takeIf { it is JsonObject }?.jsonObject?.let { usage ->
            val prompt = usage["promptTokenCount"]?.jsonPrimitive?.intOrNull ?: 0
            val candidates = usage["candidatesTokenCount"]?.jsonPrimitive?.intOrNull
                ?: usage["totalTokenCount"]?.jsonPrimitive?.intOrNull?.let { total ->
                    (total - prompt).coerceAtLeast(0)
                }
                ?: 0
            latestInTokens = prompt
            latestOutTokens = candidates
            hasExplicitUsage = true
        }
    }

    private fun buildFinalUsageEvent(): StreamEvent.Usage {
        if (hasExplicitUsage) {
            return StreamEvent.Usage(
                inTokens = latestInTokens,
                outTokens = latestOutTokens,
                costUsd = computeCost(latestInTokens, latestOutTokens),
                estimated = false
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

    private fun extractErrorMessage(errorEl: JsonElement): String {
        return if (errorEl is JsonObject) {
            errorEl["message"]?.jsonPrimitive?.contentOrNull ?: errorEl.toString()
        } else {
            errorEl.toString()
        }
    }
}
