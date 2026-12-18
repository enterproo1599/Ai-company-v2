// Ported/adapted from NousResearch/hermes-agent cron/scheduler.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.di.appModules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

/**
 * Re-registers all enabled Room-persisted WorkManager automations after device reboot
 * or app package replacement.
 */
class AutomationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (GlobalContext.getOrNull() == null) {
                    startKoin {
                        androidContext(context.applicationContext)
                        modules(appModules)
                    }
                }
                val scheduler = GlobalContext.get().get<AutomationScheduler>()
                scheduler.rescheduleAllEnabled()
            } finally {
                pendingResult.finish()
            }
        }
    }
}
