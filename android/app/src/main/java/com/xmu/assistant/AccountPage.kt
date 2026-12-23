package com.xmu.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 账号二级页：登录表单 / 已登录态 + 退出登录 + 本机全部可登录账号。
 *
 * 二级页直接显示完整学号；切换走行首复选框 + 二次确认，
 * 移除并入「编辑」弹窗，当前账号只在编辑键区域显示「当前」徽标。
 */
@Composable
internal fun AccountPage(
    username: String,
    password: String,
    loggedIn: Boolean,
    accountTransitionInProgress: Boolean,
    savedAccounts: List<Pair<String, String>>,
    rememberAccounts: Boolean,
    onRememberAccountsChanged: (Boolean) -> Unit,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onSwitchAccount: (String, String) -> Unit,
    onRemoveAccount: (String) -> Unit,
    /** 登录新账号：保存后立即切换到该账号。 */
    onAddAccount: (String, String) -> Unit = { _, _ -> },
    /** 编辑已记住账号的学号/密码；第一参数是原学号（可能已改名）。 */
    onEditAccount: (String, String, String) -> Unit = { _, _, _ -> },
    /** 网络可达性：与登录态一起决定本页徽标（未联网优先）。 */
    networkReachable: Boolean = true,
) {
    val focus = LocalFocusManager.current
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var confirmLogout by rememberSaveable { mutableStateOf(false) }
    var usernameMenuOpen by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmSwitch by rememberSaveable { mutableStateOf<String?>(null) }
    // null=不弹；""=登录新账号；非空=编辑该学号的凭据
    var accountEditor by rememberSaveable { mutableStateOf<String?>(null) }
    var editorUsername by rememberSaveable { mutableStateOf("") }
    var editorPassword by rememberSaveable { mutableStateOf("") }
    var editorPasswordVisible by rememberSaveable { mutableStateOf(false) }
    val canLogin = username.isNotBlank() && password.isNotBlank() && !accountTransitionInProgress
    fun submitLogin() {
        if (canLogin) {
            focus.clearFocus()
            onLogin()
        }
    }
    // 只有精确键入已记住的账号、且密码框还空着时才给建议；不静默替用户填密码。
    val rememberedForInput = savedAccounts.firstOrNull {
        it.first == username.trim() && it.second.isNotBlank()
    }
    val knownUsernames = savedAccounts.map { it.first }.distinct()

    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        PreviewCard {
            if (loggedIn) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PreviewIconBox(R.drawable.ic_nav_check)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // 标题让出宽度：徽标必须先拿到自身完整宽度，窄屏/大字号下
                            // 否则会被挤到只剩一个字；标题放不下时自己省略。
                            PrivacyText(
                                "账号已登录",
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            AccountStateBadge(loggedIn = true, networkReachable = networkReachable)
                        }
                            PrivacyText(
                                username,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                    }
                    AccountPill("退出登录", enabled = !accountTransitionInProgress) { confirmLogout = true }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PrivacyText(
                            "登录账号",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        AccountStateBadge(loggedIn = false, networkReachable = networkReachable)
                    }
                    OutlinedTextField(
                        value = username, onValueChange = onUsername, label = { PrivacyText("学号") },
                        modifier = Modifier.fillMaxWidth(), enabled = !accountTransitionInProgress, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
                        trailingIcon = {
                            androidx.compose.material3.IconButton(onClick = { usernameMenuOpen = true }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_chevron_down),
                                    contentDescription = "曾登录的账号",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DropdownMenu(
                                expanded = usernameMenuOpen,
                                onDismissRequest = { usernameMenuOpen = false },
                                containerColor = MaterialTheme.colorScheme.surface,
                            ) {
                                if (knownUsernames.isEmpty()) {
                                    DropdownMenuItem(
                                        text = { PrivacyText("本机尚无曾登录的账号") },
                                        onClick = { usernameMenuOpen = false },
                                    )
                                } else {
                                    knownUsernames.forEach { account ->
                                        DropdownMenuItem(
                                            text = { PrivacyText(account) },
                                            onClick = {
                                                usernameMenuOpen = false
                                                onUsername(account)
                                                // 选中的是已记住账号：开着记住密码就连密码一起填，
                                                // 不再让用户再点一次建议项。
                                                if (rememberAccounts) {
                                                    savedAccounts.firstOrNull { it.first == account }?.let { onPassword(it.second) }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                    )
                    OutlinedTextField(
                        value = password, onValueChange = onPassword, label = { PrivacyText("密码") },
                        modifier = Modifier.fillMaxWidth(), enabled = !accountTransitionInProgress, singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitLogin() }),
                        trailingIcon = {
                            TextButton(onClick = { passwordVisible = !passwordVisible }) {
                                PrivacyText(if (passwordVisible) "隐藏" else "显示")
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                    )
                    if (rememberAccounts && savedAccounts.isNotEmpty() && password.isBlank()) {
                        // 列出全部已记住账密；当前键入的那个排最前并标「默认」，点击才填入。
                        Surface(
                            color = themePrimarySoft(),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 150.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                PrivacyText(
                                    "点击填入已记住的账密（默认项在第一行）",
                                    color = themePrimary(),
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                val ordered = if (username.isBlank()) {
                                    savedAccounts
                                } else {
                                    savedAccounts.sortedByDescending { it.first == username.trim() }
                                }
                                ordered.forEachIndexed { index, (account, secret) ->
                                    TextButton(
                                        onClick = {
                                            onUsername(account)
                                            onPassword(secret)
                                        },
                                        // 紧凑行：一屏能直接看到多条账号，不用猜着滚。
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp),
                                    ) {
                                        PrivacyText(
                                            if (index == 0) "默认 · $account" else account,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrivacyText(
                            "记住密码（本机）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(checked = rememberAccounts, onCheckedChange = onRememberAccountsChanged)
                    }
                    Button(
                        onClick = { submitLogin() },
                        enabled = canLogin,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) { PrivacyText(if (accountTransitionInProgress) "正在登录…" else "登录") }
                    PrivacyText(
                        "用于读取课表、成绩、考试与畅课签到",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 本机全部可登录账号：行首复选框切换（二次确认），行尾编辑（含移除）；
        // 当前账号行尾只显示「当前」徽标，不给编辑/移除入口。
        PreviewCard(spacing = 0.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrivacyText(
                    "本机已记住的账号",
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                )
                TextButton(
                    onClick = {
                        editorUsername = ""
                        editorPassword = ""
                        editorPasswordVisible = false
                        accountEditor = ""
                    },
                    contentPadding = PaddingValues(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                ) { PrivacyText("登录新账号", fontSize = 13.sp) }
            }
            if (savedAccounts.isEmpty()) {
                PrivacyText(
                    "尚未记住账号。登录时开启「记住密码」后，账号会保存在本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            } else {
                // 二级页保持一行一个（只有弹窗才两列）：行首复选框切换、行尾编辑/当前徽标。
                savedAccounts.forEachIndexed { index, (account, secret) ->
                    if (index > 0) {
                        androidx.compose.material3.HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                    val isCurrent = loggedIn && account == username
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Checkbox(
                            checked = isCurrent,
                            onCheckedChange = { checked ->
                                if (checked && !isCurrent && !accountTransitionInProgress) confirmSwitch = account
                            },
                            enabled = !accountTransitionInProgress && !isCurrent,
                        )
                        PrivacyText(
                            account,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        if (isCurrent) {
                            // 与「编辑」键同高同右端占位；徽标本体大一号。
                            PreviewBadge(
                                "当前",
                                PreviewBadgeTone.BLUE,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.heightIn(min = 32.dp).padding(horizontal = 8.dp),
                            )
                        } else {
                            AccountPill("编辑", enabled = !accountTransitionInProgress) {
                                editorUsername = account
                                editorPassword = secret
                                editorPasswordVisible = false
                                accountEditor = account
                            }
                        }
                    }
                }
            }
        }

        PreviewCard(spacing = 0.dp) {
            PreviewListRow(
                icon = R.drawable.ic_nav_check,
                title = "协助签到",
                subtitle = "一次为多个账号签到，后续版本开放",
                trailing = { PreviewBadge("待开放", PreviewBadgeTone.AMBER) },
            )
        }
    }

    if (confirmLogout && loggedIn) {
        AppDialog(
            onDismissRequest = { confirmLogout = false },
            title = { PrivacyText("退出当前账号") },
            text = { PrivacyText("退出后将暂停签到提醒，再次登录即可恢复使用。") },
            confirmButton = {
                TextButton(onClick = { confirmLogout = false; onLogout() }, enabled = !accountTransitionInProgress) {
                    PrivacyText("确认退出")
                }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { PrivacyText("取消") } },
        )
    }

    // 复选方框切换二次确认
    val switching = confirmSwitch
    if (switching != null) {
        val secret = savedAccounts.firstOrNull { it.first == switching }?.second.orEmpty()
        AppDialog(
            onDismissRequest = { confirmSwitch = null },
            // 未登录时这一步是「登录」，不是「切换」——文案跟着登录态走。
            title = { PrivacyText(if (loggedIn) "切换账号" else "登录此账号") },
            text = {
                PrivacyText(
                    if (loggedIn) "切换到 $switching 会立即重新登录，当前登录态将被替换。"
                    else "用 $switching 直接登录。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSwitchAccount(switching, secret)
                    confirmSwitch = null
                }, enabled = !accountTransitionInProgress) {
                    PrivacyText(if (loggedIn) "确认切换" else "登录")
                }
            },
            dismissButton = { TextButton(onClick = { confirmSwitch = null }) { PrivacyText("取消") } },
        )
    }

    // 移除确认：入口只从「编辑」弹窗里进来
    val removing = confirmRemove
    if (removing != null) {
        AppDialog(
            onDismissRequest = { confirmRemove = null },
            title = { PrivacyText("移除已记住的账号") },
            text = { PrivacyText("移除后此账号不再出现在切换列表，需要重新输入学号密码登录。") },
            confirmButton = {
                TextButton(onClick = {
                    onRemoveAccount(removing)
                    confirmRemove = null
                }) { PrivacyText("确认移除") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { PrivacyText("取消") } },
        )
    }

    // 登录新账号 / 编辑账号：同一套表单。登录保存后立即切换；编辑只改凭据。
    val editing = accountEditor
    if (editing != null) {
        val isAdding = editing.isEmpty()
        AppDialog(
            onDismissRequest = { accountEditor = null },
            title = { PrivacyText(if (isAdding) "登录新账号" else "编辑已记住的账号") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editorUsername, onValueChange = { editorUsername = it },
                        label = { PrivacyText("学号") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
                        shape = RoundedCornerShape(10.dp),
                    )
                    OutlinedTextField(
                        value = editorPassword, onValueChange = { editorPassword = it },
                        label = { PrivacyText("密码") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation = if (editorPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        trailingIcon = {
                            TextButton(onClick = { editorPasswordVisible = !editorPasswordVisible }) {
                                PrivacyText(if (editorPasswordVisible) "隐藏" else "显示")
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                    )
                    PrivacyText(
                        if (isAdding) "保存后会立即用此账号登录。" else "只保存在本机；改密码后下次切换即可用新密码。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!isAdding) {
                        TextButton(onClick = {
                            confirmRemove = editing
                            accountEditor = null
                        }) { PrivacyText("移除此账号", color = MaterialTheme.colorScheme.error) }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val user = editorUsername.trim()
                        val secret = editorPassword
                        if (user.isNotBlank() && secret.isNotBlank()) {
                            if (isAdding) {
                                onAddAccount(user, secret)
                                onSwitchAccount(user, secret)
                            } else {
                                onEditAccount(editing, user, secret)
                            }
                            accountEditor = null
                        }
                    },
                    enabled = editorUsername.isNotBlank() && editorPassword.isNotBlank(),
                ) { PrivacyText(if (isAdding) "登录" else "保存") }
            },
            dismissButton = { TextButton(onClick = { accountEditor = null }) { PrivacyText("取消") } },
        )
    }
}

/** 账号二级页徽标：未联网优先，其次登录态。替代原来顶栏只在断网时出现的那一枚。 */
@Composable
private fun AccountStateBadge(loggedIn: Boolean, networkReachable: Boolean) {
    when {
        !networkReachable -> PreviewBadge("未联网", PreviewBadgeTone.RED)
        loggedIn -> PreviewBadge("已登录", PreviewBadgeTone.GREEN)
        else -> PreviewBadge("未登录", PreviewBadgeTone.AMBER)
    }
}

@Composable
private fun AccountPill(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 32.dp)) {
        PrivacyText(label, fontSize = 13.sp)
    }
}
