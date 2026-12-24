package com.xmu.assistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/**
 * 四段筛选：顺序即展示顺序（全部 → 进行中 → 已逾期 → 已提交）。
 *
 * 默认停「进行中」：进作业页最常见的动作是看待办，已提交只是回看（v285）。
 */
private enum class HomeworkFilter(val label: String) {
    ALL("全部"),
    OPEN("进行中"),
    OVERDUE("已逾期"),
    SUBMITTED("已提交");

    /**
     * 筛选口径只此一处：滑块、可见列表都走它。
     * `recentIds` 是刚提交、仍保留在「进行中」组 3 分钟的条目：
     * 分组上按进行中算（OPEN/ALL 命中、SUBMITTED 不命中），徽章另行显示已提交。
     */
    fun matches(item: HomeworkItem, recentIds: Set<String> = emptySet()): Boolean {
        val groupState = if (item.id in recentIds) HomeworkState.OPEN else item.state
        return when (this) {
            ALL -> true
            OPEN -> groupState == HomeworkState.OPEN
            OVERDUE -> groupState == HomeworkState.OVERDUE
            SUBMITTED -> groupState == HomeworkState.SUBMITTED
        }
    }
}

/** 默认落在「进行中」。 */
private const val DEFAULT_FILTER_INDEX = 1

/** 刚提交的作业保留在「进行中」组的时间：3 分钟（徽章立刻变已提交）。 */
private const val RECENT_SUBMITTED_KEEP_MILLIS = 3 * 60 * 1000L

/**
 * 作业页组头竖条专用色表：与课表六色一一对应，但逐色提高明度和纯度。
 * 只用于作业页，不改课表色板（课表色板还绑着小组件 drawable，动不得）。
 */
private val HOMEWORK_BAR_PALETTE = listOf(
    Color(0xFF8DBCE2), // 1 灰蓝 → 亮蓝
    Color(0xFF90D5B3), // 2 灰绿 → 亮绿
    Color(0xFFE8CF73), // 3 暗黄 → 亮黄
    Color(0xFFA598DD), // 4 灰紫 → 亮紫
    Color(0xFFD5D98C), // 5 暗黄绿 → 亮黄绿
    Color(0xFFDDA7CA), // 6 淡粉紫 → 亮粉紫
)

/** 沿用课表分配结果取同序号，再换成作业页专用高亮色。 */
private fun homeworkBarColor(courseName: String, colors: Map<String, Int>): Color {
    val index = colors[courseName] ?: scheduleCourseColorIndex(courseName)
    return HOMEWORK_BAR_PALETTE[index % HOMEWORK_BAR_PALETTE.size]
}

/**
 * 四段筛选滑块：浅底轨道 + 一块会平移的白色圆角块。
 *
 * 滑块不带计数：「已逾期 0」这种标签在四等分的槽里一定会被截断，
 * 每门课的分栏标题已经写了条目数，这里只负责「现在停在哪一段」。
 */
/** 作业页四段滑块沿用原封装：labels 固定为作业分组，视觉一字不变。 */
@Composable
private fun HomeworkFilterSlider(
    filterIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    GroupFilterSlider(
        labels = HomeworkFilter.entries.map { it.label },
        selectedIndex = filterIndex,
        onSelect = onSelect,
        modifier = modifier,
    )
}

/**
 * 分组滑块通用件：浅底轨道 + 一块会平移的白色圆角块。
 * 作业分组（全部/进行中/已逾期/已提交）与前往签到页（数字/雷达）共用这一套，
 * 只传不同 labels；字号/高度可由调用方放大一档。
 */
