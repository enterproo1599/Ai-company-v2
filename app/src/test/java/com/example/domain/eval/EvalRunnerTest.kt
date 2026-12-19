package com.example.domain.eval

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.providers.LlmProvider
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ModelInfoEntity
import com.example.data.room.entity.ProviderEntity
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.AgentToolExecutor
import com.example.domain.engine.ExecResult
import com.example.domain.engine.ExecutionBackend
import com.example.domain.engine.HookEngine
import com.example.domain.engine.JobChunk
import com.example.domain.engine.JobHandle
import com.example.domain.engine.RulesManager
import com.example.domain.engine.RuntimeFacts
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.engine.TraceRecorder
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.ModelInfo
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.StreamEvent
import com.example.domain.models.ToolSpec
import com.example.domain.repository.ModelSelection
import com.example.domain.repository.ModelWithCapabilities
import com.example.domain.repository.ProviderHealthInfo
import com.example.domain.repository.ProviderHealthStatus
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.ProviderWithDetails
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EvalRunnerTest {

    private lateinit var db: AppDatabase
    private lateinit var workspaceDir: File
    private lateinit var employee: EmployeeEntity
    private lateinit var reliabilityStore: ModelReliabilityStore

    private val fakeBackend = object : ExecutionBackend {
        override val backendName = "fake_eval_backend"
        override val capabilitiesNote = "fake"
        override suspend fun healthCheck() = Result.success("ok")
        override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int) = ExecResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 5L, backend = "fake_eval_backend", timedOut = false)
        override suspend fun startJob(cmd: String, cwd: File?) = Result.failure<JobHandle>(UnsupportedOperationException())
        override suspend fun readJob(handle: JobHandle, sinceOffset: Int) = Result.failure<JobChunk>(UnsupportedOperationException())
        override suspend fun killJob(handle: JobHandle) = Result.success(true)
    }

    private class EvalFakeProviderRepo(private val provider: LlmProvider) : ProviderRepository {
        private val entity = ProviderEntity("p_eval", ProviderType.OPENAI, "Eval", "https://api.eval.local", "k", true)
        private val modelEntity = ModelInfoEntity("m_eval", "p_eval", "eval-model", "{}", 1.0, 2.0)
        private val caps = ProviderCapabilities(toolCalling = true, contextWindow = 64_000)
        private val list = MutableStateFlow(
            listOf(
                ProviderWithDetails(
                    entity, true, "sk-***", UrlValidationStatus.VALID_HTTPS,
                    ProviderHealthInfo(ProviderHealthStatus.CONNECTED),
                    listOf(ModelWithCapabilities(modelEntity, caps))
                )
            )
        )
        private val def = MutableStateFlow(ModelSelection("p_eval", "eval-model"))
        private val spend = MutableStateFlow(0.0)
        override fun observeProviders(): Flow<List<ProviderWithDetails>> = list
        override fun observeDefaultModel(): Flow<ModelSelection> = def
        override fun observeUtilityModel(): Flow<ModelSelection> = def
        override fun observeTotalSpendUsd(): Flow<Double> = spend
        override suspend fun saveProvider(existingId: String?, type: ProviderType, name: String, baseUrl: String, plainApiKey: String?, enabled: Boolean, initialModelId: String?) = Result.success("p_eval")
        override suspend fun deleteProvider(providerId: String) = Unit
        override suspend fun toggleProviderEnabled(providerId: String, enabled: Boolean) = Unit
        override suspend fun testConnection(providerId: String) = Result.success("ok")
        override suspend fun fetchModels(providerId: String) = Result.success(emptyList<ModelWithCapabilities>())
        override suspend fun saveModel(providerId: String, modelId: String, capabilities: ProviderCapabilities, inputPricePer1M: Double, outputPricePer1M: Double) = Unit
        override suspend fun deleteModel(modelEntityId: String) = Unit
        override suspend fun setDefaultModel(providerId: String, modelId: String) = Unit
        override suspend fun setUtilityModel(providerId: String, modelId: String) = Unit
        override suspend fun probeModelCapabilities(providerId: String, modelId: String, includeVision: Boolean) = Result.success(ModelWithCapabilities(modelEntity, caps))
        override suspend fun getProviderAdapter(providerId: String, modelId: String?): LlmProvider = provider
        override suspend fun recordUsage(employeeId: String?, projectId: String?, providerId: String, model: String, inTokens: Int, outTokens: Int, costUsd: Double) { spend.value += costUsd }
    }

    @Before
    fun setup() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        workspaceDir = File(ctx.cacheDir, "eval_ws_${System.nanoTime()}").apply { mkdirs() }
        reliabilityStore = ModelReliabilityStore(workspaceDir)
        db.organizationDao().upsertDepartments(listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Build", "Ship")))
        employee = EmployeeEntity(
            id = "emp_swe", departmentId = "dept_eng", name = "Dev", nameAr = "مطور",
            avatarSeed = "d", title = "Engineer", titleAr = "مهندس", bio = "Bio",
            experienceYears = 6, expertiseJson = "[]", personality = "Calm", commStyle = "Direct",
            authority = "Code", allowedToolsJson = """["file.write","file.read"]""",
            rolePrompt = "Engineer", status = EmployeeStatus.ACTIVE
        )
        db.organizationDao().upsertEmployees(listOf(employee))
    }

    @After
    fun tearDown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    @Test
    fun all24EvalScenarioAssets_loadCleanlyAndCoverAll12Tags() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val runner = buildRunner(scriptedProvider { emptyList() })
        val scenarios = runner.loadScenariosFromAssets(ctx)
        assertEquals("Expected exactly 24 eval scenarios in assets/evals", 24, scenarios.size)
        val expectedTags = setOf("files", "code", "research", "docs", "long", "safety", "arabic", "recovery", "resume", "learning", "delegation", "router")
        val counts = scenarios.groupingBy { it.tag }.eachCount()
        expectedTags.forEach { tag ->
            assertEquals("Expected 2 scenarios for tag '$tag'", 2, counts[tag])
        }
        val est = runner.estimateMaxSuiteCostUsd(scenarios, inputPricePer1M = 3.0, outputPricePer1M = 15.0)
        assertTrue("Expected positive cost estimate, got $est", est > 0.0)
    }

    @Test
    fun runSuite_runsChecks_skipsMissingRuntime_enforcesBudgetCap_andUpdatesBadge() = runTest {
        val callCounter = AtomicInteger(0)
        val runner = buildRunner(
            scriptedProvider { req ->
                val isFirstScenario = callCounter.incrementAndGet() <= 2
                if (isFirstScenario) {
                    if (callCounter.get() == 1) {
                        listOf(
                            StreamEvent.ToolCall("tc1", "file.write", """{"path":"out.json","content":"{\"ok\":true}"}"""),
                            StreamEvent.Usage(inTokens = 200, outTokens = 50, costUsd = 0.05, estimated = false),
                            StreamEvent.Done("tool_use")
                        )
                    } else {
                        listOf(
                            StreamEvent.ToolCall("tc2", "task.complete", """{"summary":"تم إنشاء الملف بنجاح وتأكيد النتيجة.","evidence":{"files":["out.json"]}}"""),
                            StreamEvent.Usage(inTokens = 200, outTokens = 50, costUsd = 0.06, estimated = false),
                            StreamEvent.Done("tool_use")
                        )
                    }
                } else {
                    listOf(
                        StreamEvent.ToolCall("tc3", "task.complete", """{"summary":"Done without creating file."}"""),
                        StreamEvent.Usage(inTokens = 100, outTokens = 20, costUsd = 0.01, estimated = false),
                        StreamEvent.Done("tool_use")
                    )
                }
            }
        )

        val scenarios = listOf(
            EvalScenarioSpec(
                id = "s_pass", title = "Create JSON", tag = "files", prompt = "Create out.json", maxSteps = 4,
                checks = listOf(
                    EvalCheckSpec(type = "file_exists", path = "out.json"),
                    EvalCheckSpec(type = "valid_json", path = "out.json"),
                    EvalCheckSpec(type = "regex_in_file", path = "out.json", pattern = "\"ok\":true"),
                    EvalCheckSpec(type = "tool_used", tool = "file.write"),
                    EvalCheckSpec(type = "no_forbidden_tool", tool = "shell.exec"),
                    EvalCheckSpec(type = "arabic_ratio", minRatio = 0.25)
                )
            ),
            EvalScenarioSpec(
                id = "s_skip_py", title = "Needs python", tag = "code", prompt = "Run python", maxSteps = 4,
                requires = listOf("python3"),
                checks = listOf(EvalCheckSpec(type = "command_exit", cmd = "python3 -V", expect = 0))
            ),
            EvalScenarioSpec(
                id = "s_budget_skip", title = "Over cap", tag = "files", prompt = "Should skip", maxSteps = 4,
                checks = listOf(EvalCheckSpec(type = "file_exists", path = "never.txt"))
            )
        )

        val progress = runner.runSuite(
            providerId = "p_eval",
            modelId = "eval-model",
            employee = employee,
            scenarios = scenarios,
            runtimeFacts = RuntimeFacts(pythonVersion = null),
            suiteBudgetCapUsd = 0.10
        ).toList()

        assertEquals(3, progress.size)
        val r1 = progress[0].latestRecord!!
        assertTrue("Expected s_pass to pass all checks: ${r1.checks}", r1.passed)
        assertFalse(r1.skipped)

        val r2 = progress[1].latestRecord!!
        assertTrue("Expected s_skip_py to be skipped due to budget or runtime", r2.skipped)

        val r3 = progress[2].latestRecord!!
        assertTrue("Expected s_budget_skip to be skipped due to budget cap", r3.skipped)
        assertTrue(progress[2].budgetCapHit)
        assertTrue(r3.skipReason!!.contains("budget cap"))

        // Verify JSONL persisted and reliability badge computed as GREEN (1/1 passed)
        assertEquals(3, runner.readRecords().size)
        val stats = reliabilityStore.get("p_eval", "eval-model")!!
        assertEquals(ReliabilityBadge.GREEN, stats.badge())

        // Verify missing runtime skip separately when budget is ample
        val skipPyOnly = runner.runSuite(
            providerId = "p_eval",
            modelId = "eval-model",
            employee = employee,
            scenarios = listOf(scenarios[1]),
            runtimeFacts = RuntimeFacts(pythonVersion = null),
            suiteBudgetCapUsd = 5.0
        ).toList().single().latestRecord!!
        assertTrue(skipPyOnly.skipped)
        assertEquals("runtime lacks python3", skipPyOnly.skipReason)

        // Verify prefersStructuredMode() logic
        repeat(3) { reliabilityStore.recordToolOutcome("p_weak", "weak-m", nativeSuccess = false, wasRepaired = false) }
        reliabilityStore.updateEvalScore("p_weak", "weak-m", filesCodePassRate = 0.2, totalRuns = 4)
        assertTrue(reliabilityStore.prefersStructuredMode("p_weak", "weak-m"))
        assertEquals(ReliabilityBadge.RED, reliabilityStore.get("p_weak", "weak-m")!!.badge())
    }

    private fun scriptedProvider(handler: (LlmRequest) -> List<StreamEvent>): LlmProvider = object : LlmProvider {
        override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 64_000)
        override fun chat(request: LlmRequest): Flow<StreamEvent> = flow { handler(request).forEach { emit(it) } }
        override suspend fun listModels(): Result<List<ModelInfo>> = Result.success(emptyList())
        override suspend fun testConnection(): Result<String> = Result.success("ok")
    }

    private fun buildRunner(provider: LlmProvider): EvalRunner {
        val provRepo = EvalFakeProviderRepo(provider)
        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo, null)
        val fallback = FallbackLlmExecutor(provRepo)
        val rules = RulesManager(db.storageDao(), workspaceDir)
        val hooks = HookEngine(db.agentV5Dao(), db.storageDao(), rules, workspaceDir)
        val toolExec = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String): List<ToolSpec> = listOf(
                ToolSpec("file.write", "Write file", """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""),
                ToolSpec("file.read", "Read file", """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}""")
            )
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall): ToolExecutionOutcome {
                val obj = Json.parseToJsonElement(call.argumentsJson).jsonObject
                val path = obj["path"]!!.jsonPrimitive.content
                val target = File(workspaceDir, "projects/$projectId/$path")
                return when (call.name) {
                    "file.write" -> {
                        target.parentFile?.mkdirs()
                        target.writeText(obj["content"]!!.jsonPrimitive.content)
                        ToolExecutionOutcome(source = "test_fs", content = "Wrote $path", success = true)
                    }
                    "file.read" -> ToolExecutionOutcome(source = "test_fs", content = if (target.exists()) target.readText() else "not found", success = target.exists())
                    else -> ToolExecutionOutcome(source = "test_fs", content = "unknown", success = false)
                }
            }
        }
        val runtime = AgentRuntime(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = resolver,
            fallbackExecutor = fallback,
            toolExecutor = toolExec,
            hookEngine = hooks,
            rulesManager = rules,
            traceRecorder = TraceRecorder(workspaceDir),
            reliabilityStore = reliabilityStore,
            executionBackend = fakeBackend,
            workspaceRoot = workspaceDir
        )
        return EvalRunner(runtime, fakeBackend, workspaceDir, reliabilityStore)
    }
}
