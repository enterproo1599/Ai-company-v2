// Ported/adapted from NousResearch/hermes-agent cron/scheduler.py, cron/jobs.py,
// and cron/scheduler_delivery.py (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.service

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.bridge.TelegramGatewayClient
import com.example.data.bridge.TermuxBridgeClient
import com.example.data.room.AppDatabase
import com.example.data.room.entity.AutomationEntity
import com.example.data.room.entity.AutomationRunEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.tools.HermesToolExtension
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.TaskResultPayload
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.engine.TurnOutcome
import com.example.domain.models.ProjectStatus
import com.example.domain.models.RiskLevel
import com.example.domain.models.RoleToolCatalog
import com.example.domain.models.TaskStatus
import com.example.domain.repository.OrganizationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Room + WorkManager persistent automation scheduler surviving process death and device reboot.
 * Executes prompts through the unified AgentTurnLoop and delivers outputs via Notification,
 * Workspace File Export, Telegram paired chat, or Termux/Hermes bridge.
 */
class AutomationScheduler(
    private val context: Context,
    private val database: AppDatabase,
    private val organizationRepository: OrganizationRepository,
    private val agentTurnLoop: AgentTurnLoop,
    private val workspaceManager: WorkspaceManager,
    private val notificationHelper: NotificationHelper,
    private val operationRecorder: OperationEventRecorder? = null,
    private val telegramGatewayClient: TelegramGatewayClient? = null,
    private val termuxBridgeClient: TermuxBridgeClient? = null
) : HermesToolExtension {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        const val KEY_AUTOMATION_ID = "automation_id"
        const val SYSTEM_PROJECT_ID = "proj_hermes_automations"
        const val KEY_AUTOMATIONS_ENABLED = "hermes_automations_enabled"
    }

    fun observeAutomations(): Flow<List<AutomationEntity>> =
        database.hermesDao().observeAutomations()

    fun observeAutomationRuns(limit: Int = 100): Flow<List<AutomationRunEntity>> =
        database.hermesDao().observeAutomationRuns(limit)

    suspend fun createAutomation(
        title: String,
        prompt: String,
        scheduleKind: String = "PERIODIC_HOURS",
        intervalHours: Int = 24,
        deliveryTarget: String = "NOTIFICATION",
        targetEmployeeId: String? = "emp_coo",
        budgetCapUsd: Double = 2.0
    ): Result<AutomationEntity> = runCatching {
        require(title.isNotBlank()) { "Automation title is required." }
        require(prompt.isNotBlank()) { "Automation prompt is required." }
        val now = System.currentTimeMillis()
        val safeInterval = intervalHours.coerceIn(1, 720)
        val entity = AutomationEntity(
            id = "auto_${UUID.randomUUID().toString().take(8)}",
            title = title.trim().take(120),
            prompt = prompt.trim(),
            scheduleKind = scheduleKind.uppercase(),
            intervalHours = safeInterval,
            deliveryTarget = deliveryTarget.uppercase(),
            targetEmployeeId = targetEmployeeId?.takeIf { it.isNotBlank() } ?: "emp_coo",
            budgetCapUsd = budgetCapUsd.coerceIn(0.1, 20.0),
            enabled = true,
            lastRunAt = null,
            nextRunAt = now + safeInterval * 3_600_000L,
            lastStatus = "SCHEDULED",
            createdAt = now
        )
        database.hermesDao().upsertAutomation(entity)
        scheduleWorkManager(entity)
        operationRecorder?.recordInstant(
            category = "AUTOMATION",
            title = "Scheduled automation: ${entity.title}",
            detail = "Every ${entity.intervalHours}h -> delivery=${entity.deliveryTarget}",
            status = "SUCCESS"
        )
        entity
    }

    suspend fun toggleAutomation(id: String, enabled: Boolean) {
        val current = database.hermesDao().getAutomation(id) ?: return
        val updated = current.copy(
            enabled = enabled,
            lastStatus = if (enabled) "SCHEDULED" else "PAUSED"
        )
        database.hermesDao().upsertAutomation(updated)
        if (enabled) {
            scheduleWorkManager(updated)
        } else {
            cancelWorkManager(id)
        }
    }

    suspend fun deleteAutomation(id: String) {
        cancelWorkManager(id)
        database.hermesDao().deleteAutomation(id)
    }

    suspend fun runNow(id: String) {
        val auto = database.hermesDao().getAutomation(id) ?: return
        val req = OneTimeWorkRequestBuilder<AutomationWorker>()
            .setInputData(Data.Builder().putString(KEY_AUTOMATION_ID, auto.id).build())
            .addTag("hermes_auto_${auto.id}")
            .build()
        runCatching {
            WorkManager.getInstance(context)
                .enqueueUniqueWork("hermes_auto_now_${auto.id}", ExistingWorkPolicy.REPLACE, req)
        }
    }

    suspend fun rescheduleAllEnabled(): Int {
        if (database.storageDao().getSetting(KEY_AUTOMATIONS_ENABLED) == "false") return 0
        val enabled = database.hermesDao().getEnabledAutomations()
        enabled.forEach { scheduleWorkManager(it) }
        return enabled.size
    }

    fun scheduleWorkManager(automation: AutomationEntity) {
        if (!automation.enabled) return
        val input = Data.Builder().putString(KEY_AUTOMATION_ID, automation.id).build()
        runCatching {
            val wm = WorkManager.getInstance(context)
            if (automation.scheduleKind == "ONE_SHOT") {
                val req = OneTimeWorkRequestBuilder<AutomationWorker>()
                    .setInputData(input)
                    .setInitialDelay(automation.intervalHours.toLong().coerceAtLeast(1L), TimeUnit.HOURS)
                    .addTag("hermes_auto_${automation.id}")
                    .build()
                wm.enqueueUniqueWork("hermes_auto_${automation.id}", ExistingWorkPolicy.REPLACE, req)
            } else {
                val hours = if (automation.scheduleKind == "DAILY") 24L else automation.intervalHours.toLong().coerceAtLeast(1L)
                val req = PeriodicWorkRequestBuilder<AutomationWorker>(hours, TimeUnit.HOURS)
                    .setInputData(input)
                    .addTag("hermes_auto_${automation.id}")
                    .build()
                wm.enqueueUniquePeriodicWork(
                    "hermes_auto_${automation.id}",
                    ExistingPeriodicWorkPolicy.UPDATE,
                    req
                )
            }
        }
    }

    private fun cancelWorkManager(id: String) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork("hermes_auto_$id")
            wm.cancelUniqueWork("hermes_auto_now_$id")
        }
    }

    suspend fun executeAutomation(automationId: String): Boolean {
        val auto = database.hermesDao().getAutomation(automationId) ?: return false
        if (!auto.enabled) return true

        organizationRepository.ensureSeeded()
        val project = ensureAutomationSystemProject(auto.budgetCapUsd)
        val ownerId = auto.targetEmployeeId?.takeIf {
            organizationRepository.getEmployee(it) != null
        } ?: "emp_coo"

        val now = System.currentTimeMillis()
        val runId = "run_${UUID.randomUUID().toString().take(8)}"
        database.hermesDao().upsertAutomationRun(
            AutomationRunEntity(
                id = runId,
                automationId = auto.id,
                status = "RUNNING",
                summary = "Executing scheduled prompt...",
                deliveryStatus = "PENDING",
                startedAt = now
            )
        )
        val opId = operationRecorder?.startOperation(
            category = "AUTOMATION",
            projectId = project.id,
            employeeId = ownerId,
            title = "Automation: ${auto.title}",
            detail = auto.prompt.take(300)
        )

        val taskId = "${auto.id}_${now}"
        val task = TaskEntity(
            id = taskId,
            projectId = project.id,
            title = auto.title,
            description = auto.prompt,
            ownerId = ownerId,
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Execute scheduled prompt accurately and deliver concise verified output.",
            status = TaskStatus.InProgress,
            createdAt = now,
            updatedAt = now
        )
        database.projectDao().upsertTask(task)

        val outcome = runCatching { agentTurnLoop.executeTask(project, task) }
            .getOrElse { TurnOutcome.Failed(it.message ?: "Automation crashed") }

        val finished = System.currentTimeMillis()
        return when (outcome) {
            is TurnOutcome.Success -> {
                val parsed = runCatching { json.decodeFromString<TaskResultPayload>(outcome.resultJson) }.getOrNull()
                val text = parsed?.rawOutput ?: outcome.resultJson
                val cost = parsed?.totalCostUsd ?: 0.0
                val deliveryStatus = deliverResult(auto, project.id, taskId, ownerId, text)

                database.hermesDao().upsertAutomationRun(
                    AutomationRunEntity(
                        id = runId,
                        automationId = auto.id,
                        status = "SUCCESS",
                        summary = (parsed?.summary ?: text).take(500),
                        deliveryStatus = deliveryStatus,
                        costUsd = cost,
                        startedAt = now,
                        finishedAt = finished
                    )
                )
                database.hermesDao().upsertAutomation(
                    auto.copy(
                        enabled = if (auto.scheduleKind == "ONE_SHOT") false else auto.enabled,
                        lastRunAt = finished,
                        nextRunAt = finished + auto.intervalHours * 3_600_000L,
                        lastStatus = "SUCCESS",
                        lastResultPreview = text.take(240)
                    )
                )
                if (opId != null) {
                    operationRecorder?.finishOperation(
                        id = opId,
                        category = "AUTOMATION",
                        projectId = project.id,
                        taskId = taskId,
                        employeeId = ownerId,
                        title = "Automation completed: ${auto.title}",
                        detail = "Delivery=$deliveryStatus — ${text.take(260)}",
                        status = "SUCCESS",
                        durationMs = finished - now
                    )
                }
                true
            }
            is TurnOutcome.Failed -> {
                database.hermesDao().upsertAutomationRun(
                    AutomationRunEntity(
                        id = runId,
                        automationId = auto.id,
                        status = "FAILED",
                        summary = outcome.reason.take(500),
                        deliveryStatus = "NONE",
                        startedAt = now,
                        finishedAt = finished
                    )
                )
                database.hermesDao().upsertAutomation(
                    auto.copy(
                        lastRunAt = finished,
                        lastStatus = "FAILED",
                        lastResultPreview = outcome.reason.take(240)
                    )
                )
                if (opId != null) {
                    operationRecorder?.finishOperation(
                        id = opId,
                        category = "AUTOMATION",
                        projectId = project.id,
                        taskId = taskId,
                        employeeId = ownerId,
                        title = "Automation failed: ${auto.title}",
                        detail = outcome.reason,
                        status = "FAILED",
                        durationMs = finished - now
                    )
                }
                false
            }
            is TurnOutcome.Paused -> {
                database.hermesDao().upsertAutomationRun(
                    AutomationRunEntity(
                        id = runId,
                        automationId = auto.id,
                        status = "FAILED",
                        summary = outcome.reason.take(500),
                        deliveryStatus = "PAUSED",
                        startedAt = now,
                        finishedAt = finished
                    )
                )
                if (opId != null) {
                    operationRecorder?.finishOperation(
                        id = opId,
                        category = "AUTOMATION",
                        projectId = project.id,
                        taskId = taskId,
                        employeeId = ownerId,
                        title = "Automation paused: ${auto.title}",
                        detail = outcome.reason,
                        status = "WARNING",
                        durationMs = finished - now
                    )
                }
                true
            }
        }
    }

    private suspend fun deliverResult(
        auto: AutomationEntity,
        projectId: String,
        taskId: String,
        ownerId: String,
        content: String
    ): String {
        val target = auto.deliveryTarget.uppercase()
        val exportPath = "automations/${auto.id}_${System.currentTimeMillis()}.md"
        workspaceManager.writeFile(
            projectId = projectId,
            taskId = taskId,
            relativePath = exportPath,
            mime = "text/markdown",
            bytes = "# ${auto.title}\n\n$content".toByteArray(StandardCharsets.UTF_8),
            createdBy = ownerId
        )

        return when (target) {
            "IN_APP" -> {
                operationRecorder?.recordInstant(
                    category = "AUTOMATION",
                    title = "In-app report: ${auto.title}",
                    detail = content.take(300),
                    status = "SUCCESS"
                )
                "IN_APP + FILE:$exportPath"
            }
            "TELEGRAM" -> {
                val res = telegramGatewayClient?.broadcastToPaired("*${auto.title}*\n\n$content")
                if (res?.isSuccess == true) {
                    "TELEGRAM (${res.getOrThrow()} chat(s)) + FILE:$exportPath"
                } else {
                    notificationHelper.notifyProjectCompleted(projectId, auto.title, content.take(300))
                    "NOTIFICATION_FALLBACK (Telegram failed: ${res?.exceptionOrNull()?.message ?: "unconfigured"})"
                }
            }
            "BRIDGE" -> {
                val res = termuxBridgeClient?.sendBridgePrompt("Automation report '${auto.title}':\n${content.take(1500)}")
                if (res?.isSuccess == true) {
                    "BRIDGE + FILE:$exportPath"
                } else {
                    notificationHelper.notifyProjectCompleted(projectId, auto.title, content.take(300))
                    "NOTIFICATION_FALLBACK (Bridge: ${res?.exceptionOrNull()?.message ?: "unavailable"})"
                }
            }
            "FILE" -> "FILE:$exportPath"
            else -> {
                notificationHelper.notifyProjectCompleted(projectId, "Automation: ${auto.title}", content.take(300))
                "NOTIFICATION + FILE:$exportPath"
            }
        }
    }

    private suspend fun ensureAutomationSystemProject(budgetCapUsd: Double): ProjectEntity {
        val existing = database.projectDao().getProject(SYSTEM_PROJECT_ID)
        if (existing != null) return existing
        val proj = ProjectEntity(
            id = SYSTEM_PROJECT_ID,
            title = "Scheduled Automations",
            request = "Background scheduled tasks managed by Hermes AutomationScheduler",
            status = ProjectStatus.EXECUTING,
            language = "en",
            briefJson = null,
            planJson = null,
            planLocked = false,
            budgetCapUsd = budgetCapUsd.coerceAtLeast(10.0),
            spentUsd = 0.0,
            createdAt = System.currentTimeMillis()
        )
        database.projectDao().upsertProject(proj)
        return proj
    }

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        if (toolName != RoleToolCatalog.CRON_MANAGE) return null
        val action = args.str("action").lowercase().ifBlank { "list" }
        return when (action) {
            "list" -> {
                val list = database.hermesDao().getEnabledAutomations()
                val text = if (list.isEmpty()) "No active automations configured." else list.joinToString("\n") {
                    "- ${it.id}: ${it.title} (every ${it.intervalHours}h -> ${it.deliveryTarget}, last=${it.lastStatus})"
                }
                ToolExecutionOutcome("cron://list", text, true)
            }
            "create" -> {
                val title = args.str("title").ifBlank { "Scheduled Report" }
                val prompt = args.str("prompt")
                val hours = args["interval_hours"]?.jsonPrimitive?.intOrNull ?: 24
                val delivery = args.str("delivery_target").ifBlank { "NOTIFICATION" }
                val res = createAutomation(title, prompt, "PERIODIC_HOURS", hours, delivery, employee.id)
                if (res.isSuccess) {
                    val created = res.getOrThrow()
                    ToolExecutionOutcome("cron://${created.id}", "Scheduled '${created.title}' (${created.id}) every ${created.intervalHours}h -> ${created.deliveryTarget}.", true)
                } else {
                    ToolExecutionOutcome("cron", "Failed: ${res.exceptionOrNull()?.message}", false)
                }
            }
            "toggle" -> {
                val id = args.str("id")
                val cur = database.hermesDao().getAutomation(id)
                    ?: return ToolExecutionOutcome("cron://$id", "Automation '$id' not found.", false)
                toggleAutomation(id, !cur.enabled)
                ToolExecutionOutcome("cron://$id", "Automation '$id' enabled=${!cur.enabled}.", true)
            }
            else -> ToolExecutionOutcome("cron", "Unknown cron.manage action '$action'.", false)
        }
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content?.trim().orEmpty()
}
