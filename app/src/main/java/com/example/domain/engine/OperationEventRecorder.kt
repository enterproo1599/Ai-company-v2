// Ported/adapted from NousResearch/hermes-agent agent/activity_tracking.py (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.domain.engine

import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.OperationEventEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Unified telemetry recorder powering the Live Operations Console tab and mirroring
 * durable entries into AuditLogEntity.
 */
class OperationEventRecorder(
    private val database: AppDatabase
) {
    fun observeOperations(limit: Int = 300): Flow<List<OperationEventEntity>> =
        database.hermesDao().observeOperationEvents(limit)

    fun observeRunning(): Flow<List<OperationEventEntity>> =
        database.hermesDao().observeRunningOperations()

    suspend fun startOperation(
        id: String = UUID.randomUUID().toString(),
        category: String,
        projectId: String? = null,
        taskId: String? = null,
        employeeId: String? = null,
        title: String,
        detail: String
    ): String {
        val now = System.currentTimeMillis()
        database.hermesDao().upsertOperationEvent(
            OperationEventEntity(
                id = id,
                category = category,
                projectId = projectId,
                taskId = taskId,
                employeeId = employeeId,
                title = title.take(180),
                detail = detail.take(1_200),
                status = "RUNNING",
                durationMs = 0L,
                createdAt = now
            )
        )
        return id
    }

    suspend fun finishOperation(
        id: String,
        category: String,
        projectId: String? = null,
        taskId: String? = null,
        employeeId: String? = null,
        title: String,
        detail: String,
        status: String,
        durationMs: Long = 0L,
        mirrorToAudit: Boolean = true
    ) {
        val now = System.currentTimeMillis()
        database.hermesDao().upsertOperationEvent(
            OperationEventEntity(
                id = id,
                category = category,
                projectId = projectId,
                taskId = taskId,
                employeeId = employeeId,
                title = title.take(180),
                detail = detail.take(1_500),
                status = status,
                durationMs = durationMs.coerceAtLeast(0L),
                createdAt = now
            )
        )
        if (mirrorToAudit) {
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = employeeId ?: "hermes_brain",
                    action = "${category}_${status}",
                    detail = "$title — ${detail.take(300)}",
                    createdAt = now
                )
            )
        }
    }

    suspend fun recordInstant(
        category: String,
        projectId: String? = null,
        taskId: String? = null,
        employeeId: String? = null,
        title: String,
        detail: String,
        status: String = "SUCCESS",
        durationMs: Long = 0L,
        mirrorToAudit: Boolean = true
    ) {
        finishOperation(
            id = UUID.randomUUID().toString(),
            category = category,
            projectId = projectId,
            taskId = taskId,
            employeeId = employeeId,
            title = title,
            detail = detail,
            status = status,
            durationMs = durationMs,
            mirrorToAudit = mirrorToAudit
        )
    }

    suspend fun clearAll() {
        database.hermesDao().clearOperationEvents()
    }
}
