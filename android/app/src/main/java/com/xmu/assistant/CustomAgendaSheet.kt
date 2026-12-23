package com.xmu.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.launch

/**
 * 自定义日程的新建与删除弹窗（底部大弹窗，与作业详情同一套交互）。
 *
 * 重复方式只有一种：单次。没有旧数据要兼容，编辑一律写回 repeatWeekly = false。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomAgendaSheet(
    agendas: List<CustomAgenda>,
    onSave: (CustomAgenda) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
    /** 非空即直接进编辑态（日程卡上的「编辑」走这条路）。 */
    initialEditing: CustomAgenda? = null,
) {
    val focusedEdit = initialEditing != null
    var editing by remember(initialEditing?.id) { mutableStateOf(initialEditing) }
    val form = remember { AgendaForm(initialEditing) }
    // 默认到屏幕 80%；按住手柄拖动实时跟手，松手过 85% 才吸附到 100%。
    // Animatable 用 px（Float），渲染时 toDp —— 这套 compose 没有 Dp 的直接构造重载。
    val density = LocalDensity.current
    val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val collapsedHeightPx = screenHeightPx * 0.8f
    val sheetHeightPx = remember(screenHeightPx) { Animatable(collapsedHeightPx) }
    val scope = rememberCoroutineScope()
    var dragStartHeight by remember { mutableStateOf(collapsedHeightPx) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val settleSpring = spring<Float>(dampingRatio = 0.86f, stiffness = Spring.StiffnessMedium)

    fun settleSheet() {
        scope.launch {
            val height = sheetHeightPx.value
            when {
                // 松手低于 25%：整块向下平滑收起，收完再关弹窗。
                height < screenHeightPx * 0.25f -> {
                    sheetHeightPx.animateTo(targetValue = 0f, animationSpec = tween(220))
                    onDismiss()
                }
                height > screenHeightPx * 0.85f ->
                    sheetHeightPx.animateTo(targetValue = screenHeightPx, animationSpec = settleSpring)
                else ->
                    sheetHeightPx.animateTo(targetValue = collapsedHeightPx, animationSpec = settleSpring)
            }
        }
    }

    LaunchedEffect(editing?.id) { form.resetTo(editing) }

    // 编辑态返回先撤编辑、保留弹窗；课表卡直接进来的编辑态返回即退出。
    fun onSheetDismiss() {
        if (editing != null && !focusedEdit) editing = null else onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = { onSheetDismiss() },
        containerColor = Color.Transparent,
        sheetState = sheetState,
        // 只吃底部导航栏；顶部由内容里的 Spacer 精确顶到状态栏下方。
        contentWindowInsets = { WindowInsets.navigationBars },
        // Material 自带手柄画在 sheet 顶边、会露在弹窗外；自己画进白底内。
        dragHandle = null,
        // 默认 scrim 太淡，显式加一层灰色半透明罩住一级页。
        scrimColor = Color.Black.copy(alpha = 0.4f),
    ) {
        BackHandler { onSheetDismiss() }
        Column(Modifier.height(with(density) { sheetHeightPx.value.coerceAtLeast(0f).toDp() })) {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                Column(Modifier.fillMaxSize()) {
                    // 白条：弹窗内、顶部。点击无波纹；按住拖动实时跟手，松手按 85% 吸附。
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    scope.launch {
                                        val target = if (sheetHeightPx.value > screenHeightPx * 0.95f) {
                                            collapsedHeightPx
                                        } else screenHeightPx
                                        sheetHeightPx.animateTo(targetValue = target, animationSpec = settleSpring)
                                    }
                                },
                            )
                            .pointerInput(Unit) {
                                var totalDrag = 0f
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        dragStartHeight = sheetHeightPx.value
                                        totalDrag = 0f
                                    },
                                    onDragEnd = { settleSheet() },
                                    onDragCancel = { settleSheet() },
                                ) { change, dragAmount ->
                                    change.consume()
                                    totalDrag += dragAmount
                                    val next = dragStartHeight - totalDrag
                                    scope.launch {
                                        sheetHeightPx.snapTo(
                                            next.coerceIn(screenHeightPx * 0.10f, screenHeightPx),
                                        )
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(width = 36.dp, height = 4.dp)
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                    RoundedCornerShape(2.dp),
                                ),
                        )
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .imePadding()
                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PrivacyText(
                            "日程",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        AgendaEditor(
                            form = form,
                            editing = editing,
                            onSave = { item ->
                                onSave(item)
                                form.resetTo(null)
                                if (focusedEdit) onDismiss() else editing = null
                            },
                            onCancelEdit = { onSheetDismiss() },
                        )
                        // 课表编辑入口：只留表单，不显示其它日程。
                        if (!focusedEdit && agendas.isNotEmpty()) {
                            PrivacyText(
                                "已添加（${agendas.size}）",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            agendas.filter { it.id != editing?.id }
                                .sortedWith(compareBy({ it.date }, { customAgendaStartMinute(it) }, { it.title }))
                                .forEach { agenda ->
                                    SavedAgendaRow(
                                        agenda = agenda,
                                        onEdit = { editing = agenda },
                                        onDelete = {
                                            onDelete(agenda.id)
                                            if (editing?.id == agenda.id) editing = null
                                        },
                                    )
                                }
                        }
                    }
                }
            }
        }
    }

}

