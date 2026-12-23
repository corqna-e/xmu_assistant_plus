package com.xmu.assistant

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

/**
 * 作业状态。
 *
 * 判定依据来自 2026-12-02 的真实接口实测（见《作业接口0测试报告.md》）：
 * - 先看 `submitted`，已提交就是「已提交」，与是否还能改无关；
 * - 未提交时看 `is_closed`：false = 进行中，true = 已逾期。
 * - `is_in_progress` 字段实测恒为 false，**不可用**，这里刻意不读它。
 */
internal enum class HomeworkState { OPEN, SUBMITTED, OVERDUE }

/** 作业附件的展示信息；`id` 用于换取签名地址后预览/下载。 */
internal data class HomeworkAttachment(
    val id: String,
    val name: String,
    val type: String = "",
)

/** 一门课的作业条目。字段与 `/api/courses/{id}/homework-activities` 一一对应。 */
internal data class HomeworkItem(
    val id: String,
    val courseId: String,
    val courseName: String,
    val title: String,
    val deadlineMillis: Long?,
    val submitted: Boolean,
    val closed: Boolean,
    val scorePublished: Boolean,
    val score: String,
    val homeworkType: String,
    val description: String,
    val submitCount: Int,
    /** 附件（带 id 可预览/下载；接口 `uploads` 常为空，字段结构按多种常见键兜底解析）。 */
    val attachments: List<HomeworkAttachment> = emptyList(),
    /** 活动 data.allow_retract：教师允许学生撤回提交（真正能否撤回还看提交记录 can_retract）。 */
    val allowRetract: Boolean = false,
    /** 测试/练习：`is_practice_mode`（实测 submit_times=0 时恒为 true）。 */
    val isPracticeMode: Boolean = false,
    /** 测试/练习允许提交次数；0 表示不限次数。 */
    val attemptLimit: Int = 0,
    /** 测试满分（`/api/exams/{id}` 的 `total_points`，不恒为 100）。 */
    val fullMarks: Double = 0.0,
    /** 测试已作答次数（`/api/exams/{id}` 的 `submitted_times`）。 */
    val attemptsUsed: Int = 0,
    /** 是否已取到测试详情；取不到或既无满分又无次数上限时退回 `submitted` 口径。 */
    val examDetailLoaded: Boolean = false,
) {
    /** 测试成绩是否达到满分；拿不到满分数据时为 false。 */
    val examScoreIsFull: Boolean
        get() = homeworkType == "exam" && fullMarks > 0.0 &&
            (score.toDoubleOrNull()?.let { it + 0.01 >= fullMarks } ?: false)

    /**
     * 测试是否算「已完成」：只有拿到满分，或用尽答题次数，才移入已提交。
     * 拿不到判定依据时退回服务端 `submitted`，避免详情接口失败把所有测试打成未完成。
     */
    val examCompleted: Boolean
        get() {
            if (homeworkType != "exam") return submitted
            if (!examDetailLoaded || (fullMarks <= 0.0 && attemptLimit <= 0)) return submitted
            return examScoreIsFull || (attemptLimit > 0 && attemptsUsed >= attemptLimit)
        }

    val state: HomeworkState
        get() = when {
            (if (homeworkType == "exam") examCompleted else submitted) -> HomeworkState.SUBMITTED
            !closed -> HomeworkState.OPEN
            else -> HomeworkState.OVERDUE
        }
}

/** 待上传的作业文件（已读入内存；上传时 multipart 字段名固定 file）。 */
internal data class HomeworkUploadFile(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
)

/** 提交记录中的一个附件（实测 `/api/activities/{id}/students/{uid}/submission_list`）。 */
internal data class HomeworkSubmissionFile(
    val id: String,
    val name: String,
    val type: String,
    val size: Long,
)

/**
 * 一次作业提交记录。
 *
 * - `canRetract` 来自记录自身的 `can_retract`（与活动 `data.allow_retract` 共同决定能否撤回）；
 * - `isDraft` 为 true 的是已撤回/草稿版本，不当作已提交展示；
 * - 列表接口按提交时间倒序返回，`isLatestVersion` 标记当前生效版本。
 */
internal data class HomeworkSubmission(
    val id: String,
    val comment: String,
    val submittedAtMillis: Long?,
    val uploads: List<HomeworkSubmissionFile>,
    val canRetract: Boolean,
    val isDraft: Boolean,
    val isLatest: Boolean,
)

