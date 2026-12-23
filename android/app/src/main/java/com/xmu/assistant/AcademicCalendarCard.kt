package com.xmu.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * 主页「校历」模块：当前学期教学周进度 + 学期切换 + 月历网格。
 *
 * 数据取自 [xmuKnownAcademicCalendars]（与 xmu-hub 校历表一致）；
 * 不联网、只读本地表。课程/考试仍走各自模块，这里只负责学期与日期定位。
 */
@Composable
internal fun AcademicCalendarCard(
    today: LocalDate = LocalDate.now(),
    modifier: Modifier = Modifier,
) {
    val terms = remember { xmuKnownAcademicCalendars() }
    if (terms.isEmpty()) return
    fun defaultTerm(): XmuAcademicCalendar =
        terms.firstOrNull { !today.isBefore(it.startDate) && !today.isAfter(it.endDate) }
            ?: terms.firstOrNull { it.startDate.isAfter(today) }
            ?: terms.last()

    var termCode by rememberSaveable { mutableStateOf(defaultTerm().termCode) }
    val term = terms.firstOrNull { it.termCode == termCode } ?: defaultTerm()
    val months = remember(term.termCode) {
        val first = YearMonth.from(term.startDate)
        val last = YearMonth.from(term.endDate)
        buildList { var m = first; while (!m.isAfter(last)) { add(m); m = m.plusMonths(1) } }
    }
    val defaultMonth = remember(term.termCode) {
        val current = YearMonth.from(today)
        when {
            current.isBefore(months.first()) -> months.first()
            current.isAfter(months.last()) -> months.last()
            else -> current
        }
    }
    var monthKey by rememberSaveable(term.termCode) { mutableStateOf(defaultMonth.toString()) }
    val month = runCatching { YearMonth.parse(monthKey) }.getOrNull()
        ?.takeIf { it in months } ?: defaultMonth
    val monthIndex = months.indexOf(month)

    val termActive = !today.isBefore(term.startDate) && !today.isAfter(term.endDate)
    val currentWeek = if (termActive) {
        (ChronoUnit.DAYS.between(term.startDate, today) / 7L).toInt() + 1
    } else 0
    val daysToStart = ChronoUnit.DAYS.between(today, term.startDate)

    PreviewCard(modifier = modifier, contentPadding = 14.dp, spacing = 9.dp) {
        // 标题行：图标 + 校历 + 当前学期；右侧教学周/假期状态。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            PreviewIconBox(R.drawable.ic_nav_calendar, Modifier.size(30.dp))
            Column(Modifier.weight(1f)) {
                PrivacyText("校历", fontWeight = FontWeight.Bold)
                PrivacyText(
                    term.displayLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            val statusText = when {
                termActive -> "第 $currentWeek 周 / ${term.totalWeeks} 周"
                daysToStart > 0 -> "距开学 $daysToStart 天"
                else -> "已结束 · 共 ${term.totalWeeks} 周"
            }
            PrivacyText(
                statusText,
                style = MaterialTheme.typography.labelMedium,
                color = if (termActive) themePrimary() else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (termActive) FontWeight.Bold else FontWeight.Normal,
            )
        }

        // 学期日期区间 + 周进度条。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivacyText(
                "${calendarDate(term.startDate)} — ${calendarDate(term.endDate)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            PrivacyText(
                "共 ${term.totalWeeks} 周",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (termActive) {
            val progress = (currentWeek.toFloat() / term.totalWeeks.coerceAtLeast(1)).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(5.dp),
                color = themePrimary(),
                trackColor = themePrimarySoft(),
            )
        }

        // 同一学年的学期切换（第一学期 / 第二学期 / 小学期）。
        val yearPrefix = term.termCode.take(4)
        val yearTerms = terms.filter { it.termCode.startsWith(yearPrefix) }
        if (yearTerms.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                yearTerms.forEach { item ->
                    val selected = item.termCode == term.termCode
                    Surface(
                        onClick = { termCode = item.termCode },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) themePrimarySoft() else Color.Transparent,
                    ) {
                        PrivacyText(
                            when (item.termCode.lastOrNull()) {
                                '1' -> "第一学期"
                                '2' -> "第二学期"
                                else -> "小学期"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) themePrimary() else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        // 月份切换。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrivacyText(
                "${month.year}年${month.monthValue}月",
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { if (monthIndex > 0) monthKey = months[monthIndex - 1].toString() },
                enabled = monthIndex > 0,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_chevron_down),
                    contentDescription = "上个月",
                    tint = if (monthIndex > 0) themePrimary() else MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.size(18.dp).rotate(90f),
                )
            }
            IconButton(
                onClick = { if (monthIndex < months.lastIndex) monthKey = months[monthIndex + 1].toString() },
                enabled = monthIndex < months.lastIndex,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_chevron_down),
                    contentDescription = "下个月",
                    tint = if (monthIndex < months.lastIndex) themePrimary() else MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.size(18.dp).rotate(-90f),
                )
            }
        }

        CalendarMonthGrid(term = term, month = month, today = today)
    }
}

@Composable
private fun CalendarMonthGrid(term: XmuAcademicCalendar, month: YearMonth, today: LocalDate) {
    val weekDays = listOf("一", "二", "三", "四", "五", "六", "日")
    val firstDay = month.atDay(1)
    val leading = firstDay.dayOfWeek.value - 1
    val gridStart = firstDay.minusDays(leading.toLong())
    val daysInMonth = month.lengthOfMonth()
    val cellCount = ((leading + daysInMonth + 6) / 7) * 7
    val rows = cellCount / 7
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(32.dp))
            weekDays.forEach { label ->
                PrivacyText(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        for (row in 0 until rows) {
            val rowMonday = gridStart.plusDays((row * 7).toLong())
            val weekNumber = if (!rowMonday.isBefore(term.startDate) && !rowMonday.isAfter(term.endDate)) {
                (ChronoUnit.DAYS.between(term.startDate, rowMonday) / 7L).toInt() + 1
            } else 0
            Row(
                modifier = Modifier.fillMaxWidth().height(30.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrivacyText(
                    if (weekNumber in 1..term.totalWeeks) "${weekNumber}周" else "",
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(32.dp),
                )
                for (col in 0 until 7) {
                    val date = gridStart.plusDays((row * 7 + col).toLong())
                    val inMonth = date.monthValue == month.monthValue
                    val inTerm = !date.isBefore(term.startDate) && !date.isAfter(term.endDate)
                    val isToday = date == today
                    val textColor = when {
                        isToday -> Color.White
                        !inMonth -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
                        !inTerm -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(27.dp)
                                .background(
                                    if (isToday) themePrimary() else Color.Transparent,
                                    CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            PrivacyText(
                                date.dayOfMonth.toString(),
                                fontSize = 12.5.sp,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                color = textColor,
                                maxLines = 1,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun calendarDate(date: LocalDate): String =
    "%04d.%02d.%02d".format(date.year, date.monthValue, date.dayOfMonth)
