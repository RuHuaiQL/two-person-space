package com.duoledger.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ShowChart
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.capture.LedgerNotificationListenerService
import com.duoledger.app.capture.MonitorStateBridge
import com.duoledger.app.data.CategoryDto
import com.duoledger.app.data.MusicMemberPresenceDto
import com.duoledger.app.data.StatsSummaryDto
import com.duoledger.app.data.StatsTrendDto
import com.duoledger.app.data.TransactionDto
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

private val WEEKDAY_CN = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
private val HM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val MD_HM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/**
 * 首页：问候 + 今日收支主卡 + 本月/监听双格 + 正在听 + 最近几笔
 * - 所有循环动画与音乐轮询仅在前台可见时运行，切后台立即停止（避免再次触发系统耗电强停）
 */
@Composable
fun HomeScreen(
    onOpenLedger: () -> Unit,
    onOpenMusic: () -> Unit,
    onOpenCapture: () -> Unit
) {
    val app = DuoLedgerApp.instance
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val me = app.sessionStore.currentUser

    var isForeground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var todaySummary by remember { mutableStateOf<StatsSummaryDto?>(null) }
    var monthTrend by remember { mutableStateOf<StatsTrendDto?>(null) }
    var recentTx by remember { mutableStateOf<List<TransactionDto>>(emptyList()) }
    var categories by remember { mutableStateOf<List<CategoryDto>>(emptyList()) }
    var presence by remember { mutableStateOf<List<MusicMemberPresenceDto>>(emptyList()) }
    var listenerOnline by remember { mutableStateOf(MonitorStateBridge.snapshot(context).listenerConnected) }
    var notifGranted by remember { mutableStateOf(LedgerNotificationListenerService.isPermissionGranted(context)) }
    var loading by remember { mutableStateOf(true) }
    var loadedOnce by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showManualDialog by remember { mutableStateOf(false) }

    val categoryColorMap = remember(categories) {
        categories.mapNotNull { c -> parseHexColorOrNull(c.color)?.let { c.id to it } }.toMap()
    }

    fun refreshMonitorState() {
        notifGranted = LedgerNotificationListenerService.isPermissionGranted(context)
        listenerOnline = MonitorStateBridge.snapshot(context).listenerConnected
    }

    fun reload() {
        scope.launch {
            loading = true
            errorMsg = null
            val today = LocalDate.now()
            val monthStart = today.withDayOfMonth(1)
            try {
                coroutineScope {
                    val summaryJob = async { app.api.getSummary(today.toString(), today.toString()) }
                    val trendJob = async { app.api.getTrend("day", monthStart.toString(), today.toString()) }
                    val txJob = async {
                        app.api.getTransactions(
                            startDate = today.minusDays(90).toString(),
                            endDate = today.toString(),
                            page = 1,
                            pageSize = 8
                        )
                    }
                    val musicJob = async { runCatching { app.api.getMusicNowPlaying().items }.getOrNull() }
                    val catJob = async {
                        if (categories.isEmpty()) runCatching { app.api.getCategories() }.getOrDefault(emptyList())
                        else categories
                    }
                    todaySummary = summaryJob.await()
                    monthTrend = trendJob.await()
                    recentTx = txJob.await().items.filter { !it.isIgnored }.take(5)
                    musicJob.await()?.let { presence = it }
                    categories = catJob.await()
                }
            } catch (e: Exception) {
                errorMsg = e.message ?: "加载失败"
            } finally {
                loading = false
                loadedOnce = true
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isForeground = true
                    refreshMonitorState()
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> isForeground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refreshMonitorState()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(MonitorStateBridge.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    // 「正在听」仅前台每 8 秒轻量拉一次
    LaunchedEffect(isForeground) {
        if (!isForeground) return@LaunchedEffect
        while (isActive) {
            delay(8_000L)
            runCatching { app.api.getMusicNowPlaying().items }.onSuccess { presence = it }
        }
    }

    val partner = presence.firstOrNull { !it.isSelf }
    val selfPresence = presence.firstOrNull { it.isSelf }
    val monthExpense = monthTrend?.points?.sumOf { it.expenseCents } ?: 0L

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "greeting") {
                val myName = friendlyMemberName(me?.displayName, me?.username)
                val partnerFriendly = partner?.let { friendlyMemberName(it.displayName, it.username) }
                GreetingHeader(
                    name = myName,
                    partnerName = partnerFriendly,
                    loading = loading,
                    animate = isForeground,
                    onRefresh = { reload() },
                    modifier = entranceModifier(0)
                )
            }

            item(key = "hero") {
                TodayHeroCard(
                    summary = todaySummary,
                    animate = isForeground,
                    onAdd = { showManualDialog = true },
                    onClick = onOpenLedger,
                    modifier = entranceModifier(1)
                )
            }

            if (!errorMsg.isNullOrBlank()) {
                item(key = "error") {
                    Text(
                        text = "同步失败：$errorMsg（点右上角刷新重试）",
                        color = ExpenseRed,
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            item(key = "bento") {
                Row(
                    modifier = entranceModifier(2)
                        .fillMaxWidth()
                        .height(164.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MonthSparkCard(
                        monthExpense = monthExpense,
                        trend = monthTrend,
                        onClick = onOpenLedger,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    CaptureStatusCard(
                        online = notifGranted && listenerOnline,
                        permissionGranted = notifGranted,
                        animate = isForeground,
                        onClick = onOpenCapture,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }

            item(key = "music_header") {
                SectionHeader(
                    title = "正在听",
                    actionText = "听歌页",
                    onAction = onOpenMusic,
                    modifier = entranceModifier(3)
                )
            }

            item(key = "music_card") {
                NowPlayingCard(
                    partner = partner,
                    self = selfPresence,
                    animate = isForeground,
                    onClick = onOpenMusic,
                    modifier = entranceModifier(3)
                )
            }

            item(key = "tx_header") {
                SectionHeader(
                    title = "最近几笔",
                    actionText = "查看全部",
                    onAction = onOpenLedger,
                    modifier = entranceModifier(4)
                )
            }

            item(key = "tx_list") {
                RecentTransactionsCard(
                    transactions = recentTx,
                    categoryColorMap = categoryColorMap,
                    showSkeleton = loading && !loadedOnce,
                    onClick = onOpenLedger,
                    modifier = entranceModifier(4)
                )
            }
        }
    }

    if (showManualDialog) {
        ManualEntryDialog(
            categories = categories,
            onDismiss = { showManualDialog = false },
            onSubmit = { payload ->
                scope.launch {
                    try {
                        app.api.createManualTransaction(payload)
                        showManualDialog = false
                        reload()
                    } catch (e: Exception) {
                        errorMsg = "补录失败：${e.message}"
                    }
                }
            }
        )
    }
}

/* ----------------------------- 入场动效 ----------------------------- */

@Composable
private fun entranceModifier(index: Int): Modifier {
    val density = LocalDensity.current
    val alpha = remember { Animatable(0f) }
    val offsetY = remember { Animatable(with(density) { 26.dp.toPx() }) }
    val scale = remember { Animatable(0.96f) }
    LaunchedEffect(Unit) {
        delay(index * 70L)
        launch { alpha.animateTo(1f, tween(420, easing = FastOutSlowInEasing)) }
        launch { scale.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)) }
        offsetY.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow))
    }
    return Modifier.graphicsLayer {
        this.alpha = alpha.value
        translationY = offsetY.value
        scaleX = scale.value
        scaleY = scale.value
    }
}

/* ----------------------------- 顶部问候 ----------------------------- */

@Composable
private fun GreetingHeader(
    name: String,
    partnerName: String?,
    loading: Boolean,
    animate: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val today = LocalDate.now()
    val dateText = "${today.monthValue}月${today.dayOfMonth}日 · ${WEEKDAY_CN[today.dayOfWeek.value - 1]}"
    val hour = LocalTime.now().hour
    val greeting = when (hour) {
        in 0..4 -> "夜深了"
        in 5..10 -> "早上好"
        in 11..12 -> "中午好"
        in 13..17 -> "下午好"
        else -> "晚上好"
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(dateText, fontSize = 13.sp, color = TextSecondary, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "$greeting，$name",
                fontSize = 25.sp,
                fontWeight = FontWeight.ExtraBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!partnerName.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(PrimaryBlue)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("和 $partnerName 的双人小空间", fontSize = 12.sp, color = TextSecondary)
                }
            }
        }

        val spin = if (loading && animate) {
            val t = rememberInfiniteTransition(label = "refreshSpin")
            val a by t.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
                label = "refreshAngle"
            )
            a
        } else 0f

        Box(
            modifier = Modifier
                .size(46.dp)
                .bouncyClickable(pressedScale = 0.9f, onClick = onRefresh)
                .shadow(10.dp, CircleShape, ambientColor = PrimaryBlue.copy(0.18f), spotColor = PrimaryBlue.copy(0.22f))
                .clip(CircleShape)
                .background(Color.White)
                .border(1.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "刷新",
                tint = InkDark,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer { rotationZ = spin }
            )
        }
    }
}

/* ----------------------------- 今日收支主卡 ----------------------------- */

@Composable
private fun TodayHeroCard(
    summary: StatsSummaryDto?,
    animate: Boolean,
    onAdd: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val expense = animatedCents(summary?.totalExpenseCents ?: 0L)
    val income = animatedCents(summary?.totalIncomeCents ?: 0L)
    val net = (summary?.netCents ?: 0L)
    val count = summary?.transactionCount ?: 0

    // 极光光斑缓慢漂移（仅前台）
    var phase by remember { mutableFloatStateOf(0.8f) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        var last = 0L
        val speed = (2.0 * PI / 9.0).toFloat()
        while (isActive) {
            withFrameNanos { now ->
                if (last != 0L) phase = (phase + (now - last) / 1_000_000_000f * speed) % (2f * PI.toFloat())
                last = now
            }
        }
    }

    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .bouncyClickable(pressedScale = 0.985f, onClick = onClick)
            .shadow(22.dp, shape, ambientColor = PrimaryBlue.copy(0.35f), spotColor = PrimaryBlue.copy(0.42f))
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF1B1730), Color(0xFF2D2560), Color(0xFF5A3FE0)),
                    start = Offset(0f, 0f),
                    end = Offset(1100f, 900f)
                )
            )
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            // 右上角同心细环纹理
            val ringCenter = Offset(w * 0.96f, h * 0.02f)
            for (i in 1..7) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.05f),
                    radius = w * 0.12f * i,
                    center = ringCenter,
                    style = Stroke(width = 1.dp.toPx())
                )
            }
            // 青柠极光
            val limeC = Offset(w * (0.80f + 0.05f * cos(phase)), h * (0.22f + 0.08f * sin(phase)))
            val limeR = w * 0.42f * (1f + 0.06f * sin(phase * 2f))
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(LimeAccent.copy(alpha = 0.38f), LimeAccent.copy(alpha = 0.08f), Color.Transparent),
                    center = limeC,
                    radius = limeR
                ),
                radius = limeR,
                center = limeC
            )
            // 粉紫极光
            val pinkC = Offset(w * (0.18f - 0.05f * sin(phase)), h * (0.95f + 0.05f * cos(phase)))
            val pinkR = w * 0.5f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xFFE38BFF).copy(alpha = 0.30f), Color.Transparent),
                    center = pinkC,
                    radius = pinkR
                ),
                radius = pinkR,
                center = pinkC
            )
        }

        Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 18.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "今日支出",
                        color = Color(0xFFCFC6FF),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = amountAnnotated(expense, bigSize = 36.sp, smallSize = 20.sp),
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 36.sp,
                        maxLines = 1
                    )
                }
                GlassPill(text = if (count > 0) "今日 $count 笔" else "今日 0 笔")
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(LimeAccent.copy(alpha = 0.18f))
                        .border(1.dp, LimeAccent.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("收入 ${formatYuan(income, showPlus = true)}", color = LimeAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    text = "结余 ${formatYuan(net, showPlus = true)}",
                    color = Color(0xFFDCD5FF),
                    fontSize = 12.sp
                )
            }

            Spacer(modifier = Modifier.height(18.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                MemberSplitBar(
                    summary = summary,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .bouncyClickable(pressedScale = 0.88f, onClick = onAdd)
                        .shadow(10.dp, RoundedCornerShape(18.dp), ambientColor = LimeAccent.copy(0.5f), spotColor = LimeAccent.copy(0.6f))
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFFDDFB8F), LimeAccent))),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "记一笔", tint = InkDark, modifier = Modifier.size(26.dp))
                }
            }
        }
    }
}

