package com.example.domain.usecases

import androidx.room.withTransaction
import com.example.data.files.FileValidator
import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.EscalationManager
import com.example.domain.engine.TaskResultPayload
import com.example.domain.engine.TaskReviewHook
import com.example.domain.engine.ToolCallTraceEntry
import com.example.domain.models.ChatMessage
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.MessageScope
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.ReviewTier
import com.example.domain.models.RiskLevel
import com.example.domain.models.StreamEvent
import com.example.domain.models.TaskStatus
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.statemachine.TaskStateMachine
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

@Serializable
data class ReviewFixItem(
    val issue: String = "",
    val requiredChange: String = ""
)

@Serializable
data class ReviewResponseDto(
    val accuracy: Int = 0,
    val completeness: Int = 0,
    val usability: Int = 0,
    val professionalism: Int = 0,
    val fixes: List<ReviewFixItem> = emptyList(),
    val verifiedClaims: List<String> = emptyList(),
    val unverifiedClaims: List<String> = emptyList()
)

data class DeterministicReviewVerdict(
    val accuracy: Int,
    val completeness: Int,
    val usability: Int,
    val professionalism: Int,
    val average: Double,
    val minScore: Int,
    val verdict: String,
    val passed: Boolean
)

/**
 * Computes review verdicts strictly in code (Section 10 & Appendix A).
 * Any verdict or average returned by the LLM is ignored.
 */
object ReviewScoreCalculator {
    fun validateAndCompute(
        dto: ReviewResponseDto,
        minAverage: Double = 8.0,
        minDimensionScore: Int = 6
    ): Result<DeterministicReviewVerdict> = runCatching {
        val scores = listOf(
            "accuracy" to dto.accuracy,
            "completeness" to dto.completeness,
            "usability" to dto.usability,
            "professionalism" to dto.professionalism
        )
        for ((name, score) in scores) {
            require(score in 1..10) { "Review score '$name' must be between 1 and 10 (got $score)." }
        }
        val avg = scores.sumOf { it.second } / 4.0
        val minScore = scores.minOf { it.second }
        val passed = avg >= minAverage - 1e-6 && minScore >= minDimensionScore
        DeterministicReviewVerdict(
            accuracy = dto.accuracy,
            completeness = dto.completeness,
            usability = dto.usability,
            professionalism = dto.professionalism,
            average = avg,
            minScore = minScore,
            verdict = if (passed) "PASS" else "REWORK",
            passed = passed
        )
    }
}

/**
 * Risk-based multi-tier review engine (Sections 7, 10 & Appendix A):
 * - LOW: HEAD only (Utility Model allowed)
 * - MEDIUM: PEER + HEAD
 * - HIGH: PEER + HEAD + QA (emp_cqo, auditing toolTraceJson & workspace files)
 * - Enforces 1 invalid-JSON retry, deterministic calibrated scoring (configurable, default avg >= 7.5 & min >= 6),
 *   configurable rework cycles, escalation to Chairman, and memory extraction on Done.
 */
