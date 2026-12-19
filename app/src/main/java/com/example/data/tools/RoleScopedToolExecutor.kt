// Extended with Hermes Agent tool registry & approval patterns (NousResearch/hermes-agent, commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.data.tools

import android.content.Context
import android.net.Uri
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.ThreatScanner
import com.example.domain.engine.AgentToolExecutor
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.ChangeRequestImpactDto
import com.example.domain.models.Part
import com.example.domain.models.RoleToolCatalog
import com.example.domain.models.ToolSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional hook upgraded in Phase 5A so `file.write` and `media.video` can invoke real
 * binary document/chart/storyboard generators.
 */
interface RichFileWriteHook {
    suspend fun generateAndWrite(
        projectId: String,
        taskId: String?,
        relativePath: String,
        format: String,
        content: String,
        createdBy: String
    ): Result<String>? = null

    suspend fun handleVideoTool(
        projectId: String,
        taskId: String?,
        prompt: String,
        title: String,
        durationSeconds: Int,
        createdBy: String
    ): Result<String>? = null
}

class DefaultRichFileWriteHook : RichFileWriteHook

/**
 * Extension bridge letting Hermes Brain subsystems (Skills, Memory/Session Search,
 * Subagent Delegation, Automations, Cloud MCP, and Termux Bridge) execute through
 * the single unified RoleScopedToolExecutor.
 */
interface HermesToolExtension {
    suspend fun getDynamicMcpToolSpecs(): List<ToolSpec> = emptyList()

    suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? = null
}

/**
 * Role-scoped ToolRegistry executing real tools (web search/read, file readers/patch/search,
 * SAF phone folders, exp4j/stats, versioned workspace, knowledge FTS4, Hermes Brain cognitive tools,
 * MCP tools, Termux bridge, and gated org/change actions) with per-call timeouts, output caps,
 * threat scanning, and Live Operations telemetry.
 */
