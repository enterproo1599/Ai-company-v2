package com.example.domain.engine

import com.example.data.room.entity.EmployeeEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID

enum class SubAgentType(val wireName: String) {
    EXPLORE("explore"),
    PLAN("plan"),
    GENERAL("general");

    companion object {
        fun fromWire(raw: String?): SubAgentType = when (raw?.trim()?.lowercase()) {
            "explore", "research" -> EXPLORE
            "plan", "planner" -> PLAN
            else -> GENERAL
        }

        val READ_ONLY_ALLOWED_TOOLS: Set<String> = setOf(
            "file.read", "file.glob", "file.grep", "file.search",
            "workspace.read", "workspace.list",
            "web.search", "web.read",
            "knowledge.search", "kb.search",
            "memory.read", "memory.search", "session.search",
            "skill.list", "skill.view", "skill.read",
            "board.list", "image.view", "calc.eval",
            "tool.search", "company.handbook.read", "task.complete"
        )

        val EXPLORE_ALLOWED_TOOLS: Set<String> = READ_ONLY_ALLOWED_TOOLS

        val PLAN_ALLOWED_TOOLS: Set<String> = READ_ONLY_ALLOWED_TOOLS + setOf("plan.propose")

        const val EXPLORE_MAX_WORDS = 400
    }
}

data class SubAgentRequest(
    val title: String,
    val goal: String,
    val agentType: SubAgentType,
    val parentEmployee: EmployeeEntity,
    val parentAllowedToolNames: Set<String>,
    val targetEmployee: EmployeeEntity? = null,
    val projectId: String,
    val parentRunId: String,
    val parentTaskId: String,
    val acceptanceCriteria: String = ""
)

data class SubAgentResult(
    val childRunId: String,
    val title: String,
    val ownerId: String,
    val agentType: SubAgentType,
    val success: Boolean,
    val finalReport: String,
    val toolCallsCount: Int = 0
)

/**
 * Typed, isolated sub-agent runner (Phase G2 / RC12).
 *
 * Isolation guarantees:
 * 1. Each child executes inside a fresh [RunSpec] with `initialHistory = emptyList()` — ZERO parent transcript leaks in.
 * 2. Toolsets are strictly intersected per [SubAgentType]:
 *    - `explore`: read-only only + capped to <=400 words.
 *    - `plan`: read-only + `plan.propose`.
 *    - `general`: parent's toolset minus `delegate.*`.
 * 3. Only the child's final report returns to the parent; intermediate child tool transcripts stay inside the child's own trace.
 */
