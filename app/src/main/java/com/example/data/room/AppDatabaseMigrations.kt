package com.example.data.room

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object AppDatabaseMigrations {
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE providers ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_createdAt` ON `audit_logs` (`createdAt`)")
        }
    }

    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `learning_telemetry_events` (
                    `id` TEXT NOT NULL,
                    `providerId` TEXT NOT NULL,
                    `modelId` TEXT NOT NULL,
                    `taskType` TEXT NOT NULL,
                    `roleClass` TEXT NOT NULL,
                    `latencyMs` INTEGER NOT NULL,
                    `success` INTEGER NOT NULL,
                    `reviewScore` REAL NOT NULL,
                    `costUsd` REAL NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `learned_adaptation_rules` (
                    `id` TEXT NOT NULL,
                    `scopeKey` TEXT NOT NULL,
                    `ruleType` TEXT NOT NULL,
                    `ruleKey` TEXT NOT NULL,
                    `ruleValueJson` TEXT NOT NULL,
                    `observationCount` INTEGER NOT NULL,
                    `confidence` REAL NOT NULL,
                    `enabled` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
        }
    }

    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `skills` (
                    `id` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `tagsJson` TEXT NOT NULL,
                    `version` TEXT NOT NULL,
                    `markdownBody` TEXT NOT NULL,
                    `originTaskId` TEXT,
                    `usageCount` INTEGER NOT NULL,
                    `successCount` INTEGER NOT NULL,
                    `enabled` INTEGER NOT NULL,
                    `trusted` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_skills_name` ON `skills` (`name`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_skills_category` ON `skills` (`category`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_skills_enabled` ON `skills` (`enabled`)")

            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `session_messages_fts` USING FTS4(`content` TEXT NOT NULL, content=`messages`)")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_session_messages_fts_BEFORE_UPDATE BEFORE UPDATE ON `messages` BEGIN DELETE FROM `session_messages_fts` WHERE `docid`=OLD.`rowid`; END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_session_messages_fts_BEFORE_DELETE BEFORE DELETE ON `messages` BEGIN DELETE FROM `session_messages_fts` WHERE `docid`=OLD.`rowid`; END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_session_messages_fts_AFTER_UPDATE AFTER UPDATE ON `messages` BEGIN INSERT INTO `session_messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_session_messages_fts_AFTER_INSERT AFTER INSERT ON `messages` BEGIN INSERT INTO `session_messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END")
            db.execSQL("INSERT INTO `session_messages_fts`(`session_messages_fts`) VALUES('rebuild')")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `automations` (
                    `id` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `prompt` TEXT NOT NULL,
                    `scheduleKind` TEXT NOT NULL,
                    `intervalHours` INTEGER NOT NULL,
                    `deliveryTarget` TEXT NOT NULL,
                    `targetEmployeeId` TEXT,
                    `modelPin` TEXT,
                    `budgetCapUsd` REAL NOT NULL,
                    `enabled` INTEGER NOT NULL,
                    `lastRunAt` INTEGER,
                    `nextRunAt` INTEGER NOT NULL,
                    `lastStatus` TEXT NOT NULL,
                    `lastResultPreview` TEXT,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_automations_enabled_nextRunAt` ON `automations` (`enabled`, `nextRunAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `automation_runs` (
                    `id` TEXT NOT NULL,
                    `automationId` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `summary` TEXT NOT NULL,
                    `deliveryStatus` TEXT NOT NULL,
                    `costUsd` REAL NOT NULL,
                    `startedAt` INTEGER NOT NULL,
                    `finishedAt` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_runs_automationId_startedAt` ON `automation_runs` (`automationId`, `startedAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `mcp_servers` (
                    `id` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `url` TEXT NOT NULL,
                    `transport` TEXT NOT NULL,
                    `authKeyAlias` TEXT,
                    `enabled` INTEGER NOT NULL,
                    `discoveredToolsJson` TEXT NOT NULL,
                    `lastStatus` TEXT NOT NULL,
                    `lastCheckedAt` INTEGER,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_mcp_servers_enabled` ON `mcp_servers` (`enabled`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `mounted_folders` (
                    `id` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `treeUri` TEXT NOT NULL,
                    `readOnly` INTEGER NOT NULL,
                    `addedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `operation_events` (
                    `id` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `projectId` TEXT,
                    `taskId` TEXT,
                    `employeeId` TEXT,
                    `title` TEXT NOT NULL,
                    `detail` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_events_createdAt` ON `operation_events` (`createdAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_events_category` ON `operation_events` (`category`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_events_projectId` ON `operation_events` (`projectId`)")
        }
    }

    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `agent_todos` (
                    `id` TEXT NOT NULL,
                    `scopeKey` TEXT NOT NULL,
                    `itemId` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `note` TEXT,
                    `sortOrder` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_todos_scopeKey` ON `agent_todos` (`scopeKey`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_todos_scopeKey_sortOrder` ON `agent_todos` (`scopeKey`, `sortOrder`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `run_checkpoints` (
                    `id` TEXT NOT NULL,
                    `mode` TEXT NOT NULL,
                    `employeeId` TEXT NOT NULL,
                    `projectId` TEXT,
                    `taskId` TEXT,
                    `goal` TEXT NOT NULL,
                    `acceptanceCriteria` TEXT NOT NULL,
                    `historyJson` TEXT NOT NULL,
                    `traceJson` TEXT NOT NULL,
                    `stateBlock` TEXT NOT NULL,
                    `stepReached` INTEGER NOT NULL,
                    `totalInTokens` INTEGER NOT NULL,
                    `totalOutTokens` INTEGER NOT NULL,
                    `totalCostUsd` REAL NOT NULL,
                    `pauseReason` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_run_checkpoints_employeeId` ON `run_checkpoints` (`employeeId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_run_checkpoints_projectId` ON `run_checkpoints` (`projectId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_run_checkpoints_status_updatedAt` ON `run_checkpoints` (`status`, `updatedAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `rule_violations` (
                    `id` TEXT NOT NULL,
                    `runId` TEXT NOT NULL,
                    `projectId` TEXT,
                    `taskId` TEXT,
                    `employeeId` TEXT NOT NULL,
                    `hookStage` TEXT NOT NULL,
                    `ruleKey` TEXT NOT NULL,
                    `detail` TEXT NOT NULL,
                    `severity` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_rule_violations_runId` ON `rule_violations` (`runId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_rule_violations_projectId` ON `rule_violations` (`projectId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_rule_violations_createdAt` ON `rule_violations` (`createdAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `self_test_runs` (
                    `id` TEXT NOT NULL,
                    `suiteName` TEXT NOT NULL,
                    `passedCount` INTEGER NOT NULL,
                    `failedCount` INTEGER NOT NULL,
                    `totalCostUsd` REAL NOT NULL,
                    `avgSteps` REAL NOT NULL,
                    `avgDurationMs` INTEGER NOT NULL,
                    `resultsJson` TEXT NOT NULL,
                    `startedAt` INTEGER NOT NULL,
                    `finishedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_self_test_runs_startedAt` ON `self_test_runs` (`startedAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `kanban_cards` (
                    `id` TEXT NOT NULL,
                    `projectId` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `column` TEXT NOT NULL,
                    `assigneeEmployeeId` TEXT,
                    `priority` TEXT NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_kanban_cards_projectId_column` ON `kanban_cards` (`projectId`, `column`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_kanban_cards_updatedAt` ON `kanban_cards` (`updatedAt`)")
        }
    }

    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Alter existing tables (defaults preserve all v5 rows cleanly)
            db.execSQL("ALTER TABLE `employees` ADD COLUMN `engine` TEXT NOT NULL DEFAULT 'NATIVE'")
            db.execSQL("ALTER TABLE `employees` ADD COLUMN `engineRef` TEXT")
            db.execSQL("ALTER TABLE `employees` ADD COLUMN `hermesTrusted` INTEGER NOT NULL DEFAULT 0")

            db.execSQL("ALTER TABLE `run_checkpoints` ADD COLUMN `engine` TEXT NOT NULL DEFAULT 'NATIVE'")
            db.execSQL("ALTER TABLE `run_checkpoints` ADD COLUMN `tracePath` TEXT")
            db.execSQL("ALTER TABLE `run_checkpoints` ADD COLUMN `cacheReadTokens` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `run_checkpoints` ADD COLUMN `cacheWriteTokens` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `run_checkpoints` ADD COLUMN `compactions` INTEGER NOT NULL DEFAULT 0")

            // Learning Inbox events
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `learning_events` (
                    `id` TEXT NOT NULL,
                    `runId` TEXT NOT NULL,
                    `kind` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `payloadJson` TEXT NOT NULL,
                    `risk` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `appliedAt` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_learning_events_status` ON `learning_events` (`status`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_learning_events_runId` ON `learning_events` (`runId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_learning_events_kind_status` ON `learning_events` (`kind`, `status`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_learning_events_createdAt` ON `learning_events` (`createdAt`)")

            // Skill versions & stats
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `skill_versions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `skillId` TEXT NOT NULL,
                    `version` TEXT NOT NULL,
                    `body` TEXT NOT NULL,
                    `changeNote` TEXT NOT NULL,
                    `createdBy` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_skill_versions_skillId_createdAt` ON `skill_versions` (`skillId`, `createdAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `skill_stats` (
                    `skillId` TEXT NOT NULL,
                    `uses` INTEGER NOT NULL,
                    `successes` INTEGER NOT NULL,
                    `failures` INTEGER NOT NULL,
                    `consecutiveFailures` INTEGER NOT NULL,
                    `lastUsedAt` INTEGER NOT NULL,
                    `needsReview` INTEGER NOT NULL,
                    PRIMARY KEY(`skillId`)
                )
                """.trimIndent()
            )

            // Persisted reflection nudge counter
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `nudge_state` (
                    `key` TEXT NOT NULL,
                    `counter` INTEGER NOT NULL,
                    `lastAt` INTEGER NOT NULL,
                    PRIMARY KEY(`key`)
                )
                """.trimIndent()
            )

            // Standalone FTS4 index for cross-session recall (messages + run summaries)
            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS `session_fts` USING FTS4(`runId` TEXT NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `createdAtIso` TEXT NOT NULL)"
            )
            db.execSQL(
                "INSERT INTO `session_fts` (`runId`, `kind`, `title`, `content`, `createdAtIso`) SELECT `scopeId`, 'MESSAGE', `authorId`, `content`, CAST(`createdAt` AS TEXT) FROM `messages`"
            )

            // Eval runs & model reliability
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `eval_runs` (
                    `id` TEXT NOT NULL,
                    `scenarioId` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `providerId` TEXT NOT NULL,
                    `modelId` TEXT NOT NULL,
                    `passed` INTEGER NOT NULL,
                    `steps` INTEGER NOT NULL,
                    `toolCalls` INTEGER NOT NULL,
                    `toolParseFailures` INTEGER NOT NULL,
                    `compactions` INTEGER NOT NULL,
                    `costUsd` REAL NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `checksJson` TEXT NOT NULL,
                    `skippedReason` TEXT,
                    `tracePath` TEXT,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_eval_runs_scenarioId` ON `eval_runs` (`scenarioId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_eval_runs_modelId` ON `eval_runs` (`modelId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_eval_runs_createdAt` ON `eval_runs` (`createdAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `model_reliability` (
                    `id` TEXT NOT NULL,
                    `providerId` TEXT NOT NULL,
                    `modelId` TEXT NOT NULL,
                    `filesCodePassRate` REAL,
                    `nativeToolSuccessRate` REAL,
                    `repairRate` REAL,
                    `totalEvalRuns` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_model_reliability_providerId_modelId` ON `model_reliability` (`providerId`, `modelId`)")

            // Runtime facts cache
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `runtime_facts` (
                    `backend` TEXT NOT NULL,
                    `os` TEXT NOT NULL,
                    `pythonVersion` TEXT,
                    `nodeVersion` TEXT,
                    `gitVersion` TEXT,
                    `pipVersion` TEXT,
                    `diskFreeMb` INTEGER,
                    `sidecarVersion` TEXT,
                    `internetOk` INTEGER NOT NULL,
                    `probedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`backend`)
                )
                """.trimIndent()
            )

            // Hermes servers (for Phase G)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `hermes_servers` (
                    `id` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `baseUrl` TEXT NOT NULL,
                    `tokenKeyAlias` TEXT,
                    `enabled` INTEGER NOT NULL,
                    `lastStatus` TEXT NOT NULL,
                    `lastCheckedAt` INTEGER,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_hermes_servers_enabled` ON `hermes_servers` (`enabled`)")

            // Telegram inbound state (for Phase I)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `telegram_state` (
                    `id` TEXT NOT NULL,
                    `enabled` INTEGER NOT NULL,
                    `lastOffset` INTEGER NOT NULL,
                    `allowlistedChatIdsJson` TEXT NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
        }
    }
}
