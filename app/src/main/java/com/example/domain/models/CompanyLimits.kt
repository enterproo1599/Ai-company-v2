package com.example.domain.models

import com.example.data.providers.ModelPricingCatalog
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.SettingEntity
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.usecases.MeetingEngine
import com.example.domain.usecases.RiskBasedReviewEngine

/**
 * Editable system limits, autonomous execution gates, review thresholds, fallback pricing, and spend caps
 * persisted in Room `settings`.
 */
data class CompanyLimitsConfig(
    val concurrentTasks: Int = DagScheduler.DEFAULT_CONCURRENT_TASKS,
    val maxStepsPerTask: Int = AgentTurnLoop.DEFAULT_MAX_STEPS,
    val maxMeetingRounds: Int = MeetingEngine.DEFAULT_MAX_MEETING_ROUNDS,
    val defaultProjectBudgetUsd: Double = DEFAULT_PROJECT_BUDGET_USD,
    val perEmployeeBudgetUsd: Double = AgentTurnLoop.DEFAULT_PER_EMPLOYEE_CAP_USD,
    val perTaskBudgetUsd: Double = AgentTurnLoop.DEFAULT_PER_TASK_CAP_USD,
    val dailySpendCapUsd: Double = AgentTurnLoop.DEFAULT_DAILY_SPEND_CAP_USD,
    val maxReworkCycles: Int = RiskBasedReviewEngine.DEFAULT_REWORK_MAX,
    val autonomyLevel: AutonomyLevel = DEFAULT_AUTONOMY_LEVEL,
    val askQuestionsMode: AskQuestionsMode = DEFAULT_ASK_QUESTIONS_MODE,
    val autoApprovePlans: Boolean = DEFAULT_AUTO_APPROVE_PLANS,
    val planAutoApproveThresholdUsd: Double = DEFAULT_PLAN_AUTO_APPROVE_THRESHOLD_USD,
    val requireFinalSignOff: Boolean = DEFAULT_REQUIRE_FINAL_SIGNOFF,
    val reviewStrictness: ReviewStrictness = DEFAULT_REVIEW_STRICTNESS,
    val reviewPassAvgThreshold: Double = RiskBasedReviewEngine.DEFAULT_PASS_AVG_THRESHOLD,
    val reviewPassMinScore: Int = RiskBasedReviewEngine.DEFAULT_PASS_MIN_SCORE,
    val watchdogTimeoutMinutes: Int = DEFAULT_WATCHDOG_TIMEOUT_MINUTES,
    val notificationsEnabled: Boolean = DEFAULT_NOTIFICATIONS_ENABLED,
    val foregroundServiceEnabled: Boolean = DEFAULT_FOREGROUND_SERVICE_ENABLED,
    val companyPaused: Boolean = false,
    val biometricLockEnabled: Boolean = false,
    val budgetCapsEnabled: Boolean = DEFAULT_BUDGET_CAPS_ENABLED,
    val fallbackUnknownInPricePer1M: Double = ModelPricingCatalog.DEFAULT_FALLBACK_IN_PRICE_PER_1M,
    val fallbackUnknownOutPricePer1M: Double = ModelPricingCatalog.DEFAULT_FALLBACK_OUT_PRICE_PER_1M
) {
    companion object {
        const val KEY_PROJECT_BUDGET_USD = "limit_project_budget_usd"
        const val KEY_BIOMETRIC_LOCK = "biometric_lock_enabled"
        const val KEY_AUTONOMY_LEVEL = "autonomy_level"
        const val KEY_ASK_QUESTIONS_MODE = "ask_questions_mode"
        const val KEY_AUTO_APPROVE_PLANS = "auto_approve_plans"
        const val KEY_PLAN_AUTO_APPROVE_THRESHOLD_USD = "plan_auto_approve_threshold_usd"
        const val KEY_REQUIRE_FINAL_SIGNOFF = "require_final_signoff"
        const val KEY_REVIEW_STRICTNESS = "review_strictness"
        const val KEY_WATCHDOG_TIMEOUT_MINUTES = "watchdog_timeout_minutes"
        const val KEY_WATCHDOG_TIMEOUT_MS = "watchdog_timeout_ms_override"
        const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
        const val KEY_FOREGROUND_SERVICE_ENABLED = "foreground_service_enabled"
        const val KEY_BUDGET_CAPS_ENABLED = "budget_caps_enabled"

        const val DEFAULT_PROJECT_BUDGET_USD = 15.00
        val DEFAULT_AUTONOMY_LEVEL = AutonomyLevel.AUTONOMOUS
        val DEFAULT_ASK_QUESTIONS_MODE = AskQuestionsMode.BLOCKERS_ONLY
        const val DEFAULT_AUTO_APPROVE_PLANS = true
        const val DEFAULT_PLAN_AUTO_APPROVE_THRESHOLD_USD = 15.00
        const val DEFAULT_REQUIRE_FINAL_SIGNOFF = false
        val DEFAULT_REVIEW_STRICTNESS = ReviewStrictness.STANDARD
        const val DEFAULT_WATCHDOG_TIMEOUT_MINUTES = 10
        const val DEFAULT_NOTIFICATIONS_ENABLED = true
        const val DEFAULT_FOREGROUND_SERVICE_ENABLED = true
        const val DEFAULT_BUDGET_CAPS_ENABLED = true

        suspend fun load(storageDao: StorageDao): CompanyLimitsConfig {
            val autoApproveRaw = storageDao.getSetting(KEY_AUTO_APPROVE_PLANS)
            val autonomy = storageDao.getSetting(KEY_AUTONOMY_LEVEL)
                ?.let { raw -> AutonomyLevel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
                ?: DEFAULT_AUTONOMY_LEVEL
            val askMode = storageDao.getSetting(KEY_ASK_QUESTIONS_MODE)
                ?.let { raw -> AskQuestionsMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
                ?: DEFAULT_ASK_QUESTIONS_MODE
            val strictness = storageDao.getSetting(KEY_REVIEW_STRICTNESS)
                ?.let { raw -> ReviewStrictness.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } }
                ?: DEFAULT_REVIEW_STRICTNESS
            return CompanyLimitsConfig(
                concurrentTasks = storageDao.getSetting(DagScheduler.KEY_CONCURRENT_TASKS)
                    ?.toIntOrNull()?.coerceIn(1, 12) ?: DagScheduler.DEFAULT_CONCURRENT_TASKS,
                maxStepsPerTask = storageDao.getSetting(AgentTurnLoop.KEY_MAX_STEPS_PER_TASK)
                    ?.toIntOrNull()?.coerceIn(1, 60) ?: AgentTurnLoop.DEFAULT_MAX_STEPS,
                maxMeetingRounds = storageDao.getSetting(MeetingEngine.KEY_MAX_MEETING_ROUNDS)
                    ?.toIntOrNull()?.coerceIn(1, 10) ?: MeetingEngine.DEFAULT_MAX_MEETING_ROUNDS,
                defaultProjectBudgetUsd = storageDao.getSetting(KEY_PROJECT_BUDGET_USD)
                    ?.toDoubleOrNull()?.coerceAtLeast(0.05) ?: DEFAULT_PROJECT_BUDGET_USD,
                perEmployeeBudgetUsd = storageDao.getSetting(AgentTurnLoop.KEY_PER_EMPLOYEE_CAP_USD)
                    ?.toDoubleOrNull()?.coerceAtLeast(0.01) ?: AgentTurnLoop.DEFAULT_PER_EMPLOYEE_CAP_USD,
                perTaskBudgetUsd = storageDao.getSetting(AgentTurnLoop.KEY_PER_TASK_CAP_USD)
                    ?.toDoubleOrNull()?.coerceAtLeast(0.01) ?: AgentTurnLoop.DEFAULT_PER_TASK_CAP_USD,
                dailySpendCapUsd = storageDao.getSetting(AgentTurnLoop.KEY_DAILY_SPEND_CAP_USD)
                    ?.toDoubleOrNull()?.coerceAtLeast(0.05) ?: AgentTurnLoop.DEFAULT_DAILY_SPEND_CAP_USD,
                maxReworkCycles = storageDao.getSetting(RiskBasedReviewEngine.KEY_REWORK_MAX)
                    ?.toIntOrNull()?.coerceIn(1, 5) ?: RiskBasedReviewEngine.DEFAULT_REWORK_MAX,
                autonomyLevel = autonomy,
                askQuestionsMode = askMode,
                autoApprovePlans = autoApproveRaw?.let { it == "true" } ?: DEFAULT_AUTO_APPROVE_PLANS,
                planAutoApproveThresholdUsd = storageDao.getSetting(KEY_PLAN_AUTO_APPROVE_THRESHOLD_USD)
                    ?.toDoubleOrNull()?.coerceAtLeast(0.05) ?: DEFAULT_PLAN_AUTO_APPROVE_THRESHOLD_USD,
                requireFinalSignOff = storageDao.getSetting(KEY_REQUIRE_FINAL_SIGNOFF) == "true",
                reviewStrictness = strictness,
                reviewPassAvgThreshold = storageDao.getSetting(RiskBasedReviewEngine.KEY_REVIEW_PASS_AVG)
                    ?.toDoubleOrNull()?.coerceIn(5.0, 9.5) ?: RiskBasedReviewEngine.DEFAULT_PASS_AVG_THRESHOLD,
                reviewPassMinScore = storageDao.getSetting(RiskBasedReviewEngine.KEY_REVIEW_PASS_MIN)
                    ?.toIntOrNull()?.coerceIn(3, 9) ?: RiskBasedReviewEngine.DEFAULT_PASS_MIN_SCORE,
                watchdogTimeoutMinutes = storageDao.getSetting(KEY_WATCHDOG_TIMEOUT_MINUTES)
                    ?.toIntOrNull()?.coerceIn(1, 120) ?: DEFAULT_WATCHDOG_TIMEOUT_MINUTES,
                notificationsEnabled = storageDao.getSetting(KEY_NOTIFICATIONS_ENABLED) != "false",
                foregroundServiceEnabled = storageDao.getSetting(KEY_FOREGROUND_SERVICE_ENABLED) != "false",
                companyPaused = storageDao.getSetting(AgentTurnLoop.KEY_COMPANY_PAUSED) == "true",
                biometricLockEnabled = storageDao.getSetting(KEY_BIOMETRIC_LOCK) == "true",
                budgetCapsEnabled = storageDao.getSetting(KEY_BUDGET_CAPS_ENABLED) != "false",
                fallbackUnknownInPricePer1M = storageDao.getSetting(ModelPricingCatalog.KEY_DEFAULT_FALLBACK_IN_PRICE_1M)
                    ?.toDoubleOrNull()?.let { ModelPricingCatalog.sanitizePricePer1M(it) }?.takeIf { it > 0.0 }
                    ?: ModelPricingCatalog.DEFAULT_FALLBACK_IN_PRICE_PER_1M,
                fallbackUnknownOutPricePer1M = storageDao.getSetting(ModelPricingCatalog.KEY_DEFAULT_FALLBACK_OUT_PRICE_1M)
                    ?.toDoubleOrNull()?.let { ModelPricingCatalog.sanitizePricePer1M(it) }?.takeIf { it > 0.0 }
                    ?: ModelPricingCatalog.DEFAULT_FALLBACK_OUT_PRICE_PER_1M
            )
        }

        suspend fun saveLimits(storageDao: StorageDao, config: CompanyLimitsConfig) {
            storageDao.putSetting(SettingEntity(KEY_BUDGET_CAPS_ENABLED, config.budgetCapsEnabled.toString()))
            storageDao.putSetting(SettingEntity(KEY_AUTONOMY_LEVEL, config.autonomyLevel.name))
            storageDao.putSetting(SettingEntity(KEY_ASK_QUESTIONS_MODE, config.askQuestionsMode.name))
            storageDao.putSetting(
                SettingEntity(KEY_PLAN_AUTO_APPROVE_THRESHOLD_USD, config.planAutoApproveThresholdUsd.coerceAtLeast(0.05).toString())
            )
            storageDao.putSetting(SettingEntity(KEY_REVIEW_STRICTNESS, config.reviewStrictness.name))
            storageDao.putSetting(
                SettingEntity(KEY_WATCHDOG_TIMEOUT_MINUTES, config.watchdogTimeoutMinutes.coerceIn(1, 120).toString())
            )
            storageDao.putSetting(SettingEntity(KEY_NOTIFICATIONS_ENABLED, config.notificationsEnabled.toString()))
            storageDao.putSetting(SettingEntity(KEY_FOREGROUND_SERVICE_ENABLED, config.foregroundServiceEnabled.toString()))
            storageDao.putSetting(
                SettingEntity(DagScheduler.KEY_CONCURRENT_TASKS, config.concurrentTasks.coerceIn(1, 12).toString())
            )
            storageDao.putSetting(
                SettingEntity(AgentTurnLoop.KEY_MAX_STEPS_PER_TASK, config.maxStepsPerTask.coerceIn(1, 60).toString())
            )
            storageDao.putSetting(
                SettingEntity(MeetingEngine.KEY_MAX_MEETING_ROUNDS, config.maxMeetingRounds.coerceIn(1, 10).toString())
            )
            storageDao.putSetting(
                SettingEntity(KEY_PROJECT_BUDGET_USD, config.defaultProjectBudgetUsd.coerceAtLeast(0.05).toString())
            )
            storageDao.putSetting(
                SettingEntity(AgentTurnLoop.KEY_PER_EMPLOYEE_CAP_USD, config.perEmployeeBudgetUsd.coerceAtLeast(0.01).toString())
            )
            storageDao.putSetting(
                SettingEntity(AgentTurnLoop.KEY_PER_TASK_CAP_USD, config.perTaskBudgetUsd.coerceAtLeast(0.01).toString())
            )
            storageDao.putSetting(
                SettingEntity(AgentTurnLoop.KEY_DAILY_SPEND_CAP_USD, config.dailySpendCapUsd.coerceAtLeast(0.05).toString())
            )
            storageDao.putSetting(
                SettingEntity(RiskBasedReviewEngine.KEY_REWORK_MAX, config.maxReworkCycles.coerceIn(1, 5).toString())
            )
            storageDao.putSetting(
                SettingEntity(KEY_AUTO_APPROVE_PLANS, config.autoApprovePlans.toString())
            )
            storageDao.putSetting(
                SettingEntity(KEY_REQUIRE_FINAL_SIGNOFF, config.requireFinalSignOff.toString())
            )
            storageDao.putSetting(
                SettingEntity(RiskBasedReviewEngine.KEY_REVIEW_PASS_AVG, config.reviewPassAvgThreshold.coerceIn(5.0, 9.5).toString())
            )
            storageDao.putSetting(
                SettingEntity(RiskBasedReviewEngine.KEY_REVIEW_PASS_MIN, config.reviewPassMinScore.coerceIn(3, 9).toString())
            )
            val safeFallbackIn = ModelPricingCatalog.sanitizePricePer1M(config.fallbackUnknownInPricePer1M)
                .takeIf { it > 0.0 } ?: ModelPricingCatalog.DEFAULT_FALLBACK_IN_PRICE_PER_1M
            val safeFallbackOut = ModelPricingCatalog.sanitizePricePer1M(config.fallbackUnknownOutPricePer1M)
                .takeIf { it > 0.0 } ?: ModelPricingCatalog.DEFAULT_FALLBACK_OUT_PRICE_PER_1M
            storageDao.putSetting(
                SettingEntity(ModelPricingCatalog.KEY_DEFAULT_FALLBACK_IN_PRICE_1M, safeFallbackIn.toString())
            )
            storageDao.putSetting(
                SettingEntity(ModelPricingCatalog.KEY_DEFAULT_FALLBACK_OUT_PRICE_1M, safeFallbackOut.toString())
            )
        }
    }
}
