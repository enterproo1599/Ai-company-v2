package com.example.eval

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
import com.example.domain.engine.HookEngine
import com.example.domain.engine.RulesManager
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.eval.SelfTestRunner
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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SelfTestSuiteTest {

    private lateinit var db: AppDatabase
    private lateinit var ws: File
    private lateinit var employee: EmployeeEntity

    @Before
    fun setup() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        ws = File(ctx.cacheDir, "selftest_${System.nanoTime()}").apply { mkdirs() }
        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Eng", "الهندسة", "Build", "Ship"))
        )
        employee = EmployeeEntity(
            id = "emp_dev", departmentId = "dept_eng", name = "Dev", nameAr = "مطور",
            avatarSeed = "d", title = "Engineer", titleAr = "مهندس", bio = "Bio",
            experienceYears = 5, expertiseJson = "[]", personality = "Calm", commStyle = "Direct",
            authority = "Code", allowedToolsJson = """["file.write"]""", rolePrompt = "Engineer",
            status = EmployeeStatus.ACTIVE
        )
        db.organizationDao().upsertEmployees(listOf(employee))
    }

    @After
    fun tearDown() {
        db.close()
        ws.deleteRecursively()
    }

    @Test
    fun selfTestSuite_runs12TasksAndPersistsResultsToRoom() = runTest {
        val counter = AtomicInteger(0)
        val fakeProvider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 64_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                val turn = counter.incrementAndGet()
                val reqText = request.messages.lastOrNull()?.parts?.filterIsInstance<Part.Text>()?.joinToString { it.text }.orEmpty()
                if (reqText.contains("squares.csv") && turn % 2 == 1) {
                    emit(StreamEvent.ToolCall("fw_$turn", "file.write", """{"path":"squares.csv","content":"n,sq\n1,1\n"}"""))
                } else if (reqText.contains("report.json") && turn % 2 == 1) {
                    emit(StreamEvent.ToolCall("fw_$turn", "file.write", """{"path":"report.json","content":"{\"ok\":true}"}"""))
                } else {
                    emit(StreamEvent.ToolCall("tc_$turn", "task.complete", """{"summary":"تم الإنجاز بنجاح - Completed self-test task cleanly."}"""))
                }
                emit(StreamEvent.Done("tool_calls"))
            }
            override suspend fun listModels(): Result<List<ModelInfo>> = Result.success(emptyList())
            override suspend fun testConnection(): Result<String> = Result.success("ok")
        }

        val entity = ProviderEntity("p1", ProviderType.OPENAI, "Fake", "https://api.test", "k", true)
        val modelEntity = ModelInfoEntity("m1", "p1", "m", "{}", 1.0, 2.0)
        val provList = MutableStateFlow(
            listOf(ProviderWithDetails(entity, true, "sk-***", UrlValidationStatus.VALID_HTTPS, ProviderHealthInfo(ProviderHealthStatus.CONNECTED), listOf(ModelWithCapabilities(modelEntity, ProviderCapabilities()))))
        )
        val sel = MutableStateFlow(ModelSelection("p1", "m"))
        val spend = MutableStateFlow(0.0)
        val provRepo = object : ProviderRepository {
            override fun observeProviders() = provList
            override fun observeDefaultModel() = sel
            override fun observeUtilityModel() = sel
            override fun observeTotalSpendUsd() = spend
            override suspend fun saveProvider(existingId: String?, type: ProviderType, name: String, baseUrl: String, plainApiKey: String?, enabled: Boolean, initialModelId: String?) = Result.success("p1")
            override suspend fun deleteProvider(providerId: String) = Unit
            override suspend fun toggleProviderEnabled(providerId: String, enabled: Boolean) = Unit
            override suspend fun testConnection(providerId: String) = Result.success("ok")
            override suspend fun fetchModels(providerId: String) = Result.success(emptyList<ModelWithCapabilities>())
            override suspend fun saveModel(providerId: String, modelId: String, capabilities: ProviderCapabilities, inputPricePer1M: Double, outputPricePer1M: Double) = Unit
            override suspend fun deleteModel(modelEntityId: String) = Unit
            override suspend fun setDefaultModel(providerId: String, modelId: String) = Unit
            override suspend fun setUtilityModel(providerId: String, modelId: String) = Unit
            override suspend fun probeModelCapabilities(providerId: String, modelId: String, includeVision: Boolean) = Result.success(ModelWithCapabilities(modelEntity, ProviderCapabilities()))
            override suspend fun getProviderAdapter(providerId: String, modelId: String?) = fakeProvider
            override suspend fun recordUsage(employeeId: String?, projectId: String?, providerId: String, model: String, inTokens: Int, outTokens: Int, costUsd: Double) = Unit
        }
        val toolExec = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String) = listOf(ToolSpec("file.write", "write", """{"type":"object"}"""))
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall): ToolExecutionOutcome {
                val obj = Json.parseToJsonElement(call.argumentsJson) as JsonObject
                val p = (obj["path"] as JsonPrimitive).content
                val c = (obj["content"] as JsonPrimitive).content
                File(ws, p).writeText(c)
                return ToolExecutionOutcome("fs", "wrote $p", true)
            }
        }
        val rules = RulesManager(db.storageDao(), ws)
        val hooks = HookEngine(db.agentV5Dao(), db.storageDao(), rules, ws)
        val runtime = AgentRuntime(
            db, OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao()),
            provRepo, EmployeeModelResolver(db.organizationDao(), provRepo, null),
            FallbackLlmExecutor(provRepo), toolExec, hooks, rules
        )
        val runner = SelfTestRunner(runtime, db.agentV5Dao())
        val saved = runner.runSuite(employee)
        assertEquals(12, saved.passedCount + saved.failedCount)
        assertEquals(12, saved.passedCount)
        assertNotNull(db.agentV5Dao().getLatestSelfTestRun())
    }
}
