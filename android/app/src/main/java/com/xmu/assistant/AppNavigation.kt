package com.xmu.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 页面标识。
 *
 * [id] 是跨进程契约值：深链 extra「open_page」、res/xml/shortcuts.xml、
 * 桌面小组件与通知的 PendingIntent 全都按这个字符串匹配。改一个字就是功能静默失效，
 * 所以保留中文原值，只把「比较」从裸字符串换成枚举——编译器从此能查出拼错的名字。
 *
 * 显示名不放这里：页面标题来自 [AppDestination.label]，未登记页面回退到 id
 * （原行为如此，签到页标题就是「签到情况」而不是底栏的「签到」）。
 */
enum class Page(val id: String) {
    HOME("首页"),
    HOMEWORK("作业"),
    CAMPUS_MAP("校园地图"),
    WEBSITES("网站"),
    SCHEDULE("课表"),
    ROLLCALL("签到情况"),
    // 「历史签到」与「前往签到（Page.ROLLCALL 弹窗）」分开：本页只列最近签到记录。
    ROLLCALL_HISTORY("历史签到"),
    QR_SCAN("扫码签到"),
    MORE("更多"),
    ACCOUNT("账号"),
    COURSEWARE("课程课件"),
    EXAMS("考试安排"),
    SCORES("成绩"),
    NOTIFICATION("通知"),
    SETTINGS("策略"),
    REFRESH_STATUS("刷新情况"),
    // 「关于」独立成页（v282）：存储位置 / 清除数据 / 版本 / 自动更新 / 环境检查 / 帮助卡都在这。
    ABOUT("关于"),
    COURSE_LOCATION("课程坐标"),
    // 使用指南四个板块的下级页：从教程首页的四张卡片进入，返回固定回教程。
    TUTORIAL_CHECK("教程-环境检查"),
    TUTORIAL_STEPS("教程-使用准备"),
    TUTORIAL_FEATURES("教程-功能说明"),
    TUTORIAL_FAQ("教程-常见问题"),
    RANKING("专业排名"),
    AUTO_ANSWER("自动签到策略"),
    EXAM_REMINDER_TIME("考试提醒时间"),
    CURRENT_WEEK("当前周次"),
    ADD_PLACE("添加地点"),
    ON_SITE_CAPTURE("现场采点"),
    ;

    companion object {
        /** 外部入口（深链 / 快捷方式 / 组件）字符串 → 页面。未知值返回 null，由调用方兜底回首页。 */
        fun fromId(id: String): Page? = entries.firstOrNull { it.id == id }
    }
}

internal data class AppDestination(
    val page: Page,
    val label: String,
    val icon: Int,
    val description: String = "",
    /** 非空时表示该入口尚未开放：卡片展示状态字样，且不响应点击。 */
    val statusLabel: String = "",
)

internal val primaryDestinations = listOf(
    AppDestination(Page.HOME, "首页", R.drawable.ic_nav_home),
    AppDestination(Page.HOMEWORK, "作业", R.drawable.ic_document_draft),
    AppDestination(Page.SCHEDULE, "课表", R.drawable.ic_nav_calendar),
    AppDestination(Page.MORE, "我的", R.drawable.ic_nav_settings),
)

internal val moreDestinations = listOf(
    AppDestination(Page.COURSEWARE, "课程课件", R.drawable.ic_nav_folder, "批量下载课件"),
    AppDestination(Page.EXAMS, "考试安排", R.drawable.ic_nav_calendar, "考试时间与考场"),
    AppDestination(Page.SCORES, "成绩", R.drawable.ic_nav_scores, "查询成绩与绩点 · 模拟成绩 · 排名证明"),
    AppDestination(Page.NOTIFICATION, "通知", R.drawable.ic_nav_bell, "通知渠道 · 微信推送 · 邮箱"),
    AppDestination(Page.SETTINGS, "设置", R.drawable.ic_nav_settings, "签到策略 · 考试提醒 · 周次设置"),
    // 课程坐标是「设置」下的三级界面，不在更多页的分组中展示。
    AppDestination(Page.COURSE_LOCATION, "课程坐标", R.drawable.ic_nav_location, "维护雷达签到的课程地点"),
    // 使用指南入口已移到「我的」页（刷新情况与关于之间）的底部弹窗，更多页不再重复放一份。
)

