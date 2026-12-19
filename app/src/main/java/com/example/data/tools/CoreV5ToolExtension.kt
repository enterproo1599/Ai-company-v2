package com.example.data.tools

import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.ExecutionBackendRouter
import com.example.domain.engine.JobHandle
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ToolSpec
import com.example.domain.safety.SafetyMode
import com.example.domain.safety.SafetyPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Registers and executes core v5 parity tools:
 * - shell.exec, shell.start, shell.read, shell.kill
 * - code.run (python | node | bash)
 * - file.edit, file.multi_edit, file.glob, file.grep
 * - http.request (SSRF-guarded)
 * - doc.create (invokes real RichFileWriteHook binary generators)
 */
class CoreV5ToolExtension(
    private val workspaceRoot: File,
    private val backendRouter: ExecutionBackendRouter,
    private val httpClient: OkHttpClient,
    private val richFileHook: RichFileWriteHook,
    private val safetyModeProvider: suspend () -> SafetyMode = { SafetyMode.AUTO },
    private val workspaceCheckpointManager: com.example.domain.engine.WorkspaceCheckpointManager? = null
) : HermesToolExtension {

    private val fileTools = FilePatchAndSearchTools(workspaceRoot)

    override suspend fun getDynamicMcpToolSpecs(): List<ToolSpec> = TOOL_SPECS

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        return when (toolName) {
            "shell.exec", "termux.exec" -> executeShell(projectId, args)
            "shell.start" -> startShellJob(projectId, args)
            "shell.read" -> readShellJob(args)
            "shell.kill" -> killShellJob(args)
            "code.run" -> runCodeSnippet(projectId, args)
            "file.edit" -> fileTools.editExactUnique(projectId, args)
            "file.multi_edit" -> fileTools.multiEdit(projectId, args)
            "file.glob" -> fileTools.glob(projectId, args)
            "file.grep" -> fileTools.grep(projectId, args)
            "http.request" -> executeHttpRequest(projectId, args)
            "doc.create" -> createRichDocument(projectId, taskId, employee.id, args)
            "workspace.rewind" -> rewindWorkspace(projectId, args)
            else -> null
        }
    }

    private suspend fun executeShell(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val cmd = (args["command"] as? JsonPrimitive)?.content
            ?: (args["cmd"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("shell.exec", "Missing required 'command'.", false)
        val timeoutS = ((args["timeout_s"] as? JsonPrimitive)?.intOrNull ?: 120).coerceIn(1, 600)
        val decision = SafetyPolicy.evaluateCommand(cmd, safetyModeProvider())
        if (decision.denied) {
            return ToolExecutionOutcome("safety_policy", "Denied: ${decision.reason}", false)
        }
        val backend = backendRouter.activeBackend()
        val cwd = File(workspaceRoot, "projects/$projectId").apply { mkdirs() }
        val result = backend.exec(cmd, cwd, timeoutS)
        val text = buildString {
            appendLine("backend: ${result.backend} | exit_code: ${result.exitCode} | duration_ms: ${result.durationMs}${if (result.timedOut) " | TIMED_OUT" else ""}")
            if (result.stdout.isNotBlank()) {
                appendLine("--- stdout ---")
                appendLine(result.stdout)
            }
            if (result.stderr.isNotBlank()) {
                appendLine("--- stderr ---")
                appendLine(result.stderr)
            }
        }.trim()
        return ToolExecutionOutcome(
            source = result.backend,
            content = OutputCapSupport.capWithOffload(text, workspaceRoot, projectId, "shell.exec"),
            success = result.exitCode == 0 && !result.timedOut
        )
    }

    private suspend fun startShellJob(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val cmd = (args["command"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("shell.start", "Missing required 'command'.", false)
        val decision = SafetyPolicy.evaluateCommand(cmd, safetyModeProvider())
        if (decision.denied) {
            return ToolExecutionOutcome("safety_policy", "Denied: ${decision.reason}", false)
        }
        val backend = backendRouter.activeBackend()
        val cwd = File(workspaceRoot, "projects/$projectId").apply { mkdirs() }
        val started = backend.startJob(cmd, cwd)
        return started.fold(
            onSuccess = { handle ->
                ToolExecutionOutcome(handle.backend, "Started job_id=${handle.jobId} on ${handle.backend}. Poll with shell.read.", true)
            },
            onFailure = { ex ->
                ToolExecutionOutcome(backend.backendName, "shell.start unavailable: ${ex.message}", false)
            }
        )
    }

    private suspend fun readShellJob(args: JsonObject): ToolExecutionOutcome {
        val jobId = (args["job_id"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("shell.read", "Missing 'job_id'.", false)
        val since = ((args["since"] as? JsonPrimitive)?.intOrNull ?: 0).coerceAtLeast(0)
        val backend = backendRouter.activeBackend()
        return backend.readJob(JobHandle(jobId, backend.backendName), since).fold(
            onSuccess = { chunk ->
                val text = "job_id=${chunk.jobId} done=${chunk.done} exit_code=${chunk.exitCode} next_offset=${chunk.nextOffset}\n${chunk.chunk}"
                ToolExecutionOutcome(backend.backendName, text, true)
            },
            onFailure = { ex -> ToolExecutionOutcome(backend.backendName, "shell.read failed: ${ex.message}", false) }
        )
    }

    private suspend fun killShellJob(args: JsonObject): ToolExecutionOutcome {
        val jobId = (args["job_id"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("shell.kill", "Missing 'job_id'.", false)
        val backend = backendRouter.activeBackend()
        return backend.killJob(JobHandle(jobId, backend.backendName)).fold(
            onSuccess = { ok -> ToolExecutionOutcome(backend.backendName, "job_id=$jobId killed=$ok", ok) },
            onFailure = { ex -> ToolExecutionOutcome(backend.backendName, "shell.kill failed: ${ex.message}", false) }
        )
    }

    private suspend fun runCodeSnippet(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val language = (args["language"] as? JsonPrimitive)?.content?.trim()?.lowercase() ?: "python"
        val code = (args["code"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("code.run", "Missing required 'code'.", false)
        val timeoutS = ((args["timeout_s"] as? JsonPrimitive)?.intOrNull ?: 60).coerceIn(1, 300)
        val ext = when (language) {
            "python", "py" -> "py"
            "node", "js", "javascript" -> "js"
            "bash", "sh" -> "sh"
            else -> return ToolExecutionOutcome("code.run", "Unsupported language '$language'. Use python, node, or bash.", false)
        }
        val backend = backendRouter.activeBackend()
        val scriptDir = File(workspaceRoot, "projects/$projectId/.code_runs").apply { mkdirs() }
        val scriptFile = File(scriptDir, "run_${UUID.randomUUID().toString().take(8)}.$ext")
        scriptFile.writeText(code)
        val cmd = when (ext) {
            "py" -> "python3 '${scriptFile.absolutePath}'"
            "js" -> "node '${scriptFile.absolutePath}'"
            else -> "sh '${scriptFile.absolutePath}'"
        }
        val result = backend.exec(cmd, File(workspaceRoot, "projects/$projectId"), timeoutS)
        val output = buildString {
            appendLine("language=$language backend=${result.backend} exit_code=${result.exitCode} duration_ms=${result.durationMs}")
            if (result.stdout.isNotBlank()) appendLine(result.stdout)
            if (result.stderr.isNotBlank()) {
                appendLine("--- stderr ---")
                appendLine(result.stderr)
            }
            if (result.exitCode != 0 && backend.backendName == "internal_sandbox" && (ext == "py" || ext == "js")) {
                val missingBin = if (ext == "py") "python3" else "node"
                appendLine("Missing runtime: '$missingBin' is not installed in Android internal_sandbox. Install in Termux (pkg install -y python git nodejs) or configure a Remote Runner.")
            }
        }.trim()
        return ToolExecutionOutcome(result.backend, OutputCapSupport.capWithOffload(output, workspaceRoot, projectId, "code.run"), result.exitCode == 0)
    }

    private suspend fun rewindWorkspace(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val mgr = workspaceCheckpointManager
            ?: return ToolExecutionOutcome("workspace.rewind", "WorkspaceCheckpointManager is not configured.", false)
        val action = (args["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
        val cpId = (args["checkpoint_id"] as? JsonPrimitive)?.content?.trim()
        if (action == "list" || cpId.isNullOrBlank()) {
            val list = mgr.listCheckpoints(projectId)
            val body = if (list.isEmpty()) "No workspace checkpoints found." else list.joinToString("\n") {
                "${it.id} [${it.method}] ${it.label}"
            }
            return ToolExecutionOutcome("workspace.rewind", body, true)
        }
        val backend = backendRouter.activeBackend(projectId)
        if (action == "diff") {
            return mgr.diffSinceCheckpoint(projectId, cpId, backend).fold(
                onSuccess = { diff ->
                    val out = "${diff.summary}\n${diff.unifiedDiff}".trim()
                    ToolExecutionOutcome("workspace.rewind", OutputCapSupport.capWithOffload(out, workspaceRoot, projectId, "workspace.rewind"), true)
                },
                onFailure = { ex -> ToolExecutionOutcome("workspace.rewind", "Diff failed: ${ex.message}", false) }
            )
        }
        return mgr.rewind(projectId, cpId, backend).fold(
            onSuccess = { msg -> ToolExecutionOutcome("workspace.rewind", msg, true) },
            onFailure = { ex -> ToolExecutionOutcome("workspace.rewind", "Rewind failed: ${ex.message}", false) }
        )
    }

    private suspend fun executeHttpRequest(projectId: String, args: JsonObject): ToolExecutionOutcome = withContext(Dispatchers.IO) {
        val url = (args["url"] as? JsonPrimitive)?.content?.trim()
            ?: return@withContext ToolExecutionOutcome("http.request", "Missing required 'url'.", false)
        val method = ((args["method"] as? JsonPrimitive)?.content ?: "GET").uppercase()
        val body = (args["body"] as? JsonPrimitive)?.content
        val status = ProviderUrlValidator.validateBaseUrl(url)
        if (status != UrlValidationStatus.VALID_HTTPS && status != UrlValidationStatus.LOCAL_CLEARTEXT_WARNING) {
            return@withContext ToolExecutionOutcome("http.request", "Blocked by ProviderUrlValidator ($status): $url", false)
        }
        val parsedHost = url.toHttpUrlOrNull()?.host
        if (parsedHost != null && ProviderUrlValidator.isLoopbackOrPrivateHost(parsedHost) &&
            (args["allow_local"] as? JsonPrimitive)?.content?.equals("true", ignoreCase = true) != true
        ) {
            return@withContext ToolExecutionOutcome("http.request", "SSRF guard blocked private/loopback host '$parsedHost'. Pass allow_local=true only for local sidecar checks.", false)
        }
        runCatching {
            val builder = Request.Builder().url(url)
            (args["headers"] as? JsonObject)?.forEach { (k, v) ->
                (v as? JsonPrimitive)?.content?.let { builder.header(k, it) }
            }
            val reqBody = when (method) {
                "GET", "HEAD" -> null
                else -> (body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType())
            }
            builder.method(method, reqBody)
            val client = httpClient.newBuilder()
                .callTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
            client.newCall(builder.build()).execute().use { resp ->
                val respBody = resp.body?.string().orEmpty()
                val text = "HTTP ${resp.code} ${resp.message}\nURL: $url\n\n$respBody"
                ToolExecutionOutcome(
                    url,
                    OutputCapSupport.capWithOffload(text, workspaceRoot, projectId, "http.request"),
                    resp.isSuccessful
                )
            }
        }.getOrElse { ex ->
            ToolExecutionOutcome("http.request", "HTTP request failed: ${ex.message}", false)
        }
    }

    private suspend fun createRichDocument(
        projectId: String,
        taskId: String,
        createdBy: String,
        args: JsonObject
    ): ToolExecutionOutcome {
        val format = ((args["type"] as? JsonPrimitive)?.content
            ?: (args["format"] as? JsonPrimitive)?.content
            ?: "markdown").trim().lowercase()
        val filename = (args["path"] as? JsonPrimitive)?.content
            ?: (args["filename"] as? JsonPrimitive)?.content
            ?: "deliverable.$format"
        val content = (args["content"] as? JsonPrimitive)?.content
            ?: (args["spec"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("doc.create", "Missing 'content' or 'spec'.", false)
        val result = richFileHook.generateAndWrite(projectId, taskId, filename, format, content, createdBy)
            ?: return ToolExecutionOutcome("doc.create", "Rich document generator unavailable for format '$format'.", false)
        return result.fold(
            onSuccess = { msg -> ToolExecutionOutcome("doc.create", msg, true) },
            onFailure = { ex -> ToolExecutionOutcome("doc.create", "Document generation failed: ${ex.message}", false) }
        )
    }

    companion object {
        val TOOL_SPECS: List<ToolSpec> = listOf(
            ToolSpec("shell.exec", "Run a shell command with real exit code and bounded timeout (1-600s) via active ExecutionBackend.", """{"type":"object","properties":{"command":{"type":"string"},"timeout_s":{"type":"integer"}},"required":["command"]}"""),
            ToolSpec("shell.start", "Start a background command job on the Termux HTTP sidecar and return job_id.", """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}"""),
            ToolSpec("shell.read", "Read incremental output from a background shell job.", """{"type":"object","properties":{"job_id":{"type":"string"},"since":{"type":"integer"}},"required":["job_id"]}"""),
            ToolSpec("shell.kill", "Kill a running background shell job by job_id.", """{"type":"object","properties":{"job_id":{"type":"string"}},"required":["job_id"]}"""),
            ToolSpec("code.run", "Execute python, node, or bash snippet via ExecutionBackend and return real stdout/stderr/exit code.", """{"type":"object","properties":{"language":{"type":"string","enum":["python","node","bash"]},"code":{"type":"string"},"timeout_s":{"type":"integer"}},"required":["language","code"]}"""),
            ToolSpec("file.edit", "Replace an exact unique string match in a workspace file.", """{"type":"object","properties":{"path":{"type":"string"},"old_string":{"type":"string"},"new_string":{"type":"string"}},"required":["path","old_string","new_string"]}"""),
            ToolSpec("file.multi_edit", "Apply multiple atomic exact-match edits to a workspace file.", """{"type":"object","properties":{"path":{"type":"string"},"edits":{"type":"array","items":{"type":"object"}}},"required":["path","edits"]}"""),
            ToolSpec("file.glob", "Find files inside the project workspace matching a glob pattern (e.g. **/*.csv).", """{"type":"object","properties":{"pattern":{"type":"string"}},"required":["pattern"]}"""),
            ToolSpec("file.grep", "Regex search across project workspace files with optional context lines.", """{"type":"object","properties":{"pattern":{"type":"string"},"context":{"type":"integer"}},"required":["pattern"]}"""),
            ToolSpec("http.request", "Execute an SSRF-guarded HTTP request (GET/POST/PUT/DELETE) and return status + body.", """{"type":"object","properties":{"method":{"type":"string"},"url":{"type":"string"},"headers":{"type":"object"},"body":{"type":"string"}},"required":["url"]}"""),
            ToolSpec("doc.create", "Generate and validate a real deliverable document (pdf, docx, xlsx, chart, csv, html, md, zip).", """{"type":"object","properties":{"type":{"type":"string"},"path":{"type":"string"},"content":{"type":"string"}},"required":["type","content"]}"""),
            ToolSpec("workspace.rewind", "List checkpoints, inspect workspace diff, or rewind project files to a saved checkpoint.", """{"type":"object","properties":{"action":{"type":"string","enum":["list","diff","rewind"]},"checkpoint_id":{"type":"string"}},"required":[]}""")
        )
    }
}
