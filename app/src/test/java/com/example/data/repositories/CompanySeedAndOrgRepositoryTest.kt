package com.example.data.repositories

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.RolePromptBuilder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CompanySeedAndOrgRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: OrganizationRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = OrganizationRepositoryImpl(
            database = db,
            organizationDao = db.organizationDao(),
            storageDao = db.storageDao()
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun ensureSeeded_creates8Departments_19Specialists_8Active_11Dormant_andValidPrompts() = runTest {
        repo.ensureSeeded()

        val departments = repo.observeDepartments().first()
        val employees = repo.observeEmployees().first()
        val handbook = repo.getCompanyHandbook()

        assertEquals(8, departments.size)
        assertEquals(19, employees.size)
        assertEquals(8, employees.count { it.status == EmployeeStatus.ACTIVE })
        assertEquals(11, employees.count { it.status == EmployeeStatus.DORMANT })
        assertEquals(0, employees.count { it.status == EmployeeStatus.FIRED })

        val expectedActiveIds = setOf(
            "emp_ceo",
            "emp_coo",
            "emp_pm",
            "emp_head_research",
            "emp_swe",
            "emp_creative_video",
            "emp_cqo",
            "emp_scope_guard"
        )
        assertEquals(
            expectedActiveIds,
            employees.filter { it.status == EmployeeStatus.ACTIVE }.map { it.id }.toSet()
        )

        // Verify all 19 role prompts contain all 8 Appendix B sections
        val requiredSections = listOf(
            "1. Identity:",
            "2. Expertise:",
            "3. Authority:",
            "4. Allowed tools:",
            "5. Boundaries:",
            "6. Communication style:",
            "7. Quality bar:",
            "8. Untrusted data rule:"
        )
        employees.forEach { emp ->
            requiredSections.forEach { sec ->
                assertTrue(
                    "Employee ${emp.id} missing section '$sec'",
                    emp.rolePrompt.contains(sec)
                )
            }
        }

        // Verify default handbook contains all 10 required sections
        (1..10).forEach { num ->
            assertTrue("Handbook missing section $num", handbook.contains("## $num."))
        }
    }

    @Test
    fun ensureSeeded_isIdempotent_andDoesNotOverwriteChairmanEdits() = runTest {
        repo.ensureSeeded()

        val ceo = repo.getEmployee("emp_ceo")!!
        repo.saveEmployee(ceo.copy(modelId = "custom-model-9", bio = "Edited by Chairman"), isNew = false).getOrThrow()
        repo.saveCompanyHandbook("# Custom Handbook\n\nChairman override rule.")

        // Re-running ensureSeeded must keep Chairman edits intact
        repo.ensureSeeded()

        val updatedCeo = repo.getEmployee("emp_ceo")!!
        assertEquals("custom-model-9", updatedCeo.modelId)
        assertEquals("Edited by Chairman", updatedCeo.bio)
        assertTrue(repo.getCompanyHandbook().contains("Chairman override rule."))

        repo.resetCompanyHandbook()
        assertEquals(CompanySeedData.defaultHandbook, repo.getCompanyHandbook())
    }

    @Test
    fun hireFireMoveMerge_andFtsMemoryRetrieval_workPersistently() = runTest {
        repo.ensureSeeded()

        // Hire new specialist
        val customEmp = EmployeeEntity(
            id = "emp_custom_1",
            departmentId = "dept_engineering",
            managerId = "emp_cto",
            name = "Zainab Ali",
            nameAr = "زينب علي",
            avatarSeed = "zainab",
            title = "Data Engineer",
            titleAr = "مهندسة بيانات",
            bio = "ETL specialist",
            experienceYears = 7,
            expertiseJson = """["ETL","SQL"]""",
            personality = "Methodical",
            commStyle = "Concise",
            authority = "Owns data pipelines",
            allowedToolsJson = """["knowledge.search"]""",
            rolePrompt = RolePromptBuilder.buildAppendixBPrompt(
                name = "Zainab Ali",
                title = "Data Engineer",
                departmentName = "Engineering & Technical",
                managerTitle = "CTO",
                seniority = "Specialist",
                expertiseWithStandards = listOf("SQL optimization"),
                decideAlone = "Query plans",
                needsApproval = "Schema migration",
                mustEscalate = "Corrupt input",
                allowedTools = listOf("knowledge.search"),
                boundaries = "Engineering only",
                commStyle = "Concise"
            ),
            status = EmployeeStatus.ACTIVE
        )
        assertTrue(repo.saveEmployee(customEmp, isNew = true).isSuccess)
        assertEquals(20, repo.observeEmployees().first().size)

        // Move employee to Research under Head of Research
        assertTrue(repo.moveEmployee("emp_custom_1", "dept_research", "emp_head_research").isSuccess)
        val moved = repo.getEmployee("emp_custom_1")!!
        assertEquals("dept_research", moved.departmentId)
        assertEquals("emp_head_research", moved.managerId)

        // Fire employee who is head of a department -> clears headEmployeeId
        assertTrue(repo.setEmployeeStatus("emp_hr", EmployeeStatus.FIRED).isSuccess)
        assertEquals(EmployeeStatus.FIRED, repo.getEmployee("emp_hr")!!.status)
        assertNull(db.organizationDao().getDepartment("dept_ops_hr")!!.headEmployeeId)

        // Merge dept_ops_hr into dept_pmo -> reassigns employees & removes source department
        assertTrue(repo.mergeDepartments("dept_ops_hr", "dept_pmo").isSuccess)
        assertNull(db.organizationDao().getDepartment("dept_ops_hr"))
        assertEquals(7, repo.observeDepartments().first().size)
        assertEquals("dept_pmo", repo.getEmployee("emp_ops")!!.departmentId)

        // FTS4 + recency memory lookup
        repo.addEmployeeMemory("emp_swe", "lesson", "Always validate CSV headers before parsing metrics")
        repo.addEmployeeMemory("emp_swe", "rule", "Arabic PDF text requires StaticLayout with Cairo font")

        val matched = repo.getRelevantMemories("emp_swe", "Cairo Arabic layout", limit = 5)
        assertFalse(matched.isEmpty())
        assertTrue(matched.any { it.content.contains("Cairo") })

        val fallbackRecent = repo.getRelevantMemories("emp_swe", "xyznonmatchingtoken", limit = 5)
        assertEquals(2, fallbackRecent.size)
        assertNotNull(db.storageDao().observeAuditLogs(10).first().firstOrNull { it.action == "DEPARTMENTS_MERGED" })
    }
}
