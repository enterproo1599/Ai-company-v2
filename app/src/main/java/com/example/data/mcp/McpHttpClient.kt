// Ported/adapted from NousResearch/hermes-agent tools/mcp/transport.py & tools/mcp/handlers.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.data.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class McpDiscoveredTool(
    val name: String,
    val description: String = "",
    val inputSchemaJson: String = """{"type":"object","properties":{}}"""
)

/**
 * Cloud & Loopback MCP JSON-RPC 2.0 client supporting Streamable HTTP JSON responses
 * and HTTP `text/event-stream` SSE data frames over OkHttp.
 */
class McpHttpClient(
    private val httpClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val reqCounter = AtomicInteger(1)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun initialize(serverUrl: String, bearerToken: String? = null): Result<String> = runCatching {
        val params = buildJsonObject {
            put("protocolVersion", "2024-11-05")
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", "AI-Company-Android")
                put("version", "3.0.0")
            }
        }
        val root = sendRpc(serverUrl, bearerToken, "initialize", params).getOrThrow()
        val serverName = root["result"]?.jsonObject?.get("serverInfo")?.jsonObject?.get("name")?.jsonPrimitive?.content
            ?: "MCP Server"
        serverName
    }

    suspend fun listTools(serverUrl: String, bearerToken: String? = null): Result<List<McpDiscoveredTool>> = runCatching {
        runCatching { initialize(serverUrl, bearerToken) }
        val root = sendRpc(serverUrl, bearerToken, "tools/list", buildJsonObject {}).getOrThrow()
        val toolsArr = root["result"]?.jsonObject?.get("tools")?.jsonArray ?: JsonArray(emptyList())
        toolsArr.mapNotNull { el ->
            val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
            val schema = obj["inputSchema"]?.toString() ?: """{"type":"object","properties":{}}"""
            McpDiscoveredTool(name = name, description = desc, inputSchemaJson = schema)
        }
    }

    suspend fun callTool(
        serverUrl: String,
        bearerToken: String? = null,
        toolName: String,
        arguments: JsonObject
    ): Result<String> = runCatching {
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val root = sendRpc(serverUrl, bearerToken, "tools/call", params).getOrThrow()
        val resultObj = root["result"]?.jsonObject
            ?: throw IllegalStateException("MCP server returned empty result for '$toolName'")
        val isError = resultObj["isError"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false
        val contentArr = resultObj["content"]?.jsonArray
        val text = if (contentArr != null && contentArr.isNotEmpty()) {
            contentArr.mapNotNull { item ->
                val itemObj = runCatching { item.jsonObject }.getOrNull()
                itemObj?.get("text")?.jsonPrimitive?.content ?: item.toString()
            }.joinToString("\n")
        } else {
            resultObj.toString()
        }
        if (isError) {
            throw IllegalStateException("MCP tool error: $text")
        }
        text
    }

    suspend fun spawnStdioServer(
        sidecarBaseUrl: String,
        bearerToken: String?,
        name: String,
        command: String,
        args: List<String> = emptyList(),
        env: Map<String, String> = emptyMap()
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateEndpointUrl(sidecarBaseUrl)
            val payload = buildJsonObject {
                put("name", name)
                put("command", command)
                put("args", kotlinx.serialization.json.JsonArray(args.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                putJsonObject("env") {
                    env.forEach { (k, v) -> put(k, v) }
                }
            }.toString()
            val builder = Request.Builder()
                .url("${base.trimEnd('/')}/mcp/spawn")
                .post(payload.toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
            if (!bearerToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer ${bearerToken.trim()}")
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("MCP spawn HTTP ${resp.code}: ${body.take(200)}")
                }
                val id = json.parseToJsonElement(body).jsonObject["id"]?.jsonPrimitive?.content
                    ?: throw IllegalStateException("Sidecar /mcp/spawn returned no id")
                "${base.trimEnd('/')}/mcp/$id/rpc"
            }
        }
    }

    suspend fun deleteStdioServer(rpcUrl: String, bearerToken: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateEndpointUrl(rpcUrl).removeSuffix("/rpc")
            val builder = Request.Builder().url(base).delete()
            if (!bearerToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer ${bearerToken.trim()}")
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    throw IllegalStateException("MCP delete HTTP ${resp.code}")
                }
            }
            Unit
        }
    }

    private fun validateEndpointUrl(rawUrl: String): String {
        val cleanUrl = rawUrl.trim()
        when (com.example.data.security.ProviderUrlValidator.validateBaseUrl(cleanUrl)) {
            com.example.data.security.UrlValidationStatus.VALID_HTTPS,
            com.example.data.security.UrlValidationStatus.LOCAL_CLEARTEXT_WARNING -> return cleanUrl
            com.example.data.security.UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED ->
                throw SecurityException("MCP endpoint must use HTTPS on public hosts (LAN/loopback HTTP only): $cleanUrl")
            com.example.data.security.UrlValidationStatus.INVALID_URL ->
                throw IllegalArgumentException("Invalid MCP endpoint URL: $cleanUrl")
        }
    }

    private suspend fun sendRpc(
        serverUrl: String,
        bearerToken: String?,
        method: String,
        params: JsonElement
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = validateEndpointUrl(serverUrl)
            val rpcId = reqCounter.getAndIncrement()
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", rpcId)
                put("method", method)
                put("params", params)
            }.toString()

            val builder = Request.Builder()
                .url(cleanUrl)
                .post(payload.toRequestBody(jsonMediaType))
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
            if (!bearerToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer ${bearerToken.trim()}")
            }

            httpClient.newCall(builder.build()).execute().use { resp ->
                val bodyText = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code}: ${bodyText.take(240)}")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val jsonPayload = if (contentType.contains("text/event-stream") || bodyText.trimStart().startsWith("event:") || bodyText.trimStart().startsWith("data:")) {
                    extractJsonFromSse(bodyText)
                        ?: throw IllegalStateException("MCP SSE stream yielded no JSON-RPC payload")
                } else {
                    bodyText.trim()
                }
                val parsed = json.parseToJsonElement(jsonPayload).jsonObject
                parsed["error"]?.let { errEl ->
                    val errMsg = runCatching { errEl.jsonObject["message"]?.jsonPrimitive?.content }.getOrNull()
                        ?: errEl.toString()
                    throw IllegalStateException("MCP RPC error: $errMsg")
                }
                parsed
            }
        }
    }

    private fun extractJsonFromSse(sseBody: String): String? {
        val dataLines = mutableListOf<String>()
        var lastJson: String? = null
        for (rawLine in sseBody.lines()) {
            val line = rawLine.trimEnd()
            if (line.startsWith("data:")) {
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") continue
                dataLines.add(data)
            } else if (line.isBlank() && dataLines.isNotEmpty()) {
                val joined = dataLines.joinToString("\n").trim()
                if (joined.startsWith("{")) lastJson = joined
                dataLines.clear()
            }
        }
        if (dataLines.isNotEmpty()) {
            val joined = dataLines.joinToString("\n").trim()
            if (joined.startsWith("{")) lastJson = joined
        }
        return lastJson
    }
}
