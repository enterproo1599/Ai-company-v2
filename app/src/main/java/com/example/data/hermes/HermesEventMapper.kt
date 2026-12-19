package com.example.data.hermes

import com.example.data.room.AppDatabase
import com.example.domain.engine.AgentEvent
import com.example.domain.engine.CompletionEvidence
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.RunSpec
import com.example.domain.engine.ToolCallTraceEntry
import com.example.domain.engine.TraceRecorder
import com.example.domain.engine.TraceStepEntry
import com.example.domain.engine.TraceToolCall
import com.example.domain.engine.TraceToolResult
import com.example.domain.engine.TraceUsage

/**
 * Translates real Hermes SSE events and chat chunks into the app's unified [AgentEvent] contract,
 * persists live step cards via [OperationEventRecorder], and records `run_trace.jsonl` (`engine="hermes"`).
 */
class HermesEventMapper(
    private val database: AppDatabase,
    private val operationRecorder: OperationEventRecorder? = null,
    private val traceRecorder: TraceRecorder? = null
) {
    class MutableRunBuffer(
        val spec: RunSpec,
        val modelUsed: String = "hermes-agent"
    ) {
        var stepCounter: Int = 0
        val textBuffer = StringBuilder()
        val traceEntries = mutableListOf<ToolCallTraceEntry>()
        val openToolOps = mutableMapOf<String, String>()
    }

    suspend fun mapRunEvent(
        event: HermesEvent,
        buf: MutableRunBuffer,
        supportsApprovals: Boolean
    ): List<AgentEvent> {
        val out = mutableListOf<AgentEvent>()
        val effectiveRunId = buf.spec.runId
        when (event) {
            is HermesEvent.Started -> {
                buf.stepCounter = 1
                operationRecorder?.recordInstant(
                    category = "HERMES",
                    projectId = buf.spec.projectId,
                    taskId = buf.spec.taskId,
                    employeeId = buf.spec.employee.id,
                    title = "Hermes run started (${event.model ?: buf.modelUsed})",
                    detail = "remoteRunId=${event.runId}, session=${event.sessionId ?: "-"}",
                    status = "RUNNING"
                )
                traceRecorder?.appendStep(
                    effectiveRunId,
                    TraceStepEntry(
                        t = System.currentTimeMillis(),
                        step = buf.stepCounter,
                        role = "assistant",
                        engine = "hermes",
                        text = "Hermes run started: ${event.runId}"
                    )
                )
            }
            is HermesEvent.Thought -> {
                buf.stepCounter = (buf.stepCounter + 1).coerceAtLeast(1)
                out.add(AgentEvent.Thought(buf.stepCounter, event.text))
                traceRecorder?.appendStep(
                    effectiveRunId,
                    TraceStepEntry(
                        t = System.currentTimeMillis(),
                        step = buf.stepCounter,
                        role = "assistant",
                        engine = "hermes",
                        text = event.text
                    )
                )
            }
            is HermesEvent.TextDelta -> {
                buf.textBuffer.append(event.text)
                out.add(AgentEvent.TextDelta(event.text))
            }
            is HermesEvent.ToolProgress -> {
                if (event.status.equals("started", ignoreCase = true) || event.status.equals("running", ignoreCase = true)) {
                    buf.stepCounter = (buf.stepCounter + 1).coerceAtLeast(1)
                    out.add(AgentEvent.ToolStarted(buf.stepCounter, event.callId, event.tool, event.arguments))
                    val opId = operationRecorder?.startOperation(
                        category = "HERMES_TOOL",
                        projectId = buf.spec.projectId,
                        taskId = buf.spec.taskId,
                        employeeId = buf.spec.employee.id,
                        title = "Hermes: ${event.tool}",
                        detail = event.arguments.ifBlank { event.output }.take(240)
                    )
                    if (opId != null) buf.openToolOps[event.callId] = opId
                    traceRecorder?.appendStep(
                        effectiveRunId,
                        TraceStepEntry(
                            t = System.currentTimeMillis(),
                            step = buf.stepCounter,
                            role = "assistant",
                            engine = "hermes",
                            toolCalls = listOf(TraceToolCall(event.callId, event.tool, event.arguments.take(400)))
                        )
                    )
                } else {
                    val stepNum = buf.stepCounter.coerceAtLeast(1)
                    val ok = event.success && !event.status.equals("failed", ignoreCase = true)
                    out.add(
                        AgentEvent.ToolFinished(
                            step = stepNum,
                            callId = event.callId,
                            tool = event.tool,
                            success = ok,
                            durationMs = event.durationMs,
                            outputPreview = event.output.take(300)
                        )
                    )
                    buf.traceEntries.add(
                        ToolCallTraceEntry(
                            step = stepNum,
                            tool = event.tool,
                            source = "hermes_server",
                            argumentsJson = event.arguments.take(400),
                            durationMs = event.durationMs,
                            success = ok,
                            outputPreview = event.output.take(400)
                        )
                    )
                    val opId = buf.openToolOps.remove(event.callId)
                    if (opId != null) {
                        operationRecorder?.finishOperation(
                            id = opId,
                            category = "HERMES_TOOL",
                            projectId = buf.spec.projectId,
                            taskId = buf.spec.taskId,
                            employeeId = buf.spec.employee.id,
                            title = "Hermes: ${event.tool}",
                            detail = event.output.take(300),
                            status = if (ok) "SUCCESS" else "FAILED",
                            durationMs = event.durationMs
                        )
                    }
                    traceRecorder?.appendStep(
                        effectiveRunId,
                        TraceStepEntry(
                            t = System.currentTimeMillis(),
                            step = stepNum,
                            role = "tool",
                            engine = "hermes",
                            toolResults = listOf(TraceToolResult(event.callId, event.tool, ok, event.output.take(1500), null, event.durationMs)),
                            ms = event.durationMs
                        )
                    )
                }
            }
            is HermesEvent.ApprovalRequested -> {
                if (supportsApprovals) {
                    val stepNum = buf.stepCounter.coerceAtLeast(1)
                    out.add(
                        AgentEvent.NeedsApproval(
                            runId = effectiveRunId,
                            checkpointId = event.approvalId,
                            callSignature = "${event.tool}:${event.approvalId}",
                            tool = event.tool,
                            argumentsJson = event.commandPreview,
                            ruleKey = "hermes_remote_approval",
                            reason = event.reason,
                            preview = event.commandPreview
                        )
                    )
                    out.add(AgentEvent.Paused(effectiveRunId, event.approvalId, event.reason, canResume = true))
                }
            }
            is HermesEvent.Completed -> {
                val finalAnswer = buf.textBuffer.toString().ifBlank { event.summary }.ifBlank { "Hermes task completed." }
                val summary = event.summary.ifBlank { finalAnswer.lineSequence().firstOrNull().orEmpty().take(200) }
                traceRecorder?.appendStep(
                    effectiveRunId,
                    TraceStepEntry(
                        t = System.currentTimeMillis(),
                        step = buf.stepCounter.coerceAtLeast(1),
                        role = "assistant",
                        engine = "hermes",
                        text = summary,
                        usage = TraceUsage(event.inTokens, event.outTokens, 0, 0, event.costUsd)
                    )
                )
                operationRecorder?.recordInstant(
                    category = "HERMES",
                    projectId = buf.spec.projectId,
                    taskId = buf.spec.taskId,
                    employeeId = buf.spec.employee.id,
                    title = "Hermes run completed",
                    detail = summary.take(240),
                    status = "SUCCESS"
                )
                out.add(
                    AgentEvent.Completed(
                        runId = effectiveRunId,
                        summary = summary,
                        finalAnswer = finalAnswer,
                        modelUsed = buf.modelUsed,
                        usedFallback = false,
                        stepsTaken = buf.stepCounter.coerceAtLeast(1),
                        totalInTokens = event.inTokens,
                        totalOutTokens = event.outTokens,
                        totalCostUsd = event.costUsd,
                        traceEntries = buf.traceEntries,
                        evidence = CompletionEvidence(summary = summary)
                    )
                )
            }
            is HermesEvent.Failed -> {
                out.add(AgentEvent.Failed(effectiveRunId, event.reason))
            }
        }
        return out
    }
}
