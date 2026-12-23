package com.xmu.assistant

import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * 作业数据客户端（只读）。
 *
 * 链路与请求预算来自 2026-12-02 的实测（《作业接口0测试报告.md》）：
 * 1. `GET /api/my-courses?page=1&page_size=50` 取课程（`/api/courses` 是 403 陷阱，不要用）；
 * 2. 按 `academic_year.code` 收窄到当前学年，50 门 → 通常 9 门；
 * 3. 逐课 `GET /api/courses/{id}/homework-activities?page=1&page_size=20`。
 *
 * 风控红线（上一次事故的直接教训）：
 * - **没有任何批量端点**，只能逐课查，所以必须先把课程过滤到当前学期；
 * - 串行请求，间隔 ≥600ms，不并发；
 * - 不重试、不自动刷新，只在用户进入作业页或手动点刷新时跑一次；
 * - 单门课失败只记数不中断，全部失败才报错——避免一门课的 403 把整页打成「登录过期」。
 */
internal class HomeworkClient(
    private val cookieHeader: String,
    private val queryTransport: QueryHttpTransport = OkHttpQueryTransport(),
    private val pauseMillis: Long = HOMEWORK_REQUEST_PAUSE_MILLIS,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private val baseUrl = "https://lnt.xmu.edu.cn"

    fun fetchHomework(nowMillis: Long = System.currentTimeMillis()): HomeworkSnapshot {
        // 课程列表本身分页（实测 total 73 / page_size 50 → 2 页）：只拉第 1 页会漏掉
        // 落在第 2 页的当前学期课程，表现为「官网有作业、App 里整门课都没有」。
        val allCourses = mutableListOf<HomeworkCourse>()
        var coursePage = 1
        var coursePages = 1
        var requestCount = 0
        fun pauseBeforeNext() {
            if (requestCount > 0) runCatching { sleep(pauseMillis) }
            requestCount += 1
        }
        while (coursePage <= coursePages && coursePage <= MAX_COURSE_PAGES) {
            pauseBeforeNext()
            val payload = getJson("$baseUrl/api/my-courses?page=$coursePage&page_size=50")
            val list = HomeworkParsing.parseCourses(payload)
            allCourses += list
            coursePages = HomeworkParsing.totalPages(payload, MAX_COURSE_PAGES)
            if (list.isEmpty()) break
            coursePage += 1
        }
        val courses = allCourses.distinctBy { it.id }
        val year = HomeworkParsing.currentAcademicYear(courses)
        // 当前学年 + 缺学年字段的课程都拉：缺字段无法判断是否本学期，宁可多查一门也不漏。
        val current = if (year.isBlank()) {
            courses
        } else {
            courses.filter { it.academicYearCode == year || it.academicYearCode.isBlank() }
        }
        if (current.isEmpty()) {
            return HomeworkSnapshot(emptyList(), courseCount = 0, academicYear = year)
        }

        val items = mutableListOf<HomeworkItem>()
        var failed = 0
        current.forEach { course ->
            var courseFailed = false
            try {
                // 单门课的作业也可能超过一页（实测某课 total 32 → 2 页），必须翻完。
                var page = 1
                var pages = 1
                while (page <= pages && page <= MAX_ACTIVITY_PAGES) {
                    pauseBeforeNext()
                    val payload = getJson(
                        "$baseUrl/api/courses/${course.id}/homework-activities?page=$page&page_size=20",
                    )
                    val parsed = HomeworkParsing.parseActivities(payload, course, nowMillis)
                    items += parsed
                    pages = HomeworkParsing.totalPages(payload, MAX_ACTIVITY_PAGES)
                    if (parsed.isEmpty()) break
                    page += 1
                }
            } catch (expired: MainSessionExpiredException) {
                // 会话真的过期：立刻上抛，不再接着打剩下的课程白等。
                throw expired
            } catch (error: Throwable) {
                courseFailed = true
            }
            if (!courseFailed) {
                // 平台「测试」不在 homework-activities 里，单独查 /exams；失败不连累该课作业。
                try {
                    pauseBeforeNext()
                    items += fetchCourseExams(course, nowMillis)
                } catch (expired: MainSessionExpiredException) {
                    throw expired
                } catch (_: Throwable) {
                    // 测试接口不可用/无权限时保持作业列表正常。
                }
            }
            if (courseFailed) failed += 1
        }
        if (failed == current.size) error(ErrorCodes.NETWORK_FAILURE)
        return HomeworkSnapshot(
            items = items.distinctBy { it.id },
            courseCount = current.size,
            academicYear = year,
            failedCourseCount = failed,
        )
    }

    /** 先查 /exams；仅在端点不可用时回退 /exam-list（不同部署路径略有差异）。 */
    private fun fetchCourseExams(course: HomeworkCourse, nowMillis: Long): List<HomeworkItem> {
        val primary = try {
            getJson("$baseUrl/api/courses/${course.id}/exams")
        } catch (expired: MainSessionExpiredException) {
            throw expired
        } catch (_: Throwable) {
            null
        }
        val payload = if (primary != null) {
            primary
        } else {
            try {
                getJson("$baseUrl/api/courses/${course.id}/exam-list")
            } catch (expired: MainSessionExpiredException) {
                throw expired
            } catch (_: Throwable) {
                return emptyList()
            }
        }
        val items = HomeworkParsing.parseExams(payload, course, nowMillis)
        if (items.isEmpty()) return items
        // 列表接口的考试条目不含本人提交状态与成绩（实测 2026-12-22）：
        // - `/api/course/{cid}/exam-student-status` -> {examId: {studentId: "scored"/"un_submitted"/"un_marked"}}
        // - `/api/courses/{cid}/exam-scores` -> {exam_scores:[{activity_id, score}]}（score 为 null 表示未出分）
        val examStudentId = try {
            pauseForExtra()
            studentId()
        } catch (expired: MainSessionExpiredException) {
            throw expired
        } catch (_: Throwable) {
            ""
        }
        val statuses = if (examStudentId.isNotBlank()) {
            pauseForExtra()
            fetchExamStatusMap(course.id, examStudentId)
        } else {
            emptyMap()
        }
        pauseForExtra()
        val scores = fetchExamScoreMap(course.id)
        return items.map { item ->
            val rawId = item.id.removePrefix("exam-")
            val status = statuses[rawId]
            val score = scores[rawId]
            val hasSubmitted = status != null && status != "un_submitted"
            // 只对已作答的测试补查详情（总分与已作答次数）；未作答的既不可能满分也不耗尽次数。
            val detail = if (hasSubmitted) fetchExamDetail(rawId) else null
            item.copy(
                submitted = if (status != null) status != "un_submitted" else item.submitted,
                scorePublished = score != null,
                score = score.orEmpty(),
                submitCount = if (hasSubmitted) maxOf(item.submitCount, 1) else item.submitCount,
                attemptLimit = detail?.submitTimes ?: item.attemptLimit,
                fullMarks = detail?.totalPoints ?: 0.0,
                attemptsUsed = detail?.submittedTimes ?: 0,
                examDetailLoaded = detail != null,
            )
        }
    }

    /** 测试详情：`/api/exams/{id}` 给 `total_points`（满分，可能不是 100）、`submit_times`（次数上限）、`submitted_times`（已作答次数）。 */
    private fun fetchExamDetail(examId: String): ExamDetail? {
        pauseForExtra()
        val payload = try {
            getJson("$baseUrl/api/exams/$examId")
        } catch (expired: MainSessionExpiredException) {
            throw expired
        } catch (_: Throwable) {
            return null
        }
        val obj = payload as? JSONObject ?: return null
        val total = obj.opt("total_points")?.toString()?.toDoubleOrNull() ?: 0.0
        if (total.isNaN() || total.isInfinite()) return null
        return ExamDetail(
            totalPoints = total.coerceAtLeast(0.0),
            submitTimes = obj.optInt("submit_times", 0).coerceAtLeast(0),
            submittedTimes = obj.optInt("submitted_times", 0).coerceAtLeast(0),
        )
    }

    private data class ExamDetail(
        val totalPoints: Double,
        val submitTimes: Int,
        val submittedTimes: Int,
    )

    private fun pauseForExtra() {
        runCatching { sleep(pauseMillis) }
    }

    private var cachedStudentId: String? = null

    private fun studentId(): String {
        cachedStudentId?.takeIf { it.isNotBlank() }?.let { return it }
        val profile = getJson("$baseUrl/api/profile")
        val id = (profile as? JSONObject)?.opt("id")?.toString().orEmpty()
        if (id.isNotBlank()) cachedStudentId = id
        return id
    }

    private fun fetchExamStatusMap(courseId: String, studentId: String): Map<String, String> {
        val payload = try {
            getJson("$baseUrl/api/course/$courseId/exam-student-status")
        } catch (expired: MainSessionExpiredException) {
            throw expired
        } catch (_: Throwable) {
            return emptyMap()
        }
        val root = payload as? JSONObject ?: return emptyMap()
        val result = mutableMapOf<String, String>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val examId = keys.next()
            val row = root.optJSONObject(examId) ?: continue
            val status = row.optString(studentId)
            if (status.isNotBlank()) result[examId] = status
        }
        return result
    }

    private fun fetchExamScoreMap(courseId: String): Map<String, String> {
        val payload = try {
            getJson("$baseUrl/api/courses/$courseId/exam-scores")
        } catch (expired: MainSessionExpiredException) {
            throw expired
        } catch (_: Throwable) {
            return emptyMap()
        }
        val array = (payload as? JSONObject)?.optJSONArray("exam_scores") ?: return emptyMap()
        val result = mutableMapOf<String, String>()
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val examId = obj.opt("activity_id")?.toString().orEmpty()
            if (examId.isBlank() || obj.isNull("score")) continue
            val text = HomeworkParsing.formatExamScore(obj.opt("score")) ?: continue
            result[examId] = text
        }
        return result
    }

    /**
     * 附件预览/下载（实测 2026-12-22）：
     * `GET /api/uploads/{id}/url?preview=true` 返回 c-media 签名地址（`{url}`，自带 token/name）。
     * 拿到签名地址后直接下载到应用缓存再经 FileProvider 打开；下载失败则交给浏览器打开签名地址。
     */
    fun fetchUploadUrl(uploadId: String): String {
        val request = lntRequestBuilder("$baseUrl/api/uploads/$uploadId/url?preview=true")
            .get()
            .build()
        val text = executeForBody(XmuHttpClients.download, request, "读取附件地址")
        val url = runCatching { JSONObject(text).optString("url") }.getOrNull().orEmpty().trim()
        if (url.isBlank()) error("附件地址为空")
        return url
    }

    /** 下载签名附件地址内容；超过本地预览上限时抛错（调用方回退网页打开）。 */
    fun downloadUpload(url: String): ByteArray {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "*/*")
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        if (cookieHeader.isNotBlank() && host.endsWith("xmu.edu.cn")) {
            builder.header("Cookie", cookieHeader)
        }
        val response = try {
            XmuHttpClients.download.newCall(builder.build()).execute()
        } catch (io: IOException) {
            error(ErrorCodes.NETWORK_FAILURE)
        }
        response.use {
            if (it.code == 401) throw MainSessionExpiredException()
            if (!it.isSuccessful) error("附件下载失败（${it.code}）")
            val body = it.body ?: error("附件下载失败")
            if (body.contentLength() > MAX_LOCAL_DOWNLOAD_BYTES) error("附件较大，改用网页打开")
            val bytes = body.bytes()
            if (bytes.size > MAX_LOCAL_DOWNLOAD_BYTES) error("附件较大，改用网页打开")
            return bytes
        }
    }

    /**
     * 提交作业（实测链路，2026-12-21 / 2026-12-22）：
     * 1. 逐个文件 `POST /api/uploads`（`parent_type=homework`）申请上传，拿到 `id` 与 `upload_url`；
     * 2. `PUT upload_url` multipart（字段 `file`）把文件传到上传中心；
     * 3. `POST /api/course/activities/{activityId}/submissions`，请求体 `uploads`（上传 id 数组）+ `comment` 正式交付。
     *
     * 支持多文件/图片与文字说明（两者至少一项）。实测 2 文件 + comment 一次提交成功。
     * 任何一步会话失效都抛 [MainSessionExpiredException]，其它失败抛带提示的异常。
     */
    fun submitHomework(
        activityId: String,
        files: List<HomeworkUploadFile>,
        comment: String,
    ) {
        val text = comment.trim()
        if (files.isEmpty() && text.isEmpty()) error("请填写文字说明或添加附件")
        files.forEach { file ->
            if (file.bytes.isEmpty()) error("文件为空：${file.fileName}")
            if (file.bytes.size > MAX_SUBMIT_BYTES) error("文件过大（上限 50 MB）：${file.fileName}")
        }
        val client = XmuHttpClients.download
        val uploadIds = files.map { file ->
            val created = createUpload(client, file.fileName, file.bytes.size, file.mimeType)
            putUpload(client, created.second, file.fileName, file.mimeType, file.bytes)
            created.first
        }
        createSubmission(client, activityId, uploadIds, text)
    }

    /**
     * 读取本人提交记录：先 `/api/profile` 取当前用户 id，再
     * `GET /api/activities/{activityId}/students/{uid}/submission_list`。
     * 记录含 can_retract（能否撤回）、is_draft、uploads 等，供「预览提交 / 撤回提交」使用。
     */
    fun fetchSubmissions(activityId: String): List<HomeworkSubmission> {
        val profile = getJson("$baseUrl/api/profile")
        val studentId = (profile as? JSONObject)?.opt("id")?.toString().orEmpty()
        if (studentId.isBlank()) error("平台未返回用户 ID")
        val payload = getJson("$baseUrl/api/activities/$activityId/students/$studentId/submission_list")
        return HomeworkParsing.parseSubmissionList(payload)
    }

    /**
     * 撤回提交（实测 2026-12-22）：`PUT /api/submissions/{submissionId}/retract`。
     *
     * 服务端把该版本转为草稿（返回 201「作业草稿已经保存」）；若更早还有非草稿版本，
     * 作业状态仍是已交，否则回到未交。调用方需重新读取提交记录判断最终状态。
     */
    fun retractSubmission(submissionId: String) {
        val request = lntRequestBuilder("$baseUrl/api/submissions/$submissionId/retract")
            .header("Content-Type", "application/json; charset=utf-8")
            .put("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeForBody(XmuHttpClients.download, request, "撤回提交")
    }

    private fun createUpload(
        client: okhttp3.OkHttpClient,
        fileName: String,
        size: Int,
        mimeType: String,
    ): Pair<Any, String> {
        val payload = JSONObject().apply {
            put("name", fileName)
            put("size", size.toLong())
            put("parent_type", "homework")
            put("storage_type", "MEDIA")
            put("transcoder", "MEDIA")
        }.toString()
        val request = lntRequestBuilder("$baseUrl/api/uploads")
            .header("Content-Type", "application/json; charset=utf-8")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val text = executeForBody(client, request, "上传申请")
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: error("上传申请返回异常")
        val uploadId = obj.opt("id") ?: error("上传申请缺少文件 id")
        val uploadUrl = obj.optString("upload_url").ifBlank { obj.optString("url") }
        if (uploadUrl.isBlank()) error("上传申请缺少上传地址")
        return uploadId to uploadUrl
    }

    private fun putUpload(
        client: okhttp3.OkHttpClient,
        uploadUrl: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ) {
        val part = bytes.toRequestBody(mimeType.takeIf { it.isNotBlank() }?.toMediaTypeOrNull())
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, part)
            .build()
        val builder = Request.Builder()
            .url(uploadUrl)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "*/*")
            .put(multipart)
        // 上传中心是另一台主机（c-media），只在其同属 xmu.edu.cn 时附带会话 Cookie。
        val host = runCatching { java.net.URI(uploadUrl).host.orEmpty().lowercase() }.getOrDefault("")
        if (cookieHeader.isNotBlank() && host.endsWith("xmu.edu.cn")) {
            builder.header("Cookie", cookieHeader)
        }
        executeForBody(client, builder.build(), "上传文件")
    }

    private fun createSubmission(
        client: okhttp3.OkHttpClient,
        activityId: String,
        uploadIds: List<Any>,
        comment: String,
    ) {
        val uploads = JSONArray()
        uploadIds.forEach { uploads.put(it) }
        val payload = JSONObject().apply {
            put("comment", comment)
            put("is_draft", false)
            put("slides", JSONArray())
            put("uploads", uploads)
        }.toString()
        val request = lntRequestBuilder("$baseUrl/api/course/activities/$activityId/submissions")
            .header("Content-Type", "application/json; charset=utf-8")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        executeForBody(client, request, "提交作业")
    }

    private fun lntRequestBuilder(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
        if (cookieHeader.isNotBlank()) builder.header("Cookie", cookieHeader)
        return builder
    }

    private fun executeForBody(client: okhttp3.OkHttpClient, request: Request, action: String): String {
        val response: Response = try {
            client.newCall(request).execute()
        } catch (io: IOException) {
            error(ErrorCodes.NETWORK_FAILURE)
        }
        response.use {
            val text = it.body?.string().orEmpty()
            if (it.code == 401) throw MainSessionExpiredException()
            if (it.code in 300..399 && isIdentityRedirect(it.request.url.toString(), it.header("Location"))) {
                throw MainSessionExpiredException()
            }
            if (it.code !in 200..299) {
                val serverMessage = runCatching { JSONObject(text).optString("message") }.getOrNull().orEmpty().trim()
                throw IllegalStateException(serverMessage.ifBlank { "${action}失败（${it.code}）" })
            }
            return text
        }
    }

    private fun getJson(url: String): Any {
        val headers = linkedMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13) Mobile Safari/537.36",
            "Accept-Language" to "zh-CN,zh;q=0.9",
            "Accept" to "application/json, text/plain, */*",
            "X-Requested-With" to "XMLHttpRequest",
        )
        if (cookieHeader.isNotBlank()) headers["Cookie"] = cookieHeader
        val response = try {
            queryTransport.execute(
                QueryHttpRequest(
                    url = url,
                    method = "GET",
                    headers = headers,
                    operation = NetworkOperation.COURSES,
                ),
            )
        } catch (io: IOException) {
            error(ErrorCodes.NETWORK_FAILURE)
        }
        if (response.code == 401) throw MainSessionExpiredException()
        // 会话过期时平台返回 302 跳身份域（query 客户端不自动跟随）。
        if (response.code in 300..399 && isIdentityRedirect(response.url, response.location)) {
            throw MainSessionExpiredException()
        }
        if (response.code !in 200..299) error(ErrorCodes.NETWORK_FAILURE)
        if (isKnownLoginForm(response.body)) throw MainSessionExpiredException()
        val body = response.body.trimStart()
        if (body.isEmpty()) error(ErrorCodes.NETWORK_FAILURE)
        return runCatching {
            if (body.startsWith("[")) JSONArray(body) else JSONObject(body)
        }.getOrElse { error(ErrorCodes.NETWORK_FAILURE) }
    }

    companion object {
        /**
         * 逐课请求之间的间隔。
         *
         * 实测 9 门课串行约 6 秒；这个值不是「越快越好」——上一次把登录接口当调试器，
         * 4 分钟打了 15 次就被风控冻号。宁可慢。
         */
        const val HOMEWORK_REQUEST_PAUSE_MILLIS = 600L
        const val MAX_COURSE_PAGES = 20
        const val MAX_ACTIVITY_PAGES = 20
        const val MAX_SUBMIT_BYTES = 50 * 1024 * 1024
        /** 附件本地预览下载上限；超过改走网页打开。 */
        const val MAX_LOCAL_DOWNLOAD_BYTES = 20 * 1024 * 1024
        private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 13) Mobile Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
