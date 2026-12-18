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
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OpenAiCompatProviderTest {

    private class InMemoryVault(private val initial: Map<String, String> = emptyMap()) : KeyVault {
        private val map = initial.toMutableMap()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private fun providerEntity(baseUrl: String = "https://openrouter.ai/api/v1") = ProviderEntity(
        id = "prov_1",
        type = ProviderType.OPENAI_COMPAT,
        name = "OpenRouter",
        baseUrl = baseUrl,
        keyAlias = "key_1",
        enabled = true
    )

    @Test
    fun buildEndpointUrl_avoidsDuplicateV1() {
        val client = OkHttpClient()
        val vault = InMemoryVault()
        val limiter = ProviderRateLimiter()

        val withV1 = OpenAiCompatProvider(providerEntity("https://openrouter.ai/api/v1"), vault, client, limiter)
        assertEquals("https://openrouter.ai/api/v1/chat/completions", withV1.buildEndpointUrl("chat/completions"))
        assertEquals("https://openrouter.ai/api/v1/models", withV1.buildEndpointUrl("models"))

        val withoutV1 = OpenAiCompatProvider(providerEntity("http://localhost:11434"), vault, client, limiter)
        assertEquals("http://localhost:11434/v1/chat/completions", withoutV1.buildEndpointUrl("chat/completions"))
    }

    @Test
    fun listModels_andBadKeyError_handledCleanly() = runTest {
        val vault = InMemoryVault(mapOf("key_1" to "sk-bad-key"))
        val limiter = ProviderRateLimiter()

        val okClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                assertEquals("Bearer sk-bad-key", chain.request().header("Authorization"))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"id":"gpt-4o-mini"},{"id":"deepseek-chat"}]}""".toResponseBody())
                    .build()
            }
            .build()

        val okProvider = OpenAiCompatProvider(providerEntity(), vault, okClient, limiter)
        val models = okProvider.listModels().getOrThrow()
        assertEquals(listOf("deepseek-chat", "gpt-4o-mini"), models.map { it.id })

        val errClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("""{"error":{"message":"Invalid API key"}}""".toResponseBody())
                    .build()
            }
            .build()

        val badProvider = OpenAiCompatProvider(providerEntity(), vault, errClient, limiter)
        val connResult = badProvider.testConnection()
        assertTrue(connResult.isFailure)
        assertTrue(connResult.exceptionOrNull()!!.message!!.contains("401"))
    }

    @Test
    fun nonStreamingChat_retriesOn429ThenSucceeds() = runTest {
        val attempts = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val attempt = attempts.incrementAndGet()
                if (attempt == 1) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .header("Retry-After", "0")
                        .message("Too Many Requests")
                        .body("""{"error":{"message":"Rate limit"}}""".toResponseBody())
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"choices":[{"message":{"content":"Recovered reply"},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":4}}"""
                                .toResponseBody()
                        )
                        .build()
                }
            }
            .build()

        val provider = OpenAiCompatProvider(
            provider = providerEntity(),
            keyVault = InMemoryVault(mapOf("key_1" to "sk-ok")),
            httpClient = client,
            rateLimiter = ProviderRateLimiter(),
            capabilities = ProviderCapabilities(streaming = false)
        )

        val events = provider.chat(
            LlmRequest(
                model = "gpt-4o-mini",
                messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("hi"))))
            )
        ).toList()

        assertEquals(2, attempts.get())
        assertEquals("Recovered reply", events.filterIsInstance<StreamEvent.TextDelta>().single().text)
        assertEquals(12, events.filterIsInstance<StreamEvent.Usage>().single().inTokens)
    }
}
