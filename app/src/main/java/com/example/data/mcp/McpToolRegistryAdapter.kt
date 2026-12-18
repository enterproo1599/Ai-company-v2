// Ported/adapted from NousResearch/hermes-agent tools/mcp/handlers.py & tools/mcp/policy.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.data.mcp

import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.McpServerEntity
import com.example.data.security.KeyVault
import com.example.data.security.ThreatScanner
import com.example.data.tools.HermesToolExtension
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ToolSpec
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/**
 * Registers discovered Cloud/Loopback MCP tools into AI Company's unified ToolRegistry
 * as `mcp.<serverSlug>.<toolName>` and dispatches JSON-RPC calls with KeyVault auth & telemetry.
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
    }

    suspend fun saveServer(
        id: String? = null,
        name: String,
        url: String,
        transport: String = "HTTP_SSE",
        bearerToken: String? = null,
        enabled: Boolean = true
    ): Result<McpServerEntity> = runCatching {
        val cleanName = name.trim()
        val cleanUrl = url.trim()
        require(cleanName.isNotBlank()) { "MCP server name is required." }
        require(cleanUrl.startsWith("https://") || cleanUrl.startsWith("http://localhost") || cleanUrl.startsWith("http://127.0.0.1") || cleanUrl.startsWith("http://10.0.2.2")) {
            "MCP URL must use HTTPS (or loopback HTTP)."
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

    suspend fun discoverAndSyncTools(serverId: String): Result<List<McpDiscoveredTool>> = runCatching {
        val server = database.hermesDao().getMcpServer(serverId)
            ?: throw IllegalArgumentException("MCP server '$serverId' not found")
        val token = server.authKeyAlias?.let { keyVault.getKey(it) }
        val res = mcpHttpClient.listTools(server.url, token)
        val now = System.currentTimeMillis()
        if (res.isSuccess) {
            val discovered = res.getOrThrow().filter { tool ->
                ThreatScanner.scanText("${tool.name}\n${tool.description}", ThreatScanner.Scope.STRICT) == null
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
        server?.authKeyAlias?.let { keyVault.deleteKey(it) }
        database.hermesDao().deleteMcpServer(serverId)
    }

    override suspend fun getDynamicMcpToolSpecs(): List<ToolSpec> {
        if (database.storageDao().getSetting(KEY_MCP_ENABLED) == "false") return emptyList()
        val servers = database.hermesDao().getEnabledMcpServers()
        return servers.flatMap { server ->
            val tools = runCatching {
                json.decodeFromString<List<McpDiscoveredTool>>(server.discoveredToolsJson)
            }.getOrDefault(emptyList())
            val serverSlug = slug(server.name)
            tools.map { t ->
                ToolSpec(
                    name = "mcp.$serverSlug.${slug(t.name)}",
                    description = "[MCP ${server.name}] ${t.description.ifBlank { t.name }}",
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
        val tools = runCatching {
            json.decodeFromString<List<McpDiscoveredTool>>(server.discoveredToolsJson)
        }.getOrDefault(emptyList())
        val realTool = tools.firstOrNull { slug(it.name) == targetToolSlug }
            ?: return ToolExecutionOutcome(toolName, "Tool '$targetToolSlug' not found on MCP server '${server.name}'.", false)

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
