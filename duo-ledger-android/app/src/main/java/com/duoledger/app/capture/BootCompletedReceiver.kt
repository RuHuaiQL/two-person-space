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
 * 开机自启 + OTA 覆盖更新完成后（MY_PACKAGE_REPLACED）自动恢复监听与看门狗，
 * 避免更新 APK 后必须手动进「自动记账」点重连才能恢复工作。
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val supported = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        if (!supported) return

        val app = DuoLedgerApp.instance
        if (!app.sessionStore.isLoggedIn() || !app.sessionStore.keepAliveEnabled) return

        val appCtx = context.applicationContext
        val tag = if (action == Intent.ACTION_MY_PACKAGE_REPLACED) "更新后自愈" else "开机自启"
        val pending = goAsync()
        scope.launch {
            try {
                KeepAliveForegroundService.scheduleWatchdogAlarm(appCtx)
                runCatching { KeepAliveForegroundService.start(appCtx) }
                LedgerNotificationListenerService.ensureReboundSuspending(
                    context = appCtx,
                    forceToggle = (action == Intent.ACTION_MY_PACKAGE_REPLACED),
                    callerTag = tag
                )
                app.syncManager.triggerImmediateSync()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
