package com.duoledger.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign

/**
 * MagicBento 风格卡片容器（移植自 React Bits MagicBento 浅色主题）：
 * - 交错弹簧入场（位移 + 缩放 + 淡入）
 * - 柔和纵向渐变表面 + 1dp 内嵌高光描边
 * - 按压弹簧缩放反馈 + 触控光晕与边框扩散光波
 */
@Composable
fun MagicBentoCard(
    modifier: Modifier = Modifier,
    orderIndex: Int = 0,
    cornerRadius: Dp = 20.dp,
    darkHero: Boolean = false,
    glowColor: Color = if (darkHero) LimeAccent else PrimaryBlue,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val shape = RoundedCornerShape(cornerRadius)

    val introAlpha = remember { Animatable(0f) }
    val introOffsetY = remember { Animatable(with(density) { 16.dp.toPx() }) }
    val introScale = remember { Animatable(0.97f) }

    LaunchedEffect(Unit) {
        val delayMs = (orderIndex.coerceIn(0, 8) * 55).toLong()
        if (delayMs > 0) delay(delayMs)
        launch {
            introAlpha.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
        }
        launch {
            introOffsetY.animateTo(
                0f,
                spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
            )
        }
        launch {
            introScale.animateTo(
                1f,
                spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
            )
        }
    }

    var isPressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 480f),
        label = "bentoPress"
    )

    var touchOrigin by remember { mutableStateOf(Offset.Unspecified) }
    val waveProgress = remember { Animatable(1f) }
    var cardWidthPx by remember { mutableFloatStateOf(0f) }
    var cardHeightPx by remember { mutableFloatStateOf(0f) }

    val surfaceBrush = if (darkHero) {
        Brush.linearGradient(
            colors = listOf(Color(0xFF1B1730), Color(0xFF2D2560), Color(0xFF5A3FE0))
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(Color.White, Color(0xFFFAFBFD))
        )
    }

    val rimColor = if (darkHero) {
        Color.White.copy(alpha = 0.18f)
    } else {
        Color.White.copy(alpha = 0.9f)
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                alpha = introAlpha.value
                translationY = introOffsetY.value
                val s = introScale.value * pressScale
                scaleX = s
                scaleY = s
            }
            .shadow(
                elevation = if (darkHero) 14.dp else 6.dp,
                shape = shape,
                ambientColor = PrimaryBlue.copy(alpha = if (darkHero) 0.30f else 0.10f),
                spotColor = PrimaryBlue.copy(alpha = if (darkHero) 0.36f else 0.14f)
            )
            .clip(shape)
            .background(surfaceBrush)
            .border(1.dp, rimColor, shape)
            .onSizeChanged {
                cardWidthPx = it.width.toFloat()
                cardHeightPx = it.height.toFloat()
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull() ?: continue
                        if (change.pressed && !isPressed) {
                            isPressed = true
                            touchOrigin = change.position
                            scope.launch {
                                waveProgress.snapTo(0f)
                                waveProgress.animateTo(
                                    1f,
                                    tween(durationMillis = 720, easing = FastOutSlowInEasing)
                                )
                            }
                        } else if (!change.pressed && isPressed) {
                            isPressed = false
                        }
                    }
                }
            }
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
    ) {
        // 内部内容
        content()

        // 顶部细高光 + 触控聚光灯 & 边框扩散光波
        Canvas(modifier = Modifier.matchParentSize()) {
            val crPx = cornerRadius.toPx()

            // 顶部内高光
            drawLine(
                color = Color.White.copy(alpha = if (darkHero) 0.25f else 0.9f),
                start = Offset(crPx, 1f),
                end = Offset(size.width - crPx, 1f),
                strokeWidth = 1.2f
            )

            val p = waveProgress.value
            if (p < 0.999f && touchOrigin != Offset.Unspecified) {
                val maxR = hypot(cardWidthPx, cardHeightPx).coerceAtLeast(180f)
                val eased = 1f - (1f - p) * (1f - p)
                val radius = maxR * eased + 28f
                val fade = (1f - p) * (1f - p)

                // 柔和内光斑
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glowColor.copy(alpha = (if (darkHero) 0.24f else 0.11f) * fade),
                            Color.Transparent
                        ),
                        center = touchOrigin,
                        radius = radius.coerceAtLeast(1f)
                    ),
                    radius = radius,
                    center = touchOrigin
                )

                // 边框光波环
                drawRoundRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glowColor.copy(alpha = 0.65f * fade),
                            Color.Transparent
                        ),
                        center = touchOrigin,
                        radius = (radius * 0.9f).coerceAtLeast(1f)
                    ),
                    cornerRadius = CornerRadius(crPx, crPx),
                    style = Stroke(width = 2.dp.toPx())
                )
            }
        }
    }
}

/**
 * JellyRadio 项定义
 */
data class JellyRadioItem<T>(
    val value: T,
    val label: String,
    val icon: ImageVector? = null
)

/**
 * JellyRadio 果冻弹簧单选导航组（移植自 React Bits JellyRadio）：
 * - 选中项宽先于高果冻回弹（scaleX 更快更有弹性，scaleY 延迟 45ms 柔和跟进）
 * - 相邻项按距离错峰被弹性推开（translationX + 轻微收缩 shrink）
 * - 支持横向滚动（筛选栏）或等宽铺满（底部导航栏）
 */
