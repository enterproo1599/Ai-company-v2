// Ported/adapted from NousResearch/hermes-agent tools/delegate_task_tool.py and agent/subagents/spawn.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.domain.engine

import com.example.data.room.entity.EmployeeEntity
import com.example.data.tools.HermesToolExtension
import com.example.data.tools.WorkspaceManager
import com.example.domain.models.RoleToolCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Exposes Hermes `delegate.task` inside the unified RoleScopedToolExecutor.
 * Uses [SubAgentExecutor] for typed, context-isolated sub-agents (`explore`, `plan`, `general`)
 * when wired, or falls back to [DagScheduler.runDelegatedWave] for legacy callers.
 */
class DelegationToolExtension(
    private val dagSchedulerProvider: () -> DagScheduler,
    private val workspaceManager: WorkspaceManager,
    private val operationRecorder: OperationEventRecorder? = null,
    private val subAgentExecutor: SubAgentExecutor? = null,
    private val employeeLookup: (suspend (String) -> EmployeeEntity?)? = null
) : HermesToolExtension {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        if (toolName != RoleToolCatalog.DELEGATE_TASK) return null

        val taskArray = args["tasks"]?.jsonArray.orEmpty()
        if (taskArray.isEmpty()) {
            return ToolExecutionOutcome("delegate.task", "Provide non-empty 'tasks' array.", false)
        }

        val parsedItems = taskArray.mapNotNull { el ->
            val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.content?.trim().orEmpty()
            val goal = obj["goal"]?.jsonPrimitive?.content?.trim().orEmpty()
            val empId = obj["employee_id"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
            val agentType = SubAgentType.fromWire(obj["agent_type"]?.jsonPrimitive?.content)
            if (title.isBlank() || goal.isBlank()) null else Triple(DelegatedSubtaskSpec(title, goal, empId), agentType, empId)
        }
        if (parsedItems.isEmpty()) {
            return ToolExecutionOutcome("delegate.task", "Each delegated item needs non-empty 'title' and 'goal'.", false)
        }

        // Enforce delegation depth (max 2) and fan-out limits
        val depth = taskId.split("_sub_").size - 1
        if (depth >= 2) {
            return ToolExecutionOutcome("delegate.task", "Delegation blocked: maximum depth (2) reached for task '$taskId'.", false)
        }
        if (parsedItems.size > 4) {
            return ToolExecutionOutcome("delegate.task", "Delegation blocked: maximum 4 parallel child tasks per wave (requested ${parsedItems.size}).", false)
        }
        if (parsedItems.any { it.third == employee.id }) {
            return ToolExecutionOutcome("delegate.task", "Delegation blocked: cycle detected (${employee.id} cannot delegate to itself).", false)
        }

        val started = System.currentTimeMillis()
        val beforeFiles = workspaceManager.listFiles(projectId).map { "${it.path}@v${it.version}" }.toSet()

        val exec = subAgentExecutor
        if (exec != null) {
            val parentTools = runCatching { json.decodeFromString<List<String>>(employee.allowedToolsJson).toSet() }
                .getOrDefault(emptySet())
            val requests = parsedItems.map { (spec, type, empId) ->
                val targetEmp = if (empId != null && employeeLookup != null) employeeLookup.invoke(empId) else null
                SubAgentRequest(
                    title = spec.title,
                    goal = spec.goal,
                    agentType = type,
                    parentEmployee = employee,
                    parentAllowedToolNames = parentTools,
                    targetEmployee = targetEmp,
                    projectId = projectId,
                    parentRunId = taskId,
                    parentTaskId = taskId
                )
            }
            val subResults = runCatching { exec.runBatch(requests) }
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(0L)
            if (subResults.isFailure) {
                return ToolExecutionOutcome("delegate.task", "Delegation failed: ${subResults.exceptionOrNull()?.message}", false)
            }
            val outcomes = subResults.getOrThrow()
            val afterFiles = workspaceManager.listFiles(projectId)
                .filter { "${it.path}@v${it.version}" !in beforeFiles }
                .map { "${it.path} (v${it.version})" }
            val formatted = buildString {
                appendLine("Delegated sub-agents finished (${outcomes.count { it.success }}/${outcomes.size} succeeded in ${elapsed}ms):")
                outcomes.forEachIndexed { idx, res ->
                    appendLine()
                    appendLine("${idx + 1}. [${if (res.success) "DONE" else "FAILED"}] (${res.agentType.wireName}) ${res.title} (childRunId=${res.childRunId}, owner=${res.ownerId})")
                    appendLine(res.finalReport)
                }
                if (afterFiles.isNotEmpty()) {
                    appendLine()
                    appendLine("Verified child workspace files produced: ${afterFiles.joinToString(", ")}")
                }
            }.trim()
            return ToolExecutionOutcome("delegate://$taskId", formatted, outcomes.all { it.success })
        }

        val specs = parsedItems.map { it.first }
        val opId = operationRecorder?.startOperation(
            category = "DELEGATION",
            projectId = projectId,
            taskId = taskId,
            employeeId = employee.id,
            title = "${employee.name} delegated ${specs.size} parallel subtask(s)",
            detail = specs.joinToString(", ") { it.title }
        )

        val results = runCatching {
            dagSchedulerProvider().runDelegatedWave(
                projectId = projectId,
                parentTaskId = taskId,
                requesterId = employee.id,
                specs = specs
            )
        }

        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(0L)
        if (results.isFailure) {
            val err = results.exceptionOrNull()?.message ?: "Delegation error"
            if (opId != null) {
                operationRecorder?.finishOperation(
                    id = opId,
                    category = "DELEGATION",
                    projectId = projectId,
                    taskId = taskId,
                    employeeId = employee.id,
                    title = "${employee.name} delegation failed",
                    detail = err,
                    status = "FAILED",
                    durationMs = elapsed
                )
            }
            return ToolExecutionOutcome("delegate.task", "Delegation failed: $err", false)
        }

        val outcomes = results.getOrThrow()
        val afterFiles = workspaceManager.listFiles(projectId)
            .filter { "${it.path}@v${it.version}" !in beforeFiles }
            .map { "${it.path} (v${it.version})" }

        val formatted = buildString {
            appendLine("Delegation wave finished (${outcomes.count { it.success }}/${outcomes.size} succeeded in ${elapsed}ms):")
            outcomes.forEachIndexed { idx, res ->
                appendLine()
                appendLine("${idx + 1}. [${if (res.success) "DONE" else "FAILED"}] ${res.title} (${res.taskId}, owner=${res.ownerId})")
                appendLine(res.rawOutput.take(1_500))
            }
            if (afterFiles.isNotEmpty()) {
                appendLine()
                appendLine("Verified child workspace files produced: ${afterFiles.joinToString(", ")}")
            }
        }.trim()

        val allOk = outcomes.all { it.success }
        if (opId != null) {
            operationRecorder?.finishOperation(
                id = opId,
                category = "DELEGATION",
                projectId = projectId,
                taskId = taskId,
                employeeId = employee.id,
                title = "${employee.name}: ${outcomes.count { it.success }}/${outcomes.size} delegated tasks complete",
                detail = formatted.take(600),
                status = if (allOk) "SUCCESS" else "WARNING",
                durationMs = elapsed
            )
        }
        return ToolExecutionOutcome("delegate://$taskId", formatted, allOk)
    }
}
