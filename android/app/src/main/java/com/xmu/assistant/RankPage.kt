package com.xmu.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun rankDate(time: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(time))

/**
 * 专业排名页：合并为一张主卡，结果在上、时间范围在下，中间用虚线分隔。
 *
 * 点「含/不含校选」芯片即选中并触发原「确认范围」的读取/申请逻辑；
 * 原确认键位置改为「下载证明文件」，只导出已取到的结果，不会提交新申请。
 * 首次进入且从未获取过时自动检查并获取；若有上次未完成的申请，进入时自动续查。
 */
@Composable
internal fun RankPage(state: RankSectionState, onBack: () -> Unit) {
    var abandonDialog by remember { mutableStateOf(false) }
    var acquireDialog by remember { mutableStateOf(false) }
    val result = state.displayedResult
    val pending = state.cache.pending
    // 首次进入：未获取过证明文件时自动检查并获取（fetch 内部会拉范围，
    // 多范围时停在「请先选择范围」，单范围则直接完成）；已获取过只预展开范围。
    // 中途退出留下的未完成申请（pending 已落盘）在上次查询未结束前同样自动续查，
    // 冷启动后接着等结果，不重复提交。
    LaunchedEffect(Unit) {
        if (state.cache.pending != null || state.cache.result == null) state.fetch(auto = true)
        else state.loadRanges()
    }
    val scrollState = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    val pullState = rememberTwoStagePullRefresh(
        refreshing = state.loading,
        canPull = { scrollState.value <= 0 },
        onRefresh = { state.fetch() },
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .twoStagePull(pullState)
            .verticalScroll(scrollState)
            .padding(bottom = PageBottomPadding),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        TwoStagePullIndicator(pullState)
        PreviewCard {
            RankResultSection(state, result)
            RankDashedDivider()
            RankScopeSection(
                state = state,
                pending = pending,
                result = result,
                onAbandon = { abandonDialog = true },
                onAcquire = { acquireDialog = true },
            )
        }
    }
    if (abandonDialog) AppDialog(
        onDismissRequest = { abandonDialog = false },
        title = { PrivacyText("结束等待") },
        text = { PrivacyText("这不会撤销教务端的申请。申请若已受理，结果会在下次查询时读到；重复提交不会加快。") },
        confirmButton = { TextButton(onClick = { abandonDialog = false; state.abandonPending() }) { PrivacyText("结束等待") } },
        dismissButton = { TextButton(onClick = { abandonDialog = false }) { PrivacyText("继续等待") } },
    )
    if (acquireDialog) AppDialog(
        onDismissRequest = { acquireDialog = false },
        title = { PrivacyText("重新向教务申请文件") },
        text = { PrivacyText("将向教务提交一次新的证明申请，并读取返回的结果。\n教务按批次刷新成绩数据，申请本身不会把截止日前移；若同一批次已有结果，可能不会生成新文件，此时仍显示原来的名次。") },
        confirmButton = {
            TextButton(onClick = { acquireDialog = false; state.fetch(force = true) }) { PrivacyText("提交申请") }
        },
        dismissButton = { TextButton(onClick = { acquireDialog = false }) { PrivacyText("取消") } },
    )
}

/**
 * 结果区：名次 + 人数为一行，第二行是「学年 / 含否校选」两个标签。
 * 这两个标签只认服务端结构化字段，缺字段就不显示，不根据范围名猜。
 */
