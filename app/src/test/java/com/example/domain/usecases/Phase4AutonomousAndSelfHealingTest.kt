package com.example.domain.usecases

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.files.DefaultFileValidator
import com.example.data.files.DocxGenerator
import com.example.data.files.MarkdownGenerator
import com.example.data.providers.ProviderCircuitBreaker
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProjectRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.room.entity.UsageRecordEntity
import com.example.data.security.KeyVault
import com.example.data.tools.WebSearchTool
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentToolExecutor
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.engine.EmptyToolExecutor
import com.example.domain.engine.EscalationManager
import com.example.domain.engine.StructuredParseOutcome
import com.example.domain.engine.StructuredToolCallParser
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.engine.TurnOutcome
import com.example.domain.models.CompanyLimitsConfig
import com.example.domain.models.Part
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.domain.models.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Phase4AutonomousAndSelfHealingTest {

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
    private lateinit var orgRepo: OrganizationRepositoryImpl
    private lateinit var workspaceDir: File
    private lateinit var workspaceManager: WorkspaceManager
    private lateinit var fileValidator: DefaultFileValidator
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        workspaceDir = File(context.cacheDir, "phase4_ws_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
        fileValidator = DefaultFileValidator(context)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    private fun openAiOk(req: okhttp3.Request, content: String, inTok: Int = 60, outTok: Int = 30): Response {
        val escaped = json.encodeToString(content)
        val body = """{"choices":[{"message":{"role":"assistant","content":$escaped}}],"usage":{"prompt_tokens":$inTok,"completion_tokens":$outTok}}"""
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody())
            .build()
    }

    private fun openAiError(req: okhttp3.Request, code: Int, message: String): Response {
        val body = """{"error":{"message":${json.encodeToString(message)}}}"""
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Error")
            .body(body.toResponseBody())
            .build()
    }

    @Test
    fun autonomousPipeline_resolvesAmbiguityViaAssumptions_andAutoDeliversWithCalibratedThreshold() = runTest {
        orgRepo.ensureSeeded()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val content = when {
                    body.contains("Analyze intake and output JSON") ->
                        // Simulates model returning routine clarifying question instead of ready=true;
                        // autonomous intake must convert routine questions into documented assumptions and proceed!
                        """{"isReady":false,"brief":null,"questions":[{"questionNumber":1,"question":"Which output format do you prefer?","rationale":"Format preference"}],"externalBlockers":[]}"""
                    body.contains("Route brief and output JSON") ->
                        """{"primaryDepartments":[{"departmentId":"dept_research","departmentName":"Research & Intelligence","rationale":"Research scope","assignedSpecialists":["Dr. Salma Nabil"]}],"supportingDepartments":[],"executiveSummary":"Proceed autonomously."}"""
                    body.contains("Generate plan DAG JSON") ->
                        """{"summary":"Autonomous single-task delivery","tasks":[{"id":"t_auto_1","title":"Produce Launch Memo","description":"Draft Verified final deliverable & executive summary","departmentId":"dept_research","ownerId":"emp_head_research","reviewerId":"emp_cqo","riskLevel":"LOW","acceptanceCriteria":"Complete launch memo","dependsOnIds":[],"deliverableRefs":["Verified final deliverable & executive summary"],"expectedOutputs":["Launch Memo"],"estimatedCostUsd":0.10}],"totalEstimatedCostUsd":0.10}"""
                    body.contains("## Review Rules (Appendix A)") || body.contains("## Final QA Office Role") ->
                        // Calibrated 7.5 threshold passes 8/8/7/7 = 7.50!
                        """{"accuracy":8,"completeness":8,"usability":7,"professionalism":7,"fixes":[],"verifiedClaims":["Complete launch memo delivered"],"unverifiedClaims":[]}"""
                    else ->
                        "Launch Memo: Solid market positioning validated."
                }
                openAiOk(req, content)
            }
            .build()

        val cb = ProviderCircuitBreaker()
        val rl = ProviderRateLimiter()
        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, rl)
        val provId = provRepo.saveProvider(null, ProviderType.OPENAI, "OpenAI", "https://api.openai.com", "sk-1", true, "gpt-4o").getOrThrow()
        provRepo.saveModel(provId, "gpt-4o", ProviderCapabilities(streaming = false), 2.0, 8.0)
        provRepo.setDefaultModel(provId, "gpt-4o")

        val router = ProviderRouter(provRepo, db.organizationDao(), db.storageDao(), cb, rl, db.projectDao())
        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo, router)
        val exec = FallbackLlmExecutor(provRepo, cb, rl)
        val delivery = FinalDeliveryCoordinator(
            db, orgRepo, provRepo, resolver, exec,
            workspaceManager, fileValidator, MarkdownGenerator(), DocxGenerator()
        )
        val escalation = EscalationManager(db)
        val reviewEngine = RiskBasedReviewEngine(
            db, orgRepo, provRepo, resolver, exec, escalation,
            workspaceManager, fileValidator, delivery
        )
        val turnLoop = AgentTurnLoop(db, orgRepo, provRepo, resolver, exec, EmptyToolExecutor())
        val scheduler = DagScheduler(db, turnLoop, escalation, reviewEngine, Dispatchers.IO, router)
        val projRepo = ProjectRepositoryImpl(
            database = db,
            projectDao = db.projectDao(),
            organizationRepository = orgRepo,
            ceoIntakeAgent = CeoIntakeAgent(db.organizationDao(), provRepo, resolver, exec),
            cooRoutingAgent = CooRoutingAgent(db.organizationDao(), provRepo, resolver, exec),
            pmoPlanningAgent = PmoPlanningAgent(db.organizationDao(), resolver, exec, provRepo),
            dagScheduler = scheduler,
            finalDeliveryCoordinator = delivery,
            workspaceManager = workspaceManager
        )

        // Default config: autoApprovePlans=true, requireFinalSignOff=false, reviewPassAvg=7.5
        val defaults = CompanyLimitsConfig.load(db.storageDao())
        assertTrue(defaults.autoApprovePlans)
        assertFalse(defaults.requireFinalSignOff)
        assertEquals(7.5, defaults.reviewPassAvgThreshold, 0.01)

        val projectId = projRepo.submitProjectAndRunAutonomously("Launch new fitness tracker", "en").getOrThrow()

        var status = db.projectDao().getProject(projectId)?.status
        withContext(Dispatchers.Default) {
            repeat(100) {
                if (status == ProjectStatus.DELIVERED) return@repeat
                delay(40)
                status = db.projectDao().getProject(projectId)?.status
            }
        }

        assertEquals(ProjectStatus.DELIVERED, status)
        val savedProj = db.projectDao().getProject(projectId)!!
        val brief = json.decodeFromString<ProjectBrief>(savedProj.briefJson!!)
        assertTrue(brief.assumptions.any { it.contains("output format", ignoreCase = true) })
        assertTrue(savedProj.budgetCapUsd >= CompanyLimitsConfig.DEFAULT_PROJECT_BUDGET_USD)
        val audit = db.storageDao().getAllAuditLogs()
        assertTrue(audit.any { it.action == "INTAKE_ASSUMPTIONS_LOGGED" })
        assertTrue(audit.any { it.action == "PROJECT_DELIVERED" })
    }

    @Test
    fun externalBlocker_pausesIntake_andDailyAndPerTaskSpendCapsPauseCleanly() = runTest {
        orgRepo.ensureSeeded()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val content = if (body.contains("Analyze intake and output JSON")) {
                    """{"isReady":false,"brief":null,"questions":[],"externalBlockers":["Required financial CSV input is unreadable"]}"""
                } else {
                    "Tool step response"
                }
                openAiOk(req, content, inTok = 10_000, outTok = 5_000)
            }
            .build()

        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, ProviderRateLimiter())
        val provId = provRepo.saveProvider(null, ProviderType.OPENAI, "OpenAI", "https://api.openai.com", "sk-1", true, "gpt-4o").getOrThrow()
        provRepo.saveModel(provId, "gpt-4o", ProviderCapabilities(streaming = false), 100.0, 200.0)
        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val exec = FallbackLlmExecutor(provRepo)
        val projRepo = ProjectRepositoryImpl(
            database = db,
            projectDao = db.projectDao(),
            organizationRepository = orgRepo,
            ceoIntakeAgent = CeoIntakeAgent(db.organizationDao(), provRepo, resolver, exec),
            cooRoutingAgent = CooRoutingAgent(db.organizationDao(), provRepo, resolver, exec),
            pmoPlanningAgent = PmoPlanningAgent(db.organizationDao(), resolver, exec, provRepo)
        )

        // 1. External blocker pauses cleanly in CLARIFYING
        val blockedProjId = projRepo.submitProjectAndRunAutonomously("Analyze missing CSV", "en").getOrThrow()
        assertEquals(ProjectStatus.CLARIFYING, projRepo.getProject(blockedProjId)?.status)
        assertTrue(db.storageDao().getAllAuditLogs().any { it.action == "EXTERNAL_BLOCKER_PAUSED" })

        // 2. Per-task budget cap triggers Paused(forBudget = true)
        db.storageDao().putSetting(SettingEntity(AgentTurnLoop.KEY_PER_TASK_CAP_USD, "0.02"))
        db.storageDao().putSetting(SettingEntity(AgentTurnLoop.KEY_DAILY_SPEND_CAP_USD, "50.00"))
        val multiStepToolExecutor = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String) =
                listOf(ToolSpec("echo", "Echo", "{}"))
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall) =
                ToolExecutionOutcome("mem", "ok", true)
        }
        val loop = AgentTurnLoop(db, orgRepo, provRepo, resolver, exec, multiStepToolExecutor)
        val proj = ProjectEntity("p_cap", "Cap Test", "Run", ProjectStatus.EXECUTING, "en", null, "{\"tasks\":[],\"summary\":\"x\"}", true, 20.0, 0.0, 1L)
        val task = TaskEntity("t_cap", "p_cap", "Costly Task", "Work", "emp_swe", "emp_cqo", RiskLevel.LOW, "Done", TaskStatus.InProgress, createdAt = 1L, updatedAt = 1L)
        db.projectDao().upsertProject(proj)
        db.projectDao().upsertTask(task)

        // Pre-seed previous task cost > per-task cap
        val cappedTask = task.copy(resultJson = """{"summary":"prev","rawOutput":"x","totalCostUsd":0.05}""")
        val taskCapOutcome = loop.executeTask(proj, cappedTask)
        assertTrue(taskCapOutcome is TurnOutcome.Paused)
        assertTrue((taskCapOutcome as TurnOutcome.Paused).forBudget)
        assertTrue(taskCapOutcome.reason.contains("Per-task budget cap"))

        // 3. Daily spend cap blocks new project submission & task turns cleanly
        db.storageDao().putSetting(SettingEntity(AgentTurnLoop.KEY_DAILY_SPEND_CAP_USD, "1.00"))
        db.storageDao().insertUsageRecord(
            UsageRecordEntity(
                id = UUID.randomUUID().toString(),
                employeeId = "emp_swe",
                projectId = "p_cap",
                providerId = provId,
                model = "gpt-4o",
                inTokens = 1000,
                outTokens = 1000,
                costUsd = 1.50,
                createdAt = System.currentTimeMillis()
            )
        )
        val dailyBlockedSubmit = projRepo.submitProjectAndRunAutonomously("New project over daily cap", "en")
        assertTrue(dailyBlockedSubmit.isFailure)
        assertTrue(dailyBlockedSubmit.exceptionOrNull()!!.message!!.contains("Daily spend cap"))

        val dailyTurnOutcome = loop.executeTask(proj, task)
        assertTrue(dailyTurnOutcome is TurnOutcome.Paused)
        assertTrue((dailyTurnOutcome as TurnOutcome.Paused).reason.contains("Daily spend cap"))
    }

    @Test
    fun dagScheduler_selfHealsAcrossRetryFailoverAndDynamicSplit_rewiringDownstreamDeps() = runTest {
        orgRepo.ensureSeeded()
        val failAttempts = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val url = req.url.toString()

                when {
                    // t_split monolith fails until split into t_split_sub_1 and t_split_sub_2
                    Regex("""Task ID: t_split(?![_a-zA-Z0-9])""").containsMatchIn(body) -> {
                        failAttempts.incrementAndGet()
                        openAiError(req, 400, "Context length exceeded for monolith task")
                    }
                    // Route failover test task "t_failover": fails on p1 (primary.test), succeeds on p2 (backup.test)
                    Regex("""Task ID: t_failover(?![_a-zA-Z0-9])""").containsMatchIn(body) && url.contains("primary.test") -> {
                        openAiError(req, 503, "Primary gateway error")
                    }
                    else -> {
                        openAiOk(req, "Completed cleanly after healing.")
                    }
                }
            }
            .build()

        val cb = ProviderCircuitBreaker()
        val rl = ProviderRateLimiter()
        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, rl)
        val p1 = provRepo.saveProvider(null, ProviderType.OPENAI_COMPAT, "Primary", "https://primary.test", "k1", true, "m-primary").getOrThrow()
        provRepo.saveModel(p1, "m-primary", ProviderCapabilities(streaming = false), 1.0, 2.0)
        val p2 = provRepo.saveProvider(null, ProviderType.OPENAI_COMPAT, "Backup", "https://backup.test", "k2", true, "m-backup").getOrThrow()
        provRepo.saveModel(p2, "m-backup", ProviderCapabilities(streaming = false), 1.0, 2.0)
        provRepo.setDefaultModel(p1, "m-primary")

        val router = ProviderRouter(provRepo, db.organizationDao(), db.storageDao(), cb, rl, db.projectDao())
        // Pin t_failover to primary initially
        router.setTaskRoute("t_failover", p1, "m-primary")

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo, router)
        val exec = FallbackLlmExecutor(provRepo, cb, rl)
        val escalation = EscalationManager(db)
        val reviewAdvancer = object : com.example.domain.engine.TaskReviewHook {
            override suspend fun onTaskEnteredReview(projectId: String, taskId: String) {
                val t = db.projectDao().getTask(taskId) ?: return
                db.projectDao().upsertTask(t.copy(status = TaskStatus.Done))
            }
        }
        val turnLoop = AgentTurnLoop(db, orgRepo, provRepo, resolver, exec, EmptyToolExecutor())
        val scheduler = DagScheduler(db, turnLoop, escalation, reviewAdvancer, Dispatchers.IO, router)

        val plan = ProjectPlanDto(
            summary = "Self-healing DAG",
            tasks = listOf(
                PlannedTaskDto("t_failover", "Route Failover Task", "Desc", "dept_tech", "emp_swe", "emp_cqo", RiskLevel.LOW, "Pass"),
                PlannedTaskDto("t_split", "Monolith Task", "Large scope", "dept_tech", "emp_swe", "emp_cqo", RiskLevel.LOW, "Pass"),
                PlannedTaskDto("t_downstream", "Final Merge", "Merge outputs", "dept_research", "emp_head_research", "emp_cqo", RiskLevel.LOW, "Pass", dependsOnIds = listOf("t_split"))
            ),
            totalEstimatedCostUsd = 0.50
        )
        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_heal",
                title = "Healing Test",
                request = "Test self-healing",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = json.encodeToString(plan),
                planLocked = true,
                budgetCapUsd = 15.0,
                spentUsd = 0.0,
                createdAt = 1L
            )
        )
        db.projectDao().upsertTasks(
            listOf(
                TaskEntity("t_failover", "proj_heal", "Route Failover Task", "Desc", "emp_swe", "emp_cqo", RiskLevel.LOW, "Pass", TaskStatus.Backlog, createdAt = 1L, updatedAt = 1L),
                TaskEntity("t_split", "proj_heal", "Monolith Task", "Large scope", "emp_swe", "emp_cqo", RiskLevel.LOW, "Pass", TaskStatus.Backlog, createdAt = 2L, updatedAt = 2L),
                TaskEntity("t_downstream", "proj_heal", "Final Merge", "Merge outputs", "emp_head_research", "emp_cqo", RiskLevel.LOW, "Pass", TaskStatus.Backlog, createdAt = 3L, updatedAt = 3L)
            )
        )
        db.projectDao().insertDependencies(listOf(TaskDependencyEntity("t_downstream", "t_split")))

        val summary = scheduler.runProjectUntilSettled("proj_heal")
        val allTasksDebug = db.projectDao().getTasksForProject("proj_heal")
        println("DEBUG_ALL_TASKS: " + allTasksDebug.map { "${it.id}:${it.status}:reason=${it.blockedReason}" })
        assertEquals(0, summary.blockedCount)
        assertEquals(0, summary.pendingBacklogCount)

        // Subtasks created & completed, downstream task completed, parent marked Done
        val allTasks = db.projectDao().getTasksForProject("proj_heal")
        assertTrue(allTasks.any { it.id == "t_split_sub_1" && it.status == TaskStatus.Done })
        assertTrue(allTasks.any { it.id == "t_split_sub_2" && it.status == TaskStatus.Done })
        assertEquals(TaskStatus.Done, allTasks.first { it.id == "t_downstream" }.status)
        assertEquals(TaskStatus.Done, allTasks.first { it.id == "t_failover" }.status)

        val deps = db.projectDao().getDependenciesForProject("proj_heal")
        assertTrue(deps.any { it.taskId == "t_split_sub_2" && it.dependsOnTaskId == "t_split_sub_1" })
        assertTrue(deps.any { it.taskId == "t_downstream" && it.dependsOnTaskId == "t_split_sub_2" })

        val actions = db.storageDao().getAllAuditLogs().map { it.action }.toSet()
        assertTrue("TASK_SELF_HEAL_RETRY" in actions)
        assertTrue("TASK_SELF_HEAL_FAILOVER" in actions)
        assertTrue("TASK_SELF_HEAL_SPLIT" in actions)
    }

    @Test
    fun structuredToolParser_autoDowngradesUnsupportedNativeTools_andWebSearchDegradesGracefully() = runTest {
        orgRepo.ensureSeeded()
        val tools = listOf(
            ToolSpec(
                name = "file.write",
                description = "Write file",
                jsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""
            )
        )

        // 1. Parser supports XML <tool_call>, shorthand file_write, and missing required-arg ValidationError
        val xmlCall = StructuredToolCallParser.parseAndValidate(
            """<tool_call>{"tool":"file_write","arguments":{"path":"notes.md","content":"hello"}}</tool_call>""",
            step = 1,
            allowedTools = tools
        )
        assertTrue(xmlCall is StructuredParseOutcome.ToolCalls)
        assertEquals("file.write", (xmlCall as StructuredParseOutcome.ToolCalls).calls.first().name)

        val invalidMissingArg = StructuredToolCallParser.parseAndValidate(
            """{"action":"tool_call","tool":"file.write","arguments":{"path":"notes.md"}}""",
            step = 1,
            allowedTools = tools
        )
        assertTrue(invalidMissingArg is StructuredParseOutcome.ValidationError)

        // 2. AgentTurnLoop auto-downgrades toolCalling=false when endpoint rejects native tools param
        val callNum = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val n = callNum.incrementAndGet()
                if (n == 1 && body.contains("\"tools\"")) {
                    openAiError(req, 400, "Model does not support tool calling parameter 'tools'")
                } else if (body.contains("Output valid JSON") || callNum.get() == 2) {
                    openAiOk(req, """{"action":"final","answer":"Auto-downgraded and completed via structured fallback."}""")
                } else {
                    openAiOk(req, """{"action":"final","answer":"Done."}""")
                }
            }
            .build()

        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, ProviderRateLimiter())
        val provId = provRepo.saveProvider(null, ProviderType.OPENAI_COMPAT, "CustomNIM", "https://nim.test", "k", true, "llama-custom").getOrThrow()
        provRepo.saveModel(provId, "llama-custom", ProviderCapabilities(streaming = false, toolCalling = true), 0.5, 0.5)
        provRepo.setDefaultModel(provId, "llama-custom")

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val exec = FallbackLlmExecutor(provRepo)
        val toolExec = object : AgentToolExecutor {
            override suspend fun getAllowedTools(employee: EmployeeEntity, projectId: String) = tools
            override suspend fun executeTool(projectId: String, taskId: String, employee: EmployeeEntity, call: Part.ToolCall) =
                ToolExecutionOutcome("file", "ok", true)
        }
        val turnLoop = AgentTurnLoop(db, orgRepo, provRepo, resolver, exec, toolExec)
        val proj = ProjectEntity("p_downgrade", "Downgrade", "Test", ProjectStatus.EXECUTING, "en", null, "{\"tasks\":[],\"summary\":\"x\"}", true, 10.0, 0.0, 1L)
        val task = TaskEntity("t_downgrade", "p_downgrade", "Tool Downgrade", "Test", "emp_swe", "emp_cqo", RiskLevel.LOW, "Pass", TaskStatus.InProgress, createdAt = 1L, updatedAt = 1L)
        db.projectDao().upsertProject(proj)
        db.projectDao().upsertTask(task)

        val outcome = turnLoop.executeTask(proj, task)
        assertTrue(outcome is TurnOutcome.Success)
        val updatedModel = provRepo.observeProviders().first().first().models.first()
        assertFalse(updatedModel.capabilities.toolCalling)
        assertTrue(db.storageDao().getAllAuditLogs().any { it.action == "CAPABILITY_AUTO_UPDATED" })

        // 3. Resilient web search degrades cleanly via fallback & unavailability report without hard failure
        val ddgHtml = """<div class="result"><a class="result__a" href="https://example.org/guide">Kotlin Guide</a><a class="result__snippet">Official fallback guide</a></div>"""
        val searchClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("duckduckgo")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ddgHtml.toResponseBody())
                        .build()
                } else {
                    throw IOException("Network offline")
                }
            }
            .build()
        val resilientSearch = WebSearchTool(searchClient, db, vault)
        val report = resilientSearch.searchResilient("kotlin coroutines", 3)
        assertTrue(report.providerUsed.contains("DuckDuckGo", ignoreCase = true))
        assertEquals(1, report.items.size)
        assertEquals("Kotlin Guide", report.items.first().title)

        val offlineClient = OkHttpClient.Builder()
            .addInterceptor { throw IOException("No network") }
            .build()
        val offlineSearch = WebSearchTool(offlineClient, db, vault)
        val offlineReport = offlineSearch.searchResilient("kotlin", 3)
        assertTrue(offlineReport.items.isEmpty())
        assertEquals("unavailable", offlineReport.providerUsed)
        assertTrue(offlineReport.attemptedPaths.isNotEmpty())
    }
}
