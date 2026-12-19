package com.example.domain.engine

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
import com.example.data.room.entity.SettingEntity
import com.example.data.security.UrlValidationStatus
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
import com.example.parity.Covers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuntimeManagerTest {

    private lateinit var db: AppDatabase
    private lateinit var workspaceRoot: File

    @Before
    fun setUp() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        workspaceRoot = Files.createTempDirectory("runtime_mgr_test").toFile()
        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Build", "Ship"))
        )
        db.organizationDao().upsertEmployees(listOf(sampleEmployee()))
    }

    @After
    fun tearDown() {
        db.close()
        workspaceRoot.deleteRecursively()
    }

    @Test
    fun probe_parsesToolVersions_cachesFor10Minutes_andPersistsToRoom() = runBlocking {
        val execCalls = AtomicInteger(0)
        var nowMs = 1_000_000L
        val fakeSidecar = object : TermuxHttpSidecarBackend(OkHttpClient(), { "http://127.0.0.1:1" }) {
            override suspend fun healthCheck(): Result<String> =
                Result.success("""{"ok":true,"version":"6.0","os":"linux","disk_free_mb":4096}""")

            override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int): ExecResult {
                execCalls.incrementAndGet()
                return ExecResult(
                    exitCode = 0,
                    stdout = """
                        __OS__=Linux
                        __PY__=Python 3.12.3
                        __NODE__=v20.11.1
                        __GIT__=git version 2.45.2
                        __PIP__=pip 24.0 from /usr/lib
                        __DF__=/dev/fuse 10240 2048 8192 20% /data
                        __NET__=ok
                    """.trimIndent(),
                    stderr = "",
                    durationMs = 12,
                    backend = backendName
                )
            }
        }
        val router = ExecutionBackendRouter(fakeSidecar, null, InternalSandboxBackend(workspaceRoot))
        val mgr = RuntimeManager(router, db.v6Dao(), db.storageDao(), workspaceRoot, nowProvider = { nowMs }, restartWaitMs = 0L)

        val first = mgr.probe("proj1")
        assertEquals("termux_http_sidecar", first.backendName)
        assertEquals("3.12.3", first.pythonVersion)
        assertEquals("20.11.1", first.nodeVersion)
        assertEquals("2.45.2", first.gitVersion)
        assertEquals("24.0", first.pipVersion)
        assertEquals(8192L, first.diskFreeMb)
        assertEquals("6.0", first.sidecarVersion)
        assertTrue(first.internetOk)
        assertEquals(1, execCalls.get())

        // Cached within 10 minutes
        nowMs += 5 * 60_000L
        mgr.probe("proj1")
        assertEquals(1, execCalls.get())

        // Expired after 10 minutes
        nowMs += 6 * 60_000L
        mgr.probe("proj1")
        assertEquals(2, execCalls.get())

        val persisted = mgr.getLastPersistedFacts("termux_http_sidecar")
        assertNotNull(persisted)
        assertEquals("3.12.3", persisted?.pythonVersion)
    }

    @Covers("shell.exec", "code.run", "shell.start")
    @Test
    fun toolsetResolver_hidesUnsupportedRuntimeTools_andKeepsThemWithTermuxFacts() {
        val tools = listOf(
            ToolSpec("file.read", "read", """{"type":"object"}"""),
            ToolSpec("shell.exec", "exec", """{"type":"object"}"""),
            ToolSpec("code.run", "code", """{"type":"object"}"""),
            ToolSpec("shell.start", "start", """{"type":"object"}"""),
            ToolSpec("shell.read", "read", """{"type":"object"}"""),
            ToolSpec("shell.kill", "kill", """{"type":"object"}""")
        )
        val sandboxFacts = RuntimeFacts(
            backendName = "internal_sandbox",
            pythonVersion = null,
            nodeVersion = null,
            supportsBackgroundJobs = false
        )
        val sandboxResolved = ToolsetResolver.resolve(tools, "run python code", runtimeFacts = sandboxFacts)
        val sandboxNames = sandboxResolved.activeTools.map { it.name } + sandboxResolved.deferredTools.map { it.name }
        assertFalse("code.run should be hidden when python & node are absent", "code.run" in sandboxNames)
        assertFalse("shell.start should be hidden without background job support", "shell.start" in sandboxNames)
        assertTrue("file.read" in sandboxNames)

        val termuxFacts = RuntimeFacts(
            backendName = "termux_http_sidecar",
            pythonVersion = "3.12.3",
            supportsBackgroundJobs = true
        )
        val termuxResolved = ToolsetResolver.resolve(tools, "run python code", runtimeFacts = termuxFacts)
        val termuxNames = termuxResolved.activeTools.map { it.name } + termuxResolved.deferredTools.map { it.name }
        assertTrue("code.run" in termuxNames)
        assertTrue("shell.start" in termuxNames)
    }

    @Test
    fun keepaliveOffline_attemptsOneRestart_andPausesAgentRuntimeWithoutBurningLlmSteps() = runBlocking {
        // 1. Recovery succeeds via PendingIntent backend
        var sidecarAlive = false
        val recoverableSidecar = object : TermuxHttpSidecarBackend(OkHttpClient(), { "http://127.0.0.1:1" }) {
            override suspend fun healthCheck(): Result<String> =
                if (sidecarAlive) Result.success("""{"ok":true}""") else Result.failure(IllegalStateException("down"))
        }
        val piStarter = object : TermuxPendingIntentBackend(ApplicationProvider.getApplicationContext()) {
            override suspend fun healthCheck(): Result<String> = Result.success("pi ready")
            override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int): ExecResult {
                sidecarAlive = true
                return ExecResult(0, "started", "", 10, backendName)
            }
        }
        db.storageDao().putSetting(SettingEntity(RuntimeManager.KEY_TERMUX_SIDECAR_EXPECTED, "true"))
        val recRouter = ExecutionBackendRouter(recoverableSidecar, piStarter, InternalSandboxBackend(workspaceRoot))
        val recMgr = RuntimeManager(recRouter, db.v6Dao(), db.storageDao(), workspaceRoot, restartWaitMs = 0L)
        val recoveryRes = recMgr.checkOrRecoverKeepalive("p1", attemptAutoRestart = true)
        assertTrue("Expected Recovered when PI restart succeeds, got $recoveryRes", recoveryRes is KeepaliveResult.Recovered)

        // 2. When sidecar remains dead, AgentRuntime pauses cleanly without calling LLM
        val closedPort = ServerSocket(0).use { it.localPort }
        val deadSidecar = TermuxHttpSidecarBackend(OkHttpClient(), { "http://127.0.0.1:$closedPort" })
        val deadPi = object : TermuxPendingIntentBackend(ApplicationProvider.getApplicationContext()) {
            override suspend fun healthCheck(): Result<String> = Result.failure(IllegalStateException("no permission"))
        }
        val deadRouter = ExecutionBackendRouter(
            deadSidecar, deadPi, InternalSandboxBackend(workspaceRoot),
            projectModeProvider = { RuntimeBackendMode.LOCAL_TERMUX }
        )
        val offlineMgr = RuntimeManager(deadRouter, db.v6Dao(), db.storageDao(), workspaceRoot, restartWaitMs = 0L)

        val llmCalls = AtomicInteger(0)
        val runtime = buildMinimalAgentRuntime(llmCalls = llmCalls, runtimeManager = offlineMgr)
        val events = runtime.run(
            RunSpec(
                runId = "offline_pause_run",
                employee = sampleEmployee(),
                goal = "Run python checks",
                projectId = "proj_offline"
            )
        ).toList()

        assertEquals("LLM should NOT be called when runtime is offline", 0, llmCalls.get())
        val paused = events.filterIsInstance<AgentEvent.Paused>().firstOrNull()
        assertNotNull(paused)
        assertTrue(paused!!.runtimeOffline)

        // 3. Continue without runtime proceeds cleanly
        val contEvents = runtime.run(
            RunSpec(
                runId = "continue_no_rt",
                employee = sampleEmployee(),
                goal = "Write summary",
                projectId = "proj_offline",
                continueWithoutRuntime = true
            )
        ).toList()
        assertTrue(llmCalls.get() >= 1)
        assertTrue(contEvents.any { it is AgentEvent.Completed })
    }

    @Test
    fun midRun60sKeepalive_detectsDroppedSidecar_andPausesCleanlyWithCheckpoint() = runBlocking {
        val sidecarHealthy = AtomicBoolean(true)
        val clockMs = AtomicLong(1_000_000L)
        val flakySidecar = object : TermuxHttpSidecarBackend(OkHttpClient(), { "http://127.0.0.1:1" }) {
            override suspend fun healthCheck(): Result<String> =
                if (sidecarHealthy.get()) Result.success("""{"ok":true,"version":"6.0"}""")
                else Result.failure(IllegalStateException("connection lost"))

            override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int): ExecResult =
                ExecResult(0, "__OS__=Linux\n__PY__=Python 3.12\n", "", 5, backendName)
        }
        val failingPi = object : TermuxPendingIntentBackend(ApplicationProvider.getApplicationContext()) {
            override suspend fun healthCheck(): Result<String> = Result.failure(IllegalStateException("no permission"))
        }
        db.storageDao().putSetting(SettingEntity(RuntimeManager.KEY_TERMUX_SIDECAR_EXPECTED, "true"))
        val router = ExecutionBackendRouter(
            flakySidecar, failingPi, InternalSandboxBackend(workspaceRoot),
            projectModeProvider = { RuntimeBackendMode.LOCAL_TERMUX }
        )
        val mgr = RuntimeManager(router, db.v6Dao(), db.storageDao(), workspaceRoot, nowProvider = { clockMs.get() }, restartWaitMs = 0L)

        val stepCount = AtomicInteger(0)
        val runtime = buildMinimalAgentRuntime(
            llmCalls = stepCount,
            runtimeManager = mgr,
            clockMs = { clockMs.get() },
            onLlmStep = { callIndex ->
                if (callIndex == 1) {
                    // Simulate 61 seconds passing & sidecar dying before step 2
                    sidecarHealthy.set(false)
                    clockMs.addAndGet(61_000L)
                    listOf(
                        StreamEvent.ToolCall("tc_1", "file.read", """{"path":"a.txt"}"""),
                        StreamEvent.Done("tool_calls")
                    )
                } else {
                    listOf(StreamEvent.TextDelta("Done"), StreamEvent.Done("stop"))
                }
            }
        )

        val events = runtime.run(
            RunSpec(
                runId = "mid_run_ka_drop",
                employee = sampleEmployee(),
                goal = "Inspect workspace",
                projectId = "proj_ka"
            )
        ).toList()

        assertEquals("Should execute step 1, then pause before step 2 on 60s keepalive failure", 1, stepCount.get())
        val paused = events.filterIsInstance<AgentEvent.Paused>().firstOrNull()
        assertNotNull("Expected Paused event on mid-run runtime drop", paused)
        assertTrue(paused!!.runtimeOffline)
        assertTrue(paused.canResume)
    }

    private fun sampleEmployee() = EmployeeEntity(
        id = "emp_dev", departmentId = "dept_eng", name = "Dev", nameAr = "مطور",
        avatarSeed = "d", title = "Engineer", titleAr = "مهندس", bio = "bio",
        experienceYears = 5, expertiseJson = "[]", personality = "calm",
        commStyle = "concise", authority = "exec", allowedToolsJson = """["file.read"]""",
        providerId = null, modelId = null, rolePrompt = "Work cleanly",
        status = EmployeeStatus.ACTIVE
    )

    private fun buildMinimalAgentRuntime(
        llmCalls: AtomicInteger,
        runtimeManager: RuntimeManager,
        clockMs: () -> Long = { System.currentTimeMillis() },
        onLlmStep: (Int) -> List<StreamEvent> = {
            listOf(StreamEvent.TextDelta("Completed cleanly without runtime."), StreamEvent.Done("stop"))
        }
    ): AgentRuntime {
        val fakeLlm = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 128_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                val n = llmCalls.incrementAndGet()
                onLlmStep(n).forEach { emit(it) }
            }
            override suspend fun listModels(): Result<List<ModelInfo>> = Result.success(emptyList())
            override suspend fun testConnection(): Result<String> = Result.success("ok")
        }
        val entity = ProviderEntity("p_test", ProviderType.OPENAI, "Fake", "https://api.example.com", "k1", true)
        val modelEntity = ModelInfoEntity("m_test", "p_test", "test-model", "{}", 1.0, 2.0)
        val caps = ProviderCapabilities(toolCalling = true, contextWindow = 128_000)
        val provRepo = object : ProviderRepository {
            private val list = MutableStateFlow(
                listOf(
                    ProviderWithDetails(
                        provider = entity,
                        hasKey = true,
                        maskedKey = "sk-***",
                        urlStatus = UrlValidationStatus.VALID_HTTPS,
                        health = ProviderHealthInfo(ProviderHealthStatus.CONNECTED),
                        models = listOf(ModelWithCapabilities(modelEntity, caps))
                    )
                )
            )
            private val def = MutableStateFlow(ModelSelection("p_test", "test-model"))
            private val spend = MutableStateFlow(0.0)
            override fun observeProviders(): Flow<List<ProviderWithDetails>> = list
            override fun observeDefaultModel(): Flow<ModelSelection> = def
            override fun observeUtilityModel(): Flow<ModelSelection> = def
            override fun observeTotalSpendUsd(): Flow<Double> = spend
            override suspend fun saveProvider(
                existingId: String?, type: ProviderType, name: String, baseUrl: String,
                plainApiKey: String?, enabled: Boolean, initialModelId: String?
            ) = Result.success("p_test")
            override suspend fun deleteProvider(providerId: String) = Unit
            override suspend fun toggleProviderEnabled(providerId: String, enabled: Boolean) = Unit
            override suspend fun testConnection(providerId: String) = Result.success("ok")
            override suspend fun fetchModels(providerId: String) = Result.success(emptyList<ModelWithCapabilities>())
            override suspend fun saveModel(
                providerId: String, modelId: String, capabilities: ProviderCapabilities,
                inputPricePer1M: Double, outputPricePer1M: Double
            ) = Unit
            override suspend fun deleteModel(modelEntityId: String) = Unit
            override suspend fun setDefaultModel(providerId: String, modelId: String) = Unit
            override suspend fun setUtilityModel(providerId: String, modelId: String) = Unit
            override suspend fun probeModelCapabilities(providerId: String, modelId: String, includeVision: Boolean) =
                Result.success(ModelWithCapabilities(modelEntity, caps))
            override suspend fun getProviderAdapter(providerId: String, modelId: String?): LlmProvider = fakeLlm
            override suspend fun recordUsage(
                employeeId: String?, projectId: String?, providerId: String,
                model: String, inTokens: Int, outTokens: Int, costUsd: Double
            ) { spend.value += costUsd }
        }
        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        val modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo, null)
        val fallbackExec = FallbackLlmExecutor(provRepo)
        val toolExec = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String) =
                listOf(ToolSpec("file.read", "Read file", """{"type":"object","properties":{"path":{"type":"string"}}}"""))
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall) =
                ToolExecutionOutcome("test", "ok", true)
        }
        val rulesMgr = RulesManager(db.storageDao(), workspaceRoot)
        val hookEngine = HookEngine(db.agentV5Dao(), db.storageDao(), rulesMgr, workspaceRoot)
        return AgentRuntime(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = modelResolver,
            fallbackExecutor = fallbackExec,
            toolExecutor = toolExec,
            hookEngine = hookEngine,
            rulesManager = rulesMgr,
            workspaceRoot = workspaceRoot,
            runtimeManager = runtimeManager,
            runtimeClockMs = clockMs
        )
    }
}
