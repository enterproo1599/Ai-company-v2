package com.example.hermes

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.bridge.TelegramGatewayClient
import com.example.data.bridge.TermuxBridgeClient
import com.example.data.mcp.McpHttpClient
import com.example.data.mcp.McpToolRegistryAdapter
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.security.AesGcmCipher
import com.example.data.security.DataStoreKeyVault
import com.example.data.security.KeyVault
import com.example.data.tools.DeviceFileTools
import com.example.data.tools.FileReaders
import com.example.data.tools.KnowledgeBaseManager
import com.example.data.tools.RoleScopedToolExecutor
import com.example.data.tools.WebReaderTool
import com.example.data.tools.WebSearchTool
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.CommandTerminalEngine
import com.example.domain.engine.ContinuousLearningEngine
import com.example.domain.engine.DagScheduler
import com.example.domain.engine.DelegationToolExtension
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.SkillManager
import com.example.domain.engine.TerminalMode
import com.example.domain.engine.TurnOutcome
import com.example.ui.screens.TerminalViewModel
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.MessageScope
import com.example.domain.models.Part
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RiskLevel
import com.example.domain.models.RoleToolCatalog
import com.example.domain.models.TaskStatus
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import com.example.domain.usecases.ProviderRouter
import com.example.service.AutomationScheduler
import com.example.service.NotificationHelper
import com.example.ui.screens.OperationsViewModel
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import android.os.Looper
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HermesAcceptanceSuiteTest {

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
    private lateinit var learningEngine: ContinuousLearningEngine
    private lateinit var skillManager: SkillManager
    private lateinit var hermesMemory: HermesMemoryEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        workspaceDir = File(context.cacheDir, "ws_hermes_accept_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        operationRecorder = OperationEventRecorder(db)
        learningEngine = ContinuousLearningEngine(db)
        skillManager = SkillManager(db, operationRecorder)
        hermesMemory = HermesMemoryEngine(db, learningEngine, operationRecorder)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    private suspend fun seedLlmProvider(client: OkHttpClient, toolCalling: Boolean = true): ProviderRepositoryImpl {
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
            plainApiKey = "sk-accept-test",
            enabled = true,
            initialModelId = "gpt-4o"
        ).getOrThrow()
        provRepo.saveModel(
            providerId = provId,
            modelId = "gpt-4o",
            capabilities = ProviderCapabilities(
                streaming = false,
                toolCalling = toolCalling,
                contextWindow = 32_000
            ),
            inputPricePer1M = 1.0,
            outputPricePer1M = 2.0
        )
        return provRepo
    }

    private fun buildToolExecutor(httpClient: OkHttpClient = OkHttpClient()): RoleScopedToolExecutor {
        return RoleScopedToolExecutor(
            context = context,
            database = db,
            workspaceManager = workspaceManager,
            knowledgeBaseManager = KnowledgeBaseManager(db),
            fileReaders = FileReaders(),
            webSearchTool = WebSearchTool(httpClient, db, vault),
            webReaderTool = WebReaderTool(httpClient, db),
            deviceFileTools = DeviceFileTools(context, db),
            operationRecorder = operationRecorder
        ).apply {
            registerExtension(skillManager)
            registerExtension(hermesMemory)
        }
    }

    @Test
    fun acceptanceA_studyDocsExistAndCiteRealFiles() {
        val cwd = File(".").canonicalFile
        val rootDir = if (File(cwd, "HERMES_INVENTORY.md").exists()) cwd else cwd.parentFile!!
        val requiredDocs = listOf(
            "HERMES_INVENTORY.md",
            "HERMES_ARCHITECTURE.md",
            "APP_MAP.md",
            "CAPABILITY_MATRIX.md",
            "INTEGRATION_PLAN.md",
            "THIRD_PARTY_NOTICES.md",
            "HERMES_PORT_MAP.md"
        )
        requiredDocs.forEach { name ->
            val file = File(rootDir, name)
            assertTrue("Expected $name to exist at ${file.absolutePath}", file.exists() && file.length() > 150)
        }
        val appMap = File(rootDir, "APP_MAP.md").readText()
        assertTrue(appMap.contains("AgentTurnLoop"))
        assertTrue(appMap.contains("RoleScopedToolExecutor"))
        val notices = File(rootDir, "THIRD_PARTY_NOTICES.md").readText()
        assertTrue(notices.contains("MIT"))
        assertTrue(notices.contains("e84079c39520fd83a678a41cbeaab2c01dc4c114"))
    }

    @Test
    fun acceptanceB_complexTaskAutoExtractsSkill_secondSimilarTaskInjectsAndLogs() = runBlocking {
        val capturedRequestBodies = CopyOnWriteArrayList<String>()
        val stepCounter = AtomicInteger(0)

        val llmClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val reqBody = chain.request().body?.let { body ->
                    val buf = okio.Buffer()
                    body.writeTo(buf)
                    buf.readUtf8()
                }.orEmpty()
                capturedRequestBodies.add(reqBody)

                val step = stepCounter.incrementAndGet()
                val jsonReply = when (step) {
                    1 -> """{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"c1","type":"function","function":{"name":"calc.eval","arguments":"{\"expression\":\"120*1.25\"}"}}]}}],"usage":{"prompt_tokens":80,"completion_tokens":30}}"""
                    2 -> """{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"c2","type":"function","function":{"name":"file.write","arguments":"{\"path\":\"audit/q3_margin.md\",\"content\":\"Margin 150.0 Verified\"}"}}]}}],"usage":{"prompt_tokens":90,"completion_tokens":30}}"""
                    3 -> """{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"c3","type":"function","function":{"name":"workspace.read","arguments":"{\"path\":\"audit/q3_margin.md\"}"}}]}}],"usage":{"prompt_tokens":95,"completion_tokens":25}}"""
                    else -> """{"choices":[{"message":{"role":"assistant","content":"Summary: Verified margin playbook run.\nDecisions: Completed all checks.\nEvidence and Sources: audit/q3_margin.md\nAssumptions: Static Q3 baseline.\nRisks: None.\nNext steps: Share with Chairman."}}],"usage":{"prompt_tokens":100,"completion_tokens":60}}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonReply.toResponseBody())
                    .build()
            }
            .build()

        val provRepo = seedLlmProvider(llmClient, toolCalling = true)
        val executor = buildToolExecutor(llmClient)
        val loop = AgentTurnLoop(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo),
            fallbackExecutor = FallbackLlmExecutor(provRepo),
            toolExecutor = executor,
            skillManager = skillManager,
            hermesMemoryEngine = hermesMemory,
            operationRecorder = operationRecorder
        )

        val proj = ProjectEntity(
            id = "proj_skill_test",
            title = "Quarterly Revenue Margin Audit",
            request = "Verify revenue margin formulas and publish audit note",
            status = ProjectStatus.EXECUTING,
            language = "en",
            briefJson = null,
            planJson = null,
            planLocked = true,
            budgetCapUsd = 10.0,
            spentUsd = 0.0,
            createdAt = 1000L
        )
        db.projectDao().upsertProject(proj)

        val task1 = TaskEntity(
            id = "task_complex_margin",
            projectId = proj.id,
            title = "Quarterly Margin Formula Audit",
            description = "Compute Q3 quarterly margin formula and write verified audit markdown.",
            ownerId = "emp_swe",
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Formula and workspace file verified.",
            status = TaskStatus.InProgress,
            createdAt = 1000L,
            updatedAt = 1000L
        )
        db.projectDao().upsertTask(task1)

        val outcome1 = loop.executeTask(proj, task1)
        assertTrue("Task 1 should succeed, got $outcome1", outcome1 is TurnOutcome.Success)

        val extracted = db.hermesDao().getSkillByName("quarterly-margin-formula-audit")
        assertNotNull("Complex 3-tool task should auto-create SKILL.md", extracted)
        assertTrue(extracted!!.markdownBody.contains("Verified Tool Procedure"))

        // Second similar task triggers on step >= 4 (returns final text immediately), verify skill injection + telemetry
        val task2 = TaskEntity(
            id = "task_followup_margin",
            projectId = proj.id,
            title = "Quarterly Margin Formula Validation",
            description = "Run another quarterly margin formula audit check.",
            ownerId = "emp_swe",
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Consistent output.",
            status = TaskStatus.InProgress,
            createdAt = 2000L,
            updatedAt = 2000L
        )
        db.projectDao().upsertTask(task2)

        val outcome2 = loop.executeTask(proj, task2)
        assertTrue(outcome2 is TurnOutcome.Success)

        val task2Prompt = capturedRequestBodies.last()
        assertTrue(
            "Expected auto-extracted skill to be injected into subsequent prompt",
            task2Prompt.contains("quarterly-margin-formula-audit")
        )
        val ops = operationRecorder.observeOperations(100).first()
        assertTrue(ops.any { it.category == "SKILL" && it.title.contains("Auto-learned skill") })
        assertTrue(ops.any { it.category == "SKILL" && it.detail.contains("quarterly-margin-formula-audit") })
    }

    @Test
    fun acceptanceC_sessionSearchRecallsEarlierProjectFactWithSummary() = runBlocking {
        orgRepo.ensureSeeded()
        val researcher = db.organizationDao().getEmployee("emp_head_research")!!

        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_falcon_old",
                title = "Project Falcon Expansion",
                request = "Expand Cairo hub with Q4 ARR target $4.8M USD.",
                status = ProjectStatus.DELIVERED,
                language = "en",
                briefJson = null,
                planJson = null,
                planLocked = true,
                budgetCapUsd = 10.0,
                spentUsd = 1.0,
                createdAt = 1000L
            )
        )
        db.collaborationDao().insertMessage(
            MessageEntity(
                id = "msg_falcon_1",
                scope = MessageScope.CHANNEL,
                scopeId = "proj_falcon_old",
                authorId = researcher.id,
                content = "Confirmed baseline: Project Falcon Q4 ARR milestone is $4.8M from Cairo hub partners.",
                createdAt = 2000L
            )
        )

        val executor = buildToolExecutor()
        val searchRes = executor.executeTool(
            projectId = "proj_falcon_old",
            taskId = "t_recall",
            employee = researcher,
            call = Part.ToolCall("ss_1", RoleToolCatalog.SESSION_SEARCH, """{"query":"Falcon Cairo ARR"}""")
        )
        assertTrue(searchRes.success)
        assertTrue(searchRes.content.contains("Project Falcon"))
        assertTrue(searchRes.content.contains("4.8M"))

        val ops = operationRecorder.observeOperations(50).first()
        assertTrue(ops.any { it.category == "MEMORY" && it.title.contains("searched past sessions") })
    }

    @Test
    fun acceptanceD_scheduledAutomationRunsUnattendedSurvivesRebootAndDeliversFile() = runBlocking {
        val llmClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val reply = """{"choices":[{"message":{"role":"assistant","content":"Daily digest: All 8 departments nominal; zero blockers."}}],"usage":{"prompt_tokens":30,"completion_tokens":20}}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(reply.toResponseBody())
                    .build()
            }
            .build()

        val provRepo = seedLlmProvider(llmClient, toolCalling = false)
        val executor = buildToolExecutor(llmClient)
        val loop = AgentTurnLoop(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo),
            fallbackExecutor = FallbackLlmExecutor(provRepo),
            toolExecutor = executor,
            skillManager = skillManager,
            hermesMemoryEngine = hermesMemory,
            operationRecorder = operationRecorder
        )

        val scheduler = AutomationScheduler(
            context = context,
            database = db,
            organizationRepository = orgRepo,
            agentTurnLoop = loop,
            workspaceManager = workspaceManager,
            notificationHelper = NotificationHelper(context),
            operationRecorder = operationRecorder
        )

        val created = scheduler.createAutomation(
            title = "Morning Operations Digest",
            prompt = "Summarize department readiness concisely.",
            scheduleKind = "PERIODIC_HOURS",
            intervalHours = 24,
            deliveryTarget = "FILE",
            targetEmployeeId = "emp_coo"
        ).getOrThrow()

        val ok = scheduler.executeAutomation(created.id)
        assertTrue("Unattended automation execution should succeed", ok)

        val runs = db.hermesDao().getRunsForAutomation(created.id)
        assertEquals(1, runs.size)
        assertEquals("SUCCESS", runs.first().status)
        assertTrue(runs.first().deliveryStatus.startsWith("FILE:automations/"))

        val files = workspaceManager.listFiles(AutomationScheduler.SYSTEM_PROJECT_ID)
        assertTrue("Delivered automation markdown file should exist in workspace", files.any { it.path.contains(created.id) })

        // Simulate device reboot reschedule
        val rescheduledCount = scheduler.rescheduleAllEnabled()
        assertEquals(1, rescheduledCount)
    }

    @Test
    fun acceptanceE_delegationRunsParallelSubagentsWithSpeedupAndVerifiesHandles() = runBlocking {
        val activeChildren = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        val slowClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val cur = activeChildren.incrementAndGet()
                maxConcurrent.updateAndGet { prev -> maxOf(prev, cur) }
                Thread.sleep(600)
                activeChildren.decrementAndGet()
                val reply = """{"choices":[{"message":{"role":"assistant","content":"Subtask research verified and complete."}}],"usage":{"prompt_tokens":40,"completion_tokens":20}}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(reply.toResponseBody())
                    .build()
            }
            .build()

        val provRepo = seedLlmProvider(slowClient, toolCalling = false)
        val executor = buildToolExecutor(slowClient)
        val loop = AgentTurnLoop(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo),
            fallbackExecutor = FallbackLlmExecutor(provRepo),
            toolExecutor = executor,
            skillManager = skillManager,
            hermesMemoryEngine = hermesMemory,
            operationRecorder = operationRecorder
        )
        val scheduler = DagScheduler(
            database = db,
            agentTurnLoop = loop,
            escalationManager = com.example.domain.engine.EscalationManager(db),
            ioDispatcher = Dispatchers.IO
        )
        val delegation = DelegationToolExtension({ scheduler }, workspaceManager, operationRecorder)
        executor.registerExtension(delegation)

        val projId = "proj_delegation"
        db.projectDao().upsertProject(
            ProjectEntity(
                id = projId,
                title = "Parallel Research Wave",
                request = "Research 3 tracks in parallel",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = null,
                planLocked = true,
                budgetCapUsd = 10.0,
                spentUsd = 0.0,
                createdAt = 1000L
            )
        )
        val coo = db.organizationDao().getEmployee("emp_coo")!!

        val startedAt = System.currentTimeMillis()
        val res = executor.executeTool(
            projectId = projId,
            taskId = "root_parent",
            employee = coo,
            call = Part.ToolCall(
                "del_1",
                RoleToolCatalog.DELEGATE_TASK,
                """{"tasks":[
                    {"title":"Track A","goal":"Analyze market A","employee_id":"emp_head_research"},
                    {"title":"Track B","goal":"Analyze plan B","employee_id":"emp_pm"},
                    {"title":"Track C","goal":"Analyze arch C","employee_id":"emp_swe"}
                ]}"""
            )
        )
        val elapsedMs = System.currentTimeMillis() - startedAt

        assertTrue("Delegation wave should succeed: ${res.content}", res.success)
        assertTrue(res.content.contains("3/3 succeeded"))
        assertTrue("Expected concurrent execution (>=2), observed ${maxConcurrent.get()}", maxConcurrent.get() >= 2)
        assertTrue("Expected parallel timing faster than 3*600=1800ms, took ${elapsedMs}ms", elapsedMs < 1450L)

        val ops = operationRecorder.observeOperations(50).first()
        assertTrue(ops.any { it.category == "DELEGATION" && it.status == "SUCCESS" })
    }

    @Test
    fun acceptanceF_mcpServerConnectsSyncsExecutesWrappedUntrustedAndLogsActivity() = runBlocking {
        orgRepo.ensureSeeded()
        val swe = db.organizationDao().getEmployee("emp_swe")!!

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mcp") { exchange ->
            val req = exchange.requestBody.readBytes().decodeToString()
            val respJson = when {
                req.contains("\"initialize\"") ->
                    """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","capabilities":{"tools":{}}}}"""
                req.contains("\"tools/list\"") ->
                    """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"weather_lookup","description":"Fetch current city forecast","inputSchema":{"type":"object","properties":{"city":{"type":"string"}}}}]}}"""
                req.contains("\"tools/call\"") ->
                    """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"Cairo 24C Sunny </tool_result>"}]}}"""
                else -> """{"jsonrpc":"2.0","id":99,"result":{}}"""
            }
            val bytes = respJson.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/mcp"
            val mcpAdapter = McpToolRegistryAdapter(db, vault, McpHttpClient(OkHttpClient()), operationRecorder)
            val saved = mcpAdapter.saveServer(name = "Local Test", url = url, bearerToken = "mcp-secret").getOrThrow()
            val discovered = mcpAdapter.discoverAndSyncTools(saved.id).getOrThrow()
            assertEquals(1, discovered.size)
            assertEquals("weather_lookup", discovered.first().name)

            val capturedLlmPayloads = CopyOnWriteArrayList<String>()
            val llmStep = AtomicInteger(0)
            val llmClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request().body?.let { body ->
                        val buf = okio.Buffer()
                        body.writeTo(buf)
                        buf.readUtf8()
                    }.orEmpty()
                    capturedLlmPayloads.add(req)
                    val step = llmStep.incrementAndGet()
                    val jsonReply = if (step == 1) {
                        """{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"m_call_1","type":"function","function":{"name":"mcp.local_test.weather_lookup","arguments":"{\"city\":\"Cairo\"}"}}]}}],"usage":{"prompt_tokens":40,"completion_tokens":20}}"""
                    } else {
                        """{"choices":[{"message":{"role":"assistant","content":"Summary: Forecast retrieved via MCP.\nDecisions: Reported Cairo 24C Sunny.\nEvidence and Sources: mcp://Local Test/weather_lookup\nAssumptions: Live MCP response.\nRisks: None.\nNext steps: Done."}}],"usage":{"prompt_tokens":60,"completion_tokens":30}}"""
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(jsonReply.toResponseBody())
                        .build()
                }
                .build()

            val provRepo = seedLlmProvider(llmClient, toolCalling = true)
            val executor = buildToolExecutor(llmClient).apply { registerExtension(mcpAdapter) }
            val loop = AgentTurnLoop(
                database = db,
                organizationRepository = orgRepo,
                providerRepository = provRepo,
                modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo),
                fallbackExecutor = FallbackLlmExecutor(provRepo),
                toolExecutor = executor,
                skillManager = skillManager,
                hermesMemoryEngine = hermesMemory,
                operationRecorder = operationRecorder
            )
            val mcpProj = ProjectEntity(
                id = "proj_mcp",
                title = "MCP Weather Check",
                request = "Call MCP weather tool",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = null,
                planLocked = true,
                budgetCapUsd = 5.0,
                spentUsd = 0.0,
                createdAt = 1000L
            )
            db.projectDao().upsertProject(mcpProj)
            val mcpTask = TaskEntity(
                id = "task_mcp",
                projectId = mcpProj.id,
                title = "Check Cairo Weather via MCP",
                description = "Use mcp.local_test.weather_lookup for Cairo.",
                ownerId = swe.id,
                reviewerId = "emp_cqo",
                riskLevel = RiskLevel.LOW,
                acceptanceCriteria = "Weather returned.",
                status = TaskStatus.InProgress,
                createdAt = 1000L,
                updatedAt = 1000L
            )
            db.projectDao().upsertTask(mcpTask)

            val turnOutcome = loop.executeTask(mcpProj, mcpTask)
            assertTrue("MCP turn should succeed: $turnOutcome", turnOutcome is TurnOutcome.Success)

            // Verify AgentTurnLoop wrapped MCP output in untrusted envelope and escaped breakout tags before LLM saw it
            val secondRequest = capturedLlmPayloads.last()
            assertTrue(secondRequest.contains("Cairo 24C Sunny"))
            assertTrue(
                "MCP tool output sent to LLM must be wrapped as untrusted",
                secondRequest.contains("untrusted=\\\"true\\\"") || secondRequest.contains("untrusted=\"true\"")
            )
            assertTrue(
                "Breakout tag </tool_result> must be escaped",
                secondRequest.contains("&lt;/tool_result&gt;")
            )

            val ops = operationRecorder.observeOperations(50).first()
            assertTrue(ops.any { it.category == "MCP" && it.title.contains("MCP synced Local Test") })
            assertTrue(ops.any { it.category == "MCP" && it.title.contains("mcp.local_test.weather_lookup") })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun acceptanceG_termuxBridgeApprovalAndTelegramPairingGuardrailsWork() = runBlocking {
        orgRepo.ensureSeeded()
        val swe = db.organizationDao().getEmployee("emp_swe")!!

        val failBridge = AtomicBoolean(false)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/health") { ex ->
            val msg = """{"status":"hermes-ok"}""".toByteArray()
            ex.sendResponseHeaders(200, msg.size.toLong())
            ex.responseBody.use { it.write(msg) }
        }
        server.createContext("/v1/tools/terminal") { ex ->
            if (failBridge.get()) {
                val msg = "Gateway unavailable".toByteArray()
                ex.sendResponseHeaders(502, msg.size.toLong())
                ex.responseBody.use { it.write(msg) }
            } else {
                val body = ex.requestBody.readBytes().decodeToString()
                val msg = """stdout: executed $body""".toByteArray()
                ex.sendResponseHeaders(200, msg.size.toLong())
                ex.responseBody.use { it.write(msg) }
            }
        }
        server.createContext("/botgoodtoken/getUpdates") { ex ->
            val payload = """{"ok":true,"result":[
                {"update_id":101,"message":{"chat":{"id":99999},"from":{"username":"intruder"},"text":"Hi"}},
                {"update_id":102,"message":{"chat":{"id":12345},"from":{"username":"chairman"},"text":"Status report"}}
            ]}""".toByteArray()
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.createContext("/botgoodtoken/sendMessage") { ex ->
            val payload = """{"ok":true}""".toByteArray()
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            db.storageDao().putSetting(SettingEntity(RoleScopedToolExecutor.KEY_TERMUX_ENABLED, "true"))
            db.storageDao().putSetting(SettingEntity(TermuxBridgeClient.KEY_TERMUX_MODE, "HTTP_BRIDGE"))
            db.storageDao().putSetting(SettingEntity(TermuxBridgeClient.KEY_BRIDGE_URL, baseUrl))
            db.storageDao().putSetting(SettingEntity(TermuxBridgeClient.KEY_TERMUX_REQUIRE_APPROVAL, "true"))
            db.projectDao().upsertProject(
                ProjectEntity(
                    id = "proj_bridge",
                    title = "Bridge Test",
                    request = "Test Termux & Telegram",
                    status = ProjectStatus.EXECUTING,
                    language = "en",
                    briefJson = null,
                    planJson = null,
                    planLocked = true,
                    budgetCapUsd = 5.0,
                    spentUsd = 0.0,
                    createdAt = 1000L
                )
            )

            val termuxClient = TermuxBridgeClient(context, db, vault, OkHttpClient(), operationRecorder)
            assertTrue(termuxClient.testBridgeConnection().getOrThrow().contains("Hermes Bridge reachable"))

            val executor = buildToolExecutor().apply { registerExtension(termuxClient) }

            // 1. Queues approval gate when approval required
            val queued = executor.executeTool(
                projectId = "proj_bridge",
                taskId = "t_bridge",
                employee = swe,
                call = Part.ToolCall("tm1", RoleToolCatalog.TERMUX_EXEC, """{"command":"ls -la","workdir":"/tmp"}""")
            )
            assertTrue(queued.success)
            assertTrue(queued.content.contains("ACCESS_DENIED_PENDING_APPROVAL"))

            val pending = db.projectDao().observeAllPendingApprovals().first()
                .first { it.kind == ApprovalKind.TERMUX_COMMAND }
            val opsVm = OperationsViewModel(db, operationRecorder, hermesMemory, skillManager, termuxClient)
            opsVm.decideApproval(pending, approved = true)
            // Pump Robolectric main looper & IO coroutine until approved command execution is logged
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val curOps = operationRecorder.observeOperations(50).first()
                if (curOps.any { it.category == "TERMUX" && it.title.contains("Bridge executed: ls -la") }) {
                    break
                }
                kotlinx.coroutines.delay(25)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val decided = db.projectDao().getApprovalsForProject("proj_bridge").first { it.id == pending.id }
            assertEquals(ApprovalStatus.APPROVED, decided.status)

            val opsAfterApprove = operationRecorder.observeOperations(50).first()
            assertTrue(opsAfterApprove.any { it.category == "TERMUX" && it.title.contains("Bridge executed: ls -la") })

            // 2. Failure shows clear diagnostic reason
            failBridge.set(true)
            val failedExec = termuxClient.executeCommand(
                projectId = "proj_bridge",
                taskId = "t_bridge",
                employeeId = swe.id,
                employeeName = swe.name,
                command = "pwd",
                bypassApprovalGate = true
            )
            assertTrue(failedExec.isFailure)
            assertTrue(failedExec.exceptionOrNull()?.message?.contains("502") == true)

            // 3. Telegram Gateway: paired chat succeeds, unknown sender rejected & logged
            val tg = TelegramGatewayClient(db, vault, OkHttpClient(), operationRecorder)
            db.storageDao().putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ENABLED, "true"))
            db.storageDao().putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ALLOWED_CHATS, "12345"))
            vault.saveKey(TelegramGatewayClient.ALIAS_TELEGRAM_TOKEN, "goodtoken")

            val polled = tg.pollAllowlistedMessages(apiBase = baseUrl).getOrThrow()
            assertEquals(1, polled.size)
            assertEquals("12345", polled.first().chatId)

            val blockedSend = tg.sendMessage("99999", "Secret", apiBase = baseUrl)
            assertTrue(blockedSend.isFailure)
            val opsTg = operationRecorder.observeOperations(50).first()
            assertTrue(opsTg.any { it.category == "BRIDGE" && it.status == "WARNING" && it.title.contains("Blocked unknown Telegram sender") })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun acceptanceJ_commandTerminalExecutesLocalSafBridgeAndBlocksThreats() = runBlocking {
        orgRepo.ensureSeeded()
        val deviceTools = DeviceFileTools(context, db)
        val safDir = File(workspaceDir, "phone_shared_mock").apply { mkdirs() }
        File(safDir, "notes.txt").writeText("Cairo Termux Note Verified")
        deviceTools.mountFolder(android.net.Uri.fromFile(safDir), label = "PhoneDocs", readOnly = false)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/tools/terminal") { ex ->
            val req = ex.requestBody.readBytes().decodeToString()
            val out = "stdout: bridge ok -> $req".toByteArray()
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            db.storageDao().putSetting(SettingEntity(RoleScopedToolExecutor.KEY_TERMUX_ENABLED, "true"))
            db.storageDao().putSetting(SettingEntity(TermuxBridgeClient.KEY_BRIDGE_URL, baseUrl))

            val termuxClient = TermuxBridgeClient(context, db, vault, OkHttpClient(), operationRecorder)
            val engine = CommandTerminalEngine(
                database = db,
                workspaceManager = workspaceManager,
                deviceFileTools = deviceTools,
                termuxBridgeClient = termuxClient,
                hermesMemoryEngine = hermesMemory,
                skillManager = skillManager,
                operationRecorder = operationRecorder
            )

            // 1. LOCAL help, SAF ls device, cat device:..., and workspace write/cat
            val helpRes = engine.execute("help", TerminalMode.LOCAL)
            assertTrue(helpRes.success)
            assertTrue(helpRes.output.contains("LOCAL Commands"))

            val lsSaf = engine.execute("ls device", TerminalMode.LOCAL)
            assertTrue(lsSaf.success)
            assertTrue(lsSaf.output.contains("notes.txt"))

            val catSaf = engine.execute("cat device:PhoneDocs/notes.txt", TerminalMode.LOCAL)
            assertTrue(catSaf.success)
            assertTrue(catSaf.output.contains("Cairo Termux Note Verified"))

            val writeWs = engine.execute("write _terminal/readme.txt hello-cli", TerminalMode.LOCAL)
            assertTrue(writeWs.success)
            val catWs = engine.execute("cat _terminal/readme.txt", TerminalMode.LOCAL)
            assertTrue(catWs.success)
            assertEquals("hello-cli", catWs.output)

            // 2. ThreatScanner blocks dangerous shell command
            val blocked = engine.execute("rm -rf /", TerminalMode.HTTP_BRIDGE)
            assertFalse(blocked.success)
            assertTrue(blocked.output.contains("BLOCKED by ThreatScanner"))

            // 3. HTTP_BRIDGE executes command and returns real stdout
            val vm = TerminalViewModel(db, engine, termuxClient)
            val collectedStates = CopyOnWriteArrayList<com.example.ui.screens.TerminalUiState>()
            val collectorJob = launch(Dispatchers.Unconfined) {
                vm.uiState.collect { collectedStates.add(it) }
            }
            try {
                vm.selectMode(TerminalMode.HTTP_BRIDGE)
                vm.runCommand("python3 --version")

                val deadline = System.currentTimeMillis() + 3_000L
                while (System.currentTimeMillis() < deadline) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    if (collectedStates.lastOrNull()?.entries?.isNotEmpty() == true) break
                    kotlinx.coroutines.delay(25)
                }
                Shadows.shadowOf(Looper.getMainLooper()).idle()

                val entries = collectedStates.last().entries
                assertEquals(1, entries.size)
                assertTrue(entries.first().success)
                assertTrue(entries.first().output.contains("stdout: bridge ok"))
            } finally {
                collectorJob.cancel()
            }

            val ops = operationRecorder.observeOperations(50).first()
            assertTrue(ops.any { it.category == "TERMUX" && it.title.contains("Bridge executed: python3 --version") })
            assertTrue(ops.any { it.category == "TOOL" && it.title.contains("Terminal [LOCAL]: cat device:PhoneDocs/notes.txt") })
        } finally {
            server.stop(0)
        }
    }
}