/**
 * 未挂在更多页分组上的二级页显示名。
 *
 * 页面 id 是深链/快捷方式与组件 PendingIntent 的契约值，不能跟着文案改名；
 * 显示名单独放这里，避免改 id 造成入口静默失效。
 */
private val nestedPageTitles = mapOf(
    Page.WEBSITES to "常用网站",
    Page.RANKING to "专业排名",
    Page.ACCOUNT to "账号",
    Page.REFRESH_STATUS to "刷新情况",
    Page.ABOUT to "关于",
    // 使用指南的四个下级页：页头用板块名，与教程首页卡片一致。
    Page.TUTORIAL_CHECK to "权限检查",
    Page.TUTORIAL_STEPS to "使用准备",
    Page.TUTORIAL_FEATURES to "功能说明",
    Page.TUTORIAL_FAQ to "常见问题",
    // 页头写「签到」：这一页现在是签到总页（正在签到 + 三种手动提交 + 记录），
    // 不只是看情况。Page.id 仍是深链契约「签到情况」，不能跟着改。
    Page.ROLLCALL to "签到",
    Page.ROLLCALL_HISTORY to "历史签到",
)

/** 页面大标题：更多页里的入口名与 BrandHeader 保持一致。未登记的页面回退到 id。 */
internal fun pageTitle(page: Page): String =
    // 一级页标题必须与底栏一致：「我的」的 Page.id 仍是深链原值「更多」，
    // 直接回退到 id 会让页头写成「更多」。所以先查底栏 label。
    primaryDestinations.firstOrNull { it.page == page }?.label
        ?: nestedPageTitles[page]
        ?: moreDestinations.firstOrNull { it.page == page }?.label
        ?: page.id

internal fun primaryPage(page: Page): Page =
    when {
        // 签到页从首页「前往签到 / 扫码签到 / 历史签到」进入，底栏仍停在首页。
        page == Page.ROLLCALL || page == Page.ROLLCALL_HISTORY || page == Page.QR_SCAN -> Page.HOME
        // 其余页面：属于底栏四项的原样返回；不属于的（网站 / 课程课件 / 考试 / 成绩 / 通知 /
        // 设置 / 账号 / 关于 / 使用指南…）也返回自身 —— 底栏找不到对应项，保持无选中态。
        // 这里不能兜底成 MORE：那会让所有二级页都把「我的」点亮（v282 修）。
        else -> page
    }

internal fun parentPage(page: Page): Page =
    when (page) {
        // 成绩已从底栏移入「更多」，但专业排名仍然是从成绩页进的，
        // 返回必须回成绩。
        Page.RANKING -> Page.SCORES
        Page.ADD_PLACE, Page.ON_SITE_CAPTURE -> Page.COURSE_LOCATION
        // 课程坐标默认从「设置」进入，返回时回到设置。
        // 首页「自动签到」卡片也能直接进课程坐标，真实返回目标改由 nestedReturnPage 记录，
        // 这里只作为默认值（未见过来源时的兜底）。
        Page.COURSE_LOCATION -> Page.SETTINGS
        // 账号从「我的」进入，返回固定回「我的」。
        Page.ACCOUNT -> Page.MORE
        // 原「使用指南」首页已删：四个板块页各回真实来源。
        // 权限检查的返回由 tutorialCheckReturnPage 覆盖（关于进入/登录引导都回关于），这里是兜底。
        Page.TUTORIAL_CHECK, Page.TUTORIAL_FAQ -> Page.ABOUT
        Page.TUTORIAL_STEPS, Page.TUTORIAL_FEATURES -> Page.MORE
        // 刷新情况从「我的 → 数据」进入，返回固定回「我的」。
        Page.REFRESH_STATUS -> Page.MORE
        // 「关于」从「我的」进入，返回固定回「我的」。
        Page.ABOUT -> Page.MORE
        // 「自动签到策略」是设置页的下一级界面，默认返回设置。
        // 首页卡片也能直接进自动签到策略，同上由 nestedReturnPage 覆盖。
        Page.AUTO_ANSWER, Page.EXAM_REMINDER_TIME, Page.CURRENT_WEEK -> Page.SETTINGS
        else -> if (moreDestinations.any { it.page == page }) Page.MORE else Page.HOME
    }

