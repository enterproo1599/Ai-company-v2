package com.example.domain.engine

import com.example.data.room.dao.AgentV5Dao
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.AgentTodoEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.RuleViolationEntity
import com.example.data.security.ThreatScanner
import com.example.domain.models.Part
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID

sealed class PreToolVerdict {
    data object Allow : PreToolVerdict()
    data class Deny(val ruleKey: String, val reason: String) : PreToolVerdict()
    data class NeedsApproval(val ruleKey: String, val reason: String, val commandPreview: String) : PreToolVerdict()
}

data class PostToolResult(
    val sanitizedContent: String,
    val offloadedPath: String? = null,
    val threatWarning: String? = null,
    val loopWarning: String? = null
)

sealed class StopVerdict {
    data object Allow : StopVerdict()
    data class Nudge(val reason: String, val missingItems: List<String>) : StopVerdict()
    data class PauseForViolations(val reason: String, val missingItems: List<String>) : StopVerdict()
}

data class CompletionEvidence(
    val summary: String,
    val files: List<String> = emptyList(),
    val urls: List<String> = emptyList(),
    val exitCodes: List<String> = emptyList()
)

/**
 * Deterministic Kotlin enforcement layer that agents CANNOT disable.
 * Enforces PreToolUse, PostToolUse, and Stop (completion gate + honesty check) hooks.
 */
