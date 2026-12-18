// Ported/adapted from NousResearch/hermes-agent hermes_cli/main.py & tools/terminal_tool.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.domain.engine

import com.example.data.bridge.TermuxBridgeClient
import com.example.data.room.AppDatabase
import com.example.data.security.ThreatScanner
import com.example.data.tools.DeviceFileTools
import com.example.data.tools.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets

enum class TerminalMode {
    LOCAL,
    TERMUX,
    HTTP_BRIDGE,
    HERMES_PROMPT
}

data class TerminalExecutionResult(
    val command: String,
    val mode: TerminalMode,
    val output: String,
    val success: Boolean,
    val durationMs: Long
)

/**
 * Interactive Command Editor & Terminal Engine embedded natively in AI Company.
 * Supports:
 * - LOCAL: real commands on workspace files, SAF mounted phone folders (device:), SKILL.md, and MEMORY/USER
 * - TERMUX: native Termux com.termux.RUN_COMMAND execution (allowlist + ThreatScanner guarded)
 * - HTTP_BRIDGE: Hermes /v1/tools/terminal JSON bridge with live stdout/stderr return
 * - HERMES_PROMPT: direct Hermes /v1/chat/completions prompt dispatch
 */
class CommandTerminalEngine(
    private val database: AppDatabase,
    private val workspaceManager: WorkspaceManager,
    private val deviceFileTools: DeviceFileTools,
    private val termuxBridgeClient: TermuxBridgeClient,
    private val hermesMemoryEngine: HermesMemoryEngine,
    private val skillManager: SkillManager,
    private val operationRecorder: OperationEventRecorder? = null
) {

    suspend fun execute(
        rawCommand: String,
        mode: TerminalMode,
        defaultProjectId: String = "_terminal",
        workdir: String? = null
    ): TerminalExecutionResult = withContext(Dispatchers.IO) {
        val cmd = rawCommand.trim()
        val started = System.currentTimeMillis()
        if (cmd.isBlank()) {
            return@withContext TerminalExecutionResult(
                command = cmd,
                mode = mode,
                output = "Command is empty.",
                success = false,
                durationMs = 0L
            )
        }

        ThreatScanner.scanShellCommand(cmd)?.let { finding ->
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(0L)
            val err = "BLOCKED by ThreatScanner (${finding.patternId}): ${finding.detail}"
            operationRecorder?.recordInstant(
                category = "TERMUX",
                projectId = defaultProjectId,
                employeeId = "chairman",
                title = "Terminal blocked dangerous command",
                detail = "$cmd -> $err",
                status = "FAILED"
            )
            return@withContext TerminalExecutionResult(cmd, mode, err, success = false, durationMs = elapsed)
        }

        val outcome = when (mode) {
            TerminalMode.LOCAL -> executeLocal(cmd, defaultProjectId)
            TerminalMode.TERMUX -> executeTermux(cmd, defaultProjectId, workdir, modeOverride = "TERMUX_INTENT")
            TerminalMode.HTTP_BRIDGE -> executeTermux(cmd, defaultProjectId, workdir, modeOverride = "HTTP_BRIDGE")
            TerminalMode.HERMES_PROMPT -> executeHermesPrompt(cmd, defaultProjectId)
        }
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(0L)
        val outText = outcome.getOrElse { it.message ?: it::class.simpleName ?: "Unknown error" }
        val ok = outcome.isSuccess

        if (mode == TerminalMode.LOCAL) {
            operationRecorder?.recordInstant(
                category = "TOOL",
                projectId = defaultProjectId,
                employeeId = "chairman",
                title = "Terminal [LOCAL]: ${cmd.take(60)}",
                detail = outText.take(400),
                status = if (ok) "SUCCESS" else "FAILED"
            )
        }

        TerminalExecutionResult(
            command = cmd,
            mode = mode,
            output = outText,
            success = ok,
            durationMs = elapsed
        )
    }

    private suspend fun executeTermux(
        cmd: String,
        projectId: String,
        workdir: String?,
        modeOverride: String
    ): Result<String> {
        return termuxBridgeClient.executeCommand(
            projectId = projectId,
            taskId = "cli_${System.currentTimeMillis()}",
            employeeId = "chairman",
            employeeName = "Chairman",
            command = cmd,
            workdir = workdir,
            bypassApprovalGate = true,
            modeOverride = modeOverride
        )
    }

    private suspend fun executeHermesPrompt(prompt: String, projectId: String): Result<String> {
        val res = termuxBridgeClient.sendBridgePrompt(prompt)
        operationRecorder?.recordInstant(
            category = "BRIDGE",
            projectId = projectId,
            employeeId = "chairman",
            title = "Terminal [HERMES]: ${prompt.take(60)}",
            detail = res.getOrElse { it.message ?: "Error" }.take(400),
            status = if (res.isSuccess) "SUCCESS" else "FAILED"
        )
        return res
    }

    private suspend fun executeLocal(cmd: String, defaultProjectId: String): Result<String> = runCatching {
        val parts = cmd.split(Regex("\\s+"), limit = 3)
        val verb = parts.first().lowercase()
        val arg1 = parts.getOrNull(1).orEmpty()
        val restAfterVerb = cmd.removePrefix(parts.first()).trim()

        when (verb) {
            "help", "?" -> buildHelpText()

            "pwd" -> buildString {
                appendLine("Workspace root: ${workspaceManager.getWorkspaceRootDir().absolutePath}")
                appendLine("Default CLI project: $defaultProjectId")
                val folders = database.hermesDao().getMountedFolders()
                if (folders.isEmpty()) {
                    appendLine("Mounted Phone Folders (SAF): 0 (add via Settings > Phone Folders)")
                } else {
                    appendLine("Mounted Phone Folders (SAF): ${folders.size}")
                    folders.forEach { f ->
                        appendLine("  - ${f.label} [${if (f.readOnly) "RO" else "RW"}] (${f.id})")
                    }
                }
            }.trim()

            "ls", "dir" -> handleLs(restAfterVerb, defaultProjectId)

            "cat", "read" -> {
                require(arg1.isNotBlank()) { "Usage: cat <projectId/path> OR cat device:<path>" }
                handleCat(arg1, defaultProjectId)
            }

            "write" -> {
                require(parts.size >= 3) { "Usage: write <projectId/path|device:path> <content>" }
                handleWrite(arg1, parts[2], defaultProjectId)
            }

            "find", "grep", "search" -> {
                require(restAfterVerb.isNotBlank()) { "Usage: find <query>" }
                handleFind(restAfterVerb)
            }

            "skills" -> {
                val skills = database.hermesDao().observeSkills().first()
                if (skills.isEmpty()) {
                    "No skills saved yet."
                } else {
                    buildString {
                        appendLine("Installed Skills (${skills.size}):")
                        skills.forEach { s ->
                            val state = if (s.enabled) "ON " else "OFF"
                            appendLine("[$state] ${s.name} (uses=${s.usageCount}) — ${s.description}")
                        }
                    }.trim()
                }
            }

            "memory" -> {
                val snap = hermesMemoryEngine.getSnapshot()
                buildString {
                    appendLine("=== MEMORY (${snap.memoryEntries.size}) ===")
                    if (snap.memoryEntries.isEmpty()) appendLine("(empty)")
                    snap.memoryEntries.forEachIndexed { idx, s -> appendLine("${idx + 1}. $s") }
                    appendLine()
                    appendLine("=== USER PROFILE (${snap.userProfileEntries.size}) ===")
                    if (snap.userProfileEntries.isEmpty()) appendLine("(empty)")
                    snap.userProfileEntries.forEachIndexed { idx, s -> appendLine("${idx + 1}. $s") }
                }.trim()
            }

            "hermes-setup" -> termuxBridgeClient.buildTermuxSetupCommands()

            "echo" -> restAfterVerb

            "date", "time" -> java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", java.util.Locale.US).format(java.util.Date())

            "calc" -> {
                val evaluated = com.example.data.tools.CalcTools.evalExpression(restAfterVerb)
                if (evaluated.isSuccess) "$restAfterVerb = ${evaluated.getOrThrow()}" else "Calculation error: ${evaluated.exceptionOrNull()?.message}"
            }

            "rewards", "badges" -> {
                val empId = arg1.ifBlank { "chairman" }
                val raw = database.storageDao().getSetting("${EmployeeRewardManager.KEY_PREFIX}$empId")
                raw ?: "No rewards profile recorded yet for '$empId'."
            }

            else -> {
                val projDir = java.io.File(workspaceManager.getWorkspaceRootDir(), defaultProjectId).apply { mkdirs() }
                executeShellProcess(cmd, projDir)
            }
        }
    }

    private fun executeShellProcess(cmd: String, workdir: java.io.File): String {
        return runCatching {
            val process = ProcessBuilder("sh", "-c", cmd)
                .directory(workdir)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exitCode = process.waitFor()
            if (exitCode != 0 && output.isBlank()) {
                "Process exited with code $exitCode"
            } else {
                output.trim().take(12_000)
            }
        }.getOrElse { e ->
            "Shell execution error: ${e.message}"
        }
    }

    private suspend fun handleLs(target: String, defaultProjectId: String): String {
        if (target.isBlank()) {
            val dirs = workspaceManager.getWorkspaceRootDir().listFiles().orEmpty()
                .filter { it.isDirectory }
                .sortedBy { it.name }
            val folders = database.hermesDao().getMountedFolders()
            return buildString {
                appendLine("=== App Workspace Projects (${dirs.size}) ===")
                if (dirs.isEmpty()) appendLine("(empty)")
                dirs.forEach { d -> appendLine("  [proj] ${d.name}/") }
                appendLine()
                appendLine("=== Mounted Phone Folders (${folders.size}) ===")
                if (folders.isEmpty()) {
                    appendLine("  (none — mount via Settings > Phone Folders)")
                } else {
                    folders.forEach { f ->
                        appendLine("  [saf] device:${f.label} (${if (f.readOnly) "RO" else "RW"})")
                    }
                }
            }.trim()
        }

        if (target.startsWith("device", ignoreCase = true)) {
            val clean = target.removePrefix("device").removePrefix(":").trim('/')
            val (folderHint, subPath) = splitFolderAndPath(clean)
            val entries = deviceFileTools.listDirectory(folderHint, subPath).getOrThrow()
            if (entries.isEmpty()) return "(empty folder)"
            return entries.joinToString("\n") { e ->
                val tag = if (e.isDirectory) "<DIR>" else "${e.sizeBytes}B"
                "  $tag  ${e.name}"
            }
        }

        val cleanProj = target.trim('/')
        val files = workspaceManager.listFiles(cleanProj.ifBlank { defaultProjectId })
        if (files.isEmpty()) return "(no files in project '$cleanProj')"
        return files.joinToString("\n") { f ->
            "  v${f.version}  ${f.path}  (${f.mime}, by ${f.createdBy})"
        }
    }

    private suspend fun handleCat(target: String, defaultProjectId: String): String {
        if (target.startsWith("device:", ignoreCase = true)) {
            val rel = target.substringAfter(':').trim('/')
            val (folderHint, relPath) = splitFolderAndFile(rel)
            return deviceFileTools.readFile(folderHint, relPath).getOrThrow()
        }
        val slash = target.indexOf('/')
        val (projId, relPath) = if (slash > 0) {
            target.substring(0, slash) to target.substring(slash + 1)
        } else {
            defaultProjectId to target
        }
        return workspaceManager.readFileText(projId, relPath).getOrThrow()
    }

    private suspend fun handleWrite(target: String, content: String, defaultProjectId: String): String {
        if (target.startsWith("device:", ignoreCase = true)) {
            val rel = target.substringAfter(':').trim('/')
            val (folderHint, relPath) = splitFolderAndFile(rel)
            return deviceFileTools.writeFile(folderHint, relPath, content).getOrThrow()
        }
        val slash = target.indexOf('/')
        val (projId, relPath) = if (slash > 0) {
            target.substring(0, slash) to target.substring(slash + 1)
        } else {
            defaultProjectId to target
        }
        if (projId == defaultProjectId && database.projectDao().getProject(projId) == null) {
            database.projectDao().upsertProject(
                com.example.data.room.entity.ProjectEntity(
                    id = projId,
                    title = "Terminal Workspace",
                    request = "Local command editor workspace",
                    status = com.example.domain.models.ProjectStatus.ARCHIVED,
                    language = "en",
                    briefJson = null,
                    planJson = null,
                    planLocked = false,
                    budgetCapUsd = 0.0,
                    spentUsd = 0.0,
                    createdAt = System.currentTimeMillis()
                )
            )
        }
        val rec = workspaceManager.writeFile(
            projectId = projId,
            taskId = null,
            relativePath = relPath,
            mime = if (relPath.endsWith(".md")) "text/markdown" else "text/plain",
            bytes = content.toByteArray(StandardCharsets.UTF_8),
            createdBy = "chairman_terminal",
            validateOutput = true
        ).getOrThrow()
        return "Saved ${rec.path} (v${rec.version}) in project '$projId'."
    }

    private suspend fun handleFind(query: String): String {
        val matches = mutableListOf<String>()
        val root = workspaceManager.getWorkspaceRootDir()
        root.listFiles().orEmpty().filter { it.isDirectory }.forEach { projDir ->
            val latest = java.io.File(projDir, "latest")
            if (latest.exists()) {
                latest.walkTopDown().filter { it.isFile }.take(100).forEach { file ->
                    val rel = file.relativeTo(latest).path
                    val textHit = runCatching {
                        if (file.length() < 120_000) file.readText().contains(query, ignoreCase = true) else false
                    }.getOrDefault(false)
                    if (rel.contains(query, ignoreCase = true) || textHit) {
                        matches.add("${projDir.name}/$rel")
                    }
                }
            }
        }
        val folders = database.hermesDao().getMountedFolders()
        folders.forEach { folder ->
            val entries = deviceFileTools.listDirectory(folder.id, null).getOrNull().orEmpty()
            entries.filter { it.name.contains(query, ignoreCase = true) }.forEach { e ->
                matches.add("device:${folder.label}/${e.name}")
            }
        }
        return if (matches.isEmpty()) {
            "No files matching '$query'."
        } else {
            matches.take(50).joinToString("\n")
        }
    }

    private suspend fun splitFolderAndPath(clean: String): Pair<String?, String?> {
        if (clean.isBlank()) return null to null
        val folders = database.hermesDao().getMountedFolders()
        val firstSeg = clean.substringBefore('/')
        val matched = folders.firstOrNull { it.id == firstSeg || it.label.equals(firstSeg, ignoreCase = true) }
        return if (matched != null) {
            val rest = if (clean.contains('/')) clean.substringAfter('/').ifBlank { null } else null
            matched.id to rest
        } else {
            null to clean
        }
    }

    private suspend fun splitFolderAndFile(rel: String): Pair<String?, String> {
        val folders = database.hermesDao().getMountedFolders()
        val firstSeg = rel.substringBefore('/')
        val matched = folders.firstOrNull { it.id == firstSeg || it.label.equals(firstSeg, ignoreCase = true) }
        return if (matched != null && rel.contains('/')) {
            matched.id to rel.substringAfter('/')
        } else {
            null to rel
        }
    }

    private fun buildHelpText(): String = """
        AI Company Interactive Command Editor & Terminal (Hermes Native CLI)
        Modes:
          • LOCAL         — Real operations on App Workspace, SAF Phone Folders, Skills & Memory
          • TERMUX        — Dispatches shell command to com.termux (RUN_COMMAND)
          • HTTP_BRIDGE   — Executes shell command on Hermes Bridge (/v1/tools/terminal) & shows stdout
          • HERMES_PROMPT — Sends prompt directly to Hermes API (/v1/chat/completions)

        LOCAL Commands:
          help                           Show this help
          pwd                            Show workspace root & mounted phone folders
          ls                             List projects & mounted SAF folders
          ls <projectId>                 List files inside a project workspace
          ls device [folder/subpath]     List files in mounted phone folder
          cat <projectId>/<path>         Read project workspace file
          cat device:<[folder/]path>     Read mounted phone file
          write <projectId>/<path> <txt> Create/update file in workspace (or device:<path>)
          find <query>                   Search workspace & phone folder filenames/content
          skills                         List installed SKILL.md playbooks
          memory                         Inspect curated MEMORY & USER snapshot
          hermes-setup                   Print Termux allow-external-apps & sidecar setup commands
    """.trimIndent()
}
