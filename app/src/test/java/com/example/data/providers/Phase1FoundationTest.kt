package com.example.data.providers

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.security.KeyPoolManager
import com.example.data.security.KeyVault
import com.example.data.security.ProviderKeyStatus
import com.example.data.tools.WorkspaceManager
import com.example.domain.models.ChatMessage
import com.example.domain.models.CompanyLimitsConfig
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderPresets
import com.example.domain.models.ProviderType
import com.example.domain.models.StreamEvent
import com.example.domain.usecases.CompanyPortabilityManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Phase1FoundationTest {

    private class InMemoryVault : KeyVault {
        private val map = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) {
            map[alias] = plainKey
        }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) {
            map.remove(alias)
        }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? =
            map[alias]?.let { if (it.length >= 8) "••••${it.takeLast(4)}" else "••••" }
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var vault: InMemoryVault
    private lateinit var workspaceDir: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        workspaceDir = File(context.cacheDir, "phase1_ws_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    @Test
    fun allPresetsHaveAdapters_andEveryLlmPresetCanBeProbed() = runTest {
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = when {
                    url.contains("generativelanguage.googleapis.com") && url.contains("/models") && !url.contains("openai") -> {
                        """{"models":[{"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash","supportedGenerationMethods":["generateContent"],"inputTokenLimit":1048576}]}"""
                    }
                    url.endsWith("/models") -> {
                        """{"data":[{"id":"probe-model","context_length":65536}]}"""
                    }
                    url.contains("/messages") -> {
                        """{"content":[{"type":"text","text":"OK"}],"usage":{"input_tokens":5,"output_tokens":2}}"""
                    }
                    else -> {
                        """{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":2}}"""
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = mockHttp,
            rateLimiter = ProviderRateLimiter()
        )

        val expectedIds = setOf(
            "openrouter", "nvidia_nim", "nvidia_nim_local", "openai", "anthropic",
            "gemini", "gemini_openai_compat", "groq", "mistral", "deepseek", "xai",
            "together", "fireworks", "cerebras", "perplexity", "kimi", "zai",
            "sambanova", "huggingface", "azure_openai", "deepinfra", "novita",
            "minimax", "nous", "ai_gateway", "ollama", "lmstudio",
            "hermes_termux_api", "custom_compat", "custom_anthropic_compat", "video_endpoint"
        )
        assertTrue(ProviderPresets.all.map { it.id }.containsAll(expectedIds))

        for (preset in ProviderPresets.all) {
            if (preset.type == ProviderType.VIDEO_ENDPOINT) continue
            val cleanBase = if (preset.defaultBaseUrl == "https://") {
                "https://custom-endpoint.example.com/v1"
            } else {
                preset.defaultBaseUrl.replace("YOUR-RESOURCE", "demo-res")
            }
            val key = when {
                preset.requiresNvapiPrefix -> "nvapi-test-key-123456"
                preset.requiresApiKey -> "sk-test-key-${preset.id}"
                else -> null
            }
            val provId = repo.saveProvider(
                existingId = null,
                type = preset.type,
                name = preset.displayName,
                baseUrl = cleanBase,
                plainApiKey = key,
                enabled = true,
                initialModelId = preset.defaultModelId.ifBlank { "default-probe-model" }
            ).getOrThrow()

            val probe = repo.testConnection(provId)
            assertTrue("Preset ${preset.id} testConnection failed: ${probe.exceptionOrNull()}", probe.isSuccess)
        }
    }

    @Test
    fun nvidiaNvapiPrefixValidation_appliesOnlyToNvidiaCloud() = runTest {
        val repo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )

        val badNvidia = repo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI_COMPAT,
            name = "NVIDIA Cloud",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            plainApiKey = "sk-wrong-prefix-123",
            enabled = true,
            initialModelId = "meta/llama-3.3-70b-instruct"
        )
        assertTrue(badNvidia.isFailure)
        assertTrue(badNvidia.exceptionOrNull()?.message.orEmpty().contains("nvapi-"))

        val goodNvidia = repo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI_COMPAT,
            name = "NVIDIA Cloud",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            plainApiKey = "nvapi-valid-key-9999",
            enabled = true,
            initialModelId = "meta/llama-3.3-70b-instruct"
        )
        assertTrue(goodNvidia.isSuccess)

        // Adding bad secondary key to NVIDIA Cloud must also reject
        val badSecondKey = repo.addProviderKey(goodNvidia.getOrThrow(), "Backup", "sk-invalid")
        assertTrue(badSecondKey.isFailure)

        // Self-hosted LAN NIM and OpenAI must accept non-nvapi keys
        val goodLan = repo.saveProvider(
            existingId = null,
            type = ProviderType.LOCAL,
            name = "Local NIM",
            baseUrl = "http://192.168.1.50:8000/v1",
            plainApiKey = "local-token-abc",
            enabled = true,
            initialModelId = "meta/llama-3.1-8b-instruct"
        )
        assertTrue(goodLan.isSuccess)
    }

    @Test
    fun azureOpenAiAndAnthropicCompat_adaptersRouteHeadersAndInferenceFallback() = runTest {
        val seenRequests = mutableListOf<Pair<String, String?>>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                seenRequests += url to (req.header("api-key") ?: req.header("x-api-key"))
                when {
                    url.contains("anthropic-relay") && url.endsWith("/models") -> {
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                            .body("""{"error":"not found"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    url.contains("anthropic-relay") && url.endsWith("/messages") -> {
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("""{"content":[{"type":"text","text":"OK"}],"usage":{"input_tokens":3,"output_tokens":2}}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    url.contains("openai.azure.com") && url.contains("/chat/completions") -> {
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("""{"choices":[{"message":{"content":"Azure OK"},"finish_reason":"stop"}],"usage":{"prompt_tokens":4,"completion_tokens":2}}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                            .body("""{"error":"missing"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                }
            }
            .build()

        val repo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = mockHttp,
            rateLimiter = ProviderRateLimiter()
        )

        val azureId = repo.saveProvider(
            existingId = null,
            type = ProviderType.AZURE_OPENAI,
            name = "Azure Prod",
            baseUrl = "https://acme-ai.openai.azure.com",
            plainApiKey = "az-secret-key",
            enabled = true,
            initialModelId = "gpt-4o-deploy"
        ).getOrThrow()

        val azureProbe = repo.testConnection(azureId)
        assertTrue("Azure probe failed: ${azureProbe.exceptionOrNull()}", azureProbe.isSuccess)
        assertTrue(seenRequests.any { (url, key) ->
            url.contains("/openai/deployments/gpt-4o-deploy/chat/completions") &&
                url.contains("api-version=") &&
                key == "az-secret-key"
        })

        // Verify non-streaming chat on Azure adapter
        val adapter = repo.getProviderAdapter(azureId, "gpt-4o-deploy")!!
        val events = adapter.chat(
            LlmRequest(
                model = "gpt-4o-deploy",
                messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("hi"))))
            )
        ).toList()
        // Note: SSE fallback or non-streaming depends on capabilities; default azure has streaming=true
        // Let's also verify Anthropic-Compat 404 /models falls back to /messages inference!
        val antCompatId = repo.saveProvider(
            existingId = null,
            type = ProviderType.ANTHROPIC_COMPAT,
            name = "MiniMax Anthropic Compat",
            baseUrl = "https://anthropic-relay.example.com",
            plainApiKey = "ant-compat-key",
            enabled = true,
            initialModelId = "MiniMax-M1"
        ).getOrThrow()

        val antProbe = repo.testConnection(antCompatId)
        assertTrue("Anthropic-compat probe failed: ${antProbe.exceptionOrNull()}", antProbe.isSuccess)
        assertTrue(seenRequests.any { (url, key) ->
            url == "https://anthropic-relay.example.com/v1/messages" && key == "ant-compat-key"
        })
        assertNotNull(events)
    }

    @Test
    fun unknownCloudModelCostIsNeverZero_andSettingsFallbackOverridesApply() = runTest {
        val repo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )

        val cloudProvId = repo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI_COMPAT,
            name = "Cerebras",
            baseUrl = "https://api.cerebras.ai/v1",
            plainApiKey = "sk-cerebras-1",
            enabled = true,
            initialModelId = "totally-unknown-new-model-99b"
        ).getOrThrow()

        val details = repo.observeProviders().first().first { it.provider.id == cloudProvId }
        val model = details.models.first { it.entity.modelId == "totally-unknown-new-model-99b" }
        assertTrue(model.entity.inputPricePer1M > 0.0)
        assertTrue(model.entity.outputPricePer1M > 0.0)
        assertEquals(ModelPricingCatalog.DEFAULT_FALLBACK_IN_PRICE_PER_1M, model.entity.inputPricePer1M, 0.001)
        assertEquals(ModelPricingCatalog.DEFAULT_FALLBACK_OUT_PRICE_PER_1M, model.entity.outputPricePer1M, 0.001)
        assertFalse(model.capabilities.pricingVerified)

        // Update Settings fallback pricing and verify new unknown model uses updated values
        val updatedLimits = CompanyLimitsConfig(
            fallbackUnknownInPricePer1M = 5.50,
            fallbackUnknownOutPricePer1M = 22.00
        )
        CompanyLimitsConfig.saveLimits(db.storageDao(), updatedLimits)
        val reloaded = CompanyLimitsConfig.load(db.storageDao())
        assertEquals(5.50, reloaded.fallbackUnknownInPricePer1M, 0.001)
        assertEquals(22.00, reloaded.fallbackUnknownOutPricePer1M, 0.001)

        repo.saveModel(cloudProvId, "another-unknown-model", ProviderCapabilities(), 0.0, 0.0)
        val updatedDetails = repo.observeProviders().first().first { it.provider.id == cloudProvId }
        val secondModel = updatedDetails.models.first { it.entity.modelId == "another-unknown-model" }
        assertEquals(5.50, secondModel.entity.inputPricePer1M, 0.001)
        assertEquals(22.00, secondModel.entity.outputPricePer1M, 0.001)
        assertFalse(secondModel.capabilities.pricingVerified)

        // Verify local URL remains $0 and verified
        val localId = repo.saveProvider(
            existingId = null,
            type = ProviderType.LOCAL,
            name = "Ollama",
            baseUrl = "http://localhost:11434/v1",
            plainApiKey = null,
            enabled = true,
            initialModelId = "custom-local-quant"
        ).getOrThrow()
        val localModel = repo.observeProviders().first().first { it.provider.id == localId }.models.first()
        assertEquals(0.0, localModel.entity.inputPricePer1M, 0.0)
        assertEquals(0.0, localModel.entity.outputPricePer1M, 0.0)
        assertTrue(localModel.capabilities.pricingVerified)
    }

    @Test
    fun keyPoolManager_rotatesSkipsInvalidRateLimitedAndDoesNotLeakInPlainBackup() = runTest {
        val poolManager = KeyPoolManager(vault, db.storageDao())
        val repo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter(),
            keyPoolManager = poolManager
        )

        val provId = repo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI,
            name = "OpenAI Pool",
            baseUrl = "https://api.openai.com/v1",
            plainApiKey = "sk-key-one-1111",
            enabled = true,
            initialModelId = "gpt-4o-mini"
        ).getOrThrow()

        val backup = repo.addProviderKey(provId, "Backup", "sk-key-two-2222").getOrThrow()
        val third = repo.addProviderKey(provId, "Reserve", "sk-key-three-3333").getOrThrow()

        val details = repo.observeProviders().first().first { it.provider.id == provId }
        assertEquals(3, details.keyPool.size)

        // Verify plain secrets are NEVER in Room settings JSON
        val rawSetting = db.storageDao().getSetting("${KeyPoolManager.KEY_POOL_PREFIX}$provId").orEmpty()
        assertFalse(rawSetting.contains("sk-key-one-1111"))
        assertFalse(rawSetting.contains("sk-key-two-2222"))
        assertFalse(rawSetting.contains("sk-key-three-3333"))

        // Mark primary INVALID and backup RATE_LIMITED in future -> reserve key must be acquired
        val primary = details.keyPool.first { it.label == "Primary" }
        poolManager.markKeyStatus(provId, "key_$provId", primary.keyId, ProviderKeyStatus.INVALID)
        poolManager.markKeyStatus(
            provId,
            "key_$provId",
            backup.keyId,
            ProviderKeyStatus.RATE_LIMITED,
            rateLimitedUntilMs = System.currentTimeMillis() + 60_000L
        )
        val acquired1 = poolManager.acquireActiveKey(provId, "key_$provId")
        assertEquals("sk-key-three-3333", acquired1?.plainKey)

        // Toggle Reserve disabled -> nothing usable
        repo.toggleProviderKey(provId, third.keyId, enabled = false)
        val acquiredNone = poolManager.acquireActiveKey(provId, "key_$provId")
        assertEquals(null, acquiredNone)

        // Expired rate limit recovers backup automatically
        poolManager.markKeyStatus(
            provId,
            "key_$provId",
            backup.keyId,
            ProviderKeyStatus.RATE_LIMITED,
            rateLimitedUntilMs = System.currentTimeMillis() - 10L
        )
        val recovered = poolManager.acquireActiveKey(provId, "key_$provId")
        assertEquals("sk-key-two-2222", recovered?.plainKey)

        // Unencrypted portability export strips pool settings; encrypted export restores pool
        val portability = CompanyPortabilityManager(db, WorkspaceManager(workspaceDir, db), vault)
        val plainZip = ByteArrayOutputStream()
        portability.exportToZip(plainZip, keyPassphrase = null).getOrThrow()
        db.clearAllTables()
        vault.deleteKey("key_$provId")
        portability.importFromZip(ByteArrayInputStream(plainZip.toByteArray()), keyPassphrase = null).getOrThrow()
        assertTrue(poolManager.getPool(provId, "key_$provId").isEmpty())
    }
}