@Composable
private fun GlassPill(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(999.dp))
            .padding(horizontal = 11.dp, vertical = 5.dp)
    ) {
        Text(text, color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun MemberSplitBar(summary: StatsSummaryDto?, modifier: Modifier = Modifier) {
    val members = summary?.byMember.orEmpty()
    val total = members.sumOf { it.expenseCents }
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (members.size < 2 || total <= 0L) {
            Text(
                text = if (total > 0L) "今日支出 ${formatYuan(total)}" else "今天还没花钱，继续保持 ✨",
                color = Color(0xFFE5E0FF),
                fontSize = 12.5.sp
            )
        } else {
            val barColors = listOf(LimeAccent, Color(0xFFB8A6FF))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    members.take(2).forEachIndexed { idx, m ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(barColors[idx])
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                "${friendlyMemberName(m.displayName)} ${formatYuan(m.expenseCents)}",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.12f))
                ) {
                    members.take(2).forEachIndexed { idx, m ->
                        val w = (m.expenseCents.toFloat() / total).coerceAtLeast(0.03f)
                        Box(
                            modifier = Modifier
                                .weight(w)
                                .fillMaxHeight()
                                .background(barColors[idx])
                        )
                    }
                }
            }
        }
    }
}

/* ----------------------------- 双格卡片 ----------------------------- */

