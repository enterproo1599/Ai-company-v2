package com.example.data.room.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "agent_todos",
    indices = [
        Index(value = ["scopeKey"]),
        Index(value = ["scopeKey", "sortOrder"])
    ]
)
data class AgentTodoEntity(
    @PrimaryKey val id: String,
    val scopeKey: String,
    val itemId: String,
    val text: String,
    val status: String, // pending, in_progress, done, cancelled
    val note: String? = null,
    val sortOrder: Int = 0,
    val updatedAt: Long
)

@Entity(
    tableName = "run_checkpoints",
    indices = [
        Index(value = ["employeeId"]),
        Index(value = ["projectId"]),
        Index(value = ["status", "updatedAt"])
    ]
)
data class RunCheckpointEntity(
    @PrimaryKey val id: String,
    val mode: String, // SOLO, DM, PROJECT_TASK
    val employeeId: String,
    val projectId: String? = null,
    val taskId: String? = null,
    val goal: String,
    val acceptanceCriteria: String = "",
    val historyJson: String,
    val traceJson: String,
    val stateBlock: String = "",
    val stepReached: Int = 0,
    val totalInTokens: Int = 0,
    val totalOutTokens: Int = 0,
    val totalCostUsd: Double = 0.0,
    val pauseReason: String = "",
    val status: String = "PAUSED", // PAUSED, RESUMED, COMPLETED, FAILED
    val createdAt: Long,
    val updatedAt: Long,
    val engine: String = "NATIVE",
    val tracePath: String? = null,
    val cacheReadTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val compactions: Int = 0
)

@Entity(
    tableName = "rule_violations",
    indices = [
        Index(value = ["runId"]),
        Index(value = ["projectId"]),
        Index(value = ["createdAt"])
    ]
)
data class RuleViolationEntity(
    @PrimaryKey val id: String,
    val runId: String,
    val projectId: String? = null,
    val taskId: String? = null,
    val employeeId: String,
    val hookStage: String, // PRE_TOOL_USE, POST_TOOL_USE, STOP
    val ruleKey: String,
    val detail: String,
    val severity: String = "WARN", // WARN, BLOCK, PAUSE
    val createdAt: Long
)

@Entity(
    tableName = "self_test_runs",
    indices = [Index(value = ["startedAt"])]
)
data class SelfTestRunEntity(
    @PrimaryKey val id: String,
    val suiteName: String = "v5_standard_12",
    val passedCount: Int,
    val failedCount: Int,
    val totalCostUsd: Double,
    val avgSteps: Double,
    val avgDurationMs: Long,
    val resultsJson: String,
    val startedAt: Long,
    val finishedAt: Long
)

@Entity(
    tableName = "kanban_cards",
    indices = [
        Index(value = ["projectId", "column"]),
        Index(value = ["updatedAt"])
    ]
)
data class KanbanCardEntity(
    @PrimaryKey val id: String,
    val projectId: String = "global",
    val title: String,
    val description: String = "",
    val column: String = "TODO", // TODO, IN_PROGRESS, REVIEW, DONE, BLOCKED
    val assigneeEmployeeId: String? = null,
    val priority: String = "MEDIUM", // LOW, MEDIUM, HIGH
    val updatedAt: Long,
    val createdAt: Long
)