@Composable
private fun RankResultSection(state: RankSectionState, result: RankResult?) {
    PreviewSectionHeader("排名结果")
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrivacyText(
            result?.position?.toString() ?: "—",
            fontSize = 44.sp,
            fontWeight = FontWeight.Bold,
            color = themePrimary(),
        )
        PrivacyText(
            result?.participants?.let { "/ $it 人" } ?: "尚无排名结果",
            modifier = Modifier.padding(bottom = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (result == null) {
        PrivacyText(
            "提交申请并读到结果后，这里显示专业名次、统计人数与所属区间。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        val term = rankTermOf(result)
        val elective = rankElectiveOf(result)
        if (term.isNotEmpty() || elective.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (term.isNotEmpty()) PreviewBadge(term)
                if (elective.isNotEmpty()) PreviewBadge(elective)
            }
        }
        PrivacyText(
            if (result.calculatedAt.isNotBlank()) "成绩数据截至 ${result.calculatedAt}"
            else "申请于 ${rankDate(result.requestedAt)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.stale) {
            PrivacyText(
                "成绩已变化，以下为上次排名。教务刷新成绩数据后，可在下方「重新向教务申请文件」重新申请。",
                color = themeWarning(),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** 结果与时间范围之间的虚线分隔：原两张独立卡的边界，合并后仍保留分段感。 */
@Composable
private fun RankDashedDivider() {
    val color = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .height(1.dp),
    ) {
        drawLine(
            color = color,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()), 0f),
        )
    }
}

/**
 * 时间范围区：选范围即触发读取/申请；原确认键位置改为「下载证明文件」。
 * 下载只导出已取得的结果，不会提交申请；强制重新申请仍走「重新向教务申请文件」。
 */
@Composable
private fun RankScopeSection(
    state: RankSectionState,
    pending: RankPending?,
    result: RankResult?,
    onAbandon: () -> Unit,
    onAcquire: () -> Unit,
) {
    PreviewSectionHeader("时间范围")
    if (pending == null && state.ranges.isNotEmpty()) RankRangePicker(state)
    if (state.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    if (pending != null && !state.loading) {
        PrivacyText(
            "本次申请：${rankRangeLabel(pending.range)}\n提交于 ${rankDate(pending.requestedAt)}；继续查询只读取结果，不会新增申请。",
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = onAbandon) { PrivacyText("结束本次等待") }
    }
    // 「所选范围已有……」等中性说明放在下载键上方，用户先看原因再决定是否下载。
    if (state.notice.isNotBlank()) {
        PrivacyText(
            state.notice,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Button(
        onClick = {
            if (result != null) state.exportPdf(result.recordId) else state.fetch()
        },
        enabled = !state.loading && (
            result != null || pending != null || state.ranges.size <= 1 || state.selectedRange.isNotBlank()
            ),
        shape = ButtonDefaults.shape,
        // 沿用原「含/不含校选」芯片的填充色与字色：浅蓝底 + 主色字。
        colors = ButtonDefaults.buttonColors(
            containerColor = themePrimarySoft(),
            contentColor = themePrimary(),
        ),
        // 视觉高度 43dp（48 的 90%），触摸区仍由系统最小交互尺寸补回 48dp。
        modifier = Modifier.fillMaxWidth().heightIn(min = 43.dp),
    ) {
        PrivacyText(
            if (state.loading) state.stage.ifBlank { "正在处理" } else "下载证明文件",
        )
    }
    if (state.error.isNotBlank()) {
        PrivacyText(
            state.error,
            color = themeWarning(),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (result != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            // 全页唯一的提交入口：其余动作都只读，不会再偷偷提一笔申请。
            TextButton(
                onClick = onAcquire,
                enabled = !state.loading,
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) { PrivacyText("重新向教务申请文件") }
        }
    }
}

/**
 * 范围选择：服务端给的是「学年 × 含否校选」矩阵，按学年分一行、含/不含校选用两枚芯片，
 * 8 个单选按钮压成 3 行，范围名再长也不会把行撑换行。
 * 不标学期数：教务发的是整学年区间，标出来反而被当成「已累计 N 个学期」。
 * 点芯片即选中并直接执行原「确认范围」的读取/申请；选中态取原确认键的主色填充，
 * 未选中态文字用反背景色，与浅色胶囊底形成明确对比。
 */
@Composable
private fun RankRangePicker(state: RankSectionState) {
    // 只按学年分组。同一学年若出现多组区间（历史数据），同校选的两枚芯片合并成一枚，
    // 宁可少一个选项也不把「N 学期」这种会被误读的口径放回界面上。
    val groups = state.ranges.groupBy { rankTermLabel(it.term) }
    // 选中态只换底色与字重，形状恒为药丸：选中变直角方框会与同组圆角芯片明显不搭。
    val chipShape = RoundedCornerShape(999.dp)
    groups.forEach { (term, options) ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrivacyText(
                term.ifEmpty { options.first().name },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            options.distinctBy { it.withElectives }.forEach { range ->
                val selected = state.selectedRange == range.id
                // 用 Surface(onClick) 而非 Modifier.clickable：后者的 ripple 按矩形绘制，
                // 不被圆角 shape 裁剪，选中时会露出方框。v158fix 真机验证过的做法。
                Surface(
                    shape = chipShape,
                    color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .5f),
                    enabled = !state.loading,
                    onClick = {
                        state.selectRange(range.id)
                        state.fetch()
                    },
                ) {
                    PrivacyText(
                        rankElectiveLabel(range.withElectives).ifEmpty { "选择" },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.inverseSurface,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
