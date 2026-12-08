package com.duoledger.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.duoledger.app.DuoLedgerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 独立 :monitor 进程接收器（全部异步重连均使用 goAsync() 持锁，防止广播返回瞬间被系统冻结）：
 * 1. ACTION_REVIVE：任务卡片被划掉后的延时唤醒广播；
 * 2. ACTION_REBUILD_NOTIFICATION：Android 14+ 通知栏一键清空常驻条后的自动补发广播；
 * 3. ACTION_WATCHDOG_ALARM：30 分钟独立 AlarmManager 备份看门狗（双保险兜底荣耀 MagicOS 过夜强杀）。
 */
class MonitorReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = DuoLedgerApp.instance
        if (!app.sessionStore.isLoggedIn() || !app.sessionStore.keepAliveEnabled) return

        val appCtx = context.applicationContext
        when (intent?.action) {
            ACTION_REBUILD_NOTIFICATION -> {
                KeepAliveForegroundService.rebuildNotification(appCtx)
            }
            ACTION_WATCHDOG_ALARM -> {
                // 续约下一次 30 分钟备份巡检
                KeepAliveForegroundService.scheduleWatchdogAlarm(appCtx)
                if (MonitorStateBridge.snapshot(appCtx).listenerConnected) {
                    // 监听服务健康在线：检查常驻通知是否也被保活即可，零多余操作
                    KeepAliveForegroundService.ensureRunningThrottled(appCtx)
                    return
                }
                val pending = goAsync()
                receiverScope.launch {
                    try {
                        MonitorStateBridge.appendDiagnostic(appCtx, "备份闹钟看门狗检测到监听断开，正在后台同步重连…")
                        LedgerNotificationListenerService.ensureReboundSuspending(
                            context = appCtx,
                            forceToggle = false,
                            callerTag = "闹钟看门狗"
                        )
                    } finally {
                        pending.finish()
                    }
                }
            }
            else -> {
                KeepAliveForegroundService.scheduleWatchdogAlarm(appCtx)
                val pending = goAsync()
                receiverScope.launch {
                    try {
                        KeepAliveForegroundService.start(appCtx)
                        LedgerNotificationListenerService.ensureReboundSuspending(
                            context = appCtx,
                            forceToggle = false,
                            callerTag = "延时唤醒"
                        )
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_REVIVE = "com.duoledger.app.ACTION_REVIVE_MONITOR"
        const val ACTION_REBUILD_NOTIFICATION = "com.duoledger.app.ACTION_REBUILD_NOTIFICATION"
        const val ACTION_WATCHDOG_ALARM = "com.duoledger.app.ACTION_WATCHDOG_ALARM"

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
