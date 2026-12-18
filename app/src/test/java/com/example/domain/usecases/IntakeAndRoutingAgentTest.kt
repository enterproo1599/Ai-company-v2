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
import com.example.data.security.KeyVault
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class IntakeAndRoutingAgentTest {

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

    @Test
    fun ceoIntakeAgent_andCooRoutingAgent_processProjectAndClarificationsSuccessfully() = runTest {
        val intakeCalls = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val bodyText = buf.readUtf8()

                val finalResp = if (bodyText.contains("isReady")) {
                    val callNum = intakeCalls.incrementAndGet()
                    if (callNum == 1) {
                        """{"choices":[{"message":{"role":"assistant","content":"{\"isReady\":false,\"brief\":null,\"questions\":[{\"questionNumber\":1,\"question\":\"Which quarter range?\",\"rationale\":\"Scope clarity\"}]}"}}]}"""
                    } else {
                        """{"choices":[{"message":{"role":"assistant","content":"{\"isReady\":true,\"brief\":{\"title\":\"AI Analytics Portal\",\"objective\":\"Build verified analytics portal\",\"scopeIn\":[\"Data pipeline\"],\"scopeOut\":[\"Legacy DB\"],\"deliverables\":[\"CSV parser\",\"Markdown report\"],\"successCriteria\":[\"100% verified facts\"],\"estimatedBudgetUsd\":1.50},\"questions\":[]}"}}]}"""
                    }
                } else {
                    """{"choices":[{"message":{"role":"assistant","content":"{\"primaryDepartments\":[{\"departmentId\":\"dept_research\",\"departmentName\":\"Research & Intelligence\",\"rationale\":\"Market analysis\",\"assignedSpecialists\":[\"Dr. Salma Nabil\"]}],\"supportingDepartments\":[],\"executiveSummary\":\"Proceed with research.\"}"}}]}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(finalResp.toResponseBody())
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

        val projId = projectRepo.createProject("Build an AI analytics portal", "en").getOrThrow()
        val clarifyingProj = projectRepo.getProject(projId)!!
        assertEquals(ProjectStatus.CLARIFYING, clarifyingProj.status)
        val pendingQs = projectRepo.getPendingClarifications(projId)
        assertEquals(1, pendingQs.size)
        assertEquals("Which quarter range?", pendingQs.first().question)

        val afterClarify = projectRepo.submitClarificationAnswers(projId, mapOf(1 to "Q1-Q4 2026")).getOrThrow()
        assertTrue(afterClarify.isReady)
        assertTrue(projectRepo.getPendingClarifications(projId).isEmpty())

        val project = projectRepo.getProject(projId)!!
        assertEquals(ProjectStatus.ROUTING, project.status)
        assertNotNull(project.briefJson)

        val routing = projectRepo.executeCooRouting(projId).getOrThrow()
        assertEquals(1, routing.primaryDepartments.size)
        assertEquals("dept_research", routing.primaryDepartments.first().departmentId)

        val updatedProj = projectRepo.getProject(projId)!!
        assertEquals(ProjectStatus.PLANNING, updatedProj.status)
    }
}
