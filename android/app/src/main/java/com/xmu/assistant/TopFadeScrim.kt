package com.xmu.assistant

import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 顶部渐隐的非线性洗白曲线：顶部 0.94 起，尾部拉长到 0。
 * 线性渐变会在中段形成「灰蒙一片」，五段非线性才能做到顶部洗净、下沿无硬轮廓。
 */
private val TOP_FADE_STOPS = arrayOf(
    0.00f to 0.94f, 0.18f to 0.62f, 0.42f to 0.28f,
    0.70f to 0.08f, 1.00f to 0.00f,
)

/**
 * 底栏上沿的反向渐隐：长尾从 0 抬升到 0.82，
 * 与顶部曲线同构，避免内容在胶囊边缘突然被压白。
 */
private val BOTTOM_FADE_STOPS = arrayOf(
    0.00f to 0.00f, 0.18f to 0.04f, 0.42f to 0.16f,
    0.70f to 0.48f, 1.00f to 0.82f,
)

/** 系统「移除动画 / 高对比文字」命中时压低遮罩浓度，避免盖住需要辨认的内容。 */
@Composable
private fun rememberScrimStrengthCap(): Float {
    val context = LocalContext.current
    return remember(context) {
        val resolver = context.contentResolver
        val noAnim = runCatching {
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0.01f
        }.getOrDefault(false)
        // AOSP 的 high_text_contrast_enabled 是隐藏常量，SDK 未公开，按系统键名读取。
        val highContrast = runCatching {
            Settings.Secure.getInt(resolver, "high_text_contrast_enabled", 0) == 1
        }.getOrDefault(false)
        if (noAnim || highContrast) 0.6f else 1f
    }
}

/**
 * 顶部洗白遮罩：固定高度的兄弟节点，纯 [Modifier.drawBehind] 绘制，不参与命中测试。
 * 用 [MaterialTheme.colorScheme.surface] 而非写死白色，深色模式不会出现一道白蒙。
 * 不截图、不模糊背后内容、不引入第三方依赖；一次 draw call 完成主效果。
 */
@Composable
fun TopFadeScrim(
    modifier: Modifier = Modifier,
    height: Dp = 88.dp,
    /** 由滚动进度驱动（0=静止无遮罩，1=完全渐隐）。 */
    strength: Float = 1f,
) {
    val surface = MaterialTheme.colorScheme.surface
    val cap = rememberScrimStrengthCap()
    val alpha = (strength.coerceIn(0f, 1f) * cap)
    val endY = with(LocalDensity.current) { height.toPx() }
    val brush = remember(surface, endY) {
        Brush.verticalGradient(
            colorStops = TOP_FADE_STOPS.map { (f, a) -> f to surface.copy(alpha = a) }.toTypedArray(),
            startY = 0f,
            endY = endY,
        )
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .drawBehind {
                if (alpha > 0.001f) drawRect(brush = brush, alpha = alpha)
            },
    )
}

/**
 * 底栏屏宽渐隐板：渐变起点上探到容器之外 [extendAbove]，拉长上沿长尾，
 * 只改绘制不改布局，内容仍可滚到底栏下方。
 */
@Composable
fun BottomFadeScrim(
    modifier: Modifier = Modifier,
    extendAbove: Dp = 26.dp,
) {
    val surface = MaterialTheme.colorScheme.surface
    val abovePx = with(LocalDensity.current) { extendAbove.toPx() }
    val stops = remember(surface) {
        BOTTOM_FADE_STOPS.map { (f, a) -> f to surface.copy(alpha = a) }.toTypedArray()
    }
    Box(
        modifier.drawBehind {
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = stops,
                    startY = -abovePx,
                    endY = size.height,
                ),
            )
        },
    )
}
