package com.duoledger.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.duoledger.app.DuoLedgerApp

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = DuoLedgerApp.instance
        if (app.sessionStore.isLoggedIn() && app.sessionStore.keepAliveEnabled) {
            runCatching { KeepAliveForegroundService.start(context) }
            app.syncManager.triggerImmediateSync()
        }
    }
}
