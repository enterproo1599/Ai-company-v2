package com.example.domain.engine

import com.example.data.hermes.HermesChunk
import com.example.data.hermes.HermesClient
import com.example.data.hermes.HermesEventMapper
import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentHashMap

/**
 * External Hermes Agent execution engine (`engine = "HERMES"`).
 * Security rules (Phase F2):
 * 1. Only runs for employees marked `hermesTrusted == true`.
 * 2. Never forwards local KeyVault secrets or API keys; sends strictly the task, selected
 *    public attachments/messages, and public project rules.
 * 3. Uses `/v1/runs` + SSE `/events` when supported, falling back to `/v1/chat/completions` otherwise.
 */
class HermesEngine(
    private val client: HermesClient,
    private val mapper: HermesEventMapper,
    private val profile: String? = null
) : AgentEngine {

    override val engineId: String = "HERMES"

    private val activeRemoteRunIds = ConcurrentHashMap<String, String>()

    override fun run(spec: RunSpec): Flow<AgentEvent> = flow {
        if (!spec.employee.hermesTrusted) {
            emit(
                AgentEvent.Failed(
                    spec.runId,
                    "Hermes execution blocked: mark '${spec.employee.name}' as Trusted for Hermes in Team settings before running remotely."
                )
            )
            return@flow
        }

        val caps = client.capabilities().getOrNull()
        val modelUsed = caps?.defaultModel ?: "hermes-agent"
        val sessionId = "emp_${spec.employee.id}_${spec.projectId ?: "solo"}"
        val buf = HermesEventMapper.MutableRunBuffer(spec, modelUsed)

        val safeInstructions = buildString {
            appendLine("Employee role: ${spec.employee.title}")
            if (spec.acceptanceCriteria.isNotBlank()) {
                appendLine("Acceptance criteria: ${spec.acceptanceCriteria}")
            }
            if (!spec.replyLanguageHint.isNullOrBlank()) {
                appendLine("Reply language: ${spec.replyLanguageHint}")
            }
        }.trim()

        if (caps == null || caps.supportsRuns) {
            val handleRes = client.startRun(
                prompt = spec.goal,
                sessionId = sessionId,
                instructions = safeInstructions.takeIf { it.isNotBlank() },
                profile = if (caps?.supportsProfiles == true) profile else null
            )
            if (handleRes.isSuccess) {
                val handle = handleRes.getOrThrow()
                activeRemoteRunIds[spec.runId] = handle.runId
                try {
                    client.runEvents(handle.runId).collect { ev ->
                        val mapped = mapper.mapRunEvent(ev, buf, supportsApprovals = caps?.supportsApprovals == true)
                        mapped.forEach { emit(it) }
                    }
                    return@flow
                } finally {
                    activeRemoteRunIds.remove(spec.runId)
                }
            } else if (caps?.supportsRuns == true && !caps.supportsChatCompletions) {
                emit(AgentEvent.Failed(spec.runId, handleRes.exceptionOrNull()?.message ?: "Hermes /v1/runs failed."))
                return@flow
            }
        }

        // Fallback to OpenAI-compatible /v1/chat/completions stream
        val chatMessages = buildList {
            if (safeInstructions.isNotBlank()) {
                add(ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(safeInstructions))))
            }
            // Strip any raw tool secrets/internal state; pass only plain user/assistant conversation turns
            spec.initialHistory.forEach { msg ->
                val textOnly = msg.parts.filterIsInstance<Part.Text>().map { it.text }.joinToString("\n")
                val safeFiles = msg.parts.filterIsInstance<Part.File>()
                val combinedParts = buildList<Part> {
                    if (textOnly.isNotBlank()) add(Part.Text(textOnly))
                    addAll(safeFiles)
                }
                if (combinedParts.isNotEmpty() && msg.role != MessageRole.SYSTEM) {
                    add(ChatMessage(msg.role, combinedParts))
                }
            }
            add(ChatMessage(MessageRole.USER, listOf(Part.Text(spec.goal))))
        }

        var inTok = 0
        var outTok = 0
        var cost = 0.0
        var emittedCompleted = false
        try {
            client.chat(chatMessages, sessionId = sessionId, stream = true, modelOverride = modelUsed).collect { chunk ->
                when (chunk) {
                    is HermesChunk.TextDelta -> {
                        buf.textBuffer.append(chunk.text)
                        emit(AgentEvent.TextDelta(chunk.text))
                    }
                    is HermesChunk.ToolProgress -> {
                        if (chunk.status.equals("started", true) || chunk.status.equals("running", true)) {
                            buf.stepCounter = (buf.stepCounter + 1).coerceAtLeast(1)
                            emit(AgentEvent.ToolStarted(buf.stepCounter, chunk.callId, chunk.tool, chunk.argumentsJson))
                        } else {
                            val stepNum = buf.stepCounter.coerceAtLeast(1)
                            emit(AgentEvent.ToolFinished(stepNum, chunk.callId, chunk.tool, chunk.success, chunk.durationMs, chunk.summary))
                            buf.traceEntries.add(
                                ToolCallTraceEntry(stepNum, chunk.tool, "hermes_chat", chunk.argumentsJson, chunk.durationMs, chunk.success, chunk.summary)
                            )
                        }
                    }
                    is HermesChunk.Usage -> {
                        inTok = chunk.inTokens
                        outTok = chunk.outTokens
                        cost = chunk.costUsd
                    }
                    is HermesChunk.Done -> {
                        emittedCompleted = true
                        val answer = buf.textBuffer.toString().trim().ifEmpty { "Completed via Hermes chat." }
                        emit(
                            AgentEvent.Completed(
                                runId = spec.runId,
                                summary = answer.lineSequence().firstOrNull().orEmpty().take(200),
                                finalAnswer = answer,
                                modelUsed = modelUsed,
                                usedFallback = false,
                                stepsTaken = buf.stepCounter.coerceAtLeast(1),
                                totalInTokens = inTok,
                                totalOutTokens = outTok,
                                totalCostUsd = cost,
                                traceEntries = buf.traceEntries
                            )
                        )
                    }
                }
            }
            if (!emittedCompleted) {
                val answer = buf.textBuffer.toString().trim().ifEmpty { "Completed via Hermes chat." }
                emit(
                    AgentEvent.Completed(
                        runId = spec.runId,
                        summary = answer.lineSequence().firstOrNull().orEmpty().take(200),
                        finalAnswer = answer,
                        modelUsed = modelUsed,
                        usedFallback = false,
                        stepsTaken = buf.stepCounter.coerceAtLeast(1),
                        totalInTokens = inTok,
                        totalOutTokens = outTok,
                        totalCostUsd = cost,
                        traceEntries = buf.traceEntries
                    )
                )
            }
        } catch (ex: Throwable) {
            emit(AgentEvent.Failed(spec.runId, ex.message ?: "Hermes chat stream failed"))
        }
    }

    override suspend fun stop(runId: String) {
        val remoteId = activeRemoteRunIds.remove(runId) ?: return
        runCatching { client.stopRun(remoteId) }
    }
}
