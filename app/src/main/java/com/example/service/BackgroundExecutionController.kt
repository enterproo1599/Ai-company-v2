package com.example.service

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.domain.engine.DagScheduler
import java.util.UUID

/**
 * Coordinates launching project execution via the Android 15 compliant `dataSync` ForegroundService
 * when allowed, gracefully falling back to WorkManager on `ForegroundServiceStartNotAllowedException`.
 */
class BackgroundExecutionController(
    private val context: Context,
    private val database: AppDatabase,
    private val dagScheduler: DagScheduler,
    private val notificationHelper: NotificationHelper
) {
    suspend fun startProjectExecution(projectId: String) {
        try {
            val intent = AiCompanyForegroundService.startIntent(context, projectId)
            ContextCompat.startForegroundService(context, intent)
        } catch (ex: Throwable) {
            val isStartRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ex is ForegroundServiceStartNotAllowedException
            val detail = if (isStartRestricted) {
                "Foreground service start restricted in background; handed off $projectId to WorkManager."
            } else {
                "Foreground service unavailable (${ex.message ?: ex.javaClass.simpleName}); running via WorkManager."
            }
            runCatching {
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "system",
                        action = "WORKMANAGER_FALLBACK",
                        detail = detail,
                        createdAt = System.currentTimeMillis()
                    )
                )
            }
            notificationHelper.notifyExecutionTimeout(projectId, detail)
            runCatching {
                ProjectExecutionWorker.enqueue(context, projectId)
            }.onFailure {
                // Unit test or non-WorkManager fallback
                dagScheduler.launchProjectExecution(projectId)
            }
        }
    }

    suspend fun stopOrPauseProjectExecution(projectId: String) {
        runCatching {
            ProjectExecutionWorker.cancel(context, projectId)
        }
        runCatching {
            context.startService(AiCompanyForegroundService.stopIntent(context, projectId))
        }
        dagScheduler.cancelProjectExecutionJob(projectId)
    }
}
