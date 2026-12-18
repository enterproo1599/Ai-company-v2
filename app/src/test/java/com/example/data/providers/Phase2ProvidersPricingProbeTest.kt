package com.example.data.providers

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ProviderEntity
import com.example.data.security.KeyVault
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.data.tools.WorkspaceManager
import com.example.domain.models.ModelInfo
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderPresets
import com.example.domain.models.ProviderType
import com.example.domain.models.StreamEvent
import com.example.domain.usecases.CompanyPortabilityManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
class Phase2ProvidersPricingProbeTest {

    private class InMemoryVault(initial: Map<String, String> = emptyMap()) : KeyVault {
        private val map = initial.toMutableMap()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var vault: InMemoryVault
    private lateinit var workspaceDir: File
    private lateinit var workspaceManager: WorkspaceManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        workspaceDir = File(context.cacheDir, "phase2_test_ws_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    @Test
    fun presetsAndUrlValidation_includeNvidiaCloudAndSelfHostedNimLan_andParseContextWindows() = runTest {
        val cloudPreset = ProviderPresets.all.firstOrNull { it.id == "nvidia_nim" }
        val lanPreset = ProviderPresets.all.firstOrNull { it.id == "nvidia_nim_local" }

        assertNotNull(cloudPreset)
        assertNotNull(lanPreset)
        assertEquals(ProviderType.OPENAI_COMPAT, cloudPreset!!.type)
        assertEquals("https://integrate.api.nvidia.com/v1", cloudPreset.defaultBaseUrl)
        assertTrue(cloudPreset.requiresApiKey)

        assertEquals(ProviderType.LOCAL, lanPreset!!.type)
        assertEquals("http://192.168.1.100:8000/v1", lanPreset.defaultBaseUrl)
        assertFalse(lanPreset.requiresApiKey)

        assertEquals(UrlValidationStatus.VALID_HTTPS, ProviderUrlValidator.validateBaseUrl(cloudPreset.defaultBaseUrl))
        assertEquals(UrlValidationStatus.LOCAL_CLEARTEXT_WARNING, ProviderUrlValidator.validateBaseUrl(lanPreset.defaultBaseUrl))
        assertEquals(UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED, ProviderUrlValidator.validateBaseUrl("http://integrate.api.nvidia.com/v1"))

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"data":[{"id":"meta/llama-3.1-8b-instruct","max_model_len":131072},{"id":"deepseek-ai/deepseek-r1","context_length":65536}]}"""
                            .toResponseBody()
                    )
                    .build()
            }
            .build()

        val nimLocalEntity = ProviderEntity(
            id = "prov_nim_lan",
            type = ProviderType.OPENAI_COMPAT,
            name = "Self-Hosted NIM",
            baseUrl = "http://192.168.1.100:8000/v1",
            keyAlias = "unconfigured_prov_nim_lan",
            enabled = true
        )
        val adapter = OpenAiCompatProvider(nimLocalEntity, vault, client, ProviderRateLimiter())
        val models = adapter.listModels().getOrThrow()

        assertEquals(65536, models.first { it.id == "deepseek-ai/deepseek-r1" }.capabilities.contextWindow)
        assertEquals(131072, models.first { it.id == "meta/llama-3.1-8b-instruct" }.capabilities.contextWindow)
    }

    @Test
    fun pricingSafety_clampsAbsurdOrNanPrices_autoVerifiesLocalFree_andBoundsParsers() {
        assertEquals(0.0, ModelPricingCatalog.sanitizePricePer1M(Double.NaN), 0.0)
        assertEquals(0.0, ModelPricingCatalog.sanitizePricePer1M(-5.0), 0.0)
        assertEquals(ModelPricingCatalog.MAX_PRICE_PER_1M_USD, ModelPricingCatalog.sanitizePricePer1M(9_999.0), 0.0)
        assertEquals(0.0, ModelPricingCatalog.sanitizeCostUsd(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(ModelPricingCatalog.MAX_SINGLE_CALL_COST_USD, ModelPricingCatalog.sanitizeCostUsd(9_999.0), 0.0)
        assertEquals(0.0, ModelPricingCatalog.sanitizeCostUsd(-1.0), 0.0)

        // Local LAN endpoint auto-verifies $0 pricing
        val localResolved = ModelPricingCatalog.resolveDefaults(
            baseUrl = "http://192.168.1.100:8000/v1",
            modelId = "meta/llama-3.1-8b-instruct",
            requestedInPrice = 0.0,
            requestedOutPrice = 0.0,
            requestedCaps = ProviderCapabilities()
        )
        assertEquals(0.0, localResolved.inputPricePer1M, 0.0)
        assertEquals(0.0, localResolved.outputPricePer1M, 0.0)
        assertTrue(localResolved.pricingVerified)

        // Cloud known model gets reference rates but remains unverified until confirmed
        val cloudEstimate = ModelPricingCatalog.resolveDefaults(
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o-mini",
            requestedInPrice = 0.0,
            requestedOutPrice = 0.0,
            requestedCaps = ProviderCapabilities()
        )
        assertEquals(0.15, cloudEstimate.inputPricePer1M, 0.001)
        assertEquals(0.60, cloudEstimate.outputPricePer1M, 0.001)
        assertFalse(cloudEstimate.pricingVerified)

        // Explicit positive rate sets pricingVerified = true
        val explicitRate = ModelPricingCatalog.resolveDefaults(
            baseUrl = "https://api.openai.com/v1",
            modelId = "custom-model",
            requestedInPrice = 1200.0,
            requestedOutPrice = 2.0,
            requestedCaps = ProviderCapabilities()
        )
        assertEquals(500.0, explicitRate.inputPricePer1M, 0.001)
        assertEquals(2.0, explicitRate.outputPricePer1M, 0.001)
        assertTrue(explicitRate.pricingVerified)

        // ModelInfo and SSE parsers stay bounded
        val extremeModel = ModelInfo(id = "x", inputPricePer1M = Double.NaN, outputPricePer1M = 99999.0)
        assertTrue(extremeModel.estimateCostUsd(10_000_000, 10_000_000) <= 1000.0)

        val anthropicParser = AnthropicSseParser(100, Double.NaN, 9_999.0)
        val antEvents = anthropicParser.parseNonStreamingResponse(
            """{"content":[{"type":"text","text":"ok"}],"usage":{"input_tokens":1000000,"output_tokens":5000000}}"""
        )
        val antUsage = antEvents.filterIsInstance<StreamEvent.Usage>().single()
        assertEquals(1000.0, antUsage.costUsd, 0.001)

        val geminiParser = GeminiSseParser(100, -10.0, 9_999.0)
        val gemEvents = geminiParser.parseNonStreamingResponse(
            """{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":1000000,"candidatesTokenCount":5000000}}"""
        )
        val gemUsage = gemEvents.filterIsInstance<StreamEvent.Usage>().single()
        assertEquals(1000.0, gemUsage.costUsd, 0.001)
    }

