// Ported/adapted from NousResearch/hermes-agent cron/scheduler.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.di.appModules
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

class AutomationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val automationId = inputData.getString(AutomationScheduler.KEY_AUTOMATION_ID)
            ?: return Result.failure()

        if (GlobalContext.getOrNull() == null) {
            startKoin {
                androidContext(applicationContext)
                modules(appModules)
            }
        }
        val scheduler = GlobalContext.get().get<AutomationScheduler>()
        val ok = runCatching { scheduler.executeAutomation(automationId) }.getOrDefault(false)
        return if (ok) Result.success() else Result.retry()
    }
}
