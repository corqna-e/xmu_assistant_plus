package com.xmu.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** 教评首页可进入的任务（脚本已过滤已结束 / 已完成）。 */
internal data class EvalTaskVm(val name: String, val fullName: String)

/** 评课页课程行与勾选状态。 */
internal data class EvalCourseVm(
    val id: Int,
    val name: String,
    val fullName: String,
    val selected: Boolean,
)

/** 脚本日志条目。type：info / ok / warn / err。 */
internal data class EvalLogVm(val time: String, val msg: String, val type: String)

/** 底层教评脚本回传的完整状态（原生覆盖界面渲染依据）。 */
internal data class EvalNativeState(
    val available: Boolean = false,
    val pageState: String = "unknown",
    val tasks: List<EvalTaskVm> = emptyList(),
    val courses: List<EvalCourseVm> = emptyList(),
    val evaluated: Int = 0,
    val ended: Int = 0,
    val mode: String = "auto",
    val scores: List<Int> = emptyList(),
    val maxScores: List<Int> = emptyList(),
    val titles: List<String> = emptyList(),
    val t16: String = "",
    val t17: String = "",
    val running: Boolean = false,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val progressName: String = "",
    val logs: List<EvalLogVm> = emptyList(),
    val courseName: String = "",
)

private val DEFAULT_MAX_SCORES = listOf(10, 10, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 8, 6, 6)

// 原生覆盖界面统一配色：蓝底 + 白卡片。白卡片固定用白底深字，深浅色主题下都清晰。
private val EvalBgBlue = Color(0xFF3369B0)
private val EvalCardWhite = Color(0xFFFFFFFF)
private val EvalInk = Color(0xFF1B2A3D)
private val EvalSub = Color(0xFF5E6E80)
private val EvalLine = Color(0xFFE4EAF1)
private val EvalBlueSoft = Color(0xFFE8F0FA)
private val EvalSuccessInk = Color(0xFF257A5E)
private val EvalWarnInk = Color(0xFFB26A00)
private val EvalErrorInk = Color(0xFFC6382B)
private val EvalOnBlueSub = Color(0xFFDCE8F6)
private val EvalOnBlueWarn = Color(0xFFFFE7B0)

private fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    val out = ArrayList<JSONObject>(length())
    for (i in 0 until length()) optJSONObject(i)?.let { out.add(it) }
    return out
}

private fun JSONArray?.ints(): List<Int> {
    if (this == null) return emptyList()
    val out = ArrayList<Int>(length())
    for (i in 0 until length()) out.add(optInt(i))
    return out
}

private fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) out.add(optString(i))
    return out
}

/**
 * 解析 `WebView.evaluateJavascript` 返回的教评状态。
 * evaluateJavascript 会把脚本返回的 JSON 字符串再包一层引号，先解一层再解析。
 */
internal fun parseEvalNativeState(raw: String?): EvalNativeState? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val decoded = runCatching { JSONTokener(raw).nextValue() }.getOrNull() ?: return null
    val jsonText = when (decoded) {
        is String -> decoded
        is JSONObject -> decoded.toString()
        else -> return null
    }
    if (jsonText.isBlank()) return null
    val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
    val progress = obj.optJSONObject("progress")
    return EvalNativeState(
        available = true,
        pageState = obj.optString("pageState", "unknown"),
        tasks = obj.optJSONArray("tasks").objects().map {
            EvalTaskVm(it.optString("name"), it.optString("fullName"))
        },
        courses = obj.optJSONArray("courses").objects().map {
            EvalCourseVm(
                id = it.optInt("id"),
                name = it.optString("name"),
                fullName = it.optString("fullName"),
                selected = it.optBoolean("selected", false),
            )
        },
        evaluated = obj.optInt("evaluated"),
        ended = obj.optInt("ended"),
        mode = obj.optString("mode", "auto"),
        scores = obj.optJSONArray("scores").ints(),
        maxScores = obj.optJSONArray("max").ints(),
        titles = obj.optJSONArray("titles").strings(),
        t16 = obj.optString("t16"),
        t17 = obj.optString("t17"),
        running = obj.optBoolean("running", false),
        progressCurrent = progress?.optInt("current") ?: 0,
        progressTotal = progress?.optInt("total") ?: 0,
        progressName = progress?.optString("name").orEmpty(),
        logs = obj.optJSONArray("logs").objects().map {
            EvalLogVm(it.optString("time"), it.optString("msg"), it.optString("type", "info"))
        },
        courseName = obj.optString("courseName"),
    )
}

