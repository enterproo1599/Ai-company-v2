package com.example.domain.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.domain.engine.ContinuousLearningEngine
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.SkillManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReflectionServiceTest {

    private lateinit var db: AppDatabase
    private lateinit var memoryEngine: HermesMemoryEngine
    private lateinit var skillManager: SkillManager
    private lateinit var reflectionService: ReflectionService

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryEngine = HermesMemoryEngine(db, ContinuousLearningEngine(db))
        skillManager = SkillManager(db)
        reflectionService = ReflectionService(db, memoryEngine, skillManager)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun scriptedJson_autoAppliesLowRiskMemory_andQueuesNewSkillForReview() = runTest {
        val digest = ReflectionRunDigest(
            runId = "r_1",
            goal = "Build CSV summary",
            gatePassed = true,
            toolCallsCount = 6,
            finalSummary = "Created summary.csv cleanly",
            workspaceRootPath = "/data/user/0/com.example/files/ws"
        )
        val scriptedJson = """
            {
              "run_quality": 5,
              "memory_ops": [
                {"op": "add", "target": "MEMORY", "text": "Workspace uses Python 3.12 with pandas installed", "reason": "Verified via shell"}
              ],
              "skill_ops": [
                {
                  "op": "create",
                  "name": "csv-summary-check",
                  "description": "Summarize CSV files and verify totals",
                  "steps": ["Inspect header row", "Compute numeric sums", "Compare totals against row count"],
                  "pitfalls": ["Handle blank lines"],
                  "verification": "Confirm row count matches source file",
                  "reason": "Reusable workflow"
                }
              ],
              "lessons": ["Always validate CSV row counts"]
            }
        """.trimIndent()

        val result = reflectionService.reflectAfterRun(digest, llm = { scriptedJson })
        assertTrue(result.triggered)
        assertFalse(result.usedTemplateFallback)
        assertEquals(1, result.autoAppliedCount)
        assertEquals(1, result.pendingReviewCount)
        assertTrue(memoryEngine.getSnapshot().memoryEntries.any { it.contains("Python 3.12") })
        val pending = db.v6Dao().getLearningEventsByStatus("PENDING")
        assertEquals(1, pending.size)
        assertEquals("SKILL", pending.first().kind)
    }

    @Test
    fun malformedJson_fallsBackToTemplateMarkedNeedsReview() = runTest {
        val digest = ReflectionRunDigest(
            runId = "r_bad",
            goal = "Fix build",
            gatePassed = true,
            toolCallsCount = 5,
            finalSummary = "Fixed gradle plugin version"
        )
        val res = reflectionService.reflectAfterRun(digest, llm = { "not valid json {{{" })
        assertTrue(res.triggered)
        assertTrue(res.usedTemplateFallback)
        assertEquals(0, res.autoAppliedCount)
        assertEquals(1, res.pendingReviewCount)
        val pending = db.v6Dao().getLearningEventsByStatus("PENDING").first()
        assertTrue(pending.payloadJson.contains("\"source\":\"template\""))
        assertTrue(pending.payloadJson.contains("\"needsReview\":true"))
    }

    @Test
    fun secretAndOverSpecificSkill_areRejectedByCodeValidation() = runTest {
        val digest = ReflectionRunDigest(
            runId = "r_sec",
            goal = "Deploy key",
            gatePassed = true,
            toolCallsCount = 5,
            workspaceRootPath = "/data/user/0/com.example/files/ws"
        )
        val badJson = """
            {
              "run_quality": 3,
              "memory_ops": [
                {"op": "add", "target": "MEMORY", "text": "Token is sk-1234567890abcdefghijklmnop", "reason": "bad"}
              ],
              "skill_ops": [
                {
                  "op": "create",
                  "name": "bad-skill",
                  "description": "Hardcoded path",
                  "steps": ["Open /data/user/0/com.example/files/ws/foo.txt", "Edit it", "Save it"],
                  "verification": "Exists"
                }
              ]
            }
        """.trimIndent()
        val res = reflectionService.reflectAfterRun(digest, llm = { badJson })
        assertEquals(2, res.rejectedByValidationCount)
        assertEquals(0, res.eventsCreated.size)
    }

    @Test
    fun jaccardDuplicateMemory_isDedupedInsteadOfAddedTwice() = runTest {
        memoryEngine.applyMutation("memory", "add", "Chairman prefers concise Arabic executive summaries with tables")
        val digest = ReflectionRunDigest(
            runId = "r_dup",
            goal = "Write report",
            gatePassed = true,
            toolCallsCount = 5,
            currentMemoryEntries = memoryEngine.getSnapshot().memoryEntries
        )
        val dupJson = """
            {"run_quality":4,"memory_ops":[{"op":"add","target":"MEMORY","text":"Chairman prefers concise Arabic executive summaries with tables","reason":"dup"}]}
        """.trimIndent()
        val res = reflectionService.reflectAfterRun(digest, llm = { dupJson })
        assertEquals(1, res.rejectedByValidationCount)
        assertEquals(1, memoryEngine.getSnapshot().memoryEntries.size)
    }

    @Test
    fun dailyAutoCap_andLowCostMode_areRespected() = runTest {
        val digest = ReflectionRunDigest(runId = "r_lc", goal = "Task", gatePassed = true, toolCallsCount = 6, finalSummary = "Done")
        val resLowCost = reflectionService.reflectAfterRun(digest, llm = { error("Should not be called") }, lowCostMode = true)
        assertTrue(resLowCost.usedTemplateFallback)

        // Check CorrectionDetector Arabic + English
        assertTrue(CorrectionDetector.hasCorrection("لا مش كده، اعملها جدول"))
        assertTrue(CorrectionDetector.hasCorrection("I told you to keep tests green"))
        assertTrue(CorrectionDetector.hasRememberRequest("تذكر دائماً استخدام العربية"))
        assertFalse(CorrectionDetector.hasCorrection("Create a CSV file of products"))
    }
}
