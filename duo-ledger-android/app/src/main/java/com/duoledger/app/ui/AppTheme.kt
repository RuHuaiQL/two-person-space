package com.duoledger.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * DuoLedger「暮光紫 × 青柠」设计语言：
 * - 主色：电光紫（沿用 PrimaryBlue 变量名，避免全局改名，各页面自动换肤）
 * - 强调：青柠绿（选中态 / 行动按钮）
 * - 深墨：导航选中块与主卡底色
 * - 支出：珊瑚橙红；收入：薄荷绿
 */
val PrimaryBlue = Color(0xFF6C4CF5)
val AccentTeal = Color(0xFF14B8A6)
val ExpenseRed = Color(0xFFF0623E)
val IncomeGreen = Color(0xFF17A673)
val TransferIndigo = Color(0xFF7C83F7)
val SurfaceBg = Color(0xFFF6F4FC)

val InkDark = Color(0xFF16131F)
val InkSoft = Color(0xFF2A2342)
val LimeAccent = Color(0xFFCBF16A)
val LimeDeep = Color(0xFF8DB82A)
val LilacSoft = Color(0xFFEFEAFF)
val PeachSoft = Color(0xFFFFEBE3)
val MintSoft = Color(0xFFE4F6EE)

val TextPrimary = Color(0xFF16131F)
val TextSecondary = Color(0xFF6E6A84)
val TextMuted = Color(0xFFA19DB4)

/** 全局柔光背景：左上薰衣草紫 → 中段雾白 → 右下淡青柠 */
val AppBackgroundBrush: Brush = Brush.linearGradient(
    colors = listOf(Color(0xFFF1ECFF), Color(0xFFF7F6FC), Color(0xFFF3F9E6)),
    start = Offset(0f, 0f),
    end = Offset(1400f, 2600f)
)

private val DuoColorScheme = lightColorScheme(
    primary = PrimaryBlue,
    onPrimary = Color.White,
    secondary = AccentTeal,
    onSecondary = Color.White,
    background = SurfaceBg,
    surface = Color.White,
    onBackground = TextPrimary,
    onSurface = TextPrimary
)

@Composable
fun DuoLedgerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DuoColorScheme,
        content = content
    )
}

fun formatYuan(cents: Long, showPlus: Boolean = false): String {
    val negative = cents < 0
    val abs = kotlin.math.abs(cents)
    val yuan = abs / 100
    val fen = abs % 100
    val sign = when {
        negative -> "-"
        showPlus && cents > 0 -> "+"
        else -> ""
    }
    return "${sign}¥$yuan.${fen.toString().padStart(2, '0')}"
}

private val LOCAL_DATE_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

fun formatLocalDateTime(iso: String): String {
    val trimmed = iso.trim()
    if (trimmed.isEmpty()) return "-"
    val zone = ZoneId.systemDefault()
    val localZdt = runCatching { OffsetDateTime.parse(trimmed).atZoneSameInstant(zone) }.getOrNull()
        ?: runCatching { Instant.parse(trimmed).atZone(zone) }.getOrNull()
    return localZdt?.format(LOCAL_DATE_TIME_FMT)
        ?: trimmed.take(16).replace("T", " ")
}

/**
 * 将默认的“成员A / 成员B”映射为两位主人的真实简称（LSH / HYX），
 * 其余自定义昵称原样保留。
 */
fun friendlyMemberName(displayName: String?, username: String? = null): String {
    val u = username?.trim().orEmpty()
    val d = displayName?.trim().orEmpty()
    val normalized = d.replace(" ", "").uppercase()
    return when {
        u.equals("lsh", ignoreCase = true) || normalized == "成员A" || normalized == "MEMBERA" -> "LSH"
        u.equals("hyx", ignoreCase = true) || normalized == "成员B" || normalized == "MEMBERB" -> "HYX"
        d.isNotEmpty() -> d
        u.isNotEmpty() -> u.uppercase()
        else -> "你好"
    }
}
