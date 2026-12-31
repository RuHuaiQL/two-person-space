package com.duoledger.app.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.data.LocalEventRecord
import com.duoledger.app.data.PendingEventStore
import android.os.SystemClock
import com.duoledger.app.data.LoginSession
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.util.UUID

internal class NotificationDedup {
    private val recent = LinkedHashMap<String, Long>()
    private var session: LoginSession? = null
    fun duplicate(login: LoginSession, key: String, now: Long): Boolean {
        if (login !== session) {
            session = login
            recent.clear()
        }
        recent.entries.removeAll { now - it.value > 5000 }
        if (recent.containsKey(key)) return true
        recent[key] = now
        return false
    }
}

class LedgerNotificationListenerService : NotificationListenerService() {
    private val dedup = NotificationDedup()

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        MonitorStateBridge.setConnected(true)
        MonitorStateBridge.appendDiagnostic("系统通知监听已连接")
        MusicSessionMonitor.refresh(this)
    }

    private fun detach() {
        if (activeInstance !== this) return
        activeInstance = null
        MonitorStateBridge.setConnected(false)
        MusicSessionMonitor.stop()
        MonitorStateBridge.appendDiagnostic("通知监听已断开")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        detach()
        if (isPermissionGranted(this)) requestRecovery(this)
        else KeepAliveForegroundService.stop(this)
    }

    override fun onDestroy() {
        detach()
        super.onDestroy()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null && sbn.packageName != packageName) MusicSessionMonitor.onMediaNotificationChanged(sbn)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        val app = DuoLedgerApp.instance
        val login = app.sessionStore.currentSession ?: return
        val notification = sbn.notification ?: return
        if (pkg == packageName) {
            if (sbn.id == PROBE_NOTIF_ID && notification.extras.getBoolean(EXTRA_SELF_PROBE)) {
                val sent = notification.extras.getLong(EXTRA_SELF_PROBE_TS)
                MonitorStateBridge.recordProbeSuccess(sent, (SystemClock.elapsedRealtime() - sent).coerceAtLeast(1L))
                runCatching { cancelNotification(sbn.key) }
            }
            return
        }
        MusicSessionMonitor.onMediaNotificationChanged(sbn)
        if (!CaptureFilters.isMonitoredPackage(pkg)) return
        val now = SystemClock.elapsedRealtime()
        val captured = OffsetDateTime.now().toString()
        app.ioScope.launch {
            app.capture(login) { parse(login, pkg, notification, now, captured) }
        }
    }

    private fun parse(login: LoginSession, pkg: String, notification: Notification, now: Long, captured: String): List<LocalEventRecord> {
        val extras = notification.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()
        val ticker = notification.tickerText?.toString().orEmpty().trim()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .orEmpty()
        val messagePairs = extractMessagingStylePairs(extras, title)

        // 按优先级分组短路提取：避免同一条通知的 EXTRA_TEXT 与 tickerText 重复入队
        val candidateGroups = listOf(
            messagePairs,
            textLines.map { title to it },
            listOfNotNull(bigText.ifBlank { plainText }.takeIf { it.isNotBlank() }?.let { title to it }),
            listOfNotNull(plainText.takeIf { it.isNotBlank() && it != bigText }?.let { title to it }),
            listOfNotNull(subText.takeIf { it.isNotBlank() }?.let { title to it }),
            listOfNotNull(ticker.takeIf { it.isNotBlank() }?.let { title to it })
        )
        val events = mutableListOf<LocalEventRecord>()
        for (group in candidateGroups) {
            if (group.isEmpty()) continue
            var groupMatched = false
            for ((candTitle, candText) in group) {
                if (!CaptureFilters.shouldCaptureNotification(pkg, candTitle, candText)) continue
                groupMatched = true
                val cleanedText = candText.replace(Regex("""^\[\d+条]\s*"""), "").trim()
                val combinedText = if (candTitle.isNotBlank() && !cleanedText.startsWith(candTitle)) {
                    "$candTitle：$cleanedText"
                } else {
                    cleanedText.ifBlank { candTitle }
                }

                // 规范化指纹：忽略全半角冒号与空格差异
                val fp = "$pkg|" + combinedText.replace(FINGERPRINT_PUNCTUATION, "")
                if (dedup.duplicate(login, fp, now)) continue
                val record = LocalEventRecord(
                    clientEventId = UUID.randomUUID().toString(),
                    sourceType = "notification",
                    packageName = pkg,
                    sender = candTitle.ifBlank { null },
                    rawText = combinedText,
                    capturedAt = captured,
                    syncStatus = PendingEventStore.STATUS_PENDING
                )
                events.add(record)
            }
            if (groupMatched) break
        }
        return events
    }

    private fun extractMessagingStylePairs(extras: Bundle, fallbackTitle: String): List<Pair<String, String>> {
        val rawArray = @Suppress("DEPRECATION") extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            ?: return emptyList()
        val result = mutableListOf<Pair<String, String>>()
        for (item in rawArray) {
            val bundle = item as? Bundle ?: continue
            val msgText = bundle.getCharSequence("text")?.toString().orEmpty().trim()
            if (msgText.isEmpty()) continue
            val senderName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val person = @Suppress("DEPRECATION") bundle.getParcelable<Person>("sender_person")
                person?.name?.toString()?.trim()
            } else {
                null
            } ?: bundle.getCharSequence("sender")?.toString()?.trim()
                ?: fallbackTitle
            result.add(senderName.orEmpty() to msgText)
        }
        return result
    }

    companion object {
        private val FINGERPRINT_PUNCTUATION = Regex("""[\s:：,，;；!！?？]""")
        private const val PROBE_CHANNEL_ID = "duoledger_probe"
        private const val PROBE_NOTIF_ID = 1099
        private const val EXTRA_SELF_PROBE = "duoledger_self_probe"
        private const val EXTRA_SELF_PROBE_TS = "duoledger_self_probe_ts"
        @Volatile private var activeInstance: LedgerNotificationListenerService? = null
        private var nextAttempt = 0L

        fun activeNotificationsSnapshot(): List<StatusBarNotification> {
            val svc = activeInstance ?: return emptyList()
            return runCatching { svc.activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        }

        fun isPermissionGranted(context: Context): Boolean {
            val cn = ComponentName(context, LedgerNotificationListenerService::class.java)
            if (Build.VERSION.SDK_INT >= 27) {
                return context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(cn)
            }
            return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?.split(':')?.any { ComponentName.unflattenFromString(it) == cn } == true
        }

        // Repair only a disabled override left by v18. Never disable or toggle a component.
        fun repairLegacyComponent(context: Context) {
            val pm = context.packageManager
            val cn = ComponentName(context, LedgerNotificationListenerService::class.java)
            try {
                if (pm.getComponentEnabledSetting(cn) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                    pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
                }
            } catch (e: RuntimeException) {
                MonitorStateBridge.appendDiagnostic("恢复旧版组件失败 · ${e.javaClass.simpleName}")
            }
        }

        @Synchronized
        fun requestRecovery(context: Context) {
            if (activeInstance != null || !DuoLedgerApp.instance.sessionStore.isLoggedIn()) return
            val now = SystemClock.elapsedRealtime()
            if (now < nextAttempt || !isPermissionGranted(context)) return
            nextAttempt = now + 30_000L
            try {
                requestRebind(ComponentName(context, LedgerNotificationListenerService::class.java))
                MonitorStateBridge.appendDiagnostic("已向系统申请重新绑定")
            } catch (e: RuntimeException) {
                MonitorStateBridge.appendDiagnostic("重新绑定受限 · ${e.javaClass.simpleName}")
            }
        }

        fun sendSelfProbeNotification(context: Context) {
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(PROBE_CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    PROBE_CHANNEL_ID,
                    "监听通道自检",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }

            val extras = Bundle().apply {
                putBoolean(EXTRA_SELF_PROBE, true)
                putLong(EXTRA_SELF_PROBE_TS, SystemClock.elapsedRealtime())
            }
            val notif = NotificationCompat.Builder(appCtx, PROBE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_info_details)
                .setContentTitle("DuoLedger 通道自检")
                .setContentText("正在验证通知监听回调…")
                .setSilent(true)
                .setAutoCancel(true)
                .setTimeoutAfter(6000L)
                .addExtras(extras)
                .build()
            nm.notify(PROBE_NOTIF_ID, notif)
        }
    }
}
