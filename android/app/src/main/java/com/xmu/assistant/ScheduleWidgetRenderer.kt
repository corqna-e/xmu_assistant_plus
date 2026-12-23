package com.xmu.assistant

import android.content.Context
import android.view.View
import android.widget.RemoteViews
import android.widget.FrameLayout
import androidx.compose.ui.graphics.toArgb
import java.time.LocalDate
import java.time.LocalTime

internal data class WidgetCoursePlan(val courses: List<ScheduleWidgetCourse>, val hiddenCount: Int)

/**
 *组件里的行文本前缀：`[调]` 是本地调课改过，`[考]`/`考 · ` 是考试安排并入日程。
 * 考试不是课程，不标出来会让人以为当天多了一门课。
 * 今日课程行课名只有一行 14sp 且要省略号收尾，用两字的 `[考]`；
 * 明日课程行与 App 内卡片一致，写 `考 · `。
 */
internal fun widgetCourseLabel(course: ScheduleWidgetCourse, longExamTag: Boolean = false): String = buildString {
    if (course.isAdjusted) append("[调]")
    if (course.isExam) append(if (longExamTag) "考 · " else "[考]")
    append(course.courseName)
}

/** 组件行竖条颜色：考试固定暗红，其余用快照里的色号（与 App 同一张分配表），旧快照才回退散列。 */
private fun widgetCourseBarColor(course: ScheduleWidgetCourse, palette: WidgetPalette): Int =
    if (course.isExam) palette.examInk
    else {
        val index = if (course.colorIndex in SCHEDULE_COLOR_PALETTE.indices) {
            course.colorIndex
        } else {
            scheduleCourseColorIndex(course.courseName)
        }
        SCHEDULE_COLOR_PALETTE[index].toArgb()
    }

/**
 * 地点折行合并成一行；没有地点时返回空串（v285）。
 *
 * 旧版补「教室待确认」占位：这行本来是留给教室的，没有教室时那一行变成一句
 * 谁都知道的废话，还把卡片撑高一行。现在留空，让课程行只有课名与时间。
 */
