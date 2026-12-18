package com.example.domain.engine

import androidx.room.withTransaction
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.MessageScope
import com.example.domain.models.ProjectStatus
import com.example.domain.models.TaskStatus
import com.example.domain.statemachine.ProjectStateMachine
import com.example.domain.statemachine.TaskStateMachine
import com.example.service.NotificationHelper
import java.util.UUID

/**
 * Handles deterministic task failure blocking, the Manager -> COO -> Chairman escalation chain,
 * and project budget overrun pause + approval requests per Sections 7 and 10.
 */
class EscalationManager(
    private val database: AppDatabase,
    private val notificationHelper: NotificationHelper? = null
) {

    suspend fun escalateBlockedTask(
        projectId: String,
        task: TaskEntity,
        reason: String
    ): TaskEntity {
        val cleanReason = reason.trim().ifEmpty { "Execution failed without diagnostic message" }
        val now = System.currentTimeMillis()

        val owner = task.ownerId?.let { database.organizationDao().getEmployee(it) }
        val manager = owner?.managerId?.let { database.organizationDao().getEmployee(it) }
        val coo = database.organizationDao().getEmployee("emp_coo")

        val nextStatus = if (task.status == TaskStatus.Blocked) {
            TaskStatus.Blocked
        } else {
            TaskStateMachine.requireTransition(task.status, TaskStatus.Blocked, task.reworkCount)
        }
        val blockedTask = task.copy(
            status = nextStatus,
            blockedReason = cleanReason,
            updatedAt = now
        )

        val chainSummary = buildString {
            append("Task '${task.title}' (${task.id}) BLOCKED. ")
            append("Owner: ${owner?.name ?: task.ownerId ?: "Unassigned"} -> ")
            if (manager != null) append("Manager: ${manager.name} -> ")
            append("COO: ${coo?.name ?: "COO"} -> ")
            append("Escalated to Chairman. Reason: $cleanReason")
        }

        database.withTransaction {
            database.projectDao().upsertTask(blockedTask)
            database.collaborationDao().insertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    scope = MessageScope.OPS,
                    scopeId = projectId,
                    authorId = owner?.id ?: "scheduler",
                    content = chainSummary,
                    createdAt = now
                )
            )
            database.projectDao().upsertApproval(
                ApprovalEntity(
                    id = UUID.randomUUID().toString(),
                    projectId = projectId,
                    kind = ApprovalKind.ESCALATION,
                    refId = task.id,
                    status = ApprovalStatus.PENDING,
                    requestedAt = now,
                    decidedAt = null,
                    note = cleanReason
                )
            )
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = owner?.id ?: "scheduler",
                    action = "TASK_BLOCKED_ESCALATED",
                    detail = chainSummary,
                    createdAt = now
                )
            )
        }
        notificationHelper?.notifyTaskEscalated(projectId, task.title, cleanReason)
        return blockedTask
    }

    suspend fun requestBudgetApprovalAndPause(
        project: ProjectEntity,
        reason: String
    ): ProjectEntity {
        val now = System.currentTimeMillis()
        val pausedStatus = if (project.status == ProjectStatus.PAUSED) {
            ProjectStatus.PAUSED
        } else {
            ProjectStateMachine.requireTransition(project.status, ProjectStatus.PAUSED)
        }
        val updated = project.copy(status = pausedStatus)

        database.withTransaction {
            database.projectDao().upsertProject(updated)
            database.projectDao().upsertApproval(
                ApprovalEntity(
                    id = UUID.randomUUID().toString(),
                    projectId = project.id,
                    kind = ApprovalKind.BUDGET,
                    refId = project.id,
                    status = ApprovalStatus.PENDING,
                    requestedAt = now,
                    decidedAt = null,
                    note = reason
                )
            )
            database.collaborationDao().insertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    scope = MessageScope.OPS,
                    scopeId = project.id,
                    authorId = "emp_cfo",
                    content = "Budget cap alert on '${project.title}': $reason. Project paused awaiting Chairman approval.",
                    createdAt = now
                )
            )
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "scheduler",
                    action = "BUDGET_EXCEEDED_PAUSED",
                    detail = "${project.title}: $reason",
                    createdAt = now
                )
            )
        }
        notificationHelper?.notifyBudgetAlert(project.id, project.title, reason)
        return updated
    }
}
