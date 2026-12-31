package com.duoledger.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.data.CategoryDto
import com.duoledger.app.data.ManualTransactionCreate
import com.duoledger.app.data.StatsSummaryDto
import com.duoledger.app.data.StatsTrendDto
import com.duoledger.app.data.TransactionDto
import com.duoledger.app.data.TransactionPatch
import com.duoledger.app.data.UserProfile
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

private val CHANNEL_CN = mapOf(
    "wechat" to "微信",
    "alipay" to "支付宝",
    "abc" to "农行",
    "ccb" to "建行",
    "cmb" to "招行",
    "fjnx" to "福建农信"
)

private enum class DatePreset(val label: String) {
    THIS_MONTH("本月"),
    LAST_MONTH("上月"),
    LAST_30("近30天"),
    THIS_YEAR("今年");

    fun range(): Pair<LocalDate, LocalDate> {
        val today = LocalDate.now()
        return when (this) {
            THIS_MONTH -> today.withDayOfMonth(1) to today
            LAST_MONTH -> {
                val first = today.minusMonths(1).withDayOfMonth(1)
                first to first.withDayOfMonth(first.lengthOfMonth())
            }
            LAST_30 -> today.minusDays(29) to today
            THIS_YEAR -> today.withDayOfYear(1) to today
        }
    }
}

private enum class StatsChartTab { TREND, CATEGORY }