@Composable
private fun SoftCard(
    modifier: Modifier = Modifier,
    background: Brush = Brush.verticalGradient(listOf(Color.White, Color(0xFFFCFBFF))),
    cornerRadius: Int = 24,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius.dp)
    Box(
        modifier = modifier
            .then(if (onClick != null) Modifier.bouncyClickable(pressedScale = 0.97f, onClick = onClick) else Modifier)
            .shadow(12.dp, shape, ambientColor = PrimaryBlue.copy(alpha = 0.10f), spotColor = PrimaryBlue.copy(alpha = 0.14f))
            .clip(shape)
            .background(background)
            .border(1.dp, Color.White, shape),
        content = content
    )
}

@Composable
private fun MonthSparkCard(
    monthExpense: Long,
    trend: StatsTrendDto?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val points = trend?.points.orEmpty().map { it.expenseCents.toFloat() }
    val draw = remember { Animatable(0f) }
    LaunchedEffect(points) {
        draw.snapTo(0f)
        draw.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
    }
    val animatedMonth = animatedCents(monthExpense)

    SoftCard(modifier = modifier, onClick = onClick) {
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(LilacSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.ShowChart, contentDescription = null, tint = PrimaryBlue, modifier = Modifier.size(19.dp))
                }
                Spacer(modifier = Modifier.weight(1f))
                Text("${LocalDate.now().monthValue}月", fontSize = 11.5.sp, color = TextMuted, fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = amountAnnotated(animatedMonth, bigSize = 20.sp, smallSize = 13.sp),
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = TextPrimary,
                maxLines = 1
            )
            Text("本月支出", fontSize = 12.sp, color = TextSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp)
            ) {
                val w = size.width
                val h = size.height
                val maxV = (points.maxOrNull() ?: 0f).coerceAtLeast(1f)
                val pts = if (points.size >= 2) points else listOf(0f, 0f)
                val stepX = w / (pts.size - 1)
                val coords = pts.mapIndexed { i, v -> Offset(i * stepX, h - (v / maxV) * (h * 0.86f) - h * 0.07f) }

                val line = Path().apply {
                    moveTo(coords.first().x, coords.first().y)
                    for (i in 1 until coords.size) {
                        val p0 = coords[i - 1]
                        val p1 = coords[i]
                        val midX = (p0.x + p1.x) / 2f
                        cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                    }
                }
                val fill = Path().apply {
                    addPath(line)
                    lineTo(coords.last().x, h)
                    lineTo(coords.first().x, h)
                    close()
                }
                clipRect(right = w * draw.value) {
                    drawPath(
                        path = fill,
                        brush = Brush.verticalGradient(listOf(PrimaryBlue.copy(alpha = 0.22f), Color.Transparent))
                    )
                    drawPath(
                        path = line,
                        color = PrimaryBlue,
                        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }
        }
    }
}

