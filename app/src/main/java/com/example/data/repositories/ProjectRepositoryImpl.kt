package com.example.data.repositories

import androidx.room.withTransaction
import com.example.data.room.AppDatabase
import com.example.data.room.dao.ProjectDao
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.AttachmentEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.CeoIntakeResult
import com.example.domain.models.ChangeRequestImpactDto
import com.example.domain.models.ClarifyingQuestionItem
import com.example.domain.models.CooRoutingResult
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ProjectStatus
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.domain.engine.DagScheduler
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.PendingAttachment
import com.example.domain.repository.ProjectRepository
import com.example.domain.statemachine.TaskStateMachine
import com.example.domain.usecases.CeoIntakeAgent
import com.example.domain.usecases.CooRoutingAgent
import com.example.domain.usecases.PlanValidator
import com.example.domain.usecases.PmoPlanningAgent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

class ProjectRepositoryImpl(
    private val database: AppDatabase,
    private val projectDao: ProjectDao,
    private val organizationRepository: OrganizationRepository,
    private val ceoIntakeAgent: CeoIntakeAgent,
    private val cooRoutingAgent: CooRoutingAgent,
    private val pmoPlanningAgent: PmoPlanningAgent,
    private val dagScheduler: DagScheduler? = null,
    private val finalDeliveryCoordinator: com.example.domain.usecases.FinalDeliveryCoordinator? = null,
    private val workspaceManager: com.example.data.tools.WorkspaceManager? = null,
    private val backgroundExecutionController: com.example.service.BackgroundExecutionController? = null,
    private val notificationHelper: com.example.service.NotificationHelper? = null
) : ProjectRepository {

    companion object {
        const val KEY_AUTO_APPROVE_PLANS = "auto_approve_plans"
        private const val KEY_INTAKE_QUESTIONS_PREFIX = "intake_questions_"
        private const val KEY_EXTERNAL_BLOCKERS_PREFIX = "intake_external_blockers_"
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun observeProjects(): Flow<List<ProjectEntity>> =
        projectDao.observeProjects()

    override suspend fun getProject(projectId: String): ProjectEntity? =
        projectDao.getProject(projectId)

    override suspend fun getPendingClarifications(projectId: String): List<ClarifyingQuestionItem> {
        val raw = database.storageDao().getSetting("$KEY_INTAKE_QUESTIONS_PREFIX$projectId")
            ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<ClarifyingQuestionItem>>(raw) }
            .getOrDefault(emptyList())
    }

    override fun observeTasks(projectId: String): Flow<List<TaskEntity>> =
        projectDao.observeTasks(projectId)

    override fun observeDependencies(projectId: String): Flow<List<TaskDependencyEntity>> =
        projectDao.observeDependenciesForProject(projectId)

    override fun observeApprovals(projectId: String): Flow<List<ApprovalEntity>> =
        projectDao.observeApprovals(projectId)

    override fun observeAllPendingApprovals(): Flow<List<ApprovalEntity>> =
        projectDao.observeAllPendingApprovals()

    override fun observeChangeRequests(projectId: String): Flow<List<ChangeRequestEntity>> =
        projectDao.observeChangeRequests(projectId)

    override fun observeReviews(taskId: String): Flow<List<ReviewEntity>> =
        database.collaborationDao().observeReviews(taskId)

    override fun observeProjectReviews(projectId: String): Flow<List<ReviewEntity>> =
        database.collaborationDao().observeReviewsForProject(projectId)

    override fun observeProjectFiles(projectId: String): Flow<List<com.example.data.room.entity.FileRecordEntity>> =
        database.storageDao().observeFileRecords(projectId)

    override suspend fun readWorkspaceText(projectId: String, relativePath: String): Result<String> {
        val wm = workspaceManager ?: return Result.failure(IllegalStateException("WorkspaceManager not configured"))
        return wm.readFileText(projectId, relativePath)
    }

    override fun observeAutoApprovePlans(): Flow<Boolean> =
        database.storageDao().observeSetting(KEY_AUTO_APPROVE_PLANS).map { it != "false" }

    override suspend fun setAutoApprovePlans(enabled: Boolean) {
        database.storageDao().putSetting(
            SettingEntity(KEY_AUTO_APPROVE_PLANS, enabled.toString())
        )
    }

    override suspend fun createProject(
        rawRequest: String,
        language: String,
        attachments: List<PendingAttachment>
    ): Result<String> = runCatching {
        val clean = rawRequest.trim()
        require(clean.isNotEmpty()) { "Project request cannot be empty" }
        val projectId = "proj_${UUID.randomUUID().toString().take(8)}"
        val handbook = organizationRepository.getCompanyHandbook()

        val intake = ceoIntakeAgent.processIntake(clean, emptyMap(), handbook).getOrThrow()
        val hasBlockers = intake.externalBlockers.isNotEmpty()
        val askMode = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_ASK_QUESTIONS_MODE)
            ?.let { raw -> com.example.domain.models.AskQuestionsMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
            ?: com.example.domain.models.CompanyLimitsConfig.DEFAULT_ASK_QUESTIONS_MODE
        val shouldSkipQuestions = askMode == com.example.domain.models.AskQuestionsMode.NEVER && !hasBlockers
        val status = if ((intake.isReady || shouldSkipQuestions) && !hasBlockers) ProjectStatus.ROUTING else ProjectStatus.CLARIFYING

        val now = System.currentTimeMillis()
        val configuredDefaultBudget = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_PROJECT_BUDGET_USD)
            ?.toDoubleOrNull()?.coerceAtLeast(0.05)
            ?: com.example.domain.models.CompanyLimitsConfig.DEFAULT_PROJECT_BUDGET_USD
        val effectiveBudgetCap = maxOf(
            configuredDefaultBudget,
            intake.brief?.estimatedBudgetUsd ?: 0.0
        ).coerceAtLeast(0.50)

        val resolvedBrief = if (shouldSkipQuestions && !intake.isReady && intake.brief == null) {
            val autoAssumptions = intake.questions.map { q ->
                "Q${q.questionNumber} (${q.question}): Adopted sensible default."
            }.ifEmpty { listOf("Proceeded with sensible standard defaults.") }
            ProjectBrief(
                title = clean.take(40),
                objective = clean,
                deliverables = listOf("Verified deliverable & executive summary"),
                assumptions = autoAssumptions,
                estimatedBudgetUsd = effectiveBudgetCap
            )
        } else {
            intake.brief
        }

        val entity = ProjectEntity(
            id = projectId,
            title = resolvedBrief?.title?.takeIf { it.isNotBlank() } ?: clean.take(40),
            request = clean,
            status = status,
            language = language,
            briefJson = resolvedBrief?.let { json.encodeToString(it) },
            planJson = null,
            planLocked = false,
            budgetCapUsd = effectiveBudgetCap,
            spentUsd = 0.0,
            createdAt = now
        )

        database.withTransaction {
            projectDao.upsertProject(entity)
            attachments.forEach { att ->
                database.storageDao().insertAttachment(
                    AttachmentEntity(
                        id = "att_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        uri = att.uri,
                        mime = att.mime,
                        sizeBytes = att.sizeBytes,
                        createdAt = now
                    )
                )
            }
            database.storageDao().putSetting(
                SettingEntity(
                    "$KEY_INTAKE_QUESTIONS_PREFIX$projectId",
                    if (status == ProjectStatus.ROUTING) "" else json.encodeToString(intake.questions)
                )
            )
            database.storageDao().putSetting(
                SettingEntity(
                    "$KEY_EXTERNAL_BLOCKERS_PREFIX$projectId",
                    if (hasBlockers) json.encodeToString(intake.externalBlockers) else ""
                )
            )
            val assumptions = resolvedBrief?.assumptions.orEmpty()
            if (assumptions.isNotEmpty()) {
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "emp_ceo",
                        action = "INTAKE_ASSUMPTIONS_LOGGED",
                        detail = "Assumptions for '${entity.title}': ${assumptions.joinToString("; ")}",
                        createdAt = now
                    )
                )
            }
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PROJECT_CREATED",
                    detail = "Created project ${entity.title} [Status: $status, BudgetCap: \$${String.format(java.util.Locale.US, "%.2f", effectiveBudgetCap)}]",
                    createdAt = now
                )
            )
        }
        projectId
    }

    override suspend fun submitProjectAndRunAutonomously(
        rawRequest: String,
        language: String,
        attachments: List<PendingAttachment>
    ): Result<String> = runCatching {
        val budgetCapsEnabled = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_BUDGET_CAPS_ENABLED) != "false"
        if (budgetCapsEnabled) {
            val dailyCap = database.storageDao()
                .getSetting(com.example.domain.engine.AgentTurnLoop.KEY_DAILY_SPEND_CAP_USD)
                ?.toDoubleOrNull()?.coerceAtLeast(0.05)
                ?: com.example.domain.engine.AgentTurnLoop.DEFAULT_DAILY_SPEND_CAP_USD
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val dailySpend = database.storageDao().getSpendSinceUsd(cal.timeInMillis)
            require(dailySpend < dailyCap) {
                "Daily spend cap ($${String.format(java.util.Locale.US, "%.2f", dailyCap)}) reached ($${String.format(java.util.Locale.US, "%.4f", dailySpend)} spent today). Raise Daily Cap or disable Budget Caps in Settings to start new projects."
            }
        }

        val projectId = createProject(rawRequest, language, attachments).getOrThrow()
        var project = projectDao.getProject(projectId)
            ?: throw IllegalStateException("Project vanished after creation")

        val blockerRaw = database.storageDao().getSetting("$KEY_EXTERNAL_BLOCKERS_PREFIX$projectId")
        val externalBlockers = if (!blockerRaw.isNullOrBlank()) {
            runCatching { json.decodeFromString<List<String>>(blockerRaw) }.getOrDefault(emptyList())
        } else emptyList()

        if (externalBlockers.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val detail = "Paused on external blocker(s): ${externalBlockers.joinToString("; ")}"
            database.collaborationDao().insertMessage(
                com.example.data.room.entity.MessageEntity(
                    id = UUID.randomUUID().toString(),
                    scope = com.example.domain.models.MessageScope.OPS,
                    scopeId = projectId,
                    authorId = "emp_ceo",
                    content = detail,
                    createdAt = now
                )
            )
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "emp_ceo",
                    action = "EXTERNAL_BLOCKER_PAUSED",
                    detail = detail,
                    createdAt = now
                )
            )
            return@runCatching projectId
        }

        val askMode = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_ASK_QUESTIONS_MODE)
            ?.let { raw -> com.example.domain.models.AskQuestionsMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
            ?: com.example.domain.models.CompanyLimitsConfig.DEFAULT_ASK_QUESTIONS_MODE
        val autonomy = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_AUTONOMY_LEVEL)
            ?.let { raw -> com.example.domain.models.AutonomyLevel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
            ?: com.example.domain.models.CompanyLimitsConfig.DEFAULT_AUTONOMY_LEVEL

        // Never stall in CLARIFYING on routine ambiguity when BLOCKERS_ONLY/NEVER
        if (project.status == ProjectStatus.CLARIFYING &&
            askMode != com.example.domain.models.AskQuestionsMode.WHEN_AMBIGUOUS &&
            autonomy != com.example.domain.models.AutonomyLevel.MANUAL
        ) {
            val questions = getPendingClarifications(projectId)
            val autoAssumptions = if (questions.isNotEmpty()) {
                questions.map { q ->
                    "Q${q.questionNumber} (${q.question}): Adopted sensible standard default based on project objective."
                }
            } else {
                listOf("Proceeded autonomously with standard production quality, concise formatting, and realistic budget defaults.")
            }
            val existingBrief = project.briefJson?.let {
                runCatching { json.decodeFromString<ProjectBrief>(it) }.getOrNull()
            } ?: ProjectBrief(
                title = project.title,
                objective = project.request,
                deliverables = listOf("Verified final deliverable & executive summary"),
                estimatedBudgetUsd = project.budgetCapUsd
            )
            val updatedBrief = existingBrief.copy(
                assumptions = (existingBrief.assumptions + autoAssumptions).distinct()
            )
            val now = System.currentTimeMillis()
            val routingState = com.example.domain.statemachine.ProjectStateMachine.requireTransition(
                ProjectStatus.CLARIFYING,
                ProjectStatus.ROUTING
            )
            database.withTransaction {
                project = project.copy(
                    status = routingState,
                    briefJson = json.encodeToString(updatedBrief)
                )
                projectDao.upsertProject(project)
                database.storageDao().putSetting(SettingEntity("$KEY_INTAKE_QUESTIONS_PREFIX$projectId", ""))
                database.collaborationDao().insertMessage(
                    com.example.data.room.entity.MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = com.example.domain.models.MessageScope.OPS,
                        scopeId = projectId,
                        authorId = "emp_ceo",
                        content = "CEO Intake resolved ambiguity autonomously with documented assumptions: ${autoAssumptions.joinToString(" | ")}",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "emp_ceo",
                        action = "INTAKE_ASSUMPTIONS_LOGGED",
                        detail = autoAssumptions.joinToString("; "),
                        createdAt = now
                    )
                )
            }
        }

        if (autonomy != com.example.domain.models.AutonomyLevel.MANUAL) {
            continueAutonomousPipeline(projectId)
        }

        projectId
    }

    override suspend fun continueAutonomousPipeline(projectId: String): Result<Unit> = runCatching {
        var project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project '$projectId' not found")

        if (project.status == ProjectStatus.ROUTING || project.status == ProjectStatus.DRAFT) {
            val routingRes = executeCooRouting(projectId)
            if (routingRes.isFailure) {
                logPipelinePause(projectId, "COO Routing paused: ${routingRes.exceptionOrNull()?.message}")
                return@runCatching
            }
        }

        project = projectDao.getProject(projectId) ?: return@runCatching
        if (!project.planLocked && (project.status == ProjectStatus.PLANNING || project.status == ProjectStatus.AWAITING_APPROVAL)) {
            val planRes = generatePlan(projectId)
            if (planRes.isFailure) {
                logPipelinePause(projectId, "PMO Planning paused: ${planRes.exceptionOrNull()?.message}")
                return@runCatching
            }
        }

        project = projectDao.getProject(projectId) ?: return@runCatching
        if (project.planLocked && project.status == ProjectStatus.EXECUTING && dagScheduler != null) {
            val execRes = startExecution(projectId)
            if (execRes.isFailure) {
                logPipelinePause(projectId, "Execution start paused: ${execRes.exceptionOrNull()?.message}")
            }
        }
    }

    private suspend fun logPipelinePause(projectId: String, detail: String) {
        val now = System.currentTimeMillis()
        database.collaborationDao().insertMessage(
            com.example.data.room.entity.MessageEntity(
                id = UUID.randomUUID().toString(),
                scope = com.example.domain.models.MessageScope.OPS,
                scopeId = projectId,
                authorId = "system",
                content = detail,
                createdAt = now
            )
        )
        database.storageDao().insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "system",
                action = "AUTONOMOUS_PIPELINE_PAUSED",
                detail = detail,
                createdAt = now
            )
        )
    }

    override suspend fun submitClarificationAnswers(
        projectId: String,
        answers: Map<Int, String>
    ): Result<CeoIntakeResult> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        val handbook = organizationRepository.getCompanyHandbook()

        val intake = ceoIntakeAgent.processIntake(project.request, answers, handbook).getOrThrow()
        val newStatus = if (intake.isReady) ProjectStatus.ROUTING else ProjectStatus.CLARIFYING

        val updated = project.copy(
            status = newStatus,
            briefJson = intake.brief?.let { json.encodeToString(it) } ?: project.briefJson,
            title = intake.brief?.title?.takeIf { it.isNotBlank() } ?: project.title
        )
        database.withTransaction {
            projectDao.upsertProject(updated)
            database.storageDao().putSetting(
                SettingEntity(
                    "$KEY_INTAKE_QUESTIONS_PREFIX$projectId",
                    if (intake.isReady) "" else json.encodeToString(intake.questions)
                )
            )
        }
        intake
    }

    override suspend fun executeCooRouting(projectId: String): Result<CooRoutingResult> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        val handbook = organizationRepository.getCompanyHandbook()
        val briefSummary = project.briefJson ?: project.request

        val routing = cooRoutingAgent.routeBrief(briefSummary, handbook).getOrThrow()
        val updated = project.copy(status = ProjectStatus.PLANNING)

        database.withTransaction {
            projectDao.upsertProject(updated)
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "coo",
                    action = "PROJECT_ROUTED",
                    detail = "Routed project ${project.title} across ${routing.primaryDepartments.size} primary departments",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
        routing
    }

    override suspend fun generatePlan(projectId: String): Result<ProjectPlanDto> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        require(!project.planLocked) { "Plan is already locked. Use a Change Request to alter scope." }

        val handbook = organizationRepository.getCompanyHandbook()
        val brief = project.briefJson?.let {
            runCatching { json.decodeFromString<ProjectBrief>(it) }.getOrNull()
        } ?: ProjectBrief(
            title = project.title,
            objective = project.request,
            estimatedBudgetUsd = project.budgetCapUsd
        )

        val plan = pmoPlanningAgent.generatePlan(
            brief = brief,
            companyHandbook = handbook,
            budgetCapUsd = project.budgetCapUsd
        ).getOrThrow()

        val autoApproveSetting = database.storageDao().getSetting(KEY_AUTO_APPROVE_PLANS) != "false"
        val autonomy = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_AUTONOMY_LEVEL)
            ?.let { raw -> com.example.domain.models.AutonomyLevel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
            ?: com.example.domain.models.CompanyLimitsConfig.DEFAULT_AUTONOMY_LEVEL
        val autoApproveThreshold = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_PLAN_AUTO_APPROVE_THRESHOLD_USD)
            ?.toDoubleOrNull()?.coerceAtLeast(0.05)
            ?: com.example.domain.models.CompanyLimitsConfig.DEFAULT_PLAN_AUTO_APPROVE_THRESHOLD_USD
        val withinThreshold = plan.totalEstimatedCostUsd <= autoApproveThreshold
        val autoApprove = autoApproveSetting &&
            autonomy != com.example.domain.models.AutonomyLevel.MANUAL &&
            withinThreshold
        val now = System.currentTimeMillis()

        database.withTransaction {
            // Clear any previous unlocked draft tasks & dependencies before writing the new plan
            projectDao.deleteDependenciesForProject(projectId)
            projectDao.deleteTasksForProject(projectId)

            val updatedProject = project.copy(
                planJson = json.encodeToString(plan),
                planLocked = autoApprove,
                status = if (autoApprove) ProjectStatus.EXECUTING else ProjectStatus.AWAITING_APPROVAL
            )
            projectDao.upsertProject(updatedProject)

            val tasks = plan.tasks.mapIndexed { index, dto ->
                TaskEntity(
                    id = dto.id,
                    projectId = projectId,
                    title = dto.title,
                    description = dto.description,
                    ownerId = dto.ownerId,
                    reviewerId = dto.reviewerId,
                    riskLevel = dto.riskLevel,
                    acceptanceCriteria = dto.acceptanceCriteria,
                    status = TaskStatus.Backlog,
                    createdAt = now + index,
                    updatedAt = now + index
                )
            }
            projectDao.upsertTasks(tasks)

            val dependencies = plan.tasks.flatMap { dto ->
                dto.dependsOnIds.map { depId ->
                    TaskDependencyEntity(taskId = dto.id, dependsOnTaskId = depId)
                }
            }
            if (dependencies.isNotEmpty()) {
                projectDao.insertDependencies(dependencies)
            }

            if (autoApprove) {
                projectDao.upsertApproval(
                    ApprovalEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = projectId,
                        kind = ApprovalKind.PLAN,
                        refId = projectId,
                        status = ApprovalStatus.APPROVED,
                        requestedAt = now,
                        decidedAt = now,
                        note = "Auto-approved by Chairman toggle"
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "chairman",
                        action = "PLAN_LOCKED",
                        detail = "Auto-approved and locked plan for ${project.title}",
                        createdAt = now
                    )
                )
            } else {
                projectDao.upsertApproval(
                    ApprovalEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = projectId,
                        kind = ApprovalKind.PLAN,
                        refId = projectId,
                        status = ApprovalStatus.PENDING,
                        requestedAt = now,
                        decidedAt = null,
                        note = "Awaiting Chairman plan approval"
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "emp_pm",
                        action = "PLAN_GENERATED",
                        detail = "Generated ${plan.tasks.size}-task DAG plan for ${project.title}",
                        createdAt = now
                    )
                )
            }
        }
        if (!autoApprove) {
            val reasonMsg = if (!withinThreshold) {
                "Estimated plan cost ($${String.format(java.util.Locale.US, "%.2f", plan.totalEstimatedCostUsd)}) exceeds auto-approve threshold ($${String.format(java.util.Locale.US, "%.2f", autoApproveThreshold)})."
            } else {
                "${plan.tasks.size} tasks planned. Chairman approval required before execution."
            }
            notificationHelper?.notifyApprovalNeeded(
                projectId,
                "Plan Ready: ${project.title}",
                reasonMsg
            )
        } else if (dagScheduler != null) {
            startExecution(projectId)
        }
        plan
    }

    override suspend fun updateTaskBeforeLock(
        projectId: String,
        taskId: String,
        title: String,
        description: String,
        ownerId: String,
        reviewerId: String,
        riskLevel: RiskLevel,
        acceptanceCriteria: String
    ): Result<Unit> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        require(!project.planLocked) { "Plan is locked. Submit a Change Request to modify tasks." }
        require(title.isNotBlank()) { "Task title cannot be blank" }
        require(acceptanceCriteria.isNotBlank()) { "Acceptance criteria cannot be blank" }
        require(ownerId != reviewerId) { "Reviewer must differ from Owner (Appendix A)" }

        val owner = organizationRepository.getEmployee(ownerId)
            ?: throw IllegalArgumentException("Owner employee '$ownerId' not found")
        val reviewer = organizationRepository.getEmployee(reviewerId)
            ?: throw IllegalArgumentException("Reviewer employee '$reviewerId' not found")
        require(owner.status == EmployeeStatus.ACTIVE) { "Owner must be ACTIVE" }
        require(reviewer.status == EmployeeStatus.ACTIVE) { "Reviewer must be ACTIVE" }

        val existingTask = projectDao.getTask(taskId)
            ?: throw IllegalArgumentException("Task '$taskId' not found")
        require(existingTask.projectId == projectId) { "Task does not belong to project $projectId" }

        val now = System.currentTimeMillis()
        val updatedTask = existingTask.copy(
            title = title.trim(),
            description = description.trim(),
            ownerId = ownerId,
            reviewerId = reviewerId,
            riskLevel = riskLevel,
            acceptanceCriteria = acceptanceCriteria.trim(),
            updatedAt = now
        )

        val currentPlan = project.planJson?.let {
            runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull()
        }
        val updatedPlanJson = currentPlan?.let { plan ->
            val updatedPlan = plan.copy(
                tasks = plan.tasks.map { dto ->
                    if (dto.id == taskId) {
                        dto.copy(
                            title = updatedTask.title,
                            description = updatedTask.description,
                            ownerId = ownerId,
                            reviewerId = reviewerId,
                            riskLevel = riskLevel,
                            acceptanceCriteria = updatedTask.acceptanceCriteria
                        )
                    } else dto
                }
            )
            json.encodeToString(updatedPlan)
        }

        database.withTransaction {
            projectDao.upsertTask(updatedTask)
            if (updatedPlanJson != null) {
                projectDao.upsertProject(project.copy(planJson = updatedPlanJson))
            }
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PLAN_TASK_EDITED",
                    detail = "Edited task ${updatedTask.title} ($taskId) before plan lock",
                    createdAt = now
                )
            )
        }
    }

    override suspend fun reorderTaskBeforeLock(
        projectId: String,
        taskId: String,
        moveUp: Boolean
    ): Result<Unit> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        require(!project.planLocked) { "Plan is locked. Cannot reorder tasks after lock." }

        val tasks = projectDao.getTasksForProject(projectId).toMutableList()
        val index = tasks.indexOfFirst { it.id == taskId }
        require(index >= 0) { "Task '$taskId' not found" }

        val targetIndex = if (moveUp) index - 1 else index + 1
        if (targetIndex !in tasks.indices) return@runCatching

        val swapped = tasks[index]
        tasks[index] = tasks[targetIndex]
        tasks[targetIndex] = swapped

        val baseTime = tasks.minOfOrNull { it.createdAt } ?: System.currentTimeMillis()
        val reindexedTasks = tasks.mapIndexed { idx, entity ->
            entity.copy(createdAt = baseTime + idx, updatedAt = System.currentTimeMillis())
        }

        val currentPlan = project.planJson?.let {
            runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull()
        }
        val updatedPlanJson = currentPlan?.let { plan ->
            val dtoById = plan.tasks.associateBy { it.id }
            val reorderedDtos = reindexedTasks.mapNotNull { dtoById[it.id] }
            if (reorderedDtos.size == plan.tasks.size) {
                json.encodeToString(plan.copy(tasks = reorderedDtos))
            } else null
        }

        database.withTransaction {
            projectDao.upsertTasks(reindexedTasks)
            if (updatedPlanJson != null) {
                projectDao.upsertProject(project.copy(planJson = updatedPlanJson))
            }
        }
    }

    override suspend fun approveAndLockPlan(projectId: String, note: String?): Result<Unit> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        val planJson = project.planJson ?: throw IllegalArgumentException("Generate plan before locking")
        val plan = json.decodeFromString<ProjectPlanDto>(planJson)

        val brief = project.briefJson?.let {
            runCatching { json.decodeFromString<ProjectBrief>(it) }.getOrNull()
        } ?: ProjectBrief(
            title = project.title,
            objective = project.request,
            estimatedBudgetUsd = project.budgetCapUsd
        )

        val employees = organizationRepository.observeEmployees().first()
        val validation = PlanValidator.validate(plan, brief, employees, project.budgetCapUsd)
        require(validation.isValid) {
            "Cannot lock invalid plan: ${validation.errors.joinToString("; ")}"
        }

        val now = System.currentTimeMillis()
        database.withTransaction {
            val locked = project.copy(planLocked = true, status = ProjectStatus.EXECUTING)
            projectDao.upsertProject(locked)

            val existingPending = projectDao.getApprovalsForProject(projectId)
                .firstOrNull { it.kind == ApprovalKind.PLAN && it.refId == projectId && it.status == ApprovalStatus.PENDING }
            projectDao.upsertApproval(
                (existingPending ?: ApprovalEntity(
                    id = UUID.randomUUID().toString(),
                    projectId = projectId,
                    kind = ApprovalKind.PLAN,
                    refId = projectId,
                    status = ApprovalStatus.APPROVED,
                    requestedAt = now
                )).copy(
                    status = ApprovalStatus.APPROVED,
                    decidedAt = now,
                    note = note?.takeIf { it.isNotBlank() } ?: "Approved by Chairman"
                )
            )
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PLAN_LOCKED",
                    detail = "Locked plan for project ${project.title}; execution started",
                    createdAt = now
                )
            )
        }
        if (dagScheduler != null) {
            startExecution(projectId)
        }
    }

    override suspend fun lockPlan(projectId: String): Result<Unit> =
        approveAndLockPlan(projectId, null)

    override suspend fun rejectPlan(projectId: String, reason: String): Result<Unit> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        require(!project.planLocked) { "Cannot reject an already locked plan" }
        val cleanReason = reason.trim().ifEmpty { "Rejected by Chairman; revise plan" }
        val now = System.currentTimeMillis()

        database.withTransaction {
            projectDao.deleteDependenciesForProject(projectId)
            projectDao.deleteTasksForProject(projectId)
            projectDao.upsertProject(
                project.copy(
                    planJson = null,
                    planLocked = false,
                    status = ProjectStatus.PLANNING
                )
            )

            val existingPending = projectDao.getApprovalsForProject(projectId)
                .firstOrNull { it.kind == ApprovalKind.PLAN && it.refId == projectId && it.status == ApprovalStatus.PENDING }
            projectDao.upsertApproval(
                (existingPending ?: ApprovalEntity(
                    id = UUID.randomUUID().toString(),
                    projectId = projectId,
                    kind = ApprovalKind.PLAN,
                    refId = projectId,
                    status = ApprovalStatus.REJECTED,
                    requestedAt = now
                )).copy(
                    status = ApprovalStatus.REJECTED,
                    decidedAt = now,
                    note = cleanReason
                )
            )
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PLAN_REJECTED",
                    detail = "Rejected plan for ${project.title}: $cleanReason",
                    createdAt = now
                )
            )
        }
    }

    override suspend fun submitChangeRequest(
        projectId: String,
        description: String,
        impactSummary: String,
        addedTasks: List<PlannedTaskDto>
    ): Result<String> = runCatching {
        val project = projectDao.getProject(projectId)
            ?: throw IllegalArgumentException("Project not found")
        require(project.planLocked) { "Change Requests apply after plan lock." }
        val cleanDesc = description.trim()
        require(cleanDesc.isNotEmpty()) { "Change Request description cannot be empty" }

        val crId = "cr_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        val impact = ChangeRequestImpactDto(
            summary = impactSummary.trim().ifEmpty { cleanDesc },
            addedTasks = addedTasks
        )

        database.withTransaction {
            projectDao.upsertChangeRequest(
                ChangeRequestEntity(
                    id = crId,
                    projectId = projectId,
                    description = cleanDesc,
                    impactJson = json.encodeToString(impact),
                    status = ApprovalStatus.PENDING,
                    createdAt = now
                )
            )
            projectDao.upsertApproval(
                ApprovalEntity(
                    id = UUID.randomUUID().toString(),
                    projectId = projectId,
                    kind = ApprovalKind.CHANGE_REQUEST,
                    refId = crId,
                    status = ApprovalStatus.PENDING,
                    requestedAt = now,
                    decidedAt = null,
                    note = cleanDesc
                )
            )
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "CHANGE_REQUEST_SUBMITTED",
                    detail = "Submitted Change Request $crId for ${project.title}: $cleanDesc",
                    createdAt = now
                )
            )
        }
        crId
    }

    override suspend fun decideChangeRequest(
        changeRequestId: String,
        approve: Boolean,
        note: String?
    ): Result<Unit> = runCatching {
        val cr = projectDao.getChangeRequest(changeRequestId)
            ?: throw IllegalArgumentException("Change Request '$changeRequestId' not found")
        require(cr.status == ApprovalStatus.PENDING) { "Change Request already decided (${cr.status})" }
        val project = projectDao.getProject(cr.projectId)
            ?: throw IllegalArgumentException("Project not found")

        val newStatus = if (approve) ApprovalStatus.APPROVED else ApprovalStatus.REJECTED
        val now = System.currentTimeMillis()
        val impact = runCatching { json.decodeFromString<ChangeRequestImpactDto>(cr.impactJson) }
            .getOrNull()

        database.withTransaction {
            projectDao.upsertChangeRequest(cr.copy(status = newStatus))

            val existingApproval = projectDao.getApprovalsForProject(cr.projectId)
                .firstOrNull { it.kind == ApprovalKind.CHANGE_REQUEST && it.refId == changeRequestId }
            projectDao.upsertApproval(
                (existingApproval ?: ApprovalEntity(
                    id = UUID.randomUUID().toString(),
                    projectId = cr.projectId,
                    kind = ApprovalKind.CHANGE_REQUEST,
                    refId = changeRequestId,
                    status = newStatus,
                    requestedAt = cr.createdAt
                )).copy(
                    status = newStatus,
                    decidedAt = now,
                    note = note?.takeIf { it.isNotBlank() } ?: if (approve) "Approved" else "Rejected"
                )
            )

            if (approve && impact != null && impact.addedTasks.isNotEmpty()) {
                val existingTasks = projectDao.getTasksForProject(cr.projectId)
                val existingIds = existingTasks.map { it.id }.toMutableSet()
                val newEntities = impact.addedTasks.mapIndexed { idx, dto ->
                    val uniqueId = if (dto.id in existingIds) "${dto.id}_$changeRequestId" else dto.id
                    existingIds.add(uniqueId)
                    TaskEntity(
                        id = uniqueId,
                        projectId = cr.projectId,
                        title = dto.title,
                        description = dto.description,
                        ownerId = dto.ownerId,
                        reviewerId = dto.reviewerId,
                        riskLevel = dto.riskLevel,
                        acceptanceCriteria = dto.acceptanceCriteria,
                        status = TaskStatus.Backlog,
                        createdAt = now + idx,
                        updatedAt = now + idx
                    )
                }
                projectDao.upsertTasks(newEntities)

                val allValidIds = existingIds.toSet()
                val deps = impact.addedTasks.flatMap { dto ->
                    dto.dependsOnIds.filter { it in allValidIds }.map { depId ->
                        TaskDependencyEntity(taskId = dto.id, dependsOnTaskId = depId)
                    }
                }
                if (deps.isNotEmpty()) {
                    projectDao.insertDependencies(deps)
                }

                val currentPlan = project.planJson?.let {
                    runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull()
                }
                if (currentPlan != null) {
                    val mergedTasks = currentPlan.tasks + impact.addedTasks
                    val updatedPlan = currentPlan.copy(
                        tasks = mergedTasks,
                        totalEstimatedCostUsd = mergedTasks.sumOf { it.estimatedCostUsd }
                    )
                    projectDao.upsertProject(project.copy(planJson = json.encodeToString(updatedPlan)))
                }
            }

            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = if (approve) "CHANGE_REQUEST_APPROVED" else "CHANGE_REQUEST_REJECTED",
                    detail = "${if (approve) "Approved" else "Rejected"} Change Request $changeRequestId",
                    createdAt = now
                )
            )
        }
    }

    override suspend fun startExecution(projectId: String): Result<Unit> = runCatching {
        val scheduler = dagScheduler ?: throw IllegalStateException("DAG scheduler not configured")
        val proj = projectDao.getProject(projectId) ?: throw IllegalArgumentException("Project not found")
        require(proj.planLocked) { "Plan must be locked before execution." }
        if (scheduler.isProjectExecutionActive(projectId)) {
            return@runCatching
        }
        if (proj.status == ProjectStatus.PAUSED) {
            scheduler.resumeProject(projectId)
        }
        if (backgroundExecutionController != null) {
            backgroundExecutionController.startProjectExecution(projectId)
        } else {
            scheduler.launchProjectExecution(projectId)
        }
    }

    override suspend fun pauseExecution(projectId: String): Result<Unit> = runCatching {
        val scheduler = dagScheduler ?: throw IllegalStateException("DAG scheduler not configured")
        scheduler.pauseProject(projectId)
        backgroundExecutionController?.stopOrPauseProjectExecution(projectId)
    }

    override suspend fun resumeExecution(projectId: String): Result<Unit> = runCatching {
        val scheduler = dagScheduler ?: throw IllegalStateException("DAG scheduler not configured")
        scheduler.resumeProject(projectId)
        if (backgroundExecutionController != null) {
            backgroundExecutionController.startProjectExecution(projectId)
        } else {
            scheduler.launchProjectExecution(projectId)
        }
    }

    override suspend fun stopExecution(projectId: String): Result<Unit> = runCatching {
        val scheduler = dagScheduler ?: throw IllegalStateException("DAG scheduler not configured")
        scheduler.stopProject(projectId)
        backgroundExecutionController?.stopOrPauseProjectExecution(projectId)
    }

    override suspend fun unblockTask(projectId: String, taskId: String, note: String?): Result<Unit> = runCatching {
        val task = projectDao.getTask(taskId) ?: throw IllegalArgumentException("Task '$taskId' not found")
        require(task.projectId == projectId) { "Task does not belong to project" }
        val nextState = TaskStateMachine.requireTransition(task.status, TaskStatus.InProgress, task.reworkCount)
        val now = System.currentTimeMillis()

        database.withTransaction {
            projectDao.upsertTask(
                task.copy(
                    status = nextState,
                    blockedReason = null,
                    updatedAt = now
                )
            )
            val escalationApproval = projectDao.getApprovalsForProject(projectId)
                .firstOrNull { it.kind == ApprovalKind.ESCALATION && it.refId == taskId && it.status == ApprovalStatus.PENDING }
            if (escalationApproval != null) {
                projectDao.upsertApproval(
                    escalationApproval.copy(
                        status = ApprovalStatus.APPROVED,
                        decidedAt = now,
                        note = note?.takeIf { it.isNotBlank() } ?: "Unblocked by Chairman"
                    )
                )
            }
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "TASK_UNBLOCKED",
                    detail = "Unblocked task ${task.title} ($taskId)",
                    createdAt = now
                )
            )
        }
        val proj = projectDao.getProject(projectId)
        if (proj?.status == ProjectStatus.FAILED_WITH_REPORT) {
            val resumedStatus = com.example.domain.statemachine.ProjectStateMachine.requireTransition(
                ProjectStatus.FAILED_WITH_REPORT,
                ProjectStatus.EXECUTING
            )
            projectDao.upsertProject(proj.copy(status = resumedStatus))
            dagScheduler?.launchProjectExecution(projectId)
        } else if (proj?.status == ProjectStatus.EXECUTING) {
            dagScheduler?.launchProjectExecution(projectId)
        }
    }

    override suspend fun runFinalQa(projectId: String): Result<Boolean> {
        val coordinator = finalDeliveryCoordinator
            ?: return Result.failure(IllegalStateException("FinalDeliveryCoordinator not configured"))
        return coordinator.triggerFinalQaManually(projectId)
    }

    override suspend fun decideSignOff(projectId: String, approve: Boolean, note: String?): Result<Unit> {
        val coordinator = finalDeliveryCoordinator
            ?: return Result.failure(IllegalStateException("FinalDeliveryCoordinator not configured"))
        return coordinator.decideSignOff(projectId, approve, note)
    }

    override suspend fun archiveProject(projectId: String): Result<Unit> {
        val coordinator = finalDeliveryCoordinator
            ?: return Result.failure(IllegalStateException("FinalDeliveryCoordinator not configured"))
        return coordinator.archiveProject(projectId)
    }

    override suspend fun approveBudgetOverrunAndResume(
        projectId: String,
        approvalId: String,
        newBudgetCapUsd: Double?
    ): Result<Unit> = runCatching {
        val proj = projectDao.getProject(projectId) ?: throw IllegalArgumentException("Project not found")
        val now = System.currentTimeMillis()
        val updatedCap = newBudgetCapUsd?.takeIf { it > proj.budgetCapUsd } ?: (proj.budgetCapUsd + 2.0)
        val existingApproval = projectDao.getApprovalsForProject(projectId).firstOrNull { it.id == approvalId }

        database.withTransaction {
            val nextStatus = if (proj.status == ProjectStatus.PAUSED) ProjectStatus.EXECUTING else proj.status
            projectDao.upsertProject(proj.copy(budgetCapUsd = updatedCap, status = nextStatus))
            if (existingApproval != null) {
                projectDao.upsertApproval(
                    existingApproval.copy(
                        status = ApprovalStatus.APPROVED,
                        decidedAt = now,
                        note = "Budget cap raised to \$$updatedCap by Chairman"
                    )
                )
            }
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "BUDGET_APPROVED",
                    detail = "Raised budget cap for ${proj.title} to \$$updatedCap",
                    createdAt = now
                )
            )
        }
        if (backgroundExecutionController != null) {
            backgroundExecutionController.startProjectExecution(projectId)
        } else {
            dagScheduler?.launchProjectExecution(projectId)
        }
    }
}
