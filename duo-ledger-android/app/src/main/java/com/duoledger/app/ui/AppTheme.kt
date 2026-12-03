package com.duoledger.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val PrimaryBlue = Color(0xFF1E40AF)
val AccentTeal = Color(0xFF0D9488)
val ExpenseRed = Color(0xFFDC2626)
val IncomeGreen = Color(0xFF16A34A)
val TransferIndigo = Color(0xFF6366F1)
val SurfaceBg = Color(0xFFF4F6FA)

private val DuoColorScheme = lightColorScheme(
    primary = PrimaryBlue,
    onPrimary = Color.White,
    secondary = AccentTeal,
    onSecondary = Color.White,
    background = SurfaceBg,
    surface = Color.White,
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A)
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
