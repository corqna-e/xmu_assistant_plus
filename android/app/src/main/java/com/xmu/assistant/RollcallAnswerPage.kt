package com.xmu.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 前往签到页（v378 重做）：整屏淡蓝、顶部「数字 / 雷达」分组滑块、页底独立两键。
 *
 * 三种模式（数字 / 雷达 / 协助签到）共用同一套成功动画；协助签到只是把提交身份换成
 * 本地已保存账号临时登 CAS 拿到的会话，页面结构不变。
 */
@Composable
internal fun RollcallAnswerPage(
    events: List<RollcallEvent>,
    loading: Boolean,
    refreshError: String,
    updatedAtMillis: Long,
    /** 当前登录学号：顶部只显示后四位。 */
    accountId: String,
    /** 本地已保存账号，协助签到弹窗的数据源。 */
    savedAccounts: List<Pair<String, String>>,
    coordinateStore: RadarCoordinateStore?,
    onAnswerNumber: (String, String, (Boolean, String) -> Unit) -> Unit,
    onAnswerGps: (String, (Boolean, String) -> Unit) -> Unit,
    onAnswerStored: (String, (Boolean, String) -> Unit) -> Unit,
    onRefresh: () -> Unit,
    show: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf("number") }
    var code by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var successShown by remember { mutableStateOf(false) }
    var successSubtitle by remember { mutableStateOf("") }
    var assistAccount by remember { mutableStateOf("") }
    var assistPickerOpen by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val assisting = assistAccount.isNotBlank()

    // 进入页面默认弹出数字键盘；错误清空后不调用 clearFocus，键盘保持不收起。
    LaunchedEffect(mode) {
        if (mode == "number") focusRequester.requestFocus()
    }

    val activeEvent = events.firstOrNull { event ->
        when (mode) {
            "number" -> event.type == "数字签到"
            else -> event.type == "雷达签到"
        }
    }
    val progress = activeEvent?.progress?.takeIf { it.total > 0 }
    val progressLabel = if (progress != null) "已签 ${progress.present} / ${progress.total} 人" else "已签 / 人"
    val accountTail = accountId.takeLast(4).ifBlank { "----" }
    val refreshLabel = if (updatedAtMillis > 0L) formatMonitorTime(updatedAtMillis) else "刚刚"

    fun finishSuccess(subtitle: String) {
        successSubtitle = subtitle
        successShown = true
    }
    fun onResult(ok: Boolean, reason: String) {
        submitting = false
        if (ok) {
            code = ""
            finishSuccess(if (assisting) "协助签到已完成" else "签到已提交")
        } else {
            code = ""
            show(if (reason.isBlank()) "签到失败，请重试" else "签到失败：$reason")
            // 焦点不动：数字键盘不收起，可直接再输一次。
        }
    }
    fun submitNumber(value: String) {
        if (submitting || value.length != 4) return
        submitting = true
        val id = activeEvent?.id.orEmpty()
        if (id.isBlank()) {
            submitting = false
            code = ""
            show("当前没有可提交的数字签到")
            return
        }
        if (assisting) {
            val secret = savedAccounts.firstOrNull { it.first == assistAccount }?.second.orEmpty()
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    submitAssistRollcall(assistAccount, secret, id, "number", value)
                }
                onResult(result.ok, result.reason)
            }
        } else {
            onAnswerNumber(id, value, ::onResult)
        }
    }
    fun submitRadar(useStored: Boolean) {
        if (submitting) return
        val id = activeEvent?.id.orEmpty()
        if (id.isBlank()) {
            show("当前没有可提交的雷达签到")
            return
        }
        val coordinate = if (useStored) {
            activeEvent?.let { coordinateStore?.preferredFor(it.courseId, it.courseTitle) }
        } else null
        submitting = true
        if (assisting) {
            val secret = savedAccounts.firstOrNull { it.first == assistAccount }?.second.orEmpty()
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    submitAssistRollcall(assistAccount, secret, id, "radar", "", coordinate)
                }
                onResult(result.ok, result.reason)
            }
        } else if (useStored) {
            onAnswerStored(id, ::onResult)
        } else {
            onAnswerGps(id, ::onResult)
        }
    }

    // 整屏淡蓝：与成功动画覆盖层同口径，深色跟随主题。
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 补充信息行：刷新时间 + 当前登录账号后四位，放在分组滑块上方，不与「已签/应签」抢位置。
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PrivacyText(
                    "刷新时间 $refreshLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                PrivacyText(
                    // 账号信息只显示后四位，不带 **** 掩码前缀（不全显、不混合掩码）。
                    "账号 $accountTail",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onBack) { PrivacyText("返回") }
            }
            PreviewSectionHeader("签到方式")
            SegmentedOptions(
                options = listOf("number" to "数字", "radar" to "雷达"),
                selected = mode,
                onSelected = { selected -> mode = selected; code = ""; submitting = false },
                large = true,
            )
            if (refreshError.isNotBlank()) {
                PrivacyText(
                    refreshError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // 内容区：上方留白较高处放已签/应签，中部是数字卡片或雷达大键。
            Column(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(52.dp))
                PrivacyText(
                    progressLabel,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(24.dp))
                if (mode == "number") {
                    NumberCodeCard(
                        code = code,
                        focusRequester = focusRequester,
                        enabled = !submitting,
                        onCode = { next ->
                            code = next.take(4).filter { it.isDigit() }
                            if (code.length == 4) submitNumber(code)
                        },
                    )
                } else {
                    Button(
                        onClick = { submitRadar(useStored = false) },
                        enabled = !submitting,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) {
                        PrivacyText("用当前位置签到", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                    TextButton(
                        onClick = { submitRadar(useStored = true) },
                        enabled = !submitting,
                    ) {
                        PrivacyText(
                            "用自动签到位置签到",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // 页底独立两键：协助签到 / 刷新分居中左、中右；协助模式下刷新键居中。
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!assisting) {
                    OutlinedButton(
                        onClick = { assistPickerOpen = true },
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                    ) { PrivacyText("协助签到") }
                }
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !loading,
                    modifier = if (assisting) {
                        Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    } else {
                        Modifier.weight(1f).heightIn(min = 44.dp)
                    },
                ) { PrivacyText(if (loading) "刷新中" else "刷新") }
            }
        }
    }

    // 协助账号弹窗：本地已保存账号，选完进入同一页面的协助模式。
    if (assistPickerOpen) {
        AppDialog(
            onDismissRequest = { assistPickerOpen = false },
            title = { PrivacyText("选择要协助的账号") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (savedAccounts.isEmpty()) {
                        PrivacyText("暂无已保存的账号", style = MaterialTheme.typography.bodySmall)
                    }
                    savedAccounts.forEach { (account, _) ->
                        TextButton(onClick = {
                            assistAccount = account
                            assistPickerOpen = false
                            code = ""
                            submitting = false
                        }) { PrivacyText(account) }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { assistPickerOpen = false }) { PrivacyText("取消") }
            },
        )
    }

    // 三种模式共用成功动画：普通模式只播一次、不自动退出，底部「去协助签到」；
    // 协助模式 3s 后自动回退到原前往签到页。
    RollcallSuccessAnimation(
        visible = successShown,
        subtitle = successSubtitle,
        autoFinish = assisting,
        durationMillis = 3000L,
        actionLabel = if (assisting) "" else "去协助签到",
        onAction = {
            successShown = false
            assistPickerOpen = true
        },
        onFinished = {
            successShown = false
            if (assisting) {
                assistAccount = ""
                code = ""
                focusManager.clearFocus()
                focusRequester.requestFocus()
            }
        },
    )
}

/** 正中大蓝卡片：四格空白，键入四位后自动尝试提交一次。 */
@Composable
private fun NumberCodeCard(
    code: String,
    focusRequester: FocusRequester,
    enabled: Boolean,
    onCode: (String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.primary,
        shape = AppCardShape,
        shadowElevation = AppCardElevation,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 30.dp),
            contentAlignment = Alignment.Center,
        ) {
            // 隐藏输入框只负责接数字键盘；四格由 code 渲染，焦点始终留在这里。
            BasicTextField(
                value = code,
                onValueChange = onCode,
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.focusRequester(focusRequester).size(1.dp),
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.Transparent),
            ) { }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(4) { index ->
                    Box(
                        Modifier
                            .size(width = 52.dp, height = 64.dp)
                            .background(Color.White.copy(alpha = 0.94f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        PrivacyText(
                            code.getOrNull(index)?.toString().orEmpty(),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
