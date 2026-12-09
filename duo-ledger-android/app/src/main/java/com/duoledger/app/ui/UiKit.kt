package com.duoledger.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private val UI_HM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val UI_MD_HM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/**
 * 极简三段式模块顶栏（呼应第二张参考图：左侧圆角图标徽章 · 居中标题 · 右侧圆角功能钮）
 */
@Composable
fun ModuleTopBar(
    title: String,
    leadingIcon: ImageVector,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingTint: Color = InkDark,
    onLeadingClick: (() -> Unit)? = null,
    trailingIcon: ImageVector? = null,
    trailingTint: Color = InkDark,
    trailingSpinning: Boolean = false,
    trailingBadgeText: String? = null,
    onTrailingClick: (() -> Unit)? = null
) {
    val spinAngle = if (trailingSpinning) {
        val t = rememberInfiniteTransition(label = "topBarSpin")
        val a by t.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
            label = "topBarSpinAngle"
        )
        a
    } else 0f

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TopBarSquareButton(
            icon = leadingIcon,
            tint = leadingTint,
            onClick = onLeadingClick
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        when {
            trailingIcon != null -> {
                TopBarSquareButton(
                    icon = trailingIcon,
                    tint = trailingTint,
                    rotationZ = spinAngle,
                    onClick = onTrailingClick
                )
            }
            !trailingBadgeText.isNullOrBlank() -> {
                Box(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(LilacSoft)
                        .border(1.dp, Color.White, RoundedCornerShape(14.dp))
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = trailingBadgeText,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = PrimaryBlue
                    )
                }
            }
            else -> Spacer(modifier = Modifier.size(42.dp))
        }
    }
}

@Composable
private fun TopBarSquareButton(
    icon: ImageVector,
    tint: Color,
    rotationZ: Float = 0f,
    onClick: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .size(42.dp)
            .then(if (onClick != null) Modifier.bouncyClickable(pressedScale = 0.90f, onClick = onClick) else Modifier)
            .shadow(
                elevation = 8.dp,
                shape = shape,
                ambientColor = PrimaryBlue.copy(alpha = 0.12f),
                spotColor = PrimaryBlue.copy(alpha = 0.16f)
            )
            .clip(shape)
            .background(Color.White)
            .border(1.dp, Color.White, shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer { this.rotationZ = rotationZ }
        )
    }
}

/**
 * 柔和白卡容器（与首页 SoftCard 同源，统一用于所有二级模块）
 */
@Composable
fun SoftSurfaceCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    background: Brush = Brush.verticalGradient(listOf(Color.White, Color(0xFFFCFBFF))),
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .then(if (onClick != null) Modifier.bouncyClickable(pressedScale = 0.975f, onClick = onClick) else Modifier)
            .shadow(
                elevation = 12.dp,
                shape = shape,
                ambientColor = PrimaryBlue.copy(alpha = 0.09f),
                spotColor = PrimaryBlue.copy(alpha = 0.13f)
            )
            .clip(shape)
            .background(background)
            .border(1.dp, Color.White, shape),
        content = content
    )
}

/**
 * 柔和粉彩指标/快捷卡（呼应第二张参考图中屏与右屏的双色粉彩小卡）
 */
@Composable
fun PastelStatTile(
    label: String,
    value: String,
    icon: ImageVector,
    containerColor: Color,
    iconBgColor: Color,
    modifier: Modifier = Modifier,
    iconTint: Color = Color.White,
    valueColor: Color = TextPrimary,
    sublabel: String? = null,
    onClick: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .then(if (onClick != null) Modifier.bouncyClickable(pressedScale = 0.96f, onClick = onClick) else Modifier)
            .clip(shape)
            .background(containerColor)
            .border(1.dp, Color.White.copy(alpha = 0.85f), shape)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(iconBgColor),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = value,
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!sublabel.isNullOrBlank()) {
            Text(
                text = sublabel,
                fontSize = 11.sp,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 简洁分段胶囊切换器（呼应第二张参考图中屏的 Income / Expenses 分段开关）
 */
@Composable
fun <T> SegmentedPillSwitch(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    activeColorProvider: (T) -> Color = { PrimaryBlue }
) {
    val trackShape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(Color(0xFFF1EFF9))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val targetBg = if (isSelected) activeColorProvider(value) else Color.Transparent
            val bg by animateColorAsState(targetBg, tween(200), label = "segBg")
            val fg by animateColorAsState(
                if (isSelected) Color.White else TextSecondary,
                tween(200),
                label = "segFg"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .bouncyClickable(pressedScale = 0.96f) { onSelect(value) }
                    .clip(RoundedCornerShape(12.dp))
                    .background(bg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1
                )
            }
        }
    }
}

fun formatRelativeTime(iso: String): String? {
    val zone = ZoneId.systemDefault()
    val zdt: ZonedDateTime = runCatching { OffsetDateTime.parse(iso.trim()).atZoneSameInstant(zone) }.getOrNull()
        ?: runCatching { Instant.parse(iso.trim()).atZone(zone) }.getOrNull()
        ?: return null
    val today = LocalDate.now(zone)
    return when (zdt.toLocalDate()) {
        today -> "今天 ${zdt.format(UI_HM_FMT)}"
        today.minusDays(1) -> "昨天 ${zdt.format(UI_HM_FMT)}"
        else -> zdt.format(UI_MD_HM_FMT)
    }
}

fun categoryEmojiFor(name: String?, direction: String): String {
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
