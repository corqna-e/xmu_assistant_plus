package com.xmu.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 危险项专用的低饱和暗红：不刺眼，但和常规蓝色入口一眼分得开。 */
private val MUTED_RED = Color(0xFFB35454)
private val MUTED_RED_SOFT = Color(0xFFF6EAEA)

/**
 * 「关于」页（v282 新建）。
 *
 * 从「我的」进入，承接原先散在第 5 栏的存储位置 / 清除自定义数据 / 检查更新，
 * 并新增版本（附 GitHub 项目）、检查更新与权限检查入口。
 *
 * 分栏顺序：打开存储位置 → 清除自定义数据 → 版本 → 检查更新 → 权限检查 →
 * 常见问题 / 反馈。使用指南已移到「我的」页（刷新情况与关于之间）；
 * 自动更新开关在「检查更新」弹窗右上；诊断依赖本机日志文件，按用户口径不做。
 */
@Composable
internal fun AboutPage(
    versionName: String,
    versionCode: Int,
    onCheckUpdate: () -> Unit,
    onOpenStorage: () -> Unit,
    onClearLocalData: () -> Unit,
    onOpenGithub: () -> Unit,
    onOpenEnvironmentCheck: () -> Unit,
    onOpenFaq: () -> Unit,
    onFeedback: () -> Unit,
    /** 两个签到测试开关暂放在关于页底部：首页不再显示开关 UI，模拟签到逻辑不变。 */
    signInTestEnabled: Boolean = false,
    onSignInTestChanged: (Boolean) -> Unit = {},
    signInFailTestEnabled: Boolean = false,
    onSignInFailTestChanged: (Boolean) -> Unit = {},
) {
    // 清除是不可恢复操作，先二次确认（弹窗本体在各页都不保存状态，离开即销毁）。
    var confirmClear by remember { mutableStateOf(false) }
    // 外链先确认并告知会用浏览器打开；空串表示没有待确认的跳转。
    var confirmExternal by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        // 应用信息：大标题 + 一句话定位，下方挂版本 / 检查更新两个子项目。
        PreviewCard(
            contentPaddingValues = PaddingValues(start = 14.dp, end = 14.dp, top = 22.dp, bottom = 14.dp),
            spacing = 3.dp,
        ) {
            PrivacyText(
                "虾大助手Plus",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = themePrimary(),
                modifier = Modifier.padding(bottom = 8.dp),
            )
            PrivacyText(
                "厦门大学 · 签到与课程助手",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(top = 10.dp),
            )
            AboutSubRow(title = "版本 $versionName（$versionCode）", onClick = { confirmExternal = "github" })
            AboutSubRow(title = "检查更新", onClick = onCheckUpdate)
        }

        // 栏 2：存储位置 + 清除自定义数据
        PreviewCard(spacing = 0.dp, contentPadding = 11.dp) {
            AboutRow(
                icon = R.drawable.ic_download,
                title = "打开存储位置",
                subtitle = "课件与下载文件所在目录",
                onClick = onOpenStorage,
            )
            AboutDivider()
            AboutRow(
                icon = R.drawable.ic_trash_lid,
                title = "清除自定义数据",
                subtitle = "撤销调课、自定义考试、日程与课程坐标",
                iconTint = MUTED_RED,
                iconContainerColor = MUTED_RED_SOFT,
                titleColor = MUTED_RED,
                onClick = { confirmClear = true },
            )
        }

        // 栏 3：权限检查。不叠加诊断：本应用没有本机日志文件，做不出「最近日志/导出诊断日志」。
        PreviewCard(spacing = 0.dp, contentPadding = 11.dp) {
            AboutRow(
                icon = R.drawable.ic_check_circle,
                title = "权限检查",
                subtitle = "通知/电池/自启动/闹钟/目录/定位/相机",
                onClick = onOpenEnvironmentCheck,
            )
        }

        // 栏 4：常见问题 + 反馈。使用指南入口已搬到「我的」页。
        PreviewCard(spacing = 0.dp, contentPadding = 11.dp) {
            AboutRow(
                icon = R.drawable.ic_nav_help,
                title = "常见问题",
                subtitle = "签到、课表、作业的常见故障",
                onClick = onOpenFaq,
            )
            AboutDivider()
            AboutRow(
                icon = R.drawable.ic_upload,
                title = "反馈",
                subtitle = "在 GitHub Issues 里描述问题",
                onClick = { confirmExternal = "issues" },
            )
        }

        // 栏 5（暂放）：两个签到测试开关。首页不再显示，模拟签到与失败路径照旧。
        PreviewCard(spacing = 8.dp, contentPadding = 11.dp) {
            PrivacyText(
                "签到测试",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ToggleRow("签到测试开关", signInTestEnabled, onSignInTestChanged)
            if (signInTestEnabled) {
                ToggleRow("签到失败测试开关", signInFailTestEnabled, onSignInFailTestChanged)
            }
        }
    }

    if (confirmClear) {
        AppDialog(
            onDismissRequest = { confirmClear = false },
            title = {
                PrivacyText(
                    "清除自定义数据",
                    fontWeight = FontWeight.Bold,
                    color = MUTED_RED,
                )
            },
            text = {
                PrivacyText(
                    "将撤销本机保存的调课覆盖、跨周搬课、自定义考试、日程与课程坐标；课表与桌面小组件会按教务原始数据重算。此操作不可恢复，不影响登录、成绩与课件缓存。",
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; onClearLocalData() }) { PrivacyText("确认清除") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { PrivacyText("取消") } },
        )
    }

    if (confirmExternal.isNotBlank()) {
        val target = confirmExternal
        AppDialog(
            onDismissRequest = { confirmExternal = "" },
            title = { PrivacyText("打开网页") },
            text = {
                PrivacyText(
                    if (target == "github") "将使用浏览器打开 GitHub 项目页面，请确认继续。"
                    else "将使用浏览器打开 GitHub 问题反馈页面，请确认继续。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmExternal = ""
                    if (target == "github") onOpenGithub() else onFeedback()
                }) { PrivacyText("确认打开") }
            },
            dismissButton = { TextButton(onClick = { confirmExternal = "" }) { PrivacyText("取消") } },
        )
    }

}

/** 应用信息卡里的子项目：只有标题和右箭头，无图标、无说明。 */
@Composable
private fun AboutSubRow(
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PrivacyText(
            title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        PrivacyText(
            "›",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 关于页的一行：标题 + 可选副标题 + 右侧内容。
 *
 * [onClick] 必须留在参数表最后一位（尾随 lambda 只绑最后一个参数，v272 的教训）。
 */
@Composable
private fun AboutRow(
    icon: Int,
    title: String,
    subtitle: String = "",
    iconTint: androidx.compose.ui.graphics.Color = themePrimary(),
    iconContainerColor: androidx.compose.ui.graphics.Color = themePrimarySoft(),
    titleColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    trailing: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        PrivacyText("›", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    },
    onClick: (() -> Unit)? = null,
) {
    PreviewListRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        modifier = Modifier.fillMaxWidth(),
        iconTint = iconTint,
        iconContainerColor = iconContainerColor,
        titleColor = titleColor,
        onClick = onClick,
        trailing = trailing,
    )
}

@Composable
private fun AboutDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}