/** 表单状态提到外层。 */
private class AgendaForm(initial: CustomAgenda?) {
    var title by mutableStateOf(initial?.title.orEmpty())
    var yearText by mutableStateOf(initial?.let { customAgendaDate(it)?.year?.toString().orEmpty() }
        ?: defaultAgendaYear(LocalDate.now()).toString())
    var monthText by mutableStateOf(initial?.let { customAgendaDate(it)?.monthValue?.toString().orEmpty() } ?: "")
    var dayText by mutableStateOf(initial?.let { customAgendaDate(it)?.dayOfMonth?.toString().orEmpty() } ?: "")
    var startText by mutableStateOf(initial?.timeRange?.substringBefore('-')?.trim().orEmpty())
    var endText by mutableStateOf(initial?.timeRange?.substringAfter('-', "")?.trim().orEmpty())
    var place by mutableStateOf(initial?.location.orEmpty())
    var error by mutableStateOf("")
        private set

    private var baseline = current()

    private fun current() = listOf(title, yearText, monthText, dayText, startText, endText, place)
    val dirty: Boolean get() = current() != baseline

    fun resetTo(agenda: CustomAgenda?) {
        title = agenda?.title.orEmpty()
        yearText = agenda?.let { customAgendaDate(it)?.year?.toString().orEmpty() }
            ?: defaultAgendaYear(LocalDate.now()).toString()
        monthText = agenda?.let { customAgendaDate(it)?.monthValue?.toString().orEmpty() } ?: ""
        dayText = agenda?.let { customAgendaDate(it)?.dayOfMonth?.toString().orEmpty() } ?: ""
        startText = agenda?.timeRange?.substringBefore('-')?.trim().orEmpty()
        endText = agenda?.timeRange?.substringAfter('-', "")?.trim().orEmpty()
        place = agenda?.location.orEmpty()
        error = ""
        baseline = current()
    }

