package com.duoledger.app.capture

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.MainActivity

/** Optional, explicitly enabled monitoring. Only the visible activity requests a new start. */
class KeepAliveForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = DuoLedgerApp.instance.sessionStore
        if (intent?.action == STOP) session.keepAliveEnabled = false
        if (!session.isLoggedIn() || !session.keepAliveEnabled ||
            !LedgerNotificationListenerService.isPermissionGranted(this)) return finishService()

        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ID, notification)
            }
        } catch (error: RuntimeException) {
            MonitorStateBridge.appendDiagnostic("前台监测启动失败 · ${error.javaClass.simpleName}")
            return finishService()
        }
        MonitorStateBridge.foreground(true)
        if (intent == null) {
            // A system sticky restart may occur before the notification listener reconnects.
            LedgerNotificationListenerService.requestRecovery(this)
            MusicSessionMonitor.refresh(this)
        }
        return START_STICKY
    }

    private fun finishService(): Int {
        MonitorStateBridge.foreground(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        MonitorStateBridge.foreground(false)
        super.onDestroy()
    }

    private fun monitorChannel(): String {
        val manager = getSystemService(NotificationManager::class.java)
        // Android cannot raise the importance of an existing channel. Respect explicit
        // v1.6.x overrides, including blocked notifications, before reusing v1.5.1's channel.
        val previous = manager.getNotificationChannel(LOW_CHANNEL)
        if (previous != null && (previous.importance != NotificationManager.IMPORTANCE_LOW ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && previous.hasUserSetImportance()))) {
            return LOW_CHANNEL
        }
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, "自动记账常驻监听", NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            })
        }
        return CHANNEL
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, monitorChannel())
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("DuoLedger 自动记账")
            .setContentText("前台监测已开启，点击查看监听状态")
            .setContentIntent(open)
            .setOngoing(true).setSilent(true).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(android.R.drawable.ic_media_pause, "关闭前台监测", stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "duoledger_keep_alive_v2"
        private const val LOW_CHANNEL = "duoledger_monitor"
        private const val ID = 1001
        private const val STOP = "com.duoledger.app.STOP_MONITOR"

        fun start(context: Context) {
            val session = DuoLedgerApp.instance.sessionStore
            if (!session.isLoggedIn() || !session.keepAliveEnabled ||
                !LedgerNotificationListenerService.isPermissionGranted(context)) return
            if (MonitorStateBridge.snapshots.value.foregroundRunning) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, KeepAliveForegroundService::class.java))
            } catch (error: RuntimeException) {
                MonitorStateBridge.appendDiagnostic("系统限制前台监测 · ${error.javaClass.simpleName}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, KeepAliveForegroundService::class.java))
        }
    }
}