private fun widgetLocationText(course: ScheduleWidgetCourse): String =
    course.location.lineSequence().map { it.trim() }
        .filter { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
        .distinct().joinToString(" / ")

internal fun widgetCoursePlan(courses: List<ScheduleWidgetCourse>, nowTime: Int, availableHeight: Int, rowHeight: (ScheduleWidgetCourse) -> Int): WidgetCoursePlan {
    val upcoming = courses.filter { it.endTime > nowTime }.sortedWith(compareBy({ it.startTime }, { it.startSection }))
    var usedHeight = 0
    val visible = upcoming.takeWhile { course ->
        usedHeight += rowHeight(course)
        usedHeight <= availableHeight
    }
    return WidgetCoursePlan(visible, upcoming.size - visible.size)
}

/** Pure rendering inputs make size, stale-day and long-location behavior testable without account data. */
internal fun buildScheduleWidgetViews(
    context: Context,
    snapshot: ScheduleWidgetSnapshot?,
    enabled: Boolean,
    heightDp: Int,
    today: LocalDate = LocalDate.now(),
    now: LocalTime = LocalTime.now(),
    widthDp: Int = 250,
    /**明日快照。今天的课全上完后用它做半透明的「明日课程」预告。 */
    tomorrow: ScheduleWidgetSnapshot? = null,
    /**当天的作业截止与自定义日程：排在今日课程之后、明日预告之前。 */
    extras: List<WidgetExtraEntry> = emptyList(),
): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.schedule_widget)
    // 颜色按 App 主题显式写入，不再依赖 values-night（那只看系统 uiMode）。
    val palette = widgetPalette(context)
    views.setInt(R.id.widget_root, "setBackgroundResource", palette.cardBackground)
    views.setTextColor(R.id.widget_title, palette.accent)
    views.setTextColor(R.id.widget_week, palette.secondary)
    views.setTextColor(R.id.widget_empty, palette.secondary)
    views.setTextColor(R.id.widget_tomorrow_title, palette.secondary)
    views.setInt(R.id.widget_tomorrow_divider, "setBackgroundColor", palette.stroke)
    val compact = heightDp < 96
    val displayDensity = context.resources.displayMetrics.density
    views.setViewVisibility(R.id.widget_header, if (compact) View.GONE else View.VISIBLE)
    views.setViewPadding(R.id.widget_content, (12 * displayDensity).toInt(), ((if (compact) 4 else 12) * displayDensity).toInt(),
        (12 * displayDensity).toInt(), ((if (compact) 4 else 12) * displayDensity).toInt())
    // 「今日课程」组件不再提供「点击查看明细」——课程行、明日课程行、按钮区与
    // 卡片空白处都不挂任何点击意图，点击不产生任何动作。
    // 详情覆盖层只剩「周课表」组件在用，本布局里的 detail_overlay 已删除。
    views.setTextViewText(R.id.widget_title, "今日日程")
    views.setTextViewText(R.id.widget_week, "${today.monthValue}/${today.dayOfMonth} 周${xmuWeekdayShort(today.dayOfWeek.value)}")
    views.setViewVisibility(R.id.widget_tomorrow_box, View.GONE)
    views.removeAllViews(R.id.widget_courses)

    fun empty(text: String): RemoteViews {
        views.setViewVisibility(R.id.widget_courses, View.GONE)
        views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
        views.setTextViewText(R.id.widget_empty, text)
        return views
    }
    if (!enabled) return empty("小卡片已关闭\n在「我的 → 桌面小组件」中添加")
    if (snapshot == null) return empty("课表还未同步\n打开课表，刷新后即可查看")
    // Validate the date before the empty-course branch: yesterday's free day is not today's free day.
    if (snapshot.savedEpochDay != today.toEpochDay()) return empty("今日课表待更新\n点击打开课表刷新")
    if (snapshot.week in 1..30) views.setTextViewText(R.id.widget_week, "周${xmuWeekdayShort(today.dayOfWeek.value)} · 第${snapshot.week}周")

    val nowTime = now.hour * 100 + now.minute
    val todayCourses = snapshot.courses
    val allDone = todayCourses.isNotEmpty() && todayCourses.none { it.endTime > nowTime }

    // 底部固定显示明日课程预告，与今日课程用分隔线和次要色区分。
    // 不再把整张卡切成明日课程。
    // 明日课程改成「每节课一行」，节次放在课程名前面；行数按剩余空间决定。
    val next = tomorrow?.takeIf { it.courses.isNotEmpty() && it.savedEpochDay == today.plusDays(1).toEpochDay() }
    val tomorrowCourses = next?.courses?.sortedBy { it.startTime }.orEmpty()

    /** 明日课程单行：结构与 App 内「明日课程」卡一致 —— 起止时间、课名、「节次 · 地点」，
     *中间一条课程色竖条。**/
    fun tomorrowRow(course: ScheduleWidgetCourse, ellipsis: Boolean): RemoteViews =
        RemoteViews(context.packageName, R.layout.schedule_widget_tomorrow_row).apply {
            val section = "${course.startSection}-${course.endSection}节"
            // 没有教室时不要留「节次 · 」的尾巴（地点已改为空串）。
            val location = widgetLocationText(course)
            val detail = if (location.isBlank()) {
                section + (if (ellipsis) " …" else "")
            } else {
                "$section · $location" + (if (ellipsis) " …" else "")
            }
            setTextViewText(R.id.tomorrow_row_time, formatXmuTime(course.startTime))
            setTextViewText(R.id.tomorrow_row_end, formatXmuTime(course.endTime))
            setTextViewText(R.id.tomorrow_row_name, widgetCourseLabel(course, longExamTag = true))
            setTextViewText(R.id.tomorrow_row_detail, detail)
            // 考试行的起止时间与课名同色，否则同一条考试一行两种颜色。
            setTextColor(R.id.tomorrow_row_time, if (course.isExam) palette.examInk else palette.accent)
            setTextColor(R.id.tomorrow_row_end, if (course.isExam) palette.examInk else palette.secondary)
            setTextColor(R.id.tomorrow_row_name, if (course.isExam) palette.examInk else palette.primary)
            setTextColor(R.id.tomorrow_row_detail, palette.secondary)
            setInt(R.id.tomorrow_row_bar, "setBackgroundColor", widgetCourseBarColor(course, palette))
            setContentDescription(
                R.id.tomorrow_row_name,
                "${widgetCourseLabel(course, longExamTag = true)}，${formatXmuTime(course.startTime)}至${formatXmuTime(course.endTime)}，$detail",
            )
        }

    /** 明日区显示策略：>0 显示前 [shown] 行（末行放不下用省略号）；
     *0 表示整块隐藏；-1 表示只显示标题（空间够分隔线+标题、但不够任何一行）。 */
    fun applyTomorrowLines(shown: Int) {
        if (tomorrowCourses.isEmpty() || shown == 0) {
            views.setViewVisibility(R.id.widget_tomorrow_box, View.GONE)
            return
        }
        views.setViewVisibility(R.id.widget_tomorrow_box, View.VISIBLE)
        // 标题带日期，与 App 内「明日课程 · 周一 11/23」一致。
        val nextDay = today.plusDays(1)
        views.setTextViewText(
            R.id.widget_tomorrow_title,
            "明日课程 · 周${xmuWeekdayShort(nextDay.dayOfWeek.value)} ${nextDay.monthValue}/${nextDay.dayOfMonth}",
        )
        views.removeAllViews(R.id.widget_tomorrow_lines)
        // -1：只保留分隔线与标题，一行都不塞，避免整块消失。
        if (shown < 0) return
        val count = shown.coerceAtMost(tomorrowCourses.size)
        repeat(count) { index ->
            views.addView(
                R.id.widget_tomorrow_lines,
                tomorrowRow(tomorrowCourses[index], ellipsis = index == count - 1 && count < tomorrowCourses.size),
            )
        }
    }

    // 尺寸实测提到空态分支之前：明日区行数要按实际可用高度算。
    // v128 起明日行改成与 App 内卡片同构的两行块（行高约是旧版单行文本的两倍），
    // 再按「最多 6 行」硬塞就会溢出卡片、把「今天没有课」挤成 0 高。
    val density = context.resources.displayMetrics.density
    val parent = FrameLayout(context)
    val wide = widthDp >= 340 && context.resources.configuration.fontScale <= 1.15f
    val template = views.apply(context, parent)
    template.measure(
        View.MeasureSpec.makeMeasureSpec((widthDp * density).toInt(), View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec((heightDp * density).toInt(), View.MeasureSpec.EXACTLY),
    )
    val container = template.findViewById<View>(R.id.widget_courses)
    // widget_courses 改为 wrap_content 后不再自带可用高度，这里由内容区实测扣掉内边距与标题得出，
    // 等价于旧版本 weight=1 时分给课程区的高度。
    val contentView = template.findViewById<View>(R.id.widget_content) as android.widget.LinearLayout
    val headerView = template.findViewById<View>(R.id.widget_header)
    val headerH = if (headerView.visibility == View.GONE) 0 else headerView.measuredHeight
    val availContent = (contentView.measuredHeight - contentView.paddingTop - contentView.paddingBottom - headerH).coerceAtLeast(0)

    /** 明日区在 [remaining] 高度里能放几行：用实测行高与固定开销（分隔线 + 标题 + 外边距）算。
     *一行都放不下返回 0，由调用方整块隐藏。 */
    fun tomorrowRowsThatFit(remaining: Int): Int {
        if (tomorrowCourses.isEmpty() || remaining <= 0) return 0
        applyTomorrowLines(tomorrowCourses.size)
        val probe = views.apply(context, parent)
        probe.measure(
            View.MeasureSpec.makeMeasureSpec((widthDp * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((heightDp * density).toInt(), View.MeasureSpec.EXACTLY),
        )
        val linesView = probe.findViewById<android.widget.LinearLayout>(R.id.widget_tomorrow_lines)
        val lineHeights = (0 until linesView.childCount).map { linesView.getChildAt(it).measuredHeight }
        val rowH = lineHeights.maxOrNull() ?: 0
        if (rowH <= 0) return 0
        val boxView = probe.findViewById<View>(R.id.widget_tomorrow_box)
        val boxMarginTop = (boxView.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        val chromeH = (boxView.measuredHeight - lineHeights.sum()).coerceAtLeast(0) + boxMarginTop
        return ((remaining - chromeH) / rowH).coerceAtMost(tomorrowCourses.size)
    }

    // 作业截止 / 自定义日程：沿用今日课程行的版式。
    // 数据来自 filesDir 里的明文 JSON（作业缓存、自定义日程），组件渲染时不需要账号信息。
    val extraRows: List<Pair<RemoteViews, Int>> = extras.map { entry ->
        val row = RemoteViews(context.packageName, if (wide) R.layout.schedule_widget_row_wide else R.layout.schedule_widget_row)
        val isHomework = entry.kind == WidgetExtraKind.HOMEWORK
        val barColor = if (isHomework) palette.homeworkBar else palette.agendaBar
        // 右端类型标记默认隐藏，只有日程行打开（见下方 else 分支）。
        row.setViewVisibility(R.id.row_kind, android.view.View.GONE)
        if (isHomework) {
            row.setTextViewText(R.id.row_time, entry.timeLabel)
            // 窄版时间列下方那行原本放结束时间，作业行改成类型标记（宽版没有这个控件）。
            if (!wide) row.setTextViewText(R.id.row_end_time, "截止")
            row.setTextViewText(R.id.row_course, entry.title)
            row.setTextViewText(R.id.row_location, entry.detail)
            row.setTextColor(R.id.row_time, palette.homeworkInk)
            row.setTextColor(R.id.row_course, palette.homeworkInk)
            if (!wide) row.setTextColor(R.id.row_end_time, palette.homeworkInk)
        } else {
            // 日程：与课程行完全同一套版式 —— 左列上起始时刻、下结束时刻，右侧标题左对齐、地点在其下。
            // 只有「全天」时左列没有时刻：上放「M月d日」（比时刻小半号，14 → 13sp）、下放「日程」。
            // 文字色整套沿用课程行（时刻主色 / 标题正文 / 地点与结束时间次要色），
            // 紫色只留在竖条上，一眼能认出是日程、又不会整行跳色。
            val hasClock = entry.timeLabel.isNotBlank()
            if (wide) {
                val lead = if (!hasClock) {
                    entry.dateLabel
                } else if (entry.endTimeLabel.isNotBlank()) {
                    "${entry.timeLabel}–${entry.endTimeLabel}"
                } else {
                    entry.timeLabel
                }
                row.setTextViewText(R.id.row_time, lead)
                if (!hasClock) {
                    row.setTextViewTextSize(R.id.row_time, android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                }
            } else {
                row.setTextViewText(R.id.row_time, if (hasClock) entry.timeLabel else entry.dateLabel)
                if (!hasClock) {
                    row.setTextViewTextSize(R.id.row_time, android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                }
                // 无结束时间（全天 / 只有起点）时结束那格写「日程」，不留空。
                row.setTextViewText(
                    R.id.row_end_time,
                    if (entry.endTimeLabel.isNotBlank()) entry.endTimeLabel else "日程",
                )
            }
            // 右端贴边、垂直居中的类型标记：只有日程行有「日程」二字。
            row.setViewVisibility(R.id.row_kind, android.view.View.VISIBLE)
            row.setTextViewText(R.id.row_kind, "日程")
            row.setTextViewText(R.id.row_course, entry.title)
            row.setTextViewText(R.id.row_location, entry.detail)
            row.setTextColor(R.id.row_time, palette.accent)
            row.setTextColor(R.id.row_course, palette.primary)
            if (!wide) row.setTextColor(R.id.row_end_time, palette.secondary)
        }
        row.setTextColor(R.id.row_location, palette.secondary)
        row.setInt(R.id.row_bar, "setBackgroundColor", barColor)
        row.setContentDescription(
            R.id.row_course,
            if (isHomework) "${entry.title}，${entry.timeLabel}截止，${entry.detail}"
            else "${entry.title}，日程 ${entry.timeLabel}${entry.endTimeLabel}，${entry.detail}",
        )
        val view = row.apply(context, parent)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(container.measuredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        row to view.measuredHeight
    }

    /** 在 [budget] 高度内尽量多放附加行，返回剩余高度。调用前课程行须已加入，保证顺序。 */
    fun addExtras(budget: Int): Int {
        var left = budget
        for ((row, height) in extraRows) {
            if (left - height < 0) break
            left -= height
            views.addView(R.id.widget_courses, row)
        }
        return left
    }

    if (todayCourses.isEmpty() || allDone) {
        // 今天没课 / 今日课已全部结束：有作业或日程时先把它们排上，剩余空间给明日预告。
        if (extraRows.isEmpty()) {
            applyTomorrowLines(tomorrowRowsThatFit(availContent))
            return empty(if (todayCourses.isEmpty()) "今天没有课\n留些时间，安排自己的计划" else "今日没有课程啦")
        }
        views.setViewVisibility(R.id.widget_courses, View.VISIBLE)
        views.setViewVisibility(R.id.widget_empty, View.GONE)
        applyTomorrowLines(tomorrowRowsThatFit(addExtras(availContent)))
        return views
    }

    views.setViewVisibility(R.id.widget_courses, View.VISIBLE)
    views.setViewVisibility(R.id.widget_empty, View.GONE)
    val rows = mutableMapOf<ScheduleWidgetCourse, RemoteViews>()
    val heights = mutableMapOf<ScheduleWidgetCourse, Int>()
    val upcoming = todayCourses.filter { it.endTime > nowTime }
    upcoming.forEach { course ->
        val row = RemoteViews(context.packageName, if (wide) R.layout.schedule_widget_row_wide else R.layout.schedule_widget_row)
        if (wide && heightDp < 96) {
            row.setViewPadding(R.id.widget_row, 0, (2 * density).toInt(), 0, (2 * density).toInt())
            row.setInt(R.id.widget_row, "setMinimumHeight", (26 * density).toInt())
        }
        row.setTextViewText(R.id.row_time, if (wide) "${formatXmuTime(course.startTime)}–${formatXmuTime(course.endTime)}" else formatXmuTime(course.startTime))
        if (!wide) row.setTextViewText(R.id.row_end_time, formatXmuTime(course.endTime))
        row.setTextViewText(R.id.row_course, widgetCourseLabel(course))
        // 第二行只放地点：今日行文字区只有约 150dp，「节次 · 地点」会把教室号挤掉，
        // 节次信息由左侧起止时间已经表达。明日行结构照 App 内卡片，带节次。
        val location = widgetLocationText(course)
        row.setTextViewText(R.id.row_location, location)
        row.setTextColor(R.id.row_time, if (course.isExam) palette.examInk else palette.accent)
        row.setTextColor(R.id.row_course, if (course.isExam) palette.examInk else palette.primary)
        row.setTextColor(R.id.row_location, palette.secondary)
        row.setInt(R.id.row_bar, "setBackgroundColor", widgetCourseBarColor(course, palette))
        if (!wide) row.setTextColor(R.id.row_end_time, if (course.isExam) palette.examInk else palette.secondary)
        row.setContentDescription(R.id.row_course, "${widgetCourseLabel(course)}，${formatXmuTime(course.startTime)}至${formatXmuTime(course.endTime)}，$location")
        // 课程行不再挂点击（原来是弹组件内详情覆盖层），点课程没有任何动作。
        val view = row.apply(context, parent)
        view.measure(View.MeasureSpec.makeMeasureSpec(container.measuredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        rows[course] = row
        heights[course] = view.measuredHeight
    }
    // 明日课程跟在今日最后一门课后：今日课程优先占满，明日只用今日排完后的余量；
    // 余量放不下「固定开销 + 至少一行」时整块隐藏，不再挤占今日课程，也没有任何溢出提示。
    val plan = widgetCoursePlan(todayCourses, nowTime, availContent) { heights.getValue(it) }
    if (plan.courses.isEmpty()) {
        // 课程一行都放不下时，退而显示附加行；两者都放不下才提示空间不足。
        if (extraRows.isEmpty()) {
            applyTomorrowLines(0)
            return empty("空间不足，拉高查看课程")
        }
        views.setViewVisibility(R.id.widget_courses, View.VISIBLE)
        views.setViewVisibility(R.id.widget_empty, View.GONE)
        applyTomorrowLines(tomorrowRowsThatFit(addExtras(availContent)))
        return views
    }
    plan.courses.forEach { views.addView(R.id.widget_courses, rows.getValue(it)) }
    // 优先级：今日课程 → 作业截止 / 自定义日程 → 明日预告。
    val remain = availContent - plan.courses.sumOf { heights.getValue(it) }
    applyTomorrowLines(tomorrowRowsThatFit(addExtras(remain)))
    return views
}
