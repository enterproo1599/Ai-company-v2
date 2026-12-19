package com.example.ui.screens

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.LearningEventEntity
import com.example.domain.engine.ContinuousLearningEngine
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.SkillManager
import com.example.domain.learning.LearningEventPayload
import com.example.domain.learning.ReflectionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LearningInboxViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var memoryEngine: HermesMemoryEngine
    private lateinit var reflectionService: ReflectionService
    private lateinit var viewModel: LearningInboxViewModel
    private val json = Json { encodeDefaults = true }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        memoryEngine = HermesMemoryEngine(db, ContinuousLearningEngine(db))
        reflectionService = ReflectionService(db, memoryEngine, SkillManager(db))
        viewModel = LearningInboxViewModel(db, reflectionService, memoryEngine)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun acceptRollback_andForgetAboutX_workEndToEnd() = runTest(testDispatcher) {
        val payload = LearningEventPayload(
            title = "MEMORY add: Prefer pytest -q",
            summary = "Prefer pytest -q for Python checks",
            reason = "Saved time in test run",
            source = "reflection",
            target = "MEMORY",
            op = "add",
            oldText = "",
            newText = "Prefer pytest -q for Python checks"
        )
        db.v6Dao().upsertLearningEvent(
            LearningEventEntity(
                id = "ev_1",
                runId = "run_10",
                kind = "MEMORY",
                status = "PENDING",
                payloadJson = json.encodeToString(payload),
                risk = "LOW",
                createdAt = System.currentTimeMillis()
            )
        )
        advanceUntilIdle()

        viewModel.accept("ev_1", "Prefer pytest -q for Python unit checks")
        advanceUntilIdle()
        assertEquals("Expected APPLIED (status=${viewModel.uiState.value.statusMessage})", "APPLIED", db.v6Dao().getLearningEvent("ev_1")?.status)
        assertTrue(memoryEngine.getSnapshot().memoryEntries.any { it.contains("pytest -q") })

        viewModel.rollback("ev_1")
        advanceUntilIdle()
        assertEquals("ROLLED_BACK", db.v6Dao().getLearningEvent("ev_1")?.status)
        assertTrue(memoryEngine.getSnapshot().memoryEntries.isEmpty())

        // Test Forget everything about X
        memoryEngine.applyMutation("memory", "add", "Secret project Helios uses port 9090")
        memoryEngine.applyMutation("user", "add", "Send Helios digests on Mondays")
        viewModel.setForgetQuery("Helios")
        viewModel.forgetAboutQuery()
        advanceUntilIdle()
        assertTrue(memoryEngine.getSnapshot().memoryEntries.none { it.contains("Helios") })
        assertTrue(memoryEngine.getSnapshot().userProfileEntries.none { it.contains("Helios") })
    }

    @Test
    fun toggleLearningModeAndLowCostMode_persistInSettings() = runTest(testDispatcher) {
        viewModel.toggleLearningMode(autoLowRisk = false)
        viewModel.toggleLowCostMode(enabled = true)
        advanceUntilIdle()

        assertEquals(ReflectionService.MODE_REVIEW, reflectionService.getLearningMode())
        assertEquals("true", db.storageDao().getSetting("low_cost_mode"))
    }
}
