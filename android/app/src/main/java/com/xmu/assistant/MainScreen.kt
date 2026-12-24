package com.xmu.assistant

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 考试安排模块组合侧持有者：rememberSaveable + Saver 恢复用户选择的学期与"是否手动选择"标记。
 * （从 XmuAssistantApp 提取，调用位置不变；summary/validTerms 等其余状态由
 *ExamSectionState 构造后的 init 协程从磁盘缓存异步回填。）
 */
/** 「关于」页里版本行与反馈行指向的仓库地址（与 UpdateChecker 的 API 仓库一致）。 */
private const val GITHUB_PROJECT_URL = "https://github.com/corqna-e/xmu_assistant_plus"

@Composable
internal fun rememberExamSection(    activity: ComponentActivity,
    requestGate: RequestGate,
    sessionEpoch: SessionEpoch,
    sessionOwner: SessionOwner,
    scope: CoroutineScope,
    show: (String) -> Unit,
    showWarning: (String) -> Unit,
    showError: (String) -> Unit,
    loggedIn: () -> Boolean,
    cookieHeader: () -> String,
    username: () -> String,
    password: () -> String,
    accountTransitionInProgress: () -> Boolean,
    scoreCookieHeader: () -> String,
    setScoreCookieHeader: (String) -> Unit,
    reminderSettings: () -> ExamReminderSettings,
): ExamSectionState {
    return rememberSaveable(
        saver = Saver(
            save = { state -> state.savedState() },
            restore = { saved ->
                ExamSectionState(
                    activity = activity,
                    requestGate = requestGate,
                    sessionEpoch = sessionEpoch,
                    sessionOwner = sessionOwner,
                    scope = scope,
                    show = show,
                    showWarning = showWarning,
                    showError = showError,
                    loggedIn = loggedIn,
                    cookieHeader = cookieHeader,
                    username = username,
                    password = password,
                    accountTransitionInProgress = accountTransitionInProgress,
                    scoreCookieHeader = scoreCookieHeader,
                    setScoreCookieHeader = setScoreCookieHeader,
                    reminderSettings = reminderSettings,
                    selectedTermInitial = (saved as? List<*>)?.getOrNull(0) as? String ?: "",
                    manuallySelectedInitial = (saved as? List<*>)?.getOrNull(1) as? Boolean ?: false,
                )
            },
        ),
    ) {
        ExamSectionState(
            activity = activity,
            requestGate = requestGate,
            sessionEpoch = sessionEpoch,
            sessionOwner = sessionOwner,
            scope = scope,
            show = show,
            showWarning = showWarning,
            showError = showError,
            loggedIn = loggedIn,
            cookieHeader = cookieHeader,
            username = username,
            password = password,
            accountTransitionInProgress = accountTransitionInProgress,
            scoreCookieHeader = scoreCookieHeader,
            setScoreCookieHeader = setScoreCookieHeader,
            reminderSettings = reminderSettings,
        )
    }
}

/**
 * 首页只读渲染态分组（2026-08-27 参数收敛第一批，批次三·宁少勿破）：
 * 仅聚合「值语义」的展示输入；凡读写器成对的 stale-guard 参数组
 * （accountTransition 設置器、monitorTransition 全家、busyNow 读取器等）
 * 一律保持独立成对参数，不收拢以免破坏守卫语义。
 * 体内经 component 解构回原名，渲染逻辑与契约锚定文本零变更。
 */
internal data class IdentityUiState(
    val username: String,
    val password: String,
    val loggedIn: Boolean,
)

/** 监控运行展示六件套（B2 方案 A 并入 transition 值字段）：值语义展示输入。
 *写路径（setMonitorTransition*）与 *Now 读取器仍是独立成对参数——异步回调读最新值
 *防世代误判（见形参区注释），不随 UiState 快照重组（方案 A 保守边界，方案 B 另议）。 */
internal data class MonitorUiState(
    val monitorRunning: Boolean,
    val monitorConsecutiveFailures: Int,
    val monitorLastCheckMillis: Long,
    val monitorLastError: String,
    val monitorTransitionInProgress: Boolean,
    val monitorTransitionId: Long,
)

/** 课程列表页读取态：配套 setter 仍在 MainScreen 形参（组合侧写路径）。 */
internal data class CoursesUiState(
    val courses: List<CourseSummary>,
    val selectedCourse: CourseSummary?,
    val coursesLoading: Boolean,
    val coursesRefreshError: String,
)

/**
 * 瞬时状态展示三件套（参数收敛第二批）：单条 toast 文案 / busy 文案 / 下载角标数，
 * 外加 toast 的显式级别（B4，默认 INFO）。
 * 值语义展示输入；busy 的写路径（setBusy）与 toast 的清空仍走组合侧独立参数。
 */
internal data class StatusUiState(
    val toast: String,
    val toastSeverity: ToastSeverity,
    val busy: String,
    val downloadingCount: Int,
)

/** 监控状态写路径分组（B6 第二批，沿 e04e381 归组手法）：纯写通道聚合，
 *字段名与原独立参数逐字相同；*Now 读取器保持独立参数（世代守卫，不随组）。 */
internal class MonitorWritePath(
    val setMonitorRunning: (Boolean) -> Unit,
    val setMonitorTransitionId: (Long) -> Unit,
    val setMonitorTransitionInProgress: (Boolean) -> Unit,
    val setMonitorLastCheckMillis: (Long) -> Unit,
    val setMonitorConsecutiveFailures: (Int) -> Unit,
    val setMonitorLastError: (String) -> Unit,
)

/** 课程列表页写路径分组（同上）：纯写通道聚合，字段名与原独立参数逐字相同。 */
internal class CoursesWritePath(
    val setCourses: (List<CourseSummary>) -> Unit,
    val setSelectedCourseId: (String?) -> Unit,
    val setCoursesLoading: (Boolean) -> Unit,
    val setCoursesRefreshError: (String) -> Unit,
)

/**
 * 主界面 UI 骨架（从 XmuAssistantApp 拆分，不引入 ViewModel）。
 *
 * 组合侧（XmuAssistantApp）只保留状态与编排，本文件只做页面渲染：
 * - 各模块状态由 SectionState 对象承载（exam/rollcall/scores/schedule/courseware），
 *通过参数注入；组合侧状态用读写器（函数式注入，与 SectionState 模式一致）。
 * - 页面内联回调（登录/登出/监控开关/桌面小卡片/手动周次等）与拆分前逐字对齐，
 *全部依赖经构造参数注入，行为零变更。
 */