@Composable
private fun CaptureStatusCard(
    online: Boolean,
    permissionGranted: Boolean,
    animate: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (online) {
        Brush.linearGradient(listOf(Color(0xFFE2FB9C), LimeAccent))
    } else {
        Brush.linearGradient(listOf(Color(0xFFFFF1EA), Color(0xFFFFD9C9)))
    }
    val accent = if (online) Color(0xFF3E5A0B) else Color(0xFFB4401F)

    SoftCard(modifier = modifier, background = bg, onClick = onClick) {
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("自动记账", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = accent)
                Spacer(modifier = Modifier.weight(1f))
                PulseDot(color = if (online) Color(0xFF3F8F1E) else ExpenseRed, animate = animate)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = if (online) "监听在线" else if (permissionGranted) "监听已断开" else "未授权",
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold,
                color = InkDark
            )
            Text(
                text = if (online) "微信 · 支付宝 · 银行短信" else "点这里去修复",
                fontSize = 11.5.sp,
                color = InkDark.copy(alpha = 0.62f),
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(InkDark.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = InkDark, modifier = Modifier.size(17.dp))
            }
        }
    }
}

@Composable
private fun PulseDot(color: Color, animate: Boolean) {
    Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        if (animate) {
            val t = rememberInfiniteTransition(label = "pulse")
            val p by t.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Restart),
                label = "pulseP"
            )
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer {
                        scaleX = 0.45f + p * 0.75f
                        scaleY = 0.45f + p * 0.75f
                        alpha = (1f - p) * 0.55f
                    }
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
    }
}