    val monthValue: Int? get() = monthText.toIntOrNull()
    val inferredYear: Int? get() {
        val month = monthValue ?: return null
        val day = dayText.toIntOrNull() ?: return null
        return inferAgendaYear(month, day, LocalDate.now())
    }
    val resolvedYear: Int? get() = yearText.toIntOrNull() ?: inferredYear
    val resolvedDate: LocalDate? get() {
        val year = resolvedYear ?: return null
        val month = monthValue ?: return null
        val day = dayText.toIntOrNull() ?: return null
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    fun fillDate(date: LocalDate) {
        yearText = date.year.toString()
        monthText = date.monthValue.toString()
        dayText = date.dayOfMonth.toString()
        error = ""
    }

    fun validationError(): String? {
        val startMinute = if (startText.isBlank()) null else parseMinuteOfDay(startText)
        val endMinute = if (endText.isBlank()) null else parseMinuteOfDay(endText)
        val yearValue = yearText.toIntOrNull()
        return when {
            title.trim().isEmpty() -> "请填写日程名称"
            yearText.isNotBlank() && (yearValue == null || yearValue !in 1900..2999) ->
                "年份请填 1900-2999，或留空自动补"
            monthValue == null || monthValue !in 1..12 -> "请填写月份（1-12）"
            dayText.toIntOrNull() == null || dayText.toInt() !in 1..31 -> "请填写日期（1-31）"
            resolvedDate == null -> "该日期不存在，请检查年、月、日"
            startText.isNotBlank() && startMinute == null -> "起始时间格式应为 09:00"
            endText.isNotBlank() && endMinute == null -> "结束时间格式应为 10:00"
            startMinute != null && endMinute != null && endMinute <= startMinute ->
                "结束时间需晚于起始时间"
            endMinute != null && startMinute == null -> "填了结束时间就要填起始时间"
            else -> null
        }
    }

    /** 校验通过才落对象；校验失败写进 [error] 并返回 null。编辑沿用原 id。 */
    fun build(id: String?): CustomAgenda? {
        val problem = validationError()
        if (problem != null) {
            error = problem
            return null
        }
        val startMinute = if (startText.isBlank()) null else parseMinuteOfDay(startText)
        val endMinute = if (endText.isBlank()) null else parseMinuteOfDay(endText)
        error = ""
        return CustomAgenda(
            id = id ?: System.currentTimeMillis().toString(),
            title = title.trim(),
            date = resolvedDate!!.toString(),
            timeRange = when {
                startMinute == null -> ""
                endMinute == null -> formatMinuteOfDay(startMinute)
                else -> "${formatMinuteOfDay(startMinute)}-${formatMinuteOfDay(endMinute)}"
            },
            location = place.trim(),
            // 没有旧数据要兼容：无论新建还是编辑，一律单次。
            repeatWeekly = false,
        )
    }

    fun clearError() { error = "" }
}

/**
 * 新建 / 编辑表单。字段状态由 [AgendaForm] 持有，退出确认才能读到改动。
 */
@Composable
private fun AgendaEditor(
    form: AgendaForm,
    editing: CustomAgenda?,
    onSave: (CustomAgenda) -> Unit,
    onCancelEdit: () -> Unit,
) {
    val today = remember { LocalDate.now() }
    val defaultYear = remember(today) { defaultAgendaYear(today) }

    fun submit() {
        val item = form.build(editing?.id)
        if (item != null) onSave(item)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (editing != null) agendaFill() else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (editing != null) agendaAccent().copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (editing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PrivacyText(
                        "正在编辑「${editing.title}」",
                        style = MaterialTheme.typography.titleLarge,
                        color = if (LocalXmuDarkTheme.current) Color.White else Color.Black,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = onCancelEdit) { PrivacyText("取消编辑") }
                }
            }
            OutlinedTextField(
                value = form.title,
                onValueChange = { form.title = it; form.clearError() },
                label = { PrivacyText("名称") },
                placeholder = { PrivacyText("如：组会、值班、还书") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = form.yearText,
                    onValueChange = { form.yearText = it.filter(Char::isDigit).take(4); form.clearError() },
                    label = { PrivacyText("年") },
                    placeholder = { PrivacyText(form.inferredYear?.toString() ?: defaultYear.toString()) },
                    singleLine = true,
                    modifier = Modifier.weight(1.3f),
                )
                OutlinedTextField(
                    value = form.monthText,
                    onValueChange = { form.monthText = it.filter(Char::isDigit).take(2); form.clearError() },
                    label = { PrivacyText("月") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = form.dayText,
                    onValueChange = { form.dayText = it.filter(Char::isDigit).take(2); form.clearError() },
                    label = { PrivacyText("日") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { form.fillDate(today) }) { PrivacyText("今天") }
                TextButton(onClick = { form.fillDate(today.plusDays(1)) }) { PrivacyText("明天") }
                TextButton(onClick = { form.fillDate(today.plusDays(7)) }) { PrivacyText("下周同一天") }
            }
            val dateEcho = when {
                form.resolvedDate != null -> {
                    val date = form.resolvedDate!!
                    "${date.year} 年 ${date.monthValue} 月 ${date.dayOfMonth} 日（${weekdayName(date.dayOfWeek.value)}）"
                }
                form.monthValue != null && form.dayText.toIntOrNull() != null -> "该日期不存在，请检查年、月、日"
                form.yearText.isBlank() -> "年份已清空，保存时按 ${form.inferredYear ?: defaultYear} 年处理"
                else -> ""
            }
            if (dateEcho.isNotBlank()) {
                PrivacyText(dateEcho, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = form.startText,
                    onValueChange = { form.startText = it.filter { ch -> ch.isDigit() || ch == ':' }.take(5); form.clearError() },
                    label = { PrivacyText("起始") },
                    placeholder = { PrivacyText("09:00") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = form.endText,
                    onValueChange = { form.endText = it.filter { ch -> ch.isDigit() || ch == ':' }.take(5); form.clearError() },
                    label = { PrivacyText("结束") },
                    placeholder = { PrivacyText("10:00") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            PrivacyText(
                if (form.startText.isBlank()) "时间留空 = 全天事项" else "时间只用于排序与显示，不占课表节次",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = form.place,
                onValueChange = { form.place = it; form.clearError() },
                label = { PrivacyText("地点（可留空）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (form.error.isNotBlank()) {
                PrivacyText(form.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Surface(
                onClick = { submit() },
                shape = RoundedCornerShape(10.dp),
                color = themePrimary(),
                contentColor = Color.White,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
            ) {
                Column(
                    Modifier.padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PrivacyText(if (editing == null) "保存" else "保存修改", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** 已有日程的一行：标题 + 日期/时间/地点，右侧「编辑」「删除」。 */
@Composable
private fun SavedAgendaRow(agenda: CustomAgenda, onEdit: () -> Unit, onDelete: () -> Unit) {
    val date = customAgendaDate(agenda)
    val whenText = buildString {
        if (date != null) {
            append("${date.year}年${date.monthValue}月${date.dayOfMonth}日")
        } else {
            append("日期无效")
        }
        append(" · ")
        append(customAgendaTimeLabel(agenda))
        if (agenda.location.isNotBlank()) {
            append(" · ")
            append(agenda.location)
        }
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = agendaFill(),
        border = BorderStroke(1.dp, agendaAccent()),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PrivacyText(
                    agenda.title,
                    color = agendaOnFill(),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                PrivacyText(
                    whenText,
                    color = agendaAccent(),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onEdit) {
                PrivacyText("编辑", color = themePrimary(), fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = onDelete) {
                PrivacyText("删除", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
