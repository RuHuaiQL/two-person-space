package com.duoledger.app.ui

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duoledger.app.data.CategoryStatDto
import com.duoledger.app.data.StatsTrendDto
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private val DONUT_FALLBACK_COLORS = listOf(
    Color(0xFF2563EB),
    Color(0xFF0D9488),
    Color(0xFFF59E0B),
    Color(0xFFEC4899),
    Color(0xFF6366F1),
    Color(0xFF10B981),
    Color(0xFFEF4444),
    Color(0xFF8B5CF6),
    Color(0xFF14B8A6),
    Color(0xFFF97316)
)

fun parseHexColorOrNull(hex: String?): Color? {
    if (hex.isNullOrBlank()) return null
    val cleaned = hex.trim().removePrefix("#")
    if (cleaned.length != 6 && cleaned.length != 8) return null
    return runCatching {
        val value = cleaned.toLong(16)
        if (cleaned.length == 6) Color(0xFF000000L or value) else Color(value)
    }.getOrNull()
}

private fun computeNonOverlappingTicks(n: Int, plotW: Float, minGapPx: Float): List<Int> {
    if (n <= 0) return emptyList()
    if (n == 1) return listOf(0)
    val maxTicks = max(2, (plotW / minGapPx).toInt() + 1)
    if (n <= maxTicks) return (0 until n).toList()

    val target = min(maxTicks, 6)
    val raw = mutableListOf<Int>()
    for (k in 0 until target) {
        val idx = ((k.toFloat() * (n - 1)) / (target - 1)).roundToInt()
        if (raw.isEmpty() || raw.last() != idx) raw.add(idx)
    }

    val xAt = { idx: Int -> (idx.toFloat() / (n - 1)) * plotW }
    val result = mutableListOf(raw.first())
    for (k in 1 until raw.size - 1) {
        val idx = raw[k]
        val distPrev = xAt(idx) - xAt(result.last())
        val distLast = xAt(n - 1) - xAt(idx)
        if (distPrev >= minGapPx && distLast >= minGapPx) {
            result.add(idx)
        }
    }
    result.add(n - 1)
    return result
}

/**
 * 收支趋势折线图卡片（参考 折线图.md + MagicBento AnalyticsVisual）：
 * - 横向虚线网格（无竖线、无坐标轴刻度线）
 * - 线性双折线 + 柔和渐变填充 + 动画绘制入场
 * - 自动防重叠 X 轴日期刻度
 * - 支持触摸滑动查看任意一天收支详情
 */
