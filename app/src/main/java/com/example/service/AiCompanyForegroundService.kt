package com.example.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.SettingEntity
import com.example.domain.engine.DagScheduler
import com.example.domain.models.MessageScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Android 14/15 compliant `dataSync` Foreground Service running project DAG execution
 * while honoring `onTimeout(startId, fgsType)` with durable Room recovery & WorkManager handover.
 */
class AiCompanyForegroundService : Service(), KoinComponent {

    private val database: AppDatabase by inject()
    private val dagScheduler: DagScheduler by inject()
    private val notificationHelper: NotificationHelper by inject()
    private val telegramCoordinator: com.example.data.bridge.TelegramInboundCoordinator by inject()

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.IO)
    private val activeProjectJobs = ConcurrentHashMap<String, Job>()
    private var telegramPollJob: Job? = null

    companion object {
        const val ACTION_START_PROJECT = "com.example.action.START_PROJECT"
        const val ACTION_STOP_PROJECT = "com.example.action.STOP_PROJECT"
        const val ACTION_START_TELEGRAM = "com.example.action.START_TELEGRAM"
        const val ACTION_STOP_TELEGRAM = "com.example.action.STOP_TELEGRAM"
        const val EXTRA_PROJECT_ID = "extra_project_id"
        const val KEY_LAST_TIMEOUT_PROJECT = "fgs_last_timeout_project"
        const val KEY_LAST_TIMEOUT_AT = "fgs_last_timeout_at"

        fun startIntent(context: Context, projectId: String): Intent =
            Intent(context, AiCompanyForegroundService::class.java).apply {
                action = ACTION_START_PROJECT
                putExtra(EXTRA_PROJECT_ID, projectId)
            }

        fun stopIntent(context: Context, projectId: String): Intent =
            Intent(context, AiCompanyForegroundService::class.java).apply {
                action = ACTION_STOP_PROJECT
                putExtra(EXTRA_PROJECT_ID, projectId)
            }

        fun startTelegramIntent(context: Context): Intent =
            Intent(context, AiCompanyForegroundService::class.java).apply {
                action = ACTION_START_TELEGRAM
            }

        fun stopTelegramIntent(context: Context): Intent =
            Intent(context, AiCompanyForegroundService::class.java).apply {
                action = ACTION_STOP_TELEGRAM
            }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val projectId = intent?.getStringExtra(EXTRA_PROJECT_ID)
        when (intent?.action) {
            ACTION_STOP_TELEGRAM -> {
                telegramPollJob?.cancel()
                telegramPollJob = null
                if (activeProjectJobs.isEmpty()) stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_START_TELEGRAM -> {
                startForegroundSafe("Telegram Gateway Active", "Long-polling allowlisted chats", null)
                launchTelegramPollLoop(startId)
                return START_STICKY
            }
            ACTION_STOP_PROJECT -> {
                if (!projectId.isNullOrBlank()) {
                    activeProjectJobs.remove(projectId)?.cancel()
                    serviceScope.launch { dagScheduler.cancelProjectExecutionJob(projectId) }
                }
                if (activeProjectJobs.isEmpty() && telegramPollJob == null) stopSelf(startId)
                return START_NOT_STICKY
            }
            else -> {
                val stopPendingIntent = if (!projectId.isNullOrBlank()) {
                    android.app.PendingIntent.getService(
                        this,
                        projectId.hashCode(),
                        stopIntent(this, projectId),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                    )
                } else null
                startForegroundSafe(
                    title = "AI Company Execution Active",
                    detail = if (projectId != null) "Executing project $projectId" else "Running active project tasks",
                    stopPendingIntent = stopPendingIntent
                )

                if (!projectId.isNullOrBlank()) {
                    launchProject(projectId, startId)
                } else if (activeProjectJobs.isEmpty() && telegramPollJob == null) {
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun startForegroundSafe(title: String, detail: String, stopPendingIntent: android.app.PendingIntent?) {
        val notification = notificationHelper.buildExecutionNotification(
            title = title,
            detail = detail,
            stopIntent = stopPendingIntent
        )
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NotificationHelper.NOTIFICATION_EXECUTION_FGS,
            notification,
            fgsType
        )
    }

    private fun launchTelegramPollLoop(startId: Int) {
        if (telegramPollJob?.isActive == true) return
        telegramPollJob = serviceScope.launch {
            try {
                while (true) {
                    val enabled = database.storageDao()
                        .getSetting(com.example.data.bridge.TelegramGatewayClient.KEY_TELEGRAM_ENABLED) == "true"
                    if (!enabled) break
                    val result = telegramCoordinator.handleBatchOnce(
                        scope = serviceScope,
                        timeoutSeconds = com.example.data.bridge.TelegramGatewayClient.DEFAULT_LONG_POLL_TIMEOUT_S
                    )
                    if (result.isFailure) {
                        kotlinx.coroutines.delay(5_000L)
                    }
                }
            } finally {
                telegramPollJob = null
                if (activeProjectJobs.isEmpty()) stopSelf(startId)
            }
        }
    }

    private fun launchProject(projectId: String, startId: Int) {
        activeProjectJobs[projectId]?.cancel()
        val job = serviceScope.launch {
            try {
                dagScheduler.runProjectUntilSettled(projectId)
            } finally {
                activeProjectJobs.remove(projectId)
                if (activeProjectJobs.isEmpty() && telegramPollJob == null) {
                    stopSelf(startId)
                }
            }
        }
        activeProjectJobs[projectId] = job
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        val interruptedProjects = activeProjectJobs.keys.toList()
        activeProjectJobs.values.forEach { it.cancel() }
        activeProjectJobs.clear()

        val now = System.currentTimeMillis()
        runBlocking(Dispatchers.IO) {
            runCatching {
                database.storageDao().putSetting(
                    SettingEntity(KEY_LAST_TIMEOUT_PROJECT, interruptedProjects.joinToString(","))
                )
                database.storageDao().putSetting(
                    SettingEntity(KEY_LAST_TIMEOUT_AT, now.toString())
                )
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "system",
                        action = "SERVICE_TIMEOUT",
                        detail = "dataSync FGS timed out (fgsType=$fgsType). Handed off ${interruptedProjects.size} project(s) to WorkManager.",
                        createdAt = now
                    )
                )
                interruptedProjects.forEach { pid ->
                    database.collaborationDao().insertMessage(
                        MessageEntity(
                            id = UUID.randomUUID().toString(),
                            scope = MessageScope.OPS,
                            scopeId = pid,
                            authorId = "scheduler",
                            content = "Foreground service runtime limit reached; execution handed off to WorkManager for safe resumption.",
                            createdAt = now
                        )
                    )
                    ProjectExecutionWorker.enqueue(applicationContext, pid)
                    notificationHelper.notifyExecutionTimeout(
                        pid,
                        "dataSync service timed out for $pid; handed off to WorkManager. Open app to monitor or resume."
                    )
                }
            }
        }
        stopSelf(startId)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
