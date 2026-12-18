package com.example.domain.engine

import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.Part
import com.example.domain.models.ToolSpec
import kotlinx.serialization.Serializable

@Serializable
data class ToolCallTraceEntry(
    val step: Int,
    val tool: String,
    val source: String,
    val argumentsJson: String,
    val durationMs: Long,
    val success: Boolean,
    val outputPreview: String,
    val thought: String? = null
)

@Serializable
data class TaskResultPayload(
    val summary: String,
    val rawOutput: String,
    val modelUsed: String,
    val usedFallback: Boolean,
    val stepsTaken: Int,
    val totalInTokens: Int,
    val totalOutTokens: Int,
    val totalCostUsd: Double,
    val thoughts: List<String> = emptyList()
) {
    val totalTokens: Int get() = totalInTokens + totalOutTokens
    fun formattedTokens(): String = if (totalTokens >= 1_000) {
        String.format(java.util.Locale.US, "%.1fk", totalTokens / 1000.0)
    } else {
        "$totalTokens"
    }
}

data class ToolExecutionOutcome(
    val source: String,
    val content: String,
    val success: Boolean
)

/**
 * Seam for executing role-scoped tools in AgentTurnLoop.
 * Phase 4A defaults to EmptyToolExecutor (no fake/mock tools); Phase 4B injects real tools.
 */
interface AgentToolExecutor {
    suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String): List<ToolSpec>
    suspend fun executeTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        call: Part.ToolCall
    ): ToolExecutionOutcome
}

class EmptyToolExecutor : AgentToolExecutor {
    override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String): List<ToolSpec> = emptyList()

    override suspend fun executeTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        call: Part.ToolCall
    ): ToolExecutionOutcome = ToolExecutionOutcome(
        source = "tool_registry",
        content = "Error: Tool '${call.name}' is not permitted or registered for ${employee.id}.",
        success = false
    )
}

/**
 * Seam invoked when a task enters InReview after AgentTurnLoop succeeds.
 * Phase 4A keeps tasks in InReview; Phase 5B injects the risk-based review chain.
 */
interface TaskReviewHook {
    suspend fun onTaskEnteredReview(projectId: String, taskId: String)
}

class NoOpTaskReviewHook : TaskReviewHook {
    override suspend fun onTaskEnteredReview(projectId: String, taskId: String) = Unit
}