/** 构造在 WebView 中调用 `window.__xmuEvalNative.cmd(action, arg)` 的表达式。 */
internal fun evalNativeCmdScript(action: String, arg: String = ""): String =
    "(function(){try{return window.__xmuEvalNative ? window.__xmuEvalNative.cmd(" +
        JSONObject.quote(action) + ", " + JSONObject.quote(arg) + ") : '';}catch(e){return 'err';}})()"

/** 保存设置下发给脚本的 JSON 参数。 */
internal fun buildEvalSettingsJson(scores: List<Int>, t16: String, t17: String): String {
    val obj = JSONObject()
    obj.put("scores", JSONArray(scores))
    obj.put("t16", t16)
    obj.put("t17", t17)
    return obj.toString()
}

/**
 * 教评助手原生界面：整块盖在网站页 WebView 之上（蓝底 + 白色卡片）。
 *
 * WebView 保持正常尺寸在底层继续运行脚本（不要隐藏/缩成 0，否则定时器与布局会被节流），
 * 这里只负责展示状态与下发指令。系统返回键先收起本界面，回到网页。
 */
@Composable
internal fun EvalAssistantOverlay(
    state: EvalNativeState,
    onCommand: (String, String) -> Unit,
    /** 等待进入评课页时兜底：由原生直接加载评课页（不依赖脚本已注入）。 */
    onEnterPk: () -> Unit,
    onSaveSettings: (List<Int>, String, String) -> Unit,
    onShow: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler { onClose() }
    var tab by remember { mutableStateOf(0) }
    Box(
        modifier
            .background(EvalBgBlue)
            // 吃掉落在空白处的触摸与拖动，避免穿透到底层 WebView。
            .pointerInput(Unit) { detectTapGestures { } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } },
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.fillMaxSize()) {
            EvalOverlayHeader(
                state = state,
                onRefresh = { onCommand("refresh", "") },
                onClose = onClose,
            )
            EvalOverlayTabs(tab = tab, onTab = { tab = it })
            when (tab) {
                0 -> EvalMainTab(state, onCommand, onEnterPk)
                1 -> EvalSettingsTab(state, onSaveSettings, onShow, onCommand)
                else -> EvalLogTab(state, onCommand)
            }
        }
    }
}

private fun evalStatusLine(state: EvalNativeState): String = when {
    !state.available -> "正在进入评课页"
    state.pageState == "home" -> "评教首页"
    state.pageState == "list" ->
        if (state.running) "正在评价" else "评课页 · 待评 ${state.courses.size} 门"
    state.pageState == "score" ->
        "评分页" + if (state.courseName.isNotBlank()) " · ${state.courseName}" else ""
    else -> "页面加载中"
}

@Composable
private fun EvalOverlayHeader(
    state: EvalNativeState,
    onRefresh: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            PrivacyText(
                "教评助手",
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Spacer(Modifier.height(2.dp))
            PrivacyText(
                evalStatusLine(state),
                fontSize = 12.sp,
                color = EvalOnBlueSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRefresh, modifier = Modifier.size(38.dp)) {
            Icon(
                painterResource(R.drawable.ic_refresh),
                contentDescription = "刷新",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        Surface(
            onClick = onClose,
            shape = RoundedCornerShape(999.dp),
            color = Color.White.copy(alpha = 0.18f),
            shadowElevation = 0.dp,
        ) {
            Box(
                Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                PrivacyText("回到网页", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.White)
            }
        }
    }
}

@Composable
private fun EvalOverlayTabs(tab: Int, onTab: (Int) -> Unit) {
    val labels = listOf("评价", "设置", "日志")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { i, label ->
            val on = tab == i
            Box(
                Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) EvalCardWhite else Color.White.copy(alpha = 0.14f))
                    .clickable { onTab(i) },
                contentAlignment = Alignment.Center,
            ) {
                PrivacyText(
                    label,
                    fontSize = 14.sp,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) EvalBgBlue else Color.White,
                )
            }
        }
    }
}

