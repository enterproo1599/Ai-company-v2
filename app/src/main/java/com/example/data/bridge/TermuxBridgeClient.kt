// Ported/adapted from NousResearch/hermes-agent gateway/platforms/api_server.py, acp_adapter/server.py,
// and approval/ (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.data.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.KeyVault
import com.example.data.security.ThreatScanner
import com.example.data.tools.HermesToolExtension
import com.example.data.tools.RoleScopedToolExecutor
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.RoleToolCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/**
 * Dual-mode Termux & Hermes Loopback/Remote Bridge:
 * 1) Mode `TERMUX_INTENT`: launches `com.termux.RUN_COMMAND` with Chairman allowlist + approval gate.
 * 2) Mode `HTTP_BRIDGE`: talks JSON over HTTP/HTTPS to Hermes API server / ACP sidecar on Termux or remote host.
 */
class TermuxBridgeClient(
    private val context: Context?,
    private val database: AppDatabase,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val operationRecorder: OperationEventRecorder? = null
) : HermesToolExtension {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private var internalTerminalProvider: (() -> com.example.domain.engine.CommandTerminalEngine)? = null

    fun setInternalTerminalProvider(provider: () -> com.example.domain.engine.CommandTerminalEngine) {
        internalTerminalProvider = provider
    }

    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val TERMUX_SERVICE_ACTION = "com.termux.RUN_COMMAND"
        const val TERMUX_SERVICE_CLASS = "com.termux.app.RunCommandService"

        const val KEY_TERMUX_MODE = "hermes_termux_mode" // INTERNAL, TERMUX_INTENT, HTTP_BRIDGE
        const val KEY_BRIDGE_URL = "hermes_bridge_url"
        const val KEY_TERMUX_ALLOWLIST = "hermes_termux_allowlist"
        const val KEY_TERMUX_REQUIRE_APPROVAL = "hermes_termux_require_approval"
        const val KEY_TERMUX_WORKDIR = "hermes_termux_workdir"
        const val ALIAS_BRIDGE_TOKEN = "hermes_bridge_auth_token"

        const val DEFAULT_BRIDGE_URL = "http://127.0.0.1:8642"
        const val DEFAULT_ALLOWLIST = "ls,pwd,cat,head,tail,wc,python3,hermes,git status,echo,uname"
        const val DEFAULT_WORKDIR = "/data/data/com.termux/files/home"
    }

    fun isTermuxInstalled(): Boolean {
        val ctx = context ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun buildTermuxSetupCommands(): String = """
        # 1) Enable external app commands in Termux:
        mkdir -p ~/.termux && echo "allow-external-apps=true" >> ~/.termux/termux.properties && termux-reload-settings
        # 2) Optional: install Python & Hermes Agent sidecar in Termux:
        pkg update -y && pkg install -y python git curl && pip install -U pip
    """.trimIndent()

    suspend fun testBridgeConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val mode = database.storageDao().getSetting(KEY_TERMUX_MODE)?.ifBlank { null } ?: "TERMUX_INTENT"
            if (mode == "TERMUX_INTENT") {
                val installed = isTermuxInstalled()
                if (!installed) {
                    throw IllegalStateException("Termux ($TERMUX_PACKAGE) is not installed on this device.")
                }
                return@runCatching "Termux package detected on device (com.termux). Ensure allow-external-apps=true in ~/.termux/termux.properties."
            }
            val baseUrl = (database.storageDao().getSetting(KEY_BRIDGE_URL)?.ifBlank { null } ?: DEFAULT_BRIDGE_URL).trimEnd('/')
            val token = keyVault.getKey(ALIAS_BRIDGE_TOKEN)
            val req = Request.Builder()
                .url("$baseUrl/health")
                .apply {
                    if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
                }
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Bridge returned HTTP ${resp.code}: ${body.take(180)}")
                }
                "Hermes Bridge reachable at $baseUrl (${body.take(120).ifBlank { "OK" }})"
            }
        }
    }

    suspend fun sendBridgePrompt(prompt: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = (database.storageDao().getSetting(KEY_BRIDGE_URL)?.ifBlank { null } ?: DEFAULT_BRIDGE_URL).trimEnd('/')
            val token = keyVault.getKey(ALIAS_BRIDGE_TOKEN)
            val payload = buildJsonObject {
                put("model", "hermes-agent")
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", prompt)
                    })
                })
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/v1/chat/completions")
                .post(payload.toRequestBody(jsonMedia))
                .apply {
                    if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
                }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Bridge HTTP ${resp.code}: ${body.take(240)}")
                }
                val parsed = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                val text = parsed?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.content
                text ?: body
            }
        }
    }

    suspend fun executeCommand(
        projectId: String,
        taskId: String,
        employeeId: String,
        employeeName: String,
        command: String,
        workdir: String? = null,
        bypassApprovalGate: Boolean = false,
        modeOverride: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(command.isNotBlank()) { "Command cannot be empty." }
            val enabled = database.storageDao().getSetting(RoleScopedToolExecutor.KEY_TERMUX_ENABLED) != "false"
            require(enabled) { "Termux / Bridge execution is disabled in Settings." }

            ThreatScanner.scanShellCommand(command)?.let { finding ->
                operationRecorder?.recordInstant(
                    category = "TERMUX",
                    projectId = projectId,
                    taskId = taskId,
                    employeeId = employeeId,
                    title = "Blocked dangerous command (${finding.patternId})",
                    detail = command.take(200),
                    status = "FAILED"
                )
                throw SecurityException("Command rejected by ThreatScanner (${finding.patternId}): ${finding.detail}")
            }

            val mode = modeOverride?.takeIf { it.isNotBlank() }
                ?: database.storageDao().getSetting(KEY_TERMUX_MODE)?.ifBlank { null }
                ?: "INTERNAL"
            val effectiveWorkdir = workdir?.takeIf { it.isNotBlank() }
                ?: database.storageDao().getSetting(KEY_TERMUX_WORKDIR)?.ifBlank { null }
                ?: DEFAULT_WORKDIR

            val allowlistRaw = database.storageDao().getSetting(KEY_TERMUX_ALLOWLIST)?.ifBlank { null } ?: DEFAULT_ALLOWLIST
            val allowedPrefixes = allowlistRaw.split(',').map { it.trim() }.filter { it.isNotBlank() }
            val isAllowlisted = allowedPrefixes.any { prefix ->
                command.trim().equals(prefix, ignoreCase = false) ||
                    command.trim().startsWith("$prefix ")
            }
            val requireApprovalSetting = database.storageDao().getSetting(KEY_TERMUX_REQUIRE_APPROVAL)
            val requireApproval = if (mode == "INTERNAL" || mode == "LOCAL") {
                requireApprovalSetting == "true"
            } else {
                requireApprovalSetting != "false"
            }

            if (!bypassApprovalGate && (requireApproval || (!isAllowlisted && mode == "TERMUX_INTENT"))) {
                val approvalId = "appr_tmx_${UUID.randomUUID().toString().take(8)}"
                val notePayload = "$command${if (!workdir.isNullOrBlank()) " [cwd=$workdir]" else ""} — requested by $employeeName"
                database.projectDao().upsertApproval(
                    ApprovalEntity(
                        id = approvalId,
                        projectId = projectId,
                        kind = ApprovalKind.TERMUX_COMMAND,
                        refId = taskId,
                        status = ApprovalStatus.PENDING,
                        requestedAt = System.currentTimeMillis(),
                        decidedAt = null,
                        note = notePayload
                    )
                )
                operationRecorder?.recordInstant(
                    category = "APPROVAL",
                    projectId = projectId,
                    taskId = taskId,
                    employeeId = employeeId,
                    title = "Termux approval required: $employeeName",
                    detail = notePayload,
                    status = "PENDING_APPROVAL"
                )
                return@runCatching "ACCESS_DENIED_PENDING_APPROVAL ($approvalId): Command queued for Chairman approval: $command"
            }

            if (mode == "INTERNAL" || mode == "LOCAL" || (mode == "TERMUX_INTENT" && !isTermuxInstalled())) {
                val terminal = internalTerminalProvider?.invoke()
                if (terminal != null) {
                    val execResult = terminal.execute(
                        rawCommand = command,
                        mode = com.example.domain.engine.TerminalMode.LOCAL,
                        defaultProjectId = projectId,
                        workdir = effectiveWorkdir
                    )
                    operationRecorder?.recordInstant(
                        category = "TERMUX",
                        projectId = projectId,
                        taskId = taskId,
                        employeeId = employeeId,
                        title = "Internal Termux Engine: ${command.take(60)}",
                        detail = execResult.output.take(400),
                        status = if (execResult.success) "SUCCESS" else "FAILED"
                    )
                    return@runCatching execResult.output
                }
            }

            if (mode == "HTTP_BRIDGE") {
                val bridgeRes = sendBridgeCommandOverHttp(command, effectiveWorkdir).getOrThrow()
                operationRecorder?.recordInstant(
                    category = "TERMUX",
                    projectId = projectId,
                    taskId = taskId,
                    employeeId = employeeId,
                    title = "Bridge executed: ${command.take(60)}",
                    detail = bridgeRes.take(400),
                    status = "SUCCESS"
                )
                return@runCatching bridgeRes
            }

            // Native Termux RUN_COMMAND service intent
            val ctx = context ?: throw IllegalStateException("Android Context required to launch Termux service")
            if (!isTermuxInstalled()) {
                throw IllegalStateException("Termux ($TERMUX_PACKAGE) is not installed on this device.")
            }
            val intent = Intent(TERMUX_SERVICE_ACTION).apply {
                setClassName(TERMUX_PACKAGE, TERMUX_SERVICE_CLASS)
                putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/sh")
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", effectiveWorkdir)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            }
            ctx.startService(intent)
            val msg = "Dispatched command to Termux RunCommandService (workdir=$effectiveWorkdir): $command"
            operationRecorder?.recordInstant(
                category = "TERMUX",
                projectId = projectId,
                taskId = taskId,
                employeeId = employeeId,
                title = "Termux RUN_COMMAND dispatched",
                detail = msg,
                status = "SUCCESS"
            )
            msg
        }
    }

    @Deprecated(
        message = "Legacy v5 bridge endpoint (/v1/tools/terminal) is unverified in upstream hermes-agent API Server; use HermesHttpClient (/v1/runs) for Phase F+.",
        level = DeprecationLevel.WARNING
    )
    private suspend fun sendBridgeCommandOverHttp(command: String, workdir: String): Result<String> = runCatching {
        val baseUrl = (database.storageDao().getSetting(KEY_BRIDGE_URL)?.ifBlank { null } ?: DEFAULT_BRIDGE_URL).trimEnd('/')
        val token = keyVault.getKey(ALIAS_BRIDGE_TOKEN)
        val payload = buildJsonObject {
            put("command", command)
            put("workdir", workdir)
        }.toString()
        val req = Request.Builder()
            .url("$baseUrl/v1/tools/terminal")
            .post(payload.toRequestBody(jsonMedia))
            .apply {
                if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
            }
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Bridge HTTP ${resp.code}: ${body.take(240)}")
            }
            body.ifBlank { "Executed on Hermes bridge (HTTP ${resp.code})." }
        }
    }

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        if (toolName != RoleToolCatalog.TERMUX_EXEC) return null
        val cmd = args["command"]?.jsonPrimitive?.content?.trim().orEmpty()
        val workdir = args["workdir"]?.jsonPrimitive?.content?.trim()
        val res = executeCommand(projectId, taskId, employee.id, employee.name, cmd, workdir)
        return if (res.isSuccess) {
            ToolExecutionOutcome("termux://$cmd", res.getOrThrow(), true)
        } else {
            ToolExecutionOutcome("termux://$cmd", "Termux/Bridge error: ${res.exceptionOrNull()?.message}", false)
        }
    }
}
