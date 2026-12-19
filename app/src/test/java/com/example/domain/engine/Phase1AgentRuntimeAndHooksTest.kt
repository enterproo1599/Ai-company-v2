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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1AgentRuntimeAndHooksTest {

    private lateinit var db: AppDatabase
    private lateinit var workspaceDir: File
    private lateinit var rulesManager: RulesManager
    private lateinit var hookEngine: HookEngine
    private lateinit var employee: EmployeeEntity

    @Before
    fun setup() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        workspaceDir = File(ctx.cacheDir, "phase1_ws_${System.nanoTime()}").apply { mkdirs() }
        rulesManager = RulesManager(db.storageDao(), workspaceDir)
        hookEngine = HookEngine(db.agentV5Dao(), db.storageDao(), rulesManager, workspaceDir)

        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Build", "Ship"))
        )
        employee = EmployeeEntity(
            id = "emp_dev",
            departmentId = "dept_eng",
            name = "Zaid",
            nameAr = "زيد",
            avatarSeed = "dev",
            title = "Engineer",
            titleAr = "مهندس",
            bio = "Autonomous engineer",
            experienceYears = 8,
            expertiseJson = "[]",
            personality = "Thorough",
            commStyle = "Direct",
            authority = "Code",
            allowedToolsJson = """["file.write","file.read","shell.exec","web.search"]""",
            rolePrompt = "You are a real autonomous software engineer.",
            status = EmployeeStatus.ACTIVE
        )
        db.organizationDao().upsertEmployees(listOf(employee))
    }

    @After
    fun tearDown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    private class FakeProviderRepo(
        private val provider: LlmProvider,
        private val caps: ProviderCapabilities = ProviderCapabilities(toolCalling = true, contextWindow = 64_000)
    ) : ProviderRepository {
        private val entity = ProviderEntity(
            id = "p_test",
            type = ProviderType.OPENAI,
            name = "Test",
            baseUrl = "https://api.test.local",
            keyAlias = "k1",
            enabled = true
        )
        private val modelEntity = ModelInfoEntity(
            id = "m_test",
            providerId = "p_test",
            modelId = "test-model",
            capabilitiesJson = "{}",
            inputPricePer1M = 1.0,
            outputPricePer1M = 2.0
        )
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
        ): Result<String> = Result.success("p_test")
        override suspend fun deleteProvider(providerId: String) = Unit
        override suspend fun toggleProviderEnabled(providerId: String, enabled: Boolean) = Unit
        override suspend fun testConnection(providerId: String): Result<String> = Result.success("ok")
        override suspend fun fetchModels(providerId: String): Result<List<ModelWithCapabilities>> = Result.success(emptyList())
        override suspend fun saveModel(
            providerId: String, modelId: String, capabilities: ProviderCapabilities,
            inputPricePer1M: Double, outputPricePer1M: Double
        ) {
            list.value = listOf(
                ProviderWithDetails(
                    provider = entity,
                    hasKey = true,
                    maskedKey = "sk-***",
                    urlStatus = UrlValidationStatus.VALID_HTTPS,
                    health = ProviderHealthInfo(ProviderHealthStatus.CONNECTED),
                    models = listOf(ModelWithCapabilities(modelEntity, capabilities))
                )
            )
        }
        override suspend fun deleteModel(modelEntityId: String) = Unit
        override suspend fun setDefaultModel(providerId: String, modelId: String) = Unit
        override suspend fun setUtilityModel(providerId: String, modelId: String) = Unit
        override suspend fun probeModelCapabilities(providerId: String, modelId: String, includeVision: Boolean) =
            Result.success(ModelWithCapabilities(modelEntity, caps))
        override suspend fun getProviderAdapter(providerId: String, modelId: String?): LlmProvider = provider
        override suspend fun recordUsage(
            employeeId: String?, projectId: String?, providerId: String,
            model: String, inTokens: Int, outTokens: Int, costUsd: Double
        ) { spend.value += costUsd }
    }

    private fun fakeLlm(block: (LlmRequest) -> Flow<StreamEvent>): LlmProvider = object : LlmProvider {
        override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 64_000)
        override fun chat(request: LlmRequest): Flow<StreamEvent> = block(request)
        override suspend fun listModels(): Result<List<ModelInfo>> = Result.success(emptyList())
        override suspend fun testConnection(): Result<String> = Result.success("ok")
    }

    private fun buildRuntime(
        fakeProvider: LlmProvider,
        toolExecutor: AgentToolExecutor
    ): AgentRuntime {
        val provRepo = FakeProviderRepo(fakeProvider)
        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo, null)
        val fallback = FallbackLlmExecutor(provRepo)
        return AgentRuntime(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = resolver,
            fallbackExecutor = fallback,
            toolExecutor = toolExecutor,
            hookEngine = hookEngine,
            rulesManager = rulesManager
        )
    }

    @Test
    fun dmRun_writesCsvWithSquares_andCompletesViaTaskComplete() = runTest {
        val step = AtomicInteger(0)
        val provider = fakeLlm {
            flow {
                when (step.incrementAndGet()) {
                    1 -> {
                        val rows = (1..100).joinToString("\\n") { "$it,${it * it}" }
                        emit(StreamEvent.ToolCall("c1", "file.write", """{"path":"squares.csv","content":"n,n_squared\n$rows"}"""))
                        emit(StreamEvent.Done("tool_calls"))
                    }
                    else -> {
                        emit(StreamEvent.ToolCall("c2", "task.complete", """{"summary":"Created squares.csv with 1..100 and squares.","evidence":{"files":["squares.csv"]}}"""))
                        emit(StreamEvent.Done("tool_calls"))
                    }
                }
            }
        }

        val executor = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String): List<ToolSpec> = listOf(
                ToolSpec("file.write", "Write file", """{"type":"object"}""")
            )
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall): ToolExecutionOutcome {
                val obj = Json.parseToJsonElement(call.argumentsJson) as JsonObject
                val path = (obj["path"] as JsonPrimitive).content
                val content = (obj["content"] as JsonPrimitive).content
                File(workspaceDir, path).writeText(content)
                return ToolExecutionOutcome("workspace", "Wrote ${content.length} bytes to $path", true)
            }
        }

        val events = buildRuntime(provider, executor).run(
            RunSpec(employee = employee, goal = "Create a CSV with 1..100 and their squares", mode = RunMode.DM)
        ).toList()

        assertNotNull("Expected Completed event", events.filterIsInstance<AgentEvent.Completed>().firstOrNull())
        val csvFile = File(workspaceDir, "squares.csv")
        assertTrue(csvFile.exists())
        assertEquals(101, csvFile.readLines().size)
        assertTrue(csvFile.readText().contains("100,10000"))
    }

    @Test
    fun stopGate_rejectsUnverifiedFileAndIntentOnlyReplies_andPausesAfter3Violations() = runTest {
        val intentVerdict = hookEngine.evaluateStopGate(
            runId = "r_intent", projectId = null, taskId = null, employeeId = employee.id,
            todoScopeKey = "dm:emp_dev", finalText = "I will create the file now.",
            completionEvidence = null, traceEntries = emptyList(), userLanguageHint = "en",
            toolsAvailable = true, priorNudgeCount = 0
        )
        assertTrue(intentVerdict is StopVerdict.Nudge)

        val missingFileVerdict = hookEngine.evaluateStopGate(
            runId = "r_fake_file", projectId = null, taskId = null, employeeId = employee.id,
            todoScopeKey = "dm:emp_dev", finalText = "Done.",
            completionEvidence = CompletionEvidence("Done", files = listOf("ghost.csv")),
            traceEntries = emptyList(), userLanguageHint = "en",
            toolsAvailable = true, priorNudgeCount = 0
        )
        assertTrue(missingFileVerdict is StopVerdict.Nudge)

        val runId = "r_3v"
        repeat(2) {
            hookEngine.evaluateStopGate(
                runId = runId, projectId = null, taskId = null, employeeId = employee.id,
                todoScopeKey = "dm:emp_dev", finalText = "Done.",
                completionEvidence = CompletionEvidence("Done", files = listOf("ghost.csv")),
                traceEntries = emptyList(), userLanguageHint = "en",
                toolsAvailable = true, priorNudgeCount = it
            )
        }
        val third = hookEngine.evaluateStopGate(
            runId = runId, projectId = null, taskId = null, employeeId = employee.id,
            todoScopeKey = "dm:emp_dev", finalText = "Done.",
            completionEvidence = CompletionEvidence("Done", files = listOf("ghost.csv")),
            traceEntries = emptyList(), userLanguageHint = "en",
            toolsAvailable = true, priorNudgeCount = 2
        )
        assertTrue(third is StopVerdict.PauseForViolations)
        assertEquals(3, hookEngine.getViolationCount(runId))
    }

    @Test
    fun checkpointAndResume_persistsAcrossStepLimitAndFinishes() = runTest {
        val callCount = AtomicInteger(0)
        val provider = fakeLlm {
            flow {
                if (callCount.incrementAndGet() == 1) {
                    emit(StreamEvent.ToolCall("t1", "todo.manage", """{"action":"set","items":[{"id":"1","text":"Step 1","status":"in_progress"}]}"""))
                    emit(StreamEvent.Done("tool_calls"))
                } else {
                    emit(StreamEvent.ToolCall("t2", "todo.manage", """{"action":"upsert","items":[{"id":"1","text":"Step 1","status":"done"}]}"""))
                    emit(StreamEvent.ToolCall("t3", "task.complete", """{"summary":"Resumed and finished cleanly."}"""))
                    emit(StreamEvent.Done("tool_calls"))
                }
            }
        }

        val runtime = buildRuntime(provider, EmptyToolExecutor())
        val firstRun = runtime.run(
            RunSpec(runId = "run_cp_1", employee = employee, goal = "Long task", mode = RunMode.SOLO, maxStepsOverride = 1)
        ).toList()
        val paused = firstRun.filterIsInstance<AgentEvent.Paused>().firstOrNull()
        assertNotNull(paused)
        assertTrue(paused!!.canResume)
        assertEquals(1, db.agentV5Dao().getTodos("solo:run_cp_1").size)

        val resumed = runtime.run(
            RunSpec(employee = employee, goal = "", mode = RunMode.SOLO, resumeCheckpointId = paused.checkpointId, maxStepsOverride = 5)
        ).toList()
        assertNotNull(resumed.filterIsInstance<AgentEvent.Completed>().firstOrNull())
        assertEquals("done", db.agentV5Dao().getTodos("solo:run_cp_1").first().status)
    }

    @Test
    fun parallelReadOnlyCalls_executeConcurrentlyAndPreserveOrder() = runTest {
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val step = AtomicInteger(0)
        val provider = fakeLlm {
            flow {
                if (step.incrementAndGet() == 1) {
                    emit(StreamEvent.ToolCall("r1", "file.read", """{"path":"a.txt"}"""))
                    emit(StreamEvent.ToolCall("r2", "file.read", """{"path":"b.txt"}"""))
                    emit(StreamEvent.ToolCall("r3", "file.read", """{"path":"c.txt"}"""))
                    emit(StreamEvent.Done("tool_calls"))
                } else {
                    emit(StreamEvent.TextDelta("All three files read."))
                    emit(StreamEvent.Done("stop"))
                }
            }
        }

        val executor = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String) = listOf(
                ToolSpec("file.read", "Read", """{"type":"object"}""")
            )
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall): ToolExecutionOutcome {
                val cur = active.incrementAndGet()
                maxConcurrent.updateAndGet { maxOf(it, cur) }
                delay(40)
                active.decrementAndGet()
                return ToolExecutionOutcome("fs", "content:${call.id}", true)
            }
        }

        val events = buildRuntime(provider, executor).run(
            RunSpec(employee = employee, goal = "Read a, b, c", mode = RunMode.SOLO)
        ).toList()
        assertTrue("Expected concurrent read-only execution > 1, got ${maxConcurrent.get()}", maxConcurrent.get() >= 2)
        assertEquals(listOf("r1", "r2", "r3"), events.filterIsInstance<AgentEvent.ToolFinished>().map { it.callId })
    }

    @Test
    fun capabilityClassifier_isStrictAndExpiresAfter24Hours() {
        assertFalse(ToolCapabilityClassifier.isExplicitNativeToolUnsupportedError("HTTP 400: Invalid tool argument format"))
        assertTrue(ToolCapabilityClassifier.isExplicitNativeToolUnsupportedError("This model does not support tool calling"))
        assertFalse(ToolCapabilityClassifier.isDowngradeExpired(System.currentTimeMillis() - 1000L))
        assertTrue(ToolCapabilityClassifier.isDowngradeExpired(System.currentTimeMillis() - ToolCapabilityClassifier.DOWNGRADE_TTL_MS - 1L))
        assertTrue(ToolCapabilityClassifier.isLengthStopReason("max_tokens"))
        assertTrue(ToolCapabilityClassifier.isLengthStopReason("length"))
    }

    @Test
    fun lengthCutoff_triggersAutomaticContinuation() = runTest {
        val calls = AtomicInteger(0)
        val provider = fakeLlm {
            flow {
                if (calls.incrementAndGet() == 1) {
                    emit(StreamEvent.TextDelta("Part 1 "))
                    emit(StreamEvent.Done("length"))
                } else {
                    emit(StreamEvent.TextDelta("Part 2 complete."))
                    emit(StreamEvent.Done("stop"))
                }
            }
        }

        val events = buildRuntime(provider, EmptyToolExecutor()).run(
            RunSpec(employee = employee, goal = "Write long doc", mode = RunMode.SOLO)
        ).toList()
        assertEquals(2, calls.get())
        assertEquals("Part 2 complete.", events.filterIsInstance<AgentEvent.Completed>().first().finalAnswer)
    }

    @Test
    fun lengthCutoffWithPartialToolCall_discardsPartialCallAndPromptsChunkedAppend() = runTest {
        val calls = AtomicInteger(0)
        var secondPromptTexts = emptyList<String>()
        var executedTools = 0
        val provider = fakeLlm { req ->
            flow {
                val n = calls.incrementAndGet()
                if (n == 1) {
                    emit(StreamEvent.ToolCall("partial_1", "file.write", """{"path":"big.txt","content":"truncated"""))
                    emit(StreamEvent.Done("length"))
                } else {
                    secondPromptTexts = req.messages.flatMap { m -> m.parts.filterIsInstance<Part.Text>().map { it.text } }
                    emit(StreamEvent.TextDelta("Written in chunks."))
                    emit(StreamEvent.Done("stop"))
                }
            }
        }
        val executor = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String) = listOf(
                ToolSpec("file.write", "Write file", """{"type":"object"}""")
            )
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall): ToolExecutionOutcome {
                executedTools++
                return ToolExecutionOutcome("workspace", "ok", true)
            }
        }

        val events = buildRuntime(provider, executor).run(
            RunSpec(employee = employee, goal = "Create output", mode = RunMode.DM)
        ).toList()
        assertEquals(0, executedTools)
        assertTrue(secondPromptTexts.any { it.contains("cut off") && it.contains("append=true") })
        assertEquals("Written in chunks.", events.filterIsInstance<AgentEvent.Completed>().first().finalAnswer)
    }

    @Test
    fun preToolUse_blocksHardDenyAndTriggersApprovalForShellWhenToggleOn() = runTest {
        val deny = hookEngine.preToolUse(
            runId = "r_shell", projectId = null, taskId = null, employee = employee,
            call = Part.ToolCall("1", "shell.exec", """{"command":"rm -rf /"}"""),
            allowedToolNames = setOf("shell.exec"), budgetRemainingUsd = 5.0
        )
        assertTrue(deny is PreToolVerdict.Deny)

        db.storageDao().putSetting(SettingEntity(RulesManager.KEY_RULE_NO_SHELL_WITHOUT_APPROVAL, "true"))
        val approval = hookEngine.preToolUse(
            runId = "r_shell2", projectId = null, taskId = null, employee = employee,
            call = Part.ToolCall("2", "shell.exec", """{"command":"echo hello"}"""),
            allowedToolNames = setOf("shell.exec"), budgetRemainingUsd = 5.0
        )
        assertTrue(approval is PreToolVerdict.NeedsApproval)
    }

    @Test
    fun agentTurnLoop_defaultsTo40Steps() {
        assertEquals(40, AgentTurnLoop.DEFAULT_MAX_STEPS)
    }
}