class HookEngine(
    private val agentV5Dao: AgentV5Dao,
    private val storageDao: StorageDao,
    private val rulesManager: RulesManager,
    private val workspaceRootDir: File? = null
) {
    companion object {
        const val MAX_VIOLATIONS_BEFORE_PAUSE = 3
        const val OFFLOAD_THRESHOLD_CHARS = 16_000
        const val PREVIEW_LINES = 20
        const val KEY_ALWAYS_ALLOW_PATTERNS = "hook_always_allow_patterns"

        private val SECRET_REGEX = Regex(
            "(?i)(sk-[a-zA-Z0-9\\-_]{16,}|nvapi-[a-zA-Z0-9\\-_]{16,}|AIza[0-9A-Za-z\\-_]{20,}|ghp_[a-zA-Z0-9]{20,}|xoxb-[a-zA-Z0-9\\-]{20,}|Bearer\\s+[A-Za-z0-9._\\-]{24,})"
        )
        private val HARD_DENY_SHELL_PATTERNS = listOf(
            Regex("\\brm\\s+-rf\\s+/($|\\s|\\*)"),
            Regex("\\brm\\s+-fr\\s+/($|\\s|\\*)"),
            Regex(":\\(\\)\\s*\\{\\s*:\\|:\\s*&\\s*\\};:"),
            Regex("\\bmkfs\\.[a-z0-9]+\\s+/dev/"),
            Regex("\\bdd\\s+if=.+\\s+of=/dev/")
        )
        private val TIER2_SHELL_PATTERNS = listOf(
            Regex("(?i)(curl|wget)\\b.*\\|\\s*(sh|bash|zsh)"),
            Regex("(?i)\\bgit\\s+push\\b"),
            Regex("(?i)\\b(pkg|apt|apt-get|pip|pip3|npm|yarn|pnpm)\\s+install\\b"),
            Regex("(?i)\\brm\\s+-rf\\b")
        )
        private val URL_REGEX = Regex("https?://[^\\s)\\]>\"']+")
        private val EXIT_CODE_CLAIM_REGEX = Regex("(?i)\\bexit(?:\\s+code|[_-]?code)?\\s*[:=]?\\s*(-?\\d+)\\b")
        private val INTENT_ONLY_REGEX = Regex(
            "(?i)^\\s*(i will|i'll|let me|next i will|i am going to|سأقوم|سوف أقوم|سأبدأ|دعني|الآن سأ)"
        )
        private val ARABIC_CHAR_REGEX = Regex("[\\u0600-\\u06FF]")
        private val LATIN_CHAR_REGEX = Regex("[A-Za-z]")

        fun redactSecrets(input: String): String =
            SECRET_REGEX.replace(input) { "[REDACTED_SECRET]" }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val runApprovedSignatures = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

    fun approveForRun(runId: String, callSignature: String) {
        runApprovedSignatures.getOrPut(runId) { mutableSetOf() }.add(callSignature)
    }

    suspend fun recordAlwaysAllowPattern(pattern: String) {
        val clean = pattern.trim()
        if (clean.isEmpty()) return
        val existing = getAlwaysAllowPatterns().toMutableSet()
        existing.add(clean)
        storageDao.putSetting(
            com.example.data.room.entity.SettingEntity(
                key = KEY_ALWAYS_ALLOW_PATTERNS,
                value = existing.joinToString("\n")
            )
        )
    }

    suspend fun getAlwaysAllowPatterns(): Set<String> =
        storageDao.getSetting(KEY_ALWAYS_ALLOW_PATTERNS)
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()

    suspend fun isCallApproved(runId: String, callSignature: String, commandOrPreview: String, extraApproved: Set<String>): Boolean {
        if (callSignature in extraApproved) return true
        if (runApprovedSignatures[runId]?.contains(callSignature) == true) return true
        val patterns = getAlwaysAllowPatterns()
        return patterns.any { pat ->
            callSignature.equals(pat, ignoreCase = false) ||
                (pat.length >= 3 && commandOrPreview.contains(pat, ignoreCase = false))
        }
    }

    suspend fun recordUserDenial(
        runId: String,
        projectId: String?,
        taskId: String?,
        employeeId: String,
        toolName: String,
        reason: String
    ) {
        recordViolation(
            runId, projectId, taskId, employeeId,
            "PRE_TOOL_USE", "user_denied",
            "Chairman denied '$toolName': $reason", "BLOCK"
        )
    }

    suspend fun preToolUse(
        runId: String,
        projectId: String?,
        taskId: String?,
        employee: EmployeeEntity,
        call: Part.ToolCall,
        allowedToolNames: Set<String>,
        budgetRemainingUsd: Double?,
        safetyMode: String = "AUTO",
        approvedCallSignatures: Set<String> = emptySet(),
        currentDelegationDepth: Int = 0,
        currentDelegationChildren: Int = 0
    ): PreToolVerdict {
        val toolName = call.name.trim()
        val callSig = "${toolName}:${call.argumentsJson.trim()}"
        val toggles = rulesManager.getToggles()

        // 1. Argument JSON object validation
        val argsObj = if (call.argumentsJson.isBlank()) {
            JsonObject(emptyMap())
        } else {
            runCatching { json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
        }
        if (argsObj == null) {
            recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "invalid_args_json",
                "Tool '$toolName' received malformed JSON arguments.", "BLOCK")
            return PreToolVerdict.Deny("invalid_args_json", "Arguments for '$toolName' must be a valid JSON object.")
        }

        // 2. Built-in agent control tools are always allowed
        val alwaysAllowedControlTools = setOf("task.complete", "todo.manage", "ask_user", "plan.propose", "tool.search", "company.handbook.read")
        if (toolName !in alwaysAllowedControlTools && allowedToolNames.isNotEmpty() && toolName !in allowedToolNames) {
            recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "role_profile_denied",
                "Employee ${employee.name} is not permitted to call '$toolName'.", "BLOCK")
            return PreToolVerdict.Deny(
                "role_profile_denied",
                "Tool '$toolName' is outside ${employee.name}'s allowed role profile."
            )
        }

        // 3. Budget exhaustion check
        if (budgetRemainingUsd != null && budgetRemainingUsd <= 0.0 && toolName !in alwaysAllowedControlTools) {
            recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "budget_cap_exceeded",
                "Budget exhausted before calling '$toolName'.", "PAUSE")
            return PreToolVerdict.Deny("budget_cap_exceeded", "Run budget cap reached; cannot execute '$toolName'.")
        }

        // 4. Delegation limits check
        if (toolName == "delegate.task") {
            if (currentDelegationDepth >= 2) {
                recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "delegation_max_depth",
                    "Delegation blocked: max depth 2 reached.", "BLOCK")
                return PreToolVerdict.Deny("delegation_max_depth", "Maximum delegation depth (2) exceeded.")
            }
            if (currentDelegationChildren >= 4) {
                recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "delegation_max_children",
                    "Delegation blocked: max 4 child tasks per parent.", "BLOCK")
                return PreToolVerdict.Deny("delegation_max_children", "Maximum child delegations per parent (4) exceeded.")
            }
        }

        // 5. Path traversal / outside-workspace check
        val isWriteTool = toolName in setOf(
            "file.write", "file.edit", "file.multi_edit", "file.patch", "workspace.write", "doc.create"
        )
        val rawPath = (argsObj["path"] as? JsonPrimitive)?.content
            ?: (argsObj["file_path"] as? JsonPrimitive)?.content
            ?: (argsObj["filename"] as? JsonPrimitive)?.content
        if (isWriteTool && !rawPath.isNullOrBlank() && toggles.noWriteOutsideWorkspace) {
            if (isPathOutsideWorkspace(rawPath)) {
                if (callSig !in approvedCallSignatures) {
                    recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "outside_workspace_write",
                        "Blocked write outside workspace: $rawPath", "WARN")
                    return PreToolVerdict.NeedsApproval(
                        "outside_workspace_write",
                        "Writing outside the workspace ('$rawPath') requires Chairman approval.",
                        rawPath
                    )
                }
            }
        }

        // 6. Shell / code execution safety policy
        val isShellTool = toolName in setOf("shell.exec", "shell.start", "termux.exec", "code.run")
        if (isShellTool) {
            val cmd = (argsObj["command"] as? JsonPrimitive)?.content
                ?: (argsObj["cmd"] as? JsonPrimitive)?.content
                ?: (argsObj["code"] as? JsonPrimitive)?.content
                ?: ""
            HARD_DENY_SHELL_PATTERNS.firstOrNull { it.containsMatchIn(cmd) }?.let {
                recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "hard_deny_shell",
                    "Hard-denied destructive command: ${cmd.take(120)}", "BLOCK")
                return PreToolVerdict.Deny("hard_deny_shell", "Command blocked by hard-deny safety rule.")
            }
            val shellThreat = ThreatScanner.scanShellCommand(cmd)
            if (shellThreat != null) {
                val findingText = "${shellThreat.patternId}: ${shellThreat.detail}"
                recordViolation(runId, projectId, taskId, employee.id, "PRE_TOOL_USE", "threat_scanner_shell",
                    "Command flagged by ThreatScanner: $findingText", "BLOCK")
                return PreToolVerdict.Deny("threat_scanner_shell", "Command blocked by ThreatScanner: $findingText")
            }
            if (!isCallApproved(runId, callSig, cmd, approvedCallSignatures)) {
                val needsApproval = when {
                    toggles.noShellWithoutApproval -> true
                    safetyMode.equals("CAREFUL", ignoreCase = true) -> true
                    safetyMode.equals("FULL_TRUST", ignoreCase = true) -> false
                    else -> TIER2_SHELL_PATTERNS.any { it.containsMatchIn(cmd) }
                }
                if (needsApproval) {
                    return PreToolVerdict.NeedsApproval(
                        "shell_approval_required",
                        "Executing this command requires approval under current safety policy ($safetyMode).",
                        cmd.take(240)
                    )
                }
            }
        }

        // 7. Outbound messaging rule ("ask before spending money or sending messages")
        if (toggles.askBeforeSpendOrSend && toolName == "notify.send" && callSig !in approvedCallSignatures) {
            val target = (argsObj["target"] as? JsonPrimitive)?.content
                ?: (argsObj["channel"] as? JsonPrimitive)?.content
                ?: "external"
            if (target.equals("telegram", ignoreCase = true) || target.equals("external", ignoreCase = true)) {
                return PreToolVerdict.NeedsApproval(
                    "external_message_approval",
                    "Sending an external message requires Chairman approval.",
                    call.argumentsJson.take(200)
                )
            }
        }

        return PreToolVerdict.Allow
    }

    suspend fun postToolUse(
        runId: String,
        projectId: String?,
        taskId: String?,
        employeeId: String,
        toolName: String,
        rawOutput: String,
        success: Boolean,
        repeatCount: Int
    ): PostToolResult {
        // 1. Secret redaction
        var sanitized = redactSecrets(rawOutput)

        // 2. ThreatScanner inspection on untrusted tool output
        val threatFinding = ThreatScanner.scanText(sanitized, ThreatScanner.Scope.CONTEXT)
        var threatWarning: String? = null
        if (threatFinding != null) {
            threatWarning = "ThreatScanner warning: ${threatFinding.patternId} (${threatFinding.detail})"
            recordViolation(
                runId, projectId, taskId, employeeId, "POST_TOOL_USE", "threat_scanner_output",
                "$toolName output flagged: $threatWarning", "WARN"
            )
            sanitized = "[SECURITY_WARNING: $threatWarning]\n$sanitized"
        }

        // 3. Large-output offloading (> ~4k tokens / 16k chars)
        var offloadedPath: String? = null
        if (sanitized.length > OFFLOAD_THRESHOLD_CHARS) {
            offloadedPath = saveOffloadedOutput(projectId, toolName, sanitized)
            val lines = sanitized.lines()
            val headPreview = lines.take(PREVIEW_LINES).joinToString("\n")
            val tailPreview = if (lines.size > PREVIEW_LINES + 5) lines.takeLast(5).joinToString("\n") else ""
            sanitized = buildString {
                appendLine("[Output truncated: ${sanitized.length} chars saved to ${offloadedPath ?: "tool-output buffer"}.]")
                appendLine(headPreview)
                if (tailPreview.isNotBlank()) {
                    appendLine("... [${lines.size - PREVIEW_LINES - 5} lines omitted] ...")
                    appendLine(tailPreview)
                }
            }.trim()
        }

        // 4. Loop warning (Phase B5: soft violation, does not pause run)
        val loopWarning = when {
            repeatCount >= 3 -> {
                recordViolation(
                    runId, projectId, taskId, employeeId, "POST_TOOL_USE", "loop_repeat_soft",
                    "Repeated '$toolName' $repeatCount times with identical arguments.", "WARN"
                )
                "You repeated $toolName three times with the same result. Change approach."
            }
            repeatCount == 2 -> "Warning: '$toolName' has been called 2 times with identical arguments. Verify if arguments should change."
            else -> null
        }

        // 5. Audit trail entry
        runCatching {
            storageDao.insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = employeeId,
                    action = if (success) "TOOL_OK:$toolName" else "TOOL_ERR:$toolName",
                    detail = sanitized.take(220),
                    createdAt = System.currentTimeMillis()
                )
            )
        }

        return PostToolResult(
            sanitizedContent = sanitized,
            offloadedPath = offloadedPath,
            threatWarning = threatWarning,
            loopWarning = loopWarning
        )
    }

    suspend fun evaluateStopGate(
        runId: String,
        projectId: String?,
        taskId: String?,
        employeeId: String,
        todoScopeKey: String,
        finalText: String,
        completionEvidence: CompletionEvidence?,
        traceEntries: List<ToolCallTraceEntry>,
        userLanguageHint: String?,
        toolsAvailable: Boolean,
        priorNudgeCount: Int,
        requireFileEvidenceIfFileTask: Boolean = false,
        verifierResults: List<VerifierCheckResult> = emptyList()
    ): StopVerdict {
        val missing = mutableListOf<String>()
        val toggles = rulesManager.getToggles()

        // 1. Intent-only check: model says "I will do X" with no tool calls and no completion evidence
        if (toolsAvailable && traceEntries.isEmpty() && completionEvidence == null && INTENT_ONLY_REGEX.containsMatchIn(finalText.trim())) {
            missing.add("Reply only announces intent without executing tools or completing the task.")
        }

        // 2. Evidence files must exist and be non-empty
        if (completionEvidence != null && completionEvidence.files.isNotEmpty()) {
            for (fileRef in completionEvidence.files) {
                val resolved = resolveWorkspaceFile(fileRef, projectId)
                val recordedInTrace = traceEntries.any {
                    it.success && it.argumentsJson.contains(fileRef.substringAfterLast('/'), ignoreCase = true)
                }
                if (resolved != null && (!resolved.exists() || resolved.length() == 0L)) {
                    missing.add("Evidence file '$fileRef' does not exist or is empty on disk.")
                } else if (resolved == null && !recordedInTrace) {
                    missing.add("Evidence file '$fileRef' was not found in the workspace or tool trace.")
                }
            }
        } else if (requireFileEvidenceIfFileTask && traceEntries.none {
                it.success && (it.tool.startsWith("file.write") || it.tool == "workspace.write" || it.tool == "doc.create")
            }
        ) {
            missing.add("Task expects a deliverable file, but no successful file write was recorded.")
        }

        // 3. URL citation check: every URL claimed in final text or evidence must appear in web/browser/http trace
        val traceCorpus = traceEntries.joinToString("\n") { "${it.tool} ${it.argumentsJson} ${it.outputPreview}" }
        val claimedUrls = buildSet {
            completionEvidence?.urls?.forEach { if (it.isNotBlank()) add(it.trim().trimEnd('.', ',', ')')) }
            if (toggles.alwaysCiteSources) {
                URL_REGEX.findAll(finalText).forEach { add(it.value.trimEnd('.', ',', ')')) }
            }
        }
        if (claimedUrls.isNotEmpty() && traceEntries.any { it.tool.startsWith("web.") || it.tool.startsWith("browser.") || it.tool == "http.request" }) {
            val webCorpus = traceEntries
                .filter { it.tool.startsWith("web.") || it.tool.startsWith("browser.") || it.tool == "http.request" }
                .joinToString("\n") { "${it.argumentsJson} ${it.outputPreview}" }
            for (url in claimedUrls) {
                val hostAndPath = url.removePrefix("https://").removePrefix("http://").trimEnd('/')
                val hostOnly = hostAndPath.substringBefore('/')
                if (hostOnly.isNotBlank() && !webCorpus.contains(hostOnly, ignoreCase = true)) {
                    missing.add("Cited URL '$url' does not appear in any web/browser/http tool trace from this run.")
                }
            }
        } else if (completionEvidence != null && completionEvidence.urls.isNotEmpty()) {
            missing.add("Completion evidence lists URLs, but no web/browser/http tool call verified them.")
        }

        // 4. Command exit code honesty check
        val claimedExitCodes = buildList {
            completionEvidence?.exitCodes?.forEach { add(it.trim()) }
            EXIT_CODE_CLAIM_REGEX.findAll(finalText).forEach { add(it.groupValues[1]) }
        }.distinct()
        if (claimedExitCodes.isNotEmpty()) {
            val shellTraces = traceEntries.filter {
                it.tool.startsWith("shell.") || it.tool == "termux.exec" || it.tool == "code.run"
            }
            if (shellTraces.isEmpty()) {
                missing.add("Reply claims command exit code(s) (${claimedExitCodes.joinToString(", ")}) without any shell/code execution in tool trace.")
            }
        }

        // 5. Persisted todos must all be done or cancelled
        val openTodos = runCatching {
            agentV5Dao.getTodos(todoScopeKey).filter { it.status == "pending" || it.status == "in_progress" }
        }.getOrDefault(emptyList())
        if (openTodos.isNotEmpty() && finalText.lowercase().none { it == ' ' }.not()) {
            val explained = finalText.contains("blocked", ignoreCase = true) ||
                finalText.contains("remaining", ignoreCase = true) ||
                finalText.contains("متبقي", ignoreCase = true) ||
                finalText.contains("تعذر", ignoreCase = true)
            if (!explained) {
                missing.add("${openTodos.size} todo item(s) still open: ${openTodos.take(3).joinToString("; ") { it.text }}")
            }
        }

        // 6. Language script ratio check
        val expectArabic = toggles.replyInArabic || userLanguageHint?.equals("ar", ignoreCase = true) == true
        if (expectArabic && finalText.length >= 25) {
            val arCount = ARABIC_CHAR_REGEX.findAll(finalText).count()
            val latinCount = LATIN_CHAR_REGEX.findAll(finalText).count()
            val total = arCount + latinCount
            if (total > 0 && arCount.toDouble() / total < 0.25) {
                missing.add("Reply must be in Arabic to match the Chairman's language setting.")
            }
        }

        // 7. Independent verifier checks (Phase B6 / RC8)
        for (v in verifierResults) {
            if (!v.passed) {
                missing.add("Verifier '${v.verifier}' failed: ${v.detail}")
            }
        }

        if (missing.isEmpty()) {
            return StopVerdict.Allow
        }

        val detail = missing.joinToString(" | ")
        recordViolation(runId, projectId, taskId, employeeId, "STOP", "completion_gate_failed", detail, "WARN")
        val totalViolations = runCatching { agentV5Dao.countViolationsForRun(runId) }.getOrDefault(0)
        return if (totalViolations >= MAX_VIOLATIONS_BEFORE_PAUSE || priorNudgeCount >= 2) {
            StopVerdict.PauseForViolations(
                reason = "Completion gate paused run after repeated failures ($totalViolations violation(s)): $detail",
                missingItems = missing
            )
        } else {
            StopVerdict.Nudge(
                reason = "Completion gate blocked finishing: $detail",
                missingItems = missing
            )
        }
    }

    suspend fun evaluateStallWarning(
        runId: String,
        projectId: String?,
        taskId: String?,
        employeeId: String,
        todoScopeKey: String,
        stepsWithoutProgress: Int
    ): String? {
        if (stepsWithoutProgress < 6) return null
        val openTodos = runCatching {
            agentV5Dao.getTodos(todoScopeKey).filter { it.status == "pending" || it.status == "in_progress" }
        }.getOrDefault(emptyList())
        if (openTodos.isEmpty()) return null
        recordViolation(
            runId, projectId, taskId, employeeId, "POST_TOOL_USE", "stall_detected_soft",
            "No new file/state change for $stepsWithoutProgress steps while ${openTodos.size} todo(s) remain.", "WARN"
        )
        return "You are not making progress; state the blocker, then try a different approach or call ask_user."
    }

    suspend fun getViolationCount(runId: String): Int =
        runCatching { agentV5Dao.countViolationsForRun(runId) }.getOrDefault(0)

    suspend fun recordViolation(
        runId: String,
        projectId: String?,
        taskId: String?,
        employeeId: String,
        hookStage: String,
        ruleKey: String,
        detail: String,
        severity: String
    ) {
        runCatching {
            agentV5Dao.insertViolation(
                RuleViolationEntity(
                    id = UUID.randomUUID().toString(),
                    runId = runId,
                    projectId = projectId,
                    taskId = taskId,
                    employeeId = employeeId,
                    hookStage = hookStage,
                    ruleKey = ruleKey,
                    detail = detail.take(1000),
                    severity = severity,
                    createdAt = System.currentTimeMillis()
                )
            )
            storageDao.insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "hook_engine",
                    action = "RULE_VIOLATION:$ruleKey",
                    detail = "[$hookStage/$severity] $detail".take(240),
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun formatTodoChecklist(scopeKey: String): String {
        val items: List<AgentTodoEntity> = runCatching { agentV5Dao.getTodos(scopeKey) }.getOrDefault(emptyList())
        if (items.isEmpty()) return ""
        return buildString {
            appendLine("## Live Task Checklist (todo.manage)")
            items.forEach { item ->
                val box = when (item.status) {
                    "done" -> "[x]"
                    "in_progress" -> "[~]"
                    "cancelled" -> "[-]"
                    else -> "[ ]"
                }
                append("- $box (${item.itemId}) ${item.text}")
                if (!item.note.isNullOrBlank()) append(" — ${item.note}")
                appendLine()
            }
        }.trim()
    }

    private fun isPathOutsideWorkspace(rawPath: String): Boolean {
        val normalized = rawPath.replace('\\', '/').trim()
        if (normalized.contains("../") || normalized == "..") return true
        if (normalized.startsWith("/")) {
            val rootPath = workspaceRootDir?.canonicalPath ?: return true
            val candidate = runCatching { File(normalized).canonicalPath }.getOrNull() ?: return true
            return !candidate.startsWith(rootPath)
        }
        return false
    }

    private fun resolveWorkspaceFile(fileRef: String, projectId: String?): File? {
        val root = workspaceRootDir ?: return null
        val direct = File(fileRef)
        if (direct.isAbsolute && direct.exists()) return direct
        val inRoot = File(root, fileRef.removePrefix("/"))
        if (inRoot.exists()) return inRoot
        if (!projectId.isNullOrBlank()) {
            val inProject = File(root, "projects/$projectId/${fileRef.removePrefix("/")}")
            if (inProject.exists()) return inProject
            val inDeliverables = File(root, "projects/$projectId/deliverables/${fileRef.substringAfterLast('/')}")
            if (inDeliverables.exists()) return inDeliverables
        }
        return inRoot
    }

    private fun saveOffloadedOutput(projectId: String?, toolName: String, content: String): String? {
        val root = workspaceRootDir ?: return null
        return runCatching {
            val dir = if (!projectId.isNullOrBlank()) {
                File(root, "projects/$projectId/tool-output")
            } else {
                File(root, "tool-output")
            }
            dir.mkdirs()
            val safeTool = toolName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val file = File(dir, "${safeTool}_${UUID.randomUUID().toString().take(8)}.txt")
            file.writeText(content)
            file.relativeTo(root).path
        }.getOrNull()
    }
}