/* ----------------------------- 正在听 ----------------------------- */

@Composable
private fun SectionHeader(
    title: String,
    actionText: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = TextPrimary)
        Spacer(modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .bouncyClickable(pressedScale = 0.92f, onClick = onAction)
                .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(actionText, fontSize = 12.5.sp, color = TextSecondary, fontWeight = FontWeight.Medium)
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun NowPlayingCard(
    partner: MusicMemberPresenceDto?,
    self: MusicMemberPresenceDto?,
    animate: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SoftCard(modifier = modifier.fillMaxWidth(), onClick = onClick) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            MusicPresenceRow(
                presence = partner,
                fallbackName = "TA",
                coverColors = listOf(Color(0xFF8F6BFF), Color(0xFFE38BFF)),
                animate = animate,
                emphasized = true
            )
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color(0xFFEFEDF6))
            )
            MusicPresenceRow(
                presence = self,
                fallbackName = "我",
                coverColors = listOf(Color(0xFFB9E86A), Color(0xFF4FC6A8)),
                animate = animate,
                emphasized = false
            )
        }
    }
}

@Composable
private fun MusicPresenceRow(
    presence: MusicMemberPresenceDto?,
    fallbackName: String,
    coverColors: List<Color>,
    animate: Boolean,
    emphasized: Boolean
) {
    val hidden = presence != null && (!presence.visible || presence.status == "hidden")
    val playing = presence != null && !hidden && presence.status == "playing" && !presence.isStale
    val hasTrack = presence != null && !hidden && !presence.trackTitle.isNullOrBlank()
    val (statusText, statusColor) = musicStatusBadge(presence)
    val name = presence?.let { friendlyMemberName(it.displayName, it.username) } ?: fallbackName

    val title = when {
        hidden -> "$name 隐藏了听歌状态"
        hasTrack -> presence!!.trackTitle!!
        presence == null -> "等待 $name 上线"
        else -> "暂时没有在听歌"
    }
    val sub = when {
        hasTrack -> listOfNotNull(
            presence!!.artist?.takeIf { it.isNotBlank() },
            musicAppName(presence.sourceApp)
        ).joinToString(" · ").ifBlank { "未知歌手" }
        else -> "网易云 / 酷狗 / B站 播放时自动同步"
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        MiniVinylCover(
            colors = coverColors,
            spinning = playing && animate,
            dimmed = !hasTrack,
            size = if (emphasized) 54 else 46
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, fontSize = 12.sp, color = TextSecondary, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusColor.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 1.5.dp)
                ) {
                    Text(statusText, fontSize = 10.5.sp, color = statusColor, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = title,
                fontSize = if (emphasized) 15.5.sp else 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (hasTrack) TextPrimary else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = sub,
                fontSize = 12.sp,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        if (hasTrack) {
            EqualizerBars(animate = playing && animate, color = if (playing) PrimaryBlue else TextMuted)
        } else {
            Icon(Icons.Rounded.Headphones, contentDescription = null, tint = TextMuted.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun MiniVinylCover(colors: List<Color>, spinning: Boolean, dimmed: Boolean, size: Int) {
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(spinning) {
        if (!spinning) return@LaunchedEffect
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (last != 0L) angle = (angle + (now - last) / 1_000_000_000f * 120f) % 360f
                last = now
            }
        }
    }
    val shape = RoundedCornerShape((size * 0.32f).dp)
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(shape)
            .background(Brush.linearGradient(colors.map { if (dimmed) it.copy(alpha = 0.45f) else it }))
            .clipToBounds(),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
            val r = this.size.minDimension * 0.36f
            rotate(angle, pivot = c) {
                drawCircle(color = InkDark.copy(alpha = if (dimmed) 0.5f else 0.92f), radius = r, center = c)
                for (i in 1..2) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.10f),
                        radius = r * (0.55f + i * 0.17f),
                        center = c,
                        style = Stroke(width = 0.8.dp.toPx())
                    )
                }
                drawArc(
                    color = Color.White.copy(alpha = 0.35f),
                    startAngle = -60f,
                    sweepAngle = 40f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 0.78f, c.y - r * 0.78f),
                    size = Size(r * 1.56f, r * 1.56f),
                    style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round)
                )
                drawCircle(color = colors.first(), radius = r * 0.32f, center = c)
                drawCircle(color = Color.White, radius = r * 0.08f, center = c)
            }
        }
    }
}

