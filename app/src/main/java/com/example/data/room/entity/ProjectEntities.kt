package com.example.data.room.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.ProjectStatus
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val title: String,
    val request: String,
    val status: ProjectStatus,
    val language: String,
    val briefJson: String? = null,
    val planJson: String? = null,
    val planLocked: Boolean = false,
    val budgetCapUsd: Double = 2.00,
    val spentUsd: Double = 0.0,
    val createdAt: Long
)

@Entity(
    tableName = "tasks",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = EmployeeEntity::class,
            parentColumns = ["id"],
            childColumns = ["ownerId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = EmployeeEntity::class,
            parentColumns = ["id"],
            childColumns = ["reviewerId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["projectId"]),
        Index(value = ["ownerId"]),
        Index(value = ["reviewerId"])
    ]
)
data class TaskEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val title: String,
    val description: String,
    val ownerId: String? = null,
    val reviewerId: String? = null,
    val riskLevel: RiskLevel,
    val acceptanceCriteria: String,
    val status: TaskStatus,
    val reworkCount: Int = 0,
    val resultJson: String? = null,
    val toolTraceJson: String? = null,
    val blockedReason: String? = null,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "task_dependencies",
    primaryKeys = ["taskId", "dependsOnTaskId"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["dependsOnTaskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["taskId"]),
        Index(value = ["dependsOnTaskId"])
    ]
)
data class TaskDependencyEntity(
    val taskId: String,
    val dependsOnTaskId: String
)

@Entity(
    tableName = "approvals",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["projectId"])]
)
data class ApprovalEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val kind: ApprovalKind,
    val refId: String,
    val status: ApprovalStatus,
    val requestedAt: Long,
    val decidedAt: Long? = null,
    val note: String? = null
)

@Entity(
    tableName = "change_requests",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["projectId"])]
)
data class ChangeRequestEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val description: String,
    val impactJson: String,
    val status: ApprovalStatus,
    val createdAt: Long
)
