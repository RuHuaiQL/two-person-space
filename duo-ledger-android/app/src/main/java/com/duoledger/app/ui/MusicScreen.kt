/*
 * 磨砂浮光黑胶唱片音乐卡片与听歌页面
 * Adapted from:
 * - From Uiverse.io by Tsiangana - https://uiverse.io/Tsiangana/modern-monkey-77
 *   MIT License, Copyright (c) Tsiangana (Tsiangana Zau)
 * - From Uiverse.io by TheAbieza - https://uiverse.io/TheAbieza/nasty-vampirebat-71
 *   MIT License, Copyright (c) TheAbieza
 */
package com.duoledger.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val OrbPurple = Color(0xFF8319A3)
private val OrbMint = Color(0xFF1DD195)
private val VinylTraySage = Color(0xFFABC4AA)
private val VinylDiscBrown = Color(0xFF675D50)
private val VinylCream = Color(0xFFF3DEBA)

@Composable
fun MusicScreen() {
    val app = DuoLedgerApp.instance
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var isForeground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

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

    fun showTransientTip(msg: String) {
        statusTip = msg
        scope.launch {
            delay(2500L)
            if (statusTip == msg) statusTip = null
        }
    }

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
            }.onFailure { err ->
                statusTip = "同步失败：${err.message ?: err.javaClass.simpleName}"
            }
            localMusic = MonitorStateBridge.readLocalMusic()
            loading = false
        }
    }

    suspend fun pollNowPlayingOnly(refreshHistory: Boolean) {
        runCatching {
            val prevSig = presenceItems.joinToString("|") { "${it.userId}:${it.status}:${it.trackTitle}:${it.updatedAt}" }
            val nowList = app.api.getMusicNowPlaying()
            presenceItems = nowList.items
            val nextSig = nowList.items.joinToString("|") { "${it.userId}:${it.status}:${it.trackTitle}:${it.updatedAt}" }

            if (refreshHistory || prevSig != nextSig) {
                val targetUserId = when (historyFilter) {
                    "partner" -> nowList.items.firstOrNull { !it.isSelf }?.userId
                    "self" -> nowList.items.firstOrNull { it.isSelf }?.userId
                    else -> null
                }
                val hist = app.api.getMusicHistory(userId = targetUserId, page = 1, pageSize = 20)
                historyItems = hist.items
                historyHiddenByPrivacy = hist.hiddenByPrivacy
            }
        }
        localMusic = MonitorStateBridge.readLocalMusic()
    }

    // 绑定 Activity 生命周期：切到后台或息屏时立即暂停轮询与动画，避免触发 ColorOS/MagicOS 耗电强停
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isForeground = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> isForeground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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

    // 仅在前台可见 (RESUMED) 时每 5 秒轻量轮询；切后台或锁屏自动停止零网络请求
    LaunchedEffect(historyFilter, isForeground) {
        if (!isForeground) return@LaunchedEffect
        loadAll(showSpinner = presenceItems.isEmpty())
        var tick = 0
        while (isActive) {
            delay(5_000L)
            tick++
            pollNowPlayingOnly(refreshHistory = (tick % 6 == 0))
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            ModuleTopBar(
                title = "双人听歌",
                subtitle = if (loading) "同步中…" else "磨砂黑胶 · 前台自动同步",
                leadingIcon = Icons.Rounded.Headphones,
                leadingTint = PrimaryBlue,
                trailingIcon = Icons.Rounded.Refresh,
                trailingSpinning = loading,
                onTrailingClick = { loadAll(showSpinner = true) }
            )
        }

        if (!statusTip.isNullOrBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = LilacSoft,
                    border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.22f))
                ) {
                    Text(
                        text = statusTip!!,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = PrimaryBlue
                    )
                }
            }
        }

        // 1. 对方磨砂黑胶卡片
        item {
            val partnerLabel = partner?.let { "${friendlyMemberName(it.displayName, it.username)}（对方）" } ?: "对方"
            VinylMusicCard(
                roleLabel = partnerLabel,
                presence = partner,
                isSelfCard = false,
                animate = isForeground,
                onViewHistory = { historyFilter = "partner" },
                onPrimaryAction = {
                    loadAll(showSpinner = true)
                    showTransientTip("已刷新对方最新听歌状态")
                }
            )
        }

        // 2. 本人磨砂黑胶卡片
        item {
            val selfLabel = selfPresence?.let { "${friendlyMemberName(it.displayName, it.username)}（我）" } ?: "我"
            VinylMusicCard(
                roleLabel = selfLabel,
                presence = selfPresence,
                isSelfCard = true,
                animate = isForeground,
                onViewHistory = { historyFilter = "self" },
                onPrimaryAction = {
                    KeepAliveForegroundService.notifyMusicResync(context)
                    showTransientTip("正在检测本机播放…")
                    scope.launch {
                        delay(1200L)
                        loadAll(showSpinner = false)
                    }
                },
                onTogglePrivacy = {
                    val next = !settings.shareNowPlaying
                    settings = settings.copy(shareNowPlaying = next)
                    scope.launch {
                        runCatching {
                            settings = app.api.patchMusicSettings(MusicSettingsPatch(shareNowPlaying = next))
                            showTransientTip(if (next) "已开启「正在听」公开" else "已隐藏「正在听」状态")
                            loadAll(showSpinner = false)
                        }.onFailure { statusTip = "切换隐私失败：${it.message}" }
                    }
                }
            )
        }

        // 3. 双色粉彩隐私快捷卡（呼应第二张参考图右屏双卡）
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PastelStatTile(
                    label = "正在听隐私",
                    value = if (settings.shareNowPlaying) "已公开" else "已隐藏",
                    sublabel = "点击切换对方可见性",
                    icon = if (settings.shareNowPlaying) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    containerColor = if (settings.shareNowPlaying) LilacSoft else Color(0xFFF1EFF7),
                    iconBgColor = if (settings.shareNowPlaying) PrimaryBlue else TextMuted,
                    onClick = {
                        val next = !settings.shareNowPlaying
                        settings = settings.copy(shareNowPlaying = next)
                        scope.launch {
                            runCatching {
                                settings = app.api.patchMusicSettings(MusicSettingsPatch(shareNowPlaying = next))
                                showTransientTip(if (next) "已公开我正在听的歌" else "已隐藏我正在听的歌")
                                loadAll(showSpinner = false)
                            }.onFailure { statusTip = "保存隐私设置失败：${it.message}" }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                PastelStatTile(
                    label = "历史记录隐私",
                    value = if (settings.shareHistory) "已公开" else "已隐藏",
                    sublabel = "点击切换历史可见性",
                    icon = Icons.Default.History,
                    containerColor = if (settings.shareHistory) MintSoft else PeachSoft,
                    iconBgColor = if (settings.shareHistory) IncomeGreen else ExpenseRed,
                    onClick = {
                        val next = !settings.shareHistory
                        settings = settings.copy(shareHistory = next)
                        scope.launch {
                            runCatching {
                                settings = app.api.patchMusicSettings(MusicSettingsPatch(shareHistory = next))
                                showTransientTip(if (next) "已公开我的听歌历史" else "已隐藏我的听歌历史")
                                loadAll(showSpinner = false)
                            }.onFailure { statusTip = "保存隐私设置失败：${it.message}" }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 4. 捕获诊断与本机开关（柔白大圆角卡片）
        item {
            SoftSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("本机捕获与识别", fontWeight = FontWeight.ExtraBold, fontSize = 15.5.sp, color = TextPrimary)

                    val notifGranted = LedgerNotificationListenerService.isPermissionGranted(context)
                    if (!notifGranted) {
                        Text(
                            "⚠ 尚未开启「通知使用权」，请先到「自动记账」页开启后即可读取本机听歌。",
                            fontSize = 12.sp,
                            color = ExpenseRed
                        )
                    }

                    LocalCaptureSummary(localMusic = localMusic, serverSelf = selfPresence)

                    HorizontalDivider(color = Color(0xFFEFEDF6))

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
                        subtitle = "本地过滤 + 15 秒驻留 + 服务端 LLM 兜底",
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

        // 5. 最近听歌历史（呼应第二张参考图右屏 Last Added 列表）
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("最近听歌历史", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = TextPrimary)
                SegmentedPillSwitch(
                    options = listOf(
                        "all" to "全部",
                        "partner" to (partner?.let { friendlyMemberName(it.displayName, it.username) } ?: "对方"),
                        "self" to (selfPresence?.let { friendlyMemberName(it.displayName, it.username) } ?: "自己")
                    ),
                    selected = historyFilter,
                    onSelect = { historyFilter = it },
                    activeColorProvider = { PrimaryBlue }
                )
            }
        }

        if (historyHiddenByPrivacy) {
            item {
                SoftSurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                    Text(
                        "对方已关闭听歌历史公开。",
                        modifier = Modifier.padding(16.dp),
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                }
            }
        } else if (historyItems.isEmpty()) {
            item {
                SoftSurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                    Text(
                        "暂无听歌历史记录，打开网易云 / 酷狗 / B 站听首歌试试。",
                        modifier = Modifier.padding(16.dp),
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                }
            }
        } else {
            items(historyItems, key = { it.id }) { item ->
                val badgeBg = when (item.sourceApp) {
                    "netease" -> PeachSoft
                    "kugou", "kugou_lite" -> MintSoft
                    "bilibili" -> Color(0xFFFDEAF2)
                    else -> LilacSoft
                }
                val badgeTint = when (item.sourceApp) {
                    "netease" -> ExpenseRed
                    "kugou", "kugou_lite" -> IncomeGreen
                    "bilibili" -> Color(0xFFEC4899)
                    else -> PrimaryBlue
                }
                SoftSurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(badgeBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = badgeTint,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = item.trackTitle,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.5.sp,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val metaLine = listOfNotNull(
                                item.artist?.takeIf { it.isNotBlank() },
                                musicAppDisplayName(item.sourceApp),
                                friendlyMemberName(item.userDisplayName)
                            ).joinToString(" · ")
                            Text(
                                text = metaLine,
                                fontSize = 11.5.sp,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = formatRelativeTime(item.startedAt) ?: formatLocalDateTime(item.startedAt),
                            fontSize = 11.sp,
                            color = TextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VinylMusicCard(
    roleLabel: String,
    presence: MusicMemberPresenceDto?,
    isSelfCard: Boolean,
    animate: Boolean,
    onViewHistory: () -> Unit,
    onPrimaryAction: () -> Unit,
    onTogglePrivacy: (() -> Unit)? = null
) {
    val isHidden = presence != null && (!presence.visible || presence.status == "hidden")
    val isPlayingLive = presence != null && presence.visible && presence.status == "playing" && !presence.isStale
    val shouldAnimate = animate && isPlayingLive
    val hasTrack = presence != null && !isHidden && !presence.trackTitle.isNullOrBlank()
    val (statusLabel, statusColor) = presence?.let { presenceStatusBadge(it) } ?: ("暂无状态" to Color(0xFF94A3B8))

    // 浮光光球轨道动画（仅在前台可见且正在播放时逐帧漂浮，切后台或暂停立刻停帧省电）
    var orbPhase by remember { mutableFloatStateOf(0.6f) }
    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) return@LaunchedEffect
        var lastFrame = 0L
        val radPerSec = (2.0 * PI / 6.8).toFloat()
        while (isActive) {
            withFrameNanos { frameNanos ->
                if (lastFrame != 0L) {
                    val deltaSec = (frameNanos - lastFrame) / 1_000_000_000f
                    orbPhase = (orbPhase + deltaSec * radPerSec) % (2.0 * PI).toFloat()
                }
                lastFrame = frameNanos
            }
        }
    }
    val orbAlpha by animateFloatAsState(
        targetValue = if (isPlayingLive) 0.52f else 0.20f,
        animationSpec = tween(420),
        label = "orbAlpha"
    )

    val cardShape = RoundedCornerShape(24.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (isSelfCard) 8.dp else 12.dp,
                shape = cardShape,
                ambientColor = Color(0xFF1F2687).copy(alpha = 0.25f),
                spotColor = Color(0xFF1F2687).copy(alpha = 0.25f)
            )
            .clip(cardShape)
            .background(Color(0xFFE6EAF2))
    ) {
        // 底层漂浮紫/薄荷绿光球
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val phase = if (isPlayingLive) orbPhase else 0.6f

            val purpleCenter = Offset(
                x = w * (0.28f + 0.24f * cos(phase)),
                y = h * (0.24f + 0.20f * sin(phase))
            )
            val mintCenter = Offset(
                x = w * (0.70f - 0.26f * cos(phase + 1.1f)),
                y = h * (0.64f - 0.20f * sin(phase * 0.9f))
            )

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(OrbPurple.copy(alpha = orbAlpha), Color.Transparent),
                    center = purpleCenter,
                    radius = w * 0.46f
                ),
                radius = w * 0.46f,
                center = purpleCenter
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(OrbMint.copy(alpha = orbAlpha), Color.Transparent),
                    center = mintCenter,
                    radius = w * 0.48f
                ),
                radius = w * 0.48f,
                center = mintCenter
            )
        }

        // 磨砂玻璃前景层
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White.copy(alpha = 0.68f))
                .border(1.dp, Color.White.copy(alpha = 0.85f), cardShape)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 顶部胶囊状态标签
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.White.copy(alpha = 0.62f),
                border = BorderStroke(1.dp, Color(0xFF94A3B8).copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = "$roleLabel · $statusLabel",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF334155)
                    )
                }
            }

            // 中央黑胶唱机（仅前台播放时旋转+唱臂落盘，后台或暂停时定格零耗电）
            VinylTurntable(
                isPlaying = shouldAnimate,
                dimmed = isHidden
            )

            // 曲目信息
            val titleText = when {
                isHidden -> "已隐藏听歌状态"
                hasTrack -> presence!!.trackTitle!!
                else -> "暂无播放记录"
            }
            val subText = when {
                isHidden -> "对方关闭了「正在听」公开开关"
                hasTrack -> listOfNotNull(
                    presence!!.artist?.takeIf { it.isNotBlank() },
                    presence.album?.takeIf { it.isNotBlank() }
                ).joinToString(" · ").ifBlank { "未知歌手" }
                isSelfCard -> "打开网易云 / 酷狗 / B 站放首歌试试"
                else -> "等待对方播放音乐"
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = titleText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF0F172A),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subText,
                    fontSize = 12.5.sp,
                    color = Color(0xFF475569),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (hasTrack) {
                    val metaInfo = listOfNotNull(
                        musicAppDisplayName(presence!!.sourceApp),
                        presence.deviceName?.takeIf { it.isNotBlank() },
                        presence.updatedAt?.let { "更新于 ${formatLocalDateTime(it)}" }
                    ).joinToString(" · ")
                    if (metaInfo.isNotBlank()) {
                        Text(
                            text = metaInfo,
                            fontSize = 11.sp,
                            color = Color(0xFF64748B),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 底部实用功能按键区（仅保留真实可用能力）
            HorizontalDivider(color = Color(0xFF94A3B8).copy(alpha = 0.22f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSelfCard && onTogglePrivacy != null) {
                    val sharing = presence?.shareNowPlaying ?: true
                    VinylActionPill(
                        icon = if (sharing) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        label = if (sharing) "公开中" else "已隐藏",
                        highlighted = sharing,
                        onClick = onTogglePrivacy
                    )
                    VinylActionPill(
                        icon = Icons.Default.Sync,
                        label = "立即检测",
                        onClick = onPrimaryAction
                    )
                } else {
                    VinylActionPill(
                        icon = Icons.Default.History,
                        label = "TA的历史",
                        onClick = onViewHistory
                    )
                    VinylActionPill(
                        icon = Icons.Default.Refresh,
                        label = "刷新",
                        onClick = onPrimaryAction
                    )
                }
            }
        }
    }
}

