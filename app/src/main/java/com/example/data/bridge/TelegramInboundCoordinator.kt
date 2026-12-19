package com.example.data.bridge

import com.example.data.room.AppDatabase
import com.example.domain.engine.AgentEvent
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.HookEngine
import com.example.domain.engine.RunMode
import com.example.domain.engine.RunSpec
import com.example.domain.engine.RunSteeringController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates inbound Telegram commands, inline approval callbacks, per-chat active-run
 * rate-limiting (1 active run per chat), and final answer/file delivery back to Telegram.
 */
class TelegramInboundCoordinator(
    private val database: AppDatabase,
    private val telegramClient: TelegramGatewayClient,
    private val agentRuntime: AgentRuntime,
    private val steeringController: RunSteeringController,
    private val hookEngine: HookEngine,
    private val workspaceRoot: File? = null,
    private val defaultEmployeeId: String = "emp_ceo"
) {
    private val activeRunIdByChat = ConcurrentHashMap<String, String>()
    private val activeJobByChat = ConcurrentHashMap<String, Job>()
    private val pendingApprovalsById = ConcurrentHashMap<String, PendingTelegramApproval>()

    data class PendingTelegramApproval(
        val id: String,
        val chatId: String,
        val runId: String,
        val checkpointId: String,
        val employeeId: String,
        val callSignature: String,
        val toolName: String
    )

    suspend fun handleBatchOnce(
        scope: CoroutineScope,
        apiBase: String = TelegramGatewayClient.DEFAULT_API_BASE,
        timeoutSeconds: Int = TelegramGatewayClient.DEFAULT_LONG_POLL_TIMEOUT_S
    ): Result<TelegramPollBatch> {
        val result = telegramClient.pollUpdates(apiBase = apiBase, timeoutSeconds = timeoutSeconds)
        val batch = result.getOrNull() ?: return result

        for (callback in batch.callbacks) {
            handleApprovalCallback(scope, callback, apiBase)
        }
        for (message in batch.messages) {
            handleIncomingMessage(scope, message, apiBase)
        }
        return result
    }

    fun registerPendingApprovalForTest(pending: PendingTelegramApproval) {
        pendingApprovalsById[pending.id] = pending
    }

    suspend fun handleApprovalCallback(
        scope: CoroutineScope,
        callback: TelegramApprovalCallback,
        apiBase: String = TelegramGatewayClient.DEFAULT_API_BASE
    ) {
        val pending = pendingApprovalsById.remove(callback.targetId)
        if (pending == null || pending.chatId != callback.chatId) {
            telegramClient.answerCallbackQuery(
                callback.callbackQueryId,
                "Approval request expired or not found.",
                apiBase
            )
            return
        }
        if (callback.approved) {
            hookEngine.approveForRun(pending.runId, pending.callSignature)
            telegramClient.answerCallbackQuery(callback.callbackQueryId, "Approved: ${pending.toolName}", apiBase)
            telegramClient.sendMessage(callback.chatId, "Approved '${pending.toolName}'. Resuming run.", apiBase)
            val cp = database.agentV5Dao().getCheckpoint(pending.checkpointId)
            val emp = cp?.let { database.organizationDao().getEmployee(it.employeeId) }
                ?: database.organizationDao().getEmployee(pending.employeeId)
            if (cp != null && emp != null && !activeRunIdByChat.containsKey(callback.chatId)) {
                val resumeSpec = RunSpec(
                    runId = cp.id,
                    employee = emp,
                    goal = cp.goal,
                    mode = RunMode.SOLO,
                    resumeCheckpointId = cp.id,
                    approvedCallSignatures = setOf(pending.callSignature),
                    isBackgroundRun = true
                )
                executeRun(scope, callback.chatId, resumeSpec, apiBase)
            }
        } else {
            hookEngine.recordUserDenial(
                runId = pending.runId,
                projectId = null,
                taskId = null,
                employeeId = pending.employeeId,
                toolName = pending.toolName,
                reason = "Denied via Telegram inline button by @${callback.senderName}"
            )
            telegramClient.answerCallbackQuery(callback.callbackQueryId, "Denied: ${pending.toolName}", apiBase)
            telegramClient.sendMessage(callback.chatId, "Denied '${pending.toolName}'.", apiBase)
        }
    }

    suspend fun handleIncomingMessage(
        scope: CoroutineScope,
        message: TelegramIncomingMessage,
        apiBase: String = TelegramGatewayClient.DEFAULT_API_BASE
    ) {
        val trimmed = message.text.trim()
        when {
            trimmed.equals("/status", ignoreCase = true) -> {
                val activeRun = activeRunIdByChat[message.chatId]
                val msg = if (activeRun != null) {
                    "Active Solo run: $activeRun\nPending approvals: ${pendingApprovalsById.values.count { it.chatId == message.chatId }}"
                } else {
                    val lastOffset = telegramClient.getPersistedOffset()
                    "Idle — no active run for this chat. Last offset: $lastOffset"
                }
                telegramClient.sendMessage(message.chatId, msg, apiBase)
            }
            trimmed.equals("/stop", ignoreCase = true) -> {
                val runId = activeRunIdByChat[message.chatId]
                if (runId != null) {
                    steeringController.requestStop(runId)
                    activeJobByChat.remove(message.chatId)?.cancel()
                    activeRunIdByChat.remove(message.chatId)
                    telegramClient.sendMessage(message.chatId, "Stopped run $runId.", apiBase)
                } else {
                    telegramClient.sendMessage(message.chatId, "No active run to stop.", apiBase)
                }
            }
            trimmed.equals("/projects", ignoreCase = true) -> {
                val projects = database.projectDao().observeProjects().firstOrNull().orEmpty()
                val reply = if (projects.isEmpty()) {
                    "No projects found."
                } else {
                    buildString {
                        appendLine("Projects (${projects.size}):")
                        projects.take(20).forEach { p ->
                            appendLine("- ${p.title} [${p.status}]")
                        }
                    }.trim()
                }
                telegramClient.sendMessage(message.chatId, reply, apiBase)
            }
            else -> launchSoloRun(scope, message, apiBase)
        }
    }

    private suspend fun launchSoloRun(
        scope: CoroutineScope,
        message: TelegramIncomingMessage,
        apiBase: String
    ) {
        if (activeRunIdByChat.containsKey(message.chatId)) {
            telegramClient.sendMessage(
                message.chatId,
                "Rate limit: 1 active run per chat. Send /stop before starting a new task.",
                apiBase
            )
            return
        }
        val emp = database.organizationDao().getEmployee(defaultEmployeeId)
            ?: database.organizationDao().observeEmployees().firstOrNull()?.firstOrNull()
        if (emp == null) {
            telegramClient.sendMessage(message.chatId, "No employee configured in AI Company.", apiBase)
            return
        }
        val runId = "tg_${UUID.randomUUID().toString().take(8)}"
        val spec = RunSpec(
            runId = runId,
            employee = emp,
            goal = message.text.trim(),
            mode = RunMode.SOLO,
            isBackgroundRun = true
        )
        telegramClient.sendMessage(message.chatId, "Started Solo run ($runId)...", apiBase)
        executeRun(scope, message.chatId, spec, apiBase)
    }

    private fun executeRun(
        scope: CoroutineScope,
        chatId: String,
        spec: RunSpec,
        apiBase: String
    ) {
        activeRunIdByChat[chatId] = spec.runId
        val job = scope.launch {
            val answerBuf = StringBuilder()
            val generatedFiles = mutableListOf<File>()
            try {
                agentRuntime.run(spec).collect { event ->
                    when (event) {
                        is AgentEvent.TextDelta -> answerBuf.append(event.text)
                        is AgentEvent.ToolFinished -> {
                            val candidate = event.outputPreview.trim()
                            val root = workspaceRoot
                            if (root != null && event.success &&
                                (candidate.endsWith(".pdf") || candidate.endsWith(".md") || candidate.endsWith(".txt"))
                            ) {
                                val f = File(root, candidate)
                                if (f.exists() && f.isFile && f.canonicalPath.startsWith(root.canonicalPath)) {
                                    generatedFiles.add(f)
                                }
                            }
                        }
                        is AgentEvent.NeedsApproval -> {
                            val approvalId = UUID.randomUUID().toString().take(8)
                            pendingApprovalsById[approvalId] = PendingTelegramApproval(
                                id = approvalId,
                                chatId = chatId,
                                runId = event.runId,
                                checkpointId = event.checkpointId,
                                employeeId = spec.employee.id,
                                callSignature = event.callSignature,
                                toolName = event.tool
                            )
                            telegramClient.sendApprovalPrompt(
                                chatId = chatId,
                                approvalId = approvalId,
                                toolName = event.tool,
                                reason = event.reason,
                                preview = event.preview,
                                apiBase = apiBase
                            )
                        }
                        is AgentEvent.Completed -> {
                            val finalText = event.finalAnswer.ifBlank { answerBuf.toString() }
                                .ifBlank { event.summary.ifBlank { "Run completed." } }
                            telegramClient.sendMessage(chatId, finalText, apiBase)
                            generatedFiles.distinctBy { it.canonicalPath }.take(5).forEach { file ->
                                telegramClient.sendDocument(chatId, file, file.name, apiBase)
                            }
                        }
                        is AgentEvent.Paused -> {
                            telegramClient.sendMessage(
                                chatId,
                                "Run paused: ${event.reason}",
                                apiBase
                            )
                        }
                        is AgentEvent.Failed -> {
                            telegramClient.sendMessage(chatId, "Run failed: ${event.reason}", apiBase)
                        }
                        else -> Unit
                    }
                }
            } catch (_: CancellationException) {
                // Stopped via /stop
            } catch (ex: Exception) {
                telegramClient.sendMessage(chatId, "Telegram run failed: ${ex.message}", apiBase)
            } finally {
                activeRunIdByChat.remove(chatId)
                activeJobByChat.remove(chatId)
            }
        }
        activeJobByChat[chatId] = job
    }

    fun hasActiveRun(chatId: String): Boolean = activeRunIdByChat.containsKey(chatId)
}
