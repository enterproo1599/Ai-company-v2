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
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.security.KeyVault
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.engine.EmptyToolExecutor
import com.example.domain.engine.EscalationManager
import com.example.domain.models.AskQuestionsMode
import com.example.domain.models.AutonomyLevel
import com.example.domain.models.CompanyLimitsConfig
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Phase3AutonomousPipelineTest {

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
        workspaceDir = File(context.cacheDir, "phase3_ws_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
        fileValidator = DefaultFileValidator(context)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    private fun openAiOk(req: okhttp3.Request, content: String, inTok: Int = 100, outTok: Int = 50): Response {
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

    private suspend fun buildRepo(
        client: OkHttpClient,
        priceIn: Double = 2.0,
        priceOut: Double = 8.0,
        modelId: String = "gpt-4o"
    ): Triple<ProjectRepositoryImpl, ProviderRepositoryImpl, DagScheduler> {
        orgRepo.ensureSeeded()
        val cb = ProviderCircuitBreaker()
        val rl = ProviderRateLimiter()
        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, rl)
        val provId = provRepo.saveProvider(null, ProviderType.OPENAI, "OpenAI", "https://api.openai.com", "sk-1", true, modelId).getOrThrow()
        provRepo.saveModel(provId, modelId, ProviderCapabilities(streaming = false), priceIn, priceOut)
        provRepo.setDefaultModel(provId, modelId)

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
        val scheduler = DagScheduler(
            database = db,
            agentTurnLoop = turnLoop,
            escalationManager = escalation,
            taskReviewHook = reviewEngine,
            ioDispatcher = Dispatchers.IO,
            providerRouter = router,
            workspaceManager = workspaceManager,
            finalDeliveryCoordinator = delivery
        )
        val repo = ProjectRepositoryImpl(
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
        return Triple(repo, provRepo, scheduler)
    }

    @Test
    fun planThresholdGate_pausesCostlyPlans_andApproveAndLockPlanStartsExecutionToDelivered() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val content = when {
                    body.contains("Analyze intake and output JSON") ->
                        """{"isReady":true,"brief":{"title":"Costly Strategy","objective":"Deliver full launch strategy","scopeIn":["Strategy"],"scopeOut":[],"deliverables":["Strategy memo"],"successCriteria":["Complete"],"estimatedBudgetUsd":8.0},"questions":[],"externalBlockers":[]}"""
                    body.contains("Route brief and output JSON") ->
                        """{"primaryDepartments":[{"departmentId":"dept_research","departmentName":"Research & Intelligence","rationale":"Research scope","assignedSpecialists":["Dr. Salma Nabil"]}],"supportingDepartments":[],"executiveSummary":"Route to Research."}"""
                    body.contains("Generate plan DAG JSON") ->
                        """{"summary":"Plan above auto-approve threshold","tasks":[{"id":"t_thresh_1","title":"Draft Strategy","description":"Draft complete Strategy memo","departmentId":"dept_research","ownerId":"emp_head_research","reviewerId":"emp_cqo","riskLevel":"LOW","acceptanceCriteria":"Draft Strategy memo","dependsOnIds":[],"deliverableRefs":["Strategy memo"],"expectedOutputs":["Strategy memo"],"estimatedCostUsd":6.50}],"totalEstimatedCostUsd":6.50}"""
                    body.contains("## Review Rules (Appendix A)") || body.contains("## Final QA Office Role") ->
                        """{"accuracy":9,"completeness":8,"usability":8,"professionalism":8,"fixes":[],"verifiedClaims":["Verified strategy memo"],"unverifiedClaims":[]}"""
                    else -> "Strategy memo completed with verified executive bullets."
                }
                openAiOk(req, content)
            }
            .build()

        // Set auto-approve threshold to $3.00; plan estimates $6.50 -> must pause at AWAITING_APPROVAL
        db.storageDao().putSetting(SettingEntity(CompanyLimitsConfig.KEY_PLAN_AUTO_APPROVE_THRESHOLD_USD, "3.00"))
        val (projRepo, _, _) = buildRepo(client)

        val projectId = projRepo.submitProjectAndRunAutonomously("Prepare quarterly market strategy", "en").getOrThrow()
        val awaiting = db.projectDao().getProject(projectId)!!
        assertEquals(ProjectStatus.AWAITING_APPROVAL, awaiting.status)
        assertFalse(awaiting.planLocked)

        // Approving & locking the plan must immediately start execution and reach DELIVERED without extra taps!
        projRepo.approveAndLockPlan(projectId, "Proceed with higher cost").getOrThrow()
        var status = db.projectDao().getProject(projectId)?.status
        withContext(Dispatchers.Default) {
            repeat(120) {
                if (status == ProjectStatus.DELIVERED) return@repeat
                delay(40)
                status = db.projectDao().getProject(projectId)?.status
            }
        }
        assertEquals(ProjectStatus.DELIVERED, status)
    }

    @Test
    fun askQuestionsNever_skipsClarifyingOnRoutineQuestions_evenInCreateProject() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val content = if (buf.readUtf8().contains("Analyze intake and output JSON")) {
                    """{"isReady":false,"brief":null,"questions":[{"questionNumber":1,"question":"What tone do you prefer?","rationale":"Style"}],"externalBlockers":[]}"""
                } else {
                    "{}"
                }
                openAiOk(req, content)
            }
            .build()

        db.storageDao().putSetting(SettingEntity(CompanyLimitsConfig.KEY_ASK_QUESTIONS_MODE, AskQuestionsMode.NEVER.name))
        val (projRepo, _, _) = buildRepo(client)

        val projId = projRepo.createProject("Write a product launch post", "en").getOrThrow()
        val proj = db.projectDao().getProject(projId)!!
        assertEquals(ProjectStatus.ROUTING, proj.status)
        assertTrue(projRepo.getPendingClarifications(projId).isEmpty())
    }

    @Test
    fun watchdogTimeout_recoversHungWorker_failsWithReportAndFile_andUnblockResumes() = runTest {
        var shouldHang = true
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                if (shouldHang && body.contains("Hung Worker Task")) {
                    Thread.sleep(600)
                }
                val content = when {
                    body.contains("## Review Rules (Appendix A)") || body.contains("## Final QA Office Role") ->
                        """{"accuracy":9,"completeness":9,"usability":8,"professionalism":8,"fixes":[],"verifiedClaims":["Recovered cleanly"],"unverifiedClaims":[]}"""
                    else -> "Recovered task deliverable output."
                }
                openAiOk(req, content)
            }
            .build()

        // Configure very short watchdog timeout for deterministic unit test
        db.storageDao().putSetting(SettingEntity(CompanyLimitsConfig.KEY_WATCHDOG_TIMEOUT_MS, "90"))
        // Keep retries fast & disallow extra sub-splits from extending infinitely
        val (projRepo, _, scheduler) = buildRepo(client)

        val projectId = "proj_watchdog"
        db.projectDao().upsertProject(
            ProjectEntity(
                id = projectId,
                title = "Watchdog Project",
                request = "Test watchdog recovery",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = "{\"tasks\":[],\"totalEstimatedCostUsd\":0.10,\"summary\":\"Test\"}",
                planLocked = true,
                budgetCapUsd = 10.0,
                spentUsd = 0.0,
                createdAt = System.currentTimeMillis()
            )
        )
        db.projectDao().upsertTask(
            TaskEntity(
                id = "t_wd_1",
                projectId = projectId,
                title = "Hung Worker Task",
                description = "Hung Worker Task execution",
                ownerId = "emp_swe",
                reviewerId = "emp_cqo",
                riskLevel = RiskLevel.LOW,
                acceptanceCriteria = "Completed",
                status = TaskStatus.Backlog,
                createdAt = 1L,
                updatedAt = 1L
            )
        )

        val summary = scheduler.runProjectUntilSettled(projectId)
        assertEquals(ProjectStatus.FAILED_WITH_REPORT, summary.finalProjectStatus)
        val logs = db.storageDao().getAllAuditLogs()
        assertTrue(logs.any { it.action == "WATCHDOG_TIMEOUT" })
        assertTrue(logs.any { it.action == "PROJECT_FAILED_WITH_REPORT" })
        val reportRes = workspaceManager.readFileText(projectId, "FAILURE_REPORT.md")
        assertTrue(reportRes.isSuccess)
        assertTrue(reportRes.getOrThrow().contains("Execution Failure Report"))

        // Now fix worker and raise watchdog timeout -> unblockTask must transition FAILED_WITH_REPORT -> EXECUTING -> DELIVERED!
        shouldHang = false
        db.storageDao().putSetting(SettingEntity(CompanyLimitsConfig.KEY_WATCHDOG_TIMEOUT_MS, "15000"))
        val blockedTaskId = db.projectDao().getTasksForProject(projectId)
            .first { it.status == TaskStatus.Blocked }.id
        projRepo.unblockTask(projectId, blockedTaskId, "Fixed upstream hang").getOrThrow()

        var status = db.projectDao().getProject(projectId)?.status
        withContext(Dispatchers.Default) {
            repeat(120) {
                if (status == ProjectStatus.DELIVERED) return@repeat
                delay(40)
                status = db.projectDao().getProject(projectId)?.status
            }
        }
        assertEquals(ProjectStatus.DELIVERED, status)
    }

    @Test
    fun unknownCloudModel_neverCountsZeroCost_whenTokensAreConsumed() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                val content = when {
                    body.contains("## Review Rules (Appendix A)") || body.contains("## Final QA Office Role") ->
                        """{"accuracy":8,"completeness":8,"usability":8,"professionalism":8,"fixes":[],"verifiedClaims":["Done"],"unverifiedClaims":[]}"""
                    else -> "Task complete."
                }
                openAiOk(req, content, inTok = 1_000, outTok = 500)
            }
            .build()

        val ( _, _, scheduler) = buildRepo(client, priceIn = 0.0, priceOut = 0.0, modelId = "custom-mystery-model-v9")
        // Bypass saveModel auto-pricing check in repository test or verify saveModel auto-populated pricing AND turnLoop enforces non-zero cost
        val projId = "proj_pricing"
        db.projectDao().upsertProject(
            ProjectEntity(
                id = projId,
                title = "Pricing Safety",
                request = "Test pricing",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = "{\"tasks\":[],\"totalEstimatedCostUsd\":0.10,\"summary\":\"Test\"}",
                planLocked = true,
                budgetCapUsd = 10.0,
                spentUsd = 0.0,
                createdAt = System.currentTimeMillis()
            )
        )
        db.projectDao().upsertTask(
            TaskEntity(
                id = "t_price_1",
                projectId = projId,
                title = "Cost Check",
                description = "Check cost",
                ownerId = "emp_swe",
                reviewerId = "emp_cqo",
                riskLevel = RiskLevel.LOW,
                acceptanceCriteria = "Done",
                status = TaskStatus.Backlog,
                createdAt = 1L,
                updatedAt = 1L
            )
        )
        val summary = scheduler.runProjectUntilSettled(projId)
        assertEquals(ProjectStatus.DELIVERED, summary.finalProjectStatus)
        val updatedProj = db.projectDao().getProject(projId)!!
        assertTrue("Unknown cloud model must never track $0 cost", updatedProj.spentUsd > 0.0)
    }
}
