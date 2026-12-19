package com.example.data.room

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.repositories.SettingsRepositoryImpl
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.KnowledgeChunkEntity
import com.example.data.room.entity.KnowledgeDocEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.domain.models.EmployeeStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppDatabaseMigrationTest {

    @Test
    fun migrate1To2_preservesDataAndPassesRoomSchemaValidation() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration-test-v1-to-v2.db"
        context.getDatabasePath(dbName).delete()

        val schemaStream = javaClass.classLoader!!
            .getResourceAsStream("com.example.data.room.AppDatabase/1.json")
        assertNotNull("Expected exported v1 schema 1.json in test resources", schemaStream)
        val schemaJson = Json.parseToJsonElement(schemaStream!!.bufferedReader().readText()).jsonObject
        val dbObj = schemaJson["database"]!!.jsonObject
        val entities = dbObj["entities"]!!.jsonArray

        // Build exact v1 database from Room-exported 1.json
        val v1OpenHelper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        entities.forEach { entityEl ->
                            val entityObj = entityEl.jsonObject
                            val tableName = entityObj["tableName"]!!.jsonPrimitive.content
                            val createSql = entityObj["createSql"]!!.jsonPrimitive.content
                                .replace("\${TABLE_NAME}", tableName)
                            db.execSQL(createSql)
                            entityObj["indices"]?.jsonArray?.forEach { idxEl ->
                                val idxObj = idxEl.jsonObject
                                val idxSql = idxObj["createSql"]!!.jsonPrimitive.content
                                    .replace("\${TABLE_NAME}", tableName)
                                db.execSQL(idxSql)
                            }
                            entityObj["contentSyncTriggers"]?.jsonArray?.forEach { trigEl ->
                                db.execSQL(trigEl.jsonPrimitive.content)
                            }
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        v1OpenHelper.writableDatabase.apply {
            execSQL(
                """
                INSERT INTO providers (id, type, name, baseUrl, keyAlias, enabled)
                VALUES ('p1', 'OPENAI', 'OpenAI Primary', 'https://api.openai.com', 'alias_p1', 1)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO settings (`key`, value)
                VALUES ('app_language', 'en')
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO audit_logs (id, actor, action, detail, createdAt)
                VALUES ('a1', 'chairman', 'INIT', 'Created provider', 1000)
                """.trimIndent()
            )
            close()
        }
        v1OpenHelper.close()

        // Open with Room v3 + MIGRATION_1_2 + MIGRATION_2_3; Room validates every table, column, FK, index, and FTS4 table.
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabaseMigrations.MIGRATION_1_2, AppDatabaseMigrations.MIGRATION_2_3, AppDatabaseMigrations.MIGRATION_3_4, AppDatabaseMigrations.MIGRATION_4_5, AppDatabaseMigrations.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()

        val provider = migratedDb.providerDao().getProvider("p1")
        assertNotNull(provider)
        assertEquals("OpenAI Primary", provider!!.name)
        assertEquals(0L, provider.createdAt)

        val lang = migratedDb.storageDao().getSetting("app_language")
        assertEquals("en", lang)

        val logs = migratedDb.storageDao().observeAuditLogs().first()
        assertTrue(logs.any { it.id == "a1" })

        migratedDb.close()
        context.getDatabasePath(dbName).delete()
    }

    @Test
    fun settingsAndFtsQueries_surviveCloseAndReopen() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath("persistence-test.db")
        dbFile.delete()

        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, "persistence-test.db")
            .addMigrations(AppDatabaseMigrations.MIGRATION_1_2, AppDatabaseMigrations.MIGRATION_2_3, AppDatabaseMigrations.MIGRATION_3_4, AppDatabaseMigrations.MIGRATION_4_5, AppDatabaseMigrations.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()

        val repo1 = SettingsRepositoryImpl(db1.storageDao())
        repo1.setLanguage(AppLanguage.EN)
        repo1.setThemeMode(AppThemeMode.LIGHT)

        db1.organizationDao().upsertDepartments(
            listOf(
                DepartmentEntity(
                    id = "dept_exec",
                    name = "Executive Office",
                    nameAr = "المكتب التنفيذي",
                    charter = "Lead company",
                    kpis = "Delivery quality"
                )
            )
        )
        db1.organizationDao().upsertEmployees(
            listOf(
                EmployeeEntity(
                    id = "emp_ceo",
                    departmentId = "dept_exec",
                    name = "Tariq",
                    nameAr = "طارق",
                    avatarSeed = "ceo",
                    title = "CEO",
                    titleAr = "المدير التنفيذي",
                    bio = "Executive leader",
                    experienceYears = 15,
                    expertiseJson = "[]",
                    personality = "Decisive",
                    commStyle = "Concise",
                    authority = "Sign off",
                    allowedToolsJson = "[]",
                    rolePrompt = "CEO prompt",
                    status = EmployeeStatus.ACTIVE
                )
            )
        )
        db1.organizationDao().insertMemory(
            EmployeeMemoryEntity(
                employeeId = "emp_ceo",
                kind = "lesson",
                content = "Always verify budget cap before locking plan",
                createdAt = 12345L
            )
        )
        db1.storageDao().insertKnowledgeDoc(
            KnowledgeDocEntity(
                id = "doc_1",
                title = "Security Policy",
                path = "/kb/sec.md",
                createdAt = 100L
            )
        )
        db1.storageDao().insertKnowledgeChunks(
            listOf(
                KnowledgeChunkEntity(
                    docId = "doc_1",
                    chunkIndex = 0,
                    text = "API keys must remain encrypted inside Keystore"
                )
            )
        )
        db1.close()

        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, "persistence-test.db")
            .addMigrations(AppDatabaseMigrations.MIGRATION_1_2, AppDatabaseMigrations.MIGRATION_2_3, AppDatabaseMigrations.MIGRATION_3_4, AppDatabaseMigrations.MIGRATION_4_5, AppDatabaseMigrations.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()

        val repo2 = SettingsRepositoryImpl(db2.storageDao())
        assertEquals(AppLanguage.EN, repo2.language.first())
        assertEquals(AppThemeMode.LIGHT, repo2.themeMode.first())

        val memMatches = db2.organizationDao().searchEmployeeMemory("emp_ceo", "budget")
        assertEquals(1, memMatches.size)

        val kbMatches = db2.storageDao().searchKnowledgeChunks("Keystore")
        assertEquals(1, kbMatches.size)
        db2.close()
        dbFile.delete()
    }

    @Test
    fun hermesV4TablesAndSessionFtsTriggers_workAcrossReopen() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "hermes-v4-fts-test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.delete()

        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabaseMigrations.MIGRATION_1_2, AppDatabaseMigrations.MIGRATION_2_3, AppDatabaseMigrations.MIGRATION_3_4, AppDatabaseMigrations.MIGRATION_4_5, AppDatabaseMigrations.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()

        db1.collaborationDao().insertMessage(
            com.example.data.room.entity.MessageEntity(
                id = "msg_fts_1",
                scope = com.example.domain.models.MessageScope.OPS,
                scopeId = "proj_alpha",
                authorId = "emp_ceo",
                content = "Decided to target Q4 enterprise expansion in Riyadh with 18% margin.",
                createdAt = 5000L
            )
        )
        db1.hermesDao().upsertSkill(
            com.example.data.room.entity.SkillEntity(
                id = "skill_1",
                name = "enterprise-pricing",
                description = "Enterprise pricing checklist",
                category = "finance",
                markdownBody = "# Pricing\n1. Check margin >= 18%",
                tagsJson = "[\"pricing\"]",
                enabled = true,
                usageCount = 1,
                successCount = 1,
                originTaskId = "t_init",
                updatedAt = 5000L
            )
        )
        db1.close()

        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabaseMigrations.MIGRATION_1_2, AppDatabaseMigrations.MIGRATION_2_3, AppDatabaseMigrations.MIGRATION_3_4, AppDatabaseMigrations.MIGRATION_4_5, AppDatabaseMigrations.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()

        val ftsHits = db2.hermesDao().searchSessionMessagesFts("Riyadh", 10)
        assertEquals(1, ftsHits.size)
        assertEquals("msg_fts_1", ftsHits.first().id)

        val skill = db2.hermesDao().getSkillByName("enterprise-pricing")
        assertNotNull(skill)
        assertEquals("finance", skill!!.category)
        db2.close()
        dbFile.delete()
    }

    @Test
    fun v5Tables_todosCheckpointsViolationsAndKanban_persistAcrossReopen() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "agent-v5-test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.delete()

        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabaseMigrations.MIGRATION_1_2,
                AppDatabaseMigrations.MIGRATION_2_3,
                AppDatabaseMigrations.MIGRATION_3_4,
                AppDatabaseMigrations.MIGRATION_4_5,
                AppDatabaseMigrations.MIGRATION_5_6
            )
            .allowMainThreadQueries()
            .build()

        val now = System.currentTimeMillis()
        db1.agentV5Dao().upsertTodos(
            listOf(
                com.example.data.room.entity.AgentTodoEntity(
                    id = "solo:r1:t1",
                    scopeKey = "solo:r1",
                    itemId = "t1",
                    text = "Generate CSV 1..100",
                    status = "in_progress",
                    sortOrder = 0,
                    updatedAt = now
                )
            )
        )
        db1.agentV5Dao().upsertCheckpoint(
            com.example.data.room.entity.RunCheckpointEntity(
                id = "cp_1",
                mode = "SOLO",
                employeeId = "emp_ceo",
                goal = "Build report",
                historyJson = "[]",
                traceJson = "[]",
                stepReached = 12,
                pauseReason = "Step limit",
                createdAt = now,
                updatedAt = now
            )
        )
        db1.agentV5Dao().insertViolation(
            com.example.data.room.entity.RuleViolationEntity(
                id = "v_1",
                runId = "r1",
                employeeId = "emp_ceo",
                hookStage = "STOP",
                ruleKey = "completion_gate_failed",
                detail = "Missing file",
                createdAt = now
            )
        )
        db1.agentV5Dao().upsertKanbanCard(
            com.example.data.room.entity.KanbanCardEntity(
                id = "card_1",
                projectId = "global",
                title = "Audit tools",
                column = "IN_PROGRESS",
                updatedAt = now,
                createdAt = now
            )
        )
        db1.close()

        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabaseMigrations.MIGRATION_1_2,
                AppDatabaseMigrations.MIGRATION_2_3,
                AppDatabaseMigrations.MIGRATION_3_4,
                AppDatabaseMigrations.MIGRATION_4_5,
                AppDatabaseMigrations.MIGRATION_5_6
            )
            .allowMainThreadQueries()
            .build()

        assertEquals(1, db2.agentV5Dao().getTodos("solo:r1").size)
        assertEquals(12, db2.agentV5Dao().getCheckpoint("cp_1")?.stepReached)
        assertEquals(1, db2.agentV5Dao().countViolationsForRun("r1"))
        assertEquals("Audit tools", db2.agentV5Dao().getKanbanCard("card_1")?.title)
        db2.close()
        dbFile.delete()
    }

    @Test
    fun migrate5To6_preservesV5Rows_appliesDefaults_andPopulatesSessionFts() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration-test-v5-to-v6.db"
        context.getDatabasePath(dbName).delete()

        val schemaStream = javaClass.classLoader!!
            .getResourceAsStream("com.example.data.room.AppDatabase/5.json")
        assertNotNull("Expected exported v5 schema 5.json in test resources", schemaStream)
        val schemaJson = Json.parseToJsonElement(schemaStream!!.bufferedReader().readText()).jsonObject
        val entities = schemaJson["database"]!!.jsonObject["entities"]!!.jsonArray

        val v5OpenHelper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        entities.forEach { entityEl ->
                            val entityObj = entityEl.jsonObject
                            val tableName = entityObj["tableName"]!!.jsonPrimitive.content
                            val createSql = entityObj["createSql"]!!.jsonPrimitive.content
                                .replace("\${TABLE_NAME}", tableName)
                            db.execSQL(createSql)
                            entityObj["indices"]?.jsonArray?.forEach { idxEl ->
                                val idxSql = idxEl.jsonObject["createSql"]!!.jsonPrimitive.content
                                    .replace("\${TABLE_NAME}", tableName)
                                db.execSQL(idxSql)
                            }
                            entityObj["contentSyncTriggers"]?.jsonArray?.forEach { trigEl ->
                                db.execSQL(trigEl.jsonPrimitive.content)
                            }
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        v5OpenHelper.writableDatabase.apply {
            execSQL("INSERT INTO departments (id, name, nameAr, charter, kpis) VALUES ('d1', 'Exec', 'التنفيذي', 'Lead', 'OK')")
            execSQL(
                """
                INSERT INTO employees (
                    id, departmentId, name, nameAr, avatarSeed, title, titleAr, bio, experienceYears,
                    expertiseJson, personality, commStyle, authority, allowedToolsJson, temperature, rolePrompt, status
                ) VALUES (
                    'e1', 'd1', 'Tariq', 'طارق', 'seed', 'CEO', 'المدير', 'Bio', 10,
                    '[]', 'Calm', 'Brief', 'All', '[]', 0.4, 'Lead', 'ACTIVE'
                )
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO messages (id, scope, scopeId, authorId, content, createdAt)
                VALUES ('m1', 'OPS', 'proj_jeddah', 'e1', 'Approved Jeddah logistics rollout budget 95000 SAR', 1000)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO run_checkpoints (
                    id, mode, employeeId, goal, acceptanceCriteria, historyJson, traceJson, stateBlock,
                    stepReached, totalInTokens, totalOutTokens, totalCostUsd, pauseReason, status, createdAt, updatedAt
                ) VALUES (
                    'cp_v5', 'SOLO', 'e1', 'Check rollout', '', '[]', '[]', '', 4, 100, 50, 0.01, 'Pause', 'PAUSED', 1000, 1000
                )
                """.trimIndent()
            )
            close()
        }
        v5OpenHelper.close()

        val db6 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabaseMigrations.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()

        val emp = db6.organizationDao().getEmployee("e1")
        assertNotNull(emp)
        assertEquals("NATIVE", emp!!.engine)
        assertEquals(false, emp.hermesTrusted)

        val cp = db6.agentV5Dao().getCheckpoint("cp_v5")
        assertNotNull(cp)
        assertEquals("NATIVE", cp!!.engine)
        assertEquals(0, cp.compactions)
        assertEquals(0, cp.cacheReadTokens)

        // FTS4 backfilled from messages during MIGRATION_5_6
        val ftsHits = db6.v6Dao().searchSessionFts("Jeddah*", 5)
        assertEquals(1, ftsHits.size)
        assertTrue(ftsHits.first().content.contains("95000"))

        // Verify new v6 tables work
        db6.v6Dao().upsertNudgeState(com.example.data.room.entity.NudgeStateEntity("reflection_completed_runs", 3, 2000L))
        assertEquals(3, db6.v6Dao().getNudgeState("reflection_completed_runs")?.counter)

        db6.close()
        context.getDatabasePath(dbName).delete()
    }
}