@Composable
fun LedgerScreen() {
    val app = DuoLedgerApp.instance
    val scope = rememberCoroutineScope()

    var members by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var categories by remember { mutableStateOf<List<CategoryDto>>(emptyList()) }
    var selectedUserId by remember { mutableStateOf("") } // "" 表示全部成员
    var selectedPreset by remember { mutableStateOf(DatePreset.THIS_MONTH) }
    var selectedChartTab by remember { mutableStateOf(StatsChartTab.TREND) }
    var summary by remember { mutableStateOf<StatsSummaryDto?>(null) }
    var trend by remember { mutableStateOf<StatsTrendDto?>(null) }
    var transactions by remember { mutableStateOf<List<TransactionDto>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var showManualDialog by remember { mutableStateOf(false) }
    var editingTx by remember { mutableStateOf<TransactionDto?>(null) }

    val (startLocal, endLocal) = remember(selectedPreset) { selectedPreset.range() }
    val startDate = startLocal.toString()
    val endDate = endLocal.toString()
    val granularity = remember(startLocal, endLocal) {
        val days = ChronoUnit.DAYS.between(startLocal, endLocal) + 1
        if (days > 45) "month" else "day"
    }

    val categoryColorMap = remember(categories) {
        categories.mapNotNull { cat ->
            parseHexColorOrNull(cat.color)?.let { cat.id to it }
        }.toMap()
    }

    fun reload() {
        scope.launch {
            loading = true
            errorMsg = null
            val uid = selectedUserId.ifBlank { null }
            try {
                if (members.isEmpty()) {
                    val me = app.api.me()
                    members = me.spaceMembers
                }
                if (categories.isEmpty()) {
                    categories = app.api.getCategories()
                }
                coroutineScope {
                    val summaryDeferred = async { app.api.getSummary(startDate, endDate, uid) }
                    val trendDeferred = async { app.api.getTrend(granularity, startDate, endDate, uid) }
                    val txDeferred = async {
                        app.api.getTransactions(
                            startDate = startDate,
                            endDate = endDate,
                            userId = uid,
                            page = 1,
                            pageSize = 60
                        )
                    }
                    summary = summaryDeferred.await()
                    trend = trendDeferred.await()
                    transactions = txDeferred.await().items
                }
            } catch (e: Exception) {
                errorMsg = e.message ?: "加载账本失败"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(selectedUserId, selectedPreset) {
        reload()
    }

    val memberItems = remember(members) {
        listOf(JellyRadioItem("", "全部成员")) + members.map {
            JellyRadioItem(it.id, friendlyMemberName(it.displayName, it.username))
        }
    }
    val presetItems = remember {
        DatePreset.entries.map { JellyRadioItem(it, it.label) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. 极简三段式顶栏
            item(key = "header") {
                ModuleTopBar(
                    title = "账本概览",
                    subtitle = "$startDate 至 $endDate",
                    leadingIcon = Icons.AutoMirrored.Rounded.ReceiptLong,
                    leadingTint = PrimaryBlue,
                    trailingIcon = Icons.Rounded.Refresh,
                    trailingSpinning = loading,
                    onTrailingClick = { reload() },
                    modifier = Modifier.padding(horizontal = 18.dp)
                )
            }

            // 2. 成员 + 时间筛选胶囊
            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    JellyRadioGroup(
                        items = memberItems,
                        selectedValue = selectedUserId,
                        onSelect = { selectedUserId = it },
                        activeColor = PrimaryBlue,
                        height = 34.dp,
                        fontSize = 13.sp,
                        horizontalPadding = 14.dp
                    )
                    JellyRadioGroup(
                        items = presetItems,
                        selectedValue = selectedPreset,
                        onSelect = { selectedPreset = it },
                        activeColor = InkDark,
                        activeTextColor = LimeAccent,
                        height = 30.dp,
                        fontSize = 12.sp,
                        horizontalPadding = 12.dp,
                        gap = 6.dp
                    )
                }
            }

            // 3. 紫韵净结余主卡 + 淡紫/淡珊瑚双色收支小卡（呼应参考图左+中屏）
            item(key = "hero_and_kpis") {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    LedgerGradientHeroCard(
                        presetLabel = selectedPreset.label,
                        summary = summary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        PastelStatTile(
                            label = "${selectedPreset.label}收入",
                            value = formatYuan(summary?.totalIncomeCents ?: 0L),
                            icon = Icons.Rounded.ArrowDownward,
                            containerColor = LilacSoft,
                            iconBgColor = PrimaryBlue,
                            valueColor = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        PastelStatTile(
                            label = "${selectedPreset.label}支出",
                            value = formatYuan(summary?.totalExpenseCents ?: 0L),
                            icon = Icons.Rounded.ArrowUpward,
                            containerColor = PeachSoft,
                            iconBgColor = ExpenseRed,
                            valueColor = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (!errorMsg.isNullOrBlank()) {
                item(key = "error") {
                    Text(
                        text = errorMsg!!,
                        color = ExpenseRed,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
            }

            // 4. 统计区（分段切换收支趋势 / 分类占比，呼应参考图中屏 Statistics）
            item(key = "stats_section") {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "收支统计",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = TextPrimary
                        )
                        Text(
                            text = selectedPreset.label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PrimaryBlue,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(LilacSoft)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    SegmentedPillSwitch(
                        options = listOf(
                            StatsChartTab.TREND to "收支趋势",
                            StatsChartTab.CATEGORY to "支出占比"
                        ),
                        selected = selectedChartTab,
                        onSelect = { selectedChartTab = it },
                        activeColorProvider = { tab ->
                            if (tab == StatsChartTab.TREND) PrimaryBlue else ExpenseRed
                        }
                    )
                    Crossfade(
                        targetState = selectedChartTab,
                        animationSpec = tween(220),
                        label = "ledgerChartCrossfade"
                    ) { tab ->
                        if (tab == StatsChartTab.TREND) {
                            TrendLineChartCard(
                                trend = trend,
                                orderIndex = 1
                            )
                        } else {
                            CategoryDonutChartCard(
                                categories = summary?.byCategory.orEmpty(),
                                categoryColorMap = categoryColorMap,
                                orderIndex = 1
                            )
                        }
                    }
                }
            }

            // 5. 流水明细标题
            item(key = "tx_heading") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "流水明细",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = TextPrimary
                    )
                    Text(
                        text = "共 ${transactions.size} 笔",
                        fontSize = 12.sp,
                        color = TextSecondary,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (loading && transactions.isEmpty()) {
                item(key = "loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = PrimaryBlue)
                    }
                }
            } else if (transactions.isEmpty()) {
                item(key = "empty") {
                    SoftSurfaceCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(26.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "当前时间段暂无流水，支付后会自动同步，或点右下角 + 手动记一笔",
                                color = TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(transactions, key = { _, it -> it.id }) { _, tx ->
                    LedgerTxItemCard(
                        tx = tx,
                        categoryTint = tx.categoryId?.let { categoryColorMap[it] },
                        onClick = { editingTx = tx },
                        modifier = Modifier.padding(horizontal = 18.dp)
                    )
                }
            }
        }

        // 右下角深墨底青柠「+」记账按钮（与首页保持统一触感）
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = 18.dp)
                .size(54.dp)
                .bouncyClickable(pressedScale = 0.88f) { showManualDialog = true }
                .shadow(
                    elevation = 14.dp,
                    shape = RoundedCornerShape(18.dp),
                    ambientColor = InkDark.copy(alpha = 0.35f),
                    spotColor = InkDark.copy(alpha = 0.42f)
                )
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.linearGradient(listOf(InkSoft, InkDark)))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = "手动记一笔",
                tint = LimeAccent,
                modifier = Modifier.size(26.dp)
            )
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

    editingTx?.let { tx ->
        EditTransactionDialog(
            tx = tx,
            categories = categories,
            onDismiss = { editingTx = null },
            onSave = { patch ->
                scope.launch {
                    try {
                        app.api.patchTransaction(tx.id, patch)
                        editingTx = null
                        reload()
                    } catch (e: Exception) {
                        errorMsg = "保存失败：${e.message}"
                    }
                }
            },
            onDelete = {
                scope.launch {
                    try {
                        app.api.deleteTransaction(tx.id)
                        editingTx = null
                        reload()
                    } catch (e: Exception) {
                        errorMsg = "删除失败：${e.message}"
                    }
                }
            }
        )
    }
}

@Composable
private fun LedgerGradientHeroCard(
    presetLabel: String,
    summary: StatsSummaryDto?
) {
    val shape = RoundedCornerShape(26.dp)
    val byMember = summary?.byMember.orEmpty()
    val totalMemberExp = byMember.sumOf { it.expenseCents }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 18.dp,
                shape = shape,
                ambientColor = PrimaryBlue.copy(alpha = 0.30f),
                spotColor = PrimaryBlue.copy(alpha = 0.38f)
            )
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF4F37C8), Color(0xFF7B57F2), Color(0xFFEB7D7B)),
                    start = Offset(0f, 0f),
                    end = Offset(1050f, 680f)
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${presetLabel}净结余",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.18f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${summary?.transactionCount ?: 0} 笔流水",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = formatYuan(summary?.netCents ?: 0L, showPlus = true),
                color = Color.White,
                fontSize = 31.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )

            if (byMember.size >= 2 && totalMemberExp > 0L) {
                Spacer(modifier = Modifier.height(14.dp))
                val barColors = listOf(LimeAccent, Color.White, Color(0xFFFFD6A5))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.20f))
                ) {
                    byMember.forEachIndexed { idx, m ->
                        val w = (m.expenseCents.toFloat() / totalMemberExp).coerceAtLeast(0.03f)
                        Box(
                            modifier = Modifier
                                .weight(w)
                                .fillMaxHeight()
                                .background(barColors[idx % barColors.size])
                        )
                    }
                }
                Spacer(modifier = Modifier.height(7.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    byMember.forEachIndexed { idx, m ->
                        val pct = ((m.expenseCents.toFloat() / totalMemberExp) * 100f).toInt()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(barColors[idx % barColors.size])
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "${friendlyMemberName(m.displayName)} ${formatYuan(m.expenseCents)} ($pct%)",
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerTxItemCard(
    tx: TransactionDto,
    categoryTint: Color?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val channelsText = if (tx.sourceChannels.isEmpty()) {
        "手动"
    } else {
        tx.sourceChannels.joinToString("+") { CHANNEL_CN[it] ?: it }
    }
    val baseColor = categoryTint ?: when (tx.direction) {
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

    SoftSurfaceCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(baseColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Text(categoryEmojiFor(tx.categoryName, tx.direction), fontSize = 20.sp)
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tx.merchant?.ifBlank { null } ?: tx.categoryName ?: "未命名商户",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = listOfNotNull(
                        tx.categoryName?.ifBlank { "未标注" } ?: "未标注",
                        friendlyMemberName(tx.userDisplayName),
                        channelsText
                    ).joinToString(" · "),
                    fontSize = 11.5.sp,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!tx.note.isNullOrBlank()) {
                    Text(
                        text = tx.note,
                        fontSize = 11.5.sp,
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = amtText,
                    color = amtColor,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.5.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = formatRelativeTime(tx.occurredAt) ?: formatLocalDateTime(tx.occurredAt),
                    fontSize = 11.sp,
                    color = TextMuted
                )
            }
        }
    }
}

@Composable
internal fun ManualEntryDialog(
    categories: List<CategoryDto>,
    onDismiss: () -> Unit,
    onSubmit: (ManualTransactionCreate) -> Unit
) {
    val context = LocalContext.current
    var amountStr by remember { mutableStateOf("") }
    var merchant by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var direction by remember { mutableStateOf("expense") }
    var selectedDate by remember { mutableStateOf(LocalDate.now()) }
    var selectedTime by remember { mutableStateOf(LocalTime.now().withSecond(0).withNano(0)) }
    val filteredCats = categories.filter { it.direction == direction }
    var selectedCatId by remember(direction) { mutableStateOf(filteredCats.firstOrNull()?.id) }

    val dateFmt = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd") }
    val timeFmt = remember { DateTimeFormatter.ofPattern("HH:mm") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动补录（现金/兜底）", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SegmentedPillSwitch(
                    options = listOf("expense" to "支出", "income" to "收入"),
                    selected = direction,
                    onSelect = { direction = it },
                    activeColorProvider = { if (it == "expense") ExpenseRed else IncomeGreen }
                )
                OutlinedTextField(
                    value = amountStr,
                    onValueChange = { amountStr = it },
                    label = { Text("金额（元）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = merchant,
                    onValueChange = { merchant = it },
                    label = { Text("商户 / 用途") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            DatePickerDialog(
                                context,
                                { _, y, m, d -> selectedDate = LocalDate.of(y, m + 1, d) },
                                selectedDate.year,
                                selectedDate.monthValue - 1,
                                selectedDate.dayOfMonth
                            ).show()
                        },
                        modifier = Modifier.weight(1.25f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text("日期 ${selectedDate.format(dateFmt)}", fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            TimePickerDialog(
                                context,
                                { _, h, min -> selectedTime = LocalTime.of(h, min) },
                                selectedTime.hour,
                                selectedTime.minute,
                                true
                            ).show()
                        },
                        modifier = Modifier.weight(0.75f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text(selectedTime.format(timeFmt), fontSize = 12.sp, maxLines = 1)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filteredCats) { cat ->
                        FilterChip(
                            selected = selectedCatId == cat.id,
                            onClick = { selectedCatId = cat.id },
                            label = { Text(cat.name) }
                        )
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val yuan = amountStr.toDoubleOrNull() ?: return@Button
                val cents = (yuan * 100.0).roundToLong()
                if (cents <= 0) return@Button
                val occurredIso = ZonedDateTime.of(
                    selectedDate,
                    selectedTime,
                    ZoneId.systemDefault()
                ).toOffsetDateTime().toString()
                onSubmit(
                    ManualTransactionCreate(
                        amountCents = cents,
                        direction = direction,
                        categoryId = selectedCatId,
                        merchant = merchant.trim().ifBlank { if (direction == "income") "现金收入" else "现金消费" },
                        accountName = "现金",
                        note = note.trim().ifBlank { null },
                        occurredAt = occurredIso
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun EditTransactionDialog(
    tx: TransactionDto,
    categories: List<CategoryDto>,
    onDismiss: () -> Unit,
    onSave: (TransactionPatch) -> Unit,
    onDelete: () -> Unit
) {
    var merchant by remember { mutableStateOf(tx.merchant.orEmpty()) }
    var note by remember { mutableStateOf(tx.note.orEmpty()) }
    var selectedCatId by remember { mutableStateOf(tx.categoryId) }
    var ignored by remember { mutableStateOf(tx.isIgnored) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val matchingCategories = remember(categories, tx.direction) {
        categories.filter { it.direction == tx.direction }.ifEmpty { categories }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("确认删除账单？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "将删除「${tx.merchant?.ifBlank { "未命名商户" } ?: "未命名商户"}」(${formatYuan(tx.amountCents)})，删除后不再计入账本列表与收支统计。",
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = ExpenseRed),
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    }
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("调整流水记录", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = merchant,
                    onValueChange = { merchant = it },
                    label = { Text("商户名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("选择分类", fontSize = 12.sp, color = TextSecondary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(matchingCategories) { cat ->
                        FilterChip(
                            selected = selectedCatId == cat.id,
                            onClick = { selectedCatId = cat.id },
                            label = { Text(cat.name) }
                        )
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ignored, onCheckedChange = { ignored = it })
                    Text("仅忽略（保留记录但不计入统计）", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ExpenseRed),
                    border = BorderStroke(1.dp, ExpenseRed.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("删除此笔账单", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    TransactionPatch(
                        merchant = merchant.trim().ifBlank { null },
                        categoryId = selectedCatId,
                        note = note.trim().ifBlank { null },
                        isIgnored = ignored
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
