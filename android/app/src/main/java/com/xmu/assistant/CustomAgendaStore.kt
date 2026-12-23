package com.xmu.assistant

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 用户自定义日程（手动输入，不来自教务抓取）。
 *
 * 与课程、考试、作业截止并列成为日程视图里的第四类条目：
 * - 单次：只落在 [date] 这一天；
 * - 每周重复：从 [date] 起，每周同一星期几都出现（[repeatWeekly] = true）。
 *   没有结束日期 —— 不想要了就删掉，比逼用户填一个结束日更省事。
 *
 * 只有标题是必填；时间和地点可以为空（空时间 = 全天事项）。
 */
data class CustomAgenda(
    /** 稳定 id：用于删除定位；新建时用时间戳生成。 */
    val id: String,
    val title: String,
    /** 首次发生的日期，格式 yyyy-MM-dd；每周重复时即首个发生日。 */
    val date: String,
    /** 时间段，如 09:00-11:00；空串 = 全天事项。 */
    val timeRange: String,
    val location: String = "",
    val repeatWeekly: Boolean = false,
)

/**
 * 自定义日程的本地存储（明文文件，不含账号信息）。
 *
 * 与 [CustomExamStore] 同一范式：filesDir 下的 JSON + 备份 + 原子替换；
 * 登出/换号不清理——这是用户自己记的安排。
 */
internal object CustomAgendaStore {
    private const val FILE_NAME = "custom_agendas.json"
    private const val BACKUP_NAME = "custom_agendas.json.bak"
    private const val TAG = "CustomAgendaStore"

    /** 写锁：保存可能由多条 IO 协程发起，共用同一个 .tmp 会字节交错。 */
    private val writeLock = Any()

    data class LoadResult(val agendas: List<CustomAgenda>, val damaged: Boolean)

    fun load(context: Context): List<CustomAgenda> = loadResult(context).agendas

    fun loadResult(context: Context): LoadResult {
        val main = File(context.filesDir, FILE_NAME)
        parse(main)?.let { return LoadResult(it, damaged = false) }
        if (!main.exists()) return LoadResult(emptyList(), damaged = false)
        parse(File(context.filesDir, BACKUP_NAME))?.let {
            Log.w(TAG, "自定义日程主文件损坏，已从备份恢复")
            return LoadResult(it, damaged = true)
        }
        Log.w(TAG, "自定义日程主文件与备份均无法解析")
        return LoadResult(emptyList(), damaged = true)
    }

    private fun parse(file: File): List<CustomAgenda>? {
        if (!file.exists()) return null
        return runCatching { decode(file.readText()) }.getOrNull()
    }

    private fun decode(raw: String): List<CustomAgenda> {
        val array = JSONArray(raw)
        return (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            CustomAgenda(
                id = id,
                title = obj.optString("title"),
                date = obj.optString("date"),
                timeRange = obj.optString("timeRange"),
                location = obj.optString("location"),
                repeatWeekly = obj.optBoolean("repeatWeekly", false),
            )
        }
    }

    /** 全量原子写入（调用方负责在 IO 线程调用）。 */
    fun save(context: Context, agendas: List<CustomAgenda>): Boolean {
        val target = File(context.filesDir, FILE_NAME)
        val backup = File(context.filesDir, BACKUP_NAME)
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        return synchronized(writeLock) {
            try {
                temp.writeText(encode(agendas))
                if (target.exists() && parse(target) != null) {
                    runCatching {
                        Files.copy(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                var replaced = replace(temp, target)
                for (attempt in 1..3) {
                    if (replaced) break
                    Thread.sleep(20)
                    replaced = replace(temp, target)
                }
                if (!replaced) throw IOException("custom agenda atomic replace failed")
                true
            } catch (e: Exception) {
                Log.w(TAG, "自定义日程写入失败：${e.message}", e)
                false
            } finally {
                if (temp.exists()) temp.delete()
            }
        }
    }

    private fun replace(temp: File, target: File): Boolean = runCatching {
        Files.move(
            temp.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        true
    }.getOrDefault(false)

    private fun encode(agendas: List<CustomAgenda>): String {
        val array = JSONArray()
        agendas.forEach { agenda ->
            array.put(
                JSONObject().apply {
                    put("id", agenda.id)
                    put("title", agenda.title)
                    put("date", agenda.date)
                    put("timeRange", agenda.timeRange)
                    put("location", agenda.location)
                    put("repeatWeekly", agenda.repeatWeekly)
                }
            )
        }
        return array.toString()
    }
}

/** 解析日程的首次日期；格式坏了返回 null（读取侧静默跳过，不崩）。 */
internal fun customAgendaDate(agenda: CustomAgenda): LocalDate? =
    runCatching { LocalDate.parse(agenda.date) }.getOrNull()

/**
 * 这条日程是否发生在某一天。
 *
 * 单次：日期相同；每周重复：不早于首次日期 + 星期几相同。
 */
internal fun customAgendaOccursOn(agenda: CustomAgenda, date: LocalDate): Boolean {
    val first = customAgendaDate(agenda) ?: return false
    return if (agenda.repeatWeekly) {
        !date.isBefore(first) && date.dayOfWeek == first.dayOfWeek
    } else {
        date == first
    }
}

/** 日程的起始分钟数；全天事项排在最前面（-1）。 */
internal fun customAgendaStartMinute(agenda: CustomAgenda): Int =
    parseMinuteOfDay(agenda.timeRange.substringBefore('-').trim()) ?: -1

/** 取某一周（周一起）内的全部日程，按日期与起始时间排序。 */
internal fun customAgendasInWeek(
    agendas: List<CustomAgenda>,
    weekStart: LocalDate,
): List<Pair<LocalDate, CustomAgenda>> =
    (0L..6L)
        .flatMap { offset ->
            val day = weekStart.plusDays(offset)
            agendas.filter { customAgendaOccursOn(it, day) }.map { day to it }
        }
        .sortedWith(compareBy({ it.first }, { customAgendaStartMinute(it.second) }, { it.second.title }))

/** 日程的时间文案：有时间写「09:00-11:00」，只有起点写「09:00」，都没有写「全天」。 */
internal fun customAgendaTimeLabel(agenda: CustomAgenda): String =
    agenda.timeRange.trim().ifBlank { "全天" }

/**
 * 新建日程时的年份推断：取最近的将来。
 *
 * 只填月日，所以今年这一天若已经明显过去（超过昨天）就算到明年；
 * 与考试不同，日程不需要按学期判断——它本来就与学期无关。
 */
internal fun inferAgendaYear(month: Int, day: Int, today: LocalDate): Int? {
    val sameYear = runCatching { LocalDate.of(today.year, month, day) }.getOrNull() ?: return null
    return if (ChronoUnit.DAYS.between(sameYear, today) > 1L) today.year + 1 else today.year
}

/**
 * 新建表单里年份的默认值：今年；12 月 25 日及以后给明年。
 *
 * 年底这几天新建的日程几乎都落在下一年，「默认今年」在那时等于每次都要手改一遍。
 * 用户明确要求年份输入框不留空，所以这里默认值必须是一个具体年份。
 */
internal fun defaultAgendaYear(today: LocalDate): Int =
    if (today.monthValue == 12 && today.dayOfMonth >= 25) today.year + 1 else today.year
