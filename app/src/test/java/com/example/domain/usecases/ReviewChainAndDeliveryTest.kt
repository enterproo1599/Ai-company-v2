package com.example.domain.usecases

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.files.DefaultFileValidator
import com.example.data.files.DocxGenerator
import com.example.data.files.MarkdownGenerator
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.security.KeyVault
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.engine.EscalationManager
import com.example.domain.engine.ReviewLevel
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.MessageScope
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.ReviewTier
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class ReviewChainAndDeliveryTest {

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

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        workspaceDir = File(context.filesDir, "test_review_ws_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
        fileValidator = DefaultFileValidator(context)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    private suspend fun seedProvider(client: OkHttpClient): ProviderRepositoryImpl {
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
            plainApiKey = "sk-test",
            enabled = true,
            initialModelId = "gpt-4o"
        ).getOrThrow()
        provRepo.saveModel(
            providerId = provId,
            modelId = "gpt-4o",
            capabilities = ProviderCapabilities(
                streaming = false,
                toolCalling = false,
                contextWindow = 32_000
            ),
            inputPricePer1M = 2.5,
            outputPricePer1M = 10.0
        )
        return provRepo
    }

    private fun openAiOk(chainRequest: okhttp3.Request, content: String): Response {
        val escaped = content
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
        val body = """{"choices":[{"message":{"role":"assistant","content":"$escaped"}}],"usage":{"prompt_tokens":80,"completion_tokens":40}}"""
        return Response.Builder()
            .request(chainRequest)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody())
            .build()
    }

    @Test
    fun reviewScoreCalculator_enforcesDeterministicVerdict_rules() {
        val boundaryPass = ReviewScoreCalculator.validateAndCompute(
            ReviewResponseDto(accuracy = 10, completeness = 8, usability = 8, professionalism = 6)
        ).getOrThrow()
        assertEquals(8.0, boundaryPass.average, 0.001)
        assertTrue(boundaryPass.passed)
        assertEquals("PASS", boundaryPass.verdict)

        val minBelowSixFails = ReviewScoreCalculator.validateAndCompute(
            ReviewResponseDto(accuracy = 10, completeness = 9, usability = 9, professionalism = 5)
        ).getOrThrow()
        assertEquals(8.25, minBelowSixFails.average, 0.001)
        assertFalse(minBelowSixFails.passed)
        assertEquals("REWORK", minBelowSixFails.verdict)

        val avgBelowEightFails = ReviewScoreCalculator.validateAndCompute(
            ReviewResponseDto(accuracy = 8, completeness = 8, usability = 8, professionalism = 7)
        ).getOrThrow()
        assertEquals(7.75, avgBelowEightFails.average, 0.001)
        assertFalse(avgBelowEightFails.passed)
        assertEquals("REWORK", avgBelowEightFails.verdict)

        val invalidScore = ReviewScoreCalculator.validateAndCompute(
            ReviewResponseDto(accuracy = 0, completeness = 8, usability = 8, professionalism = 8)
        )
        assertTrue(invalidScore.isFailure)
    }

    @Test
    fun riskBasedReviewEngine_flawedTaskRework_andTwiceFailingEscalatesToChairman() = runTest {
        val capturedBodies = mutableListOf<String>()
        val callCounter = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqJson = buf.readUtf8()
                capturedBodies.add(reqJson)
                val stepCall = callCounter.incrementAndGet()

                val content = when {
                    reqJson.contains("## Review Rules (Appendix A)") -> {
                        // Peer passes (9/9/9/9), Head fails both times (6/7/6/7 = 6.5 -> REWORK)
                        if (reqJson.contains("Tier: PEER")) {
                            """{"accuracy":9,"completeness":9,"usability":9,"professionalism":9,"fixes":[],"verifiedClaims":["Format OK"],"unverifiedClaims":[]}"""
                        } else {
                            """{"accuracy":6,"completeness":7,"usability":6,"professionalism":7,"fixes":[{"issue":"Missing benchmark citations","requiredChange":"Cite exact source numbers"}],"verifiedClaims":[],"unverifiedClaims":["Market size figure"]}"""
                        }
                    }
                    else -> {
                        // Task worker execution
                        "Summary: Draft analysis attempt #$stepCall"
                    }
                }
                openAiOk(req, content)
            }
            .build()

        val provRepo = seedProvider(client)
        db.storageDao().putSetting(SettingEntity(ReviewLevel.KEY_REVIEW_LEVEL, ReviewLevel.STRICT.name))
        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_rework",
                title = "Rework Test Project",
                request = "Analyze market",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = "{\"tasks\":[],\"totalEstimatedCostUsd\":0.10,\"summary\":\"Test\"}",
                planLocked = true,
                budgetCapUsd = 5.0,
                spentUsd = 0.0,
                createdAt = 100L
            )
        )
        db.projectDao().upsertTask(
            TaskEntity(
                id = "t_med",
                projectId = "proj_rework",
                title = "Market Analysis",
                description = "Research market size",
                ownerId = "emp_head_research",
                reviewerId = "emp_coo",
                riskLevel = RiskLevel.MEDIUM,
                acceptanceCriteria = "Verified market numbers",
                status = TaskStatus.Backlog,
                createdAt = 1L,
                updatedAt = 1L
            )
        )

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val executor = FallbackLlmExecutor(provRepo)
        val escalation = EscalationManager(db)
        val coordinator = FinalDeliveryCoordinator(
            db, orgRepo, provRepo, resolver, executor,
            workspaceManager, fileValidator, MarkdownGenerator(), DocxGenerator()
        )
        val reviewEngine = RiskBasedReviewEngine(
            db, orgRepo, provRepo, resolver, executor, escalation,
            workspaceManager, fileValidator, coordinator
        )
        val turnLoop = AgentTurnLoop(db, orgRepo, provRepo, resolver, executor)
        val scheduler = DagScheduler(db, turnLoop, escalation, reviewEngine, Dispatchers.IO)

        val summary = scheduler.runProjectUntilSettled("proj_rework")
        assertEquals(0, summary.doneCount)
        assertEquals(1, summary.blockedCount)

        val finalTask = db.projectDao().getTask("t_med")!!
        assertEquals(TaskStatus.Blocked, finalTask.status)
        assertEquals(2, finalTask.reworkCount)
        assertTrue(finalTask.blockedReason!!.contains("Missing benchmark citations"))

        // Second execution attempt must have received the rework feedback prompt
        assertTrue(capturedBodies.any { it.contains("REWORK REQUIRED") && it.contains("Missing benchmark citations") })

        // Escalation approval and OPS message exist for Chairman
        val approvals = db.projectDao().getApprovalsForProject("proj_rework")
        assertTrue(approvals.any { it.kind == ApprovalKind.ESCALATION && it.status == ApprovalStatus.PENDING })
        val opsMsgs = db.collaborationDao().observeMessages(MessageScope.OPS, "proj_rework").first()
        assertTrue(opsMsgs.any { it.content.contains("BLOCKED") })
    }

    @Test
    fun riskBasedReviewEngine_invalidJsonRetriesOnce_thenPassesAndSavesMemories() = runTest {
        val reviewAttempt = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqJson = buf.readUtf8()
                val content = if (reqJson.contains("## Review Rules (Appendix A)") || reqJson.contains("## Final QA Office Role")) {
                    if (reviewAttempt.incrementAndGet() == 1) {
                        "NOT VALID JSON AT ALL"
                    } else {
                        """{"accuracy":9,"completeness":9,"usability":8,"professionalism":9,"fixes":[],"verifiedClaims":["Verified CSV output"],"unverifiedClaims":[]}"""
                    }
                } else {
                    "Summary: Completed low risk task cleanly."
                }
                openAiOk(req, content)
            }
            .build()

        val provRepo = seedProvider(client)
        db.storageDao().putSetting(SettingEntity(ReviewLevel.KEY_REVIEW_LEVEL, ReviewLevel.STRICT.name))
        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_retry",
                title = "Retry JSON Project",
                request = "Short task",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = null,
                planLocked = true,
                budgetCapUsd = 5.0,
                spentUsd = 0.0,
                createdAt = 100L
            )
        )
        db.projectDao().upsertTask(
            TaskEntity(
                id = "t_low",
                projectId = "proj_retry",
                title = "Draft Brief",
                description = "Summarize notes",
                ownerId = "emp_swe",
                reviewerId = "emp_coo",
                riskLevel = RiskLevel.LOW,
                acceptanceCriteria = "Clear summary",
                status = TaskStatus.InReview,
                resultJson = """{"summary":"Done","rawOutput":"Summary: Done","modelUsed":"gpt-4o","usedFallback":false,"stepsTaken":1,"totalInTokens":10,"totalOutTokens":10,"totalCostUsd":0.0}""",
                createdAt = 1L,
                updatedAt = 1L
            )
        )

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val executor = FallbackLlmExecutor(provRepo)
        val escalation = EscalationManager(db)
        val coordinator = FinalDeliveryCoordinator(
            db, orgRepo, provRepo, resolver, executor,
            workspaceManager, fileValidator, MarkdownGenerator(), DocxGenerator()
        )
        val reviewEngine = RiskBasedReviewEngine(
            db, orgRepo, provRepo, resolver, executor, escalation,
            workspaceManager, fileValidator, coordinator
        )

        reviewEngine.onTaskEnteredReview("proj_retry", "t_low")

        assertEquals(3, reviewAttempt.get()) // 2 attempts for LOW HEAD review + 1 for Final QA review
        val doneTask = db.projectDao().getTask("t_low")!!
        assertEquals(TaskStatus.Done, doneTask.status)

        val memories = db.organizationDao().getRecentMemories("emp_swe", 5)
        assertTrue(memories.isNotEmpty())
        assertTrue(memories.size <= 3)
    }

    @Test
    fun endToEnd_highRiskReview_finalQa_execSummaryGeneration_andSignOffDelivery() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqJson = buf.readUtf8()
                val content = when {
                    reqJson.contains("## Review Rules (Appendix A)") || reqJson.contains("## Final QA Office Role") -> {
                        """{"accuracy":9,"completeness":9,"usability":9,"professionalism":10,"fixes":[],"verifiedClaims":["Tool outputs and workspace file checked"],"unverifiedClaims":[]}"""
                    }
                    else -> {
                        "Summary: Completed technical architecture deliverable."
                    }
                }
                openAiOk(req, content)
            }
            .build()

        val provRepo = seedProvider(client)
        db.storageDao().putSetting(
            com.example.data.room.entity.SettingEntity(
                com.example.domain.models.CompanyLimitsConfig.KEY_REQUIRE_FINAL_SIGNOFF,
                "true"
            )
        )
        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_deliv",
                title = "Delivery Architecture",
                request = "Build resilient architecture specification",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = """{"title":"Delivery Architecture","objective":"Produce verified spec","deliverables":["architecture.docx"],"outOfScope":[],"successCriteria":["QA Pass"],"constraints":[],"risks":[],"clarifyingQuestions":[],"estimatedBudgetUsd":5.0}""",
                planJson = "{\"tasks\":[],\"totalEstimatedCostUsd\":0.50,\"summary\":\"Plan\"}",
                planLocked = true,
                budgetCapUsd = 5.0,
                spentUsd = 0.0,
                createdAt = 100L
            )
        )
        db.projectDao().upsertTask(
            TaskEntity(
                id = "t_high",
                projectId = "proj_deliv",
                title = "High-Risk Architecture Spec",
                description = "Produce verified deliverable",
                ownerId = "emp_swe",
                reviewerId = "emp_coo",
                riskLevel = RiskLevel.HIGH,
                acceptanceCriteria = "Passes Peer, Head, QA reviews",
                status = TaskStatus.Backlog,
                createdAt = 1L,
                updatedAt = 1L
            )
        )
        // Seed a valid workspace deliverable from the task
        val docxBytes = DocxGenerator().generate(
            title = "Architecture",
            sections = listOf(com.example.data.files.DocxSection("Overview", "Section 1\nSection 2"))
        )
        workspaceManager.writeFile(
            projectId = "proj_deliv",
            taskId = "t_high",
            relativePath = "architecture.docx",
            mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            bytes = docxBytes,
            createdBy = "emp_swe"
        ).getOrThrow()

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val executor = FallbackLlmExecutor(provRepo)
        val escalation = EscalationManager(db)
        val coordinator = FinalDeliveryCoordinator(
            db, orgRepo, provRepo, resolver, executor,
            workspaceManager, fileValidator, MarkdownGenerator(), DocxGenerator()
        )
        val reviewEngine = RiskBasedReviewEngine(
            db, orgRepo, provRepo, resolver, executor, escalation,
            workspaceManager, fileValidator, coordinator
        )
        val turnLoop = AgentTurnLoop(db, orgRepo, provRepo, resolver, executor)
        val scheduler = DagScheduler(db, turnLoop, escalation, reviewEngine, Dispatchers.IO)

        val summary = scheduler.runProjectUntilSettled("proj_deliv")
        assertEquals(1, summary.doneCount)
        assertEquals(ProjectStatus.AWAITING_SIGNOFF, summary.finalProjectStatus)

        // HIGH risk ran PEER, HEAD, QA + FINAL QA = 4 review records
        val reviews = db.collaborationDao().getReviewsForProject("proj_deliv")
        val tiers = reviews.map { it.tier }.toSet()
        assertTrue(ReviewTier.PEER in tiers)
        assertTrue(ReviewTier.HEAD in tiers)
        assertTrue(ReviewTier.QA in tiers)
        assertTrue(ReviewTier.FINAL in tiers)
        assertTrue(reviews.all { it.verdict == "PASS" && it.average >= 8.0 })

        // Executive summary deliverables generated and validated
        val files = workspaceManager.listFiles("proj_deliv")
        assertTrue(files.any { it.path == "exec_summary.md" })
        assertTrue(files.any { it.path == "exec_summary.docx" })
        assertTrue(files.any { it.path == "architecture.docx" })

        val signOffApproval = db.projectDao().getApprovalsForProject("proj_deliv")
            .firstOrNull { it.kind == ApprovalKind.SIGN_OFF }
        assertNotNull(signOffApproval)
        assertEquals(ApprovalStatus.PENDING, signOffApproval?.status)

        // Chairman signs off -> DELIVERED
        coordinator.decideSignOff("proj_deliv", approve = true, note = "Ship it").getOrThrow()
        val deliveredProj = db.projectDao().getProject("proj_deliv")!!
        assertEquals(ProjectStatus.DELIVERED, deliveredProj.status)
    }
}