/** 课程条目：作业页只需要 id / 名称 / 所属学年，用于把 50 门历史课收窄到当前学期。 */
internal data class HomeworkCourse(
    val id: String,
    val name: String,
    val academicYearCode: String,
)

/** 一次完整拉取的结果。课程数用于「共 N 门课」这类说明，失败数用于提示部分课程没取到。 */
internal data class HomeworkSnapshot(
    val items: List<HomeworkItem>,
    val courseCount: Int,
    val academicYear: String = "",
    val failedCourseCount: Int = 0,
)

internal object HomeworkParsing {
    private val tagPattern = Regex("<[^>]+>")
    private val spacePattern = Regex("[ \\t\\u00A0]+")
    private val breakPattern = Regex("(?i)<br\\s*/?>")
    private val parBreakPattern = Regex("(?i)</p\\s*>")

    /**
     * 解析课程列表。
     *
     * `academic_year.code` 是「2026」这种四位年份字符串，实际按数值取最大的那一年作为当前学期；
     * 拿不到年份的课程（字段缺失）不参与收窄，只在全部课程都缺年份时兜底使用。
     */
    fun parseCourses(payload: Any): List<HomeworkCourse> {
        val raw = when (payload) {
            is org.json.JSONArray -> (0 until payload.length()).mapNotNull { payload.opt(it) }
            is JSONObject -> listOf("courses", "data", "items", "list")
                .firstNotNullOfOrNull { key -> payload.optJSONArray(key) }
                ?.let { array -> (0 until array.length()).mapNotNull { array.opt(it) } }
                .orEmpty()
            else -> emptyList()
        }
        return raw.mapNotNull { entry ->
            val obj = entry as? JSONObject ?: return@mapNotNull null
            val id = obj.opt("id")?.toString().orEmpty()
            val name = obj.optString("name").ifBlank { obj.optString("course_name") }
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            val year = obj.optJSONObject("academic_year")?.optString("code").orEmpty()
            HomeworkCourse(id = id, name = name, academicYearCode = year)
        }
    }

    /**
     * 列表接口返回的总页数：优先读 `pages`，缺失时用 `total / page_size` 估算。
     * 分页字段异常时按 1 页处理，避免一次拉全文。
     */
    fun totalPages(payload: Any, maxPages: Int = 50): Int {
        val root = payload as? JSONObject ?: return 1
        val pages = root.optInt("pages", 0)
        if (pages > 0) return pages.coerceAtMost(maxPages)
        val total = root.optInt("total", 0)
        val size = root.optInt("page_size", root.optInt("pageSize", 0))
        if (total > 0 && size > 0) return ((total + size - 1) / size).coerceIn(1, maxPages)
        return 1
    }

    /** 当前学年：取所有课程里最大的四位年份；全部缺失时返回空串（调用方退化为不筛选）。 */
    fun currentAcademicYear(courses: List<HomeworkCourse>): String =
        courses.map { it.academicYearCode }
            .filter { it.length == 4 && it.all(Char::isDigit) }
            .maxOrNull()
            .orEmpty()

    /**
     * 解析某门课的作业列表。
     *
     * 数据键是 **`homework_activities`**——写成 `activities` 会静默拿到空列表，是最容易踩的坑。
     */
    fun parseActivities(
        payload: Any,
        course: HomeworkCourse,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<HomeworkItem> {
        val root = payload as? JSONObject ?: return emptyList()
        val array = root.optJSONArray("homework_activities") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            parseItem(array.optJSONObject(index) ?: return@mapNotNull null, course, nowMillis)
        }
    }

    private fun parseItem(obj: JSONObject, course: HomeworkCourse, nowMillis: Long): HomeworkItem? {
        val id = obj.opt("id")?.toString().orEmpty()
        val title = obj.optString("title").ifBlank { obj.optString("name") }
        if (id.isBlank() || title.isBlank()) return null
        // deadline 与 end_time 实测同值；任一缺失时互为兜底。
        val deadline = parseUtcMillis(obj.optString("deadline"))
            ?: parseUtcMillis(obj.optString("end_time"))
        val submitted = obj.optBoolean("submitted", false)
        // 未给 is_closed 时用截止时间推断，避免把已过期作业误判成进行中。
        val closed = obj.optBoolean("is_closed", false) || (deadline != null && deadline <= nowMillis)
        val data = obj.optJSONObject("data")
        return HomeworkItem(
            id = id,
            courseId = course.id,
            courseName = course.name,
            title = title,
            deadlineMillis = deadline,
            submitted = submitted,
            closed = closed,
            scorePublished = obj.optBoolean("score_published", false),
            score = obj.optString("score_percentage"),
            homeworkType = data?.optString("homework_type").orEmpty(),
            description = htmlToPlainText(data?.optString("description").orEmpty()),
            submitCount = obj.optInt("user_submit_count", 0),
            attachments = parseAttachments(obj.optJSONArray("uploads")),
            allowRetract = data?.optBoolean("allow_retract", false) ?: false,
        )
    }

