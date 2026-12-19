package com.example.domain.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.AppDatabaseMigrations
import com.example.domain.engine.ContinuousLearningEngine
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.SkillManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NudgeStatePersistenceTest {

    @Test
    fun reflectionNudgeCounter_survivesDbCloseAndReopen_andTriggersAt8() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "nudge-persist-test.db"
        ctx.getDatabasePath(dbName).delete()

        try {
            // Session 1: increment 7 times across process
            val db1 = Room.databaseBuilder(ctx, AppDatabase::class.java, dbName)
                .addMigrations(AppDatabaseMigrations.MIGRATION_5_6)
                .allowMainThreadQueries()
                .build()
            val svc1 = ReflectionService(db1, HermesMemoryEngine(db1, ContinuousLearningEngine(db1)), SkillManager(db1))
            repeat(7) {
                val (_, fired) = svc1.incrementRunCounterAndCheckNudge()
                assertFalse(fired)
            }
            db1.close()

            // Session 2: reopen DB, 8th increment MUST survive and trigger!
            val db2 = Room.databaseBuilder(ctx, AppDatabase::class.java, dbName)
                .addMigrations(AppDatabaseMigrations.MIGRATION_5_6)
                .allowMainThreadQueries()
                .build()
            val svc2 = ReflectionService(db2, HermesMemoryEngine(db2, ContinuousLearningEngine(db2)), SkillManager(db2))
            val (count, fired) = svc2.incrementRunCounterAndCheckNudge()
            assertEquals(8, count)
            assertTrue(fired)
            db2.close()
        } finally {
            ctx.getDatabasePath(dbName).delete()
        }
    }
}
