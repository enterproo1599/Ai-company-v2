package com.example.domain.usecases

import androidx.room.withTransaction
import com.example.data.files.DocxGenerator
import com.example.data.files.FileValidator
import com.example.data.files.MarkdownGenerator
import com.example.data.files.PdfGenerator
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.TaskResultPayload
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.ChatMessage
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.MessageScope
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ReviewTier
import com.example.domain.models.StreamEvent
import com.example.domain.models.TaskStatus
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.statemachine.ProjectStateMachine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

/**
 * Coordinates the Final QA Office consolidated deliverable audit, 1-page Executive Summary generation,
 * and CEO/Chairman Sign-Off -> Delivered lifecycle (Sections 7, 10, Appendix A).
 */
class FinalDeliveryCoordinator(
    private val database: AppDatabase,
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor,
    private val workspaceManager: WorkspaceManager,
    private val fileValidator: FileValidator,
    private val markdownGenerator: MarkdownGenerator,
    private val docxGenerator: DocxGenerator,
    private val pdfGenerator: PdfGenerator? = null,
    private val notificationHelper: com.example.service.NotificationHelper? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val qaMutex = Mutex()

    suspend fun checkAndRunFinalQa(projectId: String): Result<Boolean> = qaMutex.withLock {
        runCatching {
            val project = database.projectDao().getProject(projectId)
                ?: throw IllegalArgumentException("Project '$projectId' not found")
            if (project.status != ProjectStatus.EXECUTING) {
                return@runCatching false
            }
            val tasks = database.projectDao().getTasksForProject(projectId)
            if (tasks.isEmpty() || tasks.any { it.status != TaskStatus.Done }) {
                return@runCatching false
            }

            runFinalQaInternal(project, tasks)
        }
    }

    suspend fun triggerFinalQaManually(projectId: String): Result<Boolean> = qaMutex.withLock {
        runCatching {
            val project = database.projectDao().getProject(projectId)
                ?: throw IllegalArgumentException("Project '$projectId' not found")
            val tasks = database.projectDao().getTasksForProject(projectId)
            require(tasks.isNotEmpty() && tasks.all { it.status == TaskStatus.Done }) {
                "All tasks must be Done before Final QA Review."
            }
            runFinalQaInternal(project, tasks)
        }
    }

    private suspend fun runFinalQaInternal(project: ProjectEntity, tasks: List<TaskEntity>): Boolean {
        val now = System.currentTimeMillis()
        val finalReviewStatus = if (project.status == ProjectStatus.FINAL_REVIEW) {
            ProjectStatus.FINAL_REVIEW
        } else {
            ProjectStateMachine.requireTransition(project.status, ProjectStatus.FINAL_REVIEW)
        }
        database.projectDao().upsertProject(project.copy(status = finalReviewStatus))

        val files = workspaceManager.listFiles(project.id)
        val fileFailures = mutableListOf<String>()
        val verifiedFileLines = mutableListOf<String>()
        files.groupBy { it.path }.forEach { (path, versions) ->
            val latest = versions.maxBy { it.version }
            val bytesRes = workspaceManager.readFileBytes(project.id, latest.path, latest.version)
            if (bytesRes.isFailure) {
                fileFailures.add("$path v${latest.version}: missing (${bytesRes.exceptionOrNull()?.message})")
            } else {
                val valRes = fileValidator.validate(latest.path, latest.mime, bytesRes.getOrThrow())
                if (!valRes.isValid) {
                    fileFailures.add("$path v${latest.version}: ${valRes.error}")
                } else {
                    verifiedFileLines.add("- ${latest.path} (v${latest.version}, ${latest.mime}): ${valRes.details}")
                }
            }
        }

        val activeEmployees = organizationRepository.observeEmployees().first()
            .filter { it.status == EmployeeStatus.ACTIVE }
        val qaEmployee = activeEmployees.firstOrNull { it.id == "emp_cqo" }
            ?: activeEmployees.firstOrNull { it.departmentId == "dept_quality" }
            ?: activeEmployees.firstOrNull { it.id == "emp_ceo" }
            ?: activeEmployees.firstOrNull()

        if (fileFailures.isNotEmpty()) {
            val failNote = "Final QA halted: corrupted or missing deliverables -> ${fileFailures.joinToString("; ")}"
            val failedReview = ReviewEntity(
                id = "rev_${UUID.randomUUID().toString().take(8)}",
                taskId = tasks.last().id,
                tier = ReviewTier.FINAL,
                reviewerId = qaEmployee?.id,
                accuracy = 2,
                completeness = 2,
                usability = 2,
                professionalism = 3,
                average = 2.25,
                verdict = "REWORK",
                fixesJson = json.encodeToString(listOf(ReviewFixItem("Deliverable integrity", failNote))),
                createdAt = now
            )
            val execState = ProjectStateMachine.requireTransition(finalReviewStatus, ProjectStatus.EXECUTING)
            database.withTransaction {
                database.collaborationDao().insertReview(failedReview)
                database.projectDao().upsertProject(project.copy(status = execState))
                database.projectDao().upsertApproval(
                    ApprovalEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = project.id,
                        kind = ApprovalKind.ESCALATION,
                        refId = project.id,
                        status = ApprovalStatus.PENDING,
                        requestedAt = now,
                        note = failNote
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = qaEmployee?.id ?: "emp_cqo",
                        action = "FINAL_QA_FAILED",
                        detail = failNote,
                        createdAt = now
                    )
                )
            }
            return false
        }

        // Generate 1-page Executive Summary files in workspace BEFORE sign-off so Delivery always includes validated deliverables
        val brief = project.briefJson?.let { runCatching { json.decodeFromString<ProjectBrief>(it) }.getOrNull() }
        val summaryMarkdown = buildExecutiveSummaryMarkdown(project, brief, tasks, verifiedFileLines)
        writeExecutiveSummaryArtifacts(project, tasks.last().id, summaryMarkdown)

        val qaReviewOutcome = executeFinalQaModelReview(project, tasks, verifiedFileLines, qaEmployee)
        database.collaborationDao().insertReview(qaReviewOutcome.first)
        val verdict = qaReviewOutcome.second

        val requireSignOff = database.storageDao().getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_REQUIRE_FINAL_SIGNOFF) == "true"

        if (verdict.passed && !requireSignOff) {
            val signOffState = ProjectStateMachine.requireTransition(finalReviewStatus, ProjectStatus.AWAITING_SIGNOFF)
            val deliveredState = ProjectStateMachine.requireTransition(signOffState, ProjectStatus.DELIVERED)
            val updatedAt = System.currentTimeMillis()
            database.withTransaction {
                database.projectDao().upsertProject(project.copy(status = deliveredState))
                database.projectDao().upsertApproval(
                    ApprovalEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = project.id,
                        kind = ApprovalKind.SIGN_OFF,
                        refId = project.id,
                        status = ApprovalStatus.APPROVED,
                        requestedAt = updatedAt,
                        decidedAt = updatedAt,
                        note = "Auto-delivered: Final QA passed (${String.format(Locale.US, "%.1f", verdict.average)}/10) with autonomous delivery enabled."
                    )
                )
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = project.id,
                        authorId = qaEmployee?.id ?: "emp_cqo",
                        content = "Project '${project.title}' passed Final QA (${String.format(Locale.US, "%.1f", verdict.average)}/10) and was DELIVERED autonomously.",
                        createdAt = updatedAt
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = qaEmployee?.id ?: "emp_cqo",
                        action = "PROJECT_DELIVERED",
                        detail = "Autonomously delivered '${project.title}' after Final QA (${verdict.average}/10).",
                        createdAt = updatedAt
                    )
                )
            }
            notificationHelper?.notifyProjectCompleted(
                project.id,
                "Delivered: ${project.title}",
                "Final QA passed (${String.format(Locale.US, "%.1f", verdict.average)}/10). Verified deliverables are ready."
            )
            return true
        } else if (verdict.passed) {
            val signOffState = ProjectStateMachine.requireTransition(finalReviewStatus, ProjectStatus.AWAITING_SIGNOFF)
            val updatedAt = System.currentTimeMillis()
            database.withTransaction {
                database.projectDao().upsertProject(project.copy(status = signOffState))
                database.projectDao().upsertApproval(
                    ApprovalEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = project.id,
                        kind = ApprovalKind.SIGN_OFF,
                        refId = project.id,
                        status = ApprovalStatus.PENDING,
                        requestedAt = updatedAt,
                        note = "Final QA PASSED (${String.format(Locale.US, "%.1f", verdict.average)}/10). Ready for CEO/Chairman Sign-Off."
                    )
                )
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = project.id,
                        authorId = qaEmployee?.id ?: "emp_cqo",
                        content = "Final QA PASSED (${String.format(Locale.US, "%.1f", verdict.average)}/10) for '${project.title}'. Executive summary & verified files ready for Chairman Sign-Off.",
                        createdAt = updatedAt
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = qaEmployee?.id ?: "emp_cqo",
                        action = "FINAL_QA_PASSED",
                        detail = "Final QA approved '${project.title}' (${verdict.average}/10); awaiting sign-off.",
                        createdAt = updatedAt
                    )
                )
            }
            notificationHelper?.notifyProjectCompleted(
                project.id,
                "Sign-Off Ready: ${project.title}",
                "Final QA passed (${String.format(Locale.US, "%.1f", verdict.average)}/10). Executive summary & deliverables await Chairman approval."
            )
            return true
        } else {
            val execState = ProjectStateMachine.requireTransition(finalReviewStatus, ProjectStatus.EXECUTING)
            val updatedAt = System.currentTimeMillis()
            val note = "Final QA returned project to EXECUTING (${String.format(Locale.US, "%.1f", verdict.average)}/10). Fixes: ${qaReviewOutcome.third}"
            database.withTransaction {
                database.projectDao().upsertProject(project.copy(status = execState))
                database.projectDao().upsertApproval(
                    ApprovalEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = project.id,
                        kind = ApprovalKind.ESCALATION,
                        refId = project.id,
                        status = ApprovalStatus.PENDING,
                        requestedAt = updatedAt,
                        note = note
                    )
                )
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = project.id,
                        authorId = qaEmployee?.id ?: "emp_cqo",
                        content = note,
                        createdAt = updatedAt
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = qaEmployee?.id ?: "emp_cqo",
                        action = "FINAL_QA_REWORK",
                        detail = note,
                        createdAt = updatedAt
                    )
                )
            }
            notificationHelper?.notifyTaskEscalated(project.id, "${project.title} Final QA", note)
            return false
        }
    }

    suspend fun decideSignOff(
        projectId: String,
        approve: Boolean,
        note: String?
    ): Result<Unit> = runCatching {
        val project = database.projectDao().getProject(projectId)
            ?: throw IllegalArgumentException("Project '$projectId' not found")
        require(project.status == ProjectStatus.AWAITING_SIGNOFF || project.status == ProjectStatus.FINAL_REVIEW) {
            "Project must be in FINAL_REVIEW or AWAITING_SIGNOFF (current=${project.status})."
        }

        val now = System.currentTimeMillis()
        val pendingSignOff = database.projectDao().getApprovalsForProject(projectId)
            .firstOrNull { it.kind == ApprovalKind.SIGN_OFF && it.status == ApprovalStatus.PENDING }

        if (approve) {
            val targetStatus = if (project.status == ProjectStatus.FINAL_REVIEW) {
                val intermediate = ProjectStateMachine.requireTransition(project.status, ProjectStatus.AWAITING_SIGNOFF)
                ProjectStateMachine.requireTransition(intermediate, ProjectStatus.DELIVERED)
            } else {
                ProjectStateMachine.requireTransition(project.status, ProjectStatus.DELIVERED)
            }

            database.withTransaction {
                database.projectDao().upsertProject(project.copy(status = targetStatus))
                database.projectDao().upsertApproval(
                    (pendingSignOff ?: ApprovalEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = projectId,
                        kind = ApprovalKind.SIGN_OFF,
                        refId = projectId,
                        status = ApprovalStatus.APPROVED,
                        requestedAt = now
                    )).copy(
                        status = ApprovalStatus.APPROVED,
                        decidedAt = now,
                        note = note?.takeIf { it.isNotBlank() } ?: "Signed off by CEO / Chairman"
                    )
                )
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = projectId,
                        authorId = "emp_ceo",
                        content = "Project '${project.title}' officially DELIVERED after Chairman sign-off.",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "chairman",
                        action = "PROJECT_DELIVERED",
                        detail = "Signed off and delivered '${project.title}'.",
                        createdAt = now
                    )
                )
            }
        } else {
            val cleanReason = note?.takeIf { it.isNotBlank() } ?: "Sign-off declined; return to execution"
            val intermediate = if (project.status == ProjectStatus.AWAITING_SIGNOFF) {
                ProjectStateMachine.requireTransition(project.status, ProjectStatus.FINAL_REVIEW)
            } else {
                project.status
            }
            val backToExec = ProjectStateMachine.requireTransition(intermediate, ProjectStatus.EXECUTING)

            database.withTransaction {
                database.projectDao().upsertProject(project.copy(status = backToExec))
                if (pendingSignOff != null) {
                    database.projectDao().upsertApproval(
                        pendingSignOff.copy(
                            status = ApprovalStatus.REJECTED,
                            decidedAt = now,
                            note = cleanReason
                        )
                    )
                }
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = projectId,
                        authorId = "chairman",
                        content = "Sign-off declined for '${project.title}': $cleanReason",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "chairman",
                        action = "SIGNOFF_REJECTED",
                        detail = "${project.title}: $cleanReason",
                        createdAt = now
                    )
                )
            }
        }
    }

    suspend fun archiveProject(projectId: String): Result<Unit> = runCatching {
        val project = database.projectDao().getProject(projectId)
            ?: throw IllegalArgumentException("Project '$projectId' not found")
        val archived = ProjectStateMachine.requireTransition(project.status, ProjectStatus.ARCHIVED)
        val now = System.currentTimeMillis()
        database.withTransaction {
            database.projectDao().upsertProject(project.copy(status = archived))
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PROJECT_ARCHIVED",
                    detail = "Archived project '${project.title}'.",
                    createdAt = now
                )
            )
        }
    }

    private suspend fun executeFinalQaModelReview(
        project: ProjectEntity,
        tasks: List<TaskEntity>,
        verifiedFileLines: List<String>,
        qaEmployee: com.example.data.room.entity.EmployeeEntity?
    ): Triple<ReviewEntity, DeterministicReviewVerdict, String> {
        val routes = qaEmployee?.let { modelResolver.resolveForEmployee(it.id) }
            ?.takeIf { it.primary != null || it.fallback != null }
            ?: run {
                val all = organizationRepository.observeEmployees().first().filter { it.status == EmployeeStatus.ACTIVE }
                all.firstNotNullOfOrNull { emp ->
                    modelResolver.resolveForEmployee(emp.id).takeIf { it.primary != null || it.fallback != null }
                }
            }
            ?: throw IllegalStateException("No enabled LLM provider/model configured for Final QA review.")

        val handbook = organizationRepository.getCompanyHandbook()
        val systemPrompt = buildString {
            appendLine("## Company Handbook")
            appendLine(handbook.trim())
            appendLine()
            appendLine("## Final QA Office Role")
            appendLine(qaEmployee?.rolePrompt ?: "You are Chief Quality Officer auditing final consolidated project deliverables.")
            appendLine()
            appendLine("Evaluate overall project completion against all tasks, tool outputs, and verified files.")
            appendLine("Output ONLY a single valid JSON object matching Appendix A Review schema:")
            appendLine("""{"accuracy":9,"completeness":9,"usability":9,"professionalism":9,"fixes":[],"verifiedClaims":["..."],"unverifiedClaims":[]}""")
        }.trim()

        val taskSummaries = tasks.joinToString("\n") { t ->
            val summary = t.resultJson?.let { raw ->
                runCatching { json.decodeFromString<TaskResultPayload>(raw).summary }.getOrNull()
            } ?: "Completed"
            "- [${t.id}] ${t.title} (${t.riskLevel}): $summary"
        }
        val userPrompt = buildString {
            appendLine("Project: ${project.title} (${project.language})")
            appendLine("Request: ${project.request}")
            appendLine("Total Spend: \$${String.format(Locale.US, "%.4f", project.spentUsd)} / Cap \$${String.format(Locale.US, "%.2f", project.budgetCapUsd)}")
            appendLine()
            appendLine("## Completed Tasks (${tasks.size})")
            appendLine(taskSummaries)
            appendLine()
            appendLine("## Verified Workspace Deliverables (${verifiedFileLines.size})")
            if (verifiedFileLines.isEmpty()) appendLine("(Executive summary generated)") else verifiedFileLines.forEach { appendLine(it) }
        }.trim()

        val messages = mutableListOf(
            ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(systemPrompt))),
            ChatMessage(MessageRole.USER, listOf(Part.Text(userPrompt)))
        )

        var lastErr = ""
        for (attempt in 1..2) {
            val sb = StringBuilder()
            var inTok = 0
            var outTok = 0
            var cost = 0.0
            var activeRoute: ModelRoute? = routes.primary ?: routes.fallback
            var errMsg: String? = null

            fallbackExecutor.execute(
                routes = routes.copy(temperature = 0.1),
                requestFactory = { r -> LlmRequest(model = r.modelId, messages = messages, temperature = 0.1, jsonMode = true) },
                onRouteActivated = { r, _ -> activeRoute = r }
            ).collect { ev ->
                when (ev) {
                    is StreamEvent.TextDelta -> sb.append(ev.text)
                    is StreamEvent.Usage -> {
                        inTok = ev.inTokens
                        outTok = ev.outTokens
                        cost = ev.costUsd
                    }
                    is StreamEvent.Error -> errMsg = ev.message
                    is StreamEvent.Done, is StreamEvent.ToolCall -> Unit
                }
            }

            if (inTok > 0 || outTok > 0 || cost > 0.0) {
                activeRoute?.let { r ->
                    providerRepository.recordUsage(
                        employeeId = qaEmployee?.id ?: "emp_cqo",
                        projectId = project.id,
                        providerId = r.providerId,
                        model = r.modelId,
                        inTokens = inTok,
                        outTokens = outTok,
                        costUsd = cost
                    )
                }
            }

            val raw = sb.toString().trim()
            if (raw.isEmpty() && errMsg != null) {
                throw IllegalStateException("Final QA provider error: $errMsg")
            }

            val parsedDto = runCatching {
                val cleaned = raw.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                val s = cleaned.indexOf('{')
                val e = cleaned.lastIndexOf('}')
                require(s >= 0 && e > s) { "Missing JSON object" }
                json.decodeFromString<ReviewResponseDto>(cleaned.substring(s, e + 1))
            }
            if (parsedDto.isSuccess) {
                val dto = parsedDto.getOrThrow()
                val passAvg = database.storageDao().getSetting(RiskBasedReviewEngine.KEY_REVIEW_PASS_AVG)
                    ?.toDoubleOrNull()?.coerceIn(5.0, 9.5) ?: RiskBasedReviewEngine.DEFAULT_PASS_AVG_THRESHOLD
                val passMin = database.storageDao().getSetting(RiskBasedReviewEngine.KEY_REVIEW_PASS_MIN)
                    ?.toIntOrNull()?.coerceIn(3, 9) ?: RiskBasedReviewEngine.DEFAULT_PASS_MIN_SCORE
                val verdictRes = ReviewScoreCalculator.validateAndCompute(
                    dto = dto,
                    minAverage = passAvg,
                    minDimensionScore = passMin
                )
                if (verdictRes.isSuccess) {
                    val verdict = verdictRes.getOrThrow()
                    val entity = ReviewEntity(
                        id = "rev_${UUID.randomUUID().toString().take(8)}",
                        taskId = tasks.last().id,
                        tier = ReviewTier.FINAL,
                        reviewerId = qaEmployee?.id,
                        accuracy = verdict.accuracy,
                        completeness = verdict.completeness,
                        usability = verdict.usability,
                        professionalism = verdict.professionalism,
                        average = verdict.average,
                        verdict = verdict.verdict,
                        fixesJson = json.encodeToString(dto.fixes),
                        createdAt = System.currentTimeMillis()
                    )
                    val fixDesc = dto.fixes.joinToString("; ") { "${it.issue}: ${it.requiredChange}" }
                    return Triple(entity, verdict, fixDesc)
                } else {
                    lastErr = verdictRes.exceptionOrNull()?.message ?: "Invalid score bounds"
                }
            } else {
                lastErr = parsedDto.exceptionOrNull()?.message ?: "Invalid JSON"
            }

            if (attempt == 1) {
                messages.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(raw))))
                messages.add(
                    ChatMessage(
                        MessageRole.USER,
                        listOf(Part.Text("Invalid Review JSON ($lastErr). Output ONLY valid Appendix A JSON."))
                    )
                )
            }
        }
        throw IllegalStateException("Final QA returned invalid Review JSON after retry: $lastErr")
    }

    private fun buildExecutiveSummaryMarkdown(
        project: ProjectEntity,
        brief: ProjectBrief?,
        tasks: List<TaskEntity>,
        verifiedFileLines: List<String>
    ): String = buildString {
        appendLine("# Executive Delivery Summary — ${project.title}")
        appendLine()
        appendLine("**Project ID:** `${project.id}` | **Language:** `${project.language}` | **Spend:** $${String.format(Locale.US, "%.4f", project.spentUsd)} / Cap $${String.format(Locale.US, "%.2f", project.budgetCapUsd)}")
        appendLine()
        appendLine("## Objective")
        appendLine(brief?.objective ?: project.request)
        appendLine()
        appendLine("## Completed Workstreams (${tasks.size})")
        tasks.forEachIndexed { idx, t ->
            val summary = t.resultJson?.let { raw ->
                runCatching { json.decodeFromString<TaskResultPayload>(raw).summary }.getOrNull()
            } ?: "Completed"
            appendLine("${idx + 1}. **${t.title}** (${t.riskLevel}): $summary")
        }
        appendLine()
        appendLine("## Verified Deliverables")
        if (verifiedFileLines.isEmpty()) {
            appendLine("- `exec_summary.md` & `exec_summary.docx`")
        } else {
            verifiedFileLines.forEach { appendLine(it) }
        }
    }.trim()

    private suspend fun writeExecutiveSummaryArtifacts(
        project: ProjectEntity,
        lastTaskId: String,
        summaryMd: String
    ) {
        val mdBytes = markdownGenerator.generate(
            title = "Executive Summary — ${project.title}",
            sections = listOf("Summary" to summaryMd),
            author = "Chief Quality Officer (CQO)"
        )
        workspaceManager.writeFile(
            projectId = project.id,
            taskId = lastTaskId,
            relativePath = "exec_summary.md",
            mime = "text/markdown",
            bytes = mdBytes,
            createdBy = "emp_cqo",
            validateOutput = true
        )

        val paragraphs = summaryMd.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val docxBytes = docxGenerator.generate(
            title = "Executive Summary — ${project.title}",
            author = "Chief Quality Officer (CQO)",
            sections = listOf(com.example.data.files.DocxSection("Executive Summary", paragraphs.joinToString("\n")))
        )
        workspaceManager.writeFile(
            projectId = project.id,
            taskId = lastTaskId,
            relativePath = "exec_summary.docx",
            mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            bytes = docxBytes,
            createdBy = "emp_cqo",
            validateOutput = true
        )

        val pdfGen = pdfGenerator
        if (pdfGen != null) {
            runCatching {
                pdfGen.generate(
                    docTitle = "Executive Summary — ${project.title}",
                    author = "Chief Quality Officer (CQO)",
                    sections = listOf(com.example.data.files.PdfDocumentSection("Summary", paragraphs.joinToString("\n")))
                )
            }.onSuccess { pdfBytes ->
                val pdfCheck = fileValidator.validate("exec_summary.pdf", "application/pdf", pdfBytes)
                if (pdfCheck.isValid) {
                    workspaceManager.writeFile(
                        projectId = project.id,
                        taskId = lastTaskId,
                        relativePath = "exec_summary.pdf",
                        mime = "application/pdf",
                        bytes = pdfBytes,
                        createdBy = "emp_cqo",
                        validateOutput = true
                    )
                }
            }
        }
    }
}
