package com.example

import android.app.Application
import com.example.data.tools.RoleScopedToolExecutor
import com.example.di.appModules
import com.example.domain.engine.DelegationToolExtension
import com.example.domain.engine.SkillManager
import com.example.service.AutomationScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

class AiCompanyApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        if (GlobalContext.getOrNull() == null) {
            startKoin {
                androidContext(this@AiCompanyApp)
                modules(appModules)
            }
        }
        val koin = GlobalContext.get()
        val toolExecutor = koin.get<RoleScopedToolExecutor>()
        toolExecutor.registerExtension(koin.get<DelegationToolExtension>())
        toolExecutor.registerExtension(koin.get<AutomationScheduler>())

        appScope.launch {
            runCatching { koin.get<SkillManager>().ensureSeeded() }
            runCatching { koin.get<AutomationScheduler>().rescheduleAllEnabled() }
        }
    }
}
