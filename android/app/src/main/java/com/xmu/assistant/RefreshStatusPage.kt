package com.xmu.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 刷新情况的一行。
 *
 * 同一批一起取的数据合并成一行（课表+课程+课件、签到+历史签到）：
 * 它们本来就是同一次请求里的产物，拆开显示会出现「课表已更新、考试未记录」这种假不一致。
 * 考试走教务域独立接口，不与课表同批，因此单独一行（v285 纠正）。
 *
 * [onRefresh] 为 null 表示该组没有独立刷新入口（例如课程列表随课表刷新一起更新），
 * 此时右侧不显示刷新键，也不能点。
 */
internal data class RefreshStatusGroup(
    val icon: Int,
    val title: String,
    /** 最近一次成功刷新时间（跨启动保留），用于列表说明行。 */
    val updatedAtMillis: Long,
    /** 本次启动内是否刷新过：>0 即右侧徽章「已更新」，否则「未更新」。 */
    val sessionUpdatedAtMillis: Long = 0L,
    val error: String,
    /** 本组最近一次抓取失败但刻意不显示错误文案（如教务登录在途）时也必须显示「失败」，不能被误判成「已更新」。 */
    val failed: Boolean = false,
    val onRefresh: (() -> Unit)? = null,
    /** 是否正在刷新：true 时刷新键换成「…」并禁用重复点击。 */
    val refreshing: Boolean = false,
)

/**
 * 刷新情况列表（弹窗与独立页共用）。
 *
 * v282 起不再「点条目跳页」：每一行就地刷新。自动刷新仍是关的，
 * 这里只是把「去哪点刷新」从「进入对应页面再点」缩成一次点击。
 */
@Composable
internal fun RefreshStatusList(
    groups: List<RefreshStatusGroup>,
    modifier: Modifier = Modifier,
    card: Boolean = true,
    /** 弹窗里由调用方把「全部刷新」和「关闭」摆在同一行，这里就不再画一份。 */
    showRefreshAll: Boolean = true,
) {
    val body: @Composable () -> Unit = {
        groups.forEachIndexed { index, item ->
            if (index > 0) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
            val badge: String
            val tone: PreviewBadgeTone
            when {
                item.refreshing -> {
                    badge = "更新中"
                    tone = PreviewBadgeTone.GRAY
                }
                item.error.isNotBlank() || item.failed -> {
                    badge = "失败"
                    tone = PreviewBadgeTone.RED
                }
                item.sessionUpdatedAtMillis > 0L -> {
                    badge = "已更新"
                    tone = PreviewBadgeTone.GREEN
                }
                else -> {
                    badge = "未更新"
                    tone = PreviewBadgeTone.AMBER
                }
            }
            PreviewListRow(
                icon = item.icon,
                title = item.title,
                subtitle = when {
                    item.error.isNotBlank() -> item.error
                    item.updatedAtMillis > 0L -> "更新于 ${refreshStatusTime(item.updatedAtMillis)}"
                    else -> "本次启动尚未更新"
                },
                // 整行点击也触发刷新：小屏上不用精确点到右侧那枚小键。
                onClick = if (item.onRefresh != null && !item.refreshing) item.onRefresh else null,
                trailing = {
                    PreviewBadge(badge, tone)
                    if (item.onRefresh != null) {
                        RefreshKey(refreshing = item.refreshing, onClick = item.onRefresh)
                    }
                },
            )
        }
        // 左下角「全部刷新」：不遮断单行刷新，点后走二次确认。
        if (showRefreshAll) RefreshAllButton(groups, Modifier.fillMaxWidth().padding(top = 4.dp))
    }
    if (card) {
        PreviewCard(spacing = 0.dp, contentPadding = 4.dp, modifier = modifier) { body() }
    } else {
        Column(modifier.fillMaxWidth()) { body() }
    }
}

/** 「全部刷新」按钮 + 二次确认。弹窗里与「关闭」同排时由调用方摆放，这里只管按钮本体。 */
@Composable
internal fun RefreshAllButton(groups: List<RefreshStatusGroup>, modifier: Modifier = Modifier) {
    if (groups.none { it.onRefresh != null }) return
    var confirmRefreshAll by remember { mutableStateOf(false) }
    TextButton(onClick = { confirmRefreshAll = true }, modifier = modifier) {
        PrivacyText("全部刷新")
    }
    if (confirmRefreshAll) {
        AppDialog(
            onDismissRequest = { confirmRefreshAll = false },
            title = {
                PrivacyText(
                    "全部刷新",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                PrivacyText(
                    "频繁刷新可能触发风控，确认全部刷新？",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            // 统一口径：取消贴左、主操作贴右。
            dismissButton = {
                TextButton(onClick = { confirmRefreshAll = false }) { PrivacyText("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        groups.forEach { group ->
                            if (!group.refreshing) group.onRefresh?.invoke()
                        }
                        confirmRefreshAll = false
                    },
                ) { PrivacyText("确认刷新") }
            },
        )
    }
}

/** 行尾刷新键：常规是循环箭头，刷新中换成「…」并禁用。 */
@Composable
private fun RowScope.RefreshKey(refreshing: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = !refreshing,
        modifier = Modifier.size(34.dp),
    ) {
        if (refreshing) {
            PrivacyText("…", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Icon(
                painterResource(R.drawable.ic_refresh),
                contentDescription = "刷新",
                tint = themePrimary(),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * 「刷新情况」独立页（我的 → 关于之外的旧入口，保留深链兼容）。
 */
@Composable
internal fun RefreshStatusPage(
    groups: List<RefreshStatusGroup>,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PreviewSectionHeader("学习数据")
        RefreshStatusList(groups)
    }
}

internal fun refreshStatusTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(millis))
