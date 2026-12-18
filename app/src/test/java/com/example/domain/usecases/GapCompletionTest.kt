package com.example.domain.usecases

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.files.HttpVideoProvider
import com.example.data.files.RichFileWriteHookImpl
import com.example.data.files.VideoGenerationRequest
import com.example.data.files.VideoJobState
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProjectRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.room.entity.UsageRecordEntity
import com.example.data.security.KeyVault
import com.example.data.tools.FileReaders
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.TurnOutcome
import com.example.domain.models.AppLanguage
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.MessageScope
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.ReviewTier
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.domain.repository.ProviderHealthStatus
import com.example.ui.components.ScreenUiState
import com.example.ui.screens.CommandContentData
import com.example.ui.screens.CommandViewModel
import com.example.ui.screens.CompanyContentData
import com.example.ui.screens.CompanyViewModel
import com.example.ui.screens.FilesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class GapCompletionTest {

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
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setup() {
        Dispatchers.setMain(Dispatchers.Default)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vault = InMemoryVault()
        orgRepo = OrganizationRepositoryImpl(db, db.organizationDao(), db.storageDao())
        workspaceDir = File(context.filesDir, "gap_test_ws_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
        db.close()
        workspaceDir.deleteRecursively()
    }

    @Test
    fun httpVideoProvider_andRepositoryTestConnection_andRichHookDownloadOrFallback() = runBlocking {
        val fakeMp4 = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.endsWith("/v1/models") -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"data":[{"id":"sora-v1"}]}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    url.endsWith("/v1/video/generations") && chain.request().method == "POST" -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"id":"vid_123"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    url.endsWith("/v1/video/generations/vid_123") -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(
                                """{"id":"vid_123","status":"completed","progress":100,"downloadUrl":"https://video.example.com/files/vid_123.mp4"}"""
                                    .toResponseBody("application/json".toMediaType())
                            )
                            .build()
                    }
                    url.endsWith("/files/vid_123.mp4") -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(fakeMp4.toResponseBody("video/mp4".toMediaType()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body("".toResponseBody())
                            .build()
                    }
                }
            }
            .build()

        val provRepo = ProviderRepositoryImpl(
            providerDao = db.providerDao(),
            storageDao = db.storageDao(),
            keyVault = vault,
            httpClient = client,
            rateLimiter = ProviderRateLimiter()
        )
        val vidProviderId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.VIDEO_ENDPOINT,
            name = "External Video",
            baseUrl = "https://video.example.com",
            plainApiKey = "vid-secret",
            enabled = true,
            initialModelId = null
        ).getOrThrow()

        val testRes = provRepo.testConnection(vidProviderId)
        assertTrue(testRes.isSuccess)
        val observed = provRepo.observeProviders().first().first { it.provider.id == vidProviderId }
        assertEquals(ProviderHealthStatus.CONNECTED, observed.health.status)

        val videoProvider = HttpVideoProvider(db.providerDao(), vault, client)
        assertTrue(videoProvider.isConfigured())
        val jobId = videoProvider.submit(VideoGenerationRequest("Product launch reel")).getOrThrow()
        assertEquals("vid_123", jobId)
        val pollStatus = videoProvider.poll(jobId).getOrThrow()
        assertEquals(VideoJobState.COMPLETED, pollStatus.state)
        val downloaded = videoProvider.download(jobId).getOrThrow()
        assertArrayEquals(fakeMp4, downloaded)

        db.projectDao().upsertProject(
            ProjectEntity("proj_vid", "Video Proj", "Req", ProjectStatus.EXECUTING, "en", createdAt = 1L)
        )
        val workspaceManager = WorkspaceManager(workspaceDir, db)
        val hook = RichFileWriteHookImpl(
            context = context,
            workspaceManager = workspaceManager,
            videoProvider = videoProvider
        )
        val hookResult = hook.handleVideoTool(
            projectId = "proj_vid",
            taskId = null,
            prompt = "Launch teaser",
            title = "launch_teaser",
            durationSeconds = 8,
            createdBy = "emp_creative_video"
        ).getOrThrow()

        assertTrue(hookResult.contains("media/launch_teaser_vid_123.mp4"))
        val saved = workspaceManager.getWorkspaceFile("proj_vid", "media/launch_teaser_vid_123.mp4", 1).getOrThrow()
        assertArrayEquals(fakeMp4, saved.readBytes())

        // Verify fallback to storyboard if provider returns server error on submit
        val failingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("down".toResponseBody())
                    .build()
            }
            .build()
        val fallbackHook = RichFileWriteHookImpl(
            context = context,
            workspaceManager = workspaceManager,
            videoProvider = HttpVideoProvider(db.providerDao(), vault, failingClient)
        )
        val fallbackMsg = fallbackHook.handleVideoTool(
            projectId = "proj_vid",
            taskId = null,
            prompt = "Scene 1: Intro\nScene 2: Outro",
            title = "fallback_reel",
            durationSeconds = 10,
            createdBy = "emp_creative_video"
        ).getOrThrow()
        assertTrue(fallbackMsg.contains("storyboard package", ignoreCase = true))
    }

    @Test
    fun commandViewModel_observesPendingApprovals_andEnrichesPriorityAndDeadline() = runBlocking {
        orgRepo.ensureSeeded()
        val capturedPrompts = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val raw = okio.Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
                capturedPrompts.add(raw)
                val briefJson = """{"isReady":true,"brief":{"title":"Urgent Audit","objective":"Audit Q4 metrics","scopeIn":["Q4 metrics"],"scopeOut":[],"deliverables":["Q4 report"],"successCriteria":["Accurate summary"],"estimatedBudgetUsd":2.0},"questions":[]}"""
                val envelope = """{"choices":[{"message":{"role":"assistant","content":${Json.encodeToString(briefJson)}}}]}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(envelope.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, ProviderRateLimiter())
        val provId = provRepo.saveProvider(null, ProviderType.OPENAI, "OpenAI", "https://api.openai.com", "sk-1", true, "gpt-4o").getOrThrow()
        provRepo.saveModel(provId, "gpt-4o", ProviderCapabilities(streaming = false), 1.0, 2.0)
        provRepo.setDefaultModel(provId, "gpt-4o")

        val resolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val executor = FallbackLlmExecutor(provRepo)
        val ceoAgent = CeoIntakeAgent(db.organizationDao(), provRepo, resolver, executor)
        val cooAgent = CooRoutingAgent(db.organizationDao(), provRepo, resolver, executor)
        val pmoAgent = PmoPlanningAgent(db.organizationDao(), resolver, executor, provRepo)
        val projectRepo = ProjectRepositoryImpl(db, db.projectDao(), orgRepo, ceoAgent, cooAgent, pmoAgent)

        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_existing",
                title = "Existing Project",
                request = "Base",
                status = ProjectStatus.AWAITING_APPROVAL,
                language = "en",
                planLocked = false,
                budgetCapUsd = 1.0,
                spentUsd = 0.0,
                createdAt = 1L
            )
        )
        db.projectDao().upsertApproval(
            ApprovalEntity(
                id = "app_pending_1",
                projectId = "proj_existing",
                kind = ApprovalKind.PLAN,
                refId = "proj_existing",
                status = ApprovalStatus.PENDING,
                requestedAt = 10L,
                note = "Awaiting Chairman approval"
            )
        )

        val vm = CommandViewModel(projectRepo)
        val vmCollectJob = launch { vm.uiState.collect {} }
        val pendingState = try {
            withTimeout(5_000) {
                vm.uiState.filterIsInstance<ScreenUiState.Content<CommandContentData>>()
                    .first { it.data.pendingApprovals.isNotEmpty() }
            }
        } finally {
            vmCollectJob.cancel()
        }
        assertEquals("app_pending_1", pendingState.data.pendingApprovals.first().id)

        vm.submitRequest(
            rawRequest = "Prepare Q4 financial audit",
            language = AppLanguage.EN,
            attachments = emptyList(),
            priority = "URGENT",
            deadline = "2026-12-30"
        )
        var createdProj: ProjectEntity? = null
        repeat(60) {
            shadowOf(Looper.getMainLooper()).idle()
            createdProj = db.projectDao().getAllProjects().firstOrNull { it.id != "proj_existing" }
            if (createdProj != null) return@repeat
            withContext(Dispatchers.Default) { Thread.sleep(40) }
        }
        val savedProj = createdProj
        assertNotNull("createdProj was null; vmState=${vm.uiState.value}", savedProj)
        assertTrue(savedProj!!.request.contains("Priority: URGENT"))
        assertTrue(savedProj.request.contains("Deadline: 2026-12-30"))
        assertTrue(capturedPrompts.any { it.contains("Priority: URGENT") })
    }

    @Test
    fun agentTurnLoop_scopeGuardBlocksUnlistedAndOutOfScopeTasks() = runBlocking {
        orgRepo.ensureSeeded()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"choices":[{"message":{"role":"assistant","content":"Done"}}]}""".toResponseBody())
                    .build()
            }
            .build()
        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, client, ProviderRateLimiter())
        val provId = provRepo.saveProvider(null, ProviderType.OPENAI, "OpenAI", "https://api.openai.com", "sk-1", true, "gpt-4o").getOrThrow()
        provRepo.saveModel(provId, "gpt-4o", ProviderCapabilities(), 1.0, 2.0)

        val loop = AgentTurnLoop(
            database = db,
            organizationRepository = orgRepo,
            providerRepository = provRepo,
            modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo),
            fallbackExecutor = FallbackLlmExecutor(provRepo)
        )

        val planDto = ProjectPlanDto(
            tasks = listOf(
                PlannedTaskDto(
                    id = "task_planned_1",
                    title = "Core Market Analysis",
                    description = "Analyze market",
                    ownerId = "emp_swe",
                    reviewerId = "emp_cqo",
                    riskLevel = RiskLevel.LOW,
                    acceptanceCriteria = "Done"
                )
            ),
            totalEstimatedCostUsd = 0.05,
            summary = "Core Plan"
        )
        val project = ProjectEntity(
            id = "proj_sg",
            title = "Scope Guarded",
            request = "Build core report",
            status = ProjectStatus.EXECUTING,
            language = "en",
            briefJson = json.encodeToString(
                ProjectBrief(
                    title = "Scope Guarded",
                    objective = "Build core report",
                    scopeOut = listOf("crypto trading bot")
                )
            ),
            planJson = json.encodeToString(planDto),
            planLocked = true,
            budgetCapUsd = 2.0,
            spentUsd = 0.0,
            createdAt = 100L
        )
        db.projectDao().upsertProject(project)

        val rogueTask = TaskEntity(
            id = "task_rogue_99",
            projectId = "proj_sg",
            title = "Unapproved Side Feature",
            description = "Added without CR",
            ownerId = "emp_swe",
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Done",
            status = TaskStatus.InProgress,
            createdAt = 10L,
            updatedAt = 10L
        )
        val outcome1 = loop.executeTask(project, rogueTask)
        assertTrue(outcome1 is TurnOutcome.Failed)
        assertTrue((outcome1 as TurnOutcome.Failed).reason.contains("Scope Guard blocked"))

        val logs = db.storageDao().getAllAuditLogs()
        assertTrue(logs.any { it.action == "SCOPE_GUARD_BLOCKED" })
        val opsMsgs = db.collaborationDao().getMessages(MessageScope.OPS, "proj_sg")
        assertTrue(opsMsgs.any { it.authorId == "emp_scope_guard" })

        // Activate emp_scope_guard and test outOfScope brief clause even when task id is in plan
        orgRepo.setEmployeeStatus("emp_scope_guard", EmployeeStatus.ACTIVE).getOrThrow()
        val outOfScopeTask = TaskEntity(
            id = "task_planned_1",
            projectId = "proj_sg",
            title = "Build crypto trading bot",
            description = "Automate trades",
            ownerId = "emp_swe",
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.HIGH,
            acceptanceCriteria = "Done",
            status = TaskStatus.InProgress,
            createdAt = 11L,
            updatedAt = 11L
        )
        val outcome2 = loop.executeTask(project, outOfScopeTask)
        assertTrue(outcome2 is TurnOutcome.Failed)
        assertTrue((outcome2 as TurnOutcome.Failed).reason.contains("out-of-scope"))
    }

    @Test
    fun filesViewModel_exportsToUri_andCompanyViewModel_computesWorkloadStats() = runBlocking {
        orgRepo.ensureSeeded()
        db.projectDao().upsertProject(
            ProjectEntity("proj_exp", "Export Proj", "R", ProjectStatus.EXECUTING, "en", createdAt = 1L)
        )
        val workspaceManager = WorkspaceManager(workspaceDir, db)
        val content = "Executive report bytes for SAF export".toByteArray()
        val record = workspaceManager.writeFile(
            projectId = "proj_exp",
            taskId = null,
            relativePath = "reports/exec.txt",
            mime = "text/plain",
            bytes = content,
            createdBy = "emp_swe"
        ).getOrThrow()

        val filesVm = FilesViewModel(db, workspaceManager, FileReaders())
        val destFile = File(workspaceDir, "exported_exec.txt")
        filesVm.exportFileToUri(context, record, Uri.fromFile(destFile))
        repeat(60) {
            shadowOf(Looper.getMainLooper()).idle()
            if (destFile.exists() && destFile.length() > 0) return@repeat
            withContext(Dispatchers.Default) { Thread.sleep(40) }
        }
        assertTrue(destFile.exists())
        assertArrayEquals(content, destFile.readBytes())

        // Verify CompanyViewModel workload aggregation
        val provRepo = ProviderRepositoryImpl(db.providerDao(), db.storageDao(), vault, OkHttpClient(), ProviderRateLimiter())
        val provId = provRepo.saveProvider(null, ProviderType.OPENAI, "OpenAI", "https://api.openai.com", "sk-w", true, "gpt-4o").getOrThrow()
        db.projectDao().upsertProject(
            ProjectEntity("proj_w", "W", "R", ProjectStatus.EXECUTING, "en", createdAt = 1L)
        )
        db.projectDao().upsertTasks(
            listOf(
                TaskEntity("t_w1", "proj_w", "Active", "D", "emp_swe", "emp_cqo", RiskLevel.LOW, "C", TaskStatus.InProgress, createdAt = 1L, updatedAt = 1L),
                TaskEntity("t_w2", "proj_w", "Done", "D", "emp_swe", "emp_cqo", RiskLevel.LOW, "C", TaskStatus.Done, createdAt = 2L, updatedAt = 2L)
            )
        )
        db.collaborationDao().insertReview(
            ReviewEntity(
                id = "rev_1",
                taskId = "t_w2",
                tier = ReviewTier.HEAD,
                reviewerId = "emp_cqo",
                accuracy = 9,
                completeness = 9,
                usability = 9,
                professionalism = 9,
                average = 9.0,
                verdict = "PASS",
                fixesJson = "[]",
                createdAt = 3L
            )
        )
        db.storageDao().insertUsageRecord(
            UsageRecordEntity(
                id = "u_1",
                employeeId = "emp_swe",
                projectId = "proj_w",
                providerId = provId,
                model = "gpt-4o",
                inTokens = 100,
                outTokens = 50,
                costUsd = 0.125,
                createdAt = 4L
            )
        )

        val companyVm = CompanyViewModel(orgRepo, provRepo, db)
        val contentState = withTimeout(5_000) {
            val collectorJob = launch { companyVm.uiState.collect {} }
            try {
                companyVm.uiState
                    .filterIsInstance<ScreenUiState.Content<CompanyContentData>>()
                    .first { it.data.workloadStatsByEmployee["emp_swe"] != null }
                    .data
            } finally {
                collectorJob.cancel()
            }
        }
        val stats = contentState.workloadStatsByEmployee["emp_swe"]
        assertNotNull(stats)
        assertEquals(1, stats!!.activeTasks)
        assertEquals(1, stats.completedTasks)
        assertEquals(9.0, stats.avgReviewScore!!, 0.01)
        assertEquals(0.125, stats.totalSpendUsd, 0.0001)
    }
}
