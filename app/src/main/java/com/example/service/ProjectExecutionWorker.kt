package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.room.AppDatabase
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.models.ProjectStatus
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * WorkManager worker executing or resuming locked EXECUTING projects reliably after
 * Android 15 dataSync foreground service timeouts, background launch restrictions, or process restart.
 */
class ProjectExecutionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params), KoinComponent {

    private val database: AppDatabase by inject()
    private val dagScheduler: DagScheduler by inject()

    companion object {
        const val KEY_PROJECT_ID = "project_id"
        private const val UNIQUE_WORK_PREFIX = "ai_company_exec_"

        fun workName(projectId: String?): String =
            if (projectId.isNullOrBlank()) "${UNIQUE_WORK_PREFIX}all" else "$UNIQUE_WORK_PREFIX$projectId"

        fun enqueue(context: Context, projectId: String? = null) {
            val data = Data.Builder().apply {
                if (!projectId.isNullOrBlank()) putString(KEY_PROJECT_ID, projectId)
            }.build()
            val request = OneTimeWorkRequestBuilder<ProjectExecutionWorker>()
                .setInputData(data)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                workName(projectId),
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context, projectId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(projectId))
        }
    }

    override suspend fun doWork(): Result {
        val companyPaused = database.storageDao().getSetting(AgentTurnLoop.KEY_COMPANY_PAUSED) == "true"
        if (companyPaused) return Result.success()

        val requestedId = inputData.getString(KEY_PROJECT_ID)
        val targets = if (!requestedId.isNullOrBlank()) {
            listOfNotNull(database.projectDao().getProject(requestedId))
        } else {
            database.projectDao().getProjectsByStatus(ProjectStatus.EXECUTING)
        }

        var hadError = false
        for (project in targets) {
            if (project.planLocked && project.status == ProjectStatus.EXECUTING) {
                runCatching {
                    dagScheduler.runProjectUntilSettled(project.id)
                }.onFailure {
                    hadError = true
                }
            }
        }
        return if (hadError && runAttemptCount < 3) Result.retry() else Result.success()
    }
}