@Composable
internal fun GroupFilterSlider(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit = 12.sp,
    trackHeight: androidx.compose.ui.unit.Dp = 32.dp,
) {
    require(labels.isNotEmpty())
    val shape = RoundedCornerShape(999.dp)
    // 轨道底色加深：原来 surfaceVariant@55% 叠在白底上几乎看不见，滑块没有「槽」的感觉。
    // 描边用与填充同一个色号，等于把轨道边界补齐 1dp，视觉高度才和右侧「课件下载」轮廓键一致
    // （轮廓键自带 1dp 描边，没有描边的滑块会小一圈）。
    val trackColor = if (LocalXmuDarkTheme.current) Color(0xFF2E4059) else Color(0xFFD9E3F0)
    BoxWithConstraints(
        modifier = modifier
            .height(trackHeight)
            .border(1.dp, trackColor, shape)
            .background(trackColor, shape)
            .padding(2.dp),
    ) {
        val slot = maxWidth / labels.size
        val thumbOffset by animateDpAsState(
            targetValue = slot * selectedIndex,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
            label = "hwFilterThumb",
        )
        Box(
            Modifier
                .offset(x = thumbOffset)
                .width(slot)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.surface, shape),
        )
        Row(Modifier.fillMaxSize()) {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        // 切换组别时不要灰色选中动画：默认 ripple 是方角灰块，
                        // 选中态已经由白滑块平移 + 字重/主色表达，不需要它。
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    PrivacyText(
                        label,
                        fontSize = fontSize,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) themePrimaryDeep()
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 作业页。
 *
 * 数据层已实测接通（《作业接口0测试报告.md》）：进入页面拉一次，之后只在点「刷新」时拉，
 * 不做定时刷新——逐课查询本身就有 10 次请求，自动刷新会把风控风险叠起来。
 *
 * 视觉沿用本项目原版卡片语言（PreviewCard / PreviewSectionHeader / PreviewBadge），
 * 不引入新的描边卡或 token 层。
 */
@Composable
internal fun HomeworkPage(
    state: HomeworkSectionState,
    loggedIn: Boolean,
    onOpenProfile: () -> Unit,
    onOpenCourseware: () -> Unit = {},
    /** 测试条目不在这里展开答题：点击后切到网站页，打开畅课对应的测试基本信息页。 */
    onOpenExam: (courseId: String, examId: String) -> Unit = { _, _ -> },
    /** 从作业页点进测试再返回时递增：回到本页自动刷新一次，拿到最新提交状态与成绩。 */
    refreshSeq: Int = 0,
    /** 课表条目：用来给课程组头竖条取同一课程的色号（再换作业页专用高亮色）。 */
    scheduleEntries: List<XmuScheduleEntry> = emptyList(),
) {
    val courseColors = remember(scheduleEntries) {
        scheduleColorMapForEntries(scheduleEntries, SCHEDULE_COLOR_PALETTE.size)
    }
    // 用 remember 而不是 rememberSaveable：PageStateHost 会按 page.id 保存 saveable 状态，
    // 那样「切到已提交→离开→再进作业」还会停在已提交；这里要的是每次进页面都回进行中。
    var filterIndex by remember { mutableStateOf(DEFAULT_FILTER_INDEX) }
    val filter = HomeworkFilter.entries[filterIndex]
    var detailItem by remember { mutableStateOf<HomeworkItem?>(null) }
    // 刚提交的作业：id -> 过期时刻。期间留在「进行中」组但徽章按已提交显示；
    // 到时间 / 切到非「进行中」组 / 退出作业页（remember 随页面销毁）才迁到已提交组。
    var recentSubmitted by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500L)
            if (recentSubmitted.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val alive = recentSubmitted.filterValues { it > now }
                if (alive.size != recentSubmitted.size) recentSubmitted = alive
            }
        }
    }

    // 进页面拉一次；切走再切回不重复拉（attempted 记在 state 里，跨页面存活）。
    // 从测试跳出去再回来（refreshSeq 增加）时强制刷新一次，拿回提交状态与成绩。
    var handledRefreshSeq by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(loggedIn, refreshSeq) {
        if (!loggedIn) return@LaunchedEffect
        if (refreshSeq > handledRefreshSeq) {
            handledRefreshSeq = refreshSeq
            state.refresh()
        } else {
            state.ensureLoaded()
        }
    }

    val recentIds = remember(recentSubmitted) { recentSubmitted.keys.toSet() }
    val visible = remember(state.items, filter, recentIds) {
        state.items.filter { item -> filter.matches(item, recentIds) }
    }
    val groups = remember(visible, recentIds) { groupHomeworkByCourse(visible, recentIds) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        homeworkSummaryRow(state, loggedIn = loggedIn)

        // 四段筛选做成滑块（浅底轨道 + 会平移的白块），选中段一眼可见；
        // 行尾固定「课件下载」轮廓按钮：它是对整页的动作，放在筛选行末尾比藏在页底更好找。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HomeworkFilterSlider(
                filterIndex = filterIndex,
                onSelect = { index ->
                    // 打开其他非「进行中」组：立即结束刚提交条目的 3 分钟保留，迁到已提交组。
                    if (HomeworkFilter.entries[index] != HomeworkFilter.OPEN && recentSubmitted.isNotEmpty()) {
                        recentSubmitted = emptyMap()
                    }
                    filterIndex = index
                },
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onOpenCourseware,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, themePrimary().copy(alpha = 0.55f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp),
            ) {
                PrivacyText(
                    "课件下载",
                    color = themePrimary(),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        when {
            !loggedIn -> HomeworkPlaceholder(
                icon = R.drawable.ic_nav_check,
                title = "尚未登录",
                detail = "登录后可查看各门课程的作业与截止时间。",
                actionLabel = "去登录",
                onAction = onOpenProfile,
            )

            state.loading && state.items.isEmpty() -> HomeworkPlaceholder(
                icon = R.drawable.ic_nav_folder,
                title = "正在读取作业…",
                detail = "逐门课程查询，需数十秒",
                actionLabel = "",
                onAction = {},
            )

            state.error.isNotBlank() && state.items.isEmpty() -> HomeworkPlaceholder(
                icon = R.drawable.ic_nav_help,
                title = state.error,
                detail = "作业数据没有取到。稍后重试，或重新登录后再进本页。",
                actionLabel = "重试",
                onAction = state::refresh,
            )

            groups.isEmpty() -> HomeworkPlaceholder(
                icon = R.drawable.ic_nav_folder,
                title = if (filter == HomeworkFilter.ALL) "暂无作业" else "暂无${filter.label}作业",
                detail = when (filter) {
                    HomeworkFilter.ALL -> "当前学期各门课程都没有布置作业。"
                    HomeworkFilter.SUBMITTED -> "还没有已提交的作业，提交后会归到这里。"
                    else -> "切换到「全部」或「已提交」可以看到其他状态的作业。"
                },
                actionLabel = "",
                onAction = {},
            )

            else -> {
                // 有数据但本次刷新失败：保留列表，只在上面挂一条提示，不清空。
                if (state.error.isNotBlank()) HomeworkInlineWarning(state.error)
                groups.forEach { group ->
                    HomeworkCourseSection(
                        group,
                        barColor = homeworkBarColor(group.courseName, courseColors),
                        recentIds = recentIds,
                        onOpenDetail = { detailItem = it },
                        onOpenExam = onOpenExam,
                    )
                }
            }
        }
    }

    detailItem?.let { raw ->
        // 提交成功后列表里的条目会就地变成「已提交」，弹窗取最新条目显示。
        val item = state.items.firstOrNull { it.id == raw.id } ?: raw
        HomeworkDetailSheet(
            item = item,
            state = state,
            onDismiss = { detailItem = null },
            onSubmitted = { id ->
                recentSubmitted = recentSubmitted + (id to System.currentTimeMillis() + RECENT_SUBMITTED_KEEP_MILLIS)
            },
            onWithdrawn = { id -> recentSubmitted = recentSubmitted - id },
        )
    }
}

