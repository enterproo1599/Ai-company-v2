package com.example.domain.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.tools.PlanAndProjectToolExtension
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.RiskLevel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3RunRouterAndLeanReviewTest {

    private lateinit var db: AppDatabase
    private lateinit var tmpDir: File
    private lateinit var employee: EmployeeEntity

    @Before
    fun setup() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        tmpDir = File(ctx.cacheDir, "phase3_${System.nanoTime()}").apply { mkdirs() }
        db.organizationDao().upsertDepartments(
            listOf(DepartmentEntity("dept_exec", "Executive", "الإدارة", "Lead", "Ship"))
        )
        employee = EmployeeEntity(
            id = "emp_ceo", departmentId = "dept_exec", name = "Tariq", nameAr = "طارق",
            avatarSeed = "c", title = "CEO", titleAr = "المدير التنفيذي", bio = "Lead",
            experienceYears = 12, expertiseJson = "[]", personality = "Decisive",
            commStyle = "Short", authority = "All", allowedToolsJson = "[]",
            rolePrompt = "CEO", status = EmployeeStatus.ACTIVE
        )
    }

    @After
    fun tearDown() {
        db.close()
        tmpDir.deleteRecursively()
    }

    @Test
    fun runRouter_defaultsToSolo_andEscalatesMultiDepartmentRequestsToProject() {
        val solo = RunRouter.classify("Create a CSV file of numbers 1 to 100 and their squares")
        assertEquals(RoutedExecutionMode.SOLO, solo.mode)

        val projExplicit = RunRouter.classify("Build a full project launch campaign for our new SaaS")
        assertEquals(RoutedExecutionMode.PROJECT, projExplicit.mode)

        val projMulti = RunRouter.classify("Write the backend api code, design a marketing campaign, calculate pricing budget forecast, and draft the GDPR contract")
        assertEquals(RoutedExecutionMode.PROJECT, projMulti.mode)
        assertTrue(projMulti.multiDepartmentSignals.size >= 3)
    }

    @Test
    fun deterministicReviewChecker_skipsLlmForLowMediumOnSmart_butKeepsHigh() {
        val validJson = File(tmpDir, "out.json").apply { writeText("""{"ok":true}""") }
        val validCsv = File(tmpDir, "data.csv").apply { writeText("n,sq\n1,1\n2,4\n") }
        val traceOk = listOf(ToolCallTraceEntry(1, "shell.exec", "sandbox", "{}", 10, true, "ok"))

        val passReport = DeterministicReviewChecker.evaluate(
            outputText = "Completed all deliverables accurately.",
            traceEntries = traceOk,
            workspaceFiles = listOf(validJson, validCsv)
        )
        assertTrue(passReport.passed)
        assertTrue(DeterministicReviewChecker.shouldSkipLlmReview(ReviewLevel.SMART, RiskLevel.LOW, passReport))
        assertTrue(DeterministicReviewChecker.shouldSkipLlmReview(ReviewLevel.SMART, RiskLevel.MEDIUM, passReport))
        assertFalse(DeterministicReviewChecker.shouldSkipLlmReview(ReviewLevel.SMART, RiskLevel.HIGH, passReport))
        assertFalse(DeterministicReviewChecker.shouldSkipLlmReview(ReviewLevel.STRICT, RiskLevel.LOW, passReport))
        assertTrue(DeterministicReviewChecker.shouldSkipLlmReview(ReviewLevel.OFF, RiskLevel.HIGH, passReport))

        val badJson = File(tmpDir, "bad.json").apply { writeText("{not json") }
        val failReport = DeterministicReviewChecker.evaluate("Done cleanly.", emptyList(), listOf(badJson))
        assertFalse(failReport.passed)
        assertFalse(DeterministicReviewChecker.shouldSkipLlmReview(ReviewLevel.SMART, RiskLevel.LOW, failReport))
    }

    @Test
    fun planAndProjectToolExtension_handlesPlanProposeAndProjectCreate() = runTest {
        var createdTitle: String? = null
        val ext = PlanAndProjectToolExtension(
            storageDao = db.storageDao(),
            onCreateProject = { title, _ ->
                createdTitle = title
                Result.success("proj_99")
            }
        )
        val planOut = ext.handleTool(
            "solo", "t1", employee, "plan.propose",
            Json.parseToJsonElement("""{"title":"Refactor Auth","steps":["Audit","Patch","Test"]}""") as JsonObject
        )
        assertTrue(planOut != null && planOut.success && planOut.content.contains("Refactor Auth"))

        val projOut = ext.handleTool(
            "solo", "t1", employee, "project.create",
            Json.parseToJsonElement("""{"title":"Q4 Launch","request":"Launch in Riyadh"}""") as JsonObject
        )
        assertTrue(projOut != null && projOut.success && projOut.content.contains("proj_99"))
        assertEquals("Q4 Launch", createdTitle)
    }
}