@Composable
private fun EqualizerBars(animate: Boolean, color: Color) {
    val heights: List<Float> = if (animate) {
        val t = rememberInfiniteTransition(label = "eq")
        val durations = listOf(520, 680, 450, 610)
        durations.mapIndexed { i, d ->
            val v by t.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(d, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "eqBar$i"
            )
            v
        }
    } else {
        listOf(0.35f, 0.6f, 0.45f, 0.3f)
    }
    Row(
        modifier = Modifier.height(20.dp),
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        heights.forEach { f ->
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .fillMaxHeight(f)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

private fun musicStatusBadge(p: MusicMemberPresenceDto?): Pair<String, Color> = when {
    p == null -> "未连接" to TextMuted
    !p.visible || p.status == "hidden" -> "已隐藏" to TextMuted
    p.status == "playing" && !p.isStale -> "正在听" to IncomeGreen
    p.status == "playing" -> "可能已停播" to Color(0xFFD97706)
    p.status == "paused" -> "已暂停" to PrimaryBlue
    else -> "最近听过" to TextSecondary
}

private fun musicAppName(sourceApp: String?): String? = when (sourceApp) {
    "netease" -> "网易云音乐"
    "kugou" -> "酷狗音乐"
    "kugou_lite" -> "酷狗概念版"
    "bilibili" -> "Bilibili"
    "other" -> "其他播放器"
    null, "" -> null
    else -> sourceApp
}

/* ----------------------------- 最近几笔 ----------------------------- */

@Composable
private fun RecentTransactionsCard(
    transactions: List<TransactionDto>,
    categoryColorMap: Map<String, Color>,
    showSkeleton: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    SoftCard(modifier = modifier.fillMaxWidth(), onClick = onClick) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            when {
                showSkeleton -> repeat(3) { SkeletonRow() }
                transactions.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 22.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("最近还没有账单，点上方「+」记一笔吧", fontSize = 13.sp, color = TextSecondary)
                    }
                }
                else -> transactions.forEach { tx ->
                    RecentTxRow(tx = tx, tint = tx.categoryId?.let { categoryColorMap[it] })
                }
            }
        }
    }
}

