package com.example.domain.usecases

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.KeyVault
import com.example.domain.models.ChatMessage
import com.example.domain.models.EmployeeModelConfig
import com.example.domain.models.EmployeeStatus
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class FallbackModelWiringTest {

    private class InMemoryVault : KeyVault {
        private val map = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private lateinit var db: AppDatabase
    private lateinit var vault: InMemoryVault

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun employeeFallbackModel_persistsInRoom_resolvesRoutes_andFailsOverAutomatically() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("anthropic")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("""{"error":{"message":"Bad Anthropic key"}}""".toResponseBody())
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"candidates":[{"content":{"parts":[{"text":"Fallback Gemini answer"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":6}}"""
                                .toResponseBody()
                        )
                        .build()
                }
            }
            .build()

        val repo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = client,
            rateLimiter = ProviderRateLimiter()
        )
        val resolver = EmployeeModelResolver(db.organizationDao(), repo)
        val executor = FallbackLlmExecutor(repo)

        val anthId = repo.saveProvider(
            existingId = null,
            type = ProviderType.ANTHROPIC,
            name = "Anthropic Primary",
            baseUrl = "https://api.anthropic.com",
            plainApiKey = "sk-ant-bad",
            enabled = true,
            initialModelId = "claude-3-5-sonnet-latest"
        ).getOrThrow()

        val gemId = repo.saveProvider(
            existingId = null,
            type = ProviderType.GEMINI,
            name = "Gemini Fallback",
            baseUrl = "https://generativelanguage.googleapis.com",
            plainApiKey = "AIza-good",
            enabled = true,
            initialModelId = "gemini-2.5-flash"
        ).getOrThrow()

        // Configure non-streaming on both models for deterministic unit test interceptor response
        repo.saveModel(
            providerId = anthId,
            modelId = "claude-3-5-sonnet-latest",
            capabilities = ProviderCapabilities(streaming = false),
            inputPricePer1M = 3.0,
            outputPricePer1M = 15.0
        )
        repo.saveModel(
            providerId = gemId,
            modelId = "gemini-2.5-flash",
            capabilities = ProviderCapabilities(streaming = false),
            inputPricePer1M = 0.075,
            outputPricePer1M = 0.30
        )

        db.organizationDao().upsertDepartments(
            listOf(
                DepartmentEntity(
                    id = "dept_exec",
                    name = "Executive",
                    nameAr = "الإدارة التنفيذية",
                    charter = "Exec",
                    kpis = "KPIs"
                )
            )
        )
        db.organizationDao().upsertEmployees(
            listOf(
                EmployeeEntity(
                    id = "emp_ceo",
                    departmentId = "dept_exec",
                    name = "CEO",
                    nameAr = "الرئيس التنفيذي",
                    avatarSeed = "ceo",
                    title = "Chief Executive Officer",
                    titleAr = "الرئيس التنفيذي",
                    bio = "Executive leader",
                    experienceYears = 15,
                    expertiseJson = "[]",
                    personality = "Decisive",
                    commStyle = "Direct",
                    authority = "Sign-off",
                    allowedToolsJson = "[]",
                    rolePrompt = "You are CEO",
                    status = EmployeeStatus.ACTIVE
                )
            )
        )

        // Persist primary + fallback assignment
        resolver.updateEmployeeModelConfig(
            employeeId = "emp_ceo",
            config = EmployeeModelConfig(
                providerId = anthId,
                modelId = "claude-3-5-sonnet-latest",
                fallbackProviderId = gemId,
                fallbackModelId = "gemini-2.5-flash",
                temperature = 0.3
            )
        )

        val storedEmp = db.organizationDao().getEmployee("emp_ceo")!!
        assertEquals(anthId, storedEmp.providerId)
        assertEquals(gemId, storedEmp.fallbackProviderId)
        assertEquals("gemini-2.5-flash", storedEmp.fallbackModelId)

        val routes = resolver.resolveForEmployee("emp_ceo")
        assertNotNull(routes.primary)
        assertNotNull(routes.fallback)
        assertEquals(anthId, routes.primary!!.providerId)
        assertEquals(gemId, routes.fallback!!.providerId)

        var activatedFallback = false
        val events = executor.execute(
            routes = routes,
            requestFactory = { route ->
                LlmRequest(
                    model = route.modelId,
                    messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("Status report")))),
                    temperature = routes.temperature
                )
            },
            onFallbackTriggered = { failed, fb, _ ->
                assertEquals(anthId, failed.providerId)
                assertEquals(gemId, fb.providerId)
                activatedFallback = true
            }
        ).toList()

        assertTrue(activatedFallback)
        assertEquals(
            "Fallback Gemini answer",
            events.filterIsInstance<StreamEvent.TextDelta>().single().text
        )
        assertTrue(events.none { it is StreamEvent.Error })

        // Deleting fallback provider sets fallbackProviderId to NULL cleanly via FK ON DELETE SET NULL
        repo.deleteProvider(gemId)
        val afterDelete = db.organizationDao().getEmployee("emp_ceo")!!
        assertNull(afterDelete.fallbackProviderId)
    }
}
