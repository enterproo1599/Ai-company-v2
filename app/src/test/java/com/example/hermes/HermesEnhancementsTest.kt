package com.example.hermes

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.bridge.TermuxBridgeClient
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.room.entity.UsageRecordEntity
import com.example.data.security.KeyVault
import com.example.data.tools.DeviceFileTools
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.CommandTerminalEngine
import com.example.domain.engine.ContinuousLearningEngine
import com.example.domain.engine.EmployeeRewardManager
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.SkillManager
import com.example.domain.engine.TaskResultPayload
import com.example.domain.engine.TerminalMode
import kotlinx.serialization.json.Json
import com.example.domain.engine.ToolCallTraceEntry
import com.example.domain.engine.TurnOutcome
import com.example.domain.models.CompanyLimitsConfig
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HermesEnhancementsTest {

    private class InMemoryVault : KeyVault {
        private val map = mutableMapOf<String, String>()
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
    private lateinit var orgRepo: OrganizationRepositoryImpl
    private lateinit var operationRecorder: OperationEventRecorder
    private lateinit var rewardManager: EmployeeRewardManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        workspaceDir = File(context.cacheDir, "ws_enhancements_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        operationRecorder = OperationEventRecorder(db)
        rewardManager = EmployeeRewardManager(db, operationRecorder)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    @Test
    fun extractThoughtBlock_parsesThoughtThinkAndThinkingTags() {
        val dummyClient = OkHttpClient()
        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = dummyClient,
            rateLimiter = ProviderRateLimiter()
        )
        val loop = AgentTurnLoop(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo),
            fallbackExecutor = FallbackLlmExecutor(provRepo),
            rewardManager = rewardManager
        )

        val (thought1, clean1) = loop.extractThoughtBlock("<thought>Plan step 1 carefully</thought>\nSummary: Done.")
        assertEquals("Plan step 1 carefully", thought1)
        assertEquals("Summary: Done.", clean1)

        val (thought2, clean2) = loop.extractThoughtBlock("<thinking>Diagnosing failure</thinking>Final response")
        assertEquals("Diagnosing failure", thought2)
        assertEquals("Final response", clean2)

        val (thought3, clean3) = loop.extractThoughtBlock("<think>Inspecting files</think>\nOutput")
        assertEquals("Inspecting files", thought3)
        assertEquals("Output", clean3)

        val (thought4, clean4) = loop.extractThoughtBlock("Plain answer without tags")
        assertNull(thought4)
        assertEquals("Plain answer without tags", clean4)
    }

    @Test
    fun budgetCapsDisabled_bypassesDailyAndTaskCapPause() = runBlocking {
        val llmClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val jsonReply = """{"choices":[{"message":{"role":"assistant","content":"<thought>Rapid execution despite high historical cost.</thought>\nSummary: Task finished smoothly.\nDecisions: Executed unrestricted.\nEvidence and Sources: None.\nAssumptions: None.\nRisks: None.\nNext steps: Done."}}],"usage":{"prompt_tokens":120,"completion_tokens":45}}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonReply.toResponseBody())
                    .build()
            }
            .build()

        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = llmClient,
            rateLimiter = ProviderRateLimiter()
        )
        orgRepo.ensureSeeded()
        val provId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI,
            name = "OpenAI",
            baseUrl = "https://api.openai.com",
            plainApiKey = "sk-test-unrestricted",
            enabled = true,
            initialModelId = "gpt-4o"
        ).getOrThrow()
        provRepo.saveModel(
            providerId = provId,
            modelId = "gpt-4o",
            capabilities = ProviderCapabilities(streaming = false, toolCalling = true, contextWindow = 32_000),
            inputPricePer1M = 1.0,
            outputPricePer1M = 2.0
        )

        val now = System.currentTimeMillis()
        val proj = ProjectEntity(
            id = "proj_unrestricted",
            title = "Unrestricted Token Test",
            request = "Run task without budget pause",
            status = ProjectStatus.EXECUTING,
            language = "en",
            briefJson = null,
            planJson = null,
            planLocked = true,
            budgetCapUsd = 0.50,
            spentUsd = 2.00,
            createdAt = now
        )
        val task = TaskEntity(
            id = "task_unrestricted",
            projectId = proj.id,
            title = "Fast Report",
            description = "Deliver report",
            ownerId = "emp_ceo",
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Report delivered.",
            status = TaskStatus.InProgress,
            createdAt = now,
            updatedAt = now
        )
        db.projectDao().upsertProject(proj)
        db.projectDao().upsertTask(task)

        // Exceed daily spend cap intentionally
        db.storageDao().putSetting(SettingEntity(AgentTurnLoop.KEY_DAILY_SPEND_CAP_USD, "1.00"))
        db.storageDao().insertUsageRecord(
            UsageRecordEntity(
                id = "u_over_cap",
                projectId = proj.id,
                employeeId = "emp_ceo",
                providerId = provId,
                model = "gpt-4o",
                inTokens = 1000,
                outTokens = 500,
                costUsd = 5.00,
                createdAt = now
            )
        )

        // Turn OFF budget caps in Settings
        db.storageDao().putSetting(SettingEntity(CompanyLimitsConfig.KEY_BUDGET_CAPS_ENABLED, "false"))
        val loadedConfig = CompanyLimitsConfig.load(db.storageDao())
        assertFalse(loadedConfig.budgetCapsEnabled)

        val loop = AgentTurnLoop(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo),
            fallbackExecutor = FallbackLlmExecutor(provRepo),
            operationRecorder = operationRecorder,
            rewardManager = rewardManager
        )

        val outcome = loop.executeTask(proj, task)
        assertTrue("Expected TurnOutcome.Success when budget caps are disabled, got $outcome", outcome is TurnOutcome.Success)
        val success = outcome as TurnOutcome.Success
        val payload = Json { ignoreUnknownKeys = true }.decodeFromString<TaskResultPayload>(success.resultJson)
        assertEquals(165, payload.totalTokens)
        assertEquals(listOf("Rapid execution despite high historical cost."), payload.thoughts)
        assertEquals("165", payload.formattedTokens())
    }

    @Test
    fun employeeRewardManager_awardsBadgesAndRecordsEvent() = runBlocking {
        orgRepo.ensureSeeded()
        val emp = orgRepo.getEmployee("emp_ceo")!!

        val awarded = rewardManager.evaluateAndAward(
            employee = emp,
            projectId = "proj_r1",
            taskId = "task_r1",
            stepsTaken = 2,
            traceEntries = listOf(
                ToolCallTraceEntry(
                    step = 1,
                    tool = "termux.exec",
                    source = "termux",
                    argumentsJson = """{"command":"ls"}""",
                    durationMs = 15L,
                    success = false,
                    outputPreview = "not found",
                    thought = "Let me check directory"
                ),
                ToolCallTraceEntry(
                    step = 2,
                    tool = "file.write",
                    source = "workspace",
                    argumentsJson = """{"path":"report.pdf","content":"..."}""",
                    durationMs = 20L,
                    success = true,
                    outputPreview = "Saved PDF"
                )
            ),
            hasHadFailures = true,
            generatedDoc = true
        )

        val badgeIds = awarded.map { it.id }.toSet()
        assertTrue(badgeIds.contains("speed_master"))
        assertTrue(badgeIds.contains("problem_solver"))
        assertTrue(badgeIds.contains("doc_artisan"))
        assertTrue(badgeIds.contains("terminal_master"))

        val profile = rewardManager.getProfile(emp.id)
        assertTrue(profile.totalXp > 500)
        assertTrue(profile.level >= 2)
        assertEquals(1, profile.totalTasksCompleted)

        val events = operationRecorder.observeOperations(20).first()
        assertTrue(events.any { it.category == "REWARD" && it.employeeId == emp.id })
    }

    @Test
    fun commandTerminalEngine_runsBuiltinsAndLocalShell() = runBlocking {
        val learningEngine = ContinuousLearningEngine(db)
        val skillManager = SkillManager(db, operationRecorder)
        val hermesMemory = HermesMemoryEngine(db, learningEngine, operationRecorder)
        val termuxClient = TermuxBridgeClient(context, db, vault, OkHttpClient(), operationRecorder)
        val terminal = CommandTerminalEngine(
            database = db,
            workspaceManager = workspaceManager,
            deviceFileTools = DeviceFileTools(context, db),
            termuxBridgeClient = termuxClient,
            hermesMemoryEngine = hermesMemory,
            skillManager = skillManager,
            operationRecorder = operationRecorder
        )

        val calcRes = terminal.execute("calc 25 * 4", TerminalMode.LOCAL)
        assertTrue(calcRes.success)
        assertTrue(calcRes.output.contains("100"))

        val shellRes = terminal.execute("echo hermes_terminal_ready", TerminalMode.LOCAL)
        assertTrue("Expected shell echo success, got: ${shellRes.output}", shellRes.success)
        assertTrue(shellRes.output.contains("hermes_terminal_ready"))

        val blockedRes = terminal.execute("rm -rf /", TerminalMode.LOCAL)
        assertFalse(blockedRes.success)
        assertTrue(blockedRes.output.contains("BLOCKED"))
    }
}
