package com.xmu.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 一级页二段式下拉刷新状态。
 *
 * - 一段（未过二段阈值）：只跟手拉出指示条，显示「下拉刷新」，松手回弹不刷新；
 * - 二段（拉过阈值，指示条变蓝）：显示「松手刷新」，松手才真正触发 [onRefresh]。
 *
 * 只监听顶部向下的拖动（由 [NestedScrollConnection] 在滚动列表到顶后收到剩余位移），
 * 不拦截任何点击与正常滚动；指针抬起由外层 pointerInput 在 Initial 阶段旁路监听。
 */
internal class TwoStagePullState internal constructor(
    private val scope: CoroutineScope,
    private val density: Density,
) {
    var offset by mutableFloatStateOf(0f)
        private set
    var armed by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set

    @Volatile internal var parentRefreshing: Boolean = false
    internal var canPull: () -> Boolean = { true }
    internal var onRefresh: () -> Unit = {}

    /** 二段阈值：拉到这里松手才触发刷新。 */
    private val threshold2Px: Float get() = with(density) { 128.dp.toPx() }
    private val maxPullPx: Float get() = threshold2Px * 1.25f

    private var animJob: Job? = null
    /** 只有手指按住拖动期间才接受嵌套滚动的下拉位移；松手回弹期间一律不接。 */
    private var dragging = false

    internal fun onGestureStart() {
        dragging = true
        animJob?.cancel()
    }

    internal fun onGestureEnd() {
        dragging = false
    }

    internal val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.Drag || !dragging) return Offset.Zero
            // 已经拉出指示条时，先向上收指示条，收完才把剩余位移交还给列表滚动。
            if (available.y < 0f && offset > 0f) {
                val next = (offset + available.y).coerceAtLeast(0f)
                val consumed = next - offset
                animJob?.cancel()
                offset = next
                armed = offset >= threshold2Px
                return Offset(0f, consumed)
            }
            // 顶部向下拖：在子滚动容器之前吃掉位移，避免被 Android 拉伸 overscroll 抢走。
            if (available.y > 0f && !refreshing && canPull()) {
                animJob?.cancel()
                // 阻尼：手指位移打约五五折，避免指示条一拉就顶到底。
                offset = (offset + available.y * 0.55f).coerceAtMost(maxPullPx)
                armed = offset >= threshold2Px
                return Offset(0f, available.y)
            }
            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            // 兜底：某些版本把顶部剩余位移留到 post 阶段再给父级。
            if (source != NestedScrollSource.Drag || !dragging) return Offset.Zero
            if (refreshing || available.y <= 0f) return Offset.Zero
            if (!canPull()) return Offset.Zero
            animJob?.cancel()
            offset = (offset + available.y * 0.55f).coerceAtMost(maxPullPx)
            armed = offset >= threshold2Px
            return Offset(0f, available.y)
        }
    }

    internal fun onRelease() {
        dragging = false
        if (refreshing) {
            // 刷新中若指示条还有残留偏移（例如上一轮动画被打断），这里补一次收回。
            if (offset > 0f) animateTo(0f, 200) else { offset = 0f; armed = false }
            return
        }
        if (armed) {
            refreshing = true
            armed = false
            onRefresh()
            // 松手立即回弹收起指示条（文案不写「松手回弹」）；刷新仍在后台继续，
            // refreshing 期间不接受再次下拉，等真实加载结束再放开。
            animateTo(0f, 200)
            scope.launch {
                // 等真实刷新状态起来（最多 450ms），再等它结束（最多 15s）。
                var waited = 0L
                while (!parentRefreshing && waited < 450L) {
                    delay(40L)
                    waited += 40L
                }
                waited = 0L
                while (parentRefreshing && waited < 15_000L) {
                    delay(80L)
                    waited += 80L
                }
                delay(150L)
                refreshing = false
            }
        } else if (offset > 0f) {
            animateTo(0f, 220)
        }
    }

    private fun animateTo(target: Float, durationMillis: Int) {
        animJob?.cancel()
        animJob = scope.launch {
            val start = offset
            val startNanos = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val t = ((now - startNanos) / 1_000_000f / durationMillis).coerceIn(0f, 1f)
                val eased = 1f - (1f - t) * (1f - t)
                offset = start + (target - start) * eased
                armed = offset >= threshold2Px
                if (t >= 1f) break
            }
            offset = target
            armed = false
        }
    }
}

@Composable
internal fun rememberTwoStagePullRefresh(
    refreshing: Boolean,
    canPull: () -> Boolean,
    onRefresh: () -> Unit,
): TwoStagePullState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val state = remember(density) { TwoStagePullState(scope, density) }
    val currentCanPull by rememberUpdatedState(canPull)
    val currentOnRefresh by rememberUpdatedState(onRefresh)
    SideEffect {
        state.canPull = { currentCanPull() }
        state.onRefresh = { currentOnRefresh() }
        state.parentRefreshing = refreshing
    }
    return state
}

/** 挂在滚动容器（需与 verticalScroll 同一 Modifier 链且在它之前）上。 */
internal fun Modifier.twoStagePull(state: TwoStagePullState): Modifier = this
    .nestedScroll(state.connection)
    .pointerInput(state) {
        awaitEachGesture {
            // Initial 阶段旁路观察：不消费事件，不影响点击与列表滚动，只在抬手时结算。
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            state.onGestureStart()
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.none { it.pressed }) break
            }
            state.onGestureEnd()
            state.onRelease()
        }
    }

/**
 * 下拉指示条：作为滚动内容的第一个子项占位，拉出多少就向下让出多少高度，
 * 内容随之下移；松手回弹时高度收回。不用悬浮层，避免挡住顶栏或卡片内容。
 */
@Composable
internal fun TwoStagePullIndicator(state: TwoStagePullState, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val visualPx = state.offset * 0.55f
    val height = with(density) { visualPx.coerceAtLeast(0f).toDp() }
    if (height <= 0.dp && !state.refreshing) return
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height.coerceAtMost(88.dp)),
        contentAlignment = Alignment.Center,
    ) {
        // 高度太小时先不画胶囊，避免半截字被裁切。
        if (height >= 30.dp) {
            val active = state.refreshing || state.armed
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (active) themePrimary() else MaterialTheme.colorScheme.surface,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                border = if (active) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = if (active) 0.dp else 2.dp,
            ) {
                PrivacyText(
                    when {
                        state.refreshing -> "正在刷新…"
                        state.armed -> "松手刷新"
                        else -> "下拉刷新"
                    },
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}
