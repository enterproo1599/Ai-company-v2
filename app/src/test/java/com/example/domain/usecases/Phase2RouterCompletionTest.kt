package com.example.domain.usecases

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.providers.LlmErrorClass
import com.example.data.providers.LlmErrorClassifier
import com.example.data.providers.ProviderCircuitBreaker
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.security.KeyPoolManager
import com.example.data.security.KeyVault
import com.example.data.security.ProviderKeyStatus
import com.example.domain.engine.AgentToolExecutor
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.engine.TurnOutcome
import com.example.domain.models.ChatMessage
import com.example.domain.models.CircuitStatus
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.RiskLevel
import com.example.domain.models.RoutingProfile
import com.example.domain.models.StreamEvent
import com.example.domain.models.TaskStatus
import com.example.domain.models.ToolSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Phase2RouterCompletionTest {

    private class InMemoryVault : KeyVault {
        private val map = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••${it.takeLast(4)}" }
    }

    private lateinit var db: AppDatabase
    private lateinit var vault: InMemoryVault
    private lateinit var keyPoolManager: KeyPoolManager
    private lateinit var circuitBreaker: ProviderCircuitBreaker
    private lateinit var rateLimiter: ProviderRateLimiter
    private lateinit var orgRepo: OrganizationRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        keyPoolManager = KeyPoolManager(vault, db.storageDao())
        circuitBreaker = ProviderCircuitBreaker(failureThreshold = 3, transientCooldownMs = 30_000L)
        rateLimiter = ProviderRateLimiter()
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun errorClassifier_categorizesAllRequiredErrorClasses_andCircuitBreakerRespectsClientErrors() {
        assertEquals(LlmErrorClass.AUTH, LlmErrorClassifier.classify(401, "Unauthorized").errorClass)
        assertEquals(LlmErrorClass.QUOTA_EXHAUSTED, LlmErrorClassifier.classify(402, "insufficient_quota").errorClass)
        assertEquals(LlmErrorClass.RATE_LIMIT, LlmErrorClassifier.classify(429, "Too Many Requests", 30_000L).errorClass)
        assertEquals(LlmErrorClass.TRANSIENT, LlmErrorClassifier.classify(503, "Service Unavailable").errorClass)
        assertEquals(LlmErrorClass.TOOL_UNSUPPORTED, LlmErrorClassifier.classify(400, "Model does not support tool calling").errorClass)
        assertEquals(LlmErrorClass.CONTEXT_LENGTH_EXCEEDED, LlmErrorClassifier.classify(400, "maximum context_length exceeded").errorClass)
        assertEquals(LlmErrorClass.CONTENT_REFUSAL, LlmErrorClassifier.classify(400, "Rejected by content_filter").errorClass)

        val cb = ProviderCircuitBreaker(failureThreshold = 2)
        cb.recordFailure("p1", 400, "maximum context_length exceeded")
        cb.recordFailure("p1", 400, "Model does not support tool calling")
        cb.recordFailure("p1", 400, "Rejected by safety policy violation")
        assertEquals(CircuitStatus.CLOSED, cb.getState("p1").status)
        assertEquals(0, cb.getState("p1").consecutiveFailures)

        cb.recordFailure("p2", 402, "Credit balance too low")
        assertEquals(CircuitStatus.OPEN, cb.getState("p2").status)
    }

    @Test
    fun executor_rotatesBackupKeyOn401And429_beforeOpeningCircuit_andLogsAudit() = runTest {
        val seenAuthHeaders = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val auth = chain.request().header("Authorization").orEmpty()
                seenAuthHeaders.add(auth)
                when {
                    auth == "Bearer nvapi-bad-1" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("""{"error":{"message":"Invalid key 1"}}""".toResponseBody())
                        .build()
                    auth == "Bearer nvapi-rate-2" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .header("Retry-After", "25")
                        .message("Too Many Requests")
                        .body("""{"error":{"message":"Rate limit key 2"}}""".toResponseBody())
                        .build()
                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"choices":[{"message":{"content":"Rotated key succeeded"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}""".toResponseBody())
                        .build()
                }
            }
            .build()

        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = client,
            rateLimiter = rateLimiter,
            keyPoolManager = keyPoolManager
        )
        val pid = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI_COMPAT,
            name = "NVIDIA NIM",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            plainApiKey = "nvapi-bad-1",
            enabled = true,
            initialModelId = "meta/llama-3.3-70b-instruct"
        ).getOrThrow()
        provRepo.saveModel(pid, "meta/llama-3.3-70b-instruct", ProviderCapabilities(streaming = false), 0.5, 1.5)
        provRepo.addProviderKey(pid, "Backup Rate", "nvapi-rate-2").getOrThrow()
        provRepo.addProviderKey(pid, "Healthy Key", "nvapi-good-3").getOrThrow()

        val executor = FallbackLlmExecutor(provRepo, circuitBreaker, rateLimiter)
        val events = executor.execute(
            routes = ResolvedEmployeeRoutes(
                primary = ModelRoute(pid, "meta/llama-3.3-70b-instruct"),
                candidates = listOf(ModelRoute(pid, "meta/llama-3.3-70b-instruct"))
            ),
            requestFactory = { r ->
                LlmRequest(model = r.modelId, messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("ping")))))
            }
        ).toList()

        assertTrue(events.any { it is StreamEvent.TextDelta && it.text.contains("Rotated key succeeded") })
        assertEquals(listOf("Bearer nvapi-bad-1", "Bearer nvapi-rate-2", "Bearer nvapi-good-3"), seenAuthHeaders)
        assertEquals(CircuitStatus.CLOSED, circuitBreaker.getState(pid).status)

        val poolAfter = keyPoolManager.getPool(pid, "key_$pid")
        assertEquals(ProviderKeyStatus.INVALID, poolAfter.first { it.label == "Primary" }.status)
        assertEquals(ProviderKeyStatus.RATE_LIMITED, poolAfter.first { it.label == "Backup Rate" }.status)
        assertEquals(ProviderKeyStatus.VALID, poolAfter.first { it.label == "Healthy Key" }.status)

        val audits = db.storageDao().getAllAuditLogs()
        assertTrue(audits.any { it.action == "KEY_ROTATED" })
    }

    @Test
    fun forced401And429_whenKeysExhausted_failOverWithoutLosingWork() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("api.openai.com") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("""{"error":{"message":"Bad OpenAI key"}}""".toResponseBody())
                        .build()
                    url.contains("integrate.api.nvidia.com") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .header("Retry-After", "45")
                        .message("Too Many Requests")
                        .body("""{"error":{"message":"NIM quota burst"}}""".toResponseBody())
                        .build()
                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"candidates":[{"content":{"parts":[{"text":"Final healthy answer"}]},"finishReason":"STOP"}]}""".toResponseBody())
                        .build()
                }
            }
            .build()

        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = client,
            rateLimiter = rateLimiter,
            keyPoolManager = keyPoolManager
        )
        val pOpenAi = provRepo.saveProvider(null, ProviderType.OPENAI, "OpenAI", "https://api.openai.com", "sk-bad", true, "gpt-4o").getOrThrow()
        provRepo.saveModel(pOpenAi, "gpt-4o", ProviderCapabilities(streaming = false), 2.5, 10.0)
        val pNim = provRepo.saveProvider(null, ProviderType.OPENAI_COMPAT, "NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "nvapi-limit", true, "qwen-coder").getOrThrow()
        provRepo.saveModel(pNim, "qwen-coder", ProviderCapabilities(streaming = false), 0.5, 1.5)
        val pGemini = provRepo.saveProvider(null, ProviderType.GEMINI, "Gemini", "https://generativelanguage.googleapis.com", "AIza-ok", true, "gemini-2.5-flash").getOrThrow()
        provRepo.saveModel(pGemini, "gemini-2.5-flash", ProviderCapabilities(streaming = false), 0.3, 2.5)

        val executor = FallbackLlmExecutor(provRepo, circuitBreaker, rateLimiter)
        val events = executor.execute(
            routes = ResolvedEmployeeRoutes(
                primary = ModelRoute(pOpenAi, "gpt-4o"),
                fallback = ModelRoute(pNim, "qwen-coder"),
                candidates = listOf(
                    ModelRoute(pOpenAi, "gpt-4o"),
                    ModelRoute(pNim, "qwen-coder"),
                    ModelRoute(pGemini, "gemini-2.5-flash")
                )
            ),
            requestFactory = { r ->
                LlmRequest(model = r.modelId, messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("run")))))
            }
        ).toList()

        assertTrue(events.any { it is StreamEvent.TextDelta && it.text.contains("Final healthy answer") })
        assertFalse(events.any { it is StreamEvent.Error })
        assertEquals(CircuitStatus.OPEN, circuitBreaker.getState(pOpenAi).status)
        assertEquals(1, rateLimiter.getLoadSnapshot(pNim).recentRateLimitHits)
        assertEquals(CircuitStatus.CLOSED, circuitBreaker.getState(pGemini).status)

        val audits = db.storageDao().getAllAuditLogs()
        assertTrue(audits.any { it.action == "CIRCUIT_OPENED" })
        assertTrue(audits.any { it.action == "ROUTE_FAILOVER" })
    }

    @Test
    fun midRunSwitch_changesModelOnSubsequentTurnWithoutLosingWork_andProfileSlashCommandWorks() = runTest {
        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Eng", "KPI", null))
        )
        val emp = EmployeeEntity(
            id = "emp_dev",
            departmentId = "dept_eng",
            managerId = null,
            name = "Maya",
            nameAr = "مايا",
            avatarSeed = "dev",
            title = "Engineer",
            titleAr = "مهندسة",
            bio = "Dev",
            experienceYears = 5,
            expertiseJson = "[]",
            personality = "Focused",
            commStyle = "Concise",
            authority = "Standard",
            allowedToolsJson = "[\"file.write\"]",
            rolePrompt = "Write output.",
            status = EmployeeStatus.ACTIVE
        )
        db.organizationDao().upsertEmployees(listOf(emp))

        val modelsCalled = mutableListOf<String>()
        lateinit var router: ProviderRouter
        var provBId = ""

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val bodyStr = okio.Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
                if (bodyStr.contains("model-a")) {
                    modelsCalled.add("model-a")
                    // Simulate Chairman switching route mid-run after Step 1's LLM request!
                    kotlinx.coroutines.runBlocking {
                        router.setDefaultRoute(provBId, "model-b")
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"choices":[{"message":{"content":"{\"action\":\"tool_call\",\"tool\":\"file.write\",\"arguments\":{\"path\":\"out.txt\",\"content\":\"hello\"}}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":15}}"""
                                .toResponseBody()
                        )
                        .build()
                } else {
                    modelsCalled.add("model-b")
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"choices":[{"message":{"content":"{\"action\":\"final\",\"answer\":\"Completed cleanly on model-b\"}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":25,"completion_tokens":12}}"""
                                .toResponseBody()
                        )
                        .build()
                }
            }
            .build()

        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = client,
            rateLimiter = rateLimiter,
            keyPoolManager = keyPoolManager
        )
        val provAId = provRepo.saveProvider(null, ProviderType.OPENAI_COMPAT, "Provider A", "https://a.example.com/v1", "sk-a", true, "model-a").getOrThrow()
        provRepo.saveModel(provAId, "model-a", ProviderCapabilities(streaming = false, toolCalling = false), 1.0, 2.0)

        provBId = provRepo.saveProvider(null, ProviderType.OPENAI_COMPAT, "Provider B", "https://b.example.com/v1", "sk-b", true, "model-b").getOrThrow()
        provRepo.saveModel(provBId, "model-b", ProviderCapabilities(streaming = false, toolCalling = false), 1.0, 2.0)

        router = ProviderRouter(provRepo, db.organizationDao(), db.storageDao(), circuitBreaker, rateLimiter, db.projectDao())
        router.setDefaultRoute(provAId, "model-a")

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo, router)
        val executor = FallbackLlmExecutor(provRepo, circuitBreaker, rateLimiter)
        val fakeToolExecutor = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String): List<ToolSpec> =
                listOf(ToolSpec("file.write", "Write file", """{"type":"object"}"""))

            override suspend fun executeTool(
                projectId: String,
                taskId: String,
                employee: EmployeeEntity,
                toolCall: Part.ToolCall
            ): ToolExecutionOutcome = ToolExecutionOutcome(success = true, source = "workspace", content = "Wrote out.txt")
        }

        val now = System.currentTimeMillis()
        val project = ProjectEntity(
            id = "proj_mid",
            title = "Mid-Run Switch Test",
            request = "Test mid-run switching",
            language = "EN",
            status = ProjectStatus.EXECUTING,
            planLocked = true,
            createdAt = now
        )
        val task = TaskEntity(
            id = "task_mid",
            projectId = "proj_mid",
            title = "Write out.txt",
            description = "Write file then finish",
            ownerId = "emp_dev",
            reviewerId = null,
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "out.txt exists",
            status = TaskStatus.InProgress,
            createdAt = now,
            updatedAt = now
        )
        db.projectDao().upsertProject(project)
        db.projectDao().upsertTask(task)

        val loop = AgentTurnLoop(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = resolver,
            fallbackExecutor = executor,
            toolExecutor = fakeToolExecutor
        )

        val outcome = loop.executeTask(project, task)
        assertTrue(outcome is TurnOutcome.Success)
        assertEquals(listOf("model-a", "model-b"), modelsCalled)
        assertTrue((outcome as TurnOutcome.Success).resultJson.contains("Completed cleanly on model-b"))

        // Also verify /profile and /route slash commands
        val slash = RoutingSlashCommandHandler(router, provRepo, db.organizationDao(), db.projectDao())
        val profOutcome = slash.handleIfCommand("/profile quality", SlashCommandContext.COMMAND_DESK)
        assertTrue(profOutcome is SlashCommandOutcome.Handled)
        assertEquals(RoutingProfile.QUALITY_FIRST, router.getRoutingProfile())

        val routeOutcome = slash.handleIfCommand("/route utility model-a", SlashCommandContext.COMMAND_DESK)
        assertTrue(routeOutcome is SlashCommandOutcome.Handled)
        assertEquals("model-a", provRepo.observeUtilityModel().first().modelId)
    }
}
