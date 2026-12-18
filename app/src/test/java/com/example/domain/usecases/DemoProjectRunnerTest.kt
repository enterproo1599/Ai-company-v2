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
import com.example.data.repositories.ProjectRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.security.KeyVault
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.engine.EmptyToolExecutor
import com.example.domain.engine.EscalationManager
import com.example.domain.models.AppLanguage
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class DemoProjectRunnerTest {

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

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        workspaceDir = File(context.cacheDir, "demo_runner_ws_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    private fun buildDemoMockClient(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            req.body?.writeTo(buf)
            val bodyStr = buf.readUtf8()

            val replyContent = when {
                bodyStr.contains("Analyze intake and output JSON") ->
                    """{"isReady":true,"questions":[],"brief":{"title":"Smart Bottle Launch Kit","objective":"Deliver competitive launch brief","scopeIn":["Market research","Executive brief"],"scopeOut":[],"deliverables":["Executive Brief"],"successCriteria":["Verified claims"],"estimatedBudgetUsd":2.0}}"""
                bodyStr.contains("Route brief and output JSON") ->
                    """{"primaryDepartments":[{"departmentId":"dept_research","departmentName":"Research & Intelligence","rationale":"Market analysis","assignedSpecialists":["Dr. Salma Nabil"]}],"supportingDepartments":[],"executiveSummary":"Proceed with research."}"""
                bodyStr.contains("Generate plan DAG JSON") ->
                    """{"summary":"Single-step launch brief","tasks":[{"id":"t_demo_1","title":"Draft Launch Brief","description":"Compile competitive brief for Executive Brief","departmentId":"dept_research","ownerId":"emp_head_research","reviewerId":"emp_pm","riskLevel":"LOW","acceptanceCriteria":"Complete Executive Brief delivered","dependsOnIds":[],"deliverableRefs":["Executive Brief"],"expectedOutputs":["Executive Brief"],"estimatedCostUsd":0.05}],"totalEstimatedCostUsd":0.05}"""
                bodyStr.contains("## Review Rules (Appendix A)") || bodyStr.contains("## Final QA Office Role") ->
                    """{"accuracy":9,"completeness":9,"usability":9,"professionalism":9,"fixes":[],"verifiedClaims":["Deliverable verified"],"unverifiedClaims":[]}"""
                else ->
                    "Smart Bottle Launch Brief completed: Urban fitness demand supports $49 positioning with eco-insulated hydration tracking."
            }

            val escaped = replyContent
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
            val jsonResp = """{"id":"c1","choices":[{"index":0,"message":{"role":"assistant","content":"$escaped"},"finish_reason":"stop"}],"usage":{"prompt_tokens":100,"completion_tokens":40}}"""
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(jsonResp.toResponseBody())
                .build()
        }
        .build()

    @Test
    fun launchDemoProject_withoutConfiguredProvider_failsClearlyWithoutMocking() = runTest {
        orgRepo.ensureSeeded()
        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, OkHttpClient(), ProviderRateLimiter())
        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val exec = FallbackLlmExecutor(provRepo)
        val intake = CeoIntakeAgent(db.organizationDao(), provRepo, resolver, exec)
        val coo = CooRoutingAgent(db.organizationDao(), provRepo, resolver, exec)
        val pmo = PmoPlanningAgent(db.organizationDao(), resolver, exec, provRepo)
        val projRepo = ProjectRepositoryImpl(db, db.projectDao(), orgRepo, intake, coo, pmo)
        val runner = DemoProjectRunner(db, orgRepo, provRepo, projRepo)

        val result = runner.launchDemoProject(AppLanguage.EN)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("Settings"))
    }

    @Test
    fun launchDemoProject_endToEnd_runsIntakeToAwaitingSignOff() = runTest {
        orgRepo.ensureSeeded()
        val client = buildDemoMockClient()
        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, ProviderRateLimiter())
        val provId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI,
            name = "OpenAI",
            baseUrl = "https://api.openai.com",
            plainApiKey = "sk-demo-test",
            enabled = true,
            initialModelId = "gpt-4o"
        ).getOrThrow()
        provRepo.saveModel(provId, "gpt-4o", ProviderCapabilities(streaming = false), 2.5, 10.0)
        provRepo.setDefaultModel(provId, "gpt-4o")
        provRepo.setUtilityModel(provId, "gpt-4o")

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val exec = FallbackLlmExecutor(provRepo)
        val fileValidator = DefaultFileValidator(context)
        val deliveryCoord = FinalDeliveryCoordinator(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = resolver,
            fallbackExecutor = exec,
            workspaceManager = workspaceManager,
            fileValidator = fileValidator,
            markdownGenerator = MarkdownGenerator(),
            docxGenerator = DocxGenerator(),
            pdfGenerator = null
        )
        val escalation = EscalationManager(db)
        val reviewEngine = RiskBasedReviewEngine(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = resolver,
            fallbackExecutor = exec,
            escalationManager = escalation,
            workspaceManager = workspaceManager,
            fileValidator = fileValidator,
            finalDeliveryCoordinator = deliveryCoord
        )
        val turnLoop = AgentTurnLoop(db, orgRepo, provRepo, resolver, exec, EmptyToolExecutor())
        val scheduler = DagScheduler(db, turnLoop, escalation, reviewEngine)
        val intake = CeoIntakeAgent(db.organizationDao(), provRepo, resolver, exec)
        val coo = CooRoutingAgent(db.organizationDao(), provRepo, resolver, exec)
        val pmo = PmoPlanningAgent(db.organizationDao(), resolver, exec, provRepo)
        val projRepo = ProjectRepositoryImpl(
            database = db,
            projectDao = db.projectDao(),
            organizationRepository = orgRepo,
            ceoIntakeAgent = intake,
            cooRoutingAgent = coo,
            pmoPlanningAgent = pmo,
            dagScheduler = scheduler,
            finalDeliveryCoordinator = deliveryCoord,
            workspaceManager = workspaceManager
        )
        val runner = DemoProjectRunner(db, orgRepo, provRepo, projRepo)

        val projectId = runner.launchDemoProject(AppLanguage.EN).getOrThrow()

        // Wait on real Dispatchers.Default clock for the launched background IO scheduler + Review + Final QA + Auto-Delivery pipeline
        var status = db.projectDao().getProject(projectId)?.status
        withContext(Dispatchers.Default) {
            repeat(100) {
                if (status == ProjectStatus.DELIVERED) return@repeat
                delay(50)
                status = db.projectDao().getProject(projectId)?.status
            }
        }

        assertEquals(ProjectStatus.DELIVERED, status)
        val files = workspaceManager.listFiles(projectId)
        assertTrue(files.any { it.path == "exec_summary.md" })
        assertTrue(files.any { it.path == "exec_summary.docx" })
        val audit = db.storageDao().getAllAuditLogs()
        assertTrue(audit.any { it.action == "DEMO_PROJECT_STARTED" })
    }
}