    /**
     * 解析某门课的「测试」列表（`/api/courses/{id}/exams`，也兼容 `exam-list` 的 `exams` 键）。
     *
     * 实测字段：`id` / `title` / `start_time` / `end_time` / `submitted`；
     * 与作业合并时 id 加 `exam-` 前缀，避免与作业表自增 id 撞车。
     */
    fun parseExams(
        payload: Any,
        course: HomeworkCourse,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<HomeworkItem> {
        val root = payload as? JSONObject ?: return emptyList()
        val array = sequenceOf("exams", "exam_list", "exam_activities", "activities")
            .firstNotNullOfOrNull { key -> root.optJSONArray(key) }
            ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            parseExamItem(array.optJSONObject(index) ?: return@mapNotNull null, course, nowMillis)
        }
    }

    private fun parseExamItem(obj: JSONObject, course: HomeworkCourse, nowMillis: Long): HomeworkItem? {
        val rawId = obj.opt("id")?.toString().orEmpty()
        val title = obj.optString("title").ifBlank { obj.optString("name") }
        if (rawId.isBlank() || title.isBlank()) return null
        val deadline = parseUtcMillis(obj.optString("end_time"))
            ?: parseUtcMillis(obj.optString("deadline"))
            ?: parseUtcMillis(obj.optString("endTime"))
        val submitted = optBooleanLoose(obj, "submitted", "is_submitted", "user_submitted")
        val closed = optBooleanLoose(obj, "is_closed", "closed") || (deadline != null && deadline <= nowMillis)
        val data = obj.optJSONObject("data")
        val score = data?.optString("score").orEmpty().ifBlank { obj.optString("score") }
        val scorePublished = data?.optBoolean("score_published", false) ?: false
        val submitTimes = obj.optInt("submit_times", 0)
        // 前端口径（cm_app.js）：isPracticeMode = (0 === submitTimes)；实测接口也直接给 is_practice_mode。
        val practice = if (obj.has("is_practice_mode")) {
            optBooleanLoose(obj, "is_practice_mode")
        } else {
            submitTimes == 0
        }
        return HomeworkItem(
            id = "exam-$rawId",
            courseId = course.id,
            courseName = course.name,
            title = title,
            deadlineMillis = deadline,
            submitted = submitted,
            closed = closed,
            scorePublished = scorePublished,
            score = score.takeIf { it.isNotBlank() && !it.equals("null", true) }.orEmpty(),
            homeworkType = "exam",
            description = htmlToPlainText(data?.optString("description").orEmpty()),
            submitCount = if (submitted) 1 else 0,
            attachments = parseAttachments(obj.optJSONArray("uploads")),
            isPracticeMode = practice,
            attemptLimit = submitTimes.coerceAtLeast(0),
        )
    }

