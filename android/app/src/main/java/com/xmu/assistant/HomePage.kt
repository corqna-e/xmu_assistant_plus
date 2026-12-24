package com.xmu.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentEnforcement
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun HomePage(
    username: String,
    password: String,
    loggedIn: Boolean,
    monitorRunning: Boolean,
    accountTransitionInProgress: Boolean,
    monitorTransitionInProgress: Boolean,
    monitorStatus: String,
    monitorLastCheck: String,
    monitorFailureCount: Int,
    monitorLastError: String,
    rollcallSettings: RollcallSettings,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onStartMonitor: () -> Unit,
    onStopMonitor: () -> Unit,
    onAutoChanged: (Boolean) -> Unit,
    onNavigate: (String) -> Unit,
    savedAccounts: List<Pair<String, String>> = emptyList(),
    rememberAccounts: Boolean = true,
    onRememberAccountsChanged: (Boolean) -> Unit = {},
    onSwitchAccount: (String, String) -> Unit = { _, _ -> },
    currentRollcalls: List<RollcallEvent> = emptyList(),
    rollcallLoading: Boolean = false,
    rollcallError: String = "",
    rollcallUpdatedAtMillis: Long = 0L,
    onRetryRollcall: () -> Unit = {},
    onRetryMonitor: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    /** 首页顶端账号卡（同我的页蓝渐变）：登录态显示完整学号 + 周次，空态显示去登录。 */
    accountName: String = "",
    accountId: String = "",
    accountWeekLabel: String = "",
    /** 右侧「详情 / 去登录」：进「我的」并直接打开账号二级页。 */
    onOpenAccountDetail: () -> Unit = {},
    /** 自定义日程（单次 / 每周重复）；新建与删除都在首页这张卡的弹窗里完成。 */
    customAgendas: List<CustomAgenda> = emptyList(),
    onSaveAgenda: (CustomAgenda) -> Unit = {},
    onDeleteAgenda: (String) -> Unit = {},
    /** 首页工具区「教评助手」半宽按钮：跳网站页并自动进入评课页。 */
    onOpenEvalAssistant: () -> Unit = {},
) {
    // v2 布局：首页只承担「签到操作 + 工具」。
    // 账号卡、登录表单、使用指南、课件/考试快捷卡全部移出（账号进「我的」，其余进工具网格）。
    var dismissedErrors by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    // 弹窗开关用普通 remember：首页被 PageStateHost 缓存，rememberSaveable 会让
    // 「离开再回来」时弹窗凭空复现（与「使用指南退不出去」同一类坑）。
    var agendaSheetOpen by remember { mutableStateOf(false) }
    // 签到测试开关：打开后出现「测试签到」，签它必定成功并播放成功动画。
    var signInTestEnabled by remember { mutableStateOf(false) }
    var testSignInSuccess by remember { mutableStateOf(false) }
    fun dismissError(text: String) {
        dismissedErrors = ArrayList(dismissedErrors).apply { add(text) }
    }
    val monitorErrorVisible = monitorFailureCount > 0 &&
        monitorLastError.ifBlank { "最近检查失败，请检查网络与后台设置。" } !in dismissedErrors
    val rollcallErrorVisible = rollcallError.isNotBlank() && rollcallError !in dismissedErrors
    val autoEnabled = rollcallSettings.autoAnswerRadar
    // v213：自动刷新全部下线，首页「当前签到」不再自己更新，行尾给一个手动刷新，
    // 避免这一行长期停在登录那一刻的数据上。
    val rollcallRefresh: @Composable () -> Unit = {
        PrivacyText(
            if (rollcallLoading) "刷新中" else "刷新",
            style = MaterialTheme.typography.bodySmall,
            color = themePrimary(),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(enabled = !rollcallLoading) { onRetryRollcall() },
        )
    }

    val activeRollcall = currentRollcalls.firstOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        // 顶端账号卡：与「我的」页同一套蓝渐变。登录态右侧「详情」，空态右侧「去登录」，
        // 两者都进「我的」并直接打开账号二级页。灰字学号行不做（卡内标题已是学号）。
        // 卡片主体点击无反应：进「我的」只走右侧「详情 / 去登录」，避免误触整卡跳转。
        AccountGradientCard(
            name = if (loggedIn) accountId.ifBlank { accountName } else "尚未登录",
            subtitle = "",
            weekLabel = if (loggedIn) accountWeekLabel else "",
            onClick = null,
            actions = listOf(
                AccountCardAction(if (loggedIn) "详情" else "去登录", onOpenAccountDetail),
            ),
            showConnection = false,
        )
        if (loggedIn) {
            // v216：监控卡 + 自动签到卡合并为一张「签到卡」（草案 2.2 定稿形态）。
            // 自上而下：自动签到开关 → 正在签到科目卡（常驻）→ 前往签到／签到策略。
            // 签到提醒开关已移到「设置 → 签到设置」，与自动签到不再有显示依赖。
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = AppCardShape,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = AppCardElevation,
                tonalElevation = 0.dp,
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        // 自动签到不再依赖签到提醒开关而显示，始终常驻。
                        HomeSwitchRow(
                            title = "自动签到（雷达）",
                            subtitle = homeAutoAnswerSummary(rollcallSettings),
                            checked = autoEnabled,
                            enabled = !accountTransitionInProgress,
                            onCheckedChange = onAutoChanged,
                        )
                        // 签到测试开关：打开后出现测试签到，签到必定正确，用来走通成功动画链路。
                        HomeSwitchRow(
                            title = "签到测试开关",
                            subtitle = "打开后出现测试签到",
                            checked = signInTestEnabled,
                            enabled = true,
                            onCheckedChange = {
                                signInTestEnabled = it
                                if (!it) testSignInSuccess = false
                            },
                        )
                        if (signInTestEnabled) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = AppInnerShape,
                                color = themePrimarySoft(),
                                tonalElevation = 0.dp,
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PrivacyText(
                                        "测试签到",
                                        modifier = Modifier.weight(1f),
                                        fontWeight = FontWeight.Bold,
                                        color = themePrimary(),
                                    )
                                    Button(onClick = { testSignInSuccess = true }) {
                                        PrivacyText("签到")
                                    }
                                }
                            }
                        }
                        if (monitorErrorVisible) {
                            val text = monitorLastError.ifBlank { "最近检查失败，请检查网络与后台设置。" }
                            RefreshStateBanner(
                                loading = false,
                                errorMessage = text,
                                hasData = false,
                                onRetry = onRetryMonitor,
                                retryLabel = "重新检测",
                                onDismiss = { dismissError(text) },
                            )
                        }
                        // 正在签到科目卡常驻：无进行中签到时显示空态，位置固定在自动签到与两个按钮之间。
                        CurrentRollcallCard(
                            courseTitle = activeRollcall?.courseTitle,
                            type = activeRollcall?.type.orEmpty(),
                            moreCount = (currentRollcalls.size - 1).coerceAtLeast(0),
                            signedCount = activeRollcall?.progress?.takeIf { it.total > 0 }?.present,
                            totalCount = activeRollcall?.progress?.takeIf { it.total > 0 }?.total,
                            onClick = { onNavigate("签到情况") },
                        )
                        if (rollcallErrorVisible) {
                            RefreshStateBanner(
                                loading = false,
                                errorMessage = rollcallError,
                                hasData = currentRollcalls.isNotEmpty(),
                                onRetry = onRetryRollcall,
                                onDismiss = { dismissError(rollcallError) },
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        ) {
                            Button(
                                onClick = { onNavigate("签到情况") },
                                modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                            ) { PrivacyText("前往签到") }
                            OutlinedButton(
                                onClick = { onNavigate("扫码签到") },
                                modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                            ) { PrivacyText("扫码签到") }
                        }
                        PrivacyText(
                            "调整签到策略 ›",
                            style = MaterialTheme.typography.bodySmall,
                            color = themePrimary(),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigate("自动签到策略") }
                                .padding(top = 8.dp, bottom = 2.dp),
                        )
                    }
                }
            }
        } else {
            PreviewCard {
                PreviewListRow(
                    icon = R.drawable.ic_nav_check,
                    title = "尚未登录",
                    subtitle = "登录后查看课表、成绩与签到",
                    trailing = {},
                )
            }
        }

        // 工具区四卡（草案 2.2 定稿）：历史签到 / 课件 / 考试 / 成绩。
        // 校园地图不进工具区：底部单独一条，签到位置内仍保留原入口。
        PreviewSectionHeader("工具")
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            HomeToolCard("历史签到", "签到记录与手动补签", R.drawable.ic_nav_check, Modifier.weight(1f)) {
                onNavigate("历史签到")
            }
            HomeToolCard("课程课件", "批量下载与管理", R.drawable.ic_nav_folder, Modifier.weight(1f)) {
                onNavigate("课程课件")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            HomeToolCard("考试安排", "时间与考场", R.drawable.ic_nav_calendar, Modifier.weight(1f)) {
                onNavigate("考试安排")
            }
            HomeToolCard("成绩", "成绩与绩点", R.drawable.ic_nav_scores, Modifier.weight(1f)) {
                onNavigate("成绩")
            }
        }
        // 日程：单次 / 每周重复的自定义事项。新建后并入课表「日程」视图（四类条目之一）。
        PreviewCard(onClick = { agendaSheetOpen = true }) {
            PreviewListRow(
                icon = R.drawable.ic_nav_bookmark,
                title = "日程",
                subtitle = if (customAgendas.isEmpty()) {
                    "新建单次或每周重复的日程"
                } else {
                    "已添加 ${customAgendas.size} 条，可新建或删除"
                },
                trailing = {
                    PrivacyText(
                        "＋",
                        style = MaterialTheme.typography.titleLarge,
                        color = themePrimary(),
                        fontWeight = FontWeight.Bold,
                    )
                },
            )
        }
        // 校园地图与教评助手并排放在日程下：两卡各占半宽。
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            HomeToolCard("校园地图", "三校区楼宇分布与定位", R.drawable.ic_nav_location, Modifier.weight(1f)) {
                onNavigate("校园地图")
            }
            HomeToolCard("教评助手", "评教页自动批量评教", R.drawable.ic_nav_code, Modifier.weight(1f)) {
                onOpenEvalAssistant()
            }
        }
        // 校历：教学周进度 + 学期安排 + 月历网格（xmu-hub 校历表），主页常驻模块。
        AcademicCalendarCard()
        // 未登录时贴底一条登录提醒：左侧提示，右侧「登录」。
        // v2 首版先跟在内容末尾，正式版改为覆盖在页面底部（不与底栏重叠）。
        if (!loggedIn) {
            PreviewCard(onClick = onOpenProfile) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        PrivacyText("未登录", fontWeight = FontWeight.Bold)
                        PrivacyText(
                            "登录后查看课表、成绩与签到",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    PrivacyText("登录", color = themePrimary(), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    if (agendaSheetOpen) {
        CustomAgendaSheet(
            agendas = customAgendas,
            onSave = onSaveAgenda,
            onDelete = onDeleteAgenda,
            onDismiss = { agendaSheetOpen = false },
        )
    }

    // 三种模式共用的成功动画：首页测试签到必定正确，直接走同一组件。
    RollcallSuccessAnimation(
        visible = testSignInSuccess,
        subtitle = "数字 / 雷达 / 协助签到共用",
        autoFinish = true,
        onFinished = {
            testSignInSuccess = false
            signInTestEnabled = false
        },
    )
}

@Composable
private fun HomeToolCard(
    title: String,
    subtitle: String,
    icon: Int,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = AppCardShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = AppCardElevation,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PreviewIconBox(icon, Modifier.size(32.dp))
            PrivacyText(title, fontWeight = FontWeight.Bold)
            PrivacyText(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 当前签到卡：只在有进行中的签到时出现。
 * 布局照用户草图——上部一块强调色区域放课程名与签到类型，下部一条通栏「当前」。
 */
@Composable
private fun CurrentRollcallCard(
    courseTitle: String?,
    type: String,
    moreCount: Int,
    signedCount: Int?,
    totalCount: Int?,
    onClick: () -> Unit,
) {
    val hasActive = !courseTitle.isNullOrBlank()
    // 账号卡淡蓝色无渐变：取主题 primaryContainer（浅色 #E3EDFA，与账号卡同系），
    // 整张卡铺满首页卡片宽度，不再内缩 10dp。
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = AppCardShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        shadowElevation = AppCardElevation,
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            PrivacyText(
                if (hasActive) type else "当前签到",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrivacyText(
                    if (hasActive) courseTitle.orEmpty() else "暂无进行中的签到",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                // 正在签到时显示 nn/nn（已签/应签）。
                if (hasActive && signedCount != null && totalCount != null) {
                    PrivacyText(
                        "$signedCount/$totalCount",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (hasActive && moreCount > 0) {
                PrivacyText(
                    "另有 $moreCount 项进行中",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                )
            }
        }
    }
}

/** 卡内开关行：整行可点，右侧 Switch 只做展示（草案「提醒做在签到卡内一个小开关」）。 */
@Composable
private fun HomeSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, enabled = enabled, onValueChange = onCheckedChange)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            PrivacyText(title, fontWeight = FontWeight.Bold)
            PrivacyText(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

internal fun autoAnswerTypeSummary(settings: RollcallSettings): String =
    if (settings.autoAnswerRadar) "仅雷达" else "仅提醒"


internal fun waitBeforeAnswerSummary(settings: RollcallSettings): String = when (settings.waitBeforeAnswerMode) {
    WAIT_BEFORE_ANSWER_COUNT -> "达到 ${settings.waitBeforeAnswerCount} 人"
    WAIT_BEFORE_ANSWER_PERCENT -> "达到 ${settings.waitBeforeAnswerPercent}%"
    else -> "不等待人数条件"
}

internal fun homeAutoAnswerSummary(settings: RollcallSettings): String =
    "${autoAnswerTypeSummary(settings)} · ${waitBeforeAnswerSummary(settings)}"

/**
 * 账号卡右侧的紧凑胶囊按钮（v42）：两键同一套配色、竖排右对齐。
 *
 * v39 用 Surface(onClick) 做胶囊，但 clickable 会套上 48dp 最小触摸尺寸
 * （minimumInteractiveComponentSize），两枚竖排合计约 98dp，把整张账号卡锁死在
 * 约 114dp —— 减 padding、缩字号都无效。这里显式关掉该下限，胶囊回到内容高度
 * （约 17dp），外观、ripple、点击语义、enabled 态全部保留。
 * v42 定版：关掉 48dp 后曾把按钮压到「几乎贴在一起」，用户反馈太挤，
 * 故把按钮垂直内边距回调到 4dp、两键间距 5dp、卡片上下留白 10dp —— 仍远低于 v41 的 114dp。
 *账号卡改用与「使用准备与教程」卡同构的 PreviewListRow 后，两键竖排加起来比左侧两行文字高，
 * 反而把卡片顶高，教程卡不动，两张卡就不齐。按钮垂直内边距 4→2dp 后两键总高降到低于左侧两行文字，
 * 卡片高度重新由文字决定，与教程卡对齐。
 * 注意：这里的间距一律用 dp 表达，不按截图量像素反推 —— 换设备、换桌面网格、改系统字体大小都会失配。
 * 实测依据一：v38 的 TextButton 同样是 48dp，改回 TextButton 并不能降低高度。
 * 实测依据二：material3 1.3.0 中 LocalMinimumInteractiveComponentEnforcement（Boolean）
 * 已弃用且不再被 MinimumInteractiveModifierNode 读取，真正生效的是
 * LocalMinimumInteractiveComponentSize（Dp）；两个一起提供，兼容新旧读取路径。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactPillButton(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    CompositionLocalProvider(
        LocalMinimumInteractiveComponentEnforcement provides false,
        LocalMinimumInteractiveComponentSize provides 0.dp,
    ) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.widthIn(min = 68.dp),
            color = themePrimarySoft(),
            shape = RoundedCornerShape(999.dp),
        ) {
            PrivacyText(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) themePrimary() else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

internal fun toggleAllAutoAnswer(settings: RollcallSettings, enabled: Boolean): RollcallSettings =
    settings.copy(autoAnswerRadar = enabled)

@Composable
private fun HomeShortcut(title: String, subtitle: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = AppCardShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = AppCardElevation,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PreviewIconBox(if (title == "课程课件") R.drawable.ic_nav_folder else R.drawable.ic_nav_calendar, Modifier.size(34.dp))
            PrivacyText(title, fontWeight = FontWeight.Bold)
            PrivacyText(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
