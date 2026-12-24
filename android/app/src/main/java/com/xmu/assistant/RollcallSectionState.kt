package com.xmu.assistant

import android.app.Activity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * 签到情况模块的独立分块：状态 + 动作（从 XmuAssistantApp 拆分，不引入 ViewModel）。
 *
 * 设计约定（与拆分前行为逐字对齐）：
 * - 状态字段全部 Compose 可观察（mutableStateOf），仅 UI 线程写入；
 *后台线程只读发起时的快照值（避免跨线程读写 MutableState）。
 * - 会话保护：网络回调先经 sessionEpoch.accepts(...) 校验世代再写状态；
 *会话过期时经 setPendingSessionRetry 挂起一次性安全续登（recoverExpiredModule 处理）。
 * - 请求统一走互斥门（RequestGate）：进行中签到 "rollcall"、最近十次 "rollcall_history"。
 * - 网络/IO 用注入的 scope（组合侧 rememberCoroutineScope，随 Activity 销毁取消），
 *不再使用裸 thread{}（防"页面已关还弹 Toast / 写已销毁状态"）。
 */
internal class RollcallSectionState(
    private val activity: Activity,
    private val requestGate: RequestGate,
    private val sessionEpoch: SessionEpoch,
    private val sessionOwner: SessionOwner,
    private val scope: CoroutineScope,
    private val show: (String) -> Unit,
    private val showWarning: (String) -> Unit = show,
    private val showError: (String) -> Unit = show,
    private val requireLogin: () -> Boolean,
    private val loggedIn: () -> Boolean,
    private val cookieHeader: () -> String,
    /** 当前登录用户名：本人明细匹配（user_no==username 或 is_current_user）用。 */
    private val username: () -> String,
    /** 调用方已加载的课程列表（复用免重复拉取；空则客户端自行兜底探测）。 */
    private val coursesProvider: () -> List<CourseSummary>,
    /** 历史签到时间下限（今天以前最近一次开学日零点）；0 表示不设门。 */
    private val historyCutoffMillis: () -> Long = { 0L },
    private val setPendingSessionRetry: (ModuleReadRetry) -> Unit,
    eventsInitial: List<RollcallEvent> = emptyList(),
    updatedAtMillisInitial: Long = 0L,
    /** 历史客户端工厂（测试注入假传输；生产默认 OkHttp 传输，签名与 CoursewareClient 同风格）。 */
    private val createHistoryClient: (String) -> RollcallHistoryClient = { cookieHeader ->
        RollcallHistoryClient(cookieHeader, OkHttpQueryTransport(), { size -> Executors.newFixedThreadPool(size) })
    },
    private val createEngine: (String) -> RollcallEngine = { cookieHeader ->
        val coordinates = RadarCoordinateStore(activity)
        RollcallEngine(cookieHeader, radarCoordinateProvider = { event ->
            coordinates.preferredFor(event.courseId, event.courseTitle)
        })
    },
) {
    /** 最近一次拉到的签到事件列表。 */
    var events by mutableStateOf(eventsInitial)
        private set

    /** 最近一次签到刷新成功的时间戳（毫秒）。 */
    var updatedAtMillis by mutableStateOf(updatedAtMillisInitial)
        private set

    var loading by mutableStateOf(false)
        private set

    var refreshError by mutableStateOf("")
        private set

    // ---- 最近十次签到（历史区块，独立门 "rollcall_history"）----

    var historyItems by mutableStateOf<List<RollcallHistoryItem>>(emptyList())
        private set

    var historyLoading by mutableStateOf(false)
        private set

    var historyError by mutableStateOf("")
        private set

    var historyUpdatedAtMillis by mutableStateOf(0L)
        private set

    /** 首批已显示、剩余条目仍在后台慢速核实加载。 */
    var historyMoreLoading by mutableStateOf(false)
        private set

    /** 是否已成功加载过一次（首次进入自动拉取的判定依据）。 */
    var historyLoaded by mutableStateOf(false)
        private set

    /** 全部历史是否已扫描并核实完；false 时缓存里是部分进度，下次进入自动续接。 */
    private var historyScanComplete = false
    private var historyCacheLoadStarted = false

    /** 强制刷新签到列表。 */
    fun refresh(alreadyRetriedAfterRecovery: Boolean = false, showFeedback: Boolean = true): Boolean {
        if (!requireLogin()) return false
        if (!requestGate.tryStart("rollcall")) return false
        refreshError = ""
        loading = true
        val session = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val accountId = username()
        scope.runModuleRequest(
            requestGate = requestGate,
            gateKey = "rollcall",
            acceptsResult = { sessionEpoch.accepts(session, cookieHeader(), loggedIn()) },
            ioWork = { createEngine(session.cookieHeader).pollWithDetails(accountId) },
            onResult = { result ->
                result.onSuccess { list ->
                    refreshError = ""
                    events = list
                    updatedAtMillis = System.currentTimeMillis()
                    if (showFeedback) show(if (list.isEmpty()) "暂未检测到签到" else "已读取 ${list.size} 条签到")
                }
                result.onFailure { error ->
                    if (sessionExpiryAction(error, alreadyRetriedAfterRecovery) == SessionExpiryAction.RECOVER_ONCE) {
                        refreshError = "登录已过期，正在安全续登"
                        setPendingSessionRetry(ModuleReadRetry(ModuleReadRequest.ROLLCALL))
                    } else {
                        refreshError = refreshFailureMessage(error)
                        if (showFeedback) showError("签到读取失败：$refreshError")
                    }
                }
            },
            releaseLoading = { loading = false },
        )
        return true
    }

    /** 会话失效时仅复位加载中标志（保留已展示数据，供 invalidateMainSessionUi 使用）。 */
    fun clearLoadingState() {
        loading = false
        historyLoading = false
    }

    // ---- 手动「立即进行当前签到」 ----

    /** 强制签到进行中：按钮据此置灰并显示「正在签到…」，同时防重复点击。 */
    var forceAnswering by mutableStateOf(false)
        private set

    /**
     * 无视策略、监控与自动签到开关，把当前进行中的签到全部提交掉。
     *
     * 与自动监控只共用引擎，不复用 processRollcallMonitorPoll：那里有门槛、
     * 开关、去重和轮询间隔，而这里是用户明确要求的「现在就签，签完为止」——
     * 一次点击里「拉列表 → 提交 → 再拉列表」循环到没有待提交项为止。
     * 数字码与雷达坐标仍走引擎既有逻辑：雷达没配课程坐标会明确报错，不猜位置。
     *
     * [onNoActive] 在「点击时就没有进行中的签到」时回调 —— 由 UI 侧去打开监控与
     * 自动签到（那属于首页的开关状态，不在本模块里）。
     */
    fun forceAnswerNow(onNoActive: () -> Unit) {
        if (forceAnswering) return
        if (!requireLogin()) return
        if (!requestGate.tryStart("rollcall_force")) {
            show("上一次立即签到还在进行，请稍候")
            return
        }
        forceAnswering = true
        val session = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val accountId = username()
        scope.runModuleRequest(
            requestGate = requestGate,
            gateKey = "rollcall_force",
            acceptsResult = { sessionEpoch.accepts(session, cookieHeader(), loggedIn()) },
            ioWork = { forceAnswerAll(session, accountId) },
            onResult = { result ->
                result.onSuccess { report ->
                    val unfinished = report.unfinished.entries.map { "${it.key}：${it.value}" }
                    when {
                        !report.hadActive -> show("当前没有进行中的签到")
                        unfinished.isEmpty() ->
                            show(if (report.answered > 0) "已完成 ${report.answered} 项签到" else "当前签到已完成")
                        report.answered > 0 -> showWarning(
                            "已提交 ${report.answered} 项，${unfinished.size} 项未完成：${unfinished.first()}",
                        )
                        else -> showWarning("签到未完成：${unfinished.first()}")
                    }
                    // 没有进行中的签到 → 打开监控与自动签到，由 UI 侧执行
                    if (!report.hadActive) onNoActive()
                    // 结果如何都重拉一次列表，卡片状态与刚提交的结果对齐
                    refresh(showFeedback = false)
                }
                result.onFailure { error ->
                    if (sessionExpiryAction(error, false) == SessionExpiryAction.RECOVER_ONCE) {
                        refreshError = "登录已过期，正在安全续登"
                        setPendingSessionRetry(ModuleReadRetry(ModuleReadRequest.ROLLCALL))
                    } else {
                        showError("立即签到失败：${refreshFailureMessage(error)}")
                    }
                }
            },
            releaseLoading = { forceAnswering = false },
        )
    }

    /** 正在手动提交的记录 ID：只置灰该条卡片的操作，不影响其他签到。 */
    var manualAnsweringId by mutableStateOf<String?>(null)
        private set

    /**
     * 手动提交一条进行中的签到。
     *
     * [code] 非空 → 数字签到，按用户输入的码提交；
     * [coordinate] 非空 → 雷达签到，按指定坐标提交（实时定位或已保存地点）；
     * 两者都给时以 [code] 优先。
     *
     * 返回 null 表示平台已确认成功，否则是可直接展示的失败原因。
     * 在 IO 线程调用（内部不碰界面状态）。
     */
    fun answerManual(rollcallId: String, code: String? = null, coordinate: RadarCoordinate? = null): String? {
        if (!requireLogin()) return "未登录，无法提交签到"
        if (code == null && coordinate == null) return "未指定签到方式"
        val session = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val accountId = username()
        val engine = createEngine(session.cookieHeader)
        val reason = try {
            // 与监控、立即签到共用提交门：同一条记录刚被监控交过就不再写第二遍。
            val submitted = RollcallAnswerGate.answerOnce(
                accountId = accountId,
                cookieHeader = session.cookieHeader,
                rollcallId = rollcallId,
                canAnswer = { sessionEpoch.isCurrent(session) },
                answer = {
                    if (code != null) {
                        engine.answerNumberWithCode(rollcallId, code)
                    } else {
                        engine.answerRadarAt(rollcallId, coordinate!!)
                    }
                },
            )
            if (submitted) null else engine.lastRadarFailure ?: "平台未确认提交结果"
        } catch (_: MainSessionExpiredException) {
            "登录已失效，请重新登录后再试"
        } catch (e: RollcallAnswerRejectedException) {
            "签到被平台拒绝：${e.message.orEmpty()}"
        } catch (e: RollcallAnswerUncertainException) {
            "提交结果未知（HTTP ${e.responseCode}），请到签到记录核实"
        } catch (e: Exception) {
            "签到提交失败：${friendlyMessage(e)}"
        }
        if (reason == null) scope.launch { refresh(showFeedback = false) }
        return reason
    }

    /**
     * 手动签到的界面入口：自带忙碌标记与结果提示，UI 只负责选方式。
     * 提交本身在 IO 线程跑，结果回主线程再提示。
     */
    fun answerManualAsync(
        rollcallId: String,
        code: String? = null,
        coordinate: RadarCoordinate? = null,
        /** 前往签到页据此决定成功动画还是失败清空；旧调用点不传即保持原行为。 */
        onResult: (Boolean, String) -> Unit = { _, _ -> },
    ) {
        if (manualAnsweringId != null) {
            show("上一次手动签到还在提交，请稍候")
            onResult(false, "上一次手动签到还在提交，请稍候")
            return
        }
        if (!requireLogin()) { onResult(false, "未登录"); return }
        manualAnsweringId = rollcallId
        scope.launch {
            val reason = withContext(Dispatchers.IO) { answerManual(rollcallId, code, coordinate) }
            manualAnsweringId = null
            if (reason == null) {
                show("签到已提交")
                onResult(true, "")
            } else {
                showWarning(reason)
                onResult(false, reason)
            }
        }
    }

    /**
     * 扫码签到：二维码里已经带了 rollcallId 与 data，不需要先拉列表。
     * 返回 null 表示提交成功，否则是可直接展示的失败原因。
     * 会在 IO 线程被调用（相机识别后的提交协程），内部不碰界面状态。
     */
    fun answerQrByScan(rollcallId: String, data: String): String? {
        if (!requireLogin()) return "未登录，无法提交签到"
        val session = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val reason = try {
            createEngine(session.cookieHeader).answerQr(rollcallId, data)
        } catch (_: MainSessionExpiredException) {
            "登录已失效，请重新登录后再扫码"
        } catch (e: Exception) {
            "签到提交失败：${friendlyMessage(e)}"
        }
        if (reason == null) {
            // 交完立刻重拉一次，卡片状态和刚提交的结果对齐。
            scope.launch { refresh(showFeedback = false) }
        }
        return reason
    }

    /**
     * 一次点击把进行中的签到全部提交：拉列表 → 提交 → 再拉列表，直到没有待提交项。
     * 已提交过的 id 不再提交（平台回执有延迟，重拉时仍可能显示进行中）。
     */
    private fun forceAnswerAll(session: SessionRequest, accountId: String): ForceAnswerReport {
        val engine = createEngine(session.cookieHeader)
        var hadActive = false
        var answered = 0
        val handled = mutableSetOf<String>()
        val unfinished = linkedMapOf<String, String>()
        var round = 0
        while (round < FORCE_ANSWER_MAX_ROUNDS) {
            round += 1
            val events = engine.pollWithDetails(accountId)
            if (round == 1) hadActive = events.isNotEmpty()
            val pending = events.filter { it.id !in handled && it.awaitingMyAnswer() }
            if (pending.isEmpty()) break
            var progressed = false
            for (event in pending) {
                val label = event.courseTitle.ifBlank { event.type }
                if (event.type != "数字签到" && event.type != "雷达签到") {
                    unfinished[label] = "该类型需手动完成"
                    continue
                }
                var submitted = false
                var reason = ""
                var attempt = 0
                while (!submitted && attempt < FORCE_ANSWER_ATTEMPTS) {
                    if (attempt > 0) Thread.sleep(FORCE_ANSWER_RETRY_GAP_MILLIS)
                    attempt += 1
                    val outcome = runCatching {
                        // 与后台监控共用提交门：监控刚提交成功的同一条记录不再重复写。
                        RollcallAnswerGate.answerOnce(
                            accountId = accountId,
                            cookieHeader = session.cookieHeader,
                            rollcallId = event.id,
                            canAnswer = { sessionEpoch.isCurrent(session) },
                            answer = { engine.answer(event) },
                        )
                    }
                    submitted = outcome.getOrDefault(false)
                    if (!submitted) {
                        val error = outcome.exceptionOrNull()
                        reason = when {
                            error is RollcallAnswerNotSubmittedException -> error.message.orEmpty()
                            error != null -> friendlyMessage(error)
                            else -> engine.lastRadarFailure.orEmpty()
                        }
                        // 本地校验失败（未配坐标/坐标无效）重试也不会变，直接收手
                        if (error is RollcallAnswerNotSubmittedException) break
                    }
                }
                if (submitted) {
                    answered += 1
                    handled += event.id
                    unfinished.remove(label)
                    progressed = true
                } else {
                    unfinished[label] = reason.ifBlank { "平台未确认提交结果" }
                }
            }
            // 一轮下来一条都没提交成功：平台拒绝/坐标缺失，再循环也是同样结果
            if (!progressed) break
        }
        return ForceAnswerReport(hadActive, answered, unfinished)
    }

    private fun withinHistoryCutoff(item: RollcallHistoryItem, cutoff: Long): Boolean =
        cutoff <= 0L || (item.sortKeyMillis != null && item.sortKeyMillis >= cutoff)

    /**
     * 进入历史页 / 冷启动：先把缓存上屏，再每次向前拉最近 20 条（截止到最近一次开学日）。
     * 有缓存也照样发起这轮 20 条刷新，不再等手动下拉；缓存原位更新。
     */
    fun ensureHistoryLoaded() {
        if (!loggedIn() || cookieHeader().isBlank()) return
        if (historyLoading || historyMoreLoading) return
        if (historyItems.isNotEmpty()) {
            refreshHistory(background = true)
            return
        }
        if (historyCacheLoadStarted) return
        historyCacheLoadStarted = true
        val accountId = username()
        val session = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val cutoff = historyCutoffMillis()
        scope.launch(Dispatchers.Main) {
            try {
                val cached = withContext(Dispatchers.IO) {
                    runCatching {
                        loadRollcallHistoryCache(rollcallHistoryCacheFile(activity), accountId)
                    }.getOrNull()
                }
                if (!sessionEpoch.accepts(session, cookieHeader(), loggedIn())) return@launch
                if (cached != null) {
                    val filtered = cached.items.filter { withinHistoryCutoff(it, cutoff) }
                    if (historyItems.isEmpty() && filtered.isNotEmpty()) {
                        historyItems = filtered.sortedWith(historyItemOrder)
                        historyUpdatedAtMillis = cached.fetchedAtMillis
                        historyLoaded = true
                        historyScanComplete = cached.scanComplete
                    }
                }
            } finally {
                historyCacheLoadStarted = false
            }
            if (sessionEpoch.accepts(session, cookieHeader(), loggedIn())) {
                refreshHistory(background = true)
            }
        }
    }

    /**
     * 刷新历史签到：每次向前拉最近 20 条（截止到最近一次开学日）。
     * 先核实最近 7 条并上屏（收起「正在刷新」），其余逐条核实、逐条上屏并落盘；
     * 进程中途被杀时已上屏/已落盘的进度保留，冷启动重进从缓存先显示。
     * 独立互斥门 "rollcall_history"，与进行中签到的 "rollcall" 互不阻塞。
     *
     * [background] 为 true 时是进入页面的自动续接，不提示门占用类的交互消息。
     */
    fun refreshHistory(
        alreadyRetriedAfterRecovery: Boolean = false,
        background: Boolean = false,
    ): Boolean {
        if (!requireLogin()) return false
        if (!requestGate.tryStart("rollcall_history")) {
            if (!background && historyMoreLoading) show("历史签到仍在加载，请稍候")
            return false
        }
        historyError = ""
        historyLoading = true
        historyMoreLoading = false
        val session = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val accountId = username()
        val cutoff = historyCutoffMillis()
        scope.launchGatedRequest(requestGate, "rollcall_history") {
            suspend fun publish(
                items: List<RollcallHistoryItem>,
                fetchedAtMillis: Long,
                scanComplete: Boolean,
            ) {
                val ordered = items
                    .filter { withinHistoryCutoff(it, cutoff) }
                    .sortedWith(historyItemOrder)
                withContext(Dispatchers.Main) {
                    if (sessionEpoch.accepts(session, cookieHeader(), loggedIn())) {
                        historyItems = ordered
                        historyUpdatedAtMillis = fetchedAtMillis
                        historyLoaded = true
                        historyScanComplete = scanComplete
                    }
                }
                withContext(Dispatchers.IO) {
                    // 写前校验会话世代：登出已删缓存文件，晚到的在途写不得复活。
                    if (sessionEpoch.isCurrent(session)) {
                        runCatching {
                            saveRollcallHistoryCache(
                                rollcallHistoryCacheFile(activity),
                                RollcallHistorySnapshot(accountId, fetchedAtMillis, ordered, scanComplete),
                                isSessionCurrent = { sessionEpoch.isCurrent(session) },
                            )
                        }
                    }
                }
            }
            try {
                // 1) 缓存先行：内存空时先显示上次落盘且仍在时间范围内的记录。
                val cached = withContext(Dispatchers.IO) {
                    runCatching {
                        loadRollcallHistoryCache(rollcallHistoryCacheFile(activity), accountId)
                    }.getOrNull()
                }
                val existing = LinkedHashMap<String, RollcallHistoryItem>()
                cached?.items?.forEach { item ->
                    if (item.ownStatus.isNotBlank() && withinHistoryCutoff(item, cutoff)) {
                        existing[item.rollcallId] = item
                    }
                }
                if (existing.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (sessionEpoch.accepts(session, cookieHeader(), loggedIn()) && historyItems.isEmpty()) {
                            historyItems = existing.values.sortedWith(historyItemOrder)
                            historyUpdatedAtMillis = cached?.fetchedAtMillis ?: System.currentTimeMillis()
                            historyLoaded = true
                        }
                    }
                }
                val client = createHistoryClient(session.cookieHeader)
                val courses = coursesProvider()
                // 2) 每次进入/冷启动向前拉最近 20 条（设门：不早于最近一次开学）。
                val recent = client.selectRecentRollcalls(accountId, courses, ROLLCALL_HISTORY_LIMIT, cutoff)
                if (recent.isEmpty()) {
                    publish(existing.values.toList(), System.currentTimeMillis(), scanComplete = true)
                    withContext(Dispatchers.Main) {
                        if (sessionEpoch.accepts(session, cookieHeader(), loggedIn())) {
                            historyLoading = false
                            historyMoreLoading = false
                            historyError = ""
                        }
                    }
                    return@launchGatedRequest
                }
                // 3) 首次加载先核实最近 7 条上屏。
                val firstBatch = recent.take(ROLLCALL_HISTORY_FIRST_BATCH)
                val resolvedFirst = mergeHistoryNumberCodes(
                    client.resolveOwnStatuses(firstBatch, accountId),
                    existing.values.toList(),
                )
                resolvedFirst.forEach { existing[it.rollcallId] = it }
                val rest = recent.drop(ROLLCALL_HISTORY_FIRST_BATCH)
                val firstDone = rest.isEmpty()
                publish(existing.values.toList(), System.currentTimeMillis(), scanComplete = firstDone)
                withContext(Dispatchers.Main) {
                    if (sessionEpoch.accepts(session, cookieHeader(), loggedIn())) {
                        historyLoading = false
                        historyMoreLoading = !firstDone
                    }
                }
                // 4) 其余一条一条核实：每核实一条就上屏并落盘，不并发堆请求。
                rest.forEachIndexed { index, item ->
                    ensureActive()
                    if (!sessionEpoch.isCurrent(session) || !loggedIn()) return@launchGatedRequest
                    val resolvedOne = mergeHistoryNumberCodes(
                        client.resolveOwnStatuses(listOf(item), accountId),
                        existing.values.toList(),
                    )
                    resolvedOne.forEach { existing[it.rollcallId] = it }
                    val done = index == rest.lastIndex
                    publish(existing.values.toList(), System.currentTimeMillis(), scanComplete = done)
                    if (done) {
                        withContext(Dispatchers.Main) {
                            if (sessionEpoch.accepts(session, cookieHeader(), loggedIn())) {
                                historyMoreLoading = false
                                historyError = ""
                            }
                        }
                    } else {
                        delay(160L)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (sessionEpoch.accepts(session, cookieHeader(), loggedIn())) {
                        if (sessionExpiryAction(e, alreadyRetriedAfterRecovery) == SessionExpiryAction.RECOVER_ONCE) {
                            historyError = "登录已过期，正在安全续登"
                            setPendingSessionRetry(ModuleReadRetry(ModuleReadRequest.ROLLCALL_HISTORY))
                        } else {
                            // 失败保留已展示数据与已落盘进度只报错（SWR 语义）。
                            historyError = refreshFailureMessage(e)
                        }
                    }
                }
            } finally {
                // 取消时也要收起加载标志：门已由任务完成回调统一释放，这里只做 UI 收尾。
                withContext(NonCancellable + Dispatchers.Main) {
                    if (sessionEpoch.accepts(session, cookieHeader(), loggedIn())) {
                        historyLoading = false
                        historyMoreLoading = false
                    }
                }
            }
        }
        return true
    }

    /** 登出/换号清理：清内存状态（持久化由调用方一并清理，与拆分前一致）。 */
    fun clearAll() {
        events = emptyList()
        loading = false
        refreshError = ""
        updatedAtMillis = 0L
        // 历史区块与进行中两块同清（磁盘缓存由调用方 deleteRollcallHistoryCacheFile 一并删）
        historyItems = emptyList()
        historyLoading = false
        historyError = ""
        historyUpdatedAtMillis = 0L
        historyMoreLoading = false
        historyLoaded = false
        historyScanComplete = false
        historyCacheLoadStarted = false
    }
}

