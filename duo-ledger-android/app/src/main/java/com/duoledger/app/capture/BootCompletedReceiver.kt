package com.duoledger.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.duoledger.app.DuoLedgerApp
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = DuoLedgerApp.instance
        if (!app.sessionStore.isLoggedIn()) return
        val result = goAsync()
        app.ioScope.launch {
            try {
                LedgerNotificationListenerService.requestRecovery(app)
                app.syncManager.schedulePeriodicSync().result.get(3, TimeUnit.SECONDS)
                app.syncManager.triggerImmediateSync()
            } catch (error: Exception) {
                MonitorStateBridge.appendDiagnostic("启动恢复未完成 · ${error.javaClass.simpleName}")
            } finally {
                result.finish()
            }
        }
    }
}