@Composable
fun TrendLineChartCard(
    trend: StatsTrendDto?,
    orderIndex: Int = 1,
    modifier: Modifier = Modifier
) {
    val points = trend?.points.orEmpty()
    val drawProgress = remember(points) { Animatable(0f) }
    var activeIdx by remember(points) { mutableIntStateOf(-1) }

    LaunchedEffect(points) {
        if (points.isNotEmpty()) {
            drawProgress.snapTo(0f)
            drawProgress.animateTo(1f, tween(820, easing = FastOutSlowInEasing))
        }
    }

    MagicBentoCard(
        modifier = modifier.fillMaxWidth(),
        orderIndex = orderIndex
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("收支趋势", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0F172A))
                Text(
                    text = if (trend?.granularity == "month") "按月折线" else "按日折线",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B)
                )
            }

            if (points.isEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "当前时间段暂无趋势数据",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B),
                    modifier = Modifier.padding(vertical = 24.dp)
                )
                return@Column
            }

            // 触摸实时读数条 / 默认汇总提示
            val inspected = if (activeIdx in points.indices) points[activeIdx] else null
            Spacer(modifier = Modifier.height(8.dp))
            if (inspected != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFF1F5F9))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = inspected.period,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF0F172A)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "支 ${formatYuan(inspected.expenseCents)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ExpenseRed
                        )
                        Text(
                            text = "收 ${formatYuan(inspected.incomeCents)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = IncomeGreen
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        LegendDotText(ExpenseRed, "支出")
                        LegendDotText(IncomeGreen, "收入")
                    }
                    Text("滑动折线查看明细", fontSize = 11.sp, color = Color(0xFF94A3B8))
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val density = LocalDensity.current
            val axisPaint = remember(density) {
                Paint().apply {
                    isAntiAlias = true
                    color = Color(0xFF64748B).toArgb()
                    textSize = with(density) { 10.5.sp.toPx() }
                }
            }

            val hasIncome = remember(points) { points.any { it.incomeCents > 0 } }
            val maxRaw = remember(points) {
                points.maxOfOrNull { max(it.expenseCents, it.incomeCents) }?.coerceAtLeast(100L) ?: 400L
            }
            val niceMax = remember(maxRaw) {
                (ceil(maxRaw / 100.0 / 4.0) * 4.0 * 100.0).toLong().coerceAtLeast(400L)
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(186.dp)
                    .pointerInput(points) {
                        detectTapGestures { offset ->
                            val padL = 44.dp.toPx()
                            val padR = 12.dp.toPx()
                            val plotW = (size.width - padL - padR).coerceAtLeast(1f)
                            val ratio = ((offset.x - padL) / plotW).coerceIn(0f, 1f)
                            activeIdx = if (points.size == 1) 0 else (ratio * (points.size - 1)).roundToInt()
                        }
                    }
                    .pointerInput(points) {
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { change, _ ->
                                val padL = 44.dp.toPx()
                                val padR = 12.dp.toPx()
                                val plotW = (size.width - padL - padR).coerceAtLeast(1f)
                                val ratio = ((change.position.x - padL) / plotW).coerceIn(0f, 1f)
                                activeIdx = if (points.size == 1) 0 else (ratio * (points.size - 1)).roundToInt()
                            }
                        )
                    }
            ) {
                val padL = 44.dp.toPx()
                val padR = 12.dp.toPx()
                val padT = 10.dp.toPx()
                val padB = 26.dp.toPx()
                val plotW = (size.width - padL - padR).coerceAtLeast(1f)
                val plotH = (size.height - padT - padB).coerceAtLeast(1f)

                val xOf = { i: Int ->
                    if (points.size == 1) padL + plotW / 2f
                    else padL + (i.toFloat() / (points.size - 1)) * plotW
                }
                val yOf = { cents: Long ->
                    padT + plotH - (cents.toFloat() / niceMax.toFloat()) * plotH
                }

                // 1. 横向虚线网格 + Y 轴标签
                val gridDash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                val ticks = 4
                for (i in 0..ticks) {
                    val y = padT + (plotH * i) / ticks
                    val valYuan = ((ticks - i).toFloat() / ticks * niceMax / 100f).roundToInt()
                    drawLine(
                        color = Color(0xFFE2E8F0),
                        start = Offset(padL, y),
                        end = Offset(size.width - padR, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = gridDash
                    )
                    axisPaint.textAlign = Paint.Align.RIGHT
                    drawContext.canvas.nativeCanvas.drawText(
                        "¥$valYuan",
                        padL - 8.dp.toPx(),
                        y + 4.dp.toPx(),
                        axisPaint
                    )
                }

                // 2. 构建支出与收入折线 Path
                val expLine = Path()
                val expArea = Path()
                val incLine = Path()
                val incArea = Path()
                val baseY = padT + plotH

                points.forEachIndexed { i, p ->
                    val x = xOf(i)
                    val ey = yOf(p.expenseCents)
                    val iy = yOf(p.incomeCents)
                    if (i == 0) {
                        expLine.moveTo(x, ey)
                        expArea.moveTo(x, baseY)
                        expArea.lineTo(x, ey)
                        incLine.moveTo(x, iy)
                        incArea.moveTo(x, baseY)
                        incArea.lineTo(x, iy)
                    } else {
                        expLine.lineTo(x, ey)
                        expArea.lineTo(x, ey)
                        incLine.lineTo(x, iy)
                        incArea.lineTo(x, iy)
                    }
                    if (i == points.lastIndex) {
                        expArea.lineTo(x, baseY)
                        expArea.close()
                        incArea.lineTo(x, baseY)
                        incArea.close()
                    }
                }

                // 3. 随 drawProgress 从左至右流畅展开折线和渐变面积
                val revealRight = padL + plotW * drawProgress.value + 6.dp.toPx()
                clipRect(left = padL - 6.dp.toPx(), top = 0f, right = revealRight, bottom = baseY + 4f) {
                    if (points.size > 1) {
                        drawPath(
                            path = expArea,
                            brush = Brush.verticalGradient(
                                colors = listOf(ExpenseRed.copy(alpha = 0.16f), Color.Transparent),
                                startY = padT,
                                endY = baseY
                            )
                        )
                        if (hasIncome) {
                            drawPath(
                                path = incArea,
                                brush = Brush.verticalGradient(
                                    colors = listOf(IncomeGreen.copy(alpha = 0.13f), Color.Transparent),
                                    startY = padT,
                                    endY = baseY
                                )
                            )
                        }
                        drawPath(
                            path = expLine,
                            color = ExpenseRed,
                            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                        if (hasIncome) {
                            drawPath(
                                path = incLine,
                                color = IncomeGreen,
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                    } else {
                        val x = xOf(0)
                        drawCircle(ExpenseRed, radius = 4.5.dp.toPx(), center = Offset(x, yOf(points[0].expenseCents)))
                        if (hasIncome) {
                            drawCircle(IncomeGreen, radius = 4.dp.toPx(), center = Offset(x, yOf(points[0].incomeCents)))
                        }
                    }
                }

                // 4. 触摸准星与高亮点
                if (activeIdx in points.indices) {
                    val ax = xOf(activeIdx)
                    val p = points[activeIdx]
                    drawLine(
                        color = PrimaryBlue.copy(alpha = 0.35f),
                        start = Offset(ax, padT),
                        end = Offset(ax, baseY),
                        strokeWidth = 1.2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
                    )
                    val ey = yOf(p.expenseCents)
                    drawCircle(Color.White, radius = 6.dp.toPx(), center = Offset(ax, ey))
                    drawCircle(ExpenseRed, radius = 4.dp.toPx(), center = Offset(ax, ey))
                    if (hasIncome) {
                        val iy = yOf(p.incomeCents)
                        drawCircle(Color.White, radius = 5.5.dp.toPx(), center = Offset(ax, iy))
                        drawCircle(IncomeGreen, radius = 3.5.dp.toPx(), center = Offset(ax, iy))
                    }
                }

                // 5. X 轴防重叠日期标签
                val minGapPx = 56.dp.toPx()
                val tickIndices = computeNonOverlappingTicks(points.size, plotW, minGapPx)
                tickIndices.forEachIndexed { pos, idx ->
                    val rawPeriod = points[idx].period
                    val label = if (rawPeriod.length >= 10) rawPeriod.substring(5) else rawPeriod
                    val tx = xOf(idx)
                    axisPaint.textAlign = when {
                        points.size > 1 && pos == 0 -> Paint.Align.LEFT
                        points.size > 1 && pos == tickIndices.lastIndex -> Paint.Align.RIGHT
                        else -> Paint.Align.CENTER
                    }
                    drawContext.canvas.nativeCanvas.drawText(
                        label,
                        tx,
                        size.height - 4.dp.toPx(),
                        axisPaint
                    )
                }
            }

            // 底部趋势摘要
            val totalExp = points.sumOf { it.expenseCents }
            val avgExp = totalExp / points.size
            val peak = points.maxByOrNull { it.expenseCents }
            val unitLabel = if (trend?.granularity == "month") "月均支出" else "日均支出"
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$unitLabel ${formatYuan(avgExp)}",
                    fontSize = 11.5.sp,
                    color = Color(0xFF475569)
                )
                if (peak != null && peak.expenseCents > 0) {
                    val peakDay = if (peak.period.length >= 10) peak.period.substring(5) else peak.period
                    Text(
                        text = "峰值 $peakDay (${formatYuan(peak.expenseCents)})",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF334155)
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendDotText(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(label, fontSize = 12.sp, color = Color(0xFF475569))
    }
}

private data class DonutSliceData(
    val name: String,
    val cents: Long,
    val count: Int,
    val pct: Float,
    val color: Color,
    val startDeg: Float,
    val sweepDeg: Float
) {
    val midRad: Double
        get() = Math.toRadians((startDeg + sweepDeg / 2f).toDouble())
}

private fun polarOffset(cx: Float, cy: Float, r: Float, angleRad: Double): Offset =
    Offset(cx + (r * cos(angleRad)).toFloat(), cy + (r * sin(angleRad)).toFloat())

private fun buildRoundedDonutSlicePath(
    cx: Float,
    cy: Float,
    rInner: Float,
    rOuter: Float,
    startDeg: Float,
    sweepDeg: Float,
    cornerRadiusPx: Float
): Path {
    val path = Path()
    if (sweepDeg <= 0.1f) return path

    if (sweepDeg >= 359.5f) {
        path.addOval(Rect(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter))
        val innerPath = Path().apply {
            addOval(Rect(cx - rInner, cy - rInner, cx + rInner, cy + rInner))
        }
        path.op(path, innerPath, androidx.compose.ui.graphics.PathOperation.Difference)
        return path
    }

    val startRad = Math.toRadians(startDeg.toDouble())
    val endRad = Math.toRadians((startDeg + sweepDeg).toDouble())
    val spanRad = endRad - startRad

    val thickness = rOuter - rInner
    val maxCr = min(cornerRadiusPx, thickness * 0.45f)
    val sinLim = sin(min(PI / 2 - 0.01, spanRad * 0.40))

    val crOut = min(maxCr.toDouble(), (rOuter * sinLim) / (1.0 + sinLim)).coerceAtLeast(0.0).toFloat()
    val crIn = min(maxCr.toDouble(), (rInner * sinLim) / max(0.05, 1.0 - sinLim)).coerceAtLeast(0.0).toFloat()

    val aOutRad = if (crOut > 0.5f) asin((crOut / (rOuter - crOut)).coerceIn(0f, 0.96f).toDouble()) else 0.0
    val aInRad = if (crIn > 0.5f) asin((crIn / (rInner + crIn)).coerceIn(0f, 0.96f).toDouble()) else 0.0

    val aOutDeg = Math.toDegrees(aOutRad).toFloat()
    val aInDeg = Math.toDegrees(aInRad).toFloat()

    val rRadOut = if (crOut > 0.5f) sqrt(max(0f, (rOuter - crOut) * (rOuter - crOut) - crOut * crOut)) else rOuter
    val rRadIn = if (crIn > 0.5f) sqrt(max(0f, (rInner + crIn) * (rInner + crIn) - crIn * crIn)) else rInner

    val p0 = polarOffset(cx, cy, rRadOut, startRad)
    val p1 = polarOffset(cx, cy, rOuter, startRad + aOutRad)
    val p3 = polarOffset(cx, cy, rRadOut, endRad)
    val p4 = polarOffset(cx, cy, rRadIn, endRad)
    val p5 = polarOffset(cx, cy, rInner, endRad - aInRad)
    val p7 = polarOffset(cx, cy, rRadIn, startRad)

    val ctrlOutStart = polarOffset(cx, cy, rOuter, startRad)
    val ctrlOutEnd = polarOffset(cx, cy, rOuter, endRad)
    val ctrlInEnd = polarOffset(cx, cy, rInner, endRad)
    val ctrlInStart = polarOffset(cx, cy, rInner, startRad)

    val outerRect = Rect(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter)
    val innerRect = Rect(cx - rInner, cy - rInner, cx + rInner, cy + rInner)

    val outerSweep = (sweepDeg - 2f * aOutDeg).coerceAtLeast(0.1f)
    val innerSweep = (sweepDeg - 2f * aInDeg).coerceAtLeast(0.1f)

    path.moveTo(p0.x, p0.y)
    if (crOut > 0.5f) path.quadraticTo(ctrlOutStart.x, ctrlOutStart.y, p1.x, p1.y)
    path.arcTo(outerRect, startDeg + aOutDeg, outerSweep, false)
    if (crOut > 0.5f) path.quadraticTo(ctrlOutEnd.x, ctrlOutEnd.y, p3.x, p3.y)
    path.lineTo(p4.x, p4.y)
    if (crIn > 0.5f) path.quadraticTo(ctrlInEnd.x, ctrlInEnd.y, p5.x, p5.y)
    path.arcTo(innerRect, startDeg + sweepDeg - aInDeg, -innerSweep, false)
    if (crIn > 0.5f) path.quadraticTo(ctrlInStart.x, ctrlInStart.y, p7.x, p7.y)
    path.close()
    return path
}

/**
 * 支出分类占比饼状图卡片（参考 饼状图.html ECharts pie-padAngle 环形圆角分段图）：
 * - 圆角分段环形饼图（padAngle 留白 + borderRadius 圆角）
 * - 点击扇区或下方图例均可弹性外扩高亮，并在圆环中央放大展示占比与金额
 */
@Composable
fun CategoryDonutChartCard(
    categories: List<CategoryStatDto>,
    categoryColorMap: Map<String, Color>,
    orderIndex: Int = 2,
    modifier: Modifier = Modifier
) {
    val sorted = remember(categories) {
        categories.filter { it.expenseCents > 0 }.sortedByDescending { it.expenseCents }
    }
    val totalCents = remember(sorted) { sorted.sumOf { it.expenseCents } }
    val totalCount = remember(sorted) { sorted.sumOf { it.count } }

    var selectedIdx by remember(sorted) { mutableIntStateOf(-1) }
    val sweepAnim = remember(sorted) { Animatable(0f) }

    LaunchedEffect(sorted) {
        if (sorted.isNotEmpty()) {
            sweepAnim.snapTo(0f)
            sweepAnim.animateTo(1f, tween(760, easing = FastOutSlowInEasing))
        }
    }

    val slices = remember(sorted, categoryColorMap) {
        if (sorted.isEmpty() || totalCents <= 0L) return@remember emptyList()
        val padDeg = if (sorted.size == 1) 0f else min(4.8f, 34f / sorted.size)
        val availDeg = (360f - padDeg * sorted.size).coerceAtLeast(30f)
        val rawDegs = sorted.map { (it.expenseCents.toFloat() / totalCents) * availDeg }
        val minSliceDeg = if (sorted.size > 1) 4f else availDeg
        val adj = rawDegs.map { max(minSliceDeg, it) }
        val scale = availDeg / adj.sum()

        var cursor = -90f
        sorted.mapIndexed { idx, cat ->
            val sweep = adj[idx] * scale
            val start = cursor + padDeg / 2f
            cursor += sweep + padDeg
            val color = cat.categoryId?.let { categoryColorMap[it] }
                ?: DONUT_FALLBACK_COLORS[idx % DONUT_FALLBACK_COLORS.size]
            val pct = (cat.expenseCents.toFloat() / totalCents) * 100f
            DonutSliceData(
                name = cat.categoryName.ifBlank { "未标注" },
                cents = cat.expenseCents,
                count = cat.count,
                pct = pct,
                color = color,
                startDeg = start,
                sweepDeg = sweep
            )
        }
    }

    MagicBentoCard(
        modifier = modifier.fillMaxWidth(),
        orderIndex = orderIndex
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("支出分类占比", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0F172A))
                Text("点击扇区或分类高亮", fontSize = 12.sp, color = Color(0xFF64748B))
            }

            if (slices.isEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "当前时间段暂无分类支出",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B),
                    modifier = Modifier.padding(vertical = 24.dp)
                )
                return@Column
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 每个扇区独立的弹性突出位移
            val popFactors = slices.indices.map { i ->
                animateFloatAsState(
                    targetValue = if (selectedIdx == i) 1f else 0f,
                    animationSpec = spring(dampingRatio = 0.58f, stiffness = 460f),
                    label = "slicePop$i"
                ).value
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(206.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .size(204.dp)
                        .pointerInput(slices) {
                            detectTapGestures { tap ->
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val dx = tap.x - cx
                                val dy = tap.y - cy
                                val dist = hypot(dx, dy)
                                val rOuter = size.width * 0.44f
                                val rInner = size.width * 0.25f
                                if (dist < rInner * 0.85f || dist > rOuter * 1.15f) {
                                    selectedIdx = -1
                                    return@detectTapGestures
                                }
                                var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                                if (deg < -90f) deg += 360f
                                val hit = slices.indexOfFirst { s ->
                                    deg >= s.startDeg && deg <= s.startDeg + s.sweepDeg
                                }
                                selectedIdx = if (hit == selectedIdx) -1 else hit
                            }
                        }
                ) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val rOuter = size.width * 0.44f
                    val rInner = size.width * 0.265f
                    val cornerPx = 9.dp.toPx()
                    val popDist = 6.5.dp.toPx()
                    val progress = sweepAnim.value

                    slices.forEachIndexed { i, slice ->
                        val pop = popFactors[i]
                        val offsetX = (cos(slice.midRad) * popDist * pop).toFloat()
                        val offsetY = (sin(slice.midRad) * popDist * pop).toFloat()
                        val effectiveSweep = (slice.sweepDeg * progress).coerceAtLeast(0.1f)
                        val extraR = 2.dp.toPx() * pop
                        val path = buildRoundedDonutSlicePath(
                            cx = cx + offsetX,
                            cy = cy + offsetY,
                            rInner = rInner,
                            rOuter = rOuter + extraR,
                            startDeg = slice.startDeg,
                            sweepDeg = effectiveSweep,
                            cornerRadiusPx = cornerPx
                        )
                        val alpha = when {
                            selectedIdx == -1 -> 1f
                            selectedIdx == i -> 1f
                            else -> 0.36f
                        }
                        drawPath(path = path, color = slice.color.copy(alpha = alpha))
                    }
                }

                // 环形中心强调标签（仿 饼状图.html emphasis.label position: center）
                val activeSlice = if (selectedIdx in slices.indices) slices[selectedIdx] else null
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 48.dp)
                ) {
                    Text(
                        text = activeSlice?.name ?: "总支出",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF64748B),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = activeSlice?.let { String.format("%.1f%%", it.pct) }
                            ?: formatYuan(totalCents),
                        fontSize = if (activeSlice != null) 22.sp else 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = activeSlice?.color ?: Color(0xFF0F172A),
                        maxLines = 1
                    )
                    Text(
                        text = activeSlice?.let { "${formatYuan(it.cents)} · ${it.count}笔" }
                            ?: "共 ${totalCount} 笔",
                        fontSize = 10.5.sp,
                        color = Color(0xFF64748B),
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 交互图例列表
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                slices.forEachIndexed { idx, s ->
                    val isSelected = selectedIdx == idx
                    val rowBg = if (isSelected) Color(0xFFF1F5F9) else Color.Transparent
                    val dimAlpha = if (selectedIdx != -1 && !isSelected) 0.55f else 1f
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(rowBg)
                            .clickable { selectedIdx = if (selectedIdx == idx) -1 else idx }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(s.color.copy(alpha = dimAlpha))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = s.name,
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = Color(0xFF0F172A).copy(alpha = dimAlpha),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${s.count}笔",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = formatYuan(s.cents),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF0F172A).copy(alpha = dimAlpha)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFFF1F5F9))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = String.format("%.1f%%", s.pct),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF334155)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
