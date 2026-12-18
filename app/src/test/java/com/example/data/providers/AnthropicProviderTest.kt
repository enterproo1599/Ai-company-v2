package com.example.data.providers

import com.example.data.room.entity.ProviderEntity
import com.example.data.security.KeyVault
import com.example.domain.models.ChatMessage
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.StreamEvent
import com.example.domain.models.ToolSpec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicProviderTest {

    private class InMemoryVault(initial: Map<String, String> = emptyMap()) : KeyVault {
        private val map = initial.toMutableMap()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private fun providerEntity(baseUrl: String = "https://api.anthropic.com") = ProviderEntity(
        id = "prov_anth",
        type = ProviderType.ANTHROPIC,
        name = "Anthropic",
        baseUrl = baseUrl,
        keyAlias = "key_anth",
        enabled = true
    )

    @Test
    fun buildPayload_mapsSystemToolsAndToolResultsCorrectly() {
        val provider = AnthropicProvider(
            provider = providerEntity("https://api.anthropic.com/v1"),
            keyVault = InMemoryVault(),
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )
        assertEquals("https://api.anthropic.com/v1/messages", provider.buildEndpointUrl("messages"))

        val payload = Json.parseToJsonElement(
            provider.buildChatPayload(
                LlmRequest(
                    model = "claude-3-5-sonnet-latest",
                    messages = listOf(
                        ChatMessage(MessageRole.SYSTEM, listOf(Part.Text("Be concise."))),
                        ChatMessage(MessageRole.USER, listOf(Part.Text("Search AI"))),
                        ChatMessage(
                            MessageRole.ASSISTANT,
                            listOf(Part.ToolCall("toolu_1", "web_search", """{"q":"AI"}"""))
                        ),
                        ChatMessage(
                            MessageRole.TOOL,
                            listOf(Part.ToolResult("toolu_1", "web_search", "Results here"))
                        )
                    ),
                    tools = listOf(ToolSpec("web_search", "Search web", """{"type":"object"}"""))
                ),
                stream = true
            )
        ).jsonObject

        assertEquals("Be concise.", payload["system"]!!.jsonPrimitive.content)
        assertEquals(AnthropicProvider.DEFAULT_MAX_TOKENS.toString(), payload["max_tokens"]!!.jsonPrimitive.content)
        val messages = payload["messages"]!!.jsonArray
        assertEquals(3, messages.size)
        assertEquals("user", messages[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals(
            "tool_result",
            messages[2].jsonObject["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content
        )
        assertEquals(
            "web_search",
            payload["tools"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun listModels_andNonStreamingChat_sendAnthropicHeaders() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                assertEquals("sk-ant-secret", chain.request().header("x-api-key"))
                assertEquals(AnthropicProvider.ANTHROPIC_VERSION, chain.request().header("anthropic-version"))
                val url = chain.request().url.toString()
                val body = if (url.endsWith("/models")) {
                    """{"data":[{"id":"claude-3-5-sonnet-latest","display_name":"Claude 3.5 Sonnet"}]}"""
                } else {
                    """{"type":"message","stop_reason":"end_turn","content":[{"type":"text","text":"Claude reply"}],"usage":{"input_tokens":20,"output_tokens":7}}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody())
                    .build()
            }
            .build()

        val provider = AnthropicProvider(
            provider = providerEntity(),
            keyVault = InMemoryVault(mapOf("key_anth" to "sk-ant-secret")),
            httpClient = client,
            rateLimiter = ProviderRateLimiter(),
            capabilities = ProviderCapabilities(streaming = false)
        )

        val models = provider.listModels().getOrThrow()
        assertEquals(listOf("claude-3-5-sonnet-latest"), models.map { it.id })
        assertEquals("Claude 3.5 Sonnet", models.first().displayName)

        val events = provider.chat(
            LlmRequest("claude-3-5-sonnet-latest", listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("hi")))))
        ).toList()
        assertEquals("Claude reply", events.filterIsInstance<StreamEvent.TextDelta>().single().text)
        assertEquals(20, events.filterIsInstance<StreamEvent.Usage>().single().inTokens)
        assertEquals("end_turn", events.filterIsInstance<StreamEvent.Done>().single().finishReason)
        assertTrue(provider.testConnection().isSuccess)
    }
}
