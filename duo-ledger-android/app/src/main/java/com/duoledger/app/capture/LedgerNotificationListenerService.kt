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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.util.UUID

/**
 * 运行在独立 :monitor 进程的通知监听服务：
 * - 即使主 UI 进程被从多任务列表划掉，只要保活策略到位，本进程仍可持续运行在通知栏。
 * - 通过 MonitorStateBridge（SQLite WAL + 内部广播）向主 UI 进程实时同步连接状态与诊断流。
 */
class LedgerNotificationListenerService : NotificationListenerService() {

    private val recentFingerprints = LinkedHashMap<String, Long>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        localConnected = true
        activeInstance = this
        MonitorStateBridge.setConnected(this, true)
        MonitorStateBridge.appendDiagnostic(this, "独立监听进程已连接到系统 (onListenerConnected)")
        // 借系统高权限监听绑定回调，双向守护前台常驻通知与听歌会话监听
        KeepAliveForegroundService.ensureRunningThrottled(this)
        MusicSessionMonitor.start(this)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        localConnected = false
        if (activeInstance === this) activeInstance = null
        MusicSessionMonitor.stop()
        MonitorStateBridge.setConnected(this, false)
        MonitorStateBridge.appendDiagnostic(this, "监听服务已断开，正在尝试自动重连")
        runCatching {
            requestRebind(ComponentName(this, LedgerNotificationListenerService::class.java))
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        MusicSessionMonitor.stop()
        super.onDestroy()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        MusicSessionMonitor.onMediaNotificationChanged(this, sbn)
        // Android 14+ 用户点“全部清除”可能清掉常驻通知，监听服务感知后立刻自动补发
        if (sbn.packageName == packageName && sbn.id == KeepAliveForegroundService.NOTIFICATION_ID) {
            val app = DuoLedgerApp.instance
            if (app.sessionStore.isLoggedIn() && app.sessionStore.keepAliveEnabled) {
                KeepAliveForegroundService.rebuildNotification(this)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: Bundle.EMPTY

        if (!localConnected) {
            localConnected = true
            MonitorStateBridge.setConnected(this, true)
        }

        // 任何系统通知到达时轻量检查保活服务是否被回收，若掉线则柔和补拉（90 秒防抖）
        if (pkg != packageName) {
            KeepAliveForegroundService.ensureRunningThrottled(this)
            MusicSessionMonitor.onMediaNotificationChanged(this, sbn)
        }

        // 处理自检探针通知：验证 Android 系统 -> 独立 :monitor 服务的真实回调通路
        if (pkg == packageName) {
            if (extras.getBoolean(EXTRA_SELF_PROBE, false)) {
                val sentMs = extras.getLong(EXTRA_SELF_PROBE_TS, 0L)
                val costMs = if (sentMs > 0L) (System.currentTimeMillis() - sentMs).coerceAtLeast(1L) else 0L
                MonitorStateBridge.recordProbeSuccess(this, costMs)
                MonitorStateBridge.appendDiagnostic(this, "✅ 自检通道畅通（系统回调耗时 ${costMs}ms）")
                runCatching { cancelNotification(sbn.key) }
            }
            return
        }

        if (!CaptureFilters.isMonitoredPackage(pkg)) return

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

        val app = DuoLedgerApp.instance
        var enqueuedAny = false
        var matchedAny = false

        for (group in candidateGroups) {
            if (group.isEmpty()) continue
            var groupMatched = false
            for ((candTitle, candText) in group) {
                if (!CaptureFilters.shouldCaptureNotification(pkg, candTitle, candText)) continue
                groupMatched = true
                matchedAny = true

                val cleanedText = candText.replace(Regex("""^\[\d+条]\s*"""), "").trim()
                val combinedText = if (candTitle.isNotBlank() && !cleanedText.startsWith(candTitle)) {
                    "$candTitle：$cleanedText"
                } else {
                    cleanedText.ifBlank { candTitle }
                }

                // 规范化指纹：忽略全半角冒号与空格差异
                val fp = "$pkg|" + combinedText.replace(Regex("""[\s:：,，;；!！?？]"""), "")
                if (isDuplicateRecently(fp)) continue

                val record = LocalEventRecord(
                    clientEventId = UUID.randomUUID().toString(),
                    sourceType = "notification",
                    packageName = pkg,
                    sender = candTitle.ifBlank { null },
                    rawText = combinedText,
                    capturedAt = OffsetDateTime.now().toString(),
                    syncStatus = PendingEventStore.STATUS_PENDING
                )
                app.pendingEventStore.enqueue(record)
                enqueuedAny = true
                MonitorStateBridge.appendDiagnostic(this, "✔ 已捕获 [${shortPkgName(pkg)}] ${maskSensitive(combinedText.take(36))}")
            }
            if (groupMatched) break
        }

        if (!matchedAny) {
            val primaryText = bigText.ifBlank { plainText }
            recordUnmatchedDiagnostic(pkg, title, primaryText.ifBlank { textLines.lastOrNull().orEmpty() })
        }

        if (enqueuedAny) {
            app.syncManager.triggerImmediateSync()
        }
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

    private fun recordUnmatchedDiagnostic(pkg: String, title: String, sampleText: String) {
        if (pkg == "com.tencent.mm") {
            val combined = "$title $sampleText"
            val looksPaymentRelated = listOf("支付", "付款", "收款", "扣", "账单", "凭证", "零钱", "转账", "¥", "￥", "元")
                .any { combined.contains(it) }
            if (looksPaymentRelated) {
                MonitorStateBridge.appendDiagnostic(
                    this,
                    "⚠ [微信] 疑似支付但未命中规则：标题=${maskSensitive(title.take(14))} 正文=${maskSensitive(sampleText.take(28))}"
                )
            } else {
                MonitorStateBridge.appendDiagnostic(this, "· [微信] 普通消息已隐私忽略")
            }
        } else {
            MonitorStateBridge.appendDiagnostic(
                this,
                "· [${shortPkgName(pkg)}] 未命中规则：${maskSensitive(title.take(14))} / ${maskSensitive(sampleText.take(24))}"
            )
        }
    }

    @Synchronized
    private fun isDuplicateRecently(fp: String): Boolean {
        val nowMs = System.currentTimeMillis()
        val iter = recentFingerprints.entries.iterator()
        while (iter.hasNext()) {
            if (nowMs - iter.next().value > 15_000L) iter.remove()
        }
        val prev = recentFingerprints[fp]
        if (prev != null && (nowMs - prev) < 10_000L) return true
        recentFingerprints[fp] = nowMs
        return false
    }

    companion object {
        private const val PROBE_CHANNEL_ID = "duoledger_probe"
        private const val PROBE_NOTIF_ID = 1099
        private const val EXTRA_SELF_PROBE = "duoledger_self_probe"
        private const val EXTRA_SELF_PROBE_TS = "duoledger_self_probe_ts"

        private val rebindScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        @Volatile
        private var localConnected: Boolean = false

        @Volatile
        private var activeInstance: LedgerNotificationListenerService? = null

        @Volatile
        private var lastForceToggleMs: Long = 0L

        fun activeNotificationsSnapshot(): List<StatusBarNotification> {
            val svc = activeInstance ?: return emptyList()
            return runCatching { svc.activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        }

        fun isPermissionGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?: return false
            val cn = ComponentName(context, LedgerNotificationListenerService::class.java).flattenToString()
            return flat.contains(cn)
        }

        fun ensureRebound(context: Context, forceToggle: Boolean = false) {
            rebindScope.launch {
                ensureReboundSuspending(context, forceToggle = forceToggle, callerTag = "前台")
            }
        }

        /**
         * 可挂起等待的安全重连流程（供 WorkManager / AlarmManager / BroadcastReceiver 同步 await，
         * 防止后台进程在 delay 期间提前退出或冻结导致组件卡在 DISABLED 状态）：
         * 1. 若发现组件被误留在 DISABLED 状态，先无条件恢复 ENABLED；
         * 2. 先温和调用 requestRebind 并轮询最多 1.2s；
         * 3. 仍未连上时，在 try/finally 保护下执行原子 DISABLED->ENABLED 切换再 requestRebind，确保永不残留 DISABLED。
         */
        suspend fun ensureReboundSuspending(
            context: Context,
            forceToggle: Boolean = false,
            callerTag: String = "看门狗"
        ): Boolean {
            val appCtx = context.applicationContext
            val cn = ComponentName(appCtx, LedgerNotificationListenerService::class.java)
            val pm = appCtx.packageManager

            // 自愈检查：绝不允许监听组件残留于 DISABLED 状态
            runCatching {
                if (pm.getComponentEnabledSetting(cn) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                    pm.setComponentEnabledSetting(
                        cn,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    MonitorStateBridge.appendDiagnostic(appCtx, "⚠ 检测到监听组件异常停用，已自动恢复启用")
                }
            }

            if (!isPermissionGranted(appCtx)) {
                localConnected = false
                MonitorStateBridge.setConnected(appCtx, false)
                return false
            }
            if (MonitorStateBridge.snapshot(appCtx).listenerConnected && !forceToggle) return true

            runCatching { requestRebind(cn) }

            if (!forceToggle) {
                repeat(6) {
                    delay(200L)
                    if (MonitorStateBridge.snapshot(appCtx).listenerConnected) {
                        MonitorStateBridge.appendDiagnostic(appCtx, "✅ [$callerTag] 已温和重连独立监听进程")
                        return true
                    }
                }
            }

            val now = System.currentTimeMillis()
            if (!forceToggle && (now - lastForceToggleMs) < 60_000L) {
                return MonitorStateBridge.snapshot(appCtx).listenerConnected
            }
            lastForceToggleMs = now

            MonitorStateBridge.appendDiagnostic(appCtx, "[$callerTag] 正在执行组件切换强制重连…")
            runCatching {
                try {
                    pm.setComponentEnabledSetting(
                        cn,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    delay(180L)
                } finally {
                    pm.setComponentEnabledSetting(
                        cn,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
                delay(150L)
                requestRebind(cn)
            }.onFailure { err ->
                MonitorStateBridge.appendDiagnostic(appCtx, "[$callerTag] 强制重连异常：${err.message}")
            }

            repeat(8) {
                delay(200L)
                if (MonitorStateBridge.snapshot(appCtx).listenerConnected) {
                    MonitorStateBridge.appendDiagnostic(appCtx, "✅ [$callerTag] 强制重连成功，监听已恢复")
                    return true
                }
            }
            MonitorStateBridge.appendDiagnostic(appCtx, "⚠ [$callerTag] 本轮重连暂未就绪，等待下轮巡检")
            return false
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
                putLong(EXTRA_SELF_PROBE_TS, System.currentTimeMillis())
            }
            val notif = NotificationCompat.Builder(appCtx, PROBE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_info_details)
                .setContentTitle("DuoLedger 通道自检")
                .setContentText("正在验证独立进程监听回调…")
                .setSilent(true)
                .setAutoCancel(true)
                .setTimeoutAfter(2500L)
                .addExtras(extras)
                .build()

            MonitorStateBridge.appendDiagnostic(appCtx, "已发出本地自检探针通知，等待系统回调…")
            nm.notify(PROBE_NOTIF_ID, notif)
        }

        private fun shortPkgName(pkg: String): String = when (pkg) {
            "com.tencent.mm" -> "微信"
            "com.eg.android.AlipayGphone" -> "支付宝"
            "com.android.bankabc" -> "农行"
            "com.chinamworld.main" -> "建行"
            "cmb.pb", "com.cmbchina.ccd.pluto.cmbActivity" -> "招行"
            "com.fjnx.mobilebank", "com.yitong.fjnx.mbank" -> "福建农信"
            else -> pkg.substringAfterLast('.')
        }

        private fun maskSensitive(text: String): String =
            text.replace(Regex("""\d{5,}"""), "****")
    }
}
