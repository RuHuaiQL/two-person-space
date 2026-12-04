package com.duoledger.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.capture.KeepAliveForegroundService
import com.duoledger.app.capture.LedgerNotificationListenerService
import com.duoledger.app.capture.LocalMusicSnapshot
import com.duoledger.app.capture.MonitorStateBridge
import com.duoledger.app.data.MusicHistoryItemDto
import com.duoledger.app.data.MusicMemberPresenceDto
import com.duoledger.app.data.MusicSettingsDto
import com.duoledger.app.data.MusicSettingsPatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun MusicScreen() {
    val app = DuoLedgerApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var presenceItems by remember { mutableStateOf<List<MusicMemberPresenceDto>>(emptyList()) }
    var settings by remember { mutableStateOf(MusicSettingsDto()) }
    var historyItems by remember { mutableStateOf<List<MusicHistoryItemDto>>(emptyList()) }
    var historyHiddenByPrivacy by remember { mutableStateOf(false) }
    var historyFilter by remember { mutableStateOf("all") } // "all" | "partner" | "self"
    var localMusic by remember { mutableStateOf(MonitorStateBridge.readLocalMusic()) }

    var captureEnabled by remember { mutableStateOf(app.sessionStore.musicCaptureEnabled) }
    var includeBilibili by remember { mutableStateOf(app.sessionStore.musicIncludeBilibili) }
    var statusTip by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    val partner = presenceItems.firstOrNull { !it.isSelf }
    val selfPresence = presenceItems.firstOrNull { it.isSelf }

    fun loadAll(showSpinner: Boolean = false) {
        scope.launch {
            if (showSpinner) loading = true
            runCatching {
                val nowList = app.api.getMusicNowPlaying()
                presenceItems = nowList.items
                settings = app.api.getMusicSettings()

                val targetUserId = when (historyFilter) {
                    "partner" -> nowList.items.firstOrNull { !it.isSelf }?.userId
                    "self" -> nowList.items.firstOrNull { it.isSelf }?.userId
                    else -> null
                }
                val hist = app.api.getMusicHistory(userId = targetUserId, page = 1, pageSize = 20)
                historyItems = hist.items
                historyHiddenByPrivacy = hist.hiddenByPrivacy
                statusTip = null
            }.onFailure { err ->
                statusTip = "同步失败：${err.message ?: err.javaClass.simpleName}"
            }
            localMusic = MonitorStateBridge.readLocalMusic()
            loading = false
        }
    }

    // 监听 :monitor 进程跨进程广播，实时刷新本机识别结果
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                localMusic = MonitorStateBridge.readLocalMusic()
            }
        }
        val filter = IntentFilter(MonitorStateBridge.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    // 前台每 5 秒轮询拉取一次对方听歌状态
    LaunchedEffect(historyFilter) {
        loadAll(showSpinner = true)
        while (isActive) {
            delay(5_000L)
            loadAll(showSpinner = false)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(SurfaceBg)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("听歌状态", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (loading) "刷新中…" else "每 5 秒自动刷新 · 功能预览版",
                        fontSize = 12.sp,
                        color = Color(0xFF64748B)
                    )
                }
                OutlinedButton(onClick = { loadAll(showSpinner = true) }) {
                    Text("刷新")
                }
            }
        }

        if (!statusTip.isNullOrBlank()) {
            item {
                Text(statusTip!!, fontSize = 12.sp, color = ExpenseRed)
            }
        }

        // 1. 对方正在听
        item {
            PresenceCard(
                title = partner?.displayName?.let { "$it 正在听" } ?: "对方正在听",
                presence = partner,
                emptyText = "暂未获取到对方状态"
            )
        }

        // 2. 本机捕获与隐私开关
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("本机捕获与隐私控制", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)

                    val notifGranted = LedgerNotificationListenerService.isPermissionGranted(context)
                    if (!notifGranted) {
                        Text(
                            "⚠ 尚未开启「通知使用权」，请先到「自动记账」页开启后即可读取本机听歌。",
                            fontSize = 12.sp,
                            color = ExpenseRed
                        )
                    }

                    LocalCaptureSummary(localMusic = localMusic, serverSelf = selfPresence)

                    Button(
                        onClick = {
                            KeepAliveForegroundService.notifyMusicResync(context)
                            scope.launch {
                                delay(1200L)
                                loadAll(showSpinner = false)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("立即检测并上报本机播放")
                    }

                    HorizontalDivider(color = Color(0xFFE2E8F0))

                    ToggleRow(
                        title = "公开我正在听的歌",
                        subtitle = "关闭后对方仅看到“已隐藏”，自己仍可见",
                        checked = settings.shareNowPlaying,
                        onCheckedChange = { checked ->
                            settings = settings.copy(shareNowPlaying = checked)
                            scope.launch {
                                runCatching {
                                    settings = app.api.patchMusicSettings(MusicSettingsPatch(shareNowPlaying = checked))
                                    loadAll(showSpinner = false)
                                }.onFailure { statusTip = "保存隐私设置失败：${it.message}" }
                            }
                        }
                    )

                    ToggleRow(
                        title = "公开我的听歌历史",
                        subtitle = "关闭后对方无法查看你的历史列表",
                        checked = settings.shareHistory,
                        onCheckedChange = { checked ->
                            settings = settings.copy(shareHistory = checked)
                            scope.launch {
                                runCatching {
                                    settings = app.api.patchMusicSettings(MusicSettingsPatch(shareHistory = checked))
                                    loadAll(showSpinner = false)
                                }.onFailure { statusTip = "保存隐私设置失败：${it.message}" }
                            }
                        }
                    )

                    ToggleRow(
                        title = "本机开启听歌自动捕获",
                        subtitle = "关闭后本机不再读取或上报音乐会话",
                        checked = captureEnabled,
                        onCheckedChange = { checked ->
                            captureEnabled = checked
                            app.sessionStore.musicCaptureEnabled = checked
                            KeepAliveForegroundService.notifyMusicResync(context)
                        }
                    )

                    ToggleRow(
                        title = "识别 B 站听歌",
                        subtitle = "本地强正/负向过滤 + 服务端灰区缓存/LLM 兜底",
                        checked = includeBilibili,
                        onCheckedChange = { checked ->
                            includeBilibili = checked
                            app.sessionStore.musicIncludeBilibili = checked
                            KeepAliveForegroundService.notifyMusicResync(context)
                        }
                    )
                }
            }
        }

        // 3. 最近听歌历史
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("最近听歌历史", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = historyFilter == "all",
                        onClick = { historyFilter = "all" },
                        label = { Text("全部", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = historyFilter == "partner",
                        onClick = { historyFilter = "partner" },
                        label = { Text("对方", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = historyFilter == "self",
                        onClick = { historyFilter = "self" },
                        label = { Text("自己", fontSize = 12.sp) }
                    )
                }
            }
        }

        if (historyHiddenByPrivacy) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Text(
                        "对方已关闭听歌历史公开。",
                        modifier = Modifier.padding(14.dp),
                        fontSize = 13.sp,
                        color = Color(0xFF64748B)
                    )
                }
            }
        } else if (historyItems.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Text(
                        "暂无听歌历史记录，打开网易云 / 酷狗 / B 站听首歌试试。",
                        modifier = Modifier.padding(14.dp),
                        fontSize = 13.sp,
                        color = Color(0xFF64748B)
                    )
                }
            }
        } else {
            items(historyItems, key = { it.id }) { item ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(item.trackTitle, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        val metaLine = listOfNotNull(
                            item.artist?.takeIf { it.isNotBlank() },
                            musicAppDisplayName(item.sourceApp),
                            item.userDisplayName
                        ).joinToString(" · ")
                        Text(metaLine, fontSize = 12.sp, color = Color(0xFF64748B))
                        Text(
                            formatLocalDateTime(item.startedAt),
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun PresenceCard(
    title: String,
    presence: MusicMemberPresenceDto?,
    emptyText: String
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                if (presence != null) {
                    val (label, color) = presenceStatusBadge(presence)
                    Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color)
                }
            }

            if (presence == null) {
                Text(emptyText, fontSize = 13.sp, color = Color(0xFF64748B))
            } else if (!presence.visible || presence.status == "hidden") {
                Text("对方已关闭「正在听」状态共享", fontSize = 13.sp, color = Color(0xFF64748B))
            } else if (presence.trackTitle.isNullOrBlank()) {
                Text("暂无播放记录", fontSize = 13.sp, color = Color(0xFF64748B))
            } else {
                Text(presence.trackTitle, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                val sub = listOfNotNull(
                    presence.artist?.takeIf { it.isNotBlank() },
                    presence.album?.takeIf { it.isNotBlank() }
                ).joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(sub, fontSize = 13.sp, color = Color(0xFF475569))
                }
                val info = listOfNotNull(
                    musicAppDisplayName(presence.sourceApp),
                    presence.deviceName?.takeIf { it.isNotBlank() },
                    presence.updatedAt?.let { "更新于 ${formatLocalDateTime(it)}" }
                ).joinToString(" · ")
                if (info.isNotBlank()) {
                    Text(info, fontSize = 12.sp, color = Color(0xFF94A3B8))
                }
            }
        }
    }
}

