package com.xmu.assistant

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 测试签到课程名：12 个字，用来测长课名在卡片/进度行/成功页的适配性。 */
internal const val TEST_ROLLCALL_COURSE_NAME = "测试签到课程名适配性检验"

/**
 * 前往签到页（v380 续改）：整屏淡蓝、顶部作业分组同款滑块、页底独立两键。
 *
 * 三种模式（数字 / 雷达 / 协助签到）共用同一套成功动画；协助签到只是把提交身份换成
 * 本地已保存账号临时登 CAS 拿到的会话，页面结构不变。
 * [testMode] 由首页「签到测试开关」驱动：模拟一条当前签到，提交必定成功，
 * 用来测试本页动画与成功逻辑，不发任何平台请求。
 */
@Composable
internal fun RollcallAnswerPage(
    events: List<RollcallEvent>,
    loading: Boolean,
    refreshError: String,
    updatedAtMillis: Long,
    /** 当前登录学号：顶部反背景色徽章全显。 */
    accountId: String,
    /** 本地已保存账号，协助签到弹窗的数据源。 */
    savedAccounts: List<Pair<String, String>>,
    coordinateStore: RadarCoordinateStore?,
    onAnswerNumber: (String, String, (Boolean, String) -> Unit) -> Unit,
    onAnswerGps: (String, (Boolean, String) -> Unit) -> Unit,
    onAnswerStored: (String, (Boolean, String) -> Unit) -> Unit,
    /** 自动刷新传 true：不弹「暂未检测到签到」这类反馈，避免每 15s 打扰一次。 */
    onRefresh: (silent: Boolean) -> Unit,
    show: (String) -> Unit,
    /** 签到测试开关：模拟当前签到 + 提交必定正确。 */
    testMode: Boolean = false,
    /** 签到失败测试开关：开启后测试签到必定失败。 */
    failTestMode: Boolean = false,
    /** 测试签到课程名：12 个字，用来测长课名适配。 */
    testCourseName: String = TEST_ROLLCALL_COURSE_NAME,

    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // 点击前往签到时按实际签到类型自动选数字/雷达；用户手动切过之后以手动为准。
    var userMode by remember { mutableStateOf<String?>(null) }
    val autoMode = if (events.any { it.type == "数字签到" }) "number"
        else if (events.any { it.type == "雷达签到" }) "radar" else "number"
    val mode = userMode ?: if (testMode) "number" else autoMode
    var code by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var successShown by remember { mutableStateOf(false) }
    var successSubtitle by remember { mutableStateOf("") }
    var assistAccount by remember { mutableStateOf("") }
    var assistPickerOpen by remember { mutableStateOf(false) }
    // 本次已成功协助签到的账号：去协助时不再出现在候选里。
    var assistedAccounts by remember { mutableStateOf(setOf<String>()) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val assisting = assistAccount.isNotBlank()

    // 进入数字页默认弹出数字键盘；错误清空后不调用 clearFocus，键盘保持不收起。
    LaunchedEffect(mode) {
        if (mode == "number") focusRequester.requestFocus()
    }
    // 进入该界面后每 15s 自动刷新一次，随组合销毁取消。
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(15_000L)
            onRefresh(true)
        }
    }

    // 测试模式模拟一条当前签到，按当前滑块给出数字/雷达两种形态，进度给 0/30。
    val activeEvent = if (testMode) {
        RollcallEvent(
            id = if (mode == "number") "test:number" else "test:radar",
            courseTitle = testCourseName,
            teacher = "",
            type = if (mode == "number") "数字签到" else "雷达签到",
            status = "on_call",
            progress = StudentRollcallProgress(
                observed = 30,
                present = 0,
                absent = 0,
                unknown = 30,
                percentage = null,
                reliablePercentage = false,
            ),
        )
    } else {
        events.firstOrNull { event ->
            when (mode) {
                "number" -> event.type == "数字签到"
                else -> event.type == "雷达签到"
            }
        }
    }
    val progress = activeEvent?.progress?.takeIf { it.total > 0 }
    // 课名与「已签 n/n」拆成两个可组合单元：长课名时计数换行、两行皆居中。
    val courseName = activeEvent?.courseTitle.orEmpty()
    val countText = if (progress != null) "已签 ${progress.present}/${progress.total}" else "已签 /"
    // 课名 >=8 字时换行；协助模式前面还有「协」徽章占位，7 字就换行。
    val wrapCount = courseName.length >= if (assisting) 7 else 8
    val refreshLabel = if (updatedAtMillis > 0L) formatMonitorTime(updatedAtMillis) else "刚刚"
    val badgeAccount = if (assisting) assistAccount else accountId
    val badgePrefix = if (assisting) "协助" else "账号"

    fun finishSuccess(subtitle: String) {
        successSubtitle = subtitle
        successShown = true
    }
    fun onResult(ok: Boolean, reason: String) {
        submitting = false
        if (ok) {
            code = ""
            if (assisting) assistedAccounts = assistedAccounts + assistAccount
            finishSuccess(if (assisting) "协助$assistAccount" else "点击空白处返回")
        } else {
            show(if (reason.isBlank()) "签到失败，请重试" else "签到失败：$reason")
            // 错误时先完整显示四位 1s 再清空；焦点不动、键盘不收起。
            scope.launch {
                delay(1000L)
                code = ""
            }
        }
    }
    fun submitNumber(value: String) {
        if (submitting || value.length != 4) return
        submitting = true
        // 签到测试开关：失败开关开启时必定失败，否则必定正确，直接走整页动画与成功逻辑。
        if (testMode) {
            onResult(!failTestMode, if (failTestMode) "测试签到失败" else "")
            return
        }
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
        // 签到测试开关：失败开关开启时必定失败，否则必定正确。
        if (testMode) {
            submitting = true
            onResult(!failTestMode, if (failTestMode) "测试签到失败" else "")
            return
        }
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
                .imePadding()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶部信息行：刷新时间 / 反背景色账号徽章 / 右上角带框返回。
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrivacyText(
                    "刷新时间 $refreshLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                AccountInfoBadge(prefix = badgePrefix, account = badgeAccount)
                // 协助签到的「返回」是回到前往签到页：清掉协助身份，不调 onBack 退出本页。
                BackFrame(onBack = if (assisting) {
                    {
                        assistAccount = ""
                        code = ""
                        submitting = false
                    }
                } else onBack)
            }
            // 与作业分组「全部/进行中/已逾期/已提交」同一套滑块，只换两段标签并放大一档；
            // 分组标题删去，滑块宽度收窄到屏宽 60% 并居中；协助标签统一回「数字/雷达」。
            GroupFilterSlider(
                modifier = Modifier.fillMaxWidth(0.6f).align(Alignment.CenterHorizontally),
                labels = listOf("数字", "雷达"),
                selectedIndex = if (mode == "number") 0 else 1,
                onSelect = { index ->
                    userMode = if (index == 0) "number" else "radar"
                    code = ""
                    submitting = false
                },
                fontSize = 15.sp,
                trackHeight = 40.dp,
            )
            if (refreshError.isNotBlank()) {
                PrivacyText(
                    refreshError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // 内容区：主体卡片/按键整体下移一些 + 可滚动 + imePadding，数字键盘弹起也不遮挡输入区。
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(36.dp))
                val progressInk = if (LocalXmuDarkTheme.current) {
                    MaterialTheme.colorScheme.onBackground
                } else {
                    Color(0xFF3369B0)
                }
                // 「协」圆徽章严格放在课名之前、同一行（视觉像「（协）某某课」）：
                // 反背景色填充、背景色字，只在协助模式出现。课名行不限宽，避免撑爆 Row。
                val courseLine: @Composable () -> Unit = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (assisting) {
                            Surface(
                                color = progressInk,
                                shape = androidx.compose.foundation.shape.CircleShape,
                                modifier = Modifier.size(22.dp),
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    PrivacyText(
                                        "协",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.background,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        PrivacyText(
                            courseName,
                            style = MaterialTheme.typography.titleLarge,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = progressInk,
                            maxLines = 1,
                        )
                    }
                }
                when {
                    activeEvent == null -> PrivacyText(
                        "当前暂无签到",
                        style = MaterialTheme.typography.titleLarge,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = progressInk,
                    )
                    // 长课名：课名一行、已签人数一行，两行皆居中。
                    wrapCount -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        courseLine()
                        PrivacyText(
                            countText,
                            style = MaterialTheme.typography.titleLarge,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = progressInk,
                            maxLines = 1,
                        )
                    }
                    else -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        courseLine()
                        PrivacyText(
                            countText,
                            style = MaterialTheme.typography.titleLarge,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = progressInk,
                            maxLines = 1,
                        )
                    }
                }
                // 两种模式共用同一高度容器并居中：雷达两键共同下移，
                // 视觉中心与数字签到卡片的中心竖直位置一致。
                Box(
                    Modifier.fillMaxWidth().height(160.dp),
                    contentAlignment = Alignment.Center,
                ) {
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
                        Column(
                            // 截图实测：数字卡片中心 1179.5px、雷达主键中心 1101.5px，
                            // 差 78px ≈ 24dp（3.25px/dp），整组下移补齐。
                            modifier = Modifier.offset(y = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Button(
                                onClick = { submitRadar(useStored = false) },
                                enabled = !submitting,
                                // 主键宽度为屏宽 85% 且居中；高度比原来增高约 25%。
                                modifier = Modifier.fillMaxWidth(0.85f).heightIn(min = 70.dp),
                            ) {
                                PrivacyText("用当前位置签到", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = { submitRadar(useStored = true) },
                                enabled = !submitting,
                                // 贴近主键：抵消 TextButton 自带的上内边距。
                                modifier = Modifier.offset(y = (-8).dp),
                            ) {
                                PrivacyText(
                                    "用自动签到位置签到",
                                    style = MaterialTheme.typography.bodyMedium,
                                    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            // 页底只要两个胶囊：没有任何椭圆底板、大透明矩形或描边框。
            // 整屏淡蓝/深色背景本来就在，这里不再画第二层容器。
            BoxWithConstraints(
                Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                val keyWidth = (maxWidth - 12.dp) / 2
                val keyModifier = Modifier.width(keyWidth).heightIn(min = 44.dp)
                if (!assisting) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BottomPlateKey("协助签到", keyModifier) { assistPickerOpen = true }
                        BottomPlateKey(if (loading) "刷新中" else "刷新", keyModifier, enabled = !loading, onClick = { onRefresh(false) })
                    }
                } else {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        BottomPlateKey(if (loading) "刷新中" else "刷新", keyModifier, enabled = !loading, onClick = { onRefresh(false) })
                    }
                }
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
                    // 当前登录账号与本次已签账号不能作为协助目标。
                    val candidates = savedAccounts.filter { (account, _) ->
                        account != accountId && account !in assistedAccounts
                    }
                    if (candidates.isEmpty()) {
                        PrivacyText("暂无可协助的账号", style = MaterialTheme.typography.bodySmall)
                    }
                    candidates.forEach { (account, _) ->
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
    // 协助模式 3s 后自动回退到「前往签到页」（不是退出 App），标题与小字按协助口径。
    RollcallSuccessAnimation(
        visible = successShown,
        subtitle = successSubtitle,
        title = if (assisting) "协助签到成功" else "签到成功",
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

/**
 * 右上角账号信息：反背景色徽章（深色取 onBackground，浅色取与大标题一致的不透明蓝 #3369B0），
 * 文字取 background；「账号」（协助模式为「协助」）与学号后四位加粗，其余常规字重。
 * 协助模式仅换前缀与账号内容，配色、形状与加粗规则不变。
 */
@Composable
private fun AccountInfoBadge(prefix: String, account: String) {
    Surface(
        color = if (LocalXmuDarkTheme.current) {
            MaterialTheme.colorScheme.onBackground
        } else {
            Color(0xFF3369B0)
        },
        shape = RoundedCornerShape(999.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrivacyText(
                "$prefix ",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.background,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            if (account.length > 4) {
                PrivacyText(
                    account.dropLast(4),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.background,
                    maxLines = 1,
                )
            }
            PrivacyText(
                account.takeLast(4).ifBlank { "----" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.background,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

/** 右上角返回：裸文字键，不带方框。 */
@Composable
private fun BackFrame(onBack: () -> Unit) {
    TextButton(onClick = onBack) {
        PrivacyText(
            "返回",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = themePrimary(),
        )
    }
}

/**
 * 页底键：改回原来的轮廓键形态（OutlinedButton），只加填充与字重。
 * 填充浅色白 / 深色取对应卡片灰（surface），文字加粗；底板仍学主页面底栏的半透明椭圆。
 */
@Composable
private fun BottomPlateKey(
    label: String,
    modifier: Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
            containerColor = if (LocalXmuDarkTheme.current) {
                MaterialTheme.colorScheme.surface
            } else {
                Color.White
            },
        ),
    ) {
        PrivacyText(
            label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = themePrimaryDeep(),
            maxLines = 1,
        )
    }
}

/** 正中大蓝卡片：四格空白，键入四位后自动尝试提交一次。 */
@Composable
private fun NumberCodeCard(
    code: String,
    focusRequester: FocusRequester,
    enabled: Boolean,
    onCode: (String) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    // 闪动插入符：下一个待输入的格子里一条竖线，700ms 呼吸一次。
    val caretAlpha by rememberInfiniteTransition(label = "codeCaret").animateFloat(
        initialValue = 1f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "codeCaretAlpha",
    )
    Surface(
        color = MaterialTheme.colorScheme.primary,
        shape = AppCardShape,
        shadowElevation = AppCardElevation,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 38.dp)
                // 收起输入法后点白框可重新调起：requestFocus 之外显式 show()，
                // 否则焦点已在隐藏输入框上时系统不会再弹键盘。
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    focusRequester.requestFocus()
                    keyboard?.show()
                },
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
                            .size(width = 52.dp, height = 80.dp)
                            .background(
                                if (LocalXmuDarkTheme.current) {
                                    MaterialTheme.colorScheme.surfaceVariant
                                } else {
                                    Color.White.copy(alpha = 0.94f)
                                },
                                RoundedCornerShape(12.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        PrivacyText(
                            code.getOrNull(index)?.toString().orEmpty(),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            textAlign = TextAlign.Center,
                        )
                        if (enabled && index == code.length && code.length < 4) {
                            Box(
                                Modifier
                                    .alpha(caretAlpha)
                                    .size(width = 2.dp, height = 30.dp)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                }
            }
        }
    }
}
