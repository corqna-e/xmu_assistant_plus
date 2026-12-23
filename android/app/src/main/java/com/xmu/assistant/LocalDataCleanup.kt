package com.xmu.assistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 清除本机自定义数据：调课覆盖、跨周搬课、自定义考试、自定义日程、课程坐标。
 *
 * 只清用户手工产生的数据，不动课表/成绩缓存与登录凭据；清完立刻从课表缓存重投两张
 * 桌面卡片，避免桌面上还留着已撤销的调课与考试标记。不申请任何存储权限。
 */
internal suspend fun clearLocalModifications(context: Context, exam: ExamSectionState) {
    val app = context.applicationContext
    withContext(Dispatchers.IO) {
        runCatching { ScheduleOverrideStore(app).clearAll() }
        runCatching { ScheduleWeekMoveStore(app).clearAll() }
        runCatching { RadarCoordinateStore(app).clear() }
        // 直接原子写空文件，保证下面重投组件时读到的已是清空结果。
        runCatching { CustomExamStore.save(app, emptyList()) }
        runCatching { CustomAgendaStore.save(app, emptyList()) }
    }
    // 同步内存态（内部会再次原子写空并刷新今日组件，重复写空无害）。
    exam.clearCustomExams()
    withContext(Dispatchers.IO) {
        runCatching { refreshScheduleWidgetsFromCache(app) }
    }
}
