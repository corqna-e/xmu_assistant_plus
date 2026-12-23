package com.xmu.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「我的」页。分栏：
 * 账号 / 通知 / 签到设置 / 外观+隐私模式+桌面小组件 / 刷新情况+关于。
 *
 * v282 起把「存储位置、清除自定义数据、检查更新、权限诊断、帮助」全部移进独立的「关于」页，
 * 这里只留入口。卡片内边距由 16dp 收到 11dp（顶底空白 -33%），单行卡文字因此真正居中。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfilePage(
    loggedIn: Boolean,
    /** 账号卡明细：登录后显示学号，未登录显示引导语。 */
    accountDetail: String,
    /** 账号卡主标题（学号；未登录给「未登录」）。 */
    accountName: String = "",
    /** 我的页账号卡第二行：学期短名。 */
    accountTermLabel: String = "",
    /** 账号卡周次行，与课表页同一口径。 */
    accountWeekLabel: String = "",
    /** 账号卡「详情」：进账号二级页。 */
    onOpenAccountDetail: () -> Unit = {},
    /** 我的页「切换账号」在本页弹窗直接切换，不进二级页。 */
    savedAccounts: List<Pair<String, String>> = emptyList(),
    onSwitchAccountDirect: (String, String) -> Unit = { _, _ -> },
    /** 隐私模式替换规则的读写宿主（规则弹窗直接用）。 */
    settings: AssistantSettings,
    themeMode: String,
    onThemeModeChanged: (String) -> Unit,
    privacyMode: Boolean,
    onPrivacyModeChanged: (Boolean) -> Unit,
    refreshGroups: List<RefreshStatusGroup>,
    onAddWidget: () -> Unit,
    onAddWeekWidget: () -> Unit,
    onSelected: (Page) -> Unit,
    onOpenTutorialSteps: () -> Unit = {},
    onOpenTutorialFeatures: () -> Unit = {},
) {
    // 弹窗与展开态一律用 remember（不用 rememberSaveable）：PageStateHost 按 page.id
    // 缓存整页状态，从「我的」进下级页再返回时，保存态会让确认弹窗凭空复现，
    // 与系统返回键叠加成「闪一下弹窗又弹回」。离开页面即销毁是这里想要的语义。
    // 主题颜色默认展开：三档就一行，藏起来只会让人多点一次。
    var appearanceExpanded by remember { mutableStateOf(true) }
    // 小组件默认折叠，与主题颜色一样点标题行展开。
    var widgetExpanded by remember { mutableStateOf(false) }
    var refreshDialog by remember { mutableStateOf(false) }
    var tutorialSheetOpen by remember { mutableStateOf(false) }
    var privacyDialog by remember { mutableStateOf(false) }
    var switchDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        // 栏 1：账号卡。登录态显示完整学号 + 学期 + 周次，右侧竖排「切换账号 / 详情」；
        // 未登录态只显示「尚未登录」+「登录」，不再露出上次账号和切换入口。
        AccountGradientCard(
            name = if (loggedIn) accountName.ifBlank { accountDetail } else "尚未登录",
            subtitle = if (loggedIn) accountTermLabel else "",
            weekLabel = if (loggedIn) accountWeekLabel else "",
            onClick = onOpenAccountDetail,
            actions = if (loggedIn) {
                listOf(
                    AccountCardAction("切换账号") { switchDialog = true },
                    AccountCardAction("详情", onOpenAccountDetail),
                )
            } else {
                listOf(AccountCardAction("登录", onOpenAccountDetail))
            },
            showConnection = false,
        )

        // 栏 2：通知
        PreviewCard(spacing = 0.dp, contentPaddingValues = PaddingValues(horizontal = 11.dp, vertical = 8.42.dp)) {
            SimpleRow(icon = R.drawable.ic_nav_bell, title = "通知", onClick = { onSelected(Page.NOTIFICATION) })
        }

        // 栏 3：签到设置
        PreviewCard(spacing = 0.dp, contentPaddingValues = PaddingValues(horizontal = 11.dp, vertical = 8.42.dp)) {
            SimpleRow(icon = R.drawable.ic_gear, title = "签到设置", onClick = { onSelected(Page.SETTINGS) })
        }

        // 栏 4：外观 + 隐私模式 + 桌面小组件
        PreviewCard(spacing = 0.dp, contentPaddingValues = PaddingValues(horizontal = 11.dp, vertical = 8.42.dp)) {
            // 只有标题行可点：原来整块（连三档选项）都包在同一个 onClick 里，
            // 点「深色」会顺带把区块收起，看起来像「点了没反应、还多出一块空白」。
            SimpleRow(
                icon = R.drawable.ic_sun,
                title = "主题颜色",
                trailing = {
                    // 展开箭头用矢量图标（20dp）+ 旋转，不再用「▴/▾」字符：
                    // 字符三角形的实际着墨只有字号的六成，18sp 看上去仍是很小一个点。
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_down),
                        contentDescription = if (appearanceExpanded) "收起" else "展开",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(if (appearanceExpanded) 180f else 0f),
                    )
                },
                onClick = { appearanceExpanded = !appearanceExpanded },
            )
            if (appearanceExpanded) {
                ProfileThemeOptions(themeMode, onThemeModeChanged)
            }
            ProfileDivider()
            // 隐私模式：「设置」紧跟在标题后面（原来挂在行尾、和开关挤在一起，两个动作看起来像一件事），
            // 行尾只留滑动开关。点「设置」进替换词与遮蔽范围弹窗。
            PrivacyModeRow(
                enabled = privacyMode,
                onToggle = onPrivacyModeChanged,
                onOpenRules = { privacyDialog = true },
            )
            ProfileDivider()
            SimpleRow(
                icon = R.drawable.ic_nav_grid,
                title = "小组件",
                trailing = {
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_down),
                        contentDescription = if (widgetExpanded) "收起" else "展开",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(if (widgetExpanded) 180f else 0f),
                    )
                },
                onClick = { widgetExpanded = !widgetExpanded },
            )
            if (widgetExpanded) {
                ProfileWidgetOptions(
                    onAddDaily = onAddWidget,
                    onAddWeek = onAddWeekWidget,
                )
            }
        }

        // 栏 5：刷新情况 → 使用指南 → 关于
        PreviewCard(spacing = 0.dp, contentPaddingValues = PaddingValues(horizontal = 11.dp, vertical = 8.42.dp)) {
            SimpleRow(icon = R.drawable.ic_refresh, title = "刷新情况", onClick = { refreshDialog = true })
            ProfileDivider()
            SimpleRow(icon = R.drawable.ic_book_bookmark, title = "使用指南", onClick = { tutorialSheetOpen = true })
            ProfileDivider()
            SimpleRow(icon = R.drawable.ic_info_circle, title = "关于", onClick = { onSelected(Page.ABOUT) })
        }
    }

    // 我的页切换账号：原地弹窗，不进账号二级页。
    if (switchDialog && loggedIn) {
        AccountSwitchDialog(
            accounts = savedAccounts,
            currentUsername = accountName,
            onDismiss = { switchDialog = false },
            onSelect = onSwitchAccountDirect,
        )
    }

    // ── 隐私模式替换规则弹窗（点隐私模式那一行进入，开关本身只负责开关） ──────
    if (privacyDialog) {
        PrivacyRulesDialog(settings = settings, onDismiss = { privacyDialog = false })
    }

    // ── 刷新情况弹窗：就地刷新，不再跳页 ──────────────────────────────────
    if (refreshDialog) {
        AppDialog(
            onDismissRequest = { refreshDialog = false },
            title = { PrivacyText("刷新情况", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RefreshStatusList(groups = refreshGroups, card = false, showRefreshAll = false)
                }
            },
            // 「全部刷新」贴左、「关闭」贴右；两者都是普通 TextButton，同字号。
            dismissButton = { RefreshAllButton(groups = refreshGroups) },
            confirmButton = {
                TextButton(onClick = { refreshDialog = false }) { PrivacyText("关闭") }
            },
        )
    }

    // 使用指南：底部弹窗，两项各一行细边框，左侧竖线、无标题。
    if (tutorialSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { tutorialSheetOpen = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TutorialLinkRow(
                    title = "使用准备",
                    subtitle = "登录、环境检查、通知渠道与签到提醒的四个步骤",
                    onClick = { tutorialSheetOpen = false; onOpenTutorialSteps() },
                )
                TutorialLinkRow(
                    title = "功能说明",
                    subtitle = "课表、签到、坐标、成绩、课件、考试、小组件与隐私",
                    onClick = { tutorialSheetOpen = false; onOpenTutorialFeatures() },
                )
            }
        }
    }
}

