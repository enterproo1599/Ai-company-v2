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
import com.example.data.room.entity.ProjectEntity
import com.example.data.security.KeyVault
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.MeetingType
import com.example.domain.models.MessageScope
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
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
class MeetingEngineTest {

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
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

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
            capabilities = ProviderCapabilities(streaming = false, toolCalling = false, contextWindow = 32_000),
            inputPricePer1M = 2.5,
            outputPricePer1M = 10.0
        )
        provRepo.setUtilityModel(provId, "gpt-4o")
        return provRepo
    }

    private fun openAiOk(req: okhttp3.Request, content: String): Response {
        val escaped = content.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        val body = """{"choices":[{"message":{"role":"assistant","content":"$escaped"}}],"usage":{"prompt_tokens":60,"completion_tokens":30}}"""
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody())
            .build()
    }

    @Test
    fun kickoffWithFourAgents_enforcesChallenge_compactsRounds_votes_minutes_interjects_andConvertsToChangeRequest() = runTest {
        val voteCounter = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                val reqJson = buf.readUtf8()

                val content = when {
                    reqJson.contains("[CHAIRMAN INTERJECTION]: Prioritize offline SQLite resilience") -> {
                        if (reqJson.contains("Produce final meeting minutes")) {
                            """{"summary":"Adapted plan after Chairman interjection prioritizing SQLite resilience.","decisions":["Adopt SQLite WAL + offline queue"],"openRisks":["Migration test edge cases"],"actionItems":[{"title":"Implement Offline Sync Audit","description":"Verify WAL recovery","departmentId":"dept_eng","ownerId":"emp_swe","reviewerId":"emp_cqo","riskLevel":"HIGH","acceptanceCriteria":"Zero data loss on restart"}],"totalRounds":1,"consensusOption":"ADAPT_OFFLINE"}"""
                        } else {
                            """{"position":"Adapted immediately to Chairman directive on SQLite resilience.","evidence":["Chairman directive"],"challengesLeadingIdea":false,"challengeTarget":"","proposalOrAction":"Add Offline Sync Audit task"}"""
                        }
                    }
                    reqJson.contains("MANDATORY CHALLENGE RULE") -> {
                        """{"position":"I challenge the timeline assumption because source citations are incomplete.","evidence":["Trace audit check"],"challengesLeadingIdea":true,"challengeTarget":"Single-pass timeline","proposalOrAction":"Add QA verification step"}"""
                    }
                    reqJson.contains("## Meeting Turn Instructions") -> {
                        """{"position":"Propose phased execution backed by research benchmarks.","evidence":["Initial scope"],"challengesLeadingIdea":false,"challengeTarget":"","proposalOrAction":"Proceed in 2 milestones"}"""
                    }
                    reqJson.contains("Cast your round-") -> {
                        val n = voteCounter.incrementAndGet()
                        if (n == 1) """{"option":"PHASED_QA","rationale":"Need risk buffer"}"""
                        else """{"option":"PHASED_QA","rationale":"Consensus with QA buffer"}"""
                    }
                    reqJson.contains("Compact the meeting round") -> {
                        "Round 1 compacted: Team challenged single-pass timeline; 4/4 voted PHASED_QA."
                    }
                    reqJson.contains("Produce final meeting minutes") -> {
                        """{"summary":"Team agreed on phased QA execution.","decisions":["Adopt PHASED_QA schedule"],"openRisks":["Missing benchmark dataset"],"actionItems":[{"title":"Benchmark Latency","description":"Measure DB latency under load","departmentId":"dept_eng","ownerId":"emp_swe","reviewerId":"emp_cqo","riskLevel":"MEDIUM","acceptanceCriteria":"Latency report in workspace"}],"totalRounds":1,"consensusOption":"PHASED_QA"}"""
                    }
                    else -> "Channel response: Department Executive Office received your directive."
                }
                openAiOk(req, content)
            }
            .build()

        val provRepo = seedProvider(client)
        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_mtg",
                title = "Offline AI Launch",
                request = "Launch resilient architecture",
                status = ProjectStatus.EXECUTING,
                language = "en",
                briefJson = null,
                planJson = """{"tasks":[],"totalEstimatedCostUsd":0.2,"summary":"Locked"}""",
                planLocked = true,
                budgetCapUsd = 5.0,
                spentUsd = 0.0,
                createdAt = 100L
            )
        )

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val executor = FallbackLlmExecutor(provRepo)
        val projRepo = ProjectRepositoryImpl(
            db, db.projectDao(), orgRepo,
            CeoIntakeAgent(db.organizationDao(), provRepo, resolver, executor),
            CooRoutingAgent(db.organizationDao(), provRepo, resolver, executor),
            PmoPlanningAgent(db.organizationDao(), resolver, executor, provRepo)
        )
        val engine = MeetingEngine(db, orgRepo, provRepo, projRepo, resolver, executor)

        val meetingId = engine.createAndRunMeeting(
            projectId = "proj_mtg",
            type = MeetingType.Kickoff,
            agenda = "Architecture Kickoff & Risk Calibration",
            participantIds = listOf("emp_coo", "emp_head_research", "emp_swe", "emp_cqo")
        ).getOrThrow()

        val mtg = db.collaborationDao().getMeeting(meetingId)!!
        assertEquals("COMPLETED", mtg.status)
        assertTrue(mtg.summaryCompaction!!.contains("Round 1 compacted"))

        val msgs = db.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
        assertTrue(msgs.any { it.content.contains("Challenge (") && it.content.contains("YES") })

        val votes = db.collaborationDao().getVotesForMeeting(meetingId)
        assertEquals(4, votes.size)
        assertTrue(votes.all { it.option == "PHASED_QA" })

        val minutes = json.decodeFromString<MeetingMinutesDto>(mtg.minutesJson!!)
        assertEquals(1, minutes.actionItems.size)
        assertTrue(minutes.decisions.isNotEmpty())

        // Chairman interjection changes direction & updates minutes
        engine.interjectInMeeting(
            meetingId = meetingId,
            text = "Prioritize offline SQLite resilience",
            triggerAdaptiveResponse = true
        ).getOrThrow()

        val afterInterjectMsgs = db.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
        assertTrue(afterInterjectMsgs.any { it.authorId == "chairman" && it.content.contains("Prioritize offline SQLite resilience") })
        assertTrue(afterInterjectMsgs.any { it.content.contains("[Adapted to Chairman]") })

        // Converting action items on a locked plan submits a Change Request + Approval
        val convertSummary = engine.convertActionItemsToTasks(meetingId).getOrThrow()
        assertTrue(convertSummary.contains("Change Request"))

        val crs = db.projectDao().observeChangeRequests("proj_mtg").first()
        assertEquals(1, crs.size)
        assertEquals(ApprovalStatus.PENDING, crs.first().status)
        val approvals = db.projectDao().getApprovalsForProject("proj_mtg")
        assertTrue(approvals.any { it.kind == ApprovalKind.CHANGE_REQUEST && it.status == ApprovalStatus.PENDING })

        // Department Channel message works cleanly
        engine.sendChannelMessage("dept_exec", "Status check on executive channel?", "en").getOrThrow()
        val channelMsgs = db.collaborationDao().getMessages(MessageScope.CHANNEL, "dept_exec")
        assertEquals(2, channelMsgs.size)
        assertEquals("chairman", channelMsgs[0].authorId)
        assertTrue(channelMsgs[1].content.contains("Executive Office"))
    }
}
