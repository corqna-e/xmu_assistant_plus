package com.xmu.assistant

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/**
 * 签到成功动画：数字签到、雷达签到、协助签到三种模式共用这一个组件。
 *
 * 用全屏 Dialog 承载，调用页不需要改根布局，也不遮挡系统栏与底栏的原有层级。
 * 只有副标题随模式变化；动画本体、时长与结束回调三处完全一致。
 * 默认停留 3000ms 后回调 [onFinished] —— 协助签到「成功 3s 后自动回退」直接复用这个时机，
 * 其余模式可在回调里关掉覆盖层或留在原页。
 *
 * 三段进度（0..1）：主色圆弹入 → 对勾第一段 → 对勾第二段；外圈涟漪独立循环，
 * 不随进度重置，收尾时也不会突然跳回初始半径。
 */
@Composable
internal fun RollcallSuccessAnimation(
    visible: Boolean,
    subtitle: String = "",
    /** 主标题：普通模式「签到成功」，协助模式「协助签到成功」。 */
    title: String = "签到成功",
    durationMillis: Long = 3000L,
    /** false 时只播一次且不自动退出，由底部动作键或返回键结束。 */
    autoFinish: Boolean = true,
    actionLabel: String = "",
    onAction: () -> Unit = {},
    onFinished: () -> Unit,
) {
    if (!visible) return
    val progress = remember { Animatable(0f) }
    val ripple by rememberInfiniteTransition(label = "successRipple").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "successRippleValue",
    )
    LaunchedEffect(visible) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(620, easing = FastOutSlowInEasing))
        if (autoFinish) {
            delay((durationMillis - 620L).coerceAtLeast(0L))
            onFinished()
        }
    }
    val primary = themePrimary()
    val ink = if (LocalXmuDarkTheme.current) {
        MaterialTheme.colorScheme.onBackground
    } else {
        Color(0xFF16283F)
    }
    val subInk = MaterialTheme.colorScheme.onSurfaceVariant
    Dialog(
        onDismissRequest = onFinished,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                // 整屏淡蓝：与后续「前往签到」页同一底色口径，深色跟随主题。
                .background(MaterialTheme.colorScheme.background)
                // 成功页点击空白处返回：整屏吃一次点击，不带波纹；
                // 「去协助签到」等按钮自己消费点击，不受影响。
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onFinished() },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(horizontal = 24.dp),
            ) {
                Canvas(Modifier.size(168.dp)) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension / 2f
                    val p = progress.value
                    // 两道涟漪：相位差半圈，半径外扩同时淡出，不与进度耦合。
                    listOf(0f, 0.5f).forEach { phase ->
                        val t = ((ripple + phase) % 1f)
                        drawCircle(
                            color = primary.copy(alpha = 0.22f * (1f - t)),
                            radius = radius * (0.62f + 0.42f * t),
                            center = center,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                    }
                    // 主色圆：前 35% 用轻微过冲弹入，之后保持。
                    val circleScale = if (p < 0.35f) {
                        val t = p / 0.35f
                        0.72f + 0.34f * t - 0.06f * (1f - t) * t * 4f
                    } else 1f
                    drawCircle(
                        color = primary,
                        radius = radius * 0.56f * circleScale,
                        center = center,
                    )
                    // 白色对勾：两段线依次生长，端点圆角，避免看起来像折线。
                    if (p > 0.32f) {
                        val a = Offset(center.x - radius * 0.24f, center.y + radius * 0.01f)
                        val b = Offset(center.x - radius * 0.06f, center.y + radius * 0.19f)
                        val c = Offset(center.x + radius * 0.27f, center.y - radius * 0.18f)
                        val first = ((p - 0.32f) / 0.30f).coerceIn(0f, 1f)
                        val second = ((p - 0.62f) / 0.38f).coerceIn(0f, 1f)
                        val stroke = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
                        if (first > 0f) {
                            drawLine(
                                color = Color.White,
                                start = a,
                                end = Offset(
                                    a.x + (b.x - a.x) * first,
                                    a.y + (b.y - a.y) * first,
                                ),
                                strokeWidth = stroke.width,
                                cap = stroke.cap,
                            )
                        }
                        if (second > 0f) {
                            drawLine(
                                color = Color.White,
                                start = b,
                                end = Offset(
                                    b.x + (c.x - b.x) * second,
                                    b.y + (c.y - b.y) * second,
                                ),
                                strokeWidth = stroke.width,
                                cap = stroke.cap,
                            )
                        }
                    }
                }
                PrivacyText(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                )
                if (subtitle.isNotBlank()) {
                    PrivacyText(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = subInk,
                    )
                }
                if (actionLabel.isNotBlank()) {
                    androidx.compose.material3.Button(onClick = onAction) {
                        PrivacyText(actionLabel)
                    }
                }
            }
        }
    }
}
