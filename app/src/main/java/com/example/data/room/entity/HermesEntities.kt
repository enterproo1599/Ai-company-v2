// Ported/adapted from NousResearch/hermes-agent (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
// Upstream references: persistence/conversation/search.py, tools/skill_manager_tool.py,
// cron/jobs.py, tools/mcp/models.py, agent/activity_tracking.py
package com.example.data.room.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "skills",
    indices = [
        Index(value = ["name"], unique = true),
        Index(value = ["category"]),
        Index(value = ["enabled"])
    ]
)
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val category: String,
    val tagsJson: String = "[]",
    val version: String = "1.0.0",
    val markdownBody: String,
    val originTaskId: String? = null,
    val usageCount: Int = 0,
    val successCount: Int = 0,
    val enabled: Boolean = true,
    val trusted: Boolean = true,
    val updatedAt: Long
)

@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "session_messages_fts")
data class SessionMessageFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Long = 0L,
    val content: String
)

@Entity(
    tableName = "automations",
    indices = [Index(value = ["enabled", "nextRunAt"])]
)
data class AutomationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val prompt: String,
    val scheduleKind: String, // PERIODIC_HOURS, DAILY, ONE_SHOT
    val intervalHours: Int = 24,
    val deliveryTarget: String = "NOTIFICATION", // NOTIFICATION, FILE, TELEGRAM, BRIDGE
    val targetEmployeeId: String? = null,
    val modelPin: String? = null,
    val budgetCapUsd: Double = 2.0,
    val enabled: Boolean = true,
    val lastRunAt: Long? = null,
    val nextRunAt: Long,
    val lastStatus: String = "IDLE",
    val lastResultPreview: String? = null,
    val createdAt: Long
)

@Entity(
    tableName = "automation_runs",
    indices = [Index(value = ["automationId", "startedAt"])]
)
data class AutomationRunEntity(
    @PrimaryKey val id: String,
    val automationId: String,
    val status: String, // RUNNING, SUCCESS, FAILED
    val summary: String,
    val deliveryStatus: String,
    val costUsd: Double = 0.0,
    val startedAt: Long,
    val finishedAt: Long? = null
)

@Entity(
    tableName = "mcp_servers",
    indices = [Index(value = ["enabled"])]
)
data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val url: String,
    val transport: String = "HTTP_SSE", // HTTP_SSE, STREAMABLE_HTTP
    val authKeyAlias: String? = null,
    val enabled: Boolean = true,
    val discoveredToolsJson: String = "[]",
    val lastStatus: String = "NOT_CHECKED",
    val lastCheckedAt: Long? = null,
    val createdAt: Long
)

@Entity(tableName = "mounted_folders")
data class MountedFolderEntity(
    @PrimaryKey val id: String,
    val label: String,
    val treeUri: String,
    val readOnly: Boolean = false,
    val addedAt: Long
)

@Entity(
    tableName = "operation_events",
    indices = [
        Index(value = ["createdAt"]),
        Index(value = ["category"]),
        Index(value = ["projectId"])
    ]
)
data class OperationEventEntity(
    @PrimaryKey val id: String,
    val category: String, // TURN, TOOL, SKILL, MEMORY, DELEGATION, MCP, AUTOMATION, TERMUX, BRIDGE, APPROVAL
    val projectId: String? = null,
    val taskId: String? = null,
    val employeeId: String? = null,
    val title: String,
    val detail: String,
    val status: String, // RUNNING, SUCCESS, WARNING, FAILED, PENDING_APPROVAL
    val durationMs: Long = 0L,
    val createdAt: Long
)
