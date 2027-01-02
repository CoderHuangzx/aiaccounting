package com.aiaccounting

import android.app.Application
import com.aiaccounting.data.AccountingRepository
import com.aiaccounting.data.CrashStore
import com.aiaccounting.data.HealthChecks
import com.aiaccounting.data.local.AppDatabase
import com.aiaccounting.notify.CaptureHealthJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class AccountingApp : Application() {

    lateinit var repository: AccountingRepository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // 尽早装：崩溃留档要在任何业务代码之前就绪
        CrashStore.install(this)
        repository = AccountingRepository(AppDatabase.get(this))
        appScope.launch { repository.ensureSeeded() }
        appScope.launch {
            CaptureHealthJob.schedule(this@AccountingApp)
            combine(HealthChecks.listenerConnected, HealthChecks.readerConnected) { listener, reader ->
                listener to reader
            }.collect {
                runCatching { CaptureHealthJob.refreshReminder(this@AccountingApp) }
            }
        }
    }
}