/** 顶部摘要：课程数 / 作业数 / 更新时间 + 刷新按钮。 */
@Composable
private fun homeworkSummaryRow(state: HomeworkSectionState, loggedIn: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val headline = when {
                !loggedIn -> "未登录"
                state.courseCount > 0 -> "${state.courseCount} 门课 · ${state.items.size} 项作业"
                else -> "作业"
            }
            PrivacyText(headline, fontWeight = FontWeight.Bold)
            val detail = when {
                !loggedIn -> "登录后读取畅课作业"
                state.loading -> "正在读取…"
                state.updatedAtMillis > 0L -> "更新于 ${homeworkUpdatedLabel(state.updatedAtMillis)}"
                else -> ""
            }
            if (detail.isNotBlank()) {
                PrivacyText(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (loggedIn) {
            TextButton(onClick = state::refresh, enabled = !state.loading) {
                PrivacyText(if (state.loading) "读取中" else "刷新", fontSize = 13.sp)
            }
        }
    }
}

/**
 * 一门课一组：组头是卡外的分栏标题（课程名 + 条数），组内条目共用一张浅卡。
 *
 * 参考 rollcall 的作业页：组头不再塞进卡片第一行，而是浮在卡外做分栏，
 * 卡片只承接条目，整页层次从「一摞厚卡」变成「标题 + 一张卡」。
 */
@Composable
private fun HomeworkCourseSection(
    group: HomeworkCourseGroup,
    barColor: Color,
    recentIds: Set<String>,
    onOpenDetail: (HomeworkItem) -> Unit,
    onOpenExam: (courseId: String, examId: String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PreviewSectionHeader(
            title = group.courseName,
            trailing = "${group.items.size} 项",
            barColor = barColor,
        )
        PreviewCard(
            spacing = 0.dp,
            // 左留白再加半个字符（16sp 汉字半宽≈8dp：14→22）；右侧不动。
            contentPaddingValues = PaddingValues(
                start = 22.dp, end = 14.dp, top = 11.dp, bottom = 11.dp,
            ),
        ) {
            group.items.forEachIndexed { index, item ->
                if (index > 0) HomeworkDivider()
                val isExam = item.homeworkType == "exam"
                HomeworkRow(
                    item = item,
                    // 刚提交：仍留在进行中组，但徽章立刻按「已提交」显示。
                    badgeState = if (item.id in recentIds) HomeworkState.SUBMITTED else item.state,
                    onClick = {
                        if (isExam) {
                            // 测试只做入口：跳到网站页的测试基本信息页，不在这里点「开始答题」。
                            onOpenExam(item.courseId, item.id.removePrefix("exam-"))
                        } else {
                            onOpenDetail(item)
                        }
                    },
                )
            }
        }
    }
}

/** 单条作业：标题 + 截止时间 + 状态徽标；作业点击进只读详情，测试点击去网站页。 */
@Composable
private fun HomeworkRow(item: HomeworkItem, badgeState: HomeworkState, onClick: () -> Unit) {
    val isExam = item.homeworkType == "exam"
    // 测试完成后直接显示成绩（实测 `/api/courses/{cid}/exam-scores`）；没有成绩时退回状态徽章。
    val examScore = if (isExam && item.scorePublished && item.score.isNotBlank()) item.score else null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 标题右侧到状态徽章再让出半个字符：在原有 8dp 间距上补 8dp。
            Column(
                Modifier.weight(1f).padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (isExam) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 反背景色徽章：浅色用与一级页大标题相同的不透明蓝 #3369B0，深色仍取 onBackground，
                        // 文字均取 background；药丸形状与状态徽章同一套，不随主题或状态变形。
                        Surface(
                            // 缩小至原 88%：只缩放绘制，不改药丸形状、配色与内边距口径。
                            modifier = Modifier.scale(0.88f),
                            color = if (LocalXmuDarkTheme.current) {
                                MaterialTheme.colorScheme.onBackground
                            } else {
                                Color(0xFF3369B0)
                            },
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            PrivacyText(
                                "测试",
                                color = MaterialTheme.colorScheme.background,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            )
                        }
                        PrivacyText(
                            item.title,
                            fontWeight = FontWeight.Normal,
                            modifier = Modifier.weight(1f).padding(start = 4.dp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    PrivacyText(
                        item.title,
                        fontWeight = FontWeight.Normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isExam) {
                    PrivacyText(
                        examModeLabel(item.isPracticeMode, item.attemptLimit),
                        style = MaterialTheme.typography.bodySmall,
                        color = themePrimary(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val deadline = homeworkDeadlineLabel(item.deadlineMillis)
                    PrivacyText(
                        "截止 $deadline",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!isExam && item.scorePublished && item.score.isNotBlank()) {
                        PrivacyText(
                            "得分 ${item.score}",
                            style = MaterialTheme.typography.bodySmall,
                            color = themePrimary(),
                            maxLines = 1,
                        )
                    }
                }
            }
            // 满分成绩用绿色徽章；未满分「成绩 n」与「已提交」同色（字色 + 填充色）。
            val examBadgeTone = if (item.examScoreIsFull) PreviewBadgeTone.GREEN else PreviewBadgeTone.BLUE
            PreviewBadge(
                text = examScore?.let { "成绩 $it" } ?: badgeState.badgeLabel,
                tone = examScore?.let { examBadgeTone } ?: badgeState.badgeTone,
            )
            // 行尾箭头：测试与作业共用同一个跳转键样式。
            PrivacyText(
                "›",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 作业弹窗的三个视图：详情 / 提交作业 / 预览提交（共用同一张底部弹窗）。 */
private enum class HomeworkSheetMode { DETAIL, SUBMIT, PREVIEW }

/**
 * 作业只读详情：底部大弹窗（用户拍板的形态）。
 *
 * 数据来源就是列表接口已有的字段（description / uploads / score / user_submit_count），
 * 不另发详情请求——逐课查询的请求预算已经很紧，加请求会把风控风险叠上去。
 * 说明是服务端剥过标签的纯文本，直接整段展示，不截断。
 *
 * 提交作业 / 预览提交不再跳外部页面，在本弹窗内切换视图：
 * - 提交视图进入时自动拉起文件选择，选完返回仍停在提交视图；
 * - 预览视图读取本人提交记录，记录带 can_retract 时显示「撤回提交」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeworkDetailSheet(
    item: HomeworkItem,
    state: HomeworkSectionState,
    onDismiss: () -> Unit,
    onSubmitted: (String) -> Unit,
    onWithdrawn: (String) -> Unit,
) {
    var mode by remember(item.id) { mutableStateOf(HomeworkSheetMode.DETAIL) }
    var submitNote by remember(item.id) { mutableStateOf("") }
    var submitFailed by remember(item.id) { mutableStateOf(false) }
    BackHandler(enabled = mode != HomeworkSheetMode.DETAIL) { mode = HomeworkSheetMode.DETAIL }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        when (mode) {
            HomeworkSheetMode.DETAIL -> HomeworkDetailContent(
                item = item,
                state = state,
                submitNote = submitNote,
                submitFailed = submitFailed,
                onPreview = { mode = HomeworkSheetMode.PREVIEW },
                onSubmit = { mode = HomeworkSheetMode.SUBMIT },
            )

            HomeworkSheetMode.SUBMIT -> HomeworkSubmitContent(
                item = item,
                state = state,
                onBack = { mode = HomeworkSheetMode.DETAIL },
                onSubmitted = { message ->
                    submitNote = message
                    submitFailed = false
                    mode = HomeworkSheetMode.DETAIL
                    onSubmitted(item.id)
                },
            )

            HomeworkSheetMode.PREVIEW -> HomeworkPreviewContent(
                item = item,
                state = state,
                onBack = { mode = HomeworkSheetMode.DETAIL },
                onWithdrawn = { message ->
                    submitNote = message
                    submitFailed = false
                    onWithdrawn(item.id)
                },
            )
        }
    }
}

@Composable
private fun HomeworkDetailContent(
    item: HomeworkItem,
    state: HomeworkSectionState,
    submitNote: String,
    submitFailed: Boolean,
    onPreview: () -> Unit,
    onSubmit: () -> Unit,
) {
    val context = LocalContext.current
    var attachmentError by remember(item.id) { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PrivacyText(
                item.courseName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            PreviewBadge(text = item.state.badgeLabel, tone = item.state.badgeTone)
        }
        PrivacyText(item.title, fontWeight = FontWeight.Bold, fontSize = 19.sp)

        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            HomeworkDetailLine("截止", homeworkDeadlineLabel(item.deadlineMillis))
            if (item.homeworkType.isNotBlank()) {
                HomeworkDetailLine("类型", homeworkTypeLabel(item.homeworkType))
            }
            HomeworkDetailLine("提交次数", "${item.submitCount} 次")
            if (item.scorePublished && item.score.isNotBlank()) {
                HomeworkDetailLine("得分", item.score)
            }
        }

        // 同一行：左侧「预览提交」，右侧「提交作业 / 重新提交」。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onPreview,
                enabled = item.submitted || item.submitCount > 0,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp),
            ) {
                PrivacyText(
                    "预览提交",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Spacer(Modifier.weight(1f))
            val canSubmit = item.state != HomeworkState.OVERDUE || item.submitted
            Button(
                onClick = onSubmit,
                enabled = canSubmit,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                modifier = Modifier.height(36.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = themePrimary(),
                    contentColor = Color.White,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                ),
            ) {
                PrivacyText(
                    when {
                        !canSubmit -> "已截止"
                        item.submitted -> "重新提交"
                        else -> "提交作业"
                    },
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (submitNote.isNotBlank()) {
            PrivacyText(
                submitNote,
                style = MaterialTheme.typography.bodySmall,
                color = if (submitFailed) themeWarning() else themeSuccess(),
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        HomeworkDashedDivider()

        if (item.description.isNotBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PrivacyText("作业说明", fontWeight = FontWeight.Bold)
                PrivacyText(
                    item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PrivacyText("附件", fontWeight = FontWeight.Bold)
            if (item.attachments.isEmpty()) {
                PrivacyText(
                    "该作业没有附件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                item.attachments.forEach { file ->
                    val opening = state.openingFileKey == file.id && file.id.isNotBlank()
                    val clickable = file.id.isNotBlank() && state.openingFileKey.isBlank()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = clickable) {
                                attachmentError = ""
                                openHomeworkAttachment(context, state, file.id, file.name, file.type) { msg ->
                                    attachmentError = msg
                                }
                            }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrivacyText(
                            "· ${file.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (opening) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = themePrimary(),
                            )
                        } else if (file.id.isNotBlank()) {
                            PrivacyText(
                                "查看 ›",
                                style = MaterialTheme.typography.labelSmall,
                                color = themePrimary(),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                if (attachmentError.isNotBlank()) {
                    PrivacyText(
                        attachmentError,
                        style = MaterialTheme.typography.bodySmall,
                        color = themeWarning(),
                    )
                } else {
                    PrivacyText(
                        "点击附件可调用系统应用预览；无法预览时自动跳转浏览器下载。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 提交作业视图：文字说明在上，「图片」「文件」两键居中，底部整宽大提交键。
 * 进入视图时自动拉起一次文件选择（默认打开提交文件选择），选完/取消返回后仍停在
 * 本视图；返回键回到详情视图。支持多文件/图片累加与文字说明，至少一项。
 */
@Composable
private fun HomeworkSubmitContent(
    item: HomeworkItem,
    state: HomeworkSectionState,
    onBack: () -> Unit,
    onSubmitted: (String) -> Unit,
) {
    val context = LocalContext.current
    var selected by remember(item.id) { mutableStateOf<List<Uri>>(emptyList()) }
    var comment by remember(item.id) { mutableStateOf("") }
    var submitting by remember(item.id) { mutableStateOf(false) }
    var failure by remember(item.id) { mutableStateOf("") }
    var autoOpened by remember(item.id) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) selected = (selected + uris).distinct()
        if (failure.isNotBlank()) failure = ""
    }
    LaunchedEffect(item.id) {
        if (!autoOpened) {
            autoOpened = true
            delay(220L)
            runCatching { picker.launch("*/*") }
        }
    }
    val pickedInfo = remember(selected) { selected.map { describeHomeworkUri(context, it) } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(
                onClick = onBack,
                enabled = !submitting,
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) { PrivacyText("‹ 返回", fontSize = 13.sp) }
            Column(Modifier.weight(1f)) {
                PrivacyText("提交作业", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                PrivacyText(
                    "${item.courseName} · ${item.title}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        OutlinedTextField(
            value = comment,
            onValueChange = {
                comment = it
                if (failure.isNotBlank()) failure = ""
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp),
            label = { PrivacyText("文字说明（可选）") },
            placeholder = { PrivacyText("输入作业内容或给老师的备注") },
            enabled = !submitting,
            maxLines = 6,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = { if (!submitting) runCatching { picker.launch("image/*") } },
                enabled = !submitting,
                modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) { PrivacyText("图片") }
            OutlinedButton(
                onClick = { if (!submitting) runCatching { picker.launch("*/*") } },
                enabled = !submitting,
                modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) { PrivacyText("文件") }
        }
        if (pickedInfo.isEmpty()) {
            PrivacyText(
                "未选择文件：点「图片」或「文件」选择，可多次添加；也可以只填写文字说明。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PrivacyText(
                    "已选 ${pickedInfo.size} 个文件（可继续添加）",
                    style = MaterialTheme.typography.labelMedium,
                    color = themePrimary(),
                    fontWeight = FontWeight.Bold,
                )
                pickedInfo.forEachIndexed { index, info ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                PrivacyText(
                                    info.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = listOf(
                                    homeworkFileKind(info.mimeType, info.name),
                                    homeworkFileSize(info.size),
                                ).filter { it.isNotBlank() }.joinToString(" · ")
                                if (meta.isNotBlank()) {
                                    PrivacyText(
                                        meta,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    if (!submitting) selected = selected.filterIndexed { i, _ -> i != index }
                                },
                                enabled = !submitting,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { PrivacyText("移除", fontSize = 12.sp, color = themeWarning()) }
                        }
                    }
                }
            }
        }
        if (failure.isNotBlank()) {
            PrivacyText(
                failure,
                style = MaterialTheme.typography.bodySmall,
                color = themeWarning(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Button(
            onClick = {
                if (submitting) return@Button
                submitting = true
                failure = ""
                state.submitHomework(item, selected, comment) { ok, message ->
                    submitting = false
                    if (ok) onSubmitted(message) else failure = message
                }
            },
            enabled = !submitting && (selected.isNotEmpty() || comment.isNotBlank()),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(14.dp),
        ) {
            if (submitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = Color.White,
                )
                Spacer(Modifier.width(8.dp))
                PrivacyText("正在提交，请稍候", fontWeight = FontWeight.Bold)
            } else {
                PrivacyText(
                    if (item.submitted) "重新提交" else "提交作业",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                )
            }
        }
        PrivacyText(
            "支持多个文件或图片，可同时填写文字说明；单个文件不超过 50 MB。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 预览提交视图：读取本人提交记录并展示最新提交（时间、文字说明、附件）与历史版本。
 * 记录带 can_retract 时主动显示「撤回提交」原生键（二次确认），撤回后刷新状态。
 */
@Composable
private fun HomeworkPreviewContent(
    item: HomeworkItem,
    state: HomeworkSectionState,
    onBack: () -> Unit,
    onWithdrawn: (String) -> Unit,
) {
    var loading by remember(item.id) { mutableStateOf(true) }
    var error by remember(item.id) { mutableStateOf("") }
    var submissions by remember(item.id) { mutableStateOf<List<HomeworkSubmission>>(emptyList()) }
    var message by remember(item.id) { mutableStateOf("") }
    var messageFailed by remember(item.id) { mutableStateOf(false) }
    var confirmTarget by remember(item.id) { mutableStateOf<HomeworkSubmission?>(null) }
    var retracting by remember(item.id) { mutableStateOf(false) }
    val context = LocalContext.current
    var attachmentError by remember(item.id) { mutableStateOf("") }
    fun openUpload(file: HomeworkSubmissionFile) {
        attachmentError = ""
        openHomeworkAttachment(context, state, file.id, file.name, file.type) { msg ->
            attachmentError = msg
        }
    }
    fun load() {
        loading = true
        error = ""
        state.loadSubmissions(item.id) { list, err ->
            loading = false
            if (list != null) {
                submissions = list
                error = ""
            } else {
                error = err ?: "读取提交记录失败"
            }
        }
    }
    LaunchedEffect(item.id) { load() }
    val active = remember(submissions) {
        submissions.filter { !it.isDraft }.sortedByDescending { it.submittedAtMillis ?: 0L }
    }
    val latest = active.firstOrNull { it.isLatest } ?: active.firstOrNull()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(
                onClick = onBack,
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) { PrivacyText("‹ 返回", fontSize = 13.sp) }
            Column(Modifier.weight(1f)) {
                PrivacyText("预览提交", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                PrivacyText(
                    "${item.courseName} · ${item.title}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (message.isNotBlank()) {
            PrivacyText(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = if (messageFailed) themeWarning() else themeSuccess(),
            )
        }
        when {
            loading && active.isEmpty() -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = themePrimary(),
                    )
                    PrivacyText(
                        "正在读取提交记录…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            error.isNotBlank() && active.isEmpty() -> {
                PrivacyText(error, style = MaterialTheme.typography.bodySmall, color = themeWarning())
                OutlinedButton(onClick = { load() }) { PrivacyText("重试") }
            }

            latest == null -> {
                PrivacyText(
                    "暂无已提交记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PrivacyText("最新提交", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            PreviewBadge("当前生效", PreviewBadgeTone.BLUE)
                        }
                        PrivacyText(
                            "提交时间 ${formatHomeworkTime(latest.submittedAtMillis)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        PrivacyText(
                            if (latest.comment.isBlank()) "文字说明：未填写" else "文字说明",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (latest.comment.isNotBlank()) {
                            PrivacyText(latest.comment, style = MaterialTheme.typography.bodySmall)
                        }
                        PrivacyText(
                            "附件（${latest.uploads.size}）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (latest.uploads.isEmpty()) {
                            PrivacyText(
                                "无附件",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            latest.uploads.forEach { file ->
                                HomeworkUploadRow(
                                    file = file,
                                    opening = state.openingFileKey == file.id && file.id.isNotBlank(),
                                    enabled = file.id.isNotBlank() && state.openingFileKey.isBlank(),
                                    onOpen = { openUpload(file) },
                                )
                            }
                            if (attachmentError.isNotBlank()) {
                                PrivacyText(
                                    attachmentError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = themeWarning(),
                                )
                            } else {
                                PrivacyText(
                                    "点击附件可预览或下载：优先调用系统应用打开，无法打开时跳转浏览器。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (active.size > 1) {
                    PrivacyText(
                        "历史提交（${active.size - 1} 次）",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                    active.drop(1).forEach { sub ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                PrivacyText(
                                    formatHomeworkTime(sub.submittedAtMillis),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (sub.comment.isNotBlank()) {
                                    PrivacyText(
                                        "文字：${sub.comment}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (sub.uploads.isEmpty()) {
                                    PrivacyText(
                                        "附件 0 个",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    PrivacyText(
                                        "附件 ${sub.uploads.size} 个（可点击预览）",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    sub.uploads.forEach { file ->
                                        HomeworkUploadRow(
                                            file = file,
                                            opening = state.openingFileKey == file.id && file.id.isNotBlank(),
                                            enabled = file.id.isNotBlank() && state.openingFileKey.isBlank(),
                                            onOpen = { openUpload(file) },
                                        )
                                    }
                                }
                                if (attachmentError.isNotBlank()) {
                                    PrivacyText(
                                        attachmentError,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = themeWarning(),
                                    )
                                }
                            }
                        }
                    }
                }

                if (latest.canRetract) {
                    OutlinedButton(
                        onClick = { confirmTarget = latest },
                        enabled = !retracting && state.retractingId != item.id,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        border = BorderStroke(1.dp, themeWarning().copy(alpha = 0.55f)),
                    ) {
                        if (retracting || state.retractingId == item.id) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = themeWarning(),
                            )
                            Spacer(Modifier.width(8.dp))
                            PrivacyText("正在撤回…", color = themeWarning(), fontWeight = FontWeight.Bold)
                        } else {
                            PrivacyText("撤回提交", color = themeWarning(), fontWeight = FontWeight.Bold)
                        }
                    }
                    PrivacyText(
                        "已识别本次提交允许撤回；撤回后可用「提交作业」重新提交。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    confirmTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!retracting) confirmTarget = null },
            title = { PrivacyText("撤回提交", fontWeight = FontWeight.Bold) },
            text = {
                PrivacyText("确定撤回这次提交吗？撤回后本次提交转为草稿；若没有更早的提交，作业会回到未提交状态。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        retracting = true
                        state.retractSubmission(item, target.id) { ok, msg ->
                            retracting = false
                            confirmTarget = null
                            message = msg
                            messageFailed = !ok
                            if (ok) {
                                onWithdrawn(msg)
                                load()
                            }
                        }
                    },
                    enabled = !retracting,
                ) {
                    PrivacyText(
                        if (retracting) "撤回中…" else "确认撤回",
                        color = themeWarning(),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmTarget = null },
                    enabled = !retracting,
                ) { PrivacyText("取消") }
            },
        )
    }
}

/** 提交记录/预览里的附件行：可点开（系统预览或浏览器下载）。 */
@Composable
private fun HomeworkUploadRow(
    file: HomeworkSubmissionFile,
    opening: Boolean,
    enabled: Boolean,
    onOpen: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onOpen)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            color = themePrimarySoft(),
            shape = RoundedCornerShape(6.dp),
        ) {
            PrivacyText(
                homeworkFileKind(file.type, file.name),
                fontSize = 10.sp,
                color = themePrimary(),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        PrivacyText(
            file.name,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val size = homeworkFileSize(file.size)
        if (size.isNotBlank()) {
            PrivacyText(
                size,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (opening) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = themePrimary(),
            )
        } else {
            PrivacyText(
                "查看 ›",
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) themePrimary() else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** 换取附件签名地址并尝试本地预览；失败时退回浏览器打开签名地址。 */
private fun openHomeworkAttachment(
    context: Context,
    state: HomeworkSectionState,
    uploadId: String,
    fileName: String,
    type: String,
    onError: (String) -> Unit,
) {
    state.openAttachment(uploadId, fileName) { localUri, remoteUrl, error ->
        if (error != null) {
            onError(error)
            return@openAttachment
        }
        var opened = false
        if (localUri != null) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(localUri, homeworkOpenMimeType(type, fileName))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            opened = runCatching { context.startActivity(intent) }.isSuccess
        }
        if (!opened && !remoteUrl.isNullOrBlank()) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(remoteUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            opened = runCatching { context.startActivity(intent) }.isSuccess
        }
        if (!opened) {
            onError("无法打开该附件：没有可处理此文件的应用，请在网页端查看")
        }
    }
}

private fun homeworkOpenMimeType(type: String, name: String): String {
    if (type.contains("/")) return type
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "heic" -> "image/heic"
        "txt", "md", "csv", "json", "log" -> "text/plain"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "zip" -> "application/zip"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        else -> "*/*"
    }
}

private data class PickedHomeworkFile(val name: String, val size: Long, val mimeType: String)

private fun describeHomeworkUri(context: Context, uri: Uri): PickedHomeworkFile {
    var name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "未命名文件"
    var size = -1L
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) {
                    cursor.getString(nameIndex)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
            }
        }
    }
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
    return PickedHomeworkFile(name, size, mime)
}

private fun homeworkFileKind(type: String, name: String): String {
    val t = type.lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        t.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic") -> "图片"
        t.startsWith("video/") || ext in setOf("mp4", "mov", "avi", "mkv") -> "视频"
        t.contains("pdf") || ext == "pdf" -> "PDF"
        t.contains("word") || ext in setOf("doc", "docx") -> "文档"
        t.contains("excel") || t.contains("spreadsheet") || ext in setOf("xls", "xlsx", "csv") -> "表格"
        t.contains("presentation") || ext in setOf("ppt", "pptx") -> "演示"
        t.startsWith("audio/") -> "音频"
        t.startsWith("text/") || ext in setOf("txt", "md") -> "文本"
        else -> "文件"
    }
}

private fun homeworkFileSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

private fun formatHomeworkTime(millis: Long?): String =
    millis?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    } ?: "未知"

/** 作业弹窗里的虚线分割线。 */
@Composable
private fun HomeworkDashedDivider() {
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier = Modifier.fillMaxWidth().height(2.dp)) {
        drawLine(
            color = lineColor,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(
                floatArrayOf(5.dp.toPx(), 4.dp.toPx()),
                0f,
            ),
        )
    }
}

@Composable
private fun HomeworkDetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PrivacyText(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 4.dp),
        )
        PrivacyText(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

private fun homeworkTypeLabel(type: String): String = when (type) {
    "file_upload" -> "文件上传"
    "text" -> "文本作答"
    "quiz" -> "测验"
    "exam" -> "测试"
    else -> type
}

/** 有数据但刷新失败时的细提示条，不遮列表。 */
@Composable
private fun HomeworkInlineWarning(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppCardShape,
        color = themeSoftAmber(),
    ) {
        PrivacyText(
            "$message（显示的是上次结果）",
            style = MaterialTheme.typography.bodySmall,
            color = themeOnAmber(),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** 居中空态/错误态：图标 + 标题 + 说明 + 可选主按钮。 */
@Composable
private fun HomeworkPlaceholder(
    icon: Int,
    title: String,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    PreviewCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PreviewIconBox(icon, Modifier.size(48.dp))
            PrivacyText(title, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            PrivacyText(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            if (actionLabel.isNotBlank()) {
                Surface(
                    onClick = onAction,
                    shape = RoundedCornerShape(999.dp),
                    color = themePrimarySoft(),
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .heightIn(min = 38.dp),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PrivacyText(actionLabel, fontWeight = FontWeight.Bold, color = themePrimary())
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeworkDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

private val HomeworkState.badgeLabel: String
    get() = when (this) {
        HomeworkState.OPEN -> "进行中"
        HomeworkState.SUBMITTED -> "已提交"
        HomeworkState.OVERDUE -> "已逾期"
    }

private val HomeworkState.badgeTone: PreviewBadgeTone
    get() = when (this) {
        HomeworkState.OPEN -> PreviewBadgeTone.GREEN
        HomeworkState.SUBMITTED -> PreviewBadgeTone.BLUE
        HomeworkState.OVERDUE -> PreviewBadgeTone.ORANGE
    }

/** 卡片分组：一门课一组，组内按「进行中 → 已逾期 → 已提交」排序。 */
internal data class HomeworkCourseGroup(
    val courseName: String,
    val items: List<HomeworkItem>,
)

private fun homeworkStateOrder(state: HomeworkState): Int = when (state) {
    HomeworkState.OPEN -> 0
    HomeworkState.OVERDUE -> 1
    HomeworkState.SUBMITTED -> 2
}

/** 刚提交保留在「进行中」组的条目：分组排序状态按 OPEN 算。 */
private fun homeworkGroupState(item: HomeworkItem, recentIds: Set<String>): HomeworkState =
    if (item.id in recentIds) HomeworkState.OPEN else item.state

private fun homeworkItemComparator(recentIds: Set<String>): Comparator<HomeworkItem> =
    Comparator { left, right ->
        val leftState = homeworkGroupState(left, recentIds)
        val rightState = homeworkGroupState(right, recentIds)
        val byState = homeworkStateOrder(leftState).compareTo(homeworkStateOrder(rightState))
        if (byState != 0) return@Comparator byState
        val leftDeadline = left.deadlineMillis ?: Long.MAX_VALUE
        val rightDeadline = right.deadlineMillis ?: Long.MAX_VALUE
        // 进行中按「快到期的在前」；已逾期与已提交按「最近的在前」。
        if (leftState == HomeworkState.OPEN) leftDeadline.compareTo(rightDeadline)
        else rightDeadline.compareTo(leftDeadline)
    }

internal fun groupHomeworkByCourse(
    items: List<HomeworkItem>,
    recentIds: Set<String> = emptySet(),
): List<HomeworkCourseGroup> {
    val comparator = homeworkItemComparator(recentIds)
    return items.groupBy { it.courseName }
        .map { (courseName, list) -> HomeworkCourseGroup(courseName, list.sortedWith(comparator)) }
        .sortedWith(
            compareBy(
                { homeworkStateOrder(homeworkGroupState(it.items.first(), recentIds)) },
                { it.items.first().deadlineMillis ?: Long.MAX_VALUE },
                { it.courseName },
            ),
        )
}

private fun homeworkUpdatedLabel(millis: Long): String =
    Instant.ofEpochMilli(millis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm"))