class RiskBasedReviewEngine(
    private val database: AppDatabase,
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor,
    private val escalationManager: EscalationManager,
    private val workspaceManager: WorkspaceManager,
    private val fileValidator: FileValidator,
    private val finalDeliveryCoordinator: FinalDeliveryCoordinator
) : TaskReviewHook {

    companion object {
        const val KEY_REWORK_MAX = "limit_rework_max"
        const val KEY_REVIEW_PASS_AVG = "review_pass_avg_threshold"
        const val KEY_REVIEW_PASS_MIN = "review_pass_min_threshold"
        const val DEFAULT_REWORK_MAX = 2
        const val DEFAULT_PASS_AVG_THRESHOLD = 7.5
        const val DEFAULT_PASS_MIN_SCORE = 6
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun tiersForRisk(riskLevel: RiskLevel): List<ReviewTier> = when (riskLevel) {
        RiskLevel.LOW -> listOf(ReviewTier.HEAD)
        RiskLevel.MEDIUM -> listOf(ReviewTier.PEER, ReviewTier.HEAD)
        RiskLevel.HIGH -> listOf(ReviewTier.PEER, ReviewTier.HEAD, ReviewTier.QA)
    }

    override suspend fun onTaskEnteredReview(projectId: String, taskId: String) {
        val project = database.projectDao().getProject(projectId) ?: return
        val task = database.projectDao().getTask(taskId) ?: return
        if (task.status != TaskStatus.InReview) return

        val allEmployees = organizationRepository.observeEmployees().first()
        val activeEmployees = allEmployees.filter { it.status == EmployeeStatus.ACTIVE }
        val handbook = organizationRepository.getCompanyHandbook()

        val passAvg = database.storageDao().getSetting(KEY_REVIEW_PASS_AVG)
            ?.toDoubleOrNull()?.coerceIn(5.0, 9.5) ?: DEFAULT_PASS_AVG_THRESHOLD
        val passMin = database.storageDao().getSetting(KEY_REVIEW_PASS_MIN)
            ?.toIntOrNull()?.coerceIn(3, 9) ?: DEFAULT_PASS_MIN_SCORE

        val reviewLevel = com.example.domain.engine.ReviewLevel.fromSetting(
            database.storageDao().getSetting(com.example.domain.engine.ReviewLevel.KEY_REVIEW_LEVEL)
        )
        val parsedTrace = task.toolTraceJson?.let { raw ->
            runCatching { json.decodeFromString<List<ToolCallTraceEntry>>(raw) }.getOrNull()
        }.orEmpty()
        val detReport = com.example.domain.engine.DeterministicReviewChecker.evaluate(
            outputText = task.resultJson.orEmpty(),
            traceEntries = parsedTrace
        )
        if (com.example.domain.engine.DeterministicReviewChecker.shouldSkipLlmReview(reviewLevel, task.riskLevel, detReport)) {
            val nowFast = System.currentTimeMillis()
            val doneState = TaskStateMachine.requireTransition(TaskStatus.InReview, TaskStatus.Done, task.reworkCount, DEFAULT_REWORK_MAX)
            database.withTransaction {
                database.projectDao().upsertTask(task.copy(status = doneState, blockedReason = null, updatedAt = nowFast))
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = projectId,
                        authorId = "review_engine",
                        content = "Task '${task.title}' passed deterministic checks (${detReport.checksRun.joinToString(", ")}) under ReviewLevel=${reviewLevel.name} and moved to Done (LLM review skipped).",
                        createdAt = nowFast
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "review_engine",
                        action = "TASK_FAST_PASSED_DETERMINISTIC",
                        detail = "ReviewLevel=${reviewLevel.name}, risk=${task.riskLevel}, checks=${detReport.checksRun.joinToString(",")}",
                        createdAt = nowFast
                    )
                )
            }
            finalDeliveryCoordinator.checkAndRunFinalQa(projectId)
            return
        }

        val tiers = tiersForRisk(task.riskLevel)
        val tierEntities = mutableListOf<ReviewEntity>()
        val failedDetails = mutableListOf<String>()
        val verifiedLessons = mutableListOf<String>()

        val tierOutcomes = coroutineScope {
            tiers.map { tier ->
                async {
                    val reviewer = selectReviewerForTier(tier, task, allEmployees, activeEmployees)
                    tier to executeSingleReview(
                        project = project,
                        task = task,
                        tier = tier,
                        reviewer = reviewer,
                        handbook = handbook,
                        passAvg = passAvg,
                        passMin = passMin
                    )
                }
            }.awaitAll()
        }

        for ((tier, outcome) in tierOutcomes) {
            if (outcome.isFailure) {
                val errMsg = outcome.exceptionOrNull()?.message ?: "Review execution failed for ${tier.name}"
                escalationManager.escalateBlockedTask(
                    projectId = projectId,
                    task = task,
                    reason = "Review failed (${tier.name}): $errMsg"
                )
                return
            }

            val result = outcome.getOrThrow()
            database.collaborationDao().insertReview(result.entity)
            tierEntities.add(result.entity)
            if (result.verdict.passed) {
                verifiedLessons.addAll(result.dto.verifiedClaims)
            } else {
                val fixText = result.dto.fixes.joinToString("; ") { f ->
                    listOf(f.issue, f.requiredChange).filter { it.isNotBlank() }.joinToString(" -> ")
                }
                val unverifiedText = result.dto.unverifiedClaims.takeIf { it.isNotEmpty() }
                    ?.joinToString(", ", prefix = "Unverified claims: ")
                    .orEmpty()
                failedDetails.add(
                    "[${tier.name} avg=${String.format(Locale.US, "%.1f", result.verdict.average)}/${String.format(Locale.US, "%.1f", passAvg)}, min=${result.verdict.minScore}/$passMin] $fixText $unverifiedText".trim()
                )
            }
        }

        val now = System.currentTimeMillis()
        val latestTask = database.projectDao().getTask(taskId) ?: task
        if (latestTask.status != TaskStatus.InReview) return

        if (failedDetails.isEmpty()) {
            val doneState = TaskStateMachine.requireTransition(TaskStatus.InReview, TaskStatus.Done)
            database.withTransaction {
                database.projectDao().upsertTask(
                    latestTask.copy(
                        status = doneState,
                        blockedReason = null,
                        updatedAt = now
                    )
                )
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = projectId,
                        authorId = tierEntities.lastOrNull()?.reviewerId ?: "emp_cqo",
                        content = "Task '${latestTask.title}' PASSED ${tiers.joinToString("->") { it.name }} review and moved to Done.",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "review_engine",
                        action = "TASK_REVIEW_PASSED",
                        detail = "Task '${latestTask.title}' passed ${tiers.size} review tier(s).",
                        createdAt = now
                    )
                )
            }

            // Section 6: Save up to 3 short lessons into EmployeeMemory once Done
            saveCompletionMemories(latestTask, verifiedLessons, tierEntities)

            // Check if project has completed all tasks -> Final QA + Auto-Delivery or Sign-off
            finalDeliveryCoordinator.checkAndRunFinalQa(projectId)
        } else {
            val combinedFixes = failedDetails.joinToString(" | ").take(1200)
            val configuredMax = database.storageDao().getSetting(KEY_REWORK_MAX)?.toIntOrNull()
                ?: DEFAULT_REWORK_MAX
            val maxRework = configuredMax.coerceIn(1, 5)

            val reworkState = TaskStateMachine.requireTransition(TaskStatus.InReview, TaskStatus.Rework, latestTask.reworkCount, maxRework)
            val newReworkCount = latestTask.reworkCount + 1
            val reworkedTask = latestTask.copy(
                status = reworkState,
                reworkCount = newReworkCount,
                blockedReason = combinedFixes,
                updatedAt = now
            )

            database.withTransaction {
                database.projectDao().upsertTask(reworkedTask)
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = projectId,
                        authorId = tierEntities.lastOrNull()?.reviewerId ?: "emp_cqo",
                        content = "Task '${latestTask.title}' sent to REWORK (#$newReworkCount/$maxRework): $combinedFixes",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "review_engine",
                        action = "TASK_REVIEW_REWORK",
                        detail = "Task '${latestTask.title}' failed review (#$newReworkCount/$maxRework): $combinedFixes",
                        createdAt = now
                    )
                )
            }

            if (newReworkCount >= maxRework) {
                escalationManager.escalateBlockedTask(
                    projectId = projectId,
                    task = reworkedTask,
                    reason = "Failed review $newReworkCount times (limit $maxRework). Fixes required: $combinedFixes"
                )
            }
        }
    }

    private data class SingleTierOutcome(
        val entity: ReviewEntity,
        val dto: ReviewResponseDto,
        val verdict: DeterministicReviewVerdict
    )

    private suspend fun executeSingleReview(
        project: ProjectEntity,
        task: TaskEntity,
        tier: ReviewTier,
        reviewer: EmployeeEntity?,
        handbook: String,
        passAvg: Double = DEFAULT_PASS_AVG_THRESHOLD,
        passMin: Int = DEFAULT_PASS_MIN_SCORE
    ): Result<SingleTierOutcome> = runCatching {
        val routes = resolveReviewRoute(project, task, tier, reviewer)
        val resultPayload = task.resultJson?.let { raw ->
            runCatching { json.decodeFromString<TaskResultPayload>(raw) }.getOrNull()
        }
        val traces = task.toolTraceJson?.let { raw ->
            runCatching { json.decodeFromString<List<ToolCallTraceEntry>>(raw) }.getOrDefault(emptyList())
        }.orEmpty()
        val taskFiles = workspaceManager.listFiles(project.id)
            .filter { it.taskId == task.id || it.createdBy == task.ownerId }
            .distinctBy { it.path }

        val fileChecks = taskFiles.map { rec ->
            val check = workspaceManager.readFileBytes(project.id, rec.path, rec.version).fold(
                onSuccess = { bytes ->
                    val res = fileValidator.validate(rec.path, rec.mime, bytes)
                    if (res.isValid) "VALID (${res.details})" else "INVALID (${res.error})"
                },
                onFailure = { ex -> "MISSING (${ex.message})" }
            )
            "- ${rec.path} v${rec.version} [${rec.mime}]: $check"
        }

        val systemPrompt = buildString {
            appendLine("## Company Handbook")
            appendLine(handbook.trim())
            appendLine()
            if (reviewer != null) {
                appendLine("## Reviewer Role")
                appendLine("You are ${reviewer.name} (${reviewer.title}). Tier: ${tier.name}.")
                appendLine(reviewer.rolePrompt.trim())
                appendLine()
            }
            appendLine("## Review Rules (Appendix A)")
            appendLine("Score each dimension from 1 to 10 (integers): accuracy, completeness, usability, professionalism.")
            appendLine("Pass threshold: average >= ${String.format(Locale.US, "%.1f", passAvg)} and every score >= $passMin.")
            appendLine("Calibration: Reward solid, complete work that meets acceptance criteria and matches tool traces/deliverables with 8-10. Only score below threshold and populate fixes when there are genuine factual defects, unverified claims, missing deliverables, or unmet criteria.")
            appendLine("Verify facts, calculations, and URLs against tool traces. Never fabricate scores or verified claims.")
            appendLine("Output ONLY a single valid JSON object matching this exact schema (no markdown, no prose):")
            appendLine("""{"accuracy":8,"completeness":8,"usability":8,"professionalism":8,"fixes":[{"issue":"","requiredChange":""}],"verifiedClaims":["..."],"unverifiedClaims":[]}""")
        }.trim()

        val userPrompt = buildString {
            appendLine("Project: ${project.title} (${project.language})")
            appendLine("Task (${task.id}): ${task.title}")
            appendLine("Risk Level: ${task.riskLevel}")
            appendLine("Description: ${task.description}")
            appendLine("Acceptance Criteria: ${task.acceptanceCriteria}")
            appendLine("Rework Attempt: ${task.reworkCount}")
            appendLine()
            appendLine("## Task Output")
            appendLine(resultPayload?.rawOutput ?: task.resultJson ?: "(no output)")
            appendLine()
            appendLine("## Tool Execution Trace (${traces.size} calls)")
            if (traces.isEmpty()) {
                appendLine("(No tools executed)")
            } else {
                traces.take(25).forEach { tr ->
                    appendLine("- #${tr.step} ${tr.tool} [success=${tr.success}, source=${tr.source}]: ${tr.outputPreview.take(220)}")
                }
            }
            appendLine()
            appendLine("## Workspace Deliverable Verification (${fileChecks.size} files)")
            if (fileChecks.isEmpty()) {
                appendLine("(No workspace files recorded for this task)")
            } else {
                fileChecks.forEach { appendLine(it) }
            }
        }.trim()

        val messages = mutableListOf(
            ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(systemPrompt))),
            ChatMessage(MessageRole.USER, listOf(Part.Text(userPrompt)))
        )

        var lastRaw = ""
        var lastError = ""
        for (attempt in 1..2) {
            val raw = callReviewerModel(
                project = project,
                reviewerId = reviewer?.id ?: "emp_cqo",
                routes = routes,
                messages = messages
            ).getOrThrow()
            lastRaw = raw

            val parsed = parseReviewResponse(raw)
            if (parsed.isSuccess) {
                val dto = parsed.getOrThrow()
                val verdictCheck = ReviewScoreCalculator.validateAndCompute(
                    dto = dto,
                    minAverage = passAvg,
                    minDimensionScore = passMin
                )
                if (verdictCheck.isSuccess) {
                    val verdict = verdictCheck.getOrThrow()
                    val entity = ReviewEntity(
                        id = "rev_${UUID.randomUUID().toString().take(8)}",
                        taskId = task.id,
                        tier = tier,
                        reviewerId = reviewer?.id,
                        accuracy = verdict.accuracy,
                        completeness = verdict.completeness,
                        usability = verdict.usability,
                        professionalism = verdict.professionalism,
                        average = verdict.average,
                        verdict = verdict.verdict,
                        fixesJson = json.encodeToString(dto.fixes),
                        createdAt = System.currentTimeMillis()
                    )
                    return@runCatching SingleTierOutcome(entity, dto, verdict)
                } else {
                    lastError = verdictCheck.exceptionOrNull()?.message ?: "Invalid review score bounds"
                }
            } else {
                lastError = parsed.exceptionOrNull()?.message ?: "Invalid Review JSON"
            }

            if (attempt == 1) {
                messages.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(lastRaw))))
                messages.add(
                    ChatMessage(
                        MessageRole.USER,
                        listOf(
                            Part.Text(
                                "Your output failed Appendix A Review validation: $lastError. " +
                                    "Output ONLY one valid JSON object with integer scores 1..10: " +
                                    "accuracy, completeness, usability, professionalism, fixes, verifiedClaims, unverifiedClaims."
                            )
                        )
                    )
                )
            }
        }

        throw IllegalStateException("Reviewer returned invalid Review JSON after retry: $lastError (raw=${lastRaw.take(180)})")
    }

    private suspend fun callReviewerModel(
        project: ProjectEntity,
        reviewerId: String,
        routes: ResolvedEmployeeRoutes,
        messages: List<ChatMessage>
    ): Result<String> = runCatching {
        val sb = StringBuilder()
        var inTokens = 0
        var outTokens = 0
        var cost = 0.0
        var errMsg: String? = null
        var activeRoute: ModelRoute? = routes.primary ?: routes.fallback

        fallbackExecutor.execute(
            routes = routes,
            requestFactory = { route ->
                LlmRequest(
                    model = route.modelId,
                    messages = messages,
                    temperature = 0.1,
                    jsonMode = true
                )
            },
            onRouteActivated = { route, _ -> activeRoute = route }
        ).collect { ev ->
            when (ev) {
                is StreamEvent.TextDelta -> sb.append(ev.text)
                is StreamEvent.Usage -> {
                    inTokens = ev.inTokens
                    outTokens = ev.outTokens
                    cost = ev.costUsd
                }
                is StreamEvent.Error -> errMsg = ev.message
                is StreamEvent.Done, is StreamEvent.ToolCall -> Unit
            }
        }

        if (inTokens > 0 || outTokens > 0 || cost > 0.0) {
            val used = activeRoute
            if (used != null) {
                providerRepository.recordUsage(
                    employeeId = reviewerId,
                    projectId = project.id,
                    providerId = used.providerId,
                    model = used.modelId,
                    inTokens = inTokens,
                    outTokens = outTokens,
                    costUsd = cost
                )
            }
        }

        val text = sb.toString().trim()
        if (text.isEmpty() && errMsg != null) {
            throw IllegalStateException(errMsg)
        }
        text
    }

    private suspend fun resolveReviewRoute(
        project: ProjectEntity,
        task: TaskEntity,
        tier: ReviewTier,
        reviewer: EmployeeEntity?
    ): ResolvedEmployeeRoutes {
        val reviewerRoutes = reviewer?.let { modelResolver.resolveForEmployee(it.id) }
        val ownerRoutes = task.ownerId?.let { modelResolver.resolveForEmployee(it) }

        // Section 7: LOW risk HEAD review allows Utility Model
        if (task.riskLevel == RiskLevel.LOW && tier == ReviewTier.HEAD) {
            val util = providerRepository.observeUtilityModel().first()
            val uProv = util.providerId?.trim().orEmpty()
            val uModel = util.modelId?.trim().orEmpty()
            if (uProv.isNotEmpty() && uModel.isNotEmpty()) {
                return ResolvedEmployeeRoutes(
                    primary = ModelRoute(uProv, uModel),
                    fallback = reviewerRoutes?.primary ?: ownerRoutes?.primary,
                    temperature = 0.1
                )
            }
        }

        val resolved = reviewerRoutes?.takeIf { it.primary != null || it.fallback != null }
            ?: ownerRoutes?.takeIf { it.primary != null || it.fallback != null }
            ?: throw IllegalStateException("No enabled LLM provider/model configured for review tier ${tier.name} on project '${project.title}'.")
        return resolved.copy(temperature = 0.1)
    }

    private fun selectReviewerForTier(
        tier: ReviewTier,
        task: TaskEntity,
        allEmployees: List<EmployeeEntity>,
        activeEmployees: List<EmployeeEntity>
    ): EmployeeEntity? {
        val ownerId = task.ownerId
        val owner = allEmployees.firstOrNull { it.id == ownerId }
        val designatedReviewer = task.reviewerId?.let { revId ->
            activeEmployees.firstOrNull { it.id == revId && it.id != ownerId }
        }
        return when (tier) {
            ReviewTier.HEAD -> {
                designatedReviewer
                    ?: activeEmployees.firstOrNull {
                        it.id != ownerId && (it.id == owner?.managerId || it.title.contains("Head", ignoreCase = true) || it.title.contains("Chief", ignoreCase = true))
                    }
                    ?: activeEmployees.firstOrNull { it.id == "emp_coo" && it.id != ownerId }
                    ?: activeEmployees.firstOrNull { it.id != ownerId }
            }
            ReviewTier.PEER -> {
                activeEmployees.firstOrNull {
                    it.id != ownerId &&
                        it.id != designatedReviewer?.id &&
                        it.departmentId == owner?.departmentId
                } ?: activeEmployees.firstOrNull {
                    it.id != ownerId &&
                        it.id != designatedReviewer?.id &&
                        it.id != "emp_cqo"
                } ?: designatedReviewer
                    ?: activeEmployees.firstOrNull { it.id != ownerId }
            }
            ReviewTier.QA, ReviewTier.FINAL -> {
                activeEmployees.firstOrNull { it.id == "emp_cqo" && it.id != ownerId }
                    ?: activeEmployees.firstOrNull { it.departmentId == "dept_quality" && it.id != ownerId }
                    ?: designatedReviewer
                    ?: activeEmployees.firstOrNull { it.id != ownerId }
            }
        }
    }

    private fun parseReviewResponse(raw: String): Result<ReviewResponseDto> = runCatching {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        require(start >= 0 && end > start) { "No JSON object found in review response." }
        val jsonSlice = cleaned.substring(start, end + 1)
        json.decodeFromString<ReviewResponseDto>(jsonSlice)
    }

    private suspend fun saveCompletionMemories(
        task: TaskEntity,
        verifiedClaims: List<String>,
        reviews: List<ReviewEntity>
    ) {
        val ownerId = task.ownerId ?: return
        val now = System.currentTimeMillis()
        val avgScore = reviews.map { it.average }.average().let {
            if (it.isNaN()) 8.0 else it
        }
        val lessons = buildList {
            add("Task '${task.title}' passed review (avg ${String.format(Locale.US, "%.1f", avgScore)}/10) using criteria: ${task.acceptanceCriteria.take(120)}")
            verifiedClaims.filter { it.isNotBlank() }.take(2).forEach { claim ->
                add("Verified insight from '${task.title}': ${claim.take(160)}")
            }
        }.take(3)

        lessons.forEachIndexed { idx, lesson ->
            database.organizationDao().insertMemory(
                EmployeeMemoryEntity(
                    employeeId = ownerId,
                    kind = "TASK_LESSON",
                    content = lesson,
                    createdAt = now + idx
                )
            )
        }
    }
}
