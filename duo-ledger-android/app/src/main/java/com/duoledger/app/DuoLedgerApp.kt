package com.duoledger.app

import android.app.Application
import androidx.work.Configuration
import com.duoledger.app.capture.*
import com.duoledger.app.data.*
import com.duoledger.app.sync.EventSyncManager
import com.duoledger.app.update.AppUpdateManager
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DuoLedgerApp : Application(), Configuration.Provider {
    override val workManagerConfiguration by lazy { Configuration.Builder().build() }
    val pendingEventStore by lazy { PendingEventStore(this) }
    val sessionStore by lazy { SessionStore(this, pendingEventStore) }
    val api by lazy { DuoLedgerApi(sessionStore) }
    val syncManager by lazy { EventSyncManager(this, pendingEventStore, api, sessionStore) }
    val captureRulesStore by lazy { CaptureRulesStore(this, sessionStore, pendingEventStore) }
    val updateManager by lazy { AppUpdateManager(this, sessionStore) }
    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val intake = Mutex()

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Restore once before Android delivers the first cold-start SMS or notification.
        captureRulesStore.applyCachedToFilters()
        LedgerNotificationListenerService.repairLegacyComponent(this)
        if (sessionStore.isLoggedIn()) syncManager.schedulePeriodicSync()
    }

    suspend fun capture(session: LoginSession, records: () -> List<LocalEventRecord>) = withContext(Dispatchers.IO) {
        try {
            val saved = intake.withLock {
                if (sessionStore.currentSession !== session) return@withLock false
                val events = records()
                for (record in events) pendingEventStore.enqueue(session.owner, record)
                events.isNotEmpty()
            }
            if (saved && sessionStore.currentSession === session) {
                MonitorStateBridge.captured()
                syncManager.triggerImmediateSync()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MonitorStateBridge.appendDiagnostic("采集或调度失败 · ${e.javaClass.simpleName}")
        }
    }

    fun logout() {
        sessionStore.clearSession()
        syncManager.cancel()
        MusicSessionMonitor.stop()
        KeepAliveForegroundService.stop(this)
        MonitorStateBridge.clearSession()
    }

    companion object {
        lateinit var instance: DuoLedgerApp
            private set
    }
}
