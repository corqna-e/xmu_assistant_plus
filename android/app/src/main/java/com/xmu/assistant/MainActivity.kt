package com.xmu.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var openedEventId by mutableStateOf("")
    private var openedPage by mutableStateOf("")
    // 桌面小组件要求「今日课程 → 日程页、周课表 → 周课表页」，两者同属「课表」页，
    // 靠这个附加字段指定进入时强制切换的视图（WEEK / AGENDA）。
    private var openedScheduleView by mutableStateOf("")
    // 深链递增序号：内容相等的重复深链（如连续点同一桌面小卡片）也必须重新消费。
    // 原「内容相等」一次性消费（consumedPage != openedPage）会让第二次点击失效——
    // LaunchedEffect key 未变连 effect 都不重启，页面停留在首页（进程存活时必现）。
    // 旋转/进程重建后经 onSaveInstanceState 恢复（与组合侧 consumedDeepLinkSeq
    // 配对持久化，见 STATE_DEEP_LINK_SEQ 注释）。
    private var deepLinkSeq by mutableStateOf(1)
    // 长按图标「自动签到」快捷方式的开关请求序号：与 deepLinkSeq 同理用递增序号，
    // 连续点同一条快捷方式也要每次都重新消费（「内容相等」判断会让第二次点击失效）。
    private var autoToggleSeq by mutableStateOf(0)

    private companion object {
        // deepLinkSeq 的重建恢复键：只持久化组合侧 consumed 而让 seq 重置为 1，
        // 重建后两者错位——守卫「seq <= consumed」会把其后 N-1 次（N=重建前
        // 已消费次数）新深链误判为旧深链回放而吞掉。双计数器同步恢复后，
        // 重建帧 seq==consumed 不消费（防回放性质保持），新 onNewIntent 的
        // seq 必然大于 consumed，照常消费。
        const val STATE_DEEP_LINK_SEQ = "deepLinkSeq"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openedEventId = intent.data?.lastPathSegment.orEmpty()
        openedPage = intent.getStringExtra("open_page").orEmpty()
        openedScheduleView = intent.getStringExtra("open_schedule_view").orEmpty()
        if (intent.getBooleanExtra(AppShortcuts.EXTRA_TOGGLE_AUTO, false)) autoToggleSeq = 1
        deepLinkSeq = savedInstanceState?.getInt(STATE_DEEP_LINK_SEQ, 1) ?: 1
        // 注册「每日自动同步课表 + 桌面小卡片」后台任务（KEEP 策略幂等：同 key 只保留一个周期任务）。
        // 挪到 IO 线程：enqueue 内部是同步 Room 写入，主线程执行会拖慢冷启动首帧。
        // 同协程内顺带：
        // 1) 预热加密设置（MasterKey+EncryptedSharedPreferences 构建较慢），与组合期首次访问竞速；
        // 2) 教务会话保温——单请求探测既有教务 Cookie（滑动过期机制下保持热态），
        //    减少用户打开成绩/课表页时的完整 CAS 认证链。绝不自动续登（mayRelogin 恒 false）。
        lifecycleScope.launch(Dispatchers.IO) {
            val warmSettings = runCatching { AssistantSettings(this@MainActivity) }.getOrNull()
            // 长按图标的「自动签到」动态快捷方式：文案要随开关状态走，每次启动重下发一次。
            // 放在设置预热之后（AssistantSettings 已就绪，不会触发 Keystore 首建）。
            AppShortcuts.update(applicationContext)
            ScheduleWidgetSyncWorker.scheduleDaily(applicationContext)
            // 旧版本生成的桌面快照没有课程色号，组件会回退课名散列，与 App 内的配色对不上。
            // 冷启动时补一次重建（读缓存课表在 IO 线程投影，不联网）。
            runCatching {
                if (scheduleWidgetSnapshotsNeedColorRefresh(applicationContext)) {
                    refreshScheduleWidgetsFromCache(applicationContext)
                }
            }
            if (warmSettings != null && warmSettings.scoreCookieHeader.isNotBlank()) {
                runCatching {
                    XmuScoreAutoQueryClient(
                        username = "",
                        password = "",
                        cookieHeader = warmSettings.scoreCookieHeader,
                        mayRelogin = { false },
                    ).probeAcademicSession()
                }
            }
        }
        setContent {
            // 加密 prefs 预热门禁（替代原「与组合期首次访问竞速」设计）：
            // MasterKey + EncryptedSharedPreferences 构建较慢，此前 onCreate 的 IO
            // 预热与组合期 remember { AssistantSettings(...) } 竞争同一把初始化锁，
            // 组合输时主线程阻塞等 Keystore（慢 ROM 上拖首帧）。改为 IO 构建完成前
            // 渲染窗口背景占位、主线程永不触碰首次初始化；构建失败异常行为与原先
            // 组合期直构一致（崩溃可见，不静默卡占位）。isReady 快路径保证旋转重建
            // 等单例已缓存的场景不闪占位帧。
            val settingsReady by produceState(initialValue = AssistantSettings.isReady()) {
                if (!value) {
                    value = withContext(Dispatchers.IO) {
                        AssistantSettings(this@MainActivity)
                        true
                    }
                }
            }
            if (settingsReady) {
                XmuAssistantApp(this, openedEventId, openedPage, deepLinkSeq, openedScheduleView, autoToggleSeq)
            } else {
                Surface {}
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppForegroundTracker.foreground = true
        // 进程若在系统切深色时已被回收，CONFIGURATION_CHANGED 收不到；
        // 回到前台补一次判重，保证桌面上这张卡片和当前外观一致。
        runCatching { refreshWidgetsIfThemeChanged(this) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_DEEP_LINK_SEQ, deepLinkSeq)
    }

    override fun onStop() {
        super.onStop()
        AppForegroundTracker.foreground = false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openedEventId = intent.data?.lastPathSegment.orEmpty()
        openedPage = intent.getStringExtra("open_page").orEmpty()
        openedScheduleView = intent.getStringExtra("open_schedule_view").orEmpty()
        if (intent.getBooleanExtra(AppShortcuts.EXTRA_TOGGLE_AUTO, false)) autoToggleSeq += 1
        deepLinkSeq += 1
    }
}

@Composable
fun XmuAssistantApp(
    activity: ComponentActivity,
    openedEventId: String,
    openedPage: String = "",
    deepLinkSeq: Int = 1,
    /**桌面小组件指定的课表视图（WEEK / AGENDA），空串表示不干预。 */
    openedScheduleView: String = "",
    /**长按图标「自动签到」快捷方式的开关请求序号（0 表示无请求）。 */
    autoToggleSeq: Int = 0,
) {
    val settings = remember { AssistantSettings(activity) }
    val sessionEpoch = ProcessSessionEpoch.instance
    val sessionOwner = remember { sessionEpoch.attachOwner() }
    // 组合作用域：随 Activity 销毁取消，替代裸 thread{}（防"页面已关还弹 Toast / 写已销毁状态"）。
    val workScope = rememberCoroutineScope()
    val moduleRefreshTracker = remember { ForegroundModuleRefreshTracker() }
    val pendingModuleRefresh = remember { PendingModuleRefresh() }
    val lifecycleOwner = LocalLifecycleOwner.current
    var startupStartGeneration by remember { mutableStateOf(0) }
    var startupSessionReady by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, sessionOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) {
                sessionEpoch.activateOwner(sessionOwner)
            }
            if (event == Lifecycle.Event.ON_START) {
                moduleRefreshTracker.beginForeground()
                startupSessionReady = false
                startupStartGeneration += 1
            }
            if (event == Lifecycle.Event.ON_STOP) {
                moduleRefreshTracker.endForeground()
                pendingModuleRefresh.clear()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            sessionEpoch.detachOwner(sessionOwner)
        }
    }
    // 支持从桌面小卡片点击直接进入指定页（如「课表」）；无指定则回首页。
    // rememberSaveable：旋转屏幕（Activity 重建）后停留在原页，而不是跳回首页。
    // 页面标识改为 Page 枚举，深链字符串在入口处一次性转换。
    var page by rememberSaveable {
        mutableStateOf(Page.fromId(openedPage) ?: Page.HOME)
    }
    // 桌面小卡片等外部跳转消费：按 Activity 递增序号（deepLinkSeq）一次性处理，
    // 修复「内容相等」判断导致同一 Widget/通知第二次点按不切页的必现 bug。
    // consumedDeepLinkSeq 用 rememberSaveable，Activity 侧 deepLinkSeq 经
    // onSaveInstanceState 同步恢复（双计数器配对，见 STATE_DEEP_LINK_SEQ）：
    // 重建帧 seq==consumed 时跳过，rememberSaveable 恢复的 page 不被旧深链覆盖；
    // 重建后的新 onNewIntent seq 必然大于 consumed，不会被当作回放吞掉。
    var consumedDeepLinkSeq by rememberSaveable { mutableIntStateOf(0) }
    // 工具页（更多页入口们）的返回目标：首页进→回首页，更多进→回更多。
    // 系统返回键/顶部返回箭头/底部「更多」弯箭头都回到这个目标（backTarget）。
    var toolReturnPage by rememberSaveable { mutableStateOf(Page.MORE) }
    // 设置下的下一级界面（当前周次 / 自动签到策略 / 考试提醒时间 / 课程坐标）
    // 返回目标原先写死是「策略」。这些页现在有两个入口 —— 设置页逐级点进来，或首页卡片直接
    // 进入（v94）—— 所以要记住真实来源页（首页进→回首页，设置进→回设置，课表进→回课表）。
    var nestedReturnPage by rememberSaveable { mutableStateOf(Page.SETTINGS) }
    // 「权限检查」的入口：关于页与登录后的引导。两处返回都回「关于」。
    var tutorialCheckReturnPage by rememberSaveable { mutableStateOf(Page.ABOUT) }
    // 底栏高亮分区（v284）：二级页没有自己的底栏位，沿用「进入它时所在的一级页」——
    // 从首页工具卡进成绩，底栏亮首页；从「我的 → 关于」进使用指南，底栏亮我的。
    // 一级页被切到时始终覆盖它；深链直接落到二级页则落回首页。
    var navSectionPage by rememberSaveable {
        mutableStateOf(if (primaryDestinations.any { it.page == page }) page else Page.HOME)
    }
    LaunchedEffect(page) {
        if (primaryDestinations.any { it.page == page }) navSectionPage = page
    }
    // 桌面小组件点开时要求落到指定视图（今日课程卡 → 日程，周课表卡 → 周课表）。
    // 用「值 + 自增序号」下发给课表页，序号变化才应用一次，普通重组不会反复覆盖用户的切换。
    var scheduleViewRequest by remember { mutableStateOf("") }
    var scheduleViewRequestSeq by remember { mutableIntStateOf(0) }
    LaunchedEffect(deepLinkSeq) {
        if (deepLinkSeq <= consumedDeepLinkSeq) return@LaunchedEffect
        val deepLinkPage = Page.fromId(openedPage)
        if (deepLinkPage != null && deepLinkPage != page) {
            // 深链直进工具页没有明确的来源页，返回目标回默认的「更多」
            toolReturnPage = Page.MORE
            page = deepLinkPage
        }
        if (openedScheduleView == ScheduleViewModeNames.WEEK || openedScheduleView == ScheduleViewModeNames.AGENDA) {
            scheduleViewRequest = openedScheduleView
            scheduleViewRequestSeq += 1
        }
        // 签到通知深链（xmurollcall://rollcall/<id>）不带 open_page 但带事件 id：
        // 保证通知点按能看到对应事件。
        if (openedEventId.isNotBlank() && page != Page.ROLLCALL) {
            page = Page.ROLLCALL
        }
        consumedDeepLinkSeq = deepLinkSeq
    }
    var username by remember { mutableStateOf(settings.username) }
    var password by remember { mutableStateOf(settings.password) }
    var cookieHeader by remember { mutableStateOf(settings.cookieHeader) }
    var loggedIn by remember { mutableStateOf(cookieHeader.isNotBlank()) }
    var monitorRunning by remember { mutableStateOf(false) }
    var monitorLastCheckMillis by remember { mutableStateOf(settings.monitorLastCheckMillis) }
    var monitorConsecutiveFailures by remember { mutableStateOf(settings.monitorConsecutiveFailures) }
    var monitorLastError by remember { mutableStateOf(settings.monitorLastError) }
    var notificationSettings by remember { mutableStateOf(settings.notifications()) }
    var rollcallSettings by remember { mutableStateOf(settings.rollcall()) }
    // 课件缓存 JSON 异步解析（8-22 遗留深度版）：org.json 解析课程+课件大 JSON
    // 原在组合期 remember 内主线程执行（拖首帧）；改为初始空快照 + IO 协程解析
    // （与课表 loadCachedSnapshotOnStartup 同款约定）。守卫：仅当组合期仍是初始
    // 空快照才应用，防止覆盖启动期间网络刷新已带回的新数据。
    // 转屏/重建时优先复用进程级快照（与 ScheduleSectionState 同范式），
    // 避免每次 Activity 重建都把大 JSON 全量重解析一遍。
    var academicCache by remember {
        mutableStateOf(AcademicCacheSnapshot.currentProcessCache() ?: AcademicCacheSnapshot())
    }
    var courses by remember { mutableStateOf(academicCache.courses) }
    // 课件缓存唯一写入口：组合状态与进程级快照同进同出。next=null 表示登出/换号清空。
    fun updateAcademicCache(next: AcademicCacheSnapshot?): Long {
        val revision = AcademicCacheSnapshot.updateProcessCache(next)
        academicCache = next ?: AcademicCacheSnapshot()
        return revision
    }
    LaunchedEffect(Unit) {
        // 接纳前复核快照 revision：登出、换号与网络刷新（包括新的空结果）都会使在途启动读失效。
        restoreAcademicCacheOnStartup(
            currentCache = { academicCache },
            readCacheJson = { settings.academicCacheJson },
            applyCache = { initial ->
                updateAcademicCache(initial)
                courses = initial.courses
            },
        )
    }
    // 记住选中的课程 id（rememberSaveable：转屏/进程重建后恢复），课程对象从 courses 派生。
    // 不直接保存 CourseSummary，避免自定义 Saver，也保证课程列表刷新后仍能对应。
    var selectedCourseId by rememberSaveable { mutableStateOf<String?>(null) }
    // 课程课件页多选：用 List<String> 保证 rememberSaveable 可直接持久化。
    var selectedCourseIds by rememberSaveable { mutableStateOf(listOf<String>()) }
    val selectedCourse = remember(courses, selectedCourseId) {
        courses.firstOrNull { it.id == selectedCourseId }
    }
    // 异步加载课表缓存（文件 + 旧版加密 prefs 迁移）：避免启动首帧主线程磁盘 IO。
    // 守卫：仅当当前仍是空快照（启动期间未被网络刷新填充）才应用缓存，防止旧缓存覆盖新数据。
    // 该 LaunchedEffect 需要在 schedule 分块创建后执行（见下方 schedule 实例化之后）。
    var coursesLoading by remember { mutableStateOf(false) }
    var coursesRefreshError by remember { mutableStateOf("") }
    var pendingSessionRetry by remember { mutableStateOf<ModuleReadRetry?>(null) }
    var busy by remember { mutableStateOf(BusyStates.IDLE) }
    var toast by remember { mutableStateOf("") }
    var toastSeverity by remember { mutableStateOf(ToastSeverity.INFO) }
    var accountTransitionInProgress by remember { mutableStateOf(false) }
    var monitorTransitionInProgress by remember { mutableStateOf(false) }
    var monitorTransitionId by remember { mutableStateOf(0L) }
    val requestGate = remember { RequestGate() }
    // 外观主题模式（浅色/深色/跟随系统），用户可在「更多 → 外观与通知」切换
    var themeMode by remember { mutableStateOf(settings.themeMode) }
    // 隐私模式（大标题逐字换字母、签到→举手、成绩→游戏点）。首帧用 prefs 值初始化全局状态，
    // 同时恢复用户自定义的换词规则与「标题是否替换」开关。
    // 这里必须在组合期同步恢复：LocalPrivacyMode 由 MainScreen 的 XmuMobileTheme 下发，
    // 晚于本处组合；换成 SideEffect 会让首帧先渲染出未遮蔽内容。lambda 末尾返回非 Unit
    // 值以符合 lint 对 remember 返回类型的要求。
    remember {
        PrivacyModeState.set(settings.privacyMode)
        PrivacyModeState.loadRules(settings.privacyRules)
        PrivacyModeState.loadTitleMasked(settings.privacyTitleMasked)
        PrivacyModeState.loadRankMasked(settings.privacyRankMasked)
        PrivacyModeState.enabled
    }

    // toastSeq：相同文案连续 show() 时值不变、旧计时器不重启会把「新」toast 提前清掉，
    // 用递增序号作 effect key 保证每次 show 都重新计时
    var toastSeq by remember { mutableStateOf(0L) }

    fun show(message: String) {
        toast = message
        toastSeverity = ToastSeverity.INFO
        toastSeq += 1
    }

    // B4 severity 显式化：默认 info（show 不变），失败/告警域逐步迁移到显式级别；
    // 子串推断仍是未迁移调用点的兜底（MainScreen 侧保留）。
    fun showWarning(message: String) {
        toast = message
        toastSeverity = ToastSeverity.WARNING
        toastSeq += 1
    }

    fun showError(message: String) {
        // 换号/登出后已失效属主的模块报错一律不弹，避免「集体显示错误」。
        if (!sessionEpoch.isOwnerActive(sessionOwner)) return
        toast = message
        toastSeverity = ToastSeverity.ERROR
        toastSeq += 1
    }

    /**明确成功的提示走绿色 —— 文案里带「失败 0」这类字样时不再被子串规则误判成红色。 */
    fun showSuccess(message: String) {
        toast = message
        toastSeverity = ToastSeverity.SUCCESS
        toastSeq += 1
    }

    // 加密存储自愈后的一次性提示。Keystore 失效会丢掉本地登录态，
    // 而不是对着登录页猜自己是不是被登出了。
    LaunchedEffect(Unit) {
        if (AssistantSettings.consumeStorageResetNotice(activity)) {
            showWarning("安全存储已重置，请重新登录")
        }
    }

    // 桌面小卡片手动添加指引弹窗：一加/ColorOS/vivo 等桌面硬拒系统一键 pin 时弹出，
    // 引导用户走系统「小部件」入口（按钮跳桌面设置页）。
    var widgetGuideOpen by remember { mutableStateOf(false) }

    // 桌面小卡片「需权限」引导弹窗：小米/Redmi 的 MIUI/HyperOS 在缺少「桌面快捷方式」
    // 权限时会谎报 pin 成功、实际静默失败，校验失败后引导用户去应用设置开启权限。
    var widgetPermissionGuideOpen by remember { mutableStateOf(false) }

    // 瞬时提示自动消退：toast 是页面底部内嵌横幅，此前只有切页/下一次 show() 才清除，
    // "正在刷新，请稍候""已读取 N 门"这类提示会一直挂着。
    // 3 秒后自动清空；以 toastSeq 为 key：新一轮 show()（含同文案）取消旧计时并重新计时。
    // 4 秒，3 秒对带操作提示的文案偏短。
    LaunchedEffect(toastSeq) {
        if (toast.isNotBlank()) {
            kotlinx.coroutines.delay(4000)
            toast = ""
        }
    }

    fun requireLogin(): Boolean {
        if (cookieHeader.isBlank()) {
            showWarning("请先登录")
            return false
        }
        return true
    }

    // 考试安排模块（独立分块）：状态与动作都在 ExamSectionState 中，这里只保留编排。
    // rememberSaveable + Saver：转屏/进程重建后恢复用户选择的学期与"是否手动选择"标记；
    // summary/validTerms 等其余状态在 ExamSectionState 构造时从磁盘缓存重载（与拆分前一致）。
    val exam = rememberExamSection(
        activity = activity,
        requestGate = requestGate,
        sessionEpoch = sessionEpoch,
        sessionOwner = sessionOwner,
        scope = workScope,
        show = ::show,
        showWarning = ::showWarning,
        showError = ::showError,
        loggedIn = { loggedIn },
        cookieHeader = { cookieHeader },
        username = { username },
        password = { password },
        accountTransitionInProgress = { accountTransitionInProgress },
        scoreCookieHeader = { settings.scoreCookieHeader },
        setScoreCookieHeader = { settings.scoreCookieHeader = it },
        reminderSettings = {
            ExamReminderSettings(
                enabled = settings.examReminderEnabled,
                advanceMinutes = settings.examReminderAdvanceMinutes,
                fullScreenEnabled = settings.examReminderFullScreen,
            )
        },
    )

    // 进入考试安排页不再单独刷新，统一由「进入客户端全量刷新」承担（见下方）。

    // —— 分块状态持有者（状态 + 动作独立成类，模式同 ExamSectionState）——
    // 签到：状态与动作在 RollcallSectionState，组合侧只保留编排。
    val rollcall = remember {
        RollcallSectionState(
            activity = activity,
            requestGate = requestGate,
            sessionEpoch = sessionEpoch,
            sessionOwner = sessionOwner,
            scope = workScope,
            show = ::show,
            showWarning = ::showWarning,
            showError = ::showError,
            requireLogin = ::requireLogin,
            loggedIn = { loggedIn },
            cookieHeader = { cookieHeader },
            username = { username },
            coursesProvider = { courses },
            // 历史签到设门：不取今天以前最近一次开学之前的记录。
            historyCutoffMillis = { xmuHistoryCutoffMillis(ScheduleSectionState.currentProcessScheduleSnapshot()) },
            setPendingSessionRetry = { pendingSessionRetry = it },
        )
    }
    // 历史签到每次进入/冷启动向前拉最近 20 条（设门到最近一次开学）。
    // 成绩：状态与动作在 ScoreSectionState；持久化（scoreRecordsJson 等）仍留在组合侧 settings。
    val scores = remember {
        ScoreSectionState(
            activity = activity,
            requestGate = requestGate,
            sessionEpoch = sessionEpoch,
            sessionOwner = sessionOwner,
            scope = workScope,
            show = ::show,
            showWarning = ::showWarning,
            showError = ::showError,
            loggedIn = { loggedIn },
            cookieHeader = { cookieHeader },
            username = { username },
            password = { password },
            accountTransitionInProgress = { accountTransitionInProgress },
            scoreCookieHeader = { settings.scoreCookieHeader },
            setScoreCookieHeader = { settings.scoreCookieHeader = it },
            setScoreRecordsJson = { settings.scoreRecordsJson = it },
            setScoreUpdatedAtMillisPref = { settings.scoreUpdatedAtMillis = it },
            readRankCache = { settings.rankCacheJson },
            writeRankCache = { json, active -> settings.storeRankCache(json, active) },
            scoreRecordsInitial = xmuScoreRecordsFromJson(settings.scoreRecordsJson),
            scoreUpdatedAtMillisInitial = settings.scoreUpdatedAtMillis,
        )
    }
    // 各学年排名第一次抓取：登录后延迟 30 秒，一次冷启动只处理一档，
    // 已成功抓过的档位永久跳过；全程静默，不抢占排名页的请求门以外资源。
    val rankFirstFetch = remember {
        RankFirstFetch(
            context = activity,
            settings = settings,
            gate = requestGate,
            epoch = sessionEpoch,
            owner = sessionOwner,
            scope = workScope,
            loggedIn = { loggedIn },
            cookie = { cookieHeader },
            academicCookie = { settings.scoreCookieHeader },
            saveCookie = { settings.scoreCookieHeader = it },
            username = { username },
            password = { password },
            fingerprint = { rankScoreFingerprint(scores.scoreRecords) },
        )
    }
    // 课表：状态与动作在 ScheduleSectionState；启动/转屏恢复用进程级快照（与拆分前一致）。
    val schedule = remember {
        ScheduleSectionState(
            activity = activity,
            requestGate = requestGate,
            sessionEpoch = sessionEpoch,
            sessionOwner = sessionOwner,
            scope = workScope,
            show = ::show,
            showWarning = ::showWarning,
            showError = ::showError,
            requireLogin = ::requireLogin,
            loggedIn = { loggedIn },
            cookieHeader = { cookieHeader },
            username = { username },
            password = { password },
            accountTransitionInProgress = { accountTransitionInProgress },
            setAccountTransitionInProgress = { accountTransitionInProgress = it },
            busy = { busy },
            setBusy = { busy = it },
            scoreCookieHeader = { settings.scoreCookieHeader },
            setScoreCookieHeader = { settings.scoreCookieHeader = it },
            manualAcademicWeek = { settings.manualAcademicWeek(it) },
            setStartupSessionReady = { startupSessionReady = it },
            setPendingSessionRetry = { pendingSessionRetry = it },
            clearToast = { toast = "" },
            snapshotInitial = ScheduleSectionState.currentProcessScheduleSnapshot() ?: XmuScheduleSnapshot(),
        )
    }
    // 课件：状态与动作在 CoursewareSectionState；课程列表/缓存（academicCache）留在组合侧。
    val courseware = remember {
        CoursewareSectionState(
            activity = activity,
            requestGate = requestGate,
            sessionEpoch = sessionEpoch,
            sessionOwner = sessionOwner,
            scope = workScope,
            show = ::show,
            showWarning = ::showWarning,
            showError = ::showError,
            showSuccess = ::showSuccess,
            requireLogin = ::requireLogin,
            loggedIn = { loggedIn },
            cookieHeader = { cookieHeader },
            busy = { busy },
            setBusy = { busy = it },
            selectedCourseId = { selectedCourseId },
            setSelectedCourseId = { selectedCourseId = it },
            academicCache = { academicCache },
            setAcademicCache = { updateAcademicCache(it) },
            setAcademicCacheJson = { settings.academicCacheJson = it },
            isSelectedCourse = { it in selectedCourseIds },
            setPendingSessionRetry = { pendingSessionRetry = it },
        )
    }
    // 作业：只读，逐课查询。缓存落应用 filesDir（不写下载目录），登录成功后 40 秒拉一次。
    val homework = remember {
        HomeworkSectionState(
            context = activity,
            requestGate = requestGate,
            sessionEpoch = sessionEpoch,
            sessionOwner = sessionOwner,
            scope = workScope,
            loggedIn = { loggedIn },
            cookieHeader = { cookieHeader },
            accountName = { username },
            // 只提示，不自动用密码重登：续登会再打一次统一认证，风控代价太高。
            // 双保险：只有仍是当前会话属主才提示，换号途中的旧请求不得弹错误。
            onSessionExpired = {
                if (sessionEpoch.isOwnerActive(sessionOwner)) {
                    show("教务登录已过期，请重新登录后查看作业")
                }
            },
            // 已逾期组时间门：不取最近一次开学（夏季小学期不算）之前的逾期作业。
            overdueGateMillis = { xmuHistoryCutoffMillis(ScheduleSectionState.currentProcessScheduleSnapshot()) },
        )
    }
    LaunchedEffect(Unit) { homework.loadCachedSnapshotOnStartup() }
    // 异步加载课表缓存（文件 + 旧版加密 prefs 迁移）：避免启动首帧主线程磁盘 IO。
    // 守卫：仅当当前仍是空快照（启动期间未被网络刷新填充）才应用缓存，防止旧缓存覆盖新数据。
    // 该 LaunchedEffect 需要在 schedule 分块创建后执行（见下方 schedule 实例化之后）。
    LaunchedEffect(Unit) {
        schedule.loadCachedSnapshotOnStartup(
            activity,
            settings,
            isEligible = { loggedIn && cookieHeader.isNotBlank() },
        )
    }

    fun clearLoggedOutUi() {
        activity.stopService(Intent(activity, RollcallMonitorService::class.java))
        // 先取消作业在飞任务，再清会话；避免旧请求在切换窗口里回写或弹过期提示。
        homework.clear()
        cookieHeader = ""
        loggedIn = false
        rollcall.clearAll()
        scores.clearAll()
        // 清成绩持久化与教务 cookie：避免换账号/重启后旧账号成绩与教务会话残留（串号/复活）
        settings.scoreRecordsJson = ""
        settings.scoreUpdatedAtMillis = 0L
        settings.scoreCookieHeader = ""
        // 登录态镜像同步置 false（本路径逐键清理、不走 clearSession）：Widget 周期
        // worker 不得以残留凭据发起 CAS（登出后幽灵登录，见 AssistantSettings）
        AssistantSettings.writeWidgetLoggedInMirror(activity, false)
        schedule.clearAll()
        // 已进入 setter 的课表后台任务也必须结束后，再最终清掉共享教务 cookie。
        settings.scoreCookieHeader = ""
        // 退出登录：清理明文课缓存与桌面小卡片摘要，避免排课信息残留。
        // 手动周次按用户口径保留：下次登录成功后由新数据覆盖，不在登出时清空。
        deleteScheduleSnapshotFile(activity)
        // 最近十次签到缓存同样按账号绑定，登出一并删除（防串号/残留）
        deleteRollcallHistoryCacheFile(activity)
        ScheduleWidgetData.clear(activity)
        // 网站与 App 共用统一认证 SSO：只清 App 会话不够，WebView cookie 仍能让网站保持登录。
        WebLoginCookieCleaner.clear(activity)
        // 网站页可能当时没打开；置位让下次进入时丢弃旧 URL 与旧内核会话。
        settings.webSessionInvalidated = true
        // 课程/课件缓存：先作废进程快照并等已准入的本地写结束，再清持久化，
        // 否则旧任务的晚到写会在清除之后把旧账号课程写回去。
        clearAcademicCachePersistence(
            invalidateCache = { updateAcademicCache(null) },
            clearCacheJson = { settings.academicCacheJson = "" },
        )
        courses = emptyList()
        coursesLoading = false
        coursesRefreshError = ""
        selectedCourseId = null
        selectedCourseIds = emptyList()
        courseware.clearAll()
        // 退出登录：清考试数据缓存与提醒（考试数据不含个人信息，但跟随账号会话）
        exam.clearAll()
        // 作业内存态与在飞任务已在函数开头清掉；磁盘缓存按账号摘要分文件保存，
        // 下次用同一账号登录可直接显示上次结果。
        // 登出后立即刷新桌面小卡片落空态：仅清数据不刷新会让 widget 残留旧课表画面
        ScheduleWidgetProvider.refreshAll(activity)
        pendingModuleRefresh.clear()
        pendingSessionRetry = null
        startupSessionReady = false
        monitorRunning = false
        monitorTransitionId += 1
        monitorTransitionInProgress = false
        monitorLastCheckMillis = 0L
        monitorConsecutiveFailures = 0
        monitorLastError = ""
        busy = BusyStates.IDLE
    }

    fun invalidateMainSessionUi() {
        activity.stopService(Intent(activity, RollcallMonitorService::class.java))
        settings.cookieHeader = ""
        // scoreCookieHeader 是教务(ids/jw)身份域 cookie：不清会让自动续登失败路径
        // 残留旧 scoreCookie，下次 ensureScheduleSession 拿它打教务（会话"复活"）。
        settings.scoreCookieHeader = ""
        cookieHeader = ""
        loggedIn = false
        monitorRunning = false
        rollcall.clearLoadingState()
        coursesLoading = false
        courseware.clearLoadingState()
        scores.clearLoadingState()
        schedule.clearLoadingState()
        exam.clearLoadingState()
    }

    fun refreshMonitorHealth() {
        monitorLastCheckMillis = settings.monitorLastCheckMillis
        monitorConsecutiveFailures = settings.monitorConsecutiveFailures
        monitorLastError = settings.monitorLastError
    }

    fun openBackgroundSettings() {
        activity.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${activity.packageName}"),
            )
        )
    }

    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1301)
        }
    }

    /**
     * 运行环境检查里点运行时权限项（相机 / 定位 / 通知）：直接弹系统授权框，
     * 不跳应用详情页。授权结果由教程页 ON_RESUME 重新检测（与通知权限同一机制）。
     */
    fun requestAuditPermission(key: String) {
        val permission = PermissionAudit.runtimePermissionName(key) ?: return
        if (activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
        activity.requestPermissions(arrayOf(permission), 1302)
    }

    fun refreshCourses(alreadyRetriedAfterRecovery: Boolean = false): Boolean {
        if (!requireLogin()) return false
        if (!requestGate.tryStart("courses")) return false
        coursesRefreshError = ""
        coursesLoading = true
        val session = sessionEpoch.snapshot(sessionOwner, cookieHeader)
        workScope.runModuleRequest(
            requestGate = requestGate,
            gateKey = "courses",
            acceptsResult = { sessionEpoch.accepts(session, cookieHeader, loggedIn) },
            ioWork = { CoursewareClient(activity, session.cookieHeader).fetchCourses() },
            onResult = { result ->
                result.onSuccess { list ->
                    coursesRefreshError = ""
                    val updatedAt = System.currentTimeMillis()
                    val updatedCache = academicCache.withCourses(list, updatedAt)
                    val cacheRevision = updateAcademicCache(updatedCache)
                    // 大 JSON 序列化+加密 prefs 写入挪后台线程（镜像
                    // ScheduleSectionState.persistSnapshot 范式，IO 协程 + 会话世代
                    // 校验）；此前 onResult 在主线程同步序列化全量缓存（可达数百 KB）。
                    val persistCache = updatedCache
                    workScope.launch(Dispatchers.IO) {
                        val persistJson = academicCacheToJson(persistCache)
                        if (sessionEpoch.isCurrent(session)) {
                            AcademicCacheSnapshot.persistIfLatest(cacheRevision) {
                                if (sessionEpoch.isCurrent(session)) {
                                    settings.academicCacheJson = persistJson
                                }
                            }
                        }
                    }
                    courses = list
                    selectedCourseIds = selectedCourseIds.filter { id -> id in list.map { it.id } }
                    if (selectedCourseId != null && selectedCourseId !in list.map { it.id }) {
                        selectedCourseId = null
                        courseware.clearAll()
                    }
                    show("已读取 ${list.size} 门课程")
                }
                result.onFailure { error ->
                    if (sessionExpiryAction(error, alreadyRetriedAfterRecovery) == SessionExpiryAction.RECOVER_ONCE) {
                        coursesRefreshError = "登录已过期，正在安全续登"
                        pendingSessionRetry = ModuleReadRetry(ModuleReadRequest.COURSES)
                    } else {
                        coursesRefreshError = refreshFailureMessage(error)
                        showError("课程读取失败：$coursesRefreshError")
                    }
                }
            },
            releaseLoading = { coursesLoading = false },
        )
        return true
    }

    fun testNotifications(next: NotificationSettings) {
        settings.saveNotifications(next)
        notificationSettings = next
        busy = BusyStates.SENDING_TEST_NOTIFICATION
        workScope.launch(Dispatchers.IO) {
            runCatching {
                if (next.systemEnabled) sendLocalTestNotification(activity)
                if (next.pushPlusEnabled) PushPlusSender(next.pushPlusToken).send("虾大助手Plus 测试通知", "如果你收到这条消息，说明微信通知已配置成功。")
                if (next.qqMailEnabled) QQMailSender(next.qqMailSender, next.qqMailPassword, next.qqMailRecipient, next.qqMailPorts, next.qqMailHost).send(
                    "虾大助手Plus 测试通知",
                    "如果你收到这封邮件，说明邮箱提醒已配置成功。",
                )
                if (!next.pushPlusEnabled && !next.qqMailEnabled && !next.systemEnabled) error("请先开启一种通知方式")
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    busy = BusyStates.IDLE
                    show("测试通知已发送")
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    busy = BusyStates.IDLE
                    show(friendlyNotificationMessage(it, next))
                }
            }
        }
    }

    fun startStartupAutoLogin(
        onAcceptedSuccess: (() -> Unit)? = null,
        preserveCachedDataOnFailure: Boolean = false,
    ): Boolean {
        val recovery = ProcessSessionRecovery.coordinator
        val accountUsername = username
        val accountPassword = password
        if (settings.autoLoginPolicy != AutoLoginPolicy.ENABLED || accountUsername.isBlank() ||
            accountPassword.isBlank() || !sessionEpoch.isOwnerActive(sessionOwner)
        ) return false
        val recoveryToken = recovery.tryStartAutoLogin() ?: return false
        val loginAttempt = sessionEpoch.beginLoginAttempt(sessionOwner, accountUsername, accountPassword)
        if (loginAttempt == null) {
            recovery.finishAutoLogin(recoveryToken)
            return false
        }
        accountTransitionInProgress = true
        workScope.launchStartupSessionWork(onFinished = { recovery.finishAutoLogin(recoveryToken) }) {
            // 冷启动时默认网络常仍在关联（Wi-Fi 未就绪、校园网未认证）：这一发登录必然
            // 抛 IOException，直接判失败会让首页闪一条「登录已过期，请手动登录」，而界面
            // 之后又靠缓存照常可用 —— 纯误报。先等网络就绪（本地探测，不发请求，最多 3 秒），
            // 网络类失败再退避重试一次；凭据错误/风控拦截不重试，该报的问题照报。
            awaitDefaultNetworkReady(activity, 3_000L)
            var attempt = runCatching { TronclassLogin().login(accountUsername, accountPassword) }
            if (attempt.exceptionOrNull()?.rootCause() is java.io.IOException &&
                recovery.accepts(recoveryToken)
            ) {
                delay(1_500L)
                attempt = runCatching { TronclassLogin().login(accountUsername, accountPassword) }
            }
            attempt
                .onSuccess { result -> withContext(Dispatchers.Main) {
                    try {
                        if (recovery.accepts(recoveryToken) && sessionEpoch.isOwnerActive(sessionOwner) &&
                            username == accountUsername && password == accountPassword &&
                            sessionEpoch.completeLogin(loginAttempt, username, password)
                        ) {
                            settings.cookieHeader = result.cookieHeader
                            settings.markLoginSucceeded()
                            // 冷启动/掉线后的自动续登是后台行为，不跳「使用准备与教程」；
                            // 该页只在用户手动登录（含切换账号）成功后进入。
                            cookieHeader = result.cookieHeader
                            loggedIn = true
                            startupSessionReady = true
                            if (settings.monitorDesired) {
                                activity.startForegroundService(Intent(activity, RollcallMonitorService::class.java))
                                monitorRunning = true
                            }
                            if (busy == BusyStates.SESSION_EXPIRED_RELOGIN || busy == BusyStates.CHECKING_LOGIN_STATE) busy = BusyStates.IDLE
                            onAcceptedSuccess?.invoke()
                            // 自动续登也是「登录后」：冷启动一档，不重复已完成档位。
                            rankFirstFetch.start()
                        }
                    } finally {
                        recovery.finishAutoLogin(recoveryToken)
                        accountTransitionInProgress = false
                    }
                } }
                .onFailure { error -> 
                    Log.e(
                        "XmuLogin",
                        "login flow failed: ${error.rootCause().javaClass.simpleName}: " +
                            error.rootCause().message,
                    )
                    withContext(Dispatchers.Main) {
                    try {
                        if (recovery.accepts(recoveryToken) && sessionEpoch.isOwnerActive(sessionOwner) &&
                            username == accountUsername && password == accountPassword &&
                            sessionEpoch.acceptsLoginAttempt(loginAttempt, username, password)
                        ) {
                            settings.markAutoLoginFailed()
                            if (preserveCachedDataOnFailure) {
                                invalidateMainSessionUi()
                                // 恢复失败保留缓存 ≠ 仍在线：登录态镜像同步置 false，
                                // Widget 周期 worker 不得以残留凭据 CAS（幽灵登录守卫）
                                AssistantSettings.writeWidgetLoggedInMirror(activity, false)
                                startupSessionReady = false
                            } else {
                                settings.clearSession()
                                clearLoggedOutUi()
                            }
                            pendingModuleRefresh.clear()
                            // 已退避重试过：此时仍失败是真问题，必须报出来。文案区分根因 ——
                            // 网络类失败说「登录已过期」会把人往改密码上引，说的是错事。
                            showWarning(
                                if (error.rootCause() is java.io.IOException) {
                                    "网络连接失败，未能自动续登，请稍后重试或手动登录"
                                } else {
                                    "登录已过期，请手动登录"
                                },
                            )
                            if (busy == BusyStates.SESSION_EXPIRED_RELOGIN) busy = BusyStates.IDLE
                        }
                    } finally {
                        recovery.finishAutoLogin(recoveryToken)
                        // 与成功分支对齐：无条件复位。此前依赖 busy.isBlank() 才复位，
                        // 而调用方（recoverExpiredModule/startStartupSessionRecovery）进入前
                        // 已把 busy 置为非空，accept 校验不通过时 flag 永不复位 → 首页按钮死锁。
                        accountTransitionInProgress = false
                    }
                } }
        }
        return true
    }

    fun startStartupSessionRecovery() {
        if (accountTransitionInProgress) return
        val recovery = ProcessSessionRecovery.coordinator
        val probeToken = recovery.tryStartProbe(SystemClock.elapsedRealtime())
        if (probeToken == null) {
            startupSessionReady = true
            if (busy == BusyStates.CHECKING_LOGIN_STATE) busy = BusyStates.IDLE
            return
        }
        val capturedCookie = cookieHeader
        val capturedPolicy = settings.autoLoginPolicy
        val capturedUsername = username
        val capturedPassword = password
        val credentialsPresent = capturedUsername.isNotBlank() && capturedPassword.isNotBlank()
        if (busy.isBlank()) busy = BusyStates.CHECKING_LOGIN_STATE
        fun complete(action: StartupSessionAction): Boolean {
            if (!recovery.accepts(probeToken) || !sessionEpoch.isOwnerActive(sessionOwner) ||
                cookieHeader != capturedCookie || settings.autoLoginPolicy != capturedPolicy ||
                username != capturedUsername || password != capturedPassword
            ) return false
            when (action) {
                StartupSessionAction.KEEP_SESSION -> {
                    startupSessionReady = true
                    // 冷启动会话仍有效：同样按「一次冷启动一档」推进首次抓取。
                    rankFirstFetch.start()
                    if (settings.monitorDesired) {
                        activity.startForegroundService(Intent(activity, RollcallMonitorService::class.java))
                        monitorRunning = true
                    }
                    if (busy == BusyStates.CHECKING_LOGIN_STATE) busy = BusyStates.IDLE
                }
                StartupSessionAction.SHOW_UNKNOWN -> {
                    pendingModuleRefresh.clear()
                    startupSessionReady = true
                    if (busy == BusyStates.CHECKING_LOGIN_STATE) busy = BusyStates.IDLE
                    show("暂时无法验证登录状态，已保留缓存")
                }
                StartupSessionAction.AUTO_LOGIN -> {
                    startupSessionReady = false
                    sessionEpoch.invalidate(sessionOwner)
                    invalidateMainSessionUi()
                    if (busy.isBlank() || busy == BusyStates.CHECKING_LOGIN_STATE) busy = BusyStates.SESSION_EXPIRED_RELOGIN
                    if (!startStartupAutoLogin()) {
                        settings.markAutoLoginFailed()
                        if (busy == BusyStates.SESSION_EXPIRED_RELOGIN) busy = BusyStates.IDLE
                        show("自动登录未重复执行，请手动登录")
                    }
                }
                StartupSessionAction.STAY_LOGGED_OUT -> {
                    startupSessionReady = false
                    pendingModuleRefresh.clear()
                    if (capturedCookie.isNotBlank()) settings.clearSession()
                    clearLoggedOutUi()
                }
            }
            return true
        }
        if (capturedCookie.isBlank()) {
            if (complete(decideBlankCookieStartupAction(capturedPolicy, credentialsPresent))) {
                recovery.finishProbe(probeToken, SystemClock.elapsedRealtime())
            } else recovery.cancelProbe(probeToken)
            return
        }
        workScope.launchStartupSessionWork(onFinished = { recovery.cancelProbe(probeToken) }) {
            val health = SessionHealthProbe().check(capturedCookie)
            withContext(Dispatchers.Main) {
                if (complete(decideStartupSessionAction(health, capturedPolicy, credentialsPresent))) {
                    recovery.finishProbe(probeToken, SystemClock.elapsedRealtime())
                } else recovery.cancelProbe(probeToken)
            }
        }
    }

    fun recoverExpiredModule(retry: ModuleReadRetry) {
        // 两条路径各自有单飞去重，
        // 但互不知晓对方，同时发起会重复打身份域登录接口。
        if (accountTransitionInProgress) return
        if (settings.autoLoginPolicy != AutoLoginPolicy.ENABLED || username.isBlank() || password.isBlank()) {
            showWarning("登录已过期，请手动登录")
            return
        }
        // 课表走教务 CAS 身份域，而统一自动恢复走 TronClass（c-identity）域——
        // 对课表做 TronClass 登录无效，只会白白多打一次登录（风控隐患）。
        // 课表恢复直接刷新即可：fetchScheduleWithNetworkRetry 内部会经
        // ensureScheduleSession（用 settings.scoreCookieHeader）自动补 CAS 会话。
        // 注意：此处不能调用 invalidateMainSessionUi()——它会清空内存 cookieHeader，
        // 导致 refreshSchedule 的 requireLogin() 直接拦截，恢复流程根本跑不到。
        if (retry.request == ModuleReadRequest.SCHEDULE) {
            startupSessionReady = false
            sessionEpoch.invalidate(sessionOwner)
            // 恢复课表会经 ensureScheduleSession 走 CAS(ids/jw 域)登录：
            // 置位 transition 禁止首页手动登录/退出与之并发。
            // refreshSchedule 完成/失败回调里统一复位。
            accountTransitionInProgress = true
            if (!schedule.refresh(alreadyRetriedAfterRecovery = true)) {
                accountTransitionInProgress = false
            }
            return
        }
        startupSessionReady = false
        sessionEpoch.invalidate(sessionOwner)
        invalidateMainSessionUi()
        if (busy.isBlank()) busy = BusyStates.SESSION_EXPIRED_RELOGIN
        val started = startStartupAutoLogin(
            onAcceptedSuccess = {
                when (retry.request) {
                    ModuleReadRequest.ROLLCALL -> rollcall.refresh(alreadyRetriedAfterRecovery = true)
                    ModuleReadRequest.ROLLCALL_HISTORY -> rollcall.refreshHistory(alreadyRetriedAfterRecovery = true)
                    ModuleReadRequest.COURSES -> refreshCourses(alreadyRetriedAfterRecovery = true)
                    ModuleReadRequest.COURSEWARE -> retry.course?.let { course ->
                        courseware.load(
                            course = course,
                            forceRefresh = true,
                            alreadyRetriedAfterRecovery = true,
                        )
                    }
                    ModuleReadRequest.SCHEDULE -> schedule.refresh(alreadyRetriedAfterRecovery = true)
                }
            },
            preserveCachedDataOnFailure = true,
        )
        if (!started) {
            settings.markAutoLoginFailed()
            // busy 可能仍是探针置位的 CHECKING 文案：只复位 RELOGIN 会让
            // ToastBar 永久残留 CHECKING 文案（与成功分支 :693 的条件集对齐）
            if (busy == BusyStates.SESSION_EXPIRED_RELOGIN || busy == BusyStates.CHECKING_LOGIN_STATE) busy = BusyStates.IDLE
            show("自动登录未重复执行，请手动登录")
        }
    }

    fun dispatchModuleRefresh(module: RefreshModule) {
        val now = System.currentTimeMillis()
        val updatedAt = when (module) {
            RefreshModule.ROLLCALL -> rollcall.updatedAtMillis
            RefreshModule.SCORES -> scores.updatedAtMillis
            RefreshModule.COURSES -> academicCache.coursesUpdatedAtMillis
            RefreshModule.NONE -> return
        }
        if (!moduleRefreshTracker.shouldRefresh(module, updatedAt, now)) return
        when (module) {
            RefreshModule.ROLLCALL -> rollcall.refresh()
            RefreshModule.SCORES -> scores.refresh()
            RefreshModule.COURSES -> refreshCourses()
            RefreshModule.NONE -> Unit
        }
    }

    fun onModuleEntered(targetPage: Page) {
        // v84/v94：进入设置下的下一级界面时记录来源页。只在外层页面进入时记录 ——
        // 从它自己的下一级界面（添加地点 / 现场采点）回到本页时，不覆盖原来源。
        if (targetPage in nestedSettingPages && page !in nestedSettingPages &&
            page !in nestedSettingChildPages
        ) {
            nestedReturnPage = page
        }
        // 记录工具页的来源：只有从首页/更多进入时才刷新返回目标；
        // 工具页之间互跳（如成绩→专业排名再回）不覆盖来源。
        if (targetPage in toolPages && (page == Page.HOME || page == Page.MORE)) {
            toolReturnPage = page
        }
        // 运行环境检查的来源页：从「关于」进的要回「关于」，从使用指南进的回使用指南。
        if (targetPage == Page.TUTORIAL_CHECK && page != Page.TUTORIAL_CHECK) {
            tutorialCheckReturnPage = page
        }
        // 账号页隶属「我的」：从首页账号卡的「详情 / 去登录」直接进来时，底栏高亮
        // 也一并切到「我的」，否则人已经在账号页而底栏仍亮在首页。
        if (targetPage == Page.ACCOUNT) navSectionPage = Page.MORE
        page = targetPage
        toast = ""
        // 切换单个页面不再自动刷新数据；全量刷新只发生在进入客户端时。
    }

    // 当前页的返回目标：工具页回来源页（首页进→首页，更多进→更多），
    // 设置下的下一级界面回它的真实来源页（首页卡片进→首页，设置进→设置），
    // 其余保持固定层级（专业排名→成绩、添加地点→课程坐标等）。
    val backTarget = when {
        page in nestedSettingPages -> nestedReturnPage
        page == Page.TUTORIAL_CHECK -> tutorialCheckReturnPage
        page in toolPages -> toolReturnPage
        else -> parentPage(page)
    }

    // —— v12：每次进入客户端（冷启动 / 从后台回到前台）全量刷新一次，45 分钟节流 ——
    // 「进入客户端自动刷新所有界面数据，进入单页面就不自动刷新」。
    // 串行错峰 800ms：多模块同时发起 academic CAS 续登会打两个身份域。
    // v12 修复「第一次登录不自动刷新」两处根因：
    //  1) 旧节流用 SystemClock.elapsedRealtime()，进程重启会归零，而 rememberSaveable
    //     里存的是上个进程的大数 → now-last 为负 → 被误判成「刚刷过」，冷启动直接跳过；
    //  2) 旧 LaunchedEffect 只在 loggedIn 变化时跑一次，那一刻往往仍在
    //     accountTransitionInProgress / cookie 尚未写好，函数开头直接 return，之后再无触发。
    // 现在改用墙钟 + 登录态上升沿强制刷一次，并把「会话可用」纳入 effect key。
    var lastFullRefreshMillis by rememberSaveable { mutableStateOf(0L) }
    var fullRefreshInFlight by remember { mutableStateOf(false) }
    // 首页下拉刷新网站：序号自增，网站页下次进入（或在场时）重载当前页。
    var webRefreshSeq by rememberSaveable { mutableIntStateOf(0) }

    /**
     *冷启动首次刷新前等默认网络真正可用（最多 4 秒，已可用立即返回）。
     * 刚开机时 Wi-Fi 常在关联中、校园网尚未认证，首个请求必然失败，而它紧跟着就会
     * 把「网络连接失败」顶到首页「自动签到」卡片下方。只在首次进入时等待，
     * 之后的前台回切刷新不额外引入延迟。判据与自动续登共用（VALIDATED）。
     */
    suspend fun awaitStartupNetwork(timeoutMillis: Long = 4_000L) {
        awaitDefaultNetworkReady(activity, timeoutMillis)
    }

    fun refreshAllModulesOnEntry(force: Boolean = false, waitForNetwork: Boolean = false) {
        if (!loggedIn || accountTransitionInProgress || cookieHeader.isBlank()) return
        if (fullRefreshInFlight) return
        val now = System.currentTimeMillis()
        val elapsed = now - lastFullRefreshMillis
        // 时间回拨 / 上次进程遗留的旧值会让 elapsed 为负，此时不能当作「刚刷过」。
        if (!force && lastFullRefreshMillis != 0L && elapsed in 0 until 45 * 60 * 1000L) return
        fullRefreshInFlight = true
        lastFullRefreshMillis = now
        workScope.launch(Dispatchers.Main) {
            try {
                if (waitForNetwork) awaitStartupNetwork()
                val steps: List<() -> Unit> = listOf(
                    { rollcall.refresh(showFeedback = false) },
                    { rollcall.refreshHistory() },
                    { schedule.refresh() },
                    { scores.refresh() },
                    { refreshCourses() },
                    { exam.silentRefresh() },
                )
                steps.forEachIndexed { index, step ->
                    if (index > 0) kotlinx.coroutines.delay(800L)
                    if (!loggedIn || accountTransitionInProgress) return@launch
                    step()
                }
            } finally {
                fullRefreshInFlight = false
            }
        }
    }
    // v213：进入客户端不再自动全量刷新，**只在用户手动登录成功时刷一次**。
    // 理由：教务 CAS 风控按请求频次记账，冷启动续登刷新 + 按页进入刷新会叠加打登录，
    // 45 分钟节流挡不住（每个模块都可能各自触发一次登录）。
    // 全量刷新现由 HomeActions.onLogin 成功后 requestFullRefresh() 触发一次；
    // 各页自带的手动刷新保留：课表「刷新」、成绩「刷新成绩」、签到「刷新」、首页底栏重点。
    var loginRefreshSeq by remember { mutableStateOf(0) }
    LaunchedEffect(loginRefreshSeq) {
        if (loginRefreshSeq == 0) return@LaunchedEffect
        // 有当前账号缓存就先显示缓存；没有则立刻联网并显示「正在读取作业…」，
        // 不等 40 秒延迟拉取，也绝不显示上一个账号的旧列表。
        val cacheLoaded = homework.loadCachedSnapshotOnStartup()
        if (!cacheLoaded) homework.refresh()
        homework.schedulePostLoginRefresh()
        refreshAllModulesOnEntry(force = true, waitForNetwork = false)
    }

    LaunchedEffect(startupStartGeneration) {
        if (startupStartGeneration == 0) return@LaunchedEffect
        startStartupSessionRecovery()
    }

    LaunchedEffect(startupSessionReady) {
        if (startupSessionReady) {
            pendingModuleRefresh.release()?.let(::dispatchModuleRefresh)
            homework.loadCachedSnapshotOnStartup()
            homework.schedulePostLoginRefresh()
            // 上次退出时未完成的排名申请：会话就绪后自动续查，不重复提交。
            scores.ranking.resumePendingIfAny()
        }
        // 启动时若有缓存课表，同步一次桌面 Widget（不依赖网络刷新）
        val cached = schedule.cache
        if (startupSessionReady && cached.entries.isNotEmpty()) {
            syncScheduleWidget(
                activity,
                cached.entries,
                cached.termCode,
                inferredCalendar = cached.inferredCalendars[cached.termCode],
                manualWeek = settings.manualAcademicWeek(cached.termCode),
            )
        }
    }

    // v213：首页/签到页的 15 秒轮询已下线（原 repeatOnLifecycle + delay 循环）。
    // 停在首页不再周期性打签到接口；签到数据只由「登录时全量刷新」「签到页刷新按钮」
    // 「签到提醒服务在跑」三条路径更新。

    LaunchedEffect(pendingSessionRetry) {
        val retry = pendingSessionRetry ?: return@LaunchedEffect
        pendingSessionRetry = null
        recoverExpiredModule(retry)
    }

    val downloadingCount = remember(courseware.coursewareItems) {
        courseware.coursewareItems.count { it.downloadStatus == COURSEWARE_STATUS_DOWNLOADING }
    }

    // 监控/课程写路径分组（B6 第二批）：HomeActions 与 MainScreen 装配共用一份，
    // 消除两处调用点逐参重复的 lambda 装配；Now 读取器仍独立传入（世代守卫）。
    val monitorWrites = MonitorWritePath(
        setMonitorRunning = { monitorRunning = it },
        setMonitorTransitionId = { monitorTransitionId = it },
        setMonitorTransitionInProgress = { monitorTransitionInProgress = it },
        setMonitorLastCheckMillis = { monitorLastCheckMillis = it },
        setMonitorConsecutiveFailures = { monitorConsecutiveFailures = it },
        setMonitorLastError = { monitorLastError = it },
    )
    val courseWrites = CoursesWritePath(
        setCourses = { courses = it },
        setSelectedCourseId = { selectedCourseId = it },
        setCoursesLoading = { coursesLoading = it },
        setCoursesRefreshError = { coursesRefreshError = it },
    )

    // 首页登录/登出/停监控协调器：组合作用域普通类，依赖经构造注入（与 SectionState
    // 模式一致）；构造无状态对象，重组重建开销可忽略且始终闭包最新读写器。
    val homeActions = HomeActions(
        activity = activity,
        workScope = workScope,
        settings = settings,
        sessionEpoch = sessionEpoch,
        sessionOwner = sessionOwner,
        pendingModuleRefresh = pendingModuleRefresh,
        scores = scores,
        schedule = schedule,
        exam = exam,
        rollcall = rollcall,
        courseware = courseware,
        show = ::show,
        showWarning = ::showWarning,
        showError = ::showError,
        setBusy = { busy = it },
        busyNow = { busy },
        setAccountTransitionInProgress = { accountTransitionInProgress = it },
        monitorWrites = monitorWrites,
        monitorTransitionInProgressNow = { monitorTransitionInProgress },
        monitorTransitionIdNow = { monitorTransitionId },
        setAcademicCache = { updateAcademicCache(it) },
        courseWrites = courseWrites,
        setPendingSessionRetry = { pendingSessionRetry = it },
        setCookieHeader = { cookieHeader = it },
        setUsername = { username = it },
        setPassword = { password = it },
        setLoggedIn = { loggedIn = it },
        setStartupSessionReady = { startupSessionReady = it },
        clearLoggedOutUi = ::clearLoggedOutUi,
        clearHomeworkForAccountSwitch = homework::clear,
        refreshMonitorHealth = ::refreshMonitorHealth,
        // v213：全量刷新只由手动登录成功触发（seq 自增 → LaunchedEffect 执行一次）。
        requestFullRefresh = { loginRefreshSeq++ },
        // 登录后直接进权限检查；返回固定回「关于」页。
        // 登录成功引导进权限检查：返回时直接回「我的」（用户口径）；
        // 从关于页主动进入仍由 onModuleEntered 记录来源，回关于页。
        onLoginTutorial = { tutorialCheckReturnPage = Page.MORE; page = Page.TUTORIAL_CHECK },
        onRankFirstFetch = { rankFirstFetch.start() },
    )

    MainScreen(
        activity = activity,
        workScope = workScope,
        homeActions = homeActions,
        page = page,
        identity = IdentityUiState(username, password, loggedIn),
        setUsername = { username = it },
        setPassword = { password = it },
        notificationSettings = notificationSettings,
        onNotificationSettingsSaved = { notificationSettings = it },
        status = StatusUiState(toast, toastSeverity, busy, downloadingCount),
        accountTransitionInProgress = accountTransitionInProgress,
        monitor = MonitorUiState(
            monitorRunning,
            monitorConsecutiveFailures,
            monitorLastCheckMillis,
            monitorLastError,
            monitorTransitionInProgress,
            monitorTransitionId,
        ),
        monitorWrites = monitorWrites,
        rollcallSettings = rollcallSettings,
        setRollcallSettings = { rollcallSettings = it },
        themeMode = themeMode,
        setThemeMode = { themeMode = it },
        widgetGuideOpen = widgetGuideOpen,
        setWidgetGuideOpen = { widgetGuideOpen = it },
        widgetPermissionGuideOpen = widgetPermissionGuideOpen,
        setWidgetPermissionGuideOpen = { widgetPermissionGuideOpen = it },
        courseState = CoursesUiState(courses, selectedCourse, coursesLoading, coursesRefreshError),
        courseWrites = courseWrites,
        selectedCourseIds = selectedCourseIds,
        setSelectedCourseIds = { selectedCourseIds = it },
        coursesUpdatedAtMillis = academicCache.coursesUpdatedAtMillis,
        // 「课程与课件」是一行整体状态：取所有课程里最近一次抓到课件的时间，
        // 而不是只取当前选中课程（否则多数时候显示「未记录」，看起来像没刷过）。
        coursewareUpdatedAtMillis = academicCache.coursewareUpdatedAtMillis.values.maxOrNull() ?: 0L,
        examReminder = ExamReminderSettings(
            enabled = settings.examReminderEnabled,
            advanceMinutes = settings.examReminderAdvanceMinutes,
            fullScreenEnabled = settings.examReminderFullScreen,
        ),
        onExamReminderChanged = { reminder ->
            settings.examReminderEnabled = reminder.enabled
            settings.examReminderAdvanceMinutes = reminder.advanceMinutes
            settings.examReminderFullScreen = reminder.fullScreenEnabled
            exam.rescheduleReminders()
            show("考试提醒设置已保存")
            // Android 13+ 通知默认关闭：开启提醒时主动请求通知权限，
            // 否则闹钟触发但通知不显示，用户会以为提醒失效。
            if (reminder.enabled) requestNotificationPermissionIfNeeded()
        },
        onOpenExamAlarmSettings = {
            // 走 ExamReminder 的兜底封装：Android 8-11 无此系统设置页，
            // 直接 startActivity 会 ActivityNotFoundException 崩进程。
            ExamReminder.openExactAlarmSettings(activity)
        },
        onOpenFullScreenSettings = {
            activity.startActivity(ExamReminder.fullScreenSettingsIntent(activity))
        },
        rollcall = rollcall,
        scores = scores,
        exam = exam,
        schedule = schedule,
        courseware = courseware,
        homework = homework,
        settings = settings,
        requireLogin = ::requireLogin,
        show = ::show,
        onModuleEntered = ::onModuleEntered,
        backTarget = backTarget,
        navSection = navSectionPage,
        testNotifications = ::testNotifications,
        onRefreshCourses = { refreshCourses() },
        onOpenBackgroundSettings = ::openBackgroundSettings,
        refreshMonitorHealth = ::refreshMonitorHealth,
        requestNotificationPermissionIfNeeded = ::requestNotificationPermissionIfNeeded,
        requestAuditPermission = ::requestAuditPermission,
        // 首页下拉刷新：刷新登录（探活/过期自动续登）、签到（当前 + 历史）与网站。
        onHomeRefresh = {
            if (requireLogin()) {
                startStartupSessionRecovery()
                rollcall.refresh(showFeedback = false)
                rollcall.refreshHistory()
                webRefreshSeq += 1
            }
        },
        webRefreshSeq = webRefreshSeq,
        scheduleViewRequest = scheduleViewRequest,
        scheduleViewRequestSeq = scheduleViewRequestSeq,
        autoToggleSeq = autoToggleSeq,
    )
}

/**
 * 冷启动等待默认网络真正可用：只读 ConnectivityManager 状态，不发任何请求。
 *
 * 判据必须用 NET_CAPABILITY_VALIDATED（系统已确认该网络能出网），而不是
 * NET_CAPABILITY_INTERNET —— 后者只表示「有网卡、配了默认路由」，Wi-Fi 刚关联、
 * 校园网认证页未通过时同样满足，等待会立刻返回，首个请求照样失败。
 * 自动续登/首刷前把这段窗口等过去，避免首跳必然失败的 IOException 被当成
 * 「登录已过期」。超时照常返回，由调用方按真实结果处理。
 */
private suspend fun awaitDefaultNetworkReady(activity: ComponentActivity, timeoutMillis: Long) {
    val manager = runCatching { activity.getSystemService(ConnectivityManager::class.java) }
        .getOrNull() ?: return
    val deadline = SystemClock.elapsedRealtime() + timeoutMillis
    while (SystemClock.elapsedRealtime() < deadline) {
        val ready = runCatching {
            manager.activeNetwork?.let(manager::getNetworkCapabilities)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }.getOrDefault(false)
        if (ready) return
        delay(250L)
    }
}