class RoleScopedToolExecutor(
    private val context: Context?,
    private val database: AppDatabase,
    private val workspaceManager: WorkspaceManager,
    private val knowledgeBaseManager: KnowledgeBaseManager,
    private val fileReaders: FileReaders,
    private val webSearchTool: WebSearchTool,
    private val webReaderTool: WebReaderTool,
    private var richFileHook: RichFileWriteHook = DefaultRichFileWriteHook(),
    private val deviceFileTools: DeviceFileTools? = null,
    private val operationRecorder: OperationEventRecorder? = null,
    private val timeoutMs: Long = 20_000L,
    private val maxOutputChars: Int = OutputCapSupport.MAX_TOOL_OUTPUT_CHARS
) : AgentToolExecutor {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val extensions = mutableListOf<HermesToolExtension>()
    private val todoLists = ConcurrentHashMap<String, MutableList<Pair<String, Boolean>>>()

    fun setRichFileHook(hook: RichFileWriteHook) {
        richFileHook = hook
    }

    fun registerExtension(extension: HermesToolExtension) {
        if (extension !in extensions) {
            extensions.add(extension)
        }
    }

    override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String): List<ToolSpec> {
        val baseAllowed = parseAllowedTools(employee.allowedToolsJson)
        if (baseAllowed.isEmpty()) return emptyList()

        val hermesEnabled = database.storageDao().getSetting(KEY_HERMES_BRAIN_ENABLED) != "false"
        val effectiveNames = baseAllowed.toMutableSet()

        if (hermesEnabled) {
            effectiveNames.addAll(RoleToolCatalog.hermesCognitiveTools)
            if (RoleToolCatalog.FILE_READ in baseAllowed || RoleToolCatalog.WORKSPACE_READ in baseAllowed) {
                effectiveNames.add(RoleToolCatalog.FILE_SEARCH)
            }
            if (RoleToolCatalog.FILE_WRITE in baseAllowed) {
                effectiveNames.add(RoleToolCatalog.FILE_PATCH)
            }
            val mountedFolders = runCatching { database.hermesDao().getMountedFolders() }.getOrDefault(emptyList())
            if (mountedFolders.isNotEmpty()) {
                effectiveNames.addAll(RoleToolCatalog.deviceFileTools)
            }
            val termuxEnabled = database.storageDao().getSetting(KEY_TERMUX_ENABLED) == "true"
            if (termuxEnabled) {
                val profile = com.example.domain.models.RoleCapabilityProfile.inferForEmployee(employee.id, employee.title)
                if ("shell.exec" in profile.allowedTools || "termux.exec" in baseAllowed) {
                    effectiveNames.add(RoleToolCatalog.TERMUX_EXEC)
                }
            }
        }

        val specs = ALL_TOOL_SPECS.filter { it.name in effectiveNames }.toMutableList()
        if (hermesEnabled) {
            extensions.forEach { ext ->
                specs.addAll(ext.getDynamicMcpToolSpecs())
            }
        }
        return specs.distinctBy { it.name }
    }

    override suspend fun executeTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        call: Part.ToolCall
    ): ToolExecutionOutcome {
        val allowedSpecs = getAllowedTools(employee, projectId)
        val allowedNames = allowedSpecs.map { it.name }.toSet()
        if (call.name !in allowedNames) {
            operationRecorder?.recordInstant(
                category = "TOOL",
                projectId = projectId,
                taskId = taskId,
                employeeId = employee.id,
                title = "Tool denied: ${call.name}",
                detail = "${employee.name} is not permitted to invoke '${call.name}'.",
                status = "FAILED"
            )
            return ToolExecutionOutcome(
                source = "tool_registry",
                content = "Permission denied: tool '${call.name}' is not in ${employee.name}'s allowedTools.",
                success = false
            )
        }

        val args = runCatching { json.parseToJsonElement(call.argumentsJson).jsonObject }
            .getOrElse { JsonObject(emptyMap()) }

        val opId = operationRecorder?.startOperation(
            category = if (call.name.startsWith("mcp.")) "MCP" else if (call.name == RoleToolCatalog.TERMUX_EXEC) "TERMUX" else "TOOL",
            projectId = projectId,
            taskId = taskId,
            employeeId = employee.id,
            title = "${employee.name}: ${call.name}",
            detail = call.argumentsJson.take(400)
        )
        val started = System.currentTimeMillis()

        val effectiveTimeoutMs = resolveToolTimeoutMs(call.name)
        val outcome = runCatching {
            if (effectiveTimeoutMs <= 0L) {
                dispatchTool(projectId, taskId, employee, call.name, args)
            } else {
                withTimeout(effectiveTimeoutMs) {
                    dispatchTool(projectId, taskId, employee, call.name, args)
                }
            }
        }.getOrElse { ex ->
            ToolExecutionOutcome(
                source = call.name,
                content = "Tool '${call.name}' failed: ${ex.message ?: ex::class.simpleName}",
                success = false
            )
        }

        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(0L)
        if (opId != null) {
            operationRecorder?.finishOperation(
                id = opId,
                category = if (call.name.startsWith("mcp.")) "MCP" else if (call.name == RoleToolCatalog.TERMUX_EXEC) "TERMUX" else "TOOL",
                projectId = projectId,
                taskId = taskId,
                employeeId = employee.id,
                title = "${employee.name}: ${call.name}",
                detail = outcome.content.take(600),
                status = if (outcome.success) "SUCCESS" else "FAILED",
                durationMs = elapsed
            )
        }
        return outcome
    }

    private fun resolveToolTimeoutMs(toolName: String): Long = when {
        toolName == "shell.start" -> 0L
        toolName == "shell.exec" || toolName == "termux.exec" || toolName == "code.run" -> 125_000L
        toolName.startsWith("web.") || toolName.startsWith("browser.") || toolName == "http.request" -> 30_000L
        toolName.startsWith("file.") || toolName.startsWith("workspace.") -> timeoutMs.coerceAtLeast(20_000L)
        else -> timeoutMs
    }

    private suspend fun dispatchTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome {
        // Check registered Hermes extensions first for cognitive, skill, delegation, cron, MCP, Termux tools
        for (ext in extensions) {
            val handled = ext.handleTool(projectId, taskId, employee, toolName, args)
            if (handled != null) return handled
        }

        return when (toolName) {
            RoleToolCatalog.WEB_SEARCH -> {
                val query = args.str("query")
                val maxResults = args.int("max_results") ?: 5
                val report = webSearchTool.searchResilient(query, maxResults)
                if (report.items.isNotEmpty()) {
                    val formatted = buildString {
                        appendLine("Search results for \"$query\" via ${report.providerUsed}:")
                        report.items.forEachIndexed { idx, item ->
                            appendLine("${idx + 1}. ${item.title}")
                            appendLine("   URL: ${item.url}")
                            appendLine("   Snippet: ${item.snippet}")
                        }
                        if (report.attemptedPaths.size > 1) {
                            appendLine("Search trace: ${report.attemptedPaths.joinToString(" -> ")}")
                        }
                    }.trim()
                    ToolExecutionOutcome(
                        source = report.items.firstOrNull()?.url ?: "web.search",
                        content = formatted.take(maxOutputChars),
                        success = true
                    )
                } else {
                    val trace = report.attemptedPaths.joinToString("; ")
                    ToolExecutionOutcome(
                        source = "web.search",
                        content = "Web search unavailable for \"$query\" (attempted: $trace). Proceed with available Knowledge Base/workspace data and explicitly note which web lookups were unavailable.",
                        success = true
                    )
                }
            }

            RoleToolCatalog.WEB_READ -> {
                val url = args.str("url")
                val res = webReaderTool.readUrl(url)
                if (res.isSuccess) {
                    ToolExecutionOutcome(
                        source = url,
                        content = res.getOrThrow().take(maxOutputChars),
                        success = true
                    )
                } else {
                    ToolExecutionOutcome(
                        source = url.ifBlank { "web.read" },
                        content = "Web read error: ${res.exceptionOrNull()?.message}",
                        success = false
                    )
                }
            }

            RoleToolCatalog.KNOWLEDGE_SEARCH -> {
                val query = args.str("query")
                val limit = args.int("limit") ?: 6
                val hits = knowledgeBaseManager.search(query, limit)
                val formatted = if (hits.isEmpty()) {
                    "No matching documents found in the Knowledge Base for '$query'."
                } else {
                    hits.joinToString("\n\n") { hit ->
                        "[Doc: ${hit.docTitle} | Chunk #${hit.chunkIndex}]\n${hit.text}"
                    }
                }
                ToolExecutionOutcome(
                    source = hits.firstOrNull()?.docTitle ?: "knowledge_base",
                    content = formatted.take(maxOutputChars),
                    success = true
                )
            }

            RoleToolCatalog.WORKSPACE_LIST -> {
                val records = workspaceManager.listFiles(projectId)
                val formatted = if (records.isEmpty()) {
                    "Project workspace '$projectId' is currently empty."
                } else {
                    records.joinToString("\n") { rec ->
                        "- ${rec.path} (v${rec.version}, ${rec.mime}, by ${rec.createdBy})"
                    }
                }
                ToolExecutionOutcome(
                    source = "workspace://$projectId",
                    content = formatted.take(maxOutputChars),
                    success = true
                )
            }

            RoleToolCatalog.WORKSPACE_READ -> {
                val path = args.str("path")
                val version = args.int("version")
                val bytes = workspaceManager.readFileBytes(projectId, path, version).getOrElse { ex ->
                    return ToolExecutionOutcome("workspace://$path", "Error: ${ex.message}", false)
                }
                val parsed = fileReaders.readBytes(path, null, bytes, context?.cacheDir)
                if (parsed.isSuccess) {
                    val res = parsed.getOrThrow()
                    val detail = buildString {
                        appendLine("Workspace File: $path (${res.mime})")
                        res.note?.let { appendLine("Note: $it") }
                        appendLine(res.text)
                    }.trim()
                    ToolExecutionOutcome(
                        source = "workspace://$projectId/$path",
                        content = detail.take(maxOutputChars),
                        success = true
                    )
                } else {
                    ToolExecutionOutcome(
                        source = "workspace://$path",
                        content = "Failed to parse workspace file '$path': ${parsed.exceptionOrNull()?.message}",
                        success = false
                    )
                }
            }

            RoleToolCatalog.FILE_READ -> {
                val pathOrUri = args.str("path").ifBlank { args.str("uri") }
                readProjectOrAttachmentFile(projectId, pathOrUri)
            }

            RoleToolCatalog.FILE_WRITE -> {
                val path = args.str("path")
                val content = args.str("content")
                val format = args.str("format").ifBlank { path.substringAfterLast('.', "txt") }

                val richResult = richFileHook.generateAndWrite(
                    projectId = projectId,
                    taskId = taskId,
                    relativePath = path,
                    format = format,
                    content = content,
                    createdBy = employee.id
                )
                if (richResult != null) {
                    return if (richResult.isSuccess) {
                        ToolExecutionOutcome(
                            source = "workspace://$projectId/$path",
                            content = richResult.getOrThrow().take(maxOutputChars),
                            success = true
                        )
                    } else {
                        ToolExecutionOutcome(
                            source = "workspace://$projectId/$path",
                            content = "File generation/validation error: ${richResult.exceptionOrNull()?.message}",
                            success = false
                        )
                    }
                }

                val mime = guessMimeFromExtension(path)
                val saved = workspaceManager.writeFile(
                    projectId = projectId,
                    taskId = taskId,
                    relativePath = path,
                    mime = mime,
                    bytes = content.toByteArray(StandardCharsets.UTF_8),
                    createdBy = employee.id
                )
                if (saved.isSuccess) {
                    val rec = saved.getOrThrow()
                    ToolExecutionOutcome(
                        source = "workspace://$projectId/${rec.path}",
                        content = "Saved ${rec.path} (v${rec.version}, ${rec.mime}, ${content.length} chars).",
                        success = true
                    )
                } else {
                    ToolExecutionOutcome(
                        source = "workspace://$projectId/$path",
                        content = "Write failed: ${saved.exceptionOrNull()?.message}",
                        success = false
                    )
                }
            }

            RoleToolCatalog.FILE_PATCH -> {
                val path = args.str("path")
                val oldText = args["old_text"]?.jsonPrimitive?.content.orEmpty()
                val newText = args["new_text"]?.jsonPrimitive?.content.orEmpty()
                require(path.isNotBlank() && oldText.isNotEmpty()) { "Missing 'path' or 'old_text' for file.patch." }
                val existingBytes = workspaceManager.readFileBytes(projectId, path).getOrElse { ex ->
                    return ToolExecutionOutcome("workspace://$path", "Patch error: ${ex.message}", false)
                }
                val current = String(existingBytes, StandardCharsets.UTF_8)
                val idx = current.indexOf(oldText)
                if (idx < 0) {
                    return ToolExecutionOutcome(
                        source = "workspace://$projectId/$path",
                        content = "Patch failed: 'old_text' was not found verbatim in $path.",
                        success = false
                    )
                }
                val updated = current.replaceFirst(oldText, newText)
                val saved = workspaceManager.writeFile(
                    projectId = projectId,
                    taskId = taskId,
                    relativePath = path,
                    mime = guessMimeFromExtension(path),
                    bytes = updated.toByteArray(StandardCharsets.UTF_8),
                    createdBy = employee.id
                ).getOrThrow()
                ToolExecutionOutcome(
                    source = "workspace://$projectId/${saved.path}",
                    content = "Patched ${saved.path} -> v${saved.version} (replaced ${oldText.length} chars with ${newText.length} chars).",
                    success = true
                )
            }

            RoleToolCatalog.FILE_SEARCH -> {
                val query = args.str("query")
                require(query.isNotBlank()) { "Missing 'query' for file.search." }
                val records = workspaceManager.listFiles(projectId)
                val matches = mutableListOf<String>()
                for (rec in records) {
                    val bytes = workspaceManager.readFileBytes(projectId, rec.path, rec.version).getOrNull() ?: continue
                    val text = runCatching { fileReaders.readBytes(rec.path, rec.mime, bytes, context?.cacheDir).getOrNull()?.text }.getOrNull()
                        ?: String(bytes, StandardCharsets.UTF_8)
                    val lines = text.lineSequence().mapIndexedNotNull { idx, line ->
                        if (line.contains(query, ignoreCase = true)) "  L${idx + 1}: ${line.take(180)}" else null
                    }.take(5).toList()
                    if (lines.isNotEmpty() || rec.path.contains(query, ignoreCase = true)) {
                        matches.add("File: ${rec.path} (v${rec.version})\n${lines.joinToString("\n")}")
                    }
                    if (matches.size >= 15) break
                }
                val summary = if (matches.isEmpty()) "No workspace matches found for '$query'." else matches.joinToString("\n\n")
                ToolExecutionOutcome(
                    source = "workspace://$projectId",
                    content = summary.take(maxOutputChars),
                    success = true
                )
            }

            RoleToolCatalog.DEVICE_LIST -> {
                val dft = deviceFileTools ?: return ToolExecutionOutcome("device", "Device file bridge not initialized.", false)
                val folder = args.str("folder").ifBlank { null }
                val subPath = args.str("path").ifBlank { null }
                val res = dft.listDirectory(folder, subPath)
                if (res.isSuccess) {
                    val items = res.getOrThrow()
                    val text = if (items.isEmpty()) "(Empty folder)" else items.joinToString("\n") {
                        val tag = if (it.isDirectory) "[DIR]" else "[FILE ${it.sizeBytes}B]"
                        "$tag ${it.name}"
                    }
                    ToolExecutionOutcome("device://${folder ?: "default"}", text.take(maxOutputChars), true)
                } else {
                    ToolExecutionOutcome("device", "Error: ${res.exceptionOrNull()?.message}", false)
                }
            }

            RoleToolCatalog.DEVICE_READ -> {
                val dft = deviceFileTools ?: return ToolExecutionOutcome("device", "Device file bridge not initialized.", false)
                val folder = args.str("folder").ifBlank { null }
                val path = args.str("path")
                val res = dft.readFile(folder, path)
                if (res.isSuccess) {
                    ToolExecutionOutcome("device://$path", res.getOrThrow().take(maxOutputChars), true)
                } else {
                    ToolExecutionOutcome("device://$path", "Error: ${res.exceptionOrNull()?.message}", false)
                }
            }

            RoleToolCatalog.DEVICE_WRITE -> {
                val dft = deviceFileTools ?: return ToolExecutionOutcome("device", "Device file bridge not initialized.", false)
                val folder = args.str("folder").ifBlank { null }
                val path = args.str("path")
                val content = args.str("content")
                ThreatScanner.scanText(content, ThreatScanner.Scope.CONTEXT)?.let { finding ->
                    return ToolExecutionOutcome("device://$path", "Blocked unsafe content write (${finding.patternId}): ${finding.detail}", false)
                }
                val requireApproval = database.storageDao().getSetting(KEY_REQUIRE_DEVICE_WRITE_APPROVAL) == "true"
                if (requireApproval) {
                    val approval = ApprovalEntity(
                        id = "appr_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        kind = ApprovalKind.DEVICE_WRITE,
                        refId = taskId,
                        status = ApprovalStatus.PENDING,
                        requestedAt = System.currentTimeMillis(),
                        decidedAt = null,
                        note = "Write device file '$path' (${content.length} chars) by ${employee.name}"
                    )
                    database.projectDao().upsertApproval(approval)
                    return ToolExecutionOutcome(
                        source = "approval://${approval.id}",
                        content = "Device write queued for Chairman approval (${approval.id}): $path",
                        success = true
                    )
                }
                val res = dft.writeFile(folder, path, content, guessMimeFromExtension(path))
                if (res.isSuccess) {
                    ToolExecutionOutcome("device://$path", res.getOrThrow(), true)
                } else {
                    ToolExecutionOutcome("device://$path", "Error: ${res.exceptionOrNull()?.message}", false)
                }
            }

            RoleToolCatalog.TODO_MANAGE -> {
                val op = args.str("operation").lowercase().ifBlank { "list" }
                val item = args.str("item")
                val doneFlag = args["done"]?.jsonPrimitive?.booleanOrNull ?: true
                val list = todoLists.getOrPut(taskId) { mutableListOf() }
                when (op) {
                    "add" -> if (item.isNotBlank()) list.add(item to false)
                    "complete" -> {
                        val idx = list.indexOfFirst { it.first.equals(item, ignoreCase = true) || it.first.contains(item, ignoreCase = true) }
                        if (idx >= 0) list[idx] = list[idx].first to doneFlag
                    }
                    "clear" -> list.clear()
                }
                val rendered = if (list.isEmpty()) "Checklist is empty." else list.mapIndexed { idx, (label, done) ->
                    "${idx + 1}. [${if (done) "x" else " "}] $label"
                }.joinToString("\n")
                ToolExecutionOutcome("todo://$taskId", rendered, true)
            }

            RoleToolCatalog.CALC_EVAL -> {
                val expr = args.str("expression")
                val evaluated = CalcTools.evalExpression(expr)
                if (evaluated.isSuccess) {
                    ToolExecutionOutcome(
                        source = "calc.eval",
                        content = "$expr = ${evaluated.getOrThrow()}",
                        success = true
                    )
                } else {
                    ToolExecutionOutcome(
                        source = "calc.eval",
                        content = "Calculation error: ${evaluated.exceptionOrNull()?.message}",
                        success = false
                    )
                }
            }

            RoleToolCatalog.CALC_STATS -> {
                val operation = args.str("operation").lowercase().ifBlank { "summary" }
                when (operation) {
                    "group_sum" -> {
                        val csv = args.str("csv")
                        val groupCol = args.str("group_column")
                        val valCol = args.str("value_column")
                        val sums = CalcTools.groupSumCsv(csv, groupCol, valCol)
                        ToolExecutionOutcome(
                            source = "calc.stats",
                            content = "Group sums ($groupCol -> $valCol): ${json.encodeToString(sums)}",
                            success = true
                        )
                    }
                    "convert" -> {
                        val value = args["value"]?.jsonPrimitive?.doubleOrNull
                            ?: throw IllegalArgumentException("Missing numeric 'value'")
                        val fromU = args.str("from_unit")
                        val toU = args.str("to_unit")
                        val res = CalcTools.convertUnit(value, fromU, toU).getOrThrow()
                        ToolExecutionOutcome(
                            source = "calc.stats",
                            content = "$value $fromU = $res $toU",
                            success = true
                        )
                    }
                    else -> {
                        val numbers = args["values"]?.jsonArray?.mapNotNull {
                            it.jsonPrimitive.doubleOrNull
                        }.orEmpty()
                        val stats = CalcTools.computeStats(numbers)
                        ToolExecutionOutcome(
                            source = "calc.stats",
                            content = "Statistics: ${json.encodeToString(stats)}",
                            success = true
                        )
                    }
                }
            }

            RoleToolCatalog.MEDIA_VIDEO -> {
                val prompt = args.str("prompt")
                val title = args.str("title").ifBlank { "Project Video Deliverable" }
                val duration = args.int("duration_seconds") ?: 30
                val richRes = richFileHook.handleVideoTool(
                    projectId = projectId,
                    taskId = taskId,
                    prompt = prompt,
                    title = title,
                    durationSeconds = duration,
                    createdBy = employee.id
                )
                if (richRes != null) {
                    if (richRes.isSuccess) {
                        ToolExecutionOutcome("media.video", richRes.getOrThrow(), true)
                    } else {
                        ToolExecutionOutcome("media.video", "Video error: ${richRes.exceptionOrNull()?.message}", false)
                    }
                } else {
                    ToolExecutionOutcome(
                        source = "media.video",
                        content = "Video generator / storyboard packager is wired in Phase 5A.",
                        success = false
                    )
                }
            }

            RoleToolCatalog.ORG_PROPOSE_HIRE -> {
                val roleTitle = args.str("title")
                val reason = args.str("reason")
                val approval = ApprovalEntity(
                    id = "appr_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    kind = ApprovalKind.EXTERNAL_ACTION,
                    refId = taskId,
                    status = ApprovalStatus.PENDING,
                    requestedAt = System.currentTimeMillis(),
                    decidedAt = null,
                    note = "Hire proposal from ${employee.name}: $roleTitle — $reason"
                )
                database.projectDao().upsertApproval(approval)
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = employee.id,
                        action = "HIRE_PROPOSED",
                        detail = "Proposed hire '$roleTitle' (Approval ${approval.id})",
                        createdAt = System.currentTimeMillis()
                    )
                )
                ToolExecutionOutcome(
                    source = "approval://${approval.id}",
                    content = "Hire proposal queued for Chairman approval (${approval.id}): $roleTitle",
                    success = true
                )
            }

            RoleToolCatalog.PROJECT_CHANGE_REQUEST -> {
                val description = args.str("description")
                val impactSummary = args.str("impact_summary").ifBlank { "Scope/timeline adjustment requested by ${employee.name}" }
                val crId = "cr_${UUID.randomUUID().toString().take(8)}"
                val now = System.currentTimeMillis()
                val impact = ChangeRequestImpactDto(summary = impactSummary)
                database.projectDao().upsertChangeRequest(
                    ChangeRequestEntity(
                        id = crId,
                        projectId = projectId,
                        description = description,
                        impactJson = json.encodeToString(impact),
                        status = ApprovalStatus.PENDING,
                        createdAt = now
                    )
                )
                database.projectDao().upsertApproval(
                    ApprovalEntity(
                        id = "appr_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        kind = ApprovalKind.CHANGE_REQUEST,
                        refId = crId,
                        status = ApprovalStatus.PENDING,
                        requestedAt = now,
                        decidedAt = null,
                        note = description
                    )
                )
                ToolExecutionOutcome(
                    source = "change_request://$crId",
                    content = "Change Request $crId submitted for Chairman approval.",
                    success = true
                )
            }

            else -> ToolExecutionOutcome(
                source = "tool_registry",
                content = "Unknown tool '$toolName'.",
                success = false
            )
        }
    }

    private suspend fun readProjectOrAttachmentFile(
        projectId: String,
        pathOrUri: String
    ): ToolExecutionOutcome {
        require(pathOrUri.isNotBlank()) { "Missing 'path' or 'uri' argument for file.read." }
        val wsAttempt = workspaceManager.readFileBytes(projectId, pathOrUri)
        if (wsAttempt.isSuccess) {
            val bytes = wsAttempt.getOrThrow()
            val parsed = fileReaders.readBytes(pathOrUri, null, bytes, context?.cacheDir).getOrThrow()
            return ToolExecutionOutcome(
                source = "workspace://$projectId/$pathOrUri",
                content = parsed.text.take(maxOutputChars),
                success = true
            )
        }

        val attachments = database.storageDao().observeAttachments(projectId).first()
        val matchingAtt = attachments.firstOrNull {
            it.uri == pathOrUri || it.uri.endsWith("/$pathOrUri") || it.id == pathOrUri
        }
        if (matchingAtt != null) {
            val bytes = readAttachmentBytes(matchingAtt.uri)
                ?: return ToolExecutionOutcome("attachment://${matchingAtt.id}", "Unable to open attachment URI '${matchingAtt.uri}'.", false)
            val parsed = fileReaders.readBytes(matchingAtt.uri, matchingAtt.mime, bytes, context?.cacheDir).getOrThrow()
            return ToolExecutionOutcome(
                source = matchingAtt.uri,
                content = parsed.text.take(maxOutputChars),
                success = true
            )
        }

        return ToolExecutionOutcome(
            source = pathOrUri,
            content = "File '$pathOrUri' not found in project workspace or registered project attachments.",
            success = false
        )
    }

    private fun readAttachmentBytes(uriString: String): ByteArray? {
        val ctx = context
        if (uriString.startsWith("content://") && ctx != null) {
            return runCatching {
                ctx.contentResolver?.openInputStream(Uri.parse(uriString))?.use { it.readBytes() }
            }.getOrNull()
        }
        if (uriString.startsWith("file:")) {
            val file = runCatching { File(java.net.URI(uriString)) }.getOrNull()
                ?: runCatching { File(Uri.parse(uriString).path ?: return null) }.getOrNull()
            return if (file != null && file.exists() && file.isFile) file.readBytes() else null
        }
        val direct = File(uriString)
        return if (direct.exists() && direct.isFile) direct.readBytes() else null
    }

    private fun parseAllowedTools(rawJson: String): Set<String> =
        runCatching { json.decodeFromString<List<String>>(rawJson).toSet() }
            .getOrDefault(emptySet())

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content?.trim().orEmpty()

    private fun JsonObject.int(key: String): Int? =
        this[key]?.jsonPrimitive?.intOrNull

    private fun guessMimeFromExtension(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "csv" -> "text/csv"
        "md" -> "text/markdown"
        "html", "htm" -> "text/html"
        "json" -> "application/json"
        "xml" -> "text/xml"
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "png" -> "image/png"
        "zip" -> "application/zip"
        else -> "text/plain"
    }

    companion object {
        const val KEY_HERMES_BRAIN_ENABLED = "hermes_brain_enabled"
        const val KEY_TERMUX_ENABLED = "hermes_termux_enabled"
        const val KEY_REQUIRE_DEVICE_WRITE_APPROVAL = "hermes_require_device_write_approval"

        val ALL_TOOL_SPECS: List<ToolSpec> = listOf(
            ToolSpec(
                name = RoleToolCatalog.WEB_SEARCH,
                description = "Search the public web for up-to-date facts and URLs.",
                jsonSchema = """{"type":"object","properties":{"query":{"type":"string"},"max_results":{"type":"integer"}},"required":["query"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.WEB_READ,
                description = "Read and extract clean text from a public http(s) URL.",
                jsonSchema = """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.FILE_READ,
                description = "Read and parse a project attachment or workspace file (PDF, DOCX, XLSX, CSV, JSON, XML, KML/KMZ, ZIP, TXT, Image).",
                jsonSchema = """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.FILE_WRITE,
                description = "Write and validate a deliverable or artifact into the versioned project workspace.",
                jsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"},"format":{"type":"string"}},"required":["path","content"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.FILE_PATCH,
                description = "Apply a targeted search-and-replace patch to an existing project workspace text file.",
                jsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"old_text":{"type":"string"},"new_text":{"type":"string"}},"required":["path","old_text","new_text"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.FILE_SEARCH,
                description = "Search file names and contents across the current project workspace.",
                jsonSchema = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.WORKSPACE_LIST,
                description = "List all versioned files created in the current project workspace.",
                jsonSchema = """{"type":"object","properties":{}}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.WORKSPACE_READ,
                description = "Read a specific versioned file produced by an upstream task in this project workspace.",
                jsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"version":{"type":"integer"}},"required":["path"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.DEVICE_LIST,
                description = "List files and directories inside a Chairman-mounted phone folder (SAF).",
                jsonSchema = """{"type":"object","properties":{"folder":{"type":"string"},"path":{"type":"string"}}}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.DEVICE_READ,
                description = "Read a text/code/config file inside a Chairman-mounted phone folder.",
                jsonSchema = """{"type":"object","properties":{"folder":{"type":"string"},"path":{"type":"string"}},"required":["path"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.DEVICE_WRITE,
                description = "Write a file into a Chairman-mounted writable phone folder.",
                jsonSchema = """{"type":"object","properties":{"folder":{"type":"string"},"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.KNOWLEDGE_SEARCH,
                description = "Full-text search across Chairman-uploaded company knowledge documents.",
                jsonSchema = """{"type":"object","properties":{"query":{"type":"string"},"limit":{"type":"integer"}},"required":["query"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.MEMORY_READ,
                description = "Read Hermes curated memory (MEMORY and USER profile) entries.",
                jsonSchema = """{"type":"object","properties":{"target":{"type":"string","enum":["memory","user","all"]}}}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.MEMORY_WRITE,
                description = "Add, replace, or remove a durable curated fact in MEMORY or USER profile.",
                jsonSchema = """{"type":"object","properties":{"action":{"type":"string","enum":["add","replace","remove"]},"target":{"type":"string","enum":["memory","user"]},"content":{"type":"string"},"old_text":{"type":"string"}},"required":["action","target"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.SESSION_SEARCH,
                description = "Full-text search across previous projects and conversations with concise summary.",
                jsonSchema = """{"type":"object","properties":{"query":{"type":"string"},"limit":{"type":"integer"}},"required":["query"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.SKILL_LIST,
                description = "List available SKILL.md reusable playbooks (optionally filtered by category).",
                jsonSchema = """{"type":"object","properties":{"category":{"type":"string"}}}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.SKILL_READ,
                description = "Load the full SKILL.md instructions for a named skill.",
                jsonSchema = """{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.SKILL_VIEW,
                description = "View the full SKILL.md body and recent reliability warnings for a named skill.",
                jsonSchema = """{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.SKILL_PATCH,
                description = "Patch a specific snippet inside an existing skill playbook and save the prior version for rollback.",
                jsonSchema = """{"type":"object","properties":{"name":{"type":"string"},"find":{"type":"string"},"replace":{"type":"string"},"reason":{"type":"string"}},"required":["name","find","replace"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.SKILL_CREATE,
                description = "Create a new validated SKILL.md playbook with steps and verification.",
                jsonSchema = """{"type":"object","properties":{"name":{"type":"string"},"description":{"type":"string"},"category":{"type":"string"},"markdown_body":{"type":"string"}},"required":["name","description","markdown_body"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.SKILL_MANAGE,
                description = "Create or patch a reusable SKILL.md playbook after verifying a procedure.",
                jsonSchema = """{"type":"object","properties":{"action":{"type":"string","enum":["create","patch","toggle"]},"name":{"type":"string"},"description":{"type":"string"},"category":{"type":"string"},"markdown_body":{"type":"string"}},"required":["action","name"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.DELEGATE_TASK,
                description = "Delegate isolated parallel sub-agents (agent_type: explore=read-only <=400 words, plan=read-only planner, general=full worker minus delegate) and return only their final reports.",
                jsonSchema = """{"type":"object","properties":{"tasks":{"type":"array","items":{"type":"object","properties":{"title":{"type":"string"},"goal":{"type":"string"},"employee_id":{"type":"string"},"agent_type":{"type":"string","enum":["explore","plan","general"]}},"required":["title","goal"]}}},"required":["tasks"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.CRON_MANAGE,
                description = "Schedule, list, or pause recurring WorkManager automations.",
                jsonSchema = """{"type":"object","properties":{"action":{"type":"string","enum":["create","list","toggle"]},"title":{"type":"string"},"prompt":{"type":"string"},"interval_hours":{"type":"integer"},"delivery_target":{"type":"string"},"id":{"type":"string"}},"required":["action"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.TERMUX_EXEC,
                description = "Execute a shell/tool command inside Termux or configured Hermes remote bridge (requires Chairman enablement/approval).",
                jsonSchema = """{"type":"object","properties":{"command":{"type":"string"},"workdir":{"type":"string"},"reason":{"type":"string"}},"required":["command"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.TODO_MANAGE,
                description = "Manage per-task step checklist items (add, complete, list, clear).",
                jsonSchema = """{"type":"object","properties":{"operation":{"type":"string","enum":["add","complete","list","clear"]},"item":{"type":"string"},"done":{"type":"boolean"}},"required":["operation"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.CALC_EVAL,
                description = "Evaluate a mathematical formula accurately using exp4j.",
                jsonSchema = """{"type":"object","properties":{"expression":{"type":"string"}},"required":["expression"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.CALC_STATS,
                description = "Run statistical summary, CSV group_sum, or unit conversion.",
                jsonSchema = """{"type":"object","properties":{"operation":{"type":"string","enum":["summary","group_sum","convert"]},"values":{"type":"array","items":{"type":"number"}},"csv":{"type":"string"},"group_column":{"type":"string"},"value_column":{"type":"string"},"value":{"type":"number"},"from_unit":{"type":"string"},"to_unit":{"type":"string"}},"required":["operation"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.MEDIA_VIDEO,
                description = "Generate a video via configured VideoProvider or a labeled storyboard production package.",
                jsonSchema = """{"type":"object","properties":{"title":{"type":"string"},"prompt":{"type":"string"},"duration_seconds":{"type":"integer"}},"required":["prompt"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.ORG_PROPOSE_HIRE,
                description = "Propose hiring a new specialist (queues an Approval request for the Chairman).",
                jsonSchema = """{"type":"object","properties":{"title":{"type":"string"},"reason":{"type":"string"}},"required":["title","reason"]}"""
            ),
            ToolSpec(
                name = RoleToolCatalog.PROJECT_CHANGE_REQUEST,
                description = "Submit a formal Change Request for a locked project plan.",
                jsonSchema = """{"type":"object","properties":{"description":{"type":"string"},"impact_summary":{"type":"string"}},"required":["description"]}"""
            )
        )
    }
}
