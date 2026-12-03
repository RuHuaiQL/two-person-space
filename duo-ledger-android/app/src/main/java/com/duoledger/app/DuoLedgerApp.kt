package com.duoledger.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import com.duoledger.app.capture.CaptureRulesStore
import com.duoledger.app.data.DuoLedgerApi
import com.duoledger.app.data.PendingEventStore
import com.duoledger.app.data.SessionStore
import com.duoledger.app.sync.EventSyncManager
import com.duoledger.app.update.AppUpdateManager

class DuoLedgerApp : Application() {
    lateinit var pendingEventStore: PendingEventStore
        private set
    lateinit var sessionStore: SessionStore
        private set
    lateinit var api: DuoLedgerApi
        private set
    lateinit var syncManager: EventSyncManager
        private set
    lateinit var captureRulesStore: CaptureRulesStore
        private set
    lateinit var updateManager: AppUpdateManager
        private set

    var isMainProcess: Boolean = true
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        isMainProcess = resolveProcessName() == packageName

        pendingEventStore = PendingEventStore(this)
        sessionStore = SessionStore(this, pendingEventStore)
        captureRulesStore = CaptureRulesStore(this, sessionStore, pendingEventStore)
        captureRulesStore.applyCachedToFilters()
        api = DuoLedgerApi(sessionStore)
        updateManager = AppUpdateManager(this, sessionStore)
        syncManager = EventSyncManager(this, pendingEventStore, api, sessionStore)
        if (isMainProcess) {
            syncManager.schedulePeriodicSync()
        }
    }

    private fun resolveProcessName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return getProcessName()
        }
        val pid = Process.myPid()
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName ?: packageName
    }

    companion object {
        lateinit var instance: DuoLedgerApp
            private set
    }
}
