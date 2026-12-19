package com.example.domain.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.RunCheckpointEntity
import com.example.data.tools.CoreV5ToolExtension
import com.example.data.tools.RichFileWriteHook
import com.example.domain.models.EmployeeStatus
import com.example.parity.Covers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResumeCoordinatorAndRewindTest {

    private lateinit var db: AppDatabase
    private lateinit var workspaceRoot: File

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        workspaceRoot = Files.createTempDirectory("resume_rewind_test").toFile()
    }

    @After
    fun tearDown() {
        db.close()
        workspaceRoot.deleteRecursively()
    }

    @Test
    fun resumeCoordinator_listsInterruptedRuns_andTracksOneTimeBatteryPrompt() = runBlocking {
        val dao = db.agentV5Dao()
        val now = System.currentTimeMillis()
        dao.upsertCheckpoint(
            RunCheckpointEntity(
                id = "run_running", mode = "SOLO", employeeId = "emp_dev",
                goal = "Interrupted task", historyJson = "[]", traceJson = "[]",
                stepReached = 4, pauseReason = "Process killed", status = "RUNNING",
                createdAt = now, updatedAt = now
            )
        )
        dao.upsertCheckpoint(
            RunCheckpointEntity(
                id = "run_paused", mode = "SOLO", employeeId = "emp_dev",
                goal = "Paused task", historyJson = "[]", traceJson = "[]",
                stepReached = 2, pauseReason = "Runtime offline", status = "PAUSED",
                createdAt = now, updatedAt = now
            )
        )
        val coord = ResumeCoordinator(dao, db.storageDao())
        assertTrue(coord.shouldPromptBatteryOptimizationOnce())
        coord.markBatteryOptimizationPrompted()
        assertFalse(coord.shouldPromptBatteryOptimizationOnce())

        val changed = coord.markInterruptedRunsIfAny(now + 100)
        assertEquals(1, changed)
        val list = coord.listResumableRuns()
        assertEquals(2, list.size)
        assertTrue(list.any { it.id == "run_running" && it.status == "INTERRUPTED" })

        coord.dismissRun("run_paused")
        val afterDismiss = coord.listResumableRuns()
        assertEquals(1, afterDismiss.size)
    }

    @Covers("workspace.rewind")
    @Test
    fun workspaceCheckpoint_snapshotDiffAndRewind_restoresFilesViaToolAndManager() = runBlocking {
        val projDir = File(workspaceRoot, "projects/p_rewind").apply { mkdirs() }
        val fileA = File(projDir, "app.txt").apply { writeText("v1_clean") }

        val cpMgr = WorkspaceCheckpointManager(workspaceRoot)
        val cp = cpMgr.createCheckpoint("p_rewind", "after todo 1", backend = null, runtimeFacts = null).getOrThrow()
        assertEquals("snapshot", cp.method)

        // Mutate workspace
        fileA.writeText("v2_broken")
        val extraFile = File(projDir, "unwanted.txt").apply { writeText("oops") }

        val diff = cpMgr.diffSinceCheckpoint("p_rewind", cp.id).getOrThrow()
        assertTrue(diff.summary.contains("2 file(s) changed"))
        assertTrue(diff.unifiedDiff.contains("v2_broken"))

        // Invoke through CoreV5ToolExtension `workspace.rewind`
        val router = ExecutionBackendRouter(null, null, InternalSandboxBackend(workspaceRoot))
        val ext = CoreV5ToolExtension(
            workspaceRoot = workspaceRoot,
            backendRouter = router,
            httpClient = OkHttpClient(),
            richFileHook = object : RichFileWriteHook {},
            workspaceCheckpointManager = cpMgr
        )
        val emp = EmployeeEntity(
            id = "emp_dev", departmentId = "dept", name = "Dev", nameAr = "مطور",
            avatarSeed = "d", title = "Dev", titleAr = "مطور", bio = "",
            experienceYears = 3, expertiseJson = "[]", personality = "", commStyle = "",
            authority = "", allowedToolsJson = "[]", rolePrompt = "", status = EmployeeStatus.ACTIVE
        )
        val listOutcome = ext.handleTool("p_rewind", "t1", emp, "workspace.rewind", JsonObject(mapOf("action" to JsonPrimitive("list"))))
        assertTrue(listOutcome!!.success)
        assertTrue(listOutcome.content.contains(cp.id))

        val rewindOutcome = ext.handleTool(
            "p_rewind", "t1", emp, "workspace.rewind",
            JsonObject(mapOf("action" to JsonPrimitive("rewind"), "checkpoint_id" to JsonPrimitive(cp.id)))
        )
        assertTrue(rewindOutcome!!.success)
        assertEquals("v1_clean", fileA.readText())
        assertFalse(extraFile.exists())
    }
}