class SubAgentExecutor(
    private val runtimeProvider: () -> AgentRuntime,
    private val operationRecorder: OperationEventRecorder? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val runnerOverride: (suspend (SubAgentRequest, Set<String>, String) -> SubAgentResult)? = null
) {
    companion object {
        const val MAX_PARALLEL_SUBAGENTS = 3

        fun computeChildAllowedTools(
            type: SubAgentType,
            parentTools: Set<String>
        ): Set<String> {
            return when (type) {
                SubAgentType.EXPLORE -> SubAgentType.EXPLORE_ALLOWED_TOOLS
                SubAgentType.PLAN -> SubAgentType.PLAN_ALLOWED_TOOLS
                SubAgentType.GENERAL -> {
                    val base = if (parentTools.isEmpty()) setOf(
                        "file.read", "file.write", "file.edit", "file.glob", "file.grep", "file.search",
                        "workspace.list", "workspace.read", "web.search", "web.read", "calc.eval",
                        "todo.manage", "task.complete", "tool.search", "company.handbook.read"
                    ) else parentTools
                    base.filterNot { it.startsWith("delegate.") }.toSet()
                }
            }
        }

        fun enforceWordCap(text: String, maxWords: Int = SubAgentType.EXPLORE_MAX_WORDS): String {
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.size <= maxWords) return text.trim()
            return words.take(maxWords).joinToString(" ") + "…"
        }
    }

    suspend fun runBatch(requests: List<SubAgentRequest>): List<SubAgentResult> = coroutineScope {
        val sem = Semaphore(MAX_PARALLEL_SUBAGENTS)
        requests.map { req ->
            async(ioDispatcher) {
                sem.withPermit { runSingle(req) }
            }
        }.awaitAll()
    }

    suspend fun runSingle(req: SubAgentRequest): SubAgentResult {
        val childRunId = "${req.parentRunId}_child_${UUID.randomUUID().toString().take(8)}"
        val childEmployee = req.targetEmployee ?: req.parentEmployee
        val allowedTools = computeChildAllowedTools(req.agentType, req.parentAllowedToolNames)

        val opId = operationRecorder?.startOperation(
            category = "SUBAGENT",
            projectId = req.projectId,
            taskId = req.parentTaskId,
            employeeId = childEmployee.id,
            title = "Sub-agent [${req.agentType.wireName}]: ${req.title}",
            detail = "childRunId=$childRunId | parentRunId=${req.parentRunId}"
        )
        val startedAt = System.currentTimeMillis()

        val rawOutcome = if (runnerOverride != null) {
            runnerOverride.invoke(req, allowedTools, childRunId)
        } else {
            executeIsolatedRuntime(req, childEmployee, allowedTools, childRunId)
        }

        val boundedReport = if (req.agentType == SubAgentType.EXPLORE) {
            enforceWordCap(rawOutcome.finalReport, SubAgentType.EXPLORE_MAX_WORDS)
        } else {
            rawOutcome.finalReport.trim()
        }
        val finalOutcome = rawOutcome.copy(finalReport = boundedReport)
        val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)

        if (opId != null) {
            operationRecorder?.finishOperation(
                id = opId,
                category = "SUBAGENT",
                projectId = req.projectId,
                taskId = req.parentTaskId,
                employeeId = childEmployee.id,
                title = "Sub-agent [${req.agentType.wireName}]: ${req.title}",
                detail = "childRunId=$childRunId | words=${boundedReport.split(Regex("\\s+")).size}\n${boundedReport.take(400)}",
                status = if (finalOutcome.success) "SUCCESS" else "FAILED",
                durationMs = elapsed
            )
        }
        return finalOutcome
    }

    private suspend fun executeIsolatedRuntime(
        req: SubAgentRequest,
        childEmployee: EmployeeEntity,
        allowedTools: Set<String>,
        childRunId: String
    ): SubAgentResult {
        val typeDirective = when (req.agentType) {
            SubAgentType.EXPLORE -> "ROLE CONSTRAINT (EXPLORE): Read-only inspection only. Answer concisely in <= 400 words."
            SubAgentType.PLAN -> "ROLE CONSTRAINT (PLAN): Read-only inspection only. Return an ordered, numbered step plan."
            SubAgentType.GENERAL -> "ROLE CONSTRAINT (GENERAL): Execute the delegated brief and call task.complete with concrete evidence."
        }
        val isolatedGoal = buildString {
            appendLine(typeDirective)
            appendLine("Delegated Title: ${req.title}")
            append(req.goal.trim())
        }
        val spec = RunSpec(
            runId = childRunId,
            employee = childEmployee,
            goal = isolatedGoal,
            mode = RunMode.SOLO,
            projectId = req.projectId,
            taskId = "${req.parentTaskId}_sub_${req.agentType.wireName}",
            acceptanceCriteria = req.acceptanceCriteria.ifBlank { "Deliver a concise verified report for: ${req.title}" },
            initialHistory = emptyList(), // Strict isolation: zero parent conversation messages
            maxStepsOverride = if (req.agentType == SubAgentType.EXPLORE) 15 else 25,
            allowedToolNamesOverride = allowedTools,
            isSubAgent = true,
            subAgentType = req.agentType.wireName
        )

        var completedEvent: AgentEvent.Completed? = null
        var pausedEvent: AgentEvent.Paused? = null
        var failedEvent: AgentEvent.Failed? = null
        var toolCount = 0

        runtimeProvider().run(spec).collect { ev ->
            when (ev) {
                is AgentEvent.ToolFinished -> toolCount++
                is AgentEvent.Completed -> completedEvent = ev
                is AgentEvent.Paused -> pausedEvent = ev
                is AgentEvent.Failed -> failedEvent = ev
                else -> Unit
            }
        }

        return when {
            completedEvent != null -> SubAgentResult(
                childRunId = childRunId,
                title = req.title,
                ownerId = childEmployee.id,
                agentType = req.agentType,
                success = true,
                finalReport = completedEvent!!.finalAnswer.ifBlank { completedEvent!!.summary },
                toolCallsCount = toolCount
            )
            pausedEvent != null -> SubAgentResult(
                childRunId = childRunId,
                title = req.title,
                ownerId = childEmployee.id,
                agentType = req.agentType,
                success = false,
                finalReport = "Sub-agent paused: ${pausedEvent!!.reason}",
                toolCallsCount = toolCount
            )
            else -> SubAgentResult(
                childRunId = childRunId,
                title = req.title,
                ownerId = childEmployee.id,
                agentType = req.agentType,
                success = false,
                finalReport = "Sub-agent failed: ${failedEvent?.reason ?: "No completion result"}",
                toolCallsCount = toolCount
            )
        }
    }
}
