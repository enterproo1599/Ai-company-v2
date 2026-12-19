package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

/**
 * Manages Material-compatible Android notification channels (`approvals`, `execution`, `alerts`)
 * and posts notifications safely while respecting API 33+ POST_NOTIFICATIONS runtime permissions.
 */
class NotificationHelper(
    private val context: Context
) {
    companion object {
        const val CHANNEL_APPROVALS = "approvals"
        const val CHANNEL_EXECUTION = "execution"
        const val CHANNEL_ALERTS = "alerts"
        const val NOTIFICATION_EXECUTION_FGS = 1001
    }

    init {
        ensureChannels()
    }

    fun ensureChannels() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channels = listOf(
            NotificationChannel(
                CHANNEL_APPROVALS,
                "Approvals & Sign-Off",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Chairman plan approvals, escalations, budget caps, and final sign-offs."
            },
            NotificationChannel(
                CHANNEL_EXECUTION,
                "Project Execution",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ongoing AI department DAG task execution progress."
            },
            NotificationChannel(
                CHANNEL_ALERTS,
                "Execution Alerts & Recovery",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Task failures, budget caps, foreground service timeout handoffs, and completion alerts."
            }
        )
        manager.createNotificationChannels(channels)
    }

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun buildExecutionNotification(
        title: String,
        detail: String,
        stopIntent: PendingIntent? = null
    ): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_EXECUTION)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launchAppPendingIntent())
        if (stopIntent != null) {
            builder.addAction(0, "Stop", stopIntent)
        }
        return builder.build()
    }

    fun notifyApprovalNeeded(projectId: String, title: String, detail: String) {
        postIfPermitted(
            id = ("approval_$projectId").hashCode(),
            channelId = CHANNEL_APPROVALS,
            title = title,
            detail = detail
        )
    }

    fun notifyProjectCompleted(projectId: String, title: String, detail: String) {
        postIfPermitted(
            id = ("complete_$projectId").hashCode(),
            channelId = CHANNEL_APPROVALS,
            title = title,
            detail = detail
        )
    }

    fun notifyTaskEscalated(projectId: String, taskTitle: String, reason: String) {
        postIfPermitted(
            id = ("escalate_${projectId}_$taskTitle").hashCode(),
            channelId = CHANNEL_ALERTS,
            title = "Escalation: $taskTitle",
            detail = reason
        )
    }

    fun notifyBudgetAlert(projectId: String, projectTitle: String, reason: String) {
        postIfPermitted(
            id = ("budget_$projectId").hashCode(),
            channelId = CHANNEL_ALERTS,
            title = "Budget Cap Reached: $projectTitle",
            detail = reason
        )
    }

    fun notifyExecutionTimeout(projectId: String, detail: String) {
        postIfPermitted(
            id = ("fgs_timeout_$projectId").hashCode(),
            channelId = CHANNEL_ALERTS,
            title = "Background Execution Handover",
            detail = detail
        )
    }

    fun notifyRuntimeOffline(runId: String, detail: String) {
        postIfPermitted(
            id = ("runtime_offline_$runId").hashCode(),
            channelId = CHANNEL_ALERTS,
            title = "Runtime offline — Fix / Retry / Continue without runtime",
            detail = detail
        )
    }

    private fun postIfPermitted(id: Int, channelId: String, title: String, detail: String) {
        if (!hasNotificationPermission()) return
        runCatching {
            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setAutoCancel(true)
                .setContentIntent(launchAppPendingIntent())
                .build()
            NotificationManagerCompat.from(context).notify(id, notification)
        }
    }

    private fun launchAppPendingIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