@Composable
private fun EvalCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = EvalCardWhite,
        shadowElevation = 0.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun EvalSectionLabel(text: String) {
    PrivacyText(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
}

@Composable
private fun EvalPrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(46.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = EvalBgBlue,
            contentColor = Color.White,
            disabledContainerColor = EvalBlueSoft,
            disabledContentColor = EvalSub,
        ),
    ) {
        PrivacyText(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun EvalMainTab(
    state: EvalNativeState,
    onCommand: (String, String) -> Unit,
    onEnterPk: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!state.available) {
            EvalLoadingCard(
                title = "正在进入评课页",
                subtitle = "未登录时会自动点击「使用厦门大学账号登录」，登录完成后自动进入评课页。",
                actionLabel = "直接进入评课页",
                onAction = onEnterPk,
            )
        } else {
            when (state.pageState) {
                "home" -> EvalHomeSection(state, onCommand)
                "list" -> EvalListSection(state, onCommand)
                "score" -> EvalScoreSection(state, onCommand)
                else -> EvalLoadingCard(
                    title = "页面加载中",
                    subtitle = "正在等待评课页就绪，请稍候。",
                    actionLabel = "重新进入评课页",
                    onAction = onEnterPk,
                )
            }
        }
    }
}

@Composable
private fun EvalLoadingCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    EvalCard {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(30.dp),
                color = EvalBgBlue,
                strokeWidth = 3.dp,
            )
            PrivacyText(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = EvalInk)
            PrivacyText(
                subtitle,
                fontSize = 13.sp,
                color = EvalSub,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
            )
            Surface(
                onClick = onAction,
                shape = RoundedCornerShape(999.dp),
                color = EvalBlueSoft,
                shadowElevation = 0.dp,
            ) {
                Box(
                    Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PrivacyText(actionLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = EvalBgBlue)
                }
            }
        }
    }
}

@Composable
private fun EvalEmptyCard(title: String, detail: String = "") {
    EvalCard {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PrivacyText(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = EvalInk, textAlign = TextAlign.Center)
            if (detail.isNotBlank()) {
                PrivacyText(detail, fontSize = 12.sp, color = EvalSub, textAlign = TextAlign.Center, lineHeight = 18.sp)
            }
        }
    }
}

@Composable
private fun EvalHomeSection(state: EvalNativeState, onCommand: (String, String) -> Unit) {
    EvalSectionLabel("可进入的评教任务")
    if (state.tasks.isEmpty()) {
        EvalEmptyCard("暂无可进入的评教任务", "已结束或已完成的评教不会列入")
    } else {
        EvalCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
            state.tasks.forEachIndexed { i, t ->
                if (i > 0) HorizontalDivider(color = EvalLine)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onCommand("task", i.toString()) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PrivacyText(
                        t.name,
                        fontSize = 14.sp,
                        color = EvalInk,
                        lineHeight = 20.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    PrivacyText("进入 ›", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = EvalBgBlue)
                }
            }
        }
    }
    EvalPrimaryButton("直接进入课程列表") { onCommand("gotoList", "") }
}

