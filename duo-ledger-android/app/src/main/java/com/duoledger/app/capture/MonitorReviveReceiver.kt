package com.duoledger.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.duoledger.app.DuoLedgerApp

/**
 * 独立 :monitor 进程接收器：
 * 1. ACTION_REVIVE：任务卡片被划掉后的延时唤醒广播；
 * 2. ACTION_REBUILD_NOTIFICATION：Android 14+ 通知栏一键清空常驻条后的自动补发广播。
 */
class MonitorReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = DuoLedgerApp.instance
        if (!app.sessionStore.isLoggedIn() || !app.sessionStore.keepAliveEnabled) return

        when (intent?.action) {
            ACTION_REBUILD_NOTIFICATION -> {
                KeepAliveForegroundService.rebuildNotification(context)
            }
            else -> {
                KeepAliveForegroundService.start(context)
                LedgerNotificationListenerService.ensureRebound(context, forceToggle = false)
            }
        }
    }

    companion object {
        const val ACTION_REVIVE = "com.duoledger.app.ACTION_REVIVE_MONITOR"
        const val ACTION_REBUILD_NOTIFICATION = "com.duoledger.app.ACTION_REBUILD_NOTIFICATION"
    }
}
