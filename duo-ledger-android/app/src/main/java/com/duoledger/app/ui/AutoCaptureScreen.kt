package com.duoledger.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    val monitorSnap by MonitorStateBridge.snapshots.collectAsState()
    val login = app.sessionStore.currentSession ?: return
    var exits by remember { mutableStateOf(emptyList<String>()) }

    var smsGranted by remember { mutableStateOf(hasSmsPermission(context)) }
    var postNotifGranted by remember { mutableStateOf(hasPostNotifPermission(context)) }
    var batteryIgnored by remember { mutableStateOf(isBatteryOptimizationIgnored(context)) }
    var keepAlive by remember { mutableStateOf(app.sessionStore.keepAliveEnabled) }
    LaunchedEffect(monitorSnap.foregroundRunning) { keepAlive = app.sessionStore.keepAliveEnabled }
    var hideFromRecents by remember { mutableStateOf(app.sessionStore.hideFromRecents) }

    var pendingCount by remember { mutableIntStateOf(0) }
    var legacyCount by remember { mutableIntStateOf(0) }
    var rejectedCount by remember { mutableIntStateOf(0) }
    var confirmImport by remember { mutableStateOf(false) }
    var recentLogs by remember { mutableStateOf(emptyList<LocalEventRecord>()) }
    val revision by app.pendingEventStore.revision.collectAsState()
    LaunchedEffect(login, revision) {
        val store = app.pendingEventStore
        val counts = withContext(Dispatchers.IO) {
            Triple(store.countPending(login.owner), store.countLegacy(login.owner), store.countRejected(login.owner))
        }
        pendingCount = counts.first
        legacyCount = counts.second
        rejectedCount = counts.third
        recentLogs = withContext(Dispatchers.IO) { store.getRecentLogs(login.owner) }
    }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var probeStatus by remember { mutableStateOf<String?>(null) }
    var rulesVersion by remember { mutableIntStateOf(CaptureFilters.currentRules().version) }

    fun refreshLocalState() {
        notifAccess = LedgerNotificationListenerService.isPermissionGranted(context)
        if (notifAccess) LedgerNotificationListenerService.requestRecovery(context)
        keepAlive = app.sessionStore.keepAliveEnabled
        smsGranted = hasSmsPermission(context)
        postNotifGranted = hasPostNotifPermission(context)
        batteryIgnored = isBatteryOptimizationIgnored(context)
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshLocalState()
    }

    LaunchedEffect(Unit) {
        exits = withContext(Dispatchers.IO) { MonitorStateBridge.readRecentExitReasons(context) }
        refreshLocalState()
    }

    fun reconnect() {
        probeStatus = "正在等待系统绑定通知监听…"
        LedgerNotificationListenerService.requestRecovery(context)
        scope.launch {
            val connected = withTimeoutOrNull(6000) { MonitorStateBridge.snapshots.first { it.listenerConnected } }
            probeStatus = if (connected != null) "✅ 系统已绑定通知监听，可再执行自检"
                else "⚠ 尚未收到绑定回调，请检查系统通知使用权"
        }
    }

    if (confirmImport) {
        AlertDialog(
            onDismissRequest = { confirmImport = false },
            title = { Text("确认旧记录归属") },
            text = { Text("旧版本未记录所属账号。仅当全部 $legacyCount 条待上传记录均属于当前账号 ${app.sessionStore.currentUser?.username} 时才确认。暂不导入会继续保留在本机。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmImport = false
                    app.ioScope.launch {
                        if (app.sessionStore.currentSession !== login) return@launch
                        try {
                            app.pendingEventStore.claimLegacy(login.owner)
                            app.syncManager.triggerImmediateSync()
                        } catch (e: Exception) {
                            MonitorStateBridge.appendDiagnostic("导入或调度未完成 · ${e.javaClass.simpleName}")
                        }
                    }
                }) { Text("确认并补传") }
            },
            dismissButton = { TextButton(onClick = { confirmImport = false }) { Text("暂不导入") } }
        )
    }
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
    val monitorAlive = monitorSnap.foregroundRunning
    val isFullyOnline = notifAccess && notifConnected

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (legacyCount > 0) {
            item(key = "legacy") {
                OutlinedButton(onClick = { confirmImport = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("有 $legacyCount 条旧版记录待确认归属")
                }
            }
        }
        item(key = "header") {
            ModuleTopBar(
                title = "自动记账",
                subtitle = "${Build.MANUFACTURER} ${Build.MODEL}",
                leadingIcon = Icons.Rounded.NotificationsActive,
                leadingTint = if (isFullyOnline) PrimaryBlue else ExpenseRed,
                trailingIcon = Icons.Rounded.Refresh,
                onTrailingClick = { refreshLocalState() }
            )
        }

        // 2. 顶部监听状态渐变主卡
        item(key = "hero_status") {
            CaptureStatusHeroCard(
                online = isFullyOnline,
                notifAccess = notifAccess,
                monitorAlive = monitorAlive,
                lastProbeLatencyMs = monitorSnap.lastProbeLatencyMs,
                onProbe = {
                    if (!postNotifGranted) {
                        probeStatus = "请先开启「通知发送权限」再自检"
                        return@CaptureStatusHeroCard
                    }
                    val beforeTs = monitorSnap.lastProbeSuccessMs
                    probeStatus = "正在等待系统回调…"
                    LedgerNotificationListenerService.sendSelfProbeNotification(context)
                    scope.launch {
                        val latest = withTimeoutOrNull(6000) {
                            MonitorStateBridge.snapshots.first { it.lastProbeSuccessMs > beforeTs }
                        }
                        probeStatus = if (latest != null) "✅ 通道畅通，耗时 ${latest.lastProbeLatencyMs}ms"
                            else "⚠ 未收到回调，请检查通知使用权及自检通知渠道"
                    }
                },
                onRebindOrGrant = {
                    if (!notifAccess) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    } else {
                        reconnect()
                    }
                }
            )
        }

        if (!probeStatus.isNullOrBlank()) {
            item(key = "probe_banner") {
                val isOk = probeStatus!!.startsWith("✅")
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isOk) MintSoft else LilacSoft,
                    border = BorderStroke(1.dp, (if (isOk) IncomeGreen else PrimaryBlue).copy(alpha = 0.25f))
                ) {
                    Text(
                        text = probeStatus!!,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isOk) IncomeGreen else PrimaryBlue
                    )
                }
            }
        }

        // 3. 双色粉彩快捷操作卡（待上传队列 & 远程热更新规则）
        item(key = "pastel_tiles") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PastelStatTile(
                    label = "离线同步队列",
                    value = "$pendingCount 条",
                    sublabel = "点击立即上传",
                    icon = Icons.Rounded.CloudUpload,
                    containerColor = LilacSoft,
                    iconBgColor = PrimaryBlue,
                    onClick = {
                        scope.launch {
                            val (cnt, err) = app.syncManager.flushQueueNow()
                            statusBanner = if (err == null) "同步完成：已上传 $cnt 条" else "同步失败：$err"
                            refreshLocalState()
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                PastelStatTile(
                    label = "远程捕获规则",
                    value = "v$rulesVersion",
                    sublabel = "点击热更新规则",
                    icon = Icons.Rounded.AutoAwesome,
                    containerColor = MintSoft,
                    iconBgColor = IncomeGreen,
                    onClick = {
                        scope.launch {
                            app.captureRulesStore.syncFromServer()
                                .onSuccess { cfg ->
                                    rulesVersion = cfg.version
                                    statusBanner = "已同步远程捕获规则 v${cfg.version}，已即时生效"
                                }
                                .onFailure { err ->
                                    statusBanner = "拉取规则失败：${err.message}"
                                }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (!statusBanner.isNullOrBlank()) {
            item(key = "status_banner") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = LilacSoft,
                    border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.2f))
                ) {
                    Text(
                        text = statusBanner!!,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        fontSize = 12.sp,
                        color = PrimaryBlue,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // 4. 必备权限与后台保活（洁净柔白分组大卡）
        item(key = "permissions_card") {
            SoftSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "必备权限与后台保活",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp,
                        color = TextPrimary
                    )

                    CapturePermissionRow(
                        icon = Icons.Rounded.NotificationsActive,
                        iconBg = LilacSoft,
                        iconTint = PrimaryBlue,
                        title = "通知栏读取（微信 / 支付宝 / 银行）",
                        granted = isFullyOnline,
                        statusOverride = when {
                            !notifAccess -> "未开启"
                            notifConnected -> "已开启 · 监听在线"
                            else -> "已授权但系统未绑定（点右侧重连）"
                        },
                        actionLabel = if (!notifAccess) "去开启" else "重连"
                    ) {
                        if (!notifAccess) {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } else {
                            reconnect()
                        }
                    }

                    if (notifAccess && !notifConnected) {
                        OutlinedButton(
                            onClick = {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("去系统通知使用权（关掉再开一次）", fontSize = 12.sp)
                        }
                    }

                    CapturePermissionRow(
                        icon = Icons.Rounded.Sms,
                        iconBg = MintSoft,
                        iconTint = IncomeGreen,
                        title = "接收银行短信（农行 / 建行 / 招行 / 农信）",
                        granted = smsGranted,
                        actionLabel = "授权"
                    ) {
                        permLauncher.launch(
                            arrayOf(Manifest.permission.RECEIVE_SMS)
                        )
                    }

                    CapturePermissionRow(
                        icon = Icons.Rounded.NotificationsNone,
                        iconBg = PeachSoft,
                        iconTint = ExpenseRed,
                        title = "通知发送权限（前台常驻保活）",
                        granted = postNotifGranted,
                        actionLabel = "授权"
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                        }
                    }

                    CapturePermissionRow(
                        icon = Icons.Rounded.BatteryChargingFull,
                        iconBg = Color(0xFFF3F9E6),
                        iconTint = LimeDeep,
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

                    HorizontalDivider(color = Color(0xFFEFEDF6))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text("前台自动记账监测", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = TextPrimary)
                            Text("开启后显示监测通知。可随时关闭，系统仍可回收进程。", fontSize = 11.5.sp, color = TextSecondary)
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
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text("隐藏多任务卡片", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = TextPrimary)
                            Text("推荐保留可见卡片，方便在系统中加锁", fontSize = 11.5.sp, color = TextSecondary)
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
                            scope.launch {
                                app.capture(login) { listOf(testRecord) }
                                statusBanner = "已提交测试单，请查看下方同步状态"
                                refreshLocalState()
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("发送 1 元测试单验证上传链路", fontSize = 12.5.sp)
                    }
                }
            }
        }

        // 5. OPPO & 荣耀专属保活清单
        item(key = "oem_tips") {
            SoftSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("OPPO 与荣耀后台设置", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = TextPrimary)
                    Text("1. OPPO：在多任务把 DuoLedger 加锁，允许后台活动和自启动。", fontSize = 12.sp, color = PrimaryBlue, fontWeight = FontWeight.Medium)
                    Text("2. 荣耀：应用启动管理关闭自动管理，手动全开「自启动 / 关联启动 / 后台活动」，多任务卡片保持可见并加锁。", fontSize = 12.sp, color = TextSecondary)
                    Text("3. 微信设置：我 → 设置 → 消息通知 → 开启「接收新消息通知」和「通知显示消息详情」。", fontSize = 12.sp, color = TextSecondary)
                }
            }
        }

        // 6. 实时监听通道诊断与 Android 11+ 系统退出取证
        item(key = "diagnostics") {
            SoftSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("通知监听实时诊断", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = TextPrimary)
                        if (monitorSnap.lastProbeLatencyMs >= 0L) {
                            Text(
                                text = "自检 ${monitorSnap.lastProbeLatencyMs}ms",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = IncomeGreen,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(MintSoft)
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text("本次运行 · 最近采集 ${monitorSnap.lastCapture} · 巡检 ${monitorSnap.lastWorker}", fontSize = 12.sp, color = TextSecondary)
                    Text("最近上传 ${monitorSnap.lastSync} · 已隔离 $rejectedCount 条", fontSize = 12.sp, color = TextSecondary)
                    monitorSnap.lastError?.let { Text(it, fontSize = 12.sp, color = ExpenseRed) }
                    if (monitorSnap.diagnosticLogs.isEmpty()) {
                        Text(
                            text = "暂无实时诊断事件。可先点上方「实测通道」，或完成一笔微信/支付宝支付后回来查看。",
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    } else {
                        monitorSnap.diagnosticLogs.forEach { line ->
                            Text(
                                text = line,
                                fontSize = 11.5.sp,
                                color = when {
                                    line.contains("✅") || line.contains("✔") -> IncomeGreen
                                    line.contains("⚠") || line.contains("❌") -> ExpenseRed
                                    else -> TextSecondary
                                }
                            )
                        }
                    }
                    if (exits.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        HorizontalDivider(color = Color(0xFFEFEDF6))
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "系统记录的近期后台退出原因（Android 11+ 取证）",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.5.sp,
                            color = TextPrimary
                        )
                        exits.forEach { reason ->
                            Text(
                                text = reason,
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }
        }

        // 7. 最近本地捕获日志
        item(key = "logs_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("最近本地捕获日志", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = TextPrimary)
                Text("${recentLogs.size} 条", fontSize = 12.sp, color = TextSecondary)
            }
        }

        if (recentLogs.isEmpty()) {
            item(key = "logs_empty") {
                SoftSurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                    Text(
                        text = "暂无本地捕获记录，完成一笔支付或点击上方「发送 1 元测试单」即可看到记录。",
                        modifier = Modifier.padding(16.dp),
                        fontSize = 12.5.sp,
                        color = TextSecondary
                    )
                }
            }
        } else {
            itemsIndexed(recentLogs, key = { _, it -> it.clientEventId }) { _, log ->
                val synced = log.syncStatus == PendingEventStore.STATUS_SYNCED
                val isSms = log.sourceType == "sms"
                SoftSurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(if (isSms) MintSoft else LilacSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isSms) Icons.Rounded.Sms else Icons.Rounded.MarkEmailRead,
                                contentDescription = null,
                                tint = if (isSms) IncomeGreen else PrimaryBlue,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isSms) "银行短信" else "通知 · ${log.packageName.orEmpty()}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = log.serverParseStatus ?: log.syncStatus,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (synced) IncomeGreen else ExpenseRed,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (synced) MintSoft else PeachSoft)
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                            Text(log.capturedAt.take(19).replace('T', ' '), fontSize = 12.sp, color = TextSecondary)
                            if (!log.errorMessage.isNullOrBlank()) {
                                Text("上传未完成或已隔离，请检查同步状态", fontSize = 11.sp, color = ExpenseRed)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptureStatusHeroCard(
    online: Boolean,
    notifAccess: Boolean,
    monitorAlive: Boolean,
    lastProbeLatencyMs: Long,
    onProbe: () -> Unit,
    onRebindOrGrant: () -> Unit
) {
    val shape = RoundedCornerShape(26.dp)
    val bg = if (online) {
        Brush.linearGradient(
            colors = listOf(Color(0xFF1B1730), Color(0xFF2D2560), Color(0xFF5A3FE0)),
            start = Offset(0f, 0f),
            end = Offset(1050f, 700f)
        )
    } else {
        Brush.linearGradient(
            colors = listOf(Color(0xFF3E1920), Color(0xFF8B2E2B), Color(0xFFDE5B45)),
            start = Offset(0f, 0f),
            end = Offset(1050f, 700f)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 18.dp,
                shape = shape,
                ambientColor = (if (online) PrimaryBlue else ExpenseRed).copy(alpha = 0.30f),
                spotColor = (if (online) PrimaryBlue else ExpenseRed).copy(alpha = 0.38f)
            )
            .clip(shape)
            .background(bg)
            .border(1.dp, Color.White.copy(alpha = 0.18f), shape)
            .padding(18.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (online) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = if (online) LimeAccent else Color(0xFFFFD1C7),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (online) "监听在线" else if (!notifAccess) "未授权通知使用权" else "监听通道已断开",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (monitorAlive) "前台监测已开启" else "前台监测未运行",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Text(
                text = when {
                    online && lastProbeLatencyMs >= 0L -> "通知监听已连接 · 最近自检 ${lastProbeLatencyMs}ms"
                    online -> "通知监听已连接 · 可点击下方实测通道"
                    !notifAccess -> "请先授予「通知使用权」，授予后自动开启无感记账与听歌读取"
                    else -> "通知监听暂未绑定，点「重新绑定」或去系统通知使用权重新开关一次"
                },
                color = Color.White.copy(alpha = 0.84f),
                fontSize = 12.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .bouncyClickable(pressedScale = 0.95f, onClick = onProbe)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (online) LimeAccent else Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "实测监听通道",
                        color = InkDark,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .bouncyClickable(pressedScale = 0.95f, onClick = onRebindOrGrant)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (!notifAccess) "去开启权限" else "重新绑定",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun CapturePermissionRow(
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    granted: Boolean,
    actionLabel: String,
    statusOverride: String? = null,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Text(
                text = statusOverride ?: if (granted) "已开启" else "未开启",
                fontSize = 11.5.sp,
                color = if (granted) IncomeGreen else ExpenseRed
            )
        }
        if (granted) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(MintSoft)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text("正常", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = IncomeGreen)
            }
        } else {
            Box(
                modifier = Modifier
                    .bouncyClickable(pressedScale = 0.92f, onClick = onAction)
                    .clip(RoundedCornerShape(999.dp))
                    .background(PrimaryBlue)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(actionLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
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
