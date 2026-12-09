package com.duoledger.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

data class NavTab(
    val label: String,
    val icon: ImageVector
)

/**
 * 悬浮胶囊底部导航：
 * - 深墨色选中块在各项之间弹簧滑动，移动越快横向拉伸越明显（果冻拖尾感），落位后回弹复原；
 * - 选中图标切换为青柠色并轻微放大，按下时弹性缩小；
 * - 支持红点角标（用于提示「自动记账」监听掉线）。
 */
@Composable
fun FloatingNavBar(
    tabs: List<NavTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    badgeIndices: Set<Int> = emptySet()
) {
    var rowWidthPx by remember { mutableFloatStateOf(0f) }
    val indicatorX = remember { Animatable(0f) }
    var placed by remember { mutableStateOf(false) }
    val itemWidthPx = if (tabs.isNotEmpty()) rowWidthPx / tabs.size else 0f

    LaunchedEffect(selectedIndex, itemWidthPx) {
        if (itemWidthPx <= 0f) return@LaunchedEffect
        val target = selectedIndex * itemWidthPx
        if (!placed) {
            indicatorX.snapTo(target)
            placed = true
        } else {
            indicatorX.animateTo(target, spring(dampingRatio = 0.66f, stiffness = 420f))
        }
    }

    val barShape = RoundedCornerShape(28.dp)
    val pillShape = RoundedCornerShape(15.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .shadow(
                    elevation = 18.dp,
                    shape = barShape,
                    ambientColor = PrimaryBlue.copy(alpha = 0.16f),
                    spotColor = PrimaryBlue.copy(alpha = 0.24f)
                )
                .clip(barShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.98f), Color(0xFFF9F7FF).copy(alpha = 0.98f))
                    )
                )
                .border(1.dp, Color.White, barShape)
                .padding(horizontal = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { rowWidthPx = it.width.toFloat() }
            ) {
                if (placed) {
                    Box(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .size(width = 52.dp, height = 34.dp)
                            .graphicsLayer {
                                val pillWidthPx = 52.dp.toPx()
                                val stretch = (abs(indicatorX.velocity) / (itemWidthPx.coerceAtLeast(1f) * 14f))
                                    .coerceIn(0f, 0.55f)
                                translationX = indicatorX.value + (itemWidthPx - pillWidthPx) / 2f
                                scaleX = 1f + stretch
                                scaleY = 1f - stretch * 0.32f
                            }
                            .shadow(
                                elevation = 8.dp,
                                shape = pillShape,
                                ambientColor = InkDark.copy(alpha = 0.35f),
                                spotColor = InkDark.copy(alpha = 0.4f)
                            )
                            .clip(pillShape)
                            .background(Brush.linearGradient(listOf(InkSoft, InkDark)))
                    )
                }
                Row(modifier = Modifier.fillMaxSize()) {
                    tabs.forEachIndexed { idx, tab ->
                        NavBarItem(
                            tab = tab,
                            selected = idx == selectedIndex,
                            showBadge = idx in badgeIndices,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            onClick = { onSelect(idx) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NavBarItem(
    tab: NavTab,
    selected: Boolean,
    showBadge: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val iconScale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.84f
            selected -> 1.1f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.42f, stiffness = 520f),
        label = "navIconScale"
    )
    val iconTint by animateColorAsState(
        targetValue = if (selected) LimeAccent else Color(0xFF8F8BA6),
        animationSpec = tween(240),
        label = "navIconTint"
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) InkDark else TextMuted,
        animationSpec = tween(240),
        label = "navLabelColor"
    )

    Column(
        modifier = modifier.clickable(
            interactionSource = source,
            indication = null,
            onClick = onClick
        ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .padding(top = 8.dp)
                .size(width = 52.dp, height = 34.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = tab.icon,
                contentDescription = tab.label,
                tint = iconTint,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    }
            )
            if (showBadge) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 5.dp, end = 11.dp)
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(ExpenseRed)
                        .border(1.5.dp, Color.White, CircleShape)
                )
            }
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = tab.label,
            fontSize = 10.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = labelColor,
            maxLines = 1
        )
    }
}

/** 弹性按压点击：按下缩小、松手带回弹，无水波纹 */
fun Modifier.bouncyClickable(
    pressedScale: Float = 0.96f,
    onClick: () -> Unit
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 600f),
        label = "bouncyScale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(interactionSource = source, indication = null, onClick = onClick)
}
