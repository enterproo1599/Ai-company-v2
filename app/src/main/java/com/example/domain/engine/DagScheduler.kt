package com.example.domain.engine

import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.room.entity.MessageEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.MessageScope
import com.example.domain.models.ModelRoute
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ProjectStatus
import com.example.domain.models.RiskLevel
import com.example.domain.models.RoutingRequest
import com.example.domain.models.TaskStatus
import com.example.domain.statemachine.ProjectStateMachine
import com.example.domain.statemachine.TaskStateMachine
import com.example.domain.usecases.ProviderRouter
import com.example.domain.usecases.RiskBasedReviewEngine
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

data class SchedulerRunSummary(
    val projectId: String,
    val finalProjectStatus: ProjectStatus,
    val recoveredOrphanedTasks: Int,
    val inReviewCount: Int,
    val doneCount: Int,
    val blockedCount: Int,
    val pendingBacklogCount: Int
)

data class DelegatedSubtaskSpec(
    val title: String,
    val goal: String,
    val employeeId: String? = null
)

data class DelegatedSubtaskResult(
    val taskId: String,
    val title: String,
    val ownerId: String,
    val success: Boolean,
    val summary: String,
    val rawOutput: String
)

/**
 * Persisted, resumable, self-healing DAG scheduler respecting configurable max concurrent tasks (default 4),
 * dependency readiness (all predecessors Done), 3-tier failure recovery (retry with critique -> route/specialist failover ->
 * dynamic sub-task split), pause/stop flags, and process-death recovery.
 */
