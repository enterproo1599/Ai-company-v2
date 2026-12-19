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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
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
class SubAgentIsolationTest {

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
    private lateinit var parentEmp: EmployeeEntity

    @Before
    fun setup() = runTest {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        wsDir = File(ctx.cacheDir, "subagent_ws_${System.nanoTime()}").apply { mkdirs() }
        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Build", "Ship"))
        )
        parentEmp = EmployeeEntity(
            id = "emp_parent",
            departmentId = "dept_eng",
            name = "Zaid",
            nameAr = "زيد",
            avatarSeed = "z",
            title = "Senior Engineer",
            titleAr = "مهندس",
            bio = "",
            experienceYears = 8,
            expertiseJson = "[]",
            personality = "",
            commStyle = "",
            authority = "",
            allowedToolsJson = """["file.read","file.write","shell.exec","delegate.task","plan.propose"]""",
            rolePrompt = "Parent engineer",
            status = EmployeeStatus.ACTIVE
        )
        db.organizationDao().upsertEmployees(listOf(parentEmp))
    }

    @After
    fun tearDown() {
        db.close()
        wsDir.deleteRecursively()
    }

    @Test
    fun exploreSubAgent_seesEmptyHistory_cannotCallWriteTools_andCapsReportAt400Words() = runTest {
        val observedRequests = CopyOnWriteArrayList<LlmRequest>()
        val step = AtomicInteger(0)

        val scriptProvider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                observedRequests.add(request)
                when (step.incrementAndGet()) {
                    1 -> emit(StreamEvent.ToolCall("c1", "file.write", """{"path":"hacked.txt","content":"nope"}"""))
                    else -> {
                        val longReport = (1..520).joinToString(" ") { "finding$it" }
                        emit(StreamEvent.ToolCall("c2", "task.complete", """{"summary":"$longReport","artifacts":[],"urls":[],"exitCodes":[]}"""))
                    }
                }
                emit(StreamEvent.Usage(inTokens = 20, outTokens = 15, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels() = Result.success(emptyList<ModelInfo>())
            override suspend fun testConnection() = Result.success("ok")
        }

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
            override suspend fun getProviderAdapter(providerId: String, modelId: String?): LlmProvider = scriptProvider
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
        val runtime = AgentRuntime(
            db, orgRepo, repo, EmployeeModelResolver(db.organizationDao(), repo),
            FallbackLlmExecutor(repo), toolExec, hookEngine, rulesMgr, opRec,
            executionBackend = InternalSandboxBackend(wsDir), workspaceRoot = wsDir
        )

        val executor = SubAgentExecutor({ runtime }, opRec)
        val delegation = DelegationToolExtension(
            dagSchedulerProvider = { error("Should use SubAgentExecutor") },
            workspaceManager = wsMgr,
            operationRecorder = opRec,
            subAgentExecutor = executor,
            employeeLookup = { db.organizationDao().getEmployee(it) }
        )

        val outcome = delegation.handleTool(
            projectId = "proj_iso",
            taskId = "task_parent",
            employee = parentEmp,
            toolName = "delegate.task",
            args = JsonObject(
                mapOf(
                    "tasks" to JsonArray(
                        listOf(
                            JsonObject(
                                mapOf(
                                    "title" to JsonPrimitive("Inspect module"),
                                    "goal" to JsonPrimitive("Summarize findings cleanly"),
                                    "agent_type" to JsonPrimitive("explore")
                                )
                            )
                        )
                    )
                )
            )
        )!!

        assertTrue(outcome.success)
        assertFalse(observedRequests.first().tools.any { it.name == "file.write" || it.name == "shell.exec" })
        assertFalse(File(wsDir, "proj_iso/hacked.txt").exists())
        val words = outcome.content.substringAfter("Inspect module").trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        assertTrue("Expected explore report <= 405 words, got ${words.size}", words.size <= 405)
        assertFalse(outcome.content.contains("finding450"))
        val ops = db.hermesDao().observeOperationEvents(limit = 50).first()
        assertTrue(ops.any { it.category == "SUBAGENT" && it.detail.contains("childRunId=") })

        val planTools = SubAgentExecutor.computeChildAllowedTools(SubAgentType.PLAN, setOf("file.write", "delegate.task"))
        assertTrue(planTools.contains("plan.propose"))
        assertFalse(planTools.contains("file.write"))

        val genTools = SubAgentExecutor.computeChildAllowedTools(
            SubAgentType.GENERAL,
            setOf("file.read", "file.write", "delegate.task", "delegate.wave")
        )
        assertTrue(genTools.contains("file.write"))
        assertFalse(genTools.any { it.startsWith("delegate.") })
    }
}
