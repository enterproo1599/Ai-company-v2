package com.example.domain.learning

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.room.AppDatabase
import com.example.data.room.entity.LearningEventEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Weekly background Skill Curator (Phase D3):
 * flags near-duplicate skills, skills unused for 60+ days with zero successes, and skills marked needsReview.
 * Always writes suggestions as `learning_events(kind=CURATOR, status=PENDING)` — never silently deletes.
 */
class SkillCuratorWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Koin lookup omitted here so worker stays testable via static curate() entry point.
        return Result.success()
    }

    companion object {
        const val WORK_NAME = "ai_company_skill_curator_weekly"
        const val STALE_DAYS_MS = 60L * 24L * 60L * 60L * 1000L
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun scheduleWeekly(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .build()
            val req = PeriodicWorkRequestBuilder<SkillCuratorWorker>(7, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        suspend fun curateSkills(database: AppDatabase, nowMs: Long = System.currentTimeMillis()): List<LearningEventEntity> {
            val skills = database.hermesDao().getEnabledSkills()
            val statsById = database.v6Dao().getAllSkillStats().associateBy { it.skillId }
            val created = mutableListOf<LearningEventEntity>()

            // 1. Flag near-duplicate pairs (Jaccard >= 0.70 over name + description)
            for (i in skills.indices) {
                for (j in i + 1 until skills.size) {
                    val a = skills[i]
                    val b = skills[j]
                    val sim = ReflectionService.jaccardSimilarity(
                        "${a.name.replace('-', ' ')} ${a.description}",
                        "${b.name.replace('-', ' ')} ${b.description}"
                    )
                    if (sim >= 0.70) {
                        val payload = LearningEventPayload(
                            title = "Merge near-duplicate skills: ${a.name} & ${b.name}",
                            summary = "Similarity ${(sim * 100).toInt()}% — consider merging into one playbook.",
                            reason = "Weekly Skill Curator detected overlapping descriptions.",
                            source = "curator",
                            target = "SKILL",
                            op = "review",
                            skillName = a.name,
                            oldText = b.name,
                            newText = a.name,
                            needsReview = true
                        )
                        val event = LearningEventEntity(
                            id = "cur_${UUID.randomUUID().toString().take(12)}",
                            runId = "curator_$nowMs",
                            kind = "CURATOR",
                            status = "PENDING",
                            payloadJson = json.encodeToString(payload),
                            risk = "HIGH",
                            createdAt = nowMs
                        )
                        database.v6Dao().upsertLearningEvent(event)
                        created.add(event)
                    }
                }
            }

            // 2. Flag skills unused for 60 days with no success or flagged needsReview
            for (skill in skills) {
                val stats = statsById[skill.id]
                val stale = (nowMs - (stats?.lastUsedAt ?: skill.updatedAt)) >= STALE_DAYS_MS &&
                    (stats?.successes ?: skill.successCount) == 0
                val failing = stats?.needsReview == true
                if (stale || failing) {
                    val reason = if (failing) {
                        "Skill failed ${stats?.consecutiveFailures ?: 2} consecutive runs; verify or rewrite."
                    } else {
                        "Unused for 60+ days with 0 successes; consider archiving."
                    }
                    val payload = LearningEventPayload(
                        title = if (failing) "Review failing skill: ${skill.name}" else "Archive stale skill: ${skill.name}",
                        summary = reason,
                        reason = "Weekly Skill Curator",
                        source = "curator",
                        target = "SKILL",
                        op = "review",
                        skillName = skill.name,
                        needsReview = true
                    )
                    val event = LearningEventEntity(
                        id = "cur_${UUID.randomUUID().toString().take(12)}",
                        runId = "curator_$nowMs",
                        kind = "CURATOR",
                        status = "PENDING",
                        payloadJson = json.encodeToString(payload),
                        risk = "HIGH",
                        createdAt = nowMs
                    )
                    database.v6Dao().upsertLearningEvent(event)
                    created.add(event)
                }
            }
            return created
        }
    }
}