/** 使用指南弹窗内的一行：细边框、左侧竖线，无图标盒、无卡片外观。 */
@Composable
private fun TutorialLinkRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = Color.Transparent,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(width = 3.dp, height = 28.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(themePrimary()),
            )
            Spacer(Modifier.size(width = 12.dp, height = 1.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                PrivacyText(title, fontWeight = FontWeight.Bold)
                PrivacyText(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PrivacyText(
                "›",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 单行卡片行：只显示图标 + 标题（无副标题），右侧可放徽标或箭头。
 *
 * [onClick] 必须是最后一个参数：尾随 lambda 只会绑定到最后一个参数。此前它排在
 * [trailing] 之前，调用处写 `SimpleRow(...) { onSelected(...) }` 时 lambda 被当成
 * [trailing]（可组合内容），于是**每次渲染「我的」页都会立刻执行一次导航**——
 * 「关于」那行把页面推进使用指南，返回后又渲染又推进，表现为「使用指南退不出去」。
 * 保持 onClick 在末位，尾随 lambda 就永远只会是点击回调。
 */
@Composable
private fun SimpleRow(
    icon: Int,
    title: String,
    trailing: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        PrivacyText("›", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    },
    onClick: (() -> Unit)? = null,
) {
    PreviewListRow(icon = icon, title = title, subtitle = "", onClick = onClick, trailing = trailing)
}

/**
 * 账号卡：蓝渐变底、96dp 高，姓名 / 学期 / 周次三段纵向排。
 *
 * 首页复用同一张卡（姓名 + 学号 + 周次，整卡可点进「我的」）；
 * 我的页右下角换成蓝色「切换账号」，独立可点，直接展开账号列表。
 * 渐变用 primary 叠在 surface 上合成，深色主题下不会变成透明亮块。
 */
/** 账号卡右侧的一个动作；竖排、同色、点击不触发整卡。 */
internal data class AccountCardAction(val label: String, val onClick: () -> Unit)

@Composable
internal fun AccountGradientCard(
    name: String,
    subtitle: String,
    weekLabel: String,
    /** 整卡点击；传 null 时卡片主体无反应（首页卡片只保留右侧动作键）。 */
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    actions: List<AccountCardAction> = emptyList(),
    showConnection: Boolean = false,
) {
    val surface = MaterialTheme.colorScheme.surface
    val primary = themePrimary()
    val gradient = Brush.linearGradient(
        listOf(
            primary.copy(alpha = 0.12f).compositeOver(surface),
            primary.copy(alpha = 0.18f).compositeOver(surface),
        ),
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(gradient)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 96.dp)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PrivacyText(
                    name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    PrivacyText(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (weekLabel.isNotBlank()) {
                    PrivacyText(
                        weekLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = themePrimary(),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (actions.isNotEmpty()) {
                // 两键竖排间距：用户实测 5dp 仍偏挤，放宽到 15dp。
                Column(verticalArrangement = Arrangement.spacedBy(15.dp)) {
                    actions.forEach { action ->
                        PrivacyText(
                            action.label,
                            color = themePrimary(),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clickable(onClick = action.onClick),
                        )
                    }
                }
            } else if (showConnection) {
                PreviewBadge("未登录", PreviewBadgeTone.AMBER)
            }
        }
    }
}

/**
 * 隐私模式行：图标 + 「隐私模式」+ 紧跟其后的蓝色「设置」，行尾只留开关。
 *
 * 「设置」必须紧贴标题而不是挂在行尾：它和开关挨在一起时，两个动作看起来是一件事，
 * 点开关想关掉隐私模式，却可能点到旁边的文字。
 */
@Composable
private fun PrivacyModeRow(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpenRules: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PreviewIconBox(if (enabled) R.drawable.ic_eye_closed else R.drawable.ic_eye)
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrivacyText("隐私模式", fontWeight = FontWeight.Bold, maxLines = 1)
            PrivacyText(
                "设置",
                color = themePrimary(),
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onOpenRules)
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(checkedTrackColor = themePrimary()),
        )
    }
}

/** 外观三档横排（选中主色浅底），与通知页里的分段控件同款。 */@Composable
private fun ProfileThemeOptions(themeMode: String, onThemeModeChanged: (String) -> Unit) {
    val options = listOf(
        THEME_MODE_SYSTEM to "跟随系统",
        THEME_MODE_LIGHT to "浅色",
        THEME_MODE_DARK to "深色",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 上 2 下 8：选项紧贴标题行，不再在标题下面空出一整行的高度。
            .padding(top = 2.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            Surface(
                onClick = { onThemeModeChanged(value) },
                color = if (themeMode == value) themePrimarySoft()
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .6f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                PrivacyText(
                    label,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                    color = if (themeMode == value) themePrimary() else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/** 两个小组件入口横排，各占一半宽度，形态与主题颜色三档一致。 */
@Composable
private fun ProfileWidgetOptions(
    onAddDaily: () -> Unit,
    onAddWeek: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf("今日日程" to onAddDaily, "周课表" to onAddWeek).forEach { (label, action) ->
            Surface(
                onClick = action,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .6f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                PrivacyText(
                    label,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                    color = themePrimary(),
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** 卡内行间细线：与原版更多页一致，末行不画。 */
@Composable
private fun ProfileDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}