@Composable
fun <T> JellyRadioGroup(
    items: List<JellyRadioItem<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    chipColor: Color = Color.White,
    activeColor: Color = PrimaryBlue,
    textColor: Color = Color(0xFF334155),
    activeTextColor: Color = Color.White,
    height: Dp = 36.dp,
    fontSize: TextUnit = 13.sp,
    horizontalPadding: Dp = 14.dp,
    gap: Dp = 7.dp,
    swell: Float = 0.12f,
    bargeDp: Dp = 4.5.dp,
    shrink: Float = 0.04f,
    staggerMs: Long = 22L,
    scrollable: Boolean = true
) {
    val selectedIdx = items.indexOfFirst { it.value == selectedValue }.coerceAtLeast(0)
    val density = LocalDensity.current
    val bargePx = with(density) { bargeDp.toPx() }
    val chipWidths = remember(items.size) { mutableStateMapOf<Int, Float>() }

    val rowModifier = if (scrollable) {
        modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 5.dp)
    } else {
        modifier.padding(horizontal = 6.dp, vertical = 5.dp)
    }

    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { index, item ->
            val isSelected = index == selectedIdx
            val far = abs(index - selectedIdx)
            val dir = sign((index - selectedIdx).toFloat())
            val selectedWidth = chipWidths[selectedIdx] ?: with(density) { 80.dp.toPx() }
            val targetTx = dir * ((selectedWidth * swell) / 2f + bargePx)
            val targetScale = if (isSelected) 1f + swell else 1f - shrink

            val animX = remember(item.value) { Animatable(0f) }
            val animSx = remember(item.value) { Animatable(targetScale) }
            val animSy = remember(item.value) { Animatable(targetScale) }

            LaunchedEffect(selectedIdx, selectedWidth) {
                val baseStiffness = 560f * (1f - 0.12f * min(far, 3))
                val dMs = far * staggerMs

                launch {
                    if (dMs > 0) delay(dMs)
                    animX.animateTo(
                        targetValue = targetTx,
                        animationSpec = spring(
                            dampingRatio = 0.72f,
                            stiffness = baseStiffness
                        )
                    )
                }
                launch {
                    if (dMs > 0) delay(dMs)
                    // 宽度方向更脆更有果冻弹跳
                    animSx.animateTo(
                        targetValue = targetScale,
                        animationSpec = spring(
                            dampingRatio = 0.48f,
                            stiffness = baseStiffness * 1.24f
                        )
                    )
                }
                launch {
                    // 高度方向稍晚 45ms 跟进，形成 wide-before-tall 果冻质感
                    delay(dMs + 45L)
                    animSy.animateTo(
                        targetValue = targetScale,
                        animationSpec = spring(
                            dampingRatio = 0.68f,
                            stiffness = baseStiffness * 0.86f
                        )
                    )
                }
            }

            val interactionSource = remember { MutableInteractionSource() }
            val pressed by interactionSource.collectIsPressedAsState()
            val pressFactor by animateFloatAsState(
                targetValue = if (pressed) 0.95f else 1f,
                animationSpec = tween(110),
                label = "chipPress"
            )
            val bgColor by animateColorAsState(
                targetValue = if (isSelected) activeColor else chipColor,
                animationSpec = tween(190),
                label = "chipBg"
            )
            val fgColor by animateColorAsState(
                targetValue = if (isSelected) activeTextColor else textColor,
                animationSpec = tween(190),
                label = "chipFg"
            )

            val pillShape = RoundedCornerShape(999.dp)
            Box(
                modifier = Modifier
                    .zIndex(if (isSelected) 2f else 0f)
                    .onSizeChanged { chipWidths[index] = it.width.toFloat() }
                    .graphicsLayer {
                        translationX = animX.value
                        scaleX = animSx.value * pressFactor
                        scaleY = animSy.value * pressFactor
                    }
                    .shadow(
                        elevation = if (isSelected) 6.dp else 1.dp,
                        shape = pillShape,
                        ambientColor = activeColor.copy(alpha = 0.3f),
                        spotColor = activeColor.copy(alpha = 0.35f)
                    )
                    .clip(pillShape)
                    .background(bgColor)
                    .border(
                        width = 1.dp,
                        color = if (isSelected) activeColor else Color(0xFFE2E8F0),
                        shape = pillShape
                    )
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = { onSelect(item.value) }
                    )
                    .height(height)
                    .padding(horizontal = horizontalPadding),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.icon != null) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = fgColor,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = item.label,
                        color = fgColor,
                        fontSize = fontSize,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * 基于 JellyRadio 的底部悬浮果冻导航栏
 */
@Composable
fun JellyBottomBar(
    items: List<JellyRadioItem<Int>>,
    selectedTab: Int,
    onSelect: (Int) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White.copy(alpha = 0.95f))
            .border(width = 1.dp, color = Color(0xFFE2E8F0))
            .navigationBarsPadding()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        val compact = items.size >= 4
        JellyRadioGroup(
            items = items,
            selectedValue = selectedTab,
            onSelect = onSelect,
            chipColor = Color(0xFFF1F5F9),
            activeColor = PrimaryBlue,
            textColor = Color(0xFF475569),
            activeTextColor = Color.White,
            height = 40.dp,
            fontSize = if (compact) 12.sp else 13.sp,
            horizontalPadding = if (compact) 10.dp else 16.dp,
            gap = if (compact) 6.dp else 10.dp,
            swell = if (compact) 0.08f else 0.10f,
            bargeDp = if (compact) 3.dp else 4.dp,
            shrink = 0.03f,
            scrollable = false
        )
    }
}