@Composable
internal fun MainScreen(
    activity: ComponentActivity,
    workScope: CoroutineScope,
    homeActions: HomeActions,
    page: Page,
    identity: IdentityUiState,
    setUsername: (String) -> Unit,
    setPassword: (String) -> Unit,
    notificationSettings: NotificationSettings,
    onNotificationSettingsSaved: (NotificationSettings) -> Unit,
    status: StatusUiState,
    accountTransitionInProgress: Boolean,
    monitor: MonitorUiState,
    monitorWrites: MonitorWritePath,
    // 回调守卫用「当前值读取器」：组合侧状态经 setter 写入后，重组是异步的，
    // 协程回调里读参数快照拿到的是点击时的旧值（导致守卫误判提前 return）。
    // 因此暂停/登出等异步完成回调必须经读取器取最新值，与 SectionState 的函数式注入一致。
    rollcallSettings: RollcallSettings,
    setRollcallSettings: (RollcallSettings) -> Unit,
    themeMode: String,
    setThemeMode: (String) -> Unit,
    widgetGuideOpen: Boolean,
    setWidgetGuideOpen: (Boolean) -> Unit,
    widgetPermissionGuideOpen: Boolean,
    setWidgetPermissionGuideOpen: (Boolean) -> Unit,
    courseState: CoursesUiState,
    courseWrites: CoursesWritePath,
    selectedCourseIds: List<String>,
    setSelectedCourseIds: (List<String>) -> Unit,
    coursesUpdatedAtMillis: Long,
    coursewareUpdatedAtMillis: Long,
    examReminder: ExamReminderSettings,
    onExamReminderChanged: (ExamReminderSettings) -> Unit,
    onOpenExamAlarmSettings: () -> Unit,
    onOpenFullScreenSettings: () -> Unit,
    rollcall: RollcallSectionState,
    scores: ScoreSectionState,
    exam: ExamSectionState,
    schedule: ScheduleSectionState,
    courseware: CoursewareSectionState,
    homework: HomeworkSectionState,
    settings: AssistantSettings,
    requireLogin: () -> Boolean,
    show: (String) -> Unit,
    onModuleEntered: (Page) -> Unit,
    backTarget: Page,
    /** 底栏高亮的分区：二级页沿用进入它的一级页（在哪进的就高亮哪个）。 */
    navSection: Page,
    testNotifications: (NotificationSettings) -> Unit,
    onRefreshCourses: () -> Unit,
    onOpenBackgroundSettings: () -> Unit,
    refreshMonitorHealth: () -> Unit,
    requestNotificationPermissionIfNeeded: () -> Unit,
    /**运行环境检查里点运行时权限项时直接弹系统授权框。 */
    requestAuditPermission: (String) -> Unit,
    /**底栏「首页」键当页再次点击 → 刷新各页面数据（课表/签到/考试/成绩/课件）。 */
    onHomeRefresh: () -> Unit = {},
    /**桌面小组件指定的课表视图与请求序号（WEEK / AGENDA）。 */
    scheduleViewRequest: String = "",
    scheduleViewRequestSeq: Int = 0,
    /**长按图标「自动签到」快捷方式的开关请求序号（0 表示本次没有请求）。 */
    autoToggleSeq: Int = 0,
    /**首页下拉刷新网站的序号：网站页据此重载当前页。 */
    webRefreshSeq: Int = 0,
) {
    // App 内切换外观、或系统深浅色切换导致 Activity 重建时，立刻重建两张桌面卡片，
    // 让组件配色与 App 内「外观」设置一致（RemoteViews 存的是静态颜色，不会自己跟着变）。
    LaunchedEffect(themeMode) {
        runCatching {
            ScheduleWidgetProvider.refreshAll(activity)
            ScheduleWeekWidgetProvider.refreshAll(activity)
        }
    }
    // 只读态就地解构回原参数名：本文件既有渲染代码零改动
    // （字段名与拆分前形参一一对应）。
    val (username, password, loggedIn) = identity
    val (monitorRunning, monitorConsecutiveFailures, monitorLastCheckMillis, monitorLastError) = monitor
    // 写路径组解构回原名（B6）：体内既有调用点零改动；仅取实际使用的通道。
    val setMonitorRunning = monitorWrites.setMonitorRunning
    val (courses, _, coursesLoading, coursesRefreshError) = courseState
    val (toast, toastSeverity, busy, downloadingCount) = status
    // 设置页写入的是 prefs，不是 Compose State；递增此值让课表页重读校准周次。
    val manualWeekRevision = remember { mutableIntStateOf(0) }
    // 作业页点「测试」→ 网站页打开对应测试基本信息页。URL + 序号一起下发，网站页消费一次。
    var webOpenUrl by rememberSaveable { mutableStateOf("") }
    var webOpenSeq by rememberSaveable { mutableIntStateOf(0) }
    // 从作业页点进测试去网页答题后，回到作业页自动刷新一次以拿到最新提交状态与成绩。
    var homeworkRefreshSeq by rememberSaveable { mutableIntStateOf(0) }
    // 首页「教评助手」→ 网站页自动进入评课页（未登录点厦大账号登录并注入脚本）。
    var evalOpenSeq by rememberSaveable { mutableIntStateOf(0) }
    // 底栏「网站」键在网站页重入：通知 WebSitesPage 关掉教评覆盖层、回网页页。
    var webReenterSeq by rememberSaveable { mutableIntStateOf(0) }
    // 一级页顶栏收缩进度：课表自带滚动容器主动上报，其余一级页在共享滚动分支里采样。
    // 切页即归零，避免带着上一页的收起态进新页。
    val headerProgress = remember { mutableFloatStateOf(0f) }
    // 顶栏标题入场动画只看「上一次所在页」：只有从四个一级页进入二级页时才向右滑入，
    // 二级页之间互跳（设置→自动签到策略、成绩→专业排名等）直接停在居中位。
    var brandPreviousPage by remember { mutableStateOf(page) }
    val brandEnteredFromPrimary = primaryDestinations.any { it.page == brandPreviousPage }
    SideEffect { brandPreviousPage = page }
    // 吸附时长：默认 220ms（滚动时的收起/展开）。只有从「已收起的一级页」切到另一张一级页、
    // 顶栏需要展开时才临时放慢到 340ms；动画结束后立刻恢复 220ms，不影响后续滚动。
    var collapseAnimMs by remember { mutableIntStateOf(220) }
    // 刷新情况的「本次登录是否更新」基线：换号后重置，避免旧账号缓存时间戳
    // 落在同一进程启动时间之后而被误判成「已更新」。说明行仍显示最近刷新时间。
    var sessionStartMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(username) { sessionStartMillis = System.currentTimeMillis() }
    // 收起方向 0→45%、展开方向 100→35% 都按滚动百分比实时跟随，显示中间态；
    // 一旦越过阈值就强制吸附到终态。
    val headerCollapse by animateFloatAsState(
        targetValue = when {
            headerProgress.floatValue >= 0.45f -> 1f
            headerProgress.floatValue <= 0.35f -> 0f
            else -> headerProgress.floatValue
        },
        animationSpec = tween(collapseAnimMs),
        label = "headerCollapse",
    )
    LaunchedEffect(page) {
        val enteringPrimary = page == Page.HOME || primaryDestinations.any { it.page == page }
        collapseAnimMs = if (enteringPrimary && headerCollapse >= 0.5f) 340 else 220
        headerProgress.floatValue = 0f
        delay(400)
        collapseAnimMs = 220
    }
    // 顶部渐隐强度：跟随滚动进度 0→1（240px），derivedStateOf 避免每帧 offset 变化触发整页重组。
    val scrimStrength by remember { derivedStateOf { headerProgress.floatValue.coerceIn(0f, 1f) } }
    // 已记住账号只在切页 / 登录态 / 记住密码开关 / 移除账号后重读加密 prefs，
    // 避免 toast、busy 一变就整棵树重组时白解密一遍。网站页和账号卡共用这份。
    var savedAccountsRevision by remember { mutableIntStateOf(0) }
    // 顶栏「未联网」徽标：监听系统网络能力变化，校园网未认证也算未联网。
    val networkReachable = rememberNetworkReachable()
    val savedAccountsForHome = remember(
        page,
        accountTransitionInProgress,
        settings.rememberAccounts,
        savedAccountsRevision,
    ) { settings.savedAccounts() }
    // 账号卡的学期 / 周次：与课表页共用同一套推导（校准优先、官方校历兜底），
    // 不在账号卡里另算一套，避免两处显示不一致。
    val accountTermLabel = remember(schedule.termCode) { formatTermLabel(schedule.termCode) }
    val accountWeekLabel = remember(
        schedule.termCode,
        schedule.cache.inferredCalendars,
        manualWeekRevision.intValue,
    ) {
        val calendar = schedule.cache.inferredCalendars[schedule.termCode]
            ?: xmuAcademicCalendarForTerm(schedule.termCode)
        val maxWeeks = calendar?.totalWeeks ?: 19
        val manual = settings.manualAcademicWeek(schedule.termCode)
        val week = if (manual in 1..maxWeeks && schedule.cache.inferredCalendars[schedule.termCode] == null) {
            manual
        } else {
            xmuAcademicWeekFor(calendar, LocalDate.now()).week
        }
        if (week != null && week > 0) "第 $week 周" else "周次未知"
    }
    // 底栏键当页再次点击的行为载体 ——
    // 课表视图切换用自增序号传给 SchedulePage；首页滚动状态由渲染侧注册上来。
    val scheduleViewToggle = remember { mutableIntStateOf(0) }
    var homeScrollState by remember { mutableStateOf<ScrollState?>(null) }
    // 考试并入课表 —— 从本地缓存读全部学期的考试（纯本地读盘，不发请求），
    // 这样不必先进入考试页，课表里也能看到考试；exam.summary 变化时重读一次。
    var cachedExams by remember { mutableStateOf(emptyList<XmuExam>()) }
    // 自定义日程（单次 / 每周重复）：新建入口在首页，条目并入课表-日程视图。
    // 整表放内存（条目少），落盘走 IO 线程；登出/换号不清理。
    var customAgendas by remember { mutableStateOf(emptyList<CustomAgenda>()) }
    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { CustomAgendaStore.load(activity) }
        if (customAgendas.isEmpty()) customAgendas = loaded
    }
    // 应用内更新：只在用户点「检查更新」时联网查 GitHub Release，不做启动静默检查。
    // 状态全在本函数内，关掉弹窗即丢弃；下载包落 filesDir/updates，不需要存储权限。
    var updateSheetOpen by remember { mutableStateOf(false) }
    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Checking) }
    var updatePackage by remember { mutableStateOf<File?>(null) }
    val currentVersion = remember { UpdateChecker.currentVersion(activity) }
    // 自动更新开关（关于页）：打开后每次启动最多查一次，24 小时内不重复联网。
    var autoCheckUpdate by remember { mutableStateOf(settings.autoCheckUpdate) }
    LaunchedEffect(Unit) {
        if (!settings.autoCheckUpdate) return@LaunchedEffect
        val last = settings.updateCheckedAtMillis
        if (System.currentTimeMillis() - last < 24 * 60 * 60 * 1000L) return@LaunchedEffect
        settings.updateCheckedAtMillis = System.currentTimeMillis()
        // 静默检查：只有真的存在更高 versionCode 才弹窗，失败不打扰（不弹 toast）。
        UpdateChecker.fetchLatest().onSuccess { info ->
            if (info != null && info.versionCode > currentVersion.second) {
                updatePackage = null
                updateState = UpdateUiState.Available(info)
                updateSheetOpen = true
            }
        }
    }
    // 自动更新开关现在只在「检查更新」弹窗右上切换，处理逻辑照旧。
    fun setAutoCheckUpdate(enabled: Boolean) {
        autoCheckUpdate = enabled
        settings.autoCheckUpdate = enabled
        // 重新打开时立刻允许下一次检查，不必等 24 小时节流。
        settings.updateCheckedAtMillis = 0L
        show(if (enabled) "已开启自动更新" else "已关闭自动更新")
    }
    fun checkForUpdate() {
        updateSheetOpen = true
        updateState = UpdateUiState.Checking
        settings.updateCheckedAtMillis = System.currentTimeMillis()
        workScope.launch {
            UpdateChecker.fetchLatest()
                .onSuccess { info ->
                    updatePackage = null
                    updateState = when {
                        info == null -> UpdateUiState.NoRelease
                        info.versionCode <= currentVersion.second -> UpdateUiState.UpToDate(currentVersion.first)
                        else -> UpdateUiState.Available(info)
                    }
                }
                .onFailure {
                    updateState = UpdateUiState.Failed(it.message ?: "检查更新失败，请检查网络后重试")
                }
        }
    }
    fun startUpdateDownload(info: AppUpdateInfo) {
        updateState = UpdateUiState.Downloading(0)
        workScope.launch {
            UpdateChecker.download(activity, info) { progress ->
                // 进度在 IO 线程推进，回主线程再写 Compose 状态。
                activity.runOnUiThread { updateState = UpdateUiState.Downloading(progress) }
            }
                .onSuccess { file ->
                    updatePackage = file
                    updateState = UpdateUiState.Downloaded(info)
                }
                .onFailure {
                    updateState = UpdateUiState.Failed(it.message ?: "下载失败，请稍后重试")
                }
        }
    }
    fun installUpdate() {
        val file = updatePackage ?: return
        when (UpdateChecker.install(activity, file)) {
            InstallOutcome.Started -> Unit
            InstallOutcome.NeedPermission -> show("请在系统页面允许「安装未知应用」，返回后再点安装")
            InstallOutcome.Failed -> show("没能拉起系统安装器，请稍后重试")
        }
    }

    fun persistAgendas(list: List<CustomAgenda>) {        customAgendas = list
        workScope.launch(Dispatchers.IO) {
            CustomAgendaStore.save(activity, list)
            // 今日课程组件也显示当天的日程，增删后立即刷新桌面，不必等下次课表同步。
            runCatching { ScheduleWidgetProvider.refreshAll(activity) }
        }
    }
    fun saveAgenda(agenda: CustomAgenda) {
        val index = customAgendas.indexOfFirst { it.id == agenda.id }
        val next = if (index >= 0) {
            customAgendas.toMutableList().also { it[index] = agenda }
        } else {
            customAgendas + agenda
        }
        persistAgendas(next)
        show("已添加日程")
    }
    fun deleteAgenda(id: String) {
        val next = customAgendas.filterNot { it.id == id }
        if (next.size != customAgendas.size) persistAgendas(next)
    }
    LaunchedEffect(exam.summary) {
        cachedExams = withContext(Dispatchers.IO) { ExamCache.loadAllExams(activity) }
    }
    // 策略页与「当前周次」二级页共用同一套校准流程：写手动周次 → 反推开学日 → 同步 widget。
    fun applyManualWeek(week: Int) {
        settings.setManualAcademicWeek(schedule.termCode, week)
        manualWeekRevision.intValue++
        // 手动指定周次时，用「手动周次 + 当天日期」反推开学日并缓存。
        // 手动路径不受 60 天窗口限制；
        // 但仍校验开学日落在合理月份窗口，防暑假把日期反推到假期里。
        if (week > 0 && schedule.termCode.isNotBlank()) {
            val inferred = xmuTryInferCalendar(
                termCode = schedule.termCode,
                currentWeek = week,
                today = LocalDate.now(),
                maxStartAgeDays = 200L,
            )
            if (inferred != null) {
                schedule.setInferredCalendar(schedule.termCode, inferred)
                show("已设为第 ${week} 周，开学日期已校准")
            } else {
                show(
                    "已设为第 ${week} 周，但日期不在合理开学窗口内，" +
                        "开学后会自动校准（或确认当前周次后重试）",
                )
            }
        } else if (week == 0) {
            // 恢复自动判断：清除该学期的手动校准缓存，
            // 让页面回到官方校历/自动反推，而不是继续用旧的手动结果。
            schedule.removeInferredCalendar(schedule.termCode)
            show("已恢复自动判断周次")
        }
        // 手动校准后同步桌面 Widget，保持与课表页一致
        if (schedule.termCode.isNotBlank()) {
            syncScheduleWidget(
                activity,
                schedule.entries,
                schedule.termCode,
                inferredCalendar = schedule.cache.inferredCalendars[schedule.termCode],
                manualWeek = settings.manualAcademicWeek(schedule.termCode),
            )
        }
    }
    // 启动提醒的唯一入口：首页「启动提醒」按钮与「打开自动签到时自动启动」共用，
    // 避免两处逻辑漂移。
    // 返回是否真的启动了；调用方据此决定提示文案。
    fun startMonitor(toastOnStarted: Boolean = true): Boolean {
        if (monitor.monitorTransitionInProgress || accountTransitionInProgress || !requireLogin()) return false
        requestNotificationPermissionIfNeeded()
        settings.monitorDesired = true
        activity.startForegroundService(Intent(activity, RollcallMonitorService::class.java))
        MonitorControlTileService.requestResync(activity)
        setMonitorRunning(true)
        refreshMonitorHealth()
        if (toastOnStarted) show("签到提醒已开启")
        return true
    }
    // 自动签到的唯一写入口：首页卡片开关与长按图标快捷方式共用，行为不会两处漂移。
    // 自动签到开会自动开签到提醒；提醒关会自动关自动签到（见下方 onReminderChanged 接线）。
    // stopMonitorWhenDisabled 仅快捷方式用，语义是「关自动签到的同时停掉监控」。
    fun applyAutoAnswer(enabled: Boolean, stopMonitorWhenDisabled: Boolean = false) {
        val next = toggleAllAutoAnswer(rollcallSettings, enabled)
        setRollcallSettings(next)
        settings.saveRollcall(next)
        // 长按菜单上的文案跟着翻转（「开启自动签到 / 关闭自动签到」）。
        AppShortcuts.update(activity)
        when {
            enabled -> {
                // 自动签到开自动开提醒；服务没跑则顺带启动，只在启动时提示一次。
                settings.rollcallReminderEnabled = true
                val started = if (!monitorRunning) startMonitor(toastOnStarted = false) else true
                show(if (started) "已开启自动签到 · 已自动开启签到提醒" else "已开启雷达自动处理")
            }
            stopMonitorWhenDisabled && monitorRunning -> {
                show("已关闭自动签到，正在停止签到提醒")
                homeActions.onStopMonitor(monitor.monitorTransitionInProgress, monitor.monitorTransitionId)
            }
            else -> show("已关闭雷达自动处理，仍会保留签到提醒")
        }
    }
    // 长按图标「自动签到」快捷方式：进 App 后按当前状态取反执行。
    // 用序号消费（不是布尔值）：连点同一条快捷方式每次都要生效。
    // consumed 走 rememberSaveable：转屏重建时 intent 里的 extra 仍在，
    // 序号会被重新解析成 1，若 consumed 归零就会把开关再翻一次。
    var consumedAutoToggleSeq by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(autoToggleSeq) {
        if (autoToggleSeq == 0 || autoToggleSeq <= consumedAutoToggleSeq) return@LaunchedEffect
        consumedAutoToggleSeq = autoToggleSeq
        if (!loggedIn) {
            show("请先登录，再开启自动签到")
            return@LaunchedEffect
        }
        val autoOn = rollcallSettings.autoAnswerRadar
        applyAutoAnswer(enabled = !autoOn, stopMonitorWhenDisabled = true)
    }
    val radarCoordinateStore = remember(activity) { RadarCoordinateStore(activity) }
    // 「按当前位置签到」：位置必须是此刻这里，所以每次点击都重新采样，不缓存。
    // 权限沿用课程坐标页那一套（ACCESS_FINE/COARSE 已在清单声明）。
    val locationContext = LocalContext.current
    var gpsPendingRollcallId by remember { mutableStateOf<String?>(null) }
    // 签到测试开关提升到 MainScreen：首页模拟当前签到，前往签到页据此走必定成功的测试逻辑。
    var signInTestMode by remember { mutableStateOf(false) }
    // 签到失败测试开关：开启后测试签到必定失败，用来测失败清空与键盘不收起。
    var signInFailTestMode by remember { mutableStateOf(false) }
    var gpsPendingResult by remember { mutableStateOf<((Boolean, String) -> Unit)?>(null) }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val target = gpsPendingRollcallId
        val resultCb = gpsPendingResult
        gpsPendingRollcallId = null
        gpsPendingResult = null
        if (target == null) return@rememberLauncherForActivityResult
        if (grants.values.none { it }) {
            show("需要定位权限才能按当前位置签到")
            resultCb?.invoke(false, "需要定位权限才能按当前位置签到")
            return@rememberLauncherForActivityResult
        }
        LocationCapture.request(locationContext) { captured ->
            if (captured == null) {
                show("读取当前位置失败，请到窗边或室外重试，或改用已保存的地点")
                resultCb?.invoke(false, "读取当前位置失败，请到窗边或室外重试，或改用已保存的地点")
            } else {
                rollcall.answerManualAsync(
                    rollcallId = target,
                    coordinate = RadarCoordinate(
                        id = "gps:now",
                        courseId = "",
                        courseTitle = "",
                        name = "当前位置",
                        latitude = captured.latitude,
                        longitude = captured.longitude,
                        source = "gps",
                        preferred = false,
                        accuracyMeters = captured.accuracyMeters,
                    ),
                    onResult = resultCb ?: { _, _ -> },
                )
            }
        }
    }
    var coordinateTarget by remember(username, loggedIn) { mutableStateOf<CourseSummary?>(null) }
    val currentSemesterCoordinateCourses = remember(courses, schedule.termCode, schedule.entries) {
        currentTermCoordinateCourses(courses, schedule.termCode, schedule.entries)
    }
    val currentTermCoordinateTarget = remember(coordinateTarget, currentSemesterCoordinateCourses) {
        coordinateTarget?.let { target ->
            currentSemesterCoordinateCourses.firstOrNull { course ->
                (course.id.isNotBlank() && course.id == target.id) ||
                    normalizeCourseTitle(course.title) == normalizeCourseTitle(target.title)
            }
        }
    }

    // 桌面小卡片 pin 结果延时校验（批次四·两段重复 postDelayed 合并 + 可取消化）：
    // 3 秒后 widget 实例数未增加即判定失败并触发对应回退引导。
    // 原实现用裸 Handler.postDelayed，不随组合销毁取消——切页/退出后定时器
    // 仍会命中并弹引导；改走 workScope 协程随组合销毁自动取消。
    fun verifyPinAdded(onPinFailed: () -> Unit) {
        val provider = ComponentName(activity, ScheduleWidgetProvider::class.java)
        val before = AppWidgetManager.getInstance(activity)
            .getAppWidgetIds(provider).size
        workScope.launch {
            delay(3000)
            val after = AppWidgetManager.getInstance(activity)
                .getAppWidgetIds(provider).size
            if (after <= before) onPinFailed()
        }
    }

    XmuMobileTheme(themeMode = themeMode) {
        // 课件统一写公共「下载/xmu助手plus」（与长图、证明 PDF 同目录），不需要授权目录。
        // 「打开下载目录」让系统文件管理器定位到主存储的 Download 目录；
        // 部分文件管理器不响应这个 Intent，给出可照抄的路径兜底提示。
        fun openCoursewareDownloadDirectory() {
            if (CoursewareStorage.openFolder(activity)) return
            show("请在文件管理器里进入：${CoursewareStorage.describe()}")
        }
        // 网站页的 WebView 换成带窗口令牌的上下文后，网页输入框调起输入法会让
        // Compose 的 ime insets 变可见；v373 下该 insets 不参与分发，底栏始终显示。
        // 这里让网站页维持 v373 口径，避免键盘弹起瞬间底栏消失。
        val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0 && page != Page.WEBSITES
        val dark = LocalXmuDarkTheme.current
        DisposableEffect(activity, dark) {
            val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
            activity.enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            onDispose { }
        }
        AppBackNavigation(page, backTarget, onSelected = { target ->
            // 网站页（-1 屏）按返回不回首页：退回桌面（任务转后台），与「从 -1 屏退出」一致。
            if (page == Page.WEBSITES) activity.moveTaskToBack(true) else onModuleEntered(target)
        })
        // 外层用 surface（白）承接系统状态栏/导航栏区域，
        // 内容区的浅蓝白背景改为画在 safeDrawingPadding() 之后（只覆盖安全区内部）。
        // 之前 background 画在 safeDrawingPadding() 之前，把底部手势条/三键区域也刷成
        // 浅蓝白，看起来像「底部导航栏没铺满白色」。
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // safeDrawingPadding() 含 IME：键盘一弹整个根容器连底栏一起被抬高。
                    // 这里只吃系统栏 + 刘海，IME 由各页按需追加（网站页永不追加）。
                    .windowInsetsPadding(
                        WindowInsets.systemBars.union(WindowInsets.displayCutout),
                    )
                    // 网站页自己给底栏留固定高度；吃全局 imePadding 会让这块留白随输入法上抬。
                    .then(if (page == Page.WEBSITES) Modifier else Modifier.imePadding())
                    .background(MaterialTheme.colorScheme.background),
            ) {
                // 底部提示的「值」先算好，但渲染移到本 Box 末尾的覆盖层，
                // 不再作为 Column 的普通子项参与高度计算（否则 toast 一出现就压矮
                // 内容区，课件页右下角的「下载」悬浮键会被顶上去）。
                // 单条优先级：警告类 toast > 进行中 busy > 后台成绩刷新。
                val toastSubstringWarning = toast.contains("失败") || toast.contains("请先")
                val activeToast: String = when {
                    toast.isNotBlank() -> toast
                    busy.isNotBlank() -> busy
                    // 跨页不残留「正在刷新成绩」：仅成绩页计入其 loading
                    scores.loading && page == Page.SCORES -> "正在刷新成绩"
                    else -> ""
                }
                val activeSeverity = when {
                    toast.isNotBlank() && toastSeverity != ToastSeverity.INFO -> toastSeverity
                    toast.isNotBlank() && toastSubstringWarning -> ToastSeverity.WARNING
                    else -> ToastSeverity.INFO
                }
                // 扫码页是全屏相机，标题栏与底栏都让位；页面自己画顶栏。
                // 网站页按用户口径也要整条标题栏（「网站」）消失，WebView 铺满；
                // 底栏不受影响（-1 屏仍靠底栏网站键进入）。
                // 签到页改成底部弹窗：顶栏大标题与底栏一并让位，底层只留空白背景。
                val fullBleed = page == Page.QR_SCAN || page == Page.WEBSITES || page == Page.ROLLCALL
                // 顶栏改成覆盖层后，留白必须落在「滚动内容」里，不能落在外层 Column：
                // 外层留白会把滚动视口整个切到顶栏下方，内容永远滚不到顶栏底下，
                // 于是 91% 白底下什么都没有，看起来还是不透明。
                val headerTopInset = brandHeaderHeight(0f) + 10.dp
                val primaryScrollPage = page == Page.HOME || primaryDestinations.any { it.page == page }
                val outerTopPadding = when {
                    // 状态栏下沿不再留 6dp：那 6dp 露出的正是根 Box 的浅蓝 background，
                    // 夹在状态栏纯白和卡片之间形成一条淡蓝硬边（顶栏 fade 到 0 后尤其明显）。
                    // 一级页内容直接贴状态栏下沿，淡蓝带随之消失。
                    fullBleed || primaryScrollPage -> 0.dp
                    else -> headerTopInset
                }
                // 不再给整个 Column 加水平内边距或 760dp 宽度上限，
                // 否则底部导航栏永远左右留白、宽屏还会居中收窄。
                // 水平 13dp 内边距下放到内容区／提示条两个子项，底栏保持铺满。
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        // 去掉底部 6dp，让底栏直接贴到安全区底，
                        // 与下方白色系统导航条区域连成完整一块。
                        .padding(top = outerTopPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = if (fullBleed) 0.dp else 13.dp),
                    ) {
                        PageStateHost(page = page, owner = if (loggedIn) username else "") {
                        when (page) {
                            // 课表页自带滚动容器 + 右下角悬浮缩放面板，
                            // 必须放在共享 verticalScroll 之外，否则面板会随内容滚走。
                            Page.SCHEDULE -> key(page) {
                                SchedulePage(
                                    entries = schedule.entries,
                                    termCode = schedule.termCode,
                                    updatedAtMillis = schedule.updatedAtMillis,
                                    loading = schedule.loading,
                                    refreshError = schedule.refreshError,
                                    loggedIn = loggedIn,
                                    onRefresh = { schedule.refresh() },
                                    inferredCalendar = schedule.cache.inferredCalendars[schedule.termCode],
                                    // 学期切换或设置页校准后重读，避免课表继续显示旧周次。
                                    manualWeek = remember(schedule.termCode, manualWeekRevision.intValue) {
                                        settings.manualAcademicWeek(schedule.termCode)
                                    },
                                    // 缩放条靠它决定要不要临时上让提示条。
                                    toastVisible = activeToast.isNotBlank(),
                                    // 底栏「课表」键当页再次点击 → 周课表/日程互换。
                                    viewToggleSeq = scheduleViewToggle.intValue,
                                    // 考试并入课表（抓取 + 自定义）。
                                    examEntries = cachedExams,
                                    customExamEntries = exam.customExams,
                                    // 作业截止并入日程（只读，数据来自作业页的同一份状态）。
                                    homeworkItems = homework.items,
                                    onOpenHomework = { onModuleEntered(Page.HOMEWORK) },
                                    // 自定义日程也同样落到日程视图（四类条目之一）。
                                    customAgendaEntries = customAgendas,
                                    // 日程卡上的「编辑」直接复用首页那套保存/删除。
                                    onSaveAgenda = ::saveAgenda,
                                    onDeleteAgenda = ::deleteAgenda,
                                    // 桌面小组件点开时落到指定视图。
                                    requestedView = scheduleViewRequest,
                                    requestedViewSeq = scheduleViewRequestSeq,
                                    // 课表页顶部「第N周 · 本周」点击 → 设置 - 当前周次内页。
                                    onOpenManualWeek = { onModuleEntered(Page.CURRENT_WEEK) },
                                    // 顶部留白放在课表自己的滚动内容里，内容才能从顶栏下面滚过。
                                    contentTopPadding = headerTopInset,
                                    onScrollProgress = { headerProgress.floatValue = it },
                                    show = show,
                                )
                            }
                            Page.WEBSITES -> key(page) {
                                WebSitesPage(
                                    appUsername = username,
                                    appPassword = password,
                                    appLoggedIn = loggedIn,
                                    rememberPassword = settings.rememberAccounts,
                                    savedAccounts = savedAccountsForHome,
                                    refreshSeq = webRefreshSeq,
                                    requestedUrl = webOpenUrl,
                                    requestedSeq = webOpenSeq,
                                    evalEntrySeq = evalOpenSeq,
                                    reenterSeq = webReenterSeq,
                                    show = show,
                                )
                            }
                            Page.QR_SCAN -> QrScanPage(
                                onBack = { onModuleEntered(Page.ROLLCALL) },
                                submit = { rollcallId, data -> rollcall.answerQrByScan(rollcallId, data) },
                            )
                            Page.ROLLCALL -> RollcallAnswerPage(
                                events = rollcall.events,
                                loading = rollcall.loading,
                                refreshError = rollcall.refreshError,
                                updatedAtMillis = rollcall.updatedAtMillis,
                                accountId = username,
                                savedAccounts = savedAccountsForHome,
                                coordinateStore = radarCoordinateStore,
                                onAnswerNumber = { rollcallId, code, cb ->
                                    rollcall.answerManualAsync(rollcallId, code = code, onResult = cb)
                                },
                                onAnswerGps = { rollcallId, cb ->
                                    if (LocationCapture.hasPermission(locationContext)) {
                                        LocationCapture.request(locationContext) { captured ->
                                            if (captured == null) {
                                                show("读取当前位置失败，请到窗边或室外重试，或改用已保存的地点")
                                                cb(false, "读取当前位置失败，请到窗边或室外重试，或改用已保存的地点")
                                            } else {
                                                rollcall.answerManualAsync(
                                                    rollcallId = rollcallId,
                                                    coordinate = RadarCoordinate(
                                                        id = "gps:now",
                                                        courseId = "",
                                                        courseTitle = "",
                                                        name = "当前位置",
                                                        latitude = captured.latitude,
                                                        longitude = captured.longitude,
                                                        source = "gps",
                                                        preferred = false,
                                                        accuracyMeters = captured.accuracyMeters,
                                                    ),
                                                    onResult = cb,
                                                )
                                            }
                                        }
                                    } else {
                                        gpsPendingRollcallId = rollcallId
                                        gpsPendingResult = cb
                                        locationPermissionLauncher.launch(
                                            arrayOf(
                                                android.Manifest.permission.ACCESS_FINE_LOCATION,
                                                android.Manifest.permission.ACCESS_COARSE_LOCATION,
                                            ),
                                        )
                                    }
                                },
                                onAnswerStored = { rollcallId, cb ->
                                    val event = rollcall.events.firstOrNull { it.id == rollcallId }
                                    val preferred = event?.let {
                                        radarCoordinateStore.preferredFor(it.courseId, it.courseTitle)
                                    }
                                    if (preferred == null) {
                                        show("本课程还没有保存地点，请先在「坐标管理」里添加")
                                        cb(false, "本课程还没有保存地点，请先在「坐标管理」里添加")
                                    } else {
                                        rollcall.answerManualAsync(rollcallId, coordinate = preferred, onResult = cb)
                                    }
                                },
                                onRefresh = { silent ->
                                    // 页底刷新一键刷两块（独立互斥门，可并行）；
                                    // 自动刷新走静默：不弹「暂未检测到签到」，也不刷历史。
                                    rollcall.refresh(showFeedback = !silent)
                                    if (!silent) rollcall.refreshHistory()
                                },
                                show = show,
                                testMode = signInTestMode,
                                failTestMode = signInFailTestMode,
                                onBack = { onModuleEntered(backTarget) },
                            )
                            Page.ROLLCALL_HISTORY -> {
                                // 每次进入历史签到页：先显示时间门内的缓存，再向前拉最近 20 条（首批 7 条核实后上屏，其余逐条核实）。
                                // 以登录态为 key：冷启动直接恢复到本页时，登录就绪后同样触发。
                                LaunchedEffect(loggedIn) { if (loggedIn) rollcall.ensureHistoryLoaded() }
                                RollcallHistoryPage(
                                    historyItems = rollcall.historyItems,
                                    historyLoading = rollcall.historyLoading,
                                    historyMoreLoading = rollcall.historyMoreLoading,
                                    historyError = rollcall.historyError,
                                    historyUpdatedAtMillis = rollcall.historyUpdatedAtMillis,
                                    loggedIn = loggedIn,
                                    coordinateStore = radarCoordinateStore,
                                    onManageCoordinates = { courseId, courseTitle ->
                                        coordinateTarget = CourseSummary(courseId, courseTitle)
                                        onModuleEntered(Page.COURSE_LOCATION)
                                    },
                                    onRefresh = { rollcall.refreshHistory() },
                                    show = show,
                                )
                            }
                            Page.COURSE_LOCATION -> CourseCoordinatePage(
                                courses = currentSemesterCoordinateCourses,
                                initialCourse = currentTermCoordinateTarget,
                                store = radarCoordinateStore,
                                show = show,
                                onCourseSelected = { coordinateTarget = it },
                                onAddPlace = { onModuleEntered(Page.ADD_PLACE) },
                                onCapture = { onModuleEntered(Page.ON_SITE_CAPTURE) },
                            )
                            Page.ADD_PLACE -> AddRadarPlacePage(
                                courses = currentSemesterCoordinateCourses,
                                initialCourse = currentTermCoordinateTarget,
                                store = radarCoordinateStore,
                                show = show,
                                onSaved = { onModuleEntered(Page.COURSE_LOCATION) },
                                onCapture = { onModuleEntered(Page.ON_SITE_CAPTURE) },
                            )
                            Page.ON_SITE_CAPTURE -> OnsiteRadarCapturePage(
                                courses = currentSemesterCoordinateCourses,
                                initialCourse = currentTermCoordinateTarget,
                                store = radarCoordinateStore,
                                show = show,
                                onSaved = { onModuleEntered(Page.COURSE_LOCATION) },
                            )
                            Page.SCORES -> ScorePage(
                                records = scores.scoreRecords,
                                loading = scores.loading,
                                refreshError = scores.refreshError,
                                loggedIn = loggedIn,
                                updatedAtMillis = scores.updatedAtMillis,
                                onRefresh = { scores.refresh() },
                                onShareScore = { scores.shareLongImage() },
                                rankLabel = scores.ranking.label,
                                overallRank = scores.ranking.overallPosition,
                                onOpenRank = { onModuleEntered(Page.RANKING) },
                            )
                            Page.RANKING -> RankPage(scores.ranking) { onModuleEntered(Page.SCORES) }
                            Page.EXAMS -> ExamPreviewPage(
                                summary = exam.summary,
                                validTerms = exam.validTerms,
                                selectedTerm = exam.selectedTerm,
                                loading = exam.loading,
                                refreshError = exam.refreshError,
                                loggedIn = loggedIn,
                                onSelectTerm = exam::selectTerm,
                                onRefresh = exam::refresh,
                                // 自定义考试（手动输入）与抓取项分开展示、可增删改。
                                customExams = exam.customExams,
                                onSaveCustom = exam::saveCustomExam,
                                onDeleteCustom = { exam.deleteCustomExam(it.id) },
                                // 节次选择用的真实作息时间（来自本学期课表）。
                                scheduleEntries = schedule.entries,
                            )
                            Page.COURSEWARE -> {
                                // 进入课件页后预取各课程课件数目（缓存优先，并发 4，失败静默）。
                                LaunchedEffect(courses, loggedIn) {
                                    if (loggedIn && courses.isNotEmpty()) courseware.prefetchAll(courses)
                                }
                                CoursewarePreviewPage(
                                courses = courses,
                                selectedCourseIds = selectedCourseIds.toSet(),
                                coursewareItems = courseware.coursewareItems,
                                selectedIds = courseware.selectedCoursewareIds,
                                onRefreshCourses = onRefreshCourses,
                                onCoursesSelected = { ids ->
                                    val added = ids - selectedCourseIds.toSet()
                                    setSelectedCourseIds(ids.toList())
                                    courseware.setActiveCourses(ids)
                                    // 新勾选的课程才发起读取；缓存新鲜时 load 内部直接返回。
                                    added.forEach { id ->
                                        courses.firstOrNull { it.id == id }?.let { course -> courseware.load(course) }
                                    }
                                },
                                onToggle = courseware::toggleSelected,
                                onSelectAll = courseware::toggleSelectAll,
                                onDownload = courseware::downloadSelected,
                                onRefreshCourseware = {
                                    val targets = courses.filter { it.id in selectedCourseIds }
                                    if (targets.isEmpty()) show("请先选择课程")
                                    else targets.forEach { courseware.load(it, forceRefresh = true) }
                                },
                                onOpenPlatform = courseware::openSelected,
                                toastVisible = activeToast.isNotBlank(),
                                show = show,
                                downloadProgress = courseware.coursewareDownloadProgress,
                                coursesLoading = coursesLoading,
                                coursesRefreshError = coursesRefreshError,
                                coursewareLoading = courseware.loadingIds.any { it in selectedCourseIds },
                                coursewareRefreshError = courseware.refreshErrors
                                    .filterKeys { it in selectedCourseIds }
                                    .values
                                    .filter(String::isNotBlank)
                                    .joinToString("；"),
                                loggedIn = loggedIn,
                                coursewareCounts = courseware.coursewareCountsByCourse,
                                itemsForCourse = courseware::itemsForCourse,
                                prefetchRemaining = courseware.prefetchRemaining,
                                downloadUiState = courseware.downloadUiState,
                                downloadDirectoryPath = courseware.downloadDirectoryPath,
                                downloadDirectoryAbsolutePath = courseware.downloadDirectoryAbsolutePath,
                                onOpenDownloadDirectory = { openCoursewareDownloadDirectory() },
                                onRetryFailed = courseware::retryFailed,
                                onCheckLocalFiles = courseware::checkLocalFiles,
                                onCancelDownload = courseware::cancelDownloads,
                                missingLocalIds = courseware.missingLocalIds,
                            )
                            }
                            // 当前周次是「整页布局」（内容区 weight + 固定底部确定/取消），
                            // 放进外层共享 verticalScroll 后 weight 子项高度被算成 0，整页内容消失。
                            // 与课表页同理，移到滚动容器之外，自己吃满高度。
                            Page.CURRENT_WEEK -> ManualWeekPage(
                                termCode = schedule.termCode,
                                // 滚轮上限固定 20 周
                                totalWeeks = maxOf(
                                    schedule.cache.inferredCalendars[schedule.termCode]?.totalWeeks
                                        ?: xmuAcademicCalendarForTerm(schedule.termCode)?.totalWeeks ?: 19,
                                    20,
                                ),
                                autoWeek = xmuAcademicWeekFor(
                                    xmuAcademicCalendarForTerm(schedule.termCode),
                                    LocalDate.now(),
                                ).week,
                                currentManualWeek = settings.manualAcademicWeek(schedule.termCode),
                                onSet = { week -> applyManualWeek(week) },
                                // 返回按进入来源回（课表进→回课表，设置进→回设置），
                                // 不再固定回「策略」，否则从课表点进来的用户会被丢到设置页。
                                onBack = { onModuleEntered(backTarget) },
                            )
                            else -> key(page) {
                                // 每页独立滚动状态：共享同一 ScrollState 会让切页后
                                // 继承上一页的滚动位置（教程滚到底，首页/课表跟着从底部开始）。
                                // rememberSaveable(saver = ScrollState.Saver)：转屏后保留滚动位置。
                                val pageScrollState = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
                                val isPrimary = page == Page.HOME || primaryDestinations.any { it.page == page }
                                if (isPrimary) {
                                    LaunchedEffect(pageScrollState) {
                                        snapshotFlow { pageScrollState.value }.collect { offset ->
                                            headerProgress.floatValue = (offset / 240f).coerceIn(0f, 1f)
                                        }
                                    }
                                }
                                // 首页滚动状态注册到外层 —— 底栏「首页」键当页再次点击
                                // 时由 onReselect 滚到底部；离开首页后引用失效也无碍（仅首页用）。
                                if (page == Page.HOME) {
                                    SideEffect { homeScrollState = pageScrollState }
                                }
                                // 一级页二段式下拉刷新：一段松手回弹，拉过二段阈值松手才真实刷新。
                                val pullRefreshing = when (page) {
                                    Page.HOMEWORK -> homework.loading
                                    Page.HOME -> rollcall.loading || rollcall.historyLoading ||
                                        busy == BusyStates.CHECKING_LOGIN_STATE
                                    Page.MORE -> schedule.loading || courseState.coursesLoading ||
                                        courseware.batchRefreshing || exam.loading || rollcall.loading ||
                                        rollcall.historyLoading || homework.loading || scores.loading ||
                                        scores.ranking.batchRunning
                                    else -> schedule.loading || courseState.coursesLoading ||
                                        courseware.batchRefreshing || rollcall.loading || exam.loading ||
                                        scores.loading || homework.loading
                                }
                                val pullState = rememberTwoStagePullRefresh(
                                    refreshing = pullRefreshing,
                                    canPull = { pageScrollState.value <= 0 },
                                ) {
                                    when (page) {
                                        Page.HOMEWORK -> homework.refresh()
                                        Page.MORE -> {
                                            schedule.refresh()
                                            onRefreshCourses()
                                            courseware.refreshAll(courseState.courses)
                                            exam.refresh()
                                            rollcall.refresh(showFeedback = false)
                                            rollcall.refreshHistory()
                                            homework.refresh()
                                            scores.refreshScoresAndRanks()
                                        }
                                        // 首页下拉只刷新签到（其他模块各有自己的刷新入口）。
                                        else -> onHomeRefresh()
                                    }
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(if (isPrimary) Modifier.twoStagePull(pullState) else Modifier)
                                        .verticalScroll(pageScrollState)
                                        // 一级页的顶栏留白放在滚动内容里：视口仍从屏幕顶部开始，
                                        // 内容上滚时才会从 91% 白的顶栏下面穿过。
                                        .padding(top = if (isPrimary) headerTopInset else 0.dp)
                                        // 滚动视口会裁掉最后一张卡底部溢出的阴影/圆角，
                                        // 统一补底部留白，所有走这个容器的页面一起修好。
                                        // 底栏浮在内容之上：留出栏高 + 4dp，最后一张卡才停在栏顶之上，
                                        // 滚动中又会从栏下穿过（半透明渐变就是为这个准备的）。
                                        .padding(bottom = PageBottomPadding),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    // 刷新情况：同一批一起取的数据合并成一行。课表、课程列表与课件
                                    // 是同一次登录后连着的三条请求（课表→课程→课件），考试是独立一批，
                                    // 所以拆成「课表与课件」「考试安排」两行，而不是按功能名硬凑。
                                    fun refreshStatusGroup(
                                        key: String,
                                        currentMillis: Long,
                                        icon: Int,
                                        title: String,
                                        error: String,
                                        onRefresh: (() -> Unit)?,
                                        refreshing: Boolean,
                                        failed: Boolean = false,
                                    ): RefreshStatusGroup = RefreshStatusGroup(
                                        icon = icon,
                                        title = title,
                                        // 说明行取跨启动保留的最近时间；徽章只看本次登录。
                                        updatedAtMillis = maxOf(currentMillis, settings.refreshHistoryMillis(key)),
                                        sessionUpdatedAtMillis = if (currentMillis >= sessionStartMillis) currentMillis else 0L,
                                        error = error,
                                        failed = failed,
                                        onRefresh = onRefresh,
                                        refreshing = refreshing,
                                    )

                                    fun refreshStatusGroups(): List<RefreshStatusGroup> = listOf(
                                        refreshStatusGroup(
                                            key = "课表与课件",
                                            currentMillis = maxOf(
                                                schedule.updatedAtMillis,
                                                coursesUpdatedAtMillis,
                                                coursewareUpdatedAtMillis,
                                            ),
                                            icon = R.drawable.ic_nav_calendar,
                                            title = "课表与课件",
                                            error = schedule.refreshError
                                                .ifBlank { courseState.coursesRefreshError }
                                                .ifBlank { courseware.refreshErrors.values.firstOrNull().orEmpty() },
                                            onRefresh = {
                                                schedule.refresh()
                                                onRefreshCourses()
                                                courseware.refreshAll(courseState.courses)
                                            },
                                            refreshing = schedule.loading ||
                                                courseState.coursesLoading ||
                                                courseware.batchRefreshing,
                                            failed = schedule.lastRefreshFailed,
                                        ),
                                        refreshStatusGroup(
                                            key = "考试安排",
                                            currentMillis = exam.updatedAtMillis,
                                            icon = R.drawable.ic_nav_calendar,
                                            title = "考试安排",
                                            error = exam.refreshError,
                                            onRefresh = { exam.refresh() },
                                            refreshing = exam.loading,
                                        ),
                                        refreshStatusGroup(
                                            key = "签到与历史签到",
                                            currentMillis = maxOf(rollcall.updatedAtMillis, rollcall.historyUpdatedAtMillis),
                                            icon = R.drawable.ic_nav_check,
                                            title = "签到与历史签到",
                                            error = rollcall.refreshError.ifBlank { rollcall.historyError },
                                            onRefresh = { rollcall.refresh(showFeedback = false); rollcall.refreshHistory() },
                                            refreshing = rollcall.loading,
                                        ),
                                        refreshStatusGroup(
                                            key = "作业",
                                            currentMillis = homework.updatedAtMillis,
                                            icon = R.drawable.ic_nav_folder,
                                            title = "作业",
                                            error = homework.error,
                                            onRefresh = { homework.refresh() },
                                            refreshing = homework.loading,
                                        ),
                                        refreshStatusGroup(
                                            key = "成绩排名",
                                            currentMillis = maxOf(scores.updatedAtMillis, scores.ranking.updatedAtMillis),
                                            icon = R.drawable.ic_nav_scores,
                                            title = "成绩排名",
                                            error = scores.refreshError.ifBlank { scores.ranking.batchError },
                                            // 先刷成绩，再按每档 30 秒间隔逐个范围计算并缓存排名。
                                            onRefresh = { scores.refreshScoresAndRanks() },
                                            refreshing = scores.loading || scores.ranking.batchRunning,
                                        ),
                                    )
                                    // 成功时间写进跨启动记录：缓存里已有的旧时间也会补记，
                                    // 这样下次启动即使还没刷新，说明行也能显示「更新于 …」。
                                    LaunchedEffect(
                                        schedule.updatedAtMillis,
                                        coursesUpdatedAtMillis,
                                        coursewareUpdatedAtMillis,
                                        exam.updatedAtMillis,
                                        rollcall.updatedAtMillis,
                                        rollcall.historyUpdatedAtMillis,
                                        homework.updatedAtMillis,
                                        scores.updatedAtMillis,
                                        scores.ranking.updatedAtMillis,
                                    ) {
                                        settings.recordRefreshHistory(
                                            "课表与课件",
                                            maxOf(schedule.updatedAtMillis, coursesUpdatedAtMillis, coursewareUpdatedAtMillis),
                                        )
                                        settings.recordRefreshHistory("考试安排", exam.updatedAtMillis)
                                        settings.recordRefreshHistory(
                                            "签到与历史签到",
                                            maxOf(rollcall.updatedAtMillis, rollcall.historyUpdatedAtMillis),
                                        )
                                        settings.recordRefreshHistory("作业", homework.updatedAtMillis)
                                        settings.recordRefreshHistory(
                                            "成绩排名",
                                            maxOf(scores.updatedAtMillis, scores.ranking.updatedAtMillis),
                                        )
                                    }
                                    // 清除本机自定义数据：只清手工改动，随后重建桌面卡片。
                                    fun clearLocalData() {
                                        workScope.launch {
                                            clearLocalModifications(activity, exam)
                                            // 内存里的日程一起清，否则首页还挂着刚删掉的条数。
                                            customAgendas = emptyList()
                                            withContext(Dispatchers.Main) { show("已清除本机自定义数据，课表与桌面卡片已更新") }
                                        }
                                    }
                                    // 关于页的 GitHub / Issues 走系统浏览器。
                                    fun openExternal(url: String) {
                                        runCatching {
                                            activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                                        }.onFailure { show("没有可用的浏览器打开该链接") }
                                    }
                                    if (isPrimary) TwoStagePullIndicator(pullState)
                                    when (page) {
                                        Page.MORE -> ProfilePage(
                                            loggedIn = loggedIn,
                                            accountDetail = if (loggedIn) {
                                                username.ifBlank { "已登录" }
                                            } else {
                                                "点击填写学号密码"
                                            },
                                            accountName = username,
                                            accountTermLabel = accountTermLabel,
                                            accountWeekLabel = accountWeekLabel,
                                            onOpenAccountDetail = { onModuleEntered(Page.ACCOUNT) },
                                            savedAccounts = savedAccountsForHome,
                                            onSwitchAccountDirect = { account, secret ->
                                                homeActions.onLogin(account, secret, accountTransitionInProgress, monitor.monitorTransitionId, skipPermissionCheck = true)
                                            },
                                            themeMode = themeMode,
                                            onThemeModeChanged = { mode ->
                                                setThemeMode(mode)
                                                settings.themeMode = mode
                                                runCatching { redrawScheduleWidgetsForTheme(activity) }
                                                show("外观已更新")
                                            },
                                            privacyMode = PrivacyModeState.enabled,
                                            settings = settings,
                                            onPrivacyModeChanged = { enabled ->
                                                settings.privacyMode = enabled
                                                PrivacyModeState.set(enabled)
                                                show(if (enabled) "隐私模式已开启" else "隐私模式已关闭")
                                            },
                                            refreshGroups = refreshStatusGroups(),
                                            onAddWidget = {
                                                if (knownPinBlockedOem(activity)) {
                                                    setWidgetGuideOpen(true)
                                                } else if (needsShortcutPermission(activity)) {
                                                    if (requestScheduleWidget(activity)) {
                                                        show("已请求添加桌面小卡片，请按系统提示确认…")
                                                        verifyPinAdded { setWidgetPermissionGuideOpen(true) }
                                                    } else {
                                                        setWidgetPermissionGuideOpen(true)
                                                    }
                                                } else if (requestScheduleWidget(activity)) {
                                                    show("已请求添加桌面小卡片，请按系统提示确认…")
                                                    verifyPinAdded { setWidgetPermissionGuideOpen(true) }
                                                } else {
                                                    setWidgetGuideOpen(true)
                                                }
                                            },
                                            onAddWeekWidget = {
                                                if (ScheduleWeekWidgetProvider.requestPin(activity)) {
                                                    show("已请求添加周课表小部件，请按系统提示确认…")
                                                } else {
                                                    show("请长按桌面 → 小部件 → 虾大助手Plus，手动添加周课表")
                                                }
                                            },
                                            onSelected = onModuleEntered,
                                            onOpenTutorialSteps = { onModuleEntered(Page.TUTORIAL_STEPS) },
                                            onOpenTutorialFeatures = { onModuleEntered(Page.TUTORIAL_FEATURES) },
                                        )
                                        Page.ABOUT -> AboutPage(
                                            versionName = currentVersion.first.ifBlank { "1.3" },
                                            versionCode = currentVersion.second.toInt(),
                                            onCheckUpdate = { checkForUpdate() },
                                            onOpenStorage = {
                                                if (!CoursewareStorage.openFolder(activity)) {
                                                    show("请在文件管理器里进入：${CoursewareStorage.describe()}")
                                                }
                                            },
                                            onClearLocalData = { clearLocalData() },
                                            onOpenGithub = { openExternal(GITHUB_PROJECT_URL) },
                                            onOpenEnvironmentCheck = { onModuleEntered(Page.TUTORIAL_CHECK) },
                                            onOpenFaq = { onModuleEntered(Page.TUTORIAL_FAQ) },
                                            onFeedback = { openExternal("$GITHUB_PROJECT_URL/issues") },
                                            signInTestEnabled = signInTestMode,
                                            onSignInTestChanged = { signInTestMode = it; if (!it) signInFailTestMode = false },
                                            signInFailTestEnabled = signInFailTestMode,
                                            onSignInFailTestChanged = { signInFailTestMode = it },
                                        )
                                        Page.ACCOUNT -> AccountPage(
                                            username = username,
                                            password = password,
                                            loggedIn = loggedIn,
                                            accountTransitionInProgress = accountTransitionInProgress,
                                            savedAccounts = savedAccountsForHome,
                                            rememberAccounts = settings.rememberAccounts,
                                            onRememberAccountsChanged = { enabled ->
                                                settings.rememberAccounts = enabled
                                                show(if (enabled) "已开启记住账号密码（仅本机）" else "已关闭并清除已存账号")
                                            },
                                            onUsername = setUsername,
                                            onPassword = setPassword,
                                            onLogin = { homeActions.onLogin(
                                                username,
                                                password,
                                                accountTransitionInProgress,
                                                monitor.monitorTransitionId,
                                                skipPermissionCheck = savedAccountsForHome.any {
                                                    it.first == username && it.second == password
                                                },
                                            ) },
                                            onLogout = { homeActions.onLogout(accountTransitionInProgress) },
                                            onSwitchAccount = { account, secret ->
                                                homeActions.onLogin(account, secret, accountTransitionInProgress, monitor.monitorTransitionId, skipPermissionCheck = true)
                                            },
                                            onRemoveAccount = { account ->
                                                settings.removeSavedAccount(account)
                                                savedAccountsRevision++
                                                show("已移除该账号")
                                            },
                                            onAddAccount = { account, secret ->
                                                settings.addSavedAccount(account, secret)
                                                savedAccountsRevision++
                                                show("已保存并正在登录该账号")
                                            },
                                            onEditAccount = { old, account, secret ->
                                                settings.updateSavedAccount(old, account, secret)
                                                // 改的正是当前登录账号：同步内存凭据，下次登录用新密码。
                                                if (old == username) {
                                                    setUsername(account)
                                                    setPassword(secret)
                                                }
                                                savedAccountsRevision++
                                                show("已更新该账号")
                                            },
                                            networkReachable = networkReachable,
                                        )
                                        Page.HOMEWORK -> HomeworkPage(
                                            state = homework,
                                            loggedIn = loggedIn,
                                            refreshSeq = homeworkRefreshSeq,
                                            onOpenProfile = { onModuleEntered(Page.MORE) },
                                            onOpenCourseware = { onModuleEntered(Page.COURSEWARE) },
                                            onOpenExam = { courseId, examId ->
                                                webOpenUrl =
                                                    "https://lnt.xmu.edu.cn/course/$courseId/exam/$examId/info"
                                                webOpenSeq += 1
                                                homeworkRefreshSeq += 1
                                                onModuleEntered(Page.WEBSITES)
                                            },
                                            scheduleEntries = schedule.entries,
                                        )
                                        Page.CAMPUS_MAP -> CampusMapPage(
                                            onOpenCourseLocation = { onModuleEntered(Page.COURSE_LOCATION) },
                                        )
                                        Page.REFRESH_STATUS -> RefreshStatusPage(
                                            groups = refreshStatusGroups(),
                                        )
                                        Page.NOTIFICATION -> NotificationSettingsPreviewPage(
                                            settings,
                                            notificationSettings,
                                            onTest = testNotifications,
                                        ) {
                                            // 改为自动保存，不再弹「通知设置已保存」提示。
                                            onNotificationSettingsSaved(it)
                                        }
                                        Page.TUTORIAL_CHECK -> TutorialCheckPage(
                                            onRequestNotificationPermission = requestNotificationPermissionIfNeeded,
                                            onRequestAuditPermission = requestAuditPermission,
                                        )
                                        Page.TUTORIAL_STEPS -> TutorialStepsPage(
                                            navigate = { onModuleEntered(Page.fromId(it) ?: Page.HOME) },
                                        )
                                        Page.TUTORIAL_FEATURES -> TutorialFeaturesPage()
                                        Page.TUTORIAL_FAQ -> TutorialFaqPage()
                                        Page.SETTINGS -> StrategyPreviewPage(
                                            settings,
                                            schedule.termCode,
                                            onSaved = {
                                                setRollcallSettings(it)
                                                show("设置已保存")
                                            },
                                            examReminder = examReminder,
                                            onExamReminderChanged = onExamReminderChanged,
                                            onOpenExamAlarmSettings = onOpenExamAlarmSettings,
                                            onOpenFullScreenSettings = onOpenFullScreenSettings,
                                            onOpenExamReminderTime = { onModuleEntered(Page.EXAM_REMINDER_TIME) },
                                            onOpenManualWeek = { onModuleEntered(Page.CURRENT_WEEK) },
                                            onOpenCourseCoordinates = { onModuleEntered(Page.COURSE_LOCATION) },
                                            onOpenAutoSignInStrategy = { onModuleEntered(Page.AUTO_ANSWER) },
                                            onReminderChanged = { on ->
                                                settings.rollcallReminderEnabled = on
                                                if (on) {
                                                    show("已开启签到提醒")
                                                } else {
                                                    val autoOn = rollcallSettings.autoAnswerRadar
                                                    if (autoOn) {
                                                        val next = toggleAllAutoAnswer(rollcallSettings, false)
                                                        setRollcallSettings(next)
                                                        settings.saveRollcall(next)
                                                        AppShortcuts.update(activity)
                                                    }
                                                    if (monitorRunning) {
                                                        homeActions.onStopMonitor(
                                                            monitor.monitorTransitionInProgress,
                                                            monitor.monitorTransitionId,
                                                        )
                                                    }
                                                    show(if (autoOn) "已关闭签到提醒 · 已自动关闭自动签到" else "已关闭签到提醒")
                                                }
                                            },
                                        )
                                        // 原「设置」页两张自动签到卡片合并成的三级界面。
                                        Page.AUTO_ANSWER -> AutoSignInStrategyPage(
                                            settings = settings,
                                            current = rollcallSettings,
                                            onSaved = {
                                                setRollcallSettings(it)
                                                show("设置已保存")
                                            },
                                        )
                                        Page.EXAM_REMINDER_TIME -> ExamReminderTimePage(
                                            current = examReminder,
                                            onSave = onExamReminderChanged,
                                            onBack = { onModuleEntered(backTarget) },
                                        )
                                        // 当前周次已移到外层（不走共享滚动容器），此处不再处理。
                                        else -> HomePage(
                                            username = username,
                                            password = password,
                                            loggedIn = loggedIn,
                                            monitorRunning = monitorRunning,
                                            accountTransitionInProgress = accountTransitionInProgress,
                                            monitorTransitionInProgress = monitor.monitorTransitionInProgress,
                                            monitorStatus = monitorStatusText(monitorRunning, monitorConsecutiveFailures),
                                            monitorLastCheck = formatMonitorTime(monitorLastCheckMillis),
                                            monitorFailureCount = monitorConsecutiveFailures,
                                            monitorLastError = monitorLastError,
                                            rollcallSettings = rollcallSettings,
                                            onUsername = setUsername,
                                            onPassword = setPassword,
                                            onLogin = { homeActions.onLogin(
                                                username,
                                                password,
                                                accountTransitionInProgress,
                                                monitor.monitorTransitionId,
                                                skipPermissionCheck = savedAccountsForHome.any {
                                                    it.first == username && it.second == password
                                                },
                                            ) },
                                            onLogout = { homeActions.onLogout(accountTransitionInProgress) },
                                            onStartMonitor = { startMonitor() },
                                            onStopMonitor = { homeActions.onStopMonitor(monitor.monitorTransitionInProgress, monitor.monitorTransitionId) },
                                            onAutoChanged = { enabled -> applyAutoAnswer(enabled) },
                                            onNavigate = { onModuleEntered(Page.fromId(it) ?: Page.HOME) },
                                            signInTestEnabled = signInTestMode,
                                            savedAccounts = savedAccountsForHome,
                                            rememberAccounts = settings.rememberAccounts,
                                            onRememberAccountsChanged = { enabled ->
                                                settings.rememberAccounts = enabled
                                                show(if (enabled) "已开启记住账号密码（仅本机）" else "已关闭并清除已存账号")
                                            },
                                            onSwitchAccount = { account, secret ->
                                                homeActions.onLogin(account, secret, accountTransitionInProgress, monitor.monitorTransitionId, skipPermissionCheck = true)
                                            },
                                            currentRollcalls = rollcall.events,
                                            rollcallLoading = rollcall.loading,
                                            rollcallError = rollcall.refreshError,
                                            rollcallUpdatedAtMillis = rollcall.updatedAtMillis,
                                            // 首页两条失败提示接上真实动作 —— 签到重拉列表，
                                            // 监控重新起一次前台服务（等价「重新检测」）。
                                            onRetryRollcall = { rollcall.refresh() },
                                            onOpenProfile = { onModuleEntered(Page.MORE) },
                                            accountName = username,
                                            accountId = username,
                                            accountWeekLabel = accountWeekLabel,
                                            onOpenAccountDetail = { onModuleEntered(Page.ACCOUNT) },
                                            customAgendas = customAgendas,
                                            onSaveAgenda = ::saveAgenda,
                                            onDeleteAgenda = ::deleteAgenda,
                                            onOpenEvalAssistant = {
                                                evalOpenSeq += 1
                                                onModuleEntered(Page.WEBSITES)
                                            },
                                            onRetryMonitor = {
                                                if (!startMonitor(toastOnStarted = false)) {
                                                    show("签到提醒没能在当前状态下重启，请先确认已登录")
                                                } else {
                                                    show("已重新启动签到提醒检测")
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        }
                    }
                // 底栏不在这里了：它改成浮在内容之上的覆盖层（见下面 Column 之后）。
            }

            // 顶部渐隐遮罩 z=10：非线性洗白长尾，纯 drawBehind 不吃事件；
            // 放在内容之后、BrandHeader 之前，保证顶栏与浮层始终清晰。
            if (!fullBleed) {
                TopFadeScrim(
                    modifier = Modifier.align(Alignment.TopCenter),
                    strength = scrimStrength,
                )
            }

            // 顶栏「浮」在内容上：与底栏同一套做法，内容从渐隐板下面滚过，
            // 半透明才真正可见；放在 Column 之后保证绘制在内容之上。
            if (!fullBleed) Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(),
                // 两侧 13dp 留白下放到 BrandHeader 内部：圆角卡片内缩，
                // 它背后的渐变板才能铺满屏宽。
            ) {
                BrandHeader(
                    loggedIn = loggedIn,
                    page = page,
                    // 课程坐标页大标题固定，不拼课程名（课程在页内由筛选条选择）。
                    titleOverride = null,
                    showBack = page != Page.HOME && primaryDestinations.none { it.page == page },
                    // 返回目标自指时兜底到一级页，与 AppBackNavigation 同口径：
                    // 否则顶部箭头点了等于没点，用户以为「退不出去」。
                    onBack = {
                        onModuleEntered(
                            if (backTarget == page) {
                                if (page in toolPages || page in nestedSettingPages) Page.MORE else Page.HOME
                            } else backTarget,
                        )
                    },
                    // 底栏四页是一级界面，标题不做字母遮蔽。
                    primaryPage = page == Page.HOME || primaryDestinations.any { it.page == page },
                    collapse = headerCollapse,
                    networkReachable = networkReachable,
                    slideInTitleOnEnter = brandEnteredFromPrimary,
                    // 账号二级页的徽标移到「校园账号已连接」右侧，由 AccountPage 自己画全状态。
                )
            }

            // 底栏「浮」在内容上：内容可以滚到它下面，半透明渐变才看得出来。
            // 之前它是 Column 的一个子项，永远占住一条高度，无论多透明都是一块压住的白板。
            if (!keyboardVisible && page != Page.QR_SCAN && page != Page.ROLLCALL) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                ) {
                    AppNavigationBar(
                        selected = page,
                        highlight = navSection,
                        notificationSettings = notificationSettings,
                        downloadingCount = downloadingCount,
                        onSelected = { target ->
                            if (target == Page.WEBSITES && page == Page.WEBSITES) webReenterSeq += 1
                            onModuleEntered(target)
                        },
                        homeworkDueCount = homework.openCount,
                        // 圆钮左侧 = 「-1 屏」网站入口；站内时它自己显示选中态。
                        onOpenWebSites = {
                            if (page == Page.WEBSITES) webReenterSeq += 1
                            onModuleEntered(Page.WEBSITES)
                        },
                    )
                }
            }

            // 提示条改为「贴底」——紧贴底部导航栏上沿（87dp = 1dp 分隔线 + 80dp 底栏 + 6dp 间隙）。
            // 悬浮控件（下载键、课表缩放条）统一上移到 FloatingControlBottomInset(146dp)，
            // 比提示条顶部再高 11dp，两者不再互相遮盖。
            if (activeToast.isNotBlank()) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = 13.dp, end = 13.dp, bottom = ToastBottomInset),
                    // toast 按文案自适应宽度，这里负责居中而不是铺满屏宽。
                    contentAlignment = Alignment.Center,
                ) {
                    ToastBar(activeToast, severity = activeSeverity)
                }
            }

            if (widgetGuideOpen) {
                // 一加/OPPO/realme/vivo（ColorOS 系）没有可直达「小部件」面板的公共 Intent，
                // Settings.ACTION_HOME_SETTINGS 在这些机型上只会打开「选择默认桌面应用」选择器，
                // 反而把用户带偏。因此 ColorOS 上不跳，只给清晰的手动步骤。
                val isColorOS = knownPinBlockedOem(activity)
                AppDialog(
                    onDismissRequest = { setWidgetGuideOpen(false) },
                    confirmButton = {
                        if (isColorOS) {
                            // ColorOS 上只有一个按钮，避免出现两个「知道了」的重复按钮。
                            TextButton(onClick = { setWidgetGuideOpen(false) }) {
                                PrivacyText(stringResource(R.string.widget_guide_ok))
                            }
                        } else {
                            TextButton(onClick = {
                                setWidgetGuideOpen(false)
                                // 三星/Pixel/通用 AOSP 等：该 Intent 是真正的「主屏幕」设置入口。
                                runCatching {
                                    activity.startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                                }
                            }) {
                                PrivacyText(stringResource(R.string.widget_guide_open_settings))
                            }
                        }
                    },
                    dismissButton = if (isColorOS) {
                        // 只保留一个「好的」按钮
                        null
                    } else {
                        {
                            TextButton(onClick = { setWidgetGuideOpen(false) }) {
                                PrivacyText(stringResource(R.string.widget_guide_got_it))
                            }
                        }
                    },
                    title = { PrivacyText(stringResource(R.string.widget_guide_title)) },
                    text = {
                        PrivacyText(
                            if (isColorOS) {
                                stringResource(R.string.widget_guide_coloros_body)
                            } else {
                                stringResource(R.string.widget_guide_generic_body)
                            },
                        )
                    },
                )
            }

            if (widgetPermissionGuideOpen) {
                AppDialog(
                    onDismissRequest = { setWidgetPermissionGuideOpen(false) },
                    confirmButton = {
                        TextButton(onClick = {
                            setWidgetPermissionGuideOpen(false)
                            // 一键跳到本应用设置页，让用户手动开启「桌面快捷方式」权限。
                            runCatching {
                                activity.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", activity.packageName, null),
                                    ),
                                )
                            }
                        }) {
                            PrivacyText(stringResource(R.string.widget_permission_guide_open))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { setWidgetPermissionGuideOpen(false) }) {
                            PrivacyText(stringResource(R.string.widget_permission_guide_got_it))
                        }
                    },
                    title = { PrivacyText(stringResource(R.string.widget_permission_guide_title)) },
                    text = {
                        PrivacyText(
                            stringResource(R.string.widget_permission_guide_body),
                        )
                    },
                )
            }

            if (updateSheetOpen) {
                UpdateSheet(
                    currentVersion = currentVersion,
                    state = updateState,
                    autoCheckUpdate = autoCheckUpdate,
                    onAutoCheckUpdateChanged = { enabled -> setAutoCheckUpdate(enabled) },
                    onCheck = { checkForUpdate() },
                    onDownload = {
                        (updateState as? UpdateUiState.Available)?.let { startUpdateDownload(it.info) }
                    },
                    onInstall = { installUpdate() },
                    onDismiss = { updateSheetOpen = false },
                )
            }
        }
    }
}
}
