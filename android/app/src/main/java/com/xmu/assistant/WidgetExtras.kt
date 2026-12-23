package com.xmu.assistant

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 今日组件里「课程之外」的附加行类型。 */
internal enum class WidgetExtraKind { HOMEWORK, AGENDA }

/**
 * 今日课程组件里追加的一行：作业截止或自定义日程。
 *
 * 组件只读明文数据：作业缓存与自定义日程都是 `filesDir` 下的普通 JSON，不含账号信息，
 * 渲染时直接读，不必等 App 打开或解密课表缓存。
 */
internal data class WidgetExtraEntry(
    val kind: WidgetExtraKind,
    /** 左侧时间列：作业取截止时刻，日程取开始时刻（全天事项为空串）。 */
    val timeLabel: String,
    /** 标题行：「截止 · 课程名」/ 日程标题。 */
    val title: String,
    /** 次行：作业标题 / 日程地点（与课程行同一个口径，只放地点，没有地点就留空）。 */
    val detail: String,
    /** 当天内的排序键（分钟数）；全天日程排最前，作业按截止时刻。 */
    val sortMinute: Int,
    /** 日程的日期文案（`M月d日`）：全天事项没有时间，左列改放它。 */
    val dateLabel: String = "",
    /** 日程的结束时刻（`HH:mm`）：左列第二行，与课程行的结束时间同位置；全天 / 只有起点时为空。 */
    val endTimeLabel: String = "",
)

/** 时间列标签：`HH:mm` 两位补零，与组件里课程时间同一格式。 */
private fun widgetClockLabel(hour: Int, minute: Int): String = "%02d:%02d".format(hour, minute)

/**
 * 收集某一天的作业截止与自定义日程，供今日组件在课程行之后追加显示。
 *
 * - 作业只取「未提交且截止落在当天」的条目；已提交的不再占组件空间，已逾期但未提交的照常显示。
 * - 日程按 [customAgendaOccursOn] 判定（含每周重复），全天事项的时间列写「全天」。
 * - 顺序：全天日程 → 按开始 / 截止时刻先后。
 */
internal fun widgetExtrasFor(context: Context, date: LocalDate): List<WidgetExtraEntry> {
    val zone = ZoneId.systemDefault()
    val homework = runCatching { loadHomeworkCache(context).items }.getOrDefault(emptyList())
        .mapNotNull { item ->
            val deadline = item.deadlineMillis ?: return@mapNotNull null
            if (item.submitted) return@mapNotNull null
            val local = Instant.ofEpochMilli(deadline).atZone(zone)
            if (local.toLocalDate() != date) return@mapNotNull null
            WidgetExtraEntry(
                kind = WidgetExtraKind.HOMEWORK,
                timeLabel = widgetClockLabel(local.hour, local.minute),
                title = "截止 · ${item.courseName.ifBlank { item.title }}",
                detail = item.title,
                sortMinute = local.hour * 60 + local.minute,
            )
        }
    val agendas = runCatching { CustomAgendaStore.load(context) }.getOrDefault(emptyList())
        .filter { customAgendaOccursOn(it, date) }
        .map { agenda ->
            val start = customAgendaStartMinute(agenda)
            val range = agenda.timeRange.trim()
            val end = range.substringAfter('-', "").trim()
            WidgetExtraEntry(
                kind = WidgetExtraKind.AGENDA,
                timeLabel = if (start < 0) "" else widgetClockLabel(start / 60, start % 60),
                endTimeLabel = if (range.contains('-')) end else "",
                // 标题不再加「[日程]」前缀：类型由左列的时间列尾（全天）/ 竖条颜色区分。
                title = agenda.title,
                // 次行只放地点；缺失时写「无地点信息」，不留空行（与 app 内日程卡同口径）。
                detail = agenda.location.trim().ifBlank { "无地点信息" },
                sortMinute = if (start < 0) -1 else start,
                dateLabel = customAgendaDate(agenda)
                    ?.let { "${it.monthValue}月${it.dayOfMonth}日" }
                    .orEmpty(),
            )
        }
    return (agendas + homework).sortedWith(compareBy({ it.sortMinute }, { it.title }))
}