    @Test
    fun capabilityProbeService_probesRealEndpoint_updatesRoomAndAuditLog() = runBlocking {
        val sseMediaType = "text/event-stream".toMediaType()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val bodyStr = chain.request().body?.let { reqBody ->
                    val buf = okio.Buffer()
                    reqBody.writeTo(buf)
                    buf.readUtf8()
                }.orEmpty()

                if (bodyStr.contains("\"tools\"")) {
                    // Simulate backend rejecting native tool calls
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(400)
                        .message("Bad Request")
                        .body("""{"error":{"message":"tools parameter not supported by this model"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    val replyText = if (bodyStr.contains("response_format")) """{"ok":true}""" else "OK"
                    val escaped = replyText.replace("\"", "\\\"")
                    val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"$escaped\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":3}}\n\ndata: [DONE]\n\n"
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "text/event-stream")
                        .body(sse.toResponseBody(sseMediaType))
                        .build()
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
        val provId = repo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI_COMPAT,
            name = "Self-Hosted NIM",
            baseUrl = "http://192.168.1.100:8000/v1",
            plainApiKey = null,
            enabled = true,
            initialModelId = "meta/llama-3.1-8b-instruct"
        ).getOrThrow()

        val probed = repo.probeModelCapabilities(
            providerId = provId,
            modelId = "meta/llama-3.1-8b-instruct",
            includeVision = false
        ).getOrThrow()

        assertTrue(probed.capabilities.streaming)
        assertTrue(probed.capabilities.jsonMode)
        assertFalse(probed.capabilities.toolCalling)
        assertTrue(probed.capabilities.pricingVerified) // LAN host
        assertNotNull(probed.capabilities.lastProbedAt)
        assertTrue(probed.capabilities.probeSummary!!.contains("tools=structured-fallback"))

        val persisted = repo.observeProviders().first().first { it.provider.id == provId }
        val persistedModel = persisted.models.first { it.entity.modelId == "meta/llama-3.1-8b-instruct" }
        assertFalse(persistedModel.capabilities.toolCalling)
        assertNotNull(persistedModel.capabilities.lastProbedAt)

        val logs = db.storageDao().getAllAuditLogs()
        assertTrue(logs.any { it.action == "CAPABILITY_PROBED" && it.detail.contains("meta/llama-3.1-8b-instruct") })
    }

    @Test
    fun passphraseProtectedZipExportAndImport_encryptsKeysAndRejectsWrongPassphrase() = runTest {
        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        orgRepo.ensureSeeded()

        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )
        val provId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI_COMPAT,
            name = "NVIDIA NIM",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            plainApiKey = "nvapi-secret-key-12345",
            enabled = true,
            initialModelId = "meta/llama-3.3-70b-instruct"
        ).getOrThrow()

        val portability = CompanyPortabilityManager(db, workspaceManager, vault)
        val encryptedZipOut = ByteArrayOutputStream()
        val exportSummary = portability.exportToZip(encryptedZipOut, keyPassphrase = "strong-passphrase").getOrThrow()
        assertEquals(1, exportSummary.encryptedKeysCount)
        val zipBytes = encryptedZipOut.toByteArray()

        // Wipe DB and vault completely
        db.clearAllTables()
        vault.deleteKey("key_$provId")
        assertFalse(vault.hasKey("key_$provId"))

        // Wrong passphrase must fail cleanly
        val badImport = portability.importFromZip(ByteArrayInputStream(zipBytes), keyPassphrase = "wrong-passphrase")
        assertTrue(badImport.isFailure)

        // Importing without passphrase succeeds for workspace/DB while keeping encrypted keys locked & provider disabled
        val lockedSummary = portability.importFromZip(ByteArrayInputStream(zipBytes), keyPassphrase = null).getOrThrow()
        assertTrue(lockedSummary.encryptedKeysLocked)
        assertEquals(0, lockedSummary.keysRestoredCount)
        assertFalse(db.providerDao().getProvider(provId)!!.enabled)

        // Importing with correct passphrase restores key and re-enables provider
        db.clearAllTables()
        val goodSummary = portability.importFromZip(ByteArrayInputStream(zipBytes), keyPassphrase = "strong-passphrase").getOrThrow()
        assertFalse(goodSummary.encryptedKeysLocked)
        assertEquals(1, goodSummary.keysRestoredCount)
        assertEquals("nvapi-secret-key-12345", vault.getKey("key_$provId"))
        assertTrue(db.providerDao().getProvider(provId)!!.enabled)
    }
}
