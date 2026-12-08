package com.duoledger.app.capture

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 独立 :monitor 进程的前台常驻保活服务：
 * - Android 14/15 使用 FOREGROUND_SERVICE_TYPE_SPECIAL_USE，避开 dataSync 6小时限流与短时同步查杀；
 * - 使用静音的 IMPORTANCE_DEFAULT 渠道，避免被 ColorOS / MagicOS 折叠进“不重要通知”；
 * - 绑定 deleteIntent，当 Android 14+ 通知栏一键清空常驻条时自动重建；
 * - 去掉 onDestroy 暴力 2 秒硬拉，改为由高权限 NotificationListenerService 双向柔和守护，避免触发厂商异常自启风控。
 */
class KeepAliveForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var periodicJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notification = buildKeepAliveNotification(this)

        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                }
                else -> {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
            isLocallyRunning = true
        }.onFailure { err ->
            isLocallyRunning = false
            MonitorStateBridge.appendDiagnostic(this, "⚠ 启动前台常驻通知受限：${err.javaClass.simpleName}: ${err.message}")
        }

        val app = DuoLedgerApp.instance
        when (intent?.action) {
            ACTION_RELOAD_RULES -> {
                val cfg = app.captureRulesStore.applyCachedToFilters()
                MonitorStateBridge.appendDiagnostic(this, "独立监听进程已热重载规则 v${cfg.version}")
                MusicSessionMonitor.forceSyncNow(this)
            }
            ACTION_MUSIC_RESYNC -> {
                MusicSessionMonitor.start(this)
                MusicSessionMonitor.forceSyncNow(this)
            }
            ACTION_FORCE_REBIND -> {
                LedgerNotificationListenerService.ensureRebound(this, forceToggle = true)
            }
            ACTION_FLUSH_SYNC -> {
                serviceScope.launch { runCatching { app.syncManager.flushQueueNow() } }
            }
            ACTION_REBUILD_ONLY -> {
                // startForeground 已刷新并恢复通知栏展示，无需重复触发重绑
                MonitorStateBridge.appendDiagnostic(this, "常驻通知被清空，已自动补发恢复")
            }
            else -> {
                app.captureRulesStore.applyCachedToFilters()
                LedgerNotificationListenerService.ensureRebound(this, forceToggle = false)
            }
        }

        startPeriodicFlushLoop()
        if (app.sessionStore.isLoggedIn() && app.sessionStore.keepAliveEnabled) {
            scheduleWatchdogAlarm(applicationContext)
        }
        return START_STICKY
    }

    private fun startPeriodicFlushLoop() {
        if (periodicJob?.isActive == true) return
        periodicJob = serviceScope.launch {
            while (isActive) {
                delay(15 * 60 * 1000L)
                val app = DuoLedgerApp.instance
                if (app.sessionStore.isLoggedIn() && app.pendingEventStore.countPending() > 0) {
                    runCatching { app.syncManager.flushQueueNow() }
                }
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = DuoLedgerApp.instance
        if (app.sessionStore.keepAliveEnabled && app.sessionStore.isLoggedIn()) {
            scheduleReviveAlarm(applicationContext, 3000L)
        }
    }

    override fun onTimeout(startId: Int) {
        MonitorStateBridge.appendDiagnostic(this, "⚠ 系统触发前台服务超时回调 (onTimeout)")
        isLocallyRunning = false
        stopSelf(startId)
    }

    override fun onDestroy() {
        isLocallyRunning = false
        periodicJob?.cancel()
        serviceScope.cancel()
        MonitorStateBridge.appendDiagnostic(this, "前台保活服务已停止 (onDestroy)")
        super.onDestroy()
    }

    private fun ensureChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // 升级到静音的 IMPORTANCE_DEFAULT 渠道（无提示音无震动），避免 ColorOS / MagicOS 将常驻条折叠隐藏
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "自动记账常驻监听",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "保持独立自动记账进程在通知栏稳定可见（静音无打扰）"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildKeepAliveNotification(context: Context): Notification {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPi = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val deleteIntent = Intent(context, MonitorReviveReceiver::class.java).apply {
            action = MonitorReviveReceiver.ACTION_REBUILD_NOTIFICATION
        }
        val deletePi = PendingIntent.getBroadcast(
            context,
            2002,
            deleteIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("DuoLedger 自动记账常驻中")
            .setContentText("正在监听支付通知与银行短信 · 点击查看账本")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openPi)
            .setDeleteIntent(deletePi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "duoledger_keep_alive_v2"
        const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.duoledger.app.action.START_MONITOR"
        private const val ACTION_FORCE_REBIND = "com.duoledger.app.action.FORCE_REBIND"
        private const val ACTION_RELOAD_RULES = "com.duoledger.app.action.RELOAD_RULES"
        private const val ACTION_FLUSH_SYNC = "com.duoledger.app.action.FLUSH_SYNC"
        private const val ACTION_REBUILD_ONLY = "com.duoledger.app.action.REBUILD_ONLY"
        private const val ACTION_MUSIC_RESYNC = "com.duoledger.app.action.MUSIC_RESYNC"

        @Volatile
        var isLocallyRunning: Boolean = false
            private set

        @Volatile
        private var lastWatchdogReviveMs: Long = 0L

        fun start(context: Context) {
            val intent = Intent(context, KeepAliveForegroundService::class.java).apply {
                action = ACTION_START
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { err ->
                    MonitorStateBridge.appendDiagnostic(context, "⚠ 拉起保活服务失败：${err.javaClass.simpleName}")
                }
        }

        fun rebuildNotification(context: Context) {
            val intent = Intent(context, KeepAliveForegroundService::class.java).apply {
                action = ACTION_REBUILD_ONLY
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { err ->
                    MonitorStateBridge.appendDiagnostic(context, "⚠ 补发常驻通知受限：${err.javaClass.simpleName}")
                }
        }

        /**
         * 供 NotificationListenerService 双向守护调用：节流（至少间隔 90 秒）避免高频拉起触发厂商风控
         */
        fun ensureRunningThrottled(context: Context) {
            if (isLocallyRunning) return
            val app = DuoLedgerApp.instance
            if (!app.sessionStore.isLoggedIn() || !app.sessionStore.keepAliveEnabled) return
            val now = System.currentTimeMillis()
            if (now - lastWatchdogReviveMs < 90_000L) return
            lastWatchdogReviveMs = now
            start(context)
        }

        fun requestForceRebind(context: Context) {
            val intent = Intent(context, KeepAliveForegroundService::class.java).apply {
                action = ACTION_FORCE_REBIND
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun notifyReloadRules(context: Context) {
            if (!DuoLedgerApp.instance.sessionStore.keepAliveEnabled) return
            val intent = Intent(context, KeepAliveForegroundService::class.java).apply {
                action = ACTION_RELOAD_RULES
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun notifyMusicResync(context: Context) {
            if (DuoLedgerApp.instance.sessionStore.keepAliveEnabled) {
                val intent = Intent(context, KeepAliveForegroundService::class.java).apply {
                    action = ACTION_MUSIC_RESYNC
                }
                runCatching { ContextCompat.startForegroundService(context, intent) }
            } else {
                MusicSessionMonitor.forceSyncNow(context)
            }
        }

        fun stop(context: Context) {
            isLocallyRunning = false
            cancelReviveAlarm(context)
            cancelWatchdogAlarm(context)
            context.stopService(Intent(context, KeepAliveForegroundService::class.java))
        }

        fun scheduleReviveAlarm(context: Context, delayMs: Long) {
            runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val pi = revivePendingIntent(context)
                val triggerAt = SystemClock.elapsedRealtime() + delayMs
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }

        /**
         * 30 分钟独立 AlarmManager 备份看门狗（绕开 MagicOS 对 JobScheduler/WorkManager 的过度延迟）：
         * 存活时仅耗时 <2ms 核对状态并续约，被杀时走后台合法的 ensureReboundSuspending 自愈复活。
         */
        fun scheduleWatchdogAlarm(context: Context, delayMs: Long = 30 * 60 * 1000L) {
            runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val pi = watchdogPendingIntent(context)
                val triggerAt = SystemClock.elapsedRealtime() + delayMs
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }

        private fun cancelReviveAlarm(context: Context) {
            runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.cancel(revivePendingIntent(context))
            }
        }

        private fun cancelWatchdogAlarm(context: Context) {
            runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.cancel(watchdogPendingIntent(context))
            }
        }

        private fun revivePendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, MonitorReviveReceiver::class.java).apply {
                action = MonitorReviveReceiver.ACTION_REVIVE
            }
            return PendingIntent.getBroadcast(
                context,
                2001,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        private fun watchdogPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, MonitorReviveReceiver::class.java).apply {
                action = MonitorReviveReceiver.ACTION_WATCHDOG_ALARM
            }
            return PendingIntent.getBroadcast(
                context,
                2003,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
    }
}
