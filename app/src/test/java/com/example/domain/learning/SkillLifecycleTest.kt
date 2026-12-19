package com.example.domain.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.engine.SkillManager
import com.example.domain.models.EmployeeStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SkillLifecycleTest {

    private lateinit var db: AppDatabase
    private lateinit var skillManager: SkillManager
    private val testEmployee = EmployeeEntity(
        id = "e1", departmentId = "d1", name = "Amina", nameAr = "أمينة", avatarSeed = "a",
        title = "Engineer", titleAr = "مهندسة", bio = "Bio", experienceYears = 5,
        expertiseJson = "[]", personality = "Sharp", commStyle = "Brief", authority = "Build",
        allowedToolsJson = "[]", rolePrompt = "Engineer", status = EmployeeStatus.ACTIVE
    )

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        skillManager = SkillManager(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun patchSkill_createsVersionRow_andRollbackRestoresPreviousBody() = runTest {
        val original = skillManager.createOrUpdateSkill(
            name = "deploy-checklist",
            description = "Checklist before release",
            markdownBody = "# Deploy\n1. Run smoke tests\n2. Tag release"
        ).getOrThrow()

        val patched = skillManager.patchSkill(
            name = "deploy-checklist",
            find = "Run smoke tests",
            replace = "Run full Robolectric + smoke tests",
            reason = "Added unit tests",
            createdBy = "AGENT"
        ).getOrThrow()

        assertTrue(patched.markdownBody.contains("Robolectric"))
        val versions = db.v6Dao().getSkillVersions(original.id)
        assertEquals(1, versions.size)
        assertTrue(versions.first().body.contains("Run smoke tests"))

        val rolledBack = skillManager.rollbackSkill(original.id).getOrThrow()
        assertEquals(original.markdownBody, rolledBack.markdownBody)
    }

    @Test
    fun twoConsecutiveFailures_flagNeedsReviewAndWarnOnView() = runTest {
        val skill = skillManager.createOrUpdateSkill(
            name = "flaky-export",
            description = "Export spreadsheet",
            markdownBody = "# Export\n1. Run script"
        ).getOrThrow()

        skillManager.recordSkillUsage(listOf(skill.id), success = false)
        assertEquals(false, db.v6Dao().getSkillStats(skill.id)?.needsReview)

        skillManager.recordSkillUsage(listOf(skill.id), success = false)
        val stats = db.v6Dao().getSkillStats(skill.id)
        assertNotNull(stats)
        assertEquals(true, stats!!.needsReview)

        val viewOutcome = skillManager.handleTool(
            "p1", "t1", testEmployee, "skill.view",
            buildJsonObject { put("name", "flaky-export") }
        )
        assertNotNull(viewOutcome)
        assertTrue(viewOutcome!!.content.contains("WARNING: This skill failed recently"))
    }

    @Test
    fun skillCurator_flagsDuplicateAndStaleWithoutDeleting() = runTest {
        val oldTs = 1_000L
        val s1 = skillManager.createOrUpdateSkill("report-pdf-builder", "Build PDF financial reports", markdownBody = "1. a\n2. b\n3. c").getOrThrow()
        val s2 = skillManager.createOrUpdateSkill("report-pdf-builder-v2", "Build PDF financial reports", markdownBody = "1. a\n2. b\n3. c").getOrThrow()
        db.hermesDao().upsertSkill(s1.copy(updatedAt = oldTs, successCount = 0))
        db.hermesDao().upsertSkill(s2.copy(updatedAt = oldTs, successCount = 0))

        val events = SkillCuratorWorker.curateSkills(db, nowMs = oldTs + SkillCuratorWorker.STALE_DAYS_MS + 10_000L)
        assertTrue(events.isNotEmpty())
        assertTrue(events.all { it.kind == "CURATOR" && it.status == "PENDING" })
        // Never silently deleted
        assertNotNull(db.hermesDao().getSkillByName("report-pdf-builder"))
        assertNotNull(db.hermesDao().getSkillByName("report-pdf-builder-v2"))
    }
}
