package com.example.domain.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.providers.LlmErrorClass
import com.example.data.providers.LlmProvider
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ModelInfoEntity
import com.example.data.room.entity.ProviderEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.security.KeyVault
import com.example.data.security.UrlValidationStatus
import com.example.data.tools.CoreV5ToolExtension
import com.example.data.tools.DeviceFileTools
import com.example.data.tools.FileReaders
import com.example.data.tools.KnowledgeBaseManager
import com.example.data.tools.RoleScopedToolExecutor
import com.example.data.tools.WebReaderTool
import com.example.data.tools.WebSearchTool
import com.example.data.tools.WorkspaceManager
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.ModelInfo
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.StreamEvent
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhaseGWorkflowsTest {

    private class InMemoryVault : KeyVault {
        private val map = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private lateinit var ctx: Context
    private lateinit var db: AppDatabase
    private lateinit var wsDir: File
    private lateinit var emp: EmployeeEntity

    @Before
    fun setup() = runTest {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        wsDir = File(ctx.cacheDir, "phaseg_ws_${System.nanoTime()}").apply { mkdirs() }
        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Build", "Ship"))
        )
        emp = EmployeeEntity(
            id = "emp_dev",
            departmentId = "dept_eng",
            name = "Zaid",
            nameAr = "زيد",
            avatarSeed = "dev",
            title = "Engineer",
            titleAr = "مهندس",
            bio = "",
            experienceYears = 6,
            expertiseJson = "[]",
            personality = "",
            commStyle = "",
            authority = "",
            allowedToolsJson = """["file.read","file.write","file.glob","plan.propose","todo.manage","ask_user"]""",
            rolePrompt = "Engineer",
            status = EmployeeStatus.ACTIVE
        )
        db.organizationDao().upsertEmployees(listOf(emp))
    }

    @After
    fun teardown() {
        db.close()
        wsDir.deleteRecursively()
    }

    private fun makeRuntime(
        scriptedProvider: LlmProvider,
        steering: RunSteeringController = RunSteeringController(),
        traceRecorder: TraceRecorder? = null
    ): AgentRuntime {
        val repo = object : ProviderRepository {
            private val pe = ProviderEntity("p1", ProviderType.OPENAI, "Mock", "https://mock.local", "k1", true)
            private val me = ModelInfoEntity("m1", "p1", "gpt-test", "{}", 1.0, 1.0)
            private val list = MutableStateFlow(
                listOf(
                    ProviderWithDetails(
                        pe, true, "sk-***", UrlValidationStatus.VALID_HTTPS,
                        ProviderHealthInfo(ProviderHealthStatus.CONNECTED),
                        listOf(ModelWithCapabilities(me, ProviderCapabilities(toolCalling = true, contextWindow = 32_000)))
                    )
                )
            )
            override fun observeProviders() = list
            override fun observeDefaultModel() = MutableStateFlow(ModelSelection("p1", "gpt-test"))
            override fun observeUtilityModel() = MutableStateFlow(ModelSelection("p1", "gpt-test"))
            override fun observeTotalSpendUsd() = MutableStateFlow(0.0)
            override suspend fun saveProvider(existingId: String?, type: ProviderType, name: String, baseUrl: String, plainApiKey: String?, enabled: Boolean, initialModelId: String?) = Result.success("p1")
            override suspend fun deleteProvider(providerId: String) = Unit
            override suspend fun toggleProviderEnabled(providerId: String, enabled: Boolean) = Unit
            override suspend fun testConnection(providerId: String) = Result.success("ok")
            override suspend fun fetchModels(providerId: String) = Result.success(emptyList<ModelWithCapabilities>())
            override suspend fun saveModel(providerId: String, modelId: String, capabilities: ProviderCapabilities, inputPricePer1M: Double, outputPricePer1M: Double) = Unit
            override suspend fun deleteModel(modelEntityId: String) = Unit
            override suspend fun setDefaultModel(providerId: String, modelId: String) = Unit
            override suspend fun setUtilityModel(providerId: String, modelId: String) = Unit
            override suspend fun probeModelCapabilities(providerId: String, modelId: String, includeVision: Boolean) =
                Result.success(ModelWithCapabilities(me, ProviderCapabilities(toolCalling = true, contextWindow = 32_000)))
            override suspend fun getProviderAdapter(providerId: String, modelId: String?): LlmProvider = scriptedProvider
            override suspend fun recordUsage(employeeId: String?, projectId: String?, providerId: String, model: String, inTokens: Int, outTokens: Int, costUsd: Double) = Unit
            override suspend fun reportProviderKeyFailure(providerId: String, errorClass: LlmErrorClass, retryAfterMs: Long?) = false
            override suspend fun recordRoutingAudit(action: String, detail: String) = Unit
        }
        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        val wsMgr = WorkspaceManager(wsDir, db)
        val opRec = OperationEventRecorder(db)
        val http = OkHttpClient()
        val vault = InMemoryVault()
        val toolExec = RoleScopedToolExecutor(
            context = ctx,
            database = db,
            workspaceManager = wsMgr,
            knowledgeBaseManager = KnowledgeBaseManager(db),
            fileReaders = FileReaders(),
            webSearchTool = WebSearchTool(http, db, vault),
            webReaderTool = WebReaderTool(http, db),
            deviceFileTools = DeviceFileTools(ctx, db),
            operationRecorder = opRec
        ).apply {
            registerExtension(CoreV5ToolExtension(wsDir, ExecutionBackendRouter(null, null, InternalSandboxBackend(wsDir)), http, com.example.data.tools.DefaultRichFileWriteHook()))
        }
        val rulesMgr = RulesManager(db.storageDao(), wsDir)
        val hookEngine = HookEngine(db.agentV5Dao(), db.storageDao(), rulesMgr, wsDir)
        return AgentRuntime(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = repo,
            modelResolver = EmployeeModelResolver(db.organizationDao(), repo),
            fallbackExecutor = FallbackLlmExecutor(repo),
            toolExecutor = toolExec,
            hookEngine = hookEngine,
            rulesManager = rulesMgr,
            operationRecorder = opRec,
            traceRecorder = traceRecorder,
            executionBackend = InternalSandboxBackend(wsDir),
            workspaceRoot = wsDir,
            workspaceManager = wsMgr,
            steeringController = steering
        )
    }

    @Test
    fun planMode_blocksWriteUntilApproved_emitsPlanProposed_andSeedsTodosOnSameRun() = runBlocking {
        val turn = AtomicInteger(0)
        val seenRequests = CopyOnWriteArrayList<LlmRequest>()
        val provider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                seenRequests.add(request)
                when (turn.incrementAndGet()) {
                    1 -> emit(StreamEvent.ToolCall("p1", "plan.propose", """{"title":"Build Hello File","steps":["Inspect dir","Write hello.txt"],"files_likely_touched":["hello.txt"],"commands_to_run":[]}"""))
                    2 -> emit(StreamEvent.ToolCall("w1", "file.write", """{"path":"hello.txt","content":"Hello approved world"}"""))
                    3 -> emit(StreamEvent.ToolCall("td1", "todo.manage", """{"action":"upsert","items":[{"id":"plan_1","text":"Inspect dir","status":"done"},{"id":"plan_2","text":"Write hello.txt","status":"done"}]}"""))
                    else -> emit(StreamEvent.ToolCall("d1", "task.complete", """{"summary":"Approved plan executed","files":["hello.txt"],"urls":[],"exitCodes":[]}"""))
                }
                emit(StreamEvent.Usage(inTokens = 10, outTokens = 5, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels() = Result.success(emptyList<ModelInfo>())
            override suspend fun testConnection() = Result.success("ok")
        }

        val rt = makeRuntime(provider)
        val planPhaseEvents = rt.run(
            RunSpec(
                runId = "run_plan_g3",
                employee = emp,
                goal = "/plan Write hello.txt cleanly",
                mode = RunMode.SOLO,
                projectId = "proj_g3",
                taskId = "t_g3",
                acceptanceCriteria = "hello.txt written",
                planMode = true,
                planApproved = false
            )
        ).toList()

        assertFalse(seenRequests.first().tools.any { it.name == "file.write" })
        val proposed = planPhaseEvents.filterIsInstance<AgentEvent.PlanProposed>().single()
        assertEquals("Build Hello File", proposed.plan.title)
        assertTrue(planPhaseEvents.any { it is AgentEvent.Paused })

        val execEvents = rt.run(
            RunSpec(
                runId = "run_plan_g3",
                employee = emp,
                goal = "/plan Write hello.txt cleanly",
                mode = RunMode.SOLO,
                projectId = "proj_g3",
                taskId = "t_g3",
                acceptanceCriteria = "hello.txt written",
                resumeCheckpointId = proposed.checkpointId,
                planMode = true,
                planApproved = true,
                approvedPlan = proposed.plan
            )
        ).toList()

        assertTrue(execEvents.any { it is AgentEvent.TodoUpdated && it.items.size == 2 })
        assertTrue(execEvents.any { it is AgentEvent.Completed && it.summary.contains("Approved plan executed") })
        val written = File(wsDir, "proj_g3/latest/hello.txt")
        assertTrue(written.exists() && written.readText().contains("Hello approved world"))
    }

    @Test
    fun clarifyPolicy_limitsToOneQuestion_andBackgroundRunAutoSelectsDefault() = runTest {
        val turn = AtomicInteger(0)
        val provider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                when (turn.incrementAndGet()) {
                    1 -> emit(StreamEvent.ToolCall("q1", "ask_user", """{"question":"Pick format","options":["CSV","JSON","Markdown"],"default_option":"JSON"}"""))
                    2 -> emit(StreamEvent.ToolCall("q2", "ask_user", """{"question":"Second question should be capped","options":["A","B"]}"""))
                    else -> emit(StreamEvent.ToolCall("d1", "task.complete", """{"summary":"Done with JSON default","artifacts":[],"urls":[],"exitCodes":[]}"""))
                }
                emit(StreamEvent.Usage(inTokens = 8, outTokens = 4, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels() = Result.success(emptyList<ModelInfo>())
            override suspend fun testConnection() = Result.success("ok")
        }

        val rt = makeRuntime(provider)
        val bgEvents = rt.run(
            RunSpec(
                runId = "run_bg_clarify",
                employee = emp,
                goal = "Generate output",
                mode = RunMode.SOLO,
                projectId = "proj_c",
                taskId = "tc",
                acceptanceCriteria = "done",
                isBackgroundRun = true
            )
        ).toList()

        assertTrue(bgEvents.any { it is AgentEvent.Thought && it.text.contains("DEFAULT SELECTED: JSON") })
        assertTrue(bgEvents.any { it is AgentEvent.ToolFinished && it.tool == "ask_user" && !it.success && it.outputPreview.contains("cap reached", ignoreCase = true) })
        assertTrue(bgEvents.any { it is AgentEvent.Completed })

        val fgTurn = AtomicInteger(0)
        val fgProvider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                if (fgTurn.incrementAndGet() == 1) {
                    emit(StreamEvent.ToolCall("qf", "ask_user", """{"question":"Target environment?","options":["Staging","Production"],"default_option":"Staging"}"""))
                }
                emit(StreamEvent.Usage(inTokens = 5, outTokens = 3, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels() = Result.success(emptyList<ModelInfo>())
            override suspend fun testConnection() = Result.success("ok")
        }
        db.storageDao().putSetting(SettingEntity(AgentRuntime.KEY_CLARIFY_PATIENCE_SEC, "45"))
        val fgEvents = makeRuntime(fgProvider).run(
            RunSpec("run_fg_clarify", emp, "Deploy app", RunMode.SOLO, "proj_c2", "tc2", "done", isBackgroundRun = false)
        ).toList()
        val clarify = fgEvents.filterIsInstance<AgentEvent.NeedsClarification>().single()
        assertEquals("Staging", clarify.defaultOption)
        assertEquals(listOf("Staging", "Production"), clarify.options)
        assertEquals(45, clarify.patienceSeconds)
        assertTrue(fgEvents.any { it is AgentEvent.Paused })
    }

    @Test
    fun stepBudget_autoExtendsOnRecentTodoProgress_andPausesWhenStalled() = runTest {
        val stepA = AtomicInteger(0)
        val progressProvider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                when (stepA.incrementAndGet()) {
                    1 -> emit(StreamEvent.ToolCall("t1", "todo.manage", """{"action":"upsert","items":[{"id":"i1","text":"Step 1","status":"in_progress"}]}"""))
                    2 -> emit(StreamEvent.ToolCall("t2", "todo.manage", """{"action":"upsert","items":[{"id":"i1","text":"Step 1","status":"done"}]}"""))
                    3 -> emit(StreamEvent.ToolCall("t3", "file.read", """{"path":"missing.txt"}"""))
                    else -> emit(StreamEvent.ToolCall("t4", "task.complete", """{"summary":"Extended and finished","artifacts":[],"urls":[],"exitCodes":[]}"""))
                }
                emit(StreamEvent.Usage(inTokens = 10, outTokens = 5, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels() = Result.success(emptyList<ModelInfo>())
            override suspend fun testConnection() = Result.success("ok")
        }
        val evA = makeRuntime(progressProvider).run(
            RunSpec("run_ext_ok", emp, "Finish work", RunMode.SOLO, "proj_ext", "te1", "done", maxStepsOverride = 3, maxHardSteps = 30)
        ).toList()
        assertTrue(evA.any { it is AgentEvent.Thought && it.text.contains("Auto-extended step budget") })
        assertTrue(evA.any { it is AgentEvent.Completed && it.stepsTaken >= 4 })

        val stallProvider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                emit(StreamEvent.ToolCall("r1", "file.glob", """{"pattern":"*"}"""))
                emit(StreamEvent.Usage(inTokens = 5, outTokens = 3, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels() = Result.success(emptyList<ModelInfo>())
            override suspend fun testConnection() = Result.success("ok")
        }
        val evB = makeRuntime(stallProvider).run(
            RunSpec("run_ext_stall", emp, "Loop", RunMode.SOLO, "proj_ext2", "te2", "done", maxStepsOverride = 2, maxHardSteps = 30)
        ).toList()
        assertTrue(evB.any { it is AgentEvent.Paused && it.reason.contains("step limit", ignoreCase = true) })
    }

    @Test
    fun steeringAndSafeStop_injectsSteerBeforeNextStep_andCheckpointsSafely() = runTest {
        val steering = RunSteeringController()
        val traceRecorder = TraceRecorder(wsDir)
        val seenUserPrompts = CopyOnWriteArrayList<String>()
        val step = AtomicInteger(0)

        val provider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                request.messages.forEach { m ->
                    m.parts.filterIsInstance<Part.Text>().forEach { seenUserPrompts.add(it.text) }
                }
                when (step.incrementAndGet()) {
                    1 -> {
                        steering.enqueueSteer("run_steer_1", "Switch output language to concise bullets.")
                        emit(StreamEvent.ToolCall("s1", "file.glob", """{"pattern":"*"}"""))
                    }
                    2 -> {
                        steering.requestStop("run_steer_1")
                        emit(StreamEvent.ToolCall("s2", "file.glob", """{"pattern":"*"}"""))
                    }
                    else -> {
                        emit(StreamEvent.ToolCall("s3", "task.complete", """{"summary":"Should not reach step 3","artifacts":[],"urls":[],"exitCodes":[]}"""))
                    }
                }
                emit(StreamEvent.Usage(inTokens = 6, outTokens = 3, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels() = Result.success(emptyList<ModelInfo>())
            override suspend fun testConnection() = Result.success("ok")
        }

        val events = makeRuntime(provider, steering, traceRecorder).run(
            RunSpec("run_steer_1", emp, "Analyze workspace", RunMode.SOLO, "proj_st", "ts", "done")
        ).toList()

        assertTrue(seenUserPrompts.any { it.contains("[CHAIRMAN STEER]: Switch output language to concise bullets.") })
        assertTrue(events.any { it is AgentEvent.Paused && it.reason.contains("Stopped safely by Chairman") })
        assertEquals(2, step.get())
        val traceText = File(wsDir, ".runs/run_steer_1/run_trace.jsonl").readText()
        assertTrue(traceText.contains("stopped_safely_by_user"))
    }

    @Test
    fun verifierGate_validatesPngJpegPdfAndRejectsCorruptBinaryArtifacts() {
        val goodPng = File(wsDir, "valid.png").apply {
            val header = byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D,
                0x49, 0x48, 0x44, 0x52,
                0x00, 0x00, 0x00, 0x10,
                0x00, 0x00, 0x00, 0x08
            )
            writeBytes(header + ByteArray(8))
        }
        val badPng = File(wsDir, "bad.png").apply { writeText("not a png") }
        val goodJpg = File(wsDir, "valid.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0xFF.toByte(), 0xD9.toByte()))
        }
        val badJpg = File(wsDir, "bad.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x00))
        }
        val goodPdf = File(wsDir, "valid.pdf").apply {
            writeText("%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n")
        }

        val pngRes = VerifierGate.verifyFile(goodPng)
        assertTrue(pngRes.passed)
        assertTrue(pngRes.detail.contains("16x8"))
        assertFalse(VerifierGate.verifyFile(badPng).passed)
        assertTrue(VerifierGate.verifyFile(goodJpg).passed)
        assertFalse(VerifierGate.verifyFile(badJpg).passed)
        assertTrue(VerifierGate.verifyFile(goodPdf).passed)
    }
}
