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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiProviderTest {

    private class InMemoryVault(initial: Map<String, String> = emptyMap()) : KeyVault {
        private val map = initial.toMutableMap()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private fun providerEntity(baseUrl: String = "https://generativelanguage.googleapis.com") = ProviderEntity(
        id = "prov_gemini",
        type = ProviderType.GEMINI,
        name = "Google Gemini",
        baseUrl = baseUrl,
        keyAlias = "key_gemini",
        enabled = true
    )

    @Test
    fun urlConstruction_neverContainsKeyInQuery_andPayloadMapsGeminiSchema() {
        val provider = GeminiProvider(
            provider = providerEntity("https://generativelanguage.googleapis.com/v1beta"),
            keyVault = InMemoryVault(),
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )
        val streamUrl = provider.buildModelActionUrl("models/gemini-2.5-flash", "streamGenerateContent?alt=sse")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse",
            streamUrl
        )
        assertFalse(streamUrl.contains("key="))

        val payload = Json.parseToJsonElement(
            provider.buildChatPayload(
                LlmRequest(
                    model = "gemini-2.5-flash",
                    messages = listOf(
                        ChatMessage(MessageRole.SYSTEM, listOf(Part.Text("System rule"))),
                        ChatMessage(MessageRole.USER, listOf(Part.Text("Run tool"))),
                        ChatMessage(MessageRole.TOOL, listOf(Part.ToolResult("id1", "calc", """{"ans":42}""")))
                    ),
                    tools = listOf(ToolSpec("calc", "Math", """{"type":"OBJECT"}""")),
                    jsonMode = true
                )
            )
        ).jsonObject

        assertEquals(
            "System rule",
            payload["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        )
        assertEquals(
            "application/json",
            payload["generationConfig"]!!.jsonObject["responseMimeType"]!!.jsonPrimitive.content
        )
        assertEquals(
            "calc",
            payload["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun listModels_andNonStreamingChat_passKeyInHeaderOnly() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                assertFalse("API key must never appear in URL", url.contains("key="))
                assertFalse("API key must never appear in URL", url.contains("AIza-secret"))
                assertEquals("AIza-secret", chain.request().header("x-goog-api-key"))

                val body = if (url.endsWith("/models")) {
                    """{"models":[{"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash","inputTokenLimit":1048576,"supportedGenerationMethods":["generateContent"]},{"name":"models/embedding-001","supportedGenerationMethods":["embedContent"]}]}"""
                } else {
                    """{"candidates":[{"content":{"parts":[{"text":"Gemini OK"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":14,"candidatesTokenCount":5}}"""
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

        val provider = GeminiProvider(
            provider = providerEntity(),
            keyVault = InMemoryVault(mapOf("key_gemini" to "AIza-secret")),
            httpClient = client,
            rateLimiter = ProviderRateLimiter(),
            capabilities = ProviderCapabilities(streaming = false)
        )

        val models = provider.listModels().getOrThrow()
        assertEquals(listOf("gemini-2.5-flash"), models.map { it.id })
        assertEquals(1_048_576, models.first().capabilities.contextWindow)

        val events = provider.chat(
            LlmRequest("gemini-2.5-flash", listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("hi")))))
        ).toList()
        assertEquals("Gemini OK", events.filterIsInstance<StreamEvent.TextDelta>().single().text)
        assertEquals(14, events.filterIsInstance<StreamEvent.Usage>().single().inTokens)
        assertEquals("STOP", events.filterIsInstance<StreamEvent.Done>().single().finishReason)
    }
}
