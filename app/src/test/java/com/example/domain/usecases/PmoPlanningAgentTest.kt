package com.example.domain.usecases

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProjectRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.KeyVault
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class PmoPlanningAgentTest {

    private class InMemoryVault : KeyVault {
        private val map = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••" }
    }

    private lateinit var db: AppDatabase
    private lateinit var vault: InMemoryVault
    private lateinit var orgRepo: OrganizationRepositoryImpl
    private lateinit var provRepo: ProviderRepositoryImpl
    private lateinit var projectRepo: ProjectRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun testEmployee(id: String, status: EmployeeStatus) = EmployeeEntity(
        id = id,
        departmentId = "dept_eng",
        managerId = null,
        name = id,
        nameAr = id,
        avatarSeed = id,
        title = "Role",
        titleAr = "دور",
        bio = "Bio",
        experienceYears = 5,
        expertiseJson = "[]",
        personality = "Analytical",
        commStyle = "Direct",
        authority = "Normal",
        allowedToolsJson = "[]",
        providerId = null,
        modelId = null,
        fallbackProviderId = null,
        fallbackModelId = null,
        temperature = 0.2,
        rolePrompt = "Role prompt",
        status = status
    )

    @Test
    fun planValidator_enforcesAllAppendixARules_andWarnsOnBudgetOverrunWithoutTrimming() {
        val employees = listOf(
            testEmployee("emp_swe", EmployeeStatus.ACTIVE),
            testEmployee("emp_cqo", EmployeeStatus.ACTIVE),
            testEmployee("emp_dormant", EmployeeStatus.DORMANT)
        )
        val brief = ProjectBrief(
            title = "Market Analysis",
            objective = "Analyze market",
            deliverables = listOf("CSV Dataset", "Executive PDF"),
            estimatedBudgetUsd = 1.00
        )

        val invalidPlan = ProjectPlanDto(
            tasks = listOf(
                PlannedTaskDto(
                    id = "t1",
                    title = "Build CSV Dataset",
                    description = "Parse CSV rows",
                    ownerId = "emp_swe",
                    reviewerId = "emp_swe", // violation: self-review
                    riskLevel = RiskLevel.LOW,
                    acceptanceCriteria = "", // violation: blank acceptance criteria
                    dependsOnIds = listOf("t2", "missing_task"), // violation: cycle + unknown dep
                    estimatedCostUsd = 0.80
                ),
                PlannedTaskDto(
                    id = "t2",
                    title = "Cleanup",
                    description = "Cleanup",
                    ownerId = "emp_dormant", // violation: dormant employee
                    reviewerId = "emp_cqo",
                    riskLevel = RiskLevel.MEDIUM,
                    acceptanceCriteria = "Done",
                    dependsOnIds = listOf("t1"), // cycle: t1 -> t2 -> t1
                    estimatedCostUsd = 0.70 // total 1.50 > 1.00 cap
                )
            ),
            totalEstimatedCostUsd = 1.50,
            summary = "Broken draft"
        )

        val res = PlanValidator.validate(invalidPlan, brief, employees, budgetCapUsd = 1.00)
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.contains("cycle", ignoreCase = true) })
        assertTrue(res.errors.any { it.contains("unknown task 'missing_task'") })
        assertTrue(res.errors.any { it.contains("reviewerId must differ from ownerId") })
        assertTrue(res.errors.any { it.contains("non-active ownerId 'emp_dormant'") })
        assertTrue(res.errors.any { it.contains("acceptance criterion") })
        assertTrue(res.errors.any { it.contains("Executive PDF") })
        assertTrue(res.warnings.any { it.contains("exceeds budget cap") })
        assertEquals(1.50, res.normalizedTotalCostUsd, 0.001) // NOT trimmed!
    }

    @Test
    fun pmoPlanningAgent_runsOneAutoRepairPass_andFailsCleanlyIfStillInvalid() = runTest {
        val planCallCount = AtomicInteger(0)
        val failBothPasses = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()

                val content = when {
                    body.contains("isReady") ->
                        """{"isReady":true,"brief":{"title":"Quarterly Metrics","objective":"Analyze data","scopeIn":["CSV"],"scopeOut":[],"deliverables":["CSV Dataset","Executive Summary"],"successCriteria":["Accurate"],"estimatedBudgetUsd":2.00},"questions":[]}"""
                    body.contains("Available Departments") ->
                        """{"primaryDepartments":[{"departmentId":"dept_eng","departmentName":"Engineering","rationale":"Build","assignedSpecialists":["emp_swe"]}],"supportingDepartments":[],"executiveSummary":"Route to Eng."}"""
                    else -> {
                        if (failBothPasses.get() == 1) {
                            // Always return cyclic self-reviewing broken plan
                            """{"tasks":[{"id":"t1","title":"CSV Dataset & Executive Summary","description":"Parse CSV and write Executive Summary","ownerId":"emp_swe","reviewerId":"emp_swe","riskLevel":"LOW","acceptanceCriteria":"Valid","dependsOnIds":["t1"],"estimatedTokens":400,"estimatedCostUsd":0.02}],"totalEstimatedCostUsd":0.02,"summary":"Broken"}"""
                        } else {
                            val attempt = planCallCount.incrementAndGet()
                            if (attempt == 1) {
                                // Pass 1: cycle + self-review -> triggers 1 auto-repair pass
                                """{"tasks":[{"id":"t1","title":"CSV Dataset","description":"Parse CSV","ownerId":"emp_swe","reviewerId":"emp_swe","riskLevel":"LOW","acceptanceCriteria":"Valid","dependsOnIds":["t2"],"estimatedTokens":400,"estimatedCostUsd":0.02},{"id":"t2","title":"Executive Summary","description":"Summarize","ownerId":"emp_head_research","reviewerId":"emp_cqo","riskLevel":"LOW","acceptanceCriteria":"Clear","dependsOnIds":["t1"],"estimatedTokens":400,"estimatedCostUsd":0.02}],"totalEstimatedCostUsd":0.04,"summary":"Cyclic draft"}"""
                            } else {
                                // Pass 2 (auto-repair): clean acyclic DAG covering both deliverables
                                """{"tasks":[{"id":"t1","title":"CSV Dataset","description":"Parse CSV","ownerId":"emp_swe","reviewerId":"emp_cqo","riskLevel":"LOW","acceptanceCriteria":"Valid CSV","dependsOnIds":[],"deliverableRefs":["CSV Dataset"],"estimatedTokens":400,"estimatedCostUsd":0.02},{"id":"t2","title":"Executive Summary","description":"Summarize metrics","ownerId":"emp_head_research","reviewerId":"emp_cqo","riskLevel":"MEDIUM","acceptanceCriteria":"Matches numbers","dependsOnIds":["t1"],"deliverableRefs":["Executive Summary"],"estimatedTokens":600,"estimatedCostUsd":0.03}],"totalEstimatedCostUsd":0.05,"summary":"Repaired DAG"}"""
                            }
                        }
                    }
                }
                val envelope = """{"choices":[{"message":{"role":"assistant","content":${kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer<String>(), content)}}}]}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(envelope.toResponseBody())
                    .build()
            }
            .build()

        provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = client,
            rateLimiter = ProviderRateLimiter()
        )
        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val executor = FallbackLlmExecutor(provRepo)
        val intakeAgent = CeoIntakeAgent(db.organizationDao(), provRepo, resolver, executor)
        val routingAgent = CooRoutingAgent(db.organizationDao(), provRepo, resolver, executor)
        val planningAgent = PmoPlanningAgent(db.organizationDao(), resolver, executor, provRepo)

        projectRepo = ProjectRepositoryImpl(
            database = db,
            projectDao = db.projectDao(),
            organizationRepository = orgRepo,
            ceoIntakeAgent = intakeAgent,
            cooRoutingAgent = routingAgent,
            pmoPlanningAgent = planningAgent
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
            capabilities = ProviderCapabilities(streaming = false),
            inputPricePer1M = 2.50,
            outputPricePer1M = 10.00
        )

        val projId = projectRepo.createProject("Quarterly metrics analysis", "en").getOrThrow()
        projectRepo.executeCooRouting(projId).getOrThrow()

        // Exercise pre-lock plan edit/reorder/reject explicitly with auto-approve off
        projectRepo.setAutoApprovePlans(false)
        // Should pass after exactly 1 auto-repair pass (2 LLM calls total)
        val plan = projectRepo.generatePlan(projId).getOrThrow()
        assertEquals(2, planCallCount.get())
        assertEquals(2, plan.tasks.size)
        assertEquals(0.05, plan.totalEstimatedCostUsd, 0.001)

        // Pre-lock edit, reassign, reorder
        projectRepo.updateTaskBeforeLock(
            projectId = projId,
            taskId = "t1",
            title = "CSV Dataset v2",
            description = "Parse & clean CSV",
            ownerId = "emp_swe",
            reviewerId = "emp_head_research",
            riskLevel = RiskLevel.HIGH,
            acceptanceCriteria = "Zero malformed rows"
        ).getOrThrow()
        projectRepo.reorderTaskBeforeLock(projId, "t2", moveUp = true).getOrThrow()
        val reorderedTasks = projectRepo.observeTasks(projId).first()
        assertEquals(listOf("t2", "t1"), reorderedTasks.map { it.id })
        assertEquals("CSV Dataset v2", reorderedTasks[1].title)

        // Reject plan -> clears tasks and records REJECTED approval
        projectRepo.rejectPlan(projId, "Need sharper metrics").getOrThrow()
        assertEquals(ProjectStatus.PLANNING, projectRepo.getProject(projId)!!.status)
        assertTrue(projectRepo.observeTasks(projId).first().isEmpty())

        // Regenerate with Auto-Approve enabled -> locks immediately
        planCallCount.set(0)
        projectRepo.setAutoApprovePlans(true)
        projectRepo.generatePlan(projId).getOrThrow()
        val lockedProj = projectRepo.getProject(projId)!!
        assertTrue(lockedProj.planLocked)
        assertEquals(ProjectStatus.EXECUTING, lockedProj.status)

        // Pre-lock edit must be rejected after lock
        val editAfterLock = projectRepo.updateTaskBeforeLock(
            projectId = projId,
            taskId = "t1",
            title = "Illegal edit",
            description = "Desc",
            ownerId = "emp_swe",
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Done"
        )
        assertTrue(editAfterLock.isFailure)

        // Submit Change Request after lock & Approve adding a new Backlog task
        val crId = projectRepo.submitChangeRequest(
            projectId = projId,
            description = "Add KPI chart export",
            impactSummary = "Adds 1 chart task (+$0.04)",
            addedTasks = listOf(
                PlannedTaskDto(
                    id = "t3",
                    title = "KPI Chart PNG",
                    description = "Render chart",
                    ownerId = "emp_creative_video",
                    reviewerId = "emp_cqo",
                    riskLevel = RiskLevel.LOW,
                    acceptanceCriteria = "PNG opens",
                    dependsOnIds = listOf("t2"),
                    estimatedCostUsd = 0.04
                )
            )
        ).getOrThrow()
        projectRepo.decideChangeRequest(crId, approve = true, note = "Approved scope add").getOrThrow()

        // Ensure existing tasks t1/t2 were NOT cascade-wiped and t3 is now in Backlog!
        val finalTasks = projectRepo.observeTasks(projId).first()
        assertEquals(3, finalTasks.size)
        assertTrue(finalTasks.all { it.status == TaskStatus.Backlog })
        val crs = projectRepo.observeChangeRequests(projId).first()
        assertEquals(ApprovalStatus.APPROVED, crs.first().status)

        // Verify repair failure after 1 retry throws PlanValidationException cleanly
        failBothPasses.set(1)
        val failResult = planningAgent.generatePlan(
            brief = ProjectBrief(title = "Broken", objective = "Broken", deliverables = listOf("X")),
            companyHandbook = "Handbook"
        )
        assertTrue(failResult.isFailure)
        assertTrue(failResult.exceptionOrNull() is PlanValidationException)
        assertNotNull(projectRepo.observeApprovals(projId).first().firstOrNull())
    }
}