/** 历史签到按时间倒序，无时间解析结果的排最后（稳定排序保留接口原顺序）。 */
private val historyItemOrder = Comparator<RollcallHistoryItem> { a, b ->
    val aHas = a.sortKeyMillis != null
    val bHas = b.sortKeyMillis != null
    when {
        aHas != bHas -> if (aHas) -1 else 1
        aHas -> (b.sortKeyMillis ?: 0L).compareTo(a.sortKeyMillis ?: 0L)
        else -> 0
    }
}

/** 「立即进行当前签到」一次点击的结果。 */
internal data class ForceAnswerReport(
    /** 点击时是否存在进行中的签到（false → UI 侧去开启监控与自动签到）。 */
    val hadActive: Boolean,
    val answered: Int,
    /** 课名 → 未完成原因；空表示全部完成。 */
    val unfinished: Map<String, String>,
)

/** 最多循环几轮「拉列表 → 提交」：正常一轮就结束，留给平台回执延迟一点余量。 */
private const val FORCE_ANSWER_MAX_ROUNDS = 3

/** 单条签到在一轮里的提交次数（平台瞬时 5xx/超时会重试）。 */
private const val FORCE_ANSWER_ATTEMPTS = 2

private const val FORCE_ANSWER_RETRY_GAP_MILLIS = 1_000L

/** 这条签到现在还需要我提交吗：已截止、已签、迟到、请假都不算。 */
private fun RollcallEvent.awaitingMyAnswer(): Boolean {
    if (isExpired) return false
    if (remainingSeconds != null && remainingSeconds <= 0L) return false
    val own = ownStatus ?: return true
    return !isTerminalRollcallStatus(own)
}
