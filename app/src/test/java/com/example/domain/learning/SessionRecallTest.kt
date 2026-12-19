package com.example.domain.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.domain.engine.ContinuousLearningEngine
import com.example.domain.engine.HermesMemoryEngine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionRecallTest {

    private lateinit var db: AppDatabase
    private lateinit var memoryEngine: HermesMemoryEngine

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryEngine = HermesMemoryEngine(db, ContinuousLearningEngine(db))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun sessionFts_findsPhraseFromOldRun_andCachesFocusedSummary() = runTest {
        memoryEngine.indexSessionEntry(
            runId = "run_old_42",
            kind = "SUMMARY",
            title = "Alexandria supplier audit",
            content = "Negotiated 14% discount with Alexandria Maritime Logistics for Q3 shipments."
        )

        var llmCalls = 0
        val first = memoryEngine.searchSessionRecall(
            query = "Alexandria Maritime",
            summariser = { _, _ ->
                llmCalls++
                "Earlier audit negotiated a 14% Q3 discount with Alexandria Maritime Logistics."
            }
        )
        val second = memoryEngine.searchSessionRecall(
            query = "Alexandria Maritime",
            summariser = { _, _ ->
                llmCalls++
                "Should not be called again"
            }
        )

        assertTrue(first.contains("Alexandria"))
        assertTrue(first.contains("14%"))
        assertEquals(1, llmCalls)
        assertEquals(first, second)
    }

    @Test
    fun buildRecallBlock_returnsTopMatches_andRespectsDisableToggle() = runTest {
        memoryEngine.indexSessionEntry("r_prev", "SUMMARY", "Postgres migration", "Switched pooling to PgBouncer transaction mode")
        val block = memoryEngine.buildRecallBlockIfStrongMatch("configure PgBouncer pooling")
        assertTrue(block.contains("PgBouncer"))

        db.storageDao().putSetting(com.example.data.room.entity.SettingEntity(HermesMemoryEngine.KEY_SESSION_RECALL_ENABLED, "false"))
        val disabled = memoryEngine.buildRecallBlockIfStrongMatch("configure PgBouncer pooling")
        assertTrue(disabled.isBlank())
    }
}
