package com.duoledger.app.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.MainActivity
import com.duoledger.app.capture.CaptureFilters
import com.duoledger.app.capture.KeepAliveForegroundService
import com.duoledger.app.capture.LedgerNotificationListenerService
import com.duoledger.app.capture.MonitorStateBridge
import com.duoledger.app.data.LocalEventRecord
import com.duoledger.app.data.PendingEventStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.util.UUID

@Composable
fun AutoCaptureScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = DuoLedgerApp.instance
    val scope = rememberCoroutineScope()

    var notifAccess by remember { mutableStateOf(LedgerNotificationListenerService.isPermissionGranted(context)) }
    var monitorSnap by remember { mutableStateOf(MonitorStateBridge.snapshot(context)) }

    var smsGranted by remember { mutableStateOf(hasSmsPermission(context)) }
    var postNotifGranted by remember { mutableStateOf(hasPostNotifPermission(context)) }
    var batteryIgnored by remember { mutableStateOf(isBatteryOptimizationIgnored(context)) }
    var keepAlive by remember { mutableStateOf(app.sessionStore.keepAliveEnabled) }
    var hideFromRecents by remember { mutableStateOf(app.sessionStore.hideFromRecents) }

    var pendingCount by remember { mutableIntStateOf(app.pendingEventStore.countPending()) }
    var recentLogs by remember { mutableStateOf(app.pendingEventStore.getRecentLogs(20)) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var probeStatus by remember { mutableStateOf<String?>(null) }
    var rulesVersion by remember { mutableIntStateOf(CaptureFilters.currentRules().version) }

    fun refreshLocalState(forceRebind: Boolean = false) {
        notifAccess = LedgerNotificationListenerService.isPermissionGranted(context)
        monitorSnap = MonitorStateBridge.snapshot(context)
        if (notifAccess && (!monitorSnap.listenerConnected || forceRebind)) {
            if (keepAlive) {
                if (forceRebind) KeepAliveForegroundService.requestForceRebind(context)
                else KeepAliveForegroundService.start(context)
            } else {
                LedgerNotificationListenerService.ensureRebound(context, forceToggle = forceRebind)
            }
        }
        smsGranted = hasSmsPermission(context)
        postNotifGranted = hasPostNotifPermission(context)
        batteryIgnored = isBatteryOptimizationIgnored(context)
        pendingCount = app.pendingEventStore.countPending()
        recentLogs = app.pendingEventStore.getRecentLogs(20)
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshLocalState()
    }

    LaunchedEffect(Unit) {
        refreshLocalState()
    }

    // 监听独立 :monitor 进程发来的跨进程状态广播，毫秒级更新连接状态与诊断流
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                monitorSnap = MonitorStateBridge.snapshot(context)
                pendingCount = app.pendingEventStore.countPending()
                recentLogs = app.pendingEventStore.getRecentLogs(20)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(MonitorStateBridge.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    // 每次从系统设置页切回 App 时自动刷新权限与独立进程连接状态
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshLocalState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifConnected = monitorSnap.listenerConnected
    val monitorAlive = monitorSnap.monitorProcessAlive

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("自动记账与权限保活", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "当前设备：${Build.MANUFACTURER} ${Build.MODEL} · 独立监听进程：${if (monitorAlive) "运行中" else "未启动"}",
                fontSize = 12.sp,
                color = if (monitorAlive) IncomeGreen else Color(0xFF64748B)
            )
        }

        // 1. 权限检测与手表级后台保活卡片
        item {
            MagicBentoCard(
                orderIndex = 0,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("必备权限检查（全绿即可无感记账）", fontWeight = FontWeight.Bold, fontSize = 15.sp)

                    PermissionRow(
                        title = "通知栏读取（微信 / 支付宝 / 银行推送）",
                        granted = notifAccess && notifConnected,
                        statusOverride = when {
                            !notifAccess -> "未开启"
                            notifConnected -> "已开启 · 独立后台监听在线"
                            else -> "已授权但系统未绑定（点右侧强制重连；若仍未绿请去通知使用权关掉再开一次）"
                        },
                        actionLabel = if (!notifAccess) "去开启" else "强制重连"
                    ) {
                        if (!notifAccess) {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } else {
                            probeStatus = "正在向独立监听进程发送强制重连指令…"
                            refreshLocalState(forceRebind = true)
                            scope.launch {
                                delay(1700L)
                                monitorSnap = MonitorStateBridge.snapshot(context)
                                probeStatus = if (monitorSnap.listenerConnected) {
                                    "✅ 独立监听服务已重新连上系统！"
                                } else {
                                    "⚠ 手机系统未响应应用内重连，请点下方「去系统通知使用权」把 DuoLedger 开关关闭再打开一次"
                                }
                            }
                        }
                    }

                    if (notifAccess && !notifConnected) {
                        OutlinedButton(
                            onClick = {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("去系统通知使用权（关掉再开一次）", fontSize = 12.sp)
                        }
                    }

                    PermissionRow(
                        title = "短信读取（农行 / 建行 / 招行 / 福建农信）",
                        granted = smsGranted,
                        actionLabel = "授权"
                    ) {
                        permLauncher.launch(
                            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                        )
                    }

                    PermissionRow(
                        title = "通知发送权限（前台常驻保活）",
                        granted = postNotifGranted,
                        actionLabel = "授权"
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                        }
                    }

                    PermissionRow(
                        title = "忽略电池优化（防止息屏杀后台）",
                        granted = batteryIgnored,
                        actionLabel = "去设置"
                    ) {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                        runCatching { context.startActivity(intent) }.onFailure {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("独立进程前台常驻通知", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("像手表一样常驻通知栏，划掉界面后自动唤醒", fontSize = 12.sp, color = Color(0xFF64748B))
                        }
                        Switch(
                            checked = keepAlive,
                            onCheckedChange = { enabled ->
                                keepAlive = enabled
                                app.sessionStore.keepAliveEnabled = enabled
                                if (enabled) KeepAliveForegroundService.start(context)
                                else KeepAliveForegroundService.stop(context)
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("隐藏多任务卡片（防一键清理误杀）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("开启后一键清理后台不会划掉本软件，点桌面图标或通知栏可随时打开", fontSize = 12.sp, color = Color(0xFF64748B))
                        }
                        Switch(
                            checked = hideFromRecents,
                            onCheckedChange = { enabled ->
                                hideFromRecents = enabled
                                app.sessionStore.hideFromRecents = enabled
                                MainActivity.applyExcludeFromRecents(context, enabled)
                            }
                        )
                    }

                    if (!probeStatus.isNullOrBlank()) {
                        Text(
                            text = probeStatus!!,
                            fontSize = 12.sp,
                            color = if (probeStatus!!.startsWith("✅")) IncomeGreen else PrimaryBlue
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { refreshLocalState() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("刷新权限状态", fontSize = 12.sp)
                        }
                        Button(
                            onClick = {
                                if (!postNotifGranted) {
                                    probeStatus = "请先开启「通知发送权限」再自检"
                                    return@Button
                                }
                                val beforeTs = monitorSnap.lastProbeSuccessMs
                                probeStatus = "正在发送自检通知验证独立进程回调…"
                                LedgerNotificationListenerService.sendSelfProbeNotification(context)
                                scope.launch {
                                    delay(1800L)
                                    val latest = MonitorStateBridge.snapshot(context)
                                    monitorSnap = latest
                                    probeStatus = if (latest.lastProbeSuccessMs > beforeTs) {
                                        "✅ 实测独立监听通道畅通（系统回调耗时 ${latest.lastProbeLatencyMs}ms）"
                                    } else {
                                        "❌ 1.8秒内未收到系统回调：请先点「强制重连」或去通知使用权重新开关一次"
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("实测监听通道", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 2. OPPO & 荣耀专属保活清单
        item {
            MagicBentoCard(
                orderIndex = 1,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("OPPO（ColorOS）与 荣耀（MagicOS）手表级常驻建议", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("1. 推荐开启上方「独立进程前台常驻通知」+「隐藏多任务卡片」，以后点一键清理后台也不会误杀监听。", fontSize = 12.sp, color = PrimaryBlue, fontWeight = FontWeight.Medium)
                    Text("2. OPPO：设置 → 应用 → 应用管理 → DuoLedger → 耗电管理 → 开启「允许完全后台行为」与「允许自启动」。", fontSize = 12.sp, color = Color(0xFF334155))
                    Text("3. 荣耀：设置 → 应用 → 应用启动管理 → 找到 DuoLedger → 关闭自动管理，手动全开「允许自启动 / 关联启动 / 后台活动」。", fontSize = 12.sp, color = Color(0xFF334155))
                    Text("4. 微信内设置：微信 → 我 → 设置 → 消息通知 → 务必开启「接收新消息通知」和「通知显示消息详情」。", fontSize = 12.sp, color = Color(0xFF334155))
                }
            }
        }

        // 3. 同步队列与一键测试
        item {
            MagicBentoCard(
                orderIndex = 2,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("离线同步队列（待上传：$pendingCount 条）", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("规则 v$rulesVersion", fontSize = 12.sp, color = PrimaryBlue, fontWeight = FontWeight.SemiBold)
                    }
                    if (!statusBanner.isNullOrBlank()) {
                        Text(statusBanner!!, fontSize = 12.sp, color = PrimaryBlue)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                app.captureRulesStore.syncFromServer()
                                    .onSuccess { cfg ->
                                        rulesVersion = cfg.version
                                        statusBanner = "已同步远程捕获规则 v${cfg.version} 并通知独立监听进程热重载"
                                    }
                                    .onFailure { err ->
                                        statusBanner = "拉取规则失败：${err.message}"
                                    }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("从 VPS 热更新捕获规则（免重装）")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val (cnt, err) = app.syncManager.flushQueueNow()
                                    statusBanner = if (err == null) "同步完成：已上传 $cnt 条" else "同步失败：$err"
                                    refreshLocalState()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("立即同步队列")
                        }
                        OutlinedButton(
                            onClick = {
                                val testRecord = LocalEventRecord(
                                    clientEventId = UUID.randomUUID().toString(),
                                    sourceType = "notification",
                                    packageName = "com.tencent.mm",
                                    sender = "微信支付",
                                    rawText = "微信支付：已向测试商户付款1.00元",
                                    capturedAt = OffsetDateTime.now().toString(),
                                    syncStatus = PendingEventStore.STATUS_PENDING
                                )
                                app.pendingEventStore.enqueue(testRecord)
                                scope.launch {
                                    val (cnt, err) = app.syncManager.flushQueueNow()
                                    statusBanner = if (err == null) "已发送 1 元测试记账（上传 $cnt 条），可切回账本页查看" else "测试上传失败：$err"
                                    refreshLocalState()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("发 1 元测试单")
                        }
                    }
                }
            }
        }

        // 4. 实时监听通道诊断（跨进程同步，脱敏且绝不记录私聊内容）
        item {
            MagicBentoCard(
                orderIndex = 3,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("独立监听进程实时诊断", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        if (monitorSnap.lastProbeLatencyMs >= 0L) {
                            Text("自检 ${monitorSnap.lastProbeLatencyMs}ms", fontSize = 11.sp, color = IncomeGreen)
                        }
                    }
                    if (monitorSnap.diagnosticLogs.isEmpty()) {
                        Text(
                            text = "暂无实时诊断事件。可先点上方「实测监听通道」，或完成一笔微信/支付宝支付后回来查看。",
                            fontSize = 12.sp,
                            color = Color(0xFF64748B)
                        )
                    } else {
                        monitorSnap.diagnosticLogs.forEach { line ->
                            Text(
                                text = line,
                                fontSize = 11.5.sp,
                                color = when {
                                    line.contains("✅") || line.contains("✔") -> IncomeGreen
                                    line.contains("⚠") || line.contains("❌") -> ExpenseRed
                                    else -> Color(0xFF475569)
                                }
                            )
                        }
                    }
                    if (monitorSnap.recentExitReasons.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "系统记录的近期后台退出原因（Android 11+ 取证）",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            color = Color(0xFF334155)
                        )
                        monitorSnap.recentExitReasons.forEach { reason ->
                            Text(
                                text = reason,
                                fontSize = 11.sp,
                                color = Color(0xFF64748B)
                            )
                        }
                    }
                }
            }
        }

        item {
            Text("最近本地捕获日志", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }

        if (recentLogs.isEmpty()) {
            item {
                Text("暂无本地捕获记录，完成一笔支付或点击上方「发 1 元测试单」即可看到记录。", fontSize = 12.sp, color = Color(0xFF64748B))
            }
        } else {
            itemsIndexed(recentLogs, key = { _, it -> it.clientEventId }) { idx, log ->
                MagicBentoCard(
                    orderIndex = (idx + 4).coerceAtMost(8),
                    cornerRadius = 12.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${if (log.sourceType == "sms") "短信" else "通知"} · ${log.sender ?: log.packageName ?: ""}",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                            Text(
                                text = log.serverParseStatus ?: log.syncStatus,
                                fontSize = 12.sp,
                                color = if (log.syncStatus == PendingEventStore.STATUS_SYNCED) IncomeGreen else ExpenseRed
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(log.rawText, fontSize = 12.sp, color = Color(0xFF334155))
                        if (!log.errorMessage.isNullOrBlank()) {
                            Text("错误：${log.errorMessage}", fontSize = 11.sp, color = ExpenseRed)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    actionLabel: String,
    statusOverride: String? = null,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                text = statusOverride ?: if (granted) "已开启" else "未开启",
                fontSize = 12.sp,
                color = if (granted) IncomeGreen else ExpenseRed
            )
        }
        if (!granted) {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel, fontSize = 12.sp)
            }
        }
    }
}

private fun hasSmsPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
}

private fun hasPostNotifPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true
}

private fun isBatteryOptimizationIgnored(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}