/**
 * 「设置」下面的下一级界面（自动签到策略 / 考试提醒时间 / 当前周次 / 课程坐标）。
 *
 *这些页有两个入口 —— 设置页里逐级点进来，或首页「自动签到」卡片直接进入。
 * 返回目标因此不能写死，必须按「进入时的来源页」决定（MainActivity.nestedReturnPage）。
 */
internal val nestedSettingPages = setOf(Page.AUTO_ANSWER, Page.EXAM_REMINDER_TIME, Page.CURRENT_WEEK, Page.COURSE_LOCATION)

/** [nestedSettingPages] 里页面自己的下一级界面：从这些页面返回上级时不更新来源页。 */
internal val nestedSettingChildPages = setOf(Page.ADD_PLACE, Page.ON_SITE_CAPTURE)

/** 返回目标由「进入时的来源页」决定、且底栏「更多」键应显示返回态的页面集合。 */
internal fun isBackTargetPage(page: Page): Boolean = page in toolPages || page in nestedSettingPages


/** 工具页（更多页入口们）：返回目标由「进入时的来源页」决定（首页进→回首页，更多进→回更多）。
 *v14：课程坐标排除在外，它作为设置页的三级界面，返回固定回「设置」。 */
internal val toolPages = moreDestinations.map { it.page }.toSet() - setOf(Page.COURSE_LOCATION)

/** Keep each page's small UI state while its composition is absent; discard it on account changes. */
@Composable
internal fun PageStateHost(page: Page, owner: String, content: @Composable () -> Unit) {
    key(owner) {
        val holder = rememberSaveableStateHolder()
        holder.SaveableStateProvider(page.id, content)
    }
}

@Composable
internal fun AppBackNavigation(page: Page, backTarget: Page, onSelected: (Page) -> Unit) {
    // 返回目标自指时不交给 onSelected —— 那会写成「page = 自己」的无效重组，
    // 系统返回键被消费掉却哪也去不了，表现为「卡在使用指南退不出去」。
    // 兜底回一级页：工具页回「我的」，其余回首页。
    BackHandler(enabled = page != Page.HOME) {
        val target = if (backTarget == page) {
            if (page in toolPages || page in nestedSettingPages) Page.MORE else Page.HOME
        } else backTarget
        onSelected(target)
    }
}

/** 底栏按压高亮的蓝灰：比主色冷、比中性灰有颜色，与选中蓝区分开。 */
private val NAV_PRESS_COLOR = Color(0xFF6B87A6)

/**
 * 椭圆底板 / 左侧圆钮的白色不透明度（v307 由 91% 上调到 98%）。
 * 底板压在屏宽渐变板之上，两层叠加后按钮区近乎实白；
 * 内容从按钮之间与渐变板上方透过，不会把正文直接当按钮背景。
 */
private const val NAV_PLATE_ALPHA = 0.98f

/** 底栏细描边：80% 透明的浅雾蓝，替代过深的主题深蓝实色。 */
private val NAV_HAIRLINE = Color(0xFF9CBEE8).copy(alpha = 0.2f)

