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
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiProviderTest {

    private class InMemoryVault(initial: Map<String, String> = emptyMap()) : KeyVault {
        private val map = initial.toMutableMap()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private fun providerEntity(baseUrl: String = "https://api.openai.com/v1") = ProviderEntity(
        id = "prov_openai",
        type = ProviderType.OPENAI,
        name = "OpenAI",
        baseUrl = baseUrl,
        keyAlias = "key_openai",
        enabled = true
    )

    @Test
    fun buildEndpointUrl_andPayload_respectsOpenAiContracts() {
        val provider = OpenAiProvider(
            provider = providerEntity("https://api.openai.com"),
            keyVault = InMemoryVault(),
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )
        assertEquals("https://api.openai.com/v1/chat/completions", provider.buildEndpointUrl("chat/completions"))
        assertEquals("https://api.openai.com/v1/models", provider.buildEndpointUrl("models"))

        val payloadJson = Json.parseToJsonElement(
            provider.buildChatPayload(
                LlmRequest(
                    model = "gpt-4o-mini",
                    messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("hi")))),
                    tools = listOf(ToolSpec("calc", "Calculate", """{"type":"object"}""")),
                    maxTokens = 512,
                    jsonMode = true
                ),
                stream = true
            )
        ).jsonObject

        assertTrue(payloadJson["stream"]!!.jsonPrimitive.boolean)
        assertTrue(payloadJson["stream_options"]!!.jsonObject["include_usage"]!!.jsonPrimitive.boolean)
        assertEquals("json_object", payloadJson["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("512", payloadJson["max_tokens"]!!.jsonPrimitive.content)

        // Reasoning models (o3-mini) omit temperature and use max_completion_tokens
        val reasoningPayload = Json.parseToJsonElement(
            provider.buildChatPayload(
                LlmRequest(
                    model = "o3-mini",
                    messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("reason")))),
                    maxTokens = 1024
                ),
                stream = false
            )
        ).jsonObject
        assertNull(reasoningPayload["temperature"])
        assertEquals("1024", reasoningPayload["max_completion_tokens"]!!.jsonPrimitive.content)
    }

    @Test
    fun listModels_andMissingKey_handledProperly() = runTest {
        val emptyVaultProvider = OpenAiProvider(
            provider = providerEntity(),
            keyVault = InMemoryVault(),
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )
        val missingEvents = emptyVaultProvider.chat(
            LlmRequest("gpt-4o-mini", listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("hi")))))
        ).toList()
        val missingErr = missingEvents.filterIsInstance<StreamEvent.Error>().single()
        assertEquals(401, missingErr.code)

        val okClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                assertEquals("Bearer sk-openai-test", chain.request().header("Authorization"))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"id":"gpt-4o"},{"id":"gpt-4o-mini"}]}""".toResponseBody())
                    .build()
            }
            .build()

        val okProvider = OpenAiProvider(
            provider = providerEntity(),
            keyVault = InMemoryVault(mapOf("key_openai" to "sk-openai-test")),
            httpClient = okClient,
            rateLimiter = ProviderRateLimiter()
        )
        val models = okProvider.listModels().getOrThrow()
        assertEquals(listOf("gpt-4o", "gpt-4o-mini"), models.map { it.id })
        assertTrue(models.first().capabilities.vision)
    }

    @Test
    fun recordedOpenAiFixtures_textToolUsageErrorAndTruncatedHandled() {
        val parser = OpenAiCompatSseParser(40, 0.15, 0.60)
        val events = mutableListOf<StreamEvent>()
        events += parser.onEventData("""{"id":"chatcmpl-1","choices":[{"index":0,"delta":{"role":"assistant","content":"Analysis: "}}]}""")
        events += parser.onEventData("""{"id":"chatcmpl-1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_oai_1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"a.txt\"}"}}]}}]}""")
        events += parser.onEventData("""{"id":"chatcmpl-1","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""")
        events += parser.onEventData("""{"id":"chatcmpl-1","choices":[],"usage":{"prompt_tokens":100,"completion_tokens":20}}""")
        events += parser.onEventData("[DONE]")
        events += parser.onStreamClosed()

        assertEquals("Analysis: ", events.filterIsInstance<StreamEvent.TextDelta>().single().text)
        val tc = events.filterIsInstance<StreamEvent.ToolCall>().single()
        assertEquals("call_oai_1", tc.id)
        assertEquals("read_file", tc.name)
        val usage = events.filterIsInstance<StreamEvent.Usage>().single()
        assertFalse(usage.estimated)
        assertEquals(100, usage.inTokens)
        assertEquals(20, usage.outTokens)
        assertEquals("tool_calls", events.filterIsInstance<StreamEvent.Done>().single().finishReason)
    }

    @Test
    fun nonStreamingOpenAi_sendsBearerAndParsesReply() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                assertEquals("Bearer sk-live", chain.request().header("Authorization"))
                assertTrue(chain.request().url.toString().endsWith("/v1/chat/completions"))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"choices":[{"message":{"role":"assistant","content":"OpenAI ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":15,"completion_tokens":3}}"""
                            .toResponseBody()
                    )
                    .build()
            }
            .build()

        val provider = OpenAiProvider(
            provider = providerEntity(),
            keyVault = InMemoryVault(mapOf("key_openai" to "sk-live")),
            httpClient = client,
            rateLimiter = ProviderRateLimiter(),
            capabilities = ProviderCapabilities(streaming = false)
        )
        val events = provider.chat(
            LlmRequest("gpt-4o-mini", listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("ping")))))
        ).toList()
        assertEquals("OpenAI ok", events.filterIsInstance<StreamEvent.TextDelta>().single().text)
        assertEquals(15, events.filterIsInstance<StreamEvent.Usage>().single().inTokens)
    }
}
