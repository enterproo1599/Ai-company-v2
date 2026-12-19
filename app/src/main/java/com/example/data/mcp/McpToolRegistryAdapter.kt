// Ported/adapted from NousResearch/hermes-agent tools/mcp/handlers.py & tools/mcp/policy.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.data.mcp

import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.McpServerEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.security.KeyVault
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.ThreatScanner
import com.example.data.security.UrlValidationStatus
import com.example.data.tools.HermesToolExtension
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ToolSpec
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/**
 * Registers discovered Cloud/Loopback/Stdio-Sidecar MCP tools into AI Company's unified
 * ToolRegistry as `mcp.<serverSlug>.<toolName>` with per-server tool allowlist, per-tool
 * risk tier (default tier 1), and first-use approval gating.
 */
class McpToolRegistryAdapter(
    private val database: AppDatabase,
    private val keyVault: KeyVault,
    private val mcpHttpClient: McpHttpClient,
    private val operationRecorder: OperationEventRecorder? = null
) : HermesToolExtension {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        const val KEY_MCP_ENABLED = "hermes_mcp_enabled"
        const val DEFAULT_TOOL_TIER = 1
        private const val KEY_ALLOWLIST_PREFIX = "mcp_allowlist_"
        private const val KEY_TIER_PREFIX = "mcp_tier_"
        private const val KEY_FIRST_USE_APPROVED_PREFIX = "mcp_approved_"
        const val TRANSPORT_HTTP_SSE = "HTTP_SSE"
        const val TRANSPORT_STDIO_SIDECAR = "STDIO_SIDECAR"
    }

    suspend fun saveServer(
        id: String? = null,
        name: String,
        url: String,
        transport: String = TRANSPORT_HTTP_SSE,
        bearerToken: String? = null,
        enabled: Boolean = true
    ): Result<McpServerEntity> = runCatching {
        val cleanName = name.trim()
        val cleanUrl = url.trim()
        require(cleanName.isNotBlank()) { "MCP server name is required." }
        val urlStatus = ProviderUrlValidator.validateBaseUrl(cleanUrl)
        require(urlStatus == UrlValidationStatus.VALID_HTTPS || urlStatus == UrlValidationStatus.LOCAL_CLEARTEXT_WARNING) {
            "MCP URL must use HTTPS (or loopback/LAN HTTP)."
        }

        val serverId = id ?: "mcp_${slug(cleanName)}_${UUID.randomUUID().toString().take(4)}"
        val existing = database.hermesDao().getMcpServer(serverId)
        val keyAlias = if (!bearerToken.isNullOrBlank()) {
            val alias = existing?.authKeyAlias ?: "mcp_token_$serverId"
            keyVault.saveKey(alias, bearerToken.trim())
            alias
        } else {
            existing?.authKeyAlias
        }

        val entity = McpServerEntity(
            id = serverId,
            name = cleanName,
            url = cleanUrl,
            transport = transport,
            authKeyAlias = keyAlias,
            enabled = enabled,
            discoveredToolsJson = existing?.discoveredToolsJson ?: "[]",
            lastStatus = existing?.lastStatus ?: "NOT_CHECKED",
            lastCheckedAt = existing?.lastCheckedAt,
            createdAt = existing?.createdAt ?: System.currentTimeMillis()
        )
        database.hermesDao().upsertMcpServer(entity)
        entity
    }

    suspend fun spawnAndRegisterStdioServer(
        name: String,
        sidecarBaseUrl: String,
        command: String,
        args: List<String> = emptyList(),
        env: Map<String, String> = emptyMap(),
        sidecarToken: String? = null,
        toolAllowlist: Set<String> = emptySet(),
        requireFirstUseApproval: Boolean = true
    ): Result<McpServerEntity> = runCatching {
        val rpcUrl = mcpHttpClient.spawnStdioServer(
            sidecarBaseUrl = sidecarBaseUrl,
            bearerToken = sidecarToken,
            name = name,
            command = command,
            args = args,
            env = env
        ).getOrThrow()
        val server = saveServer(
            name = name,
            url = rpcUrl,
            transport = TRANSPORT_STDIO_SIDECAR,
            bearerToken = sidecarToken,
            enabled = true
        ).getOrThrow()
        if (toolAllowlist.isNotEmpty()) {
            setServerToolAllowlist(server.id, toolAllowlist)
        }
        discoverAndSyncTools(server.id, requireFirstUseApproval = requireFirstUseApproval).getOrThrow()
        database.hermesDao().getMcpServer(server.id) ?: server
    }

    suspend fun setServerToolAllowlist(serverId: String, allowedTools: Set<String>) {
        val serialized = allowedTools.map { slug(it) }.filter { it.isNotBlank() }.distinct().sorted().joinToString(",")
        database.storageDao().putSetting(SettingEntity("$KEY_ALLOWLIST_PREFIX$serverId", serialized))
    }

    suspend fun getServerToolAllowlist(serverId: String): Set<String> {
        val raw = database.storageDao().getSetting("$KEY_ALLOWLIST_PREFIX$serverId").orEmpty()
        return raw.split(',').map { it.trim() }.filter { it.isNotBlank() }.toSet()
    }

    suspend fun setToolTier(serverId: String, toolName: String, tier: Int) {
        val safeTier = tier.coerceIn(0, 2)
        database.storageDao().putSetting(
            SettingEntity("$KEY_TIER_PREFIX${serverId}_${slug(toolName)}", safeTier.toString())
        )
    }

    suspend fun getToolTier(serverId: String, toolName: String): Int =
        database.storageDao().getSetting("$KEY_TIER_PREFIX${serverId}_${slug(toolName)}")
            ?.toIntOrNull()?.coerceIn(0, 2) ?: DEFAULT_TOOL_TIER

    suspend fun isToolFirstUseApproved(serverId: String, toolName: String): Boolean =
        database.storageDao().getSetting("$KEY_FIRST_USE_APPROVED_PREFIX${serverId}_${slug(toolName)}") == "true"

    suspend fun approveToolFirstUse(serverId: String, toolName: String) {
        database.storageDao().putSetting(
            SettingEntity("$KEY_FIRST_USE_APPROVED_PREFIX${serverId}_${slug(toolName)}", "true")
        )
    }

    suspend fun discoverAndSyncTools(
        serverId: String,
        requireFirstUseApproval: Boolean? = null
    ): Result<List<McpDiscoveredTool>> = runCatching {
        val server = database.hermesDao().getMcpServer(serverId)
            ?: throw IllegalArgumentException("MCP server '$serverId' not found")
        val enforceFirstUse = requireFirstUseApproval ?: (server.transport == TRANSPORT_STDIO_SIDECAR)
        val token = server.authKeyAlias?.let { keyVault.getKey(it) }
        val res = mcpHttpClient.listTools(server.url, token)
        val now = System.currentTimeMillis()
        if (res.isSuccess) {
            val allowlist = getServerToolAllowlist(server.id)
            val discovered = res.getOrThrow().filter { tool ->
                val safe = ThreatScanner.scanText("${tool.name}\n${tool.description}", ThreatScanner.Scope.STRICT) == null
                val allowed = allowlist.isEmpty() || slug(tool.name) in allowlist
                safe && allowed
            }
            discovered.forEach { tool ->
                if (database.storageDao().getSetting("$KEY_TIER_PREFIX${server.id}_${slug(tool.name)}") == null) {
                    setToolTier(server.id, tool.name, DEFAULT_TOOL_TIER)
                }
                if (!enforceFirstUse) {
                    approveToolFirstUse(server.id, tool.name)
                }
            }
            database.hermesDao().upsertMcpServer(
                server.copy(
                    discoveredToolsJson = json.encodeToString(discovered),
                    lastStatus = "CONNECTED (${discovered.size} tools)",
                    lastCheckedAt = now
                )
            )
            operationRecorder?.recordInstant(
                category = "MCP",
                title = "MCP synced ${server.name}",
                detail = "Discovered ${discovered.size} tool(s): ${discovered.joinToString(", ") { it.name }}",
                status = "SUCCESS"
            )
            discovered
        } else {
            val err = res.exceptionOrNull()?.message ?: "Connection failed"
            database.hermesDao().upsertMcpServer(
                server.copy(
                    lastStatus = "ERROR: ${err.take(120)}",
                    lastCheckedAt = now
                )
            )
            operationRecorder?.recordInstant(
                category = "MCP",
                title = "MCP sync failed: ${server.name}",
                detail = err,
                status = "FAILED"
            )
            throw res.exceptionOrNull()!!
        }
    }

    suspend fun toggleServer(serverId: String, enabled: Boolean) {
        val server = database.hermesDao().getMcpServer(serverId) ?: return
        database.hermesDao().upsertMcpServer(server.copy(enabled = enabled))
    }

    suspend fun deleteServer(serverId: String) {
        val server = database.hermesDao().getMcpServer(serverId)
        val token = server?.authKeyAlias?.let { keyVault.getKey(it) }
        if (server?.transport == TRANSPORT_STDIO_SIDECAR) {
            runCatching { mcpHttpClient.deleteStdioServer(server.url, token) }
        }
        server?.authKeyAlias?.let { keyVault.deleteKey(it) }
        database.hermesDao().deleteMcpServer(serverId)
    }

    override suspend fun getDynamicMcpToolSpecs(): List<ToolSpec> {
        if (database.storageDao().getSetting(KEY_MCP_ENABLED) == "false") return emptyList()
        val servers = database.hermesDao().getEnabledMcpServers()
        return servers.flatMap { server ->
            val allowlist = getServerToolAllowlist(server.id)
            val tools = runCatching {
                json.decodeFromString<List<McpDiscoveredTool>>(server.discoveredToolsJson)
            }.getOrDefault(emptyList())
            val serverSlug = slug(server.name)
            tools.filter { allowlist.isEmpty() || slug(it.name) in allowlist }.map { t ->
                ToolSpec(
                    name = "mcp.$serverSlug.${slug(t.name)}",
                    description = "[MCP ${server.name} | tier=${getToolTier(server.id, t.name)}] ${t.description.ifBlank { t.name }}",
                    jsonSchema = t.inputSchemaJson
                )
            }
        }
    }

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        if (!toolName.startsWith("mcp.")) return null
        if (database.storageDao().getSetting(KEY_MCP_ENABLED) == "false") {
            return ToolExecutionOutcome(toolName, "Cloud MCP tools are disabled in Settings.", false)
        }
        val parts = toolName.split('.', limit = 3)
        if (parts.size < 3) {
            return ToolExecutionOutcome(toolName, "Malformed MCP tool name '$toolName'.", false)
        }
        val targetServerSlug = parts[1]
        val targetToolSlug = parts[2]

        val servers = database.hermesDao().getEnabledMcpServers()
        val server = servers.firstOrNull { slug(it.name) == targetServerSlug }
            ?: return ToolExecutionOutcome(toolName, "MCP server '$targetServerSlug' not enabled or not found.", false)
        val allowlist = getServerToolAllowlist(server.id)
        if (allowlist.isNotEmpty() && targetToolSlug !in allowlist) {
            return ToolExecutionOutcome(
                toolName,
                "Blocked MCP call: tool '$targetToolSlug' is not in allowlist for server '${server.name}'.",
                false
            )
        }
        val tools = runCatching {
            json.decodeFromString<List<McpDiscoveredTool>>(server.discoveredToolsJson)
        }.getOrDefault(emptyList())
        val realTool = tools.firstOrNull { slug(it.name) == targetToolSlug }
            ?: return ToolExecutionOutcome(toolName, "Tool '$targetToolSlug' not found on MCP server '${server.name}'.", false)

        if (getToolTier(server.id, realTool.name) >= 1 && !isToolFirstUseApproved(server.id, realTool.name)) {
            return ToolExecutionOutcome(
                source = "mcp://${server.name}/${realTool.name}",
                content = "APPROVAL_REQUIRED: First-use approval needed for MCP tool '$toolName' (tier ${getToolTier(server.id, realTool.name)}).",
                success = false
            )
        }

        val token = server.authKeyAlias?.let { keyVault.getKey(it) }
        val result = mcpHttpClient.callTool(server.url, token, realTool.name, args)
        return if (result.isSuccess) {
            ToolExecutionOutcome(
                source = "mcp://${server.name}/${realTool.name}",
                content = result.getOrThrow(),
                success = true
            )
        } else {
            ToolExecutionOutcome(
                source = "mcp://${server.name}/${realTool.name}",
                content = "MCP tool '${realTool.name}' failed: ${result.exceptionOrNull()?.message}",
                success = false
            )
        }
    }

    private fun slug(raw: String): String =
        raw.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "server" }
}