    /**
     * 解析学生本人提交记录列表（`/api/activities/{aid}/students/{uid}/submission_list` -> `{list:[...]}`）。
     * uploads 元素含 id/name/type/size；can_retract 决定是否显示「撤回提交」。
     */
    fun parseSubmissionList(payload: Any): List<HomeworkSubmission> {
        val root = payload as? JSONObject ?: return emptyList()
        val array = root.optJSONArray("list") ?: root.optJSONArray("submissions") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            val id = obj.opt("id")?.toString().orEmpty()
            if (id.isBlank()) return@mapNotNull null
            val uploads = obj.optJSONArray("uploads")?.let { list ->
                (0 until list.length()).mapNotNull { uploadIndex ->
                    val item = list.optJSONObject(uploadIndex) ?: return@mapNotNull null
                    val uploadId = item.opt("id")?.toString().orEmpty()
                    val name = item.optString("name").ifBlank { "文件" }
                    HomeworkSubmissionFile(
                        id = uploadId,
                        name = name,
                        type = item.optString("type"),
                        size = item.optLong("size", 0L),
                    )
                }
            }.orEmpty()
            HomeworkSubmission(
                id = id,
                comment = obj.optString("comment").trim(),
                submittedAtMillis = parseUtcMillis(obj.optString("submitted_at"))
                    ?: parseUtcMillis(obj.optString("created_at")),
                uploads = uploads,
                canRetract = obj.optBoolean("can_retract", false),
                isDraft = obj.optBoolean("is_draft", false),
                isLatest = obj.optBoolean("is_latest_version", false),
            )
        }
    }

    /** 布尔字段兼容 true/false、1/0、"true"/"false" 几种服务端写法。 */
    private fun optBooleanLoose(obj: JSONObject, vararg keys: String): Boolean {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            return when (value) {
                is Boolean -> value
                is Number -> value.toInt() != 0
                is String -> value.trim().lowercase() in setOf("true", "1", "yes", "y")
                else -> false
            }
        }
        return false
    }

    /** uploads 实测多为 []；有值时带 id/name/type，供详情页查看附件（无 id 的旧结构只留名字）。 */
    private fun parseAttachments(array: JSONArray?): List<HomeworkAttachment> {
        if (array == null || array.length() == 0) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val value = array.opt(index) ?: return@mapNotNull null
            when (value) {
                is JSONObject -> {
                    val name = listOf("name", "filename", "fileName", "title", "original_name")
                        .firstNotNullOfOrNull { key -> value.optString(key).takeIf { it.isNotBlank() } }
                        ?: return@mapNotNull null
                    val id = value.opt("id")?.toString().orEmpty()
                    val type = value.optString("type").ifBlank { value.optString("mime_type") }
                    HomeworkAttachment(id = id, name = name, type = type)
                }
                is String -> value.takeIf { it.isNotBlank() }?.let { HomeworkAttachment("", it) }
                else -> null
            }
        }
    }

    /** 考试成绩：接口给 100.0 / 95.5 这类数字，去掉多余的 .0 再展示。 */
    fun formatExamScore(value: Any?): String? {
        val number = when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        } ?: return null
        if (number.isNaN() || number.isInfinite()) return null
        val rounded = kotlin.math.round(number * 100.0) / 100.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            java.math.BigDecimal.valueOf(rounded).stripTrailingZeros().toPlainString()
        }
    }

    /**
     * 截止时间统一按 UTC 解析。
     *
     * 平台返回形如 `2026-11-26T04:30:00Z`；如果按本地时间理解会整整差 8 小时，
     * 表现为「明明还没到点却显示已逾期」。无时区的字符串才退回本地时间。
     */
    fun parseUtcMillis(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.equals("null", ignoreCase = true)) return null
        runCatching { return Instant.parse(text).toEpochMilli() }
        if (text.length >= 19) {
            runCatching {
                return LocalDateTime.parse(text.substring(0, 19))
                    .atZone(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            }
        }
        return null
    }

    /** 富文本描述转纯文本：列表页只做预览，不渲染 HTML。 */
    fun htmlToPlainText(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(breakPattern, "\n")
            .replace(parBreakPattern, "\n")
            .replace(tagPattern, " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(spacePattern, " ")
            .lines()
            .joinToString("\n") { it.trim() }
            .trim()
    }
}

/** 测试类型/次数标签：练习模式（不限/限 N 次）或普通测试（不限/限 N 次）。 */
internal fun examModeLabel(isPracticeMode: Boolean, attemptLimit: Int): String = when {
    isPracticeMode && attemptLimit <= 0 -> "练习模式 · 不限次数"
    isPracticeMode -> "练习模式 · 限 $attemptLimit 次"
    attemptLimit <= 0 -> "不限次数"
    else -> "限 $attemptLimit 次"
}

/** 截止时间的人话表达；过期条目由调用方决定是否前置「已逾期」。 */
internal fun homeworkDeadlineLabel(
    deadlineMillis: Long?,
    nowMillis: Long = System.currentTimeMillis(),
): String {
    val millis = deadlineMillis ?: return "无截止时间"
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val time = at.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (at.toLocalDate()) {
        today -> "今天 $time"
        today.plusDays(1) -> "明天 $time"
        today.minusDays(1) -> "昨天 $time"
        else -> at.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }
}
