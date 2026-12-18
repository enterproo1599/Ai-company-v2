package com.example.data.providers

import com.example.domain.models.ChatMessage
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.StreamEvent
import com.example.domain.models.ToolSpec
import kotlinx.coroutines.withTimeoutOrNull

data class CapabilityProbeReport(
    val updatedCapabilities: ProviderCapabilities,
    val summary: String,
    val latencyMs: Long
)

/**
 * Executes real, minimal-token live probes against an [LlmProvider] to verify
 * actual runtime support for chat/streaming, JSON mode, tool calling, and optionally vision.
 * Never fabricates probe results.
 */
class CapabilityProbeService {

    companion object {
        // Minimal 1x1 transparent PNG
        private const val TINY_PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII="

        private val PING_TOOL = ToolSpec(
            name = "echo_ping",
            description = "Returns the provided ping token to verify tool calling support.",
            jsonSchema = """{"type":"object","properties":{"token":{"type":"string"}},"required":["token"]}"""
        )
    }

    suspend fun probeModel(
        adapterFactory: (ProviderCapabilities) -> LlmProvider,
        modelId: String,
        currentCaps: ProviderCapabilities,
        includeVision: Boolean = false
    ): Result<CapabilityProbeReport> = runCatching {
        val started = System.currentTimeMillis()

        // 1. Connectivity & streaming vs non-streaming check
        val streamingAttempt = runMinimalTurn(
            provider = adapterFactory(currentCaps.copy(streaming = true, jsonMode = false, toolCalling = false)),
            request = LlmRequest(
                model = modelId,
                messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("Reply with OK.")))),
                temperature = 0.0,
                maxTokens = 16
            )
        )
        var verifiedStreaming = currentCaps.streaming
        if (streamingAttempt.isFailure) {
            val errMsg = streamingAttempt.exceptionOrNull()?.message.orEmpty()
            val isAuthOrMissing = streamingAttempt.isAuthOrNotFoundError(errMsg)
            if (isAuthOrMissing) {
                throw IllegalStateException(errMsg)
            }
            // Retry non-streaming
            val nonStreamAttempt = runMinimalTurn(
                provider = adapterFactory(currentCaps.copy(streaming = false, jsonMode = false, toolCalling = false)),
                request = LlmRequest(
                    model = modelId,
                    messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("Reply with OK.")))),
                    temperature = 0.0,
                    maxTokens = 16
                )
            )
            if (nonStreamAttempt.isFailure) {
                throw IllegalStateException(
                    nonStreamAttempt.exceptionOrNull()?.message ?: streamingAttempt.exceptionOrNull()?.message ?: "Probe failed"
                )
            }
            verifiedStreaming = false
        } else {
            verifiedStreaming = true
        }

        // 2. JSON Mode probe
        val jsonProbe = runMinimalTurn(
            provider = adapterFactory(currentCaps.copy(streaming = verifiedStreaming, jsonMode = true, toolCalling = false)),
            request = LlmRequest(
                model = modelId,
                messages = listOf(
                    ChatMessage(MessageRole.SYSTEM, listOf(Part.Text("Output ONLY JSON."))),
                    ChatMessage(MessageRole.USER, listOf(Part.Text("Return {\"ok\":true}")))
                ),
                temperature = 0.0,
                maxTokens = 24,
                jsonMode = true
            )
        )
        val verifiedJsonMode = jsonProbe.getOrNull()?.text?.let { txt ->
            val trimmed = txt.trim()
            trimmed.contains("{") && trimmed.contains("}")
        } ?: false

        // 3. Native Tool Calling probe (must succeed AND emit a real ToolCall or accept tools schema)
        val toolProbe = runMinimalTurn(
            provider = adapterFactory(currentCaps.copy(streaming = verifiedStreaming, jsonMode = false, toolCalling = true)),
            request = LlmRequest(
                model = modelId,
                messages = listOf(
                    ChatMessage(MessageRole.USER, listOf(Part.Text("Call tool echo_ping with token='ping'.")))
                ),
                tools = listOf(PING_TOOL),
                temperature = 0.0,
                maxTokens = 32
            )
        )
        val verifiedToolCalling = toolProbe.getOrNull()?.sawToolCall == true

        // 4. Optional Vision probe
        val verifiedVision = if (includeVision) {
            val visionProbe = runMinimalTurn(
                provider = adapterFactory(currentCaps.copy(streaming = verifiedStreaming, vision = true, toolCalling = false)),
                request = LlmRequest(
                    model = modelId,
                    messages = listOf(
                        ChatMessage(
                            MessageRole.USER,
                            listOf(
                                Part.Text("Reply OK if you see this image."),
                                Part.Image("image/png", TINY_PNG_BASE64)
                            )
                        )
                    ),
                    temperature = 0.0,
                    maxTokens = 16
                )
            )
            visionProbe.isSuccess
        } else {
            currentCaps.vision
        }

        val now = System.currentTimeMillis()
        val latency = (now - started).coerceAtLeast(1L)
        val summary = buildString {
            append("stream=")
            append(if (verifiedStreaming) "yes" else "no")
            append(", tools=")
            append(if (verifiedToolCalling) "native" else "structured-fallback")
            append(", json=")
            append(if (verifiedJsonMode) "yes" else "no")
            if (includeVision) {
                append(", vision=")
                append(if (verifiedVision) "yes" else "no")
            }
            append(" (${latency}ms)")
        }

        CapabilityProbeReport(
            updatedCapabilities = currentCaps.copy(
                streaming = verifiedStreaming,
                toolCalling = verifiedToolCalling,
                jsonMode = verifiedJsonMode,
                vision = verifiedVision,
                lastProbedAt = now,
                probeSummary = summary
            ),
            summary = summary,
            latencyMs = latency
        )
    }

    private data class TurnProbeResult(
        val text: String,
        val sawToolCall: Boolean
    )

    private suspend fun runMinimalTurn(
        provider: LlmProvider,
        request: LlmRequest
    ): Result<TurnProbeResult> {
        val outcome = withTimeoutOrNull(20_000L) {
            runCatching {
                val sb = StringBuilder()
                var sawToolCall = false
                var sawDone = false
                var err: String? = null
                provider.chat(request).collect { event ->
                    when (event) {
                        is StreamEvent.TextDelta -> sb.append(event.text)
                        is StreamEvent.ToolCall -> sawToolCall = true
                        is StreamEvent.Done -> sawDone = true
                        is StreamEvent.Error -> err = event.message
                        is StreamEvent.Usage -> Unit
                    }
                }
                if (err != null && sb.isEmpty() && !sawToolCall) {
                    throw IllegalStateException(err)
                }
                if (sb.isEmpty() && !sawToolCall && !sawDone) {
                    throw IllegalStateException("Empty probe response")
                }
                TurnProbeResult(
                    text = if (sawToolCall && sb.isEmpty()) "[tool_call_ok]" else sb.toString(),
                    sawToolCall = sawToolCall
                )
            }
        }
        return outcome ?: Result.failure(IllegalStateException("Probe timed out after 20s"))
    }

    private fun <T> Result<T>.isAuthOrNotFoundError(msg: String): Boolean {
        val lower = msg.lowercase()
        return lower.contains("401") ||
            lower.contains("403") ||
            lower.contains("404") ||
            lower.contains("authentication") ||
            lower.contains("api key")
    }
}