@Composable
internal fun AppNavigationBar(
    selected: Page,
    /**
     * 底栏高亮的分区。二级页没有自己的底栏位，按「从哪进来就高亮哪个」取进入时的一级页；
     * 一级页本身由调用方直接传 page，默认值与 [selected] 相同即可。
     */
    highlight: Page = selected,
    notificationSettings: NotificationSettings,
    downloadingCount: Int,
    onSelected: (Page) -> Unit,
    /** 未提交且未逾期的作业数：>0 时在「作业」上显示数字角标，0 不显示。 */
    homeworkDueCount: Int = 0,
    /** 左侧圆形钮 → -1 屏（网站）。为空则不显示该钮。 */
    onOpenWebSites: (() -> Unit)? = null,
) {
    // 只按分区高亮，不再回退到 selected：二级页的 selected 不在四项里，
    // 旧逻辑会算出 -1，整个底栏没有任何选中态。
    // -1 屏（网站）不属于这四个分区：它在底栏左端有自己的圆钮，
    // 进站后必须把四个键全部置为未选中，否则会沿用「从首页点进去」的分区、把首页点亮。
    val onWebSites = selected == Page.WEBSITES
    val activePage = primaryPage(highlight)
    val activeIndex = if (onWebSites) -1 else primaryDestinations.indexOfFirst { it.page == activePage }
    Box(Modifier.fillMaxWidth()) {
        // 屏宽渐隐板：渐变起点上探 26dp，用与顶部 TopFadeScrim 同构的非线性长尾
        // 从透明平滑抬升到 0.82，去掉旧版 32% 处就冲到 0.62 的生硬过渡；
        // 只改绘制不改布局，不加投影，避开八边形老坑。
        BottomFadeScrim(Modifier.matchParentSize(), extendAbove = 26.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                // 上 6 下 20：栏顶只比按键高一点，同时把整条栏抬离屏幕底边。
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // -1 屏入口放在胶囊左侧：位置本身说明它在首页之前。
                if (onOpenWebSites != null) {
                    NavRoundButton(
                        icon = R.drawable.ic_globe,
                        description = "打开常用网站",
                        // -1 屏在底栏没有独立键位，站内时用这颗圆钮自己承担「选中」。
                        selected = selected == Page.WEBSITES,
                        onClick = onOpenWebSites,
                    )
                    Spacer(Modifier.width(10.dp))
                }
                // 椭圆白底板：这是底栏的本体，必须留着——去掉它四个键就像飘在页面文字上。
                // 底色 98% 不透明度，压在屏宽渐变板上；描边负责把它从内容上「托起来」。
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(60.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = NAV_PLATE_ALPHA),
                    shape = RoundedCornerShape(30.dp),
                    // 浅雾蓝细边框：80% 透明，不再用深色实描边压住内容。
                    border = BorderStroke(1.dp, NAV_HAIRLINE),
                    // 底板同样不带投影：半透明 + 投影会透出八边形色块（与左侧圆钮同一个坑）。
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp,
                ) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val slot = maxWidth / primaryDestinations.size
                        // 选中高亮是一个正圆（含图标和文字），不再是横条胶囊。
                        // 圆比按键槽略小，四周留一点，看起来才像「浮在栏上」而不是撑满。
                        val circleSize = 50.dp
                        val circleOffset by animateDpAsState(
                            targetValue = if (activeIndex >= 0) {
                                slot * activeIndex + (slot - circleSize) / 2
                            } else {
                                0.dp
                            },
                            animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                            label = "navCircle",
                        )
                        if (activeIndex >= 0) {
                            Box(
                                Modifier
                                    .offset(x = circleOffset, y = 5.dp)
                                    .size(circleSize)
                                    .background(themePrimarySoft(), CircleShape),
                            )
                        }
                        Row(Modifier.fillMaxSize()) {
                            primaryDestinations.forEach { destination ->
                                val isSelected = !onWebSites && activePage == destination.page
                                val tint = if (isSelected) themePrimaryDeep()
                                else MaterialTheme.colorScheme.onSurfaceVariant
                                // 按压高亮自己做：默认 ripple 是灰色方角，切换瞬间很「硬」。
                                // 换成蓝灰径向渐变圆（中心 30% → 边缘全透明），随按压淡入淡出，
                                // 视觉上就是一块半透明、边缘糊开的蓝灰。
                                val interaction = remember { MutableInteractionSource() }
                                val pressed by interaction.collectIsPressedAsState()
                                val pressAlpha by animateFloatAsState(
                                    targetValue = if (pressed) 1f else 0f,
                                    animationSpec = tween(durationMillis = 180),
                                    label = "navPress",
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clickable(
                                            interactionSource = interaction,
                                            indication = null,
                                        ) { onSelected(destination.page) }
                                        .semantics {
                                            if (destination.page == Page.MORE) {
                                                stateDescription = when {
                                                    downloadingCount > 0 -> "$downloadingCount 个文件下载中"
                                                    notificationSettingsMissing(notificationSettings) -> "有通知渠道待配置"
                                                    else -> "账号、设置与关于"
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (pressAlpha > 0.01f) {
                                        Box(
                                            Modifier
                                                .size(52.dp)
                                                .alpha(pressAlpha)
                                                .background(
                                                    Brush.radialGradient(
                                                        listOf(
                                                            NAV_PRESS_COLOR.copy(alpha = 0.30f),
                                                            Color.Transparent,
                                                        ),
                                                    ),
                                                    CircleShape,
                                                ),
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        BadgedBox(badge = {
                                            when {
                                                destination.page == Page.MORE && downloadingCount > 0 -> Badge {
                                                    PrivacyText(if (downloadingCount > 99) "99+" else "$downloadingCount")
                                                }

                                                destination.page == Page.MORE && notificationSettingsMissing(notificationSettings) -> Badge {
                                                    PrivacyText("!")
                                                }

                                                // 作业角标：只数「未提交且未逾期」，0 不显示，免得长期挂个 0 当噪音。
                                                destination.page == Page.HOMEWORK && homeworkDueCount > 0 -> Badge {
                                                    PrivacyText(if (homeworkDueCount > 99) "99+" else "$homeworkDueCount")
                                                }
                                            }
                                        }) {
                                            Icon(
                                                painterResource(destination.icon),
                                                contentDescription = null,
                                                tint = tint,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        PrivacyText(
                                            destination.label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = tint,
                                            fontSize = 11.sp,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            // 底栏是导航坐标，「课表」的「课」保持原样，其余换词规则照旧。
                                            skipRules = setOf("课"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NavRoundButton(icon: Int, description: String, selected: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.size(60.dp),
        // 站内（-1 屏）时这颗钮就是「当前分区」：图标与描边换主色，但**底色不换成实色**。
        // 它有一半身子露在底板外、直接压在网页上，实色填充会立刻显形（网页是白底，
        // 一块不透明的浅蓝圆就是最扎眼的东西）。选中态因此只用半透明浅蓝叠色 + 主色描边。
        color = if (selected) {
            themePrimarySoft().copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = NAV_PLATE_ALPHA)
        },
        shape = CircleShape,
        // 与椭圆底板同款浅雾蓝细边；选中态靠底色与图标区分，描边不再加深。
        border = BorderStroke(1.dp, NAV_HAIRLINE),
        // 投影一律去掉：半透明填充 + 投影在这台设备的 GPU 上会把投影栅格化成一块八边形
        // 色块透出圆外（v98 教程悬浮键踩过一次，v288 圆钮再踩一次）。托起感由描边承担。
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(icon),
                contentDescription = description,
                tint = if (selected) themePrimaryDeep() else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(25.dp),
            )
        }
    }
}