@Composable
private fun LocalCaptureSummary(
    localMusic: LocalMusicSnapshot,
    serverSelf: MusicMemberPresenceDto?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFF8FAFC), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        val currentTitle = localMusic.trackTitle.ifBlank { serverSelf?.trackTitle.orEmpty() }
        val currentArtist = localMusic.artist.ifBlank { serverSelf?.artist.orEmpty() }
        val currentApp = localMusic.sourceApp.ifBlank { serverSelf?.sourceApp.orEmpty() }

        Text(
            text = if (currentTitle.isBlank()) "本机当前：未检测到音乐播放"
            else "本机识别：$currentTitle${if (currentArtist.isNotBlank()) " - $currentArtist" else ""}",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        val detail = listOfNotNull(
            musicAppDisplayName(currentApp),
            localMusic.lastDecision.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
        if (detail.isNotBlank()) {
            Text(detail, fontSize = 12.sp, color = Color(0xFF64748B))
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp, color = Color(0xFF64748B))
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun presenceStatusBadge(p: MusicMemberPresenceDto): Pair<String, Color> = when {
    !p.visible || p.status == "hidden" -> "已隐藏" to Color(0xFF94A3B8)
    p.status == "playing" && p.isStale -> "可能已停播" to Color(0xFFD97706)
    p.status == "playing" -> "正在播放" to IncomeGreen
    p.status == "paused" -> "已暂停" to PrimaryBlue
    else -> "最近听过" to Color(0xFF64748B)
}

private fun musicAppDisplayName(sourceApp: String?): String? = when (sourceApp) {
    "netease" -> "网易云音乐"
    "kugou" -> "酷狗音乐"
    "kugou_lite" -> "酷狗概念版"
    "bilibili" -> "Bilibili"
    "other" -> "其他播放器"
    null, "" -> null
    else -> sourceApp
}