@Composable
private fun RecentTxRow(tx: TransactionDto, tint: Color?) {
    val baseColor = tint ?: when (tx.direction) {
        "income" -> IncomeGreen
        "transfer" -> TransferIndigo
        else -> PrimaryBlue
    }
    val amtColor = when (tx.direction) {
        "income" -> IncomeGreen
        "transfer" -> TransferIndigo
        else -> ExpenseRed
    }
    val amtText = when (tx.direction) {
        "income" -> formatYuan(tx.amountCents, showPlus = true)
        "transfer" -> formatYuan(tx.amountCents)
        else -> "-${formatYuan(tx.amountCents)}"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(baseColor.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Text(categoryEmoji(tx.categoryName, tx.direction), fontSize = 20.sp)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tx.merchant?.ifBlank { null } ?: tx.categoryName ?: "未命名",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = listOfNotNull(
                    relativeTime(tx.occurredAt),
                    friendlyMemberName(tx.userDisplayName),
                    tx.categoryName?.takeIf { it.isNotBlank() }
                ).joinToString(" · "),
                fontSize = 11.5.sp,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(amtText, color = amtColor, fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
    }
}

@Composable
private fun SkeletonRow() {
    val t = rememberInfiniteTransition(label = "skeleton")
    val a by t.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "skeletonAlpha"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 9.dp)
            .graphicsLayer { alpha = a },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(LilacSoft)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.55f)
                    .height(12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(LilacSoft)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.35f)
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(LilacSoft)
            )
        }
    }
}

/* ----------------------------- 工具函数 ----------------------------- */

@Composable
private fun animatedCents(target: Long): Long {
    val anim = remember { Animatable(0f) }
    LaunchedEffect(target) {
        anim.animateTo(target.toFloat(), tween(900, easing = FastOutSlowInEasing))
    }
    return if (!anim.isRunning && abs(anim.value - target.toFloat()) < 1f) target else anim.value.roundToLong()
}

private fun amountAnnotated(cents: Long, bigSize: TextUnit, smallSize: TextUnit): AnnotatedString {
    val absCents = abs(cents)
    val yuan = absCents / 100
    val fen = (absCents % 100).toString().padStart(2, '0')
    return buildAnnotatedString {
        withStyle(SpanStyle(fontSize = smallSize)) { append(if (cents < 0) "-¥" else "¥") }
        withStyle(SpanStyle(fontSize = bigSize)) { append(String.format(Locale.US, "%,d", yuan)) }
        withStyle(SpanStyle(fontSize = smallSize)) { append(".$fen") }
    }
}

private fun relativeTime(iso: String): String? {
    val zone = ZoneId.systemDefault()
    val zdt: ZonedDateTime = runCatching { OffsetDateTime.parse(iso.trim()).atZoneSameInstant(zone) }.getOrNull()
        ?: runCatching { Instant.parse(iso.trim()).atZone(zone) }.getOrNull()
        ?: return null
    val today = LocalDate.now(zone)
    return when (zdt.toLocalDate()) {
        today -> "今天 ${zdt.format(HM_FMT)}"
        today.minusDays(1) -> "昨天 ${zdt.format(HM_FMT)}"
        else -> zdt.format(MD_HM_FMT)
    }
}

private fun categoryEmoji(name: String?, direction: String): String {
    val n = name.orEmpty()
    return when {
        listOf("餐", "饮", "食", "外卖", "奶茶", "咖啡").any { n.contains(it) } -> "🍜"
        listOf("交通", "出行", "打车", "地铁", "加油").any { n.contains(it) } -> "🚇"
        listOf("超市", "日用", "生活").any { n.contains(it) } -> "🧺"
        listOf("购物", "服饰", "数码").any { n.contains(it) } -> "🛍️"
        listOf("娱乐", "游戏", "电影", "会员").any { n.contains(it) } -> "🎮"
        listOf("居", "房", "水电", "物业").any { n.contains(it) } -> "🏠"
        listOf("医", "药", "健康").any { n.contains(it) } -> "💊"
        listOf("通讯", "话费", "网费").any { n.contains(it) } -> "📱"
        listOf("学", "教育", "书").any { n.contains(it) } -> "📚"
        listOf("旅", "酒店").any { n.contains(it) } -> "✈️"
        listOf("工资", "薪", "奖金").any { n.contains(it) } -> "💰"
        n.contains("红包") -> "🧧"
        n.contains("转账") -> "🔁"
        listOf("理财", "利息", "投资").any { n.contains(it) } -> "📈"
        direction == "income" -> "💵"
        direction == "transfer" -> "🔁"
        else -> "🧾"
    }
}