@Composable
private fun VinylTurntable(
    isPlaying: Boolean,
    dimmed: Boolean
) {
    // 暂停时停在当前旋转角度，不会瞬间跳回 0 度
    var discAngle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastFrame = 0L
        while (isActive) {
            withFrameNanos { frameNanos ->
                if (lastFrame != 0L) {
                    val deltaSec = (frameNanos - lastFrame) / 1_000_000_000f
                    discAngle = (discAngle + deltaSec * 135f) % 360f
                }
                lastFrame = frameNanos
            }
        }
    }

    val armAngle by animateFloatAsState(
        targetValue = if (isPlaying) -42f else -64f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 260f),
        label = "tonearmAngle"
    )

    val trayColor = if (dimmed) Color(0xFFBFC8BE) else VinylTraySage
    val discColor = if (dimmed) Color(0xFF837C74) else VinylDiscBrown

    Canvas(
        modifier = Modifier
            .size(144.dp)
            .padding(2.dp)
    ) {
        val traySize = size.minDimension - 6.dp.toPx()
        val corner = CornerRadius(16.dp.toPx(), 16.dp.toPx())
        val shadowOffset = 5.dp.toPx()

        // 复古硬阴影底板（还原 box-shadow: 5px 5px 0 0 #675D50）
        drawRoundRect(
            color = VinylDiscBrown.copy(alpha = if (dimmed) 0.5f else 0.92f),
            topLeft = Offset(shadowOffset, shadowOffset),
            size = Size(traySize, traySize),
            cornerRadius = corner
        )
        drawRoundRect(
            color = trayColor,
            topLeft = Offset.Zero,
            size = Size(traySize, traySize),
            cornerRadius = corner
        )

        val center = Offset(traySize / 2f, traySize / 2f)
        val discRadius = traySize * 0.42f
        val grooveRadius = traySize * 0.31f
        val labelRadius = traySize * 0.195f
        val spindleRadius = traySize * 0.058f

        // 黑胶唱片主体与高光纹理弧（随播放顺滑旋转）
        rotate(degrees = discAngle, pivot = center) {
            drawCircle(
                color = discColor,
                radius = discRadius,
                center = center
            )
            val grooveStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            val arcTopLeft = Offset(center.x - grooveRadius, center.y - grooveRadius)
            val arcSize = Size(grooveRadius * 2f, grooveRadius * 2f)
            // 上下两段奶油色纹理高光弧
            drawArc(
                color = VinylCream,
                startAngle = -135f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = grooveStroke
            )
            drawArc(
                color = VinylCream,
                startAngle = 45f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = grooveStroke
            )
            // 中心奶油标签与唱轴孔
            drawCircle(color = VinylCream, radius = labelRadius, center = center)
            drawCircle(color = discColor, radius = spindleRadius, center = center)
        }

        // 右下角唱臂（转轴圆 + 臂杆）
        val pivot = Offset(traySize - 17.dp.toPx(), traySize - 17.dp.toPx())
        rotate(degrees = armAngle, pivot = pivot) {
            val armWidth = 8.dp.toPx()
            val armHeight = 46.dp.toPx()
            drawRoundRect(
                color = VinylCream,
                topLeft = Offset(pivot.x - armWidth / 2f, pivot.y - armHeight),
                size = Size(armWidth, armHeight),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )
        }
        drawCircle(color = VinylCream, radius = 10.dp.toPx(), center = pivot)
        drawCircle(
            color = VinylDiscBrown.copy(alpha = 0.35f),
            radius = 10.dp.toPx(),
            center = pivot,
            style = Stroke(width = 1.5.dp.toPx())
        )
    }
}

@Composable
private fun VinylActionPill(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val bg = when {
        !enabled -> Color.White.copy(alpha = 0.32f)
        highlighted -> PrimaryBlue.copy(alpha = 0.12f)
        else -> Color.White.copy(alpha = 0.72f)
    }
    val fg = when {
        !enabled -> Color(0xFF94A3B8)
        highlighted -> PrimaryBlue
        else -> Color(0xFF1E293B)
    }
    val borderColor = if (highlighted && enabled) {
        PrimaryBlue.copy(alpha = 0.32f)
    } else {
        Color(0xFF94A3B8).copy(alpha = 0.32f)
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(14.dp), tint = fg)
        Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1)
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
            text = if (currentTitle.isBlank()) "本机捕获：未检测到音乐播放"
            else "本机捕获：$currentTitle${if (currentArtist.isNotBlank()) " - $currentArtist" else ""}",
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
        if (localMusic.activeSessionsDebug.isNotBlank()) {
            Text(
                text = localMusic.activeSessionsDebug,
                fontSize = 11.sp,
                color = Color(0xFF94A3B8)
            )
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
