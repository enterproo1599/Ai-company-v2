package com.example.data.room.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "learning_events",
    indices = [
        Index(value = ["status"]),
        Index(value = ["runId"]),
        Index(value = ["kind", "status"]),
        Index(value = ["createdAt"])
    ]
)
data class LearningEventEntity(
    @PrimaryKey val id: String,
    val runId: String,
    val kind: String, // MEMORY, SKILL, CURATOR
    val status: String, // PENDING, APPLIED, REJECTED, ROLLED_BACK
    val payloadJson: String,
    val risk: String, // LOW, HIGH
    val createdAt: Long,
    val appliedAt: Long? = null
)

@Entity(
    tableName = "skill_versions",
    indices = [
        Index(value = ["skillId", "createdAt"])
    ]
)
data class SkillVersionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val skillId: String,
    val version: String,
    val body: String,
    val changeNote: String = "",
    val createdBy: String = "AGENT", // AGENT, USER, CURATOR
    val createdAt: Long
)

@Entity(tableName = "skill_stats")
data class SkillStatsEntity(
    @PrimaryKey val skillId: String,
    val uses: Int = 0,
    val successes: Int = 0,
    val failures: Int = 0,
    val consecutiveFailures: Int = 0,
    val lastUsedAt: Long = 0L,
    val needsReview: Boolean = false
)

@Entity(tableName = "nudge_state")
data class NudgeStateEntity(
    @PrimaryKey val key: String,
    val counter: Int = 0,
    val lastAt: Long = 0L
)

/**
 * Standalone FTS4 index across messages and run summaries for fast cross-session recall (Phase D1/D4).
 */
@Fts4
@Entity(tableName = "session_fts")
data class SessionFtsEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "rowid") val rowId: Int = 0,
    val runId: String,
    val kind: String, // MESSAGE, SUMMARY
    val title: String,
    val content: String,
    val createdAtIso: String
)

@Entity(
    tableName = "eval_runs",
    indices = [
        Index(value = ["scenarioId"]),
        Index(value = ["modelId"]),
        Index(value = ["createdAt"])
    ]
)
data class EvalRunEntity(
    @PrimaryKey val id: String,
    val scenarioId: String,
    val category: String,
    val providerId: String,
    val modelId: String,
    val passed: Boolean,
    val steps: Int,
    val toolCalls: Int,
    val toolParseFailures: Int,
    val compactions: Int,
    val costUsd: Double,
    val durationMs: Long,
    val checksJson: String,
    val skippedReason: String? = null,
    val tracePath: String? = null,
    val createdAt: Long
)

@Entity(
    tableName = "model_reliability",
    indices = [Index(value = ["providerId", "modelId"], unique = true)]
)
data class ModelReliabilityEntity(
    @PrimaryKey val id: String, // "$providerId::$modelId"
    val providerId: String,
    val modelId: String,
    val filesCodePassRate: Double? = null,
    val nativeToolSuccessRate: Double? = null,
    val repairRate: Double? = null,
    val totalEvalRuns: Int = 0,
    val updatedAt: Long
)

@Entity(tableName = "runtime_facts")
data class RuntimeFactsEntity(
    @PrimaryKey val backend: String,
    val os: String = "android",
    val pythonVersion: String? = null,
    val nodeVersion: String? = null,
    val gitVersion: String? = null,
    val pipVersion: String? = null,
    val diskFreeMb: Long? = null,
    val sidecarVersion: String? = null,
    val internetOk: Boolean = false,
    val probedAt: Long
)

@Entity(
    tableName = "hermes_servers",
    indices = [Index(value = ["enabled"])]
)
data class HermesServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val baseUrl: String,
    val tokenKeyAlias: String? = null,
    val enabled: Boolean = true,
    val lastStatus: String = "UNKNOWN",
    val lastCheckedAt: Long? = null,
    val createdAt: Long
)

@Entity(tableName = "telegram_state")
data class TelegramStateEntity(
    @PrimaryKey val id: String = "default",
    val enabled: Boolean = false,
    val lastOffset: Long = 0L,
    val allowlistedChatIdsJson: String = "[]",
    val updatedAt: Long = 0L
)