@Composable
private fun EvalListSection(state: EvalNativeState, onCommand: (String, String) -> Unit) {
    EvalCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrivacyText(
                "待评 ${state.courses.size} 门",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = EvalInk,
                modifier = Modifier.weight(1f),
            )
            if (state.running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    color = EvalBgBlue,
                    strokeWidth = 2.dp,
                )
                PrivacyText("正在评价", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = EvalBgBlue)
            }
        }
        val extras = buildList {
            if (state.evaluated > 0) add("已评 ${state.evaluated} 门已跳过")
            if (state.ended > 0) add("已结束 ${state.ended} 门（评价已过期）")
        }
        if (extras.isNotEmpty()) {
            PrivacyText(
                extras.joinToString(" · "),
                fontSize = 12.sp,
                color = EvalSub,
                lineHeight = 18.sp,
            )
        }
    }

    EvalCard(contentPadding = PaddingValues(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("auto" to "全自动", "semi" to "半自动").forEach { (m, label) ->
                val on = state.mode == m
                Box(
                    Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (on) EvalBgBlue else Color.Transparent)
                        .clickable(enabled = !state.running) { onCommand("mode", m) }
                        .padding(vertical = 0.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PrivacyText(
                        label,
                        fontSize = 14.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) Color.White else EvalSub,
                    )
                }
            }
        }
    }
    if (state.mode == "auto") {
        PrivacyText(
            "全自动将在填完评分后自动提交",
            fontSize = 12.sp,
            color = EvalOnBlueWarn,
        )
    }

    if (state.courses.isEmpty()) {
        val extra = buildList {
            if (state.evaluated > 0) add("已评价 ${state.evaluated} 门已跳过")
            if (state.ended > 0) add("已结束 ${state.ended} 门（评价已过期）")
        }
        EvalEmptyCard("暂无待评课程", extra.joinToString("\n"))
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PrivacyText(
                "选择要评价的课程",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            val allSelected = state.courses.all { it.selected }
            Surface(
                onClick = { onCommand("selectAll", if (allSelected) "0" else "1") },
                enabled = !state.running,
                shape = RoundedCornerShape(999.dp),
                color = Color.White.copy(alpha = 0.16f),
                shadowElevation = 0.dp,
            ) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    PrivacyText(
                        if (allSelected) "取消全选" else "全选",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (state.running) EvalOnBlueSub.copy(alpha = 0.6f) else Color.White,
                    )
                }
            }
        }
        EvalCard(contentPadding = PaddingValues(vertical = 2.dp)) {
            state.courses.forEachIndexed { idx, c ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !state.running) {
                            onCommand("toggle", idx.toString())
                        }
                        .padding(start = 4.dp, end = 12.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = c.selected,
                        onCheckedChange = null,
                        enabled = !state.running,
                        colors = CheckboxDefaults.colors(
                            checkedColor = EvalBgBlue,
                            uncheckedColor = Color(0xFF9AA8B8),
                            disabledCheckedColor = EvalBgBlue.copy(alpha = 0.4f),
                            disabledUncheckedColor = Color(0xFFC5CED8),
                        ),
                    )
                    PrivacyText(
                        c.name,
                        fontSize = 14.sp,
                        color = if (!state.running || c.selected) EvalInk else EvalSub,
                        lineHeight = 20.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (idx != state.courses.lastIndex) {
                    HorizontalDivider(color = EvalLine, modifier = Modifier.padding(start = 12.dp, end = 12.dp))
                }
            }
        }
    }

    if (state.running || (state.progressTotal > 0 && state.progressCurrent in 1 until state.progressTotal)) {
        val frac = if (state.progressTotal > 0) {
            (state.progressCurrent.toFloat() / state.progressTotal).coerceIn(0f, 1f)
        } else {
            0f
        }
        EvalCard {
            PrivacyText(
                "正在评价 ${state.progressCurrent}/${state.progressTotal}" +
                    if (state.progressName.isNotBlank()) " · ${state.progressName}" else "",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = EvalInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(EvalBlueSoft),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(frac)
                        .height(6.dp)
                        .background(EvalBgBlue),
                )
            }
        }
    }

    val recent = state.logs.takeLast(3)
    if (recent.isNotEmpty()) {
        EvalCard {
            recent.forEach { l ->
                PrivacyText(l.msg, fontSize = 12.sp, color = evalLogColor(l.type), lineHeight = 18.sp, maxLines = 2)
            }
        }
    }

    val anySelected = state.courses.any { it.selected }
    if (state.running) {
        Button(
            onClick = { onCommand("stop", "") },
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = EvalErrorInk,
                contentColor = Color.White,
            ),
        ) {
            PrivacyText("停止评价", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    } else {
        Button(
            onClick = { onCommand("start", "") },
            enabled = state.courses.isNotEmpty() && anySelected,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.White,
                contentColor = EvalBgBlue,
                disabledContainerColor = Color.White.copy(alpha = 0.35f),
                disabledContentColor = EvalBgBlue.copy(alpha = 0.55f),
            ),
        ) {
            PrivacyText("开始评价", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun EvalScoreSection(state: EvalNativeState, onCommand: (String, String) -> Unit) {
    EvalCard {
        PrivacyText("当前课程", fontSize = 12.sp, color = EvalSub)
        PrivacyText(
            state.courseName.ifBlank { "评分页" },
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = EvalInk,
            lineHeight = 24.sp,
        )
        PrivacyText(
            "预设总分 ${state.scores.sum()} 分",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = EvalBgBlue,
        )
    }
    EvalPrimaryButton("自动填写") { onCommand("fill", "") }
    PrivacyText(
        "全自动模式填完会自动提交；半自动模式请点右上角「回到网页」手动提交",
        fontSize = 12.sp,
        color = EvalOnBlueSub,
        lineHeight = 18.sp,
    )
    val recent = state.logs.takeLast(5)
    if (recent.isNotEmpty()) {
        EvalCard {
            recent.forEach { l ->
                PrivacyText(l.msg, fontSize = 12.sp, color = evalLogColor(l.type), lineHeight = 18.sp, maxLines = 2)
            }
        }
    }
}

@Composable
private fun EvalSettingsTab(
    state: EvalNativeState,
    onSaveSettings: (List<Int>, String, String) -> Unit,
    onShow: (String) -> Unit,
    onCommand: (String, String) -> Unit,
) {
    var dirty by remember { mutableStateOf(false) }
    var scoreTexts by remember { mutableStateOf(List(15) { "" }) }
    var t16 by remember { mutableStateOf("") }
    var t17 by remember { mutableStateOf("") }
    val sig = state.scores.joinToString(",") + "|" + state.t16 + "|" + state.t17
    LaunchedEffect(sig, state.available) {
        if (!dirty && state.available && state.scores.size == 15) {
            scoreTexts = state.scores.map { it.toString() }
            t16 = state.t16
            t17 = state.t17
        }
    }
    val titles = state.titles
    val maxList = if (state.maxScores.size == 15) state.maxScores else DEFAULT_MAX_SCORES

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        EvalSectionLabel("评分（不能全满分）")
        EvalCard(contentPadding = PaddingValues(vertical = 2.dp)) {
            for (i in 0 until 15) {
                val title = titles.getOrElse(i) { "第${i + 1}题" }
                val max = maxList[i]
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrivacyText(
                        "${i + 1}. $title",
                        fontSize = 13.sp,
                        color = EvalInk,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BasicTextField(
                        value = scoreTexts.getOrElse(i) { "" },
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(2)
                            val list = scoreTexts.toMutableList()
                            while (list.size < 15) list.add("")
                            list[i] = digits
                            scoreTexts = list
                            dirty = true
                        },
                        modifier = Modifier
                            .width(44.dp)
                            .height(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(EvalBlueSoft),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = EvalBgBlue,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        ),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        cursorBrush = SolidColor(EvalBgBlue),
                        decorationBox = { inner ->
                            Box(
                                Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) { inner() }
                        },
                    )
                    PrivacyText(
                        "/$max",
                        fontSize = 11.sp,
                        color = EvalSub,
                        modifier = Modifier.width(26.dp),
                    )
                }
                if (i != 14) {
                    HorizontalDivider(color = EvalLine, modifier = Modifier.padding(horizontal = 12.dp))
                }
            }
        }

        EvalMultilineField("16. 对老师的评价", t16) {
            t16 = it
            dirty = true
        }
        EvalMultilineField("17. 意见和建议", t17) {
            t17 = it
            dirty = true
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = {
                    onCommand("reset", "")
                    dirty = false
                },
                modifier = Modifier.weight(1f).height(44.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.7f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) {
                PrivacyText("恢复默认", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            Button(
                onClick = {
                    val scores = List(15) { i ->
                        scoreTexts.getOrElse(i) { "" }.toIntOrNull()?.coerceIn(0, maxList[i]) ?: 0
                    }
                    onSaveSettings(scores, t16, t17)
                    dirty = false
                    onShow("设置已保存")
                },
                modifier = Modifier.weight(1f).height(44.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = EvalBgBlue),
            ) {
                PrivacyText("保存", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        PrivacyText(
            "全满分时保存会自动把第 13 题扣 1 分",
            fontSize = 11.sp,
            color = EvalOnBlueSub,
        )
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun EvalMultilineField(label: String, value: String, onChange: (String) -> Unit) {
    EvalCard {
        PrivacyText(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = EvalInk)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .border(1.dp, EvalLine, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFF7F9FC))
                .padding(10.dp),
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = EvalInk,
                lineHeight = 20.sp,
            ),
            cursorBrush = SolidColor(EvalBgBlue),
        )
    }
}

@Composable
private fun EvalLogTab(state: EvalNativeState, onCommand: (String, String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PrivacyText(
                "运行日志",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            Surface(
                onClick = { onCommand("clearLogs", "") },
                shape = RoundedCornerShape(999.dp),
                color = Color.White.copy(alpha = 0.16f),
                shadowElevation = 0.dp,
            ) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    PrivacyText("清空", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        EvalCard(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(0.dp),
        ) {
            if (state.logs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PrivacyText("暂无日志", fontSize = 13.sp, color = EvalSub)
                }
            } else {
                val scroll = rememberScrollState()
                LaunchedEffect(state.logs.size) {
                    scroll.scrollTo(scroll.maxValue)
                }
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.logs.forEach { l ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrivacyText(
                                l.time,
                                fontSize = 11.sp,
                                color = EvalSub,
                            )
                            PrivacyText(
                                l.msg,
                                fontSize = 12.sp,
                                color = evalLogColor(l.type),
                                lineHeight = 18.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun evalLogColor(type: String): Color = when (type) {
    "ok" -> EvalSuccessInk
    "warn" -> EvalWarnInk
    "err" -> EvalErrorInk
    else -> EvalInk
}
