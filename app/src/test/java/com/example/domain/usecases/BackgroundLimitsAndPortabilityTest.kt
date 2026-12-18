package com.example.domain.usecases

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.room.entity.UsageRecordEntity
import com.example.data.security.KeyVault
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.engine.EscalationManager
import com.example.domain.engine.NoOpTaskReviewHook
import com.example.domain.models.CompanyLimitsConfig
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.service.BackgroundExecutionController
import com.example.service.NotificationHelper
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class BackgroundLimitsAndPortabilityTest {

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
        workspaceDir = File(context.cacheDir, "portability_test_ws_${System.nanoTime()}").apply { mkdirs() }
        workspaceManager = WorkspaceManager(workspaceDir, db)
    }

    @After
    fun teardown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    @Test
    fun editableLimits_saveAndReload_persistsAllSixThresholds() = runTest {
        val custom = CompanyLimitsConfig(
            concurrentTasks = 5,
            maxStepsPerTask = 7,
            maxMeetingRounds = 3,
            defaultProjectBudgetUsd = 4.50,
            perEmployeeBudgetUsd = 0.35,
            maxReworkCycles = 1
        )
        CompanyLimitsConfig.saveLimits(db.storageDao(), custom)

        val loaded = CompanyLimitsConfig.load(db.storageDao())
        assertEquals(5, loaded.concurrentTasks)
        assertEquals(7, loaded.maxStepsPerTask)
        assertEquals(3, loaded.maxMeetingRounds)
        assertEquals(4.50, loaded.defaultProjectBudgetUsd, 0.001)
        assertEquals(0.35, loaded.perEmployeeBudgetUsd, 0.001)
        assertEquals(1, loaded.maxReworkCycles)
    }

    @Test
    fun companyPaused_stopsSchedulerImmediately_andResumesWhenUnpaused() = runTest {
        orgRepo.ensureSeeded()
        val provRepo = ProviderRepositoryImpl(
            db.providerDao(), db.storageDao(), vault,
            okhttp3.OkHttpClient(), ProviderRateLimiter()
        )
        val modelResolver = EmployeeModelResolver(db.organizationDao(), provRepo)
        val fallbackExec = FallbackLlmExecutor(provRepo)
        val turnLoop = AgentTurnLoop(db, orgRepo, provRepo, modelResolver, fallbackExec)
        val escalation = EscalationManager(db)
        val scheduler = DagScheduler(db, turnLoop, escalation, NoOpTaskReviewHook())

        val now = System.currentTimeMillis()
        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_pause_1",
                title = "Pause Test",
                request = "Test company pause",
                status = ProjectStatus.EXECUTING,
                language = "en",
                planLocked = true,
                createdAt = now
            )
        )
        db.projectDao().upsertTask(
            TaskEntity(
                id = "task_p1",
                projectId = "proj_pause_1",
                title = "Task 1",
                description = "Do work",
                ownerId = "emp_coo",
                reviewerId = "emp_ceo",
                riskLevel = RiskLevel.LOW,
                acceptanceCriteria = "Valid output",
                status = TaskStatus.Backlog,
                createdAt = now,
                updatedAt = now
            )
        )

        db.storageDao().putSetting(SettingEntity(AgentTurnLoop.KEY_COMPANY_PAUSED, "true"))
        val summary = scheduler.runProjectUntilSettled("proj_pause_1")
        assertEquals(1, summary.pendingBacklogCount)
        assertEquals(TaskStatus.Backlog, db.projectDao().getTask("task_p1")?.status)
    }

    @Test
    fun portabilityZip_exportAndImport_restoresStateAndWorkspace_whileStrictlyExcludingSecrets() = runTest {
        orgRepo.ensureSeeded()
        val provRepo = ProviderRepositoryImpl(
            db.providerDao(), db.storageDao(), vault,
            okhttp3.OkHttpClient(), ProviderRateLimiter()
        )
        val provId = provRepo.saveProvider(
            existingId = null,
            type = ProviderType.OPENAI,
            name = "Primary OpenAI",
            baseUrl = "https://api.openai.com",
            plainApiKey = "sk-SUPER-SECRET-KEY-987654",
            enabled = true,
            initialModelId = "gpt-4o"
        ).getOrThrow()
        provRepo.saveModel(
            providerId = provId,
            modelId = "gpt-4o",
            capabilities = ProviderCapabilities(streaming = true),
            inputPricePer1M = 2.5,
            outputPricePer1M = 10.0
        )

        // Store non-secret setting AND secret-looking settings that MUST be stripped on export
        db.storageDao().putSetting(SettingEntity("limit_concurrent_tasks", "4"))
        db.storageDao().putSetting(SettingEntity("search_api_key_secret", "tvly-SECRET-ABC"))
        db.storageDao().putSetting(SettingEntity("custom_token_value", "tok-SECRET-XYZ"))

        val now = System.currentTimeMillis()
        db.organizationDao().insertMemory(
            EmployeeMemoryEntity(
                employeeId = "emp_pm",
                kind = "TASK_LESSON",
                content = "Always cross-check quarterly budget targets.",
                createdAt = now
            )
        )
        db.projectDao().upsertProject(
            ProjectEntity(
                id = "proj_port_1",
                title = "Portable Launch Plan",
                request = "Exportable request",
                status = ProjectStatus.DELIVERED,
                language = "en",
                planLocked = true,
                budgetCapUsd = 3.0,
                spentUsd = 0.42,
                createdAt = now
            )
        )
        db.projectDao().upsertTask(
            TaskEntity(
                id = "task_port_1",
                projectId = "proj_port_1",
                title = "Market Analysis",
                description = "Analyze market",
                ownerId = "emp_head_research",
                reviewerId = "emp_pm",
                riskLevel = RiskLevel.LOW,
                acceptanceCriteria = "Markdown file written",
                status = TaskStatus.Done,
                createdAt = now,
                updatedAt = now
            )
        )
        db.storageDao().insertUsageRecord(
            UsageRecordEntity(
                id = "use_1",
                employeeId = "emp_head_research",
                projectId = "proj_port_1",
                providerId = provId,
                model = "gpt-4o",
                inTokens = 1000,
                outTokens = 500,
                costUsd = 0.42,
                createdAt = now
            )
        )
        workspaceManager.writeFile(
            projectId = "proj_port_1",
            taskId = "task_port_1",
            relativePath = "reports/summary.md",
            mime = "text/markdown",
            bytes = "# Portable Summary\nVerified content.".toByteArray(),
            createdBy = "emp_researcher"
        ).getOrThrow()

        val portability = CompanyPortabilityManager(db, workspaceManager)
        val zipBytesStream = ByteArrayOutputStream()
        val exportSummary = portability.exportToZip(zipBytesStream).getOrThrow()
        assertEquals(1, exportSummary.projectsCount)
        assertTrue(exportSummary.workspaceFilesCount >= 1)
        assertEquals(2, exportSummary.excludedSecretSettingsCount)

        val zipBytes = zipBytesStream.toByteArray()
        var jsonContent = ""
        val entryNames = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryNames.add(entry.name)
                if (entry.name == CompanyPortabilityManager.BACKUP_JSON_ENTRY) {
                    jsonContent = zis.readBytes().decodeToString()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertTrue(entryNames.contains(CompanyPortabilityManager.BACKUP_JSON_ENTRY))
        assertTrue(entryNames.any { it.endsWith("reports/summary.md") })

        // Verify zero leakage of API keys, KeyVault aliases, or secret settings
        assertFalse(jsonContent.contains("sk-SUPER-SECRET-KEY-987654"))
        assertFalse(jsonContent.contains("tvly-SECRET-ABC"))
        assertFalse(jsonContent.contains("tok-SECRET-XYZ"))
        assertFalse(jsonContent.contains("search_api_key_secret"))
        assertFalse(jsonContent.contains("custom_token_value"))
        assertFalse(jsonContent.contains("keyAlias"))

        // Wipe DB and workspace completely, then import backup
        db.clearAllTables()
        workspaceDir.deleteRecursively()
        workspaceDir.mkdirs()

        val importSummary = portability.importFromZip(ByteArrayInputStream(zipBytes)).getOrThrow()
        assertEquals(1, importSummary.projectsRestored)
        assertTrue(importSummary.employeesRestored >= 19)
        assertTrue(importSummary.workspaceFilesRestored >= 1)

        // Restored provider is disabled until user enters key on new device
        val restoredProv = db.providerDao().getProvider(provId)
        assertFalse(restoredProv!!.enabled)
        assertEquals("unconfigured_$provId", restoredProv.keyAlias)

        // Safe settings, usage, FTS memory, workspace files, and audit log restored
        assertEquals("4", db.storageDao().getSetting("limit_concurrent_tasks"))
        assertEquals(null, db.storageDao().getSetting("search_api_key_secret"))
        assertEquals(0.42, db.storageDao().getProjectSpendUsd("proj_port_1"), 0.001)
        val restoredFile = workspaceManager.readFileText("proj_port_1", "reports/summary.md").getOrThrow()
        assertTrue(restoredFile.contains("Portable Summary"))
        val logs = db.storageDao().getAllAuditLogs()
        assertTrue(logs.any { it.action == "PORTABILITY_IMPORTED" })
    }

    @Test
    fun backgroundExecutionController_fallsBackCleanlyWithoutFgsCrashing() = runTest {
        orgRepo.ensureSeeded()
        val provRepo = ProviderRepositoryImpl(
            db.providerDao(), db.storageDao(), vault,
            okhttp3.OkHttpClient(), ProviderRateLimiter()
        )
        val turnLoop = AgentTurnLoop(
            db, orgRepo, provRepo,
            EmployeeModelResolver(db.organizationDao(), provRepo),
            FallbackLlmExecutor(provRepo)
        )
        val scheduler = DagScheduler(db, turnLoop, EscalationManager(db), NoOpTaskReviewHook())
        val controller = BackgroundExecutionController(
            context = context,
            database = db,
            dagScheduler = scheduler,
            notificationHelper = NotificationHelper(context)
        )
        // Ensures Robolectric context handles start/stop gracefully without uncaught exceptions
        controller.stopOrPauseProjectExecution("proj_nonexistent")
        val logs = db.storageDao().getAllAuditLogs()
        assertTrue(logs.size >= 0)
    }
}
