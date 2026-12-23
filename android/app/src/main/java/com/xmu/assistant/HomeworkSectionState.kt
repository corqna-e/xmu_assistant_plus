package com.xmu.assistant

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 作业模块的分块状态（从 MainActivity 组合侧拆出，不引入 ViewModel）。
 *
 * 刷新策略：
 * - 磁盘缓存写在应用专属 filesDir（不是下载目录），启动读缓存立即有数据；
 * - 登录成功后延迟 40 秒拉一次（[schedulePostLoginRefresh]），避开登录瞬间的请求高峰；
 * - 进入作业页 [ensureLoaded] 仍作为兜底：没缓存、没拉取过时才拉；手动刷新随时可用；
 * - 退出登录 / 换号时 [clear] 清空内存并取消在途的延迟拉取，避免把上一个账号的作业留在屏幕上。
 *
 * 会话保护沿用全局世代：结果回填前用 [SessionEpoch.accepts] 校验 owner + generation + cookie，
 * 登出或换号后晚到的结果既不回填也不弹提示。缓存按账号摘要隔离，换号读不到旧账号的缓存。
 */
internal class HomeworkSectionState(
    private val context: Context,
    private val requestGate: RequestGate,
    private val sessionEpoch: SessionEpoch,
    private val sessionOwner: SessionOwner,
    private val scope: CoroutineScope,
    private val loggedIn: () -> Boolean,
    private val cookieHeader: () -> String,
    /** 当前学号；只用来算缓存摘要，不写进文件明文。 */
    private val accountName: () -> String,
    /** 会话过期回调：由组合侧决定是提示重登还是走既有续登通道。 */
    private val onSessionExpired: () -> Unit = {},
    /** 已逾期组时间门：不取最近一次开学（不含夏季小学期）之前的逾期作业；0 表示不设门。 */
    private val overdueGateMillis: () -> Long = { 0L },
) {
    private fun gateOverdue(list: List<HomeworkItem>): List<HomeworkItem> {
        val gate = overdueGateMillis()
        if (gate <= 0L) return list
        return list.filterNot { item ->
            item.state == HomeworkState.OVERDUE &&
                item.deadlineMillis != null &&
                item.deadlineMillis < gate
        }
    }
    var items by mutableStateOf(emptyList<HomeworkItem>())
        private set
    var courseCount by mutableStateOf(0)
        private set
    var academicYear by mutableStateOf("")
        private set
    var failedCourseCount by mutableStateOf(0)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set

    /** 正在提交的作业条目 id；空串表示当前没有在提交。 */
    var submittingId by mutableStateOf("")
        private set

    /** 正在撤回提交的作业条目 id；空串表示当前没有在撤回。 */
    var retractingId by mutableStateOf("")
        private set

    /** 正在读取地址/下载的附件 id；空串表示当前没有在打开附件。 */
    var openingFileKey by mutableStateOf("")
        private set

    /** 本次会话是否已经尝试过拉取；用于「进页面自动拉一次，之后不重复拉」。 */
    var attempted by mutableStateOf(false)
        private set
    /** 本次会话是否已经成功从网络拉过；与「仅命中缓存」区分，避免登录后 40 秒的拉取被缓存跳过。 */
    var networkFetched by mutableStateOf(false)
        private set
    var updatedAtMillis by mutableStateOf(0L)
        private set

    /**
     * 未提交且未逾期的作业数，用于底栏「作业」角标。
     *
     * 直接读 [items] 的派生值，items 变化会自动重组；判定沿用 [HomeworkState.OPEN]，
     * 与服务端 `submitted` / `is_closed` 口径一致，不另设本地过期判断。
     */
    val openCount: Int get() = items.count { it.state == HomeworkState.OPEN }

    private var postLoginJob: Job? = null
    private var cacheLoadJob: Job? = null
    private var refreshJob: Job? = null
    private val actionJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

    private fun trackAction(job: Job) {
        actionJobs += job
        job.invokeOnCompletion { actionJobs -= job }
    }

    /** 请求发起时的快照是否仍是当前会话；换号/登出后旧任务一律静默丢弃。 */
    private fun acceptsSession(request: SessionRequest): Boolean =
        sessionEpoch.accepts(request, cookieHeader(), loggedIn())

    /**
     * 启动/换号后读当前账号的磁盘缓存。只在同一账号、内存为空、且会话有效时应用；
     * 不占请求门（此前误用 launchGatedRequest 提前释放了在飞刷新的门）。
     *
     * @return 是否成功套用了当前账号的本地缓存；false 表示没有可用缓存，调用方应直接联网并显示加载中。
     */
    suspend fun loadCachedSnapshotOnStartup(): Boolean {
        val key = homeworkAccountKey(accountName())
        if (key.isBlank()) return false
        val request = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        cacheLoadJob?.cancel()
        var applied = false
        val job = scope.launch(Dispatchers.IO) {
            val cached = loadHomeworkCache(context, key)
            withContext(Dispatchers.Main) {
                if (!acceptsSession(request)) return@withContext
                if (attempted || items.isNotEmpty() || cached.accountKey != key || cached.items.isEmpty()) return@withContext
                items = gateOverdue(cached.items)
                courseCount = cached.courseCount
                academicYear = cached.academicYear
                failedCourseCount = cached.failedCourseCount
                updatedAtMillis = cached.updatedAtMillis
                attempted = true
                error = ""
                applied = true
            }
        }
        cacheLoadJob = job
        job.join()
        return applied
    }

    /** 登录成功后调用：等 [delayMillis] 再拉一次；换号/登出时 [clear] 会取消，等待期间也复核会话。 */
    fun schedulePostLoginRefresh(delayMillis: Long = 40_000L) {
        postLoginJob?.cancel()
        // 不用 requestGate：等待的 40 秒不能占住作业请求门，否则手动刷新会被卡住。
        val request = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val key = homeworkAccountKey(accountName())
        postLoginJob = scope.launch(Dispatchers.Main) {
            delay(delayMillis)
            // 缓存命中也要拉：只有本次会话已经成功联网拉过才跳过；失败则趁这次重试。
            if (networkFetched) return@launch
            if (key != homeworkAccountKey(accountName())) return@launch
            if (!sessionEpoch.isCurrent(request) || !acceptsSession(request)) return@launch
            refresh()
        }
    }

    /** 进页面调用：没拉过才拉。已登录且已加载时是空操作。 */
    fun ensureLoaded() {
        if (!attempted && !loading) refresh()
    }

    /** 登出/换号：取消所有在飞任务，清空内存与全部门禁状态，旧回调不得再写回新账号。 */
    fun clear() {
        postLoginJob?.cancel()
        postLoginJob = null
        cacheLoadJob?.cancel()
        cacheLoadJob = null
        refreshJob?.cancel()
        refreshJob = null
        actionJobs.forEach { it.cancel() }
        actionJobs.clear()
        items = emptyList()
        courseCount = 0
        academicYear = ""
        failedCourseCount = 0
        error = ""
        attempted = false
        networkFetched = false
        loading = false
        submittingId = ""
        retractingId = ""
        updatedAtMillis = 0L
        openingFileKey = ""
    }

    fun refresh() {
        if (loading || refreshJob?.isActive == true) return
        if (!loggedIn() || cookieHeader().isBlank()) {
            // 未登录不是错误，页面自己会显示登录引导。
            error = ""
            return
        }
        val key = homeworkAccountKey(accountName())
        if (key.isBlank()) return
        // 取消在飞的缓存读取，避免旧缓存晚到覆盖即将到来的网络数据。
        cacheLoadJob?.cancel()
        cacheLoadJob = null
        if (!requestGate.tryStart(GATE_KEY)) return
        loading = true
        error = ""
        val request = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val header = request.cookieHeader
        refreshJob = scope.launchGatedRequest(requestGate, GATE_KEY) {
            val result = runCatching { HomeworkClient(header).fetchHomework() }
            withContext(Dispatchers.Main) {
                val accepted = acceptsSession(request)
                if (isActive) loading = false
                if (!accepted) return@withContext
                attempted = true
                result.fold(
                    onSuccess = { snapshot ->
                        items = gateOverdue(snapshot.items)
                        courseCount = snapshot.courseCount
                        academicYear = snapshot.academicYear
                        failedCourseCount = snapshot.failedCourseCount
                        updatedAtMillis = System.currentTimeMillis()
                        networkFetched = true
                        error = ""
                        persistHomeworkSnapshot(
                            accountKey = key,
                            request = request,
                            items = items,
                            courseCount = courseCount,
                            academicYear = academicYear,
                            failedCourseCount = failedCourseCount,
                            updatedAtMillis = updatedAtMillis,
                        )
                    },
                    onFailure = { failure ->
                        // 会话过期时保留上一次的列表，只提示；清空会让用户以为作业消失了。
                        error = if (failure is MainSessionExpiredException) {
                            ErrorCodes.LOGIN_EXPIRED
                        } else {
                            failure.message ?: ErrorCodes.NETWORK_FAILURE
                        }
                        if (failure is MainSessionExpiredException) onSessionExpired()
                    },
                )
            }
        }
    }

    /**
     * 提交作业：读取用户选中的文件（可多个）与文字说明 → 逐个上传到资源库 →
     * 在作业下一次交付。结果通过 [onResult] 回主线程（成功/失败，附提示文案）；
     * 成功后本条就地改为已提交并落缓存。
     */
    fun submitHomework(
        item: HomeworkItem,
        uris: List<Uri>,
        comment: String,
        onResult: (Boolean, String) -> Unit,
    ) {
        if (submittingId.isNotBlank()) {
            onResult(false, "正在提交上一份作业，请稍候")
            return
        }
        if (uris.isEmpty() && comment.isBlank()) {
            onResult(false, "请填写文字说明或添加附件")
            return
        }
        if (uris.size > MAX_SUBMIT_FILES) {
            onResult(false, "一次最多提交 $MAX_SUBMIT_FILES 个文件")
            return
        }
        if (!loggedIn() || cookieHeader().isBlank()) {
            onResult(false, "尚未登录，请先登录")
            return
        }
        submittingId = item.id
        val request = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val header = request.cookieHeader
        val key = homeworkAccountKey(accountName())
        trackAction(scope.launch(Dispatchers.IO) {
            val result = runCatching {
                val resolver = context.contentResolver
                val files = uris.mapIndexed { index, uri ->
                    var fileName = "作业文件${if (uris.size > 1) "-${index + 1}" else ""}"
                    resolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex >= 0) {
                                cursor.getString(nameIndex)?.takeIf { it.isNotBlank() }?.let { fileName = it }
                            }
                        }
                    }
                    val mimeType = resolver.getType(uri).orEmpty().ifBlank { guessMimeType(fileName) }
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取所选文件：$fileName")
                    HomeworkUploadFile(fileName, mimeType, bytes)
                }
                HomeworkClient(header).submitHomework(item.id, files, comment)
                if (files.isEmpty()) "已提交" else "已提交：${files.first().fileName}" +
                    if (files.size > 1) " 等 ${files.size} 个文件" else ""
            }
            withContext(Dispatchers.Main) {
                // 换号/登出后旧提交回调静默丢弃，不弹「会话已改变」也不清掉新会话的忙碌标志。
                val accepted = acceptsSession(request)
                if (!accepted) return@withContext
                submittingId = ""
                result.fold(
                    onSuccess = { message ->
                        items = items.map {
                            if (it.id == item.id) {
                                it.copy(submitted = true, submitCount = it.submitCount + 1)
                            } else {
                                it
                            }
                        }
                        persistHomeworkSnapshot(
                            accountKey = key,
                            request = request,
                            items = items,
                            courseCount = courseCount,
                            academicYear = academicYear,
                            failedCourseCount = failedCourseCount,
                            updatedAtMillis = System.currentTimeMillis(),
                        )
                        onResult(true, message)
                    },
                    onFailure = { failure ->
                        if (failure is MainSessionExpiredException) {
                            error = ErrorCodes.LOGIN_EXPIRED
                            onSessionExpired()
                        }
                        onResult(false, failure.message ?: ErrorCodes.NETWORK_FAILURE)
                    },
                )
            }
        })
    }

    /** 读取本人提交记录（预览提交 / 识别撤回选项）：结果回主线程，失败文本非空。 */
    fun loadSubmissions(
        activityId: String,
        onResult: (List<HomeworkSubmission>?, String?) -> Unit,
    ) {
        if (!loggedIn() || cookieHeader().isBlank()) {
            onResult(emptyList(), "尚未登录，请先登录")
            return
        }
        val request = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val header = request.cookieHeader
        trackAction(scope.launch(Dispatchers.IO) {
            val result = runCatching { HomeworkClient(header).fetchSubmissions(activityId) }
            withContext(Dispatchers.Main) {
                if (!acceptsSession(request)) return@withContext
                result.fold(
                    onSuccess = { list -> onResult(list, null) },
                    onFailure = { failure ->
                        if (failure is MainSessionExpiredException) onSessionExpired()
                        onResult(null, failure.message ?: ErrorCodes.NETWORK_FAILURE)
                    },
                )
            }
        })
    }

    /**
     * 撤回最新提交（实测 `PUT /api/submissions/{id}/retract`）：撤回后重新读取记录判断状态。
     * 仍有更早的非草稿版本时保持已提交；否则回到未提交。成功后落缓存并回传提示。
     */
    fun retractSubmission(
        item: HomeworkItem,
        submissionId: String,
        onResult: (Boolean, String) -> Unit,
    ) {
        if (submittingId.isNotBlank() || retractingId.isNotBlank()) {
            onResult(false, "正在处理上一条提交，请稍候")
            return
        }
        if (!loggedIn() || cookieHeader().isBlank()) {
            onResult(false, "尚未登录，请先登录")
            return
        }
        retractingId = item.id
        val request = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val header = request.cookieHeader
        val key = homeworkAccountKey(accountName())
        trackAction(scope.launch(Dispatchers.IO) {
            val result = runCatching {
                val client = HomeworkClient(header)
                client.retractSubmission(submissionId)
                client.fetchSubmissions(item.id)
            }
            withContext(Dispatchers.Main) {
                val accepted = acceptsSession(request)
                if (!accepted) return@withContext
                retractingId = ""
                result.fold(
                    onSuccess = { submissions ->
                        val active = submissions.filter { !it.isDraft }
                        val stillSubmitted = active.isNotEmpty()
                        items = items.map {
                            if (it.id == item.id) {
                                it.copy(submitted = stillSubmitted, submitCount = active.size)
                            } else {
                                it
                            }
                        }
                        persistHomeworkSnapshot(
                            accountKey = key,
                            request = request,
                            items = items,
                            courseCount = courseCount,
                            academicYear = academicYear,
                            failedCourseCount = failedCourseCount,
                            updatedAtMillis = System.currentTimeMillis(),
                        )
                        onResult(
                            true,
                            if (stillSubmitted) "已撤回最新提交，仍有更早的提交生效" else "已撤回提交",
                        )
                    },
                    onFailure = { failure ->
                        if (failure is MainSessionExpiredException) {
                            error = ErrorCodes.LOGIN_EXPIRED
                            onSessionExpired()
                        }
                        onResult(false, failure.message ?: ErrorCodes.NETWORK_FAILURE)
                    },
                )
            }
        })
    }

    /**
     * 打开附件：先换取签名地址（`/api/uploads/{id}/url?preview=true`），再尝试下载到应用缓存
     * 并经 FileProvider 交给系统原生应用预览；下载失败/过大时返回签名地址供浏览器打开。
     * 回调参数：(本地 content Uri 或 null, 远端签名地址, 错误文案)。
     */
    fun openAttachment(
        uploadId: String,
        fileName: String,
        onResult: (Uri?, String?, String?) -> Unit,
    ) {
        if (uploadId.isBlank()) {
            onResult(null, null, "附件缺少编号，无法打开")
            return
        }
        if (openingFileKey.isNotBlank()) {
            onResult(null, null, "正在打开上一个附件，请稍候")
            return
        }
        if (!loggedIn() || cookieHeader().isBlank()) {
            onResult(null, null, "尚未登录，请先登录")
            return
        }
        openingFileKey = uploadId
        val request = sessionEpoch.snapshot(sessionOwner, cookieHeader())
        val header = request.cookieHeader
        trackAction(scope.launch(Dispatchers.IO) {
            val result = runCatching {
                val client = HomeworkClient(header)
                val url = client.fetchUploadUrl(uploadId)
                val local = runCatching {
                    val bytes = client.downloadUpload(url)
                    val dir = File(context.cacheDir, PREVIEW_DIR)
                    if (!dir.exists()) dir.mkdirs()
                    val safeName = fileName
                        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
                        .take(80)
                        .ifBlank { "附件" }
                    val target = File(dir, "${uploadId}_$safeName")
                    if (!target.exists() || target.length() != bytes.size.toLong()) {
                        target.writeBytes(bytes)
                    }
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        target,
                    )
                }.getOrNull()
                local to url
            }
            withContext(Dispatchers.Main) {
                val accepted = acceptsSession(request)
                if (!accepted) return@withContext
                openingFileKey = ""
                result.fold(
                    onSuccess = { (localUri, remoteUrl) ->
                        if (localUri == null && remoteUrl.isBlank()) {
                            onResult(null, null, "无法获取附件地址")
                        } else {
                            onResult(localUri, remoteUrl, null)
                        }
                    },
                    onFailure = { failure ->
                        if (failure is MainSessionExpiredException) {
                            error = ErrorCodes.LOGIN_EXPIRED
                            onSessionExpired()
                        }
                        onResult(null, null, failure.message ?: ErrorCodes.NETWORK_FAILURE)
                    },
                )
            }
        })
    }

    /** 写指定账号的磁盘缓存（成功后刷新今日课程组件）；写前复核会话世代，杜绝旧账号晚到写覆盖。 */
    private suspend fun persistHomeworkSnapshot(
        accountKey: String,
        request: SessionRequest,
        items: List<HomeworkItem>,
        courseCount: Int,
        academicYear: String,
        failedCourseCount: Int,
        updatedAtMillis: Long,
    ) {
        if (accountKey.isBlank()) return
        withContext(Dispatchers.IO) {
            if (!sessionEpoch.isCurrent(request)) return@withContext
            saveHomeworkCache(
                context,
                HomeworkCacheSnapshot(
                    accountKey = accountKey,
                    items = items,
                    courseCount = courseCount,
                    academicYear = academicYear,
                    failedCourseCount = failedCourseCount,
                    updatedAtMillis = updatedAtMillis,
                ),
            )
            // 今日课程组件会显示当天的作业截止，缓存更新后同步刷新桌面。
            runCatching { ScheduleWidgetProvider.refreshAll(context) }
        }
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "pdf" -> "application/pdf"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "zip" -> "application/zip"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    private companion object {
        const val GATE_KEY = "homework"
        const val MAX_SUBMIT_FILES = 10
        const val PREVIEW_DIR = "homework_previews"
    }
}