class DagScheduler(
    private val database: AppDatabase,
    private val agentTurnLoop: AgentTurnLoop,
    private val escalationManager: EscalationManager,
    private val taskReviewHook: TaskReviewHook = NoOpTaskReviewHook(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val providerRouter: ProviderRouter? = null,
    private val workspaceManager: com.example.data.tools.WorkspaceManager? = null,
    private val finalDeliveryCoordinator: com.example.domain.usecases.FinalDeliveryCoordinator? = null
) {
    companion object {
        const val KEY_CONCURRENT_TASKS = "limit_concurrent_tasks"
        const val DEFAULT_CONCURRENT_TASKS = 4
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val backgroundScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val projectJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val splitTxMutex = Mutex()

    fun launchProjectExecution(projectId: String): Job {
        val job = backgroundScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                runProjectUntilSettled(projectId)
            } finally {
                val curJob = kotlin.coroutines.coroutineContext[Job]
                if (curJob != null) {
                    projectJobs.remove(projectId, curJob)
                }
            }
        }
        projectJobs.put(projectId, job)?.cancel()
        job.start()
        return job
    }

    suspend fun cancelProjectExecutionJob(projectId: String) {
        val job = projectJobs.remove(projectId) ?: return
        job.cancel()
        if (kotlin.coroutines.coroutineContext[Job] !== job) {
            job.join()
        }
    }

    fun isProjectExecutionActive(projectId: String): Boolean =
        projectJobs[projectId]?.isActive == true

    /**
     * Ported from NousResearch/hermes-agent tools/delegate_task_tool.py (e84079c395):
     * Executes isolated parallel subagent tasks on DagScheduler's concurrency pool and persists them as `_sub_` child tasks.
     */
    suspend fun runDelegatedWave(
        projectId: String,
        parentTaskId: String,
        requesterId: String,
        specs: List<DelegatedSubtaskSpec>
    ): List<DelegatedSubtaskResult> {
        val project = database.projectDao().getProject(projectId)
            ?: throw IllegalArgumentException("Project '$projectId' not found")
        if (specs.isEmpty()) return emptyList()

        val depth = parentTaskId.split("_sub_").size - 1
        require(depth < 2) { "Subagent delegation depth limit reached (max depth 2)." }

        val maxConcurrent = database.storageDao().getSetting(KEY_CONCURRENT_TASKS)
            ?.toIntOrNull()?.coerceIn(1, 12) ?: DEFAULT_CONCURRENT_TASKS
        val semaphore = Semaphore(maxConcurrent)
        val now = System.currentTimeMillis()
        val batch = specs.take(6)

        val childTasks = batch.mapIndexed { idx, spec ->
            val ownerId = spec.employeeId?.takeIf { it.isNotBlank() } ?: requesterId
            val childId = "${parentTaskId}_sub_${idx + 1}_${UUID.randomUUID().toString().take(4)}"
            val task = TaskEntity(
                id = childId,
                projectId = projectId,
                title = spec.title.trim().take(120),
                description = spec.goal.trim(),
                ownerId = ownerId,
                reviewerId = "emp_cqo",
                riskLevel = RiskLevel.LOW,
                acceptanceCriteria = "Produce concrete verified output for delegated subtask: ${spec.title.trim()}",
                status = TaskStatus.InProgress,
                createdAt = now + idx,
                updatedAt = now + idx
            )
            database.projectDao().upsertTask(task)
            task
        }

        return coroutineScope {
            childTasks.map { childTask ->
                async(ioDispatcher) {
                    semaphore.withPermit {
                        when (val outcome = agentTurnLoop.executeTask(project, childTask)) {
                            is TurnOutcome.Success -> {
                                val parsed = runCatching {
                                    json.decodeFromString<TaskResultPayload>(outcome.resultJson)
                                }.getOrNull()
                                database.projectDao().upsertTask(
                                    childTask.copy(
                                        status = TaskStatus.Done,
                                        resultJson = outcome.resultJson,
                                        toolTraceJson = outcome.toolTraceJson,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                                DelegatedSubtaskResult(
                                    taskId = childTask.id,
                                    title = childTask.title,
                                    ownerId = childTask.ownerId ?: requesterId,
                                    success = true,
                                    summary = parsed?.summary ?: "Completed",
                                    rawOutput = parsed?.rawOutput ?: outcome.resultJson
                                )
                            }
                            is TurnOutcome.Failed -> {
                                database.projectDao().upsertTask(
                                    childTask.copy(
                                        status = TaskStatus.Blocked,
                                        blockedReason = outcome.reason,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                                DelegatedSubtaskResult(
                                    taskId = childTask.id,
                                    title = childTask.title,
                                    ownerId = childTask.ownerId ?: requesterId,
                                    success = false,
                                    summary = "Failed: ${outcome.reason}",
                                    rawOutput = outcome.reason
                                )
                            }
                            is TurnOutcome.Paused -> {
                                DelegatedSubtaskResult(
                                    taskId = childTask.id,
                                    title = childTask.title,
                                    ownerId = childTask.ownerId ?: requesterId,
                                    success = false,
                                    summary = "Paused: ${outcome.reason}",
                                    rawOutput = outcome.reason
                                )
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun runProjectUntilSettled(projectId: String): SchedulerRunSummary {
        val initialProject = database.projectDao().getProject(projectId)
            ?: throw IllegalArgumentException("Project '$projectId' not found")
        require(initialProject.planLocked) { "Cannot execute unlocked plan for '$projectId'" }

        val maxConcurrent = database.storageDao().getSetting(KEY_CONCURRENT_TASKS)
            ?.toIntOrNull()?.coerceIn(1, 12) ?: DEFAULT_CONCURRENT_TASKS
        val reworkMax = (database.storageDao().getSetting(RiskBasedReviewEngine.KEY_REWORK_MAX)
            ?.toIntOrNull() ?: RiskBasedReviewEngine.DEFAULT_REWORK_MAX).coerceIn(1, 5)
        val semaphore = Semaphore(maxConcurrent)
        val wakeSignal = Channel<Unit>(Channel.CONFLATED)

        val runningTaskIds = mutableSetOf<String>()
        val runningWorkers = mutableMapOf<String, Pair<Job, Long>>()
        val runningMutex = Mutex()
        val healingMutex = Mutex()
        val healingAttempts = mutableMapOf<String, Int>()
        val failedRoutesByTask = mutableMapOf<String, MutableSet<ModelRoute>>()
        var recoveredCount = 0

        val watchdogOverrideMs = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_WATCHDOG_TIMEOUT_MS)
            ?.toLongOrNull()?.takeIf { it > 0L }
        val watchdogMinutes = database.storageDao()
            .getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_WATCHDOG_TIMEOUT_MINUTES)
            ?.toIntOrNull()?.coerceIn(1, 120)
            ?: com.example.domain.models.CompanyLimitsConfig.DEFAULT_WATCHDOG_TIMEOUT_MINUTES
        val watchdogTimeoutMs = watchdogOverrideMs ?: (watchdogMinutes * 60_000L)
        val pollIntervalMs = minOf(maxOf(watchdogTimeoutMs / 3L, 50L), 10_000L)

        // Recover any orphaned InProgress tasks left behind by process death
        val startupTasks = database.projectDao().getTasksForProject(projectId)
        val orphaned = startupTasks.filter { it.status == TaskStatus.InProgress }
        if (orphaned.isNotEmpty() && !isPausedOrStopped(projectId)) {
            recoveredCount = orphaned.size
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "scheduler",
                    action = "SCHEDULER_RECOVERED",
                    detail = "Recovered $recoveredCount interrupted InProgress task(s) for ${initialProject.title}",
                    createdAt = System.currentTimeMillis()
                )
            )
        }

        supervisorScope {
            while (true) {
                val proj = database.projectDao().getProject(projectId) ?: break
                if (proj.status != ProjectStatus.EXECUTING || isPausedOrStopped(projectId)) {
                    // Wait for active workers to finish or exit if none running
                    val activeCount = runningMutex.withLock { runningTaskIds.size }
                    if (activeCount == 0) break
                    kotlinx.coroutines.withTimeoutOrNull(pollIntervalMs) { wakeSignal.receive() }
                    continue
                }

                // Watchdog: cancel & recover any hung active task exceeding configured timeout
                val nowCheck = System.currentTimeMillis()
                val timedOutWorkers = runningMutex.withLock {
                    runningWorkers.entries
                        .filter { (_, pair) -> (nowCheck - pair.second) >= watchdogTimeoutMs }
                        .map { (id, pair) -> id to pair.first }
                }
                for ((stuckTaskId, stuckJob) in timedOutWorkers) {
                    stuckJob.cancel(CancellationException("Watchdog timeout exceeded (${watchdogTimeoutMs}ms)"))
                    runCatching { stuckJob.join() }
                    val stuckTask = database.projectDao().getTask(stuckTaskId)
                    if (stuckTask != null && (stuckTask.status == TaskStatus.InProgress || stuckTask.status == TaskStatus.Rework)) {
                        val timeoutSec = (watchdogTimeoutMs / 1000L).coerceAtLeast(1L)
                        val reason = "Watchdog timeout after ${timeoutSec}s waiting on '${stuckTask.title}'"
                        database.storageDao().insertAuditLog(
                            AuditLogEntity(
                                id = UUID.randomUUID().toString(),
                                actor = "watchdog",
                                action = "WATCHDOG_TIMEOUT",
                                detail = reason,
                                createdAt = System.currentTimeMillis()
                            )
                        )
                        handleTaskFailureWithSelfHealing(
                            project = proj,
                            task = stuckTask,
                            reason = reason,
                            reworkMax = reworkMax,
                            healingMutex = healingMutex,
                            healingAttempts = healingAttempts,
                            failedRoutesByTask = failedRoutesByTask
                        )
                    }
                }

                val allTasks = database.projectDao().getTasksForProject(projectId)
                val deps = database.projectDao().getDependenciesForProject(projectId)
                val depsByTask = deps.groupBy { it.taskId }
                val taskStatusById = allTasks.associate { it.id to it.status }

                // 1. Orphaned / self-healing InProgress tasks first
                val resumeQueue = runningMutex.withLock {
                    allTasks.filter { it.status == TaskStatus.InProgress && it.id !in runningTaskIds }
                }

                // 2. Runnable Backlog (all dependencies Done) and Rework (reworkCount < reworkMax) tasks
                val readyQueue = runningMutex.withLock {
                    allTasks.filter { task ->
                        task.id !in runningTaskIds && isTaskRunnable(task, depsByTask, taskStatusById, reworkMax)
                    }
                }

                var launchedAny = false
                for (task in resumeQueue + readyQueue) {
                    if (!semaphore.tryAcquire()) break
                    if (isPausedOrStopped(projectId)) {
                        semaphore.release()
                        break
                    }

                    val taskToRun = if (task.status == TaskStatus.InProgress) {
                        task
                    } else {
                        val nextState = TaskStateMachine.requireTransition(
                            from = task.status,
                            to = TaskStatus.InProgress,
                            reworkCount = task.reworkCount,
                            maxReworkCount = reworkMax
                        )
                        val updated = task.copy(
                            status = nextState,
                            blockedReason = if (task.status == TaskStatus.Rework) task.blockedReason else null,
                            updatedAt = System.currentTimeMillis()
                        )
                        database.projectDao().upsertTask(updated)
                        updated
                    }

                    val startedAt = System.currentTimeMillis()
                    runningMutex.withLock { runningTaskIds.add(taskToRun.id) }
                    launchedAny = true

                    val workerJob = launch(ioDispatcher) {
                        try {
                            executeSingleTask(
                                project = proj,
                                task = taskToRun,
                                reworkMax = reworkMax,
                                healingMutex = healingMutex,
                                healingAttempts = healingAttempts,
                                failedRoutesByTask = failedRoutesByTask
                            )
                        } finally {
                            runningMutex.withLock {
                                runningTaskIds.remove(taskToRun.id)
                                runningWorkers.remove(taskToRun.id)
                            }
                            semaphore.release()
                            wakeSignal.trySend(Unit)
                        }
                    }
                    runningMutex.withLock {
                        if (taskToRun.id in runningTaskIds && workerJob.isActive) {
                            runningWorkers[taskToRun.id] = workerJob to startedAt
                        }
                    }
                }

                val activeCount = runningMutex.withLock { runningTaskIds.size }
                if (activeCount == 0 && !launchedAny) {
                    val recheckTasks = database.projectDao().getTasksForProject(projectId)
                    val recheckDeps = database.projectDao().getDependenciesForProject(projectId).groupBy { it.taskId }
                    val recheckStatus = recheckTasks.associate { it.id to it.status }
                    val stillActive = runningMutex.withLock { runningTaskIds.size }
                    val hasNewlyReady = recheckTasks.any {
                        (it.status == TaskStatus.InProgress) || isTaskRunnable(it, recheckDeps, recheckStatus, reworkMax)
                    }
                    if (stillActive == 0 && !hasNewlyReady) {
                        // No active workers and nothing runnable right now -> settled
                        break
                    }
                    continue
                }

                // Wait for worker completion or watchdog check interval before re-evaluating DAG
                kotlinx.coroutines.withTimeoutOrNull(pollIntervalMs) { wakeSignal.receive() }
            }
        }

        // Enforce No-Stall Invariant on settled EXECUTING projects
        finalizeSettledProjectIfNeeded(projectId)

        val finalProj = database.projectDao().getProject(projectId) ?: initialProject
        val finalTasks = database.projectDao().getTasksForProject(projectId)
        return SchedulerRunSummary(
            projectId = projectId,
            finalProjectStatus = finalProj.status,
            recoveredOrphanedTasks = recoveredCount,
            inReviewCount = finalTasks.count { it.status == TaskStatus.InReview },
            doneCount = finalTasks.count { it.status == TaskStatus.Done },
            blockedCount = finalTasks.count { it.status == TaskStatus.Blocked },
            pendingBacklogCount = finalTasks.count { it.status == TaskStatus.Backlog }
        )
    }

    private suspend fun finalizeSettledProjectIfNeeded(projectId: String) {
        val proj = database.projectDao().getProject(projectId) ?: return
        if (proj.status != ProjectStatus.EXECUTING) return
        val tasks = database.projectDao().getTasksForProject(projectId)
        if (tasks.isEmpty()) return

        if (tasks.all { it.status == TaskStatus.Done }) {
            finalDeliveryCoordinator?.checkAndRunFinalQa(projectId)
            return
        }

        val hasPendingWork = tasks.any {
            it.status == TaskStatus.InProgress ||
                it.status == TaskStatus.InReview ||
                it.status == TaskStatus.Rework
        }
        val blockedTasks = tasks.filter { it.status == TaskStatus.Blocked }
        if (!hasPendingWork && blockedTasks.isNotEmpty()) {
            val doneTasks = tasks.filter { it.status == TaskStatus.Done }
            val backlogTasks = tasks.filter { it.status == TaskStatus.Backlog }
            val reportMarkdown = buildString {
                appendLine("# Execution Failure Report — ${proj.title}")
                appendLine()
                appendLine("- **Project ID**: `${proj.id}`")
                appendLine("- **Completed Tasks**: ${doneTasks.size}/${tasks.size}")
                appendLine("- **Blocked Tasks**: ${blockedTasks.size}")
                appendLine("- **Unreached Downstream Tasks**: ${backlogTasks.size}")
                appendLine()
                appendLine("## Blocked Task Root Causes")
                blockedTasks.forEach { t ->
                    appendLine("- **${t.title}** (`${t.id}`): ${t.blockedReason ?: "Unknown failure"}")
                }
                if (backlogTasks.isNotEmpty()) {
                    appendLine()
                    appendLine("## Downstream Tasks Not Executed")
                    backlogTasks.forEach { t ->
                        appendLine("- **${t.title}** (`${t.id}`)")
                    }
                }
                if (doneTasks.isNotEmpty()) {
                    appendLine()
                    appendLine("## Partial Completed Outputs")
                    doneTasks.forEach { t ->
                        appendLine("- **${t.title}** (`${t.id}`): Done")
                    }
                }
            }.trim()

            workspaceManager?.writeFile(
                projectId = projectId,
                taskId = blockedTasks.first().id,
                relativePath = "FAILURE_REPORT.md",
                mime = "text/markdown",
                bytes = reportMarkdown.toByteArray(Charsets.UTF_8),
                createdBy = "scheduler",
                validateOutput = false
            )

            val failedStatus = ProjectStateMachine.requireTransition(proj.status, ProjectStatus.FAILED_WITH_REPORT)
            val now = System.currentTimeMillis()
            val summaryMsg = "Project '${proj.title}' stopped with ${blockedTasks.size} blocked task(s) " +
                "(${doneTasks.size}/${tasks.size} completed). Root cause: ${blockedTasks.first().blockedReason ?: "See Failure Report"}."
            database.withTransaction {
                database.projectDao().upsertProject(proj.copy(status = failedStatus))
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = projectId,
                        authorId = "scheduler",
                        content = "$summaryMsg Saved FAILURE_REPORT.md.",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "scheduler",
                        action = "PROJECT_FAILED_WITH_REPORT",
                        detail = summaryMsg,
                        createdAt = now
                    )
                )
            }
        }
    }

    private suspend fun executeSingleTask(
        project: ProjectEntity,
        task: TaskEntity,
        reworkMax: Int,
        healingMutex: Mutex,
        healingAttempts: MutableMap<String, Int>,
        failedRoutesByTask: MutableMap<String, MutableSet<ModelRoute>>
    ) {
        try {
            when (val outcome = agentTurnLoop.executeTask(project, task)) {
                is TurnOutcome.Success -> {
                    val latest = database.projectDao().getTask(task.id) ?: task
                    if (latest.status == TaskStatus.InProgress) {
                        val nextState = TaskStateMachine.requireTransition(TaskStatus.InProgress, TaskStatus.InReview)
                        database.projectDao().upsertTask(
                            latest.copy(
                                status = nextState,
                                resultJson = outcome.resultJson,
                                toolTraceJson = outcome.toolTraceJson,
                                blockedReason = null,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        taskReviewHook.onTaskEnteredReview(project.id, task.id)
                    }
                }
                is TurnOutcome.Failed -> {
                    val latest = database.projectDao().getTask(task.id) ?: task
                    if (latest.status == TaskStatus.InProgress || latest.status == TaskStatus.Rework) {
                        handleTaskFailureWithSelfHealing(
                            project = project,
                            task = latest,
                            reason = outcome.reason,
                            reworkMax = reworkMax,
                            healingMutex = healingMutex,
                            healingAttempts = healingAttempts,
                            failedRoutesByTask = failedRoutesByTask
                        )
                    }
                }
                is TurnOutcome.Paused -> {
                    if (outcome.forBudget) {
                        val latestProj = database.projectDao().getProject(project.id) ?: project
                        if (latestProj.status == ProjectStatus.EXECUTING) {
                            escalationManager.requestBudgetApprovalAndPause(latestProj, outcome.reason)
                        }
                    } else {
                        database.storageDao().insertAuditLog(
                            AuditLogEntity(
                                id = UUID.randomUUID().toString(),
                                actor = "scheduler",
                                action = "EXECUTION_PAUSED",
                                detail = "${project.title} (${task.title}): ${outcome.reason}",
                                createdAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            val latest = database.projectDao().getTask(task.id) ?: task
            if (latest.status == TaskStatus.InProgress || latest.status == TaskStatus.Rework) {
                handleTaskFailureWithSelfHealing(
                    project = project,
                    task = latest,
                    reason = ex.message ?: "Unexpected execution failure",
                    reworkMax = reworkMax,
                    healingMutex = healingMutex,
                    healingAttempts = healingAttempts,
                    failedRoutesByTask = failedRoutesByTask
                )
            }
        }
    }

    private suspend fun handleTaskFailureWithSelfHealing(
        project: ProjectEntity,
        task: TaskEntity,
        reason: String,
        reworkMax: Int,
        healingMutex: Mutex,
        healingAttempts: MutableMap<String, Int>,
        failedRoutesByTask: MutableMap<String, MutableSet<ModelRoute>>
    ) {
        val owner = task.ownerId?.let { database.organizationDao().getEmployee(it) }
        val router = providerRouter
        val currentRoute = if (router != null) {
            router.resolveRoutes(
                RoutingRequest(
                    employee = owner,
                    projectId = project.id,
                    taskId = task.id,
                    departmentId = owner?.departmentId
                )
            ).primary
        } else null

        if (currentRoute != null) {
            healingMutex.withLock {
                failedRoutesByTask.getOrPut(task.id) { mutableSetOf() }.add(currentRoute)
            }
        }

        // Check if failure is a hard external/governance blocker that should not loop
        val lower = reason.lowercase()
        val isScopeOrConfigBlocker = lower.contains("scope guard blocked") ||
            lower.contains("no enabled llm provider") ||
            lower.contains("assigned specialist")
        if (isScopeOrConfigBlocker) {
            escalationManager.escalateBlockedTask(project.id, task, reason)
            return
        }

        val isAuthFailure = lower.contains("401") ||
            lower.contains("403") ||
            lower.contains("invalid api key") ||
            lower.contains("unauthorized")
        if (isAuthFailure) {
            val alternateAuthRoute = findAlternateRoute(project, task, owner, healingMutex, failedRoutesByTask)
            if (alternateAuthRoute == null) {
                escalationManager.escalateBlockedTask(project.id, task, reason)
                return
            }
            // If an alternate healthy provider exists, skip tier 1 and jump straight to route failover
            healingMutex.withLock {
                if ((healingAttempts[task.id] ?: 0) < 1) {
                    healingAttempts[task.id] = 1
                }
            }
        }

        val currentAttempt = healingMutex.withLock {
            val next = (healingAttempts[task.id] ?: 0) + 1
            healingAttempts[task.id] = next
            next
        }
        val inProgressStatus = if (task.status == TaskStatus.Rework) {
            TaskStateMachine.requireTransition(TaskStatus.Rework, TaskStatus.InProgress, task.reworkCount, reworkMax)
        } else {
            TaskStatus.InProgress
        }

        // Tier 1: Corrective Retry with critique injected (attempt == 1)
        if (currentAttempt == 1) {
            val now = System.currentTimeMillis()
            val critique = "[Self-Healing Retry #1] Fix previous failure: $reason"
            database.withTransaction {
                database.projectDao().upsertTask(
                    task.copy(
                        status = inProgressStatus,
                        blockedReason = critique,
                        updatedAt = now
                    )
                )
                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = project.id,
                        authorId = "scheduler",
                        content = "Self-Healing Tier 1 (Corrective Retry) queued for '${task.title}': $reason",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "scheduler",
                        action = "TASK_SELF_HEAL_RETRY",
                        detail = "Task '${task.title}' (${task.id}) retrying with corrective feedback: $reason",
                        createdAt = now
                    )
                )
            }
            return
        }

        // Tier 2: Model / Route Failover OR Specialist Reassignment (attempt == 2)
        if (currentAttempt == 2) {
            val altRoute = findAlternateRoute(project, task, owner, healingMutex, failedRoutesByTask)
            if (altRoute != null && router != null) {
                val now = System.currentTimeMillis()
                router.setTaskRoute(task.id, altRoute.providerId, altRoute.modelId)
                database.withTransaction {
                    database.projectDao().upsertTask(
                        task.copy(
                            status = inProgressStatus,
                            blockedReason = "[Self-Healing Route Failover -> ${altRoute.modelId}] Previous failure: $reason",
                            updatedAt = now
                        )
                    )
                    database.collaborationDao().insertMessage(
                        MessageEntity(
                            id = UUID.randomUUID().toString(),
                            scope = MessageScope.OPS,
                            scopeId = project.id,
                            authorId = "scheduler",
                            content = "Self-Healing Tier 2 (Route Failover) switched '${task.title}' to ${altRoute.providerId}/${altRoute.modelId}.",
                            createdAt = now
                        )
                    )
                    database.storageDao().insertAuditLog(
                        AuditLogEntity(
                            id = UUID.randomUUID().toString(),
                            actor = "scheduler",
                            action = "TASK_SELF_HEAL_FAILOVER",
                            detail = "Failed over task '${task.title}' (${task.id}) to ${altRoute.providerId}/${altRoute.modelId} after: $reason",
                            createdAt = now
                        )
                    )
                }
                return
            }

            val altSpecialist = findAlternateSpecialist(task)
            if (altSpecialist != null) {
                val now = System.currentTimeMillis()
                splitTxMutex.withLock {
                    database.withTransaction {
                        database.projectDao().upsertTask(
                            task.copy(
                                ownerId = altSpecialist.id,
                                status = inProgressStatus,
                                blockedReason = "[Self-Healing Reassigned -> ${altSpecialist.name}] Previous failure: $reason",
                                updatedAt = now
                            )
                        )
                        val latestProj = database.projectDao().getProject(project.id)
                        val currentPlan = latestProj?.planJson?.let {
                            runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull()
                        }
                        if (latestProj != null && currentPlan != null) {
                            val updatedPlan = currentPlan.copy(
                                tasks = currentPlan.tasks.map { dto ->
                                    if (dto.id == task.id) dto.copy(ownerId = altSpecialist.id) else dto
                                }
                            )
                            database.projectDao().upsertProject(
                                latestProj.copy(planJson = json.encodeToString(updatedPlan))
                            )
                        }
                        database.collaborationDao().insertMessage(
                            MessageEntity(
                                id = UUID.randomUUID().toString(),
                                scope = MessageScope.OPS,
                                scopeId = project.id,
                                authorId = "scheduler",
                                content = "Self-Healing Tier 2 (Specialist Reassignment) moved '${task.title}' to ${altSpecialist.name} (${altSpecialist.title}).",
                                createdAt = now
                            )
                        )
                        database.storageDao().insertAuditLog(
                            AuditLogEntity(
                                id = UUID.randomUUID().toString(),
                                actor = "scheduler",
                                action = "TASK_SELF_HEAL_REASSIGNED",
                                detail = "Reassigned '${task.title}' (${task.id}) to ${altSpecialist.id} after: $reason",
                                createdAt = now
                            )
                        )
                    }
                }
                return
            }
        }

        // Tier 3: Dynamic DAG Split into 2 focused sequential sub-tasks (attempt >= 3), or escalate subtasks
        if (!task.id.contains("_sub_")) {
            splitTaskDynamically(project, task, reason, inProgressStatus)
            return
        }
        escalationManager.escalateBlockedTask(project.id, task, reason)
    }

    private suspend fun findAlternateRoute(
        project: ProjectEntity,
        task: TaskEntity,
        owner: com.example.data.room.entity.EmployeeEntity?,
        healingMutex: Mutex,
        failedRoutesByTask: MutableMap<String, MutableSet<ModelRoute>>
    ): ModelRoute? {
        val router = providerRouter ?: return null
        val failedSet = healingMutex.withLock { failedRoutesByTask[task.id]?.toSet().orEmpty() }
        val ranked = router.rankCandidates(
            RoutingRequest(
                employee = owner,
                projectId = project.id,
                taskId = task.id,
                departmentId = owner?.departmentId
            )
        )
        return ranked.firstOrNull { it.route !in failedSet }?.route
    }

    private suspend fun findAlternateSpecialist(task: TaskEntity): com.example.data.room.entity.EmployeeEntity? {
        val allActive = database.organizationDao().getAllEmployees()
            .filter { it.status == EmployeeStatus.ACTIVE }
        val currentOwner = task.ownerId?.let { id -> allActive.firstOrNull { it.id == id } }
        return allActive.firstOrNull {
            it.id != task.ownerId &&
                it.id != task.reviewerId &&
                it.departmentId == currentOwner?.departmentId &&
                it.id != "emp_ceo"
        } ?: allActive.firstOrNull {
            it.id != task.ownerId &&
                it.id != task.reviewerId &&
                it.id != "emp_ceo" &&
                it.id != "emp_cqo"
        }
    }

    private suspend fun splitTaskDynamically(
        project: ProjectEntity,
        parentTask: TaskEntity,
        failureReason: String,
        inProgressStatus: TaskStatus
    ) {
        val now = System.currentTimeMillis()
        val sub1Id = "${parentTask.id}_sub_1"
        val sub2Id = "${parentTask.id}_sub_2"
        val ownerId = parentTask.ownerId ?: "emp_swe"
        val reviewerId = parentTask.reviewerId ?: "emp_cqo"

        val sub1 = TaskEntity(
            id = sub1Id,
            projectId = project.id,
            title = "${parentTask.title} (Part 1: Prep & Research)",
            description = "Gather verified inputs, sources, and structured outline for '${parentTask.title}'. " +
                "Avoid previous failure ($failureReason). Original scope: ${parentTask.description}",
            ownerId = ownerId,
            reviewerId = reviewerId,
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Produce verified inputs/outline for Part 2 of '${parentTask.title}'.",
            status = TaskStatus.Backlog,
            createdAt = now,
            updatedAt = now
        )
        val sub2 = TaskEntity(
            id = sub2Id,
            projectId = project.id,
            title = "${parentTask.title} (Part 2: Synthesis & Delivery)",
            description = "Using Part 1 outputs, complete all deliverables and satisfy acceptance criteria for '${parentTask.title}'. " +
                "Original scope: ${parentTask.description}",
            ownerId = ownerId,
            reviewerId = reviewerId,
            riskLevel = parentTask.riskLevel,
            acceptanceCriteria = parentTask.acceptanceCriteria,
            status = TaskStatus.Backlog,
            createdAt = now + 1,
            updatedAt = now + 1
        )

        val splitPayload = TaskResultPayload(
            summary = "Self-healing dynamically split '${parentTask.title}' into $sub1Id and $sub2Id.",
            rawOutput = "Split triggered by failure: $failureReason",
            modelUsed = "scheduler_self_heal",
            usedFallback = false,
            stepsTaken = 0,
            totalInTokens = 0,
            totalOutTokens = 0,
            totalCostUsd = 0.0
        )

        val reviewState = TaskStateMachine.requireTransition(inProgressStatus, TaskStatus.InReview)
        val doneState = TaskStateMachine.requireTransition(reviewState, TaskStatus.Done)

        splitTxMutex.withLock {
            database.withTransaction {
                val latestProj = database.projectDao().getProject(project.id) ?: project
                val allDeps = database.projectDao().getDependenciesForProject(project.id)
                val parentPreds = allDeps.filter { it.taskId == parentTask.id }
                val downstream = allDeps.filter { it.dependsOnTaskId == parentTask.id }

                database.projectDao().upsertTask(
                    parentTask.copy(
                        status = doneState,
                        resultJson = json.encodeToString(splitPayload),
                        blockedReason = null,
                        updatedAt = now
                    )
                )
                database.projectDao().upsertTasks(listOf(sub1, sub2))

                // Rewire dependencies: parent preds -> sub1, sub1 -> sub2, sub2 -> downstream
                val newDeps = buildList {
                    parentPreds.forEach { d -> add(TaskDependencyEntity(taskId = sub1Id, dependsOnTaskId = d.dependsOnTaskId)) }
                    add(TaskDependencyEntity(taskId = sub2Id, dependsOnTaskId = sub1Id))
                    downstream.forEach { d -> add(TaskDependencyEntity(taskId = d.taskId, dependsOnTaskId = sub2Id)) }
                }
                database.projectDao().deleteDependenciesForProject(project.id)
                val preserved = allDeps.filter { it.dependsOnTaskId != parentTask.id }
                val mergedDeps = (preserved + newDeps).distinctBy { "${it.taskId}->${it.dependsOnTaskId}" }
                if (mergedDeps.isNotEmpty()) {
                    database.projectDao().insertDependencies(mergedDeps)
                }

                // Keep planJson aligned so Scope Guard authorizes sub1 & sub2
                val existingPlan = latestProj.planJson?.let {
                    runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull()
                }
                val parentDto = existingPlan?.tasks?.firstOrNull { it.id == parentTask.id }
                val deptId = parentDto?.departmentId ?: "dept_tech"
                val subDto1 = PlannedTaskDto(
                    id = sub1Id,
                    title = sub1.title,
                    description = sub1.description,
                    departmentId = deptId,
                    ownerId = ownerId,
                    reviewerId = reviewerId,
                    riskLevel = RiskLevel.LOW,
                    acceptanceCriteria = sub1.acceptanceCriteria,
                    dependsOnIds = parentPreds.map { it.dependsOnTaskId }
                )
                val subDto2 = PlannedTaskDto(
                    id = sub2Id,
                    title = sub2.title,
                    description = sub2.description,
                    departmentId = deptId,
                    ownerId = ownerId,
                    reviewerId = reviewerId,
                    riskLevel = sub2.riskLevel,
                    acceptanceCriteria = sub2.acceptanceCriteria,
                    dependsOnIds = listOf(sub1Id)
                )
                val updatedTasks = (existingPlan?.tasks.orEmpty().map { dto ->
                    if (parentTask.id in dto.dependsOnIds) {
                        dto.copy(dependsOnIds = dto.dependsOnIds.map { if (it == parentTask.id) sub2Id else it })
                    } else dto
                }) + listOf(subDto1, subDto2)
                val updatedPlan = (
                    existingPlan ?: ProjectPlanDto(
                        tasks = emptyList(),
                        totalEstimatedCostUsd = 0.0,
                        summary = "Self-healed execution plan"
                    )
                    ).copy(tasks = updatedTasks)
                database.projectDao().upsertProject(latestProj.copy(planJson = json.encodeToString(updatedPlan)))

                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.OPS,
                        scopeId = project.id,
                        authorId = "scheduler",
                        content = "Self-Healing Tier 3 (DAG Split) broke '${parentTask.title}' into 2 sub-tasks ($sub1Id -> $sub2Id).",
                        createdAt = now
                    )
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "scheduler",
                        action = "TASK_SELF_HEAL_SPLIT",
                        detail = "Split '${parentTask.title}' (${parentTask.id}) into $sub1Id & $sub2Id after: $failureReason",
                        createdAt = now
                    )
                )
            }
        }
    }

    private fun isTaskRunnable(
        task: TaskEntity,
        depsByTask: Map<String, List<TaskDependencyEntity>>,
        statusById: Map<String, TaskStatus>,
        reworkMax: Int = RiskBasedReviewEngine.DEFAULT_REWORK_MAX
    ): Boolean = when (task.status) {
        TaskStatus.Backlog -> {
            val preds = depsByTask[task.id].orEmpty()
            preds.all { dep -> statusById[dep.dependsOnTaskId] == TaskStatus.Done }
        }
        TaskStatus.Rework -> task.reworkCount < reworkMax
        else -> false
    }

    private suspend fun isPausedOrStopped(projectId: String): Boolean {
        val companyPaused = database.storageDao().getSetting(AgentTurnLoop.KEY_COMPANY_PAUSED) == "true"
        if (companyPaused) return true
        val projPaused = database.storageDao().getSetting("${AgentTurnLoop.KEY_PROJECT_PAUSED_PREFIX}$projectId") == "true"
        if (projPaused) return true
        val status = database.projectDao().getProject(projectId)?.status ?: return true
        return status != ProjectStatus.EXECUTING
    }

    suspend fun pauseProject(projectId: String) {
        val proj = database.projectDao().getProject(projectId) ?: return
        if (proj.status == ProjectStatus.EXECUTING) {
            val next = ProjectStateMachine.requireTransition(proj.status, ProjectStatus.PAUSED)
            database.projectDao().upsertProject(proj.copy(status = next))
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PROJECT_PAUSED",
                    detail = "Paused execution of ${proj.title}",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun resumeProject(projectId: String) {
        val proj = database.projectDao().getProject(projectId) ?: return
        if (proj.status == ProjectStatus.PAUSED) {
            val next = ProjectStateMachine.requireTransition(proj.status, ProjectStatus.EXECUTING)
            database.projectDao().upsertProject(proj.copy(status = next))
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PROJECT_RESUMED",
                    detail = "Resumed execution of ${proj.title}",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun stopProject(projectId: String) {
        val proj = database.projectDao().getProject(projectId) ?: return
        if (!ProjectStateMachine.isTerminal(proj.status)) {
            val next = ProjectStateMachine.requireTransition(proj.status, ProjectStatus.STOPPED)
            database.projectDao().upsertProject(proj.copy(status = next))
            cancelProjectExecutionJob(projectId)
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "PROJECT_STOPPED",
                    detail = "Stopped project ${proj.title}",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }
}
