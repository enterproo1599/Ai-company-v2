package com.example.domain.usecases

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.providers.ProviderCircuitBreaker
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProjectRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.KeyVault
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.domain.models.ChatMessage
import com.example.domain.models.CircuitStatus
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LiveRouteSnapshot
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RoutingProfile
import com.example.domain.models.RoutingRequest
import com.example.domain.models.StreamEvent
import com.example.ui.AiCompanyShell
import com.example.ui.MainUiState
import com.example.ui.SettingsContentData
import com.example.ui.components.ScreenUiState
import com.example.ui.screens.CommandViewModel
import com.example.ui.screens.RoutingUiState
import com.example.ui.theme.AiCompanyTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Phase3RoutingAndCircuitBreakerTest {

    @get:Rule
    val composeRule = createComposeRule()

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
    private lateinit var rateLimiter: ProviderRateLimiter
    private lateinit var circuitBreaker: ProviderCircuitBreaker
    private lateinit var provRepo: ProviderRepositoryImpl
    private lateinit var orgRepo: OrganizationRepositoryImpl
    private lateinit var router: ProviderRouter

    private fun testEmployee(
        id: String,
        deptId: String,
        name: String,
        nameAr: String,
        title: String,
        status: EmployeeStatus = EmployeeStatus.ACTIVE,
        providerId: String? = null,
        modelId: String? = null
    ) = EmployeeEntity(
        id = id,
        departmentId = deptId,
        managerId = null,
        name = name,
        nameAr = nameAr,
        avatarSeed = id,
        title = title,
        titleAr = title,
        bio = "Bio for $name",
        experienceYears = 5,
        expertiseJson = "[]",
        personality = "Analytical",
        commStyle = "Concise",
        authority = "Standard",
        allowedToolsJson = "[]",
        providerId = providerId,
        modelId = modelId,
        rolePrompt = "Role prompt",
        status = status
    )

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        rateLimiter = ProviderRateLimiter()
        circuitBreaker = ProviderCircuitBreaker(failureThreshold = 3, transientCooldownMs = 30_000L)

        val okClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("openrouter.ai") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body("""{"error":{"message":"Rate limit hit"}}""".toResponseBody())
                        .build()
                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"candidates":[{"content":{"parts":[{"text":"Healthy response"}]},"finishReason":"STOP"}]}""".toResponseBody())
                        .build()
                }
            }
            .build()

        provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = okClient,
            rateLimiter = rateLimiter
        )
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        router = ProviderRouter(
            providerRepository = provRepo,
            organizationDao = db.organizationDao(),
            storageDao = db.storageDao(),
            circuitBreaker = circuitBreaker,
            rateLimiter = rateLimiter,
            projectDao = db.projectDao()
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun circuitBreaker_transitionsOpenHalfOpenClosed_andAuthErrorOpensImmediately() {
        var now = 1_000L
        val cb = ProviderCircuitBreaker(
            failureThreshold = 3,
            transientCooldownMs = 10_000L,
            timeProvider = { now }
        )
        assertTrue(cb.canAttempt("p1"))
        assertEquals(CircuitStatus.CLOSED, cb.getState("p1").status)

        cb.recordFailure("p1", 500, "err 1")
        cb.recordFailure("p1", 500, "err 2")
        assertEquals(CircuitStatus.CLOSED, cb.getState("p1").status)
        assertTrue(cb.canAttempt("p1"))

        cb.recordFailure("p1", 500, "err 3")
        assertEquals(CircuitStatus.OPEN, cb.getState("p1").status)
        assertFalse(cb.canAttempt("p1"))

        now += 10_001L
        assertTrue(cb.canAttempt("p1"))
        assertEquals(CircuitStatus.HALF_OPEN, cb.getState("p1").status)

        cb.recordFailure("p1", 503, "probe fail")
        assertEquals(CircuitStatus.OPEN, cb.getState("p1").status)
        assertFalse(cb.canAttempt("p1"))

        cb.reset("p1")
        assertEquals(CircuitStatus.CLOSED, cb.getState("p1").status)
        assertTrue(cb.canAttempt("p1"))

        cb.recordFailure("p2", 401, "Invalid API key")
        assertEquals(CircuitStatus.OPEN, cb.getState("p2").status)
        assertFalse(cb.canAttempt("p2"))
    }

    @Test
    fun providerRouter_enforcesHierarchyOverrides_profileScoring_andRateLimitPersistence() = runTest {
        db.organizationDao().upsertDepartments(
            listOf(
                DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Software", "KPI", null),
                DepartmentEntity("dept_fin", "Finance", "المالية", "Finance", "KPI", null)
            )
        )
        db.organizationDao().upsertEmployees(
            listOf(testEmployee("emp_dev", "dept_eng", "Maya", "مايا", "Senior Engineer"))
        )

        val priceyId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI,
            name = "OpenAI Flagship",
            baseUrl = "https://api.openai.com",
            plainApiKey = "sk-openai-123",
            enabled = true,
            initialModelId = "gpt-5.2"
        ).getOrThrow()
        provRepo.saveModel(
            providerId = priceyId,
            modelId = "gpt-5.2",
            capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 400_000, streaming = true),
            inputPricePer1M = 10.0,
            outputPricePer1M = 30.0
        )

        val localId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI_COMPAT,
            name = "Self-Hosted NIM LAN",
            baseUrl = "http://192.168.1.50:8000",
            plainApiKey = null,
            enabled = true,
            initialModelId = "qwen3-coder-local"
        ).getOrThrow()
        provRepo.saveModel(
            providerId = localId,
            modelId = "qwen3-coder-local",
            capabilities = ProviderCapabilities(toolCalling = false, contextWindow = 32_000, streaming = true),
            inputPricePer1M = 0.0,
            outputPricePer1M = 0.0
        )

        // Clear auto-promoted first-provider default so profile weights decide without a company-default override
        db.storageDao().deleteSetting(com.example.data.repositories.ProviderRepositoryImpl.KEY_DEFAULT_PROVIDER_ID)
        db.storageDao().deleteSetting(com.example.data.repositories.ProviderRepositoryImpl.KEY_DEFAULT_MODEL_ID)

        // Before company default override is set, SPEED_LOCAL strongly prefers local LAN endpoint
        router.setRoutingProfile(RoutingProfile.SPEED_LOCAL)
        val speedCandidates = router.rankCandidates(RoutingRequest(employee = null))
        assertEquals(ModelRoute(localId, "qwen3-coder-local"), speedCandidates.first().route)

        router.setDefaultRoute(priceyId, "gpt-5.2")

        router.setRoutingProfile(RoutingProfile.QUALITY_FIRST)
        val emp = db.organizationDao().getEmployee("emp_dev")!!
        val qualityTop = router.rankCandidates(RoutingRequest(employee = emp, requireTools = true)).first()
        assertEquals(ModelRoute(priceyId, "gpt-5.2"), qualityTop.route)

        router.setDepartmentRoute("dept_eng", localId, "qwen3-coder-local")
        assertEquals(
            ModelRoute(localId, "qwen3-coder-local"),
            router.resolveRoutes(RoutingRequest(employee = emp)).primary
        )

        router.setProjectRoute("proj_1", priceyId, "gpt-5.2")
        assertEquals(
            ModelRoute(priceyId, "gpt-5.2"),
            router.resolveRoutes(RoutingRequest(employee = emp, projectId = "proj_1")).primary
        )

        router.setTaskRoute("task_99", localId, "qwen3-coder-local")
        assertEquals(
            ModelRoute(localId, "qwen3-coder-local"),
            router.resolveRoutes(RoutingRequest(employee = emp, projectId = "proj_1", taskId = "task_99")).primary
        )

        router.saveProviderRateLimit(priceyId, maxConcurrent = 5, minIntervalMs = 250L)
        rateLimiter.configureProvider(priceyId, 1, 1000L)
        router.syncSavedRateLimits()
        val synced = rateLimiter.getLimitSettings(priceyId)
        assertEquals(5, synced.maxConcurrent)
        assertEquals(250L, synced.minIntervalMs)
    }

    @Test
    fun bulkApply_reset_andUndo_restoreExactState_andExecutorTracks429() = runTest {
        val pOpenRouter = provRepo.saveProvider(null, ProviderType.OPENAI_COMPAT, "OpenRouter", "https://openrouter.ai/api", "sk-or-1", true, "model-429").getOrThrow()
        val pGemini = provRepo.saveProvider(null, ProviderType.GEMINI, "Gemini", "https://generativelanguage.googleapis.com", "sk-gem-1", true, "gemini-2.5-flash").getOrThrow()
        provRepo.saveModel(pGemini, "gemini-2.5-flash", ProviderCapabilities(streaming = false), 0.3, 2.5)

        db.organizationDao().upsertDepartments(
            listOf(
                DepartmentEntity("dept_a", "Dept A", "أ", "A", "KPI", null),
                DepartmentEntity("dept_b", "Dept B", "ب", "B", "KPI", null)
            )
        )
        db.organizationDao().upsertEmployees(
            listOf(
                testEmployee("e1", "dept_a", "One", "١", "Eng"),
                testEmployee("e2", "dept_b", "Two", "٢", "Fin", providerId = pOpenRouter, modelId = "old_m"),
                testEmployee("e3", "dept_a", "Dormant", "٣", "HR", status = EmployeeStatus.DORMANT)
            )
        )

        val count = router.applyToAllActiveEmployees(pGemini, "gemini-2.5-flash")
        assertEquals(2, count)
        assertEquals("gemini-2.5-flash", db.organizationDao().getEmployee("e1")?.modelId)
        assertEquals("gemini-2.5-flash", db.organizationDao().getEmployee("e2")?.modelId)
        assertNull(db.organizationDao().getEmployee("e3")?.modelId)

        assertTrue(router.undoLastSwitch().isSuccess)
        assertNull(db.organizationDao().getEmployee("e1")?.modelId)
        assertEquals("old_m", db.organizationDao().getEmployee("e2")?.modelId)

        router.setDepartmentRoute("dept_a", pGemini, "gemini-2.5-flash")
        val cleared = router.resetAllOverrides()
        assertEquals(2, cleared)
        assertNull(db.organizationDao().getEmployee("e2")?.modelId)
        assertTrue(router.undoLastSwitch().isSuccess)
        assertEquals("old_m", db.organizationDao().getEmployee("e2")?.modelId)

        val executor = FallbackLlmExecutor(provRepo, circuitBreaker, rateLimiter)
        val events = executor.execute(
            routes = com.example.domain.models.ResolvedEmployeeRoutes(
                primary = ModelRoute(pOpenRouter, "model-429"),
                fallback = ModelRoute(pGemini, "gemini-2.5-flash"),
                candidates = listOf(ModelRoute(pOpenRouter, "model-429"), ModelRoute(pGemini, "gemini-2.5-flash"))
            ),
            requestFactory = { route ->
                LlmRequest(model = route.modelId, messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("hi")))))
            }
        ).toList()

        assertTrue(events.any { it is StreamEvent.TextDelta && it.text.contains("Healthy response") })
        assertEquals(1, rateLimiter.getLoadSnapshot(pOpenRouter).recentRateLimitHits)
        assertEquals(1, circuitBreaker.getState(pOpenRouter).consecutiveFailures)
        assertEquals(CircuitStatus.CLOSED, circuitBreaker.getState(pGemini).status)
    }

    @Test
    fun slashCommands_andCommandViewModelInterception_switchRoutesWithoutCreatingProjects() = runBlocking {
        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Eng", "KPI", null))
        )
        db.organizationDao().upsertEmployees(
            listOf(testEmployee("emp_maya", "dept_eng", "Maya", "مايا", "Dev"))
        )
        val provId = provRepo.saveProvider(null, ProviderType.GEMINI, "Gemini", "https://generativelanguage.googleapis.com", "sk-1", true, "gemini-2.5-pro").getOrThrow()
        provRepo.saveModel(provId, "gemini-2.5-flash", ProviderCapabilities(), 0.3, 2.5)

        val handler = RoutingSlashCommandHandler(router, provRepo, db.organizationDao(), db.projectDao())

        val cmdOutcome = handler.handleIfCommand("/switch profile cost", SlashCommandContext.COMMAND_DESK)
        assertTrue(cmdOutcome is SlashCommandOutcome.Handled)
        assertEquals(RoutingProfile.COST_SAVER, router.getRoutingProfile())

        val deptOutcome = handler.handleIfCommand("/switch dept Engineering gemini-2.5-flash", SlashCommandContext.COMMAND_DESK)
        assertTrue(deptOutcome is SlashCommandOutcome.Handled)
        assertEquals("$provId|gemini-2.5-flash", db.storageDao().getSetting("${ProviderRouter.KEY_DEPT_ROUTE_PREFIX}dept_eng"))

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo, router)
        val executor = FallbackLlmExecutor(provRepo, circuitBreaker, rateLimiter)
        val projectRepo = ProjectRepositoryImpl(
            database = db,
            projectDao = db.projectDao(),
            organizationRepository = orgRepo,
            ceoIntakeAgent = CeoIntakeAgent(db.organizationDao(), provRepo, resolver, executor),
            cooRoutingAgent = CooRoutingAgent(db.organizationDao(), provRepo, resolver, executor),
            pmoPlanningAgent = PmoPlanningAgent(db.organizationDao(), resolver, executor, provRepo)
        )
        val cmdVm = CommandViewModel(projectRepo, null, handler)
        cmdVm.submitRequest("/model gemini-2.5-flash", AppLanguage.EN)
        repeat(25) {
            shadowOf(Looper.getMainLooper()).idle()
            if (provRepo.observeDefaultModel().first().modelId == "gemini-2.5-flash") return@repeat
            Thread.sleep(20)
        }

        assertEquals(0, db.projectDao().getAllProjects().size)
        assertEquals("gemini-2.5-flash", provRepo.observeDefaultModel().first().modelId)
    }

    @Test
    fun topBarRouteChip_opensQuickSwitcherSheet_andNavigatesToRoutingScreen() {
        val sampleState = RoutingUiState(
            liveSnapshot = LiveRouteSnapshot(
                activeProfile = RoutingProfile.BALANCED,
                defaultRoute = ModelRoute("p1", "gpt-5.2"),
                defaultProviderName = "OpenAI"
            )
        )
        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                AiCompanyShell(
                    uiState = MainUiState(
                        language = AppLanguage.EN,
                        themeMode = AppThemeMode.DARK,
                        settingsState = ScreenUiState.Content(
                            SettingsContentData(AppLanguage.EN, AppThemeMode.DARK, true, 1)
                        )
                    ),
                    routingState = sampleState,
                    onLanguageChange = {},
                    onThemeModeChange = {},
                    onRetrySettings = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("topbar_route_chip").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quick_route_switcher_sheet").assertIsDisplayed()

        composeRule.onNodeWithTag("quick_switch_open_health_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_routing").assertIsDisplayed()
    }
}
