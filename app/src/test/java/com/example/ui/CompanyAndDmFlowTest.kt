package com.example.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.security.KeyVault
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.EmptyToolExecutor
import com.example.domain.engine.HookEngine
import com.example.domain.engine.RulesManager
import com.example.domain.models.AppLanguage
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.MessageScope
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.repository.ModelSelection
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import com.example.ui.components.ScreenUiState
import com.example.ui.screens.CompanyContentData
import com.example.ui.screens.CompanyScreen
import com.example.ui.screens.CompanyViewModel
import com.example.ui.screens.EmployeeDmViewModel
import com.example.ui.theme.AiCompanyTheme
import com.example.ui.theme.rememberAppStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CompanyAndDmFlowTest {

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
    private var lastCapturedRequestBody: String = ""

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        lastCapturedRequestBody = ""
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
        db.close()
    }

    @Test
    fun companyScreen_rendersSeededSpecialists_filtersActiveDormant_andTogglesOrgChart() = runTest {
        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        orgRepo.ensureSeeded()
        val state = ScreenUiState.Content(
            CompanyContentData(
                departments = orgRepo.observeDepartments().first(),
                employees = orgRepo.observeEmployees().first(),
                handbook = orgRepo.getCompanyHandbook(),
                llmProviders = emptyList(),
                defaultModel = ModelSelection(null, null)
            )
        )

        composeRule.setContent {
            AiCompanyTheme(language = AppLanguage.EN) {
                val strings = rememberAppStrings(AppLanguage.EN)
                CompanyScreen(
                    strings = strings,
                    language = AppLanguage.EN,
                    state = state,
                    events = emptyFlow(),
                    onRetry = {},
                    onOpenDepartment = {},
                    onOpenEmployee = {},
                    onOpenDm = {},
                    onSaveEmployee = { _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> },
                    onMergeDepartments = { _, _ -> },
                    onSaveHandbook = {},
                    onResetHandbook = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_company").assertIsDisplayed()
        composeRule.onNodeWithText("8", substring = false)
        composeRule.onNodeWithText("Active (8)").assertIsDisplayed()
        composeRule.onNodeWithText("Dormant (11)").assertIsDisplayed()

        // Scroll LazyColumn to Executive department card
        composeRule.onNodeWithTag("company_list")
            .performScrollToNode(hasTestTag("dept_card_dept_exec"))
        composeRule.onNodeWithTag("dept_card_dept_exec").assertIsDisplayed()

        // Filter Dormant -> displays dormant CTO card inside Engineering
        composeRule.onNodeWithTag("company_list").performScrollToNode(hasTestTag("filter_dormant"))
        composeRule.onNodeWithTag("filter_dormant").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("company_list")
            .performScrollToNode(hasTestTag("dept_card_dept_engineering"))
        composeRule.onNodeWithTag("employee_row_emp_cto").assertIsDisplayed()

        // Reset filter to All & switch to Org Chart mode
        composeRule.onNodeWithTag("company_list").performScrollToNode(hasTestTag("filter_all"))
        composeRule.onNodeWithTag("filter_all").performClick()
        composeRule.onNodeWithTag("mode_orgchart_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("company_list")
            .performScrollToNode(hasTestTag("employee_row_emp_ceo"))
        composeRule.onNodeWithTag("employee_row_emp_ceo").assertIsDisplayed()
    }

    @Test
    fun editEmployeeModel_andSendDm_usesUpdatedModel_enforcesRoleSystemPrompt_andRecordsUsage() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                lastCapturedRequestBody = buf.readUtf8()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"id":"chatcmpl-1","choices":[{"message":{"role":"assistant","content":"That legal contract review belongs to Legal & Compliance Advisor (Reem Al-Tamimi). Handing off."}}],"usage":{"prompt_tokens":120,"completion_tokens":24}}"""
                            .toResponseBody()
                    )
                    .build()
            }
            .build()

        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = client,
            rateLimiter = ProviderRateLimiter()
        )
        orgRepo.ensureSeeded()

        val provId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI,
            name = "OpenAI",
            baseUrl = "https://api.openai.com",
            plainApiKey = "sk-test-1234",
            enabled = true,
            initialModelId = "gpt-4o"
        ).getOrThrow()
        provRepo.saveModel(
            providerId = provId,
            modelId = "gpt-4o-mini-custom",
            capabilities = ProviderCapabilities(streaming = false),
            inputPricePer1M = 0.15,
            outputPricePer1M = 0.60
        )

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val executor = FallbackLlmExecutor(provRepo)
        val companyVm = CompanyViewModel(orgRepo, provRepo)
        val rulesManager = RulesManager(db.storageDao())
        val hookEngine = HookEngine(db.agentV5Dao(), db.storageDao(), rulesManager)
        val agentRuntime = AgentRuntime(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = resolver,
            fallbackExecutor = executor,
            toolExecutor = EmptyToolExecutor(),
            hookEngine = hookEngine,
            rulesManager = rulesManager
        )
        val dmVm = EmployeeDmViewModel(
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            collaborationDao = db.collaborationDao(),
            modelResolver = resolver,
            fallbackExecutor = executor,
            agentRuntime = agentRuntime
        )

        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dmVm.uiState.collect()
        }

        // Update SWE specialist model via CompanyViewModel
        val swe = orgRepo.getEmployee("emp_swe")!!
        companyVm.saveEmployee(
            existing = swe,
            departmentId = swe.departmentId,
            managerId = swe.managerId,
            name = swe.name,
            nameAr = swe.nameAr,
            title = swe.title,
            titleAr = swe.titleAr,
            bio = swe.bio,
            experienceYears = swe.experienceYears,
            expertiseList = listOf("Kotlin", "Systems"),
            personality = swe.personality,
            commStyle = swe.commStyle,
            authority = swe.authority,
            allowedTools = listOf("file.read", "calc.eval"),
            providerId = provId,
            modelId = "gpt-4o-mini-custom",
            fallbackProviderId = null,
            fallbackModelId = null,
            temperature = 0.25,
            rolePrompt = swe.rolePrompt,
            status = EmployeeStatus.ACTIVE
        )

        var updatedModel: String? = null
        repeat(40) {
            updatedModel = orgRepo.getEmployee("emp_swe")?.modelId
            if (updatedModel == "gpt-4o-mini-custom") return@repeat
            withContext(Dispatchers.Default) { delay(25) }
        }
        assertEquals("gpt-4o-mini-custom", updatedModel)

        dmVm.openEmployee("emp_swe")
        dmVm.sendMessage("Please draft an NDA legal contract for me.", AppLanguage.EN)

        var dmMessages = emptyList<com.example.data.room.entity.MessageEntity>()
        repeat(40) {
            dmMessages = db.collaborationDao().observeMessages(MessageScope.DM, "emp_swe").first()
            if (dmMessages.size >= 2) return@repeat
            withContext(Dispatchers.Default) { delay(25) }
        }

        assertEquals(2, dmMessages.size)
        assertTrue(dmMessages.last().content.contains("Legal"))
        assertTrue(lastCapturedRequestBody.contains("gpt-4o-mini-custom"))
        assertTrue(lastCapturedRequestBody.contains("Company Handbook"))
        assertTrue(lastCapturedRequestBody.contains("Boundaries:"))

        val totalSpendUsd = db.storageDao().observeTotalSpendUsd().first()
        assertTrue(totalSpendUsd > 0.0)
        assertEquals(120, dmVm.uiState.value.lastInTokens)
        assertEquals(24, dmVm.uiState.value.lastOutTokens)
        collectJob.cancel()
    }
}
