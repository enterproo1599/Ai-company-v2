package com.example.domain.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.hermes.HermesEventMapper
import com.example.data.hermes.HermesServerRegistry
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
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HermesEngineAndSwitchTest {

    private class InMemoryVault : KeyVault {
        private val store = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) { store[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = store[alias]
        override suspend fun deleteKey(alias: String) { store.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = store.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = store[alias]?.let { "••••${it.takeLast(4)}" }
    }

    private lateinit var ctx: Context
    private lateinit var db: AppDatabase
    private lateinit var wsDir: File
    private lateinit var vault: InMemoryVault
    private lateinit var server: HttpServer
    private var serverUrl: String = ""
    private val capturedBodies = CopyOnWriteArrayList<String>()
    private val capturedHeaders = CopyOnWriteArrayList<String>()

    @Before
    fun setup() = runTest {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        wsDir = File(ctx.cacheDir, "hermes_eng_ws_${System.nanoTime()}").apply { mkdirs() }
        vault = InMemoryVault()
        // Canary local provider secret that MUST NEVER be sent to any Hermes server
        vault.saveKey("provider_openai_main", "sk-canary-secret-12345")

        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_eng", "Engineering", "الهندسة", "Build", "Ship"))
        )

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/capabilities") { ex ->
            ex.requestHeaders.entries.forEach { (k, v) -> capturedHeaders.add("$k:${v.joinToString(",")}") }
            val b = """{"version":"0.4.2","api_version":"v1","default_model":"hermes-agent","models":["hermes-agent"],"features":{"chat_completions":true,"runs":true,"sse":true,"tool_progress":true,"approvals":true,"jobs":true}}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/v1/chat/completions") { ex ->
            val reqBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            capturedBodies.add(reqBody)
            ex.requestHeaders.entries.forEach { (k, v) -> capturedHeaders.add("$k:${v.joinToString(",")}") }
            val b = """{"id":"c1","choices":[{"index":0,"message":{"role":"assistant","content":"pong"}}]}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/v1/runs") { ex ->
            val path = ex.requestURI.path
            ex.requestHeaders.entries.forEach { (k, v) -> capturedHeaders.add("$k:${v.joinToString(",")}") }
            if (path == "/v1/runs" && ex.requestMethod == "POST") {
                val reqBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                capturedBodies.add(reqBody)
                val b = """{"run_id":"hrun_live_1","status":"queued"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            } else if (path.endsWith("/events")) {
                val sse = """
                    id: e1
                    event: hermes.run.started
                    data: {"run_id":"hrun_live_1","session_id":"s1","model":"hermes-agent"}

                    id: e2
                    event: hermes.tool.progress
                    data: {"run_id":"hrun_live_1","call_id":"hc_1","tool":"read_file","status":"started","arguments":"main.py"}

                    id: e3
                    event: hermes.tool.progress
                    data: {"run_id":"hrun_live_1","call_id":"hc_1","tool":"read_file","status":"completed","duration_ms":18,"success":true,"output":"ok"}

                    id: e4
                    event: hermes.message.delta
                    data: {"run_id":"hrun_live_1","delta":"Done via Hermes."}

                    id: e5
                    event: hermes.run.completed
                    data: {"run_id":"hrun_live_1","summary":"Done via Hermes.","usage":{"prompt_tokens":90,"completion_tokens":20,"cost_usd":0.001}}

                """.trimIndent() + "\n"
                val b = sse.toByteArray()
                ex.responseHeaders.add("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
        }
        server.start()
        serverUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun teardown() {
        server.stop(0)
        db.close()
        wsDir.deleteRecursively()
    }

    @Test
    fun registryCrud_hermesMapperAndNoKeysLeak_workEndToEnd() = runTest {
        val registry = HermesServerRegistry(db.v6Dao(), vault, OkHttpClient())
        val saved = registry.saveServer(
            name = "Termux Hermes",
            baseUrl = serverUrl,
            plainToken = "hermes-auth-token-only"
        ).getOrThrow()

        assertTrue(registry.isWithinTestedVersionRange("0.4.2"))
        assertFalse(registry.isWithinTestedVersionRange("0.1.0"))
        assertNotNull(registry.getMaskedTokenPreview(saved))

        val report = registry.testConnection(saved.id)
        assertTrue(report.reachable)
        assertTrue(report.chatSmokeOk)
        assertFalse(report.outsideTestedRange)

        val untrusted = EmployeeEntity(
            id = "emp_untrusted", departmentId = "dept_eng", name = "Bob", nameAr = "بوب",
            avatarSeed = "b", title = "Dev", titleAr = "مطور", bio = "", experienceYears = 4,
            expertiseJson = "[]", personality = "", commStyle = "", authority = "",
            allowedToolsJson = """["file.read"]""", rolePrompt = "", status = EmployeeStatus.ACTIVE,
            engine = "HERMES", engineRef = saved.id, hermesTrusted = false
        )
        val trusted = untrusted.copy(id = "emp_trusted", hermesTrusted = true)

        val opRecorder = OperationEventRecorder(db)
        val traceRecorder = TraceRecorder(wsDir)
        val engine = HermesEngine(registry.clientFor(saved), HermesEventMapper(db, opRecorder, traceRecorder))

        val blockedEvents = engine.run(
            RunSpec("run_blocked", untrusted, "Inspect repo", RunMode.SOLO, "proj_h", "t1", "done")
        ).toList()
        assertTrue(blockedEvents.single() is AgentEvent.Failed)

        val okEvents = engine.run(
            RunSpec("run_hermes_1", trusted, "Inspect main.py", RunMode.SOLO, "proj_h", "t1", "done")
        ).toList()
        assertTrue(okEvents.any { it is AgentEvent.ToolStarted && it.tool == "read_file" })
        assertTrue(okEvents.any { it is AgentEvent.ToolFinished && it.tool == "read_file" && it.success })
        assertTrue(okEvents.any { it is AgentEvent.Completed && it.summary.contains("Done via Hermes") })

        val traceText = File(wsDir, ".runs/run_hermes_1/run_trace.jsonl").readText()
        assertTrue(traceText.contains("\"engine\":\"hermes\""))
        val ops = db.hermesDao().observeOperationEvents(limit = 50).first()
        assertTrue(ops.any { it.category == "HERMES_TOOL" && it.status == "SUCCESS" })

        // NoKeysLeakTest: local provider canary secret MUST NOT leave device to Hermes server
        val allOutbound = (capturedBodies + capturedHeaders).joinToString("\n")
        assertFalse("Provider canary secret leaked to Hermes server!", allOutbound.contains("sk-canary-secret-12345"))

        registry.deleteServer(saved.id)
        assertNull(registry.getServer(saved.id))
    }

    @Test
    fun engineCoordinator_switchesBetweenNativeAndHermesEnginesWithUnifiedEvents() = runTest {
        val registry = HermesServerRegistry(db.v6Dao(), vault, OkHttpClient())
        val hermesSrv = registry.saveServer(name = "Local Hermes", baseUrl = serverUrl, plainToken = "h_tok").getOrThrow()

        val nativeEmp = EmployeeEntity(
            id = "emp_nat", departmentId = "dept_eng", name = "Zaid", nameAr = "زيد",
            avatarSeed = "z", title = "Engineer", titleAr = "مهندس", bio = "", experienceYears = 5,
            expertiseJson = "[]", personality = "", commStyle = "", authority = "",
            allowedToolsJson = """["file.read"]""", rolePrompt = "", status = EmployeeStatus.ACTIVE,
            engine = "NATIVE"
        )
        val hermesEmp = nativeEmp.copy(id = "emp_her", engine = "HERMES", engineRef = hermesSrv.id, hermesTrusted = true)
        db.organizationDao().upsertEmployees(listOf(nativeEmp, hermesEmp))

        val fakeNativeProvider = object : LlmProvider {
            override val capabilities = ProviderCapabilities(toolCalling = true, contextWindow = 32_000)
            override fun chat(request: LlmRequest): Flow<StreamEvent> = flow {
                emit(StreamEvent.ToolCall("c_nat", "task.complete", """{"summary":"Done native","artifacts":[],"urls":[],"exitCodes":[]}"""))
                emit(StreamEvent.Usage(inTokens = 10, outTokens = 5, costUsd = 0.0, estimated = true))
                emit(StreamEvent.Done("stop"))
            }
            override suspend fun listModels(): Result<List<ModelInfo>> = Result.success(emptyList())
            override suspend fun testConnection(): Result<String> = Result.success("ok")
        }
        val fakeRepo = object : ProviderRepository {
            private val pe = ProviderEntity("p1", ProviderType.OPENAI, "Mock", "https://mock.local", "provider_openai_main", true)
            private val me = ModelInfoEntity("m1", "p1", "gpt-test", "{}", 1.0, 1.0)
            private val list = MutableStateFlow(
                listOf(
                    ProviderWithDetails(
                        pe, true, "sk-***", UrlValidationStatus.VALID_HTTPS, ProviderHealthInfo(ProviderHealthStatus.CONNECTED),
                        listOf(ModelWithCapabilities(me, ProviderCapabilities(toolCalling = true, contextWindow = 32_000)))
                    )
                )
            )
            private val def = MutableStateFlow(ModelSelection("p1", "gpt-test"))
            override fun observeProviders(): Flow<List<ProviderWithDetails>> = list
            override fun observeDefaultModel(): Flow<ModelSelection> = def
            override fun observeUtilityModel(): Flow<ModelSelection> = def
            override fun observeTotalSpendUsd(): Flow<Double> = MutableStateFlow(0.0)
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
            override suspend fun getProviderAdapter(providerId: String, modelId: String?): LlmProvider = fakeNativeProvider
            override suspend fun recordUsage(employeeId: String?, projectId: String?, providerId: String, model: String, inTokens: Int, outTokens: Int, costUsd: Double) = Unit
            override suspend fun reportProviderKeyFailure(providerId: String, errorClass: LlmErrorClass, retryAfterMs: Long?): Boolean = false
            override suspend fun recordRoutingAudit(action: String, detail: String) = Unit
        }
        val orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        val wsMgr = WorkspaceManager(wsDir, db)
        val opRec = OperationEventRecorder(db)
        val http = OkHttpClient()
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
        )
        val rulesMgr = RulesManager(db.storageDao(), wsDir)
        val hookEng = HookEngine(db.agentV5Dao(), db.storageDao(), rulesMgr, wsDir)
        val runtime = AgentRuntime(
            db, orgRepo, fakeRepo, EmployeeModelResolver(db.organizationDao(), fakeRepo),
            FallbackLlmExecutor(fakeRepo), toolExec, hookEng, rulesMgr, opRec,
            executionBackend = InternalSandboxBackend(wsDir), workspaceRoot = wsDir
        )
        val coordinator = EngineCoordinator(NativeEngine(runtime), registry, db, opRec, TraceRecorder(wsDir))

        val nativeEvents = coordinator.run(
            RunSpec("run_sw_nat", nativeEmp, "Say hi", RunMode.SOLO, "proj_sw", "t_nat", "done")
        ).toList()
        val hermesEvents = coordinator.run(
            RunSpec("run_sw_her", hermesEmp, "Say hi", RunMode.SOLO, "proj_sw", "t_her", "done")
        ).toList()

        assertTrue(nativeEvents.any { it is AgentEvent.Completed && it.summary.contains("Done native") })
        assertTrue(hermesEvents.any { it is AgentEvent.Completed && it.summary.contains("Done via Hermes") })
    }
}
