package com.example.domain.repository

import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.CeoIntakeResult
import com.example.domain.models.ClarifyingQuestionItem
import com.example.domain.models.CooRoutingResult
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.RiskLevel
import kotlinx.coroutines.flow.Flow

data class PendingAttachment(
    val uri: String,
    val mime: String,
    val sizeBytes: Long
)

interface ProjectRepository {
    fun observeProjects(): Flow<List<ProjectEntity>>
    suspend fun getProject(projectId: String): ProjectEntity?
    suspend fun createProject(
        rawRequest: String,
        language: String,
        attachments: List<PendingAttachment> = emptyList()
    ): Result<String>
    suspend fun submitProjectAndRunAutonomously(
        rawRequest: String,
        language: String,
        attachments: List<PendingAttachment> = emptyList()
    ): Result<String>
    suspend fun continueAutonomousPipeline(projectId: String): Result<Unit> = Result.success(Unit)
    suspend fun getPendingClarifications(projectId: String): List<ClarifyingQuestionItem>
    suspend fun submitClarificationAnswers(projectId: String, answers: Map<Int, String>): Result<CeoIntakeResult>
    suspend fun executeCooRouting(projectId: String): Result<CooRoutingResult>

    suspend fun generatePlan(projectId: String): Result<ProjectPlanDto>
    suspend fun updateTaskBeforeLock(
        projectId: String,
        taskId: String,
        title: String,
        description: String,
        ownerId: String,
        reviewerId: String,
        riskLevel: RiskLevel,
        acceptanceCriteria: String
    ): Result<Unit>
    suspend fun reorderTaskBeforeLock(projectId: String, taskId: String, moveUp: Boolean): Result<Unit>
    suspend fun approveAndLockPlan(projectId: String, note: String? = null): Result<Unit>
    suspend fun lockPlan(projectId: String): Result<Unit>
    suspend fun rejectPlan(projectId: String, reason: String): Result<Unit>

    fun observeAutoApprovePlans(): Flow<Boolean>
    suspend fun setAutoApprovePlans(enabled: Boolean)

    fun observeTasks(projectId: String): Flow<List<TaskEntity>>
    fun observeDependencies(projectId: String): Flow<List<TaskDependencyEntity>>
    fun observeApprovals(projectId: String): Flow<List<ApprovalEntity>>
    fun observeAllPendingApprovals(): Flow<List<ApprovalEntity>>
    fun observeChangeRequests(projectId: String): Flow<List<ChangeRequestEntity>>
    fun observeReviews(taskId: String): Flow<List<ReviewEntity>>
    fun observeProjectReviews(projectId: String): Flow<List<ReviewEntity>>
    fun observeProjectFiles(projectId: String): Flow<List<com.example.data.room.entity.FileRecordEntity>>
    suspend fun readWorkspaceText(projectId: String, relativePath: String): Result<String>

    suspend fun submitChangeRequest(
        projectId: String,
        description: String,
        impactSummary: String,
        addedTasks: List<PlannedTaskDto> = emptyList()
    ): Result<String>

    suspend fun decideChangeRequest(
        changeRequestId: String,
        approve: Boolean,
        note: String? = null
    ): Result<Unit>

    suspend fun startExecution(projectId: String): Result<Unit>
    suspend fun pauseExecution(projectId: String): Result<Unit>
    suspend fun resumeExecution(projectId: String): Result<Unit>
    suspend fun stopExecution(projectId: String): Result<Unit>
    suspend fun unblockTask(projectId: String, taskId: String, note: String? = null): Result<Unit>

    suspend fun runFinalQa(projectId: String): Result<Boolean>
    suspend fun decideSignOff(projectId: String, approve: Boolean, note: String? = null): Result<Unit>
    suspend fun archiveProject(projectId: String): Result<Unit>
    suspend fun approveBudgetOverrunAndResume(projectId: String, approvalId: String, newBudgetCapUsd: Double? = null): Result<Unit>
}
